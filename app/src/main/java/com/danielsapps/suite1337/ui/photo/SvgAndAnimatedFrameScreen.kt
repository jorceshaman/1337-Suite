package com.danielsapps.suite1337.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BurstMode
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Polyline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import com.danielsapps.suite1337.core.media.photo.AnimatedFrameInspection
import com.danielsapps.suite1337.core.media.photo.SvgAndAnimatedFrameProcessor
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

enum class VectorAnimatedTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    SVG_RASTERIZER(R.string.svg_anim_tab_svg, "SVG Rasterizer"),
    ANIMATED_FRAMES(R.string.svg_anim_tab_frames, "GIF / WebP / APNG Frames")
}

data class SvgAnimatedUiState(
    val activeTab: VectorAnimatedTab = VectorAnimatedTab.SVG_RASTERIZER,
    // SVG Rasterizer
    val svgUri: Uri? = null,
    val svgName: String = "",
    val svgPreview: Bitmap? = null,
    val targetWidthPx: Int = 2048,
    val targetHeightPx: Int = 2048,
    val svgBgColorArgb: Int = 0x00000000,
    val svgFormat: ImageOutputFormat = ImageOutputFormat.PNG,
    val svgQuality: Int = 95,
    // Animated Frame Extractor
    val animatedUri: Uri? = null,
    val animatedName: String = "",
    val isInspectingFrames: Boolean = false,
    val inspection: AnimatedFrameInspection? = null,
    val selectedFrameIndices: Set<Int> = emptySet(),
    val extractAllFrames: Boolean = true,
    val frameFormat: ImageOutputFormat = ImageOutputFormat.PNG,
    val frameQuality: Int = 95,
    // Export
    val isRunning: Boolean = false,
    val progressPercent: Int = 0,
    val progressStatus: UiText? = null,
    val exportedUris: List<Uri> = emptyList(),
    val errorMessage: UiText? = null
)

