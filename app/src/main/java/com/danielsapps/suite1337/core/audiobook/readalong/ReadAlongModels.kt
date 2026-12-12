package com.danielsapps.suite1337.core.audiobook.readalong

import android.graphics.RectF
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import java.io.Closeable

/**
 * Pure-JVM safe [RectF] factory that explicitly assigns public fields so unit tests running with
 * `unitTests.isReturnDefaultValues = true` retain exact float coordinates without Robolectric.
 */
fun normRectF(left: Float, top: Float, right: Float, bottom: Float): RectF =
    RectF().also {
        it.left = left
        it.top = top
        it.right = right
        it.bottom = bottom
    }

/**
 * Target highlight geometry produced by any [ReadAlongDocumentAdapter].
 */
sealed interface HighlightTarget {
    data class ReflowableCharRange(
        val chapterIndex: Int,
        val blockIndex: Int,
        val startChar: Int,
        val endChar: Int,
        val anchorId: String? = null
    ) : HighlightTarget

    data class PreTimedCue(
        val cueId: String,
        val startMs: Long,
        val endMs: Long,
        val speaker: String = "",
        val audioSrcRef: String = ""
    ) : HighlightTarget

    data class PdfPageBounds(
        val pageIndex: Int,
        val normalizedRects: List<RectF>
    ) : HighlightTarget {
        constructor(
            pageIndex: Int,
            leftNorm: Float,
            topNorm: Float,
            rightNorm: Float,
            bottomNorm: Float
        ) : this(
            pageIndex = pageIndex,
            normalizedRects = listOf(normRectF(leftNorm, topNorm, rightNorm, bottomNorm))
        )

        val leftNorm: Float
            get() = normalizedRects.minOfOrNull { it.left } ?: 0f

        val topNorm: Float
            get() = normalizedRects.minOfOrNull { it.top } ?: 0f

        val rightNorm: Float
            get() = normalizedRects.maxOfOrNull { it.right } ?: 0f

        val bottomNorm: Float
            get() = normalizedRects.maxOfOrNull { it.bottom } ?: 0f

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PdfPageBounds) return false
            if (pageIndex != other.pageIndex) return false
            if (normalizedRects.size != other.normalizedRects.size) return false
            for (i in normalizedRects.indices) {
                val a = normalizedRects[i]
                val b = other.normalizedRects[i]
                if (a.left != b.left || a.top != b.top || a.right != b.right || a.bottom != b.bottom) {
                    return false
                }
            }
            return true
        }

        override fun hashCode(): Int {
            var result = pageIndex
            for (r in normalizedRects) {
                result = 31 * result + r.left.toBits()
                result = 31 * result + r.top.toBits()
                result = 31 * result + r.right.toBits()
                result = 31 * result + r.bottom.toBits()
            }
            return result
        }
    }

    data class ComicBubbleQuad(
        val pageIndex: Int,
        val pointsNorm: FloatArray
    ) : HighlightTarget {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ComicBubbleQuad) return false
            return pageIndex == other.pageIndex && pointsNorm.contentEquals(other.pointsNorm)
        }

        override fun hashCode(): Int {
            var result = pageIndex
            result = 31 * result + pointsNorm.contentHashCode()
            return result
        }
    }
}

/**
 * Single alignable sentence or pre-timed cue inside a companion book/transcript.
 */
data class ReadAlongSegment(
    val segmentIndex: Int,
    val chapterIndex: Int,
    val normalizedText: String,
    val wordCount: Int,
    val target: HighlightTarget,
    val rawText: String = ""
)

data class ReadAlongChapterDescriptor(
    val chapterIndex: Int,
    val id: String,
    val title: String,
    val isNarrativeBody: Boolean,
    val wordCount: Int,
    val blockCount: Int,
    val segmentCount: Int
)

/**
 * Unified Read-Along document abstraction across reflowable e-books, `.smil` overlays,
 * pre-timed transcript sidecars, PDFs, and future comic bubble adapters.
 */
interface ReadAlongDocumentAdapter : Closeable {
    val companionId: String
    val displayTitle: String
    val formatExtension: String
    val isPreTimed: Boolean
    val chapters: List<ReadAlongChapterDescriptor>

    fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment>

    fun totalNarrativeWordCount(): Int =
        chapters.filter { it.isNarrativeBody }.sumOf { it.wordCount }

    fun allSegments(): List<ReadAlongSegment> =
        chapters.flatMap { segmentsForChapter(it.chapterIndex) }

    override fun close() = Unit
}

/**
 * Companion book or transcript discovered next to an audiobook (or manually linked in Room).
 * Uses plain `String` URIs/paths so core domain logic stays 100% pure-JVM unit-testable.
 */
data class CompanionDescriptor(
    val companionId: String,
    val bookKey: String,
    val displayName: String,
    val formatExtension: String,
    val uriOrPath: String,
    val mountId: String = "",
    val path: String = "",
    val isPreTimed: Boolean = false,
    val isManualOverride: Boolean = false,
    val matchScore: Float = 0f,
    val matchReason: MatchReason = MatchReason.STEM_SIMILARITY
) {
    enum class MatchReason {
        MANUAL_LINK,
        STEM_SIMILARITY,
        SINGLE_BOOK_IN_FOLDER,
        EMBEDDED_SMIL
    }

    val isPdf: Boolean get() = formatExtension.equals("pdf", ignoreCase = true)
    val isComic: Boolean get() = formatExtension.lowercase() in ReadAlongFormats.COMIC_EXTENSIONS
    val isSmil: Boolean get() = formatExtension.equals("smil", ignoreCase = true)
    val isTimedTranscript: Boolean
        get() = formatExtension.lowercase() in ReadAlongFormats.TIMED_TRANSCRIPT_EXTENSIONS
    val opensInEpubReader: Boolean get() = !isPdf && !isComic
}

