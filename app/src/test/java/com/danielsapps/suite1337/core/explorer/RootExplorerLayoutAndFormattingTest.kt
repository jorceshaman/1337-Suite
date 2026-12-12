package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.PARENT_FOLDER_ROW_KEY
import com.danielsapps.suite1337.core.remote.smb.resolveMountedViewportSnapshot
import com.danielsapps.suite1337.ui.explorer.ExplorerHeaderFormatters
import com.danielsapps.suite1337.ui.explorer.RootExplorerRowFormatters
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootExplorerLayoutAndFormattingTest {

    @Test
    fun `start ellipsized path keeps trailing active folder visible`() {
        val full = "KESTREL04/Private/1337 Suite/Release APK"
        val shortened = ExplorerHeaderFormatters.ellipsizeStartPath(full, maxChars = 32)
        assertEquals(32, shortened.length)
        assertTrue(shortened.startsWith("..."))
        assertTrue(shortened.endsWith("Private/1337 Suite/Release APK".takeLast(29)))

        // Short paths remain unchanged
        val local = "/storage/emulated/0/Download"
        assertEquals(local, ExplorerHeaderFormatters.ellipsizeStartPath(local, maxChars = 40))

        // Tiny limit falls back safely
        assertEquals("APK", ExplorerHeaderFormatters.ellipsizeStartPath(full, maxChars = 3))
    }

    @Test
    fun `formatActiveDisplayPath formats local, root, virtual, and remote hosts cleanly`() {
        val localMount = ExplorerMount("local_primary", "Internal Storage", "", ExplorerProviderType.LOCAL_DIRECT, "/storage/emulated/0")
        assertEquals(
            "/storage/emulated/0/Download",
            ExplorerHeaderFormatters.formatActiveDisplayPath("local_primary", "/storage/emulated/0/Download", localMount)
        )
        val rootMount = ExplorerMount("root_rootfs", "Root", "", ExplorerProviderType.ROOT, "/")
        assertEquals(
            "/",
            ExplorerHeaderFormatters.formatActiveDisplayPath("root_rootfs", "/", rootMount)
        )
        assertEquals(
            "smb://",
            ExplorerHeaderFormatters.formatActiveDisplayPath(VirtualProtocolRoots.VIRTUAL_SMB, "/", null)
        )
        val smbMount = ExplorerMount("smb_primary", "KESTREL04", "", ExplorerProviderType.SMB, "/")
        assertEquals(
            "KESTREL04/Private/1337 Suite/Release APK",
            ExplorerHeaderFormatters.formatActiveDisplayPath(
                mountId = "smb_primary",
                currentPath = "/Private/1337 Suite/Release APK",
                mount = smbMount,
                remoteHostOrDisplay = "smb://KESTREL04/"
            )
        )
        assertEquals(
            "192.168.47.182/media/apks",
            ExplorerHeaderFormatters.formatActiveDisplayPath(
                mountId = "smb_primary",
                currentPath = "/media/apks",
                mount = smbMount,
                remoteHostOrDisplay = "192.168.47.182"
            )
        )
    }

    @Test
    fun `storage readout formats used free rw and ro correctly`() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(
            "12.50 GB used, 48.25 GB free, r/w",
            ExplorerHeaderFormatters.formatStorageStatusReadout(
                usedBytes = (12.5 * gib).toLong(),
                freeBytes = (48.25 * gib).toLong(),
                isReadOnly = false,
                includeRwFlag = true
            )
        )
        assertEquals(
            "4.00 GB used, 0.50 GB free, r/o",
            ExplorerHeaderFormatters.formatStorageStatusReadout(
                usedBytes = 4L * gib,
                freeBytes = gib / 2L,
                isReadOnly = true,
                includeRwFlag = true
            )
        )
        assertEquals(
            "200.00 GB used, 800.00 GB free",
            ExplorerHeaderFormatters.formatStorageStatusReadout(
                usedBytes = 200L * gib,
                freeBytes = 800L * gib,
                isReadOnly = false,
                includeRwFlag = false
            )
        )
    }

    @Test
    fun `inline parent folder row presence and SmbThumbnailViewportQueue index alignment`() {
        assertFalse(
            RootExplorerRowFormatters.shouldShowParentFolderRow(
                isVirtualRoot = true,
                isSearchResultView = false,
                currentPath = "/Private",
                mountRootPath = "/",
                historySize = 1
            )
        )
        assertFalse(
            RootExplorerRowFormatters.shouldShowParentFolderRow(
                isVirtualRoot = false,
                isSearchResultView = true,
                currentPath = "/storage/emulated/0/Download",
                mountRootPath = "/storage/emulated/0",
                historySize = 1
            )
        )
        assertFalse(
            RootExplorerRowFormatters.shouldShowParentFolderRow(
                isVirtualRoot = false,
                isSearchResultView = false,
                currentPath = "/storage/emulated/0",
                mountRootPath = "/storage/emulated/0",
                historySize = 0
            )
        )
        assertTrue(
            RootExplorerRowFormatters.shouldShowParentFolderRow(
                isVirtualRoot = false,
                isSearchResultView = false,
                currentPath = "/storage/emulated/0/Download",
                mountRootPath = "/storage/emulated/0",
                historySize = 0
            )
        )
        assertTrue(
            RootExplorerRowFormatters.shouldShowParentFolderRow(
                isVirtualRoot = false,
                isSearchResultView = false,
                currentPath = "/",
                mountRootPath = "/",
                historySize = 1
            )
        )

        val entries = (0..11).map { idx ->
            ExplorerNode(
                mountId = "smb_kestrel",
                providerType = ExplorerProviderType.SMB,
                path = "/Pics/img_$idx.jpg",
                name = "img_$idx.jpg",
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 2048L,
                lastModifiedMs = 1_700_000_000_000L,
                mimeType = "image/jpeg",
                extension = "jpg",
                uriString = "smb://KESTREL04/Pics/img_$idx.jpg",
                isHidden = false
            )
        }
        // Simulate LazyColumn with synthetic `..` row at index 0 using non-String keys
        val snapFallback = resolveMountedViewportSnapshot(
            visibleKeysAndIndices = listOf(
                PARENT_FOLDER_ROW_KEY to 0,
                0 to 1,
                1 to 2,
                2 to 3
            ),
            displayedNodes = entries,
            folderEntries = entries,
            generation = 7L,
            leadingHeaderCount = 1
        )
        assertEquals(7L, snapFallback.generation)
        assertEquals(0..2, snapFallback.visibleRange)
        assertEquals(setOf("/Pics/img_0.jpg", "/Pics/img_1.jpg", "/Pics/img_2.jpg"), snapFallback.visiblePaths)
    }

    @Test
    fun `timestamp size and posix rwx formatting match Root Explorer format including special bits`() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2026-01-15 09:05:07 UTC = 1768467907000L
        val epochMs = 1_768_467_907_000L
        assertEquals("15 Jan 26 09:05:07", RootExplorerRowFormatters.formatTimestamp(epochMs, Locale.US, utc))

        val fileBytes = (254.83 * 1024.0 * 1024.0).toLong()
        assertEquals("254.83MB", RootExplorerRowFormatters.formatCompactSize(fileBytes))

        // SetGID directory mode: 02770 -> rwxrws---
        assertEquals(
            "rwxrws---",
            RootExplorerRowFormatters.formatNineCharPosix(0b010_111_111_000, null, ExplorerProviderType.LOCAL_DIRECT)
        )
        // SetUID + Sticky without other-exec: 05754 -> rwsr-xr-T
        assertEquals(
            "rwsr-xr-T",
            RootExplorerRowFormatters.formatNineCharPosix(0b101_111_101_100, null, ExplorerProviderType.ROOT)
        )
        // SetUID + Sticky with other-exec: 05755 -> rwsr-xr-t
        assertEquals(
            "rwsr-xr-t",
            RootExplorerRowFormatters.formatNineCharPosix(0b101_111_101_101, null, ExplorerProviderType.ROOT)
        )
        // Sticky + exec: 01777 -> rwxrwxrwt
        assertEquals(
            "rwxrwxrwt",
            RootExplorerRowFormatters.formatNineCharPosix(0b001_111_111_111, null, ExplorerProviderType.SHIZUKU)
        )
        // Non-POSIX SMB/Cloud mounts omit rwx cleanly
        assertNull(
            RootExplorerRowFormatters.formatNineCharPosix(0b111_111_000, "rwxrwx---", ExplorerProviderType.SMB)
        )
        assertNull(
            RootExplorerRowFormatters.formatNineCharPosix(0b111_111_000, "rwxrwx---", ExplorerProviderType.GOOGLE_DRIVE)
        )

        val folderLine = RootExplorerRowFormatters.formatRowMetadataLine(
            isDirectory = true,
            lastModifiedMs = epochMs,
            sizeBytes = 0L,
            modeOctal = 0b010_111_111_000,
            permissionsLabel = null,
            providerType = ExplorerProviderType.SFTP,
            locale = Locale.US,
            timeZone = utc
        )
        assertEquals("15 Jan 26 09:05:07   rwxrws---", folderLine)

        val fileLineLocal = RootExplorerRowFormatters.formatRowMetadataLine(
            isDirectory = false,
            lastModifiedMs = epochMs,
            sizeBytes = fileBytes,
            modeOctal = 0b111_111_000,
            permissionsLabel = null,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            locale = Locale.US,
            timeZone = utc
        )
        assertEquals("15 Jan 26 09:05:07  254.83MB  rwxrwx---", fileLineLocal)

        val fileLineSmb = RootExplorerRowFormatters.formatRowMetadataLine(
            isDirectory = false,
            lastModifiedMs = epochMs,
            sizeBytes = fileBytes,
            modeOctal = null,
            permissionsLabel = null,
            providerType = ExplorerProviderType.SMB,
            locale = Locale.US,
            timeZone = utc
        )
        assertEquals("15 Jan 26 09:05:07  254.83MB", fileLineSmb)
    }
}
