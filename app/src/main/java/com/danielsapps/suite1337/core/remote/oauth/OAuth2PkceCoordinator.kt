package com.danielsapps.suite1337.core.remote.oauth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class OAuthAuthorizationLaunch(
    val serviceId: RemoteServiceId,
    val authorizationUrl: String,
    val redirectUri: String,
    val state: String,
    val codeChallenge: String
)

sealed interface OAuthUiFlowState {
    data object Idle : OAuthUiFlowState
    data class AwaitingBrowserRedirect(
        val serviceId: RemoteServiceId,
        val authorizationUrl: String,
        val startedAtMs: Long
    ) : OAuthUiFlowState

    data class ExchangingCode(val serviceId: RemoteServiceId) : OAuthUiFlowState
    data class Authorized(
        val serviceId: RemoteServiceId,
        val message: String,
        val uiText: UiText? = null
    ) : OAuthUiFlowState

    data class Failed(
        val serviceId: RemoteServiceId?,
        val errorMessage: String,
        val uiText: UiText? = null
    ) : OAuthUiFlowState
}

/**
 * Zero-bloat pure-Kotlin OAuth 2.0 Authorization Code + PKCE (`S256`) coordinator.
 *
 * - Launches system browser / Custom Tabs via standard `Intent.ACTION_VIEW` without `androidx.browser`,
 *   AppAuth, or Google Play Services dependencies.
 * - Handles `${applicationId}://oauth2redirect` callbacks with CSRF `state` verification and
 *   PKCE `code_verifier` token exchange.
 * - Persists encrypted tokens inside [ServerConfigRepository] (Android Keystore AES-256-GCM).
 * - Deduplicates concurrent token refreshes via per-service single-flight [Deferred] barriers.
 */
