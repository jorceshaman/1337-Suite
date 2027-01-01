package com.danielsapps.suite1337.core.player

import android.media.AudioManager
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.LiveAudioLevelerProfiles
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.media.dsp.AudioOutputRouteKey
import com.danielsapps.suite1337.core.media.dsp.DspOutputProfileSnapshot
import com.danielsapps.suite1337.core.media.dsp.EqUserPreset
import com.danielsapps.suite1337.core.media.dsp.RoomReverbPreset
import com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset
import com.danielsapps.suite1337.core.music.dsp.PeqBand
import com.danielsapps.suite1337.core.music.dsp.UsbDacBitPerfectStatus
import com.danielsapps.suite1337.core.ui.UiText

enum class AudioLevelingMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int
) {
    OFF(R.string.player_leveling_off_label, R.string.player_leveling_off_desc),
    GENTLE(R.string.player_leveling_gentle_label, R.string.player_leveling_gentle_desc),
    NIGHT_MODE(R.string.player_leveling_night_label, R.string.player_leveling_night_desc)
}

enum class VoiceFocusMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int
) {
    OFF(R.string.player_voice_off_label, R.string.player_voice_off_desc),
    VOICE_FOCUS(R.string.player_voice_focus_label, R.string.player_voice_focus_desc),
    NOISE_ERASER(R.string.player_voice_noise_label, R.string.player_voice_noise_desc)
}

/**
 * 16 genre presets + FLAT, HEADPHONES, and CUSTOM (keeping existing enum constant names intact).
 */
enum class GraphicEqPreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val bandGainsDb: List<Float>,
    val isGenrePreset: Boolean = true
) {
    FLAT(R.string.music_eq_preset_flat, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), isGenrePreset = false),
    BASS_BOOST(R.string.music_eq_preset_bass_boost, listOf(7f, 6f, 4f, 1.5f, 0f, 0f, 0f, 0f, 0.5f, 1f)),
    ROCK(R.string.music_eq_preset_rock, listOf(5f, 4f, 1.5f, -1f, -2f, -0.5f, 2f, 3.5f, 4.5f, 4.5f)),
    POP(R.string.music_eq_preset_pop, listOf(-1f, 1.5f, 3.5f, 4f, 2f, 0f, -1f, -0.5f, 1.5f, 2.5f)),
    JAZZ(R.string.music_eq_preset_jazz, listOf(3.5f, 2.5f, 1f, 1.5f, -1.5f, -1.5f, 0f, 1.5f, 3f, 3.5f)),
    CLASSICAL(R.string.music_eq_preset_classical, listOf(4f, 2.5f, 0f, 0f, 0f, 0f, -1.5f, 1.5f, 3f, 4f)),
    ELECTRONIC(R.string.music_eq_preset_electronic, listOf(6f, 5f, 2f, 0f, -2.5f, 1.5f, 0.5f, 3f, 4.5f, 5f)),
    HIP_HOP(R.string.music_eq_preset_hip_hop, listOf(6.5f, 5.5f, 2.5f, 1f, -1f, -1f, 1f, 1.5f, 2.5f, 3f)),
    METAL(R.string.music_eq_preset_metal, listOf(5.5f, 4f, 0.5f, -2f, -3.5f, 0.5f, 3f, 4.5f, 4.5f, 4f)),
    ACOUSTIC(R.string.music_eq_preset_acoustic, listOf(3f, 2.5f, 1f, 0.5f, 1.5f, 1.5f, 2.5f, 3f, 2.5f, 1.5f)),
    VOCAL(R.string.music_eq_preset_vocal, listOf(-2.5f, -1.5f, 0f, 2f, 4.5f, 5f, 3.5f, 1.5f, 0f, -1.5f)),
    INDIE(R.string.music_eq_preset_indie, listOf(2f, 1.5f, 0f, -1f, -1f, 1f, 2.5f, 3f, 2.5f, 1.5f)),
    RNB(R.string.music_eq_preset_rnb, listOf(5.5f, 4.5f, 2f, 0.5f, -1f, 0.5f, 1.5f, 2.5f, 2.5f, 3f)),
    COUNTRY(R.string.music_eq_preset_country, listOf(2.5f, 1.5f, 0f, 0.5f, 1.5f, 2f, 2.5f, 2f, 1.5f, 1f)),
    BLUES(R.string.music_eq_preset_blues, listOf(3.5f, 3f, 1.5f, 0.5f, 0f, 1f, 2f, 2.5f, 2f, 1.5f)),
    DANCE(R.string.music_eq_preset_dance, listOf(6.5f, 5.5f, 3f, 0f, -1.5f, 1.5f, 2f, 3.5f, 4f, 4.5f)),
    LOUDNESS(R.string.music_eq_preset_loudness, listOf(6f, 4.5f, 1.5f, -1f, -2f, -1f, 1f, 3.5f, 5.5f, 6f)),
    PODCAST(R.string.music_eq_preset_podcast, listOf(-5f, -3.5f, -1f, 1.5f, 4f, 4.5f, 3.5f, 1.5f, -1f, -2.5f)),
    HEADPHONES(R.string.music_eq_preset_headphones, listOf(3.5f, 2.5f, 1f, 0f, -1f, 0.5f, 2f, 3f, 2f, 1f), isGenrePreset = false),
    CUSTOM(R.string.music_eq_preset_custom, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), isGenrePreset = false)
}

