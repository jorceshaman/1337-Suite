package com.danielsapps.suite1337.core.remote.documents

/**
 * Compact pure-Kotlin RFC 8259 JSON parser (avoids `org.json` so JVM unit tests run natively
 * without Android framework stubbing).
 */
internal object MinimalJsonReader {

    fun parse(json: String): Any? {
        val parser = Cursor(json)
        parser.skipWhitespace()
        if (parser.isAtEnd()) return null
        return parser.readValue()
    }

    fun parseObject(json: String): Map<String, Any?>? = parse(json) as? Map<String, Any?>

    fun parseArray(json: String): List<Any?>? = parse(json) as? List<Any?>

    fun asObject(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    fun asArray(value: Any?): List<Any?> = (value as? List<Any?>).orEmpty()

    fun asString(value: Any?): String? = when (value) {
        null -> null
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> null
    }

    fun asInt(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    fun asLong(value: Any?): Long? = when (value) {
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }

    fun asBoolean(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is String -> value.trim().toBooleanStrictOrNull()
        else -> null
    }

    fun escapeJsonString(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private class Cursor(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (isAtEnd()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // skip '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!isAtEnd() && src[pos] == '}') {
                pos++
                return map
            }
            while (!isAtEnd()) {
                skipWhitespace()
                if (isAtEnd() || src[pos] != '"') {
                    throw IllegalArgumentException("Expected object key string at $pos")
                }
                val key = readString()
                skipWhitespace()
                if (isAtEnd() || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' after key at $pos")
                }
                pos++
                val value = readValue()
                map[key] = value
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unterminated JSON object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON object")
        }

        private fun readArray(): List<Any?> {
            pos++ // skip '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (!isAtEnd() && src[pos] == ']') {
                pos++
                return list
            }
            while (!isAtEnd()) {
                list.add(readValue())
                skipWhitespace()
                if (isAtEnd()) throw IllegalArgumentException("Unterminated JSON array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
            throw IllegalArgumentException("Unterminated JSON array")
        }

        private fun readString(): String {
            pos++ // skip '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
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
                            if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                            val hex = src.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun readLiteral(expected: String, value: Any?): Any? {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Invalid literal at $pos")
            }
            pos += expected.length
            return value
        }

        private fun readNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            if (token.isEmpty() || token == "-") {
                throw IllegalArgumentException("Invalid JSON number at $start")
            }
            return if (isFloat) {
                token.toDouble()
            } else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }
    }
}
