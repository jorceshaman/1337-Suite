package com.danielsapps.suite1337.core.workflow

import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WorkflowEngineAndModelsTest {

    private val createdRoots = mutableListOf<File>()

    @After
    fun tearDown() {
        createdRoots.forEach { it.deleteRecursively() }
    }

    private fun newScratchRoot(): File =
        Files.createTempDirectory("wf_test_").toFile().also { createdRoots += it }

    @Test
    fun `WorkflowJsonCodec round-trips all 7 step types including Fixed and Target Min Resolution enhancers`() {
        val originalPreset = WorkflowPreset(
            id = "preset-all-7",
            name = "Full Multi-Tier Chain",
            description = "Tests every workflow step type",
            defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX,
            preserveIntermediateExif = true,
            steps = listOf(
                WorkflowStepSpec.LocalAutoMaskStep(
                    stepId = "s1",
                    mode = WorkflowAutoMaskMode.CENTER_TAP_SAM,
                    dilationPx = 8,
                    featherPx = 5,
                    invertMask = true,
                ),
                WorkflowStepSpec.RemoteIOPaintStep(
                    stepId = "s2",
                    prompt = "remove watermarks cleanly",
                    sdStrength = 0.8f,
                    sdSteps = 22,
                    fallbackPolicyOverride = WorkflowRemoteFallbackPolicy.PAUSE_QUEUE,
                ),
                WorkflowStepSpec.RemoteSnapOtterStep(
                    stepId = "s3",
                    pipelineId = "restore_photo",
                    pipelineName = "Photo Restore",
                    categoryId = "restoration",
                    paramValues = mapOf("face_enhance" to "true"),
                ),
                WorkflowStepSpec.AiEnhancerStep(
                    stepId = "s4",
                    label = "Target 4K",
                    config = EnhancerJobConfig(
                        enableSuperRes = true,
                        scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                        targetPreset = TargetResolutionPreset.CUSTOM,
                        customMinWidthPx = 3840,
                        customMinHeightPx = 2160,
                        enablePortraitEnhance = true,
                        enableBwColorize = true,
                    ),
                ),
                WorkflowStepSpec.AiEnhancerStep(
                    stepId = "s5",
                    label = "Fixed 16x",
                    config = EnhancerJobConfig(
                        enableSuperRes = true,
                        scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                        fixedMultiplier = FixedScaleMultiplier.X16,
                    ),
                ),
                WorkflowStepSpec.MediaTransformStep(
                    stepId = "s6",
                    maxLongEdgePx = 4096,
                    rotationDegrees = 90,
                    outputFormat = LocalAiExportFormat.WEBP,
                ),
                WorkflowStepSpec.ExifSaveStep(
                    stepId = "s7",
                    exportFormat = LocalAiExportFormat.JPEG,
                    preserveExtendedExif = true,
                    preserveGps = false,
                    filenameSuffix = "master",
                ),
                WorkflowStepSpec.RemoteUploadOrSyncStep(
                    stepId = "s8",
                    targetType = WorkflowUploadTargetType.IMMICH,
                    remoteFolderPath = "Workflow/Archive",
                ),
            ),
        )

        val jobSpec = WorkflowBatchJobSpec(
            batchId = "batch-42",
            preset = originalPreset,
            items = listOf(WorkflowBatchInputItem("i1", "content://media/1", "sample.jpg", startStepIndex = 2)),
        )
        val decoded = WorkflowBatchJobSpec.fromJsonString(jobSpec.toJsonString())
        assertNotNull(decoded)
        assertEquals("batch-42", decoded!!.batchId)
        assertEquals(originalPreset.steps.size, decoded.preset.steps.size)
        assertEquals(WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX, decoded.preset.defaultFallbackPolicy)

        val step4 = decoded.preset.steps[3] as WorkflowStepSpec.AiEnhancerStep
        assertEquals(EnhancerScalingMode.TARGET_MIN_RESOLUTION, step4.config.scalingMode)
        assertEquals(3840, step4.config.customMinWidthPx)
        assertEquals(2160, step4.config.customMinHeightPx)
        assertTrue(step4.config.enablePortraitEnhance)
        assertTrue(step4.config.enableBwColorize)

        val step5 = decoded.preset.steps[4] as WorkflowStepSpec.AiEnhancerStep
        assertEquals(FixedScaleMultiplier.X16, step5.config.fixedMultiplier)
        assertEquals(2, decoded.items.first().startStepIndex)
    }

    @Test
    fun `executeItem runs chain end-to-end and deletes all intermediate temp scratch files in finally`() = runBlocking {
        val root = newScratchRoot()
        val trace = mutableListOf<String>()
        val createdTempFiles = mutableListOf<File>()

        val driver = object : StubDriver(root, trace, createdTempFiles) {}
        val engine = WorkflowExecutionEngine(driver, clockMs = { 1000L })

        val preset = WorkflowPreset(
            id = "e2e",
            name = "Full Pipeline",
            steps = listOf(
                WorkflowStepSpec.LocalAutoMaskStep(),
                WorkflowStepSpec.RemoteIOPaintStep(),
                WorkflowStepSpec.AiEnhancerStep(),
                WorkflowStepSpec.ExifSaveStep(),
                WorkflowStepSpec.RemoteUploadOrSyncStep(targetType = WorkflowUploadTargetType.SMB),
            ),
        )

        val outcome = engine.executeItem(
            runId = "run-1",
            preset = preset,
            item = WorkflowBatchInputItem("item-1", "content://img/1", "photo.jpg"),
        )

        assertTrue(outcome is WorkflowItemOutcome.Succeeded)
        val succeeded = outcome as WorkflowItemOutcome.Succeeded
        assertEquals("content://exported/final.png", succeeded.primaryOutputUriString)
        assertEquals(listOf("mask", "iopaint", "enhancer", "exif", "upload:SMB"), trace)
        assertTrue(createdTempFiles.isNotEmpty())
        assertTrue("All intermediate temp files must be deleted after completion", createdTempFiles.none { it.exists() })
        assertFalse("Item scratch dir must be cleaned up", File(root, "run-1/item-1").exists())
    }

    @Test
    fun `unreachable remote honors PAUSE_QUEUE vs FALLBACK_TO_LOCAL_ONNX vs SKIP_STEP vs FAIL_ITEM and still cleans temps`() = runBlocking {
        val root = newScratchRoot()
        val presetBase = WorkflowPreset(
            id = "resilience",
            name = "Resilience",
            steps = listOf(
                WorkflowStepSpec.LocalAutoMaskStep(),
                WorkflowStepSpec.RemoteIOPaintStep(label = "IOPaint Host"),
                WorkflowStepSpec.ExifSaveStep(),
            ),
        )

        // 1. PAUSE_QUEUE
        val pauseDriver = object : StubDriver(root) {
            override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
                throw RemoteAiUnreachableException(RemoteServiceId.IOPAINT, "LAN host offline")
            }
        }
        val pauseEngine = WorkflowExecutionEngine(pauseDriver)
        val paused = pauseEngine.executeItem(
            runId = "r-pause",
            preset = presetBase.copy(defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.PAUSE_QUEUE),
            item = WorkflowBatchInputItem("i-pause", "content://img/1", "p.jpg"),
        )
        assertTrue(paused is WorkflowItemOutcome.PausedQueue)
        assertEquals(1, (paused as WorkflowItemOutcome.PausedQueue).pausedAtStepIndex)
        assertFalse(File(root, "r-pause/i-pause").exists())

        // 2. FALLBACK_TO_LOCAL_ONNX
        val fbTrace = mutableListOf<String>()
        val fbDriver = object : StubDriver(root, fbTrace) {
            override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
                throw RemoteAiUnreachableException(RemoteServiceId.IOPAINT, "LAN host offline")
            }
        }
        val fbOutcome = WorkflowExecutionEngine(fbDriver).executeItem(
            runId = "r-fb",
            preset = presetBase.copy(defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX),
            item = WorkflowBatchInputItem("i-fb", "content://img/2", "p2.jpg"),
        ) as WorkflowItemOutcome.Succeeded
        assertTrue("iopaint-local-fallback" in fbTrace)
        assertTrue(fbOutcome.warnings.any { it.contains("Local ONNX") })

        // 3. SKIP_STEP
        val skipTrace = mutableListOf<String>()
        val skipDriver = object : StubDriver(root, skipTrace) {
            override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
                throw RemoteAiUnreachableException(RemoteServiceId.IOPAINT, "LAN host offline")
            }
        }
        val skipOutcome = WorkflowExecutionEngine(skipDriver).executeItem(
            runId = "r-skip",
            preset = presetBase.copy(defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.SKIP_STEP),
            item = WorkflowBatchInputItem("i-skip", "content://img/3", "p3.jpg"),
        ) as WorkflowItemOutcome.Succeeded
        assertEquals(listOf("mask", "exif"), skipTrace)
        assertTrue(skipOutcome.warnings.any { it.contains("Skipped") })

        // 4. FAIL_ITEM
        val failDriver = object : StubDriver(root) {
            override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
                throw RemoteAiUnreachableException(RemoteServiceId.IOPAINT, "LAN host offline")
            }
        }
        val failed = WorkflowExecutionEngine(failDriver).executeItem(
            runId = "r-fail",
            preset = presetBase.copy(defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FAIL_ITEM),
            item = WorkflowBatchInputItem("i-fail", "content://img/4", "p4.jpg"),
        )
        assertTrue(failed is WorkflowItemOutcome.Failed)
    }

    /**
     * A step that hands back a path it did not create (here: the user's original photo, as a no-op transform would)
     * must never have that file deleted by intermediate-temp cleanup. Only files inside the item's scratch dir go.
     */
    @Test
    fun `cleanup never deletes a file outside the item scratch dir even if a step returns it`() = runBlocking {
        val root = newScratchRoot()
        val userPhoto = File(newScratchRoot(), "IMG_0001.jpg").apply { writeText("precious original") }
        val driver = object : StubDriver(root) {
            override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult =
                WorkflowStepFileResult(userPhoto, "no-op passthrough")
        }
        val outcome = WorkflowExecutionEngine(driver).executeItem(
            runId = "run-safe",
            preset = WorkflowPreset(
                id = "safe",
                name = "Passthrough",
                steps = listOf(WorkflowStepSpec.RemoteIOPaintStep(), WorkflowStepSpec.ExifSaveStep()),
            ),
            item = WorkflowBatchInputItem("item-safe", userPhoto.toURI().toString(), "IMG_0001.jpg"),
        )
        assertTrue(outcome is WorkflowItemOutcome.Succeeded)
        assertTrue("the user's original file was deleted by scratch cleanup", userPhoto.exists())
        assertEquals("precious original", userPhoto.readText())
        assertFalse(File(root, "run-safe/item-safe").exists())
    }
    private open class StubDriver(
        private val rootDir: File,
        private val trace: MutableList<String> = mutableListOf(),
        private val trackedFiles: MutableList<File> = mutableListOf(),
    ) : WorkflowStepDriver {

        override suspend fun createItemScratchDir(runId: String, itemId: String): File =
            File(rootDir, "$runId/$itemId").apply { mkdirs() }

        override suspend fun runLocalAutoMask(step: WorkflowStepSpec.LocalAutoMaskStep, ctx: WorkflowWorkingContext): WorkflowMaskResult {
            trace += "mask"
            return WorkflowMaskResult(FloatArray(4) { 1f }, 2, 2, "Auto-Mask")
        }

        override suspend fun runRemoteIOPaint(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
            trace += "iopaint"
            val f = File(ctx.scratchDir, "iopaint.png").apply { writeText("img"); trackedFiles += this }
            return WorkflowStepFileResult(f, "IOPaint")
        }

        override suspend fun runLocalIOPaintFallback(step: WorkflowStepSpec.RemoteIOPaintStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
            trace += "iopaint-local-fallback"
            val f = File(ctx.scratchDir, "iopaint_fb.png").apply { writeText("fb"); trackedFiles += this }
            return WorkflowStepFileResult(f, "Local ONNX Erase")
        }

        override suspend fun runRemoteSnapOtter(step: WorkflowStepSpec.RemoteSnapOtterStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
            trace += "snapotter"
            val f = File(ctx.scratchDir, "snapotter.png").apply { writeText("so"); trackedFiles += this }
            return WorkflowStepFileResult(f, "SnapOtter")
        }

        override suspend fun runLocalSnapOtterFallback(step: WorkflowStepSpec.RemoteSnapOtterStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
            trace += "snapotter-local-fallback"
            val f = File(ctx.scratchDir, "snapotter_fb.png").apply { writeText("sofb"); trackedFiles += this }
            return WorkflowStepFileResult(f, "Local Enhancer Fallback")
        }

        override suspend fun runAiEnhancer(step: WorkflowStepSpec.AiEnhancerStep, ctx: WorkflowWorkingContext, writeToTempFile: File): WorkflowStepFileResult {
            trace += "enhancer"
            writeToTempFile.writeText("enh")
            trackedFiles += writeToTempFile
            return WorkflowStepFileResult(writeToTempFile, "Enhancer")
        }

        override suspend fun runMediaTransform(step: WorkflowStepSpec.MediaTransformStep, ctx: WorkflowWorkingContext): WorkflowStepFileResult {
            trace += "transform"
            val f = File(ctx.scratchDir, "tx.png").apply { writeText("tx"); trackedFiles += this }
            return WorkflowStepFileResult(f, "Transform")
        }

        override suspend fun runExifSave(step: WorkflowStepSpec.ExifSaveStep, ctx: WorkflowWorkingContext): String {
            trace += "exif"
            return "content://exported/final.png"
        }

        override suspend fun runRemoteUploadOrSync(step: WorkflowStepSpec.RemoteUploadOrSyncStep, outputUriString: String, ctx: WorkflowWorkingContext): String {
            trace += "upload:${step.targetType.name}"
            return "Queued ${step.targetType.label}"
        }

        override suspend fun exportFinalFallbackIfUnexported(ctx: WorkflowWorkingContext): String {
            trace += "fallback-export"
            return "content://exported/auto.png"
        }
    }
}
