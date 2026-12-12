package com.danielsapps.suite1337.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.AppTopBar
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.PhotoBorderStyle
import com.danielsapps.suite1337.core.media.PhotoWatermarkMode
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.media.photo.WatermarkBorderProcessor
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BatchWatermarkUiState(
    val selectedPhotos: List<StitchPhotoEntry> = emptyList(),
    val watermarkMode: PhotoWatermarkMode = PhotoWatermarkMode.TEXT,
    val watermarkText: String = "",
    val logoUri: Uri? = null,
    val logoName: String? = null,
    val detectedExifStamp: String = "",
    val position: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val opacity: Float = 0.85f,
    val scaleFraction: Float = 0.20f,
    val watermarkColorArgb: Int = 0xFFFFFFFF.toInt(),
    val borderStyle: PhotoBorderStyle = PhotoBorderStyle.POLAROID,
    val borderWidthPercent: Int = 8,
    val borderColorArgb: Int = 0xFFFFFFFF.toInt(),
    val polaroidCaption: String = "",
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 92,
    val stripExif: Boolean = false,
    val previewBitmap: Bitmap? = null,
    val isRunning: Boolean = false,
    val progressPercent: Int = 0,
    val progressStatus: UiText? = null,
    val exportedUris: List<Uri> = emptyList(),
    val errorMessage: UiText? = null
)

