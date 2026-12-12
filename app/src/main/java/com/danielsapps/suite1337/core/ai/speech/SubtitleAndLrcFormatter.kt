package com.danielsapps.suite1337.core.ai.speech

import com.danielsapps.suite1337.core.music.lyrics.LrcParser
import com.danielsapps.suite1337.core.music.lyrics.LyricLine
import com.danielsapps.suite1337.core.music.lyrics.LyricsDocument
import com.danielsapps.suite1337.core.music.lyrics.LyricsSource
import java.util.Locale

/**
 * Pure-Kotlin formatter/parser and editor helpers for `.srt`, `.vtt`, and synced `.lrc`.
 */
object SubtitleAndLrcFormatter {

    private val srtTimeRegex = Regex("""(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{2}):(\d{2})[,.](\d{1,3})""")
    private val vttShortTimeRegex = Regex("""(\d{1,3}):(\d{2})[.](\d{1,3})\s*-->\s*(\d{1,3}):(\d{2})[.](\d{1,3})""")

    fun formatSrt(cues: List<TranscriptCue>): String {
        val clean = normalizeCues(cues)
        if (clean.isEmpty()) return ""
        return buildString {
            clean.forEachIndexed { index, cue ->
                if (index > 0) append("\n\n")
                append(index + 1).append('\n')
                append(formatSrtTimestamp(cue.startMs))
                append(" --> ")
                append(formatSrtTimestamp(cue.endMs))
                append('\n')
                append(cue.text.trim())
            }
            append('\n')
        }
    }

    fun formatVtt(cues: List<TranscriptCue>): String {
        val clean = normalizeCues(cues)
        return buildString {
            append("WEBVTT\n")
            clean.forEachIndexed { index, cue ->
                append('\n')
                append(index + 1).append('\n')
                append(formatVttTimestamp(cue.startMs))
                append(" --> ")
                append(formatVttTimestamp(cue.endMs))
                append('\n')
                append(cue.text.trim()).append('\n')
            }
        }
    }

    fun formatLrc(
        cues: List<TranscriptCue>,
        title: String? = null,
        artist: String? = null,
        album: String? = null
    ): String {
        val clean = normalizeCues(cues)
        return buildString {
            if (!title.isNullOrBlank()) append("[ti:").append(sanitizeLrcMeta(title)).append("]\n")
            if (!artist.isNullOrBlank()) append("[ar:").append(sanitizeLrcMeta(artist)).append("]\n")
            if (!album.isNullOrBlank()) append("[al:").append(sanitizeLrcMeta(album)).append("]\n")
            clean.forEach { cue ->
                val singleLine = cue.text.replace('\r', ' ').replace('\n', ' ').trim()
                if (singleLine.isNotEmpty()) {
                    append(LrcParser.formatLrcTimestamp(cue.startMs))
                    append(singleLine)
                    append('\n')
                }
            }
        }.trimEnd().let { if (it.isEmpty()) "" else "$it\n" }
    }

    fun format(
        cues: List<TranscriptCue>,
        format: SubtitleExportFormat,
        title: String? = null,
        artist: String? = null,
        album: String? = null
    ): String = when (format) {
        SubtitleExportFormat.SRT -> formatSrt(cues)
        SubtitleExportFormat.VTT -> formatVtt(cues)
        SubtitleExportFormat.LRC -> formatLrc(cues, title, artist, album)
    }

    fun toLyricsDocument(
        cues: List<TranscriptCue>,
        source: LyricsSource = LyricsSource.AI_GENERATED
    ): LyricsDocument {
        val clean = normalizeCues(cues)
        val raw = formatLrc(clean)
        val lines = clean.map { cue ->
            LyricLine(
                timestampMs = cue.startMs,
                text = cue.text.replace('\r', ' ').replace('\n', ' ').trim()
            )
        }.filter { it.text.isNotEmpty() }
        return LyricsDocument(
            lines = lines,
            isSynced = lines.isNotEmpty(),
            embeddedOffsetMs = 0,
            source = source,
            rawText = raw
        )
    }

