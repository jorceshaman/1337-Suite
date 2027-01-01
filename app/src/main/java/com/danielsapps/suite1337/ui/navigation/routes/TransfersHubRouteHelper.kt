package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerDialog
import com.danielsapps.suite1337.ui.transfer.QueueHubTab
import com.danielsapps.suite1337.ui.transfer.TransfersQueueScreen
import com.danielsapps.suite1337.ui.transfer.TransfersQueueViewModel
import java.io.File

/**
 * Shared 4-tab **Transfers, Activity & Quotas** composable invoked by `TRANSFERS_QUEUE_PATTERN`
 * and legacy `BATCH_QUEUE` / `EDIT_HISTORY` redirect routes.
 */
@Composable
internal fun UnifiedTransfersHubRoute(
    container: AppContainer,
    navController: NavController,
    context: Context,
    settings: AppSettings,
    initialTab: QueueHubTab,
    openClassifiedUri: (Uri, String?) -> Unit
) {
    val resources = LocalResources.current
    val vm: TransfersQueueViewModel = viewModel(
        factory = TransfersQueueViewModel.Factory(
            registry = container.unifiedTransferRegistry,
            historyManager = container.transferConversionHistoryManager,
            serviceQuotaMonitor = container.serviceQuotaMonitor,
            settingsFlow = container.appSettingsPreferences.settingsFlow,
            serverConfigsFlow = container.serverConfigRepository.configsFlow
        )
    )
    val activityVm: ActivityHubViewModel = viewModel(
        factory = ActivityHubViewModel.factory(
            context = context,
            jobQueueRepository = container.jobQueueRepository,
            remoteTransferQueue = container.remoteTransferQueue,
            explorerTransferQueueManager = container.explorerTransferQueueManager,
            activityHistoryRepository = container.activityHistoryRepository,
            serviceQuotaMonitor = container.serviceQuotaMonitor,
            networkChangeMonitor = container.networkChangeMonitor,
            settingsPreferences = container.appSettingsPreferences,
            folderSyncDao = container.appDatabase.folderSyncDao(),
            serverConfigRepository = container.serverConfigRepository,
            multiLaneJobScheduler = container.multiLaneJobScheduler,
            transferNotificationController = container.transferNotificationController
        )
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
    TransfersQueueScreen(
        viewModel = vm,
        initialTab = initialTab,
        editConversionRegistry = container.unifiedEditConversionRegistry,
        activityViewModel = activityVm,
        historyEnabled = settings.saveTransferConversionHistory,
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
            navController.navigate(resolveExplorerRevealRoute(item.destParentUri))
        },
        onOpenOutputUri = { outUri -> openClassifiedUri(outUri, null) },
        onRevealHistoryRecord = { record ->
            val targetPath = record.destParentUri?.takeIf { it.isNotBlank() }
                ?: record.primaryOutputUri?.takeIf { it.isNotBlank() }?.let { raw ->
                    val parsed = runCatching { Uri.parse(raw) }.getOrNull()
                    if (parsed?.scheme == "file") {
                        val file = parsed.path?.let(::File)
                        if (file != null && file.isDirectory) file.absolutePath else file?.parentFile?.absolutePath
                    } else {
                        raw.substringBeforeLast('/', "")
                    }
                }
            if (!targetPath.isNullOrBlank()) {
                navController.navigate(resolveExplorerRevealRoute(targetPath))
            }
        },
        onShareOutputUri = { outUri ->
            runCatching {
                val mime = context.contentResolver.getType(outUri) ?: "*/*"
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, outUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(share, resources.getString(R.string.activity_scr_share_output_chooser))
                )
            }
        },
        onInspectOutputUri = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
            { outUri ->
                val file = if (outUri.scheme == "file") outUri.path?.let(::File) else null
                if ((file != null && (file.isDirectory || ArchiveFormatDetector.isBrowsableArchiveName(file.name))) &&
                    settings.isFeatureVisible(AppFeature.FILE_EXPLORER)
                ) {
                    val path = if (file.isDirectory) file.absolutePath else (file.parentFile?.absolutePath ?: file.absolutePath)
                    navController.navigate(AppRoutes.explorerRoute(path = path))
                } else {
                    navController.navigate(AppRoutes.inspectorRoute(outUri))
                }
            }
        } else null,
        onRerunActivity = { entity ->
            activityVm.rerunHistoryEntry(
                entry = entity,
                onLaunchLocalAi = { toolId, uri ->
                    navController.navigate(AppRoutes.localAiStudioRoute(LocalAiStudioTool.fromId(toolId), uri))
                },
                onLaunchIOPaintStudio = { uri -> navController.navigate(AppRoutes.iopaintStudioRoute(uri)) },
                onLaunchAiEnhancerStudio = { uri -> navController.navigate(AppRoutes.aiEnhancerStudioRoute(uri)) },
                onLaunchVisionAiStudio = { uri -> navController.navigate(AppRoutes.visionAiStudioRoute(uri = uri)) },
                onLaunchSnapOtterStudio = { uri -> navController.navigate(AppRoutes.snapOtterStudioRoute(uri)) },
                onLaunchWorkflowBuilder = { uri -> navController.navigate(AppRoutes.workflowBuilderRoute(uri)) }
            )
        },
        onRetryService = activityVm::retryServiceNow,
        onRetryAllUnreachable = activityVm::retryAllUnreachable,
        onRecheckLocalIp = activityVm::recheckLocalIpNow,
        onOpenSettings = { navController.navigate(AppRoutes.settingsRoute("NETWORK_SERVERS_SYNC")) }
    )
}

private fun resolveExplorerRevealRoute(destParentUri: String): String =
    if (destParentUri.contains(":") && !ResumableTransferLedger.looksLikeLocalFilePath(destParentUri)) {
        val mount = destParentUri.substringBefore(":")
        val path = destParentUri.substringAfter(":")
        AppRoutes.explorerRoute(mountId = mount, path = path)
    } else {
        AppRoutes.explorerRoute(path = destParentUri)
    }
