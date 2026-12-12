package com.danielsapps.suite1337.core.remote.documents

import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

class OpdsNotConfiguredException(
    message: String = "OPDS catalog server is not configured."
) : IOException(message)

class OpdsUnreachableException(
    message: String = "OPDS catalog server is unreachable.",
    cause: Throwable? = null
) : IOException(message, cause)

class OpdsFeedParseException(
    message: String = "Unable to parse OPDS catalog feed.",
    cause: Throwable? = null
) : IOException(message, cause)

enum class OpdsBookFormat(val extension: String, val label: String, val mimeType: String) {
    EPUB("epub", "EPUB", "application/epub+zip"),
    MOBI("mobi", "MOBI", "application/x-mobipocket-ebook"),
    AZW3("azw3", "AZW3", "application/vnd.amazon.ebook"),
    FB2("fb2", "FB2", "application/x-fictionbook+xml"),
    CBZ("cbz", "CBZ", "application/vnd.comicbook+zip"),
    CBR("cbr", "CBR", "application/vnd.comicbook-rar"),
    CB7("cb7", "CB7", "application/x-cb7"),
    CBT("cbt", "CBT", "application/x-cbt"),
    PDF("pdf", "PDF", "application/pdf");

    val isComic: Boolean
        get() = this == CBZ || this == CBR || this == CB7 || this == CBT

    companion object {
        fun fromMimeOrUrl(mimeType: String?, href: String?): OpdsBookFormat? {
            val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            when (mime) {
                "application/epub+zip", "application/epub" -> return EPUB
                "application/x-mobipocket-ebook", "application/x-mobi8-ebook" -> return MOBI
                "application/vnd.amazon.ebook", "application/vnd.amazon.mobi8-ebook" -> return AZW3
                "application/x-fictionbook+xml", "application/x-fictionbook" -> return FB2
                "application/vnd.comicbook+zip", "application/x-cbz", "application/cbz" -> return CBZ
                "application/vnd.comicbook-rar", "application/x-cbr", "application/cbr" -> return CBR
                "application/x-cb7", "application/x-7z-compressed", "application/cb7" -> return CB7
                "application/x-cbt", "application/x-tar", "application/cbt" -> return CBT
                "application/pdf" -> return PDF
            }
            val cleanPath = href?.substringBefore('?')?.substringBefore('#')?.lowercase(Locale.US).orEmpty()
            val ext = cleanPath.substringAfterLast('.', "")
            if (ext == "azw") return AZW3
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

data class OpdsAcquisitionLink(
    val href: String,
    val mimeType: String,
    val format: OpdsBookFormat,
    val title: String? = null
)

data class OpdsEntry(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val author: String = "",
    val summary: String = "",
    val coverUrl: String? = null,
    val navigationHref: String? = null,
    val acquisitionLinks: List<OpdsAcquisitionLink> = emptyList(),
    val isNavigation: Boolean = navigationHref != null && acquisitionLinks.isEmpty()
)

data class OpdsFeed(
    val title: String,
    val selfUrl: String,
    val nextPageUrl: String? = null,
    val searchUrlTemplate: String? = null,
    val openSearchDescriptionUrl: String? = null,
    val isOpdsV2: Boolean = false,
    val entries: List<OpdsEntry> = emptyList()
)

object OpdsUrlResolver {

    fun resolveRootFeedUrl(baseUrl: String, config: RemoteServiceConfig): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val explicitFeed = config.remoteRootPath.trim()
        if (explicitFeed.isNotEmpty()) {
            return if (explicitFeed.startsWith("http://", true) || explicitFeed.startsWith("https://", true)) {
                explicitFeed
            } else {
                val path = if (explicitFeed.startsWith("/")) explicitFeed else "/$explicitFeed"
                "$cleanBase$path"
            }
        }
        val lower = cleanBase.lowercase(Locale.US)
        if (lower.contains("/opds") || lower.contains("/api/opds")) {
            return cleanBase
        }
        val token = config.apiKeyOrToken.trim()
        if (token.isNotEmpty() && config.username.isBlank()) {
            // Kavita OPDS feed URL format: /api/opds/<apiKey>
            return "$cleanBase/api/opds/$token"
        }
        return "$cleanBase/opds"
    }

    fun resolveRelativeUrl(baseUrl: String, href: String): String {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return baseUrl
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            return trimmed
        }
        return runCatching {
            URI(baseUrl).resolve(trimmed).toString()
        }.getOrElse {
            val baseUri = runCatching { URI(baseUrl) }.getOrNull()
            if (trimmed.startsWith("/") && baseUri?.scheme != null && baseUri.authority != null) {
                "${baseUri.scheme}://${baseUri.authority}$trimmed"
            } else {
                val cleanBase = baseUrl.trimEnd('/')
                val path = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
                "$cleanBase$path"
            }
        }
    }

    fun expandSearchTemplate(template: String, query: String): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        if (template.contains("{searchTerms}")) {
            return template.replace("{searchTerms}", encoded)
        }
        // RFC 6570 Level 1/3 query parameter expansion (e.g. {?query}, {?query,page})
        val rfcMatch = Regex("""\{\?([^}]+)\}""").find(template)
        if (rfcMatch != null) {
            val firstParam = rfcMatch.groupValues[1].split(',').firstOrNull()?.trim().orEmpty().ifBlank { "query" }
            val replacement = if (template.substring(0, rfcMatch.range.first).contains('?')) {
                "&$firstParam=$encoded"
            } else {
                "?$firstParam=$encoded"
            }
            return template.replaceRange(rfcMatch.range, replacement)
        }
        val sep = if (template.contains('?')) '&' else '?'
        return "$template${sep}query=$encoded"
    }
}

