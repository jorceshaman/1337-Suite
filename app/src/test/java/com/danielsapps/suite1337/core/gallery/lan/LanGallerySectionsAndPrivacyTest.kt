package com.danielsapps.suite1337.core.gallery.lan

import android.net.TestUriSupport
import android.net.Uri
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupCrypto
import com.danielsapps.suite1337.core.backup.SuiteBackupDataSource
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import com.danielsapps.suite1337.data.local.InMemoryIncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LanGallerySectionsAndPrivacyTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun fakeUri(raw: String): Uri = TestUriSupport.parse(raw)

    private fun fakeDir(mountId: String, parent: String, name: String): ExplorerNode =
        ExplorerEntry.createListed(
            parentUri = parent,
            parentPath = parent,
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            name = name,
            sizeBytes = 0L,
            modifiedMs = 1_700_000_000_000L,
            isDirectory = true,
            isHidden = name.startsWith('.')
        )

    private fun fakeFile(
        mountId: String,
        parent: String,
        name: String,
        size: Long = 2048L,
        modifiedMs: Long = 1_700_000_001_000L
    ): ExplorerNode =
        ExplorerEntry.createListed(
            parentUri = parent,
            parentPath = parent,
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            name = name,
            sizeBytes = size,
            modifiedMs = modifiedMs,
            isDirectory = false,
            isHidden = name.startsWith('.')
        )

    private class FakeSmbFileSystem(
        override val mountId: String = "smb_kestrel04",
        override val displayName: String = "KESTREL04",
        private val tree: Map<String, List<ExplorerNode>>,
        var throwOnList: Boolean = false
    ) : ExplorerFileSystem {
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
        override val rootPath: String = "/"

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> {
            if (throwOnList) throw java.io.IOException("Host 192.168.47.182 unreachable")
            val norm = ExplorerPathUtils.normalizePath(path)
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

    private fun testMount(mountId: String = "smb_kestrel04"): ExplorerMount =
        ExplorerMount(
            mountId = mountId,
            displayName = "KESTREL04",
            subtitle = "192.168.47.182",
            providerType = ExplorerProviderType.SMB,
            rootPath = "/"
        )

    private fun localFolder(bucketId: String, name: String, hidden: Boolean = false): GalleryFolder =
        GalleryFolder(
            bucketId = bucketId,
            displayName = name,
            relativePath = if (hidden) "Pictures/.$name" else "DCIM/$name",
            coverUri = fakeUri("content://media/external/images/media/$bucketId"),
            coverIsVideo = false,
            itemCount = 5,
            latestModifiedSec = 100L,
            isHiddenFolder = hidden,
            hasNomedia = hidden,
            mediaTag = FolderMediaTag.PHOTOS
        )

    @Test
    fun includeRemove_subfolderDiscovery_exclusions_and_singleAlbumMode() = runBlocking {
        val mountId = "smb_kestrel04"
        val fs = FakeSmbFileSystem(
            mountId = mountId,
            tree = mapOf(
                "/Media" to listOf(
                    fakeFile(mountId, "/Media", "cover_root.jpg"),
                    fakeDir(mountId, "/Media", "Trips"),
                    fakeDir(mountId, "/Media", "@eaDir"),
                    fakeDir(mountId, "/Media", ".@__thumb"),
                    fakeDir(mountId, "/Media", ".1337trash"),
                    fakeDir(mountId, "/Media", ".thumbnails"),
                    fakeDir(mountId, "/Media", "\$RECYCLE.BIN"),
                    fakeDir(mountId, "/Media", "SuiteThumbs")
                ),
                "/Media/Trips" to listOf(
                    fakeFile(mountId, "/Media/Trips", "photo1.jpg"),
                    fakeFile(mountId, "/Media/Trips", "clip1.mp4")
                ),
                "/Media/@eaDir" to listOf(fakeFile(mountId, "/Media/@eaDir", "skip1.jpg")),
                "/Media/.@__thumb" to listOf(fakeFile(mountId, "/Media/.@__thumb", "skip2.jpg")),
                "/Media/.1337trash" to listOf(fakeFile(mountId, "/Media/.1337trash", "skip3.jpg")),
                "/Media/.thumbnails" to listOf(fakeFile(mountId, "/Media/.thumbnails", "skip4.jpg")),
                "/Media/\$RECYCLE.BIN" to listOf(fakeFile(mountId, "/Media/\$RECYCLE.BIN", "skip5.jpg")),
                "/Media/SuiteThumbs" to listOf(fakeFile(mountId, "/Media/SuiteThumbs", "skip6.jpg"))
            )
        )

        val regSub = IncludedNetworkGalleryFolderEntity(
            folderId = "reg_sub",
            rootUri = "smb://$mountId/Media",
            mountId = mountId,
            remotePath = "/Media",
            serverId = mountId,
            protocolLabel = "SMB",
            serverDisplayName = "KESTREL04",
            customDisplayName = "Media",
            includeSubfolders = true,
            tieToHiddenToggle = false,
            addedAtMs = 1L,
            lastSyncedAtMs = 0L,
            cachedItemCount = 0,
            cachedSubfolderCount = 0,
            cachedCoverRelativePath = "",
            cachedCoverIsVideo = false,
            cachedCoverSizeBytes = 0L,
            cachedCoverModifiedMs = 0L,
            cachedAlbumsJson = ""
        )

        val discovered = LanGalleryDiscoveryScanner.discoverAlbums(
            registration = regSub,
            fileSystem = fs,
            thumbnailsRootFolderPath = "/Media/SuiteThumbs"
        )
        assertEquals(listOf("Media", "Media / Trips"), discovered.map { it.displayName })
        assertEquals(1, discovered[0].itemCount)
        assertEquals(2, discovered[1].itemCount)

        val singleAlbum = LanGalleryDiscoveryScanner.discoverAlbums(
            registration = regSub.copy(includeSubfolders = false),
            fileSystem = fs,
            thumbnailsRootFolderPath = "/Media/SuiteThumbs"
        )
        assertEquals(1, singleAlbum.size)
        assertEquals("Media", singleAlbum.first().displayName)
        assertEquals(1, singleAlbum.first().itemCount)

        val dao = InMemoryIncludedNetworkGalleryFolderDao()
        dao.upsert(regSub)
        assertEquals(1, dao.getAll().size)
        dao.deleteById("reg_sub")
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun backupV2_roundTrip_preservesIncludedLanFoldersAndPolicy_mergeAndReplace() = runBlocking {
        val lanDao = InMemoryIncludedNetworkGalleryFolderDao()
        var storedSettings = AppSettings(
            lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE,
            showUnlockedLanFolders = false
        )
        val seedEntity = IncludedNetworkGalleryFolderEntity(
            folderId = "lan_reg_1",
            rootUri = "smb://smb_kestrel04/Archive/Photos",
            mountId = "smb_kestrel04",
            remotePath = "/Archive/Photos",
            serverId = "smb_kestrel04",
            protocolLabel = "SMB",
            serverDisplayName = "KESTREL04",
            customDisplayName = "Archive Photos",
            includeSubfolders = true,
            tieToHiddenToggle = true,
            addedAtMs = 1_700_000_000_000L,
            lastSyncedAtMs = 1_700_000_123_000L,
            cachedItemCount = 42,
            cachedSubfolderCount = 3,
            cachedCoverRelativePath = "/Archive/Photos/2025/img.jpg",
            cachedCoverIsVideo = false,
            cachedCoverSizeBytes = 999L,
            cachedCoverModifiedMs = 1_700_000_100_000L,
            cachedAlbumsJson = "[]"
        )
        lanDao.upsert(seedEntity)

        val dataSource = object : SuiteBackupDataSource {
            override suspend fun readAppSettings(): AppSettings = storedSettings
            override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) {
                storedSettings = restored
            }
            override suspend fun readSyncProfiles(): List<SyncProfileEntity> = emptyList()
            override suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int = 0
            override suspend fun exportEnhancerPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
            override suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
            override suspend fun exportMediaPresets(): ImmichJsonObject = ImmichJsonObject(emptyMap())
            override suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int = 0
            override suspend fun exportCustomModelsManifest(): ImmichJsonArray = ImmichJsonArray(emptyList())
            override suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int = 0
            override suspend fun listMissingCustomModelWeights(): List<String> = emptyList()
            override suspend fun exportWorkflowPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
            override suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
            override suspend fun readServerConfigs(): List<RemoteServiceConfig> = emptyList()
            override suspend fun writeServerConfigs(configs: List<RemoteServiceConfig>, merge: Boolean): Int = 0
            override suspend fun exportIncludedNetworkGalleryFolders(): List<IncludedNetworkGalleryFolderEntity> =
                lanDao.getAll()
            override suspend fun restoreIncludedNetworkGalleryFolders(
                items: List<IncludedNetworkGalleryFolderEntity>,
                merge: Boolean
            ): Int {
                lanDao.restoreFromBackup(items, merge = merge)
                return items.size
            }
        }

        val manager = SuiteBackupManager(dataSource)
        val pass = "TestPass1337!".toCharArray()
        val encrypted = manager.exportBackupBytes(
            passphrase = pass,
            includeServerCredentials = false,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1
        )
        val decrypted = SuiteBackupCrypto.decryptJsonPayload(encrypted, "TestPass1337!".toCharArray())
        val payload = SuiteBackupJsonCodec.decodePayload(decrypted.jsonPayload)
        assertNotNull(payload)
        assertEquals(LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE, payload!!.appSettings.lanGalleryVisibilityPolicy)
        assertFalse(payload.appSettings.showUnlockedLanFolders)
        assertEquals(1, payload.includedNetworkGalleryFolders.size)
        assertEquals(seedEntity, payload.includedNetworkGalleryFolders.first())

        // Restore MERGE keeps existing other registration and adds backup entry.
        lanDao.deleteAll()
        val extra = seedEntity.copy(folderId = "lan_reg_2", rootUri = "smb://smb_kestrel04/Other")
        lanDao.upsert(extra)
        val mergeSummary = manager.restoreBackupBytes(encrypted, "TestPass1337!".toCharArray(), BackupRestoreMode.MERGE, false)
        assertEquals(1, mergeSummary.includedNetworkGalleryFoldersRestoredCount)
        assertEquals(2, lanDao.getAll().size)

        // Restore REPLACE removes extra entry leaving strictly backup contents.
        val replaceSummary = manager.restoreBackupBytes(encrypted, "TestPass1337!".toCharArray(), BackupRestoreMode.REPLACE, false)
        assertEquals(1, replaceSummary.includedNetworkGalleryFoldersRestoredCount)
        assertEquals(listOf("lan_reg_1"), lanDao.getAll().map { it.folderId })
    }

    @Test
    fun visibilityMatrix_and_zeroTracePrivacy_acrossPoliciesAndAutoHide() = runBlocking {
        val dispatcher = Dispatchers.Unconfined
        val repoScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val dao = InMemoryIncludedNetworkGalleryFolderDao()
            val snapshotFile = File(tempDir.root, LAN_GALLERY_SNAPSHOT_FILE_NAME)
            val snapshotCache = LanGallerySnapshotCache(snapshotFile)
            val settingsFlow = MutableStateFlow(
                AppSettings(
                    showHiddenFolders = false,
                    hiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.ON_BACKGROUND,
                    requirePrivacyAuth = true,
                    lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
                    showUnlockedLanFolders = true
                )
            )
            val privacyUnlocked = MutableStateFlow(false)
            val mountId = "smb_kestrel04"
            val fs = FakeSmbFileSystem(
                mountId = mountId,
                tree = mapOf(
                    "/SecretLan" to listOf(fakeFile(mountId, "/SecretLan", "private.jpg")),
                    "/FamilyLan" to listOf(fakeFile(mountId, "/FamilyLan", "public.jpg"))
                )
            )
            val repo = LanGalleryRepository(
                dao = dao,
                snapshotCache = snapshotCache,
                settingsFlow = settingsFlow,
                privacyUnlockedFlow = privacyUnlocked,
                isLocalNetworkPermissionGranted = { true },
                resolveFileSystemAndMount = { testMount(mountId) to fs },
                isMountCurrentlyReachable = { true },
                uriParser = ::fakeUri,
                scope = repoScope,
                ioDispatcher = dispatcher
            )

            val secretReg = repo.includeOrUpdateFolder(
                mountId = mountId,
                remotePath = "/SecretLan",
                serverId = mountId,
                protocolLabel = "SMB",
                serverDisplayName = "KESTREL04",
                customDisplayName = "Secret LAN",
                includeSubfolders = false,
                tieToHiddenToggle = true,
                preGenerateThumbnails = false
            )
            yield()

            // Zero-trace while hidden=false: LAN completely vanishes, snapshot file has 0 hidden entries.
            val hiddenOffFolders = repo.observeVisibleLanFolders().first()
            assertTrue(hiddenOffFolders.isEmpty())
            assertFalse(snapshotFile.exists() && snapshotFile.readText().contains("Secret LAN"))
            assertFalse(repo.isRemoteMediaUriPermitted("smb://$mountId/SecretLan/private.jpg"))
            assertFalse(repo.isLanBucketPermitted(LanGalleryIds.albumBucketId(secretReg.folderId, "")))

            val partitionWhenLocked = GallerySectionPartitioner.partition(
                localFolders = listOf(localFolder("1", "Camera")),
                visibleLanFolders = hiddenOffFolders,
                effectiveHiddenUnlocked = false,
                activeFilter = GallerySectionFilter.LAN
            )
            assertFalse(partitionWhenLocked.showSectionSelectorBar)
            assertEquals(listOf(GallerySection.MAIN), partitionWhenLocked.visibleSections)
            assertEquals(GallerySectionFilter.ALL, partitionWhenLocked.effectiveFilter)

            // Unlock privacy + show hidden -> Secret LAN appears and media loads + creates bridge session.
            privacyUnlocked.value = true
            settingsFlow.value = settingsFlow.value.copy(showHiddenFolders = true)
            yield()
            val unlockedFolders = repo.observeVisibleLanFolders().first()
            assertEquals(listOf("Secret LAN"), unlockedFolders.map { it.displayName })
            val secretBucket = LanGalleryIds.albumBucketId(secretReg.folderId, "")
            val loadedItems = repo.observeMediaInLanAlbum(secretBucket, GalleryMediaFilter.ALL, "", GallerySortOption.DATE_DESC).first()
            assertEquals(1, loadedItems.size)
            val session = repo.createViewerSessionForLanAlbum(secretBucket, loadedItems.first().id)
            assertNotNull(session)
            assertNotNull(ExplorerMediaGalleryBridge.getSession(session!!.first))

            // Simulate ON_BACKGROUND auto-hide reset -> RAM cache + viewer session evicted immediately!
            settingsFlow.value = settingsFlow.value.copy(showHiddenFolders = false)
            privacyUnlocked.value = false
            yield()
            assertTrue(repo.observeVisibleLanFolders().first().isEmpty())
            assertTrue(repo.observeVisibleLanMediaItems().first().isEmpty())
            assertNull(ExplorerMediaGalleryBridge.getSession(session.first))

            // Add an untied folder ("Family LAN") and verify policy matrix.
            repo.includeOrUpdateFolder(
                mountId = mountId,
                remotePath = "/FamilyLan",
                serverId = mountId,
                protocolLabel = "SMB",
                serverDisplayName = "KESTREL04",
                customDisplayName = "Family LAN",
                includeSubfolders = false,
                tieToHiddenToggle = false,
                preGenerateThumbnails = false
            )
            yield()
            assertEquals(listOf("Family LAN"), repo.observeVisibleLanFolders().first().map { it.displayName })
            assertTrue(snapshotFile.exists() && snapshotFile.readText().contains("Family LAN"))
            assertFalse(snapshotFile.readText().contains("Secret LAN"))

            // showUnlockedLanFolders = false hides untied folders in PER_FOLDER_SETTING.
            settingsFlow.value = settingsFlow.value.copy(showUnlockedLanFolders = false)
            yield()
            assertTrue(repo.observeVisibleLanFolders().first().isEmpty())

            // TIE_ALL_TO_HIDDEN_TOGGLE requires hidden+unlock even for untied folders.
            settingsFlow.value = settingsFlow.value.copy(
                lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE,
                showUnlockedLanFolders = true,
                showHiddenFolders = false
            )
            yield()
            assertTrue(repo.observeVisibleLanFolders().first().isEmpty())
            privacyUnlocked.value = true
            settingsFlow.value = settingsFlow.value.copy(showHiddenFolders = true)
            yield()
            assertEquals(listOf("Family LAN", "Secret LAN"), repo.observeVisibleLanFolders(sortOption = GallerySortOption.NAME_ASC).first().map { it.displayName })

            // HIDE_ALL_LAN_FOLDERS suppresses everything even when hidden is unlocked.
            settingsFlow.value = settingsFlow.value.copy(lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.HIDE_ALL_LAN_FOLDERS)
            yield()
            assertTrue(repo.observeVisibleLanFolders().first().isEmpty())
            assertFalse(repo.isRemoteMediaUriPermitted("smb://$mountId/FamilyLan/public.jpg"))
        } finally {
            ExplorerMediaGalleryBridge.clearAllForTest()
            repoScope.cancel()
        }
    }

    @Test
    fun threeSectionPartitioning_zeroCrossSectionLeakage() {
        val mainCam = localFolder("1", "Camera", hidden = false)
        val hiddenVault = localFolder("hidden:/vault", "Vault", hidden = true)
        val lanAlbum = GalleryFolder(
            bucketId = "lan:abc123",
            displayName = "NAS Trips",
            relativePath = "SMB • KESTREL04",
            coverUri = fakeUri("smb://smb_kestrel04/Trips"),
            coverIsVideo = false,
            itemCount = 10,
            latestModifiedSec = 50L,
            lanMeta = LanGalleryFolderMeta(
                registrationFolderId = "abc123",
                rootUri = "smb://smb_kestrel04/Trips",
                mountId = "smb_kestrel04",
                albumRemotePath = "/Trips",
                serverId = "smb_kestrel04",
                protocolLabel = "SMB",
                serverDisplayName = "KESTREL04",
                includeSubfolders = false,
                tieToHiddenToggle = false,
                isOfflineCached = false
            )
        )

        val pAll = GallerySectionPartitioner.partition(
            localFolders = listOf(mainCam, hiddenVault),
            visibleLanFolders = listOf(lanAlbum),
            effectiveHiddenUnlocked = true,
            activeFilter = GallerySectionFilter.ALL
        )
        assertTrue(pAll.showSectionSelectorBar)
        assertEquals(listOf(GallerySection.MAIN, GallerySection.HIDDEN, GallerySection.LAN), pAll.visibleSections)
        assertEquals(listOf("1"), pAll.mainFolders.map { it.bucketId })
        assertEquals(listOf("hidden:/vault"), pAll.hiddenFolders.map { it.bucketId })
        assertEquals(listOf("lan:abc123"), pAll.lanFolders.map { it.bucketId })

        val pLanOnly = GallerySectionPartitioner.partition(
            localFolders = listOf(mainCam, hiddenVault),
            visibleLanFolders = listOf(lanAlbum),
            effectiveHiddenUnlocked = false,
            activeFilter = GallerySectionFilter.LAN
        )
        assertEquals(listOf(GallerySection.MAIN, GallerySection.LAN), pLanOnly.visibleSections)
        assertEquals(listOf("lan:abc123"), pLanOnly.filteredFolders.map { it.bucketId })
        assertTrue(pLanOnly.hiddenFolders.isEmpty())
    }

    @Test
    fun offlineUnreachableNas_servesCachedCardWithoutBlockingMain_andLocalLoaderHasNoNetworkFetchers() = runBlocking {
        val dispatcher = Dispatchers.Unconfined
        val repoScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val dao = InMemoryIncludedNetworkGalleryFolderDao()
            val snapshotCache = LanGallerySnapshotCache(File(tempDir.root, LAN_GALLERY_SNAPSHOT_FILE_NAME))
            val settingsFlow = MutableStateFlow(AppSettings(showUnlockedLanFolders = true))
            val mountId = "smb_kestrel04"
            val fs = FakeSmbFileSystem(mountId = mountId, tree = emptyMap(), throwOnList = true)
            dao.upsert(
                IncludedNetworkGalleryFolderEntity(
                    folderId = "cached_1",
                    rootUri = "smb://$mountId/OfflineMedia",
                    mountId = mountId,
                    remotePath = "/OfflineMedia",
                    serverId = mountId,
                    protocolLabel = "SMB",
                    serverDisplayName = "KESTREL04",
                    customDisplayName = "Offline Media",
                    includeSubfolders = false,
                    tieToHiddenToggle = false,
                    addedAtMs = 1L,
                    lastSyncedAtMs = 1_700_000_000_000L,
                    cachedItemCount = 77,
                    cachedSubfolderCount = 0,
                    cachedCoverRelativePath = "/OfflineMedia/cover.jpg",
                    cachedCoverIsVideo = false,
                    cachedCoverSizeBytes = 1000L,
                    cachedCoverModifiedMs = 1_700_000_000_000L,
                    cachedAlbumsJson = ""
                )
            )
            val repo = LanGalleryRepository(
                dao = dao,
                snapshotCache = snapshotCache,
                settingsFlow = settingsFlow,
                privacyUnlockedFlow = MutableStateFlow(true),
                isLocalNetworkPermissionGranted = { false },
                resolveFileSystemAndMount = { testMount(mountId) to fs },
                isMountCurrentlyReachable = { false },
                uriParser = ::fakeUri,
                scope = repoScope,
                ioDispatcher = dispatcher
            )
            repo.refreshAllVisible()
            yield()
            val cards = repo.observeVisibleLanFolders().first()
            assertEquals(1, cards.size)
            assertEquals(77, cards.first().itemCount)
            assertTrue(cards.first().lanMeta?.isOfflineCached == true)
            assertNotNull(cards.first().explorerThumbRequest)

            // Verify local gallery WideFormatImageLoader does not register Explorer or HTTP network fetchers.
            val loaderSource = File("src/main/java/com/danielsapps/suite1337/core/gallery/WideFormatImageLoader.kt")
                .let { if (it.exists()) it else File("app/src/main/java/com/danielsapps/suite1337/core/gallery/WideFormatImageLoader.kt") }
                .readText(Charsets.UTF_8)
            assertFalse("Local gallery loader must not register ExplorerThumbnailCoilFetcher", loaderSource.contains("ExplorerThumbnailCoilFetcher"))
            assertFalse("Local gallery loader must not register OkHttpNetworkFetcherFactory", loaderSource.contains("OkHttpNetworkFetcherFactory"))
            // Verify default create(...) branch has no network fetcher wired directly.
            val createBlock = loaderSource.substringAfter("fun create(").substringBefore("return ImageLoader.Builder")
            assertTrue(createBlock.contains("immichApiClient: ImmichApiClient? = null"))
        } finally {
            repoScope.cancel()
        }
    }
}
