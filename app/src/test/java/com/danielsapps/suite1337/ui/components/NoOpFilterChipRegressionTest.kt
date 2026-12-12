package com.danielsapps.suite1337.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A `FilterChip(onClick = {})` is announced by TalkBack as a toggleable button ("double-tap to toggle") even though
 * tapping does nothing. Read-only status badges must use [StatusBadgeChip] instead.
 */
class NoOpFilterChipRegressionTest {

    private fun uiSourceRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/danielsapps/suite1337/ui"),
            File("app/src/main/java/com/danielsapps/suite1337/ui")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("UI source root not found from ${File(".").absolutePath}")
    }

    @Test
    fun `no FilterChip or AssistChip in ui is wired to an empty onClick`() {
        val chip = Regex("""(?:FilterChip|ElevatedFilterChip|InputChip)\(""")
        val noOp = Regex("""onClick\s*=\s*\{\s*\}""")
        val offenders = mutableListOf<String>()

        uiSourceRoot().walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            for (match in chip.findAll(text)) {
                // Inspect only this call's own argument list (up to its balanced closing paren).
                var depth = 1
                var i = match.range.last + 1
                while (i < text.length && depth > 0) {
                    when (text[i]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    i++
                }
                val call = text.substring(match.range.first, i)
                if (noOp.containsMatchIn(call)) {
                    val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                    offenders += "${file.name}:$line"
                }
            }
        }
        assertTrue("No-op clickable chips found (use StatusBadgeChip): $offenders", offenders.isEmpty())
    }

    @Test
    fun `StatusBadgeChip is the non-interactive path and exposes a 32dp minimum height`() {
        val src = File(uiSourceRoot(), "components/StatusBadgeChip.kt").readText()
        assertTrue("must be built on the non-clickable StatusChip", src.contains("StatusChip("))
        assertTrue("must not register a click or toggle", !src.contains("clickable") && !src.contains("onClick"))
        assertTrue("must keep a 32dp minimum height", src.contains("heightIn(min = 32.dp)"))
        assertTrue("must never clip", !src.contains("TextOverflow.Clip"))
    }
}
