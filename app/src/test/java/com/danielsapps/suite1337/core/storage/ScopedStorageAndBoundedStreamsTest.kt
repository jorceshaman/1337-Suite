package com.danielsapps.suite1337.core.storage

import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Export destination routing plus bounded-stream guards (merged to cut per-class fork overhead). */
class ScopedStorageAndBoundedStreamsTest {

    private fun fixedTimestampMs(): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(2026, Calendar.APRIL, 15, 14, 30, 5)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    @Test
    fun `defaultRelativePathForMime routes photos videos and gifs to DCIM and audio to Music`() {
        assertEquals("DCIM/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("video/mp4"))
        assertEquals("DCIM/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("image/jpeg"))
        assertEquals("DCIM/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("image/gif"))
        assertEquals("DCIM/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("image/webp"))
        assertEquals("Music/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("audio/mpeg"))
        assertEquals("Music/1337 Suite", ExportDestinationManager.defaultRelativePathForMime("audio/flac"))
    }

    @Test
    fun `renderFilenameStem expands default and all custom tokens cleanly`() {
        val now = fixedTimestampMs()
        val ctx = ExportFilenameContext(
            originalName = "VID_20260415.mp4",
            resolution = "1080p",
            codec = "HEVC",
            tool = "trim",
            nowMs = now
        )

        assertEquals(
            "VID_20260415_edited",
            ExportDestinationManager.renderFilenameStem(AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE, ctx)
        )

        val fullTemplate = "{original}_{date}_{time}_{resolution}_{codec}_{tool}"
        assertEquals(
            "VID_20260415_20260415_143005_1080p_HEVC_trim",
            ExportDestinationManager.renderFilenameStem(fullTemplate, ctx)
        )

        // Missing optional tokens should collapse repeated separators cleanly
        val sparseCtx = ExportFilenameContext(
            originalName = "holiday/clip:1?.mp4",
            resolution = null,
            codec = "",
            tool = "convert",
            nowMs = now
        )
        val rendered = ExportDestinationManager.renderFilenameStem("{original}_{resolution}_{codec}_{tool}", sparseCtx)
        assertEquals("holiday_clip_1_convert", rendered)
    }

    @Test
    fun `resolveCollision handles auto increment and append timestamp rules`() {
        val now = fixedTimestampMs()
        val existing = setOf("clip_edited.mp4", "CLIP_EDITED_1.MP4")

        // No collision returns original
        assertEquals(
            "other_edited.mp4",
            ExportDestinationManager.resolveCollision(
                baseStem = "other_edited",
                extension = "mp4",
                collisionRule = ExportCollisionRule.AUTO_INCREMENT,
                existingNames = existing,
                nowMs = now
            )
        )

        // Auto-increment skips existing _1 (case-insensitive) and produces _2
        assertEquals(
            "clip_edited_2.mp4",
            ExportDestinationManager.resolveCollision(
                baseStem = "clip_edited",
                extension = "mp4",
                collisionRule = ExportCollisionRule.AUTO_INCREMENT,
                existingNames = existing,
                nowMs = now
            )
        )

        // Append timestamp appends _yyyyMMdd_HHmmss
        val stamped = ExportDestinationManager.resolveCollision(
            baseStem = "clip_edited",
            extension = "mp4",
            collisionRule = ExportCollisionRule.APPEND_TIMESTAMP,
            existingNames = existing,
            nowMs = now
        )
        assertTrue("Expected timestamped filename, got $stamped", stamped.startsWith("clip_edited_20260415_143005"))
        assertTrue(stamped.endsWith(".mp4"))
    }

    @Test
    fun `renderFilenameStem avoids double _edited suffix when input already ends with _edited`() {
        val now = fixedTimestampMs()
        val ctx = ExportFilenameContext(
            originalName = "VID_20260415_edited.mp4",
            nowMs = now
        )
        assertEquals(
            "VID_20260415_edited",
            ExportDestinationManager.renderFilenameStem(AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE, ctx)
        )
    }

    @Test
    fun `normalizeRelativePath cleans slashes and rejects blanks`() {
        assertEquals("Download/Telegram", ExportDestinationManager.normalizeRelativePath("\\Download\\Telegram/"))
        assertEquals(null, ExportDestinationManager.normalizeRelativePath("   "))
        assertEquals(null, ExportDestinationManager.normalizeRelativePath("///"))
    }

    // ---- merged from BoundedStreamsTest ----


    @Test
    fun `readPrefix stops at the limit without draining the source`() {
        var served = 0L
        val endless = object : InputStream() {
            override fun read(): Int { served++; return 7 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 7); served += len; return len
            }
        }
        val out = BoundedStreams.readPrefix(endless, 40_000)
        assertEquals(40_000, out.size)
        assertEquals(40_000L, served)
    }

    @Test
    fun `readPrefix returns everything for short streams`() {
        val src = ByteArray(1234) { it.toByte() }
        assertArrayEquals(src, BoundedStreams.readPrefix(ByteArrayInputStream(src), 10_000))
    }

    @Test
    fun `readOrThrow accepts exactly the limit and rejects one byte more`() {
        assertEquals(100, BoundedStreams.readOrThrow(ByteArrayInputStream(ByteArray(100)), 100L) { IOException("x") }.size)
        assertThrows(IOException::class.java) {
            BoundedStreams.readOrThrow(ByteArrayInputStream(ByteArray(101)), 100L) { IOException("too big") }
        }
    }
}
