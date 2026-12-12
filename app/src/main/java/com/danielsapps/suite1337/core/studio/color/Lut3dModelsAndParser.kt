package com.danielsapps.suite1337.core.studio.color

import java.io.BufferedReader
import java.io.File
import java.util.Locale
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Metadata describing an imported or built-in 3D LUT stored in `filesDir/luts/`.
 */
data class LutEntryInfo(
    val id: String,
    val displayName: String,
    val formatBadge: String,
    val cubeSize: Int,
    val filePath: String,
    val isBuiltIn: Boolean = false
)

/**
 * Canonical 3D RGB lookup table stored flat in Red-fastest order:
 * `offset = ((b * size + g) * size + r) * 3`.
 */
class Lut3dTable(
    val title: String,
    val size: Int,
    val domainMinR: Float = 0f,
    val domainMinG: Float = 0f,
    val domainMinB: Float = 0f,
    val domainMaxR: Float = 1f,
    val domainMaxG: Float = 1f,
    val domainMaxB: Float = 1f,
    val rgbData: FloatArray
) {
    init {
        require(size in 2..129) { "Unsupported 3D LUT size: $size" }
        val expected = size * size * size * 3
        require(rgbData.size == expected) {
            "Expected $expected floats for ${size}x${size}x${size} LUT, got ${rgbData.size}"
        }
    }

    val invSpanR: Float = if (domainMaxR - domainMinR > 1e-6f) 1f / (domainMaxR - domainMinR) else 1f
    val invSpanG: Float = if (domainMaxG - domainMinG > 1e-6f) 1f / (domainMaxG - domainMinG) else 1f
    val invSpanB: Float = if (domainMaxB - domainMinB > 1e-6f) 1f / (domainMaxB - domainMinB) else 1f
}

/**
 * Pure-Kotlin parser for Adobe/Resolve `.cube` (1D & 3D) and Autodesk/Assimilate `.3dl` LUT files.
 */
object Lut3dParser {
    const val MIN_LUT_SIZE = 2
    const val MAX_LUT_SIZE = 129

    /** Hard ceiling on parsed floats so a hostile/corrupt file cannot grow the staging lists without bound. */
    internal const val MAX_LUT_FLOATS = MAX_LUT_SIZE * MAX_LUT_SIZE * MAX_LUT_SIZE * 3

    /** Rows that appear *before* a size header are buffered as boxed floats, so that buffer gets a much tighter cap. */
    internal const val MAX_DEFERRED_FLOATS = 65 * 65 * 65 * 3
    private val WHITESPACE = Regex("""\s+""")

    fun parse(file: File): Lut3dTable {
        val ext = file.extension.lowercase(Locale.US)
        val fallbackTitle = file.nameWithoutExtension
            .replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .ifBlank { "LUT" }
        return file.bufferedReader(Charsets.UTF_8).use { reader ->
            parse(reader, ext, fallbackTitle)
        }
    }

    fun parse(
        reader: BufferedReader,
        formatExt: String,
        fallbackTitle: String = "LUT"
    ): Lut3dTable {
        return when (formatExt.trimStart('.').lowercase(Locale.US)) {
            "3dl" -> parse3dl(reader, fallbackTitle)
            "cube" -> parseCube(reader, fallbackTitle)
            else -> throw IllegalArgumentException("Unsupported LUT format: .$formatExt")
        }
    }

