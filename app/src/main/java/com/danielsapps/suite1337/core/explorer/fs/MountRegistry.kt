package com.danielsapps.suite1337.core.explorer.fs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.explorer.PersistedSafMount
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveVirtualFileSystem
import com.danielsapps.suite1337.core.explorer.privileged.RootFileSystem
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuFileSystem
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Central registry of active File Explorer mounts across [LocalDirectFileSystem] volumes
 * and persisted [SafFileSystem] (`OpenDocumentTree`) SD cards / USB OTG / scoped folders.
 */
class MountRegistry(
    private val context: Context?,
    private val settingsPreferences: AppSettingsPreferences?,
    private val shizukuPrivilegeManager: ShizukuPrivilegeManager? = null,
    private val rootPrivilegeManager: RootPrivilegeManager? = null,
    private val remoteStorageCoordinator: RemoteStorageCoordinator? = null,
    private val shizukuManagerProvider: (() -> ShizukuPrivilegeManager)? = null,
    private val rootManagerProvider: (() -> RootPrivilegeManager)? = null,
    private val remoteCoordinatorProvider: (() -> RemoteStorageCoordinator?)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileSystems = ConcurrentHashMap<String, ExplorerFileSystem>()
    private val virtualArchiveMounts = ConcurrentHashMap<String, Pair<ExplorerMount, ArchiveVirtualFileSystem>>()
    private val cryptomatorMounts = ConcurrentHashMap<String, Pair<ExplorerMount, com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem>>()

    @Volatile
    private var shizukuObserverStarted = false
    @Volatile
    private var rootObserverStarted = false
    @Volatile
    private var remoteObserverStarted = false

    private val _mounts = MutableStateFlow<List<ExplorerMount>>(emptyList())
    val mounts: StateFlow<List<ExplorerMount>> = _mounts.asStateFlow()

    private val _quotas = MutableStateFlow<Map<String, ExplorerStorageQuota>>(emptyMap())
    val quotas: StateFlow<Map<String, ExplorerStorageQuota>> = _quotas.asStateFlow()
    private val locationQuotaCache = ConcurrentHashMap<String, Pair<Long, ExplorerStorageQuota>>()

    suspend fun queryCachedQuotaForLocation(mountId: String, currentPath: String): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) {
            val fs = getFileSystem(mountId) ?: return@withContext null
            val normPath = ExplorerPathUtils.normalizePath(currentPath)
            val cacheKey = if (fs is com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem) {
                val seg = normPath.trim('/').substringBefore('/', "")
                "$mountId::smb::$seg"
            } else {
                "$mountId::root"
            }
            val now = System.currentTimeMillis()
            if (!fs.providerType.isLocal) {
                locationQuotaCache[cacheKey]?.let { (cachedAt, quota) ->
                    if ((now - cachedAt) in 0L until LOCATION_QUOTA_CACHE_TTL_MS) {
                        return@withContext quota
                    }
                }
                val remoteSnap = resolveRemoteCoordinatorIfVisible()?.endpointStateForMountId(mountId)
                if (remoteSnap != null &&
                    remoteSnap.state == TwoTierConnectionState.UNREACHABLE &&
                    remoteSnap.lastResolvedAtMs > 0L
                ) {
                    return@withContext locationQuotaCache[cacheKey]?.second ?: _quotas.value[mountId]
                }
            } else {
                _quotas.value[mountId]?.let { return@withContext it }
            }
            val quota = runCatching {
                if (fs is com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem) {
                    fs.getStorageQuotaForPath(normPath) ?: fs.getStorageQuota()
                } else {
                    fs.getStorageQuota()
                }
            }.getOrNull() ?: return@withContext locationQuotaCache[cacheKey]?.second ?: _quotas.value[mountId]
            locationQuotaCache[cacheKey] = now to quota
            _quotas.value = _quotas.value + (mountId to quota)
            quota
        }

    private fun resolveShizukuIfEnabled(enable: Boolean): ShizukuPrivilegeManager? =
        shizukuPrivilegeManager ?: if (enable) shizukuManagerProvider?.invoke() else null

    private fun resolveRootIfEnabled(enable: Boolean): RootPrivilegeManager? =
        rootPrivilegeManager ?: if (enable) rootManagerProvider?.invoke() else null

    private fun resolveRemoteCoordinatorIfVisible(): RemoteStorageCoordinator? {
        if (remoteStorageCoordinator != null) return remoteStorageCoordinator
        val s = settingsPreferences?.settingsState?.value ?: return null
        return if (s.hasAnyVisibleRemoteStorageFeature()) remoteCoordinatorProvider?.invoke() else null
    }

    init {
        if (context != null) {
            refreshSyncMounts(persistedSafRaw = settingsPreferences?.settingsState?.value?.explorerSafMountsRaw.orEmpty())
            settingsPreferences?.let { prefs ->
                scope.launch {
                    val loaded = runCatching { prefs.awaitLoadedSettings() }.getOrNull()
                    if (loaded != null) {
                        val fileExplorerVisible = loaded.isFeatureVisible(AppFeature.FILE_EXPLORER)
                        resolveShizukuIfEnabled(loaded.explorerEnableShizuku && fileExplorerVisible)
                            ?.setOptInEnabled(loaded.explorerEnableShizuku && fileExplorerVisible)
                        resolveRootIfEnabled(loaded.explorerEnableRoot && fileExplorerVisible)
                            ?.setOptInEnabled(loaded.explorerEnableRoot && fileExplorerVisible)
                        refreshMounts(loaded.explorerSafMountsRaw)
                    } else {
                        refreshQuotas()
                    }
                }
                scope.launch {
                    prefs.settingsFlow
                        .map {
                            listOf(
                                it.explorerEnableShizuku.toString(),
                                it.explorerEnableRoot.toString(),
                                it.showAllFeatures.toString(),
                                it.hiddenFeatureIds.sorted().joinToString(",")
                            ).joinToString("|")
                        }
                        .distinctUntilChanged()
                        .collect {
                            val current = prefs.settingsState.value
                            val fileExplorerVisible = current.isFeatureVisible(AppFeature.FILE_EXPLORER)
                            val shizuku = resolveShizukuIfEnabled(current.explorerEnableShizuku && fileExplorerVisible)
                            shizuku?.setOptInEnabled(current.explorerEnableShizuku && fileExplorerVisible)
                            val root = resolveRootIfEnabled(current.explorerEnableRoot && fileExplorerVisible)
                            root?.setOptInEnabled(current.explorerEnableRoot && fileExplorerVisible)
                            ensurePrivilegedObservers(shizuku, root)
                            ensureRemoteObserver(resolveRemoteCoordinatorIfVisible())
                            refreshMounts()
                        }
                }
            }
            ensurePrivilegedObservers(shizukuPrivilegeManager, rootPrivilegeManager)
        }
        ensureRemoteObserver(remoteStorageCoordinator)
    }

    private fun ensurePrivilegedObservers(
        shizuku: ShizukuPrivilegeManager?,
        root: RootPrivilegeManager?
    ) {
        if (shizuku != null && !shizukuObserverStarted) {
            shizukuObserverStarted = true
            scope.launch {
                shizuku.status.collect { refreshMounts() }
            }
        }
        if (root != null && !rootObserverStarted) {
            rootObserverStarted = true
            scope.launch {
                root.status.collect { refreshMounts() }
            }
        }
    }

    private fun ensureRemoteObserver(coordinator: RemoteStorageCoordinator?) {
        if (coordinator == null || remoteObserverStarted) return
        remoteObserverStarted = true
        refreshSyncMounts(persistedSafRaw = settingsPreferences?.settingsState?.value?.explorerSafMountsRaw.orEmpty())
        scope.launch {
            combine(
                coordinator.configsFlow,
                coordinator.extraProfilesFlow,
                coordinator.endpointStatesFlow
            ) { configs, extras, states ->
                val primaryKey = configs.entries.sortedBy { it.key.id }.map { (id, c) ->
                    val s = states[id]
                    "${id.id}:${c.isEnabled}:${c.hasSavedCredentials}:${c.tier1LocalUrl}:${c.tier2HostedUrl}:${c.displayLabel}:${c.oauthAccountEmailOrName}:${c.effectiveS3Bucket}:${c.effectiveS3Prefix}:${s?.state}:${s?.activeBaseUrl}"
                }
                val extraKey = extras.map { p ->
                    val c = p.config
                    "${p.profileId}:${c.serviceId.id}:${c.isEnabled}:${c.hasSavedCredentials}:${c.tier1LocalUrl}:${c.tier2HostedUrl}:${c.displayLabel}:${c.username}"
                }
                primaryKey + extraKey
            }
                .distinctUntilChanged()
                .collect {
                    refreshSyncMounts(
                        persistedSafRaw = settingsPreferences?.settingsState?.value?.explorerSafMountsRaw.orEmpty()
                    )
                }
        }
    }

    fun getFileSystem(mountId: String): ExplorerFileSystem? {
        fileSystems[mountId]?.let { return it }
        val resolvedId = resolveCanonicalRemoteMountId(mountId) ?: return null
        return fileSystems[resolvedId] ?: resolveRemoteCoordinatorIfVisible()?.fileSystemForMountId(resolvedId)
    }

    fun getMount(mountId: String): ExplorerMount? {
        _mounts.value.firstOrNull { it.mountId == mountId }?.let { return it }
        val resolvedId = resolveCanonicalRemoteMountId(mountId) ?: return null
        return _mounts.value.firstOrNull { it.mountId == resolvedId }
    }

    private fun resolveCanonicalRemoteMountId(rawMountId: String): String? {
        val clean = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
            .sanitizeNdrString(rawMountId)
        if (clean.isEmpty()) return null
        val coord = resolveRemoteCoordinatorIfVisible() ?: return null
        return coord.resolveCanonicalMountId(clean)
    }

    suspend fun refreshMounts(explicitSafRaw: String? = null) = withContext(Dispatchers.IO) {
        val raw = explicitSafRaw ?: runCatching {
            settingsPreferences?.awaitLoadedSettings()?.explorerSafMountsRaw
        }.getOrNull().orEmpty()
        refreshSyncMounts(raw)
        refreshQuotas()
    }

    private fun refreshSyncMounts(persistedSafRaw: String) {
        val ctx = context
        val discoveredMounts = mutableListOf<ExplorerMount>()
        val activeIds = HashSet<String>()

        if (ctx != null) {
            // 1. Primary shared storage (/storage/emulated/0)
        val primaryDir = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        if (primaryDir != null && primaryDir.exists()) {
            val internalLabel = ctx.getString(R.string.common_internal_storage)
            val localFs = LocalDirectFileSystem(
                mountId = PRIMARY_LOCAL_MOUNT_ID,
                displayName = internalLabel,
                rootDir = primaryDir
            )
            fileSystems[PRIMARY_LOCAL_MOUNT_ID] = localFs
            activeIds += PRIMARY_LOCAL_MOUNT_ID
            discoveredMounts += ExplorerMount(
                mountId = PRIMARY_LOCAL_MOUNT_ID,
                displayName = internalLabel,
                subtitle = if (LocalDirectFileSystem.hasAllFilesAccess()) {
                    ctx.getString(R.string.mount_all_files_enabled)
                } else {
                    ctx.getString(R.string.mount_scoped_media_folders)
                },
                providerType = ExplorerProviderType.LOCAL_DIRECT,
                rootPath = localFs.rootPath,
                rootUriString = Uri.fromFile(primaryDir).toString(),
                isRemovable = false
            )
        }

        // 2. Discover removable / secondary direct volumes via app-specific external paths
        val primaryCanonical = runCatching { primaryDir?.canonicalPath }.getOrNull()
        val extDirs = runCatching { ctx.getExternalFilesDirs(null) }.getOrNull().orEmpty()
        val seenRoots = HashSet<String>()
        primaryCanonical?.let { seenRoots.add(it) }

        var sdIndex = 1
        extDirs.filterNotNull().forEach { appExtDir ->
            val path = appExtDir.absolutePath
            val marker = "${File.separator}Android${File.separator}data${File.separator}"
            val volumeRootPath = path.substringBefore(marker, "")
            if (volumeRootPath.isNotBlank()) {
                val volRoot = File(volumeRootPath)
                val canonical = runCatching { volRoot.canonicalPath }.getOrDefault(volRoot.absolutePath)
                if (volRoot.exists() && volRoot.canRead() && seenRoots.add(canonical)) {
                    val mId = "local_vol_$sdIndex"
                    val label = ctx.getString(R.string.mount_external_volume_numbered, sdIndex)
                    val volFs = LocalDirectFileSystem(
                        mountId = mId,
                        displayName = label,
                        rootDir = volRoot
                    )
                    fileSystems[mId] = volFs
                    activeIds += mId
                    discoveredMounts += ExplorerMount(
                        mountId = mId,
                        displayName = label,
                        subtitle = volRoot.name.ifBlank { canonical },
                        providerType = ExplorerProviderType.LOCAL_DIRECT,
                        rootPath = volFs.rootPath,
                        rootUriString = Uri.fromFile(volRoot).toString(),
                        isRemovable = true
                    )
                    sdIndex++
                }
            }
        }

        // 3. Hydrate persisted SAF OpenDocumentTree grants (SD cards, USB OTG, scoped folders)
        val grantedUris = runCatching {
            ctx.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .associateBy { it.uri.toString() }
        }.getOrDefault(emptyMap())

        val persistedSaf = ExplorerStateCodec.parseSafMounts(persistedSafRaw)
        for (entry in persistedSaf) {
            val parsedUri = runCatching { Uri.parse(entry.treeUriString) }.getOrNull()
            val perm = grantedUris[entry.treeUriString]
            val grantValid = parsedUri != null && perm != null
            if (parsedUri != null && perm != null) {
                val safFs = SafFileSystem(
                    context = ctx,
                    mountId = entry.mountId,
                    displayName = entry.label,
                    treeUri = parsedUri
                )
                fileSystems[entry.mountId] = safFs
                activeIds += entry.mountId
            } else {
                fileSystems.remove(entry.mountId)
            }
            discoveredMounts += ExplorerMount(
                mountId = entry.mountId,
                displayName = entry.label,
                subtitle = if (grantValid) {
                    ctx.getString(R.string.mount_saf_default_name)
                } else {
                    ctx.getString(R.string.mount_saf_revoked)
                },
                providerType = ExplorerProviderType.SAF_TREE,
                rootPath = "/",
                rootUriString = entry.treeUriString,
                isRemovable = true,
                isReadOnly = perm?.isWritePermission == false,
                isGrantValid = grantValid
            )
        }

        // 4. Opt-in Shizuku Storage (Android/data & Android/obb via ADB UserService)
        val settings = settingsPreferences?.settingsState?.value
        val resolvedShizuku = resolveShizukuIfEnabled(settings?.explorerEnableShizuku == true)
        if (settings?.explorerEnableShizuku == true &&
            resolvedShizuku != null &&
            resolvedShizuku.status.value == ShizukuStatus.CONNECTED &&
            primaryDir != null
        ) {
            val shizukuRoot = ExplorerPathUtils.normalizePath(primaryDir.absolutePath)
            val shizukuName = ctx.getString(R.string.mount_shizuku_name)
            val shizukuFs = ShizukuFileSystem(
                mountId = SHIZUKU_PRIMARY_MOUNT_ID,
                displayName = shizukuName,
                rootPath = shizukuRoot,
                gateway = resolvedShizuku
            )
            fileSystems[SHIZUKU_PRIMARY_MOUNT_ID] = shizukuFs
            activeIds += SHIZUKU_PRIMARY_MOUNT_ID
            discoveredMounts += ExplorerMount(
                mountId = SHIZUKU_PRIMARY_MOUNT_ID,
                displayName = shizukuName,
                subtitle = ctx.getString(R.string.mount_shizuku_subtitle),
                providerType = ExplorerProviderType.SHIZUKU,
                rootPath = shizukuRoot,
                rootUriString = Uri.fromFile(primaryDir).toString(),
                isRemovable = false,
                isReadOnly = false,
                isGrantValid = true
            )
        }

        // 5. Opt-in Root Filesystem (/) with Read-Only System Partition Safeguard
        val resolvedRoot = resolveRootIfEnabled(settings?.explorerEnableRoot == true)
        if (settings?.explorerEnableRoot == true &&
            resolvedRoot != null &&
            resolvedRoot.status.value == RootStatus.GRANTED
        ) {
            val rootName = ctx.getString(R.string.mount_root_name)
            val rootFs = RootFileSystem(
                mountId = ROOT_FS_MOUNT_ID,
                displayName = rootName,
                rootPath = "/",
                shell = resolvedRoot.daemon
            )
            fileSystems[ROOT_FS_MOUNT_ID] = rootFs
            activeIds += ROOT_FS_MOUNT_ID
            discoveredMounts += ExplorerMount(
                mountId = ROOT_FS_MOUNT_ID,
                displayName = rootName,
                subtitle = ctx.getString(R.string.mount_root_subtitle),
                providerType = ExplorerProviderType.ROOT,
                rootPath = "/",
                rootUriString = "file:///",
                isRemovable = false,
                isReadOnly = false,
                isGrantValid = true
            )
        }
        } // end if (ctx != null)

        // 6. Remote network storage mounts (SMB2/SMB3, SFTP, FTPS, WebDAV)
        resolveRemoteCoordinatorIfVisible()?.activeExplorerMounts()?.forEach { (mount, fs) ->
            fileSystems[mount.mountId] = fs
            activeIds += mount.mountId
            discoveredMounts += mount
        }

        // 7. Preserve active virtual archive mounts unless Archive Tools are hidden
        val currentSettings = settingsPreferences?.settingsState?.value
        val archiveToolsVisible = currentSettings?.isFeatureVisible(AppFeature.ARCHIVE_TOOLS) != false
        if (!archiveToolsVisible) {
            virtualArchiveMounts.values.forEach { it.second.invalidateCache() }
            virtualArchiveMounts.clear()
        } else {
            virtualArchiveMounts.forEach { (arcMountId, pair) ->
                fileSystems[arcMountId] = pair.second
                activeIds += arcMountId
                discoveredMounts += pair.first
            }
        }

        // 8. Preserve unlocked Cryptomator vaults unless Vaults or File Explorer are hidden
        val cryptomatorVisible = currentSettings?.let {
            it.isFeatureVisible(AppFeature.FILE_EXPLORER) && it.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)
        } != false
        if (!cryptomatorVisible) {
            cryptomatorMounts.values.forEach { it.second.lock() }
            cryptomatorMounts.clear()
        } else {
            cryptomatorMounts.forEach { (vaultMountId, pair) ->
                if (!pair.second.isLocked) {
                    fileSystems[vaultMountId] = pair.second
                    activeIds += vaultMountId
                    discoveredMounts += pair.first
                }
            }
        }

        // Remove stale entries no longer active; if File Explorer is hidden, unmount all Storage mounts.
        if (currentSettings?.isFeatureVisible(AppFeature.FILE_EXPLORER) == false) {
            cryptomatorMounts.values.forEach { it.second.lock() }
            cryptomatorMounts.clear()
            fileSystems.clear()
            _mounts.value = emptyList()
            _quotas.value = emptyMap()
            return
        }

        val toRemove = fileSystems.keys.filter { it !in activeIds }
        toRemove.forEach { fileSystems.remove(it) }

        _mounts.value = discoveredMounts
    }

    fun mountVirtualArchive(
        archiveNode: ExplorerNode,
        archiveManager: ArchiveManager
    ): ExplorerMount {
        val settings = settingsPreferences?.settingsState?.value
        if (settings != null && !settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
            throw IllegalStateException(
                context?.getString(R.string.mount_archive_tools_disabled)
                    ?: "Archive Tools is turned off in Settings."
            )
        }
        val mountId = ArchiveVirtualFileSystem.buildMountId(archiveNode.mountId, archiveNode.path)
        val existing = virtualArchiveMounts[mountId]
        if (existing != null) {
            return existing.first
        }
        val vfs = ArchiveVirtualFileSystem(
            context = context,
            mountId = mountId,
            hostMountId = archiveNode.mountId,
            hostArchivePath = archiveNode.path,
            hostArchiveName = archiveNode.name,
            archiveManager = archiveManager
        )
        val mount = ExplorerMount(
            mountId = mountId,
            displayName = archiveNode.name,
            subtitle = context?.getString(R.string.mount_archive_subtitle) ?: "Archive Contents (Read-Only)",
            providerType = ExplorerProviderType.ARCHIVE,
            rootPath = "/",
            rootUriString = archiveNode.uriString,
            isRemovable = true,
            isReadOnly = true,
            isGrantValid = true
        )
        virtualArchiveMounts[mountId] = mount to vfs
        fileSystems[mountId] = vfs
        _mounts.value = _mounts.value.filterNot { it.mountId == mountId } + mount
        return mount
    }

    fun getVirtualArchiveFileSystem(mountId: String): ArchiveVirtualFileSystem? =
        virtualArchiveMounts[mountId]?.second

    fun unmountVirtualArchive(mountId: String): Boolean {
        val removed = virtualArchiveMounts.remove(mountId) ?: return false
        fileSystems.remove(mountId)
        _mounts.value = _mounts.value.filterNot { it.mountId == mountId }
        removed.second.invalidateCache()
        return true
    }

    fun registerCryptomatorMount(
        mount: ExplorerMount,
        fs: com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem
    ) {
        val settings = settingsPreferences?.settingsState?.value
        if (settings != null && (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS))) {
            fs.lock()
            throw IllegalStateException("Cryptomator Vaults is turned off in Settings.")
        }
        cryptomatorMounts[mount.mountId] = mount to fs
        fileSystems[mount.mountId] = fs
        _mounts.value = _mounts.value.filterNot { it.mountId == mount.mountId } + mount
    }

    fun unregisterCryptomatorMount(mountId: String): Boolean {
        val removed = cryptomatorMounts.remove(mountId) ?: return false
        fileSystems.remove(mountId)
        _mounts.value = _mounts.value.filterNot { it.mountId == mountId }
        removed.second.lock()
        return true
    }

    fun getCryptomatorFileSystem(mountId: String): com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem? =
        cryptomatorMounts[mountId]?.second

    fun activeCryptomatorMountIds(): Set<String> =
        cryptomatorMounts.keys.toSet()

    fun clearCryptomatorMounts() {
        val keys = cryptomatorMounts.keys.toList()
        keys.forEach { unregisterCryptomatorMount(it) }
    }

    suspend fun mountSafTree(
        treeUri: Uri,
        customLabel: String? = null
    ): Result<ExplorerMount> = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext Result.failure(IllegalStateException("Context unavailable"))
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { ctx.contentResolver.takePersistableUriPermission(treeUri, flags) }
                .onFailure {
                    ctx.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

            val label = customLabel?.trim()?.takeIf { it.isNotBlank() }
                ?: ExportDestinationManager(ctx).resolveTreeDisplayName(treeUri)

            val uriString = treeUri.toString()
            val currentList = ExplorerStateCodec.parseSafMounts(
                settingsPreferences?.awaitLoadedSettings()?.explorerSafMountsRaw
            ).toMutableList()

            val existingIdx = currentList.indexOfFirst { it.treeUriString == uriString }
            val mountId = if (existingIdx >= 0) {
                currentList[existingIdx].mountId
            } else {
                "saf_${UUID.randomUUID().toString().take(8)}"
            }
            val updatedEntry = PersistedSafMount(
                mountId = mountId,
                treeUriString = uriString,
                label = label,
                addedAtMs = System.currentTimeMillis()
            )
            if (existingIdx >= 0) {
                currentList[existingIdx] = updatedEntry
            } else {
                currentList += updatedEntry
            }

            val serialized = ExplorerStateCodec.serializeSafMounts(currentList)
            settingsPreferences?.setExplorerSafMounts(serialized)
            refreshSyncMounts(serialized)
            refreshQuotas()
            _mounts.value.first { it.mountId == mountId }
        }
    }

    suspend fun unmountSafTree(mountId: String): Boolean = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext false
        val settings = settingsPreferences?.awaitLoadedSettings()
        val currentList = ExplorerStateCodec.parseSafMounts(settings?.explorerSafMountsRaw)
        val removed = currentList.firstOrNull { it.mountId == mountId } ?: return@withContext false
        val updated = currentList.filterNot { it.mountId == mountId }
        val serialized = ExplorerStateCodec.serializeSafMounts(updated)
        settingsPreferences?.setExplorerSafMounts(serialized)

        // Never release persistable permission if the same tree is also the user's Studio Export folder
        if (removed.treeUriString != settings?.customExportTreeUri) {
            runCatching {
                val uri = Uri.parse(removed.treeUriString)
                ctx.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
        refreshSyncMounts(serialized)
        refreshQuotas()
        true
    }

    suspend fun refreshQuotas() = withContext(Dispatchers.IO) {
        val settings = settingsPreferences?.settingsState?.value
        if (settings?.isFeatureVisible(AppFeature.FILE_EXPLORER) == false) {
            _quotas.value = emptyMap()
            return@withContext
        }
        val activeMounts = _mounts.value.filter { it.isGrantValid }
        val map = LinkedHashMap<String, ExplorerStorageQuota>()
        val remoteCoordinator = resolveRemoteCoordinatorIfVisible()
        for (mount in activeMounts) {
            val remoteSnap = remoteCoordinator?.endpointStateForMountId(mount.mountId)
            if (remoteSnap != null &&
                remoteSnap.state == TwoTierConnectionState.UNREACHABLE &&
                remoteSnap.lastResolvedAtMs > 0L
            ) {
                continue
            }
            val fs = fileSystems[mount.mountId] ?: continue
            val quota = runCatching { fs.getStorageQuota() }.getOrNull()
            if (quota != null) {
                map[mount.mountId] = quota
            }
        }
        _quotas.value = map
    }

    companion object {
        const val PRIMARY_LOCAL_MOUNT_ID = "local_primary"
        const val SHIZUKU_PRIMARY_MOUNT_ID = "shizuku_primary"
        const val ROOT_FS_MOUNT_ID = "root_rootfs"
        private const val LOCATION_QUOTA_CACHE_TTL_MS = 60_000L

        fun forTesting(entries: List<Pair<ExplorerMount, ExplorerFileSystem>>): MountRegistry {
            return MountRegistry(context = null, settingsPreferences = null).apply {
                entries.forEach { (mount, fs) ->
                    fileSystems[mount.mountId] = fs
                }
                _mounts.value = entries.map { it.first }
            }
        }
    }
}
