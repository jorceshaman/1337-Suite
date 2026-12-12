package com.danielsapps.suite1337.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinAuthHeaderBuilder
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudSubsonicBridge
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun SettingsViewModel.saveServerConfigImpl(config: RemoteServiceConfig) = viewModelScope.launch {
    val repo = serverConfigRepository ?: return@launch
    val normalizedConfig = SmartEndpointNormalizer.normalizeConfig(config)
    if (normalizedConfig.serviceId == RemoteServiceId.NAVIDROME) {
        navidromeApiClient?.circuitBreaker?.resetForManualRetry()
    }
    onClearRemoteServiceCaches?.invoke(normalizedConfig.serviceId)
    repo.saveConfig(normalizedConfig)
    if (normalizedConfig.isEnabled && normalizedConfig.hasAnyEndpoint) {
        val resolved = endpointResolver?.resolve(normalizedConfig.serviceId, configOverride = normalizedConfig)
        if (normalizedConfig.hasSavedCredentials && resolved?.state?.isReachable == true) {
            refreshQuotaAfterReachable(normalizedConfig)
        }
    } else {
        endpointResolver?.clearState(normalizedConfig.serviceId)
    }
}

internal fun SettingsViewModel.testTwoTierConnectionImpl(config: RemoteServiceConfig) = viewModelScope.launch {
    val resolver = endpointResolver ?: return@launch
    val normalizedConfig = SmartEndpointNormalizer.normalizeConfig(config)
    if (normalizedConfig.serviceId == RemoteServiceId.NAVIDROME) {
        navidromeApiClient?.circuitBreaker?.resetForManualRetry()
    }
    _testingServices.value = _testingServices.value + normalizedConfig.serviceId
    try {
        val report = resolver.testTwoTierConnection(config = normalizedConfig, persistState = true)
        _diagnosticReports.value = _diagnosticReports.value + (normalizedConfig.serviceId to report)
        if (normalizedConfig.hasSavedCredentials && report.resolvedState.isReachable) {
            refreshQuotaAfterReachable(normalizedConfig)
        }
    } finally {
        _testingServices.value = _testingServices.value - normalizedConfig.serviceId
    }
}

private suspend fun SettingsViewModel.refreshQuotaAfterReachable(cfg: RemoteServiceConfig) {
    when (cfg.serviceId) {
        RemoteServiceId.IMMICH -> runCatching { onRefreshImmichQuota?.invoke() }
        RemoteServiceId.NAVIDROME -> verifyAndLoadNavidromeMetaImpl(cfg)
        RemoteServiceId.NEXTCLOUD -> {
            runCatching { nextcloudOcsClient?.fetchCapabilities(forceRefresh = true) }
            runCatching { nextcloudOcsClient?.fetchUserAndPublishQuota() }
        }
        RemoteServiceId.JELLYFIN -> runCatching { jellyfinOfflineDownloadManager?.publishQuotaToMonitor() }
        RemoteServiceId.AUDIOBOOKSHELF -> runCatching { audiobookshelfOfflineCacheManager?.publishQuotaToMonitor() }
        else -> runCatching { onRefreshRemoteServiceQuota?.invoke(cfg.serviceId) }
    }
}

internal fun SettingsViewModel.loadNavidromeMusicFoldersImpl(config: RemoteServiceConfig) = viewModelScope.launch {
    val client = navidromeApiClient ?: return@launch
    _isLoadingNavidromeFolders.value = true
    try {
        runCatching { client.getMusicFolders(configOverride = config) }
            .onSuccess { folders -> _navidromeMusicFolders.value = folders }
            .onFailure { err -> _storageStatusMessage.value = UserFriendlyErrorMapper.map(err) }
    } finally {
        _isLoadingNavidromeFolders.value = false
    }
}

internal fun SettingsViewModel.manualRetryNavidromeAuthImpl(config: RemoteServiceConfig) = viewModelScope.launch {
    navidromeApiClient?.circuitBreaker?.resetForManualRetry()
    verifyAndLoadNavidromeMetaImpl(config)
}

