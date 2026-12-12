package com.danielsapps.suite1337.core.ai.quota

import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.data.local.ServiceUsageAggregateRow
import com.danielsapps.suite1337.data.local.ServiceUsageDao
import com.danielsapps.suite1337.data.local.ServiceUsageEntryEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Room-backed rolling 24-hour and monthly (30-day) ledger tracking prompt tokens, output tokens,
 * total requests, and image-generation/editing calls per AI service, enforcing hard BYOK caps
 * before any outbound billed cloud API request is transmitted.
 */
class CloudAiQuotaManager(
    private val usageDao: ServiceUsageDao,
    private val configRepository: ServerConfigRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    private val tickFlow: Flow<Long> = flow {
        while (true) {
            emit(clockMs())
            delay(60_000L)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSummaries(): Flow<Map<RemoteServiceId, CloudAiUsageLedgerSummary>> {
        val dayAggFlow = tickFlow
            .map { it / 60_000L }
            .distinctUntilChanged()
            .flatMapLatest { minuteBucket ->
                usageDao.observeUsageAggregatesSince((minuteBucket * 60_000L) - ROLLING_24H_MS)
            }
        val monthAggFlow = tickFlow
            .map { it / 3_600_000L }
            .distinctUntilChanged()
            .flatMapLatest { hourBucket ->
                usageDao.observeUsageAggregatesSince((hourBucket * 3_600_000L) - ROLLING_30D_MS)
            }
        return combine(
            configRepository.configsFlow,
            dayAggFlow,
            monthAggFlow
        ) { configs, dayAggs, monthAggs ->
            val dayBySvc = dayAggs.associateBy { it.serviceId }
            val monthBySvc = monthAggs.associateBy { it.serviceId }
            listOf(
                RemoteServiceId.SELF_HOSTED_LLM,
                RemoteServiceId.OPENAI_COMPATIBLE,
                RemoteServiceId.GEMINI_CLOUD
            ).associateWith { serviceId ->
                val cfg = configs[serviceId] ?: RemoteServiceConfig(serviceId)
                aggregateSummaryFromRows(
                    serviceId = serviceId,
                    config = cfg,
                    dayRow = dayBySvc[serviceId.id],
                    monthRow = monthBySvc[serviceId.id]
                )
            }
        }
    }

    suspend fun getSummary(
        serviceId: RemoteServiceId,
        nowMs: Long = clockMs()
    ): CloudAiUsageLedgerSummary = withContext(ioDispatcher) {
        val cfg = configRepository.getConfig(serviceId)
        val entries = usageDao.getUsageEntriesForServiceSince(serviceId.id, nowMs - ROLLING_30D_MS)
        aggregateSummary(serviceId, cfg, entries, nowMs)
    }

    suspend fun checkHardCaps(
        serviceId: RemoteServiceId,
        plannedRequests: Int = 1,
        plannedImageCalls: Int = 0,
        estimatedAdditionalTokens: Long = 0L,
        strictBatchCheck: Boolean = false,
        nowMs: Long = clockMs()
    ): CloudQuotaPreflightResult = withContext(ioDispatcher) {
        val cfg = configRepository.getConfig(serviceId)
        val entries = usageDao.getUsageEntriesForServiceSince(serviceId.id, nowMs - ROLLING_30D_MS)
        val summary = aggregateSummary(serviceId, cfg, entries, nowMs)

        // Self-hosted LAN/Hosted Ollama/vLLM/LM Studio is uncapped by design.
        if (!serviceId.isCloudByok) {
            return@withContext CloudQuotaPreflightResult.Allowed(summary)
        }

        val currentViolation = summary.firstExceededCapOrNull()
        if (currentViolation != null) {
            return@withContext CloudQuotaPreflightResult.Blocked(
                serviceId = serviceId,
                metric = currentViolation.metric,
                used = currentViolation.used,
                cap = currentViolation.cap,
                reason = "${serviceId.displayName} ${currentViolation.metric.label} reached (${currentViolation.used} / ${currentViolation.cap}). Cloud call blocked to prevent unexpected charges.",
                summary = summary
            )
        }

        val addReq = if (strictBatchCheck) plannedRequests.coerceAtLeast(1) else 0
        val addImg = if (strictBatchCheck) plannedImageCalls.coerceAtLeast(0) else 0
        val addTok = if (strictBatchCheck) estimatedAdditionalTokens.coerceAtLeast(0L) else 0L

        if (strictBatchCheck) {
            if (cfg.dailyRequestCap > 0 && summary.rolling24hRequests + addReq > cfg.dailyRequestCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.DAILY_REQUESTS,
                    used = summary.rolling24hRequests.toLong(),
                    cap = cfg.dailyRequestCap.toLong(),
                    reason = "Planned $addReq requests would exceed ${serviceId.displayName} 24h cap (${summary.rolling24hRequests} used / ${cfg.dailyRequestCap} cap).",
                    summary = summary
                )
            }
            if (cfg.monthlyRequestCap > 0 && summary.monthlyRequests + addReq > cfg.monthlyRequestCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.MONTHLY_REQUESTS,
                    used = summary.monthlyRequests.toLong(),
                    cap = cfg.monthlyRequestCap.toLong(),
                    reason = "Planned $addReq requests would exceed ${serviceId.displayName} monthly cap (${summary.monthlyRequests} used / ${cfg.monthlyRequestCap} cap).",
                    summary = summary
                )
            }
            if (cfg.dailyImageCallCap > 0 && addImg > 0 && summary.rolling24hImageCalls + addImg > cfg.dailyImageCallCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.DAILY_IMAGE_CALLS,
                    used = summary.rolling24hImageCalls.toLong(),
                    cap = cfg.dailyImageCallCap.toLong(),
                    reason = "Planned $addImg image calls would exceed ${serviceId.displayName} 24h image cap (${summary.rolling24hImageCalls} used / ${cfg.dailyImageCallCap} cap).",
                    summary = summary
                )
            }
            if (cfg.monthlyImageCallCap > 0 && addImg > 0 && summary.monthlyImageCalls + addImg > cfg.monthlyImageCallCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.MONTHLY_IMAGE_CALLS,
                    used = summary.monthlyImageCalls.toLong(),
                    cap = cfg.monthlyImageCallCap.toLong(),
                    reason = "Planned $addImg image calls would exceed ${serviceId.displayName} monthly image cap (${summary.monthlyImageCalls} used / ${cfg.monthlyImageCallCap} cap).",
                    summary = summary
                )
            }
            if (cfg.dailyTokenCap > 0L && addTok > 0L && summary.rolling24hTotalTokens + addTok > cfg.dailyTokenCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.DAILY_TOKENS,
                    used = summary.rolling24hTotalTokens,
                    cap = cfg.dailyTokenCap,
                    reason = "Estimated $addTok tokens would exceed ${serviceId.displayName} 24h token cap (${summary.rolling24hTotalTokens} used / ${cfg.dailyTokenCap} cap).",
                    summary = summary
                )
            }
            if (cfg.monthlyTokenCap > 0L && addTok > 0L && summary.monthlyTotalTokens + addTok > cfg.monthlyTokenCap) {
                return@withContext CloudQuotaPreflightResult.Blocked(
                    serviceId = serviceId,
                    metric = QuotaCapMetric.MONTHLY_TOKENS,
                    used = summary.monthlyTotalTokens,
                    cap = cfg.monthlyTokenCap,
                    reason = "Estimated $addTok tokens would exceed ${serviceId.displayName} monthly token cap (${summary.monthlyTotalTokens} used / ${cfg.monthlyTokenCap} cap).",
                    summary = summary
                )
            }
        }

        CloudQuotaPreflightResult.Allowed(summary)
    }

    suspend fun requireWithinHardCaps(
        serviceId: RemoteServiceId,
        plannedRequests: Int = 1,
        plannedImageCalls: Int = 0,
        estimatedAdditionalTokens: Long = 0L,
        strictBatchCheck: Boolean = false
    ): CloudAiUsageLedgerSummary {
        return when (
            val check = checkHardCaps(
                serviceId = serviceId,
                plannedRequests = plannedRequests,
                plannedImageCalls = plannedImageCalls,
                estimatedAdditionalTokens = estimatedAdditionalTokens,
                strictBatchCheck = strictBatchCheck
            )
        ) {
            is CloudQuotaPreflightResult.Allowed -> check.summary
            is CloudQuotaPreflightResult.Blocked -> throw RemoteAiQuotaExceededException(
                serviceId = serviceId,
                message = check.reason,
                capMetric = check.metric.label,
                usedValue = check.used,
                capValue = check.cap
            )
        }
    }

    suspend fun recordAiCallUsage(
        serviceId: RemoteServiceId,
        promptTokens: Long = 0L,
        outputTokens: Long = 0L,
        totalTokensOverride: Long? = null,
        requestCount: Int = 1,
        imageCallCount: Int = 0,
        modelName: String = "",
        operationType: String = "",
        timestampMs: Long = clockMs()
    ) = withContext(ioDispatcher) {
        val safePrompt = promptTokens.coerceAtLeast(0L)
        val safeOutput = outputTokens.coerceAtLeast(0L)
        val resolvedTotal = (totalTokensOverride ?: (safePrompt + safeOutput))
            .coerceAtLeast(safePrompt + safeOutput)
        usageDao.insertUsageEntry(
            ServiceUsageEntryEntity(
                serviceId = serviceId.id,
                requestCount = requestCount.coerceAtLeast(0),
                tokenCount = resolvedTotal,
                promptTokens = safePrompt,
                outputTokens = safeOutput,
                imageCallCount = imageCallCount.coerceAtLeast(0),
                modelName = modelName.trim(),
                operationType = operationType.trim(),
                timestampMs = timestampMs
            )
        )
    }

    companion object {
        const val ROLLING_24H_MS = 24L * 60L * 60L * 1000L
        const val ROLLING_30D_MS = 30L * 24L * 60L * 60L * 1000L

        fun aggregateSummaryFromRows(
            serviceId: RemoteServiceId,
            config: RemoteServiceConfig,
            dayRow: ServiceUsageAggregateRow?,
            monthRow: ServiceUsageAggregateRow?
        ): CloudAiUsageLedgerSummary {
            return CloudAiUsageLedgerSummary(
                serviceId = serviceId,
                rolling24hRequests = dayRow?.totalRequests ?: 0,
                rolling24hPromptTokens = dayRow?.totalPromptTokens ?: 0L,
                rolling24hOutputTokens = dayRow?.totalOutputTokens ?: 0L,
                rolling24hTotalTokens = dayRow?.totalTokens ?: 0L,
                rolling24hImageCalls = dayRow?.totalImageCalls ?: 0,
                monthlyRequests = monthRow?.totalRequests ?: 0,
                monthlyPromptTokens = monthRow?.totalPromptTokens ?: 0L,
                monthlyOutputTokens = monthRow?.totalOutputTokens ?: 0L,
                monthlyTotalTokens = monthRow?.totalTokens ?: 0L,
                monthlyImageCalls = monthRow?.totalImageCalls ?: 0,
                dailyRequestCap = config.dailyRequestCap,
                monthlyRequestCap = config.monthlyRequestCap,
                dailyTokenCap = config.dailyTokenCap,
                monthlyTokenCap = config.monthlyTokenCap,
                dailyImageCallCap = config.dailyImageCallCap,
                monthlyImageCallCap = config.monthlyImageCallCap
            )
        }

        fun aggregateSummary(
            serviceId: RemoteServiceId,
            config: RemoteServiceConfig,
            allEntries: List<ServiceUsageEntryEntity>,
            nowMs: Long
        ): CloudAiUsageLedgerSummary {
            val dayCutoff = nowMs - ROLLING_24H_MS
            val monthCutoff = nowMs - ROLLING_30D_MS
            val svcEntries = allEntries.filter { it.serviceId == serviceId.id }
            val monthEntries = svcEntries.filter { it.timestampMs >= monthCutoff }
            val dayEntries = monthEntries.filter { it.timestampMs >= dayCutoff }

            fun entryTotalTokens(e: ServiceUsageEntryEntity): Long =
                maxOf(e.tokenCount, e.promptTokens + e.outputTokens)

            return CloudAiUsageLedgerSummary(
                serviceId = serviceId,
                rolling24hRequests = dayEntries.sumOf { it.requestCount },
                rolling24hPromptTokens = dayEntries.sumOf { it.promptTokens },
                rolling24hOutputTokens = dayEntries.sumOf { it.outputTokens },
                rolling24hTotalTokens = dayEntries.sumOf(::entryTotalTokens),
                rolling24hImageCalls = dayEntries.sumOf { it.imageCallCount },
                monthlyRequests = monthEntries.sumOf { it.requestCount },
                monthlyPromptTokens = monthEntries.sumOf { it.promptTokens },
                monthlyOutputTokens = monthEntries.sumOf { it.outputTokens },
                monthlyTotalTokens = monthEntries.sumOf(::entryTotalTokens),
                monthlyImageCalls = monthEntries.sumOf { it.imageCallCount },
                dailyRequestCap = config.dailyRequestCap,
                monthlyRequestCap = config.monthlyRequestCap,
                dailyTokenCap = config.dailyTokenCap,
                monthlyTokenCap = config.monthlyTokenCap,
                dailyImageCallCap = config.dailyImageCallCap,
                monthlyImageCallCap = config.monthlyImageCallCap
            )
        }
    }
}
