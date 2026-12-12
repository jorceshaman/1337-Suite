package com.danielsapps.suite1337.ui.ai

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadScheduler
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class OnnxModelManagerUiState(
    val selectedFilter: LocalAiCapability? = null,
    val searchQuery: String = "",
    val allModels: List<LocalAiModelState> = emptyList(),
    val filteredModels: List<LocalAiModelState> = emptyList(),
    val availableCapabilities: Set<LocalAiCapability> = emptySet(),
    val downloadStatuses: Map<String, ModelDownloadStatus> = emptyMap(),
    val selectedModelIds: Set<String> = emptySet(),
    val settings: AppSettings = AppSettings(),
    val isImporting: Boolean = false,
    val statusMessage: UiText? = null
)

class OnnxModelManagerViewModel(
    private val appContext: Context,
    private val modelRepository: LocalAiModelRepository,
    private val settingsPreferences: AppSettingsPreferences,
    initialCapabilityFilter: LocalAiCapability? = null
) : ViewModel() {

    private val selectedFilter = MutableStateFlow(initialCapabilityFilter)
    private val searchQuery = MutableStateFlow("")
    private val selectedModelIds = MutableStateFlow<Set<String>>(emptySet())
    private val isImporting = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<UiText?>(null)

    private val downloadStatuses = OnnxModelDownloadScheduler
        .observeDownloadStatuses(appContext)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val uiState: StateFlow<OnnxModelManagerUiState> = combine(
        combine(
            selectedFilter,
            searchQuery,
            selectedModelIds,
            isImporting,
            statusMessage
        ) { filter, query, selectedIds, importing, msg ->
            ControlState(filter, query, selectedIds, importing, msg)
        },
        modelRepository.allModels,
        modelRepository.availableCapabilities,
        downloadStatuses,
        settingsPreferences.settingsState
    ) { ctrl, all, caps, downloads, settings ->
        val byCap = if (ctrl.filter == null) {
            all
        } else {
            all.filter { it.spec.supports(ctrl.filter) }
                .sortedWith(
                    compareByDescending<LocalAiModelState> { it.spec.ratingFor(ctrl.filter) }
                        .thenBy { !it.isInstalled }
                )
        }
        val tokens = ctrl.query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val filtered = if (tokens.isEmpty()) {
            byCap
        } else {
            byCap.filter { state ->
                val haystack = buildString {
                    append(state.spec.name).append(' ')
                    append(state.spec.description).append(' ')
                    append(state.spec.id).append(' ')
                    state.spec.capabilityRatings.keys.forEach {
                        append(it.name).append(' ').append(it.id).append(' ')
                    }
                }.lowercase()
                tokens.all { haystack.contains(it) }
            }
        }
        val downloadableIds = all.filter { !it.isInstalled && !it.spec.isBundled && it.spec.artifacts.isNotEmpty() }
            .mapTo(HashSet()) { it.spec.id }
        val validSelection = ctrl.selectedIds.filterTo(LinkedHashSet()) { it in downloadableIds }

        OnnxModelManagerUiState(
            selectedFilter = ctrl.filter,
            searchQuery = ctrl.query,
            allModels = all,
            filteredModels = filtered,
            availableCapabilities = caps,
            downloadStatuses = downloads,
            selectedModelIds = validSelection,
            settings = settings,
            isImporting = ctrl.importing,
            statusMessage = ctrl.msg
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        OnnxModelManagerUiState(selectedFilter = initialCapabilityFilter)
    )

    private data class ControlState(
        val filter: LocalAiCapability?,
        val query: String,
        val selectedIds: Set<String>,
        val importing: Boolean,
        val msg: UiText?
    )

    init {
        viewModelScope.launch {
            modelRepository.refreshInstalledModels()
        }
    }

    fun selectFilter(capability: LocalAiCapability?) {
        selectedFilter.value = capability
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun toggleSelectModel(modelId: String) {
        val current = selectedModelIds.value
        selectedModelIds.value = if (modelId in current) current - modelId else current + modelId
    }

    fun selectAllMissingInFilter() {
        val state = uiState.value
        val missingIds = state.filteredModels
            .filter { !it.isInstalled && !it.spec.isBundled && it.spec.artifacts.isNotEmpty() }
            .map { it.spec.id }
            .toSet()
        selectedModelIds.value = missingIds
    }

    fun clearModelSelection() {
        selectedModelIds.value = emptySet()
    }

    fun startDownload(modelId: String, forceMobileData: Boolean = false) {
        val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
        OnnxModelDownloadScheduler.enqueueDownload(
            context = appContext,
            modelId = modelId,
            allowMobileDataSetting = allowMobile,
            forceMobileDataOverride = forceMobileData
        )
        statusMessage.value = if (!allowMobile && !forceMobileData) {
            UiText.StringResource(R.string.onnx_mgr_msg_queued_wifi)
        } else {
            UiText.StringResource(R.string.onnx_mgr_msg_download_started)
        }
    }

    fun downloadSelectedModels(forceMobileData: Boolean = false) {
        val ids = uiState.value.selectedModelIds.toList()
        if (ids.isEmpty()) return
        enqueueBatch(ids, forceMobileData)
        selectedModelIds.value = emptySet()
    }

    fun downloadMissingForActiveCategory(forceMobileData: Boolean = false) {
        val ids = uiState.value.filteredModels
            .filter { !it.isInstalled && !it.spec.isBundled && it.spec.artifacts.isNotEmpty() }
            .map { it.spec.id }
        if (ids.isEmpty()) return
        enqueueBatch(ids, forceMobileData)
    }

    fun overrideAllWaitingOnMobileData() {
        val waitingIds = uiState.value.downloadStatuses.values
            .filter { it.state == WorkInfo.State.ENQUEUED }
            .map { it.modelId }
        if (waitingIds.isEmpty()) return
        enqueueBatch(waitingIds, forceMobileData = true)
    }

    private fun enqueueBatch(modelIds: List<String>, forceMobileData: Boolean) {
        val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
        OnnxModelDownloadScheduler.enqueueBatchDownloads(
            context = appContext,
            modelIds = modelIds,
            allowMobileDataSetting = allowMobile,
            forceMobileDataOverride = forceMobileData
        )
        statusMessage.value = if (!allowMobile && !forceMobileData) {
            UiText.StringResource(R.string.onnx_mgr_msg_batch_queued_wifi, modelIds.size)
        } else {
            UiText.StringResource(R.string.onnx_mgr_msg_batch_started, modelIds.size)
        }
    }

    fun cancelDownload(modelId: String) {
        OnnxModelDownloadScheduler.cancelDownload(appContext, modelId)
        statusMessage.value = UiText.StringResource(R.string.onnx_mgr_msg_download_cancelled)
    }

    fun cancelAllActiveDownloads() {
        OnnxModelDownloadScheduler.cancelAllDownloads(appContext)
        statusMessage.value = UiText.StringResource(R.string.onnx_mgr_msg_all_downloads_cancelled)
    }

    fun deleteModel(modelId: String, modelName: String) {
        viewModelScope.launch {
            modelRepository.deleteInstalledModel(modelId)
                .onSuccess {
                    statusMessage.value = UiText.StringResource(R.string.onnx_mgr_msg_deleted, modelName)
                }
                .onFailure { err ->
                    statusMessage.value = UserFriendlyErrorMapper.map(err)
                }
        }
    }

    fun importCustomModel(
        uri: Uri,
        name: String,
        description: String,
        capabilityRatings: Map<LocalAiCapability, Float>,
        scaleFactorOverride: Int? = null
    ) {
        viewModelScope.launch {
            isImporting.value = true
            statusMessage.value = UiText.StringResource(R.string.onnx_mgr_msg_importing)
            modelRepository.importCustomEnhancerModel(
                uri = uri,
                modelName = name,
                description = description,
                capabilityRatings = capabilityRatings,
                scaleFactorOverride = scaleFactorOverride
            ).onSuccess { (imported, report) ->
                statusMessage.value = UiText.StringResource(
                    R.string.onnx_mgr_msg_imported,
                    imported.spec.name,
                    report.diagnosticsSummary
                )
            }.onFailure { err ->
                statusMessage.value = UiText.StringResource(
                    R.string.onnx_mgr_msg_import_failed,
                    UserFriendlyErrorMapper.map(err)
                )
            }
            isImporting.value = false
        }
    }

    fun renameCustomModel(modelId: String, newName: String) {
        viewModelScope.launch {
            modelRepository.renameCustomModel(modelId, newName)
                .onSuccess {
                    statusMessage.value = UiText.StringResource(R.string.onnx_mgr_msg_renamed, newName)
                }
                .onFailure { err ->
                    statusMessage.value = UserFriendlyErrorMapper.map(err)
                }
        }
    }

    fun setAiModelSelectionAuto(auto: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setAiModelSelectionAuto(auto)
        }
    }

    fun setPreferredModelForCapability(capability: LocalAiCapability, modelId: String) {
        viewModelScope.launch {
            settingsPreferences.setAiModelSelectionAuto(false)
            settingsPreferences.setPreferredAiModelForCapability(capability.id, modelId)
            statusMessage.value = UiText.StringResource(
                R.string.onnx_mgr_msg_preferred_set,
                UiText.StringResource(capability.shortLabelRes)
            )
        }
    }

    fun setAllowMobileDataTransfers(allow: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setAllowMobileDataTransfers(allow)
        }
    }

    fun clearStatusMessage() {
        statusMessage.value = null
    }

    companion object {
        fun factory(
            context: Context,
            modelRepository: LocalAiModelRepository,
            settingsPreferences: AppSettingsPreferences,
            initialCapabilityFilter: LocalAiCapability? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return OnnxModelManagerViewModel(
                    appContext = context.applicationContext,
                    modelRepository = modelRepository,
                    settingsPreferences = settingsPreferences,
                    initialCapabilityFilter = initialCapabilityFilter
                ) as T
            }
        }
    }
}
