package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerSortEngine
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.RootFileSystem
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressHub
import com.danielsapps.suite1337.core.explorer.thumbs.LocalFolderThumbnailSweeper
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.ExplorerViewportSnapshot
import com.danielsapps.suite1337.core.remote.smb.PrecomputedViewportLookup
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbFolderThumbPackCoordinator
import com.danielsapps.suite1337.core.remote.smb.SmbShareEnumerationRestrictedException
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Directory loading with live throttled `"Scanning… N items found"` progress, off-thread row
 * display precomputation, `try/finally`-safe `isDirectoryPaginating` resets, stale-while-revalidate
 * LRU caching, and scoped per-entry thumbnail readiness notifications.
 */
internal class ExplorerDirectoryLoader(
    private val scope: CoroutineScope,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val serverConfigRepository: ServerConfigRepository?,
    private val directoryLruCache: ExplorerDirectoryLruCache,
    private val thumbReadyRegistry: ExplorerThumbReadyRegistry,
    private val thumbnailProgressHub: ExplorerThumbnailProgressHub,
    private val tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
    private val tabContentsFlow: MutableStateFlow<Map<String, ExplorerTabContentState>>,
    private val sortConfigFlow: MutableStateFlow<ExplorerSortConfig>,
    private val viewModeFlow: MutableStateFlow<ExplorerViewMode>,
    private val smbThumbPackFolderEnabledFlow: MutableStateFlow<Map<String, Boolean>>,
    private val isRootCurrentPathWritableFlow: MutableStateFlow<Boolean>,
    private val archivePasswordPromptFlow: MutableStateFlow<ExplorerArchivePasswordPromptState?>,
    private val loadJobs: ConcurrentHashMap<String, Job>,
    private val activeThumbnailJobs: ConcurrentHashMap<String, Job>,
    private val tabVisibleRanges: ConcurrentHashMap<String, IntRange>,
    private val tabVisibleSnapshots: ConcurrentHashMap<String, ExplorerViewportSnapshot>,
    private val viewportGenerationGenerator: AtomicLong,
    private val effectiveShowHiddenProvider: () -> Boolean,
    private val activeTabOrNull: () -> ExplorerTabState?,
    private val cancelThumbnailsAndAdvanceEpoch: (tabId: String?, nextMountId: String?, nextPath: String?) -> Long,
    private val updateTab: (String, (ExplorerTabState) -> ExplorerTabState) -> Unit,
    private val updateTabContent: (String, (ExplorerTabContentState) -> ExplorerTabContentState) -> Unit
) {
    private val readyCollectorStarted = AtomicBoolean(false)

    fun loadTabDirectory(
        tabId: String,
        forceNetworkOnly: Boolean = false,
        isPullRefresh: Boolean = false,
        silentRefresh: Boolean = false
    ) {
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        if (VirtualProtocolRoots.isVirtualMountId(tab.mountId)) {
            cancelThumbnailsAndAdvanceEpoch(tabId, null, null)
            loadJobs.remove(tabId)?.cancel()
            val primary = remoteStorageCoordinator?.configsFlow?.value
                ?: serverConfigRepository?.configsFlow?.value ?: emptyMap()
            val extras = remoteStorageCoordinator?.extraProfilesFlow?.value
                ?: serverConfigRepository?.extraProfilesFlow?.value ?: emptyList()
            val entries = VirtualProtocolRoots.buildAccountEntries(
                tab.mountId, primary, extras, settingsPreferences.settingsState.value
            )
            updateTab(tabId) { it.copy(isRefreshing = false) }
            updateTabContent(tabId) {
                it.copy(
                    isLoading = false, isRefreshing = false,
                    isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                    scanningFoundCount = 0, isSortingLargeFolder = false,
                    rawNodes = emptyList(), nodes = emptyList(), viewportLookup = null,
                    virtualServerEntries = entries, isSmbIpcRestricted = false,
                    isRestrictedScopedDir = false, thumbnailsReady = true,
                    errorMessage = null, errorTechnicalDetails = null
                )
            }
            return
        }
        val fs = mountRegistry.getFileSystem(tab.mountId)
        if (fs == null) {
            cancelThumbnailsAndAdvanceEpoch(tabId, null, null)
            updateTab(tabId) { it.copy(isRefreshing = false) }
            updateTabContent(tabId) {
                it.copy(
                    isLoading = false, isRefreshing = false,
                    isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                    scanningFoundCount = 0, isSortingLargeFolder = false,
                    rawNodes = emptyList(), nodes = emptyList(), viewportLookup = null,
                    thumbnailsReady = false,
                    errorMessage = UiText.StringResource(R.string.explorer_vm_mount_unavailable),
                    errorTechnicalDetails = null
                )
            }
            return
        }

        val normFolder = ExplorerPathUtils.normalizePath(tab.currentPath)
        val includeHidden = effectiveShowHiddenProvider()
        val isRemote = !fs.providerType.isLocal
        val requestEpoch = cancelThumbnailsAndAdvanceEpoch(tabId, tab.mountId, normFolder)
        val cachedEntry = if (!forceNetworkOnly && !isPullRefresh) {
            directoryLruCache.get(tab.mountId, normFolder, includeHidden)
        } else null

        loadJobs.remove(tabId)?.cancel()
        if (isPullRefresh || silentRefresh) {
            if (isPullRefresh) updateTab(tabId) { it.copy(isRefreshing = true) }
            updateTabContent(tabId) {
                it.copy(
                    isRefreshing = if (isPullRefresh) true else it.isRefreshing, isLoading = false,
                    isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                    scanningFoundCount = 0, isSortingLargeFolder = false,
                    thumbnailEpoch = requestEpoch,
                    errorMessage = null, errorTechnicalDetails = null
                )
            }
        } else if (cachedEntry != null) {
            val activeConfig = sortConfigFlow.value
            val cachedSorted: List<ExplorerNode> = if (cachedEntry.sortedForConfig == activeConfig) {
                cachedEntry.rawNodes
            } else {
                val mutable = if (cachedEntry.rawNodes is MutableList) cachedEntry.rawNodes else ArrayList(cachedEntry.rawNodes)
                ExplorerSortEngine.sortInPlace(mutable, activeConfig)
            }
            val cachedLookup = PrecomputedViewportLookup(cachedSorted)
            updateTabContent(tabId) {
                it.copy(
                    rawNodes = cachedSorted, nodes = cachedSorted, viewportLookup = cachedLookup,
                    isLoading = false, isRefreshing = false,
                    isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                    scanningFoundCount = 0, isSortingLargeFolder = false,
                    isRestrictedScopedDir = false, hasNomediaSentinel = cachedEntry.hasNomediaSentinel,
                    thumbnailsReady = !isRemote, thumbnailEpoch = requestEpoch,
                    errorMessage = null, errorTechnicalDetails = null, isSmbIpcRestricted = false
                )
            }
            if (isRemote) {
                schedulePhase2Thumbnails(tabId, tab.mountId, normFolder, fs, cachedSorted, requestEpoch)
            }
        } else {
            updateTabContent(tabId) {
                it.copy(
                    rawNodes = emptyList(), nodes = emptyList(), viewportLookup = null,
                    rawSearchResults = null, searchResults = null,
                    isLoading = true, isRefreshing = false,
                    isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                    scanningFoundCount = 0, isSortingLargeFolder = false,
                    thumbnailsReady = !isRemote, thumbnailEpoch = requestEpoch,
                    errorMessage = null, errorTechnicalDetails = null, isSmbIpcRestricted = false
                )
            }
        }

        loadJobs[tabId] = scope.launch {
            try {
                val snap = loadDirectorySnapshot(
                    fs = fs,
                    path = tab.currentPath,
                    includeHidden = includeHidden,
                    smbClient = null,
                    onScanProgress = { found ->
                        updateTabContent(tabId) { cur ->
                            if (cur.thumbnailEpoch == requestEpoch) {
                                cur.copy(
                                    scanningFoundCount = found,
                                    isProgressiveLoadingMore = if (found >= SmbStorageClient.PROGRESSIVE_BATCH_THRESHOLD) true else cur.isProgressiveLoadingMore
                                )
                            } else cur
                        }
                    },
                    onProgressiveBatch = null
                )
                updateTab(tabId) { it.copy(isRefreshing = false) }
                if (snap.isRootWritable != null && tab.tabId == activeTabOrNull()?.tabId) {
                    isRootCurrentPathWritableFlow.value = snap.isRootWritable
                }
                if (snap.isRestrictedScopedDir) {
                    updateTabContent(tabId) {
                        it.copy(
                            isLoading = false, isRefreshing = false,
                            isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                            scanningFoundCount = 0, isSortingLargeFolder = false,
                            rawNodes = emptyList(), nodes = emptyList(), viewportLookup = null,
                            isRestrictedScopedDir = true, hasNomediaSentinel = false,
                            thumbnailsReady = false, errorMessage = null, errorTechnicalDetails = null
                        )
                    }
                    return@launch
                }
                val activeConfig = sortConfigFlow.value
                if (snap.rawNodes.size >= SORT_BANNER_THRESHOLD) {
                    updateTabContent(tabId) {
                        if (it.thumbnailEpoch == requestEpoch) {
                            it.copy(isSortingLargeFolder = true, scanningFoundCount = snap.rawNodes.size)
                        } else it
                    }
                }
                // Sort strictly once in-place with zero wrapper allocations and share the exact List reference.
                val (sorted, lookup) = withContext(Dispatchers.Default) {
                    val mutable = if (snap.rawNodes is MutableList) snap.rawNodes else ArrayList(snap.rawNodes)
                    val s = ExplorerSortEngine.sortInPlace(mutable, activeConfig)
                    s to PrecomputedViewportLookup(s)
                }
                directoryLruCache.put(
                    tab.mountId, normFolder, includeHidden,
                    CachedDirectoryEntries(sorted, snap.hasNomediaSentinel, snap.isRootWritable, System.currentTimeMillis(), sortedForConfig = activeConfig)
                )
                val currentNodes = tabContentsFlow.value[tabId]?.nodes
                val listChanged = isPullRefresh || cachedEntry == null || currentNodes != sorted
                updateTabContent(tabId) {
                    if (!listChanged) {
                        it.copy(
                            isRefreshing = false, isLoading = false,
                            isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                            scanningFoundCount = 0, isSortingLargeFolder = false,
                            viewportLookup = lookup
                        )
                    } else {
                        it.copy(
                            rawNodes = sorted, nodes = sorted, viewportLookup = lookup,
                            isLoading = false, isRefreshing = false,
                            isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                            scanningFoundCount = 0, isSortingLargeFolder = false,
                            isRestrictedScopedDir = false, hasNomediaSentinel = snap.hasNomediaSentinel,
                            thumbnailsReady = !isRemote, thumbnailEpoch = requestEpoch,
                            errorMessage = null, errorTechnicalDetails = null
                        )
                    }
                }
                if (listChanged || activeThumbnailJobs[tabId]?.isActive != true) {
                    schedulePhase2Thumbnails(tabId, tab.mountId, normFolder, fs, sorted, requestEpoch)
                }
                // Automatic missing-file and deleted-subfolder reconciliation on full unfiltered listings
                // (runs even when thumbnails are OFF or 0 new thumbnails need decoding).
                val mirroredStore = remoteStorageCoordinator?.mirroredThumbDbStore
                if (mirroredStore != null &&
                    !VirtualProtocolRoots.isVirtualMountId(tab.mountId) &&
                    fs.providerType != ExplorerProviderType.CRYPTOMATOR &&
                    fs.providerType != ExplorerProviderType.ARCHIVE
                ) {
                    val serverLabel = if (!fs.providerType.isLocal) {
                        remoteStorageCoordinator.serverLabelForMountId(tab.mountId)
                    } else ""
                    val shareOrVol = if (fs.providerType == ExplorerProviderType.SAF_TREE) {
                        mountRegistry.getMount(tab.mountId)?.displayName.orEmpty()
                    } else ""
                    val reconcileSpec = MirroredThumbFolderSpec(
                        mountId = tab.mountId,
                        providerType = fs.providerType,
                        folderPath = normFolder,
                        serverLabelOrHost = serverLabel,
                        shareOrVolumeLabel = shareOrVol
                    )
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            mirroredStore.reconcileFolderListing(
                                spec = reconcileSpec,
                                liveEntries = sorted,
                                showHiddenFiles = includeHidden,
                                isFilteredOrPartial = false,
                                listingSucceeded = true
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                updateTab(tabId) { it.copy(isRefreshing = false) }
                val ipcRestricted = err is SmbShareEnumerationRestrictedException ||
                    err.cause is SmbShareEnumerationRestrictedException
                if (ipcRestricted) {
                    updateTabContent(tabId) {
                        it.copy(
                            isLoading = false, isRefreshing = false,
                            isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                            scanningFoundCount = 0, isSortingLargeFolder = false,
                            rawNodes = emptyList(), nodes = emptyList(), viewportLookup = null,
                            isSmbIpcRestricted = true, errorMessage = null, errorTechnicalDetails = null
                        )
                    }
                    return@launch
                }
                val pwdErr = err as? ArchivePasswordRequiredException
                    ?: err.cause as? ArchivePasswordRequiredException
                if (pwdErr != null) {
                    mountRegistry.getVirtualArchiveFileSystem(tab.mountId)?.let { vfs ->
                        archivePasswordPromptFlow.value = ExplorerArchivePasswordPromptState(
                            tabId, tab.mountId, vfs.hostMountId, vfs.hostArchivePath,
                            vfs.hostArchiveName, vfs.passwordSessionKey, pwdErr.wrongPassword
                        )
                    }
                }
                val displayErr = pwdErr ?: err
                updateTabContent(tabId) {
                    it.copy(
                        isLoading = false, isRefreshing = false,
                        isProgressiveLoadingMore = false, progressiveLoadedCount = 0,
                        scanningFoundCount = 0, isSortingLargeFolder = false,
                        rawNodes = if (isPullRefresh) it.rawNodes else emptyList(),
                        nodes = if (isPullRefresh) it.nodes else emptyList(),
                        isRestrictedScopedDir = false,
                        errorMessage = UserFriendlyErrorMapper.map(displayErr),
                        errorTechnicalDetails = UserFriendlyErrorMapper.formatRedactedTechnicalDetails(
                            throwable = displayErr, defaultStage = "listDirectory"
                        )
                    )
                }
            } finally {
                // Guarantee pagination/scan flags can never stay wedged true across folder switches.
                updateTabContent(tabId) { cur ->
                    if (cur.thumbnailEpoch == requestEpoch &&
                        (cur.isProgressiveLoadingMore || cur.isSortingLargeFolder || cur.scanningFoundCount > 0 || cur.isLoading)
                    ) {
                        cur.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isProgressiveLoadingMore = false,
                            progressiveLoadedCount = 0,
                            scanningFoundCount = 0,
                            isSortingLargeFolder = false
                        )
                    } else cur
                }
            }
        }
    }

    fun schedulePhase2Thumbnails(
        tabId: String,
        mountId: String,
        normFolder: String,
        fs: ExplorerFileSystem,
        nodes: List<ExplorerNode>,
        requestEpoch: Long
    ) {
        activeThumbnailJobs.remove(tabId)?.cancel()
        thumbnailProgressHub.reset(tabId)
        val thumbManager = remoteStorageCoordinator?.thumbPackManager ?: return
        ensureThumbReadyCollector(thumbManager)
        if (fs.providerType.isLocal) {
            val store = remoteStorageCoordinator.universalThumbPackStore
            val mirroredStore = remoteStorageCoordinator.mirroredThumbDbStore
            val seeder = remoteStorageCoordinator.premadeThumbDbSeeder
            activeThumbnailJobs[tabId] = scope.launch(Dispatchers.IO) {
                try {
                    delay(ExplorerViewModel.THUMBNAIL_SETTLE_DELAY_MS)
                    ensureActive()
                    val curSettings = settingsPreferences.settingsState.value
                    val hashConfig = com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig(
                        enabled = curSettings.generateHashesWithThumbnails &&
                            fs.providerType == ExplorerProviderType.LOCAL_DIRECT,
                        scopeMode = curSettings.thumbHashScopeMode,
                        fullReadThreshold = curSettings.thumbHashFullReadThreshold,
                        isLocal = true,
                        isTier1LanRemote = false,
                    )
                    // Thumbnails OFF or non-media folders stay IDLE (no session, zero progress chrome).
                    val eligibleCount = if (curSettings.explorerShowThumbnails &&
                        fs.providerType == ExplorerProviderType.LOCAL_DIRECT
                    ) {
                        nodes.count { !it.isDirectory && it.isVisualMedia }
                    } else 0
                    val sink = if (eligibleCount > 0) thumbnailProgressHub.openSession(tabId, eligibleCount) else null
                    sink?.onSeeding(0)
                    val localSpec = MirroredThumbFolderSpec(
                        mountId = mountId, providerType = fs.providerType, folderPath = normFolder
                    )
                    val imported = if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && eligibleCount > 0) {
                        runCatching { mirroredStore.importAndCleanupLegacyLocalPack(File(normFolder), localSpec) }.getOrDefault(0)
                    } else 0
                    val localDbBackend = if (eligibleCount > 0) mirroredStore.asStorageBackend(localSpec) else null
                    val seeded = if (localDbBackend != null) {
                        val (_, localReader) = SmbFolderThumbPackCoordinator.localBackendsFor(normFolder)
                        val existing = mirroredStore.loadExistingIndexMapSync(localSpec).keys
                        if (sink != null && existing.isNotEmpty()) {
                            sink.onSeeding(nodes.count { !it.isDirectory && it.isVisualMedia && it.name in existing })
                        }
                        SmbFolderThumbPackCoordinator.seedFolderIfHinted(
                            seeder = seeder, packStore = store, mountId = mountId,
                            normFolder = normFolder, nodes = nodes, alreadyIndexedNames = existing,
                            packBackend = localDbBackend, sidecarReader = localReader
                        )
                    } else 0
                    if (imported > 0 || seeded > 0) {
                        thumbReadyRegistry.markFolderSeeded(mountId, normFolder)
                    }
                    if (sink != null || hashConfig.enabled) {
                        val startIndex = (tabVisibleSnapshots[tabId]?.visibleRange ?: tabVisibleRanges[tabId])?.first ?: 0
                        val locCoord = remoteStorageCoordinator.thumbnailLocationQueueCoordinator
                        val locKey = locCoord?.resolveQueueKey(mountId, fs.providerType, normFolder)
                        LocalFolderThumbnailSweeper(
                            store = mirroredStore,
                            thumbManager = thumbManager,
                            locationKeyId = locKey?.keyId ?: com.danielsapps.suite1337.core.explorer.thumbs.BackgroundThumbWork.DEFAULT_LOCATION_KEY,
                            visibleRangeProvider = { tabVisibleSnapshots[tabId]?.visibleRange ?: tabVisibleRanges[tabId] },
                            shouldYieldTier2 = { locKey != null && locCoord.hasActiveJobForLocation(locKey.keyId) }
                        ).sweep(localSpec, nodes, startIndex, sink, hashConfig) { written ->
                            for (w in written) thumbReadyRegistry.markReadyEntry(mountId, normFolder, w.name)
                        }
                    }
                } catch (_: CancellationException) {
                } catch (_: Throwable) {
                }
            }
            return
        }
        val smbClient = remoteStorageCoordinator.smbClientForMountId(mountId)
        activeThumbnailJobs[tabId] = scope.launch(Dispatchers.IO) {
            try {
                delay(ExplorerViewModel.THUMBNAIL_SETTLE_DELAY_MS)
                ensureActive()
                val liveTab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return@launch
                if (liveTab.mountId != mountId || ExplorerPathUtils.normalizePath(liveTab.currentPath) != normFolder) {
                    return@launch
                }
                if (!thumbManager.isRequestStillActive(requestEpoch, mountId, normFolder)) return@launch
                val curSettings = settingsPreferences.settingsState.value
                val showThumbs = curSettings.explorerShowThumbnails
                val serverLabel = remoteStorageCoordinator.serverLabelForMountId(mountId)
                val remoteHashConfig = com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig(
                    enabled = curSettings.generateHashesWithThumbnails,
                    scopeMode = curSettings.thumbHashScopeMode,
                    fullReadThreshold = curSettings.thumbHashFullReadThreshold,
                    isLocal = false,
                    isTier1LanRemote = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                        .isTier1LanProvider(fs.providerType, serverLabel),
                )
                if (!showThumbs && !remoteHashConfig.enabled) return@launch

                thumbManager.folderScheduler.registerFolderNodes(mountId, normFolder, nodes, requestEpoch)
                updateTabContent(tabId) { content ->
                    if (content.thumbnailEpoch == requestEpoch && !content.thumbnailsReady) {
                        content.copy(thumbnailsReady = true)
                    } else content
                }
                if (smbClient != null) {
                    val initialSnap = tabVisibleSnapshots[tabId]
                    val eligibleCount = if (showThumbs) nodes.count { SmbThumbnailPackManager.classifyThumbnailLane(it) != null } else 0
                    val progressSink = if (eligibleCount > 0) {
                        thumbnailProgressHub.openSession(tabId, eligibleCount) {
                            thumbManager.folderScheduler.stopSweepForTab(tabId)
                        }
                    } else null
                    thumbManager.warmFolderThumbnails(
                        requestEpoch = requestEpoch,
                        mountId = mountId,
                        folderPath = normFolder,
                        nodes = nodes,
                        mode = if (showThumbs) ExplorerRemoteThumbMode.SHARED_PACK else ExplorerRemoteThumbMode.OFF,
                        visibleRange = initialSnap?.visibleRange ?: tabVisibleRanges[tabId] ?: (0..15),
                        smbClient = smbClient,
                        tabId = tabId,
                        initialVisiblePaths = initialSnap?.visiblePaths.orEmpty(),
                        initialViewportGeneration = initialSnap?.generation?.takeIf { it > 0L }
                            ?: viewportGenerationGenerator.get(),
                        onThumbCached = { cachedNode ->
                            thumbReadyRegistry.markReady(mountId, cachedNode.path)
                        },
                        progress = progressSink,
                        hashSweepConfig = remoteHashConfig,
                    )
                } else if (remoteHashConfig.enabled && fs.providerType != ExplorerProviderType.ARCHIVE) {
                    val spec = MirroredThumbFolderSpec(
                        mountId = mountId,
                        providerType = fs.providerType,
                        folderPath = normFolder,
                        serverLabelOrHost = serverLabel,
                    )
                    com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper.sweepFolderHashes(
                        store = remoteStorageCoordinator.mirroredThumbDbStore,
                        spec = spec,
                        nodes = nodes,
                        config = remoteHashConfig,
                        computeHash = { hashNode, hook ->
                            com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                                .computeExplorerFsFileHash(fs, hashNode, remoteHashConfig, hook)
                        },
                        onChunkHook = {
                            ensureActive()
                            if (!thumbManager.isRequestStillActive(requestEpoch, mountId, normFolder)) {
                                throw CancellationException("Remote hash sweep superseded")
                            }
                        },
                    )
                }
            } catch (_: CancellationException) {
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureThumbReadyCollector(thumbManager: SmbThumbnailPackManager) {
        if (!readyCollectorStarted.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            thumbManager.thumbReady.collect { ev ->
                thumbReadyRegistry.markReady(ev.mountId, ev.virtualPath)
            }
        }
    }

    companion object {
        private const val PROGRESSIVE_PREVIEW_LIMIT = 1_000
        private const val SORT_BANNER_THRESHOLD = 1_000

        internal suspend fun loadDirectorySnapshot(
            fs: ExplorerFileSystem,
            path: String,
            includeHidden: Boolean,
            smbClient: SmbStorageClient? = null,
            onScanProgress: ((foundCount: Int) -> Unit)? = null,
            onProgressiveBatch: (suspend (partialNodes: List<ExplorerNode>, scannedCount: Int) -> Unit)? = null
        ): ExplorerViewModel.Companion.LoadedDirectorySnapshot = withContext(Dispatchers.IO) {
            val isRootWritable = if (fs is RootFileSystem) {
                runCatching { fs.isMountPointWritable(path) }.getOrDefault(false)
            } else null
            val restricted = (fs as? LocalDirectFileSystem)?.let { !it.isDirectoryListingPermitted(path) } ?: false
            if (restricted) {
                return@withContext ExplorerViewModel.Companion.LoadedDirectorySnapshot(
                    rawNodes = emptyList(), hasNomediaSentinel = false, smbThumbPackEnabled = null,
                    isRestrictedScopedDir = true, isRootWritable = isRootWritable
                )
            }
            val raw = if (fs is SmbExplorerFileSystem && onProgressiveBatch != null) {
                fs.listDirectoryStreaming(path, includeHidden, onProgressiveBatch, onScanProgress)
            } else {
                fs.listDirectory(path, includeHidden = includeHidden, onScanProgress = onScanProgress)
            }
            val hasNomedia = if (!fs.providerType.isLocal) {
                raw.any { it.name.equals(".nomedia", ignoreCase = true) }
            } else {
                val statNode = try { fs.stat(path) } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { null }
                statNode?.hasNomediaSentinel ?: raw.any { it.name.equals(".nomedia", ignoreCase = true) }
            }
            ExplorerViewModel.Companion.LoadedDirectorySnapshot(
                rawNodes = raw, hasNomediaSentinel = hasNomedia, smbThumbPackEnabled = null,
                isRestrictedScopedDir = false, isRootWritable = isRootWritable
            )
        }
    }
}
