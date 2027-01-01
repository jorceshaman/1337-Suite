package com.danielsapps.suite1337.core.explorer.thumbs

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.smb.SmbClientThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem

/**
 * Explicit thumbnail request model consumed by `explorerThumbnailImageLoader` in both
 * `RootExplorerRowItem` and `ExplorerMediaGridTile`.
 *
 * - Always allows `0 ms` [ThumbWebpMemoryCache] hits and `< 0.5 ms` local `thumbs.1337db` slice
 *   hits, **even while [isDirectoryPaginating] is `true`**.
 * - Defers all remote SMB/network decodes while [isDirectoryPaginating] is `true` so `0` SMB
 *   thumbnail handles open mid-scan.
 */
data class ExplorerThumbnailRequest(
    val node: ExplorerNode,
    val serverLabelOrHost: String = "",
    val shareOrVolumeLabel: String = "",
    val isDirectoryPaginating: Boolean = false,
    val allowRemoteDecode: Boolean = true,
    val ramOnlyDuringFling: Boolean = false,
    val readyGeneration: Long = 0L
)

class ExplorerThumbnailKeyer : Keyer<ExplorerThumbnailRequest> {
    override fun key(data: ExplorerThumbnailRequest, options: Options): String {
        val n = data.node
        val normPath = ExplorerPathUtils.normalizePath(n.path).trimEnd('/').ifEmpty { "/" }
        return "explorer_thumb:${n.mountId}:$normPath:${n.sizeBytes}:${n.lastModifiedMs}"
    }
}

/**
 * Dedicated Coil 3 [Fetcher] backed by [MirroredThumbDbStore] (`thumbs.1337db` local mirrored DBs):
 * - Zero disk writes to `cacheDir` (`CachePolicy.DISABLED`).
 * - Zero `.1337thumbs.pack` writes onto remote servers or inside local media folders.
 * - Ignores legacy `smbThumbPackEnabled = false`; respects only [isExplorerShowThumbnailsEnabled].
 */
