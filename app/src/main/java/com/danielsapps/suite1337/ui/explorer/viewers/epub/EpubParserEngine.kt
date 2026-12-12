package com.danielsapps.suite1337.ui.explorer.viewers.epub

import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

interface EpubEntrySource : Closeable {
    fun listPaths(): List<String>
    fun readBytes(entryPath: String): ByteArray?
}

data class EpubManifestItem(
    val id: String,
    val resolvedPath: String,
    val mediaType: String,
    val properties: String = "",
    val mediaOverlayId: String? = null
)

data class EpubSpineItem(
    val idRef: String,
    val resolvedPath: String,
    val linear: Boolean = true
)

data class EpubTocEntry(
    val title: String,
    val resolvedPath: String,
    val anchorId: String?,
    val spineIndex: Int,
    val depth: Int = 0
)

data class EpubMetadata(
    val title: String = "",
    val author: String = "",
    val language: String = "",
    val coverResolvedPath: String? = null
)

data class EpubBookPackage(
    val metadata: EpubMetadata,
    val opfDir: String,
    val manifestById: Map<String, EpubManifestItem>,
    val spine: List<EpubSpineItem>,
    val toc: List<EpubTocEntry>
)

data class EpubTextSpan(
    val start: Int,
    val end: Int,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isCode: Boolean = false,
    val linkHref: String? = null
)

sealed interface EpubContentBlock {
    val plainText: String

    data class Heading(
        val level: Int,
        val text: String,
        val spans: List<EpubTextSpan> = emptyList(),
        val anchorId: String? = null
    ) : EpubContentBlock {
        override val plainText: String get() = text
    }

    data class Paragraph(
        val text: String,
        val spans: List<EpubTextSpan> = emptyList(),
        val anchorId: String? = null
    ) : EpubContentBlock {
        override val plainText: String get() = text
    }

    data class Quote(
        val text: String,
        val spans: List<EpubTextSpan> = emptyList()
    ) : EpubContentBlock {
        override val plainText: String get() = text
    }

    data class ListItemBlock(
        val marker: String,
        val text: String,
        val spans: List<EpubTextSpan> = emptyList()
    ) : EpubContentBlock {
        override val plainText: String get() = text
    }

    data class CodeBlock(
        val code: String
    ) : EpubContentBlock {
        override val plainText: String get() = code
    }

    data class ImageBlock(
        val resolvedArchivePath: String,
        val altText: String = ""
    ) : EpubContentBlock {
        override val plainText: String get() = altText
    }

    data object DividerBlock : EpubContentBlock {
        override val plainText: String get() = ""
    }
}

data class EpubSearchHit(
    val spineIndex: Int,
    val blockIndex: Int,
    val chapterTitle: String,
    val snippet: String
)

/**
 * Pure-Kotlin EPUB 2/3 parser & XHTML sanitizer built strictly on [XmlPullParser]
 * (zero `WebView` overhead and native JVM unit-testability via [PodcastXmlPullParserSupport]).
 */
object EpubParserEngine {

