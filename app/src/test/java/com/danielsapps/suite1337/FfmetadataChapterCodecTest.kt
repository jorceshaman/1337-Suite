package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.studio.video.EditableMediaChapter
import com.danielsapps.suite1337.core.studio.video.FfmetadataChapterCodec
import com.danielsapps.suite1337.core.studio.video.ParsedFfmetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmetadataChapterCodecTest {

    @Test
    fun roundTripEscapesSpecialCharactersAndPreservesTimestamps() {
        val input = ParsedFfmetadata(
            globalTags = linkedMapOf("title" to "Book #1; Vol=2\\A"),
            chapters = listOf(
                EditableMediaChapter("Intro; Welcome=Home #1", 0L, 45_250L),
                EditableMediaChapter("Part 2\\Finale", 45_250L, 120_000L)
            )
        )
        val written = FfmetadataChapterCodec.write(input)
        assertTrue(written.startsWith(";FFMETADATA1"))

        val parsed = FfmetadataChapterCodec.parse(written)
        assertEquals("Book #1; Vol=2\\A", parsed.globalTags["title"])
        assertEquals(2, parsed.chapters.size)
        assertEquals("Intro; Welcome=Home #1", parsed.chapters[0].title)
        assertEquals(0L, parsed.chapters[0].startMs)
        assertEquals(45_250L, parsed.chapters[0].endMs)
        assertEquals("Part 2\\Finale", parsed.chapters[1].title)
        assertEquals(45_250L, parsed.chapters[1].startMs)
        assertEquals(120_000L, parsed.chapters[1].endMs)
    }

    @Test
    fun parsesNonMillisecondTimebaseAndBuildsLosslessCopyArgs() {
        val raw = """
            ;FFMETADATA1
            [CHAPTER]
            TIMEBASE=1/100
            START=150
            END=650
            title=Hook
        """.trimIndent()
        val parsed = FfmetadataChapterCodec.parse(raw)
        assertEquals(1, parsed.chapters.size)
        assertEquals(1_500L, parsed.chapters[0].startMs)
        assertEquals(6_500L, parsed.chapters[0].endMs)

        val args = FfmetadataChapterCodec.buildLosslessRemuxArgs("in.m4b", "meta.ffmeta", "out.m4b", "m4b")
        assertTrue(args.contains("-c"))
        assertTrue(args.contains("copy"))
        assertTrue(args.contains("+faststart"))
        assertTrue(args.contains("-map_chapters"))
    }
}
