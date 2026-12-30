package com.danielsapps.suite1337.ui.transfer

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.TransferTelemetryTracker
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDashboardState
import com.danielsapps.suite1337.core.remote.transfer.TransfersShortcutSummary
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.util.Locale

data class TransfersQueueShortcutHook(
    val summary: TransfersShortcutSummary = TransfersShortcutSummary(),
    val onOpenTransfersQueue: () -> Unit = {}
)

val LocalTransfersQueueShortcut = staticCompositionLocalOf { TransfersQueueShortcutHook() }

/**
 * Compact 1-tap banner rendered inside Explorer, AI Models, Activity Hub, Music, Podcasts,
 * and Immich screens whenever any active, partial, or queued transfer exists.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransfersQueueShortcutBanner(modifier: Modifier = Modifier) {
    val hook = LocalTransfersQueueShortcut.current
    if (!hook.summary.hasIncomplete) return
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.SwapVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        R.string.transfers_queue_banner_summary,
                        hook.summary.activeCount,
                        hook.summary.partialDelayedCount,
                        hook.summary.queuedCount
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = hook.onOpenTransfersQueue,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.transfers_queue_banner_open),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransfersSummaryDashboardCard(
    dashboard: TransfersQueueDashboardState,
    onResumeAll: () -> Unit,
    onPauseAll: () -> Unit,
    onAllowMobileDataQueued: () -> Unit,
    onClearCompleted: () -> Unit,
    onCleanAbandoned: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pctStr = String.format(Locale.US, "%.1f%%", dashboard.overallPercentTenths)
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusBadgeChip(
                    text = stringResource(
                        R.string.transfers_queue_summary_downloads,
                        TransferTelemetryTracker.formatSpeed(dashboard.summary.aggregateDownloadBps)
                    )
                )
                StatusBadgeChip(
                    text = stringResource(
                        R.string.transfers_queue_summary_uploads,
                        TransferTelemetryTracker.formatSpeed(dashboard.summary.aggregateUploadBps)
                    )
                )
                StatusBadgeChip(
                    text = stringResource(R.string.transfers_queue_summary_active_count, dashboard.summary.activeCount)
                )
                StatusBadgeChip(
                    text = stringResource(R.string.transfers_queue_summary_partial_count, dashboard.summary.partialDelayedCount)
                )
                StatusBadgeChip(
                    text = stringResource(R.string.transfers_queue_summary_queued_count, dashboard.summary.queuedCount)
                )
            }

            if (dashboard.totalExpectedBytes > 0L) {
                LinearProgressIndicator(
                    progress = { dashboard.overallProgressFraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(
                        R.string.transfers_queue_summary_progress,
                        ServiceQuotaMonitor.formatBytes(dashboard.totalTransferredBytes),
                        ServiceQuotaMonitor.formatBytes(dashboard.totalExpectedBytes),
                        pctStr
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = onResumeAll, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.transfers_queue_btn_resume_all), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onPauseAll, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.transfers_queue_btn_pause_all), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onAllowMobileDataQueued, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.transfers_queue_btn_allow_mobile_queued), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = onClearCompleted, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.transfers_queue_btn_clear_completed), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = onCleanAbandoned, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.transfers_queue_btn_clean_abandoned), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransferQueueItemCard(
    item: UnifiedTransferItem,
    nowEpochMs: Long,
    onPause: () -> Unit,
    onResumeNow: () -> Unit,
    onUseMobileData: () -> Unit,
    onEditServer: (String) -> Unit,
    onCancelAndDelete: () -> Unit,
    onRevealInFolder: (UnifiedTransferItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val pctStr = String.format(Locale.US, "%.1f%%", item.progressPercentTenths)
    val bytesPair = when {
        item.state == ResumableTransferState.COMPLETED && !item.slotPoolLabel.isNullOrBlank() ->
            item.slotPoolLabel
        item.totalBytes > 0L ->
            "${ServiceQuotaMonitor.formatBytes(item.confirmedBytes)} / ${ServiceQuotaMonitor.formatBytes(item.totalBytes)}"
        item.state == ResumableTransferState.COMPLETED ->
            stringResource(R.string.transfers_queue_completed_on_server)
        else ->
            ServiceQuotaMonitor.formatBytes(item.confirmedBytes)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (item.direction == TransferRecordDirection.DOWNLOAD) {
                        Icons.Filled.ArrowDownward
                    } else {
                        Icons.Filled.ArrowUpward
                    },
                    contentDescription = stringResource(
                        if (item.direction == TransferRecordDirection.DOWNLOAD) {
                            R.string.transfers_queue_cd_download
                        } else {
                            R.string.transfers_queue_cd_upload
                        }
                    ),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pctStr,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusBadgeChip(text = item.mechanismBadgeText, maxLines = 1)
                if (!item.routeTierLabel.isNullOrBlank()) {
                    StatusBadgeChip(text = item.routeTierLabel, maxLines = 1)
                }
                if (item.isPartialSavedOnDisk) {
                    StatusBadgeChip(text = stringResource(R.string.transfers_queue_partial_saved_badge), maxLines = 1)
                }
            }

            if (item.stageDetailText.isNotBlank() && item.state == ResumableTransferState.ACTIVE) {
                Text(
                    text = item.stageDetailText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (item.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (item.state == ResumableTransferState.ACTIVE) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = bytesPair,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.state == ResumableTransferState.ACTIVE && item.speedBytesPerSec > 0L) {
                    val eta = TransferTelemetryTracker.formatEta(item.etaSeconds)
                    val speedStr = TransferTelemetryTracker.formatSpeed(item.speedBytesPerSec)
                    Text(
                        text = if (eta.isNotBlank()) "$speedStr • $eta" else speedStr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val delayText = formatDelayReason(item)
            if (item.state != ResumableTransferState.ACTIVE &&
                item.state != ResumableTransferState.COMPLETED &&
                !delayText.isNullOrBlank()
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = delayText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        val remainingSec = if (item.nextRetryAtMs > nowEpochMs) {
                            ((item.nextRetryAtMs - nowEpochMs + 999L) / 1000L).coerceAtLeast(1L)
                        } else 0L
                        if (remainingSec > 0L) {
                            Text(
                                text = stringResource(R.string.transfers_queue_retry_countdown, remainingSec),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (item.state == ResumableTransferState.ACTIVE) {
                    OutlinedButton(onClick = onPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_pause), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else if (item.state != ResumableTransferState.COMPLETED) {
                    OutlinedButton(onClick = onResumeNow, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_resume_now), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (item.delayReason == TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED) {
                    val lanGate = rememberLocalNetworkPermissionGate(onGranted = onResumeNow)
                    OutlinedButton(
                        onClick = { lanGate.runOrRequest(onResumeNow) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.action_allow_local_network),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (item.delayReason == TransferDelayReason.WAITING_FOR_WIFI) {
                    OutlinedButton(onClick = onUseMobileData, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.SignalCellularAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_use_mobile), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (item.delayReason == TransferDelayReason.AUTH_OR_LOCKOUT_GUARD && !item.serverId.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { onEditServer(item.serverId) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_edit_server), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (item.state == ResumableTransferState.COMPLETED) {
                    OutlinedButton(
                        onClick = { onRevealInFolder(item) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_reveal), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    TextButton(
                        onClick = onCancelAndDelete,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.transfers_queue_action_cancel_delete), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun formatDelayReason(item: UnifiedTransferItem): String? {
    val reason = item.delayReason ?: return item.lastError?.takeIf { it.isNotBlank() }
    val base = when (reason) {
        TransferDelayReason.WAITING_FOR_WIFI -> stringResource(R.string.transfers_queue_delay_wifi)
        TransferDelayReason.SERVER_UNREACHABLE -> stringResource(R.string.transfers_queue_delay_unreachable)
        TransferDelayReason.CONNECTION_LOST_RETRYING -> stringResource(
            R.string.transfers_queue_delay_retrying,
            item.attemptCount.coerceAtLeast(1)
        )
        TransferDelayReason.QUEUED_BEHIND_ACTIVE_SLOTS -> stringResource(
            R.string.transfers_queue_delay_queued_slots,
            item.queuePosition.coerceAtLeast(1),
            item.slotPoolLabel ?: item.mechanism.label,
            item.activeSlotsUsed,
            item.activeSlotsMax.coerceAtLeast(1)
        )
        TransferDelayReason.TIER_2_PROXY_SIZE_CAP -> stringResource(R.string.transfers_queue_delay_tier2_cap)
        TransferDelayReason.PAUSED_BY_USER -> stringResource(R.string.transfers_queue_delay_paused)
        TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED -> stringResource(
            R.string.transfers_queue_delay_local_network_permission
        )
        TransferDelayReason.AUTH_OR_LOCKOUT_GUARD -> stringResource(R.string.transfers_queue_delay_auth)
        TransferDelayReason.LOW_LOCAL_STORAGE -> stringResource(
            R.string.transfers_queue_delay_low_local_storage,
            ServiceQuotaMonitor.formatBytes(item.availableBytes),
            ServiceQuotaMonitor.formatBytes(item.requiredBytes)
        )
        TransferDelayReason.REMOTE_QUOTA_EXCEEDED -> stringResource(R.string.transfers_queue_delay_remote_quota)
        TransferDelayReason.SERVER_RATE_LIMITED -> stringResource(R.string.transfers_queue_delay_rate_limited)
        TransferDelayReason.OS_BACKGROUND_LIMIT -> stringResource(R.string.transfers_queue_delay_os_limit)
    }
    val err = item.lastError?.takeIf { it.isNotBlank() }
    return if (item.state == ResumableTransferState.FAILED && err != null && !base.contains(err)) {
        "$base • $err"
    } else {
        base
    }
}

@Composable
internal fun mechanismFilterLabel(mechanism: TransferMechanism?): String = when (mechanism) {
    null -> stringResource(R.string.transfers_queue_filter_mech_all)
    TransferMechanism.FILE_BROWSER -> stringResource(R.string.transfers_queue_mech_file_browser)
    TransferMechanism.GALLERY_EXPORT -> stringResource(R.string.transfers_queue_mech_gallery_export)
    TransferMechanism.AI_MODEL -> stringResource(R.string.transfers_queue_mech_ai_model)
    TransferMechanism.MUSIC -> stringResource(R.string.transfers_queue_mech_music)
    TransferMechanism.AUDIOBOOKS_PODCASTS -> stringResource(R.string.transfers_queue_mech_audiobooks_podcasts)
    TransferMechanism.MEDIA_SERVER -> stringResource(R.string.transfers_queue_mech_media_server)
    TransferMechanism.BOOKS_DOCS -> stringResource(R.string.transfers_queue_mech_books_docs)
    TransferMechanism.FOLDER_SYNC -> stringResource(R.string.transfers_queue_mech_folder_sync)
    TransferMechanism.LAN_SHARE -> stringResource(R.string.transfers_queue_mech_lan_share)
}
