package com.danielsapps.suite1337.core.player

import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.music.library.MusicLedgerEvent
import com.danielsapps.suite1337.core.radio.ParsedIcyTrack
import com.danielsapps.suite1337.core.radio.RadioPlaylistCodec
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

internal fun FolderAudioSessionController.playRadioStationExt(
    station: RadioStationEntity,
    explicitPlayableUrl: String? = null
) {
    scope.launch {
        val resolvedUrl = if (!explicitPlayableUrl.isNullOrBlank()) {
            explicitPlayableUrl.trim()
        } else {
            val repo = internetRadioRepositoryProvider?.invoke()
            if (repo != null) {
                runCatching { repo.resolveForPlayback(station).playableUrl }
                    .getOrDefault(station.effectiveStreamUrl)
            } else {
                station.effectiveStreamUrl
            }
        }
        if (resolvedUrl.isBlank()) {
            _state.update { it.copy(errorMessage = appContext.getString(R.string.radio_error_empty_url)) }
            return@launch
        }
        val uri = Uri.parse(resolvedUrl)
        val ext = when {
            station.isHls || RadioPlaylistCodec.looksLikeHlsUrl(resolvedUrl) -> "m3u8"
            station.codec.equals("AAC", true) || station.codec.equals("AAC+", true) -> "aac"
            station.codec.equals("OGG", true) || station.codec.equals("VORBIS", true) -> "ogg"
            station.codec.equals("OPUS", true) -> "opus"
            station.codec.equals("FLAC", true) -> "flac"
            else -> "mp3"
        }
        val radioItem = GalleryMediaItem(
            id = "radio:${station.stationId}",
            mediaStoreId = null,
            uri = uri,
            displayName = station.name.ifBlank { resolvedUrl },
            mimeType = if (ext == "m3u8") "application/x-mpegURL" else "audio/*",
            extension = ext,
            sizeBytes = 0L,
            width = 0,
            height = 0,
            durationMs = 0L,
            dateModifiedSec = System.currentTimeMillis() / 1000L,
            dateTakenMs = System.currentTimeMillis(),
            bucketId = "radio:${station.stationId}",
            bucketName = station.name.ifBlank { appContext.getString(R.string.drawer_item_internet_radio) },
            relativePath = "",
            isVideo = false,
            mediaFamily = MediaFamily.AUDIO
        )
        applyBoundEqPresetIfPresent(station.eqPresetId)
        val hybrid = ensurePlayer()
        if (_state.value.skipSilenceEnabled) {
            hybrid.setSkipSilenceEnabled(false)
            _state.update { it.copy(skipSilenceEnabled = false) }
        }
        startOutputRouteMonitoring()
        crossfadeTriggeredForUri = null
        playLedgerTracker.reset()

        _state.update {
            it.copy(
                playlistId = "radio:${station.stationId}",
                bucketId = "radio:${station.stationId}",
                folderName = station.name,
                launchMode = FolderLaunchMode.STANDARD,
                isAudiobookMode = false,
                isVideoAudioHandoff = false,
                isLiveRadio = true,
                activeRadioStationId = station.stationId,
                activeRadioStationName = station.name,
                activeRadioStreamTitle = station.lastIcyTitle.takeIf { t -> t.isNotBlank() },
                activeRadioArtworkUrl = station.faviconUrl.takeIf { u -> u.isNotBlank() },
                activeRadioBitrateKbps = station.bitrateKbps.takeIf { b -> b > 0 },
                isLiveRadioStoppedForDataSave = false,
                orderedTracks = listOf(radioItem),
                tracks = listOf(radioItem),
                currentIndex = 0,
                currentTrack = radioItem,
                positionMs = 0L,
                durationMs = 0L,
                playbackSpeed = 1.0f,
                chapters = emptyList(),
                currentChapter = null,
                bookmarks = emptyList(),
                smartRewindNotice = null,
                errorMessage = null
            )
        }

        hybrid.load(
            uri = uri,
            extensionHint = ext,
            startPositionMs = 0L,
            autoPlay = true,
            radioStreamMode = true
        )
        hybrid.setPlaybackSpeed(1.0f)
        scope.launch(Dispatchers.IO) {
            runCatching {
                playlistStore.startOrReplaceQueue(
                    playlistId = "radio:${station.stationId}",
                    name = station.name,
                    sourceFolderId = "radio:${station.stationId}",
                    orderedTrackUris = listOf("radio:${station.stationId}"),
                    shuffle = false,
                    initialTrackUri = "radio:${station.stationId}"
                )
            }
        }
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
        if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) {
            BackgroundAudioPlaybackService.ensureRunning(appContext)
        }
    }
}

