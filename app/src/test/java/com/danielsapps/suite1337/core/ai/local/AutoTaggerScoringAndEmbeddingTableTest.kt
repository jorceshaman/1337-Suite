package com.danielsapps.suite1337.core.ai.local

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto-tagger scoring plus MobileCLIP embedding table reader (merged to cut per-class fork overhead). */
class AutoTaggerScoringAndEmbeddingTableTest {

    @Test
    fun `MobileCLIP2 cosine scoring ranks highest matching embeddings first and normalizes labels`() {
        val dim = 4
        val imageEmbedding = floatArrayOf(2.0f, 0.0f, 0.0f, 0.0f) // unnormalized to test L2 norm
        val tagEmbeddings = floatArrayOf(
            0.0f, 1.0f, 0.0f, 0.0f, // orthogonal (0.0)
            0.9f, 0.435f, 0.0f, 0.0f, // strong match (~0.90)
            1.0f, 0.0f, 0.0f, 0.0f, // exact match (1.0)
            -1.0f, 0.0f, 0.0f, 0.0f // opposite (-1.0)
        )
        val labels = listOf("ocean", "golden_retriever", "sunset_beach", "indoor_office")

        val ranked = LocalAiMathAndTiling.scoreClipEmbeddings(
            imageEmbedding = imageEmbedding,
            tagEmbeddings = tagEmbeddings,
            tagLabels = labels,
            embeddingDim = dim,
            topK = 5,
            minCosineSimilarity = 0.25f
        )

        assertEquals(2, ranked.size)
        assertEquals("sunset beach", ranked[0].tag)
        assertEquals("golden retriever", ranked[1].tag)
        assertTrue(ranked[0].confidence > ranked[1].confidence)
    }

    @Test
    fun `WD-ViT logit decoding applies sigmoid filters rating meta-tags and sorts descending`() {
        val logits = floatArrayOf(4.0f, 2.5f, 1.2f, -1.5f)
        val labels = listOf("general", "backlighting", "solo_portrait", "snow")

        val tags = LocalAiMathAndTiling.decodeWdVitLogits(
            outputs = logits,
            tagLabels = labels,
            threshold = 0.40f,
            topK = 10,
            outputsAreProbabilities = false
        )

        // "general" is a rating meta-tag and must be excluded; "snow" is below threshold
        assertEquals(2, tags.size)
        assertEquals("backlighting", tags[0].tag)
        assertEquals("solo portrait", tags[1].tag)
        assertTrue(tags[0].confidence > 0.90f)
        assertTrue(tags[1].confidence in 0.70f..0.85f)
    }

    @Test
    fun `PaddleOCR CTC greedy decoding collapses repeats and skips blank token 0`() {
        val charset = listOf("A", "B", "C")
        val numClasses = 4 // 0=blank, 1=A, 2=B, 3=C
        // Sequence: [A, A, blank, A, B, B, C] -> "AABC"
        val steps = listOf(1, 1, 0, 1, 2, 2, 3)
        val logits = FloatArray(steps.size * numClasses)
        steps.forEachIndexed { t, cls ->
            logits[t * numClasses + cls] = 0.92f
        }

        val (text, confidence) = LocalAiMathAndTiling.decodeCtcGreedyText(
            logits = logits,
            timeSteps = steps.size,
            numClasses = numClasses,
            charset = charset
        )

        assertEquals("AABC", text)
        assertEquals(0.92f, confidence, 0.001f)
    }

    @Test
    fun `halfToFloat decodes standard IEEE-754 FP16 values accurately`() {
        assertEquals(0.0f, LocalAiMathAndTiling.halfToFloat(0x0000), 1e-6f)
        assertEquals(1.0f, LocalAiMathAndTiling.halfToFloat(0x3C00), 1e-6f)
        assertEquals(-2.0f, LocalAiMathAndTiling.halfToFloat(0xC000), 1e-6f)
        assertEquals(0.5f, LocalAiMathAndTiling.halfToFloat(0x3800), 1e-6f)
    }

    @Test
    fun `sha256Hex matches known NIST vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            LocalAiMathAndTiling.sha256Hex("abc".toByteArray())
        )
    }

    // ---- merged from EmbeddingTableReaderTest ----


    @Test
    fun `float32 table larger than one chunk streams back identically`() {
        val values = FloatArray(40_000) { it * 0.25f - 100f }
        val bb = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { bb.putFloat(it) }
        val out = EmbeddingTableReader.read(ByteArrayInputStream(bb.array()), bb.capacity().toLong(), 200, 200)
        assertArrayEquals(values, out, 0f)
    }

    @Test
    fun `float16 table is widened to float32`() {
        // 0x3C00 = 1.0, 0xC000 = -2.0, 0x0000 = 0.0, 0x4000 = 2.0
        val halves = intArrayOf(0x3C00, 0xC000, 0x0000, 0x4000)
        val bb = ByteBuffer.allocate(halves.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        halves.forEach { bb.putShort(it.toShort()) }
        val out = EmbeddingTableReader.read(ByteArrayInputStream(bb.array()), bb.capacity().toLong(), 2, 2)
        assertArrayEquals(floatArrayOf(1f, -2f, 0f, 2f), out, 0f)
    }

    @Test
    fun `odd sized undersized file yields empty table`() {
        val out = EmbeddingTableReader.read(ByteArrayInputStream(ByteArray(7)), 7L, 10, 10)
        assertEquals(0, out.size)
    }

    @Test
    fun `truncated stream does not throw and returns zero padded tail`() {
        val bb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4) { bb.putFloat(it + 1f) }
        // Declared size claims 32 bytes but stream ends after 16.
        val out = EmbeddingTableReader.read(ByteArrayInputStream(bb.array()), 32L, 2, 4)
        assertEquals(8, out.size)
        assertEquals(4f, out[3], 0f)
        assertEquals(0f, out[7], 0f)
    }
}
