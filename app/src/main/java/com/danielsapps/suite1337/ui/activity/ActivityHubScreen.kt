package com.danielsapps.suite1337.ui.activity

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.titleRes
import com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutBanner

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityHubScreen(
    viewModel: ActivityHubViewModel,
    screenTitle: String = stringResource(R.string.activity_scr_title),
    onInspectOutput: (Uri) -> Unit,
    onOpenExport: ((Uri) -> Unit)? = null,
    onLaunchLocalAi: ((toolId: String, uri: Uri?) -> Unit)? = null,
    onLaunchIOPaintStudio: ((Uri?) -> Unit)? = null,
    onLaunchAiEnhancerStudio: ((Uri?) -> Unit)? = null,
    onLaunchVisionAiStudio: ((Uri?) -> Unit)? = null,
    onLaunchSnapOtterStudio: ((Uri?) -> Unit)? = null,
    onLaunchWorkflowBuilder: ((Uri?) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg -> snackbarHostState.showSnackbar(msg.asString(context)) }
    }

    fun openOutputUri(uri: Uri) {
        if (onOpenExport != null) {
            onOpenExport(uri)
        } else {
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(viewIntent, resources.getString(R.string.activity_scr_open_output_chooser))
                )
            }
        }
    }

    fun shareOutputUri(uri: Uri) {
        runCatching {
            val mime = context.contentResolver.getType(uri) ?: "*/*"
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(share, resources.getString(R.string.activity_scr_share_output_chooser))
            )
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = if (state.totalActiveOrQueuedCount > 0) {
                    stringResource(R.string.activity_scr_title_count, screenTitle, state.totalActiveOrQueuedCount)
                } else screenTitle,
                onBack = onBack,
                actions = {
                    val hasClearable = when (state.selectedTab) {
                        ActivityHubTab.ACTIVE_QUEUED ->
                            state.localJobs.any { !it.status.isActive } ||
                                state.remoteTransfers.any { !it.statusEnum.isActiveOrPending }
                        ActivityHubTab.HISTORY_RERUN -> state.historyEntries.isNotEmpty()
                        ActivityHubTab.SERVICE_LIMITS -> false
                    }
                    if (hasClearable) {
                        IconButton(
                            onClick = {
                                if (state.selectedTab == ActivityHubTab.HISTORY_RERUN) viewModel.clearHistory()
                                else viewModel.clearFinishedActiveItems()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = if (state.selectedTab == ActivityHubTab.HISTORY_RERUN) {
                                    stringResource(R.string.activity_scr_clear_history_cd)
                                } else stringResource(R.string.activity_scr_clear_finished_cd)
                            )
                        }
                    }
                    if (onOpenSettings != null) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.common_settings))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            TransfersQueueShortcutBanner()
            PrimaryScrollableTabRow(selectedTabIndex = state.selectedTab.ordinal, edgePadding = 12.dp) {
                ActivityHubTab.entries.forEach { tab ->
                    val tabTitle = stringResource(tab.titleRes)
                    val tabCount = when (tab) {
                        ActivityHubTab.ACTIVE_QUEUED -> state.totalActiveOrQueuedCount
                        ActivityHubTab.HISTORY_RERUN -> state.historyEntries.size
                        ActivityHubTab.SERVICE_LIMITS -> state.serviceQuotas.size
                    }
                    Tab(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = {
                            Text(
                                text = if (tabCount > 0) stringResource(R.string.activity_scr_tab_badge, tabTitle, tabCount) else tabTitle,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    )
                }
            }

            when (state.selectedTab) {
                ActivityHubTab.ACTIVE_QUEUED -> ActiveAndQueuedTab(
                    state = state,
                    onPauseLocal = viewModel::pauseLocalJob,
                    onResumeLocal = viewModel::resumeLocalJob,
                    onCancelLocal = viewModel::cancelLocalJob,
                    onRetryLocal = viewModel::retryLocalJob,
                    onRemoveLocal = viewModel::removeLocalJob,
                    onSetPriorityLocal = viewModel::setBatchJobPriority,
                    onPauseBatchItem = viewModel::pauseBatchItem,
                    onResumeBatchItem = viewModel::resumeBatchItem,
                    onCancelBatchItem = viewModel::cancelBatchItem,
                    onRetryBatchItem = viewModel::retryBatchItem,
                    onPauseTransfer = viewModel::pauseTransfer,
                    onResumeTransfer = viewModel::resumeTransfer,
                    onCancelTransfer = viewModel::cancelTransfer,
                    onRetryTransfer = viewModel::retryTransfer,
                    onGrantCellularOverride = viewModel::grantCellularOverride,
                    onRemoveTransfer = viewModel::removeTransfer,
                    onRetryService = viewModel::retryServiceNow,
                    onRetryAllUnreachable = viewModel::retryAllUnreachable,
                    onRecheckLocalIp = viewModel::recheckLocalIpNow,
                    onCancelExplorer = viewModel::cancelExplorerTransfer,
                    onCancelLiveSession = viewModel::cancelLiveTransferSession,
                    onCancelModelDownload = viewModel::cancelOnnxDownload,
                    onCellularOverrideModel = viewModel::overrideOnnxDownloadOnCellular,
                    onCancelFolderSync = viewModel::cancelFolderSyncWork,
                    onCellularOverrideFolderSync = viewModel::overrideFolderSyncOnCellular,
                    onOpenExport = ::openOutputUri,
                    onShare = ::shareOutputUri,
                    onInspect = if (state.settings.isFeatureVisible(AppFeature.INSPECTOR)) onInspectOutput else null,
                    onClearCompleted = viewModel::clearFinishedActiveItems,
                    onClearQueued = viewModel::clearQueuedActiveItems
                )

                ActivityHubTab.HISTORY_RERUN -> HistoryAndRerunTab(
                    state = state,
                    onSelectFilter = viewModel::setHistoryFilter,
                    onOpenOutput = ::openOutputUri,
                    onShare = ::shareOutputUri,
                    onInspect = if (state.settings.isFeatureVisible(AppFeature.INSPECTOR)) onInspectOutput else null,
                    onRerun = { entry ->
                        viewModel.rerunHistoryEntry(
                            entry = entry,
                            onLaunchLocalAi = { toolId, uri -> onLaunchLocalAi?.invoke(toolId, uri) },
                            onLaunchIOPaintStudio = onLaunchIOPaintStudio,
                            onLaunchAiEnhancerStudio = onLaunchAiEnhancerStudio,
                            onLaunchVisionAiStudio = onLaunchVisionAiStudio,
                            onLaunchSnapOtterStudio = onLaunchSnapOtterStudio,
                            onLaunchWorkflowBuilder = onLaunchWorkflowBuilder
                        )
                    },
                    onDeleteEntry = viewModel::deleteHistoryEntry
                )

                ActivityHubTab.SERVICE_LIMITS -> ServiceLimitsTab(
                    state = state,
                    onRetryService = viewModel::retryServiceNow,
                    onRetryAllUnreachable = viewModel::retryAllUnreachable,
                    onRecheckLocalIp = viewModel::recheckLocalIpNow,
                    onOpenSettings = onOpenSettings
                )
            }
        }
    }
}