internal fun FolderAudioSessionController.handoffVideoAsBackgroundAudioExt(
    item: GalleryMediaItem,
    resumePositionMs: Long,
    playbackSpeed: Float,
    sourceLabel: String?
) {
    if (RemoteStreamUri.isRemoteUriString(item.uri.toString())) {
        ensureRemoteStreamRegistryReady?.invoke()
    }
    val effectiveLabel = sourceLabel?.takeIf { it.isNotBlank() } ?: item.bucketName
    val safeSpeed = playbackSpeed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
    val safePos = resumePositionMs.coerceAtLeast(0L)
    scope.launch {
        val hybrid = ensurePlayer()
        hybrid.setAudioOnlyMode(true)
        if (_state.value.skipSilenceEnabled) {
            hybrid.setSkipSilenceEnabled(false)
            _state.update { it.copy(skipSilenceEnabled = false) }
        }
        startOutputRouteMonitoring()
        crossfadeTriggeredForUri = null
        val pseudoId = "video_bg:${item.uri}"
        if (!item.uri.toString().contains("cryptomator_", ignoreCase = true)) {
            runCatching {
                playlistStore.startOrReplaceQueue(
                    playlistId = pseudoId,
                    name = effectiveLabel,
                    sourceFolderId = item.bucketId,
                    orderedTrackUris = listOf(item.uri.toString()),
                    shuffle = false,
                    initialTrackUri = item.uri.toString()
                )
            }
        }
        _state.update {
            it.copy(
                playlistId = pseudoId,
                bucketId = item.bucketId,
                folderName = effectiveLabel,
                launchMode = FolderLaunchMode.STANDARD,
                isAudiobookMode = false,
                isVideoAudioHandoff = true,
                isLiveRadio = false,
                isLiveRadioStoppedForDataSave = false,
                orderedTracks = listOf(item),
                tracks = listOf(item),
                currentIndex = 0,
                currentTrack = item,
                positionMs = safePos,
                durationMs = item.durationMs.coerceAtLeast(it.durationMs),
                playbackSpeed = safeSpeed,
                smartRewindNotice = null,
                errorMessage = null
            )
        }
        hybrid.load(
            uri = item.uri,
            extensionHint = item.extension,
            startPositionMs = safePos,
            autoPlay = true
        )
        hybrid.setPlaybackSpeed(safeSpeed)
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
        if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) {
            BackgroundAudioPlaybackService.ensureRunning(appContext)
        }
    }
}

internal fun FolderAudioSessionController.playLiveDvrChaseStreamExt(
    stagingFile: File,
    stationName: String
) {
    if (!stagingFile.exists()) return
    val ext = stagingFile.extension.lowercase().ifBlank { "mp3" }
    val spec = MediaFormatRegistry.fromExtension(ext)
    val uri = Uri.fromFile(stagingFile)
    val item = GalleryMediaItem(
        id = "dvr_chase:${stagingFile.absolutePath}",
        mediaStoreId = null,
        uri = uri,
        displayName = appContext.getString(R.string.radio_dvr_chase_play_title, stationName),
        mimeType = spec?.canonicalMime ?: "audio/*",
        extension = ext,
        sizeBytes = stagingFile.length(),
        width = 0,
        height = 0,
        durationMs = 0L,
        dateModifiedSec = stagingFile.lastModified() / 1000L,
        dateTakenMs = System.currentTimeMillis(),
        bucketId = "radio_dvr_chase",
        bucketName = stationName,
        relativePath = "",
        isVideo = false,
        mediaFamily = spec?.family ?: MediaFamily.AUDIO
    )
    playTrack(
        track = item,
        explicitStartPositionMs = 0L,
        applySavedResume = false,
        folderTracks = listOf(item),
        folderNameOverride = stationName
    )
}

