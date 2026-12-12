package com.danielsapps.suite1337.core.music.podcasts

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.Reader
import java.io.StringReader

/**
 * Provides an [XmlPullParser] backed by Android's `Xml.newPullParser()` at runtime and
 * automatically falls back to [PureKotlinXmlPullParser] under JVM JUnit tests where Android
 * framework stubs return `null`.
 */
object PodcastXmlPullParserSupport {
    fun newPullParser(reader: Reader): XmlPullParser {
        val frameworkParser = runCatching { Xml.newPullParser() }.getOrNull()
        if (frameworkParser != null) {
            runCatching {
                frameworkParser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            }
            runCatching {
                frameworkParser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            }
            runCatching {
                frameworkParser.setFeature("http://xml.org/sax/features/external-general-entities", false)
            }
            runCatching {
                frameworkParser.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            }
            frameworkParser.setInput(reader)
            return frameworkParser
        }
        return PureKotlinXmlPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(reader)
        }
    }

    fun newPullParser(xml: String): XmlPullParser = newPullParser(StringReader(xml))
}

/**
 * Compact pure-Kotlin [XmlPullParser] handling elements, namespaces/prefixes, attributes,
 * CDATA sections, XML entities, comments, processing instructions, DOCTYPE, and self-closing tags.
 */
internal class PureKotlinXmlPullParser : XmlPullParser {
    private var src: String = ""
    private var pos: Int = 0
    private var currentEvent: Int = XmlPullParser.START_DOCUMENT
    private var currentName: String? = null
    private var currentPrefix: String? = null
    private var currentNamespace: String = ""
    private var currentText: String? = null
    private var isEmptyTag: Boolean = false
    private var pendingEndTag: Boolean = false
    private var processNamespaces: Boolean = true
    private var attrs: MutableList<AttrEntry> = mutableListOf()
    private val nsStack: ArrayDeque<MutableMap<String, String>> = ArrayDeque()
    private val tagStack: ArrayDeque<TagEntry> = ArrayDeque()

    private data class AttrEntry(val namespace: String, val prefix: String?, val name: String, val value: String)
    private data class TagEntry(val namespace: String, val prefix: String?, val name: String)

    override fun setFeature(name: String?, state: Boolean) {
        if (name == XmlPullParser.FEATURE_PROCESS_NAMESPACES) {
            processNamespaces = state
        }
    }

    override fun getFeature(name: String?): Boolean =
        name == XmlPullParser.FEATURE_PROCESS_NAMESPACES && processNamespaces

    override fun setProperty(name: String?, value: Any?) = Unit
    override fun getProperty(name: String?): Any? = null

    override fun setInput(`in`: Reader?) {
        src = `in`?.readText().orEmpty()
        pos = 0
        currentEvent = XmlPullParser.START_DOCUMENT
        currentName = null
        currentPrefix = null
        currentNamespace = ""
        currentText = null
        isEmptyTag = false
        pendingEndTag = false
        attrs.clear()
        nsStack.clear()
        tagStack.clear()
        nsStack.addLast(mutableMapOf())
    }

    override fun setInput(inputStream: java.io.InputStream?, inputEncoding: String?) {
        val charset = inputEncoding?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        val text = inputStream?.readBytes()?.toString(charset).orEmpty()
        setInput(StringReader(text))
    }

    override fun getInputEncoding(): String = "UTF-8"
    override fun defineEntityReplacementText(entityName: String?, replacementText: String?) = Unit
    override fun getNamespaceCount(depth: Int): Int = 0
    override fun getNamespacePrefix(pos: Int): String? = null
    override fun getNamespaceUri(pos: Int): String? = null
    override fun getNamespace(prefix: String?): String? {
        val p = prefix.orEmpty()
        for (i in nsStack.size - 1 downTo 0) {
            nsStack[i][p]?.let { return it }
        }
        return null
    }

    override fun getDepth(): Int = tagStack.size
    override fun getPositionDescription(): String = "offset $pos"
    override fun getLineNumber(): Int = 1
    override fun getColumnNumber(): Int = pos + 1
    override fun isWhitespace(): Boolean = currentText.orEmpty().all { it.isWhitespace() }
    override fun getText(): String? = currentText
    override fun getTextCharacters(holderForStartAndLength: IntArray?): CharArray {
        val chars = currentText.orEmpty().toCharArray()
        if (holderForStartAndLength != null && holderForStartAndLength.size >= 2) {
            holderForStartAndLength[0] = 0
            holderForStartAndLength[1] = chars.size
        }
        return chars
    }