class BatchWatermarkBorderViewModel(
    private val router: MediaJobRouter,
    private val processor: WatermarkBorderProcessor,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBatch: (batchTitle: String, items: List<Pair<String, MediaJob>>) -> Unit,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        BatchWatermarkUiState(watermarkText = storage.getString(R.string.wm_border_default_text))
    )
    val uiState: StateFlow<BatchWatermarkUiState> = _uiState.asStateFlow()

    private var cachedBaseUri: Uri? = null
    private var cachedBaseBitmap: Bitmap? = null
    private var cachedLogoUri: Uri? = null
    private var cachedLogoBitmap: Bitmap? = null
    private var previewJob: Job? = null
    private var runJob: Job? = null

    fun addPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                uris.map { StitchPhotoEntry(it, storage.resolveDisplayName(it)) }
            }
            _uiState.update { state ->
                val existing = state.selectedPhotos.map { it.uri }.toSet()
                state.copy(
                    selectedPhotos = state.selectedPhotos + entries.filterNot { it.uri in existing },
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
            refreshPreview()
        }
    }

    fun removePhoto(uri: Uri) {
        _uiState.update { state ->
            state.copy(
                selectedPhotos = state.selectedPhotos.filterNot { it.uri == uri },
                exportedUris = emptyList()
            )
        }
        refreshPreview()
    }

    fun clearPhotos() {
        cachedBaseUri = null
        cachedBaseBitmap = null
        _uiState.update {
            it.copy(
                selectedPhotos = emptyList(),
                previewBitmap = null,
                detectedExifStamp = "",
                exportedUris = emptyList()
            )
        }
    }

    fun setWatermarkMode(mode: PhotoWatermarkMode) {
        _uiState.update { it.copy(watermarkMode = mode) }
        refreshPreview()
    }

    fun setWatermarkText(text: String) {
        _uiState.update { it.copy(watermarkText = text) }
        refreshPreview()
    }

    fun setLogoUri(uri: Uri) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) { storage.resolveDisplayName(uri) }
            _uiState.update { it.copy(logoUri = uri, logoName = name, watermarkMode = PhotoWatermarkMode.LOGO_PNG) }
            refreshPreview()
        }
    }

    fun setPosition(position: WatermarkPosition) {
        _uiState.update { it.copy(position = position) }
        refreshPreview()
    }

    fun setOpacity(opacity: Float) {
        _uiState.update { it.copy(opacity = opacity.coerceIn(0.1f, 1f)) }
        refreshPreview()
    }

    fun setScaleFraction(scale: Float) {
        _uiState.update { it.copy(scaleFraction = scale.coerceIn(0.08f, 0.5f)) }
        refreshPreview()
    }

    fun setWatermarkColor(argb: Int) {
        _uiState.update { it.copy(watermarkColorArgb = argb) }
        refreshPreview()
    }

    fun setBorderStyle(style: PhotoBorderStyle) {
        _uiState.update { it.copy(borderStyle = style) }
        refreshPreview()
    }

    fun setBorderWidthPercent(pct: Int) {
        _uiState.update { it.copy(borderWidthPercent = pct.coerceIn(2, 24)) }
        refreshPreview()
    }

    fun setBorderColor(argb: Int) {
        _uiState.update { it.copy(borderColorArgb = argb) }
        refreshPreview()
    }

    fun setPolaroidCaption(caption: String) {
        _uiState.update { it.copy(polaroidCaption = caption) }
        refreshPreview()
    }

    fun setOutputFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(outputFormat = format) }
    }

    fun setQuality(quality: Int) {
        _uiState.update { it.copy(quality = quality.coerceIn(10, 100)) }
    }

    fun setStripExif(strip: Boolean) {
        _uiState.update { it.copy(stripExif = strip) }
    }

    private fun refreshPreview() {
        previewJob?.cancel()
        val state = _uiState.value
        val firstUri = state.selectedPhotos.firstOrNull()?.uri
        if (firstUri == null) {
            _uiState.update { it.copy(previewBitmap = null, detectedExifStamp = "") }
            return
        }
        previewJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val base = if (cachedBaseUri == firstUri && cachedBaseBitmap?.isRecycled == false) {
                        cachedBaseBitmap!!
                    } else {
                        transcoder.decodeBitmap(firstUri, maxDimensionPx = 880).also {
                            cachedBaseUri = firstUri
                            cachedBaseBitmap = it
                        }
                    }
                    val logo: Bitmap? = state.logoUri?.let { lUri ->
                        if (cachedLogoUri == lUri && cachedLogoBitmap?.isRecycled == false) {
                            cachedLogoBitmap
                        } else {
                            runCatching { transcoder.decodeBitmap(lUri, maxDimensionPx = 400) }
                                .getOrNull()?.also { decodedLogo ->
                                    cachedLogoUri = lUri
                                    cachedLogoBitmap = decodedLogo
                                }
                        }
                    }
                    val exifText = processor.readExifStampText(firstUri)
                    val rendered = processor.renderWatermarkAndBorder(
                        source = base,
                        watermarkMode = state.watermarkMode,
                        watermarkText = state.watermarkText,
                        logoBitmap = logo,
                        exifStampText = exifText,
                        watermarkPosition = state.position,
                        watermarkOpacity = state.opacity,
                        watermarkScaleFraction = state.scaleFraction,
                        watermarkColorArgb = state.watermarkColorArgb,
                        borderStyle = state.borderStyle,
                        borderWidthPercent = state.borderWidthPercent,
                        borderColorArgb = state.borderColorArgb,
                        polaroidCaption = state.polaroidCaption
                    )
                    exifText to rendered
                }.getOrNull()
            }
            if (result != null) {
                _uiState.update { it.copy(detectedExifStamp = result.first, previewBitmap = result.second) }
            }
        }
    }

    private fun buildJobFor(entry: StitchPhotoEntry, state: BatchWatermarkUiState): MediaJob.WatermarkBorderImage {
        return MediaJob.WatermarkBorderImage(
            inputUri = entry.uri,
            watermarkMode = state.watermarkMode,
            watermarkText = state.watermarkText,
            watermarkLogoUri = state.logoUri,
            watermarkPosition = state.position,
            watermarkOpacity = state.opacity,
            watermarkScaleFraction = state.scaleFraction,
            watermarkColorArgb = state.watermarkColorArgb,
            borderStyle = state.borderStyle,
            borderWidthPercent = state.borderWidthPercent,
            borderColorArgb = state.borderColorArgb,
            polaroidCaption = state.polaroidCaption,
            outputFormat = state.outputFormat,
            quality = state.quality,
            stripExif = state.stripExif,
            summaryTitle = storage.getString(R.string.wm_border_job_title, entry.displayName)
        )
    }

    fun exportNow() {
        val state = _uiState.value
        if (state.isRunning || state.selectedPhotos.isEmpty()) return
        runJob?.cancel()
        runJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunning = true,
                    progressPercent = 0,
                    progressStatus = UiText.StringResource(R.string.photo_status_processing),
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
            val saved = mutableListOf<Uri>()
            var lastErr: UiText? = null
            val total = state.selectedPhotos.size
            state.selectedPhotos.forEachIndexed { idx, entry ->
                val job = buildJobFor(entry, state)
                router.execute(job).collect { progress ->
                    when (progress) {
                        is MediaProgress.Running -> {
                            val pct = (((idx * 100) + progress.percent) / total).coerceIn(1, 99)
                            _uiState.update {
                                it.copy(
                                    progressPercent = pct,
                                    progressStatus = UiText.StringResource(
                                        R.string.wm_border_step_progress,
                                        idx + 1,
                                        total,
                                        entry.displayName
                                    )
                                )
                            }
                        }
                        is MediaProgress.Success -> saved += progress.outputUri
                        is MediaProgress.Error -> lastErr = UserFriendlyErrorMapper.map(progress.throwable)
                        else -> Unit
                    }
                }
            }
            if (saved.isNotEmpty()) onMediaSaved()
            _uiState.update {
                it.copy(
                    isRunning = false,
                    progressPercent = 100,
                    progressStatus = UiText.StringResource(R.string.wm_border_batch_done, saved.size, total),
                    exportedUris = saved,
                    errorMessage = lastErr
                )
            }
        }
    }

    fun enqueueBatch(): Boolean {
        val state = _uiState.value
        if (state.selectedPhotos.isEmpty()) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.wm_border_err_none)) }
            return false
        }
        val items = state.selectedPhotos.map { entry ->
            entry.displayName to (buildJobFor(entry, state) as MediaJob)
        }
        onEnqueueBatch(storage.getString(R.string.wm_border_batch_job_title, items.size), items)
        return true
    }

    companion object {
        fun factory(
            router: MediaJobRouter,
            processor: WatermarkBorderProcessor,
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onEnqueueBatch: (String, List<Pair<String, MediaJob>>) -> Unit,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BatchWatermarkBorderViewModel(
                    router = router,
                    processor = processor,
                    transcoder = transcoder,
                    storage = storage,
                    onEnqueueBatch = onEnqueueBatch,
                    onMediaSaved = onMediaSaved
                ) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchWatermarkBorderScreen(
    viewModel: BatchWatermarkBorderViewModel,
    initialUris: List<Uri> = emptyList(),
    onOpenBatchQueue: () -> Unit,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty() && state.selectedPhotos.isEmpty()) {
            viewModel.addPhotos(initialUris)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addPhotos(uris)
    }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addPhotos(uris)
    }

    val logoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setLogoUri(uri)
    }

    BatchWatermarkBorderContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onPickPhotos = {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickFiles = { docPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onRemovePhoto = viewModel::removePhoto,
        onClearPhotos = viewModel::clearPhotos,
        onSelectWatermarkMode = viewModel::setWatermarkMode,
        onWatermarkTextChange = viewModel::setWatermarkText,
        onPickLogo = { logoPicker.launch(arrayOf("image/png", "image/webp", "image/svg+xml", "image/*")) },
        onSelectPosition = viewModel::setPosition,
        onChangeOpacity = viewModel::setOpacity,
        onChangeScale = viewModel::setScaleFraction,
        onSelectWatermarkColor = viewModel::setWatermarkColor,
        onSelectBorderStyle = viewModel::setBorderStyle,
        onChangeBorderWidth = viewModel::setBorderWidthPercent,
        onSelectBorderColor = viewModel::setBorderColor,
        onPolaroidCaptionChange = viewModel::setPolaroidCaption,
        onSelectFormat = viewModel::setOutputFormat,
        onChangeQuality = viewModel::setQuality,
        onToggleStripExif = viewModel::setStripExif,
        onExportNow = viewModel::exportNow,
        onEnqueueBatch = {
            if (viewModel.enqueueBatch()) onOpenBatchQueue()
        },
        onSmartShare = onSmartShare,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BatchWatermarkBorderContent(
    state: BatchWatermarkUiState,
    snackbarHostState: SnackbarHostState,
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    onRemovePhoto: (Uri) -> Unit,
    onClearPhotos: () -> Unit,
    onSelectWatermarkMode: (PhotoWatermarkMode) -> Unit,
    onWatermarkTextChange: (String) -> Unit,
    onPickLogo: () -> Unit,
    onSelectPosition: (WatermarkPosition) -> Unit,
    onChangeOpacity: (Float) -> Unit,
    onChangeScale: (Float) -> Unit,
    onSelectWatermarkColor: (Int) -> Unit,
    onSelectBorderStyle: (PhotoBorderStyle) -> Unit,
    onChangeBorderWidth: (Int) -> Unit,
    onSelectBorderColor: (Int) -> Unit,
    onPolaroidCaptionChange: (String) -> Unit,
    onSelectFormat: (ImageOutputFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onToggleStripExif: (Boolean) -> Unit,
    onExportNow: () -> Unit,
    onEnqueueBatch: () -> Unit,
    onSmartShare: ((List<Uri>) -> Unit)?,
    onBack: () -> Unit
) {
    val colorSwatches = listOf(
        0xFFFFFFFF.toInt(),
        0xFF111111.toInt(),
        0xFFFFD60A.toInt(),
        0xFFFF453A.toInt(),
        0xFF30D158.toInt(),
        0xFF0A84FF.toInt(),
        0xFFF6F2E9.toInt()
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.wm_border_title),
                onBack = onBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onPickPhotos, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stitch_split_pick_photo))
                }
                OutlinedButton(onClick = onPickFiles, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stitch_split_add_files))
                }
            }

            // Live preview of first selected photo
            state.previewBitmap?.let { bmp ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.wm_border_live_preview,
                                state.selectedPhotos.firstOrNull()?.displayName.orEmpty()
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.wm_border_preview_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 140.dp, max = 300.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF1A1A1A))
                        )
                    }
                }
            }

            // Selected photos summary
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.wm_border_selected_count, state.selectedPhotos.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        if (state.selectedPhotos.isNotEmpty()) {
                            TextButton(onClick = onClearPhotos) {
                                Text(stringResource(R.string.stitch_split_clear))
                            }
                        }
                    }
                    if (state.selectedPhotos.isEmpty()) {
                        Text(
                            text = stringResource(R.string.wm_border_empty_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.selectedPhotos.take(6).forEachIndexed { idx, entry ->
                            if (idx > 0) HorizontalDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 40.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.wm_border_item_row, idx + 1, entry.displayName),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { onRemovePhoto(entry.uri) }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.stitch_split_remove_cd)
                                    )
                                }
                            }
                        }
                        if (state.selectedPhotos.size > 6) {
                            val extraCount = state.selectedPhotos.size - 6
                            Text(
                                text = pluralStringResource(
                                    R.plurals.wm_border_more_count,
                                    extraCount,
                                    extraCount
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Watermark controls
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(R.string.wm_border_wm_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PhotoWatermarkMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.watermarkMode == mode,
                                onClick = { onSelectWatermarkMode(mode) },
                                label = { Text(stringResource(mode.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    when (state.watermarkMode) {
                        PhotoWatermarkMode.TEXT -> {
                            OutlinedTextField(
                                value = state.watermarkText,
                                onValueChange = onWatermarkTextChange,
                                label = { Text(stringResource(R.string.wm_border_wm_text_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        PhotoWatermarkMode.LOGO_PNG -> {
                            OutlinedButton(
                                onClick = onPickLogo,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(state.logoName ?: stringResource(R.string.wm_border_pick_logo))
                            }
                        }
                        PhotoWatermarkMode.EXIF_AUTO -> {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (state.detectedExifStamp.isNotBlank()) {
                                        stringResource(R.string.wm_border_exif_detected, state.detectedExifStamp)
                                    } else {
                                        stringResource(R.string.wm_border_exif_hint)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        PhotoWatermarkMode.NONE -> Unit
                    }

                    if (state.watermarkMode != PhotoWatermarkMode.NONE) {
                        Text(
                            stringResource(R.string.wm_border_position),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            WatermarkPosition.entries.forEach { pos ->
                                FilterChip(
                                    selected = state.position == pos,
                                    onClick = { onSelectPosition(pos) },
                                    label = { Text(stringResource(pos.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        Text(
                            stringResource(R.string.wm_border_opacity, (state.opacity * 100).toInt()),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.opacity,
                            onValueChange = onChangeOpacity,
                            valueRange = 0.1f..1f
                        )

                        Text(
                            stringResource(R.string.wm_border_size, (state.scaleFraction * 100).toInt()),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.scaleFraction,
                            onValueChange = onChangeScale,
                            valueRange = 0.08f..0.45f
                        )

                        if (state.watermarkMode != PhotoWatermarkMode.LOGO_PNG) {
                            Text(
                                stringResource(R.string.wm_border_text_color),
                                style = MaterialTheme.typography.labelLarge
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                colorSwatches.forEach { argb ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable { onSelectWatermarkColor(argb) }
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(Color(argb))
                                                .border(
                                                    width = if (state.watermarkColorArgb == argb) 3.dp else 1.dp,
                                                    color = if (state.watermarkColorArgb == argb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                    shape = CircleShape
                                                )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Borders / Polaroid / Matting
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.wm_border_borders_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PhotoBorderStyle.entries.forEach { style ->
                            FilterChip(
                                selected = state.borderStyle == style,
                                onClick = { onSelectBorderStyle(style) },
                                label = { Text(stringResource(style.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    if (state.borderStyle != PhotoBorderStyle.NONE) {
                        Text(
                            text = stringResource(R.string.wm_border_thickness, state.borderWidthPercent),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.borderWidthPercent.toFloat(),
                            onValueChange = { onChangeBorderWidth(it.toInt()) },
                            valueRange = 2f..24f
                        )
                    }

                    if (state.borderStyle == PhotoBorderStyle.POLAROID) {
                        OutlinedTextField(
                            value = state.polaroidCaption,
                            onValueChange = onPolaroidCaptionChange,
                            label = { Text(stringResource(R.string.wm_border_caption_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (state.borderStyle == PhotoBorderStyle.GALLERY_MAT) {
                        Text(
                            stringResource(R.string.wm_border_mat_color),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            colorSwatches.forEach { argb ->
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable { onSelectBorderColor(argb) }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb))
                                            .border(
                                                width = if (state.borderColorArgb == argb) 3.dp else 1.dp,
                                                color = if (state.borderColorArgb == argb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                shape = CircleShape
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            PhotoOutputFormatCard(
                selectedFormat = state.outputFormat,
                quality = state.quality,
                onSelectFormat = onSelectFormat,
                onChangeQuality = onChangeQuality
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.wm_border_strip_title),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            stringResource(R.string.wm_border_strip_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(checked = state.stripExif, onCheckedChange = onToggleStripExif)
                }
            }

            state.errorMessage?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            if (state.isRunning) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        progress = { state.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(
                            R.string.photo_progress_pct,
                            state.progressStatus?.asString().orEmpty(),
                            state.progressPercent
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (state.exportedUris.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                            Text(
                                text = pluralStringResource(
                                    R.plurals.wm_border_saved_gallery,
                                    state.exportedUris.size,
                                    state.exportedUris.size
                                ),
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        if (onSmartShare != null) {
                            OutlinedButton(
                                onClick = { onSmartShare(state.exportedUris) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.svg_anim_smart_share))
                            }
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onExportNow,
                    enabled = !state.isRunning && state.selectedPhotos.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.wm_border_export_now, state.selectedPhotos.size))
                }
                OutlinedButton(
                    onClick = onEnqueueBatch,
                    enabled = !state.isRunning && state.selectedPhotos.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Queue, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.wm_border_queue_btn))
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun BatchWatermarkBorderPreview() {
    _1337VideoEditorTheme {
        BatchWatermarkBorderContent(
            state = BatchWatermarkUiState(),
            snackbarHostState = remember { SnackbarHostState() },
            onPickPhotos = {},
            onPickFiles = {},
            onRemovePhoto = {},
            onClearPhotos = {},
            onSelectWatermarkMode = {},
            onWatermarkTextChange = {},
            onPickLogo = {},
            onSelectPosition = {},
            onChangeOpacity = {},
            onChangeScale = {},
            onSelectWatermarkColor = {},
            onSelectBorderStyle = {},
            onChangeBorderWidth = {},
            onSelectBorderColor = {},
            onPolaroidCaptionChange = {},
            onSelectFormat = {},
            onChangeQuality = {},
            onToggleStripExif = {},
            onExportNow = {},
            onEnqueueBatch = {},
            onSmartShare = null,
            onBack = {}
        )
    }
}
