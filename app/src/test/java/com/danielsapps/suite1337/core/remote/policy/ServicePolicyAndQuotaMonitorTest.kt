package com.danielsapps.suite1337.core.remote.policy

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.FgsRuntimeSessionEntity
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.ServiceQuotaCacheEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ServicePolicyAndQuotaMonitorTest {

    @Test
    fun `ServiceTransferPolicy enforces GPU 1_1 mutex, Drive 2_3 slots, SMB buffer clamp, and Retry-After backoff`() = runBlocking {
        val policy = ServiceTransferPolicy()

        // IOPaint strict 1/1 GPU mutex
        val inFlight = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        (1..4).map {
            async {
                policy.withTransferPermit(
                    serviceId = RemoteServiceId.IOPAINT,
                    direction = TransferDirection.AI_REQUEST,
                    sessionKey = "http://192.168.1.99:8080"
                ) {
                    val cur = inFlight.incrementAndGet()
                    maxObserved.updateAndGet { prev -> maxOf(prev, cur) }
                    delay(20L)
                    inFlight.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, maxObserved.get())
        assertEquals(0, policy.activeSlotsFlow.value[RemoteServiceId.IOPAINT]?.activeSlots)

        // Google Drive 2 upload slots
        val driveInFlight = AtomicInteger(0)
        val driveMax = AtomicInteger(0)
        (1..5).map {
            async {
                policy.withTransferPermit(
                    serviceId = RemoteServiceId.GOOGLE_DRIVE,
                    direction = TransferDirection.UPLOAD,
                    sizeBytes = 10L * 1024L * 1024L
                ) {
                    val cur = driveInFlight.incrementAndGet()
                    driveMax.updateAndGet { prev -> maxOf(prev, cur) }
                    delay(20L)
                    driveInFlight.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(2, driveMax.get())

        // SMB negotiated buffer clamping
        assertEquals(65_536, ServiceTransferPolicy.clampSmbBufferSize(1_048_576, 65_536))
        assertEquals(1_048_576, ServiceTransferPolicy.clampSmbBufferSize(1_048_576, 4_194_304))

        // Retry-After & jittered 429 backoff
        assertEquals(
            12_000L,
            ServiceTransferPolicy.computeBackoffDelayMs(RemoteServiceId.GEMINI_CLOUD, attempt = 0, httpStatusCode = 429, retryAfterSeconds = 12)
        )
        val jittered = ServiceTransferPolicy.computeBackoffDelayMs(RemoteServiceId.GOOGLE_DRIVE, attempt = 2, httpStatusCode = 403, jitterRandom = 0.5)
        assertTrue(jittered in 6_000L..10_000L)
    }

    @Test
    fun `ServiceQuotaMonitor emits strictly enabled credentialed visible services and validates capacity caps`() = runBlocking {
        var nowMs = 1_750_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        val hiddenFlow = MutableStateFlow<Set<String>>(emptySet())
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy { nowMs }
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                // Simulate Immich on Tier 2 Hosted, Drive reachable
                val ok = tier == 2
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 50L else null, message = if (ok) "OK" else "LAN down")
            }
        )
        val tracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs })
        val monitor = ServiceQuotaMonitor(
            configRepository = repo,
            hiddenFeatureIdsFlow = hiddenFlow,
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = tracker,
            clockMs = { nowMs }
        )

        // Initially nothing saved/enabled -> quotas strictly empty
        assertTrue(monitor.currentQuotasSnapshot().isEmpty())

        // Enable Immich WITH credentials, SMB WITHOUT credentials, Drive WITH credentials
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.40:2283",
                tier2HostedUrl = "https://immich.example.com",
                apiKeyOrToken = "immich-key"
            )
        )
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.1.90"
            )
        )
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                apiKeyOrToken = "ya29.drive"
            )
        )
        resolver.resolve(RemoteServiceId.IMMICH)
        resolver.resolve(RemoteServiceId.GOOGLE_DRIVE)

        val visible = monitor.currentQuotasSnapshot().map { it.serviceId }.toSet()
        assertEquals(setOf(RemoteServiceId.IMMICH, RemoteServiceId.GOOGLE_DRIVE), visible)
        assertFalse(RemoteServiceId.SMB in visible)

        // Hiding "immich" in hiddenFeatureIds immediately removes it from ServiceQuotaMonitor
        hiddenFlow.value = setOf("immich")
        assertEquals(listOf(RemoteServiceId.GOOGLE_DRIVE), monitor.currentQuotasSnapshot().map { it.serviceId })

        hiddenFlow.value = emptySet()

        // Immich > 95 MB upload on Tier 2 Hosted defers until Tier 1 connects
        val immichLarge = monitor.validateRemoteCapacity(
            serviceId = RemoteServiceId.IMMICH,
            transferBytes = 120L * 1024L * 1024L,
            isUpload = true,
            nowMs = nowMs
        )
        assertTrue(immichLarge is RemoteCapacityCheckResult.DeferUntilTier1)

        // Google Drive 730 GB rolling 24h cap enforcement
        monitor.recordTransferCompleted(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            uploadedBytes = 729L * 1024L * 1024L * 1024L,
            timestampMs = nowMs - 1_000L
        )
        val overDriveCap = monitor.validateRemoteCapacity(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            transferBytes = 2L * 1024L * 1024L * 1024L,
            isUpload = true,
            nowMs = nowMs
        )
        assertTrue(overDriveCap is RemoteCapacityCheckResult.Rejected)
    }

    @Test
    fun `ForegroundServiceQuotaTracker clips 24h window and merges overlapping sessions accurately`() {
        val now = 100L * 3_600_000L
        val h = 3_600_000L
        val sessions = listOf(
            // Started 26h ago, ended 23h ago -> only 1h counts inside 24h window
            FgsRuntimeSessionEntity("s1", FgsQuotaType.DATA_SYNC.name, "test", now - 26 * h, now - 23 * h),
            // Overlapping two sessions from -5h to -3h and -4h to -2h -> total merged = 3h
            FgsRuntimeSessionEntity("s2", FgsQuotaType.DATA_SYNC.name, "test", now - 5 * h, now - 3 * h),
            FgsRuntimeSessionEntity("s3", FgsQuotaType.DATA_SYNC.name, "test", now - 4 * h, now - 2 * h),
            // Media processing session 30m
            FgsRuntimeSessionEntity("m1", FgsQuotaType.MEDIA_PROCESSING.name, "ffmpeg", now - (h / 2), now)
        )

        val summary = ForegroundServiceQuotaTracker.buildSummary(sessions, now)
        assertEquals(4 * h, summary.dataSync.usedMs)
        assertEquals(2 * h, summary.dataSync.remainingMs)
        assertEquals(h / 2, summary.mediaProcessing.usedMs)
        assertEquals(ForegroundServiceQuotaTracker.SIX_HOURS_BUDGET_MS - (h / 2), summary.mediaProcessing.remainingMs)
    }

    @Test
    fun `evaluatePayloadCeiling ignores downloads and checks per-item upload limits and stale quota cache TTL`() = runBlocking {
        // SYNC-1: Downloads > 95 MB on Immich Tier 2 are NOT deferred/rejected by upload payload ceiling
        assertNull(
            ServiceQuotaMonitor.evaluatePayloadCeiling(
                serviceId = RemoteServiceId.IMMICH,
                connectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                hasTier1Endpoint = true,
                itemBytes = 150L * 1024L * 1024L,
                isUpload = false
            )
        )
        // SYNC-1: Single item <= 95 MB passes even if batch total is > 95 MB
        assertNull(
            ServiceQuotaMonitor.evaluatePayloadCeiling(
                serviceId = RemoteServiceId.IMMICH,
                connectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                hasTier1Endpoint = true,
                itemBytes = 10L * 1024L * 1024L,
                isUpload = true
            )
        )
        // SYNC-1: Single upload > 95 MB on Tier 2 defers when Tier 1 exists, rejects when Tier 1 absent
        val deferred = ServiceQuotaMonitor.evaluatePayloadCeiling(
            serviceId = RemoteServiceId.IMMICH,
            connectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            hasTier1Endpoint = true,
            itemBytes = 120L * 1024L * 1024L,
            isUpload = true
        )
        assertTrue(deferred is RemoteCapacityCheckResult.DeferUntilTier1)
        val rejected = ServiceQuotaMonitor.evaluatePayloadCeiling(
            serviceId = RemoteServiceId.IMMICH,
            connectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            hasTier1Endpoint = false,
            itemBytes = 120L * 1024L * 1024L,
            isUpload = true
        )
        assertTrue(rejected is RemoteCapacityCheckResult.Rejected)

        // SYNC-12: Stale cached full quota (> 10m old) does not permanently wedge uploads
        var nowMs = 1_750_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                apiKeyOrToken = "ya29.drive"
            )
        )
        val usageDao = InMemoryServiceUsageDao()
        usageDao.upsertQuotaCache(
            ServiceQuotaCacheEntity(
                serviceId = RemoteServiceId.GOOGLE_DRIVE.id,
                usedBytes = 1000L,
                totalBytes = 1000L,
                availableBytes = 0L,
                updatedAtMs = nowMs - ServiceQuotaMonitor.QUOTA_CACHE_HARD_BLOCK_TTL_MS - 1_000L
            )
        )
        val resolver = TwoTierEndpointResolver(repo)
        val monitor = ServiceQuotaMonitor(
            configRepository = repo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = ServiceTransferPolicy { nowMs },
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }),
            clockMs = { nowMs }
        )
        val staleAllowed = monitor.validateRemoteCapacity(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            transferBytes = 1024L,
            isUpload = true,
            nowMs = nowMs
        )
        assertEquals(RemoteCapacityCheckResult.Allowed, staleAllowed)

        // Fresh quota cache (< 10m old) still rejects
        usageDao.upsertQuotaCache(
            ServiceQuotaCacheEntity(
                serviceId = RemoteServiceId.GOOGLE_DRIVE.id,
                usedBytes = 1000L,
                totalBytes = 1000L,
                availableBytes = 0L,
                updatedAtMs = nowMs
            )
        )
        val freshRejected = monitor.validateRemoteCapacity(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            transferBytes = 1024L,
            isUpload = true,
            nowMs = nowMs
        )
        assertTrue(freshRejected is RemoteCapacityCheckResult.Rejected)
    }
}
