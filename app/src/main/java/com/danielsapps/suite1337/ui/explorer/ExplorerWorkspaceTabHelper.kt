package com.danielsapps.suite1337.ui.explorer

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.FormatConversionExecutor
import com.danielsapps.suite1337.core.explorer.ExplorerFolderUriResolver
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.PersistedExplorerTab
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure tab restoration, bookmark defaults, destination resolution, persistence, and permanent
 * delete helpers extracted from [ExplorerViewModel].
 */
internal object ExplorerWorkspaceTabHelper {

    fun restoreTabs(
        settings: AppSettings,
        mountRegistry: MountRegistry,
        remoteStorageCoordinator: RemoteStorageCoordinator?,
        titleFor: (String, String) -> String,
        fallbackTab: () -> ExplorerTabState
    ): List<ExplorerTabState> {
        val openPersisted = ExplorerStateCodec.parseTabs(settings.explorerOpenTabsRaw).map { tab ->
            val cleanMount = mountRegistry.getMount(tab.mountId)?.mountId
                ?: remoteStorageCoordinator?.resolveCanonicalMountId(tab.mountId) ?: tab.mountId
            val cleanPath = SmbUriAndHostResolver.sanitizePersistedPath(tab.path).ifBlank { "/" }
            tab.copy(mountId = cleanMount, path = cleanPath)
        }
        val homePersisted = ExplorerStateCodec.parseTabs(settings.explorerHomeTabsRaw).map { tab ->
            val cleanMount = mountRegistry.getMount(tab.mountId)?.mountId
                ?: remoteStorageCoordinator?.resolveCanonicalMountId(tab.mountId) ?: tab.mountId
            val cleanPath = SmbUriAndHostResolver.sanitizePersistedPath(tab.path).ifBlank { "/" }
            tab.copy(mountId = cleanMount, path = cleanPath)
        }
        val valid = openPersisted.ifEmpty { homePersisted }.filter {
            VirtualProtocolRoots.isVirtualMountId(it.mountId) ||
                RemoteStorageCoordinator.isRemoteMountId(it.mountId) ||
                mountRegistry.getFileSystem(it.mountId) != null
        }
        if (valid.isNotEmpty()) {
            val seenIds = HashSet<String>()
            return valid.map { tab ->
                val uniqueId = if (tab.tabId.isNotBlank() && seenIds.add(tab.tabId)) {
                    tab.tabId
                } else {
                    java.util.UUID.randomUUID().toString().also { seenIds.add(it) }
                }
                val cleanTitle = tab.title.takeIf { it.isNotBlank() }?.let { raw ->
                    if (raw.contains("%20", ignoreCase = true) || raw.contains("://")) {
                        SmbUriAndHostResolver.decodeSingleUriSegment(raw)
                    } else raw
                } ?: titleFor(tab.mountId, tab.path)
                ExplorerTabState(
                    tabId = uniqueId,
                    mountId = tab.mountId,
                    currentPath = tab.path,
                    title = cleanTitle,
                    history = tab.history,
                    customTitle = tab.customTitle,
                    viewModeOverride = tab.viewMode.takeIf { it.isNotBlank() }?.let { raw ->
                        runCatching { ExplorerViewMode.valueOf(raw) }.getOrNull()
                    }
                )
            }
        }
        return listOf(fallbackTab())
    }

    fun applyInitialRouteTarget(
        tabs: List<ExplorerTabState>,
        initialMountId: String?,
        initialPath: String?,
        mountRegistry: MountRegistry,
        titleFor: (String, String) -> String,
        newTabId: () -> String
    ): List<ExplorerTabState> {
        val requestedMount = initialMountId?.takeIf { it.isNotBlank() }
        val requestedPath = initialPath?.takeIf { it.isNotBlank() }
        if (requestedMount == null && requestedPath == null) return tabs

        val targetMount = when {
            requestedMount != null && mountRegistry.getMount(requestedMount) != null -> mountRegistry.getMount(requestedMount)
            requestedPath != null -> mountRegistry.mounts.value.firstOrNull { m ->
                m.providerType == ExplorerProviderType.LOCAL_DIRECT &&
                    ExplorerPathUtils.isSameOrDescendantPath(requestedPath, m.rootPath)
            }
            else -> null
        } ?: return tabs

        val normTarget = ExplorerPathUtils.normalizePath(requestedPath ?: targetMount.rootPath)
        val existingIdx = tabs.indexOfFirst {
            it.mountId == targetMount.mountId && ExplorerPathUtils.normalizePath(it.currentPath) == normTarget
        }
        if (existingIdx >= 0) return tabs
        return tabs + ExplorerTabState(newTabId(), targetMount.mountId, normTarget, titleFor(targetMount.mountId, normTarget))
    }

