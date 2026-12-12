package com.danielsapps.suite1337.ui.explorer.tools

import android.content.Context
import android.media.MediaScannerConnection
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.tools.BatchRenamePlan
import com.danielsapps.suite1337.core.explorer.tools.BatchRenamePreset
import com.danielsapps.suite1337.core.explorer.tools.BatchRenamePresetCodec
import com.danielsapps.suite1337.core.explorer.tools.BatchRenameSpec
import com.danielsapps.suite1337.core.explorer.tools.BatchRenameStudioEngine
import com.danielsapps.suite1337.core.explorer.tools.ProbedFileMetadata
import com.danielsapps.suite1337.core.explorer.tools.RenameCaseTransform
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.ExplorerRenameBatchEntity
import com.danielsapps.suite1337.data.local.ExplorerRenameHistoryDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ExplorerBatchRenameUiState(
    val mountId: String = "",
    val parentPath: String = "/",
    val sourceNodes: List<ExplorerNode> = emptyList(),
    val spec: BatchRenameSpec = BatchRenameSpec(),
    val plan: BatchRenamePlan = BatchRenamePlan(emptyList()),
    val presets: List<BatchRenamePreset> = emptyList(),
    val history: List<ExplorerRenameBatchEntity> = emptyList(),
    val latestUndoableBatch: ExplorerRenameBatchEntity? = null,
    val isLoading: Boolean = false,
    val isProbingMetadata: Boolean = false,
    val isApplying: Boolean = false,
    val message: UiText? = null,
    val isError: Boolean = false
)

class ExplorerBatchRenameViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    private val historyDao: ExplorerRenameHistoryDao,
    private val mediaStoreRepository: MediaStoreRepository?,
    private val initialMountId: String,
    private val initialParentPath: String,
    private val selectedPaths: Set<String>
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ExplorerBatchRenameUiState(
            mountId = initialMountId,
            parentPath = initialParentPath
        )
    )
    val uiState: StateFlow<ExplorerBatchRenameUiState> = _uiState.asStateFlow()

    private val metadataProber = BatchRenameStudioEngine.MetadataProber()
    private var existingSiblingNames: Set<String> = emptySet()
    private var metadataByPath: Map<String, ProbedFileMetadata> = emptyMap()
    private var probeJob: Job? = null

    init {
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collectLatest { settings ->
                _uiState.update { it.copy(presets = BatchRenamePresetCodec.parse(settings.renamePresetsRaw)) }
            }
        }
        viewModelScope.launch {
            historyDao.observeRecentBatches(30).collectLatest { batches ->
                val latestForFolder = batches.firstOrNull {
                    !it.isUndone &&
                        it.mountId == _uiState.value.mountId &&
                        it.parentPath == ExplorerPathUtils.normalizePath(_uiState.value.parentPath)
                }
                _uiState.update { it.copy(history = batches, latestUndoableBatch = latestForFolder) }
            }
        }
        reloadFolder()
    }

    fun reloadFolder() {
        val mId = _uiState.value.mountId.ifBlank { MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
        val pPath = _uiState.value.parentPath.ifBlank {
            mountRegistry.getMount(mId)?.rootPath ?: "/"
        }
        _uiState.update { it.copy(mountId = mId, parentPath = pPath, isLoading = true) }
        viewModelScope.launch {
            val fs = mountRegistry.getFileSystem(mId)
            val listed = withContext(Dispatchers.IO) {
                if (fs == null) emptyList()
                else runCatching { fs.listDirectory(pPath, includeHidden = true) }.getOrDefault(emptyList())
            }
            existingSiblingNames = listed.mapTo(HashSet()) { it.name }
            val chosen = if (selectedPaths.isNotEmpty()) {
                listed.filter { it.path in selectedPaths }
            } else {
                listed.filter { it.isFile }
            }.sortedBy { it.name.lowercase() }

            _uiState.update {
                it.copy(
                    sourceNodes = chosen,
                    isLoading = false
                )
            }
            recomputePlanAndProbeIfNeeded()
        }
    }

    fun updateSpec(transform: (BatchRenameSpec) -> BatchRenameSpec) {
        _uiState.update { it.copy(spec = transform(it.spec)) }
        recomputePlanAndProbeIfNeeded()
    }

    fun insertToken(token: String) {
        updateSpec { spec ->
            spec.copy(template = spec.template + token)
        }
    }

    fun resetRules() {
        updateSpec { BatchRenameSpec() }
    }

    fun applyPreset(preset: BatchRenamePreset) {
        updateSpec { preset.spec }
    }

    fun savePreset(name: String) {
        val cleanName = name.trim().takeIf { it.isNotEmpty() } ?: return
        val newPreset = BatchRenamePreset(name = cleanName, spec = _uiState.value.spec)
        val updated = _uiState.value.presets + newPreset
        viewModelScope.launch {
            settingsPreferences.setRenamePresetsRaw(BatchRenamePresetCodec.serialize(updated))
        }
    }

    fun deletePreset(presetId: String) {
        val updated = _uiState.value.presets.filterNot { it.id == presetId }
        viewModelScope.launch {
            settingsPreferences.setRenamePresetsRaw(BatchRenamePresetCodec.serialize(updated))
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null, isError = false) }
    }

    private fun recomputePlanAndProbeIfNeeded() {
        val snapshot = _uiState.value
        val quickPlan = BatchRenameStudioEngine.computePlan(
            nodes = snapshot.sourceNodes,
            spec = snapshot.spec,
            existingSiblingNames = existingSiblingNames,
            metadataByPath = metadataByPath
        )
        _uiState.update { it.copy(plan = quickPlan) }

        val needed = snapshot.spec.referencedMetadataTokens
        probeJob?.cancel()
        if (needed.isEmpty() || snapshot.sourceNodes.isEmpty()) {
            _uiState.update { it.copy(isProbingMetadata = false) }
            return
        }
        val fs = mountRegistry.getFileSystem(snapshot.mountId) ?: return
        probeJob = viewModelScope.launch {
            _uiState.update { it.copy(isProbingMetadata = true) }
            val updatedMeta = HashMap<String, ProbedFileMetadata>(metadataByPath)
            for (node in snapshot.sourceNodes) {
                updatedMeta[node.path] = metadataProber.probeIfNeeded(fs, node, needed)
            }
            metadataByPath = updatedMeta
            val refreshedPlan = BatchRenameStudioEngine.computePlan(
                nodes = _uiState.value.sourceNodes,
                spec = _uiState.value.spec,
                existingSiblingNames = existingSiblingNames,
                metadataByPath = metadataByPath
            )
            _uiState.update { it.copy(plan = refreshedPlan, isProbingMetadata = false) }
        }
    }

    fun applyRename() {
        val snapshot = _uiState.value
        if (!snapshot.plan.canApply || snapshot.isApplying) return
        val fs = mountRegistry.getFileSystem(snapshot.mountId) ?: return
        _uiState.update { it.copy(isApplying = true, message = null, isError = false) }
        viewModelScope.launch {
            val res = runCatching {
                BatchRenameStudioEngine.executeBatchRename(
                    fs = fs,
                    parentPath = snapshot.parentPath,
                    plan = snapshot.plan,
                    historyDao = historyDao,
                    summaryLabel = snapshot.spec.template.ifBlank { snapshot.spec.findPattern }
                )
            }
            res.fold(
                onSuccess = { applied ->
                    if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && applied.renamedCount > 0) {
                        runCatching {
                            val paths = snapshot.plan.items.flatMap { listOf(it.node.path, ExplorerPathUtils.joinPath(snapshot.parentPath, it.proposedName)) }
                            MediaScannerConnection.scanFile(appContext, paths.toTypedArray(), null, null)
                        }
                        mediaStoreRepository?.refresh()
                    }
                    _uiState.update {
                        it.copy(
                            isApplying = false,
                            message = UiText.StringResource(R.string.batch_rename_studio_applied_msg, applied.renamedCount),
                            isError = applied.failures.isNotEmpty()
                        )
                    }
                    reloadFolder()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(isApplying = false, message = UserFriendlyErrorMapper.map(err), isError = true)
                    }
                }
            )
        }
    }

    fun undoBatch(batchId: String) {
        viewModelScope.launch {
            val batch = withContext(Dispatchers.IO) { historyDao.getBatchById(batchId) } ?: return@launch
            val fs = mountRegistry.getFileSystem(batch.mountId) ?: return@launch
            _uiState.update { it.copy(isApplying = true) }
            val result = BatchRenameStudioEngine.undoBatch(fs, batchId, historyDao)
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && result.renamedCount > 0) {
                mediaStoreRepository?.refresh()
            }
            _uiState.update {
                it.copy(
                    isApplying = false,
                    message = UiText.StringResource(R.string.batch_rename_studio_undone_msg, result.renamedCount),
                    isError = result.failures.isNotEmpty()
                )
            }
            reloadFolder()
        }
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            settingsPreferences: AppSettingsPreferences,
            historyDao: ExplorerRenameHistoryDao,
            mediaStoreRepository: MediaStoreRepository?,
            mountId: String,
            parentPath: String,
            selectedPaths: Set<String>
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ExplorerBatchRenameViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    settingsPreferences = settingsPreferences,
                    historyDao = historyDao,
                    mediaStoreRepository = mediaStoreRepository,
                    initialMountId = mountId,
                    initialParentPath = parentPath,
                    selectedPaths = selectedPaths
                ) as T
        }
    }
}
