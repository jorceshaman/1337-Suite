package com.danielsapps.suite1337.core.media.dsp

import com.danielsapps.suite1337.core.player.ReplayGainMode
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin ReplayGain loudness resolver with optional peak-clipping guard.
 */
object ReplayGainCalculator {

    private const val MIN_GAIN_DB = -24f
    private const val MAX_GAIN_DB = 24f

    fun resolveEffectiveGainDb(
        mode: ReplayGainMode,
        isAlbumContext: Boolean,
        trackGainDb: Float?,
        albumGainDb: Float?,
        trackPeak: Float? = null,
        albumPeak: Float? = null,
        preampDb: Float = 0f,
        preventClipping: Boolean = true
    ): Float {
        if (mode == ReplayGainMode.OFF) return 0f

        val useAlbum = when (mode) {
            ReplayGainMode.OFF -> return 0f
            ReplayGainMode.TRACK -> false
            ReplayGainMode.ALBUM -> true
            ReplayGainMode.SMART -> isAlbumContext
        }

        val rawGainDb = if (useAlbum) {
            albumGainDb ?: trackGainDb ?: 0f
        } else {
            trackGainDb ?: albumGainDb ?: 0f
        }

        val peak = if (useAlbum) {
            albumPeak ?: trackPeak
        } else {
            trackPeak ?: albumPeak
        }

        val safeRaw = if (rawGainDb.isFinite()) rawGainDb else 0f
        val guarded = if (preventClipping && peak != null && peak.isFinite() && peak > 0f) {
            val maxTotalDb = (-20.0 * log10(peak.toDouble())).toFloat()
            min(safeRaw, maxTotalDb - preampDb)
        } else {
            safeRaw
        }

        return guarded.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    fun dbToLinear(db: Float): Float {
        if (!db.isFinite() || db == 0f) return 1f
        return 10.0.pow(db.coerceIn(-48f, 24f).toDouble() / 20.0).toFloat()
    }
}
