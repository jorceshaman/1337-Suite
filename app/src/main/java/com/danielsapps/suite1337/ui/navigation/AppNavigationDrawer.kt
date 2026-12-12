package com.danielsapps.suite1337.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import com.danielsapps.suite1337.ui.explorer.ExplorerDrawerQuickActions
import androidx.compose.material3.Badge
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.DrawerItemSpec
import com.danielsapps.suite1337.core.navigation.DrawerTopLevelEntry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppSettings
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppNavigationDrawer(
    drawerState: DrawerState,
    settings: AppSettings,
    configuredRemoteServices: Set<RemoteServiceId>? = null,
    activeItem: DrawerItemSpec?,
    activeQueueCount: Int,
    queuedCount: Int,
    transfersBadgeCount: Int = 0,
    explorerQuickActions: ExplorerDrawerQuickActions? = null,
    gesturesEnabled: Boolean,
    onSelectItem: (DrawerItemSpec) -> Unit,
    onOpenActivityHub: () -> Unit,
    onToggleGroupExpanded: (String) -> Unit,
    onSetSectionOrder: (List<String>) -> Unit,
    onSetSubItemOrder: (String, List<String>) -> Unit,
    onSetDefaultStartDestination: (String) -> Unit,
    onSetFeatureIdEnabled: (String, Boolean) -> Unit,
    onSetFeatureIdsEnabled: (Collection<String>, Boolean) -> Unit,
    onResetMenuOrder: () -> Unit,
    content: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isEditMode by remember { mutableStateOf(false) }

    LaunchedEffect(drawerState.isClosed) {
        if (drawerState.isClosed && isEditMode) {
            isEditMode = false
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        if (isEditMode) {
            isEditMode = false
        } else {
            scope.launch { drawerState.close() }
        }
    }

    val orderedEntries = remember(
        settings.showAllFeatures,
        settings.hiddenFeatureIds,
        settings.allowByokCloudAi,
        settings.hardBlockCloudAi,
        settings.drawerSectionOrder,
        settings.drawerSubItemOrder,
        configuredRemoteServices
    ) {
        DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = settings,
            includeHidden = false,
            configuredRemoteServices = configuredRemoteServices
        )
    }

    val resolvedDefaultId = remember(settings, configuredRemoteServices) {
        DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = settings,
            isPrivacyUnlocked = true,
            configuredRemoteServices = configuredRemoteServices
        ).id
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = gesturesEnabled || drawerState.isOpen,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.widthIn(max = 360.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxHeight()
                ) {
                    // Drawer Header: 1337 Suite + Pencil Edit Mode Toggle + Activity & Queue Status Pill
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.app_name_short),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { isEditMode = !isEditMode }
                            ) {
                                Icon(
                                    imageVector = if (isEditMode) Icons.Rounded.Check else Icons.Rounded.Edit,
                                    contentDescription = stringResource(
                                        if (isEditMode) {
                                            R.string.nav_edit_menu_done
                                        } else {
                                            R.string.nav_edit_menu
                                        }
                                    ),
                                    tint = if (isEditMode) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }

                        // Live Activity & Queue Status Pill
                        val totalPending = activeQueueCount + queuedCount
                        val pillContainer = if (totalPending > 0) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                        val pillContent = if (totalPending > 0) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Surface(
                            color = pillContainer,
                            shape = RoundedCornerShape(14.dp),
                            onClick = {
                                scope.launch { drawerState.close() }
                                onOpenActivityHub()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Checklist,
                                    contentDescription = null,
                                    tint = pillContent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = when {
                                        activeQueueCount > 0 && queuedCount > 0 ->
                                            stringResource(
                                                R.string.nav_queue_pill_active_waiting,
                                                pluralStringResource(R.plurals.nav_queue_active_count, activeQueueCount, activeQueueCount),
                                                pluralStringResource(R.plurals.nav_queue_waiting_count, queuedCount, queuedCount)
                                            )
                                        activeQueueCount > 0 ->
                                            stringResource(
                                                R.string.nav_queue_pill_active,
                                                pluralStringResource(R.plurals.nav_queue_active_count, activeQueueCount, activeQueueCount)
                                            )
                                        queuedCount > 0 ->
                                            stringResource(
                                                R.string.nav_queue_pill_waiting,
                                                pluralStringResource(R.plurals.nav_queue_waiting_count, queuedCount, queuedCount)
                                            )
                                        else ->
                                            stringResource(R.string.nav_queue_pill_idle)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = pillContent
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    if (isEditMode) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            NavigationOrderEditor(
                                settings = settings,
                                onSetSectionOrder = onSetSectionOrder,
                                onSetSubItemOrder = onSetSubItemOrder,
                                onSetDefaultStartDestination = onSetDefaultStartDestination,
                                onSetFeatureIdEnabled = onSetFeatureIdEnabled,
                                onSetFeatureIdsEnabled = onSetFeatureIdsEnabled,
                                onResetMenuOrder = onResetMenuOrder,
                                compactMode = true
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (explorerQuickActions != null) {
                                Text(
                                    text = stringResource(R.string.explorer_quick_actions_heading),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                                QuickActionDrawerRow(Icons.Rounded.Home, stringResource(R.string.explorer_quick_home)) {
                                    scope.launch { drawerState.close() }
                                    explorerQuickActions.onHome()
                                }
                                QuickActionDrawerRow(Icons.Rounded.Bookmarks, stringResource(R.string.explorer_quick_bookmarks_storage)) {
                                    scope.launch { drawerState.close() }
                                    explorerQuickActions.onBookmarksAndStorage()
                                }
                                QuickActionDrawerRow(Icons.Rounded.Search, stringResource(R.string.explorer_scr_search_cd)) {
                                    scope.launch { drawerState.close() }
                                    explorerQuickActions.onSearch()
                                }
                                QuickActionDrawerRow(Icons.Rounded.Add, stringResource(R.string.explorer_quick_new)) {
                                    scope.launch { drawerState.close() }
                                    explorerQuickActions.onNew()
                                }
                                QuickActionDrawerRow(Icons.Rounded.Settings, stringResource(R.string.explorer_quick_preferences)) {
                                    scope.launch { drawerState.close() }
                                    explorerQuickActions.onPreferences()
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                            }
                            orderedEntries.forEach { entry ->
                                when (entry) {
                                    is DrawerTopLevelEntry.Group -> {
                                        val group = entry.group
                                        val isExpanded = group.id in settings.expandedDrawerGroupIds
                                        val chevronRotation by animateFloatAsState(
                                            targetValue = if (isExpanded) 180f else 0f,
                                            label = "drawerGroupChevron"
                                        )
                                        val containsActive = entry.items.any { it.id == activeItem?.id }

                                        Surface(
                                            color = if (!isExpanded && containsActive) {
                                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                                            } else {
                                                Color.Transparent
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .clickable { onToggleGroupExpanded(group.id) }
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Icon(
                                                    imageVector = group.icon,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                val groupTitle = stringResource(group.titleRes)
                                                Text(
                                                    text = groupTitle,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.ExpandMore,
                                                    contentDescription = stringResource(
                                                        if (isExpanded) {
                                                            R.string.common_collapse_named
                                                        } else {
                                                            R.string.common_expand_named
                                                        },
                                                        groupTitle
                                                    ),
                                                    modifier = Modifier.graphicsLayer {
                                                        rotationZ = chevronRotation
                                                    }
                                                )
                                            }
                                        }

                                        AnimatedVisibility(visible = isExpanded) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(start = 10.dp, bottom = 4.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                entry.items.forEach { item ->
                                                    DrawerItemRow(
                                                        item = item,
                                                        selected = activeItem?.id == item.id,
                                                        isDefaultStartup = resolvedDefaultId == item.id,
                                                        badgeCount = 0,
                                                        onClick = {
                                                            scope.launch { drawerState.close() }
                                                            onSelectItem(item)
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    is DrawerTopLevelEntry.Standalone -> {
                                        val item = entry.item
                                        val badgeCount = when (item.id) {
                                            DrawerDestinationRegistry.ITEM_ACTIVITY_QUOTAS -> activeQueueCount + queuedCount
                                            DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE -> transfersBadgeCount
                                            else -> 0
                                        }
                                        DrawerItemRow(
                                            item = item,
                                            selected = activeItem?.id == item.id,
                                            isDefaultStartup = resolvedDefaultId == item.id,
                                            badgeCount = badgeCount,
                                            onClick = {
                                                scope.launch { drawerState.close() }
                                                onSelectItem(item)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        content = content
    )
}

@Composable
private fun QuickActionDrawerRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun DrawerItemRow(
    item: DrawerItemSpec,
    selected: Boolean,
    isDefaultStartup: Boolean,
    badgeCount: Int,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        color = containerColor,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else contentColor,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = stringResource(item.titleRes),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isDefaultStartup) {
                DefaultStartupBadge()
            }
            if (badgeCount > 0) {
                Badge {
                    Text(badgeCount.toString())
                }
            }
        }
    }
}
