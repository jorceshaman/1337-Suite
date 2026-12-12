package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher
import com.danielsapps.suite1337.core.explorer.apk.ApkInstallEvent
import com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.ui.gallery.AlbumTransferAction
import com.danielsapps.suite1337.ui.gallery.UniversalStorageFolderPickerSheet
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.components.LocalAppNavigationChrome
import com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.transfer.LocalTransfersQueueShortcut
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun ExplorerScreen(
    viewModel: ExplorerViewModel,
    imageLoader: ImageLoader,
    fileTransferManager: FileTransferManager,
    onRequestPrivacyUnlock: (reason: String, onGranted: () -> Unit) -> Unit,
    onOpenInGalleryFolder: (dirPath: String, hasNomedia: Boolean) -> Unit,
    onOpenInGalleryViewer: (dirPath: String, hasNomedia: Boolean, itemUriString: String, displayName: String) -> Unit,
    onOpenInMediaStudio: (uri: Uri, panel: StudioPanel) -> Unit,
    onOpenInMerger: (uris: List<Uri>) -> Unit = {},
    onOpenInRawLutStudio: (uri: Uri) -> Unit = {},
    onOpenInLayerPhotoStudio: (uri: Uri) -> Unit,
    onOpenInBatchImageStudio: (uris: List<Uri>) -> Unit,
    onOpenInMediaPlayer: (uri: Uri) -> Unit,
    onOpenInInspector: (uri: Uri) -> Unit,
    onOpenInRepair: (uri: Uri) -> Unit,
    onOpenInLocalAi: (tool: LocalAiStudioTool, uri: Uri) -> Unit,
    onOpenInAiEnhancer: (uris: List<Uri>) -> Unit = {},
    onOpenBatchRenameDateFixer: (uris: List<Uri>) -> Unit,
    onSmartShare: (uris: List<Uri>) -> Unit,
    onLocalSend: ((uris: List<Uri>) -> Unit)? = null,
    onBack: () -> Unit,
    onOpenInTextEditor: (ExplorerNode) -> Unit = {},
    onOpenInHexViewer: (ExplorerNode) -> Unit = {},
    onOpenInSqliteViewer: (ExplorerNode) -> Unit = {},
    onOpenInPdfViewer: (ExplorerNode) -> Unit = {},
    onOpenInComicReader: (ExplorerNode) -> Unit = {},
    onOpenInEpubReader: (ExplorerNode) -> Unit = {},
    onImagesToPdf: (List<Uri>) -> Unit = {},
    onArchiveToPaperless: ((File, String, String) -> Unit)? = null,
    onOpenJobQueue: (() -> Unit)? = null,
    onOpenTransfersQueue: (() -> Unit)? = null,
    onOpenPreferences: (() -> Unit)? = null,
    onOpenHostDeviceFiles: (() -> Unit)? = null,
    onOpenCloudAccounts: (() -> Unit)? = null,
    onOpenNextcloudNotes: (() -> Unit)? = null,
    onOpenCryptomatorVaults: ((mountId: String?, path: String?) -> Unit)? = null,
    onLockCryptomatorMount: ((mountId: String) -> Unit)? = null,
    onOpenStorageTreemap: ((mountId: String?, path: String?) -> Unit)? = null,
    onOpenExplorerBatchRename: ((mountId: String, parentPath: String, selectedPaths: List<String>) -> Unit)? = null,
    onCompareTwoFiles: ((rightNode: ExplorerNode, leftNode: ExplorerNode) -> Unit)? = null,
    guidedAddServerController: GuidedAddServerController? = null,
    mountRegistry: MountRegistry? = null,
    apkInstallerCoordinator: ApkPackageInstallerCoordinator? = null,
    apkIconFetcher: ApkArchiveIconFetcher? = null,
    activeJobsBadgeCount: Int = 0,
    mirroredThumbDbStore: com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore? = null,
    recursiveThumbnailJobManager: RecursiveThumbnailJobManager? = null,
    thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner? = null,
    onOpenEditsConversionsQueue: (() -> Unit)? = null,
    lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val nextcloudShareState by viewModel.nextcloudShareSheetState.collectAsStateWithLifecycle()
    val nextcloudTrashState by viewModel.nextcloudTrashSheetState.collectAsStateWithLifecycle()
    val nextcloudVersionsState by viewModel.nextcloudVersionsSheetState.collectAsStateWithLifecycle()
    val thumbnailProgressByTab by viewModel.thumbnailProgressHub.states.collectAsStateWithLifecycle()
    val apkSheetState by (apkInstallerCoordinator?.sheetState ?: remember { MutableStateFlow(null) }).collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current
    val navChrome = LocalAppNavigationChrome.current
    val transfersShortcut = LocalTransfersQueueShortcut.current
    val quickActionsHolder = LocalExplorerQuickActionsHolder.current

    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showNewFabSheet by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showCreateFileDialog by remember { mutableStateOf(false) }
    var showRootRwConfirmDialog by remember { mutableStateOf(false) }
    var guidedServerDialogInitial by remember { mutableStateOf<RemoteServiceId?>(null) }
    var showGuidedAddServerDialog by remember { mutableStateOf(false) }
    var editingVirtualEntry by remember { mutableStateOf<VirtualServerAccountEntry?>(null) }
    var renameTargetNode by remember { mutableStateOf<ExplorerNode?>(null) }
    var deleteConfirmNodes by remember { mutableStateOf<List<ExplorerNode>?>(null) }
    var actionSheetNode by remember { mutableStateOf<ExplorerNode?>(null) }
    var activeLocationQuota by remember { mutableStateOf<ExplorerStorageQuota?>(null) }
    var inspectThumbsDbFile by remember { mutableStateOf<File?>(null) }
    var showThumbsDbManager by remember { mutableStateOf(false) }
    var recursiveThumbRoots by remember { mutableStateOf<List<ExplorerNode>?>(null) }
    var moveOrCopyPickerState by remember { mutableStateOf<Pair<List<ExplorerNode>, AlbumTransferAction>?>(null) }
    var includeGalleryDraft by remember { mutableStateOf<IncludeNetworkFolderDraft?>(null) }
    val includedLanFolders by (lanGalleryRepository?.observeIncludedFolders() ?: remember { MutableStateFlow(emptyList()) })
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val includedLanMountPaths = remember(includedLanFolders) {
        includedLanFolders.mapTo(HashSet()) {
            "${it.mountId}|${com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(it.remotePath)}"
        }
    }
    fun openIncludeInGalleryDraft(mount: com.danielsapps.suite1337.core.explorer.fs.ExplorerMount, remotePath: String, fallbackName: String) {
        if (lanGalleryRepository == null) return
        val normPath = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(remotePath)
        val existing = includedLanFolders.firstOrNull {
            it.mountId == mount.mountId &&
                com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(it.remotePath) == normPath
        }
        val entry = viewModel.resolveVirtualServerEntryForMount(mount.mountId)
        includeGalleryDraft = buildIncludeNetworkFolderDraft(
            mount, remotePath, fallbackName, existing, entry?.displayName?.ifBlank { entry.hostLabel }
        )
    }
    val recursiveViews by (recursiveThumbnailJobManager?.activeViews ?: remember { MutableStateFlow(emptyList()) })
        .collectAsStateWithLifecycle()

    val safTreePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.mountSafTree(uri)
    }
    val allFilesAccessLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onHostResumed()
    }

    fun launchSafTreePicker() { markTransientSystemLaunch(); safTreePickerLauncher.launch(null) }
    fun launchAllFilesAccessSettings() {
        markTransientSystemLaunch()
        runCatching { allFilesAccessLauncher.launch(LocalDirectFileSystem.createAllFilesAccessIntent(context.packageName)) }
            .onFailure { runCatching { allFilesAccessLauncher.launch(LocalDirectFileSystem.createFallbackAllFilesAccessIntent()) } }
    }
    fun handleHiddenToggle() {
        if (state.effectiveShowHidden) viewModel.setShowHiddenFiles(false)
        else if (state.settings.requirePrivacyAuth) {
            onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) { viewModel.setShowHiddenFiles(true) }
        } else viewModel.setShowHiddenFiles(true)
    }
    fun copyText(label: String, text: String, noticeRes: Int) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        viewModel.showStatusMessage(UiText.StringResource(noticeRes))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onHostResumed()
                Lifecycle.Event.ON_STOP -> viewModel.onExplorerStopped()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onExplorerStopped()
        }
    }

    DisposableEffect(quickActionsHolder) {
        quickActionsHolder?.set(
            ExplorerDrawerQuickActions(
                onHome = { viewModel.resetToHomeTabs() },
                onBookmarksAndStorage = { showBookmarksSheet = true },
                onSearch = { state.activeTab?.let { viewModel.toggleSearch(it.tabId) } },
                onNew = { showNewFabSheet = true },
                onPreferences = { onOpenPreferences?.invoke() }
            )
        )
        onDispose { quickActionsHolder?.set(null) }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    LaunchedEffect(apkInstallerCoordinator) {
        apkInstallerCoordinator?.installEvents?.collect { ev ->
            when (ev) {
                is ApkInstallEvent.Success ->
                    viewModel.showStatusMessage(UiText.StringResource(R.string.apk_install_success))
                is ApkInstallEvent.Failure ->
                    viewModel.showStatusMessage(ev.message)
                // The installer sheet itself shows "Verifying & launching..." / the confirmation phase.
                ApkInstallEvent.PendingUserAction -> Unit
            }
        }
    }

    val activeTab = state.activeTab
    LaunchedEffect(apkInstallerCoordinator, activeTab?.mountId, activeTab?.currentPath) {
        apkInstallerCoordinator?.activeExplorerUri = activeTab?.let { "${it.mountId}::${it.currentPath}" }
    }
    val lanPermissionGate = rememberLocalNetworkPermissionGate {
        state.activeTab?.let { viewModel.retryTabLoad(it.tabId) }
    }
    fun runGatedIfLanMount(mountId: String?, block: () -> Unit) {
        if (viewModel.mountRequiresLocalNetwork(mountId)) lanPermissionGate.runOrRequest(block) else block()
    }
    LaunchedEffect(activeTab?.tabId, activeTab?.mountId) {
        if (activeTab != null &&
            viewModel.mountRequiresLocalNetwork(activeTab.mountId) &&
            !LocalNetworkPermissionCoordinator.isGranted(context)
        ) {
            lanPermissionGate.runOrRequest { viewModel.retryTabLoad(activeTab.tabId) }
        }
    }
    val activeMount = activeTab?.let { t -> state.mounts.firstOrNull { it.mountId == t.mountId } }
    val recursiveThumbsAvailable = recursiveThumbnailJobManager != null && mirroredThumbDbStore != null
    fun startRecursiveThumbnails(roots: List<ExplorerNode>, options: RecursiveThumbOptions) {
        val manager = recursiveThumbnailJobManager ?: return
        val first = roots.firstOrNull() ?: return
        val specs = roots.mapNotNull { root ->
            val serverLabel = viewModel.resolveVirtualServerEntryForMount(root.mountId)
                ?.let { it.displayName.ifBlank { it.hostLabel } }.orEmpty()
            buildRecursiveThumbJobSpec(listOf(root), options, state.mounts, serverLabel, resources)
        }
        if (specs.isEmpty()) return
        runGatedIfLanMount(first.mountId) {
            val results = viewModel.enqueueRecursiveThumbnailsSelection(manager, specs)
            val paired = specs.zip(results)
            recursiveThumbRoots = null
            coroutineScope.launch {
                val showQueueAction = onOpenEditsConversionsQueue != null && state.settings.isFeatureVisible(AppFeature.TRANSFERS_QUEUE)
                val message = formatRecursiveThumbEnqueueSnackbar(
                    results = paired.map { it.second },
                    specLabels = paired.map { it.first.rootLabel },
                    resources = resources
                )
                val result = snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = if (showQueueAction) resources.getString(R.string.thumb_queue_action_view_queue) else null
                )
                if (result == SnackbarResult.ActionPerformed) onOpenEditsConversionsQueue?.invoke()
            }
        }
    }
    val currentFolderRoot = currentFolderRecursiveRoot(activeTab, activeMount)
    val shareKey = remember(activeTab?.mountId, activeTab?.currentPath, activeMount?.providerType) {
        if (activeTab == null || activeMount == null) ""
        else if (activeMount.providerType == ExplorerProviderType.SMB) {
            activeTab.currentPath.trim('/').substringBefore('/', "")
        } else "root"
    }
    LaunchedEffect(activeTab?.mountId, shareKey, activeMount?.providerType) {
        activeLocationQuota = activeTab?.mountId?.let { state.quotas[it] }
        if (activeTab != null && mountRegistry != null && !VirtualProtocolRoots.isVirtualMountId(activeTab.mountId)) {
            val resolved = mountRegistry.queryCachedQuotaForLocation(activeTab.mountId, activeTab.currentPath)
            if (resolved != null) activeLocationQuota = resolved
        }
    }

    fun editRemoteServerForTab(tab: ExplorerTabState) {
        val entry = viewModel.resolveVirtualServerEntryForMount(tab.mountId)
        if (entry != null) {
            if (entry.serviceId.isOAuthConsumerCloud) onOpenCloudAccounts?.invoke()
            else {
                editingVirtualEntry = entry
                guidedServerDialogInitial = entry.serviceId
                showGuidedAddServerDialog = true
            }
        } else {
            editingVirtualEntry = null
            guidedServerDialogInitial = VirtualProtocolRoots.defaultServiceForVirtualMountId(tab.mountId)
                ?: RemoteStorageCoordinator.serviceIdForMountId(tab.mountId)
            showGuidedAddServerDialog = true
        }
    }

    fun openExternalIntent(node: ExplorerNode) {
        viewModel.stageNodesForHandoff(listOf(node)) { uris ->
            val targetUri = uris.firstOrNull() ?: return@stageNodesForHandoff
            runCatching {
                val grantable = if (targetUri.scheme == "content") targetUri else fileTransferManager.resolveGrantableUri(targetUri, node.name)
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(grantable, node.mimeType.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(intent, resources.getString(R.string.explorer_scr_open_chooser, node.name)))
            }.onFailure { viewModel.showStatusMessage(UiText.StringResource(R.string.explorer_scr_no_external_app, node.name)) }
        }
    }

    fun handlePrimaryNodeTap(tab: ExplorerTabState, node: ExplorerNode) {
        if (state.isSelectionMode) { viewModel.toggleSelect(node); return }
        if (node.isDirectory) { viewModel.navigateTo(tab.tabId, node.mountId, node.path, true); return }
        if ((node.name.equals("vault.cryptomator", true) || node.name.equals("masterkey.cryptomator", true)) && onOpenCryptomatorVaults != null) {
            onOpenCryptomatorVaults(tab.mountId, tab.currentPath); return
        }
        if (node.isAndroidInstallablePackage) {
            if (apkInstallerCoordinator != null) apkInstallerCoordinator.openForExplorerNode(node)
            else viewModel.inspectApk(node)
            return
        }
        if ((com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore.isThumbsDbFileName(node.name) ||
                com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore.isHashListFileName(node.name)) &&
            node.providerType == ExplorerProviderType.LOCAL_DIRECT &&
            mirroredThumbDbStore != null
        ) {
            val clickedFile = File(node.path)
            inspectThumbsDbFile = if (com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore.isHashListFileName(node.name)) {
                File(clickedFile.parentFile ?: clickedFile, com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore.DB_FILE_NAME)
            } else clickedFile
            return
        }
        when {
            node.isAudioLike && state.settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) -> {
                viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
                if (node.providerType != ExplorerProviderType.LOCAL_DIRECT && !node.uriString.startsWith("http", true)) {
                    viewModel.stageNodesForHandoff(listOf(node)) { it.firstOrNull()?.let(onOpenInMediaPlayer) }
                } else onOpenInMediaPlayer(
                    com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.toSafeMediaUri(node)
                )
            }
            com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.isVisualMedia(node) -> {
                viewModel.recordViewerOpenFromTab(tab.tabId, node.name)
                val c = state.tabContents[tab.tabId]
                val hasNomedia = c?.hasNomediaSentinel == true || node.isHidden
                val session = com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.createSession(
                    sourceTabId = tab.tabId,
                    mountId = tab.mountId,
                    folderPath = tab.currentPath,
                    folderNodes = c?.nodes.orEmpty().ifEmpty { listOf(node) },
                    tappedNode = node,
                    hasNomediaSentinel = hasNomedia
                )
                if (session != null) {
                    onOpenInGalleryViewer(tab.currentPath, hasNomedia, session.sessionId, session.initialItemId)
                } else {
                    onOpenInGalleryViewer(tab.currentPath, hasNomedia, node.uriString, node.name)
                }
            }
            node.isPdf && state.settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInPdfViewer(node) }
            node.isComicArchive && state.settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInComicReader(node) }
            node.isEpub && state.settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInEpubReader(node) }
            node.isArchive && state.settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS) -> viewModel.openArchiveInline(tab.tabId, node)
            node.isSqliteDatabase && state.settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInSqliteViewer(node) }
            (node.isTextOrCode || node.mimeType.startsWith("text/")) && state.settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR) -> { viewModel.recordViewerOpenFromTab(tab.tabId, node.name); onOpenInTextEditor(node) }
            else -> actionSheetNode = node
        }
    }

    val canPopInsideExplorer = state.isSelectionMode || activeTab?.isSearchOpen == true || (activeTab != null && viewModel.canNavigateUp(activeTab.tabId))
    BackHandler(enabled = canPopInsideExplorer) {
        when {
            state.isSelectionMode -> viewModel.clearSelection()
            activeTab?.isSearchOpen == true -> viewModel.toggleSearch(activeTab.tabId)
            activeTab != null && viewModel.navigateUp(activeTab.tabId) -> Unit
            else -> onBack()
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val isWideWidth = maxWidth >= if (fontScale >= 1.35f) 760.dp else 600.dp
        val isDualPane = state.dualPaneOverride ?: false
        LaunchedEffect(isDualPane) { if (isDualPane) viewModel.ensureDualPaneTabsReady(true) }

        val activeRemoteEntry = remember(activeTab?.mountId) { activeTab?.let { viewModel.resolveVirtualServerEntryForMount(it.mountId) } }
        val activeRemoteHostOrDisplay = activeRemoteEntry?.displayName ?: activeRemoteEntry?.hostLabel ?: activeMount?.displayName
        val conversionLauncher = LocalFormatConversionLauncher.current
        val selectedConversionRefs = remember(state.selectedNodes) {
            state.selectedNodes.values.map { FormatConversionRegistry.fromExplorerNode(it) }
        }
        val canConvertSelection = conversionLauncher != null && FormatConversionRegistry.canConvert(selectedConversionRefs, state.settings)
        val combinedTransfersBadge = (transfersShortcut?.summary?.incompleteCount ?: 0) + activeJobsBadgeCount
        val chromeBg = rootExplorerChromeBackground()

        Scaffold(
            containerColor = chromeBg,
            snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
            bottomBar = {
                state.clipboard?.let { clip ->
                    ExplorerCrossTabPasteBar(
                        clipboard = clip,
                        onPasteHere = viewModel::pasteClipboardIntoActiveTab,
                        onCancel = viewModel::clearClipboard,
                        modifier = Modifier.navigationBarsPadding()
                    )
                }
            },
            floatingActionButton = {
                if (!state.isSelectionMode) {
                    ExplorerNewFabAndSheet(
                        activeMountId = activeTab?.mountId,
                        isActiveReadOnly = activeMount?.isReadOnly == true,
                        settings = state.settings,
                        hasNextcloudMount = state.mounts.any { it.providerType == ExplorerProviderType.NEXTCLOUD },
                        onNewServerAccount = {
                            editingVirtualEntry = null
                            guidedServerDialogInitial = VirtualProtocolRoots.defaultServiceForVirtualMountId(activeTab?.mountId)
                            showGuidedAddServerDialog = true
                        },
                        onNewFolder = { showCreateFolderDialog = true },
                        onNewFile = { showCreateFileDialog = true },
                        onNewArchive = { activeTab?.let { viewModel.openCreateArchiveDialog(state.selectedNodes.values.toList(), it.tabId) } },
                        onOpenLocalTab = { viewModel.openNewTab(mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID) },
                        onOpenExternalSafTab = ::launchSafTreePicker,
                        onOpenShizukuTab = { viewModel.openNewTab(mountId = MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID) },
                        onOpenRootTab = { viewModel.openNewTab(mountId = MountRegistry.ROOT_FS_MOUNT_ID) },
                        onOpenSmbTab = { lanPermissionGate.runOrRequest { viewModel.openNewTab(VirtualProtocolRoots.VIRTUAL_SMB, "/") } },
                        onOpenSftpWebDavTab = { lanPermissionGate.runOrRequest { viewModel.openNewTab(VirtualProtocolRoots.VIRTUAL_SFTP, "/") } },
                        onOpenNextcloudTab = {
                            val nc = state.mounts.firstOrNull { it.providerType == ExplorerProviderType.NEXTCLOUD }
                            if (nc != null) runGatedIfLanMount(nc.mountId) { viewModel.openNewTab(nc.mountId, "/") }
                            else lanPermissionGate.runOrRequest { viewModel.openNewTab(VirtualProtocolRoots.VIRTUAL_WEBDAV, "/") }
                        },
                        onOpenCloudS3Tab = { viewModel.openNewTab(VirtualProtocolRoots.VIRTUAL_CLOUD, "/") },
                        onOpenCryptomatorTab = { onOpenCryptomatorVaults?.invoke(activeTab?.mountId, activeTab?.currentPath) },
                        externalShowSheet = showNewFabSheet,
                        onExternalShowSheetChange = { showNewFabSheet = it },
                        modifier = if (state.clipboard == null) Modifier.navigationBarsPadding() else Modifier
                    )
                }
            },
            topBar = {
                RootExplorerTopBar(
                    state = state,
                    activeTab = activeTab,
                    activeMount = activeMount,
                    activeRemoteHostOrDisplay = activeRemoteHostOrDisplay,
                    activeTransfersBadgeCount = combinedTransfersBadge,
                    isDualPane = isDualPane,
                    onOpenDrawer = { navChrome?.openDrawer?.invoke() ?: onBack() },
                    onNavigateToAncestor = { path -> activeTab?.let { viewModel.navigateTo(it.tabId, it.mountId, path, true) } },
                    onCopyFullPath = { p -> copyText(resources.getString(R.string.explorer_scr_clip_path_label), p, R.string.explorer_scr_copied_path) },
                    onGoHome = { viewModel.resetToHomeTabs() },
                    onOpenBookmarksAndStorage = { showBookmarksSheet = true },
                    onToggleSearch = { activeTab?.let { viewModel.toggleSearch(it.tabId) } },
                    onSetSortField = viewModel::setSortField,
                    onToggleFoldersFirst = viewModel::toggleFoldersFirst,
                    onSetViewMode = { mode -> if (activeTab != null) viewModel.setTabViewMode(activeTab.tabId, mode) else viewModel.setViewMode(mode) },
                    onToggleHidden = ::handleHiddenToggle,
                    onRefresh = { viewModel.refreshActiveTab(forceNetwork = true) },
                    onOpenTransfersAndConversions = {
                        when {
                            onOpenTransfersQueue != null -> onOpenTransfersQueue()
                            transfersShortcut != null -> transfersShortcut.onOpenTransfersQueue()
                            onOpenJobQueue != null -> onOpenJobQueue()
                        }
                    },
                    onOpenPreferences = { onOpenPreferences?.invoke() },
                    onToggleDualPane = { viewModel.toggleDualPaneOverride(isWideWidth) },
                    onOpenCryptomatorVaults = onOpenCryptomatorVaults?.let { cb -> { cb(activeTab?.mountId, activeTab?.currentPath) } },
                    onOpenStorageTreemap = onOpenStorageTreemap?.let { cb -> { cb(activeTab?.mountId, activeTab?.currentPath) } },
                    onOpenHostLan = if (onOpenHostDeviceFiles != null && state.settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) onOpenHostDeviceFiles else null,
                    onCycleRemoteThumbMode = {
                        viewModel.setExplorerShowThumbnails(!state.settings.explorerShowThumbnails)
                    },
                    onOpenThumbnailDatabases = if (mirroredThumbDbStore != null) {
                        { showThumbsDbManager = true }
                    } else null,
                    onGenerateRecursiveThumbnailsCurrentFolder = if (recursiveThumbsAvailable && currentFolderRoot != null) {
                        { recursiveThumbRoots = listOf(currentFolderRoot) }
                    } else null,
                    canIncludeCurrentFolderInGallery = lanGalleryRepository != null &&
                        activeTab != null &&
                        com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner.isEligibleNetworkMount(activeMount),
                    isCurrentFolderInGallery = activeTab != null &&
                        "${activeTab.mountId}|${com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(activeTab.currentPath)}" in includedLanMountPaths,
                    onIncludeCurrentFolderInGallery = if (lanGalleryRepository != null && activeTab != null && activeMount != null) {
                        {
                            val leaf = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(activeTab.currentPath)
                                .trimEnd('/').substringAfterLast('/').ifBlank { activeMount.displayName }
                            openIncludeInGalleryDraft(activeMount, activeTab.currentPath, leaf)
                        }
                    } else null,
                    onGenerateRecursiveThumbnailsSelection = if (recursiveThumbsAvailable) {
                        { dirs ->
                            recursiveThumbRoots = dirs.filter { it.supportsRecursiveThumbnails() && !VirtualProtocolRoots.isVirtualMountId(it.mountId) }
                                .takeIf { it.isNotEmpty() }
                        }
                    } else null,
                    onClearSelection = viewModel::clearSelection,
                    onSelectAll = { activeTab?.let { viewModel.selectAllInTab(it.tabId) } },
                    onCopySelection = viewModel::copySelectionToClipboard,
                    onCutSelection = viewModel::cutSelectionToClipboard,
                    onMoveToSelection = { state.selectedNodes.values.toList().takeIf { it.isNotEmpty() }?.let { moveOrCopyPickerState = it to AlbumTransferAction.MOVE } },
                    onCopyToSelection = { state.selectedNodes.values.toList().takeIf { it.isNotEmpty() }?.let { moveOrCopyPickerState = it to AlbumTransferAction.COPY } },
                    onDeleteSelection = { deleteConfirmNodes = state.selectedNodes.values.toList() },
                    onInstallSelectedApk = apkInstallerCoordinator?.let { coord -> { node -> viewModel.clearSelection(); coord.openForExplorerNode(node) } },
                    onArchiveSelection = {
                        if (activeMount?.providerType == ExplorerProviderType.ARCHIVE && activeTab != null) {
                            viewModel.openExtractActiveArchiveDialog(activeTab.mountId, state.selectedNodes.values.toList())
                        } else viewModel.openCreateArchiveDialog(state.selectedNodes.values.toList(), activeTab?.tabId)
                    },
                    onConvertSelection = if (canConvertSelection) { { val refs = selectedConversionRefs; viewModel.clearSelection(); conversionLauncher?.invoke(refs) } } else null,
                    onRenameOrBatchRenameSelection = {
                        val list = state.selectedNodes.values.toList()
                        if (list.size == 1) renameTargetNode = list.first()
                        else if (onOpenExplorerBatchRename != null && activeTab != null && list.isNotEmpty()) {
                            viewModel.clearSelection(); onOpenExplorerBatchRename(activeTab.mountId, activeTab.currentPath, list.map { it.path })
                        } else viewModel.openBatchRenameSheet(list)
                    },
                    onPermissionsSelection = { node -> viewModel.clearSelection(); viewModel.openPosixPermissionsDialog(node) },
                    onPropertiesSelection = { node -> viewModel.clearSelection(); viewModel.openPropertiesSheet(node) },
                    onShareSelection = { nodes ->
                        viewModel.clearSelection()
                        viewModel.stageNodesForHandoff(nodes) { uris -> if (uris.isNotEmpty()) onSmartShare(uris) }
                    },
                    onCompareTwoFiles = onCompareTwoFiles?.let { cb -> { r, l -> viewModel.clearSelection(); cb(r, l) } },
                    onMoreActionsForSingle = { node -> actionSheetNode = node },
                    onOpenInNewTabSingle = { node -> viewModel.openFolderInNewTab(node, state.focusedPane) }
                )
            }
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                RootExplorerUppercaseTabBar(
                    tabs = state.tabs,
                    activeTabIndex = state.activeTabIndex,
                    onSelectTab = { idx ->
                        viewModel.selectTab(idx, state.focusedPane)
                        val targetTab = state.tabs.getOrNull(idx)
                        if (targetTab != null &&
                            viewModel.mountRequiresLocalNetwork(targetTab.mountId) &&
                            !LocalNetworkPermissionCoordinator.isGranted(context)
                        ) {
                            lanPermissionGate.runOrRequest { viewModel.retryTabLoad(targetTab.tabId) }
                        }
                    },
                    onRenameTab = viewModel::renameTab,
                    onSetAsHome = viewModel::saveCurrentTabsAsHome,
                    onDuplicateTab = viewModel::duplicateTab,
                    onMoveTabLeft = viewModel::moveTabLeft,
                    onMoveTabRight = viewModel::moveTabRight,
                    onCloseTab = viewModel::closeTab,
                    onCloseOtherTabs = viewModel::closeOtherTabs
                )

                RootExplorerStorageStatusStrip(
                    mount = activeMount,
                    quota = activeLocationQuota ?: activeTab?.mountId?.let { state.quotas[it] },
                    isRootWritable = state.isRootCurrentPathWritable,
                    onToggleRootRemount = if (activeMount?.providerType == ExplorerProviderType.ROOT) {
                        { if (state.isRootCurrentPathWritable) viewModel.remountActiveRootTab(false) else showRootRwConfirmDialog = true }
                    } else null
                )

                state.activeTransfer?.let { ExplorerTransferProgressStrip(it, viewModel::cancelActiveTransfer) }
                state.lastTransferError?.let { ExplorerTransferErrorStrip(it, viewModel::dismissLastTransferError) }

                if (state.tabs.isNotEmpty()) {
                    val hasShizukuMount = state.mounts.any { it.mountId == MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID && it.isGrantValid }
                    val hasRootMount = state.mounts.any { it.mountId == MountRegistry.ROOT_FS_MOUNT_ID && it.isGrantValid }
                    val renderPane: @Composable (ExplorerPane, ExplorerTabState, Boolean, Boolean, Modifier, (Int) -> Unit) -> Unit =
                        { pane, tab, dual, focused, mod, onSelectTab ->
                            ExplorerPaneContent(
                                pane = pane,
                                isDualPane = dual,
                                isFocused = focused,
                                tab = tab,
                                allTabs = state.tabs,
                                content = state.tabContents[tab.tabId] ?: ExplorerTabContentState(),
                                mount = state.mounts.firstOrNull { it.mountId == tab.mountId },
                                viewMode = tab.viewModeOverride ?: state.viewMode,
                                mediaGridColumns = state.settings.mediaGridColumns,
                                thumbnailFitMode = state.settings.thumbnailFitMode,
                                onPinchGridColumns = viewModel::setMediaGridColumns,
                                initialScrollPosition = state.tabScrollPositions[tab.tabId] ?: (0 to 0),
                                onScrollPositionChanged = { idx, off -> viewModel.updateTabScrollPosition(tab.tabId, idx, off) },
                                onFolderScrollChanged = { fKey, idx, off, anchor -> viewModel.recordFolderScroll(tab.tabId, fKey, idx, off, anchor) },
                                onRecordViewportSnapshot = { fKey, idx, off, anchor, visNames, hasParent ->
                                    viewModel.recordTabViewportSnapshot(tab.tabId, fKey, idx, off, anchor, visNames, hasParent)
                                },
                                isTransitionConsumed = { txId -> viewModel.isScrollTransitionConsumed(tab.tabId, txId) },
                                onConsumeTransition = { txId -> viewModel.markScrollTransitionConsumed(tab.tabId, txId) },
                                onConsumeViewerReturn = { entries, hasParent -> viewModel.consumeViewerReturnForTab(tab.tabId, entries, hasParent) },
                                scrollCommand = state.tabScrollCommands[tab.tabId],
                                backScrollBehavior = state.settings.explorerBackScrollBehavior,
                                sortField = state.sortConfig.field,
                                thumbReadyRegistry = viewModel.thumbReadyRegistry,
                                remoteThumbMode = state.remoteThumbMode,
                                onVisibleRangeChanged = { viewModel.updateVisibleViewportRange(tab.tabId, it) },
                                onVisibleViewportChanged = { viewModel.updateVisibleViewport(tab.tabId, it) },
                                onEnterManualSmbShare = { viewModel.enterManualSmbShare(tab.tabId, it) },
                                onOpenVirtualServer = { e ->
                                    if (e.serviceId.isOAuthConsumerCloud && !e.config.hasSavedCredentials) onOpenCloudAccounts?.invoke()
                                    else if (LocalNetworkPermissionCoordinator.configUsesLocalLan(e.config)) {
                                        lanPermissionGate.runOrRequest { viewModel.navigateTo(tab.tabId, e.mountId, "/", true) }
                                    } else viewModel.navigateTo(tab.tabId, e.mountId, "/", true)
                                },
                                onEditVirtualServer = { e -> editingVirtualEntry = e; guidedServerDialogInitial = e.serviceId; showGuidedAddServerDialog = true },
                                onTestVirtualServer = { e ->
                                    if (LocalNetworkPermissionCoordinator.configUsesLocalLan(e.config)) {
                                        lanPermissionGate.runOrRequest { viewModel.testVirtualServerAccount(e) }
                                    } else viewModel.testVirtualServerAccount(e)
                                },
                                onRemoveVirtualServer = viewModel::removeVirtualServerAccount,
                                onAddVirtualServer = {
                                    editingVirtualEntry = null
                                    guidedServerDialogInitial = VirtualProtocolRoots.defaultServiceForVirtualMountId(tab.mountId)
                                    showGuidedAddServerDialog = true
                                },
                                selectedKeys = state.selectedNodes.keys,
                                selectionCount = state.selectedNodes.size,
                                imageLoader = imageLoader,
                                apkIconFetcher = apkIconFetcher,
                                apkStagingDir = apkInstallerCoordinator?.stagingDir,
                                onFocusPane = { viewModel.setFocusedPane(pane) },
                                onSelectPaneTab = onSelectTab,
                                onNavigateUp = { viewModel.navigateUp(tab.tabId) },
                                onSearchQueryChange = { viewModel.setSearchQuery(tab.tabId, it) },
                                onCloseSearch = { viewModel.toggleSearch(tab.tabId) },
                                onNodeClick = { handlePrimaryNodeTap(tab, it) },
                                onNodeLongClick = { node ->
                                    if (!state.isSelectionMode && node.isDirectory) actionSheetNode = node
                                    else viewModel.toggleSelect(node)
                                },
                                onNodeSecondaryClick = { node -> actionSheetNode = node },
                                onMountSafClick = ::launchSafTreePicker,
                                onRetryClick = { runGatedIfLanMount(tab.mountId) { viewModel.retryTabLoad(tab.tabId) } },
                                onPullToRefresh = { runGatedIfLanMount(tab.mountId) { viewModel.refreshTab(tab.tabId, forceNetwork = true) } },
                                onAllowLocalNetworkClick = { lanPermissionGate.runOrRequest { viewModel.retryTabLoad(tab.tabId) } },
                                onEditServerClick = { editRemoteServerForTab(tab) },
                                onCopyTechnicalDetails = { copyText(resources.getString(R.string.explorer_pane_clip_error_label), it, R.string.explorer_pane_copied_technical_details) },
                                onEnableAllFilesAccessClick = ::launchAllFilesAccessSettings,
                                onCopyToOppositePane = { if (dual) viewModel.transferToOppositePane(pane, false) },
                                onMoveToOppositePane = { if (dual) viewModel.transferToOppositePane(pane, true) },
                                onCreateFolderClick = { viewModel.setFocusedPane(pane); showCreateFolderDialog = true },
                                onExtractArchive = if (state.settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                                    { viewModel.openExtractActiveArchiveDialog(tab.mountId, state.selectedNodes.values.filter { it.mountId == tab.mountId }) }
                                } else null,
                                onCloseArchive = { viewModel.closeArchiveMount(tab.mountId) },
                                hasShizukuMount = hasShizukuMount,
                                hasRootMount = hasRootMount,
                                onOpenViaShizuku = { viewModel.openRestrictedPathViaPrivilegedMount(tab.tabId, MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID, tab.currentPath) },
                                onOpenViaRoot = { viewModel.openRestrictedPathViaPrivilegedMount(tab.tabId, MountRegistry.ROOT_FS_MOUNT_ID, tab.currentPath) },
                                serverLabelOrHost = remember(tab.mountId) { viewModel.resolveVirtualServerEntryForMount(tab.mountId)?.let { it.displayName.ifBlank { it.hostLabel } }.orEmpty() },
                                showThumbnails = state.settings.explorerShowThumbnails,
                                thumbnailProgress = recursiveAwareThumbnailProgress(
                                    single = thumbnailProgressByTab[tab.tabId],
                                    recursive = recursiveViews.firstOrNull { it.covers(tab.mountId, tab.currentPath) }
                                ),
                                onStopThumbnailProgress = {
                                    val job = recursiveViews.firstOrNull { it.covers(tab.mountId, tab.currentPath) }
                                    if (job != null && thumbnailProgressByTab[tab.tabId]?.isVisible != true) {
                                        recursiveThumbnailJobManager?.cancel(job.jobId)
                                    } else viewModel.stopThumbnailGeneration(tab.tabId)
                                },
                                modifier = mod
                            )
                        }

                    if (isDualPane) {
                        val leftTab = state.tabs[state.leftTabIndex.coerceIn(0, state.tabs.lastIndex)]
                        val rightTab = state.tabs[state.rightTabIndex.coerceIn(0, state.tabs.lastIndex)]
                        Row(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 2.dp)) {
                            renderPane(ExplorerPane.LEFT, leftTab, true, state.focusedPane == ExplorerPane.LEFT, Modifier.weight(1f).fillMaxHeight()) { viewModel.selectTab(it, ExplorerPane.LEFT) }
                            renderPane(ExplorerPane.RIGHT, rightTab, true, state.focusedPane == ExplorerPane.RIGHT, Modifier.weight(1f).fillMaxHeight()) { viewModel.selectTab(it, ExplorerPane.RIGHT) }
                        }
                    } else {
                        ExplorerTabsHorizontalPager(
                            tabs = state.tabs,
                            activeTabIndex = state.leftTabIndex,
                            onSelectTab = { viewModel.selectTab(it, ExplorerPane.LEFT) },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        ) { tab, onSelect ->
                            renderPane(ExplorerPane.LEFT, tab, false, true, Modifier.fillMaxSize(), onSelect)
                        }
                    }
                }
            }
        }

        if (showBookmarksSheet) {
            ExplorerBookmarksAndStorageSheet(
                mounts = state.mounts,
                quotas = state.quotas,
                bookmarks = state.bookmarks,
                activeMountId = activeTab?.mountId,
                activePath = activeTab?.currentPath,
                isCurrentBookmarked = activeTab != null && viewModel.isBookmarked(activeTab.mountId, activeTab.currentPath),
                onToggleCurrentBookmark = { activeTab?.let { viewModel.toggleBookmark(it.mountId, it.currentPath, it.effectiveTitle) } },
                onSelectMount = { m -> if (!m.isGrantValid) launchSafTreePicker() else runGatedIfLanMount(m.mountId) { activeTab?.let { viewModel.navigateTo(it.tabId, m.mountId, m.rootPath, true) } } },
                onUnmountSaf = viewModel::unmountSafTree,
                onCloseArchive = viewModel::closeArchiveMount,
                onLockCryptomator = { onLockCryptomatorMount?.invoke(it) },
                onAddSdUsb = ::launchSafTreePicker,
                onSelectBookmark = { bm -> runGatedIfLanMount(bm.mountId) { activeTab?.let { viewModel.navigateTo(it.tabId, bm.mountId, bm.path, true) } } },
                onOpenVirtualRoot = { vId -> runGatedIfLanMount(vId) { activeTab?.let { viewModel.navigateTo(it.tabId, vId, "/", true) } } },
                onAddServerAccount = { editingVirtualEntry = null; guidedServerDialogInitial = null; showGuidedAddServerDialog = true },
                onDismiss = { showBookmarksSheet = false },
                onOpenBookmarkInNewTab = { bm -> runGatedIfLanMount(bm.mountId) { viewModel.openNewTab(bm.mountId, bm.path, state.focusedPane) } },
                onOpenMountInNewTab = { m -> runGatedIfLanMount(m.mountId) { viewModel.openNewTab(m.mountId, m.rootPath, state.focusedPane) } }
            )
        }

        ExplorerModalOverlaysHost(
            state = state, viewModel = viewModel, context = context, resources = resources,
            coroutineScope = coroutineScope, isDualPane = isDualPane,
            showRootRwConfirmDialog = showRootRwConfirmDialog, onDismissRootRwConfirm = { showRootRwConfirmDialog = false },
            showGuidedAddServerDialog = showGuidedAddServerDialog, editingVirtualEntry = editingVirtualEntry,
            guidedServerDialogInitial = guidedServerDialogInitial, guidedAddServerController = guidedAddServerController,
            onDismissGuidedServer = { showGuidedAddServerDialog = false; editingVirtualEntry = null },
            onOpenCloudAccounts = onOpenCloudAccounts,
            renameTargetNode = renameTargetNode, onDismissRename = { renameTargetNode = null },
            deleteConfirmNodes = deleteConfirmNodes, onDismissDelete = { deleteConfirmNodes = null },
            showCreateFolderDialog = showCreateFolderDialog, onDismissCreateFolder = { showCreateFolderDialog = false },
            showCreateFileDialog = showCreateFileDialog, onDismissCreateFile = { showCreateFileDialog = false },
            actionSheetNode = actionSheetNode, onDismissActionSheet = { actionSheetNode = null },
            onSetRenameTarget = { renameTargetNode = it }, onSetDeleteConfirm = { deleteConfirmNodes = it },
            onOpenInGalleryFolder = onOpenInGalleryFolder, onOpenInGalleryViewer = onOpenInGalleryViewer,
            onOpenInMediaStudio = onOpenInMediaStudio, onOpenInMerger = onOpenInMerger,
            onOpenInRawLutStudio = onOpenInRawLutStudio, onOpenInLayerPhotoStudio = onOpenInLayerPhotoStudio,
            onOpenInBatchImageStudio = onOpenInBatchImageStudio, onOpenInMediaPlayer = onOpenInMediaPlayer,
            onOpenInInspector = onOpenInInspector, onOpenInRepair = onOpenInRepair,
            onOpenInLocalAi = onOpenInLocalAi, onOpenInAiEnhancer = onOpenInAiEnhancer,
            onOpenBatchRenameDateFixer = onOpenBatchRenameDateFixer, onSmartShare = onSmartShare,
            onLocalSend = onLocalSend, onOpenExternalIntent = ::openExternalIntent,
            onOpenInTextEditor = onOpenInTextEditor, onOpenInHexViewer = onOpenInHexViewer,
            onOpenInSqliteViewer = onOpenInSqliteViewer, onOpenInPdfViewer = onOpenInPdfViewer,
            onOpenInComicReader = onOpenInComicReader, onOpenInEpubReader = onOpenInEpubReader,
            onImagesToPdf = onImagesToPdf, onArchiveToPaperless = onArchiveToPaperless,
            apkInstallerCoordinator = apkInstallerCoordinator, apkSheetState = apkSheetState,
            nextcloudShareState = nextcloudShareState, nextcloudTrashState = nextcloudTrashState,
            nextcloudVersionsState = nextcloudVersionsState,
            mirroredThumbDbStore = mirroredThumbDbStore,
            thumbsDbOrphanPruner = thumbsDbOrphanPruner,
            onOpenEditsConversionsQueue = onOpenEditsConversionsQueue,
            inspectThumbsDbFile = inspectThumbsDbFile,
            onDismissInspectThumbsDb = { inspectThumbsDbFile = null },
            showThumbsDbManager = showThumbsDbManager,
            onDismissThumbsDbManager = { showThumbsDbManager = false },
            activeTabLiveThumbProgress = activeTab?.let { thumbnailProgressByTab[it.tabId] },
            recursiveThumbRoots = recursiveThumbRoots,
            onGenerateRecursiveThumbnails = if (recursiveThumbsAvailable) {
                { node -> recursiveThumbRoots = listOf(node) }
            } else null,
            onStartRecursiveThumbnails = ::startRecursiveThumbnails,
            onDismissRecursiveThumbnails = { recursiveThumbRoots = null },
            onOpenMoveCopyPicker = { nodes, action ->
                if (nodes.isNotEmpty()) moveOrCopyPickerState = nodes to action
            },
            includedLanMountPaths = includedLanMountPaths,
            onIncludeFolderInGallery = if (lanGalleryRepository != null) {
                { node ->
                    val targetMount = state.mounts.firstOrNull { it.mountId == node.mountId }
                    if (targetMount != null && com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner.isEligibleNetworkMount(targetMount)) {
                        openIncludeInGalleryDraft(targetMount, node.path, node.name)
                    }
                }
            } else null
        )

        IncludeNetworkFolderSheetHost(
            draft = includeGalleryDraft, repo = lanGalleryRepository, coroutineScope = coroutineScope,
            onDismiss = { includeGalleryDraft = null }, onStatusMessage = viewModel::showStatusMessage
        )

        moveOrCopyPickerState?.let { (nodes, action) ->
            UniversalStorageFolderPickerSheet(action, nodes.size, mountRegistry, state.effectiveShowHidden,
                onSelectDestination = { destination ->
                    moveOrCopyPickerState = null
                    runGatedIfLanMount((destination as? TransferDestination.ExplorerMountDirectory)?.mountId) {
                        viewModel.transferNodesToDestination(nodes, destination, action == AlbumTransferAction.MOVE)
                    }
                },
                onDismiss = { moveOrCopyPickerState = null }
            )
        }
    }
}
