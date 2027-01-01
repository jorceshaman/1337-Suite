package com.danielsapps.suite1337.core.studio.raw

import android.net.Uri
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Holds copied Lightroom/RAW develop settings across screens and executes tracked batch develop
 * exports surfaced inside `Transfers, Activity & Quotas` Tab 2 ([UnifiedEditConversionRegistry]).
 */
object RawBatchDevelopCoordinator {

    private val _copiedDevelopParams = MutableStateFlow<RawDevelopParams?>(null)
    val copiedDevelopParams: StateFlow<RawDevelopParams?> = _copiedDevelopParams.asStateFlow()

    private val batchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Copies portable develop settings (strips photo-specific AI raster masks). */
    fun copyDevelopSettings(params: RawDevelopParams) {
        _copiedDevelopParams.value = params.sanitized().copy(
            grading = params.grading.stripImageSpecificMasks()
        )
    }

    fun clearCopiedSettings() {
        _copiedDevelopParams.value = null
    }

    /**
     * Applies [params] across [uris] sequentially while publishing live progress, pause/resume,
     * and cancel controls to [registry] Tab 2.
     */
    fun launchBatchDevelop(
        uris: List<Uri>,
        params: RawDevelopParams,
        exportFormat: RawExportFormat,
        quality: Int,
        router: MediaJobRouter,
        storage: ScopedMediaStorage,
        registry: UnifiedEditConversionRegistry?,
        batchTitle: String,
        onCompleted: (succeeded: Int, failed: Int) -> Unit = { _, _ -> }
    ): String {
        val jobId = "raw_batch_${UUID.randomUUID().toString().take(8)}"
        val safeParamsJson = params.sanitized().copy(
            grading = params.grading.stripImageSpecificMasks()
        ).toJson()
        val paused = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        var workerJob: Job? = null

        fun publishState(
            state: EditConversionJobState,
            done: Int,
            failed: Int,
            activeName: String,
            pct: Int
        ) {
            registry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = batchTitle,
                    activePath = activeName,
                    state = state,
                    percent = pct.coerceIn(0, 100),
                    unitsDone = done,
                    unitsTotal = uris.size,
                    itemsDone = done,
                    itemsTotal = uris.size,
                    failedItems = failed
                )
            )
        }

        val actions = object : EditConversionJobActions {
            override fun pause() {
                paused.set(true)
            }
            override fun resume() {
                paused.set(false)
            }
            override fun cancel() {
                cancelled.set(true)
                workerJob?.cancel()
            }
            override fun retry() {
                launchBatchDevelop(uris, params, exportFormat, quality, router, storage, registry, batchTitle, onCompleted)
            }
        }

        registry?.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = batchTitle,
                state = EditConversionJobState.QUEUED,
                unitsTotal = uris.size,
                itemsTotal = uris.size
            ),
            actions
        )

        workerJob = batchScope.launch {
            var done = 0
            var failed = 0
            try {
                for ((idx, uri) in uris.withIndex()) {
                    while (paused.get() && !cancelled.get()) {
                        publishState(
                            EditConversionJobState.PAUSED,
                            done,
                            failed,
                            storage.resolveDisplayName(uri),
                            if (uris.isEmpty()) 0 else (idx * 100) / uris.size
                        )
                        delay(250L)
                    }
                    if (cancelled.get()) break
                    val name = storage.resolveDisplayName(uri)
                    publishState(
                        EditConversionJobState.RUNNING,
                        done,
                        failed,
                        name,
                        if (uris.isEmpty()) 0 else (idx * 100) / uris.size
                    )
                    val job = MediaJob.DevelopRaw(
                        inputUri = uri,
                        paramsJson = safeParamsJson,
                        exportFormatName = exportFormat.name,
                        quality = quality,
                        maxDimensionPx = RawDevelopEngine.MAX_EXPORT_DIM_PX,
                        summaryTitle = name
                    )
                    var itemOk = false
                    runCatching {
                        router.execute(job).collect { progress ->
                            when (progress) {
                                is MediaProgress.Running -> {
                                    val overall = (((idx * 100) + progress.percent.coerceIn(0, 100)) / maxOf(1, uris.size))
                                    publishState(EditConversionJobState.RUNNING, done, failed, name, overall)
                                }
                                is MediaProgress.Success -> itemOk = true
                                is MediaProgress.Error -> itemOk = false
                                else -> Unit
                            }
                        }
                    }
                    if (itemOk) done++ else failed++
                }
                val finalState = when {
                    cancelled.get() -> EditConversionJobState.CANCELLED
                    failed > 0 && done == 0 -> EditConversionJobState.FAILED
                    else -> EditConversionJobState.COMPLETED
                }
                publishState(finalState, done, failed, "", 100)
                onCompleted(done, failed)
            } catch (_: CancellationException) {
                publishState(EditConversionJobState.CANCELLED, done, failed, "", if (uris.isEmpty()) 0 else (done * 100) / uris.size)
            }
        }
        return jobId
    }
}
