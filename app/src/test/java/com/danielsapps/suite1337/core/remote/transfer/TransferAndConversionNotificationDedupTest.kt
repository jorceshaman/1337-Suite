package com.danielsapps.suite1337.core.remote.transfer

import android.app.Notification
import android.content.ContextWrapper
import android.net.TestUriSupport
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.conversion.ConversionDestinationMode
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionExecutor
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.FfmpegEngine
import com.danielsapps.suite1337.core.media.FfmpegJobDelegate
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.ProtocolExplorerFileSystem
import com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient
import com.danielsapps.suite1337.core.remote.protocols.RemoteUploadOutcome
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.EditConversionNotificationSink
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.InMemoryActivityHistoryDao
import com.danielsapps.suite1337.data.local.InMemoryRemoteTransferDao
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferAndConversionNotificationDedupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private data class RecordedNotifEvent(
        val op: String,
        val tag: String?,
        val notificationId: Int,
        val sessionId: String? = null,
        val percent: Int? = null
    )

    private class RecordingTransferSink : TransferNotificationSink {
        val events: MutableList<RecordedNotifEvent> = Collections.synchronizedList(mutableListOf())
        val activeCards: MutableMap<Pair<String?, Int>, Int> = Collections.synchronizedMap(mutableMapOf())

        override fun notifyProgress(tag: String?, notificationId: Int, sessionId: String, snapshot: LiveTransferTelemetry, notification: Notification?) {
            events += RecordedNotifEvent("progress", tag, notificationId, sessionId, snapshot.progressPercent)
            activeCards[tag to notificationId] = snapshot.progressPercent
        }

        override fun notifySummary(tag: String?, notificationId: Int, sessionId: String, title: String, body: String, isError: Boolean, notification: Notification?) {
            events += RecordedNotifEvent("summary", tag, notificationId, sessionId, null)
            activeCards.remove(tag to notificationId)
        }

        override fun cancel(tag: String?, notificationId: Int) {
            events += RecordedNotifEvent("cancel", tag, notificationId, null, null)
            activeCards.remove(tag to notificationId)
        }

        fun uniqueIds(): Set<Int> = events.map { it.notificationId }.toSet()
        fun hasAnyNonNullTag(): Boolean = events.any { it.tag != null }
    }

    private class RecordingEditSink : EditConversionNotificationSink {
        val events: MutableList<RecordedNotifEvent> = Collections.synchronizedList(mutableListOf())
        val activeCards: MutableMap<Pair<String?, Int>, Int> = Collections.synchronizedMap(mutableMapOf())
        var maxConcurrentActive: Int = 0

        override fun notify(tag: String?, notificationId: Int, sessionId: String, title: String, percent: Int, detail: String, isForeground: Boolean) {
            events += RecordedNotifEvent(if (isForeground) "fg" else "std", tag, notificationId, sessionId, percent)
            activeCards[tag to notificationId] = percent
            synchronized(this) { if (activeCards.size > maxConcurrentActive) maxConcurrentActive = activeCards.size }
        }

        override fun cancel(tag: String?, notificationId: Int) {
            events += RecordedNotifEvent("cancel", tag, notificationId)
            activeCards.remove(tag to notificationId)
        }

        fun uniqueIds(): Set<Int> = events.map { it.notificationId }.toSet()
        fun hasAnyNonNullTag(): Boolean = events.any { it.tag != null }
    }

    @Test
    fun `delegated explorer copy to FileTransferManager posts exactly one null-tag notification id`() = runBlocking {
        val nowMs = AtomicLong(1_000L)
        val sink = RecordingTransferSink()
        val controller = TransferProgressNotificationController(
            context = null,
            elapsedClockMs = { nowMs.get() },
            throttleIntervalMs = 500L,
            notificationSink = sink
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val registry = UnifiedTransferRegistry(ResumableTransferLedger(InMemoryResumableTransferDao()), scope = scope, ownsScope = false)
            val srcDir = tempFolder.newFolder("copy_src")
            val dstDir = tempFolder.newFolder("copy_dst")
            val payload = ByteArray(256 * 1024) { (it % 127).toByte() }
            val srcFile = File(srcDir, "holiday.bin").apply { writeBytes(payload) }

            val srcFs = LocalDirectFileSystem("local_src", "Source", srcDir)
            val dstFs = LocalDirectFileSystem("local_dst", "Dest", dstDir)
            val mounts = MountRegistry.forTesting(
                listOf(
                    ExplorerMount("local_src", "Source", "Source", ExplorerProviderType.LOCAL_DIRECT, srcFs.rootPath) to srcFs,
                    ExplorerMount("local_dst", "Dest", "Dest", ExplorerProviderType.LOCAL_DIRECT, dstFs.rootPath) to dstFs
                )
            )
            val ftm = FileTransferManager(
                nullableContext = null,
                fallbackOps = null,
                mountRegistryProvider = { mounts },
                uriMigrationCoordinatorProvider = null,
                onEvictStaleUri = null,
                onRefreshHiddenMedia = null,
                notificationController = controller,
                unifiedTransferRegistry = registry,
                localFileUriResolver = { TestUriSupport.fileUri(it.absolutePath) }
            )
            val queueManager = ExplorerTransferQueueManager(
                mountRegistry = mounts,
                notificationController = controller,
                unifiedTransferRegistry = registry,
                fileTransferManagerProvider = { ftm },
                localFileUriResolver = { TestUriSupport.fileUri(it.absolutePath) }
            )
            val srcNode = srcFs.stat(srcFile.absolutePath)!!

            // Verify 500ms throttling and zero->completion transition share one ID
            val fgId = controller.prepareForegroundSession(
                sessionId = "fg-probe",
                kind = TransferOperationKind.COPY,
                initialFileName = "probe.bin",
                totalItems = 1,
                totalBytes = 10_000L,
                batchId = "probe-batch",
                sourceUri = "file:///src/probe.bin",
                destTarget = "/dst"
            )
            nowMs.set(1_200L)
            assertNull(controller.updateProgress("fg-probe", 2_000L))
            nowMs.set(1_550L)
            assertEquals(50, controller.updateProgress("fg-probe", 5_000L)?.progressPercent)
            controller.completeSession("fg-probe", 10_000L, succeededCount = 1, postSummary = true)
            assertEquals(setOf(fgId), sink.uniqueIds())
            assertTrue(sink.activeCards.isEmpty())

            sink.events.clear()
            queueManager.enqueueTransfer(
                items = listOf(srcNode),
                targetMountId = "local_dst",
                targetDirPath = dstFs.rootPath,
                isMove = false
            )
            queueManager.awaitIdleForTest()

            assertArrayEquals(payload, File(dstDir, "holiday.bin").readBytes())
            assertEquals("Expected exactly 1 notification ID across Explorer -> FileTransferManager", 1, sink.uniqueIds().size)
            assertFalse("All notify/cancel calls must pass tag = null", sink.hasAnyNonNullTag())
            assertFalse("No inner gallery:<UUID> session should be emitted", sink.events.any { it.sessionId?.startsWith("gallery:") == true })
            assertTrue("No active 0% cards may remain after completion", sink.activeCards.isEmpty())
            assertTrue(controller.activeTransfersFlow.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cancel on delegated download aborts outer and inner jobs deletes 1337part and leaves zero cards`() = runBlocking {
        val sink = RecordingTransferSink()
        val controller = TransferProgressNotificationController(
            context = null,
            elapsedClockMs = System::currentTimeMillis,
            throttleIntervalMs = 500L,
            notificationSink = sink
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
            val registry = UnifiedTransferRegistry(ledger, scope = scope, ownsScope = false)
            val dstDir = tempFolder.newFolder("dl_dst")
            val firstChunkWritten = CountDownLatch(1)
            val streamCancelled = AtomicBoolean(false)

            val fakeNode = ExplorerNode(
                mountId = "kestrel_smb",
                providerType = ExplorerProviderType.SMB,
                path = "/Media/movie.bin",
                name = "movie.bin",
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 512L * 1024L,
                lastModifiedMs = 1_700_000_000_000L,
                mimeType = "application/octet-stream",
                extension = "bin",
                uriString = "smb://KESTREL04/Media/movie.bin",
                isHidden = false
            )
            val blockingClient = object : RemoteProtocolStorageClient {
                override val serviceId = RemoteServiceId.WEBDAV
                override val mountId = "kestrel_smb"
                override val scheme = "smb"
                override val providerType = ExplorerProviderType.SMB
                override val defaultDisplayName = "KESTREL04"
                override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean) = listOf(fakeNode)
                override suspend fun stat(virtualPath: String) = if (virtualPath == fakeNode.path) fakeNode else null
                override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream = object : InputStream() {
                    private var emittedFirst = false
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (!emittedFirst) {
                            emittedFirst = true
                            val count = minOf(len, 64 * 1024)
                            for (i in 0 until count) b[off + i] = 0x5A
                            firstChunkWritten.countDown()
                            return count
                        }
                        try {
                            Thread.sleep(250L)
                        } catch (_: InterruptedException) {
                            streamCancelled.set(true)
                            return -1
                        }
                        return 1024
                    }
                    override fun close() { streamCancelled.set(true) }
                }
                override suspend fun openOutputStream(virtualPath: String, mimeType: String, append: Boolean): OutputStream = ByteArrayOutputStream()
                override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess = error("unused")
                override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource = error("unused")
                override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode = error("unused")
                override suspend fun rename(virtualPath: String, newName: String): ExplorerNode = error("unused")
                override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean = false
                override suspend fun uploadFromStream(
                    targetParentVirtualPath: String, fileName: String, mimeType: String, totalBytesHint: Long,
                    overwriteExisting: Boolean, input: InputStream, isCancelled: () -> Boolean,
                    onProgress: suspend (Long, Long) -> Unit
                ): RemoteUploadOutcome = error("unused")
                override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
                override fun evictConnections() = Unit
            }

            val remoteFs = ProtocolExplorerFileSystem(blockingClient, mountId = "kestrel_smb", displayName = "KESTREL04")
            val dstFs = LocalDirectFileSystem("local_dst", "Dest", dstDir)
            val mounts = MountRegistry.forTesting(
                listOf(
                    ExplorerMount("kestrel_smb", "KESTREL04", "KESTREL04", ExplorerProviderType.SMB, "/") to remoteFs,
                    ExplorerMount("local_dst", "Dest", "Dest", ExplorerProviderType.LOCAL_DIRECT, dstFs.rootPath) to dstFs
                )
            )
            val queueManager = ExplorerTransferQueueManager(
                mountRegistry = mounts,
                notificationController = controller,
                unifiedTransferRegistry = registry
            )

            queueManager.enqueueTransfer(listOf(fakeNode), "local_dst", dstFs.rootPath, isMove = false)
            assertTrue("First chunk must arrive before cancel", firstChunkWritten.await(5, TimeUnit.SECONDS))
            val activeSessionId = withTimeout(5_000L) {
                controller.activeTransfersFlow.first { it.isNotEmpty() }.keys.first()
            }
            val partFile = File(dstDir, ResumableTransferLedger.hiddenPartFileName("movie.bin"))
            withTimeout(5_000L) {
                while (!partFile.exists()) kotlinx.coroutines.delay(10L)
            }

            controller.cancelTransferSession(activeSessionId)
            queueManager.awaitIdleForTest()

            assertTrue("Stream must be closed/cancelled", streamCancelled.get())
            assertFalse(".1337part staging file must be deleted on cancel", partFile.exists())
            assertFalse("Final file must not exist after cancel", File(dstDir, "movie.bin").exists())
            assertEquals("Expected 1 unique notification ID", 1, sink.uniqueIds().size)
            assertFalse(sink.hasAnyNonNullTag())
            assertTrue("Zero leftover cards allowed after Cancel", sink.activeCards.isEmpty())
            assertTrue(controller.activeTransfersFlow.value.isEmpty())
            assertTrue("Ledger must remove cancelled partial transfer", ledger.getIncomplete().isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `RemoteTransferQueue shares ForegroundInfo id and controller defensively adopts duplicate 0 percent placeholders`() = runBlocking {
        var nowMs = 1_760_000_000_000L
        val sink = RecordingTransferSink()
        val controller = TransferProgressNotificationController(
            context = null,
            elapsedClockMs = { nowMs },
            throttleIntervalMs = 500L,
            notificationSink = sink
        )

        // Defensive deduplication for uncoordinated inner UUID matching existing 0% (sourceUri, destTarget)
        val outerCancelled = AtomicBoolean(false)
        val innerCancelled = AtomicBoolean(false)
        val tempCleaned = AtomicBoolean(false)
        val outerSnap = controller.startSession(
            sessionId = "outer-0",
            kind = TransferOperationKind.DOWNLOAD,
            initialFileName = "show.mkv",
            totalItems = 1,
            totalBytes = 10_000L,
            batchId = "batch-dup",
            sourceUri = "smb://KESTREL04/Media/show.mkv",
            destTarget = "/storage/emulated/0/Download",
            onCancel = { outerCancelled.set(true) }
        )
        val outerNotifId = sink.events.first().notificationId
        controller.startSession(
            sessionId = "inner-uuid",
            kind = TransferOperationKind.DOWNLOAD,
            initialFileName = "show.mkv",
            totalItems = 1,
            totalBytes = 10_000L,
            sourceUri = "smb://KESTREL04/Media/show.mkv",
            destTarget = "/storage/emulated/0/Download",
            onCancel = { innerCancelled.set(true) }
        )
        controller.registerTempCleanup("inner-uuid", "part") { tempCleaned.set(true) }
        assertEquals(0, outerSnap.progressPercent)
        assertEquals("Duplicate 0% session must adopt existing notification ID", setOf(outerNotifId), sink.uniqueIds())
        controller.cancelTransferSession("inner-uuid")
        assertTrue(outerCancelled.get() && innerCancelled.get() && tempCleaned.get())
        assertTrue(sink.activeCards.isEmpty())

        // RemoteTransferQueue worker ForegroundInfo (0 B) -> 500 ms checkpoints -> completion
        sink.events.clear()
        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.47.182:2283",
                apiKeyOrToken = "mediauser-token"
            )
        )
        val resolver = TwoTierEndpointResolver(
            configRepository = configRepo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ -> TierProbeOutcome(tier, baseUrl, true, 5L, message = "OK") },
            clockMs = { nowMs }
        )
        resolver.resolve(RemoteServiceId.IMMICH)
        val monitor = NetworkChangeMonitor(null, configRepo, resolver, debounceMs = 10L)
        monitor.onNetworkAvailable(1L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
        val policy = ServiceTransferPolicy { nowMs }
        val usageDao = InMemoryServiceUsageDao()
        val quotaMonitor = ServiceQuotaMonitor(configRepo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }), clockMs = { nowMs })
        val queue = RemoteTransferQueue(
            transferDao = InMemoryRemoteTransferDao(),
            endpointResolver = resolver,
            networkMonitor = monitor,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            localSpaceProbe = object : LocalDiskSpaceProbe { override fun availableBytes(targetLocalPath: String?) = 1_000_000_000L },
            workScheduler = RecordingTransferWorkScheduler(),
            settingsProvider = { TransferPolicySettingsSnapshot(allowMobileDataTransfers = true) },
            activityHistoryRepository = ActivityHistoryRepository(InMemoryActivityHistoryDao()) { nowMs },
            executor = RemoteTransferExecutor { task, _, _, onCheckpoint ->
                nowMs += 200L
                onCheckpoint(2_000L, null, 0L)
                nowMs += 550L
                onCheckpoint(6_000L, null, 0L)
                nowMs += 550L
                RemoteTransferExecutionResult.Succeeded(task.totalBytes, task.localUriOrPath)
            },
            clockMs = { nowMs },
            notificationController = controller
        )
        val enqueued = queue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.IMMICH,
                direction = RemoteTransferDirection.DOWNLOAD,
                title = "photo.jpg",
                localUriOrPath = "/storage/emulated/0/DCIM/photo.jpg",
                remotePath = "immich://asset/123",
                totalBytes = 10_000L
            )
        ) as TransferEnqueueOutcome.Enqueued
        val canonicalSessionId = "${RemoteTransferQueueMapping.ID_PREFIX}${enqueued.task.id}"
        val wmNotifId = controller.prepareForegroundSession(canonicalSessionId, TransferOperationKind.DOWNLOAD, "photo.jpg", 1, 10_000L, markWorkManagerOwned = true)
        assertEquals(RemoteTransferQueue.WorkerOutcome.Success, queue.executeWorkerTask(enqueued.task.id) { false })
        assertEquals(setOf(wmNotifId), sink.uniqueIds())
        assertFalse(sink.hasAnyNonNullTag())
        assertTrue(sink.activeCards.isEmpty())
    }

    @Test
    fun `FormatConversionRegistry delegation to MediaJobRouter and ArchiveManager emits at most one active notification id`() = runBlocking {
        var nowMs = 10_000L
        val sink = RecordingEditSink()
        val controller = EditConversionNotificationController(
            context = null,
            elapsedClockMs = { nowMs },
            throttleIntervalMs = 500L,
            notificationSink = sink
        )

        val convCache = tempFolder.newFolder("conv_cache")
        val convRoot = tempFolder.newFolder("conv_src")
        val archStage = tempFolder.newFolder("arch_stage")
        val testCtx = object : ContextWrapper(null) {
            override fun getCacheDir(): File = convCache
        }
        val localFs = LocalDirectFileSystem("local_conv", "Local", convRoot)
        val mounts = MountRegistry.forTesting(
            listOf(ExplorerMount("local_conv", "Local", "Local", ExplorerProviderType.LOCAL_DIRECT, localFs.rootPath) to localFs)
        )
        val archiveManager = ArchiveManager(null, mounts, explicitStagingRoot = archStage)
        val fakeMediaEngine = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                emit(MediaProgress.Queued)
                nowMs += 200L
                emit(MediaProgress.Running(30, false, EngineType.MEDIA3, "Encoding"))
                nowMs += 400L
                emit(MediaProgress.Running(80, false, EngineType.MEDIA3, "Encoding"))
                val outUri = (job as MediaJob.StudioExport).explicitOutputUri!!
                File(outUri.path!!).writeBytes(ByteArray(128) { 0x42 })
                emit(MediaProgress.Success(outputUri = outUri, engineUsed = EngineType.MEDIA3))
            }
        }
        val router = MediaJobRouter(
            media3Engine = fakeMediaEngine,
            nativeImageEngine = fakeMediaEngine,
            ffmpegEngine = FfmpegEngine(object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = fakeMediaEngine.execute(job)
            }),
            containerExtensionResolver = { "m4a" }
        )
        val executor = FormatConversionExecutor(
            context = testCtx,
            mountRegistry = mounts,
            archiveManager = archiveManager,
            exportDestinationManager = ExportDestinationManager(testCtx),
            imageTranscoder = null,
            mediaJobRouter = router,
            conversionNotificationController = controller,
            fileUriResolver = { TestUriSupport.fileUri(it.absolutePath) }
        )

        // 1. Real FormatConversionExecutor -> MediaJobRouter (AUD_WAV)
        val audioFile = File(convRoot, "voice.m4a").apply { writeBytes(ByteArray(64) { 0x11 }) }
        val audioRef = ConversionSourceRef("local_conv", audioFile.absolutePath, "file://${audioFile.absolutePath}", "voice.m4a", "audio/mp4", audioFile.length(), false)
        val batchMediaId = "conv_batch:media_1"
        val mediaNotifId = controller.startOrAdoptSession(batchMediaId, "voice.m4a", preferredNotificationId = 6001, batchId = batchMediaId, sourceUri = audioRef.uriString, targetId = FormatConversionRegistry.AUD_WAV)
        assertTrue(controller.recordAndNotify(batchMediaId, 0, "Preparing…", isForeground = true))
        val wavResult = executor.convertSingleSource(
            source = audioRef,
            target = FormatConversionRegistry.targetById(FormatConversionRegistry.AUD_WAV)!!,
            options = ConversionOptions(destinationMode = ConversionDestinationMode.SAME_FOLDER_AS_SOURCE),
            parentNotificationSessionId = batchMediaId,
            batchId = batchMediaId
        )
        assertTrue("Converted WAV must exist and be non-empty", File(wavResult.outputPath!!).length() > 0L)
        assertEquals(setOf(mediaNotifId), sink.uniqueIds())
        assertEquals(1, sink.maxConcurrentActive)
        assertFalse(sink.hasAnyNonNullTag())
        controller.endSession(batchMediaId)
        assertTrue(controller.activeNotificationIds().isEmpty())
        assertTrue(sink.activeCards.isEmpty())

        // 2. Real FormatConversionExecutor -> ArchiveManager / ComicAndArchiveTranscoderEngine (ARCH_ZIP)
        sink.events.clear()
        val tarGzFile = File(convRoot, "backup.tar.gz")
        GzipCompressorOutputStream(tarGzFile.outputStream()).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                val data = "hello-archive".toByteArray(Charsets.UTF_8)
                val entry = TarArchiveEntry("note.txt").apply { size = data.size.toLong() }
                tar.putArchiveEntry(entry)
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        val pwdKey = "job_pwd_test_arch"
        archiveManager.passwordStore.putPassword(pwdKey, "secret".toCharArray())
        val archRef = ConversionSourceRef("local_conv", tarGzFile.absolutePath, "file://${tarGzFile.absolutePath}", "backup.tar.gz", "application/gzip", tarGzFile.length(), false)
        val batchArchId = "conv_batch:arch_2"
        val archNotifId = controller.startOrAdoptSession(batchArchId, "backup.tar.gz", preferredNotificationId = 6002, batchId = batchArchId, sourceUri = archRef.uriString, targetId = FormatConversionRegistry.ARCH_ZIP)
        assertTrue(controller.recordAndNotify(batchArchId, 0, "Preparing…", isForeground = true))
        val adoptedArchId = controller.startOrAdoptSession("archive_mgr:inner", "backup.tar.gz", preferredNotificationId = 99992, batchId = batchArchId, sourceUri = archRef.uriString, targetId = FormatConversionRegistry.ARCH_ZIP)
        assertEquals(archNotifId, adoptedArchId)
        val zipResult = executor.convertSingleSource(
            source = archRef,
            target = FormatConversionRegistry.targetById(FormatConversionRegistry.ARCH_ZIP)!!,
            options = ConversionOptions(destinationMode = ConversionDestinationMode.SAME_FOLDER_AS_SOURCE, ephemeralSecretKey = pwdKey),
            parentNotificationSessionId = batchArchId,
            batchId = batchArchId
        )
        assertTrue("Converted ZIP must exist and be non-empty", File(zipResult.outputPath!!).length() > 0L)
        assertEquals(1, sink.maxConcurrentActive)
        assertTrue(sink.events.any { it.op == "cancel" && it.notificationId == 99992 && it.tag == null })
        controller.endSession(batchArchId)
        assertTrue(controller.activeNotificationIds().isEmpty())
        assertTrue(sink.activeCards.isEmpty())
        assertFalse(sink.hasAnyNonNullTag())
    }
}
