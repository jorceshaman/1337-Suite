package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.NormalizedCrop
import com.danielsapps.suite1337.core.media.StitchOrientation
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.ui.settings.labelRes
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Handles multi-photo vertical/horizontal stitching with normalized cross-axis sizing and gap spacing,
 * as well as `N×M` grid slicing for social panoramas.
 */
class PhotoStitchSplitProcessor(
    private val transcoder: ImageFormatTranscoder,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage
) {

    suspend fun executeStitch(
        job: MediaJob.StitchImages,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        if (job.inputUris.size < 2) {
            throw IllegalArgumentException("Select at least 2 photos to stitch.")
        }

        emitProgress(
            MediaProgress.Running(
                percent = 8,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_decoding_multiple, job.inputUris.size)
            )
        )

        val normDim = job.normalizeDimensionPx.coerceIn(512, 3200)
        val gap = job.gapPx.coerceIn(0, 128)
        val decoded = mutableListOf<Bitmap>()

        try {
            job.inputUris.forEachIndexed { idx, uri ->
                val pct = 10 + ((idx * 45) / job.inputUris.size)
                emitProgress(
                    MediaProgress.Running(
                        percent = pct,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = storage.getString(R.string.photo_proc_decoding_step, idx + 1, job.inputUris.size)
                    )
                )
                decoded += transcoder.decodeBitmap(uri, maxDimensionPx = normDim)
            }

            // Compute normalized tile sizes along cross-axis while clamping total canvas to MAX_CANVAS_PX
            val rawSizes = decoded.map { bmp ->
                if (job.orientation == StitchOrientation.VERTICAL) {
                    val w = normDim
                    val h = ((bmp.height.toFloat() / bmp.width.coerceAtLeast(1)) * w).roundToInt().coerceAtLeast(16)
                    w to h
                } else {
                    val h = normDim
                    val w = ((bmp.width.toFloat() / bmp.height.coerceAtLeast(1)) * h).roundToInt().coerceAtLeast(16)
                    w to h
                }
            }

            val rawTotalW = if (job.orientation == StitchOrientation.VERTICAL) {
                normDim
            } else {
                rawSizes.sumOf { it.first } + gap * (decoded.size - 1)
            }
            val rawTotalH = if (job.orientation == StitchOrientation.VERTICAL) {
                rawSizes.sumOf { it.second } + gap * (decoded.size - 1)
            } else {
                normDim
            }

            val maxSide = maxOf(rawTotalW, rawTotalH).coerceAtLeast(1)
            val canvasScale = if (maxSide > MAX_STITCH_CANVAS_PX) {
                MAX_STITCH_CANVAS_PX.toFloat() / maxSide.toFloat()
            } else {
                1f
            }

            val scaledGap = (gap * canvasScale).roundToInt()
            val scaledSizes = rawSizes.map { (w, h) ->
                (w * canvasScale).roundToInt().coerceAtLeast(16) to
                    (h * canvasScale).roundToInt().coerceAtLeast(16)
            }
            val finalW = if (job.orientation == StitchOrientation.VERTICAL) {
                scaledSizes.maxOf { it.first }
            } else {
                scaledSizes.sumOf { it.first } + scaledGap * (scaledSizes.size - 1)
            }
            val finalH = if (job.orientation == StitchOrientation.VERTICAL) {
                scaledSizes.sumOf { it.second } + scaledGap * (scaledSizes.size - 1)
            } else {
                scaledSizes.maxOf { it.second }
            }

            emitProgress(
                MediaProgress.Running(
                    percent = 62,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(R.string.photo_proc_compositing_canvas, finalW, finalH)
                )
            )

            val output = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
            val scratch = storage.createScratchFile("stitch", job.outputFormat.extension)
            try {
                val canvas = Canvas(output)
                canvas.drawColor(job.backgroundColorArgb)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

                var cursor = 0
                decoded.forEachIndexed { idx, bmp ->
                    val (w, h) = scaledSizes[idx]
                    val dst = if (job.orientation == StitchOrientation.VERTICAL) {
                        Rect(0, cursor, w, cursor + h).also { cursor += h + scaledGap }
                    } else {
                        Rect(cursor, 0, cursor + w, h).also { cursor += w + scaledGap }
                    }
                    canvas.drawBitmap(bmp, null, dst, paint)
                }

                emitProgress(
                    MediaProgress.Running(
                        percent = 82,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = storage.getString(
                            R.string.photo_proc_encoding_format,
                            storage.getString(job.outputFormat.labelRes)
                        )
                    )
                )
                transcoder.encodeBitmapToFile(output, job.outputFormat, job.quality, scratch)

                val firstMeta = runCatching { inspector.inspect(job.inputUris.first()) }.getOrNull()
                val baseName = firstMeta?.fileName?.substringBeforeLast('.') ?: "stitched"
                val savedUri = storage.commitScratchFile(
                    scratchFile = scratch,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${baseName}_stitched",
                    extension = job.outputFormat.extension,
                    mimeType = job.outputFormat.mimeType,
                    resolutionLabel = "${finalW}x${finalH}",
                    codecLabel = job.outputFormat.extension,
                    toolLabel = "stitch"
                )
                emitProgress(
                    MediaProgress.Success(
                        outputUri = savedUri,
                        engineUsed = EngineType.NATIVE_IMAGE
                    )
                )
            } finally {
                if (!output.isRecycled) output.recycle()
                scratch.delete()
            }
        } finally {
            decoded.forEach { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    suspend fun executeSplitGrid(
        job: MediaJob.SplitImageGrid,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val rows = job.rows.coerceIn(1, 6)
        val cols = job.columns.coerceIn(1, 6)
        val totalTiles = rows * cols
        if (totalTiles < 2) {
            throw IllegalArgumentException("Grid split requires at least 2 tiles (e.g. 2×1 or 2×2).")
        }

        emitProgress(
            MediaProgress.Running(
                percent = 12,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_grid_prepare, rows, cols)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: "grid"
        val source = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX)
        val outputs = mutableListOf<Uri>()

        try {
            var index = 0
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    index++
                    val pct = 15 + ((index * 80) / totalTiles)
                    emitProgress(
                        MediaProgress.Running(
                            percent = pct,
                            engine = EngineType.NATIVE_IMAGE,
                            statusMessage = storage.getString(
                                R.string.photo_proc_grid_tile,
                                index,
                                totalTiles,
                                r + 1,
                                c + 1
                            )
                        )
                    )
                    val crop = NormalizedCrop(
                        leftFraction = c.toFloat() / cols.toFloat(),
                        topFraction = r.toFloat() / rows.toFloat(),
                        rightFraction = (c + 1).toFloat() / cols.toFloat(),
                        bottomFraction = (r + 1).toFloat() / rows.toFloat()
                    )
                    val tile = ImageFormatTranscoder.cropBitmapPreservingGainmap(source, crop)
                    val scratch = storage.createScratchFile("grid_${r}_${c}", job.outputFormat.extension)
                    try {
                        transcoder.encodeBitmapToFile(tile, job.outputFormat, job.quality, scratch)
                        val saved = storage.commitScratchFile(
                            scratchFile = scratch,
                            explicitTargetUri = if (index == 1) job.explicitOutputUri else null,
                            suggestedBaseName = "${baseName}_r${r + 1}c${c + 1}",
                            extension = job.outputFormat.extension,
                            mimeType = job.outputFormat.mimeType,
                            resolutionLabel = "${tile.width}x${tile.height}",
                            codecLabel = job.outputFormat.extension,
                            toolLabel = "grid_${rows}x${cols}"
                        )
                        outputs += saved
                    } finally {
                        if (!tile.isRecycled) tile.recycle()
                        scratch.delete()
                    }
                }
            }
        } finally {
            if (!source.isRecycled) source.recycle()
        }

        if (outputs.isEmpty()) {
            throw IOException("Grid split produced no output tiles.")
        }
        emitProgress(
            MediaProgress.Success(
                outputUri = outputs.first(),
                engineUsed = EngineType.NATIVE_IMAGE,
                additionalOutputUris = outputs.drop(1)
            )
        )
    }

    /**
     * Builds a lightweight live preview bitmap for the stitcher screen.
     */
    suspend fun renderStitchPreview(
        uris: List<Uri>,
        orientation: StitchOrientation,
        gapPx: Int,
        backgroundColorArgb: Int
    ): Bitmap? {
        if (uris.isEmpty()) return null
        val maxTileDim = 480
        val bitmaps = uris.take(12).mapNotNull { uri ->
            runCatching { transcoder.decodeBitmap(uri, maxDimensionPx = maxTileDim) }.getOrNull()
        }
        if (bitmaps.isEmpty()) return null
        try {
            val scaledGap = (gapPx / 4).coerceIn(0, 32)
            val sizes = bitmaps.map { bmp ->
                if (orientation == StitchOrientation.VERTICAL) {
                    val w = maxTileDim
                    val h = ((bmp.height.toFloat() / bmp.width.coerceAtLeast(1)) * w).roundToInt().coerceAtLeast(16)
                    w to h
                } else {
                    val h = maxTileDim
                    val w = ((bmp.width.toFloat() / bmp.height.coerceAtLeast(1)) * h).roundToInt().coerceAtLeast(16)
                    w to h
                }
            }
            val rawW = if (orientation == StitchOrientation.VERTICAL) maxTileDim else sizes.sumOf { it.first } + scaledGap * (sizes.size - 1)
            val rawH = if (orientation == StitchOrientation.VERTICAL) sizes.sumOf { it.second } + scaledGap * (sizes.size - 1) else maxTileDim
            val scale = min(1f, 1280f / maxOf(rawW, rawH).coerceAtLeast(1).toFloat())
            val outW = (rawW * scale).roundToInt().coerceAtLeast(16)
            val outH = (rawH * scale).roundToInt().coerceAtLeast(16)
            val gapFinal = (scaledGap * scale).roundToInt()

            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(backgroundColorArgb)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            var cursor = 0
            bitmaps.forEachIndexed { idx, bmp ->
                val w = (sizes[idx].first * scale).roundToInt().coerceAtLeast(8)
                val h = (sizes[idx].second * scale).roundToInt().coerceAtLeast(8)
                val dst = if (orientation == StitchOrientation.VERTICAL) {
                    Rect(0, cursor, outW, cursor + h).also { cursor += h + gapFinal }
                } else {
                    Rect(cursor, 0, cursor + w, outH).also { cursor += w + gapFinal }
                }
                canvas.drawBitmap(bmp, null, dst, paint)
            }
            return out
        } finally {
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    companion object {
        private const val MAX_STITCH_CANVAS_PX = 8192
    }
}
