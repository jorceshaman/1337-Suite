package com.danielsapps.suite1337.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewStream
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
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.AppTopBar
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.StitchOrientation
import com.danielsapps.suite1337.core.media.photo.PhotoStitchSplitProcessor
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StitchSplitMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    STITCH(R.string.stitch_split_tab_stitch, "Stitch Photos"),
    SPLIT_GRID(R.string.stitch_split_tab_grid, "Grid Splitter")
}

data class StitchPhotoEntry(
    val uri: Uri,
    val displayName: String
)

data class ImageStitchSplitUiState(
    val mode: StitchSplitMode = StitchSplitMode.STITCH,
    val stitchPhotos: List<StitchPhotoEntry> = emptyList(),
    val orientation: StitchOrientation = StitchOrientation.VERTICAL,
    val gapPx: Int = 8,
    val backgroundColorArgb: Int = 0xFF000000.toInt(),
    val stitchPreview: Bitmap? = null,
    val splitPhoto: StitchPhotoEntry? = null,
    val splitPreview: Bitmap? = null,
    val gridRows: Int = 3,
    val gridColumns: Int = 3,
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 92,
    val isRunning: Boolean = false,
    val progressPercent: Int = 0,
    val progressStatus: UiText? = null,
    val exportedUris: List<Uri> = emptyList(),
    val errorMessage: UiText? = null
)