/**
 * Unified pure-Kotlin OPDS v1.2 Atom XML, OPDS v2.0 JSON, and OpenSearch XML parser supporting
 * **Kavita**, **Komga**, and **Calibre-Web** catalogs.
 */
object OpdsFeedParser {

    fun parse(payload: String, baseUrl: String, contentType: String? = null): OpdsFeed {
        val trimmed = payload.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.isEmpty()) {
            throw OpdsFeedParseException("Empty OPDS response")
        }
        val lowerMime = contentType?.lowercase(Locale.US).orEmpty()
        return if (trimmed.startsWith('{') || lowerMime.contains("opds+json") || lowerMime.contains("application/json")) {
            parseOpdsV2Json(trimmed, baseUrl)
        } else {
            parseOpdsV1AtomXml(trimmed, baseUrl)
        }
    }

    fun parseOpenSearchTemplate(xml: String, baseUrl: String): String? {
        return runCatching {
            val parser = PodcastXmlPullParserSupport.newPullParser(xml)
            var event = parser.eventType
            var fallback: String? = null
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name.equals("Url", ignoreCase = true)) {
                    val template = parser.getAttributeValue(null, "template")?.trim().orEmpty()
                    val type = parser.getAttributeValue(null, "type")?.lowercase(Locale.US).orEmpty()
                    if (template.isNotEmpty()) {
                        val resolved = OpdsUrlResolver.resolveRelativeUrl(baseUrl, template)
                        if (type.contains("atom") || type.contains("opds")) {
                            return@runCatching resolved
                        }
                        if (fallback == null) fallback = resolved
                    }
                }
                event = parser.next()
            }
            fallback
        }.getOrNull()
    }

    fun parseOpdsV1AtomXml(xml: String, baseUrl: String): OpdsFeed {
        try {
            val parser = PodcastXmlPullParserSupport.newPullParser(xml)
            var event = parser.eventType

            var feedTitle = ""
            var selfUrl = baseUrl
            var nextUrl: String? = null
            var searchTemplate: String? = null
            var openSearchDescUrl: String? = null
            val entries = mutableListOf<OpdsEntry>()

            var inEntry = false
            var curId = ""
            var curTitle = ""
            var curAuthor = ""
            var inAuthor = false
            var curSummary = ""
            var curCoverUrl: String? = null
            var curNavHref: String? = null
            val curAcqLinks = mutableListOf<OpdsAcquisitionLink>()
            var activeTag: String? = null
            val textBuf = StringBuilder()

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        when (tag) {
                            "entry" -> {
                                inEntry = true
                                curId = ""
                                curTitle = ""
                                curAuthor = ""
                                inAuthor = false
                                curSummary = ""
                                curCoverUrl = null
                                curNavHref = null
                                curAcqLinks.clear()
                            }
                            "author" -> if (inEntry) inAuthor = true
                            "link" -> {
                                val rel = parser.getAttributeValue(null, "rel")?.lowercase(Locale.US).orEmpty()
                                val type = parser.getAttributeValue(null, "type")?.lowercase(Locale.US).orEmpty()
                                val rawHref = parser.getAttributeValue(null, "href")?.trim().orEmpty()
                                val linkTitle = parser.getAttributeValue(null, "title")?.trim()
                                if (rawHref.isNotEmpty()) {
                                    val absHref = OpdsUrlResolver.resolveRelativeUrl(baseUrl, rawHref)
                                    if (!inEntry) {
                                        when {
                                            rel == "self" -> selfUrl = absHref
                                            rel == "next" -> nextUrl = absHref
                                            rel == "search" -> {
                                                if (type.contains("opensearchdescription")) {
                                                    openSearchDescUrl = absHref
                                                } else if (absHref.contains("{searchTerms}") || absHref.contains("{?")) {
                                                    searchTemplate = absHref
                                                } else if (openSearchDescUrl == null) {
                                                    openSearchDescUrl = absHref
                                                }
                                            }
                                        }
                                    } else {
                                        when {
                                            rel.contains("opds-spec.org/image") ||
                                                rel.contains("thumbnail") ||
                                                (type.startsWith("image/") && curCoverUrl == null) -> {
                                                // Prefer full image over thumbnail only if absent or current is thumbnail
                                                val isFullImage = rel == "http://opds-spec.org/image"
                                                if (curCoverUrl == null || isFullImage) {
                                                    curCoverUrl = absHref
                                                }
                                            }
                                            rel.contains("opds-spec.org/acquisition") -> {
                                                val fmt = OpdsBookFormat.fromMimeOrUrl(type, absHref)
                                                if (fmt != null && curAcqLinks.none { it.href == absHref }) {
                                                    curAcqLinks += OpdsAcquisitionLink(
                                                        href = absHref,
                                                        mimeType = type.ifBlank { fmt.mimeType },
                                                        format = fmt,
                                                        title = linkTitle
                                                    )
                                                }
                                            }
                                            rel == "subsection" ||
                                                rel == "alternate" ||
                                                type.contains("application/atom+xml") ||
                                                type.contains("opds-catalog") -> {
                                                if (curNavHref == null) {
                                                    curNavHref = absHref
                                                }
                                            }
                                            type.isNotBlank() -> {
                                                // Fallback for feeds omitting explicit acquisition rel (e.g., direct PDF/EPUB links)
                                                val fmt = OpdsBookFormat.fromMimeOrUrl(type, absHref)
                                                if (fmt != null && curAcqLinks.none { it.href == absHref }) {
                                                    curAcqLinks += OpdsAcquisitionLink(
                                                        href = absHref,
                                                        mimeType = type,
                                                        format = fmt,
                                                        title = linkTitle
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            "id", "title", "name", "summary", "content" -> {
                                activeTag = tag
                                textBuf.setLength(0)
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (activeTag != null) {
                            textBuf.append(parser.text.orEmpty())
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        val text = textBuf.toString().trim()
                        if (tag == activeTag) {
                            if (!inEntry) {
                                if (tag == "title" && feedTitle.isEmpty()) feedTitle = text
                            } else {
                                when (tag) {
                                    "id" -> if (curId.isEmpty()) curId = text
                                    "title" -> if (curTitle.isEmpty()) curTitle = text
                                    "name" -> if (inAuthor) {
                                        curAuthor = if (curAuthor.isEmpty()) text else "$curAuthor, $text"
                                    }
                                    "summary" -> if (text.isNotEmpty()) curSummary = stripHtmlTags(text)
                                    "content" -> if (curSummary.isEmpty() && text.isNotEmpty()) curSummary = stripHtmlTags(text)
                                }
                            }
                            activeTag = null
                            textBuf.setLength(0)
                        }
                        when (tag) {
                            "author" -> if (inEntry) inAuthor = false
                            "entry" -> {
                                if (inEntry) {
                                    val entryId = curId.ifBlank { curNavHref ?: curAcqLinks.firstOrNull()?.href ?: curTitle }
                                    entries += OpdsEntry(
                                        id = entryId,
                                        title = curTitle.ifBlank { "Untitled" },
                                        author = curAuthor,
                                        summary = curSummary,
                                        coverUrl = curCoverUrl,
                                        navigationHref = curNavHref,
                                        acquisitionLinks = curAcqLinks.toList(),
                                        isNavigation = curAcqLinks.isEmpty() && curNavHref != null
                                    )
                                }
                                inEntry = false
                            }
                        }
                    }
                }
                event = parser.next()
            }

            return OpdsFeed(
                title = feedTitle.ifBlank { "Catalog" },
                selfUrl = selfUrl,
                nextPageUrl = nextUrl,
                searchUrlTemplate = searchTemplate,
                openSearchDescriptionUrl = openSearchDescUrl,
                isOpdsV2 = false,
                entries = entries
            )
        } catch (e: OpdsFeedParseException) {
            throw e
        } catch (t: Throwable) {
            throw OpdsFeedParseException("Invalid OPDS Atom XML feed", t)
        }
    }

    fun parseOpdsV2Json(json: String, baseUrl: String): OpdsFeed {
        try {
            val root = MinimalJsonReader.parseObject(json)
                ?: throw OpdsFeedParseException("OPDS v2 root must be a JSON object")
            val metadata = MinimalJsonReader.asObject(root["metadata"])
            val feedTitle = MinimalJsonReader.asString(metadata?.get("title")).orEmpty().ifBlank { "Catalog" }

            var selfUrl = baseUrl
            var nextUrl: String? = null
            var searchTemplate: String? = null
            for (rawLink in MinimalJsonReader.asArray(root["links"])) {
                val link = MinimalJsonReader.asObject(rawLink) ?: continue
                val rel = extractRel(link["rel"])
                val href = MinimalJsonReader.asString(link["href"])?.trim().orEmpty()
                val templated = MinimalJsonReader.asBoolean(link["templated"]) ?: false
                if (href.isEmpty()) continue
                val absHref = OpdsUrlResolver.resolveRelativeUrl(baseUrl, href)
                when {
                    rel == "self" -> selfUrl = absHref
                    rel == "next" -> nextUrl = absHref
                    rel == "search" && (templated || absHref.contains("{?") || absHref.contains("{searchTerms}")) -> {
                        searchTemplate = absHref
                    }
                }
            }

            val entries = mutableListOf<OpdsEntry>()
            val seenNav = HashSet<String>()

            fun addNavigationList(rawItems: List<Any?>) {
                for (rawItem in rawItems) {
                    val obj = MinimalJsonReader.asObject(rawItem) ?: continue
                    val href = MinimalJsonReader.asString(obj["href"])?.trim().orEmpty()
                    val title = MinimalJsonReader.asString(obj["title"]).orEmpty().ifBlank { "Catalog" }
                    if (href.isEmpty()) continue
                    val absHref = OpdsUrlResolver.resolveRelativeUrl(baseUrl, href)
                    if (!seenNav.add(absHref)) continue
                    entries += OpdsEntry(
                        id = absHref,
                        title = title,
                        navigationHref = absHref,
                        isNavigation = true
                    )
                }
            }

            fun addPublicationsList(rawItems: List<Any?>) {
                for (rawItem in rawItems) {
                    val pub = MinimalJsonReader.asObject(rawItem) ?: continue
                    val meta = MinimalJsonReader.asObject(pub["metadata"]) ?: continue
                    val title = MinimalJsonReader.asString(meta["title"]).orEmpty().ifBlank { "Untitled" }
                    val subtitle = MinimalJsonReader.asString(meta["subtitle"]).orEmpty()
                    val identifier = MinimalJsonReader.asString(meta["identifier"]).orEmpty()
                    val description = stripHtmlTags(MinimalJsonReader.asString(meta["description"]).orEmpty())
                    val author = parseOpdsV2Authors(meta["author"])

                    var coverUrl: String? = null
                    for (rawImg in MinimalJsonReader.asArray(pub["images"])) {
                        val imgObj = MinimalJsonReader.asObject(rawImg) ?: continue
                        val imgHref = MinimalJsonReader.asString(imgObj["href"])?.trim().orEmpty()
                        if (imgHref.isNotEmpty()) {
                            coverUrl = OpdsUrlResolver.resolveRelativeUrl(baseUrl, imgHref)
                            break
                        }
                    }

                    val acqLinks = mutableListOf<OpdsAcquisitionLink>()
                    var navFallback: String? = null
                    for (rawLink in MinimalJsonReader.asArray(pub["links"])) {
                        val linkObj = MinimalJsonReader.asObject(rawLink) ?: continue
                        val href = MinimalJsonReader.asString(linkObj["href"])?.trim().orEmpty()
                        if (href.isEmpty()) continue
                        val absHref = OpdsUrlResolver.resolveRelativeUrl(baseUrl, href)
                        val rel = extractRel(linkObj["rel"])
                        val type = MinimalJsonReader.asString(linkObj["type"]).orEmpty()
                        val linkTitle = MinimalJsonReader.asString(linkObj["title"])
                        if (rel.contains("acquisition")) {
                            val fmt = OpdsBookFormat.fromMimeOrUrl(type, absHref)
                            if (fmt != null && acqLinks.none { it.href == absHref }) {
                                acqLinks += OpdsAcquisitionLink(
                                    href = absHref,
                                    mimeType = type.ifBlank { fmt.mimeType },
                                    format = fmt,
                                    title = linkTitle
                                )
                            }
                        } else if (rel == "subsection" || type.contains("opds+json")) {
                            if (navFallback == null) navFallback = absHref
                        }
                    }

                    entries += OpdsEntry(
                        id = identifier.ifBlank { acqLinks.firstOrNull()?.href ?: navFallback ?: title },
                        title = title,
                        subtitle = subtitle,
                        author = author,
                        summary = description,
                        coverUrl = coverUrl,
                        navigationHref = navFallback,
                        acquisitionLinks = acqLinks,
                        isNavigation = acqLinks.isEmpty() && navFallback != null
                    )
                }
            }

            addNavigationList(MinimalJsonReader.asArray(root["navigation"]))
            addPublicationsList(MinimalJsonReader.asArray(root["publications"]))

            for (rawGroup in MinimalJsonReader.asArray(root["groups"])) {
                val group = MinimalJsonReader.asObject(rawGroup) ?: continue
                addNavigationList(MinimalJsonReader.asArray(group["navigation"]))
                addPublicationsList(MinimalJsonReader.asArray(group["publications"]))
            }

            return OpdsFeed(
                title = feedTitle,
                selfUrl = selfUrl,
                nextPageUrl = nextUrl,
                searchUrlTemplate = searchTemplate,
                openSearchDescriptionUrl = null,
                isOpdsV2 = true,
                entries = entries
            )
        } catch (e: OpdsFeedParseException) {
            throw e
        } catch (t: Throwable) {
            throw OpdsFeedParseException("Invalid OPDS v2 JSON feed", t)
        }
    }

    private fun extractRel(rawRel: Any?): String = when (rawRel) {
        is String -> rawRel.lowercase(Locale.US)
        is List<*> -> rawRel.mapNotNull { MinimalJsonReader.asString(it) }.joinToString(" ").lowercase(Locale.US)
        else -> ""
    }

    private fun parseOpdsV2Authors(rawAuthor: Any?): String {
        return when (rawAuthor) {
            is String -> rawAuthor.trim()
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val obj = rawAuthor as Map<String, Any?>
                MinimalJsonReader.asString(obj["name"]).orEmpty().trim()
            }
            is List<*> -> rawAuthor.mapNotNull { entry ->
                when (entry) {
                    is String -> entry.trim().takeIf { it.isNotEmpty() }
                    is Map<*, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        MinimalJsonReader.asString((entry as Map<String, Any?>)["name"])?.trim()?.takeIf { it.isNotEmpty() }
                    }
                    else -> null
                }
            }.joinToString(", ")
            else -> ""
        }
    }

    private fun stripHtmlTags(raw: String): String {
        if (!raw.contains('<')) return raw.trim()
        return raw.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
