package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.compose.material.icons.filled.Folder
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultBookmark
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkAutoGateEffect
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.explorer.ExplorerScreen
import com.danielsapps.suite1337.ui.explorer.ExplorerViewModel
import com.danielsapps.suite1337.ui.explorer.crypto.CryptomatorVaultsScreen
import com.danielsapps.suite1337.ui.explorer.crypto.CryptomatorVaultsViewModel
import com.danielsapps.suite1337.ui.explorer.tools.ExplorerBatchRenameScreen
import com.danielsapps.suite1337.ui.explorer.tools.ExplorerBatchRenameViewModel
import com.danielsapps.suite1337.ui.explorer.tools.StorageTreemapScreen
import com.danielsapps.suite1337.ui.explorer.tools.StorageTreemapViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.HexViewerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.HexViewerViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.SqliteViewerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.SqliteViewerViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorScreen
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicReaderScreen
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicReaderViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderScreen
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.DocumentScannerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.DocumentScannerViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.PdfViewerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.PdfViewerViewModel
import com.danielsapps.suite1337.ui.gallery.BatchRenameScreen
import com.danielsapps.suite1337.ui.gallery.BatchRenameViewModel
import com.danielsapps.suite1337.ui.gallery.MediaHealthScannerScreen
import com.danielsapps.suite1337.ui.gallery.MediaHealthScannerViewModel
import com.danielsapps.suite1337.ui.gallery.RecycleBinScreen
import com.danielsapps.suite1337.ui.gallery.RecycleBinViewModel
import com.danielsapps.suite1337.ui.image.BatchImageTab
import java.io.File
import com.danielsapps.suite1337.ui.navigation.*

