package com.danielsapps.suite1337.core.ai.enhancer

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintApiClient
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPluginKind
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.local.OnnxTensorNameResolver
import com.danielsapps.suite1337.core.ai.local.ResolvedLocalModel
import com.danielsapps.suite1337.core.scheduler.AvailableRamGate
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.LocalComputeKind
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified **AI Image Enhancer Studio** execution engine supporting:
 * - Multi-scale (`x2`–`x16`) & aspect-locked Target Minimum Resolution upscaling (`1080p`–`8K` / Custom)
 * - Fast (`SRVGGNetCompact` / `SPAN`) & High Detail (`Real-ESRGAN` / `RRDBNet`) profiles + custom user models
 * - Transparent image upscaling (edge-bled RGB + alpha-matte preservation OR solid background fill)
 * - 1-tap offline B&W CIE `LAB` colorization (`DDColor`-class)
 * - Portrait face detection, FFHQ alignment, blind restoration (`GFPGAN`/`CodeFormer`) & feather blend
 * - Instant subject background removal (`RMBG-1.4` / `IS-Net` / `U2Net`)
 * - Streamed disk-backed raster + Lanczos-3 resampling + PNG/`FFmpegKit` encoding above `8,192px`
 * - Optional 2-Tier Remote GPU Offload via `IOPaintApiClient` (honoring `.nomedia` privacy guard)
 * - Extended EXIF + optional GPS + ICC profile preservation & non-destructive `ExportDestinationManager` export
 */
