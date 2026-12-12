package com.danielsapps.suite1337.core.remote.transfer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.VaultCipher
import com.danielsapps.suite1337.core.remote.auth.VaultDecryptResult
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.RemoteCapacityCheckResult
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.RemoteTransferDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.settings.displayNameRes
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal object RemoteTransferQueueMapping {
    const val ID_PREFIX = "remote_task:"
    const val SESSION_URI_ENC_PREFIX = "ENCv1:"

    fun mapServiceIdToMechanism(serviceId: RemoteServiceId): TransferMechanism = when (serviceId) {
        RemoteServiceId.NAVIDROME -> TransferMechanism.MUSIC
        RemoteServiceId.AUDIOBOOKSHELF,
        RemoteServiceId.GPODDER -> TransferMechanism.AUDIOBOOKS_PODCASTS
        RemoteServiceId.IMMICH,
        RemoteServiceId.JELLYFIN -> TransferMechanism.MEDIA_SERVER
        RemoteServiceId.OPDS,
        RemoteServiceId.PAPERLESS_NGX -> TransferMechanism.BOOKS_DOCS
        else -> TransferMechanism.FILE_BROWSER
    }

    suspend fun mirrorToUnifiedRegistry(
        registry: UnifiedTransferRegistry?,
        task: RemoteTransferEntity,
        delayReasonOverride: TransferDelayReason? = null,
        nextRetryAtMs: Long = 0L
    ) {
        val reg = registry ?: return
        val serviceId = RemoteServiceId.fromId(task.serviceId)
        val mechanism = serviceId?.let(::mapServiceIdToMechanism) ?: TransferMechanism.FILE_BROWSER
        val dir = if (task.directionEnum == RemoteTransferDirection.DOWNLOAD) {
            TransferRecordDirection.DOWNLOAD
        } else {
            TransferRecordDirection.UPLOAD
        }
        val state = when (task.statusEnum) {
            RemoteTransferStatus.RUNNING -> ResumableTransferState.ACTIVE
            RemoteTransferStatus.QUEUED -> ResumableTransferState.QUEUED
            RemoteTransferStatus.PAUSED -> ResumableTransferState.PAUSED_USER
            RemoteTransferStatus.WAITING_FOR_WIFI,
            RemoteTransferStatus.WAITING_FOR_SERVER,
            RemoteTransferStatus.DEFERRED_FOR_TIER_1 -> ResumableTransferState.DELAYED
            RemoteTransferStatus.SUCCEEDED -> ResumableTransferState.COMPLETED
            RemoteTransferStatus.FAILED,
            RemoteTransferStatus.CANCELLED -> ResumableTransferState.FAILED
        }
        val reason = delayReasonOverride ?: when (task.statusEnum) {
            RemoteTransferStatus.PAUSED -> TransferDelayReason.PAUSED_BY_USER
            RemoteTransferStatus.WAITING_FOR_WIFI -> TransferDelayReason.WAITING_FOR_WIFI
            RemoteTransferStatus.WAITING_FOR_SERVER -> TransferDelayReason.SERVER_UNREACHABLE
            RemoteTransferStatus.DEFERRED_FOR_TIER_1 -> TransferDelayReason.TIER_2_PROXY_SIZE_CAP
            else -> null
        }
        reg.ledger.upsertRaw(
            ResumableTransferEntity(
                transferId = "$ID_PREFIX${task.id}",
                batchId = task.serviceId,
                direction = dir.name,
                mechanism = mechanism.name,
                protocolLabel = serviceId?.displayName ?: task.serviceId,
                serverId = task.serviceId,
                title = task.title,
                sourceUri = if (dir == TransferRecordDirection.DOWNLOAD) task.remotePath else task.localUriOrPath,
                destParentUri = if (dir == TransferRecordDirection.DOWNLOAD) task.localUriOrPath else task.remotePath,
                destDisplayName = task.title,
                partUriOrToken = task.resumableSessionUri ?: task.localUriOrPath.takeIf { it.startsWith("/") }?.let {
                    ResumableTransferLedger.hiddenPartFileName(File(it).name)
                },
                confirmedBytes = task.bytesTransferred.coerceAtLeast(0L),
                totalBytes = task.totalBytes.coerceAtLeast(0L),
                isMoveDeleteSource = false,
                allowMeteredOverride = task.allowCellularOverride,
                state = state.name,
                delayReason = reason?.name,
                nextRetryAtMs = nextRetryAtMs,
                lastError = task.errorMessage,
                attemptCount = task.attemptCount,
                routeTierLabel = task.activeTierLabel,
                updatedAtMs = task.updatedAtMs
            )
        )
    }
}

