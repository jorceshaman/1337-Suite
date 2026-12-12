package com.danielsapps.suite1337.core.conversion.engines

import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.music.lyrics.LrcParser
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import org.xmlpull.v1.XmlPullParser
import java.util.Locale
import kotlin.math.roundToLong

data class PlaylistEntryItem(
    val location: String,
    val title: String = "",
    val durationSec: Long = -1L
)

/**
 * Bidirectional timed-text converter (`.srt` <-> `.vtt` <-> `.ass`/`.ssa` <-> `.lrc` <->
 * Whisper `.json` <-> `.smil` <-> `.txt`) with FPS drift scaling, `±ms` offset shifting,
 * and SDH tag stripping, plus `.m3u`/`.m3u8` <-> `.pls` <-> `.xspf` playlist conversion
 * with local / SMB / Subsonic path prefix remapping.
 */
object TimedTextAndPlaylistConverter {

    private val ASS_OVERRIDE_REGEX = Regex("""\{[^}]*\}""")
    private val HTML_TAG_REGEX = Regex("""</?[a-zA-Z][^>]*>""")
    private val SDH_BRACKET_REGEX = Regex("""\[[^\]]*\]|\([^)]*\)|♪[^♪]*♪|♫[^♫]*♫""")
    private val SPEAKER_PREFIX_REGEX = Regex("""(?m)^\s*[-–—]?\s*[A-Z][A-Z0-9 _'.]{1,24}:\s+""")
    private val ASS_TIME_REGEX = Regex("""^(\d+):(\d{2}):(\d{2})\.(\d{2})$""")
    private val SMIL_TIME_REGEX = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h)?""", RegexOption.IGNORE_CASE)

    fun convertTimedText(
        raw: String,
        sourceExt: String,
        targetId: String,
        options: ConversionOptions
    ): String {
        val cues = parseCues(raw, sourceExt)
        val transformed = applyTimingAndSdhTransforms(cues, options)
        return when (targetId) {
            FormatConversionRegistry.SUB_SRT -> SubtitleAndLrcFormatter.formatSrt(transformed)
            FormatConversionRegistry.SUB_VTT -> SubtitleAndLrcFormatter.formatVtt(transformed)
            FormatConversionRegistry.SUB_ASS -> formatAss(transformed)
            FormatConversionRegistry.SUB_LRC -> SubtitleAndLrcFormatter.formatLrc(transformed)
            FormatConversionRegistry.SUB_WHISPER_JSON -> formatWhisperJson(transformed)
            FormatConversionRegistry.SUB_SMIL -> formatSmil(transformed)
            FormatConversionRegistry.SUB_TXT, FormatConversionRegistry.DOC_TXT ->
                transformed.joinToString("\n") { it.text.trim() }.trim() + "\n"
            else -> SubtitleAndLrcFormatter.formatSrt(transformed)
        }
    }

    fun applyTimingAndSdhTransforms(
        cues: List<TranscriptCue>,
        options: ConversionOptions
    ): List<TranscriptCue> {
        val srcFps = options.subtitleSourceFps.fps
        val dstFps = options.subtitleTargetFps.fps
        val fpsRatio = if (srcFps != null && dstFps != null && srcFps > 0.0 && dstFps > 0.0) {
            srcFps / dstFps
        } else {
            1.0
        }
        val offsetMs = options.subtitleOffsetMs

        return cues.mapNotNull { cue ->
            val scaledStart = (cue.startMs * fpsRatio).roundToLong()
            val scaledEnd = (cue.endMs * fpsRatio).roundToLong()
            val shiftedStart = (scaledStart + offsetMs).coerceAtLeast(0L)
            val shiftedEnd = (scaledEnd + offsetMs).coerceAtLeast(shiftedStart + 1L)
            val cleanedText = if (options.stripSdhTags) stripSdh(cue.text) else cue.text.trim()
            if (cleanedText.isBlank()) {
                null
            } else {
                cue.copy(startMs = shiftedStart, endMs = shiftedEnd, text = cleanedText)
            }
        }.sortedBy { it.startMs }
    }

    fun stripSdh(raw: String): String {
        return raw
            .replace(ASS_OVERRIDE_REGEX, "")
            .replace(HTML_TAG_REGEX, "")
            .replace(SDH_BRACKET_REGEX, "")
            .replace(SPEAKER_PREFIX_REGEX, "")
            .replace(Regex("""[♪♫]+"""), "")
            .lines()
            .map { it.trim().replace(Regex("""\s{2,}"""), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    fun parseCues(raw: String, sourceExt: String): List<TranscriptCue> {
        val text = raw.removePrefix("\uFEFF")
        return when (sourceExt.lowercase(Locale.US)) {
            "srt" -> SubtitleAndLrcFormatter.parseSrt(text)
            "vtt" -> SubtitleAndLrcFormatter.parseVtt(text)
            "ass", "ssa" -> parseAss(text)
            "lrc" -> parseLrc(text)
            "json" -> parseWhisperJson(text)
            "smil" -> parseSmil(text)
            "txt" -> parsePlainTextCues(text)
            else -> SubtitleAndLrcFormatter.parseSrt(text)
        }
    }

    fun parseAss(raw: String): List<TranscriptCue> {
        val cues = mutableListOf<TranscriptCue>()
        var inEvents = false
        var startCol = 1
        var endCol = 2
        var textCol = 9
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.equals("[Events]", ignoreCase = true)) { inEvents = true; continue }
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) { inEvents = false; continue }
            if (!inEvents) continue
            if (trimmed.startsWith("Format:", ignoreCase = true)) {
                val cols = trimmed.substringAfter(':').split(',').map { it.trim().lowercase(Locale.US) }
                startCol = cols.indexOf("start").takeIf { it >= 0 } ?: 1
                endCol = cols.indexOf("end").takeIf { it >= 0 } ?: 2
                textCol = cols.indexOf("text").takeIf { it >= 0 } ?: 9
                continue
            }
            if (trimmed.startsWith("Dialogue:", ignoreCase = true)) {
                val payload = trimmed.substringAfter(':').trimStart()
                val parts = payload.split(',', limit = textCol + 1)
                if (parts.size > textCol) {
                    val startMs = parseAssTimestampMs(parts[startCol].trim()) ?: continue
                    val endMs = parseAssTimestampMs(parts[endCol].trim()) ?: (startMs + 2000L)
                    val cueText = parts[textCol]
                        .replace("\\N", "\n")
                        .replace("\\n", "\n")
                        .replace("\\h", " ")
                        .replace(ASS_OVERRIDE_REGEX, "")
                        .trim()
                    if (cueText.isNotEmpty()) {
                        cues += TranscriptCue(startMs = startMs, endMs = endMs.coerceAtLeast(startMs + 100L), text = cueText)
                    }
                }
            }
        }
        return cues.sortedBy { it.startMs }
    }

    fun formatAss(cues: List<TranscriptCue>): String = buildString {
        appendLine("[Script Info]")
        appendLine("ScriptType: v4.00+")
        appendLine("PlayResX: 1920")
        appendLine("PlayResY: 1080")
        appendLine("WrapStyle: 0")
        appendLine()
        appendLine("[V4+ Styles]")
        appendLine("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding")
        appendLine("Style: Default,Arial,48,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,1,2,40,40,40,1")
        appendLine()
        appendLine("[Events]")
        appendLine("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
        cues.sortedBy { it.startMs }.forEach { cue ->
            val safeText = cue.text.replace("\r\n", "\n").replace('\n', ' ').trim()
            append("Dialogue: 0,")
            append(formatAssTimestamp(cue.startMs)).append(',')
            append(formatAssTimestamp(cue.endMs.coerceAtLeast(cue.startMs + 1L))).append(',')
            append("Default,,0,0,0,,")
            appendLine(safeText)
        }
    }

    fun parseLrc(raw: String): List<TranscriptCue> {
        val doc = LrcParser.parse(raw)
        val lines = doc.lines
        if (lines.isEmpty()) return emptyList()
        return lines.mapIndexed { idx, line ->
            val nextStart = lines.getOrNull(idx + 1)?.timestampMs ?: (line.timestampMs + 3000L)
            TranscriptCue(
                startMs = line.timestampMs.coerceAtLeast(0L),
                endMs = nextStart.coerceAtLeast(line.timestampMs + 250L),
                text = line.text.trim()
            )
        }
    }

    fun parseWhisperJson(raw: String): List<TranscriptCue> {
        val cues = mutableListOf<TranscriptCue>()
        val root = ImmichJson.parse(raw)
        val arr = when (root) {
            is ImmichJsonArray -> root
            is ImmichJsonObject -> root.array("segments") ?: root.array("transcription") ?: ImmichJsonArray(emptyList())
            else -> ImmichJsonArray(emptyList())
        }
        arr.objects().forEachIndexed { i, seg ->
            val text = seg.string("text")?.trim().orEmpty()
            if (text.isEmpty()) return@forEachIndexed
            val offsets = seg.obj("offsets")
            val startMs = when {
                seg.double("start") != null -> (seg.double("start")!! * 1000.0).roundToLong()
                seg.long("startMs") != null -> seg.long("startMs")!!
                offsets?.long("from") != null -> offsets.long("from")!!
                else -> i * 3000L
            }.coerceAtLeast(0L)
            val endMs = when {
                seg.double("end") != null -> (seg.double("end")!! * 1000.0).roundToLong()
                seg.long("endMs") != null -> seg.long("endMs")!!
                offsets?.long("to") != null -> offsets.long("to")!!
                else -> startMs + 3000L
            }.coerceAtLeast(startMs + 100L)
            cues += TranscriptCue(startMs = startMs, endMs = endMs, text = text)
        }
        return cues.sortedBy { it.startMs }
    }

    fun formatWhisperJson(cues: List<TranscriptCue>): String {
        val sorted = cues.sortedBy { it.startMs }
        val segments = sorted.mapIndexed { idx, cue ->
            ImmichJson.obj(
                "id" to idx,
                "start" to (cue.startMs / 1000.0),
                "end" to (cue.endMs.coerceAtLeast(cue.startMs + 1L) / 1000.0),
                "text" to cue.text.trim()
            )
        }
        return ImmichJson.stringify(
            ImmichJson.obj(
                "text" to sorted.joinToString(" ") { it.text.trim() },
                "segments" to ImmichJson.arr(segments)
            )
        ) + "\n"
    }

    fun parseSmil(raw: String): List<TranscriptCue> {
        val cues = mutableListOf<TranscriptCue>()
        runCatching {
            val parser = PodcastXmlPullParserSupport.newPullParser(raw)
            var event = parser.eventType
            var pendingBeginMs: Long? = null
            var pendingEndMs: Long? = null
            var inText = false
            val buf = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if (tag == "par" || tag == "text" || tag == "p") {
                            parser.getAttributeValue(null, "begin")?.let { pendingBeginMs = parseSmilClockMs(it) }
                            parser.getAttributeValue(null, "end")?.let { pendingEndMs = parseSmilClockMs(it) }
                            parser.getAttributeValue(null, "dur")?.let { dur ->
                                val b = pendingBeginMs ?: 0L
                                pendingEndMs = b + (parseSmilClockMs(dur) ?: 2000L)
                            }
                            if (tag == "text" || tag == "p") {
                                inText = true
                                buf.setLength(0)
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inText) buf.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if ((tag == "text" || tag == "p") && inText) {
                            val txt = buf.toString().trim()
                            val start = pendingBeginMs ?: 0L
                            val end = pendingEndMs ?: (start + 2500L)
                            if (txt.isNotEmpty()) cues += TranscriptCue(startMs = start, endMs = end.coerceAtLeast(start + 100L), text = txt)
                            inText = false
                            buf.setLength(0)
                        }
                        if (tag == "par") {
                            pendingBeginMs = null
                            pendingEndMs = null
                        }
                    }
                }
                event = parser.next()
            }
        }
        return cues.sortedBy { it.startMs }
    }

    fun formatSmil(cues: List<TranscriptCue>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<smil xmlns="http://www.w3.org/ns/SMIL" version="3.0">""")
        appendLine("  <body>")
        appendLine("    <seq>")
        cues.sortedBy { it.startMs }.forEach { cue ->
            val beginStr = String.format(Locale.US, "%.3fs", cue.startMs / 1000.0)
            val endStr = String.format(Locale.US, "%.3fs", cue.endMs.coerceAtLeast(cue.startMs + 1L) / 1000.0)
            appendLine("""      <par begin="$beginStr" end="$endStr">""")
            appendLine("""        <text begin="$beginStr" end="$endStr">${xmlEsc(cue.text.trim())}</text>""")
            appendLine("      </par>")
        }
        appendLine("    </seq>")
        appendLine("  </body>")
        appendLine("</smil>")
    }

    private fun parsePlainTextCues(raw: String): List<TranscriptCue> {
        var cursorMs = 0L
        return raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
            val start = cursorMs
            val dur = (line.length * 60L).coerceIn(1500L, 6000L)
            cursorMs += dur + 200L
            TranscriptCue(startMs = start, endMs = start + dur, text = line)
        }
    }

    // ---- Playlists (.m3u / .m3u8 <-> .pls <-> .xspf) ----

    fun convertPlaylist(
        raw: String,
        sourceExt: String,
        targetId: String,
        options: ConversionOptions
    ): String {
        val entries = parsePlaylist(raw, sourceExt).map { item ->
            item.copy(location = remapPath(item.location, options.playlistRemapFromPrefix, options.playlistRemapToPrefix))
        }
        return when (targetId) {
            FormatConversionRegistry.PL_M3U8 -> formatM3u8(entries)
            FormatConversionRegistry.PL_PLS -> formatPls(entries)
            FormatConversionRegistry.PL_XSPF -> formatXspf(entries)
            else -> formatM3u8(entries)
        }
    }

    fun remapPath(location: String, fromPrefix: String, toPrefix: String): String {
        val from = fromPrefix.trim()
        val to = toPrefix.trim()
        if (from.isEmpty() || !location.startsWith(from, ignoreCase = true)) {
            return location
        }
        val replaced = to + location.substring(from.length)
        return if (to.startsWith("smb://", true) || to.startsWith("http://", true) || to.startsWith("https://", true)) {
            replaced.replace('\\', '/')
        } else {
            replaced
        }
    }

    fun parsePlaylist(raw: String, sourceExt: String): List<PlaylistEntryItem> {
        val clean = raw.removePrefix("\uFEFF")
        return when (sourceExt.lowercase(Locale.US)) {
            "m3u", "m3u8" -> parseM3u(clean)
            "pls" -> parsePls(clean)
            "xspf" -> parseXspf(clean)
            else -> parseM3u(clean)
        }
    }

    fun parseM3u(raw: String): List<PlaylistEntryItem> {
        val out = mutableListOf<PlaylistEntryItem>()
        var pendingTitle = ""
        var pendingDur = -1L
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#EXTM3U", true)) continue
            if (t.startsWith("#EXTINF:", true)) {
                val payload = t.substringAfter(':')
                pendingDur = payload.substringBefore(',').trim().toLongOrNull() ?: -1L
                pendingTitle = payload.substringAfter(',', "").trim()
                continue
            }
            if (t.startsWith("#")) continue
            out += PlaylistEntryItem(location = t, title = pendingTitle, durationSec = pendingDur)
            pendingTitle = ""; pendingDur = -1L
        }
        return out
    }

    fun formatM3u8(entries: List<PlaylistEntryItem>): String = buildString {
        appendLine("#EXTM3U")
        entries.forEach { e ->
            val title = e.title.ifBlank { e.location.substringAfterLast('/').substringAfterLast('\\') }
            appendLine("#EXTINF:${e.durationSec},$title")
            appendLine(e.location)
        }
    }

    fun parsePls(raw: String): List<PlaylistEntryItem> {
        val files = LinkedHashMap<Int, String>()
        val titles = LinkedHashMap<Int, String>()
        val lengths = LinkedHashMap<Int, Long>()
        for (line in raw.lines()) {
            val t = line.trim()
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            val k = t.substring(0, eq).trim().lowercase(Locale.US)
            val v = t.substring(eq + 1).trim()
            when {
                k.startsWith("file") -> k.removePrefix("file").toIntOrNull()?.let { files[it] = v }
                k.startsWith("title") -> k.removePrefix("title").toIntOrNull()?.let { titles[it] = v }
                k.startsWith("length") -> k.removePrefix("length").toIntOrNull()?.let { lengths[it] = v.toLongOrNull() ?: -1L }
            }
        }
        return files.entries.sortedBy { it.key }.map { (idx, loc) ->
            PlaylistEntryItem(location = loc, title = titles[idx].orEmpty(), durationSec = lengths[idx] ?: -1L)
        }
    }

    fun formatPls(entries: List<PlaylistEntryItem>): String = buildString {
        appendLine("[playlist]")
        entries.forEachIndexed { idx, e ->
            val n = idx + 1
            appendLine("File$n=${e.location}")
            if (e.title.isNotBlank()) appendLine("Title$n=${e.title}")
            appendLine("Length$n=${e.durationSec}")
        }
        appendLine("NumberOfEntries=${entries.size}")
        appendLine("Version=2")
    }

    fun parseXspf(raw: String): List<PlaylistEntryItem> {
        val out = mutableListOf<PlaylistEntryItem>()
        runCatching {
            val parser = PodcastXmlPullParserSupport.newPullParser(raw)
            var event = parser.eventType
            var inTrack = false
            var activeTag: String? = null
            var loc = ""; var title = ""; var durMs = -1L
            val buf = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if (tag == "track") { inTrack = true; loc = ""; title = ""; durMs = -1L }
                        else if (inTrack && tag in setOf("location", "title", "duration")) { activeTag = tag; buf.setLength(0) }
                    }
                    XmlPullParser.TEXT -> if (activeTag != null) buf.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if (tag == activeTag) {
                            val txt = buf.toString().trim()
                            when (tag) {
                                "location" -> loc = txt
                                "title" -> title = txt
                                "duration" -> durMs = txt.toLongOrNull() ?: -1L
                            }
                            activeTag = null
                        } else if (tag == "track" && inTrack) {
                            if (loc.isNotBlank()) {
                                out += PlaylistEntryItem(loc, title, if (durMs > 0L) durMs / 1000L else -1L)
                            }
                            inTrack = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return out
    }

    fun formatXspf(entries: List<PlaylistEntryItem>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<playlist version="1" xmlns="http://xspf.org/ns/0/">""")
        appendLine("  <trackList>")
        entries.forEach { e ->
            appendLine("    <track>")
            appendLine("      <location>${xmlEsc(e.location)}</location>")
            if (e.title.isNotBlank()) appendLine("      <title>${xmlEsc(e.title)}</title>")
            if (e.durationSec >= 0L) appendLine("      <duration>${e.durationSec * 1000L}</duration>")
            appendLine("    </track>")
        }
        appendLine("  </trackList>")
        appendLine("</playlist>")
    }

    private fun parseAssTimestampMs(raw: String): Long? {
        val m = ASS_TIME_REGEX.matchEntire(raw) ?: return null
        val h = m.groupValues[1].toLong()
        val min = m.groupValues[2].toLong()
        val s = m.groupValues[3].toLong()
        val cs = m.groupValues[4].toLong()
        return (h * 3600L + min * 60L + s) * 1000L + cs * 10L
    }

    private fun formatAssTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalCs = safe / 10L
        val cs = totalCs % 100L
        val totalS = totalCs / 100L
        val s = totalS % 60L
        val m = (totalS / 60L) % 60L
        val h = totalS / 3600L
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, cs)
    }

    private fun parseSmilClockMs(raw: String): Long? {
        val m = SMIL_TIME_REGEX.matchEntire(raw.trim()) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase(Locale.US)) {
            "ms" -> value.roundToLong()
            "m" -> (value * 60_000.0).roundToLong()
            "h" -> (value * 3_600_000.0).roundToLong()
            else -> (value * 1000.0).roundToLong()
        }
    }

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
