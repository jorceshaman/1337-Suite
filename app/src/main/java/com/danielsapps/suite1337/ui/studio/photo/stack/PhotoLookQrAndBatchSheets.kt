package com.danielsapps.suite1337.ui.studio.photo.stack

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipe
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipeCodec
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackBatchApplier
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Renders a scannable `ZXing` QR Look Card + Share Card / Export `.1337look.json` actions. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoLookQrCardSheet(
    recipe: PhotoLookRecipe,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var qrBitmap by remember(recipe) { mutableStateOf<Bitmap?>(null) }
    var encodeError by remember(recipe) { mutableStateOf<String?>(null) }

    LaunchedEffect(recipe) {
        val res = withContext(Dispatchers.Default) {
            runCatching {
                val payload = PhotoLookRecipeCodec.encodeToQrPayload(recipe)
                ColorPaletteAndQrEngine.generateQrBitmap(payload, sizePx = 640, marginModules = 3)
            }
        }
        res.onSuccess { qrBitmap = it }.onFailure { encodeError = it.message }
    }

    DisposableEffect(qrBitmap) {
        val bmp = qrBitmap
        onDispose { if (bmp != null && !bmp.isRecycled) bmp.recycle() }
    }

    val jsonExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val json = PhotoLookRecipeCodec.encodeLookJson(recipe)
                    context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.pstack_qr_card_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(recipe.name, style = MaterialTheme.typography.titleMedium)
            Text(
                pluralStringResource(R.plurals.pstack_look_step_count, recipe.stack.steps.size, recipe.stack.steps.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            qrBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                Image(bitmap = bmp.asImageBitmap(), contentDescription = recipe.name, modifier = Modifier.fillMaxWidth(0.72f).aspectRatio(1f))
            }
            encodeError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                qrBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                    Button(onClick = {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val f = File(context.cacheDir, "look_qr_card.png")
                                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, recipe.name))
                            }
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pstack_qr_share_card))
                    }
                }
                OutlinedButton(onClick = {
                    val slug = recipe.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "look" }
                    jsonExporter.launch("$slug.1337look.json")
                }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pstack_qr_export_json))
                }
            }
        }
    }
}

