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
import com.danielsapps.suite1337.core.explorer.diff.DiffEndpointSpec
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.network.LocalNetworkAutoGateEffect
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.explorer.diff.FolderVisualDiffScreen
import com.danielsapps.suite1337.ui.explorer.diff.FolderVisualDiffViewModel
import com.danielsapps.suite1337.ui.explorer.watch.WatchFolderRulesScreen
import com.danielsapps.suite1337.ui.explorer.watch.WatchFolderRulesViewModel
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import com.danielsapps.suite1337.ui.remote.terminal.SshTerminalScreen
import com.danielsapps.suite1337.ui.remote.terminal.SshTerminalViewModel

/**
 * Navigation routes for Milestone v1.2.0 SSH/Local Terminal, Watch-Folder Automation Rules,
 * and 2-Folder / Archive Visual Diff.
 */
internal fun NavGraphBuilder.terminalAndWatchRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit
) {
    composable(
        route = AppRoutes.SSH_TERMINAL,
        arguments = listOf(
            navArgument("profileId") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("mode") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.SSH_TERMINAL)) {
            navController.popBackStack()
            return@composable
        }
        val profileId = entry.arguments?.getString("profileId")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val mode = entry.arguments?.getString("mode")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        LocalNetworkAutoGateEffect(requiresLan = mode != "local", key = AppRoutes.SSH_TERMINAL, onGranted = {})
        val vm: SshTerminalViewModel = viewModel(
            factory = SshTerminalViewModel.factory(
                context = context,
                serverConfigRepository = container.serverConfigRepository,
                settingsPreferences = container.appSettingsPreferences,
                rootPrivilegeManager = container.rootPrivilegeManager,
                keygenManager = container.sshKeygenAndVaultManager,
                macroRepository = container.sshCommandMacroRepository,
                initialProfileId = profileId,
                initialMode = mode
            )
        )
        SshTerminalScreen(
            viewModel = vm,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.WATCH_FOLDER_RULES) {
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.WATCH_FOLDER_RULES)
        ) {
            navController.popBackStack()
            return@composable
        }
        val vm: WatchFolderRulesViewModel = viewModel(
            factory = WatchFolderRulesViewModel.factory(
                repository = container.watchFolderRuleRepository,
                coordinator = container.watchFolderCoordinator,
                settingsPreferences = container.appSettingsPreferences
            )
        )
        WatchFolderRulesScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.FOLDER_VISUAL_DIFF,
        arguments = listOf(
            navArgument("leftMount") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("leftPath") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("rightMount") { type = NavType.StringType; defaultValue = ""; nullable = true },
            navArgument("rightPath") { type = NavType.StringType; defaultValue = ""; nullable = true }
        )
    ) { entry ->
        val leftMount = entry.arguments?.getString("leftMount")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
        val leftPath = entry.arguments?.getString("leftPath")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode).orEmpty()
        val rightMount = entry.arguments?.getString("rightMount")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
            ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
        val rightPath = entry.arguments?.getString("rightPath")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode).orEmpty()
        val vm: FolderVisualDiffViewModel = viewModel(
            factory = FolderVisualDiffViewModel.factory(
                engine = container.folderVisualDiffEngine,
                left = DiffEndpointSpec(mountId = leftMount, path = leftPath),
                right = DiffEndpointSpec(mountId = rightMount, path = rightPath)
            )
        )
        FolderVisualDiffScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() }
        )
    }
}
