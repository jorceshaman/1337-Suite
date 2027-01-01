package com.danielsapps.suite1337.ui.studio.portrait

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import kotlin.math.hypot
import kotlin.math.max

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BestTakeScreen(
    viewModel: BestTakeViewModel,
    initialUris: List<Uri> = emptyList(),
    onOpenModelManager: ((LocalAiCapability) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.loadFrames(uris)
    }

    LaunchedEffect(initialUris) {
        if (initialUris.size >= 2 && state.frameUris.isEmpty()) {
            viewModel.loadFrames(initialUris)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.best_take_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = stringResource(R.string.best_take_add_photos))
                    }
                    if (state.previewBitmap != null) {
                        IconButton(onClick = viewModel::exportBestTake, enabled = !state.isExporting) {
                            Icon(Icons.Default.SaveAlt, contentDescription = stringResource(R.string.best_take_save_btn))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .navigationBarsPadding()
        ) {
            if (state.isAnalyzing || state.isCompositing || state.isExporting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val preview = state.previewBitmap
            if (preview == null && !state.isAnalyzing) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.best_take_empty_prompt), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(
                            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                            Text(" " + stringResource(R.string.best_take_add_photos))
                        }
                    }
                }
                return@Column
            }

            if (preview != null && state.frameWidth > 0 && state.frameHeight > 0) {
                val imgBmp = remember(preview) { preview.asImageBitmap() }
                val aspect = (state.frameWidth.toFloat() / state.frameHeight.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 1.85f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .heightIn(max = 360.dp)
                        .aspectRatio(aspect, matchHeightConstraintsFirst = true)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                        .align(Alignment.CenterHorizontally)
                ) {
                    Image(bitmap = imgBmp, contentDescription = stringResource(R.string.best_take_title), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(state.people, state.frameWidth, state.frameHeight) {
                                detectTapGestures { tap ->
                                    val px = (tap.x / size.width.coerceAtLeast(1)) * state.frameWidth
                                    val py = (tap.y / size.height.coerceAtLeast(1)) * state.frameHeight
                                    val hit = state.people.minByOrNull { hypot(it.baseFace.centerX - px, it.baseFace.centerY - py) }
                                    if (hit != null && hypot(hit.baseFace.centerX - px, hit.baseFace.centerY - py) <= max(hit.baseFace.width, hit.baseFace.height) * 0.9f) {
                                        viewModel.selectPerson(hit.personId)
                                    }
                                }
                            }
                    ) {
                        val sx = size.width / state.frameWidth.toFloat()
                        val sy = size.height / state.frameHeight.toFloat()
                        state.people.forEach { person ->
                            val selected = person.personId == state.selectedPersonId
                            val cx = person.baseFace.centerX * sx
                            val cy = person.baseFace.centerY * sy
                            val r = max(person.baseFace.width * sx, person.baseFace.height * sy) * 0.56f
                            drawCircle(
                                color = if (selected) Color(0xFFFFD54F) else Color.White.copy(alpha = 0.8f),
                                radius = r,
                                center = Offset(cx, cy),
                                style = Stroke(width = if (selected) 3.5.dp.toPx() else 2.dp.toPx())
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusBadgeChip(
                        text = stringResource(R.string.ai_badge_yunet) +
                            if (state.usedYuNetOnnx) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                    )
                    if (state.swapCount > 0) {
                        StatusBadgeChip(text = stringResource(R.string.best_take_swaps_count_fmt, state.swapCount))
                    }
                }
                if (!state.usedYuNetOnnx && onOpenModelManager != null) {
                    OutlinedButton(onClick = { onOpenModelManager(LocalAiCapability.FACE_LANDMARKS) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Text(" " + stringResource(R.string.ai_action_download_model))
                    }
                }

                if (state.isAnalyzing) {
                    Text(stringResource(R.string.best_take_status_analyzing, state.frameUris.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                } else if (state.people.isNotEmpty()) {
                    Text(stringResource(R.string.best_take_hint_tap_ring), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                // Base frame switcher
                if (state.frameUris.size >= 2) {
                    Text(stringResource(R.string.best_take_base_photo), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.frameUris.indices.forEach { idx ->
                            FilterChip(
                                selected = state.baseFrameIndex == idx,
                                onClick = { viewModel.switchBaseFrame(idx) },
                                label = { Text(stringResource(R.string.best_take_frame_fmt, idx + 1)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                // Person selector + selectable expression thumbnails
                val selectedPerson = state.people.firstOrNull { it.personId == state.selectedPersonId } ?: state.people.firstOrNull()
                if (state.people.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.people.forEach { person ->
                            FilterChip(
                                selected = selectedPerson?.personId == person.personId,
                                onClick = { viewModel.selectPerson(person.personId) },
                                label = { Text(stringResource(R.string.best_take_person_fmt, person.personId + 1)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                if (selectedPerson != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        selectedPerson.candidates.forEach { cand ->
                            val isSelected = cand.frameIndex == selectedPerson.selectedFrameIndex
                            val thumbBmp = remember(cand.thumbnail) { cand.thumbnail.asImageBitmap() }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.clickable {
                                    viewModel.selectCandidateExpression(selectedPerson.personId, cand.frameIndex)
                                }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clip(CircleShape)
                                        .border(
                                            width = if (isSelected) 3.5.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            shape = CircleShape
                                        )
                                ) {
                                    Image(bitmap = thumbBmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                }
                                Text(
                                    text = if (cand.isBest) stringResource(R.string.best_take_badge_best)
                                    else stringResource(R.string.best_take_frame_fmt, cand.frameIndex + 1),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (cand.isBest || isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                state.exportedUri?.let { uri ->
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.best_take_status_saved, uri.lastPathSegment ?: "best_take.jpg"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                val errText = state.errorRes?.let { stringResource(it) } ?: state.errorMessage
                if (errText != null) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (state.errorRes != null) errText else stringResource(R.string.best_take_err_failed, errText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (preview != null) {
                    Button(
                        onClick = viewModel::exportBestTake,
                        enabled = !state.isExporting,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Text(" " + stringResource(R.string.best_take_save_btn))
                    }
                }
            }
        }
    }
}
