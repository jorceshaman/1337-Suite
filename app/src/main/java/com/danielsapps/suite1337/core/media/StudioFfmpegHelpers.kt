package com.danielsapps.suite1337.core.media

import java.util.Locale

internal object StudioFfmpegHelpers {
    fun buildAtempoChain(speed: Float): String {
        var remaining = speed.coerceIn(0.25f, 4.0f).toDouble()
        val filters = mutableListOf<String>()
        while (remaining > 2.0) {
            filters += "atempo=2.0"
            remaining /= 2.0
        }
        while (remaining < 0.5) {
            filters += "atempo=0.5"
            remaining /= 0.5
        }
        filters += String.format(Locale.US, "atempo=%.4f", remaining)
        return filters.joinToString(",")
    }

    fun formatSeconds(ms: Long): String =
        String.format(Locale.US, "%.3f", ms.coerceAtLeast(0L) / 1000.0)

    fun escapeFilterPath(path: String): String =
        path.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'")

    fun tokenizeCommandArguments(raw: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false

        for (ch in raw.trim()) {
            when {
                escaped -> {
                    current.append(ch)
                    escaped = false
                }
                ch == '\\' && !inSingle -> escaped = true
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                ch.isWhitespace() && !inSingle && !inDouble -> {
                    if (current.isNotEmpty()) {
                        result += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }
}
