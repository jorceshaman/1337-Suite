package com.danielsapps.suite1337.ui.remote.cloud

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.remote.s3.S3ProviderPreset
import com.danielsapps.suite1337.ui.activity.ServiceQuotaCard
import com.danielsapps.suite1337.ui.settings.displayNameRes
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.settings.subtitleRes
import java.text.DateFormat
import java.util.Date

private const val GIB_BYTES = 1024L * 1024L * 1024L

internal fun copyRedirectUriToClipboard(context: Context, redirectUri: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.cloud_scr_s3_redirect_label), redirectUri))
    Toast.makeText(
        context,
        context.getString(R.string.cloud_oauth_copied_redirect, redirectUri),
        Toast.LENGTH_SHORT
    ).show()
}

@Composable
fun OAuthCloudServiceEditorFields(
    serviceId: RemoteServiceId,
    redirectUri: String,
    oauthClientId: String,
    onOAuthClientIdChange: (String) -> Unit,
    oauthClientSecret: String,
    onOAuthClientSecretChange: (String) -> Unit,
    oauthTenantId: String,
    onOAuthTenantIdChange: (String) -> Unit,
    oauthScopes: String,
    onOAuthScopesChange: (String) -> Unit,
    manualBearerToken: String,
    onManualBearerTokenChange: (String) -> Unit,
    oauthAccountLabel: String,
    hasRefreshToken: Boolean,
    accessTokenExpiresAtMs: Long,
    showSecret: Boolean,
    onToggleShowSecret: () -> Unit
) {
    val context = LocalContext.current
    val providerSpec = remember(serviceId, oauthTenantId) {
        OAuthProviderSpec.forService(
            serviceId = serviceId,
            config = RemoteServiceConfig(serviceId = serviceId, oauthTenantId = oauthTenantId)
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AccountCircle,
                    contentDescription = null,
                    tint = if (oauthAccountLabel.isNotBlank() || hasRefreshToken) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            oauthAccountLabel.isNotBlank() ->
                                stringResource(R.string.cloud_oauth_signed_in_as, oauthAccountLabel)
                            hasRefreshToken ->
                                stringResource(R.string.cloud_oauth_authorized_refresh)
                            manualBearerToken.isNotBlank() ->
                                stringResource(R.string.cloud_oauth_manual_bearer)
                            else ->
                                stringResource(R.string.cloud_oauth_not_signed_in)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                    val expirySummary = when {
                        accessTokenExpiresAtMs > 0L -> {
                            val formatted = remember(accessTokenExpiresAtMs) {
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                    .format(Date(accessTokenExpiresAtMs))
                            }
                            stringResource(
                                if (hasRefreshToken) {
                                    R.string.cloud_oauth_expires_auto_refresh
                                } else {
                                    R.string.cloud_oauth_expires
                                },
                                formatted
                            )
                        }
                        hasRefreshToken -> stringResource(R.string.cloud_oauth_auto_refresh_enabled)
                        else -> stringResource(R.string.cloud_oauth_pkce_note)
                    }
                    Text(
                        text = expirySummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cloud_oauth_redirect_uri_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = redirectUri,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
                IconButton(onClick = { copyRedirectUriToClipboard(context, redirectUri) }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.cloud_oauth_copy_redirect))
                }
            }
        }

        OutlinedTextField(
            value = oauthClientId,
            onValueChange = onOAuthClientIdChange,
            label = {
                Text(stringResource(R.string.cloud_oauth_client_id, stringResource(serviceId.displayNameRes)))
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = oauthClientSecret,
            onValueChange = onOAuthClientSecretChange,
            label = { Text(stringResource(R.string.cloud_oauth_client_secret)) },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = onToggleShowSecret) {
                    Icon(
                        imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = stringResource(R.string.common_toggle_secret_visibility)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (serviceId == RemoteServiceId.ONEDRIVE) {
            OutlinedTextField(
                value = oauthTenantId,
                onValueChange = onOAuthTenantIdChange,
                label = { Text(stringResource(R.string.cloud_oauth_tenant_id)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        OutlinedTextField(
            value = oauthScopes,
            onValueChange = onOAuthScopesChange,
            label = { Text(stringResource(R.string.cloud_oauth_scopes)) },
            placeholder = { Text(providerSpec.defaultScopes) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = manualBearerToken,
            onValueChange = onManualBearerTokenChange,
            label = { Text(stringResource(R.string.cloud_oauth_access_token)) },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun S3ObjectStorageEditorFields(
    tier1Url: String,
    onTier1UrlChange: (String) -> Unit,
    tier2Url: String,
    onTier2UrlChange: (String) -> Unit,
    s3BucketName: String,
    onS3BucketNameChange: (String) -> Unit,
    s3KeyPrefix: String,
    onS3KeyPrefixChange: (String) -> Unit,
    s3Region: String,
    onS3RegionChange: (String) -> Unit,
    accessKeyId: String,
    onAccessKeyIdChange: (String) -> Unit,
    secretAccessKey: String,
    onSecretAccessKeyChange: (String) -> Unit,
    s3SessionToken: String,
    onS3SessionTokenChange: (String) -> Unit,
    s3ForcePathStyle: Boolean,
    onS3ForcePathStyleChange: (Boolean) -> Unit,
    quotaCapGibText: String,
    onQuotaCapGibTextChange: (String) -> Unit,
    pinnedHostFingerprint: String,
    onPinnedHostFingerprintChange: (String) -> Unit,
    showSecret: Boolean,
    onToggleShowSecret: () -> Unit
) {
    var selectedPreset by remember { mutableStateOf<S3ProviderPreset?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.s3_presets_title),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            S3ProviderPreset.entries.forEach { preset ->
                FilterChip(
                    selected = selectedPreset == preset,
                    onClick = {
                        selectedPreset = preset
                        onS3RegionChange(preset.defaultRegion)
                        onS3ForcePathStyleChange(preset.forcePathStyle)
                        if (preset == S3ProviderPreset.MINIO) {
                            if (tier1Url.isBlank()) onTier1UrlChange(preset.endpointHint)
                        } else if (tier2Url.isBlank() || tier2Url.contains("<account-id>")) {
                            onTier2UrlChange(preset.endpointHint)
                        }
                    },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        var showS3LanScan by remember { mutableStateOf(false) }
        if (showS3LanScan) {
            com.danielsapps.suite1337.ui.remote.onboarding.LanScanDiscoverySheet(
                serviceId = RemoteServiceId.S3,
                currentServerInput = tier1Url,
                onServerSelected = { discovered ->
                    val norm = com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalize(
                        serviceId = RemoteServiceId.S3,
                        rawInput = discovered.host,
                        tier = 1,
                        customPortOverride = discovered.port.takeIf { it > 0 }
                    )
                    onTier1UrlChange(if (norm.isValid) norm.normalizedUrl else discovered.host)
                    showS3LanScan = false
                },
                onDismiss = { showS3LanScan = false }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = tier1Url,
                onValueChange = onTier1UrlChange,
                label = { Text(stringResource(R.string.s3_local_endpoint)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = { showS3LanScan = true },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.onboarding_btn_scan))
            }
        }
        val s3Preview = remember(tier1Url) {
            if (tier1Url.isBlank()) null
            else com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalize(
                serviceId = RemoteServiceId.S3,
                rawInput = tier1Url,
                tier = 1
            ).takeIf { it.isValid }
        }
        if (s3Preview != null) {
            com.danielsapps.suite1337.ui.components.StatusBadgeChip(
                text = stringResource(R.string.onboarding_preview_prefix, s3Preview.displayPreviewUrl),
                maxLines = 2
            )
        }
        OutlinedTextField(
            value = tier2Url,
            onValueChange = onTier2UrlChange,
            label = { Text(stringResource(R.string.s3_remote_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = s3BucketName,
                onValueChange = onS3BucketNameChange,
                label = { Text(stringResource(R.string.s3_bucket_name)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = s3Region,
                onValueChange = onS3RegionChange,
                label = { Text(stringResource(R.string.s3_region)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = s3KeyPrefix,
                onValueChange = onS3KeyPrefixChange,
                label = { Text(stringResource(R.string.s3_key_prefix)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = quotaCapGibText,
                onValueChange = { onQuotaCapGibTextChange(it.filter(Char::isDigit)) },
                label = { Text(stringResource(R.string.s3_quota_cap_gib)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedTextField(
            value = accessKeyId,
            onValueChange = onAccessKeyIdChange,
            label = { Text(stringResource(R.string.s3_access_key_id)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = secretAccessKey,
            onValueChange = onSecretAccessKeyChange,
            label = { Text(stringResource(R.string.s3_secret_access_key)) },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = onToggleShowSecret) {
                    Icon(
                        imageVector = if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = stringResource(R.string.common_toggle_secret_visibility)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s3SessionToken,
            onValueChange = onS3SessionTokenChange,
            label = { Text(stringResource(R.string.s3_session_token)) },
            singleLine = true,
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.s3_force_path_style),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            SuiteSwitch(
                checked = s3ForcePathStyle,
                onCheckedChange = onS3ForcePathStyleChange
            )
        }
        OutlinedTextField(
            value = pinnedHostFingerprint,
            onValueChange = onPinnedHostFingerprintChange,
            label = { Text(stringResource(R.string.servers_pinned_tls_cert)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OAuthCloudAccountCard(
    config: RemoteServiceConfig,
    endpointSnapshot: EndpointResolutionSnapshot?,
    quotaSnapshot: ServiceQuotaSnapshot?,
    diagnosticReport: TwoTierDiagnosticReport?,
    redirectUri: String,
    isTesting: Boolean,
    onSave: (RemoteServiceConfig) -> Unit,
    onSignInPkce: (RemoteServiceConfig) -> Unit,
    onRefreshQuota: () -> Unit,
    onTestConnection: (RemoteServiceConfig) -> Unit,
    onOpenInExplorer: (() -> Unit)?,
    onDisconnectRevoke: (clearClientCredentials: Boolean) -> Unit
) {
    var expanded by remember(config.serviceId) { mutableStateOf(config.hasSavedCredentials) }
    var enabled by remember(config.serviceId, config.isEnabled) { mutableStateOf(config.isEnabled) }
    var clientId by remember(config.serviceId, config.oauthClientId) { mutableStateOf(config.oauthClientId) }
    var clientSecret by remember(config.serviceId, config.oauthClientSecret) { mutableStateOf(config.oauthClientSecret) }
    var tenantId by remember(config.serviceId, config.oauthTenantId) { mutableStateOf(config.oauthTenantId) }
    var scopes by remember(config.serviceId, config.oauthScopes) { mutableStateOf(config.oauthScopes) }
    var manualToken by remember(config.serviceId, config.apiKeyOrToken) { mutableStateOf(config.apiKeyOrToken) }
    var showSecret by remember(config.serviceId) { mutableStateOf(false) }

    fun buildDraft(): RemoteServiceConfig = config.copy(
        isEnabled = enabled,
        oauthClientId = clientId,
        oauthClientSecret = clientSecret,
        oauthTenantId = tenantId,
        oauthScopes = scopes,
        apiKeyOrToken = manualToken
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudQueue,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(config.serviceId.displayNameRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val summary = when {
                        !config.isEnabled -> stringResource(R.string.cloud_scr_card_disabled)
                        config.oauthAccountEmailOrName.isNotBlank() ->
                            stringResource(R.string.cloud_hub_connected_account, config.oauthAccountEmailOrName)
                        config.hasSavedCredentials -> stringResource(R.string.cloud_hub_authorized_encrypted)
                        else -> stringResource(config.serviceId.subtitleRes)
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand)
                )
            }

            if (quotaSnapshot != null) {
                ServiceQuotaCard(
                    snapshot = quotaSnapshot,
                    onRetryNow = onRefreshQuota,
                    onRecheckLocalIp = onRefreshQuota,
                    compact = true
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_scr_enable_named, stringResource(config.serviceId.displayNameRes)),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        SuiteSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }

                    OAuthCloudServiceEditorFields(
                        serviceId = config.serviceId,
                        redirectUri = redirectUri,
                        oauthClientId = clientId,
                        onOAuthClientIdChange = { clientId = it },
                        oauthClientSecret = clientSecret,
                        onOAuthClientSecretChange = { clientSecret = it },
                        oauthTenantId = tenantId,
                        onOAuthTenantIdChange = { tenantId = it },
                        oauthScopes = scopes,
                        onOAuthScopesChange = { scopes = it },
                        manualBearerToken = manualToken,
                        onManualBearerTokenChange = { manualToken = it },
                        oauthAccountLabel = config.oauthAccountEmailOrName,
                        hasRefreshToken = config.refreshToken.isNotBlank(),
                        accessTokenExpiresAtMs = config.accessTokenExpiresAtMs,
                        showSecret = showSecret,
                        onToggleShowSecret = { showSecret = !showSecret }
                    )

                    DiagnosticSummaryBox(report = diagnosticReport, endpointSnapshot = endpointSnapshot)

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onSignInPkce(buildDraft().copy(isEnabled = true)) },
                            enabled = clientId.isNotBlank(),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                "  " + stringResource(
                                    if (config.hasSavedCredentials) R.string.cloud_scr_oauth_reauth else R.string.cloud_scr_oauth_signin
                                )
                            )
                        }
                        OutlinedButton(
                            onClick = { onSave(buildDraft()) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.servers_save_encrypted))
                        }
                        if (config.isEnabled && config.hasSavedCredentials && onOpenInExplorer != null) {
                            OutlinedButton(
                                onClick = onOpenInExplorer,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.cloud_hub_open_in_explorer))
                            }
                            OutlinedButton(
                                onClick = onRefreshQuota,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.cloud_hub_refresh_quota))
                            }
                        }
                        OutlinedButton(
                            onClick = { onTestConnection(buildDraft()) },
                            enabled = !isTesting,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("  " + stringResource(R.string.servers_testing))
                            } else {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.servers_test_connection))
                            }
                        }
                        if (config.hasSavedCredentials) {
                            TextButton(
                                onClick = { onDisconnectRevoke(false) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.common_disconnect))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun S3ObjectStorageCard(
    config: RemoteServiceConfig,
    endpointSnapshot: EndpointResolutionSnapshot?,
    quotaSnapshot: ServiceQuotaSnapshot?,
    diagnosticReport: TwoTierDiagnosticReport?,
    isTesting: Boolean,
    onSave: (RemoteServiceConfig) -> Unit,
    onTestConnection: (RemoteServiceConfig) -> Unit,
    onRetryNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    onOpenInExplorer: (() -> Unit)?,
    onClearCredentials: () -> Unit
) {
    var expanded by remember(config.serviceId) { mutableStateOf(true) }
    var enabled by remember(config.serviceId, config.isEnabled) { mutableStateOf(config.isEnabled) }
    var tier1Url by remember(config.serviceId, config.tier1LocalUrl) { mutableStateOf(config.tier1LocalUrl) }
    var tier2Url by remember(config.serviceId, config.tier2HostedUrl) { mutableStateOf(config.tier2HostedUrl) }
    var bucketName by remember(config.serviceId, config.s3BucketName, config.domainOrShare) {
        mutableStateOf(config.effectiveS3Bucket)
    }
    var keyPrefix by remember(config.serviceId, config.s3KeyPrefix, config.remoteRootPath) {
        mutableStateOf(config.effectiveS3Prefix)
    }
    var region by remember(config.serviceId, config.s3Region) { mutableStateOf(config.s3Region) }
    var accessKeyId by remember(config.serviceId, config.username, config.apiKeyOrToken) {
        mutableStateOf(config.effectiveS3AccessKey)
    }
    var secretKey by remember(config.serviceId, config.password) { mutableStateOf(config.password) }
    var sessionToken by remember(config.serviceId, config.s3SessionToken) { mutableStateOf(config.s3SessionToken) }
    var forcePathStyle by remember(config.serviceId, config.s3ForcePathStyle) {
        mutableStateOf(config.s3ForcePathStyle)
    }
    var quotaCapGibText by remember(config.serviceId, config.s3QuotaLimitBytes) {
        mutableStateOf(
            if (config.s3QuotaLimitBytes > 0L) (config.s3QuotaLimitBytes / GIB_BYTES).coerceAtLeast(1L).toString()
            else ""
        )
    }
    var pinnedFp by remember(config.serviceId, config.pinnedHostFingerprint) {
        mutableStateOf(config.pinnedHostFingerprint)
    }
    var showSecret by remember(config.serviceId) { mutableStateOf(false) }

    fun buildDraft(): RemoteServiceConfig {
        val gib = quotaCapGibText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalizeConfig(
            config.copy(
                isEnabled = enabled,
                tier1LocalUrl = tier1Url,
                tier2HostedUrl = tier2Url,
                username = accessKeyId,
                password = secretKey,
                domainOrShare = bucketName,
                remoteRootPath = keyPrefix,
                pinnedHostFingerprint = pinnedFp,
                s3Region = region,
                s3BucketName = bucketName,
                s3KeyPrefix = keyPrefix,
                s3ForcePathStyle = forcePathStyle,
                s3QuotaLimitBytes = gib * GIB_BYTES,
                s3SessionToken = sessionToken
            )
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(config.serviceId.displayNameRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val summary = when {
                        !config.isEnabled -> stringResource(R.string.cloud_scr_card_disabled)
                        config.effectiveS3Bucket.isNotBlank() && config.hasSavedCredentials -> {
                            val bucketPath = if (config.effectiveS3Prefix.isNotBlank()) {
                                stringResource(
                                    R.string.cloud_scr_s3_bucket_prefix,
                                    config.effectiveS3Bucket,
                                    config.effectiveS3Prefix
                                )
                            } else {
                                config.effectiveS3Bucket
                            }
                            val stateText = endpointSnapshot?.state?.let { stringResource(it.labelRes) }
                                ?: stringResource(R.string.cloud_hub_s3_configured_fallback)
                            stringResource(R.string.cloud_hub_s3_bucket_summary, bucketPath, stateText)
                        }
                        else -> stringResource(config.serviceId.subtitleRes)
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand)
                )
            }

            if (quotaSnapshot != null) {
                ServiceQuotaCard(
                    snapshot = quotaSnapshot,
                    onRetryNow = onRetryNow,
                    onRecheckLocalIp = onRecheckLocalIp,
                    compact = true
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_hub_enable_s3),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        SuiteSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }

                    S3ObjectStorageEditorFields(
                        tier1Url = tier1Url,
                        onTier1UrlChange = { tier1Url = it },
                        tier2Url = tier2Url,
                        onTier2UrlChange = { tier2Url = it },
                        s3BucketName = bucketName,
                        onS3BucketNameChange = { bucketName = it },
                        s3KeyPrefix = keyPrefix,
                        onS3KeyPrefixChange = { keyPrefix = it },
                        s3Region = region,
                        onS3RegionChange = { region = it },
                        accessKeyId = accessKeyId,
                        onAccessKeyIdChange = { accessKeyId = it },
                        secretAccessKey = secretKey,
                        onSecretAccessKeyChange = { secretKey = it },
                        s3SessionToken = sessionToken,
                        onS3SessionTokenChange = { sessionToken = it },
                        s3ForcePathStyle = forcePathStyle,
                        onS3ForcePathStyleChange = { forcePathStyle = it },
                        quotaCapGibText = quotaCapGibText,
                        onQuotaCapGibTextChange = { quotaCapGibText = it },
                        pinnedHostFingerprint = pinnedFp,
                        onPinnedHostFingerprintChange = { pinnedFp = it },
                        showSecret = showSecret,
                        onToggleShowSecret = { showSecret = !showSecret }
                    )

                    DiagnosticSummaryBox(report = diagnosticReport, endpointSnapshot = endpointSnapshot)

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onSave(buildDraft()) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.servers_save_encrypted))
                        }
                        OutlinedButton(
                            onClick = { onTestConnection(buildDraft()) },
                            enabled = !isTesting,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("  " + stringResource(R.string.servers_testing))
                            } else {
                                Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.cloud_hub_test_s3))
                            }
                        }
                        if (config.isEnabled && config.hasSavedCredentials && onOpenInExplorer != null) {
                            OutlinedButton(
                                onClick = onOpenInExplorer,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.cloud_hub_open_in_explorer))
                            }
                        }
                        if (endpointSnapshot?.state == TwoTierConnectionState.UNREACHABLE && config.hasAnyEndpoint) {
                            OutlinedButton(onClick = onRetryNow, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.common_retry_now))
                            }
                        }
                        if (endpointSnapshot?.state == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && config.hasTier1Endpoint) {
                            OutlinedButton(onClick = onRecheckLocalIp, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.servers_recheck_local_ip))
                            }
                        }
                        if (config.hasSavedCredentials || config.hasAnyEndpoint) {
                            TextButton(onClick = onClearCredentials, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.common_clear))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticSummaryBox(
    report: TwoTierDiagnosticReport?,
    endpointSnapshot: EndpointResolutionSnapshot?
) {
    if (report != null) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.servers_diag_result, stringResource(report.resolvedState.labelRes)),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                report.tier1Outcome?.let { t1 ->
                    val statusWord = stringResource(if (t1.reachable) R.string.servers_diag_ok else R.string.servers_diag_fail)
                    Text(
                        text = stringResource(R.string.servers_diag_local, statusWord, t1.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (t1.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
                report.tier2Outcome?.let { t2 ->
                    val statusWord = stringResource(if (t2.reachable) R.string.servers_diag_ok else R.string.servers_diag_fail)
                    Text(
                        text = stringResource(R.string.servers_diag_remote, statusWord, t2.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (t2.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    } else if (endpointSnapshot != null && endpointSnapshot.lastResolvedAtMs > 0L) {
        Text(
            text = stringResource(
                R.string.cloud_hub_status_pair,
                stringResource(endpointSnapshot.state.labelRes),
                endpointSnapshot.statusMessage.orEmpty()
            ),
            style = MaterialTheme.typography.labelSmall,
            color = if (endpointSnapshot.state == TwoTierConnectionState.UNREACHABLE) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}
