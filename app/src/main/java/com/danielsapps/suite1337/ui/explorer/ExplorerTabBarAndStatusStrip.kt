package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import java.util.Locale

data class ExplorerAncestorSegment(
    val label: String,
    val navigationPath: String
)

/**
 * Pure-Kotlin / pure-JVM formatters for the Root Explorer-style single-line top bar path,
 * start/leading ellipsis, ancestor jump menu, uppercase tab labels, and `used / free, r/w` strip.
 */
object ExplorerHeaderFormatters {

    fun formatActiveDisplayPath(
        mountId: String?,
        currentPath: String,
        mount: ExplorerMount?,
        remoteHostOrDisplay: String? = null
    ): String {
        VirtualProtocolRoots.schemeForVirtualMountId(mountId)?.let { return it }
        val normalizedPath = ExplorerPathUtils.normalizePath(currentPath.ifBlank { "/" })
        if (mount == null || mount.providerType.isLocal) {
            return normalizedPath
        }
        val cleanHost = (remoteHostOrDisplay?.takeIf { it.isNotBlank() } ?: mount.displayName)
            .trim()
            .replace(Regex("^[a-zA-Z0-9+.-]+://"), "")
            .trimEnd('/')
        if (cleanHost.isBlank()) return normalizedPath
        return if (normalizedPath == "/") cleanHost else "$cleanHost$normalizedPath"
    }

    fun ellipsizeStartPath(fullPath: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (fullPath.length <= maxChars) return fullPath
        if (maxChars <= 3) return fullPath.takeLast(maxChars)
        return "...${fullPath.takeLast(maxChars - 3)}"
    }

    fun buildAncestorSegments(
        mountId: String?,
        currentPath: String,
        mount: ExplorerMount?,
        remoteHostOrDisplay: String? = null
    ): List<ExplorerAncestorSegment> {
        if (VirtualProtocolRoots.isVirtualMountId(mountId)) return emptyList()
        val normRoot = ExplorerPathUtils.normalizePath(mount?.rootPath ?: "/")
        val normCurrent = ExplorerPathUtils.normalizePath(currentPath.ifBlank { normRoot })
        val rootLabel = if (mount != null && !mount.providerType.isLocal) {
            (remoteHostOrDisplay?.takeIf { it.isNotBlank() } ?: mount.displayName)
                .trim()
                .replace(Regex("^[a-zA-Z0-9+.-]+://"), "")
                .trimEnd('/')
                .ifBlank { "/" }
        } else {
            normRoot
        }
        val crumbs = ExplorerPathUtils.buildBreadcrumbs(normRoot, rootLabel, normCurrent)
        return crumbs.map { ExplorerAncestorSegment(label = it.label, navigationPath = it.path) }
    }

