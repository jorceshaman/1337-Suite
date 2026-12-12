package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.settings.AppFeature
import java.util.Locale

internal val RootExplorerSkyBlue = Color(0xFF29B6F6)
internal val RootExplorerFabBlue = Color(0xFF0288D1)
internal val RootExplorerAmoledBlack = Color(0xFF000000)

@Composable
internal fun rootExplorerChromeBackground(): Color {
    return if (MaterialTheme.colorScheme.background.red < 0.25f || isSystemInDarkTheme()) {
        RootExplorerAmoledBlack
    } else {
        MaterialTheme.colorScheme.surface
    }
}

@Composable
fun RootExplorerTopBar(
    state: ExplorerUiState,
    activeTab: ExplorerTabState?,
    activeMount: ExplorerMount?,
    activeRemoteHostOrDisplay: String?,
    activeTransfersBadgeCount: Int,
    isDualPane: Boolean,
    onOpenDrawer: () -> Unit,
    onNavigateToAncestor: (String) -> Unit,
    onCopyFullPath: (String) -> Unit,
    onGoHome: () -> Unit,
    onOpenBookmarksAndStorage: () -> Unit,
    onToggleSearch: () -> Unit,
    onSetSortField: (ExplorerSortField) -> Unit,
    onToggleFoldersFirst: () -> Unit,
    onSetViewMode: (ExplorerViewMode) -> Unit,
    onToggleHidden: () -> Unit,
    onRefresh: () -> Unit,
    onOpenTransfersAndConversions: () -> Unit,
    onOpenPreferences: () -> Unit,
    onToggleDualPane: () -> Unit,
    onOpenCryptomatorVaults: (() -> Unit)?,
    onOpenStorageTreemap: (() -> Unit)?,
    onOpenHostLan: (() -> Unit)?,
    onCycleRemoteThumbMode: (() -> Unit)?,
    onOpenThumbnailDatabases: (() -> Unit)? = null,
    /** Opens the recursive launch sheet for the folder currently open in the active tab. */
    onGenerateRecursiveThumbnailsCurrentFolder: (() -> Unit)? = null,
    canIncludeCurrentFolderInGallery: Boolean = false,
    isCurrentFolderInGallery: Boolean = false,
    onIncludeCurrentFolderInGallery: (() -> Unit)? = null,
    // Contextual multi-select actions
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onCopySelection: () -> Unit,
    onCutSelection: () -> Unit,
    onMoveToSelection: (() -> Unit)? = null,
    onCopyToSelection: (() -> Unit)? = null,
    onDeleteSelection: () -> Unit,
    onInstallSelectedApk: ((ExplorerNode) -> Unit)?,
    onArchiveSelection: () -> Unit,
    onConvertSelection: (() -> Unit)?,
    onRenameOrBatchRenameSelection: () -> Unit,
    onPermissionsSelection: ((ExplorerNode) -> Unit)?,
    onPropertiesSelection: ((ExplorerNode) -> Unit)?,
    onShareSelection: ((List<ExplorerNode>) -> Unit)?,
    onCompareTwoFiles: ((ExplorerNode, ExplorerNode) -> Unit)?,
    onMoreActionsForSingle: ((ExplorerNode) -> Unit)?,
    /** Non-null when thumbnails are on; invoked with the selected directories. */
    onGenerateRecursiveThumbnailsSelection: ((List<ExplorerNode>) -> Unit)? = null,
    onOpenInNewTabSingle: ((ExplorerNode) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val chromeBg = rootExplorerChromeBackground()
    val contentColor = if (chromeBg == RootExplorerAmoledBlack) Color.White else MaterialTheme.colorScheme.onSurface
    val isReadOnly = activeMount?.isReadOnly == true

    Surface(color = chromeBg, contentColor = contentColor, modifier = modifier.fillMaxWidth()) {
        if (state.isSelectionMode) {
            ContextualSelectionTopBar(
                selectedNodes = state.selectedNodes.values.toList(),
                isReadOnly = isReadOnly,
                activeMount = activeMount,
                showArchive = state.settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS),
                showBatchRename = state.settings.isFeatureVisible(AppFeature.BATCH_RENAME),
                contentColor = contentColor,
                onClearSelection = onClearSelection,
                onSelectAll = onSelectAll,
                onCopy = onCopySelection,
                onCut = onCutSelection,
                onMoveTo = onMoveToSelection,
                onCopyTo = onCopyToSelection,
                onDelete = onDeleteSelection,
                onInstallApk = onInstallSelectedApk,
                onArchive = onArchiveSelection,
                onConvert = onConvertSelection,
                onRenameOrBatchRename = onRenameOrBatchRenameSelection,
                onPermissions = onPermissionsSelection,
                onProperties = onPropertiesSelection,
                onShare = onShareSelection,
                onCompareTwo = onCompareTwoFiles,
                onMoreSingle = onMoreActionsForSingle,
                onGenerateRecursiveThumbnails = onGenerateRecursiveThumbnailsSelection,
                onOpenInNewTabSingle = onOpenInNewTabSingle
            )
        } else {
            NormalBrowsingTopBar(
                state = state,
                activeTab = activeTab,
                activeMount = activeMount,
                activeRemoteHostOrDisplay = activeRemoteHostOrDisplay,
                activeTransfersBadgeCount = activeTransfersBadgeCount,
                isDualPane = isDualPane,
                contentColor = contentColor,
                onOpenDrawer = onOpenDrawer,
                onNavigateToAncestor = onNavigateToAncestor,
                onCopyFullPath = onCopyFullPath,
                onGoHome = onGoHome,
                onOpenBookmarksAndStorage = onOpenBookmarksAndStorage,
                onToggleSearch = onToggleSearch,
                onSetSortField = onSetSortField,
                onToggleFoldersFirst = onToggleFoldersFirst,
                onSetViewMode = onSetViewMode,
                onToggleHidden = onToggleHidden,
                onRefresh = onRefresh,
                onOpenTransfersAndConversions = onOpenTransfersAndConversions,
                onOpenPreferences = onOpenPreferences,
                onToggleDualPane = onToggleDualPane,
                onOpenCryptomatorVaults = onOpenCryptomatorVaults,
                onOpenStorageTreemap = onOpenStorageTreemap,
                onOpenHostLan = onOpenHostLan,
                onCycleRemoteThumbMode = onCycleRemoteThumbMode,
                onOpenThumbnailDatabases = onOpenThumbnailDatabases,
                onGenerateRecursiveThumbnailsCurrentFolder = onGenerateRecursiveThumbnailsCurrentFolder,
                canIncludeCurrentFolderInGallery = canIncludeCurrentFolderInGallery,
                isCurrentFolderInGallery = isCurrentFolderInGallery,
                onIncludeCurrentFolderInGallery = onIncludeCurrentFolderInGallery
            )
        }
    }
}

