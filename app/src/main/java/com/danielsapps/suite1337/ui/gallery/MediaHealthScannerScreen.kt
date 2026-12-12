package com.danielsapps.suite1337.ui.gallery

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.app.Activity
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.danielsapps.suite1337.core.settings.AppFeature
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.CorruptedMediaFinding
import com.danielsapps.suite1337.core.gallery.DuplicateGroup
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.ui.components.AppTopBar

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaHealthScannerScreen(
    viewModel: MediaHealthScannerViewModel,
    imageLoader: ImageLoader,
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onRepairMediaUri: (Uri) -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var strategyMenuOpen by remember { mutableStateOf(false) }

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        viewModel.onSystemDeleteConfirmed(res.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(state.pendingDeleteIntentSender) {
        val sender = state.pendingDeleteIntentSender ?: return@LaunchedEffect
        deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.drawer_item_health_scanner),
                onBack = onNavigateBack,
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.common_settings)
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (state.selectedCount > 0) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pluralStringResource(R.plurals.gallery_selected_count, state.selectedCount, state.selectedCount),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(
                                    R.string.health_reclaim_line,
                                    Formatter.formatShortFileSize(context, state.selectedSavingsBytes),
                                    stringResource(
                                        if (state.settings.isRecycleBinActive) {
                                            R.string.common_move_to_recycle_bin
                                        } else {
                                            R.string.health_action_permanent_delete_label
                                        }
                                    )
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = viewModel::deleteSelected,
                            enabled = !state.isDeleting,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(
                                stringResource(
                                    if (state.settings.isRecycleBinActive) {
                                        R.string.common_move_to_recycle_bin
                                    } else {
                                        R.string.gallery_action_delete_short
                                    }
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Independent scan category toggles
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.health_categories_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = state.config.scanExactDuplicates,
                            onClick = { viewModel.setScanExact(!state.config.scanExactDuplicates) },
                            label = { Text(stringResource(R.string.health_cat_exact)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = state.config.scanSimilarPhotos,
                            onClick = { viewModel.setScanSimilar(!state.config.scanSimilarPhotos) },
                            label = { Text(stringResource(R.string.health_cat_similar)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = state.config.scanCorruptFiles,
                            onClick = { viewModel.setScanCorrupt(!state.config.scanCorruptFiles) },
                            label = { Text(stringResource(R.string.health_cat_corrupt)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }

                    if (state.config.scanCorruptFiles) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.health_deep_video_check),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            )
                            SuiteSwitch(
                                checked = state.config.deepCorruptVideoDecode,
                                onCheckedChange = viewModel::setDeepCorruptDecode
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = viewModel::startScan,
                            enabled = state.canStartScan,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.FindInPage, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(
                                stringResource(
                                    if (state.result == null) {
                                        R.string.health_action_start_scan
                                    } else {
                                        R.string.health_action_rescan
                                    }
                                )
                            )
                        }
                        if (state.isScanning) {
                            OutlinedButton(
                                onClick = viewModel::cancelScan,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    }

                    state.progress?.let { prog ->
                        LinearProgressIndicator(
                            progress = { prog.fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(
                                R.string.health_progress_line,
                                prog.stageText.asString(),
                                prog.processed,
                                prog.total
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Results view
            val result = state.result
            if (result != null) {
                // Auto-selection rule selector bar
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        OutlinedButton(
                            onClick = { strategyMenuOpen = true },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(
                                stringResource(R.string.health_rule_prefix, stringResource(state.strategy.labelRes)),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DropdownMenu(
                            expanded = strategyMenuOpen,
                            onDismissRequest = { strategyMenuOpen = false }
                        ) {
                            DuplicateSelectionStrategy.entries.forEach { strat ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(stringResource(strat.labelRes), fontWeight = FontWeight.SemiBold)
                                            Text(
                                                stringResource(strat.subtitleRes),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    onClick = {
                                        strategyMenuOpen = false
                                        viewModel.applySelectionStrategy(strat)
                                    }
                                )
                            }
                        }
                    }

                    if (state.settings.protectedBucketIds.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.health_protected_count,
                                    state.settings.protectedBucketIds.size,
                                    state.settings.protectedBucketIds.size
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                ScrollableTabRow(
                    selectedTabIndex = state.activeTab.ordinal,
                    edgePadding = 12.dp
                ) {
                    Tab(
                        selected = state.activeTab == HealthScannerTab.EXACT,
                        onClick = { viewModel.setActiveTab(HealthScannerTab.EXACT) },
                        text = {
                            Text(stringResource(R.string.health_tab_exact_count, result.exactDuplicateGroups.size))
                        }
                    )
                    Tab(
                        selected = state.activeTab == HealthScannerTab.SIMILAR,
                        onClick = { viewModel.setActiveTab(HealthScannerTab.SIMILAR) },
                        text = {
                            Text(stringResource(R.string.health_tab_similar_count, result.similarPhotoGroups.size))
                        }
                    )
                    Tab(
                        selected = state.activeTab == HealthScannerTab.CORRUPT,
                        onClick = { viewModel.setActiveTab(HealthScannerTab.CORRUPT) },
                        text = {
                            Text(stringResource(R.string.health_tab_corrupt_count, result.corruptedFiles.size))
                        }
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (state.activeTab) {
                        HealthScannerTab.EXACT -> {
                            if (result.exactDuplicateGroups.isEmpty()) {
                                item { EmptyTabMessage(stringResource(R.string.health_empty_exact)) }
                            } else {
                                items(result.exactDuplicateGroups, key = { it.groupId }) { group ->
                                    DuplicateGroupCard(
                                        group = group,
                                        selectedIds = state.selectedDeleteIds,
                                        protectedBucketIds = state.settings.protectedBucketIds,
                                        imageLoader = imageLoader,
                                        onToggleItem = viewModel::toggleSelectItem
                                    )
                                }
                            }
                        }
                        HealthScannerTab.SIMILAR -> {
                            if (result.similarPhotoGroups.isEmpty()) {
                                item { EmptyTabMessage(stringResource(R.string.health_empty_similar)) }
                            } else {
                                items(result.similarPhotoGroups, key = { it.groupId }) { group ->
                                    DuplicateGroupCard(
                                        group = group,
                                        selectedIds = state.selectedDeleteIds,
                                        protectedBucketIds = state.settings.protectedBucketIds,
                                        imageLoader = imageLoader,
                                        onToggleItem = viewModel::toggleSelectItem
                                    )
                                }
                            }
                        }
                        HealthScannerTab.CORRUPT -> {
                            if (result.corruptedFiles.isEmpty()) {
                                item { EmptyTabMessage(stringResource(R.string.health_empty_corrupt)) }
                            } else {
                                item {
                                    TextButton(
                                        onClick = viewModel::selectAllCorruptUnrecoverable,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.health_select_zero_byte))
                                    }
                                }
                                items(result.corruptedFiles, key = { it.item.id }) { finding ->
                                    CorruptFindingCard(
                                        finding = finding,
                                        isSelected = finding.item.id in state.selectedDeleteIds,
                                        isProtected = finding.item.bucketId in state.settings.protectedBucketIds,
                                        showRepairAction = finding.canAttemptRepair &&
                                            state.settings.isFeatureVisible(AppFeature.MEDIA_REPAIR),
                                        onToggleSelect = { viewModel.toggleSelectItem(finding.item) },
                                        onRepair = { onRepairMediaUri(finding.item.uri) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyTabMessage(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    selectedIds: Set<String>,
    protectedBucketIds: Set<String>,
    imageLoader: ImageLoader,
    onToggleItem: (GalleryMediaItem) -> Unit
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    R.string.health_group_title,
                    group.reasonText.asString(),
                    pluralStringResource(R.plurals.common_files_count, group.items.size, group.items.size)
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            group.items.forEach { item ->
                val isMarkedDelete = item.id in selectedIds
                val isProtected = item.bucketId in protectedBucketIds
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isMarkedDelete) {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)
                            }
                        )
                        .clickable { onToggleItem(item) }
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (isMarkedDelete) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (isMarkedDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AsyncImage(
                        model = item.uri,
                        imageLoader = imageLoader,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(item.bucketName)
                                append(" • ")
                                append(Formatter.formatShortFileSize(context, item.sizeBytes))
                                if (item.width > 0 && item.height > 0) {
                                    append(" • ${item.width}x${item.height}")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = stringResource(
                            when {
                                isProtected -> R.string.health_badge_protected
                                isMarkedDelete -> R.string.health_badge_delete
                                else -> R.string.health_badge_keep
                            }
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isProtected -> MaterialTheme.colorScheme.primary
                            isMarkedDelete -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.tertiary
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CorruptFindingCard(
    finding: CorruptedMediaFinding,
    isSelected: Boolean,
    isProtected: Boolean,
    showRepairAction: Boolean = finding.canAttemptRepair,
    onToggleSelect: () -> Unit,
    onRepair: () -> Unit
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleSelect() },
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = finding.item.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${stringResource(finding.severity.labelRes)} • ${finding.item.bucketName} • ${
                            Formatter.formatShortFileSize(context, finding.item.sizeBytes)
                        }",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (isProtected) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = stringResource(R.string.health_protected_folder_desc),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = finding.detailText.asString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (showRepairAction) {
                OutlinedButton(
                    onClick = onRepair,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.health_open_repair_tool))
                }
            }
        }
    }
}
