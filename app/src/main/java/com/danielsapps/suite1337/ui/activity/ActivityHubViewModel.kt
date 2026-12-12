package com.danielsapps.suite1337.ui.activity

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.AutoTagWorkScheduler
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.displayNameRes
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadScheduler
import com.danielsapps.suite1337.core.explorer.ExplorerTransferProgress
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.core.remote.policy.FgsQuotaSummary
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.remote.sync.FolderSyncRunStatus
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.remote.transfer.LiveTransferTelemetry
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequestCodec
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler
import com.danielsapps.suite1337.core.scheduler.MultiLaneTelemetry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import com.danielsapps.suite1337.data.queue.BatchJobRecord
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ActivityHubTab(val title: String) {
    ACTIVE_QUEUED("Active & Queued"),
    HISTORY_RERUN("History & Re-Run"),
    SERVICE_LIMITS("Service Limits")
}

enum class HistoryCategoryFilter(val label: String) {
    ALL("All"),
    EDITS_ARCHIVES("Edits & Archives"),
    AI_PASSES("AI Passes"),
    TRANSFERS_SYNC("Transfers & Sync")
}

data class ActiveAutoTagWorkSummary(
    val workId: String,
    val bucketName: String,
    val processed: Int,
    val total: Int,
    val detail: String
)

data class ActiveFolderSyncWorkSummary(
    val workId: String,
    val profileId: String,
    val profileName: String,
    val completedItems: Int,
    val totalItems: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val detail: String,
    val waitingForWifi: Boolean = false,
    val isCheckpointedRetry: Boolean = false
)

data class ActivityHubUiState(
    val selectedTab: ActivityHubTab = ActivityHubTab.ACTIVE_QUEUED,
    val historyFilter: HistoryCategoryFilter = HistoryCategoryFilter.ALL,
    val localJobs: List<BatchJobRecord> = emptyList(),
    val remoteTransfers: List<RemoteTransferEntity> = emptyList(),
    val activeExplorerTransfer: ExplorerTransferProgress? = null,
    val modelDownloads: List<ModelDownloadStatus> = emptyList(),
    val autoTagWorks: List<ActiveAutoTagWorkSummary> = emptyList(),
    val folderSyncWorks: List<ActiveFolderSyncWorkSummary> = emptyList(),
    val historyEntries: List<ActivityHistoryEntity> = emptyList(),
    val serviceQuotas: List<ServiceQuotaSnapshot> = emptyList(),
    val fgsQuotaSummary: FgsQuotaSummary = FgsQuotaSummary(),
    val networkTopology: NetworkTopologySnapshot = NetworkTopologySnapshot(),
    val settings: AppSettings = AppSettings(),
    val serverConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
    val laneTelemetry: MultiLaneTelemetry = MultiLaneTelemetry(),
    val remoteLiveBytesById: Map<String, Long> = emptyMap(),
    val liveTransfersById: Map<String, LiveTransferTelemetry> = emptyMap(),
    val radioDataUsage: RadioDataUsageSnapshot = RadioDataUsageSnapshot()
) {
    fun canRerun(entry: ActivityHistoryEntity): Boolean =
        ActivityHubViewModel.canRerunEntry(entry, settings, serverConfigs)
    val activeLocalJobs: List<BatchJobRecord>
        get() = localJobs.filter { it.status.isActive }

    val activeRemoteTransfers: List<RemoteTransferEntity>
        get() = remoteTransfers.filter { it.statusEnum.isActiveOrPending }

    val totalActiveOrQueuedCount: Int
        get() = activeLocalJobs.size +
            activeRemoteTransfers.size +
            (if (activeExplorerTransfer != null) 1 else 0) +
            liveTransfersById.keys.count { it.startsWith("gallery:") } +
            modelDownloads.count { !it.state.isFinished } +
            autoTagWorks.size +
            folderSyncWorks.size

    val filteredHistory: List<ActivityHistoryEntity>
        get() = when (historyFilter) {
            HistoryCategoryFilter.ALL -> historyEntries
            HistoryCategoryFilter.EDITS_ARCHIVES -> historyEntries.filter {
                it.categoryEnum == ActivityCategory.MEDIA_EDIT || it.categoryEnum == ActivityCategory.ARCHIVE
            }
            HistoryCategoryFilter.AI_PASSES -> historyEntries.filter {
                it.categoryEnum == ActivityCategory.LOCAL_AI
            }
            HistoryCategoryFilter.TRANSFERS_SYNC -> historyEntries.filter {
                it.categoryEnum == ActivityCategory.REMOTE_TRANSFER || it.categoryEnum == ActivityCategory.SYNC
            }
        }
}

