package com.danielsapps.suite1337.core.audiobook.readalong

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.ai.speech.SubtitleExportFormat
import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Pure-JVM serializer generating **Book-Corrected `.srt`, `.vtt`, and `.lrc` transcripts** and
 * W3C **`.smil` Media Overlay** sidecars from authoritative companion book segments + verified
 * Read-Along anchors, plus an Android exporter writing non-destructively via
 * [ExportDestinationManager].
 */
object ReadAlongSidecarExporter {

    fun buildBookCorrectedCues(
        anchors: List<ReadAlongAnchorEntity>,
        segmentTextLookup: Map<Pair<Int, Int>, String> = emptyMap()
    ): List<TranscriptCue> {
        return anchors
            .filter { it.endMs >= it.startMs && !(it.endMs <= it.startMs && it.confidence == 0f) }
            .sortedWith(compareBy<ReadAlongAnchorEntity> { it.startMs }.thenBy { it.chapterIndex }.thenBy { it.segmentIndex })
            .mapNotNull { anchor ->
                val text = (segmentTextLookup[anchor.chapterIndex to anchor.segmentIndex] ?: anchor.textPreview)
                    .trim()
                if (text.isEmpty()) return@mapNotNull null
                val start = anchor.startMs.coerceAtLeast(0L)
                val end = anchor.endMs.coerceAtLeast(start + 150L)
                TranscriptCue(
                    id = "ra_${anchor.chapterIndex}_${anchor.segmentIndex}",
                    startMs = start,
                    endMs = end,
                    text = text
                )
            }
    }

    fun exportTranscriptString(
        anchors: List<ReadAlongAnchorEntity>,
        format: ReadAlongTranscriptFormat,
        title: String? = null,
        author: String? = null,
        segmentTextLookup: Map<Pair<Int, Int>, String> = emptyMap()
    ): String {
        val cues = buildBookCorrectedCues(anchors, segmentTextLookup)
        return when (format) {
            ReadAlongTranscriptFormat.NONE -> ""
            ReadAlongTranscriptFormat.SRT -> SubtitleAndLrcFormatter.format(cues, SubtitleExportFormat.SRT, title, author)
            ReadAlongTranscriptFormat.VTT -> SubtitleAndLrcFormatter.format(cues, SubtitleExportFormat.VTT, title, author)
            ReadAlongTranscriptFormat.LRC -> SubtitleAndLrcFormatter.format(cues, SubtitleExportFormat.LRC, title, author)
        }
    }

