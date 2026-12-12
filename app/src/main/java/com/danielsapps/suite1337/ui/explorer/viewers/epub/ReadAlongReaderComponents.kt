package com.danielsapps.suite1337.ui.explorer.viewers.epub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.readalong.IdleReaderAudiobookMatch
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongAsrEngineChoice
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongTranscriptFormat
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.SettingsSwitchRow
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

/**
 * Shown in `EpubReaderScreen` when audio is idle and a matching audiobook exists for the open book.
 */
@Composable
fun IdleMatchingAudiobookBanner(
    match: IdleReaderAudiobookMatch,
    onPlayMatching: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Headphones,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = match.displayTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = onPlayMatching,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.read_along_play_matching_audiobook),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Plays an [IdleReaderAudiobookMatch] directly through [FolderAudioSessionController]. */
fun playIdleReadAlongMatch(
    controller: com.danielsapps.suite1337.core.player.FolderAudioSessionController?,
    match: IdleReaderAudiobookMatch
) {
    if (controller == null) return
    val tracks = match.trackUris.mapIndexed { idx, uriStr ->
        val name = match.trackNames.getOrElse(idx) { uriStr.substringAfterLast('/') }
        val ext = name.substringAfterLast('.', "m4b").lowercase()
        com.danielsapps.suite1337.core.gallery.GalleryMediaItem(
            id = "ra_match_$idx",
            mediaStoreId = null,
            uri = android.net.Uri.parse(uriStr),
            displayName = name,
            mimeType = if (ext == "mp3") "audio/mpeg" else "audio/mp4",
            extension = ext,
            sizeBytes = 0L,
            width = 0,
            height = 0,
            durationMs = match.trackDurationsMs.getOrElse(idx) { 0L },
            dateModifiedSec = 0L,
            dateTakenMs = 0L,
            bucketId = match.bucketId.ifBlank { match.bookKey },
            bucketName = match.folderName.ifBlank { match.displayTitle },
            relativePath = match.folderName,
            isVideo = false,
            mediaFamily = com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
        )
    }
    if (tracks.isNotEmpty()) {
        controller.playTrack(
            track = tracks.first(),
            explicitStartPositionMs = match.resumeGlobalMs.coerceAtLeast(0L),
            applySavedResume = match.resumeGlobalMs <= 0L,
            folderTracks = tracks,
            folderNameOverride = match.displayTitle
        )
    }
}

