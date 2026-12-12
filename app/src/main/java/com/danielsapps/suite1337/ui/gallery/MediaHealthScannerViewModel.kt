package com.danielsapps.suite1337.ui.gallery

import android.content.IntentSender
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.DuplicateSelectionEngine
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaHealthScanConfig
import com.danielsapps.suite1337.core.gallery.MediaHealthScanProgress
import com.danielsapps.suite1337.core.gallery.MediaHealthScanResult
import com.danielsapps.suite1337.core.gallery.MediaHealthScanner
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class HealthScannerTab(@param:StringRes @get:StringRes val labelRes: Int) {
    EXACT(R.string.health_tab_exact),
    SIMILAR(R.string.health_tab_similar),
    CORRUPT(R.string.health_tab_corrupt)
}

data class MediaHealthScannerUiState(
    val config: MediaHealthScanConfig = MediaHealthScanConfig(),
    val strategy: DuplicateSelectionStrategy = DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY,
    val settings: AppSettings = AppSettings(),
    val activeTab: HealthScannerTab = HealthScannerTab.EXACT,
    val isScanning: Boolean = false,
    val progress: MediaHealthScanProgress? = null,
    val result: MediaHealthScanResult? = null,
    val selectedDeleteIds: Set<String> = emptySet(),
    val isDeleting: Boolean = false,
    val pendingDeleteIntentSender: IntentSender? = null,
    val statusMessage: UiText? = null
) {
    val allScannedItemsById: Map<String, GalleryMediaItem>
        get() {
            val res = result ?: return emptyMap()
            val map = LinkedHashMap<String, GalleryMediaItem>()
            res.exactDuplicateGroups.forEach { g -> g.items.forEach { map[it.id] = it } }
            res.similarPhotoGroups.forEach { g -> g.items.forEach { map[it.id] = it } }
            res.corruptedFiles.forEach { f -> map[f.item.id] = f.item }
            return map
        }

    val selectedCount: Int get() = selectedDeleteIds.size

    val selectedSavingsBytes: Long
        get() {
            val lookup = allScannedItemsById
            return selectedDeleteIds.sumOf { lookup[it]?.sizeBytes ?: 0L }
        }

    val canStartScan: Boolean
        get() = !isScanning && (config.scanExactDuplicates || config.scanSimilarPhotos || config.scanCorruptFiles)
}

