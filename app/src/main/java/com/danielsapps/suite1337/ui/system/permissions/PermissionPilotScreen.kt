package com.danielsapps.suite1337.ui.system.permissions

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.permissions.AppPermissionRecord
import com.danielsapps.suite1337.core.system.permissions.AppProfileKind
import com.danielsapps.suite1337.core.system.permissions.PermissionAppFilter
import com.danielsapps.suite1337.core.system.permissions.PermissionAppSort
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionPilotScreen(
    viewModel: PermissionPilotViewModel,
    onSmartShare: (List<Uri>) -> Unit,
    onOpenManifestInEditor: (Uri, String) -> Unit,
    onOpenInAppManager: ((String) -> Unit)?,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showExportSheet by remember { mutableStateOf(false) }
    var pendingSystemToggle by remember { mutableStateOf<PendingSystemToggle?>(null) }

    LaunchedEffect(state.statusNotice) {
        val msg = state.statusNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearNotice()
    }

    LaunchedEffect(state.pendingLaunchIntent) {
        val intent = state.pendingLaunchIntent ?: return@LaunchedEffect
        runCatching { context.startActivity(intent) }
        viewModel.consumePendingIntent()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.perm_pilot_screen_title),
                subtitle = when (state.controlBackend) {
                    PrivilegedControlBackend.ROOT -> stringResource(R.string.perm_pilot_backend_root)
                    PrivilegedControlBackend.SHIZUKU -> stringResource(R.string.perm_pilot_backend_shizuku)
                    PrivilegedControlBackend.STOCK_UNPRIVILEGED -> stringResource(R.string.perm_pilot_backend_stock)
                },
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showExportSheet = true }) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = stringResource(R.string.perm_pilot_cd_export))
                    }
                    IconButton(onClick = { viewModel.refreshAll(showDiffNotice = true) }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.perm_pilot_cd_refresh))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                PermissionPilotTab.entries.forEach { tab ->
                    val titleRes = when (tab) {
                        PermissionPilotTab.OVERVIEW -> R.string.perm_pilot_tab_overview
                        PermissionPilotTab.APPS -> R.string.perm_pilot_tab_apps
                        PermissionPilotTab.PERMISSIONS -> R.string.perm_pilot_tab_permissions
                        PermissionPilotTab.WATCHER -> R.string.perm_pilot_tab_watcher
                    }
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = {
                            Text(
                                stringResource(titleRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (state.isScanning || state.isMutating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when (state.activeTab) {
                PermissionPilotTab.OVERVIEW -> OverviewTabContent(
                    state = state,
                    onSelectCard = viewModel::drillDownCard,
                    onSelectSource = viewModel::drillDownSource,
                    onSelectProfile = viewModel::drillDownProfile,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                PermissionPilotTab.APPS -> AppsTabContent(
                    state = state,
                    loadIcon = viewModel::loadAppIcon,
                    onSearchChange = viewModel::updateAppsSearch,
                    onSelectFilter = viewModel::setAppsFilter,
                    onSelectSort = viewModel::setAppsSort,
                    onClearDrillDown = viewModel::clearDrillDown,
                    onOpenDetail = viewModel::openAppDetail,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                PermissionPilotTab.PERMISSIONS -> PermissionsCatalogTabContent(
                    state = state,
                    onSearchChange = viewModel::updateCatalogSearch,
                    onSelectFilter = viewModel::setCatalogFilter,
                    onOpenEntry = viewModel::openCatalogEntry,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                PermissionPilotTab.WATCHER -> WatcherTimelineTabContent(
                    state = state,
                    onToggleSilentAlerts = viewModel::setWatcherSilentAlerts,
                    onScanDiffNow = { viewModel.refreshAll(showDiffNotice = true) },
                    onClearLog = viewModel::clearWatcherLog,
                    onOpenPackage = viewModel::openAppDetailByProfileKey,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }

    state.activeDetailApp?.let { app ->
        AppPermissionDetailSheet(
            app = app,
            iconBitmap = viewModel.loadAppIcon(app.packageName),
            backend = state.controlBackend,
            liveAppOpsModes = state.activeDetailAppOpsModes,
            manifestXmlContent = state.manifestXmlContent,
            manifestXmlLoading = state.manifestXmlLoading,
            manifestXmlError = state.manifestXmlError,
            isMutating = state.isMutating,
            onDismiss = viewModel::dismissAppDetail,
            onOpenAppSettings = { viewModel.openAppSystemSettings(app.packageName) },
            onOpenSpecialAccessSettings = { kind -> viewModel.openSpecialAccessSettings(app.packageName, kind) },
            onOpenInAppManager = onOpenInAppManager?.let { open ->
                {
                    viewModel.dismissAppDetail()
                    open(app.packageName)
                }
            },
            onInspectManifest = { viewModel.inspectManifestXml(app) },
            onOpenManifestInEditor = { viewModel.openManifestInEditor(app, onOpenManifestInEditor) },
            onToggleRuntimePermission = { permName, grant ->
                if (app.isSystemApp) {
                    pendingSystemToggle = PendingSystemToggle.RuntimePermission(app, permName, grant)
                } else {
                    viewModel.toggleRuntimePermission(app, permName, grant)
                }
            },
            onSetSpecialAccessMode = { kind, mode ->
                if (app.isSystemApp) {
                    pendingSystemToggle = PendingSystemToggle.SpecialAccess(app, kind, mode)
                } else {
                    viewModel.setSpecialAccessMode(app, kind, mode)
                }
            }
        )
    }

    state.activeCatalogEntry?.let { entry ->
        PermissionCatalogDetailSheet(
            entry = entry,
            onDismiss = viewModel::dismissCatalogEntry,
            onOpenApp = viewModel::openAppDetailByProfileKey
        )
    }

    if (showExportSheet) {
        PermissionAuditExportSheet(
            defaultScope = when (state.activeTab) {
                PermissionPilotTab.PERMISSIONS -> com.danielsapps.suite1337.core.system.permissions.PermissionAuditScope.PERMISSIONS
                PermissionPilotTab.WATCHER -> com.danielsapps.suite1337.core.system.permissions.PermissionAuditScope.WATCHER
                else -> com.danielsapps.suite1337.core.system.permissions.PermissionAuditScope.APPS
            },
            onDismiss = { showExportSheet = false },
            onSaveExport = { scope, format ->
                showExportSheet = false
                viewModel.exportAudit(scope, format)
            },
            onShareExport = { scope, format ->
                showExportSheet = false
                viewModel.shareAudit(scope, format, onSmartShare)
            }
        )
    }

    pendingSystemToggle?.let { pending ->
        SystemPackageToggleConfirmDialog(
            pending = pending,
            onDismiss = { pendingSystemToggle = null },
            onConfirm = {
                pendingSystemToggle = null
                when (pending) {
                    is PendingSystemToggle.RuntimePermission ->
                        viewModel.toggleRuntimePermission(pending.app, pending.permissionName, pending.grant)
                    is PendingSystemToggle.SpecialAccess ->
                        viewModel.setSpecialAccessMode(pending.app, pending.kind, pending.mode)
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AppsTabContent(
    state: PermissionPilotUiState,
    loadIcon: (String) -> Bitmap?,
    onSearchChange: (String) -> Unit,
    onSelectFilter: (PermissionAppFilter) -> Unit,
    onSelectSort: (PermissionAppSort) -> Unit,
    onClearDrillDown: () -> Unit,
    onOpenDetail: (AppPermissionRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchField by remember { mutableStateOf(TextFieldValue(state.appsSearchQuery)) }
    var sortExpanded by remember { mutableStateOf(false) }

    val drillDownLabel = when {
        state.cardDrillDown != null -> stringResource(state.cardDrillDown.labelRes)
        state.sourceDrillDown != null -> stringResource(state.sourceDrillDown.labelRes)
        state.profileDrillDown != null -> stringResource(state.profileDrillDown.labelRes)
        else -> null
    }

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
                placeholder = { Text(stringResource(R.string.perm_pilot_apps_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PermissionAppFilter.entries.forEach { f ->
                    FilterChip(
                        selected = state.appsFilter == f,
                        onClick = { onSelectFilter(f) },
                        label = { Text(stringResource(f.labelRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp)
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
                        value = stringResource(state.appsSort.labelRes),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text(stringResource(R.string.perm_pilot_sort_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = sortExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(
                        expanded = sortExpanded,
                        onDismissRequest = { sortExpanded = false }
                    ) {
                        PermissionAppSort.entries.forEach { s ->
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
                if (drillDownLabel != null) {
                    AssistChip(
                        onClick = onClearDrillDown,
                        label = { Text(stringResource(R.string.perm_pilot_drilldown_clear), maxLines = 1) },
                        leadingIcon = { Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (drillDownLabel != null) {
                StatusBadgeChip(text = stringResource(R.string.perm_pilot_drilldown_active, drillDownLabel))
            }
        }

        if (state.visibleApps.isEmpty()) {
            Text(
                text = stringResource(R.string.perm_pilot_apps_empty),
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
                items(state.visibleApps, key = { it.profileKey }) { app ->
                    AppPermissionRowCard(
                        app = app,
                        iconBitmap = remember(app.packageName) { loadIcon(app.packageName) },
                        onClick = { onOpenDetail(app) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppPermissionRowCard(
    app: AppPermissionRecord,
    iconBitmap: Bitmap?,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (iconBitmap != null) {
                    Image(iconBitmap.asImageBitmap(), contentDescription = app.appLabel, modifier = Modifier.size(40.dp))
                } else {
                    Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        app.appLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            app.packageName,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                StatusBadgeChip(text = "API ${app.targetSdkVersion}")
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(text = stringResource(app.installSource.labelRes))
                if (app.profileKind != AppProfileKind.ACTIVE_PERSONAL) {
                    StatusBadgeChip(text = stringResource(app.profileKind.labelRes))
                }
                if (app.grantedSensitiveCount > 0) {
                    StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_sensitive_count, app.grantedSensitiveCount))
                }
                if (app.grantedSpecialAccessCount > 0) {
                    StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_special_count, app.grantedSpecialAccessCount))
                }
                if (app.hasInternetPermission) {
                    StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_internet))
                }
                if (app.hasLocalNetworkPermission) {
                    StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_local_net))
                }
                if (!app.sharedUserId.isNullOrBlank()) {
                    StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_shared_uid))
                }
            }
        }
    }
}
