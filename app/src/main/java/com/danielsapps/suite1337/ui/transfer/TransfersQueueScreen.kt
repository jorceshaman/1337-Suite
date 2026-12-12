package com.danielsapps.suite1337.ui.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.ui.components.AppTopBar
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransfersQueueScreen(
    viewModel: TransfersQueueViewModel,
    onBack: (() -> Unit)? = null,
    onEditServer: (serverId: String) -> Unit,
    onRevealInFolder: (UnifiedTransferItem) -> Unit,
    modifier: Modifier = Modifier,
    initialTab: QueueHubTab = QueueHubTab.UPLOADS_DOWNLOADS,
    editConversionRegistry: UnifiedEditConversionRegistry? = null,
    historyEnabled: Boolean = true,
    deepLinkFocusRequest: Triple<QueueHubTab, String?, String>? = null,
    onConsumeDeepLinkFocus: () -> Unit = {}
) {
    val visibleTabs = remember(historyEnabled) {
        if (historyEnabled) QueueHubTab.entries else listOf(QueueHubTab.UPLOADS_DOWNLOADS, QueueHubTab.EDITS_CONVERSIONS)
    }
    var selectedTab by rememberSaveable(initialTab, historyEnabled) {
        mutableStateOf(if (initialTab in visibleTabs) initialTab else QueueHubTab.UPLOADS_DOWNLOADS)
    }
    var editFocusId by remember { mutableStateOf<String?>(null) }
    var editFocusNonce by remember { mutableStateOf<String?>(null) }
    val transfersListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val state by viewModel.uiState.collectAsState()
    LaunchedEffect(deepLinkFocusRequest) {
        val req = deepLinkFocusRequest ?: return@LaunchedEffect
        val (tab, itemId, nonce) = req
        if (tab in visibleTabs) {
            selectedTab = tab
        }
        when (tab) {
            QueueHubTab.UPLOADS_DOWNLOADS -> {
                val targetIdx = viewModel.applyTransferFocus(itemId, nonce)
                if (targetIdx != null) {
                    runCatching { transfersListState.animateScrollToItem(targetIdx) }
                }
            }
            QueueHubTab.EDITS_CONVERSIONS -> {
                editFocusId = itemId
                editFocusNonce = nonce
            }
            QueueHubTab.HISTORY -> Unit
        }
        onConsumeDeepLinkFocus()
    }
    val effectiveTab = if (selectedTab in visibleTabs) selectedTab else QueueHubTab.UPLOADS_DOWNLOADS
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val hasActiveCountdown = remember(state.filteredItems) {
        val snapNow = System.currentTimeMillis()
        state.filteredItems.any { it.nextRetryAtMs > snapNow }
    }
    LaunchedEffect(hasActiveCountdown) {
        if (!hasActiveCountdown) return@LaunchedEffect
        while (true) {
            nowEpochMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.transfers_queue_title),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
        TabRow(selectedTabIndex = visibleTabs.indexOf(effectiveTab).coerceAtLeast(0)) {
            visibleTabs.forEach { tab ->
                Tab(
                    selected = effectiveTab == tab,
                    onClick = { selectedTab = tab },
                    modifier = Modifier.heightIn(min = 48.dp),
                    text = {
                        Text(
                            text = stringResource(
                                when (tab) {
                                    QueueHubTab.UPLOADS_DOWNLOADS -> R.string.transfers_queue_tab_uploads_downloads
                                    QueueHubTab.EDITS_CONVERSIONS -> R.string.transfers_queue_tab_edits_conversions
                                    QueueHubTab.HISTORY -> R.string.transfers_queue_tab_history
                                }
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
        if (effectiveTab == QueueHubTab.EDITS_CONVERSIONS && editConversionRegistry != null) {
            EditsConversionsTabContent(
                registry = editConversionRegistry,
                includeTerminal = !historyEnabled,
                focusJobId = editFocusId,
                focusNonce = editFocusNonce
            )
        } else if (effectiveTab == QueueHubTab.HISTORY && historyEnabled) {
            val editHistory = editConversionRegistry?.items?.collectAsStateWithLifecycle()?.value
                ?.filter { it.state.isTerminal }.orEmpty()
            val transferHistory = remember(state.dashboard.items) {
                state.dashboard.items.filter {
                    it.state == ResumableTransferState.COMPLETED || it.state == ResumableTransferState.FAILED
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (editHistory.isNotEmpty()) {
                    item(key = "clear_edit_history") {
                        TextButton(
                            onClick = { editConversionRegistry?.clearFinished() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.edit_conversion_action_clear_finished)) }
                    }
                }
                if (editHistory.isEmpty() && transferHistory.isEmpty()) {
                    item(key = "history_empty") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.transfers_queue_history_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.transfers_queue_history_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    items(items = editHistory, key = { "edit_${it.jobId}" }) { job ->
                        EditConversionJobCard(
                            job = job,
                            onPause = { editConversionRegistry?.pause(job.jobId) },
                            onResume = { editConversionRegistry?.resume(job.jobId) },
                            onCancel = { editConversionRegistry?.cancel(job.jobId) },
                            onRetry = { editConversionRegistry?.retry(job.jobId) }
                        )
                    }
                    items(items = transferHistory, key = { "tx_${it.transferId}" }) { item ->
                        TransferQueueItemCard(
                            item = item,
                            nowEpochMs = nowEpochMs,
                            onPause = { viewModel.pauseTransfer(item.transferId) },
                            onResumeNow = { viewModel.resumeTransfer(item.transferId) },
                            onUseMobileData = { viewModel.allowMobileData(item.transferId) },
                            onEditServer = onEditServer,
                            onCancelAndDelete = { viewModel.requestCancelConfirm(item) },
                            onRevealInFolder = onRevealInFolder
                        )
                    }
                }
            }
        } else {
        LazyColumn(
            state = transfersListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "summary") {
                TransfersSummaryDashboardCard(
                    dashboard = state.dashboard,
                    onResumeAll = viewModel::resumeAll,
                    onPauseAll = viewModel::pauseAll,
                    onAllowMobileDataQueued = viewModel::allowMobileDataForQueued,
                    onClearCompleted = viewModel::clearCompleted,
                    onCleanAbandoned = viewModel::cleanAbandonedPartials
                )
            }

            item(key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TransfersQueueStatusFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = state.statusFilter == filter,
                                onClick = { viewModel.setStatusFilter(filter) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(
                                        text = when (filter) {
                                            TransfersQueueStatusFilter.ALL_INCOMPLETE -> stringResource(R.string.transfers_queue_filter_status_all)
                                            TransfersQueueStatusFilter.ACTIVE -> stringResource(R.string.transfers_queue_filter_status_active)
                                            TransfersQueueStatusFilter.PARTIAL_DELAYED -> stringResource(R.string.transfers_queue_filter_status_partial)
                                            TransfersQueueStatusFilter.QUEUED -> stringResource(R.string.transfers_queue_filter_status_queued)
                                            TransfersQueueStatusFilter.COMPLETED -> stringResource(R.string.transfers_queue_filter_status_completed)
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TransfersQueueDirectionFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = state.directionFilter == filter,
                                onClick = { viewModel.setDirectionFilter(filter) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(
                                        text = when (filter) {
                                            TransfersQueueDirectionFilter.ALL -> stringResource(R.string.transfers_queue_filter_dir_all)
                                            TransfersQueueDirectionFilter.DOWNLOADS -> stringResource(R.string.transfers_queue_filter_dir_downloads)
                                            TransfersQueueDirectionFilter.UPLOADS -> stringResource(R.string.transfers_queue_filter_dir_uploads)
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TransfersQueueMechanismFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = state.mechanismFilter == filter,
                                onClick = { viewModel.setMechanismFilter(filter) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(
                                        text = mechanismFilterLabel(filter.mechanism),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (state.filteredItems.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.transfers_queue_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.transfers_queue_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                items(items = state.filteredItems, key = { it.transferId }) { item ->
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.deepLinkFocusPulseBorder(
                            isHighlighted = state.focusedTransferId == item.transferId,
                            highlightNonce = state.focusedHighlightNonce
                        )
                    ) {
                        TransferQueueItemCard(
                            item = item,
                            nowEpochMs = nowEpochMs,
                            onPause = { viewModel.pauseTransfer(item.transferId) },
                            onResumeNow = { viewModel.resumeTransfer(item.transferId) },
                            onUseMobileData = { viewModel.allowMobileData(item.transferId) },
                            onEditServer = onEditServer,
                            onCancelAndDelete = { viewModel.requestCancelConfirm(item) },
                            onRevealInFolder = onRevealInFolder
                        )
                    }
                }
            }
        }
        }
        }
    }

    val confirmItem = state.pendingCancelItem
    if (confirmItem != null) {
        AlertDialog(
            onDismissRequest = { viewModel.requestCancelConfirm(null) },
            title = {
                Text(
                    text = stringResource(R.string.transfers_queue_cancel_confirm_title),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.transfers_queue_cancel_confirm_body,
                        ServiceQuotaMonitor.formatBytes(confirmItem.confirmedBytes)
                    ),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmCancelAndDelete(confirmItem.transferId) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.transfers_queue_action_cancel_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.requestCancelConfirm(null) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
