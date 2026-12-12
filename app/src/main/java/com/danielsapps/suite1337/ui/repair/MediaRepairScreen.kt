package com.danielsapps.suite1337.ui.repair

import androidx.compose.ui.platform.LocalResources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.RepairMediaMode
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaRepairScreen(
    viewModel: MediaRepairViewModel,
    initialUri: Uri? = null,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.selectedUri == null) {
            viewModel.selectBrokenFile(initialUri)
        }
    }

    val brokenPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectBrokenFile(uri)
    }

    val refVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectReferenceVideo(uri)
    }

    val isRunning = state.progress is MediaProgress.Queued || state.progress is MediaProgress.Running

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.repair_screen_title),
                onBack = onBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RepairCategoryTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.setTab(tab) },
                        label = { Text(stringResource(tab.labelRes)) }
                    )
                }
            }

            Button(
                onClick = { brokenPicker.launch(arrayOf("*/*")) },
                enabled = !isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (state.selectedUri == null) stringResource(R.string.repair_pick_broken)
                    else stringResource(R.string.repair_change_file, state.selectedDisplayName)
                )
            }

            if (state.selectedUri != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.repair_file_header,
                                state.selectedDisplayName,
                                state.formattedSize.asString()
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        state.sniffedSummary?.let { summary ->
                            Text(
                                text = summary.asString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.isZeroByte) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            state.errorMessage?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // Repair Strategy Picker for active tab
            val modesForTab = when (state.activeTab) {
                RepairCategoryTab.VIDEO -> listOf(
                    RepairMediaMode.AUTO_DETECT,
                    RepairMediaMode.VIDEO_QUICK_REMUX,
                    RepairMediaMode.VIDEO_DEEP_SALVAGE,
                    RepairMediaMode.VIDEO_UNFINALIZED_MP4
                )
                RepairCategoryTab.PHOTO -> listOf(RepairMediaMode.IMAGE_REPAIR)
                RepairCategoryTab.AUDIO -> listOf(
                    RepairMediaMode.AUDIO_MP3_XING,
                    RepairMediaMode.AUDIO_UNFINALIZED_WAV,
                    RepairMediaMode.AUDIO_DEEP_SALVAGE
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.repair_method_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    modesForTab.forEach { mode ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = state.mode == mode,
                                onClick = { viewModel.setMode(mode) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(mode.labelRes),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(mode.subtitleRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (state.mode == RepairMediaMode.VIDEO_UNFINALIZED_MP4) {
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = { refVideoPicker.launch(arrayOf("video/*")) },
                            enabled = !isRunning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.VideoFile, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                if (state.referenceVideoUri == null) {
                                    stringResource(R.string.repair_pick_reference)
                                } else {
                                    stringResource(R.string.repair_selected_reference, state.referenceDisplayName)
                                }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = viewModel::startRepair,
                    enabled = state.selectedUri != null && !state.isZeroByte && !isRunning,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Build, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.repair_start_btn))
                }
                OutlinedButton(
                    onClick = {
                        viewModel.enqueueRepair()
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                resources.getString(R.string.repair_queued_snack)
                            )
                        }
                    },
                    enabled = state.selectedUri != null && !state.isZeroByte && !isRunning,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        Icons.Default.Queue,
                        contentDescription = stringResource(R.string.repair_queue_cd)
                    )
                }
            }

            ExportProgressCard(
                progress = state.progress,
                onCancel = viewModel::cancelRepair,
                onInspectOutput = onInspectOutput,
                onDismiss = viewModel::dismissProgress
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
