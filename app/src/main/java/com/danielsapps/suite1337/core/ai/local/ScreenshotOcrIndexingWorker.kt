package com.danielsapps.suite1337.core.ai.local

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object ScreenshotOcrWorkScheduler {
    private const val UNIQUE_PERIODIC = "idle_screenshot_ocr_periodic"
    private const val UNIQUE_ONE_TIME = "idle_screenshot_ocr_now"

    fun syncIdleWorker(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(UNIQUE_PERIODIC)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            .build()
        val work = PeriodicWorkRequestBuilder<ScreenshotOcrIndexingWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .addTag("screenshot_ocr_index")
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, work)
    }

    fun enqueueImmediatePass(context: Context) {
        val req = OneTimeWorkRequestBuilder<ScreenshotOcrIndexingWorker>()
            .addTag("screenshot_ocr_index")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_ONE_TIME, ExistingWorkPolicy.KEEP, req)
    }
}

/**
 * Opt-in idle/charging worker running offline `PP-OCR` on Screenshot folders and storing
 * extracted text in `MediaMetadataCacheDao.aiOcrText` for instant `SearchScreen` FTS lookup.
 */
class ScreenshotOcrIndexingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val container = (applicationContext as VideoEditorApplication).container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR)) {
            return@withContext Result.success()
        }
        container.localAiModelRepository.refreshInstalledModels()
        val ocrModel = container.localAiModelRepository.resolveModelForCapability(LocalAiCapability.LOCAL_OCR)
            ?: return@withContext Result.success()

        val allMedia = container.mediaStoreRepository.observeAllMedia().first()
        val screenshots = allMedia.filter {
            !it.isVideo && !it.isAudio && !it.isHiddenFile &&
                it.bucketName.contains("screenshot", ignoreCase = true)
        }.take(60)
        if (screenshots.isEmpty()) return@withContext Result.success()

        val metaDao = container.appDatabase.mediaMetadataCacheDao()
        val existing = metaDao.getByUrisChunked(screenshots.map { it.uri.toString() }).associateBy { it.uri }
        for (shot in screenshots) {
            if (isStopped) break
            val key = shot.uri.toString()
            if (!existing[key]?.aiOcrText.isNullOrBlank()) continue
            val res = container.localAiImageEngine.recognizeText(shot.uri, perJobOverrideModelId = ocrModel.spec.id)
            val text = res.getOrNull()?.fullText?.trim().orEmpty()
            if (text.isNotEmpty()) {
                metaDao.mergeAiEnrichment(uri = key, aiCaption = null, aiOcrText = text)
            }
        }
        Result.success()
    }
}
