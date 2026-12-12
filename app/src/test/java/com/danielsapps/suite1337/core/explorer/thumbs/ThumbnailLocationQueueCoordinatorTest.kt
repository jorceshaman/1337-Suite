package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.FolderThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.PhotoProbeResult
import com.danielsapps.suite1337.core.remote.smb.SeekableThumbSource
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailLocationQueueCoordinatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reposToClose = CopyOnWriteArrayList<ServerConfigRepository>()

    @After
    fun tearDown() {
        reposToClose.forEach { it.close() }
        scope.cancel()
    }

    private suspend fun awaitTrue(timeoutMs: Long = 15_000L, cond: () -> Boolean) {
        withTimeout(timeoutMs) { while (!cond()) delay(15L) }
    }

    private suspend fun newServerRepo(): ServerConfigRepository {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        reposToClose += repo
        repo.saveExtraProfile(
            "srv_1",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                displayLabel = "KESTREL04",
                tier1LocalUrl = "smb://KESTREL04/ShareA"
            )
        )
        repo.saveExtraProfile(
            "srv_1b",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                displayLabel = "KESTREL04 ShareB",
                tier1LocalUrl = "smb://KESTREL04/ShareB"
            )
        )
        repo.saveExtraProfile(
            "srv_2",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                displayLabel = "BADGER07",
                tier1LocalUrl = "smb://192.168.47.182/Archive"
            )
        )
        repo.saveExtraProfile(
            "webdav_srv",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.NEXTCLOUD,
                isEnabled = true,
                displayLabel = "Nextcloud",
                tier1LocalUrl = "https://192.168.47.183/remote.php/dav"
            )
        )
        repo.saveExtraProfile(
            "srv_3",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SFTP,
                isEnabled = true,
                displayLabel = "KESTREL04",
                tier1LocalUrl = "sftp://KESTREL04:22"
            )
        )
        repo.saveExtraProfile(
            "gdrive_1",
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                isEnabled = true,
                displayLabel = "Google Drive",
                oauthAccountEmailOrName = "mediauser@example.invalid"
            )
        )
        // Wait for StateFlow replay to reflect saved extra profiles.
        awaitTrue(5_000L) { repo.extraProfilesFlow.value.size >= 6 }
        return repo
    }

    private class TrackedBackend(
        override val mountId: String,
        override val providerType: ExplorerProviderType,
        private val rootDir: File,
        private val thumbsRoot: File,
        private val serverLabel: String = "",
        private val virtualPrefix: String = "",
        private val decodeDelayMs: Long = 0L,
        private val beforeList: suspend (String) -> Unit = {},
        private val beforeDecode: suspend (ExplorerNode) -> Unit = {}
    ) : RecursiveThumbBackend {
        val listedPaths = CopyOnWriteArrayList<String>()
        val decodedPaths = CopyOnWriteArrayList<String>()
        val listCount = AtomicInteger(0)
        val openDecodeCount = AtomicInteger(0)

        private fun toVirtualPath(file: File): String {
            val raw = file.absolutePath.replace('\\', '/')
            if (virtualPrefix.isBlank()) return raw
            val base = rootDir.absolutePath.replace('\\', '/').trimEnd('/')
            val rel = raw.removePrefix(base).trimStart('/')
            return if (rel.isEmpty()) virtualPrefix else "${virtualPrefix.trimEnd('/')}/$rel"
        }

        private fun toDiskFile(virtualPath: String): File {
            if (virtualPrefix.isBlank()) return File(virtualPath)
            val normPrefix = ExplorerPathUtils.normalizePath(virtualPrefix).trimEnd('/')
            val norm = ExplorerPathUtils.normalizePath(virtualPath)
            val rel = norm.removePrefix(normPrefix).trimStart('/')
            return if (rel.isEmpty()) rootDir else File(rootDir, rel)
        }

        fun rootSpecNode(): ExplorerNode = ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = toVirtualPath(rootDir),
            name = rootDir.name,
            kind = ExplorerNodeKind.DIRECTORY,
            sizeBytes = 0L,
            lastModifiedMs = 0L,
            uriString = "",
            isHidden = false
        )

        override suspend fun listDirectory(path: String): List<ExplorerNode> {
            beforeList(path)
            listCount.incrementAndGet()
            listedPaths += path
            val dir = toDiskFile(path)
            return dir.listFiles().orEmpty().sortedBy { it.name }.map { f ->
                ExplorerNode(
                    mountId = mountId,
                    providerType = providerType,
                    path = toVirtualPath(f),
                    name = f.name,
                    kind = if (f.isDirectory) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                    sizeBytes = if (f.isFile) f.length() else 0L,
                    lastModifiedMs = f.lastModified(),
                    extension = f.extension,
                    uriString = "",
                    isHidden = f.name.startsWith(".")
                )
            }
        }

        override fun isExcludedPath(node: ExplorerNode): Boolean =
            ExplorerPathUtils.isSameOrDescendantPath(thumbsRoot.absolutePath.replace('\\', '/'), toDiskFile(node.path).absolutePath.replace('\\', '/'))

        override fun specFor(folderPath: String): MirroredThumbFolderSpec = MirroredThumbFolderSpec(
            mountId = mountId,
            providerType = providerType,
            folderPath = ExplorerPathUtils.normalizePath(folderPath),
            serverLabelOrHost = serverLabel
        )

        override suspend fun decodeWebp(node: ExplorerNode, lane: ThumbnailLane): ByteArray? {
            beforeDecode(node)
            openDecodeCount.incrementAndGet()
            decodedPaths += node.path
            if (decodeDelayMs > 0L) delay(decodeDelayMs)
            return syntheticWebp(tag = (node.name.hashCode() and 0x7F).toByte())
        }
    }

    private fun makeSpec(
        jobId: String,
        mountId: String,
        providerType: ExplorerProviderType,
        rootPath: String,
        rootName: String,
        options: RecursiveThumbOptions = RecursiveThumbOptions(),
        serverLabel: String = ""
    ) = RecursiveThumbJobSpec(
        jobId = jobId,
        mountId = mountId,
        providerTypeName = providerType.name,
        rootLabel = rootName,
        roots = listOf(RecursiveThumbRoot(rootPath, rootName)),
        options = options,
        serverLabelOrHost = serverLabel
    )

    @Test
    fun `canonical location keys resolve primary, removable volume, multi-share SMB, remote servers, cloud, and Cryptomator vaults`() = runBlocking {
        val repo = newServerRepo()
        val dummyFs = object : ExplorerFileSystem {
            override val mountId = "smb_extra_srv_1"
            override val displayName = "KESTREL04"
            override val providerType = ExplorerProviderType.SMB
            override val rootPath = "/"
            override suspend fun listDirectory(path: String, includeHidden: Boolean) = emptyList<ExplorerNode>()
            override suspend fun stat(path: String): ExplorerNode? = null
            override suspend fun openInputStream(path: String): InputStream = error("unused")
            override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream = error("unused")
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
            override suspend fun delete(path: String, recursive: Boolean) = false
            override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
        }
        val coordinator = ThumbnailLocationQueueCoordinator(
            serverConfigRepository = repo,
            cryptomatorBackingProvider = { vaultId ->
                if (vaultId == "cryptomator:vault_smb") dummyFs to "/EncryptedVault" else null
            }
        )

        assertEquals("local:primary", coordinator.resolveQueueKey("/storage/emulated/0/DCIM").keyId)
        assertEquals("local:primary", coordinator.resolveQueueKey("file:///storage/emulated/0/Pictures").keyId)
        assertEquals(
            UiText.StringResource(R.string.thumb_queue_loc_local_primary),
            coordinator.resolveQueueKey("/storage/emulated/0/DCIM").displayName
        )

        val sdKey = coordinator.resolveQueueKey("/storage/1A2B-3C4D/DCIM")
        val safSdKey = coordinator.resolveQueueKey("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3APhotos")
        assertEquals("local:volume:1A2B-3C4D", sdKey.keyId)
        assertEquals("local:volume:1A2B-3C4D", safSdKey.keyId)
        assertEquals("SD/USB", sdKey.protocolBadge)

        val smbShareA = coordinator.resolveQueueKey("smb://srv_1/ShareA")
        val smbShareB = coordinator.resolveQueueKey("smb://srv_1b/ShareB")
        val smbByHost = coordinator.resolveQueueKey("smb://KESTREL04/OtherShare")
        val smbOtherServer = coordinator.resolveQueueKey("smb://srv_2/Archive")
        assertEquals("smb:srv_1", smbShareA.keyId)
        assertEquals("smb:srv_1", smbShareB.keyId)
        assertEquals("smb:srv_1", smbByHost.keyId)
        assertEquals("smb:srv_2", smbOtherServer.keyId)
        assertEquals(
            UiText.StringResource(R.string.thumb_queue_loc_protocol_host, "SMB", "KESTREL04"),
            smbShareA.displayName
        )

        val fallbackA = coordinator.resolveQueueKey("smb://KESTREL09/ShareA")
        val fallbackB = coordinator.resolveQueueKey("smb://kestrel09:445/ShareB")
        assertEquals("smb:kestrel09:445", fallbackA.keyId)
        assertEquals(fallbackA.keyId, fallbackB.keyId)

        val ncKey = coordinator.resolveQueueKey("webdav://webdav_srv/Photos")
        assertEquals("webdav:webdav_srv", ncKey.keyId)
        assertEquals(UiText.StringResource(R.string.thumb_queue_loc_nextcloud), ncKey.displayName)

        val sftpKey = coordinator.resolveQueueKey("sftp://srv_3/home/mediauser")
        assertEquals("sftp:srv_3", sftpKey.keyId)
        assertEquals(
            UiText.StringResource(R.string.thumb_queue_loc_protocol_host, "SFTP", "KESTREL04"),
            sftpKey.displayName
        )

        val gdriveKey = coordinator.resolveQueueKey("cloud://gdrive_1/Photos")
        assertEquals("cloud:gdrive_1", gdriveKey.keyId)
        assertEquals(UiText.StringResource(R.string.thumb_queue_loc_google_drive), gdriveKey.displayName)

        val vaultKey = coordinator.resolveQueueKey("cryptomator://cryptomator:vault_smb/Secret")
        assertEquals("smb:srv_1", vaultKey.keyId)
    }

    @Test
    fun `enqueuing two jobs on local primary holds job 2 with zero files opened until job 1 completes`() = runBlocking {
        val thumbsRoot = tmp.newFolder("thumbs_a")
        val dir1 = tmp.newFolder("dir1").also { d -> (1..3).forEach { d.writeTestMedia("a_$it.jpg") } }
        val dir2 = tmp.newFolder("dir2").also { d -> (1..3).forEach { d.writeTestMedia("b_$it.jpg") } }
        val store = testStore(thumbsRoot, tmp.newFolder("fb_a"))

        val job1Started = CompletableDeferred<Unit>()
        val releaseJob1 = CompletableDeferred<Unit>()
        val timeline = CopyOnWriteArrayList<String>()

        val b1 = TrackedBackend(
            mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            rootDir = dir1, thumbsRoot = thumbsRoot,
            beforeDecode = {
                timeline += "j1_decode"
                if (job1Started.complete(Unit)) releaseJob1.await()
            }
        )
        val b2 = TrackedBackend(
            mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            rootDir = dir2, thumbsRoot = thumbsRoot,
            beforeDecode = { timeline += "j2_decode" }
        )
        val backends = mapOf("j1" to b1, "j2" to b2)
        val registry = UnifiedEditConversionRegistry()
        val coordinator = ThumbnailLocationQueueCoordinator()
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                val b = backends.getValue(spec.jobId)
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = b, options = spec.options, control = control,
                    photoWorkers = 1, videoWorkers = 0, flushBatchSize = 1, locationKeyId = "local:primary"
                )
            }
        )

        val r1 = manager.enqueueWithResult(makeSpec("j1", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir1.absolutePath.replace('\\', '/'), "Dir1"))
        val r2 = manager.enqueueWithResult(makeSpec("j2", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir2.absolutePath.replace('\\', '/'), "Dir2"))
        assertTrue(r1 is EnqueueThumbJobResult.StartedImmediately)
        assertTrue(r2 is EnqueueThumbJobResult.QueuedBehindActive && r2.queuePosition == 1)

        withTimeout(10_000L) { job1Started.await() }
        delay(200L)
        assertEquals(EditConversionJobState.QUEUED, registry.get("j2")?.state)
        assertEquals(1, registry.get("j2")?.queuePosition)
        assertEquals("Job 2 must list 0 dirs while Job 1 is running", 0, b2.listCount.get())
        assertEquals("Job 2 must open 0 files while Job 1 is running", 0, b2.openDecodeCount.get())

        releaseJob1.complete(Unit)
        awaitTrue { registry.get("j1")?.state == EditConversionJobState.COMPLETED }
        awaitTrue { registry.get("j2")?.state == EditConversionJobState.COMPLETED }

        val lastJ1 = timeline.indexOfLast { it == "j1_decode" }
        val firstJ2 = timeline.indexOfFirst { it == "j2_decode" }
        assertTrue("All Job 1 decodes must finish before Job 2 starts", lastJ1 in 0 until firstJ2)
        assertEquals(3, b1.decodedPaths.size)
        assertEquals(3, b2.decodedPaths.size)
    }

    @Test
    fun `distinct locations run concurrently while same-server SMB shares serialize and another SMB server runs independently`() = runBlocking {
        val repo = newServerRepo()
        val thumbsRoot = tmp.newFolder("thumbs_b")
        val store = testStore(thumbsRoot, tmp.newFolder("fb_b"))

        val localDir1 = tmp.newFolder("local1").also { it.writeTestMedia("l1.jpg") }
        val localDir2 = tmp.newFolder("local2").also { it.writeTestMedia("l2.jpg") }
        val smb1ShareADir = tmp.newFolder("smb1A").also { it.writeTestMedia("s1a.jpg") }
        val smb1ShareBDir = tmp.newFolder("smb1B").also { it.writeTestMedia("s1b.jpg") }
        val smb2Dir = tmp.newFolder("smb2").also { it.writeTestMedia("s2.jpg") }

        val local1Started = CompletableDeferred<Unit>()
        val smb1AStarted = CompletableDeferred<Unit>()
        val smb2Started = CompletableDeferred<Unit>()
        val releaseAllFirst = CompletableDeferred<Unit>()

        val bLocal1 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir1, thumbsRoot, beforeDecode = {
            local1Started.complete(Unit); releaseAllFirst.await()
        })
        val bLocal2 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir2, thumbsRoot)
        val bSmb1A = TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, smb1ShareADir, thumbsRoot, "KESTREL04", "/ShareA", beforeDecode = {
            smb1AStarted.complete(Unit); releaseAllFirst.await()
        })
        val bSmb1B = TrackedBackend("smb_extra_srv_1b", ExplorerProviderType.SMB, smb1ShareBDir, thumbsRoot, "KESTREL04", "/ShareB")
        val bSmb2 = TrackedBackend("smb_extra_srv_2", ExplorerProviderType.SMB, smb2Dir, thumbsRoot, "BADGER07", "/Archive", beforeDecode = {
            smb2Started.complete(Unit); releaseAllFirst.await()
        })
        val backends = mapOf("l1" to bLocal1, "l2" to bLocal2, "s1a" to bSmb1A, "s1b" to bSmb1B, "s2" to bSmb2)

        val registry = UnifiedEditConversionRegistry()
        val coordinator = ThumbnailLocationQueueCoordinator(serverConfigRepository = repo)
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                val b = backends.getValue(spec.jobId)
                val key = coordinator.resolveQueueKey(spec)
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = b, options = spec.options, control = control,
                    photoWorkers = 1, videoWorkers = 0, flushBatchSize = 1, locationKeyId = key.keyId
                )
            }
        )

        val resL1 = manager.enqueueWithResult(makeSpec("l1", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir1.absolutePath.replace('\\', '/'), "L1"))
        val resL2 = manager.enqueueWithResult(makeSpec("l2", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir2.absolutePath.replace('\\', '/'), "L2"))
        val resS1A = manager.enqueueWithResult(makeSpec("s1a", "smb_extra_srv_1", ExplorerProviderType.SMB, "/ShareA", "ShareA", serverLabel = "KESTREL04"))
        val resS1B = manager.enqueueWithResult(makeSpec("s1b", "smb_extra_srv_1b", ExplorerProviderType.SMB, "/ShareB", "ShareB", serverLabel = "KESTREL04"))
        val resS2 = manager.enqueueWithResult(makeSpec("s2", "smb_extra_srv_2", ExplorerProviderType.SMB, "/Archive", "Archive", serverLabel = "BADGER07"))

        assertTrue(resL1 is EnqueueThumbJobResult.StartedImmediately)
        assertTrue(resL2 is EnqueueThumbJobResult.QueuedBehindActive && resL2.queuePosition == 1)
        assertTrue(resS1A is EnqueueThumbJobResult.StartedImmediately)
        assertTrue(resS1B is EnqueueThumbJobResult.QueuedBehindActive && resS1B.queuePosition == 1)
        assertEquals("smb:srv_1", resS1B.locationKey.keyId)
        assertTrue(resS2 is EnqueueThumbJobResult.StartedImmediately)
        assertEquals("smb:srv_2", resS2.locationKey.keyId)

        withTimeout(10_000L) {
            local1Started.await()
            smb1AStarted.await()
            smb2Started.await()
        }
        delay(200L)
        assertEquals(0, bLocal2.openDecodeCount.get())
        assertEquals(0, bSmb1B.openDecodeCount.get())

        releaseAllFirst.complete(Unit)
        awaitTrue { listOf("l1", "l2", "s1a", "s1b", "s2").all { registry.get(it)?.state == EditConversionJobState.COMPLETED } }
        assertEquals(1, bLocal2.openDecodeCount.get())
        assertEquals(1, bSmb1B.openDecodeCount.get())
    }

    @Test
    fun `cancelling active job preserves flushed thumbs db and promotes waiting job immediately`() = runBlocking {
        val thumbsRoot = tmp.newFolder("thumbs_c1")
        val store = testStore(thumbsRoot, tmp.newFolder("fb_c1"))
        val dir1 = tmp.newFolder("c_dir1").also { d -> (1..8).forEach { d.writeTestMedia("f_$it.jpg") } }
        val dir2 = tmp.newFolder("c_dir2").also { d -> (1..2).forEach { d.writeTestMedia("g_$it.jpg") } }

        val b1 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir1, thumbsRoot, decodeDelayMs = 30L)
        val b2 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir2, thumbsRoot)
        val backends = mapOf("j1" to b1, "j2" to b2)
        val registry = UnifiedEditConversionRegistry()
        val coordinator = ThumbnailLocationQueueCoordinator()
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = backends.getValue(spec.jobId), options = spec.options,
                    control = control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 2
                )
            }
        )

        manager.enqueueWithResult(makeSpec("j1", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir1.absolutePath.replace('\\', '/'), "D1"))
        manager.enqueueWithResult(makeSpec("j2", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir2.absolutePath.replace('\\', '/'), "D2"))

        val spec1 = b1.specFor(dir1.absolutePath.replace('\\', '/'))
        awaitTrue {
            val db = store.resolveDbFile(spec1)
            db != null && db.isFile && store.inspectDatabase(db).entryCount >= 2
        }
        val db1 = store.resolveDbFile(spec1)!!
        val flushedBeforeCancel = store.inspectDatabase(db1).entryCount
        val staleTmp = File(db1.parentFile, MirroredThumbDbStore.DB_TMP_FILE_NAME).also { it.writeBytes(byteArrayOf(1, 2)) }

        registry.cancel("j1")
        awaitTrue { registry.get("j1")?.state == EditConversionJobState.CANCELLED }
        awaitTrue { registry.get("j2")?.state == EditConversionJobState.COMPLETED }

        assertFalse(staleTmp.exists())
        assertTrue(store.inspectDatabase(db1).entryCount >= flushedBeforeCancel)
        assertEquals(2, b2.decodedPaths.size)
    }

    @Test
    fun `pausing active job flushes in-flight items and promotes waiting job, then resume re-queues cleanly`() = runBlocking {
        val thumbsRoot = tmp.newFolder("thumbs_c2")
        val store = testStore(thumbsRoot, tmp.newFolder("fb_c2"))
        val dir1 = tmp.newFolder("p_dir1").also { d -> (1..6).forEach { d.writeTestMedia("p_$it.jpg") } }
        val dir2 = tmp.newFolder("p_dir2").also { d -> (1..2).forEach { d.writeTestMedia("q_$it.jpg") } }
        val dir2Started = CompletableDeferred<Unit>()
        val releaseDir2 = CompletableDeferred<Unit>()

        val b1 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir1, thumbsRoot, decodeDelayMs = 25L)
        val b2 = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir2, thumbsRoot, beforeDecode = {
            dir2Started.complete(Unit); releaseDir2.await()
        })
        val backends = mapOf("p1" to b1, "p2" to b2)
        val registry = UnifiedEditConversionRegistry()
        val coordinator = ThumbnailLocationQueueCoordinator()
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = backends.getValue(spec.jobId), options = spec.options,
                    control = control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 2
                )
            }
        )

        manager.enqueueWithResult(makeSpec("p1", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir1.absolutePath.replace('\\', '/'), "P1"))
        manager.enqueueWithResult(makeSpec("p2", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, dir2.absolutePath.replace('\\', '/'), "P2"))

        awaitTrue { b1.decodedPaths.size >= 2 }
        registry.pause("p1")
        withTimeout(10_000L) { dir2Started.await() }
        assertEquals(EditConversionJobState.PAUSED, registry.get("p1")?.state)
        val spec1 = b1.specFor(dir1.absolutePath.replace('\\', '/'))
        val flushedAtPause = store.inspectDatabase(store.resolveDbFile(spec1)!!).entryCount
        assertEquals(b1.decodedPaths.size, flushedAtPause)

        // Resuming p1 while p2 owns the location places p1 at Queued #1 without overlapping p2.
        registry.resume("p1")
        assertEquals(EditConversionJobState.QUEUED, registry.get("p1")?.state)
        assertEquals(1, registry.get("p1")?.queuePosition)
        delay(150L)
        assertEquals(flushedAtPause, b1.decodedPaths.size)

        releaseDir2.complete(Unit)
        awaitTrue { registry.get("p2")?.state == EditConversionJobState.COMPLETED }
        awaitTrue { registry.get("p1")?.state == EditConversionJobState.COMPLETED }
        assertEquals(6, b1.decodedPaths.toSet().size)
        assertEquals(6, store.inspectDatabase(store.resolveDbFile(spec1)!!).entryCount)
    }

    @Test
    fun `runNext reorders slot 2 to slot 1 and cancelQueuedForLocation cancels only queued items for that location`() = runBlocking {
        val repo = newServerRepo()
        val thumbsRoot = tmp.newFolder("thumbs_c3")
        val store = testStore(thumbsRoot, tmp.newFolder("fb_c3"))

        val s1 = tmp.newFolder("s1").also { it.writeTestMedia("1.jpg") }
        val s2 = tmp.newFolder("s2").also { it.writeTestMedia("2.jpg") }
        val s3 = tmp.newFolder("s3").also { it.writeTestMedia("3.jpg") }
        val s4 = tmp.newFolder("s4").also { it.writeTestMedia("4.jpg") }
        val l1 = tmp.newFolder("l1").also { it.writeTestMedia("l1.jpg") }
        val l2 = tmp.newFolder("l2").also { it.writeTestMedia("l2.jpg") }

        val firstSmbStarted = CompletableDeferred<Unit>()
        val releaseFirstSmb = CompletableDeferred<Unit>()
        val releaseFirstLocal = CompletableDeferred<Unit>()
        val smbCompletionOrder = CopyOnWriteArrayList<String>()

        val backends = mapOf(
            "s1" to TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, s1, thumbsRoot, "KESTREL04", "/S1", beforeDecode = {
                firstSmbStarted.complete(Unit); releaseFirstSmb.await(); smbCompletionOrder += "s1"
            }),
            "s2" to TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, s2, thumbsRoot, "KESTREL04", "/S2", beforeDecode = { smbCompletionOrder += "s2" }),
            "s3" to TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, s3, thumbsRoot, "KESTREL04", "/S3", beforeDecode = { smbCompletionOrder += "s3" }),
            "s4" to TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, s4, thumbsRoot, "KESTREL04", "/S4", beforeDecode = { smbCompletionOrder += "s4" }),
            "l1" to TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, l1, thumbsRoot, beforeDecode = { releaseFirstLocal.await() }),
            "l2" to TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, l2, thumbsRoot)
        )

        val registry = UnifiedEditConversionRegistry()
        val coordinator = ThumbnailLocationQueueCoordinator(serverConfigRepository = repo)
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = backends.getValue(spec.jobId), options = spec.options,
                    control = control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 1
                )
            }
        )

        manager.enqueueWithResult(makeSpec("s1", "smb_extra_srv_1", ExplorerProviderType.SMB, "/S1", "S1", serverLabel = "KESTREL04"))
        manager.enqueueWithResult(makeSpec("s2", "smb_extra_srv_1", ExplorerProviderType.SMB, "/S2", "S2", serverLabel = "KESTREL04"))
        manager.enqueueWithResult(makeSpec("s3", "smb_extra_srv_1", ExplorerProviderType.SMB, "/S3", "S3", serverLabel = "KESTREL04"))
        manager.enqueueWithResult(makeSpec("s4", "smb_extra_srv_1", ExplorerProviderType.SMB, "/S4", "S4", serverLabel = "KESTREL04"))
        manager.enqueueWithResult(makeSpec("l1", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, l1.absolutePath.replace('\\', '/'), "L1"))
        manager.enqueueWithResult(makeSpec("l2", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, l2.absolutePath.replace('\\', '/'), "L2"))

        withTimeout(10_000L) { firstSmbStarted.await() }
        assertEquals(1, registry.get("s2")?.queuePosition)
        assertEquals(2, registry.get("s3")?.queuePosition)
        assertEquals(3, registry.get("s4")?.queuePosition)

        // Promote s3 (#2 -> #1) ahead of s2 (#1 -> #2).
        registry.runNext("s3")
        assertEquals(1, registry.get("s3")?.queuePosition)
        assertEquals(2, registry.get("s2")?.queuePosition)

        // Cancel s4 first by reordering? No, verify batch cancel only kills waiting jobs on smb:srv_1.
        // Test Run Next execution order on s1 -> s3 -> s2, and batch cancelQueuedForLocation afterwards.
        releaseFirstSmb.complete(Unit)
        awaitTrue { smbCompletionOrder.size == 4 }
        assertEquals(listOf("s1", "s3", "s2", "s4"), smbCompletionOrder.toList())

        // Now verify cancelQueuedForLocation leaves local active/queued jobs intact while cancelling queued smb jobs.
        val holdSmb = tmp.newFolder("holdSmb").also { it.writeTestMedia("h.jpg") }
        val dropSmb = tmp.newFolder("dropSmb").also { it.writeTestMedia("d.jpg") }
        val holdStarted = CompletableDeferred<Unit>()
        val releaseHold = CompletableDeferred<Unit>()
        val bHold = TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, holdSmb, thumbsRoot, "KESTREL04", "/Hold", beforeDecode = {
            holdStarted.complete(Unit); releaseHold.await()
        })
        val bDrop = TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, dropSmb, thumbsRoot, "KESTREL04", "/Drop")
        val extraBackends = backends + mapOf("hold" to bHold, "drop" to bDrop)
        val reg2 = UnifiedEditConversionRegistry()
        val coord2 = ThumbnailLocationQueueCoordinator(serverConfigRepository = repo)
        val holdL = tmp.newFolder("holdL").also { it.writeTestMedia("hl.jpg") }
        val waitL = tmp.newFolder("waitL").also { it.writeTestMedia("wl.jpg") }
        val releaseHoldL = CompletableDeferred<Unit>()
        val bHoldL = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, holdL, thumbsRoot, beforeDecode = { releaseHoldL.await() })
        val bWaitL = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, waitL, thumbsRoot)
        val allBackends2 = extraBackends + mapOf("hl" to bHoldL, "wl" to bWaitL)
        val mgr3 = RecursiveThumbnailJobManager(
            scope = scope,
            registry = reg2,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coord2,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = allBackends2.getValue(spec.jobId), options = spec.options,
                    control = control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 1
                )
            }
        )
        mgr3.enqueueWithResult(makeSpec("hold", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Hold", "Hold", serverLabel = "KESTREL04"))
        mgr3.enqueueWithResult(makeSpec("drop", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Drop", "Drop", serverLabel = "KESTREL04"))
        mgr3.enqueueWithResult(makeSpec("hl", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, holdL.absolutePath.replace('\\', '/'), "HL"))
        mgr3.enqueueWithResult(makeSpec("wl", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, waitL.absolutePath.replace('\\', '/'), "WL"))
        withTimeout(10_000L) { holdStarted.await() }
        assertEquals(1, reg2.get("drop")?.queuePosition)
        assertEquals(1, reg2.get("wl")?.queuePosition)

        reg2.cancelQueuedForLocation("smb:srv_1")
        assertEquals(EditConversionJobState.CANCELLED, reg2.get("drop")?.state)
        assertEquals(EditConversionJobState.RUNNING, reg2.get("hold")?.state)
        assertEquals(EditConversionJobState.QUEUED, reg2.get("wl")?.state)
        assertEquals(0, bDrop.openDecodeCount.get())

        releaseHold.complete(Unit)
        releaseHoldL.complete(Unit)
        releaseFirstLocal.complete(Unit)
        awaitTrue { reg2.get("hold")?.state == EditConversionJobState.COMPLETED }
        awaitTrue { reg2.get("wl")?.state == EditConversionJobState.COMPLETED }
        awaitTrue { registry.get("l2")?.state == EditConversionJobState.COMPLETED }
    }

    @Test
    fun `duplicate and child-subtree coalescing respect superset options`() = runBlocking {
        val repo = newServerRepo()
        val coordinator = ThumbnailLocationQueueCoordinator(serverConfigRepository = repo)

        val parent = makeSpec("p", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Photos", "Photos", RecursiveThumbOptions(skipExisting = true, includeVideos = true, includeHiddenSubfolders = false))
        assertTrue(coordinator.submit(parent) is ThumbnailLocationQueueCoordinator.SubmitDecision.StartNow)

        // Exact duplicate -> deduplicated active (#1)
        val exactDup = makeSpec("d1", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Photos", "Photos", parent.options)
        val dupRes = coordinator.submit(exactDup)
        assertTrue(dupRes is ThumbnailLocationQueueCoordinator.SubmitDecision.Deduplicated && dupRes.existingJobId == "p" && dupRes.isActiveNow)

        // Child subtree with same options -> deduplicated active (#1)
        val childSame = makeSpec("d2", "smb_extra_srv_1b", ExplorerProviderType.SMB, "/Photos/2025/Trips", "Trips", parent.options)
        val childRes = coordinator.submit(childSame)
        assertTrue(childRes is ThumbnailLocationQueueCoordinator.SubmitDecision.Deduplicated && childRes.existingJobId == "p")

        // Child subtree with rebuild (skipExisting=false) over skipExisting=true -> NOT covered, queued #1
        val childRebuild = makeSpec("q1", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Photos/2025", "2025", RecursiveThumbOptions(skipExisting = false, includeVideos = true, includeHiddenSubfolders = false))
        val rebuildRes = coordinator.submit(childRebuild)
        assertTrue(rebuildRes is ThumbnailLocationQueueCoordinator.SubmitDecision.Queued && rebuildRes.queuePosition == 1)

        // Grandchild matching queued rebuild's options -> deduplicated behind q1 (#1)
        val grandChild = makeSpec("d3", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Photos/2025/Summer", "Summer", childRebuild.options)
        val grandRes = coordinator.submit(grandChild)
        assertTrue(grandRes is ThumbnailLocationQueueCoordinator.SubmitDecision.Deduplicated && grandRes.existingJobId == "q1" && !grandRes.isActiveNow && grandRes.queuePosition == 1)

        // Requesting hidden subfolders when existing jobs exclude hidden -> NOT covered, queued #2
        val childHidden = makeSpec("q2", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Photos/Private", "Private", RecursiveThumbOptions(skipExisting = true, includeVideos = true, includeHiddenSubfolders = true))
        val hiddenRes = coordinator.submit(childHidden)
        assertTrue(hiddenRes is ThumbnailLocationQueueCoordinator.SubmitDecision.Queued && hiddenRes.queuePosition == 2)

        // Requesting videos when a parent job has includeVideos=false -> NOT covered
        val noVidParent = makeSpec("nv", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, "/storage/emulated/0/DCIM", "DCIM", RecursiveThumbOptions(includeVideos = false))
        assertTrue(coordinator.submit(noVidParent) is ThumbnailLocationQueueCoordinator.SubmitDecision.StartNow)
        val wantVidChild = makeSpec("wv", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, "/storage/emulated/0/DCIM/Camera", "Camera", RecursiveThumbOptions(includeVideos = true))
        assertTrue(coordinator.submit(wantVidChild) is ThumbnailLocationQueueCoordinator.SubmitDecision.Queued)
    }

    @Test
    fun `active SMB transfer on srv_1 pauses only srv_1 thumbnail queue without pausing local primary`() = runBlocking {
        val repo = newServerRepo()
        val activeTransfers = ConcurrentHashMap.newKeySet<String>()
        activeTransfers += "smb_extra_srv_1"

        val thumbsRoot = tmp.newFolder("thumbs_e")
        val store = testStore(thumbsRoot, tmp.newFolder("fb_e"))
        val smbDir = tmp.newFolder("smb_e").also { it.writeTestMedia("s1.jpg"); it.writeTestMedia("s2.jpg") }
        val localDir = tmp.newFolder("local_e").also { it.writeTestMedia("l1.jpg"); it.writeTestMedia("l2.jpg") }
        val bSmb = TrackedBackend("smb_extra_srv_1", ExplorerProviderType.SMB, smbDir, thumbsRoot, "KESTREL04", "/Media")
        val bLocal = TrackedBackend(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir, thumbsRoot)
        val backends = mapOf("smb_job" to bSmb, "local_job" to bLocal)

        val coordinator = ThumbnailLocationQueueCoordinator(
            serverConfigRepository = repo,
            isTransferActive = { id -> id.lowercase() in activeTransfers }
        )
        val registry = UnifiedEditConversionRegistry()
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            locationQueueCoordinator = coordinator,
            generatorFactory = { spec, control, _ ->
                val key = coordinator.resolveQueueKey(spec)
                RecursiveFolderThumbnailGenerator(
                    store = store, backend = backends.getValue(spec.jobId), options = spec.options,
                    control = control, photoWorkers = 2, videoWorkers = 0, flushBatchSize = 1,
                    locationKeyId = key.keyId,
                    isLocationTransferActive = { coordinator.isTransferActiveForLocation(key) }
                )
            }
        )

        manager.enqueueWithResult(makeSpec("smb_job", "smb_extra_srv_1", ExplorerProviderType.SMB, "/Media", "Media", serverLabel = "KESTREL04"))
        manager.enqueueWithResult(makeSpec("local_job", MountRegistry.PRIMARY_LOCAL_MOUNT_ID, ExplorerProviderType.LOCAL_DIRECT, localDir.absolutePath.replace('\\', '/'), "LocalMedia"))

        awaitTrue { registry.get("local_job")?.state == EditConversionJobState.COMPLETED }
        assertEquals(2, bLocal.decodedPaths.size)
        awaitTrue { registry.get("smb_job")?.state == EditConversionJobState.DELAYED }
        assertEquals(EditConversionDelayReason.PAUSED_FOR_TRANSFER, registry.get("smb_job")?.delayReason)
        assertEquals("KESTREL04", registry.get("smb_job")?.transferHostLabel)
        assertEquals(0, bSmb.openDecodeCount.get())

        activeTransfers.clear()
        awaitTrue { registry.get("smb_job")?.state == EditConversionJobState.COMPLETED }
        assertEquals(2, bSmb.decodedPaths.size)
    }

    @Test
    fun `fair permit pool alternates round-robin across active locations and respects bounds`() = runBlocking {
        val pool = FairLocationThumbPermitPool(Semaphore(2), Semaphore(1))
        val activeNow = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val grantedOrder = CopyOnWriteArrayList<String>()

        // Hold both permits initially so waiters from both locations accumulate in the queue.
        pool.acquire(ThumbnailLane.PHOTO, "init1")
        pool.acquire(ThumbnailLane.PHOTO, "init2")
        val waiters = (1..3).map { i ->
            scope.async {
                pool.acquire(ThumbnailLane.PHOTO, "local:primary")
                val n = activeNow.incrementAndGet()
                peakActive.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                grantedOrder += "L$i"
                delay(15L)
                activeNow.decrementAndGet()
                pool.release(ThumbnailLane.PHOTO)
            }
        } + (1..3).map { i ->
            scope.async {
                pool.acquire(ThumbnailLane.PHOTO, "smb:srv_1")
                val n = activeNow.incrementAndGet()
                peakActive.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                grantedOrder += "S$i"
                delay(15L)
                activeNow.decrementAndGet()
                pool.release(ThumbnailLane.PHOTO)
            }
        }
        delay(80L)
        pool.release(ThumbnailLane.PHOTO)
        pool.release(ThumbnailLane.PHOTO)
        withTimeout(10_000L) { waiters.awaitAll() }
        assertEquals(6, grantedOrder.size)
        assertTrue("Total concurrent permits must never exceed 2", peakActive.get() <= 2)
        // First 4 grants should include both locations (round-robin fairness, no starvation).
        val firstFour = grantedOrder.take(4)
        assertTrue("Expected both local and SMB in first 4 grants, got $grantedOrder", firstFour.any { it.startsWith("L") } && firstFour.any { it.startsWith("S") })
    }

    @Test
    fun `scheduler yields Tier 2 off-screen work when location queue job is active while decoding Tier 0 immediately`() = runBlocking {
        val manager = SmbThumbnailPackManager(tmp.newFolder("sched_cache"), photoThumbPermits = 1, videoThumbPermits = 1)
        val thumbsRoot = tmp.newFolder("sched_thumbs")
        val store = testStore(thumbsRoot, tmp.newFolder("sched_fb"))
        manager.folderScheduler.mirroredThumbDbStore = store
        val yieldActive = AtomicInteger(1)
        manager.folderScheduler.shouldYieldTier2ForMount = { _, _ -> yieldActive.get() > 0 }

        val decodedNames = CopyOnWriteArrayList<String>()
        val tier0Done = CompletableDeferred<Unit>()
        // Place off.jpg at index 41 (past LOOKAHEAD_AFTER = 36) so it is genuinely Tier 2.
        val nodes = buildList {
            add(ExplorerNode("smb_t", ExplorerProviderType.SMB, "/F/vis.jpg", "vis.jpg", ExplorerNodeKind.FILE, 100L, TEST_MTIME, "image/jpeg", "jpg", "", false))
            repeat(40) { i ->
                add(ExplorerNode("smb_t", ExplorerProviderType.SMB, "/F/note_$i.txt", "note_$i.txt", ExplorerNodeKind.FILE, 10L, TEST_MTIME, "text/plain", "txt", "", false))
            }
            add(ExplorerNode("smb_t", ExplorerProviderType.SMB, "/F/off.jpg", "off.jpg", ExplorerNodeKind.FILE, 100L, TEST_MTIME, "image/jpeg", "jpg", "", false))
        }
        val adapter = object : FolderThumbIoAdapter {
            override suspend fun readPackBytes(folderPath: String, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): ByteArray? = null
            override suspend fun writePackAtomic(folderPath: String, packBytes: ByteArray, onBeforeCommitCheck: suspend () -> Unit, onAccessDenied: () -> Unit) = false
            override fun mirrorPackLocally(folderPath: String, pack: SmbThumbnailPackCache.ParsedPack) = Unit
            override suspend fun readPhotoOrPreview(node: ExplorerNode, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): PhotoProbeResult {
                decodedNames += node.name
                if (node.name == "vis.jpg") tier0Done.complete(Unit)
                return PhotoProbeResult.EncodedEntry(
                    SmbThumbnailPackCache.ThumbEntry(node.name, node.sizeBytes, node.lastModifiedMs, 256, 256, SmbThumbnailPackCache.ThumbFormat.WEBP, syntheticWebp())
                )
            }
            override suspend fun <T> withVideoSeekableSource(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit,
                checkActive: () -> Unit,
                block: suspend (SeekableThumbSource) -> T
            ): T? = null
        }

        val epoch = manager.cancelAndAdvanceEpoch("tab1", "smb_t", "/F")
        val sweep = scope.async {
            manager.folderScheduler.warmFolder(
                requestEpoch = epoch,
                mountId = "smb_t",
                folderPath = "/F",
                nodes = nodes,
                mode = ExplorerRemoteThumbMode.SHARED_PACK,
                initialVisibleRange = 0..0,
                initialVisiblePaths = setOf("/F/vis.jpg"),
                ioAdapter = adapter,
                tabId = "tab1"
            )
        }
        withTimeout(10_000L) { tier0Done.await() }
        delay(250L)
        assertEquals(listOf("vis.jpg"), decodedNames.toList())
        yieldActive.set(0)
        withTimeout(10_000L) { sweep.await() }
        assertEquals(setOf("vis.jpg", "off.jpg"), decodedNames.toSet())
    }

    @Test
    fun `cryptomator vault prewarm writes zero thumbs db files to disk and keeps bytes RAM only`() = runBlocking {
        val thumbsRoot = tmp.newFolder("vault_thumbs")
        val store = testStore(thumbsRoot, tmp.newFolder("vault_fb"))
        val vaultDir = tmp.newFolder("vault_files").also { it.writeTestMedia("secret.jpg") }
        val backend = TrackedBackend(
            mountId = "cryptomator:v1",
            providerType = ExplorerProviderType.CRYPTOMATOR,
            rootDir = vaultDir,
            thumbsRoot = thumbsRoot
        )
        val gen = RecursiveFolderThumbnailGenerator(
            store = store,
            backend = backend,
            options = RecursiveThumbOptions(allowCryptomatorRamPrewarm = true),
            photoWorkers = 1,
            videoWorkers = 0
        )
        val result = gen.run(listOf(backend.rootSpecNode()))
        assertEquals(RecursiveThumbStatus.COMPLETED, result.status)
        assertEquals(1, backend.decodedPaths.size)
        val spec = backend.specFor(vaultDir.absolutePath.replace('\\', '/'))
        val node = backend.nodeListFile(File(vaultDir, "secret.jpg"))
        assertTrue(store.readRamOnlyWebpSync(spec, node.name, node.sizeBytes, node.lastModifiedMs) != null)
        assertTrue(
            "Cryptomator must never persist thumbs.1337db files to disk",
            thumbsRoot.walkTopDown().none { it.name.equals(MirroredThumbDbStore.DB_FILE_NAME, ignoreCase = true) }
        )
    }

    private fun TrackedBackend.nodeListFile(f: File): ExplorerNode = ExplorerNode(
        mountId = mountId,
        providerType = providerType,
        path = f.absolutePath.replace('\\', '/'),
        name = f.name,
        kind = ExplorerNodeKind.FILE,
        sizeBytes = f.length(),
        lastModifiedMs = f.lastModified(),
        extension = f.extension,
        uriString = "",
        isHidden = false
    )
}
