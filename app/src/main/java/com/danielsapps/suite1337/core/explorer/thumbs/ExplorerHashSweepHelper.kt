package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Configuration passed into cooperative per-folder 2-tier hash sweeps so `hashes.1337hash`
 * updates alongside `thumbs.1337db` without exceeding the active full-read threshold.
 */
data class FolderHashSweepConfig(
    val enabled: Boolean = false,
    val scopeMode: ThumbHashScopeMode = ThumbHashScopeMode.ALL_READABLE_FILES,
    val fullReadThreshold: ThumbHashFullReadThreshold = ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
    val isLocal: Boolean = true,
    val isTier1LanRemote: Boolean = false,
) {
    fun isEligible(node: ExplorerNode): Boolean {
        if (!enabled || node.isDirectory || node.name == "." || node.name == "..") return false
        if (node.sizeBytes < 0L) return false
        if (MirroredThumbDbStore.isThumbsDbFileName(node.name) ||
            MirroredHashListStore.isHashListFileName(node.name)
        ) return false
        return when (scopeMode) {
            ThumbHashScopeMode.ALL_READABLE_FILES -> true
            ThumbHashScopeMode.THUMBNAILED_MEDIA_ONLY ->
                SmbThumbnailPackManager.classifyThumbnailLane(node) != null
        }
    }

    fun maxFullReadBytes(): Long = fullReadThreshold.maxFullReadBytes(
        isLocal = isLocal,
        isTier1LanRemote = isTier1LanRemote,
    )
}

object ExplorerHashSweepHelper {
    const val HASH_FLUSH_BATCH = 50

