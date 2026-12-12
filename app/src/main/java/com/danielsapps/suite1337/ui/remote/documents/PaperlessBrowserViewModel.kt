package com.danielsapps.suite1337.ui.remote.documents

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.documents.PaperlessCorrespondent
import com.danielsapps.suite1337.core.remote.documents.PaperlessDocument
import com.danielsapps.suite1337.core.remote.documents.PaperlessDocumentType
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.documents.PaperlessTag
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class PaperlessBrowserUiState(
    val isConfigured: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isDownloadingDocId: Int? = null,
    val searchQuery: String = "",
    val selectedCorrespondentId: Int? = null,
    val selectedDocTypeId: Int? = null,
    val selectedTagIds: Set<Int> = emptySet(),
    val documents: List<PaperlessDocument> = emptyList(),
    val totalCount: Int = 0,
    val nextPage: Int? = null,
    val tags: List<PaperlessTag> = emptyList(),
    val correspondents: List<PaperlessCorrespondent> = emptyList(),
    val documentTypes: List<PaperlessDocumentType> = emptyList(),
    val errorText: UiText? = null,
    val statusMessage: UiText? = null
)

class PaperlessBrowserViewModel(
    private val appContext: Context,
    private val apiClient: PaperlessNgxApiClient,
    private val serverConfigRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences
) : ViewModel() {

    private val _uiState = MutableStateFlow(PaperlessBrowserUiState())
    val uiState: StateFlow<PaperlessBrowserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.PAPERLESS_NGX)
            val configured = cfg.isActivelyConfigured(settingsPreferences.settingsState.value)
            _uiState.update { it.copy(isConfigured = configured) }
            if (configured) {
                loadCatalogsAndRefresh()
            }
        }
    }

    fun loadCatalogsAndRefresh() {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.PAPERLESS_NGX)
            val configured = cfg.isActivelyConfigured(settingsPreferences.settingsState.value)
            _uiState.update { it.copy(isConfigured = configured) }
            if (!configured) return@launch

            launch {
                runCatching { apiClient.fetchMetadataCatalogs() }.onSuccess { catalogs ->
                    _uiState.update {
                        it.copy(
                            tags = catalogs.tags,
                            correspondents = catalogs.correspondents,
                            documentTypes = catalogs.documentTypes
                        )
                    }
                }
            }
            refreshDocuments()
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun toggleTagFilter(tagId: Int) {
        _uiState.update { state ->
            val next = if (tagId in state.selectedTagIds) state.selectedTagIds - tagId else state.selectedTagIds + tagId
            state.copy(selectedTagIds = next)
        }
        refreshDocuments()
    }

    fun setCorrespondentFilter(id: Int?) {
        _uiState.update { it.copy(selectedCorrespondentId = id) }
        refreshDocuments()
    }

    fun setDocTypeFilter(id: Int?) {
        _uiState.update { it.copy(selectedDocTypeId = id) }
        refreshDocuments()
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                searchQuery = "",
                selectedCorrespondentId = null,
                selectedDocTypeId = null,
                selectedTagIds = emptySet()
            )
        }
        refreshDocuments()
    }

    fun refreshDocuments() {
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorText = null) }
            runCatching {
                apiClient.listDocuments(
                    query = state.searchQuery,
                    page = 1,
                    correspondentId = state.selectedCorrespondentId,
                    documentTypeId = state.selectedDocTypeId,
                    tagIds = state.selectedTagIds.toList()
                )
            }.onSuccess { page ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        documents = page.results,
                        totalCount = page.count,
                        nextPage = page.nextPage
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        val pageNum = state.nextPage ?: return
        if (state.isLoadingMore) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            runCatching {
                apiClient.listDocuments(
                    query = state.searchQuery,
                    page = pageNum,
                    correspondentId = state.selectedCorrespondentId,
                    documentTypeId = state.selectedDocTypeId,
                    tagIds = state.selectedTagIds.toList()
                )
            }.onSuccess { page ->
                _uiState.update {
                    val merged = (it.documents + page.results).distinctBy { d -> d.id }
                    it.copy(
                        isLoadingMore = false,
                        documents = merged,
                        totalCount = page.count,
                        nextPage = page.nextPage
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoadingMore = false, statusMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun openDocumentInPdfViewer(
        doc: PaperlessDocument,
        onReady: (File, String) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingDocId = doc.id,
                    statusMessage = UiText.StringResource(R.string.paperless_doc_opening)
                )
            }
            runCatching {
                apiClient.downloadDocumentToStaging(doc.id, doc.originalFileName)
            }.onSuccess { file ->
                _uiState.update { it.copy(isDownloadingDocId = null) }
                onReady(file, doc.title.ifBlank { doc.originalFileName })
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isDownloadingDocId = null, statusMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun stageUriForUpload(uri: Uri, onReady: (File, String) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val dir = File(appContext.cacheDir, "explorer_staging/paperless_up").apply { mkdirs() }
                val displayName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "document.pdf" } ?: "document.pdf"
                val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val target = File(dir, "up_${System.currentTimeMillis()}_$safeName")
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to read selected file.")
                input.use { s -> FileOutputStream(target).use { o -> s.copyTo(o) } }
                target to displayName
            }.onSuccess { (file, name) ->
                onReady(file, name)
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        fun factory(
            context: Context,
            apiClient: PaperlessNgxApiClient,
            serverConfigRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PaperlessBrowserViewModel(
                    appContext = context.applicationContext,
                    apiClient = apiClient,
                    serverConfigRepository = serverConfigRepository,
                    settingsPreferences = settingsPreferences
                ) as T
            }
        }
    }
}