class ImageStitchSplitViewModel(
    private val router: MediaJobRouter,
    private val processor: PhotoStitchSplitProcessor,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImageStitchSplitUiState())
    val uiState: StateFlow<ImageStitchSplitUiState> = _uiState.asStateFlow()

    private var previewJob: Job? = null
    private var exportJob: Job? = null

    fun setMode(mode: StitchSplitMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null, exportedUris = emptyList()) }
    }

    fun addInitialUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size == 1 && _uiState.value.stitchPhotos.isEmpty() && _uiState.value.splitPhoto == null) {
            setSplitPhoto(uris.first())
            addStitchPhotos(uris)
        } else {
            addStitchPhotos(uris)
            if (_uiState.value.splitPhoto == null) {
                setSplitPhoto(uris.first())
            }
        }
    }

    fun addStitchPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                uris.map { uri -> StitchPhotoEntry(uri, storage.resolveDisplayName(uri)) }
            }
            _uiState.update { state ->
                val existing = state.stitchPhotos.map { it.uri }.toSet()
                val added = entries.filterNot { it.uri in existing }
                state.copy(
                    stitchPhotos = (state.stitchPhotos + added).take(20),
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
            refreshStitchPreview()
        }
    }

    fun removeStitchPhoto(index: Int) {
        _uiState.update { state ->
            if (index !in state.stitchPhotos.indices) return@update state
            val updated = state.stitchPhotos.toMutableList().apply { removeAt(index) }
            state.copy(stitchPhotos = updated, exportedUris = emptyList())
        }
        refreshStitchPreview()
    }

    fun moveStitchPhoto(index: Int, delta: Int) {
        _uiState.update { state ->
            val target = index + delta
            if (index !in state.stitchPhotos.indices || target !in state.stitchPhotos.indices) return@update state
            val list = state.stitchPhotos.toMutableList()
            val item = list.removeAt(index)
            list.add(target, item)
            state.copy(stitchPhotos = list, exportedUris = emptyList())
        }
        refreshStitchPreview()
    }

    fun clearStitchPhotos() {
        _uiState.update { it.copy(stitchPhotos = emptyList(), stitchPreview = null, exportedUris = emptyList()) }
    }

    fun setOrientation(orientation: StitchOrientation) {
        _uiState.update { it.copy(orientation = orientation) }
        refreshStitchPreview()
    }

    fun setGapPx(gap: Int) {
        _uiState.update { it.copy(gapPx = gap.coerceIn(0, 64)) }
        refreshStitchPreview()
    }

    fun setBackgroundColor(argb: Int) {
        _uiState.update { it.copy(backgroundColorArgb = argb) }
        refreshStitchPreview()
    }

    fun setSplitPhoto(uri: Uri) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) { storage.resolveDisplayName(uri) }
            val preview: Bitmap? = withContext(Dispatchers.IO) {
                runCatching { transcoder.decodeBitmap(uri, maxDimensionPx = 960) }.getOrNull()
            }
            _uiState.update {
                it.copy(
                    splitPhoto = StitchPhotoEntry(uri, name),
                    splitPreview = preview,
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
        }
    }

    fun setGridDimensions(rows: Int, cols: Int) {
        _uiState.update {
            it.copy(
                gridRows = rows.coerceIn(1, 6),
                gridColumns = cols.coerceIn(1, 6),
                exportedUris = emptyList()
            )
        }
    }

    fun setOutputFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(outputFormat = format) }
    }

    fun setQuality(quality: Int) {
        _uiState.update { it.copy(quality = quality.coerceIn(10, 100)) }
    }

    private fun refreshStitchPreview() {
        previewJob?.cancel()
        val state = _uiState.value
        if (state.stitchPhotos.size < 2) {
            _uiState.update { it.copy(stitchPreview = null) }
            return
        }
        previewJob = viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                runCatching {
                    processor.renderStitchPreview(
                        uris = state.stitchPhotos.map { it.uri },
                        orientation = state.orientation,
                        gapPx = state.gapPx,
                        backgroundColorArgb = state.backgroundColorArgb
                    )
                }.getOrNull()
            }
            _uiState.update { it.copy(stitchPreview = preview) }
        }
    }

    fun runExport() {
        val state = _uiState.value
        if (state.isRunning) return
        val job: MediaJob = when (state.mode) {
            StitchSplitMode.STITCH -> {
                if (state.stitchPhotos.size < 2) {
                    _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.stitch_split_err_need_2)) }
                    return
                }
                MediaJob.StitchImages(
                    inputUris = state.stitchPhotos.map { it.uri },
                    orientation = state.orientation,
                    gapPx = state.gapPx,
                    backgroundColorArgb = state.backgroundColorArgb,
                    outputFormat = state.outputFormat,
                    quality = state.quality
                )
            }
            StitchSplitMode.SPLIT_GRID -> {
                val photo = state.splitPhoto
                if (photo == null) {
                    _uiState.update {
                        it.copy(errorMessage = UiText.StringResource(R.string.stitch_split_err_need_grid_photo))
                    }
                    return
                }
                MediaJob.SplitImageGrid(
                    inputUri = photo.uri,
                    rows = state.gridRows,
                    columns = state.gridColumns,
                    outputFormat = state.outputFormat,
                    quality = state.quality
                )
            }
        }

        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunning = true,
                    progressPercent = 0,
                    progressStatus = UiText.StringResource(R.string.photo_status_starting),
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
            router.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> _uiState.update {
                        it.copy(progressStatus = UiText.StringResource(R.string.photo_status_queued))
                    }
                    is MediaProgress.Running -> _uiState.update {
                        it.copy(
                            progressPercent = progress.percent,
                            progressStatus = progress.statusMessage?.let { msg -> UiText.DynamicString(msg) }
                                ?: UiText.StringResource(R.string.photo_status_processing)
                        )
                    }
                    is MediaProgress.Success -> {
                        val allUris = progress.allOutputs
                        onMediaSaved()
                        _uiState.update {
                            it.copy(
                                isRunning = false,
                                progressPercent = 100,
                                progressStatus = UiText.PluralResource(
                                    R.plurals.stitch_split_saved_gallery,
                                    allUris.size,
                                    allUris.size
                                ),
                                exportedUris = allUris
                            )
                        }
                    }
                    is MediaProgress.Error -> {
                        _uiState.update {
                            it.copy(
                                isRunning = false,
                                errorMessage = UserFriendlyErrorMapper.map(progress.throwable)
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        fun factory(
            router: MediaJobRouter,
            processor: PhotoStitchSplitProcessor,
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ImageStitchSplitViewModel(router, processor, transcoder, storage, onMediaSaved) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImageStitchSplitScreen(
    viewModel: ImageStitchSplitViewModel,
    initialUris: List<Uri> = emptyList(),
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty()) {
            viewModel.addInitialUris(initialUris)
        }
    }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addStitchPhotos(uris)
    }

    val multiDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addStitchPhotos(uris)
    }

    val singlePhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.setSplitPhoto(uri)
    }

    val singleDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setSplitPhoto(uri)
    }

    ImageStitchSplitContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onSelectMode = viewModel::setMode,
        onPickStitchPhotos = {
            multiPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickStitchFiles = { multiDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onMoveStitchPhoto = viewModel::moveStitchPhoto,
        onRemoveStitchPhoto = viewModel::removeStitchPhoto,
        onClearStitchPhotos = viewModel::clearStitchPhotos,
        onSelectOrientation = viewModel::setOrientation,
        onChangeGapPx = viewModel::setGapPx,
        onSelectBgColor = viewModel::setBackgroundColor,
        onPickSplitPhoto = {
            singlePhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickSplitFile = { singleDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onSetGrid = viewModel::setGridDimensions,
        onSelectFormat = viewModel::setOutputFormat,
        onChangeQuality = viewModel::setQuality,
        onRunExport = viewModel::runExport,
        onSmartShare = onSmartShare,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ImageStitchSplitContent(
    state: ImageStitchSplitUiState,
    snackbarHostState: SnackbarHostState,
    onSelectMode: (StitchSplitMode) -> Unit,
    onPickStitchPhotos: () -> Unit,
    onPickStitchFiles: () -> Unit,
    onMoveStitchPhoto: (Int, Int) -> Unit,
    onRemoveStitchPhoto: (Int) -> Unit,
    onClearStitchPhotos: () -> Unit,
    onSelectOrientation: (StitchOrientation) -> Unit,
    onChangeGapPx: (Int) -> Unit,
    onSelectBgColor: (Int) -> Unit,
    onPickSplitPhoto: () -> Unit,
    onPickSplitFile: () -> Unit,
    onSetGrid: (Int, Int) -> Unit,
    onSelectFormat: (ImageOutputFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onRunExport: () -> Unit,
    onSmartShare: ((List<Uri>) -> Unit)?,
    onBack: () -> Unit
) {
    val bgSwatches = listOf(
        0xFF000000.toInt() to R.string.svg_anim_bg_black,
        0xFFFFFFFF.toInt() to R.string.svg_anim_bg_white,
        0xFF1E1E24.toInt() to R.string.stitch_split_swatch_charcoal,
        0xFFF4EFE6.toInt() to R.string.stitch_split_swatch_cream,
        0x00000000 to R.string.svg_anim_bg_transparent
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.stitch_split_title),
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
                StitchSplitMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { onSelectMode(mode) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (mode == StitchSplitMode.STITCH) Icons.Default.ViewStream else Icons.Default.GridOn,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        label = { Text(stringResource(mode.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (state.mode == StitchSplitMode.STITCH) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickStitchPhotos,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.stitch_split_add_photos))
                    }
                    OutlinedButton(
                        onClick = onPickStitchFiles,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.stitch_split_add_files))
                    }
                }

                // Live stitch preview
                state.stitchPreview?.let { bmp ->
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
                                    R.string.stitch_split_live_preview,
                                    stringResource(state.orientation.labelRes)
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.stitch_split_preview_cd),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp, max = 300.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF181818))
                            )
                        }
                    }
                }

                // Ordered photo list
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.stitch_split_photos_count, state.stitchPhotos.size),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp)
                            )
                            if (state.stitchPhotos.isNotEmpty()) {
                                TextButton(onClick = onClearStitchPhotos) {
                                    Text(stringResource(R.string.stitch_split_clear))
                                }
                            }
                        }
                        if (state.stitchPhotos.isEmpty()) {
                            Text(
                                text = stringResource(R.string.stitch_split_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.stitchPhotos.forEachIndexed { idx, entry ->
                                if (idx > 0) HorizontalDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 44.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.stitch_split_item_row,
                                            idx + 1,
                                            entry.displayName
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onMoveStitchPhoto(idx, -1) },
                                        enabled = idx > 0
                                    ) {
                                        Icon(
                                            Icons.Default.ArrowUpward,
                                            contentDescription = stringResource(R.string.stitch_split_move_up_cd)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onMoveStitchPhoto(idx, 1) },
                                        enabled = idx < state.stitchPhotos.lastIndex
                                    ) {
                                        Icon(
                                            Icons.Default.ArrowDownward,
                                            contentDescription = stringResource(R.string.stitch_split_move_down_cd)
                                        )
                                    }
                                    IconButton(onClick = { onRemoveStitchPhoto(idx) }) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = stringResource(R.string.stitch_split_remove_cd)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Stitch options
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.stitch_split_dir_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StitchOrientation.entries.forEach { orient ->
                                FilterChip(
                                    selected = state.orientation == orient,
                                    onClick = { onSelectOrientation(orient) },
                                    label = { Text(stringResource(orient.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.stitch_split_gap_px, state.gapPx),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.gapPx.toFloat(),
                            onValueChange = { onChangeGapPx(it.toInt()) },
                            valueRange = 0f..64f
                        )
                        Text(
                            text = stringResource(R.string.stitch_split_bg_label),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            bgSwatches.forEach { (argb, labelRes) ->
                                val selected = state.backgroundColorArgb == argb
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clickable { onSelectBgColor(argb) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clip(CircleShape)
                                                .background(if (argb == 0) Color.Gray.copy(alpha = 0.35f) else Color(argb))
                                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                        )
                                        Text(stringResource(labelRes), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Grid Splitter Mode
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickSplitPhoto,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.stitch_split_pick_photo))
                    }
                    OutlinedButton(
                        onClick = onPickSplitFile,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.stitch_split_pick_file))
                    }
                }

                // Grid overlay preview
                state.splitPreview?.let { bmp ->
                    val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 2.5f)
                    val totalTiles = state.gridRows * state.gridColumns
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.stitch_split_grid_header,
                                    totalTiles,
                                    state.splitPhoto?.displayName ?: stringResource(R.string.studio_vm_fallback_photo),
                                    state.gridRows,
                                    state.gridColumns,
                                    totalTiles
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspect)
                                    .clip(RoundedCornerShape(8.dp))
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = stringResource(R.string.stitch_split_grid_cd),
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    for (c in 1 until state.gridColumns) {
                                        val x = size.width * c / state.gridColumns
                                        drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3f)
                                    }
                                    for (r in 1 until state.gridRows) {
                                        val y = size.height * r / state.gridRows
                                        drawLine(Color.White, Offset(0f, y), Offset(size.width, y), strokeWidth = 3f)
                                    }
                                }
                            }
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.stitch_split_grid_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                Triple(2, 2, R.string.stitch_split_preset_2x2),
                                Triple(1, 3, R.string.stitch_split_preset_3x1),
                                Triple(3, 1, R.string.stitch_split_preset_1x3),
                                Triple(3, 3, R.string.stitch_split_preset_3x3),
                                Triple(2, 3, R.string.stitch_split_preset_3x2),
                                Triple(3, 4, R.string.stitch_split_preset_4x3)
                            ).forEach { (r, c, labelRes) ->
                                FilterChip(
                                    selected = state.gridRows == r && state.gridColumns == c,
                                    onClick = { onSetGrid(r, c) },
                                    label = { Text(stringResource(labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.stitch_split_rows, state.gridRows),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.gridRows.toFloat(),
                            onValueChange = { onSetGrid(it.toInt(), state.gridColumns) },
                            valueRange = 1f..6f,
                            steps = 4
                        )
                        Text(
                            stringResource(R.string.stitch_split_cols, state.gridColumns),
                            style = MaterialTheme.typography.labelLarge
                        )
                        SuiteSlider(
                            value = state.gridColumns.toFloat(),
                            onValueChange = { onSetGrid(state.gridRows, it.toInt()) },
                            valueRange = 1f..6f,
                            steps = 4
                        )
                    }
                }
            }

            // Multi-format export card
            PhotoOutputFormatCard(
                selectedFormat = state.outputFormat,
                quality = state.quality,
                onSelectFormat = onSelectFormat,
                onChangeQuality = onChangeQuality
            )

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
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.stitch_split_saved_gallery,
                                    state.exportedUris.size,
                                    state.exportedUris.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        if (onSmartShare != null) {
                            OutlinedButton(
                                onClick = { onSmartShare(state.exportedUris) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.stitch_split_smart_share))
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onRunExport,
                enabled = !state.isRunning && (
                    (state.mode == StitchSplitMode.STITCH && state.stitchPhotos.size >= 2) ||
                        (state.mode == StitchSplitMode.SPLIT_GRID && state.splitPhoto != null)
                    ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                val fmtLabel = stringResource(state.outputFormat.labelRes)
                Text(
                    if (state.mode == StitchSplitMode.STITCH) {
                        stringResource(R.string.stitch_split_export_stitch, fmtLabel)
                    } else {
                        val tiles = state.gridRows * state.gridColumns
                        pluralStringResource(R.plurals.stitch_split_export_grid, tiles, tiles, fmtLabel)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoOutputFormatCard(
    selectedFormat: ImageOutputFormat,
    quality: Int,
    onSelectFormat: (ImageOutputFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    @StringRes titleRes: Int = R.string.photo_out_format_title
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ImageOutputFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { onSelectFormat(fmt) },
                        label = { Text(stringResource(fmt.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            val selectedLabel = stringResource(selectedFormat.labelRes)
            if (selectedFormat.supportsQuality) {
                Text(
                    text = stringResource(R.string.photo_out_quality_pct, quality),
                    style = MaterialTheme.typography.labelLarge
                )
                SuiteSlider(
                    value = quality.toFloat(),
                    onValueChange = { onChangeQuality(it.toInt()) },
                    valueRange = 10f..100f
                )
            } else {
                Text(
                    text = stringResource(R.string.photo_out_lossless_note, selectedLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun ImageStitchSplitPreview() {
    _1337VideoEditorTheme {
        ImageStitchSplitContent(
            state = ImageStitchSplitUiState(
                mode = StitchSplitMode.SPLIT_GRID,
                gridRows = 3,
                gridColumns = 3
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onSelectMode = {},
            onPickStitchPhotos = {},
            onPickStitchFiles = {},
            onMoveStitchPhoto = { _, _ -> },
            onRemoveStitchPhoto = {},
            onClearStitchPhotos = {},
            onSelectOrientation = {},
            onChangeGapPx = {},
            onSelectBgColor = {},
            onPickSplitPhoto = {},
            onPickSplitFile = {},
            onSetGrid = { _, _ -> },
            onSelectFormat = {},
            onChangeQuality = {},
            onRunExport = {},
            onSmartShare = null,
            onBack = {}
        )
    }
}
