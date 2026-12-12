package com.danielsapps.suite1337.core.remote.audiobookshelf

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
 * Strongly-typed Coil 3 request for Audiobookshelf item covers & author images.
 * Zero server URLs or bearer tokens ever appear in cache keys.
 */
data class AudiobookshelfImageRequest(
    val parsed: ParsedAbsImageUri
) {
    val cacheKey: String
        get() = when (val p = parsed) {
            is ParsedAbsImageUri.ItemCover -> "abs_img:${p.serverId}:item:${p.itemId}:${p.width}"
            is ParsedAbsImageUri.AuthorImage -> "abs_img:${p.serverId}:author:${p.authorId}:${p.width}"
        }

    override fun toString(): String = cacheKey
}

class AudiobookshelfImageKeyer : Keyer<AudiobookshelfImageRequest> {
    override fun key(data: AudiobookshelfImageRequest, options: Options): String = data.cacheKey
}

class AudiobookshelfImageStringMapper : Mapper<String, AudiobookshelfImageRequest> {
    override fun map(data: String, options: Options): AudiobookshelfImageRequest? =
        AudiobookshelfUriCodec.parseImageUri(data)?.let(::AudiobookshelfImageRequest)
}

class AudiobookshelfImageAndroidUriMapper : Mapper<AndroidUri, AudiobookshelfImageRequest> {
    override fun map(data: AndroidUri, options: Options): AudiobookshelfImageRequest? =
        AudiobookshelfUriCodec.parseImageUri(data.toString())?.let(::AudiobookshelfImageRequest)
}

class AudiobookshelfImageCoilUriMapper : Mapper<CoilUri, AudiobookshelfImageRequest> {
    override fun map(data: CoilUri, options: Options): AudiobookshelfImageRequest? =
        AudiobookshelfUriCodec.parseImageUri(data.toString())?.let(::AudiobookshelfImageRequest)
}

/**
 * Authenticated Coil 3 [Fetcher] registered **strictly** on `AppContainer.remoteImageLoader`.
 */
class AudiobookshelfCoilFetcher(
    private val data: AudiobookshelfImageRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val apiClient: AudiobookshelfApiClient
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
                source = ImageSource(source = buffer, fileSystem = FileSystem.SYSTEM),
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
        private val apiClient: AudiobookshelfApiClient
    ) : Fetcher.Factory<AudiobookshelfImageRequest> {
        override fun create(
            data: AudiobookshelfImageRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = AudiobookshelfCoilFetcher(
            data = data,
            options = options,
            imageLoader = imageLoader,
            apiClient = apiClient
        )
    }
}

object AudiobookshelfCoilCacheHygiene {
    fun evictAll(imageLoader: ImageLoader) {
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter { it.key.startsWith("abs_img:") }.forEach { mem.remove(it) }
        }
    }
}