    /**
     * Sweeps missing/stale hashes for [nodes] in [spec] after Tier-0 visible thumbnails complete.
     * Flushes in batches of [HASH_FLUSH_BATCH] and releases per-folder hash caches afterward.
     */
    suspend fun sweepFolderHashes(
        store: MirroredThumbDbStore,
        spec: MirroredThumbFolderSpec,
        nodes: List<ExplorerNode>,
        config: FolderHashSweepConfig,
        preComputedByName: Map<String, TwoTierSha256Result> = emptyMap(),
        computeHash: suspend (ExplorerNode, onChunkHook: suspend () -> Unit) -> TwoTierSha256Result?,
        onChunkHook: suspend () -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        if (!config.enabled || nodes.isEmpty()) return@withContext 0
        if (spec.providerType == ExplorerProviderType.ARCHIVE) return@withContext 0
        if (spec.providerType.isLocal && store.isInsideThumbnailsRoot(spec.folderPath)) return@withContext 0

        val hashStore = store.hashListStore
        val existing = hashStore.loadFolderEntries(spec)
        val maxFullBytes = config.maxFullReadBytes()
        val pendingBatch = ArrayList<HashListEntry>(HASH_FLUSH_BATCH)
        var writtenCount = 0

        suspend fun flush(force: Boolean) {
            if (pendingBatch.isEmpty() || (!force && pendingBatch.size < HASH_FLUSH_BATCH)) return
            hashStore.upsertEntries(spec, pendingBatch)
            writtenCount += pendingBatch.size
            pendingBatch.clear()
        }

        try {
            for (node in nodes) {
                currentCoroutineContext().ensureActive()
                if (!config.isEligible(node)) continue
                val cleanName = ThumbCanonicalKeys.entryName(node.name)
                val cached = existing[cleanName]
                val pre = preComputedByName[cleanName]
                if (pre != null && pre.sizeBytes == node.sizeBytes) {
                    val alreadyHasFull = cached != null &&
                        cached.isFreshFor(node.sizeBytes, node.modifiedMs) &&
                        cached.fullSha256 != null
                    if (!alreadyHasFull) {
                        pendingBatch.add(
                            HashListEntry(
                                fileName = cleanName,
                                sampleSha256 = pre.sampleSha256,
                                fullSha256 = pre.fullSha256,
                                sizeBytes = node.sizeBytes,
                                modifiedMs = node.modifiedMs.coerceAtLeast(0L),
                            )
                        )
                        flush(force = false)
                    }
                    continue
                }
                if (cached != null && cached.isFreshFor(node.sizeBytes, node.modifiedMs)) {
                    val needsFullUpgrade = cached.fullSha256 == null && node.sizeBytes <= maxFullBytes
                    if (!needsFullUpgrade) continue
                }
                onChunkHook()
                val computed = try {
                    computeHash(node, onChunkHook)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (computed != null) {
                    pendingBatch.add(
                        HashListEntry(
                            fileName = cleanName,
                            sampleSha256 = computed.sampleSha256,
                            fullSha256 = computed.fullSha256,
                            sizeBytes = node.sizeBytes,
                            modifiedMs = node.modifiedMs.coerceAtLeast(0L),
                        )
                    )
                    flush(force = false)
                }
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { flush(force = true) }
                hashStore.releaseFolderCache(spec)
            }
        }
        writtenCount
    }

    suspend fun computeLocalFileHash(
        file: File,
        sizeBytes: Long,
        config: FolderHashSweepConfig,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        val effSize = if (sizeBytes >= 0L) sizeBytes else file.length()
        TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = effSize,
            threshold = config.fullReadThreshold,
            isLocal = true,
            isTier1LanRemote = false,
            openFullStream = { file.inputStream() },
            readWindow = { offset, length ->
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    val buf = ByteArray(length)
                    var filled = 0
                    while (filled < length) {
                        val n = raf.read(buf, filled, length - filled)
                        if (n <= 0) break
                        filled += n
                    }
                    if (filled == buf.size) buf else buf.copyOf(filled)
                }
            },
            onChunkHook = onChunkHook,
        )
    }

    suspend fun computeSmbFileHash(
        smbClient: SmbStorageClient,
        node: ExplorerNode,
        config: FolderHashSweepConfig,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result? = withContext(Dispatchers.IO) {
        val effSize = node.sizeBytes
        if (effSize <= 0L) {
            return@withContext if (effSize == 0L) {
                TwoTierSha256Result(
                    TwoTierFileSha256Hasher.EMPTY_SHA256,
                    TwoTierFileSha256Hasher.EMPTY_SHA256,
                    0L,
                )
            } else null
        }
        val cutoff = config.maxFullReadBytes()
        smbClient.withThumbnailSmbFile(node.path) { smbFile, fileLength, maxReadStep ->
            val actualSize = if (fileLength >= 0L) fileLength else effSize
            if (actualSize <= 0L) {
                return@withThumbnailSmbFile TwoTierSha256Result(
                    TwoTierFileSha256Hasher.EMPTY_SHA256,
                    TwoTierFileSha256Hasher.EMPTY_SHA256,
                    0L,
                )
            }
            val step = minOf(TwoTierFileSha256Hasher.WINDOW_BYTES, maxReadStep.coerceAtLeast(1))
            if (actualSize <= cutoff) {
                val hasher = StreamingTwoTierHasher(actualSize)
                val buf = ByteArray(step)
                var pos = 0L
                while (pos < actualSize) {
                    currentCoroutineContext().ensureActive()
                    onChunkHook()
                    val want = minOf(step.toLong(), actualSize - pos).toInt()
                    val n = smbFile.read(buf, pos, 0, want)
                    if (n <= 0) break
                    hasher.update(buf, 0, n)
                    pos += n
                }
                hasher.finishOrNull()
            } else {
                TwoTierFileSha256Hasher.computeSampleOnlyFromWindows(
                    sizeBytes = actualSize,
                    readWindow = { offset, length ->
                        val want = minOf(length, step)
                        val buf = ByteArray(want)
                        val n = smbFile.read(buf, offset, 0, want)
                        if (n <= 0) ByteArray(0) else if (n == buf.size) buf else buf.copyOf(n)
                    },
                    onChunkHook = onChunkHook,
                )
            }
        }
    }

    suspend fun computeExplorerFsFileHash(
        fs: ExplorerFileSystem,
        node: ExplorerNode,
        config: FolderHashSweepConfig,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result? = withContext(Dispatchers.IO) {
        val effSize = node.sizeBytes
        if (effSize == 0L) {
            return@withContext TwoTierSha256Result(
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                0L,
            )
        }
        TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = effSize,
            threshold = config.fullReadThreshold,
            isLocal = config.isLocal,
            isTier1LanRemote = config.isTier1LanRemote,
            openFullStream = { fs.openInputStream(node.path) },
            readWindow = { offset, length ->
                fs.openRandomAccess(node.path).use { ra ->
                    ra.seek(offset)
                    val buf = ByteArray(length)
                    var filled = 0
                    while (filled < length) {
                        val n = ra.read(buf, filled, length - filled)
                        if (n <= 0) break
                        filled += n
                    }
                    if (filled == buf.size) buf else buf.copyOf(filled)
                }
            },
            onChunkHook = onChunkHook,
        )
    }

    fun isTier1LanProvider(providerType: ExplorerProviderType, hostOrLabel: String = ""): Boolean {
        if (providerType.isLocal) return false
        if (providerType == ExplorerProviderType.SMB) return true
        val h = hostOrLabel.trim().lowercase()
        if (h.isEmpty()) return false
        return h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("127.") ||
            h.endsWith(".local") || h.endsWith(".lan") || h.matches(Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*"))
    }
}
