package com.danielsapps.suite1337.ui.explorer.crypto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultBookmark
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultStatus
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CryptomatorVaultsScreen(
    viewModel: CryptomatorVaultsViewModel,
    onOpenVaultInExplorer: (mountId: String) -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showCreateDialog by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var unlockTarget by remember { mutableStateOf<CryptomatorVaultBookmark?>(null) }
    var removeTarget by remember { mutableStateOf<CryptomatorVaultBookmark?>(null) }

    var draftMountId by remember { mutableStateOf("") }
    var draftPath by remember { mutableStateOf("") }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    LaunchedEffect(state.prefillMountId, state.prefillPath, state.backingMounts) {
        val pMount = state.prefillMountId
        val pPath = state.prefillPath
        if (!pMount.isNullOrBlank() && !pPath.isNullOrBlank() && state.backingMounts.isNotEmpty()) {
            draftMountId = pMount
            draftPath = pPath
            showAddDialog = true
            viewModel.consumePrefill()
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.cryptomator_screen_title),
                subtitle = stringResource(R.string.cryptomator_status_format8),
                onBack = onBack,
                actions = {
                    if (state.vaults.any { it.isUnlocked }) {
                        TextButton(
                            onClick = viewModel::lockAllVaults,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.cryptomator_action_lock_all))
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EnhancedEncryption,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.cryptomator_privacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val firstMount = state.backingMounts.firstOrNull()
                        if (firstMount != null) {
                            draftMountId = firstMount.mountId
                            draftPath = firstMount.rootPath
                        }
                        showCreateDialog = true
                    },
                    enabled = !state.isBusy && state.backingMounts.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cryptomator_action_create))
                }
                OutlinedButton(
                    onClick = {
                        val firstMount = state.backingMounts.firstOrNull()
                        if (firstMount != null) {
                            draftMountId = firstMount.mountId
                            draftPath = firstMount.rootPath
                        }
                        showAddDialog = true
                    },
                    enabled = !state.isBusy && state.backingMounts.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cryptomator_action_add_existing))
                }
            }

            if (state.isBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }

            if (state.vaults.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EnhancedEncryption,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.cryptomator_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.cryptomator_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(state.vaults, key = { it.bookmark.vaultId }) { status ->
                        val backingLabel = state.backingMounts
                            .firstOrNull { it.mountId == status.bookmark.backingMountId }
                            ?.displayName ?: status.bookmark.backingMountId
                        VaultStatusCard(
                            status = status,
                            backingMountLabel = backingLabel,
                            onUnlock = { unlockTarget = status.bookmark },
                            onLock = { viewModel.lockVault(status.bookmark) },
                            onOpenExplorer = { onOpenVaultInExplorer(status.bookmark.mountId) },
                            onToggleSaf = { viewModel.setExposeInSaf(status.bookmark.vaultId, it) },
                            onRemove = { removeTarget = status.bookmark }
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateVaultDialog(
            mounts = state.backingMounts,
            initialMountId = draftMountId,
            initialParentPath = draftPath,
            onMountChanged = { draftMountId = it },
            onParentPathChanged = { draftPath = it },
            onBrowse = { mId, p -> viewModel.openFolderPicker(mId, p, targetForCreate = true) },
            onDismiss = { showCreateDialog = false },
            onConfirm = { mId, parentPath, folderName, label, pw, confirm, exposeSaf ->
                showCreateDialog = false
                viewModel.createVault(mId, parentPath, folderName, label, pw, confirm, exposeSaf)
            }
        )
    }

    if (showAddDialog) {
        AddExistingVaultDialog(
            mounts = state.backingMounts,
            initialMountId = draftMountId,
            initialVaultPath = draftPath,
            onMountChanged = { draftMountId = it },
            onVaultPathChanged = { draftPath = it },
            onBrowse = { mId, p -> viewModel.openFolderPicker(mId, p, targetForCreate = false) },
            onDismiss = { showAddDialog = false },
            onConfirm = { mId, path, label, exposeSaf ->
                showAddDialog = false
                viewModel.addExistingVault(mId, path, label, exposeSaf)
            }
        )
    }

    unlockTarget?.let { bm ->
        UnlockVaultDialog(
            bookmark = bm,
            onDismiss = { unlockTarget = null },
            onUnlock = { pw ->
                unlockTarget = null
                viewModel.unlockVault(bm, pw)
            }
        )
    }

    removeTarget?.let { bm ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text(stringResource(R.string.cryptomator_remove_confirm_title)) },
            text = { Text(stringResource(R.string.cryptomator_remove_confirm_body, bm.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeTarget = null
                        viewModel.removeBookmark(bm)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cryptomator_action_remove))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { removeTarget = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cryptomator_action_cancel))
                }
            }
        )
    }

    if (state.folderPicker.isOpen) {
        VaultFolderPickerDialog(
            state = state.folderPicker,
            onUp = viewModel::navigateFolderPickerUp,
            onEnterDir = { viewModel.navigateFolderPicker(it.path) },
            onSelectCurrent = {
                draftMountId = state.folderPicker.mountId
                draftPath = state.folderPicker.currentPath
                viewModel.closeFolderPicker()
            },
            onDismiss = viewModel::closeFolderPicker
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VaultStatusCard(
    status: CryptomatorVaultStatus,
    backingMountLabel: String,
    onUnlock: () -> Unit,
    onLock: () -> Unit,
    onOpenExplorer: () -> Unit,
    onToggleSaf: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val bm = status.bookmark
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (status.isUnlocked) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = if (status.isUnlocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = if (status.isUnlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bm.label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.cryptomator_vault_location, backingMountLabel, bm.backingVaultPath),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.cryptomator_action_remove)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.cryptomator_expose_saf_label),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.cryptomator_expose_saf_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = bm.exposeInAndroidSaf,
                    onCheckedChange = onToggleSaf
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (status.isUnlocked) {
                    Button(
                        onClick = onOpenExplorer,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cryptomator_action_open_explorer))
                    }
                    OutlinedButton(
                        onClick = onLock,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cryptomator_action_lock))
                    }
                } else {
                    Button(
                        onClick = onUnlock,
                        enabled = status.isBackingMountAvailable,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cryptomator_action_unlock))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateVaultDialog(
    mounts: List<ExplorerMount>,
    initialMountId: String,
    initialParentPath: String,
    onMountChanged: (String) -> Unit,
    onParentPathChanged: (String) -> Unit,
    onBrowse: (String, String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, String, CharArray, CharArray, Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var vaultLabel by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var exposeSaf by remember { mutableStateOf(false) }
    var showPw by remember { mutableStateOf(false) }
    val activeMount = mounts.firstOrNull { it.mountId == initialMountId } ?: mounts.firstOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cryptomator_dialog_create_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = vaultLabel,
                    onValueChange = { vaultLabel = it },
                    label = { Text(stringResource(R.string.cryptomator_field_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = !expanded }
                ) {
                    OutlinedTextField(
                        value = activeMount?.displayName.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.cryptomator_field_mount)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        mounts.forEach { mount ->
                            DropdownMenuItem(
                                text = { Text(mount.displayName) },
                                onClick = {
                                    expanded = false
                                    onMountChanged(mount.mountId)
                                    onParentPathChanged(mount.rootPath)
                                }
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = initialParentPath,
                        onValueChange = onParentPathChanged,
                        label = { Text(stringResource(R.string.cryptomator_field_parent_path)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { activeMount?.let { onBrowse(it.mountId, initialParentPath) } },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.cryptomator_pick_folder))
                    }
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.cryptomator_field_password)) },
                    singleLine = true,
                    visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPw = !showPw }) {
                            Icon(
                                imageVector = if (showPw) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.cryptomator_toggle_show_password)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text(stringResource(R.string.cryptomator_field_confirm_password)) },
                    singleLine = true,
                    visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.cryptomator_expose_saf_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = exposeSaf, onCheckedChange = { exposeSaf = it })
                }
                Text(
                    text = stringResource(R.string.cryptomator_security_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val m = activeMount ?: return@Button
                    val cleanName = vaultLabel.trim().ifBlank { "MyVault" }
                    val pwChars = password.toCharArray()
                    val cChars = confirmPassword.toCharArray()
                    password = ""
                    confirmPassword = ""
                    onConfirm(m.mountId, initialParentPath, cleanName, cleanName, pwChars, cChars, exposeSaf)
                },
                enabled = activeMount != null,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.cryptomator_action_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cryptomator_action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddExistingVaultDialog(
    mounts: List<ExplorerMount>,
    initialMountId: String,
    initialVaultPath: String,
    onMountChanged: (String) -> Unit,
    onVaultPathChanged: (String) -> Unit,
    onBrowse: (String, String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf("") }
    var exposeSaf by remember { mutableStateOf(false) }
    val activeMount = mounts.firstOrNull { it.mountId == initialMountId } ?: mounts.firstOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cryptomator_dialog_add_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.cryptomator_field_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = !expanded }
                ) {
                    OutlinedTextField(
                        value = activeMount?.displayName.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.cryptomator_field_mount)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        mounts.forEach { mount ->
                            DropdownMenuItem(
                                text = { Text(mount.displayName) },
                                onClick = {
                                    expanded = false
                                    onMountChanged(mount.mountId)
                                    onVaultPathChanged(mount.rootPath)
                                }
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = initialVaultPath,
                        onValueChange = onVaultPathChanged,
                        label = { Text(stringResource(R.string.cryptomator_field_vault_path)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { activeMount?.let { onBrowse(it.mountId, initialVaultPath) } },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.cryptomator_pick_folder))
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.cryptomator_expose_saf_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = exposeSaf, onCheckedChange = { exposeSaf = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val m = activeMount ?: return@Button
                    onConfirm(m.mountId, initialVaultPath, label, exposeSaf)
                },
                enabled = activeMount != null && initialVaultPath.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.cryptomator_action_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cryptomator_action_cancel))
            }
        }
    )
}