enum class ReplayGainMode(@param:StringRes @get:StringRes val labelRes: Int) {
    OFF(R.string.music_eq_rg_off),
    TRACK(R.string.music_eq_rg_track),
    ALBUM(R.string.music_eq_rg_album),
    SMART(R.string.music_eq_rg_smart)
}

data class AudioEffectsState(
    val levelingMode: AudioLevelingMode = AudioLevelingMode.OFF,
    val voiceFocusMode: VoiceFocusMode = VoiceFocusMode.OFF,
    val eqEnabled: Boolean = false,
    val eqPreset: GraphicEqPreset = GraphicEqPreset.FLAT,
    val eqBandGainsDb: List<Float> = GraphicEqPreset.FLAT.bandGainsDb,
    val preampDb: Float = 0f,
    val peqEnabled: Boolean = false,
    val peqBands: List<PeqBand> = emptyList(),
    val peqPreampDb: Float = 0f,
    val bs2bPreset: Bs2bCrossfeedPreset = Bs2bCrossfeedPreset.OFF,
    val bs2bCutoffHz: Int = 700,
    val bs2bFeedDb: Float = 4.5f,
    val bitPerfectUsbDacEnabled: Boolean = false,
    val usbDacStatus: UsbDacBitPerfectStatus = UsbDacBitPerfectStatus(),
    val softLimiterEnabled: Boolean = true,
    val bassBoostPercent: Int = 0,
    val trebleEnhancePercent: Int = 0,
    val virtualizerPercent: Int = 0,
    val roomReverbPreset: RoomReverbPreset = RoomReverbPreset.NONE,
    val channelBalancePercent: Float = 0f,
    val monoDownmix: Boolean = false,
    val replayGainMode: ReplayGainMode = ReplayGainMode.OFF,
    val replayGainPreventClipping: Boolean = true,
    val activeReplayGainOffsetDb: Float = 0f,
    val userPresets: List<EqUserPreset> = emptyList(),
    val activeUserPresetId: String? = null,
    val autoOutputProfilesEnabled: Boolean = false,
    val perBluetoothDeviceProfiles: Boolean = true,
    val activeOutputRoute: AudioOutputRouteKey = AudioOutputRouteKey(AudioOutputProfileType.SPEAKER),
    val outputProfiles: Map<String, DspOutputProfileSnapshot> = emptyMap(),
    val crossfadeDurationSec: Int = 0,
    val smoothPauseResumeFade: Boolean = false,
    val visualizerEnabled: Boolean = false,
    val isAttachedToHardwareSession: Boolean = false,
    val attachedSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE,
    val statusText: UiText? = null,
    val liveLevelerMode: LiveLevelerMode = LiveLevelerMode.OFF,
    val liveLevelerStrengthPercent: Int = LiveAudioLevelerProfiles.DEFAULT_STRENGTH_PERCENT,
    val liveVoiceClarityLift: Boolean = true,
    val liveBoostGainMb: Int = 0,
    val liveAntiClipLimiterEnabled: Boolean = true
) {
    val hasActiveHardwareEffects: Boolean
        get() = levelingMode != AudioLevelingMode.OFF ||
            liveLevelerMode != LiveLevelerMode.OFF ||
            liveBoostGainMb > 0 ||
            voiceFocusMode != VoiceFocusMode.OFF ||
            eqEnabled ||
            bassBoostPercent > 0 ||
            trebleEnhancePercent > 0 ||
            (replayGainMode != ReplayGainMode.OFF && activeReplayGainOffsetDb != 0f)

    val hasActiveEffects: Boolean
        get() = hasActiveHardwareEffects ||
            peqEnabled ||
            bs2bPreset != Bs2bCrossfeedPreset.OFF ||
            virtualizerPercent > 0 ||
            roomReverbPreset != RoomReverbPreset.NONE ||
            channelBalancePercent != 0f ||
            monoDownmix

    fun toOutputProfileSnapshot(): DspOutputProfileSnapshot = DspOutputProfileSnapshot(
        eqEnabled = eqEnabled,
        presetName = eqPreset.name,
        bandGainsDb = eqBandGainsDb,
        preampDb = preampDb,
        bassBoostPercent = bassBoostPercent,
        trebleEnhancePercent = trebleEnhancePercent,
        virtualizerPercent = virtualizerPercent,
        roomReverbPreset = roomReverbPreset,
        channelBalancePercent = channelBalancePercent,
        monoDownmix = monoDownmix
    )
}
