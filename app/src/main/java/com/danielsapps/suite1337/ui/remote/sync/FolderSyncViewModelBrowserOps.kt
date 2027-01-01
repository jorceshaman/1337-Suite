package com.danielsapps.suite1337.ui.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.sync.LocalSyncDirectFileOps
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * IO folder-browsing and target-option helpers extracted from [FolderSyncViewModel] to keep it under 800 lines.
 */
internal object FolderSyncViewModelBrowserOps {
    fun buildRemoteTargetOptions(
        providerRegistry: SyncStorageProviderRegistry,
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        endpoints: Map<RemoteServiceId, EndpointResolutionSnapshot>,
        settings: AppSettings,
        mounts: List<ExplorerMount>
    ): List<RemoteSyncTargetOption> {
        val unlockedVaultMountIds = mounts
            .filter { it.providerType == ExplorerProviderType.CRYPTOMATOR && it.isGrantValid }
            .mapTo(HashSet()) { it.mountId }
        return providerRegistry.allProviders()
            .mapNotNull { provider ->
                if (provider.providerId.startsWith("p2p:")) {
                    return@mapNotNull RemoteSyncTargetOption(
                        providerId = provider.providerId,
                        serviceId = null,
                        displayName = provider.displayName,
                        isConfigured = true,
                        connectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                        supportsTier1 = true
                    )
                }
                if (provider.providerId in unlockedVaultMountIds) {
                    if (!settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)) return@mapNotNull null
                    val svc = provider.remoteServiceId
                    return@mapNotNull RemoteSyncTargetOption(
                        providerId = provider.providerId,
                        serviceId = svc,
                        displayName = "${provider.displayName} (Cryptomator)",
                        isConfigured = true,
                        connectionState = svc?.let { endpoints[it]?.state },
                        supportsTier1 = svc?.supportsTwoTier == true
                    )
                }
                val svc = provider.remoteServiceId ?: return@mapNotNull null
                val cfg = configs[svc] ?: return@mapNotNull null
                if (!cfg.isActivelyConfigured(settings)) return@mapNotNull null
                RemoteSyncTargetOption(
                    providerId = provider.providerId,
                    serviceId = svc,
                    displayName = cfg.displayLabel.takeIf { it.isNotBlank() } ?: svc.displayName,
                    isConfigured = true,
                    connectionState = endpoints[svc]?.state,
                    supportsTier1 = svc.supportsTwoTier
                )
            }
            .sortedBy { it.displayName }
    }

    fun buildCreateWizardDraft(
        mounts: List<ExplorerMount>,
        remoteTargets: List<RemoteSyncTargetOption>,
        defaultSettings: AppSettings,
        fallbackDirPath: String
    ): SyncProfileWizardDraft {
        val defaultMount = mounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID } ?: mounts.firstOrNull()
        val defaultLocalPath = if (defaultMount != null) {
            if (defaultMount.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                val camera = File(defaultMount.rootPath, "DCIM/Camera")
                if (camera.exists()) camera.absolutePath else defaultMount.rootPath
            } else defaultMount.rootPath
        } else fallbackDirPath
        val defaultProvider = remoteTargets.firstOrNull()
        val defaultConflictPolicy = com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy.entries.firstOrNull {
            it.name.equals(defaultSettings.defaultSyncConflictPolicy, ignoreCase = true)
        } ?: com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy.KEEP_BOTH
        val defaultHashPolicy = com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy
            .fromStored(defaultSettings.defaultSameNameDifferentHashPolicy)
        return SyncProfileWizardDraft(
            isEditing = false,
            localMountId = defaultMount?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
            localPath = defaultLocalPath,
            sourceFolderUris = if (defaultLocalPath.isNotBlank()) listOf(defaultLocalPath) else emptyList(),
            excludedSubfolders = emptyList(),
            multiFolderLayoutMode = com.danielsapps.suite1337.core.remote.sync.MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE,
            remoteProviderId = defaultProvider?.providerId.orEmpty(),
            conflictPolicy = defaultConflictPolicy,
            useHashVerification = defaultSettings.defaultSyncUseHashVerification,
            ignoreDuplicateHashFiles = defaultSettings.defaultSyncIgnoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = defaultHashPolicy,
            remotePath = if (defaultProvider?.serviceId == RemoteServiceId.IMMICH) {
                "${com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider.ALBUMS_ROOT_PATH}/Camera"
            } else "/"
        )
    }

    suspend fun listLocalFolders(
        mountRegistry: MountRegistry,
        mountId: String,
        path: String
    ): Pair<String, List<FolderBrowserEntry>> = withContext(Dispatchers.IO) {
        val fs = mountRegistry.getFileSystem(mountId)
            ?: throw IllegalStateException("Storage mount '$mountId' is unavailable.")
        val normPath = ExplorerPathUtils.normalizePath(path.ifBlank { fs.rootPath })
        val children = fs.listDirectory(normPath, includeHidden = true)
            .filter { it.isDirectory }
            .sortedBy { it.name.lowercase(Locale.US) }
            .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
        normPath to children
    }

    suspend fun listRemoteFolders(
        providerRegistry: SyncStorageProviderRegistry,
        providerId: String,
        path: String
    ): Pair<String, List<FolderBrowserEntry>> = withContext(Dispatchers.IO) {
        val provider = providerRegistry.getById(providerId)
            ?: throw IllegalStateException("Provider '$providerId' unavailable.")
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path.ifBlank { "/" })
        val page = provider.listChangesOrChildren(
            SyncListingRequest(
                parentPathOrId = normPath,
                pageSize = 200,
                includeHidden = false,
                recursive = false
            )
        )
        val folders = page.items
            .filter { it.isFolder }
            .sortedBy { it.name.lowercase(Locale.US) }
            .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
        normPath to folders
    }

    suspend fun loadChildFoldersForTree(
        mountRegistry: MountRegistry,
        mountId: String,
        folderPath: String,
        includeHidden: Boolean
    ): List<FolderBrowserEntry> = withContext(Dispatchers.IO) {
        val normPath = SyncFolderSelectionAlgebra.normalizeFolderPath(folderPath)
        val fs = mountRegistry.getFileSystem(mountId)
        val useDirect = LocalSyncDirectFileOps.shouldUseDirectFileAccess(
            providerType = fs?.providerType ?: ExplorerProviderType.LOCAL_DIRECT,
            normalizedRoot = normPath
        )
        if (useDirect) {
            val dir = File(normPath)
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return@withContext emptyList()
            return@withContext children
                .filter { child ->
                    child.isDirectory && (includeHidden || !child.name.startsWith(".")) && child.canRead()
                }
                .sortedBy { it.name.lowercase(Locale.US) }
                .map { child ->
                    FolderBrowserEntry(
                        name = child.name,
                        fullPath = SyncFolderSelectionAlgebra.normalizeFolderPath(child.absolutePath)
                    )
                }
        }
        val activeFs = fs ?: return@withContext emptyList()
        runCatching {
            activeFs.listDirectory(normPath, includeHidden = includeHidden)
                .filter { it.isDirectory }
                .sortedBy { it.name.lowercase(Locale.US) }
                .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
        }.getOrDefault(emptyList())
    }
}