/**
 * Compact Read-Along sync status strip displaying tier badge, chapter progress, and
 * 1-tap *"Re-center on Audio"* chip when manual scroll paused auto-follow.
 * Keeps graphics static when paused for `1 Hz` idle refresh.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadAlongStatusBanner(
    state: ReadAlongUiState,
    isPlaying: Boolean,
    onRecenter: () -> Unit,
    onOpenPreSync: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        tonalElevation = 1.dp,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusBadgeChip(
                text = stringResource(state.syncTier.badgeLabelRes),
                maxLines = 1
            )
            if (state.totalNarrativeChapters > 0 && state.alignedChapterCount > 0) {
                Text(
                    text = stringResource(
                        R.string.read_along_chapters_synced_badge,
                        state.alignedChapterCount,
                        state.totalNarrativeChapters
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            if (isPlaying && (state.isAligningActiveChapter || state.isPreAligningNextChapter)) {
                Text(
                    text = stringResource(
                        if (state.isAligningActiveChapter) {
                            R.string.read_along_aligning_active
                        } else {
                            R.string.read_along_pre_aligning_next
                        }
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            if (state.autoScrollPausedByUser) {
                FilledTonalButton(
                    onClick = onRecenter,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.read_along_recenter_btn))
                }
            } else if (onOpenPreSync != null) {
                OutlinedButton(
                    onClick = onOpenPreSync,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.read_along_pre_sync_short))
                }
            }
        }
    }
}

/**
 * Material 3 modal sheet queuing **"Pre-Sync Entire Book (Self-Corrected)"** with
 * `SettingsDropdownRow` engine & transcript format selection, optional charging constraint,
 * and optional `.smil` Media Overlay sidecar export.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreSyncEntireBookSheet(
    bookTitle: String,
    initialEngine: ReadAlongAsrEngineChoice = ReadAlongAsrEngineChoice.AUTO,
    onDismiss: () -> Unit,
    onConfirm: (
        engine: ReadAlongAsrEngineChoice,
        onlyWhileCharging: Boolean,
        exportTranscriptFormat: ReadAlongTranscriptFormat,
        exportSmil: Boolean,
        forceRealign: Boolean
    ) -> Unit
) {
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var engine by remember { mutableStateOf(initialEngine) }
    var onlyCharging by remember { mutableStateOf(false) }
    var transcriptFormat by remember { mutableStateOf(ReadAlongTranscriptFormat.NONE) }
    var exportSmil by remember { mutableStateOf(false) }
    var forceRealign by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.read_along_pre_sync_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.read_along_pre_sync_subtitle, bookTitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SettingsDropdownRow(
                title = stringResource(R.string.read_along_engine_picker_label),
                options = ReadAlongAsrEngineChoice.entries.toList(),
                selectedOption = engine,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { engine = it }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.read_along_export_transcript_label),
                options = ReadAlongTranscriptFormat.entries.toList(),
                selectedOption = transcriptFormat,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { transcriptFormat = it }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.read_along_export_smil_label),
                subtitle = stringResource(R.string.read_along_export_smil_desc),
                checked = exportSmil,
                onCheckedChange = { exportSmil = it }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.read_along_only_charging_label),
                subtitle = stringResource(R.string.read_along_only_charging_desc),
                checked = onlyCharging,
                onCheckedChange = { onlyCharging = it }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.read_along_force_realign_label),
                subtitle = stringResource(R.string.read_along_force_realign_desc),
                checked = forceRealign,
                onCheckedChange = { forceRealign = it }
            )
            Button(
                onClick = {
                    onConfirm(engine, onlyCharging, transcriptFormat, exportSmil, forceRealign)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.read_along_pre_sync_start_btn))
            }
            Spacer(Modifier.heightIn(min = 6.dp))
        }
    }
}

@Composable
internal fun LegacyEpubBlockRow(
    block: EpubContentBlock,
    inlineImages: Map<String, android.graphics.Bitmap>,
    fgColor: androidx.compose.ui.graphics.Color,
    mutedColor: androidx.compose.ui.graphics.Color,
    accentColor: androidx.compose.ui.graphics.Color,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    baseSizeSp: Float,
    lineHeightSp: androidx.compose.ui.unit.TextUnit
) {
    when (block) {
        is EpubContentBlock.Heading -> {
            val mult = when (block.level) { 1 -> 1.55f; 2 -> 1.35f; 3 -> 1.2f; else -> 1.08f }
            Text(
                text = buildLegacyStyledAnnotatedString(block.text, block.spans, accentColor),
                color = fgColor, fontFamily = fontFamily, fontWeight = FontWeight.Bold,
                fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp * mult, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(baseSizeSp * mult * 1.28f, androidx.compose.ui.unit.TextUnitType.Sp),
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
            )
        }
        is EpubContentBlock.Paragraph -> Text(
            text = buildLegacyStyledAnnotatedString(block.text, block.spans, accentColor),
            color = fgColor, fontFamily = fontFamily,
            fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = lineHeightSp
        )
        is EpubContentBlock.Quote -> Row(modifier = Modifier.fillMaxWidth().padding(start = 4.dp)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .heightIn(min = 24.dp)
                    .background(mutedColor.copy(alpha = 0.5f))
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = buildLegacyStyledAnnotatedString(block.text, block.spans, accentColor),
                color = mutedColor, fontFamily = fontFamily,
                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = lineHeightSp
            )
        }
        is EpubContentBlock.ListItemBlock -> Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
            Text(
                block.marker, color = mutedColor, fontFamily = fontFamily,
                fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp, androidx.compose.ui.unit.TextUnitType.Sp),
                modifier = Modifier.width(24.dp)
            )
            Text(
                text = buildLegacyStyledAnnotatedString(block.text, block.spans, accentColor),
                color = fgColor, fontFamily = fontFamily,
                fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = lineHeightSp, modifier = Modifier.weight(1f)
            )
        }
        is EpubContentBlock.CodeBlock -> Surface(
            color = mutedColor.copy(alpha = 0.14f),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                block.code, color = fgColor,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                fontSize = androidx.compose.ui.unit.TextUnit(baseSizeSp * 0.88f, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(baseSizeSp * 1.25f, androidx.compose.ui.unit.TextUnitType.Sp),
                modifier = Modifier.padding(12.dp)
            )
        }
        is EpubContentBlock.ImageBlock -> inlineImages[block.resolvedArchivePath]?.takeIf { !it.isRecycled }?.let { bmp ->
            androidx.compose.foundation.Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = block.altText.ifBlank { stringResource(R.string.epub_reader_inline_image_cd) },
                contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            )
        }
        EpubContentBlock.DividerBlock -> androidx.compose.material3.HorizontalDivider(color = mutedColor.copy(alpha = 0.35f))
    }
}

private fun buildLegacyStyledAnnotatedString(
    text: String,
    spans: List<EpubTextSpan>,
    linkColor: androidx.compose.ui.graphics.Color
): androidx.compose.ui.text.AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
    append(text)
    for (sp in spans) {
        val s = sp.start.coerceIn(0, text.length)
        val e = sp.end.coerceIn(s, text.length)
        if (e <= s) continue
        if (sp.isBold) addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold), s, e)
        if (sp.isItalic) addStyle(androidx.compose.ui.text.SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic), s, e)
        if (sp.isUnderline) addStyle(androidx.compose.ui.text.SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), s, e)
        if (sp.isCode) addStyle(androidx.compose.ui.text.SpanStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), s, e)
        if (sp.linkHref != null) addStyle(androidx.compose.ui.text.SpanStyle(color = linkColor, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), s, e)
    }
}
