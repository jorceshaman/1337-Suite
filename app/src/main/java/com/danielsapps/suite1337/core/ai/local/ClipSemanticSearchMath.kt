package com.danielsapps.suite1337.core.ai.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class ClipSimilarityMatch(
    val uri: String,
    val similarity: Float
) {
    val percentMatch: Int
        get() = (similarity.coerceIn(0f, 1f) * 100f).toInt()
}

/**
 * Pure-JVM IEEE-754 FP16 packing, L2 normalization, cosine-similarity ranking, and Union-Find
 * perceptual near-duplicate clustering for `512`-dim `clip-vit-b32` embeddings.
 */
object ClipSemanticSearchMath {

    const val CLIP_EMBEDDING_DIM = 512

    fun l2Normalize(vector: FloatArray): FloatArray {
        if (vector.isEmpty()) return FloatArray(0)
        var sumSq = 0.0
        for (v in vector) {
            if (v.isFinite()) sumSq += v.toDouble() * v.toDouble()
        }
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 1e-8f) return FloatArray(vector.size)
        return FloatArray(vector.size) { i ->
            val v = vector[i]
            if (v.isFinite()) v / norm else 0f
        }
    }

    fun floatToHalfBits(value: Float): Short {
        val fBits = java.lang.Float.floatToIntBits(value)
        val sign = (fBits ushr 16) and 0x8000
        var exp = ((fBits ushr 23) and 0xFF) - 127 + 15
        var mant = fBits and 0x007FFFFF

        return when {
            exp <= 0 -> {
                if (exp < -10) return sign.toShort()
                mant = (mant or 0x00800000) shr (1 - exp)
                val rounded = (mant + 0x00001000) shr 13
                (sign or rounded).toShort()
            }
            exp == 0xFF - 127 + 15 -> {
                if (mant == 0) (sign or 0x7C00).toShort()
                else (sign or 0x7C00 or (mant shr 13).coerceAtLeast(1)).toShort()
            }
            else -> {
                val roundedMant = mant + 0x00001000
                if (roundedMant and 0x00800000 != 0) {
                    exp += 1
                    mant = 0
                } else {
                    mant = roundedMant
                }
                if (exp >= 31) (sign or 0x7C00).toShort()
                else (sign or (exp shl 10) or (mant shr 13)).toShort()
            }
        }
    }

    fun halfBitsToFloat(bits: Int): Float {
        val h = bits and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF
        val fBits = when (exp) {
            0 -> {
                if (mant == 0) sign
                else {
                    var m = mant
                    var e = 1
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x03FF
                    val newExp = (e + 127 - 15) shl 23
                    sign or newExp or (m shl 13)
                }
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> {
                val newExp = (exp + 127 - 15) shl 23
                sign or newExp or (mant shl 13)
            }
        }
        return java.lang.Float.intBitsToFloat(fBits)
    }

    fun encodeFp16(vector: FloatArray): ByteArray {
        val normalized = l2Normalize(vector)
        val out = ByteArray(normalized.size * 2)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (v in normalized) bb.putShort(floatToHalfBits(v))
        return out
    }

    fun decodeFp16(bytes: ByteArray, dim: Int): FloatArray {
        val count = minOf(dim.coerceAtLeast(0), bytes.size / 2)
        if (count == 0) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(count)
        for (i in 0 until count) out[i] = halfBitsToFloat(bb.short.toInt() and 0xFFFF)
        return out
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        if (n == 0) return 0f
        var dot = 0.0
        var magA = 0.0
        var magB = 0.0
        for (i in 0 until n) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            magA += av * av
            magB += bv * bv
        }
        val denom = sqrt(magA * magB)
        return if (denom <= 1e-12) 0f else (dot / denom).toFloat().coerceIn(-1f, 1f)
    }

    fun rankByCosineSimilarity(
        queryVector: FloatArray,
        candidates: List<Pair<String, ByteArray>>,
        dim: Int,
        minSimilarity: Float = 0.20f,
        topK: Int = 100,
        excludeUri: String? = null
    ): List<ClipSimilarityMatch> {
        val qNorm = l2Normalize(queryVector)
        if (qNorm.isEmpty() || candidates.isEmpty()) return emptyList()
        val matches = ArrayList<ClipSimilarityMatch>(minOf(candidates.size, topK))
        for ((uri, blob) in candidates) {
            if (excludeUri != null && uri == excludeUri) continue
            if (blob.size < dim * 2) continue
            val vec = decodeFp16(blob, dim)
            val sim = cosineSimilarity(qNorm, vec)
            if (sim >= minSimilarity) {
                matches += ClipSimilarityMatch(uri = uri, similarity = sim)
            }
        }
        matches.sortByDescending { it.similarity }
        return if (matches.size > topK) matches.subList(0, topK) else matches
    }

    fun clusterNearDuplicates(
        candidates: List<Pair<String, ByteArray>>,
        dim: Int,
        minCosineThreshold: Float = 0.93f
    ): List<List<String>> {
        if (candidates.size < 2) return emptyList()
        val decoded = candidates.mapNotNull { (uri, blob) ->
            if (blob.size < dim * 2) null else uri to l2Normalize(decodeFp16(blob, dim))
        }
        val n = decoded.size
        if (n < 2) return emptyList()
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }
        for (i in 0 until n) {
            val va = decoded[i].second
            for (j in i + 1 until n) {
                if (cosineSimilarity(va, decoded[j].second) >= minCosineThreshold) {
                    union(i, j)
                }
            }
        }
        val groups = LinkedHashMap<Int, MutableList<String>>()
        for (i in 0 until n) {
            groups.getOrPut(find(i)) { mutableListOf() }.add(decoded[i].first)
        }
        return groups.values.filter { it.size >= 2 }
    }
}
