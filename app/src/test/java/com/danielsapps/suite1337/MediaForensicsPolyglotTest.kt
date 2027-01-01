package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.media.EofPolyglotScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaForensicsPolyglotTest {

    private fun minimalJpeg(trailing: ByteArray = ByteArray(0)): ByteArray {
        val base = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), // SOI
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00, // APP0 len=4
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x00, 0x00, // SOS len=4
            0x12, 0x34, // entropy bytes
            0xFF.toByte(), 0xD9.toByte() // EOI
        )
        return base + trailing
    }

    private fun minimalPng(trailing: ByteArray = ByteArray(0)): ByteArray {
        val base = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x00, // length 0
            'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(),
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
        )
        return base + trailing
    }

    @Test
    fun detectsCleanJpegAndPngWithoutTrailingBytes() {
        val jpgReport = EofPolyglotScanner.detectEofPolyglot(minimalJpeg(), "jpg")
        assertEquals("JPEG", jpgReport.containerFormat)
        assertEquals(0L, jpgReport.trailingByteCount)
        assertFalse(jpgReport.isSuspiciousPolyglot)

        val pngReport = EofPolyglotScanner.detectEofPolyglot(minimalPng(), "png")
        assertEquals("PNG", pngReport.containerFormat)
        assertEquals(0L, pngReport.trailingByteCount)
        assertFalse(pngReport.isSuspiciousPolyglot)
    }

    @Test
    fun flagsTrailingZipAndPdfPayloadsAndMarksMotionPhotoMp4Benign() {
        val zipPayload = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64)
        val jpgZip = EofPolyglotScanner.detectEofPolyglot(minimalJpeg(zipPayload), "jpg")
        assertTrue(jpgZip.isSuspiciousPolyglot)
        assertFalse(jpgZip.isBenignMotionPhoto)
        assertEquals(zipPayload.size.toLong(), jpgZip.trailingByteCount)

        val pdfPayload = "%PDF-1.7\n".toByteArray() + ByteArray(48)
        val pngPdf = EofPolyglotScanner.detectEofPolyglot(minimalPng(pdfPayload), "png")
        assertTrue(pngPdf.isSuspiciousPolyglot)
        assertEquals(pdfPayload.size.toLong(), pngPdf.trailingByteCount)

        val mp4Payload = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) + ByteArray(32)
        val jpgMotion = EofPolyglotScanner.detectEofPolyglot(minimalJpeg(mp4Payload), "jpg")
        assertTrue(jpgMotion.isBenignMotionPhoto)
        assertFalse(jpgMotion.isSuspiciousPolyglot)
    }
}
