package com.danielsapps.suite1337.ui.explorer.viewers

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.appmanager.LiveLogcatStreamEngine
import com.danielsapps.suite1337.core.system.appmanager.LogcatCaptureMode
import com.danielsapps.suite1337.core.system.appmanager.LogcatLevel
import com.danielsapps.suite1337.core.system.appmanager.LogcatLine
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Capability-gated Live Filtered Logcat Viewer hosted inside `TextCodeEditorScreen`.
 * Always pinned to `LayoutDirection.Ltr` and stops/destroys its `logcat` process deterministically
 * on `Lifecycle.Event.ON_STOP` and composition disposal.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveLogcatViewerPane(
    engine: LiveLogcatStreamEngine,
    initialPackageFilter: String? = null,
    onNotice: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var autoScroll by remember { mutableStateOf(true) }
    var tagField by remember { mutableStateOf(TextFieldValue(state.filter.tagQuery)) }
    var pkgField by remember(initialPackageFilter) {
        mutableStateOf(TextFieldValue(initialPackageFilter.orEmpty().ifBlank { state.filter.packageQuery }))
    }
    var searchField by remember { mutableStateOf(TextFieldValue(state.filter.textQuery)) }

    val exportedMsg = stringResource(R.string.logcat_export_done)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { destUri ->
        if (destUri != null) {
            scope.launch {
                val payload = engine.exportFilteredText()
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(destUri)?.use { out ->
                            out.write(payload.toByteArray(StandardCharsets.UTF_8))
                            out.flush()
                        } != null
                    }.getOrDefault(false)
                }
                if (ok) onNotice(exportedMsg)
            }
        }
    }

    DisposableEffect(lifecycleOwner, engine, initialPackageFilter) {
        engine.start(initialPackageFilter)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> engine.stop()
                Lifecycle.Event.ON_START -> if (!engine.state.value.isRunning && !engine.state.value.isPaused) {
                    engine.start(pkgField.text.takeIf { it.isNotBlank() })
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            engine.stop()
        }
    }

    LaunchedEffect(state.lines.size, autoScroll, state.isPaused) {
        if (autoScroll && !state.isPaused && state.lines.isNotEmpty()) {
            listState.scrollToItem(state.lines.lastIndex)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier = modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        val modeRes = when (state.captureMode) {
                            LogcatCaptureMode.ROOT_DEVICE -> R.string.logcat_mode_root
                            LogcatCaptureMode.SHIZUKU_DEVICE -> R.string.logcat_mode_shizuku
                            LogcatCaptureMode.OWN_PROCESS -> R.string.logcat_mode_own_process
                        }
                        StatusBadgeChip(text = stringResource(modeRes))
                        StatusBadgeChip(text = stringResource(R.string.logcat_line_count, state.filteredCount))
                        IconButton(
                            onClick = engine::togglePaused,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = stringResource(
                                    if (state.isPaused) R.string.logcat_cd_resume else R.string.logcat_cd_pause
                                )
                            )
                        }
                        IconButton(
                            onClick = { autoScroll = !autoScroll },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VerticalAlignBottom,
                                contentDescription = stringResource(R.string.logcat_cd_autoscroll),
                                tint = if (autoScroll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = engine::clear,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = stringResource(R.string.logcat_cd_clear)
                            )
                        }
                        IconButton(
                            onClick = { exportLauncher.launch("suite1337_logcat.log") },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = stringResource(R.string.logcat_cd_export)
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LogcatLevel.entries.forEach { lvl ->
                            FilterChip(
                                selected = state.filter.minLevel == lvl,
                                onClick = { engine.updateFilter { it.copy(minLevel = lvl) } },
                                label = { Text(lvl.code.toString()) },
                                modifier = Modifier.heightIn(min = 36.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = tagField,
                            onValueChange = {
                                tagField = it
                                engine.updateFilter { f -> f.copy(tagQuery = it.text) }
                            },
                            label = { Text(stringResource(R.string.logcat_filter_tag)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = pkgField,
                            onValueChange = {
                                pkgField = it
                                engine.updateFilter { f -> f.copy(packageQuery = it.text) }
                            },
                            label = { Text(stringResource(R.string.logcat_filter_package)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = searchField,
                        onValueChange = {
                            searchField = it
                            engine.updateFilter { f -> f.copy(textQuery = it.text) }
                        },
                        label = { Text(stringResource(R.string.logcat_filter_search)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    state.errorMessage?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            HorizontalDivider()

            val hScroll = rememberScrollState()
            if (state.lines.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.logcat_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .horizontalScroll(hScroll)
                ) {
                    items(items = state.lines, key = { it.id }) { line ->
                        LogcatLineRow(line)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogcatLineRow(line: LogcatLine) {
    val color = when (line.level) {
        LogcatLevel.FATAL -> Color(0xFFFF5252)
        LogcatLevel.ERROR -> Color(0xFFEF5350)
        LogcatLevel.WARN -> Color(0xFFFFB74D)
        LogcatLevel.INFO -> Color(0xFF81C784)
        LogcatLevel.DEBUG -> Color(0xFF64B5F6)
        LogcatLevel.VERBOSE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = line.raw,
        color = color,
        style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = if (line.level == LogcatLevel.FATAL) FontWeight.Bold else FontWeight.Normal
        ),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
    )
}
