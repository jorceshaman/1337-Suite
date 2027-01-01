package com.danielsapps.suite1337.ui.transfer

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HistoryRetentionPolicy
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryCategory
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryFilterState
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryRecord
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryStatus
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.text.DateFormat
import java.util.Date

private sealed interface HistoryDeletePrompt {
    data class Single(val record: UnifiedHistoryRecord) : HistoryDeletePrompt
    data class Multi(val records: List<UnifiedHistoryRecord>) : HistoryDeletePrompt
    data class Filtered(val records: List<UnifiedHistoryRecord>) : HistoryDeletePrompt
    data object All : HistoryDeletePrompt
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransfersConversionsHistoryTab(
    records: List<UnifiedHistoryRecord>,
    filterState: UnifiedHistoryFilterState,
    availableMechanisms: List<String>,
    settings: AppSettings,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    onCategorySelected: (UnifiedHistoryCategory) -> Unit,
    onMechanismSelected: (String?) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onSetSaveHistoryEnabled: (Boolean) -> Unit,
    onSetRetentionPolicy: (HistoryRetentionPolicy) -> Unit,
    onSetExcludePrivateHidden: (Boolean) -> Unit,
    onDeleteRecordLogOnly: (UnifiedHistoryRecord) -> Unit,
    onDeleteRecordsLogOnly: (List<UnifiedHistoryRecord>) -> Unit,
    onPurgeAllLogsOnly: () -> Unit,
    onOpenOutput: (Uri) -> Unit,
    onRevealInFolder: (UnifiedHistoryRecord) -> Unit,
    onShareOutput: (Uri) -> Unit,
    onRerunActivity: (ActivityHistoryEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var pendingDelete by remember { mutableStateOf<HistoryDeletePrompt?>(null) }
    var confirmDisableHistory by remember { mutableStateOf(false) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val hasActiveFilter = filterState.category != UnifiedHistoryCategory.ALL ||
        !filterState.mechanismLabel.isNullOrBlank() ||
        filterState.searchQuery.isNotBlank()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "history_settings_card") {
            HistoryPrivacyAndRetentionCard(
                settings = settings,
                onToggleSaveHistory = { enabled ->
                    if (enabled) onSetSaveHistoryEnabled(true) else confirmDisableHistory = true
                },
                onSelectRetention = onSetRetentionPolicy,
                onToggleExcludePrivate = onSetExcludePrivateHidden
            )
        }

        if (!settings.saveTransferConversionHistory) {
            item(key = "history_disabled_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.history_recording_off_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.history_recording_off_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = { onSetSaveHistoryEnabled(true) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.history_recording_turn_on))
                        }
                    }
                }
            }
        } else {
            item(key = "history_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StableSearchTextField(
                        initialQuery = filterState.searchQuery,
                        onQueryChanged = onSearchQueryChanged,
                        placeholderText = stringResource(R.string.history_search_placeholder),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        UnifiedHistoryCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = filterState.category == cat,
                                onClick = { onCategorySelected(cat) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(
                                        text = stringResource(cat.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                    if (availableMechanisms.isNotEmpty()) {
                        val allLabel = stringResource(R.string.history_mechanism_all)
                        val mechOptions = listOf<String?>(null) + availableMechanisms
                        SettingsDropdownRow(
                            title = stringResource(R.string.history_mechanism_dropdown_title),
                            options = mechOptions,
                            selectedOption = filterState.mechanismLabel?.takeIf { it in availableMechanisms },
                            optionLabel = { it ?: allLabel },
                            onOptionSelected = onMechanismSelected
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (selectionMode) {
                            val chosen = records.filter { it.compositeId in selectedIds }
                            Button(
                                onClick = { pendingDelete = HistoryDeletePrompt.Multi(chosen) },
                                enabled = chosen.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.history_action_delete_selected, chosen.size))
                            }
                            TextButton(
                                onClick = {
                                    selectionMode = false
                                    selectedIds = emptySet()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(stringResource(R.string.common_cancel)) }
                        } else if (records.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { selectionMode = true },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(stringResource(R.string.history_action_select)) }
                            if (hasActiveFilter) {
                                OutlinedButton(
                                    onClick = { pendingDelete = HistoryDeletePrompt.Filtered(records) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text(stringResource(R.string.history_action_delete_filtered, records.size))
                                }
                            }
                            TextButton(
                                onClick = { pendingDelete = HistoryDeletePrompt.All },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(stringResource(R.string.history_action_clear_all)) }
                        }
                    }
                }
            }

            if (records.isEmpty()) {
                item(key = "history_empty") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.transfers_queue_history_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.transfers_queue_history_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(items = records, key = { it.compositeId }) { rec ->
                    val canRerun = rec.activityEntity != null &&
                        rec.activityEntity.rerunTypeEnum != ActivityRerunType.NONE &&
                        rec.activityEntity.rerunPayload.isNotBlank() &&
                        ActivityHubViewModel.canRerunEntry(rec.activityEntity, settings, serverConfigs)
                    UnifiedHistoryRecordCard(
                        record = rec,
                        formattedTime = dateFormat.format(Date(rec.completedAtMs)),
                        selectionMode = selectionMode,
                        selected = rec.compositeId in selectedIds,
                        canRerun = canRerun,
                        onToggleSelect = {
                            if (!selectionMode) selectionMode = true
                            selectedIds = if (rec.compositeId in selectedIds) {
                                selectedIds - rec.compositeId
                            } else {
                                selectedIds + rec.compositeId
                            }
                        },
                        onOpenOutput = onOpenOutput,
                        onReveal = { onRevealInFolder(rec) },
                        onShare = onShareOutput,
                        onRerun = { rec.activityEntity?.let(onRerunActivity) },
                        onDeleteLogOnly = { pendingDelete = HistoryDeletePrompt.Single(rec) }
                    )
                }
            }
        }
    }

    if (confirmDisableHistory) {
        AlertDialog(
            onDismissRequest = { confirmDisableHistory = false },
            title = { Text(stringResource(R.string.history_disable_confirm_title)) },
            text = { Text(stringResource(R.string.history_disable_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDisableHistory = false
                        selectionMode = false
                        selectedIds = emptySet()
                        onSetSaveHistoryEnabled(false)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.history_disable_confirm_cta)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDisableHistory = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    pendingDelete?.let { prompt ->
        val confirmText = when (prompt) {
            is HistoryDeletePrompt.Single -> stringResource(R.string.history_delete_log_confirm_single)
            is HistoryDeletePrompt.Multi -> stringResource(R.string.history_delete_log_confirm_multi, prompt.records.size)
            is HistoryDeletePrompt.Filtered -> stringResource(R.string.history_delete_log_confirm_filtered, prompt.records.size)
            HistoryDeletePrompt.All -> stringResource(R.string.history_delete_log_confirm_all)
        }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.history_delete_log_confirm_title)) },
            text = { Text(confirmText) },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (prompt) {
                            is HistoryDeletePrompt.Single -> onDeleteRecordLogOnly(prompt.record)
                            is HistoryDeletePrompt.Multi -> {
                                onDeleteRecordsLogOnly(prompt.records)
                                selectedIds = emptySet()
                                selectionMode = false
                            }
                            is HistoryDeletePrompt.Filtered -> onDeleteRecordsLogOnly(prompt.records)
                            HistoryDeletePrompt.All -> {
                                onPurgeAllLogsOnly()
                                selectedIds = emptySet()
                                selectionMode = false
                            }
                        }
                        pendingDelete = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.history_action_delete_log_only)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@Composable
private fun HistoryPrivacyAndRetentionCard(
    settings: AppSettings,
    onToggleSaveHistory: (Boolean) -> Unit,
    onSelectRetention: (HistoryRetentionPolicy) -> Unit,
    onToggleExcludePrivate: (Boolean) -> Unit
) {
    val retentionLabels = mapOf(
        HistoryRetentionPolicy.FOREVER to stringResource(R.string.settings_history_retention_forever),
        HistoryRetentionPolicy.DAYS_30 to stringResource(R.string.settings_history_retention_30d),
        HistoryRetentionPolicy.DAYS_7 to stringResource(R.string.settings_history_retention_7d),
        HistoryRetentionPolicy.HOURS_24 to stringResource(R.string.settings_history_retention_1d)
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.settings_history_save_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_history_save_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(checked = settings.saveTransferConversionHistory, onCheckedChange = onToggleSaveHistory)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_network_history_retention_title),
                subtitle = stringResource(R.string.settings_network_history_retention_sub),
                options = HistoryRetentionPolicy.entries,
                selectedOption = settings.historyRetentionPolicy,
                optionLabel = { retentionLabels[it] ?: it.name },
                onOptionSelected = onSelectRetention,
                enabled = settings.saveTransferConversionHistory
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.settings_history_exclude_private_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.settings_history_exclude_private_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(
                    checked = settings.excludePrivateHiddenFromHistory,
                    enabled = settings.saveTransferConversionHistory,
                    onCheckedChange = onToggleExcludePrivate
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun UnifiedHistoryRecordCard(
    record: UnifiedHistoryRecord,
    formattedTime: String,
    selectionMode: Boolean,
    selected: Boolean,
    canRerun: Boolean,
    onToggleSelect: () -> Unit,
    onOpenOutput: (Uri) -> Unit,
    onReveal: () -> Unit,
    onShare: (Uri) -> Unit,
    onRerun: () -> Unit,
    onDeleteLogOnly: () -> Unit
) {
    val outputUri = remember(record.primaryOutputUri) {
        record.primaryOutputUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = onToggleSelect
            ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selectionMode) {
                    Checkbox(checked = selected, onCheckedChange = { onToggleSelect() })
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.activity_scr_history_meta,
                            stringResource(record.category.labelRes),
                            stringResource(record.status.labelRes),
                            formattedTime
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDeleteLogOnly, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.history_action_delete_log_only))
                }
            }
            if (record.subtitle.isNotBlank()) {
                Text(
                    text = record.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusBadgeChip(text = record.mechanismLabel, maxLines = 1)
                record.engineOrTierLabel?.takeIf { it.isNotBlank() && it != record.mechanismLabel }?.let {
                    StatusBadgeChip(text = it, maxLines = 1)
                }
                if (record.bytesProcessed > 0L) {
                    StatusBadgeChip(text = ServiceQuotaMonitor.formatBytes(record.bytesProcessed), maxLines = 1)
                }
                if (record.durationMs > 0L) {
                    StatusBadgeChip(text = ForegroundServiceQuotaTracker.formatDurationCompact(record.durationMs), maxLines = 1)
                }
            }
            record.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err.take(600),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (outputUri != null) {
                    Button(onClick = { onOpenOutput(outputUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_open_output_chooser))
                    }
                    OutlinedButton(onClick = { onShare(outputUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_share))
                    }
                }
                if (outputUri != null || !record.destParentUri.isNullOrBlank()) {
                    OutlinedButton(onClick = onReveal, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.history_action_reveal))
                    }
                }
                if (canRerun) {
                    OutlinedButton(onClick = onRerun, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.activity_scr_btn_rerun))
                    }
                }
            }
        }
    }
}

private val UnifiedHistoryCategory.labelRes: Int
    get() = when (this) {
        UnifiedHistoryCategory.ALL -> R.string.history_cat_all
        UnifiedHistoryCategory.TRANSFERS -> R.string.history_cat_transfers
        UnifiedHistoryCategory.SYNC -> R.string.history_cat_sync
        UnifiedHistoryCategory.EDITS_ARCHIVES -> R.string.history_cat_edits_archives
        UnifiedHistoryCategory.AI_PASSES -> R.string.history_cat_ai_passes
        UnifiedHistoryCategory.CONVERSIONS_SYSTEM -> R.string.history_cat_conversions_system
    }

private val UnifiedHistoryStatus.labelRes: Int
    get() = when (this) {
        UnifiedHistoryStatus.COMPLETED -> R.string.history_status_completed
        UnifiedHistoryStatus.FAILED -> R.string.history_status_failed
        UnifiedHistoryStatus.CANCELLED -> R.string.history_status_cancelled
    }
