package com.danielsapps.suite1337.ui.ai

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.ModelInstallSource
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutBanner

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnnxModelManagerScreen(
    viewModel: OnnxModelManagerViewModel,
    initialImportUri: Uri? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportFilename by remember { mutableStateOf("") }
    var pendingDeleteModel by remember { mutableStateOf<LocalAiModelState?>(null) }
    var pendingRenameModel by remember { mutableStateOf<LocalAiModelState?>(null) }

    val defaultCustomName = stringResource(R.string.onnx_mgr_default_custom_name)

    LaunchedEffect(initialImportUri) {
        if (initialImportUri != null) {
            val resolvedName = runCatching {
                context.contentResolver.query(initialImportUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: initialImportUri.lastPathSegment?.substringAfterLast('/') ?: "custom_model.onnx"
            pendingImportFilename = resolvedName.substringBeforeLast('.').ifBlank { defaultCustomName }
            pendingImportUri = initialImportUri
        }
    }

    val openOnnxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val resolvedName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "custom_model.onnx"
            pendingImportFilename = resolvedName.substringBeforeLast('.').ifBlank { defaultCustomName }
            pendingImportUri = uri
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    OnnxModelManagerContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onSelectFilter = viewModel::selectFilter,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onToggleSelectModel = viewModel::toggleSelectModel,
        onSelectAllMissingInFilter = viewModel::selectAllMissingInFilter,
        onClearModelSelection = viewModel::clearModelSelection,
        onDownloadSelected = { forceMobile -> viewModel.downloadSelectedModels(forceMobile) },
        onDownloadMissingCategory = { forceMobile -> viewModel.downloadMissingForActiveCategory(forceMobile) },
        onOverrideAllWaitingOnMobileData = viewModel::overrideAllWaitingOnMobileData,
        onCancelAllDownloads = viewModel::cancelAllActiveDownloads,
        onImportClick = { openOnnxLauncher.launch(arrayOf("*/*")) },
        onDownloadModel = { modelId, forceMobile -> viewModel.startDownload(modelId, forceMobile) },
        onCancelDownload = viewModel::cancelDownload,
        onRequestDelete = { pendingDeleteModel = it },
        onRequestRename = { pendingRenameModel = it },
        onSetAutoSelection = viewModel::setAiModelSelectionAuto,
        onSetPreferredModel = viewModel::setPreferredModelForCapability,
        onSetAllowMobileData = viewModel::setAllowMobileDataTransfers
    )

    if (pendingImportUri != null) {
        ImportCustomOnnxDialog(
            initialName = pendingImportFilename,
            initialCapability = state.selectedFilter ?: LocalAiCapability.SUPER_RES_UPSCALE,
            onDismiss = { pendingImportUri = null },
            onConfirm = { name, desc, ratings, scaleOverride ->
                val uri = pendingImportUri ?: return@ImportCustomOnnxDialog
                pendingImportUri = null
                viewModel.importCustomModel(uri, name, desc, ratings, scaleOverride)
            }
        )
    }

    pendingRenameModel?.let { target ->
        var updatedName by remember(target.spec.id) { mutableStateOf(target.spec.name) }
        AlertDialog(
            onDismissRequest = { pendingRenameModel = null },
            title = { Text(stringResource(R.string.onnx_mgr_rename_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = updatedName,
                    onValueChange = { updatedName = it },
                    label = { Text(stringResource(R.string.onnx_mgr_model_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameCustomModel(target.spec.id, updatedName)
                        pendingRenameModel = null
                    },
                    enabled = updatedName.isNotBlank()
                ) { Text(stringResource(R.string.onnx_mgr_btn_save)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameModel = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    pendingDeleteModel?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteModel = null },
            title = { Text(stringResource(R.string.onnx_mgr_delete_dialog_title, target.spec.name)) },
            text = {
                Text(stringResource(R.string.onnx_mgr_delete_dialog_body, LocalAiModelRegistry.formatFileSize(target.displaySizeBytes)))
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteModel(target.spec.id, target.spec.name)
                        pendingDeleteModel = null
                    }
                ) { Text(stringResource(R.string.onnx_mgr_btn_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteModel = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun OnnxModelManagerContent(
    state: OnnxModelManagerUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onSelectFilter: (LocalAiCapability?) -> Unit,
    onSearchQueryChange: (String) -> Unit = {},
    onToggleSelectModel: (String) -> Unit,
    onSelectAllMissingInFilter: () -> Unit,
    onClearModelSelection: () -> Unit,
    onDownloadSelected: (Boolean) -> Unit,
    onDownloadMissingCategory: (Boolean) -> Unit,
    onOverrideAllWaitingOnMobileData: () -> Unit,
    onCancelAllDownloads: () -> Unit,
    onImportClick: () -> Unit,
    onDownloadModel: (String, Boolean) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRequestDelete: (LocalAiModelState) -> Unit,
    onRequestRename: (LocalAiModelState) -> Unit = {},
    onSetAutoSelection: (Boolean) -> Unit,
    onSetPreferredModel: (LocalAiCapability, String) -> Unit,
    onSetAllowMobileData: (Boolean) -> Unit
) {
    val activeStatuses = state.downloadStatuses.values.filter {
        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
    }
    val downloadingCount = activeStatuses.count { it.state == WorkInfo.State.RUNNING && it.queuePosition == null }
    val queuedCount = activeStatuses.count { it.state == WorkInfo.State.ENQUEUED || it.queuePosition != null }
    val waitingWifiCount = if (!state.settings.allowMobileDataTransfers) {
        activeStatuses.count { it.state == WorkInfo.State.ENQUEUED }
    } else 0
    val missingInFilter = state.filteredModels.filter {
        !it.isInstalled && !it.spec.isBundled && it.spec.artifacts.isNotEmpty()
    }

    Scaffold(
        topBar = { AppTopBar(title = stringResource(R.string.onnx_mgr_title), onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            TransfersQueueShortcutBanner()
            StableSearchTextField(
                initialQuery = state.searchQuery,
                onQueryChanged = onSearchQueryChange,
                placeholderText = stringResource(R.string.onnx_mgr_search_placeholder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Default.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(26.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.onnx_mgr_header_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Text(
                                        text = stringResource(R.string.onnx_mgr_header_summary, state.allModels.count { it.isInstalled }, state.availableCapabilities.size, LocalAiCapability.entries.size),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                            if (state.isImporting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Button(onClick = onImportClick, enabled = !state.isImporting, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Icon(Icons.Default.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.onnx_mgr_import_cta))
                            }
                        }
                    }
                }

                if (activeStatuses.isNotEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.onnx_mgr_queue_banner_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                                Text(
                                    text = buildString {
                                        append(stringResource(R.string.onnx_mgr_queue_banner_summary, downloadingCount, queuedCount))
                                        if (waitingWifiCount > 0) {
                                            append(" · ")
                                            append(stringResource(R.string.onnx_mgr_queue_banner_waiting_wifi, waitingWifiCount))
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (waitingWifiCount > 0) {
                                        Button(onClick = onOverrideAllWaitingOnMobileData, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Icon(Icons.Default.CellTower, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.size(6.dp))
                                            Text(stringResource(R.string.onnx_mgr_btn_use_mobile_data))
                                        }
                                    }
                                    OutlinedButton(onClick = onCancelAllDownloads, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(stringResource(R.string.onnx_mgr_btn_cancel_all))
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.onnx_mgr_auto_select_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = stringResource(if (state.settings.aiModelSelectionAuto) R.string.onnx_mgr_auto_select_on else R.string.onnx_mgr_auto_select_off),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                SuiteSwitch(checked = state.settings.aiModelSelectionAuto, onCheckedChange = onSetAutoSelection)
                            }
                            HorizontalDivider()
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.onnx_mgr_mobile_data_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = stringResource(if (state.settings.allowMobileDataTransfers) R.string.onnx_mgr_mobile_data_on else R.string.onnx_mgr_mobile_data_off),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                SuiteSwitch(checked = state.settings.allowMobileDataTransfers, onCheckedChange = onSetAllowMobileData)
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.onnx_mgr_filter_heading), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = state.selectedFilter == null,
                                onClick = { onSelectFilter(null) },
                                label = { Text(stringResource(R.string.onnx_mgr_filter_all, state.allModels.size)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            LocalAiCapability.entries.forEach { cap ->
                                val isUnlocked = cap in state.availableCapabilities
                                FilterChip(
                                    selected = state.selectedFilter == cap,
                                    onClick = { onSelectFilter(cap) },
                                    label = { Text(stringResource(cap.shortLabelRes)) },
                                    leadingIcon = if (isUnlocked) {
                                        { Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.onnx_mgr_installed_cd), modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        if (missingInFilter.isNotEmpty() || state.selectedModelIds.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (state.selectedModelIds.isNotEmpty()) {
                                    Button(onClick = { onDownloadSelected(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(stringResource(R.string.onnx_mgr_btn_download_selected, state.selectedModelIds.size))
                                    }
                                    OutlinedButton(onClick = onClearModelSelection, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.common_clear))
                                    }
                                } else {
                                    Button(onClick = { onDownloadMissingCategory(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        val filter = state.selectedFilter
                                        Text(
                                            if (filter != null) {
                                                stringResource(R.string.onnx_mgr_btn_download_missing_category, stringResource(filter.shortLabelRes), missingInFilter.size)
                                            } else {
                                                stringResource(R.string.onnx_mgr_btn_download_all_missing, missingInFilter.size)
                                            }
                                        )
                                    }
                                    OutlinedButton(onClick = onSelectAllMissingInFilter, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.onnx_mgr_btn_select_missing))
                                    }
                                }
                            }
                        }
                    }
                }

                items(state.filteredModels, key = { it.spec.id }) { modelState ->
                    OnnxModelCard(
                        modelState = modelState,
                        downloadStatus = state.downloadStatuses[modelState.spec.id],
                        isSelectedForBatch = modelState.spec.id in state.selectedModelIds,
                        settings = state.settings,
                        activeFilter = state.selectedFilter,
                        onToggleSelect = { onToggleSelectModel(modelState.spec.id) },
                        onDownload = { forceMobile -> onDownloadModel(modelState.spec.id, forceMobile) },
                        onCancelDownload = { onCancelDownload(modelState.spec.id) },
                        onDelete = { onRequestDelete(modelState) },
                        onRename = { onRequestRename(modelState) },
                        onSetPreferred = { cap -> onSetPreferredModel(cap, modelState.spec.id) }
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun OnnxModelManagerLargeFontPreview() {
    val sampleModels = LocalAiModelRegistry.catalogModels.take(3).map { spec ->
        LocalAiModelState(
            spec = spec,
            source = if (spec.isBundled) ModelInstallSource.BUNDLED else ModelInstallSource.NOT_INSTALLED,
            installedSizeBytes = if (spec.isBundled) spec.approximateSizeBytes else 0L
        )
    }
    MaterialTheme {
        OnnxModelManagerContent(
            state = OnnxModelManagerUiState(
                allModels = sampleModels,
                filteredModels = sampleModels,
                availableCapabilities = setOf(LocalAiCapability.BACKGROUND_REMOVAL),
                settings = AppSettings(allowMobileDataTransfers = false)
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {}, onSelectFilter = {}, onToggleSelectModel = {}, onSelectAllMissingInFilter = {},
            onClearModelSelection = {}, onDownloadSelected = {}, onDownloadMissingCategory = {},
            onOverrideAllWaitingOnMobileData = {}, onCancelAllDownloads = {}, onImportClick = {},
            onDownloadModel = { _, _ -> }, onCancelDownload = {}, onRequestDelete = {},
            onSetAutoSelection = {}, onSetPreferredModel = { _, _ -> }, onSetAllowMobileData = {}
        )
    }
}
