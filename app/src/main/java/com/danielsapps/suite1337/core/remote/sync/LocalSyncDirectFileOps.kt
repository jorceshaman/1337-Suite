package com.danielsapps.suite1337.core.remote.sync

import android.os.Environment
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/**
 * Direct `java.io.File` fast-path for local sync roots when `LOCAL_DIRECT` or All-Files access is
 * active. Bypasses SAF `DocumentFile` and `ExplorerSidecarFilter` so `.nomedia`,
 * `.mirrored_sources.idx`, `thumbs.1337db`, and all readable files are backed up faithfully while
 * isolating individual unreadable files/subdirectories as non-fatal warnings.
 */
internal object LocalSyncDirectFileOps {

    private const val MAX_SCAN_DIRS = 16_384
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    fun shouldUseDirectFileAccess(
        providerType: ExplorerProviderType,
        normalizedRoot: String
    ): Boolean {
        val isLocalAbs = normalizedRoot.startsWith("/") ||
            (normalizedRoot.length >= 2 && normalizedRoot[0].isLetter() && normalizedRoot[1] == ':')
        if (!isLocalAbs) return false
        if (providerType == ExplorerProviderType.LOCAL_DIRECT) return true
        return runCatching { Environment.isExternalStorageManager() }.getOrDefault(false) &&
            File(normalizedRoot).exists()
    }

    fun checkRootAccessible(normalizedRoot: String): LocalRootStatus {
        val dir = File(normalizedRoot)
        return when {
            !dir.exists() -> LocalRootStatus.UnmountedOrMissing(
                "Local folder missing or unmounted: $normalizedRoot"
            )
            !dir.isDirectory -> LocalRootStatus.UnmountedOrMissing(
                "Local sync path is not a folder: $normalizedRoot"
            )
            !dir.canRead() -> LocalRootStatus.UnmountedOrMissing(
                "Local folder cannot be read (check storage permission): $normalizedRoot"
            )
            else -> LocalRootStatus.Ready
        }
    }

    suspend fun scanDirectTree(
        mountId: String,
        normalizedRoot: String,
        excludedRelativePrefixes: Set<String> = emptySet(),
        shouldSkipDir: (relativeDir: String, prefixes: Set<String>) -> Boolean = { rel, prefixes ->
            defaultIsRelativeExcluded(rel, prefixes)
        }
    ): LocalScanSnapshot {
        val rootDir = File(normalizedRoot)
        val rootCanon = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir)
        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else "${rootCanon.path}${File.separator}"

        val collected = ArrayList<LocalSyncFileEntry>()
        val nomediaDirs = LinkedHashSet<String>()
        val skippedWarnings = ArrayList<String>()
        val queue = ArrayDeque<Pair<File, Boolean>>()
        queue.addLast(rootDir to false)
        var visitedDirs = 0