    fun buildFallbackRootTab(
        mountRegistry: MountRegistry,
        titleFor: (String, String) -> String,
        newTabId: () -> String
    ): ExplorerTabState {
        val mount = mountRegistry.getMount(MountRegistry.PRIMARY_LOCAL_MOUNT_ID)
            ?: mountRegistry.mounts.value.firstOrNull()
        val mountId = mount?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
        val rootPath = mount?.rootPath ?: ExplorerPathUtils.normalizePath(
            runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
        )
        return ExplorerTabState(newTabId(), mountId, rootPath, titleFor(mountId, rootPath))
    }

    fun buildDefaultBookmarks(context: Context, mountRegistry: MountRegistry): List<ExplorerBookmark> {
        val primary = mountRegistry.getMount(MountRegistry.PRIMARY_LOCAL_MOUNT_ID) ?: return emptyList()
        if (primary.providerType != ExplorerProviderType.LOCAL_DIRECT) return emptyList()
        val root = File(primary.rootPath)
        return listOf("DCIM", "Pictures", "Movies", "Download", "Documents", "Music").mapNotNull { folder ->
            val dir = File(root, folder)
            if (dir.exists()) ExplorerBookmark("bm_def_${folder.lowercase()}", folder, primary.mountId, ExplorerPathUtils.normalizePath(dir.absolutePath))
            else null
        }.ifEmpty {
            listOf(ExplorerBookmark("bm_def_root", primary.displayName.ifBlank { context.getString(R.string.explorer_storage_fallback) }, primary.mountId, primary.rootPath))
        }
    }

    fun tabTitleFor(context: Context, mountId: String, path: String, mountRegistry: MountRegistry): String {
        if (VirtualProtocolRoots.isVirtualMountId(mountId)) {
            return VirtualProtocolRoots.schemeForVirtualMountId(mountId)?.uppercase(Locale.US) ?: mountId
        }
        val mount = mountRegistry.getMount(mountId)
        fun fallback(): String = mount?.displayName?.takeIf { it.isNotBlank() }
            ?: runCatching { context.getString(R.string.explorer_storage_fallback) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "Storage"
        val normPath = ExplorerPathUtils.normalizePath(path)
        if (mount != null && normPath == ExplorerPathUtils.normalizePath(mount.rootPath)) {
            return mount.displayName.ifBlank { fallback() }
        }
        val seg = normPath.trimEnd('/').substringAfterLast('/').ifBlank { return fallback() }
        return if (seg.contains("%20", ignoreCase = true) || path.contains("://")) {
            SmbUriAndHostResolver.decodeSingleUriSegment(seg).ifBlank { fallback() }
        } else {
            seg
        }
    }

    fun resolveWritableDestination(
        preferredTab: ExplorerTabState?,
        fallbackNode: ExplorerNode?,
        activeTab: ExplorerTabState?,
        mountRegistry: MountRegistry
    ): Pair<String, String> {
        preferredTab?.let { tab ->
            val m = mountRegistry.getMount(tab.mountId)
            if (m != null && !m.isReadOnly && m.isGrantValid) return tab.mountId to tab.currentPath
        }
        fallbackNode?.let { node ->
            val m = mountRegistry.getMount(node.mountId)
            if (m != null && !m.isReadOnly && m.isGrantValid) {
                return m.mountId to (ExplorerPathUtils.parentPath(node.path, m.rootPath) ?: m.rootPath)
            }
        }
        activeTab?.let { tab ->
            val m = mountRegistry.getMount(tab.mountId)
            if (m != null && !m.isReadOnly && m.isGrantValid) return tab.mountId to tab.currentPath
        }
        val fb = mountRegistry.mounts.value.firstOrNull { !it.isReadOnly && it.isGrantValid }
            ?: mountRegistry.getMount(MountRegistry.PRIMARY_LOCAL_MOUNT_ID)
            ?: mountRegistry.mounts.value.firstOrNull()
        val mountId = fb?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
        val path = fb?.rootPath ?: ExplorerPathUtils.normalizePath(
            runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")
        )
        return mountId to path
    }

    fun peerTabOrNull(
        tabs: List<ExplorerTabState>,
        leftIdx: Int,
        rightIdx: Int,
        focused: ExplorerPane,
        referenceTabId: String?
    ): ExplorerTabState? {
        if (tabs.size < 2) return null
        val left = tabs.getOrNull(leftIdx)
        val right = tabs.getOrNull(rightIdx)
        return when {
            referenceTabId != null && left?.tabId == referenceTabId -> right
            referenceTabId != null && right?.tabId == referenceTabId -> left
            focused == ExplorerPane.LEFT -> right
            else -> left
        }
    }

    fun persistTabs(
        scope: CoroutineScope,
        settingsPreferences: AppSettingsPreferences,
        tabs: List<ExplorerTabState>,
        activeIdx: Int
    ) {
        val persisted = tabs.map {
            PersistedExplorerTab(it.tabId, it.mountId, it.currentPath, it.title, it.customTitle, it.viewModeOverride?.name.orEmpty(), it.history)
        }
        scope.launch {
            settingsPreferences.setExplorerOpenTabs(
                ExplorerStateCodec.serializeTabs(persisted),
                activeIdx.coerceIn(0, (persisted.size - 1).coerceAtLeast(0))
            )
        }
    }

    suspend fun deleteNodesPermanentlyOnIo(
        nodes: List<ExplorerNode>,
        resolveFs: (String) -> ExplorerFileSystem?
    ): Triple<Int, Int, List<String>> = withContext(Dispatchers.IO) {
        var deleted = 0; var failed = 0; val deletedLocal = mutableListOf<String>()
        for ((mountId, group) in nodes.groupBy { it.mountId }) {
            val fs = resolveFs(mountId)
            if (fs == null) { failed += group.size; continue }
            val batchDeleted = runCatching { fs.deleteBatch(group.map { it.path }, recursive = true) }.getOrElse { 0 }
            deleted += batchDeleted; failed += (group.size - batchDeleted).coerceAtLeast(0)
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && batchDeleted > 0) deletedLocal += group.map { it.path }
        }
        Triple(deleted, failed, deletedLocal)
    }

