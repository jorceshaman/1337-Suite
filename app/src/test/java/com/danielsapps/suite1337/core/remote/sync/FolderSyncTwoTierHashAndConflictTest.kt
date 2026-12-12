package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbWebpMemoryCache
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.InMemoryActivityHistoryDao
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderSyncTwoTierHashAndConflictTest : FolderSyncTestBase() {

    private data class StoreHarness(
        val localDir: File,
        val remoteDir: File,
        val thumbRoot: File,
        val thumbStore: MirroredThumbDbStore,
        val dao: InMemoryFolderSyncDao,
        val provider: SyncStorageProvider,
        val engine: FolderSyncEngine,
        val clockRef: LongArray,
    )

    private fun createStoreHarness(
        serviceId: RemoteServiceId? = null,
        providerDecorator: (SyncStorageProvider) -> SyncStorageProvider = { it },
    ): StoreHarness {
        val localDir = Files.createTempDirectory(tempFolder.root.toPath(), "hlocal_").toFile()
        val remoteDir = Files.createTempDirectory(tempFolder.root.toPath(), "hremote_").toFile()
        val scratchDir = Files.createTempDirectory(tempFolder.root.toPath(), "hscratch_").toFile()
        val thumbRoot = Files.createTempDirectory(tempFolder.root.toPath(), "hthumb_").toFile()
        val clockRef = longArrayOf(1_760_000_000_000L)
        val thumbStore = MirroredThumbDbStore(
            webpMemory = ThumbWebpMemoryCache(maxBytes = 4 * 1024 * 1024),
            configuredRootProvider = { thumbRoot.absolutePath },
            fallbackRootProvider = { thumbRoot },
        )
        val dao = InMemoryFolderSyncDao()
        val historyRepo = ActivityHistoryRepository(InMemoryActivityHistoryDao()) { clockRef[0] }
        val baseProvider = object : SyncStorageProvider by LocalStorageSyncProvider(
            rootDir = remoteDir,
            providerId = serviceId?.let { "${it.id}_hash_test" } ?: "local_remote_hash_test",
            displayName = serviceId?.displayName ?: "Test Remote",
        ) {
            override val remoteServiceId: RemoteServiceId? = serviceId
        }
        val wrapped = providerDecorator(baseProvider)
        val registry = SyncStorageProviderRegistry().apply { register(wrapped) }
        val localFs = LocalDirectFileSystem(
            mountId = "local_primary",
            displayName = "Internal Storage",
            rootDir = localDir,
            enforceRootBoundary = true,
        )
        val engine = FolderSyncEngine(
            folderSyncDao = dao,
            providerRegistry = registry,
            localEndpointFactory = { profile ->
                ExplorerFileSystemLocalSyncEndpoint(fileSystem = localFs, rootPath = profile.localPath)
            },
            transferPolicy = ServiceTransferPolicy { clockRef[0] },
            privacyGuard = CloudAiPrivacyGuard(),
            activityHistoryRepository = historyRepo,
            tempScratchRoot = scratchDir,
            clockMs = { clockRef[0] },
            mirroredThumbDbStoreProvider = { thumbStore },
            configuredThumbnailsRootProvider = { thumbRoot.absolutePath },
        )
        return StoreHarness(localDir, remoteDir, thumbRoot, thumbStore, dao, wrapped, engine, clockRef)
    }

    @Test
    fun `ignores cross-path duplicate hash protects mirror copy and still syncs 0-byte nomedia files`() = runBlocking {
        val h = createStoreHarness()
        val payload = ByteArray(128 * 1024) { i -> (i * 41 and 0xFF).toByte() }
        val t0 = h.clockRef[0]

        File(h.localDir, "IMG_100.JPG").apply { writeBytes(payload); setLastModified(t0) }
        File(h.localDir, "a/.nomedia").apply { parentFile?.mkdirs(); writeBytes(ByteArray(0)); setLastModified(t0) }
        File(h.localDir, "b/.nomedia").apply { parentFile?.mkdirs(); writeBytes(ByteArray(0)); setLastModified(t0) }

        File(h.remoteDir, "sub/Vacation_100.JPG").apply {
            parentFile?.mkdirs(); writeBytes(payload); setLastModified(t0 + 10_000L)
        }
        File(h.remoteDir, "b/.nomedia").apply {
            parentFile?.mkdirs(); writeBytes(ByteArray(0)); setLastModified(t0)
        }

        val profile = SyncProfile(
            profileId = "dup_ignore_nomedia_test",
            name = "Dup Ignore",
            localPath = h.localDir.absolutePath,
            remoteProviderId = h.provider.providerId,
            remotePath = "/",
            syncMode = FolderSyncMode.UPLOAD_MIRROR,
            hiddenDotfileRule = HiddenDotfileSyncRule.INCLUDE_DOTFILES,
            nomediaRule = NomediaSyncRule.INCLUDE_NOMEDIA_IF_PERMITTED,
            useHashVerification = true,
            ignoreDuplicateHashFiles = true,
            circuitBreakerEnabled = false,
        )
        h.dao.upsertProfile(profile.toEntity())
        val plan = h.engine.previewDryRun(profile, isInteractiveManualRun = true)
        assertEquals(1, plan.duplicateHashIgnoredCount)
        assertFalse(plan.willUpload.any { it.relativePath == "IMG_100.JPG" })
        assertTrue(plan.willUpload.any { it.relativePath == "a/.nomedia" })
        assertFalse("Matched duplicate Vacation_100.JPG must be protected from UPLOAD_MIRROR delete",
            plan.willDelete.any { it.relativePath == "sub/Vacation_100.JPG" })

        val summary = h.engine.executeSync(profile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
        assertFalse(File(h.remoteDir, "IMG_100.JPG").exists())
        assertTrue(File(h.remoteDir, "sub/Vacation_100.JPG").exists())
        assertTrue(File(h.remoteDir, "a/.nomedia").exists())
        assertTrue(File(h.remoteDir, "b/.nomedia").exists())
    }

    @Test
    fun `native cloud fullSha256 upgrades local sample-only with zero downloads while dropbox content_hash is ignored`() = runBlocking {
        val data = ByteArray(256 * 1024) { i -> ((i * 53 + 3) and 0xFF).toByte() }
        val expectedFull = TwoTierFileSha256Hasher.hashCompleteByteArray(data).fullSha256!!
        val expectedSample = TwoTierFileSha256Hasher.hashCompleteByteArray(data).sampleSha256
        val remoteReads = AtomicLong(0L)

        // Google Drive supplies authentic raw SHA-256 -> 0 download / window reads
        val gdrive = createStoreHarness(
            serviceId = RemoteServiceId.GOOGLE_DRIVE,
            providerDecorator = { delegate ->
                object : SyncStorageProvider by delegate {
                    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage {
                        val page = delegate.listChangesOrChildren(request)
                        return page.copy(items = page.items.map { it.copy(checksumSha256 = expectedFull) })
                    }
                    override suspend fun downloadStream(
                        remotePathOrId: String,
                        output: OutputStream,
                        offsetBytes: Long,
                        isCancelled: () -> Boolean,
                        onProgress: suspend (Long, Long) -> Unit,
                    ): Long {
                        remoteReads.incrementAndGet()
                        return delegate.downloadStream(remotePathOrId, output, offsetBytes, isCancelled, onProgress)
                    }
                    override suspend fun readWindowBytes(
                        remotePathOrId: String,
                        offsetBytes: Long,
                        length: Int,
                        isCancelled: () -> Boolean,
                    ): ByteArray {
                        remoteReads.incrementAndGet()
                        return delegate.readWindowBytes(remotePathOrId, offsetBytes, length, isCancelled)
                    }
                }
            },
        )
        val t0 = gdrive.clockRef[0]
        File(gdrive.localDir, "doc.pdf").apply { writeBytes(data); setLastModified(t0) }
        File(gdrive.remoteDir, "doc.pdf").apply { writeBytes(data); setLastModified(t0 + 60_000L) }
        val localSpec = MirroredThumbFolderSpec("local_primary", ExplorerProviderType.LOCAL_DIRECT, gdrive.localDir.absolutePath)
        gdrive.thumbStore.hashListStore.upsertEntry(localSpec, HashListEntry("doc.pdf", expectedSample, null, data.size.toLong(), t0))

        val gProfile = SyncProfile(
            profileId = "gdrive_native_sha256",
            name = "GDrive Hash",
            localPath = gdrive.localDir.absolutePath,
            remoteProviderId = gdrive.provider.providerId,
            remoteServiceId = RemoteServiceId.GOOGLE_DRIVE,
            remotePath = "/",
            syncMode = FolderSyncMode.TWO_WAY,
            useHashVerification = true,
            circuitBreakerEnabled = false,
        )
        val gPlan = gdrive.engine.previewDryRun(gProfile, isInteractiveManualRun = true)
        assertEquals(0L, remoteReads.get())
        assertEquals(0, gPlan.totalActionCount)
        assertEquals(expectedFull, gdrive.thumbStore.hashListStore.lookupFreshEntry(localSpec, "doc.pdf", data.size.toLong(), t0)?.fullSha256)

        // Dropbox checksumSha256 is block-tree content_hash (NOT raw SHA-256) and MUST be ignored
        val dbxReads = AtomicLong(0L)
        val fakeDropboxHash = "f".repeat(64)
        val dbx = createStoreHarness(
            serviceId = RemoteServiceId.DROPBOX,
            providerDecorator = { delegate ->
                object : SyncStorageProvider by delegate {
                    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage {
                        val page = delegate.listChangesOrChildren(request)
                        return page.copy(items = page.items.map { it.copy(checksumSha256 = fakeDropboxHash) })
                    }
                    override suspend fun downloadStream(
                        remotePathOrId: String,
                        output: OutputStream,
                        offsetBytes: Long,
                        isCancelled: () -> Boolean,
                        onProgress: suspend (Long, Long) -> Unit,
                    ): Long {
                        val n = delegate.downloadStream(remotePathOrId, output, offsetBytes, isCancelled, onProgress)
                        dbxReads.addAndGet(n)
                        return n
                    }
                    override suspend fun readWindowBytes(
                        remotePathOrId: String,
                        offsetBytes: Long,
                        length: Int,
                        isCancelled: () -> Boolean,
                    ): ByteArray {
                        dbxReads.addAndGet(length.toLong())
                        return delegate.readWindowBytes(remotePathOrId, offsetBytes, length, isCancelled)
                    }
                }
            },
        )
        File(dbx.localDir, "doc.pdf").apply { writeBytes(data); setLastModified(t0) }
        File(dbx.remoteDir, "doc.pdf").apply { writeBytes(data); setLastModified(t0 + 60_000L) }
        val dProfile = gProfile.copy(
            profileId = "dropbox_ignore_content_hash",
            localPath = dbx.localDir.absolutePath,
            remoteProviderId = dbx.provider.providerId,
            remoteServiceId = RemoteServiceId.DROPBOX,
        )
        val dPlan = dbx.engine.previewDryRun(dProfile, isInteractiveManualRun = true)
        assertTrue("Dropbox must read actual bytes rather than trust block-tree content_hash", dbxReads.get() > 0L)
        assertEquals(0, dPlan.totalActionCount)
    }

    @Test
    fun `fast 192KiB remote mismatch REPLACE prunes stale thumb and RENAME_KEEP_BOTH never loops`() = runBlocking {
        val size = 6 * 1024 * 1024
        val localBytes = ByteArray(size) { i -> (i * 17 and 0xFF).toByte() }
        val mid = ((size.toLong() - 65_536L) / 2L).toInt() + 50
        val remoteBytes = localBytes.copyOf().apply { this[mid] = (this[mid].toInt() xor 0xAA).toByte() }
        val remoteWindowReads = AtomicLong(0L)
        val remoteDownloads = AtomicLong(0L)

        val h = createStoreHarness(
            serviceId = RemoteServiceId.SMB,
            providerDecorator = { delegate ->
                object : SyncStorageProvider by delegate {
                    override suspend fun readWindowBytes(
                        remotePathOrId: String,
                        offsetBytes: Long,
                        length: Int,
                        isCancelled: () -> Boolean,
                    ): ByteArray {
                        remoteWindowReads.addAndGet(length.toLong())
                        return delegate.readWindowBytes(remotePathOrId, offsetBytes, length, isCancelled)
                    }
                    override suspend fun downloadStream(
                        remotePathOrId: String,
                        output: OutputStream,
                        offsetBytes: Long,
                        isCancelled: () -> Boolean,
                        onProgress: suspend (Long, Long) -> Unit,
                    ): Long {
                        remoteDownloads.incrementAndGet()
                        return delegate.downloadStream(remotePathOrId, output, offsetBytes, isCancelled, onProgress)
                    }
                }
            },
        )
        val t0 = h.clockRef[0]
        File(h.localDir, "clip.mp4").apply { writeBytes(localBytes); setLastModified(t0 + 20_000L) }
        File(h.remoteDir, "clip.mp4").apply { writeBytes(remoteBytes); setLastModified(t0) }

        val askProfile = SyncProfile(
            profileId = "smb_fast_mismatch",
            name = "SMB Fast",
            localPath = h.localDir.absolutePath,
            remoteProviderId = h.provider.providerId,
            remoteServiceId = RemoteServiceId.SMB,
            remotePath = "/",
            syncMode = FolderSyncMode.UPLOAD_ONLY,
            useHashVerification = true,
            sameNameDifferentHashPolicy = SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND,
            circuitBreakerEnabled = false,
        )
        val dryPlan = h.engine.previewDryRun(askProfile, isInteractiveManualRun = true)
        assertEquals(1, dryPlan.hashConflictsRequiringPrompt.size)
        assertEquals(0L, remoteDownloads.get())
        assertEquals(TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES, remoteWindowReads.get())

        // RENAME_KEEP_BOTH creates clip (2).mp4 once and does 0 work on Run 2
        val renameProfile = askProfile.copy(
            profileId = "smb_rename_no_loop",
            sameNameDifferentHashPolicy = SameNameDifferentHashPolicy.RENAME_KEEP_BOTH,
        )
        h.dao.upsertProfile(renameProfile.toEntity())
        val run1 = h.engine.executeSync(renameProfile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, run1.status)
        assertTrue(File(h.remoteDir, "clip (2).mp4").exists())
        assertArrayEquals(remoteBytes, File(h.remoteDir, "clip.mp4").readBytes())
        assertArrayEquals(localBytes, File(h.remoteDir, "clip (2).mp4").readBytes())

        val run2 = h.engine.executeSync(renameProfile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, run2.status)
        assertEquals(0, run2.uploadedCount)
        assertEquals(0, run2.downloadedCount)
        assertEquals(0, run2.deletedRemoteCount)
        assertEquals(0, run2.conflictsResolvedCount)

        // REPLACE atomically overwrites, records hashes on both sides, and prunes stale remote thumb slice
        val replaceProfile = askProfile.copy(
            profileId = "smb_replace_prune",
            sameNameDifferentHashPolicy = SameNameDifferentHashPolicy.REPLACE,
        )
        val remoteThumbSpec = FolderSyncHashHelpers.remoteFolderSpec(replaceProfile, h.provider, "clip.mp4")
        h.thumbStore.upsertEntries(remoteThumbSpec, listOf(PackWriteItem("clip.mp4", size.toLong(), t0, 256, 256, ThumbPackFormatCode.WEBP, ByteArray(1024) { 7 })))
        assertNotNull(h.thumbStore.readThumbnailWebpSync(remoteThumbSpec, "clip.mp4", size.toLong(), t0))

        h.dao.upsertProfile(replaceProfile.toEntity())
        val repRun = h.engine.executeSync(replaceProfile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, repRun.status)
        assertArrayEquals(localBytes, File(h.remoteDir, "clip.mp4").readBytes())
        val expectedLocalFull = TwoTierFileSha256Hasher.hashCompleteByteArray(localBytes).fullSha256!!
        val localThumbSpec = FolderSyncHashHelpers.localFolderSpec(replaceProfile, "clip.mp4")
        assertEquals(expectedLocalFull, h.thumbStore.hashListStore.lookupFreshEntry(localThumbSpec, "clip.mp4", size.toLong(), t0 + 20_000L)?.fullSha256)
        assertEquals(expectedLocalFull, h.thumbStore.hashListStore.lookupFreshEntry(remoteThumbSpec, "clip.mp4", size.toLong(), t0 + 20_000L)?.fullSha256)
        assertNull("Replaced remote thumbnail slice must be pruned", h.thumbStore.readThumbnailWebpSync(remoteThumbSpec, "clip.mp4", size.toLong(), t0))
    }

    @Test
    fun `backup v2 codec deep links and thumbnails hash filter enforce round-trip and rules`() {
        val settings = AppSettings(
            generateHashesWithThumbnails = true,
            thumbHashScopeMode = ThumbHashScopeMode.THUMBNAILED_MEDIA_ONLY,
            thumbHashFullReadThreshold = ThumbHashFullReadThreshold.UP_TO_64MB,
            defaultSyncUseHashVerification = false,
            defaultSyncIgnoreDuplicateHashFiles = false,
            defaultSameNameDifferentHashPolicy = SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY.name,
        )
        val profile = SyncProfile(
            profileId = "backup_roundtrip_p1",
            name = "Backup Test",
            localPath = "/storage/emulated/0/DCIM",
            remoteProviderId = "smb_kestrel04",
            remotePath = "/Backup",
            syncMode = FolderSyncMode.TWO_WAY,
            useHashVerification = false,
            ignoreDuplicateHashFiles = false,
            sameNameDifferentHashPolicy = SameNameDifferentHashPolicy.REPLACE,
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(
                exportedAtEpochMs = 1_760_000_000_000L,
                appSettings = settings,
                syncProfiles = listOf(profile.toEntity()),
            )
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)
        assertNotNull(decoded)
        assertEquals(true, decoded!!.appSettings.generateHashesWithThumbnails)
        assertEquals(ThumbHashScopeMode.THUMBNAILED_MEDIA_ONLY, decoded.appSettings.thumbHashScopeMode)
        assertEquals(ThumbHashFullReadThreshold.UP_TO_64MB, decoded.appSettings.thumbHashFullReadThreshold)
        assertEquals(false, decoded.appSettings.defaultSyncUseHashVerification)
        assertEquals(false, decoded.appSettings.defaultSyncIgnoreDuplicateHashFiles)
        assertEquals(
            SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY.name,
            decoded.appSettings.defaultSameNameDifferentHashPolicy,
        )
        val decProfile = decoded.syncProfiles.single().toDomain()
        assertFalse(decProfile.useHashVerification)
        assertFalse(decProfile.ignoreDuplicateHashFiles)
        assertEquals(SameNameDifferentHashPolicy.REPLACE, decProfile.sameNameDifferentHashPolicy)

        // Filter allows hashes.1337hash inside Thumbnails/ and blocks .tmp
        val thumbFilter = SyncPathFilterEngine(
            profile = profile.copy(localPath = "/storage/emulated/0/1337 Suite/Thumbnails"),
            isThumbnailsTree = true,
        )
        assertTrue(thumbFilter.evaluate("SMB/KESTREL04/hashes.1337hash", 128L, false, false, null) is SyncItemEligibility.Allowed)
        assertTrue(thumbFilter.evaluate("SMB/KESTREL04/hashes.1337hash.tmp", 128L, false, false, null) is SyncItemEligibility.FilteredOut)

        // Deep-link round-trip preserves openConflictSheet = true
        val parsed = NotificationDeepLinkRouter.parseTarget(
            kind = NotificationDeepLinkTarget.KIND_FOLDER_SYNC,
            itemId = "p1",
            openConflictSheet = true,
        )
        assertEquals(NotificationDeepLinkTarget.FolderSyncScreenTarget("p1", openConflictSheet = true), parsed)
    }
}
