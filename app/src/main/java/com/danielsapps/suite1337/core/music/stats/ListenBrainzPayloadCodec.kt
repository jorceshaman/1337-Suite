package com.danielsapps.suite1337.core.music.stats

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.data.local.ListenBrainzPendingScrobbleEntity
import java.io.IOException
import java.util.Locale

class ListenBrainzAuthException(
    val statusCode: Int,
    message: String = "ListenBrainz / Maloja rejected the token ($statusCode)."
) : IOException(message)

class ListenBrainzRateLimitException(
    val resetInSeconds: Long
) : IOException("Scrobble server rate limit active (${resetInSeconds}s).")

data class ListenRateLimitInfo(
    val remaining: Int?,
    val resetInSeconds: Long
)

data class ListenSubmissionTrack(
    val trackTitle: String,
    val artistName: String,
    val releaseName: String = "",
    val durationMs: Long = 0L,
    val trackNumber: Int = 0,
    val originSource: String = "LOCAL",
    val isHiddenNomedia: Boolean = false,
    val isAudiobookOrPodcast: Boolean = false
)

/**
 * Pure-Kotlin ListenBrainz / Maloja JSON payload builder & rate-limit header parser.
 * Strips paths/URLs, blocks hidden `.nomedia` files, and normalizes untagged tracker/MIDI files.
 */
object ListenBrainzPayloadCodec {

    const val MAX_IMPORT_BATCH_SIZE = 100
    const val UNKNOWN_ARTIST = "Unknown Artist"

    private val TRACKER_EXTENSIONS = setOf(
        "xm", "it", "s3m", "mod", "mptm", "med", "669", "mtm", "okt", "far", "umx",
        "mid", "midi", "xmf", "mxmf", "rtttl"
    )

    fun isEligibleForScrobbling(track: ListenSubmissionTrack): Boolean {
        if (track.isHiddenNomedia || track.isAudiobookOrPodcast) return false
        return track.trackTitle.isNotBlank()
    }

    fun normalizeMetadata(
        rawTitle: String,
        rawArtist: String,
        rawAlbum: String = "",
        extensionOrHint: String = "",
        fallbackFolderOrModuleArtist: String = ""
    ): Pair<String, String> {
        val cleanTitle = rawTitle.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .let { t ->
                val ext = t.substringAfterLast('.', "").lowercase(Locale.US)
                if (ext in TRACKER_EXTENSIONS && '.' in t) t.substringBeforeLast('.') else t
            }
            .replace('_', ' ')
            .trim()
            .ifBlank { "Untitled Track" }

        val cleanArtist = rawArtist.trim()
            .takeIf { it.isNotEmpty() && !it.equals("<unknown>", ignoreCase = true) }
            ?: fallbackFolderOrModuleArtist.trim()
                .takeIf { it.isNotEmpty() && !it.equals("<unknown>", ignoreCase = true) }
            ?: if (extensionOrHint.lowercase(Locale.US) in TRACKER_EXTENSIONS) {
                "Tracker Module"
            } else {
                UNKNOWN_ARTIST
            }
        return cleanTitle to cleanArtist
    }

    fun buildPlayingNowJson(track: ListenSubmissionTrack): String {
        require(!track.isHiddenNomedia) { "Refusing to build ListenBrainz payload for hidden .nomedia file" }
        val payloadObj = ImmichJson.obj(
            "listen_type" to "playing_now",
            "payload" to listOf(
                ImmichJson.obj(
                    "track_metadata" to buildTrackMetadataObj(
                        title = track.trackTitle,
                        artist = track.artistName,
                        release = track.releaseName,
                        durationMs = track.durationMs,
                        trackNumber = track.trackNumber,
                        originSource = track.originSource
                    )
                )
            )
        )
        return ImmichJson.stringify(payloadObj)
    }

    fun buildSingleJson(track: ListenSubmissionTrack, listenedAtSec: Long): String {
        require(!track.isHiddenNomedia) { "Refusing to build ListenBrainz payload for hidden .nomedia file" }
        val payloadObj = ImmichJson.obj(
            "listen_type" to "single",
            "payload" to listOf(
                ImmichJson.obj(
                    "listened_at" to listenedAtSec.coerceAtLeast(1L),
                    "track_metadata" to buildTrackMetadataObj(
                        title = track.trackTitle,
                        artist = track.artistName,
                        release = track.releaseName,
                        durationMs = track.durationMs,
                        trackNumber = track.trackNumber,
                        originSource = track.originSource
                    )
                )
            )
        )
        return ImmichJson.stringify(payloadObj)
    }

    fun buildImportBatchJson(rows: List<ListenBrainzPendingScrobbleEntity>): String {
        val batch = rows.take(MAX_IMPORT_BATCH_SIZE)
        val payloadObj = ImmichJson.obj(
            "listen_type" to "import",
            "payload" to batch.map { row ->
                ImmichJson.obj(
                    "listened_at" to row.listenedAtSec.coerceAtLeast(1L),
                    "track_metadata" to buildTrackMetadataObj(
                        title = row.trackTitle,
                        artist = row.artistName,
                        release = row.releaseName,
                        durationMs = row.durationMs,
                        trackNumber = row.trackNumber,
                        originSource = row.originSource
                    )
                )
            }
        )
        return ImmichJson.stringify(payloadObj)
    }

    fun buildMalojaNewListenJson(
        trackTitle: String,
        artistName: String,
        releaseName: String,
        durationMs: Long,
        listenedAtSec: Long,
        token: String
    ): String {
        val map = mutableListOf<Pair<String, Any?>>(
            "title" to trackTitle.trim(),
            "artists" to listOf(artistName.trim().ifBlank { UNKNOWN_ARTIST }),
            "time" to listenedAtSec.coerceAtLeast(1L),
            "key" to token.trim()
        )
        if (releaseName.isNotBlank()) map += "album" to releaseName.trim()
        if (durationMs > 0L) map += "length" to (durationMs / 1000L).coerceAtLeast(1L)
        return ImmichJson.stringify(ImmichJson.obj(*map.toTypedArray()))
    }

    fun parseRateLimitHeaders(headers: Map<String, List<String>?>): ListenRateLimitInfo {
        fun headerValue(target: String): String? =
            headers.entries.firstOrNull { it.key.equals(target, ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?.trim()

        val remaining = headerValue("X-RateLimit-Remaining")?.toIntOrNull()
        val resetIn = headerValue("X-RateLimit-Reset-In")?.toLongOrNull()
            ?: headerValue("Retry-After")?.toLongOrNull()
            ?: 0L
        return ListenRateLimitInfo(
            remaining = remaining,
            resetInSeconds = resetIn.coerceAtLeast(0L)
        )
    }

    fun parseValidateTokenUsername(json: String): String? {
        val root = ImmichJson.parseObjectOrNull(json) ?: return null
        if (root.boolean("valid") == false) return null
        return root.nonBlankString("user_name")
    }

    private fun buildTrackMetadataObj(
        title: String,
        artist: String,
        release: String,
        durationMs: Long,
        trackNumber: Int,
        originSource: String
    ) = ImmichJson.obj(
        "artist_name" to artist.trim().ifBlank { UNKNOWN_ARTIST },
        "track_name" to title.trim(),
        "release_name" to release.trim().takeIf { it.isNotEmpty() },
        "additional_info" to ImmichJson.obj(
            "media_player" to "1337 Suite",
            "submission_client" to "1337 Suite",
            "duration_ms" to durationMs.takeIf { it > 0L },
            "tracknumber" to trackNumber.takeIf { it > 0 },
            "origin_source" to originSource.takeIf { it.isNotBlank() }
        )
    )
}