    fun nodeToTrashItem(n: ExplorerNode, bucketName: String): GalleryMediaItem = GalleryMediaItem(
        id = n.uriString, mediaStoreId = null, uri = Uri.fromFile(File(n.path)),
        displayName = n.name, mimeType = n.mimeType, extension = n.extension,
        sizeBytes = n.sizeBytes, width = 0, height = 0, durationMs = 0L,
        dateModifiedSec = (n.lastModifiedMs / 1000L).coerceAtLeast(0L),
        dateTakenMs = n.lastModifiedMs, bucketId = n.mountId, bucketName = bucketName,
        relativePath = File(n.path).parent.orEmpty(), isVideo = n.isVideo, isHiddenFile = n.isHidden,
        mediaFamily = n.mediaFamily ?: if (n.isVideo) MediaFamily.VIDEO else MediaFamily.IMAGE
    )

    fun createFolder(
        scope: CoroutineScope, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, statusMessageFlow: MutableStateFlow<UiText?>,
        invalidateCache: (String, String?) -> Unit, reloadTab: (String) -> Unit,
        tabId: String, name: String
    ) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val fs = mountRegistry.getFileSystem(tab.mountId) ?: return
        scope.launch {
            runCatching { ExplorerViewModel.createFolderOnIo(fs, tab.currentPath, name) }
                .onSuccess { c ->
                    invalidateCache(tab.mountId, tab.currentPath)
                    reloadTab(tabId)
                    statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_folder_created, c.name)
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun createNewFile(
        appContext: Context, scope: CoroutineScope, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, statusMessageFlow: MutableStateFlow<UiText?>,
        invalidateCache: (String, String?) -> Unit, reloadTab: (String) -> Unit,
        tabId: String, name: String
    ) {
        val clean = name.trim(); if (clean.isEmpty() || '/' in clean || '\\' in clean) return
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val fs = mountRegistry.getFileSystem(tab.mountId) ?: return
        val target = ExplorerPathUtils.joinPath(tab.currentPath, clean)
        scope.launch {
            runCatching { ExplorerViewModel.createNewFileOnIo(fs, target, ExplorerPathUtils.guessMimeType(clean, false)) }
                .onSuccess {
                    invalidateCache(tab.mountId, tab.currentPath)
                    if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        MediaScannerConnection.scanFile(appContext, arrayOf(target), null, null)
                    }
                    reloadTab(tabId)
                    statusMessageFlow.value = UiText.DynamicString(clean)
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun retryTabLoad(
        scope: CoroutineScope, mountRegistry: MountRegistry,
        remoteStorageCoordinator: RemoteStorageCoordinator?, endpointResolver: TwoTierEndpointResolver?,
        serverConfigRepository: ServerConfigRepository?, tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
        reloadTab: (String) -> Unit, tabId: String
    ) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                val svc = RemoteStorageCoordinator.serviceIdForMountId(tab.mountId)
                val extra = RemoteStorageCoordinator.extraProfileIdFromMountId(tab.mountId)
                if (extra != null) remoteStorageCoordinator?.evictCachesForExtraProfileAsync(tab.mountId)
                else if (svc != null) {
                    remoteStorageCoordinator?.evictCachesForServiceAsync(svc)
                    endpointResolver?.clearState(svc)
                    serverConfigRepository?.getConfig(svc)?.takeIf { it.isEnabled && it.hasAnyEndpoint }?.let {
                        runCatching { endpointResolver?.resolve(svc, configOverride = it) }
                    }
                }
                mountRegistry.refreshMounts()
            }
            reloadTab(tabId)
        }
    }