internal suspend fun SettingsViewModel.verifyAndLoadNavidromeMetaImpl(config: RemoteServiceConfig) {
    val client = navidromeApiClient ?: return
    runCatching {
        client.verifyConnectionAndCapabilities(configOverride = config)
        _navidromeMusicFolders.value = runCatching { client.getMusicFolders(configOverride = config) }
            .getOrDefault(_navidromeMusicFolders.value)
        navidromeOfflineCacheManager?.publishQuotaToMonitor()
    }.onFailure { err ->
        _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
    }
}

internal fun SettingsViewModel.clearServiceCredentialsImpl(serviceId: RemoteServiceId) = viewModelScope.launch {
    if (serviceId == RemoteServiceId.NEXTCLOUD) {
        val revoked = runCatching { nextcloudOcsClient?.revokeAppPasswordOnDisconnect() ?: false }.getOrDefault(false)
        runCatching { onClearNextcloudCaches?.invoke() }
        _storageStatusMessage.value = UiText.StringResource(
            if (revoked) R.string.servers_nextcloud_disconnect_revoked
            else R.string.servers_nextcloud_disconnect_local
        )
    }
    serverConfigRepository?.clearCredentials(serviceId)
    endpointResolver?.clearState(serviceId)
    _diagnosticReports.value = _diagnosticReports.value - serviceId
    when (serviceId) {
        RemoteServiceId.IMMICH -> onClearImmichCaches?.invoke()
        RemoteServiceId.NAVIDROME -> {
            navidromeApiClient?.circuitBreaker?.resetForManualRetry()
            _navidromeMusicFolders.value = emptyList()
            onClearNavidromeCaches?.invoke()
            runCatching { navidromeSyncEngine?.clearAllServerData() }
        }
        RemoteServiceId.JELLYFIN -> {
            cancelJellyfinQuickConnect()
            runCatching { onClearJellyfinCaches?.invoke() }
        }
        RemoteServiceId.AUDIOBOOKSHELF -> runCatching { onClearAudiobookshelfCaches?.invoke() }
        RemoteServiceId.NEXTCLOUD -> Unit
        else -> onClearRemoteServiceCaches?.invoke(serviceId)
    }
}

internal fun SettingsViewModel.startNextcloudLoginFlowV2Impl(context: Context, draftConfig: RemoteServiceConfig) {
    val ocs = nextcloudOcsClient ?: return
    val normalized = SmartEndpointNormalizer.normalizeConfig(draftConfig)
    val rawUrl = normalized.tier1LocalUrl.trim().ifBlank { normalized.tier2HostedUrl.trim() }
    if (rawUrl.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_nextcloud_login_enter_url)
        return
    }
    nextcloudLoginJob?.cancel()
    _isNextcloudLoginPolling.value = true
    nextcloudLoginJob = viewModelScope.launch {
        try {
            val session = ocs.initiateLoginFlowV2(rawUrl, normalized.pinnedHostFingerprint)
            ocs.launchBrowserOrCustomTab(context, session.loginUrl).getOrThrow()
            val creds = ocs.awaitLoginFlowV2AndSave(
                session = session,
                existingConfig = normalized,
                isCancelled = { !_isNextcloudLoginPolling.value }
            )
            _storageStatusMessage.value = UiText.StringResource(
                R.string.servers_nextcloud_login_success,
                creds.loginName
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
        } finally {
            _isNextcloudLoginPolling.value = false
        }
    }
}

internal fun SettingsViewModel.signInJellyfinByNameImpl(
    draftConfig: RemoteServiceConfig,
    username: String,
    password: String
) = viewModelScope.launch {
    val client = jellyfinApiClient ?: return@launch
    val repo = serverConfigRepository ?: return@launch
    val normalized = SmartEndpointNormalizer.normalizeConfig(draftConfig)
    val rawUrl = normalized.tier1LocalUrl.trim().ifBlank { normalized.tier2HostedUrl.trim() }
    if (rawUrl.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_jellyfin_enter_url)
        return@launch
    }
    if (username.isBlank() || password.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_jellyfin_enter_credentials)
        return@launch
    }
    _isJellyfinSigningIn.value = true
    try {
        val deviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(draftConfig.jellyfinDeviceId)
        val session = client.authenticateByName(
            rawBaseUrl = rawUrl,
            username = username,
            password = password,
            pinnedFingerprint = draftConfig.pinnedHostFingerprint,
            customHeadersRaw = draftConfig.customHeadersRaw,
            deviceId = deviceId
        )
        val updated = draftConfig.copy(
            isEnabled = true,
            apiKeyOrToken = session.accessToken,
            jellyfinUserId = session.userId,
            jellyfinDeviceId = deviceId,
            username = session.userName.ifBlank { username.trim() },
            password = ""
        )
        repo.saveConfig(updated)
        endpointResolver?.resolve(RemoteServiceId.JELLYFIN, configOverride = updated)
        runCatching { jellyfinOfflineDownloadManager?.publishQuotaToMonitor() }
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_jellyfin_signin_success, updated.username)
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
    } finally {
        _isJellyfinSigningIn.value = false
    }
}

