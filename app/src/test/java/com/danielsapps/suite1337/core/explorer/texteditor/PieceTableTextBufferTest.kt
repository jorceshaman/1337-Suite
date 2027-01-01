package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PieceTableTextBufferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `multi-edit insert delete line-index lookup and undo-redo round-trip`() {
        val original = "alpha\nbeta\ngamma\ndelta"
        val buf = PieceTableTextBuffer.fromText(original)
        assertEquals(4, buf.lineCount)
        assertEquals("gamma", buf.getLine(2))
        assertEquals(LineCol(2, 2), buf.offsetToLineCol(buf.getLineStartOffset(2) + 2))

        // Mid-file insert
        val betaEnd = buf.getLineEndOffset(1)
        buf.insert(betaEnd, "-two\ninserted")
        assertTrue(buf.isDirty)
        assertEquals(5, buf.lineCount)
        assertEquals("beta-two", buf.getLine(1))
        assertEquals("inserted", buf.getLine(2))
        assertEquals("gamma", buf.getLine(3))

        // Mid-file delete across line break
        val delStart = buf.getLineEndOffset(1)
        buf.delete(delStart, 1 + "inserted".length)
        assertEquals(4, buf.lineCount)
        assertEquals("beta-two", buf.getLine(1))

        // Undo & Redo round-trip back to original
        assertTrue(buf.undo())
        assertEquals(5, buf.lineCount)
        assertEquals("inserted", buf.getLine(2))
        assertTrue(buf.undo())
        assertEquals(original, buf.exportAllText())
        assertFalse(buf.isDirty)

        assertTrue(buf.redo())
        assertTrue(buf.redo())
        assertTrue(buf.isDirty)
        assertEquals("alpha\nbeta-two\ngamma\ndelta", buf.exportAllText())
    }

    @Test
    fun `streaming output matches expected content across 5000 lines with CRLF and trim`() {
        val expectedLines = (0 until 5_000).map { "line_$it payload value   " }
        val buf = PieceTableTextBuffer.fromText(
            expectedLines.joinToString("\n"),
            encoding = NotepadEncoding.UTF_8,
            lineEnding = NotepadLineEnding.CRLF
        )
        buf.insert(buf.getLineEndOffset(2500), " [MID]")

        val out = ByteArrayOutputStream()
        buf.writeToOutputStream(out, trimTrailingWhitespace = true)
        val streamed = String(out.toByteArray(), Charsets.UTF_8)
        assertTrue(streamed.contains("line_2500 payload value    [MID]\r\n"))
        assertFalse(streamed.contains("line_10 payload value   \r\n"))
        assertTrue(streamed.contains("line_10 payload value\r\n"))
        assertEquals(5_000, streamed.split("\r\n").size)
    }

    @Test
    fun `atomic 1337part save writes cleanly on LocalDirectFileSystem`() = runBlocking {
        val root = tempFolder.newFolder("notepad_save")
        val target = File(root, "server_notes.txt")
        target.writeText("host=192.168.47.182\nnode=KESTREL04")
        val fs = LocalDirectFileSystem("local_test", "Test", root)

        val buf = PieceTableTextBuffer.openFromFileSystem(fs, target.absolutePath, tempFolder.newFolder("stage"))
        buf.insert(buf.charLength, "\nuser=mediauser")
        buf.saveAtomically(fs, target.absolutePath)

        assertFalse(buf.isDirty)
        assertEquals("host=192.168.47.182\nnode=KESTREL04\nuser=mediauser", target.readText())
        assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".1337part") })
        buf.close()
    }

    @Test
    fun `files exceeding read-only threshold open in chunked large-file read-only mode`() = runBlocking {
        val root = tempFolder.newFolder("large_ro")
        val target = File(root, "big.log")
        val content = (0 until 400).joinToString("\n") { "INFO entry $it from KESTREL04" }
        target.writeText(content)
        val fs = LocalDirectFileSystem("local_test", "Test", root)

        // Use a small custom threshold to verify > threshold behavior fast on JVM
        val buf = PieceTableTextBuffer.openFromFileSystem(
            fs = fs,
            path = target.absolutePath,
            stagingDir = tempFolder.newFolder("stage2"),
            largeFileThresholdBytes = 256L
        )
        assertTrue(buf.isChunkedLargeFileMode)
        assertTrue(buf.isLargeFileReadOnly)
        assertTrue(buf.getLine(0).contains("INFO entry 0"))

        buf.enableChunkedEditing()
        assertFalse(buf.isLargeFileReadOnly)
        buf.close()
    }
}
