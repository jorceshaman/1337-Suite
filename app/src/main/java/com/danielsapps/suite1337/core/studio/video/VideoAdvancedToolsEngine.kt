package com.danielsapps.suite1337.core.studio.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

data class ContactSheetConfig(
    val columns: Int = 4,
    val rows: Int = 4,
    val tileWidthPx: Int = 320,
    val showTimestamps: Boolean = true,
    val showHeader: Boolean = true,
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG
)

/**
 * Pure-JVM FFmpeg filter builders for PiP chroma key + despill, optical-flow slow-mo
 * (`minterpolate`), and timelapse `deflicker`.
 */
object VideoStudioFilterBuilders {

    fun buildChromaKeyOverlayFilter(
        wmInputIdx: Int,
        currentV: String,
        hexColor: String,
        similarity: Float,
        blend: Float,
        despillType: String,
        scaleFrac: Float,
        opacity: Float,
        posExpr: String
    ): List<String> {
        val cleanHex = hexColor.trim().trimStart('#').uppercase(Locale.US)
            .filter { it in '0'..'9' || it in 'A'..'F' }
            .padEnd(6, '0').take(6)
        val sim = String.format(Locale.US, "%.2f", similarity.coerceIn(0.02f, 0.70f))
        val bld = String.format(Locale.US, "%.2f", blend.coerceIn(0.0f, 0.50f))
        val despill = if (despillType.equals("blue", ignoreCase = true)) "blue" else "green"
        val alpha = String.format(Locale.US, "%.2f", opacity.coerceIn(0.1f, 1.0f))
        val frac = String.format(Locale.US, "%.3f", scaleFrac.coerceIn(0.08f, 0.6f))
        return listOf(
            "[$wmInputIdx:v]format=rgba,chromakey=0x$cleanHex:$sim:$bld,despill=type=$despill:mix=0.5,colorchannelmixer=aa=$alpha[wmrgba]",
            "[wmrgba]${currentV}scale2ref=w=main_w*$frac:h=-1[wmscaled][vbase]",
            "[vbase][wmscaled]overlay=$posExpr[vwm]"
        )
    }

    fun buildDeflickerFilter(windowSize: Int): String =
        "deflicker=mode=am:size=${windowSize.coerceIn(2, 129)}"

    fun buildOpticalFlowSlowMoFilter(targetFps: Int): String =
        "minterpolate=fps=${targetFps.coerceIn(24, 120)}:mi_mode=mci:mc_mode=aobmc:me_mode=bidir:vsbmc=1"
}

/**
 * Pure-JVM segment fusion and ranking for `silero-vad-v6` speech + scene/motion Auto-Trim Highlights.
 */
object HighlightSegmentMerger {

    private val PTS_TIME_REGEX = Regex("""pts_time:(\d+(?:\.\d+)?)""")

    fun parseSceneChangeTimestampsMs(ffmpegLogs: String): List<Long> =
        PTS_TIME_REGEX.findAll(ffmpegLogs)
            .mapNotNull { it.groupValues[1].toDoubleOrNull()?.let { sec -> (sec * 1000.0).toLong() } }
            .filter { it >= 0L }
            .distinct()
            .sorted()
            .toList()

    fun selectHighlights(
        speechRanges: List<TimeRangeMs>,
        motionTimestampsMs: List<Long>,
        totalDurationMs: Long,
        targetMaxDurationMs: Long = 60_000L,
        padMs: Long = 750L,
        mergeGapMs: Long = 1_200L
    ): List<TimeRangeMs> {
        val dur = totalDurationMs.coerceAtLeast(1_000L)
        val raw = mutableListOf<TimeRangeMs>()
        for (sr in speechRanges) {
            if (sr.endMs > sr.startMs) {
                raw += TimeRangeMs(
                    startMs = (sr.startMs - padMs).coerceAtLeast(0L),
                    endMs = (sr.endMs + padMs).coerceAtMost(dur)
                )
            }
        }
        for (ts in motionTimestampsMs) {
            raw += TimeRangeMs(
                startMs = (ts - 1_500L).coerceAtLeast(0L),
                endMs = (ts + 1_500L).coerceAtMost(dur)
            )
        }
        if (raw.isEmpty()) return emptyList()

        val sorted = raw.sortedBy { it.startMs }
        val merged = mutableListOf<TimeRangeMs>()
        for (seg in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null && seg.startMs <= prev.endMs + mergeGapMs) {
                merged[merged.lastIndex] = TimeRangeMs(prev.startMs, max(prev.endMs, seg.endMs))
            } else {
                merged += seg
            }
        }

