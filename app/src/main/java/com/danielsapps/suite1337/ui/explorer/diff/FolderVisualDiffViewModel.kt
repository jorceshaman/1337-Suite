package com.danielsapps.suite1337.ui.explorer.diff

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.explorer.diff.DiffEndpointSpec
import com.danielsapps.suite1337.core.explorer.diff.FolderDiffEntry
import com.danielsapps.suite1337.core.explorer.diff.FolderDiffSummary
import com.danielsapps.suite1337.core.explorer.diff.FolderVisualDiffEngine
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffActionDirection
import com.danielsapps.suite1337.core.explorer.diff.VisualDiffFilter
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FolderVisualDiffUiState(
    val left: DiffEndpointSpec,
    val right: DiffEndpointSpec,
    val summary: FolderDiffSummary = FolderDiffSummary(),
    val filter: VisualDiffFilter = VisualDiffFilter.ALL,
    val selectedPaths: Set<String> = emptySet(),
    val isScanning: Boolean = false,
    val isCopying: Boolean = false,
    val progressLabel: String = "",
    val statusMessage: UiText? = null,
    val errorText: UiText? = null
) {
    val filteredEntries: List<FolderDiffEntry>
        get() = when (filter) {
            VisualDiffFilter.ALL -> summary.entries
            VisualDiffFilter.ONLY_LEFT -> summary.entries.filter { it.status.name == "ONLY_LEFT" }
            VisualDiffFilter.ONLY_RIGHT -> summary.entries.filter { it.status.name == "ONLY_RIGHT" }
            VisualDiffFilter.MODIFIED -> summary.entries.filter { it.status.name == "MODIFIED" }
            VisualDiffFilter.IDENTICAL -> summary.entries.filter { it.status.name == "IDENTICAL" }
        }
}

class FolderVisualDiffViewModel(
    private val engine: FolderVisualDiffEngine,
    initialLeft: DiffEndpointSpec,
    initialRight: DiffEndpointSpec
) : ViewModel() {

    private val _uiState = MutableStateFlow(FolderVisualDiffUiState(left = initialLeft, right = initialRight))
    val uiState: StateFlow<FolderVisualDiffUiState> = _uiState.asStateFlow()

    init {
        if (initialLeft.path.isNotBlank() && initialRight.path.isNotBlank()) {
            runCompare()
        }
    }

    fun updateLeftPath(path: String) {
        _uiState.update {
            it.copy(left = it.left.copy(path = path.trim(), isArchive = isArchivePath(path)))
        }
    }

    fun updateRightPath(path: String) {
        _uiState.update {
            it.copy(right = it.right.copy(path = path.trim(), isArchive = isArchivePath(path)))
        }
    }

    fun swapSides() {
        _uiState.update { it.copy(left = it.right, right = it.left, selectedPaths = emptySet()) }
        runCompare()
    }

    fun setFilter(filter: VisualDiffFilter) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun toggleSelection(relativePath: String) {
        _uiState.update { state ->
            val next = state.selectedPaths.toMutableSet()
            if (!next.add(relativePath)) next.remove(relativePath)
            state.copy(selectedPaths = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPaths = emptySet()) }
    }

    fun runCompare() {
        val current = _uiState.value
        if (current.left.path.isBlank() || current.right.path.isBlank()) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.diff_select_both_hint)) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, errorText = null, selectedPaths = emptySet()) }
            runCatching {
                engine.compareEndpoints(
                    left = current.left,
                    right = current.right,
                    onProgress = { label -> _uiState.update { it.copy(progressLabel = label) } }
                )
            }.onSuccess { summary ->
                _uiState.update { it.copy(isScanning = false, summary = summary, progressLabel = "") }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isScanning = false, errorText = UserFriendlyErrorMapper.map(err), progressLabel = "")
                }
            }
        }
    }

    fun executeAction(direction: VisualDiffActionDirection) {
        val current = _uiState.value
        val targets = if (current.selectedPaths.isNotEmpty()) {
            current.summary.entries.filter { it.relativePath in current.selectedPaths }
        } else {
            current.filteredEntries
        }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCopying = true, errorText = null) }
            runCatching {
                engine.executeSelectiveCopy(current.left, current.right, targets, direction)
            }.onSuccess { res ->
                _uiState.update {
                    it.copy(
                        isCopying = false,
                        selectedPaths = emptySet(),
                        statusMessage = UiText.StringResource(
                            R.string.diff_copy_result,
                            res.copiedCount,
                            res.skippedCount,
                            res.failedCount
                        )
                    )
                }
                runCompare()
            }.onFailure { err ->
                _uiState.update { it.copy(isCopying = false, errorText = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun isArchivePath(path: String): Boolean =
        ArchiveFormatDetector.detectFormat(path.substringAfterLast('/')) != null

    companion object {
        fun factory(
            engine: FolderVisualDiffEngine,
            left: DiffEndpointSpec,
            right: DiffEndpointSpec
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                FolderVisualDiffViewModel(engine, left, right) as T
        }
    }
}
