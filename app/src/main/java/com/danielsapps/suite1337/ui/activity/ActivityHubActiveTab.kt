package com.danielsapps.suite1337.ui.activity

import android.net.Uri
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.explorer.ExplorerTransferProgress
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.LiveTransferTelemetry
import com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.settings.displayNameRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActiveAndQueuedTab(
    state: ActivityHubUiState,
    onPauseLocal: (String) -> Unit,
    onResumeLocal: (String) -> Unit,
    onCancelLocal: (String) -> Unit,
    onRetryLocal: (String) -> Unit,
    onRemoveLocal: (String) -> Unit,
    onSetPriorityLocal: (String, JobPriority) -> Unit,
    onPauseBatchItem: (String, String) -> Unit,
    onResumeBatchItem: (String, String) -> Unit,
    onCancelBatchItem: (String, String) -> Unit,
    onRetryBatchItem: (String, String) -> Unit,
    onPauseTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onRetryTransfer: (String) -> Unit,
    onGrantCellularOverride: (String) -> Unit,
    onRemoveTransfer: (String) -> Unit,
    onRetryService: (RemoteServiceId) -> Unit,
    onRetryAllUnreachable: () -> Unit,
    onRecheckLocalIp: (RemoteServiceId) -> Unit,
    onCancelExplorer: () -> Unit,
    onCancelLiveSession: (String) -> Unit,
    onCancelModelDownload: (String) -> Unit,
    onCellularOverrideModel: (String) -> Unit,
    onCancelFolderSync: (String) -> Unit,
    onCellularOverrideFolderSync: (String) -> Unit,
    onOpenExport: (Uri) -> Unit,
    onShare: (Uri) -> Unit,
    onInspect: ((Uri) -> Unit)?,
    onClearCompleted: () -> Unit,
    onClearQueued: () -> Unit
) {
    val unreachableCount = state.serviceQuotas.count { it.connectionState == TwoTierConnectionState.UNREACHABLE }
    val hasClearableCompleted = state.localJobs.any { !it.status.isActive } ||
        state.remoteTransfers.any { !it.statusEnum.isActiveOrPending }
    val hasClearableQueued = state.localJobs.any { it.status == BatchJobStatus.QUEUED }
    val activeGallerySessions = state.liveTransfersById.values.filter { it.sessionId.startsWith("gallery:") }
    val hasAnyItems = state.activeExplorerTransfer != null ||
        activeGallerySessions.isNotEmpty() ||
        state.modelDownloads.isNotEmpty() ||
        state.autoTagWorks.isNotEmpty() ||
        state.folderSyncWorks.isNotEmpty() ||
        state.remoteTransfers.isNotEmpty() ||
        state.localJobs.isNotEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (hasAnyItems || state.laneTelemetry.totalActiveCount > 0 || state.laneTelemetry.ramGate.waitingCount > 0) {
            item(key = "resource_lanes_ram_gate") {
                ResourceLanesAndRamGateCard(telemetry = state.laneTelemetry)
            }
        }
        if (hasClearableCompleted || hasClearableQueued) {
            item(key = "queue_clear_actions") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (hasClearableCompleted) {
                        OutlinedButton(onClick = onClearCompleted, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.activity_scr_btn_clear_completed))
                        }
                    }
                    if (hasClearableQueued) {
                        OutlinedButton(onClick = onClearQueued, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.activity_scr_btn_clear_queued))
                        }
                    }
                }
            }
        }
        if (unreachableCount > 0 && state.remoteTransfers.any { it.statusEnum == RemoteTransferStatus.WAITING_FOR_SERVER }) {
            item(key = "unreachable_banner") {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.activity_scr_unreachable_banner, unreachableCount, unreachableCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        OutlinedButton(onClick = onRetryAllUnreachable, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.common_retry_now))
                        }
                    }
                }
            }
        }
        if (!hasAnyItems) {
            item(key = "empty_active") {
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.activity_scr_idle_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.activity_scr_idle_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        state.activeExplorerTransfer?.let { explorerProg ->
            item(key = "explorer_${explorerProg.transferId}") { ExplorerTransferCard(explorerProg, onCancelExplorer) }
        }
        items(activeGallerySessions, key = { "live_${it.sessionId}" }) { live ->
            LiveTransferTelemetryCard(live) { onCancelLiveSession(live.sessionId) }
        }
        items(state.modelDownloads, key = { "onnx_${it.modelId}" }) { download ->
            OnnxDownloadCard(download, { onCancelModelDownload(download.modelId) }, { onCellularOverrideModel(download.modelId) })
        }
        items(state.autoTagWorks, key = { "autotag_${it.workId}" }) { tagWork -> AutoTagActiveCard(tagWork) }
        items(state.folderSyncWorks, key = { "fsync_${it.workId}" }) { syncWork ->
            FolderSyncActiveCard(syncWork, { onCancelFolderSync(syncWork.profileId) }, { onCellularOverrideFolderSync(syncWork.profileId) })
        }
        items(state.remoteTransfers, key = { "xfer_${it.id}" }) { transfer ->
            RemoteTransferCard(
                task = transfer,
                liveBytesOverride = state.remoteLiveBytesById[transfer.id],
                liveTelemetry = state.liveTransfersById["remote:${transfer.id}"],
                onPause = { onPauseTransfer(transfer.id) },
                onResume = { onResumeTransfer(transfer.id) },
                onCancel = { onCancelTransfer(transfer.id) },
                onRetry = { onRetryTransfer(transfer.id) },
                onGrantCellularOverride = { onGrantCellularOverride(transfer.id) },
                onRetryServerNow = { RemoteServiceId.fromId(transfer.serviceId)?.let(onRetryService) },
                onRecheckLocalIp = { RemoteServiceId.fromId(transfer.serviceId)?.let(onRecheckLocalIp) },
                onRemove = { onRemoveTransfer(transfer.id) }
            )
        }
        items(state.localJobs, key = { "local_${it.id}" }) { record ->
            ActivityLocalBatchJobCard(
                record = record,
                onPause = { onPauseLocal(record.id) },
                onResume = { onResumeLocal(record.id) },
                onCancel = { onCancelLocal(record.id) },
                onRetryFailed = { onRetryLocal(record.id) },
                onRemove = { onRemoveLocal(record.id) },
                onSetPriority = { priority -> onSetPriorityLocal(record.id, priority) },
                onPauseItem = { itemId -> onPauseBatchItem(record.id, itemId) },
                onResumeItem = { itemId -> onResumeBatchItem(record.id, itemId) },
                onCancelItem = { itemId -> onCancelBatchItem(record.id, itemId) },
                onRetryItem = { itemId -> onRetryBatchItem(record.id, itemId) },
                onOpenExport = onOpenExport,
                onShare = onShare,
                onInspect = onInspect
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExplorerTransferCard(progress: ExplorerTransferProgress, onCancel: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (progress.isMove) stringResource(R.string.activity_scr_explorer_move, progress.completedItems + 1, progress.totalItems)
                else stringResource(R.string.activity_scr_explorer_copy, progress.completedItems + 1, progress.totalItems),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(progress.currentItemName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val totalB = maxOf(progress.batchBytesTotal, progress.currentBytesTotal)
            val copiedB = maxOf(progress.batchBytesCopied, progress.currentBytesCopied)
            val metaText = buildList {
                add("${progress.progressPercent}%")
                if (totalB > 0L) add(stringResource(R.string.xfer_notif_bytes_pair, ServiceQuotaMonitor.formatBytes(copiedB), ServiceQuotaMonitor.formatBytes(totalB)))
                if (progress.formattedSpeed.isNotEmpty()) add(progress.formattedSpeed)
                if (progress.formattedEta.isNotEmpty()) add(progress.formattedEta)
            }.joinToString(" • ")
            Text(metaText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val byteFrac = when {
                progress.progressPermille > 0 -> (progress.progressPermille / 1000f).coerceIn(0f, 1f)
                totalB > 0L -> (copiedB.toFloat() / totalB.toFloat()).coerceIn(0f, 1f)
                else -> progress.itemFraction
            }
            LinearProgressIndicator(progress = { byteFrac }, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Cancel, contentDescription = null)
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveTransferTelemetryCard(telemetry: LiveTransferTelemetry, onCancel: () -> Unit) {
    val titleRes = when (telemetry.kind) {
        TransferOperationKind.COPY -> R.string.xfer_notif_title_copy
        TransferOperationKind.MOVE -> R.string.xfer_notif_title_move
        TransferOperationKind.UPLOAD -> R.string.xfer_notif_title_upload
        TransferOperationKind.DOWNLOAD -> R.string.xfer_notif_title_download
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(titleRes, telemetry.progressPercent), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (telemetry.totalItems > 1) stringResource(R.string.xfer_notif_item_batch, telemetry.currentItemIndex, telemetry.totalItems, telemetry.currentFileName)
                else telemetry.currentFileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val meta = buildList {
                if (telemetry.totalBytes > 0L) add(stringResource(R.string.xfer_notif_bytes_pair, ServiceQuotaMonitor.formatBytes(telemetry.bytesTransferred), ServiceQuotaMonitor.formatBytes(telemetry.totalBytes)))
                if (telemetry.formattedSpeed.isNotEmpty()) add(telemetry.formattedSpeed)
                if (telemetry.formattedEta.isNotEmpty()) add(telemetry.formattedEta)
            }.joinToString(" • ")
            if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (telemetry.isIndeterminate) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { (telemetry.progressPermille / 1000f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Cancel, contentDescription = null)
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnnxDownloadCard(status: ModelDownloadStatus, onCancel: () -> Unit, onOverrideCellular: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.activity_scr_onnx_title, status.modelId), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = status.detail.ifBlank { stringResource(if (status.waitingForWifi) R.string.activity_scr_onnx_waiting_wifi else R.string.activity_scr_onnx_downloading) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (status.waitingForWifi || status.progressPercent in 1..99) {
                LinearProgressIndicator(progress = { (status.progressPercent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Cancel, contentDescription = null)
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.common_cancel))
                }
                if (status.waitingForWifi) {
                    Button(onClick = onOverrideCellular, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.SignalCellularAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_use_mobile_data))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AutoTagActiveCard(work: ActiveAutoTagWorkSummary) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(work.bucketName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(work.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (work.total > 0) LinearProgressIndicator(progress = { (work.processed.toFloat() / work.total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FolderSyncActiveCard(work: ActiveFolderSyncWorkSummary, onCancel: () -> Unit, onOverrideCellular: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.SyncAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.activity_scr_sync_title, work.profileName), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(work.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (work.totalItems > 0 || work.totalBytes > 0L) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (work.totalItems > 0) StatusChip(label = { Text(stringResource(R.string.activity_scr_sync_files_ratio, work.completedItems, work.totalItems)) }, modifier = Modifier.heightIn(min = 32.dp))
                    if (work.totalBytes > 0L) StatusChip(label = { Text(stringResource(R.string.activity_scr_sync_bytes_ratio, ServiceQuotaMonitor.formatBytes(work.bytesTransferred), ServiceQuotaMonitor.formatBytes(work.totalBytes))) }, modifier = Modifier.heightIn(min = 32.dp))
                }
            }
            val frac = when {
                work.totalBytes > 0L -> (work.bytesTransferred.toFloat() / work.totalBytes.toFloat()).coerceIn(0f, 1f)
                work.totalItems > 0 -> (work.completedItems.toFloat() / work.totalItems.toFloat()).coerceIn(0f, 1f)
                else -> -1f
            }
            if (frac >= 0f && !work.waitingForWifi) LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
            else if (!work.waitingForWifi) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Cancel, contentDescription = null)
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.activity_scr_btn_stop_checkpoint))
                }
                if (work.waitingForWifi) {
                    Button(onClick = onOverrideCellular, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.SignalCellularAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_use_mobile_data))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteTransferCard(
    task: RemoteTransferEntity,
    liveBytesOverride: Long? = null,
    liveTelemetry: LiveTransferTelemetry? = null,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onGrantCellularOverride: () -> Unit,
    onRetryServerNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    onRemove: () -> Unit
) {
    val statusEnum = task.statusEnum
    val serviceName = RemoteServiceId.fromId(task.serviceId)?.let { stringResource(it.displayNameRes) } ?: task.serviceId
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (icon, tint) = when (statusEnum) {
                        RemoteTransferStatus.SUCCEEDED -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.primary
                        RemoteTransferStatus.FAILED, RemoteTransferStatus.CANCELLED -> Icons.Default.ErrorOutline to MaterialTheme.colorScheme.error
                        RemoteTransferStatus.PAUSED -> Icons.Default.Pause to MaterialTheme.colorScheme.tertiary
                        else -> Icons.Rounded.CloudUpload to MaterialTheme.colorScheme.secondary
                    }
                    Icon(icon, contentDescription = null, tint = tint)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = stringResource(R.string.activity_scr_transfer_meta, serviceName, stringResource(task.directionEnum.labelRes), stringResource(statusEnum.labelRes)),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusEnum == RemoteTransferStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (!statusEnum.isActiveOrPending) {
                    IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.activity_scr_remove_transfer_cd)) }
                }
            }
            val displayedBytes = maxOf(task.bytesTransferred, liveBytesOverride ?: 0L)
            val displayedPercent = if (task.totalBytes > 0L) ((displayedBytes * 100L) / task.totalBytes).toInt().coerceIn(0, 100) else task.progressPercent
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                task.activeTierLabel?.let { tier -> StatusChip(label = { Text(tier) }, modifier = Modifier.heightIn(min = 32.dp)) }
                if (task.totalBytes > 0L) {
                    StatusChip(
                        label = { Text(stringResource(R.string.activity_scr_sync_bytes_ratio, ServiceQuotaMonitor.formatBytes(displayedBytes), ServiceQuotaMonitor.formatBytes(task.totalBytes))) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                if (liveTelemetry != null && statusEnum == RemoteTransferStatus.RUNNING) {
                    val speedEta = buildList {
                        add("${liveTelemetry.progressPercent}%")
                        if (liveTelemetry.formattedSpeed.isNotEmpty()) add(liveTelemetry.formattedSpeed)
                        if (liveTelemetry.formattedEta.isNotEmpty()) add(liveTelemetry.formattedEta)
                    }.joinToString(" • ")
                    StatusChip(label = { Text(speedEta) }, modifier = Modifier.heightIn(min = 32.dp))
                }
            }
            if (statusEnum == RemoteTransferStatus.RUNNING) {
                val livePermille = liveTelemetry?.progressPermille ?: (displayedPercent * 10)
                if (livePermille in 1..999) LinearProgressIndicator(progress = { livePermille / 1000f }, modifier = Modifier.fillMaxWidth())
                else if (displayedPercent in 1..99) LinearProgressIndicator(progress = { displayedPercent / 100f }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (statusEnum == RemoteTransferStatus.QUEUED) {
                LinearProgressIndicator(progress = { (displayedPercent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
            task.statusDetail?.let { detail -> Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            task.errorMessage?.let { err -> Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (statusEnum == RemoteTransferStatus.QUEUED || statusEnum == RemoteTransferStatus.RUNNING) {
                    OutlinedButton(onClick = onPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Pause, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_pause))
                    }
                }
                if (statusEnum == RemoteTransferStatus.PAUSED) {
                    Button(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_resume))
                    }
                }
                if (statusEnum == RemoteTransferStatus.WAITING_FOR_WIFI && !task.allowCellularOverride) {
                    Button(onClick = onGrantCellularOverride, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.SignalCellularAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_use_mobile_data))
                    }
                }
                if (statusEnum == RemoteTransferStatus.WAITING_FOR_SERVER) {
                    Button(onClick = onRetryServerNow, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_retry_now))
                    }
                }
                if (statusEnum == RemoteTransferStatus.DEFERRED_FOR_TIER_1) {
                    OutlinedButton(onClick = onRecheckLocalIp, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Lan, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.servers_recheck_local_ip))
                    }
                }
                if (statusEnum.isActiveOrPending) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_cancel))
                    }
                }
                if (statusEnum == RemoteTransferStatus.FAILED || statusEnum == RemoteTransferStatus.CANCELLED) {
                    Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_retry))
                    }
                }
            }
        }
    }
}
