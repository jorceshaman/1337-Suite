package com.danielsapps.suite1337.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.AppTopBar
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
import com.danielsapps.suite1337.core.media.photo.CollageAspectRatio
import com.danielsapps.suite1337.core.media.photo.CollageBackgroundType
import com.danielsapps.suite1337.core.media.photo.CollageCellSpec
import com.danielsapps.suite1337.core.media.photo.CollageLayoutCategory
import com.danielsapps.suite1337.core.media.photo.CollageProject
import com.danielsapps.suite1337.core.media.photo.CollageRenderer
import com.danielsapps.suite1337.core.media.photo.CollageTemplate
import com.danielsapps.suite1337.core.media.photo.CollageTemplateCatalog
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

data class CollageMakerUiState(
    val project: CollageProject? = null,
    val availableTemplates: List<CollageTemplate> = emptyList(),
    val selectedCategory: CollageLayoutCategory = CollageLayoutCategory.GRID,
    val selectedCellIndex: Int = 0,
    val dragSwapSourceIndex: Int? = null,
    val dragSwapTargetIndex: Int? = null,
    val previewBitmap: Bitmap? = null,
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 95,
    val isExporting: Boolean = false,
    val exportPercent: Int = 0,
    val exportStatus: UiText? = null,
    val lastExportUri: Uri? = null,
    val errorMessage: UiText? = null
)

