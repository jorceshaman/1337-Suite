package com.danielsapps.suite1337.core.gallery.lan

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.TestUriSupport
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.danielsapps.suite1337.BuildConfig
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDuplicateTreeMerger
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.StorageLocationQueueKeyResolver
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.registerAppSettingsDataStoreForTest
import com.danielsapps.suite1337.data.local.InMemoryIncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.ui.gallery.FolderDetailViewModel
import com.danielsapps.suite1337.ui.gallery.GalleryScaffoldInsetPolicy
import com.danielsapps.suite1337.ui.gallery.GalleryViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LanGalleryCanonicalIdentityAndSubfoldersTest {

    @get:Rule
    val tempDir = TemporaryFolder()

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

    private fun fakeUri(raw: String): Uri = TestUriSupport.parse(raw)

    private fun rawSmbDir(mountId: String, parent: String, name: String): ExplorerNode =
        ExplorerEntry.createListed(
            parentUri = ExplorerEntry.buildParentUri(ExplorerProviderType.SMB, mountId, parent),
            parentPath = parent,
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            name = name,
            sizeBytes = 0L,
            modifiedMs = 1_760_000_000_000L,
            isDirectory = true,
            isHidden = name.startsWith('.')
        )

    private fun rawSmbFile(
        mountId: String,
        parent: String,
        name: String,
        size: Long = 4096L,
        modifiedMs: Long = 1_760_000_005_000L
    ): ExplorerNode =
        ExplorerEntry.createListed(
            parentUri = ExplorerEntry.buildParentUri(ExplorerProviderType.SMB, mountId, parent),
            parentPath = parent,
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            name = name,
            sizeBytes = size,
            modifiedMs = modifiedMs,
            isDirectory = false,
            isHidden = name.startsWith('.')
        )

    private class FakeSmbFs(
        override val mountId: String,
        private val tree: Map<String, List<ExplorerNode>>
    ) : ExplorerFileSystem {
        override val displayName: String = "KESTREL04"
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
        override val rootPath: String = "/"

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> {
            val norm = ExplorerPathUtils.normalizePath(path).let { if (it.length > 1) it.trimEnd('/') else it }
            return tree[norm].orEmpty()
        }

        override suspend fun stat(path: String): ExplorerNode? = null
        override suspend fun openInputStream(path: String): InputStream = ByteArrayInputStream(ByteArray(0))
        override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream = ByteArrayOutputStream()
        override suspend fun openRandomAccess(path: String): ExplorerRandomAccess = error("unused")
        override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode = error("unused")
        override suspend fun rename(path: String, newName: String): ExplorerNode = error("unused")
        override suspend fun copyMoveStream(
            sourceFs: ExplorerFileSystem,
            sourcePath: String,
            targetParentPath: String,
            targetName: String?,
            move: Boolean,
            overwrite: Boolean,
            onProgress: (Long, Long) -> Unit
        ): ExplorerNode = error("unused")
        override suspend fun delete(path: String, recursive: Boolean): Boolean = false
        override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
    }

    @Test
    fun canonicalSmbIdentity_unifiesPaths_hitsExplorerDb_mergesDuplicateBadgeTree_andRepairsRoom() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val cipher = JvmAesGcmTestCipher()
        val cfgRepo = ServerConfigRepository(vaultStore, cipher, Dispatchers.Unconfined)
        val thumbRoot = tempDir.newFolder("thumb_root")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val profileUuid = "7a9b1c2d-3e4f-4051-9a6b-112233445566"
            val extraMountId = RemoteStorageCoordinator.extraMountIdFor(RemoteServiceId.SMB, profileUuid)
            val smbCfg = RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                displayLabel = "KESTREL04",
                tier1LocalUrl = "smb://192.168.47.182",
                username = "mediauser",
                password = "test-password"
            )
            cfgRepo.saveExtraProfile(profileUuid, smbCfg)
            cfgRepo.awaitInitialSnapshot()
            val primary = cfgRepo.configsFlow.value
            val extras = cfgRepo.extraProfilesFlow.value
            // Wait until StateFlow emits the saved extra profile.
            withTimeout(3_000L) {
                while (cfgRepo.extraProfilesFlow.value.isEmpty()) delay(10L)
            }
            val livePrimary = cfgRepo.configsFlow.value
            val liveExtras = cfgRepo.extraProfilesFlow.value

            val store = MirroredThumbDbStore(
                configuredRootProvider = { thumbRoot.absolutePath },
                canonicalServerSegmentResolver = { mountId, providerType, rawLabel ->
                    RemoteCanonicalIdentity.resolveCanonicalMirroredServerSegment(
                        mountId, providerType, rawLabel, livePrimary, liveExtras
                    )
                }
            )

            // 1. All URI forms (UUID, IPv4 trailing slash, hostname, badge-prefixed) map identically.
            val uUuid = RemoteCanonicalIdentity.canonicalizeRemoteUri(
                "smb://$profileUuid/Private/MediaArchive", livePrimary, liveExtras
            )!!
            val uIp = RemoteCanonicalIdentity.canonicalizeRemoteUri(
                "smb://192.168.47.182/Private/MediaArchive/", livePrimary, liveExtras
            )!!
            val uHost = RemoteCanonicalIdentity.canonicalizeRemoteUri(
                "smb://KESTREL04/Private/MediaArchive", livePrimary, liveExtras
            )!!
            val uBadge = RemoteCanonicalIdentity.canonicalizeRemoteUri(
                "smb://SMB%20%E2%80%A2%20KESTREL04/Private/MediaArchive/", livePrimary, liveExtras
            )!!
            assertEquals(uUuid.canonicalUri, uIp.canonicalUri)
            assertEquals(uUuid.canonicalUri, uHost.canonicalUri)
            assertEquals(uUuid.canonicalUri, uBadge.canonicalUri)
            assertEquals("smb://$extraMountId/Private/MediaArchive", uUuid.canonicalUri)
            assertEquals("KESTREL04", uUuid.canonicalServerSegment)

            val locUuid = StorageLocationQueueKeyResolver.resolveByUri("smb://$profileUuid/Private/MediaArchive", cfgRepo)
            val locIp = StorageLocationQueueKeyResolver.resolveByUri("smb://192.168.47.182/Private/MediaArchive/", cfgRepo)
            val locHost = StorageLocationQueueKeyResolver.resolveByUri("smb://KESTREL04/Private/MediaArchive", cfgRepo)
            val locBadge = StorageLocationQueueKeyResolver.resolve(
                mountId = "SMB • KESTREL04",
                providerType = ExplorerProviderType.SMB,
                folderPath = "/Private/MediaArchive",
                serverLabelOrHost = "SMB • KESTREL04",
                serverConfigRepository = cfgRepo
            )
            assertEquals(locUuid.keyId, locIp.keyId)
            assertEquals(locUuid.keyId, locHost.keyId)
            assertEquals(locUuid.keyId, locBadge.keyId)

            // 2. Explorer-seeded thumbs.1337db is hit directly by Gallery even with badge/mountId noise.
            val canonicalBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4)
            val explorerSpec = MirroredThumbFolderSpec(
                mountId = extraMountId,
                providerType = ExplorerProviderType.SMB,
                folderPath = "/Private/MediaArchive",
                serverLabelOrHost = "KESTREL04",
                shareOrVolumeLabel = ""
            )
            val dbFile = store.upsertEntries(
                explorerSpec,
                listOf(PackWriteItem("keep.jpg", 1000L, 2_000_000L, 256, 256, ThumbPackFormatCode.WEBP, canonicalBytes))
            )!!
            assertTrue(dbFile.absolutePath.replace('\\', '/').endsWith("/SMB/KESTREL04/Private/MediaArchive/thumbs.1337db"))

            val noisyGallerySpec = MirroredThumbFolderSpec(
                mountId = extraMountId,
                providerType = ExplorerProviderType.SMB,
                folderPath = "/Private/MediaArchive",
                serverLabelOrHost = "SMB • KESTREL04",
                shareOrVolumeLabel = "smb_primary"
            )
            assertEquals(dbFile.canonicalPath, store.resolveDbFile(noisyGallerySpec)!!.canonicalPath)
            val instantHit = store.readThumbnailWebpSync(noisyGallerySpec, "keep.jpg", 1000L, 2_000_000L)
            assertArrayEquals(canonicalBytes, instantHit)
            assertFalse(File(thumbRoot, "SMB/SMB • KESTREL04").exists())
            assertFalse(File(thumbRoot, "SMB/KESTREL04/smb_primary").exists())

            // 3. Startup merger folds legacy duplicate SMB • KESTREL04 tree (thumbs + hashes) and deletes it.
            val rawStore = MirroredThumbDbStore(configuredRootProvider = { thumbRoot.absolutePath })
            val dupSpec = MirroredThumbFolderSpec(
                mountId = "smb_primary",
                providerType = ExplorerProviderType.SMB,
                folderPath = "/Private/MediaArchive",
                serverLabelOrHost = "SMB • KESTREL04",
                shareOrVolumeLabel = "smb_primary"
            )
            val dupOnlyBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46, 9, 8, 7, 6)
            val dupOverwriteAttempt = byteArrayOf(0x52, 0x49, 0x46, 0x46, 5, 5, 5, 5)
            // Even without a server-config resolver, MirroredThumbDbStore refuses to create SMB • KESTREL04 or smb_primary.
            assertEquals(dbFile.canonicalPath, rawStore.resolveDbFile(dupSpec)!!.canonicalPath)
            assertFalse(File(thumbRoot, "SMB/SMB • KESTREL04").exists())
            assertFalse(File(thumbRoot, "SMB/KESTREL04/smb_primary").exists())

            val dupDir = File(thumbRoot, "SMB/SMB • KESTREL04/smb_primary/Private/MediaArchive").apply { mkdirs() }
            val dupDbFile = File(dupDir, MirroredThumbDbStore.DB_FILE_NAME)
            dupDbFile.writeBytes(
                FolderThumbPackCodec.encodeFullV2(
                    listOf(
                        PackWriteItem("keep.jpg", 1000L, 1_000_000L, 256, 256, ThumbPackFormatCode.WEBP, dupOverwriteAttempt),
                        PackWriteItem("missing.jpg", 2000L, 1_500_000L, 256, 256, ThumbPackFormatCode.WEBP, dupOnlyBytes)
                    )
                )
            )
            assertTrue(dupDbFile.isFile && dupDbFile.absolutePath.contains("SMB • KESTREL04"))
            val sampleSha = "a".repeat(64)
            val fullSha = "b".repeat(64)
            File(dupDir, MirroredHashListStore.HASH_FILE_NAME).writeText(
                "${MirroredHashListStore.HEADER_PREFIX}smb://SMB • KESTREL04/Private/MediaArchive\n" +
                    "$fullSha\t$sampleSha\t2000\t1500000\tmissing.jpg\n",
                Charsets.UTF_8
            )

            val mergeSummary = MirroredThumbDuplicateTreeMerger.mergeDuplicateServerTrees(store, livePrimary, liveExtras)
            assertTrue(mergeSummary.duplicateDirsDeleted >= 1)
            assertEquals(1, mergeSummary.thumbEntriesMerged)
            assertEquals(1, mergeSummary.hashEntriesMerged)
            assertFalse(File(thumbRoot, "SMB/SMB • KESTREL04").exists())
            // Valid canonical entry preserved; missing entry folded in.
            assertArrayEquals(canonicalBytes, store.readThumbnailWebpSync(explorerSpec, "keep.jpg", 1000L, 2_000_000L))
            assertArrayEquals(dupOnlyBytes, store.readThumbnailWebpSync(explorerSpec, "missing.jpg", 2000L, 1_500_000L))
            assertEquals(fullSha, store.hashListStore.lookupFreshEntry(explorerSpec, "missing.jpg", 2000L, 1_500_000L)?.fullSha256)

            // 4. Room & snapshot self-healing repairs & deduplicates badge-corrupted rows.
            val dao = InMemoryIncludedNetworkGalleryFolderDao()
            val snapFile = File(tempDir.root, LAN_GALLERY_SNAPSHOT_FILE_NAME)
            val snapCache = LanGallerySnapshotCache(snapFile)
            dao.upsert(
                IncludedNetworkGalleryFolderEntity(
                    folderId = "old_badge",
                    rootUri = "smb://SMB%20%E2%80%A2%20KESTREL04/Private/MediaArchive/",
                    mountId = "SMB • KESTREL04",
                    remotePath = "/Private/MediaArchive/",
                    serverId = "SMB • KESTREL04",
                    protocolLabel = "SMB",
                    serverDisplayName = "SMB • KESTREL04",
                    customDisplayName = "MediaArchive",
                    includeSubfolders = false,
                    tieToHiddenToggle = false,
                    addedAtMs = 1L,
                    lastSyncedAtMs = 10L,
                    cachedItemCount = 3,
                    cachedSubfolderCount = 0,
                    cachedCoverRelativePath = "",
                    cachedCoverIsVideo = false,
                    cachedCoverSizeBytes = 0L,
                    cachedCoverModifiedMs = 0L,
                    cachedAlbumsJson = ""
                )
            )
            dao.upsert(
                IncludedNetworkGalleryFolderEntity(
                    folderId = "old_ip",
                    rootUri = "smb://192.168.47.182/Private/MediaArchive",
                    mountId = "192.168.47.182",
                    remotePath = "/Private/MediaArchive",
                    serverId = "192.168.47.182",
                    protocolLabel = "SMB",
                    serverDisplayName = "SMB • KESTREL04",
                    customDisplayName = "MediaArchive",
                    includeSubfolders = true,
                    tieToHiddenToggle = false,
                    addedAtMs = 2L,
                    lastSyncedAtMs = 20L,
                    cachedItemCount = 15,
                    cachedSubfolderCount = 2,
                    cachedCoverRelativePath = "",
                    cachedCoverIsVideo = false,
                    cachedCoverSizeBytes = 0L,
                    cachedCoverModifiedMs = 0L,
                    cachedAlbumsJson = ""
                )
            )
            val repaired = LanGalleryRepairAndSubfolders.repairPersistedRegistrationsAndSnapshot(
                dao = dao,
                snapshotCache = snapCache,
                primaryConfigs = livePrimary,
                extraProfiles = liveExtras,
                canonicalServerLabelProvider = { "KESTREL04" }
            )
            assertEquals(1, repaired.size)
            val row = repaired.single()
            assertEquals("smb://$extraMountId/Private/MediaArchive", row.rootUri)
            assertEquals(extraMountId, row.mountId)
            assertEquals("KESTREL04", row.serverDisplayName)
            assertTrue(row.includeSubfolders)
            assertEquals(15, row.cachedItemCount)
            assertEquals(1, dao.getAll().size)
        } finally {
            scope.cancel()
            cfgRepo.close()
        }
    }

    @Test
    fun lanSubfolderBfs_extensionOnlyCounting_uncollapsedInGalleryVm_andChildSubfoldersInFolderDetailVm() = runBlocking {
        val dsDir = tempDir.newFolder("vm_ds")
        val testContext = TestAppContext(dsDir, dsDir)
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(scope = testScope) {
                File(dsDir, "lan_vm_prefs.preferences_pb")
            }
            registerAppSettingsDataStoreForTest(testContext, ds)
            val appSettings = AppSettingsPreferences(testContext)
            appSettings.setCollapseNestedFolderTrees(true)
            appSettings.setScopeEligibleFoldersOnly(FolderVisibilityScope.GALLERY, true)
            appSettings.setShowUnlockedLanFolders(true)
            val filterPrefs = GalleryFilterPreferences(appSettings)

            val mountId = "smb_extra_kestrel04"
            val rootPath = "/Private/MediaArchive"
            val setAPath = "$rootPath/Set A"
            val groupBPath = "$rootPath/Group B"
            val setCPath = "$groupBPath/Set C"
            val eaDirPath = "$rootPath/@eaDir"

            val setAFiles = (1..15).map { rawSmbFile(mountId, setAPath, "shot_$it.jpg", modifiedMs = 1_760_000_000_000L + it) }
            val setCFiles = (1..8).map { rawSmbFile(mountId, setCPath, "clip_$it.mp4", modifiedMs = 1_760_000_100_000L + it) } +
                (1..2).map { rawSmbFile(mountId, setCPath, "frame_$it.webp", modifiedMs = 1_760_000_200_000L + it) }
            val eaDirFiles = (1..3).map { rawSmbFile(mountId, eaDirPath, "thumb_$it.jpg") }

            val fs = FakeSmbFs(
                mountId = mountId,
                tree = mapOf(
                    rootPath to listOf(
                        rawSmbDir(mountId, rootPath, "Set A"),
                        rawSmbDir(mountId, rootPath, "Group B"),
                        rawSmbDir(mountId, rootPath, "@eaDir")
                    ),
                    setAPath to setAFiles,
                    groupBPath to listOf(rawSmbDir(mountId, groupBPath, "Set C")),
                    setCPath to setCFiles,
                    eaDirPath to eaDirFiles
                )
            )
            val mount = ExplorerMount(mountId, "KESTREL04", "192.168.47.182", ExplorerProviderType.SMB, "/")
            val dao = InMemoryIncludedNetworkGalleryFolderDao()
            val snapCache = LanGallerySnapshotCache(File(dsDir, LAN_GALLERY_SNAPSHOT_FILE_NAME))
            val lanRepo = LanGalleryRepository(
                dao = dao,
                snapshotCache = snapCache,
                settingsFlow = appSettings.settingsFlow,
                privacyUnlockedFlow = MutableStateFlow(true),
                isLocalNetworkPermissionGranted = { true },
                resolveFileSystemAndMount = { mount to fs },
                isMountCurrentlyReachable = { true },
                uriParser = ::fakeUri,
                scope = testScope,
                ioDispatcher = Dispatchers.IO,
                canonicalServerLabelProvider = { "KESTREL04" }
            )

            val reg = lanRepo.includeOrUpdateFolder(
                mountId = mountId,
                remotePath = rootPath,
                serverId = mountId,
                protocolLabel = "SMB",
                serverDisplayName = "KESTREL04",
                customDisplayName = "MediaArchive",
                includeSubfolders = true,
                tieToHiddenToggle = false,
                preGenerateThumbnails = false
            )

            val lanFolders = withTimeout(3_000L) {
                lanRepo.observeVisibleLanFolders().first { it.size == 2 }
            }
            val byName = lanFolders.associateBy { it.displayName }
            assertEquals(setOf("Set A", "Set C"), byName.keys)
            assertEquals(15, byName["Set A"]!!.itemCount)
            assertEquals(FolderMediaTag.PHOTOS, byName["Set A"]!!.mediaTag)
            assertNotNull(byName["Set A"]!!.explorerThumbRequest)
            assertEquals(10, byName["Set C"]!!.itemCount)
            assertEquals(FolderMediaTag.MIXED, byName["Set C"]!!.mediaTag)
            assertNotNull(byName["Set C"]!!.explorerThumbRequest)

            // Verify GalleryViewModel keeps BOTH LAN subfolders uncollapsed even with collapseNestedFolderTrees & eligibleFoldersOnly = true.
            val localCamera = GalleryMediaItem(
                id = "loc_1", mediaStoreId = 1L, uri = fakeUri("content://media/external/images/media/1"),
                displayName = "a.jpg", mimeType = "image/jpeg", extension = "jpg",
                sizeBytes = 100L, width = 100, height = 100, durationMs = 0L,
                dateModifiedSec = 100L, dateTakenMs = 100_000L,
                bucketId = "b_cam", bucketName = "Camera", relativePath = "DCIM/Camera/",
                isVideo = false, isHiddenFile = false
            )
            val mediaRepo = MediaStoreRepository(
                context = testContext,
                preferences = filterPrefs,
                appSettingsPreferences = appSettings,
                mediaItemsLoaderOverride = { listOf(localCamera) }
            )
            val galleryVm = GalleryViewModel(
                repository = mediaRepo,
                preferences = filterPrefs,
                fileOperations = GalleryFileOperations(testContext),
                settingsPreferences = appSettings,
                coroutineScopeOverride = testScope,
                lanGalleryRepository = lanRepo
            )
            val galleryJob = testScope.launch { galleryVm.uiState.collect {} }
            withTimeout(3_000L) {
                while (galleryVm.uiState.value.sectionPartition.let { it.lanFolders.size < 2 || it.mainFolders.isEmpty() }) delay(15L)
            }
            val partition = galleryVm.uiState.value.sectionPartition
            assertEquals(2, partition.lanFolders.size)
            assertTrue(partition.showSectionSelectorBar)
            assertTrue(GallerySection.LAN in partition.visibleSections)
            galleryJob.cancel()

            // Verify FolderDetailViewModel on root LAN bucket exposes tappable child folders ("Set A", "Group B").
            val rootBucketId = LanGalleryIds.albumBucketId(reg.folderId, "")
            val rootDetailVm = FolderDetailViewModel(
                bucketId = rootBucketId,
                folderName = "MediaArchive",
                repository = mediaRepo,
                preferences = filterPrefs,
                fileOperations = GalleryFileOperations(testContext),
                settingsPreferences = appSettings,
                coroutineScopeOverride = testScope,
                lanGalleryRepository = lanRepo
            )
            val rootDetailJob = testScope.launch { rootDetailVm.uiState.collect {} }
            withTimeout(3_000L) {
                while (rootDetailVm.uiState.value.childFolders.size < 2) delay(15L)
            }
            val rootChildren = rootDetailVm.uiState.value.childFolders.map { it.displayName }
            assertEquals(listOf("Group B", "Set A"), rootChildren)
            rootDetailJob.cancel()

            // Drill into Group B -> exposes Set C with 10 items.
            val groupBBucketId = LanGalleryIds.albumBucketId(reg.folderId, "Group B")
            val groupBVm = FolderDetailViewModel(
                bucketId = groupBBucketId,
                folderName = "Group B",
                repository = mediaRepo,
                preferences = filterPrefs,
                fileOperations = GalleryFileOperations(testContext),
                settingsPreferences = appSettings,
                coroutineScopeOverride = testScope,
                lanGalleryRepository = lanRepo
            )
            val groupBJob = testScope.launch { groupBVm.uiState.collect {} }
            withTimeout(3_000L) {
                while (groupBVm.uiState.value.childFolders.isEmpty()) delay(15L)
            }
            assertEquals(listOf("Set C"), groupBVm.uiState.value.childFolders.map { it.displayName })
            assertEquals(10, groupBVm.uiState.value.childFolders.first().itemCount)
            groupBJob.cancel()
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun versionName_is_1_0_3_and_galleryScaffoldInsets_applyTopPaddingOnce() {
        assertEquals("1.0.3", BuildConfig.VERSION_NAME)

        val insets = GalleryScaffoldInsetPolicy.compute(scaffoldTopDp = 96f, scaffoldBottomDp = 48f)
        assertEquals(96f, insets.outerTopPaddingDp, 0.001f)
        assertEquals(8f, insets.gridTopContentPaddingDp, 0.001f)
        assertEquals(60f, insets.gridBottomContentPaddingDp, 0.001f)

        val gateSource = File("src/main/java/com/danielsapps/suite1337/ui/gallery/GalleryPermissionGate.kt")
            .let { if (it.exists()) it else File("app/src/main/java/com/danielsapps/suite1337/ui/gallery/GalleryPermissionGate.kt") }
            .readText(Charsets.UTF_8)
        val fullAccessBranch = gateSource.substringAfter("GalleryPermissionState.FULL_ACCESS ->")
        assertTrue(
            "FULL_ACCESS branch must apply modifier to avoid rendering behind AppTopBar",
            fullAccessBranch.contains("modifier = modifier.fillMaxSize()")
        )
    }
}
