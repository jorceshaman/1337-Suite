package com.danielsapps.suite1337.ui.studio.photo.stack

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStack
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSaveMode
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolKind
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import kotlin.math.roundToInt

/** Snapseed *View Edits* drawer: reorder, toggle, opacity, re-open sliders, paint Stack Brush, delete, save/share Look. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoEditStackSheet(
    stack: PhotoEditStack,
    defaultLookName: String,
    onToggleEnabled: (String) -> Unit,
    onOpacityChange: (String, Float) -> Unit,
    onEditStep: (String) -> Unit,
    onOpenBrushMask: (String) -> Unit,
    onMoveStep: (Int, Int) -> Unit,
    onDeleteStep: (String) -> Unit,
    onSaveLook: (String) -> Unit,
    onShareQrCard: (String) -> Unit,
    onSaveSidecar: () -> Unit,
    onDismiss: () -> Unit
) {
    var showSaveLookDialog by remember { mutableStateOf(false) }
    var lookNameInput by remember(defaultLookName) { mutableStateOf(defaultLookName.ifBlank { "Custom Look" }) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.pstack_drawer_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (stack.steps.isEmpty()) {
                Text(stringResource(R.string.pstack_drawer_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                stack.steps.forEachIndexed { idx, step ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(onClick = { onToggleEnabled(step.stepId) }) {
                                    Icon(
                                        if (step.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                        stringResource(R.string.pstack_step_toggle_cd)
                                    )
                                }
                                Text(
                                    text = "${idx + 1}. ${stringResource(PhotoToolUiRegistry.toolLabelRes(step.toolPayload.toolKind))}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { onMoveStep(idx, idx - 1) }, enabled = idx > 0) {
                                    Icon(Icons.Default.ArrowUpward, stringResource(R.string.pstack_step_move_up))
                                }
                                IconButton(onClick = { onMoveStep(idx, idx + 1) }, enabled = idx < stack.steps.lastIndex) {
                                    Icon(Icons.Default.ArrowDownward, stringResource(R.string.pstack_step_move_down))
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.pstack_step_opacity_fmt, (step.opacity * 100f).roundToInt()), style = MaterialTheme.typography.labelSmall)
                                SuiteSlider(value = step.opacity, onValueChange = { onOpacityChange(step.stepId, it) }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                AssistChip(
                                    onClick = { onEditStep(step.stepId) },
                                    leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(16.dp)) },
                                    label = { Text(stringResource(R.string.pstack_step_edit_params)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                AssistChip(
                                    onClick = { onOpenBrushMask(step.stepId) },
                                    leadingIcon = { Icon(Icons.Default.Brush, null, Modifier.size(16.dp)) },
                                    label = { Text(stringResource(if (step.stepBrushMask != null) R.string.pstack_step_edit_mask else R.string.pstack_step_add_mask)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                AssistChip(
                                    onClick = { onDeleteStep(step.stepId) },
                                    leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(16.dp)) },
                                    label = { Text(stringResource(R.string.pstack_action_delete)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showSaveLookDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Save, null); Text(" " + stringResource(R.string.pstack_action_save_look))
                    }
                    OutlinedButton(onClick = { onShareQrCard(lookNameInput) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.QrCode2, null); Text(" " + stringResource(R.string.pstack_action_share_qr_card))
                    }
                    OutlinedButton(onClick = onSaveSidecar, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pstack_action_save_sidecar))
                    }
                }
            }
        }
    }

    if (showSaveLookDialog) {
        AlertDialog(
            onDismissRequest = { showSaveLookDialog = false },
            title = { Text(stringResource(R.string.pstack_save_look_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = lookNameInput,
                    onValueChange = { lookNameInput = it },
                    label = { Text(stringResource(R.string.pstack_save_look_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showSaveLookDialog = false
                    onSaveLook(lookNameInput)
                }) { Text(stringResource(R.string.pstack_action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveLookDialog = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoToolsGridSheet(
    onSelectTool: (PhotoToolKind) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.pstack_tools_sheet_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PhotoToolKind.entries.forEach { kind ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.clickable { onSelectTool(kind) }.heightIn(min = 52.dp)
                    ) {
                        Text(
                            text = stringResource(PhotoToolUiRegistry.toolLabelRes(kind)),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoStackExportSheet(
    state: PhotoStackEditorUiState,
    onUpdate: (
        saveMode: PhotoStackSaveMode?,
        format: ImageOutputFormat?,
        quality: Int?,
        preserveExif: Boolean?,
        preserveGainmap: Boolean?,
        saveToRemoteFolder: Boolean?,
        saveSidecar: Boolean?
    ) -> Unit,
    onExportNow: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.pstack_export_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.exportSaveMode == PhotoStackSaveMode.SAVE_COPY,
                    onClick = { onUpdate(PhotoStackSaveMode.SAVE_COPY, null, null, null, null, null, null) },
                    label = { Text(stringResource(R.string.pstack_export_save_copy)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.exportSaveMode == PhotoStackSaveMode.REPLACE_ORIGINAL,
                    onClick = { onUpdate(PhotoStackSaveMode.REPLACE_ORIGINAL, null, null, null, null, null, null) },
                    label = { Text(stringResource(R.string.pstack_export_replace_original)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ImageOutputFormat.JPEG, ImageOutputFormat.PNG, ImageOutputFormat.WEBP).forEach { fmt ->
                    FilterChip(
                        selected = state.exportFormat == fmt,
                        onClick = { onUpdate(null, fmt, null, null, null, null, null) },
                        label = { Text(fmt.extension.uppercase()) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Text(stringResource(R.string.pstack_export_quality_fmt, state.exportQuality), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(
                value = state.exportQuality.toFloat(),
                onValueChange = { onUpdate(null, null, it.roundToInt(), null, null, null, null) },
                valueRange = 50f..100f
            )
            ExportSwitchRow(stringResource(R.string.pstack_export_preserve_exif), state.exportPreserveExif) { onUpdate(null, null, null, it, null, null, null) }
            ExportSwitchRow(stringResource(R.string.pstack_export_preserve_gainmap), state.exportPreserveGainmap) { onUpdate(null, null, null, null, it, null, null) }
            if (state.isRemoteSource) {
                ExportSwitchRow(stringResource(R.string.pstack_export_remote_same_folder), state.exportSaveToRemoteFolder) { onUpdate(null, null, null, null, null, it, null) }
            }
            ExportSwitchRow(stringResource(R.string.pstack_export_save_sidecar), state.exportSaveSidecar) { onUpdate(null, null, null, null, null, null, it) }
            Button(onClick = onExportNow, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.pstack_export_confirm_btn))
            }
        }
    }
}

@Composable
private fun ExportSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        SuiteSwitch(checked = checked, onCheckedChange = onChange)
    }
}