internal fun FolderAudioSessionController.handleLiveRadioMetadataExt(parsed: ParsedIcyTrack) {
    val cur = _state.value
    if (!cur.isLiveRadio) return
    val stationId = cur.activeRadioStationId ?: return
    val stationName = cur.activeRadioStationName.orEmpty().ifBlank { cur.folderName }
    _state.update {
        it.copy(
            activeRadioStreamTitle = parsed.displayLabel,
            currentTrack = it.currentTrack?.copy(displayName = parsed.displayLabel)
        )
    }
    SuiteMusicWidgetUpdater.requestUpdate(appContext)
    val repo = internetRadioRepositoryProvider?.invoke() ?: return
    scope.launch(Dispatchers.IO) {
        runCatching {
            repo.logTrackChange(
                stationId = stationId,
                stationName = stationName,
                parsed = parsed,
                artworkUrl = cur.activeRadioArtworkUrl.orEmpty()
            )
        }
    }
}

internal fun FolderAudioSessionController.applyBoundEqPresetIfPresent(eqPresetId: String?) {
    val raw = eqPresetId?.trim().orEmpty()
    if (raw.isEmpty()) return
    val userPreset = audioEffectsController.state.value.userPresets.firstOrNull { it.id == raw }
    if (userPreset != null) {
        audioEffectsController.applyUserPreset(userPreset)
        return
    }
    val builtIn = GraphicEqPreset.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    if (builtIn != null) {
        audioEffectsController.applyEqPreset(builtIn)
    }
}

internal fun FolderAudioSessionController.pauseLiveRadioWithPolicyExt(): Boolean {
    val cur = _state.value
    if (!cur.isLiveRadio) return false
    val behavior = settingsPreferences?.settingsState?.value?.radioHeadsetPauseBehavior
        ?: RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA
    if (behavior == RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA) {
        player?.stopLiveStreamForDataSavingPause()
        _state.update { it.copy(isPlaying = false, isBuffering = false, isLiveRadioStoppedForDataSave = true) }
    } else {
        player?.pauseWithSmoothFade(audioEffectsController.state.value.smoothPauseResumeFade)
        _state.update { it.copy(isPlaying = false, isLiveRadioStoppedForDataSave = false) }
    }
    audioEffectsController.setPlaybackActive(false)
    SuiteMusicWidgetUpdater.requestUpdate(appContext)
    return true
}

internal fun FolderAudioSessionController.resumeStoppedLiveRadioIfNeededExt(): Boolean {
    val cur = _state.value
    if (!cur.isLiveRadio || !cur.isLiveRadioStoppedForDataSave) return false
    val resumed = player?.resumeStoppedLiveStream() == true
    if (resumed) {
        _state.update { it.copy(isLiveRadioStoppedForDataSave = false, isBuffering = true) }
        if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) {
            BackgroundAudioPlaybackService.ensureRunning(appContext)
        }
    }
    return resumed
}

internal fun FolderAudioSessionController.playCustomQueueExt(
    playlistId: String,
    queueName: String,
    tracks: List<GalleryMediaItem>,
    startIndex: Int,
    shuffle: Boolean
) {
    if (tracks.isEmpty()) return
    tracks.forEach { trackCatalogByUri[it.uri.toString()] = it }
    scope.launch {
        val safeStartIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val initialTrack = tracks[safeStartIdx]
        val record = playlistStore.startOrReplaceQueue(
            playlistId = playlistId,
            name = queueName,
            sourceFolderId = null,
            orderedTrackUris = tracks.map { it.uri.toString() },
            shuffle = shuffle,
            initialTrackUri = initialTrack.uri.toString()
        )
        val byUri = tracks.associateBy { it.uri.toString() }
        val activeQueue = record.activeTrackUris.mapNotNull { byUri[it] }.ifEmpty { tracks }
        val activeIndex = record.currentTrackIndex.coerceIn(0, activeQueue.lastIndex)
        val trackToPlay = activeQueue[activeIndex]

        _state.update {
            it.copy(
                playlistId = record.playlistId,
                bucketId = playlistId,
                folderName = queueName,
                launchMode = FolderLaunchMode.MUSIC_PLAYLIST,
                isAudiobookMode = false,
                isLiveRadio = false,
                isLiveRadioStoppedForDataSave = false,
                orderedTracks = tracks,
                tracks = activeQueue,
                currentIndex = activeIndex,
                currentTrack = trackToPlay,
                shuffleEnabled = record.isShuffled,
                repeatMode = record.repeatMode
            )
        }
        playTrack(
            track = trackToPlay,
            explicitStartPositionMs = 0L,
            applySavedResume = false,
            folderTracks = activeQueue,
            folderNameOverride = queueName
        )
    }
}

