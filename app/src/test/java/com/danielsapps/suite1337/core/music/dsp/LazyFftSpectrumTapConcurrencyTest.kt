package com.danielsapps.suite1337.core.music.dsp

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

class LazyFftSpectrumTapConcurrencyTest {

    private fun sinePcm(frames: Int): ByteBuffer {
        val buf = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * 1_000.0 * i / 44_100.0) * 30_000).toInt().toShort()
            buf.putShort(s)
            buf.putShort(s)
        }
        buf.flip()
        return buf
    }

    @Test
    fun `enabled tap publishes non-zero bars and disabled tap does no work`() {
        val tap = LazyFftSpectrumTap()
        tap.flush(44_100, 2, C.ENCODING_PCM_16BIT)
        val pcm = sinePcm(4_096)

        tap.handleBuffer(pcm.duplicate())
        assertEquals("a disabled tap must not publish", 0L, tap.visualizerFrame.value.sequence)

        tap.setEnabled(true)
        tap.handleBuffer(pcm.duplicate())
        assertTrue(tap.visualizerFrame.value.bars.any { it > 0f })
    }

    /**
     * The audio thread keeps delivering buffers while the UI thread hides the visualizer (stop / background / screen-off).
     * A frame that was mid-computation used to be published *after* `clearBars()`, leaving the visualizer frozen on
     * stale bars. Once `setEnabled(false)` returns, nothing more may be published and the bars must be zero.
     */
    @Test
    fun `no frame is published after setEnabled false returns while audio keeps flowing`() {
        val tap = LazyFftSpectrumTap()
        tap.flush(44_100, 2, C.ENCODING_PCM_16BIT)
        val pcm = sinePcm(2_048)
        val stop = AtomicBoolean(false)
        val feeder = Thread {
            val local = pcm.duplicate()
            while (!stop.get()) {
                local.rewind()
                tap.handleBuffer(local)
                Thread.onSpinWait()
            }
        }.apply { isDaemon = true; start() }

        try {
            repeat(400) { iteration ->
                tap.setEnabled(true)
                val startSeq = tap.visualizerFrame.value.sequence
                val deadline = System.nanoTime() + 2_000_000_000L
                while (tap.visualizerFrame.value.sequence == startSeq && System.nanoTime() < deadline) {
                    Thread.onSpinWait()
                }
                tap.setEnabled(false)

                val seqAfterDisable = tap.visualizerFrame.value.sequence
                Thread.sleep(1)
                val frame = tap.visualizerFrame.value
                assertEquals("iteration $iteration: frame published after disable", seqAfterDisable, frame.sequence)
                assertTrue("iteration $iteration: stale bars left on screen", frame.bars.all { it == 0f })
                assertTrue("iteration $iteration: stale 16-bar spectrum", tap.spectrum.value.all { it == 0f })
            }
        } finally {
            stop.set(true)
            feeder.join(2_000)
        }
    }
}
