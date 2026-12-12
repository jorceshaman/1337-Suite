package com.danielsapps.suite1337.ui.activity

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.MultiLaneTelemetry
import com.danielsapps.suite1337.core.scheduler.ResourceLane
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobRecord
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.explorer.shortTitleRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityLocalBatchJobCard(
    record: BatchJobRecord,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetryFailed: () -> Unit,
    onRemove: () -> Unit,
    onSetPriority: (JobPriority) -> Unit,
    onPauseItem: (String) -> Unit,
    onResumeItem: (String) -> Unit,
    onCancelItem: (String) -> Unit,
    onRetryItem: (String) -> Unit,
    onOpenExport: (Uri) -> Unit,
    onShare: (Uri) -> Unit,
    onInspect: ((Uri) -> Unit)?
) {
    var showItems by remember(record.id) { mutableStateOf(record.hasFailedItems && record.isMultiFileBatch) }
    var showSingleTechDetails by remember(record.id) { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    val icon = when (record.status) {
                        BatchJobStatus.SUCCEEDED -> Icons.Default.CheckCircle
                        BatchJobStatus.PARTIAL_SUCCESS -> Icons.Default.WarningAmber
                        BatchJobStatus.PAUSED -> Icons.Default.Pause
                        BatchJobStatus.FAILED, BatchJobStatus.CANCELLED -> Icons.Default.ErrorOutline
                        else -> Icons.Default.HourglassEmpty
                    }
                    val tint = when (record.status) {
                        BatchJobStatus.SUCCEEDED -> MaterialTheme.colorScheme.primary
                        BatchJobStatus.PARTIAL_SUCCESS, BatchJobStatus.PAUSED -> MaterialTheme.colorScheme.tertiary
                        BatchJobStatus.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.secondary
                    }
                    Icon(icon, contentDescription = null, tint = tint)
                    Column {
                        Text(record.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = stringResource(R.string.activity_scr_batch_meta, stringResource(record.status.labelRes), record.localizedBatchSummary()),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (record.failedCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (!record.status.isActive) {
                    IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.activity_scr_remove_record_cd)) }
                }
            }
            record.engineName?.let { engine ->
                StatusChip(
                    label = { Text(if (record.wasRemuxed) stringResource(R.string.activity_scr_engine_remux, engine) else engine) },
                    modifier = Modifier.heightIn(min = 32.dp)
                )
            }
            if (record.status.isActive) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(JobPriority.INTERACTIVE, JobPriority.HIGH, JobPriority.NORMAL, JobPriority.LOW_BACKGROUND).forEach { prio ->
                        FilterChip(
                            selected = record.priority == prio,
                            onClick = { onSetPriority(prio) },
                            label = { Text(stringResource(prio.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
            if (record.status == BatchJobStatus.RUNNING) {
                if (record.progressPercent in 1..99) LinearProgressIndicator(progress = { record.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (record.status == BatchJobStatus.QUEUED) {
                LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
            }
            if (!record.isMultiFileBatch) {
                val singleWarning = (record.items.firstOrNull()?.status as? BatchItemStatus.Succeeded)?.warningMessage
                if (!singleWarning.isNullOrBlank()) {
                    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
                            Text(singleWarning, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        }
                    }
                }
            }
            if (!record.isMultiFileBatch && record.errorMessage != null) {
                Text(record.errorMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                record.technicalDetails?.let { details ->
                    TextButton(onClick = { showSingleTechDetails = !showSingleTechDetails }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (showSingleTechDetails) R.string.activity_scr_hide_tech else R.string.activity_scr_show_tech))
                    }
                    AnimatedVisibility(visible = showSingleTechDetails) { ActivityTechnicalDetailsBox(details) }
                }
            }
            if (record.items.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { showItems = !showItems }.padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.activity_scr_files_summary, record.processedCount, record.totalCount, record.succeededCount, record.failedCount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (showItems) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(if (showItems) R.string.activity_scr_hide_files_cd else R.string.activity_scr_show_files_cd)
                    )
                }
                AnimatedVisibility(visible = showItems) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        record.items.forEachIndexed { idx, item ->
                            if (idx > 0) HorizontalDivider()
                            ActivityBatchFileItemRow(item, record.status.isActive, { onPauseItem(item.id) }, { onResumeItem(item.id) }, { onCancelItem(item.id) }, { onRetryItem(item.id) }, onOpenExport, onShare, onInspect)
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (record.status == BatchJobStatus.QUEUED || record.status == BatchJobStatus.RUNNING) {
                    OutlinedButton(onClick = onPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Pause, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_pause))
                    }
                }
                if (record.status == BatchJobStatus.PAUSED) {
                    Button(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_resume))
                    }
                }
                if (record.status.isActive) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.common_cancel))
                    }
                }
                if (!record.status.isActive && (record.hasFailedItems || record.status == BatchJobStatus.CANCELLED)) {
                    Button(onClick = onRetryFailed, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(if (record.isMultiFileBatch && record.failedCount > 0) stringResource(R.string.activity_scr_btn_retry_failed_count, record.failedCount) else stringResource(R.string.activity_scr_btn_retry))
                    }
                }
                if (record.outputUris.isNotEmpty() && !record.status.isActive) {
                    val primaryOut = record.outputUris.first()
                    Button(onClick = { onOpenExport(primaryOut) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_open_export))
                    }
                    OutlinedButton(onClick = { onShare(primaryOut) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_share))
                    }
                    if (onInspect != null) {
                        OutlinedButton(onClick = { onInspect(primaryOut) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Info, contentDescription = null)
                            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.activity_scr_btn_inspect))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchJobRecord.localizedBatchSummary(): String = if (!isMultiFileBatch) {
    when {
        (status == BatchJobStatus.RUNNING || status == BatchJobStatus.PAUSED) && progressPercent > 0 -> stringResource(R.string.activity_scr_batch_single_pct, progressPercent)
        status == BatchJobStatus.QUEUED -> stringResource(R.string.activity_vm_batch_single_waiting)
        else -> statusDetail.orEmpty()
    }
} else if (failedCount > 0) stringResource(R.string.activity_scr_batch_multi_failed, processedCount, totalCount, failedCount)
else stringResource(R.string.activity_scr_batch_multi_done, processedCount, totalCount)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResourceLanesAndRamGateCard(telemetry: MultiLaneTelemetry) {
    val orderedLanes = listOf(ResourceLane.NETWORK_TRANSFER, ResourceLane.DISK_ARCHIVE_IO, ResourceLane.REMOTE_AI, ResourceLane.HEAVY_LOCAL_COMPUTE)
    val ram = telemetry.ramGate
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.activity_scr_lanes_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (ram.availableRamMb > 0L) {
                    Text(
                        text = if (ram.reservedRamMb > 0L) stringResource(R.string.activity_scr_ram_free_reserved, ram.availableRamMb, ram.reservedRamMb) else stringResource(R.string.activity_scr_ram_free, ram.availableRamMb),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ram.isLowMemory) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                orderedLanes.forEach { lane ->
                    val shortTitle = stringResource(lane.shortTitleRes)
                    val snap = telemetry.lanes[lane]
                    val active = snap?.activeCount ?: 0
                    val maxSlots = snap?.maxSlots ?: 1
                    val waiting = snap?.waitingCount ?: 0
                    val chipText = if (waiting > 0) stringResource(R.string.activity_scr_lane_waiting, shortTitle, active, maxSlots, waiting) else stringResource(R.string.activity_scr_lane_usage, shortTitle, active, maxSlots)
                    StatusChip(label = { Text(chipText, maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.heightIn(min = 32.dp))
                }
            }
        }
    }
}

