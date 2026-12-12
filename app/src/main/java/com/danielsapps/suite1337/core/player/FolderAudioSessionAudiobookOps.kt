package com.danielsapps.suite1337.core.player

import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.AudiobookHardwareSensorBridge
import com.danielsapps.suite1337.core.audiobook.AudiobookShelfStatus
import com.danielsapps.suite1337.core.audiobook.FaceDownAction
import com.danielsapps.suite1337.core.audiobook.SeekHistoryEntry
import com.danielsapps.suite1337.core.audiobook.SeekHistoryReason
import com.danielsapps.suite1337.core.audiobook.ShakeSensitivity
import com.danielsapps.suite1337.core.audiobook.SleepTimerMath
import com.danielsapps.suite1337.core.audiobook.SleepTimerPreset
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Smart AudioBook Player parity operations extracted from [FolderAudioSessionController]:
 * - Multi-file virtual book timeline construction & cross-file seeking
 * - `New` / `Started` / `Finished` status overrides & Room sync
 * - Per-book Character Glossary CRUD & Whisper vocabulary primer hook
 * - Multi-step Seek-History Undo stack
 * - Upgraded Sleep Timer (End-of-Chapter/File, 60s fade-out, chime cue, Shake-to-Extend)
 * - Face-Down Auto-Pause & 15s pickup auto-resume sensor lifecycle
 */
internal fun FolderAudioSessionController.buildAndBindTimelineExt(
    bucketId: String,
    folderName: String,
    tracks: List<GalleryMediaItem>,
    currentTrackIndex: Int,
    currentPosMs: Long
) {
    if (tracks.isEmpty()) return
    val isAudiobook = _state.value.isAudiobookMode ||
        tracks.any {
            it.extension.equals("m4b", true) ||
                it.extension.equals("mka", true) ||
                it.durationMs > PlaybackProgressStore.AUDIOBOOK_DURATION_THRESHOLD_MS ||
                AudiobookshelfUriCodec.isAudiobookshelfAudioUri(it.uri.toString())
        }
    if (!isAudiobook) {
        _state.update {
            it.copy(
                activeBookTimeline = null,
                globalBookPositionMs = currentPosMs,
                globalBookDurationMs = it.durationMs,
                activeCharacterNotes = emptyList()
            )
        }
        return
    }
    val bookKey = AudiobookBookTimeline.bookKeyForFolder(bucketId, tracks)
    val sortNaturally = !bucketId.startsWith("abs:")
    scope.launch(Dispatchers.IO) {
        val dao = audiobookDaoProvider?.invoke()
        val existing = dao?.getTimeline(bookKey)
        val timeline = AudiobookBookTimeline.buildFromTracks(
            bookKey = bookKey,
            displayTitle = if (tracks.size == 1) tracks.first().displayName.substringBeforeLast('.') else folderName.ifBlank { tracks.firstOrNull()?.bucketName.orEmpty() },
            bucketId = bucketId,
            rawTracks = tracks.map { item ->
                com.danielsapps.suite1337.core.audiobook.AudiobookTimelineTrack(
                    uri = item.uri.toString(),
                    title = item.displayName,
                    durationMs = item.durationMs.coerceAtLeast(0L),
                    extension = item.extension
                )
            },
            authorOrFolder = folderName,
            coverUri = tracks.firstOrNull()?.uri?.toString(),
            statusOverride = existing?.statusOverride,
            sortNaturally = sortNaturally
        )
        val activeUriStr = _state.value.currentTrack?.uri?.toString()
        val matchedTrackIdx = activeUriStr?.let { uriStr ->
            timeline.tracks.indexOfFirst { it.uri == uriStr }.takeIf { it >= 0 }
        } ?: currentTrackIndex.coerceIn(0, (timeline.tracks.size - 1).coerceAtLeast(0))
        val globalPos = timeline.trackToGlobalOffset(matchedTrackIdx, currentPosMs)
        dao?.upsertTimeline(timeline.toEntity(matchedTrackIdx, globalPos))
        val status = timeline.shelfStatus(globalPos)
        _state.update {
            it.copy(
                activeBookTimeline = timeline,
                globalBookPositionMs = globalPos,
                globalBookDurationMs = timeline.totalDurationMs,
                bookShelfStatus = status
            )
        }
        observeCharacterNotesExt(bookKey)
    }
}

