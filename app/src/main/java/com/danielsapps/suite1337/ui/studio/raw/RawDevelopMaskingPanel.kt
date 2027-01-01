package com.danielsapps.suite1337.ui.studio.raw

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatchPrediction
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.raw.LocalMaskSourceKind
import com.danielsapps.suite1337.core.studio.raw.MaskBooleanOp
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawDevelopMaskingPanel(
    state: RawDevelopUiState,
    viewModel: RawDevelopViewModel,
    onImportXmpClick: () -> Unit,
    onBatchApplyClick: () -> Unit
) {
    val masks = state.params.grading.localMasks
    val active = state.selectedMask
    var nextOp by remember { mutableStateOf(MaskBooleanOp.ADD) }
    val defaultMaskTitle = stringResource(R.string.lr_mask_default_name, masks.size + 1)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lr_presets_batch_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onImportXmpClick, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.FileOpen, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.lr_import_xmp_btn))
                }
                OutlinedButton(onClick = viewModel::copyDevelopSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.lr_copy_settings_btn))
                }
                OutlinedButton(
                    onClick = viewModel::pasteDevelopSettings,
                    enabled = state.hasCopiedDevelopParams,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentPaste, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.lr_paste_settings_btn))
                }
                OutlinedButton(onClick = onBatchApplyClick, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.BatchPrediction, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.lr_batch_apply_btn))
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lr_masking_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                AssistChip(
                    onClick = { viewModel.addNamedMask(defaultMaskTitle) },
                    leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
                    label = { Text(stringResource(R.string.lr_mask_new_btn)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (state.isRunningMaskAi) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Text(stringResource(R.string.lr_mask_bool_op_label), style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MaskBooleanOp.entries.forEach { op ->
                    FilterChip(
                        selected = nextOp == op,
                        onClick = { nextOp = op },
                        label = { Text(stringResource(op.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LocalMaskSourceKind.entries.forEach { kind ->
                    AssistChip(
                        onClick = { viewModel.addMaskComponent(kind, nextOp, defaultMaskTitle) },
                        label = { Text(stringResource(kind.labelRes)) },
                        enabled = !state.isRunningMaskAi,
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (masks.isNotEmpty()) {
                HorizontalDivider()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    masks.forEach { m ->
                        FilterChip(
                            selected = m.id == active?.id,
                            onClick = { viewModel.selectMask(m.id) },
                            label = { Text("${m.name} (${m.components.size})") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            active?.let { mask ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(mask.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { viewModel.updateMask(mask.id) { it.copy(enabled = !it.enabled) } }) {
                        Icon(if (mask.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff, stringResource(R.string.lr_mask_toggle_cd))
                    }
                    IconButton(onClick = { viewModel.updateMask(mask.id) { it.copy(inverted = !it.inverted) } }) {
                        Icon(Icons.Default.Flip, stringResource(R.string.lr_mask_invert_cd), tint = if (mask.inverted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = { viewModel.deleteMask(mask.id) }) {
                        Icon(Icons.Default.Delete, stringResource(R.string.pstack_action_delete))
                    }
                }

                mask.components.forEach { cmp ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "${stringResource(cmp.op.labelRes)} · ${stringResource(cmp.kind.labelRes)}" + (if (cmp.modelLabel.isNotBlank()) " (${cmp.modelLabel})" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            viewModel.updateMask(mask.id) { m ->
                                m.copy(components = m.components.map {
                                    if (it.id == cmp.id) {
                                        val next = MaskBooleanOp.entries[(it.op.ordinal + 1) % MaskBooleanOp.entries.size]
                                        it.copy(op = next)
                                    } else it
                                })
                            }
                        }) {
                            Icon(Icons.Default.Add, stringResource(R.string.lr_mask_cycle_op_cd))
                        }
                        IconButton(onClick = {
                            viewModel.updateMask(mask.id) { m -> m.copy(components = m.components.filterNot { it.id == cmp.id }) }
                        }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.pstack_action_delete))
                        }
                    }
                }

                val adj = mask.adjustments
                RawLabeledSlider(stringResource(R.string.lr_mask_opacity_fmt, (mask.opacity * 100f).roundToInt()), mask.opacity, 0f..1f) { v ->
                    viewModel.updateMask(mask.id) { it.copy(opacity = v) }
                }
                RawLabeledSlider(stringResource(R.string.raw_exposure_label, String.format(Locale.US, "%+.2f", adj.exposureEv)), adj.exposureEv, -4f..4f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(exposureEv = v) }
                }
                RawLabeledSlider(stringResource(R.string.lr_mask_temp_fmt, signedPct(adj.tempShift)), adj.tempShift, -1f..1f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(tempShift = v) }
                }
                RawLabeledSlider(stringResource(R.string.lr_mask_tint_fmt, signedPct(adj.tintShift)), adj.tintShift, -1f..1f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(tintShift = v) }
                }
                RawLabeledSlider(stringResource(R.string.raw_contrast_label, signedPct(adj.contrast)), adj.contrast, -1f..1f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(contrast = v) }
                }
                RawLabeledSlider(stringResource(R.string.raw_saturation_label, signedPct(adj.saturation)), adj.saturation, -1f..1f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(saturation = v) }
                }
                RawLabeledSlider(stringResource(R.string.lr_mask_sharpness_fmt, (adj.sharpness * 100f).roundToInt()), adj.sharpness, 0f..1f) { v ->
                    viewModel.updateMaskAdjustments(mask.id) { it.copy(sharpness = v) }
                }
            }
        }
    }
}
