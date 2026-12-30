package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity

/**
 * Builds a production [RecursiveFolderThumbnailGenerator] for a [RecursiveThumbJobSpec]: resolves the mount's
 * filesystem / SMB client, wires `PremadeThumbDbSeeder`, the shared single-flight map, the interactive-demand
 * probe, transfer yielding, network parking, and `LocalNetworkPermissionCoordinator` gating for LAN mounts.
 */
class RecursiveThumbnailGeneratorFactory(
    private val coordinatorProvider: () -> RemoteStorageCoordinator,
    private val localFileSystemResolver: (String) -> ExplorerFileSystem?,
    private val isPrivacyLocked: () -> Boolean,
    private val requiresLocalNetwork: (String) -> Boolean,
    private val isLocalNetworkGranted: () -> Boolean,
    private val network: RecursiveThumbNetwork,
    private val isTransferActive: (String) -> Boolean = { SmbTransferActivity.isTransferActive(it) },
    private val locationQueueCoordinatorProvider: (() -> ThumbnailLocationQueueCoordinator)? = null
) {
    suspend fun create(
        spec: RecursiveThumbJobSpec,
        control: RecursiveThumbJobControl,
        resume: Boolean
    ): RecursiveFolderThumbnailGenerator? {
        if (requiresLocalNetwork(spec.mountId) && !isLocalNetworkGranted()) return null
        val coordinator = coordinatorProvider()
        val canonicalMountId = if (!spec.providerType.isLocal) {
            coordinator.resolveCanonicalMountId(spec.mountId) ?: spec.mountId
        } else spec.mountId
        val fs = localFileSystemResolver(canonicalMountId) ?: coordinator.fileSystemForMountId(canonicalMountId) ?: return null
        val store = coordinator.mirroredThumbDbStore
        val thumbManager = coordinator.thumbPackManager
        val smbClient = if (spec.providerType == ExplorerProviderType.SMB) coordinator.smbClientForMountId(canonicalMountId) else null
        if (spec.providerType == ExplorerProviderType.SMB && smbClient == null) return null
        val locationCoordinator = locationQueueCoordinatorProvider?.invoke()
        val locationKey = locationCoordinator?.resolveQueueKey(spec.copy(mountId = canonicalMountId))
        val canonicalServerLabel = if (!spec.providerType.isLocal) {
            coordinator.serverLabelForMountId(canonicalMountId)
        } else ""
        val safeShareOrVol = if (spec.providerType == ExplorerProviderType.SAF_TREE) spec.shareOrVolumeLabel else ""
        val backend = ExplorerFsRecursiveThumbBackend(
            fs = fs,
            mountId = canonicalMountId,
            store = store,
            thumbManager = thumbManager,
            smbClient = smbClient,
            serverLabelOrHost = canonicalServerLabel,
            shareOrVolumeLabel = safeShareOrVol
        )
        val seeder = PremadeRecursiveFolderSeeder(
            store = store,
            premade = coordinator.premadeThumbDbSeeder,
            packStore = coordinator.universalThumbPackStore,
            mountId = spec.mountId,
            sidecarReaderFor = backend::sidecarReader
        )
        // A resumed attempt (WorkManager retry / FGS timeout checkpoint / Retry button) always continues from
        // the thumbnails already stored instead of rebuilding them.
        val options = if (resume) spec.options.copy(skipExisting = true) else spec.options
        return RecursiveFolderThumbnailGenerator(
            store = store,
            backend = backend,
            options = options,
            control = control,
            seeder = seeder,
            singleFlight = SchedulerRecursiveSingleFlight(thumbManager.folderScheduler),
            hasInteractiveDemand = { thumbManager.folderScheduler.hasInteractiveDemandForMount(spec.mountId) },
            isTransferActive = isTransferActive,
            network = network,
            isPrivacyLocked = isPrivacyLocked,
            onThumbsWritten = { nodes ->
                nodes.forEach { n ->
                    thumbManager.notifyThumbReady(spec.mountId, ExplorerPathUtils.parentPath(n.path, "/") ?: "/", n.path)
                }
            },
            locationKeyId = locationKey?.keyId ?: BackgroundThumbWork.DEFAULT_LOCATION_KEY,
            isLocationTransferActive = locationKey?.let { key ->
                { locationCoordinator.isTransferActiveForLocation(key) }
            }
        )
    }
}