        while (queue.isNotEmpty() && visitedDirs < MAX_SCAN_DIRS) {
            currentCoroutineContext().ensureActive()
            val (dir, inheritedNomedia) = queue.removeFirst()
            visitedDirs++

            val dirRel = toRelative(rootDir, dir)
            if (dirRel.isNotEmpty() && shouldSkipDir(dirRel, excludedRelativePrefixes)) {
                continue
            }

            val children = try {
                if (!dir.canRead()) {
                    skippedWarnings += "Skipped unreadable folder: ${dirRel.ifEmpty { normalizedRoot }}"
                    continue
                }
                dir.listFiles()
            } catch (se: SecurityException) {
                skippedWarnings += "Skipped unreadable folder (${se.message ?: "denied"}): ${dirRel.ifEmpty { normalizedRoot }}"
                continue
            } catch (t: Throwable) {
                skippedWarnings += "Skipped folder (${t.message ?: t.javaClass.simpleName}): ${dirRel.ifEmpty { normalizedRoot }}"
                continue
            }
            if (children == null) {
                skippedWarnings += "Skipped unreadable folder: ${dirRel.ifEmpty { normalizedRoot }}"
                continue
            }

            val dirHasNomedia = inheritedNomedia ||
                children.any { !it.isDirectory && it.name.equals(".nomedia", ignoreCase = true) }
            if (dirHasNomedia) {
                nomediaDirs += dirRel
            }

            for (child in children) {
                currentCoroutineContext().ensureActive()
                val childRel = toRelative(rootDir, child)
                if (childRel.isEmpty()) continue

                if (runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)) {
                    skippedWarnings += "Skipped symlink: $childRel"
                    continue
                }
                val canonChild = runCatching { child.canonicalFile }.getOrNull()
                if (canonChild != null && canonChild.path != rootCanon.path && !canonChild.path.startsWith(rootPrefix)) {
                    skippedWarnings += "Skipped out-of-root entry: $childRel"
                    continue
                }

                if (child.isDirectory) {
                    if (!shouldSkipDir(childRel, excludedRelativePrefixes)) {
                        queue.addLast(child to dirHasNomedia)
                    }
                } else if (child.isFile) {
                    val readable = try {
                        child.canRead()
                    } catch (se: SecurityException) {
                        skippedWarnings += "Skipped unreadable file (${se.message ?: "denied"}): $childRel"
                        false
                    }
                    if (!readable) {
                        skippedWarnings += "Skipped unreadable file: $childRel"
                        continue
                    }
                    try {
                        val size = child.length().coerceAtLeast(0L)
                        val mtime = child.lastModified().coerceAtLeast(0L)
                        val node = toExplorerNode(mountId, child, size, mtime, isDir = false, hasNomedia = false)
                        val hidden = child.name.startsWith(".") ||
                            childRel.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
                        collected += LocalSyncFileEntry(
                            relativePath = childRel,
                            absoluteOrFsPath = node.path,
                            uriString = node.uriString,
                            sizeBytes = size,
                            lastModifiedMs = mtime,
                            mimeType = node.mimeType,
                            isHidden = hidden,
                            insideNomediaFolder = dirHasNomedia || child.name.equals(".nomedia", ignoreCase = true),
                            explorerNode = node
                        )
                    } catch (fnf: FileNotFoundException) {
                        skippedWarnings += "Skipped vanished file: $childRel"
                    } catch (se: SecurityException) {
                        skippedWarnings += "Skipped unreadable file (${se.message ?: "denied"}): $childRel"
                    }
                }
            }
        }

        return LocalScanSnapshot(
            files = collected.sortedBy { it.relativePath.lowercase(Locale.US) },
            nomediaRelativeDirs = nomediaDirs,
            skippedWarnings = skippedWarnings
        )
    }

    fun statDirect(mountId: String, normalizedRoot: String, relativePath: String): LocalSyncFileEntry? {
        val target = resolveValidatedChildFile(normalizedRoot, relativePath)
        if (!target.isFile || !target.canRead()) return null
        val size = target.length().coerceAtLeast(0L)
        val mtime = target.lastModified().coerceAtLeast(0L)
        val node = toExplorerNode(mountId, target, size, mtime, isDir = false, hasNomedia = false)
        val hidden = relativePath.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
        return LocalSyncFileEntry(
            relativePath = relativePath,
            absoluteOrFsPath = node.path,
            uriString = node.uriString,
            sizeBytes = size,
            lastModifiedMs = mtime,
            mimeType = node.mimeType,
            isHidden = hidden,
            insideNomediaFolder = false,
            explorerNode = node
        )
    }

    fun openDirectInputStream(normalizedRoot: String, relativePath: String): InputStream {
        val target = resolveValidatedChildFile(normalizedRoot, relativePath)
        return FileInputStream(target)
    }

    suspend fun writeAtomicDirect(
        mountId: String,
        normalizedRoot: String,
        relativePath: String,
        tempFile: File,
        lastModifiedMs: Long
    ): LocalSyncFileEntry {
        val target = resolveValidatedChildFile(normalizedRoot, relativePath)
        val parent = target.parentFile ?: throw IOException("Missing parent directory for $relativePath")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Could not create local parent folder for $relativePath")
        }
        if (target.exists() && target.isDirectory) {
            throw IOException("Cannot replace directory with file at $relativePath")
        }
        val expectedBytes = tempFile.length().coerceAtLeast(0L)
        val staging = File(parent, ".sync_dl_tmp_${UUID.randomUUID().toString().take(8)}_${target.name}")
        var written = 0L
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        try {
            FileInputStream(tempFile).use { input ->
                FileOutputStream(staging, false).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            out.write(buf, 0, n)
                            written += n
                        }
                    }
                    out.flush()
                }
            }
            if (written != expectedBytes) {
                throw IOException("Local write size mismatch for $relativePath: expected $expectedBytes, wrote $written")
            }
            try {
                Files.move(
                    staging.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            if (lastModifiedMs > 0L) {
                runCatching { target.setLastModified(lastModifiedMs) }
            }
            val size = target.length().coerceAtLeast(0L)
            val mtime = target.lastModified().coerceAtLeast(0L)
            val node = toExplorerNode(mountId, target, size, mtime, isDir = false, hasNomedia = false)
            val hidden = relativePath.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
            return LocalSyncFileEntry(
                relativePath = relativePath,
                absoluteOrFsPath = node.path,
                uriString = node.uriString,
                sizeBytes = size,
                lastModifiedMs = mtime,
                mimeType = node.mimeType,
                isHidden = hidden,
                insideNomediaFolder = false,
                explorerNode = node
            )
        } catch (t: Throwable) {
            runCatching { staging.delete() }
            throw t
        }
    }

    fun resolveValidatedChildFile(normalizedRoot: String, relativePath: String): File {
        val rootDir = File(normalizedRoot)
        val target = File(rootDir, relativePath)
        val canonRoot = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir)
        val canonTarget = runCatching { target.canonicalFile }.getOrDefault(target)
        val prefix = if (canonRoot.path.endsWith(File.separator)) canonRoot.path else "${canonRoot.path}${File.separator}"
        if (Files.isSymbolicLink(target.toPath())) {
            throw SecurityException("Refusing symbolic link path: $relativePath")
        }
        if (canonTarget.path != canonRoot.path && !canonTarget.path.startsWith(prefix)) {
            throw SecurityException("Path escapes sync root: $relativePath")
        }
        return target
    }

    fun toExplorerNode(
        mountId: String,
        file: File,
        size: Long,
        mtime: Long,
        isDir: Boolean,
        hasNomedia: Boolean
    ): ExplorerNode {
        val path = ExplorerPathUtils.normalizePath(file.absolutePath)
        val name = file.name
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDir)
        val mime = if (isDir) "inode/directory" else {
            ExplorerPathUtils.guessMimeType(name, isDirectory = false)
                .ifBlank { "application/octet-stream" }
        }
        return ExplorerNode(
            mountId = mountId,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            path = path,
            name = name,
            kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = size,
            lastModifiedMs = mtime,
            mimeType = mime,
            extension = ext,
            uriString = file.toURI().toString(),
            isHidden = name.startsWith("."),
            hasNomediaSentinel = hasNomedia
        )
    }

    private fun toRelative(rootDir: File, file: File): String {
        val rootPath = rootDir.absolutePath.replace('\\', '/').trimEnd('/')
        val filePath = file.absolutePath.replace('\\', '/')
        if (filePath == rootPath) return ""
        return filePath.removePrefix("$rootPath/").trim('/')
    }

    private fun defaultIsRelativeExcluded(rel: String, prefixes: Set<String>): Boolean {
        if (prefixes.isEmpty()) return false
        val norm = rel.trim().replace('\\', '/').trim('/')
        return prefixes.any { raw ->
            val p = raw.trim().replace('\\', '/').trim('/')
            p.isNotEmpty() && (norm.equals(p, ignoreCase = true) || norm.startsWith("$p/", ignoreCase = true))
        }
    }
}
