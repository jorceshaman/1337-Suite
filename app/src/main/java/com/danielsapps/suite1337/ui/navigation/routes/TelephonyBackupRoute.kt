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
import com.danielsapps.suite1337.ui.backup.telephony.TelephonyBackupScreen
import com.danielsapps.suite1337.ui.backup.telephony.TelephonyBackupViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.telephony.TelephonyBackupViewerScreen
import com.danielsapps.suite1337.ui.explorer.viewers.telephony.TelephonyBackupViewerViewModel
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec

internal fun NavGraphBuilder.addTelephonyBackupRoutes(
    context: Context,
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    openLocalSend: ((List<Uri>) -> Unit)?
) {
    composable(
        route = AppRoutes.SMS_CALL_BACKUP,
        arguments = listOf(
            navArgument("tab") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) {
        val vm: TelephonyBackupViewModel = viewModel(
            factory = TelephonyBackupViewModel.factory(
                context = context,
                configRepository = container.telephonyBackupConfigRepository,
                coordinator = container.telephonyBackupCoordinator,
                roleController = container.temporarySmsRoleController,
                mountRegistry = container.mountRegistry,
                settingsPreferences = container.appSettingsPreferences,
                privilegedController = container.permissionPrivilegedController
            )
        )
        TelephonyBackupScreen(
            viewModel = vm,
            onOpenBackupViewer = { info ->
                navController.navigate(
                    AppRoutes.telephonyBackupViewerRoute(
                        mountId = info.mountId,
                        path = info.path,
                        name = info.fileName
                    )
                ) { launchSingleTop = true }
            },
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.TELEPHONY_BACKUP_VIEWER,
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
        val vm: TelephonyBackupViewerViewModel = viewModel(
            factory = TelephonyBackupViewerViewModel.factory(
                context = context,
                mountRegistry = container.mountRegistry,
                archiveManager = container.archiveManager
            )
        )
        TelephonyBackupViewerScreen(
            viewModel = vm,
            initialMountId = mountIdArg,
            initialPath = pathArg,
            initialUri = uriArg,
            initialName = nameArg,
            onBack = { navController.popBackStack() }
        )
    }
}
