package com.danielsapps.suite1337.core.ai.local.tts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.conversion.engines.RichAstParsersExtra
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class NeuralM4bJobSpec(
    val jobId: String,
    val sourceUri: Uri,
    val sourceFileName: String,
    val options: NeuralM4bExportOptions
)

/**
 * Pauseable, chapter-checkpointed E-Book / PDF -> Chaptered `.m4b` neural audiobook generator.
 * Tracks progress in [UnifiedEditConversionRegistry] (**TransfersQueueScreen Tab 2**), muxes
 * `FFMETADATA1` chapter markers + embedded cover art via `FFmpegKit`, writes exports non-destructively
 * through [ExportDestinationManager], and optionally outputs companion `.srt` / `.smil` sidecars.
 */
class EbookToM4bGenerator(
    private val context: Context,
    private val ttsEngine: OnnxNeuralTtsEngine,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val notificationController: EditConversionNotificationController,
    private val imageEngine: LocalAiImageEngine? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedFlags = ConcurrentHashMap<String, Boolean>()
    private val jobSpecs = ConcurrentHashMap<String, NeuralM4bJobSpec>()

    fun enqueue(
        sourceUri: Uri,
        sourceFileName: String,
        options: NeuralM4bExportOptions
    ): String {
        val jobId = "neural_m4b_${UUID.randomUUID().toString().take(12)}"
        val spec = NeuralM4bJobSpec(jobId, sourceUri, sourceFileName, options)
        jobSpecs[jobId] = spec
        pausedFlags[jobId] = false
        val actions = object : EditConversionJobActions {
            override fun pause() = pauseJob(jobId)
            override fun resume() = resumeJob(jobId)
            override fun cancel() = cancelJob(jobId)
            override fun retry() = resumeJob(jobId)
        }
        val title = options.outputTitle.ifBlank { sourceFileName.substringBeforeLast('.') }
        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.NEURAL_AUDIOBOOK_M4B,
                rootLabel = title,
                state = EditConversionJobState.QUEUED,
                percent = 0
            ),
            actions
        )
        notificationController.startOrAdoptSession(
            sessionId = jobId,
            title = context.getString(R.string.neural_tts_m4b_job_title, title),
            sourceUri = sourceUri.toString(),
            targetId = "DOC_NEURAL_M4B",
            onCancel = { cancelJob(jobId) }
        )
        launchJob(spec)
        return jobId
    }

    fun pauseJob(jobId: String) {
        pausedFlags[jobId] = true
        activeJobs[jobId]?.cancel()
        editConversionRegistry.get(jobId)?.let { cur ->
            editConversionRegistry.publish(
                cur.copy(state = EditConversionJobState.PAUSED, delayReason = EditConversionDelayReason.USER_PAUSED)
            )
        }
    }

    fun resumeJob(jobId: String) {
        val spec = jobSpecs[jobId] ?: return
        pausedFlags[jobId] = false
        launchJob(spec)
    }

    fun cancelJob(jobId: String) {
        pausedFlags[jobId] = false
        activeJobs.remove(jobId)?.cancel()
        editConversionRegistry.get(jobId)?.let { cur ->
            editConversionRegistry.publish(cur.copy(state = EditConversionJobState.CANCELLED))
        }
        notificationController.endSession(jobId)
        runCatching { File(jobDir(jobId).absolutePath).deleteRecursively() }
    }

    /** Direct suspending execution used by [FormatConversionExecutor] when triggered from Convert Sheet. */
    suspend fun generateBlocking(
        sourceUri: Uri,
        sourceFileName: String,
        options: NeuralM4bExportOptions,
        explicitTargetUri: Uri? = null,
        onProgress: suspend (percent: Int, detail: String) -> Unit = { _, _ -> }
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "neural_m4b_conv_${UUID.randomUUID().toString().take(8)}"
        val spec = NeuralM4bJobSpec(jobId, sourceUri, sourceFileName, options)
        runPipeline(spec, explicitTargetUri, onProgress)
    }

    private fun launchJob(spec: NeuralM4bJobSpec) {
        activeJobs[spec.jobId]?.cancel()
        activeJobs[spec.jobId] = scope.launch {
            try {
                runPipeline(spec, explicitTargetUri = null) { pct, detail ->
                    val existing = editConversionRegistry.get(spec.jobId) ?: return@runPipeline
                    editConversionRegistry.publish(
                        existing.copy(
                            state = EditConversionJobState.RUNNING,
                            delayReason = EditConversionDelayReason.NONE,
                            percent = pct,
                            activePath = detail
                        )
                    )
                    notificationController.recordAndNotify(
                        sessionId = spec.jobId,
                        percent = pct,
                        detail = detail,
                        isForeground = false
                    )
                }
            } catch (_: CancellationException) {
                if (pausedFlags[spec.jobId] != true) {
                    editConversionRegistry.get(spec.jobId)?.let {
                        editConversionRegistry.publish(it.copy(state = EditConversionJobState.CANCELLED))
                    }
                    notificationController.endSession(spec.jobId)
                }
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                editConversionRegistry.get(spec.jobId)?.let {
                    editConversionRegistry.publish(it.copy(state = EditConversionJobState.FAILED, errorDetail = msg))
                }
                notificationController.recordAndNotify(
                    sessionId = spec.jobId,
                    percent = 0,
                    detail = context.getString(R.string.neural_tts_m4b_job_detail_failed, msg),
                    isForeground = false,
                    forceFlush = true
                )
                notificationController.endSession(spec.jobId)
            }
        }
    }

    private suspend fun runPipeline(
        spec: NeuralM4bJobSpec,
        explicitTargetUri: Uri?,
        onProgress: suspend (percent: Int, detail: String) -> Unit
    ): Uri {
        val dir = jobDir(spec.jobId).apply { mkdirs() }
        val checkpointFile = File(dir, "checkpoint.json")
        val (title, chapters, coverBytes) = extractChaptersAndCover(spec.sourceUri, spec.sourceFileName, dir)
        require(chapters.isNotEmpty()) { context.getString(R.string.reader_m4b_no_text_error) }

        val effectiveTitle = spec.options.outputTitle.ifBlank { title }.ifBlank { "Audiobook" }
        val checkpoint = loadCheckpoint(checkpointFile)
        val encodedFiles = ArrayList<File>(chapters.size)
        val chapterDurations = ArrayList<Pair<String, Long>>(chapters.size)
        val captionSpans = ArrayList<TimedCaptionSpan>()
        var globalCursorMs = 0L

        chapters.forEachIndexed { idx, ch ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val encodedOut = File(dir, "ch_${String.format(Locale.US, "%04d", idx)}.${spec.options.codec.tempExt}")
            val cachedDur = checkpoint.durationsByIdx[idx]
            if (encodedOut.exists() && encodedOut.length() > 128L && cachedDur != null && cachedDur > 0L) {
                encodedFiles += encodedOut
                chapterDurations += ch.title to cachedDur
                globalCursorMs += cachedDur
                return@forEachIndexed
            }

            val pct = ((idx.toFloat() / chapters.size.toFloat()) * 85f).toInt().coerceIn(0, 85)
            val detail = context.getString(R.string.neural_tts_m4b_job_detail_chapter, idx + 1, chapters.size, ch.title)
            onProgress(pct, detail)

            val chunks = NeuralTtsTextChunkerAndPhonemizer.chunkParagraphs(ch.paragraphs)
            if (chunks.isEmpty()) return@forEachIndexed

            val wavFile = File(dir, "ch_${String.format(Locale.US, "%04d", idx)}.wav")
            var sampleRate = spec.options.voice.sampleRateHz
            var totalDataBytes = 0L
            var chapterMs = 0L

            BufferedOutputStream(FileOutputStream(wavFile)).use { bos ->
                bos.write(ByteArray(44)) // reserve WAV header
                for (chunk in chunks) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val pcm = ttsEngine.synthesizeChunk(chunk, spec.options.voice, spec.options.speed)
                    if (pcm.pcm16.isNotEmpty()) {
                        sampleRate = pcm.sampleRateHz
                        FfmetadataAndSidecarBuilder.writePcm16Samples(bos, pcm.pcm16)
                        totalDataBytes += pcm.pcm16.size.toLong() * 2L
                        val dur = pcm.durationMs
                        captionSpans += TimedCaptionSpan(
                            index = captionSpans.size + 1,
                            text = chunk.text,
                            startMs = globalCursorMs + chapterMs,
                            endMs = globalCursorMs + chapterMs + dur,
                            audioFileRef = "$effectiveTitle.m4b"
                        )
                        chapterMs += dur
                    }
                }
            }
            if (totalDataBytes <= 0L) {
                runCatching { wavFile.delete() }
                return@forEachIndexed
            }
            FfmetadataAndSidecarBuilder.writeMonoPcm16WavHeader(wavFile, sampleRate, totalDataBytes)

            val encSession = FFmpegKit.executeWithArguments(
                arrayOf("-y", "-i", wavFile.absolutePath, "-c:a", spec.options.codec.ffmpegCodec, "-b:a", spec.options.codec.bitrateArg, encodedOut.absolutePath)
            )
            runCatching { wavFile.delete() }
            if (!ReturnCode.isSuccess(encSession.returnCode) || !encodedOut.exists()) {
                error("FFmpeg chapter encode failed for chapter ${idx + 1}.")
            }

            encodedFiles += encodedOut
            chapterDurations += ch.title to chapterMs
            globalCursorMs += chapterMs
            checkpoint.durationsByIdx[idx] = chapterMs
            saveCheckpoint(checkpointFile, checkpoint)
            editConversionRegistry.get(spec.jobId)?.let { cur ->
                editConversionRegistry.publish(cur.copy(unitsDone = idx + 1, unitsTotal = chapters.size, percent = pct))
            }
        }

        require(encodedFiles.isNotEmpty()) { context.getString(R.string.reader_m4b_no_text_error) }
        onProgress(90, context.getString(R.string.neural_tts_m4b_job_detail_muxing))

        val concatList = File(dir, "concat.txt")
        concatList.writeText(encodedFiles.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" }, Charsets.UTF_8)

        val chapterSpans = FfmetadataAndSidecarBuilder.accumulateChapterSpans(chapterDurations)
        val ffmetaFile = File(dir, "chapters.ffmeta")
        ffmetaFile.writeText(FfmetadataAndSidecarBuilder.buildFfmetadata(effectiveTitle, chapterSpans), Charsets.UTF_8)

        val coverFile = coverBytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            File(dir, "cover.jpg").apply { writeBytes(bytes) }
        }
        val finalM4b = File(dir, "${effectiveTitle.replace(Regex("[^A-Za-z0-9._ -]"), "_")}.m4b")
        val muxArgs = buildList {
            addAll(listOf("-y", "-f", "concat", "-safe", "0", "-i", concatList.absolutePath, "-i", ffmetaFile.absolutePath))
            if (coverFile != null) {
                addAll(listOf("-i", coverFile.absolutePath, "-map", "0:a", "-map", "2:v", "-map_metadata", "1", "-c:a", "copy", "-c:v", "copy", "-disposition:v:0", "attached_pic"))
            } else {
                addAll(listOf("-map", "0:a", "-map_metadata", "1", "-c:a", "copy"))
            }
            addAll(listOf("-f", "ipod", finalM4b.absolutePath))
        }.toTypedArray()

        val muxSession = FFmpegKit.executeWithArguments(muxArgs)
        if (!ReturnCode.isSuccess(muxSession.returnCode) || !finalM4b.exists()) {
            error("FFmpeg .m4b mux failed.")
        }

        val exportedUri = exportDestinationManager.exportFile(
            sourceFile = finalM4b,
            extension = "m4b",
            mimeType = "audio/mp4",
            filenameContext = ExportFilenameContext(originalName = effectiveTitle, codec = spec.options.codec.name, tool = "neural_tts"),
            explicitTargetUri = explicitTargetUri,
            explicitRelativePath = "Music/1337 Suite/Audiobooks",
            useDirectDisplayName = "$effectiveTitle.m4b"
        )

        if (spec.options.exportSrtSidecar && captionSpans.isNotEmpty()) {
            val srtFile = File(dir, "$effectiveTitle.srt").apply {
                writeText(FfmetadataAndSidecarBuilder.buildSrt(captionSpans), Charsets.UTF_8)
            }
            runCatching {
                exportDestinationManager.exportFile(
                    sourceFile = srtFile,
                    extension = "srt",
                    mimeType = "application/x-subrip",
                    filenameContext = ExportFilenameContext(originalName = effectiveTitle, tool = "neural_tts"),
                    explicitRelativePath = "Music/1337 Suite/Audiobooks",
                    useDirectDisplayName = "$effectiveTitle.srt",
                    notifyCompletionHooks = false,
                    recordInTransferRegistry = false
                )
            }
        }
        if (spec.options.exportSmilSidecar && captionSpans.isNotEmpty()) {
            val smilFile = File(dir, "$effectiveTitle.smil").apply {
                writeText(FfmetadataAndSidecarBuilder.buildSmil(effectiveTitle, "$effectiveTitle.m4b", captionSpans), Charsets.UTF_8)
            }
            runCatching {
                exportDestinationManager.exportFile(
                    sourceFile = smilFile,
                    extension = "smil",
                    mimeType = "application/smil+xml",
                    filenameContext = ExportFilenameContext(originalName = effectiveTitle, tool = "neural_tts"),
                    explicitRelativePath = "Music/1337 Suite/Audiobooks",
                    useDirectDisplayName = "$effectiveTitle.smil",
                    notifyCompletionHooks = false,
                    recordInTransferRegistry = false
                )
            }
        }

        val doneMsg = context.getString(R.string.neural_tts_m4b_job_detail_done, "$effectiveTitle.m4b", chapterSpans.size)
        onProgress(100, doneMsg)
        editConversionRegistry.get(spec.jobId)?.let { cur ->
            editConversionRegistry.publish(cur.copy(state = EditConversionJobState.COMPLETED, percent = 100, unitsDone = chapterSpans.size, unitsTotal = chapterSpans.size, activePath = doneMsg))
        }
        notificationController.endSession(spec.jobId)
        runCatching { dir.deleteRecursively() }
        return exportedUri
    }

    private suspend fun extractChaptersAndCover(
        sourceUri: Uri,
        fileName: String,
        workDir: File
    ): Triple<String, List<TtsChapterInput>, ByteArray?> {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val bytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
            ?: error("Could not open source document.")
        val baseTitle = fileName.substringBeforeLast('.').ifBlank { "Audiobook" }

        if (ext == "pdf") {
            val chapters = ArrayList<TtsChapterInput>()
            val pageCount = PdfBoxProEngine.withLoadedDocument(context, bytes) { it.numberOfPages }
            var tempPdf: File? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                for (p in 0 until pageCount) {
                    val spans = PdfBoxProEngine.extractPageTextAndBoxes(context, bytes, p)
                    var paras = spans.map { it.text.trim() }.filter { it.isNotEmpty() }
                    if (paras.isEmpty() && imageEngine != null) {
                        val r = renderer ?: run {
                            val f = File(workDir, "ocr_fallback_${UUID.randomUUID().toString().take(8)}.pdf").apply {
                                writeBytes(bytes)
                            }
                            tempPdf = f
                            val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                            pfd = fd
                            PdfRenderer(fd).also { renderer = it }
                        }
                        if (p in 0 until r.pageCount) {
                            val page = r.openPage(p)
                            var bmp: Bitmap? = null
                            try {
                                val scale = (1600f / maxOf(page.width, page.height).coerceAtLeast(1)).coerceIn(1f, 3f)
                                val w = (page.width * scale).toInt().coerceAtLeast(1)
                                val h = (page.height * scale).toInt().coerceAtLeast(1)
                                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                                    eraseColor(Color.WHITE)
                                }
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                val ocr = imageEngine.recognizeTextFromBitmap(bmp, recycleInput = false).getOrNull()
                                val text = ocr?.fullText?.trim().orEmpty()
                                if (text.isNotEmpty()) {
                                    paras = text.split(Regex("""\r?\n\s*\r?\n""")).map { it.trim() }.filter { it.isNotEmpty() }
                                }
                            } finally {
                                bmp?.let { if (!it.isRecycled) it.recycle() }
                                page.close()
                            }
                        }
                    }
                    if (paras.isNotEmpty()) {
                        chapters += TtsChapterInput(index = p, title = "Page ${p + 1}", paragraphs = paras)
                    }
                }
            } finally {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
                runCatching { tempPdf?.delete() }
            }
            return Triple(baseTitle, chapters, null)
        }

        if (ext == "txt") {
            val text = bytes.toString(Charsets.UTF_8)
            val paras = text.split(Regex("""\r?\n\s*\r?\n""")).map { it.trim() }.filter { it.isNotEmpty() }
            return Triple(baseTitle, if (paras.isEmpty()) emptyList() else listOf(TtsChapterInput(0, baseTitle, paras)), null)
        }

        val bundle = RichAstParsersExtra.parseToBundle(context, ext, fileName, bytes)
        val book = bundle.book
        val chapters = book.chapters.mapIndexedNotNull { idx, ch ->
            val paras = ch.blocks.mapNotNull { block ->
                when (block) {
                    is RichDocumentBlock.Heading -> block.runs.joinToString("") { it.text }.trim()
                    is RichDocumentBlock.Paragraph -> block.runs.joinToString("") { it.text }.trim()
                    is RichDocumentBlock.BlockQuote -> block.blocks.filterIsInstance<RichDocumentBlock.Paragraph>()
                        .joinToString(" ") { p -> p.runs.joinToString("") { it.text }.trim() }
                    is RichDocumentBlock.ListBlock -> block.items.joinToString(". ") { it.plainText.trim() }
                    else -> null
                }
            }.filter { it.isNotBlank() }
            if (paras.isEmpty()) null else TtsChapterInput(idx, ch.title.ifBlank { "Chapter ${idx + 1}" }, paras)
        }
        return Triple(book.title.ifBlank { baseTitle }, chapters, book.coverImageBytes)
    }

    private fun jobDir(jobId: String): File = File(context.cacheDir, "neural_m4b_jobs/$jobId")

    private class Checkpoint(val durationsByIdx: LinkedHashMap<Int, Long> = LinkedHashMap())

    private fun loadCheckpoint(file: File): Checkpoint {
        val cp = Checkpoint()
        if (!file.exists()) return cp
        runCatching {
            val arr = ImmichJson.parseObjectOrNull(file.readText(Charsets.UTF_8))?.array("done") ?: return@runCatching
            for (obj in arr.objects()) {
                val idx = obj.int("idx") ?: continue
                val durMs = obj.long("durMs") ?: continue
                cp.durationsByIdx[idx] = durMs
            }
        }
        return cp
    }

    private fun saveCheckpoint(file: File, cp: Checkpoint) {
        runCatching {
            val items = cp.durationsByIdx.map { (k, v) -> ImmichJson.obj("idx" to k, "durMs" to v) }
            file.writeText(ImmichJson.stringify(ImmichJson.obj("done" to ImmichJson.arr(items))), Charsets.UTF_8)
        }
    }
}
