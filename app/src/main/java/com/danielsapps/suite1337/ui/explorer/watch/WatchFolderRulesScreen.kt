package com.danielsapps.suite1337.ui.explorer.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderAction
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRule
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WatchFolderRulesScreen(
    viewModel: WatchFolderRulesViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var editingRule by remember { mutableStateOf<WatchFolderRule?>(null) }
    var showEditorSheet by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.watch_folder_screen_title),
                subtitle = stringResource(R.string.watch_folder_screen_sub),
                onBack = onBack
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingRule = WatchFolderRule(
                        name = "",
                        watchedDirPath = viewModel.defaultPresetPath("download")
                    )
                    showEditorSheet = true
                },
                modifier = Modifier.navigationBarsPadding()
            ) {
                Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.watch_folder_new_rule_btn))
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.rules.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.watch_folder_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.watch_folder_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.rules, key = { it.id }) { rule ->
                        WatchFolderRuleCard(
                            rule = rule,
                            onToggle = { enabled -> viewModel.setRuleEnabled(rule.id, enabled) },
                            onScanNow = { viewModel.scanNow(rule) },
                            onEdit = { editingRule = rule; showEditorSheet = true },
                            onDelete = { viewModel.deleteRule(rule.id) }
                        )
                    }
                }
            }
        }
    }

    if (showEditorSheet && editingRule != null) {
        WatchFolderRuleEditorSheet(
            initial = editingRule!!,
            viewModel = viewModel,
            onSave = { saved ->
                viewModel.saveRule(saved)
                showEditorSheet = false
                editingRule = null
            },
            onDismiss = {
                showEditorSheet = false
                editingRule = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchFolderRuleCard(
    rule: WatchFolderRule,
    onToggle: (Boolean) -> Unit,
    onScanNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val actionLabel = when (rule.action) {
        WatchFolderAction.CONVERT_FORMAT -> stringResource(R.string.watch_folder_action_convert)
        WatchFolderAction.STRIP_EXIF_GPS -> stringResource(R.string.watch_folder_action_strip_exif)
        WatchFolderAction.COMPRESS_ARCHIVE -> stringResource(R.string.watch_folder_action_compress)
        WatchFolderAction.SORT_TO_SUBFOLDER -> stringResource(R.string.watch_folder_action_sort)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = rule.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = "${rule.watchedDirPath}  •  ${rule.globPattern}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                SuiteSwitch(checked = rule.enabled, onCheckedChange = onToggle)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(onClick = onScanNow, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.watch_folder_run_now_btn))
                }
                TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.watch_folder_edit_rule))
                }
                TextButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.watch_folder_delete_rule))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WatchFolderRuleEditorSheet(
    initial: WatchFolderRule,
    viewModel: WatchFolderRulesViewModel,
    onSave: (WatchFolderRule) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var path by remember(initial.id) { mutableStateOf(initial.watchedDirPath) }
    var glob by remember(initial.id) { mutableStateOf(initial.globPattern) }
    var action by remember(initial.id) { mutableStateOf(initial.action) }
    var targetFormat by remember(initial.id) { mutableStateOf(initial.targetFormat) }
    var outputDir by remember(initial.id) { mutableStateOf(initial.outputDirPath) }
    var sortTemplate by remember(initial.id) { mutableStateOf(initial.sortTemplate) }
    var debounceSec by remember(initial.id) { mutableIntStateOf(initial.debounceSeconds) }
    var deleteSource by remember(initial.id) { mutableStateOf(initial.deleteSourceAfterSuccess) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (initial.name.isBlank()) stringResource(R.string.watch_folder_new_rule_btn) else stringResource(R.string.watch_folder_edit_rule),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.watch_folder_field_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = path == viewModel.defaultPresetPath("download"),
                    onClick = { path = viewModel.defaultPresetPath("download") },
                    label = { Text(stringResource(R.string.watch_folder_preset_download)) }
                )
                FilterChip(
                    selected = path == viewModel.defaultPresetPath("screenshots"),
                    onClick = { path = viewModel.defaultPresetPath("screenshots") },
                    label = { Text(stringResource(R.string.watch_folder_preset_screenshots)) }
                )
                FilterChip(
                    selected = path == viewModel.defaultPresetPath("documents"),
                    onClick = { path = viewModel.defaultPresetPath("documents") },
                    label = { Text(stringResource(R.string.watch_folder_preset_documents)) }
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(R.string.watch_folder_field_path)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = glob,
                    onValueChange = { glob = it },
                    label = { Text(stringResource(R.string.watch_folder_field_glob)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            val actionLabels = mapOf(
                WatchFolderAction.CONVERT_FORMAT to stringResource(R.string.watch_folder_action_convert),
                WatchFolderAction.STRIP_EXIF_GPS to stringResource(R.string.watch_folder_action_strip_exif),
                WatchFolderAction.COMPRESS_ARCHIVE to stringResource(R.string.watch_folder_action_compress),
                WatchFolderAction.SORT_TO_SUBFOLDER to stringResource(R.string.watch_folder_action_sort)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.watch_folder_field_action),
                options = WatchFolderAction.entries,
                selectedOption = action,
                optionLabel = { a -> actionLabels[a] ?: a.name },
                onOptionSelected = { action = it }
            )
            if (action == WatchFolderAction.CONVERT_FORMAT) {
                SettingsDropdownRow(
                    title = stringResource(R.string.watch_folder_field_target_format),
                    options = listOf("webp", "jpg", "png"),
                    selectedOption = targetFormat,
                    optionLabel = { it.uppercase() },
                    onOptionSelected = { targetFormat = it }
                )
            }
            if (action == WatchFolderAction.SORT_TO_SUBFOLDER) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = sortTemplate,
                        onValueChange = { sortTemplate = it },
                        label = { Text(stringResource(R.string.watch_folder_field_sort_template)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = outputDir,
                    onValueChange = { outputDir = it },
                    label = { Text(stringResource(R.string.watch_folder_field_output_dir)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            SettingsDropdownRow(
                title = stringResource(R.string.watch_folder_field_debounce),
                options = listOf(3, 5, 10, 30),
                selectedOption = debounceSec,
                optionLabel = { "${it}s" },
                onOptionSelected = { debounceSec = it }
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.watch_folder_field_delete_source),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                SuiteSwitch(checked = deleteSource, onCheckedChange = { deleteSource = it })
            }
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.ifBlank { path.substringAfterLast('/') },
                            watchedDirPath = path.trim(),
                            globPattern = glob.trim().ifBlank { "*" },
                            action = action,
                            targetFormat = targetFormat,
                            outputDirPath = outputDir.trim(),
                            sortTemplate = sortTemplate.trim().ifBlank { "{category}/{yyyy-mm}" },
                            debounceSeconds = debounceSec,
                            deleteSourceAfterSuccess = deleteSource
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.watch_folder_save_btn)) }
        }
    }
}
