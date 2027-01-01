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
import com.danielsapps.suite1337.ui.gallery.BatchRenameScreen
import com.danielsapps.suite1337.ui.gallery.BatchRenameViewModel
import com.danielsapps.suite1337.ui.gallery.MediaHealthScannerScreen
import com.danielsapps.suite1337.ui.gallery.MediaHealthScannerViewModel
import com.danielsapps.suite1337.ui.gallery.RecycleBinScreen
import com.danielsapps.suite1337.ui.gallery.RecycleBinViewModel
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import com.danielsapps.suite1337.ui.security.keepass.KeePassVaultScreen
import com.danielsapps.suite1337.ui.security.keepass.KeePassVaultViewModel

internal fun NavGraphBuilder.addKeePassVaultAndExplorerUtilityRoutes(
    context: Context,
    container: AppContainer,
    navController: NavController,
    openRepair: (Uri?) -> Unit
) {
    composable(
        route = AppRoutes.KEEPASS_VAULT,
        arguments = listOf(
            navArgument("mountId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("path") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("name") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val mountIdArg = entry.arguments?.getString("mountId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val pathArg = entry.arguments?.getString("path")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val nameArg = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: KeePassVaultViewModel = viewModel(
            factory = KeePassVaultViewModel.factory(
                context = context,
                repository = container.keePassVaultRepository,
                mountRegistry = container.mountRegistry,
                settingsPreferences = container.appSettingsPreferences,
                privacyLockManager = container.privacyLockManager,
                autofillController = container.keePassAutofillComponentController,
                initialMountId = mountIdArg,
                initialPath = pathArg,
                initialName = nameArg
            )
        )
        KeePassVaultScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }

    // App Recycle Bin
    composable(AppRoutes.RECYCLE_BIN) {
        val vm: RecycleBinViewModel = viewModel(
            factory = RecycleBinViewModel.factory(
                recycleBinManager = container.recycleBinManager,
                mediaStoreRepository = container.mediaStoreRepository,
                appSettingsPreferences = container.appSettingsPreferences
            )
        )
        RecycleBinScreen(
            viewModel = vm,
            imageLoader = container.wideFormatImageLoader,
            onNavigateBack = { navController.popBackStack() },
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) }
        )
    }

    // Duplicate, Similar-Photo & Corrupted Media Scanner
    composable(AppRoutes.HEALTH_SCANNER) {
        val vm: MediaHealthScannerViewModel = viewModel(
            factory = MediaHealthScannerViewModel.factory(
                scanner = container.mediaHealthScanner,
                repository = container.mediaStoreRepository,
                recycleBinManager = container.recycleBinManager,
                fileOps = container.galleryFileOperations,
                settingsPreferences = container.appSettingsPreferences,
                privacyLockManager = container.privacyLockManager
            )
        )
        MediaHealthScannerScreen(
            viewModel = vm,
            imageLoader = container.wideFormatImageLoader,
            onNavigateBack = { navController.popBackStack() },
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onRepairMediaUri = openRepair
        )
    }

    // Batch Rename & EXIF Date Fixer
    composable(AppRoutes.BATCH_RENAME) {
        val initialUris = androidx.compose.runtime.remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: BatchRenameViewModel = viewModel(
            factory = BatchRenameViewModel.factory(
                fixer = container.batchRenameDateFixer,
                repository = container.mediaStoreRepository,
                inspector = container.mediaInspector,
                aiCoordinator = container.aiVisionAndCloudCoordinator
            )
        )
        BatchRenameScreen(
            viewModel = vm,
            initialUris = initialUris,
            onOpenQuotaSettings = {
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.QUOTAS_LIMITS)) {
                    launchSingleTop = true
                }
            },
            onNavigateBack = { navController.popBackStack() }
        )
    }
}
