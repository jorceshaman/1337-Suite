package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeStreamQuality
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NetworkMediaServerFields(
    serviceId: RemoteServiceId,
    config: RemoteServiceConfig,
    settings: AppSettings,
    username: String, onUsernameChange: (String) -> Unit,
    password: String, onPasswordChange: (String) -> Unit,
    apiKey: String, onApiKeyChange: (String) -> Unit,
    remoteRootPath: String, onRemoteRootPathChange: (String) -> Unit,
    customHeadersRaw: String, onCustomHeadersRawChange: (String) -> Unit,
    navidromeMusicFolderId: Int?, onNavidromeMusicFolderIdChange: (Int?) -> Unit,
    showSecret: Boolean, onToggleShowSecret: () -> Unit,
    buildDraftConfig: () -> RemoteServiceConfig,
    navidromeLockoutState: NavidromeAuthLockoutState,
    navidromeCapabilities: OpenSubsonicCapabilities,
    navidromeResolvedUser: String?,
    navidromeMusicFolders: List<NavidromeMusicFolder>,
    isLoadingNavidromeFolders: Boolean,
    onLoadNavidromeFolders: (RemoteServiceConfig) -> Unit,
    onManualRetryNavidromeAuth: (RemoteServiceConfig) -> Unit,
    onSetNavidromeWifiQuality: (String) -> Unit,
    onSetNavidromeRemoteQuality: (String) -> Unit,
    onSetStreamReadAheadBufferSec: (Int) -> Unit,
    onSetNavidromeOfflineCacheCapGb: (Int) -> Unit,
    jellyfinQuickConnectCode: String?,
    isJellyfinQuickConnectPolling: Boolean,
    isJellyfinSigningIn: Boolean,
    onSignInJellyfinByName: (RemoteServiceConfig, String, String) -> Unit,
    onStartJellyfinQuickConnect: (RemoteServiceConfig) -> Unit,
    onCancelJellyfinQuickConnect: () -> Unit,
    onSetJellyfinRemoteMaxBitrateMbps: (Int) -> Unit,
    onSetJellyfinRemoteMaxResolutionHeight: (Int) -> Unit,
    onSetJellyfinOfflineCacheCapGb: (Int) -> Unit,
    isAudiobookshelfSigningIn: Boolean,
    onSignInAudiobookshelf: (RemoteServiceConfig, String, String) -> Unit,
    onSetAudiobookshelfOfflineCacheCapGb: (Int) -> Unit
) {
    val vis = if (showSecret) VisualTransformation.None else PasswordVisualTransformation()
    when (serviceId) {
        RemoteServiceId.NAVIDROME -> {
            if (navidromeLockoutState.isTripped) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.navidrome_auth_paused_title, navidromeLockoutState.errorCode ?: 40), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.navidrome_auth_paused_body), style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { onManualRetryNavidromeAuth(buildDraftConfig()) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.navidrome_btn_update_creds_retry)) }
                    }
                }
            }
            if (!navidromeResolvedUser.isNullOrBlank()) {
                Text(stringResource(R.string.servers_navidrome_token_user, navidromeResolvedUser), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            val extNames = navidromeCapabilities.summaryNames()
            if (navidromeCapabilities.probedAtMs > 0L) {
                Text(
                    text = if (extNames.isEmpty()) stringResource(R.string.servers_navidrome_extensions_none)
                    else stringResource(R.string.servers_navidrome_extensions_summary, extNames.joinToString(", ")),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_navidrome_api_key_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_navidrome_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_navidrome_password_label)) }, singleLine = true, visualTransformation = vis, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(customHeadersRaw, onCustomHeadersRawChange, label = { Text(stringResource(R.string.servers_navidrome_custom_headers_label)) }, placeholder = { Text(stringResource(R.string.servers_navidrome_custom_headers_hint)) }, minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth())

            val folderOptions: List<Int?> = listOf(null) + navidromeMusicFolders.map { it.id }
            val folderLabels = buildMap<Int?, String> {
                put(null, stringResource(R.string.servers_navidrome_music_folder_all))
                navidromeMusicFolders.forEach { put(it.id, stringResource(R.string.servers_navidrome_music_folder_option, it.name, it.id)) }
            }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_navidrome_music_folder_title),
                subtitle = stringResource(R.string.servers_navidrome_music_folder_header),
                options = folderOptions,
                selectedOption = folderOptions.firstOrNull { it == navidromeMusicFolderId },
                optionLabel = { folderLabels[it] ?: it?.toString().orEmpty() },
                onOptionSelected = onNavidromeMusicFolderIdChange
            )
            OutlinedButton(onClick = { onLoadNavidromeFolders(buildDraftConfig()) }, enabled = !isLoadingNavidromeFolders, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (isLoadingNavidromeFolders) R.string.servers_navidrome_loading_folders else R.string.servers_navidrome_load_folders))
            }
            val qualityLabels = NavidromeStreamQuality.entries.associateWith { stringResource(it.labelRes) }
            val wifiQ = NavidromeStreamQuality.entries.firstOrNull { it.name.equals(settings.navidromeWifiStreamQuality, true) } ?: NavidromeStreamQuality.ORIGINAL
            val remoteQ = NavidromeStreamQuality.entries.firstOrNull { it.name.equals(settings.navidromeRemoteStreamQuality, true) } ?: NavidromeStreamQuality.OPUS_128K
            SettingsDropdownRow(stringResource(R.string.servers_navidrome_wifi_quality_label), NavidromeStreamQuality.entries, wifiQ, { qualityLabels[it] ?: it.name }, { onSetNavidromeWifiQuality(it.name) })
            SettingsDropdownRow(stringResource(R.string.servers_navidrome_remote_quality_label), NavidromeStreamQuality.entries, remoteQ, { qualityLabels[it] ?: it.name }, { onSetNavidromeRemoteQuality(it.name) })
            val bufOpts = if (settings.streamReadAheadBufferSec == 120) listOf(5, 15, 30, 60, 120) else listOf(5, 15, 30, 60)
            val bufLabels = bufOpts.associateWith { stringResource(R.string.servers_navidrome_buffer_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_navidrome_buffer_label, settings.streamReadAheadBufferSec), bufOpts, bufOpts.firstOrNull { it == settings.streamReadAheadBufferSec } ?: 30, { bufLabels[it] ?: "${it}s" }, onSetStreamReadAheadBufferSec)
            val navCapOpts = listOf(1, 2, 5, 10, 20, 50)
            val navCapLabels = navCapOpts.associateWith { stringResource(R.string.servers_navidrome_cache_cap_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_navidrome_cache_cap_label, settings.navidromeOfflineCacheCapGb), navCapOpts, navCapOpts.firstOrNull { it == settings.navidromeOfflineCacheCapGb } ?: 5, { navCapLabels[it] ?: "${it} GB" }, onSetNavidromeOfflineCacheCapGb)
        }
        RemoteServiceId.JELLYFIN -> {
            if (config.username.isNotBlank() && config.apiKeyOrToken.isNotBlank()) {
                Text(stringResource(R.string.servers_jellyfin_signed_in_user, config.username), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (!jellyfinQuickConnectCode.isNullOrBlank()) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.servers_jellyfin_quickconnect_code, jellyfinQuickConnectCode), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(12.dp))
                }
            }
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_jellyfin_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_jellyfin_password_label)) }, singleLine = true, visualTransformation = vis, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSignInJellyfinByName(buildDraftConfig(), username, password) }, enabled = !isJellyfinSigningIn && !isJellyfinQuickConnectPolling, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.servers_jellyfin_signin_btn))
                }
                if (isJellyfinQuickConnectPolling) {
                    OutlinedButton(onClick = onCancelJellyfinQuickConnect, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.servers_jellyfin_quickconnect_cancel)) }
                } else {
                    OutlinedButton(onClick = { onStartJellyfinQuickConnect(buildDraftConfig()) }, enabled = !isJellyfinSigningIn, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.servers_jellyfin_quickconnect_btn)) }
                }
            }
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_jellyfin_token_label)) }, singleLine = true, visualTransformation = vis, modifier = Modifier.fillMaxWidth())
            val bitrateOpts = listOf(2, 4, 8, 12, 20, 40)
            val bitrateLabels = bitrateOpts.associateWith { stringResource(R.string.servers_jellyfin_bitrate_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_jellyfin_remote_bitrate_label, settings.jellyfinRemoteMaxBitrateMbps), bitrateOpts, bitrateOpts.firstOrNull { it == settings.jellyfinRemoteMaxBitrateMbps } ?: 8, { bitrateLabels[it] ?: "${it} Mbps" }, onSetJellyfinRemoteMaxBitrateMbps)
            val resOpts = listOf(480, 720, 1080, 2160)
            val resLabels = resOpts.associateWith { stringResource(R.string.servers_jellyfin_res_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_jellyfin_remote_res_label, settings.jellyfinRemoteMaxResolutionHeight), resOpts, resOpts.firstOrNull { it == settings.jellyfinRemoteMaxResolutionHeight } ?: 1080, { resLabels[it] ?: "${it}p" }, onSetJellyfinRemoteMaxResolutionHeight)
            val jfCapOpts = listOf(2, 5, 10, 20, 50)
            val jfCapLabels = jfCapOpts.associateWith { stringResource(R.string.servers_jellyfin_cache_cap_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_jellyfin_cache_cap_label, settings.jellyfinOfflineCacheCapGb), jfCapOpts, jfCapOpts.firstOrNull { it == settings.jellyfinOfflineCacheCapGb } ?: 10, { jfCapLabels[it] ?: "${it} GB" }, onSetJellyfinOfflineCacheCapGb)
        }
        RemoteServiceId.AUDIOBOOKSHELF -> {
            if (config.username.isNotBlank() && config.apiKeyOrToken.isNotBlank()) {
                Text(stringResource(R.string.servers_abs_signed_in_user, config.username), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_abs_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_abs_password_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            Button(onClick = { onSignInAudiobookshelf(buildDraftConfig(), username, password) }, enabled = !isAudiobookshelfSigningIn, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (isAudiobookshelfSigningIn) R.string.servers_abs_signing_in else R.string.servers_abs_signin_btn))
            }
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_abs_token_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            val absCapOpts = listOf(2, 5, 10, 20, 50, 100)
            val absCapLabels = absCapOpts.associateWith { stringResource(R.string.servers_abs_cache_cap_chip, it) }
            SettingsDropdownRow(stringResource(R.string.servers_abs_cache_cap_label, settings.audiobookshelfOfflineCacheCapGb), absCapOpts, absCapOpts.firstOrNull { it == settings.audiobookshelfOfflineCacheCapGb } ?: 10, { absCapLabels[it] ?: "${it} GB" }, onSetAudiobookshelfOfflineCacheCapGb)
        }
        RemoteServiceId.PAPERLESS_NGX -> {
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_paperless_token_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_paperless_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_paperless_password_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
        }
        RemoteServiceId.OPDS -> {
            val presetOpts = listOf("/api/opds", "/opds/v1.2/catalog", "/opds", "")
            val presetLabels = mapOf(
                "/api/opds" to stringResource(R.string.servers_opds_preset_kavita),
                "/opds/v1.2/catalog" to stringResource(R.string.servers_opds_preset_komga),
                "/opds" to stringResource(R.string.servers_opds_preset_calibre),
                "" to stringResource(R.string.servers_opds_preset_custom)
            )
            val selectedPreset = presetOpts.firstOrNull { it.isNotEmpty() && it == remoteRootPath.trim() } ?: ""
            SettingsDropdownRow(
                title = stringResource(R.string.settings_opds_preset_title),
                subtitle = stringResource(R.string.servers_opds_preset_label),
                options = presetOpts,
                selectedOption = selectedPreset,
                optionLabel = { presetLabels[it] ?: it },
                onOptionSelected = { onRemoteRootPathChange(it) }
            )
            OutlinedTextField(remoteRootPath, onRemoteRootPathChange, label = { Text(stringResource(R.string.servers_opds_feed_path_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(R.string.servers_opds_api_key_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, onUsernameChange, label = { Text(stringResource(R.string.servers_opds_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, onPasswordChange, label = { Text(stringResource(R.string.servers_opds_password_label)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_password_visibility)) } },
                modifier = Modifier.fillMaxWidth())
        }
        else -> {
            val labelRes = when (serviceId) {
                RemoteServiceId.GOOGLE_DRIVE -> R.string.servers_oauth_bearer_label
                RemoteServiceId.GEMINI_CLOUD -> R.string.servers_gemini_api_key_label
                RemoteServiceId.SELF_HOSTED_LLM -> R.string.servers_self_hosted_llm_key_label
                RemoteServiceId.OPENAI_COMPATIBLE -> R.string.servers_openai_byok_key_label
                else -> R.string.servers_generic_api_key_label
            }
            OutlinedTextField(apiKey, onApiKeyChange, label = { Text(stringResource(labelRes)) }, singleLine = true, visualTransformation = vis,
                trailingIcon = { IconButton(onClick = onToggleShowSecret) { Icon(if (showSecret) Icons.Default.VisibilityOff else Icons.Default.Visibility, stringResource(R.string.common_toggle_secret_visibility)) } },
                modifier = Modifier.fillMaxWidth())
        }
    }
}
