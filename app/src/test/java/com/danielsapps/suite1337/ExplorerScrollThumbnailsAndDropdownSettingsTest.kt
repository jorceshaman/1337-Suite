package com.danielsapps.suite1337

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerScanProgressThrottler
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.FolderThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.PhotoProbeResult
import com.danielsapps.suite1337.core.remote.smb.SeekableThumbSource
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailExtractors
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailWebpEncoder
import com.danielsapps.suite1337.core.remote.smb.VideoThumbnailWebpExtractor
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsKeys
import com.danielsapps.suite1337.core.settings.AppSettingsPrefsCodec
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode
import com.danielsapps.suite1337.ui.explorer.ExplorerScrollNavKind
import com.danielsapps.suite1337.ui.explorer.ExplorerTabScrollMemory
import com.danielsapps.suite1337.ui.explorer.SavedFolderScroll
import com.danielsapps.suite1337.ui.settings.SettingsCategory
import com.danielsapps.suite1337.ui.settings.SettingsSearchCatalog
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplorerScrollThumbnailsAndDropdownSettingsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `20k scan progress throttler emits monotonically up to 20000 without flooding`() {
        var fakeClockMs = 0L
        val emissions = ArrayList<Int>()
        val throttler = ExplorerScanProgressThrottler(
            onScanProgress = { emissions.add(it) },
            itemInterval = 200,
            timeIntervalMs = 120L,
            clockMs = { fakeClockMs }
        )

        for (i in 1..20_000) {
            if (i % 100 == 0) fakeClockMs += 5L
            throttler.onItemDiscovered(i)
        }
        throttler.flushFinal(20_000)

        assertTrue("Expected throttled progress updates, got ${emissions.size}", emissions.size in 1..150)
        assertEquals(20_000, emissions.last())
        for (i in 1 until emissions.size) {
            assertTrue(
                "Expected monotonic increase at $i: ${emissions[i - 1]} -> ${emissions[i]}",
                emissions[i] > emissions[i - 1]
            )
        }
    }

    @Test
    fun `ExplorerTabScrollMemory resets child enter, restores parent spot with drift fallback, and respects SCROLL_TO_TOP`() {
        val memory = ExplorerTabScrollMemory()
        val tabId = "tab_1"
        val mountId = "smb_kestrel"
        val parentPath = "/Media/Photos"
        val childPath = "/Media/Photos/Vacation2026"
        val parentKey = memory.canonicalFolderKey(mountId, parentPath)
        val childKey = memory.canonicalFolderKey(mountId, childPath)

        // Record parent scrolled to (412, 38)
        memory.recordLiveScroll(tabId, parentKey, 412, 38, anchorNodeUri = childKey)

        // Forward enter into child resets to (0, 0)
        val enterCmd = memory.onNavigate(tabId, mountId, parentPath, mountId, childPath)
        assertEquals(ExplorerScrollNavKind.FORWARD_RESET_TO_TOP, enterCmd.navKind)
        assertEquals(0 to 0, memory.resolveTargetScroll(enterCmd, emptyList(), hasParentRow = true, ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT))

        // Build parent entries where child is at index 411 (offset +1 for ".." row -> 412)
        val originalParentNodes = (0 until 500).map { i ->
            val path = if (i == 411) childPath else "/Media/Photos/item_$i.jpg"
            sampleNode(mountId, path, isDir = i == 411)
        }

        // Back / ".." restores exact (412, 38) under RETURN_TO_PREVIOUS_SPOT
        val backCmd = memory.prepareBackOrUpNavigation(tabId, mountId, parentPath, mountId, childPath)
        assertEquals(ExplorerScrollNavKind.BACK_OR_UP, backCmd.navKind)
        val restored = memory.resolveTargetScroll(
            backCmd, originalParentNodes, hasParentRow = true, ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT
        )
        assertEquals(412 to 38, restored)

        // SCROLL_TO_TOP resets Back to (0, 0)
        assertEquals(
            0 to 0,
            memory.resolveTargetScroll(
                backCmd, originalParentNodes, hasParentRow = true, ExplorerBackScrollBehavior.SCROLL_TO_TOP
            )
        )

        // Drift fallback: 50 earlier rows deleted, child now sits at index 361 (+1 for ".." -> 362)
        val shiftedParentNodes = originalParentNodes.drop(50)
        val shiftedBack = memory.resolveTargetScroll(
            backCmd.copy(savedScroll = SavedFolderScroll(412, 38, lastEnteredChildUri = childKey, anchorNodeUri = childKey)),
            shiftedParentNodes,
            hasParentRow = true,
            ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT
        )
        assertEquals(362 to 0, shiftedBack)
    }

    @Test
    fun `10 sequential SMB folder hops survive interrupted pagination, OOM, SMBApiException, and hung video timeout`() = runBlocking {
        val localCache = tempFolder.newFolder("ten_hop_cache")
        val thumbsRoot = tempFolder.newFolder("ten_hop_thumbs_db")
        val mountId = "smb_ten_hop"
        val mirroredStore = MirroredThumbDbStore(
            configuredRootProvider = { thumbsRoot.absolutePath },
            fallbackRootProvider = { thumbsRoot }
        )

        assertEquals(6_000L, SmbThumbnailPackManager.DEFAULT_VIDEO_EXTRACT_TIMEOUT_MS)

        val videoExtractorCalls = AtomicInteger(0)
        val hungSourceClosed = AtomicBoolean(false)

        val packManager = SmbThumbnailPackManager(
            localThumbCacheDir = localCache,
            encoder = ThumbnailWebpEncoder { bytes, name, size, mtime, _ ->
                if (name == "oom_corrupt.jpg") throw OutOfMemoryError("Simulated corrupt decode OOM")
                ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "webp:$name:${bytes.size}".encodeToByteArray())
            },
            videoExtractor = VideoThumbnailWebpExtractor { src, name, size, mtime, _, checkActive ->
                val callNum = videoExtractorCalls.incrementAndGet()
                if (name == "hung_video.mp4") {
                    try {
                        while (true) {
                            checkActive()
                            Thread.sleep(20L)
                        }
                    } catch (_: CancellationException) {
                        return@VideoThumbnailWebpExtractor null
                    }
                }
                ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "vid:$name:$callNum".encodeToByteArray())
            },
            enableLegacyAppCacheWrites = false,
            videoExtractTimeoutMs = 250L
        )
        packManager.folderScheduler.mirroredThumbDbStore = mirroredStore
        packManager.folderScheduler.serverLabelProvider = { "KESTREL04" }

        val oomAdapter = object : FolderThumbIoAdapter {
            override suspend fun readPackBytes(folderPath: String, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): ByteArray? = null
            override suspend fun readPhotoOrPreview(node: ExplorerNode, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): PhotoProbeResult {
                onBeforeOpen(); onChunkCheck()
                if (node.name == "api_err.jpg") {
                    throw SMBApiException(NtStatus.STATUS_ACCESS_DENIED.value, SMB2MessageCommandCode.SMB2_CREATE, null)
                }
                return PhotoProbeResult.RawSourceBytes(ByteArray(128))
            }
            override suspend fun <T> withVideoSeekableSource(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit,
                checkActive: () -> Unit,
                block: suspend (SeekableThumbSource) -> T
            ): T? {
                onBeforeOpen(); onChunkCheck()
                val source = object : SeekableThumbSource {
                    override val sizeBytes: Long = 1024L
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                        checkActive()
                        return -1
                    }
                    override fun close() {
                        if (node.name == "hung_video.mp4") hungSourceClosed.set(true)
                    }
                }
                return block(source)
            }
            override suspend fun writePackAtomic(folderPath: String, packBytes: ByteArray, onBeforeCommitCheck: suspend () -> Unit, onAccessDenied: () -> Unit): Boolean = false
            override fun mirrorPackLocally(folderPath: String, pack: com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ParsedPack) = Unit
        }

        // Folder 1: simulated interrupted 20k folder sweep (epoch advance cancels cleanly)
        val f1Path = "/Share/Folder01"
        val f1Epoch = packManager.cancelAndAdvanceEpoch("tab_1", mountId, f1Path)
        val f1Nodes = (0 until 50).map { sampleNode(mountId, "$f1Path/p_$it.jpg") }
        packManager.cancelAndAdvanceEpoch("tab_1", mountId, "/Share/Folder02") // supersede immediately
        runCatching {
            packManager.warmFolderThumbnails(f1Epoch, mountId, f1Path, f1Nodes, ExplorerRemoteThumbMode.SHARED_PACK, 0..10, null, tabId = "tab_1", ioAdapter = oomAdapter)
        }

        // Folder 2: OOM fault injection on one corrupt image, siblings succeed
        val f2Path = "/Share/Folder02"
        val f2Epoch = packManager.cancelAndAdvanceEpoch("tab_1", mountId, f2Path)
        val f2Done = CopyOnWriteArrayList<String>()
        val f2Nodes = listOf(
            sampleNode(mountId, "$f2Path/oom_corrupt.jpg"),
            sampleNode(mountId, "$f2Path/good_a.jpg"),
            sampleNode(mountId, "$f2Path/good_b.jpg")
        )
        packManager.warmFolderThumbnails(f2Epoch, mountId, f2Path, f2Nodes, ExplorerRemoteThumbMode.SHARED_PACK, 0..2, null, onThumbCached = { f2Done.add(it.name) }, tabId = "tab_1", ioAdapter = oomAdapter)
        assertTrue(f2Done.contains("good_a.jpg") && f2Done.contains("good_b.jpg"))

        // Folder 3: SMBApiException fault injection on one file, siblings succeed
        val f3Path = "/Share/Folder03"
        val f3Epoch = packManager.cancelAndAdvanceEpoch("tab_1", mountId, f3Path)
        val f3Done = CopyOnWriteArrayList<String>()
        val f3Nodes = listOf(
            sampleNode(mountId, "$f3Path/api_err.jpg"),
            sampleNode(mountId, "$f3Path/ok_1.jpg"),
            sampleNode(mountId, "$f3Path/ok_2.jpg")
        )
        packManager.warmFolderThumbnails(f3Epoch, mountId, f3Path, f3Nodes, ExplorerRemoteThumbMode.SHARED_PACK, 0..2, null, onThumbCached = { f3Done.add(it.name) }, tabId = "tab_1", ioAdapter = oomAdapter)
        assertTrue(f3Done.contains("ok_1.jpg") && f3Done.contains("ok_2.jpg"))

        // Folder 4: Hung video extractor hits watchdog timeout, closes source, and negative-caches
        val f4Path = "/Share/Folder04"
        val f4Epoch = packManager.cancelAndAdvanceEpoch("tab_1", mountId, f4Path)
        val hungNode = sampleNode(mountId, "$f4Path/hung_video.mp4", mime = "video/mp4", ext = "mp4")
        val f4Result = packManager.fetchOrGenerateVideoThumbnail(
            requestEpoch = f4Epoch, mountId = mountId, folderPath = f4Path,
            fileName = hungNode.name, virtualPath = hungNode.path,
            sizeBytes = hungNode.sizeBytes, lastModifiedMs = hungNode.lastModifiedMs,
            withSeekableSource = { onBefore, onChunk, block -> oomAdapter.withVideoSeekableSource(hungNode, onBefore, onChunk, {}, block) }
        )
        assertNull(f4Result)
        assertTrue("Hung video SeekableThumbSource must be closed on timeout", hungSourceClosed.get())
        assertTrue(packManager.isVideoThumbNegativeCached(mountId, hungNode.path, hungNode.sizeBytes, hungNode.lastModifiedMs))
        val callsAfterFirst = videoExtractorCalls.get()
        // Second attempt hits negative RAM cache in 0 ms without re-invoking videoExtractor
        val f4Retry = packManager.fetchOrGenerateVideoThumbnail(
            requestEpoch = f4Epoch, mountId = mountId, folderPath = f4Path,
            fileName = hungNode.name, virtualPath = hungNode.path,
            sizeBytes = hungNode.sizeBytes, lastModifiedMs = hungNode.lastModifiedMs,
            withSeekableSource = { onBefore, onChunk, block -> oomAdapter.withVideoSeekableSource(hungNode, onBefore, onChunk, {}, block) }
        )
        assertNull(f4Retry)
        assertEquals(callsAfterFirst, videoExtractorCalls.get())

        // Folders 5..10: healthy sweeps generate & persist thumbs.1337db cleanly with zero leaks
        for (folderIdx in 5..10) {
            val fPath = "/Share/Folder${folderIdx.toString().padStart(2, '0')}"
            val epoch = packManager.cancelAndAdvanceEpoch("tab_1", mountId, fPath)
            val cached = CopyOnWriteArrayList<String>()
            val nodes = listOf(
                sampleNode(mountId, "$fPath/img_1.jpg"),
                sampleNode(mountId, "$fPath/img_2.jpg"),
                sampleNode(mountId, "$fPath/clip_1.mp4", mime = "video/mp4", ext = "mp4")
            )
            packManager.warmFolderThumbnails(
                epoch, mountId, fPath, nodes, ExplorerRemoteThumbMode.SHARED_PACK,
                0..2, null, onThumbCached = { cached.add(it.name) }, tabId = "tab_1", ioAdapter = oomAdapter
            )
            assertEquals("Folder $folderIdx should finish all 3 items", 3, cached.size)

            val spec = MirroredThumbFolderSpec(mountId = mountId, providerType = ExplorerProviderType.SMB, folderPath = fPath, serverLabelOrHost = "KESTREL04")
            val dbFile = mirroredStore.resolveDbFile(spec)
            assertNotNull(dbFile)
            assertTrue("Expected thumbs.1337db persisted for Folder $folderIdx", dbFile!!.isFile && dbFile.length() > 0L)
            val expectedBytes = "webp:img_1.jpg:128".encodeToByteArray()
            assertArrayEquals(expectedBytes, mirroredStore.readThumbnailWebpSync(spec, "img_1.jpg", nodes[0].sizeBytes, nodes[0].lastModifiedMs))
            assertArrayEquals(expectedBytes, mirroredStore.readRamOnlyWebpSync(spec, "img_1.jpg", nodes[0].sizeBytes, nodes[0].lastModifiedMs))
        }

        // Verify zero leaked semaphore permits and zero hung inFlightRequests
        assertEquals(6, packManager.photoThumbSemaphore.availablePermits)
        assertEquals(2, packManager.videoThumbSemaphore.availablePermits)
        assertTrue("Expected no hung inFlightRequests", packManager.folderScheduler.inFlightRequests.isEmpty())

        // Verify ImageHeaderBoundsProber parses PNG & computes target 256px subsample
        val fakePng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
            0, 0, 0x10, 0x00, // width = 4096
            0, 0, 0x08, 0x00  // height = 2048
        )
        assertEquals(4096 to 2048, SmbThumbnailExtractors.ImageHeaderBoundsProber.probeDimensions(fakePng))
        assertEquals(8, SmbThumbnailExtractors.ImageHeaderBoundsProber.computeSubsampleSize(4096, 2048, 256))

        // Verify ExplorerDirectoryLoader.loadDirectorySnapshot propagates CancellationException mid-20k scan
        val cancelFs = object : com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem {
            override val mountId: String = mountId
            override val displayName: String = "Test"
            override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
            override val rootPath: String = "/"
            override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> = emptyList()
            override suspend fun listDirectory(
                path: String,
                includeHidden: Boolean,
                onScanProgress: ((Int) -> Unit)?
            ): List<ExplorerNode> {
                onScanProgress?.invoke(1_200)
                throw CancellationException("Simulated interrupted 20k pagination")
            }
            override suspend fun stat(path: String): ExplorerNode = sampleNode(mountId, path, isDir = true)
            override suspend fun openInputStream(path: String): java.io.InputStream = error("unused")
            override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): java.io.OutputStream = error("unused")
            override suspend fun openRandomAccess(path: String): com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess = error("unused")
            override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode = error("unused")
            override suspend fun rename(path: String, newName: String): ExplorerNode = error("unused")
            override suspend fun copyMoveStream(
                sourceFs: com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem,
                sourcePath: String,
                targetParentPath: String,
                targetName: String?,
                move: Boolean,
                overwrite: Boolean,
                onProgress: (Long, Long) -> Unit
            ): ExplorerNode = error("unused")
            override suspend fun delete(path: String, recursive: Boolean): Boolean = error("unused")
            override suspend fun getStorageQuota(): com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota? = null
        }
        var seenProgress = 0
        val cancelled = try {
            com.danielsapps.suite1337.ui.explorer.ExplorerDirectoryLoader.loadDirectorySnapshot(
                fs = cancelFs,
                path = "/Share/Folder01",
                includeHidden = false,
                onScanProgress = { seenProgress = it }
            )
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue("Expected CancellationException propagated from interrupted scan", cancelled)
        assertEquals(1_200, seenProgress)

        // Verify ExplorerThumbReadyRegistry tracks per-URI versions cleanly
        val ready = ExplorerThumbReadyRegistry()
        val itemKey = ready.canonicalKey(mountId, "/Share/Folder10/img_1.jpg")
        assertEquals(0, ready.versionOf(itemKey))
        ready.markReady(mountId, "/Share/Folder10/img_1.jpg")
        assertEquals(1, ready.versionOf(itemKey))
    }

    @Test
    fun `dropdown settings persist through DataStore codec and backup v2, and search finds them`() {
        val prefs = mutablePreferencesOf(
            AppSettingsKeys.keyAppThemeMode to AppThemeMode.AMOLED_BLACK.name,
            AppSettingsKeys.keyExplorerBackScrollBehavior to ExplorerBackScrollBehavior.SCROLL_TO_TOP.name,
            AppSettingsKeys.keyStreamReadAheadBufferSec to 5,
            AppSettingsKeys.keyAudiobookSmartRewindMode to AudiobookSmartRewindMode.FIXED_30S.name,
            AppSettingsKeys.keySkipSilenceThresholdMode to SkipSilenceThresholdMode.AGGRESSIVE.name,
            AppSettingsKeys.keyDefaultSyncConflictPolicy to "PREFER_NEWER",
            AppSettingsKeys.keyTransferHistoryRetentionDays to 7,
            AppSettingsKeys.keyRemoteAiReadTimeoutSec to 600,
            AppSettingsKeys.keyRemoteAiTierPreference to RemoteAiTierPreference.TIER1_LAN_ONLY.name,
            AppSettingsKeys.keyMusicVisualizerStyle to "WAVEFORM"
        )
        val mapped = AppSettingsPrefsCodec.mapPreferences(prefs)
        assertEquals(AppThemeMode.AMOLED_BLACK, mapped.appThemeMode)
        assertEquals(ExplorerBackScrollBehavior.SCROLL_TO_TOP, mapped.explorerBackScrollBehavior)
        assertEquals(5, mapped.streamReadAheadBufferSec)
        assertEquals(AudiobookSmartRewindMode.FIXED_30S, mapped.audiobookSmartRewindMode)
        assertEquals(SkipSilenceThresholdMode.AGGRESSIVE, mapped.skipSilenceThresholdMode)
        assertEquals("PREFER_NEWER", mapped.defaultSyncConflictPolicy)
        assertEquals(7, mapped.transferHistoryRetentionDays)
        assertEquals(600, mapped.remoteAiReadTimeoutSec)
        assertEquals(RemoteAiTierPreference.TIER1_LAN_ONLY, mapped.remoteAiTierPreference)
        assertEquals("WAVEFORM", mapped.musicVisualizerStyle)

        val encoded = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(exportedAtEpochMs = 1_700_000_000_000L, appSettings = mapped)
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)!!.appSettings
        assertEquals(AppThemeMode.AMOLED_BLACK, decoded.appThemeMode)
        assertEquals(ExplorerBackScrollBehavior.SCROLL_TO_TOP, decoded.explorerBackScrollBehavior)
        assertEquals(5, decoded.streamReadAheadBufferSec)
        assertEquals(AudiobookSmartRewindMode.FIXED_30S, decoded.audiobookSmartRewindMode)
        assertEquals(SkipSilenceThresholdMode.AGGRESSIVE, decoded.skipSilenceThresholdMode)
        assertEquals("PREFER_NEWER", decoded.defaultSyncConflictPolicy)
        assertEquals(7, decoded.transferHistoryRetentionDays)
        assertEquals(600, decoded.remoteAiReadTimeoutSec)
        assertEquals(RemoteAiTierPreference.TIER1_LAN_ONLY, decoded.remoteAiTierPreference)
        assertEquals("WAVEFORM", decoded.musicVisualizerStyle)

        val entries = SettingsSearchCatalog.buildEntries { "res_$it" }
        assertTrue(SettingsSearchCatalog.filter(entries, "amoled").any { it.category == SettingsCategory.NAVIGATION_FEATURES_LANGUAGE })
        assertTrue(SettingsSearchCatalog.filter(entries, "previous spot").any { it.category == SettingsCategory.STORAGE_EXPORTS })
        assertTrue(SettingsSearchCatalog.filter(entries, "crossfade").any { it.category == SettingsCategory.PLAYBACK_AUDIO_CASTING })
        assertTrue(SettingsSearchCatalog.filter(entries, "keep both").any { it.category == SettingsCategory.NETWORK_SERVERS_SYNC })
        assertTrue(SettingsSearchCatalog.filter(entries, "history retention").any { it.category == SettingsCategory.NETWORK_SERVERS_SYNC })
        assertTrue(SettingsSearchCatalog.filter(entries, "timeout").any { it.category == SettingsCategory.AI_MODELS_REMOTE_AI })
        assertEquals(1, SettingsSearchCatalog.filter(entries, "gpu ollama").size)

        // Default clamp sanity check
        assertEquals(5, AppSettingsPrefsCodec.mapPreferences(mutablePreferencesOf(AppSettingsKeys.keyStreamReadAheadBufferSec to 1)).streamReadAheadBufferSec)
        assertFalse(AppSettings().explorerBackScrollBehavior == ExplorerBackScrollBehavior.SCROLL_TO_TOP)
    }

    @Test
    fun `new and refactored Kotlin files stay strictly under 800 lines and legacy count does not grow`() {
        val repoRoot = generateSequence(File(".").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        val appSrc = File(repoRoot, "app/src")
        val allKt = appSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val bigCount = allKt.count { it.readLines().size >= 800 }
        assertTrue("Expected legacy >=800-line file count <= 93, got $bigCount", bigCount <= 93)

        val touchedPaths = listOf(
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/ExplorerViewModel.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/ExplorerPaneContent.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/RootExplorerRowItem.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/ExplorerDirectoryLoader.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/ExplorerFastScroller.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/explorer/ExplorerTabScrollMemory.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbThumbnailPackManager.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbThumbnailFolderScheduler.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbThumbnailPackCache.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbThumbnailExtractors.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbThumbnailViewportQueue.kt",
            "app/src/main/java/com/danielsapps/suite1337/core/remote/smb/SmbClientThumbIoAdapter.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/SettingsViewModel.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/SettingsScreen.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/SettingsScreenContent.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/NetworkServersSettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/SettingsCategory.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/components/SettingsDropdownRow.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/NavigationLanguageSettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/GalleryViewerPrivacySettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/StorageExportsSettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/PlaybackAudioSettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/NetworkTransferPoliciesCard.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/NetworkStorageServerFields.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/NetworkMediaServerFields.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/NetworkServerEndpointCard.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/AiModelsSettingsSection.kt",
            "app/src/main/java/com/danielsapps/suite1337/ui/settings/sections/SystemBackupAboutSettingsSection.kt"
        )
        touchedPaths.forEach { rel ->
            val f = File(repoRoot, rel)
            assertTrue("Missing file $rel", f.isFile)
            val lines = f.readLines().size
            assertTrue("$rel exceeded 760 lines ($lines)", lines < 760)
        }
    }

    private fun sampleNode(
        mountId: String,
        path: String,
        isDir: Boolean = false,
        mime: String = if (isDir) "inode/directory" else "image/jpeg",
        ext: String = if (isDir) "" else path.substringAfterLast('.', "")
    ): ExplorerNode = ExplorerNode(
        mountId = mountId,
        providerType = ExplorerProviderType.SMB,
        path = path,
        name = path.substringAfterLast('/'),
        kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
        sizeBytes = if (isDir) 0L else 2048L,
        lastModifiedMs = 1_700_000_000_000L,
        mimeType = mime,
        extension = ext,
        uriString = "smb://$mountId$path",
        isHidden = false
    )
}
