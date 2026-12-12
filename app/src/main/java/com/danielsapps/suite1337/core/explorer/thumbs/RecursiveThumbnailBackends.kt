package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.PhotoProbeResult
import com.danielsapps.suite1337.core.remote.smb.SeekableThumbSource
import com.danielsapps.suite1337.core.remote.smb.SmbClientThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.SmbSessionLane
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailFolderScheduler
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Single-flight adapter sharing `SmbThumbnailFolderScheduler.inFlightRequests` without counting as interactive demand. */
class SchedulerRecursiveSingleFlight(
    private val scheduler: SmbThumbnailFolderScheduler
) : RecursiveSingleFlight {
    override suspend fun run(mountId: String, virtualPath: String, block: suspend () -> ByteArray?): ByteArray? =
        scheduler.runSingleFlightStandalone(mountId, virtualPath, countsAsInteractive = false, block = block)
}

/**
 * Production [RecursiveThumbBackend] over any [ExplorerFileSystem].
 *
 * - **Local (`LOCAL_DIRECT`)**: `File` listing with symlink-resolving canonical keys; decodes through the shared
 *   `6` photo / `2` video permits (`withLanePermit`) with the `6_000 ms` video watchdog.
 * - **SMB**: directory listing and every read go through `SmbSessionLane.THUMBNAIL` (never INTERACTIVE/TRANSFER);
 *   decodes reuse `fetchOrGeneratePhotoProbeThumbnail` / `fetchOrGenerateVideoThumbnail` (64 KiB header probe,
 *   `ImageHeaderBoundsProber` `RGB_565` subsampling, `6_000 ms` video watchdog).
 * - **SFTP / FTPS / WebDAV / Nextcloud / Cloud / S3 / SAF / Shizuku / Root**: bounded photo stream read + encode.
 */
