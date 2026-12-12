package com.danielsapps.suite1337.core.navigation

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.ui.explorer.ExplorerScrollNavKind
import com.danielsapps.suite1337.ui.explorer.ExplorerTabScrollMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerAndGalleryViewerReturnScrollTest {

    private fun buildLargeFolderEntries(count: Int): List<ExplorerEntry> {
        val mountId = "smb_kestrel04"
        val parentUri = "smb://KESTREL04/Photos/Trip"
        val parentPath = "/Photos/Trip"
        return List(count) { i ->
            ExplorerEntry(
                mountId = mountId,
                providerType = ExplorerProviderType.SMB,
                path = "$parentPath/IMG_%05d.JPG".format(i),
                name = "IMG_%05d.JPG".format(i),
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 1024L,
                lastModifiedMs = 1_700_000_000_000L + i,
                uriString = "$parentUri/IMG_%05d.JPG".format(i),
                isHidden = false
            )
        }
    }

    @Test
    fun `45k explorer folder restores exact scroll spot ignores SCROLL_TO_TOP handles swipe offset and delete clamp`() {
        val entries = buildLargeFolderEntries(45_000)
        val memory = ExplorerTabScrollMemory()
        val tabId = "tab_45k_test"
        val mountId = "smb_kestrel04"
        val folderPath = "/Photos/Trip"
        val folderKey = memory.canonicalFolderKey(mountId, folderPath)
        val visibleWindow = (18_419..18_432).map { "IMG_%05d.JPG".format(it) }

        // Forward nav emitted transition #2 (reset to top); opening viewer must mark it consumed.
        val fwdCmd = memory.saveSnapshotBeforeForwardNavigation(tabId, mountId, "/Photos", mountId, folderPath)
        memory.recordLiveViewport(
            tabId = tabId,
            canonicalFolderKey = folderKey,
            firstVisibleIndex = 18_420,
            scrollOffsetPx = 52,
            visibleEntryNames = visibleWindow,
            hasParentFolderRow = true
        )
        memory.recordViewerOpen(
            tabId = tabId,
            canonicalFolderKey = folderKey,
            openedEntryName = "IMG_18422.JPG",
            firstVisibleIndex = 18_420,
            scrollOffsetPx = 52,
            visibleEntryNames = visibleWindow,
            hasParentFolderRow = true
        )
        assertTrue(memory.isTransitionConsumed(tabId, fwdCmd.transitionId))
        assertTrue(memory.hasPendingViewerReturn(tabId, folderKey))

        // 1) Same item return -> exact (18_420, 52), unaffected by ExplorerBackScrollBehavior.SCROLL_TO_TOP.
        val samePos = memory.resolveAndConsumeViewerReturn(
            tabId = tabId,
            canonicalFolderKey = folderKey,
            entries = entries,
            hasParentFolderRow = true,
            lastViewedEntryName = "IMG_18422.JPG"
        )
        assertEquals(18_420 to 52, samePos)
        assertFalse(memory.hasPendingViewerReturn(tabId, folderKey))
        // Verify BACK_OR_UP emits a distinct navKind from VIEWER_RETURN (SCROLL_TO_TOP applies only to BACK_OR_UP).
        val backCmd = memory.prepareBackOrUpNavigation(tabId, mountId, folderPath)
        assertEquals(ExplorerScrollNavKind.BACK_OR_UP, backCmd.navKind)

        // 2) Single-file viewer (PDF/Text) return with no MediaViewer session.
        memory.recordViewerOpen(tabId, folderKey, "MANUAL.PDF", 18_420, 52, listOf("MANUAL.PDF") + visibleWindow, true)
        val pdfReturn = memory.resolveAndConsumeViewerReturn(tabId, folderKey, entries, hasParentFolderRow = true, lastViewedEntryName = null)
        assertEquals(18_420 to 52, pdfReturn)

        // 3) Off-screen swipe inside MediaViewerScreen -> jumps to targetIndex + 1 (parent '..' row offset).
        ExplorerMediaGalleryBridge.uriParserOverrideForTest = TestUriSupport::parse
        try {
            val session = ExplorerMediaGalleryBridge.createSession(
                sourceTabId = tabId,
                mountId = mountId,
                folderPath = folderPath,
                folderNodes = entries,
                tappedNode = entries[18_422],
                hasNomediaSentinel = false
            )!!
            memory.recordViewerOpen(tabId, folderKey, "IMG_18422.JPG", 18_420, 52, visibleWindow, true)
            ExplorerMediaGalleryBridge.recordPageSettled(session.sessionId, session.lazyMediaItems[32_000])
            ExplorerMediaGalleryBridge.recordViewerClosing(session.sessionId, session.lazyMediaItems[32_000])
            ExplorerMediaGalleryBridge.releaseSession(session.sessionId)
        } finally {
            ExplorerMediaGalleryBridge.uriParserOverrideForTest = null
        }

        val outcome = ExplorerMediaGalleryBridge.consumeReturnOutcome(tabId, mountId, folderPath)
        assertNotNull(outcome)
        assertEquals("IMG_32000.JPG", outcome!!.lastViewedEntryName)
        val jumped = memory.resolveAndConsumeViewerReturn(
            tabId = tabId,
            canonicalFolderKey = folderKey,
            entries = entries,
            hasParentFolderRow = true,
            lastViewedEntryName = outcome.lastViewedEntryName
        )
        assertEquals(32_001 to 0, jumped)

        // 4) In-viewer delete at tail clamps cleanly to surviving neighbor row (+1 parent row offset).
        val tailEntries = entries.take(100)
        memory.recordViewerOpen(tabId, folderKey, "IMG_00005.JPG", 5, 16, listOf("IMG_00005.JPG"), true)
        val clampedTail = memory.resolveAndConsumeViewerReturn(
            tabId = tabId,
            canonicalFolderKey = folderKey,
            entries = tailEntries,
            hasParentFolderRow = true,
            lastViewedEntryName = "IMG_00105.JPG",
            deletedEntryFormerIndex = 100
        )
        assertEquals(100 to 0, clampedTail) // lastEntryIndex (99) + parentRow (1) = 100
    }

    @Test
    fun `ViewerReturnScrollCoordinator handles gallery grids groupedByDay aliases deletes and transient empty lists`() {
        val coord = ViewerReturnScrollCoordinator()
        val items = List(1_000) { "media_$it" }
        val scope = "gallery:folder:camera"
        val alias = "gallery:search:all"

        coord.recordViewerOpen(
            scopeKey = scope,
            index = 420,
            offsetPx = 38,
            visibleItemIds = (420..431).map { "media_$it" },
            openedItemId = "media_422"
        )
        // Transient empty emission during ON_START/ON_RESUME must NEVER wipe saved position or pending return.
        coord.recordLiveScroll(scope, index = 0, offsetPx = 0, visibleItemIds = emptyList(), totalItemCount = 0)
        assertEquals(420 to 38, coord.peekInitialScroll(scope))
        assertTrue(coord.hasPendingViewerReturn(scope))

        // Same item close restores exact (420, 38).
        val exact = coord.resolveAndConsumeViewerReturn(scope, items)
        assertNotNull(exact)
        assertEquals(420, exact!!.index)
        assertEquals(38, exact.offsetPx)
        assertFalse(exact.jumpedToOffScreenItem)

        // Alias routing (e.g. Search / Places -> Folder scope) + groupedByDay header slot mapping.
        coord.recordViewerOpen(scope, 100, 12, (100..108).map { "media_$it" }, "media_102")
        coord.setActiveScopeAlias(alias, scope)
        coord.onViewerItemSettled(alias, "media_700")
        coord.onViewerClosing(alias, "media_700")
        val jumped = coord.resolveAndConsumeViewerReturn(
            scopeKey = scope,
            currentItemIds = items,
            maxGridSlotIndex = 1_050,
            itemIndexToGridSlot = { idx -> idx + (idx / 20) } // 1 day header per 20 items
        )
        assertNotNull(jumped)
        assertEquals(735, jumped!!.index) // 700 + 35 day headers
        assertEquals(0, jumped.offsetPx)
        assertTrue(jumped.jumpedToOffScreenItem)

        // Deleted item in viewer clamps to surviving neighbor slot.
        val shrunk = items.take(50)
        coord.recordViewerOpen("gallery:folders", 49, 20, listOf("media_49"), "media_49")
        coord.recordItemRemovedInViewer("gallery:folders", "media_55", formerIndexInList = 55)
        coord.onViewerClosing("gallery:folders", "media_55")
        val clamped = coord.resolveAndConsumeViewerReturn("gallery:folders", shrunk)
        assertNotNull(clamped)
        assertEquals(49, clamped!!.index)
        assertEquals(0, clamped.offsetPx)
    }
}
