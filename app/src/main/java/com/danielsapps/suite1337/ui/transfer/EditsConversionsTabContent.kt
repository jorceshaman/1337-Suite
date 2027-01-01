package com.danielsapps.suite1337.ui.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionJobText
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.ui.activity.ActivityHubUiState
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import com.danielsapps.suite1337.ui.activity.ActivityLocalBatchJobCard
import com.danielsapps.suite1337.ui.activity.AutoTagActiveCard
import com.danielsapps.suite1337.ui.activity.FolderSyncActiveCard
import com.danielsapps.suite1337.ui.activity.ResourceLanesAndRamGateCard
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import android.net.Uri

/** `TransfersQueueScreen` **Tab 2: Edits & Conversions** — live jobs from [UnifiedEditConversionRegistry] and [ActivityHubViewModel]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditsConversionsTabContent(
    registry: UnifiedEditConversionRegistry,
    modifier: Modifier = Modifier,
    includeTerminal: Boolean = true,
    focusJobId: String? = null,
    focusNonce: String? = null,
    activityState: ActivityHubUiState? = null,
    activityViewModel: ActivityHubViewModel? = null,
    onOpenExport: ((Uri) -> Unit)? = null,
    onShareOutput: ((Uri) -> Unit)? = null,
    onInspectOutput: ((Uri) -> Unit)? = null
) {
    val allItems by registry.items.collectAsStateWithLifecycle()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val items = remember(allItems, includeTerminal, focusJobId) {
        QueueDeepLinkFocusResolver.filterAndSortEditJobs(allItems, includeTerminal, focusJobId)
    }
    val incompleteBatchJobs = remember(activityState?.localJobs, includeTerminal) {
        activityState?.localJobs.orEmpty().filter { includeTerminal || it.status.isActive }
    }
    val autoTagWorks = activityState?.autoTagWorks.orEmpty()
    val folderSyncWorks = activityState?.folderSyncWorks.orEmpty()
    val hasAnyContent = items.isNotEmpty() || incompleteBatchJobs.isNotEmpty() ||
        autoTagWorks.isNotEmpty() || folderSyncWorks.isNotEmpty()
    LaunchedEffect(focusJobId, focusNonce, items) {
        if (focusJobId.isNullOrBlank() || focusNonce.isNullOrBlank()) return@LaunchedEffect
        val targetIdx = QueueDeepLinkFocusResolver.resolveEditJobScrollIndex(items, focusJobId)
        if (targetIdx != null) {
            runCatching { listState.animateScrollToItem(targetIdx) }
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (activityState != null &&
            (hasAnyContent || activityState.laneTelemetry.totalActiveCount > 0 || activityState.laneTelemetry.ramGate.waitingCount > 0)
        ) {
            item(key = "resource_lanes_ram_gate") {
                ResourceLanesAndRamGateCard(telemetry = activityState.laneTelemetry)
            }
        }
        if (items.any { it.state.isTerminal }) {
            item(key = "clear_finished") {
                TextButton(
                    onClick = registry::clearFinished,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.edit_conversion_action_clear_finished)) }
            }
        }
        if (!hasAnyContent) {
            item(key = "empty") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.edit_conversion_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.edit_conversion_empty_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        } else {
            items(items = items, key = { it.jobId }) { job ->
                Box(
                    modifier = Modifier.deepLinkFocusPulseBorder(
                        isHighlighted = focusJobId == job.jobId,
                        highlightNonce = focusNonce
                    )
                ) {
                    EditConversionJobCard(
                        job = job,
                        onPause = { registry.pause(job.jobId) },
                        onResume = { registry.resume(job.jobId) },
                        onCancel = { registry.cancel(job.jobId) },
                        onRetry = { registry.retry(job.jobId) },
                        onRunNext = { registry.runNext(job.jobId) },
                        onCancelQueuedForLocation = if (job.locationKeyId.isNotBlank()) {
                            { registry.cancelQueuedForLocation(job.locationKeyId) }
                        } else null
                    )
                }
            }
            items(items = autoTagWorks, key = { "autotag_${it.workId}" }) { tagWork ->
                AutoTagActiveCard(tagWork)
            }
            items(items = folderSyncWorks, key = { "fsync_${it.workId}" }) { syncWork ->
                FolderSyncActiveCard(
                    work = syncWork,
                    onCancel = { activityViewModel?.cancelFolderSyncWork(syncWork.profileId) },
                    onOverrideCellular = { activityViewModel?.overrideFolderSyncOnCellular(syncWork.profileId) }
                )
            }
            if (activityViewModel != null) {
                items(items = incompleteBatchJobs, key = { "batch_${it.id}" }) { record ->
                    ActivityLocalBatchJobCard(
                        record = record,
                        onPause = { activityViewModel.pauseLocalJob(record.id) },
                        onResume = { activityViewModel.resumeLocalJob(record.id) },
                        onCancel = { activityViewModel.cancelLocalJob(record.id) },
                        onRetryFailed = { activityViewModel.retryLocalJob(record.id) },
                        onRemove = { activityViewModel.removeLocalJob(record.id) },
                        onSetPriority = { prio -> activityViewModel.setBatchJobPriority(record.id, prio) },
                        onPauseItem = { itemId -> activityViewModel.pauseBatchItem(record.id, itemId) },
                        onResumeItem = { itemId -> activityViewModel.resumeBatchItem(record.id, itemId) },
                        onCancelItem = { itemId -> activityViewModel.cancelBatchItem(record.id, itemId) },
                        onRetryItem = { itemId -> activityViewModel.retryBatchItem(record.id, itemId) },
                        onOpenExport = { uri -> onOpenExport?.invoke(uri) },
                        onShare = { uri -> onShareOutput?.invoke(uri) },
                        onInspect = onInspectOutput
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditConversionJobCard(
    job: EditConversionJobItem,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRunNext: () -> Unit = {},
    onCancelQueuedForLocation: (() -> Unit)? = null
) {
    val res = LocalResources.current
    var showOverflow by remember { mutableStateOf(false) }
    val locationLabel = job.locationDisplayName?.let { EditConversionJobText.resolveUiText(res, it) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = EditConversionJobText.title(res, job),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (onCancelQueuedForLocation != null && job.canCancelQueuedForLocation) {
                    Box {
                        IconButton(
                            onClick = { showOverflow = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.thumb_queue_cd_more_actions)
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.thumb_queue_action_cancel_queued_location),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = {
                                    showOverflow = false
                                    onCancelQueuedForLocation()
                                }
                            )
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!locationLabel.isNullOrBlank()) {
                    StatusBadgeChip(text = locationLabel, maxLines = 1)
                }
                StatusBadgeChip(
                    text = stringResource(
                        when (job.kind) {
                            com.danielsapps.suite1337.core.worker.EditConversionKind.THUMB_DB_PRUNE_COMPACT ->
                                R.string.edit_conv_kind_thumb_prune_compact
                            com.danielsapps.suite1337.core.worker.EditConversionKind.LIVE_STREAM_DVR ->
                                R.string.edit_conv_kind_live_stream_dvr
                            com.danielsapps.suite1337.core.worker.EditConversionKind.RECURSIVE_THUMBNAILS ->
                                R.string.edit_conversion_engine_thumbnails
                            com.danielsapps.suite1337.core.worker.EditConversionKind.NEURAL_AUDIOBOOK_M4B ->
                                R.string.edit_queue_kind_neural_audiobook
                            com.danielsapps.suite1337.core.worker.EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC ->
                                R.string.read_along_sync_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.PDF_OCR_AND_SYNC ->
                                R.string.pdf_ocr_sync_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.DOCUMENT_TOOLKIT_EXPORT ->
                                R.string.doc_toolkit_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.APP_BACKUP_RESTORE ->
                                R.string.app_backup_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.SYSTEM_MAID ->
                                R.string.system_maid_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.TELEPHONY_BACKUP_RESTORE ->
                                R.string.telephony_backup_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.FIND_IN_FILES ->
                                R.string.notepad_find_in_files_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.WATCH_FOLDER_AUTOMATION ->
                                R.string.watch_folder_kind_badge
                            com.danielsapps.suite1337.core.worker.EditConversionKind.FILE_EDIT_OR_CONVERSION ->
                                R.string.edit_conv_kind_file_edit_conversion
                        }
                    ),
                    maxLines = 1
                )
                StatusBadgeChip(text = EditConversionJobText.stateLabel(res, job), maxLines = 1)
            }
            if (job.state == EditConversionJobState.QUEUED) {
                EditConversionJobText.queuedStatusLine(res, job)?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                if (job.activePath.isNotBlank() && job.state.isIncomplete) {
                    val isPlainDetail = job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.LIVE_STREAM_DVR ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.NEURAL_AUDIOBOOK_M4B ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.PDF_OCR_AND_SYNC ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.DOCUMENT_TOOLKIT_EXPORT ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.APP_BACKUP_RESTORE ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.SYSTEM_MAID ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.TELEPHONY_BACKUP_RESTORE ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.FIND_IN_FILES ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.WATCH_FOLDER_AUTOMATION ||
                        job.kind == com.danielsapps.suite1337.core.worker.EditConversionKind.FILE_EDIT_OR_CONVERSION
                    Text(
                        text = when (job.kind) {
                            com.danielsapps.suite1337.core.worker.EditConversionKind.LIVE_STREAM_DVR ->
                                stringResource(R.string.edit_conv_dvr_current_track, job.activePath)
                            com.danielsapps.suite1337.core.worker.EditConversionKind.NEURAL_AUDIOBOOK_M4B,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.PDF_OCR_AND_SYNC,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.APP_BACKUP_RESTORE,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.SYSTEM_MAID,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.TELEPHONY_BACKUP_RESTORE,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.FIND_IN_FILES,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.WATCH_FOLDER_AUTOMATION,
                            com.danielsapps.suite1337.core.worker.EditConversionKind.FILE_EDIT_OR_CONVERSION ->
                                job.activePath
                            else ->
                                stringResource(R.string.recursive_thumbs_active_folder, job.activePath)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = if (isPlainDetail) {
                            TextOverflow.Ellipsis
                        } else TextOverflow.StartEllipsis
                    )
                }
                if (job.state.isIncomplete || job.state == EditConversionJobState.COMPLETED) {
                    LinearProgressIndicator(
                        progress = { (job.percent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(
                            R.string.edit_conversion_percent_progress,
                            job.percent,
                            EditConversionJobText.activeTelemetryLine(res, job)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                EditConversionJobText.speedAndEta(res, job)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (job.state == EditConversionJobState.DELAYED) {
                EditConversionJobText.delayLabel(res, job)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            job.errorDetail?.takeIf { job.state == EditConversionJobState.FAILED }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (job.canPause) {
                    OutlinedButton(onClick = onPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(
                            text = stringResource(R.string.thumb_queue_action_pause),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (job.canResume) {
                    OutlinedButton(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(
                            text = stringResource(R.string.edit_conversion_action_resume),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (job.showRunNext) {
                    OutlinedButton(
                        onClick = onRunNext,
                        enabled = job.canRunNext,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.thumb_queue_action_run_next),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (job.canRetry) {
                    OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(
                            text = stringResource(R.string.edit_conversion_action_retry),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (job.canCancel) {
                    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(
                            text = stringResource(R.string.edit_conversion_action_cancel),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