    override fun getNamespace(): String = currentNamespace
    override fun getName(): String? = currentName
    override fun getPrefix(): String? = currentPrefix
    override fun isEmptyElementTag(): Boolean = isEmptyTag
    override fun getAttributeCount(): Int = attrs.size
    override fun getAttributeNamespace(index: Int): String = attrs.getOrNull(index)?.namespace.orEmpty()
    override fun getAttributeName(index: Int): String = attrs.getOrNull(index)?.name.orEmpty()
    override fun getAttributePrefix(index: Int): String? = attrs.getOrNull(index)?.prefix
    override fun getAttributeType(index: Int): String = "CDATA"
    override fun isAttributeDefault(index: Int): Boolean = false
    override fun getAttributeValue(index: Int): String = attrs.getOrNull(index)?.value.orEmpty()
    override fun getAttributeValue(namespace: String?, name: String?): String? =
        attrs.firstOrNull {
            it.name == name && (namespace == null || it.namespace == namespace)
        }?.value

    override fun getEventType(): Int = currentEvent

    override fun next(): Int {
        if (pendingEndTag) {
            pendingEndTag = false
            isEmptyTag = false
            val popped = tagStack.removeLastOrNull()
            if (nsStack.size > 1) nsStack.removeLast()
            currentEvent = XmlPullParser.END_TAG
            currentName = popped?.name
            currentPrefix = popped?.prefix
            currentNamespace = popped?.namespace.orEmpty()
            currentText = null
            attrs.clear()
            return currentEvent
        }

        while (true) {
            if (pos >= src.length) {
                currentEvent = XmlPullParser.END_DOCUMENT
                currentName = null
                currentPrefix = null
                currentNamespace = ""
                currentText = null
                attrs.clear()
                return currentEvent
            }

            if (src[pos] == '<') {
                when {
                    src.startsWith("<!--", pos) -> {
                        val end = src.indexOf("-->", pos + 4)
                        pos = if (end < 0) src.length else end + 3
                        continue
                    }
                    src.startsWith("<?", pos) -> {
                        val end = src.indexOf("?>", pos + 2)
                        pos = if (end < 0) src.length else end + 2
                        continue
                    }
                    src.startsWith("<!DOCTYPE", pos, ignoreCase = true) -> {
                        var depth = 0
                        pos += 9
                        while (pos < src.length) {
                            when (src[pos]) {
                                '[' -> depth++
                                ']' -> depth = (depth - 1).coerceAtLeast(0)
                                '>' -> if (depth == 0) {
                                    pos++
                                    break
                                }
                            }
                            pos++
                        }
                        continue
                    }
                    src.startsWith("<![CDATA[", pos) -> {
                        val end = src.indexOf("]]>", pos + 9)
                        currentText = if (end < 0) src.substring(pos + 9) else src.substring(pos + 9, end)
                        pos = if (end < 0) src.length else end + 3
                        currentEvent = XmlPullParser.TEXT
                        currentName = null
                        currentPrefix = null
                        currentNamespace = ""
                        attrs.clear()
                        return currentEvent
                    }
                    src.startsWith("</", pos) -> {
                        pos += 2
                        val end = src.indexOf('>', pos)
                        if (end < 0) throw XmlPullParserException("Unclosed end tag")
                        pos = end + 1
                        val popped = tagStack.removeLastOrNull()
                        if (nsStack.size > 1) nsStack.removeLast()
                        currentEvent = XmlPullParser.END_TAG
                        currentName = popped?.name
                        currentPrefix = popped?.prefix
                        currentNamespace = popped?.namespace.orEmpty()
                        currentText = null
                        attrs.clear()
                        isEmptyTag = false
                        return currentEvent
                    }
                    else -> {
                        parseStartTag()
                        return currentEvent
                    }
                }
            } else {
                val nextLt = src.indexOf('<', pos).let { if (it < 0) src.length else it }
                val raw = src.substring(pos, nextLt)
                pos = nextLt
                currentText = decodeEntities(raw)
                currentEvent = XmlPullParser.TEXT
                currentName = null
                currentPrefix = null
                currentNamespace = ""
                attrs.clear()
                return currentEvent
            }
        }
    }

