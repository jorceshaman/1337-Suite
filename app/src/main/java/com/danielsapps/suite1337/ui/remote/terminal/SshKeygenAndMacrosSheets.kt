package com.danielsapps.suite1337.ui.remote.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.ssh.SshCommandMacro
import com.danielsapps.suite1337.core.remote.ssh.SshKeyAlgorithm
import com.danielsapps.suite1337.core.remote.ssh.SshStoredKeyMeta
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Arrays

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SshKeygenSheet(
    keys: List<SshStoredKeyMeta>,
    activeSshProfileLabel: String?,
    onGenerateKey: (label: String, algo: SshKeyAlgorithm, passphrase: CharArray?) -> Unit,
    onCopyPublicKey: (SshStoredKeyMeta) -> Unit,
    onApplyToActiveProfile: (SshStoredKeyMeta) -> Unit,
    onPushToAuthorizedKeys: (SshStoredKeyMeta) -> Unit,
    onDeleteKey: (SshStoredKeyMeta) -> Unit,
    onDismiss: () -> Unit
) {
    var keyLabel by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.terminal_keygen_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.terminal_keygen_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            OutlinedTextField(
                value = keyLabel,
                onValueChange = { keyLabel = it },
                label = { Text(stringResource(R.string.terminal_keygen_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text(stringResource(R.string.terminal_keygen_passphrase_label)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val pw = passphrase.takeIf { it.isNotEmpty() }?.toCharArray()
                        passphrase = ""
                        try {
                            onGenerateKey(keyLabel, SshKeyAlgorithm.ED25519, pw)
                        } finally {
                            pw?.let { Arrays.fill(it, '\u0000') }
                        }
                        keyLabel = ""
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Key, contentDescription = null)
                    Text("  " + stringResource(R.string.terminal_keygen_gen_ed25519))
                }
                OutlinedButton(
                    onClick = {
                        val pw = passphrase.takeIf { it.isNotEmpty() }?.toCharArray()
                        passphrase = ""
                        try {
                            onGenerateKey(keyLabel, SshKeyAlgorithm.RSA_4096, pw)
                        } finally {
                            pw?.let { Arrays.fill(it, '\u0000') }
                        }
                        keyLabel = ""
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.terminal_keygen_gen_rsa4096))
                }
            }

            HorizontalDivider()
            if (keys.isEmpty()) {
                Text(stringResource(R.string.terminal_keygen_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                keys.forEach { key ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(key.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                StatusBadgeChip(key.algorithm.label)
                            }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(key.fingerprintSha256, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { onCopyPublicKey(key) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                    Text("  " + stringResource(R.string.terminal_keygen_copy_pub))
                                }
                                if (activeSshProfileLabel != null) {
                                    OutlinedButton(onClick = { onApplyToActiveProfile(key) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.terminal_keygen_apply_profile))
                                    }
                                    OutlinedButton(onClick = { onPushToAuthorizedKeys(key) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.Upload, contentDescription = null)
                                        Text("  " + stringResource(R.string.terminal_keygen_push_auth_keys))
                                    }
                                }
                                TextButton(onClick = { onDeleteKey(key) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null)
                                    Text("  " + stringResource(R.string.terminal_keygen_delete))
                                }
                            }
                        }
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sync_wizard_close_cd))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SshMacrosSheet(
    macros: List<SshCommandMacro>,
    sshProfiles: List<TerminalSshProfileOption>,
    defaultProfileKey: String,
    onSaveMacro: (SshCommandMacro) -> Unit,
    onDeleteMacro: (SshCommandMacro) -> Unit,
    onRunMacro: (SshCommandMacro) -> Unit,
    onDismiss: () -> Unit
) {
    var editingMacro by remember { mutableStateOf<SshCommandMacro?>(null) }

    editingMacro?.let { draft ->
        var name by remember(draft.macroId) { mutableStateOf(draft.name) }
        var command by remember(draft.macroId) { mutableStateOf(draft.command) }
        var workDir by remember(draft.macroId) { mutableStateOf(draft.workingDir) }
        var profileKey by remember(draft.macroId) { mutableStateOf(draft.targetProfileKey) }
        var requireBio by remember(draft.macroId) { mutableStateOf(draft.requireBiometricConfirm) }

        AlertDialog(
            onDismissRequest = { editingMacro = null },
            title = { Text(stringResource(R.string.terminal_macros_new_btn)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.terminal_macros_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(command, { command = it }, label = { Text(stringResource(R.string.terminal_macros_cmd_label)) }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(workDir, { workDir = it }, label = { Text(stringResource(R.string.terminal_macros_workdir_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (sshProfiles.isNotEmpty()) {
                        Text(stringResource(R.string.terminal_macros_host_label), style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            sshProfiles.forEach { p ->
                                androidx.compose.material3.FilterChip(
                                    selected = profileKey == p.profileKey,
                                    onClick = { profileKey = p.profileKey },
                                    label = { Text(p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.terminal_macros_biometric_label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        SuiteSwitch(requireBio, { requireBio = it })
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (command.isNotBlank()) {
                            onSaveMacro(draft.copy(name = name, command = command, workingDir = workDir, targetProfileKey = profileKey, requireBiometricConfirm = requireBio))
                            editingMacro = null
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.terminal_macros_save_btn)) }
            },
            dismissButton = {
                TextButton(onClick = { editingMacro = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.terminal_macros_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        editingMacro = SshCommandMacro(name = "", command = "", targetProfileKey = defaultProfileKey)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text("  " + stringResource(R.string.terminal_macros_new_btn))
                }
            }
            HorizontalDivider()
            if (macros.isEmpty()) {
                Text(stringResource(R.string.terminal_macros_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                macros.forEach { macro ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(macro.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(macro.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { onRunMacro(macro) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Text("  " + stringResource(R.string.terminal_macros_run_btn))
                                }
                                OutlinedButton(onClick = { editingMacro = macro }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.sync_btn_edit))
                                }
                                TextButton(onClick = { onDeleteMacro(macro) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null)
                                    Text("  " + stringResource(R.string.common_delete))
                                }
                            }
                        }
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text(stringResource(R.string.sync_wizard_close_cd)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SshMacroOutputSheet(
    macroName: String,
    isRunning: Boolean,
    stdoutText: String,
    stderrText: String,
    exitCode: Int?,
    durationMs: Long,
    onStop: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.terminal_macros_output_title, macroName), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            StatusBadgeChip(
                text = if (isRunning) stringResource(R.string.terminal_macros_running)
                else stringResource(R.string.terminal_macros_exit_code, exitCode ?: -1, durationMs)
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 380.dp)
                        .background(Color(0xFF0B0E14), RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (stdoutText.isNotEmpty()) {
                        Text(stdoutText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = Color(0xFFE6EDF3))
                    }
                    if (stderrText.isNotEmpty()) {
                        Text(stderrText, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFF7A85))
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (isRunning) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Stop, contentDescription = null)
                        Text("  " + stringResource(R.string.terminal_macros_stop_btn))
                    }
                } else {
                    OutlinedButton(
                        onClick = { onCopy(listOf(stdoutText, stderrText).filter { it.isNotBlank() }.joinToString("\n")) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                        Text("  " + stringResource(R.string.terminal_macros_copy_output))
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.sync_wizard_close_cd)) }
            }
        }
    }
}