internal class RemoteTransferTaskExecutorRunner(
    private val transferDao: RemoteTransferDao,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val executor: RemoteTransferExecutor,
    private val activityHistoryRepository: ActivityHistoryRepository?,
    private val sessionUriCipher: VaultCipher?,
    private val clockMs: () -> Long,
    private val appContext: Context?,
    private val notificationController: TransferProgressNotificationController?,
    private val unifiedTransferRegistry: UnifiedTransferRegistry?,
    private val liveProgressFlow: MutableStateFlow<Map<String, Long>>,
    private val inFlightTaskIds: MutableSet<String>,
    private val onCancelRequested: (String) -> Unit
) {
    suspend fun executeWorkerTask(taskId: String, isStopped: () -> Boolean): RemoteTransferQueue.WorkerOutcome {
        if (!inFlightTaskIds.add(taskId)) return RemoteTransferQueue.WorkerOutcome.Success
        try {
            val initial = transferDao.getById(taskId) ?: return RemoteTransferQueue.WorkerOutcome.Failure
            if (initial.statusEnum == RemoteTransferStatus.CANCELLED || initial.statusEnum == RemoteTransferStatus.PAUSED) {
                return RemoteTransferQueue.WorkerOutcome.Success
            }
            val serviceId = RemoteServiceId.fromId(initial.serviceId) ?: return RemoteTransferQueue.WorkerOutcome.Failure
            val startedAt = clockMs()

            var endpoint = endpointResolver.getSnapshot(serviceId)
            if (!endpoint.state.isReachable) endpoint = endpointResolver.resolve(serviceId)
            if (!endpoint.state.isReachable) {
                val serviceLabel = appContext?.getString(serviceId.displayNameRes) ?: serviceId.displayName
                val reasonLabel = endpoint.statusMessage ?: appContext?.getString(R.string.xfer_queue_unreachable) ?: "Unreachable"
                val waiting = initial.copy(
                    status = RemoteTransferStatus.WAITING_FOR_SERVER.name,
                    statusDetail = appContext?.getString(R.string.xfer_queue_waiting_server, serviceLabel, reasonLabel)
                        ?: "Waiting for $serviceLabel ($reasonLabel)",
                    activeTierLabel = endpoint.state.label,
                    updatedAtMs = clockMs()
                )
                transferDao.upsert(waiting)
                RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, waiting, TransferDelayReason.SERVER_UNREACHABLE)
                return RemoteTransferQueue.WorkerOutcome.RetryLater
            }

            val isUpload = initial.directionEnum != RemoteTransferDirection.DOWNLOAD
            when (val capacity = quotaMonitor.validateRemoteCapacity(serviceId, initial.totalBytes, isUpload, startedAt)) {
                is RemoteCapacityCheckResult.DeferUntilTier1 -> {
                    val deferred = initial.copy(
                        status = RemoteTransferStatus.DEFERRED_FOR_TIER_1.name,
                        statusDetail = capacity.reason,
                        activeTierLabel = endpoint.state.label,
                        updatedAtMs = clockMs()
                    )
                    transferDao.upsert(deferred)
                    RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, deferred, TransferDelayReason.TIER_2_PROXY_SIZE_CAP)
                    return RemoteTransferQueue.WorkerOutcome.Success
                }
                is RemoteCapacityCheckResult.Rejected -> {
                    val failed = initial.copy(
                        status = RemoteTransferStatus.FAILED.name,
                        statusDetail = appContext?.getString(R.string.xfer_queue_blocked_quota) ?: "Blocked by storage or transfer limit",
                        resumableSessionUri = null,
                        resumableSessionCreatedAtMs = 0L,
                        errorMessage = SensitiveErrorSanitizer.sanitizeMessage(capacity.reason),
                        updatedAtMs = clockMs()
                    )
                    transferDao.upsert(failed)
                    RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, failed, TransferDelayReason.REMOTE_QUOTA_EXCEEDED)
                    return RemoteTransferQueue.WorkerOutcome.Failure
                }
                RemoteCapacityCheckResult.Allowed -> Unit
            }

            val decryptedSessionUri = decryptSessionUri(initial.resumableSessionUri)
            val validSessionUri = if (ServiceTransferPolicy.isResumableSessionValid(decryptedSessionUri, initial.resumableSessionCreatedAtMs, startedAt)) {
                decryptedSessionUri
            } else {
                null
            }
            val resumeOffset = if (validSessionUri != null ||
                (serviceId != RemoteServiceId.GOOGLE_DRIVE &&
                    serviceId != RemoteServiceId.ONEDRIVE &&
                    serviceId != RemoteServiceId.NEXTCLOUD)
            ) {
                initial.bytesTransferred.coerceAtLeast(0L)
            } else {
                0L
            }

            val runningTask = initial.copy(
                status = RemoteTransferStatus.RUNNING.name,
                bytesTransferred = resumeOffset,
                resumableSessionUri = encryptSessionUri(validSessionUri),
                resumableSessionCreatedAtMs = if (validSessionUri != null) initial.resumableSessionCreatedAtMs else 0L,
                activeTierLabel = endpoint.state.label,
                statusDetail = appContext?.getString(R.string.xfer_queue_transferring, endpoint.state.label)
                    ?: "Transferring via ${endpoint.state.label}…",
                attemptCount = initial.attemptCount + 1,
                errorMessage = null,
                updatedAtMs = startedAt
            )
            transferDao.upsert(runningTask)
            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, runningTask)
            val inMemoryTask = runningTask.copy(resumableSessionUri = validSessionUri)

            val direction = if (initial.directionEnum == RemoteTransferDirection.DOWNLOAD) TransferDirection.DOWNLOAD else TransferDirection.UPLOAD
            val notifSessionId = "${RemoteTransferQueueMapping.ID_PREFIX}$taskId"
            val notifKind = if (initial.directionEnum == RemoteTransferDirection.DOWNLOAD) TransferOperationKind.DOWNLOAD else TransferOperationKind.UPLOAD
            val mechanismBadge = "${RemoteTransferQueueMapping.mapServiceIdToMechanism(serviceId).label} • ${serviceId.displayName}"
            val wmOwned = notificationController?.isWorkManagerForegroundOwned(notifSessionId) == true
            val srcKey = if (initial.directionEnum == RemoteTransferDirection.DOWNLOAD) initial.remotePath else initial.localUriOrPath
            val dstKey = if (initial.directionEnum == RemoteTransferDirection.DOWNLOAD) initial.localUriOrPath else initial.remotePath
            notificationController?.startSession(
                sessionId = notifSessionId,
                kind = notifKind,
                initialFileName = initial.title,
                totalItems = 1,
                totalBytes = initial.totalBytes.coerceAtLeast(0L),
                attemptStartOffsetBytes = resumeOffset,
                mechanismBadge = mechanismBadge,
                batchId = initial.serviceId,
                sourceUri = srcKey,
                destTarget = dstKey,
                allowStandaloneFgsPromotion = !wmOwned,
                onCancel = { onCancelRequested(taskId) }
            )
            var succeededCleanly = false
            var failedCleanly = false
            var cancelledCleanly = false
            var finalReportedBytes = resumeOffset
            var failureErr: Throwable? = null
            var failureMsg: String? = null

            return try {
                var lastDbCheckpointAtMs = 0L
                var lastPersistedSessionUri: String? = validSessionUri
                val effectiveIsStopped: () -> Boolean = {
                    isStopped() || notificationController?.isForegroundTimeoutTriggered(notifSessionId) == true
                }
                val result = transferPolicy.withTransferPermit(
                    serviceId = serviceId,
                    direction = direction,
                    sizeBytes = initial.totalBytes,
                    sessionKey = "${serviceId.id}:${endpoint.activeBaseUrl.orEmpty()}"
                ) {
                    executor.execute(
                        task = inMemoryTask,
                        activeBaseUrl = endpoint.activeBaseUrl,
                        isStopped = effectiveIsStopped,
                        onCheckpoint = { bytesTransferred, sessionUri, sessionCreatedAtMs ->
                            val clampedBytes = bytesTransferred.coerceAtLeast(0L)
                            finalReportedBytes = clampedBytes
                            liveProgressFlow.update { it + (taskId to clampedBytes) }
                            val snap = notificationController?.updateProgress(
                                sessionId = notifSessionId,
                                bytesTransferred = clampedBytes,
                                totalBytes = maxOf(initial.totalBytes, clampedBytes),
                                currentFileName = initial.title,
                                currentItemIndex = 1,
                                totalItems = 1
                            )
                            unifiedTransferRegistry?.updateLiveProgress(
                                transferId = "${RemoteTransferQueueMapping.ID_PREFIX}$taskId",
                                currentBytes = clampedBytes,
                                totalBytes = maxOf(initial.totalBytes, clampedBytes),
                                speedBytesPerSec = snap?.speedBytesPerSec ?: 0L,
                                etaSeconds = snap?.etaSeconds,
                                routeTierLabel = endpoint.state.label,
                                attemptStartOffsetBytes = resumeOffset,
                                state = ResumableTransferState.ACTIVE
                            )
                            val now = clockMs()
                            if (now - lastDbCheckpointAtMs >= 500L || sessionUri != lastPersistedSessionUri) {
                                lastDbCheckpointAtMs = now
                                lastPersistedSessionUri = sessionUri
                                transferDao.updateCheckpoint(taskId, clampedBytes, encryptSessionUri(sessionUri), sessionCreatedAtMs, now)
                            }
                        }
                    )
                }

                when (result) {
                    is RemoteTransferExecutionResult.Succeeded -> {
                        succeededCleanly = true
                        val finishedAt = clockMs()
                        val finalBytes = result.bytesTransferred.coerceAtLeast(initial.totalBytes)
                        finalReportedBytes = finalBytes
                        val tierLabel = result.tierLabel ?: endpoint.state.label
                        val doneTask = runningTask.copy(
                            status = RemoteTransferStatus.SUCCEEDED.name,
                            bytesTransferred = finalBytes,
                            totalBytes = finalBytes.coerceAtLeast(initial.totalBytes),
                            resumableSessionUri = null,
                            resumableSessionCreatedAtMs = 0L,
                            activeTierLabel = tierLabel,
                            statusDetail = appContext?.getString(R.string.xfer_queue_completed_via, tierLabel) ?: "Completed via $tierLabel",
                            outputUriString = result.outputUriString,
                            errorMessage = null,
                            updatedAtMs = finishedAt
                        )
                        transferDao.upsert(doneTask)
                        unifiedTransferRegistry?.clearLiveProgress("${RemoteTransferQueueMapping.ID_PREFIX}$taskId")
                        RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, doneTask)
                        quotaMonitor.recordTransferCompleted(
                            serviceId = serviceId,
                            uploadedBytes = if (isUpload) finalBytes else 0L,
                            downloadedBytes = if (!isUpload) finalBytes else 0L,
                            timestampMs = finishedAt
                        )
                        recordActivityHistory(
                            runningTask, tierLabel, finalBytes, result.outputUriString,
                            (finishedAt - startedAt).coerceAtLeast(0L),
                            appContext?.getString(R.string.xfer_queue_completed_status) ?: "Completed", null, finishedAt
                        )
                        RemoteTransferQueue.WorkerOutcome.Success
                    }
                    is RemoteTransferExecutionResult.Checkpointed -> {
                        val latest = transferDao.getById(taskId)
                        if (latest?.statusEnum == RemoteTransferStatus.CANCELLED || latest?.statusEnum == RemoteTransferStatus.PAUSED) {
                            RemoteTransferQueue.WorkerOutcome.Success
                        } else {
                            val base = latest ?: runningTask
                            val nextTask = base.copy(
                                status = RemoteTransferStatus.QUEUED.name,
                                bytesTransferred = result.bytesTransferred.coerceAtLeast(0L),
                                resumableSessionUri = result.resumableSessionUri?.let(::encryptSessionUri) ?: base.resumableSessionUri,
                                resumableSessionCreatedAtMs = if (result.resumableSessionCreatedAtMs > 0L) result.resumableSessionCreatedAtMs else base.resumableSessionCreatedAtMs,
                                statusDetail = result.detail,
                                updatedAtMs = clockMs()
                            )
                            transferDao.upsert(nextTask)
                            unifiedTransferRegistry?.clearLiveProgress("${RemoteTransferQueueMapping.ID_PREFIX}$taskId")
                            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(
                                unifiedTransferRegistry, nextTask,
                                delayReasonOverride = if (notificationController?.isForegroundTimeoutTriggered(notifSessionId) == true) {
                                    TransferDelayReason.OS_BACKGROUND_LIMIT
                                } else {
                                    TransferDelayReason.CONNECTION_LOST_RETRYING
                                }
                            )
                            RemoteTransferQueue.WorkerOutcome.RetryLater
                        }
                    }
                    is RemoteTransferExecutionResult.Failed -> {
                        val finishedAt = clockMs()
                        val safeError = SensitiveErrorSanitizer.sanitizeMessage(result.errorMessage)
                        val isAuth = result.httpStatusCode == 401 || result.httpStatusCode == 403 ||
                            safeError.orEmpty().lowercase().let { it.contains("error 40") || it.contains("error 44") || it.contains("auth") }
                        if (!isAuth && result.isRetryable && runningTask.attemptCount < RemoteTransferQueue.MAX_RETRY_ATTEMPTS) {
                            val backoffMs = ServiceTransferPolicy.computeBackoffDelayMs(
                                serviceId, runningTask.attemptCount, result.httpStatusCode, result.retryAfterSeconds
                            )
                            val waitSeconds = (backoffMs / 1000L).coerceAtLeast(1L)
                            val retryTask = runningTask.copy(
                                status = RemoteTransferStatus.WAITING_FOR_SERVER.name,
                                statusDetail = appContext?.getString(
                                    R.string.xfer_queue_retrying_after, waitSeconds, runningTask.attemptCount,
                                    RemoteTransferQueue.MAX_RETRY_ATTEMPTS, safeError.orEmpty()
                                ) ?: "Retrying in ${waitSeconds}s (attempt ${runningTask.attemptCount}/${RemoteTransferQueue.MAX_RETRY_ATTEMPTS})",
                                errorMessage = safeError,
                                updatedAtMs = finishedAt
                            )
                            transferDao.upsert(retryTask)
                            val retryReason = if (result.httpStatusCode == 429 || result.httpStatusCode == 503) {
                                TransferDelayReason.SERVER_RATE_LIMITED
                            } else {
                                TransferDelayReason.CONNECTION_LOST_RETRYING
                            }
                            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, retryTask, retryReason, finishedAt + backoffMs)
                            delay(backoffMs)
                            RemoteTransferQueue.WorkerOutcome.RetryLater
                        } else {
                            failedCleanly = true
                            failureMsg = safeError
                            val failedTask = runningTask.copy(
                                status = if (isAuth) RemoteTransferStatus.WAITING_FOR_SERVER.name else RemoteTransferStatus.FAILED.name,
                                statusDetail = appContext?.getString(R.string.xfer_queue_failed_status) ?: "Failed",
                                resumableSessionUri = null,
                                resumableSessionCreatedAtMs = 0L,
                                errorMessage = safeError,
                                updatedAtMs = finishedAt
                            )
                            transferDao.upsert(failedTask)
                            unifiedTransferRegistry?.clearLiveProgress("${RemoteTransferQueueMapping.ID_PREFIX}$taskId")
                            RemoteTransferQueueMapping.mirrorToUnifiedRegistry(
                                unifiedTransferRegistry, failedTask,
                                delayReasonOverride = if (isAuth) TransferDelayReason.AUTH_OR_LOCKOUT_GUARD else null
                            )
                            recordActivityHistory(
                                runningTask, endpoint.state.label, runningTask.bytesTransferred, null,
                                (finishedAt - startedAt).coerceAtLeast(0L),
                                appContext?.getString(R.string.xfer_queue_failed_status) ?: "Failed", safeError, finishedAt
                            )
                            RemoteTransferQueue.WorkerOutcome.Failure
                        }
                    }
                }
            } catch (ce: CancellationException) {
                val latest = transferDao.getById(taskId)
                if (latest?.statusEnum == RemoteTransferStatus.CANCELLED) cancelledCleanly = true
                if (latest != null && latest.statusEnum != RemoteTransferStatus.CANCELLED && latest.statusEnum != RemoteTransferStatus.PAUSED) {
                    val saved = latest.copy(
                        status = RemoteTransferStatus.QUEUED.name,
                        statusDetail = appContext?.getString(R.string.xfer_queue_checkpointed_pct, latest.progressPercent)
                            ?: "Progress saved at ${latest.progressPercent}% — waiting to resume",
                        updatedAtMs = clockMs()
                    )
                    transferDao.upsert(saved)
                    RemoteTransferQueueMapping.mirrorToUnifiedRegistry(unifiedTransferRegistry, saved, TransferDelayReason.CONNECTION_LOST_RETRYING)
                }
                throw ce
            } catch (t: Throwable) {
                failedCleanly = true
                failureErr = t
                val finishedAt = clockMs()
                val msg = SensitiveErrorSanitizer.sanitizeThrowableMessage(t, fallback = t.javaClass.simpleName)
                failureMsg = msg
                val isPermDenied = UnifiedTransferRegistry.isLocalNetworkPermissionError(t)
                val isAuth = UnifiedTransferRegistry.isAuthRejectionError(t)
                val errTask = runningTask.copy(
                    status = if (isAuth || isPermDenied) RemoteTransferStatus.WAITING_FOR_SERVER.name else RemoteTransferStatus.FAILED.name,
                    statusDetail = appContext?.getString(R.string.xfer_queue_failed_status) ?: "Failed",
                    resumableSessionUri = null,
                    resumableSessionCreatedAtMs = 0L,
                    errorMessage = msg,
                    updatedAtMs = finishedAt
                )
                transferDao.upsert(errTask)
                unifiedTransferRegistry?.clearLiveProgress("${RemoteTransferQueueMapping.ID_PREFIX}$taskId")
                RemoteTransferQueueMapping.mirrorToUnifiedRegistry(
                    unifiedTransferRegistry, errTask,
                    delayReasonOverride = when {
                        isPermDenied -> TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED
                        isAuth -> TransferDelayReason.AUTH_OR_LOCKOUT_GUARD
                        else -> null
                    }
                )
                recordActivityHistory(
                    runningTask, endpoint.state.label, runningTask.bytesTransferred, null,
                    (finishedAt - startedAt).coerceAtLeast(0L),
                    appContext?.getString(R.string.xfer_queue_failed_status) ?: "Failed", msg, finishedAt
                )
                RemoteTransferQueue.WorkerOutcome.Failure
            } finally {
                when {
                    cancelledCleanly -> notificationController?.cancelTransferSession(notifSessionId)
                    succeededCleanly -> notificationController?.completeSession(notifSessionId, finalReportedBytes, 1)
                    failedCleanly -> notificationController?.failSession(notifSessionId, error = failureErr, fallbackMessage = failureMsg)
                    else -> notificationController?.completeSession(notifSessionId, finalReportedBytes, 0, postSummary = false)
                }
            }
        } finally {
            inFlightTaskIds.remove(taskId)
            liveProgressFlow.update { it - taskId }
        }
    }

    private suspend fun recordActivityHistory(
        task: RemoteTransferEntity,
        tierLabel: String?,
        bytesProcessed: Long,
        outputUri: String?,
        durationMs: Long,
        status: String,
        errorMessage: String?,
        completedAtMs: Long
    ) {
        val repo = activityHistoryRepository ?: return
        val serviceId = RemoteServiceId.fromId(task.serviceId) ?: return
        val rerunPayload = RemoteTransferRequestCodec.serialize(
            RemoteTransferRequest(
                serviceId = serviceId,
                direction = task.directionEnum,
                title = task.title,
                localUriOrPath = task.localUriOrPath,
                remotePath = task.remotePath,
                mimeType = task.mimeType,
                totalBytes = task.totalBytes,
                allowCellularOverride = task.allowCellularOverride,
                isAutoUpload = task.isAutoUpload,
                sha1Hex = task.sha1Hex
            )
        )
        val category = if (task.directionEnum == RemoteTransferDirection.SYNC) ActivityCategory.SYNC else ActivityCategory.REMOTE_TRANSFER
        val serviceLabel = appContext?.getString(serviceId.displayNameRes) ?: serviceId.displayName
        val dirLabel = appContext?.getString(task.directionEnum.labelRes) ?: task.directionEnum.label
        repo.recordCompleted(
            id = "xfer:${task.id}",
            category = category,
            title = task.title,
            subtitle = appContext?.getString(R.string.xfer_queue_history_sub, serviceLabel, dirLabel, task.remotePath)
                ?: "$serviceLabel • $dirLabel • ${task.remotePath}",
            status = status,
            serviceId = serviceId.id,
            engineOrTierLabel = tierLabel,
            outputUriStrings = listOfNotNull(outputUri ?: task.localUriOrPath.takeIf { it.isNotBlank() }),
            rerunType = ActivityRerunType.REMOTE_TRANSFER,
            rerunPayload = rerunPayload,
            bytesProcessed = bytesProcessed,
            durationMs = durationMs,
            errorMessage = SensitiveErrorSanitizer.sanitizeMessage(errorMessage),
            completedAtMs = completedAtMs
        )
    }

    private fun encryptSessionUri(plain: String?): String? {
        if (plain.isNullOrBlank()) return null
        val cipher = sessionUriCipher ?: return plain
        if (plain.startsWith(RemoteTransferQueueMapping.SESSION_URI_ENC_PREFIX)) return plain
        return "${RemoteTransferQueueMapping.SESSION_URI_ENC_PREFIX}${cipher.encrypt(plain)}"
    }

    private fun decryptSessionUri(stored: String?): String? {
        if (stored.isNullOrBlank()) return null
        val cipher = sessionUriCipher ?: return stored
        if (!stored.startsWith(RemoteTransferQueueMapping.SESSION_URI_ENC_PREFIX)) return null
        val payload = stored.removePrefix(RemoteTransferQueueMapping.SESSION_URI_ENC_PREFIX)
        return (cipher.decrypt(payload) as? VaultDecryptResult.Plaintext)?.value
    }
}

