package com.danielsapps.suite1337.core.music.lyrics

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.util.Locale

data class LyricLine(
    val timestampMs: Long,
    val text: String
)

enum class LyricsSource(@param:StringRes @get:StringRes val labelRes: Int) {
    LOCAL_CACHE(R.string.music_lyrics_source_cache),
    SIDECAR_LRC(R.string.music_lyrics_source_sidecar),
    EMBEDDED_SYNCED(R.string.music_lyrics_source_embedded_synced),
    EMBEDDED_TEXT(R.string.music_lyrics_source_embedded_text),
    LRCLIB(R.string.music_lyrics_source_lrclib),
    NAVIDROME(R.string.music_lyrics_source_navidrome),
    AI_GENERATED(R.string.music_lyrics_source_ai_generated),
    SIDECAR_TRANSCRIPT(R.string.read_along_lyrics_source_transcript),
    PODCAST_TRANSCRIPT(R.string.read_along_lyrics_source_podcast)
}

data class LyricsDocument(
    val lines: List<LyricLine> = emptyList(),
    val isSynced: Boolean = false,
    val embeddedOffsetMs: Int = 0,
    val source: LyricsSource = LyricsSource.EMBEDDED_TEXT,
    val rawText: String = ""
) {
    val isEmpty: Boolean get() = lines.isEmpty() && rawText.isBlank()
}

/**
 * Pure-Kotlin LRC parser & formatter supporting:
 * - `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]`, and `[mm:ss]` timestamps
 * - Multiple timestamps per line (chorus reuse)
 * - `[offset:+/-ms]` metadata tag
 * - Enhanced LRC inline word timestamp stripping (`<00:12.34>`)
 * - Unsynced plain-text fallback
 */
object LrcParser {

    private val timestampRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offsetTagRegex = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val metadataTagRegex = Regex("""^\[(ar|ti|al|au|by|length|re|ve|la|id):.*]$""", RegexOption.IGNORE_CASE)
    private val enhancedWordTagRegex = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    fun parse(raw: String, source: LyricsSource = LyricsSource.SIDECAR_LRC): LyricsDocument {
        if (raw.isBlank()) return LyricsDocument(source = source)

        var headerOffsetMs = 0
        val synced = ArrayList<LyricLine>()
        val plain = ArrayList<String>()

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue

            val offsetMatch = offsetTagRegex.matchEntire(line)
            if (offsetMatch != null) {
                headerOffsetMs = offsetMatch.groupValues[1].toIntOrNull()?.coerceIn(-60_000, 60_000) ?: 0
                continue
            }

            if (metadataTagRegex.matches(line)) continue

            val matches = timestampRegex.findAll(line).toList()
            if (matches.isNotEmpty()) {
                val cleanText = enhancedWordTagRegex
                    .replace(timestampRegex.replace(line, ""), "")
                    .trim()
                for (m in matches) {
                    val mins = m.groupValues[1].toLongOrNull() ?: continue
                    val secs = m.groupValues[2].toLongOrNull() ?: continue
                    val fracRaw = m.groupValues.getOrNull(3).orEmpty()
                    val ms = when (fracRaw.length) {
                        0 -> 0L
                        1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                        else -> (fracRaw.take(3).toLongOrNull() ?: 0L)
                    }
                    val totalMs = mins * 60_000L + secs * 1_000L + ms
                    synced += LyricLine(timestampMs = totalMs, text = cleanText)
                }
            } else {
                plain += line
            }
        }

        return if (synced.isNotEmpty()) {
            synced.sortBy { it.timestampMs }
            LyricsDocument(
                lines = synced,
                isSynced = true,
                embeddedOffsetMs = headerOffsetMs,
                source = source,
                rawText = raw
            )
        } else {
            LyricsDocument(
                lines = plain.map { LyricLine(timestampMs = 0L, text = it) },
                isSynced = false,
                embeddedOffsetMs = 0,
                source = if (source == LyricsSource.EMBEDDED_SYNCED) LyricsSource.EMBEDDED_TEXT else source,
                rawText = raw.trim()
            )
        }
    }

    /**
     * Binary-searches for the active lyric line index where
     * `line.timestampMs <= positionMs + embeddedOffsetMs + userOffsetMs`.
     * Returns `-1` if no synced line has started yet.
     */
    fun findActiveLineIndex(
        lines: List<LyricLine>,
        positionMs: Long,
        embeddedOffsetMs: Int = 0,
        userOffsetMs: Int = 0
    ): Int {
        if (lines.isEmpty()) return -1
        val target = positionMs + embeddedOffsetMs.toLong() + userOffsetMs.toLong()
        var low = 0
        var high = lines.lastIndex
        var best = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timestampMs <= target) {
                best = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return best
    }

    fun formatLrcTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val mins = clamped / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val cs = (clamped % 1_000L) / 10L
        return String.format(Locale.US, "[%02d:%02d.%02d]", mins, secs, cs)
    }

    fun serializeLrc(doc: LyricsDocument): String {
        if (!doc.isSynced) return doc.rawText.ifBlank { doc.lines.joinToString("\n") { it.text } }
        return buildString {
            if (doc.embeddedOffsetMs != 0) {
                append("[offset:").append(doc.embeddedOffsetMs).append("]\n")
            }
            doc.lines.forEach { line ->
                append(formatLrcTimestamp(line.timestampMs)).append(line.text).append('\n')
            }
        }.trimEnd()
    }
}
