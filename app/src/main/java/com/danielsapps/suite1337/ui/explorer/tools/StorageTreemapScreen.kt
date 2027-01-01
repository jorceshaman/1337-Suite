package com.danielsapps.suite1337.ui.explorer.tools

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.tools.SquarifiedTreemapLayout
import com.danielsapps.suite1337.core.explorer.tools.TreemapCategory
import com.danielsapps.suite1337.core.explorer.tools.TreemapItem
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StorageTreemapScreen(
    viewModel: StorageTreemapViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var mountDropdownExpanded by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var useRecycleBin by remember(state.recycleBinEnabled) { mutableStateOf(state.recycleBinEnabled) }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    val otherLabelFormat = stringResource(R.string.treemap_other_rollup)
    val categoryColors = remember {
        mapOf(
            TreemapCategory.FOLDER to Color(0xFF4F6D9A),
            TreemapCategory.VIDEO to Color(0xFFC05640),
            TreemapCategory.IMAGE to Color(0xFF2E8B7A),
            TreemapCategory.AUDIO to Color(0xFF8C52A8),
            TreemapCategory.ARCHIVE to Color(0xFFB37A2B),
            TreemapCategory.DOCUMENT to Color(0xFF3F7DA8),
            TreemapCategory.APP to Color(0xFF6A8A3E),
            TreemapCategory.OTHER to Color(0xFF68707A)
        )
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.treemap_screen_title),
                subtitle = state.currentFolder?.let {
                    stringResource(
                        R.string.treemap_total_summary,
                        Formatter.formatShortFileSize(context, it.sizeBytes),
                        it.children.size
                    )
                },
                onBack = onBack,
                actions = {
                    if (state.isScanning) {
                        IconButton(onClick = viewModel::cancelScan) {
                            Icon(Icons.Rounded.Stop, contentDescription = stringResource(R.string.treemap_action_cancel_scan))
                        }
                    } else {
                        IconButton(onClick = { viewModel.toggleSelectionMode(!state.selectionMode) }) {
                            Icon(
                                Icons.Rounded.Checklist,
                                contentDescription = stringResource(
                                    if (state.selectionMode) R.string.treemap_action_done_selecting
                                    else R.string.treemap_action_select_mode
                                )
                            )
                        }
                        IconButton(onClick = viewModel::rescan) {
                            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.treemap_action_rescan))
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.selectedIds.isNotEmpty()) {
                Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.treemap_selected_summary,
                                state.selectedIds.size,
                                Formatter.formatShortFileSize(context, state.selectedBytes)
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { showDeleteConfirm = true },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.treemap_action_delete_selected, state.selectedIds.size))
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExposedDropdownMenuBox(
                    expanded = mountDropdownExpanded,
                    onExpandedChange = { mountDropdownExpanded = !mountDropdownExpanded },
                    modifier = Modifier.weight(1f)
                ) {
                    OutlinedTextField(
                        value = state.activeMount?.displayName.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text(stringResource(R.string.treemap_mount_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = mountDropdownExpanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = mountDropdownExpanded,
                        onDismissRequest = { mountDropdownExpanded = false }
                    ) {
                        state.mounts.forEach { mount ->
                            DropdownMenuItem(
                                text = { Text(mount.displayName) },
                                onClick = {
                                    mountDropdownExpanded = false
                                    viewModel.selectMount(mount.mountId)
                                }
                            )
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (state.hasShizukuMount) {
                    SuiteFilterChip(
                        selected = false,
                        onClick = viewModel::jumpToShizukuAndroidData,
                        label = { Text(stringResource(R.string.treemap_quick_android_data)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                if (state.usedNextcloudOcSize) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = stringResource(R.string.treemap_nextcloud_oc_size_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
                state.forecast?.let { fc ->
                    val fcText = if (fc.isTrendingDown && fc.daysUntilFull != null) {
                        stringResource(
                            R.string.system_maid_forecast_days_until_full,
                            fc.daysUntilFull,
                            Formatter.formatShortFileSize(context, kotlin.math.abs(fc.dailySlopeBytesPerDay).toLong())
                        )
                    } else if (fc.sampleCount >= 2) {
                        stringResource(R.string.system_maid_forecast_stable)
                    } else {
                        null
                    }
                    if (fcText != null) {
                        Surface(
                            color = if (fc.isTrendingDown) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = fcText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (fc.isTrendingDown) MaterialTheme.colorScheme.onErrorContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (state.isScanning) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(
                            R.string.treemap_scanning_status,
                            state.scanProgress.scannedFolders,
                            state.scanProgress.scannedFiles,
                            Formatter.formatShortFileSize(context, state.scanProgress.totalBytes)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.navigationStack.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.navigationStack.size > 1) {
                        IconButton(onClick = viewModel::navigateUp) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.treemap_up_folder))
                        }
                    }
                    state.navigationStack.forEachIndexed { idx, crumb ->
                        if (idx > 0) {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = { viewModel.navigateToBreadcrumb(idx) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = if (crumb.isSyntheticOther) {
                                    stringResource(R.string.treemap_other_rollup, crumb.childCount)
                                } else {
                                    crumb.name
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val currentItems = state.currentFolder?.children.orEmpty()
            if (!state.isScanning && currentItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.treemap_empty_folder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                // Interactive squarified Canvas
                val density = LocalDensity.current
                val strokeColor = MaterialTheme.colorScheme.surface
                val selectedBorder = MaterialTheme.colorScheme.primary
                val titlePaint = remember(density) {
                    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        textSize = with(density) { 12.dp.toPx() }
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                }
                val sizePaint = remember(density) {
                    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.argb(225, 255, 255, 255)
                        textSize = with(density) { 10.dp.toPx() }
                    }
                }
                val gapPx = with(density) { 2.dp.toPx() }
                val padPx = with(density) { 6.dp.toPx() }

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(290.dp)
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    val widthPx = with(density) { maxWidth.toPx() }
                    val heightPx = with(density) { maxHeight.toPx() }
                    val rects = remember(currentItems, widthPx, heightPx) {
                        SquarifiedTreemapLayout.layout(currentItems, widthPx, heightPx)
                    }
                    val sizeLabels = remember(rects, context) {
                        rects.associate { r ->
                            r.item.id to Formatter.formatShortFileSize(context, r.item.sizeBytes)
                        }
                    }
                    val ellipsizedLabels = remember(rects, gapPx, padPx, titlePaint, otherLabelFormat) {
                        rects.associate { r ->
                            val drawW = (r.width - gapPx).coerceAtLeast(1f)
                            val rawLabel = if (r.item.isSyntheticOther) {
                                String.format(java.util.Locale.getDefault(), otherLabelFormat, r.item.childCount)
                            } else {
                                r.item.name
                            }
                            val availTextW = (drawW - padPx * 2f).coerceAtLeast(10f)
                            r.item.id to TextUtils.ellipsize(
                                rawLabel,
                                titlePaint,
                                availTextW,
                                TextUtils.TruncateAt.END
                            ).toString()
                        }
                    }

                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(rects) {
                                detectTapGestures(
                                    onTap = { pos ->
                                        rects.firstOrNull { r ->
                                            pos.x >= r.left && pos.x <= r.right &&
                                                pos.y >= r.top && pos.y <= r.bottom
                                        }?.let { viewModel.onTileTapped(it.item) }
                                    },
                                    onLongPress = { pos ->
                                        rects.firstOrNull { r ->
                                            pos.x >= r.left && pos.x <= r.right &&
                                                pos.y >= r.top && pos.y <= r.bottom
                                        }?.let { viewModel.onTileLongPressed(it.item) }
                                    }
                                )
                            }
                    ) {
                        for (rect in rects) {
                            val drawW = (rect.width - gapPx).coerceAtLeast(1f)
                            val drawH = (rect.height - gapPx).coerceAtLeast(1f)
                            val baseColor = categoryColors[rect.item.category] ?: Color(0xFF68707A)
                            val isSelected = rect.item.id in state.selectedIds
                            drawRoundRect(
                                color = baseColor,
                                topLeft = Offset(rect.left + gapPx * 0.5f, rect.top + gapPx * 0.5f),
                                size = Size(drawW, drawH),
                                cornerRadius = CornerRadius(6f, 6f)
                            )
                            drawRoundRect(
                                color = if (isSelected) selectedBorder else strokeColor,
                                topLeft = Offset(rect.left + gapPx * 0.5f, rect.top + gapPx * 0.5f),
                                size = Size(drawW, drawH),
                                cornerRadius = CornerRadius(6f, 6f),
                                style = Stroke(width = if (isSelected) 5f else 1.5f)
                            )
                            if (drawW >= 64f && drawH >= 38f) {
                                val nc = drawContext.canvas.nativeCanvas
                                nc.drawText(
                                    ellipsizedLabels[rect.item.id].orEmpty(),
                                    rect.left + padPx,
                                    rect.top + padPx + titlePaint.textSize,
                                    titlePaint
                                )
                                if (drawH >= 58f) {
                                    nc.drawText(
                                        sizeLabels[rect.item.id].orEmpty(),
                                        rect.left + padPx,
                                        rect.top + padPx + titlePaint.textSize + sizePaint.textSize + 4f,
                                        sizePaint
                                    )
                                }
                            }
                        }
                    }
                }

                // Category legend
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TreemapCategory.entries.forEach { cat ->
                        val catRes = when (cat) {
                            TreemapCategory.FOLDER -> R.string.treemap_cat_folders
                            TreemapCategory.VIDEO -> R.string.treemap_cat_video
                            TreemapCategory.IMAGE -> R.string.treemap_cat_images
                            TreemapCategory.AUDIO -> R.string.treemap_cat_audio
                            TreemapCategory.ARCHIVE -> R.string.treemap_cat_archives
                            TreemapCategory.DOCUMENT -> R.string.treemap_cat_docs
                            TreemapCategory.APP -> R.string.treemap_cat_apps
                            TreemapCategory.OTHER -> R.string.treemap_cat_other
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(categoryColors[cat] ?: Color.Gray, CircleShape)
                            )
                            Text(stringResource(catRes), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.treemap_tap_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )

                // Ranked breakdown list
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(currentItems, key = { it.id }) { item ->
                        val isSelected = item.id in state.selectedIds
                        TreemapListRow(
                            item = item,
                            color = categoryColors[item.category] ?: Color.Gray,
                            sizeText = Formatter.formatShortFileSize(context, item.sizeBytes),
                            isSelected = isSelected,
                            onClick = { viewModel.onTileTapped(item) },
                            onToggleSelect = { viewModel.onTileLongPressed(item) }
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        val isLocal = state.activeMount?.providerType == ExplorerProviderType.LOCAL_DIRECT
        val sizeStr = Formatter.formatShortFileSize(context, state.selectedBytes)
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.treemap_confirm_delete_title, state.selectedIds.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(
                            if (isLocal) R.string.treemap_confirm_delete_body
                            else R.string.treemap_confirm_delete_perm_body,
                            sizeStr
                        )
                    )
                    if (isLocal && state.recycleBinEnabled) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.treemap_use_recycle_bin),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            SuiteSwitch(checked = useRecycleBin, onCheckedChange = { useRecycleBin = it })
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteSelected(useRecycleBin = isLocal && useRecycleBin)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.treemap_delete_btn))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.treemap_cancel_btn))
                }
            }
        )
    }
}

@Composable
private fun TreemapListRow(
    item: TreemapItem,
    color: Color,
    sizeText: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    onToggleSelect: () -> Unit
) {
    Surface(
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(color, CircleShape)
            )
            if (item.isDirectory) {
                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp), tint = color)
            }
            Text(
                text = if (item.isSyntheticOther) {
                    stringResource(R.string.treemap_other_rollup, item.childCount)
                } else {
                    item.name
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (item.isDirectory) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = sizeText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!item.isSyntheticOther) {
                IconButton(onClick = onToggleSelect, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
        }
    }
}
