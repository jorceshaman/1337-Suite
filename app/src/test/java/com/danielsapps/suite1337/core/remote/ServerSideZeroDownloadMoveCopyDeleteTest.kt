package com.danielsapps.suite1337.core.remote

import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.cloud.CloudExplorerFileSystem
import com.danielsapps.suite1337.core.remote.cloud.DropboxStorageClient
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.ProtocolExplorerFileSystem
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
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

class ServerSideZeroDownloadMoveCopyDeleteTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val noOpSink = object : HostServerEventSink {
        override fun onClientConnected(client: ConnectedClientInfo) = Unit
        override fun onClientUpdated(clientId: String, username: String?, bytesDelta: Long) = Unit
        override fun onClientDisconnected(clientId: String) = Unit
        override fun onTransferActivity(bytesDelta: Long) = Unit
        override fun onLog(protocol: LanProtocol, level: String, message: String) = Unit
    }

    @Test
    fun `smb moveOnServer copyChunk copyOnServer fallback and 1-packet trash transfer zero client bytes`() = runBlocking {
        val root = tempFolder.newFolder("smb_ops_root")
        File(root, "SrcDir").mkdirs()
        File(root, "DstDir").mkdirs()
        File(root, "FolderToTrash/sub").mkdirs()

        val payload = ByteArray(2 * 1024 * 1024) { i -> ((i * 31 + 3) and 0xFF).toByte() }
        File(root, "SrcDir/big.bin").writeBytes(payload)
        File(root, "FolderToTrash/sub/nested.dat").writeBytes(ByteArray(64 * 1024) { 0x5A })

        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = root.absolutePath,
                smbPort = 0,
                smbShareName = "Data",
                readOnly = false,
                requireAuth = true,
                username = "mediauser",
                password = "secret",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    displayLabel = "KESTREL04",
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/Data",
                    username = "mediauser",
                    password = "secret",
                    domainOrShare = "Data"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val pool = SmbSessionPool()
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            val fs = SmbExplorerFileSystem(client, displayName = "KESTREL04")
            try {
                // 1. Same-share server-side move via DiskEntry.rename (0 client bytes)
                server.resetMetrics()
                val moved = fs.moveOnServer(fs, "/SrcDir/big.bin", "/DstDir", "moved.bin", overwrite = false)
                assertNotNull(moved)
                assertEquals(0L, server.clientReadBytes.get())
                assertEquals(0L, server.clientWriteBytes.get())
                assertTrue(server.renameCalls.get() >= 1)
                assertFalse(File(root, "SrcDir/big.bin").exists())
                assertArrayEquals(payload, File(root, "DstDir/moved.bin").readBytes())

                // 2. Same-share server-side copy via FSCTL_SRV_COPYCHUNK (File.remoteCopyTo, 0 client bytes)
                server.resetMetrics()
                server.copyChunkSupported = true
                val copied = fs.copyOnServer(fs, "/DstDir/moved.bin", "/SrcDir", "cloned.bin", overwrite = true)
                assertNotNull(copied)
                assertTrue("Expected FSCTL_SRV_COPYCHUNK call", server.copyChunkCalls.get() > 0)
                assertEquals(0L, server.clientReadBytes.get())
                assertEquals(0L, server.clientWriteBytes.get())
                assertArrayEquals(payload, File(root, "SrcDir/cloned.bin").readBytes())

                // 3. Server returning STATUS_NOT_SUPPORTED falls back transparently to chunked streaming
                server.resetMetrics()
                server.copyChunkSupported = false
                val fallbackCopied = fs.copyMoveStream(
                    sourceFs = fs,
                    sourcePath = "/SrcDir/cloned.bin",
                    targetParentPath = "/DstDir",
                    targetName = "fallback.bin",
                    move = false,
                    overwrite = true
                )
                assertEquals("/DstDir/fallback.bin", fallbackCopied.path)
                assertTrue(server.clientReadBytes.get() >= payload.size.toLong())
                assertTrue(server.clientWriteBytes.get() >= payload.size.toLong())
                assertArrayEquals(payload, File(root, "DstDir/fallback.bin").readBytes())

                // 4. Instant .1337trash move of non-empty folder tree (1 rename call, 0 client bytes)
                server.resetMetrics()
                val trashed = fs.moveToServerTrash("/FolderToTrash", epochMs = 1_700_000_000_000L)
                assertNotNull(trashed)
                assertEquals("/.1337trash/1700000000000_FolderToTrash", trashed!!.path)
                assertEquals(0L, server.clientReadBytes.get())
                assertEquals(0L, server.clientWriteBytes.get())
                assertEquals(1, server.renameCalls.get())
                assertFalse(File(root, "FolderToTrash").exists())
                assertTrue(File(root, ".1337trash/1700000000000_FolderToTrash/sub/nested.dat").isFile)
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `webdav executes single MOVE COPY and DELETE with zero GET or PUT body bytes`() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { ex ->
            val method = ex.requestMethod.uppercase()
            val path = ex.requestURI.rawPath
            requests.add("$method $path")
            when (method) {
                "OPTIONS" -> {
                    ex.responseHeaders.add("DAV", "1, 2")
                    ex.sendResponseHeaders(200, -1)
                }
                "MKCOL" -> ex.sendResponseHeaders(201, -1)
                "MOVE" -> {
                    assertNotNull(ex.requestHeaders.getFirst("Destination"))
                    assertEquals("F", ex.requestHeaders.getFirst("Overwrite"))
                    ex.sendResponseHeaders(201, -1)
                }
                "COPY" -> {
                    assertNotNull(ex.requestHeaders.getFirst("Destination"))
                    assertEquals("infinity", ex.requestHeaders.getFirst("Depth"))
                    ex.sendResponseHeaders(201, -1)
                }
                "DELETE" -> ex.sendResponseHeaders(204, -1)
                else -> ex.sendResponseHeaders(405, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.WEBDAV,
                    isEnabled = true,
                    tier1LocalUrl = "$baseUrl/dav",
                    username = "mediauser",
                    password = "secret"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val client = WebDavStorageClient(repo, resolver, policy, monitor)
            val fs = ProtocolExplorerFileSystem(client)

            assertNotNull(fs.moveOnServer(fs, "/Docs/a.bin", "/Archive", "a.bin", overwrite = false))
            assertNotNull(fs.copyOnServer(fs, "/Archive/a.bin", "/Backup", "a.bin", overwrite = true))
            assertTrue(fs.delete("/Archive", recursive = true))

            assertEquals(1, requests.count { it == "MOVE /dav/Docs/a.bin" })
            assertEquals(1, requests.count { it == "COPY /dav/Archive/a.bin" })
            assertEquals(1, requests.count { it == "DELETE /dav/Archive" })
            assertTrue(requests.none { it.startsWith("GET ") || it.startsWith("PUT ") })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun `s3 uses x-amz-copy-source and batches 2400 deletes into three DeleteObjects requests with Content-MD5`() = runBlocking {
        val deleteBatchSizes = CopyOnWriteArrayList<Int>()
        val copySources = CopyOnWriteArrayList<String>()
        val getObjectCalls = AtomicInteger(0)
        val keys = (0 until 2_400).map { idx -> "BigDataset/f_${idx.toString().padStart(4, '0')}.dat" }
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/") { ex ->
            val method = ex.requestMethod.uppercase()
            val rawQuery = ex.requestURI.rawQuery.orEmpty()
            val path = ex.requestURI.rawPath
            when {
                method == "HEAD" && path.endsWith("/single.bin") -> {
                    ex.responseHeaders.add("Content-Length", "1048576")
                    ex.sendResponseHeaders(200, -1)
                }
                method == "HEAD" && path.endsWith("/copy.bin") -> {
                    ex.sendResponseHeaders(404, -1)
                }
                method == "GET" && rawQuery.contains("list-type=2") -> {
                    val isDataset = rawQuery.contains("BigDataset")
                    if (!isDataset) {
                        val xml = "<ListBucketResult><IsTruncated>false</IsTruncated><KeyCount>0</KeyCount></ListBucketResult>"
                        val b = xml.toByteArray(StandardCharsets.UTF_8)
                        ex.sendResponseHeaders(200, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                    } else if (rawQuery.split('&').contains("max-keys=1")) {
                        val xml = "<ListBucketResult><IsTruncated>false</IsTruncated><KeyCount>1</KeyCount><Contents><Key>${keys.first()}</Key><Size>10</Size></Contents></ListBucketResult>"
                        val b = xml.toByteArray(StandardCharsets.UTF_8)
                        ex.sendResponseHeaders(200, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                    } else {
                        val token = Regex("continuation-token=([^&]+)").find(rawQuery)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        val page = keys.drop(token).take(1000)
                        val nextIdx = token + page.size
                        val truncated = nextIdx < keys.size
                        val xml = buildString {
                            append("<ListBucketResult><IsTruncated>").append(truncated).append("</IsTruncated>")
                            append("<KeyCount>").append(page.size).append("</KeyCount>")
                            if (truncated) append("<NextContinuationToken>").append(nextIdx).append("</NextContinuationToken>")
                            page.forEach { k ->
                                append("<Contents><Key>").append(k).append("</Key><Size>10</Size></Contents>")
                            }
                            append("</ListBucketResult>")
                        }
                        val b = xml.toByteArray(StandardCharsets.UTF_8)
                        ex.sendResponseHeaders(200, b.size.toLong())
                        ex.responseBody.use { it.write(b) }
                    }
                }
                method == "GET" -> {
                    getObjectCalls.incrementAndGet()
                    ex.sendResponseHeaders(404, -1)
                }
                method == "PUT" -> {
                    val src = ex.requestHeaders.getFirst("x-amz-copy-source")
                    if (src != null) copySources.add(src)
                    ex.sendResponseHeaders(200, -1)
                }
                method == "POST" && rawQuery.contains("delete") -> {
                    val body = ex.requestBody.readBytes()
                    val expectedMd5 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(body))
                    assertEquals(expectedMd5, ex.requestHeaders.getFirst("Content-MD5"))
                    val bodyStr = String(body, StandardCharsets.UTF_8)
                    val count = Regex("<Key>").findAll(bodyStr).count()
                    deleteBatchSizes.add(count)
                    val resp = "<DeleteResult/>".toByteArray(StandardCharsets.UTF_8)
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                method == "DELETE" -> ex.sendResponseHeaders(204, -1)
                else -> ex.sendResponseHeaders(400, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.S3,
                    isEnabled = true,
                    tier1LocalUrl = baseUrl,
                    s3BucketName = "testbucket",
                    s3Region = "us-east-1",
                    s3ForcePathStyle = true,
                    username = "ak",
                    password = "sk"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val s3 = S3StorageClient(repo, resolver, policy, monitor)
            val fs = CloudExplorerFileSystem(s3)

            // Copy object server-side with x-amz-copy-source
            val copied = fs.copyOnServer(fs, "/single.bin", "/", "copy.bin", overwrite = false)
            assertNotNull(copied)
            assertEquals(listOf("/testbucket/single.bin"), copySources.toList())
            assertEquals(0, getObjectCalls.get())

            // Delete 2,400-key prefix (+ directory marker = 2,401 -> 3 batches: 1000, 1000, 401)
            assertTrue(fs.delete("/BigDataset", recursive = true))
            assertEquals(listOf(1000, 1000, 401), deleteBatchSizes.toList())
            assertEquals(0, getObjectCalls.get())
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun `dropbox and cryptomator within-vault moveOnServer transfer zero content bytes`() = runBlocking {
        // 1. Dropbox /files/move_v2 and /files/copy_v2
        val dbxCalls = CopyOnWriteArrayList<String>()
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { ex ->
            val path = ex.requestURI.rawPath
            dbxCalls.add("${ex.requestMethod} $path")
            if (path.endsWith("/get_metadata")) {
                val notFound = """{"error_summary":"path/not_found/"}""".toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(409, notFound.size.toLong())
                ex.responseBody.use { it.write(notFound) }
                ex.close()
                return@createContext
            }
            val resp = """{"metadata":{".tag":"file","id":"id:123","name":"moved.mp4","size":4096}}"""
                .toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
            ex.close()
        }
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.DROPBOX,
                    isEnabled = true,
                    tier2HostedUrl = baseUrl,
                    apiKeyOrToken = "test_token",
                    refreshToken = "test_refresh"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val dbx = DropboxStorageClient(
                serverConfigRepository = repo,
                oauthCoordinator = OAuth2PkceCoordinator(repo),
                transferPolicy = policy,
                quotaMonitor = monitor
            )
            val dbxFs = CloudExplorerFileSystem(dbx)
            assertNotNull(dbxFs.moveOnServer(dbxFs, "/Inbox/clip.mp4", "/Archive", "moved.mp4", overwrite = false))
            assertNotNull(dbxFs.copyOnServer(dbxFs, "/Archive/moved.mp4", "/Backup", "moved.mp4", overwrite = false))
            assertTrue(dbxCalls.any { it == "POST /files/move_v2" })
            assertTrue(dbxCalls.any { it == "POST /files/copy_v2" })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }

        // 2. Cryptomator Format 8 within-vault AES-SIV filename-only moveOnServer (0 content bytes read/written)
        val vaultParent = tempFolder.newFolder("vault_parent")
        val rawLocal = LocalDirectFileSystem(mountId = "test_local", displayName = "TestLocal", rootDir = vaultParent)
        val contentReadBytes = AtomicLong(0L)
        val contentWriteBytes = AtomicLong(0L)
        val backingMoves = AtomicInteger(0)

        val recordingFs = object : ExplorerFileSystem by rawLocal {
            override suspend fun openInputStream(path: String): InputStream {
                val inner = rawLocal.openInputStream(path)
                return object : FilterInputStream(inner) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n > 0 && path.endsWith(".c9r")) contentReadBytes.addAndGet(n.toLong())
                        return n
                    }
                }
            }

            override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream {
                val inner = rawLocal.openOutputStream(path, mimeType, append)
                return object : FilterOutputStream(inner) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len > 0 && path.endsWith(".c9r")) contentWriteBytes.addAndGet(len.toLong())
                        super.write(b, off, len)
                    }
                }
            }

            override suspend fun moveOnServer(
                sourceFs: ExplorerFileSystem,
                sourcePath: String,
                targetParentPath: String,
                targetName: String?,
                overwrite: Boolean
            ): ExplorerNode? {
                if (sourceFs !== this) return null
                backingMoves.incrementAndGet()
                val srcFile = File(sourcePath)
                val dstDir = File(targetParentPath).apply { mkdirs() }
                val dstFile = File(dstDir, targetName ?: srcFile.name)
                if (!srcFile.renameTo(dstFile)) return null
                return rawLocal.stat(dstFile.absolutePath)
            }
        }

        val password = "TestVaultPassword1!".toCharArray()
        val (vaultNode, masterKey) = CryptomatorExplorerFileSystem.initializeEmptyVault(
            backingFs = recordingFs,
            parentPath = vaultParent.absolutePath,
            vaultFolderName = "MyVault",
            password = password,
            scryptCostParam = 1024,
            scryptBlockSize = 8
        )
        val vaultConfig = com.danielsapps.suite1337.core.explorer.crypto.VaultConfig(
            format = 8,
            cipherCombo = "SIV_GCM",
            shorteningThreshold = 220,
            jti = "test-jti"
        )
        val cryptoFs = CryptomatorExplorerFileSystem(
            mountId = "crypto_test",
            displayName = "MyVault",
            backingFs = recordingFs,
            backingVaultRootPath = vaultNode.path,
            vaultConfig = vaultConfig,
            masterKey = masterKey
        )
        try {
            cryptoFs.createDirectory("/", "Inbox")
            cryptoFs.createDirectory("/", "Archive")
            cryptoFs.createDirectory("/Inbox", "SubFolder")
            val secretBytes = "super secret encrypted payload".repeat(512).toByteArray(StandardCharsets.UTF_8)
            cryptoFs.openOutputStream("/Inbox/doc.txt", "text/plain", false).use { it.write(secretBytes) }
            cryptoFs.openOutputStream("/Inbox/SubFolder/nested.txt", "text/plain", false).use { it.write(secretBytes) }

            contentReadBytes.set(0L)
            contentWriteBytes.set(0L)
            backingMoves.set(0)

            assertNotNull(cryptoFs.moveOnServer(cryptoFs, "/Inbox/doc.txt", "/Archive", "doc.txt", overwrite = false))
            assertNotNull(cryptoFs.moveOnServer(cryptoFs, "/Inbox/SubFolder", "/Archive", "SubFolder", overwrite = false))

            assertEquals(0L, contentReadBytes.get())
            assertEquals(0L, contentWriteBytes.get())
            assertEquals(2, backingMoves.get())
            assertNull(cryptoFs.stat("/Inbox/doc.txt"))
            assertArrayEquals(secretBytes, cryptoFs.openInputStream("/Archive/doc.txt").use { it.readBytes() })
            assertArrayEquals(secretBytes, cryptoFs.openInputStream("/Archive/SubFolder/nested.txt").use { it.readBytes() })
        } finally {
            cryptoFs.close()
        }
    }
}
