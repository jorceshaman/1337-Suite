package com.danielsapps.suite1337.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.navigation.DrawerItemSpec
import com.danielsapps.suite1337.core.navigation.DrawerTopLevelEntry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlin.math.roundToInt

/**
 * Shared non-lazy menu customization editor used both inside [AppNavigationDrawer] Pencil Edit Mode
 * and inside `Settings → Navigation & Startup`.
 *
 * Implemented as a plain `Column` (never `LazyColumn`) so it embeds cleanly inside Settings'
 * vertically scrolling container without nested-scroll exceptions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NavigationOrderEditor(
    settings: AppSettings,
    onSetSectionOrder: (List<String>) -> Unit,
    onSetSubItemOrder: (groupId: String, itemIds: List<String>) -> Unit,
    onSetDefaultStartDestination: (String) -> Unit,
    onSetFeatureIdEnabled: (String, Boolean) -> Unit,
    onSetFeatureIdsEnabled: (Collection<String>, Boolean) -> Unit,
    onResetMenuOrder: () -> Unit,
    modifier: Modifier = Modifier,
    compactMode: Boolean = false
) {
    val entries = remember(
        settings.drawerSectionOrder,
        settings.drawerSubItemOrder
    ) {
        DrawerDestinationRegistry.resolveOrderedTopLevelEntries(
            settings = settings,
            includeHidden = true
        )
    }
    val canonicalSectionIds = remember(entries) { entries.map { it.sectionId } }
    val resolvedDefaultId = remember(settings.defaultStartDestination) {
        DrawerDestinationRegistry.findItemByRouteOrId(settings.defaultStartDestination)?.id
            ?: DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS
    }
    val effectiveStartItem = remember(settings) {
        DrawerDestinationRegistry.resolveEffectiveStartItem(
            settings = settings,
            isPrivacyUnlocked = true
        )
    }

    val expandedEditorGroups = remember {
        mutableStateMapOf<String, Boolean>().apply {
            entries.filterIsInstance<DrawerTopLevelEntry.Group>().forEachIndexed { index, group ->
                put(group.group.id, !compactMode && index == 0)
            }
        }
    }

    val density = LocalDensity.current
    val defaultSectionHeightPx = with(density) { 76.dp.toPx() }
    val sectionHeights = remember { mutableStateMapOf<String, Int>() }
    var draggingSectionId by remember { mutableStateOf<String?>(null) }
    var draggingSectionStartIndex by remember { mutableIntStateOf(-1) }
    var sectionDragOffsetY by remember { mutableFloatStateOf(0f) }

    val latestCanonicalSections by rememberUpdatedState(canonicalSectionIds)
    val latestSavedSectionOrder by rememberUpdatedState(settings.drawerSectionOrder)
    val latestOnSetSectionOrder by rememberUpdatedState(onSetSectionOrder)

    val previewSectionTargetIndex = remember(
        draggingSectionId,
        draggingSectionStartIndex,
        sectionDragOffsetY,
        entries
    ) {
        if (draggingSectionId == null || draggingSectionStartIndex < 0) {
            -1
        } else {
            val draggedHeight = (sectionHeights[draggingSectionId]?.toFloat() ?: defaultSectionHeightPx)
                .coerceAtLeast(36f)
            val stepShift = (sectionDragOffsetY / draggedHeight).roundToInt()
            (draggingSectionStartIndex + stepShift).coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Home,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.nav_editor_startup_screen,
                            stringResource(effectiveStartItem.titleRes)
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    DefaultStartupBadge()
                }
                Text(
                    text = stringResource(R.string.nav_editor_instructions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onResetMenuOrder,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.nav_editor_reset_order))
                    }
                }
            }
        }

        entries.forEachIndexed { index, entry ->
            key(entry.sectionId) {
                val isDraggingThis = draggingSectionId == entry.sectionId
                val draggedHeightPx = (sectionHeights[draggingSectionId]?.toFloat() ?: defaultSectionHeightPx)
                    .coerceAtLeast(36f)
                val visualTranslationY = when {
                    isDraggingThis -> sectionDragOffsetY
                    draggingSectionId != null && previewSectionTargetIndex >= 0 && draggingSectionStartIndex >= 0 -> {
                        when {
                            draggingSectionStartIndex < previewSectionTargetIndex &&
                                index in (draggingSectionStartIndex + 1)..previewSectionTargetIndex -> -draggedHeightPx
                            draggingSectionStartIndex > previewSectionTargetIndex &&
                                index in previewSectionTargetIndex until draggingSectionStartIndex -> draggedHeightPx
                            else -> 0f
                        }
                    }
                    else -> 0f
                }

                val sectionDragModifier = Modifier.pointerInput(entry.sectionId) {
                    detectDragGestures(
                        onDragStart = {
                            draggingSectionId = entry.sectionId
                            draggingSectionStartIndex = latestCanonicalSections.indexOf(entry.sectionId)
                            sectionDragOffsetY = 0f
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            sectionDragOffsetY += dragAmount.y
                        },
                        onDragEnd = {
                            val currentIdx = draggingSectionStartIndex
                            val id = draggingSectionId
                            if (id != null && currentIdx >= 0) {
                                val h = (sectionHeights[id]?.toFloat() ?: defaultSectionHeightPx)
                                    .coerceAtLeast(36f)
                                val target = (currentIdx + (sectionDragOffsetY / h).roundToInt())
                                    .coerceIn(0, (latestCanonicalSections.size - 1).coerceAtLeast(0))
                                if (target != currentIdx) {
                                    latestOnSetSectionOrder(
                                        DrawerDestinationRegistry.moveOrderEntryToIndex(
                                            currentSavedOrder = latestSavedSectionOrder,
                                            canonicalIds = latestCanonicalSections,
                                            targetId = id,
                                            targetIndex = target
                                        )
                                    )
                                }
                            }
                            draggingSectionId = null
                            draggingSectionStartIndex = -1
                            sectionDragOffsetY = 0f
                        },
                        onDragCancel = {
                            draggingSectionId = null
                            draggingSectionStartIndex = -1
                            sectionDragOffsetY = 0f
                        }
                    )
                }

                when (entry) {
                    is DrawerTopLevelEntry.Group -> {
                        val group = entry.group
                        val isExpanded = expandedEditorGroups[group.id] ?: false
                        val toggleableFeatureIds = remember(entry.items) {
                            entry.items.mapNotNull { it.featureId }
                        }
                        val anyVisible = remember(entry.items, settings) {
                            entry.items.any { settings.isFeatureIdVisible(it.featureId) }
                        }

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isDraggingThis) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                }
                            ),
                            elevation = CardDefaults.cardElevation(
                                defaultElevation = if (isDraggingThis) 6.dp else 0.dp
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDraggingThis) 2f else 0f)
                                .graphicsLayer { translationY = visualTranslationY }
                                .onGloballyPositioned { coords ->
                                    if (!isExpanded) {
                                        sectionHeights[entry.sectionId] = coords.size.height
                                    }
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val groupTitle = stringResource(group.titleRes)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = sectionDragModifier.padding(4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DragIndicator,
                                            contentDescription = stringResource(R.string.nav_editor_drag_section, groupTitle),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = group.icon,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = groupTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val chevronAngle by animateFloatAsState(
                                        targetValue = if (isExpanded) 180f else 0f,
                                        label = "editorGroupChevron"
                                    )
                                    IconButton(
                                        onClick = { expandedEditorGroups[group.id] = !isExpanded }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ExpandMore,
                                            contentDescription = stringResource(
                                                if (isExpanded) R.string.common_collapse_named else R.string.common_expand_named,
                                                groupTitle
                                            ),
                                            modifier = Modifier.graphicsLayer { rotationZ = chevronAngle }
                                        )
                                    }
                                }

                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        enabled = index > 0,
                                        onClick = {
                                            onSetSectionOrder(
                                                DrawerDestinationRegistry.moveOrderEntry(
                                                    currentSavedOrder = settings.drawerSectionOrder,
                                                    canonicalIds = canonicalSectionIds,
                                                    targetId = entry.sectionId,
                                                    directionDelta = -1
                                                )
                                            )
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowUp,
                                            contentDescription = stringResource(R.string.nav_editor_move_group_up, groupTitle)
                                        )
                                    }
                                    IconButton(
                                        enabled = index < entries.lastIndex,
                                        onClick = {
                                            onSetSectionOrder(
                                                DrawerDestinationRegistry.moveOrderEntry(
                                                    currentSavedOrder = settings.drawerSectionOrder,
                                                    canonicalIds = canonicalSectionIds,
                                                    targetId = entry.sectionId,
                                                    directionDelta = 1
                                                )
                                            )
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = stringResource(R.string.nav_editor_move_group_down, groupTitle)
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f, fill = false))
                                    if (toggleableFeatureIds.isNotEmpty()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.weight(1f, fill = false)
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (anyVisible) R.string.nav_editor_group_on else R.string.nav_editor_group_hidden
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            SuiteSwitch(
                                                checked = anyVisible,
                                                onCheckedChange = { enabled ->
                                                    onSetFeatureIdsEnabled(toggleableFeatureIds, enabled)
                                                }
                                            )
                                        }
                                    }
                                }

                                AnimatedVisibility(visible = isExpanded) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        HorizontalDivider()
                                        SubItemOrderEditorList(
                                            groupId = group.id,
                                            items = entry.items,
                                            savedSubOrder = settings.drawerSubItemOrder[group.id].orEmpty(),
                                            settings = settings,
                                            resolvedDefaultId = resolvedDefaultId,
                                            onSetSubItemOrder = { newIds ->
                                                onSetSubItemOrder(group.id, newIds)
                                            },
                                            onSetDefaultStartDestination = onSetDefaultStartDestination,
                                            onSetFeatureIdEnabled = onSetFeatureIdEnabled
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is DrawerTopLevelEntry.Standalone -> {
                        val item = entry.item
                        val isDefault = resolvedDefaultId == item.id
                        val isVisible = settings.isFeatureIdVisible(item.featureId)

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isDraggingThis) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                }
                            ),
                            elevation = CardDefaults.cardElevation(
                                defaultElevation = if (isDraggingThis) 6.dp else 0.dp
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDraggingThis) 2f else 0f)
                                .graphicsLayer { translationY = visualTranslationY }
                                .onGloballyPositioned { coords ->
                                    sectionHeights[entry.sectionId] = coords.size.height
                                }
                        ) {
                            EditableDestinationRow(
                                item = item,
                                isDefault = isDefault,
                                isVisible = isVisible,
                                canMoveUp = index > 0,
                                canMoveDown = index < entries.lastIndex,
                                dragHandle = {
                                    Box(
                                        modifier = sectionDragModifier.padding(4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DragIndicator,
                                            contentDescription = stringResource(
                                                R.string.nav_editor_drag_item,
                                                stringResource(item.titleRes)
                                            ),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                onMoveUp = {
                                    onSetSectionOrder(
                                        DrawerDestinationRegistry.moveOrderEntry(
                                            currentSavedOrder = settings.drawerSectionOrder,
                                            canonicalIds = canonicalSectionIds,
                                            targetId = entry.sectionId,
                                            directionDelta = -1
                                        )
                                    )
                                },
                                onMoveDown = {
                                    onSetSectionOrder(
                                        DrawerDestinationRegistry.moveOrderEntry(
                                            currentSavedOrder = settings.drawerSectionOrder,
                                            canonicalIds = canonicalSectionIds,
                                            targetId = entry.sectionId,
                                            directionDelta = 1
                                        )
                                    )
                                },
                                onSetDefault = { onSetDefaultStartDestination(item.id) },
                                onToggleVisible = { enabled ->
                                    item.featureId?.let { fId -> onSetFeatureIdEnabled(fId, enabled) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubItemOrderEditorList(
    groupId: String,
    items: List<DrawerItemSpec>,
    savedSubOrder: List<String>,
    settings: AppSettings,
    resolvedDefaultId: String,
    onSetSubItemOrder: (List<String>) -> Unit,
    onSetDefaultStartDestination: (String) -> Unit,
    onSetFeatureIdEnabled: (String, Boolean) -> Unit
) {
    val canonicalIds = remember(items) { items.map { it.id } }
    val density = LocalDensity.current
    val defaultItemHeightPx = with(density) { 82.dp.toPx() }
    val itemHeights = remember { mutableStateMapOf<String, Int>() }
    var draggingItemId by remember { mutableStateOf<String?>(null) }
    var draggingStartIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val latestCanonical by rememberUpdatedState(canonicalIds)
    val latestSaved by rememberUpdatedState(savedSubOrder)
    val latestOnSetSubItemOrder by rememberUpdatedState(onSetSubItemOrder)

    val previewTargetIndex = remember(
        draggingItemId,
        draggingStartIndex,
        dragOffsetY,
        items
    ) {
        if (draggingItemId == null || draggingStartIndex < 0) {
            -1
        } else {
            val h = (itemHeights[draggingItemId]?.toFloat() ?: defaultItemHeightPx).coerceAtLeast(36f)
            (draggingStartIndex + (dragOffsetY / h).roundToInt()).coerceIn(0, (items.size - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items.forEachIndexed { idx, item ->
            key(groupId, item.id) {
                val isDraggingThis = draggingItemId == item.id
                val draggedH = (itemHeights[draggingItemId]?.toFloat() ?: defaultItemHeightPx).coerceAtLeast(36f)
                val visualTranslationY = when {
                    isDraggingThis -> dragOffsetY
                    draggingItemId != null && previewTargetIndex >= 0 && draggingStartIndex >= 0 -> {
                        when {
                            draggingStartIndex < previewTargetIndex &&
                                idx in (draggingStartIndex + 1)..previewTargetIndex -> -draggedH
                            draggingStartIndex > previewTargetIndex &&
                                idx in previewTargetIndex until draggingStartIndex -> draggedH
                            else -> 0f
                        }
                    }
                    else -> 0f
                }

                val itemDragModifier = Modifier.pointerInput(groupId, item.id) {
                    detectDragGestures(
                        onDragStart = {
                            draggingItemId = item.id
                            draggingStartIndex = latestCanonical.indexOf(item.id)
                            dragOffsetY = 0f
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragOffsetY += dragAmount.y
                        },
                        onDragEnd = {
                            val startIdx = draggingStartIndex
                            val id = draggingItemId
                            if (id != null && startIdx >= 0) {
                                val h = (itemHeights[id]?.toFloat() ?: defaultItemHeightPx).coerceAtLeast(36f)
                                val target = (startIdx + (dragOffsetY / h).roundToInt())
                                    .coerceIn(0, (latestCanonical.size - 1).coerceAtLeast(0))
                                if (target != startIdx) {
                                    latestOnSetSubItemOrder(
                                        DrawerDestinationRegistry.moveOrderEntryToIndex(
                                            currentSavedOrder = latestSaved,
                                            canonicalIds = latestCanonical,
                                            targetId = id,
                                            targetIndex = target
                                        )
                                    )
                                }
                            }
                            draggingItemId = null
                            draggingStartIndex = -1
                            dragOffsetY = 0f
                        },
                        onDragCancel = {
                            draggingItemId = null
                            draggingStartIndex = -1
                            dragOffsetY = 0f
                        }
                    )
                }

                Surface(
                    color = if (isDraggingThis) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    tonalElevation = if (isDraggingThis) 4.dp else 1.dp,
                    shadowElevation = if (isDraggingThis) 4.dp else 0.dp,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDraggingThis) 2f else 0f)
                        .graphicsLayer { translationY = visualTranslationY }
                        .onGloballyPositioned { coords ->
                            itemHeights[item.id] = coords.size.height
                        }
                ) {
                    EditableDestinationRow(
                        item = item,
                        isDefault = resolvedDefaultId == item.id,
                        isVisible = settings.isFeatureIdVisible(item.featureId),
                        canMoveUp = idx > 0,
                        canMoveDown = idx < items.lastIndex,
                        dragHandle = {
                            Box(
                                modifier = itemDragModifier.padding(4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DragIndicator,
                                    contentDescription = stringResource(
                                        R.string.nav_editor_drag_item,
                                        stringResource(item.titleRes)
                                    ),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        onMoveUp = {
                            onSetSubItemOrder(
                                DrawerDestinationRegistry.moveOrderEntry(
                                    currentSavedOrder = savedSubOrder,
                                    canonicalIds = canonicalIds,
                                    targetId = item.id,
                                    directionDelta = -1
                                )
                            )
                        },
                        onMoveDown = {
                            onSetSubItemOrder(
                                DrawerDestinationRegistry.moveOrderEntry(
                                    currentSavedOrder = savedSubOrder,
                                    canonicalIds = canonicalIds,
                                    targetId = item.id,
                                    directionDelta = 1
                                )
                            )
                        },
                        onSetDefault = { onSetDefaultStartDestination(item.id) },
                        onToggleVisible = { enabled ->
                            item.featureId?.let { fId -> onSetFeatureIdEnabled(fId, enabled) }
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditableDestinationRow(
    item: DrawerItemSpec,
    isDefault: Boolean,
    isVisible: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    dragHandle: @Composable () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onSetDefault: () -> Unit,
    onToggleVisible: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            dragHandle()
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = if (isVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(item.titleRes),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (isVisible) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f)
            )
            if (isDefault) {
                DefaultStartupBadge()
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                enabled = canMoveUp,
                onClick = onMoveUp
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.nav_editor_move_up)
                )
            }
            IconButton(
                enabled = canMoveDown,
                onClick = onMoveDown
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.nav_editor_move_down)
                )
            }

            FilterChip(
                selected = isDefault,
                enabled = isVisible,
                onClick = { if (!isDefault) onSetDefault() },
                leadingIcon = {
                    Icon(
                        imageVector = if (isDefault) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(
                            if (isDefault) R.string.nav_editor_default_startup else R.string.nav_editor_set_default_startup
                        )
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )

            if (item.featureId != null) {
                SuiteSwitch(
                    checked = isVisible,
                    onCheckedChange = onToggleVisible
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.nav_editor_core_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun DefaultStartupBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    ) {
        Text(
            text = stringResource(R.string.nav_editor_default_badge),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun NavigationOrderEditorPreview() {
    _1337VideoEditorTheme {
        NavigationOrderEditor(
            settings = AppSettings(),
            onSetSectionOrder = {},
            onSetSubItemOrder = { _, _ -> },
            onSetDefaultStartDestination = {},
            onSetFeatureIdEnabled = { _, _ -> },
            onSetFeatureIdsEnabled = { _, _ -> },
            onResetMenuOrder = {},
            compactMode = true
        )
    }
}