class ExplorerThumbnailCoilFetcher(
    private val request: ExplorerThumbnailRequest,
    private val context: Context?,
    private val mirroredStore: MirroredThumbDbStore,
    private val remoteStorageCoordinator: RemoteStorageCoordinator,
    private val isExplorerShowThumbnailsEnabled: () -> Boolean
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        return try {
            val (bytes, source) = fetchBytes()
            webpResult(bytes, source)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            throw ioe
        } catch (t: Throwable) {
            throw IOException("Thumbnail fetch failed for ${request.node.name}: ${t.javaClass.simpleName}", t)
        }
    }

    internal suspend fun fetchBytes(): Pair<ByteArray, DataSource> = withContext(Dispatchers.IO) {
        if (!isExplorerShowThumbnailsEnabled()) {
            throw IOException("Explorer thumbnails disabled by user preference")
        }
        val node = request.node
        if (node.isDirectory) {
            throw IOException("No thumbnail for directory ${node.name}")
        }
        val lane = SmbThumbnailPackManager.classifyThumbnailLane(node)
            ?: throw IOException("Unsupported thumbnail type: ${node.name}")

        val canonicalMountId = if (!node.providerType.isLocal) {
            remoteStorageCoordinator.resolveCanonicalMountId(node.mountId) ?: node.mountId
        } else node.mountId
        val coordLabel = if (!node.providerType.isLocal) {
            remoteStorageCoordinator.serverLabelForMountId(canonicalMountId)
        } else ""
        val strippedCallerLabel = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(request.serverLabelOrHost)
        val serverLabel = coordLabel.takeIf { it.isNotBlank() && !it.equals(canonicalMountId, ignoreCase = true) }
            ?: strippedCallerLabel.ifBlank { coordLabel }
        val shareOrVol = if (node.providerType == ExplorerProviderType.SAF_TREE) request.shareOrVolumeLabel else ""
        val parentPath = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
        val spec = MirroredThumbFolderSpec(
            mountId = canonicalMountId,
            providerType = node.providerType,
            folderPath = parentPath,
            serverLabelOrHost = serverLabel,
            shareOrVolumeLabel = shareOrVol
        )

        // 0. Always serve 0 ms RAM hits even while flinging or paginating.
        mirroredStore.readRamOnlyWebpSync(spec, node.name, node.sizeBytes, node.lastModifiedMs)
            ?.let { return@withContext it to DataSource.MEMORY }

        if (request.ramOnlyDuringFling) {
            throw IOException("Deferred disk/network thumbnail during fast fling")
        }

        // 1. Always serve < 0.5 ms local thumbs.1337db slice (even while paginating!).
        mirroredStore.readThumbnailWebpSync(spec, node.name, node.sizeBytes, node.lastModifiedMs)
            ?.let { return@withContext it to DataSource.MEMORY }

        if (spec.isCryptomator) {
            throw IOException("Cryptomator thumbnails are RAM-only and not yet decoded")
        }

        // 2. Local direct files: decode 256x256 WebP and persist into local <ThumbRoot>/Local/.../thumbs.1337db.
        if (node.providerType == ExplorerProviderType.LOCAL_DIRECT && node.path.startsWith("/")) {
            val file = File(node.path)
            if (!file.isFile) throw IOException("Local file missing: ${node.path}")
            val parentDir = file.parentFile
            if (parentDir != null) {
                importLegacyLocalPackOnce(parentDir, spec)
            }
            val webpBytes = remoteStorageCoordinator.thumbPackManager.folderScheduler
                .runSingleFlightStandalone(node.mountId, node.path) {
                    // Single-flight shared with RecursiveFolderThumbnailGenerator: a folder that the recursive
                    // sweep is processing is never decoded twice and thumbs.1337db is only appended under its lock.
                    mirroredStore.readThumbnailWebpSync(spec, node.name, node.sizeBytes, node.lastModifiedMs)
                        ?: LocalThumbnailWebpDecoder.decodeWebp(file, lane)?.also { decoded ->
                            val dims = FolderThumbPackCodec.parseImageDimensions(decoded) ?: (256 to 256)
                            mirroredStore.upsertEntries(
                                spec,
                                listOf(
                                    PackWriteItem(
                                        fileName = node.name,
                                        sourceSizeBytes = node.sizeBytes,
                                        sourceModifiedMs = node.lastModifiedMs,
                                        width = dims.first,
                                        height = dims.second,
                                        format = ThumbPackFormatCode.WEBP,
                                        encodedBytes = decoded
                                    )
                                )
                            )
                        }
                } ?: throw IOException("Unable to decode local thumbnail: ${node.name}")
            return@withContext webpBytes to DataSource.DISK
        }

        // 3. Remote files: strictly defer while directory pagination is running.
        if (!node.providerType.isLocal) {
            if (request.isDirectoryPaginating || !request.allowRemoteDecode) {
                throw IOException("Remote thumbnail deferred until directory pagination finishes")
            }
            val thumbManager = remoteStorageCoordinator.thumbPackManager
            val scheduler = thumbManager.folderScheduler
            val parentFolder = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
            val activeEpoch = thumbManager.currentEpochForFolder(node.mountId, parentFolder)
                ?.takeIf { thumbManager.isRequestStillActive(it, node.mountId, parentFolder) }
            if (activeEpoch != null) {
                val joined = scheduler.awaitOrPromoteInFlight(node.mountId, node.path)
                if (joined.found && joined.bytes != null) {
                    return@withContext joined.bytes to DataSource.NETWORK
                }
                mirroredStore.readThumbnailWebpSync(spec, node.name, node.sizeBytes, node.lastModifiedMs)
                    ?.let { return@withContext it to DataSource.MEMORY }
            }

            if (node.providerType == ExplorerProviderType.SMB) {
                SmbTransferActivity.awaitQuiet(node.mountId)
            }
            val produced = scheduler.runSingleFlightStandalone(node.mountId, node.path) {
                decodeRemoteThumbnail(node, spec, lane, thumbManager, activeEpoch)
            } ?: throw IOException("Remote thumbnail unavailable for ${node.name}")

            return@withContext produced to DataSource.NETWORK
        }

        throw IOException("Thumbnail source unsupported for provider ${node.providerType}")
    }

    private suspend fun decodeRemoteThumbnail(
        node: ExplorerNode,
        spec: MirroredThumbFolderSpec,
        lane: ThumbnailLane,
        thumbManager: SmbThumbnailPackManager,
        activeEpoch: Long?
    ): ByteArray? {
        val parentFolder = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
        val entry: SmbThumbnailPackCache.ThumbEntry? = if (com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec.isLayerProjectFileName(node.name)) {
            val preview = runCatching {
                val parsed = RemoteStreamUri.parse(node.uriString)
                val stream = if (parsed != null) remoteStorageCoordinator.openInputStreamForParsedUri(parsed, 0L)
                else remoteStorageCoordinator.fileSystemForMountId(node.mountId)?.openInputStream(node.path)
                stream?.use { com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec.extractPreviewWebp(it) }
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            val dims = FolderThumbPackCodec.parseImageDimensions(preview) ?: (256 to 256)
            SmbThumbnailPackCache.ThumbEntry(
                fileName = node.name,
                sourceSizeBytes = node.sizeBytes,
                sourceLastModifiedMs = node.lastModifiedMs,
                width = dims.first,
                height = dims.second,
                format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                encodedBytes = preview
            )
        } else if (node.providerType == ExplorerProviderType.SMB) {
            val smbClient = remoteStorageCoordinator.smbClientForMountId(node.mountId) ?: return null
            val adapter = SmbClientThumbIoAdapter(smbClient, thumbManager)
            if (lane == ThumbnailLane.VIDEO) {
                thumbManager.fetchOrGenerateVideoThumbnail(
                    requestEpoch = activeEpoch ?: 0L,
                    mountId = node.mountId,
                    folderPath = parentFolder,
                    fileName = node.name,
                    virtualPath = node.path,
                    sizeBytes = node.sizeBytes,
                    lastModifiedMs = node.lastModifiedMs,
                    requireActiveFolderGate = activeEpoch != null,
                    withSeekableSource = { onBeforeOpen, onChunkCheck, block ->
                        adapter.withVideoSeekableSource(
                            node = node,
                            onBeforeOpen = onBeforeOpen,
                            onChunkCheck = onChunkCheck,
                            checkActive = {
                                if (activeEpoch != null && !thumbManager.isRequestStillActive(activeEpoch, node.mountId, parentFolder)) {
                                    throw CancellationException("Video thumbnail superseded")
                                }
                            },
                            block = block
                        )
                    }
                )
            } else {
                thumbManager.fetchOrGeneratePhotoProbeThumbnail(
                    requestEpoch = activeEpoch ?: 0L,
                    mountId = node.mountId,
                    folderPath = parentFolder,
                    fileName = node.name,
                    virtualPath = node.path,
                    sizeBytes = node.sizeBytes,
                    lastModifiedMs = node.lastModifiedMs,
                    requireActiveFolderGate = activeEpoch != null,
                    readProbeCancellable = { onBeforeOpen, onChunkCheck ->
                        adapter.readPhotoOrPreview(node, onBeforeOpen, onChunkCheck)
                    }
                )
            }
        } else if (lane == ThumbnailLane.PHOTO) {
            val fs = remoteStorageCoordinator.fileSystemForMountId(node.mountId) ?: return null
            val parsed = RemoteStreamUri.parse(node.uriString) ?: return null
            thumbManager.fetchOrGeneratePhotoThumbnail(
                requestEpoch = activeEpoch ?: 0L,
                mountId = node.mountId,
                folderPath = parentFolder,
                fileName = node.name,
                virtualPath = node.path,
                sizeBytes = node.sizeBytes,
                lastModifiedMs = node.lastModifiedMs,
                readSourceCancellable = { onBeforeOpen, onChunkCheck ->
                    if (node.sizeBytes > MAX_REMOTE_IMAGE_BYTES) return@fetchOrGeneratePhotoThumbnail null
                    onBeforeOpen()
                    remoteStorageCoordinator.openInputStreamForParsedUri(parsed, offsetBytes = 0L).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(thumbManager.chunkSizeBytes)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            onChunkCheck()
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_REMOTE_IMAGE_BYTES) return@fetchOrGeneratePhotoThumbnail null
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                }
            )
        } else {
            null
        }
        val finalEntry = entry ?: return null
        mirroredStore.upsertEntries(
            spec,
            listOf(
                PackWriteItem(
                    fileName = node.name,
                    sourceSizeBytes = finalEntry.sourceSizeBytes.takeIf { it >= 0L } ?: node.sizeBytes,
                    sourceModifiedMs = finalEntry.sourceLastModifiedMs.takeIf { it > 0L } ?: node.lastModifiedMs,
                    width = finalEntry.width,
                    height = finalEntry.height,
                    format = ThumbPackFormatCode.WEBP,
                    encodedBytes = finalEntry.encodedBytes
                )
            )
        )
        thumbManager.notifyThumbReady(node.mountId, parentFolder, node.path)
        return finalEntry.encodedBytes
    }

    private suspend fun importLegacyLocalPackOnce(parentDir: File, spec: MirroredThumbFolderSpec) {
        val key = parentDir.absolutePath
        if (!importedLegacyDirs.add(key)) return
        runCatching { mirroredStore.importAndCleanupLegacyLocalPack(parentDir, spec) }
    }

    private fun webpResult(bytes: ByteArray, source: DataSource): SourceFetchResult {
        val buf = Buffer().write(bytes)
        return SourceFetchResult(
            source = ImageSource(source = buf, fileSystem = FileSystem.SYSTEM),
            mimeType = "image/webp",
            dataSource = source
        )
    }

    class Factory(
        private val context: Context?,
        private val mirroredStore: MirroredThumbDbStore,
        private val remoteStorageCoordinator: RemoteStorageCoordinator,
        private val isExplorerShowThumbnailsEnabled: () -> Boolean
    ) : Fetcher.Factory<ExplorerThumbnailRequest> {
        override fun create(
            data: ExplorerThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = ExplorerThumbnailCoilFetcher(
            request = data,
            context = context,
            mirroredStore = mirroredStore,
            remoteStorageCoordinator = remoteStorageCoordinator,
            isExplorerShowThumbnailsEnabled = isExplorerShowThumbnailsEnabled
        )
    }

    companion object {
        private const val MAX_REMOTE_IMAGE_BYTES = 20L * 1024L * 1024L
        private val importedLegacyDirs = ConcurrentHashMap.newKeySet<String>()
    }
}
