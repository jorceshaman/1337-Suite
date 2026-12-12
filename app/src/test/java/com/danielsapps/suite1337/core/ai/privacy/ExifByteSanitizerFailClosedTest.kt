package com.danielsapps.suite1337.core.ai.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * A privacy filter must fail closed: bytes it cannot parse are dropped, never forwarded.
 * Each fixture hides a GPS marker after a deliberately corrupt length field.
 */
class ExifByteSanitizerFailClosedTest {

    private val leak = "GPS-LEAK-48.8584N-2.2945E"

    private fun contains(bytes: ByteArray, text: String) =
        String(bytes, StandardCharsets.ISO_8859_1).contains(text)

    private fun jpegWithBadSegmentLengthThenExif(): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // APP0 whose declared length (0xFFFF) runs past the end of the file.
        write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        write("JFIF".toByteArray())
        // The attacker's / camera's EXIF APP1 that must never leave the device.
        write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x00, 0x20))
        write(("Exif\u0000\u0000$leak").toByteArray(StandardCharsets.ISO_8859_1))
        write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    }.toByteArray()

    @Test
    fun `jpeg with a corrupt segment length drops the unparseable tail instead of forwarding it`() {
        val result = ExifByteSanitizer.stripMetadataInMemory(jpegWithBadSegmentLengthThenExif(), "image/jpeg")
        assertFalse("GPS marker leaked through a corrupt-length fallback", contains(result.bytes, leak))
        assertEquals("JPEG", result.containerFormat)
        // Still a well-formed JPEG envelope: SOI first, EOI last.
        assertEquals(0xFF, result.bytes.first().toInt() and 0xFF)
        assertEquals(0xD8, result.bytes[1].toInt() and 0xFF)
        assertEquals(0xD9, result.bytes.last().toInt() and 0xFF)
    }

    @Test
    fun `well formed jpeg still has exif stripped and image segments kept`() {
        val jpeg = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte()))
            val exif = "Exif\u0000\u0000$leak".toByteArray(StandardCharsets.ISO_8859_1)
            write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x00, (exif.size + 2).toByte()))
            write(exif)
            write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x11, 0x22, 0x33))
            write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        }.toByteArray()
        val result = ExifByteSanitizer.stripMetadataInMemory(jpeg, "image/jpeg")
        assertFalse(contains(result.bytes, leak))
        assertTrue(contains(result.bytes, "JFIF"))
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun `png chunk with an impossible length does not forward trailing text chunks`() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        // IHDR (13 bytes of data) + dummy CRC
        out.write(byteArrayOf(0, 0, 0, 13)); out.write("IHDR".toByteArray()); out.write(ByteArray(13)); out.write(ByteArray(4))
        // A chunk claiming 0x7FFFFFF0 bytes, followed by what is really a tEXt chunk holding the GPS marker.
        out.write(byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xF0.toByte())); out.write("zzzz".toByteArray())
        out.write(byteArrayOf(0, 0, 0, 30)); out.write("tEXt".toByteArray()); out.write("Comment\u0000$leak".toByteArray()); out.write(ByteArray(4))

        val result = ExifByteSanitizer.stripMetadataInMemory(out.toByteArray(), "image/png")
        assertFalse("GPS marker leaked through a corrupt PNG chunk length", contains(result.bytes, leak))
        assertTrue("output must still be terminated by IEND", contains(result.bytes, "IEND"))
    }

    @Test
    fun `webp with a lying chunk size does not forward the unparsed tail`() {
        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray())
        // VP8X (10 bytes) with the EXIF flag set
        body.write("VP8X".toByteArray()); body.write(byteArrayOf(10, 0, 0, 0)); body.write(byteArrayOf(0x08, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        // EXIF chunk that claims far more bytes than exist, so a "copy the rest" fallback would forward it
        body.write("EXIF".toByteArray()); body.write(byteArrayOf(0x00, 0x10, 0x00, 0x00)); body.write(leak.toByteArray())
        val payload = body.toByteArray()
        val file = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray())
            write(byteArrayOf(payload.size.toByte(), 0, 0, 0))
            write(payload)
        }.toByteArray()

        val result = ExifByteSanitizer.stripMetadataInMemory(file, "image/webp")
        assertFalse("GPS marker leaked through a lying WebP chunk size", contains(result.bytes, leak))
        assertTrue(result.removedSegments >= 1)
    }
}
