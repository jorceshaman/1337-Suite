package com.danielsapps.suite1337.ui.system.appmanager

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.system.appmanager.AppBackupSyncBadge
import com.danielsapps.suite1337.core.system.appmanager.AppManagerFilter
import com.danielsapps.suite1337.core.system.appmanager.AppManagerSort
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun InstalledAppsTabContent(
    state: AppManagerUiState,
    loadIcon: (String) -> Bitmap?,
    onSearchChange: (String) -> Unit,
    onSelectFilter: (AppManagerFilter) -> Unit,
    onSelectSort: (AppManagerSort) -> Unit,
    onToggleSelect: (String) -> Unit,
    onClearSelection: () -> Unit,
    onBackUpSelected: () -> Unit,
    onBackUpIncremental: () -> Unit,
    onOpenDetail: (InstalledAppRecord) -> Unit,
    onShareApp: (InstalledAppRecord) -> Unit,
    onToggleWatchlist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var searchField by remember { mutableStateOf(TextFieldValue(state.searchQuery)) }
    var sortExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = searchField,
                onValueChange = {
                    searchField = it
                    onSearchChange(it.text)
                },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (searchField.text.isNotEmpty()) {
                    {
                        IconButton(onClick = {
                            searchField = TextFieldValue("")
                            onSearchChange("")
                        }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_cancel))
                        }
                    }
                } else null,
                placeholder = { Text(stringResource(R.string.app_mgr_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AppManagerFilter.entries.forEach { f ->
                    FilterChip(
                        selected = state.filter == f,
                        onClick = { onSelectFilter(f) },
                        label = { Text(stringResource(f.labelRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExposedDropdownMenuBox(
                    expanded = sortExpanded,
                    onExpandedChange = { sortExpanded = !sortExpanded },
                    modifier = Modifier.weight(1f)
                ) {
                    OutlinedTextField(
                        value = stringResource(state.sort.labelRes),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text(stringResource(R.string.app_mgr_sort_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sortExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = sortExpanded,
                        onDismissRequest = { sortExpanded = false }
                    ) {
                        AppManagerSort.entries.forEach { s ->
                            DropdownMenuItem(
                                text = { Text(stringResource(s.labelRes)) },
                                onClick = {
                                    sortExpanded = false
                                    onSelectSort(s)
                                }
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = onBackUpIncremental,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        stringResource(R.string.app_backup_btn_incremental_short, state.incrementalCandidateCount),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (state.selectedPackages.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onBackUpSelected,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.app_backup_btn_selected, state.selectedPackages.size))
                        }
                        OutlinedButton(
                            onClick = onClearSelection,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }
        }
        HorizontalDivider()

        if (state.visibleApps.isEmpty() && !state.isLoadingApps) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.app_mgr_empty_filtered),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val selectionMode = state.selectedPackages.isNotEmpty()
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(items = state.visibleApps, key = { it.packageName }) { app ->
                    val icon = remember(app.packageName) { loadIcon(app.packageName) }
                    val isSelected = app.packageName in state.selectedPackages
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (selectionMode) onToggleSelect(app.packageName)
                                    else onOpenDetail(app)
                                },
                                onLongClick = { onToggleSelect(app.packageName) }
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (selectionMode) {
                            Checkbox(checked = isSelected, onCheckedChange = { onToggleSelect(app.packageName) })
                        }
                        if (icon != null) {
                            Image(
                                bitmap = icon.asImageBitmap(),
                                contentDescription = app.appLabel,
                                modifier = Modifier.size(40.dp)
                            )
                        } else {
                            Icon(
                                Icons.Rounded.Android,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = app.appLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = "${app.packageName} • v${app.versionName} (${app.versionCode})",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StatusBadgeChip(text = Formatter.formatShortFileSize(context, app.totalSizeBytes))
                                StatusBadgeChip(text = stringResource(app.installSourceKind.labelRes))
                                if (app.isSplitApp) {
                                    StatusBadgeChip(text = stringResource(R.string.app_mgr_badge_split, app.splitCount))
                                }
                                if (app.isFrozen) {
                                    StatusBadgeChip(text = stringResource(R.string.app_mgr_badge_frozen))
                                }
                                when (app.pageAlignmentStatus) {
                                    NativePageAlignmentStatus.ALIGNED_16KB ->
                                        StatusBadgeChip(text = stringResource(R.string.apk_install_badge_16kb_ok))
                                    NativePageAlignmentStatus.LEGACY_4KB ->
                                        StatusBadgeChip(text = stringResource(R.string.apk_install_badge_16kb_legacy))
                                    NativePageAlignmentStatus.PURE_KOTLIN_JAVA ->
                                        StatusBadgeChip(text = stringResource(R.string.apk_install_badge_pure_jvm))
                                    null -> Unit
                                }
                                if (app.backupBadge != AppBackupSyncBadge.NOT_BACKED_UP) {
                                    StatusBadgeChip(text = stringResource(app.backupBadge.labelRes))
                                }
                            }
                        }
                        IconButton(
                            onClick = { onToggleWatchlist(app.packageName) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (app.isWatchlisted) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                contentDescription = stringResource(R.string.app_mgr_cd_watchlist),
                                tint = if (app.isWatchlisted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onShareApp(app) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Share,
                                contentDescription = stringResource(R.string.app_mgr_action_share_pkg)
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
