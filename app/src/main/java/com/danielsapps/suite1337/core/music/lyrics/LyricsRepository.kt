package com.danielsapps.suite1337.core.music.lyrics

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

sealed class LrcLibFetchResult {
    data class Success(val document: LyricsDocument) : LrcLibFetchResult()
    data object NotFound : LrcLibFetchResult()
    data object BlockedOfflineOrPrivate : LrcLibFetchResult()
    data class Failure(val detail: String) : LrcLibFetchResult()
}

/**
 * Offline-first lyrics repository resolving in order:
 * 1. Local app cache (`filesDir/lyrics_cache/<sha256>.lrc`)
 * 2. Sibling sidecar `<audio_stem>.lrc` (for readable `file://` tracks)
 * 3. Embedded `SYLT` / `USLT` / Vorbis `LYRICS` / MP4 `©lyr`
 * 4. Opt-in **LRCLIB** HTTPS lookup on an isolated `OkHttpClient` (strictly blocked offline and
 *    for `.nomedia` / hidden tracks).
 */
class LyricsRepository(
    private val context: Context,
    private val navidromeLyricsProvider: (suspend (songId: String, artist: String?, title: String?) -> LyricsDocument?)? = null,
    private val navidromePinnedFileResolver: (suspend (serverId: String, songId: String) -> File?)? = null,
    private val podcastTranscriptProvider: (suspend (trackUriString: String) -> LyricsDocument?)? = null
) {

    private val appContext = context.applicationContext
    private val cacheDir: File get() = File(appContext.filesDir, "lyrics_cache").apply { mkdirs() }
    private val offsetDir: File get() = File(appContext.filesDir, "lyrics_offsets").apply { mkdirs() }

    private val httpClient: OkHttpClient by lazy {
        com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning.configureOkHttpTls(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
        ).build()
    }

    suspend fun loadLyricsForTrack(
        trackUri: Uri,
        extensionHint: String,
        filePathHint: String? = null,
        artistHint: String? = null,
        titleHint: String? = null
    ): LyricsDocument? = withContext(Dispatchers.IO) {
        val key = Hashing.sha256Hex(trackUri.toString(), 16)

        // 1. Cached or user-saved / LRCLIB / Navidrome-fetched LRC
        val cached = File(cacheDir, "$key.lrc")
        if (cached.isFile && cached.length() in 1..262_144) {
            val raw = runCatching { cached.readText() }.getOrNull()
            if (!raw.isNullOrBlank()) {
                val isLrclib = File(cacheDir, "$key.lrclib").isFile
                val isNavidrome = File(cacheDir, "$key.navidrome").isFile
                val isAiGenerated = File(cacheDir, "$key.ai").isFile
                val src = when {
                    isAiGenerated -> LyricsSource.AI_GENERATED
                    isNavidrome -> LyricsSource.NAVIDROME
                    isLrclib -> LyricsSource.LRCLIB
                    else -> LyricsSource.LOCAL_CACHE
                }
                val parsed = LrcParser.parse(raw, source = src)
                if (!parsed.isEmpty) return@withContext parsed
            }
        }

        // 1b. Navidrome / OpenSubsonic `getLyricsBySongId` (or embedded tags from pinned copy)
        val parsedNavidrome = NavidromeUriCodec.parseTrackUri(trackUri.toString())
        if (parsedNavidrome != null) {
            val (srvId, songId) = parsedNavidrome
            val remoteDoc = runCatching {
                navidromeLyricsProvider?.invoke(songId, artistHint, titleHint)
            }.getOrNull()
            if (remoteDoc != null && !remoteDoc.isEmpty) {
                saveCachedLyrics(trackUri, remoteDoc.rawText, fromLrclib = false, fromNavidrome = true)
                return@withContext remoteDoc
            }
            val pinned = runCatching { navidromePinnedFileResolver?.invoke(srvId, songId) }.getOrNull()
            if (pinned != null && pinned.isFile) {
                val embeddedPinned = runCatching {
                    pinned.inputStream().use { stream ->
                        EmbeddedLyricsExtractor.extractFromStream(stream, extensionHint)
                    }
                }.getOrNull()
                if (embeddedPinned != null && !embeddedPinned.isEmpty) {
                    return@withContext embeddedPinned
                }
            }
            return@withContext null
        }

        // 2. Sibling sidecar .lrc / .srt / .vtt / .json / .smil next to file:// audio path
        val resolvedPath = filePathHint ?: trackUri.takeIf { it.scheme == "file" }?.path
        if (!resolvedPath.isNullOrBlank()) {
            val audioFile = File(resolvedPath)
            val parent = audioFile.parentFile
            if (parent != null && parent.isDirectory) {
                val sidecar = File(parent, "${audioFile.nameWithoutExtension}.lrc")
                if (sidecar.isFile && sidecar.canRead() && sidecar.length() in 1..262_144) {
                    val raw = runCatching { sidecar.readText() }.getOrNull()
                    if (!raw.isNullOrBlank()) {
                        val parsed = LrcParser.parse(raw, source = LyricsSource.SIDECAR_LRC)
                        if (!parsed.isEmpty) return@withContext parsed
                    }
                }
                for (ext in listOf("srt", "vtt", "json", "smil")) {
                    val transcriptSidecar = File(parent, "${audioFile.nameWithoutExtension}.$ext")
                    if (!transcriptSidecar.isFile || !transcriptSidecar.canRead() ||
                        transcriptSidecar.length() !in 1..2_097_152L
                    ) {
                        continue
                    }
                    val raw = runCatching { transcriptSidecar.readText(Charsets.UTF_8) }.getOrNull() ?: continue
                    val lines = if (ext == "smil") {
                        com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser.parse(raw)
                            .mapNotNull { entry ->
                                val txt = entry.inlineText.trim()
                                if (txt.isEmpty()) null else LyricLine(entry.clipBeginMs, txt)
                            }
                    } else {
                        com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter
                            .fromRawText(transcriptSidecar.absolutePath, transcriptSidecar.nameWithoutExtension, ext, raw)
                            .cues
                            .mapNotNull { (cue, text) ->
                                val clean = text.replace('\r', ' ').replace('\n', ' ').trim()
                                if (clean.isEmpty()) null else LyricLine(cue.startMs, clean)
                            }
                    }
                    if (lines.isNotEmpty()) {
                        return@withContext LyricsDocument(
                            lines = lines.sortedBy { it.timestampMs },
                            isSynced = true,
                            source = LyricsSource.SIDECAR_TRANSCRIPT,
                            rawText = raw
                        )
                    }
                }
            }
        }

        // 2b. Podcasting 2.0 episode transcript sidecars
        podcastTranscriptProvider?.let { provider ->
            val podDoc = runCatching { provider(trackUri.toString()) }.getOrNull()
            if (podDoc != null && !podDoc.isEmpty) return@withContext podDoc
        }

        // 3. Embedded SYLT / USLT / Vorbis / MP4 ©lyr
        val embedded = runCatching {
            appContext.contentResolver.openInputStream(trackUri)?.use { stream ->
                EmbeddedLyricsExtractor.extractFromStream(stream, extensionHint)
            }
        }.getOrNull()
        if (embedded != null && !embedded.isEmpty) {
            return@withContext embedded
        }

        null
    }

    suspend fun saveCachedLyrics(
        trackUri: Uri,
        rawText: String,
        fromLrclib: Boolean = false,
        fromNavidrome: Boolean = false,
        fromAiGenerated: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val key = Hashing.sha256Hex(trackUri.toString(), 16)
        val lrcFile = File(cacheDir, "$key.lrc")
        val marker = File(cacheDir, "$key.lrclib")
        val ndMarker = File(cacheDir, "$key.navidrome")
        val aiMarker = File(cacheDir, "$key.ai")
        if (rawText.isBlank()) {
            runCatching { lrcFile.delete() }
            runCatching { marker.delete() }
            runCatching { ndMarker.delete() }
            runCatching { aiMarker.delete() }
            return@withContext
        }
        runCatching {
            lrcFile.writeText(rawText)
            if (fromLrclib) marker.writeText("1") else marker.delete()
            if (fromNavidrome) ndMarker.writeText("1") else ndMarker.delete()
            if (fromAiGenerated) aiMarker.writeText("1") else aiMarker.delete()
        }
    }

    suspend fun loadUserOffsetMs(trackUri: Uri): Int = withContext(Dispatchers.IO) {
        val f = File(offsetDir, "${Hashing.sha256Hex(trackUri.toString(), 16)}.txt")
        if (!f.isFile) return@withContext 0
        runCatching { f.readText().trim().toInt() }.getOrDefault(0).coerceIn(-15_000, 15_000)
    }

    suspend fun saveUserOffsetMs(trackUri: Uri, offsetMs: Int) = withContext(Dispatchers.IO) {
        val clamped = offsetMs.coerceIn(-15_000, 15_000)
        val f = File(offsetDir, "${Hashing.sha256Hex(trackUri.toString(), 16)}.txt")
        runCatching {
            if (clamped == 0) f.delete() else f.writeText(clamped.toString())
        }
    }

    suspend fun fetchFromLrclib(
        trackUri: Uri,
        trackTitle: String,
        artist: String,
        album: String,
        durationSec: Int,
        isHiddenNomedia: Boolean
    ): LrcLibFetchResult = withContext(Dispatchers.IO) {
        if (isHiddenNomedia || !isDeviceOnline(appContext)) {
            return@withContext LrcLibFetchResult.BlockedOfflineOrPrivate
        }
        val cleanTitle = trackTitle.substringBeforeLast('.').trim()
        if (cleanTitle.isEmpty()) return@withContext LrcLibFetchResult.NotFound

        try {
            // 1. Exact lookup via /api/get
            val getUrlBuilder = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", cleanTitle)
            if (artist.isNotBlank()) getUrlBuilder.addQueryParameter("artist_name", artist.trim())
            if (album.isNotBlank()) getUrlBuilder.addQueryParameter("album_name", album.trim())
            if (durationSec > 0) getUrlBuilder.addQueryParameter("duration", durationSec.toString())

            val exactReq = Request.Builder()
                .url(getUrlBuilder.build())
                .header("User-Agent", "1337Suite/1.0 (https://github.com/1337Suite)")
                .get()
                .build()

            httpClient.newCall(exactReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body.string()
                    parseLrclibObject(body)?.let { doc ->
                        saveCachedLyrics(trackUri, doc.rawText, fromLrclib = true)
                        return@withContext LrcLibFetchResult.Success(doc)
                    }
                }
            }

            // 2. Fallback search via /api/search
            val query = buildString {
                if (artist.isNotBlank()) append(artist.trim()).append(' ')
                append(cleanTitle)
            }
            val searchUrl = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .build()
            val searchReq = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "1337Suite/1.0 (https://github.com/1337Suite)")
                .get()
                .build()

            httpClient.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext LrcLibFetchResult.Failure("HTTP ${resp.code}")
                }
                val arr = ImmichJson.parseArrayOrNull(resp.body.string())
                    ?: return@withContext LrcLibFetchResult.NotFound
                val best = arr.objects()
                    .firstOrNull { !it.nonBlankString("syncedLyrics").isNullOrBlank() }
                    ?: arr.objects()
                        .firstOrNull { !it.nonBlankString("plainLyrics").isNullOrBlank() }
                    ?: return@withContext LrcLibFetchResult.NotFound
                val text = best.nonBlankString("syncedLyrics")
                    ?: best.nonBlankString("plainLyrics")
                    ?: return@withContext LrcLibFetchResult.NotFound
                val doc = LrcParser.parse(text, source = LyricsSource.LRCLIB)
                if (doc.isEmpty) return@withContext LrcLibFetchResult.NotFound
                saveCachedLyrics(trackUri, doc.rawText, fromLrclib = true)
                return@withContext LrcLibFetchResult.Success(doc)
            }
        } catch (t: Throwable) {
            return@withContext LrcLibFetchResult.Failure(t.message.orEmpty())
        }
    }

    private fun parseLrclibObject(rawJson: String): LyricsDocument? {
        val obj = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val text = obj.nonBlankString("syncedLyrics")
            ?: obj.nonBlankString("plainLyrics")
            ?: return null
        return LrcParser.parse(text, source = LyricsSource.LRCLIB).takeUnless { it.isEmpty }
    }

    companion object {
        fun isDeviceOnline(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }
}
