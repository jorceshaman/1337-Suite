package com.danielsapps.suite1337.core.player

import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.media.dsp.AudioOutputRouteKey
import com.danielsapps.suite1337.core.media.dsp.AutoEqCurveParser
import com.danielsapps.suite1337.core.media.dsp.AutoEqImportResult
import com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor
import com.danielsapps.suite1337.core.media.dsp.DspOutputProfileSnapshot
import com.danielsapps.suite1337.core.media.dsp.EqUserPreset
import com.danielsapps.suite1337.core.media.dsp.ReplayGainCalculator
import com.danielsapps.suite1337.core.media.dsp.RoomReverbPreset
import com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset
import com.danielsapps.suite1337.core.music.dsp.ParametricAutoEqImportResult
import com.danielsapps.suite1337.core.music.dsp.ParametricEqAndBs2bAudioProcessor
import com.danielsapps.suite1337.core.music.dsp.ParametricEqMath
import com.danielsapps.suite1337.core.music.dsp.PeqBand
import com.danielsapps.suite1337.core.music.dsp.PeqFilterType
import com.danielsapps.suite1337.core.music.dsp.UsbDacBitPerfectController
import com.danielsapps.suite1337.core.music.dsp.UsbDacBitPerfectStatus
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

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
    val statusText: UiText? = null
) {
    val hasActiveHardwareEffects: Boolean
        get() = levelingMode != AudioLevelingMode.OFF ||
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

/**
 * Lifecycle-safe real-time audio effects controller managing:
 * - Android API 28+ [DynamicsProcessing] (`PreEq` + 4-band `Mbc` + 10-band `PostEq` with bass/treble
 *   shaping + soft-knee `Limiter`).
 * - Lazy [Virtualizer] & [PresetReverb] (instantiated strictly when > 0 / non-NONE).
 * - Media3 [ChannelBalanceAndGainAudioProcessor] (L/R balance, mono downmix, software preamp/RG
 *   fallback, soft-knee anti-clip limiter, smooth pause/resume fade).
 * - Strict zero-idle-RAM cleanup: hardware effects are released immediately whenever playback stops
 *   or pauses, or all effects are turned off.
 */
class PlaybackAudioEffectsController(
    val channelProcessor: ChannelBalanceAndGainAudioProcessor? = null,
    val peqAndBs2bProcessor: ParametricEqAndBs2bAudioProcessor? = null,
    private val usbDacController: UsbDacBitPerfectController? = null,
    private val onPersistDspState: ((AudioEffectsState) -> Unit)? = null
) {

    private val _state = MutableStateFlow(AudioEffectsState())
    val state: StateFlow<AudioEffectsState> = _state.asStateFlow()

    private val effectLock = Any()
    private val mainHandler = android.os.Looper.getMainLooper()?.let { android.os.Handler(it) }
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var currentSessionId: Int = 0
    private var isPlaybackActive: Boolean = false
    @Volatile
    private var isReleased: Boolean = false
    private var isAndroidAutoConnected: Boolean = false
    private var preCarOutputRoute: AudioOutputRouteKey? = null
    private var preCarVoiceFocusMode: VoiceFocusMode? = null

    /**
     * Auto-applies the **Car / Bluetooth** DSP profile on Android Auto connect and optionally enables
     * Cabin Voice Focus speech boost over road noise. Restores prior route/mode on disconnect.
     */
    fun onAndroidAutoConnectionChanged(connected: Boolean, autoVoiceFocusInCar: Boolean) {
        if (isReleased || isAndroidAutoConnected == connected) return
        isAndroidAutoConnected = connected
        if (connected) {
            val cur = _state.value
            preCarOutputRoute = cur.activeOutputRoute
            preCarVoiceFocusMode = cur.voiceFocusMode
            val carKey = AudioOutputRouteKey(AudioOutputProfileType.USB_DAC_CAR)
            val fallbackBtKey = AudioOutputRouteKey(AudioOutputProfileType.BLUETOOTH)
            val targetSnap = cur.outputProfiles[carKey.storageKey(cur.perBluetoothDeviceProfiles)]
                ?: cur.outputProfiles[fallbackBtKey.storageKey(cur.perBluetoothDeviceProfiles)]
            _state.update { state ->
                val withRoute = state.copy(activeOutputRoute = carKey)
                val withProfile = if (targetSnap != null) applySnapshot(withRoute, targetSnap) else withRoute
                if (autoVoiceFocusInCar) {
                    withProfile.copy(voiceFocusMode = VoiceFocusMode.VOICE_FOCUS)
                } else {
                    withProfile
                }
            }
            reconfigureEffect()
        } else {
            val restoreRoute = preCarOutputRoute
            val restoreVoice = preCarVoiceFocusMode
            preCarOutputRoute = null
            preCarVoiceFocusMode = null
            _state.update { state ->
                var next = if (restoreRoute != null) state.copy(activeOutputRoute = restoreRoute) else state
                if (restoreVoice != null) {
                    next = next.copy(voiceFocusMode = restoreVoice)
                }
                next
            }
            reconfigureEffect()
        }
    }

    fun hydratePersistedState(
        userPresets: List<EqUserPreset>,
        outputProfiles: Map<String, DspOutputProfileSnapshot>,
        autoOutputProfilesEnabled: Boolean,
        perBluetoothDeviceProfiles: Boolean,
        replayGainMode: ReplayGainMode,
        replayGainPreventClipping: Boolean,
        softLimiterEnabled: Boolean,
        crossfadeDurationSec: Int,
        smoothPauseResumeFade: Boolean,
        peqEnabled: Boolean = false,
        peqBands: List<PeqBand> = emptyList(),
        peqPreampDb: Float = 0f,
        bs2bPreset: Bs2bCrossfeedPreset = Bs2bCrossfeedPreset.OFF,
        bs2bCutoffHz: Int = 700,
        bs2bFeedDb: Float = 4.5f,
        bitPerfectUsbDacEnabled: Boolean = false
    ) {
        if (isReleased) return
        usbDacController?.setEnabled(bitPerfectUsbDacEnabled)
        val usbStatus = usbDacController?.status?.value ?: UsbDacBitPerfectStatus()
        _state.update { cur ->
            val routeKey = cur.activeOutputRoute.storageKey(perBluetoothDeviceProfiles)
            val savedSnap = if (autoOutputProfilesEnabled) outputProfiles[routeKey] else null
            val merged = cur.copy(
                userPresets = userPresets,
                outputProfiles = outputProfiles,
                autoOutputProfilesEnabled = autoOutputProfilesEnabled,
                perBluetoothDeviceProfiles = perBluetoothDeviceProfiles,
                replayGainMode = replayGainMode,
                replayGainPreventClipping = replayGainPreventClipping,
                softLimiterEnabled = softLimiterEnabled,
                crossfadeDurationSec = crossfadeDurationSec.coerceIn(0, MAX_CROSSFADE_SECONDS),
                smoothPauseResumeFade = smoothPauseResumeFade,
                peqEnabled = peqEnabled,
                peqBands = peqBands,
                peqPreampDb = peqPreampDb.coerceIn(ParametricEqMath.MIN_GAIN_DB, ParametricEqMath.MAX_GAIN_DB),
                bs2bPreset = bs2bPreset,
                bs2bCutoffHz = bs2bCutoffHz.coerceIn(300, 2000),
                bs2bFeedDb = bs2bFeedDb.coerceIn(1f, 15f),
                bitPerfectUsbDacEnabled = bitPerfectUsbDacEnabled,
                usbDacStatus = usbStatus
            )
            if (savedSnap != null) applySnapshot(merged, savedSnap) else merged
        }
        syncChannelProcessor()
        reconfigureEffect()
    }

    fun setPlaybackActive(active: Boolean) {
        if (isReleased) return
        if (isPlaybackActive == active) return
        isPlaybackActive = active
        if (!active) {
            releaseHardwareEffectsOnly()
            _state.update { it.copy(isAttachedToHardwareSession = false) }
        } else {
            reconfigureEffect()
        }
    }

    fun attachToAudioSession(audioSessionId: Int) {
        if (isReleased) return
        if (audioSessionId == currentSessionId &&
            (!isPlaybackActive || dynamicsProcessing != null || !_state.value.hasActiveHardwareEffects)
        ) {
            syncChannelProcessor()
            return
        }
        currentSessionId = audioSessionId
        reconfigureEffect()
    }

    fun setLevelingMode(mode: AudioLevelingMode) {
        if (isReleased) return
        _state.update { it.copy(levelingMode = mode) }
        reconfigureEffect()
    }

    fun setVoiceFocusMode(mode: VoiceFocusMode) {
        if (isReleased) return
        _state.update { it.copy(voiceFocusMode = mode) }
        reconfigureEffect()
    }

    fun setEqEnabled(enabled: Boolean) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(eqEnabled = enabled) }
    }

    fun applyEqPreset(preset: GraphicEqPreset) {
        if (isReleased) return
        mutateProfileAndPersist {
            it.copy(
                eqEnabled = true,
                eqPreset = preset,
                activeUserPresetId = null,
                eqBandGainsDb = preset.bandGainsDb
            )
        }
    }

    fun resetEqFlat() {
        if (isReleased) return
        mutateProfileAndPersist {
            it.copy(
                eqPreset = GraphicEqPreset.FLAT,
                activeUserPresetId = null,
                eqBandGainsDb = GraphicEqPreset.FLAT.bandGainsDb,
                preampDb = 0f,
                bassBoostPercent = 0,
                trebleEnhancePercent = 0,
                virtualizerPercent = 0,
                roomReverbPreset = RoomReverbPreset.NONE,
                channelBalancePercent = 0f,
                monoDownmix = false
            )
        }
    }

    fun setEqBandGain(bandIndex: Int, gainDb: Float) {
        if (isReleased || bandIndex !in 0 until GRAPHIC_EQ_BAND_COUNT) return
        val clamped = gainDb.coerceIn(MIN_BAND_DB, MAX_BAND_DB)
        mutateProfileAndPersist { cur ->
            val updated = cur.eqBandGainsDb.toMutableList()
            while (updated.size < GRAPHIC_EQ_BAND_COUNT) updated.add(0f)
            updated[bandIndex] = clamped
            cur.copy(
                eqEnabled = true,
                eqPreset = GraphicEqPreset.CUSTOM,
                activeUserPresetId = null,
                eqBandGainsDb = updated
            )
        }
    }

    fun setPreampDb(gainDb: Float) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(preampDb = gainDb.coerceIn(MIN_BAND_DB, MAX_BAND_DB)) }
    }

    fun setSoftLimiterEnabled(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(softLimiterEnabled = enabled) }
        reconfigureEffect()
        persistCurrent()
    }

    fun setBassBoostPercent(percent: Int) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(bassBoostPercent = percent.coerceIn(0, 100)) }
    }

    fun setTrebleEnhancePercent(percent: Int) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(trebleEnhancePercent = percent.coerceIn(0, 100)) }
    }

    fun setVirtualizerPercent(percent: Int) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(virtualizerPercent = percent.coerceIn(0, 100)) }
    }

    fun setRoomReverbPreset(preset: RoomReverbPreset) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(roomReverbPreset = preset) }
    }

    fun setChannelBalancePercent(percent: Float) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(channelBalancePercent = percent.coerceIn(-100f, 100f)) }
    }

    fun setMonoDownmix(enabled: Boolean) {
        if (isReleased) return
        mutateProfileAndPersist { it.copy(monoDownmix = enabled) }
    }

    fun setReplayGainMode(mode: ReplayGainMode) {
        if (isReleased) return
        _state.update { it.copy(replayGainMode = mode) }
        reconfigureEffect()
        persistCurrent()
    }

    fun setReplayGainPreventClipping(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(replayGainPreventClipping = enabled) }
        reconfigureEffect()
        persistCurrent()
    }

    fun setActiveReplayGainOffsetDb(offsetDb: Float) {
        if (isReleased) return
        val clamped = offsetDb.coerceIn(-24f, 24f)
        if (_state.value.activeReplayGainOffsetDb == clamped) return
        _state.update { it.copy(activeReplayGainOffsetDb = clamped) }
        if (_state.value.replayGainMode != ReplayGainMode.OFF) {
            scheduleReconfigureOnMain()
        }
    }

    fun setCrossfadeDurationSec(seconds: Int) {
        if (isReleased) return
        _state.update { it.copy(crossfadeDurationSec = seconds.coerceIn(0, MAX_CROSSFADE_SECONDS)) }
        persistCurrent()
    }

    fun setSmoothPauseResumeFade(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(smoothPauseResumeFade = enabled) }
        persistCurrent()
    }

    fun saveCurrentAsUserPreset(name: String): EqUserPreset? {
        if (isReleased) return null
        val cleanName = name.trim().take(48)
        if (cleanName.isEmpty()) return null
        val cur = _state.value
        val preset = EqUserPreset(
            id = "eq_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            bandGainsDb = normalizeBands(cur.eqBandGainsDb),
            preampDb = cur.preampDb,
            bassBoostPercent = cur.bassBoostPercent,
            trebleEnhancePercent = cur.trebleEnhancePercent,
            virtualizerPercent = cur.virtualizerPercent,
            roomReverbPreset = cur.roomReverbPreset,
            channelBalancePercent = cur.channelBalancePercent,
            monoDownmix = cur.monoDownmix
        )
        _state.update {
            it.copy(
                userPresets = it.userPresets + preset,
                activeUserPresetId = preset.id,
                eqPreset = GraphicEqPreset.CUSTOM
            )
        }
        persistCurrent()
        return preset
    }

    fun applyUserPreset(preset: EqUserPreset) {
        if (isReleased) return
        mutateProfileAndPersist {
            it.copy(
                eqEnabled = true,
                eqPreset = GraphicEqPreset.CUSTOM,
                activeUserPresetId = preset.id,
                eqBandGainsDb = normalizeBands(preset.bandGainsDb),
                preampDb = preset.preampDb.coerceIn(MIN_BAND_DB, MAX_BAND_DB),
                bassBoostPercent = preset.bassBoostPercent.coerceIn(0, 100),
                trebleEnhancePercent = preset.trebleEnhancePercent.coerceIn(0, 100),
                virtualizerPercent = preset.virtualizerPercent.coerceIn(0, 100),
                roomReverbPreset = preset.roomReverbPreset,
                channelBalancePercent = preset.channelBalancePercent.coerceIn(-100f, 100f),
                monoDownmix = preset.monoDownmix
            )
        }
    }

    fun deleteUserPreset(presetId: String) {
        if (isReleased) return
        _state.update { cur ->
            cur.copy(
                userPresets = cur.userPresets.filterNot { it.id == presetId },
                activeUserPresetId = if (cur.activeUserPresetId == presetId) null else cur.activeUserPresetId
            )
        }
        persistCurrent()
    }

    fun importAutoEqCurve(rawText: String): AutoEqImportResult? {
        if (isReleased) return null
        val parametric = ParametricEqMath.parseParametricAutoEq(rawText)
        val parsed = AutoEqCurveParser.parse(rawText)
        if (parametric == null && parsed == null) return null
        mutateProfileAndPersist { cur ->
            val withGraphic = if (parsed != null) {
                cur.copy(
                    eqEnabled = if (parametric?.wasExactParametric == true) cur.eqEnabled else true,
                    eqPreset = GraphicEqPreset.CUSTOM,
                    activeUserPresetId = null,
                    eqBandGainsDb = normalizeBands(parsed.bandGainsDb),
                    preampDb = parsed.preampDb.coerceIn(MIN_BAND_DB, MAX_BAND_DB)
                )
            } else cur
            if (parametric != null) {
                withGraphic.copy(
                    peqEnabled = true,
                    peqBands = parametric.bands,
                    peqPreampDb = parametric.preampDb.coerceIn(ParametricEqMath.MIN_GAIN_DB, ParametricEqMath.MAX_GAIN_DB)
                )
            } else withGraphic
        }
        return parsed ?: AutoEqImportResult(
            bandGainsDb = List(GRAPHIC_EQ_BAND_COUNT) { 0f },
            preampDb = parametric!!.preampDb,
            sourcePointCount = parametric.sourcePointCount
        )
    }

    // ---- Unlimited-Band Parametric EQ (PEQ), Bauer (bs2b) Crossfeed & Bit-Perfect USB DAC ----

    fun setPeqEnabled(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(peqEnabled = enabled) }
        syncChannelProcessor()
        persistCurrent()
    }

    fun setPeqPreampDb(preampDb: Float) {
        if (isReleased) return
        _state.update {
            it.copy(peqPreampDb = preampDb.coerceIn(ParametricEqMath.MIN_GAIN_DB, ParametricEqMath.MAX_GAIN_DB))
        }
        syncChannelProcessor()
        persistCurrent()
    }

    fun addPeqBand(
        filterType: PeqFilterType = PeqFilterType.PEAKING,
        frequencyHz: Float = 1000f,
        gainDb: Float = 0f,
        q: Float = 1.0f
    ) {
        if (isReleased) return
        val newBand = PeqBand(
            filterType = filterType,
            frequencyHz = frequencyHz.coerceIn(ParametricEqMath.MIN_FREQ_HZ, ParametricEqMath.MAX_FREQ_HZ),
            gainDb = gainDb.coerceIn(ParametricEqMath.MIN_GAIN_DB, ParametricEqMath.MAX_GAIN_DB),
            q = q.coerceIn(ParametricEqMath.MIN_Q, ParametricEqMath.MAX_Q)
        )
        _state.update { cur -> cur.copy(peqEnabled = true, peqBands = cur.peqBands + newBand) }
        syncChannelProcessor()
        persistCurrent()
    }

    fun updatePeqBand(updatedBand: PeqBand) {
        if (isReleased) return
        val clamped = updatedBand.copy(
            frequencyHz = updatedBand.frequencyHz.coerceIn(ParametricEqMath.MIN_FREQ_HZ, ParametricEqMath.MAX_FREQ_HZ),
            gainDb = updatedBand.gainDb.coerceIn(ParametricEqMath.MIN_GAIN_DB, ParametricEqMath.MAX_GAIN_DB),
            q = updatedBand.q.coerceIn(ParametricEqMath.MIN_Q, ParametricEqMath.MAX_Q)
        )
        _state.update { cur ->
            cur.copy(peqBands = cur.peqBands.map { if (it.id == clamped.id) clamped else it })
        }
        syncChannelProcessor()
        persistCurrent()
    }

    fun removePeqBand(bandId: String) {
        if (isReleased) return
        _state.update { cur -> cur.copy(peqBands = cur.peqBands.filterNot { it.id == bandId }) }
        syncChannelProcessor()
        persistCurrent()
    }

    fun clearPeqBands() {
        if (isReleased) return
        _state.update { it.copy(peqBands = emptyList(), peqPreampDb = 0f) }
        syncChannelProcessor()
        persistCurrent()
    }

    fun importParametricAutoEqProfile(rawText: String): ParametricAutoEqImportResult? {
        if (isReleased) return null
        val parsed = ParametricEqMath.parseParametricAutoEq(rawText) ?: return null
        _state.update {
            it.copy(
                peqEnabled = true,
                peqBands = parsed.bands,
                peqPreampDb = parsed.preampDb
            )
        }
        syncChannelProcessor()
        persistCurrent()
        return parsed
    }

    fun setBs2bPreset(preset: Bs2bCrossfeedPreset) {
        if (isReleased) return
        _state.update { cur ->
            cur.copy(
                bs2bPreset = preset,
                bs2bCutoffHz = if (preset == Bs2bCrossfeedPreset.CUSTOM || preset == Bs2bCrossfeedPreset.OFF) cur.bs2bCutoffHz else preset.cutoffHz,
                bs2bFeedDb = if (preset == Bs2bCrossfeedPreset.CUSTOM || preset == Bs2bCrossfeedPreset.OFF) cur.bs2bFeedDb else preset.feedDb
            )
        }
        syncChannelProcessor()
        persistCurrent()
    }

    fun setBs2bCustomParams(cutoffHz: Int, feedDb: Float) {
        if (isReleased) return
        _state.update {
            it.copy(
                bs2bPreset = Bs2bCrossfeedPreset.CUSTOM,
                bs2bCutoffHz = cutoffHz.coerceIn(300, 2000),
                bs2bFeedDb = feedDb.coerceIn(1f, 15f)
            )
        }
        syncChannelProcessor()
        persistCurrent()
    }

    fun setBitPerfectUsbDacEnabled(enabled: Boolean) {
        if (isReleased) return
        usbDacController?.setEnabled(enabled)
        val status = usbDacController?.status?.value ?: UsbDacBitPerfectStatus()
        _state.update {
            it.copy(
                bitPerfectUsbDacEnabled = enabled,
                usbDacStatus = status
            )
        }
        reconfigureEffect()
        persistCurrent()
    }

    fun cycleNextGenrePreset(): GraphicEqPreset {
        val genres = GraphicEqPreset.entries.filter { it.isGenrePreset || it == GraphicEqPreset.FLAT }
        val curIdx = genres.indexOf(_state.value.eqPreset)
        val next = genres[(curIdx + 1) % genres.size]
        applyEqPreset(next)
        return next
    }

    // ---- Per-Output Audio Profiles ----

    fun setAutoOutputProfilesEnabled(enabled: Boolean) {
        if (isReleased) return
        _state.update { cur ->
            val key = cur.activeOutputRoute.storageKey(cur.perBluetoothDeviceProfiles)
            val updatedProfiles = if (enabled) {
                cur.outputProfiles + (key to cur.toOutputProfileSnapshot())
            } else {
                cur.outputProfiles
            }
            cur.copy(
                autoOutputProfilesEnabled = enabled,
                outputProfiles = updatedProfiles
            )
        }
        persistCurrent()
    }

    fun setPerBluetoothDeviceProfiles(enabled: Boolean) {
        if (isReleased) return
        _state.update { it.copy(perBluetoothDeviceProfiles = enabled) }
        persistCurrent()
    }

    fun onOutputRouteChanged(newRoute: AudioOutputRouteKey) {
        if (isReleased) return
        usbDacController?.onDevicesChanged()
        val usbStatus = usbDacController?.status?.value ?: _state.value.usbDacStatus
        val cur = _state.value
        if (cur.activeOutputRoute == newRoute && cur.usbDacStatus == usbStatus) return
        _state.update { state ->
            val oldKey = state.activeOutputRoute.storageKey(state.perBluetoothDeviceProfiles)
            val newKey = newRoute.storageKey(state.perBluetoothDeviceProfiles)
            val savedMap = if (state.autoOutputProfilesEnabled) {
                state.outputProfiles + (oldKey to state.toOutputProfileSnapshot())
            } else {
                state.outputProfiles
            }
            val loaded = if (state.autoOutputProfilesEnabled) savedMap[newKey] else null
            val next = state.copy(
                activeOutputRoute = newRoute,
                outputProfiles = savedMap,
                usbDacStatus = usbStatus
            )
            if (loaded != null) applySnapshot(next, loaded) else next
        }
        reconfigureEffect()
        persistCurrent()
    }

    fun selectOutputProfileForEditing(type: AudioOutputProfileType) {
        onOutputRouteChanged(AudioOutputRouteKey(type = type, bluetoothDeviceName = null))
    }

    fun setVisualizerEnabled(enabled: Boolean) {
        _state.update { it.copy(visualizerEnabled = enabled) }
    }

    fun resetAll() {
        if (isReleased) return
        _state.update {
            it.copy(
                levelingMode = AudioLevelingMode.OFF,
                voiceFocusMode = VoiceFocusMode.OFF,
                eqEnabled = false,
                eqPreset = GraphicEqPreset.FLAT,
                activeUserPresetId = null,
                eqBandGainsDb = GraphicEqPreset.FLAT.bandGainsDb,
                preampDb = 0f,
                bassBoostPercent = 0,
                trebleEnhancePercent = 0,
                virtualizerPercent = 0,
                roomReverbPreset = RoomReverbPreset.NONE,
                channelBalancePercent = 0f,
                monoDownmix = false,
                replayGainMode = ReplayGainMode.OFF,
                activeReplayGainOffsetDb = 0f,
                statusText = null
            )
        }
        syncChannelProcessor()
        releaseHardwareEffectsOnly()
        persistCurrent()
    }

    /**
     * Releases hardware effects and clears the attached session without permanently terminating
     * this singleton controller (used when stopping or dismissing playback).
     */
    fun detachFromAudioSession() {
        isPlaybackActive = false
        currentSessionId = 0
        channelProcessor?.fadeMultiplier = 1.0f
        scheduleReleaseHardwareEffectsOnly()
        syncChannelProcessor(hardwareDpAttached = false)
        _state.update { it.copy(isAttachedToHardwareSession = false, attachedSessionId = 0) }
    }

    fun release() {
        isReleased = true
        isPlaybackActive = false
        synchronized(effectLock) { releaseHardwareEffectsOnly() }
        usbDacController?.release()
        peqAndBs2bProcessor?.bitPerfectBypass = false
        channelProcessor?.linearGain = 1.0f
        channelProcessor?.fadeMultiplier = 1.0f
        currentSessionId = 0
    }

    private fun scheduleReconfigureOnMain() {
        val h = mainHandler
        if (h == null || android.os.Looper.myLooper() == h.looper) {
            reconfigureEffect()
        } else {
            h.post { if (!isReleased) reconfigureEffect() }
        }
    }

    private fun scheduleReleaseHardwareEffectsOnly() {
        val h = mainHandler
        if (h == null || android.os.Looper.myLooper() == h.looper) {
            synchronized(effectLock) { releaseHardwareEffectsOnly() }
        } else {
            h.post { synchronized(effectLock) { releaseHardwareEffectsOnly() } }
        }
    }

    private fun mutateProfileAndPersist(transform: (AudioEffectsState) -> AudioEffectsState) {
        _state.update { cur ->
            val updated = transform(cur)
            if (updated.autoOutputProfilesEnabled) {
                val key = updated.activeOutputRoute.storageKey(updated.perBluetoothDeviceProfiles)
                updated.copy(outputProfiles = updated.outputProfiles + (key to updated.toOutputProfileSnapshot()))
            } else {
                updated
            }
        }
        reconfigureEffect()
        persistCurrent()
    }

    private fun persistCurrent() {
        onPersistDspState?.invoke(_state.value)
    }

    private fun applySnapshot(
        base: AudioEffectsState,
        snap: DspOutputProfileSnapshot
    ): AudioEffectsState {
        val preset = runCatching { GraphicEqPreset.valueOf(snap.presetName) }
            .getOrDefault(GraphicEqPreset.CUSTOM)
        return base.copy(
            eqEnabled = snap.eqEnabled,
            eqPreset = preset,
            activeUserPresetId = null,
            eqBandGainsDb = normalizeBands(snap.bandGainsDb),
            preampDb = snap.preampDb.coerceIn(MIN_BAND_DB, MAX_BAND_DB),
            bassBoostPercent = snap.bassBoostPercent.coerceIn(0, 100),
            trebleEnhancePercent = snap.trebleEnhancePercent.coerceIn(0, 100),
            virtualizerPercent = snap.virtualizerPercent.coerceIn(0, 100),
            roomReverbPreset = snap.roomReverbPreset,
            channelBalancePercent = snap.channelBalancePercent.coerceIn(-100f, 100f),
            monoDownmix = snap.monoDownmix
        )
    }

    private fun syncChannelProcessor(hardwareDpAttached: Boolean = dynamicsProcessing != null) {
        val cur = _state.value
        val bypassForUsbDac = cur.usbDacStatus.bitPerfectActive
        peqAndBs2bProcessor?.let { p ->
            p.bitPerfectBypass = bypassForUsbDac
            p.peqEnabled = cur.peqEnabled
            p.peqBands = cur.peqBands
            p.peqPreampDb = cur.peqPreampDb
            p.bs2bPreset = cur.bs2bPreset
            p.bs2bCustomCutoffHz = cur.bs2bCutoffHz
            p.bs2bCustomFeedDb = cur.bs2bFeedDb
        }
        val proc = channelProcessor ?: return
        if (bypassForUsbDac) {
            proc.channelBalancePercent = 0f
            proc.monoDownmix = false
            proc.softLimiterEnabled = false
            proc.linearGain = 1.0f
            return
        }
        proc.channelBalancePercent = cur.channelBalancePercent
        proc.monoDownmix = cur.monoDownmix
        proc.softLimiterEnabled = cur.softLimiterEnabled
        // When DynamicsProcessing is attached, it already applies preamp + ReplayGain + limiter.
        // When HAL declines DynamicsProcessing (or non-attached session), apply gain in software!
        val effectiveRg = if (cur.replayGainMode != ReplayGainMode.OFF) cur.activeReplayGainOffsetDb else 0f
        val effectiveDb = if (!hardwareDpAttached) {
            (if (cur.eqEnabled) cur.preampDb else 0f) + effectiveRg
        } else {
            0f
        }
        proc.linearGain = ReplayGainCalculator.dbToLinear(effectiveDb)
    }

    private fun reconfigureEffect() = synchronized(effectLock) {
        if (isReleased) return@synchronized
        val current = _state.value
        if (current.usbDacStatus.bitPerfectActive) {
            releaseHardwareEffectsOnly()
            syncChannelProcessor(hardwareDpAttached = false)
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = false,
                    attachedSessionId = currentSessionId,
                    statusText = UiText.DynamicString("Bit-Perfect USB DAC Active")
                )
            }
            return@synchronized
        }
        val needsAnyHardware = current.hasActiveHardwareEffects ||
            current.virtualizerPercent > 0 ||
            current.roomReverbPreset != RoomReverbPreset.NONE

        if (!isPlaybackActive || !needsAnyHardware) {
            releaseHardwareEffectsOnly()
            syncChannelProcessor(hardwareDpAttached = false)
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = false,
                    attachedSessionId = currentSessionId,
                    statusText = null
                )
            }
            return@synchronized
        }

        val sessionId = currentSessionId
        if (sessionId <= 0) {
            releaseHardwareEffectsOnly()
            syncChannelProcessor(hardwareDpAttached = false)
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = false,
                    attachedSessionId = sessionId,
                    statusText = UiText.StringResource(R.string.player_dsp_session_unavailable)
                )
            }
            return@synchronized
        }

        releaseHardwareEffectsOnly()

        var dpAttached = false
        if (current.hasActiveHardwareEffects) {
            var createdDp: DynamicsProcessing? = null
            dpAttached = runCatching {
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    CHANNEL_COUNT,
                    true, PRE_EQ_BANDS,
                    true, MBC_BANDS,
                    true, POST_EQ_BANDS,
                    true
                ).build()
                val dp = DynamicsProcessing(0, sessionId, config)
                createdDp = dp
                applyProfileToDynamicsProcessing(dp, current)
                dp.enabled = true
                dynamicsProcessing = dp
                true
            }.onFailure {
                createdDp?.let { leaked -> runCatching { leaked.release() } }
                dynamicsProcessing = null
            }.getOrDefault(false)
        }

        if (current.virtualizerPercent > 0) {
            runCatching {
                val virt = Virtualizer(0, sessionId)
                if (virt.strengthSupported) {
                    virt.setStrength((current.virtualizerPercent * 10).coerceIn(0, 1000).toShort())
                }
                virt.enabled = true
                virtualizer = virt
            }
        }

        if (current.roomReverbPreset != RoomReverbPreset.NONE) {
            runCatching {
                val rev = PresetReverb(0, sessionId)
                rev.preset = current.roomReverbPreset.platformPreset
                rev.enabled = true
                presetReverb = rev
            }
        }

        syncChannelProcessor(hardwareDpAttached = dpAttached)

        if (dpAttached || virtualizer != null || presetReverb != null) {
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = true,
                    attachedSessionId = sessionId,
                    statusText = buildActiveSummary(current.levelingMode, current.voiceFocusMode)
                )
            }
        } else if (current.hasActiveHardwareEffects) {
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = false,
                    attachedSessionId = sessionId,
                    statusText = UiText.StringResource(R.string.player_dsp_hal_unavailable)
                )
            }
        } else {
            _state.update {
                it.copy(
                    isAttachedToHardwareSession = false,
                    attachedSessionId = sessionId,
                    statusText = null
                )
            }
        }
    }

    private fun applyProfileToDynamicsProcessing(
        dp: DynamicsProcessing,
        state: AudioEffectsState
    ) {
        val leveling = state.levelingMode
        val voiceFocus = state.voiceFocusMode

        // 1. Pre-EQ: Voice Focus / Noise Eraser rumble & hiss shaping
        val preEq = DynamicsProcessing.Eq(true, voiceFocus != VoiceFocusMode.OFF, PRE_EQ_BANDS)
        val preCutoffs = floatArrayOf(100f, 320f, 1200f, 3400f, 8000f, 14000f)
        val preGains = when (voiceFocus) {
            VoiceFocusMode.OFF -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
            VoiceFocusMode.VOICE_FOCUS -> floatArrayOf(-8.0f, 2.5f, 4.5f, 5.0f, -2.0f, -4.0f)
            VoiceFocusMode.NOISE_ERASER -> floatArrayOf(-12.0f, -1.5f, 4.5f, 5.5f, -6.5f, -9.0f)
        }
        for (i in 0 until PRE_EQ_BANDS) {
            preEq.setBand(i, DynamicsProcessing.EqBand(true, preCutoffs[i], preGains[i]))
        }
        dp.setPreEqAllChannelsTo(preEq)

        // 2. 4-Band Multiband Compressor (MBC): Movie / Night Leveling + Noise Gate
        val mbcEnabled = leveling != AudioLevelingMode.OFF || voiceFocus == VoiceFocusMode.NOISE_ERASER
        val mbc = DynamicsProcessing.Mbc(true, mbcEnabled, MBC_BANDS)
        val mbcCutoffs = floatArrayOf(220f, 1000f, 4000f, 16000f)
        for (i in 0 until MBC_BANDS) {
            val isSpeechBand = (i == 1 || i == 2)
            val noiseGateDb = when {
                voiceFocus == VoiceFocusMode.NOISE_ERASER -> -46f
                leveling == AudioLevelingMode.NIGHT_MODE -> -58f
                else -> -72f
            }
            val expanderRatio = if (voiceFocus == VoiceFocusMode.NOISE_ERASER) 2.6f else 1.15f
            val p = when (leveling) {
                AudioLevelingMode.OFF -> MbcBandParams(15f, 180f, 1.0f, -6f, 6f, 0f, 0f)
                AudioLevelingMode.GENTLE -> MbcBandParams(
                    12f, 160f,
                    if (isSpeechBand) 2.6f else 3.4f,
                    if (isSpeechBand) -20f else -17f,
                    8f,
                    if (isSpeechBand) 3.5f else 2.0f,
                    if (isSpeechBand) 2.5f else 1.0f
                )
                AudioLevelingMode.NIGHT_MODE -> MbcBandParams(
                    6f, 120f,
                    if (isSpeechBand) 5.5f else 7.5f,
                    if (isSpeechBand) -28f else -24f,
                    10f,
                    if (isSpeechBand) 7.5f else 4.0f,
                    if (isSpeechBand) 5.0f else 1.5f
                )
            }
            mbc.setBand(
                i,
                DynamicsProcessing.MbcBand(
                    true, mbcCutoffs[i], p.attackMs, p.releaseMs,
                    p.ratio, p.thresholdDb, p.kneeDb, noiseGateDb,
                    expanderRatio, p.preGainDb, p.postGainDb
                )
            )
        }
        dp.setMbcAllChannelsTo(mbc)

        // 3. Post-EQ: 10-band Graphic Equalizer + Bass Boost shelf + Treble Enhancer shelf + polish
        val effectiveRg = if (state.replayGainMode != ReplayGainMode.OFF) state.activeReplayGainOffsetDb else 0f
        val inputGain = (if (state.eqEnabled) state.preampDb else 0f) + effectiveRg
        dp.setInputGainAllChannelsTo(inputGain.coerceIn(-24f, 24f))

        val bassShelf = (state.bassBoostPercent / 100f) * 7.5f
        val trebleShelf = (state.trebleEnhancePercent / 100f) * 7.5f
        val postEqEnabled = state.eqEnabled ||
            state.bassBoostPercent > 0 ||
            state.trebleEnhancePercent > 0 ||
            leveling == AudioLevelingMode.NIGHT_MODE ||
            voiceFocus != VoiceFocusMode.OFF
        val postEq = DynamicsProcessing.Eq(true, postEqEnabled, POST_EQ_BANDS)
        val polishGains = when {
            voiceFocus == VoiceFocusMode.NOISE_ERASER -> floatArrayOf(-2.5f, -2.0f, -1.0f, 0f, 1.0f, 2.0f, 2.5f, 1.5f, -2.0f, -3.5f)
            voiceFocus == VoiceFocusMode.VOICE_FOCUS -> floatArrayOf(-2.0f, -1.5f, 0f, 0.5f, 1.5f, 2.0f, 1.5f, 1.0f, -0.5f, -1.0f)
            leveling == AudioLevelingMode.NIGHT_MODE -> floatArrayOf(-2.5f, -2.0f, -1.0f, 0f, 1.0f, 2.0f, 1.5f, 1.0f, -1.0f, -1.5f)
            else -> FloatArray(POST_EQ_BANDS)
        }
        for (i in 0 until POST_EQ_BANDS) {
            val eqBandGain = if (state.eqEnabled) state.eqBandGainsDb.getOrElse(i) { 0f } else 0f
            val bassBonus = when (i) {
                0 -> bassShelf
                1 -> bassShelf * 0.85f
                2 -> bassShelf * 0.45f
                else -> 0f
            }
            val trebleBonus = when (i) {
                7 -> trebleShelf * 0.45f
                8 -> trebleShelf * 0.80f
                9 -> trebleShelf
                else -> 0f
            }
            val combinedGain = (eqBandGain + bassBonus + trebleBonus + polishGains[i])
                .coerceIn(MIN_BAND_DB, MAX_BAND_DB)
            postEq.setBand(i, DynamicsProcessing.EqBand(true, EQ_CENTER_HZ[i], combinedGain))
        }
        dp.setPostEqAllChannelsTo(postEq)

        // 4. Master Soft-Knee Limiter
        val limiterEnabled = state.softLimiterEnabled && state.hasActiveHardwareEffects
        val limiter = when (leveling) {
            AudioLevelingMode.NIGHT_MODE -> DynamicsProcessing.Limiter(
                true, limiterEnabled, 0, 2.0f, 80.0f, 10.0f, -1.5f, 1.5f
            )
            AudioLevelingMode.GENTLE -> DynamicsProcessing.Limiter(
                true, limiterEnabled, 0, 3.0f, 100.0f, 6.0f, -2.0f, 0.5f
            )
            AudioLevelingMode.OFF -> DynamicsProcessing.Limiter(
                true, limiterEnabled, 0, 2.5f, 90.0f, 5.0f, -1.0f, 0.0f
            )
        }
        dp.setLimiterAllChannelsTo(limiter)
    }

    private fun releaseHardwareEffectsOnly() {
        dynamicsProcessing?.let { dp ->
            runCatching { dp.enabled = false }
            runCatching { dp.release() }
        }
        dynamicsProcessing = null

        virtualizer?.let { v ->
            runCatching { v.enabled = false }
            runCatching { v.release() }
        }
        virtualizer = null

        presetReverb?.let { r ->
            runCatching { r.enabled = false }
            runCatching { r.release() }
        }
        presetReverb = null
    }

    private fun normalizeBands(input: List<Float>): List<Float> =
        List(GRAPHIC_EQ_BAND_COUNT) { i ->
            input.getOrElse(i) { 0f }.coerceIn(MIN_BAND_DB, MAX_BAND_DB)
        }

    private fun buildActiveSummary(leveling: AudioLevelingMode, voiceFocus: VoiceFocusMode): UiText {
        val parts = buildList {
            if (leveling != AudioLevelingMode.OFF) {
                add(
                    UiText.StringResource(
                        R.string.player_dsp_leveling_prefix,
                        UiText.StringResource(leveling.labelRes)
                    )
                )
            }
            if (voiceFocus != VoiceFocusMode.OFF) {
                add(UiText.StringResource(voiceFocus.labelRes))
            }
        }
        return when (parts.size) {
            0 -> UiText.StringResource(R.string.player_dsp_original_audio)
            1 -> UiText.StringResource(R.string.player_dsp_active_summary, parts[0])
            else -> UiText.StringResource(
                R.string.player_dsp_active_summary,
                UiText.StringResource(R.string.player_dsp_two_effects, parts[0], parts[1])
            )
        }
    }

    private data class MbcBandParams(
        val attackMs: Float,
        val releaseMs: Float,
        val ratio: Float,
        val thresholdDb: Float,
        val kneeDb: Float,
        val preGainDb: Float,
        val postGainDb: Float
    )

    companion object {
        const val GRAPHIC_EQ_BAND_COUNT = 10
        const val MIN_BAND_DB = -15f
        const val MAX_BAND_DB = 15f
        const val MAX_CROSSFADE_SECONDS = 12
        val EQ_CENTER_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        val EQ_BAND_LABELS = listOf("31 Hz", "62 Hz", "125 Hz", "250 Hz", "500 Hz", "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz")
        private const val CHANNEL_COUNT = 2
        private const val PRE_EQ_BANDS = 6
        private const val MBC_BANDS = 4
        private const val POST_EQ_BANDS = GRAPHIC_EQ_BAND_COUNT
    }
}
