package com.danielsapps.suite1337.ui.remote.cloud

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.oauth.OAuthUiFlowState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class CloudAccountsViewModel(
    private val settingsPreferences: AppSettingsPreferences,
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val networkChangeMonitor: NetworkChangeMonitor,
    private val serviceQuotaMonitor: ServiceQuotaMonitor,
    private val oauthCoordinator: OAuth2PkceCoordinator,
    private val remoteStorageCoordinator: RemoteStorageCoordinator,
    private val exportDestinationManager: ExportDestinationManager
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsPreferences.settingsState
    val serverConfigs: StateFlow<Map<RemoteServiceId, RemoteServiceConfig>> = serverConfigRepository.configsFlow
    val endpointSnapshots: StateFlow<Map<RemoteServiceId, EndpointResolutionSnapshot>> = endpointResolver.statesFlow
    val serviceQuotas: StateFlow<List<ServiceQuotaSnapshot>> = serviceQuotaMonitor.quotas
    val oauthFlowState: StateFlow<OAuthUiFlowState> = oauthCoordinator.flowState
    val redirectUri: String get() = oauthCoordinator.redirectUri
    val supportedAutoUploadTargets: List<RemoteServiceId> = exportDestinationManager.supportedAutoUploadTargets()

    private val _diagnosticReports = MutableStateFlow<Map<RemoteServiceId, TwoTierDiagnosticReport>>(emptyMap())
    val diagnosticReports: StateFlow<Map<RemoteServiceId, TwoTierDiagnosticReport>> = _diagnosticReports.asStateFlow()

    private val _testingServices = MutableStateFlow<Set<RemoteServiceId>>(emptySet())
    val testingServices: StateFlow<Set<RemoteServiceId>> = _testingServices.asStateFlow()

    private val _statusMessage = MutableStateFlow<UiText?>(null)
    val statusMessage: StateFlow<UiText?> = _statusMessage.asStateFlow()

    fun saveConfig(config: RemoteServiceConfig) = viewModelScope.launch {
        val normalized = com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalizeConfig(config)
        remoteStorageCoordinator.evictCachesForService(normalized.serviceId)
        serverConfigRepository.saveConfig(normalized)
        if (normalized.isEnabled && normalized.hasAnyEndpoint && normalized.hasSavedCredentials) {
            val resolved = runCatching {
                endpointResolver.resolve(normalized.serviceId, configOverride = normalized)
            }.getOrNull()
            if (resolved?.state?.isReachable == true || normalized.serviceId.isOAuthConsumerCloud) {
                runCatching { remoteStorageCoordinator.refreshQuotaForService(normalized.serviceId) }
            }
        } else if (!normalized.isEnabled || !normalized.hasAnyEndpoint) {
            endpointResolver.clearState(normalized.serviceId)
        }
        _statusMessage.value = UiText.StringResource(R.string.cloud_vm_saved, normalized.serviceId.displayName)
    }

    fun startOAuthPkceSignIn(context: Context, draftConfig: RemoteServiceConfig) = viewModelScope.launch {
        val cleanClientId = draftConfig.oauthClientId.trim()
        if (cleanClientId.isEmpty()) {
            _statusMessage.value = UiText.StringResource(R.string.servers_oauth_enter_client_id, draftConfig.serviceId.displayName)
            return@launch
        }
        val toSave = draftConfig.copy(isEnabled = true)
        serverConfigRepository.saveConfig(toSave)
        runCatching {
            val launch = oauthCoordinator.prepareAuthorizationRequest(
                serviceId = draftConfig.serviceId,
                clientId = cleanClientId,
                clientSecret = draftConfig.oauthClientSecret,
                tenantId = draftConfig.oauthTenantId,
                customScopes = draftConfig.oauthScopes
            )
            oauthCoordinator.launchBrowserFlow(context, launch.authorizationUrl).getOrThrow()
        }.onFailure { err ->
            _statusMessage.value = UserFriendlyErrorMapper.map(err)
        }
    }

    fun refreshAccountAndQuota(serviceId: RemoteServiceId) = viewModelScope.launch {
        val cfg = serverConfigRepository.getConfig(serviceId)
        if (!cfg.isEnabled || !cfg.hasSavedCredentials) {
            _statusMessage.value = UiText.StringResource(R.string.cloud_vm_not_authorized, serviceId.displayName)
            return@launch
        }
        runCatching {
            if (serviceId.isOAuthConsumerCloud) {
                oauthCoordinator.getValidAccessToken(serviceId, forceRefresh = false)
            }
            endpointResolver.resolve(serviceId, configOverride = cfg)
            remoteStorageCoordinator.refreshQuotaForService(serviceId)
        }.onSuccess {
            _statusMessage.value = UiText.StringResource(R.string.cloud_vm_refreshed, serviceId.displayName)
        }.onFailure { err ->
            _statusMessage.value = UserFriendlyErrorMapper.map(err)
        }
    }

    fun disconnectOAuthAccount(serviceId: RemoteServiceId, clearClientCredentials: Boolean = false) = viewModelScope.launch {
        remoteStorageCoordinator.evictCachesForService(serviceId)
        endpointResolver.clearState(serviceId)
        val result = oauthCoordinator.disconnectAndRevoke(serviceId, clearClientCredentials)
        _diagnosticReports.value = _diagnosticReports.value - serviceId
        result.onSuccess { revokedRemotely ->
            _statusMessage.value = UiText.StringResource(
                if (revokedRemotely) R.string.cloud_vm_disconnected_revoked else R.string.cloud_vm_disconnected_local,
                serviceId.displayName
            )
        }.onFailure { err ->
            _statusMessage.value = UserFriendlyErrorMapper.map(err)
        }
    }

    fun testConnection(config: RemoteServiceConfig) = viewModelScope.launch {
        val normalized = com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalizeConfig(config)
        _testingServices.value = _testingServices.value + normalized.serviceId
        try {
            val report = endpointResolver.testTwoTierConnection(config = normalized, persistState = true)
            _diagnosticReports.value = _diagnosticReports.value + (normalized.serviceId to report)
            if (normalized.hasSavedCredentials && report.resolvedState.isReachable) {
                runCatching { remoteStorageCoordinator.refreshQuotaForService(normalized.serviceId) }
            }
        } finally {
            _testingServices.value = _testingServices.value - normalized.serviceId
        }
    }

    fun retryNow(serviceId: RemoteServiceId) = viewModelScope.launch {
        networkChangeMonitor.retryNow(serviceId)
    }

    fun recheckLocalIp(serviceId: RemoteServiceId) = viewModelScope.launch {
        networkChangeMonitor.recheckLocalIpNow(serviceId)
    }

    fun clearCredentials(serviceId: RemoteServiceId) = viewModelScope.launch {
        if (serviceId == RemoteServiceId.NEXTCLOUD) {
            runCatching { remoteStorageCoordinator.nextcloudOcsClient.revokeAppPasswordOnDisconnect() }
        }
        remoteStorageCoordinator.evictCachesForService(serviceId)
        serverConfigRepository.clearCredentials(serviceId)
        endpointResolver.clearState(serviceId)
        _diagnosticReports.value = _diagnosticReports.value - serviceId
        _statusMessage.value = UiText.StringResource(R.string.cloud_vm_creds_cleared, serviceId.displayName)
    }

    fun setAutoUploadExportsEnabled(enabled: Boolean) = viewModelScope.launch {
        val currentTarget = exportDestinationManager.getAutoUploadTargetService()
            ?: exportDestinationManager.configuredAutoUploadTargets(serverConfigs.value, settings.value).firstOrNull()
        exportDestinationManager.setAutoUploadTarget(
            enabled = enabled,
            targetService = currentTarget
        )
    }

    fun setAutoUploadTargetServiceId(serviceId: String?) = viewModelScope.launch {
        val resolved = RemoteServiceId.fromId(serviceId)
        exportDestinationManager.setAutoUploadTarget(
            enabled = settings.value.autoUploadExportsEnabled,
            targetService = resolved
        )
    }

    fun setAutoUploadRemotePath(path: String) = viewModelScope.launch {
        settingsPreferences.setAutoUploadRemotePath(path)
    }

    fun dismissOAuthBanner() {
        oauthCoordinator.resetFlowState()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    companion object {
        fun factory(
            settingsPreferences: AppSettingsPreferences,
            serverConfigRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            networkChangeMonitor: NetworkChangeMonitor,
            serviceQuotaMonitor: ServiceQuotaMonitor,
            oauthCoordinator: OAuth2PkceCoordinator,
            remoteStorageCoordinator: RemoteStorageCoordinator,
            exportDestinationManager: ExportDestinationManager
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return CloudAccountsViewModel(
                    settingsPreferences = settingsPreferences,
                    serverConfigRepository = serverConfigRepository,
                    endpointResolver = endpointResolver,
                    networkChangeMonitor = networkChangeMonitor,
                    serviceQuotaMonitor = serviceQuotaMonitor,
                    oauthCoordinator = oauthCoordinator,
                    remoteStorageCoordinator = remoteStorageCoordinator,
                    exportDestinationManager = exportDestinationManager
                ) as T
            }
        }
    }
}
