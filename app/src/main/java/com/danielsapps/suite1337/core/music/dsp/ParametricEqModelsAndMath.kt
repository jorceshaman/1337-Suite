package com.danielsapps.suite1337.core.music.dsp

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class PeqFilterType(val shortCode: String) {
    LOW_SHELF("LSC"),
    PEAKING("PK"),
    HIGH_SHELF("HSC")
}

data class PeqBand(
    val id: String = UUID.randomUUID().toString().take(8),
    val enabled: Boolean = true,
    val filterType: PeqFilterType = PeqFilterType.PEAKING,
    val frequencyHz: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = 1.0f
)

data class BiquadCoefficients(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double
) {
    /** Computes exact magnitude response in dB at [freqHz] for sample rate [sampleRateHz]. */
    fun magnitudeDbAt(freqHz: Double, sampleRateHz: Int): Double {
        val omega = 2.0 * PI * freqHz / sampleRateHz.coerceAtLeast(1000)
        val c1 = cos(omega)
        val s1 = sin(omega)
        val c2 = cos(2.0 * omega)
        val s2 = sin(2.0 * omega)
        val numRe = b0 + b1 * c1 + b2 * c2
        val numIm = -(b1 * s1 + b2 * s2)
        val denRe = 1.0 + a1 * c1 + a2 * c2
        val denIm = -(a1 * s1 + a2 * s2)
        val numSq = numRe * numRe + numIm * numIm
        val denSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-24)
        return 10.0 * log10((numSq / denSq).coerceAtLeast(1e-12))
    }
}

data class ParametricAutoEqImportResult(
    val bands: List<PeqBand>,
    val preampDb: Float,
    val sourcePointCount: Int,
    val wasExactParametric: Boolean
)

enum class Bs2bCrossfeedPreset(
    val cutoffHz: Int,
    val feedDb: Float
) {
    OFF(0, 0f),
    DEFAULT_700HZ_4_5DB(700, 4.5f),
    CMOY_700HZ_6_0DB(700, 6.0f),
    JMEIER_650HZ_9_5DB(650, 9.5f),
    CUSTOM(700, 4.5f)
}

/**
 * Pure-JVM Robert Bristow-Johnson (RBJ) Audio EQ Cookbook biquad coefficient solver,
 * cascade response evaluator, unlimited-band EqualizerAPO/AutoEQ parser, and serializer.
 */
object ParametricEqMath {
    const val MIN_FREQ_HZ = 10f
    const val MAX_FREQ_HZ = 24_000f
    const val MIN_GAIN_DB = -24f
    const val MAX_GAIN_DB = 24f
    const val MIN_Q = 0.1f
    const val MAX_Q = 20.0f

