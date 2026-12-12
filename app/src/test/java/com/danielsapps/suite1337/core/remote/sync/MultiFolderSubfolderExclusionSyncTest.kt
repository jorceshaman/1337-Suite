package com.danielsapps.suite1337.core.remote.sync

import androidx.compose.ui.state.ToggleableState
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import java.io.File
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM verification of multi-folder sync jobs and expandable tri-state subfolder exclusions:
 * (a) Indeterminate state + count badge + On restoration on re-check
 * (b) Syncing Download + Thumbnails + future subfolders while pruning excluded subtrees before descending
 * (c) Mirror & Two-Way deletion safety for pre-existing local & remote files inside excluded subfolders
 * (d) `LocalFolderObserver.shouldTriggerForPath` suppression inside excluded subfolders & transient files
 * (e) `.1337backup` v2 round-trip via `SuiteBackupJsonCodec`
 */
class MultiFolderSubfolderExclusionSyncTest : FolderSyncTestBase() {

    @Test
    fun `tri-state selection algebra sets Indeterminate with exclusion count and restores On`() {
        val download = "/storage/emulated/0/Download"
        val thumbs = "/storage/emulated/0/1337 Suite/Thumbnails"
        val tempIsos = "$download/TempISOs"
        val projBuild = "$download/Projects/build"

        var sel = SyncFolderSelectionState()
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, download)
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, thumbs)
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, tempIsos)
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, projBuild)

        val dlEval = SyncFolderSelectionAlgebra.evaluateNode(sel, download)
        assertEquals(ToggleableState.Indeterminate, dlEval.checkboxState)
        assertEquals(2, dlEval.excludedDescendantCount)

        val thumbsEval = SyncFolderSelectionAlgebra.evaluateNode(sel, thumbs)
        assertEquals(ToggleableState.On, thumbsEval.checkboxState)
        assertEquals(0, thumbsEval.excludedDescendantCount)

        val isoEval = SyncFolderSelectionAlgebra.evaluateNode(sel, tempIsos)
        assertEquals(ToggleableState.Off, isoEval.checkboxState)
        assertTrue(isoEval.isExcludedInsideCheckedRoot)

        // Dynamic future subfolder created under Download is automatically included (On)
        assertEquals(ToggleableState.On, SyncFolderSelectionAlgebra.evaluateNode(sel, "$download/2027_NewFolder").checkboxState)

        // Re-checking both excluded subfolders restores Download to On
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, tempIsos)
        sel = SyncFolderSelectionAlgebra.toggleFolderCheckbox(sel, projBuild)
        val restoredEval = SyncFolderSelectionAlgebra.evaluateNode(sel, download)
        assertEquals(ToggleableState.On, restoredEval.checkboxState)
        assertEquals(0, restoredEval.excludedDescendantCount)
    }

    @Test
    fun `multi-root sync prunes excluded subtrees and preserves excluded files during mirror and two-way runs`() = runBlocking {
        val downloadDir = File(tempFolder.root, "Download").apply { mkdirs() }
        val thumbsDir = File(tempFolder.root, "1337 Suite/Thumbnails").apply { mkdirs() }
        val remoteDir = File(tempFolder.root, "remote_dest").apply { mkdirs() }

        File(downloadDir, "Invoices/inv1.pdf").apply { parentFile?.mkdirs(); writeText("invoice-1") }
        File(downloadDir, "Projects/src/main.kt").apply { parentFile?.mkdirs(); writeText("fun main() {}") }
        File(downloadDir, "TempISOs/local_keep.iso").apply { parentFile?.mkdirs(); writeText("keep-local-iso") }
        File(downloadDir, "Projects/build/out.class").apply { parentFile?.mkdirs(); writeText("build-artifact") }
        File(thumbsDir, ".nomedia").writeBytes(ByteArray(0))
        File(thumbsDir, "SMB/KESTREL04/thumbs.1337db").apply { parentFile?.mkdirs(); writeText("db-pack") }

        // Pre-existing remote files inside excluded subtrees MUST survive Upload Mirror, Download Mirror, and Two-Way!
        File(remoteDir, "Download/TempISOs/remote_keep.iso").apply { parentFile?.mkdirs(); writeText("keep-remote-iso") }
        File(remoteDir, "Download/Projects/build/remote_keep.class").apply { parentFile?.mkdirs(); writeText("keep-remote-class") }

        val scannedDirs = Collections.synchronizedList(mutableListOf<String>())
        val dao = InMemoryFolderSyncDao()
        val provider = LocalStorageSyncProvider(remoteDir, "smb_kestrel04", "KESTREL04")
        val registry = SyncStorageProviderRegistry().apply { register(provider) }

        val engine = FolderSyncEngine(
            folderSyncDao = dao,
            providerRegistry = registry,
            localEndpointFactory = { p ->
                val baseFs = LocalDirectFileSystem("local_primary", "Internal", File(p.localPath), enforceRootBoundary = true)
                val baseEp = ExplorerFileSystemLocalSyncEndpoint(baseFs, p.localPath)
                object : LocalSyncEndpoint by baseEp {
                    override suspend fun scanFiles(excludedRelativePrefixes: Set<String>): LocalScanSnapshot {
                        val snap = baseEp.scanFiles(excludedRelativePrefixes)
                        scannedDirs.addAll(snap.files.map { it.relativePath })
                        return snap
                    }
                }
            },
            tempScratchRoot = File(tempFolder.root, "multi_scratch"),
            configuredThumbnailsRootProvider = { thumbsDir.absolutePath }
        )

        val tempIsoPath = File(downloadDir, "TempISOs").absolutePath
        val buildPath = File(downloadDir, "Projects/build").absolutePath
        val profile = SyncProfile(
            profileId = "multi_job_1",
            name = "Download + Thumbnails",
            localPath = downloadDir.absolutePath,
            sourceFolderUris = listOf(downloadDir.absolutePath, thumbsDir.absolutePath),
            excludedSubfolders = listOf(tempIsoPath, buildPath),
            multiFolderLayoutMode = MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE,
            remoteProviderId = "smb_kestrel04",
            remotePath = "/",
            syncMode = FolderSyncMode.UPLOAD_MIRROR
        )
        dao.upsertProfile(profile.toEntity())
        val mirrorUp = engine.executeSync(profile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, mirrorUp.status)

        // Included files synced into separate destination subfolders
        assertTrue(File(remoteDir, "Download/Invoices/inv1.pdf").exists())
        assertTrue(File(remoteDir, "Download/Projects/src/main.kt").exists())
        assertTrue(File(remoteDir, "Thumbnails/.nomedia").exists())
        assertTrue(File(remoteDir, "Thumbnails/SMB/KESTREL04/thumbs.1337db").exists())

        // Excluded subtrees were never descended/scanned and never uploaded or wiped on remote
        assertFalse(scannedDirs.any { "TempISOs" in it || "Projects/build" in it })
        assertFalse(File(remoteDir, "Download/TempISOs/local_keep.iso").exists())
        assertFalse(File(remoteDir, "Download/Projects/build/out.class").exists())
        assertTrue(File(remoteDir, "Download/TempISOs/remote_keep.iso").exists())
        assertTrue(File(remoteDir, "Download/Projects/build/remote_keep.class").exists())

        // Newly created subfolder under Download syncs automatically on next run
        File(downloadDir, "2027_NewFolder/report.txt").apply { parentFile?.mkdirs(); writeText("future-ok") }
        val twoWay = engine.executeSync(profile.copy(syncMode = FolderSyncMode.TWO_WAY), forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, twoWay.status)
        assertTrue(File(remoteDir, "Download/2027_NewFolder/report.txt").exists())
        assertTrue(File(downloadDir, "TempISOs/local_keep.iso").exists())
        assertTrue(File(remoteDir, "Download/TempISOs/remote_keep.iso").exists())

        // DOWNLOAD_MIRROR also leaves local excluded files intact
        val mirrorDown = engine.executeSync(profile.copy(syncMode = FolderSyncMode.DOWNLOAD_MIRROR), forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, mirrorDown.status)
        assertTrue(File(downloadDir, "TempISOs/local_keep.iso").exists())
        assertTrue(File(downloadDir, "Projects/build/out.class").exists())
    }

    @Test
    fun `LocalFolderObserver suppresses excluded subtrees and transient staging files`() {
        val root = "/storage/emulated/0/Download"
        val excluded = setOf("TempISOs", "Projects/build")

        assertFalse(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/TempISOs/ubuntu.iso"))
        assertFalse(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/TempISOs"))
        assertFalse(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/Projects/build/out.dex"))
        assertFalse(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/Invoices/tmp.1337part"))
        assertTrue(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/Invoices/receipt.pdf"))
        assertTrue(LocalFolderObserver.shouldTriggerForPath(root, excluded, "$root/Projects/src/App.kt"))
    }

    @Test
    fun `multi-folder selection and layout mode round-trip through 1337backup v2 codec`() {
        val profile = SyncProfile(
            profileId = "bk_multi_1",
            name = "Backup Multi",
            localPath = "/storage/emulated/0/Download",
            sourceFolderUris = listOf(
                "/storage/emulated/0/Download",
                "/storage/emulated/0/1337 Suite/Thumbnails"
            ),
            excludedSubfolders = listOf(
                "/storage/emulated/0/Download/TempISOs",
                "/storage/emulated/0/Download/Projects/build"
            ),
            multiFolderLayoutMode = MultiFolderLayoutMode.MERGE_INTO_DESTINATION_ROOT,
            remoteProviderId = "smb_kestrel04",
            remotePath = "/Backups"
        )
        val encoded = SuiteBackupJsonCodec.encodeSyncProfile(profile.toEntity())
        val decoded = SuiteBackupJsonCodec.decodeSyncProfile(encoded)
        assertNotNull(decoded)
        val roundTripped = decoded!!.toDomain()
        assertEquals(profile.effectiveSourceRoots, roundTripped.effectiveSourceRoots)
        assertEquals(profile.excludedSubfolders, roundTripped.excludedSubfolders)
        assertEquals(MultiFolderLayoutMode.MERGE_INTO_DESTINATION_ROOT, roundTripped.multiFolderLayoutMode)
    }
}
