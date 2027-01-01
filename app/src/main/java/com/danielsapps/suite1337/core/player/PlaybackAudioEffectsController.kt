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
    private val onPersistDspState: ((AudioEffectsState) -> Unit)? = null,
    private val onSessionPlaybackChanged: ((sessionId: Int, isPlaying: Boolean) -> Unit)? = null
) {
    fun currentSessionSnapshot(): Pair<Int, Boolean> = currentSessionId to isPlaybackActive

    internal val _state = MutableStateFlow(AudioEffectsState())
    val state: StateFlow<AudioEffectsState> = _state.asStateFlow()

    internal val effectLock = Any()
    private val mainHandler = android.os.Looper.getMainLooper()?.let { android.os.Handler(it) }
    internal var dynamicsProcessing: DynamicsProcessing? = null
    internal var virtualizer: Virtualizer? = null
    internal var presetReverb: PresetReverb? = null
    internal var currentSessionId: Int = 0
    internal var isPlaybackActive: Boolean = false
    @Volatile
    internal var isReleased: Boolean = false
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
        onSessionPlaybackChanged?.invoke(currentSessionId, isPlaybackActive)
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
        onSessionPlaybackChanged?.invoke(currentSessionId, isPlaybackActive)
        reconfigureEffect()
    }

    fun setLevelingMode(mode: AudioLevelingMode) {
        if (isReleased) return
        _state.update { it.copy(levelingMode = mode) }
        reconfigureEffect()
    }

    /**
     * Merges live multi-band media leveler & volume boost into this controller's **single**
     * `DynamicsProcessing` instance per session (no competing duplicate effect graphs).
     */
    fun syncExternalLevelerAndBoost(
        mode: com.danielsapps.suite1337.core.media.booster.LiveLevelerMode,
        strengthPercent: Int,
        voiceClarityLift: Boolean,
        boostGainMb: Int,
        antiClipEnabled: Boolean
    ) {
        if (isReleased) return
        val clampedStrength = com.danielsapps.suite1337.core.media.booster.LiveAudioLevelerProfiles
            .clampStrengthPercent(strengthPercent)
        val clampedGain = boostGainMb.coerceIn(0, com.danielsapps.suite1337.core.media.booster.VolumeBoosterMath.MAX_GAIN_MILLIBELS)
        val cur = _state.value
        if (cur.liveLevelerMode == mode &&
            cur.liveLevelerStrengthPercent == clampedStrength &&
            cur.liveVoiceClarityLift == voiceClarityLift &&
            cur.liveBoostGainMb == clampedGain &&
            cur.liveAntiClipLimiterEnabled == antiClipEnabled
        ) return
        _state.update {
            it.copy(
                liveLevelerMode = mode,
                liveLevelerStrengthPercent = clampedStrength,
                liveVoiceClarityLift = voiceClarityLift,
                liveBoostGainMb = clampedGain,
                liveAntiClipLimiterEnabled = antiClipEnabled
            )
        }
        scheduleReconfigureOnMain()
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
        onSessionPlaybackChanged?.invoke(0, false)
        channelProcessor?.fadeMultiplier = 1.0f
        scheduleReleaseHardwareEffectsOnly()
        syncChannelProcessor(hardwareDpAttached = false)
        _state.update { it.copy(isAttachedToHardwareSession = false, attachedSessionId = 0) }
    }

    fun release() {
        isReleased = true
        isPlaybackActive = false
        onSessionPlaybackChanged?.invoke(0, false)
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

    private fun syncChannelProcessor(hardwareDpAttached: Boolean = dynamicsProcessing != null) =
        syncChannelProcessorExt(hardwareDpAttached)

    private fun reconfigureEffect() = reconfigureEffectExt()

    internal fun releaseHardwareEffectsOnly() {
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

    companion object {
        const val GRAPHIC_EQ_BAND_COUNT = 10
        const val MIN_BAND_DB = -15f
        const val MAX_BAND_DB = 15f
        const val MAX_CROSSFADE_SECONDS = 12
        val EQ_CENTER_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        val EQ_BAND_LABELS = listOf("31 Hz", "62 Hz", "125 Hz", "250 Hz", "500 Hz", "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz")
        internal const val PRE_EQ_BANDS = 6
        internal const val MBC_BANDS = 4
        internal const val POST_EQ_BANDS = GRAPHIC_EQ_BAND_COUNT
    }
}
