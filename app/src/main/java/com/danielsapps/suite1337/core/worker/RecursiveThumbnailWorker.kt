package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobLauncher
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbRunOutcome
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException

/**
 * `mediaProcessing` (Android 15-17) / `dataSync` (Android 12-14) foreground worker running one
 * `RecursiveFolderThumbnailGenerator` sweep. Shares the **single** `(tag = null, notificationId)` slot with
 * `EditConversionNotificationController` (session id == job id) so there is never a duplicate `0%` wrapper
 * notification. A system stop (FGS `onTimeout()`, quota) checkpoints: in-RAM thumbnails are flushed to
 * `thumbs.1337db`, the job shows `FGS_TIMEOUT_CHECKPOINT` in Tab 2 and WorkManager retries it, resuming from the
 * thumbnails already stored.
 */
class RecursiveThumbnailWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val spec = inputData.getString(KEY_SPEC)?.let(RecursiveThumbJobSpec::fromJson) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val manager = container.recursiveThumbnailJobManager
        val resume = runAttemptCount > 0 || inputData.getBoolean(KEY_RESUME, false)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        val title = applicationContext.getString(R.string.recursive_thumbs_job_title, spec.rootLabel)
        val fgs = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = (spec.jobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(6001),
            title = title,
            sourceTag = "RecursiveThumbnailWorker",
            sessionId = spec.jobId,
            batchId = spec.jobId,
            deepLinkTarget = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
                .EditsConversionsTab2(focusJobId = spec.jobId)
        )
        return try {
            container.editConversionNotificationController.startOrAdoptSession(
                sessionId = spec.jobId,
                title = title,
                preferredNotificationId = fgs.resolvedNotificationId,
                batchId = spec.jobId,
                onCancel = { manager.cancel(spec.jobId) }
            )
            fgs.updateProgress(0, applicationContext.getString(R.string.recursive_thumbs_notif_preparing))
            val outcome = manager.runJob(
                spec = spec,
                resume = resume,
                isExternalUserCancel = { isStopped && stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP }
            ) { item ->
                fgs.updateProgress(item.percent, EditConversionJobText.notificationDetail(applicationContext.resources, item))
            }
            when (outcome) {
                RecursiveThumbRunOutcome.COMPLETED,
                RecursiveThumbRunOutcome.CANCELLED -> Result.success()
                RecursiveThumbRunOutcome.FAILED -> Result.failure()
                RecursiveThumbRunOutcome.CHECKPOINTED -> Result.retry()
            }
        } catch (_: CancellationException) {
            // CoroutineWorker.onStopped() is final: a WorkManager cancel (Cancel on the notification / Tab 2) arrives
            // as STOP_REASON_CANCELLED_BY_APP; any other stop (FGS onTimeout, quota) checkpoints and retries.
            if (isStopped && stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP) {
                manager.cancel(spec.jobId)
                Result.success()
            } else {
                Result.retry()
            }
        } finally {
            fgs.endSession()
        }
    }

    companion object {
        const val KEY_SPEC = "recursive_thumb_spec"
        const val KEY_RESUME = "recursive_thumb_resume"
        const val TAG = "recursive_thumbnails"
        fun uniqueName(jobId: String) = "recursive_thumbs_work:$jobId"
    }
}

/** Production [RecursiveThumbJobLauncher]: one unique `OneTimeWorkRequest` per job. */
class WorkManagerRecursiveThumbLauncher(context: Context) : RecursiveThumbJobLauncher {
    private val appContext = context.applicationContext

    override fun launch(spec: RecursiveThumbJobSpec, resume: Boolean) {
        val request = OneTimeWorkRequestBuilder<RecursiveThumbnailWorker>()
            .setInputData(
                workDataOf(
                    RecursiveThumbnailWorker.KEY_SPEC to spec.toJson(),
                    RecursiveThumbnailWorker.KEY_RESUME to resume
                )
            )
            .addTag(RecursiveThumbnailWorker.TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            RecursiveThumbnailWorker.uniqueName(spec.jobId), ExistingWorkPolicy.REPLACE, request
        )
    }

    override fun cancel(jobId: String) {
        WorkManager.getInstance(appContext).cancelUniqueWork(RecursiveThumbnailWorker.uniqueName(jobId))
    }
}
