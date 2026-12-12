package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.security.Hashing
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale

object NavidromeProtocol {
    const val SUBSONIC_API_VERSION = "1.16.1"
    const val SUBSONIC_CLIENT_NAME = "1337Suite"
    const val SUBSONIC_FORMAT = "json"
    const val DEFAULT_USER_AGENT = "1337Suite/1.0 (Android)"
    const val DEFAULT_SERVER_ID = "primary"
    const val SOURCE_PREFIX = "navidrome:"
    const val TRACK_URI_SCHEME = "navidrome-track"
    const val COVER_URI_SCHEME = "navidrome-cover"
    const val TRACK_LIST_SEPARATOR = "\u001F"

    const val EXT_API_KEY_AUTH = "apiKeyAuthentication"
    const val EXT_FORM_POST = "formPost"
    const val EXT_SONG_LYRICS = "songLyrics"
    const val EXT_TRANSCODING = "transcoding"
    const val EXT_TRANSCODE_OFFSET = "transcodeOffset"
    const val EXT_PLAYBACK_REPORT = "playbackReport"
    const val EXT_INDEX_BASED_QUEUE = "indexBasedQueue"
}

class NavidromeNotConfiguredException(message: String) : IOException(message)

class NavidromeUnreachableException(message: String) : IOException(message)

class NavidromeAuthPausedException(
    val errorCode: Int,
    override val message: String
) : IOException(message)

class NavidromeHttpException(
    val statusCode: Int,
    override val message: String,
    val isRetryable: Boolean = statusCode >= 500 || statusCode == 429,
    val retryAfterSeconds: Long? = null
) : IOException(message)

class NavidromeCacheCapExceededException(
    val usedFormatted: String,
    val capFormatted: String,
    override val message: String = "Offline cache limit reached ($usedFormatted / $capFormatted)."
) : IOException(message)

enum class NavidromeStreamQuality(
    @param:StringRes @get:StringRes val labelRes: Int,
    val formatParam: String,
    val maxBitRateKbps: Int?,
    val isTranscoded: Boolean
) {
    ORIGINAL(
        labelRes = R.string.navidrome_quality_original,
        formatParam = "raw",
        maxBitRateKbps = null,
        isTranscoded = false
    ),
    OPUS_128K(
        labelRes = R.string.navidrome_quality_opus_128,
        formatParam = "opus",
        maxBitRateKbps = 128,
        isTranscoded = true
    ),
    OPUS_192K(
        labelRes = R.string.navidrome_quality_opus_192,
        formatParam = "opus",
        maxBitRateKbps = 192,
        isTranscoded = true
    ),
    OPUS_256K(
        labelRes = R.string.navidrome_quality_opus_256,
        formatParam = "opus",
        maxBitRateKbps = 256,
        isTranscoded = true
    ),
    MP3_192K(
        labelRes = R.string.navidrome_quality_mp3_192,
        formatParam = "mp3",
        maxBitRateKbps = 192,
        isTranscoded = true
    ),
    MP3_320K(
        labelRes = R.string.navidrome_quality_mp3_320,
        formatParam = "mp3",
        maxBitRateKbps = 320,
        isTranscoded = true
    ),
    AAC_192K(
        labelRes = R.string.navidrome_quality_aac_192,
        formatParam = "aac",
        maxBitRateKbps = 192,
        isTranscoded = true
    );

    companion object {
        fun fromKey(raw: String?, fallback: NavidromeStreamQuality = ORIGINAL): NavidromeStreamQuality =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: fallback
    }
}

data class OpenSubsonicCapabilities(
    val extensions: Map<String, List<Int>> = emptyMap(),
    val serverType: String = "",
    val serverVersion: String = "",
    val probedAtMs: Long = 0L
) {
    val apiKeyAuthentication: Boolean get() = NavidromeProtocol.EXT_API_KEY_AUTH in extensions
    val formPost: Boolean get() = NavidromeProtocol.EXT_FORM_POST in extensions
    val songLyrics: Boolean get() = NavidromeProtocol.EXT_SONG_LYRICS in extensions
    val transcoding: Boolean get() = NavidromeProtocol.EXT_TRANSCODING in extensions
    val transcodeOffset: Boolean get() = NavidromeProtocol.EXT_TRANSCODE_OFFSET in extensions
    val playbackReport: Boolean get() = NavidromeProtocol.EXT_PLAYBACK_REPORT in extensions
    val indexBasedQueue: Boolean get() = NavidromeProtocol.EXT_INDEX_BASED_QUEUE in extensions

    fun summaryNames(): List<String> = extensions.keys.sorted()
}

data class NavidromeMusicFolder(
    val id: Int,
    val name: String
)

