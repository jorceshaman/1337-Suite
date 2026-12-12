package com.danielsapps.suite1337.core.remote.transfer

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.VaultCipher
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.RemoteCapacityCheckResult
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.storage.ExportCompletedEvent
import com.danielsapps.suite1337.core.storage.ExportCompletionHook
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.RemoteTransferDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class TransferPolicySettingsSnapshot(
    val allowMobileDataTransfers: Boolean = true,
    val autoUploadExportsEnabled: Boolean = false,
    val autoUploadTargetServiceId: RemoteServiceId? = null,
    val autoUploadRemotePath: String = "",
    val protectedBucketIds: Set<String> = emptySet(),
    val hiddenFeatureIds: Set<String> = emptySet(),
    val showAllFeatures: Boolean = false
)

/**
 * Android 15/16-safe remote transfer queue orchestrating uploads, downloads, and sync jobs via
 * constrained `WorkManager` tasks and mirroring lifecycle/delay telemetry into [UnifiedTransferRegistry].
 */
class RemoteTransferQueue(
    private val transferDao: RemoteTransferDao,
    private val endpointResolver: TwoTierEndpointResolver,
    private val networkMonitor: NetworkChangeMonitor,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val privacyGuard: CloudAiPrivacyGuard,
    private val localSpaceProbe: LocalDiskSpaceProbe,
    private val workScheduler: TransferWorkScheduler,
    private val settingsProvider: suspend () -> TransferPolicySettingsSnapshot,
    private val activityHistoryRepository: ActivityHistoryRepository? = null,
    private val executor: RemoteTransferExecutor = DefaultNoopTransferExecutor,
    private val sessionUriCipher: VaultCipher? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val appContext: Context? = null,
    private val notificationController: TransferProgressNotificationController? = null,
    private val fgsQuotaTracker: ForegroundServiceQuotaTracker? = null,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    @Volatile
    var onSyncConstraintsUpdated: (suspend (Boolean) -> Unit)? = null

    val allTasksFlow: Flow<List<RemoteTransferEntity>> = transferDao.observeAll()
    val activeQueueFlow: Flow<List<RemoteTransferEntity>> = transferDao.observeActiveQueue()
    private val _liveProgressFlow = MutableStateFlow<Map<String, Long>>(emptyMap())
    val liveProgressFlow: StateFlow<Map<String, Long>> = _liveProgressFlow.asStateFlow()
    private val inFlightTaskIds = ConcurrentHashMap.newKeySet<String>()

    private val runner = RemoteTransferTaskExecutorRunner(
        transferDao = transferDao,
        endpointResolver = endpointResolver,
        transferPolicy = transferPolicy,
        quotaMonitor = quotaMonitor,
        executor = executor,
        activityHistoryRepository = activityHistoryRepository,
        sessionUriCipher = sessionUriCipher,
        clockMs = clockMs,
        appContext = appContext,
        notificationController = notificationController,
        unifiedTransferRegistry = unifiedTransferRegistry,
        liveProgressFlow = _liveProgressFlow,
        inFlightTaskIds = inFlightTaskIds,
        onCancelRequested = { taskId -> scope.launch { cancelTransfer(taskId) } }
    )

    val autoUploadExportHook = ExportCompletionHook { event: ExportCompletedEvent ->
        handleExportCompleted(event)
    }

    init {
        networkMonitor.registerWakeQueueListener { topology ->
            onNetworkOrRouteWoken(topology)
        }
        unifiedTransferRegistry?.let { reg ->
            val callbacks = TransferActionCallbacks(
                onPause = { id -> pauseTransfer(id.removePrefix(RemoteTransferQueueMapping.ID_PREFIX)) },
                onResume = { id -> resumeTransfer(id.removePrefix(RemoteTransferQueueMapping.ID_PREFIX)) },
                onAllowMetered = { id -> grantCellularOverride(id.removePrefix(RemoteTransferQueueMapping.ID_PREFIX)) },
                onCancelAndDelete = { id -> cancelTransfer(id.removePrefix(RemoteTransferQueueMapping.ID_PREFIX)) }
            )
            listOf(
                com.danielsapps.suite1337.data.local.TransferMechanism.MUSIC,
                com.danielsapps.suite1337.data.local.TransferMechanism.AUDIOBOOKS_PODCASTS,
                com.danielsapps.suite1337.data.local.TransferMechanism.MEDIA_SERVER,
                com.danielsapps.suite1337.data.local.TransferMechanism.BOOKS_DOCS
            ).forEach { mech -> reg.registerMechanismHandlers(mech, callbacks) }
        }
    }

    suspend fun enqueueTransfer(request: RemoteTransferRequest): TransferEnqueueOutcome {
        val settings = settingsProvider()
        val privacyDecision = privacyGuard.evaluateTarget(
            serviceId = request.serviceId,
            activeConnectionState = endpointResolver.getSnapshot(request.serviceId).state,
            localPathOrUri = request.localUriOrPath,
            bucketId = request.bucketId,
            protectedBucketIds = settings.protectedBucketIds,
            isBatchOrAutoUpload = request.isAutoUpload
        )
        if (privacyDecision is CloudPrivacyDecision.Blocked) {
            return TransferEnqueueOutcome.Rejected(privacyDecision.reason)
        }

        if (request.direction == RemoteTransferDirection.DOWNLOAD && request.totalBytes > 0L) {
            val localFree = localSpaceProbe.availableBytes(request.localUriOrPath)
            if (localFree != null && localFree < request.totalBytes + LOCAL_DISK_HEADROOM_BYTES) {
                val freeStr = ServiceQuotaMonitor.formatBytes(localFree)
                val needStr = ServiceQuotaMonitor.formatBytes(request.totalBytes + LOCAL_DISK_HEADROOM_BYTES)
                return TransferEnqueueOutcome.Rejected(
                    appContext?.getString(R.string.xfer_queue_low_space, freeStr, needStr)
                        ?: "Not enough device storage ($freeStr free, need $needStr)."
                )
            }
        }

        val isUpload = request.direction != RemoteTransferDirection.DOWNLOAD
        val capacityResult = quotaMonitor.validateRemoteCapacity(
            serviceId = request.serviceId,
            transferBytes = request.totalBytes,
            isUpload = isUpload,
            nowMs = clockMs()
        )
        when (capacityResult) {
            is RemoteCapacityCheckResult.Rejected -> return TransferEnqueueOutcome.Rejected(capacityResult.reason)
            is RemoteCapacityCheckResult.DeferUntilTier1 -> {
                val now = clockMs()
                val deferred = RemoteTransferEntity(
                    id = UUID.randomUUID().toString(),
                    workRequestId = null,
                    serviceId = request.serviceId.id,
                    direction = request.direction.name,
                    title = request.title,
                    localUriOrPath = request.localUriOrPath,
                    remotePath = request.remotePath,
                    mimeType = request.mimeType,
                    totalBytes = request.totalBytes,
                    bytesTransferred = 0L,
                    status = RemoteTransferStatus.DEFERRED_FOR_TIER_1.name,
                    statusDetail = capacityResult.reason,
                    activeTierLabel = endpointResolver.getSnapshot(request.serviceId).state.label,
                    allowCellularOverride = request.allowCellularOverride,
                    isAutoUpload = request.isAutoUpload,
                    sha1Hex = request.sha1Hex,
                    createdAtMs = now,
                    updatedAtMs = now
                )
                transferDao.upsert(deferred)
                RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, deferred)
                return TransferEnqueueOutcome.Enqueued(deferred, waitingForWifi = false, deferredForTier1 = true)
            }
            RemoteCapacityCheckResult.Allowed -> Unit
        }

        val now = clockMs()
        val taskId = UUID.randomUUID().toString()
        val allowMobile = settings.allowMobileDataTransfers || request.allowCellularOverride
        val topology = networkMonitor.topologyFlow.value
        val waitingForWifi = !allowMobile && (!topology.hasAnyNetwork || !topology.isUnmetered)
        val initialStatus = if (waitingForWifi) RemoteTransferStatus.WAITING_FOR_WIFI else RemoteTransferStatus.QUEUED
        val detail = if (waitingForWifi) {
            appContext?.getString(R.string.xfer_queue_waiting_wifi) ?: "Waiting for Wi-Fi (tap Use Mobile Data to override)"
        } else {
            appContext?.getString(R.string.xfer_queue_queued) ?: "Waiting in queue…"
        }
        val workId = workScheduler.enqueue(taskId = taskId, allowMobileData = allowMobile)
        val entity = RemoteTransferEntity(
            id = taskId,
            workRequestId = workId,
            serviceId = request.serviceId.id,
            direction = request.direction.name,
            title = request.title,
            localUriOrPath = request.localUriOrPath,
            remotePath = request.remotePath,
            mimeType = request.mimeType,
            totalBytes = request.totalBytes,
            bytesTransferred = 0L,
            status = initialStatus.name,
            statusDetail = detail,
            activeTierLabel = endpointResolver.getSnapshot(request.serviceId).state.label,
            allowCellularOverride = request.allowCellularOverride,
            isAutoUpload = request.isAutoUpload,
            sha1Hex = request.sha1Hex,
            createdAtMs = now,
            updatedAtMs = now
        )
        transferDao.upsert(entity)
        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, entity)
        return TransferEnqueueOutcome.Enqueued(entity, waitingForWifi = waitingForWifi, deferredForTier1 = false)
    }

    suspend fun grantCellularOverride(taskId: String) {
        val existing = transferDao.getById(taskId) ?: return
        val newWorkId = workScheduler.enqueue(taskId = taskId, allowMobileData = true)
        val updated = existing.copy(
            workRequestId = newWorkId,
            allowCellularOverride = true,
            status = RemoteTransferStatus.QUEUED.name,
            statusDetail = appContext?.getString(R.string.xfer_queue_cellular_queued) ?: "Mobile data enabled • Waiting in queue",
            errorMessage = null,
            updatedAtMs = clockMs()
        )
        transferDao.upsert(updated)
        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
    }

    suspend fun syncNetworkConstraints(allowMobileData: Boolean) {
        val pending = transferDao.getPendingOrWaiting()
        val topology = networkMonitor.topologyFlow.value
        val now = clockMs()
        pending.forEach { task ->
            if (task.statusEnum == RemoteTransferStatus.DEFERRED_FOR_TIER_1 ||
                task.statusEnum == RemoteTransferStatus.WAITING_FOR_SERVER
            ) return@forEach
            val effectiveAllowMobile = allowMobileData || task.allowCellularOverride
            val newWorkId = workScheduler.enqueue(task.id, allowMobileData = effectiveAllowMobile)
            val nextStatus = if (!effectiveAllowMobile && !topology.isUnmetered) RemoteTransferStatus.WAITING_FOR_WIFI else RemoteTransferStatus.QUEUED
            val nextDetail = if (nextStatus == RemoteTransferStatus.WAITING_FOR_WIFI) {
                appContext?.getString(R.string.xfer_queue_waiting_wifi) ?: "Waiting for Wi-Fi (tap Use Mobile Data to override)"
            } else {
                appContext?.getString(R.string.xfer_queue_queued) ?: "Waiting in queue…"
            }
            val updated = task.copy(workRequestId = newWorkId, status = nextStatus.name, statusDetail = nextDetail, updatedAtMs = now)
            transferDao.upsert(updated)
            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
        }
        onSyncConstraintsUpdated?.let { runCatching { it(allowMobileData) } }
    }

    suspend fun pauseTransfer(taskId: String) {
        val existing = transferDao.getById(taskId) ?: return
        workScheduler.cancel(taskId, existing.workRequestId)
        val updated = existing.copy(
            workRequestId = null,
            status = RemoteTransferStatus.PAUSED.name,
            statusDetail = appContext?.getString(R.string.xfer_queue_paused_pct, existing.progressPercent) ?: "Paused at ${existing.progressPercent}%",
            updatedAtMs = clockMs()
        )
        transferDao.upsert(updated)
        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
    }

    suspend fun resumeTransfer(taskId: String) {
        val existing = transferDao.getById(taskId) ?: return
        val settings = settingsProvider()
        val allowMobile = settings.allowMobileDataTransfers || existing.allowCellularOverride
        val topology = networkMonitor.topologyFlow.value
        val waitingWifi = !allowMobile && !topology.isUnmetered
        val newWorkId = workScheduler.enqueue(taskId, allowMobileData = allowMobile)
        val updated = existing.copy(
            workRequestId = newWorkId,
            status = if (waitingWifi) RemoteTransferStatus.WAITING_FOR_WIFI.name else RemoteTransferStatus.QUEUED.name,
            statusDetail = if (waitingWifi) {
                appContext?.getString(R.string.xfer_queue_waiting_wifi_resume, existing.progressPercent)
                    ?: "Waiting for Wi-Fi (resuming from ${existing.progressPercent}%)"
            } else {
                appContext?.getString(R.string.xfer_queue_resuming_pct, existing.progressPercent)
                    ?: "Resuming from ${existing.progressPercent}%…"
            },
            errorMessage = null,
            updatedAtMs = clockMs()
        )
        transferDao.upsert(updated)
        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
    }

    suspend fun retryTransfer(taskId: String) {
        val existing = transferDao.getById(taskId) ?: return
        val serviceId = RemoteServiceId.fromId(existing.serviceId) ?: return
        val settings = settingsProvider()
        val isUpload = existing.directionEnum != RemoteTransferDirection.DOWNLOAD
        val capacity = quotaMonitor.validateRemoteCapacity(serviceId, existing.totalBytes, isUpload, clockMs())
        if (capacity is RemoteCapacityCheckResult.Rejected) {
            val failed = existing.copy(
                status = RemoteTransferStatus.FAILED.name,
                statusDetail = appContext?.getString(R.string.xfer_queue_blocked_quota) ?: "Blocked by storage or transfer limit",
                resumableSessionUri = null,
                resumableSessionCreatedAtMs = 0L,
                errorMessage = SensitiveErrorSanitizer.sanitizeMessage(capacity.reason),
                updatedAtMs = clockMs()
            )
            transferDao.upsert(failed)
            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, failed)
            return
        }
        val allowMobile = settings.allowMobileDataTransfers || existing.allowCellularOverride
        val workId = workScheduler.enqueue(taskId, allowMobileData = allowMobile)
        val updated = existing.copy(
            workRequestId = workId,
            status = RemoteTransferStatus.QUEUED.name,
            statusDetail = appContext?.getString(R.string.xfer_queue_requeued) ?: "Re-queued for transfer",
            errorMessage = null,
            updatedAtMs = clockMs()
        )
        transferDao.upsert(updated)
        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
    }

    suspend fun cancelTransfer(taskId: String) {
        val existing = transferDao.getById(taskId)
        if (existing != null) {
            workScheduler.cancel(taskId, existing.workRequestId)
            val updated = existing.copy(
                workRequestId = null,
                status = RemoteTransferStatus.CANCELLED.name,
                statusDetail = appContext?.getString(R.string.xfer_queue_cancelled) ?: "Cancelled",
                resumableSessionUri = null,
                resumableSessionCreatedAtMs = 0L,
                updatedAtMs = clockMs()
            )
            transferDao.upsert(updated)
            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
        }
        val sessionId = "${RemoteTransferQueueMapping.ID_PREFIX}$taskId"
        notificationController?.cancelTransferSession(sessionId)
        unifiedTransferRegistry?.clearLiveProgress(sessionId)
        unifiedTransferRegistry?.ledger?.cancelAndDeletePartial(sessionId)
        appContext?.cacheDir?.let { cacheRoot ->
            listOf("immich_transfer_tmp", "jellyfin_transfer_tmp", "navidrome_transfer_tmp", "opds_transfer_tmp")
                .forEach { dirName ->
                    runCatching { java.io.File(cacheRoot, "$dirName/$taskId.part").takeIf { it.exists() }?.delete() }
                }
        }
    }

    suspend fun removeTransfer(taskId: String) {
        val existing = transferDao.getById(taskId)
        if (existing?.statusEnum?.isActiveOrPending == true) workScheduler.cancel(taskId, existing.workRequestId)
        transferDao.deleteById(taskId)
        unifiedTransferRegistry?.ledger?.cancelAndDeletePartial("${RemoteTransferQueueMapping.ID_PREFIX}$taskId")
    }

    suspend fun clearFinishedTransfers() {
        transferDao.clearTerminalTasks()
    }

    suspend fun onNetworkOrRouteWoken(topology: NetworkTopologySnapshot) {
        val waiting = transferDao.getPendingOrWaiting()
        if (waiting.isEmpty()) return
        val settings = settingsProvider()
        val now = clockMs()
        waiting.sortedWith(
            compareByDescending<RemoteTransferEntity> { it.priority }
                .then(ServiceTransferPolicy.smallestFirstComparator())
        ).forEach { task ->
            val serviceId = RemoteServiceId.fromId(task.serviceId) ?: return@forEach
            val endpoint = endpointResolver.getSnapshot(serviceId)
            when (task.statusEnum) {
                RemoteTransferStatus.DEFERRED_FOR_TIER_1 -> {
                    val isUpload = task.directionEnum != RemoteTransferDirection.DOWNLOAD
                    val recheck = quotaMonitor.validateRemoteCapacity(serviceId, task.totalBytes, isUpload, now)
                    if (recheck is RemoteCapacityCheckResult.Allowed && endpoint.state.isReachable) {
                        val allowMobile = settings.allowMobileDataTransfers || task.allowCellularOverride
                        val workId = workScheduler.enqueue(task.id, allowMobileData = allowMobile)
                        val updated = task.copy(
                            workRequestId = workId,
                            status = RemoteTransferStatus.QUEUED.name,
                            statusDetail = appContext?.getString(R.string.xfer_queue_woken_local) ?: "Local Wi-Fi Address ready • Resuming",
                            activeTierLabel = endpoint.state.label,
                            updatedAtMs = now
                        )
                        transferDao.upsert(updated)
                        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
                    }
                }
                RemoteTransferStatus.WAITING_FOR_SERVER -> {
                    if (endpoint.state.isReachable) {
                        val allowMobile = settings.allowMobileDataTransfers || task.allowCellularOverride
                        val workId = workScheduler.enqueue(task.id, allowMobileData = allowMobile)
                        val updated = task.copy(
                            workRequestId = workId,
                            status = RemoteTransferStatus.QUEUED.name,
                            statusDetail = appContext?.getString(R.string.xfer_queue_woken_server, endpoint.state.label)
                                ?: "Server reachable (${endpoint.state.label}) • Resuming",
                            activeTierLabel = endpoint.state.label,
                            updatedAtMs = now
                        )
                        transferDao.upsert(updated)
                        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
                    }
                }
                RemoteTransferStatus.WAITING_FOR_WIFI -> {
                    if (topology.isUnmetered && !settings.allowMobileDataTransfers && !task.allowCellularOverride) {
                        val updated = task.copy(
                            status = RemoteTransferStatus.QUEUED.name,
                            statusDetail = appContext?.getString(R.string.xfer_queue_woken_wifi) ?: "Wi-Fi connected • Resuming",
                            updatedAtMs = now
                        )
                        transferDao.upsert(updated)
                        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, updated)
                    }
                }
                else -> Unit
            }
        }
    }

    suspend fun drainServiceQueueConcurrently(firstTaskId: String, isStopped: () -> Boolean): WorkerOutcome {
        val firstOutcome = executeWorkerTask(firstTaskId, isStopped)
        val firstTask = transferDao.getById(firstTaskId) ?: return firstOutcome
        val serviceId = RemoteServiceId.fromId(firstTask.serviceId) ?: return firstOutcome
        val isUpload = firstTask.directionEnum != RemoteTransferDirection.DOWNLOAD
        val maxWorkers = ServiceTransferPolicy.maxConcurrentWorkersFor(serviceId, isUpload).coerceAtLeast(1)
        if (maxWorkers <= 1) return firstOutcome
        val siblings = transferDao.getPendingForService(serviceId.id)
            .filter { it.id != firstTaskId && it.statusEnum == RemoteTransferStatus.QUEUED && !inFlightTaskIds.contains(it.id) }
        if (siblings.isEmpty()) return firstOutcome
        val sem = Semaphore(maxWorkers)
        coroutineScope {
            siblings.map { sibling ->
                async {
                    if (isStopped()) return@async
                    sem.withPermit {
                        if (!isStopped()) runCatching { executeWorkerTask(sibling.id, isStopped) }
                    }
                }
            }.awaitAll()
        }
        return firstOutcome
    }

    suspend fun executeWorkerTask(taskId: String, isStopped: () -> Boolean): WorkerOutcome =
        runner.executeWorkerTask(taskId, isStopped)

    private suspend fun handleExportCompleted(event: ExportCompletedEvent) {
        val settings = settingsProvider()
        if (!settings.autoUploadExportsEnabled) return
        val targetService = settings.autoUploadTargetServiceId ?: RemoteServiceId.IMMICH
        if (!targetService.supportsTransferUploads) return
        if (!settings.showAllFeatures && targetService.featureIds.any { it in settings.hiddenFeatureIds }) return
        if (privacyGuard.isProtectedMediaLocation(localPathOrUri = event.exportedUri.toString()) ||
            event.relativePath?.let { rel ->
                rel.split('/', '\\').any { seg -> seg.startsWith(".") && seg.length > 1 } ||
                    ".nomedia" in rel.lowercase(Locale.US)
            } == true
        ) return
        val remoteDir = settings.autoUploadRemotePath.trim().trimEnd('/')
        val remoteTarget = if (remoteDir.isBlank()) event.displayName else "$remoteDir/${event.displayName}"
        enqueueTransfer(
            RemoteTransferRequest(
                serviceId = targetService,
                direction = RemoteTransferDirection.UPLOAD,
                title = appContext?.getString(R.string.xfer_queue_auto_upload_title, event.displayName) ?: "Auto-Upload: ${event.displayName}",
                localUriOrPath = event.exportedUri.toString(),
                remotePath = remoteTarget,
                mimeType = event.mimeType,
                totalBytes = event.sizeBytes,
                allowCellularOverride = false,
                isAutoUpload = true,
                sha1Hex = event.sha1Hex
            )
        )
    }

    enum class WorkerOutcome {
        Success,
        RetryLater,
        Failure
    }

    companion object {
        const val LOCAL_DISK_HEADROOM_BYTES = 32L * 1024L * 1024L
        const val MAX_RETRY_ATTEMPTS = 8
    }
}