class MediaHealthScannerViewModel(
    private val scanner: MediaHealthScanner,
    private val repository: MediaStoreRepository,
    private val recycleBinManager: RecycleBinManager,
    private val fileOps: GalleryFileOperations,
    private val settingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(MediaHealthScannerUiState())
    val uiState: StateFlow<MediaHealthScannerUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null

    init {
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collect { s ->
                _uiState.update { current ->
                    val isFirstLoad = current.result == null && !current.isScanning
                    current.copy(
                        settings = s,
                        config = if (isFirstLoad) {
                            current.config.copy(
                                scanExactDuplicates = s.scanExactDuplicatesDefault,
                                scanSimilarPhotos = s.scanSimilarPhotosDefault,
                                scanCorruptFiles = s.scanCorruptFilesDefault,
                                deepCorruptVideoDecode = s.deepCorruptDecodeDefault
                            )
                        } else current.config,
                        strategy = if (isFirstLoad) s.defaultDuplicateStrategy else current.strategy
                    )
                }
            }
        }
        privacyLockManager?.let { lockManager ->
            viewModelScope.launch {
                lockManager.isUnlocked.collect { unlocked ->
                    if (!unlocked && _uiState.value.settings.requirePrivacyAuth) {
                        val hiddenIds = _uiState.value.allScannedItemsById.values
                            .filter { it.isHiddenFile || it.bucketId.startsWith("hidden:") }
                            .mapTo(HashSet()) { it.id }
                        if (hiddenIds.isNotEmpty()) {
                            removeDeletedIdsFromResults(hiddenIds)
                        }
                        if (_uiState.value.isScanning && _uiState.value.settings.showHiddenFolders) {
                            scanJob?.cancel()
                            _uiState.update { it.copy(isScanning = false, progress = null) }
                        }
                    }
                }
            }
        }
    }

    fun setScanExact(enabled: Boolean) {
        _uiState.update { it.copy(config = it.config.copy(scanExactDuplicates = enabled)) }
    }

    fun setScanSimilar(enabled: Boolean) {
        _uiState.update { it.copy(config = it.config.copy(scanSimilarPhotos = enabled)) }
    }

    fun setScanCorrupt(enabled: Boolean) {
        _uiState.update { it.copy(config = it.config.copy(scanCorruptFiles = enabled)) }
    }

    fun setDeepCorruptDecode(enabled: Boolean) {
        _uiState.update { it.copy(config = it.config.copy(deepCorruptVideoDecode = enabled)) }
    }

    fun setActiveTab(tab: HealthScannerTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun startScan() {
        val state = _uiState.value
        if (!state.canStartScan) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.health_status_enable_category)) }
            return
        }
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    progress = MediaHealthScanProgress(
                        UiText.StringResource(R.string.health_stage_loading_index),
                        0,
                        1
                    ),
                    result = null,
                    selectedDeleteIds = emptySet(),
                    statusMessage = null
                )
            }
            try {
                val allItems = repository.observeAllMedia().first()
                val res = scanner.scan(
                    items = allItems,
                    config = state.config,
                    onProgress = { prog ->
                        _uiState.update { it.copy(progress = prog) }
                    }
                )
                val initialTab = when {
                    res.exactDuplicateGroups.isNotEmpty() -> HealthScannerTab.EXACT
                    res.similarPhotoGroups.isNotEmpty() -> HealthScannerTab.SIMILAR
                    res.corruptedFiles.isNotEmpty() -> HealthScannerTab.CORRUPT
                    else -> HealthScannerTab.EXACT
                }
                val autoSelected = computeAutoSelection(
                    res = res,
                    strategy = _uiState.value.strategy,
                    protectedBucketIds = _uiState.value.settings.protectedBucketIds
                )
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        progress = null,
                        result = res,
                        activeTab = initialTab,
                        selectedDeleteIds = autoSelected,
                        statusMessage = UiText.StringResource(
                            R.string.health_status_scan_complete,
                            res.scannedItemCount,
                            res.exactDuplicateGroups.size,
                            res.similarPhotoGroups.size,
                            res.corruptedFiles.size
                        )
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isScanning = false,
                        progress = null,
                        statusMessage = UiText.StringResource(
                            R.string.health_status_scan_interrupted,
                            t.message?.takeIf { msg -> msg.isNotBlank() }
                                ?: UiText.StringResource(R.string.common_unknown)
                        )
                    )
                }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        _uiState.update {
            it.copy(
                isScanning = false,
                progress = null,
                statusMessage = UiText.StringResource(R.string.health_status_scan_cancelled)
            )
        }
    }

    fun applySelectionStrategy(strategy: DuplicateSelectionStrategy) {
        val res = _uiState.value.result
        val selected = if (res != null) {
            computeAutoSelection(res, strategy, _uiState.value.settings.protectedBucketIds)
        } else {
            emptySet()
        }
        _uiState.update { it.copy(strategy = strategy, selectedDeleteIds = selected) }
    }

    fun toggleSelectItem(item: GalleryMediaItem) {
        val protectedIds = _uiState.value.settings.protectedBucketIds
        if (item.bucketId in protectedIds && item.id !in _uiState.value.selectedDeleteIds) {
            _uiState.update {
                it.copy(
                    statusMessage = UiText.StringResource(R.string.health_status_protected_folder, item.bucketName)
                )
            }
            return
        }
        _uiState.update { st ->
            val current = st.selectedDeleteIds
            val next = if (item.id in current) current - item.id else current + item.id
            st.copy(selectedDeleteIds = next)
        }
    }

    fun selectAllCorruptUnrecoverable() {
        val res = _uiState.value.result ?: return
        val protectedIds = _uiState.value.settings.protectedBucketIds
        val ids = res.corruptedFiles
            .filter { !it.canAttemptRepair && it.item.bucketId !in protectedIds }
            .map { it.item.id }
        _uiState.update { it.copy(selectedDeleteIds = it.selectedDeleteIds + ids) }
    }

    private var pendingTrashRollbackIds: List<String> = emptyList()

    fun deleteSelected() {
        val state = _uiState.value
        val lookup = state.allScannedItemsById
        val items = state.selectedDeleteIds.mapNotNull { lookup[it] }
        if (items.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isDeleting = true) }
            try {
                if (state.settings.isRecycleBinActive) {
                    val res = recycleBinManager.moveToTrash(items, state.settings.recycleBinRetentionDays)
                    if (res.pendingDeleteIntentSender != null) {
                        pendingTrashRollbackIds = res.pendingRollbackEntryIds
                        _uiState.update {
                            it.copy(
                                isDeleting = false,
                                pendingDeleteIntentSender = res.pendingDeleteIntentSender,
                                statusMessage = UiText.PluralResource(
                                    R.plurals.gallery_status_backed_up_to_bin,
                                    res.backedUpCount
                                )
                            )
                        }
                    } else {
                        pendingTrashRollbackIds = emptyList()
                        removeDeletedIdsFromResults(items.map { it.id }.toSet())
                        repository.refresh()
                        _uiState.update {
                            it.copy(
                                isDeleting = false,
                                statusMessage = UiText.PluralResource(
                                    R.plurals.gallery_status_moved_to_bin,
                                    res.backedUpCount
                                )
                            )
                        }
                    }
                } else {
                    pendingTrashRollbackIds = emptyList()
                    val res = fileOps.deleteItems(items)
                    if (res.pendingDeleteIntentSender != null) {
                        _uiState.update {
                            it.copy(
                                isDeleting = false,
                                pendingDeleteIntentSender = res.pendingDeleteIntentSender
                            )
                        }
                    } else {
                        removeDeletedIdsFromResults(items.map { it.id }.toSet())
                        repository.refresh()
                        _uiState.update {
                            it.copy(
                                isDeleting = false,
                                statusMessage = UiText.PluralResource(
                                    R.plurals.health_status_permanently_deleted,
                                    res.deletedDirectlyCount
                                )
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isDeleting = false,
                        statusMessage = UiText.StringResource(
                            R.string.health_status_delete_failed,
                            t.message?.takeIf { msg -> msg.isNotBlank() }
                                ?: UiText.StringResource(R.string.common_unknown)
                        )
                    )
                }
            }
        }
    }

    fun onSystemDeleteConfirmed(approved: Boolean) {
        val deletedIds = _uiState.value.selectedDeleteIds
        val rollbackIds = pendingTrashRollbackIds
        pendingTrashRollbackIds = emptyList()
        _uiState.update { it.copy(pendingDeleteIntentSender = null) }
        if (approved) {
            removeDeletedIdsFromResults(deletedIds)
            repository.refresh()
            val msg = if (_uiState.value.settings.isRecycleBinActive) {
                UiText.PluralResource(R.plurals.gallery_status_moved_to_bin, deletedIds.size)
            } else {
                UiText.PluralResource(R.plurals.health_status_permanently_deleted, deletedIds.size)
            }
            _uiState.update { it.copy(statusMessage = msg) }
        } else if (rollbackIds.isNotEmpty()) {
            viewModelScope.launch {
                recycleBinManager.rollbackPendingTrash(rollbackIds)
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.folder_status_deletion_cancelled))
                }
            }
        }
    }

    private fun removeDeletedIdsFromResults(removedIds: Set<String>) {
        _uiState.update { st ->
            val res = st.result ?: return@update st
            val updatedExact = res.exactDuplicateGroups
                .map { g -> g.copy(items = g.items.filterNot { it.id in removedIds }) }
                .filter { it.items.size >= 2 }
            val updatedSimilar = res.similarPhotoGroups
                .map { g -> g.copy(items = g.items.filterNot { it.id in removedIds }) }
                .filter { it.items.size >= 2 }
            val updatedCorrupt = res.corruptedFiles.filterNot { it.item.id in removedIds }
            st.copy(
                result = res.copy(
                    exactDuplicateGroups = updatedExact,
                    similarPhotoGroups = updatedSimilar,
                    corruptedFiles = updatedCorrupt
                ),
                selectedDeleteIds = st.selectedDeleteIds - removedIds
            )
        }
    }

    private fun computeAutoSelection(
        res: MediaHealthScanResult,
        strategy: DuplicateSelectionStrategy,
        protectedBucketIds: Set<String>
    ): Set<String> {
        val dupSelected = DuplicateSelectionEngine.selectIdsToDelete(
            groups = res.exactDuplicateGroups + res.similarPhotoGroups,
            strategy = strategy,
            protectedBucketIds = protectedBucketIds
        )
        return dupSelected
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        fun factory(
            scanner: MediaHealthScanner,
            repository: MediaStoreRepository,
            recycleBinManager: RecycleBinManager,
            fileOps: GalleryFileOperations,
            settingsPreferences: AppSettingsPreferences,
            privacyLockManager: PrivacyLockManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MediaHealthScannerViewModel(
                    scanner = scanner,
                    repository = repository,
                    recycleBinManager = recycleBinManager,
                    fileOps = fileOps,
                    settingsPreferences = settingsPreferences,
                    privacyLockManager = privacyLockManager
                ) as T
            }
        }
    }
}