    fun parseSrt(raw: String): List<TranscriptCue> {
        val blocks = raw.replace("\r\n", "\n").replace('\r', '\n').trim().split(Regex("""\n{2,}"""))
        val cues = ArrayList<TranscriptCue>()
        blocks.forEachIndexed { idx, block ->
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return@forEachIndexed
            val timeIdx = lines.indexOfFirst { srtTimeRegex.containsMatchIn(it) }
            if (timeIdx < 0) return@forEachIndexed
            val match = srtTimeRegex.find(lines[timeIdx]) ?: return@forEachIndexed
            val startMs = parseHmsMs(
                match.groupValues[1],
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4]
            )
            val endMs = parseHmsMs(
                match.groupValues[5],
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8]
            ).coerceAtLeast(startMs + 100L)
            val text = lines.drop(timeIdx + 1).joinToString("\n").trim()
            if (text.isNotEmpty()) {
                cues += TranscriptCue(id = "srt_${idx + 1}", startMs = startMs, endMs = endMs, text = text)
            }
        }
        return normalizeCues(cues)
    }

    fun parseVtt(raw: String): List<TranscriptCue> {
        val cleaned = raw.replace("\r\n", "\n").replace('\r', '\n').removePrefix("\uFEFF")
        val body = if (cleaned.startsWith("WEBVTT")) {
            cleaned.substringAfter('\n', "")
        } else {
            cleaned
        }
        val blocks = body.trim().split(Regex("""\n{2,}"""))
        val cues = ArrayList<TranscriptCue>()
        blocks.forEachIndexed { idx, block ->
            val lines = block.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            if (lines.isEmpty() || lines.first().startsWith("NOTE")) return@forEachIndexed
            val timeIdx = lines.indexOfFirst {
                srtTimeRegex.containsMatchIn(it) || vttShortTimeRegex.containsMatchIn(it)
            }
            if (timeIdx < 0) return@forEachIndexed
            val line = lines[timeIdx]
            val hms = srtTimeRegex.find(line)
            val (startMs, endMs) = if (hms != null) {
                parseHmsMs(hms.groupValues[1], hms.groupValues[2], hms.groupValues[3], hms.groupValues[4]) to
                    parseHmsMs(hms.groupValues[5], hms.groupValues[6], hms.groupValues[7], hms.groupValues[8])
            } else {
                val msMatch = vttShortTimeRegex.find(line) ?: return@forEachIndexed
                parseMs(msMatch.groupValues[1], msMatch.groupValues[2], msMatch.groupValues[3]) to
                    parseMs(msMatch.groupValues[4], msMatch.groupValues[5], msMatch.groupValues[6])
            }
            val text = lines.drop(timeIdx + 1).joinToString("\n").trim()
            if (text.isNotEmpty()) {
                cues += TranscriptCue(
                    id = "vtt_${idx + 1}",
                    startMs = startMs,
                    endMs = endMs.coerceAtLeast(startMs + 100L),
                    text = text
                )
            }
        }
        return normalizeCues(cues)
    }

    fun shiftCues(cues: List<TranscriptCue>, deltaMs: Long): List<TranscriptCue> {
        return cues.map { cue ->
            val shiftedStart = (cue.startMs + deltaMs).coerceAtLeast(0L)
            val duration = (cue.endMs - cue.startMs).coerceAtLeast(100L)
            val shiftedEnd = (cue.endMs + deltaMs).coerceAtLeast(shiftedStart + duration.coerceAtMost(250L))
            cue.copy(startMs = shiftedStart, endMs = shiftedEnd)
        }.sortedBy { it.startMs }
    }

    fun updateCue(
        cues: List<TranscriptCue>,
        cueId: String,
        newText: String? = null,
        newStartMs: Long? = null,
        newEndMs: Long? = null
    ): List<TranscriptCue> {
        return cues.map { cue ->
            if (cue.id != cueId) {
                cue
            } else {
                val start = (newStartMs ?: cue.startMs).coerceAtLeast(0L)
                val end = (newEndMs ?: cue.endMs).coerceAtLeast(start + 100L)
                cue.copy(
                    startMs = start,
                    endMs = end,
                    text = newText ?: cue.text
                )
            }
        }.sortedBy { it.startMs }
    }

    fun formatCompactTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalSec = clamped / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val tenths = (clamped % 1000L) / 100L
        return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
    }

    fun formatSrtTimestamp(ms: Long): String = formatHms(ms, separator = ',')

    fun formatVttTimestamp(ms: Long): String = formatHms(ms, separator = '.')

    private fun formatHms(ms: Long, separator: Char): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", hours, mins, secs, separator, millis)
    }

    private fun normalizeCues(cues: List<TranscriptCue>): List<TranscriptCue> =
        cues.filter { it.text.isNotBlank() }
            .sortedBy { it.startMs.coerceAtLeast(0L) }
            .map { cue ->
                val start = cue.startMs.coerceAtLeast(0L)
                val end = cue.endMs.coerceAtLeast(start + 100L)
                cue.copy(startMs = start, endMs = end, text = cue.text.trim())
            }

    private fun parseHmsMs(h: String, m: String, s: String, ms: String): Long {
        val frac = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h.toLongOrNull() ?: 0L) * 3_600_000L +
            (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1_000L +
            frac
    }

    private fun parseMs(m: String, s: String, ms: String): Long {
        val frac = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1_000L +
            frac
    }

    private fun sanitizeLrcMeta(raw: String): String =
        raw.replace("[", "").replace("]", "").replace('\n', ' ').replace('\r', ' ').trim()
}
