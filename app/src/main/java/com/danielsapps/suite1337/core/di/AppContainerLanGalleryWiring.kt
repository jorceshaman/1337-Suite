package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDuplicateTreeMerger
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbRoot
import com.danielsapps.suite1337.core.gallery.lan.LAN_GALLERY_SNAPSHOT_FILE_NAME
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository
import com.danielsapps.suite1337.core.gallery.lan.LanGallerySnapshotCache
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

internal object AppContainerLanGalleryWiring {

    fun createLanGalleryRepository(
        appContext: Context,
        host: AppContainer,
        maintenanceScope: CoroutineScope
    ): LanGalleryRepository {
        val retriggerFlow = merge(
            host.serverConfigRepository.configsFlow.map { configs ->
                "cfg:${configs.hashCode()}"
            }.distinctUntilChanged(),
            host.serverConfigRepository.extraProfilesFlow.map { extras ->
                "ext:${extras.hashCode()}"
            }.distinctUntilChanged(),
            host.networkChangeMonitor.topologyFlow.map { topo ->
                "net:${topo.hasAnyNetwork}:${topo.hasLanOrVpn}"
            }.distinctUntilChanged()
        )
        return LanGalleryRepository(
            dao = host.appDatabase.includedNetworkGalleryFolderDao(),
            snapshotCache = LanGallerySnapshotCache(
                File(appContext.filesDir, LAN_GALLERY_SNAPSHOT_FILE_NAME)
            ),
            settingsFlow = host.appSettingsPreferences.settingsFlow,
            privacyUnlockedFlow = host.privacyLockManager.isUnlocked,
            isLocalNetworkPermissionGranted = {
                LocalNetworkPermissionCoordinator.isGranted(appContext)
            },
            resolveFileSystemAndMount = { rawMountId ->
                host.remoteStorageCoordinator.awaitServerConfigsLoaded()
                val canonicalId = host.remoteStorageCoordinator.resolveCanonicalMountId(rawMountId) ?: rawMountId
                val mount = host.mountRegistry.getMount(canonicalId)
                    ?: host.remoteStorageCoordinator.activeExplorerMounts()
                        .firstOrNull { it.first.mountId == canonicalId }?.first
                val fs = host.mountRegistry.getFileSystem(canonicalId)
                    ?: host.remoteStorageCoordinator.fileSystemForMountId(canonicalId)
                mount to fs
            },
            isMountCurrentlyReachable = { mount -> mount != null },
            enqueueThumbnailsJob = { rawMountId, providerType, remotePath, displayLabel, _ ->
                val canonicalId = host.remoteStorageCoordinator.resolveCanonicalMountId(rawMountId) ?: rawMountId
                val canonicalServerLabel = host.remoteStorageCoordinator.serverLabelForMountId(canonicalId)
                val spec = RecursiveThumbJobSpec(
                    jobId = "lan_thumb_${UUID.randomUUID()}",
                    mountId = canonicalId,
                    providerTypeName = providerType.name,
                    rootLabel = displayLabel,
                    roots = listOf(RecursiveThumbRoot(path = remotePath, name = displayLabel)),
                    options = RecursiveThumbOptions(
                        skipExisting = true,
                        includeVideos = true,
                        includeHiddenSubfolders = false
                    ),
                    serverLabelOrHost = canonicalServerLabel,
                    shareOrVolumeLabel = ""
                )
                host.recursiveThumbnailJobManager.enqueue(spec)
            },
            scope = maintenanceScope,
            awaitCredentialsReady = {
                host.remoteStorageCoordinator.awaitServerConfigsLoaded()
            },
            mirroredThumbDbStoreProvider = {
                host.remoteStorageCoordinator.mirroredThumbDbStore
            },
            canonicalServerLabelProvider = { rawMountId ->
                val canonicalId = host.remoteStorageCoordinator.resolveCanonicalMountId(rawMountId) ?: rawMountId
                host.remoteStorageCoordinator.serverLabelForMountId(canonicalId)
            },
            serverConfigsProvider = {
                host.serverConfigRepository.configsFlow.value to host.serverConfigRepository.extraProfilesFlow.value
            },
            retriggerFlow = retriggerFlow
        )
    }

    suspend fun runStartupLanAndThumbRepair(host: AppContainer) {
        host.serverConfigRepository.awaitInitialSnapshot()
        val configs = host.serverConfigRepository.configsFlow.value
        val extras = host.serverConfigRepository.extraProfilesFlow.value
        runCatching {
            MirroredThumbDuplicateTreeMerger.mergeDuplicateServerTrees(
                store = host.remoteStorageCoordinator.mirroredThumbDbStore,
                primaryConfigs = configs,
                extraProfiles = extras
            )
        }
        runCatching {
            host.lanGalleryRepository.repairPersistedRegistrationsAndSnapshot()
        }
    }
}
