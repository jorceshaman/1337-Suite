package com.danielsapps.suite1337.ui.explorer

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerSortEngine
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.PosixMode
import com.danielsapps.suite1337.core.explorer.privileged.PrivilegedFileOperations
import com.danielsapps.suite1337.core.explorer.privileged.RootFileSystem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCreateShareRequest
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudSharePermissionBitmask
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudShareType
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudTrashItem
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
 * Search, 24-hour `smart_share/<originalName>` handoff staging, virtual server CRUD,
 * Nextcloud ecosystem sheets, and Root/Shizuku privileged helpers split out of [ExplorerViewModel].
 */
internal class ExplorerSecondaryActions(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val host: ExplorerActionHost,
    private val mountRegistry: MountRegistry,
    private val mediaStoreRepository: MediaStoreRepository,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val serverConfigRepository: ServerConfigRepository?,
    private val endpointResolver: TwoTierEndpointResolver?,
    private val tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
    private val tabContentsFlow: MutableStateFlow<Map<String, ExplorerTabContentState>>,
    private val sortConfigFlow: MutableStateFlow<ExplorerSortConfig>,
    private val posixDialogStateFlow: MutableStateFlow<ExplorerPosixDialogState?>,
    private val isRootCurrentPathWritableFlow: MutableStateFlow<Boolean>,
    private val statusMessageFlow: MutableStateFlow<UiText?>,
    private val nextcloudShareSheetFlow: MutableStateFlow<NextcloudShareSheetState?>,
    private val nextcloudTrashSheetFlow: MutableStateFlow<NextcloudTrashSheetState?>,
    private val nextcloudVersionsSheetFlow: MutableStateFlow<NextcloudVersionsSheetState?>,
    private val searchJobs: ConcurrentHashMap<String, Job>,
    private val effectiveShowHiddenProvider: () -> Boolean,
    private val updateTab: (String, (ExplorerTabState) -> ExplorerTabState) -> Unit,
    private val updateTabContent: (String, (ExplorerTabContentState) -> ExplorerTabContentState) -> Unit
) {
    private var posixJob: Job? = null
    private var handoffStageJob: Job? = null

    fun cancelJobs() {
        posixJob?.cancel()
        handoffStageJob?.cancel()
    }

    fun setSearchQuery(tabId: String, query: String) {
        updateTab(tabId) { it.copy(searchQuery = query, isSearchOpen = true) }
        searchJobs.remove(tabId)?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            updateTabContent(tabId) { it.copy(rawSearchResults = null, searchResults = null, isSearching = false) }
            return
        }
        val tab = tabsFlow.value.firstOrNull { it.tabId == tabId } ?: return
        val fs = mountRegistry.getFileSystem(tab.mountId) ?: return
        val tokens = trimmed.lowercase(Locale.US).split(Regex("\\s+")).filter { it.isNotBlank() }
        val includeHidden = effectiveShowHiddenProvider()

        searchJobs[tabId] = scope.launch {
            delay(180L)
            updateTabContent(tabId) { it.copy(isSearching = true, rawSearchResults = emptyList(), searchResults = emptyList()) }
            val indexed = withContext(Dispatchers.IO) {
                runCatching { fs.searchIndexed(tab.currentPath, trimmed, includeHidden, MAX_SEARCH_RESULTS) }.getOrNull()
            }
            if (indexed != null) {
                val sorted = ExplorerSortEngine.sort(indexed, sortConfigFlow.value)
                updateTabContent(tabId) { it.copy(rawSearchResults = indexed, searchResults = sorted, isSearching = false) }
                return@launch
            }
            val matches = ArrayList<ExplorerNode>()
            try {
                withContext(Dispatchers.IO) {
                    val queue = ArrayDeque<Pair<String, Int>>()
                    queue.addLast(tab.currentPath to 0)
                    var visitedDirs = 0
                    while (queue.isNotEmpty() && visitedDirs < MAX_SEARCH_DIRS && matches.size < MAX_SEARCH_RESULTS) {
                        coroutineContext.ensureActive()
                        val (dirPath, depth) = queue.removeFirst()
                        visitedDirs++
                        val children = runCatching { fs.listDirectory(dirPath, includeHidden) }.getOrDefault(emptyList())
                        for (child in children) {
                            coroutineContext.ensureActive()
                            val n = child.name.lowercase(Locale.US)
                            val e = child.extension.lowercase(Locale.US)
                            val m = child.mimeType.lowercase(Locale.US)
                            if (tokens.all { n.contains(it) || e.contains(it) || m.contains(it) }) {
                                matches += child
                                if (matches.size % 40 == 0) {
                                    val snap = matches.toList()
                                    val sorted = ExplorerSortEngine.sort(snap, sortConfigFlow.value)
                                    updateTabContent(tabId) { it.copy(rawSearchResults = snap, searchResults = sorted, isSearching = true) }
                                }
                                if (matches.size >= MAX_SEARCH_RESULTS) break
                            }
                            if (child.isDirectory && depth < MAX_SEARCH_DEPTH) queue.addLast(child.path to (depth + 1))
                        }
                    }
                }
                val finalRaw = matches.toList()
                val finalSorted = ExplorerSortEngine.sort(finalRaw, sortConfigFlow.value)
                updateTabContent(tabId) { it.copy(rawSearchResults = finalRaw, searchResults = finalSorted, isSearching = false) }
            } catch (_: CancellationException) {
            }
        }
    }

    fun resolveVirtualServerEntryForMount(mountId: String): VirtualServerAccountEntry? {
        val canonicalId = remoteStorageCoordinator?.resolveCanonicalMountId(mountId) ?: mountId
        val serviceId = RemoteStorageCoordinator.serviceIdForMountId(canonicalId) ?: return null
        val extraProfileId = RemoteStorageCoordinator.extraProfileIdFromMountId(canonicalId)
        val cfg = if (extraProfileId != null) {
            (remoteStorageCoordinator?.extraProfilesFlow?.value ?: serverConfigRepository?.extraProfilesFlow?.value ?: emptyList())
                .firstOrNull { it.profileId == extraProfileId }?.config
        } else {
            (remoteStorageCoordinator?.configsFlow?.value ?: serverConfigRepository?.configsFlow?.value ?: emptyMap())[serviceId]
        } ?: return null
        return VirtualServerAccountEntry(
            key = canonicalId, serviceId = serviceId, profileId = extraProfileId, mountId = canonicalId,
            displayName = cfg.displayLabel.ifBlank { serviceId.displayName },
            hostLabel = cfg.tier1LocalUrl.ifBlank { cfg.effectiveTier2Url },
            userLabel = cfg.username, config = cfg
        )
    }

    fun testVirtualServerAccount(entry: VirtualServerAccountEntry) {
        val resolver = endpointResolver ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { resolver.testTwoTierConnection(entry.config, persistState = entry.profileId == null) }
            }.onSuccess { report ->
                val ok = report.resolvedState.isReachable
                val latency = report.tier1Outcome?.latencyMs ?: report.tier2Outcome?.latencyMs ?: 0L
                val reason = report.tier1Outcome?.message ?: report.tier2Outcome?.message ?: "Unreachable"
                statusMessageFlow.value = if (ok) {
                    UiText.StringResource(R.string.explorer_virtual_server_test_ok, entry.displayName, latency)
                } else {
                    UiText.StringResource(R.string.explorer_virtual_server_test_fail, entry.displayName, reason)
                }
            }.onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun removeVirtualServerAccount(entry: VirtualServerAccountEntry) {
        val repo = serverConfigRepository ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (entry.profileId != null) {
                        repo.removeExtraProfile(entry.profileId)
                        remoteStorageCoordinator?.evictCachesForExtraProfileAsync(entry.mountId)
                    } else {
                        repo.clearCredentials(entry.serviceId)
                        remoteStorageCoordinator?.evictCachesForServiceAsync(entry.serviceId)
                        endpointResolver?.clearState(entry.serviceId)
                    }
                    mountRegistry.refreshMounts()
                }
                tabsFlow.value.filter { VirtualProtocolRoots.isVirtualMountId(it.mountId) }.forEach { host.loadTabDirectory(it.tabId) }
            }.onSuccess {
                statusMessageFlow.value = UiText.StringResource(R.string.explorer_virtual_server_removed, entry.displayName)
            }.onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun remountActiveRootTab(writable: Boolean) {
        val tab = host.activeTabOrNull() ?: return
        val rootFs = mountRegistry.getFileSystem(tab.mountId) as? RootFileSystem ?: return
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { rootFs.remountPartition(tab.currentPath, writable) } }
                .onSuccess { mp ->
                    isRootCurrentPathWritableFlow.value = writable
                    statusMessageFlow.value = UiText.StringResource(R.string.explorer_root_remount_ok, mp, if (writable) "R/W" else "R/O")
                    host.loadTabDirectory(tab.tabId)
                }
                .onFailure { err ->
                    statusMessageFlow.value = UiText.StringResource(
                        R.string.explorer_root_remount_failed, tab.currentPath, err.message ?: err.javaClass.simpleName
                    )
                }
        }
    }

    fun openPosixPermissionsDialog(node: ExplorerNode) {
        val fs = mountRegistry.getFileSystem(node.mountId) ?: return
        val priv = fs as? PrivilegedFileOperations ?: run {
            statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_posix_unsupported, node.name)
            return
        }
        posixDialogStateFlow.value = ExplorerPosixDialogState(node = node, isLoading = true)
        posixJob?.cancel()
        posixJob = scope.launch {
            runCatching { withContext(Dispatchers.IO) { priv.inspectPosixDetails(node.path) } }
                .onSuccess { details ->
                    posixDialogStateFlow.value = ExplorerPosixDialogState(node = node, isLoading = false, details = details)
                }
                .onFailure { err ->
                    posixDialogStateFlow.value = ExplorerPosixDialogState(node = node, isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err))
                }
        }
    }

    fun applyPosixPermissions(mode: PosixMode, recursive: Boolean) {
        val current = posixDialogStateFlow.value ?: return
        val fs = mountRegistry.getFileSystem(current.node.mountId) ?: return
        val priv = fs as? PrivilegedFileOperations ?: run {
            statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_posix_unsupported, current.node.name)
            posixDialogStateFlow.value = null
            return
        }
        posixDialogStateFlow.value = current.copy(isApplying = true)
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { priv.setPermissions(current.node.path, mode, recursive) } }
                .onSuccess {
                    posixDialogStateFlow.value = null
                    statusMessageFlow.value = UiText.StringResource(
                        R.string.explorer_vm_posix_updated,
                        mode.toOctalString(),
                        mode.toSymbolicString(current.node.kind)
                    )
                    host.refreshMatchingTabs(current.node.mountId)
                }
                .onFailure { err ->
                    posixDialogStateFlow.value = current.copy(isApplying = false)
                    statusMessageFlow.value = UserFriendlyErrorMapper.map(err)
                }
        }
    }

    /**
     * Stages remote/SAF files into `cacheDir/smart_share/<slot>/<originalName>` with a `24h` TTL
     * so background upload targets (e.g., Google Drive) preserve original filenames & `.apk` extensions.
     */
    fun stageNodesForHandoff(nodes: List<ExplorerNode>, onReady: (List<Uri>) -> Unit) {
        val fileNodes = nodes.filter { !it.isDirectory }
        if (fileNodes.isEmpty()) return
        host.clearSelection()
        if (fileNodes.all { it.providerType == ExplorerProviderType.LOCAL_DIRECT }) {
            onReady(fileNodes.map { node ->
                val f = File(node.path)
                if (f.exists()) Uri.fromFile(f) else Uri.parse(node.uriString)
            })
            return
        }
        handoffStageJob?.cancel()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.explorer_vm_staging_count, fileNodes.size)
        handoffStageJob = scope.launch {
            val stagedResult = runCatching {
                withContext(Dispatchers.IO) {
                    val stageRoot = File(appContext.cacheDir, "smart_share").apply { mkdirs() }
                    val cutoffMs = System.currentTimeMillis() - SMART_SHARE_TTL_MS
                    stageRoot.listFiles()?.forEach { entry ->
                        if (entry.lastModified() < cutoffMs) runCatching { entry.deleteRecursively() }
                    }
                    fileNodes.map { node ->
                        ensureActive()
                        if (node.providerType == ExplorerProviderType.LOCAL_DIRECT && File(node.path).canRead()) {
                            return@map Uri.fromFile(File(node.path))
                        }
                        val fs = mountRegistry.getFileSystem(node.mountId)
                        if (fs == null && node.uriString.startsWith("content://")) return@map Uri.parse(node.uriString)
                        if (fs == null) throw IOException("Mount unavailable: ${node.mountId}")
                        val cleanName = node.name.replace(Regex("[/\\\\\\u0000]"), "_").trim().ifBlank { "staged.bin" }
                        val slotDir = File(stageRoot, "handoff_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
                        val stagedFile = File(slotDir, cleanName)
                        val buf = ByteArray(65_536)
                        fs.openInputStream(node.path).use { input ->
                            stagedFile.outputStream().use { output ->
                                while (true) {
                                    ensureActive()
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    output.write(buf, 0, read)
                                }
                            }
                        }
                        FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", stagedFile)
                    }
                }
            }
            stagedResult.onSuccess { uris -> if (uris.isNotEmpty()) onReady(uris) }
                .onFailure { err -> if (err !is CancellationException) statusMessageFlow.value = UserFriendlyErrorMapper.map(err) }
        }
    }

    fun switchNextcloudSection(tabId: String, photos: Boolean) {
        val targetPath = if (photos) NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT else "/"
        host.navigateTo(tabId, NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID, targetPath, true)
    }

    fun refreshNextcloudCapabilitiesAndQuota() {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    coord.nextcloudOcsClient.fetchCapabilities(forceRefresh = true)
                    coord.nextcloudOcsClient.fetchUserAndPublishQuota()
                    mountRegistry.refreshQuotas()
                }
            }.onSuccess { statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_status_caps_refreshed) }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun toggleNextcloudFavorite(node: ExplorerNode) {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { coord.nextcloudClient.setFavorite(node.path, !node.isFavorite) } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_status_favorite_updated)
                    host.activeTabOrNull()?.let { host.refreshTab(it.tabId, true) }
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun openNextcloudShareSheet(node: ExplorerNode, initialTab: Int = 0) {
        val coord = remoteStorageCoordinator ?: return
        nextcloudShareSheetFlow.value = NextcloudShareSheetState(node = node, initialTab = initialTab, isLoading = true)
        scope.launch {
            val shares = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listSharesForPath(node.path) } }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }.getOrDefault(emptyList())
            val acts = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listActivities(node.remoteFileId) }.getOrDefault(emptyList()) }
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false, shares = shares, activities = acts)
        }
    }

    fun openNextcloudActivitySheet() {
        val coord = remoteStorageCoordinator ?: return
        nextcloudShareSheetFlow.value = NextcloudShareSheetState(node = null, initialTab = 1, isLoading = true)
        scope.launch {
            val acts = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listActivities(null) } }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }.getOrDefault(emptyList())
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false, activities = acts)
        }
    }

    fun createNextcloudPublicLink(password: String?, expireDate: String?, hideDownload: Boolean, permissions: Int) {
        val coord = remoteStorageCoordinator ?: return
        val node = nextcloudShareSheetFlow.value?.node ?: return
        scope.launch {
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = true)
            runCatching {
                withContext(Dispatchers.IO) {
                    coord.nextcloudOcsClient.createShare(
                        NextcloudCreateShareRequest(
                            path = node.path, shareType = NextcloudShareType.PUBLIC_LINK, permissions = permissions,
                            password = password, expireDate = expireDate, hideDownload = hideDownload,
                            publicUpload = NextcloudSharePermissionBitmask.has(permissions, NextcloudSharePermissionBitmask.CREATE)
                        )
                    )
                }
            }.onSuccess {
                statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_share_created)
                val updated = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listSharesForPath(node.path) }.getOrDefault(emptyList()) }
                nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false, shares = updated)
            }.onFailure {
                nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false)
                statusMessageFlow.value = UserFriendlyErrorMapper.map(it)
            }
        }
    }

    fun searchNextcloudSharees(query: String) {
        val coord = remoteStorageCoordinator ?: return
        val node = nextcloudShareSheetFlow.value?.node ?: return
        scope.launch {
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isSearchingSharees = true)
            val found = withContext(Dispatchers.IO) {
                runCatching { coord.nextcloudOcsClient.searchSharees(query, if (node.isDirectory) "folder" else "file") }.getOrDefault(emptyList())
            }
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isSearchingSharees = false, sharees = found)
        }
    }

    fun createNextcloudRecipientShare(shareType: NextcloudShareType, shareWith: String, permissions: Int) {
        val coord = remoteStorageCoordinator ?: return
        val node = nextcloudShareSheetFlow.value?.node ?: return
        scope.launch {
            nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = true)
            runCatching {
                withContext(Dispatchers.IO) {
                    coord.nextcloudOcsClient.createShare(NextcloudCreateShareRequest(node.path, shareType, shareWith, permissions))
                }
            }.onSuccess {
                statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_share_created)
                val updated = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listSharesForPath(node.path) }.getOrDefault(emptyList()) }
                nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false, shares = updated)
            }.onFailure {
                nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(isLoading = false)
                statusMessageFlow.value = UserFriendlyErrorMapper.map(it)
            }
        }
    }

    fun deleteNextcloudShare(shareId: String) {
        val coord = remoteStorageCoordinator ?: return
        val node = nextcloudShareSheetFlow.value?.node ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.deleteShare(shareId) } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_share_deleted)
                    val updated = withContext(Dispatchers.IO) { runCatching { coord.nextcloudOcsClient.listSharesForPath(node.path) }.getOrDefault(emptyList()) }
                    nextcloudShareSheetFlow.value = nextcloudShareSheetFlow.value?.copy(shares = updated)
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun openNextcloudTrashbin() {
        val coord = remoteStorageCoordinator ?: return
        nextcloudTrashSheetFlow.value = NextcloudTrashSheetState(isLoading = true)
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.listTrashbin() } }
                .onSuccess { nextcloudTrashSheetFlow.value = NextcloudTrashSheetState(isLoading = false, items = it) }
                .onFailure {
                    nextcloudTrashSheetFlow.value = NextcloudTrashSheetState(isLoading = false)
                    statusMessageFlow.value = UserFriendlyErrorMapper.map(it)
                }
        }
    }

    fun restoreNextcloudTrashItem(item: NextcloudTrashItem) {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.restoreTrashItem(item) } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_trash_restored, item.originalFileName)
                    openNextcloudTrashbin()
                    host.activeTabOrNull()?.let { host.refreshTab(it.tabId, true) }
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun deleteNextcloudTrashItem(item: NextcloudTrashItem) {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.deleteTrashItemPermanently(item) } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_trash_deleted, item.originalFileName)
                    openNextcloudTrashbin()
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun emptyNextcloudTrashbin() {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.emptyTrashbin() } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_trash_emptied)
                    nextcloudTrashSheetFlow.value = NextcloudTrashSheetState(isLoading = false, items = emptyList())
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun openNextcloudVersions(node: ExplorerNode) {
        val coord = remoteStorageCoordinator ?: return
        val fileId = node.remoteFileId ?: return
        nextcloudVersionsSheetFlow.value = NextcloudVersionsSheetState(node = node, isLoading = true)
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.listFileVersions(fileId) } }
                .onSuccess { nextcloudVersionsSheetFlow.value = NextcloudVersionsSheetState(node = node, isLoading = false, versions = it) }
                .onFailure {
                    nextcloudVersionsSheetFlow.value = NextcloudVersionsSheetState(node = node, isLoading = false)
                    statusMessageFlow.value = UserFriendlyErrorMapper.map(it)
                }
        }
    }

    fun stageNextcloudVersionForPreview(version: NextcloudFileVersion, fileName: String, onReady: (Uri) -> Unit) {
        val coord = remoteStorageCoordinator ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val stageDir = File(appContext.cacheDir, "smart_share").apply { mkdirs() }
                    val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "version.bin" }
                    val outFile = File(stageDir, "ncver_${version.versionId}_$safeName")
                    coord.nextcloudClient.openVersionInputStream(version).use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                    }
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", outFile)
                }
            }
            result.onSuccess(onReady).onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    fun rollbackNextcloudVersion(version: NextcloudFileVersion) {
        val coord = remoteStorageCoordinator ?: return
        val fileName = nextcloudVersionsSheetFlow.value?.node?.name.orEmpty()
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { coord.nextcloudClient.rollbackToVersion(version) } }
                .onSuccess {
                    statusMessageFlow.value = UiText.StringResource(R.string.nextcloud_versions_rolled_back, fileName)
                    nextcloudVersionsSheetFlow.value = null
                    host.activeTabOrNull()?.let { host.refreshTab(it.tabId, true) }
                }
                .onFailure { statusMessageFlow.value = UserFriendlyErrorMapper.map(it) }
        }
    }

    companion object {
        const val SMART_SHARE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MAX_SEARCH_DEPTH = 16
        private const val MAX_SEARCH_RESULTS = 1000
        private const val MAX_SEARCH_DIRS = 6000
    }
}
