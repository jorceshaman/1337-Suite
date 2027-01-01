package com.danielsapps.suite1337.core.studio.video

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

data class EditableMediaChapter(
    val title: String,
    val startMs: Long,
    val endMs: Long
)

data class ParsedFfmetadata(
    val globalTags: Map<String, String> = emptyMap(),
    val chapters: List<EditableMediaChapter> = emptyList()
)

/**
 * Pure-JVM `FFMETADATA1` parser, writer, and lossless `-c copy` remux command builder
 * supporting `.m4b`, `.m4a`, `.mp4`, and `.mkv` chapters without re-encoding media streams.
 */
object FfmetadataChapterCodec {

    fun unescape(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                when (next) {
                    'n' -> append('\n')
                    '\\', '=', ';', '#' -> append(next)
                    else -> append(next)
                }
                i += 2
            } else {
                append(ch)
                i++
            }
        }
    }

    fun escape(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\', '=', ';', '#' -> { append('\\'); append(ch) }
                '\n', '\r' -> append(' ')
                else -> append(ch)
            }
        }
    }

    fun parse(raw: String): ParsedFfmetadata {
        val globals = LinkedHashMap<String, String>()
        val chapters = mutableListOf<EditableMediaChapter>()
        var inChapter = false
        var timebaseNum = 1L
        var timebaseDen = 1000L
        var startRaw = 0L
        var endRaw = 0L
        var title = ""

        fun flushChapter() {
            if (!inChapter) return
            val factorMs = if (timebaseDen > 0L) (timebaseNum.toDouble() * 1000.0 / timebaseDen.toDouble()) else 1.0
            val startMs = (startRaw * factorMs).toLong().coerceAtLeast(0L)
            val endMs = (endRaw * factorMs).toLong().coerceAtLeast(startMs)
            chapters += EditableMediaChapter(
                title = title.ifBlank { "Chapter ${chapters.size + 1}" },
                startMs = startMs,
                endMs = endMs
            )
            inChapter = false
            timebaseNum = 1L
            timebaseDen = 1000L
            startRaw = 0L
            endRaw = 0L
            title = ""
        }

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(';') || trimmed.startsWith('#')) continue
            if (trimmed.equals("[CHAPTER]", ignoreCase = true)) {
                flushChapter()
                inChapter = true
                continue
            }
            if (trimmed.startsWith('[')) {
                flushChapter()
                continue
            }
            val eqIdx = findUnescapedEquals(line)
            if (eqIdx <= 0) continue
            val key = unescape(line.substring(0, eqIdx).trim())
            val value = unescape(line.substring(eqIdx + 1))
            if (!inChapter) {
                globals[key] = value
            } else {
                when (key.uppercase(Locale.US)) {
                    "TIMEBASE" -> {
                        val parts = value.split('/')
                        if (parts.size == 2) {
                            timebaseNum = parts[0].trim().toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                            timebaseDen = parts[1].trim().toLongOrNull()?.coerceAtLeast(1L) ?: 1000L
                        }
                    }
                    "START" -> startRaw = value.trim().toLongOrNull() ?: 0L
                    "END" -> endRaw = value.trim().toLongOrNull() ?: 0L
                    "TITLE" -> title = value
                }
            }
        }
        flushChapter()
        return ParsedFfmetadata(globals, chapters.sortedBy { it.startMs })
    }

    fun write(metadata: ParsedFfmetadata): String = buildString {
        appendLine(";FFMETADATA1")
        metadata.globalTags.forEach { (k, v) ->
            append(escape(k)).append('=').appendLine(escape(v))
        }
        val sorted = metadata.chapters.sortedBy { it.startMs }
        sorted.forEachIndexed { idx, ch ->
            val safeStart = ch.startMs.coerceAtLeast(0L)
            val safeEnd = ch.endMs.coerceAtLeast(safeStart)
            appendLine()
            appendLine("[CHAPTER]")
            appendLine("TIMEBASE=1/1000")
            appendLine("START=$safeStart")
            appendLine("END=$safeEnd")
            append("title=").appendLine(escape(ch.title.ifBlank { "Chapter ${idx + 1}" }))
        }
    }

    fun buildLosslessRemuxArgs(
        inputPath: String,
        ffmetadataPath: String,
        outputPath: String,
        containerExt: String
    ): List<String> = buildList {
        addAll(listOf("-y", "-i", inputPath, "-i", ffmetadataPath))
        addAll(listOf("-map", "0", "-map_metadata", "1", "-map_chapters", "1", "-c", "copy"))
        if (containerExt.lowercase(Locale.US).trimStart('.') in setOf("mp4", "m4a", "m4b", "mov")) {
            addAll(listOf("-movflags", "+faststart"))
        }
        add(outputPath)
    }

    private fun findUnescapedEquals(line: String): Int {
        var escaped = false
        for (i in line.indices) {
            val ch = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\') {
                escaped = true
            } else if (ch == '=') {
                return i
            }
        }
        return -1
    }
}

