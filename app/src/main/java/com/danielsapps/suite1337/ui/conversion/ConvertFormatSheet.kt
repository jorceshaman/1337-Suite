package com.danielsapps.suite1337.ui.conversion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.NeuralAudiobookCodec
import com.danielsapps.suite1337.core.ai.local.tts.NeuralTtsVoice
import com.danielsapps.suite1337.core.conversion.ComicPageTranscodeFormat
import com.danielsapps.suite1337.core.conversion.ConversionDestinationMode
import com.danielsapps.suite1337.core.conversion.ConversionOptionKind
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.ConversionTargetDescriptor
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.conversion.SubtitleFpsPreset
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.roundToInt

/**
 * Global callback provided by `AppNavHost` so Explorer, Gallery, IncomingShareActionSheet,
 * and every built-in viewer overflow menu open the single unified "Convert Format…" sheet
 * without adding extra drawer screens or passing lambdas across deep composable hierarchies.
 */
val LocalFormatConversionLauncher = staticCompositionLocalOf<((List<ConversionSourceRef>) -> Unit)?> { null }

val LocalAppSettingsSnapshot = staticCompositionLocalOf { AppSettings() }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConvertFormatSheet(
    sources: List<ConversionSourceRef>,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onConfirm: (target: ConversionTargetDescriptor, options: ConversionOptions, password: CharArray?) -> Unit
) {
    val targets = remember(sources, settings) {
        FormatConversionRegistry.resolveTargets(sources, settings)
    }
    var selectedTargetId by remember(targets) {
        mutableStateOf(targets.firstOrNull()?.id)
    }
    val selectedTarget = targets.firstOrNull { it.id == selectedTargetId } ?: targets.firstOrNull()

    var quality by remember { mutableIntStateOf(88) }
    var comicFormat by remember { mutableStateOf(ComicPageTranscodeFormat.ORIGINAL) }
    var comicMaxEdge by remember { mutableIntStateOf(0) }
    var encryptAes256 by remember { mutableStateOf(false) }
    var passwordDraft by remember { mutableStateOf("") }
    var pdfA2b by remember { mutableStateOf(false) }
    var subtitleOffsetText by remember { mutableStateOf("0") }
    var subtitleSourceFps by remember { mutableStateOf(SubtitleFpsPreset.ORIGINAL) }
    var subtitleTargetFps by remember { mutableStateOf(SubtitleFpsPreset.ORIGINAL) }
    var stripSdh by remember { mutableStateOf(false) }
    var playlistFrom by remember { mutableStateOf("") }
    var playlistTo by remember { mutableStateOf("") }
    var selectedIcoSizes by remember { mutableStateOf(ConversionOptions.DEFAULT_ICO_SIZES.toSet()) }
    var extractAttachments by remember { mutableStateOf(true) }
    var neuralVoice by remember { mutableStateOf(NeuralTtsVoice.DEFAULT) }
    var neuralSpeed by remember { mutableStateOf(1.0f) }
    var neuralCodec by remember { mutableStateOf(NeuralAudiobookCodec.AAC) }
    var neuralSrt by remember { mutableStateOf(false) }
    var neuralSmil by remember { mutableStateOf(false) }
    var longImageWidthCap by remember { mutableStateOf(com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap.W_1440) }
    var longImageDivider by remember { mutableStateOf(true) }
    val hasWritableMountSource = remember(sources) {
        sources.isNotEmpty() && sources.all { !it.mountId.isNullOrBlank() && !it.path.isNullOrBlank() }
    }
    var destinationMode by remember(hasWritableMountSource) {
        mutableStateOf(
            if (hasWritableMountSource) ConversionDestinationMode.SAME_FOLDER_AS_SOURCE
            else ConversionDestinationMode.EXPORT_DESTINATION_MANAGER
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            passwordDraft = ""
        }
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.conversion_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                val subtitle = if (sources.size == 1) {
                    val s = sources.first()
                    stringResource(
                        R.string.conversion_sheet_subtitle_single,
                        s.displayName,
                        s.compoundExtension.uppercase(Locale.ROOT).ifBlank { "DIR" }
                    )
                } else {
                    pluralStringResource(R.plurals.conversion_batch_files_count, sources.size, sources.size)
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (targets.isEmpty() || selectedTarget == null) {
                Text(
                    text = stringResource(R.string.conversion_no_targets),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
                return@ModalBottomSheet
            }

            Text(
                text = stringResource(R.string.conversion_target_format_heading),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                targets.forEach { target ->
                    FilterChip(
                        selected = target.id == selectedTarget.id,
                        onClick = { selectedTargetId = target.id },
                        label = {
                            Text(
                                text = stringResource(target.labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            Text(
                text = stringResource(selectedTarget.subtitleRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val supported = selectedTarget.supportedOptions
            if (supported.isNotEmpty()) {
                if (ConversionOptionKind.LONG_IMAGE_CONTROLS in supported) {
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_long_img_width_label),
                    options = com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap.entries.toList(),
                    selectedOption = longImageWidthCap,
                    optionLabel = { it.label },
                    onOptionSelected = { longImageWidthCap = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.pdf_long_img_divider_label),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = longImageDivider, onCheckedChange = { longImageDivider = it })
                }
            }

            HorizontalDivider()
                Text(
                    text = stringResource(R.string.conversion_options_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (ConversionOptionKind.QUALITY in supported) {
                Column {
                    Text(
                        text = stringResource(R.string.conversion_opt_quality, quality),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    SuiteSlider(
                        value = quality.toFloat(),
                        onValueChange = { quality = it.roundToInt().coerceIn(30, 100) },
                        valueRange = 30f..100f
                    )
                }
            }

            if (ConversionOptionKind.COMIC_TRANSCODE in supported) {
                Text(
                    text = stringResource(R.string.conversion_opt_comic_format),
                    style = MaterialTheme.typography.bodyMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ComicPageTranscodeFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = comicFormat == fmt,
                            onClick = { comicFormat = fmt },
                            label = { Text(stringResource(fmt.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.conversion_opt_comic_max_edge),
                    style = MaterialTheme.typography.bodyMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(0, 1600, 1920, 2560).forEach { edge ->
                        FilterChip(
                            selected = comicMaxEdge == edge,
                            onClick = { comicMaxEdge = edge },
                            label = {
                                Text(
                                    if (edge == 0) stringResource(R.string.conversion_opt_edge_original)
                                    else stringResource(R.string.conversion_opt_edge_px, edge)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (ConversionOptionKind.ARCHIVE_ENCRYPTION in supported) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.conversion_opt_encrypt_aes256),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = encryptAes256, onCheckedChange = { encryptAes256 = it })
                }
                if (encryptAes256) {
                    OutlinedTextField(
                        value = passwordDraft,
                        onValueChange = { passwordDraft = it },
                        label = { Text(stringResource(R.string.conversion_opt_password)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (ConversionOptionKind.PKI_PASSPHRASE in supported) {
                OutlinedTextField(
                    value = passwordDraft,
                    onValueChange = { passwordDraft = it },
                    label = { Text(stringResource(R.string.conversion_opt_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (ConversionOptionKind.PDF_A_2B in supported) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.conversion_opt_pdfa2b),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = pdfA2b, onCheckedChange = { pdfA2b = it })
                }
            }

            if (ConversionOptionKind.EMAIL_ATTACHMENTS in supported) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.conversion_opt_extract_attachments),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = extractAttachments, onCheckedChange = { extractAttachments = it })
                }
            }

            if (ConversionOptionKind.SUBTITLE_CONTROLS in supported) {
                OutlinedTextField(
                    value = subtitleOffsetText,
                    onValueChange = { subtitleOffsetText = it.filter { ch -> ch.isDigit() || ch == '-' } },
                    label = { Text(stringResource(R.string.conversion_opt_subtitle_offset)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.conversion_opt_subtitle_fps_source),
                    style = MaterialTheme.typography.bodySmall
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubtitleFpsPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = subtitleSourceFps == preset,
                            onClick = { subtitleSourceFps = preset },
                            label = {
                                Text(
                                    if (preset == SubtitleFpsPreset.ORIGINAL) stringResource(R.string.conversion_opt_fps_original)
                                    else preset.label
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.conversion_opt_subtitle_fps_target),
                    style = MaterialTheme.typography.bodySmall
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubtitleFpsPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = subtitleTargetFps == preset,
                            onClick = { subtitleTargetFps = preset },
                            label = {
                                Text(
                                    if (preset == SubtitleFpsPreset.ORIGINAL) stringResource(R.string.conversion_opt_fps_original)
                                    else preset.label
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.conversion_opt_strip_sdh),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = stripSdh, onCheckedChange = { stripSdh = it })
                }
            }

            if (ConversionOptionKind.PLAYLIST_REMAP in supported) {
                OutlinedTextField(
                    value = playlistFrom,
                    onValueChange = { playlistFrom = it },
                    label = { Text(stringResource(R.string.conversion_opt_playlist_from)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = playlistTo,
                    onValueChange = { playlistTo = it },
                    label = { Text(stringResource(R.string.conversion_opt_playlist_to)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (ConversionOptionKind.ICO_SIZES in supported) {
                Text(
                    text = stringResource(R.string.conversion_opt_ico_sizes),
                    style = MaterialTheme.typography.bodyMedium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConversionOptions.DEFAULT_ICO_SIZES.forEach { sz ->
                        val active = sz in selectedIcoSizes
                        FilterChip(
                            selected = active,
                            onClick = {
                                val next = if (active && selectedIcoSizes.size > 1) {
                                    selectedIcoSizes - sz
                                } else {
                                    selectedIcoSizes + sz
                                }
                                selectedIcoSizes = next
                            },
                            label = { Text("$sz") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (ConversionOptionKind.NEURAL_TTS_AUDIOBOOK in supported) {
                val res = LocalResources.current
                SettingsDropdownRow(
                    title = stringResource(R.string.neural_tts_voice_label),
                    options = NeuralTtsVoice.entries,
                    selectedOption = neuralVoice,
                    optionLabel = { res.getString(it.labelRes) },
                    onOptionSelected = { neuralVoice = it }
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.neural_tts_speed_label),
                    options = NeuralTtsVoice.SPEED_PRESETS,
                    selectedOption = NeuralTtsVoice.SPEED_PRESETS.minByOrNull { kotlin.math.abs(it - neuralSpeed) } ?: 1.0f,
                    optionLabel = { s ->
                        val formatted = String.format(Locale.US, "%.2f", s).trimEnd('0').trimEnd('.')
                        res.getString(R.string.neural_tts_speed_value, formatted)
                    },
                    onOptionSelected = { neuralSpeed = it }
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.reader_m4b_codec_label),
                    options = NeuralAudiobookCodec.entries,
                    selectedOption = neuralCodec,
                    optionLabel = { res.getString(it.labelRes) },
                    onOptionSelected = { neuralCodec = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.reader_m4b_sidecar_srt),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = neuralSrt, onCheckedChange = { neuralSrt = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.reader_m4b_sidecar_smil),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = neuralSmil, onCheckedChange = { neuralSmil = it })
                }
            }

            if (ConversionOptionKind.LONG_IMAGE_CONTROLS in supported) {
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_long_img_width_label),
                    options = com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap.entries.toList(),
                    selectedOption = longImageWidthCap,
                    optionLabel = { it.label },
                    onOptionSelected = { longImageWidthCap = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.pdf_long_img_divider_label),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(checked = longImageDivider, onCheckedChange = { longImageDivider = it })
                }
            }

            HorizontalDivider()
            Text(
                text = stringResource(R.string.conversion_destination_heading),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = destinationMode == ConversionDestinationMode.SAME_FOLDER_AS_SOURCE,
                    enabled = hasWritableMountSource,
                    onClick = { destinationMode = ConversionDestinationMode.SAME_FOLDER_AS_SOURCE },
                    label = { Text(stringResource(R.string.conversion_dest_same_folder)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = destinationMode == ConversionDestinationMode.EXPORT_DESTINATION_MANAGER,
                    onClick = { destinationMode = ConversionDestinationMode.EXPORT_DESTINATION_MANAGER },
                    label = { Text(stringResource(R.string.conversion_dest_default_export)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            Spacer(modifier = Modifier.heightIn(min = 4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(android.R.string.cancel))
                }
                val needsPwd = (ConversionOptionKind.ARCHIVE_ENCRYPTION in supported && encryptAes256)
                Button(
                    enabled = !needsPwd || passwordDraft.isNotEmpty(),
                    onClick = {
                        val pwdChars = if (passwordDraft.isNotEmpty() &&
                            (encryptAes256 || ConversionOptionKind.PKI_PASSPHRASE in supported)
                        ) {
                            passwordDraft.toCharArray()
                        } else {
                            null
                        }
                        passwordDraft = ""
                        val opts = ConversionOptions(
                            quality = quality,
                            comicPageFormat = comicFormat,
                            comicMaxEdgePx = comicMaxEdge,
                            encryptArchiveAes256 = encryptAes256 && ConversionOptionKind.ARCHIVE_ENCRYPTION in supported,
                            pdfA2b = pdfA2b || selectedTarget.id == FormatConversionRegistry.DOC_PDFA2B,
                            subtitleOffsetMs = subtitleOffsetText.toLongOrNull() ?: 0L,
                            subtitleSourceFps = subtitleSourceFps,
                            subtitleTargetFps = subtitleTargetFps,
                            stripSdhTags = stripSdh,
                            playlistRemapFromPrefix = playlistFrom,
                            playlistRemapToPrefix = playlistTo,
                            icoSizes = selectedIcoSizes.sorted().ifEmpty { ConversionOptions.DEFAULT_ICO_SIZES },
                            extractEmailAttachments = extractAttachments,
                            destinationMode = destinationMode,
                            neuralTtsVoiceId = neuralVoice.id,
                            neuralTtsSpeed = neuralSpeed,
                            neuralTtsCodec = neuralCodec.name,
                            neuralTtsExportSrt = neuralSrt,
                            neuralTtsExportSmil = neuralSmil,
                            longImageWidthCapPx = longImageWidthCap.widthPx,
                            longImageDividerHairline = longImageDivider
                        )
                        onConfirm(selectedTarget, opts, pwdChars)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (sources.size > 1) {
                            stringResource(R.string.conversion_queue_cta_batch, sources.size)
                        } else {
                            stringResource(R.string.conversion_queue_cta)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
