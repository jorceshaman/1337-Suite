package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadWorker
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.sync.FolderSyncMode
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.remote.sync.SyncProfile
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.FgsRuntimeSessionEntity
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FgsQuotaAndCheckpointRegressionTest {

    @Test
    fun `ForegroundServiceQuotaTracker enforces independent 6h rolling 24h limits and recovers budget when old sessions expire`() = runBlocking {
        val dao = InMemoryServiceUsageDao()
        var nowMs = 1_700_000_000_000L
        val tracker = ForegroundServiceQuotaTracker(
            usageDao = dao,
            clockMs = { nowMs },
            tickIntervalMs = 60_000L
        )

        assertTrue(tracker.canStartForeground(FgsQuotaType.DATA_SYNC, nowMs))
        assertTrue(tracker.canStartForeground(FgsQuotaType.MEDIA_PROCESSING, nowMs))

        // Insert 5h55m (= SAFE_FGS_BUDGET_CEILING_MS) of closed DATA_SYNC sessions in the last 6 hours
        val fiveHours55MinMs = ForegroundServiceQuotaTracker.SAFE_FGS_BUDGET_CEILING_MS
        dao.upsertFgsSession(
            FgsRuntimeSessionEntity(
                sessionId = "s1",
                fgsType = FgsQuotaType.DATA_SYNC.name,
                sourceTag = "LocalFileServerService",
                startedAtMs = nowMs - (6L * 60L * 60L * 1000L),
                endedAtMs = nowMs - (6L * 60L * 60L * 1000L) + fiveHours55MinMs
            )
        )

        // DATA_SYNC is now at safety ceiling, while MEDIA_PROCESSING remains completely untouched.
        assertFalse(tracker.canStartForeground(FgsQuotaType.DATA_SYNC, nowMs))
        assertTrue(tracker.canStartForeground(FgsQuotaType.MEDIA_PROCESSING, nowMs))

        // Verify startSession + endSession accumulates MEDIA_PROCESSING runtime properly.
        val mediaSid = tracker.startSession(FgsQuotaType.MEDIA_PROCESSING, "MediaProcessingWorker")
        nowMs += 30_000L
        tracker.endSession(mediaSid)
        val afterMediaSummary = tracker.currentSummary(nowMs)
        assertEquals(30_000L, afterMediaSummary.mediaProcessing.usedMs)
        assertEquals(fiveHours55MinMs, afterMediaSummary.dataSync.usedMs)

        // Advance past the 24-hour rolling window from the old DATA_SYNC session end -> budget recovers.
        nowMs += ForegroundServiceQuotaTracker.ROLLING_WINDOW_MS
        assertTrue(tracker.canStartForeground(FgsQuotaType.DATA_SYNC, nowMs))
        assertEquals(0L, tracker.currentSummary(nowMs).dataSync.usedMs)
    }

    @Test
    fun `computeRolling24hUsedMs merges overlapping sessions instead of double counting`() {
        val nowMs = 1_700_000_000_000L
        val sessions = listOf(
            FgsRuntimeSessionEntity(
                sessionId = "a",
                fgsType = FgsQuotaType.MEDIA_PROCESSING.name,
                sourceTag = "WorkerA",
                startedAtMs = nowMs - 10_000L,
                endedAtMs = nowMs - 4_000L
            ),
            FgsRuntimeSessionEntity(
                sessionId = "b",
                fgsType = FgsQuotaType.MEDIA_PROCESSING.name,
                sourceTag = "WorkerB",
                startedAtMs = nowMs - 6_000L,
                endedAtMs = nowMs - 1_000L
            )
        )

        val used = ForegroundServiceQuotaTracker.computeRolling24hUsedMs(
            sessions = sessions,
            fgsType = FgsQuotaType.MEDIA_PROCESSING,
            nowMs = nowMs
        )
        // Union of [-10s, -4s] and [-6s, -1s] is 9s (9_000ms), not 6s + 5s = 11s.
        assertEquals(9_000L, used)
    }

    @Test
    fun `closeDanglingSessions caps dead downtime to grace window and ignores live process sessions`() = runBlocking {
        val dao = InMemoryServiceUsageDao()
        val processStartMs = 1_700_010_000_000L
        var nowMs = processStartMs + 5_000L

        // Crashed session started 10 hours before process start
        val crashedStart = processStartMs - (10L * 3_600_000L)
        dao.upsertFgsSession(
            FgsRuntimeSessionEntity(
                sessionId = "crashed",
                fgsType = FgsQuotaType.DATA_SYNC.name,
                sourceTag = "OldCrash",
                startedAtMs = crashedStart,
                endedAtMs = null
            )
        )
        // Live session started in this process right after startup
        dao.upsertFgsSession(
            FgsRuntimeSessionEntity(
                sessionId = "live",
                fgsType = FgsQuotaType.DATA_SYNC.name,
                sourceTag = "LiveServer",
                startedAtMs = processStartMs + 1_000L,
                endedAtMs = null
            )
        )

        val tracker = ForegroundServiceQuotaTracker(
            usageDao = dao,
            clockMs = { nowMs },
            tickIntervalMs = 60_000L,
            processStartMs = processStartMs
        )
        tracker.closeDanglingSessions(nowMs)

        val sessions = dao.getFgsSessionsSince(0L).associateBy { it.sessionId }
        assertEquals(crashedStart + ForegroundServiceQuotaTracker.DANGLING_SESSION_CLOSE_GRACE_MS, sessions["crashed"]?.endedAtMs)
        assertEquals(null, sessions["live"]?.endedAtMs)
    }

    @Test
    fun `LIFE-2 OnnxModelDownloadWorker rejects HTTP downgrade redirects and accurately labels unpinned SHA-256`() {
        assertEquals(
            "https://huggingface.co/briaai/RMBG-1.4/resolve/main/model.onnx",
            OnnxModelDownloadWorker.resolveSafeHttpsUrl(
                baseUrl = null,
                location = "https://huggingface.co/briaai/RMBG-1.4/resolve/main/model.onnx"
            )
        )
        assertThrows(IOException::class.java) {
            OnnxModelDownloadWorker.resolveSafeHttpsUrl(
                baseUrl = "https://huggingface.co/model.onnx",
                location = "http://evil.example.com/model.onnx"
            )
        }
        assertThrows(IOException::class.java) {
            OnnxModelDownloadWorker.resolveSafeHttpsUrl(
                baseUrl = null,
                location = "http://insecure.example.com/model.onnx"
            )
        }

        assertFalse(
            OnnxModelDownloadWorker.integritySummaryLabel(allArtifactsPinned = false)
                .contains("SHA-256 verified", ignoreCase = true)
        )
        assertEquals(
            "SHA-256 verified",
            OnnxModelDownloadWorker.integritySummaryLabel(allArtifactsPinned = true)
        )
    }

    @Test
    fun `LIFE-3 FolderSyncWorkScheduler applies charging and battery constraints on automatic immediate syncs`() {
        val profile = SyncProfile(
            profileId = "p1",
            name = "Photos",
            localPath = "/storage/emulated/0/DCIM/Camera",
            remoteProviderId = "webdav",
            remotePath = "/Photos",
            syncMode = FolderSyncMode.TWO_WAY,
            conflictPolicy = SyncConflictPolicy.KEEP_BOTH,
            allowMobileData = false,
            requiresCharging = true,
            requiresBatteryNotLow = true
        )

        val autoConstraints = FolderSyncWorkScheduler.buildImmediateConstraints(
            profile = profile,
            globalAllowMobileData = false,
            forceCellularOverride = false,
            respectPowerConstraints = true
        )
        assertTrue(autoConstraints.requiresCharging())
        assertTrue(autoConstraints.requiresBatteryNotLow())

        val manualConstraints = FolderSyncWorkScheduler.buildImmediateConstraints(
            profile = profile,
            globalAllowMobileData = false,
            forceCellularOverride = false,
            respectPowerConstraints = false
        )
        assertFalse(manualConstraints.requiresCharging())
        assertFalse(manualConstraints.requiresBatteryNotLow())
    }
}
