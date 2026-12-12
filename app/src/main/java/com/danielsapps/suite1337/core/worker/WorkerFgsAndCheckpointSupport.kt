package com.danielsapps.suite1337.core.worker

import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Coordinates Android 15/16-safe foreground promotion for long-running WorkManager workers:
 * checks [ForegroundServiceQuotaTracker.canStartForeground] before calling `setForeground`,
 * records FGS sessions ONLY when promotion actually succeeds, degrades cleanly to standard
 * notification progress updates if the 6-hour rolling ceiling is reached, and ensures terminal
 * cleanup runs under [NonCancellable].
 */
class WorkerFgsSessionManager(
    private val worker: CoroutineWorker,
    private val helper: MediaNotificationHelper,
    private val fgsTracker: ForegroundServiceQuotaTracker,
    private val fgsType: FgsQuotaType,
    notificationId: Int,
    private val title: String,
    private val sourceTag: String,
    private val sessionId: String = "${sourceTag}:${worker.id}",
    private val batchId: String? = sessionId,
    private val deepLinkTarget: com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget? = null
) {
    private val controller: EditConversionNotificationController? = helper.controller
    private val editRegistry: UnifiedEditConversionRegistry? =
        (worker.applicationContext as? VideoEditorApplication)?.container?.unifiedEditConversionRegistry

    @Volatile
    private var ownsMirroredRegistryItem: Boolean = false

    val resolvedNotificationId: Int = controller?.startOrAdoptSession(
        sessionId = sessionId,
        title = title,
        preferredNotificationId = notificationId,
        batchId = batchId
    ) ?: notificationId

    @Volatile
    var sessionIdActive: String? = null
        private set

    @Volatile
    private var fgsUnavailableOrExhausted: Boolean = false

    private val resolvedDeepLinkJobId: String = when (val t = deepLinkTarget) {
        is com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.EditsConversionsTab2 -> t.focusJobId ?: sessionId
        else -> sessionId
    }

    init {
        if (editRegistry != null && editRegistry.get(resolvedDeepLinkJobId) == null) {
            ownsMirroredRegistryItem = true
            editRegistry.register(
                EditConversionJobItem(
                    jobId = resolvedDeepLinkJobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = title,
                    activePath = "",
                    state = EditConversionJobState.RUNNING,
                    percent = 0
                ),
                object : EditConversionJobActions {
                    override fun pause() {}
                    override fun resume() {}
                    override fun cancel() {
                        runCatching {
                            WorkManager.getInstance(worker.applicationContext).cancelWorkById(worker.id)
                        }
                    }
                    override fun retry() {}
                }
            )
        }
    }

    private fun mirrorRegistryProgress(percent: Int, detail: String) {
        if (!ownsMirroredRegistryItem) return
        val reg = editRegistry ?: return
        val existing = reg.get(resolvedDeepLinkJobId) ?: return
        if (existing.state.isTerminal) return
        reg.publish(
            existing.copy(
                state = EditConversionJobState.RUNNING,
                percent = percent.coerceIn(0, 100),
                activePath = detail
            )
        )
    }

    private fun buildContentIntent(): android.app.PendingIntent? {
        val target = deepLinkTarget ?: com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
            .EditsConversionsTab2(focusJobId = resolvedDeepLinkJobId)
        return runCatching {
            com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter
                .buildPendingIntent(worker.applicationContext, target)
        }.getOrNull()
    }

    suspend fun updateProgress(percent: Int, detail: String) {
        mirrorRegistryProgress(percent, detail)
        val canUseFgs = !fgsUnavailableOrExhausted && try {
            fgsTracker.canStartForeground(fgsType)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        val contentIntent = buildContentIntent()
        if (canUseFgs) {
            val promoted = try {
                worker.setForeground(
                    helper.createForegroundInfo(
                        workId = worker.id,
                        notificationId = resolvedNotificationId,
                        title = title,
                        progressPercent = percent,
                        detailText = detail,
                        fgsType = fgsType,
                        contentIntent = contentIntent,
                        deepLinkJobId = resolvedDeepLinkJobId
                    )
                )
                controller?.recordAndNotify(sessionId, percent, detail, isForeground = true, forceFlush = percent <= 0 || percent >= 100)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }

            if (promoted) {
                if (sessionIdActive == null) {
                    sessionIdActive = try {
                        fgsTracker.startSession(fgsType, sourceTag)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
                return
            }
            fgsUnavailableOrExhausted = true
        } else if (sessionIdActive != null) {
            val active = sessionIdActive
            sessionIdActive = null
            fgsUnavailableOrExhausted = true
            withContext(NonCancellable) {
                runCatching { fgsTracker.endSession(active) }
            }
        }

        val shouldEmit = controller?.recordAndNotify(sessionId, percent, detail, isForeground = false) ?: true
        if (shouldEmit) {
            helper.notifyStandardProgress(
                workId = worker.id,
                notificationId = resolvedNotificationId,
                title = title,
                progressPercent = percent,
                detailText = detail,
                contentIntent = contentIntent,
                deepLinkJobId = resolvedDeepLinkJobId
            )
        }
    }

    fun updateProgressAsync(percent: Int, detail: String) {
        mirrorRegistryProgress(percent, detail)
        if (controller != null && !controller.shouldEmitUpdate(sessionId, percent)) {
            return
        }
        val contentIntent = buildContentIntent()
        if (sessionIdActive != null && !fgsUnavailableOrExhausted) {
            runCatching {
                worker.setForegroundAsync(
                    helper.createForegroundInfo(
                        workId = worker.id,
                        notificationId = resolvedNotificationId,
                        title = title,
                        progressPercent = percent,
                        detailText = detail,
                        fgsType = fgsType,
                        contentIntent = contentIntent,
                        deepLinkJobId = resolvedDeepLinkJobId
                    )
                )
            }
        } else {
            helper.notifyStandardProgress(
                workId = worker.id,
                notificationId = resolvedNotificationId,
                title = title,
                progressPercent = percent,
                detailText = detail,
                contentIntent = contentIntent,
                deepLinkJobId = resolvedDeepLinkJobId
            )
        }
    }

    suspend fun endSession(
        terminalState: EditConversionJobState = if (worker.isStopped) EditConversionJobState.CANCELLED else EditConversionJobState.COMPLETED,
        errorDetail: String? = null
    ) {
        val active = sessionIdActive
        sessionIdActive = null
        withContext(NonCancellable) {
            if (ownsMirroredRegistryItem) {
                editRegistry?.get(resolvedDeepLinkJobId)?.let { cur ->
                    if (!cur.state.isTerminal) {
                        editRegistry.publish(
                            cur.copy(
                                state = terminalState,
                                percent = if (terminalState == EditConversionJobState.COMPLETED) 100 else cur.percent,
                                errorDetail = errorDetail
                            )
                        )
                    }
                }
            }
            runCatching { fgsTracker.endSession(active) }
            if (controller != null) {
                controller.endSession(sessionId)
            } else {
                helper.cancelNotification(resolvedNotificationId)
            }
        }
    }
}

internal object WorkerCheckpointHelper {

    suspend fun handleCancellationOrPreemption(
        queueRepository: JobQueueRepository,
        batchJobId: String,
        workingItems: List<BatchFileItem>
    ): ListenableWorker.Result = withContext(NonCancellable) {
        val checkpointedItems = workingItems.map { item ->
            if (item.status is BatchItemStatus.Running) {
                item.copy(status = BatchItemStatus.Queued)
            } else {
                item
            }
        }
        val outputsSoFar = checkpointedItems
            .mapNotNull { it.status as? BatchItemStatus.Succeeded }
            .flatMap { it.allOutputs }
        val total = checkpointedItems.size.coerceAtLeast(1)
        val completedCount = checkpointedItems.count {
            it.status is BatchItemStatus.Succeeded || it.status is BatchItemStatus.Failed
        }
        val pct = ((completedCount * 100) / total).coerceIn(0, 99)

        val current = queueRepository.getRecord(batchJobId)
        when (current?.status) {
            BatchJobStatus.CANCELLED -> {
                ListenableWorker.Result.success()
            }
            BatchJobStatus.PAUSED -> {
                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        outputUris = outputsSoFar,
                        items = checkpointedItems
                    )
                }
                ListenableWorker.Result.success()
            }
            else -> {
                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        status = BatchJobStatus.QUEUED,
                        progressPercent = pct,
                        statusDetail = queueRepository.formatCheckpointedDetail(completedCount, total),
                        outputUris = outputsSoFar,
                        items = checkpointedItems
                    )
                }
                ListenableWorker.Result.retry()
            }
        }
    }
}