/**
 * Android service wrapper for reading/writing chapters losslessly via FFmpeg `-f ffmetadata` / `-c copy`.
 */
class MediaChapterEditorService(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    suspend fun readFfmetadata(sourceUri: Uri): ParsedFfmetadata = withContext(Dispatchers.IO) {
        val ext = storage.resolveExtension(sourceUri, "mp4")
        val directLocal = storage.resolveLocalFileOrNull(sourceUri)?.takeIf { it.isFile && it.canRead() }
        val scratchIn = if (directLocal != null) null else storage.copyUriToScratchFile(sourceUri, "chap_in", ext)
        val metaFile = File(context.cacheDir, "chap_dump_${System.nanoTime()}.ffmeta")
        try {
            val input = directLocal ?: scratchIn!!
            val args = arrayOf("-y", "-i", input.absolutePath, "-f", "ffmetadata", metaFile.absolutePath)
            val sess = FfmpegCancelableRunner.executeArguments(args)
            if (ReturnCode.isSuccess(sess.returnCode) && metaFile.isFile) {
                FfmetadataChapterCodec.parse(metaFile.readText(StandardCharsets.UTF_8))
            } else {
                ParsedFfmetadata()
            }
        } finally {
            scratchIn?.delete()
            runCatching { metaFile.delete() }
        }
    }

    suspend fun exportWithChapters(
        sourceUri: Uri,
        metadata: ParsedFfmetadata,
        displayNameHint: String? = null
    ): Uri = withContext(Dispatchers.IO) {
        val name = displayNameHint?.takeIf { it.isNotBlank() } ?: storage.resolveDisplayName(sourceUri)
        val ext = storage.resolveExtension(sourceUri, "mp4").lowercase(Locale.US)
        val jobId = "chapters_${UUID.randomUUID()}"
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = "Chapters: $name",
                state = EditConversionJobState.RUNNING,
                percent = 20
            )
        )
        val directLocal = storage.resolveLocalFileOrNull(sourceUri)?.takeIf { it.isFile && it.canRead() }
        val scratchIn = if (directLocal != null) null else storage.copyUriToScratchFile(sourceUri, "chap_w_in", ext)
        val metaFile = File(context.cacheDir, "chap_write_${System.nanoTime()}.ffmeta")
        val outFile = File(context.cacheDir, "chap_out_${System.nanoTime()}.$ext")
        try {
            metaFile.writeText(FfmetadataChapterCodec.write(metadata), StandardCharsets.UTF_8)
            val input = directLocal ?: scratchIn!!
            val args = FfmetadataChapterCodec.buildLosslessRemuxArgs(
                inputPath = input.absolutePath,
                ffmetadataPath = metaFile.absolutePath,
                outputPath = outFile.absolutePath,
                containerExt = ext
            )
            val sess = FfmpegCancelableRunner.executeArguments(args.toTypedArray())
            if (!ReturnCode.isSuccess(sess.returnCode) || !outFile.isFile || outFile.length() == 0L) {
                throw IOException(sess.failStackTrace ?: "Lossless chapter remux failed.")
            }
            val mime = when (ext) {
                "mkv" -> "video/x-matroska"
                "m4b", "m4a" -> "audio/mp4"
                else -> "video/mp4"
            }
            val base = name.substringBeforeLast('.').ifBlank { "media" }
            val saved = exportDestinationManager.exportFile(
                sourceFile = outFile,
                extension = ext,
                mimeType = mime,
                filenameContext = ExportFilenameContext(originalName = "${base}_chapters.$ext", tool = "chapters")
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "Chapters: $name",
                    state = EditConversionJobState.COMPLETED,
                    percent = 100
                )
            )
            saved
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "Chapters: $name",
                    state = EditConversionJobState.FAILED,
                    errorDetail = t.message
                )
            )
            throw t
        } finally {
            scratchIn?.delete()
            runCatching { metaFile.delete() }
            runCatching { outFile.delete() }
        }
    }
}
