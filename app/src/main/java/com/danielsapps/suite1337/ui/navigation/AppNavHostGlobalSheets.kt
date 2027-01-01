package com.danielsapps.suite1337.ui.navigation

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionBatchSpec
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSessionPasswordStore
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.share.IncomingShareBatch
import com.danielsapps.suite1337.core.share.IncomingShareRouter
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.ui.ai.speech.CaptionLrcReviewSheet
import com.danielsapps.suite1337.ui.ai.speech.CaptionReviewContextMode
import com.danielsapps.suite1337.ui.ai.tagging.AutoTagLibrarySheet
import com.danielsapps.suite1337.ui.ai.tagging.AutoTagSheetRequest
import com.danielsapps.suite1337.ui.conversion.ConvertFormatSheet
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.remote.documents.PaperlessUploadSheet
import com.danielsapps.suite1337.ui.remote.localsend.LocalSendIncomingPromptDialog
import com.danielsapps.suite1337.ui.remote.localsend.LocalSendQuickSendSheet
import com.danielsapps.suite1337.ui.share.IncomingShareActionSheet
import com.danielsapps.suite1337.ui.share.SmartShareBottomSheet
import com.danielsapps.suite1337.ui.studio.StudioPanel
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun AppNavHostGlobalSheets(
    container: AppContainer,
    navController: NavHostController,
    settings: AppSettings,
    resources: Resources,
    navScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    privacyUnlocked: Boolean,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    incomingShareBatch: IncomingShareBatch?,
    isSavingIncomingCopyState: MutableState<Boolean>,
    incomingSaveStatusState: MutableState<String?>,
    activeConversionSourcesState: MutableState<List<ConversionSourceRef>?>,
    activeSmartShareUrisState: MutableState<List<Uri>>,
    activeLocalSendUrisState: MutableState<List<Uri>>,
    activeBatchLookTargetsState: MutableState<List<com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget>>,
    activePaperlessUploadState: MutableState<Triple<File, String, String>?>,
    pendingPaperlessQueueCount: Int,
    activeCaptionSheetRequestState: MutableState<CaptionReviewSheetRequest?>,
    activeAutoTagSheetRequestState: MutableState<AutoTagSheetRequest?>,
    onLyricsRefresh: () -> Unit,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    launchWithSelection: (List<Uri>, String) -> Unit,
    openRepair: (Uri?) -> Unit,
    openSmartShare: (List<Uri>) -> Unit,
    openLocalSend: (List<Uri>) -> Unit,
    stageUriAndOpenPaperlessUpload: (Uri, String, String) -> Unit,
    advancePaperlessQueue: () -> Unit
) {
    val context: Context = LocalContext.current

    incomingShareBatch?.let { batch ->
        val defaultUploadTarget = remember(activeConfiguredRemoteServices) {
            activeConfiguredRemoteServices.firstOrNull { it.supportsTransferUploads }
        }
        IncomingShareActionSheet(
            batch = batch,
            settings = settings,
            isSavingCopy = isSavingIncomingCopyState.value,
            saveStatusMessage = incomingSaveStatusState.value,
            onPlayOrView = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.primaryItem?.let { primary ->
                    navController.navigate(AppRoutes.mediaViewerStandaloneRoute(primary.stagedUri, primary.mimeType))
                }
            },
            onOpenInStudio = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val primary = selectedBatch.primaryItem ?: return@IncomingShareActionSheet
                when {
                    primary.isImage && selectedBatch.uris.size == 1 ->
                        navController.navigate(AppRoutes.mediaStudioRoute(uri = primary.stagedUri, panel = StudioPanel.PHOTO))
                    primary.isImage -> launchWithSelection(selectedBatch.uris, AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS))
                    primary.isAudioLike ->
                        navController.navigate(AppRoutes.mediaStudioRoute(uri = primary.stagedUri, panel = StudioPanel.AUDIO_FX))
                    else ->
                        navController.navigate(AppRoutes.mediaStudioRoute(uri = primary.stagedUri, panel = StudioPanel.OVERVIEW))
                }
            },
            onAiEnhanceImages = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val imageUris = selectedBatch.items.filter { it.isImage }.map { it.stagedUri }
                if (imageUris.isNotEmpty()) launchWithSelection(imageUris, AppRoutes.aiEnhancerStudioRoute())
            },
            onOpenInMerger = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val mergeable = selectedBatch.items.filter { it.isVideo || it.isAudioLike }.map { it.stagedUri }
                if (mergeable.isNotEmpty()) launchWithSelection(mergeable, AppRoutes.MERGE)
            },
            onOpenInRawLutStudio = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.items.firstOrNull { it.isImage }?.stagedUri?.let { primaryImg ->
                    navController.navigate(AppRoutes.rawLutStudioRoute(primaryImg))
                }
            },
            onOpenInExplorerOrArchive = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.home_tool_file_explorer_title))
                        )
                    }
                } else {
                    selectedBatch.primaryItem?.let { primary ->
                        navController.navigate(AppRoutes.explorerRoute(path = primary.stagedFile?.parentFile?.absolutePath))
                    }
                }
            },
            onOpenInTextEditor = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_text_code_editor))
                        )
                    }
                } else {
                    selectedBatch.primaryItem?.let { primary ->
                        navController.navigate(AppRoutes.textCodeEditorRoute(uri = primary.stagedUri, name = primary.displayName))
                    }
                }
            },
            onOpenInSqliteViewer = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_sqlite_apk_inspector))
                        )
                    }
                } else {
                    selectedBatch.primaryItem?.let { primary ->
                        navController.navigate(AppRoutes.sqliteViewerRoute(uri = primary.stagedUri, name = primary.displayName))
                    }
                }
            },
            onInspectAndInstallApk = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.primaryItem?.let { primary ->
                    container.apkPackageInstallerCoordinator.openForIncomingFileOrUri(
                        uri = primary.stagedUri,
                        displayName = primary.displayName,
                        stagedFile = primary.stagedFile
                    )
                }
            },
            onOpenInHexViewer = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_hex_viewer))
                        )
                    }
                } else {
                    selectedBatch.primaryItem?.let { primary ->
                        navController.navigate(AppRoutes.hexViewerRoute(uri = primary.stagedUri, name = primary.displayName))
                    }
                }
            },
            onOpenInPdfViewer = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.primaryItem?.let { primary ->
                    navController.navigate(AppRoutes.pdfViewerRoute(uri = primary.stagedUri, name = primary.displayName))
                }
            },
            onOpenInComicReader = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.primaryItem?.let { primary ->
                    navController.navigate(AppRoutes.comicReaderRoute(uri = primary.stagedUri, name = primary.displayName))
                }
            },
            onOpenInEpubReader = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                selectedBatch.primaryItem?.let { primary ->
                    navController.navigate(AppRoutes.epubReaderRoute(uri = primary.stagedUri, name = primary.displayName))
                }
            },
            onConvertImagesToPdf = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val imageUris = selectedBatch.items.filter { it.isImage }.map { it.stagedUri }
                if (imageUris.isNotEmpty()) launchWithSelection(imageUris, AppRoutes.pdfViewerRoute(mode = "IMAGES_TO_PDF"))
            },
            onArchiveToPaperless = if (RemoteServiceId.PAPERLESS_NGX in activeConfiguredRemoteServices) {
                { selectedBatch ->
                    container.incomingShareRouter.dismiss()
                    val primary = selectedBatch.primaryItem ?: return@IncomingShareActionSheet
                    val directFile = primary.stagedFile?.takeIf { it.isFile }
                    if (directFile != null) {
                        activePaperlessUploadState.value = Triple(directFile, primary.displayName, primary.mimeType.ifBlank { "application/pdf" })
                    } else {
                        stageUriAndOpenPaperlessUpload(primary.stagedUri, primary.displayName, primary.mimeType)
                    }
                }
            } else null,
            onImportOnnxModel = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_onnx_model_manager))
                        )
                    }
                } else {
                    selectedBatch.primaryItem?.let { primary ->
                        navController.navigate(AppRoutes.onnxModelManagerRoute(importUri = primary.stagedUri))
                    }
                }
            },
            onOpenInLocalAi = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val primary = selectedBatch.primaryItem ?: return@IncomingShareActionSheet
                val targetRoute = AppRoutes.localAiStudioRoute(uri = primary.stagedUri)
                if (DrawerDestinationRegistry.isRouteAccessible(targetRoute, settings, activeConfiguredRemoteServices)) {
                    navController.navigate(targetRoute)
                } else {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_group_local_remote_ai))
                        )
                    }
                }
            },
            onOpenInWorkflow = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                if (!settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)) {
                    navScope.launch {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.nav_snackbar_feature_disabled_named, resources.getString(R.string.drawer_item_workflow_builder))
                        )
                    }
                } else {
                    val imageUris = selectedBatch.items.filter { it.isImage }.map { it.stagedUri }
                    if (imageUris.isNotEmpty()) launchWithSelection(imageUris, AppRoutes.workflowBuilderRoute(imageUris.first()))
                }
            },
            onUploadToRemote = if (defaultUploadTarget != null) {
                { selectedBatch ->
                    container.incomingShareRouter.dismiss()
                    navScope.launch {
                        val remotePrefix = settings.autoUploadRemotePath.trim().trim('/')
                        selectedBatch.items.forEach { item ->
                            val safeName = IncomingShareRouter.sanitizeIncomingDisplayName(item.displayName)
                            val remotePath = if (remotePrefix.isBlank()) "/$safeName" else "/$remotePrefix/$safeName"
                            container.remoteTransferQueue.enqueueTransfer(
                                RemoteTransferRequest(
                                    serviceId = defaultUploadTarget,
                                    direction = RemoteTransferDirection.UPLOAD,
                                    title = resources.getString(R.string.incoming_share_upload_title, item.displayName),
                                    localUriOrPath = item.stagedUri.toString(),
                                    remotePath = remotePath,
                                    mimeType = item.mimeType,
                                    totalBytes = item.sizeBytes,
                                    allowCellularOverride = settings.allowMobileDataTransfers
                                )
                            )
                        }
                        navController.navigate(AppRoutes.TRANSFERS_QUEUE)
                    }
                }
            } else null,
            onSmartShareOptimize = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                openSmartShare(selectedBatch.uris)
            },
            onInspectMetadata = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                navController.navigate(AppRoutes.inspectorRoute(selectedBatch.primaryItem?.stagedUri))
            },
            onRepairMedia = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                openRepair(selectedBatch.primaryItem?.stagedUri)
            },
            onSaveCopyToGallery = { selectedBatch ->
                if (!isSavingIncomingCopyState.value) {
                    isSavingIncomingCopyState.value = true
                    incomingSaveStatusState.value = null
                    navScope.launch {
                        container.incomingShareRouter.saveBatchToGallery(selectedBatch)
                            .onSuccess { savedUris ->
                                container.mediaStoreRepository.refresh()
                                container.incomingShareRouter.dismiss()
                                snackbarHostState.showSnackbar(
                                    resources.getQuantityString(R.plurals.nav_saved_files_to_folder, savedUris.size, savedUris.size)
                                )
                            }
                            .onFailure { err -> incomingSaveStatusState.value = UserFriendlyErrorMapper.map(err).asString(context) }
                        isSavingIncomingCopyState.value = false
                    }
                }
            },
            onConvertFormat = { selectedBatch ->
                container.incomingShareRouter.dismiss()
                val refs = FormatConversionRegistry.fromIncomingShare(selectedBatch)
                if (refs.isNotEmpty()) activeConversionSourcesState.value = refs
            },
            onDismiss = { container.incomingShareRouter.dismiss() }
        )
    }

    activeConversionSourcesState.value?.let { sources ->
        ConvertFormatSheet(
            sources = sources,
            settings = settings,
            onDismiss = { activeConversionSourcesState.value = null },
            onConfirm = { target, options, password ->
                activeConversionSourcesState.value = null
                val secretKey = if (password != null && password.isNotEmpty()) {
                    ArchiveSessionPasswordStore.ephemeralJobKey().also { key ->
                        container.archiveManager.passwordStore.putPassword(key, password)
                    }
                } else null
                val spec = FormatConversionBatchSpec(
                    targetId = target.id,
                    domain = target.domain,
                    sources = sources,
                    options = options.copy(ephemeralSecretKey = secretKey)
                )
                val targetLabel = resources.getString(target.labelRes)
                val title = if (sources.size == 1) {
                    resources.getString(R.string.conversion_job_title_single, sources.first().displayName, targetLabel)
                } else {
                    resources.getString(R.string.conversion_job_title_batch, sources.size, targetLabel)
                }
                navScope.launch {
                    container.jobQueueRepository.enqueueFormatConversionBatch(spec = spec, title = title)
                    val msg = if (sources.size == 1) resources.getString(R.string.conversion_queued_snackbar)
                    else resources.getString(R.string.conversion_queued_snackbar_multi, sources.size)
                    val result = snackbarHostState.showSnackbar(msg, actionLabel = resources.getString(R.string.conversion_view_action))
                    if (result == SnackbarResult.ActionPerformed) {
                        navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                            launchSingleTop = true
                        }
                    }
                }
            }
        )
    }

    if (activeSmartShareUrisState.value.isNotEmpty() && settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
        SmartShareBottomSheet(
            uris = activeSmartShareUrisState.value,
            inspector = container.mediaInspector,
            optimizer = container.smartShareOptimizer,
            dispatcher = container.shareDispatcher,
            settings = settings,
            storage = container.scopedMediaStorage,
            onDismiss = { activeSmartShareUrisState.value = emptyList() },
            onTryRepairUri = if (settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) openRepair else null,
            onSendViaLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                { uris ->
                    activeSmartShareUrisState.value = emptyList()
                    openLocalSend(uris)
                }
            } else null
        )
    }

    if (activeLocalSendUrisState.value.isNotEmpty() && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
        LocalSendQuickSendSheet(
            uris = activeLocalSendUrisState.value,
            controller = container.localSendController,
            onOpenFullLocalSend = { navController.navigate(AppRoutes.LOCALSEND_LAN_DROP) },
            onDismiss = { activeLocalSendUrisState.value = emptyList() }
        )
    }

    if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
        val localSendState by container.localSendController.uiState.collectAsStateWithLifecycle()
        localSendState.pendingIncomingPrompt?.let { incomingPrompt ->
            LocalSendIncomingPromptDialog(
                prompt = incomingPrompt,
                onAccept = { container.localSendController.respondToIncomingPrompt(true) },
                onDecline = { container.localSendController.respondToIncomingPrompt(false) }
            )
        }
    }

    activePaperlessUploadState.value?.let { (uploadFile, uploadName, uploadMime) ->
        if (DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) {
            key(uploadFile.absolutePath) {
                PaperlessUploadSheet(
                    file = uploadFile,
                    displayFileName = uploadName,
                    mimeType = uploadMime,
                    apiClient = container.paperlessNgxApiClient,
                    remainingCount = pendingPaperlessQueueCount,
                    onDismiss = advancePaperlessQueue,
                    onArchivedSuccess = {
                        navScope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.paperless_upload_succeeded)) }
                    }
                )
            }
        }
    }

    activeCaptionSheetRequestState.value?.let { req ->
        val aiCaps by container.localAiModelRepository.availableCapabilities.collectAsStateWithLifecycle()
        CaptionLrcReviewSheet(
            sourceUri = req.sourceUri,
            displayName = req.displayName,
            mode = req.mode,
            coordinator = container.speechSubtitleCoordinator,
            exportDestinationManager = container.exportDestinationManager,
            settings = settings,
            isLocalSpeechModelInstalled = LocalAiCapability.SPEECH_TO_SUBTITLES in aiCaps,
            configuredRemoteServices = activeConfiguredRemoteServices,
            isHiddenNomedia = req.isHiddenNomedia,
            trackTitle = req.trackTitle,
            trackArtist = req.trackArtist,
            trackAlbum = req.trackAlbum,
            aiTextAssistantEngine = container.aiTextAssistantEngine,
            onIndexCompletedCues = if (req.mode == CaptionReviewContextMode.SUBTITLES_VIDEO) {
                { cues ->
                    navScope.launch {
                        container.videoSpokenSearchIndexer.indexCuesForVideo(req.sourceUri.toString(), cues)
                    }
                }
            } else null,
            onOpenModelManager = { cap ->
                activeCaptionSheetRequestState.value = null
                navController.navigate(AppRoutes.onnxModelManagerRoute(cap))
            },
            onAttachSubtitleFile = req.onAttachSubtitle?.let { attach ->
                { srtUri, name ->
                    attach(srtUri, name)
                    activeCaptionSheetRequestState.value = null
                }
            },
            onSaveSyncedLyrics = if (req.mode == CaptionReviewContextMode.LYRICS_MUSIC) {
                { lrcRaw, _ ->
                    navScope.launch {
                        container.lyricsRepository.saveCachedLyrics(req.sourceUri, lrcRaw, fromAiGenerated = true)
                        onLyricsRefresh()
                    }
                }
            } else null,
            onDismiss = { activeCaptionSheetRequestState.value = null }
        )
    }

    activeAutoTagSheetRequestState.value?.let { sheetRequest ->
        AutoTagLibrarySheet(
            request = sheetRequest,
            coordinator = container.libraryAutoTagCoordinator,
            localAiModelRepository = container.localAiModelRepository,
            visionCoordinator = container.aiVisionAndCloudCoordinator,
            settings = settings,
            privacyUnlocked = privacyUnlocked,
            configuredRemoteServices = activeConfiguredRemoteServices,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenAutoTaggerModelManager = {
                activeAutoTagSheetRequestState.value = null
                navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER))
            },
            onOpenActivityHub = {
                activeAutoTagSheetRequestState.value = null
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                    launchSingleTop = true
                }
            },
            onOpenQuotaSettings = {
                activeAutoTagSheetRequestState.value = null
                navController.navigate(AppRoutes.SETTINGS)
            },
            onDismiss = { activeAutoTagSheetRequestState.value = null }
        )
    }

    val globalApkSheetState by container.apkPackageInstallerCoordinator.sheetState.collectAsStateWithLifecycle()
    val globalPropsNodeState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<com.danielsapps.suite1337.core.explorer.fs.ExplorerNode?>(null) }
    val currentRouteForApk = navController.currentBackStackEntry?.destination?.route
    if (globalApkSheetState != null && currentRouteForApk?.startsWith("explorer") != true) {
        com.danielsapps.suite1337.ui.explorer.ApkInspectAndInstallSheet(
            state = globalApkSheetState!!,
            coordinator = container.apkPackageInstallerCoordinator,
            onViewArchiveContents = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                { node ->
                    val parent = node.path.substringBeforeLast('/').ifBlank { "/" }
                    navController.navigate(AppRoutes.explorerRoute(path = parent))
                }
            } else null,
            onOpenProperties = { node -> globalPropsNodeState.value = node },
            onShareApk = openSmartShare,
            onNotice = { msg -> navScope.launch { snackbarHostState.showSnackbar(msg.asString(context)) } },
            onDismiss = container.apkPackageInstallerCoordinator::dismissSheet
        )
    }
    globalPropsNodeState.value?.let { propsNode ->
        com.danielsapps.suite1337.ui.explorer.StandaloneFilePropertiesSheet(
            node = propsNode,
            mountRegistry = container.mountRegistry,
            onDismiss = { globalPropsNodeState.value = null }
        )
    }

    if (activeBatchLookTargetsState.value.isNotEmpty() && settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) {
        com.danielsapps.suite1337.ui.studio.photo.stack.BatchApplyLookSheet(
            targets = activeBatchLookTargetsState.value,
            lookRepository = container.photoLookRepository,
            batchApplier = container.photoStackBatchApplier,
            onOpenQueueTab2 = {
                navController.navigate(
                    AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)
                ) { launchSingleTop = true }
            },
            onDismiss = { activeBatchLookTargetsState.value = emptyList() }
        )
    }
}
