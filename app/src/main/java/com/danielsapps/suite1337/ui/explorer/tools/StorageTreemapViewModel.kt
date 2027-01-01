package com.danielsapps.suite1337.ui.explorer.tools

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.tools.SquarifiedTreemapLayout
import com.danielsapps.suite1337.core.explorer.tools.StorageTreemapScanner
import com.danielsapps.suite1337.core.explorer.tools.TreemapItem
import com.danielsapps.suite1337.core.explorer.tools.TreemapScanProgress
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.maid.StorageForecastEngine
import com.danielsapps.suite1337.core.system.maid.StorageForecastResult
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.StorageSnapshotDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorageTreemapUiState(
    val mounts: List<ExplorerMount> = emptyList(),
    val activeMountId: String = "",
    val activeRootPath: String = "/",
    val hasShizukuMount: Boolean = false,
    val isScanning: Boolean = false,
    val scanProgress: TreemapScanProgress = TreemapScanProgress(0, 0, 0L),
    val usedNextcloudOcSize: Boolean = false,
    val navigationStack: List<TreemapItem> = emptyList(),
    val selectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val recycleBinEnabled: Boolean = true,
    val forecast: StorageForecastResult? = null,
    val message: UiText? = null,
    val isError: Boolean = false
) {
    val currentFolder: TreemapItem?
        get() = navigationStack.lastOrNull()

    val activeMount: ExplorerMount?
        get() = mounts.firstOrNull { it.mountId == activeMountId }

    val selectedItems: List<TreemapItem>
        get() = currentFolder?.children.orEmpty().filter { it.id in selectedIds && !it.isSyntheticOther }

    val selectedBytes: Long
        get() = selectedItems.sumOf { it.sizeBytes }
}

class StorageTreemapViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val recycleBinManager: RecycleBinManager,
    private val settingsPreferences: AppSettingsPreferences,
    private val mediaStoreRepository: MediaStoreRepository?,
    initialMountId: String? = null,
    initialPath: String? = null,
    private val storageSnapshotDao: StorageSnapshotDao? = null
) : ViewModel() {

    private data class LocalState(
        val activeMountId: String = "",
        val activeRootPath: String = "/",
        val isScanning: Boolean = false,
        val scanProgress: TreemapScanProgress = TreemapScanProgress(0, 0, 0L),
        val usedNextcloudOcSize: Boolean = false,
        val navigationStack: List<TreemapItem> = emptyList(),
        val selectionMode: Boolean = false,
        val selectedIds: Set<String> = emptySet(),
        val forecast: StorageForecastResult? = null,
        val message: UiText? = null,
        val isError: Boolean = false
    )

    private val localState = MutableStateFlow(
        LocalState(
            activeMountId = initialMountId.orEmpty(),
            activeRootPath = initialPath.orEmpty()
        )
    )
    private var scanJob: Job? = null

    val uiState: StateFlow<StorageTreemapUiState> = combine(
        mountRegistry.mounts,
        settingsPreferences.settingsFlow,
        localState
    ) { mounts, settings, local ->
        val validMounts = mounts.filter {
            it.isGrantValid && it.providerType != ExplorerProviderType.ARCHIVE
        }
        val effectiveMount = validMounts.firstOrNull { it.mountId == local.activeMountId }
            ?: validMounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
            ?: validMounts.firstOrNull()
        StorageTreemapUiState(
            mounts = validMounts,
            activeMountId = effectiveMount?.mountId.orEmpty(),
            activeRootPath = local.activeRootPath.ifBlank { effectiveMount?.rootPath ?: "/" },
            hasShizukuMount = validMounts.any { it.mountId == MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID },
            isScanning = local.isScanning,
            scanProgress = local.scanProgress,
            usedNextcloudOcSize = local.usedNextcloudOcSize,
            navigationStack = local.navigationStack,
            selectionMode = local.selectionMode,
            selectedIds = local.selectedIds,
            recycleBinEnabled = settings.isRecycleBinActive,
            forecast = local.forecast,
            message = local.message,
            isError = local.isError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StorageTreemapUiState()
    )

    init {
        viewModelScope.launch {
            val mounts = mountRegistry.mounts.value.filter {
                it.isGrantValid && it.providerType != ExplorerProviderType.ARCHIVE
            }
            val startMount = mounts.firstOrNull { it.mountId == initialMountId }
                ?: mounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
                ?: mounts.firstOrNull()
            if (startMount != null) {
                startScan(startMount.mountId, initialPath?.takeIf { it.isNotBlank() } ?: startMount.rootPath)
            }
            val dao = storageSnapshotDao
            val primaryDir = runCatching { android.os.Environment.getExternalStorageDirectory() }.getOrNull()
            if (dao != null && primaryDir != null && primaryDir.isDirectory) {
                val snap = runCatching {
                    StorageForecastEngine.recordDailyInternalSnapshot(dao, primaryDir)
                }.getOrNull()
                if (snap != null) {
                    localState.update { it.copy(forecast = snap) }
                }
            }
        }
    }

    fun selectMount(mountId: String, explicitPath: String? = null) {
        val mount = mountRegistry.getMount(mountId) ?: return
        val targetPath = explicitPath?.takeIf { it.isNotBlank() } ?: mount.rootPath
        startScan(mountId, targetPath)
    }

    fun jumpToShizukuAndroidData() {
        val shizukuMount = mountRegistry.getMount(MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID) ?: return
        val dataPath = ExplorerPathUtils.joinPath(shizukuMount.rootPath, "Android/data")
        startScan(shizukuMount.mountId, dataPath)
    }

    fun rescan() {
        val st = uiState.value
        val curPath = st.currentFolder?.path ?: st.activeRootPath
        if (st.activeMountId.isNotBlank()) {
            startScan(st.activeMountId, curPath)
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        localState.update { it.copy(isScanning = false) }
    }

    private fun startScan(mountId: String, rootPath: String) {
        scanJob?.cancel()
        val fs = mountRegistry.getFileSystem(mountId) ?: return
        localState.update {
            it.copy(
                activeMountId = mountId,
                activeRootPath = rootPath,
                isScanning = true,
                scanProgress = TreemapScanProgress(0, 0, 0L),
                selectedIds = emptySet(),
                selectionMode = false,
                message = null,
                isError = false
            )
        }
        scanJob = viewModelScope.launch {
            runCatching {
                StorageTreemapScanner.scanDirectoryTree(fs, rootPath) { progress ->
                    localState.update { it.copy(scanProgress = progress) }
                }
            }.onSuccess { result ->
                localState.update {
                    it.copy(
                        isScanning = false,
                        usedNextcloudOcSize = result.usedNextcloudOcSize,
                        navigationStack = listOf(result.root)
                    )
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) return@onFailure
                localState.update {
                    it.copy(
                        isScanning = false,
                        message = UserFriendlyErrorMapper.map(err),
                        isError = true
                    )
                }
            }
        }
    }

    fun onTileTapped(item: TreemapItem) {
        val st = uiState.value
        if (st.selectionMode && !item.isSyntheticOther) {
            toggleSelect(item.id)
            return
        }
        if (item.isSyntheticOther) {
            localState.update {
                it.copy(
                    navigationStack = it.navigationStack + item,
                    selectedIds = emptySet()
                )
            }
            return
        }
        if (item.isDirectory) {
            if (st.usedNextcloudOcSize && item.children.isEmpty()) {
                // Lazy Depth: 1 drill-down for Nextcloud oc:size trees
                startScan(st.activeMountId, item.path)
            } else {
                localState.update {
                    it.copy(
                        navigationStack = it.navigationStack + item,
                        selectedIds = emptySet()
                    )
                }
            }
        } else {
            toggleSelect(item.id)
            localState.update { it.copy(selectionMode = true) }
        }
    }

    fun onTileLongPressed(item: TreemapItem) {
        if (item.isSyntheticOther) return
        localState.update { cur ->
            val updated = if (item.id in cur.selectedIds) cur.selectedIds - item.id else cur.selectedIds + item.id
            cur.copy(selectionMode = true, selectedIds = updated)
        }
    }

    fun toggleSelect(id: String) {
        if (id == SquarifiedTreemapLayout.OTHER_SYNTHETIC_ID) return
        localState.update { cur ->
            val updated = if (id in cur.selectedIds) cur.selectedIds - id else cur.selectedIds + id
            cur.copy(selectedIds = updated)
        }
    }

    fun toggleSelectionMode(enabled: Boolean) {
        localState.update {
            it.copy(selectionMode = enabled, selectedIds = if (enabled) it.selectedIds else emptySet())
        }
    }

    fun navigateUp() {
        localState.update { cur ->
            if (cur.navigationStack.size > 1) {
                cur.copy(
                    navigationStack = cur.navigationStack.dropLast(1),
                    selectedIds = emptySet()
                )
            } else {
                cur
            }
        }
    }

    fun navigateToBreadcrumb(index: Int) {
        localState.update { cur ->
            if (index in cur.navigationStack.indices) {
                cur.copy(
                    navigationStack = cur.navigationStack.subList(0, index + 1),
                    selectedIds = emptySet()
                )
            } else {
                cur
            }
        }
    }

    fun clearMessage() {
        localState.update { it.copy(message = null, isError = false) }
    }

    fun deleteSelected(useRecycleBin: Boolean) {
        val st = uiState.value
        val targets = st.selectedItems
        if (targets.isEmpty()) return
        val fs = mountRegistry.getFileSystem(st.activeMountId) ?: return
        val nodes = targets.mapNotNull { it.rawNode }
        val totalFreed = targets.sumOf { it.sizeBytes }

        viewModelScope.launch {
            var deletedCount = 0
            withContext(Dispatchers.IO) {
                if (useRecycleBin && fs.providerType == ExplorerProviderType.LOCAL_DIRECT && nodes.isNotEmpty()) {
                    val retention = settingsPreferences.settingsState.value.recycleBinRetentionDays
                    val trashRes = recycleBinManager.moveExplorerNodesToTrash(
                        nodes = nodes,
                        resolveFs = { fs },
                        retentionDays = retention
                    )
                    deletedCount = trashRes.trashedCount
                } else {
                    for (t in targets) {
                        val ok = runCatching { fs.delete(t.path, recursive = true) }.getOrDefault(false)
                        if (ok) deletedCount++
                    }
                }
            }
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && deletedCount > 0) {
                mediaStoreRepository?.refresh()
            }
            localState.update {
                it.copy(
                    selectedIds = emptySet(),
                    selectionMode = false,
                    message = UiText.StringResource(
                        R.string.treemap_deleted_result,
                        deletedCount,
                        android.text.format.Formatter.formatShortFileSize(appContext, totalFreed)
                    ),
                    isError = false
                )
            }
            rescan()
        }
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            recycleBinManager: RecycleBinManager,
            settingsPreferences: AppSettingsPreferences,
            mediaStoreRepository: MediaStoreRepository?,
            initialMountId: String? = null,
            initialPath: String? = null,
            storageSnapshotDao: StorageSnapshotDao? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                StorageTreemapViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    recycleBinManager = recycleBinManager,
                    settingsPreferences = settingsPreferences,
                    mediaStoreRepository = mediaStoreRepository,
                    initialMountId = initialMountId,
                    initialPath = initialPath,
                    storageSnapshotDao = storageSnapshotDao
                ) as T
        }
    }
}
