package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.settings.AppSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotepadEncodingAndMacroEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `utf8 bom and windows-1252 reinterpret vs convert preserve byte fidelity`() {
        val win1252Euro = byteArrayOf(0x80.toByte(), 0x20, 0x63, 0x61, 0x66, 0xE9.toByte()) // "€ café"
        val buf = PieceTableTextBuffer.fromBytes(win1252Euro, forcedEncoding = NotepadEncoding.ISO_8859_1)
        assertFalse(buf.isDirty)
        assertTrue(buf.reinterpretEncoding(NotepadEncoding.WINDOWS_1252))
        assertFalse(buf.isDirty)
        assertEquals("€ café", buf.exportAllText())

        buf.convertEncoding(NotepadEncoding.UTF_8_BOM)
        assertTrue(buf.isDirty)
        val converted = NotepadEncodingEngine.convertToBytes(buf.exportAllText(), NotepadEncoding.UTF_8_BOM, NotepadLineEnding.LF)
        assertEquals(0xEF.toByte(), converted[0])
        assertEquals(0xBB.toByte(), converted[1])
        assertEquals(0xBF.toByte(), converted[2])
        assertEquals("€ café", String(converted, 3, converted.size - 3, Charsets.UTF_8))

        val crlf = NotepadEncodingEngine.convertToBytes("a\nb\rc", NotepadEncoding.UTF_8, NotepadLineEnding.CRLF)
        assertArrayEquals("a\r\nb\r\nc".toByteArray(Charsets.UTF_8), crlf)
    }

    @Test
    fun `macro recorder playback until EOF terminates deterministically and stall guard works`() {
        val recorder = NotepadMacroRecorder()
        recorder.start()
        recorder.record(NotepadMacroStep(NotepadMacroStepType.MOVE_CARET, modeArg = CaretMoveDirection.LINE_START.name))
        recorder.record(NotepadMacroStep(NotepadMacroStepType.INSERT_TEXT, textArg = "!"))
        recorder.record(NotepadMacroStep(NotepadMacroStepType.MOVE_CARET, modeArg = CaretMoveDirection.DOWN.name))
        val steps = recorder.stop()

        val buf = PieceTableTextBuffer.fromText("aa\nbb\ncc")
        var caret = 0
        val target = object : NotepadMacroTarget {
            override val caretOffset: Int get() = caret
            override val bufferLength: Int get() = buf.charLength
            override val mutationGeneration: Long get() = buf.mutationGeneration
            override fun executeStep(step: NotepadMacroStep): Boolean {
                val before = caret
                when (step.type) {
                    NotepadMacroStepType.INSERT_TEXT -> {
                        buf.insert(caret, step.textArg)
                        caret += step.textArg.length
                    }
                    NotepadMacroStepType.MOVE_CARET -> {
                        val direction = CaretMoveDirection.valueOf(step.modeArg)
                        caret = NotepadMultiCursorAndColumnEngine.moveCarets(
                            buf, listOf(NotepadCaret(caret, caret)), direction, false
                        ).first().head
                    }
                    else -> Unit
                }
                return caret != before
            }
        }
        val summary = NotepadMacroPlayer.playUntilEndOfFile(target, steps)
        assertTrue(summary.stoppedAtEof)
        assertFalse(summary.stoppedByStallGuard)
        assertEquals(3, summary.iterationsRun)
        assertEquals("!aa\n!bb\n!cc", buf.exportAllText())

        // Stall guard stops cleanly on a no-op macro
        val noopSummary = NotepadMacroPlayer.playUntilEndOfFile(
            object : NotepadMacroTarget {
                override val caretOffset: Int = 0
                override val bufferLength: Int = 10
                override val mutationGeneration: Long = 1L
                override fun executeStep(step: NotepadMacroStep): Boolean = false
            },
            listOf(NotepadMacroStep(NotepadMacroStepType.FIND_NEXT, textArg = "missing"))
        )
        assertTrue(noopSummary.stoppedByStallGuard)
        assertEquals(1, noopSummary.iterationsRun)
    }

    @Test
    fun `saved macros and editor prefs round-trip in SuiteBackup v2 JSON codec`() {
        val m1 = SavedNotepadMacro("id1", "Tag Line", listOf(NotepadMacroStep(NotepadMacroStepType.INSERT_TEXT, textArg = "# ")))
        val m2 = SavedNotepadMacro("id2", "Join", listOf(NotepadMacroStep(NotepadMacroStepType.LINE_TRANSFORM, modeArg = "JOIN")))
        val mergedJson = NotepadMacroCodec.mergeJson(NotepadMacroCodec.encodeList(listOf(m1)), NotepadMacroCodec.encodeList(listOf(m2)))
        assertEquals(2, NotepadMacroCodec.decodeList(mergedJson).size)

        val payload = SuiteBackupArchivePayload(
            exportedAtEpochMs = 1_700_000_000_000L,
            appSettings = AppSettings(
                notepadSavedMacrosJson = mergedJson,
                notepadAutoTrimTrailingWhitespaceOnSave = true,
                notepadTabWidth = 8
            )
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(payload)
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)!!
        assertTrue(decoded.appSettings.notepadAutoTrimTrailingWhitespaceOnSave)
        assertEquals(8, decoded.appSettings.notepadTabWidth)
        assertEquals(2, NotepadMacroCodec.decodeList(decoded.appSettings.notepadSavedMacrosJson).size)
    }

    @Test
    fun `session manager handles hot exit scratchpads external change and privacy eviction`() = runBlocking {
        val dir = tempFolder.newFolder("notepad_sessions")
        val mgr = NotepadSessionManager(dir)
        val scratch = mgr.createScratchpad()
        assertEquals("new 1", scratch.title)
        mgr.saveHotExitDraft(scratch.tabId, "unsaved notes", isDirty = true)

        val (privTab, _) = mgr.openOrFocusFile("cryptomator:v1", "/secret.txt", null, "secret.txt")
        assertTrue(privTab.isCryptomatorVault)
        mgr.putLiveBuffer(privTab.tabId, PieceTableTextBuffer.fromText("vault-secret"))
        mgr.saveHotExitDraft(privTab.tabId, "vault-secret", isDirty = true)
        assertEquals(ExternalDiskChange.MODIFIED, mgr.checkExternalFileChange(scratch.copy(isScratchpad = false, diskLastModifiedMs = 100L, diskSizeBytes = 10L), true, 200L, 10L))

        mgr.evictPrivateTabsFromRam()
        assertTrue(mgr.workspace.value.tabs.none { it.isCryptomatorVault })
        assertTrue(mgr.getLiveBuffer(privTab.tabId) == null)

        val restored = NotepadSessionManager(dir)
        val ws = restored.loadPersistedWorkspace(isPrivacyUnlocked = false)
        assertEquals(1, ws.tabs.size)
        assertEquals("unsaved notes", restored.loadHotExitDraft(ws.tabs[0]))
    }
}
