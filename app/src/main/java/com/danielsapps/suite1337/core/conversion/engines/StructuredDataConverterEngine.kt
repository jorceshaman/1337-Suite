package com.danielsapps.suite1337.core.conversion.engines

import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonNull
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

sealed interface StructuredValue {
    data class Obj(val entries: LinkedHashMap<String, StructuredValue>) : StructuredValue
    data class Arr(val items: List<StructuredValue>) : StructuredValue
    data class Str(val value: String) : StructuredValue
    data class IntNum(val value: Long) : StructuredValue
    data class FloatNum(val value: Double) : StructuredValue
    data class Bool(val value: Boolean) : StructuredValue
    data object Null : StructuredValue
}

/**
 * Pure-Kotlin bidirectional structured data engine across:
 * `.csv` (RFC 4180) <-> `.tsv` <-> `.json` <-> `.jsonl` <-> `.yaml` <-> `.toml` <-> `.xml`.
 */
object StructuredDataConverterEngine {

    fun convertText(
        raw: String,
        sourceExt: String,
        targetId: String
    ): String {
        val value = parse(raw, sourceExt)
        return when (targetId) {
            FormatConversionRegistry.DATA_CSV -> serializeDelimited(value, ',')
            FormatConversionRegistry.DATA_TSV -> serializeDelimited(value, '\t')
            FormatConversionRegistry.DATA_JSON -> serializeJson(value, pretty = true) + "\n"
            FormatConversionRegistry.DATA_JSONL -> serializeJsonl(value)
            FormatConversionRegistry.DATA_YAML -> serializeYaml(value)
            FormatConversionRegistry.DATA_TOML -> serializeToml(value)
            FormatConversionRegistry.DATA_XML -> serializeXml(value)
            else -> serializeJson(value, pretty = true) + "\n"
        }
    }

    fun parse(raw: String, sourceExt: String): StructuredValue {
        val clean = raw.removePrefix("\uFEFF")
        return when (sourceExt.lowercase(Locale.US)) {
            "csv" -> parseDelimited(clean, ',')
            "tsv" -> parseDelimited(clean, '\t')
            "json" -> parseJson(clean)
            "jsonl", "ndjson" -> parseJsonl(clean)
            "yaml", "yml" -> parseYaml(clean)
            "toml" -> parseToml(clean)
            "xml" -> parseXml(clean)
            else -> parseJson(clean)
        }
    }

    fun toTableRows(value: StructuredValue): Pair<List<String>, List<List<String>>> {
        val objects: List<Map<String, StructuredValue>> = when (value) {
            is StructuredValue.Arr -> value.items.mapIndexed { idx, item ->
                when (item) {
                    is StructuredValue.Obj -> item.entries
                    else -> mapOf("value" to item)
                }
            }
            is StructuredValue.Obj -> {
                val arrayChild = value.entries.values.firstOrNull { it is StructuredValue.Arr } as? StructuredValue.Arr
                if (arrayChild != null && value.entries.size == 1) {
                    return toTableRows(arrayChild)
                }
                listOf(value.entries)
            }
            else -> listOf(mapOf("value" to value))
        }
        val headers = LinkedHashSet<String>()
        objects.forEach { headers += it.keys }
        val cols = headers.toList().ifEmpty { listOf("value") }
        val rows = objects.map { rowMap ->
            cols.map { key -> scalarToString(rowMap[key] ?: StructuredValue.Null) }
        }
        return cols to rows
    }

    fun fromTableRows(headers: List<String>, rows: List<List<String>>): StructuredValue.Arr {
        val safeHeaders = headers.mapIndexed { i, h -> h.ifBlank { "col_${i + 1}" } }
        return StructuredValue.Arr(
            rows.map { row ->
                val map = LinkedHashMap<String, StructuredValue>()
                safeHeaders.forEachIndexed { idx, h ->
                    val cell = row.getOrElse(idx) { "" }
                    map[h] = inferScalar(cell)
                }
                StructuredValue.Obj(map)
            }
        )
    }

    // ---- CSV / TSV (RFC 4180) ----

