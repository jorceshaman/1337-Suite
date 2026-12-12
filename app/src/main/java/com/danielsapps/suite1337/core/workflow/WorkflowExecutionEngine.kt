package com.danielsapps.suite1337.core.workflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.danielsapps.suite1337.core.ai.enhancer.AiImageEnhancerEngine
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerExecutionBackend
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerResolutionCalculator
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintApiClient
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintExifAndBitmapCodec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintInpaintParams
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiNotConfiguredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiTierLimits
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterApiClient
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineCategory
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineSpec
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterTransportKind
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.LocalComputeKind
import com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class WorkflowWorkingContext(
    val itemId: String,
    val originalUriString: String,
    var currentLocation: String,
    var currentIsFilePath: Boolean,
    val displayName: String,
    val bucketId: String? = null,
    val preserveIntermediateExif: Boolean = true,
    var activeMaskAlpha: FloatArray? = null,
    var activeMaskWidth: Int = 0,
    var activeMaskHeight: Int = 0,
    val scratchDir: File,
    val cancellationToken: RemoteAiCancellationToken? = null,
    val tempFilesToCleanup: MutableList<File> = mutableListOf(),
    val warnings: MutableList<String> = mutableListOf(),
    val tierNotes: MutableList<String> = mutableListOf(),
    val exportedUriStrings: MutableList<String> = mutableListOf(),
)

data class WorkflowMaskResult(
    val alpha: FloatArray,
    val width: Int,
    val height: Int,
    val engineLabel: String,
)

data class WorkflowStepFileResult(
    val outputFile: File,
    val engineLabel: String,
)

sealed interface WorkflowItemOutcome {
    data class Succeeded(
        val primaryOutputUriString: String,
        val allOutputUris: List<String>,
        val engineSummary: String,
        val warnings: List<String>,
        val durationMs: Long,
    ) : WorkflowItemOutcome

    data class PausedQueue(
        val reason: String,
        val pausedAtStepIndex: Int,
        val failedStepLabel: String,
    ) : WorkflowItemOutcome

    data class Failed(
        val reason: String,
        val technicalDetails: String? = null,
    ) : WorkflowItemOutcome
}

interface WorkflowStepDriver {
    suspend fun createItemScratchDir(runId: String, itemId: String): File