/**
 * Matching audiobook discovered when opening a standalone companion book while audio is idle.
 */
data class IdleReaderAudiobookMatch(
    val bookKey: String,
    val displayTitle: String,
    val trackUris: List<String>,
    val trackNames: List<String>,
    val trackDurationsMs: List<Long>,
    val mountId: String = "",
    val bucketId: String = "",
    val folderName: String = "",
    val resumeGlobalMs: Long = 0L,
    val isManualLink: Boolean = false
)

enum class ReadAlongSyncTier(@param:StringRes @get:StringRes val badgeLabelRes: Int) {
    IDLE(R.string.read_along_tier_idle),
    SMIL_OVERLAY(R.string.read_along_tier_smil),
    TIMED_TRANSCRIPT(R.string.read_along_tier_transcript),
    TIER0_INSTANT(R.string.read_along_tier_preview),
    LOOKAHEAD_WPM(R.string.read_along_tier_lookahead),
    SELF_CORRECTED(R.string.read_along_tier_synced),
    APPROXIMATE(R.string.read_along_tier_approx)
}

enum class ReadAlongAsrEngineChoice(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AUTO("auto", R.string.read_along_engine_auto),
    MOONSHINE_BASE("moonshine-base", R.string.read_along_engine_moonshine),
    WHISPER_SMALL("whisper-small", R.string.read_along_engine_whisper_small),
    FASTER_WHISPER("faster_whisper", R.string.read_along_engine_faster_whisper),
    CLOUD_BYOK("cloud_byok", R.string.read_along_engine_cloud_byok);

    companion object {
        fun fromId(raw: String?): ReadAlongAsrEngineChoice =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: AUTO
    }
}

enum class ReadAlongTranscriptFormat(
    val extension: String,
    val mimeType: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NONE("", "", R.string.read_along_export_none),
    SRT("srt", "application/x-subrip", R.string.read_along_export_srt),
    VTT("vtt", "text/vtt", R.string.read_along_export_vtt),
    LRC("lrc", "text/plain", R.string.read_along_export_lrc);

    companion object {
        fun fromExtension(ext: String?): ReadAlongTranscriptFormat =
            entries.firstOrNull { it.extension.equals(ext?.trimStart('.'), ignoreCase = true) } ?: NONE
    }
}

data class ReadAlongActiveHighlight(
    val chapterIndex: Int,
    val segmentIndex: Int,
    val target: HighlightTarget,
    val confidence: Float,
    val isInterpolated: Boolean,
    val isApproximate: Boolean
)

data class ReadAlongUiState(
    val isCompanionAvailable: Boolean = false,
    val companion: CompanionDescriptor? = null,
    val idleMatchingAudiobook: IdleReaderAudiobookMatch? = null,
    val syncTier: ReadAlongSyncTier = ReadAlongSyncTier.IDLE,
    val activeHighlight: ReadAlongActiveHighlight? = null,
    val activeAnchors: List<ReadAlongAnchorEntity> = emptyList(),
    val isAligningActiveChapter: Boolean = false,
    val isPreAligningNextChapter: Boolean = false,
    val alignedChapterCount: Int = 0,
    val totalNarrativeChapters: Int = 0,
    val measuredWpm: Float = DEFAULT_NARRATOR_WPM,
    val autoScrollPausedByUser: Boolean = false,
    val statusNotice: UiText? = null
) {
    companion object {
        const val DEFAULT_NARRATOR_WPM = 155f
    }
}

object ReadAlongFormats {
    val PRE_TIMED_EXTENSIONS: Set<String> = setOf("smil", "srt", "vtt", "lrc", "json")
    val TIMED_TRANSCRIPT_EXTENSIONS: Set<String> = setOf("srt", "vtt", "lrc", "json")
    val REFLOWABLE_BOOK_EXTENSIONS: Set<String> = setOf(
        "epub", "fb2", "mobi", "azw", "azw3", "kf8", "docx", "odt", "html", "htm", "xhtml", "txt", "md", "markdown"
    )
    val COMIC_EXTENSIONS: Set<String> = setOf("cbz", "cbr", "cb7", "cbt")
    val ALL_COMPANION_EXTENSIONS: Set<String> =
        PRE_TIMED_EXTENSIONS + REFLOWABLE_BOOK_EXTENSIONS + COMIC_EXTENSIONS + setOf("pdf")

    fun extractExtension(fileNameOrPath: String): String {
        val name = fileNameOrPath.substringAfterLast('/').substringAfterLast('\\')
            .substringBefore('?').substringBefore('#')
        val lower = name.lowercase()
        return when {
            lower.endsWith(".fb2.zip") -> "fb2.zip"
            lower.contains('.') -> lower.substringAfterLast('.')
            else -> ""
        }
    }

    fun isCompanionFileName(fileName: String): Boolean {
        val ext = extractExtension(fileName)
        return ext == "fb2.zip" || ext in ALL_COMPANION_EXTENSIONS
    }

    fun isPreTimedExtension(ext: String): Boolean =
        ext.lowercase().trimStart('.') in PRE_TIMED_EXTENSIONS

    fun isTranscriptExtension(ext: String): Boolean =
        ext.lowercase().trimStart('.') in TIMED_TRANSCRIPT_EXTENSIONS

    fun isAudioFileName(fileName: String): Boolean {
        val ext = extractExtension(fileName)
        return ext in setOf("mp3", "m4a", "m4b", "opus", "ogg", "oga", "flac", "mka", "aac", "wav")
    }
}
