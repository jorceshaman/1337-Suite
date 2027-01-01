package com.danielsapps.suite1337.core.studio.portrait

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.core.ai.enhancer.InMemoryPixelRaster
import com.danielsapps.suite1337.core.ai.enhancer.PortraitFaceEnhancer
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.roundToInt

data class PortraitAnalysisBundle(
    val sourceBitmap: Bitmap,
    val displayName: String,
    val width: Int,
    val height: Int,
    val depthMap: FloatArray,
    val surfaceNormals: FloatArray,
    val subjectMask: FloatArray,
    val faces: List<DetectedFace5>,
    val depthModelId: String,
    val matteModelId: String,
    val faceModelId: String,
    val hasDepthV2: Boolean,
    val hasModnetMatte: Boolean,
    val hasYuNet: Boolean,
    val hasGfpgan: Boolean
)

/**
 * Orchestrates photo decoding via [UniversalPhotoStreamResolver], sequential ONNX portrait
 * analysis (`depth-anything-v2-small`, `modnet-portrait-matting`/`birefnet-lite`/`u2netp`,
 * `yunet-face-landmarks`), cached `GFPGAN v1.4` restoration, interactive rendering, and
 * non-destructive export via [ExportDestinationManager] + [UnifiedEditConversionRegistry].
 */
