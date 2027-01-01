package com.danielsapps.suite1337.ui.camera.pro

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.burst.AddMeAlignmentTelemetry
import com.danielsapps.suite1337.core.camera.burst.AddMeSessionStage
import com.danielsapps.suite1337.core.camera.burst.MultiExposureBlendMode
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.burst.VirtualNdStrength
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders the semi-transparent AR ghost overlay for `"Add Me"` Step 2 (or Multiple Exposure
 * onion-skin preview) plus the interactive homography alignment ring guiding the second shooter
 * onto Frame A's background plane.
 */
@Composable
fun AddMeAndOnionViewfinderOverlay(
    state: ProCameraUiState,
    addMeGhostBitmap: Bitmap?,
    onionSkinBitmap: Bitmap?,
    onGhostAlphaChange: (Float) -> Unit,
    onToggleSaveFrameB: (Boolean) -> Unit,
    onRetakeFrameA: () -> Unit,
    onCancelAddMe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Onion-skin live blend preview during Multiple Exposure
        if (state.computationalMode == ProComputationalMode.MULTIPLE_EXPOSURE && onionSkinBitmap != null && !onionSkinBitmap.isRecycled) {
            val bmp = remember(onionSkinBitmap) { onionSkinBitmap.asImageBitmap() }
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = state.onionSkinAlpha.coerceIn(0.1f, 0.9f),
                modifier = Modifier.fillMaxSize()
            )
        }

        // Semi-transparent aligned AR ghost of Frame A during Add Me Step 2
        if (state.computationalMode == ProComputationalMode.ADD_ME &&
            state.addMeStage == AddMeSessionStage.READY_FOR_FRAME_B &&
            addMeGhostBitmap != null && !addMeGhostBitmap.isRecycled
        ) {
            val ghostImg = remember(addMeGhostBitmap) { addMeGhostBitmap.asImageBitmap() }
            Image(
                bitmap = ghostImg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = state.addMeGhostAlpha.coerceIn(0.15f, 0.90f),
                modifier = Modifier.fillMaxSize()
            )
            AddMeHomographyAlignmentRing(
                telemetry = state.addMeTelemetry,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Step guidance & busy banners for Add Me
        if (state.computationalMode == ProComputationalMode.ADD_ME) {
            val stage = state.addMeStage
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 112.dp, start = 16.dp, end = 16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    when (stage) {
                        AddMeSessionStage.IDLE, AddMeSessionStage.READY_FOR_FRAME_A -> {
                            Text(
                                text = stringResource(R.string.pro_camera_add_me_step1_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(0xFFFFD54F),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.pro_camera_add_me_step1_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        AddMeSessionStage.EXTRACTING_SUBJECT_A -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = Color(0xFFFFD54F),
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.pro_camera_add_me_extracting),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        AddMeSessionStage.READY_FOR_FRAME_B -> {
                            val ready = state.addMeTelemetry.isAligned
                            Text(
                                text = stringResource(R.string.pro_camera_add_me_step2_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (ready) Color(0xFF00E676) else Color(0xFFFFD54F),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(
                                    if (ready) R.string.pro_camera_add_me_aligned_ready
                                    else R.string.pro_camera_add_me_align_guide
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ready) Color(0xFF00E676) else Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.pro_camera_add_me_ghost_opacity_fmt,
                                        (state.addMeGhostAlpha * 100f).roundToInt()
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                                SuiteSlider(
                                    value = state.addMeGhostAlpha,
                                    onValueChange = onGhostAlphaChange,
                                    valueRange = 0.15f..0.90f,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Checkbox(
                                        checked = state.addMeSaveFrameB,
                                        onCheckedChange = onToggleSaveFrameB
                                    )
                                    Text(
                                        text = stringResource(R.string.pro_camera_add_me_save_frame_b),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(onClick = onRetakeFrameA, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.pro_camera_add_me_retake_a), color = Color.White)
                                }
                                TextButton(onClick = onCancelAddMe, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.pro_camera_add_me_cancel), color = Color.White)
                                }
                            }
                        }

                        AddMeSessionStage.COMPOSITING_FINAL -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = Color(0xFF00E676),
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.pro_camera_add_me_compositing),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMeHomographyAlignmentRing(
    telemetry: AddMeAlignmentTelemetry,
    modifier: Modifier = Modifier
) {
    val ringColor = if (telemetry.isAligned) Color(0xFF00E676) else Color(0xFFFFD54F)
    Canvas(modifier = modifier.size(132.dp)) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val targetR = size.minDimension * 0.36f
        // Fixed target alignment ring
        drawCircle(
            color = ringColor.copy(alpha = 0.85f),
            radius = targetR,
            center = Offset(cx, cy),
            style = Stroke(width = if (telemetry.isAligned) 5f else 3f)
        )
        // Crosshair ticks
        drawLine(Color.White.copy(alpha = 0.45f), Offset(cx - targetR - 8f, cy), Offset(cx - targetR + 6f, cy), 2f)
        drawLine(Color.White.copy(alpha = 0.45f), Offset(cx + targetR - 6f, cy), Offset(cx + targetR + 8f, cy), 2f)
        drawLine(Color.White.copy(alpha = 0.45f), Offset(cx, cy - targetR - 8f), Offset(cx, cy - targetR + 6f), 2f)
        drawLine(Color.White.copy(alpha = 0.45f), Offset(cx, cy + targetR - 6f), Offset(cx, cy + targetR + 8f), 2f)

        // Dynamic live camera offset marker
        val offX = (telemetry.dxNorm * targetR * 4.5f).coerceIn(-targetR * 0.9f, targetR * 0.9f)
        val offY = (telemetry.dyNorm * targetR * 4.5f).coerceIn(-targetR * 0.9f, targetR * 0.9f)
        val dotCenter = Offset(cx + offX, cy + offY)
        drawCircle(
            color = ringColor,
            radius = if (telemetry.isAligned) 10f else 8f,
            center = dotCenter
        )
        // Rotation tick indicator on inner marker
        val rad = Math.toRadians(telemetry.rotationDeg.toDouble())
        val dx = (cos(rad) * 18.0).toFloat()
        val dy = (sin(rad) * 18.0).toFloat()
        drawLine(ringColor, Offset(dotCenter.x - dx, dotCenter.y - dy), Offset(dotCenter.x + dx, dotCenter.y + dy), 2.5f)
    }
}

/**
 * Compact computational mode bar + contextual options row inside `ProCameraControlsPanel`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProComputationalModeBar(
    state: ProCameraUiState,
    onSelectMode: (ProComputationalMode) -> Unit,
    onSelectNdStrength: (VirtualNdStrength) -> Unit,
    onSelectMultiExpBlend: (MultiExposureBlendMode) -> Unit,
    onSelectMultiExpTarget: (Int) -> Unit,
    onOnionAlphaChange: (Float) -> Unit,
    onFinishMultiExposure: () -> Unit,
    onResetMultiExposure: () -> Unit,
    onSelectAstroFrames: (Int) -> Unit,
    onOpenQueue: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProComputationalMode.entries.filter {
                it != ProComputationalMode.PHOTO_SCAN || state.isPhotoScanFeatureEnabled
            }.forEach { mode ->
                val selected = state.computationalMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { onSelectMode(mode) },
                    label = {
                        Text(
                            text = stringResource(mode.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.White.copy(alpha = 0.08f),
                        labelColor = Color.White.copy(alpha = 0.86f),
                        selectedContainerColor = Color(0xFF29B6F6),
                        selectedLabelColor = Color.Black
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Active background merge badge with 1-tap Queue jump
        val mergePct = state.activeBackgroundMergePercent
        if (mergePct != null || state.activeBackgroundMergeCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                StatusBadgeChip(text = stringResource(R.string.pro_camera_burst_merging_badge, mergePct ?: 0))
                if (onOpenQueue != null) {
                    TextButton(onClick = onOpenQueue, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pro_camera_open_queue_btn), color = Color(0xFF29B6F6))
                    }
                }
            }
        }

        when (state.computationalMode) {
            ProComputationalMode.VIRTUAL_ND -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VirtualNdStrength.entries.forEach { nd ->
                        FilterChip(
                            selected = state.virtualNdStrength == nd,
                            onClick = { onSelectNdStrength(nd) },
                            label = { Text(stringResource(nd.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color.White.copy(alpha = 0.10f),
                                labelColor = Color.White,
                                selectedContainerColor = Color(0xFFFFD54F),
                                selectedLabelColor = Color.Black
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            ProComputationalMode.MULTIPLE_EXPOSURE -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    StatusBadgeChip(
                        text = stringResource(
                            R.string.pro_camera_multi_exp_shots_fmt,
                            state.multiExposureCapturedCount,
                            state.multiExposureTargetShots
                        )
                    )
                    listOf(2, 3, 4, 5).forEach { count ->
                        FilterChip(
                            selected = state.multiExposureTargetShots == count,
                            onClick = { onSelectMultiExpTarget(count) },
                            label = { Text(stringResource(R.string.pro_camera_multi_exp_target_fmt, count), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    MultiExposureBlendMode.entries.forEach { bm ->
                        FilterChip(
                            selected = state.multiExposureBlendMode == bm,
                            onClick = { onSelectMultiExpBlend(bm) },
                            label = { Text(stringResource(bm.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    if (state.multiExposureCapturedCount > 0) {
                        TextButton(onClick = onFinishMultiExposure, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pro_camera_multi_exp_finish), color = Color(0xFF00E676))
                        }
                        TextButton(onClick = onResetMultiExposure, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pro_camera_multi_exp_reset), color = Color.White)
                        }
                    }
                }
                if (state.multiExposureCapturedCount > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                R.string.pro_camera_onion_opacity_fmt,
                                (state.onionSkinAlpha * 100f).roundToInt()
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                        SuiteSlider(
                            value = state.onionSkinAlpha,
                            onValueChange = onOnionAlphaChange,
                            valueRange = 0.15f..0.85f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            ProComputationalMode.ASTRO_TRIPOD -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusBadgeChip(
                        text = stringResource(
                            if (state.spiritLevel.isTripodStable) R.string.pro_camera_astro_tripod_ready
                            else R.string.pro_camera_astro_handheld_warn
                        )
                    )
                    listOf(8, 12, 16, 24).forEach { frames ->
                        FilterChip(
                            selected = state.astroTargetFrames == frames,
                            onClick = { onSelectAstroFrames(frames) },
                            label = { Text(stringResource(R.string.pro_camera_astro_frames_fmt, frames), maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = Color.White.copy(alpha = 0.10f),
                                labelColor = Color.White,
                                selectedContainerColor = Color(0xFFFFD54F),
                                selectedLabelColor = Color.Black
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            else -> Unit
        }
    }
}
