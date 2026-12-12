package com.danielsapps.suite1337.core.ai.quota

import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudAiQuotaManagerTest {

    @Test
    fun `rolling 24h and 30d ledger enforces all hard caps on Cloud BYOK while Self-Hosted stays uncapped`() = runBlocking {
        var nowMs = 60L * 24L * 3_600_000L
        val usageDao = InMemoryServiceUsageDao()
        val configRepo = ServerConfigRepository(
            vaultStore = InMemoryEncryptedVaultStore(),
            cipher = JvmAesGcmTestCipher(),
            clockMs = { nowMs }
        )
        val quotaManager = CloudAiQuotaManager(
            usageDao = usageDao,
            configRepository = configRepo,
            clockMs = { nowMs }
        )

        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                isEnabled = true,
                apiKeyOrToken = "AIza-test-key",
                dailyRequestCap = 5,
                monthlyRequestCap = 12,
                dailyTokenCap = 1000L,
                monthlyTokenCap = 2500L,
                dailyImageCallCap = 2,
                monthlyImageCallCap = 4
            )
        )
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.50:11434",
                dailyRequestCap = 1,
                monthlyTokenCap = 10L
            )
        )

        // Entry 5 days ago counts ONLY toward 30d monthly ledger, not 24h rolling window
        quotaManager.recordAiCallUsage(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            promptTokens = 400L,
            outputTokens = 100L,
            requestCount = 3,
            imageCallCount = 1,
            timestampMs = nowMs - (5L * 24L * 3_600_000L)
        )
        // Entry 2 hours ago counts toward both 24h and 30d
        quotaManager.recordAiCallUsage(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            promptTokens = 300L,
            outputTokens = 200L,
            requestCount = 2,
            imageCallCount = 1,
            timestampMs = nowMs - (2L * 3_600_000L)
        )

        val summary = quotaManager.getSummary(RemoteServiceId.GEMINI_CLOUD)
        assertEquals(2, summary.rolling24hRequests)
        assertEquals(500L, summary.rolling24hTotalTokens)
        assertEquals(1, summary.rolling24hImageCalls)
        assertEquals(5, summary.monthlyRequests)
        assertEquals(700L, summary.monthlyPromptTokens)
        assertEquals(300L, summary.monthlyOutputTokens)
        assertEquals(1000L, summary.monthlyTotalTokens)
        assertEquals(2, summary.monthlyImageCalls)

        // Strict batch check blocks a 4-item batch that would exceed 24h request cap (2 + 4 > 5)
        val batchCheck = quotaManager.checkHardCaps(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            plannedRequests = 4,
            strictBatchCheck = true
        )
        assertTrue(batchCheck is CloudQuotaPreflightResult.Blocked)
        assertEquals(QuotaCapMetric.DAILY_REQUESTS, (batchCheck as CloudQuotaPreflightResult.Blocked).metric)

        // Another 24h image call hits dailyImageCallCap = 2 and immediately blocks next image call
        quotaManager.recordAiCallUsage(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            promptTokens = 50L,
            outputTokens = 50L,
            requestCount = 1,
            imageCallCount = 1,
            timestampMs = nowMs - 60_000L
        )
        val imgBlocked = quotaManager.checkHardCaps(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            plannedRequests = 1,
            plannedImageCalls = 1
        )
        assertTrue(imgBlocked is CloudQuotaPreflightResult.Blocked)
        assertEquals(QuotaCapMetric.DAILY_IMAGE_CALLS, (imgBlocked as CloudQuotaPreflightResult.Blocked).metric)

        try {
            quotaManager.requireWithinHardCaps(RemoteServiceId.GEMINI_CLOUD, plannedImageCalls = 1)
            fail("Expected RemoteAiQuotaExceededException")
        } catch (expected: RemoteAiQuotaExceededException) {
            assertEquals(RemoteServiceId.GEMINI_CLOUD, expected.serviceId)
        }

        // Self-Hosted LLM remains completely uncapped regardless of entry count
        quotaManager.recordAiCallUsage(
            serviceId = RemoteServiceId.SELF_HOSTED_LLM,
            promptTokens = 5000L,
            outputTokens = 5000L,
            requestCount = 99,
            timestampMs = nowMs
        )
        assertTrue(
            quotaManager.checkHardCaps(RemoteServiceId.SELF_HOSTED_LLM) is CloudQuotaPreflightResult.Allowed
        )
    }

    @Test
    fun `ServiceQuotaMonitor hides external Cloud BYOK cards when permission flow is false and publishes rolling ledger when true`() = runBlocking {
        val nowMs = 30L * 24L * 3_600_000L
        val usageDao = InMemoryServiceUsageDao()
        val configRepo = ServerConfigRepository(
            vaultStore = InMemoryEncryptedVaultStore(),
            cipher = JvmAesGcmTestCipher(),
            clockMs = { nowMs }
        )
        val cloudPermitted = MutableStateFlow(false)
        val monitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = TwoTierEndpointResolver(configRepo, clockMs = { nowMs }),
            transferPolicy = ServiceTransferPolicy { nowMs },
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }),
            clockMs = { nowMs },
            cloudByokPermittedFlow = cloudPermitted
        )

        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                isEnabled = true,
                apiKeyOrToken = "AIza-secret",
                dailyRequestCap = 10,
                monthlyTokenCap = 50_000L,
                dailyImageCallCap = 5
            )
        )
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.50:11434"
            )
        )

        // With Cloud BYOK opt-in FALSE -> only Self-Hosted LLM appears, Gemini hidden!
        val beforeOptIn = monitor.currentQuotasSnapshot().map { it.serviceId }
        assertEquals(listOf(RemoteServiceId.SELF_HOSTED_LLM), beforeOptIn)

        // Enable Cloud BYOK opt-in -> Gemini appears with rolling 24h & 30d token/image counts
        cloudPermitted.value = true
        val quotaManager = CloudAiQuotaManager(usageDao, configRepo, clockMs = { nowMs })
        quotaManager.recordAiCallUsage(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            promptTokens = 120L,
            outputTokens = 80L,
            requestCount = 1,
            imageCallCount = 1,
            timestampMs = nowMs - 1_000L
        )

        val geminiSnap = monitor.currentQuotasSnapshot().firstOrNull { it.serviceId == RemoteServiceId.GEMINI_CLOUD }
        assertFalse(geminiSnap == null)
        assertEquals(1, geminiSnap!!.dailyRequestsUsed)
        assertEquals(120L, geminiSnap.dailyPromptTokensUsed)
        assertEquals(80L, geminiSnap.dailyOutputTokensUsed)
        assertEquals(200L, geminiSnap.dailyTokensUsed)
        assertEquals(1, geminiSnap.dailyImageCallsUsed)
    }
}