class CollageMakerViewModel(
    private val router: MediaJobRouter,
    private val renderer: CollageRenderer,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(CollageMakerUiState())
    val uiState: StateFlow<CollageMakerUiState> = _uiState.asStateFlow()

    private val previewBitmaps = mutableMapOf<String, Bitmap>()
    private var renderJob: Job? = null
    private var exportJob: Job? = null

    fun loadPhotos(uris: List<Uri>) {
        val clamped = uris.distinct().take(10)
        if (clamped.size < 2) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.collage_err_count)) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, lastExportUri = null) }
            val decoded = withContext(Dispatchers.IO) {
                val map = mutableMapOf<String, Bitmap>()
                clamped.forEach { uri ->
                    runCatching { transcoder.decodeBitmap(uri, maxDimensionPx = 720) }
                        .getOrNull()?.let { map[uri.toString()] = it }
                }
                map
            }
            if (decoded.size < 2) {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.collage_err_decode)) }
                return@launch
            }
            previewBitmaps.clear()
            previewBitmaps.putAll(decoded)
            val validUris = clamped.filter { it.toString() in decoded }
            val project = CollageProject.createDefault(validUris)
            val templates = CollageTemplateCatalog.templatesForCount(validUris.size)
            _uiState.update {
                it.copy(
                    project = project,
                    availableTemplates = templates,
                    selectedCategory = templates.firstOrNull()?.category ?: CollageLayoutCategory.GRID,
                    selectedCellIndex = 0,
                    errorMessage = null
                )
            }
            scheduleRender()
        }
    }

    fun selectCategory(category: CollageLayoutCategory) {
        val templates = _uiState.value.availableTemplates
        val firstInCat = templates.firstOrNull { it.category == category }
        _uiState.update { state ->
            state.copy(
                selectedCategory = category,
                project = if (firstInCat != null && state.project != null) {
                    state.project.copy(templateId = firstInCat.id)
                } else state.project
            )
        }
        scheduleRender()
    }

    fun selectTemplate(template: CollageTemplate) {
        _uiState.update { state ->
            state.copy(
                selectedCategory = template.category,
                project = state.project?.copy(templateId = template.id),
                lastExportUri = null
            )
        }
        scheduleRender()
    }

    fun selectAspectRatio(ratio: CollageAspectRatio) {
        _uiState.update { state ->
            state.copy(project = state.project?.copy(aspectRatio = ratio), lastExportUri = null)
        }
        scheduleRender()
    }

    fun setOuterBorder(fraction: Float) {
        _uiState.update { state ->
            state.copy(project = state.project?.copy(outerBorderFraction = fraction.coerceIn(0f, 0.12f)), lastExportUri = null)
        }
        scheduleRender()
    }

    fun setCellSpacing(fraction: Float) {
        _uiState.update { state ->
            state.copy(project = state.project?.copy(cellSpacingFraction = fraction.coerceIn(0f, 0.08f)), lastExportUri = null)
        }
        scheduleRender()
    }

    fun setCornerRadius(fraction: Float) {
        _uiState.update { state ->
            state.copy(project = state.project?.copy(cornerRadiusFraction = fraction.coerceIn(0f, 0.25f)), lastExportUri = null)
        }
        scheduleRender()
    }

    fun setBackgroundType(type: CollageBackgroundType) {
        _uiState.update { state ->
            state.copy(project = state.project?.copy(backgroundType = type), lastExportUri = null)
        }
        scheduleRender()
    }

    fun setBackgroundColors(primary: Int, secondary: Int) {
        _uiState.update { state ->
            state.copy(
                project = state.project?.copy(
                    backgroundColorArgb = primary,
                    backgroundSecondaryColorArgb = secondary
                ),
                lastExportUri = null
            )
        }
        scheduleRender()
    }

    fun selectCell(index: Int) {
        val count = _uiState.value.project?.cells?.size ?: 0
        if (index in 0 until count) {
            _uiState.update { it.copy(selectedCellIndex = index) }
        }
    }

    fun panZoomSelectedCell(panDeltaX: Float, panDeltaY: Float, zoomFactor: Float) {
        val state = _uiState.value
        val project = state.project ?: return
        val idx = state.selectedCellIndex
        if (idx !in project.cells.indices) return
        val updatedCells = project.cells.mapIndexed { i, cell ->
            if (i != idx) cell else cell.copy(
                panX = (cell.panX + panDeltaX * 2f).coerceIn(-1f, 1f),
                panY = (cell.panY + panDeltaY * 2f).coerceIn(-1f, 1f),
                zoom = (cell.zoom * zoomFactor).coerceIn(1f, 3.5f)
            )
        }
        _uiState.update { it.copy(project = project.copy(cells = updatedCells), lastExportUri = null) }
        scheduleRender()
    }

    fun resetSelectedCellTransform() {
        val state = _uiState.value
        val project = state.project ?: return
        val idx = state.selectedCellIndex
        if (idx !in project.cells.indices) return
        val updatedCells = project.cells.mapIndexed { i, cell ->
            if (i != idx) cell else cell.copy(panX = 0f, panY = 0f, zoom = 1f, rotationDeg = 0f)
        }
        _uiState.update { it.copy(project = project.copy(cells = updatedCells), lastExportUri = null) }
        scheduleRender()
    }

    fun beginDragSwap(sourceIndex: Int) {
        _uiState.update { it.copy(dragSwapSourceIndex = sourceIndex, dragSwapTargetIndex = sourceIndex, selectedCellIndex = sourceIndex) }
    }

    fun updateDragSwapTarget(targetIndex: Int?) {
        _uiState.update { it.copy(dragSwapTargetIndex = targetIndex) }
    }

    fun finishDragSwap() {
        val state = _uiState.value
        val src = state.dragSwapSourceIndex
        val dst = state.dragSwapTargetIndex
        _uiState.update { it.copy(dragSwapSourceIndex = null, dragSwapTargetIndex = null) }
        if (src != null && dst != null && src != dst) {
            swapCells(src, dst)
        }
    }

    fun swapCells(indexA: Int, indexB: Int) {
        val project = _uiState.value.project ?: return
        if (indexA !in project.cells.indices || indexB !in project.cells.indices || indexA == indexB) return
        val list = project.cells.toMutableList()
        val tmp = list[indexA]
        list[indexA] = list[indexB]
        list[indexB] = tmp
        _uiState.update {
            it.copy(
                project = project.copy(cells = list),
                selectedCellIndex = indexB,
                lastExportUri = null
            )
        }
        scheduleRender()
    }

    fun setOutputFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(outputFormat = format) }
    }

    fun setQuality(quality: Int) {
        _uiState.update { it.copy(quality = quality.coerceIn(10, 100)) }
    }

    private fun scheduleRender() {
        renderJob?.cancel()
        val project = _uiState.value.project ?: return
        renderJob = viewModelScope.launch {
            val bmp = withContext(Dispatchers.Default) {
                runCatching {
                    renderer.renderCollage(
                        project = project,
                        targetLongSidePx = 960,
                        bitmapCache = previewBitmaps.toMap()
                    )
                }.getOrNull()
            }
            if (bmp != null) {
                _uiState.update { it.copy(previewBitmap = bmp) }
            }
        }
    }

    fun exportToGallery() {
        val state = _uiState.value
        val project = state.project ?: return
        if (state.isExporting) return
        val job = MediaJob.CollageExport(
            collageJson = project.toJson(),
            outputFormat = state.outputFormat,
            quality = state.quality
        )
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 0,
                    exportStatus = UiText.StringResource(R.string.collage_status_rendering),
                    errorMessage = null
                )
            }
            router.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Running -> _uiState.update {
                        it.copy(
                            exportPercent = progress.percent,
                            exportStatus = progress.statusMessage?.let { m -> UiText.DynamicString(m) }
                                ?: UiText.StringResource(R.string.photo_status_processing)
                        )
                    }
                    is MediaProgress.Success -> {
                        onMediaSaved()
                        _uiState.update {
                            it.copy(
                                isExporting = false,
                                exportPercent = 100,
                                exportStatus = UiText.StringResource(R.string.collage_saved_done),
                                lastExportUri = progress.outputUri
                            )
                        }
                    }
                    is MediaProgress.Error -> _uiState.update {
                        it.copy(
                            isExporting = false,
                            errorMessage = UserFriendlyErrorMapper.map(progress.throwable)
                        )
                    }
                    else -> Unit
                }
            }
        }
    }

    fun renderSmartShareTemp(onReady: (Uri) -> Unit) {
        val state = _uiState.value
        val project = state.project ?: return
        if (state.isExporting) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 30,
                    exportStatus = UiText.StringResource(R.string.collage_status_share_prep)
                )
            }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = renderer.renderCollage(project = project, targetLongSidePx = project.outputLongSidePx)
                    try {
                        val file = storage.createSmartShareFile("collage", state.outputFormat.extension)
                        transcoder.encodeBitmapToFile(bmp, state.outputFormat, state.quality, file)
                        storage.fileProviderUriFor(file)
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isExporting = false, exportPercent = 100, exportStatus = null) }
            res.onSuccess(onReady)
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    companion object {
        fun hitTestCellIndex(cells: List<CollageCellSpec>, nx: Float, ny: Float): Int? {
            return cells.indexOfFirst { c -> nx in c.left..c.right && ny in c.top..c.bottom }
                .takeIf { it >= 0 }
        }

        fun factory(
            router: MediaJobRouter,
            renderer: CollageRenderer,
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return CollageMakerViewModel(router, renderer, transcoder, storage, onMediaSaved) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CollageMakerScreen(
    viewModel: CollageMakerViewModel,
    initialUris: List<Uri> = emptyList(),
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUris) {
        if (initialUris.size >= 2 && state.project == null) {
            viewModel.loadPhotos(initialUris)
        }
    }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(10)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.loadPhotos(uris)
    }

    val multiDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.loadPhotos(uris)
    }

    CollageMakerContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onPickPhotos = {
            multiPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickFiles = { multiDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onSelectCategory = viewModel::selectCategory,
        onSelectTemplate = viewModel::selectTemplate,
        onSelectAspectRatio = viewModel::selectAspectRatio,
        onChangeOuterBorder = viewModel::setOuterBorder,
        onChangeCellSpacing = viewModel::setCellSpacing,
        onChangeCornerRadius = viewModel::setCornerRadius,
        onSelectBgType = viewModel::setBackgroundType,
        onSelectBgColors = viewModel::setBackgroundColors,
        onSelectCell = viewModel::selectCell,
        onPanZoomSelectedCell = viewModel::panZoomSelectedCell,
        onResetSelectedCell = viewModel::resetSelectedCellTransform,
        onBeginDragSwap = viewModel::beginDragSwap,
        onUpdateDragSwapTarget = viewModel::updateDragSwapTarget,
        onFinishDragSwap = viewModel::finishDragSwap,
        onSwapNext = {
            val count = state.project?.cells?.size ?: 0
            if (count >= 2) {
                viewModel.swapCells(state.selectedCellIndex, (state.selectedCellIndex + 1) % count)
            }
        },
        onSelectFormat = viewModel::setOutputFormat,
        onChangeQuality = viewModel::setQuality,
        onExportGallery = viewModel::exportToGallery,
        onSmartShareClick = if (onSmartShare != null) {
            { viewModel.renderSmartShareTemp { uri -> onSmartShare(listOf(uri)) } }
        } else null,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CollageMakerContent(
    state: CollageMakerUiState,
    snackbarHostState: SnackbarHostState,
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    onSelectCategory: (CollageLayoutCategory) -> Unit,
    onSelectTemplate: (CollageTemplate) -> Unit,
    onSelectAspectRatio: (CollageAspectRatio) -> Unit,
    onChangeOuterBorder: (Float) -> Unit,
    onChangeCellSpacing: (Float) -> Unit,
    onChangeCornerRadius: (Float) -> Unit,
    onSelectBgType: (CollageBackgroundType) -> Unit,
    onSelectBgColors: (Int, Int) -> Unit,
    onSelectCell: (Int) -> Unit,
    onPanZoomSelectedCell: (Float, Float, Float) -> Unit,
    onResetSelectedCell: () -> Unit,
    onBeginDragSwap: (Int) -> Unit,
    onUpdateDragSwapTarget: (Int?) -> Unit,
    onFinishDragSwap: () -> Unit,
    onSwapNext: () -> Unit,
    onSelectFormat: (ImageOutputFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onExportGallery: () -> Unit,
    onSmartShareClick: (() -> Unit)?,
    onBack: () -> Unit
) {
    val bgPresets = listOf(
        Triple(0xFFFFFFFF.toInt(), 0xFFE3F2FD.toInt(), R.string.collage_preset_white_sky),
        Triple(0xFF121212.toInt(), 0xFF2C3E50.toInt(), R.string.collage_preset_obsidian),
        Triple(0xFFF6EFE6.toInt(), 0xFFE6CCB2.toInt(), R.string.collage_preset_warm_cream),
        Triple(0xFFFF6B6B.toInt(), 0xFFFFD93D.toInt(), R.string.collage_preset_sunset),
        Triple(0xFF667EEA.toInt(), 0xFF764BA2.toInt(), R.string.collage_preset_indigo),
        Triple(0xFF11998E.toInt(), 0xFF38EF7D.toInt(), R.string.collage_preset_emerald)
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.collage_screen_title),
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
                    Text(
                        if (state.project == null) stringResource(R.string.collage_pick_photos)
                        else stringResource(R.string.collage_replace_photos, state.project.cells.size)
                    )
                }
                OutlinedButton(onClick = onPickFiles, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.stitch_split_add_files))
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

            val project = state.project
            if (project == null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.collage_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                val activeTemplate = project.resolveTemplate()
                var canvasSize by remember { mutableStateOf(IntSize.Zero) }

                // Interactive Collage Preview Canvas
                state.previewBitmap?.let { bmp ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(project.aspectRatio.aspect.coerceIn(0.55f, 1.8f))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF181818))
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(activeTemplate.id, project.cells.size) {
                                detectTapGestures { offset ->
                                    if (canvasSize.width > 0 && canvasSize.height > 0) {
                                        val nx = offset.x / canvasSize.width
                                        val ny = offset.y / canvasSize.height
                                        CollageMakerViewModel.hitTestCellIndex(activeTemplate.cells, nx, ny)
                                            ?.let(onSelectCell)
                                    }
                                }
                            }
                            .pointerInput(activeTemplate.id, state.selectedCellIndex) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    if (canvasSize.width > 0 && canvasSize.height > 0) {
                                        onPanZoomSelectedCell(
                                            pan.x / canvasSize.width.toFloat(),
                                            pan.y / canvasSize.height.toFloat(),
                                            zoom
                                        )
                                    }
                                }
                            }
                            .pointerInput(activeTemplate.id, project.cells.size) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { start ->
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            val idx = CollageMakerViewModel.hitTestCellIndex(
                                                activeTemplate.cells,
                                                start.x / canvasSize.width,
                                                start.y / canvasSize.height
                                            )
                                            if (idx != null) onBeginDragSwap(idx)
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            val idx = CollageMakerViewModel.hitTestCellIndex(
                                                activeTemplate.cells,
                                                change.position.x / canvasSize.width,
                                                change.position.y / canvasSize.height
                                            )
                                            onUpdateDragSwapTarget(idx)
                                        }
                                    },
                                    onDragEnd = { onFinishDragSwap() },
                                    onDragCancel = { onFinishDragSwap() }
                                )
                            }
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.collage_preview_cd),
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            activeTemplate.cells.forEachIndexed { idx, spec ->
                                val isSel = idx == state.selectedCellIndex
                                val isSwapDst = idx == state.dragSwapTargetIndex && state.dragSwapSourceIndex != null
                                if (isSel || isSwapDst) {
                                    drawRect(
                                        color = if (isSwapDst) Color(0xFF00E676) else Color(0xFF00B0FF),
                                        topLeft = Offset(spec.left * size.width, spec.top * size.height),
                                        size = Size(spec.width * size.width, spec.height * size.height),
                                        style = Stroke(width = if (isSwapDst) 7f else 4f)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.collage_cell_hint, state.selectedCellIndex + 1),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = onSwapNext) {
                                Icon(
                                    Icons.Default.SwapHoriz,
                                    contentDescription = stringResource(R.string.collage_swap_next_cd)
                                )
                            }
                            IconButton(onClick = onResetSelectedCell) {
                                Icon(
                                    Icons.Default.RestartAlt,
                                    contentDescription = stringResource(R.string.collage_reset_cell_cd)
                                )
                            }
                        }
                    }
                }

                // Aspect Ratio & Layout Category + Templates
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            stringResource(R.string.collage_aspect_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CollageAspectRatio.entries.forEach { ratio ->
                                FilterChip(
                                    selected = project.aspectRatio == ratio,
                                    onClick = { onSelectAspectRatio(ratio) },
                                    label = { Text(stringResource(ratio.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        Text(
                            stringResource(R.string.collage_layout_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CollageLayoutCategory.entries.forEach { cat ->
                                FilterChip(
                                    selected = state.selectedCategory == cat,
                                    onClick = { onSelectCategory(cat) },
                                    label = { Text(stringResource(cat.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        val matchingTemplates = state.availableTemplates.filter { it.category == state.selectedCategory }
                            .ifEmpty { state.availableTemplates }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            matchingTemplates.forEach { tpl ->
                                FilterChip(
                                    selected = project.templateId == tpl.id,
                                    onClick = { onSelectTemplate(tpl) },
                                    label = { Text(stringResource(tpl.nameRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }

                // Outer Border, Cell Spacing, Corner Radius
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.collage_frame_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            stringResource(R.string.collage_outer_border, (project.outerBorderFraction * 100).toInt()),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = project.outerBorderFraction,
                            onValueChange = onChangeOuterBorder,
                            valueRange = 0f..0.12f
                        )
                        Text(
                            stringResource(R.string.collage_cell_spacing, (project.cellSpacingFraction * 100).toInt()),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = project.cellSpacingFraction,
                            onValueChange = onChangeCellSpacing,
                            valueRange = 0f..0.08f
                        )
                        Text(
                            stringResource(R.string.collage_corner_radius, (project.cornerRadiusFraction * 100).toInt()),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = project.cornerRadiusFraction,
                            onValueChange = onChangeCornerRadius,
                            valueRange = 0f..0.25f
                        )
                    }
                }

                // Background
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            stringResource(R.string.collage_background_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CollageBackgroundType.entries.forEach { bgType ->
                                FilterChip(
                                    selected = project.backgroundType == bgType,
                                    onClick = { onSelectBgType(bgType) },
                                    label = { Text(stringResource(bgType.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        if (project.backgroundType != CollageBackgroundType.BLURRED_PHOTO) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                bgPresets.forEach { (c1, c2, labelRes) ->
                                    val selected = project.backgroundColorArgb == c1 && project.backgroundSecondaryColorArgb == c2
                                    FilterChip(
                                        selected = selected,
                                        onClick = { onSelectBgColors(c1, c2) },
                                        leadingIcon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(c1))
                                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                            )
                                        },
                                        label = { Text(stringResource(labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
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

                if (state.isExporting) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { state.exportPercent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(
                                R.string.photo_progress_pct,
                                state.exportStatus?.asString().orEmpty(),
                                state.exportPercent
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                state.lastExportUri?.let {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                            Text(stringResource(R.string.collage_saved_done))
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onExportGallery,
                        enabled = !state.isExporting,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            stringResource(
                                R.string.collage_export_btn,
                                stringResource(state.outputFormat.labelRes)
                            )
                        )
                    }
                    if (onSmartShareClick != null) {
                        OutlinedButton(
                            onClick = onSmartShareClick,
                            enabled = !state.isExporting,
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
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun CollageMakerPreview() {
    _1337VideoEditorTheme {
        CollageMakerContent(
            state = CollageMakerUiState(),
            snackbarHostState = remember { SnackbarHostState() },
            onPickPhotos = {},
            onPickFiles = {},
            onSelectCategory = {},
            onSelectTemplate = {},
            onSelectAspectRatio = {},
            onChangeOuterBorder = {},
            onChangeCellSpacing = {},
            onChangeCornerRadius = {},
            onSelectBgType = {},
            onSelectBgColors = { _, _ -> },
            onSelectCell = {},
            onPanZoomSelectedCell = { _, _, _ -> },
            onResetSelectedCell = {},
            onBeginDragSwap = {},
            onUpdateDragSwapTarget = {},
            onFinishDragSwap = {},
            onSwapNext = {},
            onSelectFormat = {},
            onChangeQuality = {},
            onExportGallery = {},
            onSmartShareClick = null,
            onBack = {}
        )
    }
}
