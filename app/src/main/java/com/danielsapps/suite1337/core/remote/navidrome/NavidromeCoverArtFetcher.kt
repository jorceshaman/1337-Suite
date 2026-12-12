package com.danielsapps.suite1337.core.remote.navidrome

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
import coil3.size.pxOrElse
import okio.Buffer
import okio.FileSystem
import okio.buffer
import okio.sink
import java.io.InputStream

/**
 * Strongly-typed Coil 3 request key for Navidrome `/rest/getCoverArt`.
 * Intentionally omits server URLs, usernames, tokens, salts, and API keys so Tier 1 <-> Tier 2
 * switching shares cache hits without leaking secrets into disk keys or crash logs.
 */
data class NavidromeCoverArtRequest(
    val serverId: String,
    val coverArtId: String,
    val sizeBucketPx: Int
) {
    val cacheKey: String
        get() = "navidrome_cover:$serverId:$coverArtId:$sizeBucketPx"

    override fun toString(): String = "NavidromeCoverArtRequest($serverId, $coverArtId, $sizeBucketPx)"

    companion object {
        fun bucketSizePx(options: Options): Int {
            val w = options.size.width.pxOrElse { 256 }
            val h = options.size.height.pxOrElse { 256 }
            val maxDim = maxOf(w, h)
            return when {
                maxDim <= 96 -> 64
                maxDim <= 320 -> 256
                else -> 512
            }
        }
    }
}

class NavidromeCoverArtKeyer : Keyer<NavidromeCoverArtRequest> {
    override fun key(data: NavidromeCoverArtRequest, options: Options): String = data.cacheKey
}

class NavidromeCoverArtStringMapper : Mapper<String, NavidromeCoverArtRequest> {
    override fun map(data: String, options: Options): NavidromeCoverArtRequest? {
        val (serverId, coverArtId) = NavidromeUriCodec.parseCoverUri(data) ?: return null
        return NavidromeCoverArtRequest(
            serverId = serverId,
            coverArtId = coverArtId,
            sizeBucketPx = NavidromeCoverArtRequest.bucketSizePx(options)
        )
    }
}

class NavidromeCoverArtAndroidUriMapper : Mapper<AndroidUri, NavidromeCoverArtRequest> {
    override fun map(data: AndroidUri, options: Options): NavidromeCoverArtRequest? {
        val (serverId, coverArtId) = NavidromeUriCodec.parseCoverUri(data.toString()) ?: return null
        return NavidromeCoverArtRequest(
            serverId = serverId,
            coverArtId = coverArtId,
            sizeBucketPx = NavidromeCoverArtRequest.bucketSizePx(options)
        )
    }
}

class NavidromeCoverArtCoilUriMapper : Mapper<CoilUri, NavidromeCoverArtRequest> {
    override fun map(data: CoilUri, options: Options): NavidromeCoverArtRequest? {
        val (serverId, coverArtId) = NavidromeUriCodec.parseCoverUri(data.toString()) ?: return null
        return NavidromeCoverArtRequest(
            serverId = serverId,
            coverArtId = coverArtId,
            sizeBucketPx = NavidromeCoverArtRequest.bucketSizePx(options)
        )
    }
}

/**
 * Isolated Coil 3 [Fetcher] streaming `/rest/getCoverArt` exclusively on the remote [ImageLoader].
 * Never registered on the offline local gallery [ImageLoader].
 */
class NavidromeCoverArtFetcher(
    private val data: NavidromeCoverArtRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val apiClient: NavidromeApiClient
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

        return apiClient.fetchCoverArtStream(
            coverArtId = data.coverArtId,
            sizePx = data.sizeBucketPx
        ) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchCoverArtStream SourceFetchResult(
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
        private val apiClient: NavidromeApiClient
    ) : Fetcher.Factory<NavidromeCoverArtRequest> {
        override fun create(
            data: NavidromeCoverArtRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = NavidromeCoverArtFetcher(
            data = data,
            options = options,
            imageLoader = imageLoader,
            apiClient = apiClient
        )
    }
}

object NavidromeCoverArtCacheHygiene {
    fun evictAll(imageLoader: ImageLoader) {
        val prefix = "navidrome_cover:"
        runCatching {
            val mem = imageLoader.memoryCache ?: return@runCatching
            mem.keys.filter { it.key.contains(prefix) }.forEach { mem.remove(it) }
        }
    }
}
