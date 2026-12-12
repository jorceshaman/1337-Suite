package com.danielsapps.suite1337.core.remote

import android.net.Uri
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerFsThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.SmbFolderThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbCanonicalKeys
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackStorageBackend
import com.danielsapps.suite1337.core.remote.smb.SmbClientThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.remote.streaming.ParsedRemoteStreamUri
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
/**
 * Stable Coil 3 cache keyer exclusively for Suite1337 virtual remote Explorer URIs
 * (`smb://`, `sftp://`, `ftps://`, `webdav://`), never containing credentials and never
 * intercepting local `file://` / `content://` or arbitrary `http(s)://` URLs.
 */
class RemoteExplorerCoilKeyer : Keyer<Any> {
    override fun key(data: Any, options: Options): String? {
        val raw = extractRemoteUriString(data) ?: return null
        val parsed = RemoteStreamUri.parse(raw) ?: return null
        return "remote_explorer:${RemoteStreamUri.schemeFor(parsed.providerType)}://${parsed.mountId}${parsed.virtualPath}"
    }
}

/**
 * Coil 3 [Fetcher] strictly scoped to virtual remote Explorer URIs (`smb://`, `sftp://`,
 * `ftps://`, `webdav://`). Never touches `cacheDir`: every hit is returned as an
 * `ImageSource(okio.Buffer)` [SourceFetchResult] straight from RAM.
 *
 * Resolution order (keys are canonical `(parentFolder, decodedEntryName)` so `%20` in the Coil URI
 * matches raw `shot 1.jpg` entries written by [SmbThumbnailFolderScheduler]):
 * 1. Shared in-memory WebP LRU of `UniversalFolderThumbPackStore` (`0 ms`).
 * 2. In-folder `.1337thumbs.pack` v2 index/slice (interactive SMB lane, outside the file-transfer slots).
 * 3. Single-flight join with the active folder sweep (promotes Tier 1/2 -> Tier 0) or, on a miss, a direct
 *    decode on `SmbSessionLane.INTERACTIVE` whose WebP bytes are queued for the next v2 EOF append.
 */