internal fun FolderAudioSessionController.observeCharacterNotesExt(bookKey: String) {
    characterNotesJob?.cancel()
    val dao = audiobookDaoProvider?.invoke() ?: return
    characterNotesJob = scope.launch {
        dao.observeNotesForBook(bookKey).collect { notes ->
            _state.update { it.copy(activeCharacterNotes = notes) }
        }
    }
}

internal fun FolderAudioSessionController.recordSeekHistoryExt(
    fromTrackIndex: Int,
    fromPositionMs: Long,
    toTrackIndex: Int,
    toPositionMs: Long,
    reason: SeekHistoryReason,
    label: String = ""
) {
    val timeline = _state.value.activeBookTimeline
    val fromGlobal = timeline?.trackToGlobalOffset(fromTrackIndex, fromPositionMs) ?: fromPositionMs
    val toGlobal = timeline?.trackToGlobalOffset(toTrackIndex, toPositionMs) ?: toPositionMs
    val recorded = seekHistoryStack.recordJump(
        fromTrackIndex = fromTrackIndex,
        fromPositionMs = fromPositionMs,
        fromGlobalMs = fromGlobal,
        toTrackIndex = toTrackIndex,
        toPositionMs = toPositionMs,
        toGlobalMs = toGlobal,
        reason = reason,
        label = label
    )
    if (recorded != null) {
        _state.update {
            it.copy(
                seekHistory = seekHistoryStack.snapshot(),
                canUndoSeek = seekHistoryStack.canUndo()
            )
        }
    }
}

internal fun FolderAudioSessionController.seekGlobalBookExt(
    targetGlobalMs: Long,
    reason: SeekHistoryReason = SeekHistoryReason.MANUAL_SEEK,
    label: String = ""
) {
    val cur = _state.value
    val timeline = cur.activeBookTimeline
    if (timeline == null || timeline.tracks.isEmpty()) {
        seekTo(targetGlobalMs, reason, label)
        return
    }
    val (targetIdx, localOffsetMs) = timeline.globalToTrackOffset(targetGlobalMs)
    val clampedGlobal = timeline.trackToGlobalOffset(targetIdx, localOffsetMs)
    recordSeekHistoryExt(
        fromTrackIndex = cur.currentIndex,
        fromPositionMs = cur.positionMs,
        toTrackIndex = targetIdx,
        toPositionMs = localOffsetMs,
        reason = reason,
        label = label.ifBlank { timeline.tracks.getOrNull(targetIdx)?.title.orEmpty() }
    )
    if (targetIdx == cur.currentIndex) {
        seekToInternalWithoutHistory(localOffsetMs)
    } else {
        val targetTrack = cur.orderedTracks.getOrNull(targetIdx)
            ?: cur.tracks.getOrNull(targetIdx)
            ?: timeline.tracks.getOrNull(targetIdx)?.let { tt ->
                cur.tracks.firstOrNull { it.uri.toString() == tt.uri }
            }
        if (targetTrack != null) {
            playTrack(
                track = targetTrack,
                explicitStartPositionMs = localOffsetMs,
                applySavedResume = false,
                folderTracks = cur.orderedTracks.ifEmpty { cur.tracks },
                folderNameOverride = cur.folderName
            )
        }
    }
    val updatedStatus = timeline.shelfStatus(clampedGlobal)
    _state.update {
        it.copy(
            globalBookPositionMs = clampedGlobal,
            globalBookDurationMs = timeline.totalDurationMs,
            bookShelfStatus = updatedStatus
        )
    }
    cur.currentTrack?.uri?.toString()?.let { uriStr ->
        val parsedAbs = AudiobookshelfUriCodec.parseAudioUri(uriStr)
        val syncMgr = audiobookshelfSyncProvider?.invoke()
        if (parsedAbs != null && syncMgr != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    syncMgr.recordProgressUpdate(
                        itemId = parsedAbs.itemId,
                        title = cur.folderName.ifBlank { cur.currentTrack.displayName },
                        positionMs = clampedGlobal,
                        durationMs = timeline.totalDurationMs,
                        playbackSpeed = cur.playbackSpeed,
                        isFinished = updatedStatus == AudiobookShelfStatus.FINISHED,
                        markPausedNow = !cur.isPlaying
                    )
                }
            }
        }
    }
}