class ExplorerFsRecursiveThumbBackend(
    private val fs: ExplorerFileSystem,
    override val mountId: String,
    private val store: MirroredThumbDbStore,
    private val thumbManager: SmbThumbnailPackManager,
    private val smbClient: SmbStorageClient?,
    private val serverLabelOrHost: String = "",
    private val shareOrVolumeLabel: String = ""
) : RecursiveThumbBackend {
    override val providerType: ExplorerProviderType = fs.providerType
    override val serverId: String? = if (providerType == ExplorerProviderType.SMB) mountId else null

    private val isLocalDirect: Boolean get() = providerType == ExplorerProviderType.LOCAL_DIRECT
    private val fullStreamHashes = java.util.concurrent.ConcurrentHashMap<String, TwoTierSha256Result>()

    override suspend fun computeFileHash(
        node: ExplorerNode,
        config: FolderHashSweepConfig,
        onChunkHook: suspend () -> Unit,
    ): TwoTierSha256Result? = when {
        isLocalDirect -> ExplorerHashSweepHelper.computeLocalFileHash(File(node.path), node.sizeBytes, config, onChunkHook)
        providerType == ExplorerProviderType.SMB && smbClient != null ->
            ExplorerHashSweepHelper.computeSmbFileHash(smbClient, node, config, onChunkHook)
        else -> ExplorerHashSweepHelper.computeExplorerFsFileHash(fs, node, config, onChunkHook)
    }

    override fun consumeFullStreamHashesForFolder(): Map<String, TwoTierSha256Result> {
        if (fullStreamHashes.isEmpty()) return emptyMap()
        val snap = LinkedHashMap(fullStreamHashes)
        fullStreamHashes.clear()
        return snap
    }

    override suspend fun listDirectory(path: String): List<ExplorerNode> =
        if (providerType == ExplorerProviderType.SMB && smbClient != null) {
            smbClient.listDirectory(path, includeHidden = true, lane = SmbSessionLane.THUMBNAIL)
        } else {
            fs.listDirectory(path, includeHidden = true)
        }

    override fun canonicalKey(node: ExplorerNode): String {
        val resolved = when {
            isLocalDirect -> runCatching { File(node.path).canonicalPath }.getOrDefault(node.path)
            node.kind == ExplorerNodeKind.SYMLINK && !node.symlinkTarget.isNullOrBlank() -> {
                val target = node.symlinkTarget.orEmpty()
                if (target.startsWith("/")) target else ExplorerPathUtils.joinPath(ExplorerPathUtils.parentPath(node.path, "/") ?: "/", target)
            }
            else -> node.path
        }
        return "$mountId::${ExplorerPathUtils.normalizePath(resolved)}"
    }

    override fun isTraversableDirectory(node: ExplorerNode): Boolean =
        node.isDirectory || (node.kind == ExplorerNodeKind.SYMLINK && isLocalDirect && File(node.path).isDirectory)

    override fun isExcludedPath(node: ExplorerNode): Boolean =
        providerType.isLocal && store.isInsideThumbnailsRoot(node.path)

    override fun specFor(folderPath: String): MirroredThumbFolderSpec = MirroredThumbFolderSpec(
        mountId = mountId,
        providerType = providerType,
        folderPath = ExplorerPathUtils.normalizePath(folderPath),
        serverLabelOrHost = serverLabelOrHost,
        shareOrVolumeLabel = shareOrVolumeLabel
    )

    override fun sidecarReader(folderPath: String): PremadeSidecarReader? = when {
        isLocalDirect -> LocalPremadeSidecarReader(File(folderPath))
        providerType == ExplorerProviderType.SMB && smbClient != null -> smbThumbnailLaneSidecarReader(smbClient, folderPath)
        else -> explorerFsSidecarReader(folderPath)
    }

    override suspend fun importLegacyPack(spec: MirroredThumbFolderSpec, folderPath: String): Int {
        if (spec.isCryptomator) return 0
        if (isLocalDirect) return store.importAndCleanupLegacyLocalPack(File(folderPath), spec)
        if (store.resolveDbFile(spec)?.isFile == true) return 0
        val packPath = ExplorerPathUtils.joinPath(
            ExplorerPathUtils.normalizePath(folderPath),
            ExplorerSidecarFilter.PACK_FILE_NAME
        )
        val client = smbClient
        val rawBytes = if (providerType == ExplorerProviderType.SMB && client != null) {
            runCatching { client.readSmallShareFile(packPath) }
                .getOrElse { if (it is CancellationException) throw it else null }
        } else {
            runCatching {
                val st = fs.stat(packPath) ?: return@runCatching null
                if (st.isDirectory || st.sizeBytes !in 1L..FolderThumbPackCodec.MAX_PACK_SIZE_BYTES) {
                    return@runCatching null
                }
                readBoundedStream(fs, packPath, FolderThumbPackCodec.MAX_PACK_SIZE_BYTES.toInt())
            }.getOrElse { if (it is CancellationException) throw it else null }
        }
        return if (rawBytes != null && rawBytes.isNotEmpty()) {
            runCatching { store.importPackBytesReadOnly(spec, rawBytes) }.getOrDefault(0)
        } else 0
    }

    override suspend fun decodeWebp(node: ExplorerNode, lane: ThumbnailLane): ByteArray? {
        val parent = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
        return when {
            isLocalDirect -> decodeLocalDirect(node, lane, parent)
            providerType == ExplorerProviderType.SMB -> decodeSmb(node, lane, parent)?.encodedBytes
            lane == ThumbnailLane.VIDEO -> decodeStreamedVideo(node, parent)?.encodedBytes
            lane == ThumbnailLane.PHOTO -> decodeStreamedPhoto(node, parent)?.encodedBytes
            else -> null
        }
    }

    private suspend fun decodeLocalDirect(node: ExplorerNode, lane: ThumbnailLane, parent: String): ByteArray? {
        val file = File(node.path)
        if (!file.isFile) return null
        return thumbManager.withLanePermit(lane, 0L, mountId, parent, requireActiveFolderGate = false) {
            if (lane == ThumbnailLane.VIDEO) {
                // Same 6_000 ms watchdog as the SMB video path; the blocking retriever call is interruptible.
                withTimeoutOrNull(thumbManager.videoExtractTimeoutMs.takeIf { it > 0L } ?: Long.MAX_VALUE) {
                    runInterruptible(Dispatchers.IO) { LocalThumbnailWebpDecoder.decodeWebp(file, lane) }
                }
            } else {
                withContext(Dispatchers.IO) { LocalThumbnailWebpDecoder.decodeWebp(file, lane) }
            }
        }
    }

    private suspend fun decodeSmb(node: ExplorerNode, lane: ThumbnailLane, parent: String) =
        smbClient?.let { client ->
            val adapter = SmbClientThumbIoAdapter(client, thumbManager)
            if (lane == ThumbnailLane.VIDEO) {
                thumbManager.fetchOrGenerateVideoThumbnail(
                    requestEpoch = 0L, mountId = mountId, folderPath = parent, fileName = node.name,
                    virtualPath = node.path, sizeBytes = node.sizeBytes, lastModifiedMs = node.lastModifiedMs,
                    requireActiveFolderGate = false,
                    withSeekableSource = { onBeforeOpen, onChunkCheck, block ->
                        adapter.withVideoSeekableSource(
                            node = node, onBeforeOpen = onBeforeOpen, onChunkCheck = onChunkCheck,
                            checkActive = { }, block = block
                        )
                    }
                )
            } else {
                thumbManager.fetchOrGeneratePhotoProbeThumbnail(
                    requestEpoch = 0L, mountId = mountId, folderPath = parent, fileName = node.name,
                    virtualPath = node.path, sizeBytes = node.sizeBytes, lastModifiedMs = node.lastModifiedMs,
                    requireActiveFolderGate = false,
                    onFullStreamHashed = { res -> fullStreamHashes[ThumbCanonicalKeys.entryName(node.name)] = res },
                    readProbeCancellable = { onBeforeOpen, onChunkCheck ->
                        adapter.readPhotoOrPreview(node, onBeforeOpen, onChunkCheck)
                    }
                )
            }
        }

    private suspend fun decodeStreamedPhoto(node: ExplorerNode, parent: String) =
        thumbManager.fetchOrGeneratePhotoProbeThumbnail(
            requestEpoch = 0L, mountId = mountId, folderPath = parent, fileName = node.name,
            virtualPath = node.path, sizeBytes = node.sizeBytes, lastModifiedMs = node.lastModifiedMs,
            requireActiveFolderGate = false,
            onFullStreamHashed = { res -> fullStreamHashes[ThumbCanonicalKeys.entryName(node.name)] = res },
            readProbeCancellable = { onBeforeOpen, onChunkCheck ->
                if (node.sizeBytes > MAX_STREAMED_IMAGE_BYTES) return@fetchOrGeneratePhotoProbeThumbnail null
                onBeforeOpen()
                fs.openInputStream(node.path).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(thumbManager.chunkSizeBytes)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        onChunkCheck()
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_STREAMED_IMAGE_BYTES) return@fetchOrGeneratePhotoProbeThumbnail null
                        out.write(buf, 0, n)
                    }
                    val bytes = out.toByteArray()
                    PhotoProbeResult.RawSourceBytes(
                        bytes = bytes,
                        sourceSizeBytes = node.sizeBytes,
                        sourceLastModifiedMs = node.modifiedMs,
                        isCompleteFileStream = node.sizeBytes >= 0L && bytes.size.toLong() == node.sizeBytes
                    )
                }
            }
        )

    private fun smbThumbnailLaneSidecarReader(client: SmbStorageClient, folderPath: String): PremadeSidecarReader {
        val norm = ExplorerPathUtils.normalizePath(folderPath)
        fun full(rel: String) = if (norm == "/") "/$rel" else "$norm/$rel"
        return object : PremadeSidecarReader {
            override suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray? = try {
                client.readBoundedBytesCancellable(full(relativePath), maxBytes = maxBytes, isThumbnailRead = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            override suspend fun listSubdirNames(relativeDirPath: String): List<String> = try {
                client.listDirectory(full(relativeDirPath), includeHidden = true, lane = SmbSessionLane.THUMBNAIL).map { it.name }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    private suspend fun decodeStreamedVideo(node: ExplorerNode, parent: String) =
        thumbManager.fetchOrGenerateVideoThumbnail(
            requestEpoch = 0L, mountId = mountId, folderPath = parent, fileName = node.name,
            virtualPath = node.path, sizeBytes = node.sizeBytes, lastModifiedMs = node.lastModifiedMs,
            requireActiveFolderGate = false,
            withSeekableSource = { onBeforeOpen, onChunkCheck, block ->
                onBeforeOpen()
                val ra = runCatching { fs.openRandomAccess(node.path) }
                    .getOrElse { if (it is CancellationException) throw it else null }
                    ?: return@fetchOrGenerateVideoThumbnail null
                val source = object : SeekableThumbSource {
                    private val ioLock = Any()
                    private val closed = AtomicBoolean(false)
                    override val sizeBytes: Long = ra.length.takeIf { it > 0L } ?: node.sizeBytes
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                        if (closed.get() || position < 0L || length <= 0) return -1
                        synchronized(ioLock) {
                            if (closed.get()) return -1
                            return runCatching {
                                ra.seek(position)
                                ra.read(buffer, offset, length)
                            }.getOrDefault(-1)
                        }
                    }
                    override fun close() {
                        if (!closed.compareAndSet(false, true)) return
                        synchronized(ioLock) { runCatching { ra.close() } }
                    }
                }
                onChunkCheck()
                source.use { block(it) }
            }
        )

    private fun explorerFsSidecarReader(folderPath: String): PremadeSidecarReader {
        val norm = ExplorerPathUtils.normalizePath(folderPath)
        fun full(rel: String) = if (norm == "/") "/${rel.trimStart('/')}" else "$norm/${rel.trimStart('/')}"
        return object : PremadeSidecarReader {
            override suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray? = try {
                val path = full(relativePath)
                val st = fs.stat(path) ?: return null
                if (st.isDirectory || st.sizeBytes <= 0L || st.sizeBytes > maxBytes.toLong()) return null
                readBoundedStream(fs, path, maxBytes)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            override suspend fun listSubdirNames(relativeDirPath: String): List<String> = try {
                fs.listDirectory(full(relativeDirPath), includeHidden = true).map { it.name }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    private suspend fun readBoundedStream(fs: ExplorerFileSystem, path: String, maxBytes: Int): ByteArray? =
        fs.openInputStream(path).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(thumbManager.chunkSizeBytes.coerceAtLeast(16 * 1024))
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes.toLong()) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }

    private companion object {
        const val MAX_STREAMED_IMAGE_BYTES = 24L * 1024L * 1024L
    }
}
