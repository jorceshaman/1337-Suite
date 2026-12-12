package com.danielsapps.suite1337.core.remote.jellyfin

import android.net.Uri as AndroidUri
import coil3.ImageLoader
import coil3.Uri as CoilUri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.map.Mapper
import coil3.request.Options
import okio.Buffer
import okio.FileSystem
import okio.buffer
import okio.sink
import java.io.InputStream

/**
 * Strongly-typed Coil 3 request for Jellyfin posters, backdrops, channel logos, and
 * `/Videos/{id}/Trickplay/{width}/{index}.jpg` scrub sprite sheets.
 * Never carries server URLs or auth tokens in cache keys.
 */
data class JellyfinImageRequest(
    val parsed: ParsedJellyfinImageUri
) {
    val cacheKey: String
        get() = when (val p = parsed) {
            is ParsedJellyfinImageUri.ItemImage ->
                "jellyfin_img:${p.serverId}:${p.itemId}:${p.imageType}:${p.maxWidth}:${p.tag.orEmpty()}"
            is ParsedJellyfinImageUri.TrickplaySheet ->
                "jellyfin_tp:${p.serverId}:${p.itemId}:${p.width}:${p.sheetIndex}:${p.mediaSourceId.orEmpty()}"
        }

    override fun toString(): String = cacheKey
}

class JellyfinImageKeyer : Keyer<JellyfinImageRequest> {
    override fun key(data: JellyfinImageRequest, options: Options): String = data.cacheKey
}

class JellyfinImageStringMapper : Mapper<String, JellyfinImageRequest> {
    override fun map(data: String, options: Options): JellyfinImageRequest? =
        JellyfinUriCodec.parseImageUri(data)?.let(::JellyfinImageRequest)
}

class JellyfinImageAndroidUriMapper : Mapper<AndroidUri, JellyfinImageRequest> {
    override fun map(data: AndroidUri, options: Options): JellyfinImageRequest? =
        JellyfinUriCodec.parseImageUri(data.toString())?.let(::JellyfinImageRequest)
}

class JellyfinImageCoilUriMapper : Mapper<CoilUri, JellyfinImageRequest> {
    override fun map(data: CoilUri, options: Options): JellyfinImageRequest? =
        JellyfinUriCodec.parseImageUri(data.toString())?.let(::JellyfinImageRequest)
}

/**
 * Authenticated Coil 3 [Fetcher] registered **strictly** on `AppContainer.remoteImageLoader`.
 * Keeps the local offline gallery `ImageLoader` 100% network-free.
 */
class JellyfinCoilFetcher(
    private val data: JellyfinImageRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val apiClient: JellyfinApiClient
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

        return apiClient.fetchImageStream(data.parsed) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchImageStream SourceFetchResult(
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
        stream: InputStream
    ): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                stream.use { input ->
                    val chunk = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(chunk)
                        if (read < 0) break
                        if (read > 0) sink.write(chunk, 0, read)
                    }
                }
            }
            editor.commitAndOpenSnapshot()
        } catch (_: Throwable) {
            runCatching { editor.abort() }
            null
        }
    }

    class Factory(
        private val apiClient: JellyfinApiClient
    ) : Fetcher.Factory<JellyfinImageRequest> {
        override fun create(
            data: JellyfinImageRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = JellyfinCoilFetcher(
            data = data,
            options = options,
            imageLoader = imageLoader,
            apiClient = apiClient
        )
    }
}

object JellyfinCoilCacheHygiene {
    fun evictAll(imageLoader: ImageLoader) {
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter {
                it.key.startsWith("jellyfin_img:") || it.key.startsWith("jellyfin_tp:")
            }.forEach { mem.remove(it) }
        }
    }
}