    private fun parseCube(reader: BufferedReader, fallbackTitle: String): Lut3dTable {
        var title = fallbackTitle
        var size3d = -1
        var size1d = -1
        var minR = 0f
        var minG = 0f
        var minB = 0f
        var maxR = 1f
        var maxG = 1f
        var maxB = 1f

        var data3d: FloatArray? = null
        var data1d: FloatArray? = null
        var floatCursor = 0
        val deferredTriplets = ArrayList<Float>(17 * 17 * 17 * 3)

        reader.forEachLine { rawLine ->
            val noComment = rawLine.substringBefore('#').trim()
            if (noComment.isEmpty()) return@forEachLine

            val firstChar = noComment[0]
            val looksNumeric = firstChar.isDigit() || firstChar == '-' || firstChar == '+' || firstChar == '.'
            if (!looksNumeric) {
                val tokens = noComment.split(WHITESPACE)
                when (tokens[0].uppercase(Locale.US)) {
                    "TITLE" -> {
                        val rest = noComment.substringAfter(tokens[0]).trim()
                        title = rest.trim('"').ifBlank { fallbackTitle }
                    }
                    "LUT_3D_SIZE" -> {
                        val n = tokens.getOrNull(1)?.toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid LUT_3D_SIZE line: $noComment")
                        if (n !in MIN_LUT_SIZE..MAX_LUT_SIZE) {
                            throw IllegalArgumentException("LUT_3D_SIZE out of range ($MIN_LUT_SIZE..$MAX_LUT_SIZE): $n")
                        }
                        if (data3d != null && n != size3d) {
                            throw IllegalArgumentException("Conflicting LUT_3D_SIZE declarations: $size3d vs $n")
                        }
                        size3d = n
                        if (data3d == null) {
                            data3d = FloatArray(n * n * n * 3)
                        }
                    }
                    "LUT_1D_SIZE" -> {
                        val m = tokens.getOrNull(1)?.toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid LUT_1D_SIZE line: $noComment")
                        if (m !in 2..65536) {
                            throw IllegalArgumentException("LUT_1D_SIZE out of range: $m")
                        }
                        size1d = m
                        if (size3d <= 0 && data1d == null) {
                            data1d = FloatArray(m * 3)
                        }
                    }
                    "DOMAIN_MIN" -> {
                        if (tokens.size >= 4) {
                            minR = tokens[1].toFloatOrNull() ?: 0f
                            minG = tokens[2].toFloatOrNull() ?: 0f
                            minB = tokens[3].toFloatOrNull() ?: 0f
                        }
                    }
                    "DOMAIN_MAX" -> {
                        if (tokens.size >= 4) {
                            maxR = tokens[1].toFloatOrNull() ?: 1f
                            maxG = tokens[2].toFloatOrNull() ?: 1f
                            maxB = tokens[3].toFloatOrNull() ?: 1f
                        }
                    }
                    "LUT_3D_INPUT_RANGE", "LUT_1D_INPUT_RANGE" -> {
                        if (tokens.size >= 3) {
                            val lo = tokens[1].toFloatOrNull() ?: 0f
                            val hi = tokens[2].toFloatOrNull() ?: 1f
                            minR = lo; minG = lo; minB = lo
                            maxR = hi; maxG = hi; maxB = hi
                        }
                    }
                }
                return@forEachLine
            }

            val parts = noComment.split(WHITESPACE)
            if (parts.size < 3) return@forEachLine
            val r = parts[0].toFloatOrNull() ?: throw IllegalArgumentException("Invalid float in .cube: ${parts[0]}")
            val g = parts[1].toFloatOrNull() ?: throw IllegalArgumentException("Invalid float in .cube: ${parts[1]}")
            val b = parts[2].toFloatOrNull() ?: throw IllegalArgumentException("Invalid float in .cube: ${parts[2]}")
            if (!r.isFinite() || !g.isFinite() || !b.isFinite()) {
                throw IllegalArgumentException("Non-finite value in .cube row: $noComment")
            }

            val arr3 = data3d
            val arr1 = data1d
            when {
                arr3 != null -> {
                    if (floatCursor + 2 < arr3.size) {
                        arr3[floatCursor++] = r
                        arr3[floatCursor++] = g
                        arr3[floatCursor++] = b
                    }
                }
                arr1 != null -> {
                    if (floatCursor + 2 < arr1.size) {
                        arr1[floatCursor++] = r
                        arr1[floatCursor++] = g
                        arr1[floatCursor++] = b
                    }
                }
                else -> {
                    if (deferredTriplets.size >= MAX_DEFERRED_FLOATS) {
                        throw IllegalArgumentException(".cube data rows before a size header exceed the supported buffer")
                    }
                    deferredTriplets.add(r)
                    deferredTriplets.add(g)
                    deferredTriplets.add(b)
                }
            }
        }

        if (size3d > 0 && data3d != null) {
            val arr = data3d!!
            if (floatCursor == 0 && deferredTriplets.size >= arr.size) {
                for (i in arr.indices) arr[i] = deferredTriplets[i]
                floatCursor = arr.size
            }
            if (floatCursor < arr.size) {
                throw IllegalArgumentException(
                    "Incomplete .cube 3D table: expected ${arr.size / 3} RGB rows, got ${floatCursor / 3}"
                )
            }
            return Lut3dTable(title, size3d, minR, minG, minB, maxR, maxG, maxB, arr)
        }

        if (size1d > 0 && data1d != null) {
            val arr1 = data1d!!
            if (floatCursor < arr1.size) {
                throw IllegalArgumentException(
                    "Incomplete .cube 1D table: expected ${arr1.size / 3} RGB rows, got ${floatCursor / 3}"
                )
            }
            return promote1dTo3d(title, size1d, arr1, minR, minG, minB, maxR, maxG, maxB)
        }

        throw IllegalArgumentException("Missing LUT_3D_SIZE or LUT_1D_SIZE header in .cube file")
    }

