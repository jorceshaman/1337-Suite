package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkAutoGateEffect
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerDialog
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.remote.documents.OpdsBookFormat
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.explorer.host.DeviceHostServerScreen
import com.danielsapps.suite1337.ui.explorer.host.DeviceHostServerViewModel
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.remote.cloud.CloudAccountsScreen
import com.danielsapps.suite1337.ui.remote.cloud.CloudAccountsViewModel
import com.danielsapps.suite1337.ui.remote.documents.OpdsBrowserScreen
import com.danielsapps.suite1337.ui.remote.documents.OpdsBrowserViewModel
import com.danielsapps.suite1337.ui.remote.documents.PaperlessBrowserScreen
import com.danielsapps.suite1337.ui.remote.documents.PaperlessBrowserViewModel
import com.danielsapps.suite1337.ui.remote.immich.ImmichBrowserScreen
import com.danielsapps.suite1337.ui.remote.immich.ImmichBrowserViewModel
import com.danielsapps.suite1337.ui.remote.immich.ImmichEditorTarget
import com.danielsapps.suite1337.ui.remote.localsend.LocalSendScreen
import com.danielsapps.suite1337.ui.remote.sync.FolderSyncScreen
import com.danielsapps.suite1337.ui.remote.sync.FolderSyncViewModel
import com.danielsapps.suite1337.ui.studio.StudioPanel
import java.io.File
import com.danielsapps.suite1337.ui.navigation.*

