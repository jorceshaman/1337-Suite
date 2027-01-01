package com.danielsapps.suite1337.ui.system.permissions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.permissions.AppProfileKind
import com.danielsapps.suite1337.core.system.permissions.OverviewCardKind
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogEntry
import com.danielsapps.suite1337.core.system.permissions.PermissionClassifier
import com.danielsapps.suite1337.core.system.permissions.PermissionInstallSource
import com.danielsapps.suite1337.core.system.permissions.PermissionSnapshotDiffEngine
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherEventType
import com.danielsapps.suite1337.data.local.PermissionWatcherEventEntity
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverviewTabContent(
    state: PermissionPilotUiState,
    onSelectCard: (OverviewCardKind) -> Unit,
    onSelectSource: (PermissionInstallSource) -> Unit,
    onSelectProfile: (AppProfileKind) -> Unit,
    modifier: Modifier = Modifier
) {
    val stats = state.overviewStats
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (stats != null) {
            item(key = "hero") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.perm_pilot_overview_active_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(R.string.perm_pilot_overview_total_apps, stats.activeProfileCounts.total),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(
                                R.string.perm_pilot_overview_user_sys_counts,
                                stats.activeProfileCounts.userCount,
                                stats.activeProfileCounts.systemCount
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(
                                R.string.perm_pilot_overview_device_api,
                                stats.deviceModel,
                                stats.androidRelease,
                                stats.apiLevel
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            item(key = "profiles") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.perm_pilot_overview_profiles_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AppProfileKind.entries.forEach { profile ->
                                val count = stats.profileCounts[profile] ?: 0
                                OutlinedButton(
                                    onClick = { onSelectProfile(profile) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("${stringResource(profile.labelRes)}: $count", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            item(key = "sources") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            stringResource(R.string.perm_pilot_overview_sources_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                        PermissionInstallSource.entries.forEach { source ->
                            val count = stats.installSourceCounts[source] ?: 0
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onSelectSource(source) }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(source.labelRes),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                StatusBadgeChip(text = count.toString())
                            }
                        }
                    }
                }
            }

            item(key = "privacy_header") {
                Text(
                    stringResource(R.string.perm_pilot_overview_privacy_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            items(OverviewCardKind.entries.chunked(2), key = { row -> row.joinToString { it.name } }) { rowCards ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowCards.forEach { cardKind ->
                        val count = stats.cardCounts[cardKind]
                        Card(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 84.dp)
                                .clickable { onSelectCard(cardKind) }
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = overviewCardIcon(cardKind),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(cardKind.labelRes),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(
                                        R.string.perm_pilot_overview_user_sys_counts,
                                        count?.userCount ?: 0,
                                        count?.systemCount ?: 0
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (rowCards.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private fun overviewCardIcon(kind: OverviewCardKind) = when (kind) {
    OverviewCardKind.CAMERA -> Icons.Rounded.CameraAlt
    OverviewCardKind.LOCATION -> Icons.Rounded.LocationOn
    OverviewCardKind.MICROPHONE -> Icons.Rounded.Mic
    OverviewCardKind.CONTACTS -> Icons.Rounded.Contacts
    OverviewCardKind.ALL_FILES_ACCESS -> Icons.Rounded.FolderOpen
    OverviewCardKind.SPECIAL_ACCESS -> Icons.Rounded.Security
    OverviewCardKind.SHARED_UID_OR_INTERNET -> Icons.Rounded.Public
    OverviewCardKind.BATTERY_UNRESTRICTED -> Icons.Rounded.BatterySaver
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionsCatalogTabContent(
    state: PermissionPilotUiState,
    onSearchChange: (String) -> Unit,
    onSelectFilter: (PermissionCatalogFilter) -> Unit,
    onOpenEntry: (PermissionCatalogEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchField by remember { mutableStateOf(TextFieldValue(state.catalogSearchQuery)) }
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
                placeholder = { Text(stringResource(R.string.perm_pilot_perms_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = state.catalogFilter == PermissionCatalogFilter.ALL,
                    onClick = { onSelectFilter(PermissionCatalogFilter.ALL) },
                    label = { Text(stringResource(R.string.perm_pilot_perms_filter_all), maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.catalogFilter == PermissionCatalogFilter.DANGEROUS,
                    onClick = { onSelectFilter(PermissionCatalogFilter.DANGEROUS) },
                    label = { Text(stringResource(R.string.perm_pilot_perms_filter_dangerous), maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.catalogFilter == PermissionCatalogFilter.CUSTOM,
                    onClick = { onSelectFilter(PermissionCatalogFilter.CUSTOM) },
                    label = { Text(stringResource(R.string.perm_pilot_perms_filter_custom), maxLines = 1) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (state.catalogGroups.isEmpty()) {
            Text(
                text = stringResource(R.string.perm_pilot_perms_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.catalogGroups.forEach { group ->
                    item(key = "cat_${group.category.name}") {
                        Text(
                            text = stringResource(group.category.labelRes),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                        )
                    }
                    items(group.entries, key = { "${group.category.name}:${it.permissionName}" }) { entry ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenEntry(entry) }
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = PermissionClassifier.shortPermissionName(entry.permissionName),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = entry.permissionName,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    StatusBadgeChip(
                                        text = stringResource(
                                            R.string.perm_pilot_perms_row_counts,
                                            entry.grantedApps.size,
                                            entry.deniedApps.size
                                        )
                                    )
                                    if (entry.isDangerous) {
                                        StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_dangerous))
                                    }
                                    if (entry.isCustom) {
                                        StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_custom_perm))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WatcherTimelineTabContent(
    state: PermissionPilotUiState,
    onToggleSilentAlerts: (Boolean) -> Unit,
    onScanDiffNow: () -> Unit,
    onClearLog: () -> Unit,
    onOpenPackage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(modifier = modifier.fillMaxSize()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.perm_pilot_watcher_alerts_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            stringResource(R.string.perm_pilot_watcher_alerts_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = state.settings.permissionWatcherSilentAlertsEnabled,
                        onCheckedChange = onToggleSilentAlerts
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = onScanDiffNow, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.perm_pilot_watcher_scan_now))
                    }
                    OutlinedButton(
                        onClick = onClearLog,
                        enabled = state.watcherEvents.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.perm_pilot_watcher_clear))
                    }
                }
            }
        }

        if (state.watcherEvents.isEmpty()) {
            Text(
                text = stringResource(R.string.perm_pilot_watcher_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.watcherEvents, key = { it.id }) { event ->
                    WatcherEventCard(
                        event = event,
                        timestampLabel = dateFmt.format(Date(event.occurredAtMs)),
                        onOpenPackage = onOpenPackage
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatcherEventCard(
    event: PermissionWatcherEventEntity,
    timestampLabel: String,
    onOpenPackage: (String) -> Unit
) {
    var expanded by remember(event.id) { mutableStateOf(false) }
    val type = PermissionWatcherEventType.fromStored(event.eventType)
    val added = remember(event.addedPermsCsv) { PermissionSnapshotDiffEngine.decodeSet(event.addedPermsCsv).toList() }
    val removed = remember(event.removedPermsCsv) { PermissionSnapshotDiffEngine.decodeSet(event.removedPermsCsv).toList() }
    val granted = remember(event.grantedPermsCsv) { PermissionSnapshotDiffEngine.decodeSet(event.grantedPermsCsv).toList() }
    val revoked = remember(event.revokedPermsCsv) { PermissionSnapshotDiffEngine.decodeSet(event.revokedPermsCsv).toList() }
    val hasDetails = added.isNotEmpty() || removed.isNotEmpty() || granted.isNotEmpty() || revoked.isNotEmpty()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { if (hasDetails) expanded = !expanded else onOpenPackage(event.profileKey) }
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        event.appLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        timestampLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (hasDetails) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(text = stringResource(type.labelRes))
                if (event.oldVersionName != null && event.newVersionName != null && event.oldVersionName != event.newVersionName) {
                    StatusBadgeChip(
                        text = stringResource(R.string.perm_pilot_watcher_version_change, event.oldVersionName, event.newVersionName)
                    )
                }
                if (added.isNotEmpty()) StatusBadgeChip(text = stringResource(R.string.perm_pilot_delta_added, added.size))
                if (removed.isNotEmpty()) StatusBadgeChip(text = stringResource(R.string.perm_pilot_delta_removed, removed.size))
                if (granted.isNotEmpty()) StatusBadgeChip(text = stringResource(R.string.perm_pilot_delta_granted, granted.size))
                if (revoked.isNotEmpty()) StatusBadgeChip(text = stringResource(R.string.perm_pilot_delta_revoked, revoked.size))
            }
            if (expanded && hasDetails) {
                HorizontalDivider()
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        added.forEach { Text("+ $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                        removed.forEach { Text("- $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.error) }
                        granted.forEach { Text("✓ $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.primary) }
                        revoked.forEach { Text("✕ $it", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}
