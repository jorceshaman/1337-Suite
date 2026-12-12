package com.danielsapps.suite1337.ui.activity

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.explorer.labelRes
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HistoryAndRerunTab(
    state: ActivityHubUiState,
    onSelectFilter: (HistoryCategoryFilter) -> Unit,
    onOpenOutput: (Uri) -> Unit,
    onShare: (Uri) -> Unit,
    onInspect: ((Uri) -> Unit)?,
    onRerun: (ActivityHistoryEntity) -> Unit,
    onDeleteEntry: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HistoryCategoryFilter.entries.forEach { filter ->
                FilterChip(
                    selected = state.historyFilter == filter,
                    onClick = { onSelectFilter(filter) },
                    label = { Text(stringResource(filter.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        if (state.filteredHistory.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth().padding(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.activity_scr_history_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.activity_scr_history_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.filteredHistory, key = { it.id }) { entry ->
                    HistoryEntryCard(
                        entry = entry,
                        formattedTime = dateFormat.format(Date(entry.completedAtMs)),
                        canRerun = state.canRerun(entry),
                        onOpenOutput = onOpenOutput,
                        onShare = onShare,
                        onInspect = onInspect,
                        onRerun = { onRerun(entry) },
                        onDelete = { onDeleteEntry(entry.id) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryEntryCard(
    entry: ActivityHistoryEntity,
    formattedTime: String,
    canRerun: Boolean,
    onOpenOutput: (Uri) -> Unit,
    onShare: (Uri) -> Unit,
    onInspect: ((Uri) -> Unit)?,
    onRerun: () -> Unit,
    onDelete: () -> Unit
) {
    val primaryUri = remember(entry.primaryOutputUri, entry.allOutputUrisSerialized) {
        entry.primaryOutputUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: entry.outputUriStrings.firstOrNull()?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = stringResource(R.string.activity_scr_history_meta, stringResource(entry.categoryEnum.labelRes), entry.status, formattedTime),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.activity_scr_delete_history_cd)) }
            }
            Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                entry.engineOrTierLabel?.let { label -> StatusChip(label = { Text(label) }, modifier = Modifier.heightIn(min = 32.dp)) }
                if (entry.bytesProcessed > 0L) StatusChip(label = { Text(ServiceQuotaMonitor.formatBytes(entry.bytesProcessed)) }, modifier = Modifier.heightIn(min = 32.dp))
                if (entry.durationMs > 0L) StatusChip(label = { Text(ForegroundServiceQuotaTracker.formatDurationCompact(entry.durationMs)) }, modifier = Modifier.heightIn(min = 32.dp))
            }
            entry.resolvedErrorMessage()?.let { err ->
                Text(err.take(800), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (primaryUri != null) {
                    Button(onClick = { onOpenOutput(primaryUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_open_output_chooser))
                    }
                    OutlinedButton(onClick = { onShare(primaryUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_share))
                    }
                    if (onInspect != null) {
                        OutlinedButton(onClick = { onInspect(primaryUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Info, contentDescription = null)
                            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.activity_scr_btn_inspect))
                        }
                    }
                }
                if (canRerun && entry.rerunTypeEnum != ActivityRerunType.NONE && entry.rerunPayload.isNotBlank()) {
                    OutlinedButton(onClick = onRerun, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Replay, contentDescription = null)
                        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_rerun))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServiceLimitsTab(
    state: ActivityHubUiState,
    onRetryService: (RemoteServiceId) -> Unit,
    onRetryAllUnreachable: () -> Unit,
    onRecheckLocalIp: (RemoteServiceId) -> Unit,
    onOpenSettings: (() -> Unit)?
) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "fgs_runtime_card") { FgsRuntimeQuotaCard(summary = state.fgsQuotaSummary) }
        val radioUsage = state.radioDataUsage
        if (state.settings.isFeatureVisible(AppFeature.INTERNET_RADIO) &&
            (radioUsage.rolling30dWifiBytes > 0L || radioUsage.rolling30dCellularBytes > 0L ||
                radioUsage.sessionWifiBytes > 0L || radioUsage.sessionCellularBytes > 0L)
        ) {
            item(key = "radio_data_usage_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.quota_radio_data_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.quota_radio_data_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.quota_radio_data_wifi_row), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = stringResource(
                                    R.string.quota_radio_data_pair,
                                    ServiceQuotaMonitor.formatBytes(radioUsage.rolling24hWifiBytes),
                                    ServiceQuotaMonitor.formatBytes(radioUsage.rolling30dWifiBytes)
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.quota_radio_data_cell_row), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = stringResource(
                                    R.string.quota_radio_data_pair,
                                    ServiceQuotaMonitor.formatBytes(radioUsage.rolling24hCellularBytes),
                                    ServiceQuotaMonitor.formatBytes(radioUsage.rolling30dCellularBytes)
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.quota_radio_data_session,
                                ServiceQuotaMonitor.formatBytes(radioUsage.sessionWifiBytes),
                                ServiceQuotaMonitor.formatBytes(radioUsage.sessionCellularBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        if (state.serviceQuotas.any { it.connectionState == TwoTierConnectionState.UNREACHABLE }) {
            item(key = "retry_all_bar") {
                OutlinedButton(onClick = onRetryAllUnreachable, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.activity_scr_btn_retry_all_unreachable))
                }
            }
        }
        if (state.serviceQuotas.isEmpty()) {
            item(key = "no_configured_services") {
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.activity_scr_no_services_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.activity_scr_no_services_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (onOpenSettings != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Button(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Settings, contentDescription = null)
                                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.activity_scr_btn_open_network_settings))
                            }
                        }
                    }
                }
            }
        } else {
            items(state.serviceQuotas, key = { it.serviceId.id }) { snapshot ->
                ServiceQuotaCard(snapshot, { onRetryService(snapshot.serviceId) }, { onRecheckLocalIp(snapshot.serviceId) })
            }
        }
    }
}
