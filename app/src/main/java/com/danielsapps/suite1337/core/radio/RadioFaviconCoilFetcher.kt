package com.danielsapps.suite1337.core.radio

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
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object RadioFaviconUriCodec {
    private const val SCHEME = "radiofav://"

    fun wrap(faviconUrl: String): String {
        val clean = faviconUrl.trim()
        if (!RadioPlaylistCodec.isHttpOrHttpsUrl(clean)) return ""
        return SCHEME + URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
    }

    fun unwrap(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (!text.startsWith(SCHEME, ignoreCase = true)) return null
        val decoded = runCatching {
            URLDecoder.decode(text.substring(SCHEME.length), StandardCharsets.UTF_8.name())
        }.getOrNull()?.trim().orEmpty()
        return decoded.takeIf { RadioPlaylistCodec.isHttpOrHttpsUrl(it) }
    }
}

data class RadioFaviconRequest(val faviconUrl: String) {
    val cacheKey: String = "radio_fav:${RadioIdSupport.shortHash(faviconUrl)}"
    override fun toString(): String = cacheKey
}

class RadioFaviconKeyer : Keyer<RadioFaviconRequest> {
    override fun key(data: RadioFaviconRequest, options: Options): String = data.cacheKey
}

class RadioFaviconStringMapper : Mapper<String, RadioFaviconRequest> {
    override fun map(data: String, options: Options): RadioFaviconRequest? =
        RadioFaviconUriCodec.unwrap(data)?.let(::RadioFaviconRequest)
}

class RadioFaviconAndroidUriMapper : Mapper<AndroidUri, RadioFaviconRequest> {
    override fun map(data: AndroidUri, options: Options): RadioFaviconRequest? =
        RadioFaviconUriCodec.unwrap(data.toString())?.let(::RadioFaviconRequest)
}

class RadioFaviconCoilUriMapper : Mapper<CoilUri, RadioFaviconRequest> {
    override fun map(data: CoilUri, options: Options): RadioFaviconRequest? =
        RadioFaviconUriCodec.unwrap(data.toString())?.let(::RadioFaviconRequest)
}

/**
 * Remote station favicon fetcher registered **strictly** on `AppContainer.remoteImageLoader`
 * so the local gallery Coil `ImageLoader` stays 100% offline.
 */
class RadioFaviconCoilFetcher(
    private val data: RadioFaviconRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val userAgent: String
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

        val conn = (URL(data.faviconUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 5_000
            readTimeout = 6_000
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "image/*,*/*;q=0.8")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Favicon HTTP $code")
            val contentType = conn.contentType?.substringBefore(';')?.trim()
            val stream = conn.inputStream
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return SourceFetchResult(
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
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (total < MAX_FAVICON_BYTES) {
                    val read = input.read(chunk, 0, minOf(chunk.size, MAX_FAVICON_BYTES - total))
                    if (read <= 0) break
                    buffer.write(chunk, 0, read)
                    total += read
                }
            }
            SourceFetchResult(
                source = ImageSource(source = buffer, fileSystem = FileSystem.SYSTEM),
                mimeType = contentType,
                dataSource = DataSource.NETWORK
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun writeToDiskCache(diskCache: DiskCache, cacheKey: String, stream: InputStream): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                stream.use { input ->
                    val chunk = ByteArray(16 * 1024)
                    var total = 0
                    while (total < MAX_FAVICON_BYTES) {
                        val read = input.read(chunk, 0, minOf(chunk.size, MAX_FAVICON_BYTES - total))
                        if (read <= 0) break
                        sink.write(chunk, 0, read)
                        total += read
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
        private val userAgentProvider: () -> String
    ) : Fetcher.Factory<RadioFaviconRequest> {
        override fun create(
            data: RadioFaviconRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = RadioFaviconCoilFetcher(data, options, imageLoader, userAgentProvider())
    }

    private companion object {
        const val MAX_FAVICON_BYTES = 2 * 1024 * 1024
    }
}
