package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.media.MotionPhotoExtractor
import com.danielsapps.suite1337.core.media.MotionPhotoMuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MotionPhotoMuxerAndSliceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun muxAndProbeRoundTripGoogleMicroVideoOffset() {
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00,
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x00, 0x00
        ) + ByteArray(2048) { (it and 0x7F).toByte() } + byteArrayOf(
            0xFF.toByte(), 0xD9.toByte()
        )
        val mp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        ) + ByteArray(2048) { (it % 251).toByte() }

        val muxed = MotionPhotoMuxer.injectXmpAndMux(jpeg, mp4, presentationTimestampUs = 500_000L)
        val f = File(tempFolder.root, "motion_roundtrip.jpg").apply { writeBytes(muxed) }

        val probe = MotionPhotoExtractor.probeFile(f)
        assertTrue("Expected muxed JPEG to be detected as Motion Photo", probe.isMotionPhoto)
        assertEquals(mp4.size.toLong(), probe.videoLengthBytes)
        assertEquals(muxed.size.toLong() - mp4.size.toLong(), probe.videoOffsetBytes)

        val sliced = muxed.copyOfRange(probe.videoOffsetBytes.toInt(), muxed.size)
        assertArrayEquals(mp4, sliced)
    }
}
