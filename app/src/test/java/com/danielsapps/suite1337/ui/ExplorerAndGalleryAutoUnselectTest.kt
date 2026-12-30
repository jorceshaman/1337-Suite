package com.danielsapps.suite1337.ui

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.TestUriSupport
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbRoot
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.settings.registerAppSettingsDataStoreForTest
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import com.danielsapps.suite1337.ui.explorer.ExplorerViewModel
import com.danielsapps.suite1337.ui.gallery.GalleryViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplorerAndGalleryAutoUnselectTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestAppContext(
        private val files: File,
        private val cache: File
    ) : ContextWrapper(null) {
        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache
        override fun getApplicationContext(): Context = this
        override fun getContentResolver(): ContentResolver? = null
        override fun getPackageName(): String = "com.danielsapps.suite1337.test"
    }

    @Test
    fun `ExplorerViewModel clears selection immediately on cut copy paste move copyTo delete and generateThumbnails`() = runBlocking {
        val rootDir = tempFolder.newFolder("exp_root")
        val destDir = tempFolder.newFolder("exp_dest")
        val dsDir = tempFolder.newFolder("exp_ds")
        val testContext = TestAppContext(dsDir, dsDir)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val srcFs = LocalDirectFileSystem(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, "Internal", rootDir)
        val dstFs = LocalDirectFileSystem("dst_local", "Dest", destDir)
        val mountRegistry = MountRegistry.forTesting(
            listOf(
                ExplorerMount(srcFs.mountId, "Internal", "Internal", ExplorerProviderType.LOCAL_DIRECT, srcFs.rootPath) to srcFs,
                ExplorerMount(dstFs.mountId, "Dest", "Dest", ExplorerProviderType.LOCAL_DIRECT, dstFs.rootPath) to dstFs
            )
        )
        val transferQueue = ExplorerTransferQueueManager(
            mountRegistry = mountRegistry,
            localFileUriResolver = { f -> TestUriSupport.fileUri(f.absolutePath) }
        )

        try {
            val ds = PreferenceDataStoreFactory.create(scope = testScope) {
                File(dsDir, "exp_prefs.preferences_pb")
            }
            registerAppSettingsDataStoreForTest(testContext, ds)
            val appSettings = AppSettingsPreferences(testContext)
            val filterPrefs = GalleryFilterPreferences(appSettings)
            val storage = ScopedMediaStorage(testContext)
            val fileOps = GalleryFileOperations(testContext)
            val recycleBin = RecycleBinManager(testContext, storage, fileOps)
            val batchRename = BatchRenameDateFixer(testContext, storage)
            val mediaRepo = MediaStoreRepository(testContext, filterPrefs, appSettings, mediaItemsLoaderOverride = { emptyList() })
            val archiveMgr = ArchiveManager(testContext, mountRegistry, explicitStagingRoot = File(dsDir, "arch_stage"))
            val jobQueue = JobQueueRepository(testContext, spillDir = File(dsDir, "batch_specs"))
            val apkAnalyzer = ApkMetadataAnalyzer(testContext, mountRegistry)

            val vm = ExplorerViewModel(
                appContext = testContext,
                mountRegistry = mountRegistry,
                transferQueueManager = transferQueue,
                recycleBinManager = recycleBin,
                batchRenameDateFixer = batchRename,
                settingsPreferences = appSettings,
                privacyLockManager = PrivacyLockManager(),
                mediaStoreRepository = mediaRepo,
                archiveManager = archiveMgr,
                jobQueueRepository = jobQueue,
                apkMetadataAnalyzer = apkAnalyzer,
                initialMountId = srcFs.mountId,
                initialPath = srcFs.rootPath,
                coroutineScopeOverride = testScope
            )

            // Wait for initial tab creation
            val stateCollectJob = testScope.launch { vm.uiState.collect {} }
            withTimeout(2_000L) {
                while (vm.uiState.value.activeTab == null) delay(15L)
            }

            val fileA = File(rootDir, "alpha.txt").apply { writeText("alpha") }
            val fileB = File(rootDir, "beta.txt").apply { writeText("beta") }
            val nodeA = srcFs.stat(fileA.absolutePath)!!
            val nodeB = srcFs.stat(fileB.absolutePath)!!
            val subDir = File(rootDir, "sub_photos").apply { mkdirs() }
            val nodeDir = srcFs.stat(subDir.absolutePath)!!

            // 1. Cut
            vm.toggleSelect(nodeA)
            assertEquals(1, vm.selectedUris.size)
            vm.cutSelectionToClipboard()
            assertTrue(vm.selectedUris.isEmpty())
            withTimeout(2_000L) {
                while (vm.uiState.value.selectedNodes.isNotEmpty()) delay(5L)
            }
            assertTrue(vm.uiState.value.selectedNodes.isEmpty())
            assertTrue(transferQueue.clipboard.value?.isCut == true)

            // 2. Copy
            vm.toggleSelect(nodeB)
            assertEquals(1, vm.selectedUris.size)
            vm.copySelectionToClipboard()
            assertTrue(vm.selectedUris.isEmpty())
            assertFalse(transferQueue.clipboard.value?.isCut ?: true)

            // 3. Paste clears both active selection and clipboard synchronously
            vm.toggleSelect(nodeA)
            assertEquals(1, vm.selectedUris.size)
            vm.pasteClipboardIntoActiveTab()
            assertTrue(vm.selectedUris.isEmpty())
            assertNull(transferQueue.clipboard.value)
            transferQueue.awaitIdleForTest()

            // 4. Move to…
            vm.toggleSelect(nodeA)
            vm.moveSelectionTo(TransferDestination.LocalDirectory(destDir))
            assertTrue(vm.selectedUris.isEmpty())
            transferQueue.awaitIdleForTest()

            // 5. Copy to…
            vm.toggleSelect(nodeB)
            vm.copySelectionTo(TransferDestination.LocalDirectory(destDir))
            assertTrue(vm.selectedUris.isEmpty())
            transferQueue.awaitIdleForTest()

            // 6. Delete
            val toDelete = File(rootDir, "gamma.txt").apply { writeText("gamma") }
            val nodeDel = srcFs.stat(toDelete.absolutePath)!!
            vm.toggleSelect(nodeDel)
            assertEquals(1, vm.selectedUris.size)
            vm.deleteNodes(listOf(nodeDel), permanentDelete = true)
            assertTrue(vm.selectedUris.isEmpty())

            // 7. Generate Thumbnails (Subfolders)
            val thumbMgr = RecursiveThumbnailJobManager(
                scope = testScope,
                registry = UnifiedEditConversionRegistry(),
                generatorFactory = { _, _, _ -> null }
            )
            vm.toggleSelect(nodeDir)
            assertEquals(1, vm.selectedUris.size)
            val results = vm.enqueueRecursiveThumbnailsSelection(
                mgr = thumbMgr,
                specs = listOf(
                    RecursiveThumbJobSpec(
                        jobId = "j_thumb_1",
                        mountId = srcFs.mountId,
                        providerTypeName = ExplorerProviderType.LOCAL_DIRECT.name,
                        rootLabel = nodeDir.name,
                        roots = listOf(RecursiveThumbRoot(nodeDir.path, nodeDir.name)),
                        options = RecursiveThumbOptions(
                            skipExisting = true,
                            includeVideos = true,
                            includeHiddenSubfolders = false
                        ),
                        serverLabelOrHost = "local"
                    )
                )
            )
            assertEquals(1, results.size)
            assertTrue(vm.selectedUris.isEmpty())
            assertNotNull(thumbMgr.activeViews.value)
            stateCollectJob.cancel()
        } finally {
            transferQueue.awaitIdleForTest()
            testScope.cancel()
        }
    }

    @Test
    fun `GalleryViewModel clears selection immediately on move copy delete hide protect and tag actions`() = runBlocking {
        val dsDir = tempFolder.newFolder("gal_ds")
        val destDir = tempFolder.newFolder("gal_dest")
        val testContext = TestAppContext(dsDir, dsDir)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val ds = PreferenceDataStoreFactory.create(scope = testScope) {
                File(dsDir, "gal_prefs.preferences_pb")
            }
            registerAppSettingsDataStoreForTest(testContext, ds)
            val appSettings = AppSettingsPreferences(testContext)
            val filterPrefs = GalleryFilterPreferences(appSettings)

            val fakePhoto = GalleryMediaItem(
                id = "img_1",
                mediaStoreId = 1L,
                uri = TestUriSupport.fileUri(File(dsDir, "photo1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }.absolutePath),
                displayName = "photo1.jpg",
                mimeType = "image/jpeg",
                extension = "jpg",
                sizeBytes = 3L,
                width = 640,
                height = 480,
                durationMs = 0L,
                dateModifiedSec = 1_760_000_000L,
                dateTakenMs = 1_760_000_000_000L,
                bucketId = "b_cam",
                bucketName = "Camera",
                relativePath = "DCIM/Camera/",
                isVideo = false,
                isHiddenFile = false
            )
            val mediaRepo = MediaStoreRepository(
                context = testContext,
                preferences = filterPrefs,
                appSettingsPreferences = appSettings,
                mediaItemsLoaderOverride = { listOf(fakePhoto) }
            )
            val fileOps = GalleryFileOperations(testContext)
            val vm = GalleryViewModel(
                repository = mediaRepo,
                preferences = filterPrefs,
                fileOperations = fileOps,
                settingsPreferences = appSettings,
                coroutineScopeOverride = testScope
            )

            val collectJob = testScope.launch { vm.uiState.collect {} }
            withTimeout(3_000L) {
                while (vm.uiState.value.allMediaItems.isEmpty() || vm.uiState.value.visibleFolders.isEmpty()) {
                    delay(15L)
                }
            }

            // 1. Move to…
            vm.toggleSelection("img_1")
            assertEquals(setOf("img_1"), vm.selectedIds)
            vm.moveSelectedToDestination(TransferDestination.LocalDirectory(destDir))
            assertTrue(vm.selectedIds.isEmpty())

            // 2. Copy to…
            vm.toggleSelection("img_1")
            assertEquals(setOf("img_1"), vm.selectedIds)
            vm.copySelectedToDestination(TransferDestination.LocalDirectory(destDir))
            assertTrue(vm.selectedIds.isEmpty())

            // 3. Delete
            vm.toggleSelection("img_1")
            assertEquals(setOf("img_1"), vm.selectedIds)
            vm.deleteSelected()
            assertTrue(vm.selectedIds.isEmpty())

            // 4. Hide / Exclude folder
            vm.toggleFolderSelection("b_cam")
            assertEquals(setOf("b_cam"), vm.selectedFolderBucketIds)
            vm.hideExcludeSelectedFolders()
            assertTrue(vm.selectedFolderBucketIds.isEmpty())

            // 5. Protect folder
            vm.toggleFolderSelection("b_cam")
            assertEquals(setOf("b_cam"), vm.selectedFolderBucketIds)
            vm.toggleProtectSelectedFolders()
            assertTrue(vm.selectedFolderBucketIds.isEmpty())

            // 6. Set Media Tags
            vm.toggleFolderSelection("b_cam")
            assertEquals(setOf("b_cam"), vm.selectedFolderBucketIds)
            vm.setManualFolderTags(listOf("b_cam"), setOf(FolderMediaTag.PHOTOS))
            assertTrue(vm.selectedFolderBucketIds.isEmpty())

            collectJob.cancel()
        } finally {
            testScope.cancel()
        }
    }
}