class AiImageEnhancerEngine(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val localAiImageEngine: LocalAiImageEngine,
    private val exportDestinationManager: ExportDestinationManager,
    private val ioPaintApiClient: IOPaintApiClient? = null,
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val ramGate: AvailableRamGate? = null
) {

    class PreparedEnhancerInput internal constructor(
        val photoUri: Uri,
        val displayName: String,
        val config: EnhancerJobConfig,
        internal val sourceMeta: SourceImageMeta,
        internal val scratchDir: File,
        internal var raster: PixelRaster?,
        val plan: EnhancerResolutionPlan,
        internal val engineNotes: MutableList<String>,
        internal val preserveAlphaDuringSr: Boolean,
        internal val startNs: Long
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        internal fun detachOwnership(): Pair<PixelRaster?, File> {
            closed.set(true)
            val r = raster
            raster = null
            return r to scratchDir
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { raster?.close() }
            raster = null
            runCatching { scratchDir.deleteRecursively() }
        }
    }

    class ComputedEnhancerRaster internal constructor(
        val photoUri: Uri,
        val displayName: String,
        val config: EnhancerJobConfig,
        internal val sourceMeta: SourceImageMeta,
        internal val scratchDir: File,
        internal val finalRaster: PixelRaster,
        val plan: EnhancerResolutionPlan,
        internal val engineNotes: List<String>,
        val facesRestored: Int,
        internal val startNs: Long
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { finalRaster.close() }
            runCatching { scratchDir.deleteRecursively() }
        }
    }

    suspend fun readOrientedBoundsAndDisplayName(uri: Uri): Triple<Int, Int, String> =
        withContext(Dispatchers.IO) {
            val (w, h) = localAiImageEngine.readOrientedImageBounds(uri)
            val name = queryDisplayName(uri)
            Triple(w.coerceAtLeast(1), h.coerceAtLeast(1), name)
        }

    suspend fun previewResolution(
        sourceWidth: Int,
        sourceHeight: Int,
        config: EnhancerJobConfig
    ): EnhancerResolutionPlan = withContext(Dispatchers.Default) {
        val availableScales = resolveAvailableNativeScales(config, fallbackIdealIfEmpty = true)
        EnhancerResolutionCalculator.calculate(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            config = config,
            availableNativeScales = availableScales
        )
    }

    suspend fun enhanceAndExport(
        photoUri: Uri,
        config: EnhancerJobConfig,
        displayNameOverride: String? = null,
        createPreviewBitmap: Boolean = true,
        outputFileOverride: File? = null,
        onProgress: (percent: Int, message: String) -> Unit = { _, _ -> }
    ): Result<EnhancerRunResult> = withContext(Dispatchers.Default) {
        runCatching {
            val prepared = prepareEnhancerInput(
                photoUri = photoUri,
                config = config,
                displayNameOverride = displayNameOverride,
                onProgress = onProgress
            )
            val computed = executeEnhancerComputePasses(
                prepared = prepared,
                priority = JobPriority.INTERACTIVE,
                onProgress = onProgress
            )
            commitEnhancerOutput(
                computed = computed,
                createPreviewBitmap = createPreviewBitmap,
                outputFileOverride = outputFileOverride,
                onProgress = onProgress
            )
        }
    }

    suspend fun prepareEnhancerInput(
        photoUri: Uri,
        config: EnhancerJobConfig,
        displayNameOverride: String? = null,
        onProgress: (percent: Int, message: String) -> Unit = { _, _ -> }
    ): PreparedEnhancerInput = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val displayName = displayNameOverride?.takeIf { it.isNotBlank() } ?: queryDisplayName(photoUri)
        onProgress(2, "Inspecting $displayName…")

        val sourceMeta = inspectSourceMetadata(photoUri)
        val availableScales = resolveAvailableNativeScales(
            config = config,
            fallbackIdealIfEmpty = config.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU
        )

        val scratchDir = File(context.cacheDir, "enhancer_scratch/${System.nanoTime()}").apply {
            mkdirs()
        }
        var currentRaster: PixelRaster? = null
        try {
            onProgress(5, "Decoding $displayName (${sourceMeta.orientedWidth}×${sourceMeta.orientedHeight})…")
            currentRaster = decodeUriToPixelRaster(
                uri = photoUri,
                exifOrientation = sourceMeta.exifOrientation,
                scratchDir = scratchDir
            )
            val srcW = currentRaster.width
            val srcH = currentRaster.height

            val plan = EnhancerResolutionCalculator.calculate(
                sourceWidth = srcW,
                sourceHeight = srcH,
                config = config,
                availableNativeScales = availableScales
            )

            val engineNotes = mutableListOf<String>()
            val hasSourceAlpha = scanRasterHasTransparency(currentRaster)

            // Handle Solid Background Fill BEFORE neural super-resolution if requested
            if (hasSourceAlpha &&
                config.alphaMode == AlphaUpscaleMode.SOLID_FILL &&
                config.enableSuperRes &&
                !config.enableBgRemoval
            ) {
                compositeRasterOverSolidColor(currentRaster, config.solidFillArgb)
                engineNotes += "Alpha Pre-Fill"
            }

            val preserveAlphaDuringSr = hasSourceAlpha &&
                config.alphaMode == AlphaUpscaleMode.PRESERVE_ALPHA &&
                !config.enableBgRemoval

            PreparedEnhancerInput(
                photoUri = photoUri,
                displayName = displayName,
                config = config,
                sourceMeta = sourceMeta,
                scratchDir = scratchDir,
                raster = currentRaster,
                plan = plan,
                engineNotes = engineNotes,
                preserveAlphaDuringSr = preserveAlphaDuringSr,
                startNs = startNs
            )
        } catch (t: Throwable) {
            runCatching { currentRaster?.close() }
            runCatching { scratchDir.deleteRecursively() }
            throw t
        }
    }

    suspend fun executeEnhancerComputePasses(
        prepared: PreparedEnhancerInput,
        priority: JobPriority = JobPriority.NORMAL,
        onProgress: (percent: Int, message: String) -> Unit = { _, _ -> }
    ): ComputedEnhancerRaster = withContext(Dispatchers.Default) {
        val (detachedRaster, scratchDir) = prepared.detachOwnership()
        var currentRaster: PixelRaster? = detachedRaster
        val config = prepared.config
        val plan = prepared.plan
        val photoUri = prepared.photoUri
        val engineNotes = prepared.engineNotes
        val preserveAlphaDuringSr = prepared.preserveAlphaDuringSr

        val usesLocalCompute =
            (config.enableSuperRes && !plan.skipUpscale && plan.aiPassScales.isNotEmpty() &&
                config.executionBackend == EnhancerExecutionBackend.ON_DEVICE_ONNX) ||
                plan.usesLanczosResample ||
                config.enableBwColorize ||
                config.enablePortraitEnhance ||
                config.enableBgRemoval

        suspend fun runComputePasses(): ComputedEnhancerRaster {
            // 1. Multi-Scale Super-Resolution passes (x2–x16)
            if (config.enableSuperRes && !plan.skipUpscale && plan.aiPassScales.isNotEmpty()) {
                when (config.executionBackend) {
                    EnhancerExecutionBackend.REMOTE_2TIER_GPU -> {
                        currentRaster = runRemoteSuperResPasses(
                            initialRaster = currentRaster!!,
                            passScales = plan.aiPassScales,
                            config = config,
                            preserveAlpha = preserveAlphaDuringSr,
                            sourceUri = photoUri,
                            scratchDir = scratchDir,
                            engineNotes = engineNotes,
                            onProgress = { frac, msg ->
                                onProgress((8 + frac * 54f).roundToInt(), msg)
                            }
                        )
                    }

                    EnhancerExecutionBackend.ON_DEVICE_ONNX -> {
                        currentRaster = runOnDeviceSuperResPasses(
                            initialRaster = currentRaster!!,
                            passScales = plan.aiPassScales,
                            plan = plan,
                            config = config,
                            preserveAlpha = preserveAlphaDuringSr,
                            scratchDir = scratchDir,
                            engineNotes = engineNotes,
                            priority = priority,
                            onProgress = { frac, msg ->
                                onProgress((8 + frac * 54f).roundToInt(), msg)
                            }
                        )
                    }
                }
            } else if (config.enableSuperRes && plan.skipUpscale) {
                engineNotes += "Skip Upscale (≥ Target)"
            }

            // 2. High-Precision Streamed Lanczos-3 Resampling (never downscaling below 1.0x input)
            val curAfterSr = currentRaster!!
            if (curAfterSr.width != plan.outputWidth || curAfterSr.height != plan.outputHeight) {
                onProgress(64, "Resampling via Lanczos-3 to ${plan.outputWidth}×${plan.outputHeight}…")
                val targetRaster = PixelRasterFactory.create(
                    width = plan.outputWidth,
                    height = plan.outputHeight,
                    scratchDir = scratchDir,
                    prefix = "lanczos_out"
                )
                try {
                    Lanczos3Resampler.resample(
                        source = curAfterSr,
                        destination = targetRaster,
                        preserveAlpha = preserveAlphaDuringSr
                    ) { frac ->
                        onProgress(64 + (frac * 8f).roundToInt(), "Lanczos-3 filtering ${(frac * 100).roundToInt()}%…")
                    }
                    curAfterSr.close()
                    currentRaster = targetRaster
                    engineNotes += "Lanczos-3"
                } catch (t: Throwable) {
                    targetRaster.close()
                    throw t
                }
            }

            // 3. 1-Tap B&W Photo Colorization (CIE LAB preserving full-res L* luminance)
            if (config.enableBwColorize) {
                val colorModel = modelRepository.resolveModelForCapability(
                    capability = LocalAiCapability.PHOTO_COLORIZATION,
                    perJobOverrideModelId = config.colorizeModelOverrideId
                ) ?: throw ModelRequiredException(LocalAiCapability.PHOTO_COLORIZATION)

                LabColorizationEngine.colorizeRasterPreservingLuminance(
                    raster = currentRaster!!,
                    resolvedModel = colorModel,
                    sessionPool = sessionPool,
                    preferHardwareEp = config.preferHardwareAcceleration,
                    saturation = config.colorizeSaturation
                ) { pct, msg ->
                    onProgress(72 + (pct * 0.08f).roundToInt(), msg)
                }
                engineNotes += "Colorize (${colorModel.spec.name})"
            }

            // 4. Portrait Enhancement Mode (Face Detect -> Align -> GFPGAN/CodeFormer -> Feather Blend)
            var facesRestored = 0
            if (config.enablePortraitEnhance) {
                if (config.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU &&
                    ioPaintApiClient != null &&
                    modelRepository.resolveModelForCapability(
                        LocalAiCapability.FACE_RESTORATION,
                        config.faceModelOverrideId
                    ) == null &&
                    max(currentRaster!!.width, currentRaster!!.height) <= 4096
                ) {
                    val updated = tryRemoteFacePlugin(
                        raster = currentRaster!!,
                        sourceUri = photoUri,
                        scratchDir = scratchDir
                    )
                    if (updated != null) {
                        currentRaster!!.close()
                        currentRaster = updated
                        facesRestored = 1
                        engineNotes += "Remote GFPGAN"
                    }
                } else {
                    val faceModel = modelRepository.resolveModelForCapability(
                        capability = LocalAiCapability.FACE_RESTORATION,
                        perJobOverrideModelId = config.faceModelOverrideId
                    ) ?: throw ModelRequiredException(LocalAiCapability.FACE_RESTORATION)

                    facesRestored = PortraitFaceEnhancer.enhanceFacesOnRaster(
                        raster = currentRaster!!,
                        resolvedModel = faceModel,
                        sessionPool = sessionPool,
                        preferHardwareEp = config.preferHardwareAcceleration,
                        blendStrength = config.portraitBlendStrength
                    ) { pct, msg ->
                        onProgress(80 + (pct * 0.07f).roundToInt(), msg)
                    }
                    engineNotes += if (facesRestored > 0) {
                        "${faceModel.spec.name} ($facesRestored face${if (facesRestored == 1) "" else "s"})"
                    } else {
                        "${faceModel.spec.name} (0 faces)"
                    }
                }
            }

            // 5. Instant Background Removal Mode
            if (config.enableBgRemoval) {
                onProgress(88, "Isolating subject background matte…")
                applyBackgroundRemovalToRaster(
                    raster = currentRaster!!,
                    sourceUri = photoUri,
                    config = config
                )
                engineNotes += if (config.bgRemovalSolidBackdrop) "BG Removal (Backdrop)" else "BG Removal (Cutout)"
            }

            val outRaster = currentRaster!!
            return ComputedEnhancerRaster(
                photoUri = photoUri,
                displayName = prepared.displayName,
                config = config,
                sourceMeta = prepared.sourceMeta,
                scratchDir = scratchDir,
                finalRaster = outRaster,
                plan = plan,
                engineNotes = engineNotes.toList(),
                facesRestored = facesRestored,
                startNs = prepared.startNs
            )
        }

        try {
            if (usesLocalCompute && ramGate != null) {
                val computeKind = if (config.enableSuperRes &&
                    config.executionBackend == EnhancerExecutionBackend.ON_DEVICE_ONNX
                ) {
                    LocalComputeKind.ONNX_HEAVY_TILED
                } else {
                    LocalComputeKind.ONNX_LIGHT
                }
                ramGate.withComputePermit(
                    kind = computeKind,
                    priority = priority,
                    label = "AI Enhancer • ${prepared.displayName}"
                ) {
                    runComputePasses()
                }
            } else {
                runComputePasses()
            }
        } catch (t: Throwable) {
            runCatching { currentRaster?.close() }
            runCatching { scratchDir.deleteRecursively() }
            throw t
        }
    }

    suspend fun commitEnhancerOutput(
        computed: ComputedEnhancerRaster,
        createPreviewBitmap: Boolean = false,
        outputFileOverride: File? = null,
        onProgress: (percent: Int, message: String) -> Unit = { _, _ -> }
    ): EnhancerRunResult = withContext(Dispatchers.Default) {
        val finalRaster = computed.finalRaster
        val config = computed.config
        val scratchDir = computed.scratchDir
        val photoUri = computed.photoUri
        val sourceMeta = computed.sourceMeta
        val displayName = computed.displayName
        val plan = computed.plan

        try {
            // If JPEG export is chosen on a transparent raster, flatten against white or fill color cleanly
            if (!config.outputFormat.supportsAlpha && scanRasterHasTransparency(finalRaster)) {
                val flatColor = if (config.enableBgRemoval) config.bgRemovalBackdropArgb else config.solidFillArgb
                compositeRasterOverSolidColor(finalRaster, flatColor)
            }

            // 6. Encode + Extended EXIF Copy + Non-Destructive Export
            onProgress(93, "Encoding ${config.outputFormat.label} (${finalRaster.width}×${finalRaster.height})…")
            val tempOutFile = File(
                scratchDir,
                "enhanced_${System.nanoTime()}.${config.outputFormat.extension}"
            )
            LargeRasterExporter.encodeRasterToFile(
                raster = finalRaster,
                format = config.outputFormat,
                quality = config.effectiveEncodingQuality,
                outFile = tempOutFile,
                scratchDir = scratchDir,
                iccProfileBytes = if (config.preserveExifMetadata) sourceMeta.iccProfileBytes else null
            )

            val exifDateTakenMs = ExtendedExifMetadataCodec.applyExtendedMetadata(
                context = context,
                sourceUri = photoUri,
                targetFile = tempOutFile,
                format = config.outputFormat,
                outputWidth = finalRaster.width,
                outputHeight = finalRaster.height,
                preserveExif = config.preserveExifMetadata,
                preserveGps = config.preserveGpsTags,
                preExtractedIccProfile = sourceMeta.iccProfileBytes
            ) ?: sourceMeta.dateTakenMs

            onProgress(97, if (outputFileOverride != null) "Writing intermediate output…" else "Saving to output folder…")
            val exportedUri = if (outputFileOverride != null) {
                outputFileOverride.parentFile?.mkdirs()
                tempOutFile.copyTo(outputFileOverride, overwrite = true)
                Uri.fromFile(outputFileOverride)
            } else {
                exportDestinationManager.exportFile(
                    sourceFile = tempOutFile,
                    extension = config.outputFormat.extension,
                    mimeType = config.outputFormat.mimeType,
                    filenameContext = ExportFilenameContext(
                        originalName = displayName,
                        resolution = "${finalRaster.width}x${finalRaster.height}",
                        codec = config.outputFormat.label.lowercase(Locale.US),
                        tool = buildToolSlug(config)
                    ),
                    explicitRelativePath = null,
                    dateTakenMs = exifDateTakenMs
                )
            }

            val previewBitmap = if (createPreviewBitmap) {
                LargeRasterExporter.createSafePreviewBitmap(finalRaster, maxEdgePx = 2048)
            } else {
                null
            }
            val elapsedMs = ((System.nanoTime() - computed.startNs) / 1_000_000L).coerceAtLeast(1L)
            onProgress(100, "Complete (${finalRaster.width}×${finalRaster.height})")

            EnhancerRunResult(
                exportedUri = exportedUri,
                previewBitmap = previewBitmap,
                outputWidth = finalRaster.width,
                outputHeight = finalRaster.height,
                resolutionPlan = plan.copy(
                    outputWidth = finalRaster.width,
                    outputHeight = finalRaster.height
                ),
                engineSummary = computed.engineNotes.distinct().joinToString(" • ").ifBlank { "Enhanced" },
                facesRestored = computed.facesRestored,
                elapsedMs = elapsedMs
            )
        } finally {
            computed.close()
        }
    }

    private suspend fun resolveAvailableNativeScales(
        config: EnhancerJobConfig,
        fallbackIdealIfEmpty: Boolean
    ): Set<Int> {
        if (!config.enableSuperRes) return emptySet()
        if (config.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU) {
            return setOf(2, 4)
        }
        val installedStates = modelRepository.allModels.value.ifEmpty {
            modelRepository.refreshInstalledModels()
            modelRepository.allModels.value
        }
        val installedSr = installedStates
            .filter { it.isInstalled && it.spec.supports(LocalAiCapability.SUPER_RES_UPSCALE) }

        if (!config.superResModelOverrideId.isNullOrBlank()) {
            val override = installedSr.firstOrNull { it.spec.id == config.superResModelOverrideId }
            if (override != null) {
                val factor = override.spec.scaleFactor.coerceIn(1, 4)
                return if (factor >= 2) setOf(factor) else setOf(4)
            }
        }

        val matchingScales = installedSr
            .map { it.spec.scaleFactor }
            .filter { it in 2..4 }
            .toSet()

        return when {
            matchingScales.isNotEmpty() -> matchingScales
            fallbackIdealIfEmpty -> setOf(2, 3, 4)
            else -> emptySet()
        }
    }

    private suspend fun runOnDeviceSuperResPasses(
        initialRaster: PixelRaster,
        passScales: List<Int>,
        plan: EnhancerResolutionPlan,
        config: EnhancerJobConfig,
        preserveAlpha: Boolean,
        scratchDir: File,
        engineNotes: MutableList<String>,
        priority: JobPriority = JobPriority.NORMAL,
        onProgress: (Float, String) -> Unit
    ): PixelRaster {
        var current = initialRaster
        val totalPasses = passScales.size.coerceAtLeast(1)
        val tilePx = resolveEffectiveTileSize(config, max(plan.outputWidth, plan.outputHeight))

        try {
            for ((passIdx, requestedScale) in passScales.withIndex()) {
                currentCoroutineContext().ensureActive()
                val resolved = modelRepository.resolveModelForEnhancerUpscale(
                    desiredScale = requestedScale,
                    qualityTierId = config.qualityTier.id,
                    contentProfileId = config.contentProfile.id,
                    perJobOverrideModelId = config.superResModelOverrideId
                ) ?: throw ModelRequiredException(LocalAiCapability.SUPER_RES_UPSCALE)

                val passBaseFrac = passIdx.toFloat() / totalPasses.toFloat()
                val passSpanFrac = 1f / totalPasses.toFloat()

                val next = executeSingleOnnxSuperResPass(
                    source = current,
                    resolved = resolved,
                    config = config,
                    tilePx = tilePx,
                    preserveAlpha = preserveAlpha,
                    scratchDir = scratchDir,
                    priority = priority
                ) { tileFrac, tileMsg, epLabel ->
                    if (passIdx == 0 && tileFrac <= 0f) {
                        engineNotes += "${resolved.spec.name} ($epLabel)"
                    }
                    onProgress(
                        passBaseFrac + tileFrac * passSpanFrac,
                        "Pass ${passIdx + 1}/$totalPasses (${resolved.spec.name}): $tileMsg"
                    )
                }
                if (!engineNotes.any { it.startsWith(resolved.spec.name) }) {
                    engineNotes += resolved.spec.name
                }
                current.close()
                current = next
            }
            return current
        } catch (t: Throwable) {
            if (current !== initialRaster) {
                runCatching { current.close() }
            }
            throw t
        }
    }

    private suspend fun executeSingleOnnxSuperResPass(
        source: PixelRaster,
        resolved: ResolvedLocalModel,
        config: EnhancerJobConfig,
        tilePx: Int,
        preserveAlpha: Boolean,
        scratchDir: File,
        priority: JobPriority = JobPriority.NORMAL,
        onProgress: (Float, String, String) -> Unit
    ): PixelRaster {
        return sessionPool.withResilientSession(
            modelFile = resolved.primaryFile,
            slot = OnnxSessionPool.SLOT_PRIMARY,
            preferHardwareEp = config.preferHardwareAcceleration
        ) { env, session, epLabel ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(
                session = session,
                preferredHint = resolved.spec.inputTensorHint
            )
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(
                session = session,
                roleHint = "spatial"
            )
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val shapeHint = inputInfo?.shape
            val isNhwc = shapeHint != null && shapeHint.size == 4 &&
                (shapeHint[3] == 1L || shapeHint[3] == 3L) &&
                !(shapeHint[1] == 1L || shapeHint[1] == 3L)
            val inputCh = (shapeHint?.getOrNull(if (isNhwc) 3 else 1)?.toInt()?.takeIf { it == 1 || it == 3 })
                ?: resolved.spec.inputChannels.coerceIn(1, 3)

            val fixedInH = shapeHint?.getOrNull(if (isNhwc) 1 else 2)?.toInt()?.takeIf { it in 16..1024 }
            val fixedInW = shapeHint?.getOrNull(if (isNhwc) 2 else 3)?.toInt()?.takeIf { it in 16..1024 }

            val effTileW = (fixedInW ?: tilePx).coerceIn(64, 512)
            val effTileH = (fixedInH ?: tilePx).coerceIn(64, 512)
            val effTileSide = min(effTileW, effTileH)
            val overlap = config.tileOverlapPx.coerceIn(0, (effTileSide / 4).coerceAtLeast(0))

            val tiles = LocalAiMathAndTiling.computeOverlappingTiles(
                imageWidth = source.width,
                imageHeight = source.height,
                tileSize = effTileSide,
                overlap = overlap
            )

            // Determine exact runtime output scale & output range from first tile (falling back to center tile if first tile is dark)
            val rangeState = PassOutputRangeState()
            val firstTile = tiles.first()
            onProgress(0f, "Tile 1/${tiles.size}", epLabel)
            val firstTilePixels = source.readRegion(firstTile.srcX, firstTile.srcY, firstTile.srcW, firstTile.srcH)
            var firstProbeResult = runTileInference(
                env = env,
                session = session,
                inputName = inputName,
                outputName = outputName,
                inputInfo = inputInfo,
                isNhwc = isNhwc,
                inputCh = inputCh,
                fixedInW = fixedInW,
                fixedInH = fixedInH,
                tilePixels = firstTilePixels,
                tileW = firstTile.srcW,
                tileH = firstTile.srcH,
                expectedScale = resolved.spec.scaleFactor.coerceIn(1, 4),
                preserveAlpha = preserveAlpha,
                rangeState = rangeState
            )
            val actualScale = firstProbeResult.detectedScale.coerceIn(1, 4)

            if (rangeState.is255Range == null && tiles.size > 1) {
                val midTile = tiles[tiles.size / 2]
                val midPixels = source.readRegion(midTile.srcX, midTile.srcY, midTile.srcW, midTile.srcH)
                runTileInference(
                    env = env,
                    session = session,
                    inputName = inputName,
                    outputName = outputName,
                    inputInfo = inputInfo,
                    isNhwc = isNhwc,
                    inputCh = inputCh,
                    fixedInW = fixedInW,
                    fixedInH = fixedInH,
                    tilePixels = midPixels,
                    tileW = midTile.srcW,
                    tileH = midTile.srcH,
                    expectedScale = actualScale,
                    preserveAlpha = preserveAlpha,
                    rangeState = rangeState
                )
                if (rangeState.is255Range == true) {
                    // Re-decode dark first tile using confirmed [0..255] pass scale so it isn't blown out by *255.
                    firstProbeResult = runTileInference(
                        env = env,
                        session = session,
                        inputName = inputName,
                        outputName = outputName,
                        inputInfo = inputInfo,
                        isNhwc = isNhwc,
                        inputCh = inputCh,
                        fixedInW = fixedInW,
                        fixedInH = fixedInH,
                        tilePixels = firstTilePixels,
                        tileW = firstTile.srcW,
                        tileH = firstTile.srcH,
                        expectedScale = actualScale,
                        preserveAlpha = preserveAlpha,
                        rangeState = rangeState
                    )
                }
            }

            val outW = source.width * actualScale
            val outH = source.height * actualScale
            val destRaster = PixelRasterFactory.create(
                width = outW,
                height = outH,
                scratchDir = scratchDir,
                prefix = "sr_${actualScale}x"
            )
            val accumulator = RollingBandTileAccumulator(
                outW = outW,
                outH = outH,
                maxTileOutH = effTileSide * actualScale + 8,
                destination = destRaster,
                preserveAlpha = preserveAlpha
            )

            try {
                accumulator.accumulateTile(firstTile, actualScale, firstProbeResult.argbPixels)

                for (i in 1 until tiles.size) {
                    currentCoroutineContext().ensureActive()
                    ramGate?.yieldToHigherPriorityIfWaiting(priority)
                    val tile = tiles[i]
                    val pixels = source.readRegion(tile.srcX, tile.srcY, tile.srcW, tile.srcH)
                    val tileOut = runTileInference(
                        env = env,
                        session = session,
                        inputName = inputName,
                        outputName = outputName,
                        inputInfo = inputInfo,
                        isNhwc = isNhwc,
                        inputCh = inputCh,
                        fixedInW = fixedInW,
                        fixedInH = fixedInH,
                        tilePixels = pixels,
                        tileW = tile.srcW,
                        tileH = tile.srcH,
                        expectedScale = actualScale,
                        preserveAlpha = preserveAlpha,
                        rangeState = rangeState
                    )
                    accumulator.accumulateTile(tile, actualScale, tileOut.argbPixels)
                    val pct = (i + 1).toFloat() / tiles.size.toFloat()
                    onProgress(pct, "Tile ${i + 1}/${tiles.size}", epLabel)
                }

                accumulator.finish()
                destRaster
            } catch (t: Throwable) {
                destRaster.close()
                throw t
            }
        }
    }

    private data class TileInferenceResult(
        val argbPixels: IntArray,
        val detectedScale: Int
    )

    private class PassOutputRangeState(
        @Volatile var is255Range: Boolean? = null
    )

    private fun maxRgbChannelInPixels(pixels: IntArray): Int {
        var maxCh = 0
        val step = max(1, pixels.size / 1024)
        var i = 0
        while (i < pixels.size) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            if (r > maxCh) maxCh = r
            if (g > maxCh) maxCh = g
            if (b > maxCh) maxCh = b
            i += step
        }
        return maxCh
    }

    private fun runTileInference(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        outputName: String,
        inputInfo: TensorInfo?,
        isNhwc: Boolean,
        inputCh: Int,
        fixedInW: Int?,
        fixedInH: Int?,
        tilePixels: IntArray,
        tileW: Int,
        tileH: Int,
        expectedScale: Int,
        preserveAlpha: Boolean,
        rangeState: PassOutputRangeState? = null
    ): TileInferenceResult {
        var minA = 255
        var maxA = 0
        if (preserveAlpha) {
            for (px in tilePixels) {
                val a = (px ushr 24) and 0xFF
                if (a < minA) minA = a
                if (a > maxA) maxA = a
            }
        }

        val hasMixedAlpha = preserveAlpha && minA < 255 && maxA > 0
        val rgbSourcePixels = if (hasMixedAlpha) {
            LocalAiMathAndTiling.bleedForegroundColorsIntoTransparent(
                argbPixels = tilePixels,
                width = tileW,
                height = tileH,
                iterations = 12
            ).first
        } else {
            tilePixels
        }

        val padW = fixedInW ?: ((tileW + 7) / 8 * 8).coerceAtLeast(16)
        val padH = fixedInH ?: ((tileH + 7) / 8 * 8).coerceAtLeast(16)

        val srcMaxChannel = maxRgbChannelInPixels(rgbSourcePixels)
        val (rgbOut, detectedScale) = runRgbArrayThroughOnnx(
            env = env,
            session = session,
            inputName = inputName,
            outputName = outputName,
            inputInfo = inputInfo,
            isNhwc = isNhwc,
            inputCh = inputCh,
            srcPixels = rgbSourcePixels,
            srcW = tileW,
            srcH = tileH,
            padW = padW,
            padH = padH,
            fallbackScale = expectedScale,
            rangeState = rangeState,
            srcMaxChannel = srcMaxChannel
        )

        if (preserveAlpha) {
            val outLen = rgbOut.size
            when {
                maxA == 0 -> {
                    for (idx in 0 until outLen) {
                        rgbOut[idx] = rgbOut[idx] and 0x00FFFFFF
                    }
                }
                minA == 255 -> {
                    for (idx in 0 until outLen) {
                        rgbOut[idx] = (0xFF shl 24) or (rgbOut[idx] and 0x00FFFFFF)
                    }
                }
                else -> {
                    val alphaAsGray = IntArray(tilePixels.size)
                    for (idx in tilePixels.indices) {
                        val a = (tilePixels[idx] ushr 24) and 0xFF
                        alphaAsGray[idx] = (0xFF shl 24) or (a shl 16) or (a shl 8) or a
                    }
                    val (alphaOutPixels, _) = runRgbArrayThroughOnnx(
                        env = env,
                        session = session,
                        inputName = inputName,
                        outputName = outputName,
                        inputInfo = inputInfo,
                        isNhwc = isNhwc,
                        inputCh = inputCh,
                        srcPixels = alphaAsGray,
                        srcW = tileW,
                        srcH = tileH,
                        padW = padW,
                        padH = padH,
                        fallbackScale = detectedScale
                    )
                    for (idx in 0 until outLen) {
                        val p = alphaOutPixels[idx]
                        val a = (((p ushr 16) and 0xFF) + ((p ushr 8) and 0xFF) + (p and 0xFF)) / 3
                        rgbOut[idx] = (a.coerceIn(0, 255) shl 24) or (rgbOut[idx] and 0x00FFFFFF)
                    }
                }
            }
        }

        return TileInferenceResult(argbPixels = rgbOut, detectedScale = detectedScale)
    }

    private fun runRgbArrayThroughOnnx(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        outputName: String,
        inputInfo: TensorInfo?,
        isNhwc: Boolean,
        inputCh: Int,
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        padW: Int,
        padH: Int,
        fallbackScale: Int,
        rangeState: PassOutputRangeState? = null,
        srcMaxChannel: Int = 255
    ): Pair<IntArray, Int> {
        val planeSize = padW * padH
        val floatInput = FloatArray(planeSize * inputCh)

        for (y in 0 until padH) {
            val sy = min(y, srcH - 1)
            val rowOff = sy * srcW
            for (x in 0 until padW) {
                val sx = min(x, srcW - 1)
                val px = srcPixels[rowOff + sx]
                val r = ((px ushr 16) and 0xFF) / 255f
                val g = ((px ushr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                if (isNhwc) {
                    val base = (y * padW + x) * inputCh
                    if (inputCh == 1) {
                        floatInput[base] = 0.299f * r + 0.587f * g + 0.114f * b
                    } else {
                        floatInput[base] = r
                        floatInput[base + 1] = g
                        floatInput[base + 2] = b
                    }
                } else {
                    val pixIdx = y * padW + x
                    if (inputCh == 1) {
                        floatInput[pixIdx] = 0.299f * r + 0.587f * g + 0.114f * b
                    } else {
                        floatInput[pixIdx] = r
                        floatInput[planeSize + pixIdx] = g
                        floatInput[2 * planeSize + pixIdx] = b
                    }
                }
            }
        }

        val shape = if (isNhwc) {
            longArrayOf(1L, padH.toLong(), padW.toLong(), inputCh.toLong())
        } else {
            longArrayOf(1L, inputCh.toLong(), padH.toLong(), padW.toLong())
        }

        val inTensor = when (inputInfo?.type) {
            OnnxJavaType.FLOAT16 -> {
                val buf = ByteBuffer.allocateDirect(floatInput.size * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                for (v in floatInput) buf.put(LocalAiMathAndTiling.floatToHalf(v))
                buf.rewind()
                OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.FLOAT16)
            }
            else -> OnnxTensor.createTensor(env, FloatBuffer.wrap(floatInput), shape)
        }

        return inTensor.use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                extractOutputTilePixels(
                    outTensor = outTensor,
                    padW = padW,
                    padH = padH,
                    validSrcW = srcW,
                    validSrcH = srcH,
                    fallbackScale = fallbackScale,
                    defaultNhwc = isNhwc,
                    rangeState = rangeState,
                    srcMaxChannel = srcMaxChannel
                )
            }
        }
    }

    private fun extractOutputTilePixels(
        outTensor: OnnxTensor,
        padW: Int,
        padH: Int,
        validSrcW: Int,
        validSrcH: Int,
        fallbackScale: Int,
        defaultNhwc: Boolean,
        rangeState: PassOutputRangeState? = null,
        srcMaxChannel: Int = 255
    ): Pair<IntArray, Int> {
        val info = outTensor.info as? TensorInfo
        val outShape = info?.shape ?: longArrayOf()
        val isNhwc = when {
            outShape.size == 4 && outShape[3] in 1L..4L && outShape[1] !in 1L..4L -> true
            outShape.size == 4 && outShape[1] in 1L..4L && outShape[3] !in 1L..4L -> false
            else -> defaultNhwc
        }

        val outH = outShape.getOrNull(if (isNhwc) 1 else 2)?.toInt()?.takeIf { it > 0 }
            ?: (padH * fallbackScale)
        val outW = outShape.getOrNull(if (isNhwc) 2 else 3)?.toInt()?.takeIf { it > 0 }
            ?: (padW * fallbackScale)
        val outCh = outShape.getOrNull(if (isNhwc) 3 else 1)?.toInt()?.coerceIn(1, 4) ?: 3
        val scale = if (padH > 0) (outH.toFloat() / padH.toFloat()).roundToInt().coerceIn(1, 4) else fallbackScale

        val floats = readTensorAsFloats(outTensor, info)
        var maxSample = 0f
        val sampleStep = max(1, floats.size / 1024)
        var si = 0
        while (si < floats.size) {
            val v = floats[si]
            if (v.isFinite() && v > maxSample) maxSample = v
            si += sampleStep
        }
        val locked = rangeState?.is255Range
        val is255Range = if (locked != null) {
            if (maxSample > 4.0f && !locked) {
                rangeState.is255Range = true
                true
            } else {
                locked
            }
        } else {
            when {
                maxSample > 4.0f -> {
                    rangeState?.is255Range = true
                    true
                }
                srcMaxChannel > 16 -> {
                    rangeState?.is255Range = false
                    false
                }
                else -> false
            }
        }

        val validOutW = validSrcW * scale
        val validOutH = validSrcH * scale
        val outPlane = outW * outH
        val resultPixels = IntArray(validOutW * validOutH)

        for (y in 0 until validOutH) {
            val safeY = min(y, outH - 1)
            for (x in 0 until validOutW) {
                val safeX = min(x, outW - 1)
                val rF: Float
                val gF: Float
                val bF: Float
                val aF: Float
                if (isNhwc) {
                    val base = (safeY * outW + safeX) * outCh
                    if (outCh == 1) {
                        val v = floats.getOrElse(base) { 0f }
                        rF = v; gF = v; bF = v; aF = if (is255Range) 255f else 1f
                    } else {
                        rF = floats.getOrElse(base) { 0f }
                        gF = floats.getOrElse(base + 1) { rF }
                        bF = floats.getOrElse(base + 2) { gF }
                        aF = if (outCh >= 4) floats.getOrElse(base + 3) { 1f } else if (is255Range) 255f else 1f
                    }
                } else {
                    val pixIdx = safeY * outW + safeX
                    if (outCh == 1) {
                        val v = floats.getOrElse(pixIdx) { 0f }
                        rF = v; gF = v; bF = v; aF = if (is255Range) 255f else 1f
                    } else {
                        rF = floats.getOrElse(pixIdx) { 0f }
                        gF = floats.getOrElse(outPlane + pixIdx) { rF }
                        bF = floats.getOrElse(2 * outPlane + pixIdx) { gF }
                        aF = if (outCh >= 4) floats.getOrElse(3 * outPlane + pixIdx) { 1f } else if (is255Range) 255f else 1f
                    }
                }

                val mult = if (is255Range) 1f else 255f
                val r = (rF * mult).roundToInt().coerceIn(0, 255)
                val g = (gF * mult).roundToInt().coerceIn(0, 255)
                val b = (bF * mult).roundToInt().coerceIn(0, 255)
                val a = (aF * mult).roundToInt().coerceIn(0, 255)
                resultPixels[y * validOutW + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return resultPixels to scale
    }

    private fun readTensorAsFloats(tensor: OnnxTensor, info: TensorInfo?): FloatArray {
        return when (info?.type) {
            OnnxJavaType.FLOAT16 -> {
                val sb = tensor.shortBuffer
                val count = sb.remaining()
                val out = FloatArray(count)
                for (i in 0 until count) {
                    out[i] = LocalAiMathAndTiling.halfToFloat(sb.get().toInt() and 0xFFFF)
                }
                out
            }
            else -> {
                val fb = tensor.floatBuffer
                val out = FloatArray(fb.remaining())
                fb.get(out)
                out
            }
        }
    }

    private suspend fun runRemoteSuperResPasses(
        initialRaster: PixelRaster,
        passScales: List<Int>,
        config: EnhancerJobConfig,
        preserveAlpha: Boolean,
        sourceUri: Uri,
        scratchDir: File,
        engineNotes: MutableList<String>,
        onProgress: (Float, String) -> Unit
    ): PixelRaster {
        val client = ioPaintApiClient
            ?: throw IllegalStateException("Remote GPU Offload client is unavailable.")
        var current = initialRaster
        val sourcePathOrUri = sourceUri.toString()

        for ((passIdx, passScale) in passScales.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (max(current.width, current.height) > 4096) {
                throw IllegalStateException(
                    "Image (${current.width}×${current.height}) exceeds 2-Tier Remote GPU 4,096px input limit; switch to On-Device ONNX."
                )
            }
            onProgress(
                passIdx.toFloat() / passScales.size.coerceAtLeast(1),
                "Offloading ${passScale}× pass to 2-Tier Remote GPU…"
            )
            val srcBitmap = (current as? InMemoryPixelRaster)?.toBitmap()
                ?: LargeRasterExporter.createSafePreviewBitmap(current, maxEdgePx = 4096)

            val response = try {
                client.runPluginGenImage(
                    pluginName = IOPaintPluginKind.REALESRGAN.defaultApiName,
                    sourceBitmap = srcBitmap,
                    scale = passScale.toFloat(),
                    sourcePathOrUri = sourcePathOrUri,
                    isBatch = true
                )
            } finally {
                if (!srcBitmap.isRecycled) srcBitmap.recycle()
            }

            val decoded = BitmapFactory.decodeByteArray(response.imageBytes, 0, response.imageBytes.size)
                ?: throw IOException("Remote GPU returned unreadable image payload.")
            try {
                val expectedW = current.width * passScale
                val expectedH = current.height * passScale
                val nextRaster = PixelRasterFactory.create(
                    width = decoded.width.coerceAtLeast(expectedW),
                    height = decoded.height.coerceAtLeast(expectedH),
                    scratchDir = scratchDir,
                    prefix = "remote_sr_${passIdx}"
                )
                val rowBuf = IntArray(decoded.width)
                for (y in 0 until decoded.height) {
                    decoded.getPixels(rowBuf, 0, decoded.width, 0, y, decoded.width, 1)
                    if (!preserveAlpha) {
                        for (x in rowBuf.indices) {
                            rowBuf[x] = (0xFF shl 24) or (rowBuf[x] and 0x00FFFFFF)
                        }
                    }
                    nextRaster.writeRow(y, rowBuf)
                }
                engineNotes += "Remote GPU ${passScale}×"
                current.close()
                current = nextRaster
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        }
        return current
    }

    private suspend fun tryRemoteFacePlugin(
        raster: PixelRaster,
        sourceUri: Uri,
        scratchDir: File
    ): PixelRaster? {
        val client = ioPaintApiClient ?: return null
        val srcBitmap = LargeRasterExporter.createSafePreviewBitmap(raster, maxEdgePx = 4096)
        val resp = try {
            client.runPluginGenImage(
                pluginName = IOPaintPluginKind.GFPGAN.defaultApiName,
                sourceBitmap = srcBitmap,
                scale = 1.0f,
                sourcePathOrUri = sourceUri.toString(),
                isBatch = false
            )
        } finally {
            if (!srcBitmap.isRecycled) srcBitmap.recycle()
        }
        val decoded = BitmapFactory.decodeByteArray(resp.imageBytes, 0, resp.imageBytes.size) ?: return null
        return try {
            val out = PixelRasterFactory.create(decoded.width, decoded.height, scratchDir, "remote_gfpgan")
            val row = IntArray(decoded.width)
            for (y in 0 until decoded.height) {
                decoded.getPixels(row, 0, decoded.width, 0, y, decoded.width, 1)
                out.writeRow(y, row)
            }
            out
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private suspend fun applyBackgroundRemovalToRaster(
        raster: PixelRaster,
        sourceUri: Uri,
        config: EnhancerJobConfig
    ) {
        val cutout = localAiImageEngine.generateSubjectAlphaMask(
            photoUri = sourceUri,
            perJobOverrideModelId = config.bgRemovalModelOverrideId
        ).getOrThrow()

        val refinedMask = LocalAiMathAndTiling.refineAlphaMask(
            alpha = cutout.rawAlpha,
            width = cutout.maskWidth,
            height = cutout.maskHeight,
            expandShrinkPx = config.bgRemovalExpandPx,
            featherPx = config.bgRemovalFeatherPx
        )

        val w = raster.width
        val h = raster.height
        val maskW = cutout.maskWidth
        val maskH = cutout.maskHeight
        val rowBuf = IntArray(w)
        val solidBg = config.bgRemovalBackdropArgb
        val bgR = (solidBg ushr 16) and 0xFF
        val bgG = (solidBg ushr 8) and 0xFF
        val bgB = solidBg and 0xFF
        val flattenToBackdrop = config.bgRemovalSolidBackdrop || !config.outputFormat.supportsAlpha

        for (y in 0 until h) {
            raster.readRow(y, rowBuf)
            val sy = (y.toFloat() / (h - 1).coerceAtLeast(1).toFloat()) * (maskH - 1).coerceAtLeast(0)
            val y0 = floor(sy.toDouble()).toInt().coerceIn(0, maskH - 1)
            val y1 = min(y0 + 1, maskH - 1)
            val fy = sy - y0
            val rowOff0 = y0 * maskW
            val rowOff1 = y1 * maskW

            for (x in 0 until w) {
                val sx = (x.toFloat() / (w - 1).coerceAtLeast(1).toFloat()) * (maskW - 1).coerceAtLeast(0)
                val x0 = floor(sx.toDouble()).toInt().coerceIn(0, maskW - 1)
                val x1 = min(x0 + 1, maskW - 1)
                val fx = sx - x0

                val a00 = refinedMask[rowOff0 + x0]
                val a10 = refinedMask[rowOff0 + x1]
                val a01 = refinedMask[rowOff1 + x0]
                val a11 = refinedMask[rowOff1 + x1]
                val a0 = a00 + (a10 - a00) * fx
                val a1 = a01 + (a11 - a01) * fx
                val alphaFrac = (a0 + (a1 - a0) * fy).coerceIn(0f, 1f)

                val px = rowBuf[x]
                if (flattenToBackdrop) {
                    val inv = 1f - alphaFrac
                    val r = (((px ushr 16) and 0xFF) * alphaFrac + bgR * inv).roundToInt().coerceIn(0, 255)
                    val g = (((px ushr 8) and 0xFF) * alphaFrac + bgG * inv).roundToInt().coerceIn(0, 255)
                    val b = ((px and 0xFF) * alphaFrac + bgB * inv).roundToInt().coerceIn(0, 255)
                    rowBuf[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    val origA = ((px ushr 24) and 0xFF) / 255f
                    val finalA = (alphaFrac * origA * 255f).roundToInt().coerceIn(0, 255)
                    rowBuf[x] = (finalA shl 24) or (px and 0x00FFFFFF)
                }
            }
            raster.writeRow(y, rowBuf)
        }
    }

    private fun resolveEffectiveTileSize(config: EnhancerJobConfig, maxOutputEdgePx: Int): Int {
        config.tileSizeOption.tilePx?.let { return it }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRam = if (memInfo.totalMem > 0L) memInfo.totalMem else 4L * 1024L * 1024L * 1024L
        val runtime = Runtime.getRuntime()
        val availHeap = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(32L * 1024L * 1024L)
        return EnhancerResolutionCalculator.resolveAutoTileSize(
            totalDeviceRamBytes = totalRam,
            availableHeapBytes = availHeap,
            qualityTier = config.qualityTier,
            maxOutputEdgePx = maxOutputEdgePx
        )
    }

    internal data class SourceImageMeta(
        val orientedWidth: Int,
        val orientedHeight: Int,
        val exifOrientation: Int,
        val dateTakenMs: Long?,
        val iccProfileBytes: ByteArray?
    )

    private fun inspectSourceMetadata(uri: Uri): SourceImageMeta {
        val displayName = queryDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in com.danielsapps.suite1337.core.media.MediaFormatRegistry.RAW_EXTENSIONS) {
            val rawMeta = withStagedRawFile(uri, ext) { file ->
                com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder.inspectMetadata(file)
            }
            if (rawMeta != null && rawMeta.orientedWidth > 0 && rawMeta.orientedHeight > 0) {
                var dateTakenMs: Long? = null
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val exif = ExifInterface(stream)
                        dateTakenMs = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::parseExifTimestamp)
                            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)?.let(::parseExifTimestamp)
                    }
                }
                return SourceImageMeta(
                    orientedWidth = rawMeta.orientedWidth,
                    orientedHeight = rawMeta.orientedHeight,
                    exifOrientation = ExifInterface.ORIENTATION_NORMAL, // LibRaw applies flip internally
                    dateTakenMs = dateTakenMs,
                    iccProfileBytes = null
                )
            }
        }

        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
        val rawW = opts.outWidth.coerceAtLeast(1)
        val rawH = opts.outHeight.coerceAtLeast(1)

        var orientation = ExifInterface.ORIENTATION_NORMAL
        var dateTakenMs: Long? = null
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
                dateTakenMs = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::parseExifTimestamp)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)?.let(::parseExifTimestamp)
            }
        }

        val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

        val orientedW = if (swapped) rawH else rawW
        val orientedH = if (swapped) rawW else rawH

        val icc = runCatching {
            val fileSize = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            if (fileSize in 1L..24L * 1024L * 1024L || fileSize < 0L) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val cap = 16 * 1024 * 1024
                    val bytes = com.danielsapps.suite1337.core.storage.BoundedStreams.readPrefix(stream, cap)
                    ExtendedExifMetadataCodec.extractIccProfileBytes(bytes)
                }
            } else {
                null
            }
        }.getOrNull()

        return SourceImageMeta(
            orientedWidth = orientedW,
            orientedHeight = orientedH,
            exifOrientation = orientation,
            dateTakenMs = dateTakenMs,
            iccProfileBytes = icc
        )
    }

    private fun <T> withStagedRawFile(uri: Uri, ext: String, block: (File) -> T?): T? {
        val localFile = uri.takeIf { it.scheme == "file" && !it.path.isNullOrBlank() }?.let { File(it.path!!) }
        var tempFile: File? = null
        return try {
            val file = localFile?.takeIf { it.isFile } ?: run {
                val f = File.createTempFile("ai_raw_", ".${ext.ifBlank { "dng" }}", context.cacheDir)
                tempFile = f
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    f.outputStream().use { out -> inp.copyTo(out) }
                } ?: return null
                f
            }
            block(file)
        } catch (_: Throwable) {
            null
        } finally {
            tempFile?.delete()
        }
    }

    private fun decodeUriToPixelRaster(
        uri: Uri,
        exifOrientation: Int,
        scratchDir: File
    ): PixelRaster {
        val displayName = queryDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in com.danielsapps.suite1337.core.media.MediaFormatRegistry.RAW_EXTENSIONS) {
            val rawBmp = withStagedRawFile(uri, ext) { file ->
                com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder.decodeDevelopedArgbBitmap(
                    rawFile = file,
                    maxDimensionPx = EnhancerResolutionCalculator.STREAMED_PIPELINE_THRESHOLD_PX,
                    isPreview = false
                )
            }
            if (rawBmp != null) {
                return try {
                    val raster = PixelRasterFactory.create(
                        width = rawBmp.width,
                        height = rawBmp.height,
                        scratchDir = scratchDir,
                        prefix = "src_raw16"
                    )
                    val row = IntArray(rawBmp.width)
                    for (y in 0 until rawBmp.height) {
                        rawBmp.getPixels(row, 0, rawBmp.width, 0, y, rawBmp.width, 1)
                        raster.writeRow(y, row)
                    }
                    raster
                } finally {
                    if (!rawBmp.isRecycled) rawBmp.recycle()
                }
            }
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val rawW = boundsOpts.outWidth.coerceAtLeast(1)
        val rawH = boundsOpts.outHeight.coerceAtLeast(1)
        val canDirectDecode = max(rawW, rawH) <= EnhancerResolutionCalculator.STREAMED_PIPELINE_THRESHOLD_PX &&
            rawW.toLong() * rawH.toLong() <= 32_000_000L

        if (canDirectDecode) {
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = false
                }
                val rawBmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
                if (rawBmp != null) {
                    val orientedBmp = applyExifTransformBitmap(rawBmp, exifOrientation)
                    if (orientedBmp !== rawBmp) rawBmp.recycle()
                    return try {
                        val raster = PixelRasterFactory.create(
                            width = orientedBmp.width,
                            height = orientedBmp.height,
                            scratchDir = scratchDir,
                            prefix = "src_in"
                        )
                        val row = IntArray(orientedBmp.width)
                        for (y in 0 until orientedBmp.height) {
                            orientedBmp.getPixels(row, 0, orientedBmp.width, 0, y, orientedBmp.width, 1)
                            raster.writeRow(y, row)
                        }
                        raster
                    } finally {
                        if (!orientedBmp.isRecycled) orientedBmp.recycle()
                    }
                }
            } catch (_: OutOfMemoryError) {
                // Fall back to streamed BitmapRegionDecoder below
            }
        }

        return decodeHugeUriViaRegionDecoder(uri, rawW, rawH, exifOrientation, scratchDir)
    }

    @Suppress("DEPRECATION")
    private fun decodeHugeUriViaRegionDecoder(
        uri: Uri,
        rawW: Int,
        rawH: Int,
        exifOrientation: Int,
        scratchDir: File
    ): PixelRaster {
        val swapped = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
        val dstW = if (swapped) rawH else rawW
        val dstH = if (swapped) rawW else rawH
        val dstRaster = PixelRasterFactory.create(dstW, dstH, scratchDir, "src_streamed")

        val decoder = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapRegionDecoder.newInstance(stream, false)
            }
        }.getOrNull()

        if (decoder != null) {
            try {
                val stripH = 512
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rowBuf = IntArray(rawW)
                var yStart = 0
                while (yStart < rawH) {
                    val yEnd = min(yStart + stripH, rawH)
                    val stripBmp = decoder.decodeRegion(Rect(0, yStart, rawW, yEnd), opts)
                    if (stripBmp != null) {
                        try {
                            if (exifOrientation == ExifInterface.ORIENTATION_NORMAL ||
                                exifOrientation == ExifInterface.ORIENTATION_UNDEFINED
                            ) {
                                for (sy in 0 until stripBmp.height) {
                                    stripBmp.getPixels(rowBuf, 0, rawW, 0, sy, rawW, 1)
                                    dstRaster.writeRow(yStart + sy, rowBuf)
                                }
                            } else {
                                writeTransformedStripToRaster(
                                    stripBmp = stripBmp,
                                    srcStartY = yStart,
                                    rawW = rawW,
                                    rawH = rawH,
                                    orientation = exifOrientation,
                                    dstRaster = dstRaster
                                )
                            }
                        } finally {
                            if (!stripBmp.isRecycled) stripBmp.recycle()
                        }
                    }
                    yStart = yEnd
                }
                return dstRaster
            } catch (t: Throwable) {
                dstRaster.close()
                throw t
            } finally {
                decoder.recycle()
            }
        }

        // Last-resort subsampled decode if container does not support BitmapRegionDecoder
        dstRaster.close()
        var inSample = 1
        while ((rawW / inSample) * (rawH / inSample) > 24_000_000) {
            inSample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = context.contentResolver.openInputStream(uri)?.use { s ->
            BitmapFactory.decodeStream(s, null, opts)
        } ?: throw IOException("Unable to decode image URI: $uri")
        val oriented = applyExifTransformBitmap(bmp, exifOrientation)
        if (oriented !== bmp) bmp.recycle()
        return try {
            val fallbackRaster = PixelRasterFactory.create(oriented.width, oriented.height, scratchDir, "src_fallback")
            val row = IntArray(oriented.width)
            for (y in 0 until oriented.height) {
                oriented.getPixels(row, 0, oriented.width, 0, y, oriented.width, 1)
                fallbackRaster.writeRow(y, row)
            }
            fallbackRaster
        } finally {
            if (!oriented.isRecycled) oriented.recycle()
        }
    }

    private fun writeTransformedStripToRaster(
        stripBmp: Bitmap,
        srcStartY: Int,
        rawW: Int,
        rawH: Int,
        orientation: Int,
        dstRaster: PixelRaster
    ) {
        val matrix = orientationMatrix(orientation)
        val transformed = Bitmap.createBitmap(stripBmp, 0, 0, stripBmp.width, stripBmp.height, matrix, false)
        try {
            val tW = transformed.width
            val tH = transformed.height
            val stripH = stripBmp.height
            val buf = IntArray(tW)
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
                ExifInterface.ORIENTATION_FLIP_VERTICAL,
                ExifInterface.ORIENTATION_ROTATE_180 -> {
                    val dstTop = if (orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL) {
                        srcStartY
                    } else {
                        rawH - (srcStartY + stripH)
                    }
                    for (ty in 0 until tH) {
                        transformed.getPixels(buf, 0, tW, 0, ty, tW, 1)
                        dstRaster.writeRow(dstTop + ty, buf)
                    }
                }
                else -> {
                    // For 90/270-degree orientations, write transformed columns into corresponding destination X range
                    val dstXStart = when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90,
                        ExifInterface.ORIENTATION_TRANSVERSE -> rawH - (srcStartY + stripH)
                        else -> srcStartY
                    }
                    val writeW = min(tW, dstRaster.width - dstXStart)
                    val writeH = min(tH, dstRaster.height)
                    if (writeW > 0 && writeH > 0) {
                        val fullCol = IntArray(tW * tH)
                        transformed.getPixels(fullCol, 0, tW, 0, 0, tW, tH)
                        val regionPixels = if (writeW == tW && writeH == tH) {
                            fullCol
                        } else {
                            IntArray(writeW * writeH).also { clipped ->
                                for (dy in 0 until writeH) {
                                    System.arraycopy(fullCol, dy * tW, clipped, dy * writeW, writeW)
                                }
                            }
                        }
                        dstRaster.writeRegion(dstXStart, 0, writeW, writeH, regionPixels)
                    }
                }
            }
        } finally {
            if (transformed !== stripBmp && !transformed.isRecycled) transformed.recycle()
        }
    }

    private fun applyExifTransformBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return bitmap
        }
        val matrix = orientationMatrix(orientation)
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }

    private fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                postRotate(180f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
        }
    }

    private fun scanRasterHasTransparency(raster: PixelRaster): Boolean {
        val w = raster.width
        val h = raster.height
        val row = IntArray(w)
        val stepY = if (h > 2048) 2 else 1
        val stepX = if (w > 2048) 2 else 1
        var y = 0
        while (y < h) {
            raster.readRow(y, row)
            var x = 0
            while (x < w) {
                if (((row[x] ushr 24) and 0xFF) < 252) {
                    return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    private fun compositeRasterOverSolidColor(raster: PixelRaster, bgArgb: Int) {
        val w = raster.width
        val h = raster.height
        val row = IntArray(w)
        val bgR = (bgArgb ushr 16) and 0xFF
        val bgG = (bgArgb ushr 8) and 0xFF
        val bgB = bgArgb and 0xFF

        for (y in 0 until h) {
            raster.readRow(y, row)
            for (x in 0 until w) {
                val px = row[x]
                val a = (px ushr 24) and 0xFF
                if (a == 255) continue
                if (a == 0) {
                    row[x] = (0xFF shl 24) or (bgR shl 16) or (bgG shl 8) or bgB
                } else {
                    val alpha = a / 255f
                    val inv = 1f - alpha
                    val r = (((px ushr 16) and 0xFF) * alpha + bgR * inv).roundToInt().coerceIn(0, 255)
                    val g = (((px ushr 8) and 0xFF) * alpha + bgG * inv).roundToInt().coerceIn(0, 255)
                    val b = ((px and 0xFF) * alpha + bgB * inv).roundToInt().coerceIn(0, 255)
                    row[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            raster.writeRow(y, row)
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "image.png" } ?: "image.png"
    }

    private fun parseExifTimestamp(raw: String): Long? {
        return runCatching {
            val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }
            fmt.parse(raw.trim())?.time
        }.getOrNull()
    }

    private fun buildToolSlug(config: EnhancerJobConfig): String = buildList {
        if (config.enableSuperRes) add("enhance")
        if (config.enableBwColorize) add("colorize")
        if (config.enablePortraitEnhance) add("portrait")
        if (config.enableBgRemoval) add("cutout")
    }.joinToString("_").ifBlank { "enhancer" }
}
