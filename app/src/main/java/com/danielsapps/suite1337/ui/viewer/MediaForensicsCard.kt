package com.danielsapps.suite1337.ui.viewer

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ElaHeatmapResult
import com.danielsapps.suite1337.core.media.EofPolyglotReport
import com.danielsapps.suite1337.core.media.EofPolyglotScanner
import com.danielsapps.suite1337.core.media.JpegElaAnalyzer
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaForensicsCard(
    localFile: File? = null,
    contentUri: Uri? = null,
    extensionHint: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var isScanning by remember { mutableStateOf(false) }
    var polyglotReport by remember { mutableStateOf<EofPolyglotReport?>(null) }
    var elaResult by remember { mutableStateOf<ElaHeatmapResult?>(null) }
    var elaQuality by remember { mutableIntStateOf(90) }
    var errorText by remember { mutableStateOf<String?>(null) }

    DisposableEffect(elaResult) {
        val current = elaResult
        onDispose { current?.heatmapBitmap?.let { if (!it.isRecycled) it.recycle() } }
    }

    val extLower = extensionHint.ifBlank { localFile?.extension.orEmpty() }.lowercase(Locale.US)
    val isJpeg = extLower in setOf("jpg", "jpeg")

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.forensics_card_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    enabled = !isScanning,
                    onClick = {
                        scope.launch {
                            isScanning = true
                            errorText = null
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    when {
                                        localFile != null && localFile.isFile -> EofPolyglotScanner.detectEofPolyglot(localFile)
                                        contentUri != null -> {
                                            val bytes = context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() }
                                                ?: return@runCatching null
                                            EofPolyglotScanner.detectEofPolyglot(bytes, extLower)
                                        }
                                        else -> null
                                    }
                                }.getOrNull()
                            }
                            polyglotReport = res
                            if (res == null) errorText = resources.getString(R.string.forensics_err_unreadable)
                            isScanning = false
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.forensics_btn_eof_scan))
                }

                if (isJpeg) {
                    OutlinedButton(
                        enabled = !isScanning,
                        onClick = {
                            scope.launch {
                                isScanning = true
                                errorText = null
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val bytes = when {
                                            localFile != null && localFile.isFile -> localFile.readBytes()
                                            contentUri != null -> context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() }
                                            else -> null
                                        } ?: return@runCatching null
                                        JpegElaAnalyzer.analyzeBitmap(bytes, recompressQuality = elaQuality)
                                    }.getOrNull()
                                }
                                elaResult = res
                                if (res == null) errorText = resources.getString(R.string.forensics_err_unreadable)
                                isScanning = false
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.forensics_btn_ela))
                    }
                }
            }

            if (isJpeg) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(85, 90, 95).forEach { q ->
                        SuiteFilterChip(
                            selected = elaQuality == q,
                            onClick = { elaQuality = q },
                            label = { Text("Q$q") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (isScanning) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            polyglotReport?.let { rep ->
                val text = when {
                    rep.trailingByteCount <= 0L -> stringResource(R.string.forensics_eof_clean, rep.containerFormat)
                    rep.isBenignMotionPhoto -> stringResource(R.string.forensics_eof_motion_benign, rep.trailingByteCount)
                    rep.isSuspiciousPolyglot -> stringResource(
                        R.string.forensics_eof_suspicious,
                        rep.detectedSignature ?: "Unknown",
                        rep.trailingByteCount
                    )
                    else -> stringResource(R.string.forensics_eof_clean, rep.containerFormat)
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (rep.isSuspiciousPolyglot) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            elaResult?.let { ela ->
                Image(
                    bitmap = ela.heatmapBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.forensics_btn_ela),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().height(180.dp)
                )
                Text(
                    text = stringResource(
                        R.string.forensics_ela_stats_fmt,
                        String.format(Locale.US, "%.2f", ela.meanError),
                        String.format(Locale.US, "%.1f", ela.peakError),
                        String.format(Locale.US, "%.1f", ela.highVarianceBlockPercent)
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            errorText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}
