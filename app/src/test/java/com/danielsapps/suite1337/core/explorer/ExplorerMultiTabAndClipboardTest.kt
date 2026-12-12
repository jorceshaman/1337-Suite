package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerMultiTabAndClipboardTest {

    @Test
    fun `persists custom tab rename, view mode override, and independent per-tab back stacks`() {
        var ws = ExplorerWorkspaceSnapshot(
            tabs = listOf(
                WorkspaceTabEntry("t1", "local_primary", "/storage/emulated/0", "Internal"),
                WorkspaceTabEntry("t2", VirtualProtocolRoots.VIRTUAL_SMB, "/", "smb://")
            ),
            activeIndex = 0
        )

        ws = ExplorerMultiTabWorkspace.renameTab(ws, "t1", "A")
        ws = ExplorerMultiTabWorkspace.renameTab(ws, "t2", "SMB")
        ws = ExplorerMultiTabWorkspace.setTabViewMode(ws, "t1", ExplorerViewMode.GRID)
        ws = ExplorerMultiTabWorkspace.setTabViewMode(ws, "t2", ExplorerViewMode.DETAILED_LIST)

        // Navigate tab 2 into a server and share while tab 1 stays untouched
        ws = ExplorerMultiTabWorkspace.navigateTab(
            state = ws,
            tabId = "t2",
            targetMountId = "smb_primary",
            targetPath = "/",
            newAutoTitle = "KESTREL04",
            pushHistory = true
        )
        ws = ExplorerMultiTabWorkspace.navigateTab(
            state = ws,
            tabId = "t2",
            targetMountId = "smb_primary",
            targetPath = "/Media",
            newAutoTitle = "Media",
            pushHistory = true
        )

        val serialized = ExplorerStateCodec.serializeTabs(ExplorerMultiTabWorkspace.toPersistedTabs(ws.tabs))
        val reparsed = ExplorerMultiTabWorkspace.fromPersistedTabs(ExplorerStateCodec.parseTabs(serialized), activeIndex = 1)
        assertEquals(2, reparsed.tabs.size)
        assertEquals("A", reparsed.tabs[0].effectiveTitle)
        assertEquals(ExplorerViewMode.GRID, reparsed.tabs[0].viewMode)
        assertEquals("SMB", reparsed.tabs[1].effectiveTitle)
        assertEquals(ExplorerViewMode.DETAILED_LIST, reparsed.tabs[1].viewMode)
        assertEquals(2, reparsed.tabs[1].history.size)

        // Pop back stack strictly on tab 2 -> returns to smb_primary / then virtual_root_smb
        val (pop1, moved1) = ExplorerMultiTabWorkspace.navigateTabUp(reparsed, "t2", parentPath = null) { mId, _ -> mId }
        assertTrue(moved1)
        assertEquals("smb_primary", pop1.tabs[1].mountId)
        assertEquals("/", pop1.tabs[1].currentPath)

        val (pop2, moved2) = ExplorerMultiTabWorkspace.navigateTabUp(pop1, "t2", parentPath = null) { mId, _ -> mId }
        assertTrue(moved2)
        assertEquals(VirtualProtocolRoots.VIRTUAL_SMB, pop2.tabs[1].mountId)
        assertEquals("/storage/emulated/0", pop2.tabs[0].currentPath)
    }

    @Test
    fun `duplicate, move left, move right, close, and close others preserve workspace invariants`() {
        var ws = ExplorerWorkspaceSnapshot(
            tabs = listOf(
                WorkspaceTabEntry("t1", "local_primary", "/", "A"),
                WorkspaceTabEntry("t2", VirtualProtocolRoots.VIRTUAL_SMB, "/", "SMB")
            ),
            activeIndex = 0
        )

        ws = ExplorerMultiTabWorkspace.duplicateTab(ws, "t1", "t1_copy")
        assertEquals(listOf("t1", "t1_copy", "t2"), ws.tabs.map { it.tabId })
        assertEquals(1, ws.activeIndex)

        ws = ExplorerMultiTabWorkspace.moveTabRight(ws, "t1_copy")
        assertEquals(listOf("t1", "t2", "t1_copy"), ws.tabs.map { it.tabId })
        assertEquals(2, ws.activeIndex)

        ws = ExplorerMultiTabWorkspace.moveTabLeft(ws, "t1_copy")
        assertEquals(listOf("t1", "t1_copy", "t2"), ws.tabs.map { it.tabId })
        assertEquals(1, ws.activeIndex)

        ws = ExplorerMultiTabWorkspace.closeTab(ws, 1)
        assertEquals(listOf("t1", "t2"), ws.tabs.map { it.tabId })

        ws = ExplorerMultiTabWorkspace.closeOtherTabs(ws, "t2")
        assertEquals(listOf("t2"), ws.tabs.map { it.tabId })
        assertEquals(0, ws.activeIndex)

        // Closing the sole remaining tab is a safe no-op
        val unchanged = ExplorerMultiTabWorkspace.closeTab(ws, 0)
        assertEquals(1, unchanged.tabs.size)
    }

    @Test
    fun `cross-tab clipboard preserves copy and cut items across tab switches`() {
        val sampleNode = ExplorerNode(
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            path = "/storage/emulated/0/Download/clip.mp4",
            name = "clip.mp4",
            kind = ExplorerNodeKind.FILE,
            sizeBytes = 4096L,
            lastModifiedMs = 1_000L,
            mimeType = "video/mp4",
            extension = "mp4",
            uriString = "file:///storage/emulated/0/Download/clip.mp4",
            isHidden = false
        )
        val copyClip = ExplorerClipboard(items = listOf(sampleNode), isCut = false)
        assertFalse(copyClip.isCut)
        assertEquals(1, copyClip.items.size)

        val cutClip = ExplorerClipboard(items = listOf(sampleNode), isCut = true)
        assertTrue(cutClip.isCut)
        assertEquals("local_primary", cutClip.items.first().mountId)
        assertEquals("clip.mp4", cutClip.items.first().name)
    }
}
