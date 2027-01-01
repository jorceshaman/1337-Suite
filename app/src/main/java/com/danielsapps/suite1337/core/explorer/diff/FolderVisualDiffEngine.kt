package com.danielsapps.suite1337.core.explorer.diff

import android.content.Context
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveVirtualFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbCanonicalKeys
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import java.io.IOException
import java.util.ArrayDeque
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Pure-logic + Explorer-FS engine comparing any two folders or supported archives side-by-side.
 *
 * Classification order for files present on both sides:
 * 1. If file sizes differ -> [VisualDiffStatus.MODIFIED] (`SIZE_MISMATCH`).
 * 2. Reuse cached 2-tier `hashes.1337hash` entries from [MirroredHashListStore] when fresh.
 * 3. Compute live 2-tier sample SHA-256 (or full SHA-256 for `<= 192 KiB`) when cache misses
 *    and sizes match (upgrading to full SHA-256 on sample match for files `<= 16 MiB`).
 * 4. Fall back cleanly to size + `2s`-tolerant mtime matching if streams cannot be read.
 */
class FolderVisualDiffEngine(
    private val context: Context? = null,
    private val mountRegistry: MountRegistry? = null,
    private val archiveManager: ArchiveManager? = null,
    private val hashListStore: MirroredHashListStore? = null
) {
    data class ScannedFileItem(
        val relativePath: String,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val absolutePath: String,
        val cachedHash: HashListEntry? = null
    )

    suspend fun compareEndpoints(
        left: DiffEndpointSpec,
        right: DiffEndpointSpec,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        verifyContentHashes: Boolean = true,
        onProgress: ((String) -> Unit)? = null
    ): FolderDiffSummary = withContext(Dispatchers.IO) {
        val registry = mountRegistry ?: throw IOException("MountRegistry unavailable for visual diff.")
        val leftResolved = resolveFileSystem(registry, left)
        val rightResolved = resolveFileSystem(registry, right)
        val leftRoot = if (leftResolved.isArchive) "/" else ExplorerPathUtils.normalizePath(left.path)
        val rightRoot = if (rightResolved.isArchive) "/" else ExplorerPathUtils.normalizePath(right.path)

        onProgress?.invoke(left.displayLabel.ifBlank { left.path })
        val (leftItems, leftTrunc) = scanTree(leftResolved.fs, leftRoot, maxEntries, hashListStore)
        onProgress?.invoke(right.displayLabel.ifBlank { right.path })
        val (rightItems, rightTrunc) = scanTree(rightResolved.fs, rightRoot, maxEntries, hashListStore)

        val entries = classifySnapshots(
            leftMap = leftItems,
            rightMap = rightItems,
            verifyContent = verifyContentHashes,
            leftHashReader = if (verifyContentHashes) { item -> computeTwoTierHash(leftResolved.fs, item) } else null,
            rightHashReader = if (verifyContentHashes) { item -> computeTwoTierHash(rightResolved.fs, item) } else null
        )

        var onlyLeft = 0
        var onlyRight = 0
        var modified = 0
        var identical = 0
        entries.forEach { entry ->
            when (entry.status) {
                VisualDiffStatus.ONLY_LEFT -> onlyLeft++
                VisualDiffStatus.ONLY_RIGHT -> onlyRight++
                VisualDiffStatus.MODIFIED -> modified++
                VisualDiffStatus.IDENTICAL -> identical++
            }
        }
        FolderDiffSummary(
            entries = entries,
            onlyLeftCount = onlyLeft,
            onlyRightCount = onlyRight,
            modifiedCount = modified,
            identicalCount = identical,
            truncated = leftTrunc || rightTrunc,
            leftIsArchive = leftResolved.isArchive,
            rightIsArchive = rightResolved.isArchive
        )
    }

    suspend fun executeSelectiveCopy(
        left: DiffEndpointSpec,
        right: DiffEndpointSpec,
        entries: List<FolderDiffEntry>,
        direction: VisualDiffActionDirection,
        overwriteExisting: Boolean = true
    ): FolderDiffCopyResult = withContext(Dispatchers.IO) {
        val registry = mountRegistry ?: throw IOException("MountRegistry unavailable.")
        val leftResolved = resolveFileSystem(registry, left)
        val rightResolved = resolveFileSystem(registry, right)
        var copied = 0
        var skipped = 0
        var failed = 0

        for (entry in entries) {
            coroutineContext.ensureActive()
            val copyLeftToRight = when (direction) {
                VisualDiffActionDirection.COPY_LEFT_TO_RIGHT -> entry.status == VisualDiffStatus.ONLY_LEFT || entry.status == VisualDiffStatus.MODIFIED
                VisualDiffActionDirection.COPY_RIGHT_TO_LEFT -> false
                VisualDiffActionDirection.SYNC_MISSING_AND_MODIFIED ->
                    entry.status == VisualDiffStatus.ONLY_LEFT ||
                        (entry.status == VisualDiffStatus.MODIFIED && (entry.leftModifiedMs ?: 0L) >= (entry.rightModifiedMs ?: 0L))
            }
            val copyRightToLeft = when (direction) {
                VisualDiffActionDirection.COPY_RIGHT_TO_LEFT -> entry.status == VisualDiffStatus.ONLY_RIGHT || entry.status == VisualDiffStatus.MODIFIED
                VisualDiffActionDirection.COPY_LEFT_TO_RIGHT -> false
                VisualDiffActionDirection.SYNC_MISSING_AND_MODIFIED ->
                    entry.status == VisualDiffStatus.ONLY_RIGHT ||
                        (entry.status == VisualDiffStatus.MODIFIED && (entry.rightModifiedMs ?: 0L) > (entry.leftModifiedMs ?: 0L))
            }

            val srcResolved = when {
                copyLeftToRight -> leftResolved
                copyRightToLeft -> rightResolved
                else -> { skipped++; continue }
            }
            val dstResolved = if (copyLeftToRight) rightResolved else leftResolved
            if (dstResolved.isArchive) {
                skipped++
                continue
            }
            val srcPath = (if (copyLeftToRight) entry.leftMountPath else entry.rightMountPath) ?: run { skipped++; continue }
            val dstRoot = if (copyLeftToRight) ExplorerPathUtils.normalizePath(right.path) else ExplorerPathUtils.normalizePath(left.path)
            val parentRel = entry.relativePath.substringBeforeLast('/', "")
            val leafName = entry.relativePath.substringAfterLast('/')
            val targetParent = if (parentRel.isEmpty()) dstRoot else ExplorerPathUtils.joinPath(dstRoot, parentRel)
            try {
                ensureRemoteDirs(dstResolved.fs, dstRoot, parentRel)
                dstResolved.fs.copyMoveStream(
                    sourceFs = srcResolved.fs,
                    sourcePath = srcPath,
                    targetParentPath = targetParent,
                    targetName = leafName,
                    move = false,
                    overwrite = overwriteExisting
                )
                copied++
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failed++
            }
        }
        FolderDiffCopyResult(copiedCount = copied, skippedCount = skipped, failedCount = failed)
    }

    private suspend fun scanTree(
        fs: ExplorerFileSystem,
        rootPath: String,
        maxEntries: Int,
        store: MirroredHashListStore?
    ): Pair<Map<String, ScannedFileItem>, Boolean> {
        val result = LinkedHashMap<String, ScannedFileItem>()
        val queue = ArrayDeque<String>()
        val normRoot = ExplorerPathUtils.normalizePath(rootPath)
        queue.add(normRoot)
        var truncated = false

        while (queue.isNotEmpty()) {
            coroutineContext.ensureActive()
            val dir = queue.removeFirst()
            val children = try {
                fs.listDirectory(dir, includeHidden = true)
            } catch (_: Throwable) {
                continue
            }
            val cachedFolderHashes = if (store != null && fs.providerType != ExplorerProviderType.ARCHIVE) {
                val spec = MirroredThumbFolderSpec(
                    mountId = fs.mountId,
                    providerType = fs.providerType,
                    folderPath = dir,
                    serverLabelOrHost = fs.displayName
                )
                runCatching { store.loadFolderEntries(spec) }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }

            for (child: ExplorerNode in children) {
                if (child.name == "." || child.name == "..") continue
                val childPath = ExplorerPathUtils.normalizePath(child.path)
                if (child.isDirectory) {
                    queue.addLast(childPath)
                    continue
                }
                if (result.size >= maxEntries) {
                    truncated = true
                    break
                }
                val rel = toRelativePath(normRoot, childPath)
                if (rel.isEmpty()) continue
                val cached = cachedFolderHashes[ThumbCanonicalKeys.entryName(child.name)]
                    ?.takeIf { it.isFreshFor(child.sizeBytes, child.modifiedMs) }
                result[rel] = ScannedFileItem(
                    relativePath = rel,
                    sizeBytes = child.sizeBytes,
                    modifiedMs = child.modifiedMs,
                    absolutePath = childPath,
                    cachedHash = cached
                )
            }
            if (truncated) break
        }
        return result to truncated
    }

    private suspend fun computeTwoTierHash(
        fs: ExplorerFileSystem,
        item: ScannedFileItem
    ): Pair<String, String?>? = try {
        val res = if (item.sizeBytes <= FULL_VERIFY_LIMIT_BYTES) {
            TwoTierFileSha256Hasher.computeFullFromStream(
                sizeBytes = item.sizeBytes,
                openStream = { fs.openInputStream(item.absolutePath) }
            )
        } else {
            val raf = fs.openRandomAccess(item.absolutePath)
            try {
                TwoTierFileSha256Hasher.computeSampleOnlyFromWindows(
                    sizeBytes = item.sizeBytes,
                    readWindow = { off, len ->
                        val buf = ByteArray(len)
                        raf.seek(off)
                        val n = raf.read(buf, 0, len)
                        if (n <= 0) ByteArray(0) else if (n == len) buf else buf.copyOf(n)
                    }
                )
            } finally {
                runCatching { raf.close() }
            }
        }
        res.sampleSha256 to res.fullSha256
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }

    private suspend fun ensureRemoteDirs(fs: ExplorerFileSystem, rootPath: String, parentRel: String) {
        if (parentRel.isBlank()) return
        var cur = rootPath
        for (seg in parentRel.split('/').filter { it.isNotEmpty() }) {
            val next = ExplorerPathUtils.joinPath(cur, seg)
            if (fs.stat(next) == null) {
                runCatching { fs.createDirectory(cur, seg) }
            }
            cur = next
        }
    }

    private data class ResolvedFs(val fs: ExplorerFileSystem, val isArchive: Boolean)

    private suspend fun resolveFileSystem(registry: MountRegistry, spec: DiffEndpointSpec): ResolvedFs {
        val hostFs = registry.getFileSystem(spec.mountId)
            ?: throw IOException("Storage mount unavailable: ${spec.mountId}")
        val detectedArchive = spec.isArchive || ArchiveFormatDetector.detectFormat(spec.path.substringAfterLast('/')) != null
        val treatAsArchive = if (spec.isArchive) {
            true
        } else if (detectedArchive) {
            val st = runCatching { hostFs.stat(spec.path) }.getOrNull()
            st != null && !st.isDirectory
        } else {
            false
        }
        if (!treatAsArchive) return ResolvedFs(hostFs, isArchive = false)
        val mgr = archiveManager ?: throw IOException("Archive engine unavailable.")
        val vfs = ArchiveVirtualFileSystem(
            context = context,
            mountId = "diff_arc_${UUID.randomUUID().toString().take(8)}",
            hostMountId = spec.mountId,
            hostArchivePath = spec.path,
            hostArchiveName = spec.path.substringAfterLast('/'),
            archiveManager = mgr
        )
        return ResolvedFs(vfs, isArchive = true)
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 20_000
        const val FULL_VERIFY_LIMIT_BYTES: Long = 16L * 1024L * 1024L
        const val MTIME_TOLERANCE_MS: Long = 2_000L

        /**
         * Pure-JVM testable diff classifier honoring cached 2-tier `hashes.1337hash` entries first,
         * avoiding unnecessary full reads when sizes differ or hashes already match.
         */
        suspend fun classifySnapshots(
            leftMap: Map<String, ScannedFileItem>,
            rightMap: Map<String, ScannedFileItem>,
            verifyContent: Boolean = true,
            leftHashReader: (suspend (ScannedFileItem) -> Pair<String, String?>?)? = null,
            rightHashReader: (suspend (ScannedFileItem) -> Pair<String, String?>?)? = null
        ): List<FolderDiffEntry> {
            val allPaths = LinkedHashSet<String>(leftMap.size + rightMap.size).apply {
                addAll(leftMap.keys)
                addAll(rightMap.keys)
            }.sorted()

            val out = ArrayList<FolderDiffEntry>(allPaths.size)
            for (rel in allPaths) {
                val l = leftMap[rel]
                val r = rightMap[rel]
                if (l != null && r == null) {
                    out += FolderDiffEntry(
                        relativePath = rel,
                        status = VisualDiffStatus.ONLY_LEFT,
                        leftSizeBytes = l.sizeBytes,
                        leftModifiedMs = l.modifiedMs,
                        leftSampleSha256 = l.cachedHash?.sampleSha256,
                        leftFullSha256 = l.cachedHash?.fullSha256,
                        leftMountPath = l.absolutePath
                    )
                } else if (l == null && r != null) {
                    out += FolderDiffEntry(
                        relativePath = rel,
                        status = VisualDiffStatus.ONLY_RIGHT,
                        rightSizeBytes = r.sizeBytes,
                        rightModifiedMs = r.modifiedMs,
                        rightSampleSha256 = r.cachedHash?.sampleSha256,
                        rightFullSha256 = r.cachedHash?.fullSha256,
                        rightMountPath = r.absolutePath
                    )
                } else if (l != null && r != null) {
                    if (l.sizeBytes != r.sizeBytes) {
                        out += FolderDiffEntry(
                            relativePath = rel,
                            status = VisualDiffStatus.MODIFIED,
                            leftSizeBytes = l.sizeBytes,
                            rightSizeBytes = r.sizeBytes,
                            leftModifiedMs = l.modifiedMs,
                            rightModifiedMs = r.modifiedMs,
                            verification = VisualDiffVerification.SIZE_MISMATCH,
                            leftMountPath = l.absolutePath,
                            rightMountPath = r.absolutePath
                        )
                    } else {
                        var lSample = l.cachedHash?.sampleSha256
                        var lFull = l.cachedHash?.fullSha256
                        var rSample = r.cachedHash?.sampleSha256
                        var rFull = r.cachedHash?.fullSha256
                        var verification = if (lSample != null && rSample != null) {
                            VisualDiffVerification.CACHED_HASH_FILE
                        } else {
                            VisualDiffVerification.METADATA_MATCH
                        }
                        if (verifyContent && (lSample == null || rSample == null)) {
                            if (lSample == null && leftHashReader != null) {
                                leftHashReader(l)?.let { (s, f) ->
                                    lSample = s; lFull = f
                                    verification = VisualDiffVerification.LIVE_TWO_TIER_SHA256
                                }
                            }
                            if (rSample == null && rightHashReader != null) {
                                rightHashReader(r)?.let { (s, f) ->
                                    rSample = s; rFull = f
                                    verification = VisualDiffVerification.LIVE_TWO_TIER_SHA256
                                }
                            }
                        }
                        val status = when {
                            lFull != null && rFull != null ->
                                if (lFull.equals(rFull, ignoreCase = true)) VisualDiffStatus.IDENTICAL else VisualDiffStatus.MODIFIED
                            lSample != null && rSample != null ->
                                if (lSample.equals(rSample, ignoreCase = true)) VisualDiffStatus.IDENTICAL else VisualDiffStatus.MODIFIED
                            abs(l.modifiedMs - r.modifiedMs) <= MTIME_TOLERANCE_MS -> VisualDiffStatus.IDENTICAL
                            else -> VisualDiffStatus.MODIFIED
                        }
                        out += FolderDiffEntry(
                            relativePath = rel,
                            status = status,
                            leftSizeBytes = l.sizeBytes,
                            rightSizeBytes = r.sizeBytes,
                            leftModifiedMs = l.modifiedMs,
                            rightModifiedMs = r.modifiedMs,
                            leftSampleSha256 = lSample,
                            rightSampleSha256 = rSample,
                            leftFullSha256 = lFull,
                            rightFullSha256 = rFull,
                            verification = verification,
                            leftMountPath = l.absolutePath,
                            rightMountPath = r.absolutePath
                        )
                    }
                }
            }
            return out
        }

        private fun toRelativePath(root: String, full: String): String {
            if (root == "/") return full.trimStart('/')
            val prefix = if (root.endsWith("/")) root else "$root/"
            return if (full.startsWith(prefix)) full.removePrefix(prefix) else full.substringAfterLast('/')
        }
    }
}