    fun parseDelimited(raw: String, delimiter: Char): StructuredValue.Arr {
        val allRows = parseRfc4180Rows(raw, delimiter)
        if (allRows.isEmpty()) return StructuredValue.Arr(emptyList())
        val headers = allRows.first().mapIndexed { idx, h -> h.trim().ifBlank { "col_${idx + 1}" } }
        return fromTableRows(headers, allRows.drop(1))
    }

    fun parseRfc4180Rows(raw: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val n = raw.length
        while (i < n) {
            val c = raw[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && raw[i + 1] == '"') {
                        field.append('"'); i += 2; continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    delimiter -> { currentRow += field.toString(); field.setLength(0) }
                    '\r' -> {
                        currentRow += field.toString(); field.setLength(0)
                        if (currentRow.any { it.isNotEmpty() }) rows += currentRow.toList()
                        currentRow.clear()
                        if (i + 1 < n && raw[i + 1] == '\n') i++
                    }
                    '\n' -> {
                        currentRow += field.toString(); field.setLength(0)
                        if (currentRow.any { it.isNotEmpty() }) rows += currentRow.toList()
                        currentRow.clear()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += field.toString()
            if (currentRow.any { it.isNotEmpty() }) rows += currentRow.toList()
        }
        return rows
    }

    fun serializeDelimited(value: StructuredValue, delimiter: Char): String {
        val (headers, rows) = toTableRows(value)
        return buildString {
            appendLine(headers.joinToString(delimiter.toString()) { escapeCsvField(it, delimiter) })
            rows.forEach { row ->
                appendLine(row.joinToString(delimiter.toString()) { escapeCsvField(it, delimiter) })
            }
        }
    }

    private fun escapeCsvField(raw: String, delimiter: Char): String {
        val needsQuote = delimiter in raw || '"' in raw || '\n' in raw || '\r' in raw
        return if (needsQuote) "\"${raw.replace("\"", "\"\"")}\"" else raw
    }

    // ---- JSON / JSONL ----

    fun parseJson(raw: String): StructuredValue = fromImmichJson(ImmichJson.parse(raw))

    fun parseJsonl(raw: String): StructuredValue.Arr {
        val items = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { fromImmichJson(ImmichJson.parse(it)) }
        return StructuredValue.Arr(items)
    }

    fun serializeJson(value: StructuredValue, pretty: Boolean = true): String {
        val sb = StringBuilder()
        writeJsonNode(value, pretty = pretty, indent = 0, out = sb)
        return sb.toString()
    }

    fun serializeJsonl(value: StructuredValue): String {
        val items = when (value) {
            is StructuredValue.Arr -> value.items
            else -> listOf(value)
        }
        return items.joinToString("\n") { serializeJson(it, pretty = false) } + "\n"
    }

    private fun fromImmichJson(el: ImmichJsonElement): StructuredValue = when (el) {
        ImmichJsonNull -> StructuredValue.Null
        is ImmichJsonObject -> {
            val map = LinkedHashMap<String, StructuredValue>(el.fields.size)
            el.fields.forEach { (k, v) -> map[k] = fromImmichJson(v) }
            StructuredValue.Obj(map)
        }
        is ImmichJsonArray -> StructuredValue.Arr(el.elements.map(::fromImmichJson))
        is ImmichJsonPrimitive -> {
            if (el.isString) {
                StructuredValue.Str(el.rawValue)
            } else {
                val raw = el.rawValue
                when {
                    raw.equals("true", ignoreCase = true) -> StructuredValue.Bool(true)
                    raw.equals("false", ignoreCase = true) -> StructuredValue.Bool(false)
                    raw.contains('.') || raw.contains('e') || raw.contains('E') ->
                        raw.toDoubleOrNull()?.let { StructuredValue.FloatNum(it) } ?: StructuredValue.Str(raw)
                    else -> raw.toLongOrNull()?.let { StructuredValue.IntNum(it) }
                        ?: raw.toDoubleOrNull()?.let { StructuredValue.FloatNum(it) }
                        ?: StructuredValue.Str(raw)
                }
            }
        }
    }

