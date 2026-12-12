package com.danielsapps.suite1337.ui.image

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.ImageTargetPlan
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.TargetSizeCalculator
import com.danielsapps.suite1337.core.share.ShareMediaKind
import com.danielsapps.suite1337.core.share.SharePlatformPreset
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

enum class BatchImageTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    CONVERT_COMPRESS(R.string.batch_img_tab_convert, "Convert & Compress"),
    FRAME_ASPECT(R.string.batch_img_tab_frame, "Rotate & Aspect"),
    STRIP_EXIF(R.string.batch_img_tab_strip, "Strip EXIF")
}

data class SelectedImageItem(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long? = null
)

data class BatchImageUiState(
    val activeTab: BatchImageTab = BatchImageTab.CONVERT_COMPRESS,
    val selectedImages: List<SelectedImageItem> = emptyList(),
    val selectedPlatformPreset: SharePlatformPreset = SharePlatformPreset.NONE_CUSTOM,
    val useTargetSizeMode: Boolean = false,
    val targetSizeUnitKb: Boolean = true,
    val targetSizeInput: String = "",
    val outputFormat: ImageOutputFormat = ImageOutputFormat.WEBP,
    val quality: Int = 85,
    val maxDimensionPx: Int? = null,
    val stripExif: Boolean = true,
    val rotationDegrees: Int = 0,
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
    val blurBackground: Boolean = true,
    val errorMessage: UiText? = null
) {
    val parsedTargetSizeBytes: Long?
        get() {
            if (!useTargetSizeMode) return null
            val num = targetSizeInput.trim().toDoubleOrNull()?.takeIf { it > 0.0 } ?: return null
            val bytes = if (targetSizeUnitKb) (num * 1024.0).toLong() else (num * 1024.0 * 1024.0).toLong()
            return bytes.takeIf { it >= 8 * 1024L }
        }

    val imageTargetPlan: ImageTargetPlan?
        get() {
            val targetBytes = parsedTargetSizeBytes ?: return null
            val firstSize = selectedImages.firstOrNull()?.sizeBytes
            return TargetSizeCalculator.calculateImagePlan(
                sourceFileSizeBytes = firstSize,
                sourceWidthPx = null,
                sourceHeightPx = null,
                targetMaxBytes = targetBytes,
                outputFormat = outputFormat,
                requestedMaxDimensionPx = maxDimensionPx,
                hasFormatOrExifChange = stripExif
            )
        }
}