internal fun SettingsViewModel.startJellyfinQuickConnectImpl(draftConfig: RemoteServiceConfig) {
    val client = jellyfinApiClient ?: return
    val rawUrl = draftConfig.tier1LocalUrl.trim().ifBlank { draftConfig.tier2HostedUrl.trim() }
    if (rawUrl.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_jellyfin_enter_url)
        return
    }
    cancelJellyfinQuickConnect()
    _isJellyfinQuickConnectPolling.value = true
    jellyfinQuickConnectJob = viewModelScope.launch {
        try {
            val deviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(draftConfig.jellyfinDeviceId)
            val qc = client.initiateQuickConnect(
                rawBaseUrl = rawUrl,
                pinnedFingerprint = draftConfig.pinnedHostFingerprint,
                customHeadersRaw = draftConfig.customHeadersRaw,
                deviceId = deviceId
            )
            _jellyfinQuickConnectCode.value = qc.code
            val session = client.awaitQuickConnectAndSave(
                draftConfig = draftConfig.copy(jellyfinDeviceId = deviceId),
                initialState = qc,
                isCancelled = { !_isJellyfinQuickConnectPolling.value }
            )
            runCatching { jellyfinOfflineDownloadManager?.publishQuotaToMonitor() }
            _storageStatusMessage.value = UiText.StringResource(
                R.string.servers_jellyfin_quickconnect_success,
                session.userName.ifBlank { "Jellyfin" }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
        } finally {
            _isJellyfinQuickConnectPolling.value = false
            _jellyfinQuickConnectCode.value = null
        }
    }
}

internal fun SettingsViewModel.signInAudiobookshelfImpl(
    draftConfig: RemoteServiceConfig,
    username: String,
    password: String
) = viewModelScope.launch {
    val client = audiobookshelfApiClient ?: return@launch
    val repo = serverConfigRepository ?: return@launch
    val normalized = SmartEndpointNormalizer.normalizeConfig(draftConfig)
    val rawUrl = normalized.tier1LocalUrl.trim().ifBlank { normalized.tier2HostedUrl.trim() }
    if (rawUrl.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_abs_enter_url)
        return@launch
    }
    if (username.isBlank() || password.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_abs_enter_credentials)
        return@launch
    }
    _isAudiobookshelfSigningIn.value = true
    try {
        val session = client.login(
            rawBaseUrl = rawUrl,
            username = username,
            password = password,
            pinnedFingerprint = draftConfig.pinnedHostFingerprint,
            customHeadersRaw = draftConfig.customHeadersRaw
        )
        val updated = draftConfig.copy(
            isEnabled = true,
            apiKeyOrToken = session.token,
            username = session.username.ifBlank { username.trim() },
            password = "",
            absDefaultLibraryId = session.defaultLibraryId.ifBlank { draftConfig.absDefaultLibraryId }
        )
        repo.saveConfig(updated)
        endpointResolver?.resolve(RemoteServiceId.AUDIOBOOKSHELF, configOverride = updated)
        runCatching { audiobookshelfOfflineCacheManager?.publishQuotaToMonitor() }
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_abs_signin_success, updated.username)
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
    } finally {
        _isAudiobookshelfSigningIn.value = false
    }
}

