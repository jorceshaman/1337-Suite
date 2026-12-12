package com.danielsapps.suite1337.core.music.auto

import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.data.local.PlaylistEntity

enum class AutoPlaybackContext {
    MUSIC_OR_TRACKER,
    LIVE_RADIO,
    VIDEO_AUDIOBOOK_PODCAST
}

enum class AutoCabinButtonAction(val sessionCommandId: String) {
    TOGGLE_SHUFFLE("com.danielsapps.suite1337.cmd.TOGGLE_SHUFFLE"),
    CYCLE_REPEAT("com.danielsapps.suite1337.cmd.CYCLE_REPEAT"),
    TOGGLE_FAVORITE("com.danielsapps.suite1337.cmd.TOGGLE_FAVORITE"),
    TOGGLE_RADIO_FAVORITE("com.danielsapps.suite1337.cmd.TOGGLE_RADIO_FAVORITE"),
    TOGGLE_RADIO_DVR("com.danielsapps.suite1337.cmd.TOGGLE_RADIO_DVR"),
    REWIND_15S("com.danielsapps.suite1337.cmd.REWIND_15S"),
    FAST_FORWARD_30S("com.danielsapps.suite1337.cmd.FAST_FORWARD_30S"),
    CYCLE_SPEED("com.danielsapps.suite1337.cmd.CYCLE_SPEED"),
    TOGGLE_CABIN_VOICE_FOCUS("com.danielsapps.suite1337.cmd.TOGGLE_CABIN_VOICE_FOCUS")
}

data class AutoCabinButtonSpec(
    val action: AutoCabinButtonAction,
    val isActive: Boolean = false,
    val speedLabel: Float? = null,
    val repeatMode: String? = null
)

/**
 * Pure-Kotlin planner switching Android Auto custom cabin `CommandButton`s based on the active
 * playback context:
 * - *Music / Trackers:* Shuffle, Repeat, Favorite.
 * - *Live Radio:* Favorite Station, Record Stream (DVR) toggle.
 * - *Videos (Audio), Audiobooks & Podcasts:* `-15s` Rewind, `+30s` Fast-Forward, Speed Cycle
 *   (`1.0x -> 1.25x -> 1.5x -> 2.0x -> 1.0x`), and Cabin Voice Focus.
 */
object AutoCabinControlsPlanner {

    private val SPEED_STEPS = listOf(1.0f, 1.25f, 1.5f, 2.0f)

    fun nextCarPlaybackSpeed(currentSpeed: Float): Float {
        val idx = SPEED_STEPS.indexOfFirst { kotlin.math.abs(it - currentSpeed) < 0.05f }
        return if (idx < 0) 1.25f else SPEED_STEPS[(idx + 1) % SPEED_STEPS.size]
    }

    fun resolveContext(state: FolderAudioSessionState): AutoPlaybackContext {
        if (state.isLiveRadio) return AutoPlaybackContext.LIVE_RADIO
        val uri = state.currentTrack?.uri?.toString().orEmpty()
        val bucket = state.currentTrack?.bucketId.orEmpty()
        val isVideoOrLongForm = state.isVideoAudioHandoff ||
            state.currentTrack?.isVideo == true ||
            state.isAudiobookMode ||
            bucket.startsWith("podcast:") ||
            AudiobookshelfUriCodec.isAudiobookshelfAudioUri(uri)
        return if (isVideoOrLongForm) {
            AutoPlaybackContext.VIDEO_AUDIOBOOK_PODCAST
        } else {
            AutoPlaybackContext.MUSIC_OR_TRACKER
        }
    }

    fun planButtons(
        context: AutoPlaybackContext,
        shuffleEnabled: Boolean = false,
        repeatMode: String = PlaylistEntity.REPEAT_ALL,
        isCurrentFavorite: Boolean = false,
        isRadioRecordingDvr: Boolean = false,
        playbackSpeed: Float = 1.0f,
        voiceFocusMode: VoiceFocusMode = VoiceFocusMode.OFF
    ): List<AutoCabinButtonSpec> = when (context) {
        AutoPlaybackContext.MUSIC_OR_TRACKER -> listOf(
            AutoCabinButtonSpec(AutoCabinButtonAction.TOGGLE_SHUFFLE, isActive = shuffleEnabled),
            AutoCabinButtonSpec(AutoCabinButtonAction.CYCLE_REPEAT, isActive = repeatMode != PlaylistEntity.REPEAT_OFF, repeatMode = repeatMode),
            AutoCabinButtonSpec(AutoCabinButtonAction.TOGGLE_FAVORITE, isActive = isCurrentFavorite)
        )
        AutoPlaybackContext.LIVE_RADIO -> listOf(
            AutoCabinButtonSpec(AutoCabinButtonAction.TOGGLE_RADIO_FAVORITE, isActive = isCurrentFavorite),
            AutoCabinButtonSpec(AutoCabinButtonAction.TOGGLE_RADIO_DVR, isActive = isRadioRecordingDvr)
        )
        AutoPlaybackContext.VIDEO_AUDIOBOOK_PODCAST -> listOf(
            AutoCabinButtonSpec(AutoCabinButtonAction.REWIND_15S),
            AutoCabinButtonSpec(AutoCabinButtonAction.FAST_FORWARD_30S),
            AutoCabinButtonSpec(AutoCabinButtonAction.CYCLE_SPEED, isActive = kotlin.math.abs(playbackSpeed - 1.0f) > 0.05f, speedLabel = playbackSpeed),
            AutoCabinButtonSpec(AutoCabinButtonAction.TOGGLE_CABIN_VOICE_FOCUS, isActive = voiceFocusMode == VoiceFocusMode.VOICE_FOCUS)
        )
    }
}
