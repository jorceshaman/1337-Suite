package com.danielsapps.suite1337.ui.camera.pro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraEnhance
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.pro.ProCameraMode
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.ui.camera.photoscan.PhotoScanGlareToggleChip
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingColor
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingWorkspace
import com.danielsapps.suite1337.core.camera.pro.FramingGridMode
import com.danielsapps.suite1337.core.camera.pro.ProCameraMathAndPolicies
import com.danielsapps.suite1337.core.camera.pro.SpiritLevelState
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ProFramingGridOverlay(
    mode: FramingGridMode,
    modifier: Modifier = Modifier
) {
    if (mode == FramingGridMode.NONE) return
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val lineColor = Color.White.copy(alpha = 0.36f)
        val stroke = 1.2f
        when (mode) {
            FramingGridMode.NONE -> Unit
            FramingGridMode.RULE_OF_THIRDS -> {
                for (i in 1..2) {
                    val x = w * i / 3f
                    val y = h * i / 3f
                    drawLine(lineColor, Offset(x, 0f), Offset(x, h), stroke)
                    drawLine(lineColor, Offset(0f, y), Offset(w, y), stroke)
                }
            }
            FramingGridMode.GOLDEN_RATIO -> {
                val phi1 = 0.382f
                val phi2 = 0.618f
                drawLine(lineColor, Offset(w * phi1, 0f), Offset(w * phi1, h), stroke)
                drawLine(lineColor, Offset(w * phi2, 0f), Offset(w * phi2, h), stroke)
                drawLine(lineColor, Offset(0f, h * phi1), Offset(w, h * phi1), stroke)
                drawLine(lineColor, Offset(0f, h * phi2), Offset(w, h * phi2), stroke)
            }
            FramingGridMode.CENTER_CROSS -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                val arm = 22f
                drawLine(lineColor, Offset(cx - arm, cy), Offset(cx + arm, cy), 2f)
                drawLine(lineColor, Offset(cx, cy - arm), Offset(cx, cy + arm), 2f)
            }
            FramingGridMode.SQUARE -> {
                val side = minOf(w, h)
                val left = (w - side) * 0.5f
                val top = (h - side) * 0.5f
                val mask = Color.Black.copy(alpha = 0.45f)
                if (left > 0f) {
                    drawRect(mask, Offset.Zero, Size(left, h))
                    drawRect(mask, Offset(left + side, 0f), Size(left, h))
                }
                if (top > 0f) {
                    drawRect(mask, Offset(0f, 0f), Size(w, top))
                    drawRect(mask, Offset(0f, top + side), Size(w, top))
                }
                drawRect(lineColor, Offset(left, top), Size(side, side), style = Stroke(2f))
            }
        }
    }
}

@Composable
fun ProFocusPeakingOverlay(
    workspace: FocusPeakingWorkspace,
    generation: Long,
    peakingColor: FocusPeakingColor,
    modifier: Modifier = Modifier
) {
    if (peakingColor == FocusPeakingColor.OFF) return
    val baseColor = Color(peakingColor.argbHex)
    Canvas(modifier = modifier) {
        if (generation < 0L) return@Canvas
        val cols = FocusPeakingWorkspace.GRID_COLS
        val rows = FocusPeakingWorkspace.GRID_ROWS
        val cellW = size.width / cols.toFloat()
        val cellH = size.height / rows.toFloat()
        val grid = workspace.edgeGrid
        val sz = Size(cellW + 0.6f, cellH + 0.6f)
        for (r in 0 until rows) {
            val rowOff = r * cols
            val y = r * cellH
            for (c in 0 until cols) {
                val mag = grid[rowOff + c].toInt() and 0x7F
                if (mag >= FocusPeakingWorkspace.EDGE_THRESHOLD) {
                    val alpha = ((mag - FocusPeakingWorkspace.EDGE_THRESHOLD) / 60f).coerceIn(0.35f, 0.90f)
                    drawRect(
                        color = baseColor.copy(alpha = alpha),
                        topLeft = Offset(c * cellW, y),
                        size = sz
                    )
                }
            }
        }
    }
}

@Composable
fun ProSpiritLevelOverlay(
    level: SpiritLevelState,
    modifier: Modifier = Modifier
) {
    val activeColor = if (level.isLevel) Color(0xFF00E676) else Color.White.copy(alpha = 0.85f)
    val rollLabel = String.format(Locale.US, "%.1f", abs(level.rollDeg))
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(160.dp, 64.dp)) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            // Horizon reference ticks
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cx - 64f, cy), Offset(cx - 34f, cy), 2f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cx + 34f, cy), Offset(cx + 64f, cy), 2f)
            // Roll-tilted inner line
            val rad = Math.toRadians(level.rollDeg.toDouble())
            val dx = (cos(rad) * 32.0).toFloat()
            val dy = (sin(rad) * 32.0).toFloat()
            drawLine(activeColor, Offset(cx - dx, cy - dy), Offset(cx + dx, cy + dy), 3f)
            // Pitch offset marker
            val pitchY = (cy + (level.pitchDeg / 30f).coerceIn(-1f, 1f) * 20f)
            drawCircle(activeColor, radius = 4f, center = Offset(cx, pitchY))
        }
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(top = 4.dp)
        ) {
            Text(
                text = stringResource(R.string.pro_camera_level_deg, rollLabel),
                style = MaterialTheme.typography.labelSmall,
                color = activeColor,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
fun ProStereoAudioMeter(
    leftDbfs: Float,
    rightDbfs: Float,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.Black.copy(alpha = 0.68f),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .width(168.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AudioMeterRow(
                label = stringResource(R.string.pro_camera_meter_left),
                dbfs = leftDbfs
            )
            AudioMeterRow(
                label = stringResource(R.string.pro_camera_meter_right),
                dbfs = rightDbfs
            )
        }
    }
}

@Composable
private fun AudioMeterRow(label: String, dbfs: Float) {
    val norm = ((dbfs - ProCameraMathAndPolicies.MIN_DBFS) /
        (ProCameraMathAndPolicies.MAX_DBFS - ProCameraMathAndPolicies.MIN_DBFS)).coerceIn(0f, 1f)
    val barColor = when {
        dbfs >= -3f -> Color(0xFFFF5252)
        dbfs >= -12f -> Color(0xFFFFD54F)
        else -> Color(0xFF00E676)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(6.dp)
                .background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(3.dp))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(norm)
                    .height(6.dp)
                    .background(barColor, RoundedCornerShape(3.dp))
            )
        }
        Text(
            text = stringResource(R.string.pro_camera_dbfs_value, dbfs.roundToInt()),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.85f)
        )
    }
}