    fun formatStorageCapacityGb(bytes: Long): String {
        val gb = bytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatStorageStatusReadout(
        usedBytes: Long,
        freeBytes: Long,
        isReadOnly: Boolean,
        includeRwFlag: Boolean = true
    ): String {
        val base = "${formatStorageCapacityGb(usedBytes)} used, ${formatStorageCapacityGb(freeBytes)} free"
        return if (includeRwFlag) {
            val mode = if (isReadOnly) "r/o" else "r/w"
            "$base, $mode"
        } else {
            base
        }
    }

    fun clampSelectedTabIndex(activeTabIndex: Int, tabCount: Int): Int =
        if (tabCount <= 0) 0 else activeTabIndex.coerceIn(0, tabCount - 1)

    fun canReadTabIndicatorPosition(safeSelectedIndex: Int, tabPositionsSize: Int): Boolean =
        tabPositionsSize > 0 && safeSelectedIndex in 0 until tabPositionsSize

    fun formatUppercaseTabTitle(title: String): String {
        val cleaned = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.stripNullsAndPercentZero(title)
        val decoded = if (cleaned.contains("%20", ignoreCase = true) || cleaned.contains("://")) {
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.decodeSingleUriSegment(cleaned)
        } else {
            cleaned
        }
        return decoded.trim().uppercase(Locale.getDefault())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RootExplorerUppercaseTabBar(
    tabs: List<ExplorerTabState>,
    activeTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    onRenameTab: (tabId: String, newTitle: String) -> Unit,
    onSetAsHome: () -> Unit,
    onDuplicateTab: (tabId: String) -> Unit,
    onMoveTabLeft: (tabId: String) -> Unit,
    onMoveTabRight: (tabId: String) -> Unit,
    onCloseTab: (Int) -> Unit,
    onCloseOtherTabs: (tabId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tabs.isEmpty()) return
    val safeActive = ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex, tabs.size)
    val bgColor = rootExplorerChromeBackground()
    val activeColor = if (bgColor == RootExplorerAmoledBlack) Color.White else MaterialTheme.colorScheme.onSurface
    val inactiveColor = activeColor.copy(alpha = 0.65f)
    var menuForTabId by remember { mutableStateOf<String?>(null) }
    var renameDialogTab by remember { mutableStateOf<ExplorerTabState?>(null) }

    renameDialogTab?.let { target ->
        var text by remember(target.tabId) { mutableStateOf(target.effectiveTitle) }
        AlertDialog(
            onDismissRequest = { renameDialogTab = null },
            title = { Text(stringResource(R.string.explorer_rename_tab_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(32) },
                    placeholder = { Text(stringResource(R.string.explorer_rename_tab_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onRenameTab(target.tabId, text); renameDialogTab = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.onboarding_btn_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { renameDialogTab = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onboarding_btn_cancel))
                }
            }
        )
    }

    val renderTabItem: @Composable (Int, ExplorerTabState) -> Unit = { idx, tab ->
        val isSelected = idx == safeActive
        Box {
            Tab(
                selected = isSelected,
                onClick = { if (isSelected) menuForTabId = tab.tabId else onSelectTab(idx) },
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .combinedClickable(
                        onClick = { if (isSelected) menuForTabId = tab.tabId else onSelectTab(idx) },
                        onLongClick = { menuForTabId = tab.tabId }
                    ),
                text = {
                    Text(
                        text = ExplorerHeaderFormatters.formatUppercaseTabTitle(tab.effectiveTitle),
                        color = if (isSelected) activeColor else inactiveColor,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
            DropdownMenu(expanded = menuForTabId == tab.tabId, onDismissRequest = { menuForTabId = null }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_rename)) },
                    onClick = { menuForTabId = null; renameDialogTab = tab }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_set_default)) },
                    onClick = { menuForTabId = null; onSetAsHome() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_duplicate)) },
                    onClick = { menuForTabId = null; onDuplicateTab(tab.tabId) }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_move_left)) },
                    enabled = idx > 0,
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null) },
                    onClick = { menuForTabId = null; onMoveTabLeft(tab.tabId) }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_move_right)) },
                    enabled = idx < tabs.lastIndex,
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null) },
                    onClick = { menuForTabId = null; onMoveTabRight(tab.tabId) }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_close)) },
                    enabled = tabs.size > 1,
                    onClick = { menuForTabId = null; onCloseTab(idx) }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.explorer_tab_action_close_others)) },
                    enabled = tabs.size > 1,
                    onClick = { menuForTabId = null; onCloseOtherTabs(tab.tabId) }
                )
            }
        }
    }

    if (tabs.size <= 3) {
        TabRow(
            selectedTabIndex = safeActive,
            containerColor = bgColor,
            contentColor = activeColor,
            indicator = { tabPositions ->
                if (ExplorerHeaderFormatters.canReadTabIndicatorPosition(safeActive, tabPositions.size)) {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[safeActive]),
                        height = 2.dp,
                        color = RootExplorerSkyBlue
                    )
                }
            },
            divider = { HorizontalDivider(color = activeColor.copy(alpha = 0.14f), thickness = 1.dp) },
            modifier = modifier.fillMaxWidth()
        ) {
            tabs.forEachIndexed { idx, tab -> renderTabItem(idx, tab) }
        }
    } else {
        ScrollableTabRow(
            selectedTabIndex = safeActive,
            containerColor = bgColor,
            contentColor = activeColor,
            edgePadding = 0.dp,
            indicator = { tabPositions ->
                if (ExplorerHeaderFormatters.canReadTabIndicatorPosition(safeActive, tabPositions.size)) {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[safeActive]),
                        height = 2.dp,
                        color = RootExplorerSkyBlue
                    )
                }
            },
            divider = { HorizontalDivider(color = activeColor.copy(alpha = 0.14f), thickness = 1.dp) },
            modifier = modifier.fillMaxWidth()
        ) {
            tabs.forEachIndexed { idx, tab -> renderTabItem(idx, tab) }
        }
    }
}

