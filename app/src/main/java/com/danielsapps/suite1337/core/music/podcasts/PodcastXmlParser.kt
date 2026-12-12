package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import org.xmlpull.v1.XmlPullParser
import java.io.Reader
import java.io.StringReader
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * [XmlPullParser]-based RSS 2.0 / Atom parser with `itunes:` metadata, `content:encoded`
 * show notes, and Podcasting 2.0 (`podcast:guid`, `podcast:chapters`, Podlove `psc:chapters`,
 * `podcast:transcript`) support.
 */
object PodcastXmlParser {

    fun parseFeed(feedUrl: String, xml: String): ParsedPodcastFeed =
        parseFeed(feedUrl, StringReader(xml))

    fun parseFeed(feedUrl: String, reader: Reader): ParsedPodcastFeed {
        val parser = PodcastXmlPullParserSupport.newPullParser(reader)
        var showTitle = ""
        var showAuthor = ""
        var showDesc = ""
        var showArtwork = ""
        var showLink = ""
        var showGuid = ""
        var inItem = false
        var inChannelImage = false
        var currentTag = ""
        var currentPrefix = ""

        var epGuid = ""
        var epTitle = ""
        var epAuthor = ""
        var epPubDateMs = 0L
        var epDurationMs = 0L
        var epEnclosureUrl = ""
        var epEnclosureType = "audio/mpeg"
        var epEnclosureLen = 0L
        var epArtwork = ""
        var epNotes = ""
        var epSeason: Int? = null
        var epNumber: Int? = null
        var epChaptersUrl = ""
        var epChaptersType = ""
        val epInlineChapters = mutableListOf<PodcastChapter>()
        val epTranscripts = mutableListOf<PodcastTranscriptRef>()
        val episodes = mutableListOf<ParsedPodcastEpisode>()

        fun resetItem() {
            epGuid = ""
            epTitle = ""
            epAuthor = ""
            epPubDateMs = 0L
            epDurationMs = 0L
            epEnclosureUrl = ""
            epEnclosureType = "audio/mpeg"
            epEnclosureLen = 0L
            epArtwork = ""
            epNotes = ""
            epSeason = null
            epNumber = null
            epChaptersUrl = ""
            epChaptersType = ""
            epInlineChapters.clear()
            epTranscripts.clear()
        }

        var hasRootFeed = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val localName = parser.name?.lowercase(Locale.US).orEmpty()
                    val prefix = parser.prefix?.lowercase(Locale.US).orEmpty()
                    currentTag = localName
                    currentPrefix = prefix
                    val ns = parser.namespace.orEmpty().lowercase(Locale.US)
                    val isItunes = prefix == "itunes" || "itunes.com" in ns
                    val isPodcast20 = prefix == "podcast" || "podcastindex.org" in ns
                    val isPsc = prefix == "psc" || "podlove.org/simple-chapters" in ns
                    val isContent = prefix == "content" || "purl.org/rss/1.0/modules/content" in ns

                    when {
                        localName == "rss" || localName == "feed" || localName == "channel" -> hasRootFeed = true
                        localName == "item" || localName == "entry" -> {
                            inItem = true
                            resetItem()
                        }
                        !inItem && localName == "image" && !isItunes -> inChannelImage = true
                        isItunes && localName == "image" -> {
                            val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                            if (href.isNotEmpty()) {
                                if (inItem) epArtwork = href else if (showArtwork.isBlank()) showArtwork = href
                            }
                        }
                        inItem && localName == "enclosure" -> {
                            epEnclosureUrl = parser.getAttributeValue(null, "url").orEmpty().trim()
                            epEnclosureType = parser.getAttributeValue(null, "type").orEmpty().ifBlank { "audio/mpeg" }
                            epEnclosureLen = parser.getAttributeValue(null, "length")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                        }
                        inItem && localName == "link" -> {
                            val rel = parser.getAttributeValue(null, "rel").orEmpty()
                            val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                            if (rel.equals("enclosure", true) && href.isNotEmpty()) {
                                epEnclosureUrl = href
                                epEnclosureType = parser.getAttributeValue(null, "type").orEmpty().ifBlank { "audio/mpeg" }
                                epEnclosureLen = parser.getAttributeValue(null, "length")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                            }
                        }
                        inItem && isPodcast20 && localName == "chapters" -> {
                            val url = parser.getAttributeValue(null, "url").orEmpty().trim()
                            val type = parser.getAttributeValue(null, "type").orEmpty().ifBlank { "application/json+chapters" }
                            if (url.isNotEmpty()) {
                                epChaptersUrl = url
                                epChaptersType = type
                            }
                        }
                        inItem && isPsc && localName == "chapter" -> {
                            val startRaw = parser.getAttributeValue(null, "start").orEmpty()
                            val titleRaw = parser.getAttributeValue(null, "title").orEmpty().ifBlank { "Chapter" }
                            val href = parser.getAttributeValue(null, "href").orEmpty()
                            val img = parser.getAttributeValue(null, "image").orEmpty()
                            val startMs = parseDurationMs(startRaw)
                            epInlineChapters += PodcastChapter(
                                title = titleRaw,
                                startMs = startMs,
                                url = href,
                                imgUrl = img
                            )
                        }
                        inItem && isPodcast20 && localName == "transcript" -> {
                            val url = parser.getAttributeValue(null, "url").orEmpty().trim()
                            val type = parser.getAttributeValue(null, "type").orEmpty().ifBlank { "text/plain" }
                            val lang = parser.getAttributeValue(null, "language").orEmpty()
                            if (url.isNotEmpty()) {
                                epTranscripts += PodcastTranscriptRef(url = url, type = type, language = lang)
                            }
                        }
                        !inItem && localName == "link" -> {
                            val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                            if (href.isNotEmpty() && showLink.isBlank()) showLink = href
                        }
                    }

                    // Store namespace flags inside currentPrefix fallback
                    if (isItunes) currentPrefix = "itunes"
                    else if (isPodcast20) currentPrefix = "podcast"
                    else if (isContent) currentPrefix = "content"
                }

