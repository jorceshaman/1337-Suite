package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.documents.pdf.PdfPageTextSpan
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichMathFormatter
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.danielsapps.suite1337.core.music.lyrics.LrcParser
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlParser
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import org.xmlpull.v1.XmlPullParser
import java.text.Normalizer
import java.util.Locale

/**
 * Shared plain-text extraction and sentence splitting helpers matching `RichDocumentComposeRenderer`
 * character indices so [HighlightTarget.ReflowableCharRange] spans align verbatim with Compose text.
 */
object RichBlockPlainTextExtractor {

    private val NON_NARRATIVE_TITLE_TOKENS = setOf(
        "cover", "toc", "table of contents", "contents", "copyright", "titlepage", "title page",
        "half title", "dedication", "glossary", "acknowledgments", "acknowledgements",
        "index", "colophon", "about the author", "also by", "other books by", "praise for",
        "bibliography", "endnotes", "list of illustrations", "list of figures"
    )

    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "cf",
        "vol", "no", "pp", "fig", "ch", "capt", "lt", "sgt", "col", "gen"
    )

    fun isNarrativeChapter(title: String, chapterId: String, chapterIndex: Int, totalChapters: Int): Boolean {
        val cleanTitle = title.trim().lowercase(Locale.US)
        val cleanId = chapterId.trim().lowercase(Locale.US)
        if (cleanTitle in NON_NARRATIVE_TITLE_TOKENS) return false
        for (token in NON_NARRATIVE_TITLE_TOKENS) {
            if (cleanTitle.startsWith("$token:") || cleanTitle.startsWith("$token ")) return false
            val idFile = cleanId.substringAfterLast('/').substringBeforeLast('.')
            if (idFile == token || idFile == token.replace(" ", "_") || idFile == token.replace(" ", "")) {
                return false
            }
        }
        // Only treat very short boilerplate at edges if title/id indicates front/back matter.
        if (totalChapters > 3 && (chapterIndex == 0 || chapterIndex == totalChapters - 1)) {
            if (cleanId.contains("cover") || cleanId.contains("copyright") ||
                cleanId.contains("toc") || cleanId.contains("titlepage") ||
                cleanId.contains("dedication") || cleanId.contains("glossary")
            ) {
                return false
            }
        }
        return true
    }

    /** Extracts plain text for a single top-level block identically to `buildRichAnnotatedString`. */
    fun extractBlockText(block: RichDocumentBlock): String = when (block) {
        is RichDocumentBlock.Heading -> extractRunsText(block.runs)
        is RichDocumentBlock.Paragraph -> extractRunsText(block.runs)
        is RichDocumentBlock.CodeBlock -> block.code
        is RichDocumentBlock.MathBlock -> RichMathFormatter.format(block.expression, block.isMathMl)
        is RichDocumentBlock.BlockQuote -> block.blocks.joinToString("\n") { extractBlockText(it) }
        is RichDocumentBlock.CalloutBlock ->
            (listOf(block.title) + block.blocks.map { extractBlockText(it) }).joinToString("\n")
        is RichDocumentBlock.ListBlock -> block.items.joinToString("\n") { it.plainText }
        is RichDocumentBlock.TableBlock -> buildString {
            if (block.headers.isNotEmpty()) append(block.headers.joinToString(" | ") { it.plainText })
            block.rows.forEach { row ->
                if (isNotEmpty()) append('\n')
                append(row.joinToString(" | ") { it.plainText })
            }
        }
        is RichDocumentBlock.ImageBlock -> block.altText
        RichDocumentBlock.ThematicBreak -> ""
    }

    fun extractRunsText(runs: List<RichTextRun>): String = buildString {
        runs.forEach { run ->
            val display = if (run.inlineMath != null && run.text.isBlank()) {
                RichMathFormatter.format(run.inlineMath)
            } else {
                run.text
            }
            append(display)
        }
    }

    /**
     * Splits [text] into sentence slices with exact `[startChar, endChar)` indices.
     */
    fun splitSentenceRanges(text: String): List<IntRange> {
        if (text.isBlank()) return emptyList()
        val ranges = ArrayList<IntRange>()
        var segStart = skipLeadingWs(text, 0)
        var i = segStart
        val len = text.length
        while (i < len) {
            val ch = text[i]
            val isSentenceEnd = ch == '.' || ch == '!' || ch == '?' || ch == '…' || ch == '\n'
            if (isSentenceEnd) {
                var end = i + 1
                while (end < len && text[end] in charArrayOf('"', '\'', '”', '’', ')', ']', '}', '.', '!', '?')) {
                    end++
                }
                val isAbbrev = ch == '.' && isLikelyAbbreviation(text, i)
                val isDecimal = ch == '.' && i > 0 && i + 1 < len && text[i - 1].isDigit() && text[i + 1].isDigit()
                val nextNonWs = if (end < len) text[end].isWhitespace() else true
                if (!isAbbrev && !isDecimal && (nextNonWs || ch == '\n' || end >= len)) {
                    val trimmedEnd = trimTrailingWs(text, segStart, end)
                    if (trimmedEnd > segStart) {
                        ranges += segStart until trimmedEnd
                    }
                    segStart = skipLeadingWs(text, end)
                    i = segStart
                    continue
                }
            }
            i++
        }
        if (segStart < len) {
            val trimmedEnd = trimTrailingWs(text, segStart, len)
            if (trimmedEnd > segStart) {
                ranges += segStart until trimmedEnd
            }
        }
        return ranges
    }

    fun normalizeForMatching(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.US)
        val cleaned = nfkc.replace(Regex("""[\p{Punct}“”‘’—–…]+"""), " ")
        return cleaned.replace(Regex("""\s+"""), " ").trim()
    }

    fun countWords(normalizedText: String): Int {
        if (normalizedText.isBlank()) return 0
        var count = 0
        var inWord = false
        for (ch in normalizedText) {
            if (ch.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                count++
            }
        }
        return count
    }

    private fun isLikelyAbbreviation(text: String, dotIndex: Int): Boolean {
        var s = dotIndex - 1
        while (s >= 0 && (text[s].isLetter() || text[s] == '.')) s--
        val token = text.substring(s + 1, dotIndex).lowercase(Locale.US)
        return token.length == 1 && token[0].isLetter() || token in ABBREVIATIONS
    }

    private fun skipLeadingWs(text: String, start: Int): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun trimTrailingWs(text: String, start: Int, end: Int): Int {
        var e = end
        while (e > start && text[e - 1].isWhitespace()) e--
        return e
    }
}