/**
 * Cloud accounts, folder sync, Immich, device host server, LocalSend and document-server browsers.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.remoteServerRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    launchWithSelection: (List<Uri>, String) -> Unit,
    activePaperlessUploadState: MutableState<Triple<File, String, String>?>
) {
    var activePaperlessUpload by activePaperlessUploadState

    // Pure-HTTP Consumer Cloud Drives (OAuth2 PKCE) & AWS SigV4 S3 Accounts Hub
    composable(AppRoutes.CLOUD_ACCOUNTS) {
        val vm: CloudAccountsViewModel = viewModel(
            factory = CloudAccountsViewModel.factory(
                settingsPreferences = container.appSettingsPreferences,
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                networkChangeMonitor = container.networkChangeMonitor,
                serviceQuotaMonitor = container.serviceQuotaMonitor,
                oauthCoordinator = container.oauth2PkceCoordinator,
                remoteStorageCoordinator = container.remoteStorageCoordinator,
                exportDestinationManager = container.exportDestinationManager
            )
        )
        CloudAccountsScreen(
            viewModel = vm,
            onOpenMountInExplorer = { mountId ->
                navController.navigate(AppRoutes.explorerRoute(mountId = mountId))
            },
            onOpenFolderSync = { navController.navigate(AppRoutes.FOLDER_SYNC) },
            onBack = { navController.popBackStack() }
        )
    }

    // MetaCtrl-Style 7-Mode Folder Sync Engine & Dry-Run Diff Preview
    composable(AppRoutes.FOLDER_SYNC) {
        val vm: FolderSyncViewModel = viewModel(
            factory = FolderSyncViewModel.factory(
                context = context,
                folderSyncDao = container.appDatabase.folderSyncDao(),
                folderSyncEngine = container.folderSyncEngine,
                providerRegistry = container.syncStorageProviderRegistry,
                mountRegistry = container.mountRegistry,
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                networkChangeMonitor = container.networkChangeMonitor,
                settingsPreferences = container.appSettingsPreferences,
                privacyLockManager = container.privacyLockManager,
                blockedAppPrivatePaths = container.blockedAppPrivatePaths
            )
        )
        val syncConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val pendingSyncFocus by container.pendingFolderSyncFocusFlow.collectAsStateWithLifecycle()
        val pendingOpenConflictsProfileId by container.pendingFolderSyncOpenConflictsFlow.collectAsStateWithLifecycle()
        val syncUsesLan = syncConfigs.values.any { LocalNetworkPermissionCoordinator.configUsesLocalLan(it) }
        LocalNetworkAutoGateEffect(requiresLan = syncUsesLan, key = AppRoutes.FOLDER_SYNC, onGranted = {})
        FolderSyncScreen(
            viewModel = vm,
            focusRequest = pendingSyncFocus,
            openConflictsForProfileId = pendingOpenConflictsProfileId,
            onConsumeFocusRequest = {
                container.pendingFolderSyncFocusFlow.value = null
                container.pendingFolderSyncOpenConflictsFlow.value = null
            },
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenCloudAccounts = { navController.navigate(AppRoutes.CLOUD_ACCOUNTS) },
            onOpenActivityHub = { navController.navigate(AppRoutes.BATCH_QUEUE) },
            onBack = { navController.popBackStack() }
        )
    }

    // 2-Tier Immich Photo & Video Library Browser
    composable(AppRoutes.IMMICH_BROWSER) {
        val vm: ImmichBrowserViewModel = viewModel(
            factory = ImmichBrowserViewModel.factory(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                networkChangeMonitor = container.networkChangeMonitor,
                serviceQuotaMonitor = container.serviceQuotaMonitor,
                immichApiClient = container.immichApiClient,
                immichMedia3StreamFactory = container.immichMedia3StreamFactory,
                immichWorkingCacheManager = container.immichWorkingCacheManager,
                remoteTransferQueue = container.remoteTransferQueue,
                scopedMediaStorage = container.scopedMediaStorage,
                exportDestinationManager = container.exportDestinationManager,
                settingsPreferences = container.appSettingsPreferences,
                imageLoader = container.remoteImageLoader
            )
        )
        var showImmichSetup by remember { mutableStateOf(false) }
        val immichGuidedController = remember {
            GuidedAddServerController(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver
            )
        }
        if (showImmichSetup) {
            GuidedAddServerDialog(
                controller = immichGuidedController,
                settings = settings,
                initialServiceId = RemoteServiceId.IMMICH,
                forcePrimarySlot = true,
                onDismiss = { showImmichSetup = false },
                onSaved = { showImmichSetup = false }
            )
        }
        val immichConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val immichUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(immichConfigs[RemoteServiceId.IMMICH])
        LocalNetworkAutoGateEffect(requiresLan = immichUsesLan, key = AppRoutes.IMMICH_BROWSER) {
            vm.refreshAll()
        }
        ImmichBrowserScreen(
            viewModel = vm,
            imageLoader = container.remoteImageLoader,
            streamFactory = container.immichMedia3StreamFactory,
            settings = settings,
            onOpenSettings = {
                val configured = container.serverConfigRepository.configsFlow.value[RemoteServiceId.IMMICH]?.hasSavedCredentials == true
                if (configured) {
                    navController.navigate(AppRoutes.SETTINGS)
                } else {
                    showImmichSetup = true
                }
            },
            onOpenActivityHub = { navController.navigate(AppRoutes.BATCH_QUEUE) },
            onOpenExportsInExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                {
                    val exportDir = File(
                        Environment.getExternalStorageDirectory(),
                        ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH
                    )
                    val targetPath = if (exportDir.exists()) exportDir.absolutePath else Environment.getExternalStorageDirectory().absolutePath
                    navController.navigate(AppRoutes.explorerRoute(path = targetPath))
                }
            } else null,
            onOpenInMediaPlayer = if (settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                { uri -> navController.navigate(AppRoutes.mediaPlayerRoute(uri)) }
            } else null,
            onOpenInEditor = { cachedUri, _, target ->
                when (target) {
                    ImmichEditorTarget.MEDIA_STUDIO ->
                        navController.navigate(AppRoutes.mediaStudioRoute(uri = cachedUri, panel = StudioPanel.OVERVIEW))
                    ImmichEditorTarget.LAYER_PHOTO_STUDIO ->
                        launchWithSelection(listOf(cachedUri), AppRoutes.LAYER_PHOTO_STUDIO)
                    ImmichEditorTarget.BATCH_IMAGE_STUDIO ->
                        launchWithSelection(listOf(cachedUri), AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS))
                    ImmichEditorTarget.AI_ENHANCER_STUDIO ->
                        navController.navigate(AppRoutes.aiEnhancerStudioRoute(cachedUri))
                    ImmichEditorTarget.IOPAINT_STUDIO ->
                        navController.navigate(AppRoutes.iopaintStudioRoute(cachedUri))
                    ImmichEditorTarget.VISION_AI_STUDIO ->
                        navController.navigate(AppRoutes.visionAiStudioRoute(uri = cachedUri))
                    ImmichEditorTarget.WORKFLOW_BUILDER ->
                        navController.navigate(AppRoutes.workflowBuilderRoute(cachedUri))
                    ImmichEditorTarget.INSPECTOR ->
                        navController.navigate(AppRoutes.inspectorRoute(cachedUri))
                    ImmichEditorTarget.LOCAL_AI_BG_REMOVER ->
                        navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.BACKGROUND_REMOVER, cachedUri))
                    ImmichEditorTarget.LOCAL_AI_MAGIC_ERASER ->
                        navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.MAGIC_ERASER, cachedUri))
                    ImmichEditorTarget.LOCAL_AI_UPSCALER_FACE ->
                        navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.UPSCALER_AND_FACE, cachedUri))
                    ImmichEditorTarget.LOCAL_AI_OCR ->
                        navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.OFFLINE_OCR, cachedUri))
                    ImmichEditorTarget.LOCAL_AI_AUTO_TAGGER ->
                        navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.AUTO_TAGGER, cachedUri))
                }
            },
            onBack = { navController.popBackStack() }
        )
    }

    // Toggleable On-Device LAN File Server Host (FTP/FTPS, WebDAV, SMB2/3)
    composable(AppRoutes.DEVICE_HOST_SERVER) {
        val vm: DeviceHostServerViewModel = viewModel(
            factory = DeviceHostServerViewModel.factory(
                context = context,
                controller = container.localFileServerController,
                settingsPreferences = container.appSettingsPreferences,
                rootPrivilegeManager = container.rootPrivilegeManager
            )
        )
        DeviceHostServerScreen(
            viewModel = vm,
            onOpenHostedFolderInExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                { rootPath ->
                    navController.navigate(AppRoutes.explorerRoute(path = rootPath))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.LOCALSEND_LAN_DROP) {
        if (!settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            LocalSendScreen(
                controller = container.localSendController,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(AppRoutes.PAPERLESS_BROWSER) {
        if (!settings.isFeatureVisible(AppFeature.PAPERLESS_NGX)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val vm: PaperlessBrowserViewModel = viewModel(
                factory = PaperlessBrowserViewModel.factory(
                    context = context,
                    apiClient = container.paperlessNgxApiClient,
                    serverConfigRepository = container.serverConfigRepository,
                    settingsPreferences = container.appSettingsPreferences
                )
            )
            var showPaperlessSetup by remember { mutableStateOf(false) }
            val paperlessGuidedController = remember {
                GuidedAddServerController(
                    serverConfigRepository = container.serverConfigRepository,
                    endpointResolver = container.twoTierEndpointResolver
                )
            }
            if (showPaperlessSetup) {
                GuidedAddServerDialog(
                    controller = paperlessGuidedController,
                    settings = settings,
                    initialServiceId = RemoteServiceId.PAPERLESS_NGX,
                    forcePrimarySlot = true,
                    onDismiss = { showPaperlessSetup = false },
                    onSaved = { showPaperlessSetup = false }
                )
            }
            val paperlessConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
            val paperlessUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(paperlessConfigs[RemoteServiceId.PAPERLESS_NGX])
            LocalNetworkAutoGateEffect(requiresLan = paperlessUsesLan, key = AppRoutes.PAPERLESS_BROWSER) {
                vm.loadCatalogsAndRefresh()
            }
            PaperlessBrowserScreen(
                viewModel = vm,
                remoteImageLoader = container.remoteImageLoader,
                onOpenPdfFile = { file, name ->
                    navController.navigate(
                        AppRoutes.pdfViewerRoute(uri = Uri.fromFile(file), name = name)
                    )
                },
                onRequestUploadSheet = { file, name ->
                    activePaperlessUpload = Triple(file, name, "application/pdf")
                },
                onOpenScanner = { navController.navigate(AppRoutes.DOCUMENT_SCANNER) },
                onOpenSettings = {
                    val configured = container.serverConfigRepository.configsFlow.value[RemoteServiceId.PAPERLESS_NGX]?.hasSavedCredentials == true
                    if (configured) {
                        navController.navigate(AppRoutes.SETTINGS)
                    } else {
                        showPaperlessSetup = true
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(AppRoutes.OPDS_BROWSER) {
        if (!settings.isFeatureVisible(AppFeature.OPDS_BOOKS_COMICS)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val vm: OpdsBrowserViewModel = viewModel(
                factory = OpdsBrowserViewModel.factory(
                    context = context,
                    catalogClient = container.opdsCatalogClient,
                    serverConfigRepository = container.serverConfigRepository,
                    settingsPreferences = container.appSettingsPreferences,
                    remoteTransferQueue = container.remoteTransferQueue
                )
            )
            var showOpdsSetup by remember { mutableStateOf(false) }
            val opdsGuidedController = remember {
                GuidedAddServerController(
                    serverConfigRepository = container.serverConfigRepository,
                    endpointResolver = container.twoTierEndpointResolver
                )
            }
            if (showOpdsSetup) {
                GuidedAddServerDialog(
                    controller = opdsGuidedController,
                    settings = settings,
                    initialServiceId = RemoteServiceId.OPDS,
                    forcePrimarySlot = true,
                    onDismiss = { showOpdsSetup = false },
                    onSaved = { showOpdsSetup = false }
                )
            }
            val opdsConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
            val opdsUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(opdsConfigs[RemoteServiceId.OPDS])
            LocalNetworkAutoGateEffect(requiresLan = opdsUsesLan, key = AppRoutes.OPDS_BROWSER) {
                vm.loadRootCatalog()
            }
            OpdsBrowserScreen(
                viewModel = vm,
                remoteImageLoader = container.remoteImageLoader,
                onOpenDownloadedBook = { file, name, link ->
                    val fileUri = Uri.fromFile(file)
                    when (link.format) {
                        OpdsBookFormat.EPUB,
                        OpdsBookFormat.MOBI,
                        OpdsBookFormat.AZW3,
                        OpdsBookFormat.FB2 -> navController.navigate(
                            AppRoutes.epubReaderRoute(uri = fileUri, name = name)
                        )
                        OpdsBookFormat.PDF -> navController.navigate(
                            AppRoutes.pdfViewerRoute(uri = fileUri, name = name)
                        )
                        OpdsBookFormat.CBZ,
                        OpdsBookFormat.CBR,
                        OpdsBookFormat.CB7,
                        OpdsBookFormat.CBT -> navController.navigate(
                            AppRoutes.comicReaderRoute(uri = fileUri, name = name)
                        )
                    }
                },
                onOpenSettings = {
                    val configured = container.serverConfigRepository.configsFlow.value[RemoteServiceId.OPDS]?.hasSavedCredentials == true
                    if (configured) {
                        navController.navigate(AppRoutes.SETTINGS)
                    } else {
                        showOpdsSetup = true
                    }
                },
                onBack = { navController.popBackStack() }
            )
        }
    }

    // Unified Resumable Transfers Queue ("Uploads & Downloads")
    composable(
        AppRoutes.TRANSFERS_QUEUE_PATTERN,
        arguments = listOf(androidx.navigation.navArgument("tab") { type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null })
    ) { backStackEntry ->
        val initialQueueTab = com.danielsapps.suite1337.ui.transfer.QueueHubTab.fromRouteArg(backStackEntry.arguments?.getString("tab"))
        val registry = container.unifiedTransferRegistry
        val vm: com.danielsapps.suite1337.ui.transfer.TransfersQueueViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.transfer.TransfersQueueViewModel.Factory(registry)
        )
        var editServerId by remember { mutableStateOf<String?>(null) }
        val editGuidedController = remember {
            GuidedAddServerController(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver
            )
        }
        val activeEditServiceId = editServerId?.let { RemoteServiceId.fromId(it) }
        if (activeEditServiceId != null) {
            GuidedAddServerDialog(
                controller = editGuidedController,
                settings = settings,
                initialServiceId = activeEditServiceId,
                forcePrimarySlot = true,
                onDismiss = { editServerId = null },
                onSaved = {
                    val savedId = activeEditServiceId.id
                    editServerId = null
                    container.notifyServerCredentialsSavedForTransfers(savedId)
                }
            )
        }
        val pendingQueueFocus by container.pendingQueueFocusFlow.collectAsStateWithLifecycle()
        com.danielsapps.suite1337.ui.transfer.TransfersQueueScreen(
            viewModel = vm,
            initialTab = initialQueueTab,
            editConversionRegistry = container.unifiedEditConversionRegistry,
            historyEnabled = settings.transferHistoryRetentionDays > 0,
            deepLinkFocusRequest = pendingQueueFocus,
            onConsumeDeepLinkFocus = { container.pendingQueueFocusFlow.value = null },
            onBack = { navController.popBackStack() },
            onEditServer = { serverId ->
                if (RemoteServiceId.fromId(serverId) != null) {
                    editServerId = serverId
                } else {
                    navController.navigate(AppRoutes.SETTINGS)
                }
            },
            onRevealInFolder = { item ->
                val target = if (item.destParentUri.contains(":") &&
                    !com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger.looksLikeLocalFilePath(item.destParentUri)
                ) {
                    val mount = item.destParentUri.substringBefore(":")
                    val path = item.destParentUri.substringAfter(":")
                    AppRoutes.explorerRoute(mountId = mount, path = path)
                } else {
                    AppRoutes.explorerRoute(path = item.destParentUri)
                }
                navController.navigate(target)
            }
        )
    }
}
