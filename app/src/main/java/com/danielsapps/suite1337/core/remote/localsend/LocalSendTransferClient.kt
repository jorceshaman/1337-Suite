package com.danielsapps.suite1337.core.remote.localsend

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class OutgoingLocalSendPayload(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val openStream: () -> InputStream
)

sealed interface LocalSendUploadOutcome {
    data class Completed(val fileCount: Int) : LocalSendUploadOutcome
    data object PinRequired : LocalSendUploadOutcome
    data object Declined : LocalSendUploadOutcome
}

/**
 * Isolated OkHttp client implementing LocalSend v2.1 REST transfer with strict leaf-certificate
 * SHA-256 fingerprint pinning against discovery/info fingerprints and 64 KiB streaming uploads.
 */
class LocalSendTransferClient {
    private val plainClient = com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning.configureOkHttpTls(
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS),
        allowCleartext = true
    ).build()

    suspend fun queryPeerInfo(
        ipAddress: String,
        port: Int,
        preferHttps: Boolean = true
    ): LocalSendPeer = withContext(Dispatchers.IO) {
        val schemes = if (preferHttps) listOf("https", "http") else listOf("http", "https")
        var lastError: Throwable? = null
        for (scheme in schemes) {
            try {
                return@withContext queryPeerInfoWithScheme(ipAddress, port, scheme)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw (lastError ?: IOException("Could not reach LocalSend peer at $ipAddress:$port"))
    }

    private fun queryPeerInfoWithScheme(ipAddress: String, port: Int, scheme: String): LocalSendPeer {
        val hostFormatted = if (ipAddress.contains(':') && !ipAddress.startsWith('[')) "[$ipAddress]" else ipAddress
        val url = "$scheme://$hostFormatted:$port/api/localsend/v2/info"
        val capturedCertHex = AtomicReference<String?>(null)
        val client = if (scheme == "https") buildPinnedClient(expectedHex64 = null, captureRef = capturedCertHex) else plainClient
        try {
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Peer /info returned HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val dto = LocalSendInfoDto.fromJsonString(body)
                    ?: throw IOException("Peer returned invalid LocalSend /info JSON.")
                val certHex = capturedCertHex.get()
                if (scheme == "https") {
                    if (certHex == null || !LocalSendFingerprintFormatter.constantTimeEquals(certHex, dto.fingerprint)) {
                        throw SSLPeerUnverifiedException("Peer TLS certificate fingerprint does not match /info payload.")
                    }
                }
                return LocalSendPeer(
                    id = dto.fingerprint,
                    alias = dto.alias,
                    deviceModel = dto.deviceModel,
                    ipAddress = ipAddress,
                    port = port,
                    protocol = scheme,
                    fingerprint = dto.fingerprint,
                    verifiedTls = scheme == "https" && certHex != null
                )
            }
        } finally {
            if (client !== plainClient) disposeClient(client)
        }
    }

    suspend fun sendRegister(
        targetIp: String,
        targetPort: Int,
        protocol: String,
        localDto: LocalSendRegisterDto
    ): LocalSendInfoDto? = withContext(Dispatchers.IO) {
        val hostFormatted = if (targetIp.contains(':') && !targetIp.startsWith('[')) "[$targetIp]" else targetIp
        val url = "$protocol://$hostFormatted:$targetPort/api/localsend/v2/register"
        val client = if (protocol == "https") buildPinnedClient(expectedHex64 = null, captureRef = null) else plainClient
        try {
            val reqBody = object : RequestBody() {
                private val bytes = localDto.toJsonString().toByteArray(StandardCharsets.UTF_8)
                override fun contentType() = JSON_MEDIA_TYPE
                override fun contentLength() = bytes.size.toLong()
                override fun writeTo(sink: BufferedSink) {
                    sink.write(bytes)
                }
            }
            val req = Request.Builder().url(url).post(reqBody).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                LocalSendInfoDto.fromJsonString(resp.body?.string().orEmpty())
            }
        } finally {
            if (client !== plainClient) disposeClient(client)
        }
    }

    suspend fun sendFiles(
        peer: LocalSendPeer,
        localInfo: LocalSendRegisterDto,
        payloads: List<OutgoingLocalSendPayload>,
        pin: String? = null,
        onProgress: (fileName: String, percent: Int) -> Unit = { _, _ -> }
    ): LocalSendUploadOutcome = withContext(Dispatchers.IO) {
        if (payloads.isEmpty()) return@withContext LocalSendUploadOutcome.Completed(0)
        val expectedHex = LocalSendFingerprintFormatter.normalizeHex64(peer.fingerprint).takeIf { it.length == 64 }
        val client = if (peer.protocol == "https") buildPinnedClient(expectedHex64 = expectedHex, captureRef = null) else plainClient
        val hostFormatted = if (peer.ipAddress.contains(':') && !peer.ipAddress.startsWith('[')) "[${peer.ipAddress}]" else peer.ipAddress
        val baseUrl = "${peer.protocol}://$hostFormatted:${peer.port}"

        try {
            val filesMap = LinkedHashMap<String, LocalSendFileDto>()
            val payloadsById = LinkedHashMap<String, OutgoingLocalSendPayload>()
            payloads.forEach { p ->
                filesMap[p.id] = LocalSendFileDto(
                    id = p.id,
                    fileName = p.fileName,
                    size = p.sizeBytes.coerceAtLeast(0L),
                    fileType = p.mimeType.ifBlank { "application/octet-stream" }
                )
                payloadsById[p.id] = p
            }

            val prepareBodyBytes = LocalSendPrepareUploadRequest(
                info = localInfo,
                files = filesMap
            ).toJsonString().toByteArray(StandardCharsets.UTF_8)

            val pinQuery = pin?.takeIf { it.isNotBlank() }?.let {
                "?pin=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            val prepareReq = Request.Builder()
                .url("$baseUrl/api/localsend/v2/prepare-upload$pinQuery")
                .post(object : RequestBody() {
                    override fun contentType() = JSON_MEDIA_TYPE
                    override fun contentLength() = prepareBodyBytes.size.toLong()
                    override fun writeTo(sink: BufferedSink) {
                        sink.write(prepareBodyBytes)
                    }
                })
                .build()

            val sessionResp = client.newCall(prepareReq).execute().use { resp ->
                when (resp.code) {
                    401 -> return@withContext LocalSendUploadOutcome.PinRequired
                    403 -> return@withContext LocalSendUploadOutcome.Declined
                    !in 200..299 -> throw IOException("prepare-upload returned HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                LocalSendPrepareUploadResponse.fromJsonString(raw)
                    ?: throw IOException("Invalid prepare-upload response from peer.")
            }

            if (sessionResp.files.isEmpty()) {
                return@withContext LocalSendUploadOutcome.Completed(0)
            }

            var sentCount = 0
            for ((fileId, token) in sessionResp.files) {
                val payload = payloadsById[fileId] ?: continue
                val uploadUrl = buildString {
                    append(baseUrl)
                    append("/api/localsend/v2/upload?sessionId=")
                    append(URLEncoder.encode(sessionResp.sessionId, StandardCharsets.UTF_8.name()))
                    append("&fileId=")
                    append(URLEncoder.encode(fileId, StandardCharsets.UTF_8.name()))
                    append("&token=")
                    append(URLEncoder.encode(token, StandardCharsets.UTF_8.name()))
                }
                val streamingBody = object : RequestBody() {
                    override fun contentType() = payload.mimeType.ifBlank { "application/octet-stream" }.toMediaTypeOrNull()
                    override fun contentLength() = if (payload.sizeBytes >= 0L) payload.sizeBytes else -1L
                    override fun writeTo(sink: BufferedSink) {
                        val buf = ByteArray(LocalSendEmbeddedServer.IO_BUFFER_BYTES)
                        var written = 0L
                        var lastPct = -1
                        payload.openStream().use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                sink.write(buf, 0, n)
                                written += n.toLong()
                                val pct = if (payload.sizeBytes > 0L) {
                                    ((written * 100L) / payload.sizeBytes).toInt().coerceIn(0, 100)
                                } else {
                                    100
                                }
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(payload.fileName, pct)
                                }
                            }
                        }
                        if (lastPct < 100) onProgress(payload.fileName, 100)
                    }
                }
                val uploadReq = Request.Builder().url(uploadUrl).post(streamingBody).build()
                client.newCall(uploadReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("Upload of ${payload.fileName} failed (HTTP ${resp.code}).")
                    }
                }
                sentCount++
            }
            LocalSendUploadOutcome.Completed(sentCount)
        } finally {
            if (client !== plainClient) disposeClient(client)
        }
    }

    suspend fun cancelSession(peer: LocalSendPeer, sessionId: String) = withContext(Dispatchers.IO) {
        val hostFormatted = if (peer.ipAddress.contains(':') && !peer.ipAddress.startsWith('[')) "[${peer.ipAddress}]" else peer.ipAddress
        val expectedHex = LocalSendFingerprintFormatter.normalizeHex64(peer.fingerprint).takeIf { it.length == 64 }
        val client = if (peer.protocol == "https") buildPinnedClient(expectedHex64 = expectedHex, captureRef = null) else plainClient
        try {
            val url = "${peer.protocol}://$hostFormatted:${peer.port}/api/localsend/v2/cancel?sessionId=${
                URLEncoder.encode(sessionId, StandardCharsets.UTF_8.name())
            }"
            val emptyBody = object : RequestBody() {
                override fun contentType() = JSON_MEDIA_TYPE
                override fun contentLength() = 0L
                override fun writeTo(sink: BufferedSink) = Unit
            }
            val req = Request.Builder().url(url).post(emptyBody).build()
            runCatching { client.newCall(req).execute().close() }
        } finally {
            if (client !== plainClient) disposeClient(client)
        }
    }

    fun shutdown() {
        disposeClient(plainClient)
    }

    private fun buildPinnedClient(
        expectedHex64: String?,
        captureRef: AtomicReference<String?>?
    ): OkHttpClient {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw SSLPeerUnverifiedException("LocalSend peer presented no TLS certificate.")
                val actualHex = LocalSendFingerprintFormatter.computeCertHex64(leaf)
                captureRef?.set(actualHex)
                if (expectedHex64 != null && !LocalSendFingerprintFormatter.constantTimeEquals(expectedHex64, actualHex)) {
                    throw SSLPeerUnverifiedException("LocalSend peer TLS certificate fingerprint mismatch.")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(tm), SecureRandom())
        }
        return OkHttpClient.Builder()
            .connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS))
            .sslSocketFactory(sslContext.socketFactory, tm)
            .hostnameVerifier { _, session ->
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                    ?: return@hostnameVerifier false
                val actualHex = LocalSendFingerprintFormatter.computeCertHex64(leaf)
                captureRef?.set(actualHex)
                expectedHex64 == null || LocalSendFingerprintFormatter.constantTimeEquals(expectedHex64, actualHex)
            }
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private fun disposeClient(client: OkHttpClient) {
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()
    }
}
