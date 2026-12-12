package com.danielsapps.suite1337.core.remote.transfer

import android.net.TestUriSupport
import androidx.work.NetworkType
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.storage.ExportCompletedEvent
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.InMemoryActivityHistoryDao
import com.danielsapps.suite1337.data.local.InMemoryRemoteTransferDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class RemoteTransferQueueTest {

    @Test
    fun `enforces cellular vs unmetered constraints, StatFs precheck, Tier 2 deferral wakeup, and isStopped checkpointing`() = runBlocking {
        var nowMs = 1_760_000_000_000L
        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        val usageDao = InMemoryServiceUsageDao()
        val transferDao = InMemoryRemoteTransferDao()
        val historyDao = InMemoryActivityHistoryDao()
        val historyRepo = ActivityHistoryRepository(historyDao) { nowMs }
        val tier1Reachable = AtomicBoolean(false)

        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.50:2283",
                tier2HostedUrl = "https://immich.example.com",
                apiKeyOrToken = "immich-secret"
            )
        )
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                apiKeyOrToken = "drive-token"
            )
        )

        val resolver = TwoTierEndpointResolver(
            configRepository = configRepo,
            prober = EndpointProber { serviceId, _, tier, baseUrl, _, _ ->
                val ok = when (serviceId) {
                    RemoteServiceId.IMMICH -> if (tier == 1) tier1Reachable.get() else true
                    else -> true
                }
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 15L else null, message = if (ok) "OK" else "Down")
            },
            clockMs = { nowMs }
        )
        resolver.resolve(RemoteServiceId.IMMICH)
        resolver.resolve(RemoteServiceId.GOOGLE_DRIVE)

        val monitor = NetworkChangeMonitor(
            context = null,
            configRepository = configRepo,
            resolver = resolver,
            debounceMs = 50L
        )
        monitor.onNetworkAvailable(1L, setOf(NetworkTransportKind.CELLULAR), isUnmetered = false)

        val policy = ServiceTransferPolicy { nowMs }
        val tracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs })
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = tracker,
            clockMs = { nowMs }
        )

        var allowMobileSetting = false
        val scheduler = RecordingTransferWorkScheduler()
        var localAvailableBytes = 64L * 1024L * 1024L
        var simulateStoppedOnFirstRun = true

        val queue = RemoteTransferQueue(
            transferDao = transferDao,
            endpointResolver = resolver,
            networkMonitor = monitor,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            localSpaceProbe = object : LocalDiskSpaceProbe {
                override fun availableBytes(targetLocalPath: String?): Long = localAvailableBytes
            },
            workScheduler = scheduler,
            settingsProvider = {
                TransferPolicySettingsSnapshot(
                    allowMobileDataTransfers = allowMobileSetting,
                    autoUploadExportsEnabled = true,
                    autoUploadTargetServiceId = RemoteServiceId.GOOGLE_DRIVE,
                    autoUploadRemotePath = "Suite1337/Exports"
                )
            },
            activityHistoryRepository = historyRepo,
            executor = RemoteTransferExecutor { task, _, isStopped, onCheckpoint ->
                if (simulateStoppedOnFirstRun) {
                    onCheckpoint(8L * 1024L * 1024L, "https://www.googleapis.com/upload/session/abc", nowMs)
                    if (isStopped()) {
                        return@RemoteTransferExecutor RemoteTransferExecutionResult.Checkpointed(
                            bytesTransferred = 8L * 1024L * 1024L,
                            resumableSessionUri = "https://www.googleapis.com/upload/session/abc",
                            resumableSessionCreatedAtMs = nowMs,
                            detail = "Paused by WorkManager"
                        )
                    }
                    RemoteTransferExecutionResult.Checkpointed(
                        bytesTransferred = 8L * 1024L * 1024L,
                        resumableSessionUri = "https://www.googleapis.com/upload/session/abc",
                        resumableSessionCreatedAtMs = nowMs,
                        detail = "Checkpointed at 50%"
                    )
                } else {
                    RemoteTransferExecutionResult.Succeeded(
                        bytesTransferred = task.totalBytes,
                        outputUriString = task.localUriOrPath
                    )
                }
            },
            clockMs = { nowMs }
        )

        // 1. Download exceeding local StatFs free space is rejected pre-flight
        val lowSpace = queue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                direction = RemoteTransferDirection.DOWNLOAD,
                title = "HugeMovie.mkv",
                localUriOrPath = "/storage/emulated/0/Download/HugeMovie.mkv",
                remotePath = "/HugeMovie.mkv",
                totalBytes = 100L * 1024L * 1024L
            )
        )
        assertTrue(lowSpace is TransferEnqueueOutcome.Rejected)

        // 2. When Allow Mobile Data is OFF and device is on metered cellular, task schedules as UNMETERED
        val driveReq = RemoteTransferRequest(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            direction = RemoteTransferDirection.UPLOAD,
            title = "Clip.mp4",
            localUriOrPath = "/storage/emulated/0/DCIM/1337 Suite/Clip.mp4",
            remotePath = "/Exports/Clip.mp4",
            totalBytes = 16L * 1024L * 1024L
        )
        val enqueuedWifi = queue.enqueueTransfer(driveReq) as TransferEnqueueOutcome.Enqueued
        assertTrue(enqueuedWifi.waitingForWifi)
        assertEquals(RemoteTransferStatus.WAITING_FOR_WIFI, enqueuedWifi.task.statusEnum)
        assertEquals(NetworkType.UNMETERED, scheduler.scheduled.last().networkType)

        // 3. 1-tap cellular override switches constraint to NetworkType.CONNECTED
        queue.grantCellularOverride(enqueuedWifi.task.id)
        assertEquals(NetworkType.CONNECTED, scheduler.scheduled.last().networkType)
        assertEquals(RemoteTransferStatus.QUEUED, transferDao.getById(enqueuedWifi.task.id)!!.statusEnum)

        // 4. First worker execution hits checkpoint -> saves bytesTransferred & 7-day session URI and returns RetryLater
        val firstRun = queue.executeWorkerTask(enqueuedWifi.task.id, isStopped = { true })
        assertEquals(RemoteTransferQueue.WorkerOutcome.RetryLater, firstRun)
        val checkpointed = transferDao.getById(enqueuedWifi.task.id)!!
        assertEquals(8L * 1024L * 1024L, checkpointed.bytesTransferred)
        assertEquals("https://www.googleapis.com/upload/session/abc", checkpointed.resumableSessionUri)

        // 5. Second worker execution succeeds, records Room history & quota usage
        simulateStoppedOnFirstRun = false
        val secondRun = queue.executeWorkerTask(enqueuedWifi.task.id, isStopped = { false })
        assertEquals(RemoteTransferQueue.WorkerOutcome.Success, secondRun)
        assertEquals(RemoteTransferStatus.SUCCEEDED, transferDao.getById(enqueuedWifi.task.id)!!.statusEnum)
        val historyList = historyRepo.observeHistory().first()
        assertEquals(1, historyList.size)
        assertEquals("Clip.mp4", historyList.first().title)
        val parsedRerun = RemoteTransferRequestCodec.deserialize(historyList.first().rerunPayload)
        assertEquals(RemoteServiceId.GOOGLE_DRIVE, parsedRerun?.serviceId)

        // 6. Immich upload > 95 MB on Tier 2 defers until Tier 1 connects, then wakes automatically!
        val bigImmich = queue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.IMMICH,
                direction = RemoteTransferDirection.UPLOAD,
                title = "Big4K.mp4",
                localUriOrPath = "/storage/emulated/0/DCIM/Big4K.mp4",
                remotePath = "/Big4K.mp4",
                totalBytes = 120L * 1024L * 1024L
            )
        ) as TransferEnqueueOutcome.Enqueued
        assertTrue(bigImmich.deferredForTier1)
        assertEquals(RemoteTransferStatus.DEFERRED_FOR_TIER_1, bigImmich.task.statusEnum)

        tier1Reachable.set(true)
        allowMobileSetting = true
        monitor.onNetworkAvailable(2L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
        delay(160L)

        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        assertEquals(RemoteTransferStatus.QUEUED, transferDao.getById(bigImmich.task.id)!!.statusEnum)

        // 7. Auto-upload export hook queues normal exports, but skips .nomedia hidden exports
        val normalCountBefore = transferDao.observeAll().first().size
        queue.autoUploadExportHook.onExportCompleted(
            ExportCompletedEvent(
                exportedUri = TestUriSupport.create("content://media/external/video/media/42"),
                displayName = "Exported_1080p.mp4",
                mimeType = "video/mp4",
                sizeBytes = 4_000_000L
            )
        )
        assertEquals(normalCountBefore + 1, transferDao.observeAll().first().size)

        queue.autoUploadExportHook.onExportCompleted(
            ExportCompletedEvent(
                exportedUri = TestUriSupport.create("file:///storage/emulated/0/.nomedia/private.jpg"),
                displayName = "private.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 1_500_000L
            )
        )
        assertEquals(normalCountBefore + 1, transferDao.observeAll().first().size)

        // 8. Retryable failures stop permanently after MAX_RETRY_ATTEMPTS
        var retryAttempts = 0
        val retryQueue = RemoteTransferQueue(
            transferDao = transferDao,
            endpointResolver = resolver,
            networkMonitor = monitor,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            localSpaceProbe = object : LocalDiskSpaceProbe {
                override fun availableBytes(targetLocalPath: String?): Long = 64L * 1024L * 1024L
            },
            workScheduler = scheduler,
            settingsProvider = {
                TransferPolicySettingsSnapshot(
                    allowMobileDataTransfers = true,
                    autoUploadExportsEnabled = false,
                    autoUploadTargetServiceId = null,
                    autoUploadRemotePath = ""
                )
            },
            executor = RemoteTransferExecutor { _, _, _, _ ->
                retryAttempts++
                RemoteTransferExecutionResult.Failed(
                    errorMessage = "HTTP 503 Unavailable",
                    httpStatusCode = 503,
                    retryAfterSeconds = 0L,
                    isRetryable = true
                )
            },
            clockMs = { nowMs }
        )
        val exhaustedTask = (retryQueue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                direction = RemoteTransferDirection.UPLOAD,
                title = "Flaky.bin",
                localUriOrPath = "/storage/emulated/0/DCIM/Flaky.bin",
                remotePath = "/Flaky.bin",
                totalBytes = 1024L,
                allowCellularOverride = true
            )
        ) as TransferEnqueueOutcome.Enqueued).task
        // Fast-forward attemptCount to MAX_RETRY_ATTEMPTS - 1 so final attempt triggers permanent failure
        transferDao.upsert(exhaustedTask.copy(attemptCount = RemoteTransferQueue.MAX_RETRY_ATTEMPTS - 1))
        val outcome = retryQueue.executeWorkerTask(exhaustedTask.id, isStopped = { false })
        assertEquals(RemoteTransferQueue.WorkerOutcome.Failure, outcome)
        assertEquals(RemoteTransferStatus.FAILED, transferDao.getById(exhaustedTask.id)!!.statusEnum)
        assertEquals(1, retryAttempts)

        monitor.close()
    }
}
