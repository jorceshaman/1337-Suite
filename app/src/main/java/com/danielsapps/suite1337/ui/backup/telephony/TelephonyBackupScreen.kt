package com.danielsapps.suite1337.ui.backup.telephony

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupFileInfo
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupPackageFormat
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupType
import com.danielsapps.suite1337.core.backup.telephony.TelephonyRetentionMode
import com.danielsapps.suite1337.core.backup.telephony.TelephonyScheduleCadence
import com.danielsapps.suite1337.core.backup.telephony.role.SmsRolePurpose
import com.danielsapps.suite1337.core.backup.telephony.role.TelephonyPermissionHelper
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelephonyBackupScreen(
    viewModel: TelephonyBackupViewModel,
    onOpenBackupViewer: (TelephonyBackupFileInfo) -> Unit,
    onLocalSend: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showPassphraseDialog by remember { mutableStateOf(false) }
    var showFiltersDialog by remember { mutableStateOf(false) }
    var showAddTargetDialog by remember { mutableStateOf(false) }
    var showBackupsSheet by remember { mutableStateOf(false) }
    var showFreeSpaceDialogs by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.markPermissionsRequested(activity)
    }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onRoleActivityResult(activity)
    }

    DisposableEffect(lifecycleOwner, activity) {
        viewModel.refreshPermissionsAndRole(activity)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionsAndRole(activity)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.releaseRoleComponentsIfNotHeld()
            viewModel.stopQrWebDrop()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearSnackbar()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.telephony_backup_title),
                onBack = onBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (state.statusText.isNotBlank()) {
                    Text(state.statusText, style = MaterialTheme.typography.bodySmall)
                }
            }

            // Switch-back banner while holding temporary ROLE_SMS
            if (state.isHoldingSmsRole) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.telephony_backup_role_banner_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(
                                R.string.telephony_backup_role_banner_body,
                                state.previousDefaultSmsLabel ?: stringResource(R.string.telephony_backup_role_default_app)
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(
                            onClick = {
                                viewModel.createSwitchBackDefaultSmsIntent()?.let { runCatching { context.startActivity(it) } }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.telephony_backup_role_switch_back))
                        }
                    }
                }
            }

            // Last Backup summary card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.telephony_backup_last_card_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.config.hasVerifiedSmsBackup || state.config.hasVerifiedCallsBackup) {
                            StatusBadgeChip(text = stringResource(R.string.telephony_backup_verified_badge))
                        }
                    }
                    Text(
                        text = if (state.config.lastBackupEpochMs > 0L) {
                            stringResource(
                                R.string.telephony_backup_last_summary,
                                TelephonyBackupRules.formatSyncTechReadableDate(state.config.lastBackupEpochMs),
                                state.config.lastSmsCount,
                                state.config.lastMmsCount,
                                state.config.lastCallCount
                            )
                        } else {
                            stringResource(R.string.telephony_backup_never)
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = !state.isBusy,
                            onClick = { viewModel.runBackupNow() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_run_now))
                        }
                        OutlinedButton(
                            onClick = { viewModel.applyRecommendedSetup() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_recommended_setup))
                        }
                        OutlinedButton(
                            onClick = { viewModel.refreshDiscoveredBackups(); showBackupsSheet = true },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_view_backups))
                        }
                    }
                }
            }

            // Permissions & Android 13–17 Sideloaded Restricted-Settings UX + Shizuku/Root Grant
            if (!state.permissions.canBackupSms || !state.permissions.canBackupCalls) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Warning, contentDescription = null)
                            Text(
                                text = stringResource(
                                    if (state.permissions.isRestrictedSettingsLikely) R.string.telephony_backup_perm_restricted_title
                                    else R.string.telephony_backup_perm_title
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (state.permissions.isRestrictedSettingsLikely) {
                            Text(
                                text = stringResource(R.string.telephony_backup_perm_restricted_body),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { permLauncher.launch(TelephonyPermissionHelper.BACKUP_PERMISSIONS) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.telephony_backup_perm_grant))
                            }
                            if (state.permissions.isRestrictedSettingsLikely) {
                                OutlinedButton(
                                    onClick = { runCatching { context.startActivity(TelephonyPermissionHelper.buildAppDetailsIntent(context)) } },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.telephony_backup_perm_open_settings))
                                }
                            }
                            if (state.permissions.isPrivilegedGrantAvailable) {
                                OutlinedButton(
                                    onClick = { viewModel.grantPermissionsViaPrivileged(activity) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.telephony_backup_perm_shizuku_grant))
                                }
                            }
                        }
                    }
                }
            }

            // Backup Mode, Packaging, Schedule & Retention Dropdowns
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsDropdownRow(
                        title = stringResource(R.string.telephony_backup_mode_label),
                        options = TelephonyBackupType.entries,
                        selectedOption = state.config.backupType,
                        optionLabel = { t ->
                            resources.getString(
                                when (t) {
                                    TelephonyBackupType.FULL -> R.string.telephony_backup_mode_full
                                    TelephonyBackupType.INCREMENTAL -> R.string.telephony_backup_mode_incremental
                                    TelephonyBackupType.ARCHIVE -> R.string.telephony_backup_mode_archive
                                }
                            )
                        },
                        onOptionSelected = viewModel::updateBackupType
                    )
                    SettingsDropdownRow(
                        title = stringResource(R.string.telephony_backup_format_label),
                        options = TelephonyBackupPackageFormat.entries,
                        selectedOption = state.config.packageFormat,
                        optionLabel = { f ->
                            resources.getString(
                                when (f) {
                                    TelephonyBackupPackageFormat.PLAIN_XML -> R.string.telephony_backup_format_xml
                                    TelephonyBackupPackageFormat.ZIP -> R.string.telephony_backup_format_zip
                                    TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2 -> R.string.telephony_backup_format_zip_ae2
                                    TelephonyBackupPackageFormat.ENCRYPTED_1337ENC -> R.string.telephony_backup_format_1337enc
                                }
                            )
                        },
                        onOptionSelected = viewModel::updatePackageFormat
                    )
                    SettingsDropdownRow(
                        title = stringResource(R.string.telephony_backup_schedule_label),
                        options = TelephonyScheduleCadence.entries,
                        selectedOption = state.config.scheduleCadence,
                        optionLabel = { c ->
                            when (c) {
                                TelephonyScheduleCadence.OFF -> resources.getString(R.string.telephony_backup_sched_off)
                                TelephonyScheduleCadence.EVERY_N_HOURS -> resources.getString(R.string.telephony_backup_sched_hours, state.config.scheduleIntervalHours)
                                TelephonyScheduleCadence.DAILY -> resources.getString(R.string.telephony_backup_sched_daily)
                                TelephonyScheduleCadence.WEEKLY -> resources.getString(R.string.telephony_backup_sched_weekly)
                            }
                        },
                        onOptionSelected = { viewModel.updateSchedule(it) }
                    )
                    if (state.config.scheduleCadence == TelephonyScheduleCadence.EVERY_N_HOURS) {
                        SettingsDropdownRow(
                            title = stringResource(R.string.telephony_backup_interval_label),
                            options = listOf(6, 12, 24, 48),
                            selectedOption = listOf(6, 12, 24, 48).minByOrNull { kotlin.math.abs(it - state.config.scheduleIntervalHours) } ?: 24,
                            optionLabel = { h -> resources.getString(R.string.telephony_backup_sched_hours, h) },
                            onOptionSelected = { h -> viewModel.updateSchedule(TelephonyScheduleCadence.EVERY_N_HOURS, intervalHours = h) }
                        )
                    }
                    SettingsDropdownRow(
                        title = stringResource(R.string.telephony_backup_retention_label),
                        options = TelephonyRetentionMode.entries,
                        selectedOption = state.config.retentionMode,
                        optionLabel = { r ->
                            when (r) {
                                TelephonyRetentionMode.OFF -> resources.getString(R.string.telephony_backup_ret_off)
                                TelephonyRetentionMode.KEEP_DAYS -> resources.getString(R.string.telephony_backup_ret_days, state.config.retentionKeepDays)
                                TelephonyRetentionMode.KEEP_LATEST_COUNT -> resources.getString(R.string.telephony_backup_ret_count, state.config.retentionKeepLatestCount)
                            }
                        },
                        onOptionSelected = { viewModel.updateRetention(it) }
                    )
                    when (state.config.retentionMode) {
                        TelephonyRetentionMode.KEEP_DAYS -> SettingsDropdownRow(
                            title = stringResource(R.string.telephony_backup_ret_days, state.config.retentionKeepDays),
                            options = listOf(7, 14, 30, 60, 90, 180, 365),
                            selectedOption = listOf(7, 14, 30, 60, 90, 180, 365).minByOrNull { kotlin.math.abs(it - state.config.retentionKeepDays) } ?: 30,
                            optionLabel = { d -> resources.getString(R.string.telephony_backup_ret_days, d) },
                            onOptionSelected = { d -> viewModel.updateRetention(TelephonyRetentionMode.KEEP_DAYS, keepDays = d) }
                        )
                        TelephonyRetentionMode.KEEP_LATEST_COUNT -> SettingsDropdownRow(
                            title = stringResource(R.string.telephony_backup_ret_count, state.config.retentionKeepLatestCount),
                            options = listOf(3, 5, 7, 10, 20, 50),
                            selectedOption = listOf(3, 5, 7, 10, 20, 50).minByOrNull { kotlin.math.abs(it - state.config.retentionKeepLatestCount) } ?: 7,
                            optionLabel = { k -> resources.getString(R.string.telephony_backup_ret_count, k) },
                            onOptionSelected = { k -> viewModel.updateRetention(TelephonyRetentionMode.KEEP_LATEST_COUNT, keepLatest = k) }
                        )
                        TelephonyRetentionMode.OFF -> Unit
                    }
                    ToggleSettingRow(stringResource(R.string.telephony_backup_wifi_only), state.config.requireWifiForRemote, viewModel::updateWifiOnly)
                    ToggleSettingRow(stringResource(R.string.telephony_backup_charging_only), state.config.requireCharging, viewModel::updateChargingOnly)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showFiltersDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.FilterList, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_filters_btn))
                        }
                        OutlinedButton(onClick = { showPassphraseDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_passphrase_btn))
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.prepareRoleRequestIntent(SmsRolePurpose.BACKUP_PROTECTED_RCS_OTP, PendingRoleAction.BackupProtectedRcs)?.let {
                                runCatching { roleLauncher.launch(it) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.telephony_backup_role_enable_for_rcs), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Destinations
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.telephony_backup_targets_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        StatusBadgeChip(text = pluralStringResource(R.plurals.telephony_backup_target_count, state.config.targets.size, state.config.targets.size))
                    }
                    state.config.targets.forEach { target ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${target.providerLabel} • ${target.displayLabel}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(target.folderPath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                            }
                            if (state.config.targets.size > 1) {
                                IconButton(onClick = { viewModel.removeTarget(target) }) {
                                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                                }
                            }
                        }
                    }
                    OutlinedButton(onClick = { viewModel.refreshMounts(); showAddTargetDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.telephony_backup_targets_add))
                    }
                }
            }

            // Move to a New Phone & Free Up Space
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.telephony_backup_move_phone), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onLocalSend != null) {
                            OutlinedButton(
                                onClick = {
                                    val uris = viewModel.collectLatestLocalBackupUris()
                                    if (uris.isNotEmpty()) onLocalSend(uris)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.telephony_backup_transfer_localsend))
                            }
                        }
                        OutlinedButton(onClick = { viewModel.startQrWebDrop() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.telephony_backup_transfer_qr))
                        }
                    }
                    TextButton(
                        enabled = state.config.hasVerifiedSmsBackup && !state.isBusy,
                        onClick = { showFreeSpaceDialogs = true },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.telephony_backup_free_space))
                    }
                    if (!state.config.hasVerifiedSmsBackup) {
                        Text(
                            text = stringResource(R.string.telephony_backup_free_space_locked),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showPassphraseDialog) {
        TelephonyPassphraseDialog(
            hasSaved = state.config.hasStoredSchedulePassphrase,
            onDismiss = { showPassphraseDialog = false },
            onSave = viewModel::saveSchedulePassphrase
        )
    }
    if (showFiltersDialog) {
        TelephonyFiltersDialog(
            current = state.config.filter,
            onDismiss = { showFiltersDialog = false },
            onSave = viewModel::updateFilter
        )
    }
    if (showAddTargetDialog) {
        TelephonyAddTargetDialog(
            mounts = state.availableMounts,
            onDismiss = { showAddTargetDialog = false },
            onAdd = viewModel::addTarget
        )
    }
    if (showBackupsSheet) {
        TelephonyBackupListSheet(
            backups = state.discoveredBackups,
            onDismiss = { showBackupsSheet = false },
            onBrowse = onOpenBackupViewer,
            onRestore = { info ->
                viewModel.prepareRoleRequestIntent(SmsRolePurpose.RESTORE_MESSAGES, PendingRoleAction.Restore(info))?.let {
                    runCatching { roleLauncher.launch(it) }
                } ?: viewModel.executeRestoreForInfo(info, null)
            }
        )
    }
    state.restorePasswordPromptInfo?.let { info ->
        TelephonyRestorePasswordDialog(
            fileName = info.fileName,
            onDismiss = viewModel::dismissRestorePasswordPrompt,
            onSubmit = { pwd -> viewModel.executeRestoreForInfo(info, pwd) }
        )
    }
    state.qrActiveUrl?.let { url ->
        TelephonyQrDropDialog(url = url, bitmap = state.qrBitmap, onDismiss = viewModel::stopQrWebDrop)
    }
    if (showFreeSpaceDialogs) {
        TelephonyFreeSpaceConfirmDialogs(
            verifiedFileName = state.config.lastVerifiedSmsFileName,
            onDismiss = { showFreeSpaceDialogs = false },
            onConfirmDelete = { days, includeCalls ->
                if (state.isHoldingSmsRole) {
                    viewModel.freeUpPhoneSpace(days, includeCalls)
                } else {
                    viewModel.prepareRoleRequestIntent(
                        SmsRolePurpose.DELETE_AFTER_BACKUP,
                        PendingRoleAction.FreeUpSpace(days, includeCalls)
                    )?.let { runCatching { roleLauncher.launch(it) } }
                }
            }
        )
    }
}

@Composable
private fun ToggleSettingRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        SuiteSwitch(checked = checked, onCheckedChange = onChange)
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