class OAuth2PkceCoordinator(
    private val serverConfigRepository: ServerConfigRepository,
    val applicationId: String = OAuthProviderSpec.DEFAULT_APPLICATION_ID,
    private val specResolver: (RemoteServiceId, RemoteServiceConfig) -> OAuthProviderSpec = OAuthProviderSpec::forService,
    private val onTokensUpdated: (suspend (RemoteServiceId) -> Unit)? = null,
    private val onDisconnected: (suspend (RemoteServiceId) -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class PendingPkceSession(
        val serviceId: RemoteServiceId,
        val state: String,
        val codeVerifier: String,
        val redirectUri: String,
        val clientId: String,
        val clientSecret: String,
        val spec: OAuthProviderSpec,
        val createdAtMs: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val pendingSessions = ConcurrentHashMap<String, PendingPkceSession>()
    private val refreshDispatchMutex = Mutex()
    private val inFlightRefreshes = ConcurrentHashMap<RemoteServiceId, Deferred<RefreshExecutionResult>>()

    private val _flowState = MutableStateFlow<OAuthUiFlowState>(OAuthUiFlowState.Idle)
    val flowState: StateFlow<OAuthUiFlowState> = _flowState.asStateFlow()

    val redirectUri: String
        get() = OAuthProviderSpec.buildRedirectUri(applicationId)

    fun resetFlowState() {
        _flowState.value = OAuthUiFlowState.Idle
    }

    suspend fun prepareAuthorizationRequest(
        serviceId: RemoteServiceId,
        clientId: String,
        clientSecret: String = "",
        tenantId: String = "common",
        customScopes: String = ""
    ): OAuthAuthorizationLaunch {
        require(serviceId.isOAuthConsumerCloud) {
            "${serviceId.displayName} does not support OAuth2 PKCE."
        }
        val cleanClientId = clientId.trim()
        require(cleanClientId.isNotEmpty()) {
            "OAuth Client ID is required for ${serviceId.displayName}."
        }
        val cleanSecret = clientSecret.trim()
        val cleanTenant = tenantId.trim().ifBlank { "common" }
        val cleanScopes = customScopes.trim()

        val updatedConfig = serverConfigRepository.updateConfig(serviceId) { existing ->
            existing.copy(
                oauthClientId = cleanClientId,
                oauthClientSecret = cleanSecret,
                oauthTenantId = cleanTenant,
                oauthScopes = cleanScopes
            )
        }

        val spec = specResolver(serviceId, updatedConfig)
        val effectiveScopes = cleanScopes.ifBlank { spec.defaultScopes }
        val codeVerifier = PkceGenerator.generateCodeVerifier()
        val codeChallenge = PkceGenerator.computeCodeChallengeS256(codeVerifier)
        val state = PkceGenerator.generateStateNonce()
        val now = clockMs()

        purgeExpiredPendingSessions(now)
        pendingSessions[state] = PendingPkceSession(
            serviceId = serviceId,
            state = state,
            codeVerifier = codeVerifier,
            redirectUri = redirectUri,
            clientId = cleanClientId,
            clientSecret = cleanSecret,
            spec = spec,
            createdAtMs = now
        )

        val queryParams = linkedMapOf(
            "response_type" to "code",
            "client_id" to cleanClientId,
            "redirect_uri" to redirectUri,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "state" to state
        )
        if (effectiveScopes.isNotBlank()) {
            queryParams["scope"] = effectiveScopes
        }
        spec.extraAuthParams.forEach { (k, v) ->
            if (v.isNotBlank()) {
                queryParams[k] = v
            }
        }

        val sep = if ('?' in spec.authorizationEndpoint) '&' else '?'
        val authUrl = buildString {
            append(spec.authorizationEndpoint)
            append(sep)
            append(encodeFormParams(queryParams))
        }

        _flowState.value = OAuthUiFlowState.AwaitingBrowserRedirect(
            serviceId = serviceId,
            authorizationUrl = authUrl,
            startedAtMs = now
        )

        return OAuthAuthorizationLaunch(
            serviceId = serviceId,
            authorizationUrl = authUrl,
            redirectUri = redirectUri,
            state = state,
            codeChallenge = codeChallenge
        )
    }

    fun launchBrowserFlow(context: Context, authorizationUrl: String): Result<Unit> = runCatching {
        val parsed = Uri.parse(authorizationUrl)
        val customTabIntent = Intent(Intent.ACTION_VIEW, parsed).apply {
            val extras = Bundle().apply {
                putBinder("android.support.customtabs.extra.SESSION", null)
            }
            putExtras(extras)
            putExtra("android.support.customtabs.extra.SHARE_STATE", 2)
            addCategory(Intent.CATEGORY_BROWSABLE)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        try {
            context.startActivity(customTabIntent)
        } catch (_: Throwable) {
            val fallbackIntent = Intent(Intent.ACTION_VIEW, parsed).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(fallbackIntent)
        }
    }

    fun onRedirectUriReceivedAsync(rawRedirectUri: String) {
        scope.launch {
            handleRedirectUri(rawRedirectUri)
        }
    }

    suspend fun handleRedirectUri(rawRedirectUri: String): Result<RemoteServiceConfig> {
        val params = parseQueryParamsFromUri(rawRedirectUri)
        val state = params["state"].orEmpty()
        val session = if (state.isNotBlank()) pendingSessions.remove(state) else null
        if (session == null) {
            val msg = "OAuth redirect rejected: missing or expired PKCE state."
            _flowState.value = OAuthUiFlowState.Failed(
                null,
                msg,
                UiText.StringResource(R.string.cloud_vm_oauth_expired_state)
            )
            return Result.failure(IllegalStateException(msg))
        }

        if (clockMs() - session.createdAtMs > PENDING_SESSION_TTL_MS) {
            val msg = "OAuth login session expired. Please try connecting again."
            _flowState.value = OAuthUiFlowState.Failed(
                session.serviceId,
                msg,
                UiText.StringResource(R.string.cloud_vm_oauth_expired_session)
            )
            return Result.failure(IllegalStateException(msg))
        }

        val oauthError = params["error"]?.takeIf { it.isNotBlank() }
        if (oauthError != null) {
            val desc = params["error_description"]?.takeIf { it.isNotBlank() }
            val msg = if (desc != null) "$oauthError: $desc" else oauthError
            _flowState.value = OAuthUiFlowState.Failed(
                session.serviceId,
                msg,
                UiText.StringResource(R.string.error_oauth_reauth_required)
            )
            return Result.failure(IOException(msg))
        }

        val code = params["code"]?.takeIf { it.isNotBlank() }
        if (code == null) {
            val msg = "OAuth redirect did not include an authorization code."
            _flowState.value = OAuthUiFlowState.Failed(
                session.serviceId,
                msg,
                UiText.StringResource(R.string.cloud_vm_oauth_no_code)
            )
            return Result.failure(IOException(msg))
        }

        _flowState.value = OAuthUiFlowState.ExchangingCode(session.serviceId)
        return try {
            val form = linkedMapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "client_id" to session.clientId,
                "redirect_uri" to session.redirectUri,
                "code_verifier" to session.codeVerifier
            )
            if (session.clientSecret.isNotBlank() && session.spec.supportsClientSecret) {
                form["client_secret"] = session.clientSecret
            }
            val tokenResponse = executeTokenPost(session.spec.tokenEndpoint, form)
            val expiresAtMs = computeExpiresAtMs(tokenResponse.expiresInSeconds)
            val saved = serverConfigRepository.saveOAuthTokens(
                serviceId = session.serviceId,
                accessToken = tokenResponse.accessToken,
                refreshToken = tokenResponse.refreshToken,
                expiresAtMs = expiresAtMs,
                scopes = tokenResponse.scope
            )
            _flowState.value = OAuthUiFlowState.Authorized(
                serviceId = session.serviceId,
                message = "${session.serviceId.displayName} connected via OAuth2 PKCE.",
                uiText = UiText.StringResource(R.string.cloud_vm_oauth_connected, session.serviceId.displayName)
            )
            runCatching { onTokensUpdated?.invoke(session.serviceId) }
            Result.success(saved)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                // Never leave the UI stuck on "exchanging code" when the caller is cancelled.
                _flowState.value = OAuthUiFlowState.Idle
                throw t
            }
            val msg = t.message ?: "OAuth token exchange failed."
            _flowState.value = OAuthUiFlowState.Failed(
                session.serviceId,
                msg,
                UserFriendlyErrorMapper.map(t)
            )
            Result.failure(t)
        }
    }

    /**
     * Returns a valid access token for [serviceId], performing single-flight refresh if expired,
     * near-expiry (`< 60s`), or [forceRefresh] is true.
     */
    suspend fun getValidAccessToken(
        serviceId: RemoteServiceId,
        forceRefresh: Boolean = false,
        rejectedAccessToken: String? = null
    ): String {
        val cfg = serverConfigRepository.getConfig(serviceId)
        val now = clockMs()
        val hasUsableAccessToken = cfg.apiKeyOrToken.isNotBlank() &&
            (cfg.accessTokenExpiresAtMs <= 0L || now + REFRESH_LEEWAY_MS < cfg.accessTokenExpiresAtMs)

        if (forceRefresh && rejectedAccessToken != null &&
            cfg.apiKeyOrToken.isNotBlank() &&
            cfg.apiKeyOrToken != rejectedAccessToken
        ) {
            return cfg.apiKeyOrToken
        }

        if (!forceRefresh && hasUsableAccessToken) {
            return cfg.apiKeyOrToken
        }

        if (cfg.refreshToken.isBlank() || cfg.oauthClientId.isBlank()) {
            if (!forceRefresh && cfg.apiKeyOrToken.isNotBlank()) {
                return cfg.apiKeyOrToken
            }
            throw IOException("${serviceId.displayName} OAuth token expired or missing refresh credentials.")
        }

        var isLeader = false
        val deferred = refreshDispatchMutex.withLock {
            val existing = inFlightRefreshes[serviceId]
            if (existing != null && existing.isActive) {
                existing
            } else {
                isLeader = true
                val created = scope.async {
                    executeRefreshTokenHttp(serviceId, forceRefresh, rejectedAccessToken)
                }
                inFlightRefreshes[serviceId] = created
                created.invokeOnCompletion {
                    inFlightRefreshes.remove(serviceId, created)
                }
                created
            }
        }
        val result = deferred.await()
        inFlightRefreshes.remove(serviceId, deferred)
        if (isLeader && result.didRefresh) {
            runCatching { onTokensUpdated?.invoke(serviceId) }
        }
        return result.accessToken
    }

    suspend fun disconnectAndRevoke(
        serviceId: RemoteServiceId,
        clearClientCredentials: Boolean = false
    ): Result<Boolean> = runCatching {
        val cfg = serverConfigRepository.getConfig(serviceId)
        var remoteRevoked = false
        if (serviceId.isOAuthConsumerCloud) {
            val spec = runCatching { specResolver(serviceId, cfg) }.getOrNull()
            val revokeUrl = spec?.revocationEndpoint
            val tokenToRevoke = cfg.refreshToken.ifBlank { cfg.apiKeyOrToken }
            if (!revokeUrl.isNullOrBlank() && tokenToRevoke.isNotBlank()) {
                remoteRevoked = runCatching {
                    withContext(ioDispatcher) {
                        when (serviceId) {
                            RemoteServiceId.DROPBOX -> {
                                val access = cfg.apiKeyOrToken.ifBlank { tokenToRevoke }
                                postRaw(
                                    url = revokeUrl,
                                    contentType = "application/json",
                                    bodyBytes = "null".toByteArray(StandardCharsets.UTF_8),
                                    headers = mapOf("Authorization" to "Bearer $access")
                                ) in 200..299
                            }
                            RemoteServiceId.BOX -> {
                                val form = linkedMapOf(
                                    "client_id" to cfg.oauthClientId,
                                    "token" to tokenToRevoke
                                )
                                if (cfg.oauthClientSecret.isNotBlank()) {
                                    form["client_secret"] = cfg.oauthClientSecret
                                }
                                postRaw(
                                    url = revokeUrl,
                                    contentType = "application/x-www-form-urlencoded",
                                    bodyBytes = encodeFormParams(form).toByteArray(StandardCharsets.UTF_8)
                                ) in 200..299
                            }
                            else -> {
                                val form = mapOf("token" to tokenToRevoke)
                                postRaw(
                                    url = revokeUrl,
                                    contentType = "application/x-www-form-urlencoded",
                                    bodyBytes = encodeFormParams(form).toByteArray(StandardCharsets.UTF_8)
                                ) in 200..299
                            }
                        }
                    }
                }.getOrDefault(false)
            }
        }

        serverConfigRepository.disconnectOAuthTokens(
            serviceId = serviceId,
            clearClientCredentials = clearClientCredentials
        )
        pendingSessions.entries.removeIf { it.value.serviceId == serviceId }
        _flowState.value = OAuthUiFlowState.Idle
        runCatching { onDisconnected?.invoke(serviceId) }
        remoteRevoked
    }

    private data class RefreshExecutionResult(
        val accessToken: String,
        val didRefresh: Boolean
    )

    private suspend fun executeRefreshTokenHttp(
        serviceId: RemoteServiceId,
        forceRefresh: Boolean,
        rejectedAccessToken: String? = null
    ): RefreshExecutionResult {
        val cfg = serverConfigRepository.getConfig(serviceId)
        val now = clockMs()
        if (forceRefresh && rejectedAccessToken != null &&
            cfg.apiKeyOrToken.isNotBlank() &&
            cfg.apiKeyOrToken != rejectedAccessToken
        ) {
            return RefreshExecutionResult(cfg.apiKeyOrToken, didRefresh = false)
        }
        if (!forceRefresh &&
            cfg.apiKeyOrToken.isNotBlank() &&
            (cfg.accessTokenExpiresAtMs <= 0L || now + REFRESH_LEEWAY_MS < cfg.accessTokenExpiresAtMs)
        ) {
            return RefreshExecutionResult(cfg.apiKeyOrToken, didRefresh = false)
        }
        if (cfg.refreshToken.isBlank() || cfg.oauthClientId.isBlank()) {
            throw IOException("${serviceId.displayName} missing refresh token or OAuth Client ID.")
        }

        val spec = specResolver(serviceId, cfg)
        val form = linkedMapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to cfg.refreshToken,
            "client_id" to cfg.oauthClientId
        )
        if (cfg.oauthClientSecret.isNotBlank() && spec.supportsClientSecret) {
            form["client_secret"] = cfg.oauthClientSecret
        }

        val response = withContext(ioDispatcher) {
            executeTokenPost(spec.tokenEndpoint, form)
        }
        val expiresAtMs = computeExpiresAtMs(response.expiresInSeconds)
        serverConfigRepository.saveOAuthTokens(
            serviceId = serviceId,
            accessToken = response.accessToken,
            refreshToken = response.refreshToken,
            expiresAtMs = expiresAtMs,
            scopes = response.scope,
            enableService = false
        )
        return RefreshExecutionResult(response.accessToken, didRefresh = true)
    }

    private data class TokenEndpointResponse(
        val accessToken: String,
        val refreshToken: String?,
        val expiresInSeconds: Long?,
        val scope: String?
    )

    private fun executeTokenPost(
        tokenUrl: String,
        formParams: Map<String, String>
    ): TokenEndpointResponse {
        val bodyBytes = encodeFormParams(formParams).toByteArray(StandardCharsets.UTF_8)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(tokenUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val raw = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = ImmichJson.parseObjectOrNull(raw)
            if (code !in 200..299 || json == null) {
                val err = json?.nonBlankString("error_description")
                    ?: json?.nonBlankString("error")
                    ?: raw.take(240)
                val safeErr = SensitiveErrorSanitizer.sanitizeMessage(err).orEmpty()
                throw IOException("OAuth token endpoint failed (HTTP $code): $safeErr")
            }
            val accessToken = json.nonBlankString("access_token")
                ?: throw IOException("OAuth token response missing access_token.")
            TokenEndpointResponse(
                accessToken = accessToken,
                refreshToken = json.nonBlankString("refresh_token"),
                expiresInSeconds = json.long("expires_in"),
                scope = json.nonBlankString("scope")
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun postRaw(
        url: String,
        contentType: String,
        bodyBytes: ByteArray,
        headers: Map<String, String> = emptyMap()
    ): Int {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", contentType)
                setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            conn.responseCode
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun computeExpiresAtMs(expiresInSeconds: Long?): Long {
        if (expiresInSeconds == null || expiresInSeconds <= 0L) return 0L
        return clockMs() + (expiresInSeconds * 1_000L)
    }

    private fun purgeExpiredPendingSessions(nowMs: Long) {
        pendingSessions.entries.removeIf { nowMs - it.value.createdAtMs > PENDING_SESSION_TTL_MS }
    }

    companion object {
        private const val REFRESH_LEEWAY_MS = 60_000L
        private const val PENDING_SESSION_TTL_MS = 15L * 60L * 1_000L
        private const val USER_AGENT = "Suite1337-OAuthPKCE/1.0"

        internal fun encodeFormParams(params: Map<String, String>): String =
            params.entries.joinToString("&") { (k, v) ->
                "${percentEncode(k)}=${percentEncode(v)}"
            }

        internal fun parseQueryParamsFromUri(rawUri: String): Map<String, String> {
            val uri = runCatching { URI(rawUri.trim()) }.getOrNull()
            val rawQuery = uri?.rawQuery
                ?: rawUri.substringAfter('?', "").substringBefore('#').takeIf { it.isNotBlank() }
                ?: return emptyMap()
            val map = LinkedHashMap<String, String>()
            rawQuery.split('&').forEach { pair ->
                if (pair.isBlank()) return@forEach
                val eq = pair.indexOf('=')
                val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
                val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
                val decodedKey = URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name())
                val decodedVal = URLDecoder.decode(rawVal, StandardCharsets.UTF_8.name())
                map[decodedKey] = decodedVal
            }
            return map
        }

        private fun percentEncode(raw: String): String {
            val bytes = raw.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val unreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
                if (unreserved) {
                    sb.append(c.toChar())
                } else {
                    sb.append('%')
                    sb.append(HEX[(c ushr 4) and 0x0F])
                    sb.append(HEX[c and 0x0F])
                }
            }
            return sb.toString()
        }

        private val HEX = "0123456789ABCDEF".toCharArray()
    }
}