class PortraitStudioPipeline(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val maskingAndDepthRunner: LocalAiMaskingAndDepthRunner,
    private val faceDetector: YuNetFaceLandmarkDetector,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val mountRegistry: MountRegistry?,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val transcoder: ImageFormatTranscoder?,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    val parallaxExporter = ParallaxClipExporter(
        context = context,
        localAiImageEngine = localAiImageEngine,
        exportDestinationManager = exportDestinationManager,
        editConversionRegistry = editConversionRegistry
    )

    suspend fun loadAndAnalyze(
        uri: Uri,
        maxSidePx: Int = 1080
    ): PortraitAnalysisBundle = withContext(Dispatchers.Default) {
        val source = UniversalPhotoStreamResolver.resolveSource(
            uriString = uri.toString(),
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
        val decoded = UniversalPhotoStreamResolver.decodePhoto(
            context = context,
            source = source,
            maxSidePx = maxSidePx,
            fullRes = false,
            mountRegistry = mountRegistry,
            transcoder = transcoder
        ) ?: throw IllegalStateException("Unable to decode selected portrait photo.")
        val bmp = decoded.bitmap ?: throw IllegalStateException("Photo bitmap unavailable.")
        val w = bmp.width
        val h = bmp.height

        // Sequential ONNX calls through OnnxSessionLeaseManager
        val subjectOut = runCatching {
            maskingAndDepthRunner.segmentSubjectFromBitmap(bmp, preferPortraitMatting = true)
        }.getOrNull()

        val refinedSubject = if (subjectOut != null) {
            val baseResampled = LocalAiMaskingAndDepthRunner.resampleMaskBilinear(
                subjectOut.alphaMask, subjectOut.width, subjectOut.height, w, h
            )
            runCatching {
                maskingAndDepthRunner.refineAlphaWithModnetHairMatting(bmp, baseResampled, w, h, featherPx = 2)
            }.getOrDefault(baseResampled)
        } else {
            buildCenterEllipticalFallbackMask(w, h)
        }

        val depthOut = runCatching { maskingAndDepthRunner.estimateDepthMapFromBitmap(bmp) }.getOrNull()
        val depthMap = if (depthOut != null) {
            LocalAiMaskingAndDepthRunner.resampleMaskBilinear(depthOut.depthMask, depthOut.width, depthOut.height, w, h)
        } else {
            buildAlphaGuidedPseudoDepth(refinedSubject, w, h)
        }

        val normals = DepthRelightAndBokehMath.deriveSurfaceNormals(depthMap, w, h, normalStrength = 2.8f)
        val faceRes = faceDetector.detectFaces(bmp, scoreThreshold = 0.55f, maxFaces = 12)
        val hasGfpgan = runCatching {
            modelRepository.resolveModelForCapability(
                LocalAiCapability.FACE_RESTORATION,
                perJobOverrideModelId = "gfpgan-v1.4"
            )?.spec?.id == "gfpgan-v1.4"
        }.getOrDefault(false)

        PortraitAnalysisBundle(
            sourceBitmap = bmp,
            displayName = source.displayName,
            width = w,
            height = h,
            depthMap = depthMap,
            surfaceNormals = normals,
            subjectMask = refinedSubject,
            faces = faceRes.faces,
            depthModelId = depthOut?.modelId ?: "alpha_pseudo_depth",
            matteModelId = subjectOut?.modelId ?: "center_fallback",
            faceModelId = faceRes.modelId,
            hasDepthV2 = depthOut != null,
            hasModnetMatte = subjectOut?.modelId == "modnet-portrait-matting",
            hasYuNet = faceRes.usedYuNetOnnx,
            hasGfpgan = hasGfpgan
        )
    }

    suspend fun generateGfpganCache(sourceBitmap: Bitmap): IntArray? = withContext(Dispatchers.Default) {
        val resolved = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.FACE_RESTORATION,
                perJobOverrideModelId = "gfpgan-v1.4"
            )
        }.getOrNull()?.takeIf { it.spec.id == "gfpgan-v1.4" && it.primaryFile.isFile } ?: return@withContext null

        val raster = InMemoryPixelRaster.fromBitmap(sourceBitmap)
        val restoredCount = PortraitFaceEnhancer.enhanceFacesOnRaster(
            raster = raster,
            resolvedModel = resolved,
            sessionPool = sessionPool,
            blendStrength = 1.0f
        )
        if (restoredCount > 0) raster.pixels else null
    }

    /**
     * Pure CPU render pipeline: Retouch -> GFPGAN blend -> 3D Relighting -> Optical Depth Bokeh.
     */
    fun renderFrame(
        basePixels: IntArray,
        bundle: PortraitAnalysisBundle,
        editState: PortraitEditState,
        gfpganPixels: IntArray?
    ): IntArray {
        var cur = basePixels.copyOf()
        val w = bundle.width
        val h = bundle.height

        if (editState.retouch.hasPixelEdits) {
            cur = FrequencySeparationRetouchMath.applyPortraitRetouch(cur, w, h, bundle.faces, editState.retouch)
        }
        val gfpBlend = editState.retouch.gfpganBlend.coerceIn(0f, 1f)
        if (gfpganPixels != null && gfpganPixels.size >= cur.size && gfpBlend > 0.005f) {
            val inv = 1f - gfpBlend
            for (i in cur.indices) {
                val b = cur[i]; val g = gfpganPixels[i]
                val a = b and 0xFF000000.toInt()
                val rr = (((b ushr 16) and 0xFF) * inv + ((g ushr 16) and 0xFF) * gfpBlend).roundToInt().coerceIn(0, 255)
                val gg = (((b ushr 8) and 0xFF) * inv + ((g ushr 8) and 0xFF) * gfpBlend).roundToInt().coerceIn(0, 255)
                val bb = ((b and 0xFF) * inv + (g and 0xFF) * gfpBlend).roundToInt().coerceIn(0, 255)
                cur[i] = a or (rr shl 16) or (gg shl 8) or bb
            }
        }
        if (editState.lights.isNotEmpty() || editState.ambientFill < 0.999f || editState.backgroundDim > 0.001f) {
            cur = DepthRelightAndBokehMath.apply3DRelighting(
                pixels = cur, width = w, height = h,
                depth = bundle.depthMap, normals = bundle.surfaceNormals,
                subjectMask = bundle.subjectMask, lights = editState.lights,
                ambientFill = editState.ambientFill, backgroundDim = editState.backgroundDim
            )
        }
        if (editState.bokeh.enabled) {
            cur = DepthRelightAndBokehMath.applyOpticalDepthBokeh(
                pixels = cur, width = w, height = h,
                depth = bundle.depthMap, subjectMask = bundle.subjectMask,
                params = editState.bokeh
            )
        }
        return cur
    }

    suspend fun exportPortraitPhoto(
        renderedBitmap: Bitmap,
        originalDisplayName: String
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "portrait_export_${UUID.randomUUID().toString().take(8)}"
        val title = "Portrait Export: $originalDisplayName"
        editConversionRegistry?.register(
            EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.RUNNING, percent = 25),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() {}
                override fun retry() {}
            }
        )
        val tmpFile = File.createTempFile("portrait_out_", ".jpg", context.cacheDir)
        try {
            FileOutputStream(tmpFile).use { out ->
                renderedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            val baseStem = originalDisplayName.substringBeforeLast('.').ifBlank { "portrait" }
            val uri = exportDestinationManager.exportFile(
                sourceFile = tmpFile,
                extension = "jpg",
                mimeType = "image/jpeg",
                filenameContext = ExportFilenameContext(originalName = originalDisplayName, tool = "portrait_studio"),
                useDirectDisplayName = "${baseStem}_portrait.jpg"
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, activePath = uri.toString(), state = EditConversionJobState.COMPLETED, percent = 100)
            )
            uri
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.FAILED, errorDetail = t.message)
            )
            throw t
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private fun buildCenterEllipticalFallbackMask(w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val cx = w * 0.5f; val cy = h * 0.44f
        val rx = w * 0.34f; val ry = h * 0.44f
        for (y in 0 until h) {
            for (x in 0 until w) {
                val d = hypot((x - cx) / rx, (y - cy) / ry)
                out[y * w + x] = (1f - (d - 0.55f) / 0.55f).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun buildAlphaGuidedPseudoDepth(subjectAlpha: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val vert = 0.25f * (y.toFloat() / (h - 1).coerceAtLeast(1))
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                out[i] = (0.15f + vert + subjectAlpha[i] * 0.60f).coerceIn(0f, 1f)
            }
        }
        return out
    }
}
