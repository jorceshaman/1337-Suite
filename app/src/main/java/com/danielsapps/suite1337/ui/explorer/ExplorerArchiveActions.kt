package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveConflictPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCreateRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveExtractRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveJobSpec
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSessionPasswordStore
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef
import com.danielsapps.suite1337.core.explorer.archive.ArchiveVirtualFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Archive mount lifecycle, archive create/extract dialogs, password prompts and the APK inspector. Extracted from [ExplorerViewModel]; behavior unchanged. */
internal class ExplorerArchiveActions(
    private val scope: CoroutineScope,
    private val host: ExplorerActionHost,
    private val mountRegistry: MountRegistry,
    private val archiveManager: ArchiveManager,
    private val jobQueueRepository: JobQueueRepository,
    private val apkMetadataAnalyzer: ApkMetadataAnalyzer,
    private val tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
    private val tabContentsFlow: MutableStateFlow<Map<String, ExplorerTabContentState>>,
    private val archiveCreateStateFlow: MutableStateFlow<ExplorerArchiveCreateDialogState?>,
    private val archiveExtractStateFlow: MutableStateFlow<ExplorerArchiveExtractDialogState?>,
    private val archivePasswordPromptFlow: MutableStateFlow<ExplorerArchivePasswordPromptState?>,
    private val apkInspectorStateFlow: MutableStateFlow<ExplorerApkInspectorState?>,
    private val statusMessageFlow: MutableStateFlow<UiText?>
) {
    private var apkInspectJob: Job? = null

    fun openArchiveInline(
        tabId: String,
        archiveNode: ExplorerNode,
        openInNewTab: Boolean = false
    ) {
        val mounted = mountRegistry.mountVirtualArchive(archiveNode, archiveManager)
        if (openInNewTab) {
            host.openNewTab(mountId = mounted.mountId, path = mounted.rootPath)
        } else {
            host.navigateTo(tabId, mounted.mountId, mounted.rootPath, pushHistory = true)
        }
    }

    fun closeArchiveMount(mountId: String) {
        val vfs = mountRegistry.getVirtualArchiveFileSystem(mountId)
        val affectedTabs = tabsFlow.value.filter { it.mountId == mountId }
        val reloadTabIds = mutableListOf<String>()

        if (affectedTabs.isNotEmpty()) {
            val updated = tabsFlow.value.map { tab ->
                val cleanedHistory = tab.history.filterNot { it.first == mountId }
                if (tab.mountId != mountId) {
                    tab.copy(history = cleanedHistory)
                } else {
                    val fallbackHistoryEntry = cleanedHistory.lastOrNull { (mId, _) ->
                        mountRegistry.getMount(mId)?.isGrantValid == true
                    }
                    val targetMountId: String
                    val targetPath: String
                    val nextHistory: List<Pair<String, String>>
                    if (fallbackHistoryEntry != null) {
                        val idx = cleanedHistory.lastIndexOf(fallbackHistoryEntry)
                        targetMountId = fallbackHistoryEntry.first
                        targetPath = fallbackHistoryEntry.second
                        nextHistory = if (idx > 0) cleanedHistory.take(idx) else emptyList()
                    } else if (vfs != null && mountRegistry.getMount(vfs.hostMountId) != null) {
                        val hostMount = mountRegistry.getMount(vfs.hostMountId)
                        targetMountId = vfs.hostMountId
                        targetPath = ExplorerPathUtils.parentPath(vfs.hostArchivePath, hostMount?.rootPath ?: "/")
                            ?: hostMount?.rootPath
                            ?: "/"
                        nextHistory = emptyList()
                    } else {
                        val fallback = host.buildFallbackRootTab()
                        targetMountId = fallback.mountId
                        targetPath = fallback.currentPath
                        nextHistory = emptyList()
                    }
                    reloadTabIds += tab.tabId
                    tab.copy(
                        mountId = targetMountId,
                        currentPath = targetPath,
                        title = host.tabTitleFor(targetMountId, targetPath),
                        history = nextHistory,
                        searchQuery = "",
                        isSearchOpen = false
                    )
                }
            }
            tabsFlow.value = updated
        }

        mountRegistry.unmountVirtualArchive(mountId)
        vfs?.let { archiveManager.passwordStore.removePassword(it.passwordSessionKey) }
        host.clearSelection()
        host.persistTabs()
        reloadTabIds.forEach { host.loadTabDirectory(it) }
    }

    fun cleanupArchiveMountIfUnused(mountId: String) {
        val vfs = mountRegistry.getVirtualArchiveFileSystem(mountId) ?: return
        val stillOpen = tabsFlow.value.any { it.mountId == mountId }
        if (!stillOpen) {
            mountRegistry.unmountVirtualArchive(mountId)
            archiveManager.passwordStore.removePassword(vfs.passwordSessionKey)
        }
    }

    fun submitArchivePassword(password: CharArray) {
        val prompt = archivePasswordPromptFlow.value ?: run {
            password.fill('\u0000')
            return
        }
        archivePasswordPromptFlow.value = null
        archiveManager.passwordStore.putPassword(prompt.passwordKey, password)
        password.fill('\u0000')
        mountRegistry.getVirtualArchiveFileSystem(prompt.archiveMountId)?.invalidateCache()
        host.loadTabDirectory(prompt.tabId)
    }

    fun dismissArchivePasswordPrompt() {
        val prompt = archivePasswordPromptFlow.value ?: return
        archivePasswordPromptFlow.value = null
        val content = tabContentsFlow.value[prompt.tabId]
        if (content == null || content.rawNodes.isEmpty()) {
            if (!host.navigateUp(prompt.tabId)) {
                closeArchiveMount(prompt.archiveMountId)
            }
        }
    }

    fun openCreateArchiveDialog(
        nodes: List<ExplorerNode>,
        targetTabId: String? = null
    ) {
        if (nodes.isEmpty()) return
        val preferredTab = targetTabId?.let { id -> tabsFlow.value.firstOrNull { it.tabId == id } }
            ?: host.activeTabOrNull()
        val (destMountId, destPath) = host.resolveWritableDestination(preferredTab, nodes.firstOrNull())
        val mountName = mountRegistry.getMount(destMountId)?.displayName ?: destMountId
        val sources = nodes.map { node ->
            ArchiveSourceRef(
                mountId = node.mountId,
                path = node.path,
                name = node.name,
                isDirectory = node.isDirectory
            )
        }
        archiveCreateStateFlow.value = ExplorerArchiveCreateDialogState(
            sources = sources,
            targetMountId = destMountId,
            targetParentPath = destPath,
            destinationSummary = "$mountName ($destPath)"
        )
    }

    fun dismissCreateArchiveDialog() {
        archiveCreateStateFlow.value = null
    }

    fun startCreateArchive(
        archiveFileName: String,
        format: ArchiveFormat,
        level: ArchiveCompressionLevel,
        password: CharArray?,
        splitSizeBytes: Long?
    ) {
        val dialogState = archiveCreateStateFlow.value ?: run {
            password?.fill('\u0000')
            return
        }
        archiveCreateStateFlow.value = null
        val pwdKey = if (password != null && password.isNotEmpty() && format.supportsEncryption) {
            ArchiveSessionPasswordStore.ephemeralJobKey().also { key ->
                archiveManager.passwordStore.putPassword(key, password)
            }
        } else {
            null
        }
        password?.fill('\u0000')

        val request = ArchiveCreateRequest(
            sources = dialogState.sources,
            targetMountId = dialogState.targetMountId,
            targetParentPath = dialogState.targetParentPath,
            archiveFileName = archiveFileName,
            format = format,
            compressionLevel = level,
            passwordSessionKey = pwdKey,
            splitVolumeSizeBytes = splitSizeBytes
        )
        jobQueueRepository.enqueueArchiveJobAsync(ArchiveJobSpec.Create(request))
        host.clearSelection()
        statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_archive_queued_compress, archiveFileName)
    }

    fun openExtractArchiveDialogForNode(
        node: ExplorerNode,
        usePeerPaneAsDest: Boolean = false
    ) {
        val preferredTab = if (usePeerPaneAsDest) {
            host.peerTabOrNull() ?: host.activeTabOrNull()
        } else {
            null
        }
        val (destMountId, destPath) = host.resolveWritableDestination(preferredTab, node)
        val mountName = mountRegistry.getMount(destMountId)?.displayName ?: destMountId
        archiveExtractStateFlow.value = ExplorerArchiveExtractDialogState(
            archiveMountId = node.mountId,
            archivePath = node.path,
            archiveName = node.name,
            targetMountId = destMountId,
            targetParentPath = destPath,
            destinationSummary = "$mountName ($destPath)",
            selectedEntryPaths = null
        )
    }

    fun openExtractActiveArchiveDialog(
        archiveMountId: String,
        selectedNodes: List<ExplorerNode> = emptyList()
    ) {
        val vfs = mountRegistry.getVirtualArchiveFileSystem(archiveMountId) ?: return
        val peer = host.peerTabOrNull()
        val hostMount = mountRegistry.getMount(vfs.hostMountId)
        val hostParent = hostMount?.let {
            ExplorerPathUtils.parentPath(vfs.hostArchivePath, it.rootPath) ?: it.rootPath
        }
        val (destMountId, destPath) = if (peer != null && mountRegistry.getMount(peer.mountId)?.isReadOnly == false) {
            peer.mountId to peer.currentPath
        } else if (hostMount != null && !hostMount.isReadOnly && hostParent != null) {
            hostMount.mountId to hostParent
        } else {
            host.resolveWritableDestination(null, null)
        }
        val mountName = mountRegistry.getMount(destMountId)?.displayName ?: destMountId
        val selectedEntryPaths = selectedNodes
            .mapNotNull { it.path.trimStart('/').takeIf(String::isNotBlank) }
            .takeIf { it.isNotEmpty() }

        archiveExtractStateFlow.value = ExplorerArchiveExtractDialogState(
            archiveMountId = vfs.hostMountId,
            archivePath = vfs.hostArchivePath,
            archiveName = vfs.hostArchiveName,
            targetMountId = destMountId,
            targetParentPath = destPath,
            destinationSummary = "$mountName ($destPath)",
            selectedEntryPaths = selectedEntryPaths
        )
    }

    fun quickExtractArchiveHere(node: ExplorerNode) {
        val (destMountId, destPath) = host.resolveWritableDestination(null, node)
        val vfsMountId = ArchiveVirtualFileSystem.buildMountId(node.mountId, node.path)
        val vfs = mountRegistry.getVirtualArchiveFileSystem(vfsMountId)
        val sessionPassword = vfs?.let { archiveManager.passwordStore.getPassword(it.passwordSessionKey) }
        val pwdKey = if (sessionPassword != null) {
            ArchiveSessionPasswordStore.ephemeralJobKey().also { key ->
                archiveManager.passwordStore.putPassword(key, sessionPassword)
                sessionPassword.fill('\u0000')
            }
        } else {
            null
        }
        val request = ArchiveExtractRequest(
            archiveMountId = node.mountId,
            archivePath = node.path,
            archiveName = node.name,
            targetMountId = destMountId,
            targetParentPath = destPath,
            entryPaths = null,
            extractIntoSubfolder = true,
            conflictPolicy = ArchiveConflictPolicy.KEEP_BOTH,
            passwordSessionKey = pwdKey
        )
        jobQueueRepository.enqueueArchiveJobAsync(ArchiveJobSpec.Extract(request))
        host.clearSelection()
        statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_archive_queued_extract, node.name)
    }

    fun dismissExtractArchiveDialog() {
        archiveExtractStateFlow.value = null
    }

    fun startExtractArchive(
        extractIntoSubfolder: Boolean,
        conflictPolicy: ArchiveConflictPolicy,
        password: CharArray?
    ) {
        val dialogState = archiveExtractStateFlow.value ?: run {
            password?.fill('\u0000')
            return
        }
        archiveExtractStateFlow.value = null
        val pwdKey = if (password != null && password.isNotEmpty()) {
            ArchiveSessionPasswordStore.ephemeralJobKey().also { key ->
                archiveManager.passwordStore.putPassword(key, password)
            }
        } else {
            val vfsMountId = ArchiveVirtualFileSystem.buildMountId(
                dialogState.archiveMountId,
                dialogState.archivePath
            )
            val vfs = mountRegistry.getVirtualArchiveFileSystem(vfsMountId)
            val existing = vfs?.let { archiveManager.passwordStore.getPassword(it.passwordSessionKey) }
            if (existing != null) {
                ArchiveSessionPasswordStore.ephemeralJobKey().also { key ->
                    archiveManager.passwordStore.putPassword(key, existing)
                    existing.fill('\u0000')
                }
            } else {
                null
            }
        }
        password?.fill('\u0000')

        val request = ArchiveExtractRequest(
            archiveMountId = dialogState.archiveMountId,
            archivePath = dialogState.archivePath,
            archiveName = dialogState.archiveName,
            targetMountId = dialogState.targetMountId,
            targetParentPath = dialogState.targetParentPath,
            entryPaths = dialogState.selectedEntryPaths,
            extractIntoSubfolder = extractIntoSubfolder,
            conflictPolicy = conflictPolicy,
            passwordSessionKey = pwdKey
        )
        jobQueueRepository.enqueueArchiveJobAsync(ArchiveJobSpec.Extract(request))
        host.clearSelection()
        statusMessageFlow.value = UiText.StringResource(R.string.explorer_vm_archive_queued_extract, dialogState.archiveName)
    }

    fun inspectApk(node: ExplorerNode) {
        apkInspectJob?.cancel()
        apkInspectorStateFlow.value = ExplorerApkInspectorState(
            node = node,
            isLoading = true,
            report = null,
            errorMessage = null
        )
        apkInspectJob = scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    apkMetadataAnalyzer.inspect(node)
                }
            }.onSuccess { report ->
                apkInspectorStateFlow.value = ExplorerApkInspectorState(
                    node = node,
                    isLoading = false,
                    report = report,
                    errorMessage = null
                )
            }.onFailure { err ->
                if (err !is CancellationException) {
                    apkInspectorStateFlow.value = ExplorerApkInspectorState(
                        node = node,
                        isLoading = false,
                        report = null,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun dismissApkInspector() {
        apkInspectJob?.cancel()
        apkInspectorStateFlow.value = null
    }

    fun cancelJobs() {
        apkInspectJob?.cancel()
    }
}
