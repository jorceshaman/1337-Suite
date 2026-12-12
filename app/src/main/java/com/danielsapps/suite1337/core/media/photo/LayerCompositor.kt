package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Non-destructive off-screen layer compositing engine for [LayerStudioProject].
 *
 * Supports:
 * - Ordered Base Photo, Added Photo / AI Subject Cutout, Brush/Soft-Eraser/Mosaic-Blur Privacy,
 *   Text (font/stroke/shadow/alignment), and Shape/Sticker layers
 * - All 9 Blend Modes via API 29+ [android.graphics.BlendMode]
 * - Per-layer Opacity, Visibility, and Lock state
 * - 9 non-destructive Color/Tone adjustments (Brightness, Contrast, Saturation, Exposure, Warmth,
 *   Highlights, Shadows, Sharpness, Vignette) + Filter Presets
 * - API 34+ Ultra HDR [Bitmap.getGainmap] preservation on full-resolution export
 */
class LayerCompositor(
    private val transcoder: ImageFormatTranscoder,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val lutRepository: com.danielsapps.suite1337.core.studio.color.LutRepository? = null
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
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!composed.isRecycled) composed.recycle()
            scratch.delete()
        }
    }

    /**
     * Composites all visible layers of [project] onto a fresh ARGB_8888 [Bitmap].
     * When [baseBitmapOverride] is supplied (e.g., interactive preview mode), avoids re-decoding
     * from disk for snappy frame updates.
     */
    suspend fun renderComposite(
        project: LayerStudioProject,
        baseBitmapOverride: Bitmap? = null,
        overlayBitmaps: Map<String, Bitmap> = emptyMap(),
        maxOutputDimensionPx: Int = 1280,
        preserveGainmap: Boolean = false
    ): Bitmap = withContext(Dispatchers.IO) {
        val baseSource = baseBitmapOverride ?: transcoder.decodeBitmap(
            uri = Uri.parse(project.basePhotoUri),
            maxDimensionPx = maxOutputDimensionPx
        )
        val ownsBaseSource = baseBitmapOverride == null
        val tempOverlays = mutableListOf<Bitmap>()

        try {
            val outW = baseSource.width.coerceAtLeast(1)
            val outH = baseSource.height.coerceAtLeast(1)
            val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)

            for (layer in project.layers) {
                if (!layer.visible || layer.opacity <= 0.005f) continue
                val alphaInt = (layer.opacity.coerceIn(0f, 1f) * 255f).roundToInt()

                when (layer) {
                    is StudioLayer.BasePhoto -> {
                        val adjusted = applyColorAdjustments(baseSource, layer.adjustments)
                        val lutTable = if (!layer.adjustments.lutFilePath.isNullOrBlank() && layer.adjustments.lutIntensity > 0.005f) {
                            lutRepository?.loadTable(layer.adjustments.lutFilePath)
                                ?: runCatching {
                                    com.danielsapps.suite1337.core.studio.color.Lut3dParser.parse(java.io.File(layer.adjustments.lutFilePath))
                                }.getOrNull()
                        } else null
                        val graded = if (lutTable != null) {
                            try {
                                com.danielsapps.suite1337.core.studio.color.Lut3dProcessor.applyTiled(
                                    source = adjusted,
                                    lut = lutTable,
                                    intensity = layer.adjustments.lutIntensity,
                                    preserveGainmap = preserveGainmap
                                )
                            } finally {
                                if (adjusted !== baseSource && !adjusted.isRecycled) adjusted.recycle()
                            }
                        } else {
                            adjusted
                        }
                        try {
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                alpha = alphaInt
                                blendMode = layer.blendMode.androidBlendMode
                            }
                            canvas.drawBitmap(graded, null, Rect(0, 0, outW, outH), paint)
                        } finally {
                            if (graded !== baseSource && !graded.isRecycled) graded.recycle()
                        }
                    }

                    is StudioLayer.ImageOverlay -> {
                        val ovBmp = overlayBitmaps[layer.imageUri] ?: runCatching {
                            transcoder.decodeBitmap(
                                uri = Uri.parse(layer.imageUri),
                                maxDimensionPx = max(outW, outH)
                            ).also { tempOverlays += it }
                        }.getOrNull()
                        if (ovBmp != null && !ovBmp.isRecycled) {
                            drawImageOverlay(canvas, outW, outH, ovBmp, layer, alphaInt)
                        }
                    }

                    is StudioLayer.BrushDraw -> {
                        drawBrushLayer(canvas, output, outW, outH, layer, alphaInt)
                    }

                    is StudioLayer.TextOverlay -> {
                        drawTextLayer(canvas, outW, outH, layer, alphaInt)
                    }

                    is StudioLayer.ShapeSticker -> {
                        drawShapeLayer(canvas, outW, outH, layer, alphaInt)
                    }
                }
            }

            if (preserveGainmap) {
                ImageFormatTranscoder.copyGainmapIfPresent(baseSource, output)
            }
            output
        } finally {
            if (ownsBaseSource && !baseSource.isRecycled) baseSource.recycle()
            tempOverlays.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun drawImageOverlay(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        overlay: Bitmap,
        layer: StudioLayer.ImageOverlay,
        alphaInt: Int
    ) {
        val baseFitScale = min(canvasW.toFloat() / overlay.width.coerceAtLeast(1), canvasH.toFloat() / overlay.height.coerceAtLeast(1))
        val targetW = overlay.width * baseFitScale * layer.scale.coerceIn(0.05f, 4f)
        val targetH = overlay.height * baseFitScale * layer.scale.coerceIn(0.05f, 4f)

        val cx = layer.centerX * canvasW
        val cy = layer.centerY * canvasH
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = alphaInt
            blendMode = layer.blendMode.androidBlendMode
        }

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(layer.rotationDeg)
        canvas.drawBitmap(
            overlay,
            null,
            RectF(-targetW / 2f, -targetH / 2f, targetW / 2f, targetH / 2f),
            paint
        )
        canvas.restore()
    }

    private fun drawBrushLayer(
        canvas: Canvas,
        currentComposite: Bitmap,
        canvasW: Int,
        canvasH: Int,
        layer: StudioLayer.BrushDraw,
        alphaInt: Int
    ) {
        if (layer.strokes.isEmpty()) return
        val shortSide = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)

        // Separate privacy strokes (which sample the backdrop beneath) from ink/eraser strokes
        val privacyStrokes = layer.strokes.filter {
            it.tool == BrushToolType.MOSAIC_PRIVACY || it.tool == BrushToolType.BLUR_PRIVACY
        }
        val paintStrokes = layer.strokes.filter {
            it.tool == BrushToolType.FREEHAND_PEN || it.tool == BrushToolType.SOFT_ERASER
        }

        // 1. Privacy Mosaic / Blur strokes sample a processed snapshot of the backdrop
        if (privacyStrokes.isNotEmpty()) {
            val hasMosaic = privacyStrokes.any { it.tool == BrushToolType.MOSAIC_PRIVACY }
            val hasBlur = privacyStrokes.any { it.tool == BrushToolType.BLUR_PRIVACY }

            val mosaicShader = if (hasMosaic) buildMosaicShader(currentComposite, canvasW, canvasH) else null
            val blurShader = if (hasBlur) buildBlurShader(currentComposite, canvasW, canvasH) else null

            try {
                for (stroke in privacyStrokes) {
                    if (stroke.points.isEmpty()) continue
                    val path = buildStrokePath(stroke.points, canvasW, canvasH)
                    val strokeW = (stroke.widthFraction * shortSide).coerceAtLeast(4f)
                    val shader = if (stroke.tool == BrushToolType.MOSAIC_PRIVACY) mosaicShader?.second else blurShader?.second
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = strokeW
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        alpha = alphaInt
                        this.shader = shader
                    }
                    canvas.drawPath(path, p)
                }
            } finally {
                mosaicShader?.first?.let { if (!it.isRecycled) it.recycle() }
                blurShader?.first?.let { if (!it.isRecycled) it.recycle() }
            }
        }

        // 2. Pen & Soft Eraser strokes isolated in an offscreen layer so Soft Eraser only erases this brush layer
        if (paintStrokes.isNotEmpty()) {
            val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                alpha = alphaInt
                blendMode = layer.blendMode.androidBlendMode
            }
            val saveCount = canvas.saveLayer(0f, 0f, canvasW.toFloat(), canvasH.toFloat(), layerPaint)
            try {
                for (stroke in paintStrokes) {
                    if (stroke.points.isEmpty()) continue
                    val path = buildStrokePath(stroke.points, canvasW, canvasH)
                    val strokeW = (stroke.widthFraction * shortSide).coerceAtLeast(2f)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = strokeW
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        if (stroke.tool == BrushToolType.SOFT_ERASER) {
                            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                            if (stroke.softness > 0.05f) {
                                maskFilter = BlurMaskFilter((strokeW * stroke.softness * 0.6f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
                            }
                        } else {
                            color = stroke.colorArgb
                            if (stroke.softness > 0.05f) {
                                maskFilter = BlurMaskFilter((strokeW * stroke.softness * 0.35f).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
                            }
                        }
                    }
                    canvas.drawPath(path, p)
                }
            } finally {
                canvas.restoreToCount(saveCount)
            }
        }
    }

    private fun buildMosaicShader(backdrop: Bitmap, w: Int, h: Int): Pair<Bitmap, BitmapShader> {
        val blocks = 36
        val smallW = max(12, if (w >= h) blocks else ((w.toFloat() / h) * blocks).roundToInt())
        val smallH = max(12, if (h > w) blocks else ((h.toFloat() / w) * blocks).roundToInt())
        val tiny = Bitmap.createScaledBitmap(backdrop, smallW, smallH, false)
        val shader = BitmapShader(tiny, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val matrix = Matrix().apply {
            setScale(w.toFloat() / smallW.toFloat(), h.toFloat() / smallH.toFloat())
        }
        shader.setLocalMatrix(matrix)
        return tiny to shader
    }

    private fun buildBlurShader(backdrop: Bitmap, w: Int, h: Int): Pair<Bitmap, BitmapShader> {
        val maxSmall = 180
        val ratio = min(1f, maxSmall.toFloat() / max(w, h).coerceAtLeast(1))
        val sw = (w * ratio).roundToInt().coerceAtLeast(16)
        val sh = (h * ratio).roundToInt().coerceAtLeast(16)
        val down = Bitmap.createScaledBitmap(backdrop, sw, sh, true)
        val blurred = try {
            ImageFormatTranscoder.fastBoxBlur(down, 8)
        } finally {
            if (down !== backdrop && !down.isRecycled) down.recycle()
        }
        val shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val matrix = Matrix().apply {
            setScale(w.toFloat() / sw.toFloat(), h.toFloat() / sh.toFloat())
        }
        shader.setLocalMatrix(matrix)
        return blurred to shader
    }

    private fun buildStrokePath(points: List<NormalizedPoint>, w: Int, h: Int): Path {
        val path = Path()
        if (points.isEmpty()) return path
        val first = points.first()
        path.moveTo(first.x * w, first.y * h)
        if (points.size == 1) {
            path.lineTo(first.x * w + 0.5f, first.y * h + 0.5f)
            return path
        }
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val cur = points[i]
            val midX = ((prev.x + cur.x) * 0.5f) * w
            val midY = ((prev.y + cur.y) * 0.5f) * h
            path.quadTo(prev.x * w, prev.y * h, midX, midY)
        }
        val last = points.last()
        path.lineTo(last.x * w, last.y * h)
        return path
    }

    private fun drawTextLayer(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        layer: StudioLayer.TextOverlay,
        alphaInt: Int
    ) {
        if (layer.text.isBlank()) return
        val shortSide = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)
        val textSizePx = (shortSide * layer.fontSizeFraction.coerceIn(0.02f, 0.35f) * layer.scale.coerceIn(0.25f, 4f))
            .coerceIn(14f, shortSide * 0.6f)

        val typeface = when (layer.fontStyle) {
            StudioFontStyle.SANS -> Typeface.SANS_SERIF
            StudioFontStyle.SERIF -> Typeface.SERIF
            StudioFontStyle.MONO -> Typeface.MONOSPACE
            StudioFontStyle.BOLD -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            StudioFontStyle.ITALIC -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        val align = when (layer.textAlign) {
            StudioTextAlign.LEFT -> Paint.Align.LEFT
            StudioTextAlign.CENTER -> Paint.Align.CENTER
            StudioTextAlign.RIGHT -> Paint.Align.RIGHT
        }

        val lines = layer.text.split('\n')
        val cx = layer.centerX * canvasW
        val cy = layer.centerY * canvasH

        val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = alphaInt
            blendMode = layer.blendMode.androidBlendMode
        }

        val saveCount = canvas.saveLayer(0f, 0f, canvasW.toFloat(), canvasH.toFloat(), layerPaint)
        try {
            canvas.translate(cx, cy)
            canvas.rotate(layer.rotationDeg)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = layer.colorArgb
                textSize = textSizePx
                this.typeface = typeface
                textAlign = align
                if (layer.hasShadow) {
                    setShadowLayer(textSizePx * 0.14f, 0f, textSizePx * 0.06f, 0xB8000000.toInt())
                }
            }
            val lineHeight = textSizePx * 1.24f
            val totalHeight = lineHeight * lines.size
            val fm = fillPaint.fontMetrics
            val startY = -totalHeight / 2f - fm.ascent

            val strokeWidthPx = shortSide * layer.strokeWidthFraction * layer.scale
            if (strokeWidthPx > 0.5f && (layer.strokeColorArgb ushr 24) > 0) {
                val strokePaint = Paint(fillPaint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = strokeWidthPx * 2f
                    strokeJoin = Paint.Join.ROUND
                    color = layer.strokeColorArgb
                    clearShadowLayer()
                }
                lines.forEachIndexed { i, line ->
                    canvas.drawText(line, 0f, startY + i * lineHeight, strokePaint)
                }
            }
            lines.forEachIndexed { i, line ->
                canvas.drawText(line, 0f, startY + i * lineHeight, fillPaint)
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawShapeLayer(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        layer: StudioLayer.ShapeSticker,
        alphaInt: Int
    ) {
        val shortSide = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)
        val w = shortSide * layer.widthFraction * layer.scale.coerceIn(0.15f, 4f)
        val h = shortSide * layer.heightFraction * layer.scale.coerceIn(0.15f, 4f)
        val cx = layer.centerX * canvasW
        val cy = layer.centerY * canvasH

        val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = alphaInt
            blendMode = layer.blendMode.androidBlendMode
        }

        val saveCount = canvas.saveLayer(0f, 0f, canvasW.toFloat(), canvasH.toFloat(), layerPaint)
        try {
            canvas.translate(cx, cy)
            canvas.rotate(layer.rotationDeg)
            val rect = RectF(-w / 2f, -h / 2f, w / 2f, h / 2f)
            val path = buildShapePath(layer.shapeType, rect)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = layer.fillColorArgb
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = layer.strokeColorArgb
                strokeWidth = (shortSide * layer.strokeWidthFraction * layer.scale).coerceAtLeast(2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            if (layer.shapeType == StudioShapeType.CHECKMARK) {
                strokePaint.color = layer.fillColorArgb
                strokePaint.strokeWidth = max(strokePaint.strokeWidth, min(w, h) * 0.14f)
                canvas.drawPath(path, strokePaint)
            } else {
                if (layer.filled) {
                    canvas.drawPath(path, fillPaint)
                }
                if (!layer.filled || layer.strokeWidthFraction > 0.001f) {
                    canvas.drawPath(path, strokePaint)
                }
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun buildShapePath(type: StudioShapeType, rect: RectF): Path {
        val path = Path()
        val w = rect.width()
        val h = rect.height()
        when (type) {
            StudioShapeType.RECTANGLE -> path.addRect(rect, Path.Direction.CW)
            StudioShapeType.ROUNDED_RECT -> path.addRoundRect(rect, min(w, h) * 0.2f, min(w, h) * 0.2f, Path.Direction.CW)
            StudioShapeType.BADGE -> path.addRoundRect(rect, h / 2f, h / 2f, Path.Direction.CW)
            StudioShapeType.CIRCLE -> path.addOval(rect, Path.Direction.CW)
            StudioShapeType.STAR -> {
                val outerR = min(w, h) / 2f
                val innerR = outerR * 0.42f
                for (i in 0 until 10) {
                    val angle = -PI / 2.0 + i * (PI / 5.0)
                    val r = if (i % 2 == 0) outerR else innerR
                    val x = (cos(angle) * r).toFloat()
                    val y = (sin(angle) * r).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            StudioShapeType.ARROW -> {
                path.moveTo(rect.left, -h * 0.18f)
                path.lineTo(rect.left + w * 0.56f, -h * 0.18f)
                path.lineTo(rect.left + w * 0.56f, rect.top)
                path.lineTo(rect.right, 0f)
                path.lineTo(rect.left + w * 0.56f, rect.bottom)
                path.lineTo(rect.left + w * 0.56f, h * 0.18f)
                path.lineTo(rect.left, h * 0.18f)
                path.close()
            }
            StudioShapeType.HEART -> {
                path.moveTo(0f, rect.bottom)
                path.cubicTo(-w * 0.65f, h * 0.15f, -w * 0.55f, rect.top - h * 0.08f, 0f, -h * 0.12f)
                path.cubicTo(w * 0.55f, rect.top - h * 0.08f, w * 0.65f, h * 0.15f, 0f, rect.bottom)
                path.close()
            }
            StudioShapeType.CHECKMARK -> {
                path.moveTo(rect.left + w * 0.12f, 0f)
                path.lineTo(rect.left + w * 0.42f, rect.bottom - h * 0.18f)
                path.lineTo(rect.right - w * 0.12f, rect.top + h * 0.2f)
            }
        }
        return path
    }

    /**
     * Applies non-destructive ColorMatrix (Preset + Brightness + Contrast + Saturation + Exposure + Warmth),
     * pixel Highlights/Shadows curve, 3×3 unsharp-mask Sharpness, and Radial Vignette.
     */
    fun applyColorAdjustments(source: Bitmap, adj: ColorAdjustments): Bitmap {
        if (adj.isIdentity) return source

        val w = source.width
        val h = source.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        // 1. Combined ColorMatrix pass
        val cm = buildColorMatrix(adj)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)

        // 2. Highlights & Shadows luminance-weighted tonal curve (only when non-zero)
        if (abs(adj.highlights) > 0.01f || abs(adj.shadows) > 0.01f) {
            applyHighlightsShadowsInPlace(out, adj.highlights, adj.shadows)
        }

        // 3. Unsharp-mask Sharpness pass (only when > 0)
        if (adj.sharpness > 0.02f) {
            applySharpenInPlace(out, adj.sharpness)
        }

        // 4. Smooth radial Vignette pass (only when > 0)
        if (adj.vignette > 0.01f) {
            val radius = max(w, h) * 0.72f
            val edgeAlpha = (adj.vignette.coerceIn(0f, 1f) * 215f).roundToInt()
            val gradient = RadialGradient(
                w / 2f,
                h / 2f,
                radius.coerceAtLeast(1f),
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(edgeAlpha, 0, 0, 0)),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = gradient }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), vigPaint)
        }

        return out
    }

    private fun buildColorMatrix(adj: ColorAdjustments): ColorMatrix {
        val combined = ColorMatrix()

        // Filter Preset base look
        when (adj.filterPreset) {
            PhotoFilterPreset.NONE -> Unit
            PhotoFilterPreset.VIVID -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(1.38f) })
                combined.postConcat(contrastMatrix(1.12f))
            }
            PhotoFilterPreset.CINEMATIC -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(0.86f) })
                combined.postConcat(contrastMatrix(1.16f))
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.06f, 0f, 0f, 0f, -6f,
                            0f, 1.01f, 0f, 0f, 2f,
                            0f, 0f, 1.12f, 0f, 8f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            PhotoFilterPreset.WARM_FILM -> {
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.12f, 0.04f, 0f, 0f, 6f,
                            0f, 1.03f, 0f, 0f, 2f,
                            0f, 0f, 0.86f, 0f, -6f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            PhotoFilterPreset.COOL_MIST -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(0.92f) })
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.92f, 0f, 0f, 0f, -4f,
                            0f, 1.02f, 0f, 0f, 4f,
                            0f, 0f, 1.16f, 0f, 10f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            PhotoFilterPreset.NOIR -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(0f) })
                combined.postConcat(contrastMatrix(1.28f))
            }
            PhotoFilterPreset.FADED -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(0.75f) })
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.88f, 0f, 0f, 0f, 22f,
                            0f, 0.88f, 0f, 0f, 20f,
                            0f, 0f, 0.90f, 0f, 24f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            PhotoFilterPreset.GOLDEN_HOUR -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(1.18f) })
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.18f, 0.05f, 0f, 0f, 8f,
                            0f, 1.04f, 0f, 0f, 4f,
                            0f, 0f, 0.80f, 0f, -10f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            PhotoFilterPreset.CRISP_HDR -> {
                combined.postConcat(ColorMatrix().apply { setSaturation(1.24f) })
                combined.postConcat(contrastMatrix(1.22f))
            }
        }

        // Exposure (EV scale: 2^(exposure * 1.2))
        if (abs(adj.exposure) > 0.005f) {
            val evScale = 2.0.pow(adj.exposure.coerceIn(-1f, 1f) * 1.2).toFloat()
            combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        evScale, 0f, 0f, 0f, 0f,
                        0f, evScale, 0f, 0f, 0f,
                        0f, 0f, evScale, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        // Brightness (-1..1 -> -100..+100 offset)
        if (abs(adj.brightness) > 0.005f) {
            val offset = adj.brightness.coerceIn(-1f, 1f) * 100f
            combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1f, 0f, 0f, 0f, offset,
                        0f, 1f, 0f, 0f, offset,
                        0f, 0f, 1f, 0f, offset,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        // Contrast (-1..1 -> 0.4..1.8 scale centered at 128)
        if (abs(adj.contrast) > 0.005f) {
            val c = (1f + adj.contrast.coerceIn(-1f, 1f) * 0.7f).coerceIn(0.3f, 2.0f)
            combined.postConcat(contrastMatrix(c))
        }

        // Saturation (-1..1 -> 0..2)
        if (abs(adj.saturation) > 0.005f) {
            combined.postConcat(ColorMatrix().apply { setSaturation((1f + adj.saturation.coerceIn(-1f, 1f)).coerceIn(0f, 2f)) })
        }

        // Warmth (-1 cool blue .. +1 warm amber)
        if (abs(adj.warmth) > 0.005f) {
            val wVal = adj.warmth.coerceIn(-1f, 1f)
            val rScale = 1f + wVal * 0.16f
            val gScale = 1f + wVal * 0.04f
            val bScale = 1f - wVal * 0.18f
            combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        rScale, 0f, 0f, 0f, wVal * 12f,
                        0f, gScale, 0f, 0f, 0f,
                        0f, 0f, bScale, 0f, -wVal * 12f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        return combined
    }

    private fun contrastMatrix(scale: Float): ColorMatrix {
        val translate = (-0.5f * scale + 0.5f) * 255f
        return ColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, translate,
                0f, scale, 0f, 0f, translate,
                0f, 0f, scale, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private fun applyHighlightsShadowsInPlace(bitmap: Bitmap, highlights: Float, shadows: Float) {
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        val hiDelta = highlights.coerceIn(-1f, 1f) * 65f
        val shDelta = shadows.coerceIn(-1f, 1f) * 65f

        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val a = px and (0xFF shl 24)
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val shadowWeight = (1f - luma) * (1f - luma)
                val highlightWeight = luma * luma
                val shift = (shadowWeight * shDelta + highlightWeight * hiDelta).roundToInt()
                val nr = (r + shift).coerceIn(0, 255)
                val ng = (g + shift).coerceIn(0, 255)
                val nb = (b + shift).coerceIn(0, 255)
                row[x] = a or (nr shl 16) or (ng shl 8) or nb
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    /**
     * Fast 3-row streaming 3×3 unsharp-mask sharpen filter (low peak memory: 3 scanlines).
     */
    private fun applySharpenInPlace(bitmap: Bitmap, amount: Float) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 3 || h < 3) return
        val strength = amount.coerceIn(0f, 1f) * 1.15f
        val prevRow = IntArray(w)
        val currRow = IntArray(w)
        val nextRow = IntArray(w)
        val outRow = IntArray(w)

        bitmap.getPixels(prevRow, 0, w, 0, 0, w, 1)
        bitmap.getPixels(currRow, 0, w, 0, 1, w, 1)

        for (y in 1 until h - 1) {
            bitmap.getPixels(nextRow, 0, w, 0, y + 1, w, 1)
            outRow[0] = currRow[0]
            outRow[w - 1] = currRow[w - 1]
            for (x in 1 until w - 1) {
                val c = currRow[x]
                val n = prevRow[x]
                val s = nextRow[x]
                val l = currRow[x - 1]
                val r = currRow[x + 1]

                val cR = (c ushr 16) and 0xFF
                val cG = (c ushr 8) and 0xFF
                val cB = c and 0xFF

                val avgR = (((n ushr 16) and 0xFF) + ((s ushr 16) and 0xFF) + ((l ushr 16) and 0xFF) + ((r ushr 16) and 0xFF)) ushr 2
                val avgG = (((n ushr 8) and 0xFF) + ((s ushr 8) and 0xFF) + ((l ushr 8) and 0xFF) + ((r ushr 8) and 0xFF)) ushr 2
                val avgB = ((n and 0xFF) + (s and 0xFF) + (l and 0xFF) + (r and 0xFF)) ushr 2

                val outR = (cR + ((cR - avgR) * strength)).roundToInt().coerceIn(0, 255)
                val outG = (cG + ((cG - avgG) * strength)).roundToInt().coerceIn(0, 255)
                val outB = (cB + ((cB - avgB) * strength)).roundToInt().coerceIn(0, 255)
                outRow[x] = (c and (0xFF shl 24)) or (outR shl 16) or (outG shl 8) or outB
            }
            bitmap.setPixels(outRow, 0, w, 0, y, w, 1)
            currRow.copyInto(prevRow)
            nextRow.copyInto(currRow)
        }
    }
}
