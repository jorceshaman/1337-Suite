package com.danielsapps.suite1337.ui.remote.dlna

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.cast.CastGmsAvailability
import com.danielsapps.suite1337.core.cast.CastTargetProtocol
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.dlna.DlnaSoapCodec
import com.danielsapps.suite1337.core.remote.dlna.DlnaTransportState
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * Unified Chromecast (`androidx.media3:media3-cast`, lazily checked via `GoogleApiAvailability`)
 * + pure-Kotlin DLNA/UPnP `AVTransport` + System Audio Output Switcher sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DlnaCastSheet(
    controller: DlnaCastSessionController,
    mediaSpecProvider: () -> DlnaCastMediaSpec?,
    onDismiss: () -> Unit,
    onCastStartedPauseLocal: () -> Unit = {},
    unifiedController: UnifiedCastSessionController? = controller.unifiedCastControllerProvider?.invoke()
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current

    if (unifiedController != null) {
        val state by unifiedController.state.collectAsState()
        val lanGate = rememberLocalNetworkPermissionGate { unifiedController.startDiscovery() }

        DisposableEffect(unifiedController) {
            if (LocalNetworkPermissionCoordinator.isGranted(context)) {
                unifiedController.startDiscovery()
            } else {
                lanGate.runOrRequest { unifiedController.startDiscovery() }
            }
            onDispose { unifiedController.stopDiscovery() }
        }

        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (state.isCasting) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.cast_unified_sheet_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.cast_unified_sheet_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { lanGate.runOrRequest { unifiedController.startDiscovery() } },
                        enabled = !state.isScanning,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(text = stringResource(R.string.dlna_rescan_btn))
                    }
                }

                if (state.gmsAvailability == CastGmsAvailability.GMS_MISSING_OR_DISABLED) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.cast_gms_absent_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                state.errorMessage?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err.asString(),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (state.isConnecting) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(
                                R.string.dlna_connecting_to,
                                state.activeTarget?.displayName ?: state.activeMediaTitle
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                state.activeTarget?.let { active ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.dlna_casting_to, active.displayName),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusBadgeChip(
                                    text = stringResource(
                                        if (active.protocol == CastTargetProtocol.CHROMECAST) {
                                            R.string.cast_protocol_chromecast
                                        } else R.string.cast_protocol_dlna
                                    ),
                                    maxLines = 1
                                )
                            }
                            if (state.activeMediaTitle.isNotBlank()) {
                                Text(
                                    text = state.activeMediaTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (state.durationMs > 0L) {
                                var isDragging by remember { mutableStateOf(false) }
                                var dragPos by remember { mutableFloatStateOf(state.positionMs.toFloat()) }
                                val shownPos = if (isDragging) dragPos else state.positionMs.toFloat().coerceIn(0f, state.durationMs.toFloat())
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    SuiteSlider(
                                        value = shownPos,
                                        onValueChange = { isDragging = true; dragPos = it },
                                        valueRange = 0f..state.durationMs.toFloat().coerceAtLeast(1f),
                                        onValueChangeFinished = {
                                            isDragging = false
                                            unifiedController.seekTo(dragPos.toLong())
                                        }
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(DlnaSoapCodec.formatDlnaTime(shownPos.toLong()), style = MaterialTheme.typography.labelSmall)
                                        Text(DlnaSoapCodec.formatDlnaTime(state.durationMs), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                            ) {
                                IconButton(onClick = { unifiedController.seekBy(-10_000L) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.dlna_btn_back_10s_cd))
                                }
                                val playing = state.transportState == DlnaTransportState.PLAYING
                                IconButton(onClick = { unifiedController.togglePlayPause() }, modifier = Modifier.size(48.dp)) {
                                    Icon(
                                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(if (playing) R.string.dlna_btn_pause_cd else R.string.dlna_btn_play_cd)
                                    )
                                }
                                IconButton(onClick = { unifiedController.seekBy(10_000L) }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.dlna_btn_fwd_10s_cd))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.dlna_volume_label, state.volumePercent), style = MaterialTheme.typography.labelSmall)
                                    SuiteSlider(
                                        value = state.volumePercent.toFloat(),
                                        onValueChange = { unifiedController.setVolume(it.toInt()) },
                                        valueRange = 0f..100f
                                    )
                                }
                            }
                            Button(
                                onClick = { unifiedController.stopCasting() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(text = stringResource(R.string.dlna_btn_stop_cast))
                            }
                        }
                    }
                    HorizontalDivider()
                }

                if (mediaSpecProvider()?.isVideo == true) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.cast_subtitles_vtt_label),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        SuiteSwitch(
                            checked = state.includeSubtitles,
                            onCheckedChange = { unifiedController.setIncludeSubtitles(it) }
                        )
                    }
                }

                OutlinedButton(
                    onClick = { UnifiedCastSessionController.openSystemAudioOutputSwitcher(context) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.SpeakerGroup, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.cast_system_output_switcher_btn),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (state.isScanning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.dlna_scanning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (!state.hasLocalLanIp) {
                    Text(
                        text = stringResource(R.string.dlna_no_wifi),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (state.targets.isEmpty() && !state.isScanning) {
                    Text(
                        text = stringResource(R.string.cast_no_targets_found),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.targets.forEach { target ->
                        val isSelected = state.activeTarget?.id == target.id
                        Surface(
                            tonalElevation = if (isSelected) 4.dp else 1.dp,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable(enabled = !state.isConnecting) {
                                    val spec = mediaSpecProvider()
                                    if (spec != null) {
                                        unifiedController.castMedia(
                                            spec = spec,
                                            target = target,
                                            onCastStarted = onCastStartedPauseLocal
                                        )
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = when {
                                        target.isAudioOnlyHint -> Icons.Rounded.Speaker
                                        target.protocol == CastTargetProtocol.CHROMECAST -> Icons.Rounded.Cast
                                        else -> Icons.Rounded.Tv
                                    },
                                    contentDescription = null,
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = target.displayName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        StatusBadgeChip(
                                            text = stringResource(
                                                if (target.protocol == CastTargetProtocol.CHROMECAST) {
                                                    R.string.cast_protocol_chromecast
                                                } else R.string.cast_protocol_dlna
                                            ),
                                            maxLines = 1
                                        )
                                        if (target.subtitle.isNotBlank()) {
                                            Text(
                                                text = target.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (isSelected) {
                                    Icon(Icons.Rounded.CastConnected, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                } else {
                                    Text(
                                        text = stringResource(R.string.dlna_btn_cast_here),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
        return
    }

    // Legacy direct-DLNA fallback when invoked without UnifiedCastSessionController (unit tests / standalone previews).
    val dlnaState by controller.state.collectAsState()
    val lanPermissionGate = rememberLocalNetworkPermissionGate { controller.startDiscovery() }
    DisposableEffect(controller) {
        if (LocalNetworkPermissionCoordinator.isGranted(context)) controller.startDiscovery()
        else lanPermissionGate.runOrRequest { controller.startDiscovery() }
        onDispose { controller.stopDiscovery() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.dlna_sheet_title), style = MaterialTheme.typography.titleMedium)
            dlnaState.devices.forEach { device ->
                OutlinedButton(
                    onClick = {
                        mediaSpecProvider()?.let { spec ->
                            controller.castMedia(spec, device, onCastStartedPauseLocal)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(device.friendlyName)
                }
            }
        }
    }
}