internal fun FolderAudioSessionController.undoLastSeekExt() {
    val entry = seekHistoryStack.popUndo() ?: return
    _state.update {
        it.copy(
            seekHistory = seekHistoryStack.snapshot(),
            canUndoSeek = seekHistoryStack.canUndo()
        )
    }
    applySeekHistoryTargetExt(entry.fromTrackIndex, entry.fromPositionMs)
}

internal fun FolderAudioSessionController.jumpToSeekHistoryExt(entry: SeekHistoryEntry) {
    applySeekHistoryTargetExt(entry.fromTrackIndex, entry.fromPositionMs)
}

private fun FolderAudioSessionController.applySeekHistoryTargetExt(trackIdx: Int, positionMs: Long) {
    val cur = _state.value
    if (trackIdx == cur.currentIndex) {
        seekToInternalWithoutHistory(positionMs)
        return
    }
    val targetTrack = cur.tracks.getOrNull(trackIdx) ?: cur.orderedTracks.getOrNull(trackIdx) ?: return
    playTrack(
        track = targetTrack,
        explicitStartPositionMs = positionMs,
        applySavedResume = false,
        folderTracks = cur.tracks,
        folderNameOverride = cur.folderName
    )
}

internal fun FolderAudioSessionController.markCurrentBookStatusExt(status: AudiobookShelfStatus?) {
    val cur = _state.value
    val timeline = cur.activeBookTimeline ?: return
    val targetGlobal = when (status) {
        AudiobookShelfStatus.FINISHED -> timeline.totalDurationMs.coerceAtLeast(cur.globalBookPositionMs)
        AudiobookShelfStatus.NEW -> 0L
        else -> cur.globalBookPositionMs
    }
    val (idx, localMs) = timeline.globalToTrackOffset(targetGlobal)
    val updatedTimeline = timeline.copy(statusOverride = status?.name)
    _state.update {
        it.copy(
            activeBookTimeline = updatedTimeline,
            globalBookPositionMs = targetGlobal,
            bookShelfStatus = updatedTimeline.shelfStatus(targetGlobal)
        )
    }
    scope.launch(Dispatchers.IO) {
        audiobookDaoProvider?.invoke()?.updateTimelineProgressAndStatus(
            bookKey = timeline.bookKey,
            statusOverride = status?.name,
            globalPositionMs = targetGlobal,
            trackIndex = idx
        )
        if (status == AudiobookShelfStatus.NEW) {
            cur.currentTrack?.let { tr ->
                progressStore.saveProgress(
                    mediaUri = tr.uri.toString(),
                    bucketId = cur.bucketId ?: tr.bucketId,
                    title = tr.displayName,
                    positionMs = 0L,
                    durationMs = cur.durationMs,
                    playbackSpeed = cur.playbackSpeed,
                    isAudiobookMode = true,
                    markPausedNow = true
                )
            }
        }
    }
    if (status == AudiobookShelfStatus.NEW && cur.currentIndex == idx) {
        seekToInternalWithoutHistory(localMs)
    }
}

