package com.danielsapps.suite1337.ui.explorer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.danielsapps.suite1337.core.explorer.ExplorerTransferErrorStripState
import com.danielsapps.suite1337.core.explorer.ExplorerTransferProgress
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.TransferStage

/**
 * Slim live pre-move / pre-transfer progress strip shown directly beneath
 * `RootExplorerStorageStatusStrip`, plus an optional expandable redacted error strip.
 */
@Composable
internal fun ExplorerTransferProgressStrip(
    transfer: ExplorerTransferProgress,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = transfer.stageDetailText.ifBlank {
        stringResource(
            if (transfer.isMove) R.string.explorer_scr_tx_moving else R.string.explorer_scr_tx_copying,
            transfer.completedItems + 1,
            transfer.totalItems.coerceAtLeast(1),
            transfer.currentItemName
        )
    }
    val effTotal = maxOf(transfer.batchBytesTotal, transfer.currentBytesTotal)
    val effCopied = maxOf(transfer.batchBytesCopied, transfer.currentBytesCopied)
    val showByteMeta = !transfer.isIndeterminate &&
        transfer.stage != TransferStage.PREPARING &&
        transfer.stage != TransferStage.CONNECTING_SHARE &&
        transfer.stage != TransferStage.SCANNING_SUBFOLDERS &&
        transfer.stage != TransferStage.MOVING_ON_SERVER &&
        transfer.stage != TransferStage.FINALIZING_REFRESH &&
        effTotal > 0L

    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel), maxLines = 1)
                }
            }
            if (showByteMeta) {
                val pct = if (transfer.progressPercent > 0 || transfer.progressPermille > 0) {
                    transfer.progressPercent
                } else {
                    ((effCopied.toDouble() / effTotal.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                }
                val meta = buildList {
                    add("$pct%")
                    add("${ServiceQuotaMonitor.formatBytes(effCopied)} / ${ServiceQuotaMonitor.formatBytes(effTotal)}")
                    if (transfer.formattedSpeed.isNotEmpty()) add(transfer.formattedSpeed)
                    if (transfer.formattedEta.isNotEmpty()) add(transfer.formattedEta)
                }.joinToString(" • ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (transfer.isIndeterminate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = {
                        when {
                            transfer.progressPermille > 0 -> (transfer.progressPermille / 1000f).coerceIn(0f, 1f)
                            effTotal > 0L -> (effCopied.toDouble() / effTotal.toDouble()).toFloat().coerceIn(0f, 1f)
                            else -> transfer.itemFraction
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
internal fun ExplorerTransferErrorStrip(
    errorState: ExplorerTransferErrorStripState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember(errorState.timestampMs) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = errorState.titleText.asString(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.transfer_stage_technical_details), maxLines = 1)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.transfer_stage_dismiss), maxLines = 1)
                }
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = errorState.technicalDetails,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f),
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
