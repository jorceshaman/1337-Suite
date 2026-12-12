package com.danielsapps.suite1337.ui.photo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import com.danielsapps.suite1337.ui.components.AppTopBar
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.media.photo.ColorSample
import com.danielsapps.suite1337.core.media.photo.QrPayloadType
import com.danielsapps.suite1337.core.media.photo.QrScanResult
import com.danielsapps.suite1337.core.media.photo.WifiSecurityType
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import kotlin.math.roundToInt

enum class ColorQrTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    COLOR_PICKER(R.string.color_qr_tab_picker, "Color Picker & Palette"),
    QR_GENERATOR(R.string.color_qr_tab_gen, "QR Generator"),
    QR_SCANNER(R.string.color_qr_tab_scan, "Scan QR / Barcode")
}

data class ColorQrUiState(
    val activeTab: ColorQrTab = ColorQrTab.COLOR_PICKER,
    // Color Picker
    val photoUri: Uri? = null,
    val photoName: String = "",
    val photoBitmap: Bitmap? = null,
    val sampleNormX: Float = 0.5f,
    val sampleNormY: Float = 0.5f,
    val sampledColor: ColorSample? = null,
    val dominantPalette: List<ColorSample> = emptyList(),
    val isLoupeActive: Boolean = false,
    // QR Generator
    val qrPayloadType: QrPayloadType = QrPayloadType.TEXT,
    val qrTextInput: String = "https://github.com",
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val wifiSecurity: WifiSecurityType = WifiSecurityType.WPA,
    val wifiHidden: Boolean = false,
    val qrForegroundArgb: Int = 0xFF000000.toInt(),
    val qrBackgroundArgb: Int = 0xFFFFFFFF.toInt(),
    val qrPreviewBitmap: Bitmap? = null,
    val savedQrUri: Uri? = null,
    // QR Scanner
    val scanPhotoName: String = "",
    val scanBitmap: Bitmap? = null,
    val scanResult: QrScanResult? = null,
    val scanNotFound: Boolean = false,
    val errorMessage: UiText? = null
)

