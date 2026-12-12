package com.danielsapps.suite1337.ui.repair

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMagicSniffer
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.RepairMediaMode
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RepairCategoryTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    VIDEO(R.string.repair_tab_video, "Video Repair"),
    PHOTO(R.string.repair_tab_photo, "Photo Rescue"),
    AUDIO(R.string.repair_tab_audio, "Audio Repair")
}

data class MediaRepairUiState(
    val activeTab: RepairCategoryTab = RepairCategoryTab.VIDEO,
    val selectedUri: Uri? = null,
    val selectedDisplayName: String = "",
    val selectedSizeBytes: Long? = null,
    val sniffedSummary: UiText? = null,
    val isZeroByte: Boolean = false,
    val mode: RepairMediaMode = RepairMediaMode.AUTO_DETECT,
    val referenceVideoUri: Uri? = null,
    val referenceDisplayName: String = "",
    val progress: MediaProgress? = null,
    val errorMessage: UiText? = null
) {
    val formattedSize: UiText
        get() = selectedSizeBytes?.let { UiText.DynamicString(MediaMetadataInfo.formatBytes(it)) }
            ?: UiText.StringResource(R.string.repair_unknown_size)
}

class MediaRepairViewModel(
    private val mediaEngine: MediaEngine,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit
) : ViewModel() {

    private val _uiState = MutableStateFlow(MediaRepairUiState())
    val uiState: StateFlow<MediaRepairUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    fun setTab(tab: RepairCategoryTab) {
        val defaultMode = when (tab) {
            RepairCategoryTab.VIDEO -> RepairMediaMode.VIDEO_QUICK_REMUX
            RepairCategoryTab.PHOTO -> RepairMediaMode.IMAGE_REPAIR
            RepairCategoryTab.AUDIO -> RepairMediaMode.AUDIO_MP3_XING
        }
        _uiState.update { it.copy(activeTab = tab, mode = defaultMode, errorMessage = null) }
    }

    fun setMode(mode: RepairMediaMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun selectBrokenFile(uri: Uri) {
        storage.tryTakePersistableReadPermission(uri)
        viewModelScope.launch {
            val name = storage.resolveDisplayName(uri)
            val size = storage.resolveFileSizeBytes(uri)
            val isZero = size != null && size <= 0L

            val sniff = withContext(Dispatchers.IO) {
                runCatching {
                    storage.openInputStream(uri)?.use { MediaMagicSniffer.sniffStream(it) }
                }.getOrNull()
            }

            val detectedTab = when {
                sniff?.isImage == true -> RepairCategoryTab.PHOTO
                sniff?.isAudio == true -> RepairCategoryTab.AUDIO
                else -> {
                    val ext = storage.resolveExtension(uri, "")
                    when (ext) {
                        in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "bmp", "tif", "tiff") ->
                            RepairCategoryTab.PHOTO
                        in setOf("mp3", "wav", "m4a", "aac", "ogg", "opus", "flac") ->
                            RepairCategoryTab.AUDIO
                        else -> RepairCategoryTab.VIDEO
                    }
                }
            }
            val suggestedMode = when (detectedTab) {
                RepairCategoryTab.PHOTO -> RepairMediaMode.IMAGE_REPAIR
                RepairCategoryTab.AUDIO -> when (sniff?.detectedExtension ?: storage.resolveExtension(uri, "")) {
                    "mp3" -> RepairMediaMode.AUDIO_MP3_XING
                    "wav" -> RepairMediaMode.AUDIO_UNFINALIZED_WAV
                    else -> RepairMediaMode.AUDIO_DEEP_SALVAGE
                }
                RepairCategoryTab.VIDEO -> RepairMediaMode.AUTO_DETECT
            }

            val summary = when {
                isZero -> UiText.StringResource(R.string.repair_summary_zero_byte)
                sniff?.detectedExtension != null -> UiText.StringResource(
                    R.string.repair_summary_detected,
                    sniff.labelUiText,
                    sniff.detectedExtension
                )
                else -> UiText.StringResource(R.string.repair_summary_unrecognized)
            }

            _uiState.update {
                it.copy(
                    activeTab = detectedTab,
                    selectedUri = uri,
                    selectedDisplayName = name,
                    selectedSizeBytes = size,
                    sniffedSummary = summary,
                    isZeroByte = isZero,
                    mode = suggestedMode,
                    progress = null,
                    errorMessage = if (isZero) {
                        UiText.StringResource(R.string.repair_summary_zero_byte)
                    } else null
                )
            }
        }
    }

    fun selectReferenceVideo(uri: Uri) {
        storage.tryTakePersistableReadPermission(uri)
        val name = storage.resolveDisplayName(uri)
        _uiState.update { it.copy(referenceVideoUri = uri, referenceDisplayName = name, errorMessage = null) }
    }

    private fun buildJob(): MediaJob.RepairMedia? {
        val s = _uiState.value
        val input = s.selectedUri ?: return null
        if (s.isZeroByte) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.repair_err_zero_byte)) }
            return null
        }
        if (s.mode == RepairMediaMode.VIDEO_UNFINALIZED_MP4 && s.referenceVideoUri == null) {
            _uiState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.repair_err_need_reference))
            }
            return null
        }
        return MediaJob.RepairMedia(
            inputUri = input,
            mode = s.mode,
            referenceVideoUri = s.referenceVideoUri,
            summaryTitle = storage.getString(R.string.repair_job_title, s.selectedDisplayName)
        )
    }

    fun startRepair() {
        val job = buildJob() ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            mediaEngine.execute(job).collect { p ->
                _uiState.update { it.copy(progress = p) }
            }
        }
    }

    fun enqueueRepair() {
        val job = buildJob() ?: return
        onEnqueueBackgroundJob(job)
    }

    fun cancelRepair() {
        activeJob?.cancel()
        activeJob = null
        _uiState.update { it.copy(progress = null) }
    }

    fun dismissProgress() {
        _uiState.update { it.copy(progress = null) }
    }

    companion object {
        fun factory(
            mediaEngine: MediaEngine,
            storage: ScopedMediaStorage,
            onEnqueueBackgroundJob: (MediaJob) -> Unit
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MediaRepairViewModel(mediaEngine, storage, onEnqueueBackgroundJob) as T
            }
        }
    }
}
