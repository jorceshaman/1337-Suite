package com.danielsapps.suite1337.core.remote.s3

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.cloud.CloudExplorerFileSystem
import com.danielsapps.suite1337.core.remote.cloud.CloudSyncStorageProvider
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class S3SigV4AndStorageClientIntegrationTest {

    @Test
    fun `AwsSigV4Signer produces valid AWS4-HMAC-SHA256 headers and S3EndpointSpec handles path and virtual-hosted styles`() {
        val signed = AwsSigV4Signer.signRequest(
            method = "GET",
            hostHeader = "192.168.1.20:9000",
            canonicalUriPath = "/media-bucket",
            queryParams = listOf("list-type" to "2", "prefix" to "Exports/"),
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            region = "us-east-1",
            now = Instant.parse("2026-12-11T12:00:00Z")
        )
        assertTrue(signed.authorizationHeader.startsWith("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20261211/us-east-1/s3/aws4_request"))
        assertTrue(signed.authorizationHeader.contains("SignedHeaders=host;x-amz-content-sha256;x-amz-date"))
        assertEquals(64, signed.signatureHex.length)
        assertEquals("20261211T120000Z", signed.headers["x-amz-date"])

        // Virtual-hosted AWS S3
        val awsCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.S3,
            tier2HostedUrl = "https://s3.us-east-1.amazonaws.com",
            s3BucketName = "my-media-archive",
            s3KeyPrefix = "suite1337",
            s3Region = "us-east-1",
            s3ForcePathStyle = false,
            username = "access1",
            password = "secret1"
        )
        val awsSpec = S3EndpointSpec.fromConfig("https://s3.us-east-1.amazonaws.com", awsCfg)
        val target = awsSpec.buildTarget(objectKey = awsSpec.toObjectKey("/Clips/hello world.mp4"))
        assertEquals("my-media-archive.s3.us-east-1.amazonaws.com", target.hostHeader)
        assertEquals("https://my-media-archive.s3.us-east-1.amazonaws.com/suite1337/Clips/hello%20world.mp4", target.fullUrl)
        assertEquals("/Clips/hello world.mp4", awsSpec.fromObjectKeyToVirtualPath("suite1337/Clips/hello world.mp4"))

        // Path-style Cloudflare R2 / MinIO
        val r2Cfg = awsCfg.copy(
            tier2HostedUrl = "https://acc123.r2.cloudflarestorage.com",
            s3Region = "auto",
            s3ForcePathStyle = true
        )
        val r2Spec = S3EndpointSpec.fromConfig("https://acc123.r2.cloudflarestorage.com", r2Cfg)
        val r2Target = r2Spec.buildTarget("suite1337/a.png")
        assertEquals("https://acc123.r2.cloudflarestorage.com/my-media-archive/suite1337/a.png", r2Target.fullUrl)
    }

    @Test
    fun `S3StorageClient executes Tier-1 probe, ListObjectsV2, Range GET, multipart upload, rename, delete, and quota`() = runBlocking {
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

        val objects = ConcurrentHashMap<String, ByteArray>()
        val multipartUploads = ConcurrentHashMap<String, TreeMap<Int, ByteArray>>()
        val sigV4AuthSeen = AtomicInteger(0)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            if (auth.startsWith("AWS4-HMAC-SHA256")) {
                sigV4AuthSeen.incrementAndGet()
            } else {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }

            val uriPath = ex.requestURI.path.removePrefix("/testbucket").trimStart('/')
            val queryMap = ex.requestURI.rawQuery.orEmpty()
                .split('&')
                .filter { it.isNotBlank() }
                .associate {
                    val k = it.substringBefore('=')
                    val v = it.substringAfter('=', "")
                    k to v
                }

            when {
                ex.requestMethod == "GET" && queryMap.containsKey("list-type") -> {
                    val prefix = java.net.URLDecoder.decode(queryMap["prefix"].orEmpty(), StandardCharsets.UTF_8.name())
                    val delimiter = java.net.URLDecoder.decode(queryMap["delimiter"].orEmpty(), StandardCharsets.UTF_8.name())
                    val commonPrefixes = linkedSetOf<String>()
                    val matchingContents = mutableListOf<Pair<String, Int>>()

                    objects.entries.sortedBy { it.key }.forEach { (key, data) ->
                        if (!key.startsWith(prefix)) return@forEach
                        val rest = key.removePrefix(prefix)
                        if (delimiter == "/" && "/" in rest) {
                            commonPrefixes += prefix + rest.substringBefore('/') + "/"
                        } else if (rest.isNotEmpty()) {
                            matchingContents += key to data.size
                        }
                    }

                    val xml = buildString {
                        append("""<?xml version="1.0" encoding="UTF-8"?>""")
                        append("""<ListBucketResult><Name>testbucket</Name><IsTruncated>false</IsTruncated>""")
                        matchingContents.forEach { (k, sz) ->
                            append("<Contents><Key>$k</Key><Size>$sz</Size><LastModified>2026-12-11T10:00:00Z</LastModified><ETag>\"etag1\"</ETag></Contents>")
                        }
                        commonPrefixes.forEach { cp ->
                            append("<CommonPrefixes><Prefix>$cp</Prefix></CommonPrefixes>")
                        }
                        append("</ListBucketResult>")
                    }.toByteArray(StandardCharsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "application/xml")
                    ex.sendResponseHeaders(200, xml.size.toLong())
                    ex.responseBody.use { it.write(xml) }
                }

                ex.requestMethod == "POST" && queryMap.containsKey("uploads") -> {
                    val uploadId = "up_s3_1"
                    multipartUploads[uploadId] = TreeMap()
                    val xml = """<InitiateMultipartUploadResult><Bucket>testbucket</Bucket><Key>$uriPath</Key><UploadId>$uploadId</UploadId></InitiateMultipartUploadResult>"""
                        .toByteArray(StandardCharsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "application/xml")
                    ex.sendResponseHeaders(200, xml.size.toLong())
                    ex.responseBody.use { it.write(xml) }
                }

                ex.requestMethod == "POST" && queryMap.containsKey("uploadId") -> {
                    ex.requestBody.readBytes()
                    val uploadId = queryMap["uploadId"].orEmpty()
                    val parts = multipartUploads.remove(uploadId) ?: TreeMap()
                    val out = ByteArrayOutputStream()
                    parts.values.forEach { out.write(it) }
                    objects[uriPath] = out.toByteArray()
                    val xml = """<CompleteMultipartUploadResult><Key>$uriPath</Key><ETag>"mp_final"</ETag></CompleteMultipartUploadResult>"""
                        .toByteArray(StandardCharsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "application/xml")
                    ex.sendResponseHeaders(200, xml.size.toLong())
                    ex.responseBody.use { it.write(xml) }
                }

                ex.requestMethod == "PUT" && queryMap.containsKey("uploadId") -> {
                    val uploadId = queryMap["uploadId"].orEmpty()
                    val partNum = queryMap["partNumber"]?.toIntOrNull() ?: 1
                    val partBytes = ex.requestBody.readBytes()
                    multipartUploads.computeIfAbsent(uploadId) { TreeMap() }[partNum] = partBytes
                    ex.responseHeaders.add("ETag", "\"part_$partNum\"")
                    ex.sendResponseHeaders(200, -1)
                    ex.close()
                }

                ex.requestMethod == "PUT" -> {
                    val copySrc = ex.requestHeaders.getFirst("x-amz-copy-source")
                    if (!copySrc.isNullOrBlank()) {
                        val decodedSrc = java.net.URLDecoder.decode(copySrc.removePrefix("/testbucket/"), StandardCharsets.UTF_8.name())
                        val copied = objects[decodedSrc] ?: ByteArray(0)
                        objects[uriPath] = copied
                        val xml = """<CopyObjectResult><ETag>"cp1"</ETag></CopyObjectResult>""".toByteArray(StandardCharsets.UTF_8)
                        ex.sendResponseHeaders(200, xml.size.toLong())
                        ex.responseBody.use { it.write(xml) }
                    } else {
                        val data = ex.requestBody.readBytes()
                        objects[uriPath] = data
                        ex.responseHeaders.add("ETag", "\"put1\"")
                        ex.sendResponseHeaders(200, -1)
                        ex.close()
                    }
                }

                ex.requestMethod == "HEAD" -> {
                    val data = objects[uriPath]
                    if (data == null) {
                        ex.sendResponseHeaders(404, -1)
                    } else {
                        ex.responseHeaders.add("Content-Length", data.size.toString())
                        ex.responseHeaders.add("Content-Type", "application/octet-stream")
                        ex.sendResponseHeaders(200, -1)
                    }
                    ex.close()
                }

                ex.requestMethod == "GET" -> {
                    val data = objects[uriPath]
                    if (data == null) {
                        ex.sendResponseHeaders(404, -1)
                        ex.close()
                    } else {
                        val range = ex.requestHeaders.getFirst("Range")
                        if (range != null && range.startsWith("bytes=")) {
                            val start = range.removePrefix("bytes=").substringBefore('-').toInt().coerceIn(0, data.size)
                            val slice = data.copyOfRange(start, data.size)
                            ex.responseHeaders.add("Content-Range", "bytes $start-${data.lastIndex}/${data.size}")
                            ex.sendResponseHeaders(206, slice.size.toLong())
                            ex.responseBody.use { it.write(slice) }
                        } else {
                            ex.sendResponseHeaders(200, data.size.toLong())
                            ex.responseBody.use { it.write(data) }
                        }
                    }
                }

                ex.requestMethod == "DELETE" -> {
                    objects.remove(uriPath)
                    ex.sendResponseHeaders(204, -1)
                    ex.close()
                }

                else -> {
                    ex.sendResponseHeaders(404, -1)
                    ex.close()
                }
            }
        }
        server.start()

        try {
            objects["media/Secrets/.nomedia"] = ByteArray(0)
            objects["media/Secrets/hidden.jpg"] = ByteArray(32) { 1 }

            val cfg = RemoteServiceConfig(
                serviceId = RemoteServiceId.S3,
                isEnabled = true,
                tier1LocalUrl = baseUrl,
                s3BucketName = "testbucket",
                s3KeyPrefix = "media",
                s3Region = "us-east-1",
                s3ForcePathStyle = true,
                s3QuotaLimitBytes = 1_000_000L,
                username = "MINIOACCESS123",
                password = "MINIOSECRET456"
            )
            repo.saveConfig(cfg)

            // Tier 1 probe via DefaultNetworkEndpointProber -> S3StorageClient.probeEndpoint
            val resolved = resolver.resolve(RemoteServiceId.S3, cfg)
            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolved.state)
            assertTrue(sigV4AuthSeen.get() >= 1)

            val s3Client = S3StorageClient(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = quotaMonitor,
                multipartThresholdBytes = 128L * 1024L,
                multipartPartBytes = 64L * 1024L
            )
            val s3Fs = CloudExplorerFileSystem(s3Client)
            val s3Sync = CloudSyncStorageProvider(s3Client)

            // .nomedia detection in hidden subfolder
            val secretsEntries = s3Fs.listDirectory("/Secrets", includeHidden = true)
            assertTrue(secretsEntries.any { it.name == "hidden.jpg" && it.hasNomediaSentinel })

            // Single PUT upload + multipart upload (> 128 KiB)
            val smallData = "hello-s3".toByteArray(StandardCharsets.UTF_8)
            s3Sync.uploadStream(
                SyncUploadMetadata("/", "small.txt", "text/plain", smallData.size.toLong()),
                ByteArrayInputStream(smallData)
            )
            assertArrayEquals(smallData, objects["media/small.txt"])

            val largeS3Payload = ByteArray(200 * 1024) { i -> ((i * 11 + 2) and 0xFF).toByte() }
            val mpOutcome = s3Sync.uploadStream(
                SyncUploadMetadata("/Clips", "big_video.mp4", "video/mp4", largeS3Payload.size.toLong()),
                ByteArrayInputStream(largeS3Payload)
            )
            assertEquals(largeS3Payload.size.toLong(), mpOutcome.bytesUploaded)
            assertArrayEquals(largeS3Payload, objects["media/Clips/big_video.mp4"])

            // Range seek check
            val seekSlice = ByteArray(4096)
            val readLen = s3Fs.openRandomAccess("/Clips/big_video.mp4").use { raf ->
                raf.seek(70_000L)
                raf.read(seekSlice, 0, seekSlice.size)
            }
            assertEquals(4096, readLen)
            assertArrayEquals(largeS3Payload.copyOfRange(70_000, 74_096), seekSlice)

            // Rename + delete
            val renamed = s3Fs.rename("/small.txt", "renamed.txt")
            assertEquals("/renamed.txt", renamed.path)
            assertNull(s3Fs.stat("/small.txt"))
            assertNotNull(s3Fs.stat("/renamed.txt"))
            assertTrue(s3Fs.delete("/renamed.txt", recursive = false))
            assertNull(s3Fs.stat("/renamed.txt"))

            // Quota reporting (200 KiB + 32 bytes used vs 1_000_000 configured cap)
            val quota = s3Fs.getStorageQuota()!!
            assertEquals(largeS3Payload.size.toLong() + 32L, quota.usedBytes)
            assertEquals(1_000_000L, quota.totalBytes)
            val monitorSnap = quotaMonitor.currentQuotasSnapshot().first { it.serviceId == RemoteServiceId.S3 }
            assertEquals(largeS3Payload.size.toLong() + 32L, monitorSnap.usedBytes)
            assertEquals(1_000_000L, monitorSnap.totalBytes)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
