package com.danielsapps.suite1337

import android.net.TestUriSupport
import android.net.Uri
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.gallery.FolderDetailGridIndexMapper
import com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GallerySubfolderGroupingEngine
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryFolderMeta
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryIds
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsKeys
import com.danielsapps.suite1337.core.settings.AppSettingsPrefsCodec
import com.danielsapps.suite1337.core.settings.HistoryRetentionPolicy
import com.danielsapps.suite1337.core.transfer.TransferConversionHistoryManager
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryCategory
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryFilterState
import com.danielsapps.suite1337.core.transfer.UnifiedHistorySource
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryStatus
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.InMemoryActivityHistoryDao
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.danielsapps.suite1337.ui.transfer.QueueHubTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MilestoneV110GalleryAndUnifiedHubTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeUri(raw: String): Uri = TestUriSupport.parse(raw)

    // ---- Suite (a): Version bump, BUILD_STAMP_UTC, preferences & .1337backup v2 round-trip ----

    @Test
    fun versionNameIs110AndBuildStampIsNonBlank() {
        assertEquals("1.1.0", BuildConfig.VERSION_NAME)
        assertTrue("BUILD_STAMP_UTC must be non-blank", BuildConfig.BUILD_STAMP_UTC.isNotBlank())
    }

    @Test
    fun preferencesAndBackupV2RoundTripAndMigrateLegacyIds() {
        val prefs = mutablePreferencesOf(
            AppSettingsKeys.keySubfolderGroupingMaxDepth to 3,
            AppSettingsKeys.keyFolderDetailSubfolderLayout to FolderDetailSubfolderLayout.HORIZONTAL_STRIP.name,
            AppSettingsKeys.keySaveTransferConversionHistory to false,
            AppSettingsKeys.keyExcludePrivateHiddenFromHistory to false,
            AppSettingsKeys.keyTransferHistoryRetentionDays to 7,
            AppSettingsKeys.keyDefaultStartDestination to DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS,
            AppSettingsKeys.keyDrawerSectionOrder to AppSettingsPrefsCodec.serializeOrderedList(
                listOf("gallery", "activity_quotas", "batch_queue", "edit_history", "settings")
            ),
            AppSettingsKeys.keyHiddenFeatures to setOf(DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS)
        )
        val mapped = AppSettingsPrefsCodec.mapPreferences(prefs)
        assertEquals(3, mapped.subfolderGroupingMaxDepth)
        assertEquals(FolderDetailSubfolderLayout.HORIZONTAL_STRIP, mapped.folderDetailSubfolderLayout)
        assertFalse(mapped.saveTransferConversionHistory)
        assertFalse(mapped.excludePrivateHiddenFromHistory)
        assertEquals(HistoryRetentionPolicy.DAYS_7, mapped.historyRetentionPolicy)
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, mapped.defaultStartDestination)
        assertEquals(
            listOf("gallery", DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, "settings"),
            mapped.drawerSectionOrder
        )
        assertTrue(AppFeature.TRANSFERS_QUEUE.id in mapped.hiddenFeatureIds)
        assertFalse(DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS in mapped.hiddenFeatureIds)

        val encoded = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(exportedAtEpochMs = 1_750_000_000_000L, appSettings = mapped)
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)!!.appSettings
        assertEquals(3, decoded.subfolderGroupingMaxDepth)
        assertEquals(FolderDetailSubfolderLayout.HORIZONTAL_STRIP, decoded.folderDetailSubfolderLayout)
        assertFalse(decoded.saveTransferConversionHistory)
        assertFalse(decoded.excludePrivateHiddenFromHistory)
        assertEquals(DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE, decoded.defaultStartDestination)
    }

    // ---- Suite (b): GallerySubfolderGroupingEngine across Main, Hidden, and LAN ----

    @Test
    fun mainFoldersGroupByDepth0To3AndFlatMode() {
        val rootWithLoose = localFolder("b_root", "Root", "Photos/", count = 2, cover = "content://media/root.jpg")
        val l1Empty = localFolder("b_l1", "L1", "Photos/L1/", count = 0, cover = "")
        val l2 = localFolder("b_l2", "L2", "Photos/L1/L2/", count = 4, cover = "content://media/l2.jpg")
        val l3 = localFolder("b_l3", "L3", "Photos/L1/L2/L3/", count = 6, cover = "content://media/l3.jpg")
        val all = listOf(rootWithLoose, l1Empty, l2, l3)

        // Flat mode
        val flat = GallerySubfolderGroupingEngine.group(all, collapseNestedSubfolders = false, maxDepth = 1, uriParser = ::fakeUri)
        assertEquals(4, flat.topLevel.size)

        // Depth 0: only Root card with rolled-up count 2 + 4 + 6 = 12
        val d0 = GallerySubfolderGroupingEngine.group(all, collapseNestedSubfolders = true, maxDepth = 0, uriParser = ::fakeUri)
        assertEquals(1, d0.topLevel.size)
        assertEquals("Root", d0.topLevel.first().displayName)
        assertEquals(12, d0.topLevel.first().itemCount)
        assertEquals(2, d0.topLevel.first().groupedSubfolderCount)

        // Depth 1 (Default): Root shows direct count (2), L1 synthesized with 4 + 6 = 10 & fallback cover from L2
        val d1 = GallerySubfolderGroupingEngine.group(all, collapseNestedSubfolders = true, maxDepth = 1, uriParser = ::fakeUri)
        assertEquals(2, d1.topLevel.size)
        val rootCard = d1.topLevel.first { it.displayName == "Root" }
        val l1Card = d1.topLevel.first { it.displayName == "L1" }
        assertEquals(2, rootCard.itemCount)
        assertEquals(0, rootCard.groupedSubfolderCount)
        assertEquals(10, l1Card.itemCount)
        assertEquals(2, l1Card.groupedSubfolderCount)
        assertEquals("content://media/l2.jpg", l1Card.coverUri.toString())
        // Drill-down: L1 -> L2 -> L3
        val insideL1 = d1.childrenByParent[l1Card.bucketId].orEmpty()
        assertEquals(listOf("L2"), insideL1.map { it.displayName })
        assertEquals(10, insideL1.first().itemCount)
        val insideL2 = d1.childrenByParent[insideL1.first().bucketId].orEmpty()
        assertEquals(listOf("L3"), insideL2.map { it.displayName })
        assertEquals(6, insideL2.first().itemCount)

        // Empty 0-direct-item root omitted at depth 1
        val noLoose = listOf(l2, l3)
        val d1NoRoot = GallerySubfolderGroupingEngine.group(noLoose, collapseNestedSubfolders = true, maxDepth = 1, uriParser = ::fakeUri)
        assertEquals(listOf("L1"), d1NoRoot.topLevel.map { it.displayName })
        assertEquals(10, d1NoRoot.topLevel.first().itemCount)

        // Depth 2: Root(2), L2(4+6=10); L1 omitted because 0 direct media
        val d2 = GallerySubfolderGroupingEngine.group(all, collapseNestedSubfolders = true, maxDepth = 2, uriParser = ::fakeUri)
        assertEquals(setOf("Root", "L2"), d2.topLevel.map { it.displayName }.toSet())
        assertEquals(10, d2.topLevel.first { it.displayName == "L2" }.itemCount)

        // Depth 3: Root(2), L2(4), L3(6)
        val d3 = GallerySubfolderGroupingEngine.group(all, collapseNestedSubfolders = true, maxDepth = 3, uriParser = ::fakeUri)
        assertEquals(setOf("Root", "L2", "L3"), d3.topLevel.map { it.displayName }.toSet())
        assertEquals(4, d3.topLevel.first { it.displayName == "L2" }.itemCount)
        assertEquals(6, d3.topLevel.first { it.displayName == "L3" }.itemCount)
    }

    @Test
    fun hiddenAndLanFoldersGroupByDepthAndClampIncludeSubfoldersFalse() {
        val hL2 = localFolder("hidden:/storage/emulated/0/Vault/L1/L2", "L2", "Vault/L1/L2/", count = 3, hidden = true, cover = "file:///storage/emulated/0/Vault/L1/L2/a.jpg")
        val hL3 = localFolder("hidden:/storage/emulated/0/Vault/L1/L2/L3", "L3", "Vault/L1/L2/L3/", count = 5, hidden = true, cover = "file:///storage/emulated/0/Vault/L1/L2/L3/b.jpg")
        val hGrouped = GallerySubfolderGroupingEngine.group(listOf(hL2, hL3), true, maxDepth = 1, uriParser = ::fakeUri)
        assertEquals(1, hGrouped.topLevel.size)
        assertEquals("L1", hGrouped.topLevel.first().displayName)
        assertEquals(8, hGrouped.topLevel.first().itemCount)
        assertTrue(hGrouped.topLevel.first().isHiddenFolder)
        assertEquals("hidden:/storage/emulated/0/Vault/L1", hGrouped.topLevel.first().bucketId)

        val regId = "reg_kestrel"
        val lanL2 = lanFolder(regId, "L1/L2", "L2", count = 7, includeSubfolders = true, cover = "smb://KESTREL04/Media/L1/L2/p.jpg")
        val lanL3 = lanFolder(regId, "L1/L2/L3", "L3", count = 9, includeSubfolders = true, cover = "smb://KESTREL04/Media/L1/L2/L3/q.jpg")
        val clampedRoot = lanFolder("reg_clamped", "", "SingleShare", count = 4, includeSubfolders = false, cover = "smb://KESTREL04/Single/c.jpg")

        val lanD1 = GallerySubfolderGroupingEngine.group(
            listOf(lanL2, lanL3, clampedRoot),
            collapseNestedSubfolders = true,
            maxDepth = 1,
            uriParser = ::fakeUri
        )
        assertEquals(2, lanD1.topLevel.size)
        val lanL1 = lanD1.topLevel.first { it.displayName == "L1" }
        assertEquals(16, lanL1.itemCount)
        assertEquals(2, lanL1.groupedSubfolderCount)
        assertEquals(LanGalleryIds.albumBucketId(regId, "L1"), lanL1.bucketId)
        assertEquals(4, lanD1.topLevel.first { it.displayName == "SingleShare" }.itemCount)
        val insideLanL1 = lanD1.childrenByParent[lanL1.bucketId].orEmpty()
        assertEquals(listOf("L2"), insideLanL1.map { it.displayName })
        assertEquals(16, insideLanL1.first().itemCount)
    }

    // ---- Suite (c): TOP_GRID_TILES index & return-scroll +S mapping ----

    @Test
    fun topGridTilesIndexAndReturnScrollOffsetByLeadingSubfolders() {
        val leading = FolderDetailGridIndexMapper.leadingSubfolderTileCount(3, FolderDetailSubfolderLayout.TOP_GRID_TILES)
        assertEquals(3, leading)
        assertEquals(0, FolderDetailGridIndexMapper.leadingSubfolderTileCount(3, FolderDetailSubfolderLayout.HORIZONTAL_STRIP))

        assertNull(FolderDetailGridIndexMapper.gridIndexToMediaIndex(0, leading, mediaCount = 10))
        assertNull(FolderDetailGridIndexMapper.gridIndexToMediaIndex(2, leading, mediaCount = 10))
        assertEquals(0, FolderDetailGridIndexMapper.gridIndexToMediaIndex(3, leading, mediaCount = 10))
        assertEquals(5, FolderDetailGridIndexMapper.gridIndexToMediaIndex(8, leading, mediaCount = 10))
        assertEquals(8, FolderDetailGridIndexMapper.mediaIndexToGridIndex(5, leading))
        assertEquals(13, FolderDetailGridIndexMapper.totalGridSlotCount(mediaCount = 10, leadingSubfolderCount = leading))

        val coordinator = ViewerReturnScrollCoordinator()
        val mediaIds = (0 until 10).map { "m_$it" }
        coordinator.recordViewerOpen("folder_1", index = 4, offsetPx = 12, visibleItemIds = mediaIds.subList(1, 5), openedItemId = "m_1")
        coordinator.onViewerItemSettled("folder_1", "m_8")
        val resolvedTopTiles = coordinator.resolveAndConsumeViewerReturn(
            scopeKey = "folder_1",
            currentItemIds = mediaIds,
            maxGridSlotIndex = FolderDetailGridIndexMapper.totalGridSlotCount(mediaIds.size, leading) - 1,
            itemIndexToGridSlot = { idx -> FolderDetailGridIndexMapper.mediaIndexToGridIndex(idx, leading) }
        )
        assertNotNull(resolvedTopTiles)
        assertEquals(11, resolvedTopTiles!!.index) // 3 subfolder tiles + media index 8

        coordinator.recordViewerOpen("folder_2", index = 1, offsetPx = 0, visibleItemIds = mediaIds.subList(0, 3), openedItemId = "m_1")
        coordinator.onViewerItemSettled("folder_2", "m_8")
        val resolvedStrip = coordinator.resolveAndConsumeViewerReturn(
            scopeKey = "folder_2",
            currentItemIds = mediaIds,
            maxGridSlotIndex = mediaIds.lastIndex,
            itemIndexToGridSlot = { idx -> FolderDetailGridIndexMapper.mediaIndexToGridIndex(idx, 0) }
        )
        assertNotNull(resolvedStrip)
        assertEquals(8, resolvedStrip!!.index)
    }

    // ---- Suite (d): 4-tab migration, unified history merge/purge/log-only & quota filtering ----

    @Test
    fun queueHubTabAndDeepLinkRouterRedirectLegacyRoutes() {
        assertEquals(QueueHubTab.UPLOADS_DOWNLOADS, QueueHubTab.fromRouteArg("transfers"))
        assertEquals(QueueHubTab.EDITS_CONVERSIONS, QueueHubTab.fromRouteArg("batch_queue"))
        assertEquals(QueueHubTab.HISTORY, QueueHubTab.fromRouteArg("edit_history"))
        assertEquals(QueueHubTab.QUOTAS_LIMITS, QueueHubTab.fromRouteArg("service_limits"))

        assertTrue(NotificationDeepLinkRouter.parseTarget(null, "job1", legacyRoute = "batch_queue") is NotificationDeepLinkTarget.EditsConversionsTab2)
        assertTrue(NotificationDeepLinkRouter.parseTarget(null, "h1", legacyRoute = "edit_history") is NotificationDeepLinkTarget.HistoryTab3)
        assertTrue(NotificationDeepLinkRouter.parseTarget(null, "smb", legacyRoute = "service_limits") is NotificationDeepLinkTarget.QuotasLimitsTab4)

        val hiddenLegacy = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.TRANSFERS_QUEUE.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("batch_queue", hiddenLegacy))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("edit_history", hiddenLegacy))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("transfers_queue?tab=quotas", hiddenLegacy))
    }

    @Test
    fun unifiedHistoryMergesFiltersExcludesPrivateAndDeletesLogOnlyWithoutTouchingDiskFiles() = runBlocking {
        val savedDiskFile = tempFolder.newFile("exported_photo.jpg").apply { writeText("keep-me") }
        val actDao = InMemoryActivityHistoryDao()
        val actRepo = ActivityHistoryRepository(actDao, spillDir = tempFolder.newFolder("spill"))
        val txDao = InMemoryResumableTransferDao()
        val ledger = ResumableTransferLedger(txDao)

        actRepo.recordCompleted(
            id = "act_1",
            category = ActivityCategory.MEDIA_EDIT,
            title = "Trim Vacation Clip",
            subtitle = "Exported to DCIM/1337 Suite",
            status = "COMPLETED",
            engineOrTierLabel = "MediaStudio",
            outputUriStrings = listOf(savedDiskFile.toURI().toString()),
            completedAtMs = 4000L
        )
        actRepo.recordCompleted(
            id = "act_nomedia",
            category = ActivityCategory.LOCAL_AI,
            title = "AI Tag Hidden",
            subtitle = "Inside .nomedia folder",
            status = "COMPLETED",
            outputUriStrings = listOf("/storage/emulated/0/Secret/.nomedia/img.jpg"),
            completedAtMs = 5000L
        )

        val completedTx = txEntity("tx_done", ResumableTransferState.COMPLETED, "SMB Upload KESTREL04", "/Media/Out", savedDiskFile.name, 3000L)
        val activeTx = txEntity("tx_live", ResumableTransferState.ACTIVE, "Active Sync", "/Media/Live", "live.mp4", 6000L)
        val cryptTx = txEntity("tx_vault", ResumableTransferState.COMPLETED, "Vault Backup", "cryptomator_1/d/AB/xyz.c9r", "xyz.c9r", 5500L)
        val hiddenLanTx = txEntity("tx_hlan", ResumableTransferState.COMPLETED, "Hidden LAN", "smb://192.168.47.182/PrivateShare/a.jpg", "a.jpg", 5200L)
        txDao.upsert(completedTx); txDao.upsert(activeTx); txDao.upsert(cryptTx); txDao.upsert(hiddenLanTx)

        val editJob = EditConversionJobItem(
            jobId = "edit_1",
            kind = EditConversionKind.RECURSIVE_THUMBNAILS,
            rootLabel = "Thumb Sweep",
            state = EditConversionJobState.CANCELLED,
            updatedAtMs = 2000L
        )
        val syncProfile = SyncProfileEntity(
            profileId = "sync_1",
            name = "NAS Photos Sync",
            localMountId = "local",
            localPath = "/storage/emulated/0/DCIM",
            remoteProviderId = "SMB",
            remotePath = "/Photos",
            syncMode = "TWO_WAY",
            conflictPolicy = "KEEP_BOTH",
            lastSyncAtMs = 1000L,
            lastSyncStatus = "COMPLETED",
            lastSyncSummary = "Synced 12 files"
        )

        val merged = TransferConversionHistoryManager.mergeAndFilter(
            settings = AppSettings(saveTransferConversionHistory = true, excludePrivateHiddenFromHistory = true),
            activityEntries = actDao.observeAll(100).first(),
            transfers = txDao.getAllSnapshot(100),
            editJobs = listOf(editJob),
            syncProfiles = listOf(syncProfile),
            nowMs = 10_000L,
            hiddenLanRoots = setOf("smb://192.168.47.182/PrivateShare")
        )
        assertEquals(
            listOf("act_act_1", "tx_tx_done", "edit_edit_1", "sync_sync_1_1000"),
            merged.map { it.compositeId }
        )
        assertEquals(UnifiedHistoryStatus.CANCELLED, merged.first { it.source == UnifiedHistorySource.EDIT_CONVERSION }.status)

        val onlySync = TransferConversionHistoryManager.applyFilter(
            merged,
            UnifiedHistoryFilterState(category = UnifiedHistoryCategory.SYNC, searchQuery = "nas")
        )
        assertEquals(1, onlySync.size)

        // saveTransferConversionHistory = false hides all records immediately
        assertTrue(
            TransferConversionHistoryManager.mergeAndFilter(
                settings = AppSettings(saveTransferConversionHistory = false),
                activityEntries = actDao.observeAll(100).first(),
                transfers = txDao.getAllSnapshot(100),
                editJobs = listOf(editJob),
                syncProfiles = listOf(syncProfile),
                nowMs = 10_000L
            ).isEmpty()
        )

        // Log-only delete refuses incomplete transfers, removes finalized row, and preserves disk file
        assertFalse(ledger.deleteFinalizedRecordLogOnly("tx_live"))
        assertTrue(ledger.deleteFinalizedRecordLogOnly("tx_done"))
        assertNull(txDao.getById("tx_done"))
        assertNotNull(txDao.getById("tx_live"))
        assertTrue("Disk file must never be deleted by log-only delete", savedDiskFile.exists())

        // Purge finalized logs leaves ACTIVE transfer and disk file intact
        actRepo.clearHistory()
        ledger.clearCompleted()
        assertNotNull(txDao.getById("tx_live"))
        assertTrue(savedDiskFile.exists())
    }

    @Test
    fun quotaEligibilityStrictlyRequiresEnabledCredentialedAndVisibleService() {
        val visibleSettings = AppSettings(showAllFeatures = true, allowByokCloudAi = true, hardBlockCloudAi = false)
        val smbValid = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182/Media",
            username = "mediauser",
            password = "secret"
        )
        assertTrue(ServiceQuotaMonitor.isServiceEligibleForSettings(smbValid, visibleSettings))
        assertFalse(ServiceQuotaMonitor.isServiceEligibleForSettings(smbValid.copy(isEnabled = false), visibleSettings))
        assertFalse(ServiceQuotaMonitor.isServiceEligibleForSettings(smbValid.copy(username = "", password = ""), visibleSettings))
        assertFalse(
            ServiceQuotaMonitor.isServiceEligibleForSettings(
                smbValid,
                AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.IMMICH_SMB_MEDIA.id))
            )
        )
        val gemini = RemoteServiceConfig(serviceId = RemoteServiceId.GEMINI_CLOUD, isEnabled = true, apiKeyOrToken = "key-123")
        assertTrue(ServiceQuotaMonitor.isServiceEligibleForSettings(gemini, visibleSettings))
        assertFalse(ServiceQuotaMonitor.isServiceEligibleForSettings(gemini, visibleSettings.copy(hardBlockCloudAi = true)))
    }

    private fun localFolder(
        bucketId: String,
        name: String,
        relPath: String,
        count: Int,
        hidden: Boolean = false,
        cover: String = ""
    ) = GalleryFolder(
        bucketId = bucketId,
        displayName = name,
        relativePath = relPath,
        coverUri = if (cover.isEmpty()) fakeUri("") else fakeUri(cover),
        coverIsVideo = false,
        itemCount = count,
        latestModifiedSec = 1_750_000_000L,
        isHiddenFolder = hidden,
        hasNomedia = hidden,
        mediaTag = FolderMediaTag.PHOTOS
    )

    private fun lanFolder(
        regId: String,
        subPath: String,
        name: String,
        count: Int,
        includeSubfolders: Boolean,
        cover: String
    ) = GalleryFolder(
        bucketId = LanGalleryIds.albumBucketId(regId, subPath),
        displayName = name,
        relativePath = "SMB • KESTREL04",
        coverUri = fakeUri(cover),
        coverIsVideo = false,
        itemCount = count,
        latestModifiedSec = 1_750_000_000L,
        mediaTag = FolderMediaTag.PHOTOS,
        lanMeta = LanGalleryFolderMeta(
            registrationFolderId = regId,
            rootUri = "smb://KESTREL04/Media",
            mountId = "smb_kestrel",
            albumRemotePath = if (subPath.isEmpty()) "/Media" else "/Media/$subPath",
            serverId = "smb_kestrel",
            protocolLabel = "SMB",
            serverDisplayName = "KESTREL04",
            includeSubfolders = includeSubfolders,
            tieToHiddenToggle = false,
            isOfflineCached = false
        )
    )

    private fun txEntity(
        id: String,
        state: ResumableTransferState,
        title: String,
        parent: String,
        name: String,
        updatedAtMs: Long
    ) = ResumableTransferEntity(
        transferId = id,
        direction = TransferRecordDirection.UPLOAD.name,
        mechanism = TransferMechanism.FILE_BROWSER.name,
        protocolLabel = "SMB",
        serverId = "smb_kestrel",
        title = title,
        sourceUri = "file:///storage/emulated/0/DCIM/$name",
        destParentUri = parent,
        destDisplayName = name,
        confirmedBytes = 1024L,
        totalBytes = 2048L,
        state = state.name,
        updatedAtMs = updatedAtMs
    )
}
