package com.danielsapps.suite1337.ui.camera.pro

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.burst.MultiExposureBlendMode
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.burst.VirtualNdStrength
import com.danielsapps.suite1337.core.camera.pro.ProCameraMathAndPolicies
import com.danielsapps.suite1337.core.camera.pro.ProCameraMode
import com.danielsapps.suite1337.core.camera.pro.ProManualControlTab
import com.danielsapps.suite1337.core.camera.pro.ProWhiteBalancePreset
import com.danielsapps.suite1337.ui.components.SuiteSlider
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ProCameraControlsPanel(
    state: ProCameraUiState,
    onSelectLens: (Int) -> Unit,
    onSelectMode: (ProCameraMode) -> Unit,
    onSelectControlTab: (ProManualControlTab) -> Unit,
    onIsoChange: (Boolean, Int?) -> Unit,
    onShutterChange: (Boolean, Long?) -> Unit,
    onEvChange: (Int) -> Unit,
    onWbPresetChange: (ProWhiteBalancePreset) -> Unit,
    onWbKelvinChange: (Int) -> Unit,
    onWbTintChange: (Float) -> Unit,
    onFocusChange: (Boolean, Float?) -> Unit,
    onToggleAeAfLock: () -> Unit,
    onLoadPreset: (Int) -> Unit,
    onSavePreset: (Int) -> Unit,
    onShutterOrRecordClick: () -> Unit,
    onOpenLastCapture: () -> Unit,
    onDevelopLastRaw: (() -> Unit)?,
    onSelectComputationalMode: (ProComputationalMode) -> Unit = {},
    onSelectVirtualNd: (VirtualNdStrength) -> Unit = {},
    onSelectMultiExpBlend: (MultiExposureBlendMode) -> Unit = {},
    onSelectMultiExpTarget: (Int) -> Unit = {},
    onOnionAlphaChange: (Float) -> Unit = {},
    onFinishMultiExposure: () -> Unit = {},
    onResetMultiExposure: () -> Unit = {},
    onSelectAstroFrames: (Int) -> Unit = {},
    onOpenQueue: (() -> Unit)? = null,
    onOpenAiEnhancer: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.Black.copy(alpha = 0.80f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Lens selector + C1-C3 custom presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                state.lenses.forEachIndexed { idx, lens ->
                    val selected = idx == state.selectedLensIndex
                    val label = if (lens.isFrontFacing) {
                        stringResource(R.string.pro_camera_lens_front)
                    } else {
                        lens.zoomBadge
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectLens(idx) },
                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.White.copy(alpha = 0.12f),
                            labelColor = Color.White,
                            selectedContainerColor = Color(0xFFFFD54F),
                            selectedLabelColor = Color.Black
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }

                Spacer(Modifier.width(8.dp))

                listOf(1, 2, 3).forEach { slot ->
                    val hasSaved = state.presets.containsKey(slot)
                    val labelRes = when (slot) {
                        1 -> R.string.pro_camera_preset_c1
                        2 -> R.string.pro_camera_preset_c2
                        else -> R.string.pro_camera_preset_c3
                    }
                    val bg = when {
                        state.activePresetSlot == slot -> Color(0xFF00E676)
                        hasSaved -> Color.White.copy(alpha = 0.24f)
                        else -> Color.White.copy(alpha = 0.08f)
                    }
                    val fg = if (state.activePresetSlot == slot) Color.Black else Color.White
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(bg)
                            .combinedClickable(
                                onClick = { if (hasSaved) onLoadPreset(slot) else onSavePreset(slot) },
                                onLongClick = { onSavePreset(slot) }
                            )
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = fg
                        )
                    }
                }
            }

            // Manual dial tabs + AE/AF Lock toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProManualControlTab.entries.forEach { tab ->
                    val active = state.activeControlTab == tab
                    val readout = when (tab) {
                        ProManualControlTab.ISO -> if (state.isoAuto) "ISO A" else "ISO ${state.isoValue}"
                        ProManualControlTab.SHUTTER -> if (state.shutterAuto) "S A" else ProCameraMathAndPolicies.formatShutterSpeed(state.shutterNs)
                        ProManualControlTab.EV -> String.format(Locale.US, "EV %+.1f", state.evStepIndex * (state.activeLens?.evStepRatio ?: 0.33f))
                        ProManualControlTab.WB -> if (state.wbPreset == ProWhiteBalancePreset.AUTO) "WB A" else "${state.wbKelvin}K"
                        ProManualControlTab.FOCUS -> if (state.focusAuto) "AF" else "MF"
                    }
                    FilterChip(
                        selected = active,
                        onClick = { onSelectControlTab(tab) },
                        label = { Text(readout, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.White.copy(alpha = 0.10f),
                            labelColor = Color.White,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                FilterChip(
                    selected = state.aeAfLocked,
                    onClick = onToggleAeAfLock,
                    leadingIcon = {
                        Icon(
                            imageVector = if (state.aeAfLocked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(if (state.aeAfLocked) R.string.pro_camera_ae_af_unlock else R.string.pro_camera_ae_af_lock),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.White.copy(alpha = 0.10f),
                        labelColor = Color.White,
                        selectedContainerColor = Color(0xFFFFD54F),
                        selectedLabelColor = Color.Black
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            // Active manual slider deck
            ManualControlSliderSection(
                state = state,
                onIsoChange = onIsoChange,
                onShutterChange = onShutterChange,
                onEvChange = onEvChange,
                onWbPresetChange = onWbPresetChange,
                onWbKelvinChange = onWbKelvinChange,
                onWbTintChange = onWbTintChange,
                onFocusChange = onFocusChange
            )

            // Computational mode strip + contextual controls (Photo mode only)
            if (state.mode == ProCameraMode.PHOTO) {
                ProComputationalModeBar(
                    state = state,
                    onSelectMode = onSelectComputationalMode,
                    onSelectNdStrength = onSelectVirtualNd,
                    onSelectMultiExpBlend = onSelectMultiExpBlend,
                    onSelectMultiExpTarget = onSelectMultiExpTarget,
                    onOnionAlphaChange = onOnionAlphaChange,
                    onFinishMultiExposure = onFinishMultiExposure,
                    onResetMultiExposure = onResetMultiExposure,
                    onSelectAstroFrames = onSelectAstroFrames,
                    onOpenQueue = onOpenQueue
                )
            }

            // Mode switch row (Photo / Pro Video)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalArrangement = Arrangement.Center
            ) {
                ProCameraMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { if (!state.isRecording) onSelectMode(mode) },
                        label = {
                            Text(
                                text = stringResource(mode.labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.Transparent,
                            labelColor = Color.White.copy(alpha = 0.78f),
                            selectedContainerColor = Color.White.copy(alpha = 0.22f),
                            selectedLabelColor = Color.White
                        ),
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .heightIn(min = 48.dp)
                    )
                }
            }

            // Bottom shutter dock: Thumbnail Well + 1-tap Develop RAW | Shutter/Record
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val last = state.lastCapture
                    IconButton(
                        onClick = onOpenLastCapture,
                        enabled = last != null,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                    ) {
                        Icon(
                            imageVector = if (last?.isDng == true) Icons.Rounded.RawOn else Icons.Rounded.PhotoLibrary,
                            contentDescription = stringResource(R.string.pro_camera_open_capture),
                            tint = Color.White
                        )
                    }
                    if (last?.isDng == true && onDevelopLastRaw != null) {
                        FilledTonalButton(
                            onClick = onDevelopLastRaw,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color(0xFFFFD54F),
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pro_camera_develop_raw),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else if (last != null && onOpenAiEnhancer != null) {
                        FilledTonalButton(
                            onClick = onOpenAiEnhancer,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color(0xFF29B6F6),
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pro_camera_ai_enhance_btn),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Primary Shutter / Record button
                val shutterCd = stringResource(
                    when {
                        state.mode == ProCameraMode.VIDEO && state.isRecording -> R.string.pro_camera_record_stop_cd
                        state.mode == ProCameraMode.VIDEO -> R.string.pro_camera_record_start_cd
                        else -> R.string.pro_camera_shutter_cd
                    }
                )
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .border(3.dp, Color.White, CircleShape)
                        .padding(6.dp)
                        .semantics { contentDescription = shutterCd },
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onShutterOrRecordClick,
                        enabled = !state.isCapturing && state.burstCaptureProgress == null,
                        shape = if (state.isRecording) RoundedCornerShape(10.dp) else CircleShape,
                        color = if (state.mode == ProCameraMode.VIDEO) Color(0xFFE53935) else Color.White,
                        modifier = Modifier.size(if (state.isRecording) 34.dp else 56.dp)
                    ) {
                        val bProg = state.burstCaptureProgress
                        if (state.isRecording) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, tint = Color.White)
                            }
                        } else if (bProg != null) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "${bProg.first}/${bProg.second}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.Black,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Balanced right spacer slot showing quick hint for C1-C3 long-press
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Text(
                        text = stringResource(R.string.pro_camera_preset_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.65f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualControlSliderSection(
    state: ProCameraUiState,
    onIsoChange: (Boolean, Int?) -> Unit,
    onShutterChange: (Boolean, Long?) -> Unit,
    onEvChange: (Int) -> Unit,
    onWbPresetChange: (ProWhiteBalancePreset) -> Unit,
    onWbKelvinChange: (Int) -> Unit,
    onWbTintChange: (Float) -> Unit,
    onFocusChange: (Boolean, Float?) -> Unit
) {
    val lens = state.activeLens ?: return
    when (state.activeControlTab) {
        ProManualControlTab.ISO -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AutoManualChip(auto = state.isoAuto) { onIsoChange(!state.isoAuto, state.isoValue) }
                SuiteSlider(
                    value = state.isoValue.toFloat(),
                    onValueChange = { onIsoChange(false, it.roundToInt()) },
                    valueRange = lens.isoRange.first.toFloat()..lens.isoRange.last.toFloat(),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        ProManualControlTab.SHUTTER -> {
            val stops = remember(lens.cameraId) {
                ProCameraMathAndPolicies.clampedShutterStops(lens.exposureTimeNsRange)
            }
            val currentIdx = stops.indexOfFirst { it >= state.shutterNs }.takeIf { it >= 0 } ?: (stops.lastIndex / 2)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AutoManualChip(auto = state.shutterAuto) { onShutterChange(!state.shutterAuto, stops[currentIdx]) }
                SuiteSlider(
                    value = currentIdx.toFloat(),
                    onValueChange = { idx ->
                        val stop = stops[idx.roundToInt().coerceIn(0, stops.lastIndex)]
                        onShutterChange(false, stop)
                    },
                    valueRange = 0f..stops.lastIndex.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        ProManualControlTab.EV -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = String.format(Locale.US, "%+.1f EV", state.evStepIndex * lens.evStepRatio),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White
                )
                SuiteSlider(
                    value = state.evStepIndex.toFloat(),
                    onValueChange = { onEvChange(it.roundToInt()) },
                    valueRange = lens.evCompensationRange.first.toFloat()..lens.evCompensationRange.last.toFloat(),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        ProManualControlTab.WB -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProWhiteBalancePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.wbPreset == preset,
                            onClick = { onWbPresetChange(preset) },
                            label = { Text(stringResource(preset.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color.White.copy(alpha = 0.10f),
                                labelColor = Color.White,
                                selectedContainerColor = Color(0xFFFFD54F),
                                selectedLabelColor = Color.Black
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.pro_camera_wb_kelvin_label, state.wbKelvin),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                    SuiteSlider(
                        value = state.wbKelvin.toFloat(),
                        onValueChange = { onWbKelvinChange(it.roundToInt()) },
                        valueRange = ProCameraMathAndPolicies.MIN_KELVIN.toFloat()..ProCameraMathAndPolicies.MAX_KELVIN.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val tintStr = String.format(Locale.US, "%+.0f", state.wbTint)
                    Text(
                        text = stringResource(R.string.pro_camera_wb_tint_label, tintStr),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                    SuiteSlider(
                        value = state.wbTint,
                        onValueChange = onWbTintChange,
                        valueRange = ProCameraMathAndPolicies.MIN_TINT..ProCameraMathAndPolicies.MAX_TINT,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        ProManualControlTab.FOCUS -> {
            val maxD = lens.minFocusDistanceDiopters.takeIf { it > 0f } ?: 10f
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AutoManualChip(auto = state.focusAuto) { onFocusChange(!state.focusAuto, state.focusDistanceDiopters) }
                SuiteSlider(
                    value = state.focusDistanceDiopters,
                    onValueChange = { onFocusChange(false, it) },
                    valueRange = 0f..maxD,
                    enabled = lens.supportsManualFocus,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (state.focusDistanceDiopters <= 0.05f) {
                        stringResource(R.string.pro_camera_focus_infinity)
                    } else {
                        stringResource(R.string.pro_camera_focus_meters, 1f / state.focusDistanceDiopters)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun AutoManualChip(
    auto: Boolean,
    onToggle: () -> Unit
) {
    FilterChip(
        selected = !auto,
        onClick = onToggle,
        label = {
            Text(
                text = stringResource(if (auto) R.string.pro_camera_auto else R.string.pro_camera_manual),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.White.copy(alpha = 0.14f),
            labelColor = Color.White,
            selectedContainerColor = Color(0xFFFFD54F),
            selectedLabelColor = Color.Black
        ),
        modifier = Modifier.heightIn(min = 48.dp)
    )
}
