package com.danielsapps.suite1337.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.SuiteBackupCrypto
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnattendedPqBackupSettingsCard(
    settings: AppSettings,
    isBusy: Boolean,
    onRequestPrivacyUnlock: (reason: String, onUnlocked: () -> Unit) -> Unit,
    onGenerateAndSaveRecoveryKey: (targetUri: Uri, passphrase: String) -> Unit,
    onSetAutoBackupFolderUri: (treeUri: Uri) -> Unit,
    onSetAutoBackupIntervalHours: (hours: Int) -> Unit,
    onSetAutoBackupIncludeCredentials: (include: Boolean) -> Unit,
    onRunUnattendedBackupNow: () -> Unit,
    onRevokePublicKey: () -> Unit,
) {
    val resources = LocalResources.current
    var recoveryPass by remember { mutableStateOf("") }
    var recoveryConfirm by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }

    val hasKey = settings.unattendedPqPublicKeyBase64.isNotBlank() && settings.unattendedPqKeyIdHex.isNotBlank()
    val passValid = recoveryPass.length >= SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH && recoveryPass == recoveryConfirm

    val saveKeyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { targetUri ->
        if (targetUri != null && passValid) {
            val passCopy = recoveryPass
            recoveryPass = ""
            recoveryConfirm = ""
            onGenerateAndSaveRecoveryKey(targetUri, passCopy)
        }
    }

    val pickFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            onSetAutoBackupFolderUri(treeUri)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(R.string.pq_backup_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = true)
                )
            }

            Text(
                text = stringResource(R.string.pq_backup_card_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(
                    text = if (hasKey) {
                        stringResource(R.string.pq_backup_key_active_badge, settings.unattendedPqKeyIdHex)
                    } else {
                        stringResource(R.string.pq_backup_key_missing_badge)
                    }
                )
                if (hasKey && settings.unattendedAutoBackupLastRunAtMs > 0L) {
                    val lastRunFormatted = remember(settings.unattendedAutoBackupLastRunAtMs) {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(settings.unattendedAutoBackupLastRunAtMs))
                    }
                    StatusBadgeChip(text = stringResource(R.string.pq_backup_last_run_badge, lastRunFormatted))
                }
            }

            HorizontalDivider()

            Text(
                text = stringResource(
                    if (hasKey) R.string.pq_backup_rotate_key_title else R.string.pq_backup_generate_key_title
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            OutlinedTextField(
                value = recoveryPass,
                onValueChange = { recoveryPass = it },
                label = {
                    Text(stringResource(R.string.pq_backup_passphrase_label, SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH))
                },
                singleLine = true,
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPass = !showPass }) {
                        Icon(
                            imageVector = if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = stringResource(
                                if (showPass) R.string.common_hide_passphrase else R.string.common_show_passphrase
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = recoveryConfirm,
                onValueChange = { recoveryConfirm = it },
                label = { Text(stringResource(R.string.backup_confirm_passphrase_label)) },
                singleLine = true,
                isError = recoveryConfirm.isNotEmpty() && recoveryConfirm != recoveryPass,
                supportingText = if (recoveryConfirm.isNotEmpty() && recoveryConfirm != recoveryPass) {
                    { Text(stringResource(R.string.backup_passphrase_mismatch)) }
                } else {
                    null
                },
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                        saveKeyLauncher.launch("1337_suite_recovery_$stamp.1337recoverykey")
                    },
                    enabled = passValid && !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.pq_backup_generate_btn),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (hasKey) {
                    TextButton(
                        onClick = onRevokePublicKey,
                        enabled = !isBusy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.pq_backup_revoke_btn))
                    }
                }
            }

            if (hasKey) {
                HorizontalDivider()
                val scheduleOptions = listOf(0, 24, 168)
                val scheduleLabels = mapOf(
                    0 to stringResource(R.string.pq_backup_schedule_off),
                    24 to stringResource(R.string.pq_backup_schedule_daily),
                    168 to stringResource(R.string.pq_backup_schedule_weekly)
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.pq_backup_schedule_title),
                    options = scheduleOptions,
                    selectedOption = scheduleOptions.firstOrNull { it == settings.unattendedAutoBackupIntervalHours } ?: 0,
                    optionLabel = { scheduleLabels[it] ?: it.toString() },
                    onOptionSelected = onSetAutoBackupIntervalHours
                )

                OutlinedButton(
                    onClick = { pickFolderLauncher.launch(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (settings.unattendedAutoBackupFolderLabel.isNotBlank()) {
                            stringResource(R.string.pq_backup_folder_selected, settings.unattendedAutoBackupFolderLabel)
                        } else {
                            stringResource(R.string.pq_backup_folder_pick)
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = settings.unattendedAutoBackupIncludeCredentials,
                        onCheckedChange = { checked ->
                            if (checked && settings.requirePrivacyAuth) {
                                onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_export_credentials)) {
                                    onSetAutoBackupIncludeCredentials(true)
                                }
                            } else {
                                onSetAutoBackupIncludeCredentials(checked)
                            }
                        }
                    )
                    Text(
                        text = stringResource(R.string.pq_backup_include_creds_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f, fill = true)
                    )
                }

                OutlinedButton(
                    onClick = onRunUnattendedBackupNow,
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.pq_backup_run_now_btn))
                }
            }
        }
    }
}
