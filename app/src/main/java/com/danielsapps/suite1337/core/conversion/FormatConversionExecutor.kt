package com.danielsapps.suite1337.core.conversion

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import com.danielsapps.suite1337.core.conversion.engines.ComicAndArchiveTranscoderEngine
import com.danielsapps.suite1337.core.conversion.engines.ExtractedAttachment
import com.danielsapps.suite1337.core.conversion.engines.HeadlessMediaConversionEngine
import com.danielsapps.suite1337.core.conversion.engines.IconFontAndLutConverters
import com.danielsapps.suite1337.core.conversion.engines.RichAstParsersExtra
import com.danielsapps.suite1337.core.conversion.engines.RichAstWritersEngine
import com.danielsapps.suite1337.core.conversion.engines.StructuredDataConverterEngine
import com.danielsapps.suite1337.core.conversion.engines.SvgVectorPdfConverter
import com.danielsapps.suite1337.core.conversion.engines.TimedTextAndPlaylistConverter
import com.danielsapps.suite1337.core.conversion.engines.TorrentPkiAndPimConverters
import com.danielsapps.suite1337.core.conversion.engines.WorkbookSheet
import com.danielsapps.suite1337.core.conversion.engines.XlsxAndSqliteConverterEngine
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.PdfAndScanToPptxConverter
import com.danielsapps.suite1337.core.pdf.toolkit.VerticalLongImageExporter
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Provider-agnostic execution engine for unified file-first format conversions across
 * Local, SD/SAF, SMB, SFTP, FTPS, WebDAV, Nextcloud, Cloud, and Cryptomator mounts.
 *
 * All scratch files live inside `cacheDir/conversion_scratch/` and are deleted in `finally {}`.
 * Ephemeral archive/PKI passphrases are fetched by key from `ArchiveManager.passwordStore`,
 * copied as `CharArray`, and zeroed deterministically in `finally {}`.
 */
