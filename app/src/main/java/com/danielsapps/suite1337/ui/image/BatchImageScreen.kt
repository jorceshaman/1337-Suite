package com.danielsapps.suite1337.ui.image

import androidx.compose.ui.platform.LocalResources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.share.ShareMediaKind
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.PlatformPresetChipRow
import com.danielsapps.suite1337.ui.components.TargetFileSizeCard
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchImageScreen(
    viewModel: BatchImageViewModel,
    initialUris: List<Uri> = emptyList(),
    initialTab: BatchImageTab? = null,
    onOpenBatchQueue: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialTab) {
        if (initialTab != null) {
            viewModel.setTab(initialTab)
        }
    }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty() && state.selectedImages.isEmpty()) {
            viewModel.addImages(initialUris)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addImages(uris)
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addImages(uris)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.batch_img_title),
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
                BatchImageTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.setTab(tab) },
                        label = { Text(stringResource(tab.labelRes)) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.batch_img_pick_photos))
                }

                OutlinedButton(
                    onClick = { documentPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.batch_img_pick_files))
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

            // Selected photos card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.batch_img_selected_count, state.selectedImages.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        if (state.selectedImages.isNotEmpty()) {
                            TextButton(onClick = viewModel::clearImages) {
                                Text(stringResource(R.string.batch_img_clear_all))
                            }
                        }
                    }

                    if (state.selectedImages.isEmpty()) {
                        Text(
                            text = stringResource(R.string.batch_img_empty_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.selectedImages.take(8).forEachIndexed { index, item ->
                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.batch_img_item_row, index + 1, item.displayName),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { viewModel.removeImage(item.uri) }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.batch_img_remove_cd)
                                    )
                                }
                            }
                        }
                        if (state.selectedImages.size > 8) {
                            val remaining = state.selectedImages.size - 8
                            Text(
                                text = pluralStringResource(
                                    R.plurals.batch_img_more_queued,
                                    remaining,
                                    remaining
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            if (state.activeTab == BatchImageTab.CONVERT_COMPRESS) {
                PlatformPresetChipRow(
                    selectedPreset = state.selectedPlatformPreset,
                    mediaKind = ShareMediaKind.IMAGE,
                    useSafeWhatsAppLimit = false,
                    onSelectPreset = viewModel::applyPlatformPreset,
                    onToggleSafeWhatsAppLimit = {}
                )

                val plan = state.imageTargetPlan
                TargetFileSizeCard(
                    useTargetSizeMode = state.useTargetSizeMode,
                    onToggleTargetSizeMode = viewModel::setUseTargetSizeMode,
                    targetSizeInput = state.targetSizeInput,
                    onTargetSizeInputChange = viewModel::setTargetSizeInput,
                    unitIsKb = state.targetSizeUnitKb,
                    onUnitIsKbChange = viewModel::setTargetSizeUnitKb,
                    quickPresetsMb = listOf(1.0, 2.0, 5.0, 10.0, 20.0),
                    quickPresetsKb = listOf(200, 500, 1000, 2048),
                    showVideoOptions = false,
                    planSummaryLine = plan?.summaryLine,
                    planAlreadyFits = plan?.alreadyFits ?: false,
                    planWarning = plan?.warningMessage
                )
            }

            if (state.activeTab != BatchImageTab.STRIP_EXIF) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.batch_img_output_format),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ImageOutputFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = state.outputFormat == fmt,
                                    onClick = { viewModel.setOutputFormat(fmt) },
                                    label = { Text(stringResource(fmt.labelRes)) }
                                )
                            }
                        }

                        if (state.outputFormat.supportsQuality && !state.useTargetSizeMode) {
                            Text(
                                text = stringResource(R.string.batch_img_quality_pct, state.quality),
                                style = MaterialTheme.typography.labelLarge
                            )
                            SuiteSlider(
                                value = state.quality.toFloat(),
                                onValueChange = { viewModel.setQuality(it.toInt()) },
                                valueRange = 10f..100f
                            )
                        }

                        if (state.activeTab == BatchImageTab.CONVERT_COMPRESS) {
                            Text(
                                text = stringResource(R.string.batch_img_max_dim),
                                style = MaterialTheme.typography.labelLarge
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(
                                    null to stringResource(R.string.batch_img_dim_orig),
                                    3840 to stringResource(R.string.batch_img_dim_4k),
                                    2048 to stringResource(R.string.batch_img_dim_2048),
                                    1920 to stringResource(R.string.batch_img_dim_1080p),
                                    1080 to stringResource(R.string.batch_img_dim_1080px),
                                    720 to stringResource(R.string.batch_img_dim_720px)
                                ).forEach { (dim, label) ->
                                    FilterChip(
                                        selected = state.maxDimensionPx == dim,
                                        onClick = { viewModel.setMaxDimension(dim) },
                                        label = { Text(label) }
                                    )
                                }
                            }
                        }

                        if (state.activeTab == BatchImageTab.FRAME_ASPECT) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.batch_img_rotation_label, state.rotationDegrees),
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                )
                                OutlinedButton(
                                    onClick = viewModel::rotateClockwise90,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.RotateRight, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.batch_img_rotate_90))
                                }
                            }

                            Text(
                                text = stringResource(R.string.batch_img_aspect_ratio),
                                style = MaterialTheme.typography.labelLarge
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AspectRatioPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = state.aspectRatio == preset,
                                        onClick = { viewModel.setAspectRatio(preset) },
                                        label = { Text(stringResource(preset.labelRes)) }
                                    )
                                }
                            }

                            if (state.aspectRatio != AspectRatioPreset.ORIGINAL) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            stringResource(R.string.batch_img_blur_title),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            stringResource(R.string.batch_img_blur_sub),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    SuiteSwitch(
                                        checked = state.blurBackground,
                                        onCheckedChange = viewModel::setBlurBackground
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.batch_img_strip_title),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    stringResource(R.string.batch_img_strip_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(
                                checked = state.stripExif,
                                onCheckedChange = viewModel::setStripExif
                            )
                        }
                    }
                }
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = stringResource(R.string.batch_img_privacy_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.batch_img_privacy_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = {
                    if (viewModel.enqueueSelectedBatch()) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                resources.getString(R.string.batch_img_queued_snack)
                            )
                        }
                        onOpenBatchQueue()
                    }
                },
                enabled = state.selectedImages.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Queue, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.batch_img_start_btn, state.selectedImages.size))
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
