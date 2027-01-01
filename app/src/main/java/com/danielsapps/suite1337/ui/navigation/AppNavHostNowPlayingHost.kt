package com.danielsapps.suite1337.ui.navigation

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.HeadsetButtonAction
import com.danielsapps.suite1337.core.player.HeadsetButtonMapping
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.ui.ai.speech.CaptionReviewContextMode
import com.danielsapps.suite1337.ui.audiobook.CompanionBookPickerSheet
import com.danielsapps.suite1337.ui.player.NowPlayingSheet
import com.danielsapps.suite1337.ui.player.PlayerSkinTheme
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun AppNavHostNowPlayingHost(
    container: AppContainer,
    navController: NavHostController,
    context: Context,
    navScope: CoroutineScope,
    settings: AppSettings,
    audioSession: FolderAudioSessionState,
    showNowPlayingSheetState: MutableState<Boolean>,
    activeCaptionSheetRequestState: MutableState<CaptionReviewSheetRequest?>,
    lyricsRefreshTrigger: Int
) {
    if (!showNowPlayingSheetState.value || !audioSession.hasActiveSession) return
    val readAlongState by container.readAlongSyncController.state.collectAsStateWithLifecycle()
    val showBoosterChip = settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)
    val boosterBoostPct by if (showBoosterChip) {
        container.volumeBoosterEngine.state.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf(com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState()) }
    }
    var showCompanionPicker by remember { mutableStateOf(false) }
    val activeUriStr = audioSession.currentTrack?.uri?.toString()
    val activeTrackRow = remember(activeUriStr, container.isAppDatabaseInitialized) {
        mutableStateOf<MusicTrackEntity?>(null)
    }
    LaunchedEffect(activeUriStr) {
        activeTrackRow.value = if (activeUriStr != null && container.isAppDatabaseInitialized) {
            runCatching { container.appDatabase.musicLibraryDao().getTrackByUri(activeUriStr) }.getOrNull()
        } else null
    }
    NowPlayingSheet(
        session = audioSession,
        onDismiss = { showNowPlayingSheetState.value = false },
        onTogglePlayPause = container.folderAudioSessionController::togglePlayPause,
        onSeekTo = { pos -> container.folderAudioSessionController.seekTo(pos) },
        onSkipPrevious = container.folderAudioSessionController::skipPrevious,
        onSkipNext = container.folderAudioSessionController::skipNext,
        onSkipBack15 = container.folderAudioSessionController::skipBackAudiobook,
        onSkipForward30 = container.folderAudioSessionController::skipForwardAudiobook,
        onToggleShuffle = container.folderAudioSessionController::toggleShuffle,
        onReshuffle = container.folderAudioSessionController::reshuffle,
        onCycleRepeat = container.folderAudioSessionController::cycleRepeatMode,
        onSelectSpeed = container.folderAudioSessionController::setPlaybackSpeed,
        onSetPitchSemitones = container.folderAudioSessionController::setPitchSemitones,
        onSetTune432Hz = container.folderAudioSessionController::setTune432Hz,
        audioSpectrogramAnalyzer = container.audioSpectrogramAnalyzer,
        audioRingtoneSetter = container.audioRingtoneSetter,
        mediaChapterEditorService = container.mediaChapterEditorService,
        onSetSleepTimerMinutes = container.folderAudioSessionController::setSleepTimerMinutes,
        onSelectLevelingMode = container.folderAudioSessionController::setAudioLevelingMode,
        onSelectVoiceFocusMode = container.folderAudioSessionController::setVoiceFocusMode,
        onSaveLeveledCopy = { uri, leveling, voiceFocus ->
            showNowPlayingSheetState.value = false
            navController.navigate(
                AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.AUDIO_LEVELER, leveling = leveling, voiceFocus = voiceFocus)
            )
        },
        onJumpToChapter = container.folderAudioSessionController::jumpToChapter,
        onJumpToBookmark = container.folderAudioSessionController::jumpToBookmark,
        onSeekGlobalBook = container.folderAudioSessionController::seekGlobalBook,
        onUndoLastSeek = container.folderAudioSessionController::undoLastSeek,
        onJumpToSeekHistory = container.folderAudioSessionController::jumpToSeekHistory,
        onMarkBookFinished = container.folderAudioSessionController::markCurrentBookFinished,
        onResetBookToNew = container.folderAudioSessionController::resetCurrentBookToNew,
        onSaveCharacterNote = container.folderAudioSessionController::saveCharacterNote,
        onDeleteCharacterNote = container.folderAudioSessionController::deleteCharacterNote,
        onSetSleepTimerPreset = container.folderAudioSessionController::setSleepTimerPreset,
        onSetSleepFadeEnabled = container.folderAudioSessionController::setSleepTimerFadeEnabled,
        onSetSleepChimeEnabled = container.folderAudioSessionController::setSleepTimerChimeEnabled,
        onSetShakeToExtendEnabled = container.folderAudioSessionController::setShakeToExtendEnabled,
        onSetFaceDownAutoPauseEnabled = container.folderAudioSessionController::setFaceDownAutoPauseEnabled,
        onSetFaceDownAutoResumeEnabled = container.folderAudioSessionController::setFaceDownAutoResumeEnabled,
        onAddBookmark = container.folderAudioSessionController::addBookmark,
        onDeleteBookmark = container.folderAudioSessionController::deleteBookmark,
        onPlayTrackAt = { idx -> container.folderAudioSessionController.playTrackAt(idx) },
        onMoveQueueItem = container.folderAudioSessionController::moveQueueItem,
        onSaveNamedPlaylist = container.folderAudioSessionController::saveCurrentQueueAsNamedPlaylist,
        fftSpectrumTap = container.lazyFftSpectrumTap,
        localImageLoader = container.wideFormatImageLoader,
        remoteImageLoader = container.remoteImageLoader,
        lyricsRepository = container.lyricsRepository,
        audioTagRepository = container.audioTagRepository,
        coverArtGrabberClient = container.coverArtGrabberClient,
        activeTrackEntity = activeTrackRow.value,
        initialSkinTheme = PlayerSkinTheme.fromName(settings.musicPlayerSkin),
        onSelectSkinTheme = { skin -> navScope.launch { container.appSettingsPreferences.setMusicPlayerSkin(skin.name) } },
        initialHeadsetMapping = HeadsetButtonMapping(
            doublePress = HeadsetButtonAction.fromName(settings.musicHeadsetDoubleAction, HeadsetButtonAction.NEXT_TRACK),
            triplePress = HeadsetButtonAction.fromName(settings.musicHeadsetTripleAction, HeadsetButtonAction.PREVIOUS_TRACK),
            longPress = HeadsetButtonAction.fromName(settings.musicHeadsetLongAction, HeadsetButtonAction.TOGGLE_FAVORITE)
        ),
        onSaveHeadsetMapping = { mapping ->
            navScope.launch {
                container.appSettingsPreferences.setMusicHeadsetButtonActions(
                    doublePress = mapping.doublePress.name,
                    triplePress = mapping.triplePress.name,
                    longPress = mapping.longPress.name
                )
            }
        },
        onToggleFavorite = { uri, fav ->
            navScope.launch {
                container.musicCatalogRepository.setTrackFavorite(uri, fav)
                activeTrackRow.value = activeTrackRow.value?.copy(isFavorite = fav)
                SuiteMusicWidgetUpdater.requestUpdate(context)
            }
        },
        onSetRating = { uri, rating ->
            navScope.launch {
                container.musicCatalogRepository.setTrackRating(uri, rating)
                activeTrackRow.value = activeTrackRow.value?.copy(userRating = rating)
                SuiteMusicWidgetUpdater.requestUpdate(context)
            }
        },
        dlnaCastController = container.dlnaCastSessionController,
        showCastButton = settings.isFeatureVisible(AppFeature.DLNA_CASTING),
        onBuildDlnaCastSpec = {
            val tr = audioSession.currentTrack
            if (tr != null) {
                DlnaCastMediaSpec(
                    title = activeTrackRow.value?.title?.ifBlank { tr.displayName } ?: tr.displayName,
                    mimeType = tr.mimeType.ifBlank { "audio/mpeg" },
                    isVideo = false,
                    sourceUri = tr.uri.toString(),
                    displayFileName = tr.displayName,
                    artistOrSubtitle = activeTrackRow.value?.artist.orEmpty().ifBlank { tr.bucketName },
                    durationMs = audioSession.durationMs,
                    startPositionMs = audioSession.positionMs,
                    sizeBytes = tr.sizeBytes
                )
            } else null
        },
        onPauseLocalForCast = {
            if (audioSession.isPlaying) container.folderAudioSessionController.togglePlayPause()
        },
        onGenerateSyncedLrc = if (settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
            { trackUri, title, artist, album, isHidden ->
                activeCaptionSheetRequestState.value = CaptionReviewSheetRequest(
                    sourceUri = trackUri,
                    displayName = title.ifBlank { "Track" },
                    mode = CaptionReviewContextMode.LYRICS_MUSIC,
                    isHiddenNomedia = isHidden,
                    trackTitle = title,
                    trackArtist = artist,
                    trackAlbum = album
                )
            }
        } else null,
        lyricsRefreshTrigger = lyricsRefreshTrigger,
        companionTitle = readAlongState.companion?.displayName,
        onFollowAlong = readAlongState.companion?.let { comp ->
            {
                showNowPlayingSheetState.value = false
                val uriObj = runCatching {
                    if (comp.uriOrPath.contains("://")) Uri.parse(comp.uriOrPath) else null
                }.getOrNull()
                val route = if (comp.isPdf) {
                    AppRoutes.pdfViewerRoute(
                        mountId = comp.mountId.takeIf { it.isNotBlank() },
                        path = comp.path.takeIf { it.isNotBlank() },
                        uri = uriObj,
                        name = comp.displayName
                    )
                } else {
                    AppRoutes.epubReaderRoute(
                        mountId = comp.mountId.takeIf { it.isNotBlank() },
                        path = comp.path.takeIf { it.isNotBlank() },
                        uri = uriObj,
                        name = comp.displayName
                    )
                }
                navController.navigate(route) { launchSingleTop = true }
            }
        },
        onOpenLinkCompanionPicker = { showCompanionPicker = true },
        volumeBoostPercent = boosterBoostPct.boostPercent,
        onOpenVolumeBooster = if (showBoosterChip) {
            {
                showNowPlayingSheetState.value = false
                navController.navigate(AppRoutes.VOLUME_BOOSTER) { launchSingleTop = true }
            }
        } else null
    )
    if (showCompanionPicker && audioSession.currentTrack != null) {
        val curTrack = audioSession.currentTrack
        val bookKey = audioSession.activeBookTimeline?.bookKey ?: "single:${curTrack.uri}"
        val bookTitle = audioSession.activeBookTimeline?.displayTitle ?: curTrack.displayName
        CompanionBookPickerSheet(
            bookKey = bookKey,
            bookTitle = bookTitle,
            primaryAudioUriOrPath = curTrack.uri.toString(),
            currentCompanion = readAlongState.companion,
            companionScanner = container.readAlongCompanionScanner,
            onSelectCompanion = { chosen ->
                navScope.launch {
                    container.readAlongSyncController.linkManualCompanion(bookKey, curTrack.uri.toString(), chosen)
                }
            },
            onUnlinkCompanion = {
                navScope.launch {
                    container.readAlongSyncController.unlinkManualCompanion(bookKey)
                }
            },
            onDismiss = { showCompanionPicker = false }
        )
    }
}

internal data class CaptionReviewSheetRequest(
    val sourceUri: Uri,
    val displayName: String,
    val mode: CaptionReviewContextMode,
    val isHiddenNomedia: Boolean = false,
    val trackTitle: String? = null,
    val trackArtist: String? = null,
    val trackAlbum: String? = null,
    val onAttachSubtitle: ((Uri, String) -> Unit)? = null
)