/**
 * [ReadAlongDocumentAdapter] wrapping any reflowable [RichDocumentBook] across
 * `.epub`, `.fb2`, `.fb2.zip`, `.mobi`, `.azw`, `.azw3`, `.docx`, `.odt`, `.html`, `.xhtml`, `.txt`, and `.md`.
 */
class ReflowableBookReadAlongAdapter(
    override val companionId: String,
    val book: RichDocumentBook,
    override val formatExtension: String
) : ReadAlongDocumentAdapter {

    override val displayTitle: String get() = book.title
    override val isPreTimed: Boolean = false

    private val chapterSegments: List<List<ReadAlongSegment>> =
        book.chapters.mapIndexed { chIdx, chapter ->
            buildChapterSegments(chIdx, chapter)
        }

    override val chapters: List<ReadAlongChapterDescriptor> =
        book.chapters.mapIndexed { chIdx, chapter ->
            val segs = chapterSegments[chIdx]
            val narrative = RichBlockPlainTextExtractor.isNarrativeChapter(
                title = chapter.title,
                chapterId = chapter.id,
                chapterIndex = chIdx,
                totalChapters = book.chapters.size
            )
            ReadAlongChapterDescriptor(
                chapterIndex = chIdx,
                id = chapter.id,
                title = chapter.title,
                isNarrativeBody = narrative,
                wordCount = segs.sumOf { it.wordCount },
                blockCount = chapter.blocks.size,
                segmentCount = segs.size
            )
        }

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> =
        chapterSegments.getOrElse(chapterIndex) { emptyList() }

    private fun buildChapterSegments(chapterIndex: Int, chapter: RichDocumentChapter): List<ReadAlongSegment> {
        val out = ArrayList<ReadAlongSegment>()
        var segIdx = 0
        chapter.blocks.forEachIndexed { blkIdx, block ->
            if (block is RichDocumentBlock.ImageBlock ||
                block is RichDocumentBlock.ThematicBreak ||
                block is RichDocumentBlock.CodeBlock
            ) {
                return@forEachIndexed
            }
            val blockText = RichBlockPlainTextExtractor.extractBlockText(block)
            if (blockText.isBlank()) return@forEachIndexed
            val isHeading = block is RichDocumentBlock.Heading
            val anchorId = (block as? RichDocumentBlock.Heading)?.anchorId
            val ranges = if (isHeading) {
                listOf(0 until blockText.length)
            } else {
                RichBlockPlainTextExtractor.splitSentenceRanges(blockText)
            }
            for (range in ranges) {
                val raw = blockText.substring(range.first, range.last + 1)
                val norm = RichBlockPlainTextExtractor.normalizeForMatching(raw)
                val wc = RichBlockPlainTextExtractor.countWords(norm)
                if (wc <= 0) continue
                out += ReadAlongSegment(
                    segmentIndex = segIdx++,
                    chapterIndex = chapterIndex,
                    normalizedText = norm,
                    wordCount = wc,
                    rawText = raw,
                    target = HighlightTarget.ReflowableCharRange(
                        chapterIndex = chapterIndex,
                        blockIndex = blkIdx,
                        startChar = range.first,
                        endChar = range.last + 1,
                        anchorId = anchorId
                    )
                )
            }
        }
        return out
    }
}

