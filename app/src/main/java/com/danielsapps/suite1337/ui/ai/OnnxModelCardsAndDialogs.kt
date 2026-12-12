package com.danielsapps.suite1337.ui.ai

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.ai.local.ModelInstallSource
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.components.CapabilityRatingBadge
import com.danielsapps.suite1337.ui.ai.components.ModelStatusPill
import com.danielsapps.suite1337.ui.components.SuiteSlider
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnnxModelCard(
    modelState: LocalAiModelState,
    downloadStatus: ModelDownloadStatus?,
    isSelectedForBatch: Boolean,
    settings: AppSettings,
    activeFilter: LocalAiCapability?,
    onToggleSelect: () -> Unit,
    onDownload: (forceMobile: Boolean) -> Unit,
    onCancelDownload: () -> Unit,
    onDelete: () -> Unit,
    onRename: () -> Unit = {},
    onSetPreferred: (LocalAiCapability) -> Unit
) {
    val isDownloading = downloadStatus != null &&
        (downloadStatus.state == WorkInfo.State.RUNNING || downloadStatus.state == WorkInfo.State.ENQUEUED)
    val waitingForWifi = downloadStatus?.state == WorkInfo.State.ENQUEUED && !settings.allowMobileDataTransfers
    val canSelectForBatch = !modelState.isInstalled && !modelState.spec.isBundled &&
        modelState.spec.artifacts.isNotEmpty() && !isDownloading

    val selectCd = stringResource(
        if (isSelectedForBatch) R.string.onnx_mgr_selected_cd else R.string.onnx_mgr_select_cd
    )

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
            width = if (modelState.isInstalled || isSelectedForBatch) 1.5.dp else 1.dp,
            color = when {
                isSelectedForBatch -> MaterialTheme.colorScheme.primary
                modelState.isInstalled -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                if (canSelectForBatch) {
                    Checkbox(
                        checked = isSelectedForBatch,
                        onCheckedChange = { onToggleSelect() },
                        modifier = Modifier.semantics { contentDescription = selectCd }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelState.spec.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = buildString {
                            append(LocalAiModelRegistry.formatFileSize(modelState.displaySizeBytes))
                            append(" · ")
                            append(modelState.spec.architectureFamily)
                            append(" · ")
                            append(modelState.spec.tensorDtype)
                            if (modelState.spec.scaleFactor > 1) append(" · ${modelState.spec.scaleFactor}×")
                            if (modelState.spec.files.size > 1) {
                                append(" · ")
                                append(stringResource(R.string.onnx_mgr_model_meta_files, modelState.spec.files.size))
                            }
                            append(" · ${modelState.spec.license}")
                        },
                        style = MaterialTheme.typography.labelMedium,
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

            if (modelState.sha256 != null && modelState.isInstalled) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.onnx_mgr_sha256_verified, modelState.sha256.take(12)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isDownloading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val queueBadgeText = when {
                        waitingForWifi -> stringResource(R.string.onnx_mgr_status_waiting_wifi)
                        downloadStatus.queuePosition != null -> stringResource(
                            R.string.onnx_mgr_status_queued_pos,
                            downloadStatus.queuePosition
                        )
                        else -> stringResource(R.string.onnx_mgr_status_downloading)
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = queueBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    if (downloadStatus.progressPercent > 0) {
                        LinearProgressIndicator(
                            progress = { downloadStatus.progressPercent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        text = when {
                            waitingForWifi -> stringResource(R.string.onnx_mgr_status_waiting_wifi_detail)
                            downloadStatus.queuePosition != null -> stringResource(
                                R.string.onnx_mgr_status_queued_pos,
                                downloadStatus.queuePosition
                            )
                            downloadStatus.detail.isNotBlank() -> downloadStatus.detail
                            else -> stringResource(R.string.onnx_mgr_status_downloading_verifying)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (downloadStatus?.state == WorkInfo.State.FAILED && !downloadStatus.errorMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = downloadStatus.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                when {
                    isDownloading -> {
                        OutlinedButton(onClick = onCancelDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.common_cancel))
                        }
                        if (waitingForWifi) {
                            Button(onClick = { onDownload(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.CellTower, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.onnx_mgr_btn_use_mobile_data))
                            }
                        }
                    }

                    !modelState.isInstalled -> {
                        Button(onClick = { onDownload(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(
                                stringResource(
                                    if (settings.allowMobileDataTransfers) R.string.onnx_mgr_btn_download
                                    else R.string.onnx_mgr_btn_download_wifi
                                )
                            )
                        }
                        if (!settings.allowMobileDataTransfers) {
                            OutlinedButton(onClick = { onDownload(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.CellTower, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.onnx_mgr_btn_download_mobile_override))
                            }
                        }
                    }

                    else -> {
                        val targetCap = activeFilter?.takeIf { modelState.spec.supports(it) }
                            ?: modelState.spec.capabilities.firstOrNull()
                        if (targetCap != null) {
                            val isPreferred = !settings.aiModelSelectionAuto &&
                                settings.preferredAiModelsByCapability[targetCap.id] == modelState.spec.id
                            OutlinedButton(onClick = { onSetPreferred(targetCap) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(
                                    if (isPreferred) {
                                        stringResource(R.string.onnx_mgr_btn_preferred_cap, stringResource(targetCap.shortLabelRes))
                                    } else {
                                        stringResource(R.string.onnx_mgr_btn_set_preferred)
                                    }
                                )
                            }
                        }
                        if (modelState.spec.isCustomImported) {
                            OutlinedButton(onClick = onRename, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.onnx_mgr_btn_rename))
                            }
                        }
                        if (modelState.source != ModelInstallSource.BUNDLED) {
                            OutlinedButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(stringResource(R.string.onnx_mgr_btn_delete))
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
internal fun ImportCustomOnnxDialog(
    initialName: String,
    initialCapability: LocalAiCapability,
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String, ratings: Map<LocalAiCapability, Float>, scaleOverride: Int?) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var description by remember { mutableStateOf("") }
    var scaleOverride by remember { mutableStateOf<Int?>(null) }
    val selectedRatings = remember { mutableStateMapOf(initialCapability to 8.0f) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.onnx_mgr_import_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.onnx_mgr_import_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.onnx_mgr_model_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.onnx_mgr_import_desc_label)) },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.onnx_mgr_import_scale_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = scaleOverride == null,
                        onClick = { scaleOverride = null },
                        label = { Text(stringResource(R.string.onnx_mgr_import_auto_probe)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    listOf(1, 2, 3, 4).forEach { factor ->
                        FilterChip(
                            selected = scaleOverride == factor,
                            onClick = { scaleOverride = factor },
                            label = { Text(stringResource(R.string.split_cmp_zoom_preset, factor)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.onnx_mgr_import_caps_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LocalAiCapability.entries.forEach { cap ->
                        val isSelected = selectedRatings.containsKey(cap)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (isSelected) {
                                    if (selectedRatings.size > 1) selectedRatings.remove(cap)
                                } else {
                                    selectedRatings[cap] = 8.0f
                                }
                            },
                            label = { Text(stringResource(cap.shortLabelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                selectedRatings.keys.toList().forEach { cap ->
                    val current = selectedRatings[cap] ?: 8.0f
                    Column {
                        Text(
                            text = stringResource(
                                R.string.onnx_mgr_import_rating_row,
                                stringResource(cap.titleRes),
                                LocalAiModelRegistry.formatRating(current)
                            ),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = current,
                            onValueChange = { v -> selectedRatings[cap] = ((v * 2f).roundToInt() / 2f).coerceIn(1.0f, 10.0f) },
                            valueRange = 1.0f..10.0f
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, description, selectedRatings.toMap(), scaleOverride) },
                enabled = name.isNotBlank() && selectedRatings.isNotEmpty()
            ) {
                Text(stringResource(R.string.onnx_mgr_import_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
