package com.danielsapps.suite1337.core.music.stats

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.data.local.ListenBrainzPendingScrobbleEntity
import com.danielsapps.suite1337.data.local.PlaybackSessionLogDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/**
 * Opt-in ListenBrainz / Maloja scrobbler with offline Room queueing and `429`
 * `X-RateLimit-Reset-In` pacing. Completely dormant unless configured & enabled in
 * [ServerConfigRepository].
 */
class ListenBrainzScrobbleManager(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val sessionLogDao: PlaybackSessionLogDao,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val flushMutex = Mutex()
    private val _rateLimitUntilMs = MutableStateFlow(0L)
    val rateLimitUntilMs: StateFlow<Long> = _rateLimitUntilMs.asStateFlow()

    fun observePendingCount() = sessionLogDao.observePendingScrobbleCount()

    fun remainingRateLimitSeconds(nowMs: Long = clockMs()): Long =
        ((_rateLimitUntilMs.value - nowMs) / 1000L).coerceAtLeast(0L)

    suspend fun validateToken(configOverride: RemoteServiceConfig? = null): String? =
        withContext(Dispatchers.IO) {
            val config = configOverride ?: configRepository.getConfig(RemoteServiceId.LISTENBRAINZ)
            val baseUrl = resolveBaseUrl(config) ?: throw IOException("Server address is blank.")
            val isMaloja = config.listenBrainzBackend.equals(BACKEND_MALOJA, ignoreCase = true)
            val url = if (isMaloja) {
                val root = baseUrl.trimEnd('/').removeSuffix("/apis/mlj_1").removeSuffix("/apis/listenbrainz/1")
                "$root/apis/listenbrainz/1/validate-token"
            } else {
                "${baseUrl.trimEnd('/').removeSuffix("/1")}/1/validate-token"
            }
            val resp = executeHttp(
                url = url,
                method = "GET",
                token = config.apiKeyOrToken,
                bodyJson = null,
                pinnedFingerprint = config.pinnedHostFingerprint,
useClassicalTlsFallback = config.useClassicalTlsFallback
            )
            if (resp.statusCode == 401 || resp.statusCode == 403) {
                throw ListenBrainzAuthException(resp.statusCode)
            }
            if (resp.statusCode !in 200..299) {
                throw IOException("HTTP ${resp.statusCode}")
            }
            ListenBrainzPayloadCodec.parseValidateTokenUsername(resp.body)
        }

    suspend fun submitPlayingNow(track: ListenSubmissionTrack) = withContext(Dispatchers.IO) {
        if (!ListenBrainzPayloadCodec.isEligibleForScrobbling(track)) return@withContext
        val config = configRepository.getConfig(RemoteServiceId.LISTENBRAINZ)
        if (!config.isEnabled || !config.hasSavedCredentials) return@withContext
        if (remainingRateLimitSeconds() > 0L) return@withContext
        val baseUrl = resolveBaseUrl(config) ?: return@withContext
        runCatching {
            val json = ListenBrainzPayloadCodec.buildPlayingNowJson(track)
            val resp = executeSubmit(baseUrl, config, json)
            applyRateLimitIfNeeded(resp)
        }
    }

    suspend fun recordAndSubmitListen(
        track: ListenSubmissionTrack,
        listenedAtMs: Long = clockMs()
    ): Boolean = withContext(Dispatchers.IO) {
        if (!ListenBrainzPayloadCodec.isEligibleForScrobbling(track)) return@withContext false
        val config = configRepository.getConfig(RemoteServiceId.LISTENBRAINZ)
        if (!config.isEnabled || !config.hasSavedCredentials) return@withContext false

        val listenedAtSec = (listenedAtMs / 1000L).coerceAtLeast(1L)
        if (remainingRateLimitSeconds() > 0L) {
            enqueuePending(track, listenedAtSec)
            return@withContext false
        }

        val baseUrl = resolveBaseUrl(config)
        if (baseUrl == null) {
            enqueuePending(track, listenedAtSec)
            return@withContext false
        }

        val sent = runCatching {
            val json = ListenBrainzPayloadCodec.buildSingleJson(track, listenedAtSec)
            val resp = executeSubmit(baseUrl, config, json)
            applyRateLimitIfNeeded(resp)
            when {
                resp.statusCode in 200..299 -> true
                resp.statusCode == 429 -> {
                    val waitSec = resp.rateLimit.resetInSeconds.coerceAtLeast(15L)
                    _rateLimitUntilMs.value = clockMs() + waitSec * 1_000L
                    false
                }
                resp.statusCode == 401 || resp.statusCode == 403 -> false
                else -> false
            }
        }.getOrDefault(false)

        if (!sent) {
            enqueuePending(track, listenedAtSec)
        }
        sent
    }

    suspend fun flushPendingQueue(): Int = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            val config = configRepository.getConfig(RemoteServiceId.LISTENBRAINZ)
            if (!config.isEnabled || !config.hasSavedCredentials) return@withContext 0
            if (remainingRateLimitSeconds() > 0L) return@withContext 0
            val baseUrl = resolveBaseUrl(config) ?: return@withContext 0

            val pending = sessionLogDao.getPendingScrobblesOrdered(ListenBrainzPayloadCodec.MAX_IMPORT_BATCH_SIZE)
            if (pending.isEmpty()) return@withContext 0

            return@withContext transferPolicy.withTransferPermit(
                serviceId = RemoteServiceId.LISTENBRAINZ,
                direction = TransferDirection.DOWNLOAD,
                sessionKey = RemoteServiceId.LISTENBRAINZ.id
            ) {
                try {
                    val json = ListenBrainzPayloadCodec.buildImportBatchJson(pending)
                    val resp = executeSubmit(baseUrl, config, json)
                    applyRateLimitIfNeeded(resp)
                    when {
                        resp.statusCode in 200..299 -> {
                            sessionLogDao.deletePendingScrobblesByIdsChunked(pending.map { it.id })
                            pending.size
                        }
                        resp.statusCode == 429 -> {
                            val waitSec = resp.rateLimit.resetInSeconds.coerceAtLeast(15L)
                            _rateLimitUntilMs.value = clockMs() + waitSec * 1_000L
                            0
                        }
                        resp.statusCode in 400..499 && resp.statusCode != 401 && resp.statusCode != 403 -> {
                            // Try Maloja native single-listen fallback if configured for Maloja
                            if (config.listenBrainzBackend.equals(BACKEND_MALOJA, ignoreCase = true)) {
                                flushViaMalojaFallback(baseUrl, config, pending)
                            } else {
                                sessionLogDao.incrementScrobbleAttemptsChunked(pending.map { it.id })
                                0
                            }
                        }
                        else -> {
                            sessionLogDao.incrementScrobbleAttemptsChunked(pending.map { it.id })
                            0
                        }
                    }
                } catch (_: Throwable) {
                    sessionLogDao.incrementScrobbleAttemptsChunked(pending.map { it.id })
                    0
                }
            }
        }
    }

    private suspend fun flushViaMalojaFallback(
        baseUrl: String,
        config: RemoteServiceConfig,
        pending: List<ListenBrainzPendingScrobbleEntity>
    ): Int {
        val root = baseUrl.trimEnd('/').removeSuffix("/apis/mlj_1").removeSuffix("/apis/listenbrainz/1")
        val deletedIds = mutableListOf<Long>()
        for (row in pending) {
            val payload = ListenBrainzPayloadCodec.buildMalojaNewListenJson(
                trackTitle = row.trackTitle,
                artistName = row.artistName,
                releaseName = row.releaseName,
                durationMs = row.durationMs,
                listenedAtSec = row.listenedAtSec,
                token = config.apiKeyOrToken
            )
            val resp = runCatching {
                executeHttp(
                    url = "$root/apis/mlj_1/newlisten",
                    method = "POST",
                    token = "",
                    bodyJson = payload,
                    pinnedFingerprint = config.pinnedHostFingerprint,
useClassicalTlsFallback = config.useClassicalTlsFallback
                )
            }.getOrNull() ?: break
            if (resp.statusCode in 200..299) {
                deletedIds += row.id
            } else {
                break
            }
        }
        if (deletedIds.isNotEmpty()) {
            sessionLogDao.deletePendingScrobblesByIdsChunked(deletedIds)
        }
        return deletedIds.size
    }

    private suspend fun enqueuePending(track: ListenSubmissionTrack, listenedAtSec: Long) {
        sessionLogDao.insertPendingScrobble(
            ListenBrainzPendingScrobbleEntity(
                listenedAtSec = listenedAtSec,
                trackTitle = track.trackTitle.trim(),
                artistName = track.artistName.trim().ifBlank { ListenBrainzPayloadCodec.UNKNOWN_ARTIST },
                releaseName = track.releaseName.trim(),
                durationMs = track.durationMs.coerceAtLeast(0L),
                trackNumber = track.trackNumber.coerceAtLeast(0),
                originSource = track.originSource,
                createdAtMs = clockMs()
            )
        )
    }

    private fun applyRateLimitIfNeeded(resp: RawHttpResp) {
        if (resp.statusCode == 429 || (resp.rateLimit.remaining == 0 && resp.rateLimit.resetInSeconds > 0L)) {
            val waitSec = resp.rateLimit.resetInSeconds.coerceAtLeast(1L)
            _rateLimitUntilMs.value = maxOf(_rateLimitUntilMs.value, clockMs() + waitSec * 1_000L)
        }
    }

    private fun executeSubmit(baseUrl: String, config: RemoteServiceConfig, jsonBody: String): RawHttpResp {
        val clean = baseUrl.trimEnd('/')
        val submitUrl = if (config.listenBrainzBackend.equals(BACKEND_MALOJA, ignoreCase = true)) {
            val root = clean.removeSuffix("/apis/mlj_1").removeSuffix("/apis/listenbrainz/1")
            "$root/apis/listenbrainz/1/submit-listens"
        } else {
            "${clean.removeSuffix("/1")}/1/submit-listens"
        }
        return executeHttp(
            url = submitUrl,
            method = "POST",
            token = config.apiKeyOrToken,
            bodyJson = jsonBody,
            pinnedFingerprint = config.pinnedHostFingerprint,
useClassicalTlsFallback = config.useClassicalTlsFallback
        )
    }

    private suspend fun resolveBaseUrl(config: RemoteServiceConfig): String? {
        val snap = endpointResolver.getSnapshot(RemoteServiceId.LISTENBRAINZ)
        if (snap.state.isReachable && !snap.activeBaseUrl.isNullOrBlank()) {
            return snap.activeBaseUrl
        }
        return config.tier1LocalUrl.trim().takeIf { it.isNotBlank() }
            ?: config.effectiveTier2Url.trim().takeIf { it.isNotBlank() }
    }

    private data class RawHttpResp(
        val statusCode: Int,
        val body: String,
        val rateLimit: ListenRateLimitInfo
    )

    private fun executeHttp(
        url: String,
        method: String,
        token: String,
        bodyJson: String?,
        pinnedFingerprint: String,
        useClassicalTlsFallback: Boolean = false
    ): RawHttpResp {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = pinnedFingerprint,
                    useClassicalTlsFallback = useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Token ${token.trim()}")
            }
            if (bodyJson != null) {
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
        }
        return try {
            if (bodyJson != null) {
                val bytes = bodyJson.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            RawHttpResp(
                statusCode = code,
                body = SensitiveErrorSanitizer.sanitizeMessage(body).orEmpty(),
                rateLimit = ListenBrainzPayloadCodec.parseRateLimitHeaders(conn.headerFields)
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    companion object {
        const val BACKEND_LISTENBRAINZ = "LISTENBRAINZ"
        const val BACKEND_MALOJA = "MALOJA"
    }
}
