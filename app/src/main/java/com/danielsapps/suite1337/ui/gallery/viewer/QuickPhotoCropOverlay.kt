package com.danielsapps.suite1337.ui.gallery.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.ui.components.SuiteSlider
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Interactive drag-handle Crop, Straighten, Rotate & Flip overlay used in two modes:
 * 1. **Direct Viewer Save Mode** (`onSave != null`): shows `Save Copy` + `Replace Original`.
 * 2. **Studio Sync Mode** (`onApplyToStudio != null`): returns the updated [QuickPhotoCropState]
 *    directly to `MediaStudioScreen`.
 */
@Composable
fun QuickPhotoCropOverlay(
    item: GalleryMediaItem?,
    previewUri: Uri? = item?.uri,
    displayName: String = item?.displayName.orEmpty(),
    mountRegistry: MountRegistry? = null,
    initialState: QuickPhotoCropState = QuickPhotoCropState(),
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onSave: ((QuickPhotoCropState, QuickCropSaveMode) -> Unit)? = null,
    onApplyToStudio: ((QuickPhotoCropState) -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val handleHitRadiusPx = with(density) { 28.dp.toPx() } // >= 56dp effective touch box per handle

    var cropState by remember(previewUri) { mutableStateOf(initialState) }
    var previewBitmap by remember(previewUri) { mutableStateOf<Bitmap?>(null) }
    var loadingPreview by remember(previewUri) { mutableStateOf(true) }
    var loadFailed by remember(previewUri) { mutableStateOf(false) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var canvasBoxSize by remember { mutableStateOf(IntSize.Zero) }
    var activeHandle by remember { mutableStateOf(CropDragHandle.NONE) }

    BackHandler(enabled = !isSaving) { onDismiss() }

    LaunchedEffect(previewUri, item?.uri) {
        loadingPreview = true
        loadFailed = false
        val decoded = if (item != null) {
            QuickPhotoCropSaver.decodePreviewBitmap(context, item, mountRegistry, maxSidePx = 2048)
        } else if (previewUri != null) {
            withContext(Dispatchers.IO) { decodeLocalPreviewUri(context, previewUri, maxSidePx = 2048) }
        } else {
            null
        }
        if (decoded == null) {
            loadFailed = true
        } else {
            previewBitmap = decoded
        }
        loadingPreview = false
    }

    DisposableEffect(Unit) {
        onDispose {
            previewBitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
            previewBitmap = null
        }
    }

    val bmp = previewBitmap
    val rawW = item?.width?.takeIf { it > 0 }
    val rawH = item?.height?.takeIf { it > 0 }
    val (srcW, srcH) = when {
        rawW != null && rawH != null && bmp != null && ((rawW > rawH) != (bmp.width > bmp.height)) -> rawH to rawW
        rawW != null && rawH != null -> rawW to rawH
        bmp != null -> bmp.width.coerceAtLeast(1) to bmp.height.coerceAtLeast(1)
        else -> 1 to 1
    }
    val (rotW, rotH) = QuickPhotoCropMath.rotatedDimensions(srcW, srcH, cropState.rotationQuarterTurns)
    val pixelBounds = remember(cropState, srcW, srcH) {
        QuickPhotoCropMath.computeTargetPixelBounds(cropState, srcW, srcH)
    }

    // Compute fitted display rect for the rotated image inside canvasBoxSize
    val imageRect = remember(canvasBoxSize, rotW, rotH) {
        if (canvasBoxSize.width <= 0 || canvasBoxSize.height <= 0) {
            ImageDisplayRect(0f, 0f, 1f, 1f)
        } else {
            val padPx = with(density) { 16.dp.toPx() }
            val availW = (canvasBoxSize.width - padPx * 2f).coerceAtLeast(1f)
            val availH = (canvasBoxSize.height - padPx * 2f).coerceAtLeast(1f)
            val imgRatio = rotW.toFloat() / rotH.toFloat().coerceAtLeast(1f)
            val boxRatio = availW / availH
            val drawW: Float
            val drawH: Float
            if (imgRatio > boxRatio) {
                drawW = availW
                drawH = drawW / imgRatio
            } else {
                drawH = availH
                drawW = drawH * imgRatio
            }
            ImageDisplayRect(
                left = (canvasBoxSize.width - drawW) * 0.5f,
                top = (canvasBoxSize.height - drawH) * 0.5f,
                width = drawW,
                height = drawH
            )
        }
    }

    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar: Close, Title + W × H px badge, Reset
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, enabled = !isSaving) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.crop_overlay_close_cd),
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.crop_overlay_title),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = stringResource(
                                R.string.crop_overlay_dims_badge,
                                pixelBounds.outputWidth,
                                pixelBounds.outputHeight
                            ),
                            color = Color(0xFF80D8FF),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                TextButton(
                    enabled = !isSaving && !cropState.isIdentity,
                    onClick = { cropState = QuickPhotoCropState() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = if (cropState.isIdentity) Color.Gray else Color(0xFFFFD54F),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.common_reset),
                        color = if (cropState.isIdentity) Color.Gray else Color(0xFFFFD54F)
                    )
                }
            }

            // Interactive Crop Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .onSizeChanged { canvasBoxSize = it }
                    .pointerInput(imageRect, srcW, srcH, isSaving) {
                        if (isSaving) return@pointerInput
                        detectDragGestures(
                            onDragStart = { startPos ->
                                activeHandle = hitTestCropHandle(
                                    point = startPos,
                                    rect = imageRect,
                                    state = cropState,
                                    hitRadiusPx = handleHitRadiusPx
                                )
                            },
                            onDragEnd = { activeHandle = CropDragHandle.NONE },
                            onDragCancel = { activeHandle = CropDragHandle.NONE },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (activeHandle == CropDragHandle.NONE) return@detectDragGestures
                                val dxNorm = dragAmount.x / imageRect.width.coerceAtLeast(1f)
                                val dyNorm = dragAmount.y / imageRect.height.coerceAtLeast(1f)
                                cropState = QuickPhotoCropMath.dragHandle(
                                    state = cropState,
                                    handle = activeHandle,
                                    dxNorm = dxNorm,
                                    dyNorm = dyNorm,
                                    srcW = srcW,
                                    srcH = srcH
                                )
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val bmp = previewBitmap
                when {
                    loadingPreview -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.crop_loading_preview), color = Color.White)
                    }
                    loadFailed || bmp == null -> Text(
                        text = stringResource(R.string.crop_decode_failed),
                        color = Color(0xFFFF8A80),
                        modifier = Modifier.padding(24.dp)
                    )
                    else -> {
                        val safeScale = QuickPhotoCropMath.straightenSafeScale(
                            width = rotW.toFloat(),
                            height = rotH.toFloat(),
                            straightenDegrees = cropState.straightenDegrees
                        )
                        val imageModifier = Modifier
                            .size(
                                width = with(density) {
                                    (if (cropState.rotationQuarterTurns % 2 == 1) imageRect.height else imageRect.width).toDp()
                                },
                                height = with(density) {
                                    (if (cropState.rotationQuarterTurns % 2 == 1) imageRect.width else imageRect.height).toDp()
                                }
                            )
                            .graphicsLayer {
                                rotationZ = cropState.straightenDegrees
                                scaleX = safeScale
                                scaleY = safeScale
                            }
                            .graphicsLayer {
                                scaleX = if (cropState.flipHorizontal) -1f else 1f
                                scaleY = if (cropState.flipVertical) -1f else 1f
                            }
                            .graphicsLayer {
                                rotationZ = cropState.rotationDegrees.toFloat()
                            }
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = displayName,
                            contentScale = ContentScale.Fit,
                            modifier = imageModifier
                        )

                        // Dimmed mask, rule-of-thirds grid & corner/edge handles
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val cl = imageRect.left + cropState.left * imageRect.width
                            val ct = imageRect.top + cropState.top * imageRect.height
                            val cr = imageRect.left + cropState.right * imageRect.width
                            val cb = imageRect.top + cropState.bottom * imageRect.height
                            val cw = (cr - cl).coerceAtLeast(1f)
                            val ch = (cb - ct).coerceAtLeast(1f)

                            // Outside dimmed scrim using even-odd fill
                            val scrimPath = Path().apply {
                                fillType = PathFillType.EvenOdd
                                addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                                addRect(androidx.compose.ui.geometry.Rect(cl, ct, cr, cb))
                            }
                            drawPath(scrimPath, color = Color.Black.copy(alpha = 0.62f))

                            // Crop box border
                            drawRect(
                                color = Color.White,
                                topLeft = Offset(cl, ct),
                                size = Size(cw, ch),
                                style = Stroke(width = 2.dp.toPx())
                            )

                            // 3x3 Rule-of-thirds grid
                            val gridColor = Color.White.copy(alpha = 0.45f)
                            val gridStroke = 1.dp.toPx()
                            for (i in 1..2) {
                                val gx = cl + cw * (i / 3f)
                                val gy = ct + ch * (i / 3f)
                                drawLine(gridColor, Offset(gx, ct), Offset(gx, cb), strokeWidth = gridStroke)
                                drawLine(gridColor, Offset(cl, gy), Offset(cr, gy), strokeWidth = gridStroke)
                            }

                            // 4 corner L-handles & 4 edge bar handles
                            val handleLen = min(26.dp.toPx(), min(cw, ch) * 0.28f)
                            val edgeLen = min(22.dp.toPx(), min(cw, ch) * 0.25f)
                            val handleStroke = 4.dp.toPx()
                            val hColor = Color(0xFF80D8FF)

                            // Corners
                            drawLine(hColor, Offset(cl, ct), Offset(cl + handleLen, ct), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cl, ct), Offset(cl, ct + handleLen), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cr, ct), Offset(cr - handleLen, ct), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cr, ct), Offset(cr, ct + handleLen), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cl, cb), Offset(cl + handleLen, cb), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cl, cb), Offset(cl, cb - handleLen), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cr, cb), Offset(cr - handleLen, cb), handleStroke, StrokeCap.Round)
                            drawLine(hColor, Offset(cr, cb), Offset(cr, cb - handleLen), handleStroke, StrokeCap.Round)

                            // Edge center bars
                            val midX = (cl + cr) * 0.5f
                            val midY = (ct + cb) * 0.5f
                            drawLine(Color.White, Offset(midX - edgeLen * 0.5f, ct), Offset(midX + edgeLen * 0.5f, ct), handleStroke, StrokeCap.Round)
                            drawLine(Color.White, Offset(midX - edgeLen * 0.5f, cb), Offset(midX + edgeLen * 0.5f, cb), handleStroke, StrokeCap.Round)
                            drawLine(Color.White, Offset(cl, midY - edgeLen * 0.5f), Offset(cl, midY + edgeLen * 0.5f), handleStroke, StrokeCap.Round)
                            drawLine(Color.White, Offset(cr, midY - edgeLen * 0.5f), Offset(cr, midY + edgeLen * 0.5f), handleStroke, StrokeCap.Round)
                        }
                    }
                }

                if (isSaving) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(color = Color(0xFF80D8FF), modifier = Modifier.size(22.dp))
                            Text(stringResource(R.string.crop_saving_progress), color = Color.White)
                        }
                    }
                }
            }

            // Bottom Control Strip
            Surface(color = Color(0xFF101216), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Straighten slider (-45° .. +45°)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.crop_straighten_label),
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        SuiteSlider(
                            value = cropState.straightenDegrees,
                            onValueChange = { deg ->
                                val snapped = if (abs(deg) < 0.7f) 0f else deg
                                cropState = cropState.copy(straightenDegrees = snapped)
                            },
                            valueRange = -QuickPhotoCropMath.MAX_STRAIGHTEN_DEGREES..QuickPhotoCropMath.MAX_STRAIGHTEN_DEGREES,
                            enabled = !isSaving,
                            modifier = Modifier.weight(1f)
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = String.format(Locale.US, "%+.1f°", cropState.straightenDegrees),
                                color = if (abs(cropState.straightenDegrees) > 0.05f) Color(0xFF80D8FF) else Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }

                    // Rotate 90°, Flip H, Flip V
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { cropState = QuickPhotoCropMath.rotateClockwise90(cropState) },
                            enabled = !isSaving,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.RotateRight, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(stringResource(R.string.crop_rotate_90), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { cropState = QuickPhotoCropMath.toggleFlipHorizontal(cropState) },
                            enabled = !isSaving,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Flip, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(stringResource(R.string.crop_flip_h), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { cropState = QuickPhotoCropMath.toggleFlipVertical(cropState) },
                            enabled = !isSaving,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Flip, null, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = 90f })
                            Spacer(Modifier.size(4.dp))
                            Text(stringResource(R.string.crop_flip_v), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // Aspect ratio presets (Free default)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CropAspectPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = cropState.aspectPreset == preset,
                                enabled = !isSaving,
                                onClick = {
                                    cropState = QuickPhotoCropMath.applyAspectPreset(cropState, preset, srcW, srcH)
                                },
                                label = {
                                    val label = if (preset.labelRes != 0) stringResource(preset.labelRes) else preset.labelText
                                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    // Action Buttons (Direct Save vs Studio Apply)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onApplyToStudio != null) {
                            Button(
                                onClick = { onApplyToStudio(cropState) },
                                enabled = !isSaving && previewBitmap != null,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.crop_apply_to_studio_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (onSave != null) {
                            OutlinedButton(
                                onClick = { showReplaceConfirm = true },
                                enabled = !isSaving && previewBitmap != null,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.crop_replace_original_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                onClick = { onSave(cropState, QuickCropSaveMode.SAVE_COPY) },
                                enabled = !isSaving && previewBitmap != null,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.crop_save_copy_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showReplaceConfirm && onSave != null) {
        AlertDialog(
            onDismissRequest = { showReplaceConfirm = false },
            title = { Text(stringResource(R.string.crop_replace_confirm_title)) },
            text = { Text(stringResource(R.string.crop_replace_confirm_body, displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showReplaceConfirm = false
                        onSave(cropState, QuickCropSaveMode.REPLACE_ORIGINAL)
                    }
                ) {
                    Text(stringResource(R.string.crop_replace_original_btn), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

private data class ImageDisplayRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun hitTestCropHandle(
    point: Offset,
    rect: ImageDisplayRect,
    state: QuickPhotoCropState,
    hitRadiusPx: Float
): CropDragHandle {
    val cl = rect.left + state.left * rect.width
    val ct = rect.top + state.top * rect.height
    val cr = rect.left + state.right * rect.width
    val cb = rect.top + state.bottom * rect.height
    val midX = (cl + cr) * 0.5f
    val midY = (ct + cb) * 0.5f

    val candidates = listOf(
        CropDragHandle.TOP_LEFT to Offset(cl, ct),
        CropDragHandle.TOP_RIGHT to Offset(cr, ct),
        CropDragHandle.BOTTOM_LEFT to Offset(cl, cb),
        CropDragHandle.BOTTOM_RIGHT to Offset(cr, cb),
        CropDragHandle.TOP to Offset(midX, ct),
        CropDragHandle.BOTTOM to Offset(midX, cb),
        CropDragHandle.LEFT to Offset(cl, midY),
        CropDragHandle.RIGHT to Offset(cr, midY)
    )
    val best = candidates.minByOrNull { (_, p) -> (point - p).getDistance() }
    if (best != null && (point - best.second).getDistance() <= hitRadiusPx) {
        return best.first
    }
    // Check along edge strips for easy edge dragging
    if (point.y in ct..cb && abs(point.x - cl) <= hitRadiusPx * 0.8f) return CropDragHandle.LEFT
    if (point.y in ct..cb && abs(point.x - cr) <= hitRadiusPx * 0.8f) return CropDragHandle.RIGHT
    if (point.x in cl..cr && abs(point.y - ct) <= hitRadiusPx * 0.8f) return CropDragHandle.TOP
    if (point.x in cl..cr && abs(point.y - cb) <= hitRadiusPx * 0.8f) return CropDragHandle.BOTTOM
    if (point.x in cl..cr && point.y in ct..cb) return CropDragHandle.MOVE
    return CropDragHandle.NONE
}

private fun decodeLocalPreviewUri(context: android.content.Context, uri: Uri, maxSidePx: Int): Bitmap? {
    val bytes = runCatching {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            File(uri.path!!).readBytes()
        } else {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
    }.getOrNull() ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSidePx) sample *= 2
    return BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    )
}