@Composable
fun ProTouchFocusReticle(
    locked: Boolean,
    modifier: Modifier = Modifier
) {
    val color = if (locked) Color(0xFFFFD54F) else Color(0xFF00E676)
    Box(
        modifier = modifier
            .size(64.dp)
            .border(2.dp, color, CircleShape)
    )
}

@Composable
fun ProCountdownOverlay(
    seconds: Int,
    fromPalm: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = seconds.toString(),
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            if (fromPalm) {
                Text(
                    text = stringResource(R.string.pro_camera_badge_palm_countdown, seconds),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFFFD54F)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopHudAndBadges(
    state: ProCameraUiState,
    hasCameraPermission: Boolean,
    histogramWorkspace: HistogramWorkspace,
    histGen: Long,
    onBack: () -> Unit,
    onOpenIngest: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleZebra: () -> Unit,
    photoScanGlareRemovalEnabled: Boolean = true,
    onTogglePhotoScanGlareRemoval: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.pro_camera_back_cd),
                    tint = Color.White
                )
            }
            Text(
                text = stringResource(R.string.pro_camera_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onOpenIngest, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.CameraEnhance,
                    contentDescription = stringResource(R.string.pro_camera_ingest_cd),
                    tint = Color(0xFFFFD54F)
                )
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(R.string.pro_camera_settings_cd),
                    tint = Color.White
                )
            }
        }

        if (state.computationalMode == ProComputationalMode.PHOTO_SCAN) {
            PhotoScanGlareToggleChip(
                enabled = photoScanGlareRemovalEnabled,
                onToggle = onTogglePhotoScanGlareRemoval,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            val fmtDec = state.resolvedFormatDecision
            val activeLens = state.activeLens
            if (fmtDec?.degradedFromRaw == true && activeLens != null) {
                StatusBadgeChip(
                    text = stringResource(
                        R.string.pro_camera_badge_raw_degraded,
                        activeLens.zoomBadge,
                        stringResource(fmtDec.effectiveFormat.labelRes)
                    )
                )
            }
            val resMp = state.resolvedResolutionDecision?.targetSize?.roundedMegapixels ?: activeLens?.maxAvailableMp
            if (resMp != null) {
                StatusBadgeChip(text = stringResource(R.string.pro_camera_res_mp_badge, resMp))
            }
            if (state.aeAfLocked) {
                StatusBadgeChip(text = stringResource(R.string.pro_camera_badge_ae_af_locked))
            }
            if (state.mode == ProCameraMode.VIDEO && state.videoAudioPolicy.showMutedFallbackBadge) {
                StatusBadgeChip(text = stringResource(R.string.pro_camera_badge_muted_video))
            }
            if (state.hlgFallbackActive) {
                StatusBadgeChip(text = stringResource(R.string.pro_camera_badge_hlg_fallback))
            }
            state.selectedLut?.let { lut ->
                StatusBadgeChip(text = stringResource(R.string.pro_camera_badge_lut_monitor, lut.displayName))
            }
            state.lutBakePercent?.let { pct ->
                StatusBadgeChip(text = stringResource(R.string.pro_camera_badge_baking_lut, pct))
            }
            if (state.isRecording) {
                val mm = state.recordingElapsedSec / 60
                val ss = state.recordingElapsedSec % 60
                StatusBadgeChip(
                    text = stringResource(
                        R.string.pro_camera_badge_recording,
                        String.format(Locale.US, "%02d:%02d", mm, ss)
                    )
                )
            }
        }

        if (state.importedShots.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.pro_camera_ingest_banner_count,
                            state.importedShots.size,
                            state.importedShots.size
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onOpenIngest, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pro_camera_ingest_open_develop))
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            if (state.showHistogram && hasCameraPermission) {
                LiveHistogramOverlayCard(
                    workspace = histogramWorkspace,
                    generation = histGen,
                    showClippingZebra = state.showZebra,
                    onToggleClippingZebra = onToggleZebra,
                    modifier = Modifier.width(210.dp)
                )
            }
            if (state.mode == ProCameraMode.VIDEO && state.videoAudioPolicy.recordAudioTrack) {
                ProStereoAudioMeter(
                    leftDbfs = state.stereoLeftDbfs,
                    rightDbfs = state.stereoRightDbfs
                )
            }
        }
    }
}
