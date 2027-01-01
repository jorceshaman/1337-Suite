package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.books.BooksDocsShelfScreen
import com.danielsapps.suite1337.ui.books.BooksDocsShelfViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicReaderScreen
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicReaderViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderScreen
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.DocumentScannerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.DocumentScannerViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.PdfViewerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.PdfViewerViewModel
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import java.io.File

/**
 * PDF viewer, document scanner, comic reader, EPUB reader, and Books & Docs shelf routes.
 * Extracted from [explorerAndReaderRoutes] to keep every navigation file `< 800` lines.
 */
internal fun NavGraphBuilder.documentAndBookReaderRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    openClassifiedUri: (Uri, String?) -> Unit,
    activePaperlessUploadState: MutableState<Triple<File, String, String>?>
) {
    var activePaperlessUpload by activePaperlessUploadState

    composable(
        route = AppRoutes.PDF_VIEWER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("mode") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
            val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val modeArg = entry.arguments?.getString("mode")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            val pendingUris = remember { container.gallerySelectionHolder.consumePendingUris() }
            val vm: PdfViewerViewModel = viewModel(
                factory = PdfViewerViewModel.factory(
                    context = context,
                    mountRegistry = container.mountRegistry,
                    playbackProgressStore = container.playbackProgressStore,
                    exportDestinationManager = container.exportDestinationManager,
                    settingsPreferences = container.appSettingsPreferences,
                    localAiImageEngine = container.localAiImageEngine,
                    ocrCacheStore = container.pdfOcrPageCacheStore,
                    preOcrAndSyncManager = container.scannedPdfPreOcrAndSyncManager,
                    translationCoordinator = container.documentTranslationCoordinator,
                    editConversionRegistry = container.unifiedEditConversionRegistry,
                    secretVault = container.secretVault
                )
            )
            LaunchedEffect(pendingUris, modeArg) {
                if (pendingUris.isNotEmpty() && modeArg.equals("IMAGES_TO_PDF", ignoreCase = true)) {
                    vm.setImagesToPdfSelection(pendingUris)
                }
            }
            val paperlessConfigured = RemoteServiceId.PAPERLESS_NGX in activeConfiguredRemoteServices
            PdfViewerScreen(
                viewModel = vm,
                initialMountId = mountIdArg,
                initialPath = pathArg,
                initialUri = uriArg,
                initialName = nameArg,
                initialMode = modeArg,
                isPaperlessConfigured = paperlessConfigured,
                liveReaderAloudController = container.liveReaderAloudController,
                ebookToM4bGenerator = container.ebookToM4bGenerator,
                readAlongSyncController = container.readAlongSyncController,
                folderAudioSessionController = container.folderAudioSessionController,
                aiVisionAndCloudCoordinator = container.aiVisionAndCloudCoordinator,
                aiTextAssistantEngine = container.aiTextAssistantEngine,
                onOpenScanner = { navController.navigate(AppRoutes.DOCUMENT_SCANNER) },
                onOpenOcrModelManager = {
                    navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.LOCAL_OCR))
                },
                onOpenTtsModelManager = {
                    navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.NEURAL_TTS))
                },
                onArchiveToPaperless = if (paperlessConfigured) {
                    { file, name -> activePaperlessUpload = Triple(file, name, "application/pdf") }
                } else null,
                onOpenExportedUri = { uri -> openClassifiedUri(uri, null) },
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(AppRoutes.DOCUMENT_SCANNER) {
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val vm: DocumentScannerViewModel = viewModel(
                factory = DocumentScannerViewModel.factory(
                    context = context,
                    exportDestinationManager = container.exportDestinationManager,
                    localAiImageEngine = container.localAiImageEngine,
                    mediaStoreRepository = container.mediaStoreRepository,
                    mediaTagDao = container.appDatabase.mediaTagDao(),
                    editConversionRegistry = container.unifiedEditConversionRegistry,
                    settingsPreferences = container.appSettingsPreferences,
                    folderSyncDao = container.appDatabase.folderSyncDao(),
                    privacyLockManager = container.privacyLockManager
                )
            )
            val pendingScanUris = remember { container.gallerySelectionHolder.consumePendingScannerUris() }
            LaunchedEffect(pendingScanUris) {
                if (pendingScanUris.isNotEmpty()) vm.importImageUris(pendingScanUris)
            }
            val paperlessConfigured = RemoteServiceId.PAPERLESS_NGX in activeConfiguredRemoteServices
            DocumentScannerScreen(
                viewModel = vm,
                isPaperlessConfigured = paperlessConfigured,
                onOpenExportedPdf = { uri -> openClassifiedUri(uri, null) },
                onArchiveToPaperless = if (paperlessConfigured) {
                    { file, name -> activePaperlessUpload = Triple(file, name, "application/pdf") }
                } else null,
                onOpenAiEnhancer = if (settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                    { uri -> navController.navigate(AppRoutes.aiEnhancerStudioRoute(uri)) { launchSingleTop = true } }
                } else null,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(
        route = AppRoutes.COMIC_READER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
            val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val vm: ComicReaderViewModel = viewModel(
                factory = ComicReaderViewModel.factory(
                    context = context,
                    archiveManager = container.archiveManager,
                    playbackProgressStore = container.playbackProgressStore,
                    settingsPreferences = container.appSettingsPreferences,
                    mountRegistry = container.mountRegistry,
                    localAiImageEngine = container.localAiImageEngine,
                    ocrCacheStore = container.pdfOcrPageCacheStore
                )
            )
            ComicReaderScreen(
                viewModel = vm,
                initialMountId = mountIdArg,
                initialPath = pathArg,
                initialUri = uriArg,
                initialName = nameArg,
                readAlongSyncController = container.readAlongSyncController,
                folderAudioSessionController = container.folderAudioSessionController,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(
        route = AppRoutes.EPUB_READER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val uriArg = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
            val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val vm: EpubReaderViewModel = viewModel(
                factory = EpubReaderViewModel.factory(
                    context = context,
                    archiveManager = container.archiveManager,
                    playbackProgressStore = container.playbackProgressStore,
                    settingsPreferences = container.appSettingsPreferences,
                    mountRegistry = container.mountRegistry
                )
            )
            EpubReaderScreen(
                viewModel = vm,
                initialMountId = mountIdArg,
                initialPath = pathArg,
                initialUri = uriArg,
                initialName = nameArg,
                liveReaderAloudController = container.liveReaderAloudController,
                ebookToM4bGenerator = container.ebookToM4bGenerator,
                readAlongSyncController = container.readAlongSyncController,
                readAlongBookSyncManager = container.readAlongBookSyncManager,
                folderAudioSessionController = container.folderAudioSessionController,
                aiTextAssistantEngine = container.aiTextAssistantEngine,
                onOpenTransfersQueue = {
                    navController.navigate(AppRoutes.TRANSFERS_QUEUE) { launchSingleTop = true }
                },
                onOpenTtsModelManager = {
                    navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.NEURAL_TTS))
                },
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(route = AppRoutes.BOOKS_DOCS_SHELF) {
        if (!settings.isFeatureVisible(AppFeature.BOOKS_DOCS_SHELF)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val vm: BooksDocsShelfViewModel = viewModel(
                factory = BooksDocsShelfViewModel.factory(
                    context = context,
                    settingsPreferences = container.appSettingsPreferences,
                    folderVisibilityRepository = container.folderVisibilityRepository,
                    playbackProgressDao = container.appDatabase.playbackProgressDao(),
                    opdsCatalogClient = container.opdsCatalogClient,
                    paperlessNgxApiClient = container.paperlessNgxApiClient,
                    serverConfigRepository = container.serverConfigRepository
                )
            )
            BooksDocsShelfScreen(
                viewModel = vm,
                remoteImageLoader = container.remoteImageLoader,
                onOpenEpub = { uri, title -> navController.navigate(AppRoutes.epubReaderRoute(uri = uri, name = title)) },
                onOpenPdf = { uri, title -> navController.navigate(AppRoutes.pdfViewerRoute(uri = uri, name = title)) },
                onOpenComic = { uri, title -> navController.navigate(AppRoutes.comicReaderRoute(uri = uri, name = title)) },
                onOpenTextDoc = { uri, title -> navController.navigate(AppRoutes.textCodeEditorRoute(uri = uri, name = title)) },
                onOpenOpdsBrowser = { navController.navigate(AppRoutes.OPDS_BROWSER) },
                onOpenPaperlessBrowser = { navController.navigate(AppRoutes.PAPERLESS_BROWSER) },
                onRequestPrivacyUnlock = requestPrivacyUnlock,
                onRefreshTtsAvailability = { container.liveReaderAloudController.refreshModelAvailability() },
                onEnqueueNeuralM4b = { entry, opts ->
                    vm.stageAndOpenEntry(entry) { uri, ext, title ->
                        val fileName = "${title.ifBlank { entry.title }}.${ext.ifBlank { entry.extension }}"
                        container.ebookToM4bGenerator.enqueue(uri, fileName, opts)
                    }
                },
                onOpenTtsModelManager = {
                    navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.NEURAL_TTS))
                }
            )
        }
    }
}
