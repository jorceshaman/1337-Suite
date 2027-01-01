package com.danielsapps.suite1337.ui.camera.photoscan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanAiHandoffPreset
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanArchivalDate
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanArchivalDateCodec
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanReviewState
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full-featured PhotoScan review modal sheet providing:
 * - Magnified `2.5×` loupe 4-corner adjustment (`Adjust Corners`)
 * - Smart Polaroid / vintage border toggle (**Crop to Photo** vs. **Keep Vintage Border**)
 * - Upright rotation (`Rotate 90°` + Auto-Upright badge)
 * - 1-tap non-destructive **Restore Faded Colors / Neutralize Yellow Cast**
 * - 1-tap **GFPGAN Face Restore** and **DDColor B&W Colorize** handoffs
 * - **Sticky Batch Archival Photo Date (`EXIF DateTimeOriginal`)** picker persisted across scans
 * - Save destination selector (Local, `.nomedia`, SAF, NAS/Immich-synced) + Save & Scan Next /
 *   Save & Done / optional Add to PDF Batch
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoScanReviewSheet(
    review: PhotoScanReviewState,
    stickyArchivalDate: PhotoScanArchivalDate?,
    saveTargets: List<ProSaveTarget>,
    selectedSaveTargetId: String,
    isSaving: Boolean,
    onSelectSaveTarget: (String) -> Unit,
    onToggleCropToPhoto: (Boolean) -> Unit,
    onToggleAdjustCorners: (Boolean) -> Unit,
    onCornerChanged: (cornerIndex: Int, normX: Float, normY: Float) -> Unit,
    onCommitCorners: () -> Unit,
    onRotate90: () -> Unit,
    onToggleRestoreVintageColors: () -> Unit,
    onStickyDateChange: (PhotoScanArchivalDate?) -> Unit,
    onSaveAndScanNext: () -> Unit,
    onSaveAndDone: () -> Unit,
    onRetake: () -> Unit,
    onDismiss: () -> Unit,
    onAddToPdfBatch: (() -> Unit)? = null,
    onHandoffToAiEnhancer: ((PhotoScanAiHandoffPreset) -> Unit)? = null
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.photoscan_review_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (review.usedMultiAngleFusion) {
                            stringResource(R.string.photoscan_review_meta_multi, review.framesFusedCount)
                        } else {
                            stringResource(R.string.photoscan_review_meta_single)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (review.autoRotatedApplied) {
                    StatusBadgeChip(text = stringResource(R.string.photoscan_auto_rotated_badge))
                }
            }

            // Preview + Magnified Loupe Corner Adjustment Canvas
            val adjustBitmap = remember(review.isAdjustingCorners, review.baseFusedImage) {
                if (review.isAdjustingCorners) {
                    android.graphics.Bitmap.createBitmap(
                        review.baseFusedImage.width,
                        review.baseFusedImage.height,
                        android.graphics.Bitmap.Config.ARGB_8888
                    ).apply {
                        setPixels(
                            review.baseFusedImage.argb,
                            0,
                            review.baseFusedImage.width,
                            0,
                            0,
                            review.baseFusedImage.width,
                            review.baseFusedImage.height
                        )
                    }
                } else null
            }
            DisposableEffect(adjustBitmap) {
                onDispose {
                    if (adjustBitmap != null && !adjustBitmap.isRecycled) adjustBitmap.recycle()
                }
            }
            val activeBmp = adjustBitmap ?: review.previewBitmap
            val primaryColor = MaterialTheme.colorScheme.primary
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 380.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (!activeBmp.isRecycled) {
                    val aspect = (activeBmp.width.toFloat() / activeBmp.height.coerceAtLeast(1)).coerceIn(0.45f, 2.2f)
                    val imgBmp = remember(activeBmp) { activeBmp.asImageBitmap() }
                    Box(modifier = Modifier.aspectRatio(aspect).clipToBounds()) {
                        Image(
                            bitmap = imgBmp,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (review.isAdjustingCorners) {
                            var activeCorner by remember { mutableIntStateOf(-1) }
                            var loupePt by remember { mutableStateOf<Point2D?>(null) }
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(review.customCornerQuad) {
                                        detectDragGestures(
                                            onDragStart = { off ->
                                                val nx = off.x / size.width.coerceAtLeast(1)
                                                val ny = off.y / size.height.coerceAtLeast(1)
                                                val corners = review.customCornerQuad.asList()
                                                var best = -1
                                                var bestDist = 0.16f
                                                corners.forEachIndexed { idx, p ->
                                                    val d = hypot(p.x - nx, p.y - ny)
                                                    if (d < bestDist) { bestDist = d; best = idx }
                                                }
                                                activeCorner = best
                                                if (best in 0..3) loupePt = corners[best]
                                            },
                                            onDragEnd = { activeCorner = -1; loupePt = null },
                                            onDragCancel = { activeCorner = -1; loupePt = null },
                                            onDrag = { change, _ ->
                                                if (activeCorner in 0..3) {
                                                    change.consume()
                                                    val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    loupePt = Point2D(nx, ny)
                                                    onCornerChanged(activeCorner, nx, ny)
                                                }
                                            }
                                        )
                                    }
                            ) {
                                val pts = review.customCornerQuad.asList().map { Offset(it.x * size.width, it.y * size.height) }
                                val path = Path().apply {
                                    moveTo(pts[0].x, pts[0].y)
                                    lineTo(pts[1].x, pts[1].y)
                                    lineTo(pts[2].x, pts[2].y)
                                    lineTo(pts[3].x, pts[3].y)
                                    close()
                                }
                                drawPath(path, color = primaryColor.copy(alpha = 0.14f))
                                drawPath(path, color = primaryColor, style = Stroke(width = 3.dp.toPx()))
                                pts.forEachIndexed { idx, p ->
                                    val rOut = if (idx == activeCorner) 15.dp.toPx() else 12.dp.toPx()
                                    drawCircle(Color.White, radius = rOut, center = p)
                                    drawCircle(primaryColor, radius = rOut - 3.dp.toPx(), center = p)
                                }
                                val lp = loupePt
                                if (activeCorner in 0..3 && lp != null) {
                                    val loupeR = 46.dp.toPx()
                                    val cx = (lp.x * size.width).coerceIn(loupeR, (size.width - loupeR).coerceAtLeast(loupeR))
                                    val cy = if (lp.y * size.height > loupeR * 2.5f) {
                                        lp.y * size.height - loupeR * 1.9f
                                    } else {
                                        (lp.y * size.height + loupeR * 1.9f).coerceAtMost(size.height - loupeR)
                                    }
                                    val center = Offset(cx, cy)
                                    val zoom = 2.5f
                                    val hw = ((activeBmp.width / zoom) * (loupeR / size.width.coerceAtLeast(1f))).roundToInt().coerceAtLeast(12)
                                    val hh = ((activeBmp.height / zoom) * (loupeR / size.height.coerceAtLeast(1f))).roundToInt().coerceAtLeast(12)
                                    val sx = (lp.x * activeBmp.width).roundToInt()
                                    val sy = (lp.y * activeBmp.height).roundToInt()
                                    val sL = (sx - hw).coerceIn(0, (activeBmp.width - 2).coerceAtLeast(0))
                                    val sT = (sy - hh).coerceIn(0, (activeBmp.height - 2).coerceAtLeast(0))
                                    val sW = (hw * 2).coerceAtMost(activeBmp.width - sL).coerceAtLeast(1)
                                    val sH = (hh * 2).coerceAtMost(activeBmp.height - sT).coerceAtLeast(1)
                                    val circle = Path().apply {
                                        addOval(Rect(center.x - loupeR, center.y - loupeR, center.x + loupeR, center.y + loupeR))
                                    }
                                    clipPath(circle) {
                                        drawImage(
                                            image = imgBmp,
                                            srcOffset = IntOffset(sL, sT),
                                            srcSize = IntSize(sW, sH),
                                            dstOffset = IntOffset((center.x - loupeR).roundToInt(), (center.y - loupeR).roundToInt()),
                                            dstSize = IntSize((loupeR * 2f).roundToInt(), (loupeR * 2f).roundToInt())
                                        )
                                    }
                                    drawCircle(Color.White, radius = loupeR, center = center, style = Stroke(width = 3.dp.toPx()))
                                    drawCircle(primaryColor, radius = loupeR, center = center, style = Stroke(width = 1.5.dp.toPx()))
                                    val cross = 10.dp.toPx()
                                    drawLine(primaryColor, Offset(center.x - cross, center.y), Offset(center.x + cross, center.y), 2.dp.toPx())
                                    drawLine(primaryColor, Offset(center.x, center.y - cross), Offset(center.x, center.y + cross), 2.dp.toPx())
                                }
                            }
                        }
                    }
                }
            }

            // Border Crop + Polaroid badge
            if (review.innerCropBounds != null) {
                if (review.innerCropBounds.isPolaroidChinDetected) {
                    StatusBadgeChip(text = stringResource(R.string.photoscan_polaroid_detected_badge))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = review.cropToInnerPhoto,
                        onClick = { onToggleCropToPhoto(true) },
                        label = { Text(stringResource(R.string.photoscan_border_crop_photo), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = !review.cropToInnerPhoto,
                        onClick = { onToggleCropToPhoto(false) },
                        label = { Text(stringResource(R.string.photoscan_border_keep_vintage), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Geometry & Restore Controls
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        if (review.isAdjustingCorners) onCommitCorners() else onToggleAdjustCorners(true)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (review.isAdjustingCorners) R.string.photoscan_done_corners_btn
                            else R.string.photoscan_adjust_corners_btn
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(onClick = onRotate90, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.photoscan_rotate_90_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilterChip(
                    selected = review.restoreVintageColors,
                    onClick = onToggleRestoreVintageColors,
                    leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    label = { Text(stringResource(R.string.photoscan_restore_vintage_btn), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            // 1-tap AI Handoff: GFPGAN Face Restore & DDColor B&W Colorize
            if (onHandoffToAiEnhancer != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onHandoffToAiEnhancer(PhotoScanAiHandoffPreset.GFPGAN_FACE_RESTORE) },
                        enabled = !isSaving,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FaceRetouchingNatural, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.photoscan_ai_gfpgan_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { onHandoffToAiEnhancer(PhotoScanAiHandoffPreset.DDCOLOR_BW_COLORIZE) },
                        enabled = !isSaving,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.ColorLens, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.photoscan_ai_ddcolor_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Sticky Batch Archival Photo Date (EXIF DateTimeOriginal)
            StickyArchivalDateCard(
                currentDate = stickyArchivalDate,
                onDateChange = onStickyDateChange
            )

            // Save Destination Dropdown (Local, .nomedia, SAF, NAS/Immich-synced)
            if (saveTargets.isNotEmpty()) {
                val activeTarget = saveTargets.firstOrNull { it.id == selectedSaveTargetId } ?: saveTargets.first()
                SettingsDropdownRow(
                    title = stringResource(R.string.photoscan_dest_label),
                    options = saveTargets,
                    selectedOption = activeTarget,
                    optionLabel = { it.displayLabel },
                    onOptionSelected = { onSelectSaveTarget(it.id) }
                )
            }

            // Action Buttons
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = onSaveAndScanNext,
                    enabled = !isSaving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.photoscan_save_next_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onSaveAndDone,
                    enabled = !isSaving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.photoscan_save_done_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onAddToPdfBatch != null) {
                    OutlinedButton(
                        onClick = onAddToPdfBatch,
                        enabled = !isSaving,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.photoscan_add_pdf_batch_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextButton(
                    onClick = onRetake,
                    enabled = !isSaving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.photoscan_retake_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StickyArchivalDateCard(
    currentDate: PhotoScanArchivalDate?,
    onDateChange: (PhotoScanArchivalDate?) -> Unit
) {
    var yearText by remember { mutableStateOf(currentDate?.year?.toString().orEmpty()) }
    var monthText by remember { mutableStateOf(currentDate?.month?.toString().orEmpty()) }
    var dayText by remember { mutableStateOf(currentDate?.day?.toString().orEmpty()) }

    LaunchedEffect(currentDate) {
        if (currentDate != null) {
            yearText = currentDate.year.toString()
            monthText = currentDate.month.toString()
            dayText = currentDate.day.toString()
        } else {
            yearText = ""
            monthText = ""
            dayText = ""
        }
    }

    fun tryApply(yStr: String, mStr: String, dStr: String) {
        val y = yStr.toIntOrNull() ?: return
        if (y !in PhotoScanArchivalDateCodec.MIN_YEAR..PhotoScanArchivalDateCodec.MAX_YEAR) return
        val m = (mStr.toIntOrNull() ?: 1).coerceIn(1, 12)
        val d = (dStr.toIntOrNull() ?: 1).coerceIn(1, 31)
        onDateChange(PhotoScanArchivalDateCodec.clamp(PhotoScanArchivalDate(y, m, d)))
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.photoscan_archival_date_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.photoscan_archival_date_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (currentDate != null) {
                    TextButton(
                        onClick = { onDateChange(null) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.photoscan_archival_clear_btn))
                    }
                }
            }

            StatusBadgeChip(
                text = if (currentDate != null) {
                    stringResource(
                        R.string.photoscan_archival_date_active,
                        PhotoScanArchivalDateCodec.formatIsoDate(currentDate)
                    )
                } else {
                    stringResource(R.string.photoscan_archival_date_unset)
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = yearText,
                    onValueChange = { raw ->
                        val clean = raw.filter { it.isDigit() }.take(4)
                        yearText = clean
                        if (clean.length == 4) tryApply(clean, monthText, dayText)
                    },
                    label = { Text(stringResource(R.string.photoscan_archival_year_label), maxLines = 1) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1.4f)
                )
                OutlinedTextField(
                    value = monthText,
                    onValueChange = { raw ->
                        val clean = raw.filter { it.isDigit() }.take(2)
                        monthText = clean
                        tryApply(yearText, clean, dayText)
                    },
                    label = { Text(stringResource(R.string.photoscan_archival_month_label), maxLines = 1) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = dayText,
                    onValueChange = { raw ->
                        val clean = raw.filter { it.isDigit() }.take(2)
                        dayText = clean
                        tryApply(yearText, monthText, clean)
                    },
                    label = { Text(stringResource(R.string.photoscan_archival_day_label), maxLines = 1) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    1975 to R.string.photoscan_archival_decade_1970s,
                    1985 to R.string.photoscan_archival_decade_1980s,
                    1995 to R.string.photoscan_archival_decade_1990s,
                    2005 to R.string.photoscan_archival_decade_2000s
                ).forEach { (yr, labelRes) ->
                    FilterChip(
                        selected = currentDate?.year == yr,
                        onClick = {
                            val m = currentDate?.month ?: 6
                            val d = currentDate?.day ?: 15
                            onDateChange(PhotoScanArchivalDateCodec.clamp(PhotoScanArchivalDate(yr, m, d)))
                        },
                        label = { Text(stringResource(labelRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}
