package com.danielsapps.suite1337.ui.ai.iopaint

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchOperation
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintHdStrategy
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintModelFamily
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintModelInfo
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPluginKind
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPowerPaintTask
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintServerCapabilities
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintStudioMode
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.ui.activity.ServiceStatusHeaderBanner
import com.danielsapps.suite1337.ui.ai.components.AiProviderPrivacyBadge
import com.danielsapps.suite1337.ui.ai.components.UnifiedMaskingCanvas
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun IOPaintStudioScreen(
    viewModel: IOPaintStudioViewModel,
    onOpenServerSettings: () -> Unit,
    onOpenOnnxModelManager: ((LocalAiCapability) -> Unit)?,
    onOpenActivityHub: () -> Unit,
    onInsertResultIntoLayerEditor: ((resultUri: Uri, sourcePhotoUri: Uri?) -> Unit)?,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showModelPickerSheet by remember { mutableStateOf(false) }

    val pickSinglePhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.setSourcePhoto(uri)
    }

    val pickBatchPhotosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addBatchPhotos(uris)
    }

    LaunchedEffect(state.statusMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearTransientMessages()
    }

    val activeModelName = state.activeModel?.name ?: stringResource(
        if (state.isServerConfigured) R.string.iopaint_status_connect else R.string.iopaint_status_unconfigured
    )
    val subtitleText = buildString {
        state.activeModel?.let {
            append("${it.name} (${stringResource(it.family.labelRes)})")
        } ?: append(stringResource(R.string.iopaint_subtitle_idle))
        state.serverCapabilities.device?.takeIf { it.isNotBlank() }?.let { dev ->
            append(" · ${dev.uppercase(Locale.US)}")
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.iopaint_studio_title),
                subtitle = subtitleText,
                onBack = onBack,
                actions = {
                    Surface(
                        onClick = { showModelPickerSheet = true },
                        shape = RoundedCornerShape(999.dp),
                        color = if (state.activeModel != null) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .heightIn(min = 48.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (state.isSwitchingModel || state.isRefreshingCapabilities) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Text(
                                text = activeModelName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.iopaint_switch_model_cd),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ResumeStudioDraftBanner(
                draftSummary = state.pendingDraftSummary,
                onResume = viewModel::resumeSavedDraft,
                onDiscard = viewModel::discardSavedDraft,
                isBusy = state.isBusy
            )

            AiProviderPrivacyBadge(
                badge = state.activePrivacyBadge,
                modifier = Modifier.fillMaxWidth()
            )

            if (!state.isServerConfigured) {
                IOPaintSetupGateCard(onOpenServerSettings = onOpenServerSettings)
            } else {
                state.quotaSnapshot?.let { quota ->
                    ServiceStatusHeaderBanner(
                        snapshot = quota,
                        onRetryNow = viewModel::retryEndpointNow,
                        onRecheckLocalIp = viewModel::recheckLocalTier1
                    )
                }

                ServerCapabilitiesSummaryCard(
                    capabilities = state.serverCapabilities,
                    isRefreshing = state.isRefreshingCapabilities,
                    errorText = state.capabilitiesError,
                    onRefresh = viewModel::refreshServerCapabilities,
                    onOpenModelSheet = { showModelPickerSheet = true },
                    vramFormatter = { bytes -> Formatter.formatShortFileSize(context, bytes) }
                )
            }

            // Mode Tabs
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                IOPaintStudioMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.activeMode == mode,
                        onClick = { viewModel.selectMode(mode) },
                        label = { Text(mode.label) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Photo Canvas / Batch Mode Stage
            if (state.sourcePreviewBitmap == null) {
                if (state.activeMode != IOPaintStudioMode.BATCH_QUEUE) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = stringResource(R.string.iopaint_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.iopaint_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    pickSinglePhotoLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.iopaint_btn_choose_photo))
                            }
                        }
                    }
                }
            } else {
                val srcBmp = state.sourcePreviewBitmap!!

                // Smart selection backend selector when masking modes are active
                if (state.activeMode != IOPaintStudioMode.PLUGINS) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        IOPaintSmartSelectBackend.entries.forEach { backend ->
                            val enabledForBackend = when (backend) {
                                IOPaintSmartSelectBackend.LOCAL_MOBILESAM -> true
                                IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG -> state.serverCapabilities.hasInteractiveSeg
                            }
                            FilterChip(
                                selected = state.smartSelectBackend == backend,
                                enabled = enabledForBackend || backend == IOPaintSmartSelectBackend.LOCAL_MOBILESAM,
                                onClick = { viewModel.setSmartSelectBackend(backend) },
                                label = { Text(stringResource(backend.labelRes)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.TouchApp,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                UnifiedMaskingCanvas(
                    sourceBitmap = srcBmp,
                    resultBitmap = state.resultPreviewBitmap,
                    maskHistory = state.maskHistory,
                    activeTool = state.activeMaskTool,
                    onSelectTool = viewModel::selectMaskTool,
                    brushRadiusNormalized = state.brushRadiusNormalized,
                    onBrushRadiusChange = viewModel::setBrushRadiusNormalized,
                    featherPx = state.maskFeatherPx,
                    onFeatherPxChange = viewModel::setMaskFeatherPx,
                    dilationPx = state.maskDilationPx,
                    onDilationPxChange = viewModel::setMaskDilationPx,
                    onCommitMaskOperation = viewModel::commitMaskOperation,
                    onUndo = viewModel::undoMask,
                    onRedo = viewModel::redoMask,
                    onInvertMask = viewModel::invertMask,
                    onClearMask = viewModel::clearMask,
                    isSmartSelectAvailable = state.isSmartSelectReadyForSelectedBackend,
                    smartSelectLabel = stringResource(
                        when (state.smartSelectBackend) {
                            IOPaintSmartSelectBackend.LOCAL_MOBILESAM -> R.string.iopaint_smart_tap_local
                            IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG -> R.string.iopaint_smart_tap_server
                        }
                    ),
                    smartSelectPositivePointMode = state.smartSelectPositiveMode,
                    onToggleSmartSelectPointPolarity = viewModel::setSmartSelectPositiveMode,
                    onSmartSelectTap = viewModel::runSmartSelectTap,
                    onSmartSelectBox = viewModel::runSmartSelectBox,
                    onRequestSmartSelectSetup = when (state.smartSelectBackend) {
                        IOPaintSmartSelectBackend.LOCAL_MOBILESAM ->
                            onOpenOnnxModelManager?.let { openMgr ->
                                { openMgr(LocalAiCapability.SMART_TAP_SELECT) }
                            }
                        IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG -> onOpenServerSettings
                    },
                    maskEditingEnabled = state.activeMode != IOPaintStudioMode.PLUGINS,
                    isBusy = state.isBusy,
                    engineBadgeText = state.activeModel?.name
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            pickSinglePhotoLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.iopaint_btn_change_photo))
                    }
                    if (state.resultPreviewBitmap != null) {
                        OutlinedButton(
                            onClick = viewModel::useResultAsNewSource,
                            enabled = !state.isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.iopaint_btn_chain_result))
                        }
                    }
                }
            }

            // Active Busy Card + Cancellation Control
            if (state.isBusy) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth()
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
                            Text(
                                text = state.progressMessage?.asString() ?: stringResource(R.string.iopaint_running_default),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = viewModel::cancelActiveOperation,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            state.lastInferenceSummary?.let { summary ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = summary.asString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Mode Controls
            when (state.activeMode) {
                IOPaintStudioMode.OBJECT_REMOVAL -> ObjectRemovalControlsCard(
                    state = state,
                    onSelectHdStrategy = viewModel::setHdStrategy,
                    onSwitchModel = viewModel::switchServerModel,
                    onRunObjectRemoval = viewModel::runObjectRemoval
                )

                IOPaintStudioMode.GUIDED_INPAINT -> GuidedInpaintControlsCard(
                    state = state,
                    onPromptChange = viewModel::setPrompt,
                    onNegativePromptChange = viewModel::setNegativePrompt,
                    onSeedChange = viewModel::setSeedInput,
                    onUseLastSeed = viewModel::useLastSeed,
                    onStepsChange = viewModel::setSteps,
                    onGuidanceChange = viewModel::setGuidanceScale,
                    onStrengthChange = viewModel::setSdStrength,
                    onSamplerSelect = viewModel::setSelectedSampler,
                    onPowerPaintTaskSelect = viewModel::setPowerPaintTask,
                    onHdStrategySelect = viewModel::setHdStrategy,
                    onHdResizeLimitChange = viewModel::setHdResizeLimit,
                    onHdCropMarginChange = viewModel::setHdCropMargin,
                    onRefinePromptWithLlm = viewModel::refinePromptWithLlm,
                    onRunGuidedInpaint = viewModel::runGuidedInpaint
                )

                IOPaintStudioMode.OUTPAINT -> OutpaintControlsCard(
                    state = state,
                    onPaddingChange = viewModel::setOutpaintPadding,
                    onApplyPresetPadding = viewModel::applyUniformOutpaintPadding,
                    onPromptChange = viewModel::setPrompt,
                    onNegativePromptChange = viewModel::setNegativePrompt,
                    onSeedChange = viewModel::setSeedInput,
                    onStepsChange = viewModel::setSteps,
                    onGuidanceChange = viewModel::setGuidanceScale,
                    onRunOutpaint = viewModel::runOutpaint
                )

                IOPaintStudioMode.PLUGINS -> ServerPluginsControlsCard(
                    state = state,
                    onSelectRemoveBgModel = viewModel::setSelectedRemoveBgModel,
                    onSelectRealEsrganModel = viewModel::setSelectedRealEsrganModel,
                    onSelectRealEsrganScale = viewModel::setRealEsrganScale,
                    onRunPlugin = viewModel::runServerPlugin,
                    onRefreshCapabilities = viewModel::refreshServerCapabilities
                )

                IOPaintStudioMode.BATCH_QUEUE -> IOPaintBatchQueueCard(
                    state = state,
                    onAddBatchPhotos = {
                        pickBatchPhotosLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onRemoveBatchPhoto = viewModel::removeBatchPhoto,
                    onClearBatchPhotos = viewModel::clearBatchPhotos,
                    onSelectBatchOperation = viewModel::setBatchOperation,
                    onSelectBatchFormat = viewModel::setBatchExportFormat,
                    onSelectRealEsrganScale = viewModel::setRealEsrganScale,
                    onSelectHdStrategy = viewModel::setHdStrategy,
                    onEnqueueBatch = {
                        viewModel.enqueueBatchJob(onQueued = onOpenActivityHub)
                    },
                    onOpenActivityHub = onOpenActivityHub
                )
            }

            // EXIF Metadata Preservation & Non-Destructive Export Card
            ExportAndExifCard(
                preserveExif = state.preserveExifMetadata,
                hasResult = state.resultPreviewBitmap != null,
                isBusy = state.isBusy,
                lastExportedUri = state.lastExportedUri,
                onPreserveExifChange = viewModel::setPreserveExifMetadata,
                onExportFormat = viewModel::exportResult,
                onInsertIntoLayerEditor = onInsertResultIntoLayerEditor?.let { insertLayer ->
                    {
                        viewModel.prepareResultLayerForEditor { resultUri ->
                            insertLayer(resultUri, state.sourceUri)
                        }
                    }
                }
            )
        }
    }

    if (showModelPickerSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showModelPickerSheet = false },
            sheetState = sheetState
        ) {
            IOPaintModelPickerSheetContent(
                capabilities = state.serverCapabilities,
                isSwitchingModel = state.isSwitchingModel,
                onSelectModel = { model ->
                    showModelPickerSheet = false
                    viewModel.switchServerModel(model.name)
                },
                onRefresh = { viewModel.refreshServerCapabilities() },
                onOpenSettings = {
                    showModelPickerSheet = false
                    onOpenServerSettings()
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IOPaintSetupGateCard(
    onOpenServerSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_setup_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = stringResource(R.string.iopaint_setup_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Button(
                onClick = onOpenServerSettings,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.iopaint_btn_configure_host))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerCapabilitiesSummaryCard(
    capabilities: IOPaintServerCapabilities,
    isRefreshing: Boolean,
    errorText: UiText?,
    onRefresh: () -> Unit,
    onOpenModelSheet: () -> Unit,
    vramFormatter: (Long) -> String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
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
                        text = capabilities.activeModel?.let {
                            stringResource(R.string.iopaint_active_model_row, it.name)
                        } ?: stringResource(R.string.iopaint_caps_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    val vramText = if (capabilities.vramUsedBytes != null && capabilities.vramTotalBytes != null && capabilities.vramTotalBytes > 0L) {
                        stringResource(
                            R.string.iopaint_vram_row,
                            vramFormatter(capabilities.vramUsedBytes),
                            vramFormatter(capabilities.vramTotalBytes)
                        )
                    } else {
                        stringResource(
                            R.string.iopaint_models_plugins_row,
                            capabilities.availableModels.size,
                            capabilities.plugins.size
                        )
                    }
                    Text(
                        text = vramText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.iopaint_refresh_caps_cd)
                        )
                    }
                }
            }

            if (capabilities.plugins.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    capabilities.plugins.forEach { plugin ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = if (plugin.kind != IOPaintPluginKind.OTHER) {
                                    stringResource(plugin.kind.displayLabelRes)
                                } else {
                                    plugin.name
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            errorText?.let { err ->
                val str = err.asString()
                if (str.isNotBlank()) {
                    Text(
                        text = str,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenModelSheet,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_browse_models_btn, capabilities.availableModels.size))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ObjectRemovalControlsCard(
    state: IOPaintStudioUiState,
    onSelectHdStrategy: (IOPaintHdStrategy) -> Unit,
    onSwitchModel: (String) -> Unit,
    onRunObjectRemoval: () -> Unit
) {
    val active = state.activeModel
    val eraseCandidate = state.serverCapabilities.availableModels.firstOrNull {
        it.family == IOPaintModelFamily.ERASE_INPAINT
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_erase_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.iopaint_erase_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (active != null && !active.isEraseModel && eraseCandidate != null && !state.serverCapabilities.disableModelSwitch) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(
                                R.string.iopaint_erase_switch_hint,
                                active.name,
                                stringResource(active.family.labelRes),
                                eraseCandidate.name
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        OutlinedButton(
                            onClick = { onSwitchModel(eraseCandidate.name) },
                            enabled = !state.isSwitchingModel && !state.isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.iopaint_use_erase_candidate, eraseCandidate.name))
                        }
                    }
                }
            }

            HdStrategyRow(
                selected = state.hdStrategy,
                onSelect = onSelectHdStrategy
            )

            Button(
                onClick = onRunObjectRemoval,
                enabled = state.isServerConfigured &&
                    state.sourcePreviewBitmap != null &&
                    state.maskHistory.hasOperations &&
                    !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_btn_erase_masked))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuidedInpaintControlsCard(
    state: IOPaintStudioUiState,
    onPromptChange: (String) -> Unit,
    onNegativePromptChange: (String) -> Unit,
    onSeedChange: (String) -> Unit,
    onUseLastSeed: () -> Unit,
    onStepsChange: (Int) -> Unit,
    onGuidanceChange: (Float) -> Unit,
    onStrengthChange: (Float) -> Unit,
    onSamplerSelect: (String) -> Unit,
    onPowerPaintTaskSelect: (IOPaintPowerPaintTask) -> Unit,
    onHdStrategySelect: (IOPaintHdStrategy) -> Unit,
    onHdResizeLimitChange: (Int) -> Unit,
    onHdCropMarginChange: (Int) -> Unit,
    onRefinePromptWithLlm: () -> Unit = {},
    onRunGuidedInpaint: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_guided_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            OutlinedTextField(
                value = state.prompt,
                onValueChange = onPromptChange,
                label = { Text(stringResource(R.string.iopaint_prompt_label)) },
                placeholder = { Text(stringResource(R.string.iopaint_prompt_placeholder)) },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            if (state.canRefinePromptWithLlm) {
                OutlinedButton(
                    onClick = onRefinePromptWithLlm,
                    enabled = state.prompt.isNotBlank() && !state.isRefiningPrompt && !state.isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    if (state.isRefiningPrompt) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.iopaint_refining_prompt))
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.iopaint_refine_prompt))
                    }
                }
            }

            OutlinedTextField(
                value = state.negativePrompt,
                onValueChange = onNegativePromptChange,
                label = { Text(stringResource(R.string.iopaint_negative_prompt_label)) },
                placeholder = { Text(stringResource(R.string.iopaint_negative_prompt_placeholder)) },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = state.seedInput,
                    onValueChange = onSeedChange,
                    label = { Text(stringResource(R.string.iopaint_seed_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                AssistChip(
                    onClick = { onSeedChange("-1") },
                    label = { Text(stringResource(R.string.iopaint_seed_random)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (state.lastUsedSeed != null) {
                    AssistChip(
                        onClick = onUseLastSeed,
                        label = { Text(stringResource(R.string.iopaint_seed_last, state.lastUsedSeed)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Steps, CFG, Strength
            LabeledSlider(
                label = stringResource(R.string.iopaint_steps_label, state.steps),
                value = state.steps.toFloat(),
                range = 6f..60f,
                onValueChange = { onStepsChange(it.roundToInt()) }
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_cfg_label, state.guidanceScale),
                value = state.guidanceScale,
                range = 1f..18f,
                onValueChange = onGuidanceChange
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_denoise_label, state.sdStrength),
                value = state.sdStrength,
                range = 0.1f..1.0f,
                onValueChange = onStrengthChange
            )

            if (state.activeModel?.supportPowerpaintV2 == true ||
                state.activeModel?.family == IOPaintModelFamily.POWERPAINT
            ) {
                Text(
                    text = stringResource(R.string.iopaint_powerpaint_task),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IOPaintPowerPaintTask.entries.forEach { task ->
                        FilterChip(
                            selected = state.powerPaintTask == task,
                            onClick = { onPowerPaintTaskSelect(task) },
                            label = { Text(task.label) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (state.serverCapabilities.samplers.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.iopaint_sampler_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.serverCapabilities.samplers.forEach { sampler ->
                        FilterChip(
                            selected = state.selectedSampler == sampler,
                            onClick = { onSamplerSelect(sampler) },
                            label = { Text(sampler) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            HdStrategyRow(
                selected = state.hdStrategy,
                onSelect = onHdStrategySelect
            )

            if (state.hdStrategy == IOPaintHdStrategy.RESIZE) {
                LabeledSlider(
                    label = stringResource(R.string.iopaint_hd_resize_label, state.hdResizeLimit),
                    value = state.hdResizeLimit.toFloat(),
                    range = 512f..3072f,
                    onValueChange = { onHdResizeLimitChange(((it / 64f).roundToInt() * 64)) }
                )
            } else if (state.hdStrategy == IOPaintHdStrategy.CROP) {
                LabeledSlider(
                    label = stringResource(R.string.iopaint_hd_crop_label, state.hdCropMargin),
                    value = state.hdCropMargin.toFloat(),
                    range = 32f..512f,
                    onValueChange = { onHdCropMarginChange(((it / 16f).roundToInt() * 16)) }
                )
            }

            Button(
                onClick = onRunGuidedInpaint,
                enabled = state.isServerConfigured &&
                    state.sourcePreviewBitmap != null &&
                    state.maskHistory.hasOperations &&
                    !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_btn_run_inpaint))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutpaintControlsCard(
    state: IOPaintStudioUiState,
    onPaddingChange: (top: Int?, bottom: Int?, left: Int?, right: Int?) -> Unit,
    onApplyPresetPadding: (Int) -> Unit,
    onPromptChange: (String) -> Unit,
    onNegativePromptChange: (String) -> Unit,
    onSeedChange: (String) -> Unit,
    onStepsChange: (Int) -> Unit,
    onGuidanceChange: (Float) -> Unit,
    onRunOutpaint: () -> Unit
) {
    val supportsNativeExtender = state.activeModel?.supportsOutpainting == true
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_outpaint_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(
                    if (supportsNativeExtender) {
                        R.string.iopaint_outpaint_native_yes
                    } else {
                        R.string.iopaint_outpaint_native_no
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AssistChip(
                    onClick = { onPaddingChange(0, 0, 192, 192) },
                    label = { Text(stringResource(R.string.iopaint_outpaint_wide)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onApplyPresetPadding(128) },
                    label = { Text(stringResource(R.string.iopaint_outpaint_128)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onApplyPresetPadding(256) },
                    label = { Text(stringResource(R.string.iopaint_outpaint_256)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onApplyPresetPadding(0) },
                    label = { Text(stringResource(R.string.iopaint_outpaint_reset)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            LabeledSlider(
                label = stringResource(R.string.iopaint_outpaint_top, state.outpaintTopPx),
                value = state.outpaintTopPx.toFloat(),
                range = 0f..512f,
                onValueChange = { onPaddingChange((it / 16f).roundToInt() * 16, null, null, null) }
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_outpaint_bottom, state.outpaintBottomPx),
                value = state.outpaintBottomPx.toFloat(),
                range = 0f..512f,
                onValueChange = { onPaddingChange(null, (it / 16f).roundToInt() * 16, null, null) }
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_outpaint_left, state.outpaintLeftPx),
                value = state.outpaintLeftPx.toFloat(),
                range = 0f..512f,
                onValueChange = { onPaddingChange(null, null, (it / 16f).roundToInt() * 16, null) }
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_outpaint_right, state.outpaintRightPx),
                value = state.outpaintRightPx.toFloat(),
                range = 0f..512f,
                onValueChange = { onPaddingChange(null, null, null, (it / 16f).roundToInt() * 16) }
            )

            OutlinedTextField(
                value = state.prompt,
                onValueChange = onPromptChange,
                label = { Text(stringResource(R.string.iopaint_outpaint_prompt_label)) },
                placeholder = { Text(stringResource(R.string.iopaint_outpaint_prompt_placeholder)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = state.negativePrompt,
                onValueChange = onNegativePromptChange,
                label = { Text(stringResource(R.string.iopaint_negative_prompt_label)) },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.seedInput,
                    onValueChange = onSeedChange,
                    label = { Text(stringResource(R.string.iopaint_seed_short)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            LabeledSlider(
                label = stringResource(R.string.iopaint_steps_label, state.steps),
                value = state.steps.toFloat(),
                range = 6f..60f,
                onValueChange = { onStepsChange(it.roundToInt()) }
            )
            LabeledSlider(
                label = stringResource(R.string.iopaint_cfg_label, state.guidanceScale),
                value = state.guidanceScale,
                range = 1f..18f,
                onValueChange = onGuidanceChange
            )

            Button(
                onClick = onRunOutpaint,
                enabled = state.isServerConfigured &&
                    state.sourcePreviewBitmap != null &&
                    state.outpaintPadding.hasAnyExpansion &&
                    !state.isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_btn_expand_canvas))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerPluginsControlsCard(
    state: IOPaintStudioUiState,
    onSelectRemoveBgModel: (String) -> Unit,
    onSelectRealEsrganModel: (String) -> Unit,
    onSelectRealEsrganScale: (Float) -> Unit,
    onRunPlugin: (IOPaintPluginKind) -> Unit,
    onRefreshCapabilities: () -> Unit
) {
    val caps = state.serverCapabilities
    val hasAnyGenImagePlugin = caps.hasRemoveBg || caps.hasRealEsrgan || caps.hasGfpgan || caps.hasRestoreFormer
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_plugins_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            if (!hasAnyGenImagePlugin) {
                Text(
                    text = stringResource(R.string.iopaint_plugins_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onRefreshCapabilities,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.iopaint_btn_requery_plugins))
                }
            }

            if (caps.hasRemoveBg) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.iopaint_plugin_bg_heading),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (caps.removeBgModels.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                caps.removeBgModels.forEach { model ->
                                    FilterChip(
                                        selected = state.selectedRemoveBgModel == model,
                                        onClick = { onSelectRemoveBgModel(model) },
                                        label = { Text(model) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = { onRunPlugin(IOPaintPluginKind.REMOVE_BG) },
                            enabled = state.sourcePreviewBitmap != null && !state.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.iopaint_btn_remove_bg))
                        }
                    }
                }
            }

            if (caps.hasRealEsrgan) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.iopaint_plugin_esrgan_heading),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(2.0f, 3.0f, 4.0f).forEach { scale ->
                                FilterChip(
                                    selected = kotlin.math.abs(state.realEsrganScale - scale) < 0.05f,
                                    onClick = { onSelectRealEsrganScale(scale) },
                                    label = { Text(stringResource(R.string.iopaint_esrgan_scale_chip, scale.toInt())) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        if (caps.realesrganModels.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                caps.realesrganModels.forEach { model ->
                                    FilterChip(
                                        selected = state.selectedRealEsrganModel == model,
                                        onClick = { onSelectRealEsrganModel(model) },
                                        label = { Text(model) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = { onRunPlugin(IOPaintPluginKind.REALESRGAN) },
                            enabled = state.sourcePreviewBitmap != null && !state.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.iopaint_btn_run_esrgan, state.realEsrganScale.toInt()))
                        }
                    }
                }
            }

            if (caps.hasGfpgan || caps.hasRestoreFormer) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.iopaint_plugin_face_heading),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (caps.hasGfpgan) {
                                Button(
                                    onClick = { onRunPlugin(IOPaintPluginKind.GFPGAN) },
                                    enabled = state.sourcePreviewBitmap != null && !state.isBusy,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.iopaint_btn_gfpgan))
                                }
                            }
                            if (caps.hasRestoreFormer) {
                                Button(
                                    onClick = { onRunPlugin(IOPaintPluginKind.RESTOREFORMER) },
                                    enabled = state.sourcePreviewBitmap != null && !state.isBusy,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.iopaint_btn_restoreformer))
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
private fun IOPaintBatchQueueCard(
    state: IOPaintStudioUiState,
    onAddBatchPhotos: () -> Unit,
    onRemoveBatchPhoto: (Uri) -> Unit,
    onClearBatchPhotos: () -> Unit,
    onSelectBatchOperation: (IOPaintBatchOperation) -> Unit,
    onSelectBatchFormat: (LocalAiExportFormat) -> Unit,
    onSelectRealEsrganScale: (Float) -> Unit,
    onSelectHdStrategy: (IOPaintHdStrategy) -> Unit,
    onEnqueueBatch: () -> Unit,
    onOpenActivityHub: () -> Unit
) {
    val count = if (state.batchItems.isNotEmpty()) {
        state.batchItems.size
    } else if (state.sourceUri != null) {
        1
    } else {
        0
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.iopaint_batch_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.iopaint_batch_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                stringResource(R.string.iopaint_batch_op_heading),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IOPaintBatchOperation.entries.forEach { op ->
                    FilterChip(
                        selected = state.batchOperation == op,
                        onClick = { onSelectBatchOperation(op) },
                        label = { Text(op.label.removePrefix("Batch ")) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (state.batchOperation == IOPaintBatchOperation.UPSCALE_REALESRGAN) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(2.0f, 3.0f, 4.0f).forEach { scale ->
                        FilterChip(
                            selected = kotlin.math.abs(state.realEsrganScale - scale) < 0.05f,
                            onClick = { onSelectRealEsrganScale(scale) },
                            label = { Text(stringResource(R.string.iopaint_batch_scale_chip, scale.toInt())) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (state.batchOperation == IOPaintBatchOperation.OBJECT_REMOVAL) {
                HdStrategyRow(
                    selected = state.hdStrategy,
                    onSelect = onSelectHdStrategy
                )
                Text(
                    text = stringResource(
                        if (state.maskHistory.hasOperations) {
                            R.string.iopaint_batch_mask_present
                        } else {
                            R.string.iopaint_batch_mask_missing
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.maskHistory.hasOperations) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }

            Text(
                stringResource(R.string.iopaint_batch_output_format),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LocalAiExportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = state.batchExportFormat == fmt,
                        onClick = { onSelectBatchFormat(fmt) },
                        label = { Text(fmt.label) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onAddBatchPhotos,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.iopaint_batch_pick_photos, state.batchItems.size))
                }
                if (state.batchItems.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearBatchPhotos,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.iopaint_batch_clear_list))
                    }
                }
            }

            if (state.batchItems.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.batchItems.forEach { item ->
                        AssistChip(
                            onClick = { onRemoveBatchPhoto(item.uri) },
                            label = {
                                Text(
                                    text = item.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.iopaint_batch_remove_cd, item.displayName),
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onEnqueueBatch,
                    enabled = state.isServerConfigured && count > 0 && !state.isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.iopaint_batch_queue_btn, count))
                }
                OutlinedButton(
                    onClick = onOpenActivityHub,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.iopaint_batch_hub_btn))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportAndExifCard(
    preserveExif: Boolean,
    hasResult: Boolean,
    isBusy: Boolean,
    lastExportedUri: Uri?,
    onPreserveExifChange: (Boolean) -> Unit,
    onExportFormat: (LocalAiExportFormat) -> Unit,
    onInsertIntoLayerEditor: (() -> Unit)?
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = stringResource(R.string.iopaint_exif_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(
                            if (preserveExif) R.string.iopaint_exif_copy_on else R.string.iopaint_exif_copy_off
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = preserveExif,
                    onCheckedChange = onPreserveExifChange
                )
            }

            if (hasResult) {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.iopaint_export_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LocalAiExportFormat.entries.forEach { fmt ->
                        Button(
                            onClick = { onExportFormat(fmt) },
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.iopaint_btn_save_format, fmt.label))
                        }
                    }
                    if (onInsertIntoLayerEditor != null) {
                        OutlinedButton(
                            onClick = onInsertIntoLayerEditor,
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.iopaint_btn_insert_layer))
                        }
                    }
                }
            }

            if (lastExportedUri != null) {
                Text(
                    text = stringResource(R.string.iopaint_last_export_row, lastExportedUri.toString()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HdStrategyRow(
    selected: IOPaintHdStrategy,
    onSelect: (IOPaintHdStrategy) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.iopaint_hd_strategy_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IOPaintHdStrategy.entries.forEach { strategy ->
                FilterChip(
                    selected = selected == strategy,
                    onClick = { onSelect(strategy) },
                    label = { Text(strategy.label) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SuiteSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range
        )
    }
}

@Composable
private fun IOPaintModelPickerSheetContent(
    capabilities: IOPaintServerCapabilities,
    isSwitchingModel: Boolean,
    onSelectModel: (IOPaintModelInfo) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.iopaint_picker_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onRefresh,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_btn_refresh))
            }
        }

        if (capabilities.disableModelSwitch) {
            Text(
                text = stringResource(R.string.iopaint_picker_switch_disabled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (capabilities.availableModels.isEmpty()) {
            Text(
                text = stringResource(R.string.iopaint_picker_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.iopaint_btn_open_settings))
            }
        } else {
            capabilities.availableModels.forEach { model ->
                val isCurrent = model.name == capabilities.activeModel?.name
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !capabilities.disableModelSwitch && !isSwitchingModel) {
                            onSelectModel(model)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = buildString {
                                    append(stringResource(model.family.labelRes))
                                    if (model.supportsPromptGuidance) {
                                        append(" · ")
                                        append(stringResource(R.string.iopaint_picker_prompt_guided))
                                    }
                                    if (model.supportsOutpainting) {
                                        append(" · ")
                                        append(stringResource(R.string.iopaint_picker_outpaint))
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isCurrent) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = stringResource(R.string.iopaint_active_model_cd),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun IOPaintSetupAndExportLargeFontPreview() {
    MaterialTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IOPaintSetupGateCard(onOpenServerSettings = {})
            ExportAndExifCard(
                preserveExif = true,
                hasResult = true,
                isBusy = false,
                lastExportedUri = null,
                onPreserveExifChange = {},
                onExportFormat = {},
                onInsertIntoLayerEditor = {}
            )
        }
    }
}