/**
 * File Explorer, power viewers/editors, vaults, recycle bin, renamers, document scanner and PDF/comic/EPUB readers.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.explorerAndReaderRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    resources: Resources,
    privacyUnlocked: Boolean,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    launchWithSelection: (List<Uri>, String) -> Unit,
    openRepair: (Uri?) -> Unit,
    openSmartShare: (List<Uri>) -> Unit,
    openLocalSend: (List<Uri>) -> Unit,
    openClassifiedUri: (Uri, String?) -> Unit,
    activePaperlessUploadState: MutableState<Triple<File, String, String>?>
) {
    var activePaperlessUpload by activePaperlessUploadState

    // Multi-Tab & Dual-Pane File Explorer Workspace
    composable(
        route = AppRoutes.EXPLORER,
        arguments = listOf(
            navArgument("mountId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("path") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")
            ?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")
            ?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)

        val vm: ExplorerViewModel = viewModel(
            factory = ExplorerViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                transferQueueManager = container.explorerTransferQueueManager,
                recycleBinManager = container.recycleBinManager,
                batchRenameDateFixer = container.batchRenameDateFixer,
                settingsPreferences = container.appSettingsPreferences,
                privacyLockManager = container.privacyLockManager,
                mediaStoreRepository = container.mediaStoreRepository,
                archiveManager = container.archiveManager,
                jobQueueRepository = container.jobQueueRepository,
                apkMetadataAnalyzer = container.apkMetadataAnalyzer,
                remoteStorageCoordinator = container.remoteStorageCoordinator,
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                formatConversionExecutor = container.formatConversionExecutor,
                initialMountId = mountIdArg,
                initialPath = pathArg
            )
        )
        val explorerGuidedController = remember {
            com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                jellyfinApiClient = container.jellyfinApiClient,
                audiobookshelfApiClient = container.audiobookshelfApiClient,
                onAfterSave = { svc, profileId, _ ->
                    if (profileId != null) {
                        container.remoteStorageCoordinator.evictCachesForExtraProfile(
                            com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator.extraMountIdFor(svc, profileId)
                        )
                    } else {
                        container.remoteStorageCoordinator.evictCachesForService(svc)
                    }
                    container.mountRegistry.refreshMounts()
                }
            )
        }
        val explorerImageLoader = container.explorerThumbnailImageLoader
        val queueBadge by container.queueBadgeSummaryFlow.collectAsStateWithLifecycle()
        ExplorerScreen(
            viewModel = vm,
            imageLoader = explorerImageLoader,
            fileTransferManager = container.fileTransferManager,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenInGalleryFolder = { dirPath, hasNomedia ->
                val cleanPath = dirPath.trimEnd('/')
                val folderName = File(cleanPath).name.ifBlank { "Folder" }
                val prefix = if (hasNomedia) {
                    MediaStoreRepository.HIDDEN_BUCKET_PREFIX
                } else {
                    MediaStoreRepository.DISK_BUCKET_PREFIX
                }
                val bucketId = "$prefix$cleanPath"
                if (hasNomedia && !privacyUnlocked) {
                    requestPrivacyUnlock(
                        resources.getString(R.string.nav_privacy_unlock_open_folder, folderName)
                    ) {
                        navController.navigate(AppRoutes.folderDetailRoute(bucketId, folderName))
                    }
                } else {
                    navController.navigate(AppRoutes.folderDetailRoute(bucketId, folderName))
                }
            },
            onOpenInGalleryViewer = { dirPath, hasNomedia, sessionOrUri, displayName ->
                if (com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.isSessionScope(sessionOrUri)) {
                    val launch = {
                        navController.navigate(AppRoutes.mediaViewerRoute(sessionOrUri, displayName))
                    }
                    if (hasNomedia && !privacyUnlocked) {
                        requestPrivacyUnlock(
                            resources.getString(R.string.nav_privacy_unlock_view_file, displayName),
                            launch
                        )
                    } else launch()
                } else {
                    val cleanPath = dirPath.trimEnd('/')
                    val prefix = if (hasNomedia) {
                        MediaStoreRepository.HIDDEN_BUCKET_PREFIX
                    } else {
                        MediaStoreRepository.DISK_BUCKET_PREFIX
                    }
                    val bucketId = "$prefix$cleanPath"
                    if (hasNomedia && !privacyUnlocked) {
                        requestPrivacyUnlock(
                            resources.getString(R.string.nav_privacy_unlock_view_file, displayName)
                        ) {
                            navController.navigate(AppRoutes.mediaViewerRoute(bucketId, displayName))
                        }
                    } else {
                        navController.navigate(AppRoutes.mediaViewerRoute(bucketId, displayName))
                    }
                }
            },
            onOpenInMediaStudio = { uri, panel ->
                navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = panel))
            },
            onOpenInLayerPhotoStudio = { uri ->
                launchWithSelection(listOf(uri), AppRoutes.LAYER_PHOTO_STUDIO)
            },
            onOpenInMerger = { uris ->
                launchWithSelection(uris, AppRoutes.MERGE)
            },
            onOpenInRawLutStudio = { uri ->
                navController.navigate(AppRoutes.rawLutStudioRoute(uri))
            },
            onOpenInBatchImageStudio = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)
                )
            },
            onOpenInMediaPlayer = { uri ->
                navController.navigate(AppRoutes.mediaPlayerRoute(uri))
            },
            onOpenInInspector = { uri ->
                navController.navigate(AppRoutes.inspectorRoute(uri))
            },
            onOpenInRepair = openRepair,
            onOpenInLocalAi = { tool, uri ->
                navController.navigate(AppRoutes.localAiStudioRoute(tool = tool, uri = uri))
            },
            onOpenInAiEnhancer = { uris ->
                launchWithSelection(uris, AppRoutes.aiEnhancerStudioRoute())
            },
            onOpenBatchRenameDateFixer = { uris ->
                launchWithSelection(uris, AppRoutes.BATCH_RENAME)
            },
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onBack = { navController.popBackStack() },
            onOpenInTextEditor = { node ->
                navController.navigate(
                    AppRoutes.textCodeEditorRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                ) { launchSingleTop = true }
            },
            onOpenInHexViewer = { node ->
                navController.navigate(
                    AppRoutes.hexViewerRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                )
            },
            onOpenInSqliteViewer = { node ->
                navController.navigate(
                    AppRoutes.sqliteViewerRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                )
            },
            onOpenInPdfViewer = { node ->
                navController.navigate(
                    AppRoutes.pdfViewerRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                )
            },
            onOpenInComicReader = { node ->
                navController.navigate(
                    AppRoutes.comicReaderRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                )
            },
            onOpenInEpubReader = { node ->
                navController.navigate(
                    AppRoutes.epubReaderRoute(
                        mountId = node.mountId,
                        path = node.path,
                        uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        name = node.name
                    )
                )
            },
            onOpenInLayerStudio = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { node ->
                    val uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse)
                        ?: Uri.fromFile(java.io.File(node.path))
                    launchWithSelection(listOf(uri), AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onOpenTelephonyBackup = if (settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)) {
                { node ->
                    navController.navigate(
                        AppRoutes.telephonyBackupViewerRoute(
                            mountId = node.mountId,
                            path = node.path,
                            uri = node.uriString.takeIf { it.isNotBlank() }?.let(Uri::parse),
                            name = node.name
                        )
                    ) { launchSingleTop = true }
                }
            } else null,
            onOpenKeePassVault = if (settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)) {
                { node ->
                    navController.navigate(
                        AppRoutes.keepassVaultRoute(
                            mountId = node.mountId,
                            path = node.path,
                            name = node.name
                        )
                    ) { launchSingleTop = true }
                }
            } else null,
            fileCryptoBatchCoordinator = container.fileCryptoBatchCoordinator,
            fileCryptoKeyManager = container.fileCryptoKeyManager,
            detachedSignatureVerifier = container.detachedSignatureVerifier,
            onImagesToPdf = { uris ->
                launchWithSelection(uris, AppRoutes.pdfViewerRoute(mode = "IMAGES_TO_PDF"))
            },
            onArchiveToPaperless = if (RemoteServiceId.PAPERLESS_NGX in activeConfiguredRemoteServices) {
                { file, name, mime -> activePaperlessUpload = Triple(file, name, mime) }
            } else null,
            onOpenJobQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onOpenTransfersQueue = { navController.navigate(AppRoutes.TRANSFERS_QUEUE) { launchSingleTop = true } },
            onOpenPreferences = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenHostDeviceFiles = { navController.navigate(AppRoutes.DEVICE_HOST_SERVER) },
            onOpenCloudAccounts = { navController.navigate(AppRoutes.CLOUD_ACCOUNTS) },
            onOpenNextcloudNotes = if (
                settings.isFeatureVisible(AppFeature.NEXTCLOUD_NOTES) &&
                RemoteServiceId.NEXTCLOUD in activeConfiguredRemoteServices
            ) {
                {
                    navController.navigate(
                        AppRoutes.textCodeEditorRoute(
                            mountId = com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils.NOTES_MOUNT_ID,
                            path = "",
                            uri = null,
                            name = null
                        )
                    )
                }
            } else null,
            onOpenCryptomatorVaults = if (settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)) {
                { mId, p ->
                    navController.navigate(AppRoutes.cryptomatorVaultsRoute(mId, p))
                }
            } else null,
            onLockCryptomatorMount = { vaultMountId ->
                val vaultId = vaultMountId.removePrefix(CryptomatorVaultBookmark.MOUNT_ID_PREFIX)
                container.cryptomatorVaultManager.lockVault(vaultId)
            },
            onOpenStorageTreemap = if (settings.isFeatureVisible(AppFeature.STORAGE_TREEMAP)) {
                { mId, p ->
                    navController.navigate(AppRoutes.storageTreemapRoute(mId, p))
                }
            } else null,
            onOpenExplorerBatchRename = if (settings.isFeatureVisible(AppFeature.BATCH_RENAME)) {
                { mId, parentPath, selPaths ->
                    navController.navigate(AppRoutes.explorerBatchRenameRoute(mId, parentPath, selPaths))
                }
            } else null,
            onCompareTwoFiles = if (settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                { rightNode, leftNode ->
                    navController.navigate(
                        AppRoutes.textCodeCompareRoute(
                            mountId = rightNode.mountId,
                            path = rightNode.path,
                            compareMountId = leftNode.mountId,
                            comparePath = leftNode.path
                        )
                    )
                }
            } else null,
            onOpenFolderVisualDiff = { lm, lp, rm, rp ->
                navController.navigate(AppRoutes.folderVisualDiffRoute(lm, lp, rm, rp)) {
                    launchSingleTop = true
                }
            },
            guidedAddServerController = explorerGuidedController,
            mountRegistry = container.mountRegistry,
            apkInstallerCoordinator = container.apkPackageInstallerCoordinator,
            apkIconFetcher = container.apkArchiveIconFetcher,
            activeJobsBadgeCount = queueBadge.activeCount,
            mirroredThumbDbStore = container.mirroredThumbDbStore,
            recursiveThumbnailJobManager = container.recursiveThumbnailJobManager,
            thumbsDbOrphanPruner = container.thumbsDbOrphanPruner,
            onOpenEditsConversionsQueue = {
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                    launchSingleTop = true
                }
            },
            lanGalleryRepository = container.lanGalleryRepository,
            audioSpectrogramAnalyzer = container.audioSpectrogramAnalyzer,
            audioRingtoneSetter = container.audioRingtoneSetter,
            mediaChapterEditorService = container.mediaChapterEditorService
        )
    }

    composable(
        route = AppRoutes.TEXT_CODE_EDITOR,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: TextCodeEditorViewModel = viewModel(
            factory = TextCodeEditorViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                nextcloudNotesRepository = container.nextcloudNotesRepository,
                remoteStorageCoordinator = container.remoteStorageCoordinator,
                liveLogcatEngine = com.danielsapps.suite1337.core.system.appmanager.LiveLogcatStreamEngine(
                    shizukuProvider = { if (container.isShizukuPrivilegeManagerInitialized) container.shizukuPrivilegeManager else null },
                    isShizukuInitialized = { container.isShizukuPrivilegeManagerInitialized },
                    rootProvider = { if (container.isRootPrivilegeManagerInitialized) container.rootPrivilegeManager else null },
                    isRootInitialized = { container.isRootPrivilegeManagerInitialized }
                ),
                sessionManager = container.notepadSessionManager,
                settingsPreferences = container.appSettingsPreferences,
                editConversionRegistry = container.unifiedEditConversionRegistry,
                privacyLockManager = container.privacyLockManager
            )
        )
        val ncNotesConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val ncNotesUsesLan = mountIdArg == com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils.NOTES_MOUNT_ID &&
            LocalNetworkPermissionCoordinator.configUsesLocalLan(ncNotesConfigs[RemoteServiceId.NEXTCLOUD])
        LocalNetworkAutoGateEffect(requiresLan = ncNotesUsesLan, key = mountIdArg, onGranted = {})
        TextCodeEditorScreen(
            viewModel = vm,
            initialMountId = mountIdArg,
            initialPath = pathArg,
            initialUri = uriArg,
            initialName = nameArg,
            voiceMemoEncoder = container.voiceMemoEncoder,
            offlineVoiceDictationEngine = container.offlineVoiceDictationEngine,
            aiTextAssistantEngine = container.aiTextAssistantEngine,
            onOpenInHexViewer = if (settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                { mId, p, u ->
                    navController.navigate(AppRoutes.hexViewerRoute(mountId = mId, path = p, uri = u, name = nameArg))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.TEXT_CODE_COMPARE,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("compareMountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("comparePath") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val compareMountIdArg = entry.arguments?.getString("compareMountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val comparePathArg = entry.arguments?.getString("comparePath")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: TextCodeEditorViewModel = viewModel(
            factory = TextCodeEditorViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                nextcloudNotesRepository = container.nextcloudNotesRepository,
                remoteStorageCoordinator = container.remoteStorageCoordinator,
                liveLogcatEngine = com.danielsapps.suite1337.core.system.appmanager.LiveLogcatStreamEngine(
                    shizukuProvider = { if (container.isShizukuPrivilegeManagerInitialized) container.shizukuPrivilegeManager else null },
                    isShizukuInitialized = { container.isShizukuPrivilegeManagerInitialized },
                    rootProvider = { if (container.isRootPrivilegeManagerInitialized) container.rootPrivilegeManager else null },
                    isRootInitialized = { container.isRootPrivilegeManagerInitialized }
                ),
                sessionManager = container.notepadSessionManager,
                settingsPreferences = container.appSettingsPreferences,
                editConversionRegistry = container.unifiedEditConversionRegistry,
                privacyLockManager = container.privacyLockManager
            )
        )
        val ncNotesConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val ncNotesUsesLan = mountIdArg == com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils.NOTES_MOUNT_ID &&
            LocalNetworkPermissionCoordinator.configUsesLocalLan(ncNotesConfigs[RemoteServiceId.NEXTCLOUD])
        LocalNetworkAutoGateEffect(requiresLan = ncNotesUsesLan, key = mountIdArg, onGranted = {})
        TextCodeEditorScreen(
            viewModel = vm,
            initialMountId = mountIdArg,
            initialPath = pathArg,
            initialCompareMountId = compareMountIdArg,
            initialComparePath = comparePathArg,
            voiceMemoEncoder = container.voiceMemoEncoder,
            offlineVoiceDictationEngine = container.offlineVoiceDictationEngine,
            aiTextAssistantEngine = container.aiTextAssistantEngine,
            onOpenInHexViewer = if (settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                { mId, p, u ->
                    navController.navigate(AppRoutes.hexViewerRoute(mountId = mId, path = p, uri = u))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.CRYPTOMATOR_VAULTS,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: CryptomatorVaultsViewModel = viewModel(
            factory = CryptomatorVaultsViewModel.factory(
                vaultManager = container.cryptomatorVaultManager,
                mountRegistry = container.mountRegistry,
                initialMountId = mountIdArg,
                initialPath = pathArg
            )
        )
        CryptomatorVaultsScreen(
            viewModel = vm,
            onOpenVaultInExplorer = { mId ->
                navController.navigate(AppRoutes.explorerRoute(mountId = mId))
            },
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.STORAGE_TREEMAP,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: StorageTreemapViewModel = viewModel(
            factory = StorageTreemapViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                mediaStoreRepository = container.mediaStoreRepository,
                initialMountId = mountIdArg,
                initialPath = pathArg,
                storageSnapshotDao = container.appDatabase.storageSnapshotDao()
            )
        )
        StorageTreemapScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.EXPLORER_BATCH_RENAME,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("selected") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode).orEmpty()
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode).orEmpty()
        val selectedRaw = entry.arguments?.getString("selected")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode).orEmpty()
        val selectedSet = selectedRaw.split('\n').filter { it.isNotBlank() }.toSet()
        val vm: ExplorerBatchRenameViewModel = viewModel(
            factory = ExplorerBatchRenameViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                settingsPreferences = container.appSettingsPreferences,
                historyDao = container.appDatabase.explorerRenameHistoryDao(),
                mediaStoreRepository = container.mediaStoreRepository,
                mountId = mountIdArg,
                parentPath = pathArg,
                selectedPaths = selectedSet
            )
        )
        ExplorerBatchRenameScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.HEX_VIEWER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: HexViewerViewModel = viewModel(
            factory = HexViewerViewModel.factory(context, container.mountRegistry)
        )
        HexViewerScreen(
            viewModel = vm,
            initialMountId = mountIdArg,
            initialPath = pathArg,
            initialUri = uriArg,
            initialName = nameArg,
            onOpenInTextEditor = if (settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                { mId, p, u, n ->
                    navController.navigate(AppRoutes.textCodeEditorRoute(mountId = mId, path = p, uri = u, name = n))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.SQLITE_VIEWER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: SqliteViewerViewModel = viewModel(
            factory = SqliteViewerViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                apkMetadataAnalyzer = container.apkMetadataAnalyzer
            )
        )
        SqliteViewerScreen(
            viewModel = vm,
            initialMountId = mountIdArg,
            initialPath = pathArg,
            initialUri = uriArg,
            initialName = nameArg,
            aiTextAssistantEngine = container.aiTextAssistantEngine,
            onOpenInHexViewer = if (settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                { mId, p, u, n ->
                    navController.navigate(AppRoutes.hexViewerRoute(mountId = mId, path = p, uri = u, name = n))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // App Manager & Full Installed-App APK/APKS/XAPK Backup & Rollback Suite
    composable(
        route = AppRoutes.APP_MANAGER,
        arguments = listOf(
            navArgument("tab") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("pkg") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val pkgArg = entry.arguments?.getString("pkg")?.takeIf { it.isNotBlank() }
        val initialTab = com.danielsapps.suite1337.ui.system.appmanager.AppManagerTab.fromRouteArg(tabArg)
        val vm: com.danielsapps.suite1337.ui.system.appmanager.AppManagerViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.system.appmanager.AppManagerViewModel.factory(
                context = context,
                inventoryRepository = container.installedAppInventoryRepository,
                actionsController = container.appPrivilegedActionsController,
                destinationWriter = container.appBackupDestinationWriter,
                catalogScanner = container.apkBackupCatalogScanner,
                backupCoordinator = container.appBackupCoordinator,
                restoreInstaller = container.apkBatchRestoreInstaller,
                apkInstallerCoordinator = container.apkPackageInstallerCoordinator,
                mountRegistry = container.mountRegistry,
                settingsPreferences = container.appSettingsPreferences,
                initialTab = initialTab,
                initialPackage = pkgArg
            )
        )
        com.danielsapps.suite1337.ui.system.appmanager.AppManagerScreen(
            viewModel = vm,
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onOpenLogcat = { pkg ->
                navController.navigate(
                    AppRoutes.textCodeEditorRoute(
                        mountId = com.danielsapps.suite1337.core.system.appmanager.LiveLogcatStreamEngine.LOGCAT_MOUNT_ID,
                        path = pkg,
                        name = "Logcat"
                    )
                )
            },
            onOpenPermissionPilot = if (settings.isFeatureVisible(AppFeature.PERMISSION_PILOT)) {
                { pkg ->
                    navController.navigate(AppRoutes.permissionPilotRoute(tab = "apps", pkg = pkg))
                }
            } else null,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onBack = { navController.popBackStack() }
        )
    }

    addPermissionPilotRoute(
        context = context,
        container = container,
        navController = navController,
        settings = settings,
        openSmartShare = openSmartShare
    )

    addSmartOpenWithRoutes(
        context = context,
        container = container,
        navController = navController
    )

    addSystemMaidRoutes(
        context = context,
        container = container,
        navController = navController,
        settings = settings
    )

    addTelephonyBackupRoutes(
        context = context,
        container = container,
        navController = navController,
        settings = settings,
        openLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null
    )

    addKeePassVaultAndExplorerUtilityRoutes(
        context = context,
        container = container,
        navController = navController,
        openRepair = openRepair
    )
    documentAndBookReaderRoutes(
        container = container,
        navController = navController,
        settings = settings,
        context = context,
        activeConfiguredRemoteServices = activeConfiguredRemoteServices,
        requestPrivacyUnlock = requestPrivacyUnlock,
        openClassifiedUri = openClassifiedUri,
        activePaperlessUploadState = activePaperlessUploadState
    )
}
