package com.danielsapps.suite1337.core.remote.cloud

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncChangeType
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CloudDriveAdaptersIntegrationTest {

    private fun respondJson(ex: HttpExchange, code: Int, json: String, headers: Map<String, String> = emptyMap()) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun respondBytes(ex: HttpExchange, fullBytes: ByteArray) {
        val rangeHeader = ex.requestHeaders.getFirst("Range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val parts = rangeHeader.removePrefix("bytes=").split('-')
            val start = parts[0].toInt().coerceIn(0, fullBytes.size)
            val end = parts.getOrNull(1)?.toIntOrNull()?.coerceAtMost(fullBytes.lastIndex) ?: fullBytes.lastIndex
            val slice = if (start > end) ByteArray(0) else fullBytes.copyOfRange(start, end + 1)
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${fullBytes.size}")
            ex.sendResponseHeaders(206, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        } else {
            ex.sendResponseHeaders(200, fullBytes.size.toLong())
            ex.responseBody.use { it.write(fullBytes) }
        }
    }

    @Test
    fun `Dropbox encodeDropboxApiArg escapes non-ASCII characters strictly within printable ASCII`() {
        val encoded = DropboxStorageClient.encodeDropboxApiArg("""{"path":"/Videos/café ☕.mp4"}""")
        assertTrue(encoded.all { it.code in 0x20..0x7E })
        assertTrue(encoded.contains("\\u00e9"))
    }

    @Test
    fun `GoogleDrive, Dropbox, OneDrive, and Box adapters execute browse, chunked upload, delta, range read, and quota`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val repo = ServerConfigRepository(vaultStore, JvmAesGcmTestCipher())
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy()
        val resolver = TwoTierEndpointResolver(repo)
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = repo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao)
        )
        val oauth = OAuth2PkceCoordinator(repo, clockMs = { 1_700_000_000_000L })

        val storedObjects = ConcurrentHashMap<String, ByteArray>()
        val dbxSessionChunks = ConcurrentHashMap<String, ByteArrayOutputStream>()
        val odSessionBuffer = ByteArrayOutputStream()
        val boxSessionBuffer = ByteArrayOutputStream()
        val boxSessionParts = AtomicInteger(0)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        // Seed large multi-chunk payload (700 KiB so small chunk thresholds exercise chunked uploads!)
        val largePayload = ByteArray(700 * 1024) { i -> ((i * 7 + 3) and 0xFF).toByte() }
        val gdriveResumableBuf = ByteArrayOutputStream()

        server.createContext("/drive/v3") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.rawQuery.orEmpty()
            when {
                path == "/drive/v3/about" -> {
                    respondJson(ex, 200, """{"storageQuota":{"limit":"10737418240","usage":"2147483648"}}""")
                }
                path == "/drive/v3/drives" -> {
                    respondJson(ex, 200, """{"drives":[{"id":"sd_1","name":"StudioTeam"}]}""")
                }
                path == "/drive/v3/changes/startPageToken" -> {
                    respondJson(ex, 200, """{"startPageToken":"gd_tok_1"}""")
                }
                path == "/drive/v3/changes" -> {
                    respondJson(
                        ex,
                        200,
                        """{"newStartPageToken":"gd_tok_2","changes":[{"fileId":"gd_up_1","removed":false,"file":{"id":"gd_up_1","name":"resumable.mp4","mimeType":"video/mp4","size":"${gdriveResumableBuf.size()}","modifiedTime":"2026-12-11T10:00:00Z"}}]}"""
                    )
                }
                path == "/drive/v3/files/gd_up_1" && "alt=media" in query -> {
                    respondBytes(ex, gdriveResumableBuf.toByteArray())
                }
                path == "/drive/v3/files" && ex.requestMethod == "GET" -> {
                    val filesJson = buildString {
                        append("""[{"id":"gd_f1","name":"clip.mp4","mimeType":"video/mp4","size":"128","modifiedTime":"2026-12-11T09:00:00Z"}""")
                        if (gdriveResumableBuf.size() > 0) {
                            append(""",{"id":"gd_up_1","name":"resumable.mp4","mimeType":"video/mp4","size":"${gdriveResumableBuf.size()}","modifiedTime":"2026-12-11T10:00:00Z"}""")
                        }
                        append("]")
                    }
                    respondJson(ex, 200, """{"files":$filesJson}""")
                }
                else -> respondJson(ex, 200, "{}")
            }
        }
        server.createContext("/upload/drive/v3/files") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.rawQuery.orEmpty()
            val body = ex.requestBody.readBytes()
            when {
                path.startsWith("/upload/drive/v3/files") && "session=gd_up" !in query -> {
                    respondJson(
                        ex,
                        200,
                        "{}",
                        headers = mapOf("Location" to "$baseUrl/upload/drive/v3/files?uploadType=resumable&session=gd_up")
                    )
                }
                "session=gd_up" in query -> {
                    gdriveResumableBuf.write(body)
                    if (gdriveResumableBuf.size() < largePayload.size) {
                        ex.responseHeaders.add("Range", "bytes=0-${gdriveResumableBuf.size() - 1}")
                        ex.sendResponseHeaders(308, -1)
                        ex.close()
                    } else {
                        storedObjects["gdrive_resumable"] = gdriveResumableBuf.toByteArray()
                        respondJson(
                            ex,
                            200,
                            """{"id":"gd_up_1","name":"resumable.mp4","mimeType":"video/mp4","size":"${gdriveResumableBuf.size()}","modifiedTime":"2026-12-11T10:00:00Z"}"""
                        )
                    }
                }
                else -> respondJson(ex, 200, "{}")
            }
        }

        // Dropbox API & Content
        server.createContext("/2") { ex ->
            val path = ex.requestURI.path
            ex.requestBody.readBytes()
            when (path) {
                "/2/users/get_space_usage" -> {
                    respondJson(ex, 200, """{"used":536870912,"allocation":{"allocated":2147483648}}""")
                }
                "/2/files/list_folder" -> {
                    val hasUploaded = storedObjects.containsKey("dbx_up")
                    val extra = if (hasUploaded) """,{".tag":"file","id":"id:dbx_up","name":"dbx_video.mp4","path_display":"/dbx_video.mp4","size":${largePayload.size},"server_modified":"2026-12-11T10:00:00Z"}""" else ""
                    respondJson(ex, 200, """{"entries":[{".tag":"folder","id":"id:dir1","name":"Exports","path_display":"/Exports"}$extra],"cursor":"dbx_cur_1","has_more":false}""")
                }
                "/2/files/list_folder/continue" -> {
                    respondJson(ex, 200, """{"entries":[{".tag":"deleted","name":"old.tmp","path_display":"/old.tmp"}],"cursor":"dbx_cur_2","has_more":false}""")
                }
                else -> respondJson(ex, 200, "{}")
            }
        }
        server.createContext("/content/2") { ex ->
            val path = ex.requestURI.path
            val body = ex.requestBody.readBytes()
            when (path) {
                "/content/2/files/upload_session/start" -> {
                    dbxSessionChunks["dbx_sess_1"] = ByteArrayOutputStream().apply { write(body) }
                    respondJson(ex, 200, """{"session_id":"dbx_sess_1"}""")
                }
                "/content/2/files/upload_session/append_v2" -> {
                    dbxSessionChunks["dbx_sess_1"]?.write(body)
                    ex.sendResponseHeaders(200, -1)
                    ex.close()
                }
                "/content/2/files/upload_session/finish" -> {
                    val buf = dbxSessionChunks["dbx_sess_1"] ?: ByteArrayOutputStream()
                    buf.write(body)
                    val all = buf.toByteArray()
                    storedObjects["dbx_up"] = all
                    respondJson(ex, 200, """{".tag":"file","id":"id:dbx_up","name":"dbx_video.mp4","path_display":"/dbx_video.mp4","size":${all.size},"server_modified":"2026-12-11T10:00:00Z"}""")
                }
                "/content/2/files/download" -> {
                    respondBytes(ex, storedObjects["dbx_up"] ?: largePayload)
                }
                else -> respondJson(ex, 200, "{}")
            }
        }

        // OneDrive Graph v1.0
        server.createContext("/v1.0") { ex ->
            val path = ex.requestURI.path
            val method = ex.requestMethod
            val body = ex.requestBody.readBytes()
            when {
                path == "/v1.0/me/drive" -> {
                    respondJson(ex, 200, """{"id":"od_main","driveType":"personal","quota":{"used":1073741824,"total":5368709120,"remaining":4294967296,"state":"normal"}}""")
                }
                path == "/v1.0/me/drives" -> {
                    respondJson(ex, 200, """{"value":[{"id":"od_main","name":"Personal","driveType":"personal"}]}""")
                }
                path == "/v1.0/me/drive/root/children" -> {
                    respondJson(ex, 200, """{"value":[{"id":"od_1","name":"demo.mp4","size":1024,"file":{"mimeType":"video/mp4"}}]}""")
                }
                path == "/v1.0/me/drive/root/delta" -> {
                    respondJson(ex, 200, """{"value":[{"id":"od_up_1","name":"od_video.mp4","size":${largePayload.size},"file":{"mimeType":"video/mp4"}}],"@odata.deltaLink":"$baseUrl/v1.0/me/drive/root/delta?token=next_2"}""")
                }
                path.endsWith(":/createUploadSession") -> {
                    odSessionBuffer.reset()
                    respondJson(ex, 200, """{"uploadUrl":"$baseUrl/v1.0/upload_session/od_s1"}""")
                }
                path == "/v1.0/upload_session/od_s1" && method == "PUT" -> {
                    odSessionBuffer.write(body)
                    if (odSessionBuffer.size() < largePayload.size) {
                        respondJson(ex, 202, """{"nextExpectedRanges":["${odSessionBuffer.size()}-"]}""")
                    } else {
                        storedObjects["od_up"] = odSessionBuffer.toByteArray()
                        respondJson(ex, 201, """{"id":"od_up_1","name":"od_video.mp4","size":${odSessionBuffer.size()},"file":{"mimeType":"video/mp4"}}""")
                    }
                }
                path.startsWith("/v1.0/me/drive/items/") && path.endsWith("/content") -> {
                    respondBytes(ex, storedObjects["od_up"] ?: largePayload)
                }
                else -> respondJson(ex, 200, "{}")
            }
        }

        // Box API v2.0 & upload
        server.createContext("/2.0") { ex ->
            val path = ex.requestURI.path
            ex.requestBody.readBytes()
            when {
                path == "/2.0/users/me" -> {
                    respondJson(ex, 200, """{"id":"box_u1","login":"editor@example.com","space_amount":10737418240,"space_used":104857600}""")
                }
                path == "/2.0/folders/0/items" -> {
                    val hasUp = storedObjects.containsKey("box_up")
                    val extra = if (hasUp) """,{"id":"box_f2","type":"file","name":"box_clip.mp4","size":${largePayload.size}}""" else ""
                    respondJson(ex, 200, """{"total_count":1,"entries":[{"id":"box_f1","type":"file","name":"note.txt","size":42}$extra]}""")
                }
                path == "/2.0/events" -> {
                    respondJson(ex, 200, """{"next_stream_position":"pos_99","entries":[{"event_type":"ITEM_UPLOAD","source":{"id":"box_f2","type":"file","name":"box_clip.mp4","size":${largePayload.size}}}]}""")
                }
                path.startsWith("/2.0/files/") && path.endsWith("/content") -> {
                    respondBytes(ex, storedObjects["box_up"] ?: largePayload)
                }
                else -> respondJson(ex, 200, "{}")
            }
        }
        server.createContext("/upload/2.0") { ex ->
            val path = ex.requestURI.path
            val method = ex.requestMethod
            val body = ex.requestBody.readBytes()
            when {
                path == "/upload/2.0/files/upload_sessions" && method == "POST" -> {
                    boxSessionBuffer.reset()
                    boxSessionParts.set(0)
                    respondJson(
                        ex,
                        201,
                        """{"id":"box_sess_1","part_size":262144,"session_endpoints":{"upload_part":"$baseUrl/upload/2.0/files/upload_sessions/box_sess_1","commit":"$baseUrl/upload/2.0/files/upload_sessions/box_sess_1/commit","abort":"$baseUrl/upload/2.0/files/upload_sessions/box_sess_1"}}"""
                    )
                }
                path == "/upload/2.0/files/upload_sessions/box_sess_1" && method == "PUT" -> {
                    val partIdx = boxSessionParts.incrementAndGet()
                    boxSessionBuffer.write(body)
                    respondJson(ex, 200, """{"part":{"part_id":"p$partIdx","offset":${boxSessionBuffer.size() - body.size},"size":${body.size},"sha1":"fake"}}""")
                }
                path == "/upload/2.0/files/upload_sessions/box_sess_1/commit" && method == "POST" -> {
                    val committed = boxSessionBuffer.toByteArray()
                    storedObjects["box_up"] = committed
                    respondJson(ex, 201, """{"entries":[{"id":"box_f2","type":"file","name":"box_clip.mp4","size":${committed.size}}]}""")
                }
                else -> respondJson(ex, 200, "{}")
            }
        }
        server.start()

        try {
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.GOOGLE_DRIVE,
                    isEnabled = true,
                    tier2HostedUrl = "$baseUrl/drive/v3",
                    apiKeyOrToken = "gd_tok"
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.DROPBOX,
                    isEnabled = true,
                    tier2HostedUrl = "$baseUrl/2",
                    apiKeyOrToken = "dbx_tok"
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.ONEDRIVE,
                    isEnabled = true,
                    tier2HostedUrl = "$baseUrl/v1.0",
                    apiKeyOrToken = "od_tok"
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.BOX,
                    isEnabled = true,
                    tier2HostedUrl = "$baseUrl/2.0",
                    apiKeyOrToken = "box_tok"
                )
            )

            // 1. Google Drive (small 256 KiB chunk threshold)
            val gdClient = GoogleDriveStorageClient(
                repo, oauth, policy, quotaMonitor,
                chunkThresholdBytes = 256L * 1024L,
                resumableChunkBytes = 256L * 1024L
            )
            val gdSync = CloudSyncStorageProvider(gdClient)
            val gdFs = CloudExplorerFileSystem(gdClient)
            assertEquals("clip.mp4", gdFs.listDirectory("/").first { !it.isDirectory }.name)
            val gdUpload = gdSync.uploadStream(
                SyncUploadMetadata(
                    targetParentPathOrId = "/",
                    fileName = "resumable.mp4",
                    mimeType = "video/mp4",
                    totalBytes = largePayload.size.toLong()
                ),
                ByteArrayInputStream(largePayload)
            )
            assertEquals(largePayload.size.toLong(), gdUpload.bytesUploaded)
            assertArrayEquals(largePayload, storedObjects["gdrive_resumable"])
            val gdDelta = gdSync.listChangesOrChildren(SyncListingRequest(cursorOrChangeToken = "gd_tok_1"))
            assertTrue(gdDelta.isDeltaResult)
            assertEquals("gd_tok_2", gdDelta.nextChangeToken)
            val gdQuota = gdFs.getStorageQuota()!!
            assertEquals(2147483648L, gdQuota.usedBytes)

            // 2. Dropbox (256 KiB chunk size)
            val dbxClient = DropboxStorageClient(
                repo, oauth, policy, quotaMonitor,
                chunkThresholdBytes = 256L * 1024L,
                chunkSizeBytes = 256L * 1024L
            )
            val dbxSync = CloudSyncStorageProvider(dbxClient)
            val dbxUpload = dbxSync.uploadStream(
                SyncUploadMetadata("/", "dbx_video.mp4", "video/mp4", largePayload.size.toLong()),
                ByteArrayInputStream(largePayload)
            )
            assertEquals(largePayload.size.toLong(), dbxUpload.bytesUploaded)
            assertArrayEquals(largePayload, storedObjects["dbx_up"])
            val dbxDelta = dbxSync.listChangesOrChildren(SyncListingRequest(cursorOrChangeToken = "dbx_cur_1"))
            assertEquals(SyncChangeType.DELETED, dbxDelta.changes.first().changeType)
            assertEquals(536870912L, dbxClient.getStorageQuota()!!.usedBytes)

            // 3. OneDrive (320 KiB chunk size)
            val odClient = OneDriveStorageClient(
                repo, oauth, policy, quotaMonitor,
                chunkThresholdBytes = 256L * 1024L,
                chunkSizeBytes = 320L * 1024L
            )
            val odSync = CloudSyncStorageProvider(odClient)
            val odUpload = odSync.uploadStream(
                SyncUploadMetadata("/", "od_video.mp4", "video/mp4", largePayload.size.toLong()),
                ByteArrayInputStream(largePayload)
            )
            assertEquals(largePayload.size.toLong(), odUpload.bytesUploaded)
            assertArrayEquals(largePayload, storedObjects["od_up"])
            val odDelta = odSync.listChangesOrChildren(SyncListingRequest(cursorOrChangeToken = "$baseUrl/v1.0/me/drive/root/delta?token=1"))
            assertTrue(odDelta.nextChangeToken!!.contains("next_2"))
            assertEquals(1073741824L, odClient.getStorageQuota()!!.usedBytes)

            // 4. Box (256 KiB part_size)
            val boxClient = BoxStorageClient(
                repo, oauth, policy, quotaMonitor,
                chunkThresholdBytes = 256L * 1024L
            )
            val boxSync = CloudSyncStorageProvider(boxClient)
            val boxFs = CloudExplorerFileSystem(boxClient)
            val boxUpload = boxSync.uploadStream(
                SyncUploadMetadata("/", "box_clip.mp4", "video/mp4", largePayload.size.toLong()),
                ByteArrayInputStream(largePayload)
            )
            assertEquals(largePayload.size.toLong(), boxUpload.bytesUploaded)
            assertArrayEquals(largePayload, storedObjects["box_up"])
            assertTrue(boxSessionParts.get() >= 3)
            val rangeSlice = boxFs.openRandomAccess("/box_clip.mp4").use { raf ->
                val out = ByteArray(1024)
                raf.seek(10_000L)
                val n = raf.read(out, 0, out.size)
                assertEquals(1024, n)
                out
            }
            assertArrayEquals(largePayload.copyOfRange(10_000, 11_024), rangeSlice)
            assertEquals(104857600L, boxClient.getStorageQuota()!!.usedBytes)

            val snapshots = quotaMonitor.currentQuotasSnapshot()
            assertTrue(snapshots.any { it.serviceId == RemoteServiceId.GOOGLE_DRIVE && it.usedBytes == 2147483648L })
            assertTrue(snapshots.any { it.serviceId == RemoteServiceId.DROPBOX && it.usedBytes == 536870912L })
            assertTrue(snapshots.any { it.serviceId == RemoteServiceId.ONEDRIVE && it.usedBytes == 1073741824L })
            assertTrue(snapshots.any { it.serviceId == RemoteServiceId.BOX && it.usedBytes == 104857600L })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
