package com.danielsapps.suite1337.core.gallery

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.TestUriSupport
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.lan.LAN_GALLERY_SNAPSHOT_FILE_NAME
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryFolderMeta
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryIds
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository
import com.danielsapps.suite1337.core.gallery.lan.LanGallerySnapshotCache
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.registerAppSettingsDataStoreForTest
import com.danielsapps.suite1337.data.local.InMemoryIncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.ui.gallery.FolderDetailViewModel
import com.danielsapps.suite1337.ui.gallery.GalleryViewModel
import com.danielsapps.suite1337.ui.viewer.MediaViewerViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneOffset
import java.util.Locale
import kotlin.random.Random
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GallerySortViewerAndFastScrollTest {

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
        override fun getSystemService(name: String): Any? = null
    }

    private fun fakeUri(raw: String): Uri = TestUriSupport.parse(raw)

    @After
    fun tearDown() {
        GalleryViewerSessionBridge.clearAllForTest()
        ExplorerMediaGalleryBridge.clearAllForTest()
        ViewerReturnScrollCoordinator.Default.clearAll()
    }

    private fun mediaItem(
        id: String,
        name: String,
        uriStr: String,
        sizeBytes: Long = 1024L,
        width: Int = 1920,
        height: Int = 1080,
        dateModifiedSec: Long = 0L,
        dateModifiedMs: Long = 0L,
        dateTakenMs: Long = 0L,
        bucketId: String = "cam",
        bucketName: String = "Camera",
        isHidden: Boolean = false
    ): GalleryMediaItem = GalleryMediaItem(
        id = id,
        mediaStoreId = if (isHidden) null else 1L,
        uri = fakeUri(uriStr),
        displayName = name,
        mimeType = "image/jpeg",
        extension = "jpg",
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        durationMs = 0L,
        dateModifiedSec = dateModifiedSec,
        dateTakenMs = dateTakenMs,
        bucketId = bucketId,
        bucketName = bucketName,
        relativePath = if (isHidden) "Vault/Hidden/" else "DCIM/Camera/",
        isVideo = false,
        isHiddenFile = isHidden,
        mediaFamily = MediaFamily.IMAGE,
        dateModifiedMs = dateModifiedMs
    )

    private fun smbDir(mountId: String, parent: String, name: String, modMs: Long): ExplorerNode =
        ExplorerEntry.createListed(
            parentUri = ExplorerEntry.buildParentUri(ExplorerProviderType.SMB, mountId, parent),
            parentPath = parent,
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            name = name,
            sizeBytes = 0L,
            modifiedMs = modMs,
            isDirectory = true,
            isHidden = false
        )

    private fun smbFile(
        mountId: String,
        parent: String,
        name: String,
        size: Long,
        modMs: Long
    ): ExplorerNode = ExplorerEntry.createListed(
        parentUri = ExplorerEntry.buildParentUri(ExplorerProviderType.SMB, mountId, parent),
        parentPath = parent,
        mountId = mountId,
        providerType = ExplorerProviderType.SMB,
        name = name,
        sizeBytes = size,
        modifiedMs = modMs,
        isDirectory = false,
        isHidden = false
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

    // ---- Suite (a): GallerySortComparators across all 5 fields in ASC & DESC ----

    @Test
    fun `comparators normalize mixed epoch seconds and millis handle fallbacks natural names and tie-break deterministically`() {
        assertEquals(0L, GallerySortComparators.normalizeEpochMs(0L))
        assertEquals(1_700_000_000_000L, GallerySortComparators.normalizeEpochMs(1_700_000_000L))
        assertEquals(1_700_000_000_456L, GallerySortComparators.normalizeEpochMs(1_700_000_000_456L))

        val items = listOf(
            // 10-digit epoch-seconds MediaStore row with dateTakenMs == 0L -> falls back to dateModifiedMs (1_700_000_200_000)
            mediaItem(
                id = "ms_sec", name = "IMG_10.jpg", uriStr = "content://media/1",
                sizeBytes = 5_000L, width = 1000, height = 1000,
                dateModifiedSec = 1_700_000_200L, dateTakenMs = 0L
            ),
            // 13-digit ms local .nomedia row with explicit earlier dateTakenMs (1_700_000_100_000) and newer modMs (1_700_000_400_000)
            mediaItem(
                id = "nomedia_ms", name = "img_2.jpg", uriStr = "file:///storage/emulated/0/Vault/img_2.jpg",
                sizeBytes = 5_000L, width = 4000, height = 3000,
                dateModifiedSec = 1_700_000_400L, dateModifiedMs = 1_700_000_400_000L, dateTakenMs = 1_700_000_100_000L,
                isHidden = true
            ),
            // SMB row with dateModifiedSec == 0L -> falls back to dateTakenMs (1_700_000_300_000)
            mediaItem(
                id = "smb_taken", name = "IMG_1.jpg", uriStr = "smb://KESTREL04/Media/IMG_1.jpg",
                sizeBytes = 9_000L, width = 2000, height = 1500,
                dateModifiedSec = 0L, dateModifiedMs = 0L, dateTakenMs = 1_700_000_300_000L
            ),
            // Identical timestamp, size, resolution & name as smb_dup_b except URI -> must tie-break deterministically by URI
            mediaItem(
                id = "tie_a", name = "IMG_3.jpg", uriStr = "smb://KESTREL04/Media/a/IMG_3.jpg",
                sizeBytes = 1_000L, width = 800, height = 600,
                dateModifiedMs = 1_700_000_050_000L, dateTakenMs = 1_700_000_050_000L
            ),
            mediaItem(
                id = "tie_b", name = "IMG_3.jpg", uriStr = "smb://KESTREL04/Media/b/IMG_3.jpg",
                sizeBytes = 1_000L, width = 800, height = 600,
                dateModifiedMs = 1_700_000_050_000L, dateTakenMs = 1_700_000_050_000L
            )
        )

        val expectedByOption = mapOf(
            GallerySortOption.DATE_TAKEN_DESC to listOf("smb_taken", "ms_sec", "nomedia_ms", "tie_a", "tie_b"),
            GallerySortOption.DATE_TAKEN_ASC to listOf("tie_a", "tie_b", "nomedia_ms", "ms_sec", "smb_taken"),
            GallerySortOption.DATE_DESC to listOf("nomedia_ms", "smb_taken", "ms_sec", "tie_a", "tie_b"),
            GallerySortOption.DATE_ASC to listOf("tie_a", "tie_b", "ms_sec", "smb_taken", "nomedia_ms"),
            GallerySortOption.NAME_ASC to listOf("smb_taken", "nomedia_ms", "tie_a", "tie_b", "ms_sec"),
            GallerySortOption.NAME_DESC to listOf("ms_sec", "tie_a", "tie_b", "nomedia_ms", "smb_taken"),
            GallerySortOption.SIZE_DESC to listOf("smb_taken", "ms_sec", "nomedia_ms", "tie_a", "tie_b"),
            GallerySortOption.SIZE_ASC to listOf("tie_a", "tie_b", "nomedia_ms", "ms_sec", "smb_taken"),
            GallerySortOption.RESOLUTION_DESC to listOf("nomedia_ms", "smb_taken", "ms_sec", "tie_a", "tie_b"),
            GallerySortOption.RESOLUTION_ASC to listOf("tie_a", "tie_b", "ms_sec", "smb_taken", "nomedia_ms")
        )

        val rng = Random(42)
        for ((option, expectedIds) in expectedByOption) {
            repeat(5) {
                val shuffled = items.shuffled(rng)
                val sortedIds = GallerySortComparators.sortMediaItems(shuffled, option).map { it.id }
                assertEquals("Mismatch for $option", expectedIds, sortedIds)
            }
        }
    }

    @Test
    fun `folder sorting keeps favorites and pinned first and subfolder rollup aggregates latestModifiedMs and totalSizeBytes`() {
        val fav = GalleryFolder(
            bucketId = MediaStoreRepository.FAVORITES_BUCKET_ID,
            displayName = "Favorites", relativePath = "Virtual/",
            coverUri = fakeUri(""), coverIsVideo = false,
            itemCount = 2, latestModifiedSec = 100L, isPinned = true, isVirtualFavorites = true,
            totalSizeBytes = 200L, latestModifiedMs = 100_000L
        )
        val pinned = GalleryFolder(
            bucketId = "b_pin", displayName = "Zeta", relativePath = "DCIM/Zeta/",
            coverUri = fakeUri(""), coverIsVideo = false,
            itemCount = 1, latestModifiedSec = 200L, isPinned = true,
            totalSizeBytes = 500L, latestModifiedMs = 200_000L
        )
        val f2 = GalleryFolder(
            bucketId = "b_2", displayName = "Album 2", relativePath = "Photos/Album 2/",
            coverUri = fakeUri(""), coverIsVideo = false,
            itemCount = 5, latestModifiedSec = 300L,
            totalSizeBytes = 4_000L, latestModifiedMs = 300_500L
        )
        val f10 = GalleryFolder(
            bucketId = "b_10", displayName = "Album 10", relativePath = "Photos/Album 10/",
            coverUri = fakeUri(""), coverIsVideo = false,
            itemCount = 10, latestModifiedSec = 400L,
            totalSizeBytes = 2_000L, latestModifiedMs = 400_900L
        )
        val mixed = listOf(f10, pinned, f2, fav)
        assertEquals(
            listOf(MediaStoreRepository.FAVORITES_BUCKET_ID, "b_pin", "b_2", "b_10"),
            GallerySortComparators.sortFolders(mixed, GallerySortOption.NAME_ASC).map { it.bucketId }
        )
        assertEquals(
            listOf(MediaStoreRepository.FAVORITES_BUCKET_ID, "b_pin", "b_2", "b_10"),
            GallerySortComparators.sortFolders(mixed, GallerySortOption.SIZE_DESC).map { it.bucketId }
        )
        assertEquals(
            listOf(MediaStoreRepository.FAVORITES_BUCKET_ID, "b_pin", "b_10", "b_2"),
            GallerySortComparators.sortFolders(mixed, GallerySortOption.DATE_DESC).map { it.bucketId }
        )

        val l2 = GalleryFolder(
            bucketId = "b_l2", displayName = "L2", relativePath = "Archive/L1/L2/",
            coverUri = fakeUri("content://media/l2.jpg"), coverIsVideo = false,
            itemCount = 4, latestModifiedSec = 1_700_000_100L,
            totalSizeBytes = 10_000L, latestModifiedMs = 1_700_000_100_250L
        )
        val l3 = GalleryFolder(
            bucketId = "b_l3", displayName = "L3", relativePath = "Archive/L1/L2/L3/",
            coverUri = fakeUri("content://media/l3.jpg"), coverIsVideo = false,
            itemCount = 6, latestModifiedSec = 1_700_000_200L,
            totalSizeBytes = 25_000L, latestModifiedMs = 1_700_000_200_750L
        )
        val grouped = GallerySubfolderGroupingEngine.group(
            listOf(l2, l3), collapseNestedSubfolders = true, maxDepth = 1, uriParser = ::fakeUri
        )
        assertEquals(1, grouped.topLevel.size)
        assertEquals(35_000L, grouped.topLevel.first().totalSizeBytes)
        assertEquals(1_700_000_200_750L, grouped.topLevel.first().latestModifiedMs)
    }

    // ---- Suite (b): Main, Hidden (.nomedia), and LAN grid-to-viewer lockstep parity ----

    @Test
    fun `main hidden and LAN grids stay in exact lockstep with MediaViewerViewModel and ExplorerMediaGalleryBridge`() = runBlocking {
        val dsDir = tempDir.newFolder("lockstep_ds")
        val ctx = TestAppContext(dsDir, dsDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ExplorerMediaGalleryBridge.uriParserOverrideForTest = ::fakeUri
        try {
            val ds = PreferenceDataStoreFactory.create(scope = scope) { File(dsDir, "lockstep.preferences_pb") }
            registerAppSettingsDataStoreForTest(ctx, ds)
            val appSettings = AppSettingsPreferences(ctx)
            val filterPrefs = GalleryFilterPreferences(appSettings)

            // Deliberately return unsorted/reversed items from MediaStoreRepository to prove an active
            // session is never overwritten by a default-sorted repository query.
            val mainRaw = listOf(
                mediaItem("m_10", "IMG_10.jpg", "content://media/10", sizeBytes = 2000L, dateModifiedSec = 1_700_000_100L, dateTakenMs = 1_700_000_100_000L),
                mediaItem("m_2", "IMG_2.jpg", "content://media/2", sizeBytes = 9000L, dateModifiedSec = 1_700_000_300L, dateTakenMs = 1_700_000_300_000L),
                mediaItem("m_1", "IMG_1.jpg", "content://media/1", sizeBytes = 5000L, dateModifiedSec = 1_700_000_200L, dateTakenMs = 1_700_000_200_000L)
            )
            val hiddenBucket = "${MediaStoreRepository.HIDDEN_BUCKET_PREFIX}/storage/emulated/0/Vault"
            val hiddenRaw = listOf(
                mediaItem("h_10", "SEC_10.jpg", "file:///storage/emulated/0/Vault/SEC_10.jpg", sizeBytes = 1000L, dateModifiedMs = 1_700_000_500_000L, bucketId = hiddenBucket, isHidden = true),
                mediaItem("h_2", "SEC_2.jpg", "file:///storage/emulated/0/Vault/SEC_2.jpg", sizeBytes = 8000L, dateModifiedMs = 1_700_000_700_000L, bucketId = hiddenBucket, isHidden = true),
                mediaItem("h_1", "SEC_1.jpg", "file:///storage/emulated/0/Vault/SEC_1.jpg", sizeBytes = 4000L, dateModifiedMs = 1_700_000_600_000L, bucketId = hiddenBucket, isHidden = true)
            )
            val repo = MediaStoreRepository(
                context = ctx,
                preferences = filterPrefs,
                appSettingsPreferences = appSettings,
                mediaItemsLoaderOverride = { mainRaw.reversed() + hiddenRaw.reversed() }
            )

            val mountId = "smb_extra_kestrel04"
            val albumPath = "/Photos/Trip"
            val lanNodes = listOf(
                smbDir(mountId, albumPath, "SubA", 1_700_000_900_000L),
                smbDir(mountId, albumPath, "SubB", 1_700_000_901_000L),
                smbDir(mountId, albumPath, "SubC", 1_700_000_902_000L),
                smbFile(mountId, albumPath, "LAN_10.jpg", 3_000L, 1_700_000_100_000L),
                smbFile(mountId, albumPath, "LAN_2.jpg", 9_000L, 1_700_000_300_000L),
                smbFile(mountId, albumPath, "LAN_1.jpg", 6_000L, 1_700_000_200_000L)
            )
            val fs = FakeSmbFs(mountId, mapOf(albumPath to lanNodes))
            val mount = ExplorerMount(mountId, "KESTREL04", "192.168.47.182", ExplorerProviderType.SMB, "/")
            val lanRepo = LanGalleryRepository(
                dao = InMemoryIncludedNetworkGalleryFolderDao(),
                snapshotCache = LanGallerySnapshotCache(File(dsDir, LAN_GALLERY_SNAPSHOT_FILE_NAME)),
                settingsFlow = appSettings.settingsFlow,
                privacyUnlockedFlow = MutableStateFlow(true),
                isLocalNetworkPermissionGranted = { true },
                resolveFileSystemAndMount = { mount to fs },
                isMountCurrentlyReachable = { true },
                uriParser = ::fakeUri,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                canonicalServerLabelProvider = { "KESTREL04" }
            )
            val reg = lanRepo.includeOrUpdateFolder(
                mountId = mountId, remotePath = albumPath, serverId = mountId,
                protocolLabel = "SMB", serverDisplayName = "KESTREL04",
                customDisplayName = "Trip", includeSubfolders = true,
                tieToHiddenToggle = false, preGenerateThumbnails = false
            )
            val lanBucketId = LanGalleryIds.albumBucketId(reg.folderId, "")

            val leadingSubfolderCount = 3
            val sorts = listOf(GallerySortOption.NAME_ASC, GallerySortOption.DATE_TAKEN_DESC, GallerySortOption.SIZE_DESC)

            for (sortOpt in sorts) {
                appSettings.setSortOption(sortOpt)

                // MAIN
                val sortedMain = GallerySortComparators.sortMediaItems(mainRaw, sortOpt)
                val tappedMainIdx = 1
                GalleryViewerSessionBridge.publishSession(
                    sessionKey = "cam",
                    sourceScopeKey = "gallery:folder:cam",
                    items = sortedMain,
                    tappedItemUri = sortedMain[tappedMainIdx].uri.toString(),
                    tappedItemId = sortedMain[tappedMainIdx].id,
                    sortOption = sortOpt
                )
                val mainVm = MediaViewerViewModel(
                    appContext = ctx, bucketId = "cam", repository = repo,
                    fileOperations = GalleryFileOperations(ctx), inspector = MediaInspector(ctx),
                    settingsPreferences = appSettings, coroutineScopeOverride = scope
                )
                val mainCollectJob = scope.launch { mainVm.uiState.collect {} }
                withTimeout(2_000L) { while (mainVm.uiState.value.items.size != sortedMain.size) delay(10L) }
                assertEquals(sortedMain.map { it.uri.toString() }, mainVm.uiState.value.items.map { it.uri.toString() })
                assertEquals(tappedMainIdx, mainVm.resolveInitialPage(mainVm.uiState.value.items, sortedMain[tappedMainIdx].id))
                mainCollectJob.cancel()

                // HIDDEN (.nomedia)
                val sortedHidden = GallerySortComparators.sortMediaItems(hiddenRaw, sortOpt)
                val tappedHiddenIdx = 2
                GalleryViewerSessionBridge.publishSession(
                    sessionKey = hiddenBucket,
                    sourceScopeKey = "gallery:folder:$hiddenBucket",
                    items = sortedHidden,
                    tappedItemUri = sortedHidden[tappedHiddenIdx].uri.toString(),
                    tappedItemId = sortedHidden[tappedHiddenIdx].id,
                    sortOption = sortOpt
                )
                val hiddenVm = MediaViewerViewModel(
                    appContext = ctx, bucketId = hiddenBucket, repository = repo,
                    fileOperations = GalleryFileOperations(ctx), inspector = MediaInspector(ctx),
                    settingsPreferences = appSettings, coroutineScopeOverride = scope
                )
                assertEquals(sortedHidden.map { it.uri.toString() }, hiddenVm.initialItemsSnapshot().map { it.uri.toString() })
                assertEquals(tappedHiddenIdx, hiddenVm.resolveInitialPage(hiddenVm.initialItemsSnapshot(), sortedHidden[tappedHiddenIdx].id))

                // LAN (smb://KESTREL04/...) with S=3 leading TOP_GRID_TILES subfolders excluded from pager
                val lanItems = withTimeout(3_000L) {
                    lanRepo.observeMediaInLanAlbum(lanBucketId, GalleryMediaFilter.ALL, "", sortOpt)
                        .first { it.size == 3 }
                }
                val tappedLanIdx = 1
                val sessionPair = lanRepo.createViewerSessionForLanAlbum(
                    bucketId = lanBucketId,
                    tappedItemId = lanItems[tappedLanIdx].id,
                    sortedMediaItems = lanItems,
                    sortOption = sortOpt
                )
                assertNotNull(sessionPair)
                val (sessionId, initialItemId) = sessionPair!!
                val lanVm = MediaViewerViewModel(
                    appContext = ctx, bucketId = sessionId, repository = repo,
                    fileOperations = GalleryFileOperations(ctx), inspector = MediaInspector(ctx),
                    settingsPreferences = appSettings, coroutineScopeOverride = scope
                )
                val snap = lanVm.initialItemsSnapshot()
                assertEquals(3, snap.size)
                assertEquals(lanItems.map { it.uri.toString() }, snap.map { it.uri.toString() })
                assertEquals(tappedLanIdx, lanVm.resolveInitialPage(snap, initialItemId))

                // Swipe to last item & verify return scroll routes through LAN alias (+S=3 leading tiles offset).
                ViewerReturnScrollCoordinator.Default.recordViewerOpen(
                    scopeKey = "gallery:folder:$lanBucketId",
                    index = 0, offsetPx = 0,
                    visibleItemIds = listOf(lanItems[0].id),
                    openedItemId = lanItems[tappedLanIdx].id
                )
                lanVm.notifyViewerPageSettled(snap[2])
                lanVm.notifyViewerClosing(snap[2])
                val resolvedReturn = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
                    scopeKey = "gallery:folder:$lanBucketId",
                    currentItemIds = lanItems.map { it.id },
                    maxGridSlotIndex = FolderDetailGridIndexMapper.totalGridSlotCount(lanItems.size, leadingSubfolderCount) - 1,
                    itemIndexToGridSlot = { idx -> FolderDetailGridIndexMapper.mediaIndexToGridIndex(idx, leadingSubfolderCount) }
                )
                assertNotNull(resolvedReturn)
                assertEquals(leadingSubfolderCount + 2, resolvedReturn!!.index)
                ExplorerMediaGalleryBridge.releaseSession(sessionId)
            }

            // Re-index ExplorerMediaGalleryBridge primitive IntArray in-place & remove entry cleanly.
            val unsortedNodes = lanNodes.filter { !it.isDirectory }
            val reindexSession = ExplorerMediaGalleryBridge.createSession(
                sourceTabId = "tab_reindex", mountId = mountId, folderPath = albumPath,
                folderNodes = unsortedNodes, tappedNode = unsortedNodes.first(),
                hasNomediaSentinel = false,
                sortComparator = GallerySortComparators.nodeComparator(GallerySortOption.NAME_ASC),
                alreadySorted = false
            )!!
            assertEquals(listOf("LAN_1.jpg", "LAN_2.jpg", "LAN_10.jpg"), reindexSession.lazyMediaItems.map { it.displayName })
            ExplorerMediaGalleryBridge.reindexSession(
                reindexSession.sessionId,
                GallerySortComparators.nodeComparator(GallerySortOption.SIZE_DESC),
                anchorEntryName = "LAN_10.jpg"
            )
            assertEquals(listOf("LAN_2.jpg", "LAN_1.jpg", "LAN_10.jpg"), reindexSession.lazyMediaItems.map { it.displayName })
            assertEquals(2, reindexSession.initialIndex)
            ExplorerMediaGalleryBridge.recordEntryRemoved(reindexSession.sessionId, "LAN_1.jpg")
            assertEquals(listOf("LAN_2.jpg", "LAN_10.jpg"), reindexSession.lazyMediaItems.map { it.displayName })
        } finally {
            scope.cancel()
            ExplorerMediaGalleryBridge.uriParserOverrideForTest = null
        }
    }

    // ---- Suite (c): Fast-scroll pill formatting, thumb math, scroll-to-top reset & coordinator invalidation ----

    @Test
    fun `fast scroll pill formatting viewport math and sort change reset work accurately`() = runBlocking {
        val sampleDateMs = 1_760_553_045_000L // Oct 2025 UTC
        val photo = mediaItem(
            id = "p1", name = "sunset.jpg", uriStr = "content://media/1",
            sizeBytes = 5_242_880L, width = 4032, height = 3024,
            dateModifiedMs = sampleDateMs, dateTakenMs = sampleDateMs
        )
        val digitNamed = mediaItem(id = "p2", name = "2026_note.jpg", uriStr = "content://media/2")
        val unknownDims = mediaItem(id = "p3", name = "unknown.jpg", uriStr = "content://media/3", width = 0, height = 0, dateModifiedSec = 0L, dateTakenMs = 0L)

        assertEquals("Oct 2025", GalleryFastScrollFormatter.formatMediaPillLabel(photo, GallerySortField.DATE_TAKEN, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("Oct 2025", GalleryFastScrollFormatter.formatMediaPillLabel(photo, GallerySortField.DATE_MODIFIED, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("S", GalleryFastScrollFormatter.formatMediaPillLabel(photo, GallerySortField.NAME, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("#", GalleryFastScrollFormatter.formatMediaPillLabel(digitNamed, GallerySortField.NAME, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("5.0 MB", GalleryFastScrollFormatter.formatMediaPillLabel(photo, GallerySortField.FILE_SIZE, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("4032×3024", GalleryFastScrollFormatter.formatMediaPillLabel(photo, GallerySortField.RESOLUTION, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("?", GalleryFastScrollFormatter.formatMediaPillLabel(unknownDims, GallerySortField.RESOLUTION, "?", Locale.US, ZoneOffset.UTC))

        val folder = GalleryFolder(
            bucketId = "f1", displayName = "trips", relativePath = "DCIM/trips/",
            coverUri = fakeUri(""), coverIsVideo = false,
            itemCount = 42, latestModifiedSec = 0L,
            totalSizeBytes = 250L * 1024L * 1024L, latestModifiedMs = sampleDateMs
        )
        assertEquals("Oct 2025", GalleryFastScrollFormatter.formatFolderPillLabel(folder, GallerySortField.DATE_MODIFIED, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("T", GalleryFastScrollFormatter.formatFolderPillLabel(folder, GallerySortField.NAME, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("250 MB", GalleryFastScrollFormatter.formatFolderPillLabel(folder, GallerySortField.FILE_SIZE, "?", Locale.US, ZoneOffset.UTC))
        assertEquals("42", GalleryFastScrollFormatter.formatFolderPillLabel(folder, GallerySortField.RESOLUTION, "?", Locale.US, ZoneOffset.UTC))

        // Viewport fraction <-> drag index round-trip with S=3 leading subfolder tiles + 50 media items
        val totalSlots = 53
        val visibleCount = 12
        val fracMid = GalleryFastScrollFormatter.scrollFractionForViewport(20, visibleCount, totalSlots)
        assertEquals(20, GalleryFastScrollFormatter.targetScrollIndexForDrag(fracMid, visibleCount, totalSlots))
        assertEquals(totalSlots - 1, GalleryFastScrollFormatter.targetScrollIndexForDrag(1f, visibleCount, totalSlots))
        assertEquals(0, GalleryFastScrollFormatter.targetScrollIndexForDrag(0f, visibleCount, totalSlots))

        // GallerySortScrollResetTracker resets on sort change & subsequent async list reorder, cancelled on user scroll
        val tracker = GallerySortScrollResetTracker(GallerySortOption.DATE_DESC)
        assertFalse(tracker.onSortOptionObserved(GallerySortOption.DATE_DESC, nowMs = 100L))
        assertTrue(tracker.onSortOptionObserved(GallerySortOption.NAME_ASC, nowMs = 100L))
        assertTrue(tracker.onListOrderChanged(nowMs = 250L))
        assertFalse(tracker.onListOrderChanged(nowMs = 300L))
        assertTrue(tracker.onSortOptionObserved(GallerySortOption.SIZE_DESC, nowMs = 400L))
        tracker.onUserScrollStarted()
        assertFalse(tracker.onListOrderChanged(nowMs = 450L))

        // ViewModels clear "gallery:*" scroll snapshots on sort change while preserving non-gallery scopes
        val dsDir = tempDir.newFolder("reset_ds")
        val ctx = TestAppContext(dsDir, dsDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(scope = scope) { File(dsDir, "reset.preferences_pb") }
            registerAppSettingsDataStoreForTest(ctx, ds)
            val appSettings = AppSettingsPreferences(ctx)
            val filterPrefs = GalleryFilterPreferences(appSettings)
            val repo = MediaStoreRepository(ctx, filterPrefs, appSettings, mediaItemsLoaderOverride = { emptyList() })

            val coord = ViewerReturnScrollCoordinator.Default
            coord.recordLiveScroll("gallery:folders", 12, 40, listOf("cam"), totalItemCount = 50)
            coord.recordLiveScroll("gallery:folder:cam", 30, 88, listOf("m1"), totalItemCount = 100)
            coord.recordLiveScroll("immich:timeline", 19, 25, listOf("im1"), totalItemCount = 80)

            val galleryVm = GalleryViewModel(
                repository = repo, preferences = filterPrefs,
                fileOperations = GalleryFileOperations(ctx),
                settingsPreferences = appSettings, coroutineScopeOverride = scope
            )
            galleryVm.setSortOption(GallerySortOption.NAME_ASC)
            assertEquals(0 to 0, coord.peekInitialScroll("gallery:folders"))
            assertEquals(0 to 0, coord.peekInitialScroll("gallery:folder:cam"))
            assertEquals(19 to 25, coord.peekInitialScroll("immich:timeline"))

            coord.recordLiveScroll("gallery:folder:cam", 22, 16, listOf("m2"), totalItemCount = 100)
            val detailVm = FolderDetailViewModel(
                bucketId = "cam", folderName = "Camera", repository = repo,
                preferences = filterPrefs, fileOperations = GalleryFileOperations(ctx),
                settingsPreferences = appSettings, coroutineScopeOverride = scope
            )
            detailVm.setSortOption(GallerySortOption.SIZE_DESC)
            assertEquals(0 to 0, coord.peekInitialScroll("gallery:folder:cam"))
            assertEquals(19 to 25, coord.peekInitialScroll("immich:timeline"))
        } finally {
            scope.cancel()
        }
    }
}
