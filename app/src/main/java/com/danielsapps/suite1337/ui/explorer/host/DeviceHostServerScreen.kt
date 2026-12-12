package com.danielsapps.suite1337.ui.explorer.host

import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddBox
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerStatus
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerTileService
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.labelRes
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceHostServerScreen(
    viewModel: DeviceHostServerViewModel,
    onOpenHostedFolderInExplorer: ((String) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lanPermissionGate = rememberLocalNetworkPermissionGate { viewModel.toggleServer(true) }
    val snackbarHostState = remember { SnackbarHostState() }

    var showAnonymousWarningDialog by remember { mutableStateOf(false) }
    var usernameDraft by remember(state.credentials.username) { mutableStateOf(state.credentials.username) }
    var passwordDraft by remember(state.credentials.password) { mutableStateOf(state.credentials.password) }
    var showPassword by remember { mutableStateOf(false) }

    var ftpPortDraft by remember(state.settings.lanServerFtpPort) { mutableStateOf(state.settings.lanServerFtpPort.toString()) }
    var davPortDraft by remember(state.settings.lanServerWebDavPort) { mutableStateOf(state.settings.lanServerWebDavPort.toString()) }
    var smbPortDraft by remember(state.settings.lanServerSmbPort) { mutableStateOf(state.settings.lanServerSmbPort.toString()) }
    var smbShareDraft by remember(state.settings.lanServerSmbShareName) { mutableStateOf(state.settings.lanServerSmbShareName) }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.handlePickedTreeUri(treeUri)
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    fun copyToClipboard(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        viewModel.showMessage(UiText.StringResource(R.string.lan_host_copied_clipboard, label))
    }

    val srv = state.serverState
    val timeFormatter = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.navigationBarsPadding()
            )
        },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.lan_host_screen_title),
                subtitle = if (srv.isRunning) {
                    pluralStringResource(
                        R.plurals.lan_host_subtitle_active,
                        srv.connectedClients.size,
                        srv.activeLanInterface?.ipv4Address ?: stringResource(R.string.lan_host_fallback_lan),
                        srv.connectedClients.size
                    )
                } else {
                    stringResource(R.string.lan_host_subtitle_off)
                },
                onBack = onBack,
                actions = {
                    IconButton(onClick = viewModel::refreshInterfaces) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.lan_host_cd_refresh_interfaces)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Instant On / Off Hero Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (srv.isRunning) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ),
                border = if (srv.isRunning) {
                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WifiTethering,
                                contentDescription = null,
                                tint = if (srv.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp)
                            )
                            Column {
                                Text(
                                    text = when (srv.status) {
                                        LanServerStatus.RUNNING -> stringResource(R.string.lan_host_hero_running)
                                        LanServerStatus.STARTING -> stringResource(R.string.lan_host_hero_starting)
                                        LanServerStatus.ERROR -> stringResource(R.string.lan_host_hero_error)
                                        LanServerStatus.STOPPED -> stringResource(R.string.lan_host_hero_stopped)
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = srv.activeLanInterface?.let {
                                        stringResource(R.string.lan_host_iface_active, it.displayLabel, it.ipv4Address)
                                    } ?: stringResource(R.string.lan_host_iface_none),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        SuiteSwitch(
                            checked = srv.isRunning,
                            onCheckedChange = { enable ->
                                if (enable) lanPermissionGate.runOrRequest { viewModel.toggleServer(true) }
                                else viewModel.toggleServer(false)
                            }
                        )
                    }

                    srv.errorMessage?.let { err ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusBadgeChip(
                            text = if (state.settings.lanServerReadOnly) {
                                stringResource(R.string.lan_host_chip_readonly)
                            } else {
                                stringResource(R.string.lan_host_chip_readwrite)
                            }
                        )
                        StatusBadgeChip(
                            text = if (state.settings.lanServerRequireAuth || !state.settings.lanServerAllowAnonymousRead) {
                                stringResource(R.string.lan_host_chip_auth_required)
                            } else {
                                stringResource(R.string.lan_host_chip_anon_on)
                            }
                        )
                        if (srv.rootPortForwardingActive) {
                            StatusBadgeChip(text = stringResource(R.string.lan_host_chip_root_ports))
                        }
                        if (srv.isRunning && srv.idleShutdownAtMs != null) {
                            val remMin = ((srv.idleShutdownAtMs - System.currentTimeMillis()) / 60_000L)
                                .coerceAtLeast(0L) + 1L
                            StatusBadgeChip(text = stringResource(R.string.lan_host_chip_idle_shutoff, remMin))
                        }
                    }

                    val usedHours = srv.fgsUsedLast24hMs / 3_600_000.0
                    val remainingMs = (srv.fgsDailyBudgetMs - srv.fgsUsedLast24hMs).coerceAtLeast(0L)
                    val remainingText = ForegroundServiceQuotaTracker.formatDurationCompact(remainingMs)
                    val budgetFraction = (srv.fgsUsedLast24hMs.toDouble() / srv.fgsDailyBudgetMs.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.lan_host_bg_time_used, usedHours, remainingText),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LinearProgressIndicator(
                            progress = { budgetFraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // 2. Live Connection URLs, Offline QR Code & FTPS Certificate Fingerprint
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.lan_host_connect_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    if (srv.isRunning) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (srv.webDavUrl != null) {
                                FilterChip(
                                    selected = state.selectedQrProtocol == LanProtocol.WEBDAV,
                                    onClick = { viewModel.selectQrProtocol(LanProtocol.WEBDAV) },
                                    label = { Text(stringResource(R.string.lan_host_chip_webdav)) }
                                )
                            }
                            if (srv.ftpUrl != null || srv.ftpsUrl != null) {
                                FilterChip(
                                    selected = state.selectedQrProtocol == LanProtocol.FTP,
                                    onClick = { viewModel.selectQrProtocol(LanProtocol.FTP) },
                                    label = { Text(stringResource(R.string.lan_host_chip_ftp)) }
                                )
                            }
                            if (srv.smbUrl != null) {
                                FilterChip(
                                    selected = state.selectedQrProtocol == LanProtocol.SMB,
                                    onClick = { viewModel.selectQrProtocol(LanProtocol.SMB) },
                                    label = { Text(stringResource(R.string.lan_host_chip_smb)) }
                                )
                            }
                        }

                        val webDavClipLabel = stringResource(R.string.lan_host_label_webdav)
                        srv.webDavUrl?.let { url ->
                            EndpointCopyRow(
                                label = stringResource(R.string.lan_host_url_webdav),
                                url = url,
                                onCopy = { copyToClipboard(webDavClipLabel, url) }
                            )
                        }
                        val ftpClipLabel = stringResource(R.string.lan_host_label_ftp)
                        srv.ftpUrl?.let { url ->
                            EndpointCopyRow(
                                label = stringResource(R.string.lan_host_url_ftp),
                                url = url,
                                onCopy = { copyToClipboard(ftpClipLabel, url) }
                            )
                        }
                        val ftpsClipLabel = stringResource(R.string.lan_host_label_ftps)
                        srv.ftpsUrl?.let { url ->
                            EndpointCopyRow(
                                label = stringResource(R.string.lan_host_url_ftps),
                                url = url,
                                onCopy = { copyToClipboard(ftpsClipLabel, url) }
                            )
                        }
                        val smbClipLabel = stringResource(R.string.lan_host_label_smb)
                        srv.smbUrl?.let { url ->
                            EndpointCopyRow(
                                label = stringResource(R.string.lan_host_url_smb),
                                url = url,
                                onCopy = { copyToClipboard(smbClipLabel, url) }
                            )
                        }

                        state.qrBitmap?.let { bmp ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White)
                                        .padding(10.dp)
                                ) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.lan_host_qr_cd),
                                        modifier = Modifier.size(180.dp)
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.lan_host_qr_caption, state.qrUrl.orEmpty()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.lan_host_turn_on_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    srv.tlsCertificate?.let { cert ->
                        val fpLabel = stringResource(R.string.lan_host_cert_fp_label)
                        HorizontalDivider()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.lan_host_cert_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = stringResource(R.string.lan_host_cert_sha256, cert.sha256Fingerprint),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.lan_host_cert_sha1, cert.sha1Fingerprint),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { copyToClipboard(fpLabel, cert.sha256Fingerprint) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.lan_host_cert_copy_sha256))
                            }
                            OutlinedButton(
                                onClick = viewModel::regenerateTlsCertificate,
                                enabled = !srv.isRunning,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.lan_host_cert_regen))
                            }
                        }
                    }
                }
            }

            // 3. Scoped Shared Folder & Read-Only Mode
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
                                onClick = { viewModel.setScopedRootPath(preset.path) },
                                label = { Text(preset.label.asString()) }
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { folderPicker.launch(null) },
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
                        onCheckedChange = viewModel::setReadOnly
                    )
                }
            }

            // 4. Mandatory Authentication & Anonymous Warning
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
                                IconButton(onClick = { copyToClipboard(passwordClipLabel, passwordDraft) }) {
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
                            onClick = { viewModel.saveCredentials(usernameDraft, passwordDraft) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.lan_host_btn_save_creds))
                        }
                        OutlinedButton(
                            onClick = viewModel::randomizePassword,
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
                            if (wantEnable) {
                                showAnonymousWarningDialog = true
                            } else {
                                viewModel.setAllowAnonymousRead(false)
                            }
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

            // 5. Protocols, Ports, Idle Auto-Shutoff & Quick Settings Tile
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

                    // WebDAV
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

                    // FTP / FTPS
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

                    // SMB2 / SMB3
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

            // 6. Live Connected Clients & Event Log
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
                            TextButton(onClick = viewModel::clearLog) {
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
    }

    if (showAnonymousWarningDialog) {
        AlertDialog(
            onDismissRequest = { showAnonymousWarningDialog = false },
            icon = { Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.lan_host_anon_dialog_title)) },
            text = {
                Text(stringResource(R.string.lan_host_anon_dialog_body, state.effectiveSharedRootPath))
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAnonymousWarningDialog = false
                        viewModel.setAllowAnonymousRead(true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.lan_host_anon_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAnonymousWarningDialog = false }) {
                    Text(stringResource(R.string.lan_host_anon_dialog_dismiss))
                }
            }
        )
    }
}

@Composable
private fun StatusBadgeChip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun EndpointCopyRow(
    label: String,
    url: String,
    onCopy: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onCopy) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.lan_host_cd_copy_url, label)
                )
            }
        }
    }
}

@Composable
private fun HostSwitchRow(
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
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PortEditorRow(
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
