package com.danielsapps.suite1337.ui.remote.sync

import com.danielsapps.suite1337.ui.components.StatusChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import com.danielsapps.suite1337.ui.transfer.deepLinkFocusPulseBorder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.sync.FolderSyncProgress
import com.danielsapps.suite1337.core.remote.sync.FolderSyncRunStatus
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionState
import com.danielsapps.suite1337.core.remote.sync.SyncProfile
import java.io.File
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.explorer.shortBadgeRes
import com.danielsapps.suite1337.ui.settings.labelRes
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FolderSyncScreen(
    viewModel: FolderSyncViewModel,
    focusRequest: Pair<String?, String>? = null,
    openConflictsForProfileId: String? = null,
    onConsumeFocusRequest: () -> Unit = {},
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit = { _, onGranted -> onGranted() },
    onOpenSettings: () -> Unit = {},
    onOpenCloudAccounts: () -> Unit = {},
    onOpenActivityHub: () -> Unit = {},
    p2pSyncController: com.danielsapps.suite1337.core.sync.p2p.P2pSyncController? = null,
    onBack: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var focusedProfileId by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var focusedNonce by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var showP2pPairingSheet by remember { androidx.compose.runtime.mutableStateOf(false) }

    LaunchedEffect(focusRequest, openConflictsForProfileId, state.profiles) {
        val req = focusRequest ?: return@LaunchedEffect
        val (profileId, nonce) = req
        focusedProfileId = profileId
        focusedNonce = nonce
        if (!profileId.isNullOrBlank()) {
            val idx = state.profiles.indexOfFirst { it.profileId == profileId }
            if (idx >= 0) {
                val offset = 1 + if (state.activeProgress != null) 1 else 0
                runCatching { listState.animateScrollToItem(idx + offset) }
                if (openConflictsForProfileId == profileId) {
                    viewModel.runDryRun(state.profiles[idx], openConflictSheetIfAny = true)
                }
            }
        }
        onConsumeFocusRequest()
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.sync_screen_title),
                subtitle = stringResource(R.string.sync_screen_subtitle),
                onBack = onBack,
                actions = {
                    if (state.profiles.any { it.isEnabled }) {
                        IconButton(onClick = viewModel::syncAllEnabled) {
                            Icon(Icons.Rounded.Sync, contentDescription = stringResource(R.string.sync_cd_sync_all))
                        }
                    }
                    IconButton(onClick = onOpenActivityHub) {
                        Icon(Icons.Rounded.Checklist, contentDescription = stringResource(R.string.sync_cd_open_activity))
                    }
                    IconButton(onClick = viewModel::openCreateWizard) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.sync_cd_new_profile))
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "sync_overview_header") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.SyncAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = stringResource(R.string.sync_overview_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.isComputingDryRun) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            }
                        }
                        Text(
                            text = stringResource(R.string.sync_overview_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = viewModel::openCreateWizard,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.sync_btn_new_pair))
                            }
                            if (state.profiles.any { it.isEnabled }) {
                                OutlinedButton(
                                    onClick = viewModel::syncAllEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("  " + stringResource(R.string.sync_btn_sync_all))
                                }
                            }
                            if (p2pSyncController != null) {
                                OutlinedButton(
                                    onClick = { showP2pPairingSheet = true },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.p2p_sync_btn))
                                }
                            }
                        }
                    }
                }
            }

            state.activeProgress?.let { progress ->
                item(key = "active_sync_progress") {
                    ActiveSyncProgressBanner(
                        progress = progress,
                        onStop = { viewModel.stopActiveSync(progress.profileId) }
                    )
                }
            }

            if (state.profiles.isEmpty()) {
                item(key = "empty_profiles") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.sync_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.sync_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = viewModel::openCreateWizard,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                                Text("  " + stringResource(R.string.sync_btn_create_profile))
                            }
                        }
                    }
                }
            } else {
                items(state.profiles, key = { it.profileId }) { profile ->
                    val target = state.remoteTargets.firstOrNull { it.providerId == profile.remoteProviderId }
                    val isActive = profile.profileId in state.activeWorkerProfileIds ||
                        state.activeProgress?.profileId == profile.profileId
                    SyncProfileCard(
                        profile = profile,
                        ledgerCount = state.ledgerCounts[profile.profileId] ?: 0,
                        remoteTarget = target,
                        isRunningOrQueued = isActive,
                        isDryRunBusy = state.isComputingDryRun,
                        isDeepLinkHighlighted = focusedProfileId == profile.profileId,
                        deepLinkHighlightNonce = focusedNonce,
                        dateFormat = dateFormat,
                        onToggleEnabled = { enabled -> viewModel.toggleProfileEnabled(profile, enabled) },
                        onDryRun = { viewModel.runDryRun(profile) },
                        onSyncNow = { viewModel.syncNow(profile) },
                        onOverrideCellular = { viewModel.syncNow(profile, forceCellularOverride = true) },
                        onApproveCircuitBreakerOnce = { viewModel.syncNow(profile, approveCircuitBreakerOnce = true) },
                        onStop = { viewModel.stopActiveSync(profile.profileId) },
                        onEdit = { viewModel.openEditWizard(profile) },
                        onResetLedger = { viewModel.resetProfileLedger(profile.profileId) },
                        onDelete = { viewModel.deleteProfile(profile.profileId) },
                        onRemoveExcludedSubfolder = { ex -> viewModel.removeProfileExcludedSubfolder(profile, ex) }
                    )
                }
            }
        }
    }

    state.wizardDraft?.let { draft ->
        FolderSyncWizardSheet(
            draft = draft,
            localMounts = state.localMounts,
            remoteTargets = state.remoteTargets,
            localBrowser = state.localBrowser,
            remoteBrowser = state.remoteBrowser,
            requirePrivacyAuth = state.settings.requirePrivacyAuth,
            isPrivacyUnlocked = state.isPrivacyUnlocked,
            onRequestPrivacyUnlock = onRequestPrivacyUnlock,
            onUpdateDraft = viewModel::updateWizardDraft,
            onBrowseLocalFolder = viewModel::browseLocalFolder,
            onMountSafTree = viewModel::mountNewSafTree,
            onBrowseRemoteFolder = viewModel::browseRemoteFolder,
            onCreateRemoteSubfolder = viewModel::createRemoteSubfolder,
            configuredThumbnailsRoot = state.settings.thumbnailsRootFolderPath,
            loadChildFoldersForTree = viewModel::loadChildFoldersForTree,
            onOpenSettings = {
                viewModel.dismissWizard()
                onOpenSettings()
            },
            onOpenCloudAccounts = if (state.settings.isFeatureVisible(AppFeature.CLOUD_ACCOUNTS_HUB)) {
                {
                    viewModel.dismissWizard()
                    onOpenCloudAccounts()
                }
            } else {
                null
            },
            onSave = viewModel::saveWizardDraft,
            onDismiss = viewModel::dismissWizard
        )
    }

    state.dryRunPlan?.let { plan ->
        FolderSyncDryRunSheet(
            plan = plan,
            onDismiss = viewModel::dismissDryRun,
            onResolveHashConflicts = if (plan.hashConflictsRequiringPrompt.isNotEmpty()) {
                { viewModel.openHashConflictSheetForPlan(plan) }
            } else {
                null
            },
            onCommitSyncNow = { approveBreaker ->
                viewModel.syncNow(
                    profile = plan.profile,
                    approveCircuitBreakerOnce = approveBreaker
                )
            }
        )
    }

    state.pendingHashConflicts?.let { prompt ->
        com.danielsapps.suite1337.ui.sync.SyncHashConflictSheet(
            profileName = prompt.profile.name,
            conflicts = prompt.candidates,
            onConfirmChoices = viewModel::confirmHashConflictChoices,
            onDismiss = viewModel::dismissHashConflictSheet
        )
    }

    if (showP2pPairingSheet && p2pSyncController != null) {
        val snackbarScope = androidx.compose.runtime.rememberCoroutineScope()
        P2pSyncPairingSheet(
            controller = p2pSyncController,
            onCreateSyncPairForPeer = { peer ->
                viewModel.openCreateWizardForPeer(peer.providerId, peer.deviceName)
            },
            onStatusMessage = { msg ->
                snackbarScope.launch { snackbarHostState.showSnackbar(msg) }
            },
            onDismiss = { showP2pPairingSheet = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveSyncProgressBanner(
    progress: FolderSyncProgress,
    onStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.sync_banner_progress_title,
                            progress.profileName,
                            progress.completedItems,
                            progress.totalItems
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = stringResource(
                            R.string.sync_banner_progress_detail,
                            progress.currentActionLabel,
                            progress.currentRelativePath
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.sync_btn_stop))
                }
            }
            if (progress.totalBytes > 0L) {
                Text(
                    text = stringResource(
                        R.string.sync_banner_bytes_ratio,
                        ServiceQuotaMonitor.formatBytes(progress.bytesTransferred),
                        ServiceQuotaMonitor.formatBytes(progress.totalBytes)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (progress.progressPercent in 1..99) {
                LinearProgressIndicator(
                    progress = { progress.progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncProfileCard(
    profile: SyncProfile,
    ledgerCount: Int,
    remoteTarget: RemoteSyncTargetOption?,
    isRunningOrQueued: Boolean,
    isDryRunBusy: Boolean,
    isDeepLinkHighlighted: Boolean = false,
    deepLinkHighlightNonce: String? = null,
    dateFormat: DateFormat,
    onToggleEnabled: (Boolean) -> Unit,
    onDryRun: () -> Unit,
    onSyncNow: () -> Unit,
    onOverrideCellular: () -> Unit,
    onApproveCircuitBreakerOnce: () -> Unit,
    onStop: () -> Unit,
    onEdit: () -> Unit,
    onResetLedger: () -> Unit,
    onDelete: () -> Unit,
    onRemoveExcludedSubfolder: (String) -> Unit = {}
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .deepLinkFocusPulseBorder(isDeepLinkHighlighted, deepLinkHighlightNonce),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.sync_card_mode_remote,
                            stringResource(profile.syncMode.shortBadgeRes),
                            remoteTarget?.displayName ?: profile.remoteProviderId
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                SuiteSwitch(
                    checked = profile.isEnabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            val roots = profile.effectiveSourceRoots
            Text(
                text = if (roots.size >= 2) {
                    val names = roots.joinToString(", ") { File(it).name.ifBlank { it } }
                    stringResource(
                        R.string.sync_card_multi_paths_fmt,
                        roots.size,
                        names,
                        profile.normalizedRemotePath
                    )
                } else {
                    stringResource(R.string.sync_card_paths, profile.localPath, profile.normalizedRemotePath)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (roots.size >= 2 || profile.excludedSubfolders.isNotEmpty()) {
                SyncIncludedAndExcludedSummaryChips(
                    selection = SyncFolderSelectionState(roots, profile.excludedSubfolders),
                    allowRemoveRoot = false,
                    onRemoveExclusion = onRemoveExcludedSubfolder
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                remoteTarget?.connectionState?.let { connState ->
                    StatusChip(
                        label = { Text(stringResource(connState.labelRes)) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                StatusChip(
                    label = { Text(stringResource(profile.conflictPolicy.labelRes)) },
                    modifier = Modifier.heightIn(min = 32.dp)
                )
                StatusChip(
                    label = {
                        Text(
                            if (profile.scheduleIntervalMinutes >= 15) {
                                stringResource(
                                    R.string.sync_chip_every_interval,
                                    formatScheduleInterval(profile.scheduleIntervalMinutes)
                                )
                            } else {
                                stringResource(R.string.sync_chip_manual)
                            }
                        )
                    },
                    modifier = Modifier.heightIn(min = 32.dp)
                )
                if (profile.tier1LanOnly) {
                    StatusChip(
                        label = { Text(stringResource(R.string.sync_chip_local_wifi_only)) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                if (!profile.allowMobileData) {
                    StatusChip(
                        label = { Text(stringResource(R.string.sync_chip_wifi_only)) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                if (profile.requiresCharging) {
                    StatusChip(
                        label = { Text(stringResource(R.string.sync_chip_charging)) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                if (profile.useRecycleBinForLocalDeletes && profile.syncMode.canDeleteLocal) {
                    StatusChip(
                        label = { Text(stringResource(R.string.sync_chip_recycle_bin)) },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
                StatusChip(
                    label = { Text(pluralStringResource(R.plurals.sync_chip_tracked_files, ledgerCount, ledgerCount)) },
                    modifier = Modifier.heightIn(min = 32.dp)
                )
            }

            if (profile.lastSyncAtMs > 0L || profile.lastSyncSummary.isNotBlank()) {
                val isAlert = profile.lastSyncStatus == FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED ||
                    profile.lastSyncStatus == FolderSyncRunStatus.FAILED
                Surface(
                    color = if (isAlert) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val statusLabel = stringResource(profile.lastSyncStatus.labelRes)
                        Text(
                            text = if (profile.lastSyncAtMs > 0L) {
                                stringResource(
                                    R.string.sync_last_run_with_time,
                                    statusLabel,
                                    dateFormat.format(Date(profile.lastSyncAtMs))
                                )
                            } else {
                                statusLabel
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isAlert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
                        )
                        if (profile.lastSyncSummary.isNotBlank()) {
                            Text(
                                text = profile.lastSyncSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isAlert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDryRun,
                    enabled = !isDryRunBusy && !isRunningOrQueued,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Preview, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.sync_btn_dry_run))
                }

                if (isRunningOrQueued) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("  " + stringResource(R.string.sync_btn_stop))
                    }
                } else {
                    Button(
                        onClick = onSyncNow,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("  " + stringResource(R.string.sync_btn_sync_now))
                    }
                }

                if (profile.lastSyncStatus == FolderSyncRunStatus.WAITING_WIFI && !isRunningOrQueued) {
                    OutlinedButton(
                        onClick = onOverrideCellular,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.SignalCellularAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("  " + stringResource(R.string.common_use_mobile_data))
                    }
                }

                if (profile.lastSyncStatus == FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED && !isRunningOrQueued) {
                    Button(
                        onClick = onApproveCircuitBreakerOnce,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("  " + stringResource(R.string.sync_btn_approve_mass_delete))
                    }
                }

                TextButton(onClick = onEdit, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.sync_btn_edit))
                }
                if (ledgerCount > 0) {
                    TextButton(onClick = onResetLedger, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("  " + stringResource(R.string.sync_btn_reset_ledger))
                    }
                }
                TextButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.sync_btn_delete))
                }
            }
        }
    }
}

@Composable
private fun formatScheduleInterval(minutes: Int): String = when {
    minutes < 60 -> stringResource(R.string.sync_interval_minutes, minutes)
    minutes % 60 == 0 -> stringResource(R.string.sync_interval_hours, minutes / 60)
    else -> stringResource(R.string.sync_interval_minutes, minutes)
}
