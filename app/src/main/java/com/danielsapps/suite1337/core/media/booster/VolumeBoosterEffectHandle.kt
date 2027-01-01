package com.danielsapps.suite1337.core.media.booster

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R

enum class VolumeBoostCurve(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descRes: Int
) {
    LINEAR_DB(
        labelRes = R.string.booster_curve_linear_label,
        descRes = R.string.booster_curve_linear_desc
    ),
    NON_UNIFORM(
        labelRes = R.string.booster_curve_non_uniform_label,
        descRes = R.string.booster_curve_non_uniform_desc
    );

    companion object {
        fun fromStored(raw: String?): VolumeBoostCurve =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LINEAR_DB
    }
}

enum class VolumeBoosterScopeStatus(@param:StringRes @get:StringRes val labelRes: Int) {
    OFF(R.string.booster_scope_off),
    IN_APP_ONLY(R.string.booster_scope_in_app_only),
    IN_APP_AND_EXTERNAL_SESSIONS(R.string.booster_scope_in_app_and_external),
    GLOBAL_MIX_ACTIVE(R.string.booster_scope_global_mix),
    GLOBAL_MIX_FALLBACK_IN_APP_ONLY(R.string.booster_scope_global_mix_fallback)
}

interface BoostSessionEffectHandle {
    fun apply(targetGainMb: Int, limiterEnabled: Boolean): Boolean

    fun applyUnified(
        spec: LiveLevelerGraphSpec,
        targetGainMb: Int,
        limiterEnabled: Boolean
    ): Boolean = apply(targetGainMb, limiterEnabled)

    val isLimiterActive: Boolean
    val isLevelerActive: Boolean get() = false
    val usedHardwareDp: Boolean get() = isLimiterActive

    fun release()
}

fun interface BoostEffectFactory {
    fun createForSession(sessionId: Int, enableAntiClipLimiter: Boolean): BoostSessionEffectHandle?
}

/**
 * Hardware effect handle unifying **Live 4-Band Media Leveler**, **Speech Clarity Pre-EQ**,
 * **Volume Boost (`inputGain`)**, and the **`-0.8 dBFS` brickwall anti-clip `Limiter`** into
 * **one single `DynamicsProcessing` instance per `audioSessionId`** (avoiding duplicate competing
 * `DynamicsProcessing` instances on the same session).
 *
 * Falls back cleanly to `LoudnessEnhancer(sessionId)` only if the device OEM HAL throws on
 * `DynamicsProcessing` creation.
 */
class AndroidBoostEffectFactory : BoostEffectFactory {

    override fun createForSession(sessionId: Int, enableAntiClipLimiter: Boolean): BoostSessionEffectHandle? {
        if (sessionId < 0) return null
        return AndroidUnifiedBoostSessionHandle(sessionId, enableAntiClipLimiter)
    }