class RemoteExplorerCoilFetcher(
    private val parsed: ParsedRemoteStreamUri,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val coordinator: RemoteStorageCoordinator
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val thumbManager = coordinator.thumbPackManager
        val scheduler = thumbManager.folderScheduler
        val store = coordinator.universalThumbPackStore
        val parentFolder = ExplorerPathUtils.parentPath(parsed.virtualPath, "/") ?: "/"
        val fileName = ThumbCanonicalKeys.entryName(parsed.virtualPath.substringAfterLast('/'))
        val mime = ExplorerPathUtils.guessMimeType(fileName, isDirectory = false)
        val lane = SmbThumbnailPackManager.classifyThumbnailLane(fileName = fileName, mimeType = mime)
            ?: throw IOException("Direct remote Coil fetch skipped for non-media MIME: $mime")
        val folderKey = ThumbCanonicalKeys.folderKey(parsed.mountId, parentFolder)
        val registeredMeta = scheduler.registeredMetaFor(parsed.mountId, parsed.virtualPath)
        val expectedSize = registeredMeta?.first ?: -1L
        val expectedMtime = registeredMeta?.second ?: 0L

        // 1. Shared in-memory WebP LRU (0 ms, zero I/O).
        store.getWebpImmediate(folderKey, fileName, expectedSize, expectedMtime)?.let { return@withContext bufferResult(it) }

        // 2. Local mirrored thumbs.1337db slice (< 0.5 ms, zero remote .1337thumbs.pack writes).
        val mirroredStore = coordinator.mirroredThumbDbStore
        val mirroredSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
            mountId = parsed.mountId,
            providerType = parsed.providerType,
            folderPath = parentFolder,
            serverLabelOrHost = coordinator.serverLabelForMountId(parsed.mountId)
        )
        mirroredStore.readThumbnailWebpSync(mirroredSpec, fileName, expectedSize, expectedMtime)?.let {
            return@withContext bufferResult(it)
        }

        val activeEpoch = thumbManager.currentEpochForFolder(parsed.mountId, parentFolder)
            ?.takeIf { thumbManager.isRequestStillActive(it, parsed.mountId, parentFolder) }
        if (activeEpoch != null) {
            // 3. Join/promote the active folder sweep's single-flight Deferred<ByteArray?>.
            val joined = scheduler.awaitOrPromoteInFlight(parsed.mountId, parsed.virtualPath)
            if (joined.found && joined.bytes != null) {
                return@withContext bufferResult(joined.bytes)
            }
            store.getWebpImmediate(folderKey, fileName, expectedSize, expectedMtime)?.let {
                return@withContext bufferResult(it)
            }
        }

        val fs = coordinator.fileSystemForMountId(parsed.mountId)
            ?: throw IOException("Remote FileSystem unavailable for mountId '${parsed.mountId}'")

        // 4. Direct single-flight decode on SmbSessionLane.INTERACTIVE (never blocks on a missing sweep).
        val requireGate = activeEpoch != null
        val effectiveEpoch = activeEpoch ?: 0L
        var producedEntry: SmbThumbnailPackCache.ThumbEntry? = null
        val standaloneBytes = scheduler.runSingleFlightStandalone(parsed.mountId, parsed.virtualPath) {
            producedEntry = decodeStandalone(
                thumbManager = thumbManager,
                fs = fs,
                lane = lane,
                fileName = fileName,
                parentFolder = parentFolder,
                mime = mime,
                requestEpoch = effectiveEpoch,
                requireActiveFolderGate = requireGate,
                expectedSize = expectedSize,
                expectedMtime = expectedMtime
            )
            producedEntry?.encodedBytes
        } ?: throw IOException("Remote thumbnail unavailable for ${parsed.virtualPath}")

        val entry = producedEntry
        val srcSize = entry?.sourceSizeBytes ?: expectedSize
        val srcMtime = entry?.sourceLastModifiedMs ?: expectedMtime
        store.putWebpImmediate(folderKey, fileName, srcSize, srcMtime, standaloneBytes)
        if (entry != null && srcSize >= 0L && srcMtime > 0L) {
            mirroredStore.upsertEntries(
                mirroredSpec,
                listOf(
                    PackWriteItem(
                        fileName = fileName, sourceSizeBytes = srcSize, sourceModifiedMs = srcMtime,
                        width = entry.width, height = entry.height, format = ThumbPackFormatCode.WEBP,
                        encodedBytes = standaloneBytes
                    )
                )
            )
        }
        thumbManager.notifyThumbReady(parsed.mountId, parentFolder, parsed.virtualPath)
        bufferResult(standaloneBytes)
    }

    private fun packBackendFor(parentFolder: String): ThumbPackStorageBackend? =
        if (parsed.providerType == ExplorerProviderType.SMB) {
            coordinator.smbClientForMountId(parsed.mountId)?.let { SmbFolderThumbPackBackend(it, parentFolder) }
        } else {
            coordinator.fileSystemForMountId(parsed.mountId)?.let { ExplorerFsThumbPackBackend(it, parentFolder) }
        }

    /** Waits up to ~1 s for the Explorer tab to register this folder's epoch; never a silent cancellation. */
    private suspend fun awaitFolderEpoch(thumbManager: SmbThumbnailPackManager, parentFolder: String): Long? {
        repeat(EPOCH_POLL_ATTEMPTS) {
            thumbManager.currentEpochForFolder(parsed.mountId, parentFolder)?.let { return it }
            currentCoroutineContext().ensureActive()
            delay(EPOCH_POLL_MS)
        }
        return thumbManager.currentEpochForFolder(parsed.mountId, parentFolder)
    }

    private suspend fun decodeStandalone(
        thumbManager: SmbThumbnailPackManager,
        fs: ExplorerFileSystem,
        lane: ThumbnailLane,
        fileName: String,
        parentFolder: String,
        mime: String,
        requestEpoch: Long,
        requireActiveFolderGate: Boolean,
        expectedSize: Long,
        expectedMtime: Long
    ): SmbThumbnailPackCache.ThumbEntry? {
        if (parsed.providerType == ExplorerProviderType.SMB) {
            val smbClient = coordinator.smbClientForMountId(parsed.mountId) ?: return null
            val adapter = SmbClientThumbIoAdapter(smbClient, thumbManager)
            val stubNode = ExplorerNode(
                mountId = parsed.mountId, providerType = parsed.providerType, path = parsed.virtualPath,
                name = fileName, kind = ExplorerNodeKind.FILE, sizeBytes = expectedSize.coerceAtLeast(0L),
                lastModifiedMs = expectedMtime, mimeType = mime,
                extension = ExplorerPathUtils.splitStemAndExtension(fileName, isDirectory = false).second,
                uriString = RemoteStreamUri.build(parsed.providerType, parsed.mountId, parsed.virtualPath),
                isHidden = fileName.startsWith(".")
            )
            return if (lane == ThumbnailLane.VIDEO) {
                thumbManager.fetchOrGenerateVideoThumbnail(
                    requestEpoch = requestEpoch, mountId = parsed.mountId, folderPath = parentFolder,
                    fileName = fileName, virtualPath = parsed.virtualPath,
                    sizeBytes = expectedSize, lastModifiedMs = expectedMtime,
                    requireActiveFolderGate = requireActiveFolderGate,
                    withSeekableSource = { onBeforeOpen, onChunkCheck, block ->
                        adapter.withVideoSeekableSource(
                            node = stubNode, onBeforeOpen = onBeforeOpen, onChunkCheck = onChunkCheck,
                            checkActive = {
                                if (requireActiveFolderGate && !thumbManager.isRequestStillActive(requestEpoch, parsed.mountId, parentFolder)) {
                                    throw CancellationException("Video thumbnail superseded for $parentFolder")
                                }
                            },
                            block = block
                        )
                    }
                )
            } else {
                thumbManager.fetchOrGeneratePhotoProbeThumbnail(
                    requestEpoch = requestEpoch, mountId = parsed.mountId, folderPath = parentFolder,
                    fileName = fileName, virtualPath = parsed.virtualPath,
                    sizeBytes = expectedSize, lastModifiedMs = expectedMtime,
                    requireActiveFolderGate = requireActiveFolderGate,
                    readProbeCancellable = { onBeforeOpen, onChunkCheck ->
                        adapter.readPhotoOrPreview(stubNode, onBeforeOpen, onChunkCheck)
                    }
                )
            }
        }
        if (lane != ThumbnailLane.PHOTO) return null
        return thumbManager.fetchOrGeneratePhotoThumbnail(
            requestEpoch = requestEpoch, mountId = parsed.mountId, folderPath = parentFolder,
            fileName = fileName, virtualPath = parsed.virtualPath, sizeBytes = -1L, lastModifiedMs = 0L,
            readSourceCancellable = { onBeforeOpen, onChunkCheck ->
                val node = fs.stat(parsed.virtualPath) ?: return@fetchOrGeneratePhotoThumbnail null
                if (node.isDirectory || node.sizeBytes > MAX_DIRECT_COIL_IMAGE_BYTES) {
                    return@fetchOrGeneratePhotoThumbnail null
                }
                onBeforeOpen()
                coordinator.openInputStreamForParsedUri(parsed, offsetBytes = 0L).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(thumbManager.chunkSizeBytes)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        onChunkCheck()
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_DIRECT_COIL_IMAGE_BYTES) {
                            throw IOException("Remote image stream exceeded $MAX_DIRECT_COIL_IMAGE_BYTES bytes")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }
        )
    }

    /** Zero-`cacheDir` result: the WebP bytes are served as an `okio.Buffer` source straight from RAM. */
    private fun bufferResult(bytes: ByteArray): SourceFetchResult =
        SourceFetchResult(
            source = ImageSource(source = Buffer().write(bytes), fileSystem = FileSystem.SYSTEM),
            mimeType = null,
            dataSource = DataSource.MEMORY
        )
    class Factory(
        private val coordinator: RemoteStorageCoordinator
    ) : Fetcher.Factory<Any> {
        override fun create(data: Any, options: Options, imageLoader: ImageLoader): Fetcher? {
            val raw = extractRemoteUriString(data) ?: return null
            val parsed = RemoteStreamUri.parse(raw) ?: return null
            return RemoteExplorerCoilFetcher(
                parsed = parsed,
                options = options,
                imageLoader = imageLoader,
                coordinator = coordinator
            )
        }
    }

    companion object {
        private const val MAX_DIRECT_COIL_IMAGE_BYTES = 24L * 1024L * 1024L
        private const val STANDALONE_APPEND_BATCH = 12
        private const val EPOCH_POLL_ATTEMPTS = 10
        private const val EPOCH_POLL_MS = 100L
    }
}

private fun extractRemoteUriString(data: Any): String? = when (data) {
    is String -> data
    is Uri -> data.toString()
    is coil3.Uri -> data.toString()
    else -> null
}?.takeIf { RemoteStreamUri.isRemoteUriString(it) }
