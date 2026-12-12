package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerConflictPrompt
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerPropertiesAndChecksumsSheet(
    state: ExplorerPropertiesState,
    onCompareInputChange: (String) -> Unit,
    onCopiedNotice: (UiText) -> Unit,
    onOpenPermissions: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val node = state.node

    fun copyText(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        onCopiedNotice(UiText.StringResource(R.string.explorer_dlg_copied_label, label))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.explorer_dlg_props_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PropertyRow(stringResource(R.string.explorer_dlg_prop_name), node.name)
                    PropertyRow(stringResource(R.string.explorer_dlg_prop_path), node.path)
                    PropertyRow(stringResource(R.string.explorer_dlg_prop_storage), stringResource(node.providerType.labelRes))
                    PropertyRow(stringResource(R.string.explorer_dlg_prop_type), node.mimeType)
                    if (node.isDirectory) {
                        if (state.isComputingFolderStats) {
                            Text(stringResource(R.string.explorer_dlg_prop_scanning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else if (state.folderFileCount != null) {
                            val dirCount = state.folderSubdirCount ?: 0
                            val filesPart = pluralStringResource(R.plurals.explorer_dlg_prop_files, state.folderFileCount, state.folderFileCount)
                            val dirsPart = pluralStringResource(R.plurals.explorer_dlg_prop_folders, dirCount, dirCount)
                            PropertyRow(
                                stringResource(R.string.explorer_dlg_prop_contents),
                                stringResource(R.string.explorer_dlg_prop_contents_summary, filesPart, dirsPart, Formatter.formatFileSize(context, state.folderTotalBytes ?: 0L))
                            )
                        }
                    } else {
                        PropertyRow(
                            stringResource(R.string.explorer_dlg_prop_size),
                            stringResource(R.string.explorer_dlg_prop_size_bytes, Formatter.formatFileSize(context, node.sizeBytes), node.sizeBytes)
                        )
                    }
                    if (node.lastModifiedMs > 0L) {
                        PropertyRow(stringResource(R.string.explorer_dlg_prop_modified), dateFormat.format(Date(node.lastModifiedMs)))
                    }
                    node.permissionsLabel?.let { PropertyRow(stringResource(R.string.explorer_dlg_prop_permissions), it) }
                    node.ownerGroupLabel?.let { PropertyRow(stringResource(R.string.explorer_dlg_prop_owner_group), it) }
                    node.symlinkTarget?.let { PropertyRow(stringResource(R.string.explorer_dlg_prop_symlink), it) }
                    if (node.hasNomediaSentinel) {
                        PropertyRow(stringResource(R.string.explorer_dlg_prop_gallery_vis), stringResource(R.string.explorer_dlg_prop_nomedia_hidden))
                    }
                    if (onOpenPermissions != null &&
                        (node.providerType == ExplorerProviderType.LOCAL_DIRECT ||
                            node.providerType == ExplorerProviderType.SHIZUKU ||
                            node.providerType == ExplorerProviderType.ROOT)
                    ) {
                        OutlinedButton(onClick = { onDismiss(); onOpenPermissions() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.explorer_dlg_btn_edit_permissions))
                        }
                    }
                }
            }

            if (!node.isDirectory) {
                Text(stringResource(R.string.explorer_dlg_checksums_heading), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (state.isComputingChecksums) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(progress = { state.checksumProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.explorer_dlg_hashing_progress, (state.checksumProgress * 100).toInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                state.checksumError?.let { err ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Text(err.asString(), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
                state.checksums?.let { checksums ->
                    ChecksumValueCard("BLAKE3", checksums.blake3) { copyText("BLAKE3", checksums.blake3) }
                    ChecksumValueCard("SHA-256", checksums.sha256) { copyText("SHA-256", checksums.sha256) }
                    ChecksumValueCard("MD5", checksums.md5) { copyText("MD5", checksums.md5) }
                    Text(
                        stringResource(R.string.explorer_dlg_hash_stats, Formatter.formatShortFileSize(context, checksums.bytesProcessed), checksums.elapsedMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    Text(stringResource(R.string.explorer_dlg_hash_verify_heading), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = state.comparisonInput,
                        onValueChange = onCompareInputChange,
                        label = { Text(stringResource(R.string.explorer_dlg_hash_input_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                onCompareInputChange(pasted)
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.explorer_dlg_btn_paste_compare))
                        }
                        if (state.comparisonInput.isNotBlank()) {
                            OutlinedButton(onClick = { onCompareInputChange("") }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.common_clear))
                            }
                        }
                    }
                    state.comparisonResult?.let { cmp ->
                        Surface(
                            color = if (cmp.isMatch) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(
                                    imageVector = if (cmp.isMatch) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
                                    contentDescription = null,
                                    tint = if (cmp.isMatch) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = if (cmp.isMatch) stringResource(R.string.explorer_dlg_hash_match, cmp.matchedAlgorithm.orEmpty())
                                    else stringResource(R.string.explorer_dlg_hash_mismatch),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = if (cmp.isMatch) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ChecksumValueCard(algorithm: String, digestHex: String, onCopy: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(algorithm, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(digestHex, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.explorer_dlg_copy_hash_cd, algorithm))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExplorerConflictDialog(
    prompt: ExplorerConflictPrompt,
    onResolve: (ExplorerConflictAction, Boolean) -> Unit
) {
    var applyToAll by remember(prompt.sourceNode.path) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { onResolve(ExplorerConflictAction.SKIP, false) },
        title = { Text(stringResource(R.string.explorer_dlg_conflict_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.explorer_dlg_conflict_body, prompt.existingTarget.name), style = MaterialTheme.typography.bodyMedium)
                if (prompt.remainingCount > 0) {
                    Text(
                        pluralStringResource(R.plurals.explorer_dlg_conflict_remaining, prompt.remainingCount, prompt.remainingCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(checked = applyToAll, onCheckedChange = { applyToAll = it })
                    Text(stringResource(R.string.explorer_dlg_conflict_apply_all), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { onResolve(ExplorerConflictAction.OVERWRITE, applyToAll) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.explorer_dlg_conflict_overwrite))
                    }
                    OutlinedButton(onClick = { onResolve(ExplorerConflictAction.KEEP_BOTH, applyToAll) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.explorer_dlg_conflict_keep_both))
                    }
                    OutlinedButton(onClick = { onResolve(ExplorerConflictAction.SKIP, applyToAll) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.explorer_dlg_conflict_skip))
                    }
                    TextButton(onClick = { onResolve(ExplorerConflictAction.CANCEL_ALL, true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.explorer_dlg_conflict_cancel_batch))
                    }
                }
            }
        },
        confirmButton = {}
    )
}

@Composable
fun ExplorerDeleteConfirmDialog(
    nodes: List<ExplorerNode>,
    recycleBinActive: Boolean,
    supportsServerTrash: Boolean = false,
    onConfirm: (permanent: Boolean) -> Unit,
    onConfirmWithTrash: ((permanent: Boolean, useServerTrash: Boolean) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val containsRootNodes = nodes.any { it.providerType == ExplorerProviderType.ROOT }
    val containsRemoteNodes = nodes.any { !it.providerType.isLocal }
    val canOfferServerTrash = containsRemoteNodes &&
        supportsServerTrash &&
        nodes.none { it.path.startsWith("/.1337trash/", ignoreCase = true) || it.path.equals("/.1337trash", ignoreCase = true) }
    var permanent by remember(nodes, recycleBinActive, containsRootNodes, containsRemoteNodes) {
        mutableStateOf(!recycleBinActive || containsRootNodes || containsRemoteNodes)
    }
    var useServerTrash by remember(nodes, canOfferServerTrash) { mutableStateOf(false) }
    var rootConfirmed by remember(nodes) { mutableStateOf(false) }
    val title = if (nodes.size == 1) stringResource(R.string.explorer_dlg_delete_single_title, nodes.first().name)
    else pluralStringResource(R.plurals.explorer_dlg_delete_multi_title, nodes.size, nodes.size)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (containsRootNodes) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                            Text(stringResource(R.string.explorer_dlg_delete_root_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                Text(
                    stringResource(
                        when {
                            containsRemoteNodes && useServerTrash -> R.string.explorer_dlg_delete_server_trash_body
                            containsRemoteNodes -> R.string.explorer_dlg_delete_remote_perm_body
                            permanent -> R.string.explorer_dlg_delete_perm_body
                            else -> R.string.explorer_dlg_delete_trash_body
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (canOfferServerTrash) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useServerTrash, onCheckedChange = { useServerTrash = it })
                        Text(stringResource(R.string.explorer_dlg_delete_server_trash_toggle), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    }
                } else if (recycleBinActive && !containsRootNodes && !containsRemoteNodes) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = permanent, onCheckedChange = { permanent = it })
                        Text(stringResource(R.string.explorer_dlg_delete_skip_bin), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    }
                }
                if (containsRootNodes) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rootConfirmed, onCheckedChange = { rootConfirmed = it })
                        Text(stringResource(R.string.explorer_dlg_delete_root_confirm), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectivePermanent = if (containsRemoteNodes) !useServerTrash else permanent
                    if (onConfirmWithTrash != null) onConfirmWithTrash(effectivePermanent, useServerTrash && canOfferServerTrash)
                    else onConfirm(effectivePermanent)
                },
                enabled = !containsRootNodes || rootConfirmed,
                colors = if (containsRemoteNodes && !useServerTrash || (!containsRemoteNodes && permanent)) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else ButtonDefaults.buttonColors()
            ) {
                Text(
                    stringResource(
                        when {
                            containsRemoteNodes && useServerTrash -> R.string.explorer_dlg_btn_move_server_trash
                            containsRemoteNodes -> R.string.explorer_dlg_btn_delete_remote_perm
                            permanent -> R.string.explorer_dlg_btn_delete_perm
                            else -> R.string.common_move_to_recycle_bin
                        }
                    )
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
fun ExplorerTextPromptDialog(
    title: String,
    label: String,
    initialValue: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { Button(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerBatchRenameSheet(
    state: ExplorerBatchRenameSheetState,
    onUpdateSpec: ((BatchRenameSpec) -> BatchRenameSpec) -> Unit,
    onApply: () -> Unit,
    onOpenDateFixer: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(pluralStringResource(R.plurals.explorer_dlg_rename_title, state.nodes.size, state.nodes.size), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(value = state.spec.pattern, onValueChange = { p -> onUpdateSpec { it.copy(pattern = p) } }, label = { Text(stringResource(R.string.explorer_dlg_rename_pattern)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("{original}", "{date}", "{index}", "{folder}").forEach { token ->
                    AssistChip(onClick = { onUpdateSpec { cur -> val sep = if (cur.pattern.isNotEmpty() && !cur.pattern.endsWith("_") && !cur.pattern.endsWith("-")) "_" else ""; cur.copy(pattern = "${cur.pattern}$sep$token") } }, label = { Text(token) })
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = state.spec.prefix, onValueChange = { v -> onUpdateSpec { it.copy(prefix = v) } }, label = { Text(stringResource(R.string.explorer_dlg_rename_prefix)) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = state.spec.suffix, onValueChange = { v -> onUpdateSpec { it.copy(suffix = v) } }, label = { Text(stringResource(R.string.explorer_dlg_rename_suffix)) }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = state.spec.findText, onValueChange = { v -> onUpdateSpec { it.copy(findText = v) } }, label = { Text(stringResource(R.string.explorer_dlg_rename_find)) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = state.spec.replaceText, onValueChange = { v -> onUpdateSpec { it.copy(replaceText = v) } }, label = { Text(stringResource(R.string.explorer_dlg_rename_replace)) }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Text(stringResource(R.string.explorer_dlg_rename_preview), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                state.previews.take(10).forEach { row ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Text(row.node.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(stringResource(R.string.explorer_dlg_rename_arrow, row.newName), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (state.previews.size > 10) {
                    val more = state.previews.size - 10
                    Text(pluralStringResource(R.plurals.explorer_dlg_rename_more, more, more), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.isApplying) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onApply, enabled = !state.isApplying, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.explorer_dlg_btn_apply_rename))
                }
                OutlinedButton(onClick = { onDismiss(); onOpenDateFixer() }, enabled = !state.isApplying, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.explorer_dlg_btn_date_fixer))
                }
                TextButton(onClick = onDismiss, enabled = !state.isApplying, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
            Spacer(modifier = Modifier.size(12.dp))
        }
    }
}
