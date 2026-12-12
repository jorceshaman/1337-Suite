package com.danielsapps.suite1337.ui.explorer

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.FormatConversionExecutor
import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerMultiTabWorkspace
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.ExplorerWorkspaceSnapshot
import com.danielsapps.suite1337.core.explorer.PersistedExplorerTab
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveConflictPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.PosixMode
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressHub
import com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudShareType
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudTrashItem
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.ExplorerViewportSnapshot
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExplorerViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val transferQueueManager: ExplorerTransferQueueManager,
    private val recycleBinManager: RecycleBinManager,
    private val batchRenameDateFixer: BatchRenameDateFixer,
    private val settingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager,
    private val mediaStoreRepository: MediaStoreRepository,
    private val archiveManager: ArchiveManager,
    private val jobQueueRepository: JobQueueRepository,
    private val apkMetadataAnalyzer: ApkMetadataAnalyzer,
    private val remoteStorageCoordinator: RemoteStorageCoordinator? = null,
    private val serverConfigRepository: ServerConfigRepository? = null,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val formatConversionExecutor: FormatConversionExecutor? = null,
    private val initialMountId: String? = null,
    private val initialPath: String? = null,
    private val coroutineScopeOverride: kotlinx.coroutines.CoroutineScope? = null
) : ViewModel() {

    private val vmScope: kotlinx.coroutines.CoroutineScope = coroutineScopeOverride ?: viewModelScope
    val selectedUris: Set<String> get() = selectedNodesFlow.value.values.mapTo(LinkedHashSet()) { it.uriString }
    fun enqueueRecursiveThumbnailsSelection(mgr: com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager, specs: List<com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec>) = run { clearSelection(); specs.map { mgr.enqueueWithResult(it) } }

    private val tabsFlow = MutableStateFlow<List<ExplorerTabState>>(emptyList())
    private val tabContentsFlow = MutableStateFlow<Map<String, ExplorerTabContentState>>(emptyMap())
    private val leftTabIndexFlow = MutableStateFlow(0)
    private val rightTabIndexFlow = MutableStateFlow(1)
    private val focusedPaneFlow = MutableStateFlow(ExplorerPane.LEFT)
    private val dualPaneOverrideFlow = MutableStateFlow<Boolean?>(null)
    private val selectedNodesFlow = MutableStateFlow<Map<String, ExplorerNode>>(emptyMap())
    private val bookmarksFlow = MutableStateFlow<List<ExplorerBookmark>>(emptyList())
    private val viewModeFlow = MutableStateFlow(ExplorerViewMode.COMPACT_LIST)
    private val sortConfigFlow = MutableStateFlow(ExplorerSortConfig())
    private val showHiddenFilesFlow = MutableStateFlow(false)
    private val hasAllFilesAccessFlow = MutableStateFlow(LocalDirectFileSystem.hasAllFilesAccess())
    private val propertiesStateFlow = MutableStateFlow<ExplorerPropertiesState?>(null)
    private val batchRenameStateFlow = MutableStateFlow<ExplorerBatchRenameSheetState?>(null)
    private val archiveCreateStateFlow = MutableStateFlow<ExplorerArchiveCreateDialogState?>(null)
    private val archiveExtractStateFlow = MutableStateFlow<ExplorerArchiveExtractDialogState?>(null)
    private val archivePasswordPromptFlow = MutableStateFlow<ExplorerArchivePasswordPromptState?>(null)
    private val apkInspectorStateFlow = MutableStateFlow<ExplorerApkInspectorState?>(null)
    private val posixDialogStateFlow = MutableStateFlow<ExplorerPosixDialogState?>(null)
    private val smbThumbPackFolderEnabledFlow = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val tabScrollPositionsFlow = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    private val tabScrollCommandsFlow = MutableStateFlow<Map<String, PendingFolderScrollCommand>>(emptyMap())
    val scrollMemory = ExplorerTabScrollMemory()
    val thumbReadyRegistry = ExplorerThumbReadyRegistry(vmScope)
    val thumbnailProgressHub = ExplorerThumbnailProgressHub(vmScope)
    fun stopThumbnailGeneration(tabId: String) = thumbnailProgressHub.requestStop(tabId)
    fun isPrivacyLocked(): Boolean = settingsPreferences.settingsState.value.requirePrivacyAuth && !privacyLockManager.isUnlocked.value
    private val isRootCurrentPathWritableFlow = MutableStateFlow(false)
    private val statusMessageFlow = MutableStateFlow<UiText?>(null)
    private val _nextcloudShareSheetState = MutableStateFlow<NextcloudShareSheetState?>(null)
    val nextcloudShareSheetState: StateFlow<NextcloudShareSheetState?> = _nextcloudShareSheetState
    private val _nextcloudTrashSheetState = MutableStateFlow<NextcloudTrashSheetState?>(null)
    val nextcloudTrashSheetState: StateFlow<NextcloudTrashSheetState?> = _nextcloudTrashSheetState
    private val _nextcloudVersionsSheetState = MutableStateFlow<NextcloudVersionsSheetState?>(null)
    val nextcloudVersionsSheetState: StateFlow<NextcloudVersionsSheetState?> = _nextcloudVersionsSheetState

    private val loadJobs = ConcurrentHashMap<String, Job>()
    private val searchJobs = ConcurrentHashMap<String, Job>()
    private val activeThumbnailJobs = ConcurrentHashMap<String, Job>()
    private val tabVisibleRanges = ConcurrentHashMap<String, IntRange>()
    private val tabVisibleSnapshots = ConcurrentHashMap<String, ExplorerViewportSnapshot>()
    private val viewportGenerationGenerator = AtomicLong(1L)
    val folderEpoch = AtomicLong(1L)
    private val directoryLruCache = ExplorerDirectoryLruCache(MAX_DIRECTORY_LRU_ENTRIES)
    private val trimCallbacks = ExplorerViewModelLifecycleOps.registerTrimCallback(appContext, directoryLruCache)
    private var sortJob: Job? = null
    private var initialized = false

    private val actionHost = object : ExplorerActionHost {
        override fun activeTabOrNull() = this@ExplorerViewModel.activeTabOrNull(); override fun peerTabOrNull(referenceTabId: String?) = this@ExplorerViewModel.peerTabOrNull(referenceTabId)
        override fun resolveWritableDestination(preferredTab: ExplorerTabState?, fallbackNode: ExplorerNode?) = this@ExplorerViewModel.resolveWritableDestination(preferredTab, fallbackNode)
        override fun clearSelection() = this@ExplorerViewModel.clearSelection(); override fun loadTabDirectory(tabId: String, silentRefresh: Boolean) = directoryLoader.loadTabDirectory(tabId, silentRefresh = silentRefresh)
        override fun persistTabs() = this@ExplorerViewModel.persistTabs(); override fun buildFallbackRootTab() = this@ExplorerViewModel.buildFallbackRootTab()
        override fun tabTitleFor(mountId: String, path: String) = this@ExplorerViewModel.tabTitleFor(mountId, path); override fun navigateUp(tabId: String) = this@ExplorerViewModel.navigateUp(tabId)
        override fun navigateTo(tabId: String, mountId: String, path: String, pushHistory: Boolean) = this@ExplorerViewModel.navigateTo(tabId, mountId, path, pushHistory)
        override fun openNewTab(mountId: String?, path: String?) = this@ExplorerViewModel.openNewTab(mountId, path); override fun refreshMatchingTabs(mountId: String) = this@ExplorerViewModel.refreshMatchingTabs(mountId)
        override fun refreshAllOpenTabs() = this@ExplorerViewModel.refreshAllOpenTabs(); override fun refreshTab(tabId: String, forceNetwork: Boolean) = this@ExplorerViewModel.refreshTab(tabId, forceNetwork)
        override fun invalidateDirectoryCache(mountId: String, path: String?) = this@ExplorerViewModel.invalidateDirectoryCache(mountId, path); override fun invalidateDirectorySubtree(mountId: String, rootPath: String) = this@ExplorerViewModel.invalidateDirectorySubtree(mountId, rootPath)
        override fun removeMovedRowOptimistically(sourceMountId: String, sourceParentPath: String, sourcePath: String) = this@ExplorerViewModel.removeMovedRowOptimistically(sourceMountId, sourceParentPath, sourcePath); override fun migrateCachedThumbnail(event: com.danielsapps.suite1337.core.explorer.ExplorerMovedItemEvent) = this@ExplorerViewModel.migrateCachedThumbnail(event)
    }

    private val directoryLoader = ExplorerDirectoryLoader(
        scope = vmScope, mountRegistry = mountRegistry, settingsPreferences = settingsPreferences,
        remoteStorageCoordinator = remoteStorageCoordinator, serverConfigRepository = serverConfigRepository,
        directoryLruCache = directoryLruCache, thumbReadyRegistry = thumbReadyRegistry, thumbnailProgressHub = thumbnailProgressHub,
        tabsFlow = tabsFlow, tabContentsFlow = tabContentsFlow,
        sortConfigFlow = sortConfigFlow, viewModeFlow = viewModeFlow,
        smbThumbPackFolderEnabledFlow = smbThumbPackFolderEnabledFlow,
        isRootCurrentPathWritableFlow = isRootCurrentPathWritableFlow,
        archivePasswordPromptFlow = archivePasswordPromptFlow,
        loadJobs = loadJobs, activeThumbnailJobs = activeThumbnailJobs,
        tabVisibleRanges = tabVisibleRanges, tabVisibleSnapshots = tabVisibleSnapshots,
        viewportGenerationGenerator = viewportGenerationGenerator,
        effectiveShowHiddenProvider = { uiState.value.effectiveShowHidden },
        activeTabOrNull = ::activeTabOrNull,
        cancelThumbnailsAndAdvanceEpoch = ::cancelThumbnailsAndAdvanceEpoch,
        updateTab = ::updateTab, updateTabContent = ::updateTabContent
    )

    private val secondaryActions = ExplorerSecondaryActions(
        appContext = appContext, scope = vmScope, host = actionHost,
        mountRegistry = mountRegistry, mediaStoreRepository = mediaStoreRepository,
        remoteStorageCoordinator = remoteStorageCoordinator, serverConfigRepository = serverConfigRepository,
        endpointResolver = endpointResolver, tabsFlow = tabsFlow, tabContentsFlow = tabContentsFlow,
        sortConfigFlow = sortConfigFlow, posixDialogStateFlow = posixDialogStateFlow,
        isRootCurrentPathWritableFlow = isRootCurrentPathWritableFlow, statusMessageFlow = statusMessageFlow,
        nextcloudShareSheetFlow = _nextcloudShareSheetState, nextcloudTrashSheetFlow = _nextcloudTrashSheetState,
        nextcloudVersionsSheetFlow = _nextcloudVersionsSheetState, searchJobs = searchJobs,
        effectiveShowHiddenProvider = { uiState.value.effectiveShowHidden },
        updateTab = ::updateTab, updateTabContent = ::updateTabContent
    )

    private val archiveActions = ExplorerArchiveActions(
        vmScope, actionHost, mountRegistry, archiveManager, jobQueueRepository, apkMetadataAnalyzer,
        tabsFlow, tabContentsFlow, archiveCreateStateFlow, archiveExtractStateFlow,
        archivePasswordPromptFlow, apkInspectorStateFlow, statusMessageFlow
    )
    private val batchRenameActions = ExplorerBatchRenameActions(
        vmScope, actionHost, appContext, mountRegistry, batchRenameDateFixer,
        mediaStoreRepository, batchRenameStateFlow, statusMessageFlow,
        remoteStorageCoordinator = remoteStorageCoordinator
    )
    private val checksumActions = ExplorerChecksumActions(vmScope, actionHost, mountRegistry, propertiesStateFlow, { remoteStorageCoordinator }, { settingsPreferences.settingsState.value })
    private val transferActions = ExplorerTransferActions(
        vmScope, actionHost, transferQueueManager, tabsFlow, leftTabIndexFlow, rightTabIndexFlow,
        selectedNodesFlow, statusMessageFlow
    )

    val uiState: StateFlow<ExplorerUiState> = ExplorerViewModelUiStateBuilder.build(
        mountRegistry.mounts, mountRegistry.quotas, tabsFlow, tabContentsFlow,
        leftTabIndexFlow, rightTabIndexFlow, focusedPaneFlow, dualPaneOverrideFlow,
        bookmarksFlow, selectedNodesFlow, viewModeFlow, sortConfigFlow,
        showHiddenFilesFlow, hasAllFilesAccessFlow, settingsPreferences.settingsState, privacyLockManager.isUnlocked,
        transferQueueManager.clipboard, transferQueueManager.activeTransfer, transferQueueManager.lastTransferError,
        transferQueueManager.pendingConflict,
        propertiesStateFlow, batchRenameStateFlow, posixDialogStateFlow, statusMessageFlow,
        archiveCreateStateFlow, archiveExtractStateFlow, archivePasswordPromptFlow, apkInspectorStateFlow,
        smbThumbPackFolderEnabledFlow, tabScrollPositionsFlow, tabScrollCommandsFlow, isRootCurrentPathWritableFlow
    ).stateIn(vmScope, SharingStarted.Lazily, ExplorerUiState())

    init {
        initializeWorkspace(); transferActions.observeCompletions()
        observeArchiveCompletions(); observeFormatConversionCompletions()
        observePrivacyLocks(); observeVirtualRootAccountChanges()
    }

    private fun observeVirtualRootAccountChanges() {
        val coord = remoteStorageCoordinator ?: return
        vmScope.launch {
            combine(coord.configsFlow, coord.extraProfilesFlow) { _, _ -> Unit }.collect {
                if (!initialized) return@collect
                mountRegistry.refreshMounts()
                tabsFlow.value.filter { VirtualProtocolRoots.isVirtualMountId(it.mountId) }.forEach { directoryLoader.loadTabDirectory(it.tabId) }
            }
        }
    }

    private fun initializeWorkspace() {
        vmScope.launch {
            val loaded = runCatching { settingsPreferences.awaitLoadedSettings() }.getOrDefault(settingsPreferences.settingsState.value)
            runCatching { serverConfigRepository?.awaitLoadedConfigs() }
            runCatching { serverConfigRepository?.awaitLoadedExtraProfiles() }
            val outcome = ExplorerViewModelLifecycleOps.initialize(
                loaded, mountRegistry, remoteStorageCoordinator, privacyLockManager.isUnlocked.value,
                initialMountId, initialPath, ::buildDefaultBookmarks, ::tabTitleFor, ::buildFallbackRootTab, ::newTabId
            )
            hasAllFilesAccessFlow.value = outcome.hasAllFilesAccess
            viewModeFlow.value = outcome.viewMode
            sortConfigFlow.value = outcome.sortConfig
            showHiddenFilesFlow.value = outcome.showHidden
            bookmarksFlow.value = outcome.bookmarks
            tabsFlow.value = outcome.tabs
            leftTabIndexFlow.value = outcome.leftIdx
            rightTabIndexFlow.value = outcome.rightIdx
            initialized = true
            outcome.tabs.forEach { directoryLoader.loadTabDirectory(it.tabId) }
        }
    }

    private fun observeArchiveCompletions() = ExplorerWorkspaceTabHelper.observeArchiveCompletions(
        vmScope, archiveManager, mountRegistry, tabsFlow, statusMessageFlow
    ) { directoryLoader.loadTabDirectory(it) }

    private fun observeFormatConversionCompletions() = ExplorerWorkspaceTabHelper.observeFormatConversionCompletions(
        vmScope, formatConversionExecutor, mountRegistry, tabsFlow, statusMessageFlow
    ) { directoryLoader.loadTabDirectory(it) }

    private fun observePrivacyLocks() {
        vmScope.launch {
            combine(settingsPreferences.settingsFlow, privacyLockManager.isUnlocked) { s, u -> s.requirePrivacyAuth && !u }
                .collect { locked -> if (locked && showHiddenFilesFlow.value) { showHiddenFilesFlow.value = false; refreshAllOpenTabs() } }
        }
    }

    fun onHostResumed() {
        val changed = LocalDirectFileSystem.hasAllFilesAccess().also { hasAllFilesAccessFlow.value = it } != uiState.value.hasAllFilesAccess
        val localNetGranted = LocalNetworkPermissionCoordinator.recheckOnResume(appContext)
        vmScope.launch {
            mountRegistry.refreshMounts()
            if (changed) refreshAllOpenTabs()
            else {
                if (localNetGranted) {
                    val contents = tabContentsFlow.value
                    tabsFlow.value.forEach { tab ->
                        val err = contents[tab.tabId]?.errorMessage
                        if (err is UiText.StringResource && err.id == R.string.error_local_network_permission_required) retryTabLoad(tab.tabId)
                    }
                }
                // Restore remote thumbnail gate cleared on ON_STOP when returning from viewer/background.
                activeTabOrNull()?.let { tab ->
                    val content = tabContentsFlow.value[tab.tabId]
                    val fs = mountRegistry.getFileSystem(tab.mountId)
                    if (fs != null && !fs.providerType.isLocal && content != null && content.nodes.isNotEmpty() &&
                        content.errorMessage == null && activeThumbnailJobs[tab.tabId]?.isActive != true
                    ) {
                        val normPath = ExplorerPathUtils.normalizePath(tab.currentPath)
                        val ep = cancelThumbnailsAndAdvanceEpoch(tab.tabId, tab.mountId, normPath)
                        updateTabContent(tab.tabId) { it.copy(thumbnailEpoch = ep, thumbnailsReady = false) }
                        directoryLoader.schedulePhase2Thumbnails(tab.tabId, tab.mountId, normPath, fs, content.nodes, ep)
                    }
                }
            }
        }
    }

    fun mountRequiresLocalNetwork(mountId: String?): Boolean {
        if (mountId.isNullOrBlank()) return false
        if (mountId == VirtualProtocolRoots.VIRTUAL_SMB || mountId == VirtualProtocolRoots.VIRTUAL_SFTP || mountId == VirtualProtocolRoots.VIRTUAL_WEBDAV) return true
        val entry = resolveVirtualServerEntryForMount(mountId) ?: return false
        return LocalNetworkPermissionCoordinator.configUsesLocalLan(entry.config)
    }

    fun ensureDualPaneTabsReady(isDualPaneActive: Boolean) {
        if (!initialized || !isDualPaneActive) return
        val current = tabsFlow.value
        if (current.size >= 2) {
            if (rightTabIndexFlow.value == leftTabIndexFlow.value) rightTabIndexFlow.value = if (leftTabIndexFlow.value == 0) 1 else 0
            return
        }
        val primary = mountRegistry.getMount(MountRegistry.PRIMARY_LOCAL_MOUNT_ID) ?: mountRegistry.mounts.value.firstOrNull() ?: return
        val dl = if (primary.providerType == ExplorerProviderType.LOCAL_DIRECT) File(primary.rootPath, "Download") else null
        val path = if (dl != null && dl.exists() && dl.isDirectory) ExplorerPathUtils.normalizePath(dl.absolutePath) else primary.rootPath
        val newTab = ExplorerTabState(newTabId(), primary.mountId, path, tabTitleFor(primary.mountId, path))
        tabsFlow.value = current + newTab; leftTabIndexFlow.value = 0; rightTabIndexFlow.value = 1
        persistTabs(); directoryLoader.loadTabDirectory(newTab.tabId)
    }

    fun setFocusedPane(pane: ExplorerPane) { focusedPaneFlow.value = pane }
    fun toggleDualPaneOverride(currentlyWide: Boolean) {
        val next = !(dualPaneOverrideFlow.value ?: currentlyWide)
        dualPaneOverrideFlow.value = next
        if (next) ensureDualPaneTabsReady(true) else focusedPaneFlow.value = ExplorerPane.LEFT
    }

    fun selectTab(index: Int, pane: ExplorerPane = focusedPaneFlow.value) {
        val tabs = tabsFlow.value
        if (index !in tabs.indices) return
        val targetTab = tabs[index]
        focusedPaneFlow.value = pane
        if (pane == ExplorerPane.LEFT) leftTabIndexFlow.value = index else rightTabIndexFlow.value = index
        val nextEpoch = cancelThumbnailsAndAdvanceEpoch(targetTab.tabId, targetTab.mountId, targetTab.currentPath)
        val content = tabContentsFlow.value[targetTab.tabId]
        val fs = mountRegistry.getFileSystem(targetTab.mountId)
        if (content == null && loadJobs[targetTab.tabId]?.isActive != true) {
            directoryLoader.loadTabDirectory(targetTab.tabId)
        } else if (fs != null && !fs.providerType.isLocal && content != null && content.nodes.isNotEmpty()) {
            updateTabContent(targetTab.tabId) { it.copy(thumbnailEpoch = nextEpoch, thumbnailsReady = false) }
            directoryLoader.schedulePhase2Thumbnails(targetTab.tabId, targetTab.mountId, ExplorerPathUtils.normalizePath(targetTab.currentPath), fs, content.nodes, nextEpoch)
        }
        persistTabs()
    }

    fun openFolderInNewTab(node: ExplorerNode, targetPane: ExplorerPane = focusedPaneFlow.value) =
        ExplorerWorkspaceTabHelper.openFolderInNewTab(node, targetPane, mountRegistry, ::clearSelection, ::openNewTab)
    fun openNewTab(mountId: String? = null, path: String? = null, targetPane: ExplorerPane = focusedPaneFlow.value, customTitle: String = "") {
        val (resolvedMountId, resolvedPath) = ExplorerWorkspaceTabHelper.resolveNewTabTarget(mountId, path, mountRegistry, remoteStorageCoordinator, activeTabOrNull()) ?: return
        val newTab = ExplorerTabState(newTabId(), resolvedMountId, resolvedPath, tabTitleFor(resolvedMountId, resolvedPath), customTitle = customTitle.trim())
        scrollMemory.recordFolderScrollInit(newTab.tabId, scrollMemory.canonicalFolderKey(resolvedMountId, resolvedPath))
        tabScrollPositionsFlow.value = tabScrollPositionsFlow.value + (newTab.tabId to (0 to 0))
        val updated = tabsFlow.value + newTab; tabsFlow.value = updated; focusedPaneFlow.value = targetPane
        if (targetPane == ExplorerPane.LEFT) leftTabIndexFlow.value = updated.lastIndex else rightTabIndexFlow.value = updated.lastIndex
        persistTabs(); directoryLoader.loadTabDirectory(newTab.tabId)
    }

    fun renameTab(tabId: String, customTitle: String) { applyWorkspaceSnapshot(ExplorerMultiTabWorkspace.renameTab(toWorkspaceSnapshot(), tabId, customTitle)); persistTabs() }
    fun duplicateTab(tabId: String) {
        val clonedId = newTabId()
        applyWorkspaceSnapshot(ExplorerMultiTabWorkspace.duplicateTab(toWorkspaceSnapshot(), tabId, clonedId))
        persistTabs(); directoryLoader.loadTabDirectory(clonedId)
    }
    fun moveTabLeft(tabId: String) { applyWorkspaceSnapshot(ExplorerMultiTabWorkspace.moveTabLeft(toWorkspaceSnapshot(), tabId)); persistTabs() }
    fun moveTabRight(tabId: String) { applyWorkspaceSnapshot(ExplorerMultiTabWorkspace.moveTabRight(toWorkspaceSnapshot(), tabId)); persistTabs() }
    fun closeOtherTabs(keepTabId: String) {
        val removed = tabsFlow.value.filter { it.tabId != keepTabId }.map { it.tabId }
        removed.forEach { cancelThumbnailsAndAdvanceEpoch(it, null, null); loadJobs.remove(it)?.cancel(); searchJobs.remove(it)?.cancel() }
        tabContentsFlow.value = tabContentsFlow.value - removed.toSet()
        applyWorkspaceSnapshot(ExplorerMultiTabWorkspace.closeOtherTabs(toWorkspaceSnapshot(), keepTabId))
        rightTabIndexFlow.value = 0; persistTabs()
    }
    fun setTabViewMode(tabId: String, mode: ExplorerViewMode) {
        updateTab(tabId) { it.copy(viewModeOverride = mode) }; viewModeFlow.value = mode
        vmScope.launch { settingsPreferences.setExplorerViewMode(mode.name) }; persistTabs()
    }
    fun updateTabScrollPosition(tabId: String, firstVisibleIndex: Int, scrollOffset: Int) {
        val next = firstVisibleIndex to scrollOffset
        if (tabScrollPositionsFlow.value[tabId] != next) tabScrollPositionsFlow.value = tabScrollPositionsFlow.value + (tabId to next)
    }
    fun recordFolderScroll(tabId: String, canonicalFolderKey: String, idx: Int, offsetPx: Int, anchorNodeKey: String?) {
        scrollMemory.recordLiveScroll(tabId, canonicalFolderKey, idx, offsetPx, anchorNodeKey)
    }
    fun recordTabViewportSnapshot(tabId: String, canonicalFolderKey: String, idx: Int, offsetPx: Int, anchorNodeKey: String?, visibleEntryNames: List<String>, hasParentFolderRow: Boolean) {
        updateTabScrollPosition(tabId, idx, offsetPx); scrollMemory.recordLiveViewport(tabId, canonicalFolderKey, idx, offsetPx, anchorNodeKey, visibleEntryNames, hasParentFolderRow)
    }
    fun recordViewerOpenFromTab(tabId: String, openedEntryName: String) =
        ExplorerWorkspaceTabHelper.recordViewerOpenFromTab(tabsFlow.value.firstOrNull { it.tabId == tabId }, openedEntryName, scrollMemory, tabScrollPositionsFlow.value[tabId])
    fun isScrollTransitionConsumed(tabId: String, transitionId: Long): Boolean = scrollMemory.isTransitionConsumed(tabId, transitionId)
    fun markScrollTransitionConsumed(tabId: String, transitionId: Long) = scrollMemory.markTransitionConsumed(tabId, transitionId)
    fun consumeViewerReturnForTab(tabId: String, displayedEntries: List<ExplorerNode>, hasParentRow: Boolean): Pair<Int, Int>? =
        tabsFlow.value.firstOrNull { it.tabId == tabId }?.let { ExplorerWorkspaceTabHelper.consumeViewerReturnForTab(it, displayedEntries, hasParentRow, scrollMemory, directoryLruCache, ::updateTabContent) }
    fun updateVisibleViewportRange(tabId: String, range: IntRange) = updateVisibleViewport(tabId, ExplorerViewportSnapshot(range))
    fun updateVisibleViewport(tabId: String, snapshot: ExplorerViewportSnapshot) {
        val gen = viewportGenerationGenerator.incrementAndGet()
        val stamped = snapshot.copy(generation = gen)
        tabVisibleRanges[tabId] = stamped.visibleRange; tabVisibleSnapshots[tabId] = stamped
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        remoteStorageCoordinator?.thumbPackManager?.updateVisibleViewport(tabId, tab.mountId, tab.currentPath, stamped.visibleRange, stamped.visiblePaths, gen)
    }

    fun setRemoteThumbMode(mode: ExplorerRemoteThumbMode) {
        vmScope.launch {
            settingsPreferences.setExplorerRemoteThumbMode(mode.name)
            val labelRes = when (mode) {
                ExplorerRemoteThumbMode.OFF -> R.string.explorer_remote_thumb_label_off
                ExplorerRemoteThumbMode.LOCAL_CACHE -> R.string.explorer_remote_thumb_label_local
                ExplorerRemoteThumbMode.SHARED_PACK -> R.string.explorer_remote_thumb_label_pack
            }
            statusMessageFlow.value = UiText.StringResource(R.string.explorer_remote_thumb_mode_set, appContext.getString(labelRes))
            if (mode == ExplorerRemoteThumbMode.OFF) cancelThumbnailsAndAdvanceEpoch(null, null, null)
            else activeTabOrNull()?.let { tab ->
                val content = tabContentsFlow.value[tab.tabId]
                val fs = mountRegistry.getFileSystem(tab.mountId)
                if (fs != null && content != null) {
                    val nextEpoch = cancelThumbnailsAndAdvanceEpoch(tab.tabId, tab.mountId, tab.currentPath)
                    directoryLoader.schedulePhase2Thumbnails(tab.tabId, tab.mountId, tab.currentPath, fs, content.nodes, nextEpoch)
                }
            }
        }
    }

    fun onExplorerStopped() { cancelThumbnailsAndAdvanceEpoch(null, null, null) }

    private fun cancelThumbnailsAndAdvanceEpoch(tabId: String? = null, nextMountId: String? = null, nextPath: String? = null): Long {
        if (tabId == null) thumbnailProgressHub.resetAll() else thumbnailProgressHub.reset(tabId)
        val mgr = remoteStorageCoordinator?.thumbPackManager
        val epoch = if (mgr != null) {
            if (tabId == null) {
                activeThumbnailJobs.values.forEach { it.cancel() }; activeThumbnailJobs.clear()
                mgr.cancelAndAdvanceEpoch(tabId = null)
            } else {
                activeThumbnailJobs.remove(tabId)?.cancel()
                mgr.cancelAndAdvanceEpoch(tabId, nextMountId, nextPath)
            }
        } else {
            if (tabId == null) { activeThumbnailJobs.values.forEach { it.cancel() }; activeThumbnailJobs.clear() }
            else activeThumbnailJobs.remove(tabId)?.cancel()
            folderEpoch.incrementAndGet()
        }
        folderEpoch.set(epoch)
        return epoch
    }

    fun invalidateDirectoryCache(mountId: String, path: String? = null) { directoryLruCache.invalidate(mountId, path); FolderAuxSidecarHintsRegistry.invalidate(mountId, path); if (path != null) remoteStorageCoordinator?.thumbPackCache?.invalidateFolder(mountId, path) }
    fun invalidateDirectorySubtree(mountId: String, rootPath: String) { directoryLruCache.invalidateSubtree(mountId, rootPath); FolderAuxSidecarHintsRegistry.invalidate(mountId, rootPath); remoteStorageCoordinator?.thumbPackCache?.invalidateFolder(mountId, rootPath) }
    private fun removeMovedRowOptimistically(srcMount: String, srcParent: String, srcPath: String) = ExplorerViewModelLifecycleOps.removeMovedRowFromOpenTabs(tabsFlow.value, srcMount, srcParent, srcPath, ::updateTabContent)
    private fun migrateCachedThumbnail(ev: com.danielsapps.suite1337.core.explorer.ExplorerMovedItemEvent) = ExplorerViewModelLifecycleOps.migrateCachedThumbnail(remoteStorageCoordinator, mountRegistry, ev)

    fun refreshActiveTab(forceNetwork: Boolean = true) {
        activeTabOrNull()?.let { refreshTab(it.tabId, forceNetwork = forceNetwork) }
    }

    fun refreshTab(tabId: String, forceNetwork: Boolean = true) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId }
        if (tab != null) {
            invalidateDirectoryCache(tab.mountId, tab.currentPath)
        }
        directoryLoader.loadTabDirectory(tabId, forceNetworkOnly = forceNetwork, isPullRefresh = true)
        vmScope.launch(Dispatchers.IO) {
            mountRegistry.refreshQuotas()
            if (tab != null) {
                runCatching { remoteStorageCoordinator?.smbClientForMountId(tab.mountId)?.getStorageQuota(forceRefresh = true) }
            }
        }
    }

    fun refreshAllOpenTabs() {
        tabsFlow.value.forEach { tab ->
            invalidateDirectoryCache(tab.mountId, tab.currentPath)
            directoryLoader.loadTabDirectory(tab.tabId, forceNetworkOnly = true)
        }
        vmScope.launch(Dispatchers.IO) { mountRegistry.refreshQuotas() }
    }

    fun closeTab(index: Int) {
        val current = tabsFlow.value
        if (current.size <= 1 || index !in current.indices) return
        val removed = current[index]
        scrollMemory.clearTab(removed.tabId)
        tabScrollCommandsFlow.value = tabScrollCommandsFlow.value - removed.tabId
        cancelThumbnailsAndAdvanceEpoch(removed.tabId, null, null); loadJobs.remove(removed.tabId)?.cancel(); searchJobs.remove(removed.tabId)?.cancel()
        val updated = current.toMutableList().apply { removeAt(index) }
        tabsFlow.value = updated; tabContentsFlow.value = tabContentsFlow.value - removed.tabId
        fun adj(old: Int) = when { old == index -> (index - 1).coerceIn(0, updated.lastIndex); old > index -> old - 1; else -> old.coerceIn(0, updated.lastIndex) }
        leftTabIndexFlow.value = adj(leftTabIndexFlow.value); rightTabIndexFlow.value = adj(rightTabIndexFlow.value)
        if (updated.size >= 2 && rightTabIndexFlow.value == leftTabIndexFlow.value) rightTabIndexFlow.value = if (leftTabIndexFlow.value == 0) 1 else 0
        archiveActions.cleanupArchiveMountIfUnused(removed.mountId); persistTabs()
    }

    fun saveCurrentTabsAsHome() {
        val persisted = tabsFlow.value.map { PersistedExplorerTab(it.tabId, it.mountId, it.currentPath, it.title, it.customTitle, it.viewModeOverride?.name.orEmpty(), it.history) }
        vmScope.launch { settingsPreferences.setExplorerHomeTabs(ExplorerStateCodec.serializeTabs(persisted)); statusMessageFlow.value = UiText.PluralResource(R.plurals.explorer_vm_saved_home_tabs, persisted.size) }
    }

    fun resetToHomeTabs() = ExplorerWorkspaceTabHelper.resetToHomeTabs(
        vmScope, settingsPreferences, mountRegistry, tabsFlow, leftTabIndexFlow, rightTabIndexFlow, statusMessageFlow, ::buildFallbackRootTab, ::clearSelection, ::persistTabs, { directoryLoader.loadTabDirectory(it) }
    )

    fun navigateTo(tabId: String, mountId: String, path: String, pushHistory: Boolean = true) {
        val canonicalMountId = if (VirtualProtocolRoots.isVirtualMountId(mountId)) mountId else {
            val m = mountRegistry.getMount(mountId) ?: return
            if (!m.isGrantValid) { statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_mount_revoked, m.displayName); return }
            m.mountId
        }
        val normPath = ExplorerPathUtils.normalizePath(RemoteStreamUri.parse(path)?.virtualPath ?: SmbUriAndHostResolver.extractVirtualPathFromSmbInput(path))
        tabsFlow.value.firstOrNull { it.tabId == tabId }?.let { old ->
            val oldNorm = ExplorerPathUtils.normalizePath(old.currentPath)
            if (old.mountId != canonicalMountId || oldNorm != normPath) {
                val cmd = scrollMemory.onNavigate(tabId, old.mountId, oldNorm, canonicalMountId, normPath)
                tabScrollCommandsFlow.value = tabScrollCommandsFlow.value + (tabId to cmd)
                tabScrollPositionsFlow.value = tabScrollPositionsFlow.value + (tabId to (0 to 0))
            }
        }
        cancelThumbnailsAndAdvanceEpoch(tabId, canonicalMountId, normPath)
        updateTab(tabId) { tab ->
            if (tab.mountId == canonicalMountId && ExplorerPathUtils.normalizePath(tab.currentPath) == normPath) return@updateTab tab
            tab.copy(mountId = canonicalMountId, currentPath = normPath, title = tabTitleFor(canonicalMountId, normPath),
                history = if (pushHistory) (tab.history + (tab.mountId to tab.currentPath)).takeLast(40) else tab.history,
                searchQuery = "", isSearchOpen = false)
        }
        clearSelection(); persistTabs(); directoryLoader.loadTabDirectory(tabId)
    }

    fun canNavigateUp(tabId: String): Boolean {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return false
        return ExplorerViewModelLifecycleOps.canNavigateUp(tab, mountRegistry)
    }

    fun navigateUp(tabId: String): Boolean {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return false
        val parent = mountRegistry.getFileSystem(tab.mountId)?.let { ExplorerPathUtils.parentPath(tab.currentPath, it.rootPath) }
        if (parent != null) {
            val cmd = scrollMemory.prepareBackOrUpNavigation(tabId, tab.mountId, parent, tab.mountId, tab.currentPath)
            tabScrollCommandsFlow.value = tabScrollCommandsFlow.value + (tabId to cmd)
            cancelThumbnailsAndAdvanceEpoch(tabId, tab.mountId, parent)
            updateTab(tabId) { t ->
                t.copy(currentPath = parent, title = tabTitleFor(t.mountId, parent),
                    history = if (t.history.lastOrNull() == (t.mountId to parent)) t.history.dropLast(1) else t.history,
                    searchQuery = "", isSearchOpen = false)
            }
            clearSelection(); persistTabs(); directoryLoader.loadTabDirectory(tabId); return true
        }
        val prev = tab.history.lastOrNull() ?: return false
        val cmd = scrollMemory.prepareBackOrUpNavigation(tabId, prev.first, prev.second, tab.mountId, tab.currentPath)
        tabScrollCommandsFlow.value = tabScrollCommandsFlow.value + (tabId to cmd)
        cancelThumbnailsAndAdvanceEpoch(tabId, prev.first, prev.second)
        updateTab(tabId) { t -> t.copy(mountId = prev.first, currentPath = prev.second, title = tabTitleFor(prev.first, prev.second), history = t.history.dropLast(1), searchQuery = "", isSearchOpen = false) }
        archiveActions.cleanupArchiveMountIfUnused(tab.mountId); clearSelection(); persistTabs(); directoryLoader.loadTabDirectory(tabId); return true
    }

    fun toggleSearch(tabId: String) {
        val target = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val opening = !target.isSearchOpen
        updateTab(tabId) { it.copy(isSearchOpen = opening, searchQuery = if (opening) it.searchQuery else "") }
        if (!opening) { searchJobs.remove(tabId)?.cancel(); updateTabContent(tabId) { it.copy(rawSearchResults = null, searchResults = null, isSearching = false) } }
    }
    fun setSearchQuery(tabId: String, query: String) = secondaryActions.setSearchQuery(tabId, query)
    fun setViewMode(mode: ExplorerViewMode) { viewModeFlow.value = mode; vmScope.launch { settingsPreferences.setExplorerViewMode(mode.name) } }
    fun toggleViewMode() = setViewMode(when (viewModeFlow.value) { ExplorerViewMode.DETAILED_LIST -> ExplorerViewMode.COMPACT_LIST; ExplorerViewMode.COMPACT_LIST -> ExplorerViewMode.GRID; ExplorerViewMode.GRID -> ExplorerViewMode.DETAILED_LIST })
    fun setMediaGridColumns(cols: Int) { vmScope.launch { settingsPreferences.setMediaGridColumns(GalleryGridSizing.clampMediaColumns(cols)) } }
    fun toggleThumbnailFitMode() { vmScope.launch { settingsPreferences.toggleThumbnailFitMode() } }
    fun setSortField(field: ExplorerSortField) { val c = sortConfigFlow.value; applySortConfig(if (c.field == field) c.copy(ascending = !c.ascending) else c.copy(field = field, ascending = field != ExplorerSortField.DATE)) }
    fun setSortAscending(ascending: Boolean) = applySortConfig(sortConfigFlow.value.copy(ascending = ascending))
    fun toggleFoldersFirst() = applySortConfig(sortConfigFlow.value.copy(foldersFirst = !sortConfigFlow.value.foldersFirst))
    private fun applySortConfig(next: ExplorerSortConfig) {
        sortConfigFlow.value = next; val snap = tabContentsFlow.value; sortJob?.cancel()
        sortJob = vmScope.launch {
            tabContentsFlow.value = withContext(Dispatchers.Default) {
                ExplorerViewModelLifecycleOps.sortTabContents(snap, next)
            }
            settingsPreferences.setExplorerSort(next.field.name, next.ascending, next.foldersFirst)
        }
    }
    fun setShowHiddenFiles(show: Boolean) { showHiddenFilesFlow.value = show; vmScope.launch { settingsPreferences.setExplorerShowHiddenFiles(show) }; refreshAllOpenTabs() }
    fun mountSafTree(uri: Uri) = ExplorerWorkspaceTabHelper.mountSafTree(
        vmScope, mountRegistry, statusMessageFlow, ::activeTabOrNull, ::navigateTo, ::openNewTab, uri
    )
    fun unmountSafTree(mountId: String) = ExplorerWorkspaceTabHelper.unmountSafTree(
        appContext, vmScope, mountRegistry, tabsFlow, statusMessageFlow, ::tabTitleFor, ::persistTabs, { directoryLoader.loadTabDirectory(it) }, mountId
    )
    fun toggleBookmark(mountId: String, path: String, label: String? = null) {
        val norm = ExplorerPathUtils.normalizePath(SmbUriAndHostResolver.sanitizePersistedPath(path))
        val cur = bookmarksFlow.value; val ex = cur.firstOrNull { it.mountId == mountId && ExplorerPathUtils.normalizePath(it.path) == norm }
        val upd = if (ex != null) cur.filterNot { it.id == ex.id } else cur + ExplorerBookmark("bm_${UUID.randomUUID().toString().take(8)}", label?.takeIf { it.isNotBlank() } ?: tabTitleFor(mountId, norm), mountId, norm, System.currentTimeMillis())
        bookmarksFlow.value = upd; vmScope.launch { settingsPreferences.setExplorerBookmarks(ExplorerStateCodec.serializeBookmarks(upd)) }
        statusMessageFlow.value = UiText.StringResource(if (ex != null) R.string.explorer_vm_bookmark_removed else R.string.explorer_vm_bookmark_added)
    }
    fun isBookmarked(mountId: String, path: String): Boolean = ExplorerPathUtils.normalizePath(SmbUriAndHostResolver.sanitizePersistedPath(path)).let { n -> bookmarksFlow.value.any { it.mountId == mountId && ExplorerPathUtils.normalizePath(it.path) == n } }
    fun toggleSelect(node: ExplorerNode) { val k = ExplorerUiState.selectionKey(node); selectedNodesFlow.value = if (k in selectedNodesFlow.value) selectedNodesFlow.value - k else selectedNodesFlow.value + (k to node) }
    fun selectAllInTab(tabId: String) { tabContentsFlow.value[tabId]?.let { c -> selectedNodesFlow.value = (c.searchResults ?: c.nodes).associateBy(ExplorerUiState::selectionKey) } }
    fun clearSelection() { selectedNodesFlow.value = emptyMap() }

    fun copySelectionToClipboard() = transferActions.copySelectionToClipboard()
    fun cutSelectionToClipboard() = transferActions.cutSelectionToClipboard()
    fun copySingleToClipboard(node: ExplorerNode, isCut: Boolean) = transferActions.copySingleToClipboard(node, isCut)
    fun pasteClipboardIntoActiveTab() = transferActions.pasteClipboardIntoActiveTab()
    fun moveSelectionTo(destination: com.danielsapps.suite1337.core.gallery.TransferDestination) = transferActions.moveSelectionTo(destination)
    fun copySelectionTo(destination: com.danielsapps.suite1337.core.gallery.TransferDestination) = transferActions.copySelectionTo(destination)
    fun transferNodesToDestination(nodes: List<ExplorerNode>, destination: com.danielsapps.suite1337.core.gallery.TransferDestination, isMove: Boolean) = transferActions.transferNodesToDestination(nodes, destination, isMove)
    fun dismissLastTransferError() = transferQueueManager.dismissLastTransferError()
    fun clearClipboard() = transferActions.clearClipboard()
    fun transferToOppositePane(sourcePane: ExplorerPane, move: Boolean, explicitNodes: List<ExplorerNode>? = null) = transferActions.transferToOppositePane(sourcePane, move, explicitNodes)
    fun resolveConflict(action: ExplorerConflictAction, applyToAll: Boolean) = transferActions.resolveConflict(action, applyToAll)
    fun cancelActiveTransfer() = transferActions.cancelActiveTransfer()
    fun openArchiveInline(tabId: String, archiveNode: ExplorerNode, openInNewTab: Boolean = false) = archiveActions.openArchiveInline(tabId, archiveNode, openInNewTab)
    fun closeArchiveMount(mountId: String) = archiveActions.closeArchiveMount(mountId)
    fun submitArchivePassword(password: CharArray) = archiveActions.submitArchivePassword(password)
    fun dismissArchivePasswordPrompt() = archiveActions.dismissArchivePasswordPrompt()
    fun openCreateArchiveDialog(nodes: List<ExplorerNode>, targetTabId: String? = null) = archiveActions.openCreateArchiveDialog(nodes, targetTabId)
    fun dismissCreateArchiveDialog() = archiveActions.dismissCreateArchiveDialog()
    fun startCreateArchive(archiveFileName: String, format: ArchiveFormat, level: ArchiveCompressionLevel, password: CharArray?, splitSizeBytes: Long?) = archiveActions.startCreateArchive(archiveFileName, format, level, password, splitSizeBytes)
    fun openExtractArchiveDialogForNode(node: ExplorerNode, usePeerPaneAsDest: Boolean = false) = archiveActions.openExtractArchiveDialogForNode(node, usePeerPaneAsDest)
    fun openExtractActiveArchiveDialog(archiveMountId: String, selectedNodes: List<ExplorerNode> = emptyList()) = archiveActions.openExtractActiveArchiveDialog(archiveMountId, selectedNodes)
    fun quickExtractArchiveHere(node: ExplorerNode) = archiveActions.quickExtractArchiveHere(node)
    fun dismissExtractArchiveDialog() = archiveActions.dismissExtractArchiveDialog()
    fun startExtractArchive(extractIntoSubfolder: Boolean, conflictPolicy: ArchiveConflictPolicy, password: CharArray?) = archiveActions.startExtractArchive(extractIntoSubfolder, conflictPolicy, password)
    fun inspectApk(node: ExplorerNode) = archiveActions.inspectApk(node)
    fun dismissApkInspector() = archiveActions.dismissApkInspector()
    fun openBatchRenameSheet(nodes: List<ExplorerNode>) = batchRenameActions.openBatchRenameSheet(nodes)
    fun updateBatchRenameSpec(transform: (BatchRenameSpec) -> BatchRenameSpec) = batchRenameActions.updateBatchRenameSpec(transform)
    fun dismissBatchRenameSheet() = batchRenameActions.dismissBatchRenameSheet()
    fun applyBatchRename() = batchRenameActions.applyBatchRename()
    fun openPropertiesSheet(node: ExplorerNode) = checksumActions.openPropertiesSheet(node)
    fun computeFullChecksumsNow() = checksumActions.computeFullChecksumsNow()
    fun upgradeCachedFullSha256() = checksumActions.upgradeCachedFullSha256()
    fun updateHashComparisonInput(rawInput: String) = checksumActions.updateHashComparisonInput(rawInput)
    fun dismissPropertiesSheet() = checksumActions.dismissPropertiesSheet()

    fun createFolder(tabId: String, name: String) = ExplorerWorkspaceTabHelper.createFolder(vmScope, mountRegistry, tabsFlow, statusMessageFlow, ::invalidateDirectoryCache, { directoryLoader.loadTabDirectory(it, true) }, tabId, name)
    fun createNewFile(tabId: String, name: String) = ExplorerWorkspaceTabHelper.createNewFile(appContext, vmScope, mountRegistry, tabsFlow, statusMessageFlow, ::invalidateDirectoryCache, { directoryLoader.loadTabDirectory(it, true) }, tabId, name)
    fun enterManualSmbShare(tabId: String, shareName: String) { SmbUriAndHostResolver.sanitizeNdrString(shareName).trim('/', '\\').takeIf { it.isNotEmpty() }?.let { c -> tabsFlow.value.firstOrNull { it.tabId == tabId }?.let { navigateTo(tabId, it.mountId, "/$c", true) } } }
    fun retryTabLoad(tabId: String) = ExplorerWorkspaceTabHelper.retryTabLoad(vmScope, mountRegistry, remoteStorageCoordinator, endpointResolver, serverConfigRepository, tabsFlow, { directoryLoader.loadTabDirectory(it) }, tabId)
    fun resolveVirtualServerEntryForMount(mountId: String) = secondaryActions.resolveVirtualServerEntryForMount(mountId)
    fun testVirtualServerAccount(entry: VirtualServerAccountEntry) = secondaryActions.testVirtualServerAccount(entry)
    fun removeVirtualServerAccount(entry: VirtualServerAccountEntry) = secondaryActions.removeVirtualServerAccount(entry)
    fun remountActiveRootTab(writable: Boolean) = secondaryActions.remountActiveRootTab(writable)
    fun openPosixPermissionsDialog(node: ExplorerNode) = secondaryActions.openPosixPermissionsDialog(node)
    fun applyPosixPermissions(mode: PosixMode, recursive: Boolean) = secondaryActions.applyPosixPermissions(mode, recursive)
    fun dismissPosixPermissionsDialog() { posixDialogStateFlow.value = null }
    fun openRestrictedPathViaPrivilegedMount(tabId: String, targetMountId: String, currentPath: String) { if (mountRegistry.getMount(targetMountId) != null) navigateTo(tabId, targetMountId, currentPath, true) else statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_mount_unavailable) }
    fun stageNodesForHandoff(nodes: List<ExplorerNode>, onReady: (List<Uri>) -> Unit) = secondaryActions.stageNodesForHandoff(nodes, onReady)
    fun toggleNomediaInTab(tabId: String) = ExplorerWorkspaceTabHelper.toggleNomediaInTab(appContext, vmScope, mountRegistry, mediaStoreRepository, tabsFlow, statusMessageFlow, tabId) { directoryLoader.loadTabDirectory(it) }
    fun renameNode(node: ExplorerNode, newName: String) = ExplorerWorkspaceTabHelper.renameNode(appContext, vmScope, mountRegistry, mediaStoreRepository, statusMessageFlow, ::invalidateDirectoryCache, ::clearSelection, ::refreshMatchingTabs, node, newName, remoteStorageCoordinator = remoteStorageCoordinator)
    fun setExplorerShowThumbnails(enabled: Boolean) { vmScope.launch { settingsPreferences.setExplorerShowThumbnails(enabled) } }
    fun setThumbnailsRootFolderPath(path: String) { vmScope.launch { settingsPreferences.setThumbnailsRootFolderPath(path) } }
    fun setGenerateHashesWithThumbnails(enabled: Boolean) { vmScope.launch { settingsPreferences.setGenerateHashesWithThumbnails(enabled) } }
    fun setThumbHashScopeMode(mode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) { vmScope.launch { settingsPreferences.setThumbHashScopeMode(mode) } }
    fun setThumbHashFullReadThreshold(threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) { vmScope.launch { settingsPreferences.setThumbHashFullReadThreshold(threshold) } }
    fun deleteNodes(
        nodes: List<ExplorerNode>, permanentDelete: Boolean,
        useServerTrash: Boolean = true, onRequireSystemConfirm: (() -> Unit)? = null
    ) = ExplorerWorkspaceTabHelper.deleteNodes(
        appContext, vmScope, mountRegistry, recycleBinManager, mediaStoreRepository,
        uiState.value.settings.isRecycleBinActive, uiState.value.settings.recycleBinRetentionDays,
        statusMessageFlow, ::tabTitleFor, ::invalidateDirectoryCache, ::clearSelection, ::refreshMatchingTabs,
        nodes, !permanentDelete, useServerTrash, onRequireSystemConfirm,
        onLocalPathDeleted = { p -> remoteStorageCoordinator?.mirroredThumbDbStore?.invalidateDeletedLocalPath(p) },
        remoteStorageCoordinator = remoteStorageCoordinator
    )
    fun toggleSmbThumbPackForTab(tabId: String) = ExplorerWorkspaceTabHelper.toggleSmbThumbPackForTab(
        vmScope, remoteStorageCoordinator, tabsFlow, smbThumbPackFolderEnabledFlow, statusMessageFlow, ::refreshTab, tabId
    )
    fun postStatusMessage(message: String) { statusMessageFlow.value = UiText.DynamicString(message) }; fun showStatusMessage(message: UiText) { statusMessageFlow.value = message }
    fun showStatusMessage(rawNotice: String) { statusMessageFlow.value = UiText.DynamicString(rawNotice) }; fun clearStatusMessage() { statusMessageFlow.value = null }
    fun switchNextcloudSection(tabId: String, photos: Boolean) = secondaryActions.switchNextcloudSection(tabId, photos); fun refreshNextcloudCapabilitiesAndQuota() = secondaryActions.refreshNextcloudCapabilitiesAndQuota()
    fun toggleNextcloudFavorite(node: ExplorerNode) = secondaryActions.toggleNextcloudFavorite(node); fun openNextcloudShareSheet(node: ExplorerNode, initialTab: Int = 0) = secondaryActions.openNextcloudShareSheet(node, initialTab)
    fun openNextcloudActivitySheet() = secondaryActions.openNextcloudActivitySheet(); fun dismissNextcloudShareSheet() { _nextcloudShareSheetState.value = null }
    fun createNextcloudPublicLink(password: String?, expireDate: String?, hideDownload: Boolean, permissions: Int) = secondaryActions.createNextcloudPublicLink(password, expireDate, hideDownload, permissions)
    fun searchNextcloudSharees(query: String) = secondaryActions.searchNextcloudSharees(query); fun createNextcloudRecipientShare(shareType: NextcloudShareType, shareWith: String, permissions: Int) = secondaryActions.createNextcloudRecipientShare(shareType, shareWith, permissions)
    fun deleteNextcloudShare(shareId: String) = secondaryActions.deleteNextcloudShare(shareId); fun openNextcloudTrashbin() = secondaryActions.openNextcloudTrashbin()
    fun dismissNextcloudTrashbin() { _nextcloudTrashSheetState.value = null }; fun restoreNextcloudTrashItem(item: NextcloudTrashItem) = secondaryActions.restoreNextcloudTrashItem(item)
    fun deleteNextcloudTrashItem(item: NextcloudTrashItem) = secondaryActions.deleteNextcloudTrashItem(item); fun emptyNextcloudTrashbin() = secondaryActions.emptyNextcloudTrashbin()
    fun openNextcloudVersions(node: ExplorerNode) = secondaryActions.openNextcloudVersions(node); fun dismissNextcloudVersions() { _nextcloudVersionsSheetState.value = null }
    fun stageNextcloudVersionForPreview(version: NextcloudFileVersion, fileName: String, onReady: (Uri) -> Unit) = secondaryActions.stageNextcloudVersionForPreview(version, fileName, onReady)
    fun rollbackNextcloudVersion(version: NextcloudFileVersion) = secondaryActions.rollbackNextcloudVersion(version)

    private fun toWorkspaceSnapshot(): ExplorerWorkspaceSnapshot = ExplorerWorkspaceTabHelper.toWorkspaceSnapshot(tabsFlow.value, leftTabIndexFlow.value)
    private fun applyWorkspaceSnapshot(snapshot: ExplorerWorkspaceSnapshot) {
        tabsFlow.value = ExplorerWorkspaceTabHelper.applyWorkspaceSnapshot(tabsFlow.value, snapshot)
        leftTabIndexFlow.value = snapshot.activeIndex.coerceIn(0, (snapshot.tabs.size - 1).coerceAtLeast(0))
        if (rightTabIndexFlow.value >= snapshot.tabs.size) rightTabIndexFlow.value = (snapshot.tabs.size - 1).coerceAtLeast(0)
    }
    private fun resolveWritableDestination(preferredTab: ExplorerTabState?, fallbackNode: ExplorerNode?): Pair<String, String> =
        ExplorerWorkspaceTabHelper.resolveWritableDestination(preferredTab, fallbackNode, activeTabOrNull(), mountRegistry)
    private fun peerTabOrNull(referenceTabId: String? = null): ExplorerTabState? = ExplorerWorkspaceTabHelper.peerTabOrNull(tabsFlow.value, leftTabIndexFlow.value, rightTabIndexFlow.value, focusedPaneFlow.value, referenceTabId)
    private fun buildFallbackRootTab(): ExplorerTabState = ExplorerWorkspaceTabHelper.buildFallbackRootTab(mountRegistry, ::tabTitleFor, ::newTabId)
    private fun buildDefaultBookmarks(): List<ExplorerBookmark> = ExplorerWorkspaceTabHelper.buildDefaultBookmarks(appContext, mountRegistry)
    private fun activeTabOrNull(): ExplorerTabState? = tabsFlow.value.getOrNull(if (focusedPaneFlow.value == ExplorerPane.LEFT) leftTabIndexFlow.value else rightTabIndexFlow.value) ?: tabsFlow.value.firstOrNull()
    private fun tabTitleFor(mountId: String, path: String): String = ExplorerWorkspaceTabHelper.tabTitleFor(appContext, mountId, path, mountRegistry)
    private fun updateTab(tabId: String, transform: (ExplorerTabState) -> ExplorerTabState) { tabsFlow.value = tabsFlow.value.map { if (it.tabId == tabId) transform(it) else it } }
    private fun updateTabContent(tabId: String, transform: (ExplorerTabContentState) -> ExplorerTabContentState) {
        val m = LinkedHashMap(tabContentsFlow.value); m[tabId] = transform(m.remove(tabId) ?: ExplorerTabContentState())
        val activeIds = tabsFlow.value.map { it.tabId }.toSet(); val keep = setOfNotNull(tabId, tabsFlow.value.getOrNull(leftTabIndexFlow.value)?.tabId, tabsFlow.value.getOrNull(rightTabIndexFlow.value)?.tabId)
        m.keys.toList().forEach { if (it !in activeIds) m.remove(it) }
        while (m.size > MAX_CACHED_TAB_CONTENTS) { val old = m.keys.firstOrNull { it !in keep } ?: break; m.remove(old) }
        tabContentsFlow.value = m
    }
    private fun refreshMatchingTabs(mountId: String) { tabsFlow.value.filter { it.mountId == mountId }.forEach { directoryLoader.loadTabDirectory(it.tabId, true) } }
    private fun persistTabs() = ExplorerWorkspaceTabHelper.persistTabs(vmScope, settingsPreferences, tabsFlow.value, leftTabIndexFlow.value)
    private fun newTabId(): String = UUID.randomUUID().toString()

    override fun onCleared() {
        runCatching { appContext.unregisterComponentCallbacks(trimCallbacks) }
        cancelThumbnailsAndAdvanceEpoch(null, null, null); loadJobs.values.forEach { it.cancel() }; loadJobs.clear(); searchJobs.values.forEach { it.cancel() }; searchJobs.clear()
        directoryLruCache.clear(); scrollMemory.clearAll(); thumbReadyRegistry.clear(); checksumActions.cancelJobs(); archiveActions.cancelJobs(); secondaryActions.cancelJobs()
        tabsFlow.value.forEach { if (mountRegistry.getMount(it.mountId)?.providerType == ExplorerProviderType.ARCHIVE) mountRegistry.unmountVirtualArchive(it.mountId) }
        tabContentsFlow.value = emptyMap(); selectedNodesFlow.value = emptyMap(); super.onCleared()
    }

    companion object {
        private const val MAX_CACHED_TAB_CONTENTS = 8
        const val MAX_DIRECTORY_LRU_ENTRIES = 32
        const val THUMBNAIL_SETTLE_DELAY_MS = 120L

        internal data class LoadedDirectorySnapshot(
            val rawNodes: List<ExplorerNode>, val hasNomediaSentinel: Boolean,
            val smbThumbPackEnabled: Boolean?, val isRestrictedScopedDir: Boolean, val isRootWritable: Boolean?
        )
        internal suspend fun loadDirectorySnapshot(
            fs: ExplorerFileSystem, path: String, includeHidden: Boolean, smbClient: SmbStorageClient? = null,
            onProgressiveBatch: (suspend (partialNodes: List<ExplorerNode>, scannedCount: Int) -> Unit)? = null
        ): LoadedDirectorySnapshot = ExplorerDirectoryLoader.loadDirectorySnapshot(fs, path, includeHidden, smbClient, onProgressiveBatch = onProgressiveBatch)
        internal suspend fun createFolderOnIo(fs: ExplorerFileSystem, parentPath: String, name: String): ExplorerNode = withContext(Dispatchers.IO) { fs.createDirectory(parentPath, name) }
        internal suspend fun createNewFileOnIo(fs: ExplorerFileSystem, targetPath: String, mimeType: String) = withContext(Dispatchers.IO) { fs.openOutputStream(targetPath, mimeType, false).use { it.flush() } }
        internal suspend fun renameNodeOnIo(fs: ExplorerFileSystem, path: String, newName: String): ExplorerNode = withContext(Dispatchers.IO) { fs.rename(path, newName) }
        internal suspend fun deleteNodesPermanentlyOnIo(nodes: List<ExplorerNode>, resolveFs: (String) -> ExplorerFileSystem?): Triple<Int, Int, List<String>> = ExplorerWorkspaceTabHelper.deleteNodesPermanentlyOnIo(nodes, resolveFs)
        fun factory(
            context: Context, mountRegistry: MountRegistry, transferQueueManager: ExplorerTransferQueueManager,
            recycleBinManager: RecycleBinManager, batchRenameDateFixer: BatchRenameDateFixer,
            settingsPreferences: AppSettingsPreferences, privacyLockManager: PrivacyLockManager,
            mediaStoreRepository: MediaStoreRepository, archiveManager: ArchiveManager,
            jobQueueRepository: JobQueueRepository, apkMetadataAnalyzer: ApkMetadataAnalyzer,
            remoteStorageCoordinator: RemoteStorageCoordinator? = null, serverConfigRepository: ServerConfigRepository? = null,
            endpointResolver: TwoTierEndpointResolver? = null, formatConversionExecutor: FormatConversionExecutor? = null,
            initialMountId: String? = null, initialPath: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ExplorerViewModel(
                context.applicationContext, mountRegistry, transferQueueManager, recycleBinManager, batchRenameDateFixer,
                settingsPreferences, privacyLockManager, mediaStoreRepository, archiveManager, jobQueueRepository,
                apkMetadataAnalyzer, remoteStorageCoordinator, serverConfigRepository, endpointResolver,
                formatConversionExecutor, initialMountId, initialPath
            ) as T
        }
    }
}
