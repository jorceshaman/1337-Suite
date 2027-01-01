package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotepadSearchAndFilesEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `extended escape parsing handles newline crlf tab nul hex and unicode`() {
        val parsed = NotepadSearchAndFilesEngine.parseExtendedEscapes("a\\r\\nb\\tc\\0\\x41\\u00E9\\\\")
        assertEquals("a\r\nb\tc\u0000Aé\\", parsed)
    }

    @Test
    fun `regex replace supports capture groups and Notepad case modifiers`() {
        val buf = PieceTableTextBuffer.fromText("item_alpha=10\nitem_beta=20")
        val opts = NotepadSearchOptions(
            query = "item_(\\w+)=(\\d+)",
            replace = "\\U$1\\E:\\u$1:$2",
            mode = NotepadSearchMode.REGEX,
            caseSensitive = true
        )
        val replaced = NotepadSearchAndFilesEngine.replaceAllMatches(buf, opts)
        assertEquals(2, replaced)
        assertEquals("ALPHA:Alpha:10\nBETA:Beta:20", buf.exportAllText())
    }

    @Test
    fun `extended replace joins multi-line text using backslash escapes`() {
        val buf = PieceTableTextBuffer.fromText("one\ntwo\nthree")
        val opts = NotepadSearchOptions(
            query = "\\n",
            replace = "\\t",
            mode = NotepadSearchMode.EXTENDED
        )
        val replaced = NotepadSearchAndFilesEngine.replaceAllMatches(buf, opts)
        assertEquals(2, replaced)
        assertEquals("one\ttwo\tthree", buf.exportAllText())
    }

    @Test
    fun `five-color style marks extract and clear independently`() {
        val buf = PieceTableTextBuffer.fromText("ERROR boot\nWARN disk\nERROR net")
        val store = NotepadStyleMarkStore()
        val (errCount, errLines) = store.markAll(buf, NotepadSearchOptions("ERROR"), slot = 1, bookmarkMatchedLines = true)
        val (warnCount, _) = store.markAll(buf, NotepadSearchOptions("WARN"), slot = 2, bookmarkMatchedLines = false)
        assertEquals(2, errCount)
        assertEquals(1, warnCount)
        assertEquals(setOf(0, 2), errLines)
        assertEquals("ERROR\nERROR", store.extractMarkedText(buf, slotFilter = 1))

        store.clearSlot(1)
        assertEquals("WARN", store.extractMarkedText(buf))
        store.clearAll()
        assertEquals("", store.extractMarkedText(buf))
    }

    @Test
    fun `bookmark operations support inverse copy cut remove marked and unmarked`() {
        val buf = PieceTableTextBuffer.fromText("L0\nL1\nL2\nL3")
        val marks = setOf(1, 3)
        assertEquals(setOf(0, 2), NotepadBookmarkOps.inverse(marks, buf.lineCount))
        assertEquals("L1\nL3", NotepadBookmarkOps.copyBookmarkedLines(buf, marks))

        val bufRemoveMarked = PieceTableTextBuffer.fromText("L0\nL1\nL2\nL3")
        NotepadBookmarkOps.removeBookmarkedLines(bufRemoveMarked, marks)
        assertEquals("L0\nL2", bufRemoveMarked.exportAllText())

        val bufRemoveUnmarked = PieceTableTextBuffer.fromText("L0\nL1\nL2\nL3")
        NotepadBookmarkOps.removeUnmarkedLines(bufRemoveUnmarked, marks)
        assertEquals("L1\nL3", bufRemoveUnmarked.exportAllText())

        val (cut, remaining) = NotepadBookmarkOps.cutBookmarkedLines(buf, marks)
        assertEquals("L1\nL3", cut)
        assertTrue(remaining.isEmpty())
        assertEquals("L0\nL2", buf.exportAllText())
    }

    @Test
    fun `find and replace in files obeys globs skips binaries and previews diff before write`() = runBlocking {
        val root = tempFolder.newFolder("fif_root")
        val ktFile = File(root, "App.kt").apply { writeText("val host = \"KESTREL04\"\n") }
        val minJs = File(root, "bundle.min.js").apply { writeText("var h='KESTREL04';") }
        val binFile = File(root, "blob.kt").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x4B, 0x45)) }

        val fs = LocalDirectFileSystem("local_fif", "FIF", root)
        val mask = NotepadSearchAndFilesEngine.parseGlobMasks("*.kt; *.js; !*.min.js")
        val opts = NotepadSearchOptions("KESTREL04", "192.168.47.182")
        val registry = UnifiedEditConversionRegistry()

        val hits = NotepadSearchAndFilesEngine.searchFolder(fs, root.absolutePath, "local_fif", opts, includeSubfolders = true, maskFilter = mask, registry = registry)
        assertEquals(1, hits.size)
        assertEquals(ktFile.name, hits[0].fileLabel)

        val previews = NotepadSearchAndFilesEngine.buildBatchReplacePreviews(fs, "local_fif", hits.mapNotNull { it.path }, opts)
        assertEquals(1, previews.size)
        assertTrue(previews[0].diffResult.hasChanges)
        // Original untouched prior to confirmation
        assertTrue(ktFile.readText().contains("KESTREL04"))

        val outcome = NotepadSearchAndFilesEngine.applyConfirmedBatchReplace(fs, previews, registry)
        assertEquals(1, outcome.filesUpdated)
        assertEquals(1, outcome.totalReplacements)
        assertEquals("val host = \"192.168.47.182\"\n", ktFile.readText())
        assertFalse(minJs.readText().contains("192.168.47.182"))
        assertEquals(4, binFile.readBytes().size)
    }
}
