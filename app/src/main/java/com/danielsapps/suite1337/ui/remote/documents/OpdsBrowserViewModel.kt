package com.danielsapps.suite1337.ui.remote.documents

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.documents.OpdsAcquisitionLink
import com.danielsapps.suite1337.core.remote.documents.OpdsCatalogClient
import com.danielsapps.suite1337.core.remote.documents.OpdsEntry
import com.danielsapps.suite1337.core.remote.documents.OpdsFeed
import com.danielsapps.suite1337.core.remote.documents.OpdsTransferExecutor
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class OpdsBreadcrumb(
    val title: String,
    val url: String
)

data class OpdsBrowserUiState(
    val isConfigured: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isOpeningReader: Boolean = false,
    val currentFeed: OpdsFeed? = null,
    val breadcrumbs: List<OpdsBreadcrumb> = emptyList(),
    val searchQuery: String = "",
    val canSearch: Boolean = false,
    val selectedEntry: OpdsEntry? = null,
    val errorText: UiText? = null,
    val statusMessage: UiText? = null
)

class OpdsBrowserViewModel(
    private val appContext: Context,
    private val catalogClient: OpdsCatalogClient,
    private val serverConfigRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val remoteTransferQueue: RemoteTransferQueue
) : ViewModel() {

    private val _uiState = MutableStateFlow(OpdsBrowserUiState())
    val uiState: StateFlow<OpdsBrowserUiState> = _uiState.asStateFlow()

    init {
        loadRootCatalog()
    }

    fun loadRootCatalog() {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.OPDS)
            val configured = cfg.isActivelyConfigured(settingsPreferences.settingsState.value)
            _uiState.update { it.copy(isConfigured = configured) }
            if (!configured) return@launch

            _uiState.update { it.copy(isLoading = true, errorText = null, searchQuery = "") }
            runCatching { catalogClient.fetchRootFeed() }
                .onSuccess { feed ->
                    val crumb = OpdsBreadcrumb(
                        title = feed.title.ifBlank { appContext.getString(R.string.opds_home_breadcrumb) },
                        url = feed.selfUrl
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            currentFeed = feed,
                            breadcrumbs = listOf(crumb),
                            canSearch = feed.searchUrlTemplate != null || feed.openSearchDescriptionUrl != null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun openNavigationEntry(entry: OpdsEntry) {
        val href = entry.navigationHref ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorText = null) }
            runCatching { catalogClient.fetchFeed(href) }
                .onSuccess { feed ->
                    _uiState.update { state ->
                        val nextBreadcrumbs = state.breadcrumbs + OpdsBreadcrumb(
                            title = entry.title.ifBlank { feed.title },
                            url = href
                        )
                        state.copy(
                            isLoading = false,
                            currentFeed = feed,
                            breadcrumbs = nextBreadcrumbs,
                            canSearch = feed.searchUrlTemplate != null ||
                                feed.openSearchDescriptionUrl != null ||
                                state.canSearch
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun navigateToBreadcrumb(index: Int) {
        val crumbs = _uiState.value.breadcrumbs
        if (index !in crumbs.indices) return
        if (index == 0) {
            loadRootCatalog()
            return
        }
        val target = crumbs[index]
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorText = null) }
            runCatching { catalogClient.fetchFeed(target.url) }
                .onSuccess { feed ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            currentFeed = feed,
                            breadcrumbs = crumbs.take(index + 1)
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun navigateUp(): Boolean {
        val crumbs = _uiState.value.breadcrumbs
        if (crumbs.size <= 1) return false
        navigateToBreadcrumb(crumbs.lastIndex - 1)
        return true
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun runSearch() {
        val query = _uiState.value.searchQuery.trim()
        val feed = _uiState.value.currentFeed ?: return
        if (query.isEmpty()) {
            loadRootCatalog()
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorText = null) }
            runCatching { catalogClient.search(feed, query) }
                .onSuccess { results ->
                    _uiState.update { state ->
                        state.copy(
                            isLoading = false,
                            currentFeed = results,
                            breadcrumbs = state.breadcrumbs.take(1) + OpdsBreadcrumb(query, results.selfUrl)
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun loadNextPage() {
        val feed = _uiState.value.currentFeed ?: return
        val nextUrl = feed.nextPageUrl ?: return
        if (_uiState.value.isLoadingMore) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            runCatching { catalogClient.fetchFeed(nextUrl) }
                .onSuccess { nextFeed ->
                    _uiState.update { state ->
                        val merged = ((state.currentFeed?.entries.orEmpty()) + nextFeed.entries)
                            .distinctBy { it.id }
                        state.copy(
                            isLoadingMore = false,
                            currentFeed = nextFeed.copy(entries = merged)
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(isLoadingMore = false, statusMessage = UserFriendlyErrorMapper.map(err))
                    }
                }
        }
    }

    fun selectEntry(entry: OpdsEntry?) {
        _uiState.update { it.copy(selectedEntry = entry) }
    }

    fun readNow(
        entry: OpdsEntry,
        link: OpdsAcquisitionLink,
        onFileReady: (File, String, OpdsAcquisitionLink) -> Unit
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isOpeningReader = true,
                    selectedEntry = null,
                    statusMessage = UiText.StringResource(R.string.opds_opening_reader, entry.title)
                )
            }
            runCatching {
                catalogClient.downloadToStagingForReader(entry.title, link)
            }.onSuccess { file ->
                _uiState.update { it.copy(isOpeningReader = false) }
                onFileReady(file, "${entry.title}.${link.format.extension}", link)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isOpeningReader = false, statusMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun downloadOffline(entry: OpdsEntry, link: OpdsAcquisitionLink) {
        viewModelScope.launch {
            val outcome = remoteTransferQueue.enqueueTransfer(
                RemoteTransferRequest(
                    serviceId = RemoteServiceId.OPDS,
                    direction = RemoteTransferDirection.DOWNLOAD,
                    title = appContext.getString(R.string.opds_transfer_title, entry.title),
                    localUriOrPath = appContext.cacheDir.absolutePath,
                    remotePath = "${OpdsTransferExecutor.OPDS_TRANSFER_PREFIX}${link.href}",
                    mimeType = link.format.mimeType,
                    totalBytes = 0L
                )
            )
            val msg = when (outcome) {
                is TransferEnqueueOutcome.Enqueued -> UiText.StringResource(
                    R.string.opds_download_queued,
                    entry.title,
                    link.format.label
                )
                is TransferEnqueueOutcome.Rejected -> UiText.DynamicString(outcome.reason)
            }
            _uiState.update { it.copy(selectedEntry = null, statusMessage = msg) }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        fun factory(
            context: Context,
            catalogClient: OpdsCatalogClient,
            serverConfigRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences,
            remoteTransferQueue: RemoteTransferQueue
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return OpdsBrowserViewModel(
                    appContext = context.applicationContext,
                    catalogClient = catalogClient,
                    serverConfigRepository = serverConfigRepository,
                    settingsPreferences = settingsPreferences,
                    remoteTransferQueue = remoteTransferQueue
                ) as T
            }
        }
    }
}