    fun parsePackage(source: EpubEntrySource): EpubBookPackage {
        val containerBytes = source.readBytes("META-INF/container.xml")
            ?: throw IOException("EPUB missing META-INF/container.xml")
        val opfPath = parseContainerOpfPath(containerBytes.toString(StandardCharsets.UTF_8))
            ?: throw IOException("EPUB container.xml did not specify an OPF rootfile.")
        val safeOpfPath = normalizeArchivePath("", opfPath)
        val opfDir = safeOpfPath.substringBeforeLast('/', "")
        val opfBytes = source.readBytes(safeOpfPath)
            ?: throw IOException("EPUB OPF package not found: $safeOpfPath")

        val opf = parseOpfXml(opfBytes.toString(StandardCharsets.UTF_8), opfDir)
        val spineIndexByPath = opf.spine.withIndex().associate { it.value.resolvedPath.lowercase(Locale.US) to it.index }

        // Prefer EPUB 3 nav document, fall back to EPUB 2 NCX
        val navItem = opf.manifestById.values.firstOrNull {
            it.properties.split(' ').any { prop -> prop.equals("nav", ignoreCase = true) }
        }
        val ncxItem = opf.ncxId?.let { opf.manifestById[it] }
            ?: opf.manifestById.values.firstOrNull {
                it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                    it.resolvedPath.endsWith(".ncx", ignoreCase = true)
            }

        val tocEntries = when {
            navItem != null -> {
                val navBytes = runCatching { source.readBytes(navItem.resolvedPath) }.getOrNull()
                val navDir = navItem.resolvedPath.substringBeforeLast('/', "")
                if (navBytes != null) {
                    runCatching {
                        parseEpub3NavToc(navBytes.toString(StandardCharsets.UTF_8), navDir, spineIndexByPath)
                    }.getOrDefault(emptyList())
                } else emptyList()
            }
            else -> emptyList()
        }.ifEmpty {
            if (ncxItem != null) {
                val ncxBytes = runCatching { source.readBytes(ncxItem.resolvedPath) }.getOrNull()
                val ncxDir = ncxItem.resolvedPath.substringBeforeLast('/', "")
                if (ncxBytes != null) {
                    runCatching {
                        parseEpub2NcxToc(ncxBytes.toString(StandardCharsets.UTF_8), ncxDir, spineIndexByPath)
                    }.getOrDefault(emptyList())
                } else emptyList()
            } else emptyList()
        }

        return EpubBookPackage(
            metadata = opf.metadata,
            opfDir = opfDir,
            manifestById = opf.manifestById,
            spine = opf.spine,
            toc = tocEntries
        )
    }