    suspend fun runLocalAutoMask(
        step: WorkflowStepSpec.LocalAutoMaskStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowMaskResult

    suspend fun runRemoteIOPaint(
        step: WorkflowStepSpec.RemoteIOPaintStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult

    suspend fun runLocalIOPaintFallback(
        step: WorkflowStepSpec.RemoteIOPaintStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult

    suspend fun runRemoteSnapOtter(
        step: WorkflowStepSpec.RemoteSnapOtterStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult

    suspend fun runLocalSnapOtterFallback(
        step: WorkflowStepSpec.RemoteSnapOtterStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult

    suspend fun runAiEnhancer(
        step: WorkflowStepSpec.AiEnhancerStep,
        ctx: WorkflowWorkingContext,
        writeToTempFile: File,
    ): WorkflowStepFileResult

    suspend fun runMediaTransform(
        step: WorkflowStepSpec.MediaTransformStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult

    suspend fun runExifSave(
        step: WorkflowStepSpec.ExifSaveStep,
        ctx: WorkflowWorkingContext,
    ): String

    suspend fun runRemoteUploadOrSync(
        step: WorkflowStepSpec.RemoteUploadOrSyncStep,
        outputUriString: String,
        ctx: WorkflowWorkingContext,
    ): String

    suspend fun runNextcloudTaskProcessing(
        step: WorkflowStepSpec.NextcloudTaskProcessingStep,
        ctx: WorkflowWorkingContext,
    ): String = "Skipped Nextcloud TaskProcessing"

    suspend fun runRemoteComfyUi(
        step: WorkflowStepSpec.RemoteComfyUiStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult = throw RemoteAiNotConfiguredException(RemoteServiceId.COMFYUI, "ComfyUI client unavailable.")

    suspend fun runRemoteSdWebUiForge(
        step: WorkflowStepSpec.RemoteSdWebUiForgeStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult = throw RemoteAiNotConfiguredException(RemoteServiceId.SD_WEBUI_FORGE, "SD WebUI / Forge client unavailable.")

    suspend fun exportFinalFallbackIfUnexported(
        ctx: WorkflowWorkingContext,
    ): String
}

/**
 * Pure-Kotlin orchestrated workflow execution engine.
 *
 * Enforces paced per-tier concurrency semaphores ([localOnnxSemaphore], [localMediaSemaphore]),
 * tracks and always deletes intermediate per-item temporary files in `finally {}`, and handles
 * unreachable remote servers according to the configured [WorkflowRemoteFallbackPolicy].
 */
class WorkflowExecutionEngine(
    private val driver: WorkflowStepDriver,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val localOnnxSemaphore: Semaphore = Semaphore(1),
    private val localMediaSemaphore: Semaphore = Semaphore(2),
    private val scheduler: MultiLaneJobScheduler? = null,
) {

    private suspend fun <T> withLocalOnnxSlot(
        priority: JobPriority,
        label: String,
        block: suspend () -> T,
    ): T = if (scheduler != null) {
        scheduler.withLocalComputePermit(
            kind = LocalComputeKind.ONNX_HEAVY_TILED,
            priority = priority,
            label = label,
            block = block,
        )
    } else {
        localOnnxSemaphore.withPermit { block() }
    }

    private suspend fun <T> withLocalMediaSlot(
        kind: LocalComputeKind,
        priority: JobPriority,
        label: String,
        block: suspend () -> T,
    ): T = if (scheduler != null) {
        scheduler.withLocalComputePermit(
            kind = kind,
            priority = priority,
            label = label,
            block = block,
        )
    } else {
        localMediaSemaphore.withPermit { block() }
    }

    private suspend fun <T> withDiskSaveSlot(
        priority: JobPriority,
        label: String,
        block: suspend () -> T,
    ): T = if (scheduler != null) {
        scheduler.withDiskIoPermit(
            priority = priority,
            label = label,
            block = block,
        )
    } else {
        localMediaSemaphore.withPermit { block() }
    }

    suspend fun executeBatchPipelined(
        runId: String,
        preset: WorkflowPreset,
        items: List<WorkflowBatchInputItem>,
        priority: JobPriority = JobPriority.NORMAL,
        maxInFlightItems: Int = 3,
        shouldSkipItem: suspend (index: Int, item: WorkflowBatchInputItem) -> Boolean = { _, _ -> false },
        cancellationToken: RemoteAiCancellationToken? = null,
        onItemStarted: suspend (index: Int, item: WorkflowBatchInputItem) -> Unit = { _, _ -> },
        onItemStepProgress: suspend (index: Int, item: WorkflowBatchInputItem, stepIndex: Int, totalSteps: Int, label: String) -> Unit = { _, _, _, _, _ -> },
        onItemFinished: suspend (index: Int, item: WorkflowBatchInputItem, outcome: WorkflowItemOutcome) -> Unit = { _, _, _ -> },
    ): WorkflowItemOutcome.PausedQueue? {
        if (items.isEmpty()) return null
        val itemSlots = Semaphore(maxInFlightItems.coerceAtLeast(1))
        val firstPause = AtomicReference<WorkflowItemOutcome.PausedQueue?>(null)

        coroutineScope {
            items.mapIndexed { index, item ->
                async {
                    itemSlots.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (cancellationToken?.isCancelled == true) {
                            throw CancellationException("Workflow batch cancelled.")
                        }
                        if (firstPause.get() != null) return@withPermit
                        if (shouldSkipItem(index, item)) return@withPermit

                        onItemStarted(index, item)
                        val outcome = executeItem(
                            runId = runId,
                            preset = preset,
                            item = item,
                            priority = priority,
                            cancellationToken = cancellationToken,
                            onStepProgress = { stepIdx, totalSteps, label ->
                                onItemStepProgress(index, item, stepIdx, totalSteps, label)
                            },
                        )
                        if (outcome is WorkflowItemOutcome.PausedQueue) {
                            firstPause.compareAndSet(null, outcome)
                        }
                        onItemFinished(index, item, outcome)
                    }
                }
            }.awaitAll()
        }
        return firstPause.get()
    }

    suspend fun executeItem(
        runId: String,
        preset: WorkflowPreset,
        item: WorkflowBatchInputItem,
        cancellationToken: RemoteAiCancellationToken? = null,
        priority: JobPriority = JobPriority.NORMAL,
        onStepProgress: suspend (stepIndex: Int, totalSteps: Int, label: String) -> Unit = { _, _, _ -> },
    ): WorkflowItemOutcome {
        val startedMs = clockMs()
        val enabledSteps = preset.steps.filter { it.enabled }
        if (enabledSteps.isEmpty()) {
            return WorkflowItemOutcome.Failed("Workflow '${preset.name}' has no enabled steps.")
        }

        val scratchDir = driver.createItemScratchDir(runId, item.itemId)
        val ctx = WorkflowWorkingContext(
            itemId = item.itemId,
            originalUriString = item.uriString,
            currentLocation = item.uriString,
            currentIsFilePath = false,
            displayName = item.displayName,
            bucketId = item.bucketId,
            preserveIntermediateExif = preset.preserveIntermediateExif,
            scratchDir = scratchDir,
            cancellationToken = cancellationToken,
        )

        try {
            val totalSteps = enabledSteps.size
            val startIdx = item.startStepIndex.coerceIn(0, totalSteps - 1)

            for (idx in startIdx until totalSteps) {
                if (cancellationToken?.isCancelled == true) {
                    throw CancellationException("Workflow item '${item.displayName}' cancelled.")
                }
                val step = enabledSteps[idx]
                onStepProgress(idx, totalSteps, step.label)

                when (step) {
                    is WorkflowStepSpec.LocalAutoMaskStep -> {
                        val maskRes = withLocalOnnxSlot(priority, "Auto Mask • ${item.displayName}") {
                            driver.runLocalAutoMask(step, ctx)
                        }
                        ctx.activeMaskAlpha = maskRes.alpha
                        ctx.activeMaskWidth = maskRes.width
                        ctx.activeMaskHeight = maskRes.height
                        ctx.tierNotes += maskRes.engineLabel
                    }

                    is WorkflowStepSpec.RemoteIOPaintStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        try {
                            val res = driver.runRemoteIOPaint(step, ctx)
                            advanceWorkingFile(ctx, res)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "IOPaint unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }

                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX -> {
                                    val fallbackRes = withLocalOnnxSlot(priority, "IOPaint Fallback • ${item.displayName}") {
                                        driver.runLocalIOPaintFallback(step, ctx)
                                    }
                                    advanceWorkingFile(ctx, fallbackRes)
                                    ctx.warnings += "${step.label} offline → Local ONNX Erase fallback"
                                }

                                WorkflowRemoteFallbackPolicy.SKIP_STEP -> {
                                    ctx.warnings += "Skipped ${step.label}: ${t.message ?: "unreachable"}"
                                    ctx.tierNotes += "Skipped IOPaint"
                                }

                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }

                    is WorkflowStepSpec.RemoteSnapOtterStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        try {
                            val res = driver.runRemoteSnapOtter(step, ctx)
                            advanceWorkingFile(ctx, res)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "SnapOtter unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }

                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX -> {
                                    val fallbackRes = withLocalOnnxSlot(priority, "SnapOtter Fallback • ${item.displayName}") {
                                        driver.runLocalSnapOtterFallback(step, ctx)
                                    }
                                    advanceWorkingFile(ctx, fallbackRes)
                                    ctx.warnings += "${step.label} offline → Local ONNX fallback"
                                }

                                WorkflowRemoteFallbackPolicy.SKIP_STEP -> {
                                    ctx.warnings += "Skipped ${step.label}: ${t.message ?: "unreachable"}"
                                    ctx.tierNotes += "Skipped SnapOtter"
                                }

                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }

                    is WorkflowStepSpec.AiEnhancerStep -> {
                        val tempOut = File(ctx.scratchDir, "enh_${idx}_${step.stepId.take(8)}.${step.config.outputFormat.extension}")
                        ctx.tempFilesToCleanup += tempOut
                        val res = if (step.config.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU) {
                            driver.runAiEnhancer(step, ctx, tempOut)
                        } else {
                            withLocalOnnxSlot(priority, "Enhancer • ${item.displayName}") {
                                driver.runAiEnhancer(step, ctx, tempOut)
                            }
                        }
                        advanceWorkingFile(ctx, res)
                    }

                    is WorkflowStepSpec.MediaTransformStep -> {
                        val res = withLocalMediaSlot(
                            kind = LocalComputeKind.FFMPEG_HEAVY_VIDEO,
                            priority = priority,
                            label = "Media Transform • ${item.displayName}",
                        ) {
                            driver.runMediaTransform(step, ctx)
                        }
                        advanceWorkingFile(ctx, res)
                    }

                    is WorkflowStepSpec.ExifSaveStep -> {
                        val savedUri = withDiskSaveSlot(priority, "Export • ${item.displayName}") {
                            driver.runExifSave(step, ctx)
                        }
                        ctx.exportedUriStrings += savedUri
                        ctx.tierNotes += "Exported ${step.exportFormat.extension.uppercase(Locale.US)}"
                    }

                    is WorkflowStepSpec.RemoteUploadOrSyncStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        val uriToUpload = ctx.exportedUriStrings.lastOrNull() ?: run {
                            val autoExported = withDiskSaveSlot(priority, "Auto-Export • ${item.displayName}") {
                                driver.exportFinalFallbackIfUnexported(ctx)
                            }
                            ctx.exportedUriStrings += autoExported
                            autoExported
                        }
                        try {
                            val note = driver.runRemoteUploadOrSync(step, uriToUpload, ctx)
                            ctx.tierNotes += note
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "${step.targetType.label} unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }

                                WorkflowRemoteFallbackPolicy.SKIP_STEP,
                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX,
                                -> {
                                    ctx.warnings += "Skipped ${step.targetType.label}: ${t.message ?: "unreachable"}"
                                }

                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }

                    is WorkflowStepSpec.NextcloudTaskProcessingStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        try {
                            val note = driver.runNextcloudTaskProcessing(step, ctx)
                            ctx.tierNotes += note
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "Nextcloud TaskProcessing unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }
                                WorkflowRemoteFallbackPolicy.SKIP_STEP,
                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX -> {
                                    ctx.warnings += "Skipped Nextcloud TaskProcessing: ${t.message ?: "unreachable"}"
                                }
                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }

                    is WorkflowStepSpec.RemoteComfyUiStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        try {
                            val res = driver.runRemoteComfyUi(step, ctx)
                            ctx.currentLocation = res.outputFile.absolutePath
                            ctx.currentIsFilePath = true
                            ctx.tierNotes += res.engineLabel
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "ComfyUI unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }
                                WorkflowRemoteFallbackPolicy.SKIP_STEP,
                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX -> {
                                    ctx.warnings += "Skipped ComfyUI: ${t.message ?: "unreachable"}"
                                }
                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }

                    is WorkflowStepSpec.RemoteSdWebUiForgeStep -> {
                        val policy = step.fallbackPolicyOverride ?: preset.defaultFallbackPolicy
                        try {
                            val res = driver.runRemoteSdWebUiForge(step, ctx)
                            ctx.currentLocation = res.outputFile.absolutePath
                            ctx.currentIsFilePath = true
                            ctx.tierNotes += res.engineLabel
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            if (!isUnreachableRemoteError(t)) throw t
                            when (policy) {
                                WorkflowRemoteFallbackPolicy.PAUSE_QUEUE -> {
                                    return WorkflowItemOutcome.PausedQueue(
                                        reason = t.message ?: "SD WebUI / Forge unreachable",
                                        pausedAtStepIndex = idx,
                                        failedStepLabel = step.label,
                                    )
                                }
                                WorkflowRemoteFallbackPolicy.SKIP_STEP,
                                WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX -> {
                                    ctx.warnings += "Skipped SD WebUI / Forge: ${t.message ?: "unreachable"}"
                                }
                                WorkflowRemoteFallbackPolicy.FAIL_ITEM -> throw t
                            }
                        }
                    }
                }
            }

            if (ctx.exportedUriStrings.isEmpty()) {
                val finalUri = withDiskSaveSlot(priority, "Final Export • ${item.displayName}") {
                    driver.exportFinalFallbackIfUnexported(ctx)
                }
                ctx.exportedUriStrings += finalUri
            }

            val primaryOut = ctx.exportedUriStrings.last()
            val summary = ctx.tierNotes.distinct().joinToString(" → ").ifBlank { preset.name }
            return WorkflowItemOutcome.Succeeded(
                primaryOutputUriString = primaryOut,
                allOutputUris = ctx.exportedUriStrings.toList(),
                engineSummary = summary,
                warnings = ctx.warnings.toList(),
                durationMs = (clockMs() - startedMs).coerceAtLeast(1L),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return WorkflowItemOutcome.Failed(
                reason = t.message ?: "Workflow step failed",
                technicalDetails = t.stackTraceToString().take(900),
            )
        } finally {
            cleanupItemScratch(ctx)
        }
    }

    private fun advanceWorkingFile(ctx: WorkflowWorkingContext, res: WorkflowStepFileResult) {
        if (res.outputFile !in ctx.tempFilesToCleanup) {
            ctx.tempFilesToCleanup += res.outputFile
        }
        ctx.currentLocation = res.outputFile.absolutePath
        ctx.currentIsFilePath = true
        if (res.engineLabel.isNotBlank()) {
            ctx.tierNotes += res.engineLabel
        }
    }

    private fun isUnreachableRemoteError(t: Throwable): Boolean =
        t is RemoteAiUnreachableException || t is RemoteAiNotConfiguredException

    private fun cleanupItemScratch(ctx: WorkflowWorkingContext) {
        val scratchRoot = runCatching { ctx.scratchDir.canonicalFile }.getOrNull()
        ctx.tempFilesToCleanup.forEach { file ->
            runCatching {
                // A step may hand back a path it did not create (e.g. a no-op step returning the user's original
                // photo). Intermediate cleanup must only ever delete files that live inside this item's scratch dir.
                val inScratch = scratchRoot != null &&
                    file.canonicalFile.toPath().startsWith(scratchRoot.toPath())
                if (inScratch && file.exists()) file.delete()
            }
        }
        runCatching {
            if (ctx.scratchDir.exists()) ctx.scratchDir.deleteRecursively()
        }
    }
}

class AndroidWorkflowStepDriver(
    private val context: Context,
    private val localAiImageEngine: LocalAiImageEngine,
    private val ioPaintApiClient: IOPaintApiClient,
    private val snapOtterApiClient: SnapOtterApiClient,
    private val aiImageEnhancerEngine: AiImageEnhancerEngine,
    private val exportDestinationManager: ExportDestinationManager,
    private val remoteTransferQueue: RemoteTransferQueue,
    private val folderSyncDao: FolderSyncDao,
    private val settingsPreferences: AppSettingsPreferences,
    private val remoteAiClient: com.danielsapps.suite1337.core.ai.remote.RemoteAiClient? = null,
    private val comfyUiApiClient: com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiApiClient? = null,
    private val sdWebUiForgeApiClient: com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiForgeApiClient? = null,
) : WorkflowStepDriver {

    override suspend fun createItemScratchDir(runId: String, itemId: String): File =
        withContext(Dispatchers.IO) {
            val safeRun = runId.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val safeItem = itemId.replace(Regex("[^A-Za-z0-9._-]"), "_")
            File(context.cacheDir, "workflow_scratch/$safeRun/$safeItem").apply { mkdirs() }
        }

    override suspend fun runLocalAutoMask(
        step: WorkflowStepSpec.LocalAutoMaskStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowMaskResult {
        val uri = currentUri(ctx)
        val rawAlpha: FloatArray
        val width: Int
        val height: Int
        val modelTag: String

        when (step.mode) {
            WorkflowAutoMaskMode.SUBJECT_CUTOUT_MASK -> {
                val res = localAiImageEngine.generateSubjectAlphaMask(uri).getOrThrow()
                rawAlpha = res.rawAlpha
                width = res.maskWidth
                height = res.maskHeight
                modelTag = "Auto-Mask (${res.modelName})"
            }

            WorkflowAutoMaskMode.CENTER_TAP_SAM -> {
                val res = localAiImageEngine.tapSelectMask(
                    photoUri = uri,
                    positivePoints = listOf(0.5f to 0.5f),
                ).getOrThrow()
                rawAlpha = res.alphaMask
                width = res.maskWidth
                height = res.maskHeight
                modelTag = "MobileSAM (${res.modelName})"
            }
        }

        val refined = if (step.dilationPx != 0 || step.featherPx > 0) {
            LocalAiMathAndTiling.refineAlphaMask(
                alpha = rawAlpha,
                width = width,
                height = height,
                expandShrinkPx = step.dilationPx,
                featherPx = step.featherPx,
            )
        } else {
            rawAlpha.copyOf()
        }
        if (step.invertMask) {
            for (i in refined.indices) {
                refined[i] = (1f - refined[i]).coerceIn(0f, 1f)
            }
        }
        return WorkflowMaskResult(
            alpha = refined,
            width = width,
            height = height,
            engineLabel = modelTag,
        )
    }

    override suspend fun runRemoteIOPaint(
        step: WorkflowStepSpec.RemoteIOPaintStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val uri = currentUri(ctx)
        val srcBmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 4096)
            ?: throw IOException("Unable to decode image for IOPaint step.")
        val maskAlpha = ctx.activeMaskAlpha
        val maskHistory = if (step.useActiveMask && maskAlpha != null && ctx.activeMaskWidth > 0 && ctx.activeMaskHeight > 0) {
            UnifiedMaskHistoryState(
                operations = listOf(
                    MaskOperation.RasterMask(
                        width = ctx.activeMaskWidth,
                        height = ctx.activeMaskHeight,
                        alpha = maskAlpha,
                        combineMode = RasterCombineMode.REPLACE,
                        sourceLabel = "WorkflowMask",
                    ),
                ),
            )
        } else if (step.useActiveMask && step.prompt.isBlank()) {
            srcBmp.recycle()
            throw IllegalStateException("IOPaint step '${step.label}' has no active mask or text prompt.")
        } else {
            // Full-image editing box when guided solely by prompt without a mask.
            UnifiedMaskHistoryState(
                operations = listOf(
                    MaskOperation.Box(
                        rect = com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect(0f, 0f, 1f, 1f),
                        isEraser = false,
                    ),
                ),
            )
        }

        val response = try {
            val settings = settingsPreferences.awaitLoadedSettings()
            ioPaintApiClient.inpaintBitmap(
                sourceBitmap = srcBmp,
                maskHistory = maskHistory,
                params = IOPaintInpaintParams(
                    prompt = step.prompt,
                    negativePrompt = step.negativePrompt,
                    steps = step.sdSteps,
                    guidanceScale = step.guidanceScale,
                    sdStrength = step.sdStrength,
                ),
                sourcePathOrUri = ctx.originalUriString,
                bucketId = ctx.bucketId,
                protectedBucketIds = settings.protectedBucketIds,
                isBatch = true,
                cancellationToken = ctx.cancellationToken,
            )
        } finally {
            if (!srcBmp.isRecycled) srcBmp.recycle()
        }

        val outFile = writeBytesWithExifAndTemp(
            bytes = response.imageBytes,
            prefix = "iopaint",
            ext = "png",
            format = EnhancerOutputFormat.PNG,
            ctx = ctx,
        )
        return WorkflowStepFileResult(
            outputFile = outFile,
            engineLabel = "IOPaint (${response.resolvedTier.label})",
        )
    }

    override suspend fun runLocalIOPaintFallback(
        step: WorkflowStepSpec.RemoteIOPaintStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val alpha = ctx.activeMaskAlpha
            ?: throw IllegalStateException("IOPaint fallback requires an earlier Local Auto-Mask step.")
        val uri = currentUri(ctx)
        val srcBmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 2048)
            ?: throw IOException("Unable to decode image for local ONNX erase fallback.")
        val result = try {
            localAiImageEngine.eraseMaskedRegion(
                sourceBitmap = srcBmp,
                maskAlpha = alpha,
                maskWidth = ctx.activeMaskWidth,
                maskHeight = ctx.activeMaskHeight,
            ).getOrThrow()
        } finally {
            if (!srcBmp.isRecycled) srcBmp.recycle()
        }
        val outFile = try {
            writeBitmapToTemp(result.outputBitmap, "onnx_erase", ctx)
        } finally {
            if (!result.outputBitmap.isRecycled) result.outputBitmap.recycle()
        }
        return WorkflowStepFileResult(
            outputFile = outFile,
            engineLabel = "Local ONNX Erase (${result.modelName})",
        )
    }

    override suspend fun runRemoteSnapOtter(
        step: WorkflowStepSpec.RemoteSnapOtterStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val uri = currentUri(ctx)
        val srcBmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 4096)
            ?: throw IOException("Unable to decode image for SnapOtter step.")
        val spec = SnapOtterPipelineSpec(
            id = step.pipelineId,
            name = step.pipelineName,
            category = SnapOtterPipelineCategory.fromRaw(step.categoryId),
            endpointPath = step.endpointPath,
            transport = SnapOtterTransportKind.fromRaw(step.transportId),
            requiresMask = step.requiresMask,
            supportsMask = step.supportsMask,
        )
        val settings = settingsPreferences.awaitLoadedSettings()
        val result = try {
            snapOtterApiClient.executePipelineAdaptive(
                pipeline = spec,
                paramValues = step.paramValues,
                sourcePathOrUri = ctx.originalUriString,
                bucketId = ctx.bucketId,
                protectedBucketIds = settings.protectedBucketIds,
                isBatchOrAutoUpload = true,
                allowTier2Failover = true,
                cancellationToken = ctx.cancellationToken,
            ) { maxEdgePx ->
                withContext(Dispatchers.Default) {
                    val (w, h) = RemoteAiTierLimits.computeClampedDimensions(srcBmp.width, srcBmp.height, maxEdgePx)
                    val scaled = if (w == srcBmp.width && h == srcBmp.height) srcBmp else Bitmap.createScaledBitmap(srcBmp, w, h, true)
                    val imgPng = try {
                        IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(scaled)
                    } finally {
                        if (scaled !== srcBmp && !scaled.isRecycled) scaled.recycle()
                    }
                    val maskPng = if (step.supportsMask && ctx.activeMaskAlpha != null && ctx.activeMaskWidth > 0 && ctx.activeMaskHeight > 0) {
                        val maskHist = UnifiedMaskHistoryState(
                            operations = listOf(
                                MaskOperation.RasterMask(ctx.activeMaskWidth, ctx.activeMaskHeight, ctx.activeMaskAlpha!!),
                            ),
                        )
                        val rasterized = com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer.rasterize(maskHist, w, h)
                        IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(rasterized, w, h)
                    } else {
                        null
                    }
                    imgPng to maskPng
                }
            }
        } finally {
            if (!srcBmp.isRecycled) srcBmp.recycle()
        }

        val outFile = writeBytesWithExifAndTemp(
            bytes = result.outputBytes,
            prefix = "snapotter",
            ext = "png",
            format = EnhancerOutputFormat.PNG,
            ctx = ctx,
        )
        return WorkflowStepFileResult(
            outputFile = outFile,
            engineLabel = "SnapOtter ${step.pipelineName} (${result.tierUsedLabel})",
        )
    }

    override suspend fun runLocalSnapOtterFallback(
        step: WorkflowStepSpec.RemoteSnapOtterStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val uri = currentUri(ctx)
        val cat = SnapOtterPipelineCategory.fromRaw(step.categoryId)
        if (cat == SnapOtterPipelineCategory.CLEANUP && ctx.activeMaskAlpha != null) {
            val srcBmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 2048)
                ?: throw IOException("Unable to decode image for SnapOtter local fallback.")
            val res = try {
                localAiImageEngine.eraseMaskedRegion(srcBmp, ctx.activeMaskAlpha!!, ctx.activeMaskWidth, ctx.activeMaskHeight).getOrThrow()
            } finally {
                if (!srcBmp.isRecycled) srcBmp.recycle()
            }
            val outFile = try {
                writeBitmapToTemp(res.outputBitmap, "snapotter_fb_erase", ctx)
            } finally {
                if (!res.outputBitmap.isRecycled) res.outputBitmap.recycle()
            }
            return WorkflowStepFileResult(outFile, "Local ONNX Cleanup Fallback")
        }

        val fallbackCfg = if (cat == SnapOtterPipelineCategory.UPSCALING) {
            val requestedScale = step.paramValues["scale"]?.toIntOrNull() ?: 2
            val mult = com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier.fromFactor(requestedScale)
            EnhancerJobConfig(
                enableSuperRes = true,
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = mult,
            )
        } else {
            EnhancerJobConfig(
                enableSuperRes = false,
                enablePortraitEnhance = true,
            )
        }
        val tempOut = File(ctx.scratchDir, "snapotter_fb_${UUID.randomUUID().toString().take(8)}.png")
        ctx.tempFilesToCleanup += tempOut
        val enhRes = aiImageEnhancerEngine.enhanceAndExport(
            photoUri = uri,
            config = fallbackCfg,
            displayNameOverride = ctx.displayName,
            createPreviewBitmap = false,
            outputFileOverride = tempOut,
        ).getOrThrow()
        return WorkflowStepFileResult(
            outputFile = tempOut,
            engineLabel = "Local Enhancer Fallback (${enhRes.outputWidth}×${enhRes.outputHeight})",
        )
    }

    override suspend fun runAiEnhancer(
        step: WorkflowStepSpec.AiEnhancerStep,
        ctx: WorkflowWorkingContext,
        writeToTempFile: File,
    ): WorkflowStepFileResult {
        val uri = currentUri(ctx)
        val res = aiImageEnhancerEngine.enhanceAndExport(
            photoUri = uri,
            config = step.config,
            displayNameOverride = ctx.displayName,
            createPreviewBitmap = false,
            outputFileOverride = writeToTempFile,
        ).getOrThrow()
        val label = if (step.config.scalingMode == EnhancerScalingMode.TARGET_MIN_RESOLUTION) {
            "Enhancer ${res.outputWidth}×${res.outputHeight}"
        } else {
            res.engineSummary
        }
        return WorkflowStepFileResult(
            outputFile = writeToTempFile,
            engineLabel = label,
        )
    }

    override suspend fun runMediaTransform(
        step: WorkflowStepSpec.MediaTransformStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult = withContext(Dispatchers.Default) {
        val uri = currentUri(ctx)
        val maxEdge = step.maxLongEdgePx?.coerceIn(64, 8192) ?: 4096
        var bmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = maxEdge)
            ?: throw IOException("Unable to decode image for Media Transform step.")
        val rot = ((step.rotationDegrees % 360) + 360) % 360
        if (rot != 0) {
            val matrix = Matrix().apply { postRotate(rot.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (rotated !== bmp) {
                bmp.recycle()
                bmp = rotated
            }
        }
        val outFile = try {
            writeBitmapEncodedWithFormat(bmp, step.outputFormat, step.jpegWebpQuality, "transform", ctx)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
        WorkflowStepFileResult(
            outputFile = outFile,
            engineLabel = "Transform (${bmp.width}×${bmp.height})",
        )
    }

    override suspend fun runExifSave(
        step: WorkflowStepSpec.ExifSaveStep,
        ctx: WorkflowWorkingContext,
    ): String = withContext(Dispatchers.IO) {
        val uri = currentUri(ctx)
        val srcBmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 12288)
            ?: throw IOException("Unable to decode image for Extended EXIF Save step.")
        val outFormat = toEnhancerOutputFormat(step.exportFormat)
        val tempFile = File(ctx.scratchDir, "exif_stage_${UUID.randomUUID().toString().take(8)}.${step.exportFormat.extension}")
        ctx.tempFilesToCleanup += tempFile
        val dateTakenMs: Long?
        try {
            encodeBitmapToFile(srcBmp, step.exportFormat, 95, tempFile)
            dateTakenMs = ExtendedExifMetadataCodec.applyExtendedMetadata(
                context = context,
                sourceUri = Uri.parse(ctx.originalUriString),
                targetFile = tempFile,
                format = outFormat,
                outputWidth = srcBmp.width,
                outputHeight = srcBmp.height,
                preserveExif = step.preserveExtendedExif,
                preserveGps = step.preserveGps,
            )
            exportDestinationManager.exportFile(
                sourceFile = tempFile,
                extension = step.exportFormat.extension,
                mimeType = step.exportFormat.mimeType,
                filenameContext = ExportFilenameContext(
                    originalName = ctx.displayName,
                    resolution = "${srcBmp.width}x${srcBmp.height}",
                    tool = step.filenameSuffix.ifBlank { "workflow" },
                ),
                dateTakenMs = dateTakenMs,
            ).toString()
        } finally {
            if (!srcBmp.isRecycled) srcBmp.recycle()
            runCatching { tempFile.delete() }
        }
    }

    override suspend fun runRemoteUploadOrSync(
        step: WorkflowStepSpec.RemoteUploadOrSyncStep,
        outputUriString: String,
        ctx: WorkflowWorkingContext,
    ): String {
        if (step.targetType == WorkflowUploadTargetType.FOLDER_SYNC_PROFILE) {
            val profileId = step.syncProfileId?.takeIf { it.isNotBlank() }
                ?: throw RemoteAiNotConfiguredException(RemoteServiceId.SMB, "No Folder Sync profile selected.")
            val entity = folderSyncDao.getProfileById(profileId)
                ?: throw RemoteAiNotConfiguredException(RemoteServiceId.SMB, "Selected Folder Sync profile no longer exists.")
            val settings = settingsPreferences.awaitLoadedSettings()
            FolderSyncWorkScheduler.enqueueImmediateSync(
                context = context,
                profile = entity.toDomain(),
                globalAllowMobileData = settings.allowMobileDataTransfers,
                forceCellularOverride = step.allowCellularOverride,
            )
            return "Sync: ${entity.name}"
        }

        val serviceId = when (step.targetType) {
            WorkflowUploadTargetType.IMMICH -> RemoteServiceId.IMMICH
            WorkflowUploadTargetType.SMB -> RemoteServiceId.SMB
            WorkflowUploadTargetType.GOOGLE_DRIVE -> RemoteServiceId.GOOGLE_DRIVE
            WorkflowUploadTargetType.FOLDER_SYNC_PROFILE -> RemoteServiceId.SMB
        }
        val outcome = remoteTransferQueue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = serviceId,
                direction = RemoteTransferDirection.UPLOAD,
                title = "Workflow: ${ctx.displayName}",
                localUriOrPath = outputUriString,
                remotePath = step.remoteFolderPath,
                allowCellularOverride = step.allowCellularOverride,
                isAutoUpload = false,
                bucketId = ctx.bucketId,
            ),
        )
        return when (outcome) {
            is TransferEnqueueOutcome.Enqueued -> "Queued ${serviceId.displayName} upload"
            is TransferEnqueueOutcome.Rejected -> throw RemoteAiUnreachableException(serviceId, outcome.reason)
        }
    }

    override suspend fun runNextcloudTaskProcessing(
        step: WorkflowStepSpec.NextcloudTaskProcessingStep,
        ctx: WorkflowWorkingContext,
    ): String {
        val aiClient = remoteAiClient
            ?: throw RemoteAiNotConfiguredException(RemoteServiceId.NEXTCLOUD, "Remote AI client unavailable.")
        val task = aiClient.runNextcloudTaskProcessing(
            taskTypeId = step.taskTypeId,
            inputMap = mapOf("input" to step.promptInput.ifBlank { ctx.displayName }),
            cancellationToken = ctx.cancellationToken
        )
        return "Nextcloud Task #${task.id}: ${task.status}"
    }

    override suspend fun runRemoteComfyUi(
        step: WorkflowStepSpec.RemoteComfyUiStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val client = comfyUiApiClient
            ?: throw RemoteAiNotConfiguredException(RemoteServiceId.COMFYUI, "ComfyUI client unavailable.")
        val srcBmp = decodeCurrentBitmap(ctx)
        val srcPng = bitmapToPngBytes(srcBmp)
        val maskPng = if (step.useActiveMask) {
            ctx.activeMaskAlpha?.let { alpha ->
                buildGrayscaleMaskPng(alpha, ctx.activeMaskWidth, ctx.activeMaskHeight, srcBmp.width, srcBmp.height)
            }
        } else null
        val gen = client.executeWorkflow(
            workflowTemplateJson = step.workflowTemplateJson,
            sourceImagePngBytes = srcPng,
            maskImagePngBytes = maskPng,
            requestParams = com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiBindRequest(
                positivePrompt = step.positivePrompt,
                negativePrompt = step.negativePrompt,
                steps = step.steps,
                cfgScale = step.cfgScale,
                denoiseStrength = step.denoiseStrength,
                width = srcBmp.width,
                height = srcBmp.height
            ),
            sourcePathOrUri = ctx.originalUriString,
            bucketId = ctx.bucketId,
            cancellationToken = ctx.cancellationToken
        )
        if (!srcBmp.isRecycled) srcBmp.recycle()
        val outFile = writeBytesWithExifAndTemp(gen.imageBytes, "comfyui", "png", EnhancerOutputFormat.PNG, ctx)
        return WorkflowStepFileResult(outFile, "ComfyUI (${gen.resolvedTier.label})")
    }

    override suspend fun runRemoteSdWebUiForge(
        step: WorkflowStepSpec.RemoteSdWebUiForgeStep,
        ctx: WorkflowWorkingContext,
    ): WorkflowStepFileResult {
        val client = sdWebUiForgeApiClient
            ?: throw RemoteAiNotConfiguredException(RemoteServiceId.SD_WEBUI_FORGE, "SD WebUI / Forge client unavailable.")
        val srcBmp = decodeCurrentBitmap(ctx)
        val srcPng = bitmapToPngBytes(srcBmp)
        val maskPng = if (step.useActiveMask) {
            ctx.activeMaskAlpha?.let { alpha ->
                buildGrayscaleMaskPng(alpha, ctx.activeMaskWidth, ctx.activeMaskHeight, srcBmp.width, srcBmp.height)
            }
        } else null
        val gen = client.img2img(
            sourceImagePngBytes = srcPng,
            maskImagePngBytes = maskPng,
            params = com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiGenerationParams(
                positivePrompt = step.positivePrompt,
                negativePrompt = step.negativePrompt,
                steps = step.steps,
                cfgScale = step.cfgScale,
                denoisingStrength = step.denoiseStrength,
                width = srcBmp.width,
                height = srcBmp.height,
                checkpointOverride = step.checkpointOverride.takeIf { it.isNotBlank() }
            ),
            sourcePathOrUri = ctx.originalUriString,
            bucketId = ctx.bucketId,
            cancellationToken = ctx.cancellationToken
        )
        if (!srcBmp.isRecycled) srcBmp.recycle()
        val outFile = writeBytesWithExifAndTemp(gen.imageBytes, "forge", "png", EnhancerOutputFormat.PNG, ctx)
        return WorkflowStepFileResult(outFile, "SD WebUI / Forge (${gen.resolvedTier.label})")
    }

    private fun decodeCurrentBitmap(ctx: WorkflowWorkingContext): Bitmap {
        val uri = currentUri(ctx)
        val bytes = if (ctx.currentIsFilePath) {
            File(ctx.currentLocation).readBytes()
        } else {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IOException("Unable to read image for remote diffusion step.")
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IOException("Could not decode image bytes.")
    }

    private fun bitmapToPngBytes(bmp: Bitmap): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun buildGrayscaleMaskPng(
        alpha: FloatArray,
        maskW: Int,
        maskH: Int,
        targetW: Int,
        targetH: Int
    ): ByteArray {
        val rawBmp = Bitmap.createBitmap(maskW.coerceAtLeast(1), maskH.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val px = IntArray(rawBmp.width * rawBmp.height)
        for (i in px.indices) {
            val a = ((alpha.getOrElse(i) { 0f }).coerceIn(0f, 1f) * 255f).toInt()
            px[i] = android.graphics.Color.argb(255, a, a, a)
        }
        rawBmp.setPixels(px, 0, rawBmp.width, 0, 0, rawBmp.width, rawBmp.height)
        val scaled = if (rawBmp.width != targetW || rawBmp.height != targetH) {
            Bitmap.createScaledBitmap(rawBmp, targetW.coerceAtLeast(1), targetH.coerceAtLeast(1), true)
                .also { if (!rawBmp.isRecycled) rawBmp.recycle() }
        } else rawBmp
        val out = java.io.ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (!scaled.isRecycled) scaled.recycle()
        return out.toByteArray()
    }

    override suspend fun exportFinalFallbackIfUnexported(ctx: WorkflowWorkingContext): String =
        runExifSave(
            step = WorkflowStepSpec.ExifSaveStep(
                exportFormat = LocalAiExportFormat.PNG,
                preserveExtendedExif = ctx.preserveIntermediateExif,
                preserveGps = false,
                filenameSuffix = "workflow",
            ),
            ctx = ctx,
        )

    private fun currentUri(ctx: WorkflowWorkingContext): Uri =
        if (ctx.currentIsFilePath) Uri.fromFile(File(ctx.currentLocation)) else Uri.parse(ctx.currentLocation)

    private suspend fun writeBytesWithExifAndTemp(
        bytes: ByteArray,
        prefix: String,
        ext: String,
        format: EnhancerOutputFormat,
        ctx: WorkflowWorkingContext,
    ): File = withContext(Dispatchers.IO) {
        val outFile = File(ctx.scratchDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.$ext")
        ctx.tempFilesToCleanup += outFile
        outFile.writeBytes(bytes)
        if (ctx.preserveIntermediateExif) {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
                ExtendedExifMetadataCodec.applyExtendedMetadata(
                    context = context,
                    sourceUri = Uri.parse(ctx.originalUriString),
                    targetFile = outFile,
                    format = format,
                    outputWidth = boundsOpts.outWidth,
                    outputHeight = boundsOpts.outHeight,
                    preserveExif = true,
                    preserveGps = false,
                )
            }
        }
        outFile
    }

    private suspend fun writeBitmapToTemp(
        bmp: Bitmap,
        prefix: String,
        ctx: WorkflowWorkingContext,
    ): File = writeBitmapEncodedWithFormat(bmp, LocalAiExportFormat.PNG, 100, prefix, ctx)

    private suspend fun writeBitmapEncodedWithFormat(
        bmp: Bitmap,
        format: LocalAiExportFormat,
        quality: Int,
        prefix: String,
        ctx: WorkflowWorkingContext,
    ): File = withContext(Dispatchers.IO) {
        val outFile = File(ctx.scratchDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.${format.extension}")
        ctx.tempFilesToCleanup += outFile
        encodeBitmapToFile(bmp, format, quality, outFile)
        if (ctx.preserveIntermediateExif) {
            ExtendedExifMetadataCodec.applyExtendedMetadata(
                context = context,
                sourceUri = Uri.parse(ctx.originalUriString),
                targetFile = outFile,
                format = toEnhancerOutputFormat(format),
                outputWidth = bmp.width,
                outputHeight = bmp.height,
                preserveExif = true,
                preserveGps = false,
            )
        }
        outFile
    }

    private fun encodeBitmapToFile(
        bmp: Bitmap,
        format: LocalAiExportFormat,
        quality: Int,
        outFile: File,
    ) {
        outFile.outputStream().use { out ->
            val compressFmt = when (format) {
                LocalAiExportFormat.PNG -> Bitmap.CompressFormat.PNG
                LocalAiExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                LocalAiExportFormat.WEBP -> {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSLESS
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                }
            }
            val q = if (format == LocalAiExportFormat.JPEG) quality.coerceIn(10, 100) else 100
            if (!bmp.compress(compressFmt, q, out)) {
                throw IOException("Failed to encode bitmap to ${format.label}")
            }
        }
    }

    private fun toEnhancerOutputFormat(format: LocalAiExportFormat): EnhancerOutputFormat = when (format) {
        LocalAiExportFormat.PNG -> EnhancerOutputFormat.PNG
        LocalAiExportFormat.WEBP -> EnhancerOutputFormat.WEBP
        LocalAiExportFormat.JPEG -> EnhancerOutputFormat.JPEG
    }
}
