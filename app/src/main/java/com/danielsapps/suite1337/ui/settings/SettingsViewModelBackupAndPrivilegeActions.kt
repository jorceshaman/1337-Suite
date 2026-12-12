package com.danielsapps.suite1337.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.PostQuantumBackupKeyManager
import com.danielsapps.suite1337.core.backup.UnattendedBackupWorker
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun SettingsViewModel.refreshExplorerPrivilegeStateImpl() {
    _hasAllFilesAccess.value = LocalDirectFileSystem.hasAllFilesAccess()
    shizukuPrivilegeManager?.refreshStatusOnly()
}

internal fun SettingsViewModel.setExplorerEnableShizukuImpl(enabled: Boolean) = viewModelScope.launch {
    settingsPrefs.setExplorerEnableShizuku(enabled)
    shizukuPrivilegeManager?.setOptInEnabled(enabled)
}

internal fun SettingsViewModel.requestOrConnectShizukuImpl() = viewModelScope.launch {
    val mgr = shizukuPrivilegeManager ?: return@launch
    if (!settings.value.explorerEnableShizuku) {
        settingsPrefs.setExplorerEnableShizuku(true)
        mgr.setOptInEnabled(true)
    }
    if (mgr.requestPermissionIfNeeded()) {
        mgr.connectIfPermitted()
    }
}

internal fun SettingsViewModel.setExplorerEnableRootImpl(enabled: Boolean) = viewModelScope.launch {
    settingsPrefs.setExplorerEnableRoot(enabled)
    rootPrivilegeManager?.setOptInEnabled(enabled)
}

internal fun SettingsViewModel.verifyAndConnectRootImpl() = viewModelScope.launch {
    val mgr = rootPrivilegeManager ?: return@launch
    if (!settings.value.explorerEnableRoot) {
        settingsPrefs.setExplorerEnableRoot(true)
        mgr.setOptInEnabled(true)
    }
    mgr.verifyAndConnect()
}

internal fun SettingsViewModel.exportSuiteBackupToUriImpl(
    targetUri: Uri,
    passphrase: String,
    includeServerCredentials: Boolean
) = viewModelScope.launch {
    val mgr = suiteBackupManager ?: return@launch
    val ctx = appContext ?: return@launch
    _backupUiState.value = _backupUiState.value.copy(isBusy = true, statusMessage = null, errorMessage = null)
    val outStream = ctx.contentResolver.openOutputStream(targetUri)
    if (outStream == null) {
        _backupUiState.value = _backupUiState.value.copy(
            isBusy = false,
            errorMessage = UiText.StringResource(R.string.backup_error_open_write)
        )
        return@launch
    }
    runCatching {
        mgr.exportToOutputStream(
            outputStream = outStream,
            passphrase = passphrase.toCharArray(),
            includeServerCredentials = includeServerCredentials
        )
    }.fold(
        onSuccess = { bytesWritten ->
            val kb = (bytesWritten / 1024).coerceAtLeast(1)
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = false,
                statusMessage = UiText.StringResource(R.string.backup_status_exported, kb)
            )
        },
        onFailure = { err ->
            _backupUiState.value = _backupUiState.value.copy(isBusy = false, errorMessage = UserFriendlyErrorMapper.map(err))
        }
    )
}

internal fun SettingsViewModel.stageSuiteBackupImportUriImpl(sourceUri: Uri) = viewModelScope.launch {
    val mgr = suiteBackupManager ?: return@launch
    val ctx = appContext ?: return@launch
    _backupUiState.value = _backupUiState.value.copy(isBusy = true, statusMessage = null, errorMessage = null)
    val inStream = ctx.contentResolver.openInputStream(sourceUri)
    if (inStream == null) {
        stagedImportBytes = null
        _backupUiState.value = _backupUiState.value.copy(
            isBusy = false,
            errorMessage = UiText.StringResource(R.string.backup_error_open_read)
        )
        return@launch
    }
    runCatching { mgr.readAndInspectStream(inStream) }.fold(
        onSuccess = { (bytes, header) ->
            stagedImportBytes = bytes
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = false,
                pendingImportUri = sourceUri,
                pendingImportHeader = header
            )
        },
        onFailure = { err ->
            stagedImportBytes = null
            _backupUiState.value = _backupUiState.value.copy(isBusy = false, errorMessage = UserFriendlyErrorMapper.map(err))
        }
    )
}

internal fun SettingsViewModel.confirmSuiteBackupImportImpl(
    passphrase: String,
    restoreMode: BackupRestoreMode,
    importServerCredentials: Boolean
) = viewModelScope.launch {
    val mgr = suiteBackupManager ?: return@launch
    val bytes = stagedImportBytes ?: return@launch
    _backupUiState.value = _backupUiState.value.copy(isBusy = true, statusMessage = null, errorMessage = null)
    runCatching {
        mgr.restoreBackupBytes(
            archiveBytes = bytes,
            passphrase = passphrase.toCharArray(),
            restoreMode = restoreMode,
            importServerCredentials = importServerCredentials
        )
    }.fold(
        onSuccess = { summary ->
            stagedImportBytes = null
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = false,
                pendingImportUri = null,
                pendingImportHeader = null,
                lastRestoreSummary = summary,
                statusMessage = UiText.StringResource(R.string.backup_status_restored)
            )
        },
        onFailure = { err ->
            _backupUiState.value = _backupUiState.value.copy(isBusy = false, errorMessage = UserFriendlyErrorMapper.map(err))
        }
    )
}

