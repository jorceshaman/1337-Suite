package com.danielsapps.suite1337.core.explorer.texteditor

import org.junit.Assert.assertEquals
import org.junit.Test

class NotepadMultiCursorAndColumnEngineTest {

    @Test
    fun `multi-caret simultaneous insert backspace and delete shift offsets accurately`() {
        val buf = PieceTableTextBuffer.fromText("foo\nbar\nbaz")
        val carets = listOf(NotepadCaret(0, 0), NotepadCaret(4, 4), NotepadCaret(8, 8))
        val afterInsert = NotepadMultiCursorAndColumnEngine.insertAtCarets(buf, carets, "> ")
        assertEquals("> foo\n> bar\n> baz", buf.exportAllText())
        assertEquals(listOf(2, 8, 14), afterInsert.map { it.head })

        val afterBs = NotepadMultiCursorAndColumnEngine.backspaceAtCarets(buf, afterInsert)
        assertEquals(">foo\n>bar\n>baz", buf.exportAllText())
        assertEquals(listOf(1, 6, 11), afterBs.map { it.head })

        NotepadMultiCursorAndColumnEngine.deleteForwardAtCarets(buf, afterBs)
        assertEquals(">oo\n>ar\n>az", buf.exportAllText())
    }

    @Test
    fun `selectNextOccurrence and per-caret multi-line paste work cleanly`() {
        val buf = PieceTableTextBuffer.fromText("x = a; y = a; z = a;")
        var carets = listOf(NotepadCaret(4, 5)) // first 'a'
        carets = NotepadMultiCursorAndColumnEngine.selectNextOccurrence(buf, carets)
        assertEquals(2, carets.size)
        carets = NotepadMultiCursorAndColumnEngine.selectNextOccurrence(buf, carets)
        assertEquals(3, carets.size)
        NotepadMultiCursorAndColumnEngine.insertAtCarets(buf, carets, "1\n2\n3")
        assertEquals("x = 1; y = 2; z = 3;", buf.exportAllText())
    }

    @Test
    fun `rectangular column block extract cut and column-wise paste with virtual-space pad`() {
        val buf = PieceTableTextBuffer.fromText("ab12cd\nef34gh\ni")
        val block = ColumnBlockSelection(0, 1, 2, 4)
        assertEquals("12\n34", NotepadMultiCursorAndColumnEngine.extractColumnBlock(buf, block))
        val cut = NotepadMultiCursorAndColumnEngine.cutColumnBlock(buf, block)
        assertEquals("12\n34", cut)
        assertEquals("abcd\nefgh\ni", buf.exportAllText())

        NotepadMultiCursorAndColumnEngine.pasteColumnWise(buf, ColumnBlockSelection(0, 2, 4, 4), "X\nY\nZ")
        assertEquals("abcdX\nefghY\ni   Z", buf.exportAllText())
    }

    @Test
    fun `column editor inserts padded hex decimal octal binary sequences and repeat counts`() {
        val bufHex = PieceTableTextBuffer.fromText("a\nb\nc\nd")
        val rows = NotepadMultiCursorAndColumnEngine.applyColumnEditor(
            buffer = bufHex,
            block = ColumnBlockSelection(0, 3, 1, 1),
            spec = ColumnEditorSpec.NumberSequence(
                initialNumber = 10L,
                increaseBy = 5L,
                repeatCount = 1,
                leadingZeros = true,
                format = ColumnNumberFormat.HEX_UPPER
            )
        )
        assertEquals(4, rows)
        assertEquals("a0A\nb0F\nc14\nd19", bufHex.exportAllText())

        val bufDec = PieceTableTextBuffer.fromText("r\nr\nr\nr")
        NotepadMultiCursorAndColumnEngine.applyColumnEditor(
            buffer = bufDec,
            block = ColumnBlockSelection(0, 3, 0, 0),
            spec = ColumnEditorSpec.NumberSequence(
                initialNumber = 1L,
                increaseBy = 1L,
                repeatCount = 2,
                leadingZeros = true,
                format = ColumnNumberFormat.DECIMAL
            )
        )
        assertEquals("1r\n1r\n2r\n2r", bufDec.exportAllText())

        assertEquals(
            listOf("10", "11"),
            NotepadMultiCursorAndColumnEngine.formatSequenceValues(
                ColumnEditorSpec.NumberSequence(2L, 1L, format = ColumnNumberFormat.BINARY),
                rowCount = 2
            )
        )
        assertEquals(
            listOf("10", "11"),
            NotepadMultiCursorAndColumnEngine.formatSequenceValues(
                ColumnEditorSpec.NumberSequence(8L, 1L, format = ColumnNumberFormat.OCTAL),
                rowCount = 2
            )
        )
    }
}
