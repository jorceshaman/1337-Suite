package com.danielsapps.suite1337.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaMagicSnifferTest {

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun sniffsCommonAndExoticImageFormats() {
        val jpeg = MediaMagicSniffer.sniffBytes(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10))
        assertEquals("jpg", jpeg.detectedExtension)
        assertTrue(jpeg.isImage)

        val png = MediaMagicSniffer.sniffBytes(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        assertEquals("png", png.detectedExtension)
        assertTrue(png.isImage)

        val gif = MediaMagicSniffer.sniffBytes("GIF89a\u0001\u0000".toByteArray(Charsets.US_ASCII))
        assertEquals("gif", gif.detectedExtension)

        val webp = MediaMagicSniffer.sniffBytes("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII))
        assertEquals("webp", webp.detectedExtension)
        assertTrue(webp.isImage)

        val jxlNaked = MediaMagicSniffer.sniffBytes(bytes(0xFF, 0x0A, 0x00, 0x00))
        assertEquals("jxl", jxlNaked.detectedExtension)

        val jxlBox = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87, 0x0A)
        )
        assertEquals("jxl", jxlBox.detectedExtension)

        val tiffLe = MediaMagicSniffer.sniffBytes(bytes(0x49, 0x49, 0x2A, 0x00))
        val tiffBe = MediaMagicSniffer.sniffBytes(bytes(0x4D, 0x4D, 0x00, 0x2A))
        assertEquals("tiff", tiffLe.detectedExtension)
        assertEquals("tiff", tiffBe.detectedExtension)

        val psd = MediaMagicSniffer.sniffBytes("8BPS\u0000\u0001".toByteArray(Charsets.US_ASCII))
        assertEquals("psd", psd.detectedExtension)

        val qoi = MediaMagicSniffer.sniffBytes("qoif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        assertEquals("qoi", qoi.detectedExtension)

        val bmp = MediaMagicSniffer.sniffBytes(bytes(0x42, 0x4D, 0x36, 0x00))
        assertEquals("bmp", bmp.detectedExtension)

        val heic = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x68, 0x65, 0x69, 0x63)
        )
        assertEquals("heic", heic.detectedExtension)
        assertTrue(heic.isImage)

        val avif = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x1C, 0x66, 0x74, 0x79, 0x70, 0x61, 0x76, 0x69, 0x66)
        )
        assertEquals("avif", avif.detectedExtension)
        assertTrue(avif.isImage)
    }

    @Test
    fun sniffsVideoAndAudioContainers() {
        val mp4 = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x20, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)
        )
        assertEquals("mp4", mp4.detectedExtension)
        assertTrue(mp4.isVideo)

        val mov = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x14, 0x66, 0x74, 0x79, 0x70, 0x71, 0x74, 0x20, 0x20)
        )
        assertEquals("mov", mov.detectedExtension)
        assertTrue(mov.isVideo)

        val m4a = MediaMagicSniffer.sniffBytes(
            bytes(0x00, 0x00, 0x00, 0x20, 0x66, 0x74, 0x79, 0x70, 0x4D, 0x34, 0x41, 0x20)
        )
        assertEquals("m4a", m4a.detectedExtension)
        assertTrue(m4a.isAudio)

        val avi = MediaMagicSniffer.sniffBytes("RIFF\u0000\u0000\u0000\u0000AVI ".toByteArray(Charsets.US_ASCII))
        assertEquals("avi", avi.detectedExtension)
        assertTrue(avi.isVideo)

        val wav = MediaMagicSniffer.sniffBytes("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(Charsets.US_ASCII))
        assertEquals("wav", wav.detectedExtension)
        assertTrue(wav.isAudio)

        val mkv = MediaMagicSniffer.sniffBytes(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81))
        assertEquals("mkv", mkv.detectedExtension)

        val webmHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + "webm".toByteArray(Charsets.US_ASCII)
        assertEquals("webm", MediaMagicSniffer.sniffBytes(webmHeader).detectedExtension)

        val flac = MediaMagicSniffer.sniffBytes("fLaC\u0000\u0000".toByteArray(Charsets.US_ASCII))
        assertEquals("flac", flac.detectedExtension)
        assertTrue(flac.isAudio)

        val ogg = MediaMagicSniffer.sniffBytes("OggS\u0000\u0002".toByteArray(Charsets.US_ASCII))
        assertEquals("ogg", ogg.detectedExtension)

        val mp3Id3 = MediaMagicSniffer.sniffBytes("ID3\u0003\u0000".toByteArray(Charsets.US_ASCII))
        val mp3Sync = MediaMagicSniffer.sniffBytes(bytes(0xFF, 0xFB, 0x90, 0x00))
        assertEquals("mp3", mp3Id3.detectedExtension)
        assertEquals("mp3", mp3Sync.detectedExtension)
    }

    @Test
    fun handlesTruncatedAndUnknownHeadersAndExtensionCompatibility() {
        val truncated = MediaMagicSniffer.sniffBytes(bytes(0xFF, 0xD8))
        assertNull(truncated.detectedExtension)

        val unknown = MediaMagicSniffer.sniffBytes(bytes(0x11, 0x22, 0x33, 0x44, 0x55))
        assertNull(unknown.detectedExtension)

        assertTrue(MediaMagicSniffer.extensionsCompatible("jpeg", "jpg"))
        assertTrue(MediaMagicSniffer.extensionsCompatible("dng", "tiff"))
        assertTrue(MediaMagicSniffer.extensionsCompatible("mov", "mp4"))
        assertFalse(MediaMagicSniffer.extensionsCompatible("jpg", "png"))
        assertFalse(MediaMagicSniffer.extensionsCompatible("mp4", "mkv"))
    }
}