                XmlPullParser.TEXT -> {
                    val text = parser.text.orEmpty().trim()
                    if (text.isNotEmpty()) {
                        if (!inItem) {
                            when {
                                inChannelImage && currentTag == "url" -> if (showArtwork.isBlank()) showArtwork = text
                                currentTag == "title" && showTitle.isBlank() -> showTitle = text
                                currentTag == "author" && (currentPrefix == "itunes" || showAuthor.isBlank()) -> showAuthor = text
                                currentTag == "description" || currentTag == "subtitle" -> if (showDesc.isBlank()) showDesc = sanitizeShowNotes(text)
                                currentPrefix == "itunes" && currentTag == "summary" -> showDesc = sanitizeShowNotes(text)
                                currentTag == "link" && showLink.isBlank() -> showLink = text
                                currentPrefix == "podcast" && currentTag == "guid" -> showGuid = text
                            }
                        } else {
                            when {
                                currentTag == "guid" || currentTag == "id" -> if (epGuid.isBlank()) epGuid = text
                                currentTag == "title" && epTitle.isBlank() -> epTitle = text
                                currentTag == "author" && (currentPrefix == "itunes" || epAuthor.isBlank()) -> epAuthor = text
                                currentTag == "pubdate" || currentTag == "published" || currentTag == "updated" -> {
                                    val parsed = parsePubDateMs(text)
                                    if (parsed > 0L) epPubDateMs = parsed
                                }
                                currentPrefix == "itunes" && currentTag == "duration" -> epDurationMs = parseDurationMs(text)
                                currentPrefix == "itunes" && currentTag == "season" -> epSeason = text.toIntOrNull()
                                currentPrefix == "itunes" && currentTag == "episode" -> epNumber = text.toIntOrNull()
                                currentPrefix == "content" && currentTag == "encoded" -> epNotes = sanitizeShowNotes(text)
                                currentTag == "description" || (currentPrefix == "itunes" && currentTag == "summary") -> {
                                    if (epNotes.isBlank()) epNotes = sanitizeShowNotes(text)
                                }
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val localName = parser.name?.lowercase(Locale.US).orEmpty()
                    when {
                        localName == "item" || localName == "entry" -> {
                            inItem = false
                            if (epEnclosureUrl.isNotBlank()) {
                                val resolvedGuid = epGuid.ifBlank { epEnclosureUrl }
                                val id = PodcastIdSupport.episodeIdFor(feedUrl, resolvedGuid)
                                val finalizedChapters = finalizeChapters(epInlineChapters.sortedBy { it.startMs }, epDurationMs)
                                episodes += ParsedPodcastEpisode(
                                    episodeId = id,
                                    feedUrl = feedUrl,
                                    guid = resolvedGuid,
                                    title = epTitle.ifBlank { "Untitled Episode" },
                                    author = epAuthor.ifBlank { showAuthor },
                                    pubDateMs = epPubDateMs,
                                    durationMs = epDurationMs,
                                    enclosureUrl = epEnclosureUrl,
                                    enclosureMimeType = epEnclosureType,
                                    enclosureBytes = epEnclosureLen,
                                    artworkUrl = epArtwork.ifBlank { showArtwork },
                                    showNotesText = epNotes,
                                    seasonNumber = epSeason,
                                    episodeNumber = epNumber,
                                    chaptersUrl = epChaptersUrl,
                                    chaptersType = epChaptersType,
                                    inlineChapters = finalizedChapters,
                                    transcripts = epTranscripts.toList()
                                )
                            }
                        }
                        localName == "image" -> inChannelImage = false
                    }
                    currentTag = ""
                    currentPrefix = ""
                }
            }
            event = parser.next()
        }

        if (!hasRootFeed) {
            throw PodcastFeedParseException("Missing RSS <channel> or Atom <feed> element.")
        }
        return ParsedPodcastFeed(
            feedUrl = feedUrl,
            title = showTitle.ifBlank { feedUrl.substringAfter("://").substringBefore('/') },
            author = showAuthor,
            description = showDesc,
            artworkUrl = showArtwork,
            websiteUrl = showLink,
            podcastGuid = showGuid,
            episodes = episodes
        )
    }