    private fun quoteJson(raw: String): String = "\"${ImmichJson.escapeString(raw)}\""

    private fun writeJsonNode(value: StructuredValue, pretty: Boolean, indent: Int, out: StringBuilder) {
        when (value) {
            StructuredValue.Null -> out.append("null")
            is StructuredValue.Bool -> out.append(value.value)
            is StructuredValue.IntNum -> out.append(value.value)
            is StructuredValue.FloatNum -> out.append(value.value)
            is StructuredValue.Str -> out.append(quoteJson(value.value))
            is StructuredValue.Arr -> {
                if (value.items.isEmpty()) {
                    out.append("[]")
                    return
                }
                out.append('[')
                if (pretty) out.append('\n')
                val childPad = if (pretty) "  ".repeat(indent + 1) else ""
                value.items.forEachIndexed { idx, item ->
                    if (idx > 0) {
                        out.append(',')
                        if (pretty) out.append('\n')
                    }
                    if (pretty) out.append(childPad)
                    writeJsonNode(item, pretty, indent + 1, out)
                }
                if (pretty) {
                    out.append('\n')
                    out.append("  ".repeat(indent))
                }
                out.append(']')
            }
            is StructuredValue.Obj -> {
                if (value.entries.isEmpty()) {
                    out.append("{}")
                    return
                }
                out.append('{')
                if (pretty) out.append('\n')
                val childPad = if (pretty) "  ".repeat(indent + 1) else ""
                var idx = 0
                value.entries.forEach { (k, v) ->
                    if (idx > 0) {
                        out.append(',')
                        if (pretty) out.append('\n')
                    }
                    if (pretty) out.append(childPad)
                    out.append(quoteJson(k))
                    out.append(if (pretty) ": " else ":")
                    writeJsonNode(v, pretty, indent + 1, out)
                    idx++
                }
                if (pretty) {
                    out.append('\n')
                    out.append("  ".repeat(indent))
                }
                out.append('}')
            }
        }
    }

    // ---- YAML 1.2 (indentation-aware subset) ----

    fun parseYaml(raw: String): StructuredValue {
        val lines = raw.lines()
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") && it.trim() != "---" && it.trim() != "..." }
        if (lines.isEmpty()) return StructuredValue.Obj(LinkedHashMap())

        fun parseBlock(startIdx: Int, minIndent: Int): Pair<StructuredValue, Int> {
            val firstLine = lines[startIdx]
            val firstTrim = firstLine.trimStart()
            if (firstTrim.startsWith("- ")) {
                val items = mutableListOf<StructuredValue>()
                var idx = startIdx
                while (idx < lines.size) {
                    val indent = countIndent(lines[idx])
                    val trim = lines[idx].trimStart()
                    if (indent < minIndent || !trim.startsWith("- ")) break
                    val rest = trim.removePrefix("- ").trim()
                    if (rest.isEmpty() && idx + 1 < lines.size && countIndent(lines[idx + 1]) > indent) {
                        val (child, nextIdx) = parseBlock(idx + 1, countIndent(lines[idx + 1]))
                        items += child
                        idx = nextIdx
                    } else if (rest.contains(": ") && !rest.startsWith("\"") && !rest.startsWith("'")) {
                        val map = LinkedHashMap<String, StructuredValue>()
                        val k = rest.substringBefore(": ").trim()
                        val v = rest.substringAfter(": ").trim()
                        map[k] = parseYamlScalar(v)
                        idx++
                        while (idx < lines.size && countIndent(lines[idx]) > indent && !lines[idx].trimStart().startsWith("- ")) {
                            val subTrim = lines[idx].trimStart()
                            val colon = subTrim.indexOf(':')
                            if (colon > 0) {
                                val sk = subTrim.substring(0, colon).trim()
                                val sv = subTrim.substring(colon + 1).trim()
                                map[sk] = parseYamlScalar(sv)
                            }
                            idx++
                        }
                        items += StructuredValue.Obj(map)
                    } else {
                        items += parseYamlScalar(rest)
                        idx++
                    }
                }
                return StructuredValue.Arr(items) to idx
            }

            val map = LinkedHashMap<String, StructuredValue>()
            var idx = startIdx
            while (idx < lines.size) {
                val indent = countIndent(lines[idx])
                if (indent < minIndent) break
                val trim = lines[idx].trimStart()
                val colon = findUnquotedColon(trim)
                if (colon <= 0) { idx++; continue }
                val key = unquote(trim.substring(0, colon).trim())
                val valStr = trim.substring(colon + 1).trim()
                if (valStr.isEmpty()) {
                    if (idx + 1 < lines.size && countIndent(lines[idx + 1]) > indent) {
                        val (child, nextIdx) = parseBlock(idx + 1, countIndent(lines[idx + 1]))
                        map[key] = child
                        idx = nextIdx
                    } else {
                        map[key] = StructuredValue.Null
                        idx++
                    }
                } else {
                    map[key] = parseYamlScalar(valStr)
                    idx++
                }
            }
            return StructuredValue.Obj(map) to idx
        }

        return parseBlock(0, countIndent(lines.first())).first
    }

