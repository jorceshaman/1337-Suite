package com.danielsapps.suite1337.core.ai.enhancer

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ExtendedExifMetadataCodecTest {

    @Test
    fun `jpeg ICC profile injection and extraction round-trips cleanly`() {
        val dir = java.nio.file.Files.createTempDirectory("icc_jpg_test_").toFile()
        try {
            val jpgFile = File(dir, "sample.jpg")
            // Minimal JPEG: SOI (FF D8) + SOF0 dummy segment + SOS (FF DA) + EOI (FF D9)
            jpgFile.writeBytes(
                byteArrayOf(
                    0xFF.toByte(), 0xD8.toByte(),
                    0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00,
                    0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02,
                    0xFF.toByte(), 0xD9.toByte()
                )
            )
            assertNull(ExtendedExifMetadataCodec.extractIccProfileBytes(jpgFile.readBytes()))

            val fakeIcc = ByteArray(128) { i -> (i * 7 + 3).toByte() }
            ExtendedExifMetadataCodec.injectIccProfileIfMissing(jpgFile, EnhancerOutputFormat.JPEG, fakeIcc)

            val extracted = ExtendedExifMetadataCodec.extractIccProfileBytes(jpgFile.readBytes())
            assertNotNull(extracted)
            assertArrayEquals(fakeIcc, extracted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `png iCCP chunk injection via StreamedPngEncoder and codec round-trips cleanly`() {
        val dir = java.nio.file.Files.createTempDirectory("icc_png_test_").toFile()
        try {
            val raster = InMemoryPixelRaster(4, 4)
            val row = IntArray(4) { 0xFF336699.toInt() }
            for (y in 0 until 4) raster.writeRow(y, row)

            val fakeIcc = ByteArray(96) { i -> ((i * 11) xor 0x5A).toByte() }
            val pngFromStream = File(dir, "with_icc_stream.png")
            StreamedPngEncoder.encode(raster, pngFromStream, iccProfileBytes = fakeIcc)
            val extractedFromStream = ExtendedExifMetadataCodec.extractIccProfileBytes(pngFromStream.readBytes())
            assertNotNull(extractedFromStream)
            assertArrayEquals(fakeIcc, extractedFromStream)

            val pngPlain = File(dir, "plain.png")
            StreamedPngEncoder.encode(raster, pngPlain, iccProfileBytes = null)
            assertNull(ExtendedExifMetadataCodec.extractIccProfileBytes(pngPlain.readBytes()))
            ExtendedExifMetadataCodec.injectIccProfileIfMissing(pngPlain, EnhancerOutputFormat.PNG, fakeIcc)
            val extractedAfterInject = ExtendedExifMetadataCodec.extractIccProfileBytes(pngPlain.readBytes())
            assertNotNull(extractedAfterInject)
            assertArrayEquals(fakeIcc, extractedAfterInject)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `webp VP8X ICCP chunk injection and extraction round-trips cleanly`() {
        val dir = java.nio.file.Files.createTempDirectory("icc_webp_test_").toFile()
        try {
            val webpFile = File(dir, "sample.webp")
            // Minimal RIFF....WEBP + VP8X (10-byte payload) + VP8  (4-byte dummy payload)
            val payloadSize = 4 + (8 + 10) + (8 + 4)
            val bos = ByteArrayOutputStream()
            bos.write("RIFF".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payloadSize).array())
            bos.write("WEBP".toByteArray(Charsets.US_ASCII))
            bos.write("VP8X".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(10).array())
            bos.write(ByteArray(10)) // flags + canvas dims
            bos.write("VP8 ".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array())
            bos.write(ByteArray(4))
            webpFile.writeBytes(bos.toByteArray())

            assertNull(ExtendedExifMetadataCodec.extractIccProfileBytes(webpFile.readBytes()))

            val fakeIcc = ByteArray(63) { i -> (i + 17).toByte() } // odd size tests RIFF even padding
            ExtendedExifMetadataCodec.injectIccProfileIfMissing(webpFile, EnhancerOutputFormat.WEBP, fakeIcc)

            val resultBytes = webpFile.readBytes()
            // Verify VP8X ICC bit (0x20) is set
            assertEquals(0x20, resultBytes[20].toInt() and 0x20)
            val extracted = ExtendedExifMetadataCodec.extractIccProfileBytes(resultBytes)
            assertNotNull(extracted)
            assertArrayEquals(fakeIcc, extracted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `streaming webp injection keeps payload tail, RIFF size and leaves no temp file`() {
        val dir = java.nio.file.Files.createTempDirectory("icc_webp_stream_").toFile()
        try {
            val tail = ByteArray(300_000) { (it * 31).toByte() }
            val bos = ByteArrayOutputStream()
            bos.write("RIFF".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + 18 + 8 + tail.size).array())
            bos.write("WEBPVP8X".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(10).array())
            bos.write(ByteArray(10))
            bos.write("VP8 ".toByteArray(Charsets.US_ASCII))
            bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(tail.size).array())
            bos.write(tail)
            val webp = File(dir, "big.webp").apply { writeBytes(bos.toByteArray()) }

            val icc = ByteArray(41) { (it + 5).toByte() }
            ExtendedExifMetadataCodec.injectIccProfileIfMissing(webp, EnhancerOutputFormat.WEBP, icc)

            val result = webp.readBytes()
            val riffSize = ByteBuffer.wrap(result, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
            assertEquals(result.size - 8L, riffSize)
            assertArrayEquals(tail, result.copyOfRange(result.size - tail.size, result.size))
            assertArrayEquals(icc, ExtendedExifMetadataCodec.extractIccProfileBytes(result))
            assertFalse(File(dir, "big.webp.icc.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `jpeg injection preserves every byte after SOI`() {
        val dir = java.nio.file.Files.createTempDirectory("icc_jpg_tail_").toFile()
        try {
            val body = ByteArray(200_000) { (it % 251).toByte() }
            val jpg = File(dir, "tail.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + body) }
            val icc = ByteArray(70_000) { (it xor 0x33).toByte() } // spans two APP2 segments
            ExtendedExifMetadataCodec.injectIccProfileIfMissing(jpg, EnhancerOutputFormat.JPEG, icc)
            val result = jpg.readBytes()
            assertArrayEquals(body, result.copyOfRange(result.size - body.size, result.size))
            assertArrayEquals(icc, ExtendedExifMetadataCodec.extractIccProfileBytes(result))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `extractIccProfile never reads past the scan limit`() {
        val jpegHead = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2)
        var served = 0L
        val endless = object : java.io.InputStream() {
            override fun read(): Int {
                served++
                return if (served <= jpegHead.size) jpegHead[(served - 1).toInt()].toInt() and 0xFF else 0
            }
        }
        assertNull(ExtendedExifMetadataCodec.extractIccProfile(endless, limit = 4096))
        assertTrue("served=$served", served <= 4096 + 16 * 1024)
    }

    @Test
    fun `png iCCP decompression bomb is rejected`() {
        val bomb = ByteArrayOutputStream().also { raw ->
            java.util.zip.DeflaterOutputStream(raw).use { it.write(ByteArray(40 * 1024 * 1024)) }
        }.toByteArray()
        val payload = ByteArrayOutputStream().apply {
            write("p".toByteArray()); write(0); write(0); write(bomb)
        }.toByteArray()
        val type = "iCCP".toByteArray(Charsets.US_ASCII)
        val crc = java.util.zip.CRC32().apply { update(type); update(payload) }.value.toInt()
        val png = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(ByteArray(25)) // IHDR placeholder (not parsed by the extractor)
            write(ByteBuffer.allocate(4).putInt(payload.size).array())
            write(type); write(payload)
            write(ByteBuffer.allocate(4).putInt(crc).array())
        }.toByteArray()
        assertNull(ExtendedExifMetadataCodec.extractIccProfileBytes(png))
    }

    @Test
    fun `extended EXIF and GPS tag lists remain disjoint for privacy toggle`() {
        val ext = ExtendedExifMetadataCodec.EXTENDED_EXIF_TAGS.toSet()
        val gps = ExtendedExifMetadataCodec.GPS_EXIF_TAGS.toSet()

        assertTrue(ExifInterface.TAG_DATETIME_ORIGINAL in ext)
        assertTrue(ExifInterface.TAG_MODEL in ext)
        assertTrue(ExifInterface.TAG_LENS_MODEL in ext)
        assertTrue(ExifInterface.TAG_F_NUMBER in ext)
        assertTrue(ExifInterface.TAG_ISO_SPEED_RATINGS in ext)
        assertTrue(ExifInterface.TAG_ARTIST in ext)
        assertTrue(ExifInterface.TAG_COPYRIGHT in ext)
        assertTrue(ExifInterface.TAG_COLOR_SPACE in ext)

        assertTrue(ExifInterface.TAG_GPS_LATITUDE in gps)
        assertTrue(ExifInterface.TAG_GPS_LONGITUDE in gps)
        // Extended EXIF set must never leak GPS tags when GPS toggle is OFF
        assertTrue(ext.intersect(gps).isEmpty())
        assertFalse(ExifInterface.TAG_ORIENTATION in ext)
    }
}
