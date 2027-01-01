package com.danielsapps.suite1337.ui.system.appmanager

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.appbackup.BackedUpApkVersion
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.ui.components.AppTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppManagerScreen(
    viewModel: AppManagerViewModel,
    onSmartShare: (List<Uri>) -> Unit,
    onLocalSend: ((List<Uri>) -> Unit)?,
    onOpenLogcat: (packageName: String) -> Unit,
    onOpenPermissionPilot: ((packageName: String) -> Unit)? = null,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showBackupSettings by remember { mutableStateOf(false) }
    var pendingConfirmAction by remember { mutableStateOf<PendingPrivilegedDialog?>(null) }
    var pendingCertMismatchInstall by remember { mutableStateOf<BackedUpApkVersion?>(null) }

    LaunchedEffect(state.statusNotice) {
        val msg = state.statusNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearNotice()
    }

    LaunchedEffect(state.pendingLaunchIntent) {
        val intent = state.pendingLaunchIntent ?: return@LaunchedEffect
        runCatching { context.startActivity(intent) }
        viewModel.consumePendingIntent()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.app_mgr_screen_title),
                subtitle = when (state.controlBackend) {
                    PrivilegedControlBackend.ROOT -> stringResource(R.string.app_mgr_backend_root)
                    PrivilegedControlBackend.SHIZUKU -> stringResource(R.string.app_mgr_backend_shizuku)
                    PrivilegedControlBackend.STOCK_UNPRIVILEGED -> stringResource(R.string.app_mgr_backend_stock)
                },
                onBack = onBack,
                actions = {
                    IconButton(onClick = { onOpenLogcat("") }) {
                        Icon(Icons.Rounded.Terminal, contentDescription = stringResource(R.string.logcat_viewer_title))
                    }
                    IconButton(onClick = {
                        if (state.activeTab == AppManagerTab.INSTALLED) viewModel.refreshAll()
                        else viewModel.scanBackups()
                    }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.app_mgr_cd_refresh))
                    }
                    IconButton(onClick = { showBackupSettings = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.app_backup_settings_title))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                Tab(
                    selected = state.activeTab == AppManagerTab.INSTALLED,
                    onClick = { viewModel.selectTab(AppManagerTab.INSTALLED) },
                    text = {
                        Text(
                            stringResource(R.string.app_mgr_tab_installed),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                Tab(
                    selected = state.activeTab == AppManagerTab.BACKUPS,
                    onClick = { viewModel.selectTab(AppManagerTab.BACKUPS) },
                    text = {
                        Text(
                            stringResource(R.string.app_mgr_tab_backups),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }

            if (state.isLoadingApps || state.isScanningBackups || state.isWorking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when (state.activeTab) {
                AppManagerTab.INSTALLED -> InstalledAppsTabContent(
                    state = state,
                    loadIcon = viewModel::loadAppIcon,
                    onSearchChange = viewModel::updateSearchQuery,
                    onSelectFilter = viewModel::setFilter,
                    onSelectSort = viewModel::setSort,
                    onToggleSelect = viewModel::toggleSelectPackage,
                    onClearSelection = viewModel::clearSelection,
                    onBackUpSelected = viewModel::backUpSelected,
                    onBackUpIncremental = viewModel::backUpIncremental,
                    onOpenDetail = viewModel::openDetail,
                    onShareApp = { rec -> viewModel.shareInstalledApp(rec, onSmartShare) },
                    onToggleWatchlist = viewModel::toggleWatchlist,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                AppManagerTab.BACKUPS -> BackupsRestoreTabContent(
                    state = state,
                    onScan = viewModel::scanBackups,
                    onBackUpIncremental = viewModel::backUpIncremental,
                    onOpenSettings = { showBackupSettings = true },
                    onToggleSelectKey = viewModel::toggleSelectBackupKey,
                    onClearSelection = viewModel::clearSelection,
                    onBatchRestoreSelected = viewModel::startBatchRestoreSelected,
                    onSkipBatchCurrent = viewModel::skipBatchRestoreCurrent,
                    onCancelBatch = viewModel::cancelBatchRestore,
                    onInspectVersion = viewModel::inspectBackupVersion,
                    onInstallOrRollback = { ver ->
                        if (ver.isCertMismatch) pendingCertMismatchInstall = ver
                        else viewModel.installOrRollbackVersion(ver)
                    },
                    onShareVersion = { ver -> viewModel.shareBackupVersion(ver, onSmartShare) },
                    onDeleteVersion = viewModel::deleteBackupVersion,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }

    state.activeDetailApp?.let { app ->
        val unlockLabel = stringResource(R.string.app_mgr_privacy_unlock_reason, app.appLabel)
        InstalledAppDetailSheet(
            app = app,
            iconBitmap = viewModel.loadAppIcon(app.packageName),
            backend = state.controlBackend,
            settings = state.settings,
            onDismiss = viewModel::dismissDetail,
            onBackUp = { incObb, incExt, incRoot ->
                viewModel.backUpSingle(app, incObb, incExt, incRoot)
            },
            onShare = { viewModel.shareInstalledApp(app, onSmartShare) },
            onLocalSend = onLocalSend?.let { send -> { viewModel.shareInstalledApp(app, send) } },
            onOpenLogcat = {
                viewModel.dismissDetail()
                onOpenLogcat(app.packageName)
            },
            onOpenPermissionPilot = onOpenPermissionPilot?.let { open ->
                {
                    viewModel.dismissDetail()
                    open(app.packageName)
                }
            },
            onToggleWatchlist = { viewModel.toggleWatchlist(app.packageName) },
            onRequestUninstall = {
                val action = {
                    pendingConfirmAction = PendingPrivilegedDialog.Uninstall(app.packageName, app.appLabel)
                }
                if (state.settings.requirePrivacyAuth && state.controlBackend != PrivilegedControlBackend.STOCK_UNPRIVILEGED) {
                    onRequestPrivacyUnlock(unlockLabel, action)
                } else action()
            },
            onRequestFreezeToggle = { freeze ->
                val action = {
                    pendingConfirmAction = PendingPrivilegedDialog.Freeze(app.packageName, app.appLabel, freeze)
                }
                if (state.settings.requirePrivacyAuth && state.controlBackend != PrivilegedControlBackend.STOCK_UNPRIVILEGED) {
                    onRequestPrivacyUnlock(unlockLabel, action)
                } else action()
            },
            onForceStop = { viewModel.performForceStop(app.packageName) }
        )
    }

    if (showBackupSettings) {
        AppBackupSettingsSheet(
            settings = state.settings,
            availableMounts = state.availableMounts,
            onDismiss = { showBackupSettings = false },
            onSave = { mountId, path, label, layout, autoMode, keep, incObb, incExt, incRoot, wifiOnly ->
                showBackupSettings = false
                viewModel.saveBackupSettings(
                    mountId, path, label, layout, autoMode, keep, incObb, incExt, incRoot, wifiOnly
                )
            }
        )
    }

    pendingConfirmAction?.let { pending ->
        val (titleText, bodyText, confirmLabel, onConfirm) = when (pending) {
            is PendingPrivilegedDialog.Uninstall -> Quad(
                stringResource(R.string.app_mgr_confirm_uninstall_title, pending.label),
                stringResource(R.string.app_mgr_confirm_uninstall_body, pending.packageName),
                stringResource(R.string.app_mgr_action_uninstall),
                { viewModel.performUninstall(pending.packageName) }
            )
            is PendingPrivilegedDialog.Freeze -> Quad(
                stringResource(
                    if (pending.freeze) R.string.app_mgr_confirm_freeze_title
                    else R.string.app_mgr_confirm_unfreeze_title,
                    pending.label
                ),
                stringResource(
                    if (pending.freeze) R.string.app_mgr_confirm_freeze_body
                    else R.string.app_mgr_confirm_unfreeze_body,
                    pending.packageName
                ),
                stringResource(
                    if (pending.freeze) R.string.app_mgr_action_freeze
                    else R.string.app_mgr_action_unfreeze
                ),
                { viewModel.performFreezeToggle(pending.packageName, pending.freeze) }
            )
        }
        AlertDialog(
            onDismissRequest = { pendingConfirmAction = null },
            title = { Text(titleText) },
            text = { Text(bodyText) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirmAction = null
                        onConfirm()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(confirmLabel) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConfirmAction = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    pendingCertMismatchInstall?.let { version ->
        AlertDialog(
            onDismissRequest = { pendingCertMismatchInstall = null },
            title = { Text(stringResource(R.string.app_backup_cert_mismatch_title)) },
            text = { Text(stringResource(R.string.app_backup_cert_mismatch_body, version.appLabel)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCertMismatchInstall = null
                        viewModel.installOrRollbackVersion(version)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.app_backup_btn_continue_anyway)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingCertMismatchInstall = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    state.guidedDowngrade?.let { guided ->
        AlertDialog(
            onDismissRequest = viewModel::dismissGuidedDowngrade,
            title = { Text(stringResource(R.string.app_backup_guided_downgrade_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.app_backup_guided_downgrade_body,
                        guided.version.appLabel,
                        guided.version.versionName,
                        guided.version.versionCode
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::continueGuidedDowngrade,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.app_backup_btn_install_older)) }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissGuidedDowngrade,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

private sealed interface PendingPrivilegedDialog {
    data class Uninstall(val packageName: String, val label: String) : PendingPrivilegedDialog
    data class Freeze(val packageName: String, val label: String, val freeze: Boolean) : PendingPrivilegedDialog
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
