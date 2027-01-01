package com.danielsapps.suite1337.core.media.booster

import android.media.audiofx.DynamicsProcessing
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.util.Locale

enum class LiveLevelerMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val shortLabelRes: Int,
    @param:StringRes @get:StringRes val descRes: Int
) {
    OFF(
        labelRes = R.string.leveler_mode_off_label,
        shortLabelRes = R.string.leveler_mode_off_short,
        descRes = R.string.leveler_mode_off_desc
    ),
    GENTLE_BALANCE(
        labelRes = R.string.leveler_mode_gentle_label,
        shortLabelRes = R.string.leveler_mode_gentle_short,
        descRes = R.string.leveler_mode_gentle_desc
    ),
    MOVIE_NIGHT(
        labelRes = R.string.leveler_mode_night_label,
        shortLabelRes = R.string.leveler_mode_night_short,
        descRes = R.string.leveler_mode_night_desc
    ),
    DIALOGUE_WHISPER_LIFT(
        labelRes = R.string.leveler_mode_dialogue_label,
        shortLabelRes = R.string.leveler_mode_dialogue_short,
        descRes = R.string.leveler_mode_dialogue_desc
    ),
    ADS_AND_EXPLOSION_TAMER(
        labelRes = R.string.leveler_mode_ads_label,
        shortLabelRes = R.string.leveler_mode_ads_short,
        descRes = R.string.leveler_mode_ads_desc
    );

    fun nextCycle(): LiveLevelerMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromStored(raw: String?): LiveLevelerMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

data class LiveLevelerConfig(
    val mode: LiveLevelerMode = LiveLevelerMode.OFF,
    val strengthPercent: Int = LiveAudioLevelerProfiles.DEFAULT_STRENGTH_PERCENT,
    val voiceClarityLift: Boolean = true
)

data class LiveLevelerPreEqBandSpec(
    val cutoffHz: Float,
    val gainDb: Float
)

data class LiveLevelerMbcBandSpec(
    val cutoffHz: Float,
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDb: Float,
    val kneeDb: Float,
    val noiseGateThresholdDb: Float,
    val expanderRatio: Float,
    val preGainDb: Float,
    val postGainDb: Float
)

data class LiveLevelerLimiterSpec(
    val enabled: Boolean,
    val attackMs: Float,
    val releaseMs: Float,
    val ratio: Float,
    val thresholdDb: Float,
    val postGainDb: Float
)

data class LiveLevelerGraphSpec(
    val mode: LiveLevelerMode,
    val strengthPercent: Int,
    val voiceClarityLift: Boolean,
    val inputGainDb: Float,
    val preEqEnabled: Boolean,
    val preEqBands: List<LiveLevelerPreEqBandSpec>,
    val mbcEnabled: Boolean,
    val mbcBands: List<LiveLevelerMbcBandSpec>,
    val limiter: LiveLevelerLimiterSpec
)

data class VlcCompressorParams(
    val enabled: Boolean,
    val rmsPeak: Float = 0.2f,
    val attackMs: Float = 25.0f,
    val releaseMs: Float = 180.0f,
    val thresholdDb: Float = -12.0f,
    val ratio: Float = 1.0f,
    val kneeDb: Float = 2.5f,
    val makeupGainDb: Float = 0.0f
) {
    fun toLibVlcArgs(): List<String> {
        if (!enabled) return emptyList()
        return listOf(
            "--audio-filter=compressor",
            "--compressor-rms-peak=${fmt(rmsPeak)}",
            "--compressor-attack=${fmt(attackMs)}",
            "--compressor-release=${fmt(releaseMs)}",
            "--compressor-threshold=${fmt(thresholdDb)}",
            "--compressor-ratio=${fmt(ratio)}",
            "--compressor-knee=${fmt(kneeDb)}",
            "--compressor-makeup-gain=${fmt(makeupGainDb)}"
        )
    }

    fun toMediaOptions(): List<String> {
        if (!enabled) return emptyList()
        return listOf(
            ":audio-filter=compressor",
            ":compressor-rms-peak=${fmt(rmsPeak)}",
            ":compressor-attack=${fmt(attackMs)}",
            ":compressor-release=${fmt(releaseMs)}",
            ":compressor-threshold=${fmt(thresholdDb)}",
            ":compressor-ratio=${fmt(ratio)}",
            ":compressor-knee=${fmt(kneeDb)}",
            ":compressor-makeup-gain=${fmt(makeupGainDb)}"
        )
    }

    private fun fmt(value: Float): String = String.format(Locale.US, "%.2f", value)
}

/**
 * Pure-JVM tuning math for the unified noise-gated 4-band `DynamicsProcessing` leveler +
 * anti-clip `-0.8 dBFS` brickwall limiter and matching real-time `LibVLC` compressor parameters.
 *
 * Band layout:
 * - Band 0 (`< 150 Hz`): sub-bass rumble / explosion clamp (`4:1–6:1`, `5 ms` attack, downward).
 * - Band 1 (`150–300 Hz`): low-mid boom control (`2.4:1–3.8:1`, `6 ms` attack, downward).
 * - Band 2 (`300 Hz–3.5 kHz`): speech formants (`2.2:1` ratio + positive makeup `postGain`).
 * - Band 3 (`> 3.5 kHz` / `> 4 kHz`): harsh transients & sibilance (`3.5:1`, `2 ms` attack).
 *
 * Every band shares the `-58 dBFS` noise gate (`expanderRatio = 1.5f`) so silent gaps never pump hiss.
 */
object LiveAudioLevelerProfiles {
    const val MIN_STRENGTH_PERCENT = 25
    const val MAX_STRENGTH_PERCENT = 100
    const val DEFAULT_STRENGTH_PERCENT = 70

    const val NOISE_GATE_THRESHOLD_DB = -58.0f
    const val NOISE_GATE_EXPANDER_RATIO = 1.5f

    const val LIMITER_ATTACK_MS = 1.0f
    const val LIMITER_RELEASE_MS = 40.0f
    const val LIMITER_RATIO = 10.0f
    const val LIMITER_THRESHOLD_DB = -0.8f
    const val LIMITER_POST_GAIN_DB = 0.0f

    const val PRE_EQ_BAND_COUNT = 6
    const val MBC_BAND_COUNT = 4

    val PRE_EQ_CUTOFFS_HZ = floatArrayOf(80f, 150f, 300f, 1200f, 3500f, 8000f)
    val MBC_CUTOFFS_HZ = floatArrayOf(150f, 300f, 3500f, 20000f)

    fun clampStrengthPercent(raw: Int): Int =
        raw.coerceIn(MIN_STRENGTH_PERCENT, MAX_STRENGTH_PERCENT)

    fun buildGraphSpec(
        mode: LiveLevelerMode,
        strengthPercent: Int = DEFAULT_STRENGTH_PERCENT,
        voiceClarityLift: Boolean = true,
        boostGainMb: Int = 0,
        antiClipLimiterEnabled: Boolean = true
    ): LiveLevelerGraphSpec {
        val clampedStrength = clampStrengthPercent(strengthPercent)
        val norm = (clampedStrength - MIN_STRENGTH_PERCENT).toFloat() /
            (MAX_STRENGTH_PERCENT - MIN_STRENGTH_PERCENT).toFloat()
        val safeGainDb = (boostGainMb.coerceIn(0, VolumeBoosterMath.MAX_GAIN_MILLIBELS) / 100f)

        if (mode == LiveLevelerMode.OFF) {
            val unityMbc = MBC_CUTOFFS_HZ.map { cutoff ->
                LiveLevelerMbcBandSpec(
                    cutoffHz = cutoff,
                    attackMs = 10f,
                    releaseMs = 140f,
                    ratio = 1.0f,
                    thresholdDb = 0f,
                    kneeDb = 6f,
                    noiseGateThresholdDb = NOISE_GATE_THRESHOLD_DB,
                    expanderRatio = NOISE_GATE_EXPANDER_RATIO,
                    preGainDb = 0f,
                    postGainDb = 0f
                )
            }
            val flatPreEq = PRE_EQ_CUTOFFS_HZ.map { LiveLevelerPreEqBandSpec(it, 0f) }
            return LiveLevelerGraphSpec(
                mode = mode,
                strengthPercent = clampedStrength,
                voiceClarityLift = voiceClarityLift,
                inputGainDb = safeGainDb,
                preEqEnabled = false,
                preEqBands = flatPreEq,
                mbcEnabled = false,
                mbcBands = unityMbc,
                limiter = LiveLevelerLimiterSpec(
                    enabled = antiClipLimiterEnabled && safeGainDb > 0f,
                    attackMs = LIMITER_ATTACK_MS,
                    releaseMs = LIMITER_RELEASE_MS,
                    ratio = LIMITER_RATIO,
                    thresholdDb = LIMITER_THRESHOLD_DB,
                    postGainDb = LIMITER_POST_GAIN_DB
                )
            )
        }

        val voiceBonus = if (voiceClarityLift) 1.5f else 0.0f
        val (subRatio, subThresh, subPost, subRelease) = when (mode) {
            LiveLevelerMode.GENTLE_BALANCE -> Quad(lerp(4.0f, 4.6f, norm), lerp(-22f, -26f, norm), lerp(-0.5f, -1.2f, norm), 130f)
            LiveLevelerMode.MOVIE_NIGHT -> Quad(lerp(4.8f, 5.6f, norm), lerp(-26f, -31f, norm), lerp(-1.2f, -2.5f, norm), 110f)
            LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> Quad(lerp(4.5f, 5.4f, norm), lerp(-25f, -30f, norm), lerp(-1.5f, -2.8f, norm), 115f)
            LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> Quad(lerp(5.2f, 6.0f, norm), lerp(-29f, -34f, norm), lerp(-1.8f, -3.0f, norm), 90f)
            LiveLevelerMode.OFF -> Quad(1f, 0f, 0f, 120f)
        }
        val (lowMidRatio, lowMidThresh, lowMidPost) = when (mode) {
            LiveLevelerMode.GENTLE_BALANCE -> Triple(lerp(2.4f, 2.8f, norm), lerp(-20f, -23f, norm), -0.2f)
            LiveLevelerMode.MOVIE_NIGHT -> Triple(lerp(2.8f, 3.4f, norm), lerp(-23f, -27f, norm), -0.5f)
            LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> Triple(lerp(2.6f, 3.2f, norm), lerp(-22f, -26f, norm), -0.4f)
            LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> Triple(lerp(3.2f, 3.8f, norm), lerp(-25f, -30f, norm), -0.6f)
            LiveLevelerMode.OFF -> Triple(1f, 0f, 0f)
        }
        val (speechThresh, speechPre, speechBasePost, speechRelease) = when (mode) {
            LiveLevelerMode.GENTLE_BALANCE -> Quad(lerp(-22f, -25f, norm), lerp(1.0f, 2.0f, norm), lerp(1.5f, 2.8f, norm), 150f)
            LiveLevelerMode.MOVIE_NIGHT -> Quad(lerp(-26f, -30f, norm), lerp(2.0f, 3.5f, norm), lerp(3.0f, 5.0f, norm), 120f)
            LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> Quad(lerp(-28f, -33f, norm), lerp(2.5f, 4.5f, norm), lerp(4.0f, 6.5f, norm), 110f)
            LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> Quad(lerp(-25f, -29f, norm), lerp(1.5f, 2.5f, norm), lerp(2.5f, 4.2f, norm), 100f)
            LiveLevelerMode.OFF -> Quad(0f, 0f, 0f, 120f)
        }
        val (highThresh, highPost, highRelease) = when (mode) {
            LiveLevelerMode.GENTLE_BALANCE -> Triple(lerp(-18f, -21f, norm), lerp(-0.5f, -0.9f, norm), 80f)
            LiveLevelerMode.MOVIE_NIGHT -> Triple(lerp(-21f, -25f, norm), lerp(-0.8f, -1.6f, norm), 70f)
            LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> Triple(lerp(-20f, -24f, norm), lerp(-0.8f, -1.5f, norm), 75f)
            LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> Triple(lerp(-24f, -28f, norm), lerp(-1.2f, -2.5f, norm), 60f)
            LiveLevelerMode.OFF -> Triple(0f, 0f, 80f)
        }

        val mbcBands = listOf(
            // Band 0: < 150 Hz rumble & explosion tamer
            LiveLevelerMbcBandSpec(
                cutoffHz = MBC_CUTOFFS_HZ[0],
                attackMs = 5.0f,
                releaseMs = subRelease,
                ratio = subRatio.coerceIn(4.0f, 6.0f),
                thresholdDb = subThresh,
                kneeDb = 6.0f,
                noiseGateThresholdDb = NOISE_GATE_THRESHOLD_DB,
                expanderRatio = NOISE_GATE_EXPANDER_RATIO,
                preGainDb = 0.0f,
                postGainDb = subPost
            ),
            // Band 1: 150-300 Hz low-mid mud control
            LiveLevelerMbcBandSpec(
                cutoffHz = MBC_CUTOFFS_HZ[1],
                attackMs = 6.0f,
                releaseMs = 130.0f,
                ratio = lowMidRatio,
                thresholdDb = lowMidThresh,
                kneeDb = 6.0f,
                noiseGateThresholdDb = NOISE_GATE_THRESHOLD_DB,
                expanderRatio = NOISE_GATE_EXPANDER_RATIO,
                preGainDb = 0.0f,
                postGainDb = lowMidPost
            ),
            // Band 2: 300 Hz-3.5 kHz speech formants lift
            LiveLevelerMbcBandSpec(
                cutoffHz = MBC_CUTOFFS_HZ[2],
                attackMs = 8.0f,
                releaseMs = speechRelease,
                ratio = 2.2f,
                thresholdDb = speechThresh,
                kneeDb = 8.0f,
                noiseGateThresholdDb = NOISE_GATE_THRESHOLD_DB,
                expanderRatio = NOISE_GATE_EXPANDER_RATIO,
                preGainDb = speechPre,
                postGainDb = speechBasePost + voiceBonus
            ),
            // Band 3: > 3.5 kHz / > 4 kHz harsh transient clamp
            LiveLevelerMbcBandSpec(
                cutoffHz = MBC_CUTOFFS_HZ[3],
                attackMs = 2.0f,
                releaseMs = highRelease,
                ratio = 3.5f,
                thresholdDb = highThresh,
                kneeDb = 5.0f,
                noiseGateThresholdDb = NOISE_GATE_THRESHOLD_DB,
                expanderRatio = NOISE_GATE_EXPANDER_RATIO,
                preGainDb = 0.0f,
                postGainDb = highPost
            )
        )

        val preEqGains = if (voiceClarityLift) {
            val liftScale = when (mode) {
                LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> lerp(0.9f, 1.35f, norm)
                LiveLevelerMode.MOVIE_NIGHT -> lerp(0.75f, 1.15f, norm)
                LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> lerp(0.7f, 1.0f, norm)
                LiveLevelerMode.GENTLE_BALANCE -> lerp(0.55f, 0.9f, norm)
                LiveLevelerMode.OFF -> 0f
            }
            floatArrayOf(-2.0f * liftScale, -1.0f * liftScale, 0.5f * liftScale, 2.2f * liftScale, 2.6f * liftScale, -1.0f * liftScale)
        } else {
            FloatArray(PRE_EQ_BAND_COUNT)
        }
        val preEqBands = PRE_EQ_CUTOFFS_HZ.mapIndexed { idx, cutoff ->
            LiveLevelerPreEqBandSpec(cutoff, preEqGains[idx].coerceIn(-12f, 12f))
        }

        return LiveLevelerGraphSpec(
            mode = mode,
            strengthPercent = clampedStrength,
            voiceClarityLift = voiceClarityLift,
            inputGainDb = safeGainDb,
            preEqEnabled = voiceClarityLift,
            preEqBands = preEqBands,
            mbcEnabled = true,
            mbcBands = mbcBands,
            limiter = LiveLevelerLimiterSpec(
                enabled = true,
                attackMs = LIMITER_ATTACK_MS,
                releaseMs = LIMITER_RELEASE_MS,
                ratio = LIMITER_RATIO,
                thresholdDb = LIMITER_THRESHOLD_DB,
                postGainDb = LIMITER_POST_GAIN_DB
            )
        )
    }

    fun computeVlcCompressorParams(
        mode: LiveLevelerMode,
        strengthPercent: Int = DEFAULT_STRENGTH_PERCENT,
        voiceClarityLift: Boolean = true
    ): VlcCompressorParams {
        if (mode == LiveLevelerMode.OFF) return VlcCompressorParams(enabled = false)
        val norm = (clampStrengthPercent(strengthPercent) - MIN_STRENGTH_PERCENT).toFloat() /
            (MAX_STRENGTH_PERCENT - MIN_STRENGTH_PERCENT).toFloat()
        val voiceMakeup = if (voiceClarityLift) 1.5f else 0.0f
        return when (mode) {
            LiveLevelerMode.GENTLE_BALANCE -> VlcCompressorParams(
                enabled = true,
                rmsPeak = 0.25f,
                attackMs = 8.0f,
                releaseMs = 200.0f,
                thresholdDb = lerp(-16.0f, -20.0f, norm),
                ratio = lerp(2.6f, 3.6f, norm),
                kneeDb = 4.5f,
                makeupGainDb = lerp(2.0f, 3.8f, norm) + voiceMakeup
            )
            LiveLevelerMode.MOVIE_NIGHT -> VlcCompressorParams(
                enabled = true,
                rmsPeak = 0.18f,
                attackMs = 4.5f,
                releaseMs = 150.0f,
                thresholdDb = lerp(-21.0f, -26.0f, norm),
                ratio = lerp(4.0f, 5.5f, norm),
                kneeDb = 3.5f,
                makeupGainDb = lerp(4.0f, 6.8f, norm) + voiceMakeup
            )
            LiveLevelerMode.DIALOGUE_WHISPER_LIFT -> VlcCompressorParams(
                enabled = true,
                rmsPeak = 0.22f,
                attackMs = 5.5f,
                releaseMs = 135.0f,
                thresholdDb = lerp(-24.0f, -30.0f, norm),
                ratio = lerp(3.8f, 5.2f, norm),
                kneeDb = 5.0f,
                makeupGainDb = lerp(5.5f, 9.0f, norm) + voiceMakeup
            )
            LiveLevelerMode.ADS_AND_EXPLOSION_TAMER -> VlcCompressorParams(
                enabled = true,
                rmsPeak = 0.10f,
                attackMs = 1.5f,
                releaseMs = 95.0f,
                thresholdDb = lerp(-22.0f, -28.0f, norm),
                ratio = lerp(5.0f, 6.5f, norm),
                kneeDb = 2.5f,
                makeupGainDb = lerp(3.2f, 5.5f, norm) + voiceMakeup
            )
            LiveLevelerMode.OFF -> VlcCompressorParams(enabled = false)
        }
    }

    fun applySpecToDynamicsProcessing(dp: DynamicsProcessing, spec: LiveLevelerGraphSpec) {
        dp.setInputGainAllChannelsTo(spec.inputGainDb.coerceIn(-24f, 24f))

        val preEq = DynamicsProcessing.Eq(true, spec.preEqEnabled, spec.preEqBands.size)
        spec.preEqBands.forEachIndexed { idx, band ->
            preEq.setBand(idx, DynamicsProcessing.EqBand(true, band.cutoffHz, band.gainDb))
        }
        dp.setPreEqAllChannelsTo(preEq)

        val mbc = DynamicsProcessing.Mbc(true, spec.mbcEnabled, spec.mbcBands.size)
        spec.mbcBands.forEachIndexed { idx, b ->
            mbc.setBand(
                idx,
                DynamicsProcessing.MbcBand(
                    true,
                    b.cutoffHz,
                    b.attackMs,
                    b.releaseMs,
                    b.ratio,
                    b.thresholdDb,
                    b.kneeDb,
                    b.noiseGateThresholdDb,
                    b.expanderRatio,
                    b.preGainDb,
                    b.postGainDb
                )
            )
        }
        dp.setMbcAllChannelsTo(mbc)

        val lim = spec.limiter
        dp.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(
                true,
                lim.enabled,
                0,
                lim.attackMs,
                lim.releaseMs,
                lim.ratio,
                lim.thresholdDb,
                lim.postGainDb
            )
        )
    }

    private fun lerp(start: Float, end: Float, t: Float): Float =
        start + (end - start) * t.coerceIn(0f, 1f)

    private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)
}
