package com.danielsapps.suite1337.core.ai.local.tts

import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pure-JVM builders for:
 * - `FFMETADATA1` chapter markers (`TIMEBASE=1/1000`) for `.m4b` muxing
 * - `.srt` timed caption alignment sidecar
 * - W3C `.smil` Read-Along media overlay sidecar
 * - Little-endian 16-bit mono `.wav` PCM file writer
 */
object FfmetadataAndSidecarBuilder {

    fun buildFfmetadata(
        title: String,
        chapters: List<TimedChapterSpan>,
        artist: String = "1337 Suite Neural TTS"
    ): String = buildString {
        appendLine(";FFMETADATA1")
        appendLine("title=${escapeFfmetadata(title)}")
        if (artist.isNotBlank()) appendLine("artist=${escapeFfmetadata(artist)}")
        appendLine("genre=Audiobook")
        for (ch in chapters) {
            val safeStart = ch.startMs.coerceAtLeast(0L)
            val safeEnd = ch.endMs.coerceAtLeast(safeStart)
            appendLine()
            appendLine("[CHAPTER]")
            appendLine("TIMEBASE=1/1000")
            appendLine("START=$safeStart")
            appendLine("END=$safeEnd")
            appendLine("title=${escapeFfmetadata(ch.title)}")
        }
    }

    fun accumulateChapterSpans(chapterTitlesAndDurationsMs: List<Pair<String, Long>>): List<TimedChapterSpan> {
        var cursor = 0L
        return chapterTitlesAndDurationsMs.mapIndexed { idx, (rawTitle, durMs) ->
            val safeDur = durMs.coerceAtLeast(0L)
            val start = cursor
            val end = cursor + safeDur
            cursor = end
            TimedChapterSpan(index = idx, title = rawTitle.ifBlank { "Chapter ${idx + 1}" }, startMs = start, endMs = end)
        }
    }

    fun buildSrt(spans: List<TimedCaptionSpan>): String = buildString {
        spans.forEachIndexed { i, span ->
            appendLine(i + 1)
            appendLine("${formatSrtTime(span.startMs)} --> ${formatSrtTime(span.endMs)}")
            appendLine(span.text.trim())
            appendLine()
        }
    }

    fun buildSmil(bookTitle: String, audioFileName: String, spans: List<TimedCaptionSpan>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0">""")
        appendLine("""  <body>""")
        appendLine("""    <seq id="book" textref="${escapeXml(bookTitle)}">""")
        for (span in spans) {
            val ref = span.audioFileRef.ifBlank { audioFileName }
            appendLine("""      <par id="s${span.index}">""")
            appendLine("""        <text src="${escapeXml("sentence_${span.index}")}">${escapeXml(span.text.trim())}</text>""")
            appendLine("""        <audio src="${escapeXml(ref)}" clipBegin="${formatSmilClock(span.startMs)}" clipEnd="${formatSmilClock(span.endMs)}"/>""")
            appendLine("""      </par>""")
        }
        appendLine("""    </seq>""")
        appendLine("""  </body>""")
        appendLine("""</smil>""")
    }

    fun writeMonoPcm16WavHeader(outputFile: File, sampleRateHz: Int, dataBytes: Long) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRateHz * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalData = dataBytes.coerceIn(0L, 0xFFFFFFFFL - 36L).toInt()
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalData + 36)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(channels.toShort())
        header.putInt(sampleRateHz)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(totalData)
        java.io.RandomAccessFile(outputFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header.array())
        }
    }

    fun writePcm16Samples(out: BufferedOutputStream, pcm: ShortArray) {
        if (pcm.isEmpty()) return
        val bytes = ByteArray(pcm.size * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) bb.putShort(s)
        out.write(bytes)
    }

    fun escapeFfmetadata(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\', '=', ';', '#' -> { append('\\'); append(ch) }
                '\n', '\r' -> append(' ')
                else -> append(ch)
            }
        }
    }

    private fun formatSrtTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val h = safe / 3_600_000L
        val m = (safe % 3_600_000L) / 60_000L
        val s = (safe % 60_000L) / 1_000L
        val rem = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, rem)
    }

    private fun formatSmilClock(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val sec = safe / 1_000L
        val rem = safe % 1_000L
        return String.format(Locale.US, "%d.%03ds", sec, rem)
    }

    private fun escapeXml(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
