package com.danielsapps.suite1337.core.remote.transfer

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferProgressTelemetryAndThrottleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `emaSpeedPermillePercentEtaAnd500msThrottleWithImmediate100PercentFlush`() {
        var nowMs = 0L
        val totalBytes = 10L * 1024L * 1024L // 10 MiB
        val tracker = TransferTelemetryTracker(
            sessionId = "s1",
            kind = TransferOperationKind.COPY,
            initialFileName = "movie.mkv",
            totalItems = 4,
            totalBytes = totalBytes,
            elapsedClockMs = { nowMs },
            throttleIntervalMs = 500L,
            emaAlpha = 0.35
        )

        // Initial emission at t=0
        val e0 = tracker.onUpdate(bytesTransferred = 0L, forceFlush = true)
        assertNotNull(e0)
        assertEquals(0, e0!!.progressPermille)
        assertEquals(0, e0.progressPercent)

        // Intermediate ticks at 100ms & 250ms MUST be throttled (suppressed).
        nowMs = 100L
        assertNull(tracker.onUpdate(bytesTransferred = 512L * 1024L))
        nowMs = 250L
        assertNull(tracker.onUpdate(bytesTransferred = 1024L * 1024L))

        // At 500ms -> emits! 2 MiB transferred in 500ms => EMA smoothed MB/s and positive ETA.
        nowMs = 500L
        val e500 = tracker.onUpdate(bytesTransferred = 2L * 1024L * 1024L)
        assertNotNull(e500)
        assertEquals(200, e500!!.progressPermille)
        assertEquals(20, e500.progressPercent)
        assertTrue("Expected MB/s format, got ${e500.formattedSpeed}", e500.formattedSpeed.endsWith("MB/s"))
        assertTrue("Expected positive ETA, got ${e500.etaSeconds}", (e500.etaSeconds ?: 0L) > 0L)
        assertTrue("Expected '~...s left', got '${e500.formattedEta}'", e500.formattedEta.contains("left"))

        // At 750ms -> throttled unless file boundary.
        nowMs = 750L
        assertNull(tracker.onUpdate(bytesTransferred = 4L * 1024L * 1024L))
        val eBoundary = tracker.onUpdate(
            bytesTransferred = 4L * 1024L * 1024L,
            currentFileName = "part2.mkv",
            currentItemIndex = 2,
            isFileBoundary = true
        )
        assertNotNull(eBoundary)
        assertEquals(400, eBoundary!!.progressPermille)
        assertEquals("part2.mkv", eBoundary.currentFileName)
        assertEquals(2, eBoundary.currentItemIndex)

        // Next regular tick at 1000ms (< 500ms after 750ms) is throttled; at 1250ms it emits.
        nowMs = 1000L
        assertNull(tracker.onUpdate(bytesTransferred = 6L * 1024L * 1024L))
        nowMs = 1250L
        val e1250 = tracker.onUpdate(bytesTransferred = 8L * 1024L * 1024L)
        assertNotNull(e1250)
        assertEquals(800, e1250!!.progressPermille)
        assertEquals(80, e1250.progressPercent)

        // 100% completion just 120ms later (t=1370ms) MUST flush immediately without waiting 500ms!
        nowMs = 1370L
        val eDone = tracker.onUpdate(bytesTransferred = totalBytes)
        assertNotNull(eDone)
        assertEquals(1000, eDone!!.progressPermille)
        assertEquals(100, eDone.progressPercent)
        assertEquals(0L, eDone.etaSeconds)
        assertEquals("", eDone.formattedEta)

        // Verify KB/s and minute/hour ETA formatting helpers
        assertEquals("920 KB/s", TransferTelemetryTracker.formatSpeed(920L * 1024L))
        assertEquals("46.2 MB/s", TransferTelemetryTracker.formatSpeed((46.2 * 1024.0 * 1024.0).toLong()))
        assertEquals("~14s left", TransferTelemetryTracker.formatEta(14L))
        assertEquals("~2m 14s left", TransferTelemetryTracker.formatEta(134L))
        assertEquals("~1h 5m left", TransferTelemetryTracker.formatEta(3900L))
    }

    @Test
    fun `cancelTransferSessionInvokesCallbackAndRemovesPartialTempFiles`() {
        var nowMs = 0L
        val controller = TransferProgressNotificationController(
            context = null,
            fgsQuotaTracker = null,
            elapsedClockMs = { nowMs },
            throttleIntervalMs = 500L
        )
        val partFile = File(tempFolder.root, "video.mkv.part").apply { writeBytes(ByteArray(4096)) }
        val tmpFile = File(tempFolder.root, ".1337tmp_video.tmp").apply { writeBytes(ByteArray(1024)) }
        val cancelInvoked = AtomicBoolean(false)

        controller.startSession(
            sessionId = "xfer-cancel",
            kind = TransferOperationKind.DOWNLOAD,
            initialFileName = "video.mkv",
            totalItems = 1,
            totalBytes = 100_000L,
            onCancel = { cancelInvoked.set(true) }
        )
        controller.registerTempCleanup("xfer-cancel", partFile.absolutePath) {
            partFile.delete()
            tmpFile.delete()
        }
        assertTrue(controller.activeTransfersFlow.value.containsKey("xfer-cancel"))

        nowMs = 600L
        controller.updateProgress("xfer-cancel", bytesTransferred = 25_000L)
        assertEquals(25, controller.activeTransfersFlow.value["xfer-cancel"]?.progressPercent)

        controller.cancelTransferSession("xfer-cancel")
        assertTrue(cancelInvoked.get())
        assertFalse("Partial .part file must be deleted on cancel", partFile.exists())
        assertFalse("Partial .tmp file must be deleted on cancel", tmpFile.exists())
        assertFalse(controller.activeTransfersFlow.value.containsKey("xfer-cancel"))
    }
}
