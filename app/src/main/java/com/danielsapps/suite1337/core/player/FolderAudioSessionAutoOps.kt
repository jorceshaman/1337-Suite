package com.danielsapps.suite1337.core.player

import android.net.Uri
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Android Auto & zero-video-decoder video-audio queue extensions for [FolderAudioSessionController].
 */
fun FolderAudioSessionController.playVideoAudioQueue(
    playlistId: String,
    queueName: String,
    videos: List<GalleryMediaItem>,
    startIndex: Int = 0,
    startPositionMs: Long? = null
) {
    if (videos.isEmpty()) return
    val safeIdx = startIndex.coerceIn(0, videos.lastIndex)
    val chosen = videos[safeIdx]
    videos.forEach { trackCatalogByUri[it.uri.toString()] = it }
    if (videos.any { RemoteStreamUri.isRemoteUriString(it.uri.toString()) }) {
        ensureRemoteStreamRegistryReady?.invoke()
    }
    scope.launch {
        val saved = if (startPositionMs == null) {
            runCatching { progressStore.getProgress(chosen.uri.toString()) }.getOrNull()
        } else null
        val resumeMs = VideoAudioProgressSync.resolveResumePositionMs(saved, startPositionMs)
        val safeSpeed = saved?.playbackSpeed?.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
            ?: _state.value.playbackSpeed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)

        if (!chosen.uri.toString().contains("cryptomator_", ignoreCase = true)) {
            runCatching {
                playlistStore.startOrReplaceQueue(
                    playlistId = playlistId,
                    name = queueName,
                    sourceFolderId = chosen.bucketId,
                    orderedTrackUris = videos.map { it.uri.toString() },
                    shuffle = false,
                    initialTrackUri = chosen.uri.toString()
                )
            }
        }
        val hybrid = ensurePlayer()
        hybrid.setAudioOnlyMode(true)
        if (_state.value.skipSilenceEnabled) {
            hybrid.setSkipSilenceEnabled(false)
            _state.update { it.copy(skipSilenceEnabled = false) }
        }
        startOutputRouteMonitoring()
        crossfadeTriggeredForUri = null
        _state.update {
            it.copy(
                playlistId = playlistId,
                bucketId = chosen.bucketId,
                folderName = queueName.ifBlank { chosen.bucketName },
                launchMode = FolderLaunchMode.STANDARD,
                isAudiobookMode = false,
                isVideoAudioHandoff = true,
                isLiveRadio = false,
                isLiveRadioStoppedForDataSave = false,
                activeRadioStationId = null,
                activeRadioStationName = null,
                activeRadioStreamTitle = null,
                activeRadioArtworkUrl = null,
                activeRadioBitrateKbps = null,
                orderedTracks = videos,
                tracks = videos,
                currentIndex = safeIdx,
                currentTrack = chosen,
                positionMs = resumeMs,
                durationMs = chosen.durationMs.coerceAtLeast(it.durationMs),
                playbackSpeed = safeSpeed,
                smartRewindNotice = null,
                errorMessage = null
            )
        }
        hybrid.load(
            uri = chosen.uri,
            extensionHint = chosen.extension,
            startPositionMs = resumeMs,
            autoPlay = true
        )
        hybrid.setPlaybackSpeed(safeSpeed)
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
        if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) {
            BackgroundAudioPlaybackService.ensureRunning(appContext)
        }
        scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = false) }
    }
}

/**
 * Hands an active background video-audio stream back to `MediaViewerScreen` when the user opens
 * the video while parked, returning the exact live millisecond position and speed.
 */
fun FolderAudioSessionController.takeOverVideoForViewer(videoUri: Uri): Pair<Long, Float>? {
    val cur = _state.value
    val active = cur.currentTrack ?: return null
    if (active.uri != videoUri && active.uri.toString() != videoUri.toString()) return null
    val livePosMs = (player?.currentPositionMs() ?: cur.positionMs).coerceAtLeast(0L)
    val speed = cur.playbackSpeed
    val durMs = cur.durationMs.takeIf { it > 0L } ?: active.durationMs
    scope.launch(Dispatchers.IO) {
        VideoAudioProgressSync.recordProgress(
            progressStore = progressStore,
            mediaUri = active.uri.toString(),
            bucketId = cur.bucketId ?: active.bucketId,
            title = active.displayName,
            positionMs = livePosMs,
            durationMs = durMs,
            playbackSpeed = speed,
            isAudiobookMode = false,
            markPausedNow = true
        )
    }
    stopSession()
    return livePosMs to speed
}

fun FolderAudioSessionController.currentLivePositionMs(): Long {
    return (player?.currentPositionMs() ?: _state.value.positionMs).coerceAtLeast(0L)
}

fun FolderAudioSessionController.setShuffleModeEnabledFromAuto(enabled: Boolean) {
    val cur = _state.value
    if (cur.shuffleEnabled != enabled) {
        toggleShuffle()
    }
}

fun FolderAudioSessionController.setRepeatModeFromAuto(repeatMode: String) {
    _state.update { it.copy(repeatMode = repeatMode) }
    scope.launch(Dispatchers.IO) {
        persistCurrentStateSnapshot(markPausedNow = !_state.value.isPlaying)
    }
}

fun FolderAudioSessionController.isCurrentTrackVideo(): Boolean =
    _state.value.currentTrack?.isVideo == true

fun FolderAudioSessionController.syncLiveLevelerToPlayer(
    config: com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig,
    hardwareDpActive: Boolean
) {
    player?.setLiveLevelerConfig(config, hardwareDpActive = hardwareDpActive)
}