@Composable
private fun NormalBrowsingTopBar(
    state: ExplorerUiState,
    activeTab: ExplorerTabState?,
    activeMount: ExplorerMount?,
    activeRemoteHostOrDisplay: String?,
    activeTransfersBadgeCount: Int,
    isDualPane: Boolean,
    contentColor: Color,
    onOpenDrawer: () -> Unit,
    onNavigateToAncestor: (String) -> Unit,
    onCopyFullPath: (String) -> Unit,
    onGoHome: () -> Unit,
    onOpenBookmarksAndStorage: () -> Unit,
    onToggleSearch: () -> Unit,
    onSetSortField: (ExplorerSortField) -> Unit,
    onToggleFoldersFirst: () -> Unit,
    onSetViewMode: (ExplorerViewMode) -> Unit,
    onToggleHidden: () -> Unit,
    onRefresh: () -> Unit,
    onOpenTransfersAndConversions: () -> Unit,
    onOpenPreferences: () -> Unit,
    onToggleDualPane: () -> Unit,
    onOpenCryptomatorVaults: (() -> Unit)?,
    onOpenStorageTreemap: (() -> Unit)?,
    onOpenHostLan: (() -> Unit)?,
    onCycleRemoteThumbMode: (() -> Unit)?,
    onOpenThumbnailDatabases: (() -> Unit)? = null,
    onGenerateRecursiveThumbnailsCurrentFolder: (() -> Unit)? = null,
    canIncludeCurrentFolderInGallery: Boolean = false,
    isCurrentFolderInGallery: Boolean = false,
    onIncludeCurrentFolderInGallery: (() -> Unit)? = null
) {
    var showPathMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showSortSubMenu by remember { mutableStateOf(false) }
    var showViewModeSubMenu by remember { mutableStateOf(false) }

    val fullPath = remember(activeTab?.mountId, activeTab?.currentPath, activeMount, activeRemoteHostOrDisplay) {
        ExplorerHeaderFormatters.formatActiveDisplayPath(
            mountId = activeTab?.mountId,
            currentPath = activeTab?.currentPath ?: "/",
            mount = activeMount,
            remoteHostOrDisplay = activeRemoteHostOrDisplay
        )
    }
    val ancestors = remember(activeTab?.mountId, activeTab?.currentPath, activeMount, activeRemoteHostOrDisplay) {
        ExplorerHeaderFormatters.buildAncestorSegments(
            mountId = activeTab?.mountId,
            currentPath = activeTab?.currentPath ?: "/",
            mount = activeMount,
            remoteHostOrDisplay = activeRemoteHostOrDisplay
        )
    }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val pathStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        color = contentColor
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onOpenDrawer, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = stringResource(R.string.nav_open_drawer),
                tint = contentColor
            )
        }

        Box(modifier = Modifier.weight(1f)) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { showPathMenu = true }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                val maxWidthPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(32)
                val fitted = remember(fullPath, maxWidthPx, pathStyle) {
                    if (textMeasurer.measure(fullPath, style = pathStyle, maxLines = 1).size.width <= maxWidthPx) {
                        fullPath
                    } else {
                        var low = 4
                        var high = fullPath.length
                        var best = ExplorerHeaderFormatters.ellipsizeStartPath(fullPath, 4)
                        while (low <= high) {
                            val mid = (low + high) / 2
                            val candidate = ExplorerHeaderFormatters.ellipsizeStartPath(fullPath, mid)
                            val width = textMeasurer.measure(candidate, style = pathStyle, maxLines = 1).size.width
                            if (width <= maxWidthPx) {
                                best = candidate
                                low = mid + 1
                            } else {
                                high = mid - 1
                            }
                        }
                        best
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = fitted,
                        style = pathStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            DropdownMenu(expanded = showPathMenu, onDismissRequest = { showPathMenu = false }) {
                ancestors.forEachIndexed { idx, seg ->
                    val isCurrent = idx == ancestors.lastIndex
                    DropdownMenuItem(
                        text = {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = seg.label,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        trailingIcon = { if (isCurrent) Icon(Icons.Rounded.Check, contentDescription = null) },
                        onClick = {
                            showPathMenu = false
                            if (!isCurrent) onNavigateToAncestor(seg.navigationPath)
                        }
                    )
                }
                if (ancestors.isNotEmpty()) HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_menu_copy_full_path)) },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                    onClick = {
                        showPathMenu = false
                        onCopyFullPath(fullPath)
                    }
                )
            }
        }

        // Single trailing overflow button in normal browsing mode
        Box {
            IconButton(onClick = { showOverflowMenu = true }, modifier = Modifier.size(48.dp)) {
                Box {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.explorer_scr_more_options_cd),
                        tint = contentColor
                    )
                    if (activeTransfersBadgeCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .background(RootExplorerSkyBlue, RoundedCornerShape(4.dp))
                        )
                    }
                }
            }
            DropdownMenu(
                expanded = showOverflowMenu,
                onDismissRequest = {
                    showOverflowMenu = false
                    showSortSubMenu = false
                    showViewModeSubMenu = false
                }
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_quick_home)) },
                    leadingIcon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onGoHome() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_quick_bookmarks_storage)) },
                    leadingIcon = { Icon(Icons.Rounded.Bookmarks, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onOpenBookmarksAndStorage() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_scr_search_cd)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onToggleSearch() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_menu_sort_by)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null) },
                    onClick = { showOverflowMenu = false; showSortSubMenu = true }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_menu_view_mode)) },
                    leadingIcon = {
                        Icon(
                            if ((activeTab?.viewModeOverride ?: state.viewMode) == ExplorerViewMode.GRID) {
                                Icons.Rounded.GridView
                            } else Icons.AutoMirrored.Rounded.ViewList,
                            contentDescription = null
                        )
                    },
                    onClick = { showOverflowMenu = false; showViewModeSubMenu = true }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (state.effectiveShowHidden) R.string.explorer_scr_menu_hide_hidden
                                else R.string.explorer_scr_menu_show_hidden
                            )
                        )
                    },
                    leadingIcon = {
                        Icon(
                            if (state.effectiveShowHidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = null
                        )
                    },
                    trailingIcon = { if (state.effectiveShowHidden) Icon(Icons.Rounded.Check, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onToggleHidden() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_scr_menu_refresh)) },
                    leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onRefresh() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_menu_transfers_conversions)) },
                    leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null) },
                    trailingIcon = {
                        if (activeTransfersBadgeCount > 0) {
                            Badge { Text(activeTransfersBadgeCount.toString()) }
                        }
                    },
                    onClick = { showOverflowMenu = false; onOpenTransfersAndConversions() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_quick_preferences)) },
                    leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onOpenPreferences() }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (isDualPane) R.string.explorer_scr_menu_single_pane
                                else R.string.explorer_scr_menu_dual_pane
                            )
                        )
                    },
                    leadingIcon = { Icon(Icons.Rounded.Splitscreen, contentDescription = null) },
                    onClick = { showOverflowMenu = false; onToggleDualPane() }
                )
                onOpenCryptomatorVaults?.let { open ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.cryptomator_menu_open_vaults)) },
                        leadingIcon = { Icon(Icons.Rounded.EnhancedEncryption, contentDescription = null) },
                        onClick = { showOverflowMenu = false; open() }
                    )
                }
                onOpenStorageTreemap?.let { open ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.treemap_menu_open)) },
                        leadingIcon = { Icon(Icons.Rounded.PieChart, contentDescription = null) },
                        onClick = { showOverflowMenu = false; open() }
                    )
                }
                onOpenHostLan?.let { open ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_scr_menu_host_lan)) },
                        leadingIcon = { Icon(Icons.Rounded.WifiTethering, contentDescription = null) },
                        onClick = { showOverflowMenu = false; open() }
                    )
                }
                onCycleRemoteThumbMode?.let { toggle ->
                    val thumbsOn = state.settings.explorerShowThumbnails
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_show_thumbnails)) },
                        leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                        trailingIcon = { if (thumbsOn) Icon(Icons.Rounded.Check, contentDescription = null) },
                        onClick = { showOverflowMenu = false; toggle() }
                    )
                }
                onOpenThumbnailDatabases?.let { open ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.thumbs_db_menu_item)) },
                        leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                        onClick = { showOverflowMenu = false; open() }
                    )
                }
                onGenerateRecursiveThumbnailsCurrentFolder?.let { generate ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.recursive_thumbs_menu_current_folder)) },
                        leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                        onClick = { showOverflowMenu = false; generate() }
                    )
                }
                if (canIncludeCurrentFolderInGallery && onIncludeCurrentFolderInGallery != null) {
                    val labelRes = if (isCurrentFolderInGallery) R.string.explorer_action_gallery_settings_remove else R.string.explorer_action_include_this_folder_in_gallery
                    DropdownMenuItem(
                        text = { Text(stringResource(labelRes)) },
                        leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                        onClick = { showOverflowMenu = false; onIncludeCurrentFolderInGallery() }
                    )
                }
            }

            DropdownMenu(expanded = showSortSubMenu, onDismissRequest = { showSortSubMenu = false }) {
                ExplorerSortField.entries.forEach { field ->
                    val selected = state.sortConfig.field == field
                    val fieldLabel = stringResource(field.labelRes)
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (selected) {
                                    stringResource(
                                        if (state.sortConfig.ascending) R.string.explorer_scr_sort_asc
                                        else R.string.explorer_scr_sort_desc,
                                        fieldLabel
                                    )
                                } else fieldLabel
                            )
                        },
                        trailingIcon = { if (selected) Icon(Icons.Rounded.Check, contentDescription = null) },
                        onClick = { showSortSubMenu = false; onSetSortField(field) }
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_scr_folders_first)) },
                    trailingIcon = { if (state.sortConfig.foldersFirst) Icon(Icons.Rounded.Check, contentDescription = null) },
                    onClick = { showSortSubMenu = false; onToggleFoldersFirst() }
                )
            }

            DropdownMenu(expanded = showViewModeSubMenu, onDismissRequest = { showViewModeSubMenu = false }) {
                ExplorerViewMode.entries.forEach { mode ->
                    val current = (activeTab?.viewModeOverride ?: state.viewMode) == mode
                    DropdownMenuItem(
                        text = { Text(stringResource(mode.labelRes)) },
                        leadingIcon = {
                            Icon(
                                if (mode == ExplorerViewMode.GRID) Icons.Rounded.GridView
                                else Icons.AutoMirrored.Rounded.ViewList,
                                contentDescription = null
                            )
                        },
                        trailingIcon = { if (current) Icon(Icons.Rounded.Check, contentDescription = null) },
                        onClick = { showViewModeSubMenu = false; onSetViewMode(mode) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ContextualSelectionTopBar(
    selectedNodes: List<ExplorerNode>,
    isReadOnly: Boolean,
    activeMount: ExplorerMount?,
    showArchive: Boolean,
    showBatchRename: Boolean,
    contentColor: Color,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onMoveTo: (() -> Unit)? = null,
    onCopyTo: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onInstallApk: ((ExplorerNode) -> Unit)?,
    onArchive: () -> Unit,
    onConvert: (() -> Unit)?,
    onRenameOrBatchRename: () -> Unit,
    onPermissions: ((ExplorerNode) -> Unit)?,
    onProperties: ((ExplorerNode) -> Unit)?,
    onShare: ((List<ExplorerNode>) -> Unit)?,
    onCompareTwo: ((ExplorerNode, ExplorerNode) -> Unit)?,
    onMoreSingle: ((ExplorerNode) -> Unit)?,
    onGenerateRecursiveThumbnails: ((List<ExplorerNode>) -> Unit)? = null,
    onOpenInNewTabSingle: ((ExplorerNode) -> Unit)? = null
) {
    var showSelectionMenu by remember { mutableStateOf(false) }
    val single = selectedNodes.singleOrNull()
    val canPosix = single != null && (
        single.providerType == ExplorerProviderType.LOCAL_DIRECT ||
            single.providerType == ExplorerProviderType.SHIZUKU ||
            single.providerType == ExplorerProviderType.ROOT ||
            single.providerType == ExplorerProviderType.SFTP
        )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClearSelection, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.explorer_scr_clear_selection_cd), tint = contentColor)
        }
        Text(
            text = pluralStringResource(R.plurals.explorer_scr_selected_count, selectedNodes.size, selectedNodes.size),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onCopy, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.explorer_scr_copy_selected_cd), tint = contentColor)
        }
        if (!isReadOnly) {
            IconButton(onClick = onCut, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.ContentCut, contentDescription = stringResource(R.string.explorer_scr_cut_selected_cd), tint = contentColor)
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.explorer_scr_delete_selected_cd), tint = contentColor)
            }
        }
        IconButton(onClick = onSelectAll, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.explorer_scr_select_all_cd), tint = contentColor)
        }
        Box {
            IconButton(onClick = { showSelectionMenu = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.explorer_scr_more_options_cd), tint = contentColor)
            }
            DropdownMenu(expanded = showSelectionMenu, onDismissRequest = { showSelectionMenu = false }) {
                if (!isReadOnly && onMoveTo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_action_move_to)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onMoveTo() }
                    )
                }
                if (onCopyTo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_action_copy_to)) },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onCopyTo() }
                    )
                }
                if (single != null && single.isAndroidInstallablePackage && onInstallApk != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_install_apk)) },
                        leadingIcon = { Icon(Icons.Rounded.Android, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onInstallApk(single) }
                    )
                }
                if (showArchive && (!isReadOnly || activeMount?.providerType == ExplorerProviderType.ARCHIVE)) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (activeMount?.providerType == ExplorerProviderType.ARCHIVE) {
                                        R.string.explorer_scr_extract_selected_cd
                                    } else R.string.explorer_new_archive
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.FolderZip, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onArchive() }
                    )
                }
                if (onConvert != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onConvert() }
                    )
                }
                if (!isReadOnly && (selectedNodes.size == 1 || showBatchRename)) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (selectedNodes.size == 1) R.string.explorer_dlg_rename
                                    else R.string.explorer_scr_batch_rename_cd
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onRenameOrBatchRename() }
                    )
                }
                if (selectedNodes.size == 2 && selectedNodes.all { !it.isDirectory } && onCompareTwo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.diff_menu_compare_two_files)) },
                        leadingIcon = { Icon(Icons.Rounded.CompareArrows, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onCompareTwo(selectedNodes[1], selectedNodes[0]) }
                    )
                }
                if (canPosix && onPermissions != null && single != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_dlg_permissions)) },
                        leadingIcon = { Icon(Icons.Rounded.Security, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onPermissions(single) }
                    )
                }
                if (single != null && onProperties != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_install_prop_menu)) },
                        leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onProperties(single) }
                    )
                }
                if (onShare != null && selectedNodes.isNotEmpty() && selectedNodes.all { !it.isDirectory }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_share)) },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onShare(selectedNodes) }
                    )
                }
                if (onGenerateRecursiveThumbnails != null) {
                    val dirs = selectedNodes.filter { it.isDirectory && it.name != ".." }
                    if (dirs.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.recursive_thumbs_action_subfolders)) },
                            leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                            onClick = { showSelectionMenu = false; onGenerateRecursiveThumbnails(dirs) }
                        )
                    }
                }
                if (single != null && single.isDirectory && single.name != ".." && onOpenInNewTabSingle != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_dlg_open_new_tab)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onOpenInNewTabSingle(single) }
                    )
                }
                if (single != null && onMoreSingle != null) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_more_actions)) },
                        onClick = { showSelectionMenu = false; onMoreSingle(single) }
                    )
                }
            }
        }
    }
}
