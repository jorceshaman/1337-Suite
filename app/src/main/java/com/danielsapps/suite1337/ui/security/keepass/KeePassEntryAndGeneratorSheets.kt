package com.danielsapps.suite1337.ui.security.keepass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.security.keepass.KeePassBinaryAttachment
import com.danielsapps.suite1337.core.security.keepass.KeePassCustomField
import com.danielsapps.suite1337.core.security.keepass.KeePassFormatVersion
import com.danielsapps.suite1337.core.security.keepass.KeePassGroup
import com.danielsapps.suite1337.core.security.keepass.KeePassOuterCipher
import com.danielsapps.suite1337.core.security.keepass.KeePassPasswordGenerator
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultBookmark
import com.danielsapps.suite1337.core.security.keepass.PasswordGeneratorOptions
import com.danielsapps.suite1337.core.security.keepass.PasswordStrengthTier
import com.danielsapps.suite1337.core.security.keepass.ProtectedSecretValue
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.util.Arrays
import java.util.UUID

@Composable
internal fun KeePassFilePickerDialog(
    title: String,
    mounts: List<ExplorerMount>,
    pickFolderOnly: Boolean,
    filterExt: String?,
    onListDirectory: suspend (String, String, String?) -> List<ExplorerNode>,
    onPicked: (mountId: String, path: String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedMountId by remember { mutableStateOf(mounts.firstOrNull()?.mountId.orEmpty()) }
    var currentPath by remember { mutableStateOf(mounts.firstOrNull()?.rootPath ?: "/") }
    var nodes by remember { mutableStateOf<List<ExplorerNode>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(selectedMountId, currentPath) {
        if (selectedMountId.isBlank()) return@LaunchedEffect
        isLoading = true
        nodes = onListDirectory(selectedMountId, currentPath, if (pickFolderOnly) ".__none__" else filterExt)
        isLoading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (mounts.isNotEmpty()) {
                    val mountOptions = mounts.map { it.mountId to it.displayName }
                    val selectedPair = mountOptions.firstOrNull { it.first == selectedMountId } ?: mountOptions.first()
                    SettingsDropdownRow(
                        title = stringResource(R.string.keepass_storage_mount_label),
                        options = mountOptions,
                        selectedOption = selectedPair,
                        optionLabel = { it.second },
                        onOptionSelected = { (id, _) ->
                            selectedMountId = id
                            currentPath = mounts.firstOrNull { it.mountId == id }?.rootPath ?: "/"
                        }
                    )
                }
                Text(currentPath, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                val rootPath = mounts.firstOrNull { it.mountId == selectedMountId }?.rootPath ?: "/"
                val parentPath = ExplorerPathUtils.parentPath(currentPath, rootPath)
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    if (parentPath != null) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { currentPath = parentPath }.padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.keepass_picker_parent_dir), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    items(nodes, key = { it.path }) { n ->
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                if (n.isDirectory) currentPath = n.path
                                else if (!pickFolderOnly) onPicked(selectedMountId, n.path)
                            }.padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp), tint = if (n.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(8.dp))
                            Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pickFolderOnly) {
                Button(onClick = { onPicked(selectedMountId, currentPath) }) {
                    Text(stringResource(R.string.keepass_picker_use_folder))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
internal fun KeePassCreateVaultDialog(
    mounts: List<ExplorerMount>,
    canUseBiometric: Boolean,
    onListDirectory: suspend (String, String, String?) -> List<ExplorerNode>,
    onConfirm: (String, String, String, String, CharArray?, String?, String?, KeePassFormatVersion, KeePassOuterCipher, Boolean, Boolean, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var vaultName by remember { mutableStateOf("My Vault") }
    var fileName by remember { mutableStateOf("passwords.kdbx") }
    var mountId by remember { mutableStateOf(mounts.firstOrNull()?.mountId.orEmpty()) }
    var folderPath by remember { mutableStateOf(mounts.firstOrNull()?.rootPath ?: "/") }
    var pw by remember { mutableStateOf("") }
    var confirmPw by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(KeePassFormatVersion.V4_1) }
    var cipher by remember { mutableStateOf(KeePassOuterCipher.CHACHA20) }
    var kdfChoice by remember { mutableStateOf("ARGON2ID") }
    var keyfileMountId by remember { mutableStateOf<String?>(null) }
    var keyfilePath by remember { mutableStateOf<String?>(null) }
    var enrollBio by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var showKeyfilePicker by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val mismatchMsg = stringResource(R.string.keepass_error_password_mismatch)
    val credReqMsg = stringResource(R.string.keepass_error_credentials_required)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.keepass_create_dialog_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = vaultName, onValueChange = { vaultName = it }, label = { Text(stringResource(R.string.keepass_vault_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = fileName, onValueChange = { fileName = it }, label = { Text(stringResource(R.string.keepass_vault_filename_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { showFolderPicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(folderPath, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedTextField(value = pw, onValueChange = { pw = it; errorText = null }, label = { Text(stringResource(R.string.keepass_master_password_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = confirmPw, onValueChange = { confirmPw = it; errorText = null }, label = { Text(stringResource(R.string.keepass_confirm_password_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                val fmtOptions = listOf(
                    KeePassFormatVersion.V4_1 to stringResource(R.string.keepass_format_v4_1),
                    KeePassFormatVersion.V4_0 to stringResource(R.string.keepass_format_v4_0),
                    KeePassFormatVersion.V3_1 to stringResource(R.string.keepass_format_v3_1)
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.keepass_format_label),
                    options = fmtOptions,
                    selectedOption = fmtOptions.first { it.first == format },
                    optionLabel = { it.second },
                    onOptionSelected = { format = it.first }
                )
                val cipherOptions = listOf(
                    KeePassOuterCipher.CHACHA20 to stringResource(R.string.keepass_cipher_chacha20),
                    KeePassOuterCipher.AES_256_CBC to stringResource(R.string.keepass_cipher_aes256)
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.keepass_vault_cipher_label),
                    options = cipherOptions,
                    selectedOption = cipherOptions.first { it.first == cipher },
                    optionLabel = { it.second },
                    onOptionSelected = { cipher = it.first }
                )
                if (format.isV4) {
                    val kdfOptions = listOf(
                        "ARGON2ID" to stringResource(R.string.keepass_kdf_argon2id),
                        "ARGON2D" to stringResource(R.string.keepass_kdf_argon2d),
                        "AES" to stringResource(R.string.keepass_kdf_aes)
                    )
                    SettingsDropdownRow(
                        title = stringResource(R.string.keepass_kdf_label),
                        options = kdfOptions,
                        selectedOption = kdfOptions.first { it.first == kdfChoice },
                        optionLabel = { it.second },
                        onOptionSelected = { kdfChoice = it.first }
                    )
                }
                OutlinedButton(onClick = { showKeyfilePicker = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(keyfilePath?.substringAfterLast('/') ?: stringResource(R.string.keepass_pick_keyfile_btn))
                }
                if (canUseBiometric) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = enrollBio, onCheckedChange = { enrollBio = it })
                        Text(stringResource(R.string.keepass_biometric_enroll_label), style = MaterialTheme.typography.bodySmall)
                    }
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (pw.isEmpty() && keyfilePath == null) { errorText = credReqMsg; return@Button }
                if (pw != confirmPw) { errorText = mismatchMsg; return@Button }
                val pwChars = if (pw.isNotEmpty()) pw.toCharArray() else null
                pw = ""; confirmPw = ""
                onConfirm(vaultName, mountId, folderPath, fileName, pwChars, keyfileMountId, keyfilePath, format, cipher, kdfChoice == "ARGON2ID", kdfChoice == "ARGON2D", enrollBio)
            }) { Text(stringResource(R.string.keepass_action_create_vault)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
    if (showFolderPicker) {
        KeePassFilePickerDialog(stringResource(R.string.keepass_folder_path_label), mounts, true, null, onListDirectory, { m, p -> mountId = m; folderPath = p; showFolderPicker = false }, { showFolderPicker = false })
    }
    if (showKeyfilePicker) {
        KeePassFilePickerDialog(stringResource(R.string.keepass_keyfile_label), mounts, false, null, onListDirectory, { m, p -> keyfileMountId = m; keyfilePath = p; showKeyfilePicker = false }, { showKeyfilePicker = false })
    }
}

@Composable
internal fun KeePassUnlockVaultDialog(
    bookmark: KeePassVaultBookmark,
    mounts: List<ExplorerMount>,
    canUseBiometric: Boolean,
    onListDirectory: suspend (String, String, String?) -> List<ExplorerNode>,
    onUnlock: (CharArray?, String?, String?, Boolean) -> Unit,
    onBiometric: () -> Unit,
    onDismiss: () -> Unit
) {
    var pw by remember { mutableStateOf("") }
    var keyfileMountId by remember { mutableStateOf(bookmark.keyfileMountId) }
    var keyfilePath by remember { mutableStateOf(bookmark.keyfilePath) }
    var enrollBio by remember { mutableStateOf(bookmark.biometricEnabled) }
    var showKeyfilePicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.keepass_unlock_dialog_title, bookmark.displayName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = pw, onValueChange = { pw = it }, label = { Text(stringResource(R.string.keepass_master_password_label)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showKeyfilePicker = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(keyfilePath?.substringAfterLast('/') ?: stringResource(R.string.keepass_pick_keyfile_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (keyfilePath != null) {
                        TextButton(onClick = { keyfileMountId = null; keyfilePath = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.keepass_clear_keyfile_btn))
                        }
                    }
                }
                if (canUseBiometric) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = enrollBio, onCheckedChange = { enrollBio = it })
                        Text(stringResource(R.string.keepass_biometric_enroll_label), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (bookmark.biometricEnabled && canUseBiometric) {
                    OutlinedButton(onClick = onBiometric, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.keepass_action_unlock_biometric))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chars = if (pw.isNotEmpty()) pw.toCharArray() else null
                    pw = ""
                    onUnlock(chars, keyfileMountId, keyfilePath, enrollBio)
                },
                enabled = pw.isNotEmpty() || keyfilePath != null
            ) { Text(stringResource(R.string.keepass_action_unlock)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
    if (showKeyfilePicker) {
        KeePassFilePickerDialog(stringResource(R.string.keepass_keyfile_label), mounts, false, null, onListDirectory, { m, p -> keyfileMountId = m; keyfilePath = p; showKeyfilePicker = false }, { showKeyfilePicker = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun KeePassEntryEditorSheet(
    existingItem: KeePassEntryDisplayItem?,
    groups: List<KeePassGroup>,
    defaultGroupUuid: UUID,
    onSave: (UUID, UUID?, String, String, CharArray, String, String, String, String, List<KeePassCustomField>, List<KeePassBinaryAttachment>) -> Unit,
    onDeleteOrTrash: (UUID) -> Unit,
    onRestore: (UUID) -> Unit,
    onCopySensitive: (String, CharArray) -> Unit,
    onCopyPlain: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    val entry = existingItem?.entry
    var selectedGroupUuid by remember { mutableStateOf(existingItem?.groupUuid ?: defaultGroupUuid) }
    var title by remember { mutableStateOf(entry?.title.orEmpty()) }
    var username by remember { mutableStateOf(entry?.username.orEmpty()) }
    var password by remember { mutableStateOf(entry?.password?.unmaskToChars()?.concatToString().orEmpty()) }
    var revealPassword by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf(entry?.url.orEmpty()) }
    var notes by remember { mutableStateOf(entry?.notes.orEmpty()) }
    var tags by remember { mutableStateOf(entry?.tags.orEmpty()) }
    var totpRaw by remember {
        mutableStateOf(
            entry?.findCustomField("otp")?.let { cf ->
                if (cf.isProtected) cf.protectedValue?.unmaskToChars()?.concatToString().orEmpty() else cf.plainValue
            }.orEmpty()
        )
    }
    var customFields by remember {
        mutableStateOf(entry?.customFields?.filterNot { it.key.equals("otp", ignoreCase = true) }.orEmpty())
    }
    var attachments by remember { mutableStateOf(entry?.attachments.orEmpty()) }
    var newFieldKey by remember { mutableStateOf("") }
    var newFieldVal by remember { mutableStateOf("") }
    var newFieldProtected by remember { mutableStateOf(false) }
    var showInlineGen by remember { mutableStateOf(false) }
    val pwLabel = stringResource(R.string.keepass_label_password)
    val userLabel = stringResource(R.string.keepass_label_username)

    ModalBottomSheet(onDismissRequest = { password = ""; onDismiss() }, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(if (entry == null) R.string.keepass_entry_editor_new_title else R.string.keepass_entry_editor_edit_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (groups.isNotEmpty()) {
                val groupOptions = groups.map { it.uuid to it.name }
                SettingsDropdownRow(
                    title = stringResource(R.string.keepass_label_group),
                    options = groupOptions,
                    selectedOption = groupOptions.firstOrNull { it.first == selectedGroupUuid } ?: groupOptions.first(),
                    optionLabel = { it.second },
                    onOptionSelected = { selectedGroupUuid = it.first }
                )
            }
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(stringResource(R.string.keepass_label_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = username, onValueChange = { username = it },
                label = { Text(userLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    if (username.isNotBlank()) IconButton(onClick = { onCopyPlain(userLabel, username) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = null) }
                }
            )
            OutlinedTextField(
                value = password, onValueChange = { password = it },
                label = { Text(pwLabel) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Row {
                        IconButton(onClick = { revealPassword = !revealPassword }) {
                            Icon(if (revealPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, contentDescription = stringResource(if (revealPassword) R.string.keepass_hide_cd else R.string.keepass_reveal_cd))
                        }
                        IconButton(onClick = { showInlineGen = true }) { Icon(Icons.Rounded.Password, contentDescription = stringResource(R.string.keepass_generate_inline_cd)) }
                        IconButton(onClick = { onCopySensitive(pwLabel, password.toCharArray()) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.keepass_copy_password_cd)) }
                    }
                }
            )
            OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text(stringResource(R.string.keepass_label_url)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = totpRaw, onValueChange = { totpRaw = it }, label = { Text(stringResource(R.string.keepass_label_totp_uri)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text(stringResource(R.string.keepass_label_notes)) }, maxLines = 4, modifier = Modifier.fillMaxWidth())

            HorizontalDivider()
            Text(stringResource(R.string.keepass_custom_fields_heading), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            customFields.forEachIndexed { idx, cf ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(cf.key, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (cf.isProtected) StatusBadgeChip(text = stringResource(R.string.keepass_field_protected_label))
                    IconButton(onClick = { customFields = customFields.toMutableList().also { it.removeAt(idx) } }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = newFieldKey, onValueChange = { newFieldKey = it }, label = { Text(stringResource(R.string.keepass_field_name_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = newFieldVal, onValueChange = { newFieldVal = it }, label = { Text(stringResource(R.string.keepass_field_value_label)) }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = newFieldProtected, onCheckedChange = { newFieldProtected = it })
                Text(stringResource(R.string.keepass_field_protected_label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        if (newFieldKey.isNotBlank()) {
                            customFields = customFields + if (newFieldProtected) {
                                KeePassCustomField(newFieldKey.trim(), true, "", ProtectedSecretValue.fromChars(newFieldVal.toCharArray(), zeroSource = false))
                            } else KeePassCustomField(newFieldKey.trim(), false, newFieldVal)
                            newFieldKey = ""; newFieldVal = ""
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(stringResource(R.string.keepass_add_custom_field))
                }
            }

            if (attachments.isNotEmpty()) {
                HorizontalDivider()
                Text(stringResource(R.string.keepass_attachments_heading), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                attachments.forEachIndexed { idx, att ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${att.name} (${att.data.size} B)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { attachments = attachments.toMutableList().also { it.removeAt(idx) } }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.keepass_remove_attachment))
                        }
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val pwChars = password.toCharArray(); password = ""
                        onSave(selectedGroupUuid, entry?.uuid, title, username, pwChars, url, notes, tags, totpRaw, customFields, attachments)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.keepass_entry_save_btn)) }
                if (existingItem != null) {
                    if (existingItem.isInRecycleBin) {
                        OutlinedButton(onClick = { onRestore(existingItem.entry.uuid) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.keepass_entry_restore_btn))
                        }
                    }
                    OutlinedButton(onClick = { onDeleteOrTrash(existingItem.entry.uuid) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.keepass_entry_delete_btn))
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
        }
    }
    if (showInlineGen) {
        KeePassPasswordGeneratorSheet(
            onCopyPassword = { chars -> onCopySensitive(pwLabel, chars) },
            onUsePassword = { chars -> password = String(chars); Arrays.fill(chars, '\u0000'); showInlineGen = false },
            onDismiss = { showInlineGen = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun KeePassPasswordGeneratorSheet(
    onCopyPassword: (CharArray) -> Unit,
    onUsePassword: ((CharArray) -> Unit)?,
    onDismiss: () -> Unit
) {
    var dicewareMode by remember { mutableStateOf(false) }
    var length by remember { mutableIntStateOf(20) }
    var wordCount by remember { mutableIntStateOf(5) }
    var upper by remember { mutableStateOf(true) }
    var lower by remember { mutableStateOf(true) }
    var digits by remember { mutableStateOf(true) }
    var symbols by remember { mutableStateOf(true) }
    var noAmbiguous by remember { mutableStateOf(false) }
    var regenTick by remember { mutableIntStateOf(0) }

    val result = remember(dicewareMode, length, wordCount, upper, lower, digits, symbols, noAmbiguous, regenTick) {
        KeePassPasswordGenerator.generate(
            PasswordGeneratorOptions(
                dicewareMode = dicewareMode, length = length, includeUpper = upper, includeLower = lower,
                includeDigits = digits, includeSymbols = symbols, excludeAmbiguous = noAmbiguous, wordCount = wordCount
            )
        )
    }
    val strengthLabel = stringResource(
        when (result.strength) {
            PasswordStrengthTier.WEAK -> R.string.keepass_gen_strength_weak
            PasswordStrengthTier.FAIR -> R.string.keepass_gen_strength_fair
            PasswordStrengthTier.STRONG -> R.string.keepass_gen_strength_strong
            PasswordStrengthTier.EXCELLENT -> R.string.keepass_gen_strength_excellent
        }
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.keepass_gen_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(String(result.secret), style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace))
            }
            LinearProgressIndicator(progress = { (result.entropyBits / 128f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.keepass_gen_entropy_label, result.entropyBits, strengthLabel), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !dicewareMode, onClick = { dicewareMode = false }, label = { Text(stringResource(R.string.keepass_gen_mode_chars)) })
                FilterChip(selected = dicewareMode, onClick = { dicewareMode = true }, label = { Text(stringResource(R.string.keepass_gen_mode_diceware)) })
            }
            if (dicewareMode) {
                Text(stringResource(R.string.keepass_gen_words_label, wordCount), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = wordCount.toFloat(), onValueChange = { wordCount = it.toInt() }, valueRange = 3f..10f)
            } else {
                Text(stringResource(R.string.keepass_gen_length_label, length), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = length.toFloat(), onValueChange = { length = it.toInt() }, valueRange = 8f..64f)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = upper, onClick = { upper = !upper }, label = { Text(stringResource(R.string.keepass_gen_upper)) })
                    FilterChip(selected = lower, onClick = { lower = !lower }, label = { Text(stringResource(R.string.keepass_gen_lower)) })
                    FilterChip(selected = digits, onClick = { digits = !digits }, label = { Text(stringResource(R.string.keepass_gen_digits)) })
                    FilterChip(selected = symbols, onClick = { symbols = !symbols }, label = { Text(stringResource(R.string.keepass_gen_symbols)) })
                    FilterChip(selected = noAmbiguous, onClick = { noAmbiguous = !noAmbiguous }, label = { Text(stringResource(R.string.keepass_gen_exclude_ambiguous)) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { regenTick++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.keepass_gen_regenerate))
                }
                OutlinedButton(onClick = { onCopyPassword(result.secret.copyOf()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.keepass_gen_copy))
                }
                if (onUsePassword != null) {
                    Button(onClick = { onUsePassword(result.secret.copyOf()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.keepass_use_password_btn))
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeePassSecurityAndAutofillSheet(
    clipboardSeconds: Int,
    autofillEnabled: Boolean,
    autofillSelectedInSystem: Boolean,
    onSelectClipboardTimeout: (Int) -> Unit,
    onToggleAutofill: (Boolean) -> Unit,
    onOpenSystemAutofillSettings: () -> Unit,
    onLockAll: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState(true)) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.keepass_security_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val clipOptions = listOf(
                15 to stringResource(R.string.keepass_clipboard_15s),
                30 to stringResource(R.string.keepass_clipboard_30s),
                60 to stringResource(R.string.keepass_clipboard_60s)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.keepass_clipboard_timeout_label),
                subtitle = stringResource(R.string.keepass_clipboard_timeout_sub),
                options = clipOptions,
                selectedOption = clipOptions.firstOrNull { it.first == clipboardSeconds } ?: clipOptions[1],
                optionLabel = { it.second },
                onOptionSelected = { onSelectClipboardTimeout(it.first) }
            )
            HorizontalDivider()
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.keepass_autofill_toggle_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.keepass_autofill_toggle_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(checked = autofillEnabled, onCheckedChange = onToggleAutofill)
            }
            StatusBadgeChip(
                text = stringResource(
                    if (autofillSelectedInSystem) R.string.keepass_autofill_active_badge
                    else R.string.keepass_autofill_inactive_badge
                )
            )
            if (autofillEnabled) {
                OutlinedButton(onClick = onOpenSystemAutofillSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.keepass_autofill_open_system_btn))
                }
            }
            Button(onClick = onLockAll, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.keepass_action_lock_all))
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}
