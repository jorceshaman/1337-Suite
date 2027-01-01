package com.danielsapps.suite1337.ui.viewer

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MotionPhotoOperations
import com.danielsapps.suite1337.core.media.MotionPhotoProbe
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MotionPhotoToolsSheet(
    photoUri: Uri,
    operations: MotionPhotoOperations,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var probe by remember(photoUri) { mutableStateOf<MotionPhotoProbe?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var frameOffsetMs by remember { mutableFloatStateOf(500f) }
    var keepMotionClip by remember { mutableStateOf(true) }

    LaunchedEffect(photoUri) {
        probe = runCatching { operations.probe(photoUri) }.getOrNull()
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { vidUri ->
        if (vidUri != null) {
            scope.launch {
                isWorking = true
                runCatching { operations.muxStillAndVideoToMotionPhoto(photoUri, vidUri) }
                    .onSuccess { statusText = resources.getString(R.string.motion_photo_mux_saved) }
                    .onFailure { statusText = it.message }
                isWorking = false
            }
        }
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.viewer_action_motion_photo_tools), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (isWorking) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            val p = probe
            if (p?.isMotionPhoto == true) {
                Text(stringResource(R.string.motion_photo_detected_fmt, p.videoLengthBytes / 1024L), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !isWorking, onClick = {
                        scope.launch {
                            isWorking = true
                            runCatching { operations.extractVideo(photoUri) }
                                .onSuccess { statusText = resources.getString(R.string.motion_photo_video_saved) }
                                .onFailure { statusText = it.message }
                            isWorking = false
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.motion_photo_btn_extract_mp4))
                    }
                    OutlinedButton(enabled = !isWorking, onClick = {
                        scope.launch {
                            isWorking = true
                            runCatching { operations.saveCleanStill(photoUri) }
                                .onSuccess { statusText = resources.getString(R.string.motion_photo_still_saved) }
                                .onFailure { statusText = it.message }
                            isWorking = false
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.motion_photo_btn_save_still))
                    }
                }
                Text(stringResource(R.string.motion_photo_frame_ms_fmt, frameOffsetMs.toInt()), style = MaterialTheme.typography.labelLarge)
                SuiteSlider(value = frameOffsetMs, onValueChange = { frameOffsetMs = it }, valueRange = 0f..3000f)
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.motion_photo_keep_clip))
                    SuiteSwitch(checked = keepMotionClip, onCheckedChange = { keepMotionClip = it })
                }
                OutlinedButton(enabled = !isWorking, onClick = {
                    scope.launch {
                        isWorking = true
                        runCatching { operations.promoteFrameToPrimaryStill(photoUri, frameOffsetMs.toLong() * 1000L, keepMotionClip) }
                            .onSuccess { statusText = resources.getString(R.string.motion_photo_frame_promoted) }
                            .onFailure { statusText = it.message }
                        isWorking = false
                    }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.motion_photo_btn_promote_frame))
                }
            } else {
                Text(stringResource(R.string.motion_photo_not_detected), style = MaterialTheme.typography.bodySmall)
                Button(enabled = !isWorking, onClick = {
                    videoPicker.launch(arrayOf("video/mp4"))
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.motion_photo_btn_mux_video))
                }
            }
            statusText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}