internal object DefaultNoopTransferExecutor : RemoteTransferExecutor {
    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult = RemoteTransferExecutionResult.Failed(
        errorMessage = "Remote protocol adapter for ${task.serviceId} is not yet attached in this build.",
        isRetryable = false
    )
}

class RemoteTransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val taskId = inputData.getString(WorkManagerTransferScheduler.KEY_TRANSFER_TASK_ID)
            ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val notifSessionId = "${RemoteTransferQueueMapping.ID_PREFIX}$taskId"
        container.transferNotificationController.markWorkManagerForegroundOwned(notifSessionId)
        val fgJob = CoroutineScope(Dispatchers.IO).launch {
            delay(TransferProgressNotificationController.DEFAULT_FGS_PROMOTION_DELAY_MS)
            val canStart = runCatching {
                container.foregroundServiceQuotaTracker.canStartForeground(FgsQuotaType.DATA_SYNC)
            }.getOrDefault(false)
            if (canStart && !isStopped) {
                runCatching {
                    val fgInfo = container.transferNotificationController
                        .createForegroundInfoForSession(applicationContext, notifSessionId)
                    setForeground(fgInfo)
                }
            }
        }
        return try {
            when (container.remoteTransferQueue.drainServiceQueueConcurrently(taskId, isStopped = { isStopped })) {
                RemoteTransferQueue.WorkerOutcome.Success -> Result.success()
                RemoteTransferQueue.WorkerOutcome.RetryLater -> Result.retry()
                RemoteTransferQueue.WorkerOutcome.Failure -> Result.failure()
            }
        } finally {
            fgJob.cancel()
        }
    }
}