    fun parseContainerOpfPath(xml: String): String? {
        return runCatching {
            val cleaned = EpubXhtmlSanitizer.escapeBareAmpersands(
                EpubXhtmlSanitizer.stripDoctypeDeclarations(xml)
            )
            val parser = PodcastXmlPullParserSupport.newPullParser(cleaned)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name.equals("rootfile", ignoreCase = true)) {
                    val path = parser.getAttributeValue(null, "full-path")?.trim()
                    if (!path.isNullOrEmpty()) return@runCatching path
                }
                event = parser.next()
            }
            null
        }.getOrNull()
    }

    /**
     * Resolves [relativeHref] relative to [baseDir] while strictly rejecting zip-slip traversal.
     */
    fun normalizeArchivePath(baseDir: String, relativeHref: String): String {
        val withoutFragment = relativeHref.substringBefore('#').substringBefore('?').trim()
            .replace('\\', '/')
        val decoded = decodePercentPath(withoutFragment)
        val combined = if (decoded.startsWith("/") || baseDir.isBlank()) {
            decoded.trimStart('/')
        } else {
            "${baseDir.trim('/')}/$decoded"
        }
        val stack = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> {
                    if (stack.isEmpty()) {
                        throw SecurityException("EPUB path escapes archive root: $relativeHref")
                    }
                    stack.removeLast()
                }
                else -> stack.addLast(segment)
            }
        }
        val joined = stack.joinToString("/")
        return ArchiveSecurityValidator.sanitizeEntryPath(joined).joinToString("/")
    }

    private fun decodePercentPath(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val code = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                    i += 3
                    continue
                }
            }
            out.append(raw[i++])
        }
        return out.toString()
    }

    private data class ParsedOpfInternal(
        val metadata: EpubMetadata,
        val manifestById: Map<String, EpubManifestItem>,
        val spine: List<EpubSpineItem>,
        val ncxId: String?
    )

    private fun parseOpfXml(xml: String, opfDir: String): ParsedOpfInternal {
        val cleaned = EpubXhtmlSanitizer.escapeBareAmpersands(
            EpubXhtmlSanitizer.stripDoctypeDeclarations(xml)
        )
        val parser = PodcastXmlPullParserSupport.newPullParser(cleaned)
        var event = parser.eventType

        var title = ""
        var author = ""
        var language = ""
        var coverMetaId: String? = null
        var ncxId: String? = null
        val manifest = LinkedHashMap<String, EpubManifestItem>()
        val rawSpine = mutableListOf<Pair<String, Boolean>>()
        var activeTag: String? = null
        val buf = StringBuilder()

        runCatching {
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        when (tag) {
                            "title", "creator", "language" -> {
                                activeTag = tag
                                buf.setLength(0)
                            }
                            "meta" -> {
                                val metaName = parser.getAttributeValue(null, "name")
                                if (metaName.equals("cover", ignoreCase = true)) {
                                    coverMetaId = parser.getAttributeValue(null, "content")?.trim()
                                }
                            }
                            "item" -> {
                                val id = parser.getAttributeValue(null, "id")?.trim().orEmpty()
                                val href = parser.getAttributeValue(null, "href")?.trim().orEmpty()
                                val mediaType = parser.getAttributeValue(null, "media-type")?.trim().orEmpty()
                                val props = parser.getAttributeValue(null, "properties")?.trim().orEmpty()
                                val mediaOverlay = parser.getAttributeValue(null, "media-overlay")?.trim()?.takeIf { it.isNotEmpty() }
                                if (id.isNotEmpty() && href.isNotEmpty()) {
                                    val resolved = runCatching { normalizeArchivePath(opfDir, href) }.getOrNull()
                                    if (resolved != null) {
                                        manifest[id] = EpubManifestItem(id, resolved, mediaType, props, mediaOverlay)
                                    }
                                }
                            }
                            "spine" -> {
                                ncxId = parser.getAttributeValue(null, "toc")?.trim()
                            }
                            "itemref" -> {
                                val idRef = parser.getAttributeValue(null, "idref")?.trim().orEmpty()
                                val linearAttr = parser.getAttributeValue(null, "linear")?.trim()
                                val isLinear = !linearAttr.equals("no", ignoreCase = true)
                                if (idRef.isNotEmpty()) rawSpine.add(idRef to isLinear)
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (activeTag != null) buf.append(parser.text.orEmpty())
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        if (tag == activeTag) {
                            val txt = buf.toString().trim()
                            when (tag) {
                                "title" -> if (title.isEmpty()) title = txt
                                "creator" -> if (txt.isNotEmpty()) {
                                    author = if (author.isEmpty()) txt else "$author, $txt"
                                }
                                "language" -> if (language.isEmpty()) language = txt
                            }
                            activeTag = null
                            buf.setLength(0)
                        }
                    }
                }
                event = parser.next()
            }
        }

        val orderedSpine = rawSpine.mapNotNull { (idRef, isLinear) ->
            val item = manifest[idRef] ?: return@mapNotNull null
            EpubSpineItem(idRef = idRef, resolvedPath = item.resolvedPath, linear = isLinear)
        }.ifEmpty {
            manifest.values
                .filter { item ->
                    val isNav = item.properties.split(' ').any { prop -> prop.equals("nav", ignoreCase = true) }
                    val isDoc = item.mediaType.contains("xhtml", ignoreCase = true) ||
                        item.mediaType.contains("html", ignoreCase = true) ||
                        item.resolvedPath.endsWith(".xhtml", ignoreCase = true) ||
                        item.resolvedPath.endsWith(".html", ignoreCase = true) ||
                        item.resolvedPath.endsWith(".htm", ignoreCase = true)
                    !isNav && isDoc
                }
                .map { item -> EpubSpineItem(idRef = item.id, resolvedPath = item.resolvedPath, linear = true) }
        }

        val coverPath = manifest.values.firstOrNull {
            it.properties.split(' ').any { prop -> prop.equals("cover-image", ignoreCase = true) }
        }?.resolvedPath ?: coverMetaId?.let { manifest[it]?.resolvedPath }

        return ParsedOpfInternal(
            metadata = EpubMetadata(
                title = title,
                author = author,
                language = language,
                coverResolvedPath = coverPath
            ),
            manifestById = manifest,
            spine = orderedSpine,
            ncxId = ncxId
        )
    }

    internal fun parseEpub3NavToc(
        xhtml: String,
        navDir: String,
        spineIndexByPath: Map<String, Int>
    ): List<EpubTocEntry> {
        val sanitized = EpubXhtmlSanitizer.sanitizeForXmlParser(xhtml)
        val parser = PodcastXmlPullParserSupport.newPullParser(sanitized)
        var event = parser.eventType
        var insideTocNav = false
        var navDepth = 0
        var listDepth = 0
        var currentHref: String? = null
        val labelBuf = StringBuilder()
        val entries = mutableListOf<EpubTocEntry>()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    if (tag == "nav") {
                        val epubType = parser.getAttributeValue(null, "type")
                            ?: (0 until parser.attributeCount)
                                .firstOrNull { parser.getAttributeName(it).endsWith("type", true) }
                                ?.let { parser.getAttributeValue(it) }
                        if (epubType?.contains("toc", ignoreCase = true) == true) {
                            insideTocNav = true
                            navDepth = 1
                        } else if (insideTocNav) {
                            navDepth++
                        }
                    } else if (insideTocNav) {
                        when (tag) {
                            "ol", "ul" -> listDepth++
                            "a" -> {
                                currentHref = parser.getAttributeValue(null, "href")?.trim()
                                labelBuf.setLength(0)
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (insideTocNav && currentHref != null) {
                        labelBuf.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    if (insideTocNav) {
                        when (tag) {
                            "a" -> {
                                val rawHref = currentHref.orEmpty()
                                val label = labelBuf.toString().replace(Regex("\\s+"), " ").trim()
                                if (rawHref.isNotEmpty() && label.isNotEmpty()) {
                                    val resolved = runCatching { normalizeArchivePath(navDir, rawHref) }.getOrNull()
                                    val anchor = rawHref.substringAfter('#', "").takeIf { it.isNotEmpty() }
                                    if (resolved != null) {
                                        val spineIdx = spineIndexByPath[resolved.lowercase(Locale.US)] ?: 0
                                        entries.add(
                                            EpubTocEntry(
                                                title = label,
                                                resolvedPath = resolved,
                                                anchorId = anchor,
                                                spineIndex = spineIdx,
                                                depth = (listDepth - 1).coerceAtLeast(0)
                                            )
                                        )
                                    }
                                }
                                currentHref = null
                                labelBuf.setLength(0)
                            }
                            "ol", "ul" -> listDepth = (listDepth - 1).coerceAtLeast(0)
                            "nav" -> {
                                navDepth--
                                if (navDepth <= 0) insideTocNav = false
                            }
                        }
                    }
                }
            }
            event = runCatching { parser.next() }.getOrDefault(XmlPullParser.END_DOCUMENT)
        }
        return entries
    }

    internal fun parseEpub2NcxToc(
        xml: String,
        ncxDir: String,
        spineIndexByPath: Map<String, Int>
    ): List<EpubTocEntry> {
        val cleaned = EpubXhtmlSanitizer.escapeBareAmpersands(
            EpubXhtmlSanitizer.stripDoctypeDeclarations(xml)
        )
        val parser = PodcastXmlPullParserSupport.newPullParser(cleaned)
        var event = parser.eventType
        val entries = mutableListOf<EpubTocEntry>()
        var navDepth = 0
        var inLabelText = false
        val textBuf = StringBuilder()
        var pendingLabel: String? = null
        var pendingSrc: String? = null
        val pendingDepthStack = ArrayDeque<Int>()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    when (tag) {
                        "navpoint" -> {
                            navDepth++
                            pendingLabel = null
                            pendingSrc = null
                            pendingDepthStack.addLast((navDepth - 1).coerceAtLeast(0))
                        }
                        "text" -> if (navDepth > 0) {
                            inLabelText = true
                            textBuf.setLength(0)
                        }
                        "content" -> if (navDepth > 0 && pendingSrc == null) {
                            pendingSrc = parser.getAttributeValue(null, "src")?.trim()
                            val label = pendingLabel.orEmpty().ifBlank { "Section" }
                            val src = pendingSrc.orEmpty()
                            if (src.isNotEmpty()) {
                                val resolved = runCatching { normalizeArchivePath(ncxDir, src) }.getOrNull()
                                val anchor = src.substringAfter('#', "").takeIf { it.isNotEmpty() }
                                if (resolved != null) {
                                    val spineIdx = spineIndexByPath[resolved.lowercase(Locale.US)] ?: 0
                                    entries.add(
                                        EpubTocEntry(
                                            title = label,
                                            resolvedPath = resolved,
                                            anchorId = anchor,
                                            spineIndex = spineIdx,
                                            depth = pendingDepthStack.lastOrNull() ?: 0
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inLabelText) textBuf.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    when (tag) {
                        "text" -> if (inLabelText) {
                            if (pendingLabel == null) {
                                pendingLabel = textBuf.toString().replace(Regex("\\s+"), " ").trim()
                            }
                            inLabelText = false
                            textBuf.setLength(0)
                        }
                        "navpoint" -> {
                            navDepth = (navDepth - 1).coerceAtLeast(0)
                            pendingDepthStack.removeLastOrNull()
                        }
                    }
                }
            }
            event = runCatching { parser.next() }.getOrDefault(XmlPullParser.END_DOCUMENT)
        }
        return entries
    }
}

/**
 * Pure-Kotlin XHTML sanitizer and native block builder converting chapter XHTML directly into
 * Compose [EpubContentBlock] models with zero `WebView` overhead.
 */
object EpubXhtmlSanitizer {

    private val SCRIPT_STYLE_HEAD_REGEX = Regex(
        """<(script|style|head|noscript|iframe|object|embed)\b[^>]*>.*?</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val VOID_TAGS_FIX_REGEX = Regex(
        """<(br|hr|img|meta|link)\b([^>]*?)(?<!/)>""",
        RegexOption.IGNORE_CASE
    )
    private val NAMED_ENTITY_REGEX = Regex("""&([a-zA-Z][a-zA-Z0-9]+);""")

    private val HTML_ENTITIES = mapOf(
        "nbsp" to "&#160;",
        "mdash" to "&#8212;",
        "ndash" to "&#8211;",
        "lsquo" to "&#8216;",
        "rsquo" to "&#8217;",
        "ldquo" to "&#8220;",
        "rdquo" to "&#8221;",
        "hellip" to "&#8230;",
        "copy" to "&#169;",
        "reg" to "&#174;",
        "trade" to "&#8482;",
        "bull" to "&#8226;",
        "middot" to "&#183;",
        "times" to "&#215;",
        "divide" to "&#247;",
        "eacute" to "&#233;",
        "egrave" to "&#232;",
        "aacute" to "&#225;",
        "agrave" to "&#224;",
        "ouml" to "&#246;",
        "uuml" to "&#252;",
        "ccedil" to "&#231;",
        "ntilde" to "&#241;"
    )

    private val BARE_AMPERSAND_REGEX = Regex("""&(?!(?:lt|gt|amp|quot|apos|#\d+|#x[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);)""")

    /**
     * Removes `<!DOCTYPE ...>` declarations including nested `[ ... ]` internal DTD subsets
     * (and quoted strings inside them) so XXE / Billion-Laughs payloads cannot be parsed or
     * leave stray `]>` fragments behind.
     */
    fun stripDoctypeDeclarations(xml: String): String {
        val marker = "<!doctype"
        val lower = xml.lowercase(Locale.US)
        if (!lower.contains(marker)) return xml
        val out = StringBuilder(xml.length)
        var i = 0
        while (i < xml.length) {
            val idx = lower.indexOf(marker, i)
            if (idx < 0) {
                out.append(xml, i, xml.length)
                break
            }
            out.append(xml, i, idx)
            var cursor = idx + marker.length
            var bracketDepth = 0
            var inQuote: Char? = null
            while (cursor < xml.length) {
                val ch = xml[cursor]
                if (inQuote != null) {
                    if (ch == inQuote) inQuote = null
                } else {
                    when (ch) {
                        '"', '\'' -> inQuote = ch
                        '[' -> bracketDepth++
                        ']' -> bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                        '>' -> if (bracketDepth == 0) {
                            cursor++
                            break
                        }
                    }
                }
                cursor++
            }
            i = cursor
        }
        return out.toString()
    }

    fun escapeBareAmpersands(xml: String): String = BARE_AMPERSAND_REGEX.replace(xml, "&amp;")

    fun sanitizeForXmlParser(rawXhtml: String): String {
        val withoutDoctype = stripDoctypeDeclarations(rawXhtml)
        val stripped = withoutDoctype.replace(SCRIPT_STYLE_HEAD_REGEX, "")
        val selfClosed = VOID_TAGS_FIX_REGEX.replace(stripped) { match ->
            "<${match.groupValues[1]}${match.groupValues[2]}/>"
        }
        val entitiesNormalized = NAMED_ENTITY_REGEX.replace(selfClosed) { match ->
            val name = match.groupValues[1]
            if (name in setOf("lt", "gt", "amp", "quot", "apos")) {
                match.value
            } else {
                HTML_ENTITIES[name.lowercase(Locale.US)] ?: " "
            }
        }
        return escapeBareAmpersands(entitiesNormalized)
    }

    fun parseChapterBlocks(rawXhtml: String, chapterDir: String): List<EpubContentBlock> {
        val cleanXml = sanitizeForXmlParser(rawXhtml)
        val parser = PodcastXmlPullParserSupport.newPullParser(cleanXml)
        var event = parser.eventType

        val blocks = mutableListOf<EpubContentBlock>()
        val textBuf = StringBuilder()
        val spans = mutableListOf<EpubTextSpan>()
        var blockAnchor: String? = null

        var activeBlockTag: String? = null
        var headingLevel = 0
        var inPre = false
        var inQuote = false
        var boldDepth = 0
        var italicDepth = 0
        var underlineDepth = 0
        var codeDepth = 0
        var activeLinkHref: String? = null
        var boldStart = 0
        var italicStart = 0
        var underlineStart = 0
        var codeStart = 0
        var linkStart = 0
        var orderedListCounter = 0
        val listKindStack = ArrayDeque<String>()

        fun closeOpenInlineSpans(endIdx: Int) {
            if (boldDepth > 0 && endIdx > boldStart) spans.add(EpubTextSpan(boldStart, endIdx, isBold = true))
            if (italicDepth > 0 && endIdx > italicStart) spans.add(EpubTextSpan(italicStart, endIdx, isItalic = true))
            if (underlineDepth > 0 && endIdx > underlineStart) spans.add(EpubTextSpan(underlineStart, endIdx, isUnderline = true))
            if (codeDepth > 0 && endIdx > codeStart) spans.add(EpubTextSpan(codeStart, endIdx, isCode = true))
            if (activeLinkHref != null && endIdx > linkStart) {
                spans.add(EpubTextSpan(linkStart, endIdx, linkHref = activeLinkHref))
            }
        }

        fun flushBlock() {
            val raw = textBuf.toString()
            val normalized = if (inPre) raw.trimEnd('\n', '\r') else raw.replace(Regex("[ \t\r\n]+"), " ").trim()
            if (normalized.isNotEmpty()) {
                val safeSpans = if (inPre) emptyList() else spans.mapNotNull { sp ->
                    val s = sp.start.coerceIn(0, normalized.length)
                    val e = sp.end.coerceIn(s, normalized.length)
                    if (e > s) sp.copy(start = s, end = e) else null
                }
                val block = when {
                    inPre -> EpubContentBlock.CodeBlock(normalized)
                    headingLevel in 1..6 -> EpubContentBlock.Heading(headingLevel, normalized, safeSpans, blockAnchor)
                    activeBlockTag == "li" -> {
                        val marker = if (listKindStack.lastOrNull() == "ol") {
                            "${++orderedListCounter}."
                        } else "•"
                        EpubContentBlock.ListItemBlock(marker, normalized, safeSpans)
                    }
                    inQuote -> EpubContentBlock.Quote(normalized, safeSpans)
                    else -> EpubContentBlock.Paragraph(normalized, safeSpans, blockAnchor)
                }
                blocks.add(block)
            }
            textBuf.setLength(0)
            spans.clear()
            blockAnchor = null
            activeBlockTag = null
            headingLevel = 0
        }

        runCatching {
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        val idAttr = parser.getAttributeValue(null, "id")?.trim()?.takeIf { it.isNotEmpty() }
                        if (idAttr != null && blockAnchor == null) blockAnchor = idAttr

                        when (tag) {
                            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                                flushBlock()
                                activeBlockTag = tag
                                headingLevel = tag[1].digitToInt()
                                blockAnchor = idAttr
                            }
                            "p", "div" -> {
                                if (activeBlockTag == null) {
                                    activeBlockTag = tag
                                    blockAnchor = idAttr
                                } else if (tag == "p") {
                                    flushBlock()
                                    activeBlockTag = tag
                                    blockAnchor = idAttr
                                }
                            }
                            "blockquote" -> {
                                flushBlock()
                                inQuote = true
                                activeBlockTag = tag
                            }
                            "pre" -> {
                                flushBlock()
                                inPre = true
                                activeBlockTag = tag
                            }
                            "ol", "ul" -> {
                                flushBlock()
                                listKindStack.addLast(tag)
                                if (tag == "ol") orderedListCounter = 0
                            }
                            "li" -> {
                                flushBlock()
                                activeBlockTag = "li"
                            }
                            "br" -> {
                                textBuf.append('\n')
                            }
                            "hr" -> {
                                flushBlock()
                                blocks.add(EpubContentBlock.DividerBlock)
                            }
                            "img", "image" -> {
                                val src = parser.getAttributeValue(null, "src")
                                    ?: parser.getAttributeValue(null, "href")
                                    ?: (0 until parser.attributeCount)
                                        .firstOrNull { parser.getAttributeName(it).endsWith("href", true) }
                                        ?.let { parser.getAttributeValue(it) }
                                val alt = parser.getAttributeValue(null, "alt").orEmpty()
                                if (!src.isNullOrBlank()) {
                                    flushBlock()
                                    val resolved = runCatching {
                                        EpubParserEngine.normalizeArchivePath(chapterDir, src)
                                    }.getOrNull()
                                    if (resolved != null) {
                                        blocks.add(EpubContentBlock.ImageBlock(resolved, alt))
                                    }
                                }
                            }
                            "b", "strong" -> {
                                if (boldDepth == 0) boldStart = textBuf.length
                                boldDepth++
                            }
                            "i", "em" -> {
                                if (italicDepth == 0) italicStart = textBuf.length
                                italicDepth++
                            }
                            "u" -> {
                                if (underlineDepth == 0) underlineStart = textBuf.length
                                underlineDepth++
                            }
                            "code", "tt" -> {
                                if (codeDepth == 0) codeStart = textBuf.length
                                codeDepth++
                            }
                            "a" -> {
                                activeLinkHref = parser.getAttributeValue(null, "href")?.trim()
                                linkStart = textBuf.length
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text.orEmpty()
                        if (txt.isNotEmpty()) {
                            if (inPre) {
                                textBuf.append(txt)
                            } else {
                                val collapsed = txt.replace(Regex("[ \t\r\n]+"), " ")
                                if (textBuf.isEmpty()) {
                                    textBuf.append(collapsed.trimStart())
                                } else {
                                    val prevIsSpace = textBuf.last().isWhitespace()
                                    textBuf.append(if (prevIsSpace) collapsed.trimStart() else collapsed)
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US).orEmpty()
                        when (tag) {
                            "b", "strong" -> {
                                boldDepth = (boldDepth - 1).coerceAtLeast(0)
                                if (boldDepth == 0 && textBuf.length > boldStart) {
                                    spans.add(EpubTextSpan(boldStart, textBuf.length, isBold = true))
                                }
                            }
                            "i", "em" -> {
                                italicDepth = (italicDepth - 1).coerceAtLeast(0)
                                if (italicDepth == 0 && textBuf.length > italicStart) {
                                    spans.add(EpubTextSpan(italicStart, textBuf.length, isItalic = true))
                                }
                            }
                            "u" -> {
                                underlineDepth = (underlineDepth - 1).coerceAtLeast(0)
                                if (underlineDepth == 0 && textBuf.length > underlineStart) {
                                    spans.add(EpubTextSpan(underlineStart, textBuf.length, isUnderline = true))
                                }
                            }
                            "code", "tt" -> {
                                codeDepth = (codeDepth - 1).coerceAtLeast(0)
                                if (codeDepth == 0 && textBuf.length > codeStart) {
                                    spans.add(EpubTextSpan(codeStart, textBuf.length, isCode = true))
                                }
                            }
                            "a" -> {
                                val href = activeLinkHref
                                if (!href.isNullOrEmpty() && textBuf.length > linkStart) {
                                    spans.add(EpubTextSpan(linkStart, textBuf.length, linkHref = href))
                                }
                                activeLinkHref = null
                            }
                            "h1", "h2", "h3", "h4", "h5", "h6", "p", "li" -> {
                                closeOpenInlineSpans(textBuf.length)
                                flushBlock()
                            }
                            "blockquote" -> {
                                closeOpenInlineSpans(textBuf.length)
                                flushBlock()
                                inQuote = false
                            }
                            "pre" -> {
                                flushBlock()
                                inPre = false
                            }
                            "ol", "ul" -> {
                                flushBlock()
                                listKindStack.removeLastOrNull()
                            }
                            "div", "body" -> {
                                closeOpenInlineSpans(textBuf.length)
                                flushBlock()
                            }
                        }
                    }
                }
                event = parser.next()
            }
            closeOpenInlineSpans(textBuf.length)
            flushBlock()
        }
        return blocks
    }
}
