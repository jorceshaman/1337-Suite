package com.danielsapps.suite1337.ui.explorer.tools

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.tools.BatchRenameStudioEngine
import com.danielsapps.suite1337.core.explorer.tools.RenameCaseTransform
import com.danielsapps.suite1337.core.explorer.tools.RenamePreviewStatus
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerBatchRenameScreen(
    viewModel: ExplorerBatchRenameViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showPresetsDialog by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var presetNameDraft by remember { mutableStateOf("") }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.batch_rename_studio_title),
                subtitle = state.parentPath,
                onBack = onBack,
                actions = {
                    state.latestUndoableBatch?.let { batch ->
                        IconButton(onClick = { viewModel.undoBatch(batch.batchId) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = stringResource(R.string.batch_rename_studio_undo_btn)
                            )
                        }
                    }
                    IconButton(onClick = { showPresetsDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.BookmarkBorder,
                            contentDescription = stringResource(R.string.batch_rename_studio_presets_btn)
                        )
                    }
                    IconButton(onClick = { showHistoryDialog = true }) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = stringResource(R.string.batch_rename_studio_history_btn)
                        )
                    }
                    IconButton(onClick = viewModel::resetRules) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.batch_rename_studio_reset_btn)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.latestUndoableBatch != null) {
                        OutlinedButton(
                            onClick = { viewModel.undoBatch(state.latestUndoableBatch!!.batchId) },
                            enabled = !state.isApplying,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.batch_rename_studio_undo_btn))
                        }
                    }
                    Button(
                        onClick = viewModel::applyRename,
                        enabled = state.plan.canApply && !state.isApplying && !state.isProbingMetadata,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        if (state.isApplying) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.batch_rename_studio_apply_btn, state.plan.actionableCount))
                        }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OutlinedTextField(
                    value = state.spec.template,
                    onValueChange = { v -> viewModel.updateSpec { it.copy(template = v) } },
                    label = { Text(stringResource(R.string.batch_rename_studio_template_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.batch_rename_studio_tokens_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BatchRenameStudioEngine.SUPPORTED_TOKENS.forEach { token ->
                            SuiteFilterChip(
                                selected = state.spec.template.contains(token, ignoreCase = true),
                                onClick = { viewModel.insertToken(token) },
                                label = { Text(token, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = state.spec.findPattern,
                        onValueChange = { v -> viewModel.updateSpec { it.copy(findPattern = v) } },
                        label = { Text(stringResource(R.string.batch_rename_studio_find_label)) },
                        singleLine = true,
                        isError = state.plan.regexError != null,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = state.spec.replacePattern,
                        onValueChange = { v -> viewModel.updateSpec { it.copy(replacePattern = v) } },
                        label = { Text(stringResource(R.string.batch_rename_studio_replace_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                state.plan.regexError?.let { err ->
                    Text(
                        text = stringResource(R.string.batch_rename_studio_invalid_regex, err),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.batch_rename_studio_use_regex),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            SuiteSwitch(
                                checked = state.spec.useRegex,
                                onCheckedChange = { c -> viewModel.updateSpec { it.copy(useRegex = c) } }
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.batch_rename_studio_case_sensitive),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            SuiteSwitch(
                                checked = state.spec.caseSensitive,
                                onCheckedChange = { c -> viewModel.updateSpec { it.copy(caseSensitive = c) } }
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            CaseDropdown(
                                label = stringResource(R.string.batch_rename_studio_case_label),
                                selected = state.spec.nameCaseTransform,
                                onSelected = { mode -> viewModel.updateSpec { it.copy(nameCaseTransform = mode) } },
                                modifier = Modifier.weight(1f)
                            )
                            CaseDropdown(
                                label = stringResource(R.string.batch_rename_studio_ext_case_label),
                                selected = state.spec.extCaseTransform,
                                onSelected = { mode -> viewModel.updateSpec { it.copy(extCaseTransform = mode) } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = state.spec.counterStart.toString(),
                                onValueChange = { raw ->
                                    raw.toIntOrNull()?.let { n -> viewModel.updateSpec { it.copy(counterStart = n) } }
                                },
                                label = { Text(stringResource(R.string.batch_rename_studio_counter_start)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = state.spec.counterStep.toString(),
                                onValueChange = { raw ->
                                    raw.toIntOrNull()?.coerceAtLeast(1)?.let { n ->
                                        viewModel.updateSpec { it.copy(counterStep = n) }
                                    }
                                },
                                label = { Text(stringResource(R.string.batch_rename_studio_counter_step)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            if (state.isProbingMetadata) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.batch_rename_studio_probing_metadata),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (state.plan.conflictCount > 0) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                            Text(
                                text = stringResource(R.string.batch_rename_studio_collision_warning, state.plan.conflictCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = stringResource(R.string.batch_rename_studio_preview_label, state.plan.items.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (state.plan.items.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.batch_rename_studio_no_files),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(state.plan.items, key = { it.node.path }) { item ->
                    val statusRes = when (item.status) {
                        RenamePreviewStatus.OK -> R.string.batch_rename_studio_status_ok
                        RenamePreviewStatus.UNCHANGED -> R.string.batch_rename_studio_status_unchanged
                        RenamePreviewStatus.DUPLICATE_TARGET -> R.string.batch_rename_studio_status_dup_target
                        RenamePreviewStatus.EXISTS_IN_FOLDER -> R.string.batch_rename_studio_status_exists
                        RenamePreviewStatus.INVALID_NAME -> R.string.batch_rename_studio_status_invalid
                    }
                    val isConflict = item.status == RenamePreviewStatus.DUPLICATE_TARGET ||
                        item.status == RenamePreviewStatus.EXISTS_IN_FOLDER ||
                        item.status == RenamePreviewStatus.INVALID_NAME
                    Surface(
                        color = if (isConflict) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = when {
                                    isConflict -> Icons.Rounded.ErrorOutline
                                    item.status == RenamePreviewStatus.OK -> Icons.Rounded.CheckCircle
                                    else -> Icons.Rounded.Refresh
                                },
                                contentDescription = null,
                                tint = when {
                                    isConflict -> MaterialTheme.colorScheme.error
                                    item.status == RenamePreviewStatus.OK -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.node.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "→ ${item.proposedName}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = if (item.status == RenamePreviewStatus.OK) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(statusRes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isConflict) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPresetsDialog) {
        AlertDialog(
            onDismissRequest = { showPresetsDialog = false },
            title = { Text(stringResource(R.string.batch_rename_studio_presets_btn)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            showPresetsDialog = false
                            presetNameDraft = ""
                            showSavePresetDialog = true
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.batch_rename_studio_save_preset_btn))
                    }
                    if (state.presets.isEmpty()) {
                        Text(
                            text = stringResource(R.string.batch_rename_studio_presets_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.presets.forEach { preset ->
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        viewModel.applyPreset(preset)
                                        showPresetsDialog = false
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { viewModel.deletePreset(preset.id) }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.batch_rename_studio_delete_preset_cd)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPresetsDialog = false }) {
                    Text(stringResource(R.string.cryptomator_action_cancel))
                }
            }
        )
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(stringResource(R.string.batch_rename_studio_save_preset_btn)) },
            text = {
                OutlinedTextField(
                    value = presetNameDraft,
                    onValueChange = { presetNameDraft = it },
                    label = { Text(stringResource(R.string.batch_rename_studio_preset_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.savePreset(presetNameDraft)
                        showSavePresetDialog = false
                    },
                    enabled = presetNameDraft.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cryptomator_action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(stringResource(R.string.cryptomator_action_cancel))
                }
            }
        )
    }

    if (showHistoryDialog) {
        val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text(stringResource(R.string.batch_rename_studio_history_title)) },
            text = {
                if (state.history.isEmpty()) {
                    Text(stringResource(R.string.batch_rename_studio_history_empty))
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.history, key = { it.batchId }) { batch ->
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(batch.summaryLabel, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = stringResource(
                                            R.string.batch_rename_studio_history_item,
                                            batch.itemCount,
                                            fmt.format(Date(batch.createdAtMs))
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (batch.isUndone) {
                                    Text(
                                        text = stringResource(R.string.batch_rename_studio_history_undone),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    TextButton(
                                        onClick = {
                                            showHistoryDialog = false
                                            viewModel.undoBatch(batch.batchId)
                                        }
                                    ) {
                                        Text(stringResource(R.string.batch_rename_studio_history_undo_action))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistoryDialog = false }) {
                    Text(stringResource(R.string.cryptomator_action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CaseDropdown(
    label: String,
    selected: RenameCaseTransform,
    onSelected: (RenameCaseTransform) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val labelFor: (RenameCaseTransform) -> Int = {
        when (it) {
            RenameCaseTransform.UNCHANGED -> R.string.batch_rename_studio_case_unchanged
            RenameCaseTransform.LOWERCASE -> R.string.batch_rename_studio_case_lower
            RenameCaseTransform.UPPERCASE -> R.string.batch_rename_studio_case_upper
            RenameCaseTransform.TITLE_CASE -> R.string.batch_rename_studio_case_title
        }
    }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = stringResource(labelFor(selected)),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            RenameCaseTransform.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(stringResource(labelFor(mode))) },
                    onClick = {
                        expanded = false
                        onSelected(mode)
                    }
                )
            }
        }
    }
}
