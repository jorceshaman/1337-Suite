package com.danielsapps.suite1337.ui.ai.enhancer

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Verified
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.ai.local.ModelInstallSource
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.components.CapabilityRatingBadge
import com.danielsapps.suite1337.ui.ai.components.ModelStatusPill

/**
 * In-studio model downloader & safe pure-Kotlin Custom Model Loader sheet for:
 * - On-demand SHA-256 catalog downloads (`SPAN`, `SRVGGNetCompact`, `Real-ESRGAN`, `CodeFormer`, `DDColor`, `IS-Net`)
 * - Custom user imports (`.onnx`, `.safetensors`, PyTorch `.pt`/`.pth`/`.ckpt` safe ZIP, `.mnn` FlatBuffer)
 * - Naming, renaming, deleting, per-job model overrides, and `16×16` probe diagnostics.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiEnhancerCustomModelSheet(
    allModels: List<LocalAiModelState>,
    downloadStatuses: Map<String, ModelDownloadStatus>,
    settings: AppSettings,
    config: EnhancerJobConfig,
    lastDiagnosticsMessage: UiText?,
    isImporting: Boolean,
    onDismiss: () -> Unit,
    onDownloadModel: (modelId: String, forceMobile: Boolean) -> Unit,
    onCancelDownload: (modelId: String) -> Unit,
    onImportCustomFile: (
        uri: Uri,
        name: String,
        description: String,
        ratings: Map<LocalAiCapability, Float>,
        scaleOverride: Int?
    ) -> Unit,
    onRenameCustomModel: (modelId: String, newName: String) -> Unit,
    onDeleteCustomModel: (modelId: String, modelName: String) -> Unit,
    onSelectOverrideModel: (LocalAiCapability, String?) -> Unit,
    onOpenFullModelManager: (() -> Unit)?
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)

    var selectedCapabilityFilter by remember {
        mutableStateOf<LocalAiCapability?>(LocalAiCapability.SUPER_RES_UPSCALE)
    }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingImportInitialName by remember { mutableStateOf("") }
    var pendingRenameModel by remember { mutableStateOf<LocalAiModelState?>(null) }

    val enhancerCaps = remember {
        listOf(
            LocalAiCapability.SUPER_RES_UPSCALE,
            LocalAiCapability.FACE_RESTORATION,
            LocalAiCapability.PHOTO_COLORIZATION,
            LocalAiCapability.BACKGROUND_REMOVAL
        )
    }

    val openCustomModelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val resolvedName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "custom_model.onnx"
            pendingImportInitialName = resolvedName.substringBeforeLast('.').ifBlank {
                resources.getString(R.string.enhancer_sheet_default_custom_name)
            }
            pendingImportUri = uri
        }
    }

    val displayedModels = remember(allModels, selectedCapabilityFilter) {
        val enhancerOnly = allModels.filter { st ->
            st.spec.capabilities.any { it in enhancerCaps }
        }
        val filtered = if (selectedCapabilityFilter == null) {
            enhancerOnly
        } else {
            enhancerOnly.filter { it.spec.supports(selectedCapabilityFilter!!) }
        }
        filtered.sortedWith(
            compareByDescending<LocalAiModelState> { it.spec.isCustomImported }
                .thenByDescending { it.isInstalled }
                .thenByDescending {
                    selectedCapabilityFilter?.let { cap -> it.spec.ratingFor(cap) } ?: 5f
                }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.enhancer_sheet_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.enhancer_sheet_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (onOpenFullModelManager != null) {
                        TextButton(onClick = onOpenFullModelManager) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.enhancer_sheet_manager_btn))
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = stringResource(R.string.enhancer_sheet_loader_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Text(
                            text = stringResource(R.string.enhancer_sheet_loader_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        if (isImporting) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        lastDiagnosticsMessage?.let { diag ->
                            val diagStr = diag.asString()
                            if (diagStr.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = diagStr,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = { openCustomModelLauncher.launch(arrayOf("*/*")) },
                            enabled = !isImporting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.enhancer_sheet_import_cta))
                        }
                    }
                }
            }

            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilterChip(
                        selected = selectedCapabilityFilter == null,
                        onClick = { selectedCapabilityFilter = null },
                        label = { Text(stringResource(R.string.enhancer_sheet_filter_all)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    enhancerCaps.forEach { cap ->
                        FilterChip(
                            selected = selectedCapabilityFilter == cap,
                            onClick = { selectedCapabilityFilter = cap },
                            label = { Text(stringResource(cap.shortLabelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            items(displayedModels, key = { it.spec.id }) { modelState ->
                val dlStatus = downloadStatuses[modelState.spec.id]
                val isDownloading = dlStatus != null &&
                    (dlStatus.state == WorkInfo.State.RUNNING || dlStatus.state == WorkInfo.State.ENQUEUED)
                val waitingWifi = dlStatus?.state == WorkInfo.State.ENQUEUED && !settings.allowMobileDataTransfers

                val targetCap = selectedCapabilityFilter?.takeIf { modelState.spec.supports(it) }
                    ?: modelState.spec.capabilities.firstOrNull { it in enhancerCaps }
                    ?: LocalAiCapability.SUPER_RES_UPSCALE

                val currentOverride = when (targetCap) {
                    LocalAiCapability.SUPER_RES_UPSCALE -> config.superResModelOverrideId
                    LocalAiCapability.FACE_RESTORATION -> config.faceModelOverrideId
                    LocalAiCapability.PHOTO_COLORIZATION -> config.colorizeModelOverrideId
                    LocalAiCapability.BACKGROUND_REMOVAL -> config.bgRemovalModelOverrideId
                    else -> null
                }
                val isActiveOverride = currentOverride == modelState.spec.id

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (modelState.isInstalled) {
                            MaterialTheme.colorScheme.surface
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ),
                    border = BorderStroke(
                        width = if (isActiveOverride) 2.dp else 1.dp,
                        color = if (isActiveOverride) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = modelState.spec.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = buildString {
                                        append(LocalAiModelRegistry.formatFileSize(modelState.displaySizeBytes))
                                        append(" · ")
                                        append(modelState.spec.architectureFamily)
                                        append(" · ")
                                        append(modelState.spec.tensorDtype)
                                        if (modelState.spec.scaleFactor > 1) {
                                            append(" · ${modelState.spec.scaleFactor}×")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            ModelStatusPill(source = modelState.source)
                        }

                        Text(
                            text = modelState.spec.descriptionUiText.asString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            modelState.spec.capabilityRatings.forEach { (cap, rating) ->
                                CapabilityRatingBadge(capability = cap, rating = rating)
                            }
                        }

                        if (modelState.isInstalled && !modelState.sha256.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = stringResource(
                                        R.string.enhancer_sheet_sha_prefix,
                                        modelState.sha256.take(12)
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (isDownloading) {
                            if (dlStatus.progressPercent > 0) {
                                LinearProgressIndicator(
                                    progress = { dlStatus.progressPercent / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Text(
                                text = if (waitingWifi) {
                                    stringResource(R.string.enhancer_sheet_waiting_wifi)
                                } else {
                                    dlStatus.detail.ifBlank {
                                        stringResource(R.string.enhancer_sheet_dl_verifying)
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when {
                                isDownloading -> {
                                    OutlinedButton(
                                        onClick = { onCancelDownload(modelState.spec.id) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text(stringResource(R.string.common_cancel))
                                    }
                                    if (waitingWifi) {
                                        Button(
                                            onClick = { onDownloadModel(modelState.spec.id, true) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.CellTower, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text(stringResource(R.string.enhancer_sheet_mobile_data_btn))
                                        }
                                    }
                                }

                                !modelState.isInstalled -> {
                                    Button(
                                        onClick = { onDownloadModel(modelState.spec.id, false) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text(
                                            stringResource(
                                                if (settings.allowMobileDataTransfers) {
                                                    R.string.enhancer_sheet_dl_btn
                                                } else {
                                                    R.string.enhancer_sheet_dl_wifi
                                                }
                                            )
                                        )
                                    }
                                    if (!settings.allowMobileDataTransfers) {
                                        OutlinedButton(
                                            onClick = { onDownloadModel(modelState.spec.id, true) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.CellTower, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text(stringResource(R.string.enhancer_sheet_mobile_data_btn))
                                        }
                                    }
                                }

                                else -> {
                                    OutlinedButton(
                                        onClick = {
                                            onSelectOverrideModel(
                                                targetCap,
                                                if (isActiveOverride) null else modelState.spec.id
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            if (isActiveOverride) {
                                                stringResource(
                                                    R.string.enhancer_sheet_selected_cap,
                                                    stringResource(targetCap.shortLabelRes)
                                                )
                                            } else {
                                                stringResource(R.string.enhancer_sheet_use_for_job)
                                            }
                                        )
                                    }
                                    if (modelState.spec.isCustomImported) {
                                        OutlinedButton(
                                            onClick = { pendingRenameModel = modelState },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text(stringResource(R.string.enhancer_sheet_rename_btn))
                                        }
                                    }
                                    if (modelState.source != ModelInstallSource.BUNDLED) {
                                        OutlinedButton(
                                            onClick = { onDeleteCustomModel(modelState.spec.id, modelState.spec.name) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.size(4.dp))
                                            Text(stringResource(R.string.enhancer_sheet_delete_btn))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.size(20.dp)) }
        }
    }

    pendingImportUri?.let { uri ->
        var name by remember(uri) { mutableStateOf(pendingImportInitialName) }
        var description by remember(uri) { mutableStateOf("") }
        var scaleOverride by remember(uri) { mutableStateOf<Int?>(null) }
        val selectedCaps = remember(uri) {
            mutableStateMapOf((selectedCapabilityFilter ?: LocalAiCapability.SUPER_RES_UPSCALE) to 8.5f)
        }

        AlertDialog(
            onDismissRequest = { pendingImportUri = null },
            title = { Text(stringResource(R.string.enhancer_sheet_import_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.enhancer_sheet_model_name_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text(stringResource(R.string.enhancer_sheet_notes_label)) },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.enhancer_sheet_capabilities_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        enhancerCaps.forEach { cap ->
                            val selected = selectedCaps.containsKey(cap)
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (selected && selectedCaps.size > 1) selectedCaps.remove(cap)
                                    else selectedCaps[cap] = 8.5f
                                },
                                label = { Text(stringResource(cap.shortLabelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.enhancer_sheet_scale_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = scaleOverride == null,
                            onClick = { scaleOverride = null },
                            label = { Text(stringResource(R.string.enhancer_sheet_auto_probe)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        listOf(1, 2, 3, 4).forEach { s ->
                            FilterChip(
                                selected = scaleOverride == s,
                                onClick = { scaleOverride = s },
                                label = { Text(stringResource(R.string.split_cmp_zoom_preset, s)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingImportUri = null
                        onImportCustomFile(uri, name, description, selectedCaps.toMap(), scaleOverride)
                    },
                    enabled = name.isNotBlank() && selectedCaps.isNotEmpty()
                ) {
                    Text(stringResource(R.string.enhancer_sheet_verify_convert))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportUri = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    pendingRenameModel?.let { target ->
        var newName by remember(target.spec.id) { mutableStateOf(target.spec.name) }
        AlertDialog(
            onDismissRequest = { pendingRenameModel = null },
            title = { Text(stringResource(R.string.enhancer_sheet_rename_title)) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text(stringResource(R.string.enhancer_sheet_model_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameCustomModel(target.spec.id, newName)
                        pendingRenameModel = null
                    },
                    enabled = newName.isNotBlank()
                ) {
                    Text(stringResource(R.string.enhancer_sheet_save_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameModel = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