class FormatConversionExecutor(
    private val context: Context,
    private val mountRegistry: MountRegistry,
    private val archiveManager: ArchiveManager,
    private val exportDestinationManager: ExportDestinationManager,
    private val imageTranscoder: ImageFormatTranscoder? = null,
    private val mediaJobRouter: MediaJobRouter,
    private val conversionNotificationController: EditConversionNotificationController? = null,
    private val fileUriResolver: (File) -> Uri = { Uri.fromFile(it) },
    private val ebookToM4bGeneratorProvider: (() -> com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator?)? = null,
    private val localAiImageEngineProvider: (() -> com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine?)? = null,
    private val soundFontPathProvider: () -> String? = { null }
) {
    private val mediaEngine by lazy {
        HeadlessMediaConversionEngine(context, imageTranscoder, mediaJobRouter, fileUriResolver, soundFontPathProvider)
    }

    private val _completionEvents = MutableSharedFlow<FormatConversionCompletionEvent>(extraBufferCapacity = 16)
    val completionEvents: SharedFlow<FormatConversionCompletionEvent> = _completionEvents.asSharedFlow()

    fun notifyCompletion(event: FormatConversionCompletionEvent) {
        _completionEvents.tryEmit(event)
    }

    suspend fun convertSingleSource(
        source: ConversionSourceRef,
        target: ConversionTargetDescriptor,
        options: ConversionOptions,
        parentNotificationSessionId: String? = null,
        batchId: String? = null,
        onProgress: (Int) -> Unit = {}
    ): ConversionItemResult = withContext(Dispatchers.IO) {
        val convCtrl = conversionNotificationController
        val ownedSessionId = if (convCtrl != null) {
            val existingOuter = parentNotificationSessionId
                ?: convCtrl.findActiveSessionId(batchId = batchId, sourceUri = source.uriString, targetId = target.id)
            if (existingOuter != null) {
                convCtrl.startOrAdoptSession("conv:${source.displayName}:${target.id}", source.displayName, batchId = batchId ?: existingOuter, sourceUri = source.uriString, targetId = target.id)
                null
            } else {
                "conv:${UUID.randomUUID()}".also { sid ->
                    convCtrl.startOrAdoptSession(sid, source.displayName, batchId = batchId ?: sid, sourceUri = source.uriString, targetId = target.id)
                }
            }
        } else null
        val effectiveSessionId = parentNotificationSessionId
            ?: convCtrl?.findActiveSessionId(batchId = batchId, sourceUri = source.uriString, targetId = target.id)
            ?: ownedSessionId
        fun emitConvProgress(pct: Int) {
            if (effectiveSessionId != null && convCtrl != null) {
                convCtrl.recordAndNotify(effectiveSessionId, pct, source.displayName, isForeground = false)
            }
            onProgress(pct)
        }
        val scratchRoot = File(context.cacheDir, "conversion_scratch").apply { mkdirs() }
        val itemStage = File(scratchRoot, "job_${UUID.randomUUID()}").apply { mkdirs() }
        val rawPwd = options.ephemeralSecretKey?.let { key ->
            archiveManager.passwordStore.getPassword(key)
        }
        val pwdCopy = rawPwd?.copyOf()
        val extraOutputs = mutableListOf<File>()
        val extraOutputNames = mutableListOf<Pair<String, String>>() // fileName to mimeType

        try {
            emitConvProgress(5)
            val sourceExt = source.compoundExtension
            val stem = ConversionSourceRef.stripCompoundExtension(source.displayName)
            val stagedInput = stageInputFromProvider(source, itemStage, sourceExt)
            emitConvProgress(15)

            val outputFileName = buildOutputFileName(stem, target, sourceExt)
            val primaryOut = File(itemStage, outputFileName)

            when (target.id) {
                // ---- Images & RAW & .1337layers -> PNG / WebP / JPG / PDF / PSD ----
                FormatConversionRegistry.IMG_JPG, FormatConversionRegistry.IMG_PNG, FormatConversionRegistry.IMG_WEBP,
                FormatConversionRegistry.IMG_AVIF, FormatConversionRegistry.IMG_PDF, FormatConversionRegistry.IMG_PSD -> {
                    if (sourceExt == com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec.EXTENSION || target.id == FormatConversionRegistry.IMG_PSD) {
                        com.danielsapps.suite1337.core.studio.layers.LayerProjectConversionAdapter.convertViaFormatRegistry(
                            context, stagedInput, sourceExt, target.id, options.quality, primaryOut, imageTranscoder
                        )
                    } else {
                        val imageInput = if (sourceExt in FormatConversionRegistry.ICON_EXTS) {
                            val raw = stagedInput.readBytes()
                            val pngBytes = if (sourceExt == "icns") IconFontAndLutConverters.extractLargestImageFromIcns(raw) else IconFontAndLutConverters.extractLargestImageFromIco(raw)
                            File(itemStage, "extracted_icon.png").apply { writeBytes(pngBytes) }
                        } else stagedInput
                        val inputExt = if (imageInput !== stagedInput) "png" else sourceExt
                        mediaEngine.convertImageOrRaw(imageInput, inputExt, target.id, options, primaryOut) { p -> onProgress(15 + (p * 70) / 100) }
                    }
                }

                // ---- Vector SVG -> True Scalable Vector PDF ----
                FormatConversionRegistry.SVG_VECTOR_PDF -> {
                    primaryOut.outputStream().buffered().use { out ->
                        SvgVectorPdfConverter.convertSvgBytesToVectorPdf(context, stagedInput.readBytes(), out)
                    }
                }

                // ---- Multi-size ICO / ICNS <-> PNG ----
                FormatConversionRegistry.ICON_ICO -> {
                    val decodedInput = if (sourceExt == "icns") {
                        File(itemStage, "icns_extracted.png").apply {
                            writeBytes(IconFontAndLutConverters.extractLargestImageFromIcns(stagedInput.readBytes()))
                        }
                    } else stagedInput
                    val decodedExt = if (decodedInput !== stagedInput) "png" else sourceExt
                    val bmp = mediaEngine.decodeBitmapForIconOrComic(decodedInput, decodedExt, maxDimensionPx = 512)
                    try {
                        val frames = options.icoSizes.distinct().sorted().filter { it in 16..256 }.map { sz ->
                            sz to scaleBitmapToPngBytes(bmp, sz)
                        }
                        primaryOut.writeBytes(IconFontAndLutConverters.buildIcoFromPngFrames(frames))
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
                FormatConversionRegistry.ICON_ICNS -> {
                    val decodedInput = if (sourceExt == "ico") {
                        File(itemStage, "ico_extracted.png").apply {
                            writeBytes(IconFontAndLutConverters.extractLargestImageFromIco(stagedInput.readBytes()))
                        }
                    } else stagedInput
                    val decodedExt = if (decodedInput !== stagedInput) "png" else sourceExt
                    val bmp = mediaEngine.decodeBitmapForIconOrComic(decodedInput, decodedExt, maxDimensionPx = 512)
                    try {
                        val sizes = listOf(16, 32, 64, 128, 256).map { sz -> sz to scaleBitmapToPngBytes(bmp, sz) }
                        primaryOut.writeBytes(IconFontAndLutConverters.buildIcnsFromPngFrames(sizes))
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
                FormatConversionRegistry.ICON_PNG -> {
                    val raw = stagedInput.readBytes()
                    val pngBytes = if (sourceExt == "icns") {
                        IconFontAndLutConverters.extractLargestImageFromIcns(raw)
                    } else {
                        IconFontAndLutConverters.extractLargestImageFromIco(raw)
                    }
                    primaryOut.writeBytes(pngBytes)
                }

                // ---- Video & Audio ----
                FormatConversionRegistry.VID_GIF,
                FormatConversionRegistry.VID_WEBP,
                FormatConversionRegistry.VID_MP4_REMUX,
                FormatConversionRegistry.VID_MP3,
                FormatConversionRegistry.VID_FLAC,
                FormatConversionRegistry.VID_WAV,
                FormatConversionRegistry.VID_M4A,
                FormatConversionRegistry.VID_OPUS,
                FormatConversionRegistry.AUD_MP3,
                FormatConversionRegistry.AUD_M4A,
                FormatConversionRegistry.AUD_OPUS,
                FormatConversionRegistry.AUD_WAV,
                FormatConversionRegistry.AUD_FLAC -> {
                    mediaEngine.convertVideoOrAudio(stagedInput, target.id, options, primaryOut) { p ->
                        onProgress(15 + (p * 70) / 100)
                    }
                }

                // ---- Rich-AST E-Books, Office, Email, Slides, XPS & Apple iWork ----
                FormatConversionRegistry.DOC_EPUB3 -> primaryOut.outputStream().buffered().use { out ->
                    RichAstWritersEngine.writeEpub3(RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes()).book, out)
                }
                FormatConversionRegistry.DOC_DOCX -> primaryOut.outputStream().buffered().use { out ->
                    if (sourceExt == "pdf" || sourceExt in FormatConversionRegistry.IMAGE_EXTS || sourceExt in FormatConversionRegistry.RAW_EXTS) {
                        com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer.convertStagedPdfOrImageToDocx(
                            context, sourceExt, stagedInput, pwdCopy, stem, localAiImageEngineProvider?.invoke(),
                            { mediaEngine.decodeBitmapForIconOrComic(stagedInput, sourceExt, maxDimensionPx = 2000) }, out
                        ) { d, t -> emitConvProgress(15 + (d * 75) / t.coerceAtLeast(1)) }
                    } else RichAstWritersEngine.writeDocx(RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes()).book, out)
                }
                FormatConversionRegistry.DOC_XLSX -> primaryOut.outputStream().buffered().use { out ->
                    com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer.convertStagedPdfOrImageToXlsx(
                        context, sourceExt, stagedInput, pwdCopy, localAiImageEngineProvider?.invoke(),
                        { mediaEngine.decodeBitmapForIconOrComic(stagedInput, sourceExt, maxDimensionPx = 2000) }, out
                    ) { d, t -> emitConvProgress(15 + (d * 75) / t.coerceAtLeast(1)) }
                }
                FormatConversionRegistry.DOC_PPTX -> primaryOut.outputStream().buffered().use { out ->
                    PdfAndScanToPptxConverter.convertPdfBytesToPptx(context, stagedInput.readBytes(), pwdCopy, stem, localAiImageEngine = localAiImageEngineProvider?.invoke(), outputStream = out) { d, t -> emitConvProgress(15 + (d * 75) / t.coerceAtLeast(1)) }
                }
                FormatConversionRegistry.DOC_LONG_JPG, FormatConversionRegistry.DOC_LONG_PNG, FormatConversionRegistry.DOC_LONG_WEBP -> VerticalLongImageExporter.renderPdfFileToLongImage(
                    stagedInput, if (target.id == FormatConversionRegistry.DOC_LONG_PNG) LongImageFormat.PNG else if (target.id == FormatConversionRegistry.DOC_LONG_WEBP) LongImageFormat.WEBP else LongImageFormat.JPG,
                    options.longImageWidthCapPx, options.longImageDividerHairline, primaryOut
                ) { d, t -> emitConvProgress(15 + (d * 75) / t.coerceAtLeast(1)) }
                FormatConversionRegistry.DOC_PDF, FormatConversionRegistry.EML_PDF, FormatConversionRegistry.SLIDE_PDF -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    primaryOut.outputStream().buffered().use { out -> RichAstWritersEngine.writeBookmarkedPdf(context, bundle.book, out, pdfA2b = options.pdfA2b) }
                    if (target.id == FormatConversionRegistry.EML_PDF && options.extractEmailAttachments) stageExtractedAttachments(bundle.attachments, itemStage, extraOutputs, extraOutputNames)
                }
                FormatConversionRegistry.DOC_PDFA2B -> primaryOut.outputStream().buffered().use { out ->
                    RichAstWritersEngine.writeBookmarkedPdf(context, RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes()).book, out, pdfA2b = true)
                }
                FormatConversionRegistry.DOC_MD -> primaryOut.writeText(RichAstWritersEngine.writeMarkdown(RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes()).book), StandardCharsets.UTF_8)
                FormatConversionRegistry.DOC_HTML, FormatConversionRegistry.EML_HTML -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    primaryOut.writeText(RichAstWritersEngine.writeHtml(bundle.book), StandardCharsets.UTF_8)
                    if (target.id == FormatConversionRegistry.EML_HTML && options.extractEmailAttachments) stageExtractedAttachments(bundle.attachments, itemStage, extraOutputs, extraOutputNames)
                }
                FormatConversionRegistry.DOC_TXT, FormatConversionRegistry.EML_TXT -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    primaryOut.writeText(RichAstWritersEngine.writePlainText(bundle.book), StandardCharsets.UTF_8)
                    if (target.id == FormatConversionRegistry.EML_TXT && options.extractEmailAttachments) stageExtractedAttachments(bundle.attachments, itemStage, extraOutputs, extraOutputNames)
                }
                FormatConversionRegistry.DOC_NEURAL_M4B -> {
                    val generator = ebookToM4bGeneratorProvider?.invoke()
                        ?: throw IOException("Neural audiobook generator unavailable.")
                    val outUri = generator.generateBlocking(
                        sourceUri = Uri.fromFile(stagedInput),
                        sourceFileName = source.displayName,
                        options = com.danielsapps.suite1337.core.ai.local.tts.NeuralM4bExportOptions(
                            outputTitle = stem,
                            voice = com.danielsapps.suite1337.core.ai.local.tts.NeuralTtsVoice.fromId(options.neuralTtsVoiceId),
                            speed = options.neuralTtsSpeed,
                            codec = com.danielsapps.suite1337.core.ai.local.tts.NeuralAudiobookCodec.fromStored(options.neuralTtsCodec),
                            exportSrtSidecar = options.neuralTtsExportSrt,
                            exportSmilSidecar = options.neuralTtsExportSmil
                        ),
                        onProgress = { pct, _ -> emitConvProgress(15 + (pct * 80) / 100) }
                    )
                    emitConvProgress(100)
                    return@withContext ConversionItemResult(
                        source = source,
                        primaryOutputUriString = outUri.toString(),
                        outputDisplayName = outputFileName
                    )
                }
                FormatConversionRegistry.SLIDE_NOTES_MD -> primaryOut.writeText(
                    RichAstWritersEngine.writeSpeakerNotesMarkdown(stem, RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes()).slides),
                    StandardCharsets.UTF_8
                )
                FormatConversionRegistry.SLIDE_PNG_DECK -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    val slides = bundle.slides.ifEmpty { throw IOException("No slides detected in presentation.") }
                    slides.forEachIndexed { idx, slide ->
                        coroutineContext.ensureActive()
                        val bytes = RichAstWritersEngine.renderSlideToPngBytes(slide)
                        val name = "slide_${(idx + 1).toString().padStart(3, '0')}.png"
                        val outF = if (idx == 0) primaryOut else File(itemStage, name)
                        outF.writeBytes(bytes)
                        if (idx > 0) {
                            extraOutputs += outF
                            extraOutputNames += name to "image/png"
                        }
                    }
                }
                FormatConversionRegistry.IWORK_PREVIEW_PDF -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    val pdfBytes = bundle.iWorkPreviewPdfBytes
                        ?: throw IOException("No QuickLook/Preview.pdf found inside iWork file.")
                    primaryOut.writeBytes(pdfBytes)
                }
                FormatConversionRegistry.IWORK_MEDIA_BUNDLE -> {
                    val bundle = RichAstParsersExtra.parseToBundle(context, sourceExt, source.displayName, stagedInput.readBytes())
                    if (bundle.attachments.isEmpty()) throw IOException("No embedded media found inside iWork archive.")
                    bundle.attachments.forEachIndexed { idx, att ->
                        val outF = if (idx == 0) primaryOut else File(itemStage, att.fileName)
                        outF.writeBytes(att.bytes)
                        if (idx > 0) {
                            extraOutputs += outF
                            extraOutputNames += att.fileName to att.mimeType
                        }
                    }
                }

                // ---- Comics & Streaming Archive Transcoder ----
                FormatConversionRegistry.COMIC_CBZ -> {
                    ComicAndArchiveTranscoderEngine.repackComicToCbz(
                        context = context,
                        sourceFile = stagedInput,
                        sourceExt = sourceExt,
                        options = options,
                        outputFile = primaryOut,
                        scratchDir = itemStage,
                        password = pwdCopy,
                        pageTranscoder = mediaEngine::transcodeComicPageBytes,
                        onProgress = { p -> onProgress(15 + (p * 70) / 100) }
                    )
                }
                FormatConversionRegistry.ARCH_ZIP,
                FormatConversionRegistry.ARCH_7Z,
                FormatConversionRegistry.ARCH_TAR_ZST -> {
                    ComicAndArchiveTranscoderEngine.transcodeArchive(
                        sourceFile = stagedInput,
                        sourceExt = sourceExt,
                        targetId = target.id,
                        options = options,
                        outputFile = primaryOut,
                        scratchDir = itemStage,
                        sourcePassword = null,
                        outputPassword = pwdCopy,
                        onProgress = { p -> onProgress(15 + (p * 70) / 100) }
                    )
                }

                // ---- Timed Text & Playlists ----
                FormatConversionRegistry.SUB_SRT,
                FormatConversionRegistry.SUB_VTT,
                FormatConversionRegistry.SUB_ASS,
                FormatConversionRegistry.SUB_LRC,
                FormatConversionRegistry.SUB_WHISPER_JSON,
                FormatConversionRegistry.SUB_SMIL,
                FormatConversionRegistry.SUB_TXT -> {
                    val converted = TimedTextAndPlaylistConverter.convertTimedText(
                        raw = stagedInput.readText(StandardCharsets.UTF_8),
                        sourceExt = sourceExt,
                        targetId = target.id,
                        options = options
                    )
                    primaryOut.writeText(converted, StandardCharsets.UTF_8)
                }
                FormatConversionRegistry.PL_M3U8,
                FormatConversionRegistry.PL_PLS,
                FormatConversionRegistry.PL_XSPF -> {
                    val converted = TimedTextAndPlaylistConverter.convertPlaylist(
                        raw = stagedInput.readText(StandardCharsets.UTF_8),
                        sourceExt = sourceExt,
                        targetId = target.id,
                        options = options
                    )
                    primaryOut.writeText(converted, StandardCharsets.UTF_8)
                }

                // ---- SMS, MMS, RCS & Call Log SyncTech Backup Exports ----
                FormatConversionRegistry.TELEPHONY_PDF,
                FormatConversionRegistry.TELEPHONY_HTML,
                FormatConversionRegistry.TELEPHONY_CSV,
                FormatConversionRegistry.TELEPHONY_JSON -> {
                    com.danielsapps.suite1337.core.backup.telephony.TelephonyConversationExporter.convertStagedBackup(
                        context = context,
                        stagedFile = stagedInput,
                        targetId = target.id,
                        passphrase = pwdCopy,
                        archiveManager = archiveManager,
                        outFile = primaryOut
                    )
                }

                // ---- Structured Data, Pure-ZIP XLSX & SQLite ----
                FormatConversionRegistry.DATA_CSV,
                FormatConversionRegistry.DATA_TSV,
                FormatConversionRegistry.DATA_JSON,
                FormatConversionRegistry.DATA_JSONL,
                FormatConversionRegistry.DATA_YAML,
                FormatConversionRegistry.DATA_TOML,
                FormatConversionRegistry.DATA_XML -> {
                    val text = if (sourceExt == "xlsx") {
                        val sheets = XlsxAndSqliteConverterEngine.readXlsxSheets(stagedInput.readBytes())
                        val value = XlsxAndSqliteConverterEngine.sheetsToStructuredValue(sheets)
                        StructuredDataConverterEngine.convertText(
                            raw = StructuredDataConverterEngine.serializeJson(value, pretty = true),
                            sourceExt = "json",
                            targetId = target.id
                        )
                    } else {
                        StructuredDataConverterEngine.convertText(
                            raw = stagedInput.readText(StandardCharsets.UTF_8),
                            sourceExt = sourceExt,
                            targetId = target.id
                        )
                    }
                    primaryOut.writeText(text, StandardCharsets.UTF_8)
                }
                FormatConversionRegistry.DATA_XLSX -> {
                    val sheets = if (sourceExt in FormatConversionRegistry.SQLITE_EXTS) {
                        XlsxAndSqliteConverterEngine.readSqliteToSheets(stagedInput)
                    } else {
                        val value = StructuredDataConverterEngine.parse(stagedInput.readText(StandardCharsets.UTF_8), sourceExt)
                        val (h, r) = StructuredDataConverterEngine.toTableRows(value)
                        listOf(WorkbookSheet(stem.take(31).ifBlank { "Sheet1" }, h, r))
                    }
                    primaryOut.outputStream().buffered().use { out ->
                        XlsxAndSqliteConverterEngine.writeXlsxSheets(sheets, out)
                    }
                }
                FormatConversionRegistry.DATA_SQLITE -> {
                    val sheets = if (sourceExt == "xlsx") {
                        XlsxAndSqliteConverterEngine.readXlsxSheets(stagedInput.readBytes())
                    } else {
                        val value = StructuredDataConverterEngine.parse(stagedInput.readText(StandardCharsets.UTF_8), sourceExt)
                        val (h, r) = StructuredDataConverterEngine.toTableRows(value)
                        listOf(WorkbookSheet(XlsxAndSqliteConverterEngine.sanitizeSqlIdentifier(stem), h, r))
                    }
                    XlsxAndSqliteConverterEngine.importSheetsIntoSqlite(sheets, primaryOut)
                }
                FormatConversionRegistry.SQLITE_SQL_DUMP -> {
                    primaryOut.outputStream().buffered().use { out ->
                        XlsxAndSqliteConverterEngine.exportSqliteToSqlDump(stagedInput, out)
                    }
                }
                FormatConversionRegistry.SQLITE_CSV,
                FormatConversionRegistry.SQLITE_JSON -> {
                    val sheets = XlsxAndSqliteConverterEngine.readSqliteToSheets(stagedInput)
                    val value = XlsxAndSqliteConverterEngine.sheetsToStructuredValue(sheets)
                    val outText = if (target.id == FormatConversionRegistry.SQLITE_CSV) {
                        StructuredDataConverterEngine.serializeDelimited(value, ',')
                    } else {
                        StructuredDataConverterEngine.serializeJson(value, pretty = true) + "\n"
                    }
                    primaryOut.writeText(outText, StandardCharsets.UTF_8)
                }
                FormatConversionRegistry.SQLITE_XLSX -> {
                    val sheets = XlsxAndSqliteConverterEngine.readSqliteToSheets(stagedInput)
                    primaryOut.outputStream().buffered().use { out ->
                        XlsxAndSqliteConverterEngine.writeXlsxSheets(sheets, out)
                    }
                }

                // ---- Fonts (.ttf/.otf <-> .woff v1, .ttc unpack) ----
                FormatConversionRegistry.FONT_WOFF ->
                    primaryOut.writeBytes(IconFontAndLutConverters.sfntToWoff(stagedInput.readBytes()))
                FormatConversionRegistry.FONT_TTF ->
                    primaryOut.writeBytes(IconFontAndLutConverters.woffToSfnt(stagedInput.readBytes()))
                FormatConversionRegistry.FONT_TTC_UNPACK -> {
                    val unpacked = IconFontAndLutConverters.unpackTtcCollection(stagedInput.readBytes(), stem)
                    if (unpacked.isEmpty()) throw IOException("No fonts found in TTC collection.")
                    unpacked.forEachIndexed { idx, (name, bytes) ->
                        val outF = if (idx == 0) primaryOut else File(itemStage, name)
                        outF.writeBytes(bytes)
                        if (idx > 0) {
                            extraOutputs += outF
                            extraOutputNames += name to "font/${name.substringAfterLast('.', "ttf")}"
                        }
                    }
                }

                // ---- Torrent <-> Magnet & Checksum Sidecars ----
                FormatConversionRegistry.TORRENT_MAGNET ->
                    primaryOut.writeText(
                        TorrentPkiAndPimConverters.torrentBytesToMagnetUri(stagedInput.readBytes()) + "\n",
                        StandardCharsets.UTF_8
                    )
                FormatConversionRegistry.MAGNET_TORRENT ->
                    primaryOut.writeBytes(
                        TorrentPkiAndPimConverters.magnetUriToTorrentStubBytes(stagedInput.readText(StandardCharsets.UTF_8))
                    )
                FormatConversionRegistry.CHECKSUM_SFV,
                FormatConversionRegistry.CHECKSUM_MD5,
                FormatConversionRegistry.CHECKSUM_SHA256 -> {
                    val algo = when (target.id) {
                        FormatConversionRegistry.CHECKSUM_SFV -> "sfv"
                        FormatConversionRegistry.CHECKSUM_MD5 -> "md5"
                        else -> "sha256"
                    }
                    val sidecar = stagedInput.inputStream().buffered().use { inp ->
                        TorrentPkiAndPimConverters.generateChecksumSidecar(source.displayName, inp, algo)
                    }
                    primaryOut.writeText(sidecar, StandardCharsets.UTF_8)
                }

                // ---- Color LUTs (.cube <-> .3dl <-> HaldCLUT .png) ----
                FormatConversionRegistry.LUT_CUBE,
                FormatConversionRegistry.LUT_3DL,
                FormatConversionRegistry.LUT_HALD_CLUT -> {
                    val table = if (sourceExt == "png") {
                        IconFontAndLutConverters.decodeHaldClutPngToLut(stagedInput.readBytes(), stem)
                    } else {
                        IconFontAndLutConverters.parseLut(stagedInput.readText(StandardCharsets.UTF_8), sourceExt, stem)
                    }
                    when (target.id) {
                        FormatConversionRegistry.LUT_CUBE ->
                            primaryOut.writeText(IconFontAndLutConverters.formatCube(table), StandardCharsets.UTF_8)
                        FormatConversionRegistry.LUT_3DL ->
                            primaryOut.writeText(IconFontAndLutConverters.format3dl(table), StandardCharsets.UTF_8)
                        FormatConversionRegistry.LUT_HALD_CLUT -> {
                            val square = IconFontAndLutConverters.resampleLutToSquareHaldSize(table, 16)
                            primaryOut.writeBytes(IconFontAndLutConverters.encodeHaldClutPng(square))
                        }
                    }
                }

                // ---- PKI Certificates ----
                FormatConversionRegistry.PKI_PEM,
                FormatConversionRegistry.PKI_DER,
                FormatConversionRegistry.PKI_P12 -> {
                    val converted = TorrentPkiAndPimConverters.convertCertificate(
                        inputBytes = stagedInput.readBytes(),
                        sourceExt = sourceExt,
                        targetExt = target.outputExtension,
                        passphrase = pwdCopy?.copyOf()
                    )
                    primaryOut.writeBytes(converted)
                }

                // ---- PIM (.vcf / .ics <-> .csv / .json) ----
                FormatConversionRegistry.PIM_CSV,
                FormatConversionRegistry.PIM_JSON -> {
                    val raw = stagedInput.readText(StandardCharsets.UTF_8)
                    val asJson = target.id == FormatConversionRegistry.PIM_JSON
                    val outText = if (sourceExt == "ics") {
                        TorrentPkiAndPimConverters.convertIcs(raw, asJson)
                    } else {
                        TorrentPkiAndPimConverters.convertVcf(raw, asJson)
                    }
                    primaryOut.writeText(outText, StandardCharsets.UTF_8)
                }
                FormatConversionRegistry.PIM_VCF -> {
                    val value = StructuredDataConverterEngine.parse(stagedInput.readText(StandardCharsets.UTF_8), sourceExt)
                    primaryOut.writeText(TorrentPkiAndPimConverters.structuredToVcf(value), StandardCharsets.UTF_8)
                }
                FormatConversionRegistry.PIM_ICS -> {
                    val value = StructuredDataConverterEngine.parse(stagedInput.readText(StandardCharsets.UTF_8), sourceExt)
                    primaryOut.writeText(TorrentPkiAndPimConverters.structuredToIcs(value), StandardCharsets.UTF_8)
                }

                else -> throw IOException("Unsupported conversion target: ${target.id}")
            }

            if (!primaryOut.isFile || primaryOut.length() == 0L) {
                throw IOException("Conversion produced an empty output file.")
            }
            emitConvProgress(88)

            // Commit primary + optional extra attachments/bundle outputs back to provider or ExportDestinationManager
            val committed = commitOutputs(
                source = source,
                target = target,
                primaryFile = primaryOut,
                primaryName = outputFileName,
                extraFiles = extraOutputs.zip(extraOutputNames),
                options = options
            )
            emitConvProgress(100)
            committed
        } finally {
            ownedSessionId?.let { convCtrl?.endSession(it) }
            pwdCopy?.fill('\u0000')
            itemStage.deleteRecursively()
        }
    }

    private suspend fun stageInputFromProvider(
        source: ConversionSourceRef,
        stageDir: File,
        sourceExt: String
    ): File {
        val mountId = source.mountId
        val path = source.path
        if (source.isDirectory) {
            val outDir = File(stageDir, "src_folder").apply { mkdirs() }
            if (mountId != null && path != null) {
                val fs = mountRegistry.getFileSystem(mountId)
                    ?: throw IOException("Mount unavailable: $mountId")
                copyDirectoryFromFs(fs, path, outDir)
                return outDir
            }
            if (path != null && File(path).isDirectory) {
                return File(path)
            }
            throw IOException("Folder source is unavailable: ${source.displayName}")
        }

        val safeName = "input_${UUID.randomUUID().toString().take(8)}" + if (sourceExt.isNotEmpty()) ".$sourceExt" else ""
        val stagedFile = File(stageDir, safeName)

        val input: InputStream = when {
            mountId != null && path != null -> {
                val fs = mountRegistry.getFileSystem(mountId)
                    ?: throw IOException("Mount unavailable: $mountId")
                if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && File(path).isFile) {
                    return File(path)
                }
                fs.openInputStream(path)
            }
            path != null && File(path).isFile -> return File(path)
            else -> {
                val uri = Uri.parse(source.uriString)
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open input stream for ${source.displayName}")
            }
        }
        input.use { inp ->
            stagedFile.outputStream().buffered().use { out -> inp.copyTo(out, 64 * 1024) }
        }
        return stagedFile
    }

    private suspend fun copyDirectoryFromFs(fs: ExplorerFileSystem, dirPath: String, targetDir: File) {
        val children = fs.listDirectory(dirPath, includeHidden = false)
        for (child in children) {
            coroutineContext.ensureActive()
            if (child.isDirectory) continue
            val safe = ArchiveSecurityValidator.sanitizeEntryPathOrNull(child.name) ?: continue
            val dst = ArchiveSecurityValidator.resolveSafeLocalTarget(targetDir, safe)
            dst.parentFile?.mkdirs()
            fs.openInputStream(child.path).use { inp ->
                dst.outputStream().buffered().use { out -> inp.copyTo(out, 64 * 1024) }
            }
        }
    }

    private suspend fun commitOutputs(
        source: ConversionSourceRef,
        target: ConversionTargetDescriptor,
        primaryFile: File,
        primaryName: String,
        extraFiles: List<Pair<File, Pair<String, String>>>,
        options: ConversionOptions
    ): ConversionItemResult {
        val extraUris = mutableListOf<String>()
        val mountId = source.mountId
        val srcPath = source.path

        if (options.destinationMode == ConversionDestinationMode.SAME_FOLDER_AS_SOURCE &&
            mountId != null && srcPath != null
        ) {
            val fs = mountRegistry.getFileSystem(mountId)
            val mount = mountRegistry.getMount(mountId)
            if (fs != null && mount?.isReadOnly != true) {
                val parentPath = if (source.isDirectory) {
                    ExplorerPathUtils.parentPath(srcPath, fs.rootPath) ?: srcPath
                } else {
                    ExplorerPathUtils.parentPath(srcPath, fs.rootPath) ?: fs.rootPath
                }
                val finalPrimaryName = resolveUniqueNameInFs(fs, parentPath, primaryName)
                val destPath = ExplorerPathUtils.joinPath(parentPath, finalPrimaryName)
                fs.openOutputStream(destPath, target.outputMimeType, append = false).use { out ->
                    primaryFile.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
                    out.flush()
                }
                val createdLocalPaths = mutableListOf<String>()
                if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                    createdLocalPaths += destPath
                }

                if (extraFiles.isNotEmpty()) {
                    val bundleDirName = resolveUniqueNameInFs(fs, parentPath, "${ConversionSourceRef.stripCompoundExtension(source.displayName)}_assets")
                    val bundleNode = fs.createDirectory(parentPath, bundleDirName)
                    for ((file, meta) in extraFiles) {
                        val safeName = ArchiveSecurityValidator.sanitizeEntryPathOrNull(meta.first)
                            ?.substringAfterLast('/') ?: file.name
                        val childPath = ExplorerPathUtils.joinPath(bundleNode.path, safeName)
                        fs.openOutputStream(childPath, meta.second, append = false).use { out ->
                            file.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
                            out.flush()
                        }
                        extraUris += childPath
                        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) createdLocalPaths += childPath
                    }
                }
                if (createdLocalPaths.isNotEmpty()) {
                    runCatching {
                        MediaScannerConnection.scanFile(context, createdLocalPaths.toTypedArray(), null, null)
                    }
                }
                val statNode = runCatching { fs.stat(destPath) }.getOrNull()
                return ConversionItemResult(
                    source = source,
                    primaryOutputUriString = statNode?.uriString ?: destPath,
                    outputDisplayName = finalPrimaryName,
                    outputMountId = mountId,
                    outputPath = destPath,
                    extraOutputUris = extraUris
                )
            }
        }

        // Default ExportDestinationManager path (or fallback when source mount is read-only / content://)
        val outUri = exportDestinationManager.exportFile(
            sourceFile = primaryFile,
            extension = target.outputExtension,
            mimeType = target.outputMimeType,
            filenameContext = ExportFilenameContext(
                originalName = source.displayName,
                tool = "convert"
            ),
            useDirectDisplayName = primaryName,
            recordInTransferRegistry = false
        )
        for ((file, meta) in extraFiles) {
            runCatching {
                val u = exportDestinationManager.exportFile(
                    sourceFile = file,
                    extension = meta.first.substringAfterLast('.', "bin"),
                    mimeType = meta.second,
                    filenameContext = ExportFilenameContext(originalName = meta.first, tool = "convert"),
                    useDirectDisplayName = meta.first,
                    recordInTransferRegistry = false
                )
                extraUris += u.toString()
            }
        }
        return ConversionItemResult(
            source = source,
            primaryOutputUriString = outUri.toString(),
            outputDisplayName = primaryName,
            extraOutputUris = extraUris
        )
    }

    private suspend fun resolveUniqueNameInFs(fs: ExplorerFileSystem, parentPath: String, desired: String): String {
        val existing = runCatching {
            fs.listDirectory(parentPath, includeHidden = true).map { it.name.lowercase(Locale.US) }.toSet()
        }.getOrDefault(emptySet())
        if (desired.lowercase(Locale.US) !in existing) return desired
        val ext = ConversionSourceRef.extractCompoundExtension(desired)
        val stem = ConversionSourceRef.stripCompoundExtension(desired)
        var n = 1
        while (true) {
            val candidate = if (ext.isNotEmpty()) "${stem}_$n.$ext" else "${stem}_$n"
            if (candidate.lowercase(Locale.US) !in existing) return candidate
            n++
        }
    }

    private fun buildOutputFileName(stem: String, target: ConversionTargetDescriptor, sourceExt: String): String =
        when (target.id) {
            FormatConversionRegistry.TORRENT_MAGNET -> "$stem.magnet.txt"
            FormatConversionRegistry.CHECKSUM_SFV -> "$stem.$sourceExt.sfv".replace("..", ".")
            FormatConversionRegistry.CHECKSUM_MD5 -> "$stem.$sourceExt.md5".replace("..", ".")
            FormatConversionRegistry.CHECKSUM_SHA256 -> "$stem.$sourceExt.sha256".replace("..", ".")
            FormatConversionRegistry.VID_MP4_REMUX -> "${stem}_remux.mp4"
            FormatConversionRegistry.DOC_PDFA2B -> "${stem}_pdfa2b.pdf"
            FormatConversionRegistry.SLIDE_NOTES_MD -> "${stem}_notes.md"
            FormatConversionRegistry.SLIDE_PNG_DECK -> "${stem}_slide_001.png"
            FormatConversionRegistry.IWORK_PREVIEW_PDF -> "${stem}_preview.pdf"
            FormatConversionRegistry.IWORK_MEDIA_BUNDLE -> "${stem}_media_1"
            FormatConversionRegistry.FONT_TTC_UNPACK -> "${stem}_font_1.ttf"
            else -> "$stem.${target.outputExtension}"
        }

    private fun stageExtractedAttachments(
        attachments: List<ExtractedAttachment>,
        stageDir: File,
        extraOutputs: MutableList<File>,
        extraNames: MutableList<Pair<String, String>>
    ) {
        attachments.forEachIndexed { idx, att ->
            val safeName = ArchiveSecurityValidator.sanitizeEntryPathOrNull(att.fileName)
                ?.substringAfterLast('/') ?: "attachment_${idx + 1}.bin"
            val f = File(stageDir, "att_${idx}_$safeName")
            f.writeBytes(att.bytes)
            extraOutputs += f
            extraNames += safeName to att.mimeType
        }
    }

    private fun scaleBitmapToPngBytes(source: Bitmap, sizePx: Int): ByteArray {
        val scaled = Bitmap.createScaledBitmap(source, sizePx, sizePx, true)
        return try {
            ByteArrayOutputStream().use { bos ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
                bos.toByteArray()
            }
        } finally {
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
        }
    }
}