    private fun promote1dTo3d(
        title: String,
        size1d: Int,
        data1d: FloatArray,
        minR: Float,
        minG: Float,
        minB: Float,
        maxR: Float,
        maxG: Float,
        maxB: Float,
        cubeSize: Int = 17
    ): Lut3dTable {
        val out = FloatArray(cubeSize * cubeSize * cubeSize * 3)
        val maxIdx1d = (size1d - 1).toFloat()
        fun sample1d(t: Float, channel: Int): Float {
            val pos = t.coerceIn(0f, 1f) * maxIdx1d
            val i0 = pos.toInt().coerceIn(0, size1d - 1)
            val i1 = (i0 + 1).coerceAtMost(size1d - 1)
            val frac = pos - i0
            val v0 = data1d[i0 * 3 + channel]
            val v1 = data1d[i1 * 3 + channel]
            return v0 + (v1 - v0) * frac
        }
        val denom = (cubeSize - 1).toFloat()
        var idx = 0
        for (b in 0 until cubeSize) {
            val bv = sample1d(b / denom, 2)
            for (g in 0 until cubeSize) {
                val gv = sample1d(g / denom, 1)
                for (r in 0 until cubeSize) {
                    val rv = sample1d(r / denom, 0)
                    out[idx++] = rv
                    out[idx++] = gv
                    out[idx++] = bv
                }
            }
        }
        return Lut3dTable(title, cubeSize, minR, minG, minB, maxR, maxG, maxB, out)
    }

    private fun parse3dl(reader: BufferedReader, fallbackTitle: String): Lut3dTable {
        var declaredSize = -1
        var outBits: Int? = null
        val triplets = ArrayList<Float>(17 * 17 * 17 * 3)
        var maxValSeen = 0f

        reader.forEachLine { rawLine ->
            val noComment = rawLine.substringBefore('#').trim()
            if (noComment.isEmpty()) return@forEachLine

            val tokens = noComment.split(WHITESPACE)
            val head = tokens[0]
            if (head.equals("3DMESH", ignoreCase = true)) return@forEachLine
            if (head.equals("Mesh", ignoreCase = true)) {
                if (tokens.size >= 3) {
                    outBits = tokens[2].toIntOrNull()?.takeIf { it in 1..16 }
                }
                return@forEachLine
            }

            val firstChar = head[0]
            val looksNumeric = firstChar.isDigit() || firstChar == '-' || firstChar == '+' || firstChar == '.'
            if (!looksNumeric) return@forEachLine

            // Optional 1D shaper line (e.g. "0 64 128 ... 1023") sets grid size N
            if (tokens.size > 3 && triplets.isEmpty() && declaredSize < 0) {
                declaredSize = tokens.size
                if (declaredSize !in MIN_LUT_SIZE..MAX_LUT_SIZE) {
                    throw IllegalArgumentException("Unsupported .3dl shaper size: $declaredSize")
                }
                return@forEachLine
            }

            if (tokens.size < 3) return@forEachLine
            val r = tokens[0].toFloatOrNull() ?: throw IllegalArgumentException("Invalid number in .3dl: ${tokens[0]}")
            val g = tokens[1].toFloatOrNull() ?: throw IllegalArgumentException("Invalid number in .3dl: ${tokens[1]}")
            val b = tokens[2].toFloatOrNull() ?: throw IllegalArgumentException("Invalid number in .3dl: ${tokens[2]}")

            if (!r.isFinite() || !g.isFinite() || !b.isFinite()) {
                throw IllegalArgumentException("Non-finite value in .3dl row: $noComment")
            }
            if (triplets.size >= MAX_LUT_FLOATS) {
                throw IllegalArgumentException(".3dl has more entries than the largest supported LUT")
            }
            if (r > maxValSeen) maxValSeen = r
            if (g > maxValSeen) maxValSeen = g
            if (b > maxValSeen) maxValSeen = b

            triplets.add(r)
            triplets.add(g)
            triplets.add(b)
        }

        val count = triplets.size / 3
        if (count < 8) {
            throw IllegalArgumentException("Incomplete .3dl LUT: only $count RGB entries found")
        }

        val size = if (declaredSize > 0) {
            declaredSize
        } else {
            cbrt(count.toDouble()).roundToInt()
        }
        val expectedCount = size * size * size
        if (size !in MIN_LUT_SIZE..MAX_LUT_SIZE || count != expectedCount) {
            throw IllegalArgumentException(
                "Invalid .3dl lattice: got $count entries, expected $expectedCount (${size}^3)"
            )
        }

        val scale = when {
            outBits != null -> ((1 shl outBits!!) - 1).toFloat()
            maxValSeen <= 1.001f -> 1f
            maxValSeen <= 1023.5f -> 1023f
            maxValSeen <= 4095.5f -> 4095f
            else -> 65535f
        }
        val invScale = 1f / scale

        // .3dl iterates Blue fastest, then Green, then Red. Transpose to canonical Red-fastest layout.
        val canonical = FloatArray(expectedCount * 3)
        val n2 = size * size
        for (k in 0 until expectedCount) {
            val rIdx = k / n2
            val gIdx = (k / size) % size
            val bIdx = k % size

            val src = k * 3
            val dst = ((bIdx * size + gIdx) * size + rIdx) * 3
            canonical[dst] = (triplets[src] * invScale).coerceIn(0f, 1f)
            canonical[dst + 1] = (triplets[src + 1] * invScale).coerceIn(0f, 1f)
            canonical[dst + 2] = (triplets[src + 2] * invScale).coerceIn(0f, 1f)
        }

        return Lut3dTable(
            title = fallbackTitle,
            size = size,
            rgbData = canonical
        )
    }

