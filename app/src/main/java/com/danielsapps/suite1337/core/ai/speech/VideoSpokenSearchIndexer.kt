package com.danielsapps.suite1337.core.ai.speech

import com.danielsapps.suite1337.data.local.VideoTranscriptIndexDao
import com.danielsapps.suite1337.data.local.VideoTranscriptIndexEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Parses `.srt` / `.vtt` subtitle cues and persists them in [VideoTranscriptIndexDao] so
 * `SearchScreen` can jump directly to spoken dialogue timestamps inside videos.
 */
class VideoSpokenSearchIndexer(
    private val transcriptDao: VideoTranscriptIndexDao
) {
    suspend fun indexCuesForVideo(
        videoUriString: String,
        cues: List<TranscriptCue>,
        languageCode: String? = null
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val entities = cues.filter { it.text.isNotBlank() }.map { cue ->
            VideoTranscriptIndexEntity(
                uri = videoUriString,
                startMs = cue.startMs.coerceAtLeast(0L),
                endMs = cue.endMs.coerceAtLeast(cue.startMs),
                text = cue.text.trim(),
                languageCode = languageCode,
                updatedAtMs = now
            )
        }
        transcriptDao.replaceForUri(videoUriString, entities)
    }

    suspend fun indexSidecarSubtitleFile(
        videoUriString: String,
        subtitleFile: File,
        languageCode: String? = null
    ): Int = withContext(Dispatchers.IO) {
        if (!subtitleFile.isFile) return@withContext 0
        val raw = runCatching { subtitleFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return@withContext 0
        val cues = parseSrtOrVttCues(raw)
        if (cues.isEmpty()) return@withContext 0
        indexCuesForVideo(videoUriString, cues, languageCode)
        cues.size
    }

    companion object {
        private val TIME_RANGE_REGEX = Regex(
            """(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{3})"""
        )

        fun parseSrtOrVttCues(raw: String): List<TranscriptCue> {
            val lines = raw.replace("\r\n", "\n").lines()
            val out = mutableListOf<TranscriptCue>()
            var i = 0
            while (i < lines.size) {
                val match = TIME_RANGE_REGEX.find(lines[i])
                if (match == null) {
                    i++
                    continue
                }
                val startMs = toMs(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
                val endMs = toMs(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    textLines += lines[i].replace(Regex("""<[^>]+>"""), "").trim()
                    i++
                }
                val text = textLines.joinToString(" ").trim()
                if (text.isNotEmpty()) {
                    out += TranscriptCue(
                        id = "idx_${out.size + 1}",
                        startMs = startMs,
                        endMs = endMs.coerceAtLeast(startMs),
                        text = text
                    )
                }
            }
            return out
        }

        private fun toMs(hStr: String, mStr: String, sStr: String, msStr: String): Long {
            val h = hStr.toLongOrNull() ?: 0L
            val m = mStr.toLongOrNull() ?: 0L
            val s = sStr.toLongOrNull() ?: 0L
            val ms = msStr.toLongOrNull() ?: 0L
            return (((h * 60L + m) * 60L + s) * 1000L) + ms
        }
    }
}
