package com.danielsapps.suite1337.core.system.permissions

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Pure-JVM bounded streaming Android Binary XML (`AXML` / `ResXMLTree`) decoder.
 * Converts compiled `AndroidManifest.xml` directly from an APK into human-readable valid XML
 * with strict bounds checks and UTF-8 / UTF-16LE string pool support.
 */
object ApkBinaryManifestDecoder {

    const val DEFAULT_MAX_INPUT_BYTES = 8 * 1024 * 1024
    const val DEFAULT_MAX_OUTPUT_CHARS = 2 * 1024 * 1024
    private const val MAX_NESTING_DEPTH = 128

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    private const val RES_XML_END_NAMESPACE_TYPE = 0x0101
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103
    private const val RES_XML_CDATA_TYPE = 0x0104
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val FLAG_UTF8 = 0x0100

    private const val TYPE_NULL = 0x00
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_ATTRIBUTE = 0x02
    private const val TYPE_STRING = 0x03
    private const val TYPE_FLOAT = 0x04
    private const val TYPE_DIMENSION = 0x05
    private const val TYPE_FRACTION = 0x06
    private const val TYPE_DYNAMIC_REFERENCE = 0x07
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12
    private const val TYPE_FIRST_COLOR_INT = 0x1C
    private const val TYPE_LAST_COLOR_INT = 0x1F

    private val DIMENSION_UNITS = arrayOf("px", "dip", "sp", "pt", "in", "mm")
    private val FRACTION_UNITS = arrayOf("%", "%p")
    private val RADIX_MULTS = floatArrayOf(0.00390625f, 3.0517578E-5f, 1.1920929E-7f, 4.656613E-10f)

    private val ANDROID_ATTR_NAMES = mapOf(
        0x01010000 to "theme",
        0x01010001 to "label",
        0x01010002 to "icon",
        0x01010003 to "name",
        0x01010006 to "permission",
        0x01010007 to "readPermission",
        0x01010008 to "writePermission",
        0x01010009 to "protectionLevel",
        0x0101000e to "enabled",
        0x0101000f to "debuggable",
        0x01010010 to "exported",
        0x01010011 to "process",
        0x01010012 to "taskAffinity",
        0x01010018 to "authorities",
        0x0101001a to "grantUriPermissions",
        0x0101001b to "initOrder",
        0x0101001c to "priority",
        0x0101001d to "launchMode",
        0x0101001e to "screenOrientation",
        0x0101001f to "configChanges",
        0x01010020 to "description",
        0x01010024 to "value",
        0x01010025 to "resource",
        0x01010026 to "mimeType",
        0x01010027 to "scheme",
        0x01010028 to "host",
        0x01010029 to "port",
        0x0101002a to "path",
        0x0101002b to "pathPrefix",
        0x0101002c to "pathPattern",
        0x0101002d to "targetPackage",
        0x01010030 to "targetActivity",
        0x0101020c to "minSdkVersion",
        0x0101021b to "versionCode",
        0x0101021c to "versionName",
        0x01010270 to "targetSdkVersion",
        0x01010271 to "maxSdkVersion",
        0x01010280 to "allowBackup",
        0x0101028e to "installLocation",
        0x010102d3 to "hardwareAccelerated",
        0x0101035a to "largeHeap",
        0x010103af to "supportsRtl",
        0x010103f6 to "extractNativeLibs",
        0x010104ec to "usesCleartextTraffic",
        0x010104f5 to "networkSecurityConfig",
        0x010104f6 to "roundIcon",
        0x01010572 to "compileSdkVersion",
        0x01010573 to "compileSdkVersionCodename",
        0x0101057a to "appComponentFactory",
        0x01010599 to "foregroundServiceType",
        0x01010603 to "requestLegacyExternalStorage",
        0x01010644 to "dataExtractionRules",
        0x0101064a to "fullBackupContent",
        0x0101066b to "localeConfig",
        0x0101000b to "sharedUserId"
    )