class SvgAndAnimatedFrameViewModel(
    private val router: MediaJobRouter,
    private val processor: SvgAndAnimatedFrameProcessor,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(SvgAnimatedUiState())
    val uiState: StateFlow<SvgAnimatedUiState> = _uiState.asStateFlow()

    private var exportJob: Job? = null

    fun setTab(tab: VectorAnimatedTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null, exportedUris = emptyList()) }
    }

    fun loadInitialUri(uri: Uri) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) { storage.resolveDisplayName(uri) }
            val ext = name.substringAfterLast('.', "").lowercase()
            if (MediaFormatRegistry.isSvgExtension(ext)) {
                setTab(VectorAnimatedTab.SVG_RASTERIZER)
                selectSvg(uri)
            } else {
                setTab(VectorAnimatedTab.ANIMATED_FRAMES)
                selectAnimatedFile(uri)
            }
        }
    }

    fun selectSvg(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, exportedUris = emptyList()) }
            val result: Result<Pair<String, Bitmap>> = withContext(Dispatchers.IO) {
                runCatching {
                    val name = storage.resolveDisplayName(uri)
                    val preview = transcoder.rasterizeSvg(uri, 720, 720, _uiState.value.svgBgColorArgb)
                    name to preview
                }
            }
            result.onSuccess { (name, bmp) ->
                _uiState.update { it.copy(svgUri = uri, svgName = name, svgPreview = bmp) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun setSvgDimensions(width: Int, height: Int) {
        _uiState.update {
            it.copy(
                targetWidthPx = width.coerceIn(128, 4096),
                targetHeightPx = height.coerceIn(128, 4096)
            )
        }
    }

    fun setSvgBgColor(argb: Int) {
        _uiState.update { it.copy(svgBgColorArgb = argb) }
    }

    fun setSvgFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(svgFormat = format) }
    }

    fun setSvgQuality(quality: Int) {
        _uiState.update { it.copy(svgQuality = quality.coerceIn(10, 100)) }
    }

    fun selectAnimatedFile(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    animatedUri = uri,
                    isInspectingFrames = true,
                    inspection = null,
                    selectedFrameIndices = emptySet(),
                    errorMessage = null,
                    exportedUris = emptyList()
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = storage.resolveDisplayName(uri)
                    val insp = processor.inspectAnimatedFrames(uri, maxPreviewFrames = 24)
                    name to insp
                }
            }
            result.onSuccess { (name, insp) ->
                _uiState.update {
                    it.copy(
                        animatedName = name,
                        isInspectingFrames = false,
                        inspection = insp,
                        extractAllFrames = true
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isInspectingFrames = false,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun toggleFrameSelection(index: Int) {
        _uiState.update { state ->
            val next = state.selectedFrameIndices.toMutableSet()
            if (index in next) next.remove(index) else next.add(index)
            state.copy(
                selectedFrameIndices = next,
                extractAllFrames = next.isEmpty()
            )
        }
    }

    fun setExtractAllFrames(all: Boolean) {
        _uiState.update {
            it.copy(
                extractAllFrames = all,
                selectedFrameIndices = if (all) emptySet() else it.selectedFrameIndices
            )
        }
    }

    fun setFrameFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(frameFormat = format) }
    }

    fun setFrameQuality(quality: Int) {
        _uiState.update { it.copy(frameQuality = quality.coerceIn(10, 100)) }
    }

    fun runExport() {
        val state = _uiState.value
        if (state.isRunning) return
        val job: MediaJob = when (state.activeTab) {
            VectorAnimatedTab.SVG_RASTERIZER -> {
                val uri = state.svgUri ?: return
                MediaJob.RasterizeSvg(
                    inputUri = uri,
                    targetWidthPx = state.targetWidthPx,
                    targetHeightPx = state.targetHeightPx,
                    backgroundColorArgb = state.svgBgColorArgb,
                    outputFormat = state.svgFormat,
                    quality = state.svgQuality
                )
            }
            VectorAnimatedTab.ANIMATED_FRAMES -> {
                val uri = state.animatedUri ?: return
                MediaJob.ExtractAnimatedFrames(
                    inputUri = uri,
                    frameIndices = if (state.extractAllFrames) emptyList() else state.selectedFrameIndices.sorted(),
                    maxFrames = 60,
                    outputFormat = state.frameFormat,
                    quality = state.frameQuality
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
                                    R.plurals.svg_anim_saved_status,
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
                    else -> Unit
                }
            }
        }
    }

    companion object {
        fun factory(
            router: MediaJobRouter,
            processor: SvgAndAnimatedFrameProcessor,
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SvgAndAnimatedFrameViewModel(router, processor, transcoder, storage, onMediaSaved) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SvgAndAnimatedFrameScreen(
    viewModel: SvgAndAnimatedFrameViewModel,
    initialUri: Uri? = null,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.svgUri == null && state.animatedUri == null) {
            viewModel.loadInitialUri(initialUri)
        }
    }

    val svgPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectSvg(uri)
    }

    val animatedPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectAnimatedFile(uri)
    }

    SvgAndAnimatedFrameContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onSelectTab = viewModel::setTab,
        onPickSvg = { svgPicker.launch(MediaFormatRegistry.SVG_PICKER_MIME_TYPES) },
        onSetSvgDimensions = viewModel::setSvgDimensions,
        onSetSvgBgColor = viewModel::setSvgBgColor,
        onSelectSvgFormat = viewModel::setSvgFormat,
        onChangeSvgQuality = viewModel::setSvgQuality,
        onPickAnimated = {
            animatedPicker.launch(arrayOf("image/gif", "image/webp", "image/apng", "image/png", "image/jxl", "image/*"))
        },
        onToggleFrame = viewModel::toggleFrameSelection,
        onSetExtractAll = viewModel::setExtractAllFrames,
        onSelectFrameFormat = viewModel::setFrameFormat,
        onChangeFrameQuality = viewModel::setFrameQuality,
        onRunExport = viewModel::runExport,
        onSmartShare = onSmartShare,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SvgAndAnimatedFrameContent(
    state: SvgAnimatedUiState,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (VectorAnimatedTab) -> Unit,
    onPickSvg: () -> Unit,
    onSetSvgDimensions: (Int, Int) -> Unit,
    onSetSvgBgColor: (Int) -> Unit,
    onSelectSvgFormat: (ImageOutputFormat) -> Unit,
    onChangeSvgQuality: (Int) -> Unit,
    onPickAnimated: () -> Unit,
    onToggleFrame: (Int) -> Unit,
    onSetExtractAll: (Boolean) -> Unit,
    onSelectFrameFormat: (ImageOutputFormat) -> Unit,
    onChangeFrameQuality: (Int) -> Unit,
    onRunExport: () -> Unit,
    onSmartShare: ((List<Uri>) -> Unit)?,
    onBack: () -> Unit
) {
    val svgBgOptions = listOf(
        0x00000000 to R.string.svg_anim_bg_transparent,
        0xFFFFFFFF.toInt() to R.string.svg_anim_bg_white,
        0xFF000000.toInt() to R.string.svg_anim_bg_black
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.svg_anim_title),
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
                VectorAnimatedTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { onSelectTab(tab) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (tab == VectorAnimatedTab.SVG_RASTERIZER) Icons.Default.Polyline else Icons.Default.BurstMode,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        label = { Text(stringResource(tab.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (state.activeTab == VectorAnimatedTab.SVG_RASTERIZER) {
                Button(
                    onClick = onPickSvg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.svg_anim_pick_svg))
                }

                state.svgPreview?.let { bmp ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = state.svgName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 140.dp, max = 260.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (state.svgBgColorArgb == 0) Color(0xFF2B2B2B)
                                        else Color(state.svgBgColorArgb)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = stringResource(R.string.svg_anim_preview_cd),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp)
                                )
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
                            text = stringResource(R.string.svg_anim_res_label, state.targetWidthPx, state.targetHeightPx),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(512, 1024, 2048, 4096).forEach { dim ->
                                FilterChip(
                                    selected = state.targetWidthPx == dim && state.targetHeightPx == dim,
                                    onClick = { onSetSvgDimensions(dim, dim) },
                                    label = { Text(stringResource(R.string.svg_anim_dim_px, dim)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        SuiteSlider(
                            value = state.targetWidthPx.toFloat(),
                            onValueChange = { onSetSvgDimensions(it.toInt(), it.toInt()) },
                            valueRange = 256f..4096f
                        )
                        Text(stringResource(R.string.svg_anim_bg_heading), style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            svgBgOptions.forEach { (argb, labelRes) ->
                                FilterChip(
                                    selected = state.svgBgColorArgb == argb,
                                    onClick = { onSetSvgBgColor(argb) },
                                    label = { Text(stringResource(labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }

                PhotoOutputFormatCard(
                    selectedFormat = state.svgFormat,
                    quality = state.svgQuality,
                    onSelectFormat = onSelectSvgFormat,
                    onChangeQuality = onChangeSvgQuality,
                    titleRes = R.string.svg_anim_svg_format_title
                )
            } else {
                // Animated Frame Extractor
                Button(
                    onClick = onPickAnimated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.svg_anim_pick_anim))
                }

                if (state.isInspectingFrames) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp))
                        Text(stringResource(R.string.svg_anim_inspecting), style = MaterialTheme.typography.bodyMedium)
                    }
                }

                state.inspection?.let { insp ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.svg_anim_file_header, state.animatedName, insp.formatLabel),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.svg_anim_frames_detected,
                                    insp.totalFrames,
                                    insp.totalFrames,
                                    insp.widthPx,
                                    insp.heightPx
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = state.extractAllFrames,
                                    onClick = { onSetExtractAll(true) },
                                    label = { Text(stringResource(R.string.svg_anim_extract_all)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = !state.extractAllFrames,
                                    onClick = { onSetExtractAll(false) },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.svg_anim_extract_selected,
                                                state.selectedFrameIndices.size
                                            )
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }

                            if (insp.previews.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.svg_anim_tap_frames),
                                    style = MaterialTheme.typography.labelMedium
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(insp.previews, key = { it.index }) { thumb ->
                                        val isPicked = thumb.index in state.selectedFrameIndices
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .border(
                                                    width = if (isPicked) 2.dp else 1.dp,
                                                    color = if (isPicked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                                    shape = RoundedCornerShape(8.dp)
                                                )
                                                .clickable { onToggleFrame(thumb.index) }
                                                .padding(4.dp)
                                        ) {
                                            Image(
                                                bitmap = thumb.bitmap.asImageBitmap(),
                                                contentDescription = stringResource(
                                                    R.string.svg_anim_frame_cd,
                                                    thumb.index + 1
                                                ),
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(72.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                            )
                                            Text(
                                                text = stringResource(R.string.svg_anim_frame_num, thumb.index + 1),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isPicked) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isPicked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                PhotoOutputFormatCard(
                    selectedFormat = state.frameFormat,
                    quality = state.frameQuality,
                    onSelectFormat = onSelectFrameFormat,
                    onChangeQuality = onChangeFrameQuality,
                    titleRes = R.string.svg_anim_frame_format_title
                )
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
                                    R.plurals.svg_anim_saved_gallery,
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

            Button(
                onClick = onRunExport,
                enabled = !state.isRunning && (
                    (state.activeTab == VectorAnimatedTab.SVG_RASTERIZER && state.svgUri != null) ||
                        (state.activeTab == VectorAnimatedTab.ANIMATED_FRAMES && state.animatedUri != null)
                    ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    if (state.activeTab == VectorAnimatedTab.SVG_RASTERIZER) {
                        stringResource(R.string.svg_anim_btn_svg, stringResource(state.svgFormat.labelRes))
                    } else if (state.extractAllFrames) {
                        stringResource(
                            R.string.svg_anim_btn_all_frames,
                            stringResource(state.frameFormat.labelRes)
                        )
                    } else {
                        val selCount = state.selectedFrameIndices.size
                        pluralStringResource(R.plurals.svg_anim_btn_sel_frames, selCount, selCount)
                    }
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun SvgAndAnimatedFramePreview() {
    _1337VideoEditorTheme {
        SvgAndAnimatedFrameContent(
            state = SvgAnimatedUiState(),
            snackbarHostState = remember { SnackbarHostState() },
            onSelectTab = {},
            onPickSvg = {},
            onSetSvgDimensions = { _, _ -> },
            onSetSvgBgColor = {},
            onSelectSvgFormat = {},
            onChangeSvgQuality = {},
            onPickAnimated = {},
            onToggleFrame = {},
            onSetExtractAll = {},
            onSelectFrameFormat = {},
            onChangeFrameQuality = {},
            onRunExport = {},
            onSmartShare = null,
            onBack = {}
        )
    }
}
