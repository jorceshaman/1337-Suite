package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-resolution off-screen Multi-Photo Collage renderer (`2` to `10` photos) supporting
 * Grid, Split, Bento/Magazine, and Filmstrip layouts, aspect ratio presets, outer border,
 * cell spacing, rounded corners, solid/gradient/blurred-photo backgrounds, and per-cell pan/zoom.
 */
class CollageRenderer(
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage
) {

    suspend fun executeCollageExport(
        job: MediaJob.CollageExport,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 12,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_collage_decode)
            )
        )
        val project = CollageProject.fromJson(job.collageJson)
        if (project.cells.size < 2) {
            throw IllegalArgumentException(storage.getString(R.string.collage_err_min_photos))
        }

        val bitmap = renderCollage(
            project = project,
            targetLongSidePx = project.outputLongSidePx.coerceIn(1080, 3600)
        ) { pct, msg ->
            emitProgress(
                MediaProgress.Running(
                    percent = pct,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = msg
                )
            )
        }

        val scratch = storage.createScratchFile("collage", job.outputFormat.extension)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 82,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(R.string.photo_proc_encoding_format, job.outputFormat.label)
                )
            )
            transcoder.encodeBitmapToFile(bitmap, job.outputFormat, job.quality, scratch)
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "collage_${project.cells.size}photos",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${bitmap.width}x${bitmap.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "collage"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            scratch.delete()
        }
    }

    suspend fun renderCollage(
        project: CollageProject,
        targetLongSidePx: Int = 2400,
        bitmapCache: Map<String, Bitmap> = emptyMap(),
        onProgress: (suspend (Int, String) -> Unit)? = null
    ): Bitmap = withContext(Dispatchers.IO) {
        val ratio = project.aspectRatio.aspect
        val outW: Int
        val outH: Int
        if (ratio >= 1f) {
            outW = targetLongSidePx
            outH = (targetLongSidePx / ratio).roundToInt().coerceAtLeast(64)
        } else {
            outH = targetLongSidePx
            outW = (targetLongSidePx * ratio).roundToInt().coerceAtLeast(64)
        }

        val template = project.resolveTemplate()
        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val tempBitmaps = mutableListOf<Bitmap>()
        try {
            suspend fun getOrDecode(uriStr: String, maxDim: Int): Bitmap? {
                bitmapCache[uriStr]?.let { if (!it.isRecycled) return it }
                return runCatching {
                    transcoder.decodeBitmap(Uri.parse(uriStr), maxDimensionPx = maxDim).also { tempBitmaps += it }
                }.getOrNull()
            }

            // 1. Background (Solid, Linear Gradient, or Blurred Source Photo)
            when (project.backgroundType) {
                CollageBackgroundType.SOLID -> {
                    canvas.drawColor(project.backgroundColorArgb)
                }
                CollageBackgroundType.GRADIENT -> {
                    val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f, 0f, outW.toFloat(), outH.toFloat(),
                            project.backgroundColorArgb,
                            project.backgroundSecondaryColorArgb,
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), gradPaint)
                }
                CollageBackgroundType.BLURRED_PHOTO -> {
                    val firstUri = project.cells.firstOrNull()?.uriString
                    val bgSrc = firstUri?.let { getOrDecode(it, 240) }
                    if (bgSrc != null) {
                        val blurred = ImageFormatTranscoder.fastBoxBlur(bgSrc, 14)
                        try {
                            drawCoverBitmap(canvas, blurred, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), 0f, 0f, 1f, 0f, paint)
                            // Subtle tint scrim so borders read cleanly
                            canvas.drawColor(0x33000000)
                        } finally {
                            if (blurred !== bgSrc && !blurred.isRecycled) blurred.recycle()
                        }
                    } else {
                        canvas.drawColor(project.backgroundColorArgb)
                    }
                }
            }

            // 2. Compute cell rects with outer border & inner spacing
            val shortSide = min(outW, outH).toFloat()
            val outerPad = shortSide * project.outerBorderFraction.coerceIn(0f, 0.14f)
            val halfGap = (shortSide * project.cellSpacingFraction.coerceIn(0f, 0.08f)) / 2f
            val innerW = (outW - outerPad * 2f).coerceAtLeast(16f)
            val innerH = (outH - outerPad * 2f).coerceAtLeast(16f)
            val cornerRadius = shortSide * project.cornerRadiusFraction.coerceIn(0f, 0.16f)

            val cellCount = min(template.cells.size, project.cells.size)
            for (i in 0 until cellCount) {
                onProgress?.invoke(
                    15 + (((i + 1) * 60) / cellCount.coerceAtLeast(1)),
                    storage.getString(R.string.photo_proc_collage_cell, i + 1, cellCount)
                )
                val spec = template.cells[i]
                val cellState = project.cells[i]

                val leftInset = if (spec.left > 0.001f) halfGap else 0f
                val topInset = if (spec.top > 0.001f) halfGap else 0f
                val rightInset = if (spec.right < 0.999f) halfGap else 0f
                val bottomInset = if (spec.bottom < 0.999f) halfGap else 0f

                val cellRect = RectF(
                    outerPad + spec.left * innerW + leftInset,
                    outerPad + spec.top * innerH + topInset,
                    outerPad + spec.right * innerW - rightInset,
                    outerPad + spec.bottom * innerH - bottomInset
                )
                if (cellRect.width() < 4f || cellRect.height() < 4f) continue

                val maxCellDim = max(cellRect.width(), cellRect.height()).roundToInt().coerceIn(320, 2048)
                val photoBmp = getOrDecode(cellState.uriString, maxCellDim) ?: continue

                canvas.save()
                if (cornerRadius > 0.5f) {
                    val clipPath = Path().apply {
                        addRoundRect(cellRect, cornerRadius, cornerRadius, Path.Direction.CW)
                    }
                    canvas.clipPath(clipPath)
                } else {
                    canvas.clipRect(cellRect)
                }

                drawCoverBitmap(
                    canvas = canvas,
                    bitmap = photoBmp,
                    targetRect = cellRect,
                    panX = cellState.panX,
                    panY = cellState.panY,
                    zoom = cellState.zoom,
                    rotationDeg = cellState.rotationDeg,
                    paint = paint
                )
                canvas.restore()
            }
            output
        } finally {
            tempBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun drawCoverBitmap(
        canvas: Canvas,
        bitmap: Bitmap,
        targetRect: RectF,
        panX: Float,
        panY: Float,
        zoom: Float,
        rotationDeg: Float,
        paint: Paint
    ) {
        val bw = bitmap.width.toFloat().coerceAtLeast(1f)
        val bh = bitmap.height.toFloat().coerceAtLeast(1f)
        val coverScale = max(targetRect.width() / bw, targetRect.height() / bh) * zoom.coerceIn(1f, 4f)
        val drawW = bw * coverScale
        val drawH = bh * coverScale

        val maxShiftX = max(0f, (drawW - targetRect.width()) / 2f)
        val maxShiftY = max(0f, (drawH - targetRect.height()) / 2f)
        val cx = targetRect.centerX() + panX.coerceIn(-1f, 1f) * maxShiftX
        val cy = targetRect.centerY() + panY.coerceIn(-1f, 1f) * maxShiftY

        canvas.save()
        canvas.translate(cx, cy)
        if (rotationDeg != 0f) {
            canvas.rotate(rotationDeg)
        }
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, bitmap.width, bitmap.height),
            RectF(-drawW / 2f, -drawH / 2f, drawW / 2f, drawH / 2f),
            paint
        )
        canvas.restore()
    }
}
