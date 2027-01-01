package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import com.danielsapps.suite1337.ui.system.maid.StorageSwiperScreen
import com.danielsapps.suite1337.ui.system.maid.StorageSwiperViewModel
import com.danielsapps.suite1337.ui.system.maid.SystemMaidScreen
import com.danielsapps.suite1337.ui.system.maid.SystemMaidViewModel
import com.danielsapps.suite1337.ui.trimconvert.EditorToolMode

internal fun NavGraphBuilder.addSystemMaidRoutes(
    context: Context,
    container: AppContainer,
    navController: NavController,
    settings: AppSettings
) {
    composable(
        route = AppRoutes.SYSTEM_MAID,
        arguments = listOf(
            navArgument("tab") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) {
        val vm: SystemMaidViewModel = viewModel(
            factory = SystemMaidViewModel.factory(
                context = context,
                configRepository = container.systemMaidConfigRepository,
                corpseFinderScanner = container.corpseFinderScanner,
                appCacheCleanerEngine = container.appCacheCleanerEngine,
                systemFilterCleanerEngine = container.systemFilterCleanerEngine,
                sqliteVacuumOptimizer = container.sqliteVacuumOptimizer,
                storageSnapshotDao = container.appDatabase.storageSnapshotDao(),
                mountRegistry = container.mountRegistry,
                settingsPreferences = container.appSettingsPreferences,
                editConversionRegistry = container.unifiedEditConversionRegistry,
                mediaStoreRepository = container.mediaStoreRepository,
                thumbDbStoreProvider = {
                    if (container.isRemoteStorageCoordinatorInitialized) {
                        container.remoteStorageCoordinator.mirroredThumbDbStore
                    } else null
                }
            )
        )
        SystemMaidScreen(
            viewModel = vm,
            onOpenSwiper = { mountId, path, preset ->
                navController.navigate(AppRoutes.storageSwiperRoute(mountId, path, preset)) {
                    launchSingleTop = true
                }
            },
            onOpenExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                { mountId, path ->
                    navController.navigate(AppRoutes.explorerRoute(mountId, path)) {
                        launchSingleTop = true
                    }
                }
            } else null,
            onOpenDeduplicator = if (settings.isFeatureVisible(AppFeature.HEALTH_SCANNER)) {
                { navController.navigate(AppRoutes.HEALTH_SCANNER) { launchSingleTop = true } }
            } else null,
            onOpenPhotoSqueeze = if (settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                {
                    navController.navigate(AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)) {
                        launchSingleTop = true
                    }
                }
            } else null,
            onOpenVideoSqueeze = if (settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                {
                    navController.navigate(AppRoutes.trimConvertRoute(EditorToolMode.CONVERT)) {
                        launchSingleTop = true
                    }
                }
            } else null,
            onOpenAppManager = if (settings.isFeatureVisible(AppFeature.APP_MANAGER)) {
                {
                    navController.navigate(AppRoutes.appManagerRoute()) {
                        launchSingleTop = true
                    }
                }
            } else null,
            onOpenStorageTreemap = if (settings.isFeatureVisible(AppFeature.STORAGE_TREEMAP)) {
                {
                    navController.navigate(AppRoutes.storageTreemapRoute()) {
                        launchSingleTop = true
                    }
                }
            } else null,
            onOpenQueue = if (settings.isFeatureVisible(AppFeature.TRANSFERS_QUEUE)) {
                {
                    navController.navigate(
                        AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)
                    ) { launchSingleTop = true }
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.STORAGE_SWIPER,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("preset") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val presetArg = entry.arguments?.getString("preset")?.takeIf { it.isNotBlank() }
        val vm: StorageSwiperViewModel = viewModel(
            factory = StorageSwiperViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                systemMaidConfigRepository = container.systemMaidConfigRepository,
                mediaStoreRepository = container.mediaStoreRepository,
                thumbDbStoreProvider = {
                    if (container.isRemoteStorageCoordinatorInitialized) {
                        container.remoteStorageCoordinator.mirroredThumbDbStore
                    } else null
                },
                remoteStorageCoordinatorProvider = {
                    if (container.isRemoteStorageCoordinatorInitialized) container.remoteStorageCoordinator else null
                },
                initialMountId = mountIdArg,
                initialPath = pathArg,
                initialPreset = presetArg
            )
        )
        StorageSwiperScreen(
            viewModel = vm,
            localImageLoader = container.wideFormatImageLoader,
            remoteExplorerImageLoader = container.explorerThumbnailImageLoader,
            onBack = { navController.popBackStack() }
        )
    }
}
