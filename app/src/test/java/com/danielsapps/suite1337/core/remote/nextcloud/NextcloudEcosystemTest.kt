package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.data.local.InMemoryNextcloudDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.NextcloudChunkSessionEntity
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NextcloudEcosystemTest {

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    private class Harness(
        val server: HttpServer,
        val baseUrl: String,
        val repo: ServerConfigRepository,
        val resolver: TwoTierEndpointResolver,
        val policy: ServiceTransferPolicy,
        val usageDao: InMemoryServiceUsageDao,
        val monitor: ServiceQuotaMonitor,
        val nextcloudDao: InMemoryNextcloudDao,
        val ocsClient: NextcloudOcsClient,
        val webDavClient: WebDavStorageClient,
        val decorator: NextcloudCapabilitiesDecorator,
        val requests: CopyOnWriteArrayList<RecordedRequest>
    ) : AutoCloseable {
        override fun close() {
            server.stop(0)
        }
    }

    private suspend fun createHarness(
        isNextcloudActive: () -> Boolean = { true },
        chunkThresholdBytes: Long = 1024L,
        chunkSizeBytes: Long = 512L,
        handler: (HttpExchange, RecordedRequest) -> Unit
    ): Harness {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes()
            val hdrs = LinkedHashMap<String, String>()
            for ((k, v) in exchange.requestHeaders) {
                if (k != null && !v.isNullOrEmpty()) {
                    hdrs[k.lowercase()] = v.first()
                }
            }
            val rec = RecordedRequest(
                method = exchange.requestMethod.uppercase(),
                path = exchange.requestURI.rawPath.orEmpty(),
                query = exchange.requestURI.rawQuery,
                headers = hdrs,
                body = body
            )
            requests += rec
            try {
                handler(exchange, rec)
            } finally {
                exchange.close()
            }
        }
        server.start()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.NEXTCLOUD,
                isEnabled = true,
                tier1LocalUrl = baseUrl,
                username = "alice",
                password = "app-password-123"
            )
        )
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.WEBDAV,
                isEnabled = true,
                tier1LocalUrl = "$baseUrl/genericdav/",
                username = "davuser",
                password = "davpass"
            )
        )
        val resolver = TwoTierEndpointResolver(repo)
        val policy = ServiceTransferPolicy()
        val usageDao = InMemoryServiceUsageDao()
        val monitor = ServiceQuotaMonitor(
            repo,
            MutableStateFlow(emptySet()),
            resolver,
            policy,
            usageDao,
            ForegroundServiceQuotaTracker(usageDao)
        )
        val ncDao = InMemoryNextcloudDao()
        val ocsClient = NextcloudOcsClient(repo, resolver, monitor)
        val webDavClient = WebDavStorageClient(repo, resolver, policy, monitor)
        val decorator = NextcloudCapabilitiesDecorator(
            delegate = webDavClient,
            ocsClient = ocsClient,
            serverConfigRepository = repo,
            transferPolicy = policy,
            quotaMonitor = monitor,
            nextcloudDao = ncDao,
            chunkUploadThresholdBytes = chunkThresholdBytes,
            chunkSizeBytes = chunkSizeBytes,
            isNextcloudActiveProvider = isNextcloudActive
        )
        return Harness(
            server, baseUrl, repo, resolver, policy, usageDao, monitor,
            ncDao, ocsClient, webDavClient, decorator, requests
        )
    }

    private fun respondJson(exchange: HttpExchange, code: Int, json: String, etag: String? = null) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        if (etag != null) exchange.responseHeaders.add("ETag", etag)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun respondXml(exchange: HttpExchange, code: Int, xml: String, headers: Map<String, String> = emptyMap()) {
        val bytes = xml.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
        headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun respondEmpty(exchange: HttpExchange, code: Int) {
        exchange.sendResponseHeaders(code, -1L)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `OCS envelopes parse capabilities and publish finite and unlimited quota to ServiceQuotaMonitor`() = runBlocking {
        val unlimitedMode = AtomicBoolean(false)
        val capsJson = """
            {
              "ocs": {
                "meta": { "status": "ok", "statuscode": 200, "message": "OK" },
                "data": {
                  "version": { "string": "30.0.1" },
                  "capabilities": {
                    "core": { "pollinterval": 60 },
                    "dav": { "chunking": "1.0" },
                    "files_sharing": { "api_enabled": true },
                    "files": { "undelete": true, "versioning": true },
                    "previews": { "enabled": true },
                    "activity": { "apiv2": ["filters"] },
                    "notes": { "api_version": ["1.3"] },
                    "music": { "api_version": "1.0" },
                    "assistant": { "enabled": true },
                    "theming": { "productName": "Nextcloud Lab" }
                  }
                }
              }
            }
        """.trimIndent()
        val finiteUserJson = """
            {
              "ocs": {
                "meta": { "status": "ok", "statuscode": 200, "message": "OK" },
                "data": {
                  "id": "alice",
                  "displayname": "Alice Doe",
                  "quota": { "used": 2048, "free": 8192, "total": 10240, "relative": 20.0 }
                }
              }
            }
        """.trimIndent()
        val unlimitedUserJson = """
            {
              "ocs": {
                "meta": { "status": "ok", "statuscode": 200, "message": "OK" },
                "data": {
                  "id": "alice",
                  "displayname": "Alice Doe",
                  "quota": { "used": 4096, "free": -3, "total": -3, "relative": 0.0 }
                }
              }
            }
        """.trimIndent()

        createHarness { exchange, rec ->
            when {
                rec.path == "/ocs/v2.php/cloud/capabilities" -> respondJson(exchange, 200, capsJson)
                rec.path == "/ocs/v2.php/cloud/user" ->
                    respondJson(exchange, 200, if (unlimitedMode.get()) unlimitedUserJson else finiteUserJson)
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            val caps = h.ocsClient.fetchCapabilities(forceRefresh = true)
            assertEquals("30.0.1", caps.serverVersion)
            assertEquals("1.0", caps.davChunkingVersion)
            assertTrue(caps.supportsChunkingV2)
            assertTrue(caps.filesSharingEnabled)
            assertTrue(caps.trashbinEnabled)
            assertTrue(caps.versionsEnabled)
            assertTrue(caps.previewsEnabled)
            assertTrue(caps.activityEnabled)
            assertTrue(caps.notesEnabled)
            assertTrue(caps.musicSubsonicEnabled)
            assertTrue(caps.taskProcessingEnabled)
            val capReq = h.requests.first { it.path == "/ocs/v2.php/cloud/capabilities" }
            assertEquals("true", capReq.headers["ocs-apirequest"])
            assertEquals("application/json", capReq.headers["accept"])

            val finite = h.ocsClient.fetchUserAndPublishQuota()
            assertEquals("alice", finite.userId)
            assertFalse(finite.isUnlimited)
            assertEquals(2048L, finite.usedBytes)
            assertEquals(8192L, finite.freeBytes)
            assertEquals(10240L, finite.totalBytes)
            val finiteCache = h.usageDao.getQuotaCache(RemoteServiceId.NEXTCLOUD.id)
            assertNotNull(finiteCache)
            assertEquals(2048L, finiteCache?.usedBytes)
            assertEquals(10240L, finiteCache?.totalBytes)
            assertEquals(8192L, finiteCache?.availableBytes)

            unlimitedMode.set(true)
            val unlimited = h.ocsClient.fetchUserAndPublishQuota()
            assertTrue(unlimited.isUnlimited)
            assertNull(unlimited.freeBytes)
            assertNull(unlimited.totalBytes)
            val unlimitedCache = h.usageDao.getQuotaCache(RemoteServiceId.NEXTCLOUD.id)
            assertNotNull(unlimitedCache)
            assertEquals(4096L, unlimitedCache?.usedBytes)
            assertNull(unlimitedCache?.totalBytes)
            assertNull(unlimitedCache?.availableBytes)
        }
    }

    @Test
    fun `Login Flow v2 polls 404 to 200 and revokeAppPassword sends DELETE`() = runBlocking {
        val pollCount = AtomicInteger(0)
        val serverRef = AtomicReference("")
        createHarness { exchange, rec ->
            val root = serverRef.get()
            when {
                rec.method == "POST" && rec.path == "/index.php/login/v2" -> {
                    respondJson(
                        exchange, 200,
                        """{"poll":{"token":"tok-abc","endpoint":"$root/index.php/login/v2/poll"},"login":"$root/index.php/login/v2/flow/xyz"}"""
                    )
                }
                rec.method == "POST" && rec.path == "/index.php/login/v2/poll" -> {
                    if (pollCount.incrementAndGet() == 1) {
                        respondEmpty(exchange, 404)
                    } else {
                        respondJson(
                            exchange, 200,
                            """{"server":"$root","loginName":"alice","appPassword":"device-app-pw-999"}"""
                        )
                    }
                }
                rec.method == "DELETE" && rec.path == "/ocs/v2.php/core/apppassword" -> {
                    respondJson(exchange, 200, """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{}}}""")
                }
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            serverRef.set(h.baseUrl)
            val session = h.ocsClient.initiateLoginFlowV2(h.baseUrl)
            assertEquals("tok-abc", session.pollToken)
            assertTrue(session.loginUrl.endsWith("/index.php/login/v2/flow/xyz"))
            assertNull(h.ocsClient.pollLoginFlowV2Once(session))
            val creds = h.ocsClient.pollLoginFlowV2Once(session)
            assertNotNull(creds)
            assertEquals("alice", creds?.loginName)
            assertEquals("device-app-pw-999", creds?.appPassword)

            assertTrue(h.ocsClient.revokeAppPasswordOnDisconnect())
            val delReq = h.requests.first { it.method == "DELETE" && it.path == "/ocs/v2.php/core/apppassword" }
            assertEquals("true", delReq.headers["ocs-apirequest"])
        }
    }

    @Test
    fun `Generic RFC 4918 WebDAV delegates untouched when Nextcloud decorator is inactive`() = runBlocking {
        createHarness(isNextcloudActive = { false }) { exchange, rec ->
            when {
                rec.method == "MKCOL" -> respondEmpty(exchange, 201)
                rec.method == "PUT" -> respondEmpty(exchange, 201)
                rec.method == "HEAD" -> respondEmpty(exchange, 200)
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            val payload = ByteArray(1400) { (it and 0x7F).toByte() }
            h.decorator.uploadFromStream(
                targetParentVirtualPath = "/",
                fileName = "plain.bin",
                mimeType = "application/octet-stream",
                totalBytesHint = payload.size.toLong(),
                overwriteExisting = true,
                input = ByteArrayInputStream(payload),
                isCancelled = { false },
                onProgress = { _, _ -> }
            )
            assertTrue(h.requests.none { it.path.contains("/remote.php/dav/uploads/") })
            assertTrue(h.requests.any { it.method == "PUT" && it.path.endsWith("/plain.bin") })
        }
    }

    @Test
    fun `Chunked Upload v2 sends MKCOL, OC-Total-Length, aborts on 507, and resumes with full SHA-256`() = runBlocking {
        val uploadedChunks = ConcurrentHashMap<String, ByteArray>()
        val finalMoveHeaders = AtomicReference<Map<String, String>>(emptyMap())
        val quotaExceededOnChunk = AtomicBoolean(false)
        val failChunkNumber = AtomicInteger(-1)
        val userJson = """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{"id":"alice","quota":{"used":0,"free":9999999,"total":9999999}}}}"""

        createHarness(chunkThresholdBytes = 100_000L, chunkSizeBytes = 65_536L) { exchange, rec ->
            when {
                rec.path == "/ocs/v2.php/cloud/user" -> respondJson(exchange, 200, userJson)
                rec.method == "MKCOL" && rec.path.startsWith("/remote.php/dav/uploads/alice/") -> {
                    respondEmpty(exchange, 201)
                }
                rec.method == "PROPFIND" && rec.path.startsWith("/remote.php/dav/uploads/alice/") -> {
                    val folder = rec.path.trimEnd('/') + "/"
                    val items = uploadedChunks.entries.filter { it.key.startsWith(folder) }.joinToString("") { (k, v) ->
                        """<d:response><d:href>$k</d:href><d:propstat><d:prop><d:getcontentlength>${v.size}</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                    }
                    respondXml(exchange, 207, """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">$items</d:multistatus>""")
                }
                rec.method == "PUT" && rec.path.startsWith("/remote.php/dav/uploads/alice/") -> {
                    val seg = rec.path.substringAfterLast('/')
                    if (quotaExceededOnChunk.get()) {
                        respondEmpty(exchange, 507)
                    } else if (failChunkNumber.get() >= 0 && seg == failChunkNumber.get().toString().padStart(16, '0')) {
                        respondEmpty(exchange, 503)
                    } else {
                        uploadedChunks[rec.path] = rec.body
                        respondEmpty(exchange, 201)
                    }
                }
                rec.method == "MOVE" && rec.path.endsWith("/.file") -> {
                    finalMoveHeaders.set(rec.headers)
                    respondEmpty(exchange, 201)
                }
                rec.method == "DELETE" && rec.path.startsWith("/remote.php/dav/uploads/alice/") -> {
                    respondEmpty(exchange, 204)
                }
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            val data = ByteArray(160_000) { i -> ((i * 31 + 7) and 0xFF).toByte() }
            val expectedSha = "SHA256:${sha256Hex(data)}"

            // 1. Fresh Chunked Upload v2 with X-OC-MTime and exact OC-Checksum
            val mtimeMs = 1_735_000_000_000L
            h.decorator.uploadFromStreamWithMetadata(
                targetParentVirtualPath = "/Docs",
                fileName = "big.bin",
                mimeType = "application/octet-stream",
                totalBytesHint = data.size.toLong(),
                overwriteExisting = true,
                input = ByteArrayInputStream(data),
                isCancelled = { false },
                onProgress = { _, _ -> },
                lastModifiedMs = mtimeMs
            )
            val mkcol = h.requests.first { it.method == "MKCOL" && it.path.startsWith("/remote.php/dav/uploads/alice/") }
            assertEquals("true", mkcol.headers["ocs-apirequest"])
            val putChunks = h.requests.filter { it.method == "PUT" && it.path.startsWith("/remote.php/dav/uploads/alice/") }
            assertEquals(3, putChunks.size) // 65536 + 65536 + 28928
            assertTrue(putChunks.all { it.headers["oc-total-length"] == data.size.toString() })
            val moveHdrs = finalMoveHeaders.get()
            assertEquals(expectedSha, moveHdrs["oc-checksum"])
            assertEquals((mtimeMs / 1000L).toString(), moveHdrs["x-oc-mtime"])
            assertTrue(moveHdrs["destination"]?.endsWith("/remote.php/dav/files/alice/Docs/big.bin") == true)

            // 2. HTTP 507 early abort (must NOT fall back to single PUT)
            h.requests.clear()
            uploadedChunks.clear()
            quotaExceededOnChunk.set(true)
            try {
                h.decorator.uploadFromStream(
                    targetParentVirtualPath = "/Docs",
                    fileName = "quota_fail.bin",
                    mimeType = "application/octet-stream",
                    totalBytesHint = data.size.toLong(),
                    overwriteExisting = true,
                    input = ByteArrayInputStream(data),
                    isCancelled = { false },
                    onProgress = { _, _ -> }
                )
                fail("Expected NextcloudQuotaExceededException on HTTP 507")
            } catch (_: NextcloudQuotaExceededException) {
                // Expected
            }
            assertTrue(h.requests.none { it.method == "PUT" && it.path.contains("/files/alice/") })

            // 3. Resume from Room-persisted UUID skipping already-uploaded chunk 1 while computing full SHA-256
            quotaExceededOnChunk.set(false)
            h.requests.clear()
            uploadedChunks.clear()
            val resumeUuid = "resume-uuid-001"
            val chunk1Path = "/remote.php/dav/uploads/alice/$resumeUuid/0000000000000001"
            uploadedChunks[chunk1Path] = data.copyOfRange(0, 65_536)
            h.nextcloudDao.upsertChunkSession(
                NextcloudChunkSessionEntity(
                    sessionKey = NextcloudCapabilitiesDecorator.buildChunkSessionKey("/Docs/resumed.bin", data.size.toLong(), 0L),
                    transferUuid = resumeUuid,
                    destinationPath = "/Docs/resumed.bin",
                    totalBytes = data.size.toLong(),
                    lastModifiedMs = 0L,
                    completedChunks = 1,
                    bytesUploaded = 65_536L,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            h.decorator.uploadFromStream(
                targetParentVirtualPath = "/Docs",
                fileName = "resumed.bin",
                mimeType = "application/octet-stream",
                totalBytesHint = data.size.toLong(),
                overwriteExisting = true,
                input = ByteArrayInputStream(data),
                isCancelled = { false },
                onProgress = { _, _ -> }
            )
            val resumedPuts = h.requests.filter { it.method == "PUT" && it.path.contains(resumeUuid) }
            assertEquals(2, resumedPuts.size) // chunk 1 skipped, chunks 2 & 3 uploaded
            assertTrue(resumedPuts.none { it.path.endsWith("/0000000000000001") })
            assertEquals(expectedSha, finalMoveHeaders.get()["oc-checksum"])
            assertArrayEquals(data.copyOfRange(65_536, 131_072), uploadedChunks["/remote.php/dav/uploads/alice/$resumeUuid/0000000000000002"])
            assertArrayEquals(data.copyOfRange(131_072, 160_000), uploadedChunks["/remote.php/dav/uploads/alice/$resumeUuid/0000000000000003"])
        }
    }

    @Test
    fun `Extended PROPFIND XML, PROPPATCH favorite, LOCK UNLOCK, SEARCH and Versions restore URL work`() = runBlocking {
        val multiStatusXml = """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
              <d:response>
                <d:href>/remote.php/dav/files/alice/Photos/vacation.jpg</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>42000</d:getcontentlength>
                    <d:getcontenttype>image/jpeg</d:getcontenttype>
                    <d:getetag>"abc-etag"</d:getetag>
                    <oc:fileid>98765</oc:fileid>
                    <oc:size>42000</oc:size>
                    <oc:permissions>RDNVW</oc:permissions>
                    <oc:favorite>1</oc:favorite>
                    <oc:tags><oc:tag>Travel</oc:tag><oc:tag>2026</oc:tag></oc:tags>
                    <nc:has-preview>true</nc:has-preview>
                    <nc:is-encrypted>1</nc:is-encrypted>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/trashbin/alice/trash/old.txt.d1700000000</d:href>
                <d:propstat>
                  <d:prop>
                    <oc:fileid>555</oc:fileid>
                    <oc:size>128</oc:size>
                    <nc:trashbin-filename>old.txt</nc:trashbin-filename>
                    <nc:trashbin-original-location>Docs/old.txt</nc:trashbin-original-location>
                    <nc:trashbin-deletion-time>1700000000</nc:trashbin-deletion-time>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val parsed = WebDavStorageClient.parseExtendedMultiStatusXml(multiStatusXml.toByteArray(StandardCharsets.UTF_8))
        assertEquals(2, parsed.size)
        val photo = parsed[0]
        assertEquals("98765", photo.remoteFileId)
        assertEquals(42000L, photo.ocSizeBytes)
        assertEquals("RDNVW", photo.permissions)
        assertTrue(photo.isFavorite)
        assertEquals(listOf("Travel", "2026"), photo.tags)
        assertEquals(true, photo.hasPreview)
        assertTrue(photo.isEncrypted)

        val trash = parsed[1]
        assertEquals("old.txt", trash.trashbinFilename)
        assertEquals("Docs/old.txt", trash.trashbinOriginalLocation)
        assertEquals(1_700_000_000L, trash.trashbinDeletionTimeSec)

        // Lock helpers
        val lockXml = """<?xml version="1.0"?><d:prop xmlns:d="DAV:"><d:lockdiscovery><d:activelock><d:locktoken><d:href>opaquelocktoken:1234-5678</d:href></d:locktoken></d:activelock></d:lockdiscovery></d:prop>"""
        val token = WebDavStorageClient.extractLockTokenFromXml(lockXml.toByteArray(StandardCharsets.UTF_8))
        assertEquals("opaquelocktoken:1234-5678", token)
        assertEquals("(<opaquelocktoken:1234-5678>)", WebDavStorageClient.formatLockIfHeader(token!!))

        // Versions restore URL must target .../restore/target (never /restore/<fileId>/<versionId>)
        assertEquals(
            "https://cloud.example.com/remote.php/dav/versions/alice/restore/target",
            NextcloudUrlUtils.davVersionsRestoreUrl("https://cloud.example.com/", "alice")
        )

        val userJson = """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{"id":"alice","quota":{"used":0,"free":10000,"total":10000}}}}"""
        createHarness { exchange, rec ->
            when {
                rec.path == "/ocs/v2.php/cloud/user" -> respondJson(exchange, 200, userJson)
                rec.method == "PROPPATCH" -> respondXml(exchange, 207, """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"/>""")
                rec.method == "SEARCH" -> respondXml(exchange, 207, multiStatusXml)
                rec.method == "LOCK" -> respondXml(exchange, 200, lockXml, mapOf("Lock-Token" to "<opaquelocktoken:1234-5678>"))
                rec.method == "UNLOCK" -> respondEmpty(exchange, 204)
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            assertTrue(h.decorator.setFavorite("/Photos/vacation.jpg", true))
            val pp = h.requests.first { it.method == "PROPPATCH" }
            assertTrue(pp.body.toString(StandardCharsets.UTF_8).contains("<oc:favorite>1</oc:favorite>"))

            val found = h.decorator.searchIndexed(scopePath = "/", query = "vacation", limit = 10)
            assertNotNull(found)
            assertEquals(1, found!!.size)
            assertEquals("98765", found[0].remoteFileId)
            val searchReq = h.requests.first { it.method == "SEARCH" }
            assertTrue(searchReq.body.toString(StandardCharsets.UTF_8).contains("d:basicsearch"))

            val acquired = h.decorator.acquireWriteLock("/Photos/vacation.jpg", timeoutSeconds = 120)
            assertEquals("opaquelocktoken:1234-5678", acquired)
            h.decorator.releaseWriteLock("/Photos/vacation.jpg", acquired!!)
            val unlockReq = h.requests.first { it.method == "UNLOCK" }
            assertEquals("<opaquelocktoken:1234-5678>", unlockReq.headers["lock-token"])
        }
    }

    @Test
    fun `OCS shares bitmasks, share types, sharees, activity, TaskProcessing, Notes 412 + offline queue, Subsonic bridge and Backup`() = runBlocking {
        // Share permission bitmasks
        assertEquals(31, NextcloudSharePermissionBitmask.ALL)
        assertTrue(NextcloudSharePermissionBitmask.isFileDrop(NextcloudSharePermissionBitmask.CREATE))
        assertEquals(4, NextcloudSharePermissionBitmask.FILE_DROP_UPLOAD_ONLY)
        val toggled = NextcloudSharePermissionBitmask.toggle(NextcloudSharePermissionBitmask.READ, NextcloudSharePermissionBitmask.UPDATE, true)
        assertEquals(3, toggled)
        assertTrue(NextcloudSharePermissionBitmask.has(toggled, NextcloudSharePermissionBitmask.UPDATE))

        val offlineNotes = AtomicBoolean(false)
        val return412 = AtomicBoolean(false)
        val noteContentOnServer = AtomicReference("server v1")
        val shareBodies = CopyOnWriteArrayList<String>()

        createHarness { exchange, rec ->
            when {
                rec.method == "POST" && rec.path == "/ocs/v2.php/apps/files_sharing/api/v1/shares" -> {
                    val body = rec.body.toString(StandardCharsets.UTF_8)
                    shareBodies += body
                    respondJson(
                        exchange, 200,
                        """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{"id":"s1","share_type":3,"path":"/Docs","url":"https://cloud.example/s/abc","permissions":4,"hide_download":1,"password":"secret"}}}"""
                    )
                }
                rec.method == "GET" && rec.path == "/ocs/v2.php/apps/files_sharing/api/v1/sharees" -> {
                    respondJson(
                        exchange, 200,
                        """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{"exact":{"users":[{"label":"Bob","value":{"shareType":0,"shareWith":"bob"}}],"groups":[],"remotes":[],"circles":[],"emails":[],"rooms":[]}}}}"""
                    )
                }
                rec.method == "GET" && rec.path.startsWith("/ocs/v2.php/apps/activity/api/v2/activity") -> {
                    respondJson(
                        exchange, 200,
                        """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":[{"activity_id":77,"app":"files","type":"file_changed","subject":"You updated report.pdf","datetime":"2026-12-18T12:00:00Z"}]}}"""
                    )
                }
                rec.method == "GET" && rec.path == "/ocs/v2.php/taskprocessing/tasktypes" -> {
                    respondJson(
                        exchange, 200,
                        """{"ocs":{"meta":{"status":"ok","statuscode":200,"message":"OK"},"data":{"types":{"core:text2text:summarize":{"id":"core:text2text:summarize","name":"Summarize","description":"Summarize text","inputShape":{"input":{"name":"Text"}}}}}}}"""
                    )
                }
                rec.method == "PUT" && rec.path == "/index.php/apps/notes/api/v1/notes/42" -> {
                    if (offlineNotes.get()) {
                        respondEmpty(exchange, 503)
                    } else if (return412.get()) {
                        respondEmpty(exchange, 412)
                    } else {
                        noteContentOnServer.set(rec.body.toString(StandardCharsets.UTF_8))
                        respondJson(
                            exchange, 200,
                            """{"id":42,"title":"Plan","content":"synced","category":"Work","favorite":true,"modified":1700000001,"etag":"etag-v2"}""",
                            etag = "\"etag-v2\""
                        )
                    }
                }
                rec.method == "GET" && rec.path == "/index.php/apps/notes/api/v1/notes/42" -> {
                    respondJson(
                        exchange, 200,
                        """{"id":42,"title":"Plan","content":"server latest","category":"Work","favorite":false,"modified":1700000002,"etag":"etag-v2"}""",
                        etag = "\"etag-v2\""
                    )
                }
                else -> respondEmpty(exchange, 404)
            }
        }.use { h ->
            // Share types: PUBLIC_LINK File-Drop (3, perm 4), USER (0), GROUP (1), EMAIL (4), FEDERATED (6), CIRCLE (7), TALK (10)
            val created = h.ocsClient.createShare(
                NextcloudCreateShareRequest(
                    path = "/Docs",
                    shareType = NextcloudShareType.PUBLIC_LINK,
                    permissions = NextcloudSharePermissionBitmask.FILE_DROP_UPLOAD_ONLY,
                    password = "pw!",
                    expireDate = "2027-01-31",
                    hideDownload = true
                )
            )
            assertTrue(created.isFileDrop)
            assertTrue(shareBodies[0].contains("shareType=3"))
            assertTrue(shareBodies[0].contains("permissions=4"))
            assertTrue(shareBodies[0].contains("hideDownload=true"))
            assertTrue(shareBodies[0].contains("expireDate=2027-01-31"))

            for (t in listOf(
                NextcloudShareType.USER,
                NextcloudShareType.GROUP,
                NextcloudShareType.EMAIL,
                NextcloudShareType.FEDERATED,
                NextcloudShareType.CIRCLE,
                NextcloudShareType.TALK
            )) {
                h.ocsClient.createShare(
                    NextcloudCreateShareRequest(path = "/Docs", shareType = t, shareWith = "target-${t.code}")
                )
            }
            assertTrue(shareBodies.any { it.contains("shareType=0") })
            assertTrue(shareBodies.any { it.contains("shareType=1") })
            assertTrue(shareBodies.any { it.contains("shareType=4") })
            assertTrue(shareBodies.any { it.contains("shareType=6") })
            assertTrue(shareBodies.any { it.contains("shareType=7") })
            assertTrue(shareBodies.any { it.contains("shareType=10") })

            val sharees = h.ocsClient.searchSharees("bob")
            assertEquals(1, sharees.size)
            assertEquals("bob", sharees[0].shareWith)

            val acts = h.ocsClient.listActivities(limit = 10)
            assertEquals(1, acts.size)
            assertEquals(77L, acts[0].activityId)

            val taskTypes = h.ocsClient.fetchTaskTypes()
            assertEquals(1, taskTypes.size)
            assertEquals("core:text2text:summarize", taskTypes[0].id)

            // Notes: 412 conflict must propagate NextcloudEtagConflictException (never queued offline)
            val notesRepo = NextcloudNotesRepository(h.ocsClient, h.nextcloudDao)
            return412.set(true)
            try {
                notesRepo.saveNote(
                    noteId = 42L, title = "Plan", content = "local edit",
                    category = "Work", favorite = false, baseEtag = "etag-v1"
                )
                fail("Expected NextcloudEtagConflictException on HTTP 412")
            } catch (_: NextcloudEtagConflictException) {
                assertTrue(h.nextcloudDao.getPendingNoteSaves().isEmpty())
            }

            // Notes: transient server error queues offline, then flushes cleanly when back online
            return412.set(false)
            offlineNotes.set(true)
            val queued = notesRepo.saveNote(
                noteId = 42L, title = "Plan", content = "offline edit",
                category = "Work", favorite = true, baseEtag = "etag-v1"
            )
            assertTrue(queued is NoteSaveOutcome.SavedOfflineQueued)
            assertEquals(1, h.nextcloudDao.getPendingNoteSaves().size)

            offlineNotes.set(false)
            val flush = notesRepo.flushPendingSaves()
            assertEquals(1, flush.syncedCount)
            assertEquals(0, flush.remainingCount)
            assertTrue(noteContentOnServer.get().contains("offline edit"))

            // Subsonic bridge strictly clears apiKeyOrToken to avoid OpenSubsonic Error 43
            val ncCfg = RemoteServiceConfig(
                serviceId = RemoteServiceId.NEXTCLOUD,
                isEnabled = true,
                tier1LocalUrl = "https://nc.local:8443",
                tier2HostedUrl = "https://cloud.example.com/nextcloud",
                username = "alice",
                password = "app-password-123",
                apiKeyOrToken = "should-not-leak-to-subsonic"
            )
            val subCfg = NextcloudSubsonicBridge.buildSubsonicConfigFromNextcloud(ncCfg)
            assertEquals(RemoteServiceId.NAVIDROME, subCfg.serviceId)
            assertEquals("https://nc.local:8443/index.php/apps/music/subsonic", subCfg.tier1LocalUrl)
            assertEquals("https://cloud.example.com/nextcloud/index.php/apps/music/subsonic", subCfg.tier2HostedUrl)
            assertEquals("alice", subCfg.username)
            assertEquals("app-password-123", subCfg.password)
            assertEquals("", subCfg.apiKeyOrToken)

            // Backup codec round-trip for RemoteServiceId.NEXTCLOUD
            val encoded = SuiteBackupJsonCodec.encodeRemoteServiceConfig(ncCfg)
            val decoded = SuiteBackupJsonCodec.decodeRemoteServiceConfig(encoded)
            assertNotNull(decoded)
            assertEquals(RemoteServiceId.NEXTCLOUD, decoded?.serviceId)
            assertEquals("https://nc.local:8443", decoded?.tier1LocalUrl)
            assertEquals("https://cloud.example.com/nextcloud", decoded?.tier2HostedUrl)
            assertEquals("alice", decoded?.username)
            assertEquals("app-password-123", decoded?.password)
        }
    }
}
