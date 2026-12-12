package com.danielsapps.suite1337.core.remote.documents

import com.danielsapps.suite1337.core.security.Hashing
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
import java.io.InputStream

/**
 * Strongly-typed Coil 3 request for OPDS catalog covers.
 * Uses a truncated SHA-256 hash so zero server URLs or API keys ever enter cache keys or logs.
 */
data class OpdsCoverRequest(
    val coverUrl: String
) {
    val cacheKey: String by lazy { "opds_cover:${sha256Hex24(coverUrl)}" }
    override fun toString(): String = cacheKey

    companion object {
        fun sha256Hex24(raw: String): String = Hashing.sha256Hex(raw, 12)
    }
}

class OpdsCoverKeyer : Keyer<OpdsCoverRequest> {
    override fun key(data: OpdsCoverRequest, options: Options): String = data.cacheKey
}

/**
 * Authenticated Coil 3 [Fetcher] registered **strictly** on `AppContainer.remoteImageLoader`.
 */
class OpdsCoilFetcher(
    private val data: OpdsCoverRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val catalogClient: OpdsCatalogClient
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

        return catalogClient.fetchCoverStream(data.coverUrl) { stream, contentType ->
            if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                val snapshot = writeToDiskCache(diskCache, cacheKey, stream)
                if (snapshot != null) {
                    return@fetchCoverStream SourceFetchResult(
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

    private fun writeToDiskCache(diskCache: DiskCache, cacheKey: String, stream: InputStream): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                val buf = ByteArray(16 * 1024)
                stream.use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read > 0) sink.write(buf, 0, read)
                    }
                }
                sink.flush()
            }
            editor.commitAndOpenSnapshot()
        } catch (_: Throwable) {
            runCatching { editor.abort() }
            null
        }
    }

    class Factory(
        private val catalogClient: OpdsCatalogClient
    ) : Fetcher.Factory<OpdsCoverRequest> {
        override fun create(
            data: OpdsCoverRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = OpdsCoilFetcher(data, options, imageLoader, catalogClient)
    }
}
