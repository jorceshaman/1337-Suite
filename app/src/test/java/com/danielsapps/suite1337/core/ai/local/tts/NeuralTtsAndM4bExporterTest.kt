package com.danielsapps.suite1337.core.ai.local.tts

import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NeuralTtsAndM4bExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sentence chunker bounds huge unpunctuated text strictly to 510 inner tokens`() {
        val hugeUnpunctuated = (1..400).joinToString(" ") { "word$it" }
        val chunks = NeuralTtsTextChunkerAndPhonemizer.chunkParagraphs(listOf(hugeUnpunctuated))
        assertTrue("Expected multiple chunks for long unpunctuated paragraph", chunks.size > 1)
        for (chunk in chunks) {
            assertTrue(
                "Chunk ${chunk.sentenceIndex} exceeded 510 inner IPA tokens: ${chunk.ipaPhonemes.length}",
                chunk.ipaPhonemes.length <= NeuralTtsTextChunkerAndPhonemizer.MAX_KOKORO_INNER_TOKENS
            )
            assertTrue(chunk.text.isNotBlank())
        }
    }

    @Test
    fun `Kokoro and Piper tokenizer JSON codecs parse cleanly on pure JVM`() {
        val kokoroJson = """
            {"model":{"vocab":{"$":0,"h":1,"ə":2,"l":3,"o":4,"ʊ":5," ":6}}}
        """.trimIndent()
        val kokoroTok = KokoroTokenizerConfig.fromJsonString(kokoroJson)
        val inner = kokoroTok.encodeInnerIds("həloʊ")
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), inner.toList())
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L, 5L, 0L), kokoroTok.wrapWithBosEos(inner).toList())

        val piperJson = """
            {
              "audio":{"sample_rate":22050},
              "inference":{"noise_scale":0.667,"length_scale":1.0,"noise_w":0.8},
              "phoneme_id_map":{"_":[0],"^":[1],"$":[2],"h":[10],"i":[11]}
            }
        """.trimIndent()
        val piperTok = PiperTokenizerConfig.fromJsonString(piperJson)
        assertEquals(22_050, piperTok.sampleRateHz)
        assertEquals(listOf(1L, 0L, 10L, 0L, 11L, 0L, 2L), piperTok.encodePiperIds("hi").toList())
    }

    @Test
    fun `KokoroVoicePackReader resolves exact byte offsets and reads little-endian float32 vectors across 6x510x256`() {
        assertEquals(522_240L, KokoroVoicePackReader.VOICE_SLICE_BYTES)
        assertEquals(3_133_440L, KokoroVoicePackReader.EXPECTED_TOTAL_BYTES)
        assertEquals(0L, KokoroVoicePackReader.computeVoiceSliceByteOffset(0, 1))
        assertEquals(509L * 1024L, KokoroVoicePackReader.computeVoiceSliceByteOffset(0, 510))
        assertEquals(5L * 522_240L + 509L * 1024L, KokoroVoicePackReader.computeVoiceSliceByteOffset(5, 510))

        val packFile = File(tempFolder.root, "kokoro_v1_voices_6pack.bin")
        RandomAccessFile(packFile, "rw").use { raf ->
            raf.setLength(KokoroVoicePackReader.EXPECTED_TOTAL_BYTES)
            // Write distinct sentinel vectors at voice 0 len 1, voice 3 len 42, voice 5 len 510
            listOf(Triple(0, 1, 1.25f), Triple(3, 42, -3.5f), Triple(5, 510, 9.75f)).forEach { (v, len, seed) ->
                val bb = ByteBuffer.allocate(KokoroVoicePackReader.ROW_BYTES.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                for (d in 0 until KokoroVoicePackReader.STYLE_DIM) {
                    bb.putFloat(seed + d * 0.001f)
                }
                raf.seek(KokoroVoicePackReader.computeVoiceSliceByteOffset(v, len))
                raf.write(bb.array())
            }
        }

        val v0 = KokoroVoicePackReader.readStyleVector(packFile, 0, 1)
        val v3 = KokoroVoicePackReader.readStyleVector(packFile, 3, 42)
        val v5 = KokoroVoicePackReader.readStyleVector(packFile, 5, 510)
        assertEquals(1.25f, v0[0], 0.0001f)
        assertEquals(1.25f + 255 * 0.001f, v0[255], 0.0001f)
        assertEquals(-3.5f, v3[0], 0.0001f)
        assertEquals(9.75f, v5[0], 0.0001f)
    }

    @Test
    fun `FFMETADATA1, SRT, SMIL builders and DOC_NEURAL_M4B registry integration work accurately`() {
        val chapters = FfmetadataAndSidecarBuilder.accumulateChapterSpans(
            listOf("Part 1; Intro=Start" to 12_500L, "Part 2 #Next\\End" to 30_000L)
        )
        assertEquals(0L, chapters[0].startMs)
        assertEquals(12_500L, chapters[0].endMs)
        assertEquals(12_500L, chapters[1].startMs)
        assertEquals(42_500L, chapters[1].endMs)

        val ffmeta = FfmetadataAndSidecarBuilder.buildFfmetadata("Book=1;Test", chapters)
        assertTrue(ffmeta.startsWith(";FFMETADATA1"))
        assertTrue(ffmeta.contains("title=Book\\=1\\;Test"))
        assertTrue(ffmeta.contains("START=12500"))
        assertTrue(ffmeta.contains("END=42500"))
        assertTrue(ffmeta.contains("title=Part 1\\; Intro\\=Start"))
        assertTrue(ffmeta.contains("title=Part 2 \\#Next\\\\End"))

        val captions = listOf(
            TimedCaptionSpan(1, "Hello <world> & friends.", 0L, 1_500L, "book.m4b"),
            TimedCaptionSpan(2, "Second line.", 1_500L, 4_250L, "book.m4b")
        )
        val srt = FfmetadataAndSidecarBuilder.buildSrt(captions)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:01,500"))
        assertTrue(srt.contains("00:00:01,500 --> 00:00:04,250"))

        val smil = FfmetadataAndSidecarBuilder.buildSmil("Book", "book.m4b", captions)
        assertTrue(smil.contains("Hello &lt;world&gt; &amp; friends."))
        assertTrue(smil.contains("""clipBegin="1.500s" clipEnd="4.250s""""))

        val epubRef = ConversionSourceRef(
            uriString = "file:///books/novel.epub",
            displayName = "novel.epub",
            mimeType = "application/epub+zip"
        )
        val targets = FormatConversionRegistry.resolveTargets(listOf(epubRef), AppSettings(showAllFeatures = true))
        assertTrue(targets.any { it.id == FormatConversionRegistry.DOC_NEURAL_M4B })
    }
}