internal fun FolderAudioSessionController.saveCharacterNoteExt(
    characterName: String,
    roleOrNotes: String,
    firstTimestampMs: Long,
    existingId: Long = 0L
) {
    val cleanName = characterName.trim()
    if (cleanName.isEmpty()) return
    val bookKey = _state.value.activeBookTimeline?.bookKey
        ?: _state.value.currentTrack?.uri?.toString()?.let { "single:$it" }
        ?: return
    val now = System.currentTimeMillis()
    scope.launch(Dispatchers.IO) {
        audiobookDaoProvider?.invoke()?.upsertCharacterNote(
            AudiobookCharacterNoteEntity(
                id = existingId,
                bookKey = bookKey,
                characterName = cleanName,
                roleOrNotes = roleOrNotes.trim(),
                firstTimestampMs = firstTimestampMs.coerceAtLeast(0L),
                createdAtMs = now,
                updatedAtMs = now
            )
        )
    }
}

internal fun FolderAudioSessionController.deleteCharacterNoteExt(noteId: Long) {
    scope.launch(Dispatchers.IO) {
        audiobookDaoProvider?.invoke()?.deleteCharacterNoteById(noteId)
    }
}

internal suspend fun FolderAudioSessionController.syncTimelineProgressInRoomExt(
    stateSnapshot: FolderAudioSessionState,
    nowEpochMs: Long
) {
    val timeline = stateSnapshot.activeBookTimeline ?: return
    val activeUriStr = stateSnapshot.currentTrack?.uri?.toString()
    val matchedIdx = activeUriStr?.let { uriStr ->
        timeline.tracks.indexOfFirst { it.uri == uriStr }.takeIf { it >= 0 }
    } ?: stateSnapshot.currentIndex.coerceIn(0, (timeline.tracks.size - 1).coerceAtLeast(0))
    val globalPos = timeline.trackToGlobalOffset(matchedIdx, stateSnapshot.positionMs)
    val dao = audiobookDaoProvider?.invoke()
    runCatching {
        dao?.updateTimelineProgressAndStatus(
            bookKey = timeline.bookKey,
            statusOverride = timeline.statusOverride,
            globalPositionMs = globalPos,
            trackIndex = matchedIdx,
            updatedAtMs = nowEpochMs
        )
    }
    val parsedAbs = activeUriStr?.let { AudiobookshelfUriCodec.parseAudioUri(it) }
    val syncMgr = audiobookshelfSyncProvider?.invoke()
    if (parsedAbs != null && syncMgr != null) {
        val isFinished = timeline.shelfStatus(globalPos) == AudiobookShelfStatus.FINISHED
        scope.launch(Dispatchers.IO) {
            runCatching {
                syncMgr.recordProgressUpdate(
                    itemId = parsedAbs.itemId,
                    title = stateSnapshot.folderName.ifBlank { stateSnapshot.currentTrack.displayName },
                    positionMs = globalPos,
                    durationMs = timeline.totalDurationMs,
                    playbackSpeed = stateSnapshot.playbackSpeed,
                    isFinished = isFinished,
                    markPausedNow = !stateSnapshot.isPlaying
                )
            }
        }
    }
}

// ---- Upgraded Sleep Timer (End-of-Chapter, 60s Fade, Chime, Shake-to-Extend) ----