    val UNITY = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)

    fun computeCoefficients(band: PeqBand, sampleRateHz: Int): BiquadCoefficients {
        val sr = sampleRateHz.coerceAtLeast(8_000).toDouble()
        val f0 = band.frequencyHz.toDouble().coerceIn(MIN_FREQ_HZ.toDouble(), sr * 0.49)
        val gainDb = band.gainDb.toDouble().coerceIn(MIN_GAIN_DB.toDouble(), MAX_GAIN_DB.toDouble())
        val q = band.q.toDouble().coerceIn(MIN_Q.toDouble(), MAX_Q.toDouble())
        if (!band.enabled || abs(gainDb) < 1e-4) return UNITY

        val a = 10.0.pow(gainDb / 40.0)
        val omega = 2.0 * PI * f0 / sr
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * q)

        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double

        when (band.filterType) {
            PeqFilterType.PEAKING -> {
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW
                a2 = 1.0 - alpha / a
            }
            PeqFilterType.LOW_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha)
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha)
                a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW)
                a2 = (a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha
            }
            PeqFilterType.HIGH_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)
                a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW)
                a2 = (a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha
            }
        }

        val invA0 = 1.0 / a0
        return BiquadCoefficients(
            b0 = b0 * invA0,
            b1 = b1 * invA0,
            b2 = b2 * invA0,
            a1 = a1 * invA0,
            a2 = a2 * invA0
        )
    }

    fun computeCascadeMagnitudeDb(
        bands: List<PeqBand>,
        preampDb: Float,
        freqHz: Double,
        sampleRateHz: Int
    ): Double {
        var totalDb = preampDb.toDouble()
        for (band in bands) {
            if (!band.enabled) continue
            totalDb += computeCoefficients(band, sampleRateHz).magnitudeDbAt(freqHz, sampleRateHz)
        }
        return totalDb
    }

    fun bandwidthOctavesToQ(bwOct: Double, freqHz: Double, sampleRateHz: Int): Double {
        val omega = 2.0 * PI * freqHz / sampleRateHz.coerceAtLeast(8000)
        val sinW = sin(omega).coerceAtLeast(1e-6)
        val x = (ln(2.0) / 2.0) * bwOct * (omega / sinW)
        val sinhVal = (exp(x) - exp(-x)) * 0.5
        return (1.0 / (2.0 * sinhVal.coerceAtLeast(1e-6))).coerceIn(MIN_Q.toDouble(), MAX_Q.toDouble())
    }

    fun serializeBands(bands: List<PeqBand>): String {
        if (bands.isEmpty()) return "[]"
        val sb = StringBuilder("[")
        bands.forEachIndexed { idx, b ->
            if (idx > 0) sb.append(',')
            sb.append("{\"id\":\"").append(b.id.replace("\"", "")).append("\",")
            sb.append("\"en\":").append(b.enabled).append(',')
            sb.append("\"t\":\"").append(b.filterType.name).append("\",")
            sb.append("\"f\":").append(String.format(Locale.US, "%.2f", b.frequencyHz)).append(',')
            sb.append("\"g\":").append(String.format(Locale.US, "%.2f", b.gainDb)).append(',')
            sb.append("\"q\":").append(String.format(Locale.US, "%.3f", b.q)).append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun deserializeBands(raw: String): List<PeqBand> {
        if (raw.isBlank()) return emptyList()
        val arr = ImmichJson.parseArrayOrNull(raw) ?: return emptyList()
        return arr.objects().mapNotNull { obj: ImmichJsonObject ->
            val id = obj.nonBlankString("id") ?: UUID.randomUUID().toString().take(8)
            val type = obj.string("t")?.let {
                runCatching { PeqFilterType.valueOf(it) }.getOrNull()
            } ?: PeqFilterType.PEAKING
            val freq = obj.double("f")?.toFloat() ?: return@mapNotNull null
            val gain = obj.double("g")?.toFloat() ?: return@mapNotNull null
            val q = obj.double("q")?.toFloat() ?: 1.0f
            PeqBand(
                id = id,
                enabled = obj.boolean("en") ?: true,
                filterType = type,
                frequencyHz = freq.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ),
                gainDb = gain.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
                q = q.coerceIn(MIN_Q, MAX_Q)
            )
        }
    }

    private val preampRegex = Regex("""Preamp\s*:\s*([+-]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val apoFilterLineRegex = Regex(
        """Filter\s+\d+\s*:\s*(ON|OFF)\s+(PK|PEAK|LSC|LS|LOWSHELF|HSC|HS|HIGHSHELF)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB(?:\s+(?:Q\s+(\d+(?:\.\d+)?)|BW\s+Oct\s+(\d+(?:\.\d+)?)))?""",
        RegexOption.IGNORE_CASE
    )
    private val graphicPairRegex = Regex("""(\d+(?:\.\d+)?)\s+([+-]?\d+(?:\.\d+)?)""")

    /**
     * Parses full parametric **AutoEQ / EqualizerAPO** filter profiles without 10-band rounding,
     * retaining arbitrary filter counts, exact center `Hz`, `dB` gain, `Q` factor (or `BW Oct`),
     * and `LOW_SHELF` / `PEAKING` / `HIGH_SHELF` filter topologies.
     */
    fun parseParametricAutoEq(rawText: String, sampleRateHz: Int = 48_000): ParametricAutoEqImportResult? {
        if (rawText.isBlank()) return null
        val explicitPreamp = preampRegex.find(rawText)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val parsedBands = ArrayList<PeqBand>()

        apoFilterLineRegex.findAll(rawText).forEachIndexed { idx, m ->
            val enabled = m.groupValues[1].equals("ON", ignoreCase = true)
            val typeToken = m.groupValues[2].uppercase(Locale.US)
            val filterType = when (typeToken) {
                "LSC", "LS", "LOWSHELF" -> PeqFilterType.LOW_SHELF
                "HSC", "HS", "HIGHSHELF" -> PeqFilterType.HIGH_SHELF
                else -> PeqFilterType.PEAKING
            }
            val freq = m.groupValues[3].toFloatOrNull() ?: return@forEachIndexed
            val gain = m.groupValues[4].toFloatOrNull() ?: return@forEachIndexed
            val explicitQ = m.groupValues[5].toFloatOrNull()
            val bwOct = m.groupValues[6].toDoubleOrNull()
            val resolvedQ = when {
                explicitQ != null && explicitQ.isFinite() -> explicitQ
                bwOct != null && bwOct.isFinite() && bwOct > 0.0 ->
                    bandwidthOctavesToQ(bwOct, freq.toDouble(), sampleRateHz).toFloat()
                else -> 0.707f
            }
            parsedBands += PeqBand(
                id = "aeq_${idx + 1}",
                enabled = enabled,
                filterType = filterType,
                frequencyHz = freq.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ),
                gainDb = gain.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
                q = resolvedQ.coerceIn(MIN_Q, MAX_Q)
            )
        }

        if (parsedBands.isNotEmpty()) {
            val peakDb = (0..100).maxOfOrNull { i ->
                val f = 20.0 * (20_000.0 / 20.0).pow(i / 100.0)
                computeCascadeMagnitudeDb(parsedBands, 0f, f, sampleRateHz)
            }?.coerceAtLeast(0.0)?.toFloat() ?: 0f
            val preamp = (explicitPreamp ?: -peakDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            return ParametricAutoEqImportResult(
                bands = parsedBands,
                preampDb = preamp,
                sourcePointCount = parsedBands.size,
                wasExactParametric = true
            )
        }

        // Fallback: preserve all GraphicEQ points directly as peaking bands if supplied
        val graphicLine = rawText.lineSequence()
            .firstOrNull { it.trim().startsWith("GraphicEQ:", ignoreCase = true) } ?: return null
        val payload = graphicLine.substringAfter(':')
        payload.split(';').forEachIndexed { idx, segment ->
            val m = graphicPairRegex.find(segment.trim()) ?: return@forEachIndexed
            val f = m.groupValues[1].toFloatOrNull() ?: return@forEachIndexed
            val g = m.groupValues[2].toFloatOrNull() ?: return@forEachIndexed
            if (f > 0f && g.isFinite()) {
                parsedBands += PeqBand(
                    id = "geq_${idx + 1}",
                    enabled = abs(g) > 0.01f,
                    filterType = PeqFilterType.PEAKING,
                    frequencyHz = f.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ),
                    gainDb = g.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
                    q = 4.32f
                )
            }
        }
        if (parsedBands.isEmpty()) return null
        val maxPos = parsedBands.maxOf { it.gainDb }.coerceAtLeast(0f)
        return ParametricAutoEqImportResult(
            bands = parsedBands,
            preampDb = (explicitPreamp ?: -maxPos).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            sourcePointCount = parsedBands.size,
            wasExactParametric = false
        )
    }
}
