package com.danielsapps.suite1337.ui.explorer

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.resolveExplorerErrorCardActions

@Composable
internal fun DualPaneSwitcherBar(
    pane: ExplorerPane,
    isFocused: Boolean,
    tab: ExplorerTabState,
    allTabs: List<ExplorerTabState>,
    selectionCount: Int,
    onFocusPane: () -> Unit,
    onSelectPaneTab: (Int) -> Unit,
    onCopyToOppositePane: () -> Unit,
    onMoveToOppositePane: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    Surface(
        color = if (isFocused) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        onClick = onFocusPane
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                TextButton(onClick = { onFocusPane(); showMenu = true }) {
                    val sideLabel = stringResource(if (pane == ExplorerPane.LEFT) R.string.explorer_pane_left else R.string.explorer_pane_right)
                    Text(
                        text = stringResource(R.string.explorer_pane_side_title, sideLabel, tab.effectiveTitle),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Medium
                    )
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    allTabs.forEachIndexed { idx, candidate ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.explorer_pane_tab_item, idx + 1, candidate.effectiveTitle), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { showMenu = false; onSelectPaneTab(idx) }
                        )
                    }
                }
            }
            if (isFocused && selectionCount > 0) {
                OutlinedButton(onClick = onCopyToOppositePane, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(if (pane == ExplorerPane.LEFT) R.string.explorer_pane_copy_right else R.string.explorer_pane_copy_left), style = MaterialTheme.typography.labelSmall)
                }
                Button(onClick = onMoveToOppositePane, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(if (pane == ExplorerPane.LEFT) R.string.explorer_pane_move_right else R.string.explorer_pane_move_left), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveBannerRow(
    mountName: String,
    isFocused: Boolean,
    selectionCount: Int,
    onFocusPane: () -> Unit,
    onExtractArchive: (() -> Unit)?,
    onCloseArchive: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f), modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f, fill = false)) {
                Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.explorer_pane_archive_banner, mountName), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            onExtractArchive?.let { extract ->
                Button(onClick = { onFocusPane(); extract() }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isFocused && selectionCount > 0) stringResource(R.string.explorer_pane_extract_count, selectionCount) else stringResource(R.string.explorer_pane_extract_all), style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedButton(onClick = { onFocusPane(); onCloseArchive() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.posix_btn_close), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun EmptyFolderView(
    isSearch: Boolean,
    onFocusPane: () -> Unit,
    onCreateFolderClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize().padding(24.dp)
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(if (isSearch) Icons.Rounded.Search else Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(44.dp))
            Text(stringResource(if (isSearch) R.string.explorer_pane_empty_search else R.string.explorer_pane_empty_folder), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!isSearch) {
                OutlinedButton(onClick = { onFocusPane(); onCreateFolderClick() }) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.explorer_pane_btn_new_folder))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RestrictedScopedStorageBanner(
    folderName: String,
    hasShizukuMount: Boolean,
    hasRootMount: Boolean,
    onOpenViaShizuku: () -> Unit,
    onOpenViaRoot: () -> Unit,
    onMountSafClick: () -> Unit,
    onEnableAllFilesAccessClick: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text(stringResource(R.string.explorer_pane_restricted_title, folderName), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
                Text(stringResource(R.string.explorer_pane_restricted_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasShizukuMount) Button(onClick = onOpenViaShizuku, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_open_shizuku)) }
                    if (hasRootMount) Button(onClick = onOpenViaRoot, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_open_root)) }
                    Button(onClick = onMountSafClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_choose_folder)) }
                    OutlinedButton(onClick = onEnableAllFilesAccessClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_all_files)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExplorerErrorCard(
    tab: ExplorerTabState,
    mount: ExplorerMount?,
    content: ExplorerTabContentState,
    onFocusPane: () -> Unit,
    onRetryClick: () -> Unit,
    onAllowLocalNetworkClick: () -> Unit,
    onEditServerClick: (() -> Unit)?,
    onCopyTechnicalDetails: (String) -> Unit,
    onMountSafClick: () -> Unit
) {
    val errorActions = remember(tab.mountId, tab.currentPath, mount, content.errorMessage) {
        resolveExplorerErrorCardActions(tab.mountId, tab.currentPath, mount, content.errorMessage)
    }
    val technicalDetails = content.errorTechnicalDetails?.takeIf { it.isNotBlank() }
    var detailsExpanded by remember(tab.tabId, technicalDetails) { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.explorer_pane_error_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(content.errorMessage?.asString().orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                if (errorActions.isRemoteTab && technicalDetails != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { detailsExpanded = !detailsExpanded },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.explorer_pane_technical_details), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                        Icon(if (detailsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    }
                    AnimatedVisibility(visible = detailsExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.35f), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Text(technicalDetails, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onErrorContainer, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(10.dp))
                                }
                            }
                            OutlinedButton(onClick = { onCopyTechnicalDetails(technicalDetails) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.explorer_pane_btn_copy_details))
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (errorActions.showAllowLocalNetwork) {
                        Button(onClick = { onFocusPane(); onAllowLocalNetworkClick() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.action_allow_local_network))
                        }
                    }
                    if (errorActions.showRetry) Button(onClick = { onFocusPane(); onRetryClick() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_retry)) }
                    if (errorActions.showEditServer && onEditServerClick != null) OutlinedButton(onClick = { onFocusPane(); onEditServerClick() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_edit_server)) }
                    if (errorActions.showChooseSafFolder) OutlinedButton(onClick = onMountSafClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.explorer_pane_btn_choose_folder)) }
                }
            }
        }
    }
}
