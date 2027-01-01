package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ClipSemanticSearchMathTest {

    @Test
    fun fp16RoundTripPreservesUnitLengthAndDirection() {
        val original = FloatArray(ClipSemanticSearchMath.CLIP_EMBEDDING_DIM) { i ->
            ((i % 17) - 8) / 10f
        }
        val packed = ClipSemanticSearchMath.encodeFp16(original)
        assertEquals(ClipSemanticSearchMath.CLIP_EMBEDDING_DIM * 2, packed.size)
        val unpacked = ClipSemanticSearchMath.decodeFp16(packed, ClipSemanticSearchMath.CLIP_EMBEDDING_DIM)
        val sim = ClipSemanticSearchMath.cosineSimilarity(original, unpacked)
        assertTrue("Expected FP16 round-trip cosine >= 0.999, got $sim", sim >= 0.999f)
    }

    @Test
    fun rankByCosineSimilarityMatchesImageAndTextQueriesDescending() {
        val dim = 4
        val vDog = floatArrayOf(1f, 0f, 0f, 0f)
        val vDogBeach = floatArrayOf(0.85f, 0.52f, 0f, 0f)
        val vRedCar = floatArrayOf(0f, 0f, 1f, 0f)
        val candidates = listOf(
            "uri://dog" to ClipSemanticSearchMath.encodeFp16(vDog),
            "uri://dog_beach" to ClipSemanticSearchMath.encodeFp16(vDogBeach),
            "uri://red_car" to ClipSemanticSearchMath.encodeFp16(vRedCar)
        )

        val imgSimilar = ClipSemanticSearchMath.rankByCosineSimilarity(
            queryVector = vDog,
            candidates = candidates,
            dim = dim,
            minSimilarity = 0.2f,
            excludeUri = "uri://dog"
        )
        assertEquals(1, imgSimilar.size)
        assertEquals("uri://dog_beach", imgSimilar.first().uri)

        val textCarMatches = ClipSemanticSearchMath.rankByCosineSimilarity(
            queryVector = floatArrayOf(0f, 0f, 0.98f, 0.2f),
            candidates = candidates,
            dim = dim,
            minSimilarity = 0.5f
        )
        assertEquals("uri://red_car", textCarMatches.first().uri)
        assertTrue(abs(textCarMatches.first().similarity - 0.98f) < 0.02f)
    }

    @Test
    fun clusterNearDuplicatesUsesUnionFindTransitively() {
        val dim = 4
        val a = ClipSemanticSearchMath.encodeFp16(floatArrayOf(1f, 0f, 0f, 0f))
        val b = ClipSemanticSearchMath.encodeFp16(floatArrayOf(0.96f, 0.28f, 0f, 0f)) // cos ~ 0.96
        val c = ClipSemanticSearchMath.encodeFp16(floatArrayOf(0.86f, 0.51f, 0f, 0f)) // cos(b,c) ~ 0.97
        val d = ClipSemanticSearchMath.encodeFp16(floatArrayOf(0f, 0f, 1f, 0f))

        val clusters = ClipSemanticSearchMath.clusterNearDuplicates(
            candidates = listOf("u://a" to a, "u://b" to b, "u://c" to c, "u://d" to d),
            dim = dim,
            minCosineThreshold = 0.93f
        )
        assertEquals(1, clusters.size)
        assertEquals(setOf("u://a", "u://b", "u://c"), clusters.first().toSet())
    }
}
