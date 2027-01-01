package com.danielsapps.suite1337.ui.transfer

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryRecord
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.ui.activity.ActivityHubUiState
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import com.danielsapps.suite1337.ui.components.AppTopBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TransfersQueueScreen(
    viewModel: TransfersQueueViewModel,
    onBack: (() -> Unit)? = null,
    onEditServer: (serverId: String) -> Unit,
    onRevealInFolder: (UnifiedTransferItem) -> Unit,
    modifier: Modifier = Modifier,
    initialTab: QueueHubTab = QueueHubTab.UPLOADS_DOWNLOADS,
    editConversionRegistry: UnifiedEditConversionRegistry? = null,
    activityViewModel: ActivityHubViewModel? = null,
    historyEnabled: Boolean = true,
    deepLinkFocusRequest: Triple<QueueHubTab, String?, String>? = null,
    onConsumeDeepLinkFocus: () -> Unit = {},
    onOpenOutputUri: (Uri) -> Unit = {},
    onRevealHistoryRecord: (UnifiedHistoryRecord) -> Unit = {},
    onShareOutputUri: (Uri) -> Unit = {},
    onInspectOutputUri: ((Uri) -> Unit)? = null,
    onRerunActivity: (ActivityHistoryEntity) -> Unit = {},
    onRetryService: (RemoteServiceId) -> Unit = {},
    onRetryAllUnreachable: () -> Unit = {},
    onRecheckLocalIp: (RemoteServiceId) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null
) {
    val allTabs = QueueHubTab.entries
    val pagerState = rememberPagerState(
        initialPage = initialTab.ordinal.coerceIn(0, allTabs.lastIndex),
        pageCount = { allTabs.size }
    )
    val coroutineScope = rememberCoroutineScope()
    var editFocusId by remember { mutableStateOf<String?>(null) }
    var editFocusNonce by remember { mutableStateOf<String?>(null) }
    val transfersListState = rememberLazyListState()
    val state by viewModel.uiState.collectAsState()
    val activityState: ActivityHubUiState? = activityViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val editJobs by (editConversionRegistry?.items?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) })

    LaunchedEffect(deepLinkFocusRequest) {
        val req = deepLinkFocusRequest ?: return@LaunchedEffect
        val (tab, itemId, nonce) = req
        runCatching { pagerState.animateScrollToPage(tab.ordinal) }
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
            QueueHubTab.HISTORY, QueueHubTab.QUOTAS_LIMITS -> Unit
        }
        onConsumeDeepLinkFocus()
    }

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

    val uploadsIncompleteCount = remember(state.dashboard.items) {
        state.dashboard.items.count { it.state.isIncomplete }
    }
    val editsIncompleteCount = remember(editJobs, activityState) {
        editJobs.count { it.state.isIncomplete } +
            (activityState?.activeLocalJobs?.size ?: 0) +
            (activityState?.autoTagWorks?.size ?: 0) +
            (activityState?.folderSyncWorks?.size ?: 0)
    }
    val visibleQuotasCount = remember(state.serviceQuotas, state.settings, state.serverConfigs) {
        state.serviceQuotas.count { snapshot ->
            val cfg = state.serverConfigs[snapshot.serviceId] ?: return@count false
            ServiceQuotaMonitor.isServiceEligibleForSettings(cfg, state.settings)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.transfers_activity_quotas_title),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            PrimaryScrollableTabRow(
                selectedTabIndex = pagerState.currentPage.coerceIn(0, allTabs.lastIndex),
                edgePadding = 12.dp
            ) {
                allTabs.forEach { tab ->
                    val label = stringResource(
                        when (tab) {
                            QueueHubTab.UPLOADS_DOWNLOADS -> R.string.transfers_queue_tab_uploads_downloads
                            QueueHubTab.EDITS_CONVERSIONS -> R.string.transfers_queue_tab_edits_conversions
                            QueueHubTab.HISTORY -> R.string.transfers_queue_tab_history
                            QueueHubTab.QUOTAS_LIMITS -> R.string.transfers_queue_tab_quotas_limits
                        }
                    )
                    val count = when (tab) {
                        QueueHubTab.UPLOADS_DOWNLOADS -> uploadsIncompleteCount
                        QueueHubTab.EDITS_CONVERSIONS -> editsIncompleteCount
                        QueueHubTab.HISTORY -> if (state.settings.saveTransferConversionHistory) state.historyRecords.size else 0
                        QueueHubTab.QUOTAS_LIMITS -> visibleQuotasCount
                    }
                    Tab(
                        selected = pagerState.currentPage == tab.ordinal,
                        onClick = { coroutineScope.launch { pagerState.animateScrollToPage(tab.ordinal) } },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = {
                            Text(
                                text = if (count > 0) stringResource(R.string.activity_scr_tab_badge, label, count) else label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) { pageIndex ->
                when (allTabs[pageIndex]) {
                    QueueHubTab.UPLOADS_DOWNLOADS -> UploadsDownloadsTabBody(
                        state = state,
                        transfersListState = transfersListState,
                        nowEpochMs = nowEpochMs,
                        viewModel = viewModel,
                        onEditServer = onEditServer,
                        onRevealInFolder = onRevealInFolder
                    )
                    QueueHubTab.EDITS_CONVERSIONS -> {
                        if (editConversionRegistry != null) {
                            EditsConversionsTabContent(
                                registry = editConversionRegistry,
                                includeTerminal = !historyEnabled || !state.settings.saveTransferConversionHistory,
                                focusJobId = editFocusId,
                                focusNonce = editFocusNonce,
                                activityState = activityState,
                                activityViewModel = activityViewModel,
                                onOpenExport = onOpenOutputUri,
                                onShareOutput = onShareOutputUri,
                                onInspectOutput = onInspectOutputUri
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize())
                        }
                    }
                    QueueHubTab.HISTORY -> TransfersConversionsHistoryTab(
                        records = state.historyRecords,
                        filterState = state.historyFilter,
                        availableMechanisms = state.availableHistoryMechanisms,
                        settings = state.settings,
                        serverConfigs = state.serverConfigs,
                        onCategorySelected = viewModel::setHistoryCategory,
                        onMechanismSelected = viewModel::setHistoryMechanism,
                        onSearchQueryChanged = viewModel::setHistorySearchQuery,
                        onSetSaveHistoryEnabled = viewModel::setSaveHistoryEnabled,
                        onSetRetentionPolicy = viewModel::setHistoryRetentionPolicy,
                        onSetExcludePrivateHidden = viewModel::setExcludePrivateHidden,
                        onDeleteRecordLogOnly = viewModel::deleteHistoryRecordLogOnly,
                        onDeleteRecordsLogOnly = viewModel::deleteHistoryRecordsLogOnly,
                        onPurgeAllLogsOnly = viewModel::purgeAllHistoryLogsOnly,
                        onOpenOutput = onOpenOutputUri,
                        onRevealInFolder = onRevealHistoryRecord,
                        onShareOutput = onShareOutputUri,
                        onRerunActivity = onRerunActivity
                    )
                    QueueHubTab.QUOTAS_LIMITS -> QuotasAndLimitsTab(
                        serviceQuotas = state.serviceQuotas,
                        fgsQuotaSummary = state.fgsQuotaSummary,
                        radioDataUsage = state.radioDataUsage,
                        settings = state.settings,
                        serverConfigs = state.serverConfigs,
                        onRetryService = onRetryService,
                        onRetryAllUnreachable = onRetryAllUnreachable,
                        onRecheckLocalIp = onRecheckLocalIp,
                        onOpenSettings = onOpenSettings
                    )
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
                ) { Text(stringResource(R.string.transfers_queue_action_cancel_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.requestCancelConfirm(null) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UploadsDownloadsTabBody(
    state: TransfersQueueUiState,
    transfersListState: androidx.compose.foundation.lazy.LazyListState,
    nowEpochMs: Long,
    viewModel: TransfersQueueViewModel,
    onEditServer: (String) -> Unit,
    onRevealInFolder: (UnifiedTransferItem) -> Unit
) {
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 16.dp),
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
                Box(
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
