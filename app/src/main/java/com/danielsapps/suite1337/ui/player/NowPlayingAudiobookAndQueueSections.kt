package com.danielsapps.suite1337.ui.player

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.AudiobookShelfStatus
import com.danielsapps.suite1337.core.audiobook.SleepTimerPreset
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.HeadsetButtonAction
import com.danielsapps.suite1337.core.player.HeadsetButtonMapping
import com.danielsapps.suite1337.core.player.MediaChapter
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.settings.SettingsSwitchRow
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.util.Locale
import kotlin.math.abs

/**
 * Extracted Smart AudioBook Player controls, upgraded sleep timer, DSP card, chapters,
 * bookmarks, queue list, and dialogs keeping [NowPlayingSheet] comfortably under 800 lines.
 */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.nowPlayingAudiobookAndQueueSections(
    session: FolderAudioSessionState,
    onSeekGlobalBook: (Long) -> Unit,
    onUndoLastSeek: () -> Unit,
    onOpenSeekHistory: () -> Unit,
    onOpenCharacterGlossary: () -> Unit,
    onMarkBookFinished: () -> Unit,
    onResetBookToNew: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetSleepTimerPreset: (SleepTimerPreset) -> Unit,
    onSetSleepFadeEnabled: (Boolean) -> Unit,
    onSetSleepChimeEnabled: (Boolean) -> Unit,
    onSetShakeToExtendEnabled: (Boolean) -> Unit,
    onSetFaceDownAutoPauseEnabled: (Boolean) -> Unit,
    onSetFaceDownAutoResumeEnabled: (Boolean) -> Unit,
    onSelectLevelingMode: (AudioLevelingMode) -> Unit,
    onSelectVoiceFocusMode: (VoiceFocusMode) -> Unit,
    onSaveLeveledCopy: (Uri, AudioLevelingMode, VoiceFocusMode) -> Unit,
    onJumpToChapter: (MediaChapter) -> Unit,
    onJumpToBookmark: (AudiobookBookmarkEntity) -> Unit,
    onOpenAddBookmark: () -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onOpenSavePlaylist: () -> Unit,
    companionTitle: String? = null,
    onFollowAlong: (() -> Unit)? = null,
    onOpenLinkCompanionPicker: (() -> Unit)? = null
) {
    val track = session.currentTrack

    if (onFollowAlong != null || onOpenLinkCompanionPicker != null) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!companionTitle.isNullOrBlank()) {
                        Text(
                            text = companionTitle,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (onFollowAlong != null) {
                            androidx.compose.material3.FilledTonalButton(
                                onClick = onFollowAlong,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.MenuBook, contentDescription = null)
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.read_along_follow_along_btn))
                            }
                        }
                        if (onOpenLinkCompanionPicker != null) {
                            OutlinedButton(
                                onClick = onOpenLinkCompanionPicker,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.read_along_link_companion_title))
                            }
                        }
                    }
                }
            }
        }
    }

    // Dual Book-Wide Timeline & Smart AudioBook Quick Actions
    if (session.isAudiobookMode || session.activeBookTimeline != null) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val timeline = session.activeBookTimeline
                    val globalDur = (timeline?.totalDurationMs ?: session.globalBookDurationMs).coerceAtLeast(1L)
                    val globalPos = session.globalBookPositionMs.coerceIn(0L, globalDur)
                    val pct = ((globalPos.toDouble() / globalDur.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (timeline != null && timeline.tracks.size > 1) {
                                stringResource(
                                    R.string.audiobook_track_position_label,
                                    session.currentIndex + 1,
                                    timeline.tracks.size
                                )
                            } else {
                                stringResource(R.string.audiobook_settings_section_title)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        StatusBadgeChip(
                            text = when (session.bookShelfStatus) {
                                AudiobookShelfStatus.NEW -> stringResource(R.string.audiobook_shelf_new)
                                AudiobookShelfStatus.STARTED -> stringResource(R.string.audiobook_shelf_started)
                                AudiobookShelfStatus.FINISHED -> stringResource(R.string.audiobook_shelf_finished)
                            }
                        )
                    }
                    if (timeline != null && timeline.tracks.size > 1) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SuiteSlider(
                                value = globalPos.toFloat(),
                                onValueChange = { onSeekGlobalBook(it.toLong()) },
                                valueRange = 0f..globalDur.toFloat(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.audiobook_book_progress_label,
                                        formatNowPlayingTime(globalPos),
                                        formatNowPlayingTime(globalDur),
                                        pct
                                    ),
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    text = stringResource(
                                        R.string.audiobook_remaining_label,
                                        formatNowPlayingTime((globalDur - globalPos).coerceAtLeast(0L))
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onUndoLastSeek,
                            enabled = session.canUndoSeek,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Undo, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.audiobook_seek_undo_btn))
                        }
                        OutlinedButton(
                            onClick = onOpenSeekHistory,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.audiobook_seek_history_btn))
                        }
                        OutlinedButton(
                            onClick = onOpenCharacterGlossary,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.MenuBook, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            val label = if (session.activeCharacterNotes.isNotEmpty()) {
                                "${stringResource(R.string.audiobook_action_characters)} (${session.activeCharacterNotes.size})"
                            } else {
                                stringResource(R.string.audiobook_action_characters)
                            }
                            Text(label)
                        }
                        if (session.bookShelfStatus != AudiobookShelfStatus.FINISHED) {
                            TextButton(onClick = onMarkBookFinished, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null)
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.audiobook_action_mark_finished))
                            }
                        } else {
                            TextButton(onClick = onResetBookToNew, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Replay, contentDescription = null)
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.audiobook_action_reset_new))
                            }
                        }
                    }
                }
            }
        }
    }

    // Speed & Upgraded Sleep Timer Card (SettingsDropdownRow + Fade + Chime + Shake + Face-Down)
    item {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.player_speed_current_title, session.playbackSpeed),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f).forEach { spd ->
                        FilterChip(
                            selected = abs(session.playbackSpeed - spd) < 0.05f,
                            onClick = { onSelectSpeed(spd) },
                            label = { Text(stringResource(R.string.player_speed_chip, spd)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = when {
                            session.sleepTimerPreset.isEndOfChapter && session.sleepTimerRemainingMs != null ->
                                stringResource(
                                    R.string.audiobook_sleep_active_end_chapter,
                                    formatNowPlayingTime(session.sleepTimerRemainingMs)
                                )
                            session.sleepTimerRemainingMs != null ->
                                stringResource(
                                    R.string.audiobook_sleep_active_remaining,
                                    formatNowPlayingTime(session.sleepTimerRemainingMs)
                                )
                            else -> stringResource(R.string.audiobook_sleep_timer_title)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                val presetLabels = mapOf(
                    SleepTimerPreset.OFF to stringResource(R.string.audiobook_sleep_preset_off),
                    SleepTimerPreset.MIN_5 to stringResource(R.string.audiobook_sleep_preset_5m),
                    SleepTimerPreset.MIN_15 to stringResource(R.string.audiobook_sleep_preset_15m),
                    SleepTimerPreset.MIN_30 to stringResource(R.string.audiobook_sleep_preset_30m),
                    SleepTimerPreset.MIN_45 to stringResource(R.string.audiobook_sleep_preset_45m),
                    SleepTimerPreset.MIN_60 to stringResource(R.string.audiobook_sleep_preset_60m),
                    SleepTimerPreset.MIN_90 to stringResource(R.string.audiobook_sleep_preset_90m),
                    SleepTimerPreset.MIN_120 to stringResource(R.string.audiobook_sleep_preset_120m),
                    SleepTimerPreset.END_OF_CHAPTER to stringResource(R.string.audiobook_sleep_preset_end_chapter)
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.audiobook_sleep_preset_label),
                    options = SleepTimerPreset.entries,
                    selectedOption = session.sleepTimerPreset,
                    optionLabel = { presetLabels[it] ?: it.name },
                    onOptionSelected = onSetSleepTimerPreset
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.audiobook_sleep_fade_toggle),
                    subtitle = stringResource(R.string.audiobook_sleep_fade_sub),
                    checked = session.sleepTimerFadeEnabled,
                    onCheckedChange = onSetSleepFadeEnabled
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.audiobook_sleep_chime_toggle),
                    subtitle = stringResource(R.string.audiobook_sleep_chime_sub),
                    checked = session.sleepTimerChimeEnabled,
                    onCheckedChange = onSetSleepChimeEnabled
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.audiobook_sleep_shake_toggle),
                    subtitle = stringResource(R.string.audiobook_sleep_shake_sub),
                    checked = session.shakeToExtendEnabled,
                    onCheckedChange = onSetShakeToExtendEnabled
                )
                if (session.isAudiobookMode) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.audiobook_facedown_toggle),
                        subtitle = stringResource(R.string.audiobook_facedown_sub),
                        checked = session.faceDownAutoPauseEnabled,
                        onCheckedChange = onSetFaceDownAutoPauseEnabled
                    )
                    if (session.faceDownAutoPauseEnabled) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.audiobook_facedown_resume_toggle),
                            subtitle = stringResource(R.string.audiobook_facedown_resume_sub),
                            checked = session.faceDownAutoResumeEnabled,
                            onCheckedChange = onSetFaceDownAutoResumeEnabled
                        )
                    }
                }
            }
        }
    }

    // Real-Time Audio Leveling & Voice Focus
    item {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.player_dsp_section_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                Text(stringResource(R.string.player_dsp_leveling_title), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AudioLevelingMode.entries.forEach { mode ->
                        FilterChip(
                            selected = session.audioEffects.levelingMode == mode,
                            onClick = { onSelectLevelingMode(mode) },
                            label = { Text(stringResource(mode.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(stringResource(R.string.player_dsp_voice_title), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VoiceFocusMode.entries.forEach { mode ->
                        FilterChip(
                            selected = session.audioEffects.voiceFocusMode == mode,
                            onClick = { onSelectVoiceFocusMode(mode) },
                            label = { Text(stringResource(mode.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                session.audioEffects.statusText?.let { status ->
                    Text(status.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (track != null) {
                    Button(
                        onClick = { onSaveLeveledCopy(track.uri, session.audioEffects.levelingMode, session.audioEffects.voiceFocusMode) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.player_save_leveled_copy))
                    }
                }
            }
        }
    }

    // Chapter Markers (.m4b / .mka / .mp3 CHAP / .opus)
    if (session.chapters.isNotEmpty()) {
        item {
            Text(
                text = pluralStringResource(R.plurals.player_chapters_count, session.chapters.size, session.chapters.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
        }
        itemsIndexed(session.chapters, key = { _, ch -> "ch_${ch.index}_${ch.startMs}" }) { _, chapter ->
            val isCurrent = session.currentChapter?.index == chapter.index
            Surface(
                color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().clickable { onJumpToChapter(chapter) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.player_numbered_item, chapter.index + 1, chapter.title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = formatNowPlayingTime(chapter.startMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    // Bookmarks
    if (session.isAudiobookMode || session.bookmarks.isNotEmpty()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = pluralStringResource(R.plurals.player_bookmarks_count, session.bookmarks.size, session.bookmarks.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                TextButton(onClick = onOpenAddBookmark, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.BookmarkBorder, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.player_add_bookmark))
                }
            }
        }
        itemsIndexed(session.bookmarks, key = { _, bm -> "bm_${bm.id}" }) { _, bm ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().clickable { onJumpToBookmark(bm) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(bm.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val timeLabel = formatNowPlayingTime(bm.positionMs)
                        Text(
                            text = if (!bm.chapterTitle.isNullOrBlank()) {
                                stringResource(R.string.player_bookmark_sub_chapter, timeLabel, bm.chapterTitle)
                            } else timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.player_delete_bookmark_desc))
                    }
                }
            }
        }
    }

    // Persistent Queue & Reordering
    if (session.tracks.isNotEmpty()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        if (session.shuffleEnabled) R.string.player_queue_shuffled_header else R.string.player_queue_ordered_header,
                        session.currentIndex + 1,
                        session.tracks.size
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(onClick = onOpenSavePlaylist, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.player_save_playlist))
                }
            }
        }
        itemsIndexed(session.tracks, key = { idx, item -> "q_${idx}_${item.uri}" }) { index, item ->
            val isCurrent = index == session.currentIndex
            Surface(
                color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().clickable { onPlayTrackAt(index) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.player_numbered_item, index + 1, item.displayName),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.player_queue_item_meta, item.extension.uppercase(), formatNowPlayingTime(item.durationMs)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onMoveQueueItem(index, index - 1) }, enabled = index > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = stringResource(R.string.player_move_up_desc))
                    }
                    IconButton(onClick = { onMoveQueueItem(index, index + 1) }, enabled = index < session.tracks.lastIndex) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = stringResource(R.string.player_move_down_desc))
                    }
                }
            }
        }
    }
    item { Spacer(modifier = Modifier.size(20.dp)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NowPlayingDialogs(
    session: FolderAudioSessionState,
    defaultPlaylistName: String,
    showBookmarkDialog: Boolean,
    bookmarkDraft: String,
    onBookmarkDraftChange: (String) -> Unit,
    onDismissBookmark: () -> Unit,
    onAddBookmark: (String) -> Unit,
    showSavePlaylistDialog: Boolean,
    playlistNameDraft: String,
    onPlaylistNameDraftChange: (String) -> Unit,
    onDismissSavePlaylist: () -> Unit,
    onSaveNamedPlaylist: (String) -> Unit,
    showSkinDialog: Boolean,
    skinTheme: PlayerSkinTheme,
    onSelectSkinTheme: (PlayerSkinTheme) -> Unit,
    onDismissSkin: () -> Unit,
    showHeadsetDialog: Boolean,
    headsetMapping: HeadsetButtonMapping,
    onSaveHeadsetMapping: (HeadsetButtonMapping) -> Unit,
    onDismissHeadset: () -> Unit
) {
    if (showBookmarkDialog) {
        AlertDialog(
            onDismissRequest = onDismissBookmark,
            title = { Text(stringResource(R.string.player_dialog_add_bookmark_title)) },
            text = {
                OutlinedTextField(
                    value = bookmarkDraft,
                    onValueChange = onBookmarkDraftChange,
                    label = { Text(stringResource(R.string.player_dialog_bookmark_note_label)) },
                    placeholder = { Text(stringResource(R.string.player_dialog_bookmark_timestamp_hint, formatNowPlayingTime(session.positionMs))) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { onDismissBookmark(); onAddBookmark(bookmarkDraft) }) { Text(stringResource(R.string.player_action_save)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissBookmark) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showSavePlaylistDialog) {
        AlertDialog(
            onDismissRequest = onDismissSavePlaylist,
            title = { Text(stringResource(R.string.player_dialog_save_playlist_title)) },
            text = {
                OutlinedTextField(
                    value = playlistNameDraft,
                    onValueChange = onPlaylistNameDraftChange,
                    label = { Text(stringResource(R.string.player_dialog_playlist_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = { onDismissSavePlaylist(); onSaveNamedPlaylist(playlistNameDraft.ifBlank { defaultPlaylistName }) }) {
                    Text(stringResource(R.string.player_action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissSavePlaylist) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showSkinDialog) {
        AlertDialog(
            onDismissRequest = onDismissSkin,
            title = { Text(stringResource(R.string.music_skin_title)) },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayerSkinTheme.entries.forEach { skin ->
                        FilterChip(
                            selected = skinTheme == skin,
                            onClick = { onSelectSkinTheme(skin); onDismissSkin() },
                            label = { Text(stringResource(skin.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismissSkin) { Text(stringResource(R.string.music_scope_done)) } }
        )
    }

    if (showHeadsetDialog) {
        var doubleDraft by remember { mutableStateOf(headsetMapping.doublePress) }
        var tripleDraft by remember { mutableStateOf(headsetMapping.triplePress) }
        var longDraft by remember { mutableStateOf(headsetMapping.longPress) }
        AlertDialog(
            onDismissRequest = onDismissHeadset,
            title = { Text(stringResource(R.string.music_headset_title)) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(stringResource(R.string.music_headset_subtitle), style = MaterialTheme.typography.bodySmall) }
                    item {
                        Text(stringResource(R.string.music_headset_double_press), fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HeadsetButtonAction.entries.forEach { act ->
                                FilterChip(selected = doubleDraft == act, onClick = { doubleDraft = act }, label = { Text(stringResource(act.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    item {
                        Text(stringResource(R.string.music_headset_triple_press), fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HeadsetButtonAction.entries.forEach { act ->
                                FilterChip(selected = tripleDraft == act, onClick = { tripleDraft = act }, label = { Text(stringResource(act.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    item {
                        Text(stringResource(R.string.music_headset_long_press), fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            HeadsetButtonAction.entries.forEach { act ->
                                FilterChip(selected = longDraft == act, onClick = { longDraft = act }, label = { Text(stringResource(act.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSaveHeadsetMapping(HeadsetButtonMapping(doubleDraft, tripleDraft, longDraft)); onDismissHeadset() }) {
                    Text(stringResource(R.string.player_action_save))
                }
            },
            dismissButton = { TextButton(onClick = onDismissHeadset) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
}

internal fun formatNowPlayingTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
