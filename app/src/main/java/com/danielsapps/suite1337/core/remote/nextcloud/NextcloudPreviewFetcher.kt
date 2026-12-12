package com.danielsapps.suite1337.core.remote.nextcloud

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import okio.Buffer
import okio.FileSystem
import okio.buffer
import okio.sink

data class NextcloudPreviewRequest(
    val fileId: String,
    val width: Int = 256,
    val height: Int = 256,
    val aspectMaintain: Boolean = true,
    val etag: String? = null
) {
    /**
     * Pure opaque cache key strictly free of endpoint URLs, usernames, or secrets.
     */
    val cacheKey: String
        get() = "$CACHE_KEY_PREFIX$fileId:${width}x${height}:${etag.orEmpty()}"

    companion object {
        const val CACHE_KEY_PREFIX = "nextcloud_preview:"
    }
}

class NextcloudPreviewKeyer : Keyer<NextcloudPreviewRequest> {
    override fun key(data: NextcloudPreviewRequest, options: Options): String = data.cacheKey
}

/**
 * Isolated Coil 3 [Fetcher] loading Nextcloud previews (`/index.php/core/preview?fileId=<id>&x=256&y=256&a=1`)
 * exclusively on the remote [ImageLoader]. Never registered on the offline local gallery [ImageLoader].
 */
class NextcloudPreviewFetcher(
    private val data: NextcloudPreviewRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val ocsClient: NextcloudOcsClient
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val cacheKey = options.diskCacheKey ?: data.cacheKey
        val diskCache = imageLoader.diskCache

        if (options.diskCachePolicy.readEnabled && diskCache != null) {
            diskCache.openSnapshot(cacheKey)?.let { snapshot ->
                return SourceFetchResult(
                    source = ImageSource(
                        file = snapshot.data,
                        fileSystem = diskCache.fileSystem,
                        diskCacheKey = cacheKey,
                        closeable = snapshot
                    ),
                    mimeType = null,
                    dataSource = DataSource.DISK
                )
            }
        }

        return ocsClient.fetchPreviewStream(
            fileId = data.fileId,
            width = data.width,
            height = data.height,
            aspectMaintain = data.aspectMaintain
        ) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchPreviewStream SourceFetchResult(
                        source = ImageSource(
                            file = snapshot.data,
                            fileSystem = diskCache.fileSystem,
                            diskCacheKey = cacheKey,
                            closeable = snapshot
                        ),
                        mimeType = contentType,
                        dataSource = DataSource.NETWORK
                    )
                }
            }

            val buffer = Buffer()
            stream.use { input ->
                val chunk = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    if (read > 0) buffer.write(chunk, 0, read)
                }
            }
            SourceFetchResult(
                source = ImageSource(
                    source = buffer,
                    fileSystem = FileSystem.SYSTEM
                ),
                mimeType = contentType,
                dataSource = DataSource.NETWORK
            )
        }
    }

    private fun writeToDiskCache(
        diskCache: DiskCache,
        cacheKey: String,
        stream: java.io.InputStream
    ): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                val chunk = ByteArray(32 * 1024)
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (read > 0) sink.write(chunk, 0, read)
                }
                sink.flush()
            }
            editor.commitAndOpenSnapshot()
        } catch (t: Throwable) {
            runCatching { editor.abort() }
            throw t
        }
    }

    class Factory(
        private val ocsClient: NextcloudOcsClient
    ) : Fetcher.Factory<NextcloudPreviewRequest> {
        override fun create(
            data: NextcloudPreviewRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = NextcloudPreviewFetcher(
            data = data,
            options = options,
            imageLoader = imageLoader,
            ocsClient = ocsClient
        )
    }
}

object NextcloudPreviewCacheHygiene {
    fun evictAll(imageLoader: ImageLoader) {
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter { it.key.contains(NextcloudPreviewRequest.CACHE_KEY_PREFIX) }
                .forEach { mem.remove(it) }
        }
        runCatching {
            imageLoader.diskCache?.clear()
        }
    }
}
