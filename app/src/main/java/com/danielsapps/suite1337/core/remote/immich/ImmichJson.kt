package com.danielsapps.suite1337.core.remote.immich

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

sealed interface ImmichJsonElement

data object ImmichJsonNull : ImmichJsonElement

data class ImmichJsonPrimitive(
    val rawValue: String,
    val isString: Boolean
) : ImmichJsonElement {
    val asString: String?
        get() = rawValue

    val asLong: Long?
        get() = if (isString) rawValue.toLongOrNull() else rawValue.toLongOrNull() ?: rawValue.toDoubleOrNull()?.toLong()

    val asInt: Int?
        get() = asLong?.toInt()

    val asDouble: Double?
        get() = rawValue.toDoubleOrNull()

    val asBoolean: Boolean?
        get() = when {
            rawValue.equals("true", ignoreCase = true) -> true
            rawValue.equals("false", ignoreCase = true) -> false
            else -> null
        }
}

data class ImmichJsonArray(
    val elements: List<ImmichJsonElement>
) : ImmichJsonElement {
    val size: Int get() = elements.size

    fun getOrNull(index: Int): ImmichJsonElement? = elements.getOrNull(index)

    fun objects(): List<ImmichJsonObject> = elements.mapNotNull { it as? ImmichJsonObject }

    fun strings(): List<String> = elements.mapNotNull { (it as? ImmichJsonPrimitive)?.asString }
}

data class ImmichJsonObject(
    val fields: Map<String, ImmichJsonElement>
) : ImmichJsonElement {
    operator fun get(key: String): ImmichJsonElement? = fields[key]

    fun string(key: String): String? =
        (fields[key] as? ImmichJsonPrimitive)?.asString

    fun nonBlankString(key: String): String? =
        string(key)?.takeIf { it.isNotBlank() }

    fun long(key: String): Long? =
        (fields[key] as? ImmichJsonPrimitive)?.asLong

    fun int(key: String): Int? =
        (fields[key] as? ImmichJsonPrimitive)?.asInt

    fun double(key: String): Double? =
        (fields[key] as? ImmichJsonPrimitive)?.asDouble

    fun boolean(key: String): Boolean? =
        (fields[key] as? ImmichJsonPrimitive)?.asBoolean

    fun obj(key: String): ImmichJsonObject? =
        fields[key] as? ImmichJsonObject

    fun array(key: String): ImmichJsonArray? =
        fields[key] as? ImmichJsonArray
}

/**
 * Pure-Kotlin RFC-8259 JSON parser, builder, and ISO-8601 timestamp helper so Immich API
 * payloads work natively in JVM unit tests without `org.json` Android framework stubs.
 */
object ImmichJson {

    fun parse(raw: String): ImmichJsonElement {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ImmichJsonNull
        val parser = Parser(trimmed)
        val parsed = parser.parseValue()
        parser.skipWhitespace()
        return parsed
    }

    fun parseObjectOrNull(raw: String): ImmichJsonObject? =
        runCatching { parse(raw) as? ImmichJsonObject }.getOrNull()

    fun parseArrayOrNull(raw: String): ImmichJsonArray? =
        runCatching { parse(raw) as? ImmichJsonArray }.getOrNull()

    fun obj(vararg pairs: Pair<String, Any?>): ImmichJsonObject {
        val map = LinkedHashMap<String, ImmichJsonElement>(pairs.size)
        for ((k, v) in pairs) {
            if (v != null) {
                map[k] = toElement(v)
            }
        }
        return ImmichJsonObject(map)
    }

    fun objWithNulls(vararg pairs: Pair<String, Any?>): ImmichJsonObject {
        val map = LinkedHashMap<String, ImmichJsonElement>(pairs.size)
        for ((k, v) in pairs) {
            map[k] = toElement(v)
        }
        return ImmichJsonObject(map)
    }

    fun arr(items: Iterable<Any?>): ImmichJsonArray =
        ImmichJsonArray(items.map(::toElement))

    fun stringify(element: ImmichJsonElement): String {
        val sb = StringBuilder()
        writeJson(element, sb)
        return sb.toString()
    }

