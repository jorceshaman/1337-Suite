package com.danielsapps.suite1337.ui.inspector

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class InspectorUiState(
    val isLoading: Boolean = false,
    val metadata: MediaMetadataInfo? = null,
    val errorMessage: UiText? = null,
    val stripProgress: MediaProgress? = null
)

class InspectorViewModel(
    private val inspector: MediaInspector,
    private val mediaEngine: MediaEngine,
    private val storage: ScopedMediaStorage
) : ViewModel() {

    private val _uiState = MutableStateFlow(InspectorUiState())
    val uiState: StateFlow<InspectorUiState> = _uiState.asStateFlow()

    private var stripJob: Job? = null

    fun inspectUri(uri: Uri) {
        storage.tryTakePersistableReadPermission(uri)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, stripProgress = null) }
            runCatching { inspector.inspect(uri) }
                .onSuccess { info ->
                    _uiState.update { it.copy(isLoading = false, metadata = info, errorMessage = null) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                }
        }
    }

    fun stripPrivacyMetadata() {
        val meta = _uiState.value.metadata ?: return
        if (!meta.isImage) return
        stripJob?.cancel()
        stripJob = viewModelScope.launch {
            val job = MediaJob.StripExif(
                inputUri = meta.uri,
                summaryTitle = storage.getString(R.string.inspector_job_strip_exif, meta.fileName)
            )
            mediaEngine.execute(job).collect { progress ->
                _uiState.update { it.copy(stripProgress = progress) }
            }
        }
    }

    fun cancelStrip() {
        stripJob?.cancel()
        stripJob = null
        _uiState.update { it.copy(stripProgress = null) }
    }

    fun dismissStripProgress() {
        _uiState.update { it.copy(stripProgress = null) }
    }

    companion object {
        fun factory(
            inspector: MediaInspector,
            mediaEngine: MediaEngine,
            storage: ScopedMediaStorage
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return InspectorViewModel(inspector, mediaEngine, storage) as T
                }
            }
    }
}