    /** Parses Podcasting 2.0 JSON Chapters (`application/json+chapters`). */
    fun parsePodcasting20ChaptersJson(json: String, totalDurationMs: Long = 0L): List<PodcastChapter> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("chapters") ?: return emptyList()
        val raw = arr.objects().mapNotNull { obj ->
            val startSec = obj.double("startTime") ?: return@mapNotNull null
            PodcastChapter(
                title = obj.nonBlankString("title") ?: "Chapter",
                startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L),
                url = obj.string("url").orEmpty(),
                imgUrl = obj.string("img").orEmpty()
            )
        }.sortedBy { it.startMs }
        return finalizeChapters(raw, totalDurationMs)
    }

    /** Parses SRT, WebVTT, Podcasting 2.0 JSON transcripts, or plain text into cues. */
    fun parseTranscript(raw: String, mimeType: String): List<PodcastTranscriptCue> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val lowerMime = mimeType.lowercase(Locale.US)
        return when {
            "json" in lowerMime || trimmed.startsWith("{") -> parseJsonTranscript(trimmed)
            "vtt" in lowerMime || trimmed.startsWith("WEBVTT") -> parseSrtOrVttTranscript(trimmed)
            "srt" in lowerMime || "-->" in trimmed -> parseSrtOrVttTranscript(trimmed)
            else -> trimmed.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { PodcastTranscriptCue(0L, 0L, text = it) }
        }
    }

    private fun parseJsonTranscript(json: String): List<PodcastTranscriptCue> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val segments = root.array("segments") ?: return emptyList()
        return segments.objects().mapNotNull { obj ->
            val body = obj.nonBlankString("body") ?: return@mapNotNull null
            val startMs = ((obj.double("startTime") ?: 0.0) * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = ((obj.double("endTime") ?: 0.0) * 1000.0).toLong().coerceAtLeast(startMs)
            val speaker = obj.string("speaker").orEmpty()
            PodcastTranscriptCue(startMs = startMs, endMs = endMs, speaker = speaker, text = body)
        }
    }

    private fun parseSrtOrVttTranscript(raw: String): List<PodcastTranscriptCue> {
        val cues = mutableListOf<PodcastTranscriptCue>()
        val blocks = raw.replace("\r\n", "\n").split("\n\n")
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty() || lines[0].startsWith("WEBVTT") || lines[0].startsWith("NOTE")) continue
            val timingIdx = lines.indexOfFirst { "-->" in it }
            if (timingIdx < 0) continue
            val timingParts = lines[timingIdx].split("-->")
            val startMs = parseDurationMs(timingParts.getOrNull(0).orEmpty())
            val endMs = parseDurationMs(timingParts.getOrNull(1)?.substringBefore(' ').orEmpty()).coerceAtLeast(startMs)
            val textLines = lines.drop(timingIdx + 1)
            val text = sanitizeShowNotes(textLines.joinToString(" "))
            if (text.isNotEmpty()) {
                cues += PodcastTranscriptCue(startMs = startMs, endMs = endMs, text = text)
            }
        }
        return cues
    }

    fun parseDurationMs(raw: String?): Long {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return 0L
        clean.toDoubleOrNull()?.let { sec ->
            return (sec * 1000.0).toLong().coerceAtLeast(0L)
        }
        val normalized = clean.replace(',', '.')
        val parts = normalized.split(':')
        return when (parts.size) {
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

    fun parsePubDateMs(raw: String?): Long {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return 0L
        return runCatching { ZonedDateTime.parse(clean, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(clean).toEpochMilli() }
            .recoverCatching { ZonedDateTime.parse(clean, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }

    fun sanitizeShowNotes(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|h[1-6])>"), "\n")
            .replace(Regex("(?i)</?(?:b|i|em|strong|span|u|a|code|small|mark|sup|sub)\\b[^>]*>"), "")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .lines()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun finalizeChapters(
        sorted: List<PodcastChapter>,
        totalDurationMs: Long
    ): List<PodcastChapter> {
        if (sorted.isEmpty()) return emptyList()
        return sorted.mapIndexed { idx, ch ->
            val nextStart = sorted.getOrNull(idx + 1)?.startMs ?: totalDurationMs
            ch.copy(endMs = nextStart.coerceAtLeast(ch.startMs))
        }
    }
}