    private fun parseStartTag() {
        pos++ // skip '<'
        skipWs()
        val rawTagName = readToken()
        if (rawTagName.isEmpty()) throw XmlPullParserException("Empty tag name at $pos")

        val rawAttrs = mutableListOf<Pair<String, String>>()
        val localNs = mutableMapOf<String, String>()
        var selfClosing = false

        while (pos < src.length) {
            skipWs()
            if (pos >= src.length) break
            if (src.startsWith("/>", pos)) {
                selfClosing = true
                pos += 2
                break
            }
            if (src[pos] == '>') {
                pos++
                break
            }
            val attrName = readToken()
            if (attrName.isEmpty()) {
                pos++
                continue
            }
            skipWs()
            val value = if (pos < src.length && src[pos] == '=') {
                pos++
                skipWs()
                readQuotedValue()
            } else {
                ""
            }
            val decodedVal = decodeEntities(value)
            if (processNamespaces && attrName == "xmlns") {
                localNs[""] = decodedVal
            } else if (processNamespaces && attrName.startsWith("xmlns:")) {
                localNs[attrName.removePrefix("xmlns:")] = decodedVal
            } else {
                rawAttrs += attrName to decodedVal
            }
        }

        nsStack.addLast(localNs)
        val tagPrefix = if (processNamespaces && ':' in rawTagName) rawTagName.substringBefore(':') else null
        val tagLocal = if (processNamespaces && ':' in rawTagName) rawTagName.substringAfter(':') else rawTagName
        val tagNs = if (processNamespaces) getNamespace(tagPrefix ?: "").orEmpty() else ""

        attrs = rawAttrs.map { (k, v) ->
            val p = if (processNamespaces && ':' in k) k.substringBefore(':') else null
            val local = if (processNamespaces && ':' in k) k.substringAfter(':') else k
            val ns = if (processNamespaces && p != null) getNamespace(p).orEmpty() else ""
            AttrEntry(ns, p, local, v)
        }.toMutableList()

        tagStack.addLast(TagEntry(tagNs, tagPrefix, tagLocal))
        currentEvent = XmlPullParser.START_TAG
        currentName = tagLocal
        currentPrefix = tagPrefix
        currentNamespace = tagNs
        currentText = null
        isEmptyTag = selfClosing
        pendingEndTag = selfClosing
    }

    private fun readToken(): String {
        val start = pos
        while (pos < src.length) {
            val ch = src[pos]
            if (ch.isWhitespace() || ch == '=' || ch == '>' || ch == '/') break
            pos++
        }
        return src.substring(start, pos)
    }

    private fun readQuotedValue(): String {
        if (pos >= src.length) return ""
        val quote = src[pos]
        if (quote != '"' && quote != '\'') {
            return readToken()
        }
        pos++
        val start = pos
        while (pos < src.length && src[pos] != quote) pos++
        val value = src.substring(start, pos)
        if (pos < src.length) pos++
        return value
    }

    private fun skipWs() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun decodeEntities(raw: String): String {
        if ('&' !in raw) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '&') {
                val semi = raw.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 12)) {
                    val entity = raw.substring(i + 1, semi)
                    val decoded = when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity == "nbsp" -> " "
                        entity.startsWith("#x") || entity.startsWith("#X") ->
                            entity.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        entity.startsWith("#") ->
                            entity.substring(1).toIntOrNull(10)?.let { String(Character.toChars(it)) }
                        else -> null
                    }
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(raw[i])
            i++
        }
        return sb.toString()
    }

    override fun nextToken(): Int = next()
    override fun require(type: Int, namespace: String?, name: String?) {
        if (currentEvent != type || (namespace != null && currentNamespace != namespace) || (name != null && currentName != name)) {
            throw XmlPullParserException("Expected event $type ($namespace:$name)")
        }
    }

    override fun nextText(): String {
        if (currentEvent != XmlPullParser.START_TAG) throw XmlPullParserException("Must be on START_TAG")
        val sb = StringBuilder()
        while (true) {
            val ev = next()
            if (ev == XmlPullParser.TEXT) sb.append(currentText.orEmpty())
            else if (ev == XmlPullParser.END_TAG) return sb.toString()
            else if (ev == XmlPullParser.END_DOCUMENT) return sb.toString()
        }
    }

    override fun nextTag(): Int {
        var ev = next()
        if (ev == XmlPullParser.TEXT && isWhitespace()) ev = next()
        if (ev != XmlPullParser.START_TAG && ev != XmlPullParser.END_TAG) {
            throw XmlPullParserException("Expected START_TAG or END_TAG")
        }
        return ev
    }
}