class BatchImageViewModel(
    private val storage: ScopedMediaStorage,
    private val onEnqueueBatch: (batchTitle: String, items: List<Pair<String, MediaJob>>) -> Unit,
    defaultImageFormat: ImageOutputFormat = ImageOutputFormat.WEBP
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        BatchImageUiState(outputFormat = defaultImageFormat)
    )
    val uiState: StateFlow<BatchImageUiState> = _uiState.asStateFlow()

    fun setTab(tab: BatchImageTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
    }

    fun applyPlatformPreset(preset: SharePlatformPreset) {
        _uiState.update { s ->
            val maxBytes = preset.maxBytesFor(ShareMediaKind.IMAGE, false)
            val useKb = maxBytes != null && maxBytes < 1024L * 1024L
            val str = maxBytes?.let { b ->
                if (useKb) (b / 1024L).toString()
                else {
                    val mb = b / (1024.0 * 1024.0)
                    if (mb % 1.0 == 0.0) mb.toInt().toString() else String.format(Locale.US, "%.1f", mb)
                }
            }.orEmpty()
            s.copy(
                selectedPlatformPreset = preset,
                useTargetSizeMode = maxBytes != null,
                targetSizeUnitKb = useKb,
                targetSizeInput = str,
                outputFormat = if (preset.id == SharePlatformPreset.NONE_CUSTOM.id) s.outputFormat else preset.imageFormat,
                maxDimensionPx = preset.maxImageDimensionPx ?: s.maxDimensionPx,
                aspectRatio = if (preset.preferredAspectRatio != AspectRatioPreset.ORIGINAL) preset.preferredAspectRatio else s.aspectRatio
            )
        }
    }

    fun setUseTargetSizeMode(enabled: Boolean) {
        _uiState.update { it.copy(useTargetSizeMode = enabled) }
    }

    fun setTargetSizeUnitKb(isKb: Boolean) {
        _uiState.update { it.copy(targetSizeUnitKb = isKb) }
    }

    fun setTargetSizeInput(raw: String) {
        _uiState.update { it.copy(targetSizeInput = raw) }
    }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val newItems = uris.map { uri ->
            storage.tryTakePersistableReadPermission(uri)
            SelectedImageItem(
                uri = uri,
                displayName = storage.resolveDisplayName(uri),
                sizeBytes = storage.resolveFileSizeBytes(uri)
            )
        }
        _uiState.update { state ->
            val existingUris = state.selectedImages.map { it.uri }.toSet()
            val merged = state.selectedImages + newItems.filterNot { it.uri in existingUris }
            state.copy(selectedImages = merged, errorMessage = null)
        }
    }

    fun removeImage(uri: Uri) {
        _uiState.update { state ->
            state.copy(selectedImages = state.selectedImages.filterNot { it.uri == uri })
        }
    }

    fun clearImages() {
        _uiState.update { it.copy(selectedImages = emptyList(), errorMessage = null) }
    }

    fun setOutputFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(outputFormat = format) }
    }

    fun setQuality(quality: Int) {
        _uiState.update { it.copy(quality = quality.coerceIn(10, 100)) }
    }

    fun setMaxDimension(maxDim: Int?) {
        _uiState.update { it.copy(maxDimensionPx = maxDim) }
    }

    fun setStripExif(strip: Boolean) {
        _uiState.update { it.copy(stripExif = strip) }
    }

    fun rotateClockwise90() {
        _uiState.update { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }
    }

    fun setAspectRatio(preset: AspectRatioPreset) {
        _uiState.update { it.copy(aspectRatio = preset) }
    }

    fun setBlurBackground(enabled: Boolean) {
        _uiState.update { it.copy(blurBackground = enabled) }
    }

    fun enqueueSelectedBatch(): Boolean {
        val state = _uiState.value
        if (state.selectedImages.isEmpty()) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.batch_img_err_none)) }
            return false
        }

        val targetBytes = state.parsedTargetSizeBytes
        val formatLabel = storage.getString(state.outputFormat.labelRes)

        val jobs: List<Pair<String, MediaJob>> = state.selectedImages.map { item ->
            val job: MediaJob = when (state.activeTab) {
                BatchImageTab.CONVERT_COMPRESS -> {
                    if (state.maxDimensionPx != null || targetBytes != null) {
                        MediaJob.CompressImage(
                            inputUri = item.uri,
                            outputFormat = state.outputFormat,
                            quality = state.quality,
                            maxDimensionPx = state.maxDimensionPx,
                            targetSizeBytes = targetBytes,
                            stripExif = state.stripExif,
                            summaryTitle = storage.getString(R.string.batch_img_job_compress, item.displayName)
                        )
                    } else {
                        MediaJob.ConvertImage(
                            inputUri = item.uri,
                            outputFormat = state.outputFormat,
                            quality = state.quality,
                            stripExif = state.stripExif,
                            summaryTitle = storage.getString(
                                R.string.batch_img_job_convert,
                                item.displayName,
                                formatLabel
                            )
                        )
                    }
                }

                BatchImageTab.FRAME_ASPECT -> MediaJob.FrameImage(
                    inputUri = item.uri,
                    rotationDegrees = state.rotationDegrees,
                    aspectRatioPreset = state.aspectRatio,
                    blurBackgroundRadius = if (state.blurBackground) 25 else 0,
                    outputFormat = state.outputFormat,
                    quality = state.quality,
                    stripExif = state.stripExif,
                    summaryTitle = storage.getString(R.string.batch_img_job_frame, item.displayName)
                )

                BatchImageTab.STRIP_EXIF -> MediaJob.StripExif(
                    inputUri = item.uri,
                    summaryTitle = storage.getString(R.string.batch_img_job_strip, item.displayName)
                )
            }
            item.displayName to job
        }

        val count = jobs.size
        val batchTitle = when (state.activeTab) {
            BatchImageTab.CONVERT_COMPRESS -> storage.getQuantityString(
                R.plurals.batch_img_title_convert,
                count,
                count,
                formatLabel
            )
            BatchImageTab.FRAME_ASPECT -> storage.getQuantityString(
                R.plurals.batch_img_title_frame,
                count,
                count
            )
            BatchImageTab.STRIP_EXIF -> storage.getQuantityString(
                R.plurals.batch_img_title_strip,
                count,
                count
            )
        }

        onEnqueueBatch(batchTitle, jobs)
        return true
    }

    companion object {
        fun factory(
            storage: ScopedMediaStorage,
            onEnqueueBatch: (batchTitle: String, items: List<Pair<String, MediaJob>>) -> Unit,
            defaultImageFormat: ImageOutputFormat = ImageOutputFormat.WEBP
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BatchImageViewModel(storage, onEnqueueBatch, defaultImageFormat) as T
            }
        }
    }
}