    fun decodeFromApk(
        apkFile: File,
        maxInputBytes: Int = DEFAULT_MAX_INPUT_BYTES
    ): Result<String> = runCatching {
        if (!apkFile.isFile) throw IOException("APK file not found: ${apkFile.name}")
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw IOException("AndroidManifest.xml missing in ${apkFile.name}")
            zip.getInputStream(entry).use { input ->
                decodeStream(input, maxBytes = maxInputBytes)
            }
        }
    }

    fun decodeStream(
        input: InputStream,
        maxBytes: Int = DEFAULT_MAX_INPUT_BYTES,
        maxOutputChars: Int = DEFAULT_MAX_OUTPUT_CHARS
    ): String {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                throw IOException("AndroidManifest.xml exceeds maximum allowed size ($maxBytes bytes).")
            }
            bos.write(buf, 0, read)
        }
        return decode(bos.toByteArray(), maxOutputChars = maxOutputChars)
    }

    fun decode(
        axmlBytes: ByteArray,
        maxOutputChars: Int = DEFAULT_MAX_OUTPUT_CHARS
    ): String {
        if (axmlBytes.size < 8) throw IOException("AXML payload too short (${axmlBytes.size} bytes).")
        val bb = ByteBuffer.wrap(axmlBytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = bb.getShort(0).toInt() and 0xFFFF
        val rootHeaderSize = bb.getShort(2).toInt() and 0xFFFF
        val rootSize = bb.getInt(4)
        if (rootType != RES_XML_TYPE) {
            throw IOException("Invalid AXML header magic: 0x${rootType.toString(16)}")
        }
        if (rootHeaderSize < 8 || rootHeaderSize > axmlBytes.size) {
            throw IOException("Invalid AXML root header size: $rootHeaderSize")
        }
        val limit = if (rootSize in rootHeaderSize..axmlBytes.size) rootSize else axmlBytes.size

        var strings: List<String> = emptyList()
        var resourceMap = IntArray(0)
        val nsUriToPrefix = LinkedHashMap<String, String>()
        val nsStack = ArrayDeque<Pair<String, String>>()
        val pendingNamespaces = mutableListOf<Pair<String, String>>()
        var openTagPendingClose = false
        var depth = 0
        val out = StringBuilder(4096)
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")

        var offset = rootHeaderSize
        while (offset + 8 <= limit) {
            val chunkType = bb.getShort(offset).toInt() and 0xFFFF
            val headerSize = bb.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = bb.getInt(offset + 4)
            if (chunkSize < 8 || headerSize < 8 || offset + chunkSize > limit) {
                throw IOException("Truncated AXML chunk at offset $offset (type=0x${chunkType.toString(16)}, size=$chunkSize).")
            }
            if (out.length > maxOutputChars) {
                out.append("\n<!-- Output truncated at $maxOutputChars characters -->\n")
                break
            }

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    strings = parseStringPool(axmlBytes, bb, offset, headerSize, chunkSize)
                }
                RES_XML_RESOURCE_MAP_TYPE -> {
                    val count = (chunkSize - headerSize) / 4
                    if (count in 0..100_000) {
                        resourceMap = IntArray(count) { i -> bb.getInt(offset + headerSize + i * 4) }
                    }
                }
                RES_XML_START_NAMESPACE_TYPE -> {
                    if (offset + headerSize + 8 <= offset + chunkSize) {
                        val prefixIdx = bb.getInt(offset + headerSize)
                        val uriIdx = bb.getInt(offset + headerSize + 4)
                        val prefix = strings.getOrNull(prefixIdx).orEmpty()
                        val uri = strings.getOrNull(uriIdx).orEmpty()
                        if (uri.isNotEmpty()) {
                            nsUriToPrefix[uri] = prefix
                            nsStack.addLast(prefix to uri)
                            pendingNamespaces += prefix to uri
                        }
                    }
                }
                RES_XML_END_NAMESPACE_TYPE -> {
                    if (offset + headerSize + 8 <= offset + chunkSize) {
                        val prefixIdx = bb.getInt(offset + headerSize)
                        val uriIdx = bb.getInt(offset + headerSize + 4)
                        val prefix = strings.getOrNull(prefixIdx).orEmpty()
                        val uri = strings.getOrNull(uriIdx).orEmpty()
                        if (nsStack.isNotEmpty()) {
                            val idx = nsStack.indexOfLast { it.first == prefix && it.second == uri }
                            if (idx >= 0) nsStack.removeAt(idx)
                        }
                        val fallback = nsStack.lastOrNull { it.second == uri }?.first
                        if (fallback != null) nsUriToPrefix[uri] = fallback else nsUriToPrefix.remove(uri)
                    }
                }
                RES_XML_START_ELEMENT_TYPE -> {
                    if (depth >= MAX_NESTING_DEPTH) {
                        throw IOException("AXML nesting depth exceeded $MAX_NESTING_DEPTH.")
                    }
                    if (openTagPendingClose) {
                        out.append(">\n")
                        openTagPendingClose = false
                    }
                    val extStart = offset + headerSize
                    if (extStart + 20 > offset + chunkSize) {
                        throw IOException("Malformed START_ELEMENT chunk at $offset.")
                    }
                    val nsIdx = bb.getInt(extStart)
                    val nameIdx = bb.getInt(extStart + 4)
                    val attrStart = bb.getShort(extStart + 8).toInt() and 0xFFFF
                    val attrSize = bb.getShort(extStart + 10).toInt() and 0xFFFF
                    val attrCount = bb.getShort(extStart + 12).toInt() and 0xFFFF

                    val tagName = formatQName(
                        nsUri = strings.getOrNull(nsIdx),
                        localName = strings.getOrNull(nameIdx).orEmpty().ifEmpty { "unknown" },
                        nsUriToPrefix = nsUriToPrefix
                    )
                    appendIndent(out, depth)
                    out.append('<').append(tagName)

                    if (pendingNamespaces.isNotEmpty()) {
                        for ((prefix, uri) in pendingNamespaces) {
                            out.append(" xmlns")
                            if (prefix.isNotEmpty()) out.append(':').append(prefix)
                            out.append("=\"").append(escapeXmlAttr(uri)).append('"')
                        }
                        pendingNamespaces.clear()
                    }

                    val step = if (attrSize >= 20) attrSize else 20
                    var attrOffset = extStart + attrStart
                    for (i in 0 until attrCount) {
                        if (attrOffset + 20 > offset + chunkSize) break
                        val aNsIdx = bb.getInt(attrOffset)
                        val aNameIdx = bb.getInt(attrOffset + 4)
                        val aRawValIdx = bb.getInt(attrOffset + 8)
                        val dataType = bb.get(attrOffset + 15).toInt() and 0xFF
                        val data = bb.getInt(attrOffset + 16)

                        val rawName = strings.getOrNull(aNameIdx).orEmpty()
                        val localName = if (rawName.isNotEmpty()) {
                            rawName
                        } else {
                            val resId = resourceMap.getOrNull(aNameIdx) ?: 0
                            ANDROID_ATTR_NAMES[resId] ?: if (resId != 0) "attr_${resId.toString(16)}" else "attr_$i"
                        }
                        val aNsUri = strings.getOrNull(aNsIdx)
                        val attrQName = formatQName(aNsUri, localName, nsUriToPrefix)
                        val attrVal = formatAttributeValue(dataType, data, aRawValIdx, strings)
                        out.append(' ').append(attrQName).append("=\"").append(escapeXmlAttr(attrVal)).append('"')
                        attrOffset += step
                    }
                    openTagPendingClose = true
                    depth++
                }
                RES_XML_END_ELEMENT_TYPE -> {
                    val extStart = offset + headerSize
                    val nsIdx = if (extStart + 8 <= offset + chunkSize) bb.getInt(extStart) else -1
                    val nameIdx = if (extStart + 8 <= offset + chunkSize) bb.getInt(extStart + 4) else -1
                    if (depth > 0) depth--
                    if (openTagPendingClose) {
                        out.append(" />\n")
                        openTagPendingClose = false
                    } else {
                        val tagName = formatQName(
                            nsUri = strings.getOrNull(nsIdx),
                            localName = strings.getOrNull(nameIdx).orEmpty().ifEmpty { "unknown" },
                            nsUriToPrefix = nsUriToPrefix
                        )
                        appendIndent(out, depth)
                        out.append("</").append(tagName).append(">\n")
                    }
                }
                RES_XML_CDATA_TYPE -> {
                    if (openTagPendingClose) {
                        out.append('>')
                        openTagPendingClose = false
                    }
                    val extStart = offset + headerSize
                    if (extStart + 4 <= offset + chunkSize) {
                        val dataIdx = bb.getInt(extStart)
                        val text = strings.getOrNull(dataIdx).orEmpty()
                        out.append(escapeXmlText(text))
                    }
                }
            }
            offset += chunkSize
        }
        return out.toString()
    }

    fun stageManifestXmlFile(
        cacheDir: File,
        packageName: String,
        xmlContent: String
    ): File {
        val dir = File(cacheDir, "manifest_xml_staging").apply { if (!exists()) mkdirs() }
        pruneOldStaging(dir)
        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "app" }
        val file = File(dir, "${safePkg}_AndroidManifest.xml")
        file.writeText(xmlContent, StandardCharsets.UTF_8)
        return file
    }

    private fun pruneOldStaging(dir: File, maxAgeMs: Long = 6L * 60L * 60L * 1000L) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { child ->
            if (child.isFile && (now - child.lastModified()) > maxAgeMs) {
                runCatching { child.delete() }
            }
        }
    }

    private fun parseStringPool(
        bytes: ByteArray,
        bb: ByteBuffer,
        chunkStart: Int,
        headerSize: Int,
        chunkSize: Int
    ): List<String> {
        if (headerSize < 28 || chunkStart + 28 > bytes.size) {
            throw IOException("Malformed string pool header.")
        }
        val stringCount = bb.getInt(chunkStart + 8)
        val flags = bb.getInt(chunkStart + 16)
        val stringsStart = bb.getInt(chunkStart + 20)
        if (stringCount < 0 || stringCount > 500_000) {
            throw IOException("Invalid string pool count: $stringCount")
        }
        val isUtf8 = (flags and FLAG_UTF8) != 0
        val offsetsStart = chunkStart + headerSize
        val poolEnd = chunkStart + chunkSize
        val dataBase = chunkStart + stringsStart
        if (dataBase < offsetsStart || dataBase > poolEnd) {
            throw IOException("Invalid string pool data offset: $stringsStart")
        }

        val result = ArrayList<String>(stringCount)
        for (i in 0 until stringCount) {
            val offsetPos = offsetsStart + i * 4
            if (offsetPos + 4 > dataBase) break
            val strRelOffset = bb.getInt(offsetPos)
            val strPos = dataBase + strRelOffset
            if (strRelOffset < 0 || strPos >= poolEnd) {
                result += ""
                continue
            }
            result += if (isUtf8) readUtf8String(bytes, strPos, poolEnd) else readUtf16String(bytes, bb, strPos, poolEnd)
        }
        return result
    }

    private fun readUtf8String(bytes: ByteArray, start: Int, limit: Int): String {
        var pos = start
        if (pos >= limit) return ""
        val u16LenFirst = bytes[pos++].toInt() and 0xFF
        if ((u16LenFirst and 0x80) != 0) {
            if (pos >= limit) return ""
            pos++ // skip low byte of UTF-16 length
        }
        if (pos >= limit) return ""
        val byteLenFirst = bytes[pos++].toInt() and 0xFF
        val byteLen = if ((byteLenFirst and 0x80) != 0) {
            if (pos >= limit) return ""
            val second = bytes[pos++].toInt() and 0xFF
            ((byteLenFirst and 0x7F) shl 8) or second
        } else {
            byteLenFirst
        }
        val safeLen = byteLen.coerceIn(0, (limit - pos).coerceAtLeast(0))
        return String(bytes, pos, safeLen, StandardCharsets.UTF_8)
    }

    private fun readUtf16String(bytes: ByteArray, bb: ByteBuffer, start: Int, limit: Int): String {
        var pos = start
        if (pos + 2 > limit) return ""
        val first = bb.getShort(pos).toInt() and 0xFFFF
        pos += 2
        val charLen = if ((first and 0x8000) != 0) {
            if (pos + 2 > limit) return ""
            val second = bb.getShort(pos).toInt() and 0xFFFF
            pos += 2
            ((first and 0x7FFF) shl 16) or second
        } else {
            first
        }
        val maxChars = ((limit - pos).coerceAtLeast(0)) / 2
        val safeChars = charLen.coerceIn(0, maxChars)
        return String(bytes, pos, safeChars * 2, StandardCharsets.UTF_16LE)
    }

    private fun formatQName(
        nsUri: String?,
        localName: String,
        nsUriToPrefix: Map<String, String>
    ): String {
        if (nsUri.isNullOrEmpty()) return localName
        val prefix = nsUriToPrefix[nsUri]
        return if (!prefix.isNullOrEmpty()) "$prefix:$localName" else localName
    }

    private fun formatAttributeValue(
        dataType: Int,
        data: Int,
        rawValueIdx: Int,
        strings: List<String>
    ): String {
        if (dataType == TYPE_STRING) {
            return strings.getOrNull(data).orEmpty()
        }
        if (rawValueIdx >= 0 && rawValueIdx < strings.size) {
            return strings[rawValueIdx]
        }
        return when (dataType) {
            TYPE_NULL -> ""
            TYPE_REFERENCE, TYPE_DYNAMIC_REFERENCE -> "@0x${String.format(Locale.US, "%08x", data)}"
            TYPE_ATTRIBUTE -> "?0x${String.format(Locale.US, "%08x", data)}"
            TYPE_FLOAT -> java.lang.Float.intBitsToFloat(data).toString()
            TYPE_DIMENSION -> "${complexToFloat(data)}${DIMENSION_UNITS.getOrElse(data and 0x0F) { "" }}"
            TYPE_FRACTION -> "${complexToFloat(data) * 100f}${FRACTION_UNITS.getOrElse(data and 0x0F) { "" }}"
            TYPE_INT_DEC -> data.toString()
            TYPE_INT_HEX -> "0x${Integer.toHexString(data)}"
            TYPE_INT_BOOLEAN -> if (data != 0) "true" else "false"
            in TYPE_FIRST_COLOR_INT..TYPE_LAST_COLOR_INT -> "#${String.format(Locale.US, "%08x", data)}"
            else -> "0x${Integer.toHexString(data)}"
        }
    }

    private fun complexToFloat(complex: Int): Float {
        val mantissa = complex and -256
        val radix = (complex shr 4) and 0x03
        return mantissa * RADIX_MULTS[radix]
    }

    private fun appendIndent(out: StringBuilder, depth: Int) {
        repeat(depth) { out.append("  ") }
    }

    private fun escapeXmlAttr(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\n' -> append("&#10;")
                '\r' -> append("&#13;")
                '\t' -> append("&#9;")
                else -> append(ch)
            }
        }
    }

    private fun escapeXmlText(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(ch)
            }
        }
    }
}
