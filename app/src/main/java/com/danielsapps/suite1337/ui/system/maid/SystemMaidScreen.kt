package com.danielsapps.suite1337.ui.system.maid

import android.text.format.Formatter
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.maid.AppCacheCleanerEngine
import com.danielsapps.suite1337.core.system.maid.MaidModuleId
import com.danielsapps.suite1337.core.system.maid.MaidPrivilegeTier
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SystemMaidScreen(
    viewModel: SystemMaidViewModel,
    onOpenSwiper: (mountId: String?, path: String?, preset: String?) -> Unit,
    onOpenExplorer: ((mountId: String?, path: String?) -> Unit)? = null,
    onOpenDeduplicator: (() -> Unit)? = null,
    onOpenPhotoSqueeze: (() -> Unit)? = null,
    onOpenVideoSqueeze: (() -> Unit)? = null,
    onOpenAppManager: (() -> Unit)? = null,
    onOpenStorageTreemap: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshForecastAndUsageAccess()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.system_maid_screen_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { viewModel.setShowExclusionsSheet(true) }) {
                        Icon(
                            Icons.Rounded.Security,
                            contentDescription = stringResource(R.string.system_maid_exclusions_title)
                        )
                    }
                    IconButton(onClick = { viewModel.setShowScheduleSheet(true) }) {
                        Icon(
                            Icons.Rounded.Schedule,
                            contentDescription = stringResource(R.string.system_maid_sched_title)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Storage Health & Days-Until-Full Forecast Card
            item {
                StorageForecastCard(
                    state = state,
                    onScanAll = viewModel::scanAll,
                    onOpenQueue = onOpenQueue
                )
            }

            if (state.statusText.isNotBlank() && (state.scanningModules.isNotEmpty() || state.isCleaning)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = state.statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis
                        )
                    }
                }
            }

            // 2. CorpseFinder
            item {
                val totalBytes = state.corpseFindings.sumOf { it.sizeBytes }
                MaidModuleCard(
                    icon = Icons.Rounded.FolderOff,
                    title = stringResource(R.string.system_maid_mod_corpse_title),
                    subtitle = stringResource(R.string.system_maid_mod_corpse_sub),
                    scanned = state.corpseScanned,
                    scanning = MaidModuleId.CORPSE_FINDER in state.scanningModules,
                    findingCount = state.corpseFindings.size,
                    reclaimableBytes = totalBytes,
                    onScan = viewModel::scanCorpseFinder,
                    onReview = { viewModel.openReviewSheet(MaidModuleId.CORPSE_FINDER) }
                )
            }

            // 3. AppCleaner (with 1-tap Usage Access banner when missing)
            item {
                val totalBytes = state.appCacheFindings.sumOf { it.displayBytes }
                MaidModuleCard(
                    icon = Icons.Rounded.DeleteSweep,
                    title = stringResource(R.string.system_maid_mod_appcache_title),
                    subtitle = stringResource(R.string.system_maid_mod_appcache_sub),
                    scanned = state.appCacheScanned,
                    scanning = MaidModuleId.APP_CLEANER in state.scanningModules,
                    findingCount = state.appCacheFindings.size,
                    reclaimableBytes = totalBytes,
                    onScan = viewModel::scanAppCleaner,
                    onReview = { viewModel.openReviewSheet(MaidModuleId.APP_CLEANER) },
                    extraContent = if (!state.hasUsageAccess) {
                        {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.system_maid_usage_access_banner),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    AppCacheCleanerEngine.usageAccessSettingsIntent(context.packageName)
                                                )
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.system_maid_grant_usage_access),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    } else null
                )
            }

            // 4. SystemCleaner (Built-in + Custom Filters)
            item {
                val totalBytes = state.systemFindings.sumOf { it.sizeBytes }
                MaidModuleCard(
                    icon = Icons.Rounded.CleaningServices,
                    title = stringResource(R.string.system_maid_mod_sysfilter_title),
                    subtitle = stringResource(R.string.system_maid_mod_sysfilter_sub),
                    scanned = state.systemScanned,
                    scanning = MaidModuleId.SYSTEM_CLEANER in state.scanningModules,
                    findingCount = state.systemFindings.size,
                    reclaimableBytes = totalBytes,
                    onScan = viewModel::scanSystemCleaner,
                    onReview = { viewModel.openReviewSheet(MaidModuleId.SYSTEM_CLEANER) },
                    secondaryActionLabel = stringResource(R.string.system_maid_btn_filters_rules),
                    secondaryActionIcon = Icons.Rounded.FilterList,
                    onSecondaryAction = { viewModel.setShowRulesSheet(true) }
                )
            }

            // 5. Databases (SQLite VACUUM)
            item {
                val totalBytes = state.sqliteFindings.sumOf { it.reclaimableBytes }
                MaidModuleCard(
                    icon = Icons.Rounded.Storage,
                    title = stringResource(R.string.system_maid_mod_sqlite_title),
                    subtitle = stringResource(R.string.system_maid_mod_sqlite_sub),
                    scanned = state.sqliteScanned,
                    scanning = MaidModuleId.SQLITE_VACUUM in state.scanningModules,
                    findingCount = state.sqliteFindings.count { it.reclaimableBytes > 0L },
                    reclaimableBytes = totalBytes,
                    onScan = viewModel::scanSqliteDatabases,
                    onReview = { viewModel.openReviewSheet(MaidModuleId.SQLITE_VACUUM) }
                )
            }

            // 6. Interactive Swiper Triage Card
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Swipe, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.system_maid_mod_swiper_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(R.string.system_maid_mod_swiper_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onOpenSwiper(null, null, "BIGGEST") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.system_maid_swiper_biggest), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { onOpenSwiper(null, null, "DOWNLOADS") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.system_maid_swiper_downloads), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { onOpenSwiper(null, null, "FOLDER") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.system_maid_swiper_pick_folder), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            // 7. Biggest & Recently Modified (24h / 7d) Inspector
            item {
                BiggestRecentCard(
                    state = state,
                    onSelectFilter = viewModel::setBiggestRecentFilter,
                    onRefresh = viewModel::scanBiggestAndRecent,
                    onOpenSwiperPreset = { preset -> onOpenSwiper(null, null, preset) },
                    onOpenInExplorer = onOpenExplorer
                )
            }

            // 8. Suite Bridges (deeply gated by hiddenFeatureIds)
            val hasAnyBridge = onOpenDeduplicator != null || onOpenPhotoSqueeze != null ||
                onOpenVideoSqueeze != null || onOpenAppManager != null || onOpenStorageTreemap != null
            if (hasAnyBridge) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.system_maid_bridges_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (onOpenDeduplicator != null) {
                                    OutlinedButton(onClick = onOpenDeduplicator, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.FindInPage, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.system_maid_bridge_dedup), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (onOpenPhotoSqueeze != null) {
                                    OutlinedButton(onClick = onOpenPhotoSqueeze, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.system_maid_bridge_squeeze_photos), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (onOpenVideoSqueeze != null) {
                                    OutlinedButton(onClick = onOpenVideoSqueeze, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.system_maid_bridge_squeeze_videos), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (onOpenAppManager != null) {
                                    OutlinedButton(onClick = onOpenAppManager, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.system_maid_bridge_app_control), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (onOpenStorageTreemap != null) {
                                    OutlinedButton(onClick = onOpenStorageTreemap, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Rounded.PieChart, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.system_maid_bridge_treemap), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    SystemMaidSheetsHost(state = state, viewModel = viewModel)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageForecastCard(
    state: SystemMaidUiState,
    onScanAll: () -> Unit,
    onOpenQueue: (() -> Unit)?
) {
    val context = LocalContext.current
    val fc = state.forecast
    val tierLabel = stringResource(
        when (state.privilegeTier) {
            MaidPrivilegeTier.ROOT -> R.string.system_maid_tier_root
            MaidPrivilegeTier.SHIZUKU -> R.string.system_maid_tier_shizuku
            MaidPrivilegeTier.UNPRIVILEGED -> R.string.system_maid_tier_stock
        }
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(text = tierLabel, maxLines = 1)
                if (state.config.exclusions.isNotEmpty()) {
                    StatusBadgeChip(
                        text = pluralStringResource(
                            R.plurals.system_maid_exclusions_count,
                            state.config.exclusions.size,
                            state.config.exclusions.size
                        ),
                        maxLines = 1
                    )
                }
                if (fc != null && fc.isTrendingDown && fc.daysUntilFull != null) {
                    StatusBadgeChip(
                        text = stringResource(
                            R.string.system_maid_forecast_days_until_full,
                            fc.daysUntilFull,
                            Formatter.formatShortFileSize(context, abs(fc.dailySlopeBytesPerDay).toLong())
                        ),
                        maxLines = 2
                    )
                }
            }
            if (fc != null && fc.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { fc.usedFraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(
                        R.string.system_maid_storage_usage_line,
                        Formatter.formatShortFileSize(context, fc.freeBytes),
                        Formatter.formatShortFileSize(context, fc.totalBytes)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val trendNote = when {
                    fc.sampleCount < 2 -> stringResource(R.string.system_maid_forecast_collecting)
                    fc.isTrendingDown && fc.daysUntilFull != null -> stringResource(
                        R.string.system_maid_forecast_days_until_full,
                        fc.daysUntilFull,
                        Formatter.formatShortFileSize(context, abs(fc.dailySlopeBytesPerDay).toLong())
                    )
                    else -> stringResource(R.string.system_maid_forecast_stable)
                }
                Text(
                    text = trendNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (fc.isTrendingDown) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onScanAll,
                    enabled = state.scanningModules.isEmpty() && !state.isCleaning,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (state.scanningModules.isNotEmpty()) R.string.system_maid_status_scanning
                            else R.string.system_maid_btn_scan_all
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onOpenQueue != null) {
                    TextButton(
                        onClick = onOpenQueue,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.thumb_queue_action_view_queue),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MaidModuleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    scanned: Boolean,
    scanning: Boolean,
    findingCount: Int,
    reclaimableBytes: Long,
    onScan: () -> Unit,
    onReview: () -> Unit,
    secondaryActionLabel: String? = null,
    secondaryActionIcon: ImageVector? = null,
    onSecondaryAction: (() -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (scanned) {
                Text(
                    text = if (findingCount > 0) {
                        pluralStringResource(
                            R.plurals.system_maid_findings_summary,
                            findingCount,
                            findingCount,
                            Formatter.formatShortFileSize(context, reclaimableBytes)
                        )
                    } else {
                        stringResource(R.string.system_maid_nothing_found)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (findingCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            extraContent?.invoke()
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onScan,
                    enabled = !scanning,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(if (scanned) R.string.system_maid_btn_rescan else R.string.system_maid_btn_scan),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (scanned && findingCount > 0) {
                    Button(
                        onClick = onReview,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.system_maid_btn_review_clean),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    TextButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        if (secondaryActionIcon != null) {
                            Icon(secondaryActionIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(secondaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BiggestRecentCard(
    state: SystemMaidUiState,
    onSelectFilter: (BiggestRecentFilter) -> Unit,
    onRefresh: () -> Unit,
    onOpenSwiperPreset: (String) -> Unit,
    onOpenInExplorer: ((String?, String?) -> Unit)?
) {
    val context = LocalContext.current
    val items = when (state.biggestRecentFilter) {
        BiggestRecentFilter.BIGGEST -> state.biggestRecent.biggestFiles
        BiggestRecentFilter.LAST_24H -> state.biggestRecent.recent24hFiles
        BiggestRecentFilter.LAST_7D -> state.biggestRecent.recent7dFiles
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.system_maid_big_recent_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.system_maid_btn_rescan), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SuiteFilterChip(
                    selected = state.biggestRecentFilter == BiggestRecentFilter.BIGGEST,
                    onClick = { onSelectFilter(BiggestRecentFilter.BIGGEST) },
                    label = { Text(stringResource(R.string.system_maid_tab_biggest)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                SuiteFilterChip(
                    selected = state.biggestRecentFilter == BiggestRecentFilter.LAST_24H,
                    onClick = { onSelectFilter(BiggestRecentFilter.LAST_24H) },
                    label = { Text(stringResource(R.string.system_maid_tab_recent_24h)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                SuiteFilterChip(
                    selected = state.biggestRecentFilter == BiggestRecentFilter.LAST_7D,
                    onClick = { onSelectFilter(BiggestRecentFilter.LAST_7D) },
                    label = { Text(stringResource(R.string.system_maid_tab_recent_7d)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (state.isScanningBiggestRecent) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.system_maid_big_recent_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                items.take(8).forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable {
                                val parent = entry.path.substringBeforeLast('/', "/")
                                onOpenInExplorer?.invoke(entry.mountId, parent)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.path,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.StartEllipsis
                            )
                        }
                        Text(
                            text = Formatter.formatShortFileSize(context, entry.sizeBytes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        val preset = if (state.biggestRecentFilter == BiggestRecentFilter.BIGGEST) "BIGGEST" else "RECENT_7D"
                        onOpenSwiperPreset(preset)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.system_maid_triage_in_swiper),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
