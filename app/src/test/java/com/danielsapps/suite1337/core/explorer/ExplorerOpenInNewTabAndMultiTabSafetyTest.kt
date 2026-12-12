package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.explorer.ExplorerHeaderFormatters
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerOpenInNewTabAndMultiTabSafetyTest {

    @Test
    fun `resolveFromUriOrPath handles SMB and all remote schemes with spaces symbols and unicode`() {
        val cases = listOf(
            "smb://KESTREL04/Private/1337 Suite/Release APK" to "RELEASE APK",
            "smb://KESTREL04/Private/1337%20Suite/Release%20APK" to "RELEASE APK",
            "smb://[fe80::1]:445/Media/A&B #1 + [2026] Café 日本語" to "A&B #1 + [2026] CAFÉ 日本語",
            "sftp://mediauser@192.168.47.182/srv/1337 Suite/Docs?v=1&ok=2" to "DOCS?V=1&OK=2",
            "ftps://192.168.47.182/share/1337%20Suite/Release%20APK/" to "RELEASE APK",
            "webdav://192.168.47.182/remote.php/1337 Suite/Release APK" to "RELEASE APK",
            "cloud://gdrive_1/My Drive/1337 Suite/Release APK" to "RELEASE APK",
            "s3://bucket-alpha/1337 Suite/Release APK" to "RELEASE APK",
            "file:///storage/emulated/0/1337%20Suite/Release%20APK" to "RELEASE APK",
            "/storage/emulated/0/1337 Suite/Release APK" to "RELEASE APK",
            "\\\\KESTREL04\\Private\\1337 Suite\\Release APK" to "RELEASE APK"
        )
        for ((raw, expectedTitle) in cases) {
            val resolved = ExplorerFolderUriResolver.resolveFromUriOrPath(raw)
            assertEquals("Failed title for $raw", expectedTitle, resolved.defaultUppercaseTitle)
            assertFalse("Title must not keep %20 for $raw", resolved.defaultUppercaseTitle.contains("%20", ignoreCase = true))
            assertTrue("Canonical URI must be non-blank for $raw", resolved.canonicalUri.isNotBlank())
        }
    }

    @Test
    fun `resolveFromNode decodes percent-escaped SMB URI names once without corrupting literal symbols`() {
        val encodedNode = ExplorerEntry(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            path = "/Private/1337 Suite/Release APK",
            name = "Release%20APK",
            kind = ExplorerNodeKind.DIRECTORY,
            sizeBytes = 0L,
            lastModifiedMs = 1_700_000_000_000L,
            uriString = "smb://KESTREL04/Private/1337%20Suite/Release%20APK",
            isHidden = false
        )
        val resolvedEncoded = ExplorerFolderUriResolver.resolveFromNode(encodedNode)
        assertEquals("RELEASE APK", resolvedEncoded.defaultUppercaseTitle)

        val symbolNode = ExplorerEntry(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            path = "/Private/A+B&C #1 [v2]",
            name = "A+B&C #1 [v2]",
            kind = ExplorerNodeKind.DIRECTORY,
            sizeBytes = 0L,
            lastModifiedMs = 1_700_000_000_000L,
            uriString = "smb://KESTREL04/Private/A%2BB%26C%20%231%20%5Bv2%5D",
            isHidden = false
        )
        val resolvedSymbol = ExplorerFolderUriResolver.resolveFromNode(symbolNode)
        assertEquals("A+B&C #1 [V2]", resolvedSymbol.defaultUppercaseTitle)
    }

    @Test
    fun `ExplorerEntry buildChildUri safely encodes remote segments and keeps local paths readable`() {
        val smbChild = ExplorerEntry.buildChildUri(
            "smb://KESTREL04/Private/1337%20Suite",
            "Release APK & Notes+v2 #[1]"
        )
        assertTrue(smbChild.startsWith("smb://KESTREL04/Private/1337%20Suite/"))
        assertFalse(smbChild.substringAfterLast('/').contains(' '))
        assertTrue(smbChild.contains("%20"))
        assertTrue(smbChild.contains("%26"))
        assertTrue(smbChild.contains("%23"))
        assertTrue(smbChild.contains("%2B"))
        assertTrue(smbChild.contains("%5B"))

        val cloudChild = ExplorerEntry.buildChildUri(
            "cloud://acct/Root",
            "Release APK"
        )
        assertEquals("cloud://acct/Root/Release%20APK", cloudChild)

        val localChild = ExplorerEntry.buildChildUri(
            "file:///storage/emulated/0/1337 Suite",
            "Release APK"
        )
        assertEquals("file:///storage/emulated/0/1337 Suite/Release APK", localChild)
    }

    @Test
    fun `opening same folder in two tabs growing 1 to 3 to 4 to 5 and closing to 3 stays bounds-safe`() {
        val targetUri = "smb://KESTREL04/Private/1337 Suite/Release APK"
        val resolved = ExplorerFolderUriResolver.resolveFromUriOrPath(
            rawUriOrPath = targetUri,
            explicitMountId = "smb_kestrel04"
        )
        var ws = ExplorerWorkspaceSnapshot(
            tabs = listOf(
                WorkspaceTabEntry(
                    tabId = UUID.randomUUID().toString(),
                    mountId = "local_primary",
                    currentPath = "/storage/emulated/0",
                    autoTitle = "INTERNAL"
                )
            ),
            activeIndex = 0
        )

        // Grow 1 -> 3 -> 4 -> 5, opening the exact same folder twice in simultaneous tabs.
        repeat(4) { i ->
            ws = ExplorerMultiTabWorkspace.openTab(
                ws,
                WorkspaceTabEntry(
                    tabId = UUID.randomUUID().toString(),
                    mountId = resolved.mountId,
                    currentPath = resolved.normalizedPath,
                    autoTitle = resolved.defaultUppercaseTitle,
                    customTitle = if (i == 0) "RELEASE APK" else ""
                )
            )
            val safe = ExplorerHeaderFormatters.clampSelectedTabIndex(ws.activeIndex, ws.tabs.size)
            assertEquals(ws.tabs.lastIndex, safe)
            assertTrue(ExplorerHeaderFormatters.canReadTabIndicatorPosition(safe, ws.tabs.size))
        }
        assertEquals(5, ws.tabs.size)
        assertEquals(5, ws.tabs.map { it.tabId }.toSet().size)
        assertEquals(2, ws.tabs.count { it.tabId.isNotBlank() && it.mountId == resolved.mountId }.coerceAtMost(2))

        // Transient TabRow -> ScrollableTabRow transition: tabPositions still has 3 entries while activeIndex == 3.
        assertFalse(ExplorerHeaderFormatters.canReadTabIndicatorPosition(safeSelectedIndex = 3, tabPositionsSize = 3))
        assertEquals(0, ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex = 0, tabCount = 0))
        assertFalse(ExplorerHeaderFormatters.canReadTabIndicatorPosition(safeSelectedIndex = 0, tabPositionsSize = 0))
        assertEquals(2, ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex = 9, tabCount = 3))

        // Close 5 -> 4 -> 3 cleanly.
        ws = ExplorerMultiTabWorkspace.closeTab(ws, ws.activeIndex)
        assertEquals(4, ws.tabs.size)
        assertEquals(3, ExplorerHeaderFormatters.clampSelectedTabIndex(ws.activeIndex, ws.tabs.size))

        ws = ExplorerMultiTabWorkspace.closeTab(ws, ws.activeIndex)
        assertEquals(3, ws.tabs.size)
        assertEquals(2, ExplorerHeaderFormatters.clampSelectedTabIndex(ws.activeIndex, ws.tabs.size))
        assertTrue(ExplorerHeaderFormatters.canReadTabIndicatorPosition(ws.activeIndex, ws.tabs.size))
    }

    @Test
    fun `legacy duplicate tabIds are deduplicated and tab and backup v2 codecs round-trip cleanly`() {
        val dupTabs = listOf(
            PersistedExplorerTab("dup_id", "smb_kestrel04", "/Private/1337 Suite/Release APK", "Release%20APK", customTitle = "APK DROP", viewMode = "LIST"),
            PersistedExplorerTab("dup_id", "smb_kestrel04", "/Private/1337 Suite/Release APK", "smb://KESTREL04/Private/1337%20Suite/Release%20APK"),
            PersistedExplorerTab("", "local_primary", "/storage/emulated/0/1337 Suite", "1337 Suite", history = listOf("local_primary" to "/storage/emulated/0"))
        )
        val raw = ExplorerStateCodec.serializeTabs(dupTabs.mapIndexed { i, t -> if (i == 2) t.copy(tabId = "dup_id") else t })
        val parsed = ExplorerStateCodec.parseTabs(raw)
        assertEquals(3, parsed.size)
        assertEquals("Unique tabIds required after parseTabs", 3, parsed.map { it.tabId }.toSet().size)
        assertEquals("RELEASE APK", ExplorerHeaderFormatters.formatUppercaseTabTitle(parsed[0].title))
        assertEquals("APK DROP", parsed[0].customTitle)
        assertEquals("LIST", parsed[0].viewMode)
        assertEquals(listOf("local_primary" to "/storage/emulated/0"), parsed[2].history)

        // Direct workspace deduplication too.
        val ws = ExplorerMultiTabWorkspace.fromPersistedTabs(dupTabs, activeIndex = 99)
        assertEquals(3, ws.tabs.map { it.tabId }.toSet().size)
        assertEquals(2, ws.activeIndex)

        // .1337backup v2 round-trip includes persisted tabs and thumbnailsRootFolderPath.
        val customThumbsRoot = "/storage/emulated/0/1337 Suite/ThumbCache"
        val settings = AppSettings(
            explorerOpenTabsRaw = raw,
            explorerActiveTabIndex = 1,
            thumbnailsRootFolderPath = customThumbsRoot
        )
        val payload = SuiteBackupArchivePayload(
            exportedAtEpochMs = 1_760_000_000_000L,
            appSettings = settings
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(payload)
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)
        assertNotNull(decoded)
        assertEquals(2, decoded!!.schemaVersion)
        assertEquals(customThumbsRoot, decoded.appSettings.thumbnailsRootFolderPath)
        assertEquals(1, decoded.appSettings.explorerActiveTabIndex)
        val roundTrippedTabs = ExplorerStateCodec.parseTabs(decoded.appSettings.explorerOpenTabsRaw)
        assertEquals(3, roundTrippedTabs.size)
        assertNotEquals(roundTrippedTabs[0].tabId, roundTrippedTabs[1].tabId)
    }
}
