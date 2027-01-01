package com.danielsapps.suite1337.core.backup.telephony

import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Reader
import java.io.Writer
import java.nio.charset.StandardCharsets
import java.util.Base64
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlSerializer

/**
 * Constant-memory streaming [XmlSerializer] implementing SyncTech-compatible XML escaping,
 * supplementary surrogate-pair encoding (`&#128512;`), and direct `64 KiB`-buffered Base64
 * attribute streaming (`streamBase64Attribute`) without ever holding attachments in RAM.
 */
class StreamingTelephonyXmlSerializer(
    output: OutputStream
) : XmlSerializer {
    private val writer = BufferedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8), BUFFER_SIZE)
    private val tagStack = ArrayDeque<String>()
    private var openStartTag = false
    private var currentPrefix = ""

    override fun setFeature(name: String?, state: Boolean) = Unit
    override fun getFeature(name: String?): Boolean = false
    override fun setProperty(name: String?, value: Any?) = Unit
    override fun getProperty(name: String?): Any? = null
    override fun setOutput(out: OutputStream?, encoding: String?) {
        throw UnsupportedOperationException("Construct with OutputStream directly.")
    }

    override fun setOutput(w: Writer?) {
        throw UnsupportedOperationException("Construct with OutputStream directly.")
    }

    override fun startDocument(encoding: String?, standalone: Boolean?) {
        val enc = encoding ?: "UTF-8"
        val sa = when (standalone) {
            true -> " standalone='yes'"
            false -> " standalone='no'"
            null -> ""
        }
        writer.write("<?xml version='1.0' encoding='$enc'$sa ?>\n")
    }

    override fun endDocument() {
        closeOpenStartTag(selfClose = false)
        while (tagStack.isNotEmpty()) {
            endTag(null, tagStack.last())
        }
        writer.flush()
    }

    override fun setPrefix(prefix: String?, namespace: String?) {
        currentPrefix = prefix.orEmpty()
    }

    override fun getPrefix(namespace: String?, generatePrefix: Boolean): String = currentPrefix
    override fun getDepth(): Int = tagStack.size
    override fun getNamespace(): String = ""
    override fun getName(): String? = tagStack.lastOrNull()

    override fun startTag(namespace: String?, name: String): XmlSerializer {
        closeOpenStartTag(selfClose = false)
        writer.write("<")
        writer.write(name)
        tagStack.addLast(name)
        openStartTag = true
        return this
    }

    override fun attribute(namespace: String?, name: String, value: String): XmlSerializer {
        check(openStartTag) { "Cannot write attribute outside startTag." }
        writer.write(" ")
        writer.write(name)
        writer.write("=\"")
        writeEscapedXml(value, writer)
        writer.write("\"")
        return this
    }

    /**
     * Streams binary bytes from [input] as RFC 4648 Base64 directly into the attribute value using
     * `64 KiB` buffers and a 0..2-byte carry buffer (zero full-file heap buffering).
     */
    fun streamBase64Attribute(name: String, input: InputStream) {
        check(openStartTag) { "Cannot write attribute outside startTag." }
        writer.write(" ")
        writer.write(name)
        writer.write("=\"")
        val encoder = Base64.getEncoder()
        val rawBuf = ByteArray(BUFFER_SIZE)
        val combined = ByteArray(BUFFER_SIZE + 3)
        var carryLen = 0
        while (true) {
            val read = input.read(rawBuf)
            if (read < 0) break
            if (read == 0) continue
            val total = carryLen + read
            System.arraycopy(rawBuf, 0, combined, carryLen, read)
            val aligned = (total / 3) * 3
            if (aligned > 0) {
                val b64 = encoder.encodeToString(combined.copyOfRange(0, aligned))
                writer.write(b64)
            }
            carryLen = total - aligned
            if (carryLen > 0) {
                System.arraycopy(combined, aligned, combined, 0, carryLen)
            }
        }
        if (carryLen > 0) {
            writer.write(encoder.encodeToString(combined.copyOfRange(0, carryLen)))
        }
        writer.write("\"")
    }

    override fun endTag(namespace: String?, name: String): XmlSerializer {
        if (openStartTag) {
            closeOpenStartTag(selfClose = true)
            tagStack.removeLastOrNull()
        } else {
            val expected = tagStack.removeLastOrNull() ?: name
            writer.write("</")
            writer.write(expected)
            writer.write(">")
        }
        return this
    }

    fun writeRawNewline() {
        closeOpenStartTag(selfClose = false)
        writer.write("\n")
    }

    override fun text(text: String?): XmlSerializer {
        if (text.isNullOrEmpty()) return this
        closeOpenStartTag(selfClose = false)
        writeEscapedXml(text, writer)
        return this
    }

    override fun text(buf: CharArray?, start: Int, len: Int): XmlSerializer {
        if (buf == null || len <= 0) return this
        return text(String(buf, start, len))
    }

    override fun cdsect(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write("<![CDATA[")
        writer.write(text.orEmpty())
        writer.write("]]>")
    }

    override fun entityRef(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write("&")
        writer.write(text.orEmpty())
        writer.write(";")
    }

    override fun processingInstruction(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write("<?${text.orEmpty()}?>")
    }

    override fun comment(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write("<!--${text.orEmpty()}-->")
    }

    override fun docdecl(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write("<!DOCTYPE ${text.orEmpty()}>")
    }

    override fun ignorableWhitespace(text: String?) {
        closeOpenStartTag(selfClose = false)
        writer.write(text.orEmpty())
    }

    override fun flush() {
        writer.flush()
    }

    private fun closeOpenStartTag(selfClose: Boolean) {
        if (!openStartTag) return
        writer.write(if (selfClose) " />" else ">")
        openStartTag = false
    }

    companion object {
        private const val BUFFER_SIZE = TelephonyBackupRules.STREAM_BUFFER_BYTES

        fun writeEscapedXml(value: String, target: Writer) {
            var i = 0
            val len = value.length
            while (i < len) {
                val ch = value[i]
                when {
                    ch == '&' -> target.write("&amp;")
                    ch == '<' -> target.write("&lt;")
                    ch == '>' -> target.write("&gt;")
                    ch == '"' -> target.write("&quot;")
                    ch == '\'' -> target.write("&apos;")
                    ch == '\r' -> target.write("&#13;")
                    ch == '\n' -> target.write("&#10;")
                    ch == '\t' -> target.write("&#9;")
                    Character.isHighSurrogate(ch) -> {
                        if (i + 1 < len && Character.isLowSurrogate(value[i + 1])) {
                            val cp = Character.toCodePoint(ch, value[i + 1])
                            target.write("&#$cp;")
                            i++
                        }
                        // Drop malformed lone high surrogates to keep output strictly valid XML.
                    }
                    Character.isLowSurrogate(ch) -> {
                        // Drop malformed lone low surrogates.
                    }
                    ch.code in 0x00..0x08 || ch.code in 0x0B..0x0C || ch.code in 0x0E..0x1F -> {
                        // Strip illegal XML 1.0 control chars.
                    }
                    else -> target.write(ch.code)
                }
                i++
            }
        }
    }
}

