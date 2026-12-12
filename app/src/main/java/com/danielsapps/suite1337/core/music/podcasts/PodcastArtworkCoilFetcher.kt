package com.danielsapps.suite1337.core.music.podcasts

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
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object PodcastArtworkUriCodec {
    private const val SCHEME = "podart://"

    fun wrap(artworkUrl: String): String {
        val clean = artworkUrl.trim()
        if (clean.isEmpty()) return ""
        return SCHEME + URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
    }

    fun unwrap(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (!text.startsWith(SCHEME, ignoreCase = true)) return null
        val decoded = runCatching {
            URLDecoder.decode(text.substring(SCHEME.length), StandardCharsets.UTF_8.name())
        }.getOrNull()?.trim().orEmpty()
        return decoded.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }
}

data class PodcastArtworkRequest(val artworkUrl: String) {
    val cacheKey: String = "pod_art:${PodcastIdSupport.shortUrlHash(artworkUrl)}"
    override fun toString(): String = cacheKey
}

class PodcastArtworkKeyer : Keyer<PodcastArtworkRequest> {
    override fun key(data: PodcastArtworkRequest, options: Options): String = data.cacheKey
}

class PodcastArtworkStringMapper : Mapper<String, PodcastArtworkRequest> {
    override fun map(data: String, options: Options): PodcastArtworkRequest? =
        PodcastArtworkUriCodec.unwrap(data)?.let(::PodcastArtworkRequest)
}

class PodcastArtworkAndroidUriMapper : Mapper<AndroidUri, PodcastArtworkRequest> {
    override fun map(data: AndroidUri, options: Options): PodcastArtworkRequest? =
        PodcastArtworkUriCodec.unwrap(data.toString())?.let(::PodcastArtworkRequest)
}

class PodcastArtworkCoilUriMapper : Mapper<CoilUri, PodcastArtworkRequest> {
    override fun map(data: CoilUri, options: Options): PodcastArtworkRequest? =
        PodcastArtworkUriCodec.unwrap(data.toString())?.let(::PodcastArtworkRequest)
}

/**
 * Registered **strictly** on `AppContainer.remoteImageLoader` so local gallery Coil stays offline.
 */
class PodcastArtworkCoilFetcher(
    private val data: PodcastArtworkRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val feedClient: PodcastFeedClient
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

        return feedClient.fetchArtworkStream(data.artworkUrl) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchArtworkStream SourceFetchResult(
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
        private val feedClient: PodcastFeedClient
    ) : Fetcher.Factory<PodcastArtworkRequest> {
        override fun create(
            data: PodcastArtworkRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = PodcastArtworkCoilFetcher(data, options, imageLoader, feedClient)
    }
}
