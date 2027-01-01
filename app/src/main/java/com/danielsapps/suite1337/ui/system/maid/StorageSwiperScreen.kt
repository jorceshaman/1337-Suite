package com.danielsapps.suite1337.ui.system.maid

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.maid.BiggestAndRecentFilesScanner
import com.danielsapps.suite1337.core.system.maid.MaidProtectedContext
import com.danielsapps.suite1337.core.system.maid.MaidSafetyGuard
import com.danielsapps.suite1337.core.system.maid.StorageSwiperStateMachine
import com.danielsapps.suite1337.core.system.maid.SwiperItem
import com.danielsapps.suite1337.core.system.maid.SwiperSessionState
import com.danielsapps.suite1337.core.system.maid.SystemMaidConfigRepository
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SwiperSourcePreset { BIGGEST, DOWNLOADS, RECENT_7D, FOLDER }

data class StorageSwiperUiState(
    val mounts: List<ExplorerMount> = emptyList(),
    val activeMountId: String = "",
    val activeFolderPath: String = "",
    val activePreset: SwiperSourcePreset = SwiperSourcePreset.BIGGEST,
    val isLoading: Boolean = false,
    val isDeleting: Boolean = false,
    val session: SwiperSessionState = SwiperSessionState(),
    val showReviewSheet: Boolean = false,
    val recycleBinEnabled: Boolean = true,
    val message: UiText? = null
)

class StorageSwiperViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val recycleBinManager: RecycleBinManager,
    private val settingsPreferences: AppSettingsPreferences,
    private val configRepository: SystemMaidConfigRepository,
    private val mediaStoreRepository: MediaStoreRepository?,
    private val thumbDbStoreProvider: () -> MirroredThumbDbStore?,
    private val remoteStorageCoordinatorProvider: () -> RemoteStorageCoordinator?,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialPreset: String? = null
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        StorageSwiperUiState(
            activeMountId = initialMountId.orEmpty(),
            activeFolderPath = initialPath.orEmpty(),
            activePreset = runCatching { SwiperSourcePreset.valueOf(initialPreset.orEmpty().uppercase()) }
                .getOrDefault(if (!initialPath.isNullOrBlank()) SwiperSourcePreset.FOLDER else SwiperSourcePreset.BIGGEST),
            recycleBinEnabled = settingsPreferences.settingsState.value.isRecycleBinActive
        )
    )
    val uiState: StateFlow<StorageSwiperUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            configRepository.awaitLoadedConfig()
            val mounts = mountRegistry.mounts.value.filter {
                it.isGrantValid && it.providerType != ExplorerProviderType.ARCHIVE
            }
            val defaultMount = mounts.firstOrNull { it.mountId == initialMountId }
                ?: mounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
                ?: mounts.firstOrNull()
            _uiState.update {
                it.copy(
                    mounts = mounts,
                    activeMountId = defaultMount?.mountId.orEmpty(),
                    activeFolderPath = it.activeFolderPath.ifBlank { defaultMount?.rootPath.orEmpty() },
                    recycleBinEnabled = settingsPreferences.settingsState.value.isRecycleBinActive
                )
            }
            loadItems()
        }
    }

    fun selectPreset(preset: SwiperSourcePreset) {
        _uiState.update { it.copy(activePreset = preset) }
        loadItems()
    }

    fun selectFolder(mountId: String, folderPath: String) {
        _uiState.update { it.copy(activeMountId = mountId, activeFolderPath = folderPath, activePreset = SwiperSourcePreset.FOLDER) }
        loadItems()
    }

    fun loadItems() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, message = null) }
            val st = _uiState.value
            val settings = settingsPreferences.settingsState.value
            val cfg = configRepository.configFlow.value
            val protectedCtx = MaidProtectedContext(
                thumbnailsRootPath = settings.thumbnailsRootFolderPath,
                apkBackupFolderPath = settings.apkBackupFolderPath,
                recycleBinDirPath = File(appContext.filesDir, "recycle_bin").absolutePath,
                exclusions = cfg.exclusions
            )
            runCatching {
                withContext(Dispatchers.IO) {
                    val primaryRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
                    when (st.activePreset) {
                        SwiperSourcePreset.BIGGEST -> {
                            val snap = BiggestAndRecentFilesScanner.scan(
                                roots = listOfNotNull(primaryRoot?.takeIf { it.isDirectory }),
                                protectedContext = protectedCtx,
                                maxBiggest = 80
                            )
                            snap.biggestFiles.mapNotNull { it.rawNode }.map { node ->
                                SwiperItem(
                                    id = "${node.mountId}:${node.path}",
                                    mountId = node.mountId,
                                    path = node.path,
                                    name = node.name,
                                    sizeBytes = node.sizeBytes,
                                    lastModifiedMs = node.lastModifiedMs,
                                    extension = node.extension,
                                    mimeType = node.mimeType,
                                    isImage = node.isImage,
                                    isVideo = node.isVideo,
                                    isAudio = node.isAudioLike,
                                    isRemote = false,
                                    rawNode = node
                                )
                            }
                        }
                        SwiperSourcePreset.RECENT_7D -> {
                            val snap = BiggestAndRecentFilesScanner.scan(
                                roots = listOfNotNull(primaryRoot?.takeIf { it.isDirectory }),
                                protectedContext = protectedCtx,
                                maxRecent = 80
                            )
                            snap.recent7dFiles.mapNotNull { it.rawNode }.map { node ->
                                SwiperItem(
                                    id = "${node.mountId}:${node.path}",
                                    mountId = node.mountId,
                                    path = node.path,
                                    name = node.name,
                                    sizeBytes = node.sizeBytes,
                                    lastModifiedMs = node.lastModifiedMs,
                                    extension = node.extension,
                                    mimeType = node.mimeType,
                                    isImage = node.isImage,
                                    isVideo = node.isVideo,
                                    isAudio = node.isAudioLike,
                                    isRemote = false,
                                    rawNode = node
                                )
                            }
                        }
                        SwiperSourcePreset.DOWNLOADS -> {
                            val dlPath = ExplorerPathUtils.joinPath(primaryRoot?.absolutePath ?: "/storage/emulated/0", "Download")
                            val fs = mountRegistry.getFileSystem(MountRegistry.PRIMARY_LOCAL_MOUNT_ID)
                            fs?.listDirectory(dlPath, includeHidden = false).orEmpty()
                                .filterNot { it.isDirectory }
                                .filterNot { MaidSafetyGuard.isProtectedPath(it.path, protectedCtx) }
                                .sortedByDescending { it.sizeBytes }
                                .map { node ->
                                    SwiperItem(
                                        id = "${node.mountId}:${node.path}",
                                        mountId = node.mountId,
                                        path = node.path,
                                        name = node.name,
                                        sizeBytes = node.sizeBytes,
                                        lastModifiedMs = node.lastModifiedMs,
                                        extension = node.extension,
                                        mimeType = node.mimeType,
                                        isImage = node.isImage,
                                        isVideo = node.isVideo,
                                        isAudio = node.isAudioLike,
                                        isRemote = false,
                                        rawNode = node
                                    )
                                }
                        }
                        SwiperSourcePreset.FOLDER -> {
                            val fs = mountRegistry.getFileSystem(st.activeMountId) ?: return@withContext emptyList()
                            val path = st.activeFolderPath.ifBlank { fs.rootPath }
                            val isRemote = !fs.providerType.isLocal
                            fs.listDirectory(path, includeHidden = false)
                                .filterNot { it.isDirectory }
                                .filterNot { MaidSafetyGuard.isProtectedPath(it.path, protectedCtx) }
                                .sortedByDescending { it.lastModifiedMs }
                                .map { node ->
                                    SwiperItem(
                                        id = "${node.mountId}:${node.path}",
                                        mountId = node.mountId,
                                        path = node.path,
                                        name = node.name,
                                        sizeBytes = node.sizeBytes,
                                        lastModifiedMs = node.lastModifiedMs,
                                        extension = node.extension,
                                        mimeType = node.mimeType,
                                        isImage = node.isImage,
                                        isVideo = node.isVideo,
                                        isAudio = node.isAudioLike,
                                        isRemote = isRemote,
                                        rawNode = node
                                    )
                                }
                        }
                    }
                }
            }.onSuccess { items ->
                _uiState.update { it.copy(isLoading = false, session = StorageSwiperStateMachine.reset(items)) }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, message = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun keepCurrent() = _uiState.update { it.copy(session = StorageSwiperStateMachine.keepCurrent(it.session)) }
    fun stageDeleteCurrent() = _uiState.update { it.copy(session = StorageSwiperStateMachine.stageDeleteCurrent(it.session)) }
    fun skipCurrent() = _uiState.update { it.copy(session = StorageSwiperStateMachine.skipCurrent(it.session)) }
    fun undoLast() = _uiState.update { it.copy(session = StorageSwiperStateMachine.undoLast(it.session)) }
    fun toggleReviewSheet(show: Boolean) = _uiState.update { it.copy(showReviewSheet = show) }
    fun unstageItem(id: String) = _uiState.update { it.copy(session = StorageSwiperStateMachine.unstageItem(it.session, id)) }
    fun clearMessage() = _uiState.update { it.copy(message = null) }

    fun confirmDeleteStaged(useRecycleBin: Boolean) {
        val staged = _uiState.value.session.stagedDeleteItems
        if (staged.isEmpty() || _uiState.value.isDeleting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDeleting = true, showReviewSheet = false) }
            val deletedIds = HashSet<String>()
            val deletedLocalPaths = ArrayList<String>()
            val deletedRemoteNodes = ArrayList<com.danielsapps.suite1337.core.explorer.fs.ExplorerNode>()
            var freedBytes = 0L

            withContext(Dispatchers.IO) {
                val retention = settingsPreferences.settingsState.value.recycleBinRetentionDays
                for (item in staged) {
                    val fs = mountRegistry.getFileSystem(item.mountId) ?: continue
                    val ok = if (useRecycleBin && !item.isRemote && item.rawNode != null && fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        val res = recycleBinManager.moveExplorerNodesToTrash(listOf(item.rawNode), { fs }, retention)
                        res.trashedCount > 0
                    } else {
                        runCatching { fs.delete(item.path, recursive = false) }.getOrDefault(false)
                    }
                    if (ok) {
                        deletedIds += item.id
                        freedBytes += item.sizeBytes.coerceAtLeast(0L)
                        if (item.isRemote && item.rawNode != null) deletedRemoteNodes += item.rawNode
                        else deletedLocalPaths += item.path
                    }
                }
                val thumbStore = thumbDbStoreProvider()
                if (deletedLocalPaths.isNotEmpty()) {
                    MaidSafetyGuard.pruneMirroredStoresForDeletedPaths(thumbStore, deletedLocalPaths)
                }
                if (deletedRemoteNodes.isNotEmpty()) {
                    MaidSafetyGuard.pruneMirroredStoresForExplorerNodes(
                        thumbDbStore = thumbStore,
                        nodes = deletedRemoteNodes,
                        mountRegistry = mountRegistry,
                        remoteStorageCoordinator = remoteStorageCoordinatorProvider()
                    )
                }
            }
            if (deletedLocalPaths.isNotEmpty()) mediaStoreRepository?.refresh()
            _uiState.update {
                it.copy(
                    isDeleting = false,
                    session = StorageSwiperStateMachine.removeDeleted(it.session, deletedIds),
                    message = UiText.StringResource(
                        R.string.system_maid_clean_result,
                        deletedIds.size,
                        Formatter.formatShortFileSize(appContext, freedBytes)
                    )
                )
            }
        }
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            recycleBinManager: RecycleBinManager,
            settingsPreferences: AppSettingsPreferences,
            systemMaidConfigRepository: SystemMaidConfigRepository,
            mediaStoreRepository: MediaStoreRepository?,
            thumbDbStoreProvider: () -> MirroredThumbDbStore?,
            remoteStorageCoordinatorProvider: () -> RemoteStorageCoordinator?,
            initialMountId: String? = null,
            initialPath: String? = null,
            initialPreset: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                StorageSwiperViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    recycleBinManager = recycleBinManager,
                    settingsPreferences = settingsPreferences,
                    configRepository = systemMaidConfigRepository,
                    mediaStoreRepository = mediaStoreRepository,
                    thumbDbStoreProvider = thumbDbStoreProvider,
                    remoteStorageCoordinatorProvider = remoteStorageCoordinatorProvider,
                    initialMountId = initialMountId,
                    initialPath = initialPath,
                    initialPreset = initialPreset
                ) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StorageSwiperScreen(
    viewModel: StorageSwiperViewModel,
    localImageLoader: ImageLoader,
    remoteExplorerImageLoader: ImageLoader,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var mountExpanded by remember { mutableStateOf(false) }
    var folderInput by remember(state.activeFolderPath) { mutableStateOf(state.activeFolderPath) }
    var useRecycleBin by remember(state.recycleBinEnabled) { mutableStateOf(state.recycleBinEnabled) }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearMessage()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.system_maid_swiper_title),
                subtitle = if (state.session.items.isNotEmpty()) {
                    stringResource(
                        R.string.system_maid_swiper_progress,
                        state.session.reviewedCount,
                        state.session.items.size
                    )
                } else null,
                onBack = onBack,
                actions = {
                    if (state.session.stagedDeleteIds.isNotEmpty()) {
                        TextButton(onClick = { viewModel.toggleReviewSheet(true) }) {
                            Text(
                                pluralStringResource(
                                    R.plurals.system_maid_swiper_review_badge,
                                    state.session.stagedDeleteIds.size,
                                    state.session.stagedDeleteIds.size
                                )
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding(), bottom = innerPadding.calculateBottomPadding())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SuiteFilterChip(selected = state.activePreset == SwiperSourcePreset.BIGGEST, onClick = { viewModel.selectPreset(SwiperSourcePreset.BIGGEST) }, label = { Text(stringResource(R.string.system_maid_swiper_biggest)) }, modifier = Modifier.heightIn(min = 48.dp))
                SuiteFilterChip(selected = state.activePreset == SwiperSourcePreset.DOWNLOADS, onClick = { viewModel.selectPreset(SwiperSourcePreset.DOWNLOADS) }, label = { Text(stringResource(R.string.system_maid_swiper_downloads)) }, modifier = Modifier.heightIn(min = 48.dp))
                SuiteFilterChip(selected = state.activePreset == SwiperSourcePreset.RECENT_7D, onClick = { viewModel.selectPreset(SwiperSourcePreset.RECENT_7D) }, label = { Text(stringResource(R.string.system_maid_tab_recent_7d)) }, modifier = Modifier.heightIn(min = 48.dp))
                SuiteFilterChip(selected = state.activePreset == SwiperSourcePreset.FOLDER, onClick = { viewModel.selectPreset(SwiperSourcePreset.FOLDER) }, label = { Text(stringResource(R.string.system_maid_swiper_pick_folder)) }, modifier = Modifier.heightIn(min = 48.dp))
            }

            if (state.activePreset == SwiperSourcePreset.FOLDER && state.mounts.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ExposedDropdownMenuBox(expanded = mountExpanded, onExpandedChange = { mountExpanded = !mountExpanded }, modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = state.mounts.firstOrNull { it.mountId == state.activeMountId }?.displayName.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(mountExpanded) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = mountExpanded, onDismissRequest = { mountExpanded = false }) {
                            state.mounts.forEach { m ->
                                DropdownMenuItem(text = { Text(m.displayName) }, onClick = {
                                    mountExpanded = false
                                    folderInput = m.rootPath
                                    viewModel.selectFolder(m.mountId, m.rootPath)
                                })
                            }
                        }
                    }
                    OutlinedTextField(value = folderInput, onValueChange = { folderInput = it }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { viewModel.selectFolder(state.activeMountId, folderInput) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.system_maid_btn_load))
                    }
                }
            }

            if (state.isLoading || state.isDeleting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val current = state.session.currentItem
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (current != null) {
                    var offsetX by remember(current.id) { mutableFloatStateOf(0f) }
                    var offsetY by remember(current.id) { mutableFloatStateOf(0f) }
                    val dragThreshold = 160f

                    Card(
                        modifier = Modifier
                            .fillMaxSize()
                            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                            .rotate((offsetX / 45f).coerceIn(-12f, 12f))
                            .pointerInput(current.id) {
                                detectDragGestures(
                                    onDragEnd = {
                                        when {
                                            offsetX > dragThreshold -> viewModel.keepCurrent()
                                            offsetX < -dragThreshold -> viewModel.stageDeleteCurrent()
                                            offsetY < -dragThreshold -> viewModel.skipCurrent()
                                        }
                                        offsetX = 0f; offsetY = 0f
                                    },
                                    onDragCancel = { offsetX = 0f; offsetY = 0f },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        offsetX += dragAmount.x
                                        offsetY = (offsetY + dragAmount.y).coerceAtMost(60f)
                                    }
                                )
                            }
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center
                            ) {
                                if (current.isImage || current.isVideo) {
                                    if (current.isRemote && current.rawNode != null) {
                                        AsyncImage(
                                            model = ExplorerThumbnailRequest(node = current.rawNode),
                                            imageLoader = remoteExplorerImageLoader,
                                            contentDescription = current.name,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        AsyncImage(
                                            model = Uri.fromFile(File(current.path)),
                                            imageLoader = localImageLoader,
                                            contentDescription = current.name,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = if (current.isAudio) Icons.Rounded.AudioFile else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(64.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (current.isVideo) {
                                    Icon(
                                        Icons.Rounded.VideoFile,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp)
                                    )
                                }
                                if (abs(offsetX) > 40f || offsetY < -40f) {
                                    val label = when {
                                        offsetX > 40f -> stringResource(R.string.system_maid_swiper_keep)
                                        offsetX < -40f -> stringResource(R.string.system_maid_swiper_delete)
                                        else -> stringResource(R.string.system_maid_swiper_skip)
                                    }
                                    Surface(color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f), shape = RoundedCornerShape(8.dp)) {
                                        Text(label, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Text(current.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${Formatter.formatShortFileSize(context, current.sizeBytes)} • ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(current.lastModifiedMs))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(current.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.StartEllipsis)
                        }
                    }
                } else if (!state.isLoading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(
                                if (state.session.items.isEmpty()) R.string.system_maid_swiper_empty
                                else R.string.system_maid_swiper_done
                            ),
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (state.session.stagedDeleteIds.isNotEmpty()) {
                            Button(onClick = { viewModel.toggleReviewSheet(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(
                                    pluralStringResource(
                                        R.plurals.system_maid_swiper_review_staged_cta,
                                        state.session.stagedDeleteIds.size,
                                        state.session.stagedDeleteIds.size,
                                        Formatter.formatShortFileSize(context, state.session.stagedDeleteBytes)
                                    )
                                )
                            }
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = viewModel::undoLast, enabled = state.session.canUndo, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.system_maid_swiper_undo))
                }
                OutlinedButton(onClick = viewModel::stageDeleteCurrent, enabled = current != null, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.system_maid_swiper_delete))
                }
                OutlinedButton(onClick = viewModel::skipCurrent, enabled = current != null, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.system_maid_swiper_skip))
                }
                Button(onClick = viewModel::keepCurrent, enabled = current != null, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.system_maid_swiper_keep))
                }
            }
        }
    }

    if (state.showReviewSheet) {
        val staged = state.session.stagedDeleteItems
        val hasLocal = staged.any { !it.isRemote }
        ModalBottomSheet(onDismissRequest = { viewModel.toggleReviewSheet(false) }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.system_maid_swiper_review_staged_cta,
                        staged.size,
                        staged.size,
                        Formatter.formatShortFileSize(context, state.session.stagedDeleteBytes)
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (hasLocal) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.system_maid_swiper_use_recycle_bin), modifier = Modifier.weight(1f))
                        SuiteSwitch(checked = useRecycleBin, onCheckedChange = { useRecycleBin = it })
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(staged, key = { it.id }) { item ->
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = true, onCheckedChange = { viewModel.unstageItem(item.id) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(Formatter.formatShortFileSize(context, item.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                Button(
                    onClick = { viewModel.confirmDeleteStaged(useRecycleBin) },
                    enabled = staged.isNotEmpty() && !state.isDeleting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(
                        pluralStringResource(
                            R.plurals.system_maid_confirm_clean_cta,
                            staged.size,
                            staged.size,
                            Formatter.formatShortFileSize(context, state.session.stagedDeleteBytes)
                        )
                    )
                }
                Spacer(Modifier.heightIn(min = 12.dp))
            }
        }
    }
}
