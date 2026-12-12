package com.danielsapps.suite1337.core.remote.immich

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

/**
 * Stable Coil 3 cache keyer for [ImmichThumbnailRequest] keyed purely on `assetId` and `size`
 * (never endpoint URLs or credentials).
 */
class ImmichThumbnailKeyer : Keyer<ImmichThumbnailRequest> {
    override fun key(data: ImmichThumbnailRequest, options: Options): String = data.cacheKey
}

/**
 * Authenticated Coil 3 [Fetcher] streaming Immich thumbnails and previews using
 * [ImmichApiClient] (`x-api-key` or `Authorization: Bearer`) and writing through Coil's existing
 * `gallery_thumb_cache` [DiskCache] without leaking secrets in URLs, cache keys, or logs.
 */
class ImmichCoilFetcher(
    private val data: ImmichThumbnailRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val apiClient: ImmichApiClient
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

        return apiClient.fetchThumbnailStream(
            assetId = data.assetId,
            size = data.size
        ) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchThumbnailStream SourceFetchResult(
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
                    if (read > 0) {
                        buffer.write(chunk, 0, read)
                    }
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
                    if (read > 0) {
                        sink.write(chunk, 0, read)
                    }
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
        private val apiClient: ImmichApiClient
    ) : Fetcher.Factory<ImmichThumbnailRequest> {
        override fun create(
            data: ImmichThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher {
            return ImmichCoilFetcher(
                data = data,
                options = options,
                imageLoader = imageLoader,
                apiClient = apiClient
            )
        }
    }
}

/**
 * Cache hygiene helpers for evicting deleted or logged-out Immich thumbnails from Coil's memory
 * and disk caches without touching local Gallery cache entries.
 */
object ImmichCoilCacheHygiene {

    fun evictAsset(imageLoader: ImageLoader, assetId: String) {
        val prefix = "immich_asset:$assetId:"
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter { it.key.contains(prefix) }.forEach { mem.remove(it) }
        }
        runCatching {
            val disk = imageLoader.diskCache ?: return@runCatching
            ImmichThumbSize.entries.forEach { size ->
                disk.remove("immich_asset:$assetId:${size.apiValue}")
            }
        }
    }

    fun evictAllImmichEntries(imageLoader: ImageLoader) {
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter { it.key.contains("immich_asset:") }.forEach { mem.remove(it) }
        }
        runCatching {
            // Remote image loader keeps an isolated disk cache (`remote_thumb_cache`), so clearing it
            // removes all cached remote Immich thumbnails without touching local Gallery caches.
            imageLoader.diskCache?.clear()
        }
    }
}
