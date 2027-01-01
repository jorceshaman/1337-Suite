package com.danielsapps.suite1337.core.explorer.texteditor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotepadTextTransformsAndLexerTest {

    @Test
    fun `natural integer vs lexicographical vs decimal vs length line sorting`() {
        val raw = "file10.txt\nfile2.txt\nfile1.txt"
        assertEquals(
            "file1.txt\nfile10.txt\nfile2.txt",
            NotepadTextTransforms.sortLines(raw, LineSortMode.LEXICOGRAPHICAL)
        )
        assertEquals(
            "file1.txt\nfile2.txt\nfile10.txt",
            NotepadTextTransforms.sortLines(raw, LineSortMode.NATURAL_INTEGER)
        )
        assertEquals(
            "file1.txt\nfile2.txt\nfile10.txt",
            NotepadTextTransforms.sortLines(raw, LineSortMode.LINE_LENGTH)
        )
        assertEquals(
            "1.5\n2.1\n10.0",
            NotepadTextTransforms.sortLines("10.0\n1.5\n2.1", LineSortMode.DECIMAL_NUMERIC)
        )
    }

    @Test
    fun `duplicate empty blank indent trim and comment transforms`() {
        assertEquals("a\nb\nc", NotepadTextTransforms.removeDuplicateLines("a\nb\na\nc\nb", consecutiveOnly = false))
        assertEquals("a\nb\na", NotepadTextTransforms.removeDuplicateLines("a\na\nb\nb\na", consecutiveOnly = true))
        assertEquals("a\n   \nb", NotepadTextTransforms.removeEmptyLines("a\n\n   \nb", includeBlankChars = false))
        assertEquals("a\nb", NotepadTextTransforms.removeEmptyLines("a\n\n   \nb", includeBlankChars = true))
        assertEquals("  x\n  y", NotepadTextTransforms.tabsToSpaces("\tx\n\ty", tabWidth = 2))
        assertEquals("\tx\n\ty", NotepadTextTransforms.spacesToTabs("    x\n    y", tabWidth = 4, leadingOnly = true))
        assertEquals("// val x = 1", NotepadTextTransforms.toggleLineComment("val x = 1", NotepadLanguage.KOTLIN))
        assertEquals("val x = 1", NotepadTextTransforms.toggleLineComment("// val x = 1", NotepadLanguage.KOTLIN))
    }

    @Test
    fun `all nine case conversions behave deterministically`() {
        val sample = "hello world_test"
        assertEquals("HELLO WORLD_TEST", NotepadTextTransforms.convertCase(sample, NotepadCaseMode.UPPERCASE))
        assertEquals("hello world_test", NotepadTextTransforms.convertCase("HeLLo WoRLD_TEST", NotepadCaseMode.LOWERCASE))
        assertEquals("Hello World_Test", NotepadTextTransforms.convertCase(sample, NotepadCaseMode.PROPER_CASE))
        assertEquals("Hello. World.", NotepadTextTransforms.convertCase("hELLO. wORLD.", NotepadCaseMode.SENTENCE_CASE))
        assertEquals("helloWorldTest", NotepadTextTransforms.convertCase(sample, NotepadCaseMode.CAMEL_CASE))
        assertEquals("HelloWorldTest", NotepadTextTransforms.convertCase(sample, NotepadCaseMode.PASCAL_CASE))
        assertEquals("hello_world_test", NotepadTextTransforms.convertCase("helloWorldTest", NotepadCaseMode.SNAKE_CASE))
        assertEquals("hello-world-test", NotepadTextTransforms.convertCase("helloWorldTest", NotepadCaseMode.KEBAB_CASE))
        assertEquals("hELLO wORLD", NotepadTextTransforms.convertCase("Hello World", NotepadCaseMode.INVERT_CASE))
    }

    @Test
    fun `json pretty minify sort keys tree jsonpath xml balance sql codec and hashes`() {
        val rawJson = """{"b":2,"a":{"z":1,"c":[10,20]}}"""
        val pretty = NotepadTextTransforms.prettyPrintJson(rawJson, 2).getOrThrow()
        assertTrue(pretty.contains("\n  \"b\": 2"))
        assertEquals(rawJson, NotepadTextTransforms.minifyJson(pretty).getOrThrow())
        val sorted = NotepadTextTransforms.sortJsonKeys(rawJson, 2).getOrThrow()
        assertTrue(sorted.indexOf("\"a\"") < sorted.indexOf("\"b\""))
        assertNotNull(NotepadTextTransforms.parseJsonTree(rawJson).getOrNull())
        assertEquals(listOf("20"), NotepadTextTransforms.queryJsonPath(rawJson, "$.a.c[1]").getOrThrow())

        assertTrue(NotepadTextTransforms.checkXmlTagBalance("<root><a>1</a><b/></root>").isBalanced)
        assertFalse(NotepadTextTransforms.checkXmlTagBalance("<root><a>1</b></root>").isBalanced)

        val sql = NotepadTextTransforms.formatSql("select id from users where id = 1 order by id")
        assertTrue(sql.startsWith("SELECT"))
        assertTrue(sql.contains("\nFROM users"))

        val src = "Hello <1337>&\"Suite\"!"
        assertEquals(src, NotepadTextTransforms.decodeBase64(NotepadTextTransforms.encodeBase64(src)).getOrThrow())
        assertEquals(src, NotepadTextTransforms.decodeBase64(NotepadTextTransforms.encodeBase64(src, urlSafe = true), urlSafe = true).getOrThrow())
        assertEquals(src, NotepadTextTransforms.decodeUrlPercent(NotepadTextTransforms.encodeUrlPercent(src)).getOrThrow())
        assertEquals(src, NotepadTextTransforms.decodeHtmlEntities(NotepadTextTransforms.encodeHtmlEntities(src)))
        assertEquals(src, NotepadTextTransforms.hexToAscii(NotepadTextTransforms.asciiToHex(src)).getOrThrow())

        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            NotepadTextTransforms.computeHashHex("hello", "SHA-256")
        )
    }

    @Test
    fun `46 language lexer rainbow csv brace matching and code folding levels`() {
        assertTrue(NotepadLanguage.entries.size >= 40)
        assertEquals(NotepadLanguage.KOTLIN, NotepadLanguage.fromFileName("Main.kt"))
        assertEquals(NotepadLanguage.GCODE, NotepadLanguage.fromFileName("benchy.gcode"))
        assertEquals(NotepadLanguage.CSV, NotepadLanguage.fromFileName("data.csv"))
        assertEquals(NotepadLanguage.POWERSHELL, NotepadLanguage.fromFileName("build.ps1"))
        assertEquals(NotepadLanguage.DOCKERFILE, NotepadLanguage.fromFileName("Dockerfile"))

        val csvTokens = NotepadLexerAndFoldingEngine.tokenizeLine("a,\"b,c\",d", NotepadLanguage.CSV)
        assertEquals(3, csvTokens.size)
        assertEquals(SyntaxTokenKind.CSV_COL_0, csvTokens[0].kind)
        assertEquals(SyntaxTokenKind.CSV_COL_1, csvTokens[1].kind)
        assertEquals(SyntaxTokenKind.CSV_COL_2, csvTokens[2].kind)

        val code = "fun a() {\n    if (true) {\n        x()\n    }\n}"
        val buf = PieceTableTextBuffer.fromText(code)
        val pair = NotepadLexerAndFoldingEngine.findMatchingPair(buf, code.indexOf('{'), NotepadLanguage.KOTLIN)
        assertNotNull(pair)
        assertEquals(code.lastIndexOf('}'), pair!!.closeOffset)

        val regions = NotepadLexerAndFoldingEngine.computeFoldRegions(buf, NotepadLanguage.KOTLIN)
        assertEquals(2, regions.size)
        val foldedLvl2 = NotepadLexerAndFoldingEngine.foldLevel(regions, 2)
        val visMap = NotepadLexerAndFoldingEngine.computeVisibleLineMap(buf.lineCount, regions, foldedLvl2)
        assertEquals(3, visMap.size) // line 0, line 1 (folded header), line 4
    }
}