internal fun SettingsViewModel.confirmUnattendedBackupImportImpl(
    recoveryKeyUri: Uri,
    recoveryPassphrase: String,
    restoreMode: BackupRestoreMode,
    importServerCredentials: Boolean
) = viewModelScope.launch {
    val mgr = suiteBackupManager ?: return@launch
    val ctx = appContext ?: return@launch
    val archiveBytes = stagedImportBytes ?: return@launch
    _backupUiState.value = _backupUiState.value.copy(isBusy = true, statusMessage = null, errorMessage = null)
    runCatching {
        val recoveryBytes = ctx.contentResolver.openInputStream(recoveryKeyUri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Could not read .1337recoverykey file.")
        mgr.restoreUnattendedBackupBytes(
            archiveBytes = archiveBytes,
            recoveryKeyBytes = recoveryBytes,
            recoveryPassphrase = recoveryPassphrase.toCharArray(),
            restoreMode = restoreMode,
            importServerCredentials = importServerCredentials
        )
    }.fold(
        onSuccess = { summary ->
            stagedImportBytes = null
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = false,
                pendingImportUri = null,
                pendingImportHeader = null,
                lastRestoreSummary = summary,
                statusMessage = UiText.StringResource(R.string.backup_status_restored)
            )
        },
        onFailure = { err ->
            _backupUiState.value = _backupUiState.value.copy(isBusy = false, errorMessage = UserFriendlyErrorMapper.map(err))
        }
    )
}

internal fun SettingsViewModel.generateAndSavePqRecoveryKeyImpl(targetUri: Uri, passphrase: String) = viewModelScope.launch {
    val ctx = appContext ?: return@launch
    _backupUiState.value = _backupUiState.value.copy(isBusy = true, statusMessage = null, errorMessage = null)
    val passChars = passphrase.toCharArray()
    try {
        runCatching {
            val bundle = withContext(Dispatchers.Default) {
                PostQuantumBackupKeyManager.generateAndExportRecoveryKey(passChars)
            }
            val out = ctx.contentResolver.openOutputStream(targetUri)
                ?: throw IllegalStateException("Could not open .1337recoverykey destination.")
            out.use {
                it.write(bundle.encryptedRecoveryKeyBytes)
                it.flush()
            }
            settingsPrefs.setUnattendedPqPublicKey(
                publicKeyBase64 = bundle.publicKey.encodeToBase64(),
                keyIdHex = bundle.publicKey.keyIdHex,
                createdAtMs = System.currentTimeMillis()
            )
            bundle.publicKey.keyIdHex
        }.fold(
            onSuccess = { keyIdHex ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    statusMessage = UiText.StringResource(R.string.pq_backup_status_key_saved, keyIdHex)
                )
            },
            onFailure = { err ->
                _backupUiState.value = _backupUiState.value.copy(isBusy = false, errorMessage = UserFriendlyErrorMapper.map(err))
            }
        )
    } finally {
        Arrays.fill(passChars, '\u0000')
    }
}

internal fun SettingsViewModel.setUnattendedAutoBackupFolderUriImpl(treeUri: Uri) = viewModelScope.launch {
    val ctx = appContext ?: return@launch
    runCatching {
        ctx.contentResolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }
    val label = DocumentFile.fromTreeUri(ctx, treeUri)?.name
        ?.takeIf { it.isNotBlank() }
        ?: treeUri.lastPathSegment.orEmpty()
    settingsPrefs.setUnattendedAutoBackupTree(treeUri.toString(), label)
}

internal fun SettingsViewModel.setUnattendedAutoBackupIntervalHoursImpl(hours: Int) = viewModelScope.launch {
    settingsPrefs.setUnattendedAutoBackupIntervalHours(hours)
    appContext?.let { ctx -> UnattendedBackupWorker.scheduleOrCancel(ctx, hours) }
}

internal fun SettingsViewModel.runUnattendedBackupNowImpl() = viewModelScope.launch {
    val ctx = appContext ?: return@launch
    UnattendedBackupWorker.enqueueOneTimeNow(ctx)
    _backupUiState.value = _backupUiState.value.copy(
        statusMessage = UiText.StringResource(R.string.pq_backup_status_queued),
        errorMessage = null
    )
}

internal fun SettingsViewModel.revokeUnattendedPqPublicKeyImpl() = viewModelScope.launch {
    settingsPrefs.clearUnattendedPqPublicKey()
    appContext?.let { ctx -> UnattendedBackupWorker.scheduleOrCancel(ctx, 0) }
    _backupUiState.value = _backupUiState.value.copy(
        statusMessage = UiText.StringResource(R.string.pq_backup_status_key_removed),
        errorMessage = null
    )
}
