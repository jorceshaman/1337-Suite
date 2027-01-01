package com.danielsapps.suite1337.ui.music

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioReplayGainParserAndWriter
import com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer
import com.danielsapps.suite1337.core.media.AudioSpectrogramReport
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioSpectrogramSheet(
    uri: Uri,
    displayName: String,
    analyzer: AudioSpectrogramAnalyzer,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var report by remember(uri) { mutableStateOf<AudioSpectrogramReport?>(null) }
    var isLoading by remember(uri) { mutableStateOf(true) }
    var statusMessage by remember(uri) { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(uri) {
        isLoading = true
        statusMessage = null
        runCatching { analyzer.analyze(uri, displayName) }
            .onSuccess { report = it }
            .onFailure { statusMessage = it.message ?: resources.getString(R.string.spectrogram_err_failed) }
        isLoading = false
    }

    DisposableEffect(report) {
        val current = report
        onDispose {
            current?.spectrogramBitmap?.let { if (!it.isRecycled) it.recycle() }
            current?.spectrogramPngFile?.let { runCatching { it.delete() } }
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
            Text(
                text = stringResource(R.string.spectrogram_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.spectrogram_analyzing), style = MaterialTheme.typography.bodySmall)
            }

            report?.let { rep ->
                rep.spectrogramBitmap?.let { bmp ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clipToBounds()
                            .pointerInput(bmp) {
                                detectTransformGestures { _, panChange, zoomChange, _ ->
                                    zoom = (zoom * zoomChange).coerceIn(1f, 4f)
                                    pan = if (zoom <= 1.01f) Offset.Zero else pan + panChange
                                }
                            }
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.spectrogram_sheet_title),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp)
                                .graphicsLayer {
                                    scaleX = zoom
                                    scaleY = zoom
                                    translationX = pan.x
                                    translationY = pan.y
                                }
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(
                                R.string.spectrogram_spec_summary,
                                rep.codecLabel,
                                String.format(Locale.US, "%.1f kHz", rep.sampleRateHz / 1000.0),
                                rep.bitDepth?.let { "${it}-bit" } ?: "-",
                                rep.channels
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(
                                R.string.spectrogram_lufs_summary,
                                rep.integratedLufs?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                                rep.loudnessRangeLu?.let { String.format(Locale.US, "%.1f", it) } ?: "-",
                                rep.truePeakDbTp?.let { String.format(Locale.US, "%.2f", it) } ?: "-",
                                rep.rmsDb?.let { String.format(Locale.US, "%.1f", it) } ?: "-"
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                        rep.estimatedCutoffKhz?.let { cutoff ->
                            Text(
                                text = stringResource(
                                    if (rep.isSuspectedLossyUpsample) R.string.spectrogram_cutoff_suspect
                                    else R.string.spectrogram_cutoff_clean,
                                    String.format(Locale.US, "%.1f", cutoff)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (rep.isSuspectedLossyUpsample) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            scope.launch {
                                runCatching { analyzer.saveSpectrogramPng(rep) }
                                    .onSuccess { statusMessage = resources.getString(R.string.spectrogram_saved_png) }
                                    .onFailure { statusMessage = it.message ?: resources.getString(R.string.spectrogram_err_failed) }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = null)
                        Text(" " + stringResource(R.string.spectrogram_btn_save_png))
                    }

                    val rgGain = rep.recommendedReplayGainDb
                    val rgPeak = rep.recommendedPeakLinear
                    val localFile = uri.takeIf { it.scheme == "file" }?.path?.let(::File)?.takeIf { it.canWrite() }
                    if (rgGain != null && rgPeak != null && localFile != null) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val ok = AudioReplayGainParserAndWriter.writeReplayGainLossless(localFile, rgGain, rgPeak)
                                    statusMessage = resources.getString(
                                        if (ok) R.string.spectrogram_rg_written else R.string.spectrogram_err_failed
                                    )
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.GraphicEq, contentDescription = null)
                            Text(" " + stringResource(R.string.spectrogram_btn_write_rg))
                        }
                    }
                }
            }

            statusMessage?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
