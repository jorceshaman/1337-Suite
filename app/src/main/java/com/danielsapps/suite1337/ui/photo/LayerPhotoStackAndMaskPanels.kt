package com.danielsapps.suite1337.ui.photo

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.StudioBlendMode
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerStackPanel(
    state: LayerPhotoEditorUiState,
    viewModel: LayerPhotoEditorViewModel,
    onPickOverlayPhoto: () -> Unit,
    onPickCutoutLayer: () -> Unit,
    onOpenAiCutout: (() -> Unit)?
) {
    val project = state.project ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistChip(onClick = onPickOverlayPhoto, leadingIcon = { Icon(Icons.Default.AddPhotoAlternate, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_studio_add_photo)) }, modifier = Modifier.heightIn(min = 48.dp))
            AssistChip(onClick = onPickCutoutLayer, leadingIcon = { Icon(Icons.Default.ContentCut, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_studio_add_cutout)) }, modifier = Modifier.heightIn(min = 48.dp))
            AssistChip(onClick = viewModel::addAdjustmentLayer, leadingIcon = { Icon(Icons.Default.Tune, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_add_adjustment)) }, modifier = Modifier.heightIn(min = 48.dp))
            AssistChip(onClick = viewModel::addLayerGroup, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_add_group)) }, modifier = Modifier.heightIn(min = 48.dp))
            if (onOpenAiCutout != null) {
                AssistChip(onClick = onOpenAiCutout, leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_studio_add_ai_cutout)) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }

        // Top-most layer first (Photoshop convention)
        project.layers.asReversed().forEach { layer ->
            val selected = layer.id == state.selectedLayerId
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                modifier = Modifier.fillMaxWidth().clickable { viewModel.selectLayer(layer.id) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (layer.clipToBelow) {
                        Icon(Icons.Default.SubdirectoryArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        text = layer.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected || layer is StudioLayer.LayerGroup) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                    )
                    IconButton(onClick = { viewModel.toggleVisibility(layer.id) }) {
                        Icon(if (layer.visible) Icons.Default.Visibility else Icons.Default.VisibilityOff, stringResource(R.string.layer_cd_visibility))
                    }
                    IconButton(onClick = { viewModel.toggleLock(layer.id) }) {
                        Icon(if (layer.locked) Icons.Default.Lock else Icons.Default.LockOpen, stringResource(R.string.layer_cd_lock))
                    }
                }
            }
        }

        state.selectedLayer?.let { sel ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(sel.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    StudioDropdown(
                        label = stringResource(R.string.layer_blend_mode_label),
                        options = StudioBlendMode.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                        selected = sel.blendMode,
                        onSelect = { bm -> viewModel.updateLayer(sel.id) { it.withCommon(blendMode = bm) } }
                    )
                    Text(stringResource(R.string.layer_opacity_fmt, (sel.opacity * 100f).roundToInt()), style = MaterialTheme.typography.labelMedium)
                    SuiteSlider(value = sel.opacity, onValueChange = { op -> viewModel.updateLayer(sel.id, false) { it.withCommon(opacity = op) } }, valueRange = 0f..1f)

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = sel.clipToBelow, onClick = { viewModel.toggleClipToBelow(sel.id) }, label = { Text(stringResource(R.string.layer_clip_mask_toggle)) }, modifier = Modifier.heightIn(min = 48.dp))
                        AssistChip(onClick = { viewModel.moveLayerOrder(sel.id, 1) }, leadingIcon = { Icon(Icons.Default.ArrowUpward, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_move_up)) }, modifier = Modifier.heightIn(min = 48.dp))
                        AssistChip(onClick = { viewModel.moveLayerOrder(sel.id, -1) }, leadingIcon = { Icon(Icons.Default.ArrowDownward, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_move_down)) }, modifier = Modifier.heightIn(min = 48.dp))
                        AssistChip(onClick = { viewModel.mergeLayerDown(sel.id) }, leadingIcon = { Icon(Icons.Default.MergeType, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_merge_down)) }, modifier = Modifier.heightIn(min = 48.dp))
                        AssistChip(onClick = { viewModel.duplicateLayer(sel.id) }, leadingIcon = { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_duplicate)) }, modifier = Modifier.heightIn(min = 48.dp))
                        AssistChip(onClick = { viewModel.deleteLayer(sel.id) }, leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.pstack_action_delete)) }, modifier = Modifier.heightIn(min = 48.dp))
                    }

                    if (sel is StudioLayer.ImageOverlay) {
                        HorizontalDivider()
                        Text(stringResource(R.string.layer_cutout_blend_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { viewModel.harmonizeSelectedCutout(sel.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                            Text(" " + stringResource(R.string.layer_harmonize_btn))
                        }
                        Text(stringResource(R.string.layer_harmonize_fmt, (sel.harmonizeStrength * 100f).roundToInt()), style = MaterialTheme.typography.labelSmall)
                        SuiteSlider(value = sel.harmonizeStrength, onValueChange = { s -> viewModel.updateLayer(sel.id, false) { if (it is StudioLayer.ImageOverlay) it.copy(harmonizeStrength = s) else it } }, valueRange = 0f..1f)

                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.layer_drop_shadow_label), style = MaterialTheme.typography.bodyMedium)
                            SuiteSwitch(checked = sel.shadowEffect.dropEnabled, onCheckedChange = { en -> viewModel.updateShadowEffect(sel.id) { it.copy(dropEnabled = en) } })
                        }
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.layer_contact_shadow_label), style = MaterialTheme.typography.bodyMedium)
                            SuiteSwitch(checked = sel.shadowEffect.contactEnabled, onCheckedChange = { en -> viewModel.updateShadowEffect(sel.id) { it.copy(contactEnabled = en) } })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerMaskBrushPanel(
    state: LayerPhotoEditorUiState,
    viewModel: LayerPhotoEditorViewModel
) {
    val sel = state.selectedLayer
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.layer_mask_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (sel == null) {
                Text(stringResource(R.string.layer_mask_select_hint), style = MaterialTheme.typography.bodySmall)
                return@Column
            }
            if (state.isRefiningMaskAi) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = state.maskBrushReveal, onClick = { viewModel.setMaskBrushReveal(true) }, label = { Text(stringResource(R.string.layer_mask_reveal)) }, modifier = Modifier.heightIn(min = 48.dp))
                FilterChip(selected = !state.maskBrushReveal, onClick = { viewModel.setMaskBrushReveal(false) }, label = { Text(stringResource(R.string.layer_mask_conceal)) }, modifier = Modifier.heightIn(min = 48.dp))
                AssistChip(
                    onClick = { viewModel.updateMaskFeatherExpand(sel.id, inverted = !(sel.layerMask?.inverted ?: false)) },
                    leadingIcon = { Icon(Icons.Default.Flip, null, Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.pstack_brush_invert)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            Text(stringResource(R.string.layer_mask_brush_size_fmt, (state.maskBrushRadiusNorm * 100f).roundToInt()), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(value = state.maskBrushRadiusNorm, onValueChange = viewModel::setMaskBrushRadius, valueRange = 0.02f..0.2f)
            val m = sel.layerMask
            Text(stringResource(R.string.layer_mask_feather_fmt, m?.featherPx ?: 0), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(value = (m?.featherPx ?: 0).toFloat(), onValueChange = { viewModel.updateMaskFeatherExpand(sel.id, featherPx = it.roundToInt()) }, valueRange = 0f..24f)
            Text(stringResource(R.string.layer_mask_expand_fmt, m?.expandContractPx ?: 0), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(value = (m?.expandContractPx ?: 0).toFloat(), onValueChange = { viewModel.updateMaskFeatherExpand(sel.id, expandPx = it.roundToInt()) }, valueRange = -16f..16f)
            Button(onClick = { viewModel.refineLayerMaskWithModnet(sel.id) }, enabled = !state.isRefiningMaskAi, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                Text(" " + stringResource(R.string.layer_mask_modnet_refine_btn))
            }
        }
    }
}
