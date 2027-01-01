package com.danielsapps.suite1337.ui.explorer.host

import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanServerState
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerTileService
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.explorer.labelRes
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostScopedFolderCard(
    state: DeviceHostServerUiState,
    onPickFolder: () -> Unit,
    onSelectPreset: (String) -> Unit,
    onOpenHostedFolderInExplorer: ((String) -> Unit)?,
    onSetReadOnly: (Boolean) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.lan_host_root_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.lan_host_root_active_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = state.effectiveSharedRootPath,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.rootPresets.forEach { preset ->
                    FilterChip(
                        selected = state.effectiveSharedRootPath == preset.path,
                        onClick = { onSelectPreset(preset.path) },
                        label = { Text(preset.label.asString()) }
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onPickFolder,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.lan_host_choose_folder))
                }
                if (onOpenHostedFolderInExplorer != null && state.effectiveSharedRootPath.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onOpenHostedFolderInExplorer(state.effectiveSharedRootPath) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.lan_host_open_explorer))
                    }
                }
            }

            Text(
                text = stringResource(R.string.lan_host_privacy_guard_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            HostSwitchRow(
                title = stringResource(R.string.lan_host_readonly_title),
                subtitle = if (state.settings.lanServerReadOnly) {
                    stringResource(R.string.lan_host_readonly_on)
                } else {
                    stringResource(R.string.lan_host_readonly_off)
                },
                checked = state.settings.lanServerReadOnly,
                onCheckedChange = onSetReadOnly
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostCredentialsCard(
    state: DeviceHostServerUiState,
    onSaveCredentials: (String, String) -> Unit,
    onRandomizePassword: () -> Unit,
    onCopyToClipboard: (String, String) -> Unit,
    onRequestAnonymousEnable: () -> Unit,
    onDisableAnonymous: () -> Unit
) {
    var usernameDraft by remember(state.credentials.username) { mutableStateOf(state.credentials.username) }
    var passwordDraft by remember(state.credentials.password) { mutableStateOf(state.credentials.password) }
    var showPassword by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.lan_host_creds_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedTextField(
                value = usernameDraft,
                onValueChange = { usernameDraft = it },
                label = { Text(stringResource(R.string.lan_host_username_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            val passwordClipLabel = stringResource(R.string.lan_host_password_clip_label)
            OutlinedTextField(
                value = passwordDraft,
                onValueChange = { passwordDraft = it },
                label = { Text(stringResource(R.string.lan_host_password_label)) },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Row {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.common_toggle_password_visibility)
                            )
                        }
                        IconButton(onClick = { onCopyToClipboard(passwordClipLabel, passwordDraft) }) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.lan_host_cd_copy_password)
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = { onSaveCredentials(usernameDraft, passwordDraft) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.lan_host_btn_save_creds))
                }
                OutlinedButton(
                    onClick = onRandomizePassword,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Casino, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.lan_host_btn_random_pass))
                }
            }

            HorizontalDivider()

            HostSwitchRow(
                title = stringResource(R.string.lan_host_anon_title),
                subtitle = stringResource(R.string.lan_host_anon_sub),
                checked = state.settings.lanServerAllowAnonymousRead,
                onCheckedChange = { wantEnable ->
                    if (wantEnable) onRequestAnonymousEnable() else onDisableAnonymous()
                }
            )

            if (state.settings.lanServerAllowAnonymousRead) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(
                                R.string.lan_host_anon_warning_banner,
                                state.effectiveSharedRootPath
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostProtocolsAndPortsCard(
    state: DeviceHostServerUiState,
    viewModel: DeviceHostServerViewModel
) {
    val context = LocalContext.current
    var ftpPortDraft by remember(state.settings.lanServerFtpPort) { mutableStateOf(state.settings.lanServerFtpPort.toString()) }
    var davPortDraft by remember(state.settings.lanServerWebDavPort) { mutableStateOf(state.settings.lanServerWebDavPort.toString()) }
    var smbPortDraft by remember(state.settings.lanServerSmbPort) { mutableStateOf(state.settings.lanServerSmbPort.toString()) }
    var smbShareDraft by remember(state.settings.lanServerSmbShareName) { mutableStateOf(state.settings.lanServerSmbShareName) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.lan_host_protocols_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            HostSwitchRow(
                title = stringResource(R.string.lan_host_enable_webdav_title),
                subtitle = stringResource(R.string.lan_host_enable_webdav_sub),
                checked = state.settings.lanServerEnableWebDav,
                onCheckedChange = viewModel::setEnableWebDav
            )
            if (state.settings.lanServerEnableWebDav) {
                PortEditorRow(
                    label = stringResource(R.string.lan_host_port_webdav),
                    value = davPortDraft,
                    onValueChange = { davPortDraft = it },
                    onApply = { viewModel.setWebDavPort(davPortDraft) }
                )
            }

            HorizontalDivider()

            HostSwitchRow(
                title = stringResource(R.string.lan_host_enable_ftp_title),
                subtitle = stringResource(R.string.lan_host_enable_ftp_sub),
                checked = state.settings.lanServerEnableFtp,
                onCheckedChange = viewModel::setEnableFtp
            )
            if (state.settings.lanServerEnableFtp) {
                PortEditorRow(
                    label = stringResource(R.string.lan_host_port_ftp),
                    value = ftpPortDraft,
                    onValueChange = { ftpPortDraft = it },
                    onApply = { viewModel.setFtpPort(ftpPortDraft) }
                )
                HostSwitchRow(
                    title = stringResource(R.string.lan_host_require_ftps_title),
                    subtitle = stringResource(R.string.lan_host_require_ftps_sub),
                    checked = state.settings.lanServerRequireFtpsTls,
                    onCheckedChange = viewModel::setRequireFtpsTls
                )
            }

            HorizontalDivider()

            HostSwitchRow(
                title = stringResource(R.string.lan_host_enable_smb_title),
                subtitle = stringResource(R.string.lan_host_enable_smb_sub),
                checked = state.settings.lanServerEnableSmb,
                onCheckedChange = viewModel::setEnableSmb
            )
            if (state.settings.lanServerEnableSmb) {
                PortEditorRow(
                    label = stringResource(R.string.lan_host_port_smb),
                    value = smbPortDraft,
                    onValueChange = { smbPortDraft = it },
                    onApply = { viewModel.setSmbPort(smbPortDraft) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = smbShareDraft,
                        onValueChange = { smbShareDraft = it },
                        label = { Text(stringResource(R.string.lan_host_smb_share_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { viewModel.setSmbShareName(smbShareDraft) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.lan_host_btn_set))
                    }
                }
            }

            if (state.isRootBackendGranted) {
                HorizontalDivider()
                HostSwitchRow(
                    title = stringResource(R.string.lan_host_root_forward_title),
                    subtitle = stringResource(R.string.lan_host_root_forward_sub),
                    checked = state.settings.lanServerRootPortForwarding,
                    onCheckedChange = viewModel::setRootPortForwarding
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.lan_host_idle_timer_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(0, 5, 15, 30, 60).forEach { mins ->
                    val chipLabel = if (mins == 0) {
                        stringResource(R.string.lan_host_idle_off)
                    } else {
                        stringResource(R.string.lan_host_idle_minutes, mins)
                    }
                    FilterChip(
                        selected = state.settings.lanServerIdleTimeoutMinutes == mins,
                        onClick = { viewModel.setIdleTimeoutMinutes(mins) },
                        label = { Text(chipLabel) }
                    )
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val tileLabel = stringResource(R.string.lan_server_tile_label)
                HorizontalDivider()
                OutlinedButton(
                    onClick = {
                        val sbm = context.getSystemService(StatusBarManager::class.java)
                        sbm?.requestAddTileService(
                            ComponentName(context, LocalFileServerTileService::class.java),
                            tileLabel,
                            Icon.createWithResource(context, R.drawable.ic_qs_lan_server),
                            context.mainExecutor
                        ) { resultCode ->
                            if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                                viewModel.showMessage(UiText.StringResource(R.string.lan_host_qs_added))
                            } else if (resultCode == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                                viewModel.showMessage(UiText.StringResource(R.string.lan_host_qs_already_added))
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.AddBox, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.lan_host_add_qs_tile))
                }
            }
        }
    }
}

@Composable
internal fun HostClientsAndLogCard(
    srv: LanServerState,
    timeFormatter: DateFormat,
    onClearLog: () -> Unit
) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.lan_host_clients_header, srv.connectedClients.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                if (srv.eventLog.isNotEmpty()) {
                    TextButton(onClick = onClearLog) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.lan_host_btn_clear_log))
                    }
                }
            }

            if (srv.connectedClients.isEmpty()) {
                Text(
                    text = stringResource(R.string.lan_host_clients_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                srv.connectedClients.forEach { client ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(
                                        R.string.lan_host_client_title,
                                        stringResource(client.protocol.labelRes),
                                        client.remoteAddress
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(
                                        R.string.lan_host_client_sub,
                                        client.username,
                                        android.text.format.Formatter.formatShortFileSize(context, client.bytesTransferred)
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(
                text = stringResource(R.string.lan_host_log_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )

            if (srv.eventLog.isEmpty()) {
                Text(
                    text = stringResource(R.string.lan_host_log_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    srv.eventLog.take(40).forEach { entry ->
                        val ts = timeFormatter.format(Date(entry.timestampMs))
                        val protoTag = entry.protocol?.name ?: stringResource(R.string.lan_host_log_core)
                        Text(
                            text = stringResource(R.string.lan_host_log_line, ts, protoTag, entry.message),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (entry.level == "ERROR" || entry.level == "WARN") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HostSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun PortEditorRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onApply: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = { raw -> onValueChange(raw.filter { it.isDigit() }.take(5)) },
            label = { Text(label) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(
            onClick = onApply,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text(stringResource(R.string.lan_host_btn_apply))
        }
    }
}