data class NavidromeTokenInfo(
    val username: String
)

data class NavidromeArtist(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val starredAtMs: Long = 0L,
    val userRating: Int = 0
)

data class NavidromeAlbum(
    val id: String,
    val name: String,
    val artist: String,
    val artistId: String? = null,
    val coverArtId: String? = null,
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    val playCount: Int = 0,
    val starredAtMs: Long = 0L,
    val userRating: Int = 0,
    val createdIso: String = ""
) {
    val isStarred: Boolean get() = starredAtMs > 0L

    fun deltaFingerprint(): String =
        "$songCount|$durationSec|$year|$genre|$createdIso|$starredAtMs|$userRating|$playCount"
}

data class NavidromeSong(
    val id: String,
    val title: String,
    val artist: String,
    val albumArtist: String = "",
    val album: String = "",
    val artistId: String? = null,
    val albumId: String? = null,
    val coverArtId: String? = null,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    val durationSec: Int = 0,
    val bitRateKbps: Int = 0,
    val samplingRateHz: Int = 0,
    val suffix: String = "",
    val contentType: String = "",
    val sizeBytes: Long = 0L,
    val path: String = "",
    val playCount: Int = 0,
    val starredAtMs: Long = 0L,
    val userRating: Int = 0,
    val createdAtMs: Long = 0L,
    val replayGainTrackDb: Float? = null,
    val replayGainAlbumDb: Float? = null,
    val replayGainTrackPeak: Float? = null,
    val replayGainAlbumPeak: Float? = null
) {
    val isStarred: Boolean get() = starredAtMs > 0L
}

data class NavidromeGenre(
    val name: String,
    val songCount: Int = 0,
    val albumCount: Int = 0
)

data class NavidromeSearchResult(
    val artists: List<NavidromeArtist> = emptyList(),
    val albums: List<NavidromeAlbum> = emptyList(),
    val songs: List<NavidromeSong> = emptyList()
)

data class NavidromePlaylist(
    val id: String,
    val name: String,
    val comment: String = "",
    val owner: String = "",
    val isPublic: Boolean = false,
    val songCount: Int = 0,
    val durationSec: Long = 0L,
    val coverArtId: String? = null,
    val isReadOnlySmartPlaylist: Boolean = false
)

data class NavidromePlayQueue(
    val currentSongId: String? = null,
    val currentIndex: Int? = null,
    val positionMs: Long = 0L,
    val changedBy: String = "",
    val songIds: List<String> = emptyList(),
    val songs: List<NavidromeSong> = emptyList()
)

data class NavidromeRadioStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val homePageUrl: String = ""
)

data class NavidromeSyncSummary(
    val artistsCount: Int,
    val albumsCount: Int,
    val fetchedAlbumsCount: Int,
    val tracksCount: Int,
    val playlistsCount: Int,
    val radioStationsCount: Int
)

/**
 * Pure-Kotlin URI & sourceType codec for Navidrome entities so JVM unit tests run natively
 * without Android `Uri.encode`/`Uri.parse` stubs.
 */
object NavidromeUriCodec {

    fun sourceTypeFor(serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID): String =
        "${NavidromeProtocol.SOURCE_PREFIX}${sanitizeSegment(serverId)}"

    fun isNavidromeSourceType(sourceType: String?): Boolean {
        val clean = sourceType?.trim()?.lowercase(Locale.US).orEmpty()
        return clean == "navidrome" || clean.startsWith(NavidromeProtocol.SOURCE_PREFIX)
    }

    fun isNavidromeTrackUri(rawUri: String?): Boolean =
        rawUri?.startsWith("${NavidromeProtocol.TRACK_URI_SCHEME}://", ignoreCase = true) == true

    fun isNavidromeCoverUri(rawUri: String?): Boolean =
        rawUri?.startsWith("${NavidromeProtocol.COVER_URI_SCHEME}://", ignoreCase = true) == true

    fun buildTrackUri(serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID, songId: String): String =
        "${NavidromeProtocol.TRACK_URI_SCHEME}://${sanitizeSegment(serverId)}/${percentEncode(songId)}"

    fun parseTrackUri(rawUri: String?): Pair<String, String>? =
        parseSchemeUri(rawUri, NavidromeProtocol.TRACK_URI_SCHEME)

    fun buildCoverUri(serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID, coverArtId: String): String =
        "${NavidromeProtocol.COVER_URI_SCHEME}://${sanitizeSegment(serverId)}/${percentEncode(coverArtId)}"

    fun parseCoverUri(rawUri: String?): Pair<String, String>? =
        parseSchemeUri(rawUri, NavidromeProtocol.COVER_URI_SCHEME)

