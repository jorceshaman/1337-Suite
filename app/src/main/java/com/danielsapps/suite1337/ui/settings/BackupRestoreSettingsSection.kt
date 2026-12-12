package com.danielsapps.suite1337.ui.settings

import androidx.compose.ui.platform.LocalResources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupCrypto
import com.danielsapps.suite1337.core.backup.SuiteBackupInspectResult
import com.danielsapps.suite1337.core.backup.SuiteRestoreSummary
import com.danielsapps.suite1337.core.ui.UiText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BackupRestoreUiState(
    val isBusy: Boolean = false,
    val pendingImportUri: Uri? = null,
    val pendingImportHeader: SuiteBackupInspectResult? = null,
    val lastRestoreSummary: SuiteRestoreSummary? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
)

@Composable
fun BackupRestoreSettingsSection(
    uiState: BackupRestoreUiState,
    requirePrivacyAuth: Boolean,
    onRequestPrivacyUnlock: (reason: String, onUnlocked: () -> Unit) -> Unit,
    onExportBackupToUri: (targetUri: Uri, passphrase: String, includeServerCredentials: Boolean) -> Unit,
    onStageImportUri: (sourceUri: Uri) -> Unit,
    onDismissPendingImport: () -> Unit,
    onConfirmImport: (passphrase: String, restoreMode: BackupRestoreMode, importServerCredentials: Boolean) -> Unit,
    onConfirmUnattendedImport: (recoveryKeyUri: Uri, recoveryPassphrase: String, restoreMode: BackupRestoreMode, importServerCredentials: Boolean) -> Unit = { _, _, _, _ -> },
) {
    val resources = LocalResources.current
    var exportPassphrase by remember { mutableStateOf("") }
    var exportConfirm by remember { mutableStateOf("") }
    var showExportPass by remember { mutableStateOf(false) }
    var includeCredentialsOnExport by remember { mutableStateOf(false) }

    var importPassphrase by remember { mutableStateOf("") }
    var showImportPass by remember { mutableStateOf(false) }
    var restoreMode by remember { mutableStateOf(BackupRestoreMode.MERGE) }
    var importCredentialsOnRestore by remember { mutableStateOf(false) }
    var selectedRecoveryKeyUri by remember { mutableStateOf<Uri?>(null) }

    val openRecoveryKeyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { keyUri ->
        if (keyUri != null) {
            selectedRecoveryKeyUri = keyUri
        }
    }

    val exportValid = exportPassphrase.length >= SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH &&
        exportPassphrase == exportConfirm

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { targetUri ->
        if (targetUri != null && exportValid) {
            onExportBackupToUri(targetUri, exportPassphrase, includeCredentialsOnExport)
            exportPassphrase = ""
            exportConfirm = ""
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { sourceUri ->
        if (sourceUri != null) {
            importPassphrase = ""
            importCredentialsOnRestore = false
            onStageImportUri(sourceUri)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(R.string.backup_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }

            Text(
                text = stringResource(R.string.backup_section_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.backup_export_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            OutlinedTextField(
                value = exportPassphrase,
                onValueChange = { exportPassphrase = it },
                label = {
                    Text(stringResource(R.string.backup_export_passphrase_label, SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH))
                },
                singleLine = true,
                visualTransformation = if (showExportPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showExportPass = !showExportPass }) {
                        Icon(
                            imageVector = if (showExportPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = stringResource(
                                if (showExportPass) R.string.common_hide_passphrase else R.string.common_show_passphrase
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = exportConfirm,
                onValueChange = { exportConfirm = it },
                label = { Text(stringResource(R.string.backup_confirm_passphrase_label)) },
                singleLine = true,
                isError = exportConfirm.isNotEmpty() && exportConfirm != exportPassphrase,
                supportingText = if (exportConfirm.isNotEmpty() && exportConfirm != exportPassphrase) {
                    { Text(stringResource(R.string.backup_passphrase_mismatch)) }
                } else {
                    null
                },
                visualTransformation = if (showExportPass) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = includeCredentialsOnExport,
                    onCheckedChange = { checked ->
                        if (checked && requirePrivacyAuth) {
                            onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_export_credentials)) {
                                includeCredentialsOnExport = true
                            }
                        } else {
                            includeCredentialsOnExport = checked
                        }
                    },
                )
                Column(modifier = Modifier.weight(1f, fill = true)) {
                    Text(
                        text = stringResource(R.string.backup_include_creds_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(R.string.backup_include_creds_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        createBackupLauncher.launch("1337_suite_backup_$stamp.1337backup")
                    },
                    enabled = exportValid && !uiState.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (uiState.isBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.backup_export_button), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    onClick = { openBackupLauncher.launch(arrayOf("*/*")) },
                    enabled = !uiState.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.RestorePage, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.backup_import_button), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            uiState.errorMessage?.let { err ->
                val resolvedErr = err.asString()
                if (resolvedErr.isNotBlank()) {
                    ElevatedCard(
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = resolvedErr,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }

            uiState.statusMessage?.let { msg ->
                val resolvedMsg = msg.asString()
                if (resolvedMsg.isNotBlank()) {
                    Text(
                        text = resolvedMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.heightIn(min = 18.dp),
                    )
                }
            }

            uiState.lastRestoreSummary?.let { summary ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.backup_restore_summary_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val credsStatus = when {
                            summary.serverConfigsRestoredCount > 0 ->
                                pluralStringResource(
                                    R.plurals.backup_restored_servers_count,
                                    summary.serverConfigsRestoredCount,
                                    summary.serverConfigsRestoredCount
                                )
                            summary.skippedServerCredentialsPresentInFile ->
                                stringResource(R.string.backup_creds_skipped)
                            else ->
                                stringResource(R.string.backup_creds_not_present)
                        }
                        Text(
                            text = stringResource(
                                R.string.backup_restore_summary_body,
                                summary.enhancerPresetsCount,
                                summary.workflowPresetsCount,
                                summary.mediaPresetsCount,
                                summary.syncProfilesCount,
                                summary.customModelEntriesCount,
                                credsStatus
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (summary.missingCustomModelWeights.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.backup_missing_weights,
                                    summary.missingCustomModelWeights.joinToString(", ")
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
            }
        }
    }

    val header = uiState.pendingImportHeader
    if (uiState.pendingImportUri != null && header != null) {
        AlertDialog(
            onDismissRequest = onDismissPendingImport,
            title = { Text(stringResource(R.string.backup_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val credsLabel = stringResource(
                        if (header.includesServerCredentials) {
                            R.string.backup_dialog_meta_with_creds
                        } else {
                            R.string.backup_dialog_meta_no_creds
                        }
                    )
                    val metaText = when {
                        header.isUnattendedHybridPq -> stringResource(
                            R.string.backup_dialog_meta_v2_pq,
                            header.formatVersion,
                            header.keyIdHex.orEmpty(),
                            credsLabel
                        )
                        header.formatVersion >= 2 -> stringResource(
                            R.string.backup_dialog_meta_v2_argon2,
                            header.formatVersion,
                            header.argon2MemoryKiB,
                            header.argon2Iterations,
                            header.argon2Lanes,
                            credsLabel
                        )
                        else -> stringResource(
                            R.string.backup_dialog_meta,
                            header.formatVersion,
                            header.pbkdf2Iterations,
                            credsLabel
                        )
                    }
                    Text(
                        text = metaText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Text(stringResource(R.string.backup_dialog_restore_mode), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BackupRestoreMode.entries.forEach { mode ->
                            FilterChip(
                                selected = restoreMode == mode,
                                onClick = { restoreMode = mode },
                                label = { Text(stringResource(mode.labelRes), maxLines = 2) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(restoreMode.descriptionRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (header.includesServerCredentials) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = importCredentialsOnRestore,
                                onCheckedChange = { checked ->
                                    if (checked && requirePrivacyAuth) {
                                        onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_restore_credentials)) {
                                            importCredentialsOnRestore = true
                                        }
                                    } else {
                                        importCredentialsOnRestore = checked
                                    }
                                },
                            )
                            Text(
                                text = stringResource(R.string.backup_dialog_restore_creds),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f, fill = true),
                            )
                        }
                    }

                    if (header.isUnattendedHybridPq) {
                        OutlinedButton(
                            onClick = { openRecoveryKeyLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (selectedRecoveryKeyUri != null) {
                                        R.string.backup_dialog_recovery_key_selected
                                    } else {
                                        R.string.backup_dialog_pick_recovery_key
                                    }
                                )
                            )
                        }
                    }

                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = { importPassphrase = it },
                        label = {
                            Text(
                                stringResource(
                                    if (header.isUnattendedHybridPq) {
                                        R.string.backup_dialog_recovery_passphrase_label
                                    } else {
                                        R.string.backup_dialog_passphrase_label
                                    }
                                )
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showImportPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showImportPass = !showImportPass }) {
                                Icon(
                                    imageVector = if (showImportPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(
                                        if (showImportPass) R.string.common_hide_passphrase else R.string.common_show_passphrase
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pass = importPassphrase
                        val recUri = selectedRecoveryKeyUri
                        importPassphrase = ""
                        selectedRecoveryKeyUri = null
                        if (header.isUnattendedHybridPq && recUri != null) {
                            onConfirmUnattendedImport(recUri, pass, restoreMode, importCredentialsOnRestore)
                        } else {
                            onConfirmImport(pass, restoreMode, importCredentialsOnRestore)
                        }
                    },
                    enabled = importPassphrase.isNotEmpty() &&
                        (!header.isUnattendedHybridPq || selectedRecoveryKeyUri != null) &&
                        !uiState.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.backup_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissPendingImport,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
