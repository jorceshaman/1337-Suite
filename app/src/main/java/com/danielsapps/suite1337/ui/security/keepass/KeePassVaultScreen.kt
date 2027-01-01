package com.danielsapps.suite1337.ui.security.keepass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.security.keepass.KeePassConflictResolution
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultBookmark
import com.danielsapps.suite1337.core.security.keepass.TotpGenerator
import com.danielsapps.suite1337.core.security.keepass.TotpSnapshot
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeePassVaultScreen(
    viewModel: KeePassVaultViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val activity = context as? FragmentActivity
    val snackbarHostState = remember { SnackbarHostState() }

    var showCreateDialog by remember { mutableStateOf(false) }
    var showOpenDialog by remember { mutableStateOf(false) }
    var unlockTarget by remember { mutableStateOf<KeePassVaultBookmark?>(null) }
    var editingEntry by remember { mutableStateOf<Pair<UUID?, KeePassEntryDisplayItem?>?>(null) }
    var showGeneratorSheet by remember { mutableStateOf(false) }
    var showSecuritySheet by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }
    LaunchedEffect(state.prefillUnlockTarget) {
        val target = state.prefillUnlockTarget ?: return@LaunchedEffect
        unlockTarget = target
        viewModel.consumePrefill()
    }

    val activeSummary = state.activeSummary
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.keepass_screen_title),
                subtitle = if (activeSummary != null) {
                    stringResource(
                        R.string.keepass_screen_subtitle_unlocked,
                        activeSummary.displayName,
                        "${activeSummary.formatVersion.major}.${activeSummary.formatVersion.minor}"
                    )
                } else {
                    stringResource(R.string.keepass_screen_subtitle_locked)
                },
                onBack = onBack,
                actions = {
                    if (activeSummary != null) {
                        IconButton(onClick = { viewModel.saveActiveVault() }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.keepass_action_save_vault))
                        }
                        IconButton(onClick = viewModel::lockActiveVault, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Lock, contentDescription = stringResource(R.string.keepass_action_lock_vault))
                        }
                    }
                    IconButton(onClick = { showGeneratorSheet = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Password, contentDescription = stringResource(R.string.keepass_action_generator))
                    }
                    IconButton(onClick = { viewModel.refreshAutofillSystemState(); showSecuritySheet = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Security, contentDescription = stringResource(R.string.keepass_action_security_autofill))
                    }
                }
            )
        },
        floatingActionButton = {
            if (activeSummary != null) {
                FloatingActionButton(
                    onClick = {
                        val targetGroup = state.selectedGroupUuid ?: state.groups.firstOrNull()?.uuid
                        editingEntry = targetGroup to null
                    }
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.keepass_action_add_entry))
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (activeSummary == null) {
                LockedVaultHubContent(
                    bookmarks = state.bookmarks,
                    canUseBiometric = state.canUseBiometric,
                    onCreateVault = { showCreateDialog = true },
                    onOpenVault = { showOpenDialog = true },
                    onUnlockBookmark = { unlockTarget = it },
                    onBiometricUnlock = { bm -> activity?.let { viewModel.unlockVaultWithBiometric(it, bm) } },
                    onRemoveBookmark = { viewModel.removeBookmark(it.vaultId) }
                )
            } else {
                UnlockedVaultContent(
                    state = state,
                    onSelectVault = viewModel::selectActiveVault,
                    onSearchChange = viewModel::setSearchQuery,
                    onSelectGroup = viewModel::selectGroup,
                    onSelectRecycleBin = viewModel::selectRecycleBin,
                    onEditEntry = { item -> editingEntry = item.groupUuid to item },
                    onCopyUsername = { item -> viewModel.copyPlain(resources.getString(R.string.keepass_label_username), item.entry.username) },
                    onCopyPassword = { item ->
                        val chars = item.entry.password.unmaskToChars()
                        viewModel.copySensitiveSecret(resources.getString(R.string.keepass_label_password), chars)
                    },
                    onCopyTotp = { item -> viewModel.copyEntryTotp(item.entry) },
                    onSaveVault = { viewModel.saveActiveVault() }
                )
            }
        }
    }

    if (showCreateDialog) {
        KeePassCreateVaultDialog(
            mounts = state.mounts,
            canUseBiometric = state.canUseBiometric,
            onListDirectory = viewModel::listDirectory,
            onConfirm = { name, mountId, folderPath, fileName, pw, kfM, kfP, ver, cipher, a2id, a2d, bio ->
                showCreateDialog = false
                viewModel.createVault(name, mountId, folderPath, fileName, pw, kfM, kfP, ver, cipher, a2id, a2d, bio)
            },
            onDismiss = { showCreateDialog = false }
        )
    }

    if (showOpenDialog) {
        KeePassFilePickerDialog(
            title = stringResource(R.string.keepass_open_path_dialog_title),
            mounts = state.mounts,
            pickFolderOnly = false,
            filterExt = ".kdbx",
            onListDirectory = viewModel::listDirectory,
            onPicked = { mountId, path ->
                showOpenDialog = false
                unlockTarget = KeePassVaultBookmark(
                    vaultId = "kp_${UUID.nameUUIDFromBytes("$mountId|$path".toByteArray())}",
                    displayName = path.substringAfterLast('/'),
                    mountId = mountId,
                    path = path
                )
            },
            onDismiss = { showOpenDialog = false }
        )
    }

    unlockTarget?.let { target ->
        KeePassUnlockVaultDialog(
            bookmark = target,
            mounts = state.mounts,
            canUseBiometric = state.canUseBiometric,
            onListDirectory = viewModel::listDirectory,
            onUnlock = { pw, kfM, kfP, bio ->
                unlockTarget = null
                viewModel.unlockVault(target, pw, kfM, kfP, bio)
            },
            onBiometric = {
                unlockTarget = null
                activity?.let { viewModel.unlockVaultWithBiometric(it, target) }
            },
            onDismiss = { unlockTarget = null }
        )
    }

    editingEntry?.let { (groupUuid, existing) ->
        KeePassEntryEditorSheet(
            existingItem = existing,
            groups = state.groups,
            defaultGroupUuid = groupUuid ?: state.groups.firstOrNull()?.uuid ?: UUID.randomUUID(),
            onSave = { targetGroup, uuid, title, user, pw, url, notes, tags, totp, customFields, atts ->
                editingEntry = null
                viewModel.upsertEntry(uuid, targetGroup, title, user, pw, url, notes, tags, totp, customFields, atts)
            },
            onDeleteOrTrash = { uuid ->
                editingEntry = null
                viewModel.deleteOrTrashEntry(uuid)
            },
            onRestore = { uuid ->
                editingEntry = null
                viewModel.restoreEntry(uuid)
            },
            onCopySensitive = viewModel::copySensitiveSecret,
            onCopyPlain = viewModel::copyPlain,
            onDismiss = { editingEntry = null }
        )
    }

    if (showGeneratorSheet) {
        KeePassPasswordGeneratorSheet(
            onCopyPassword = { chars ->
                viewModel.copySensitiveSecret(resources.getString(R.string.keepass_label_password), chars)
            },
            onUsePassword = null,
            onDismiss = { showGeneratorSheet = false }
        )
    }

    if (showSecuritySheet) {
        KeePassSecurityAndAutofillSheet(
            clipboardSeconds = state.clipboardClearSeconds,
            autofillEnabled = state.autofillEnabled,
            autofillSelectedInSystem = state.autofillSelectedInSystem,
            onSelectClipboardTimeout = viewModel::setClipboardTimeoutSeconds,
            onToggleAutofill = viewModel::setAutofillEnabled,
            onOpenSystemAutofillSettings = {
                runCatching { context.startActivity(viewModel.createOpenSystemAutofillIntent()) }
            },
            onLockAll = {
                showSecuritySheet = false
                viewModel.lockAllVaults()
            },
            onDismiss = { showSecuritySheet = false }
        )
    }

    if (state.pendingConflictVaultId != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissConflict,
            title = { Text(stringResource(R.string.keepass_conflict_title)) },
            text = {
                Text(stringResource(R.string.keepass_conflict_body, state.pendingConflictVaultName.orEmpty()))
            },
            confirmButton = {
                Button(onClick = { viewModel.saveActiveVault(KeePassConflictResolution.AUTO_MERGE) }) {
                    Text(stringResource(R.string.keepass_conflict_auto_merge))
                }
            },
            dismissButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { viewModel.saveActiveVault(KeePassConflictResolution.SAVE_CONFLICT_COPY) }) {
                        Text(stringResource(R.string.keepass_conflict_save_copy))
                    }
                    TextButton(onClick = { viewModel.saveActiveVault(KeePassConflictResolution.OVERWRITE) }) {
                        Text(stringResource(R.string.keepass_conflict_overwrite))
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LockedVaultHubContent(
    bookmarks: List<KeePassVaultBookmark>,
    canUseBiometric: Boolean,
    onCreateVault: () -> Unit,
    onOpenVault: () -> Unit,
    onUnlockBookmark: (KeePassVaultBookmark) -> Unit,
    onBiometricUnlock: (KeePassVaultBookmark) -> Unit,
    onRemoveBookmark: (KeePassVaultBookmark) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onCreateVault, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.keepass_action_create_vault))
            }
            OutlinedButton(onClick = onOpenVault, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.keepass_action_open_vault))
            }
        }
        if (bookmarks.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.VpnKey, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.keepass_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.keepass_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                items(bookmarks, key = { it.vaultId }) { bm ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth().clickable { onUnlockBookmark(bm) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bm.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(bm.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (bm.biometricEnabled && canUseBiometric) {
                                IconButton(onClick = { onBiometricUnlock(bm) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.Fingerprint, contentDescription = stringResource(R.string.keepass_action_unlock_biometric))
                                }
                            }
                            IconButton(onClick = { onRemoveBookmark(bm) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.keepass_action_remove_bookmark))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnlockedVaultContent(
    state: KeePassVaultUiState,
    onSelectVault: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectGroup: (UUID?) -> Unit,
    onSelectRecycleBin: () -> Unit,
    onEditEntry: (KeePassEntryDisplayItem) -> Unit,
    onCopyUsername: (KeePassEntryDisplayItem) -> Unit,
    onCopyPassword: (KeePassEntryDisplayItem) -> Unit,
    onCopyTotp: (KeePassEntryDisplayItem) -> Unit,
    onSaveVault: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.unlockedVaults.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.unlockedVaults.values.forEach { v ->
                    FilterChip(
                        selected = v.vaultId == state.activeVaultId,
                        onClick = { onSelectVault(v.vaultId) },
                        label = { Text(v.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }
        state.activeSummary?.takeIf { it.isDirty }?.let {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusBadgeChip(text = stringResource(R.string.keepass_unsaved_badge))
                    Text(
                        pluralStringResource(R.plurals.keepass_entry_count, it.entryCount, it.entryCount),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onSaveVault, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.keepass_action_save_vault))
                    }
                }
            }
        }
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text(stringResource(R.string.keepass_search_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = !state.viewingRecycleBin && state.selectedGroupUuid == null,
                onClick = { onSelectGroup(null) },
                label = { Text(stringResource(R.string.keepass_group_all)) }
            )
            state.groups.forEach { g ->
                FilterChip(
                    selected = !state.viewingRecycleBin && state.selectedGroupUuid == g.uuid,
                    onClick = { onSelectGroup(g.uuid) },
                    label = { Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }
            if (state.recycleBinUuid != null) {
                FilterChip(
                    selected = state.viewingRecycleBin,
                    onClick = onSelectRecycleBin,
                    label = { Text(stringResource(R.string.keepass_group_recycle_bin)) }
                )
            }
        }
        if (state.entries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.keepass_no_entries), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.entries, key = { it.entry.uuid.toString() }) { item ->
                    KeePassEntryRowCard(
                        item = item,
                        onOpen = { onEditEntry(item) },
                        onCopyUsername = { onCopyUsername(item) },
                        onCopyPassword = { onCopyPassword(item) },
                        onCopyTotp = { onCopyTotp(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun KeePassEntryRowCard(
    item: KeePassEntryDisplayItem,
    onOpen: () -> Unit,
    onCopyUsername: () -> Unit,
    onCopyPassword: () -> Unit,
    onCopyTotp: () -> Unit
) {
    val entry = item.entry
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(entry.title.ifBlank { entry.url.ifBlank { "Untitled" } }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (entry.username.isNotBlank()) {
                        Text(entry.username, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (entry.username.isNotBlank()) {
                    IconButton(onClick = onCopyUsername, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.keepass_copy_username_cd), modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = onCopyPassword, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Key, contentDescription = stringResource(R.string.keepass_copy_password_cd), modifier = Modifier.size(18.dp))
                }
            }
            item.totpSnapshot?.let { snap ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable(onClick = onCopyTotp).padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TotpCountdownRing(snapshot = snap)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = TotpGenerator.formatCodeForDisplay(snap.code),
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = stringResource(R.string.keepass_totp_countdown_sec, snap.remainingSeconds),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.keepass_copy_totp_cd), modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun TotpCountdownRing(snapshot: TotpSnapshot) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeColor = if (snapshot.remainingSeconds <= 5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Canvas(modifier = Modifier.size(22.dp)) {
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )
        drawArc(
            color = activeColor,
            startAngle = -90f,
            sweepAngle = 360f * snapshot.progressFraction.coerceIn(0f, 1f),
            useCenter = false,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