    fun serializeSongIds(ids: List<String>): String =
        ids.filter { it.isNotBlank() }.joinToString(NavidromeProtocol.TRACK_LIST_SEPARATOR)

    fun deserializeSongIds(raw: String?): List<String> =
        if (raw.isNullOrBlank()) emptyList()
        else raw.split(NavidromeProtocol.TRACK_LIST_SEPARATOR).filter { it.isNotBlank() }

    private fun parseSchemeUri(rawUri: String?, expectedScheme: String): Pair<String, String>? {
        val clean = rawUri?.trim().orEmpty()
        val prefix = "$expectedScheme://"
        if (!clean.startsWith(prefix, ignoreCase = true)) return null
        val rest = clean.substring(prefix.length)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash >= rest.lastIndex) return null
        val serverId = rest.substring(0, slash).trim()
        val encodedId = rest.substring(slash + 1).substringBefore('?').substringBefore('#')
        val decodedId = percentDecode(encodedId)
        if (serverId.isEmpty() || decodedId.isEmpty()) return null
        return serverId to decodedId
    }

    private fun sanitizeSegment(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_")
            .ifBlank { NavidromeProtocol.DEFAULT_SERVER_ID }

    fun percentEncode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun percentDecode(encoded: String): String =
        runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(encoded)
}

/**
 * Parses user-supplied multiline reverse-proxy headers (`Header-Name: Value`) safely, blocking
 * CRLF injection and hop-by-hop overrides (`Host`, `Content-Length`, `Transfer-Encoding`).
 */
object NavidromeCustomHeaders {
    private val BLOCKED_HEADERS = setOf("host", "content-length", "transfer-encoding", "connection")

    fun parse(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val colon = trimmed.indexOf(':')
            if (colon <= 0) return@forEach
            val name = trimmed.substring(0, colon)
                .replace("\r", "")
                .replace("\n", "")
                .trim()
            val value = trimmed.substring(colon + 1)
                .replace("\r", "")
                .replace("\n", "")
                .trim()
            if (name.isEmpty() || value.isEmpty()) return@forEach
            if (name.lowercase(Locale.US) in BLOCKED_HEADERS) return@forEach
            out[name] = value
        }
        return out
    }
}

/**
 * OpenSubsonic authentication parameter builder enforcing strict mutual exclusion:
 * - **API Key (`nds_...`)**: emits `apiKey` alone and NEVER sends `u`/`t`/`s`/`p` (prevents Error 43).
 * - **Salted Token Auth**: emits `u`, random lowercase hex `s`, and `t = md5(password + s)`.
 * - Always passes `v=1.16.1`, `f=json`, and fixed `c=1337Suite`.
 */
object NavidromeAuthParams {
    private val secureRandom = SecureRandom()

    fun generateSaltHex(numBytes: Int = 8): String {
        val bytes = ByteArray(numBytes.coerceAtLeast(6))
        secureRandom.nextBytes(bytes)
        return bytes.toLowerHex()
    }

    fun md5Hex(input: String): String = Hashing.md5Hex(input)

    fun buildBaseParams(): MutableList<Pair<String, String>> = mutableListOf(
        "v" to NavidromeProtocol.SUBSONIC_API_VERSION,
        "f" to NavidromeProtocol.SUBSONIC_FORMAT,
        "c" to NavidromeProtocol.SUBSONIC_CLIENT_NAME
    )

    fun buildAuthenticatedParams(
        config: RemoteServiceConfig,
        saltGenerator: () -> String = { generateSaltHex() }
    ): MutableList<Pair<String, String>> {
        val params = buildBaseParams()
        val apiKey = config.apiKeyOrToken.trim()
        if (apiKey.isNotEmpty()) {
            // Strict OpenSubsonic Error 43 guard: NEVER attach u, t, s, or p alongside apiKey.
            params += "apiKey" to apiKey
        } else {
            val user = config.username.trim()
            val salt = saltGenerator().lowercase(Locale.US)
            val token = md5Hex(config.password + salt)
            params += "u" to user
            params += "t" to token
            params += "s" to salt
        }
        return params
    }

    fun encodeFormQuery(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) ->
            "${NavidromeUriCodec.percentEncode(k)}=${NavidromeUriCodec.percentEncode(v)}"
        }

    private fun ByteArray.toLowerHex(): String {
        val hex = "0123456789abcdef"
        val out = CharArray(size * 2)
        for (i in indices) {
            val b = this[i].toInt() and 0xFF
            out[i * 2] = hex[b ushr 4]
            out[i * 2 + 1] = hex[b and 0x0F]
        }
        return String(out)
    }
}