internal fun SettingsViewModel.saveAndValidateListenBrainzImpl(config: RemoteServiceConfig) = viewModelScope.launch {
    val repo = serverConfigRepository ?: return@launch
    try {
        repo.saveConfig(config)
        if (config.isEnabled && config.hasAnyEndpoint) {
            endpointResolver?.resolve(RemoteServiceId.LISTENBRAINZ, configOverride = config)
        } else {
            endpointResolver?.clearState(RemoteServiceId.LISTENBRAINZ)
        }
        if (config.isEnabled && config.apiKeyOrToken.isNotBlank() && listenBrainzScrobbleManager != null) {
            val resolvedUser = listenBrainzScrobbleManager.validateToken(config)
            if (!resolvedUser.isNullOrBlank()) repo.saveConfig(config.copy(username = resolvedUser))
        }
        _storageStatusMessage.value = UiText.StringResource(R.string.listenbrainz_status_saved)
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
    }
}

internal fun SettingsViewModel.flushListenBrainzPendingImpl() = viewModelScope.launch {
    val mgr = listenBrainzScrobbleManager ?: return@launch
    try {
        val sent = mgr.flushPendingQueue()
        _storageStatusMessage.value = UiText.StringResource(R.string.listenbrainz_status_flushed, sent)
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        _storageStatusMessage.value = UserFriendlyErrorMapper.map(err)
    }
}

internal fun SettingsViewModel.connectNextcloudMusicSubsonicImpl(draftConfig: RemoteServiceConfig) = viewModelScope.launch {
    val repo = serverConfigRepository ?: return@launch
    val savedNc = if (draftConfig.hasAnyEndpoint && draftConfig.hasSavedCredentials) {
        draftConfig
    } else {
        repo.getConfig(RemoteServiceId.NEXTCLOUD)
    }
    if (!savedNc.hasAnyEndpoint || !savedNc.hasSavedCredentials) {
        _storageStatusMessage.value = UiText.StringResource(R.string.servers_nextcloud_connect_music_missing)
        return@launch
    }
    val existingNav = repo.getConfig(RemoteServiceId.NAVIDROME)
    val bridged = NextcloudSubsonicBridge.buildSubsonicConfigFromNextcloud(savedNc, existingNav)
    repo.saveConfig(bridged)
    navidromeApiClient?.circuitBreaker?.resetForManualRetry()
    runCatching { endpointResolver?.resolve(RemoteServiceId.NAVIDROME, configOverride = bridged) }
    _storageStatusMessage.value = UiText.StringResource(R.string.servers_nextcloud_connect_music_ok)
}

internal fun SettingsViewModel.startOAuthPkceSignInImpl(context: Context, draftConfig: RemoteServiceConfig) = viewModelScope.launch {
    val coordinator = oauth2PkceCoordinator ?: return@launch
    val cleanClientId = draftConfig.oauthClientId.trim()
    if (cleanClientId.isEmpty()) {
        _storageStatusMessage.value = UiText.StringResource(
            R.string.servers_oauth_enter_client_id,
            UiText.StringResource(draftConfig.serviceId.displayNameRes)
        )
        return@launch
    }
    serverConfigRepository?.saveConfig(draftConfig.copy(isEnabled = true))
    runCatching {
        val launch = coordinator.prepareAuthorizationRequest(
            serviceId = draftConfig.serviceId,
            clientId = cleanClientId,
            clientSecret = draftConfig.oauthClientSecret,
            tenantId = draftConfig.oauthTenantId,
            customScopes = draftConfig.oauthScopes
        )
        coordinator.launchBrowserFlow(context, launch.authorizationUrl).getOrThrow()
    }.onFailure { err ->
        _storageStatusMessage.value = if (err is IllegalStateException || err is ActivityNotFoundException) {
            UiText.StringResource(R.string.servers_oauth_launch_failed)
        } else {
            UserFriendlyErrorMapper.map(err)
        }
    }
}

internal fun SettingsViewModel.disconnectOAuthServiceImpl(serviceId: RemoteServiceId) = viewModelScope.launch {
    onClearRemoteServiceCaches?.invoke(serviceId)
    endpointResolver?.clearState(serviceId)
    val coordinator = oauth2PkceCoordinator
    if (coordinator != null) {
        coordinator.disconnectAndRevoke(serviceId, clearClientCredentials = false)
    } else {
        serverConfigRepository?.disconnectOAuthTokens(serviceId)
    }
    _diagnosticReports.value = _diagnosticReports.value - serviceId
}