@Composable
private fun ActivityBatchFileItemRow(
    item: BatchFileItem,
    batchIsActive: Boolean,
    onPauseItem: () -> Unit,
    onResumeItem: () -> Unit,
    onCancelItem: () -> Unit,
    onRetryItem: () -> Unit,
    onOpenExport: (Uri) -> Unit,
    onShare: (Uri) -> Unit,
    onInspect: ((Uri) -> Unit)?
) {
    var showDetails by remember(item.id) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val (icon, tint, statusLabel) = when (val s = item.status) {
                BatchItemStatus.Queued -> Triple(Icons.Default.HourglassEmpty, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.activity_scr_item_queued))
                is BatchItemStatus.Running -> Triple(Icons.Default.HourglassEmpty, MaterialTheme.colorScheme.secondary, stringResource(R.string.activity_scr_item_running_pct, s.percent))
                BatchItemStatus.Paused -> Triple(Icons.Default.Pause, MaterialTheme.colorScheme.tertiary, stringResource(R.string.activity_scr_item_paused))
                BatchItemStatus.Cancelled -> Triple(Icons.Default.Cancel, MaterialTheme.colorScheme.outline, stringResource(R.string.activity_scr_item_cancelled))
                is BatchItemStatus.Succeeded -> Triple(Icons.Default.CheckCircle, MaterialTheme.colorScheme.primary, stringResource(if (s.wasRemuxed) R.string.activity_scr_item_remuxed else R.string.activity_scr_item_done))
                is BatchItemStatus.Failed -> Triple(Icons.Default.ErrorOutline, MaterialTheme.colorScheme.error, stringResource(R.string.activity_scr_item_failed))
            }
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(item.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(item.engineName?.let { stringResource(R.string.activity_scr_batch_meta, statusLabel, it) } ?: statusLabel, style = MaterialTheme.typography.labelSmall, color = tint)
            }
            when (val st = item.status) {
                BatchItemStatus.Queued, is BatchItemStatus.Running -> if (batchIsActive) {
                    IconButton(onClick = onPauseItem) { Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.activity_scr_pause_item_cd), modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = onCancelItem) { Icon(Icons.Default.Cancel, contentDescription = stringResource(R.string.activity_scr_cancel_item_cd), modifier = Modifier.size(18.dp)) }
                }
                BatchItemStatus.Paused -> {
                    IconButton(onClick = onResumeItem) { Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.activity_scr_resume_item_cd), modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = onCancelItem) { Icon(Icons.Default.Cancel, contentDescription = stringResource(R.string.activity_scr_cancel_item_cd), modifier = Modifier.size(18.dp)) }
                }
                is BatchItemStatus.Failed, BatchItemStatus.Cancelled ->
                    IconButton(onClick = onRetryItem) { Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.activity_scr_retry_item_cd), modifier = Modifier.size(18.dp)) }
                is BatchItemStatus.Succeeded -> {
                    IconButton(onClick = { onOpenExport(st.outputUri) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = stringResource(R.string.activity_scr_btn_open_export), modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = { onShare(st.outputUri) }) { Icon(Icons.Default.Share, contentDescription = stringResource(R.string.activity_scr_btn_share), modifier = Modifier.size(18.dp)) }
                    if (onInspect != null) IconButton(onClick = { onInspect(st.outputUri) }) { Icon(Icons.Default.Info, contentDescription = stringResource(R.string.activity_scr_btn_inspect), modifier = Modifier.size(18.dp)) }
                }
            }
        }
        if (item.status is BatchItemStatus.Failed) {
            Text(item.status.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 26.dp))
            if (!item.status.technicalDetails.isNullOrBlank()) {
                Text(
                    text = stringResource(if (showDetails) R.string.activity_scr_hide_tech else R.string.activity_scr_show_tech),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 26.dp).heightIn(min = 48.dp).clickable { showDetails = !showDetails }.padding(vertical = 12.dp)
                )
                AnimatedVisibility(visible = showDetails) { ActivityTechnicalDetailsBox(item.status.technicalDetails, Modifier.padding(start = 26.dp, top = 4.dp)) }
            }
        }
    }
}

@Composable
private fun ActivityTechnicalDetailsBox(details: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.small, modifier = modifier.fillMaxWidth()) {
        Text(details, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(10.dp))
    }
}
