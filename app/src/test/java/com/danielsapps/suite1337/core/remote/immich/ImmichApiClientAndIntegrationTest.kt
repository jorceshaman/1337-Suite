package com.danielsapps.suite1337.core.remote.immich

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RecordingTransferWorkScheduler
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.remote.transfer.TransferPolicySettingsSnapshot
import com.danielsapps.suite1337.data.local.InMemoryRemoteTransferDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class ImmichApiClientAndIntegrationTest {

    private class MiniLoopbackHttpServer(
        private val handler: (MockHttpRequest) -> MockHttpResponse
    ) {
        data class MockHttpRequest(
            val method: String,
            val uri: URI,
            val headers: Map<String, String>,
            val body: ByteArray
        ) {
            fun header(name: String): String? =
                headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        data class MockHttpResponse(
            val status: Int,
            val body: ByteArray = ByteArray(0),
            val headers: Map<String, String> = emptyMap()
        )

        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        @Volatile
        private var running = true
        val port: Int get() = serverSocket.localPort

        private val acceptThread = thread(isDaemon = true, name = "mock-immich-$port") {
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                thread(isDaemon = true) {
                    socket.use { sock ->
                        val input = BufferedInputStream(sock.getInputStream())
                        val requestLine = readLineCrlf(input) ?: return@use
                        val parts = requestLine.split(' ')
                        if (parts.size < 2) return@use
                        val method = parts[0]
                        val uri = URI.create(parts[1])
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = readLineCrlf(input) ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
                            }
                        }
                        val contentLength = headers.entries
                            .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                            ?.value?.toIntOrNull() ?: 0
                        val reqBody = if (contentLength > 0) {
                            ByteArray(contentLength).also { buf ->
                                var readTotal = 0
                                while (readTotal < contentLength) {
                                    val n = input.read(buf, readTotal, contentLength - readTotal)
                                    if (n < 0) break
                                    readTotal += n
                                }
                            }
                        } else {
                            ByteArray(0)
                        }

                        val response = handler(MockHttpRequest(method, uri, headers, reqBody))
                        val out = sock.getOutputStream()
                        val headerText = buildString {
                            append("HTTP/1.1 ").append(response.status).append(" OK\r\n")
                            append("Connection: close\r\n")
                            response.headers.forEach { (k, v) ->
                                append(k).append(": ").append(v).append("\r\n")
                            }
                            if (response.status != 204) {
                                append("Content-Length: ").append(response.body.size).append("\r\n")
                            }
                            append("\r\n")
                        }
                        out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                        if (response.status != 204 && response.body.isNotEmpty()) {
                            out.write(response.body)
                        }
                        out.flush()
                    }
                }
            }
        }

        private fun readLineCrlf(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) {
                    return if (out.size() == 0) null else out.toString(StandardCharsets.US_ASCII.name())
                }
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return out.toString(StandardCharsets.US_ASCII.name())
        }

        fun stop() {
            running = false
            runCatching { serverSocket.close() }
            runCatching { acceptThread.interrupt() }
        }
    }

    private val runningServers = mutableListOf<MiniLoopbackHttpServer>()

    @After
    fun tearDown() {
        runningServers.forEach { it.stop() }
        runningServers.clear()
    }

    @Test
    fun `ImmichAuthHeaders picks x-api-key vs Bearer JWT and Coil keys never leak secrets or URLs`() {
        val apiKey = "super_secret_immich_key_991"
        assertEquals(mapOf("x-api-key" to apiKey), ImmichAuthHeaders.buildHeaders(apiKey))

        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.sigXYZ"
        assertEquals(mapOf("Authorization" to "Bearer $jwt"), ImmichAuthHeaders.buildHeaders(jwt))
        assertEquals(mapOf("Authorization" to "Bearer tok123"), ImmichAuthHeaders.buildHeaders("Bearer tok123"))

        val req = ImmichThumbnailRequest("asset-abc-123", ImmichThumbSize.PREVIEW)
        assertEquals("immich_asset:asset-abc-123:preview", req.cacheKey)
        assertFalse(req.toString().contains("http"))
        assertFalse(req.toString().contains(apiKey))
    }

    @Test
    fun `ImmichApiClient connects Tier 1 first, fails over to Tier 2 on LAN drop, parses columnar buckets and search fallback, and publishes quota`() = runBlocking {
        var nowMs = 1_765_000_000_000L
        val tier1Requests = CopyOnWriteArrayList<String>()
        val tier2Requests = CopyOnWriteArrayList<String>()
        val capturedRequestUris = CopyOnWriteArrayList<String>()
        val secretApiKey = "secret_api_key_no_url_leak"
        val originalPayload = "0123456789ABCDEF_IMMICH_ORIGINAL_ASSET_BYTES".toByteArray()
        val (existingSha1, _) = ImmichSha1Hasher.computeSha1Hex(ByteArrayInputStream("dup-bytes".toByteArray()))
        val uploadedChunks = CopyOnWriteArrayList<ByteArray>()
        val uploadedChecksums = CopyOnWriteArrayList<String>()

        fun startMockImmichServer(log: MutableList<String>, serverTag: String): MiniLoopbackHttpServer {
            val server = MiniLoopbackHttpServer { ex ->
                val path = ex.uri.path
                val query = ex.uri.rawQuery.orEmpty()
                val fullTarget = if (query.isEmpty()) path else "$path?$query"
                log += "${ex.method} $fullTarget"
                capturedRequestUris += ex.uri.toString()

                val authHeader = ex.header("x-api-key") ?: ex.header("Authorization")
                if (authHeader != secretApiKey) {
                    return@MiniLoopbackHttpServer MiniLoopbackHttpServer.MockHttpResponse(
                        status = 401,
                        body = """{"message":"Unauthorized"}""".toByteArray()
                    )
                }

                val reqBody = ex.body
                when {
                    path == "/api/server/ping" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(200, """{"res":"pong"}""".toByteArray())
                    }
                    path == "/api/users/me" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """{"id":"u1","name":"Daniel","quotaSizeInBytes":107374182400,"quotaUsageInBytes":21474836480}""".toByteArray()
                        )
                    }
                    path == "/api/server/storage" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """{"diskSizeRaw":2000000000000,"diskUseRaw":500000000000,"diskAvailableRaw":1500000000000}""".toByteArray()
                        )
                    }
                    path == "/api/timeline/buckets" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """[{"timeBucket":"2026-04-01T00:00:00.000Z","count":2}]""".toByteArray()
                        )
                    }
                    path == "/api/timeline/bucket" -> {
                        // Columnar Immich v1.133+/v2 timeline response
                        val b = """
                            {
                              "id":["asset-1","asset-2"],
                              "isImage":[true,false],
                              "type":["IMAGE","VIDEO"],
                              "originalFileName":["IMG_001.jpg","CLIP_002.mp4"],
                              "fileCreatedAt":["2026-04-12T10:15:00.000Z","2026-04-13T18:20:00.000Z"],
                              "isFavorite":[true,false],
                              "duration":["0:00:00.00000","0:00:12.40000"],
                              "city":["Austin","Dallas"],
                              "country":["USA","USA"]
                            }
                        """.trimIndent().toByteArray()
                        MiniLoopbackHttpServer.MockHttpResponse(200, b)
                    }
                    path == "/api/albums" && ex.method == "GET" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """[{"id":"alb-1","albumName":"Trips","assetCount":2,"albumThumbnailAssetId":"asset-1","shared":false,"updatedAt":"2026-04-14T00:00:00Z"}]""".toByteArray()
                        )
                    }
                    path == "/api/albums" && ex.method == "POST" -> {
                        val parsed = ImmichJson.parseObjectOrNull(reqBody.decodeToString())
                        val name = parsed?.nonBlankString("albumName") ?: "NewAlbum"
                        MiniLoopbackHttpServer.MockHttpResponse(
                            201,
                            """{"id":"alb-created","albumName":"$name","assetCount":0}""".toByteArray()
                        )
                    }
                    path == "/api/albums/alb-1" && ex.method == "GET" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """{"id":"alb-1","albumName":"Trips","assetCount":1,"assets":[{"id":"asset-1","type":"IMAGE","originalFileName":"IMG_001.jpg","fileCreatedAt":"2026-04-12T10:15:00Z","isFavorite":true}]}""".toByteArray()
                        )
                    }
                    path.startsWith("/api/albums/") && path.endsWith("/assets") && ex.method == "PUT" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(200, """[{"id":"asset-1","success":true}]""".toByteArray())
                    }
                    path == "/api/search/smart" -> {
                        // Simulate host without CLIP ML enabled so client auto-falls back to /api/search/metadata
                        MiniLoopbackHttpServer.MockHttpResponse(404, """{"message":"Smart search disabled"}""".toByteArray())
                    }
                    path == "/api/search/metadata" -> {
                        val b = """
                            {
                              "assets": {
                                "items": [
                                  {
                                    "id":"asset-1",
                                    "type":"IMAGE",
                                    "originalFileName":"sunset_beach.jpg",
                                    "fileCreatedAt":"2026-04-12T10:15:00Z",
                                    "isFavorite":true,
                                    "exifInfo":{"make":"Google","model":"Pixel 9","city":"Austin","fileSizeInByte":${originalPayload.size}}
                                  }
                                ]
                              }
                            }
                        """.trimIndent().toByteArray()
                        MiniLoopbackHttpServer.MockHttpResponse(200, b)
                    }
                    path == "/api/assets/asset-1" && ex.method == "GET" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            200,
                            """{"id":"asset-1","type":"IMAGE","originalFileName":"sunset_beach.jpg","fileCreatedAt":"2026-04-12T10:15:00Z","isFavorite":true,"exifInfo":{"fileSizeInByte":${originalPayload.size},"make":"Google","model":"Pixel 9"}}""".toByteArray()
                        )
                    }
                    path == "/api/assets/bulk-upload-check" -> {
                        val reqJson = ImmichJson.parseObjectOrNull(reqBody.decodeToString())
                        val assetsArr = reqJson?.array("assets")?.objects().orEmpty()
                        val resultsJson = assetsArr.joinToString(",") { item ->
                            val id = item.string("id").orEmpty()
                            val checksum = item.string("checksum").orEmpty()
                            if (checksum.equals(existingSha1, ignoreCase = true)) {
                                """{"id":"$id","action":"reject","reason":"duplicate","assetId":"existing-dup-99"}"""
                            } else {
                                """{"id":"$id","action":"accept"}"""
                            }
                        }
                        MiniLoopbackHttpServer.MockHttpResponse(200, """{"results":[$resultsJson]}""".toByteArray())
                    }
                    path == "/api/assets" && ex.method == "POST" -> {
                        uploadedChunks += reqBody
                        ex.header("x-immich-checksum")?.let { uploadedChecksums += it }
                        MiniLoopbackHttpServer.MockHttpResponse(
                            201,
                            """{"id":"uploaded-$serverTag-1","status":"created"}""".toByteArray()
                        )
                    }
                    path == "/api/assets" && ex.method == "DELETE" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(204)
                    }
                    path == "/api/assets/asset-1/thumbnail" -> {
                        MiniLoopbackHttpServer.MockHttpResponse(
                            status = 200,
                            body = "PNG_THUMB_$serverTag".toByteArray(),
                            headers = mapOf("Content-Type" to "image/webp")
                        )
                    }
                    path == "/api/assets/asset-1/original" -> {
                        val rangeHeader = ex.header("Range")
                        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                            val start = rangeHeader.removePrefix("bytes=").substringBefore('-').toIntOrNull() ?: 0
                            val slice = originalPayload.copyOfRange(start, originalPayload.size)
                            MiniLoopbackHttpServer.MockHttpResponse(206, slice)
                        } else {
                            MiniLoopbackHttpServer.MockHttpResponse(200, originalPayload)
                        }
                    }
                    else -> {
                        MiniLoopbackHttpServer.MockHttpResponse(404)
                    }
                }
            }
            runningServers += server
            return server
        }

        val tier1Server = startMockImmichServer(tier1Requests, "tier1")
        val tier2Server = startMockImmichServer(tier2Requests, "tier2")
        val tier1Base = "http://127.0.0.1:${tier1Server.port}"
        val tier2FakeHttps = "https://immich-tier2.suite1337.test"
        val tier2Loopback = "http://127.0.0.1:${tier2Server.port}"
        val tier1Reachable = AtomicBoolean(true)

        val realTransport = HttpUrlConnectionImmichTransport()
        val testTransport = object : ImmichHttpTransport {
            private fun rewriteUrl(url: String): String =
                if (url.startsWith(tier2FakeHttps)) {
                    tier2Loopback + url.removePrefix(tier2FakeHttps)
                } else url

            override suspend fun requestJson(
                method: String,
                url: String,
                headers: Map<String, String>,
                jsonBody: String?,
                connectTimeoutMs: Int,
                readTimeoutMs: Int
            ): ImmichHttpResponse = realTransport.requestJson(
                method, rewriteUrl(url), headers, jsonBody, connectTimeoutMs, readTimeoutMs
            )

            override suspend fun <T> streamGet(
                url: String,
                headers: Map<String, String>,
                offsetBytes: Long,
                connectTimeoutMs: Int,
                readTimeoutMs: Int,
                consumer: suspend (Int, String?, Long, InputStream) -> T
            ): T = realTransport.streamGet(
                rewriteUrl(url), headers, offsetBytes, connectTimeoutMs, readTimeoutMs, consumer
            )

            override suspend fun uploadMultipart(
                url: String,
                headers: Map<String, String>,
                fields: List<Pair<String, String>>,
                fileFieldName: String,
                fileName: String,
                fileMimeType: String,
                fileBytes: Long,
                input: InputStream,
                bufferSizeBytes: Int,
                connectTimeoutMs: Int,
                readTimeoutMs: Int,
                isCancelled: () -> Boolean,
                onBytesSent: suspend (Long) -> Unit
            ): ImmichHttpResponse = realTransport.uploadMultipart(
                rewriteUrl(url),
                headers,
                fields,
                fileFieldName,
                fileName,
                fileMimeType,
                fileBytes,
                input,
                bufferSizeBytes,
                connectTimeoutMs,
                readTimeoutMs,
                isCancelled,
                onBytesSent
            )
        }

        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = tier1Base,
                tier2HostedUrl = tier2FakeHttps,
                apiKeyOrToken = secretApiKey
            )
        )

        val resolver = TwoTierEndpointResolver(
            configRepository = configRepo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val ok = if (tier == 1) tier1Reachable.get() else true
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 8L else null, message = if (ok) "OK" else "Offline")
            },
            clockMs = { nowMs }
        )
        val policy = ServiceTransferPolicy { nowMs }
        val usageDao = InMemoryServiceUsageDao()
        val tracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs })
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = tracker,
            clockMs = { nowMs }
        )

        val client = ImmichApiClient(
            configRepository = configRepo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            transport = testTransport
        )

        // 1. Quota fetch hits Tier 1 and publishes live ServiceQuotaSnapshot into ServiceQuotaMonitor
        val quotaStats = client.fetchAndPublishQuota()
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        assertEquals(107_374_182_400L, quotaStats.userQuotaBytes)
        assertEquals(21_474_836_480L, quotaStats.userUsedBytes)
        val snapshot = quotaMonitor.currentQuotasSnapshot().first { it.serviceId == RemoteServiceId.IMMICH }
        assertEquals(107_374_182_400L, snapshot.totalBytes)
        assertEquals(21_474_836_480L, snapshot.usedBytes)
        assertEquals(107_374_182_400L - 21_474_836_480L, snapshot.effectiveAvailableBytes)

        // 2. Columnar timeline bucket & albums
        val buckets = client.listTimeBuckets()
        assertEquals(1, buckets.size)
        val bucketAssets = client.getTimeBucketAssets(buckets.first().timeBucket)
        assertEquals(2, bucketAssets.size)
        assertEquals("IMG_001.jpg", bucketAssets[0].originalFileName)
        assertEquals(ImmichAssetType.VIDEO, bucketAssets[1].type)
        assertTrue(bucketAssets[0].isFavorite)

        val albums = client.listAlbums()
        assertEquals(1, albums.size)
        val (_, albAssets) = client.getAlbumAssets("alb-1")
        assertEquals(1, albAssets.size)

        // 3. Smart search automatically falls back to metadata search when /api/search/smart returns 404
        val searchHits = client.searchAssets(ImmichSearchFilter(query = "sunset", cameraMake = "Google"))
        assertEquals(1, searchHits.size)
        assertEquals("sunset_beach.jpg", searchHits.first().originalFileName)

        // 4. Bulk SHA-1 duplicate pre-check
        val newBytes = "fresh_media_upload_payload".toByteArray()
        val (newSha1, _) = ImmichSha1Hasher.computeSha1Hex(ByteArrayInputStream(newBytes))
        val dupCheck = client.checkBulkDuplicates(
            listOf(
                ImmichBulkCheckItem("local-dup", existingSha1),
                ImmichBulkCheckItem("local-new", newSha1)
            )
        )
        assertTrue(dupCheck.first { it.localId == "local-dup" }.isDuplicate)
        assertEquals("existing-dup-99", dupCheck.first { it.localId == "local-dup" }.existingAssetId)
        assertFalse(dupCheck.first { it.localId == "local-new" }.isDuplicate)

        // 5. Multipart streaming upload & Range download
        val uploadOutcome = client.uploadAssetStream(
            fileName = "fresh.jpg",
            mimeType = "image/jpeg",
            fileBytes = newBytes.size.toLong(),
            input = ByteArrayInputStream(newBytes),
            deviceAssetId = "fresh-1",
            createdAtMs = nowMs,
            modifiedAtMs = nowMs,
            sha1Hex = newSha1
        )
        assertEquals("uploaded-tier1-1", uploadOutcome.assetId)
        assertEquals(newSha1, uploadedChecksums.last())
        val multipartText = uploadedChunks.last().toString(StandardCharsets.UTF_8)
        assertTrue(multipartText.contains("fresh_media_upload_payload"))
        assertTrue(multipartText.contains("name=\"assetData\"; filename=\"fresh.jpg\""))

        val rangeOut = ByteArrayOutputStream()
        val rangeCount = client.downloadOriginalStream("asset-1", rangeOut, offsetBytes = 10L)
        assertEquals((originalPayload.size - 10).toLong(), rangeCount)
        assertArrayEquals(originalPayload.copyOfRange(10, originalPayload.size), rangeOut.toByteArray())

        // 6. Thumbnail stream via Tier 1, then drop Tier 1 server and verify mid-session failover to Tier 2
        val thumb1 = client.fetchThumbnailStream("asset-1", ImmichThumbSize.THUMBNAIL) { stream, _ ->
            stream.readBytes().decodeToString()
        }
        assertEquals("PNG_THUMB_tier1", thumb1)

        // Kill Tier 1 server and mark prober offline for Tier 1 -> next call fails over to Tier 2 automatically!
        tier1Reachable.set(false)
        tier1Server.stop()

        val thumb2 = client.fetchThumbnailStream("asset-1", ImmichThumbSize.THUMBNAIL) { stream, _ ->
            stream.readBytes().decodeToString()
        }
        assertEquals("PNG_THUMB_tier2", thumb2)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        assertTrue(tier2Requests.isNotEmpty())

        // 7. DELETE /api/assets works cleanly on Tier 2
        client.deleteAssets(listOf("asset-1"))

        // 8. SyncStorageProvider adapter over ImmichApiClient + Tier 2 >95MB upload deferral in RemoteTransferQueue
        val syncProvider = ImmichSyncStorageProvider(client)
        val syncRoot = syncProvider.listChangesOrChildren(SyncListingRequest(parentPathOrId = "/"))
        assertTrue(syncRoot.items.any { it.isFolder && it.path == "/Albums" })

        val dedupedSync = syncProvider.uploadStream(
            metadata = SyncUploadMetadata(
                targetParentPathOrId = "/Albums/Trips",
                fileName = "dup.jpg",
                mimeType = "image/jpeg",
                totalBytes = 9L,
                sha1Hex = existingSha1
            ),
            input = ByteArrayInputStream("dup-bytes".toByteArray())
        )
        assertTrue(dedupedSync.wasDeduplicated)
        assertEquals(0L, dedupedSync.bytesUploaded)
        assertEquals("existing-dup-99", dedupedSync.item.remoteId)

        // Check RemoteTransferQueue defers >95MB Immich uploads on Tier 2 Hosted
        val netMonitor = NetworkChangeMonitor(null, configRepo, resolver, debounceMs = 50L)
        netMonitor.onNetworkAvailable(1L, setOf(NetworkTransportKind.CELLULAR), isUnmetered = false)
        val transferQueue = RemoteTransferQueue(
            transferDao = InMemoryRemoteTransferDao(),
            endpointResolver = resolver,
            networkMonitor = netMonitor,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            localSpaceProbe = object : LocalDiskSpaceProbe {
                override fun availableBytes(targetLocalPath: String?): Long = 2_000_000_000L
            },
            workScheduler = RecordingTransferWorkScheduler(),
            settingsProvider = {
                TransferPolicySettingsSnapshot(allowMobileDataTransfers = true)
            },
            clockMs = { nowMs }
        )
        val largeOutcome = transferQueue.enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.IMMICH,
                direction = RemoteTransferDirection.UPLOAD,
                title = "BigVideo.mp4",
                localUriOrPath = TestUriSupport.create("content://media/video/1").toString(),
                remotePath = "BigVideo.mp4",
                mimeType = "video/mp4",
                totalBytes = 120L * 1024L * 1024L
            )
        ) as TransferEnqueueOutcome.Enqueued
        assertTrue(largeOutcome.deferredForTier1)
        assertEquals(RemoteTransferStatus.DEFERRED_FOR_TIER_1, largeOutcome.task.statusEnum)
        netMonitor.close()

        // Confirm API key NEVER appeared in any request URI or query string
        assertTrue(capturedRequestUris.isNotEmpty())
        assertTrue(capturedRequestUris.none { it.contains(secretApiKey) })
    }
}