internal fun FolderAudioSessionController.setSleepTimerPresetExt(preset: SleepTimerPreset) {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    player?.setVolumeGain(1f)
    if (preset == SleepTimerPreset.OFF) {
        sensorBridge.setShakeListening(false)
        _state.update {
            it.copy(
                sleepTimerPreset = SleepTimerPreset.OFF,
                sleepTimerRemainingMs = null
            )
        }
        return
    }
    val initialRemaining = if (preset.isEndOfChapter) {
        val cur = _state.value
        SleepTimerMath.computeRemainingToEndOfChapterMs(
            currentPositionMs = cur.positionMs,
            currentChapterEndMs = cur.currentChapter?.endMs,
            currentTrackDurationMs = cur.durationMs
        )
    } else {
        (preset.minutes ?: 30) * 60_000L
    }
    _state.update {
        it.copy(
            sleepTimerPreset = preset,
            sleepTimerRemainingMs = initialRemaining.coerceAtLeast(1_000L)
        )
    }
    syncSleepShakeSensorExt()
    sleepTimerJob = scope.launch {
        var remaining = initialRemaining.coerceAtLeast(1_000L)
        var chimePlayed = false
        while (remaining > 0L && isActive) {
            delay(1_000L)
            val cur = _state.value
            val prevRemaining = remaining
            remaining = if (cur.sleepTimerPreset.isEndOfChapter) {
                SleepTimerMath.computeRemainingToEndOfChapterMs(
                    currentPositionMs = cur.positionMs,
                    currentChapterEndMs = cur.currentChapter?.endMs,
                    currentTrackDurationMs = cur.durationMs
                )
            } else {
                (remaining - 1_000L).coerceAtLeast(0L)
            }
            if (cur.sleepTimerFadeEnabled) {
                player?.setVolumeGain(SleepTimerMath.computeFadeGain(remaining))
            } else {
                player?.setVolumeGain(1f)
            }
            if (cur.sleepTimerChimeEnabled && !chimePlayed &&
                SleepTimerMath.shouldTriggerChime(prevRemaining, remaining)
            ) {
                chimePlayed = true
                scope.launch(Dispatchers.IO) { AudiobookHardwareSensorBridge.playGentleChimeCue() }
            }
            _state.update { it.copy(sleepTimerRemainingMs = remaining.takeIf { r -> r > 0L }) }
        }
        if (isActive) {
            sensorBridge.setShakeListening(false)
            player?.setVolumeGain(1f)
            pause()
            _state.update {
                it.copy(
                    sleepTimerPreset = SleepTimerPreset.OFF,
                    sleepTimerRemainingMs = null
                )
            }
        }
    }
}

internal fun FolderAudioSessionController.handleShakeExtendExt() {
    val cur = _state.value
    if (!cur.sleepTimerPreset.isActive || !cur.shakeToExtendEnabled) return
    setSleepTimerPresetExt(cur.sleepTimerPreset)
    _state.update { it.copy(smartRewindNotice = UiText.StringResource(R.string.audiobook_sleep_shake_extended)) }
}

internal fun FolderAudioSessionController.handleFaceDownActionExt(action: FaceDownAction) {
    when (action) {
        FaceDownAction.PAUSE -> {
            if (_state.value.isPlaying) {
                pause()
                _state.update {
                    it.copy(smartRewindNotice = UiText.StringResource(R.string.audiobook_facedown_paused_toast))
                }
            }
        }
        FaceDownAction.AUTO_RESUME -> {
            if (!_state.value.isPlaying && _state.value.currentTrack != null) {
                play()
            }
        }
        FaceDownAction.NONE -> Unit
    }
}

internal fun FolderAudioSessionController.syncSleepShakeSensorExt() {
    val cur = _state.value
    val active = (isAppInForeground || cur.isPlaying) && cur.sleepTimerPreset.isActive && cur.shakeToExtendEnabled
    sensorBridge.updateShakeSensitivity(ShakeSensitivity.fromStored(settingsPreferences?.settingsState?.value?.audiobookShakeSensitivity))
    sensorBridge.setShakeListening(active)
}

internal fun FolderAudioSessionController.syncFaceDownSensorExt() {
    val cur = _state.value
    val shouldListen = cur.faceDownAutoPauseEnabled &&
        cur.isAudiobookMode &&
        cur.currentTrack != null &&
        (cur.isPlaying || cur.faceDownAutoResumeEnabled)
    sensorBridge.setFaceDownListening(shouldListen)
}