    /** Generates a compact identity LUT of dimension [size] for starter generation & tests. */
    fun createIdentity(title: String = "Identity", size: Int = 17): Lut3dTable {
        val data = FloatArray(size * size * size * 3)
        val denom = (size - 1).toFloat()
        var idx = 0
        for (b in 0 until size) {
            val bf = b / denom
            for (g in 0 until size) {
                val gf = g / denom
                for (r in 0 until size) {
                    val rf = r / denom
                    data[idx++] = rf
                    data[idx++] = gf
                    data[idx++] = bf
                }
            }
        }
        return Lut3dTable(title = title, size = size, rgbData = data)
    }

    internal fun buildStarterCubeText(presetId: String, size: Int = 17): String {
        val sb = StringBuilder(size * size * size * 28)
        when (presetId) {
            "cinematic_teal_orange" -> sb.appendLine("TITLE \"Teal & Orange\"")
            "warm_film_stock" -> sb.appendLine("TITLE \"Warm Film\"")
            else -> sb.appendLine("TITLE \"Crisp Mono\"")
        }
        sb.appendLine("LUT_3D_SIZE $size")
        val denom = (size - 1).toFloat()
        for (b in 0 until size) {
            val bf = b / denom
            for (g in 0 until size) {
                val gf = g / denom
                for (r in 0 until size) {
                    val rf = r / denom
                    val outR: Float
                    val outG: Float
                    val outB: Float
                    when (presetId) {
                        "cinematic_teal_orange" -> {
                            val luma = 0.2126f * rf + 0.7152f * gf + 0.0722f * bf
                            val shadow = (1f - luma) * (1f - luma)
                            val high = luma * luma
                            val cr = sCurve(rf, 1.08f)
                            val cg = sCurve(gf, 1.05f)
                            val cb = sCurve(bf, 1.08f)
                            outR = (cr + high * 0.09f - shadow * 0.08f).coerceIn(0f, 1f)
                            outG = (cg + high * 0.02f + shadow * 0.03f).coerceIn(0f, 1f)
                            outB = (cb - high * 0.09f + shadow * 0.10f).coerceIn(0f, 1f)
                        }
                        "warm_film_stock" -> {
                            val lift = 0.035f
                            outR = (lift + (1f - lift) * rf.pow(0.94f) * 1.05f).coerceIn(0f, 1f)
                            outG = (lift + (1f - lift) * gf.pow(0.98f) * 1.01f).coerceIn(0f, 1f)
                            outB = (lift * 1.15f + (1f - lift * 1.15f) * bf.pow(1.06f) * 0.90f).coerceIn(0f, 1f)
                        }
                        else -> {
                            val luma = (0.2126f * rf + 0.7152f * gf + 0.0722f * bf).coerceIn(0f, 1f)
                            val contrasted = sCurve(luma, 1.25f)
                            outR = contrasted
                            outG = contrasted
                            outB = contrasted
                        }
                    }
                    sb.append(String.format(Locale.US, "%.5f %.5f %.5f\n", outR, outG, outB))
                }
            }
        }
        return sb.toString()
    }

    private fun sCurve(x: Float, strength: Float): Float {
        val c = x.coerceIn(0f, 1f)
        val curved = c * c * (3f - 2f * c)
        val mix = ((strength - 1f) * 1.5f).coerceIn(0f, 0.85f)
        return (c * (1f - mix) + curved * mix).coerceIn(0f, 1f)
    }
}
