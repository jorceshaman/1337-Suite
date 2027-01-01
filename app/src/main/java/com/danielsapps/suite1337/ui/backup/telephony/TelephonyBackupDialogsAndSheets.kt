package com.danielsapps.suite1337.ui.backup.telephony

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupFileInfo
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupFilter
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupTargetRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount

@Composable
internal fun TelephonyPassphraseDialog(
    hasSaved: Boolean,
    onDismiss: () -> Unit,
    onSave: (CharArray?) -> Unit
) {
    var pwd by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.telephony_backup_passphrase_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.telephony_backup_passphrase_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = pwd,
                    onValueChange = { pwd = it },
                    label = { Text(stringResource(R.string.telephony_backup_enter_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(pwd.toCharArray()); onDismiss() }) {
                Text(stringResource(R.string.telephony_backup_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (hasSaved) {
                    TextButton(onClick = { onSave(null); onDismiss() }) {
                        Text(stringResource(R.string.telephony_backup_passphrase_clear))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.telephony_backup_cancel))
                }
            }
        }
    )
}

@Composable
internal fun TelephonyFiltersDialog(
    current: TelephonyBackupFilter,
    onDismiss: () -> Unit,
    onSave: (Boolean, Boolean, Boolean, Boolean, String) -> Unit
) {
    var includeSms by remember { mutableStateOf(current.includeSms) }
    var includeMms by remember { mutableStateOf(current.includeMms) }
    var includeMedia by remember { mutableStateOf(current.includeMmsMedia) }
    var includeCalls by remember { mutableStateOf(current.includeCalls) }
    var whitelist by remember { mutableStateOf(current.allowedAddresses.joinToString(", ")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.telephony_backup_filters_btn)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterCheckRow(stringResource(R.string.telephony_backup_include_sms), includeSms) { includeSms = it }
                FilterCheckRow(stringResource(R.string.telephony_backup_include_mms), includeMms) { includeMms = it }
                FilterCheckRow(stringResource(R.string.telephony_backup_include_mms_media), includeMedia) { includeMedia = it }
                FilterCheckRow(stringResource(R.string.telephony_backup_include_calls), includeCalls) { includeCalls = it }
                OutlinedTextField(
                    value = whitelist,
                    onValueChange = { whitelist = it },
                    label = { Text(stringResource(R.string.telephony_backup_whitelist_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(includeSms, includeMms, includeMedia, includeCalls, whitelist); onDismiss() }) {
                Text(stringResource(R.string.telephony_backup_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.telephony_backup_cancel)) }
        }
    )
}

@Composable
private fun FilterCheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun TelephonyAddTargetDialog(
    mounts: List<ExplorerMount>,
    onDismiss: () -> Unit,
    onAdd: (TelephonyBackupTargetRef) -> Unit
) {
    var selectedMount by remember { mutableStateOf(mounts.firstOrNull()) }
    var path by remember { mutableStateOf("/1337 Suite/Backups/SMS & Calls") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.telephony_backup_targets_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.telephony_backup_targets_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                mounts.take(8).forEach { mount ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { selectedMount = mount },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selectedMount?.mountId == mount.mountId, onClick = { selectedMount = mount })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mount.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(mount.providerType.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(R.string.telephony_backup_target_path_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = selectedMount != null && path.isNotBlank(),
                onClick = {
                    val m = selectedMount ?: return@Button
                    onAdd(
                        TelephonyBackupTargetRef(
                            mountId = m.mountId,
                            folderPath = path.trim(),
                            displayLabel = m.displayName,
                            providerLabel = m.providerType.label
                        )
                    )
                    onDismiss()
                }
            ) { Text(stringResource(R.string.telephony_backup_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.telephony_backup_cancel)) }
        }
    )
}

@Composable
internal fun TelephonyQrDropDialog(
    url: String,
    bitmap: Bitmap?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.telephony_backup_qr_title)) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = url,
                        modifier = Modifier.size(210.dp)
                    )
                }
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.telephony_backup_qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text(stringResource(R.string.telephony_backup_close)) }
        }
    )
}

@Composable
internal fun TelephonyFreeSpaceConfirmDialogs(
    verifiedFileName: String,
    onDismiss: () -> Unit,
    onConfirmDelete: (olderThanDays: Int, includeCalls: Boolean) -> Unit
) {
    var step by remember { mutableIntStateOf(1) }
    var days by remember { mutableIntStateOf(90) }
    var includeCalls by remember { mutableStateOf(false) }

    if (step == 1) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.telephony_backup_free_step1_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.telephony_backup_free_step1_body, verifiedFileName))
                    listOf(
                        30 to R.string.telephony_backup_free_days_30,
                        90 to R.string.telephony_backup_free_days_90,
                        180 to R.string.telephony_backup_free_days_180,
                        365 to R.string.telephony_backup_free_days_365
                    ).forEach { (d, labelRes) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { days = d },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = days == d, onClick = { days = d })
                            Text(stringResource(labelRes))
                        }
                    }
                    FilterCheckRow(stringResource(R.string.telephony_backup_include_calls_cleanup), includeCalls) { includeCalls = it }
                }
            },
            confirmButton = {
                Button(onClick = { step = 2 }) { Text(stringResource(R.string.telephony_backup_free_confirm_btn)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.telephony_backup_cancel)) }
            }
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.telephony_backup_free_step2_title)) },
            text = { Text(stringResource(R.string.telephony_backup_free_step2_body, days)) },
            confirmButton = {
                Button(onClick = { onConfirmDelete(days, includeCalls); onDismiss() }) {
                    Text(stringResource(R.string.telephony_backup_free_confirm_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.telephony_backup_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TelephonyBackupListSheet(
    backups: List<TelephonyBackupFileInfo>,
    onDismiss: () -> Unit,
    onBrowse: (TelephonyBackupFileInfo) -> Unit,
    onRestore: (TelephonyBackupFileInfo) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.telephony_backup_view_backups),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (backups.isEmpty()) {
                Text(
                    text = stringResource(R.string.telephony_backup_no_files),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(backups, key = { "${it.mountId}::${it.path}" }) { item ->
                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(
                                text = item.fileName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis
                            )
                            Text(
                                text = "${item.targetLabel} • ${TelephonyBackupRules.formatSyncTechReadableDate(item.lastModifiedMs)} • ${item.sizeBytes / 1024L} KB",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                OutlinedButton(onClick = { onDismiss(); onBrowse(item) }) {
                                    Text(stringResource(R.string.telephony_backup_open_viewer))
                                }
                                Button(onClick = { onDismiss(); onRestore(item) }) {
                                    Text(stringResource(R.string.telephony_backup_restore_action))
                                }
                            }
                            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TelephonyRestorePasswordDialog(
    fileName: String,
    onDismiss: () -> Unit,
    onSubmit: (CharArray) -> Unit
) {
    var pwd by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.telephony_backup_enter_password)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
                OutlinedTextField(
                    value = pwd,
                    onValueChange = { pwd = it },
                    label = { Text(stringResource(R.string.telephony_backup_enter_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = pwd.isNotEmpty(),
                onClick = {
                    val chars = pwd.toCharArray()
                    pwd = ""
                    onSubmit(chars)
                }
            ) { Text(stringResource(R.string.telephony_viewer_unlock)) }
        },
        dismissButton = {
            TextButton(onClick = { pwd = ""; onDismiss() }) {
                Text(stringResource(R.string.telephony_backup_cancel))
            }
        }
    )
}
