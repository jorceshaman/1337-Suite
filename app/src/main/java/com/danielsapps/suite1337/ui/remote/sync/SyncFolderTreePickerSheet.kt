package com.danielsapps.suite1337.ui.remote.sync

import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionState
import com.danielsapps.suite1337.core.remote.sync.SyncPathFilterEngine
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private data class SyncTreeDisplayRow(
    val key: String,
    val mountId: String,
    val displayName: String,
    val fullPath: String,
    val depth: Int,
    val isRootVolume: Boolean = false
)

/**
 * Multi-root expandable lazy folder tree picker with Material 3 [TriStateCheckbox] selection
 * and dynamic future-subfolder exclusion semantics.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SyncFolderTreePickerSheet(
    selection: SyncFolderSelectionState,
    localMounts: List<ExplorerMount>,
    configuredThumbnailsRoot: String,
    onSelectionChange: (SyncFolderSelectionState) -> Unit,
    loadChildFolders: suspend (mountId: String, folderPath: String, includeHidden: Boolean) -> List<FolderBrowserEntry>,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var filterField by remember { mutableStateOf(TextFieldValue("")) }

    val thumbRoot = remember(configuredThumbnailsRoot) {
        configuredThumbnailsRoot.trim().ifBlank { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH }
    }
    val initialShowHidden = remember(selection) {
        selection.normalizedRoots.any { root ->
            SyncPathFilterEngine.isThumbnailsFolderTree(root, thumbRoot) ||
                root.split('/').any { it.startsWith(".") && it.length > 1 }
        } || selection.normalizedExclusions.any { ex ->
            ex.split('/').any { it.startsWith(".") && it.length > 1 }
        }
    }
    var showHidden by remember { mutableStateOf(initialShowHidden) }

    val expandedPaths = remember { mutableStateMapOf<String, Boolean>() }
    val loadingPaths = remember { mutableStateMapOf<String, Boolean>() }
    val childrenCache = remember { mutableStateMapOf<String, List<FolderBrowserEntry>>() }

    val rootEntries = remember(localMounts, thumbRoot) {
        buildList {
            val primaryMount = localMounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
            val primaryRoot = primaryMount?.rootPath
                ?: Environment.getExternalStorageDirectory().absolutePath
            add(
                SyncTreeDisplayRow(
                    key = "root:$primaryRoot",
                    mountId = primaryMount?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                    displayName = primaryMount?.displayName ?: File(primaryRoot).name.ifBlank { primaryRoot },
                    fullPath = SyncFolderSelectionAlgebra.normalizeFolderPath(primaryRoot),
                    depth = 0,
                    isRootVolume = true
                )
            )
            add(
                SyncTreeDisplayRow(
                    key = "root_thumbs:$thumbRoot",
                    mountId = primaryMount?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                    displayName = "", // Resolved via stringResource when rendered
                    fullPath = SyncFolderSelectionAlgebra.normalizeFolderPath(thumbRoot),
                    depth = 0,
                    isRootVolume = true
                )
            )
            localMounts
                .filter { it.mountId != MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
                .forEach { mount ->
                    add(
                        SyncTreeDisplayRow(
                            key = "root_mount:${mount.mountId}:${mount.rootPath}",
                            mountId = mount.mountId,
                            displayName = mount.displayName,
                            fullPath = SyncFolderSelectionAlgebra.normalizeFolderPath(mount.rootPath),
                            depth = 0,
                            isRootVolume = true
                        )
                    )
                }
        }
    }

    // Clear child cache and reload currently expanded folders whenever hidden toggle changes.
    LaunchedEffect(showHidden) {
        val openKeys = expandedPaths.filterValues { it }.keys.toList()
        childrenCache.clear()
        for (path in openKeys) {
            val mountId = rootEntries.firstOrNull {
                SyncFolderSelectionAlgebra.isSameOrDescendant(it.fullPath, path)
            }?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
            loadingPaths[path] = true
            val loaded = runCatching { loadChildFolders(mountId, path, showHidden) }.getOrDefault(emptyList())
            childrenCache[path] = loaded
            loadingPaths.remove(path)
        }
    }

    fun toggleExpand(row: SyncTreeDisplayRow) {
        val currentlyExpanded = expandedPaths[row.fullPath] == true
        if (currentlyExpanded) {
            expandedPaths[row.fullPath] = false
            return
        }
        expandedPaths[row.fullPath] = true
        if (row.fullPath !in childrenCache && loadingPaths[row.fullPath] != true) {
            loadingPaths[row.fullPath] = true
            scope.launch {
                val loaded = runCatching {
                    loadChildFolders(row.mountId, row.fullPath, showHidden)
                }.getOrDefault(emptyList())
                childrenCache[row.fullPath] = loaded
                loadingPaths.remove(row.fullPath)
            }
        }
    }

    val query = filterField.text.trim().lowercase(Locale.US)
    val thumbLabel = stringResource(R.string.sync_tree_quick_thumbnails)

    val visibleRows = remember(
        rootEntries,
        expandedPaths.toMap(),
        childrenCache.toMap(),
        query,
        thumbLabel
    ) {
        val flattened = ArrayList<SyncTreeDisplayRow>()
        fun visit(row: SyncTreeDisplayRow) {
            val label = row.displayName.ifBlank { thumbLabel }
            val matches = query.isEmpty() ||
                label.lowercase(Locale.US).contains(query) ||
                row.fullPath.lowercase(Locale.US).contains(query)
            val isOpen = expandedPaths[row.fullPath] == true
            val children = childrenCache[row.fullPath].orEmpty()
            if (matches || (isOpen && children.isNotEmpty())) {
                flattened += row.copy(displayName = label)
            }
            if (isOpen) {
                for (child in children) {
                    val normChild = SyncFolderSelectionAlgebra.normalizeFolderPath(child.fullPath)
                    visit(
                        SyncTreeDisplayRow(
                            key = "${row.key}->$normChild",
                            mountId = row.mountId,
                            displayName = child.name,
                            fullPath = normChild,
                            depth = row.depth + 1
                        )
                    )
                }
            }
        }
        rootEntries.forEach(::visit)
        flattened
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sync_tree_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.sync_tree_sheet_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.sync_wizard_close_cd))
                }
            }

            OutlinedTextField(
                value = filterField,
                onValueChange = { filterField = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = {
                    Text(
                        text = stringResource(R.string.sync_tree_search_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.sync_tree_show_hidden_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                SuiteSwitch(
                    checked = showHidden,
                    onCheckedChange = { showHidden = it }
                )
            }

            if (selection.normalizedRoots.isNotEmpty() || selection.normalizedExclusions.isNotEmpty()) {
                SyncIncludedAndExcludedSummaryChips(
                    selection = selection,
                    allowRemoveRoot = true,
                    onRemoveRoot = { root ->
                        onSelectionChange(SyncFolderSelectionAlgebra.removeRoot(selection, root))
                    },
                    onRemoveExclusion = { ex ->
                        onSelectionChange(SyncFolderSelectionAlgebra.removeExclusion(selection, ex))
                    }
                )
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(visibleRows, key = { it.key }) { row ->
                    val eval = SyncFolderSelectionAlgebra.evaluateNode(selection, row.fullPath)
                    val isExpanded = expandedPaths[row.fullPath] == true
                    val isLoading = loadingPaths[row.fullPath] == true
                    val isKnownEmpty = isExpanded && !isLoading && childrenCache[row.fullPath]?.isEmpty() == true
                    val indentDp = (row.depth.coerceAtMost(6) * 16).dp
                    val contentAlpha = if (eval.isExcludedInsideCheckedRoot) 0.58f else 1f

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(start = indentDp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { toggleExpand(row) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (isExpanded) {
                                            Icons.Rounded.KeyboardArrowDown
                                        } else {
                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight
                                        },
                                        contentDescription = stringResource(
                                            if (isExpanded) R.string.sync_tree_collapse_cd
                                            else R.string.sync_tree_expand_cd
                                        )
                                    )
                                }
                            }

                            TriStateCheckbox(
                                state = eval.checkboxState,
                                onClick = {
                                    onSelectionChange(
                                        SyncFolderSelectionAlgebra.toggleFolderCheckbox(selection, row.fullPath)
                                    )
                                }
                            )

                            Icon(
                                imageVector = if (row.isRootVolume) Icons.Rounded.Storage else Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = if (eval.checkboxState == ToggleableState.Off && !eval.isExcludedInsideCheckedRoot) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else if (eval.isExcludedInsideCheckedRoot) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(20.dp)
                                    .alpha(contentAlpha)
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .alpha(contentAlpha)
                            ) {
                                Text(
                                    text = row.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (row.isRootVolume) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (eval.checkboxState == ToggleableState.Indeterminate && eval.excludedDescendantCount > 0) {
                                    StatusBadgeChip(
                                        text = pluralStringResource(
                                            R.plurals.sync_tree_excluded_count_badge,
                                            eval.excludedDescendantCount,
                                            eval.excludedDescendantCount
                                        ),
                                        maxLines = 1
                                    )
                                } else if (eval.isExcludedInsideCheckedRoot) {
                                    StatusBadgeChip(
                                        text = stringResource(R.string.sync_tree_excluded_badge),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                        if (isKnownEmpty) {
                            Text(
                                text = stringResource(R.string.sync_tree_empty_subfolders),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = indentDp + 56.dp, bottom = 4.dp)
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(bottom = 12.dp)
            ) {
                Text(
                    text = stringResource(R.string.sync_tree_done_btn),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Reusable summary chips for both Included source folders and Excluded nested subfolders.
 * Tapping `✕` on an excluded chip re-includes that subfolder in 1 tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncIncludedAndExcludedSummaryChips(
    selection: SyncFolderSelectionState,
    allowRemoveRoot: Boolean = false,
    onRemoveRoot: ((String) -> Unit)? = null,
    onRemoveExclusion: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val roots = selection.normalizedRoots
    val exclusions = selection.normalizedExclusions
    if (roots.isEmpty() && exclusions.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (roots.isNotEmpty()) {
            Text(
                text = stringResource(R.string.sync_tree_included_heading, roots.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                roots.forEach { root ->
                    val label = File(root).name.ifBlank { root }
                    val removable = allowRemoveRoot && onRemoveRoot != null
                    InputChip(
                        selected = true,
                        onClick = { if (removable) onRemoveRoot?.invoke(root) },
                        label = {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        trailingIcon = if (removable) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.sync_tree_remove_chip_cd, label),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
        if (exclusions.isNotEmpty()) {
            Text(
                text = stringResource(R.string.sync_tree_excluded_heading, exclusions.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                exclusions.forEach { ex ->
                    val shortLabel = SyncFolderSelectionAlgebra.formatExcludedChipLabel(roots, ex)
                    val chipText = stringResource(R.string.sync_tree_excluded_chip_fmt, shortLabel)
                    InputChip(
                        selected = false,
                        onClick = { onRemoveExclusion(ex) },
                        label = {
                            Text(
                                text = chipText,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.sync_tree_remove_chip_cd, shortLabel),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}
