package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.Lut3dParser
import com.danielsapps.suite1337.core.studio.color.Lut3dProcessor
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.layers.LayerHarmonizationAndShadowEngine
import com.danielsapps.suite1337.core.studio.layers.LayerVisualEffectsRenderer
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Non-destructive off-screen multi-layer compositing engine supporting:
 * - Base Photo, Image/Cutout Overlays (with 1-tap harmonization & drop/contact shadows),
 *   Brush/Eraser/Mosaic/Blur Privacy, Rich Typography Text, Vector Shapes/Callouts,
 *   Adjustment Layers, and Layer Groups
 * - All 14 Blend Modes via API 29+ [BlendMode]
 * - Clipping Masks (`clipToBelow == true` masked against nearest non-clipped base layer's alpha)
 * - Per-layer Alpha Masks (feather, expand/contract, invert, MODNet hair matting)
 */
class LayerCompositor(
    private val transcoder: ImageFormatTranscoder,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val lutRepository: LutRepository? = null
) {
    suspend fun executeLayerComposite(
        job: MediaJob.LayerPhotoComposite,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 12,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_layer_decode)
            )
        )
        val project = LayerStudioProject.fromJson(job.projectJson)
        val meta = runCatching { inspector.inspect(job.basePhotoUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: "studio_edit"

        val composed = renderComposite(
            project = project,
            baseBitmapOverride = null,
            overlayBitmaps = emptyMap(),
            maxOutputDimensionPx = job.maxOutputDimensionPx.coerceIn(512, ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX),
            preserveGainmap = job.preserveGainmap
        )

        val scratch = storage.createScratchFile("layer_export", job.outputFormat.extension)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 78,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(R.string.photo_proc_encoding_format, job.outputFormat.label)
                )
            )
            transcoder.encodeBitmapToFile(composed, job.outputFormat, job.quality, scratch)
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = baseName,
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${composed.width}x${composed.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "layer_studio"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.NATIVE_IMAGE))
        } finally {
            if (!composed.isRecycled) composed.recycle()
            scratch.delete()
        }
    }

    /**
     * Composites all visible layers of [project] onto a fresh `ARGB_8888` [Bitmap].
     */
    suspend fun renderComposite(
        project: LayerStudioProject,
        baseBitmapOverride: Bitmap? = null,
        overlayBitmaps: Map<String, Bitmap> = emptyMap(),
        embeddedMasks: Map<String, ByteArray> = emptyMap(),
        embeddedFonts: Map<String, File> = emptyMap(),
        maxOutputDimensionPx: Int = 1280,
        preserveGainmap: Boolean = false
    ): Bitmap = withContext(Dispatchers.IO) {
        val baseSource = baseBitmapOverride ?: if (project.basePhotoUri.isNotBlank()) {
            runCatching { transcoder.decodeBitmap(Uri.parse(project.basePhotoUri), maxOutputDimensionPx) }.getOrNull()
        } else null
        val ownsBaseSource = baseBitmapOverride == null && baseSource != null
        val tempBitmaps = mutableListOf<Bitmap>()

        try {
            val outW = (baseSource?.width ?: project.canvasWidth.takeIf { it > 0 } ?: 1080).coerceAtLeast(1)
            val outH = (baseSource?.height ?: project.canvasHeight.takeIf { it > 0 } ?: 1080).coerceAtLeast(1)
            val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val groups = project.layers.filterIsInstance<StudioLayer.LayerGroup>().associateBy { it.id }

            // Track last non-clipped base layer raster for clipping masks
            var lastBaseMaskBitmap: Bitmap? = null

            for (layer in project.layers) {
                if (layer is StudioLayer.LayerGroup) continue
                val group = layer.parentGroupId?.let { groups[it] }
                if (!layer.visible || group?.visible == false) continue
                val effectiveOpacity = (layer.opacity * (group?.opacity ?: 1f)).coerceIn(0f, 1f)
                if (effectiveOpacity <= 0.005f) continue
                val alphaInt = (effectiveOpacity * 255f).roundToInt()

                if (layer is StudioLayer.AdjustmentLayer) {
                    applyAdjustmentLayerInPlace(output, layer, alphaInt, embeddedMasks)
                    continue
                }

                // Render individual layer onto an isolated bitmap so clipping & alpha masks compose cleanly
                val layerBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val layerCanvas = Canvas(layerBmp)
                try {
                    when (layer) {
                        is StudioLayer.BasePhoto -> {
                            val src = baseSource ?: overlayBitmaps[layer.photoUri] ?: overlayBitmaps[layer.embeddedAssetPath.orEmpty()]
                            if (src != null && !src.isRecycled) {
                                val adjusted = applyBaseAdjustmentsAndLut(src, layer.adjustments, preserveGainmap)
                                try {
                                    layerCanvas.drawBitmap(adjusted, null, Rect(0, 0, outW, outH), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                } finally {
                                    if (adjusted !== src && !adjusted.isRecycled) adjusted.recycle()
                                }
                            }
                        }
                        is StudioLayer.ImageOverlay -> {
                            val ov = overlayBitmaps[layer.id]
                                ?: overlayBitmaps[layer.imageUri]
                                ?: overlayBitmaps[layer.embeddedAssetPath.orEmpty()]
                                ?: if (layer.imageUri.isNotBlank()) {
                                    runCatching {
                                        transcoder.decodeBitmap(Uri.parse(layer.imageUri), max(outW, outH)).also { tempBitmaps += it }
                                    }.getOrNull()
                                } else null
                            if (ov != null && !ov.isRecycled) {
                                drawImageOverlay(layerCanvas, output, outW, outH, ov, layer)
                            }
                        }
                        is StudioLayer.BrushDraw -> drawBrushLayer(layerCanvas, output, outW, outH, layer, 255)
                        is StudioLayer.TextOverlay -> LayerVisualEffectsRenderer.drawRichTextLayer(layerCanvas, outW, outH, layer, 255, embeddedFonts)
                        is StudioLayer.ShapeSticker -> LayerVisualEffectsRenderer.drawVectorShapeLayer(layerCanvas, outW, outH, layer, 255)
                        else -> Unit
                    }

                    // Apply per-layer alpha mask if present
                    val finalLayer = layer.layerMask?.let { mData ->
                        val extBytes = mData.maskAssetPath?.let { embeddedMasks[it] }
                        val masked = LayerHarmonizationAndShadowEngine.applyLayerAlphaMask(layerBmp, mData, extBytes)
                        if (masked !== layerBmp) layerBmp.recycle()
                        masked
                    } ?: layerBmp

                    try {
                        if (layer.clipToBelow && lastBaseMaskBitmap != null && !lastBaseMaskBitmap.isRecycled) {
                            val mc = Canvas(finalLayer)
                            mc.drawBitmap(lastBaseMaskBitmap, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                blendMode = BlendMode.DST_IN
                            })
                        }
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                            alpha = alphaInt
                            blendMode = layer.blendMode.androidBlendMode
                        }
                        canvas.drawBitmap(finalLayer, 0f, 0f, paint)

                        if (!layer.clipToBelow) {
                            lastBaseMaskBitmap?.takeIf { !it.isRecycled }?.recycle()
                            lastBaseMaskBitmap = finalLayer.copy(Bitmap.Config.ARGB_8888, false)
                        }
                    } finally {
                        if (!finalLayer.isRecycled) finalLayer.recycle()
                    }
                } catch (t: Throwable) {
                    if (!layerBmp.isRecycled) layerBmp.recycle()
                    throw t
                }
            }
            lastBaseMaskBitmap?.takeIf { !it.isRecycled }?.recycle()
            if (preserveGainmap && baseSource != null) ImageFormatTranscoder.copyGainmapIfPresent(baseSource, output)
            output
        } finally {
            if (ownsBaseSource && baseSource != null && !baseSource.isRecycled) baseSource.recycle()
            tempBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    /** Renders a single layer in isolation for `.psd` export. */
    suspend fun renderSingleLayerBitmap(
        layer: StudioLayer,
        outW: Int,
        outH: Int,
        baseBitmap: Bitmap?,
        overlayBitmaps: Map<String, Bitmap>,
        embeddedMasks: Map<String, ByteArray> = emptyMap(),
        embeddedFonts: Map<String, File> = emptyMap()
    ): Bitmap {
        val miniProject = LayerStudioProject(
            basePhotoUri = "",
            layers = listOf(layer.withCommon(visible = true, opacity = 1f, blendMode = StudioBlendMode.NORMAL, clipToBelow = false, parentGroupId = null)),
            canvasWidth = outW,
            canvasHeight = outH,
            transparentBackground = true
        )
        return renderComposite(miniProject, baseBitmap, overlayBitmaps, embeddedMasks, embeddedFonts, max(outW, outH), false)
    }

    private suspend fun applyBaseAdjustmentsAndLut(src: Bitmap, adj: ColorAdjustments, preserveGainmap: Boolean): Bitmap {
        val adjusted = LayerVisualEffectsRenderer.applyColorAdjustments(src, adj)
        val lutTable = if (!adj.lutFilePath.isNullOrBlank() && adj.lutIntensity > 0.005f) {
            lutRepository?.loadTable(adj.lutFilePath)
                ?: runCatching { Lut3dParser.parse(File(adj.lutFilePath)) }.getOrNull()
        } else null
        return if (lutTable != null) {
            try {
                Lut3dProcessor.applyTiled(adjusted, lutTable, adj.lutIntensity, preserveGainmap = preserveGainmap)
            } finally {
                if (adjusted !== src && !adjusted.isRecycled) adjusted.recycle()
            }
        } else adjusted
    }

    private fun applyAdjustmentLayerInPlace(
        output: Bitmap,
        layer: StudioLayer.AdjustmentLayer,
        alphaInt: Int,
        embeddedMasks: Map<String, ByteArray>
    ) {
        if (layer.adjustments.isIdentity && layer.grading.isIdentity) return
        val adjusted = LayerVisualEffectsRenderer.applyColorAdjustments(output, layer.adjustments, layer.grading)
        val masked = layer.layerMask?.let { mData ->
            val res = LayerHarmonizationAndShadowEngine.applyLayerAlphaMask(adjusted, mData, mData.maskAssetPath?.let { embeddedMasks[it] })
            if (res !== adjusted) adjusted.recycle()
            res
        } ?: adjusted
        try {
            val canvas = Canvas(output)
            canvas.drawBitmap(masked, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = alphaInt
                blendMode = layer.blendMode.androidBlendMode
            })
        } finally {
            if (masked !== output && !masked.isRecycled) masked.recycle()
        }
    }

    private fun drawImageOverlay(
        canvas: Canvas,
        backdrop: Bitmap,
        canvasW: Int,
        canvasH: Int,
        overlay: Bitmap,
        layer: StudioLayer.ImageOverlay
    ) {
        val fitScale = min(canvasW.toFloat() / overlay.width.coerceAtLeast(1), canvasH.toFloat() / overlay.height.coerceAtLeast(1))
        val targetW = overlay.width * fitScale * layer.scale.coerceIn(0.05f, 4f)
        val targetH = overlay.height * fitScale * layer.scale.coerceIn(0.05f, 4f)
        val cx = layer.centerX * canvasW
        val cy = layer.centerY * canvasH
        val dstRect = RectF(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)
        val harmonized = if (layer.harmonizeStrength > 0.01f) {
            LayerHarmonizationAndShadowEngine.harmonizeForegroundToBackdrop(overlay, backdrop, dstRect, layer.harmonizeStrength)
        } else overlay
        try {
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(layer.rotationDeg)
            if (layer.shadowEffect.isActive) {
                LayerHarmonizationAndShadowEngine.drawDropAndContactShadow(
                    canvas, harmonized, targetW, targetH, min(canvasW, canvasH).toFloat(), layer.shadowEffect, 255
                )
            }
            canvas.drawBitmap(
                harmonized,
                null,
                RectF(-targetW / 2f, -targetH / 2f, targetW / 2f, targetH / 2f),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            )
            canvas.restore()
        } finally {
            if (harmonized !== overlay && !harmonized.isRecycled) harmonized.recycle()
        }
    }

    private fun drawBrushLayer(canvas: Canvas, backdrop: Bitmap, w: Int, h: Int, layer: StudioLayer.BrushDraw, alphaInt: Int) {
        if (layer.strokes.isEmpty()) return
        val shortSide = min(w, h).toFloat().coerceAtLeast(1f)
        val privacyStrokes = layer.strokes.filter { it.tool == BrushToolType.MOSAIC_PRIVACY || it.tool == BrushToolType.BLUR_PRIVACY }
        val paintStrokes = layer.strokes.filter { it.tool == BrushToolType.FREEHAND_PEN || it.tool == BrushToolType.SOFT_ERASER }

        if (privacyStrokes.isNotEmpty()) {
            val mosaic = if (privacyStrokes.any { it.tool == BrushToolType.MOSAIC_PRIVACY }) buildMosaicShader(backdrop, w, h) else null
            val blur = if (privacyStrokes.any { it.tool == BrushToolType.BLUR_PRIVACY }) buildBlurShader(backdrop, w, h) else null
            try {
                for (st in privacyStrokes) {
                    if (st.points.isEmpty()) continue
                    canvas.drawPath(buildStrokePath(st.points, w, h), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE; strokeWidth = (st.widthFraction * shortSide).coerceAtLeast(4f)
                        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; alpha = alphaInt
                        shader = if (st.tool == BrushToolType.MOSAIC_PRIVACY) mosaic?.second else blur?.second
                    })
                }
            } finally {
                mosaic?.first?.takeIf { !it.isRecycled }?.recycle()
                blur?.first?.takeIf { !it.isRecycled }?.recycle()
            }
        }
        if (paintStrokes.isNotEmpty()) {
            val save = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = alphaInt })
            try {
                for (st in paintStrokes) {
                    if (st.points.isEmpty()) continue
                    val sw = (st.widthFraction * shortSide).coerceAtLeast(2f)
                    canvas.drawPath(buildStrokePath(st.points, w, h), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                        if (st.tool == BrushToolType.SOFT_ERASER) {
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                            if (st.softness > 0.05f) maskFilter = BlurMaskFilter((sw * st.softness * 0.6f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
                        } else {
                            color = st.colorArgb
                            if (st.softness > 0.05f) maskFilter = BlurMaskFilter((sw * st.softness * 0.35f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
                        }
                    })
                }
            } finally {
                canvas.restoreToCount(save)
            }
        }
    }

    private fun buildMosaicShader(backdrop: Bitmap, w: Int, h: Int): Pair<Bitmap, BitmapShader> {
        val sw = max(12, if (w >= h) 36 else ((w.toFloat() / h) * 36).roundToInt())
        val sh = max(12, if (h > w) 36 else ((h.toFloat() / w) * 36).roundToInt())
        val tiny = Bitmap.createScaledBitmap(backdrop, sw, sh, false)
        val shader = BitmapShader(tiny, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(w.toFloat() / sw, h.toFloat() / sh) })
        }
        return tiny to shader
    }

    private fun buildBlurShader(backdrop: Bitmap, w: Int, h: Int): Pair<Bitmap, BitmapShader> {
        val ratio = min(1f, 180f / max(w, h).coerceAtLeast(1))
        val sw = (w * ratio).roundToInt().coerceAtLeast(16)
        val sh = (h * ratio).roundToInt().coerceAtLeast(16)
        val down = Bitmap.createScaledBitmap(backdrop, sw, sh, true)
        val blurred = try { ImageFormatTranscoder.fastBoxBlur(down, 8) } finally { if (down !== backdrop && !down.isRecycled) down.recycle() }
        val shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(w.toFloat() / sw, h.toFloat() / sh) })
        }
        return blurred to shader
    }

    private fun buildStrokePath(points: List<NormalizedPoint>, w: Int, h: Int): Path = Path().apply {
        val first = points.first()
        moveTo(first.x * w, first.y * h)
        if (points.size == 1) { lineTo(first.x * w + 0.5f, first.y * h + 0.5f); return@apply }
        for (i in 1 until points.size) {
            val prev = points[i - 1]; val cur = points[i]
            quadTo(prev.x * w, prev.y * h, ((prev.x + cur.x) * 0.5f) * w, ((prev.y + cur.y) * 0.5f) * h)
        }
        val last = points.last()
        lineTo(last.x * w, last.y * h)
    }
}
