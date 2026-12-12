package com.danielsapps.suite1337.ui.explorer

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.thumbs.MappedThumbSourceFolder
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressState
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbInspectionInfo
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOverviewStats
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.gallery.AlbumTransferAction
import com.danielsapps.suite1337.ui.gallery.UniversalStorageFolderPickerSheet
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Inspector bottom sheet opened when tapping any mirrored `thumbs.1337db` file in `ExplorerScreen`.
 * Shows mapped source folder, entry count, DB file size, dead/reclaimable bytes, and actions to
 * open the source folder, compact the database, or delete it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ThumbsDbInspectorSheet(
    dbFile: File,
    mirroredThumbDbStore: MirroredThumbDbStore,
    liveProgress: ExplorerThumbnailProgressState? = null,
    onStopProgress: () -> Unit = {},
    onOpenSourceFolder: (MappedThumbSourceFolder) -> Unit,
    onDatabaseChanged: (deleted: Boolean) -> Unit,
    onDismiss: () -> Unit,
    thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner? = null,
    onOpenEditsConversionsQueue: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var info by remember(dbFile.absolutePath) { mutableStateOf<ThumbsDbInspectionInfo?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    val numFmt = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }

    LaunchedEffect(dbFile.absolutePath) {
        info = withContext(Dispatchers.IO) { mirroredThumbDbStore.inspectDatabase(dbFile) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.thumbs_db_inspector_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = info?.formatVersion ?: "1337PK02 v2",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (busy || info == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Live sweep progress when this sheet is opened while the folder is still generating thumbnails.
            if (liveProgress != null && liveProgress.isVisible) {
                ExplorerThumbnailProgressStrip(state = liveProgress, onStop = onStopProgress)
            }

            val snap = info
            if (snap != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_mapped_source),
                            value = snap.mappedSource?.displayPath
                                ?: stringResource(R.string.thumbs_db_source_unknown),
                            monospace = true
                        )
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_file_path),
                            value = snap.dbFilePath,
                            monospace = true
                        )
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_entry_count),
                            value = numFmt.format(snap.entryCount)
                        )
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_file_size),
                            value = "${Formatter.formatFileSize(context, snap.dbSizeBytes)} (${numFmt.format(snap.dbSizeBytes)} B)"
                        )
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_dead_bytes),
                            value = Formatter.formatFileSize(context, snap.deadBytes)
                        )
                        if (snap.hashFileExists) {
                            HorizontalDivider()
                            InspectorFieldRow(
                                label = stringResource(R.string.thumbs_db_hash_file_label),
                                value = stringResource(
                                    R.string.thumbs_db_hash_file_stats_value,
                                    numFmt.format(snap.fullHashCount),
                                    numFmt.format(snap.sampleOnlyHashCount),
                                    Formatter.formatFileSize(context, snap.hashFileSizeBytes),
                                )
                            )
                        }
                    }
                }

                statusText?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    snap.mappedSource?.let { src ->
                        Button(
                            onClick = { onDismiss(); onOpenSourceFolder(src) },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.thumbs_db_action_open_source),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            busy = true
                            scope.launch {
                                if (thumbsDbOrphanPruner != null) {
                                    val sum = thumbsDbOrphanPruner.pruneAndCompactSingleDatabase(dbFile, forceCompactAnyDeadBytes = true)
                                    info = withContext(Dispatchers.IO) { mirroredThumbDbStore.inspectDatabase(dbFile) }
                                    statusText = formatGlobalPruneSummary(context, resources, sum)
                                    onDatabaseChanged(sum.orphanDatabasesDeleted > 0)
                                } else {
                                    val updated = mirroredThumbDbStore.compactDatabase(dbFile)
                                    info = updated
                                    statusText = resources.getString(R.string.thumbs_db_compacted_toast)
                                    onDatabaseChanged(false)
                                }
                                busy = false
                            }
                        },
                        enabled = !busy && (snap.exists || snap.hashFileExists),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(
                                if (thumbsDbOrphanPruner != null) R.string.thumbs_db_prune_compact_both_btn
                                else R.string.thumbs_db_action_compact
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (thumbsDbOrphanPruner != null) {
                        OutlinedButton(
                            onClick = {
                                busy = true
                                scope.launch {
                                    val sum = runCatching {
                                        thumbsDbOrphanPruner.pruneMissingAndCompactAll { done, total, _ ->
                                            statusText = resources.getString(R.string.thumbs_db_pruning_progress, done, total)
                                        }
                                    }.getOrNull()
                                    if (sum != null) {
                                        info = withContext(Dispatchers.IO) { mirroredThumbDbStore.inspectDatabase(dbFile) }
                                        statusText = formatGlobalPruneSummary(context, resources, sum)
                                        onDatabaseChanged(sum.orphanDatabasesDeleted > 0)
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.thumbs_db_prune_compact_all_btn),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { showDeleteConfirm = true },
                        enabled = !busy && (snap.exists || snap.hashFileExists),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.thumbs_db_action_delete_both),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.thumbs_db_delete_confirm_title)) },
            text = { Text(stringResource(R.string.thumbs_db_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        busy = true
                        scope.launch {
                            mirroredThumbDbStore.deleteDatabase(dbFile)
                            busy = false
                            onDatabaseChanged(true)
                            onDismiss()
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(R.string.thumbs_db_action_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

/**
 * Explorer `⋮ → Thumbnail Databases…` management sheet showing the chosen Thumbnails Root Folder,
 * per-branch usage (`Local`, `SMB`, etc.), `Show Thumbnails` toggle, folder picker + 1-tap
 * migration, and subtree / clear-all deletion.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ThumbnailDatabasesOverviewSheet(
    mirroredThumbDbStore: MirroredThumbDbStore,
    thumbnailsRootPath: String,
    showThumbnails: Boolean,
    onSetShowThumbnails: (Boolean) -> Unit,
    onBrowseRootInExplorer: (String) -> Unit,
    onRootMigrated: (String) -> Unit,
    onDismiss: () -> Unit,
    onPreGenerateCurrentFolder: (() -> Unit)? = null,
    thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner? = null,
    onOpenEditsConversionsQueue: (() -> Unit)? = null,
    generateHashesWithThumbnails: Boolean = false,
    thumbHashScopeMode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode.ALL_READABLE_FILES,
    thumbHashFullReadThreshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
    onSetGenerateHashesWithThumbnails: ((Boolean) -> Unit)? = null,
    onSetThumbHashScopeMode: ((com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) -> Unit)? = null,
    onSetThumbHashFullReadThreshold: ((com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var stats by remember { mutableStateOf<ThumbsDbOverviewStats?>(null) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var showFolderPicker by remember { mutableStateOf(false) }
    var confirmDeleteDir by remember { mutableStateOf<Pair<String, File>?>(null) }

    suspend fun reloadStats() {
        stats = withContext(Dispatchers.IO) { mirroredThumbDbStore.computeOverviewStats() }
    }

    LaunchedEffect(thumbnailsRootPath) { reloadStats() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.thumbs_db_manager_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.explorer_show_thumbnails),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = showThumbnails, onCheckedChange = onSetShowThumbnails)
            }

            if (onSetGenerateHashesWithThumbnails != null &&
                onSetThumbHashScopeMode != null &&
                onSetThumbHashFullReadThreshold != null
            ) {
                com.danielsapps.suite1337.ui.settings.components.ThumbHashSettingsControls(
                    enabled = generateHashesWithThumbnails,
                    scopeMode = thumbHashScopeMode,
                    fullReadThreshold = thumbHashFullReadThreshold,
                    onSetEnabled = onSetGenerateHashesWithThumbnails,
                    onSetScopeMode = onSetThumbHashScopeMode,
                    onSetFullReadThreshold = onSetThumbHashFullReadThreshold,
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InspectorFieldRow(
                        label = stringResource(R.string.thumbs_db_root_folder_label),
                        value = stats?.rootPath ?: thumbnailsRootPath,
                        monospace = true
                    )
                    val cur = stats
                    if (cur != null) {
                        InspectorFieldRow(
                            label = stringResource(R.string.thumbs_db_total_usage_label),
                            value = stringResource(
                                R.string.thumbs_db_total_usage_value,
                                cur.totalDatabases,
                                Formatter.formatFileSize(context, cur.totalBytes)
                            )
                        )
                        if (cur.totalHashFiles > 0) {
                            InspectorFieldRow(
                                label = stringResource(R.string.thumbs_db_total_hashes_label),
                                value = stringResource(
                                    R.string.thumbs_db_total_hashes_value,
                                    cur.totalHashFiles,
                                    cur.totalFullHashes,
                                    cur.totalSampleOnlyHashes,
                                    Formatter.formatFileSize(context, cur.totalHashBytes),
                                )
                            )
                        }
                    }
                }
            }

            if (busy || stats == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            statusText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (thumbsDbOrphanPruner != null) {
                    Button(
                        onClick = {
                            busy = true
                            scope.launch {
                                val sum = runCatching {
                                    thumbsDbOrphanPruner.pruneMissingAndCompactAll { done, total, _ ->
                                        statusText = resources.getString(R.string.thumbs_db_pruning_progress, done, total)
                                    }
                                }.getOrNull()
                                if (sum != null) {
                                    statusText = formatGlobalPruneSummary(context, resources, sum)
                                }
                                reloadStats()
                                busy = false
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.thumbs_db_prune_compact_all_btn),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (onOpenEditsConversionsQueue != null) {
                        OutlinedButton(
                            onClick = { onDismiss(); onOpenEditsConversionsQueue() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.thumb_queue_action_view_queue), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Button(
                    onClick = { showFolderPicker = true },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Storage, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.thumbs_db_action_change_root), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        val path = stats?.rootPath ?: mirroredThumbDbStore.resolveEffectiveRootDir().absolutePath
                        onDismiss()
                        onBrowseRootInExplorer(path)
                    },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.thumbs_db_action_browse_root), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onPreGenerateCurrentFolder != null) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onPreGenerateCurrentFolder()
                        },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.thumbs_db_action_pregenerate_folder),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val res = mirroredThumbDbStore.migrateToNewRoot(File(AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH))
                            res.onSuccess { count ->
                                onRootMigrated(AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH)
                                statusText = resources.getString(R.string.thumbs_db_migrated_toast, count)
                            }.onFailure { err ->
                                statusText = err.message ?: err.javaClass.simpleName
                            }
                            reloadStats()
                            busy = false
                        }
                    },
                    enabled = !busy && thumbnailsRootPath != AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.thumbs_db_action_reset_root), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            val branchList = stats?.branches.orEmpty()
            if (branchList.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.thumbs_db_branches_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                branchList.forEach { branch ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(branch.branchName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = stringResource(
                                        R.string.thumbs_db_total_usage_value,
                                        branch.databaseCount,
                                        Formatter.formatFileSize(context, branch.totalBytes)
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = { confirmDeleteDir = branch.branchName to File(branch.directoryPath) },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(R.string.thumbs_db_action_delete_branch),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFolderPicker) {
        UniversalStorageFolderPickerSheet(
            action = AlbumTransferAction.COPY,
            itemCount = 0,
            mountRegistry = null,
            initialShowHidden = false,
            onSelectDestination = { dest ->
                showFolderPicker = false
                if (dest is TransferDestination.LocalDirectory) {
                    busy = true
                    scope.launch {
                        val res = mirroredThumbDbStore.migrateToNewRoot(dest.directory)
                        res.onSuccess { count ->
                            onRootMigrated(dest.directory.absolutePath)
                            statusText = resources.getString(R.string.thumbs_db_migrated_toast, count)
                        }.onFailure { err ->
                            statusText = err.message ?: err.javaClass.simpleName
                        }
                        reloadStats()
                        busy = false
                    }
                }
            },
            onDismiss = { showFolderPicker = false }
        )
    }

    confirmDeleteDir?.let { (label, dir) ->
        AlertDialog(
            onDismissRequest = { confirmDeleteDir = null },
            title = { Text(stringResource(R.string.thumbs_db_delete_branch_title, label)) },
            text = { Text(stringResource(R.string.thumbs_db_delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteDir = null
                        busy = true
                        scope.launch {
                            mirroredThumbDbStore.deleteSubtree(dir)
                            reloadStats()
                            busy = false
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.thumbs_db_action_delete_branch), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteDir = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

private fun formatGlobalPruneSummary(
    context: android.content.Context,
    resources: android.content.res.Resources,
    sum: com.danielsapps.suite1337.core.explorer.thumbs.GlobalThumbsPruneSummary
): String {
    val reclaimedText = Formatter.formatFileSize(context, sum.bytesReclaimed)
    return if (sum.skippedOfflineDatabases > 0) {
        resources.getString(
            R.string.thumbs_db_prune_summary_with_offline,
            sum.entriesPruned,
            sum.orphanDatabasesDeleted,
            sum.databasesCompacted,
            reclaimedText,
            sum.skippedOfflineDatabases
        )
    } else {
        resources.getString(
            R.string.thumbs_db_prune_summary,
            sum.entriesPruned,
            sum.orphanDatabasesDeleted,
            sum.databasesCompacted,
            reclaimedText
        )
    }
}

@Composable
private fun InspectorFieldRow(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        CompositionLocalProvider(
            LocalLayoutDirection provides if (monospace) LayoutDirection.Ltr else LocalLayoutDirection.current
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
                ),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
