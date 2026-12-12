package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.remote.cloud.OAuthCloudServiceEditorFields
import com.danielsapps.suite1337.ui.remote.cloud.S3ObjectStorageEditorFields

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NetworkStorageServerFields(
    serviceId: RemoteServiceId,
    config: RemoteServiceConfig,
    settings: AppSettings,
    enabled: Boolean,
    tier1Url: String, onTier1UrlChange: (String) -> Unit,
    tier2Url: String, onTier2UrlChange: (String) -> Unit,
    username: String, onUsernameChange: (String) -> Unit,
    password: String, onPasswordChange: (String) -> Unit,
    apiKey: String, onApiKeyChange: (String) -> Unit,
    shareOrDomain: String, onShareOrDomainChange: (String) -> Unit,
    smbDomain: String, onSmbDomainChange: (String) -> Unit,
    remoteRootPath: String, onRemoteRootPathChange: (String) -> Unit,
    sshPrivateKeyPem: String, onSshPrivateKeyPemChange: (String) -> Unit,
    sshPrivateKeyPassphrase: String, onSshPrivateKeyPassphraseChange: (String) -> Unit,
    pinnedHostFingerprint: String, onPinnedHostFingerprintChange: (String) -> Unit,
    ftpsImplicitTls: Boolean, onFtpsImplicitTlsChange: (Boolean) -> Unit,
    useLegacySshKex: Boolean, onUseLegacySshKexChange: (Boolean) -> Unit,
    smbThumbPackEnabled: Boolean, onSmbThumbPackEnabledChange: (Boolean) -> Unit,
    smbWriteThumbPackToShare: Boolean, onSmbWriteThumbPackToShareChange: (Boolean) -> Unit,
    oauthRedirectUri: String,
    oauthClientId: String, onOAuthClientIdChange: (String) -> Unit,
    oauthClientSecret: String, onOAuthClientSecretChange: (String) -> Unit,
    oauthTenantId: String, onOAuthTenantIdChange: (String) -> Unit,
    oauthScopes: String, onOAuthScopesChange: (String) -> Unit,
    s3Region: String, onS3RegionChange: (String) -> Unit,
    s3BucketName: String, onS3BucketNameChange: (String) -> Unit,
    s3KeyPrefix: String, onS3KeyPrefixChange: (String) -> Unit,
    s3ForcePathStyle: Boolean, onS3ForcePathStyleChange: (Boolean) -> Unit,
    s3QuotaCapGibText: String, onS3QuotaCapGibTextChange: (String) -> Unit,
    s3SessionToken: String, onS3SessionTokenChange: (String) -> Unit,
    showSecret: Boolean, onToggleShowSecret: () -> Unit,
    nextcloudCapabilities: NextcloudCapabilities?,
    isNextcloudLoginPolling: Boolean,
    onStartNextcloudLoginFlow: ((RemoteServiceConfig) -> Unit)?,
    onCancelNextcloudLoginFlow: () -> Unit,
    onConnectNextcloudMusicSubsonic: ((RemoteServiceConfig) -> Unit)?,
    onOpenNextcloudNotes: (() -> Unit)?
) {
    val vis = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
    when (serviceId) {
        RemoteServiceId.SMB -> {
            OutlinedTextField(smbDomain, onSmbDomainChange, label = { Text(stringResource(R.string.onboarding_field_domain_workgroup)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(shareOrDomain, onShareOrDomainChange, label = { Text(stringResource(R.string.servers_smb_share_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_smb_root_subfolder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_smb_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_password)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.servers_smb_thumb_pack_enable), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                SuiteSwitch(smbThumbPackEnabled, onSmbThumbPackEnabledChange)
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.servers_smb_thumb_pack_write), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                SuiteSwitch(smbWriteThumbPackToShare, onSmbWriteThumbPackToShareChange)
            }
        }
        RemoteServiceId.SFTP -> {
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_sftp_root_path)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_sftp_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_sftp_password)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(sshPrivateKeyPem, onSshPrivateKeyPemChange, label = { Text(stringResource(R.string.servers_sftp_key_pem)) }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(sshPrivateKeyPassphrase, onSshPrivateKeyPassphraseChange, label = { Text(stringResource(R.string.servers_sftp_key_passphrase)) }, singleLine = true, visualTransformation = vis, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pinnedHostFingerprint, onPinnedHostFingerprintChange, label = { Text(stringResource(R.string.servers_sftp_pinned_host_key)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.servers_sftp_legacy_kex_title), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.servers_sftp_legacy_kex_desc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(useLegacySshKex, onUseLegacySshKexChange)
            }
        }
        RemoteServiceId.FTPS -> {
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_remote_root_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_password)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.servers_ftps_implicit_tls), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                SuiteSwitch(ftpsImplicitTls, onFtpsImplicitTlsChange)
            }
            OutlinedTextField(pinnedHostFingerprint, onPinnedHostFingerprintChange, label = { Text(stringResource(R.string.servers_pinned_tls_cert)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        RemoteServiceId.WEBDAV -> {
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_webdav_subfolder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_webdav_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_webdav_password)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_webdav_token)) }, singleLine = true, visualTransformation = vis, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pinnedHostFingerprint, onPinnedHostFingerprintChange, label = { Text(stringResource(R.string.servers_pinned_tls_cert)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        RemoteServiceId.NEXTCLOUD -> {
            val currentDraft = config.copy(isEnabled = enabled, tier1LocalUrl = tier1Url, tier2HostedUrl = tier2Url, remoteRootPath = remoteRootPath, username = username, password = password, apiKeyOrToken = apiKey, pinnedHostFingerprint = pinnedHostFingerprint)
            if (onStartNextcloudLoginFlow != null) {
                Text(stringResource(R.string.servers_nextcloud_login_flow_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { onStartNextcloudLoginFlow(currentDraft) }, enabled = !isNextcloudLoginPolling, modifier = Modifier.heightIn(min = 48.dp)) {
                        if (isNextcloudLoginPolling) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Icon(Icons.AutoMirrored.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  " + stringResource(if (isNextcloudLoginPolling) R.string.servers_nextcloud_login_polling else R.string.servers_nextcloud_login_flow_btn))
                    }
                    if (isNextcloudLoginPolling) {
                        OutlinedButton(onClick = onCancelNextcloudLoginFlow, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.servers_nextcloud_login_cancel)) }
                    }
                }
            }
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_nextcloud_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_nextcloud_app_password)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_nextcloud_subfolder)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pinnedHostFingerprint, onPinnedHostFingerprintChange, label = { Text(stringResource(R.string.servers_pinned_tls_cert)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.servers_nextcloud_revoke_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (nextcloudCapabilities != null) {
                Text(stringResource(R.string.servers_nextcloud_caps_title), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    buildList {
                        if (nextcloudCapabilities.supportsChunkingV2) add(R.string.servers_nextcloud_cap_chunking)
                        if (nextcloudCapabilities.filesSharingEnabled) add(R.string.servers_nextcloud_cap_sharing)
                        if (nextcloudCapabilities.trashbinEnabled) add(R.string.servers_nextcloud_cap_trashbin)
                        if (nextcloudCapabilities.versionsEnabled) add(R.string.servers_nextcloud_cap_versions)
                        if (nextcloudCapabilities.previewsEnabled) add(R.string.servers_nextcloud_cap_previews)
                        if (nextcloudCapabilities.activityEnabled) add(R.string.servers_nextcloud_cap_activity)
                        if (nextcloudCapabilities.notesEnabled) add(R.string.servers_nextcloud_cap_notes)
                        if (nextcloudCapabilities.musicSubsonicEnabled) add(R.string.servers_nextcloud_cap_music)
                        if (nextcloudCapabilities.taskProcessingEnabled) add(R.string.servers_nextcloud_cap_taskprocessing)
                    }.forEach { StatusBadgeChip(text = stringResource(it)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onConnectNextcloudMusicSubsonic != null && settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC)) {
                    OutlinedButton(onClick = { onConnectNextcloudMusicSubsonic(currentDraft) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.servers_nextcloud_connect_music_btn))
                    }
                }
                if (onOpenNextcloudNotes != null && settings.isFeatureVisible(AppFeature.NEXTCLOUD_NOTES) && currentDraft.hasSavedCredentials) {
                    OutlinedButton(onClick = onOpenNextcloudNotes, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.servers_nextcloud_open_notes_btn))
                    }
                }
            }
        }
        RemoteServiceId.GOOGLE_DRIVE, RemoteServiceId.DROPBOX, RemoteServiceId.ONEDRIVE, RemoteServiceId.BOX -> {
            OAuthCloudServiceEditorFields(
                serviceId = serviceId, redirectUri = oauthRedirectUri,
                oauthClientId = oauthClientId, onOAuthClientIdChange = onOAuthClientIdChange,
                oauthClientSecret = oauthClientSecret, onOAuthClientSecretChange = onOAuthClientSecretChange,
                oauthTenantId = oauthTenantId, onOAuthTenantIdChange = onOAuthTenantIdChange,
                oauthScopes = oauthScopes, onOAuthScopesChange = onOAuthScopesChange,
                manualBearerToken = apiKey, onManualBearerTokenChange = onApiKeyChange,
                oauthAccountLabel = config.oauthAccountEmailOrName, hasRefreshToken = config.refreshToken.isNotBlank(),
                accessTokenExpiresAtMs = config.accessTokenExpiresAtMs, showSecret = showSecret, onToggleShowSecret = onToggleShowSecret
            )
        }
        RemoteServiceId.S3 -> {
            S3ObjectStorageEditorFields(
                tier1Url = tier1Url, onTier1UrlChange = onTier1UrlChange, tier2Url = tier2Url, onTier2UrlChange = onTier2UrlChange,
                s3BucketName = s3BucketName, onS3BucketNameChange = onS3BucketNameChange,
                s3KeyPrefix = s3KeyPrefix, onS3KeyPrefixChange = onS3KeyPrefixChange,
                s3Region = s3Region, onS3RegionChange = onS3RegionChange,
                accessKeyId = username, onAccessKeyIdChange = onUsernameChange,
                secretAccessKey = password, onSecretAccessKeyChange = onPasswordChange,
                s3SessionToken = s3SessionToken, onS3SessionTokenChange = onS3SessionTokenChange,
                s3ForcePathStyle = s3ForcePathStyle, onS3ForcePathStyleChange = onS3ForcePathStyleChange,
                quotaCapGibText = s3QuotaCapGibText, onQuotaCapGibTextChange = onS3QuotaCapGibTextChange,
                pinnedHostFingerprint = pinnedHostFingerprint, onPinnedHostFingerprintChange = onPinnedHostFingerprintChange,
                showSecret = showSecret, onToggleShowSecret = onToggleShowSecret
            )
        }
        else -> Unit
    }
}
