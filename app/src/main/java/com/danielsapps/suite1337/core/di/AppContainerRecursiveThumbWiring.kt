package com.danielsapps.suite1337.core.di

import android.content.Context
import android.net.ConnectivityManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbNetwork
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailGeneratorFactory
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbnailLocationQueueCoordinator
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionJobText
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.core.worker.WorkManagerRecursiveThumbLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Lazy wiring for `TransfersQueueScreen` Tab 2 and the recursive folder thumbnail generator. */
internal class AppContainerRecursiveThumbWiring(
    private val appContext: Context,
    private val host: AppContainer,
    private val editConversionRunningAndQueued: MutableStateFlow<Pair<Int, Int>>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isServerTransferActive(serverId: String): Boolean =
        SmbTransferActivity.isTransferActive(serverId) || host.unifiedTransferRegistry.hasActiveTransferForServer(serverId)

    val thumbnailLocationQueueCoordinator: ThumbnailLocationQueueCoordinator by lazy {
        ThumbnailLocationQueueCoordinator(
            serverConfigRepository = host.serverConfigRepository,
            mountRegistryProvider = { host.mountRegistry },
            isTransferActive = ::isServerTransferActive
        ).also { coord ->
            val remote = host.remoteStorageCoordinator
            remote.thumbnailLocationQueueCoordinator = coord
            remote.thumbPackManager.folderScheduler.shouldYieldTier2ForMount = { mountId, folderPath ->
                val provider = host.mountRegistry.getMount(mountId)?.providerType ?: ExplorerProviderType.SMB
                coord.hasActiveJobForMount(mountId, provider, folderPath)
            }
        }
    }

    val unifiedEditConversionRegistry: UnifiedEditConversionRegistry by lazy {
        UnifiedEditConversionRegistry().also { reg ->
            scope.launch {
                reg.items.collect { list ->
                    val running = list.count { it.state == EditConversionJobState.RUNNING || it.state == EditConversionJobState.DELAYED }
                    val queued = list.count { it.state == EditConversionJobState.QUEUED }
                    editConversionRunningAndQueued.value = running to queued
                }
            }
        }
    }

    val thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner by lazy {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        fun hasNetwork(): Boolean =
            (host.isNetworkChangeMonitorInitialized && host.networkChangeMonitor.topologyFlow.value.hasAnyNetwork) ||
                connectivity?.activeNetwork != null
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner(
            mirroredStore = host.remoteStorageCoordinator.mirroredThumbDbStore,
            mountRegistryProvider = { host.mountRegistry },
            remoteCoordinatorProvider = { host.remoteStorageCoordinator },
            locationQueueCoordinatorProvider = { thumbnailLocationQueueCoordinator },
            editConversionRegistryProvider = { unifiedEditConversionRegistry },
            isNetworkAvailable = ::hasNetwork,
            requiresLocalNetwork = { mountId ->
                val svc = RemoteStorageCoordinator.serviceIdForMountId(mountId)
                svc != null && LocalNetworkPermissionCoordinator.configUsesLocalLan(host.serverConfigRepository.configsFlow.value[svc])
            },
            isLocalNetworkGranted = { LocalNetworkPermissionCoordinator.isGranted(appContext) },
            isPrivacyLocked = {
                val settings = host.appSettingsPreferences.settingsState.value
                !host.privacyLockManager.isAccessGranted(settings)
            },
            serverConfigRepositoryProvider = { host.serverConfigRepository }
        )
    }

    val recursiveThumbnailJobManager: RecursiveThumbnailJobManager by lazy {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        fun hasNetwork(): Boolean =
            (host.isNetworkChangeMonitorInitialized && host.networkChangeMonitor.topologyFlow.value.hasAnyNetwork) ||
                connectivity?.activeNetwork != null
        val network = RecursiveThumbNetwork(
            isAvailable = ::hasNetwork,
            awaitAvailable = {
                // NetworkChangeMonitor wakes us on Wi-Fi/Ethernet/VPN transitions; poll as a safety net.
                while (!hasNetwork()) {
                    if (host.isNetworkChangeMonitorInitialized) {
                        withTimeoutOrNull(NETWORK_POLL_MS) { host.networkChangeMonitor.topologyFlow.first { it.hasAnyNetwork } }
                    } else {
                        delay(NETWORK_POLL_MS)
                    }
                }
            }
        )
        val locationCoordinator = thumbnailLocationQueueCoordinator
        val factory = RecursiveThumbnailGeneratorFactory(
            coordinatorProvider = { host.remoteStorageCoordinator },
            localFileSystemResolver = { mountId -> host.mountRegistry.getFileSystem(mountId) },
            isPrivacyLocked = {
                val settings = host.appSettingsPreferences.settingsState.value
                !host.privacyLockManager.isAccessGranted(settings)
            },
            requiresLocalNetwork = { mountId ->
                val svc = RemoteStorageCoordinator.serviceIdForMountId(mountId)
                svc != null && LocalNetworkPermissionCoordinator.configUsesLocalLan(host.serverConfigRepository.configsFlow.value[svc])
            },
            isLocalNetworkGranted = { LocalNetworkPermissionCoordinator.isGranted(appContext) },
            network = network,
            isTransferActive = ::isServerTransferActive,
            locationQueueCoordinatorProvider = { locationCoordinator }
        )
        RecursiveThumbnailJobManager(
            scope = scope,
            registry = unifiedEditConversionRegistry,
            generatorFactory = factory::create,
            notificationController = host.editConversionNotificationController,
            notificationTitleAndDetail = { item ->
                EditConversionJobText.title(appContext.resources, item) to
                    EditConversionJobText.notificationDetail(appContext.resources, item)
            },
            locationQueueCoordinator = locationCoordinator
        ).also { it.launcher = WorkManagerRecursiveThumbLauncher(appContext) }
    }

    private companion object {
        const val NETWORK_POLL_MS = 1_500L
    }
}
