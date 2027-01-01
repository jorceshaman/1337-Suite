package com.danielsapps.suite1337.ui.player

import android.net.Uri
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.SeekHistoryEntry
import com.danielsapps.suite1337.core.audiobook.SleepTimerPreset
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.lyrics.LrcLibFetchResult
import com.danielsapps.suite1337.core.music.lyrics.LyricsDocument
import com.danielsapps.suite1337.core.music.lyrics.LyricsRepository
import com.danielsapps.suite1337.core.music.tags.AudioTagRepository
import com.danielsapps.suite1337.core.music.tags.CoverArtGrabberClient
import com.danielsapps.suite1337.core.player.ActivePlayerEngine
import com.danielsapps.suite1337.core.player.AudioEffectsState
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.HeadsetButtonMapping
import com.danielsapps.suite1337.core.player.MediaChapter
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.ui.audiobook.CharacterGlossarySheet
import com.danielsapps.suite1337.ui.audiobook.SeekHistorySheet
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.music.tags.TagEditorSheet
import com.danielsapps.suite1337.ui.remote.dlna.DlnaCastSheet
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingSheet(
    session: FolderAudioSessionState,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipBack15: () -> Unit,
    onSkipForward30: () -> Unit,
    onToggleShuffle: () -> Unit,
    onReshuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetPitchSemitones: (Float) -> Unit = {},
    onSetTune432Hz: (Boolean) -> Unit = {},
    audioSpectrogramAnalyzer: com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer? = null,
    audioRingtoneSetter: com.danielsapps.suite1337.core.media.AudioRingtoneSetter? = null,
    mediaChapterEditorService: com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService? = null,
    onSetSleepTimerMinutes: (Int?) -> Unit,
    onSelectLevelingMode: (AudioLevelingMode) -> Unit,
    onSelectVoiceFocusMode: (VoiceFocusMode) -> Unit,
    onSaveLeveledCopy: (Uri, AudioLevelingMode, VoiceFocusMode) -> Unit,
    onJumpToChapter: (MediaChapter) -> Unit,
    onAddBookmark: (String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onSaveNamedPlaylist: (String) -> Unit,
    onJumpToBookmark: (AudiobookBookmarkEntity) -> Unit = { onSeekTo(it.positionMs) },
    onSeekGlobalBook: (Long) -> Unit = onSeekTo,
    onUndoLastSeek: () -> Unit = {},
    onJumpToSeekHistory: (SeekHistoryEntry) -> Unit = { onSeekTo(it.fromPositionMs) },
    onMarkBookFinished: () -> Unit = {},
    onResetBookToNew: () -> Unit = {},
    onSaveCharacterNote: (String, String, Long, Long) -> Unit = { _, _, _, _ -> },
    onDeleteCharacterNote: (Long) -> Unit = {},
    onSetSleepTimerPreset: (SleepTimerPreset) -> Unit = { onSetSleepTimerMinutes(it.minutes) },
    onSetSleepFadeEnabled: (Boolean) -> Unit = {},
    onSetSleepChimeEnabled: (Boolean) -> Unit = {},
    onSetShakeToExtendEnabled: (Boolean) -> Unit = {},
    onSetFaceDownAutoPauseEnabled: (Boolean) -> Unit = {},
    onSetFaceDownAutoResumeEnabled: (Boolean) -> Unit = {},
    fftSpectrumTap: LazyFftSpectrumTap? = null,
    localImageLoader: ImageLoader? = null,
    remoteImageLoader: ImageLoader? = null,
    lyricsRepository: LyricsRepository? = null,
    audioTagRepository: AudioTagRepository? = null,
    coverArtGrabberClient: CoverArtGrabberClient? = null,
    activeTrackEntity: MusicTrackEntity? = null,
    initialSkinTheme: PlayerSkinTheme = PlayerSkinTheme.DYNAMIC_COVER_MATERIAL_YOU,
    onSelectSkinTheme: (PlayerSkinTheme) -> Unit = {},
    initialHeadsetMapping: HeadsetButtonMapping = HeadsetButtonMapping(),
    onSaveHeadsetMapping: (HeadsetButtonMapping) -> Unit = {},
    onToggleFavorite: (String, Boolean) -> Unit = { _, _ -> },
    onSetRating: (String, Int) -> Unit = { _, _ -> },
    dlnaCastController: DlnaCastSessionController? = null,
    showCastButton: Boolean = false,
    onBuildDlnaCastSpec: (() -> DlnaCastMediaSpec?)? = null,
    onPauseLocalForCast: (() -> Unit)? = null,
    onGenerateSyncedLrc: ((trackUri: Uri, title: String, artist: String, album: String, isHidden: Boolean) -> Unit)? = null,
    lyricsRefreshTrigger: Int = 0,
    companionTitle: String? = null,
    onFollowAlong: (() -> Unit)? = null,
    onOpenLinkCompanionPicker: (() -> Unit)? = null,
    volumeBoostPercent: Int = 0,
    onOpenVolumeBooster: (() -> Unit)? = null
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var skinTheme by remember(initialSkinTheme) { mutableStateOf(initialSkinTheme) }
    val coverUri = remember(activeTrackEntity?.albumArtUri) {
        activeTrackEntity?.albumArtUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
    }
    val activeCoverLoader = remember(coverUri, activeTrackEntity?.sourceType, localImageLoader, remoteImageLoader) {
        val isRemoteCover = NavidromeUriCodec.isNavidromeCoverUri(coverUri?.toString()) ||
            (activeTrackEntity != null && activeTrackEntity.sourceType != MusicTrackEntity.SOURCE_LOCAL)
        if (isRemoteCover) (remoteImageLoader ?: localImageLoader) else localImageLoader
    }
    val palette = rememberPlayerSkinPalette(skin = skinTheme, coverUri = coverUri)
    var showTagEditor by remember { mutableStateOf(false) }
    var showCastSheet by remember { mutableStateOf(false) }
    var showSpectrogramSheet by remember { mutableStateOf(false) }
    var showRingtoneDialog by remember { mutableStateOf(false) }
    var showChapterEditorSheet by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.containerColor,
        contentColor = palette.contentColor
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (skinTheme == PlayerSkinTheme.BLURRED_COVER_BACKDROP && coverUri != null && activeCoverLoader != null) {
                AsyncImage(
                    model = WideFormatImageLoader.coilModelFor(coverUri),
                    imageLoader = activeCoverLoader,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize().blur(28.dp)
                )
                Box(modifier = Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.62f)))
            }
            NowPlayingSheetContent(
                session = session,
                onTogglePlayPause = onTogglePlayPause,
                onSeekTo = onSeekTo,
                onSkipPrevious = onSkipPrevious,
                onSkipNext = onSkipNext,
                onSkipBack15 = onSkipBack15,
                onSkipForward30 = onSkipForward30,
                onToggleShuffle = onToggleShuffle,
                onReshuffle = onReshuffle,
                onCycleRepeat = onCycleRepeat,
                onSelectSpeed = onSelectSpeed,
                onSetPitchSemitones = onSetPitchSemitones,
                onSetTune432Hz = onSetTune432Hz,
                onOpenSpectrogram = audioSpectrogramAnalyzer?.let { { showSpectrogramSheet = true } },
                onOpenRingtone = audioRingtoneSetter?.let { { showRingtoneDialog = true } },
                onOpenChapterEditor = mediaChapterEditorService?.let { { showChapterEditorSheet = true } },
                onSetSleepTimerMinutes = onSetSleepTimerMinutes,
                onSelectLevelingMode = onSelectLevelingMode,
                onSelectVoiceFocusMode = onSelectVoiceFocusMode,
                onSaveLeveledCopy = onSaveLeveledCopy,
                onJumpToChapter = onJumpToChapter,
                onJumpToBookmark = onJumpToBookmark,
                onAddBookmark = onAddBookmark,
                onDeleteBookmark = onDeleteBookmark,
                onPlayTrackAt = onPlayTrackAt,
                onMoveQueueItem = onMoveQueueItem,
                onSaveNamedPlaylist = onSaveNamedPlaylist,
                onSeekGlobalBook = onSeekGlobalBook,
                onUndoLastSeek = onUndoLastSeek,
                onJumpToSeekHistory = onJumpToSeekHistory,
                onMarkBookFinished = onMarkBookFinished,
                onResetBookToNew = onResetBookToNew,
                onSaveCharacterNote = onSaveCharacterNote,
                onDeleteCharacterNote = onDeleteCharacterNote,
                onSetSleepTimerPreset = onSetSleepTimerPreset,
                onSetSleepFadeEnabled = onSetSleepFadeEnabled,
                onSetSleepChimeEnabled = onSetSleepChimeEnabled,
                onSetShakeToExtendEnabled = onSetShakeToExtendEnabled,
                onSetFaceDownAutoPauseEnabled = onSetFaceDownAutoPauseEnabled,
                onSetFaceDownAutoResumeEnabled = onSetFaceDownAutoResumeEnabled,
                fftSpectrumTap = fftSpectrumTap,
                localImageLoader = activeCoverLoader,
                lyricsRepository = lyricsRepository,
                coverUri = coverUri,
                activeTrackEntity = activeTrackEntity,
                skinTheme = skinTheme,
                palette = palette,
                onSelectSkinTheme = { selected -> skinTheme = selected; onSelectSkinTheme(selected) },
                headsetMapping = initialHeadsetMapping,
                onSaveHeadsetMapping = onSaveHeadsetMapping,
                onToggleFavorite = onToggleFavorite,
                onSetRating = onSetRating,
                onOpenTagEditor = if (activeTrackEntity != null && audioTagRepository != null && coverArtGrabberClient != null) {
                    { showTagEditor = true }
                } else null,
                onOpenCast = if (showCastButton && dlnaCastController != null && onBuildDlnaCastSpec != null) {
                    { showCastSheet = true }
                } else null,
                onGenerateSyncedLrc = onGenerateSyncedLrc,
                lyricsRefreshTrigger = lyricsRefreshTrigger,
                companionTitle = companionTitle,
                onFollowAlong = onFollowAlong,
                onOpenLinkCompanionPicker = onOpenLinkCompanionPicker,
                volumeBoostPercent = volumeBoostPercent,
                onOpenVolumeBooster = onOpenVolumeBooster
            )
        }
    }

    if (showTagEditor && activeTrackEntity != null && audioTagRepository != null && coverArtGrabberClient != null) {
        TagEditorSheet(
            tracks = listOf(activeTrackEntity),
            audioTagRepository = audioTagRepository,
            coverArtGrabberClient = coverArtGrabberClient,
            onSaved = { showTagEditor = false },
            onDismiss = { showTagEditor = false }
        )
    }
    if (showCastSheet && dlnaCastController != null && onBuildDlnaCastSpec != null) {
        DlnaCastSheet(
            controller = dlnaCastController,
            mediaSpecProvider = onBuildDlnaCastSpec,
            onDismiss = { showCastSheet = false },
            onCastStartedPauseLocal = { onPauseLocalForCast?.invoke() }
        )
    }
    val curTrack = session.currentTrack
    if (showSpectrogramSheet && audioSpectrogramAnalyzer != null && curTrack != null) {
        com.danielsapps.suite1337.ui.music.AudioSpectrogramSheet(
            uri = curTrack.uri,
            displayName = curTrack.displayName,
            analyzer = audioSpectrogramAnalyzer,
            onDismiss = { showSpectrogramSheet = false }
        )
    }
    if (showRingtoneDialog && audioRingtoneSetter != null && curTrack != null) {
        val rtCtx = LocalContext.current
        com.danielsapps.suite1337.ui.music.SetRingtoneDialog(
            uri = curTrack.uri,
            displayName = curTrack.displayName,
            ringtoneSetter = audioRingtoneSetter,
            onResultMessage = { msg ->
                android.widget.Toast.makeText(rtCtx, msg, android.widget.Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showRingtoneDialog = false }
        )
    }
    if (showChapterEditorSheet && mediaChapterEditorService != null && curTrack != null) {
        com.danielsapps.suite1337.ui.studio.ChapterEditorSheet(
            sourceUri = curTrack.uri,
            displayName = curTrack.displayName,
            durationMs = session.durationMs,
            currentPlayheadMs = session.positionMs,
            service = mediaChapterEditorService,
            onDismiss = { showChapterEditorSheet = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NowPlayingSheetContent(
    session: FolderAudioSessionState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipBack15: () -> Unit,
    onSkipForward30: () -> Unit,
    onToggleShuffle: () -> Unit,
    onReshuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetPitchSemitones: (Float) -> Unit = {},
    onSetTune432Hz: (Boolean) -> Unit = {},
    onOpenSpectrogram: (() -> Unit)? = null,
    onOpenRingtone: (() -> Unit)? = null,
    onOpenChapterEditor: (() -> Unit)? = null,
    onSetSleepTimerMinutes: (Int?) -> Unit,
    onSelectLevelingMode: (AudioLevelingMode) -> Unit,
    onSelectVoiceFocusMode: (VoiceFocusMode) -> Unit,
    onSaveLeveledCopy: (Uri, AudioLevelingMode, VoiceFocusMode) -> Unit,
    onJumpToChapter: (MediaChapter) -> Unit,
    onAddBookmark: (String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onSaveNamedPlaylist: (String) -> Unit,
    onJumpToBookmark: (AudiobookBookmarkEntity) -> Unit = { onSeekTo(it.positionMs) },
    onSeekGlobalBook: (Long) -> Unit = onSeekTo,
    onUndoLastSeek: () -> Unit = {},
    onJumpToSeekHistory: (SeekHistoryEntry) -> Unit = { onSeekTo(it.fromPositionMs) },
    onMarkBookFinished: () -> Unit = {},
    onResetBookToNew: () -> Unit = {},
    onSaveCharacterNote: (String, String, Long, Long) -> Unit = { _, _, _, _ -> },
    onDeleteCharacterNote: (Long) -> Unit = {},
    onSetSleepTimerPreset: (SleepTimerPreset) -> Unit = { onSetSleepTimerMinutes(it.minutes) },
    onSetSleepFadeEnabled: (Boolean) -> Unit = {},
    onSetSleepChimeEnabled: (Boolean) -> Unit = {},
    onSetShakeToExtendEnabled: (Boolean) -> Unit = {},
    onSetFaceDownAutoPauseEnabled: (Boolean) -> Unit = {},
    onSetFaceDownAutoResumeEnabled: (Boolean) -> Unit = {},
    fftSpectrumTap: LazyFftSpectrumTap? = null,
    localImageLoader: ImageLoader? = null,
    lyricsRepository: LyricsRepository? = null,
    coverUri: Uri? = null,
    activeTrackEntity: MusicTrackEntity? = null,
    skinTheme: PlayerSkinTheme = PlayerSkinTheme.DYNAMIC_COVER_MATERIAL_YOU,
    palette: PlayerSkinPalette? = null,
    onSelectSkinTheme: (PlayerSkinTheme) -> Unit = {},
    headsetMapping: HeadsetButtonMapping = HeadsetButtonMapping(),
    onSaveHeadsetMapping: (HeadsetButtonMapping) -> Unit = {},
    onToggleFavorite: (String, Boolean) -> Unit = { _, _ -> },
    onSetRating: (String, Int) -> Unit = { _, _ -> },
    onOpenTagEditor: (() -> Unit)? = null,
    onOpenCast: (() -> Unit)? = null,
    onGenerateSyncedLrc: ((trackUri: Uri, title: String, artist: String, album: String, isHidden: Boolean) -> Unit)? = null,
    lyricsRefreshTrigger: Int = 0,
    companionTitle: String? = null,
    onFollowAlong: (() -> Unit)? = null,
    onOpenLinkCompanionPicker: (() -> Unit)? = null,
    volumeBoostPercent: Int = 0,
    onOpenVolumeBooster: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val track = session.currentTrack
    val duration = session.durationMs.coerceAtLeast(1L)
    val defaultPlaylistName = stringResource(R.string.player_default_playlist_name)
    var showBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkDraft by remember { mutableStateOf("") }
    var showSavePlaylistDialog by remember { mutableStateOf(false) }
    var playlistNameDraft by remember { mutableStateOf(session.folderName.ifBlank { defaultPlaylistName }) }
    var heroMode by remember { mutableStateOf(NowPlayingHeroMode.ALBUM_ART) }
    var showSkinDialog by remember { mutableStateOf(false) }
    var showHeadsetDialog by remember { mutableStateOf(false) }
    var showSeekHistorySheet by remember { mutableStateOf(false) }
    var showCharacterSheet by remember { mutableStateOf(false) }

    var lyricsDoc by remember(track?.uri) { mutableStateOf<LyricsDocument?>(null) }
    var lyricsOffsetMs by remember(track?.uri) { mutableIntStateOf(0) }
    var isFetchingLyrics by remember { mutableStateOf(false) }
    var lyricsStatus by remember(track?.uri) { mutableStateOf<String?>(null) }
    val canFetchLrclib = remember(track?.uri, track?.isHiddenFile) {
        lyricsRepository != null && track != null && !track.isHiddenFile && LyricsRepository.isDeviceOnline(context)
    }

    LaunchedEffect(track?.uri, lyricsRepository, lyricsRefreshTrigger) {
        if (track == null || lyricsRepository == null) return@LaunchedEffect
        lyricsDoc = lyricsRepository.loadLyricsForTrack(
            trackUri = track.uri,
            extensionHint = track.extension,
            artistHint = activeTrackEntity?.artist,
            titleHint = activeTrackEntity?.title
        )
        lyricsOffsetMs = lyricsRepository.loadUserOffsetMs(track.uri)
    }

    val effectiveAccent = palette?.accentColor ?: MaterialTheme.colorScheme.primary
    val effectiveContent = palette?.contentColor ?: MaterialTheme.colorScheme.onSurface

    LazyColumn(
        modifier = Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (session.isAudiobookMode) Icons.Default.Headphones else Icons.Default.Audiotrack,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track?.displayName ?: stringResource(R.string.player_nothing_playing),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val folderLabel = session.folderName.ifBlank { stringResource(R.string.player_now_playing_label) }
                        val engineLabel = stringResource(session.activeEngine.labelRes)
                        Text(
                            text = stringResource(
                                if (session.isAudiobookMode) R.string.player_now_playing_audiobook_meta else R.string.player_mini_music_sub,
                                folderLabel,
                                engineLabel
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                session.smartRewindNotice?.let { notice ->
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = notice.asString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                if (!session.fallbackReason.isNullOrBlank()) {
                    Text(session.fallbackReason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                if (!session.errorMessage.isNullOrBlank()) {
                    Text(session.errorMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        if (track != null && !session.isAudiobookMode) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NowPlayingHeroMode.entries.forEach { m ->
                            FilterChip(
                                selected = heroMode == m,
                                onClick = { heroMode = m },
                                label = { Text(stringResource(m.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    if (heroMode == NowPlayingHeroMode.LYRICS) {
                        SyncedLyricsPanel(
                            lyrics = lyricsDoc,
                            positionMs = session.positionMs,
                            userOffsetMs = lyricsOffsetMs,
                            canFetchLrclib = canFetchLrclib,
                            isFetchingLrclib = isFetchingLyrics,
                            accentColor = effectiveAccent,
                            contentColor = effectiveContent,
                            onSeekTo = onSeekTo,
                            onAdjustOffsetMs = { nextOffset ->
                                val clamped = nextOffset.coerceIn(-15_000, 15_000)
                                lyricsOffsetMs = clamped
                                scope.launch { lyricsRepository?.saveUserOffsetMs(track.uri, clamped) }
                            },
                            onFetchLrclib = {
                                val repo = lyricsRepository ?: return@SyncedLyricsPanel
                                isFetchingLyrics = true; lyricsStatus = null
                                scope.launch {
                                    val artistStr = activeTrackEntity?.artist.orEmpty()
                                    val albumStr = activeTrackEntity?.album.orEmpty()
                                    val titleStr = activeTrackEntity?.title?.ifBlank { track.displayName } ?: track.displayName
                                    when (val res = repo.fetchFromLrclib(track.uri, titleStr, artistStr, albumStr, (session.durationMs / 1000L).toInt(), track.isHiddenFile)) {
                                        is LrcLibFetchResult.Success -> { lyricsDoc = res.document; lyricsStatus = resources.getString(R.string.music_lyrics_fetched_ok) }
                                        LrcLibFetchResult.NotFound -> lyricsStatus = resources.getString(R.string.music_lyrics_fetch_not_found)
                                        else -> lyricsStatus = resources.getString(R.string.music_lyrics_fetch_failed)
                                    }
                                    isFetchingLyrics = false
                                }
                            },
                            onGenerateSyncedLrc = onGenerateSyncedLrc?.let { cb ->
                                {
                                    cb(track.uri, activeTrackEntity?.title?.ifBlank { track.displayName } ?: track.displayName, activeTrackEntity?.artist.orEmpty(), activeTrackEntity?.album.orEmpty(), track.isHiddenFile)
                                }
                            }
                        )
                        lyricsStatus?.let { msg -> Text(msg, style = MaterialTheme.typography.labelSmall, color = effectiveAccent) }
                    } else if (localImageLoader != null) {
                        ZeroPermissionVisualizerHero(heroMode, session.isPlaying, session.positionMs, session.activeEngine, coverUri, localImageLoader, fftSpectrumTap, effectiveAccent)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        if (activeTrackEntity != null) {
                            IconButton(onClick = { onToggleFavorite(activeTrackEntity.trackUri, !activeTrackEntity.isFavorite) }) {
                                Icon(if (activeTrackEntity.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, contentDescription = stringResource(R.string.gallery_action_favorite), tint = if (activeTrackEntity.isFavorite) effectiveAccent else effectiveContent)
                            }
                            (1..5).forEach { star ->
                                IconButton(onClick = { onSetRating(activeTrackEntity.trackUri, if (activeTrackEntity.userRating == star) 0 else star) }) {
                                    Icon(if (activeTrackEntity.userRating >= star) Icons.Default.Star else Icons.Default.StarBorder, contentDescription = stringResource(R.string.music_rate_stars_cd, star), tint = if (activeTrackEntity.userRating >= star) effectiveAccent else effectiveContent.copy(alpha = 0.65f))
                                }
                            }
                        }
                        if (onOpenCast != null) {
                            TextButton(onClick = onOpenCast, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Cast, contentDescription = stringResource(R.string.player_cast_dlna_cd))
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.player_cast_dlna_btn))
                            }
                        }
                        if (onOpenTagEditor != null) {
                            TextButton(onClick = onOpenTagEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = null)
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.music_tags_edit_track))
                            }
                        }
                        IconButton(onClick = { showSkinDialog = true }) { Icon(Icons.Default.Palette, contentDescription = stringResource(R.string.music_skin_title), tint = effectiveContent) }
                        IconButton(onClick = { showHeadsetDialog = true }) { Icon(Icons.Default.Headset, contentDescription = stringResource(R.string.music_headset_title), tint = effectiveContent) }
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                session.currentChapter?.let { ch ->
                    Text(
                        text = stringResource(R.string.player_chapter_banner, ch.index + 1, ch.title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    SuiteSlider(
                        value = session.positionMs.coerceIn(0L, duration).toFloat(),
                        onValueChange = { onSeekTo(it.toLong()) },
                        valueRange = 0f..duration.toFloat(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatNowPlayingTime(session.positionMs), style = MaterialTheme.typography.labelSmall)
                        Text(formatNowPlayingTime(session.durationMs), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        item {
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (session.isAudiobookMode) {
                    OutlinedButton(onClick = onSkipBack15, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.player_skip_back_15s)) }
                    Button(onClick = onTogglePlayPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(if (session.isPlaying) R.string.player_action_pause else R.string.player_action_play))
                    }
                    OutlinedButton(onClick = onSkipForward30, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Forward30, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.player_skip_forward_30s))
                    }
                    FilledTonalButton(onClick = { bookmarkDraft = ""; showBookmarkDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.BookmarkAdd, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.player_action_bookmark))
                    }
                } else {
                    OutlinedButton(onClick = onSkipPrevious, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.player_action_previous)) }
                    Button(onClick = onTogglePlayPause, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(if (session.isPlaying) R.string.player_action_pause else R.string.player_action_play))
                    }
                    OutlinedButton(onClick = onSkipNext, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.player_action_next)) }
                }
                FilterChip(
                    selected = session.shuffleEnabled,
                    onClick = onToggleShuffle,
                    leadingIcon = { Icon(Icons.Default.Shuffle, contentDescription = null) },
                    label = { Text(stringResource(if (session.shuffleEnabled) R.string.player_shuffle_on else R.string.player_shuffle_off)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (session.shuffleEnabled) {
                    FilterChip(
                        selected = false,
                        onClick = onReshuffle,
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        label = { Text(stringResource(R.string.player_reshuffle)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                FilterChip(
                    selected = session.repeatMode != PlaylistEntity.REPEAT_OFF,
                    onClick = onCycleRepeat,
                    leadingIcon = { Icon(if (session.repeatMode == PlaylistEntity.REPEAT_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat, contentDescription = null) },
                    label = {
                        Text(stringResource(when (session.repeatMode) {
                            PlaylistEntity.REPEAT_ONE -> R.string.player_repeat_one
                            PlaylistEntity.REPEAT_ALL -> R.string.player_repeat_all
                            else -> R.string.player_repeat_off
                        }))
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (onOpenVolumeBooster != null) {
                    com.danielsapps.suite1337.ui.music.booster.VolumeBoosterQuickChip(
                        boostPercent = volumeBoostPercent,
                        onClick = onOpenVolumeBooster
                    )
                }
            }
        }

        if (track != null) {
            item {
                val convLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                val isSynthOrTracker = track.extension.lowercase(java.util.Locale.US) in
                    com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.SYNTH_TRACKER_MIDI_EXTS
                val supportsChapters = track.extension.lowercase(java.util.Locale.US) in setOf("m4b", "m4a", "mp4", "mkv")
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                R.string.player_pitch_semitones_fmt,
                                session.pitchSemitones
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = session.tune432Hz,
                                onClick = { onSetTune432Hz(!session.tune432Hz) },
                                label = { Text(stringResource(R.string.player_pitch_432hz_chip)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            if (kotlin.math.abs(session.pitchSemitones) > 0.05f || session.tune432Hz) {
                                TextButton(
                                    onClick = {
                                        onSetPitchSemitones(0f)
                                        onSetTune432Hz(false)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.common_reset))
                                }
                            }
                        }
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        SuiteSlider(
                            value = session.pitchSemitones,
                            onValueChange = onSetPitchSemitones,
                            valueRange = -12f..12f,
                            steps = 23,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (onOpenSpectrogram != null) {
                            OutlinedButton(onClick = onOpenSpectrogram, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.music_spectrogram_btn))
                            }
                        }
                        if (onOpenRingtone != null) {
                            OutlinedButton(onClick = onOpenRingtone, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.ringtone_btn_set))
                            }
                        }
                        if (onOpenChapterEditor != null && supportsChapters) {
                            OutlinedButton(onClick = onOpenChapterEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.chapter_editor_title))
                            }
                        }
                        if (isSynthOrTracker && convLauncher != null) {
                            OutlinedButton(
                                onClick = {
                                    convLauncher(
                                        listOf(
                                            com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                                                path = track.uri.path?.takeIf { track.uri.scheme == "file" },
                                                uriString = track.uri.toString(),
                                                displayName = track.displayName,
                                                mimeType = track.mimeType
                                            )
                                        )
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.music_export_synth_btn))
                            }
                        }
                    }
                }
            }
        }

        nowPlayingAudiobookAndQueueSections(
            session = session,
            onSeekGlobalBook = onSeekGlobalBook,
            onUndoLastSeek = onUndoLastSeek,
            onOpenSeekHistory = { showSeekHistorySheet = true },
            onOpenCharacterGlossary = { showCharacterSheet = true },
            onMarkBookFinished = onMarkBookFinished,
            onResetBookToNew = onResetBookToNew,
            onSelectSpeed = onSelectSpeed,
            onSetSleepTimerPreset = onSetSleepTimerPreset,
            onSetSleepFadeEnabled = onSetSleepFadeEnabled,
            onSetSleepChimeEnabled = onSetSleepChimeEnabled,
            onSetShakeToExtendEnabled = onSetShakeToExtendEnabled,
            onSetFaceDownAutoPauseEnabled = onSetFaceDownAutoPauseEnabled,
            onSetFaceDownAutoResumeEnabled = onSetFaceDownAutoResumeEnabled,
            onSelectLevelingMode = onSelectLevelingMode,
            onSelectVoiceFocusMode = onSelectVoiceFocusMode,
            onSaveLeveledCopy = onSaveLeveledCopy,
            onJumpToChapter = onJumpToChapter,
            onJumpToBookmark = onJumpToBookmark,
            onOpenAddBookmark = { bookmarkDraft = ""; showBookmarkDialog = true },
            onDeleteBookmark = onDeleteBookmark,
            onPlayTrackAt = onPlayTrackAt,
            onMoveQueueItem = onMoveQueueItem,
            onOpenSavePlaylist = { playlistNameDraft = session.folderName.ifBlank { defaultPlaylistName }; showSavePlaylistDialog = true },
            companionTitle = companionTitle,
            onFollowAlong = onFollowAlong,
            onOpenLinkCompanionPicker = onOpenLinkCompanionPicker
        )
    }

    NowPlayingDialogs(
        session = session,
        defaultPlaylistName = defaultPlaylistName,
        showBookmarkDialog = showBookmarkDialog,
        bookmarkDraft = bookmarkDraft,
        onBookmarkDraftChange = { bookmarkDraft = it },
        onDismissBookmark = { showBookmarkDialog = false },
        onAddBookmark = onAddBookmark,
        showSavePlaylistDialog = showSavePlaylistDialog,
        playlistNameDraft = playlistNameDraft,
        onPlaylistNameDraftChange = { playlistNameDraft = it },
        onDismissSavePlaylist = { showSavePlaylistDialog = false },
        onSaveNamedPlaylist = onSaveNamedPlaylist,
        showSkinDialog = showSkinDialog,
        skinTheme = skinTheme,
        onSelectSkinTheme = onSelectSkinTheme,
        onDismissSkin = { showSkinDialog = false },
        showHeadsetDialog = showHeadsetDialog,
        headsetMapping = headsetMapping,
        onSaveHeadsetMapping = onSaveHeadsetMapping,
        onDismissHeadset = { showHeadsetDialog = false }
    )

    if (showSeekHistorySheet) {
        SeekHistorySheet(
            entries = session.seekHistory,
            onUndoLast = onUndoLastSeek,
            onJumpToEntry = onJumpToSeekHistory,
            onDismiss = { showSeekHistorySheet = false }
        )
    }
    if (showCharacterSheet) {
        CharacterGlossarySheet(
            bookTitle = session.activeBookTimeline?.displayTitle ?: session.folderName,
            notes = session.activeCharacterNotes,
            currentPositionMs = session.globalBookPositionMs,
            onSaveNote = onSaveCharacterNote,
            onDeleteNote = onDeleteCharacterNote,
            onJumpToTimestamp = { ts -> onSeekGlobalBook(ts); showCharacterSheet = false },
            onDismiss = { showCharacterSheet = false }
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun NowPlayingSheetLargeFontPreview() {
    val book = GalleryMediaItem(
        id = "book_1",
        mediaStoreId = null,
        uri = Uri.parse("file:///storage/emulated/0/Audiobooks/Dune_Unabridged.m4b"),
        displayName = "Dune_Unabridged_Complete.m4b",
        mimeType = "audio/mp4",
        extension = "m4b",
        sizeBytes = 420_000_000L,
        width = 0,
        height = 0,
        durationMs = 75_600_000L,
        dateModifiedSec = 0L,
        dateTakenMs = 0L,
        bucketId = "audiobooks",
        bucketName = "Audiobooks",
        relativePath = "Audiobooks/",
        isVideo = false,
        mediaFamily = MediaFamily.AUDIO
    )
    _1337VideoEditorTheme {
        Surface {
            NowPlayingSheetContent(
                session = FolderAudioSessionState(
                    folderName = "Audiobooks",
                    isAudiobookMode = true,
                    tracks = listOf(book),
                    currentTrack = book,
                    isPlaying = true,
                    positionMs = 1_845_000L,
                    durationMs = 75_600_000L,
                    playbackSpeed = 1.5f,
                    smartRewindNotice = UiText.PluralResource(R.plurals.player_smart_rewind_notice, 8),
                    chapters = listOf(MediaChapter(0, "Chapter 1: Caladan", 0L, 1_800_000L)),
                    currentChapter = MediaChapter(0, "Chapter 1: Caladan", 0L, 1_800_000L),
                    bookmarks = listOf(AudiobookBookmarkEntity(1L, book.uri.toString(), 1_820_000L, "Quote", "Ch 1")),
                    audioEffects = AudioEffectsState(AudioLevelingMode.NIGHT_MODE, VoiceFocusMode.VOICE_FOCUS, true),
                    activeEngine = ActivePlayerEngine.EXO_PLAYER
                ),
                onTogglePlayPause = {}, onSeekTo = {}, onSkipPrevious = {}, onSkipNext = {}, onSkipBack15 = {},
                onSkipForward30 = {}, onToggleShuffle = {}, onReshuffle = {}, onCycleRepeat = {}, onSelectSpeed = {},
                onSetSleepTimerMinutes = {}, onSelectLevelingMode = {}, onSelectVoiceFocusMode = {},
                onSaveLeveledCopy = { _, _, _ -> }, onJumpToChapter = {}, onAddBookmark = {}, onDeleteBookmark = {},
                onPlayTrackAt = {}, onMoveQueueItem = { _, _ -> }, onSaveNamedPlaylist = {}
            )
        }
    }
}
