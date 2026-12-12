package com.danielsapps.suite1337.ui.settings.sections

import android.net.Uri
import androidx.compose.runtime.Composable
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.settings.BackupLanguageSettingsSection
import com.danielsapps.suite1337.ui.settings.BackupRestoreUiState
import com.danielsapps.suite1337.ui.settings.ExplorerPrivacySettingsSection

@Composable
internal fun SystemBackupAboutSettingsSection(
    settings: AppSettings,
    shizukuStatus: ShizukuStatus,
    shizukuError: String?,
    rootStatus: RootStatus,
    rootError: String?,
    hasAllFilesAccess: Boolean,
    onOpenAllFilesAccessSettings: () -> Unit,
    onSetExplorerEnableShizuku: (Boolean) -> Unit,
    onRequestOrConnectShizuku: () -> Unit,
    onDisconnectShizuku: () -> Unit,
    onSetExplorerEnableRoot: (Boolean) -> Unit,
    onVerifyAndConnectRoot: () -> Unit,
    onDisconnectRoot: () -> Unit,
    onOpenLanFileServer: (() -> Unit)?,
    onOpenLicenses: () -> Unit,
    backupUiState: BackupRestoreUiState,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit,
    onExportBackupToUri: (Uri, String, Boolean) -> Unit,
    onStageBackupImportUri: (Uri) -> Unit,
    onDismissPendingBackupImport: () -> Unit,
    onConfirmBackupImport: (String, BackupRestoreMode, Boolean) -> Unit,
    onConfirmUnattendedBackupImport: (Uri, String, BackupRestoreMode, Boolean) -> Unit,
    onGeneratePqRecoveryKey: (Uri, String) -> Unit,
    onSetPqAutoBackupFolderUri: (Uri) -> Unit,
    onSetPqAutoBackupIntervalHours: (Int) -> Unit,
    onSetPqAutoBackupIncludeCredentials: (Boolean) -> Unit,
    onRunPqBackupNow: () -> Unit,
    onRevokePqPublicKey: () -> Unit,
    automationTokenMasked: String,
    onSetExternalAutomationEnabled: (Boolean) -> Unit,
    onSetAutomationAllowSyncPair: (Boolean) -> Unit,
    onSetAutomationAllowAiWorkflow: (Boolean) -> Unit,
    onSetAutomationAllowLocalServer: (Boolean) -> Unit,
    onCopyAutomationToken: ((String) -> Unit) -> Unit,
    onRotateAutomationToken: (() -> Unit) -> Unit,
    q: String
) {
    ExplorerPrivacySettingsSection(
        settings = settings,
        onSetRequirePrivacyAuth = {},
        shizukuStatus = shizukuStatus,
        shizukuError = shizukuError,
        rootStatus = rootStatus,
        rootError = rootError,
        hasAllFilesAccess = hasAllFilesAccess,
        onOpenAllFilesAccessSettings = onOpenAllFilesAccessSettings,
        onSetExplorerEnableShizuku = onSetExplorerEnableShizuku,
        onRequestOrConnectShizuku = onRequestOrConnectShizuku,
        onDisconnectShizuku = onDisconnectShizuku,
        onSetExplorerEnableRoot = onSetExplorerEnableRoot,
        onVerifyAndConnectRoot = onVerifyAndConnectRoot,
        onDisconnectRoot = onDisconnectRoot,
        onOpenLanFileServer = onOpenLanFileServer,
        q = q,
        showExplorerCard = true,
        showPrivacyCard = false
    )
    BackupLanguageSettingsSection(
        settings = settings,
        onOpenLicenses = onOpenLicenses,
        backupUiState = backupUiState,
        onRequestPrivacyUnlock = onRequestPrivacyUnlock,
        onExportBackupToUri = onExportBackupToUri,
        onStageBackupImportUri = onStageBackupImportUri,
        onDismissPendingBackupImport = onDismissPendingBackupImport,
        onConfirmBackupImport = onConfirmBackupImport,
        onConfirmUnattendedBackupImport = onConfirmUnattendedBackupImport,
        onGeneratePqRecoveryKey = onGeneratePqRecoveryKey,
        onSetPqAutoBackupFolderUri = onSetPqAutoBackupFolderUri,
        onSetPqAutoBackupIntervalHours = onSetPqAutoBackupIntervalHours,
        onSetPqAutoBackupIncludeCredentials = onSetPqAutoBackupIncludeCredentials,
        onRunPqBackupNow = onRunPqBackupNow,
        onRevokePqPublicKey = onRevokePqPublicKey,
        automationTokenMasked = automationTokenMasked,
        onSetExternalAutomationEnabled = onSetExternalAutomationEnabled,
        onSetAutomationAllowSyncPair = onSetAutomationAllowSyncPair,
        onSetAutomationAllowAiWorkflow = onSetAutomationAllowAiWorkflow,
        onSetAutomationAllowLocalServer = onSetAutomationAllowLocalServer,
        onCopyAutomationToken = onCopyAutomationToken,
        onRotateAutomationToken = onRotateAutomationToken,
        q = q
    )
}
