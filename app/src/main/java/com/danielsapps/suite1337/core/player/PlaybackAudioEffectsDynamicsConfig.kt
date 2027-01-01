package com.danielsapps.suite1337.core.player

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.LiveAudioLevelerProfiles
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.dsp.ReplayGainCalculator
import com.danielsapps.suite1337.core.media.dsp.RoomReverbPreset
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.update

internal data class MbcBandParams(
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDb: Float,
    val kneeDb: Float,
    val preGainDb: Float,
    val postGainDb: Float
)

internal fun applyProfileToDynamicsProcessing(
    dp: DynamicsProcessing,
    state: AudioEffectsState
) {
    val leveling = state.levelingMode
    val liveMode = state.liveLevelerMode
    val voiceFocus = state.voiceFocusMode
    val liveSpec = LiveAudioLevelerProfiles.buildGraphSpec(
        mode = liveMode,
        strengthPercent = state.liveLevelerStrengthPercent,
        voiceClarityLift = state.liveVoiceClarityLift,
        boostGainMb = state.liveBoostGainMb,
        antiClipLimiterEnabled = state.liveAntiClipLimiterEnabled
    )

    // 1. Pre-EQ: Voice Focus / Noise Eraser rumble & hiss shaping merged with Live Leveler speech lift
    val preEqActive = voiceFocus != VoiceFocusMode.OFF || liveSpec.preEqEnabled
    val preEq = DynamicsProcessing.Eq(true, preEqActive, PlaybackAudioEffectsController.PRE_EQ_BANDS)
    val preCutoffs = floatArrayOf(100f, 320f, 1200f, 3400f, 8000f, 14000f)
    val preGains = when (voiceFocus) {
        VoiceFocusMode.OFF -> floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
        VoiceFocusMode.VOICE_FOCUS -> floatArrayOf(-8.0f, 2.5f, 4.5f, 5.0f, -2.0f, -4.0f)
        VoiceFocusMode.NOISE_ERASER -> floatArrayOf(-12.0f, -1.5f, 4.5f, 5.5f, -6.5f, -9.0f)
    }
    for (i in 0 until PlaybackAudioEffectsController.PRE_EQ_BANDS) {
        val levelerPre = if (liveSpec.preEqEnabled) liveSpec.preEqBands.getOrNull(i)?.gainDb ?: 0f else 0f
        val combinedPre = (preGains[i] + levelerPre).coerceIn(-15f, 15f)
        preEq.setBand(i, DynamicsProcessing.EqBand(true, preCutoffs[i], combinedPre))
    }
    dp.setPreEqAllChannelsTo(preEq)

    // 2. 4-Band Multiband Compressor (MBC): Unified Live Leveler takes priority when active
    if (liveMode != LiveLevelerMode.OFF) {
        val mbc = DynamicsProcessing.Mbc(true, true, liveSpec.mbcBands.size)
        liveSpec.mbcBands.forEachIndexed { idx, b ->
            mbc.setBand(
                idx,
                DynamicsProcessing.MbcBand(
                    true, b.cutoffHz, b.attackMs, b.releaseMs,
                    b.ratio, b.thresholdDb, b.kneeDb, b.noiseGateThresholdDb,
                    b.expanderRatio, b.preGainDb, b.postGainDb
                )
            )
        }
        dp.setMbcAllChannelsTo(mbc)
    } else {
        val mbcEnabled = leveling != AudioLevelingMode.OFF || voiceFocus == VoiceFocusMode.NOISE_ERASER
        val mbc = DynamicsProcessing.Mbc(true, mbcEnabled, PlaybackAudioEffectsController.MBC_BANDS)
        val mbcCutoffs = floatArrayOf(220f, 1000f, 4000f, 16000f)
        for (i in 0 until PlaybackAudioEffectsController.MBC_BANDS) {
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
    }

    // 3. Post-EQ: 10-band Graphic Equalizer + Bass Boost shelf + Treble Enhancer shelf + polish
    val effectiveRg = if (state.replayGainMode != ReplayGainMode.OFF) state.activeReplayGainOffsetDb else 0f
    val boostDb = (state.liveBoostGainMb.coerceAtLeast(0)) / 100f
    val inputGain = (if (state.eqEnabled) state.preampDb else 0f) + effectiveRg + boostDb
    dp.setInputGainAllChannelsTo(inputGain.coerceIn(-24f, 24f))

    val bassShelf = (state.bassBoostPercent / 100f) * 7.5f
    val trebleShelf = (state.trebleEnhancePercent / 100f) * 7.5f
    val postEqEnabled = state.eqEnabled ||
        state.bassBoostPercent > 0 ||
        state.trebleEnhancePercent > 0 ||
        leveling == AudioLevelingMode.NIGHT_MODE ||
        voiceFocus != VoiceFocusMode.OFF
    val postEq = DynamicsProcessing.Eq(true, postEqEnabled, PlaybackAudioEffectsController.POST_EQ_BANDS)
    val polishGains = when {
        voiceFocus == VoiceFocusMode.NOISE_ERASER -> floatArrayOf(-2.5f, -2.0f, -1.0f, 0f, 1.0f, 2.0f, 2.5f, 1.5f, -2.0f, -3.5f)
        voiceFocus == VoiceFocusMode.VOICE_FOCUS -> floatArrayOf(-2.0f, -1.5f, 0f, 0.5f, 1.5f, 2.0f, 1.5f, 1.0f, -0.5f, -1.0f)
        leveling == AudioLevelingMode.NIGHT_MODE -> floatArrayOf(-2.5f, -2.0f, -1.0f, 0f, 1.0f, 2.0f, 1.5f, 1.0f, -1.0f, -1.5f)
        else -> FloatArray(PlaybackAudioEffectsController.POST_EQ_BANDS)
    }
    for (i in 0 until PlaybackAudioEffectsController.POST_EQ_BANDS) {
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
            .coerceIn(PlaybackAudioEffectsController.MIN_BAND_DB, PlaybackAudioEffectsController.MAX_BAND_DB)
        postEq.setBand(i, DynamicsProcessing.EqBand(true, PlaybackAudioEffectsController.EQ_CENTER_HZ[i], combinedGain))
    }
    dp.setPostEqAllChannelsTo(postEq)

    // 4. Master Soft-Knee / Brickwall -0.8 dBFS Limiter
    val useUnifiedBrickwall = liveMode != LiveLevelerMode.OFF ||
        (state.liveBoostGainMb > 0 && state.liveAntiClipLimiterEnabled)
    val limiterEnabled = useUnifiedBrickwall || (state.softLimiterEnabled && state.hasActiveHardwareEffects)
    val limiter = when {
        useUnifiedBrickwall -> DynamicsProcessing.Limiter(
            true,
            true,
            0,
            LiveAudioLevelerProfiles.LIMITER_ATTACK_MS,
            LiveAudioLevelerProfiles.LIMITER_RELEASE_MS,
            LiveAudioLevelerProfiles.LIMITER_RATIO,
            LiveAudioLevelerProfiles.LIMITER_THRESHOLD_DB,
            LiveAudioLevelerProfiles.LIMITER_POST_GAIN_DB
        )
        leveling == AudioLevelingMode.NIGHT_MODE -> DynamicsProcessing.Limiter(
            true, limiterEnabled, 0, 2.0f, 80.0f, 10.0f, -1.5f, 1.5f
        )
        leveling == AudioLevelingMode.GENTLE -> DynamicsProcessing.Limiter(
            true, limiterEnabled, 0, 3.0f, 100.0f, 6.0f, -2.0f, 0.5f
        )
        else -> DynamicsProcessing.Limiter(
            true, limiterEnabled, 0, 2.5f, 90.0f, 5.0f, -1.0f, 0.0f
        )
    }
    dp.setLimiterAllChannelsTo(limiter)
}

internal fun PlaybackAudioEffectsController.syncChannelProcessorExt(
    hardwareDpAttached: Boolean = dynamicsProcessing != null
) {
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
    proc.softLimiterEnabled = cur.softLimiterEnabled || cur.liveBoostGainMb > 0 || cur.liveLevelerMode != LiveLevelerMode.OFF
    proc.softAgcEnabled = !hardwareDpAttached && !bypassForUsbDac && cur.liveLevelerMode != LiveLevelerMode.OFF
    proc.softAgcStrength = ((cur.liveLevelerStrengthPercent - LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT).toFloat() /
        (LiveAudioLevelerProfiles.MAX_STRENGTH_PERCENT - LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT).toFloat()).coerceIn(0f, 1f)
    proc.softAgcVoiceLift = cur.liveVoiceClarityLift
    val effectiveRg = if (cur.replayGainMode != ReplayGainMode.OFF) cur.activeReplayGainOffsetDb else 0f
    val boostDb = if (!hardwareDpAttached) cur.liveBoostGainMb.coerceAtLeast(0) / 100f else 0f
    val effectiveDb = if (!hardwareDpAttached) {
        (if (cur.eqEnabled) cur.preampDb else 0f) + effectiveRg + boostDb
    } else {
        0f
    }
    proc.linearGain = ReplayGainCalculator.dbToLinear(effectiveDb)
}

internal fun PlaybackAudioEffectsController.reconfigureEffectExt() = synchronized(effectLock) {
    if (isReleased) return@synchronized
    val current = _state.value
    if (current.usbDacStatus.bitPerfectActive) {
        releaseHardwareEffectsOnly()
        syncChannelProcessorExt(hardwareDpAttached = false)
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
        syncChannelProcessorExt(hardwareDpAttached = false)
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
        syncChannelProcessorExt(hardwareDpAttached = false)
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
                2,
                true, PlaybackAudioEffectsController.PRE_EQ_BANDS,
                true, PlaybackAudioEffectsController.MBC_BANDS,
                true, PlaybackAudioEffectsController.POST_EQ_BANDS,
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

    syncChannelProcessorExt(hardwareDpAttached = dpAttached)

    if (dpAttached || virtualizer != null || presetReverb != null) {
        _state.update {
            it.copy(
                isAttachedToHardwareSession = true,
                attachedSessionId = sessionId,
                statusText = buildActiveDspSummary(current.levelingMode, current.voiceFocusMode)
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

internal fun buildActiveDspSummary(leveling: AudioLevelingMode, voiceFocus: VoiceFocusMode): UiText {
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