@Composable
fun RootExplorerStorageStatusStrip(
    mount: ExplorerMount?,
    quota: ExplorerStorageQuota?,
    isRootWritable: Boolean,
    onToggleRootRemount: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val bgColor = rootExplorerChromeBackground()
    val secondaryColor = if (bgColor == RootExplorerAmoledBlack) {
        Color.White.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val isRootMount = mount?.providerType == ExplorerProviderType.ROOT
    val isRemoteMount = mount != null && !mount.providerType.isLocal
    val effectiveReadOnly = when {
        isRootMount -> !isRootWritable
        mount?.isReadOnly == true -> true
        else -> false
    }
    val readout = quota?.let {
        ExplorerHeaderFormatters.formatStorageStatusReadout(
            usedBytes = it.usedBytes,
            freeBytes = it.availableBytes,
            isReadOnly = effectiveReadOnly,
            includeRwFlag = !isRemoteMount
        )
    } ?: if (isRemoteMount) {
        mount?.subtitle.orEmpty()
    } else {
        if (effectiveReadOnly) "r/o" else "r/w"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(bgColor)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = readout,
                fontSize = 12.sp,
                color = secondaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        if (isRootMount && onToggleRootRemount != null) {
            Spacer(Modifier.width(8.dp))
            Surface(
                onClick = onToggleRootRemount,
                shape = RoundedCornerShape(6.dp),
                color = if (isRootWritable) RootExplorerSkyBlue.copy(alpha = 0.2f) else secondaryColor.copy(alpha = 0.16f)
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 24.dp)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        tint = if (isRootWritable) RootExplorerSkyBlue else secondaryColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = if (isRootWritable) "R/W" else "R/O",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isRootWritable) RootExplorerSkyBlue else secondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun ExplorerTabsHorizontalPager(
    tabs: List<ExplorerTabState>,
    activeTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier,
    renderTab: @Composable (ExplorerTabState, (Int) -> Unit) -> Unit
) {
    val safeInitialPage = ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex, tabs.size)
    val pagerState = rememberPagerState(initialPage = safeInitialPage, pageCount = { tabs.size })
    var programmaticTargetPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(activeTabIndex, tabs.size) {
        if (tabs.isEmpty()) return@LaunchedEffect
        val target = ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex, tabs.size)
        programmaticTargetPage = target
        try {
            snapshotFlow { pagerState.pageCount }.first { target < it }
            if (pagerState.currentPage != target || pagerState.currentPageOffsetFraction != 0f) {
                pagerState.scrollToPage(target)
            }
        } finally {
            if (programmaticTargetPage == target) programmaticTargetPage = null
        }
    }
    LaunchedEffect(pagerState, tabs.size, activeTabIndex) {
        snapshotFlow { Triple(pagerState.settledPage, pagerState.isScrollInProgress, programmaticTargetPage) }
            .collect { (settled, scrolling, pendingTarget) ->
                if (!scrolling && pendingTarget == null && settled in tabs.indices && settled != activeTabIndex) {
                    onSelectTab(settled)
                }
            }
    }
    HorizontalPager(
        state = pagerState,
        key = { page -> tabs.getOrNull(page)?.tabId ?: "pending_$page" },
        modifier = modifier
    ) { pageIdx ->
        val tab = tabs.getOrNull(pageIdx) ?: return@HorizontalPager
        renderTab(tab) { idx ->
            onSelectTab(ExplorerHeaderFormatters.clampSelectedTabIndex(idx, tabs.size))
        }
    }
}