internal fun FolderAudioSessionController.playNextExt(
    tracksToInsert: List<GalleryMediaItem>,
    fallbackQueueName: String
) {
    if (tracksToInsert.isEmpty()) return
    tracksToInsert.forEach { trackCatalogByUri[it.uri.toString()] = it }
    val cur = _state.value
    val pid = cur.playlistId
    if (pid == null || cur.currentTrack == null || cur.isLiveRadio) {
        playCustomQueue(
            playlistId = "queue:ad_hoc",
            queueName = fallbackQueueName.ifBlank { tracksToInsert.first().bucketName },
            tracks = tracksToInsert,
            startIndex = 0,
            shuffle = false
        )
        return
    }
    scope.launch {
        val updated = playlistStore.insertPlayNext(pid, tracksToInsert.map { it.uri.toString() })
        if (updated != null) {
            applyUpdatedPlaylistRecord(updated)
        }
    }
}

internal fun FolderAudioSessionController.addToQueueExt(
    tracksToAppend: List<GalleryMediaItem>,
    fallbackQueueName: String
) {
    if (tracksToAppend.isEmpty()) return
    tracksToAppend.forEach { trackCatalogByUri[it.uri.toString()] = it }
    val cur = _state.value
    val pid = cur.playlistId
    if (pid == null || cur.currentTrack == null || cur.isLiveRadio) {
        playCustomQueue(
            playlistId = "queue:ad_hoc",
            queueName = fallbackQueueName.ifBlank { tracksToAppend.first().bucketName },
            tracks = tracksToAppend,
            startIndex = 0,
            shuffle = false
        )
        return
    }
    scope.launch {
        val updated = playlistStore.appendToQueue(pid, tracksToAppend.map { it.uri.toString() })
        if (updated != null) {
            applyUpdatedPlaylistRecord(updated)
        }
    }
}

internal fun FolderAudioSessionController.skipNextExt() {
    val cur = _state.value
    if (cur.tracks.isEmpty()) return
    if (cur.isLiveRadio) return
    cur.currentTrack?.let { ct ->
        val uri = ct.uri.toString()
        if (playLedgerTracker.onManualSkip(cur.positionMs)) {
            onPlayLedgerEvent?.invoke(
                MusicLedgerEvent.Skipped(
                    trackUri = uri,
                    timestampMs = System.currentTimeMillis(),
                    title = ct.displayName,
                    artist = ct.bucketName,
                    durationMs = cur.durationMs,
                    extension = ct.extension,
                    isAudiobookOrPodcast = cur.isAudiobookMode ||
                        com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec.isAudiobookshelfAudioUri(uri) ||
                        ct.bucketId.startsWith("podcast:"),
                    isHidden = uri.startsWith("hidden:") || ct.isHiddenFile
                )
            )
        }
    }
    val nextIndex = if (cur.currentIndex + 1 < cur.tracks.size) {
        cur.currentIndex + 1
    } else if (cur.repeatMode == PlaylistEntity.REPEAT_ALL) {
        0
    } else {
        return
    }
    playTrackAt(nextIndex, startPositionMs = 0L)
}

