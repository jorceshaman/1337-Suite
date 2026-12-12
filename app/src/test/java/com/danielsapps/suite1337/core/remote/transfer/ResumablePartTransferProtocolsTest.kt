package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorContentCrypto
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudChunkedUploadEngine
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.ResolvedRemoteEndpoint
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.data.local.InMemoryNextcloudDao
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumablePartTransferProtocolsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun deterministicBytes(size: Int, seed: Long = 1337L): ByteArray =
        ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeSmbBackend(
        var payload: ByteArray,
        var remoteModifiedMs: Long,
        var failDownloadAtAbsoluteByte: Long = Long.MAX_VALUE,
        var failUploadAtAbsoluteByte: Long = Long.MAX_VALUE
    ) : SmbResumableShareBackend {
        val downloadStarts = mutableListOf<Long>()
        val uploadStarts = mutableListOf<Long>()
        val uploadedParts = LinkedHashMap<String, ByteArrayOutputStream>()
        val renamedTargets = LinkedHashMap<String, ByteArray>()
        var deletedRemoteCount = 0
        var deleteCalledWhenTargetExists: Boolean? = null
        var targetExistsCheck: (() -> Boolean)? = null

        override suspend fun statRemote(virtualPath: String): ResumableRemoteStat? {
            if (virtualPath.endsWith(ResumableTransferLedger.PART_SUFFIX)) {
                val part = uploadedParts[virtualPath] ?: return null
                return ResumableRemoteStat(part.size().toLong(), remoteModifiedMs)
            }
            val renamed = renamedTargets[virtualPath]
            if (renamed != null) return ResumableRemoteStat(renamed.size.toLong(), remoteModifiedMs)
            return ResumableRemoteStat(payload.size.toLong(), remoteModifiedMs)
        }

        override suspend fun downloadRangeToOutput(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            output: OutputStream,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long {
            downloadStarts += startOffsetBytes
            var pos = startOffsetBytes.toInt()
            val end = payload.size
            val chunk = 256 * 1024
            while (pos < end) {
                val toWrite = minOf(chunk, end - pos)
                val limit = (failDownloadAtAbsoluteByte - pos.toLong()).toInt()
                if (failDownloadAtAbsoluteByte < Long.MAX_VALUE && limit <= 0) {
                    throw IOException("Simulated SMB socket drop at $pos")
                }
                val actual = if (failDownloadAtAbsoluteByte < Long.MAX_VALUE) minOf(toWrite, limit) else toWrite
                output.write(payload, pos, actual)
                pos += actual
                onProgress(pos.toLong(), payload.size.toLong())
                if (pos.toLong() == failDownloadAtAbsoluteByte) {
                    throw IOException("Simulated SMB socket drop at $pos")
                }
            }
            return pos.toLong()
        }

        override suspend fun uploadRangeFromInput(
            partVirtualPath: String,
            targetVirtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            overwriteExisting: Boolean,
            input: InputStream,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long {
            uploadStarts += startOffsetBytes
            val existing = uploadedParts.getOrPut(partVirtualPath) { ByteArrayOutputStream() }
            if (startOffsetBytes == 0L) existing.reset()
            val buf = ByteArray(256 * 1024)
            var abs = startOffsetBytes
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                val allowed = if (failUploadAtAbsoluteByte < Long.MAX_VALUE) {
                    minOf(n, (failUploadAtAbsoluteByte - abs).toInt())
                } else n
                if (allowed <= 0) throw IOException("Simulated SMB upload drop at $abs")
                existing.write(buf, 0, allowed)
                abs += allowed
                onProgress(abs, totalBytes)
                if (abs == failUploadAtAbsoluteByte) {
                    throw IOException("Simulated SMB upload drop at $abs")
                }
            }
            return abs
        }

        override suspend fun renameRemotePart(partVirtualPath: String, targetVirtualPath: String, overwriteExisting: Boolean) {
            val part = uploadedParts.remove(partVirtualPath) ?: throw IOException("Missing part $partVirtualPath")
            renamedTargets[targetVirtualPath] = part.toByteArray()
        }

        override suspend fun deleteRemote(virtualPath: String): Boolean {
            deleteCalledWhenTargetExists = targetExistsCheck?.invoke()
            deletedRemoteCount++
            return true
        }
    }

    @Test
    fun `smb3 download resumes exact byte offset, unlinks Move source post-rename, and guards remote modification`() = runBlocking {
        val dir = tempFolder.newFolder("smb_dl")
        val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
        val size9MiB = 9 * 1024 * 1024
        val data = deterministicBytes(size9MiB, seed = 101L)
        val fiveMiB = 5L * 1024 * 1024
        val backend = FakeSmbBackend(data, remoteModifiedMs = 1_000L, failDownloadAtAbsoluteByte = fiveMiB)
        val partFile = File(dir, ResumableTransferLedger.hiddenPartFileName("video.mp4"))
        val finalFile = File(dir, "video.mp4")
        backend.targetExistsCheck = { finalFile.exists() }

        val entity = ledger.getOrCreateTransfer(
            explicitTransferId = "smb-dl-1",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMB3",
            serverId = "smb",
            title = "video.mp4",
            sourceUri = "smb://KESTREL04/Media/video.mp4",
            destParentUri = dir.absolutePath,
            destDisplayName = "video.mp4",
            partUriOrToken = partFile.absolutePath,
            totalBytes = size9MiB.toLong(),
            isMoveDeleteSource = true
        )

        // Attempt 1: fail mid-stream at 5 MiB.
        try {
            ResumableRemoteStreamOpener.downloadSmbResumable(
                backend = backend,
                ledger = ledger,
                transferId = entity.transferId,
                sourceVirtualPath = "/Media/video.mp4",
                sink = FileChannelPartSink(partFile, dir),
                finalFileName = "video.mp4",
                isMoveDeleteSource = true,
                isCancelled = { false }
            )
            fail("Expected simulated SMB drop")
        } catch (_: IOException) {
            // expected
        }
        assertTrue(partFile.exists())
        assertEquals(fiveMiB, partFile.length())
        assertFalse(finalFile.exists())
        assertEquals(0, backend.deletedRemoteCount)
        val pausedRow = ledger.getById(entity.transferId)!!
        assertEquals(fiveMiB, pausedRow.confirmedBytes)
        assertEquals(TransferDelayReason.CONNECTION_LOST_RETRYING, pausedRow.delayReasonEnum)

        // Attempt 2: resume from 5 MiB -> verify SHA-256 parity and post-rename move unlink.
        backend.failDownloadAtAbsoluteByte = Long.MAX_VALUE
        val outcome = ResumableRemoteStreamOpener.downloadSmbResumable(
            backend = backend,
            ledger = ledger,
            transferId = entity.transferId,
            sourceVirtualPath = "/Media/video.mp4",
            sink = FileChannelPartSink(partFile, dir),
            finalFileName = "video.mp4",
            isMoveDeleteSource = true,
            isCancelled = { false }
        )
        assertEquals(fiveMiB, outcome.startOffsetBytes)
        assertFalse(outcome.restartedFromZero)
        assertFalse(partFile.exists())
        assertTrue(finalFile.exists())
        assertEquals(sha256Hex(data), sha256Hex(finalFile.readBytes()))
        assertEquals(1, backend.deletedRemoteCount)
        assertEquals(true, backend.deleteCalledWhenTargetExists)

        // Remote modification guard test: stage 4 MiB part with mtime 1000L, then change remote mtime to 2000L.
        val modDir = tempFolder.newFolder("smb_dl_mod")
        val modPart = File(modDir, ResumableTransferLedger.hiddenPartFileName("clip.mp4"))
        val modFinal = File(modDir, "clip.mp4")
        modPart.writeBytes(data.copyOfRange(0, 4 * 1024 * 1024))
        val newData = deterministicBytes(5 * 1024 * 1024, seed = 202L)
        val modBackend = FakeSmbBackend(newData, remoteModifiedMs = 2_000L)
        val modEntity = ledger.getOrCreateTransfer(
            explicitTransferId = "smb-dl-mod",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMB3",
            title = "clip.mp4",
            sourceUri = "smb://KESTREL04/Media/clip.mp4",
            destParentUri = modDir.absolutePath,
            destDisplayName = "clip.mp4",
            partUriOrToken = modPart.absolutePath,
            totalBytes = 4L * 1024 * 1024,
            validatorModifiedMs = 1_000L
        )
        ledger.recordContiguousProgress(modEntity.transferId, 4L * 1024 * 1024, 4L * 1024 * 1024, modPart.absolutePath, 1_000L, force = true)
        val restartedOutcome = ResumableRemoteStreamOpener.downloadSmbResumable(
            backend = modBackend,
            ledger = ledger,
            transferId = modEntity.transferId,
            sourceVirtualPath = "/Media/clip.mp4",
            sink = FileChannelPartSink(modPart, modDir),
            finalFileName = "clip.mp4",
            isMoveDeleteSource = false,
            isCancelled = { false }
        )
        assertTrue(restartedOutcome.restartedFromZero)
        assertEquals(0L, restartedOutcome.startOffsetBytes)
        assertEquals(sha256Hex(newData), sha256Hex(modFinal.readBytes()))
    }

    @Test
    fun `smb3 upload resumes from remote part offset and renames atomically`() = runBlocking {
        val dir = tempFolder.newFolder("smb_ul")
        val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
        val size7MiB = 7 * 1024 * 1024
        val fourMiB = 4L * 1024 * 1024
        val payload = deterministicBytes(size7MiB, seed = 303L)
        val localFile = File(dir, "clip.mkv").apply { writeBytes(payload) }
        val mtime = localFile.lastModified()
        val backend = FakeSmbBackend(ByteArray(0), remoteModifiedMs = mtime, failUploadAtAbsoluteByte = fourMiB)
        val entity = ledger.getOrCreateTransfer(
            explicitTransferId = "smb-ul-1",
            direction = TransferRecordDirection.UPLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMB3",
            serverId = "smb",
            title = "clip.mkv",
            sourceUri = localFile.absolutePath,
            destParentUri = "/Exports",
            destDisplayName = "clip.mkv",
            totalBytes = size7MiB.toLong()
        )
        val openAtOffset: suspend (Long) -> InputStream = { off ->
            FileInputStream(localFile).also { if (off > 0L) it.channel.position(off) }
        }
        try {
            ResumableRemoteStreamOpener.uploadSmbResumable(
                backend = backend,
                ledger = ledger,
                transferId = entity.transferId,
                targetParentVirtualPath = "/Exports",
                fileName = "clip.mkv",
                localTotalBytes = size7MiB.toLong(),
                localLastModifiedMs = mtime,
                overwriteExisting = true,
                openLocalInputAtOffset = openAtOffset,
                isCancelled = { false }
            )
            fail("Expected simulated SMB upload drop")
        } catch (_: IOException) {
            // expected
        }
        assertEquals(fourMiB, ledger.getById(entity.transferId)!!.confirmedBytes)

        backend.failUploadAtAbsoluteByte = Long.MAX_VALUE
        val outcome = ResumableRemoteStreamOpener.uploadSmbResumable(
            backend = backend,
            ledger = ledger,
            transferId = entity.transferId,
            targetParentVirtualPath = "/Exports",
            fileName = "clip.mkv",
            localTotalBytes = size7MiB.toLong(),
            localLastModifiedMs = mtime,
            overwriteExisting = true,
            openLocalInputAtOffset = openAtOffset,
            isCancelled = { false }
        )
        assertEquals(fourMiB, outcome.startOffsetBytes)
        assertEquals(listOf(0L, fourMiB), backend.uploadStarts)
        val uploaded = backend.renamedTargets["/Exports/clip.mkv"]
        assertNotNull(uploaded)
        assertEquals(sha256Hex(payload), sha256Hex(uploaded!!))
    }

    @Test
    fun `http range download handles 206 resume with If-Range and resets cleanly on 200 OK`() = runBlocking {
        val dir = tempFolder.newFolder("http_dl")
        val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
        val size6MiB = 6 * 1024 * 1024
        val threeMiB = 3 * 1024 * 1024
        val payload = deterministicBytes(size6MiB, seed = 404L)
        val seenHeaders = mutableListOf<Map<String, String>>()
        val attempt = AtomicInteger(0)

        val rangeTransport = object : HttpRangeTransport {
            override suspend fun open(url: String, headers: Map<String, String>): HttpRangeResponse {
                seenHeaders += headers
                return if (attempt.getAndIncrement() == 0) {
                    val partial = object : InputStream() {
                        var pos = 0
                        override fun read(): Int = if (pos >= threeMiB) throw IOException("drop") else payload[pos++].toInt() and 0xFF
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (pos >= threeMiB) throw IOException("drop at 3 MiB")
                            val n = minOf(len, threeMiB - pos)
                            System.arraycopy(payload, pos, b, off, n)
                            pos += n
                            return n
                        }
                    }
                    HttpRangeResponse(200, partial, size6MiB.toLong(), etag = "\"v1\"")
                } else {
                    val start = headers["Range"]!!.removePrefix("bytes=").removeSuffix("-").toInt()
                    HttpRangeResponse(
                        statusCode = 206,
                        body = ByteArrayInputStream(payload, start, size6MiB - start),
                        contentLength = (size6MiB - start).toLong(),
                        contentRangeHeader = "bytes $start-${size6MiB - 1}/$size6MiB",
                        etag = "\"v1\""
                    )
                }
            }
        }

        val partFile = File(dir, ResumableTransferLedger.hiddenPartFileName("model.onnx"))
        val entity = ledger.getOrCreateTransfer(
            explicitTransferId = "http-206",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.AI_MODEL,
            protocolLabel = "HTTP",
            title = "model.onnx",
            sourceUri = "http://192.168.47.182:8080/model.onnx",
            destParentUri = dir.absolutePath,
            destDisplayName = "model.onnx",
            partUriOrToken = partFile.absolutePath,
            totalBytes = size6MiB.toLong()
        )
        try {
            ResumableRemoteStreamOpener.downloadHttpRangeResumable(rangeTransport, "http://192.168.47.182:8080/model.onnx", emptyMap(), ledger, entity.transferId, FileChannelPartSink(partFile, dir), "model.onnx", { false })
            fail("Expected simulated HTTP drop")
        } catch (_: IOException) {
            // expected
        }
        val outcome206 = ResumableRemoteStreamOpener.downloadHttpRangeResumable(rangeTransport, "http://192.168.47.182:8080/model.onnx", emptyMap(), ledger, entity.transferId, FileChannelPartSink(partFile, dir), "model.onnx", { false })
        assertEquals("bytes=$threeMiB-", seenHeaders[1]["Range"])
        assertEquals("\"v1\"", seenHeaders[1]["If-Range"])
        assertFalse(outcome206.restartedFromZero)
        assertEquals(sha256Hex(payload), sha256Hex(File(dir, "model.onnx").readBytes()))

        // 200 OK fallback reset test.
        val resetDir = tempFolder.newFolder("http_200_reset")
        val resetPart = File(resetDir, ResumableTransferLedger.hiddenPartFileName("fresh.bin"))
        val freshPayload = deterministicBytes(2 * 1024 * 1024, seed = 505L)
        resetPart.writeBytes(deterministicBytes(1024 * 1024, seed = 999L))
        val resetEntity = ledger.getOrCreateTransfer(
            explicitTransferId = "http-200",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.MUSIC,
            protocolLabel = "HTTP",
            title = "fresh.bin",
            sourceUri = "http://192.168.47.182:4533/fresh.bin",
            destParentUri = resetDir.absolutePath,
            destDisplayName = "fresh.bin",
            partUriOrToken = resetPart.absolutePath,
            totalBytes = 1024L * 1024L
        )
        ledger.recordContiguousProgress(resetEntity.transferId, 1024L * 1024L, 2L * 1024 * 1024, resetPart.absolutePath, validatorEtag = "\"old\"", force = true)
        val ok200Transport = object : HttpRangeTransport {
            override suspend fun open(url: String, headers: Map<String, String>): HttpRangeResponse =
                HttpRangeResponse(200, ByteArrayInputStream(freshPayload), freshPayload.size.toLong(), etag = "\"new\"")
        }
        val resetOutcome = ResumableRemoteStreamOpener.downloadHttpRangeResumable(ok200Transport, "http://192.168.47.182:4533/fresh.bin", emptyMap(), ledger, resetEntity.transferId, FileChannelPartSink(resetPart, resetDir), "fresh.bin", { false })
        assertTrue(resetOutcome.restartedFromZero)
        assertEquals(0L, resetOutcome.startOffsetBytes)
        assertEquals(sha256Hex(freshPayload), sha256Hex(File(resetDir, "fresh.bin").readBytes()))
    }

    @Test
    fun `nextcloud 10 MiB chunked upload v2 preserves uuid on transient error and resumes remaining chunks`() = runBlocking {
        val tenMiB = 10L * 1024 * 1024
        val payload = deterministicBytes(25 * 1024 * 1024, seed = 606L)
        val stagedChunks = LinkedHashMap<String, ByteArray>()
        val methods = CopyOnWriteArrayList<String>()
        val failChunk2Once = AtomicBoolean(true)
        var assembledBytes = ByteArray(0)
        var deleteCalled = false

        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            val method = ex.requestMethod.uppercase()
            val path = ex.requestURI.rawPath.orEmpty()
            val body = ex.requestBody.readBytes()
            methods += "$method:$path"
            try {
                when {
                    method == "MKCOL" -> ex.sendResponseHeaders(201, -1)
                    method == "DELETE" -> {
                        deleteCalled = true
                        ex.sendResponseHeaders(204, -1)
                    }
                    method == "PROPFIND" -> {
                        val entries = stagedChunks.entries.joinToString("") { (name, bytes) ->
                            """<d:response><d:href>$path$name</d:href><d:propstat><d:prop><d:getcontentlength>${bytes.size}</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                        }
                        val xml = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">$entries</d:multistatus>""".toByteArray(StandardCharsets.UTF_8)
                        ex.sendResponseHeaders(207, xml.size.toLong())
                        ex.responseBody.write(xml)
                    }
                    method == "PUT" -> {
                        val chunkName = path.substringAfterLast('/')
                        if (chunkName == "0000000000000002" && failChunk2Once.compareAndSet(true, false)) {
                            ex.sendResponseHeaders(503, -1)
                        } else {
                            stagedChunks[chunkName] = body
                            ex.sendResponseHeaders(201, -1)
                        }
                    }
                    method == "MOVE" -> {
                        val out = ByteArrayOutputStream()
                        stagedChunks.keys.sorted().forEach { k -> out.write(stagedChunks[k]!!) }
                        assembledBytes = out.toByteArray()
                        ex.sendResponseHeaders(201, -1)
                    }
                    else -> ex.sendResponseHeaders(404, -1)
                }
            } finally {
                ex.close()
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            val cfg = RemoteServiceConfig(RemoteServiceId.NEXTCLOUD, isEnabled = true, tier1LocalUrl = baseUrl, username = "mediauser", password = "pw")
            repo.saveConfig(cfg)
            val resolver = TwoTierEndpointResolver(repo)
            val policy = ServiceTransferPolicy()
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao))
            val dav = WebDavStorageClient(repo, resolver, policy, monitor)
            val ncDao = InMemoryNextcloudDao()
            val resolved = ResolvedRemoteEndpoint(cfg, baseUrl, isLocalTier = true, tierLabel = "Tier 1 LAN")
            var checkpointUuid: String? = null

            try {
                NextcloudChunkedUploadEngine.executeChunkedUploadV2(
                    delegate = dav,
                    nextcloudDao = ncDao,
                    chunkSizeBytes = tenMiB,
                    clockMs = { 10_000L },
                    resolved = resolved,
                    userId = "mediauser",
                    destinationVirtualPath = "/Uploads/archive.bin",
                    destinationUrl = "$baseUrl/remote.php/dav/files/mediauser/Uploads/archive.bin",
                    mimeType = "application/octet-stream",
                    totalBytesHint = payload.size.toLong(),
                    lastModifiedMs = 5_000L,
                    overwriteExisting = true,
                    input = ByteArrayInputStream(payload),
                    resumableSessionUuid = null,
                    isCancelled = { false },
                    onProgress = { _, _ -> },
                    onSessionCheckpoint = { _, uuid, _ -> checkpointUuid = uuid },
                    ifMatchEtag = null,
                    lockToken = null
                )
                fail("Expected transient 503 on chunk 2")
            } catch (_: IOException) {
                // expected
            }
            assertFalse("Staging session must be preserved on transient 503", deleteCalled)
            assertNotNull(checkpointUuid)
            methods.clear()

            val totalUploaded = NextcloudChunkedUploadEngine.executeChunkedUploadV2(
                delegate = dav,
                nextcloudDao = ncDao,
                chunkSizeBytes = tenMiB,
                clockMs = { 20_000L },
                resolved = resolved,
                userId = "mediauser",
                destinationVirtualPath = "/Uploads/archive.bin",
                destinationUrl = "$baseUrl/remote.php/dav/files/mediauser/Uploads/archive.bin",
                mimeType = "application/octet-stream",
                totalBytesHint = payload.size.toLong(),
                lastModifiedMs = 5_000L,
                overwriteExisting = true,
                input = ByteArrayInputStream(payload),
                resumableSessionUuid = checkpointUuid,
                isCancelled = { false },
                onProgress = { _, _ -> },
                onSessionCheckpoint = { _, _, _ -> },
                ifMatchEtag = null,
                lockToken = null
            )
            assertEquals(payload.size.toLong(), totalUploaded)
            assertFalse("Chunk 1 must be skipped on resume", methods.any { it.startsWith("PUT:") && it.endsWith("0000000000000001") })
            assertTrue(methods.any { it.startsWith("PUT:") && it.endsWith("0000000000000002") })
            assertTrue(methods.any { it.startsWith("PUT:") && it.endsWith("0000000000000003") })
            assertEquals(sha256Hex(payload), sha256Hex(assembledBytes))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `cryptomator format 8 rolls back non-aligned offset to 32 KiB boundary and restores cleartext parity`() = runBlocking {
        val vaultParent = tempFolder.newFolder("cm_vault")
        val dlDir = tempFolder.newFolder("cm_dl")
        val backingFs = LocalDirectFileSystem("local_cm", "VaultHost", vaultParent)
        val pw = "SuiteVaultTest!".toCharArray()
        val (vaultDir, initKey) = CryptomatorExplorerFileSystem.initializeEmptyVault(backingFs, backingFs.rootPath, "Vault", pw, scryptCostParam = 1024, scryptBlockSize = 8)
        initKey.zeroize()
        val cryptoFs = CryptomatorExplorerFileSystem.openVault("cm", "Vault", backingFs, vaultDir.path, pw)
        val payload = deterministicBytes(100_000, seed = 707L)
        cryptoFs.openOutputStream("/report.bin", "application/octet-stream", append = false).use { it.write(payload) }

        val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
        val partFile = File(dlDir, ResumableTransferLedger.hiddenPartFileName("report.bin"))
        // Simulate partial download interrupted mid-chunk at non-aligned byte 50,000.
        partFile.writeBytes(payload.copyOfRange(0, 50_000))
        val backing = cryptoFs.resolveEncryptedFileBacking("/report.bin")
        val entity = ledger.getOrCreateTransfer(
            explicitTransferId = "cm-dl-1",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "Cryptomator",
            title = "report.bin",
            sourceUri = "cryptomator://cm/report.bin",
            destParentUri = dlDir.absolutePath,
            destDisplayName = "report.bin",
            partUriOrToken = partFile.absolutePath,
            totalBytes = payload.size.toLong(),
            validatorModifiedMs = backing.lastModifiedMs
        )
        ledger.recordContiguousProgress(entity.transferId, 50_000L, payload.size.toLong(), partFile.absolutePath, backing.lastModifiedMs, force = true)

        val cipherOffsets = mutableListOf<Long>()
        val outcome = ResumableRemoteStreamOpener.downloadCryptomatorResumable(
            vaultFs = cryptoFs,
            virtualPath = "/report.bin",
            ledger = ledger,
            transferId = entity.transferId,
            sink = FileChannelPartSink(partFile, dlDir),
            finalFileName = "report.bin",
            openCiphertextAtOffset = { path, off ->
                cipherOffsets += off
                val raf = cryptoFs.backingFs.openRandomAccess(path)
                raf.seek(off)
                object : InputStream() {
                    override fun read(): Int {
                        val b = ByteArray(1)
                        return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xFF
                    }
                    override fun read(b: ByteArray, offArr: Int, len: Int): Int = raf.read(b, offArr, len)
                    override fun close() = raf.close()
                }
            },
            isCancelled = { false }
        )
        assertEquals(32_768L, outcome.startOffsetBytes)
        assertEquals(
            CryptomatorContentCrypto.HEADER_SIZE.toLong() + CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE.toLong(),
            cipherOffsets[1]
        )
        assertEquals(sha256Hex(payload), sha256Hex(File(dlDir, "report.bin").readBytes()))
        cryptoFs.lock()
    }

    @Test
    fun `telemetry EMA speed anchors to attemptStartOffsetBytes after resume`() {
        val fakeClock = AtomicLong(1_000L)
        val startOffset = 500L * 1024 * 1024
        val total = 1_000L * 1024 * 1024
        val tracker = TransferTelemetryTracker(
            sessionId = "ema-test",
            kind = TransferOperationKind.DOWNLOAD,
            initialFileName = "big.iso",
            totalItems = 1,
            totalBytes = total,
            elapsedClockMs = { fakeClock.get() },
            throttleIntervalMs = 100L,
            initialAttemptStartOffsetBytes = startOffset,
            mechanismBadge = "SMB3"
        )
        tracker.onUpdate(bytesTransferred = startOffset, forceFlush = true)
        fakeClock.set(2_000L)
        val snap = tracker.onUpdate(bytesTransferred = startOffset + 10L * 1024 * 1024, forceFlush = true)!!
        val expected10MiBps = 10L * 1024 * 1024
        assertEquals(expected10MiBps.toDouble(), snap.speedBytesPerSec.toDouble(), 1024.0)
    }
}