/**
 * Single parsed `<par>` timing entry from a W3C `.smil` / EPUB 3 Media Overlay document.
 */
data class SmilParEntry(
    val id: String,
    val textSrc: String,
    val textFragmentId: String?,
    val inlineText: String,
    val audioSrc: String,
    val clipBeginMs: Long,
    val clipEndMs: Long
)

/**
 * Pure-Kotlin W3C `.smil` / EPUB 3 Media Overlay parser using [PodcastXmlPullParserSupport].
 */
object SmilMediaOverlayParser {

    fun parse(smilXml: String): List<SmilParEntry> {
        if (smilXml.isBlank()) return emptyList()
        val sanitized = smilXml
            .replace(Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE), "")
            .trim()
        val parser = PodcastXmlPullParserSupport.newPullParser(sanitized)
        val entries = ArrayList<SmilParEntry>()
        var event = parser.eventType
        var inPar = false
        var inText = false
        var parId = ""
        var textSrc = ""
        val inlineBuf = StringBuilder()
        var audioSrc = ""
        var clipBeginMs = 0L
        var clipEndMs = 0L

        runCatching {
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)?.substringAfter(':').orEmpty()
                        when (tag) {
                            "par" -> {
                                inPar = true
                                parId = parser.getAttributeValue(null, "id").orEmpty()
                                textSrc = ""
                                inlineBuf.setLength(0)
                                audioSrc = ""
                                clipBeginMs = 0L
                                clipEndMs = 0L
                            }
                            "text" -> if (inPar) {
                                inText = true
                                textSrc = parser.getAttributeValue(null, "src").orEmpty()
                            }
                            "audio" -> if (inPar) {
                                audioSrc = parser.getAttributeValue(null, "src").orEmpty()
                                clipBeginMs = parseSmilClockMs(parser.getAttributeValue(null, "clipBegin"))
                                clipEndMs = parseSmilClockMs(parser.getAttributeValue(null, "clipEnd"))
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inPar && inText) {
                        inlineBuf.append(parser.text.orEmpty())
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)?.substringAfter(':').orEmpty()
                        when (tag) {
                            "text" -> inText = false
                            "par" -> {
                                if (inPar && (textSrc.isNotBlank() || inlineBuf.isNotBlank() || audioSrc.isNotBlank())) {
                                    val frag = textSrc.substringAfter('#', "").takeIf { it.isNotEmpty() }
                                    val safeEnd = clipEndMs.coerceAtLeast(clipBeginMs + 100L)
                                    entries += SmilParEntry(
                                        id = parId.ifBlank { "par_${entries.size + 1}" },
                                        textSrc = textSrc,
                                        textFragmentId = frag,
                                        inlineText = inlineBuf.toString().replace(Regex("\\s+"), " ").trim(),
                                        audioSrc = audioSrc,
                                        clipBeginMs = clipBeginMs,
                                        clipEndMs = safeEnd
                                    )
                                }
                                inPar = false
                                inText = false
                            }
                        }
                    }
                }
                event = parser.next()
            }
        }
        return entries
    }

    /**
     * Parses SMIL 3.0 clock values (`12.345s`, `450ms`, `1.5min`, `2h`, `01:02:03.450`, `02:03.4`).
     */
    fun parseSmilClockMs(raw: String?): Long {
        val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return 0L
        return when {
            clean.endsWith("ms") -> clean.removeSuffix("ms").trim().toDoubleOrNull()?.toLong()?.coerceAtLeast(0L) ?: 0L
            clean.endsWith("min") -> ((clean.removeSuffix("min").trim().toDoubleOrNull() ?: 0.0) * 60_000.0).toLong().coerceAtLeast(0L)
            clean.endsWith("h") -> ((clean.removeSuffix("h").trim().toDoubleOrNull() ?: 0.0) * 3_600_000.0).toLong().coerceAtLeast(0L)
            clean.endsWith("s") -> ((clean.removeSuffix("s").trim().toDoubleOrNull() ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
            ':' in clean -> {
                val parts = clean.split(':')
                when (parts.size) {
                    3 -> {
                        val h = parts[0].toLongOrNull() ?: 0L
                        val m = parts[1].toLongOrNull() ?: 0L
                        val s = parts[2].toDoubleOrNull() ?: 0.0
                        ((h * 3600.0 + m * 60.0 + s) * 1000.0).toLong().coerceAtLeast(0L)
                    }
                    2 -> {
                        val m = parts[0].toLongOrNull() ?: 0L
                        val s = parts[1].toDoubleOrNull() ?: 0.0
                        ((m * 60.0 + s) * 1000.0).toLong().coerceAtLeast(0L)
                    }
                    else -> 0L
                }
            }
            else -> ((clean.toDoubleOrNull() ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
        }
    }

    fun toRichDocumentBook(title: String, entries: List<SmilParEntry>): RichDocumentBook {
        val blocks = PreTimedTranscriptReadAlongAdapter.groupCuesIntoProseBlocks(
            entries.mapIndexed { idx, e ->
                HighlightTarget.PreTimedCue(
                    cueId = e.id.ifBlank { "smil_$idx" },
                    startMs = e.clipBeginMs,
                    endMs = e.clipEndMs,
                    audioSrcRef = e.audioSrc
                ) to e.inlineText.ifBlank { e.textFragmentId ?: e.textSrc.ifBlank { "Segment ${idx + 1}" } }
            }
        )
        return RichDocumentBook(
            title = title,
            chapters = listOf(RichDocumentChapter(id = "smil_0", title = title, blocks = blocks)),
            formatLabel = "SMIL"
        )
    }
}

/**
 * Zero-AI [ReadAlongDocumentAdapter] for W3C `.smil` / EPUB 3 Media Overlays.
 */
class SmilMediaOverlayReadAlongAdapter(
    override val companionId: String,
    override val displayTitle: String,
    val entries: List<SmilParEntry>
) : ReadAlongDocumentAdapter {

    override val formatExtension: String = "smil"
    override val isPreTimed: Boolean = true

    private val segments: List<ReadAlongSegment> = entries.mapIndexed { idx, e ->
        val txt = e.inlineText.ifBlank { e.textFragmentId ?: e.textSrc }
        val norm = RichBlockPlainTextExtractor.normalizeForMatching(txt)
        ReadAlongSegment(
            segmentIndex = idx,
            chapterIndex = 0,
            normalizedText = norm,
            wordCount = RichBlockPlainTextExtractor.countWords(norm).coerceAtLeast(1),
            rawText = txt,
            target = HighlightTarget.PreTimedCue(
                cueId = e.id,
                startMs = e.clipBeginMs,
                endMs = e.clipEndMs,
                audioSrcRef = e.audioSrc
            )
        )
    }

    override val chapters: List<ReadAlongChapterDescriptor> = listOf(
        ReadAlongChapterDescriptor(
            chapterIndex = 0,
            id = "smil_0",
            title = displayTitle,
            isNarrativeBody = true,
            wordCount = segments.sumOf { it.wordCount },
            blockCount = segments.size,
            segmentCount = segments.size
        )
    )

    private val proseLayout: Pair<List<RichDocumentBlock>, List<HighlightTarget.ReflowableCharRange>> by lazy {
        PreTimedTranscriptReadAlongAdapter.groupCuesIntoProseWithRanges(
            entries.mapIndexed { idx, e ->
                HighlightTarget.PreTimedCue(
                    cueId = e.id.ifBlank { "smil_$idx" },
                    startMs = e.clipBeginMs,
                    endMs = e.clipEndMs,
                    audioSrcRef = e.audioSrc
                ) to e.inlineText.ifBlank { e.textFragmentId ?: e.textSrc.ifBlank { "Segment ${idx + 1}" } }
            }
        )
    }

    fun proseRangeForSegment(segmentIndex: Int): HighlightTarget.ReflowableCharRange? =
        proseLayout.second.getOrNull(segmentIndex)

    fun segmentIndexForProseChar(blockIndex: Int, charOffset: Int): Int? {
        val ranges = proseLayout.second
        val exact = ranges.indexOfFirst { it.blockIndex == blockIndex && charOffset in it.startChar..it.endChar }
        if (exact >= 0) return exact
        return ranges.withIndex().filter { it.value.blockIndex == blockIndex }
            .minByOrNull { kotlin.math.abs(it.value.startChar - charOffset) }?.index
    }

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> =
        if (chapterIndex == 0) segments else emptyList()
}

/**
 * Zero-AI [ReadAlongDocumentAdapter] for pre-timed `.srt`, `.vtt`, `.lrc`, Whisper `.json`,
 * and Podcasting 2.0 JSON/VTT/SRT transcripts. Also builds readable left-aligned prose blocks
 * for `EpubReaderScreen`.
 */
class PreTimedTranscriptReadAlongAdapter(
    override val companionId: String,
    override val displayTitle: String,
    override val formatExtension: String,
    val cues: List<Pair<HighlightTarget.PreTimedCue, String>>
) : ReadAlongDocumentAdapter {

    override val isPreTimed: Boolean = true

    private val segments: List<ReadAlongSegment> = cues.mapIndexed { idx, (cue, text) ->
        val norm = RichBlockPlainTextExtractor.normalizeForMatching(text)
        ReadAlongSegment(
            segmentIndex = idx,
            chapterIndex = 0,
            normalizedText = norm,
            wordCount = RichBlockPlainTextExtractor.countWords(norm).coerceAtLeast(1),
            rawText = text,
            target = cue
        )
    }

    override val chapters: List<ReadAlongChapterDescriptor> = listOf(
        ReadAlongChapterDescriptor(
            chapterIndex = 0,
            id = "transcript_0",
            title = displayTitle,
            isNarrativeBody = true,
            wordCount = segments.sumOf { it.wordCount },
            blockCount = segments.size,
            segmentCount = segments.size
        )
    )

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> =
        if (chapterIndex == 0) segments else emptyList()

    private val proseLayout: Pair<List<RichDocumentBlock>, List<HighlightTarget.ReflowableCharRange>> by lazy {
        groupCuesIntoProseWithRanges(cues)
    }

    fun proseRangeForSegment(segmentIndex: Int): HighlightTarget.ReflowableCharRange? =
        proseLayout.second.getOrNull(segmentIndex)

    fun segmentIndexForProseChar(blockIndex: Int, charOffset: Int): Int? {
        val ranges = proseLayout.second
        val exact = ranges.indexOfFirst { it.blockIndex == blockIndex && charOffset in it.startChar..it.endChar }
        if (exact >= 0) return exact
        return ranges.withIndex().filter { it.value.blockIndex == blockIndex }
            .minByOrNull { kotlin.math.abs(it.value.startChar - charOffset) }?.index
    }

    fun toProseBook(): RichDocumentBook {
        return RichDocumentBook(
            title = displayTitle,
            chapters = listOf(RichDocumentChapter(id = "transcript_0", title = displayTitle, blocks = proseLayout.first)),
            formatLabel = formatExtension.uppercase(Locale.US)
        )
    }

    companion object {
        fun fromRawText(
            companionId: String,
            displayTitle: String,
            formatExtension: String,
            rawText: String
        ): PreTimedTranscriptReadAlongAdapter {
            val ext = formatExtension.lowercase(Locale.US).trimStart('.')
            val parsed: List<Pair<HighlightTarget.PreTimedCue, String>> = when (ext) {
                "srt" -> SubtitleAndLrcFormatter.parseSrt(rawText).map { cue ->
                    HighlightTarget.PreTimedCue(cue.id, cue.startMs, cue.endMs) to cue.text
                }
                "vtt" -> SubtitleAndLrcFormatter.parseVtt(rawText).map { cue ->
                    HighlightTarget.PreTimedCue(cue.id, cue.startMs, cue.endMs) to cue.text
                }
                "lrc" -> {
                    val doc = LrcParser.parse(rawText)
                    doc.lines.mapIndexed { idx, line ->
                        val nextStart = doc.lines.getOrNull(idx + 1)?.timestampMs ?: (line.timestampMs + 4_000L)
                        HighlightTarget.PreTimedCue(
                            cueId = "lrc_$idx",
                            startMs = line.timestampMs,
                            endMs = nextStart.coerceAtLeast(line.timestampMs + 400L)
                        ) to line.text
                    }
                }
                "json" -> parseJsonTranscriptCues(rawText)
                else -> PodcastXmlParser.parseTranscript(rawText, ext).mapIndexed { idx, c ->
                    HighlightTarget.PreTimedCue("pod_$idx", c.startMs, c.endMs.coerceAtLeast(c.startMs + 250L), c.speaker) to c.text
                }
            }
            return PreTimedTranscriptReadAlongAdapter(companionId, displayTitle, ext, parsed)
        }

        private fun parseJsonTranscriptCues(rawJson: String): List<Pair<HighlightTarget.PreTimedCue, String>> {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyList()
            val segments = root.array("segments")?.objects().orEmpty()
            if (segments.isNotEmpty()) {
                return segments.mapIndexedNotNull { idx, obj ->
                    val text = (obj.nonBlankString("text") ?: obj.nonBlankString("body"))?.trim()
                        ?: return@mapIndexedNotNull null
                    val startMs = ((obj.double("start") ?: obj.double("startTime") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    val endMs = ((obj.double("end") ?: obj.double("endTime") ?: ((startMs + 2_000L) / 1000.0)) * 1000.0)
                        .toLong().coerceAtLeast(startMs + 150L)
                    val speaker = obj.string("speaker").orEmpty()
                    HighlightTarget.PreTimedCue("json_$idx", startMs, endMs, speaker) to text
                }
            }
            val words = root.array("words")?.objects().orEmpty()
            if (words.isNotEmpty()) {
                return words.mapIndexedNotNull { idx, obj ->
                    val text = (obj.nonBlankString("word") ?: obj.nonBlankString("text"))?.trim()
                        ?: return@mapIndexedNotNull null
                    val startMs = ((obj.double("start") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    val endMs = ((obj.double("end") ?: ((startMs + 300L) / 1000.0)) * 1000.0).toLong().coerceAtLeast(startMs + 50L)
                    HighlightTarget.PreTimedCue("jw_$idx", startMs, endMs) to text
                }
            }
            return emptyList()
        }

        /**
         * Groups timed cues into flowing left-aligned prose paragraphs while inserting paragraph
         * breaks on speaker changes or silence gaps `>= 1.8s` (or every ~6 cues for readability).
         */
        fun groupCuesIntoProseBlocks(
            cues: List<Pair<HighlightTarget.PreTimedCue, String>>
        ): List<RichDocumentBlock> = groupCuesIntoProseWithRanges(cues).first

        fun groupCuesIntoProseWithRanges(
            cues: List<Pair<HighlightTarget.PreTimedCue, String>>
        ): Pair<List<RichDocumentBlock>, List<HighlightTarget.ReflowableCharRange>> {
            if (cues.isEmpty()) return emptyList<RichDocumentBlock>() to emptyList()
            val blocks = ArrayList<RichDocumentBlock>()
            val ranges = ArrayList<HighlightTarget.ReflowableCharRange>(cues.size)
            val buf = StringBuilder()
            var lastEndMs = cues.first().first.startMs
            var lastSpeaker = ""
            var cuesInPara = 0

            fun flush() {
                val txt = buf.toString().trim()
                if (txt.isNotEmpty()) {
                    blocks += RichDocumentBlock.Paragraph(listOf(RichTextRun(txt)))
                }
                buf.setLength(0)
                cuesInPara = 0
            }

            for ((cue, rawText) in cues) {
                val clean = rawText.replace('\r', ' ').replace('\n', ' ').trim()
                if (clean.isEmpty()) {
                    ranges += HighlightTarget.ReflowableCharRange(0, blocks.size, 0, 0)
                    continue
                }
                val gap = (cue.startMs - lastEndMs).coerceAtLeast(0L)
                val speakerChanged = cue.speaker.isNotBlank() && cue.speaker != lastSpeaker
                if (buf.isNotEmpty() && (speakerChanged || gap >= 1_800L || cuesInPara >= 6)) {
                    flush()
                }
                if (buf.isEmpty() && cue.speaker.isNotBlank()) {
                    buf.append(cue.speaker).append(": ")
                } else if (buf.isNotEmpty()) {
                    buf.append(' ')
                }
                val startChar = buf.length
                buf.append(clean)
                val endChar = buf.length
                ranges += HighlightTarget.ReflowableCharRange(
                    chapterIndex = 0,
                    blockIndex = blocks.size,
                    startChar = startChar,
                    endChar = endChar
                )
                lastEndMs = cue.endMs.coerceAtLeast(cue.startMs)
                if (cue.speaker.isNotBlank()) lastSpeaker = cue.speaker
                cuesInPara++
            }
            flush()
            return blocks to ranges
        }
    }
}

/**
 * [ReadAlongDocumentAdapter] wrapping PDF text spans with normalized page bounds.
 */
class PdfReadAlongAdapter(
    override val companionId: String,
    override val displayTitle: String,
    private val spansByPage: List<List<PdfPageTextSpan>>
) : ReadAlongDocumentAdapter {

    override val formatExtension: String = "pdf"
    override val isPreTimed: Boolean = false

    private val segmentsByPage: List<List<ReadAlongSegment>> = spansByPage.mapIndexed { pageIdx, spans ->
        spans.mapIndexedNotNull { spanIdx, span ->
            val norm = RichBlockPlainTextExtractor.normalizeForMatching(span.text)
            val wc = RichBlockPlainTextExtractor.countWords(norm)
            if (wc <= 0) return@mapIndexedNotNull null
            val rects = span.boundsNorm
                .map { normRectF(it.left, it.top, it.right, it.bottom) }
                .ifEmpty { listOf(normRectF(0f, 0f, 1f, 1f)) }
            ReadAlongSegment(
                segmentIndex = spanIdx,
                chapterIndex = pageIdx,
                normalizedText = norm,
                wordCount = wc,
                rawText = span.text,
                target = HighlightTarget.PdfPageBounds(
                    pageIndex = pageIdx,
                    normalizedRects = rects
                )
            )
        }
    }

    override val chapters: List<ReadAlongChapterDescriptor> = segmentsByPage.mapIndexed { pageIdx, segs ->
        ReadAlongChapterDescriptor(
            chapterIndex = pageIdx,
            id = "pdf_page_$pageIdx",
            title = "Page ${pageIdx + 1}",
            isNarrativeBody = true,
            wordCount = segs.sumOf { it.wordCount },
            blockCount = segs.size,
            segmentCount = segs.size
        )
    }

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> =
        segmentsByPage.getOrElse(chapterIndex) { emptyList() }
}
