package com.danielsapps.suite1337.core.studio.layers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.danielsapps.suite1337.core.media.photo.ColorAdjustments
import com.danielsapps.suite1337.core.media.photo.PhotoFilterPreset
import com.danielsapps.suite1337.core.media.photo.StudioFontStyle
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.core.media.photo.StudioTextAlign
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackLightroomBridge
import com.danielsapps.suite1337.core.studio.raw.LightroomGradingBundle
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Modular visual effects renderer extracted from [com.danielsapps.suite1337.core.media.photo.LayerCompositor]
 * covering Color/Tone + Lightroom grading, rich typography (custom `.ttf`/`.otf` + pill badge),
 * and vector shapes/arrows/callouts.
 */
object LayerVisualEffectsRenderer {

    fun applyColorAdjustments(
        source: Bitmap,
        adj: ColorAdjustments,
        grading: LightroomGradingBundle = LightroomGradingBundle()
    ): Bitmap {
        if (adj.isIdentity && grading.isIdentity) return source
        val w = source.width; val h = source.height
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val matrix = ColorMatrix()
        applyPresetMatrix(matrix, adj.filterPreset)

        if (abs(adj.saturation) > 0.005f) {
            val satM = ColorMatrix().apply { setSaturation((1f + adj.saturation).coerceIn(0f, 2.2f)) }
            matrix.postConcat(satM)
        }
        val scale = (1f + adj.contrast * 0.65f) * 2f.pow(adj.exposure * 1.15f)
        val shift = (adj.brightness * 90f) + (-0.5f * (1f + adj.contrast * 0.65f) + 0.5f) * 255f
        val rMul = (1f + adj.warmth * 0.16f).coerceIn(0.6f, 1.4f)
        val bMul = (1f - adj.warmth * 0.16f).coerceIn(0.6f, 1.4f)
        matrix.postConcat(
            ColorMatrix(
                floatArrayOf(
                    scale * rMul, 0f, 0f, 0f, shift,
                    0f, scale, 0f, 0f, shift,
                    0f, 0f, scale * bMul, 0f, shift,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        canvas.drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        })

        // Highlights / Shadows / Sharpness pixel pass
        val needsPixel = abs(adj.highlights) > 0.01f || abs(adj.shadows) > 0.01f || adj.sharpness > 0.02f || !grading.isIdentity
        if (needsPixel) {
            var px = IntArray(w * h)
            result.getPixels(px, 0, w, 0, 0, w, h)
            if (abs(adj.highlights) > 0.01f || abs(adj.shadows) > 0.01f) {
                for (i in px.indices) {
                    val c = px[i]
                    val a = (c ushr 24) and 0xFF
                    var r = ((c ushr 16) and 0xFF) / 255f
                    var g = ((c ushr 8) and 0xFF) / 255f
                    var b = (c and 0xFF) / 255f
                    val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val sw = (1f - lum).let { it * it }
                    val hw = lum * lum
                    val d = adj.shadows * 0.36f * sw + adj.highlights * 0.36f * hw
                    r = (r + d).coerceIn(0f, 1f); g = (g + d).coerceIn(0f, 1f); b = (b + d).coerceIn(0f, 1f)
                    px[i] = (a shl 24) or ((r * 255f).roundToInt() shl 16) or ((g * 255f).roundToInt() shl 8) or (b * 255f).roundToInt()
                }
            }
            if (!grading.hsl.isIdentity) px = PhotoStackLightroomBridge.applyHslMixer(px, grading.hsl)
            if (!grading.colorWheels.isIdentity) px = PhotoStackLightroomBridge.applyColorWheels(px, grading.colorWheels)
            if (!grading.rgbCurves.isIdentity) px = PhotoStackLightroomBridge.applyRgbCurves(px, grading.rgbCurves)
            if (!grading.optics.isIdentity) px = PhotoStackLightroomBridge.applyDehazeOptics(px, w, h, grading.optics)
            if (grading.localMasks.isNotEmpty()) px = PhotoStackLightroomBridge.applyLocalMasks(px, w, h, grading.localMasks)
            result.setPixels(px, 0, w, 0, 0, w, h)
        }

        if (adj.vignette > 0.01f) {
            val radius = max(w, h) * 0.72f
            val vp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.5f, h * 0.5f, radius,
                    intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((adj.vignette * 190f).roundToInt().coerceIn(0, 220), 0, 0, 0)),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), vp)
        }
        return result
    }

    private fun applyPresetMatrix(matrix: ColorMatrix, preset: PhotoFilterPreset) {
        when (preset) {
            PhotoFilterPreset.NONE -> Unit
            PhotoFilterPreset.VIVID -> matrix.setSaturation(1.42f)
            PhotoFilterPreset.CINEMATIC -> matrix.set(floatArrayOf(1.06f, 0f, 0f, 0f, -8f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, 1.12f, 0f, 12f, 0f, 0f, 0f, 1f, 0f))
            PhotoFilterPreset.WARM_FILM -> matrix.set(floatArrayOf(1.12f, 0f, 0f, 0f, 8f, 0f, 1.03f, 0f, 0f, 2f, 0f, 0f, 0.88f, 0f, -4f, 0f, 0f, 0f, 1f, 0f))
            PhotoFilterPreset.COOL_MIST -> matrix.set(floatArrayOf(0.90f, 0f, 0f, 0f, -4f, 0f, 1.00f, 0f, 0f, 4f, 0f, 0f, 1.15f, 0f, 10f, 0f, 0f, 0f, 1f, 0f))
            PhotoFilterPreset.NOIR -> matrix.setSaturation(0f)
            PhotoFilterPreset.FADED -> matrix.set(floatArrayOf(0.88f, 0f, 0f, 0f, 22f, 0f, 0.88f, 0f, 0f, 22f, 0f, 0f, 0.88f, 0f, 26f, 0f, 0f, 0f, 1f, 0f))
            PhotoFilterPreset.GOLDEN_HOUR -> matrix.set(floatArrayOf(1.16f, 0f, 0f, 0f, 12f, 0f, 1.04f, 0f, 0f, 4f, 0f, 0f, 0.80f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))
            PhotoFilterPreset.CRISP_HDR -> matrix.set(floatArrayOf(1.22f, 0f, 0f, 0f, -18f, 0f, 1.22f, 0f, 0f, -18f, 0f, 0f, 1.22f, 0f, -18f, 0f, 0f, 0f, 1f, 0f))
        }
    }

    fun drawRichTextLayer(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        layer: StudioLayer.TextOverlay,
        alphaInt: Int,
        embeddedFonts: Map<String, File> = emptyMap()
    ) {
        if (layer.text.isBlank()) return
        val shortSide = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)
        val textSizePx = (shortSide * layer.fontSizeFraction.coerceIn(0.02f, 0.35f) * layer.scale.coerceIn(0.25f, 4f))
            .coerceIn(14f, shortSide * 0.6f)
        val customTypeface = layer.customFontPath?.let { path ->
            val f = embeddedFonts[path] ?: File(path)
            if (f.isFile) runCatching { Typeface.createFromFile(f) }.getOrNull() else null
        }
        val typeface = customTypeface ?: when (layer.fontStyle) {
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
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = textSizePx
            textAlign = align
            color = layer.colorArgb
            if (layer.hasShadow) setShadowLayer(textSizePx * 0.14f, 0f, textSizePx * 0.06f, Color.argb(180, 0, 0, 0))
        }
        val fm = paint.fontMetrics
        val lineH = (fm.descent - fm.ascent) * 1.15f
        val totalH = lineH * lines.size
        val maxW = lines.maxOf { paint.measureText(it) }

        val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = alphaInt
            blendMode = layer.blendMode.androidBlendMode
        }
        val save = canvas.saveLayer(0f, 0f, canvasW.toFloat(), canvasH.toFloat(), layerPaint)
        try {
            canvas.translate(layer.centerX * canvasW, layer.centerY * canvasH)
            canvas.rotate(layer.rotationDeg)

            if (layer.pillBackgroundEnabled) {
                val padX = textSizePx * layer.pillPaddingFraction.coerceIn(0.1f, 0.8f) * 1.5f
                val padY = textSizePx * layer.pillPaddingFraction.coerceIn(0.1f, 0.8f)
                val pillRect = RectF(-maxW / 2f - padX, -totalH / 2f - padY, maxW / 2f + padX, totalH / 2f + padY)
                val corner = (pillRect.height() * 0.5f) * layer.pillCornerRadiusFraction.coerceIn(0f, 1f) * 2f
                val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = layer.pillColorArgb }
                canvas.drawRoundRect(pillRect, corner, corner, pillPaint)
            }

            val startY = -totalH / 2f - fm.ascent
            val strokeW = (shortSide * layer.strokeWidthFraction).coerceAtLeast(0f)
            if (strokeW > 0.5f) {
                val sp = Paint(paint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = strokeW * 2f
                    color = layer.strokeColorArgb
                    strokeJoin = Paint.Join.ROUND
                    clearShadowLayer()
                }
                lines.forEachIndexed { idx, line -> canvas.drawText(line, 0f, startY + idx * lineH, sp) }
            }
            lines.forEachIndexed { idx, line -> canvas.drawText(line, 0f, startY + idx * lineH, paint) }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    fun drawVectorShapeLayer(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        layer: StudioLayer.ShapeSticker,
        alphaInt: Int
    ) {
        val shortSide = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)
        val w = shortSide * layer.widthFraction * layer.scale.coerceIn(0.1f, 5f)
        val h = shortSide * layer.heightFraction * layer.scale.coerceIn(0.1f, 5f)
        val hw = w / 2f; val hh = h / 2f
        val path = buildShapePath(layer.shapeType, hw, hh)
        val strokeW = (shortSide * layer.strokeWidthFraction).coerceAtLeast(2f)

        val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = alphaInt
            blendMode = layer.blendMode.androidBlendMode
        }
        val save = canvas.saveLayer(0f, 0f, canvasW.toFloat(), canvasH.toFloat(), layerPaint)
        try {
            canvas.translate(layer.centerX * canvasW, layer.centerY * canvasH)
            canvas.rotate(layer.rotationDeg)
            if (layer.filled && layer.shapeType != StudioShapeType.LINE_ARROW && layer.shapeType != StudioShapeType.CURVED_ARROW && layer.shapeType != StudioShapeType.CHECKMARK) {
                canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = layer.fillColorArgb })
            }
            canvas.drawPath(
                path,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = strokeW
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    color = if (layer.filled && layer.shapeType !in setOf(StudioShapeType.LINE_ARROW, StudioShapeType.CURVED_ARROW, StudioShapeType.CHECKMARK)) layer.strokeColorArgb else layer.fillColorArgb
                }
            )
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun buildShapePath(type: StudioShapeType, hw: Float, hh: Float): Path = Path().apply {
        when (type) {
            StudioShapeType.RECTANGLE -> addRect(-hw, -hh, hw, hh, Path.Direction.CW)
            StudioShapeType.ROUNDED_RECT -> addRoundRect(RectF(-hw, -hh, hw, hh), hw * 0.25f, hh * 0.25f, Path.Direction.CW)
            StudioShapeType.BADGE -> addRoundRect(RectF(-hw, -hh * 0.55f, hw, hh * 0.55f), hh * 0.55f, hh * 0.55f, Path.Direction.CW)
            StudioShapeType.CIRCLE -> addOval(RectF(-hw, -hh, hw, hh), Path.Direction.CW)
            StudioShapeType.STAR -> {
                for (i in 0 until 10) {
                    val ang = -PI / 2.0 + i * (PI / 5.0)
                    val rMul = if (i % 2 == 0) 1f else 0.45f
                    val px = (cos(ang) * hw * rMul).toFloat(); val py = (sin(ang) * hh * rMul).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            StudioShapeType.POLYGON_HEX -> {
                for (i in 0 until 6) {
                    val ang = -PI / 2.0 + i * (PI / 3.0)
                    val px = (cos(ang) * hw).toFloat(); val py = (sin(ang) * hh).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            StudioShapeType.ARROW -> {
                moveTo(-hw, -hh * 0.35f); lineTo(hw * 0.15f, -hh * 0.35f); lineTo(hw * 0.15f, -hh * 0.78f)
                lineTo(hw, 0f); lineTo(hw * 0.15f, hh * 0.78f); lineTo(hw * 0.15f, hh * 0.35f); lineTo(-hw, hh * 0.35f); close()
            }
            StudioShapeType.LINE_ARROW -> {
                moveTo(-hw, 0f); lineTo(hw, 0f); moveTo(hw * 0.45f, -hh * 0.45f); lineTo(hw, 0f); lineTo(hw * 0.45f, hh * 0.45f)
            }
            StudioShapeType.CURVED_ARROW -> {
                moveTo(-hw, hh * 0.55f); quadTo(-hw * 0.1f, -hh * 0.85f, hw, -hh * 0.15f)
                moveTo(hw * 0.48f, -hh * 0.52f); lineTo(hw, -hh * 0.15f); lineTo(hw * 0.62f, hh * 0.32f)
            }
            StudioShapeType.CALLOUT_SPEECH -> {
                addRoundRect(RectF(-hw, -hh, hw, hh * 0.55f), hw * 0.2f, hh * 0.2f, Path.Direction.CW)
                moveTo(-hw * 0.35f, hh * 0.52f); lineTo(-hw * 0.55f, hh); lineTo(-hw * 0.05f, hh * 0.52f)
            }
            StudioShapeType.CALLOUT_THOUGHT -> {
                addOval(RectF(-hw, -hh, hw, hh * 0.5f), Path.Direction.CW)
                addCircle(-hw * 0.42f, hh * 0.70f, min(hw, hh) * 0.14f, Path.Direction.CW)
                addCircle(-hw * 0.62f, hh * 0.92f, min(hw, hh) * 0.09f, Path.Direction.CW)
            }
            StudioShapeType.HEART -> {
                moveTo(0f, hh * 0.85f)
                cubicTo(-hw * 1.1f, hh * 0.2f, -hw * 1.05f, -hh * 0.75f, 0f, -hh * 0.25f)
                cubicTo(hw * 1.05f, -hh * 0.75f, hw * 1.1f, hh * 0.2f, 0f, hh * 0.85f)
                close()
            }
            StudioShapeType.CHECKMARK -> {
                moveTo(-hw * 0.75f, 0f); lineTo(-hw * 0.20f, hh * 0.55f); lineTo(hw * 0.78f, -hh * 0.52f)
            }
        }
    }
}