        // Score merged spans by speech overlap + motion hits
        val scored = merged.map { seg ->
            val speechOverlap = speechRanges.sumOf { sr ->
                max(0L, min(seg.endMs, sr.endMs) - max(seg.startMs, sr.startMs))
            }
            val motionHits = motionTimestampsMs.count { it in seg.startMs..seg.endMs }
            val density = (speechOverlap / 1000.0) + (motionHits * 2.5)
            seg to density
        }

        val cap = targetMaxDurationMs.coerceAtLeast(3_000L)
        val totalMerged = merged.sumOf { it.durationMs }
        if (totalMerged <= cap) return merged

        val chosen = mutableListOf<TimeRangeMs>()
        var usedMs = 0L
        for ((seg, _) in scored.sortedByDescending { it.second }) {
            if (usedMs + seg.durationMs <= cap || chosen.isEmpty()) {
                val end = if (usedMs + seg.durationMs <= cap) seg.endMs else min(seg.endMs, seg.startMs + cap)
                chosen += TimeRangeMs(seg.startMs, end)
                usedMs += (end - seg.startMs)
            }
            if (usedMs >= cap) break
        }
        return chosen.sortedBy { it.startMs }
    }
}

/**
 * Generates customizable `M×N` timestamped Video Contact Sheet grids and executes
 * `silero-vad-v6` + FFmpeg scene-motion Auto-Trim highlight detection.
 */
