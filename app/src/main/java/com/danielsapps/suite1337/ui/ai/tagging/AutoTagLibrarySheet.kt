package com.danielsapps.suite1337.ui.ai.tagging

import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.quota.CloudAiUsageLedgerSummary
import com.danielsapps.suite1337.core.ai.quota.CloudQuotaPreflightResult
import com.danielsapps.suite1337.core.ai.tagging.AutoTagScopeMode
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagCoordinator
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagSpec
import com.danielsapps.suite1337.core.ai.tagging.LibraryPhotoTagCounts
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.components.CloudBatchPreFlightDialog
import com.danielsapps.suite1337.ui.ai.components.CloudQuotaBlockedDialog
import kotlinx.coroutines.launch
import java.util.UUID

data class AutoTagSheetRequest(
    val targetBucketIds: List<String> = emptyList(),
    val displayLabel: String = ""
)

private data class PendingCloudPreFlight(
    val spec: LibraryAutoTagSpec,
    val serviceId: RemoteServiceId,
    val plannedCount: Int,
    val skippedProtectedCount: Int,
    val ledgerSummary: CloudAiUsageLedgerSummary
)

private data class PendingCloudQuotaBlock(
    val serviceId: RemoteServiceId,
    val reason: String,
    val metricLabel: String,
    val usedValue: Long,
    val capValue: Long
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutoTagLibrarySheet(
    request: AutoTagSheetRequest,
    coordinator: LibraryAutoTagCoordinator,
    localAiModelRepository: LocalAiModelRepository,
    visionCoordinator: AiVisionAndCloudCoordinator,
    settings: AppSettings,
    privacyUnlocked: Boolean,
    configuredRemoteServices: Set<RemoteServiceId>,
    onRequestPrivacyUnlock: (reason: String, onGranted: () -> Unit) -> Unit,
    onOpenAutoTaggerModelManager: () -> Unit,
    onOpenActivityHub: () -> Unit,
    onOpenQuotaSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val liveProgress by coordinator.liveProgressFlow.collectAsStateWithLifecycle(
        initialValue = LibraryAutoTagLiveProgress()
    )
    val installedModels by localAiModelRepository.installedModels.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        localAiModelRepository.refreshInstalledModels()
    }

    val installedTaggerModels = remember(installedModels) {
        installedModels.filter {
            LocalAiCapability.AUTO_IMAGE_TAGGER in it.spec.supportedCapabilities.keys &&
                it.spec.pipelineKind != com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind.CLIP_TEXT_ENCODER
        }
    }

    val availableTargets = remember(settings, configuredRemoteServices) {
        buildList {
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)) {
                add(AiExecutionTarget.ON_DEVICE)
            }
            if (settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO)) {
                if (RemoteServiceId.SELF_HOSTED_LLM in configuredRemoteServices) {
                    add(AiExecutionTarget.SELF_HOSTED_LLM)
                }
                if (settings.isExternalCloudByokPermitted) {
                    if (RemoteServiceId.OPENAI_COMPATIBLE in configuredRemoteServices) {
                        add(AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD)
                    }
                    if (RemoteServiceId.GEMINI_CLOUD in configuredRemoteServices) {
                        add(AiExecutionTarget.GEMINI_CLOUD)
                    }
                }
            }
        }
    }

    var scopeMode by remember { mutableStateOf(AutoTagScopeMode.UNTAGGED_ONLY) }
    var selectedTarget by remember(availableTargets) {
        mutableStateOf(availableTargets.firstOrNull() ?: AiExecutionTarget.ON_DEVICE)
    }
    var selectedModelOverrideId by remember { mutableStateOf<String?>(null) }
    var modelDropdownExpanded by remember { mutableStateOf(false) }
    var includeHiddenFolders by remember { mutableStateOf(false) }
    var onlyWhileCharging by remember { mutableStateOf(false) }
    var countsLoading by remember { mutableStateOf(true) }
    var counts by remember { mutableStateOf(LibraryPhotoTagCounts()) }
    var isStarting by remember { mutableStateOf(false) }
    var pendingPreFlight by remember { mutableStateOf<PendingCloudPreFlight?>(null) }
    var pendingQuotaBlock by remember { mutableStateOf<PendingCloudQuotaBlock?>(null) }

    val bucketSet = remember(request.targetBucketIds) {
        request.targetBucketIds.takeIf { it.isNotEmpty() }?.toSet()
    }
    val effectiveIncludeHidden = includeHiddenFolders &&
        !selectedTarget.isExternalCloud &&
        settings.isHiddenFoldersFeatureEnabled &&
        (!settings.requirePrivacyAuth || privacyUnlocked)

    LaunchedEffect(effectiveIncludeHidden, bucketSet, liveProgress.tagged) {
        countsLoading = true
        counts = runCatching {
            coordinator.computeLibraryPhotoCounts(
                includeHiddenFolders = effectiveIncludeHidden,
                targetBucketIds = bucketSet
            )
        }.getOrDefault(counts)
        countsLoading = false
    }

    val plannedCount = when (scopeMode) {
        AutoTagScopeMode.UNTAGGED_ONLY -> counts.untaggedPhotos
        AutoTagScopeMode.RETAG_ALL -> counts.totalPhotos
    }
    val canStartForTarget = when {
        availableTargets.isEmpty() -> false
        selectedTarget == AiExecutionTarget.ON_DEVICE && installedTaggerModels.isEmpty() -> false
        !countsLoading && scopeMode == AutoTagScopeMode.UNTAGGED_ONLY && plannedCount <= 0 -> false
        else -> !isStarting
    }

    fun buildSpec(): LibraryAutoTagSpec = LibraryAutoTagSpec(
        batchId = UUID.randomUUID().toString(),
        scopeMode = scopeMode,
        executionTargetId = selectedTarget.id,
        modelOverrideId = if (selectedTarget == AiExecutionTarget.ON_DEVICE) selectedModelOverrideId else null,
        includeHiddenFolders = effectiveIncludeHidden,
        targetBucketIds = request.targetBucketIds,
        onlyWhileCharging = onlyWhileCharging,
        displayLabel = request.displayLabel
    )

    fun launchSpec(spec: LibraryAutoTagSpec) {
        isStarting = true
        scope.launch {
            runCatching { coordinator.startOrReplaceAutoTag(spec) }
            isStarting = false
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = if (request.targetBucketIds.isEmpty()) {
                        stringResource(R.string.ai_autotag_title)
                    } else {
                        stringResource(R.string.ai_autotag_selected_folders_title, request.targetBucketIds.size)
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = stringResource(R.string.ai_autotag_sheet_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Photo counts summary
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (countsLoading) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.ai_autotag_counts_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = if (counts.totalPhotos > 0 && counts.untaggedPhotos == 0) {
                                stringResource(R.string.ai_autotag_counts_summary_all_tagged, counts.totalPhotos)
                            } else {
                                stringResource(
                                    R.string.ai_autotag_counts_summary,
                                    counts.totalPhotos,
                                    counts.untaggedPhotos
                                )
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        if (selectedTarget.isExternalCloud && counts.hiddenPhotosCount > 0) {
                            Text(
                                text = stringResource(R.string.ai_autotag_counts_cloud_note, counts.hiddenPhotosCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Active / recent progress card
            if (liveProgress.isActive || liveProgress.isCompleted) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val statusLine = when {
                            liveProgress.isPaused -> stringResource(
                                R.string.ai_autotag_progress_paused,
                                liveProgress.tagged,
                                liveProgress.total
                            )
                            liveProgress.isWaitingForCharging -> stringResource(
                                R.string.ai_autotag_progress_waiting_charging,
                                liveProgress.tagged,
                                liveProgress.total
                            )
                            liveProgress.isCompleted -> stringResource(
                                R.string.ai_autotag_progress_complete,
                                liveProgress.tagged,
                                liveProgress.total
                            )
                            liveProgress.total > 0 -> stringResource(
                                R.string.ai_autotag_progress_tagged_of,
                                liveProgress.tagged,
                                liveProgress.total
                            )
                            else -> stringResource(R.string.ai_autotag_progress_preparing)
                        }
                        Text(
                            text = statusLine,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (liveProgress.isActive) {
                            if (liveProgress.total > 0) {
                                LinearProgressIndicator(
                                    progress = {
                                        (liveProgress.processed.toFloat() / liveProgress.total.toFloat())
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                        if (liveProgress.skippedPrivate > 0) {
                            Text(
                                text = stringResource(
                                    R.string.ai_autotag_progress_skipped_private,
                                    liveProgress.skippedPrivate
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (liveProgress.isActive) {
                                if (liveProgress.isPaused) {
                                    OutlinedButton(
                                        onClick = { scope.launch { coordinator.resumeActive() } },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.ai_autotag_btn_resume))
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { scope.launch { coordinator.pauseActive() } },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.ai_autotag_btn_pause))
                                    }
                                }
                                TextButton(
                                    onClick = { scope.launch { coordinator.cancelActive() } },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.ai_autotag_btn_cancel))
                                }
                            }
                            TextButton(
                                onClick = onOpenActivityHub,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.ai_autotag_open_hub_btn))
                            }
                        }
                    }
                }
            }

            // Scope mode selector
            Text(
                text = stringResource(R.string.ai_autotag_scope_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = scopeMode == AutoTagScopeMode.UNTAGGED_ONLY,
                    onClick = { scopeMode = AutoTagScopeMode.UNTAGGED_ONLY },
                    label = { Text(stringResource(R.string.ai_autotag_mode_untagged)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = scopeMode == AutoTagScopeMode.RETAG_ALL,
                    onClick = { scopeMode = AutoTagScopeMode.RETAG_ALL },
                    label = { Text(stringResource(R.string.ai_autotag_mode_retag)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            // Engine & model selector
            if (availableTargets.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.ai_autotag_engine_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (availableTargets.size > 1) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        availableTargets.forEach { target ->
                            FilterChip(
                                selected = selectedTarget == target,
                                onClick = { selectedTarget = target },
                                label = { Text(stringResource(target.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                if (selectedTarget == AiExecutionTarget.ON_DEVICE) {
                    if (installedTaggerModels.isEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.ai_autotag_no_model_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.ai_autotag_no_model_body),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Button(
                                    onClick = onOpenAutoTaggerModelManager,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.ai_autotag_get_model_btn))
                                }
                            }
                        }
                    } else {
                        val autoLabel = stringResource(R.string.ai_autotag_model_auto)
                        val activeLabel = installedTaggerModels
                            .firstOrNull { it.spec.id == selectedModelOverrideId }
                            ?.spec
                            ?.displayName
                            ?: autoLabel
                        ExposedDropdownMenuBox(
                            expanded = modelDropdownExpanded,
                            onExpandedChange = { modelDropdownExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = activeLabel,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text(stringResource(R.string.ai_autotag_engine_heading)) },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = modelDropdownExpanded) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = true)
                            )
                            ExposedDropdownMenu(
                                expanded = modelDropdownExpanded,
                                onDismissRequest = { modelDropdownExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(autoLabel) },
                                    onClick = {
                                        selectedModelOverrideId = null
                                        modelDropdownExpanded = false
                                    }
                                )
                                installedTaggerModels.forEach { installed ->
                                    DropdownMenuItem(
                                        text = { Text(installed.spec.displayName) },
                                        onClick = {
                                            selectedModelOverrideId = installed.spec.id
                                            modelDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Include hidden (.nomedia) folders toggle
            if (settings.isHiddenFoldersFeatureEnabled) {
                val hiddenBlockedByCloud = selectedTarget.isExternalCloud
                val hiddenLocked = !hiddenBlockedByCloud && settings.requirePrivacyAuth && !privacyUnlocked
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (hiddenLocked || hiddenBlockedByCloud) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.ai_autotag_include_hidden_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(
                                when {
                                    hiddenBlockedByCloud -> R.string.ai_autotag_include_hidden_cloud_blocked
                                    hiddenLocked -> R.string.ai_autotag_include_hidden_locked
                                    else -> R.string.ai_autotag_include_hidden_sub
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = if (hiddenBlockedByCloud) false else effectiveIncludeHidden,
                        enabled = !hiddenBlockedByCloud,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                includeHiddenFolders = false
                            } else if (settings.requirePrivacyAuth && !privacyUnlocked) {
                                onRequestPrivacyUnlock(
                                    resources.getString(R.string.nav_privacy_unlock_hidden_folders)
                                ) {
                                    includeHiddenFolders = true
                                }
                            } else {
                                includeHiddenFolders = true
                            }
                        }
                    )
                }
            }

            // Only While Charging toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_autotag_charging_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.ai_autotag_charging_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = onlyWhileCharging,
                    onCheckedChange = { onlyWhileCharging = it }
                )
            }

            // Actions
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val spec = buildSpec()
                        if (selectedTarget.isExternalCloud) {
                            val serviceId = selectedTarget.serviceId ?: return@Button
                            val skipped = counts.hiddenPhotosCount
                            val eligible = (plannedCount - skipped).coerceAtLeast(0)
                            isStarting = true
                            scope.launch {
                                val check = visionCoordinator.preflightTarget(
                                    target = selectedTarget,
                                    plannedRequests = eligible.coerceAtLeast(1),
                                    strictBatchCheck = true
                                )
                                isStarting = false
                                when (check) {
                                    is CloudQuotaPreflightResult.Blocked -> {
                                        pendingQuotaBlock = PendingCloudQuotaBlock(
                                            serviceId = check.serviceId,
                                            reason = check.reason,
                                            metricLabel = check.metric.label,
                                            usedValue = check.used,
                                            capValue = check.cap
                                        )
                                    }
                                    is CloudQuotaPreflightResult.Allowed -> {
                                        pendingPreFlight = PendingCloudPreFlight(
                                            spec = spec,
                                            serviceId = serviceId,
                                            plannedCount = eligible,
                                            skippedProtectedCount = skipped,
                                            ledgerSummary = check.summary
                                        )
                                    }
                                    null -> launchSpec(spec)
                                }
                            }
                        } else {
                            launchSpec(spec)
                        }
                    },
                    enabled = canStartForTarget,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (!countsLoading && plannedCount > 0) {
                            stringResource(R.string.ai_autotag_start_with_count, plannedCount)
                        } else {
                            stringResource(R.string.ai_autotag_start_btn)
                        }
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    }

    pendingPreFlight?.let { pf ->
        CloudBatchPreFlightDialog(
            serviceId = pf.serviceId,
            plannedItemsCount = pf.plannedCount,
            skippedProtectedCount = pf.skippedProtectedCount,
            ledgerSummary = pf.ledgerSummary,
            onConfirm = {
                pendingPreFlight = null
                launchSpec(pf.spec)
            },
            onDismiss = { pendingPreFlight = null }
        )
    }

    pendingQuotaBlock?.let { qb ->
        CloudQuotaBlockedDialog(
            serviceId = qb.serviceId,
            reason = qb.reason,
            capMetric = qb.metricLabel,
            usedValue = qb.usedValue,
            capValue = qb.capValue,
            onUseLocalOrSelfHosted = if (AiExecutionTarget.ON_DEVICE in availableTargets) {
                {
                    pendingQuotaBlock = null
                    selectedTarget = AiExecutionTarget.ON_DEVICE
                }
            } else null,
            onOpenQuotaSettings = {
                pendingQuotaBlock = null
                onOpenQuotaSettings()
            },
            onDismiss = { pendingQuotaBlock = null }
        )
    }
}
