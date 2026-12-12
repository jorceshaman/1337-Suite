package com.danielsapps.suite1337.ui.remote.cloud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.cloud.BoxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.DropboxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.GoogleDriveStorageClient
import com.danielsapps.suite1337.core.remote.cloud.OneDriveStorageClient
import com.danielsapps.suite1337.core.remote.oauth.OAuthUiFlowState
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.settings.displayNameRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudAccountsScreen(
    viewModel: CloudAccountsViewModel,
    onOpenMountInExplorer: (mountId: String) -> Unit,
    onOpenFolderSync: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val serverConfigs by viewModel.serverConfigs.collectAsStateWithLifecycle()
    val endpointSnapshots by viewModel.endpointSnapshots.collectAsStateWithLifecycle()
    val serviceQuotas by viewModel.serviceQuotas.collectAsStateWithLifecycle()
    val diagnosticReports by viewModel.diagnosticReports.collectAsStateWithLifecycle()
    val testingServices by viewModel.testingServices.collectAsStateWithLifecycle()
    val oauthFlowState by viewModel.oauthFlowState.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val quotasByService = remember(serviceQuotas) { serviceQuotas.associateBy { it.serviceId } }
    var remotePathDraft by remember { mutableStateOf(settings.autoUploadRemotePath) }

    LaunchedEffect(settings.autoUploadRemotePath) {
        if (remotePathDraft != settings.autoUploadRemotePath) {
            remotePathDraft = settings.autoUploadRemotePath
        }
    }

    LaunchedEffect(statusMessage) {
        val msg = statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.cloud_scr_title),
                subtitle = stringResource(R.string.cloud_scr_subtitle),
                onBack = onBack
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.cloud_scr_security_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            OAuthFlowStatusBanner(
                state = oauthFlowState,
                onDismiss = viewModel::dismissOAuthBanner
            )

            // ---- Consumer OAuth2 PKCE Cloud Drives ----
            val oauthMounts = listOf(
                RemoteServiceId.GOOGLE_DRIVE to GoogleDriveStorageClient.DEFAULT_MOUNT_ID,
                RemoteServiceId.DROPBOX to DropboxStorageClient.DEFAULT_MOUNT_ID,
                RemoteServiceId.ONEDRIVE to OneDriveStorageClient.DEFAULT_MOUNT_ID,
                RemoteServiceId.BOX to BoxStorageClient.DEFAULT_MOUNT_ID
            )
            val visibleOAuthMounts = oauthMounts.filter { (serviceId, _) ->
                serviceId.featureIds.all { settings.isFeatureIdVisible(it) }
            }
            if (visibleOAuthMounts.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.cloud_scr_section_consumer),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                visibleOAuthMounts.forEach { (serviceId, mountId) ->
                    val cfg = serverConfigs[serviceId] ?: RemoteServiceConfig(serviceId)
                    OAuthCloudAccountCard(
                        config = cfg,
                        endpointSnapshot = endpointSnapshots[serviceId],
                        quotaSnapshot = quotasByService[serviceId],
                        diagnosticReport = diagnosticReports[serviceId],
                        redirectUri = viewModel.redirectUri,
                        isTesting = serviceId in testingServices,
                        onSave = viewModel::saveConfig,
                        onSignInPkce = { draft -> viewModel.startOAuthPkceSignIn(context, draft) },
                        onRefreshQuota = { viewModel.refreshAccountAndQuota(serviceId) },
                        onTestConnection = viewModel::testConnection,
                        onOpenInExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                            cfg.isActivelyConfigured(settings)
                        ) {
                            { onOpenMountInExplorer(mountId) }
                        } else null,
                        onDisconnectRevoke = { clearCreds -> viewModel.disconnectOAuthAccount(serviceId, clearCreds) }
                    )
                }
            }

            if (settings.isFeatureVisible(AppFeature.NEXTCLOUD_STORAGE)) {
                val ncCfg = serverConfigs[RemoteServiceId.NEXTCLOUD] ?: RemoteServiceConfig(RemoteServiceId.NEXTCLOUD)
                if (ncCfg.isActivelyConfigured(settings)) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.service_nextcloud_name),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = ncCfg.username.ifBlank { stringResource(R.string.service_nextcloud_sub) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                                    OutlinedButton(
                                        onClick = {
                                            onOpenMountInExplorer(
                                                com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.drawer_item_nextcloud_server))
                                    }
                                }
                                TextButton(
                                    onClick = { viewModel.clearCredentials(RemoteServiceId.NEXTCLOUD) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.nextcloud_share_btn_delete))
                                }
                            }
                        }
                    }
                }
            }

            if (settings.isFeatureVisible(AppFeature.S3_STORAGE)) {
                // ---- S3-Compatible Object Storage ----
                Text(
                    text = stringResource(R.string.cloud_scr_section_s3),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                val s3Cfg = serverConfigs[RemoteServiceId.S3] ?: RemoteServiceConfig(RemoteServiceId.S3)
                S3ObjectStorageCard(
                    config = s3Cfg,
                    endpointSnapshot = endpointSnapshots[RemoteServiceId.S3],
                    quotaSnapshot = quotasByService[RemoteServiceId.S3],
                    diagnosticReport = diagnosticReports[RemoteServiceId.S3],
                    isTesting = RemoteServiceId.S3 in testingServices,
                    onSave = viewModel::saveConfig,
                    onTestConnection = viewModel::testConnection,
                    onRetryNow = { viewModel.retryNow(RemoteServiceId.S3) },
                    onRecheckLocalIp = { viewModel.recheckLocalIp(RemoteServiceId.S3) },
                    onOpenInExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                        s3Cfg.isActivelyConfigured(settings)
                    ) {
                        { onOpenMountInExplorer(S3StorageClient.DEFAULT_MOUNT_ID) }
                    } else null,
                    onClearCredentials = { viewModel.clearCredentials(RemoteServiceId.S3) }
                )
            }

            // ---- Export Auto-Upload Target ----
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.cloud_scr_auto_upload_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.cloud_scr_auto_upload_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        SuiteSwitch(
                            checked = settings.autoUploadExportsEnabled,
                            onCheckedChange = viewModel::setAutoUploadExportsEnabled
                        )
                    }

                    if (settings.autoUploadExportsEnabled) {
                        val configuredUploadTargets = viewModel.supportedAutoUploadTargets.filter { target ->
                            serverConfigs[target]?.isActivelyConfigured(settings) == true
                        }
                        if (configuredUploadTargets.isEmpty()) {
                            Text(
                                text = stringResource(R.string.cloud_scr_no_targets),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                configuredUploadTargets.forEach { target ->
                                    FilterChip(
                                        selected = settings.autoUploadTargetServiceId == target.id,
                                        onClick = { viewModel.setAutoUploadTargetServiceId(target.id) },
                                        label = { Text(stringResource(target.displayNameRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = remotePathDraft,
                            onValueChange = { updated ->
                                remotePathDraft = updated
                                viewModel.setAutoUploadRemotePath(updated)
                            },
                            label = { Text(stringResource(R.string.cloud_scr_remote_prefix_label)) },
                            placeholder = { Text(stringResource(R.string.cloud_scr_remote_prefix_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (onOpenFolderSync != null && settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) {
                        OutlinedButton(
                            onClick = onOpenFolderSync,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.SyncAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.cloud_scr_btn_open_sync))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OAuthFlowStatusBanner(
    state: OAuthUiFlowState,
    onDismiss: () -> Unit
) {
    when (state) {
        OAuthUiFlowState.Idle -> Unit
        is OAuthUiFlowState.AwaitingBrowserRedirect -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInBrowser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = stringResource(R.string.cloud_scr_oauth_waiting, stringResource(state.serviceId.displayNameRes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cloud_scr_oauth_cancel_cd))
                    }
                }
            }
        }
        is OAuthUiFlowState.ExchangingCode -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.cloud_scr_oauth_exchanging, stringResource(state.serviceId.displayNameRes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        is OAuthUiFlowState.Authorized -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = state.uiText?.asString() ?: state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_dismiss))
                    }
                }
            }
        }
        is OAuthUiFlowState.Failed -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    val svcName = state.serviceId?.let { stringResource(it.displayNameRes) }
                        ?: stringResource(R.string.cloud_scr_oauth_fallback_name)
                    Text(
                        text = stringResource(
                            R.string.cloud_scr_oauth_error_prefix,
                            svcName,
                            state.uiText?.asString() ?: state.errorMessage
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_dismiss))
                    }
                }
            }
        }
    }
}