class VideoAdvancedToolsEngine(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val inspector: MediaInspector,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val modelRepository: LocalAiModelRepository? = null,
    private val sessionPool: OnnxSessionPool? = null
) {
    suspend fun generateContactSheet(
        sourceUri: Uri,
        config: ContactSheetConfig,
        displayNameHint: String? = null
    ): Uri = withContext(Dispatchers.IO) {
        val cols = config.columns.coerceIn(2, 8)
        val rows = config.rows.coerceIn(2, 12)
        val tileW = config.tileWidthPx.coerceIn(160, 640)
        val totalFrames = cols * rows
        val name = displayNameHint?.takeIf { it.isNotBlank() } ?: storage.resolveDisplayName(sourceUri)
        val jobId = "contact_sheet_${UUID.randomUUID()}"
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = "Contact Sheet ($cols×$rows): $name",
                state = EditConversionJobState.RUNNING,
                percent = 10
            )
        )
        val ext = storage.resolveExtension(sourceUri, "mp4")
        val directLocal = storage.resolveLocalFileOrNull(sourceUri)?.takeIf { it.isFile && it.canRead() }
        val scratchIn = if (directLocal != null) null else storage.copyUriToScratchFile(sourceUri, "cs_in", ext)
        val inputFile = directLocal ?: scratchIn!!
        val gridPng = File(context.cacheDir, "cs_grid_${System.nanoTime()}.png")
        val finalOut = File(context.cacheDir, "cs_final_${System.nanoTime()}.${config.outputFormat.extension}")
        try {
            val meta = inspector.inspect(sourceUri)
            val durSec = (meta.durationMs.coerceAtLeast(1_000L) / 1000.0)
            val fps = (totalFrames / durSec).coerceAtLeast(0.01)
            val tsExpr = if (config.showTimestamps) {
                ",drawtext=text='%{pts\\:hms}':x=8:y=h-th-8:fontsize=18:fontcolor=white:box=1:boxcolor=black@0.55:boxborderw=4"
            } else ""
            val vf = String.format(
                Locale.US,
                "fps=%.5f,scale=%d:-2%s,tile=%dx%d:padding=6:margin=8:color=0x111111",
                fps, tileW, tsExpr, cols, rows
            )
            val args = arrayOf("-y", "-i", inputFile.absolutePath, "-vf", vf, "-frames:v", "1", gridPng.absolutePath)
            val session = FfmpegCancelableRunner.executeArguments(args)
            if (!ReturnCode.isSuccess(session.returnCode) || !gridPng.isFile || gridPng.length() == 0L) {
                throw IOException(session.failStackTrace ?: "Contact sheet render failed.")
            }

            val gridBmp = BitmapFactory.decodeFile(gridPng.absolutePath)
                ?: throw IOException("Failed to decode rendered contact sheet.")
            val composite = if (config.showHeader) {
                val headerH = 88
                val outBmp = Bitmap.createBitmap(gridBmp.width, gridBmp.height + headerH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(outBmp)
                canvas.drawColor(Color.rgb(18, 18, 22))
                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 26f
                    isFakeBoldText = true
                }
                val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.LTGRAY
                    textSize = 18f
                }
                canvas.drawText(name, 16f, 36f, titlePaint)
                val infoLine = "${meta.formattedDuration}  •  ${meta.videoStream?.resolutionLabel.orEmpty()}  •  ${cols}×${rows} grid"
                canvas.drawText(infoLine, 16f, 68f, subPaint)
                canvas.drawBitmap(gridBmp, 0f, headerH.toFloat(), null)
                gridBmp.recycle()
                outBmp
            } else {
                gridBmp
            }
            try {
                FileOutputStream(finalOut).use { out ->
                    val format = if (config.outputFormat == ImageOutputFormat.PNG) {
                        Bitmap.CompressFormat.PNG
                    } else {
                        Bitmap.CompressFormat.JPEG
                    }
                    composite.compress(format, 92, out)
                }
            } finally {
                if (!composite.isRecycled) composite.recycle()
            }
            val base = name.substringBeforeLast('.').ifBlank { "video" }
            val saved = exportDestinationManager.exportFile(
                sourceFile = finalOut,
                extension = config.outputFormat.extension,
                mimeType = config.outputFormat.mimeType,
                filenameContext = ExportFilenameContext(originalName = "${base}_sheet.${config.outputFormat.extension}", tool = "contact_sheet")
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "Contact Sheet ($cols×$rows): $name",
                    state = EditConversionJobState.COMPLETED,
                    percent = 100
                )
            )
            saved
        } catch (ce: CancellationException) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId = jobId, kind = EditConversionKind.FILE_EDIT_OR_CONVERSION, rootLabel = name, state = EditConversionJobState.CANCELLED)
            )
            throw ce
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId = jobId, kind = EditConversionKind.FILE_EDIT_OR_CONVERSION, rootLabel = name, state = EditConversionJobState.FAILED, errorDetail = t.message)
            )
            throw t
        } finally {
            scratchIn?.delete()
            runCatching { gridPng.delete() }
            runCatching { finalOut.delete() }
        }
    }

    suspend fun detectAutoTrimHighlights(
        sourceUri: Uri,
        totalDurationMs: Long,
        targetMaxDurationMs: Long = 60_000L
    ): List<TimeRangeMs> = withContext(Dispatchers.IO) {
        val ext = storage.resolveExtension(sourceUri, "mp4")
        val directLocal = storage.resolveLocalFileOrNull(sourceUri)?.takeIf { it.isFile && it.canRead() }
        val scratchIn = if (directLocal != null) null else storage.copyUriToScratchFile(sourceUri, "hl_in", ext)
        val inputFile = directLocal ?: scratchIn!!
        val tempPcm = File(context.cacheDir, "hl_vad_${System.nanoTime()}.pcm")
        try {
            // 1. Speech detection via silero-vad-v6 (RMS fallback if not installed)
            val speechRanges = mutableListOf<TimeRangeMs>()
            val pcmArgs = arrayOf(
                "-y", "-i", inputFile.absolutePath,
                "-vn", "-ac", "1", "-ar", "16000", "-f", "s16le",
                tempPcm.absolutePath
            )
            val pcmSess = FfmpegCancelableRunner.executeArguments(pcmArgs)
            if (ReturnCode.isSuccess(pcmSess.returnCode) && tempPcm.isFile && tempPcm.length() > 3_200L) {
                val gater = SileroVadSpeechGater(modelRepository, sessionPool)
                val vad = gater.detectSpeechWindows(tempPcm, sampleRateHz = 16_000)
                vad.windows.forEach { w -> speechRanges += TimeRangeMs(w.startMs, w.endMs) }
            }

            // 2. Scene-motion spike probe
            val sceneArgs = arrayOf(
                "-i", inputFile.absolutePath,
                "-vf", "select='gt(scene,0.22)',showinfo",
                "-an", "-f", "null", "-"
            )
            val sceneSess = FfmpegCancelableRunner.executeArguments(sceneArgs)
            val motionTimestamps = HighlightSegmentMerger.parseSceneChangeTimestampsMs(
                sceneSess.allLogsAsString.orEmpty()
            )

            HighlightSegmentMerger.selectHighlights(
                speechRanges = speechRanges,
                motionTimestampsMs = motionTimestamps,
                totalDurationMs = totalDurationMs,
                targetMaxDurationMs = targetMaxDurationMs
            )
        } finally {
            scratchIn?.delete()
            runCatching { tempPcm.delete() }
        }
    }
}
