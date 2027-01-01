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
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.system.permissions.PermissionPilotScreen
import com.danielsapps.suite1337.ui.system.permissions.PermissionPilotTab
import com.danielsapps.suite1337.ui.system.permissions.PermissionPilotViewModel

internal fun NavGraphBuilder.addPermissionPilotRoute(
    context: Context,
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    openSmartShare: (List<Uri>) -> Unit
) {
    composable(
        route = AppRoutes.PERMISSION_PILOT,
        arguments = listOf(
            navArgument("tab") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("pkg") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val pkgArg = entry.arguments?.getString("pkg")?.takeIf { it.isNotBlank() }
        val initialTab = PermissionPilotTab.fromRouteArg(tabArg)
        val vm: PermissionPilotViewModel = viewModel(
            factory = PermissionPilotViewModel.factory(
                context = context,
                scanner = container.permissionPilotScanner,
                privilegedController = container.permissionPrivilegedController,
                watcherRepository = container.permissionWatcherRepository,
                auditExporter = container.permissionAuditExporter,
                settingsPreferences = container.appSettingsPreferences,
                initialTab = initialTab,
                initialPackage = pkgArg
            )
        )
        PermissionPilotScreen(
            viewModel = vm,
            onSmartShare = openSmartShare,
            onOpenManifestInEditor = { uri, name ->
                navController.navigate(AppRoutes.textCodeEditorRoute(uri = uri, name = name))
            },
            onOpenInAppManager = if (settings.isFeatureVisible(AppFeature.APP_MANAGER)) {
                { pkg ->
                    navController.navigate(AppRoutes.appManagerRoute(tab = "installed", pkg = pkg))
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }
}