    fun serializeYaml(value: StructuredValue): String {
        val sb = StringBuilder()
        writeYamlNode(value, 0, sb)
        return sb.toString().trimEnd() + "\n"
    }

    private fun writeYamlNode(value: StructuredValue, indent: Int, out: StringBuilder) {
        val pad = "  ".repeat(indent)
        when (value) {
            is StructuredValue.Obj -> {
                if (value.entries.isEmpty()) { out.append("{}\n"); return }
                value.entries.forEach { (k, v) ->
                    val safeKey = if (Regex("^[A-Za-z0-9_.-]+$").matches(k)) k else quoteJson(k)
                    when (v) {
                        is StructuredValue.Obj, is StructuredValue.Arr -> {
                            out.append("$pad$safeKey:\n")
                            writeYamlNode(v, indent + 1, out)
                        }
                        else -> out.append("$pad$safeKey: ${formatYamlScalar(v)}\n")
                    }
                }
            }
            is StructuredValue.Arr -> {
                if (value.items.isEmpty()) { out.append("[]\n"); return }
                value.items.forEach { item ->
                    when (item) {
                        is StructuredValue.Obj -> {
                            if (item.entries.isEmpty()) {
                                out.append("$pad- {}\n")
                            } else {
                                val first = item.entries.entries.first()
                                out.append("$pad- ${first.key}: ${formatYamlScalarInline(first.value)}\n")
                                item.entries.entries.drop(1).forEach { (k, v) ->
                                    if (v is StructuredValue.Obj || v is StructuredValue.Arr) {
                                        out.append("$pad  $k:\n")
                                        writeYamlNode(v, indent + 2, out)
                                    } else {
                                        out.append("$pad  $k: ${formatYamlScalar(v)}\n")
                                    }
                                }
                            }
                        }
                        is StructuredValue.Arr -> {
                            out.append("$pad-\n")
                            writeYamlNode(item, indent + 1, out)
                        }
                        else -> out.append("$pad- ${formatYamlScalar(item)}\n")
                    }
                }
            }
            else -> out.append("$pad${formatYamlScalar(value)}\n")
        }
    }

    // ---- TOML v1.0 ----