/**
 * Constant-memory streaming [XmlPullParser] operating directly on a `BufferedInputStream`
 * with zero full-file buffering. Handles XML entities, numeric & hex character references,
 * SyncTech legacy surrogate-pair numeric entities (`&#55357;&#56832;`), and streams `<part data="...">`
 * Base64 attachments directly in `64 KiB` decoded chunks without allocating large Strings.
 */
class StreamingTelephonyXmlPullParser(
    input: InputStream,
    private val partDataConsumer: ((partIndex: Int, decodedStream: InputStream) -> Unit)? = null
) : XmlPullParser {
    private val bis = BufferedInputStream(input, TelephonyBackupRules.STREAM_BUFFER_BYTES)
    private var byteOffset = 0L
    private var pushbackByte = -1

    private var eventType = XmlPullParser.START_DOCUMENT
    private var currentName: String? = null
    private var currentText: String? = null
    private var emptyElement = false
    private var pendingEndTag = false
    private val attrs = mutableListOf<Pair<String, String>>()
    private val tagStack = ArrayDeque<String>()

    private var nextPartIndex = 0
    var currentPartIndex: Int = -1
        private set
    var lastPartDataByteOffset: Long = -1L
        private set
    var lastPartDataByteLength: Long = 0L
        private set
    var lastPartDataDecodedEstimateBytes: Long = 0L
        private set

    private fun readByte(): Int {
        val b = if (pushbackByte >= 0) {
            val tmp = pushbackByte
            pushbackByte = -1
            tmp
        } else {
            bis.read()
        }
        if (b >= 0) byteOffset++
        return b
    }

    private fun unreadByte(b: Int) {
        if (b < 0) return
        check(pushbackByte < 0) { "Pushback buffer full." }
        pushbackByte = b
        byteOffset--
    }

    private fun readUtf8Char(): Int {
        val b1 = readByte()
        if (b1 < 0) return -1
        if ((b1 and 0x80) == 0) return b1
        if ((b1 and 0xE0) == 0xC0) {
            val b2 = readByte().coerceAtLeast(0)
            return ((b1 and 0x1F) shl 6) or (b2 and 0x3F)
        }
        if ((b1 and 0xF0) == 0xE0) {
            val b2 = readByte().coerceAtLeast(0)
            val b3 = readByte().coerceAtLeast(0)
            return ((b1 and 0x0F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)
        }
        if ((b1 and 0xF8) == 0xF0) {
            val b2 = readByte().coerceAtLeast(0)
            val b3 = readByte().coerceAtLeast(0)
            val b4 = readByte().coerceAtLeast(0)
            return ((b1 and 0x07) shl 18) or ((b2 and 0x3F) shl 12) or
                ((b3 and 0x3F) shl 6) or (b4 and 0x3F)
        }
        return b1
    }

    override fun next(): Int {
        if (pendingEndTag) {
            pendingEndTag = false
            emptyElement = false
            currentName = tagStack.removeLastOrNull()
            currentText = null
            attrs.clear()
            eventType = XmlPullParser.END_TAG
            return eventType
        }
        while (true) {
            val ch = readUtf8Char()
            if (ch < 0) {
                currentName = null
                currentText = null
                attrs.clear()
                eventType = XmlPullParser.END_DOCUMENT
                return eventType
            }
            if (ch == '<'.code) {
                val next = readUtf8Char()
                if (next < 0) {
                    eventType = XmlPullParser.END_DOCUMENT
                    return eventType
                }
                when (next) {
                    '?'.code -> skipUntil("?>")
                    '!'.code -> handleBangConstruct()
                    '/'.code -> {
                        val closeName = readTagName()
                        skipUntil(">")
                        val popped = tagStack.removeLastOrNull()
                        currentName = popped ?: closeName
                        currentText = null
                        attrs.clear()
                        emptyElement = false
                        eventType = XmlPullParser.END_TAG
                        return eventType
                    }
                    else -> {
                        parseStartTag(next)
                        return eventType
                    }
                }
            } else {
                val sb = StringBuilder()
                appendCodePointOrEntity(ch, sb)
                while (true) {
                    val b = readByte()
                    if (b < 0) break
                    if (b == '<'.code) {
                        unreadByte(b)
                        break
                    }
                    unreadByte(b)
                    val cp = readUtf8Char()
                    if (cp < 0) break
                    appendCodePointOrEntity(cp, sb)
                }
                currentText = sb.toString()
                currentName = null
                attrs.clear()
                eventType = XmlPullParser.TEXT
                return eventType
            }
        }
    }

    private fun handleBangConstruct() {
        val c1 = readByte()
        if (c1 == '-'.code) {
            val c2 = readByte()
            if (c2 == '-'.code) {
                skipUntil("-->")
                return
            }
            unreadByte(c2)
        }
        if (c1 == '['.code) {
            skipUntil("]]>")
            return
        }
        // Skip DOCTYPE / declarations safely (XXE-free)
        var depth = 1
        while (depth > 0) {
            val b = readByte()
            if (b < 0) break
            if (b == '<'.code) depth++
            else if (b == '>'.code) depth--
        }
    }

    private fun parseStartTag(firstCp: Int) {
        val nameSb = StringBuilder()
        if (firstCp >= 0) nameSb.appendCodePoint(firstCp)
        while (true) {
            val b = readByte()
            if (b < 0 || b == '>'.code || b == '/'.code || b <= ' '.code) {
                unreadByte(b)
                break
            }
            nameSb.append(b.toChar())
        }
        val tagName = nameSb.toString()
        val isPartTag = tagName.equals("part", ignoreCase = true)
        currentPartIndex = if (isPartTag) nextPartIndex++ else -1
        lastPartDataByteOffset = -1L
        lastPartDataByteLength = 0L
        lastPartDataDecodedEstimateBytes = 0L
        attrs.clear()
        emptyElement = false

        while (true) {
            val ws = skipWhitespaceAndPeek()
            if (ws < 0) break
            if (ws == '>'.code) {
                readByte()
                break
            }
            if (ws == '/'.code) {
                readByte()
                skipUntil(">")
                emptyElement = true
                break
            }
            val attrName = readAttrName()
            skipWhitespaceAndPeek()
            val eq = readByte()
            if (eq != '='.code) {
                if (eq >= 0) unreadByte(eq)
                continue
            }
            val quote = skipWhitespaceAndPeek()
            if (quote != '"'.code && quote != '\''.code) continue
            readByte()
            if (isPartTag && attrName.equals("data", ignoreCase = true)) {
                streamOrSkipPartDataAttribute(quote, currentPartIndex)
                attrs += attrName to ""
            } else {
                val value = readAttributeValue(quote)
                attrs += attrName to value
            }
        }

        currentName = tagName
        currentText = null
        tagStack.addLast(tagName)
        if (emptyElement) {
            pendingEndTag = true
        }
        eventType = XmlPullParser.START_TAG
    }

    private fun streamOrSkipPartDataAttribute(quoteByte: Int, partIndex: Int) {
        val startOffset = byteOffset
        val consumer = partDataConsumer
        if (consumer == null) {
            var nonWs = 0L
            while (true) {
                val b = readByte()
                if (b < 0 || b == quoteByte) break
                if (b > ' '.code) nonWs++
            }
            lastPartDataByteOffset = startOffset
            lastPartDataByteLength = (byteOffset - startOffset - 1L).coerceAtLeast(0L)
            lastPartDataDecodedEstimateBytes = (nonWs * 3L) / 4L
            return
        }
        val b64Stream = Base64AttributeDecodingInputStream(
            readNextByte = ::readByte,
            quoteByte = quoteByte
        )
        var totalDecoded = 0L
        val countingStream = object : InputStream() {
            override fun read(): Int {
                val v = b64Stream.read()
                if (v >= 0) totalDecoded++
                return v
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val r = b64Stream.read(b, off, len)
                if (r > 0) totalDecoded += r
                return r
            }
        }
        consumer(partIndex, countingStream)
        b64Stream.drainToClosingQuote()
        lastPartDataByteOffset = startOffset
        lastPartDataByteLength = (byteOffset - startOffset - 1L).coerceAtLeast(0L)
        lastPartDataDecodedEstimateBytes = totalDecoded
    }

    private fun readAttributeValue(quoteByte: Int): String {
        val sb = StringBuilder()
        while (true) {
            val b = readByte()
            if (b < 0 || b == quoteByte) break
            unreadByte(b)
            val cp = readUtf8Char()
            if (cp < 0) break
            appendCodePointOrEntity(cp, sb)
        }
        return sb.toString()
    }

    private fun appendCodePointOrEntity(cp: Int, sb: StringBuilder) {
        if (cp != '&'.code) {
            sb.appendCodePoint(cp)
            return
        }
        val entSb = StringBuilder()
        while (true) {
            val b = readByte()
            if (b < 0 || b == ';'.code) break
            entSb.append(b.toChar())
            if (entSb.length > 16) {
                sb.append('&').append(entSb)
                return
            }
        }
        val ent = entSb.toString()
        when {
            ent == "amp" -> sb.append('&')
            ent == "lt" -> sb.append('<')
            ent == "gt" -> sb.append('>')
            ent == "quot" -> sb.append('"')
            ent == "apos" -> sb.append('\'')
            ent.startsWith("#x", ignoreCase = true) -> {
                val code = ent.substring(2).toIntOrNull(16)
                appendNumericEntity(code, sb)
            }
            ent.startsWith("#") -> {
                val code = ent.substring(1).toIntOrNull(10)
                appendNumericEntity(code, sb)
            }
            else -> sb.append('&').append(ent).append(';')
        }
    }

    private fun appendNumericEntity(code: Int?, sb: StringBuilder) {
        if (code == null || code < 0 || code > 0x10FFFF) return
        if (code <= 0xFFFF) {
            // Recombines legacy SyncTech surrogate-pair numeric entities naturally into UTF-16!
            sb.append(code.toChar())
        } else {
            sb.appendCodePoint(code)
        }
    }

    private fun skipWhitespaceAndPeek(): Int {
        while (true) {
            val b = readByte()
            if (b < 0) return -1
            if (b > ' '.code) {
                unreadByte(b)
                return b
            }
        }
    }

    private fun readTagName(): String {
        val sb = StringBuilder()
        while (true) {
            val b = readByte()
            if (b < 0 || b <= ' '.code || b == '>'.code || b == '/'.code) {
                unreadByte(b)
                break
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readAttrName(): String {
        val sb = StringBuilder()
        while (true) {
            val b = readByte()
            if (b < 0 || b <= ' '.code || b == '='.code || b == '>'.code || b == '/'.code) {
                unreadByte(b)
                break
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun skipUntil(marker: String) {
        val len = marker.length
        var matched = 0
        while (true) {
            val b = readByte()
            if (b < 0) return
            if (b == marker[matched].code) {
                matched++
                if (matched == len) return
            } else {
                matched = if (b == marker[0].code) 1 else 0
            }
        }
    }

    override fun getEventType(): Int = eventType
    override fun getName(): String? = currentName
    override fun getText(): String? = currentText
    override fun getAttributeCount(): Int = attrs.size
    override fun getAttributeName(index: Int): String = attrs.getOrNull(index)?.first.orEmpty()
    override fun getAttributeValue(index: Int): String = attrs.getOrNull(index)?.second.orEmpty()
    override fun getAttributeValue(namespace: String?, name: String?): String? =
        attrs.firstOrNull { it.first == name }?.second
    override fun getAttributeNamespace(index: Int): String = ""
    override fun getAttributePrefix(index: Int): String? = null
    override fun getAttributeType(index: Int): String = "CDATA"
    override fun isAttributeDefault(index: Int): Boolean = false
    override fun getDepth(): Int = tagStack.size
    override fun isEmptyElementTag(): Boolean = emptyElement
    override fun isWhitespace(): Boolean = currentText.orEmpty().all { it.isWhitespace() }
    override fun getLineNumber(): Int = 1
    override fun getColumnNumber(): Int = (byteOffset and 0x7FFFFFFFL).toInt()
    override fun getPositionDescription(): String = "byte $byteOffset"
    override fun getNamespace(): String = ""
    override fun getPrefix(): String? = null
    override fun getInputEncoding(): String = "UTF-8"
    override fun getTextCharacters(holderForStartAndLength: IntArray?): CharArray {
        val arr = currentText.orEmpty().toCharArray()
        if (holderForStartAndLength != null && holderForStartAndLength.size >= 2) {
            holderForStartAndLength[0] = 0
            holderForStartAndLength[1] = arr.size
        }
        return arr
    }
    override fun setFeature(name: String?, state: Boolean) = Unit
    override fun getFeature(name: String?): Boolean = false
    override fun setProperty(name: String?, value: Any?) = Unit
    override fun getProperty(name: String?): Any? = null
    override fun setInput(input: Reader?) = throw UnsupportedOperationException()
    override fun setInput(inputStream: InputStream?, inputEncoding: String?) = throw UnsupportedOperationException()
    override fun defineEntityReplacementText(entityName: String?, replacementText: String?) = Unit
    override fun getNamespaceCount(depth: Int): Int = 0
    override fun getNamespacePrefix(pos: Int): String? = null
    override fun getNamespaceUri(pos: Int): String? = null
    override fun getNamespace(prefix: String?): String? = null
    override fun nextToken(): Int = next()
    override fun require(type: Int, namespace: String?, name: String?) {
        if (type != eventType || (name != null && name != currentName)) {
            throw XmlPullParserException("Expected event $type name=$name but got $eventType name=$currentName")
        }
    }
    override fun nextText(): String = ""
    override fun nextTag(): Int = next()
}

private class Base64AttributeDecodingInputStream(
    private val readNextByte: () -> Int,
    private val quoteByte: Int
) : InputStream() {
    private val decoder = Base64.getDecoder()
    private val carry = ByteArray(4)
    private var carryLen = 0
    private var outBuf = ByteArray(0)
    private var outPos = 0
    private var outLen = 0
    private var finished = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        var written = 0
        while (written < len) {
            if (outPos < outLen) {
                val copy = minOf(len - written, outLen - outPos)
                System.arraycopy(outBuf, outPos, b, off + written, copy)
                outPos += copy
                written += copy
                continue
            }
            if (finished) break
            if (!refillChunk()) break
        }
        return if (written == 0 && finished) -1 else written
    }

    private fun refillChunk(): Boolean {
        val chunkLimit = TelephonyBackupRules.STREAM_BUFFER_BYTES
        val rawChars = ByteArray(chunkLimit + 4)
        var rawLen = carryLen
        if (carryLen > 0) {
            System.arraycopy(carry, 0, rawChars, 0, carryLen)
            carryLen = 0
        }
        while (rawLen < chunkLimit) {
            val ch = readNextByte()
            if (ch < 0 || ch == quoteByte) {
                finished = true
                break
            }
            if (ch == ' '.code || ch == '\n'.code || ch == '\r'.code || ch == '\t'.code) continue
            rawChars[rawLen++] = ch.toByte()
        }
        if (rawLen == 0) return false
        val aligned = if (finished) rawLen else (rawLen / 4) * 4
        if (aligned <= 0) {
            carryLen = rawLen
            System.arraycopy(rawChars, 0, carry, 0, rawLen)
            return !finished
        }
        if (!finished && aligned < rawLen) {
            carryLen = rawLen - aligned
            System.arraycopy(rawChars, aligned, carry, 0, carryLen)
        }
        val slice = rawChars.copyOfRange(0, aligned)
        outBuf = runCatching { decoder.decode(slice) }.getOrDefault(ByteArray(0))
        outPos = 0
        outLen = outBuf.size
        return outLen > 0 || !finished
    }

    fun drainToClosingQuote() {
        if (finished) return
        while (true) {
            val ch = readNextByte()
            if (ch < 0 || ch == quoteByte) {
                finished = true
                return
            }
        }
    }
}