    fun toElement(value: Any?): ImmichJsonElement = when (value) {
        null -> ImmichJsonNull
        is ImmichJsonElement -> value
        is String -> ImmichJsonPrimitive(value, isString = true)
        is Boolean -> ImmichJsonPrimitive(value.toString(), isString = false)
        is Number -> ImmichJsonPrimitive(value.toString(), isString = false)
        is Iterable<*> -> ImmichJsonArray(value.map(::toElement))
        is Array<*> -> ImmichJsonArray(value.map(::toElement))
        is Map<*, *> -> {
            val map = LinkedHashMap<String, ImmichJsonElement>(value.size)
            value.forEach { (k, v) ->
                if (k != null) {
                    map[k.toString()] = toElement(v)
                }
            }
            ImmichJsonObject(map)
        }
        else -> ImmichJsonPrimitive(value.toString(), isString = true)
    }

    fun parseIsoTimestampMs(raw: String?): Long {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        return runCatching { Instant.parse(clean).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(clean).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }

    fun formatIsoUtc(epochMs: Long): String {
        val safeMs = if (epochMs > 0L) epochMs else System.currentTimeMillis()
        return DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(safeMs).atOffset(ZoneOffset.UTC))
    }

    fun escapeString(raw: String): String {
        val sb = StringBuilder(raw.length + 2)
        writeEscapedString(raw, sb)
        return sb.substring(1, sb.length - 1)
    }

    private fun writeJson(element: ImmichJsonElement, sb: StringBuilder) {
        when (element) {
            ImmichJsonNull -> sb.append("null")
            is ImmichJsonPrimitive -> {
                if (element.isString) {
                    writeEscapedString(element.rawValue, sb)
                } else {
                    sb.append(element.rawValue)
                }
            }
            is ImmichJsonArray -> {
                sb.append('[')
                element.elements.forEachIndexed { idx, child ->
                    if (idx > 0) sb.append(',')
                    writeJson(child, sb)
                }
                sb.append(']')
            }
            is ImmichJsonObject -> {
                sb.append('{')
                var first = true
                element.fields.forEach { (k, v) ->
                    if (!first) sb.append(',')
                    first = false
                    writeEscapedString(k, sb)
                    sb.append(':')
                    writeJson(v, sb)
                }
                sb.append('}')
            }
        }
    }

    private fun writeEscapedString(raw: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseValue(): ImmichJsonElement {
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> ImmichJsonPrimitive(parseString(), isString = true)
                't' -> parseLiteral("true", "true")
                'f' -> parseLiteral("false", "false")
                'n' -> {
                    expectLiteral("null")
                    ImmichJsonNull
                }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected JSON character '$ch' at $pos")
            }
        }

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) {
                pos++
            }
        }

        private fun parseObject(): ImmichJsonObject {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, ImmichJsonElement>()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return ImmichJsonObject(map)
            }
            while (pos < src.length) {
                skipWhitespace()
                if (src[pos] != '"') throw IllegalArgumentException("Expected string key at $pos")
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' after key '$key' at $pos")
                }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated JSON object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return ImmichJsonObject(map)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON object")
        }

        private fun parseArray(): ImmichJsonArray {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<ImmichJsonElement>()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return ImmichJsonArray(list)
            }
            while (pos < src.length) {
                list += parseValue()
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated JSON array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return ImmichJsonArray(list)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON array")
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated JSON escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Invalid \\u escape")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid JSON escape \\$esc")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseLiteral(literal: String, value: String): ImmichJsonPrimitive {
            expectLiteral(literal)
            return ImmichJsonPrimitive(value, isString = false)
        }

        private fun expectLiteral(literal: String) {
            if (!src.startsWith(literal, startIndex = pos)) {
                throw IllegalArgumentException("Expected '$literal' at $pos")
            }
            pos += literal.length
        }

        private fun parseNumber(): ImmichJsonPrimitive {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            if (pos < src.length && src[pos] == '.') {
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            return ImmichJsonPrimitive(src.substring(start, pos), isString = false)
        }
    }
}
