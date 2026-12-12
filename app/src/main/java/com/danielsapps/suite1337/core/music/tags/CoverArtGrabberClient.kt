package com.danielsapps.suite1337.core.music.tags

import android.content.Context
import com.danielsapps.suite1337.core.music.lyrics.LyricsRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class CoverArtCandidate(
    val releaseId: String,
    val title: String,
    val artist: String,
    val date: String,
    val previewUrl: String,
    val fullArtUrl: String
)

/**
 * Isolated opt-in **MusicBrainz / Cover Art Archive** client.
 * Never touches `wideFormatImageLoader` (keeps local gallery Coil strictly offline), obeys polite
 * MusicBrainz rate limiting (`1100ms` spacing), verifies JPEG/PNG magic bytes, caps downloads to
 * `<= 8 MiB`, and blocks requests whenever offline or targeting `.nomedia` hidden files.
 */
class CoverArtGrabberClient(context: Context) {

    private val appContext = context.applicationContext
    private val rateMutex = Mutex()
    private var lastRequestEpochMs = 0L

    private val httpClient: OkHttpClient by lazy {
        com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning.configureOkHttpTls(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
        ).build()
    }

    suspend fun searchCandidates(
        artist: String,
        album: String,
        trackTitle: String,
        isHiddenNomedia: Boolean
    ): List<CoverArtCandidate> = withContext(Dispatchers.IO) {
        if (isHiddenNomedia || !LyricsRepository.isDeviceOnline(appContext)) {
            return@withContext emptyList()
        }
        val queryParts = buildList {
            if (album.isNotBlank()) add("release:\"${escapeLucene(album.trim())}\"")
            else if (trackTitle.isNotBlank()) add("release:\"${escapeLucene(trackTitle.trim())}\"")
            if (artist.isNotBlank()) add("artist:\"${escapeLucene(artist.trim())}\"")
        }
        if (queryParts.isEmpty()) return@withContext emptyList()

        paceMusicBrainz()
        val url = "https://musicbrainz.org/ws/2/release/".toHttpUrl().newBuilder()
            .addQueryParameter("query", queryParts.joinToString(" AND "))
            .addQueryParameter("fmt", "json")
            .addQueryParameter("limit", "6")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "1337Suite/1.0 (https://github.com/1337Suite)")
            .get()
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val root = ImmichJson.parseObjectOrNull(resp.body.string()) ?: return@use emptyList()
                val releases = root.array("releases") ?: return@use emptyList()
                releases.objects().mapNotNull { rel ->
                    val mbid = rel.nonBlankString("id") ?: return@mapNotNull null
                    val title = rel.string("title").orEmpty()
                    val date = rel.string("date").orEmpty()
                    val artistCredit = rel.array("artist-credit")
                        ?.objects()
                        ?.joinToString(", ") { it.string("name").orEmpty() }
                        .orEmpty()
                    CoverArtCandidate(
                        releaseId = mbid,
                        title = title,
                        artist = artistCredit.ifBlank { artist },
                        date = date,
                        previewUrl = "https://coverartarchive.org/release/$mbid/front-500",
                        fullArtUrl = "https://coverartarchive.org/release/$mbid/front-1200"
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun downloadCoverBytes(url: String): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        if (!LyricsRepository.isDeviceOnline(appContext)) return@withContext null
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "1337Suite/1.0 (https://github.com/1337Suite)")
            .get()
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val stream = resp.body.byteStream()
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_COVER_BYTES) return@use null
                    out.write(buf, 0, n)
                }
                val bytes = out.toByteArray()
                val mime = detectImageMime(bytes) ?: return@use null
                bytes to mime
            }
        }.getOrNull()
    }

    private suspend fun paceMusicBrainz() {
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val wait = (lastRequestEpochMs + 1_100L) - now
            if (wait > 0L) delay(wait)
            lastRequestEpochMs = System.currentTimeMillis()
        }
    }

    private fun escapeLucene(value: String): String =
        value.replace("\"", "").replace("\\", "")

    private fun detectImageMime(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val isJpeg = (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        if (isJpeg) return "image/jpeg"
        val isPng = (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte()
        if (isPng) return "image/png"
        return null
    }

    companion object {
        const val MAX_COVER_BYTES = 8 * 1024 * 1024
    }
}