internal fun FolderAudioSessionController.skipPreviousExt() {
    val cur = _state.value
    if (cur.tracks.isEmpty() || cur.isLiveRadio) return
    if (cur.positionMs > 4_000L) {
        seekTo(0L)
        return
    }
    cur.currentTrack?.uri?.toString()?.let { uri ->
        if (playLedgerTracker.onManualSkip(cur.positionMs)) {
            onPlayLedgerEvent?.invoke(MusicLedgerEvent.Skipped(uri))
        }
    }
    val prevIndex = if (cur.currentIndex > 0) cur.currentIndex - 1 else cur.tracks.lastIndex
    playTrackAt(prevIndex, startPositionMs = 0L)
}

internal fun FolderAudioSessionController.toggleShuffleExt() {
    val cur = _state.value
    val playlistId = cur.playlistId ?: return
    val currentUri = cur.currentTrack?.uri?.toString()
    scope.launch {
        val updated = if (!cur.shuffleEnabled) {
            playlistStore.enableShuffle(playlistId, currentUri)
        } else {
            playlistStore.disableShuffle(playlistId, currentUri)
        } ?: return@launch
        applyUpdatedPlaylistRecord(updated)
    }
}

internal fun FolderAudioSessionController.reshuffleExt() {
    val cur = _state.value
    val playlistId = cur.playlistId ?: return
    val currentUri = cur.currentTrack?.uri?.toString()
    scope.launch {
        val updated = playlistStore.reshuffle(playlistId, currentUri) ?: return@launch
        applyUpdatedPlaylistRecord(updated)
    }
}

internal fun FolderAudioSessionController.moveQueueItemExt(fromIndex: Int, toIndex: Int) {
    val cur = _state.value
    val playlistId = cur.playlistId ?: return
    scope.launch {
        val updated = playlistStore.reorderTrack(playlistId, fromIndex, toIndex) ?: return@launch
        applyUpdatedPlaylistRecord(updated)
    }
}

internal fun FolderAudioSessionController.saveCurrentQueueAsNamedPlaylistExt(name: String) {
    val cur = _state.value
    if (cur.tracks.isEmpty()) return
    scope.launch {
        playlistStore.createNamedPlaylist(
            name = name.trim().ifBlank { appContext.getString(R.string.player_default_playlist_name) },
            orderedTrackUris = cur.tracks.map { it.uri.toString() },
            sourceFolderId = cur.bucketId,
            markActive = false
        )
    }
}

internal fun FolderAudioSessionController.cycleRepeatModeExt() {
    val next = when (_state.value.repeatMode) {
        PlaylistEntity.REPEAT_ALL -> PlaylistEntity.REPEAT_ONE
        PlaylistEntity.REPEAT_ONE -> PlaylistEntity.REPEAT_OFF
        else -> PlaylistEntity.REPEAT_ALL
    }
    _state.update { it.copy(repeatMode = next) }
    scope.launch(Dispatchers.IO) {
        persistCurrentStateSnapshot(markPausedNow = !_state.value.isPlaying)
    }
}

internal fun FolderAudioSessionController.addBookmarkExt(customLabel: String) {
    val cur = _state.value
    val track = cur.currentTrack ?: return
    val pos = cur.positionMs
    val chapterTitle = cur.currentChapter?.title
    scope.launch(Dispatchers.IO) {
        progressStore.addBookmark(
            mediaUri = track.uri.toString(),
            positionMs = pos,
            label = customLabel.trim().ifBlank {
                appContext.getString(
                    R.string.player_bookmark_default_label,
                    PlaybackProgressStore.formatBookmarkTime(pos)
                )
            },
            chapterTitle = chapterTitle
        )
    }
}

internal fun FolderAudioSessionController.deleteBookmarkExt(bookmarkId: Long) {
    scope.launch(Dispatchers.IO) {
        progressStore.deleteBookmark(bookmarkId)
    }
}

internal fun FolderAudioSessionController.setSleepTimerMinutesExt(minutes: Int?) {
    val preset = when {
        minutes == null || minutes <= 0 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.OFF
        minutes <= 5 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_5
        minutes <= 15 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_15
        minutes <= 30 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_30
        minutes <= 45 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_45
        minutes <= 60 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_60
        minutes <= 90 -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_90
        else -> com.danielsapps.suite1337.core.audiobook.SleepTimerPreset.MIN_120
    }
    setSleepTimerPresetExt(preset)
}