    fun toggleNomediaInTab(
        appContext: Context, scope: CoroutineScope, mountRegistry: MountRegistry,
        mediaStoreRepository: MediaStoreRepository, tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
        statusMessageFlow: MutableStateFlow<UiText?>, tabId: String, reloadTab: (String) -> Unit
    ) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val fs = mountRegistry.getFileSystem(tab.mountId) ?: return
        val p = ExplorerPathUtils.joinPath(tab.currentPath, ".nomedia")
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (fs.stat(p) != null) { fs.delete(p, false); false }
                    else { fs.openOutputStream(p, "application/octet-stream", false).use { it.flush() }; true }
                }
            }.onSuccess { c ->
                if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                    MediaScannerConnection.scanFile(appContext, arrayOf(tab.currentPath), null, null)
                    mediaStoreRepository.refresh()
                }
                reloadTab(tabId)
                statusMessageFlow.value = UiText.StringResource(if (c) R.string.explorer_vm_nomedia_added else R.string.explorer_vm_nomedia_removed)
            }.onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun renameNode(
        appContext: Context, scope: CoroutineScope, mountRegistry: MountRegistry,
        mediaStoreRepository: MediaStoreRepository, statusMessageFlow: MutableStateFlow<UiText?>,
        invalidateCache: (String, String?) -> Unit, clearSelection: () -> Unit,
        refreshMatchingTabs: (String) -> Unit, node: ExplorerNode, newName: String,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null
    ) {
        val fs = mountRegistry.getFileSystem(node.mountId) ?: return
        clearSelection()
        scope.launch {
            runCatching {
                ExplorerViewModel.renameNodeOnIo(fs, node.path, newName).also { u ->
                    val parentPath = ExplorerPathUtils.parentPath(node.path, fs.rootPath) ?: fs.rootPath
                    com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper
                        .specForMountFolder(node.mountId, parentPath, mountRegistry, remoteStorageCoordinator)
                        ?.let { spec ->
                            runCatching {
                                remoteStorageCoordinator?.mirroredThumbDbStore?.migrateThumbnailOnMoveOrRename(
                                    srcSpec = spec,
                                    dstSpec = spec,
                                    srcName = node.name,
                                    dstName = u.name,
                                    newSizeBytes = u.sizeBytes,
                                    newModifiedMs = u.lastModifiedMs,
                                    isDirectory = u.isDirectory
                                )
                            }
                        }
                    if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        MediaScannerConnection.scanFile(appContext, arrayOf(node.path, u.path), null, null)
                        mediaStoreRepository.refresh()
                    }
                }
            }.onSuccess { u ->
                invalidateCache(node.mountId, null)
                refreshMatchingTabs(node.mountId)
                statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_renamed_one, u.name)
            }.onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun deleteNodes(
        appContext: Context, scope: CoroutineScope, mountRegistry: MountRegistry,
        recycleBinManager: RecycleBinManager, mediaStoreRepository: MediaStoreRepository,
        isRecycleBinActive: Boolean, retentionDays: Int, statusMessageFlow: MutableStateFlow<UiText?>,
        titleFor: (String, String) -> String, invalidateCache: (String, String?) -> Unit,
        clearSelection: () -> Unit, refreshMatchingTabs: (String) -> Unit,
        nodes: List<ExplorerNode>, moveToTrash: Boolean, useServerTrash: Boolean = true,
        onRequireSystemConfirm: (() -> Unit)? = null,
        onLocalPathDeleted: ((String) -> Unit)? = null,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null
    ) {
        if (nodes.isEmpty()) return
        clearSelection()
        scope.launch {
            if (moveToTrash && (isRecycleBinActive || useServerTrash)) {
                val local = if (isRecycleBinActive) nodes.filter { !it.isDirectory && it.providerType == ExplorerProviderType.LOCAL_DIRECT } else emptyList()
                val remoteTrash = if (useServerTrash) nodes.filter {
                    val fs = mountRegistry.getFileSystem(it.mountId)
                    fs != null && !fs.providerType.isLocal && fs.supportsServerTrash
                } else emptyList()
                val other = nodes.filter { it !in local && it !in remoteTrash }
                val res = if (local.isNotEmpty()) {
                    recycleBinManager.moveToTrash(local.map { n -> nodeToTrashItem(n, titleFor(n.mountId, n.path)) }, retentionDays)
                } else null
                val succeededNodes = ArrayList<ExplorerNode>(nodes.size)
                if ((res?.backedUpCount ?: 0) > 0) succeededNodes.addAll(local)
                var ok = res?.backedUpCount ?: 0; var fail = 0
                if (remoteTrash.isNotEmpty()) withContext(Dispatchers.IO) {
                    remoteTrash.forEach { n ->
                        if (runCatching { mountRegistry.getFileSystem(n.mountId)?.moveToServerTrash(n.path) }.getOrNull() != null) {
                            ok++; succeededNodes.add(n)
                        } else fail++
                    }
                }
                if (other.isNotEmpty()) {
                    val (d, f, _) = deleteNodesPermanentlyOnIo(other, mountRegistry::getFileSystem)
                    ok += d; fail += f
                    if (d > 0) succeededNodes.addAll(other)
                }
                if (succeededNodes.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper.pruneDeletedNodes(
                            remoteStorageCoordinator?.mirroredThumbDbStore, succeededNodes, mountRegistry, remoteStorageCoordinator
                        )
                    }
                }
                if (local.isNotEmpty()) mediaStoreRepository.refresh()
                clearSelection(); nodes.map { it.mountId }.distinct().forEach { invalidateCache(it, null); refreshMatchingTabs(it) }
                statusMessageFlow.value = when {
                    res?.pendingDeleteIntentSender != null -> {
                        onRequireSystemConfirm?.invoke()
                        UiText.PluralResource(R.plurals.explorer_vm_trashed_count, ok)
                    }
                    fail == 0 -> UiText.PluralResource(R.plurals.explorer_vm_trashed_count, ok)
                    else -> UiText.StringResource(R.string.explorer_vm_trashed_failed, "$ok", fail)
                }
            } else {
                val (d, f, delLocal) = deleteNodesPermanentlyOnIo(nodes, mountRegistry::getFileSystem)
                if (d > 0) {
                    withContext(Dispatchers.IO) {
                        com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper.pruneDeletedNodes(
                            remoteStorageCoordinator?.mirroredThumbDbStore, nodes, mountRegistry, remoteStorageCoordinator
                        )
                    }
                }
                if (delLocal.isNotEmpty()) {
                    delLocal.forEach { p -> onLocalPathDeleted?.invoke(p) }
                    MediaScannerConnection.scanFile(appContext, delLocal.toTypedArray(), null, null)
                    mediaStoreRepository.refresh()
                }
                clearSelection(); nodes.map { it.mountId }.distinct().forEach { invalidateCache(it, null); refreshMatchingTabs(it) }
                statusMessageFlow.value = if (f == 0) UiText.PluralResource(R.plurals.explorer_vm_deleted_perm_count, d)
                else UiText.StringResource(R.string.explorer_vm_deleted_failed, "$d", f)
            }
        }
    }

    fun toggleSmbThumbPackForTab(
        scope: CoroutineScope, remoteStorageCoordinator: RemoteStorageCoordinator?,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
        smbThumbPackFolderEnabledFlow: MutableStateFlow<Map<String, Boolean>>,
        statusMessageFlow: MutableStateFlow<UiText?>, refreshTab: (String) -> Unit, tabId: String
    ) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val smb = remoteStorageCoordinator?.smbClientForMountId(tab.mountId) ?: return
        val norm = ExplorerPathUtils.normalizePath(tab.currentPath); val key = "${tab.mountId}::$norm"
        scope.launch {
            val next = !(smbThumbPackFolderEnabledFlow.value[key] ?: runCatching { smb.isFolderThumbPackEnabled(norm) }.getOrDefault(true))
            runCatching { smb.setFolderThumbPackEnabled(norm, next) }
            smbThumbPackFolderEnabledFlow.value = smbThumbPackFolderEnabledFlow.value + (key to next)
            statusMessageFlow.value = UiText.StringResource(
                if (next) R.string.explorer_vm_smb_pack_on else R.string.explorer_vm_smb_pack_off,
                tab.title
            )
            refreshTab(tabId)
        }
    }

    fun observeArchiveCompletions(
        scope: CoroutineScope, archiveManager: ArchiveManager, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, statusMessageFlow: MutableStateFlow<UiText?>,
        reloadTab: (String) -> Unit
    ) {
        scope.launch {
            archiveManager.archiveEvents.collect { event ->
                statusMessageFlow.value = when {
                    event.cancelled -> UiText.StringResource(R.string.explorer_vm_archive_cancelled)
                    event.errorMessage != null -> UiText.StringResource(R.string.explorer_vm_archive_failed, event.errorMessage)
                    event.result != null -> UiText.PluralResource(R.plurals.explorer_vm_archive_done, event.result.processedEntryCount)
                    else -> null
                }
                refreshAffectedMountPaths(event.affectedMountPaths, tabsFlow, mountRegistry, reloadTab)
            }
        }
    }

    fun observeFormatConversionCompletions(
        scope: CoroutineScope, formatConversionExecutor: FormatConversionExecutor?, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, statusMessageFlow: MutableStateFlow<UiText?>,
        reloadTab: (String) -> Unit
    ) {
        val executor = formatConversionExecutor ?: return
        scope.launch {
            executor.completionEvents.collect { event ->
                statusMessageFlow.value = when {
                    event.cancelled -> UiText.StringResource(R.string.explorer_vm_archive_cancelled)
                    event.failedCount == 0 -> UiText.PluralResource(R.plurals.conversion_worker_completed, event.succeededCount)
                    else -> UiText.StringResource(R.string.conversion_worker_partial, event.succeededCount, event.failedCount)
                }
                refreshAffectedMountPaths(event.affectedMountPaths, tabsFlow, mountRegistry, reloadTab)
            }
        }
    }

    private suspend fun refreshAffectedMountPaths(
        affected: Collection<Pair<String, String>>, tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
        mountRegistry: MountRegistry, reloadTab: (String) -> Unit
    ) {
        if (affected.isEmpty()) return
        tabsFlow.value.filter { tab ->
            affected.any { (m, d) ->
                tab.mountId == m && (ExplorerPathUtils.normalizePath(tab.currentPath) == ExplorerPathUtils.normalizePath(d) ||
                    ExplorerPathUtils.isSameOrDescendantPath(d, tab.currentPath) || ExplorerPathUtils.isSameOrDescendantPath(tab.currentPath, d))
            }
        }.forEach { reloadTab(it.tabId) }
        mountRegistry.refreshQuotas()
    }

    fun mountSafTree(
        scope: CoroutineScope, mountRegistry: MountRegistry, statusMessageFlow: MutableStateFlow<UiText?>,
        activeTabOrNull: () -> ExplorerTabState?,
        navigateTo: (String, String, String, Boolean) -> Unit,
        openNewTab: (String, String) -> Unit, uri: Uri
    ) {
        scope.launch {
            mountRegistry.mountSafTree(uri).onSuccess { m ->
                statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_mount_added, m.displayName)
                activeTabOrNull()?.let { navigateTo(it.tabId, m.mountId, m.rootPath, true) } ?: openNewTab(m.mountId, m.rootPath)
            }.onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun unmountSafTree(
        appContext: Context, scope: CoroutineScope, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, statusMessageFlow: MutableStateFlow<UiText?>,
        titleFor: (String, String) -> String, persistTabs: () -> Unit, reloadTab: (String) -> Unit, mountId: String
    ) {
        scope.launch {
            val name = mountRegistry.getMount(mountId)?.displayName ?: appContext.getString(R.string.explorer_storage_fallback)
            if (mountRegistry.unmountSafTree(mountId)) {
                mountRegistry.mounts.value.firstOrNull { it.mountId != mountId }?.let { primary ->
                    val updated = tabsFlow.value.map {
                        if (it.mountId == mountId) it.copy(mountId = primary.mountId, currentPath = primary.rootPath, title = titleFor(primary.mountId, primary.rootPath), history = emptyList())
                        else it
                    }
                    tabsFlow.value = updated; persistTabs(); updated.forEach { reloadTab(it.tabId) }
                }
                statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_mount_removed, name)
            }
        }
    }

    fun resetToHomeTabs(
        scope: CoroutineScope, settingsPreferences: AppSettingsPreferences, mountRegistry: MountRegistry,
        tabsFlow: MutableStateFlow<List<ExplorerTabState>>, leftTabIndexFlow: MutableStateFlow<Int>,
        rightTabIndexFlow: MutableStateFlow<Int>, statusMessageFlow: MutableStateFlow<UiText?>,
        fallbackTab: () -> ExplorerTabState, clearSelection: () -> Unit,
        persistTabs: () -> Unit, reloadTab: (String) -> Unit
    ) {
        scope.launch {
            val loaded = runCatching { settingsPreferences.awaitLoadedSettings() }.getOrDefault(settingsPreferences.settingsState.value)
            val home = ExplorerStateCodec.parseTabs(loaded.explorerHomeTabsRaw).filter {
                VirtualProtocolRoots.isVirtualMountId(it.mountId) ||
                    RemoteStorageCoordinator.isRemoteMountId(it.mountId) ||
                    mountRegistry.getFileSystem(it.mountId) != null
            }
            val seenIds = HashSet<String>()
            val next = if (home.isNotEmpty()) home.map {
                val uniqueId = if (it.tabId.isNotBlank() && seenIds.add(it.tabId)) it.tabId else java.util.UUID.randomUUID().toString().also { id -> seenIds.add(id) }
                ExplorerTabState(uniqueId, it.mountId, it.path, it.title, it.history, customTitle = it.customTitle,
                    viewModeOverride = it.viewMode.takeIf { v -> v.isNotBlank() }?.let { r -> runCatching { ExplorerViewMode.valueOf(r) }.getOrNull() })
            } else listOf(fallbackTab())
            tabsFlow.value = next; leftTabIndexFlow.value = 0; rightTabIndexFlow.value = if (next.size > 1) 1 else 0
            clearSelection(); persistTabs(); next.forEach { reloadTab(it.tabId) }
            statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_restored_home_tabs)
        }
    }

    fun resolveNewTabTarget(
        mountId: String?,
        path: String?,
        mountRegistry: MountRegistry,
        remoteStorageCoordinator: RemoteStorageCoordinator?,
        activeTab: ExplorerTabState?
    ): Pair<String, String>? {
        if (VirtualProtocolRoots.isVirtualMountId(mountId) && mountId != null) return mountId to "/"
        if (!path.isNullOrBlank() && (path.contains("://") || path.startsWith("\\\\"))) {
            val target = ExplorerFolderUriResolver.resolveFromUriOrPath(
                rawUriOrPath = path,
                explicitMountId = mountId?.takeIf { mountRegistry.getMount(it) != null },
                fallbackMountTitle = mountId?.let { mountRegistry.getMount(it)?.displayName } ?: "STORAGE",
                mountLookup = { scheme, authority, fullRaw ->
                    if (scheme == "file") {
                        mountRegistry.mounts.value.firstOrNull { m ->
                            m.providerType == ExplorerProviderType.LOCAL_DIRECT &&
                                ExplorerPathUtils.isSameOrDescendantPath(fullRaw, m.rootPath)
                        }?.let { it.mountId to fullRaw }
                    } else {
                        mountRegistry.mounts.value.firstOrNull { m ->
                            m.mountId.equals(authority, ignoreCase = true) ||
                                remoteStorageCoordinator?.resolveCanonicalMountId(m.mountId)?.equals("remote_$authority", ignoreCase = true) == true
                        }?.let { it.mountId to ExplorerFolderUriResolver.resolveFromUriOrPath(fullRaw, it.mountId).normalizedPath }
                    }
                }
            )
            return target.mountId to target.normalizedPath
        }
        val m = mountId?.let { req ->
            mountRegistry.getMount(req) ?: remoteStorageCoordinator?.resolveCanonicalMountId(req)?.let(mountRegistry::getMount)
        } ?: activeTab?.mountId?.takeIf { !VirtualProtocolRoots.isVirtualMountId(it) }?.let(mountRegistry::getMount)
            ?: mountRegistry.mounts.value.firstOrNull() ?: return null
        val rawTarget = path?.takeIf { it.isNotBlank() } ?: m.rootPath
        return m.mountId to ExplorerPathUtils.normalizePath(rawTarget.replace('\\', '/'))
    }

    fun consumeViewerReturnForTab(
        tab: ExplorerTabState,
        displayedEntries: List<ExplorerNode>,
        hasParentRow: Boolean,
        scrollMemory: ExplorerTabScrollMemory,
        directoryLruCache: ExplorerDirectoryLruCache,
        updateTabContent: (String, (ExplorerTabContentState) -> ExplorerTabContentState) -> Unit
    ): Pair<Int, Int>? {
        val folderKey = scrollMemory.canonicalFolderKey(tab.mountId, tab.currentPath)
        val outcome = com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
            .consumeReturnOutcome(tab.tabId, tab.mountId, tab.currentPath)
        if (outcome == null && !scrollMemory.hasPendingViewerReturn(tab.tabId, folderKey)) return null
        var survivingEntries = displayedEntries
        var deletedFormerIndex: Int? = null
        if (outcome != null && (outcome.removedEntryNames.isNotEmpty() || outcome.folderMutated || outcome.mutatedEntries.isNotEmpty())) {
            val removed = outcome.removedEntryNames
            val mutated = outcome.mutatedEntries
            if (removed.isNotEmpty()) {
                deletedFormerIndex = outcome.lastViewedEntryName?.let { n -> displayedEntries.indexOfFirst { it.name == n }.takeIf { it >= 0 } }
                    ?: displayedEntries.indexOfFirst { it.name in removed }.takeIf { it >= 0 }
                survivingEntries = displayedEntries.filterNot { it.name in removed }
            }
            updateTabContent(tab.tabId) { cur ->
                val applyMutations: (List<ExplorerNode>) -> List<ExplorerNode> = { list ->
                    val filtered = if (removed.isEmpty()) list.toMutableList() else list.filterNot { it.name in removed }.toMutableList()
                    for ((name, updated) in mutated) {
                        val idx = filtered.indexOfFirst { it.name == name }
                        if (idx >= 0) filtered[idx] = updated else filtered.add(updated)
                    }
                    filtered
                }
                val fn = applyMutations(cur.nodes)
                val fr = applyMutations(cur.rawNodes)
                cur.copy(nodes = fn, rawNodes = fr, viewportLookup = com.danielsapps.suite1337.core.remote.smb.PrecomputedViewportLookup(fn))
            }
            directoryLruCache.invalidate(tab.mountId, tab.currentPath)
        }
        return scrollMemory.resolveAndConsumeViewerReturn(tab.tabId, folderKey, survivingEntries, hasParentRow, outcome?.lastViewedEntryName, deletedFormerIndex)
    }

    fun recordViewerOpenFromTab(
        tab: ExplorerTabState?,
        openedEntryName: String,
        scrollMemory: ExplorerTabScrollMemory,
        livePos: Pair<Int, Int>?
    ) {
        if (tab == null) return
        val folderKey = scrollMemory.canonicalFolderKey(tab.mountId, tab.currentPath)
        scrollMemory.recordViewerOpen(tab.tabId, folderKey, openedEntryName, livePos?.first, livePos?.second)
    }

    fun openFolderInNewTab(
        node: ExplorerNode,
        targetPane: ExplorerPane,
        mountRegistry: MountRegistry,
        clearSelection: () -> Unit,
        openNewTab: (String?, String?, ExplorerPane, String) -> Unit
    ) {
        val resolved = ExplorerFolderUriResolver.resolveFromNode(node, mountRegistry.getMount(node.mountId)?.displayName ?: "STORAGE")
        clearSelection()
        openNewTab(resolved.mountId, resolved.normalizedPath, targetPane, "")
    }

    fun toWorkspaceSnapshot(tabs: List<ExplorerTabState>, leftTabIndex: Int): com.danielsapps.suite1337.core.explorer.ExplorerWorkspaceSnapshot {
        val entries = tabs.map { com.danielsapps.suite1337.core.explorer.WorkspaceTabEntry(it.tabId, it.mountId, it.currentPath, it.title, it.customTitle, it.viewModeOverride, it.history) }
        return com.danielsapps.suite1337.core.explorer.ExplorerWorkspaceSnapshot(entries, leftTabIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)))
    }

    fun applyWorkspaceSnapshot(
        existingTabs: List<ExplorerTabState>,
        snapshot: com.danielsapps.suite1337.core.explorer.ExplorerWorkspaceSnapshot
    ): List<ExplorerTabState> {
        val ex = existingTabs.associateBy { it.tabId }
        return snapshot.tabs.map { e ->
            val old = ex[e.tabId]
            ExplorerTabState(e.tabId, e.mountId, e.currentPath, e.autoTitle, e.history, old?.searchQuery.orEmpty(), old?.isSearchOpen ?: false, e.customTitle, e.viewMode, old?.isRefreshing ?: false)
        }
    }
}