class ColorAndQrToolsViewModel(
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(ColorQrUiState())
    val uiState: StateFlow<ColorQrUiState> = _uiState.asStateFlow()

    init {
        regenerateQrPreview()
    }

    fun setTab(tab: ColorQrTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
    }

    fun loadColorPickerPhoto(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null) }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val name = storage.resolveDisplayName(uri)
                    val bmp = transcoder.decodeBitmap(uri, maxDimensionPx = 1080)
                    val palette = ColorPaletteAndQrEngine.extractDominantPalette(bmp, 6)
                    val centerSample = ColorPaletteAndQrEngine.samplePixelAtNormalized(bmp, 0.5f, 0.5f)
                    Triple(name, bmp, palette to centerSample)
                }
            }
            res.onSuccess { (name, bmp, pair) ->
                _uiState.update {
                    it.copy(
                        photoUri = uri,
                        photoName = name,
                        photoBitmap = bmp,
                        sampleNormX = 0.5f,
                        sampleNormY = 0.5f,
                        dominantPalette = pair.first,
                        sampledColor = pair.second
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun sampleAtNormalized(nx: Float, ny: Float, active: Boolean) {
        val bmp = _uiState.value.photoBitmap ?: return
        val cx = nx.coerceIn(0f, 1f)
        val cy = ny.coerceIn(0f, 1f)
        val sample = ColorPaletteAndQrEngine.samplePixelAtNormalized(bmp, cx, cy)
        _uiState.update {
            it.copy(
                sampleNormX = cx,
                sampleNormY = cy,
                sampledColor = sample,
                isLoupeActive = active
            )
        }
    }

    fun setLoupeActive(active: Boolean) {
        _uiState.update { it.copy(isLoupeActive = active) }
    }

    fun selectPaletteSample(sample: ColorSample) {
        _uiState.update { it.copy(sampledColor = sample) }
    }

    // ---- QR Generator ----

    fun setQrPayloadType(type: QrPayloadType) {
        _uiState.update { it.copy(qrPayloadType = type, savedQrUri = null) }
        regenerateQrPreview()
    }

    fun setQrTextInput(text: String) {
        _uiState.update { it.copy(qrTextInput = text, savedQrUri = null) }
        regenerateQrPreview()
    }

    fun setWifiFields(ssid: String, password: String, security: WifiSecurityType, hidden: Boolean) {
        _uiState.update {
            it.copy(
                wifiSsid = ssid,
                wifiPassword = password,
                wifiSecurity = security,
                wifiHidden = hidden,
                savedQrUri = null
            )
        }
        regenerateQrPreview()
    }

    fun setQrColors(fgArgb: Int, bgArgb: Int) {
        _uiState.update { it.copy(qrForegroundArgb = fgArgb, qrBackgroundArgb = bgArgb, savedQrUri = null) }
        regenerateQrPreview()
    }

    private fun currentQrPayload(state: ColorQrUiState): String {
        return when (state.qrPayloadType) {
            QrPayloadType.TEXT -> state.qrTextInput.trim()
            QrPayloadType.URL -> state.qrTextInput.trim()
            QrPayloadType.WIFI -> ColorPaletteAndQrEngine.buildWifiPayload(
                ssid = state.wifiSsid,
                password = state.wifiPassword,
                security = state.wifiSecurity,
                hidden = state.wifiHidden
            )
        }
    }

    private fun regenerateQrPreview() {
        val state = _uiState.value
        val payload = currentQrPayload(state)
        if (payload.isBlank() || (state.qrPayloadType == QrPayloadType.WIFI && state.wifiSsid.isBlank())) {
            _uiState.update { it.copy(qrPreviewBitmap = null) }
            return
        }
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.Default) {
                runCatching {
                    ColorPaletteAndQrEngine.generateQrBitmap(
                        content = payload,
                        sizePx = 768,
                        foregroundArgb = state.qrForegroundArgb,
                        backgroundArgb = state.qrBackgroundArgb
                    )
                }.getOrNull()
            }
            _uiState.update { it.copy(qrPreviewBitmap = bmp) }
        }
    }

    fun exportQrPng(onDone: (String) -> Unit) {
        val state = _uiState.value
        val payload = currentQrPayload(state)
        if (payload.isBlank()) {
            _uiState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.color_qr_err_empty_payload))
            }
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val hiRes = ColorPaletteAndQrEngine.generateQrBitmap(
                        content = payload,
                        sizePx = 1536,
                        foregroundArgb = state.qrForegroundArgb,
                        backgroundArgb = state.qrBackgroundArgb
                    )
                    try {
                        storage.saveBitmapToMediaStore(
                            bitmap = hiRes,
                            explicitTargetUri = null,
                            suggestedBaseName = "qr_code",
                            format = Bitmap.CompressFormat.PNG,
                            quality = 100
                        )
                    } finally {
                        hiRes.recycle()
                    }
                }
            }
            res.onSuccess { uri ->
                onMediaSaved()
                _uiState.update { it.copy(savedQrUri = uri, errorMessage = null) }
                onDone(storage.getString(R.string.color_qr_saved_snack))
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun prepareQrOverlayForLayerStudio(onReady: (Uri) -> Unit) {
        val state = _uiState.value
        val payload = currentQrPayload(state)
        if (payload.isBlank()) {
            _uiState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.color_qr_err_empty_layer))
            }
            return
        }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val hiRes = ColorPaletteAndQrEngine.generateQrBitmap(
                        content = payload,
                        sizePx = 1024,
                        foregroundArgb = state.qrForegroundArgb,
                        backgroundArgb = state.qrBackgroundArgb
                    )
                    try {
                        val file = storage.createScratchFile("qr_layer_", "png")
                        FileOutputStream(file).use { out ->
                            hiRes.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        storage.fileProviderUriFor(file)
                    } finally {
                        hiRes.recycle()
                    }
                }
            }
            res.onSuccess(onReady)
                .onFailure { err -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
        }
    }

    // ---- Offline QR / Barcode Scanner ----

    fun scanPhotoUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, scanResult = null, scanNotFound = false) }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val name = storage.resolveDisplayName(uri)
                    val bmp = transcoder.decodeBitmap(uri, maxDimensionPx = 1600)
                    val decoded = ColorPaletteAndQrEngine.scanQrOrBarcode(bmp)
                    Triple(name, bmp, decoded)
                }
            }
            res.onSuccess { (name, bmp, decoded) ->
                _uiState.update {
                    it.copy(
                        scanPhotoName = name,
                        scanBitmap = bmp,
                        scanResult = decoded,
                        scanNotFound = decoded == null
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    companion object {
        fun factory(
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ColorAndQrToolsViewModel(transcoder, storage, onMediaSaved) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ColorAndQrToolsScreen(
    viewModel: ColorAndQrToolsViewModel,
    initialUri: Uri? = null,
    onInsertQrIntoLayerStudio: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.photoUri == null) {
            viewModel.loadColorPickerPhoto(initialUri)
        }
    }

    val colorPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) viewModel.loadColorPickerPhoto(uri) }

    val colorDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.loadColorPickerPhoto(uri) }

    val scanPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) viewModel.scanPhotoUri(uri) }

    val scanDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.scanPhotoUri(uri) }

    fun copyToClipboard(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        scope.launch {
            snackbarHostState.showSnackbar(
                resources.getString(R.string.color_qr_copied_snack, value)
            )
        }
    }

    ColorAndQrToolsContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onSelectTab = viewModel::setTab,
        onPickColorPhoto = {
            colorPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickColorFile = { colorDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onSampleAt = viewModel::sampleAtNormalized,
        onSetLoupeActive = viewModel::setLoupeActive,
        onSelectPaletteSample = viewModel::selectPaletteSample,
        onCopyValue = ::copyToClipboard,
        onSelectQrType = viewModel::setQrPayloadType,
        onQrTextChange = viewModel::setQrTextInput,
        onWifiFieldsChange = viewModel::setWifiFields,
        onSelectQrColors = viewModel::setQrColors,
        onExportQrPng = {
            viewModel.exportQrPng { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
        },
        onInsertQrToLayerStudio = onInsertQrIntoLayerStudio?.let { insertQr ->
            { viewModel.prepareQrOverlayForLayerStudio(insertQr) }
        },
        onPickScanPhoto = {
            scanPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickScanFile = { scanDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onOpenUrl = { url ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        },
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ColorAndQrToolsContent(
    state: ColorQrUiState,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (ColorQrTab) -> Unit,
    onPickColorPhoto: () -> Unit,
    onPickColorFile: () -> Unit,
    onSampleAt: (Float, Float, Boolean) -> Unit,
    onSetLoupeActive: (Boolean) -> Unit,
    onSelectPaletteSample: (ColorSample) -> Unit,
    onCopyValue: (String, String) -> Unit,
    onSelectQrType: (QrPayloadType) -> Unit,
    onQrTextChange: (String) -> Unit,
    onWifiFieldsChange: (String, String, WifiSecurityType, Boolean) -> Unit,
    onSelectQrColors: (Int, Int) -> Unit,
    onExportQrPng: () -> Unit,
    onInsertQrToLayerStudio: (() -> Unit)? = null,
    onPickScanPhoto: () -> Unit,
    onPickScanFile: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.color_qr_title),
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
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ColorQrTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { onSelectTab(tab) },
                        leadingIcon = {
                            Icon(
                                imageVector = when (tab) {
                                    ColorQrTab.COLOR_PICKER -> Icons.Default.Colorize
                                    ColorQrTab.QR_GENERATOR -> Icons.Default.QrCode2
                                    ColorQrTab.QR_SCANNER -> Icons.Default.QrCodeScanner
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        label = { Text(stringResource(tab.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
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

            when (state.activeTab) {
                ColorQrTab.COLOR_PICKER -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = onPickColorPhoto, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.stitch_split_pick_photo))
                        }
                        OutlinedButton(onClick = onPickColorFile, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.color_qr_pick_file))
                        }
                    }

                    state.photoBitmap?.let { bmp ->
                        val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f)
                        var boxSize by remember { mutableStateOf(IntSize.Zero) }
                        val imageBmp = remember(bmp) { bmp.asImageBitmap() }

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.color_qr_loupe_hint, state.photoName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(aspect)
                                        .clip(RoundedCornerShape(10.dp))
                                        .onSizeChanged { boxSize = it }
                                        .pointerInput(bmp) {
                                            detectTapGestures { offset ->
                                                if (boxSize.width > 0 && boxSize.height > 0) {
                                                    onSampleAt(
                                                        offset.x / boxSize.width.toFloat(),
                                                        offset.y / boxSize.height.toFloat(),
                                                        true
                                                    )
                                                }
                                            }
                                        }
                                        .pointerInput(bmp) {
                                            detectDragGestures(
                                                onDragEnd = { onSetLoupeActive(false) },
                                                onDragCancel = { onSetLoupeActive(false) }
                                            ) { change, _ ->
                                                change.consume()
                                                if (boxSize.width > 0 && boxSize.height > 0) {
                                                    onSampleAt(
                                                        change.position.x / boxSize.width.toFloat(),
                                                        change.position.y / boxSize.height.toFloat(),
                                                        true
                                                    )
                                                }
                                            }
                                        }
                                ) {
                                    Image(
                                        bitmap = imageBmp,
                                        contentDescription = stringResource(R.string.color_qr_canvas_cd),
                                        contentScale = ContentScale.FillBounds,
                                        modifier = Modifier.fillMaxSize()
                                    )

                                    // Crosshair & magnified loupe overlay
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val cx = state.sampleNormX * size.width
                                        val cy = state.sampleNormY * size.height
                                        val sampleColor = state.sampledColor?.let { Color(it.argb) } ?: Color.White
                                        drawCircle(
                                            color = Color.White,
                                            radius = 14f,
                                            center = Offset(cx, cy),
                                            style = Stroke(width = 3f)
                                        )
                                        drawCircle(
                                            color = Color.Black,
                                            radius = 17f,
                                            center = Offset(cx, cy),
                                            style = Stroke(width = 2f)
                                        )

                                        // Loupe magnifier rendered above the sampled point
                                        val loupeRadius = 56f
                                        val loupeCx = cx.coerceIn(loupeRadius + 8f, (size.width - loupeRadius - 8f).coerceAtLeast(loupeRadius))
                                        val loupeCy = if (cy > loupeRadius * 2.4f) cy - loupeRadius * 1.9f else cy + loupeRadius * 1.9f
                                        val clampedLoupeCy = loupeCy.coerceIn(loupeRadius + 8f, (size.height - loupeRadius - 8f).coerceAtLeast(loupeRadius))

                                        val srcPatchPx = (minOf(bmp.width, bmp.height) * 0.08f).roundToInt().coerceIn(12, 96)
                                        val srcCenterX = (state.sampleNormX * bmp.width).roundToInt()
                                        val srcCenterY = (state.sampleNormY * bmp.height).roundToInt()
                                        val srcX = (srcCenterX - srcPatchPx / 2).coerceIn(0, (bmp.width - srcPatchPx).coerceAtLeast(0))
                                        val srcY = (srcCenterY - srcPatchPx / 2).coerceIn(0, (bmp.height - srcPatchPx).coerceAtLeast(0))
                                        val srcW = srcPatchPx.coerceAtMost(bmp.width - srcX).coerceAtLeast(1)
                                        val srcH = srcPatchPx.coerceAtMost(bmp.height - srcY).coerceAtLeast(1)

                                        val dstSize = (loupeRadius * 2f).roundToInt()
                                        drawImage(
                                            image = imageBmp,
                                            srcOffset = IntOffset(srcX, srcY),
                                            srcSize = IntSize(srcW, srcH),
                                            dstOffset = IntOffset((loupeCx - loupeRadius).roundToInt(), (clampedLoupeCy - loupeRadius).roundToInt()),
                                            dstSize = IntSize(dstSize, dstSize)
                                        )
                                        drawCircle(
                                            color = sampleColor,
                                            radius = loupeRadius,
                                            center = Offset(loupeCx, clampedLoupeCy),
                                            style = Stroke(width = 8f)
                                        )
                                        drawCircle(
                                            color = Color.White,
                                            radius = loupeRadius + 4f,
                                            center = Offset(loupeCx, clampedLoupeCy),
                                            style = Stroke(width = 2.5f)
                                        )
                                        // Center pixel crosshair inside loupe
                                        drawLine(Color.White, Offset(loupeCx - 10f, clampedLoupeCy), Offset(loupeCx + 10f, clampedLoupeCy), 2f)
                                        drawLine(Color.White, Offset(loupeCx, clampedLoupeCy - 10f), Offset(loupeCx, clampedLoupeCy + 10f), 2f)
                                    }
                                }
                            }
                        }
                    }

                    state.sampledColor?.let { sample ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(sample.argb))
                                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = sample.hex,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(sample.rgbLabel, style = MaterialTheme.typography.bodySmall)
                                        Text(sample.hslLabel, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                val clipHexLabel = stringResource(R.string.color_qr_clip_hex)
                                val clipRgbLabel = stringResource(R.string.color_qr_clip_rgb)
                                val clipHslLabel = stringResource(R.string.color_qr_clip_hsl)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { onCopyValue(clipHexLabel, sample.hex) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.color_qr_copy_hex))
                                    }
                                    OutlinedButton(
                                        onClick = { onCopyValue(clipRgbLabel, sample.rgbLabel) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.color_qr_copy_rgb))
                                    }
                                    OutlinedButton(
                                        onClick = { onCopyValue(clipHslLabel, sample.hslLabel) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.color_qr_copy_hsl))
                                    }
                                }
                            }
                        }
                    }

                    if (state.dominantPalette.isNotEmpty()) {
                        val clipPaletteLabel = stringResource(R.string.color_qr_clip_palette)
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.color_qr_palette_heading),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    state.dominantPalette.forEach { swatch ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surface,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .clickable {
                                                    onSelectPaletteSample(swatch)
                                                    onCopyValue(clipPaletteLabel, swatch.hex)
                                                }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(swatch.argb))
                                                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                                )
                                                Text(
                                                    text = swatch.hex,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ColorQrTab.QR_GENERATOR -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                stringResource(R.string.color_qr_gen_heading),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                QrPayloadType.entries.forEach { type ->
                                    FilterChip(
                                        selected = state.qrPayloadType == type,
                                        onClick = { onSelectQrType(type) },
                                        label = { Text(stringResource(type.labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }

                            if (state.qrPayloadType == QrPayloadType.WIFI) {
                                OutlinedTextField(
                                    value = state.wifiSsid,
                                    onValueChange = { onWifiFieldsChange(it, state.wifiPassword, state.wifiSecurity, state.wifiHidden) },
                                    label = { Text(stringResource(R.string.color_qr_wifi_ssid)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (state.wifiSecurity != WifiSecurityType.OPEN) {
                                    OutlinedTextField(
                                        value = state.wifiPassword,
                                        onValueChange = { onWifiFieldsChange(state.wifiSsid, it, state.wifiSecurity, state.wifiHidden) },
                                        label = { Text(stringResource(R.string.color_qr_wifi_pass)) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WifiSecurityType.entries.forEach { sec ->
                                        FilterChip(
                                            selected = state.wifiSecurity == sec,
                                            onClick = { onWifiFieldsChange(state.wifiSsid, state.wifiPassword, sec, state.wifiHidden) },
                                            label = { Text(stringResource(sec.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.color_qr_wifi_hidden),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp)
                                    )
                                    SuiteSwitch(
                                        checked = state.wifiHidden,
                                        onCheckedChange = { onWifiFieldsChange(state.wifiSsid, state.wifiPassword, state.wifiSecurity, it) }
                                    )
                                }
                            } else {
                                OutlinedTextField(
                                    value = state.qrTextInput,
                                    onValueChange = onQrTextChange,
                                    label = {
                                        Text(
                                            stringResource(
                                                if (state.qrPayloadType == QrPayloadType.URL) {
                                                    R.string.color_qr_field_url
                                                } else {
                                                    R.string.color_qr_field_text
                                                }
                                            )
                                        )
                                    },
                                    minLines = 2,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Text(
                                stringResource(R.string.color_qr_style_heading),
                                style = MaterialTheme.typography.labelLarge
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    Triple(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), R.string.color_qr_style_bw),
                                    Triple(0xFF0D47A1.toInt(), 0xFFFFFFFF.toInt(), R.string.color_qr_style_cobalt),
                                    Triple(0xFF1B5E20.toInt(), 0xFFF1F8E9.toInt(), R.string.color_qr_style_forest),
                                    Triple(0xFFFFFFFF.toInt(), 0xFF121212.toInt(), R.string.color_qr_style_dark)
                                ).forEach { (fg, bg, labelRes) ->
                                    FilterChip(
                                        selected = state.qrForegroundArgb == fg && state.qrBackgroundArgb == bg,
                                        onClick = { onSelectQrColors(fg, bg) },
                                        label = { Text(stringResource(labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }

                    state.qrPreviewBitmap?.let { qrBmp ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Image(
                                    bitmap = qrBmp.asImageBitmap(),
                                    contentDescription = stringResource(R.string.color_qr_preview_cd),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(220.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                                )

                                state.savedQrUri?.let {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Text(
                                            stringResource(R.string.color_qr_saved_label),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onExportQrPng,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.color_qr_export_png))
                                    }
                                    if (onInsertQrToLayerStudio != null) {
                                        OutlinedButton(
                                            onClick = onInsertQrToLayerStudio,
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Default.Layers, contentDescription = null)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(stringResource(R.string.color_qr_insert_layer))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ColorQrTab.QR_SCANNER -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = onPickScanPhoto, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.color_qr_scan_pick_photo))
                        }
                        OutlinedButton(onClick = onPickScanFile, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.color_qr_scan_pick_file))
                        }
                    }

                    state.scanBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.color_qr_scan_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 240.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF181818))
                        )
                    }

                    state.scanResult?.let { scan ->
                        val clipResultLabel = stringResource(R.string.color_qr_clip_result)
                        val clipWifiPassLabel = stringResource(R.string.color_qr_clip_wifi_pass)
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.color_qr_decoded_hdr, scan.formatName),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = scan.rawText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                if (scan.isWifi && !scan.wifiSsid.isNullOrBlank()) {
                                    Text(
                                        text = stringResource(R.string.color_qr_wifi_ssid_val, scan.wifiSsid),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        onClick = { onCopyValue(clipResultLabel, scan.rawText) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.color_qr_copy_text))
                                    }
                                    if (scan.isUrl) {
                                        OutlinedButton(
                                            onClick = { onOpenUrl(scan.rawText) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.color_qr_open_link))
                                        }
                                    }
                                    if (!scan.wifiPassword.isNullOrBlank()) {
                                        OutlinedButton(
                                            onClick = { onCopyValue(clipWifiPassLabel, scan.wifiPassword) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(stringResource(R.string.color_qr_copy_wifi_pass))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.scanNotFound) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.color_qr_not_found, state.scanPhotoName),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun ColorAndQrToolsPreview() {
    _1337VideoEditorTheme {
        ColorAndQrToolsContent(
            state = ColorQrUiState(
                activeTab = ColorQrTab.QR_GENERATOR,
                sampledColor = ColorPaletteAndQrEngine.sampleColor(0xFF1E88E5.toInt())
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onSelectTab = {},
            onPickColorPhoto = {},
            onPickColorFile = {},
            onSampleAt = { _, _, _ -> },
            onSetLoupeActive = {},
            onSelectPaletteSample = {},
            onCopyValue = { _, _ -> },
            onSelectQrType = {},
            onQrTextChange = {},
            onWifiFieldsChange = { _, _, _, _ -> },
            onSelectQrColors = { _, _ -> },
            onExportQrPng = {},
            onInsertQrToLayerStudio = {},
            onPickScanPhoto = {},
            onPickScanFile = {},
            onOpenUrl = {},
            onBack = {}
        )
    }
}