@Composable
private fun UnlockVaultDialog(
    bookmark: CryptomatorVaultBookmark,
    onDismiss: () -> Unit,
    onUnlock: (CharArray) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var showPw by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cryptomator_dialog_unlock_title, bookmark.label)) },
        text = {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.cryptomator_field_password)) },
                singleLine = true,
                visualTransformation = if (showPw) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPw = !showPw }) {
                        Icon(
                            imageVector = if (showPw) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = stringResource(R.string.cryptomator_toggle_show_password)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val chars = password.toCharArray()
                    password = ""
                    onUnlock(chars)
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.cryptomator_action_unlock))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cryptomator_action_cancel))
            }
        }
    )
}

@Composable
private fun VaultFolderPickerDialog(
    state: VaultFolderPickerState,
    onUp: () -> Unit,
    onEnterDir: (com.danielsapps.suite1337.core.explorer.fs.ExplorerNode) -> Unit,
    onSelectCurrent: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cryptomator_browse_folder_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    IconButton(onClick = onUp) {
                        Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.cryptomator_browse_up))
                    }
                    Text(
                        text = state.currentPath,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (state.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                } else if (state.entries.isEmpty()) {
                    Text(
                        text = stringResource(R.string.cryptomator_browse_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                        items(state.entries, key = { it.path }) { node ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onEnterDir(node) }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = node.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onSelectCurrent, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cryptomator_browse_select_here))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cryptomator_action_cancel))
            }
        }
    )
}