    /**
     * Serializes a standards-compliant W3C SMIL 3.0 / EPUB 3 Media Overlay document whose
     * `<par>` elements pair authoritative text fragments with exact millisecond `clipBegin`/`clipEnd`.
     */
    fun exportSmilString(
        bookTitle: String,
        audioFileNameOrHref: String,
        textFileNameOrHref: String,
        anchors: List<ReadAlongAnchorEntity>,
        segmentTextLookup: Map<Pair<Int, Int>, String> = emptyMap()
    ): String {
        val sorted = anchors
            .sortedWith(compareBy<ReadAlongAnchorEntity> { it.startMs }.thenBy { it.chapterIndex }.thenBy { it.segmentIndex })
        val escapedTitle = escapeXml(bookTitle.ifBlank { "Audiobook Read-Along" })
        val escapedAudio = escapeXml(audioFileNameOrHref.ifBlank { "audio.m4b" })
        val escapedText = escapeXml(textFileNameOrHref.ifBlank { "book.xhtml" })

        return buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
            append("""<smil xmlns="http://www.w3.org/ns/SMIL" xmlns:epub="http://www.idpf.org/2007/ops" version="3.0">""").append('\n')
            append("  <head>\n")
            append("    <meta name=\"dtb:title\" content=\"").append(escapedTitle).append("\"/>\n")
            append("  </head>\n")
            append("  <body>\n")
            append("    <seq id=\"seq_1\">\n")
            sorted.forEachIndexed { idx, anchor ->
                if (anchor.endMs <= anchor.startMs && anchor.confidence == 0f) return@forEachIndexed
                val text = (segmentTextLookup[anchor.chapterIndex to anchor.segmentIndex] ?: anchor.textPreview)
                    .replace('\r', ' ')
                    .replace('\n', ' ')
                    .trim()
                if (text.isEmpty()) return@forEachIndexed
                val parId = "par_${anchor.chapterIndex}_${anchor.segmentIndex}_${idx + 1}"
                val fragId = "seg_${anchor.chapterIndex}_${anchor.segmentIndex}"
                val clipBegin = formatSmilClock(anchor.startMs.coerceAtLeast(0L))
                val clipEnd = formatSmilClock(anchor.endMs.coerceAtLeast(anchor.startMs + 150L))
                append("      <par id=\"").append(parId).append("\">\n")
                append("        <text src=\"").append(escapedText).append('#').append(fragId).append("\">")
                    .append(escapeXml(text))
                    .append("</text>\n")
                append("        <audio src=\"").append(escapedAudio)
                    .append("\" clipBegin=\"").append(clipBegin)
                    .append("\" clipEnd=\"").append(clipEnd)
                    .append("\"/>\n")
                append("      </par>\n")
            }
            append("    </seq>\n")
            append("  </body>\n")
            append("</smil>\n")
        }
    }

    fun formatSmilClock(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, mins, secs, millis)
    }

    private fun escapeXml(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    suspend fun exportViaDestinationManager(
        context: Context,
        exportDestinationManager: ExportDestinationManager,
        bookTitle: String,
        audioFileNameOrHref: String,
        textFileNameOrHref: String,
        anchors: List<ReadAlongAnchorEntity>,
        segmentTextLookup: Map<Pair<Int, Int>, String>,
        transcriptFormat: ReadAlongTranscriptFormat,
        exportSmil: Boolean
    ): List<Uri> = withContext(Dispatchers.IO) {
        val outUris = ArrayList<Uri>()
        val safeStem = bookTitle.replace(Regex("""[^\p{L}\p{N}._\- ]+"""), "_").trim().ifBlank { "audiobook" }
        val scratchDir = File(context.cacheDir, "read_along_exports").apply { mkdirs() }

        if (transcriptFormat != ReadAlongTranscriptFormat.NONE) {
            val content = exportTranscriptString(anchors, transcriptFormat, bookTitle, null, segmentTextLookup)
            if (content.isNotBlank()) {
                val tmp = File(scratchDir, "${safeStem}_corrected.${transcriptFormat.extension}")
                try {
                    tmp.writeText(content, Charsets.UTF_8)
                    val uri = exportDestinationManager.exportFile(
                        sourceFile = tmp,
                        extension = transcriptFormat.extension,
                        mimeType = transcriptFormat.mimeType,
                        filenameContext = ExportFilenameContext(originalName = "${safeStem}_readalong", tool = "readalong"),
                        explicitRelativePath = "Documents/1337 Suite",
                        useDirectDisplayName = "${safeStem}.${transcriptFormat.extension}",
                        notifyCompletionHooks = false
                    )
                    outUris += uri
                } finally {
                    runCatching { tmp.delete() }
                }
            }
        }

        if (exportSmil) {
            val smil = exportSmilString(bookTitle, audioFileNameOrHref, textFileNameOrHref, anchors, segmentTextLookup)
            if (smil.isNotBlank()) {
                val tmp = File(scratchDir, "${safeStem}.smil")
                try {
                    tmp.writeText(smil, Charsets.UTF_8)
                    val uri = exportDestinationManager.exportFile(
                        sourceFile = tmp,
                        extension = "smil",
                        mimeType = "application/smil+xml",
                        filenameContext = ExportFilenameContext(originalName = "${safeStem}_overlay", tool = "readalong"),
                        explicitRelativePath = "Documents/1337 Suite",
                        useDirectDisplayName = "${safeStem}.smil",
                        notifyCompletionHooks = false
                    )
                    outUris += uri
                } finally {
                    runCatching { tmp.delete() }
                }
            }
        }
        outUris
    }
}
