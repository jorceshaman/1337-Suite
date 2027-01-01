package com.danielsapps.suite1337.ui.explorer.diff

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.diff.FolderDiffEntry
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffActionDirection
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffFilter
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffStatus
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffVerification
import com.danielsapps.suite1337.ui.components.AppTopBar

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderVisualDiffScreen(
    viewModel: FolderVisualDiffViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.diff_screen_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = viewModel::swapSides, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = stringResource(R.string.diff_swap_cd))
                    }
                    IconButton(onClick = viewModel::runCompare, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.diff_run_btn))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        OutlinedTextField(
                            value = state.left.path,
                            onValueChange = viewModel::updateLeftPath,
                            label = {
                                Text(
                                    if (state.summary.leftIsArchive) {
                                        "${stringResource(R.string.diff_side_left)} • ${stringResource(R.string.diff_badge_archive_ro)}"
                                    } else stringResource(R.string.diff_side_left)
                                )
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = state.right.path,
                            onValueChange = viewModel::updateRightPath,
                            label = {
                                Text(
                                    if (state.summary.rightIsArchive) {
                                        "${stringResource(R.string.diff_side_right)} • ${stringResource(R.string.diff_badge_archive_ro)}"
                                    } else stringResource(R.string.diff_side_right)
                                )
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = viewModel::runCompare,
                            enabled = !state.isScanning && !state.isCopying,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.diff_run_btn)) }
                        OutlinedButton(
                            onClick = { viewModel.executeAction(VisualDiffActionDirection.COPY_LEFT_TO_RIGHT) },
                            enabled = !state.isScanning && !state.isCopying && !state.summary.rightIsArchive,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.diff_action_copy_lr)) }
                        OutlinedButton(
                            onClick = { viewModel.executeAction(VisualDiffActionDirection.COPY_RIGHT_TO_LEFT) },
                            enabled = !state.isScanning && !state.isCopying && !state.summary.leftIsArchive,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.diff_action_copy_rl)) }
                        OutlinedButton(
                            onClick = { viewModel.executeAction(VisualDiffActionDirection.SYNC_MISSING_AND_MODIFIED) },
                            enabled = !state.isScanning && !state.isCopying && !state.summary.leftIsArchive && !state.summary.rightIsArchive,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.diff_action_sync_missing_mod)) }
                    }
                }
            }

            if (state.isScanning || state.isCopying) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.diff_scanning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            state.errorText?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = err.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = state.filter == VisualDiffFilter.ALL,
                    onClick = { viewModel.setFilter(VisualDiffFilter.ALL) },
                    label = { Text(stringResource(R.string.diff_filter_all)) }
                )
                FilterChip(
                    selected = state.filter == VisualDiffFilter.ONLY_LEFT,
                    onClick = { viewModel.setFilter(VisualDiffFilter.ONLY_LEFT) },
                    label = { Text(stringResource(R.string.diff_filter_only_left, state.summary.onlyLeftCount)) }
                )
                FilterChip(
                    selected = state.filter == VisualDiffFilter.ONLY_RIGHT,
                    onClick = { viewModel.setFilter(VisualDiffFilter.ONLY_RIGHT) },
                    label = { Text(stringResource(R.string.diff_filter_only_right, state.summary.onlyRightCount)) }
                )
                FilterChip(
                    selected = state.filter == VisualDiffFilter.MODIFIED,
                    onClick = { viewModel.setFilter(VisualDiffFilter.MODIFIED) },
                    label = { Text(stringResource(R.string.diff_filter_modified, state.summary.modifiedCount)) }
                )
                FilterChip(
                    selected = state.filter == VisualDiffFilter.IDENTICAL,
                    onClick = { viewModel.setFilter(VisualDiffFilter.IDENTICAL) },
                    label = { Text(stringResource(R.string.diff_filter_identical, state.summary.identicalCount)) }
                )
            }

            val items = state.filteredEntries
            if (items.isEmpty() && !state.isScanning) {
                Text(
                    text = stringResource(R.string.diff_empty_state),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(items, key = { it.relativePath }) { entry ->
                        DiffEntryRow(
                            entry = entry,
                            selected = entry.relativePath in state.selectedPaths,
                            onToggle = { viewModel.toggleSelection(entry.relativePath) },
                            formatSize = { Formatter.formatShortFileSize(context, it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffEntryRow(
    entry: FolderDiffEntry,
    selected: Boolean,
    onToggle: () -> Unit,
    formatSize: (Long) -> String
) {
    val badgeColor = when (entry.status) {
        VisualDiffStatus.ONLY_LEFT -> Color(0xFF0288D1)
        VisualDiffStatus.ONLY_RIGHT -> Color(0xFF7B1FA2)
        VisualDiffStatus.MODIFIED -> Color(0xFFE65100)
        VisualDiffStatus.IDENTICAL -> Color(0xFF2E7D32)
    }
    val statusLabel = when (entry.status) {
        VisualDiffStatus.ONLY_LEFT -> "L"
        VisualDiffStatus.ONLY_RIGHT -> "R"
        VisualDiffStatus.MODIFIED -> "~"
        VisualDiffStatus.IDENTICAL -> "="
    }
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = selected, onCheckedChange = { onToggle() })
            Surface(color = badgeColor, shape = RoundedCornerShape(6.dp)) {
                Text(
                    text = statusLabel,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = entry.relativePath,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    val leftSz = entry.leftSizeBytes?.let(formatSize) ?: "—"
                    val rightSz = entry.rightSizeBytes?.let(formatSize) ?: "—"
                    Text(
                        text = "$leftSz  ⇄  $rightSz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (entry.verification == VisualDiffVerification.CACHED_HASH_FILE) {
                        Text(
                            text = stringResource(R.string.diff_badge_cached_hash),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (entry.verification == VisualDiffVerification.LIVE_TWO_TIER_SHA256) {
                        Text(
                            text = stringResource(R.string.diff_badge_hash_verified),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