    private class AndroidUnifiedBoostSessionHandle(
        private val sessionId: Int,
        initialLimiterEnabled: Boolean
    ) : BoostSessionEffectHandle {

        private var unifiedDp: DynamicsProcessing? = null
        private var fallbackEnhancer: LoudnessEnhancer? = null
        private var dpUnavailableForSession = false

        @Volatile
        override var isLimiterActive: Boolean = false
            private set

        @Volatile
        override var isLevelerActive: Boolean = false
            private set

        @Volatile
        override var usedHardwareDp: Boolean = false
            private set

        init {
            if (initialLimiterEnabled) {
                ensureUnifiedDp()
            }
        }

        override fun apply(targetGainMb: Int, limiterEnabled: Boolean): Boolean {
            val spec = LiveAudioLevelerProfiles.buildGraphSpec(
                mode = LiveLevelerMode.OFF,
                boostGainMb = targetGainMb,
                antiClipLimiterEnabled = limiterEnabled
            )
            return applyUnified(spec, targetGainMb, limiterEnabled)
        }

        override fun applyUnified(
            spec: LiveLevelerGraphSpec,
            targetGainMb: Int,
            limiterEnabled: Boolean
        ): Boolean {
            val safeGainMb = targetGainMb.coerceIn(0, VolumeBoosterMath.MAX_GAIN_MILLIBELS)
            val needsAnything = spec.mode != LiveLevelerMode.OFF || safeGainMb > 0
            if (!needsAnything) {
                release()
                return true
            }

            if (!dpUnavailableForSession) {
                val dp = ensureUnifiedDp()
                if (dp != null) {
                    val ok = runCatching {
                        LiveAudioLevelerProfiles.applySpecToDynamicsProcessing(dp, spec)
                        dp.enabled = true
                        true
                    }.getOrDefault(false)
                    if (ok) {
                        releaseFallbackEnhancer()
                        usedHardwareDp = true
                        isLevelerActive = spec.mode != LiveLevelerMode.OFF
                        isLimiterActive = spec.limiter.enabled
                        return true
                    } else {
                        releaseUnifiedDp()
                        dpUnavailableForSession = true
                    }
                }
            }

            // OEM HAL fallback: LoudnessEnhancer strictly for volume boost
            usedHardwareDp = false
            isLevelerActive = false
            isLimiterActive = false
            if (safeGainMb <= 0) {
                releaseFallbackEnhancer()
                return false
            }
            val enh = fallbackEnhancer ?: runCatching {
                LoudnessEnhancer(sessionId).also { fallbackEnhancer = it }
            }.getOrNull() ?: return false
            return runCatching {
                enh.setTargetGain(safeGainMb)
                enh.enabled = true
                true
            }.getOrDefault(false)
        }

        private fun ensureUnifiedDp(): DynamicsProcessing? {
            unifiedDp?.let { return it }
            var created: DynamicsProcessing? = null
            return runCatching {
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    CHANNEL_COUNT,
                    true, LiveAudioLevelerProfiles.PRE_EQ_BAND_COUNT,
                    true, LiveAudioLevelerProfiles.MBC_BAND_COUNT,
                    false, 0,
                    true
                ).build()
                val dp = DynamicsProcessing(PRIORITY_UNIFIED_LEVELER, sessionId, config)
                created = dp
                unifiedDp = dp
                dp
            }.onFailure {
                created?.let { leaked -> runCatching { leaked.release() } }
                unifiedDp = null
                dpUnavailableForSession = true
            }.getOrNull()
        }

        private fun releaseUnifiedDp() {
            unifiedDp?.let { dp ->
                runCatching { dp.enabled = false }
                runCatching { dp.release() }
            }
            unifiedDp = null
            usedHardwareDp = false
            isLevelerActive = false
            isLimiterActive = false
        }

        private fun releaseFallbackEnhancer() {
            fallbackEnhancer?.let { enh ->
                runCatching { enh.setTargetGain(0) }
                runCatching { enh.enabled = false }
                runCatching { enh.release() }
            }
            fallbackEnhancer = null
        }

        override fun release() {
            releaseUnifiedDp()
            releaseFallbackEnhancer()
        }
    }

    companion object {
        private const val CHANNEL_COUNT = 2
        private const val PRIORITY_UNIFIED_LEVELER = 1
        const val LIMITER_ATTACK_MS = LiveAudioLevelerProfiles.LIMITER_ATTACK_MS
        const val LIMITER_RELEASE_MS = LiveAudioLevelerProfiles.LIMITER_RELEASE_MS
        const val LIMITER_RATIO = LiveAudioLevelerProfiles.LIMITER_RATIO
        const val LIMITER_THRESHOLD_DB = LiveAudioLevelerProfiles.LIMITER_THRESHOLD_DB
        const val LIMITER_POST_GAIN_DB = LiveAudioLevelerProfiles.LIMITER_POST_GAIN_DB
    }
}
