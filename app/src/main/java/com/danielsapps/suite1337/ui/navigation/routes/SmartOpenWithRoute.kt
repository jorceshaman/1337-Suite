package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.ui.gallery.viewer.QuickCropSaveResult
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropOverlay
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropSaver
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import com.danielsapps.suite1337.ui.system.openwith.SmartOpenTab
import com.danielsapps.suite1337.ui.system.openwith.SmartOpenWithScreen
import com.danielsapps.suite1337.ui.system.openwith.SmartOpenWithViewModel
import kotlinx.coroutines.launch

internal fun NavGraphBuilder.addSmartOpenWithRoutes(
    context: Context,
    container: AppContainer,
    navController: NavController
) {
    composable(
        route = AppRoutes.SMART_OPEN_WITH,
        arguments = listOf(
            navArgument("tab") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = SmartOpenTab.fromRouteArg(tabArg)
        val vm: SmartOpenWithViewModel = viewModel(
            factory = SmartOpenWithViewModel.factory(
                context = context,
                repository = container.smartOpenRulesRepository,
                aliasController = container.smartOpenAliasController,
                verifiedLinksController = container.verifiedAppLinksController,
                settingsPreferences = container.appSettingsPreferences,
                initialTab = initialTab
            )
        )
        SmartOpenWithScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.QUICK_CROP,
        arguments = listOf(
            navArgument("uri") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val rawUri = NavArgCodec.decodeOrNull(entry.arguments?.getString("uri"))
        val rawName = NavArgCodec.decodeOrNull(entry.arguments?.getString("name"))
        val targetUri = rawUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (targetUri == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.smart_open_popup_quick_crop_missing_uri))
            }
            return@composable
        }

        val displayName = rawName?.takeIf { it.isNotBlank() }
            ?: targetUri.lastPathSegment?.substringAfterLast('/')
            ?: "photo.jpg"
        val ext = displayName.substringAfterLast('.', "jpg").lowercase()
        val syntheticItem = remember(targetUri, displayName) {
            GalleryMediaItem(
                id = "quick_crop:$targetUri",
                mediaStoreId = null,
                uri = targetUri,
                displayName = displayName,
                mimeType = "image/${if (ext == "jpg") "jpeg" else ext}",
                extension = ext,
                sizeBytes = 0L,
                width = 0,
                height = 0,
                durationMs = 0L,
                dateModifiedSec = 0L,
                dateTakenMs = 0L,
                bucketId = "smart_open_quick_crop",
                bucketName = "Smart Open",
                relativePath = "",
                isVideo = false,
                mediaFamily = MediaFamily.IMAGE
            )
        }
        val scope = rememberCoroutineScope()
        var isSaving by remember { mutableStateOf(false) }

        QuickPhotoCropOverlay(
            item = syntheticItem,
            mountRegistry = container.mountRegistry,
            remoteStorageCoordinator = container.remoteStorageCoordinator,
            transcoder = container.imageFormatTranscoder,
            isSaving = isSaving,
            onDismiss = { navController.popBackStack() },
            onSave = { cropState, saveMode ->
                if (!isSaving) {
                    isSaving = true
                    scope.launch {
                        val result = QuickPhotoCropSaver.executeSave(
                            context = context,
                            item = syntheticItem,
                            cropState = cropState,
                            saveMode = saveMode,
                            transcoder = container.imageFormatTranscoder,
                            scopedStorage = container.scopedMediaStorage,
                            exportDestinationManager = container.exportDestinationManager,
                            mountRegistry = container.mountRegistry,
                            remoteStorageCoordinator = container.remoteStorageCoordinator
                        )
                        isSaving = false
                        if (result is QuickCropSaveResult.Success) {
                            runCatching { container.mediaStoreRepository.refresh() }
                            navController.popBackStack()
                        }
                    }
                }
            }
        )
    }
}