class ActivityHubViewModel(
    private val appContext: Context,
    private val jobQueueRepository: JobQueueRepository,
    private val remoteTransferQueue: RemoteTransferQueue,
    private val explorerTransferQueueManager: ExplorerTransferQueueManager,
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val serviceQuotaMonitor: ServiceQuotaMonitor,
    private val networkChangeMonitor: NetworkChangeMonitor,
    private val settingsPreferences: AppSettingsPreferences,
    private val folderSyncDao: FolderSyncDao? = null,
    private val serverConfigRepository: ServerConfigRepository? = null,
    private val multiLaneJobScheduler: MultiLaneJobScheduler? = null,
    private val transferNotificationController: TransferProgressNotificationController? = null
) : ViewModel() {

    private val selectedTabFlow = MutableStateFlow(ActivityHubTab.ACTIVE_QUEUED)
    private val historyFilterFlow = MutableStateFlow(HistoryCategoryFilter.ALL)

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    private val modelDownloadsFlow: Flow<List<ModelDownloadStatus>> = runCatching {
        OnnxModelDownloadScheduler.observeDownloadStatuses(appContext).map { map ->
            map.values.filter { !it.state.isFinished }.sortedBy { it.modelId }
        }
    }.getOrElse { flowOf(emptyList()) }

    private val autoTagWorksFlow: Flow<List<ActiveAutoTagWorkSummary>> = runCatching {
        WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(AutoTagWorkScheduler.TAG_BATCH_AUTO_TAG)
            .map { infos ->
                infos.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                    .map { info ->
                        ActiveAutoTagWorkSummary(
                            workId = info.id.toString(),
                            bucketName = appContext.getString(R.string.activity_vm_auto_tag_bucket),
                            processed = info.progress.getInt(AutoTagWorkScheduler.KEY_PROGRESS_PROCESSED, 0),
                            total = info.progress.getInt(AutoTagWorkScheduler.KEY_PROGRESS_TOTAL, 0),
                            detail = info.progress.getString(AutoTagWorkScheduler.KEY_PROGRESS_DETAIL)
                                ?.takeIf { it.isNotBlank() }
                                ?: if (info.state == WorkInfo.State.ENQUEUED) {
                                    appContext.getString(R.string.activity_vm_auto_tag_queued)
                                } else {
                                    appContext.getString(R.string.activity_vm_auto_tag_running)
                                }
                        )
                    }
            }
    }.getOrElse { flowOf(emptyList()) }

    private val folderSyncWorksFlow: Flow<List<ActiveFolderSyncWorkSummary>> = runCatching {
        val workInfosFlow = WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(FolderSyncWorkScheduler.TAG_FOLDER_SYNC)
        val profilesFlow = folderSyncDao?.observeProfiles() ?: flowOf(emptyList())
        combine(
            workInfosFlow,
            profilesFlow,
            networkChangeMonitor.topologyFlow,
            settingsPreferences.settingsFlow
        ) { infos, profiles, topology, settings ->
            val profileMap = profiles.associateBy { it.profileId }
            infos.filter { info ->
                info.state == WorkInfo.State.RUNNING ||
                    (info.state == WorkInfo.State.ENQUEUED &&
                        (FolderSyncWorkScheduler.TAG_IMMEDIATE_SYNC in info.tags || info.runAttemptCount > 0))
            }.mapNotNull { info ->
                val profileId = info.progress.getString(FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?: info.tags.firstOrNull { it.startsWith(FolderSyncWorkScheduler.TAG_PROFILE_PREFIX) }
                        ?.removePrefix(FolderSyncWorkScheduler.TAG_PROFILE_PREFIX)
                    ?: return@mapNotNull null
                val profile = profileMap[profileId]?.toDomain()
                val profileName = info.progress.getString(FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_NAME)
                    ?.takeIf { it.isNotBlank() }
                    ?: profile?.name
                    ?: appContext.getString(R.string.sync_screen_title)
                val completed = info.progress.getInt(FolderSyncWorkScheduler.KEY_PROGRESS_COMPLETED, 0)
                val total = info.progress.getInt(FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL, 0)
                val bytes = info.progress.getLong(FolderSyncWorkScheduler.KEY_PROGRESS_BYTES, 0L)
                val totalBytes = info.progress.getLong(FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL_BYTES, 0L)
                val effectiveAllowMobile = profile?.let {
                    it.allowMobileData && settings.allowMobileDataTransfers
                } ?: settings.allowMobileDataTransfers
                val waitingWifi = info.state == WorkInfo.State.ENQUEUED &&
                    !effectiveAllowMobile &&
                    !topology.isUnmetered
                val checkpointed = info.state == WorkInfo.State.ENQUEUED &&
                    info.runAttemptCount > 0 &&
                    profile?.lastSyncStatus == FolderSyncRunStatus.CHECKPOINTED
                val detail = info.progress.getString(FolderSyncWorkScheduler.KEY_PROGRESS_DETAIL)
                    ?.takeIf { it.isNotBlank() }
                    ?: when {
                        waitingWifi -> appContext.getString(R.string.activity_vm_sync_waiting_wifi)
                        checkpointed -> appContext.getString(R.string.activity_vm_sync_checkpointed, profile.lastSyncSummary)
                        info.state == WorkInfo.State.ENQUEUED -> appContext.getString(R.string.activity_vm_sync_queued)
                        else -> appContext.getString(R.string.activity_vm_sync_running)
                    }
                ActiveFolderSyncWorkSummary(
                    workId = info.id.toString(),
                    profileId = profileId,
                    profileName = profileName,
                    completedItems = completed,
                    totalItems = total,
                    bytesTransferred = bytes,
                    totalBytes = totalBytes,
                    detail = detail,
                    waitingForWifi = waitingWifi,
                    isCheckpointedRetry = checkpointed
                )
            }
        }
    }.getOrElse { flowOf(emptyList()) }

    val uiState: StateFlow<ActivityHubUiState> = combine(
        selectedTabFlow,
        historyFilterFlow,
        jobQueueRepository.jobsFlow,
        remoteTransferQueue.allTasksFlow,
        explorerTransferQueueManager.activeTransfer,
        modelDownloadsFlow,
        autoTagWorksFlow,
        folderSyncWorksFlow,
        activityHistoryRepository.observeHistory(),
        serviceQuotaMonitor.quotas,
        serviceQuotaMonitor.fgsQuotaSummary,
        networkChangeMonitor.topologyFlow,
        settingsPreferences.settingsFlow,
        serverConfigRepository?.configsFlow ?: flowOf(emptyMap<RemoteServiceId, RemoteServiceConfig>()),
        multiLaneJobScheduler?.telemetryFlow ?: flowOf(MultiLaneTelemetry()),
        remoteTransferQueue.liveProgressFlow,
        transferNotificationController?.activeTransfersFlow ?: flowOf(emptyMap<String, LiveTransferTelemetry>()),
        serviceQuotaMonitor.radioDataUsage
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        ActivityHubUiState(
            selectedTab = values[0] as ActivityHubTab,
            historyFilter = values[1] as HistoryCategoryFilter,
            localJobs = values[2] as List<BatchJobRecord>,
            remoteTransfers = values[3] as List<RemoteTransferEntity>,
            activeExplorerTransfer = values[4] as ExplorerTransferProgress?,
            modelDownloads = values[5] as List<ModelDownloadStatus>,
            autoTagWorks = values[6] as List<ActiveAutoTagWorkSummary>,
            folderSyncWorks = values[7] as List<ActiveFolderSyncWorkSummary>,
            historyEntries = values[8] as List<ActivityHistoryEntity>,
            serviceQuotas = values[9] as List<ServiceQuotaSnapshot>,
            fgsQuotaSummary = values[10] as FgsQuotaSummary,
            networkTopology = values[11] as NetworkTopologySnapshot,
            settings = values[12] as AppSettings,
            serverConfigs = values[13] as Map<RemoteServiceId, RemoteServiceConfig>,
            laneTelemetry = values[14] as MultiLaneTelemetry,
            remoteLiveBytesById = values[15] as Map<String, Long>,
            liveTransfersById = values[16] as Map<String, LiveTransferTelemetry>,
            radioDataUsage = values[17] as RadioDataUsageSnapshot
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ActivityHubUiState()
    )

    init {
        viewModelScope.launch {
            runCatching { jobQueueRepository.hydrateHistoryFromExistingJobs() }
        }
    }

    fun selectTab(tab: ActivityHubTab) {
        selectedTabFlow.value = tab
    }

    fun setHistoryFilter(filter: HistoryCategoryFilter) {
        historyFilterFlow.value = filter
    }

    // ---- Local Batch & Archive Controls ----

    fun pauseLocalJob(jobId: String) = viewModelScope.launch {
        jobQueueRepository.pauseJob(jobId)
    }

    fun resumeLocalJob(jobId: String) = viewModelScope.launch {
        jobQueueRepository.resumeJob(jobId)
    }

    fun cancelLocalJob(jobId: String) = viewModelScope.launch {
        jobQueueRepository.cancelJob(jobId)
    }

    fun retryLocalJob(jobId: String) = viewModelScope.launch {
        jobQueueRepository.retryFailedItems(jobId)
    }

    fun setBatchJobPriority(jobId: String, priority: JobPriority) = viewModelScope.launch {
        jobQueueRepository.setJobPriority(jobId, priority)
    }

    fun pauseBatchItem(jobId: String, itemId: String) = viewModelScope.launch {
        jobQueueRepository.pauseBatchItem(jobId, itemId)
    }

    fun resumeBatchItem(jobId: String, itemId: String) = viewModelScope.launch {
        jobQueueRepository.resumeBatchItem(jobId, itemId)
    }

    fun cancelBatchItem(jobId: String, itemId: String) = viewModelScope.launch {
        jobQueueRepository.cancelBatchItem(jobId, itemId)
    }

    fun retryBatchItem(jobId: String, itemId: String) = viewModelScope.launch {
        jobQueueRepository.retryBatchItem(jobId, itemId)
    }

    fun removeLocalJob(jobId: String) = viewModelScope.launch {
        jobQueueRepository.removeJob(jobId)
    }

    // ---- Remote Transfer Controls ----

    fun pauseTransfer(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.pauseTransfer(taskId)
    }

    fun resumeTransfer(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.resumeTransfer(taskId)
    }

    fun cancelTransfer(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.cancelTransfer(taskId)
    }

    fun retryTransfer(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.retryTransfer(taskId)
    }

    fun grantCellularOverride(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.grantCellularOverride(taskId)
    }

    fun removeTransfer(taskId: String) = viewModelScope.launch {
        remoteTransferQueue.removeTransfer(taskId)
    }

    // ---- Explorer & ONNX Controls ----

    fun cancelLiveTransferSession(sessionId: String) {
        transferNotificationController?.cancelTransferSession(sessionId)
    }

    fun cancelExplorerTransfer() {
        explorerTransferQueueManager.cancelActiveTransfer()
    }

    fun cancelOnnxDownload(modelId: String) {
        OnnxModelDownloadScheduler.cancelDownload(appContext, modelId)
    }

    fun overrideOnnxDownloadOnCellular(modelId: String) = viewModelScope.launch {
        val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
        OnnxModelDownloadScheduler.enqueueDownload(
            context = appContext,
            modelId = modelId,
            allowMobileDataSetting = allowMobile,
            forceMobileDataOverride = true
        )
    }

    fun cancelFolderSyncWork(profileId: String) {
        FolderSyncWorkScheduler.cancelImmediateSync(appContext, profileId)
    }

    fun overrideFolderSyncOnCellular(profileId: String) = viewModelScope.launch {
        val entity = folderSyncDao?.getProfileById(profileId)
        if (entity != null) {
            val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
            FolderSyncWorkScheduler.enqueueImmediateSync(
                context = appContext,
                profile = entity.toDomain(),
                globalAllowMobileData = allowMobile,
                forceCellularOverride = true
            )
            _events.tryEmit(UiText.StringResource(R.string.activity_vm_mobile_override, entity.name))
        }
    }

    fun clearFinishedActiveItems() = viewModelScope.launch {
        jobQueueRepository.clearFinishedJobs()
        remoteTransferQueue.clearFinishedTransfers()
    }

    fun clearQueuedActiveItems() = viewModelScope.launch {
        jobQueueRepository.clearQueuedJobs()
        _events.tryEmit(UiText.StringResource(R.string.activity_vm_cleared_queued))
    }

    // ---- Network & Quota Controls ----

    fun retryServiceNow(serviceId: RemoteServiceId) = viewModelScope.launch {
        val result = networkChangeMonitor.retryNow(serviceId)
        val serviceLabel = appContext.getString(serviceId.displayNameRes)
        val statusLabel = result.statusMessage ?: appContext.getString(result.state.labelRes)
        _events.tryEmit(UiText.StringResource(R.string.activity_vm_status_pair, serviceLabel, statusLabel))
    }

    fun retryAllUnreachable() = viewModelScope.launch {
        networkChangeMonitor.retryAllUnreachableNow()
        _events.tryEmit(UiText.StringResource(R.string.activity_vm_reprobed))
    }

    fun recheckLocalIpNow(serviceId: RemoteServiceId) = viewModelScope.launch {
        val result = networkChangeMonitor.recheckLocalIpNow(serviceId)
        val serviceLabel = appContext.getString(serviceId.displayNameRes)
        val statusLabel = result.statusMessage ?: appContext.getString(result.state.labelRes)
        _events.tryEmit(UiText.StringResource(R.string.activity_vm_status_pair, serviceLabel, statusLabel))
    }

    // ---- Tab 2: History & 1-Tap Re-Run ----

    fun rerunHistoryEntry(
        entry: ActivityHistoryEntity,
        onLaunchLocalAi: (toolId: String, uri: Uri?) -> Unit,
        onLaunchIOPaintStudio: ((Uri?) -> Unit)? = null,
        onLaunchAiEnhancerStudio: ((Uri?) -> Unit)? = null,
        onLaunchVisionAiStudio: ((Uri?) -> Unit)? = null,
        onLaunchSnapOtterStudio: ((Uri?) -> Unit)? = null,
        onLaunchWorkflowBuilder: ((Uri?) -> Unit)? = null
    ) = viewModelScope.launch {
        val currentSettings = settingsPreferences.settingsState.value
        val currentConfigs = serverConfigRepository?.configsFlow?.value
        if (!canRerunEntry(entry, currentSettings, currentConfigs)) {
            _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_unavailable))
            return@launch
        }
        val resolvedPayload = entry.resolvedRerunPayload()
        when (entry.rerunTypeEnum) {
            ActivityRerunType.MEDIA_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.ARCHIVE_JOB -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = true
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_archive, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.REMOTE_TRANSFER -> {
                val req = RemoteTransferRequestCodec.deserialize(resolvedPayload)
                if (req != null) {
                    val outcome = remoteTransferQueue.enqueueTransfer(req)
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    when (outcome) {
                        is com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome.Enqueued ->
                            _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_transfer, req.title))
                        is com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome.Rejected ->
                            _events.tryEmit(UiText.DynamicString(outcome.reason))
                    }
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_transfer_failed))
                }
            }
            ActivityRerunType.FOLDER_SYNC -> {
                val profileId = resolvedPayload.trim()
                val entity = if (profileId.isNotBlank()) folderSyncDao?.getProfileById(profileId) else null
                if (entity != null) {
                    val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
                    FolderSyncWorkScheduler.enqueueImmediateSync(
                        context = appContext,
                        profile = entity.toDomain(),
                        globalAllowMobileData = allowMobile
                    )
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_restarted_sync, entity.name))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_sync_profile_missing))
                }
            }
            ActivityRerunType.AUTO_TAG_FOLDER -> {
                val parts = resolvedPayload.split("\u001F")
                val bucketId = parts.getOrNull(0).orEmpty()
                val bucketName = parts.getOrNull(1).orEmpty().ifBlank { appContext.getString(R.string.explorer_folder_fallback) }
                val overrideModel = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                if (bucketId.isNotBlank()) {
                    AutoTagWorkScheduler.enqueueFolderAutoTag(
                        context = appContext,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        perJobOverrideModelId = overrideModel
                    )
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_restarted_auto_tag, bucketName))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_auto_tag_missing_folder))
                }
            }
            ActivityRerunType.LIBRARY_AUTO_TAG_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_restarted_auto_tag, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.LOCAL_AI_STUDIO -> {
                val parts = resolvedPayload.split("\u001F")
                val toolId = parts.getOrNull(0).orEmpty().ifBlank { "bg_remover" }
                val uriStr = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                onLaunchLocalAi(toolId, uriStr?.let(Uri::parse))
            }
            ActivityRerunType.IOPAINT_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_iopaint, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.AI_ENHANCER_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_enhancer, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.IOPAINT_STUDIO -> {
                val uriStr = resolvedPayload.trim().takeIf { it.isNotBlank() }
                if (onLaunchIOPaintStudio != null) {
                    onLaunchIOPaintStudio(uriStr?.let(Uri::parse))
                } else {
                    _events.tryEmit(
                        UiText.StringResource(
                            R.string.activity_vm_route_unavailable,
                            appContext.getString(R.string.drawer_item_iopaint_studio)
                        )
                    )
                }
            }
            ActivityRerunType.AI_ENHANCER_STUDIO -> {
                val uriStr = resolvedPayload.trim().takeIf { it.isNotBlank() }
                if (onLaunchAiEnhancerStudio != null) {
                    onLaunchAiEnhancerStudio(uriStr?.let(Uri::parse))
                } else {
                    _events.tryEmit(
                        UiText.StringResource(
                            R.string.activity_vm_route_unavailable,
                            appContext.getString(R.string.drawer_item_ai_enhancer)
                        )
                    )
                }
            }
            ActivityRerunType.VISION_LLM_STUDIO -> {
                val uriStr = resolvedPayload.trim().takeIf { it.isNotBlank() }
                if (onLaunchVisionAiStudio != null) {
                    onLaunchVisionAiStudio(uriStr?.let(Uri::parse))
                } else {
                    _events.tryEmit(
                        UiText.StringResource(
                            R.string.activity_vm_route_unavailable,
                            appContext.getString(R.string.drawer_item_vision_ai_studio)
                        )
                    )
                }
            }
            ActivityRerunType.SNAPOTTER_STUDIO -> {
                val uriStr = resolvedPayload.trim().takeIf { it.isNotBlank() }
                if (onLaunchSnapOtterStudio != null) {
                    onLaunchSnapOtterStudio(uriStr?.let(Uri::parse))
                } else {
                    _events.tryEmit(
                        UiText.StringResource(
                            R.string.activity_vm_route_unavailable,
                            appContext.getString(R.string.drawer_item_snapotter_studio)
                        )
                    )
                }
            }
            ActivityRerunType.WORKFLOW_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_workflow, entry.title))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.WORKFLOW_BUILDER -> {
                val uriStr = resolvedPayload.trim().takeIf { it.isNotBlank() }
                if (onLaunchWorkflowBuilder != null) {
                    onLaunchWorkflowBuilder(uriStr?.let(Uri::parse))
                } else {
                    _events.tryEmit(
                        UiText.StringResource(
                            R.string.activity_vm_route_unavailable,
                            appContext.getString(R.string.drawer_item_workflow_builder)
                        )
                    )
                }
            }
            ActivityRerunType.ONNX_MODEL_DOWNLOAD -> {
                val modelId = resolvedPayload.trim()
                if (modelId.isNotBlank()) {
                    val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
                    OnnxModelDownloadScheduler.enqueueDownload(
                        context = appContext,
                        modelId = modelId,
                        allowMobileDataSetting = allowMobile
                    )
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_requeued_model, modelId))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_model_missing))
                }
            }
            ActivityRerunType.AI_STEM_SUBTITLE_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.ai_stems_queued_msg, 1))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.FORMAT_CONVERSION_BATCH -> {
                val id = jobQueueRepository.rerunBatchPayload(
                    title = entry.title,
                    serializedPayload = resolvedPayload,
                    isArchive = false
                )
                if (id != null) {
                    selectedTabFlow.value = ActivityHubTab.ACTIVE_QUEUED
                    _events.tryEmit(UiText.StringResource(R.string.conversion_queued_snackbar))
                } else {
                    _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_missing_payload))
                }
            }
            ActivityRerunType.NONE -> {
                _events.tryEmit(UiText.StringResource(R.string.activity_vm_rerun_unsupported))
            }
        }
    }

    fun deleteHistoryEntry(id: String) = viewModelScope.launch {
        activityHistoryRepository.deleteEntry(id)
    }

    fun clearHistory() = viewModelScope.launch {
        activityHistoryRepository.clearHistory()
    }

    companion object {
        fun canRerunEntry(
            entry: ActivityHistoryEntity,
            settings: AppSettings,
            configs: Map<RemoteServiceId, RemoteServiceConfig>?
        ): Boolean {
            if (entry.rerunTypeEnum == ActivityRerunType.NONE || entry.rerunPayload.isBlank()) {
                return false
            }
            fun serviceReady(serviceId: RemoteServiceId): Boolean {
                if (!serviceId.featureIds.all { settings.isFeatureIdVisible(it) }) return false
                if (serviceId.isCloudByok && !settings.isExternalCloudByokPermitted) return false
                if (configs == null) return true
                return configs[serviceId]?.isActivelyConfigured(settings) == true
            }
            val entryService = RemoteServiceId.fromId(entry.serviceId)
            return when (entry.rerunTypeEnum) {
                ActivityRerunType.NONE -> false
                ActivityRerunType.MEDIA_BATCH -> settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)
                ActivityRerunType.ARCHIVE_JOB -> settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)
                ActivityRerunType.REMOTE_TRANSFER -> {
                    val req = RemoteTransferRequestCodec.deserialize(entry.resolvedRerunPayload())
                    val sid = req?.serviceId ?: entryService ?: return false
                    serviceReady(sid)
                }
                ActivityRerunType.FOLDER_SYNC ->
                    settings.isFeatureVisible(AppFeature.FOLDER_SYNC) &&
                        (entryService == null || serviceReady(entryService))
                ActivityRerunType.AUTO_TAG_FOLDER,
                ActivityRerunType.LIBRARY_AUTO_TAG_BATCH ->
                    if (entryService == null) {
                        settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) ||
                            settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO)
                    } else {
                        serviceReady(entryService)
                    }
                ActivityRerunType.LOCAL_AI_STUDIO -> {
                    val toolId = entry.resolvedRerunPayload().split("\u001F").getOrNull(0).orEmpty().ifBlank { "bg_remover" }
                    val feature = when (LocalAiStudioTool.fromId(toolId)) {
                        LocalAiStudioTool.BACKGROUND_REMOVER -> AppFeature.LOCAL_AI_BG_REMOVER
                        LocalAiStudioTool.MAGIC_ERASER -> AppFeature.LOCAL_AI_MAGIC_ERASER
                        LocalAiStudioTool.UPSCALER_AND_FACE -> AppFeature.LOCAL_AI_UPSCALER_FACE
                        LocalAiStudioTool.OFFLINE_OCR -> AppFeature.LOCAL_AI_OCR
                        LocalAiStudioTool.AUTO_TAGGER -> AppFeature.LOCAL_AI_AUTO_TAGGING
                    }
                    settings.isFeatureVisible(feature)
                }
                ActivityRerunType.IOPAINT_BATCH,
                ActivityRerunType.IOPAINT_STUDIO ->
                    settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO) &&
                        serviceReady(entryService ?: RemoteServiceId.IOPAINT)
                ActivityRerunType.AI_ENHANCER_BATCH ->
                    settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER) &&
                        (entryService == null || serviceReady(entryService))
                ActivityRerunType.AI_ENHANCER_STUDIO ->
                    settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)
                ActivityRerunType.VISION_LLM_STUDIO ->
                    settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO) &&
                        if (entryService != null) {
                            serviceReady(entryService)
                        } else if (configs != null) {
                            listOf(
                                RemoteServiceId.SELF_HOSTED_LLM,
                                RemoteServiceId.OPENAI_COMPATIBLE,
                                RemoteServiceId.GEMINI_CLOUD
                            ).any { serviceReady(it) }
                        } else {
                            true
                        }
                ActivityRerunType.SNAPOTTER_STUDIO ->
                    settings.isFeatureVisible(AppFeature.IOPAINT_SNAPOTTER) &&
                        serviceReady(entryService ?: RemoteServiceId.SNAPOTTER)
                ActivityRerunType.WORKFLOW_BATCH,
                ActivityRerunType.WORKFLOW_BUILDER ->
                    settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)
                ActivityRerunType.ONNX_MODEL_DOWNLOAD ->
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
                ActivityRerunType.AI_STEM_SUBTITLE_BATCH ->
                    settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)
                ActivityRerunType.FORMAT_CONVERSION_BATCH -> {
                    val spec = com.danielsapps.suite1337.core.worker.FormatConversionBatchWorker
                        .loadSpec(entry.resolvedRerunPayload())
                    spec != null &&
                        com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
                            .targetById(spec.targetId)?.isVisible(settings) == true &&
                        (!spec.options.encryptArchiveAes256 || spec.options.ephemeralSecretKey == null)
                }
            }
        }

        fun factory(
            context: Context,
            jobQueueRepository: JobQueueRepository,
            remoteTransferQueue: RemoteTransferQueue,
            explorerTransferQueueManager: ExplorerTransferQueueManager,
            activityHistoryRepository: ActivityHistoryRepository,
            serviceQuotaMonitor: ServiceQuotaMonitor,
            networkChangeMonitor: NetworkChangeMonitor,
            settingsPreferences: AppSettingsPreferences,
            folderSyncDao: FolderSyncDao? = null,
            serverConfigRepository: ServerConfigRepository? = null,
            multiLaneJobScheduler: MultiLaneJobScheduler? = null,
            transferNotificationController: TransferProgressNotificationController? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ActivityHubViewModel(
                    appContext = context.applicationContext,
                    jobQueueRepository = jobQueueRepository,
                    remoteTransferQueue = remoteTransferQueue,
                    explorerTransferQueueManager = explorerTransferQueueManager,
                    activityHistoryRepository = activityHistoryRepository,
                    serviceQuotaMonitor = serviceQuotaMonitor,
                    networkChangeMonitor = networkChangeMonitor,
                    settingsPreferences = settingsPreferences,
                    folderSyncDao = folderSyncDao,
                    serverConfigRepository = serverConfigRepository,
                    multiLaneJobScheduler = multiLaneJobScheduler,
                    transferNotificationController = transferNotificationController
                ) as T
            }
        }
    }
}
