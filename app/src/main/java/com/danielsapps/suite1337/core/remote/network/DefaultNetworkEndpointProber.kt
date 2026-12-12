package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.documents.OpdsUrlResolver
import com.danielsapps.suite1337.core.remote.immich.ImmichAuthHeaders
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinAuthHeaderBuilder
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeProtocol
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket



fun interface EndpointProber {
    suspend fun probe(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): TierProbeOutcome
}

class DefaultNetworkEndpointProber(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthTokenProvider: (suspend (RemoteServiceId) -> String?)? = null,
    private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
) : EndpointProber {

    val tcpProbeCount = AtomicInteger(0)

    fun resetProbeCountForTest() {
        tcpProbeCount.set(0)
    }

    override suspend fun probe(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): TierProbeOutcome = withContext(ioDispatcher) {
        val totalBudgetMs = if (tier == 1) {
            TwoTierEndpointResolver.TIER_1_CONNECT_TIMEOUT_MS.toLong()
        } else {
            TwoTierEndpointResolver.TIER_2_CONNECT_TIMEOUT_MS.toLong()
        }
        val effectiveConnectMs = connectTimeoutMs.coerceIn(150, totalBudgetMs.toInt())
        val effectiveReadMs = readTimeoutMs.coerceIn(150, totalBudgetMs.toInt())
        val activeCloser = AtomicReference<(() -> Unit)?>(null)
        val deadlineNs = System.nanoTime() + totalBudgetMs * 1_000_000L

        val timedResult = withTimeoutOrNull(totalBudgetMs) {
            val regHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion {
                activeCloser.getAndSet(null)?.invoke()
            }
            try {
                when (serviceId) {
                    RemoteServiceId.SMB -> probeSmbTcp(config, tier, baseUrl, effectiveConnectMs, effectiveReadMs, activeCloser)
                    RemoteServiceId.SFTP -> probeSftpBanner(config, tier, baseUrl, effectiveConnectMs, effectiveReadMs, activeCloser)
                    RemoteServiceId.FTPS -> probeFtpBanner(config, tier, baseUrl, effectiveConnectMs, effectiveReadMs, activeCloser)
                    RemoteServiceId.S3 -> S3StorageClient.probeEndpoint(config, tier, baseUrl, effectiveConnectMs, effectiveReadMs)
                    else -> probeHttpEndpoint(
                        serviceId = serviceId,
                        config = config,
                        tier = tier,
                        baseUrl = baseUrl,
                        connectTimeoutMs = effectiveConnectMs,
                        readTimeoutMs = effectiveReadMs,
                        deadlineNs = deadlineNs,
                        activeCloser = activeCloser
                    )
                }
            } finally {
                regHandle?.dispose()
            }
        }
        if (timedResult != null) {
            timedResult
        } else {
            activeCloser.getAndSet(null)?.invoke()
            TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = "Probe timed out after ${totalBudgetMs}ms"
            )
        }
    }

    private fun probeSftpBanner(
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        activeCloser: AtomicReference<(() -> Unit)?>
    ): TierProbeOutcome {
        val parsed = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(baseUrl)
        val host = parsed?.host?.let {
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.extractCleanHost(it)
        }?.takeIf { it.isNotBlank() }
            ?: return TierProbeOutcome(tier, baseUrl, false, null, message = "Invalid SFTP host")
        val port = parsed.port?.takeIf { it > 0 } ?: 22
        val startedNs = System.nanoTime()
        tcpProbeCount.incrementAndGet()
        val targetAddr = try {
            com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver.resolveInetAddressFast(host)
        } catch (t: Throwable) {
            return TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        }
        val socket = try {
            socketBinder.connectTcpSocket(
                targetAddress = targetAddr,
                port = port,
                connectTimeoutMs = connectTimeoutMs,
                tier = tier,
                activeCloser = activeCloser
            )
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = permErr.message ?: "Local network permission required",
                localNetPermissionDenied = true
            )
        } catch (t: Throwable) {
            return TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        }
        return try {
            socket.soTimeout = readTimeoutMs
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
            val banner = reader.readLine()?.trim().orEmpty()
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            if (banner.startsWith("SSH-")) {
                val kexSummary = com.danielsapps.suite1337.core.remote.protocols.SshjConfigFactory.describeConfiguredKex(
                    useLegacySshKex = config.useLegacySshKex
                )
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = true,
                    latencyMs = elapsedMs,
                    message = "$banner (${elapsedMs}ms)",
                    negotiatedSecuritySummary = "$banner • $kexSummary"
                )
            } else {
                TierProbeOutcome(tier, baseUrl, false, elapsedMs, message = "Unexpected SSH banner: ${banner.ifBlank { "empty" }}")
            }
        } catch (t: Throwable) {
            TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        } finally {
            activeCloser.set(null)
            runCatching { socket.close() }
        }
    }

    private fun probeFtpBanner(
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        activeCloser: AtomicReference<(() -> Unit)?>
    ): TierProbeOutcome {
        val parsed = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(baseUrl)
        val host = parsed?.host?.let {
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.extractCleanHost(it)
        }?.takeIf { it.isNotBlank() }
            ?: return TierProbeOutcome(tier, baseUrl, false, null, message = "Invalid FTP/FTPS host")
        val isImplicit = config.ftpsImplicitTls || (parsed.scheme.equals("ftps", ignoreCase = true) && parsed.port == 990)
        val port = parsed.port?.takeIf { it > 0 } ?: if (isImplicit) 990 else 21
        val startedNs = System.nanoTime()
        var sslSocket: SSLSocket? = null
        tcpProbeCount.incrementAndGet()
        val targetAddr = try {
            com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver.resolveInetAddressFast(host)
        } catch (t: Throwable) {
            return TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        }
        val rawSocket = try {
            socketBinder.connectTcpSocket(
                targetAddress = targetAddr,
                port = port,
                connectTimeoutMs = connectTimeoutMs,
                tier = tier,
                activeCloser = activeCloser
            )
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = permErr.message ?: "Local network permission required",
                localNetPermissionDenied = true
            )
        } catch (t: Throwable) {
            return TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        }
        activeCloser.set {
            runCatching { sslSocket?.close() }
            runCatching { rawSocket.close() }
        }
        return try {
            rawSocket.soTimeout = readTimeoutMs
            val activeSocket: Socket = if (isImplicit) {
                val factory = RemoteTlsPinning.buildSslSocketFactory(
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    allowUnverifiedSelfSigned = false,
                    useClassicalTlsFallback = config.useClassicalTlsFallback
                )
                val ss = factory.createSocket(rawSocket, host, port, true) as SSLSocket
                ss.soTimeout = readTimeoutMs
                ss.startHandshake()
                sslSocket = ss
                ss
            } else {
                rawSocket
            }
            val tlsSummary = RemoteTlsPinning.formatSessionSummary(sslSocket?.session)
            val reader = BufferedReader(InputStreamReader(activeSocket.getInputStream(), StandardCharsets.US_ASCII))
            val firstLine = reader.readLine()?.trim().orEmpty()
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            if (firstLine.startsWith("220")) {
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = true,
                    latencyMs = elapsedMs,
                    message = "FTP 220 ready (${elapsedMs}ms)",
                    negotiatedSecuritySummary = tlsSummary
                )
            } else {
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = false,
                    latencyMs = elapsedMs,
                    message = "Unexpected FTP banner: ${firstLine.ifBlank { "empty" }}",
                    negotiatedSecuritySummary = tlsSummary
                )
            }
        } catch (t: Throwable) {
            TierProbeOutcome(tier, baseUrl, false, null, message = t.message ?: t.javaClass.simpleName)
        } finally {
            activeCloser.set(null)
            runCatching { sslSocket?.close() }
            runCatching { rawSocket.close() }
        }
    }

    private fun probeSmbTcp(
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        activeCloser: AtomicReference<(() -> Unit)?>
    ): TierProbeOutcome {
        val parsed = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(baseUrl)
        val rawHost = parsed?.host?.let {
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.extractCleanHost(it)
        }?.takeIf { it.isNotBlank() }
            ?: return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = "Invalid SMB host"
            )
        val host = com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver.resolveConnectHost(
            host = rawHost,
            fallbackConfigs = listOf(config)
        )
        val port = parsed.port?.takeIf { it > 0 } ?: 445
        val startedNs = System.nanoTime()
        tcpProbeCount.incrementAndGet()
        val targetAddr = try {
            com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver.resolveInetAddressFast(host)
        } catch (t: Throwable) {
            return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = t.message ?: t.javaClass.simpleName
            )
        }
        val socket = try {
            socketBinder.connectTcpSocket(
                targetAddress = targetAddr,
                port = port,
                connectTimeoutMs = connectTimeoutMs,
                tier = tier,
                activeCloser = activeCloser
            )
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = permErr.message ?: "Local network permission required",
                localNetPermissionDenied = true
            )
        } catch (t: Throwable) {
            return TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = t.message ?: t.javaClass.simpleName
            )
        }
        return try {
            socket.soTimeout = readTimeoutMs
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = true,
                latencyMs = elapsedMs,
                message = "SMB TCP $port reachable (${elapsedMs}ms)"
            )
        } catch (t: Throwable) {
            TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = t.message ?: t.javaClass.simpleName
            )
        } finally {
            activeCloser.set(null)
            runCatching { socket.close() }
        }
    }

    private fun remainingMsWithinBudget(deadlineNs: Long): Int =
        ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()

    private suspend fun probeHttpEndpoint(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        tier: Int,
        baseUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        deadlineNs: Long,
        activeCloser: AtomicReference<(() -> Unit)?>
    ): TierProbeOutcome {
        val probeUrl = EndpointProbeRequestBuilder.buildProbeUrl(serviceId, config, baseUrl)
        val startedNs = System.nanoTime()
        var conn: HttpURLConnection? = null
        val tlsRecorderRef = AtomicReference<RemoteTlsPinning.SessionRecordingSslSocketFactory?>(null)
        fun openHop(
            targetUrl: String,
            method: String,
            effectiveConfig: RemoteServiceConfig,
            preferOnLinkWifiBypass: Boolean = false
        ): HttpURLConnection? {
            val remainingMs = remainingMsWithinBudget(deadlineNs)
            if (remainingMs <= 100) return null
            val hopConnect = minOf(connectTimeoutMs, remainingMs).coerceAtLeast(150)
            val hopRead = minOf(readTimeoutMs, remainingMs).coerceAtLeast(150)
            val opened = openConfiguredHttpConnection(
                serviceId = serviceId,
                config = effectiveConfig,
                tier = tier,
                probeUrl = targetUrl,
                method = method,
                connectTimeoutMs = hopConnect,
                readTimeoutMs = hopRead,
                preferOnLinkWifiBypass = preferOnLinkWifiBypass,
                onSslRecorder = { tlsRecorderRef.set(it) }
            )
            conn = opened
            activeCloser.set { runCatching { opened.disconnect() } }
            return opened
        }
        val resolvedToken = if (serviceId.isOAuthConsumerCloud) {
            runCatching { oauthTokenProvider?.invoke(serviceId) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: config.apiKeyOrToken.trim()
        } else {
            config.apiKeyOrToken.trim()
        }
        val effectiveConfig = if (resolvedToken != config.apiKeyOrToken.trim()) {
            config.copy(apiKeyOrToken = resolvedToken)
        } else {
            config
        }
        val method = when (serviceId) {
            RemoteServiceId.WEBDAV -> "OPTIONS"
            RemoteServiceId.DROPBOX -> "POST"
            else -> "GET"
        }
        return try {
            val initialConn = openHop(probeUrl, method, effectiveConfig)
                ?: return TierProbeOutcome(tier, baseUrl, false, null, message = "Probe budget exhausted")
            if (serviceId == RemoteServiceId.DROPBOX) {
                initialConn.doOutput = true
                initialConn.setRequestProperty("Content-Type", "application/json")
                val body = "null".toByteArray(StandardCharsets.UTF_8)
                initialConn.setFixedLengthStreamingMode(body.size)
                initialConn.outputStream.use { it.write(body) }
            }
            var statusCode = initialConn.responseCode
            if (serviceId == RemoteServiceId.WEBDAV && statusCode == 405) {
                runCatching { conn?.disconnect() }
                openHop(probeUrl, "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.IOPAINT &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                openHop(baseUrl.trimEnd('/'), "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.SNAPOTTER &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val cleanSnapBase = baseUrl.trimEnd('/')
                openHop("$cleanSnapBase/health", "GET", effectiveConfig)?.let { healthConn ->
                    statusCode = healthConn.responseCode
                    if (statusCode == 404) {
                        runCatching { conn?.disconnect() }
                        openHop(cleanSnapBase, "GET", effectiveConfig)?.let { statusCode = it.responseCode }
                    }
                }
            } else if (serviceId == RemoteServiceId.SELF_HOSTED_LLM &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val ollamaRoot = baseUrl.trimEnd('/').removeSuffix("/v1")
                openHop("$ollamaRoot/api/tags", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.NAVIDROME &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val navRoot = baseUrl.trimEnd('/').removeSuffix("/rest")
                openHop("$navRoot/ping", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.JELLYFIN &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val jfRoot = baseUrl.trimEnd('/').removeSuffix("/emby")
                val jfPath = if (effectiveConfig.apiKeyOrToken.isNotBlank()) "/emby/System/Info" else "/emby/System/Info/Public"
                openHop("$jfRoot$jfPath", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.AUDIOBOOKSHELF &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val absRoot = baseUrl.trimEnd('/').removeSuffix("/api")
                openHop("$absRoot/ping", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.FASTER_WHISPER &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val root = baseUrl.trimEnd('/').removeSuffix("/v1")
                openHop("$root/health", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.SD_WEBUI_FORGE &&
                config.probePathOverride.isBlank() &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                openHop("${baseUrl.trimEnd('/')}/sdapi/v1/sd-models", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.LISTENBRAINZ &&
                config.probePathOverride.isBlank() &&
                config.listenBrainzBackend.equals("MALOJA", ignoreCase = true) &&
                statusCode == 404
            ) {
                runCatching { conn?.disconnect() }
                val mljRoot = baseUrl.trimEnd('/').removeSuffix("/apis/mlj_1").removeSuffix("/apis/listenbrainz/1")
                openHop("$mljRoot/apis/mlj_1/serverinfo", "GET", effectiveConfig)?.let { statusCode = it.responseCode }
            } else if (serviceId == RemoteServiceId.OPDS &&
                config.probePathOverride.isBlank() &&
                config.remoteRootPath.isBlank() &&
                statusCode == 404
            ) {
                val opdsRoot = baseUrl.trimEnd('/')
                    .removeSuffix("/api/opds")
                    .removeSuffix("/opds/v1.2/catalog")
                    .removeSuffix("/opds")
                for (suffix in SmartEndpointNormalizer.OPDS_FALLBACK_PATHS) {
                    val candidate = "$opdsRoot$suffix"
                    if (candidate.equals(probeUrl, ignoreCase = true)) continue
                    runCatching { conn?.disconnect() }
                    val hop = openHop(candidate, "GET", effectiveConfig) ?: break
                    statusCode = hop.responseCode
                    if (statusCode != 404) break
                }
            }
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            val tlsSummary = if (conn is HttpsURLConnection) {
                tlsRecorderRef.get()?.describeNegotiatedTls()
                    ?: runCatching { (conn as? HttpsURLConnection)?.cipherSuite }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() && !it.equals("SSL_NULL_WITH_NULL_NULL", ignoreCase = true) }
                        ?.let { "TLS • $it" }
            } else {
                null
            }
            when {
                statusCode in 200..299 ||
                    statusCode == 207 ||
                    (serviceId in setOf(RemoteServiceId.IOPAINT, RemoteServiceId.SNAPOTTER) && statusCode in 300..399) -> {
                    TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = true,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "HTTP $statusCode (${elapsedMs}ms)",
                        negotiatedSecuritySummary = tlsSummary
                    )
                }
                statusCode == 401 || statusCode == 403 -> {
                    TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = false,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "HTTP $statusCode — Check saved credentials",
                        negotiatedSecuritySummary = tlsSummary
                    )
                }
                else -> {
                    TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = false,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "HTTP $statusCode",
                        negotiatedSecuritySummary = tlsSummary
                    )
                }
            }
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = permErr.message ?: "Local network permission required",
                localNetPermissionDenied = true
            )
        } catch (t: Throwable) {
            if (tier == 1 &&
                socketBinder.hasOnLinkWifiFallbackWhileVpnActive(baseUrl) &&
                remainingMsWithinBudget(deadlineNs) > 200
            ) {
                runCatching { conn?.disconnect() }
                runCatching {
                    val bypassConn = openHop(probeUrl, method, effectiveConfig, preferOnLinkWifiBypass = true)
                    val bypassCode = bypassConn?.responseCode ?: -1
                    if (bypassCode in 200..299 || bypassCode == 207) {
                        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                        return TierProbeOutcome(
                            tier = tier,
                            targetUrl = baseUrl,
                            reachable = true,
                            latencyMs = elapsedMs,
                            statusCode = bypassCode,
                            message = "HTTP $bypassCode (${elapsedMs}ms)"
                        )
                    }
                }
            }
            TierProbeOutcome(
                tier = tier,
                targetUrl = baseUrl,
                reachable = false,
                latencyMs = null,
                message = t.message ?: t.javaClass.simpleName
            )
        } finally {
            activeCloser.set(null)
            runCatching { conn?.disconnect() }
        }
    }

    private fun openConfiguredHttpConnection(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        tier: Int,
        probeUrl: String,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        preferOnLinkWifiBypass: Boolean = false,
        onSslRecorder: ((RemoteTlsPinning.SessionRecordingSslSocketFactory) -> Unit)? = null
    ): HttpURLConnection {
        return socketBinder.openHttpConnection(
            url = URL(probeUrl),
            tier = tier,
            preferOnLinkWifiBypass = preferOnLinkWifiBypass
        ).apply {
            if (this is HttpsURLConnection) {
                val baseFactory = RemoteTlsPinning.buildSslSocketFactory(
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    useClassicalTlsFallback = config.useClassicalTlsFallback
                )
                if (onSslRecorder != null) {
                    val rec = RemoteTlsPinning.SessionRecordingSslSocketFactory(baseFactory)
                    sslSocketFactory = rec
                    onSslRecorder(rec)
                } else if (config.pinnedHostFingerprint.isNotBlank() || config.useClassicalTlsFallback) {
                    sslSocketFactory = baseFactory
                }
                RemoteTlsPinning.buildHostnameVerifier(config.pinnedHostFingerprint)?.let {
                    hostnameVerifier = it
                }
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty(
                "User-Agent",
                if (serviceId == RemoteServiceId.NAVIDROME) {
                    NavidromeProtocol.DEFAULT_USER_AGENT
                } else {
                    "Suite1337-TwoTierProbe/1.0"
                }
            )
            EndpointProbeRequestBuilder.attachAuthHeaders(serviceId, config, this)
        }
    }

}
