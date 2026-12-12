package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity

/**
 * Pure-Kotlin policy governing zero-video-decoder `audioOnlyMode` for `ExoPlayer`, `LibVLC`,
 * and Jellyfin cellular/Tier-2 audio-saver streaming.
 */
object AudioOnlyTrackPolicy {
    const val AUDIO_ONLY_MAX_BITRATE_BPS = 192_000L
    const val AUDIO_ONLY_STREAM_BITRATE_BPS = 160_000L

    data class ExoTrackDisableFlags(
        val disableVideo: Boolean,
        val disableText: Boolean
    )

    fun computeExoTrackTypesDisabled(audioOnlyMode: Boolean): ExoTrackDisableFlags =
        ExoTrackDisableFlags(disableVideo = audioOnlyMode, disableText = audioOnlyMode)

    fun computeVlcMediaOptions(
        audioOnlyMode: Boolean,
        soundFontPath: String?
    ): List<String> = buildList {
        if (audioOnlyMode) add(":no-video")
        if (!soundFontPath.isNullOrBlank()) add(":soundfont=$soundFontPath")
    }

    fun shouldFallbackToVlcForUnsupportedTracks(
        audioOnlyMode: Boolean,
        unsupportedVideo: Boolean,
        unsupportedAudio: Boolean,
        hasStyledSubtitle: Boolean
    ): Boolean = if (audioOnlyMode) {
        unsupportedAudio
    } else {
        unsupportedVideo || unsupportedAudio || hasStyledSubtitle
    }

    fun shouldPreferJellyfinAudioOnlyTranscode(
        audioOnlyMode: Boolean,
        tierState: TwoTierConnectionState,
        isMeteredOrCellular: Boolean
    ): Boolean = audioOnlyMode && (tierState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED || isMeteredOrCellular)
}

/**
 * Shared 2-way millisecond position sync helper between Android Auto / background video-audio
 * playback ([FolderAudioSessionController]) and parked playback in `MediaViewerScreen`
 * ([PlaybackProgressStore]).
 */
object VideoAudioProgressSync {

    private const val COMPLETED_MARGIN_MS = 2_000L

    fun resolveResumePositionMs(
        saved: PlaybackProgressEntity?,
        explicitStartMs: Long? = null
    ): Long {
        if (explicitStartMs != null) return explicitStartMs.coerceAtLeast(0L)
        if (saved == null || saved.positionMs <= 0L) return 0L
        if (saved.durationMs > 0L && saved.positionMs >= saved.durationMs - COMPLETED_MARGIN_MS) {
            return 0L
        }
        return saved.positionMs
    }

    suspend fun recordProgress(
        progressStore: PlaybackProgressStore,
        mediaUri: String,
        bucketId: String,
        title: String,
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float = 1.0f,
        isAudiobookMode: Boolean = false,
        markPausedNow: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        if (mediaUri.isBlank() || mediaUri.contains("cryptomator_", ignoreCase = true)) return
        progressStore.saveProgress(
            mediaUri = mediaUri,
            bucketId = bucketId,
            title = title,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            playbackSpeed = playbackSpeed,
            isAudiobookMode = isAudiobookMode,
            markPausedNow = markPausedNow,
            nowEpochMs = nowEpochMs
        )
    }
}