    fun parseToml(raw: String): StructuredValue.Obj {
        val root = LinkedHashMap<String, StructuredValue>()
        var currentMap: LinkedHashMap<String, StructuredValue> = root

        for (rawLine in raw.lines()) {
            val line = stripTomlComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[[") && line.endsWith("]]")) {
                val path = line.substring(2, line.length - 2).trim().split('.').map { unquote(it.trim()) }
                val parent = navigateToMap(root, path.dropLast(1))
                val key = path.last()
                val existing = (parent[key] as? StructuredValue.Arr)?.items?.toMutableList() ?: mutableListOf()
                val newObj = LinkedHashMap<String, StructuredValue>()
                existing += StructuredValue.Obj(newObj)
                parent[key] = StructuredValue.Arr(existing)
                currentMap = newObj
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                val path = line.substring(1, line.length - 1).trim().split('.').map { unquote(it.trim()) }
                currentMap = navigateToMap(root, path)
                continue
            }
            val eq = line.indexOf('=')
            if (eq > 0) {
                val k = unquote(line.substring(0, eq).trim())
                val v = line.substring(eq + 1).trim()
                currentMap[k] = parseTomlValue(v)
            }
        }
        return StructuredValue.Obj(root)
    }

    fun serializeToml(value: StructuredValue): String {
        val rootObj = when (value) {
            is StructuredValue.Obj -> value
            is StructuredValue.Arr -> StructuredValue.Obj(linkedMapOf("items" to value))
            else -> StructuredValue.Obj(linkedMapOf("value" to value))
        }
        val out = StringBuilder()
        writeTomlSection(rootObj, "", out)
        return out.toString().trimEnd() + "\n"
    }

    private fun writeTomlSection(obj: StructuredValue.Obj, prefix: String, out: StringBuilder) {
        val scalars = obj.entries.filterValues { it !is StructuredValue.Obj && !(it is StructuredValue.Arr && it.items.all { x -> x is StructuredValue.Obj }) }
        val tables = obj.entries.filterValues { it is StructuredValue.Obj }
        val tableArrays = obj.entries.filterValues { it is StructuredValue.Arr && it.items.isNotEmpty() && it.items.all { x -> x is StructuredValue.Obj } }

        scalars.forEach { (k, v) ->
            out.append("${formatTomlKey(k)} = ${formatTomlValue(v)}\n")
        }
        tables.forEach { (k, v) ->
            val full = if (prefix.isEmpty()) formatTomlKey(k) else "$prefix.${formatTomlKey(k)}"
            if (out.isNotEmpty()) out.append('\n')
            out.append("[$full]\n")
            writeTomlSection(v as StructuredValue.Obj, full, out)
        }
        tableArrays.forEach { (k, v) ->
            val full = if (prefix.isEmpty()) formatTomlKey(k) else "$prefix.${formatTomlKey(k)}"
            (v as StructuredValue.Arr).items.forEach { elem ->
                if (out.isNotEmpty()) out.append('\n')
                out.append("[[$full]]\n")
                writeTomlSection(elem as StructuredValue.Obj, full, out)
            }
        }
    }

    // ---- XML (XXE-safe via PodcastXmlPullParserSupport) ----

    fun parseXml(raw: String): StructuredValue {
        val parser = PodcastXmlPullParserSupport.newPullParser(raw)
        var event = parser.eventType
        while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) {
            event = parser.next()
        }
        if (event != XmlPullParser.START_TAG) return StructuredValue.Obj(LinkedHashMap())
        val rootName = parser.name ?: "root"
        val rootVal = readXmlElement(parser)
        return if (rootName.equals("root", true) || rootName.equals("records", true)) {
            rootVal
        } else {
            StructuredValue.Obj(linkedMapOf(rootName to rootVal))
        }
    }

    private fun readXmlElement(parser: XmlPullParser): StructuredValue {
        val attrs = LinkedHashMap<String, StructuredValue>()
        for (i in 0 until parser.attributeCount) {
            attrs["@${parser.getAttributeName(i)}"] = inferScalar(parser.getAttributeValue(i))
        }
        val children = LinkedHashMap<String, MutableList<StructuredValue>>()
        val textBuf = StringBuilder()
        var event = parser.next()
        while (event != XmlPullParser.END_TAG && event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val childName = parser.name ?: "item"
                    val childVal = readXmlElement(parser)
                    children.getOrPut(childName) { mutableListOf() }.add(childVal)
                }
                XmlPullParser.TEXT -> textBuf.append(parser.text.orEmpty())
            }
            event = parser.next()
        }
        if (children.isEmpty() && attrs.isEmpty()) {
            return inferScalar(textBuf.toString().trim())
        }
        if (children.size == 1 && attrs.isEmpty() && children.keys.first() in setOf("row", "item", "record")) {
            return StructuredValue.Arr(children.values.first())
        }
        val map = LinkedHashMap<String, StructuredValue>(attrs)
        children.forEach { (k, list) ->
            map[k] = if (list.size == 1) list.first() else StructuredValue.Arr(list)
        }
        val txt = textBuf.toString().trim()
        if (txt.isNotEmpty()) map["#text"] = inferScalar(txt)
        return StructuredValue.Obj(map)
    }

    fun serializeXml(value: StructuredValue, rootName: String = "root"): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        when (value) {
            is StructuredValue.Arr -> {
                appendLine("<$rootName>")
                value.items.forEach { item -> appendXmlElement("item", item, 1, this) }
                appendLine("</$rootName>")
            }
            else -> appendXmlElement(rootName, value, 0, this)
        }
    }

    private fun appendXmlElement(name: String, value: StructuredValue, depth: Int, out: StringBuilder) {
        val safeTag = name.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "item" }
        val pad = "  ".repeat(depth)
        when (value) {
            is StructuredValue.Obj -> {
                out.appendLine("$pad<$safeTag>")
                value.entries.forEach { (k, v) -> appendXmlElement(k, v, depth + 1, out) }
                out.appendLine("$pad</$safeTag>")
            }
            is StructuredValue.Arr -> {
                value.items.forEach { item -> appendXmlElement(safeTag, item, depth, out) }
            }
            else -> out.appendLine("$pad<$safeTag>${xmlEsc(scalarToString(value))}</$safeTag>")
        }
    }

    // ---- Shared scalar helpers ----

    private fun inferScalar(raw: String): StructuredValue = when {
        raw.equals("null", true) -> StructuredValue.Null
        raw.equals("true", true) -> StructuredValue.Bool(true)
        raw.equals("false", true) -> StructuredValue.Bool(false)
        raw.toLongOrNull() != null && !raw.startsWith("0") || raw == "0" -> StructuredValue.IntNum(raw.toLong())
        raw.toDoubleOrNull() != null && raw.contains('.') -> StructuredValue.FloatNum(raw.toDouble())
        else -> StructuredValue.Str(raw)
    }

    private fun scalarToString(v: StructuredValue): String = when (v) {
        StructuredValue.Null -> ""
        is StructuredValue.Bool -> v.value.toString()
        is StructuredValue.IntNum -> v.value.toString()
        is StructuredValue.FloatNum -> v.value.toString()
        is StructuredValue.Str -> v.value
        else -> serializeJson(v, pretty = false)
    }

    private fun parseYamlScalar(raw: String): StructuredValue = when {
        raw == "null" || raw == "~" -> StructuredValue.Null
        raw == "true" -> StructuredValue.Bool(true)
        raw == "false" -> StructuredValue.Bool(false)
        raw == "[]" -> StructuredValue.Arr(emptyList())
        raw == "{}" -> StructuredValue.Obj(LinkedHashMap())
        (raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith('\'') && raw.endsWith('\'')) ->
            StructuredValue.Str(unquote(raw))
        raw.toLongOrNull() != null -> StructuredValue.IntNum(raw.toLong())
        raw.toDoubleOrNull() != null -> StructuredValue.FloatNum(raw.toDouble())
        else -> StructuredValue.Str(raw)
    }

    private fun formatYamlScalar(v: StructuredValue): String = when (v) {
        StructuredValue.Null -> "null"
        is StructuredValue.Bool -> v.value.toString()
        is StructuredValue.IntNum -> v.value.toString()
        is StructuredValue.FloatNum -> v.value.toString()
        is StructuredValue.Str -> if (v.value.isEmpty() || v.value.contains(':') || v.value.contains('\n') || v.value.contains('#') || v.value.toDoubleOrNull() != null) quoteJson(v.value) else v.value
        else -> serializeJson(v, pretty = false)
    }

    private fun formatYamlScalarInline(v: StructuredValue): String =
        if (v is StructuredValue.Obj || v is StructuredValue.Arr) serializeJson(v, pretty = false) else formatYamlScalar(v)

    private fun parseTomlValue(raw: String): StructuredValue = when {
        raw == "true" -> StructuredValue.Bool(true)
        raw == "false" -> StructuredValue.Bool(false)
        raw.startsWith('[') && raw.endsWith(']') -> {
            val inner = raw.substring(1, raw.length - 1).trim()
            if (inner.isEmpty()) StructuredValue.Arr(emptyList())
            else StructuredValue.Arr(splitTopLevel(inner, ',').map { parseTomlValue(it.trim()) })
        }
        (raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith('\'') && raw.endsWith('\'')) ->
            StructuredValue.Str(unquote(raw))
        raw.replace("_", "").toLongOrNull() != null -> StructuredValue.IntNum(raw.replace("_", "").toLong())
        raw.replace("_", "").toDoubleOrNull() != null -> StructuredValue.FloatNum(raw.replace("_", "").toDouble())
        else -> StructuredValue.Str(raw)
    }

    private fun formatTomlValue(v: StructuredValue): String = when (v) {
        StructuredValue.Null -> "\"\""
        is StructuredValue.Bool -> v.value.toString()
        is StructuredValue.IntNum -> v.value.toString()
        is StructuredValue.FloatNum -> v.value.toString()
        is StructuredValue.Str -> quoteJson(v.value)
        is StructuredValue.Arr -> "[" + v.items.joinToString(", ") { formatTomlValue(it) } + "]"
        is StructuredValue.Obj -> "{ " + v.entries.entries.joinToString(", ") { "${formatTomlKey(it.key)} = ${formatTomlValue(it.value)}" } + " }"
    }

    private fun formatTomlKey(k: String): String =
        if (Regex("^[A-Za-z0-9_-]+$").matches(k)) k else quoteJson(k)

    private fun navigateToMap(root: LinkedHashMap<String, StructuredValue>, path: List<String>): LinkedHashMap<String, StructuredValue> {
        var cur = root
        for (seg in path) {
            val next = cur[seg]
            cur = when (next) {
                is StructuredValue.Obj -> next.entries
                is StructuredValue.Arr -> (next.items.lastOrNull() as? StructuredValue.Obj)?.entries
                    ?: LinkedHashMap<String, StructuredValue>().also { cur[seg] = StructuredValue.Obj(it) }
                else -> LinkedHashMap<String, StructuredValue>().also { cur[seg] = StructuredValue.Obj(it) }
            }
        }
        return cur
    }

    private fun countIndent(line: String): Int = line.takeWhile { it == ' ' }.length

    private fun findUnquotedColon(s: String): Int {
        var inQ = false
        var q = ' '
        for (i in s.indices) {
            val c = s[i]
            if (inQ) { if (c == q) inQ = false }
            else if (c == '"' || c == '\'') { inQ = true; q = c }
            else if (c == ':' && (i == s.lastIndex || s[i + 1] == ' ')) return i
        }
        return -1
    }

    private fun stripTomlComment(line: String): String {
        var inQ = false
        var q = ' '
        for (i in line.indices) {
            val c = line[i]
            if (inQ) { if (c == q) inQ = false }
            else if (c == '"' || c == '\'') { inQ = true; q = c }
            else if (c == '#') return line.substring(0, i)
        }
        return line
    }

    private fun splitTopLevel(raw: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var depth = 0
        var inQ = false
        var q = ' '
        for (c in raw) {
            if (inQ) { cur.append(c); if (c == q) inQ = false }
            else when {
                c == '"' || c == '\'' -> { inQ = true; q = c; cur.append(c) }
                c == '[' || c == '{' -> { depth++; cur.append(c) }
                c == ']' || c == '}' -> { depth--; cur.append(c) }
                c == sep && depth == 0 -> { out += cur.toString(); cur.setLength(0) }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun unquote(s: String): String =
        if (s.length >= 2 && ((s.first() == '"' && s.last() == '"') || (s.first() == '\'' && s.last() == '\''))) {
            s.substring(1, s.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
        } else s

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
