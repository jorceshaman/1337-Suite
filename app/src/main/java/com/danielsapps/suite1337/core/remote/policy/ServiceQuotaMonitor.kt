package com.danielsapps.suite1337.core.remote.policy

import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.data.local.ServiceQuotaCacheEntity
import com.danielsapps.suite1337.data.local.ServiceUsageAggregateRow
import com.danielsapps.suite1337.data.local.ServiceUsageDao
import com.danielsapps.suite1337.data.local.ServiceUsageEntryEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.TimeZone

data class ServiceQuotaSnapshot(
    val serviceId: RemoteServiceId,
    val displayName: String,
    val connectionState: TwoTierConnectionState,
    val activeLatencyMs: Long?,
    val hasTier1Configured: Boolean,
    val usedBytes: Long?,
    val totalBytes: Long?,
    val availableBytes: Long?,
    val rolling24hUploadBytes: Long,
    val rolling24hUploadCapBytes: Long?,
    val dailyRequestsUsed: Int,
    val dailyRequestCap: Int,
    val monthlyTokensUsed: Long,
    val monthlyTokenCap: Long,
    val activeSlotsUsed: Int,
    val activeSlotsMax: Int,
    val activePayloadCeilingBytes: Long?,
    val statusNote: String? = null,
    val monthlyRequestsUsed: Int = 0,
    val monthlyRequestCap: Int = 0,
    val dailyPromptTokensUsed: Long = 0L,
    val dailyOutputTokensUsed: Long = 0L,
    val dailyTokensUsed: Long = 0L,
    val dailyTokenCap: Long = 0L,
    val monthlyPromptTokensUsed: Long = 0L,
    val monthlyOutputTokensUsed: Long = 0L,
    val dailyImageCallsUsed: Int = 0,
    val dailyImageCallCap: Int = 0,
    val monthlyImageCallsUsed: Int = 0,
    val monthlyImageCallCap: Int = 0
) {
    val storageUsageFraction: Float?
        get() {
            val total = totalBytes?.takeIf { it > 0L } ?: return null
            val used = (usedBytes ?: availableBytes?.let { (total - it).coerceAtLeast(0L) }) ?: return null
            return (used.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }

    val effectiveAvailableBytes: Long?
        get() = availableBytes ?: if (totalBytes != null && usedBytes != null) {
            (totalBytes - usedBytes).coerceAtLeast(0L)
        } else null
}

sealed interface RemoteCapacityCheckResult {
    data object Allowed : RemoteCapacityCheckResult
    data class DeferUntilTier1(val reason: String) : RemoteCapacityCheckResult
    data class Rejected(val reason: String) : RemoteCapacityCheckResult
}

/**
 * Monitors per-service remote storage/VRAM quotas, rolling 24h transfer budgets, BYOK RPM/token
 * caps, active slot counts, and Android 15/16 FGS runtime gauges.
 *
 * **Strict Visibility Rule:** [quotas] emits snapshots **strictly** for services that are enabled,
 * not hidden by `hiddenFeatureIds`, and have saved credentials in [ServerConfigRepository].
 */
class ServiceQuotaMonitor(
    private val configRepository: ServerConfigRepository,
    private val hiddenFeatureIdsFlow: Flow<Set<String>>,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val usageDao: ServiceUsageDao,
    val fgsQuotaTracker: ForegroundServiceQuotaTracker,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val cloudByokPermittedFlow: Flow<Boolean> = flowOf(true),
    tickIntervalMs: Long = 60_000L,
    radioDataUsageFlow: StateFlow<RadioDataUsageSnapshot>? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    val fgsQuotaSummary: StateFlow<FgsQuotaSummary> = fgsQuotaTracker.summaryFlow
    val radioDataUsage: StateFlow<RadioDataUsageSnapshot> =
        radioDataUsageFlow ?: MutableStateFlow(RadioDataUsageSnapshot())

    private val tickFlow: Flow<Long> = flow {
        while (true) {
            emit(clockMs())
            delay(tickIntervalMs)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dayAggregatesFlow: Flow<List<ServiceUsageAggregateRow>> = tickFlow
        .map { it / 60_000L }
        .distinctUntilChanged()
        .flatMapLatest { minuteBucket ->
            usageDao.observeUsageAggregatesSince((minuteBucket * 60_000L) - ROLLING_24H_MS)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val monthAggregatesFlow: Flow<List<ServiceUsageAggregateRow>> = tickFlow
        .map { it / 3_600_000L }
        .distinctUntilChanged()
        .flatMapLatest { hourBucket ->
            usageDao.observeUsageAggregatesSince((hourBucket * 3_600_000L) - CloudAiQuotaManager.ROLLING_30D_MS)
        }

    val quotas: StateFlow<List<ServiceQuotaSnapshot>> = combine(
        configRepository.configsFlow,
        hiddenFeatureIdsFlow,
        endpointResolver.statesFlow,
        transferPolicy.activeSlotsFlow,
        dayAggregatesFlow,
        monthAggregatesFlow,
        usageDao.observeAllQuotaCaches(),
        cloudByokPermittedFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val configs = values[0] as Map<RemoteServiceId, RemoteServiceConfig>
        @Suppress("UNCHECKED_CAST")
        val hiddenIds = values[1] as Set<String>
        @Suppress("UNCHECKED_CAST")
        val endpoints = values[2] as Map<RemoteServiceId, EndpointResolutionSnapshot>
        @Suppress("UNCHECKED_CAST")
        val slots = values[3] as Map<RemoteServiceId, ActiveSlotSnapshot>
        @Suppress("UNCHECKED_CAST")
        val dayAggs = values[4] as List<ServiceUsageAggregateRow>
        @Suppress("UNCHECKED_CAST")
        val monthAggs = values[5] as List<ServiceUsageAggregateRow>
        @Suppress("UNCHECKED_CAST")
        val caches = values[6] as List<ServiceQuotaCacheEntity>
        val cloudByokPermitted = values[7] as Boolean

        buildSnapshotsFromAggregates(
            configs = configs,
            hiddenIds = hiddenIds,
            endpoints = endpoints,
            slots = slots,
            dayAggsByService = dayAggs.associateBy { it.serviceId },
            monthAggsByService = monthAggs.associateBy { it.serviceId },
            cachesByService = caches.associateBy { it.serviceId },
            cloudByokPermitted = cloudByokPermitted
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    suspend fun currentQuotasSnapshot(): List<ServiceQuotaSnapshot> = withContext(ioDispatcher) {
        val configs = configRepository.awaitLoadedConfigs()
        val hiddenIds = hiddenFeatureIdsFlow.first()
        val cloudPermitted = cloudByokPermittedFlow.first()
        val now = clockMs()
        val usageEntries = usageDao.getUsageEntriesSince(now - THIRTY_ONE_DAYS_MS)
        val caches = usageDao.observeAllQuotaCaches().first().associateBy { it.serviceId }
        buildSnapshots(
            configs = configs,
            hiddenIds = hiddenIds,
            endpoints = endpointResolver.statesFlow.value,
            slots = transferPolicy.activeSlotsFlow.value,
            usageEntries = usageEntries,
            cachesByService = caches,
            nowMs = now,
            cloudByokPermitted = cloudPermitted
        )
    }

    suspend fun validateRemoteCapacity(
        serviceId: RemoteServiceId,
        transferBytes: Long,
        isUpload: Boolean,
        nowMs: Long = clockMs(),
        maxItemBytes: Long = transferBytes
    ): RemoteCapacityCheckResult = withContext(ioDispatcher) {
        val config = configRepository.getConfig(serviceId)
        val hiddenIds = hiddenFeatureIdsFlow.first()
        val cloudPermitted = cloudByokPermittedFlow.first()
        if (!isServiceEligible(config, hiddenIds, cloudPermitted)) {
            return@withContext RemoteCapacityCheckResult.Rejected(
                "${serviceId.displayName} is disabled, hidden, or missing saved credentials."
            )
        }

        val endpointSnapshot = endpointResolver.getSnapshot(serviceId)
        val connectionState = endpointSnapshot.state

        evaluatePayloadCeiling(
            serviceId = serviceId,
            connectionState = connectionState,
            hasTier1Endpoint = config.hasTier1Endpoint,
            itemBytes = maxItemBytes,
            isUpload = isUpload
        )?.let { return@withContext it }

        val serviceEntries = usageDao.getUsageEntriesForServiceSince(serviceId.id, nowMs - THIRTY_ONE_DAYS_MS)
        if (isUpload && serviceId == RemoteServiceId.GOOGLE_DRIVE) {
            val rollingStart = nowMs - ROLLING_24H_MS
            val used24h = serviceEntries
                .filter { it.timestampMs >= rollingStart }
                .sumOf { it.uploadedBytes }
            if (used24h + transferBytes > ServiceTransferPolicy.DRIVE_24H_UPLOAD_CAP_BYTES) {
                return@withContext RemoteCapacityCheckResult.Rejected(
                    "Google Drive 24h upload budget (${formatBytes(ServiceTransferPolicy.DRIVE_24H_UPLOAD_CAP_BYTES)}) exceeded."
                )
            }
        }

        if (isUpload) {
            val quotaCache = usageDao.getQuotaCache(serviceId.id)
            val isCacheFresh = quotaCache != null &&
                quotaCache.updatedAtMs > 0L &&
                (nowMs - quotaCache.updatedAtMs) <= QUOTA_CACHE_HARD_BLOCK_TTL_MS
            if (isCacheFresh) {
                val remoteAvail = quotaCache.availableBytes ?: if (quotaCache.totalBytes != null && quotaCache.usedBytes != null) {
                    (quotaCache.totalBytes - quotaCache.usedBytes).coerceAtLeast(0L)
                } else null
                if (remoteAvail != null && transferBytes > remoteAvail) {
                    return@withContext RemoteCapacityCheckResult.Rejected(
                        "Insufficient storage on ${serviceId.displayName}: need ${formatBytes(transferBytes)}, ${formatBytes(remoteAvail)} available."
                    )
                }
            }
        }

        if (serviceId.isCloudByok) {
            val summary = CloudAiQuotaManager.aggregateSummary(
                serviceId = serviceId,
                config = config,
                allEntries = serviceEntries,
                nowMs = nowMs
            )
            val violation = summary.firstExceededCapOrNull()
            if (violation != null) {
                return@withContext RemoteCapacityCheckResult.Rejected(
                    "${serviceId.displayName} ${violation.metric.label} reached (${violation.used} / ${violation.cap})."
                )
            }
        }

        RemoteCapacityCheckResult.Allowed
    }

    suspend fun recordTransferCompleted(
        serviceId: RemoteServiceId,
        uploadedBytes: Long = 0L,
        downloadedBytes: Long = 0L,
        timestampMs: Long = clockMs()
    ) = withContext(ioDispatcher) {
        if (uploadedBytes <= 0L && downloadedBytes <= 0L) return@withContext
        usageDao.insertUsageEntry(
            ServiceUsageEntryEntity(
                serviceId = serviceId.id,
                uploadedBytes = uploadedBytes.coerceAtLeast(0L),
                downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                timestampMs = timestampMs
            )
        )
    }

    suspend fun recordByokUsage(
        serviceId: RemoteServiceId,
        requestCount: Int = 1,
        tokenCount: Long = 0L,
        promptTokens: Long = 0L,
        outputTokens: Long = 0L,
        imageCallCount: Int = 0,
        modelName: String = "",
        operationType: String = "",
        timestampMs: Long = clockMs()
    ) = withContext(ioDispatcher) {
        val safePrompt = promptTokens.coerceAtLeast(0L)
        val safeOutput = outputTokens.coerceAtLeast(0L)
        val resolvedTotal = maxOf(tokenCount.coerceAtLeast(0L), safePrompt + safeOutput)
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

    suspend fun updateRemoteQuotaCache(
        serviceId: RemoteServiceId,
        usedBytes: Long?,
        totalBytes: Long?,
        availableBytes: Long?,
        note: String? = null
    ) = withContext(ioDispatcher) {
        usageDao.upsertQuotaCache(
            ServiceQuotaCacheEntity(
                serviceId = serviceId.id,
                usedBytes = usedBytes,
                totalBytes = totalBytes,
                availableBytes = availableBytes,
                note = note,
                updatedAtMs = clockMs()
            )
        )
    }

    private fun isServiceEligible(
        config: RemoteServiceConfig,
        hiddenIds: Set<String>,
        cloudByokPermitted: Boolean = true
    ): Boolean = isServiceEligibleInternal(config, hiddenIds, cloudByokPermitted)

    private fun buildSnapshotsFromAggregates(
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        hiddenIds: Set<String>,
        endpoints: Map<RemoteServiceId, EndpointResolutionSnapshot>,
        slots: Map<RemoteServiceId, ActiveSlotSnapshot>,
        dayAggsByService: Map<String, ServiceUsageAggregateRow>,
        monthAggsByService: Map<String, ServiceUsageAggregateRow>,
        cachesByService: Map<String, ServiceQuotaCacheEntity>,
        cloudByokPermitted: Boolean = true
    ): List<ServiceQuotaSnapshot> {
        return RemoteServiceId.entries.mapNotNull { serviceId ->
            val cfg = configs[serviceId] ?: return@mapNotNull null
            if (!isServiceEligible(cfg, hiddenIds, cloudByokPermitted)) return@mapNotNull null

            val endpoint = endpoints[serviceId] ?: EndpointResolutionSnapshot(serviceId)
            val slot = slots[serviceId] ?: ActiveSlotSnapshot(
                serviceId = serviceId,
                activeSlots = 0,
                maxSlots = ServiceTransferPolicy.defaultMaxSlotsFor(serviceId)
            )
            val cache = cachesByService[serviceId.id]
            val dayRow = dayAggsByService[serviceId.id]
            val monthRow = monthAggsByService[serviceId.id]
            val rolling24hUploads = dayRow?.totalUploadedBytes ?: 0L
            val aiLedger = CloudAiQuotaManager.aggregateSummaryFromRows(
                serviceId = serviceId,
                config = cfg,
                dayRow = dayRow,
                monthRow = monthRow
            )

            val rollingCap = if (serviceId == RemoteServiceId.GOOGLE_DRIVE) {
                ServiceTransferPolicy.DRIVE_24H_UPLOAD_CAP_BYTES
            } else null

            val ceiling = ServiceTransferPolicy.payloadCeilingBytes(serviceId, endpoint.state)

            ServiceQuotaSnapshot(
                serviceId = serviceId,
                displayName = cfg.displayLabel.ifBlank { serviceId.displayName },
                connectionState = endpoint.state,
                activeLatencyMs = endpoint.activeLatencyMs,
                hasTier1Configured = cfg.hasTier1Endpoint,
                usedBytes = cache?.usedBytes,
                totalBytes = cache?.totalBytes,
                availableBytes = cache?.availableBytes,
                rolling24hUploadBytes = rolling24hUploads,
                rolling24hUploadCapBytes = rollingCap,
                dailyRequestsUsed = aiLedger.rolling24hRequests,
                dailyRequestCap = cfg.dailyRequestCap,
                monthlyTokensUsed = aiLedger.monthlyTotalTokens,
                monthlyTokenCap = cfg.monthlyTokenCap,
                activeSlotsUsed = slot.activeSlots,
                activeSlotsMax = slot.maxSlots,
                activePayloadCeilingBytes = ceiling,
                statusNote = cache?.note ?: endpoint.statusMessage,
                monthlyRequestsUsed = aiLedger.monthlyRequests,
                monthlyRequestCap = cfg.monthlyRequestCap,
                dailyPromptTokensUsed = aiLedger.rolling24hPromptTokens,
                dailyOutputTokensUsed = aiLedger.rolling24hOutputTokens,
                dailyTokensUsed = aiLedger.rolling24hTotalTokens,
                dailyTokenCap = cfg.dailyTokenCap,
                monthlyPromptTokensUsed = aiLedger.monthlyPromptTokens,
                monthlyOutputTokensUsed = aiLedger.monthlyOutputTokens,
                dailyImageCallsUsed = aiLedger.rolling24hImageCalls,
                dailyImageCallCap = cfg.dailyImageCallCap,
                monthlyImageCallsUsed = aiLedger.monthlyImageCalls,
                monthlyImageCallCap = cfg.monthlyImageCallCap
            )
        }
    }

    private fun buildSnapshots(
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        hiddenIds: Set<String>,
        endpoints: Map<RemoteServiceId, EndpointResolutionSnapshot>,
        slots: Map<RemoteServiceId, ActiveSlotSnapshot>,
        usageEntries: List<ServiceUsageEntryEntity>,
        cachesByService: Map<String, ServiceQuotaCacheEntity>,
        nowMs: Long,
        cloudByokPermitted: Boolean = true
    ): List<ServiceQuotaSnapshot> {
        val rollingStart = nowMs - ROLLING_24H_MS

        return RemoteServiceId.entries.mapNotNull { serviceId ->
            val cfg = configs[serviceId] ?: return@mapNotNull null
            if (!isServiceEligible(cfg, hiddenIds, cloudByokPermitted)) return@mapNotNull null

            val endpoint = endpoints[serviceId] ?: EndpointResolutionSnapshot(serviceId)
            val slot = slots[serviceId] ?: ActiveSlotSnapshot(
                serviceId = serviceId,
                activeSlots = 0,
                maxSlots = ServiceTransferPolicy.defaultMaxSlotsFor(serviceId)
            )
            val cache = cachesByService[serviceId.id]
            val entries = usageEntries.filter { it.serviceId == serviceId.id }

            val rolling24hUploads = entries
                .filter { it.timestampMs >= rollingStart }
                .sumOf { it.uploadedBytes }
            val aiLedger = CloudAiQuotaManager.aggregateSummary(
                serviceId = serviceId,
                config = cfg,
                allEntries = usageEntries,
                nowMs = nowMs
            )

            val rollingCap = if (serviceId == RemoteServiceId.GOOGLE_DRIVE) {
                ServiceTransferPolicy.DRIVE_24H_UPLOAD_CAP_BYTES
            } else null

            val ceiling = ServiceTransferPolicy.payloadCeilingBytes(serviceId, endpoint.state)

            ServiceQuotaSnapshot(
                serviceId = serviceId,
                displayName = cfg.displayLabel.ifBlank { serviceId.displayName },
                connectionState = endpoint.state,
                activeLatencyMs = endpoint.activeLatencyMs,
                hasTier1Configured = cfg.hasTier1Endpoint,
                usedBytes = cache?.usedBytes,
                totalBytes = cache?.totalBytes,
                availableBytes = cache?.availableBytes,
                rolling24hUploadBytes = rolling24hUploads,
                rolling24hUploadCapBytes = rollingCap,
                dailyRequestsUsed = aiLedger.rolling24hRequests,
                dailyRequestCap = cfg.dailyRequestCap,
                monthlyTokensUsed = aiLedger.monthlyTotalTokens,
                monthlyTokenCap = cfg.monthlyTokenCap,
                activeSlotsUsed = slot.activeSlots,
                activeSlotsMax = slot.maxSlots,
                activePayloadCeilingBytes = ceiling,
                statusNote = cache?.note ?: endpoint.statusMessage,
                monthlyRequestsUsed = aiLedger.monthlyRequests,
                monthlyRequestCap = cfg.monthlyRequestCap,
                dailyPromptTokensUsed = aiLedger.rolling24hPromptTokens,
                dailyOutputTokensUsed = aiLedger.rolling24hOutputTokens,
                dailyTokensUsed = aiLedger.rolling24hTotalTokens,
                dailyTokenCap = cfg.dailyTokenCap,
                monthlyPromptTokensUsed = aiLedger.monthlyPromptTokens,
                monthlyOutputTokensUsed = aiLedger.monthlyOutputTokens,
                dailyImageCallsUsed = aiLedger.rolling24hImageCalls,
                dailyImageCallCap = cfg.dailyImageCallCap,
                monthlyImageCallsUsed = aiLedger.monthlyImageCalls,
                monthlyImageCallCap = cfg.monthlyImageCallCap
            )
        }
    }

    companion object {
        const val ROLLING_24H_MS = 24L * 60L * 60L * 1000L
        const val THIRTY_ONE_DAYS_MS = 31L * 24L * 60L * 60L * 1000L
        const val QUOTA_CACHE_HARD_BLOCK_TTL_MS = 10L * 60L * 1000L

        fun isServiceEligibleForSettings(
            config: RemoteServiceConfig,
            settings: com.danielsapps.suite1337.core.settings.AppSettings
        ): Boolean {
            val hiddenIds = if (settings.showAllFeatures) emptySet() else settings.hiddenFeatureIds
            return isServiceEligibleInternal(
                config = config,
                hiddenIds = hiddenIds,
                cloudByokPermitted = settings.isExternalCloudByokPermitted
            )
        }

        internal fun isServiceEligibleInternal(
            config: RemoteServiceConfig,
            hiddenIds: Set<String>,
            cloudByokPermitted: Boolean = true
        ): Boolean {
            if (!config.isEnabled) return false
            if (!config.hasSavedCredentials) return false
            if (config.serviceId.featureIds.any { it in hiddenIds }) return false
            if (config.serviceId.isCloudByok && !cloudByokPermitted) {
                val localOnlyOpenAi = config.serviceId == RemoteServiceId.OPENAI_COMPATIBLE &&
                    config.hasTier1Endpoint &&
                    config.tier2HostedUrl.isBlank()
                if (!localOnlyOpenAi) return false
            }
            return true
        }

        fun startOfUtcDayMs(nowMs: Long): Long {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }

        fun startOfUtcMonthMs(nowMs: Long): Long {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = nowMs
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return cal.timeInMillis
        }

        /**
         * Per-item payload ceiling decision. The ceiling only constrains uploads (request bodies) and
         * is evaluated against the largest single item, never a batch total or a download.
         * Returns null when the item is within limits.
         */
        internal fun evaluatePayloadCeiling(
            serviceId: RemoteServiceId,
            connectionState: TwoTierConnectionState?,
            hasTier1Endpoint: Boolean,
            itemBytes: Long,
            isUpload: Boolean
        ): RemoteCapacityCheckResult? {
            if (!isUpload) return null
            if (serviceId == RemoteServiceId.IMMICH &&
                connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED &&
                hasTier1Endpoint &&
                itemBytes > ServiceTransferPolicy.IMMICH_TIER_2_CEILING_BYTES
            ) {
                return RemoteCapacityCheckResult.DeferUntilTier1(
                    "Immich uploads over 95 MB wait for your Local Wi-Fi Address instead of your Remote Web Address."
                )
            }
            val ceiling = ServiceTransferPolicy.payloadCeilingBytes(serviceId, connectionState)
            if (ceiling != null && itemBytes > ceiling) {
                val tier1Ceiling = ServiceTransferPolicy.payloadCeilingBytes(serviceId, TwoTierConnectionState.ACTIVE_TIER_1_LOCAL)
                if (connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED &&
                    hasTier1Endpoint &&
                    (tier1Ceiling == null || itemBytes <= tier1Ceiling)
                ) {
                    return RemoteCapacityCheckResult.DeferUntilTier1(
                        "File exceeds Remote Web Address limit (${formatBytes(ceiling)}); waiting for your Local Wi-Fi Address."
                    )
                }
                return RemoteCapacityCheckResult.Rejected(
                    "File size (${formatBytes(itemBytes)}) exceeds ${serviceId.displayName} limit (${formatBytes(ceiling)})."
                )
            }
            return null
        }

        fun normalizeEndpointHost(rawUrl: String): String =
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.extractCleanHost(rawUrl)

        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            val kb = 1024.0
            val mb = kb * 1024.0
            val gb = mb * 1024.0
            val tb = gb * 1024.0
            return when {
                safe >= tb -> String.format(java.util.Locale.US, "%.2f TB", safe / tb)
                safe >= gb -> String.format(java.util.Locale.US, "%.2f GB", safe / gb)
                safe >= mb -> String.format(java.util.Locale.US, "%.1f MB", safe / mb)
                safe >= kb -> String.format(java.util.Locale.US, "%.1f KB", safe / kb)
                else -> "$safe B"
            }
        }
    }
}
