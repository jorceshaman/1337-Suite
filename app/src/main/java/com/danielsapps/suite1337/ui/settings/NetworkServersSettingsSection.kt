package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.settings.sections.NetworkTransferPoliciesHeader
import com.danielsapps.suite1337.ui.settings.sections.ServiceEndpointEditorCard

@Composable
fun NetworkServersSettingsSection(
    settings: AppSettings,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    endpointSnapshots: Map<RemoteServiceId, EndpointResolutionSnapshot>,
    serviceQuotas: List<ServiceQuotaSnapshot>,
    diagnosticReports: Map<RemoteServiceId, TwoTierDiagnosticReport>,
    testingServices: Set<RemoteServiceId>,
    orphanedServices: Set<RemoteServiceId>,
    onDismissOrphanedNotice: () -> Unit,
    onSetAllowMobileDataTransfers: (Boolean) -> Unit,
    onSetAutoUploadExportsEnabled: (Boolean) -> Unit,
    onSetAutoUploadTargetServiceId: (String?) -> Unit,
    onSetAutoUploadRemotePath: (String) -> Unit,
    onSetAllowByokCloudAi: (Boolean) -> Unit = {},
    onSetHardBlockCloudAi: (Boolean) -> Unit = {},
    onSaveServerConfig: (RemoteServiceConfig) -> Unit,
    onTestTwoTierConnection: (RemoteServiceConfig) -> Unit,
    onRetryServiceNow: (RemoteServiceId) -> Unit,
    onRecheckLocalIp: (RemoteServiceId) -> Unit,
    onClearServiceCredentials: (RemoteServiceId) -> Unit,
    oauthRedirectUri: String = OAuthProviderSpec.buildRedirectUri(),
    onStartOAuthPkceSignIn: ((RemoteServiceConfig) -> Unit)? = null,
    onDisconnectOAuthService: ((RemoteServiceId) -> Unit)? = null,
    onOpenCloudAccounts: (() -> Unit)? = null,
    onOpenFolderSync: (() -> Unit)? = null,
    navidromeLockoutState: NavidromeAuthLockoutState = NavidromeAuthLockoutState(),
    navidromeCapabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
    navidromeResolvedUser: String? = null,
    navidromeMusicFolders: List<NavidromeMusicFolder> = emptyList(),
    isLoadingNavidromeFolders: Boolean = false,
    onLoadNavidromeFolders: (RemoteServiceConfig) -> Unit = {},
    onManualRetryNavidromeAuth: (RemoteServiceConfig) -> Unit = {},
    onSetNavidromeWifiQuality: (String) -> Unit = {},
    onSetNavidromeRemoteQuality: (String) -> Unit = {},
    onSetStreamReadAheadBufferSec: (Int) -> Unit = {},
    onSetNavidromeOfflineCacheCapGb: (Int) -> Unit = {},
    nextcloudCapabilities: NextcloudCapabilities? = null,
    isNextcloudLoginPolling: Boolean = false,
    onStartNextcloudLoginFlow: ((RemoteServiceConfig) -> Unit)? = null,
    onCancelNextcloudLoginFlow: () -> Unit = {},
    onConnectNextcloudMusicSubsonic: ((RemoteServiceConfig) -> Unit)? = null,
    onOpenNextcloudNotes: (() -> Unit)? = null,
    jellyfinQuickConnectCode: String? = null,
    isJellyfinQuickConnectPolling: Boolean = false,
    isJellyfinSigningIn: Boolean = false,
    onSignInJellyfinByName: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onStartJellyfinQuickConnect: (RemoteServiceConfig) -> Unit = {},
    onCancelJellyfinQuickConnect: () -> Unit = {},
    onSetJellyfinRemoteMaxBitrateMbps: (Int) -> Unit = {},
    onSetJellyfinRemoteMaxResolutionHeight: (Int) -> Unit = {},
    onSetJellyfinOfflineCacheCapGb: (Int) -> Unit = {},
    isAudiobookshelfSigningIn: Boolean = false,
    onSignInAudiobookshelf: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onSetAudiobookshelfOfflineCacheCapGb: (Int) -> Unit = {},
    showTransferPolicies: Boolean = true,
    showAiPrivacyPolicy: Boolean = true,
    serviceFilter: ((RemoteServiceId) -> Boolean)? = null,
    onOpenGuidedAddServer: (() -> Unit)? = null,
    onSetExplorerShowThumbnails: (Boolean) -> Unit = {},
    onSetDefaultSyncConflictPolicy: (String) -> Unit = {},
    onSetTransferHistoryRetentionDays: (Int) -> Unit = {},
    onSetSaveTransferConversionHistory: (Boolean) -> Unit = {},
    onSetExcludePrivateHiddenFromHistory: (Boolean) -> Unit = {},
    onSetGenerateHashesWithThumbnails: (Boolean) -> Unit = {},
    onSetThumbHashScopeMode: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) -> Unit = {},
    onSetThumbHashFullReadThreshold: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) -> Unit = {},
    onSetDefaultSyncUseHashVerification: (Boolean) -> Unit = {},
    onSetDefaultSyncIgnoreDuplicateHashFiles: (Boolean) -> Unit = {},
    onSetDefaultSameNameDifferentHashPolicy: (String) -> Unit = {},
) {
    val quotasByService = remember(serviceQuotas) { serviceQuotas.associateBy { it.serviceId } }
    val lanPermissionGate = rememberLocalNetworkPermissionGate()
    var remotePathDraft by remember { mutableStateOf(settings.autoUploadRemotePath) }

    LaunchedEffect(settings.autoUploadRemotePath) {
        if (remotePathDraft != settings.autoUploadRemotePath) {
            remotePathDraft = settings.autoUploadRemotePath
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.servers_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.servers_section_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            NetworkTransferPoliciesHeader(
                settings = settings,
                serverConfigs = serverConfigs,
                orphanedServices = orphanedServices,
                remotePathDraft = remotePathDraft,
                onRemotePathDraftChange = { remotePathDraft = it },
                onDismissOrphanedNotice = onDismissOrphanedNotice,
                onSetAllowMobileDataTransfers = onSetAllowMobileDataTransfers,
                onSetAutoUploadExportsEnabled = onSetAutoUploadExportsEnabled,
                onSetAutoUploadTargetServiceId = onSetAutoUploadTargetServiceId,
                onSetAutoUploadRemotePath = onSetAutoUploadRemotePath,
                onSetStreamReadAheadBufferSec = onSetStreamReadAheadBufferSec,
                onSetExplorerShowThumbnails = onSetExplorerShowThumbnails,
                onSetDefaultSyncConflictPolicy = onSetDefaultSyncConflictPolicy,
                onSetTransferHistoryRetentionDays = onSetTransferHistoryRetentionDays,
                onSetSaveTransferConversionHistory = onSetSaveTransferConversionHistory,
                onSetExcludePrivateHiddenFromHistory = onSetExcludePrivateHiddenFromHistory,
                onSetGenerateHashesWithThumbnails = onSetGenerateHashesWithThumbnails,
                onSetThumbHashScopeMode = onSetThumbHashScopeMode,
                onSetThumbHashFullReadThreshold = onSetThumbHashFullReadThreshold,
                onSetDefaultSyncUseHashVerification = onSetDefaultSyncUseHashVerification,
                onSetDefaultSyncIgnoreDuplicateHashFiles = onSetDefaultSyncIgnoreDuplicateHashFiles,
                onSetDefaultSameNameDifferentHashPolicy = onSetDefaultSameNameDifferentHashPolicy,
                onSetAllowByokCloudAi = onSetAllowByokCloudAi,
                onSetHardBlockCloudAi = onSetHardBlockCloudAi,
                onOpenCloudAccounts = onOpenCloudAccounts,
                onOpenFolderSync = onOpenFolderSync,
                onOpenGuidedAddServer = onOpenGuidedAddServer,
                showTransferPolicies = showTransferPolicies,
                showAiPrivacyPolicy = showAiPrivacyPolicy
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            RemoteServiceId.entries.forEach { serviceId ->
                if (serviceId == RemoteServiceId.LISTENBRAINZ) return@forEach
                if (serviceFilter != null && !serviceFilter(serviceId)) return@forEach
                val cfg = serverConfigs[serviceId] ?: RemoteServiceConfig(serviceId)
                if (serviceId == RemoteServiceId.GPODDER && !cfg.hasSavedCredentials) return@forEach
                val isHiddenCloudByok = serviceId.isCloudByok && !settings.isExternalCloudByokPermitted
                val isHiddenFeature = !serviceId.featureIds.all { settings.isFeatureIdVisible(it) }
                if (isHiddenCloudByok || isHiddenFeature) return@forEach

                ServiceEndpointEditorCard(
                    config = cfg,
                    endpointSnapshot = endpointSnapshots[serviceId],
                    quotaSnapshot = quotasByService[serviceId],
                    diagnosticReport = diagnosticReports[serviceId],
                    isTesting = serviceId in testingServices,
                    oauthRedirectUri = oauthRedirectUri,
                    onSave = onSaveServerConfig,
                    onTestConnection = { draft ->
                        if (LocalNetworkPermissionCoordinator.configUsesLocalLan(draft)) lanPermissionGate.runOrRequest { onTestTwoTierConnection(draft) }
                        else onTestTwoTierConnection(draft)
                    },
                    onRetryNow = {
                        if (LocalNetworkPermissionCoordinator.configUsesLocalLan(cfg)) lanPermissionGate.runOrRequest { onRetryServiceNow(serviceId) }
                        else onRetryServiceNow(serviceId)
                    },
                    onRecheckLocalIp = {
                        if (LocalNetworkPermissionCoordinator.configUsesLocalLan(cfg)) lanPermissionGate.runOrRequest { onRecheckLocalIp(serviceId) }
                        else onRecheckLocalIp(serviceId)
                    },
                    onClearCredentials = { onClearServiceCredentials(serviceId) },
                    onStartOAuthPkceSignIn = onStartOAuthPkceSignIn,
                    onDisconnectOAuthService = onDisconnectOAuthService?.let { fn -> { fn(serviceId) } },
                    settings = settings,
                    navidromeLockoutState = navidromeLockoutState,
                    navidromeCapabilities = navidromeCapabilities,
                    navidromeResolvedUser = navidromeResolvedUser,
                    navidromeMusicFolders = navidromeMusicFolders,
                    isLoadingNavidromeFolders = isLoadingNavidromeFolders,
                    onLoadNavidromeFolders = onLoadNavidromeFolders,
                    onManualRetryNavidromeAuth = onManualRetryNavidromeAuth,
                    onSetNavidromeWifiQuality = onSetNavidromeWifiQuality,
                    onSetNavidromeRemoteQuality = onSetNavidromeRemoteQuality,
                    onSetStreamReadAheadBufferSec = onSetStreamReadAheadBufferSec,
                    onSetNavidromeOfflineCacheCapGb = onSetNavidromeOfflineCacheCapGb,
                    nextcloudCapabilities = nextcloudCapabilities,
                    isNextcloudLoginPolling = isNextcloudLoginPolling,
                    onStartNextcloudLoginFlow = onStartNextcloudLoginFlow,
                    onCancelNextcloudLoginFlow = onCancelNextcloudLoginFlow,
                    onConnectNextcloudMusicSubsonic = onConnectNextcloudMusicSubsonic,
                    onOpenNextcloudNotes = onOpenNextcloudNotes,
                    jellyfinQuickConnectCode = jellyfinQuickConnectCode,
                    isJellyfinQuickConnectPolling = isJellyfinQuickConnectPolling,
                    isJellyfinSigningIn = isJellyfinSigningIn,
                    onSignInJellyfinByName = onSignInJellyfinByName,
                    onStartJellyfinQuickConnect = onStartJellyfinQuickConnect,
                    onCancelJellyfinQuickConnect = onCancelJellyfinQuickConnect,
                    onSetJellyfinRemoteMaxBitrateMbps = onSetJellyfinRemoteMaxBitrateMbps,
                    onSetJellyfinRemoteMaxResolutionHeight = onSetJellyfinRemoteMaxResolutionHeight,
                    onSetJellyfinOfflineCacheCapGb = onSetJellyfinOfflineCacheCapGb,
                    isAudiobookshelfSigningIn = isAudiobookshelfSigningIn,
                    onSignInAudiobookshelf = onSignInAudiobookshelf,
                    onSetAudiobookshelfOfflineCacheCapGb = onSetAudiobookshelfOfflineCacheCapGb
                )
            }
        }
    }
}
