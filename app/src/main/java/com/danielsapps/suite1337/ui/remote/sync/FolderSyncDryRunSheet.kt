package com.danielsapps.suite1337.ui.remote.sync

import com.danielsapps.suite1337.ui.components.StatusChip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.sync.FolderSyncPlan
import com.danielsapps.suite1337.core.remote.sync.PlannedSyncConflict
import com.danielsapps.suite1337.core.remote.sync.PlannedSyncItem
import com.danielsapps.suite1337.core.remote.sync.SyncActionType
import com.danielsapps.suite1337.core.remote.sync.SyncDiffTreeFolder
import com.danielsapps.suite1337.ui.explorer.labelRes
import java.text.DateFormat
import java.util.Date

private enum class DryRunDiffFilter(@StringRes val labelRes: Int) {
    ALL(R.string.sync_dry_filter_all),
    UPLOAD(R.string.sync_dry_filter_upload),
    DOWNLOAD(R.string.sync_dry_filter_download),
    DELETE(R.string.sync_dry_filter_delete),
    CONFLICTS(R.string.sync_dry_filter_conflicts)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderSyncDryRunSheet(
    plan: FolderSyncPlan,
    onDismiss: () -> Unit,
    onResolveHashConflicts: (() -> Unit)? = null,
    onCommitSyncNow: (approveCircuitBreakerOnce: Boolean) -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedFilter by remember(plan) { mutableStateOf(DryRunDiffFilter.ALL) }
    var collapsedFolders by remember(plan) { mutableStateOf(emptySet<String>()) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sync_dry_title, plan.profile.name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.sync_dry_subtitle,
                            stringResource(plan.profile.syncMode.labelRes),
                            plan.activeTierLabel ?: plan.profile.remoteProviderId
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.sync_dry_close_cd))
                }
            }

            // Summary Counters
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AssistChip(
                    onClick = { selectedFilter = DryRunDiffFilter.UPLOAD },
                    label = {
                        Text(
                            stringResource(
                                R.string.sync_dry_chip_upload,
                                plan.willUpload.size,
                                ServiceQuotaMonitor.formatBytes(plan.totalUploadBytes)
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { selectedFilter = DryRunDiffFilter.DOWNLOAD },
                    label = {
                        Text(
                            stringResource(
                                R.string.sync_dry_chip_download,
                                plan.willDownload.size,
                                ServiceQuotaMonitor.formatBytes(plan.totalDownloadBytes)
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { selectedFilter = DryRunDiffFilter.DELETE },
                    label = { Text(stringResource(R.string.sync_dry_chip_delete, plan.willDelete.size)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { selectedFilter = DryRunDiffFilter.CONFLICTS },
                    label = { Text(stringResource(R.string.sync_dry_chip_conflicts, plan.conflicts.size)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                StatusChip(
                    label = {
                        Text(
                            stringResource(
                                R.string.sync_dry_chip_unchanged,
                                plan.unchangedCount,
                                plan.filteredOutCount,
                                plan.protectedSkippedCount
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 34.dp)
                )
                if (plan.duplicateHashIgnoredCount > 0) {
                    StatusChip(
                        label = {
                            Text(
                                pluralStringResource(
                                    R.plurals.sync_dry_chip_dup_hash_ignored,
                                    plan.duplicateHashIgnoredCount,
                                    plan.duplicateHashIgnoredCount
                                )
                            )
                        },
                        modifier = Modifier.heightIn(min = 34.dp)
                    )
                }
            }

            // Filter Pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DryRunDiffFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(stringResource(filter.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            plan.preFlightBlockReason?.let { blockReason ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = blockReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            plan.circuitBreakerAlert?.let { alert ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = stringResource(R.string.sync_dry_breaker_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Text(
                            text = alert.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            val visibleFolders = remember(plan.treeFolders, selectedFilter) {
                plan.treeFolders.mapNotNull { folder ->
                    val filteredItems = when (selectedFilter) {
                        DryRunDiffFilter.ALL -> folder.items
                        DryRunDiffFilter.UPLOAD -> folder.items.filter { it.action.isUpload }
                        DryRunDiffFilter.DOWNLOAD -> folder.items.filter { it.action.isDownload }
                        DryRunDiffFilter.DELETE -> folder.items.filter { it.action.isDelete }
                        DryRunDiffFilter.CONFLICTS -> folder.items.filter { it.action == SyncActionType.KEEP_BOTH_CONFLICT }
                    }
                    val filteredConflicts = when (selectedFilter) {
                        DryRunDiffFilter.ALL,
                        DryRunDiffFilter.CONFLICTS -> folder.conflicts
                        else -> emptyList()
                    }
                    if (filteredItems.isEmpty() && filteredConflicts.isEmpty()) {
                        null
                    } else {
                        folder.copy(items = filteredItems, conflicts = filteredConflicts)
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (visibleFolders.isEmpty() && plan.preFlightBlockReason == null) {
                    item(key = "no_diff_items") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sync_dry_no_diff_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (plan.ledgerSeedItems.isNotEmpty()) {
                                        stringResource(
                                            R.string.sync_dry_no_diff_seed,
                                            plan.scannedLocalCount,
                                            plan.scannedRemoteCount,
                                            plan.ledgerSeedItems.size
                                        )
                                    } else {
                                        stringResource(R.string.sync_dry_no_diff_synced)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(visibleFolders, key = { it.folderPath }) { folder ->
                        val isCollapsed = folder.folderPath in collapsedFolders
                        DiffTreeFolderCard(
                            folder = folder,
                            isCollapsed = isCollapsed,
                            dateFormat = dateFormat,
                            onToggleExpand = {
                                collapsedFolders = if (isCollapsed) {
                                    collapsedFolders - folder.folderPath
                                } else {
                                    collapsedFolders + folder.folderPath
                                }
                            }
                        )
                    }
                }
            }

            HorizontalDivider()
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.sync_dry_btn_close))
                }

                if (plan.preFlightBlockReason == null) {
                    if (plan.hashConflictsRequiringPrompt.isNotEmpty() && onResolveHashConflicts != null) {
                        OutlinedButton(
                            onClick = onResolveHashConflicts,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.sync_dry_btn_resolve_conflicts, plan.hashConflictsRequiringPrompt.size))
                        }
                    }
                    if (plan.circuitBreakerAlert != null) {
                        Button(
                            onClick = { onCommitSyncNow(true) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.sync_dry_btn_approve_commit))
                        }
                    } else {
                        Button(
                            onClick = { onCommitSyncNow(false) },
                            enabled = plan.hasAnyWork,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.sync_dry_btn_commit, plan.totalActionCount))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffTreeFolderCard(
    folder: SyncDiffTreeFolder,
    isCollapsed: Boolean,
    dateFormat: DateFormat,
    onToggleExpand: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (folder.folderPath == "/") stringResource(R.string.sync_dry_root_label) else folder.folderPath,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            val parts = mutableListOf<String>()
                            if (folder.uploadCount > 0) parts += "↑ ${folder.uploadCount}"
                            if (folder.downloadCount > 0) parts += "↓ ${folder.downloadCount}"
                            if (folder.deleteCount > 0) parts += "− ${folder.deleteCount}"
                            if (folder.conflictCount > 0) parts += "! ${folder.conflictCount}"
                            append(parts.joinToString(" • "))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (isCollapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = stringResource(if (isCollapsed) R.string.common_expand else R.string.common_collapse)
                )
            }

            AnimatedVisibility(visible = !isCollapsed) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    folder.conflicts.forEach { conflict ->
                        ConflictDiffRow(conflict = conflict, dateFormat = dateFormat)
                    }
                    folder.items.forEach { item ->
                        PlannedItemDiffRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlannedItemDiffRow(item: PlannedSyncItem) {
    val (icon, tint) = when {
        item.action.isUpload -> Icons.Rounded.ArrowUpward to MaterialTheme.colorScheme.primary
        item.action.isDownload -> Icons.Rounded.ArrowDownward to MaterialTheme.colorScheme.secondary
        item.action.isDelete -> Icons.Rounded.DeleteOutline to MaterialTheme.colorScheme.error
        else -> Icons.Rounded.WarningAmber to MaterialTheme.colorScheme.tertiary
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val sizeInfo = when {
                    item.bytesToTransfer > 0L -> ServiceQuotaMonitor.formatBytes(item.bytesToTransfer)
                    item.localSize != null -> ServiceQuotaMonitor.formatBytes(item.localSize)
                    item.remoteSize != null -> ServiceQuotaMonitor.formatBytes(item.remoteSize)
                    else -> ""
                }
                val binNote = if (item.willUseRecycleBin && item.action.isDelete) {
                    stringResource(R.string.sync_dry_item_bin_suffix)
                } else {
                    ""
                }
                Text(
                    text = "${stringResource(item.action.labelRes)}${if (sizeInfo.isNotEmpty()) " • $sizeInfo" else ""}$binNote",
                    style = MaterialTheme.typography.labelSmall,
                    color = tint
                )
                if (item.reason.isNotBlank()) {
                    Text(
                        text = item.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ConflictDiffRow(
    conflict: PlannedSyncConflict,
    dateFormat: DateFormat
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(
                        R.string.sync_dry_conflict_header,
                        conflict.relativePath,
                        stringResource(conflict.conflictKind.labelRes)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Text(
                text = stringResource(
                    R.string.sync_dry_conflict_policy,
                    stringResource(conflict.policyApplied.labelRes),
                    conflict.resolutionLabel
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            val dateNa = stringResource(R.string.sync_dry_date_na)
            val localSummary = conflict.localSize?.let { sz ->
                val ts = conflict.localMtime?.takeIf { it > 0L }?.let { dateFormat.format(Date(it)) } ?: dateNa
                stringResource(R.string.sync_dry_conflict_local, ServiceQuotaMonitor.formatBytes(sz), ts)
            }
            val remoteSummary = conflict.remoteSize?.let { sz ->
                val ts = conflict.remoteMtime?.takeIf { it > 0L }?.let { dateFormat.format(Date(it)) } ?: dateNa
                stringResource(R.string.sync_dry_conflict_remote, ServiceQuotaMonitor.formatBytes(sz), ts)
            }
            val details = listOfNotNull(localSummary, remoteSummary).joinToString("  |  ")
            if (details.isNotEmpty()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}
