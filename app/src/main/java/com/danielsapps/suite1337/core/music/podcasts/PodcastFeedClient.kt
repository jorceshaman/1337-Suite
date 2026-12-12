package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.cloud.HttpWireReaders
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

sealed interface PodcastFeedFetchResult {
    data object NotModified : PodcastFeedFetchResult
    data class Updated(
        val feed: ParsedPodcastFeed,
        val etag: String,
        val lastModified: String
    ) : PodcastFeedFetchResult
}

/**
 * Direct HTTP RSS / Podcasting 2.0 client with conditional ETag / If-Modified-Since caching,
 * bounded body reads, and opt-in user-triggered Podcast Directory search.
 */
class PodcastFeedClient {

    suspend fun fetchFeed(
        feedUrl: String,
        etag: String = "",
        lastModified: String = ""
    ): PodcastFeedFetchResult = withContext(Dispatchers.IO) {
        val cleanUrl = feedUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            throw PodcastFeedParseException("Feed URL must start with http:// or https://.")
        }
        val conn = openHttpGet(cleanUrl, connectMs = 8_000, readMs = 20_000).apply {
            setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
            if (etag.isNotBlank()) setRequestProperty("If-None-Match", etag)
            if (lastModified.isNotBlank()) setRequestProperty("If-Modified-Since", lastModified)
        }
        try {
            val code = conn.responseCode
            if (code == 304) return@withContext PodcastFeedFetchResult.NotModified
            if (code !in 200..299) {
                throw IOException("HTTP $code while refreshing podcast feed.")
            }
            val bytes = conn.inputStream.use { HttpWireReaders.readAllCapped(it, MAX_FEED_BYTES) }
            val xml = bytes.toString(StandardCharsets.UTF_8)
            val parsed = PodcastXmlParser.parseFeed(cleanUrl, xml)
            PodcastFeedFetchResult.Updated(
                feed = parsed,
                etag = conn.getHeaderField("ETag").orEmpty().trim(),
                lastModified = conn.getHeaderField("Last-Modified").orEmpty().trim()
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    suspend fun fetchChaptersJson(url: String, totalDurationMs: Long): List<PodcastChapter> =
        withContext(Dispatchers.IO) {
            val conn = openHttpGet(url, connectMs = 6_000, readMs = 15_000)
            try {
                if (conn.responseCode !in 200..299) return@withContext emptyList()
                val text = conn.inputStream.use {
                    HttpWireReaders.readAllCapped(it, MAX_METADATA_BYTES).toString(StandardCharsets.UTF_8)
                }
                PodcastXmlParser.parsePodcasting20ChaptersJson(text, totalDurationMs)
            } finally {
                runCatching { conn.disconnect() }
            }
        }

    suspend fun fetchTranscript(ref: PodcastTranscriptRef): List<PodcastTranscriptCue> =
        withContext(Dispatchers.IO) {
            val conn = openHttpGet(ref.url, connectMs = 6_000, readMs = 20_000)
            try {
                if (conn.responseCode !in 200..299) return@withContext emptyList()
                val text = conn.inputStream.use {
                    HttpWireReaders.readAllCapped(it, MAX_METADATA_BYTES).toString(StandardCharsets.UTF_8)
                }
                PodcastXmlParser.parseTranscript(text, ref.type)
            } finally {
                runCatching { conn.disconnect() }
            }
        }

    suspend fun searchDirectory(query: String, limit: Int = 20): List<PodcastDirectoryResult> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            val url = "https://itunes.apple.com/search?media=podcast&limit=${limit.coerceIn(1, 50)}&term=$encoded"
            val conn = openHttpGet(url, connectMs = 8_000, readMs = 15_000)
            try {
                if (conn.responseCode !in 200..299) return@withContext emptyList()
                val json = conn.inputStream.use {
                    HttpWireReaders.readAllCapped(it, MAX_METADATA_BYTES).toString(StandardCharsets.UTF_8)
                }
                parseItunesSearchResults(json)
            } finally {
                runCatching { conn.disconnect() }
            }
        }

    suspend fun <T> fetchArtworkStream(
        artworkUrl: String,
        consumer: (stream: InputStream, contentType: String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val conn = openHttpGet(artworkUrl, connectMs = 6_000, readMs = 15_000)
        try {
            if (conn.responseCode !in 200..299) {
                throw IOException("Podcast artwork fetch failed (${conn.responseCode}).")
            }
            val type = conn.contentType
            conn.inputStream.use { stream -> consumer(stream, type) }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    suspend fun downloadEnclosure(
        enclosureUrl: String,
        offsetBytes: Long = 0L,
        etagOrLastModified: String? = null,
        onStream: suspend (stream: InputStream, totalHintBytes: Long, isResumed: Boolean, validatorEtag: String?) -> Unit
    ) = withContext(Dispatchers.IO) {
        val conn = openHttpGet(enclosureUrl, connectMs = 10_000, readMs = 120_000).apply {
            if (offsetBytes > 0L) {
                setRequestProperty("Range", "bytes=$offsetBytes-")
                if (!etagOrLastModified.isNullOrBlank()) {
                    setRequestProperty("If-Range", etagOrLastModified)
                }
            }
        }
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) {
                throw com.danielsapps.suite1337.core.remote.transfer.RemoteAuthRejectedException(
                    code,
                    "Podcast download authentication rejected (HTTP $code)."
                )
            }
            if (code == 429 || code == 503) {
                throw com.danielsapps.suite1337.core.remote.transfer.HttpRateLimitedException(
                    code,
                    30_000L,
                    "Podcast server rate limited (HTTP $code)."
                )
            }
            if (code !in 200..299) {
                throw IOException("Episode download failed (HTTP $code).")
            }
            val parsedRange = com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
                .parseContentRangeStartAndTotal(conn.getHeaderField("Content-Range"))
            val isResumed = code == 206 && offsetBytes > 0L && (parsedRange?.first == offsetBytes)
            val totalHint = parsedRange?.second
                ?: conn.contentLengthLong.takeIf { it > 0L }?.let { len ->
                    if (isResumed) len + offsetBytes else len
                } ?: -1L
            val respEtag = conn.getHeaderField("ETag")?.trim()?.ifBlank { null }
                ?: conn.getHeaderField("Last-Modified")?.trim()?.ifBlank { null }
            conn.inputStream.use { stream -> onStream(stream, totalHint, isResumed, respEtag) }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openHttpGet(rawUrl: String, connectMs: Int, readMs: Int): HttpURLConnection =
        (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = connectMs
            readTimeout = readMs
            setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
        }

    companion object {
        const val DEFAULT_USER_AGENT = "Suite1337-Podcasts/1.0"
        const val MAX_FEED_BYTES = 8 * 1024 * 1024
        const val MAX_METADATA_BYTES = 4 * 1024 * 1024

        fun parseItunesSearchResults(json: String): List<PodcastDirectoryResult> {
            val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
            val results = root.array("results") ?: return emptyList()
            return results.objects().mapNotNull { obj ->
                val feedUrl = obj.nonBlankString("feedUrl") ?: return@mapNotNull null
                val title = obj.nonBlankString("collectionName") ?: obj.nonBlankString("trackName") ?: feedUrl
                PodcastDirectoryResult(
                    title = title,
                    author = obj.string("artistName").orEmpty(),
                    feedUrl = feedUrl,
                    artworkUrl = obj.nonBlankString("artworkUrl600") ?: obj.nonBlankString("artworkUrl100").orEmpty(),
                    genre = obj.string("primaryGenreName").orEmpty(),
                    episodeCount = obj.int("trackCount") ?: 0
                )
            }
        }
    }
}