/**
 * Scans a `ZXing` QR Look Card from live `Camera2` (with deterministic teardown) or a Gallery
 * image / `.1337look.json` file, and surfaces a 1-tap Preview & Apply card.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoLookQrScannerSheet(
    onLookDecoded: (PhotoLookRecipe) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var hasCameraPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraActive by remember { mutableStateOf(false) }
    var decodedLook by remember { mutableStateOf<PhotoLookRecipe?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
        cameraActive = granted
    }
    val imgPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val res = UniversalPhotoStreamResolver.resolveSource(uri.toString(), contentUri = uri)
                val bmp = UniversalPhotoStreamResolver.decodePhoto(context, res, maxSidePx = 1280, fullRes = false)?.bitmap
                val decoded = bmp?.let { b ->
                    try {
                        val px = IntArray(b.width * b.height)
                        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                        ColorPaletteAndQrEngine.scanPixels(b.width, b.height, px)?.rawText
                    } finally { b.recycle() }
                }
                val recipe = decoded?.let(PhotoLookRecipeCodec::decodeFromQrPayload)
                if (recipe != null) {
                    decodedLook = recipe; scanError = null
                } else {
                    scanError = resources.getString(R.string.pstack_qr_scan_not_look)
                }
            }
        }
    }
    val jsonPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val raw = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
                val recipe = raw?.let(PhotoLookRecipeCodec::decodeLookJson)
                if (recipe != null) {
                    decodedLook = recipe; scanError = null
                } else {
                    scanError = resources.getString(R.string.pstack_qr_scan_invalid_json)
                }
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.pstack_qr_scanner_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (cameraActive && hasCameraPerm && decodedLook == null) {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
                    Camera2QrPreview(onQrText = { raw ->
                        val recipe = PhotoLookRecipeCodec.decodeFromQrPayload(raw)
                        if (recipe != null) {
                            decodedLook = recipe
                            cameraActive = false
                        }
                    })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (hasCameraPerm) cameraActive = !cameraActive
                    else permLauncher.launch(Manifest.permission.CAMERA)
                }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (cameraActive) R.string.pstack_qr_stop_camera else R.string.pstack_qr_scan_camera))
                }
                OutlinedButton(onClick = { imgPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pstack_qr_pick_gallery))
                }
                OutlinedButton(onClick = { jsonPicker.launch(arrayOf("application/json", "*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pstack_qr_import_json))
                }
            }
            scanError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            decodedLook?.let { recipe ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(recipe.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(pluralStringResource(R.plurals.pstack_look_step_count, recipe.stack.steps.size, recipe.stack.steps.size))
                        Button(onClick = { onLookDecoded(recipe) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pstack_qr_apply_look_btn))
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(onQrText: (String) -> Unit) {
    val context = LocalContext.current
    val cameraHolder = remember { arrayOfNulls<CameraDevice>(1) }
    val sessionHolder = remember { arrayOfNulls<CameraCaptureSession>(1) }
    val readerHolder = remember { arrayOfNulls<ImageReader>(1) }
    val threadHolder = remember { arrayOfNulls<HandlerThread>(1) }
    val zxingReader = remember { MultiFormatReader() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { sessionHolder[0]?.close() }
            runCatching { cameraHolder[0]?.close() }
            runCatching { readerHolder[0]?.close() }
            runCatching { threadHolder[0]?.quitSafely() }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                        val camId = cm.cameraIdList.firstOrNull { id ->
                            cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                        } ?: cm.cameraIdList.firstOrNull() ?: return
                        val thread = HandlerThread("LookQrScan").apply { start() }
                        threadHolder[0] = thread
                        val handler = Handler(thread.looper)
                        val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
                        readerHolder[0] = reader
                        reader.setOnImageAvailableListener({ ir ->
                            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                            try {
                                val buf = img.planes[0].buffer
                                val data = ByteArray(buf.remaining())
                                buf.get(data)
                                val src = PlanarYUVLuminanceSource(data, img.width, img.height, 0, 0, img.width, img.height, false)
                                val res = runCatching { zxingReader.decode(BinaryBitmap(HybridBinarizer(src))) }.getOrNull()
                                zxingReader.reset()
                                if (res != null && PhotoLookRecipeCodec.isLookQrPayload(res.text)) {
                                    onQrText(res.text)
                                }
                            } finally {
                                img.close()
                            }
                        }, handler)
                        runCatching {
                            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                                override fun onOpened(camera: CameraDevice) {
                                    cameraHolder[0] = camera
                                    st.setDefaultBufferSize(640, 480)
                                    val previewSurf = Surface(st)
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(previewSurf)
                                        addTarget(reader.surface)
                                    }
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(listOf(previewSurf, reader.surface), object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: CameraCaptureSession) {
                                            sessionHolder[0] = session
                                            runCatching { session.setRepeatingRequest(req.build(), null, handler) }
                                        }
                                        override fun onConfigureFailed(session: CameraCaptureSession) {}
                                    }, handler)
                                }
                                override fun onDisconnected(camera: CameraDevice) { camera.close() }
                                override fun onError(camera: CameraDevice, error: Int) { camera.close() }
                            }, handler)
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        }
    )
}

/** Global sheet to Batch-Apply any Look across multi-selected Gallery or Explorer photos via Tab 2. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchApplyLookSheet(
    targets: List<BatchLookTarget>,
    lookRepository: PhotoLookRepository,
    batchApplier: PhotoStackBatchApplier,
    onOpenQueueTab2: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var looks by remember { mutableStateOf<List<PhotoLookRecipe>>(emptyList()) }
    var selectedLook by remember { mutableStateOf<PhotoLookRecipe?>(null) }
    var running by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        looks = lookRepository.ensureLoaded()
        selectedLook = looks.firstOrNull()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.pstack_batch_look_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(pluralStringResource(R.plurals.pstack_batch_selected_count, targets.size, targets.size), style = MaterialTheme.typography.bodyMedium)
            if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                looks.forEach { look ->
                    FilterChip(
                        selected = selectedLook?.id == look.id,
                        onClick = { selectedLook = look },
                        label = { Text(look.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            OutlinedButton(onClick = { showScanner = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.pstack_action_scan_qr_look))
            }
            Button(
                onClick = {
                    val recipe = selectedLook ?: return@Button
                    running = true
                    scope.launch {
                        batchApplier.applyLookToBatch(targets, recipe)
                        running = false
                        onDismiss()
                        onOpenQueueTab2()
                    }
                },
                enabled = !running && selectedLook != null && targets.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pstack_batch_apply_now))
            }
        }
    }

    if (showScanner) {
        PhotoLookQrScannerSheet(
            onLookDecoded = { recipe ->
                showScanner = false
                selectedLook = recipe
                looks = looks + recipe
            },
            onDismiss = { showScanner = false }
        )
    }
}
