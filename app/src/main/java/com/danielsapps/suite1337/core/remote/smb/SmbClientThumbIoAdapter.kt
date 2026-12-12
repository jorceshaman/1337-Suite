package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.security.Hashing
import java.io.File
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Production SMB adapter implementing `64 KiB` EXIF/RAW header probes & `256 KiB` seekable video reads. */
class SmbClientThumbIoAdapter(
    internal val smbClient: SmbStorageClient,
    private val packManager: SmbThumbnailPackManager
) : FolderThumbIoAdapter {

    override suspend fun readPackBytes(
        folderPath: String,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit
    ): ByteArray? {
        val packPath = SmbThumbnailPackCache.packPathInFolder(folderPath)
        return packManager.withSmbCreditRetry {
            smbClient.readBoundedBytesCancellable(
                virtualPath = packPath,
                maxBytes = SmbThumbnailPackCache.MAX_PACK_SIZE_BYTES,
                chunkBytes = packManager.chunkSizeBytes,
                onBeforeOpen = onBeforeOpen,
                onChunkCheck = onChunkCheck,
                isThumbnailRead = true
            )
        }
    }

    override suspend fun readPhotoOrPreview(
        node: ExplorerNode,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit
    ): PhotoProbeResult? = packManager.withSmbCreditRetry {
        smbClient.withThumbnailSmbFile(
            virtualPath = node.path,
            onBeforeOpen = onBeforeOpen
        ) { smbFile, fileLength, maxReadStep ->
            if (fileLength <= 0L) return@withThumbnailSmbFile null
            val probeLen = min(packManager.headerProbeSizeBytes.toLong(), fileLength).toInt()
            val headerBuf = ByteArray(probeLen)
            var offset = 0
            while (offset < probeLen) {
                currentCoroutineContext().ensureActive()
                onChunkCheck()
                val want = min(probeLen - offset, maxReadStep)
                val read = smbFile.read(headerBuf, offset.toLong(), offset, want)
                if (read <= 0) break
                offset += read
            }
            val actualHeader = if (offset == headerBuf.size) headerBuf else headerBuf.copyOf(offset)
            if (actualHeader.isEmpty()) return@withThumbnailSmbFile null

            val effectiveSize = if (node.sizeBytes > 0L) node.sizeBytes else fileLength
            val effectiveMtime = if (node.lastModifiedMs > 0L) {
                node.lastModifiedMs
            } else {
                runCatching {
                    smbFile.fileInformation.basicInformation.lastWriteTime?.toEpochMillis() ?: 0L
                }.getOrDefault(0L)
            }

            if (fileLength <= packManager.headerProbeSizeBytes.toLong()) {
                return@withThumbnailSmbFile PhotoProbeResult.RawSourceBytes(
                    bytes = actualHeader,
                    sourceSizeBytes = effectiveSize,
                    sourceLastModifiedMs = effectiveMtime,
                    isCompleteFileStream = actualHeader.size.toLong() == fileLength
                )
            }

            val embeddedPreview = SmbThumbnailPackManager.extractEmbeddedJpegPreview(actualHeader)
            if (embeddedPreview != null) {
                val encoded = packManager.encoder.encode(
                    sourceBytes = embeddedPreview,
                    fileName = node.name,
                    sourceSizeBytes = effectiveSize,
                    sourceLastModifiedMs = effectiveMtime,
                    maxEdgePx = SmbThumbnailPackManager.TARGET_EDGE_PX
                )
                if (encoded != null) {
                    packManager.headerProbeHitCount.incrementAndGet()
                    return@withThumbnailSmbFile PhotoProbeResult.EncodedEntry(encoded)
                }
            }

            val step = min(packManager.chunkSizeBytes.coerceAtLeast(16 * 1024), maxReadStep)
            val headerDims = SmbThumbnailExtractors.ImageHeaderBoundsProber.probeDimensions(actualHeader)
            val fullReadCap = min(packManager.maxSourceBytes, LARGE_IMAGE_FULL_READ_CAP_BYTES).toLong()
            if (fileLength > fullReadCap || (headerDims != null && headerDims.first.toLong() * headerDims.second.toLong() > LARGE_IMAGE_PIXEL_CAP)) {
                val rawScanCap = min(LARGE_RAW_PREVIEW_SCAN_BYTES.toLong(), fileLength).toInt()
                val prefix = ByteArray(rawScanCap)
                System.arraycopy(actualHeader, 0, prefix, 0, actualHeader.size)
                var pos = actualHeader.size
                while (pos < rawScanCap) {
                    currentCoroutineContext().ensureActive()
                    onChunkCheck()
                    val want = min(step, rawScanCap - pos)
                    val read = smbFile.read(prefix, pos.toLong(), pos, want)
                    if (read <= 0) break
                    pos += read
                }
                val scanned = if (pos == prefix.size) prefix else prefix.copyOf(pos)
                val largerPreview = SmbThumbnailPackManager.extractEmbeddedJpegPreview(scanned)
                    ?: return@withThumbnailSmbFile null
                val encoded = packManager.encoder.encode(
                    sourceBytes = largerPreview,
                    fileName = node.name,
                    sourceSizeBytes = effectiveSize,
                    sourceLastModifiedMs = effectiveMtime,
                    maxEdgePx = SmbThumbnailPackManager.TARGET_EDGE_PX
                ) ?: return@withThumbnailSmbFile null
                packManager.headerProbeHitCount.incrementAndGet()
                return@withThumbnailSmbFile PhotoProbeResult.EncodedEntry(encoded)
            }

            val fullBuf = ByteArray(fileLength.toInt())
            System.arraycopy(actualHeader, 0, fullBuf, 0, actualHeader.size)
            var pos = actualHeader.size
            while (pos < fullBuf.size) {
                currentCoroutineContext().ensureActive()
                onChunkCheck()
                val want = min(step, fullBuf.size - pos)
                val read = smbFile.read(fullBuf, pos.toLong(), pos, want)
                if (read <= 0) break
                pos += read
            }
            val payload = if (pos == fullBuf.size) fullBuf else fullBuf.copyOf(pos)
            PhotoProbeResult.RawSourceBytes(
                bytes = payload,
                sourceSizeBytes = effectiveSize,
                sourceLastModifiedMs = effectiveMtime,
                isCompleteFileStream = payload.size.toLong() == fileLength
            )
        }
    }

    override suspend fun <T> withVideoSeekableSource(
        node: ExplorerNode,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit,
        checkActive: () -> Unit,
        block: suspend (SeekableThumbSource) -> T
    ): T? = packManager.withSmbCreditRetry {
        smbClient.withThumbnailSmbFile(
            virtualPath = node.path,
            onBeforeOpen = onBeforeOpen
        ) { smbFile, fileLength, maxReadStep ->
            if (fileLength <= 0L) return@withThumbnailSmbFile null
            val pageSize = min(packManager.chunkSizeBytes.coerceAtLeast(16 * 1024), maxReadStep)
            val source = PagedSmbSeekableThumbSource(
                smbFile = smbFile,
                sizeBytes = fileLength,
                pageSize = pageSize,
                backoffMs = packManager.creditRetryBackoffMs,
                checkActive = checkActive,
                onChunkRead = { packManager.chunkChecksPassed.incrementAndGet() },
                onCreditRetry = { packManager.creditRetryCount.incrementAndGet() }
            )
            onChunkCheck()
            source.use { block(it) }
        }
    }

    override suspend fun writePackAtomic(
        folderPath: String,
        packBytes: ByteArray,
        onBeforeCommitCheck: suspend () -> Unit,
        onAccessDenied: () -> Unit
    ): Boolean = smbClient.writeThumbPackAtomic(
        folderVirtualPath = folderPath,
        packBytes = packBytes,
        onBeforeCommitCheck = onBeforeCommitCheck,
        onAccessDenied = onAccessDenied
    )

    override fun mirrorPackLocally(folderPath: String, pack: SmbThumbnailPackCache.ParsedPack) {
        if (!packManager.enableLegacyAppCacheWrites) return
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        runCatching {
            val bytes = SmbThumbnailPackCache.encodePack(pack)
            val dir = File(
                packManager.localThumbCacheDir.parentFile ?: packManager.localThumbCacheDir,
                "smb_thumb_packs/packs"
            )
            if (!dir.exists()) dir.mkdirs()
            val target = File(
                dir,
                "${Hashing.sha256Hex("${smbClient.mountId}::$normFolder")}${SmbThumbnailPackCache.PACK_FILE_NAME}"
            )
            val tmp = File(dir, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val LARGE_RAW_PREVIEW_SCAN_BYTES = 1024 * 1024
        internal const val LARGE_IMAGE_FULL_READ_CAP_BYTES = 16 * 1024 * 1024
        internal const val LARGE_IMAGE_PIXEL_CAP = 120_000_000L
    }
}
