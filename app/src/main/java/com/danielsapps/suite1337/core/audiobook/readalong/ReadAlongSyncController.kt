package com.danielsapps.suite1337.core.audiobook.readalong

import android.content.ComponentCallbacks2
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.SeekHistoryReason
import com.danielsapps.suite1337.core.audiobook.readalong.align.VocabularyPromptBuilder
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import com.danielsapps.suite1337.data.local.ReadAlongPersistenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates live Audiobook Companion Read-Along playback tracking:
 * - Instant `Tier 0` + `7.0s` lookahead slice fallback (strictly while reader is visible & screen-on).
 * - Progressive chapter-first background alignment (`Chapter N` -> `Chapter N+1`) with seamless swap.
 * - Zero-AI playback sync for `.smil` Media Overlays and pre-timed `.srt`/`.vtt`/`.lrc`/`.json` sidecars.
 * - Deterministic ONNX lease release on idle, `ON_STOP`, `TRIM_MEMORY_UI_HIDDEN`, and `TRIM_MEMORY_BACKGROUND`.
 */
class ReadAlongSyncController(
    private val audioSessionControllerProvider: () -> FolderAudioSessionController?,
    private val companionScanner: ReadAlongCompanionScanner,
    private val persistenceStore: ReadAlongPersistenceStore,
    val chapterAligner: ReadAlongChapterAligner,
    private val onnxSessionPool: OnnxSessionPool? = null,
    private val documentLoader: suspend (CompanionDescriptor) -> ReadAlongDocumentAdapter? = { null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val _state = MutableStateFlow(ReadAlongUiState())
    val state: StateFlow<ReadAlongUiState> = _state.asStateFlow()

    private val alignMutex = Mutex()
    private var observerJob: Job? = null
    private var resolveJob: Job? = null
    private var lookaheadJob: Job? = null
    private var progressiveAlignJob: Job? = null

    @Volatile
    private var activeBookKey: String? = null
    @Volatile
    private var activeAdapter: ReadAlongDocumentAdapter? = null
    @Volatile
    private var activeAnchors: List<ReadAlongAnchorEntity> = emptyList()
    @Volatile
    private var lookaheadSnapSeg: Pair<ReadAlongSegment, Long>? = null
    @Volatile
    private var isReaderVisible: Boolean = false
    @Volatile
    private var isScreenOn: Boolean = true
    @Volatile
    private var manualScrollPaused: Boolean = false
    @Volatile
    private var lastLookaheadAttemptBookKey: String? = null
    @Volatile
    private var lastLookaheadChapterIdx: Int = -1

    fun startObservingAudio() {
        if (observerJob?.isActive == true) return
        val controller = audioSessionControllerProvider() ?: return
        observerJob = scope.launch {
            controller.state.collect { audio ->
                handleAudioStateSnapshot(audio)
            }
        }
    }

    fun setReaderVisibleAndInteractive(visible: Boolean, screenOn: Boolean) {
        isReaderVisible = visible
        isScreenOn = screenOn
        if (!visible || !screenOn) {
            lookaheadJob?.cancel()
            progressiveAlignJob?.cancel()
            releaseIdleOnnxLeases()
        } else {
            audioSessionControllerProvider()?.state?.value?.let { snap ->
                if (snap.isPlaying) {
                    maybeStartLookaheadOrProgressiveAlignment(snap)
                }
            }
        }
    }

    fun onAppStopped() {
        isReaderVisible = false
        lookaheadJob?.cancel()
        progressiveAlignJob?.cancel()
        releaseIdleOnnxLeases()
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            lookaheadJob?.cancel()
            progressiveAlignJob?.cancel()
            releaseIdleOnnxLeases()
        }
    }

    fun onUserScrolledManually() {
        if (!manualScrollPaused) {
            manualScrollPaused = true
            _state.update { it.copy(autoScrollPausedByUser = true) }
        }
    }

    fun recenterOnAudio() {
        manualScrollPaused = false
        _state.update { it.copy(autoScrollPausedByUser = false) }
    }

    /**
     * Refreshes narrative chapter counts and active highlight when lazy rolling OCR populates
     * newly scanned PDF pages or comic speech-bubble regions on the bound adapter.
     */
    fun notifyAdapterSegmentsUpdated() {
        val adapter = activeAdapter ?: return
        _state.update {
            it.copy(totalNarrativeChapters = adapter.chapters.count { c -> c.isNarrativeBody })
        }
        val audio = audioSessionControllerProvider()?.state?.value ?: return
        if (!audio.hasActiveSession) return
        updateHighlightFromAudioState(audio)
        if (audio.isPlaying && isReaderVisible && isScreenOn && !adapter.isPreTimed) {
            maybeStartLookaheadOrProgressiveAlignment(audio)
        }
    }

    /**
     * Seeks audiobook playback to an exact persisted anchor when available, pre-timed cue when
     * active, or proportional word-offset estimate inside the chapter window so tap/long-press
     * seeking on indexed PDF lines and comic speech bubbles works immediately.
     */
    fun seekToSegmentOrEstimate(
        chapterIndex: Int,
        segmentIndex: Int,
        previewText: String = ""
    ): Boolean {
        if (seekToSegment(chapterIndex, segmentIndex, previewText)) return true
        val controller = audioSessionControllerProvider() ?: return false
        val adapter = activeAdapter ?: return false
        val segs = adapter.segmentsForChapter(chapterIndex)
        val seg = segs.firstOrNull { it.segmentIndex == segmentIndex } ?: return false
        if (adapter.isPreTimed) {
            val cue = seg.target as? HighlightTarget.PreTimedCue ?: return false
            manualScrollPaused = false
            _state.update { it.copy(autoScrollPausedByUser = false) }
            controller.seekGlobalBook(
                targetGlobalMs = cue.startMs.coerceAtLeast(0L),
                reason = SeekHistoryReason.BOOKMARK_JUMP,
                label = previewText.ifBlank { seg.rawText }.take(48)
            )
            return true
        }
        val audio = controller.state.value
        val totalDur = audio.globalBookDurationMs.takeIf { it > 0L } ?: audio.durationMs
        if (totalDur <= 0L) return false
        val windows = ReadAlongTier0AndLookaheadAligner.computeChapterAudioWindows(
            chapters = adapter.chapters,
            totalAudioDurationMs = totalDur,
            audioChapterBounds = audio.chapters.map { it.startMs to it.endMs }
        )
        val win = windows.firstOrNull { it.chapterIndex == chapterIndex } ?: return false
        val totalWords = segs.sumOf { it.wordCount.coerceAtLeast(1) }.coerceAtLeast(1)
        var wordsBefore = 0
        for (s in segs) {
            if (s.segmentIndex == segmentIndex) break
            wordsBefore += s.wordCount.coerceAtLeast(1)
        }
        val frac = (wordsBefore.toFloat() / totalWords.toFloat()).coerceIn(0f, 1f)
        val targetMs = (win.startMs + (win.durationMs * frac).toLong()).coerceIn(0L, totalDur)
        manualScrollPaused = false
        _state.update { it.copy(autoScrollPausedByUser = false) }
        controller.seekGlobalBook(
            targetGlobalMs = targetMs,
            reason = SeekHistoryReason.BOOKMARK_JUMP,
            label = previewText.ifBlank { seg.rawText }.take(48)
        )
        return true
    }

    fun bindOpenedReaderDocument(
        companion: CompanionDescriptor,
        adapter: ReadAlongDocumentAdapter
    ) {
        val prev = activeAdapter
        if (prev !== adapter) {
            runCatching { prev?.close() }
            activeAdapter = adapter
        }
        val audio = audioSessionControllerProvider()?.state?.value
        val bookKey = resolveCurrentBookKey(audio) ?: companion.bookKey
        activeBookKey = bookKey
        _state.update {
            it.copy(
                isCompanionAvailable = true,
                companion = companion,
                totalNarrativeChapters = adapter.chapters.count { c -> c.isNarrativeBody },
                statusNotice = null
            )
        }
        if (audio != null && audio.hasActiveSession) {
            scope.launch {
                reloadCheckpointsAndAnchors(bookKey, companion.companionId)
                updateHighlightFromAudioState(audio)
                if (audio.isPlaying && isReaderVisible && isScreenOn && !adapter.isPreTimed) {
                    maybeStartLookaheadOrProgressiveAlignment(audio)
                }
            }
        }
    }

    suspend fun findIdleMatchingAudiobook(
        uriOrPath: String,
        displayName: String,
        mountId: String = "",
        path: String = ""
    ): IdleReaderAudiobookMatch? {
        val match = companionScanner.findMatchingAudiobookForBook(uriOrPath, displayName, mountId, path)
        _state.update { it.copy(idleMatchingAudiobook = match) }
        return match
    }

    suspend fun linkManualCompanion(
        bookKey: String,
        audioFolderOrUri: String,
        companion: CompanionDescriptor
    ) {
        companionScanner.saveManualCompanionLink(bookKey, audioFolderOrUri, companion)
        if (activeBookKey == bookKey) {
            activeAnchors = emptyList()
            lastLookaheadAttemptBookKey = null
            lastLookaheadChapterIdx = -1
        }
        _state.update {
            it.copy(
                isCompanionAvailable = true,
                companion = companion.copy(isManualOverride = true, matchReason = CompanionDescriptor.MatchReason.MANUAL_LINK),
                statusNotice = UiText.StringResource(R.string.read_along_linked_notice, companion.displayName)
            )
        }
        val loaded = runCatching { documentLoader(companion) }.getOrNull()
        if (loaded != null) {
            bindOpenedReaderDocument(companion, loaded)
        }
    }

    suspend fun unlinkManualCompanion(bookKey: String) {
        companionScanner.clearManualCompanionLink(bookKey)
        if (activeBookKey == bookKey) {
            activeAnchors = emptyList()
            _state.update {
                it.copy(
                    isCompanionAvailable = false,
                    companion = null,
                    syncTier = ReadAlongSyncTier.IDLE,
                    activeHighlight = null,
                    activeAnchors = emptyList()
                )
            }
        }
    }

    fun seekToSegment(chapterIndex: Int, segmentIndex: Int, previewText: String = ""): Boolean {
        val controller = audioSessionControllerProvider() ?: return false
        val anchor = activeAnchors.firstOrNull {
            it.chapterIndex == chapterIndex && it.segmentIndex == segmentIndex
        } ?: return false
        manualScrollPaused = false
        _state.update { it.copy(autoScrollPausedByUser = false) }
        controller.seekGlobalBook(
            targetGlobalMs = anchor.startMs.coerceAtLeast(0L),
            reason = SeekHistoryReason.BOOKMARK_JUMP,
            label = previewText.ifBlank { anchor.textPreview }.take(48)
        )
        return true
    }

    fun seekToBlockCharOffset(chapterIndex: Int, blockIndex: Int, charOffset: Int): Boolean {
        val adapter = activeAdapter ?: return false
        if (adapter.isPreTimed) {
            val segIdx = when (adapter) {
                is PreTimedTranscriptReadAlongAdapter -> adapter.segmentIndexForProseChar(blockIndex, charOffset)
                is SmilMediaOverlayReadAlongAdapter -> adapter.segmentIndexForProseChar(blockIndex, charOffset)
                else -> blockIndex
            } ?: blockIndex
            val seg = adapter.segmentsForChapter(chapterIndex).getOrNull(segIdx)
                ?: adapter.segmentsForChapter(chapterIndex).firstOrNull { it.segmentIndex == segIdx }
                ?: return false
            val pre = seg.target as? HighlightTarget.PreTimedCue ?: return false
            manualScrollPaused = false
            _state.update { it.copy(autoScrollPausedByUser = false) }
            audioSessionControllerProvider()?.seekGlobalBook(
                targetGlobalMs = pre.startMs.coerceAtLeast(0L),
                reason = SeekHistoryReason.BOOKMARK_JUMP,
                label = seg.rawText.take(48)
            )
            return true
        }
        val anchor = ReadAlongTier0AndLookaheadAligner.findAnchorForCharOffset(
            anchors = activeAnchors,
            chapterIndex = chapterIndex,
            blockIndex = blockIndex,
            charOffset = charOffset
        ) ?: return false
        return seekToSegment(anchor.chapterIndex, anchor.segmentIndex, anchor.textPreview)
    }

    private fun handleAudioStateSnapshot(audio: FolderAudioSessionState) {
        if (!audio.hasActiveSession || audio.currentTrack == null) {
            activeBookKey = null
            lookaheadJob?.cancel()
            progressiveAlignJob?.cancel()
            _state.update {
                it.copy(
                    isCompanionAvailable = false,
                    companion = null,
                    syncTier = ReadAlongSyncTier.IDLE,
                    activeHighlight = null,
                    isAligningActiveChapter = false,
                    isPreAligningNextChapter = false
                )
            }
            return
        }

        val bookKey = resolveCurrentBookKey(audio) ?: return
        if (bookKey != activeBookKey) {
            activeBookKey = bookKey
            activeAnchors = emptyList()
            lookaheadSnapSeg = null
            lastLookaheadAttemptBookKey = null
            lastLookaheadChapterIdx = -1
            resolveCompanionForActiveTrack(bookKey, audio)
            return
        }

        if (!audio.isPlaying) {
            lookaheadJob?.cancel()
            // Keep highlights updated if user scrubbed while paused, without starting ASR timers.
            updateHighlightFromAudioState(audio)
            return
        }

        updateHighlightFromAudioState(audio)
        if (isReaderVisible && isScreenOn) {
            maybeStartLookaheadOrProgressiveAlignment(audio)
        }
    }

    private fun resolveCompanionForActiveTrack(bookKey: String, audio: FolderAudioSessionState) {
        resolveJob?.cancel()
        val track = audio.currentTrack ?: return
        resolveJob = scope.launch {
            val found = companionScanner.resolveCompanionForAudiobook(
                bookKey = bookKey,
                displayTitle = audio.activeBookTimeline?.displayTitle ?: track.displayName,
                primaryAudioUriOrPath = track.uri.toString(),
                mountIdHint = "",
                audioFolderPathHint = track.relativePath.orEmpty()
            )
            if (activeBookKey != bookKey) return@launch
            if (found == null) {
                _state.update {
                    it.copy(
                        isCompanionAvailable = false,
                        companion = null,
                        syncTier = ReadAlongSyncTier.IDLE,
                        activeHighlight = null,
                        activeAnchors = emptyList()
                    )
                }
                return@launch
            }
            _state.update { it.copy(isCompanionAvailable = true, companion = found) }
            reloadCheckpointsAndAnchors(bookKey, found.companionId)
        }
    }

    private suspend fun reloadCheckpointsAndAnchors(bookKey: String, companionId: String) {
        val anchors = persistenceStore.getAnchorsForBook(bookKey, companionId)
        val checkpoints = persistenceStore.getCheckpointsForBook(bookKey, companionId)
        activeAnchors = anchors
        _state.update {
            it.copy(
                activeAnchors = anchors,
                alignedChapterCount = checkpoints.size,
                measuredWpm = checkpoints.lastOrNull()?.measuredWpm ?: it.measuredWpm
            )
        }
    }

    private fun updateHighlightFromAudioState(audio: FolderAudioSessionState) {
        val adapter = activeAdapter ?: return
        val companion = _state.value.companion ?: return
        val globalPos = audio.globalBookPositionMs.takeIf { it > 0L } ?: audio.positionMs
        val totalDur = audio.globalBookDurationMs.takeIf { it > 0L } ?: audio.durationMs

        // Zero-AI fast path: W3C .smil overlays & pre-timed transcripts (.srt, .vtt, .lrc, .json)
        if (adapter.isPreTimed) {
            val seg = adapter.allSegments().firstOrNull { seg ->
                val cue = seg.target as? HighlightTarget.PreTimedCue ?: return@firstOrNull false
                globalPos in cue.startMs..cue.endMs
            } ?: adapter.allSegments().lastOrNull { seg ->
                val cue = seg.target as? HighlightTarget.PreTimedCue ?: return@lastOrNull false
                cue.startMs <= globalPos
            }
            val tier = if (companion.isSmil) ReadAlongSyncTier.SMIL_OVERLAY else ReadAlongSyncTier.TIMED_TRANSCRIPT
            _state.update {
                it.copy(
                    syncTier = tier,
                    activeHighlight = seg?.let { s ->
                        ReadAlongActiveHighlight(s.chapterIndex, s.segmentIndex, s.target, 1f, false, false)
                    }
                )
            }
            return
        }

        // Tier 2: Verified / interpolated Myers-diff Room anchors
        val persisted = ReadAlongTier0AndLookaheadAligner.findAnchorAtPosition(activeAnchors, globalPos)
        if (persisted != null && globalPos in (persisted.startMs - 4_000L)..(persisted.endMs + 4_000L)) {
            val seg = adapter.segmentsForChapter(persisted.chapterIndex)
                .firstOrNull { it.segmentIndex == persisted.segmentIndex }
            val target = seg?.target ?: HighlightTarget.ReflowableCharRange(
                chapterIndex = persisted.chapterIndex,
                blockIndex = persisted.blockIndex,
                startChar = persisted.startChar,
                endChar = persisted.endChar
            )
            _state.update {
                it.copy(
                    syncTier = if (persisted.isApproximateChapter) ReadAlongSyncTier.APPROXIMATE else ReadAlongSyncTier.SELF_CORRECTED,
                    activeHighlight = ReadAlongActiveHighlight(
                        chapterIndex = persisted.chapterIndex,
                        segmentIndex = persisted.segmentIndex,
                        target = target,
                        confidence = persisted.confidence,
                        isInterpolated = persisted.isInterpolated,
                        isApproximate = persisted.isApproximateChapter
                    )
                )
            }
            return
        }

        // Tier 1: Lookahead snap + WPM glide
        val snap = lookaheadSnapSeg
        if (snap != null) {
            val (anchorSeg, snapAudioMs) = snap
            val delta = (globalPos - snapAudioMs).coerceAtLeast(0L)
            val glided = ReadAlongTier0AndLookaheadAligner.glideHighlightByWpm(
                segments = adapter.segmentsForChapter(anchorSeg.chapterIndex),
                anchorSegmentIndex = anchorSeg.segmentIndex,
                elapsedAudioDeltaMs = delta,
                wpm = _state.value.measuredWpm,
                playbackSpeed = audio.playbackSpeed
            )
            if (glided != null) {
                _state.update {
                    it.copy(
                        syncTier = ReadAlongSyncTier.LOOKAHEAD_WPM,
                        activeHighlight = ReadAlongActiveHighlight(
                            glided.chapterIndex, glided.segmentIndex, glided.target, 0.55f, true, false
                        )
                    )
                }
                return
            }
        }

        // Tier 0: Instant body-percentage anchor (non-narrative stripped + intro/outro trim)
        val audioBounds = audio.chapters.map { it.startMs to it.endMs }
        val tier0 = ReadAlongTier0AndLookaheadAligner.estimateTier0Highlight(adapter, globalPos, totalDur, audioBounds)
        if (tier0 != null) {
            _state.update { it.copy(syncTier = ReadAlongSyncTier.TIER0_INSTANT, activeHighlight = tier0) }
        }
    }

    private fun maybeStartLookaheadOrProgressiveAlignment(audio: FolderAudioSessionState) {
        val adapter = activeAdapter ?: return
        if (adapter.isPreTimed) return
        val companion = _state.value.companion ?: return
        val bookKey = activeBookKey ?: return
        val timeline = audio.activeBookTimeline
        val totalDur = audio.globalBookDurationMs.takeIf { it > 0L } ?: audio.durationMs
        val globalPos = audio.globalBookPositionMs.takeIf { it > 0L } ?: audio.positionMs
        val audioBounds = audio.chapters.map { it.startMs to it.endMs }
        val windows = ReadAlongTier0AndLookaheadAligner.computeChapterAudioWindows(adapter.chapters, totalDur, audioBounds)
        val activeWin = windows.firstOrNull { globalPos in it.startMs..it.endMs } ?: windows.firstOrNull() ?: return
        val track = audio.currentTrack ?: return
        val (trackIdx, localStartMs) = timeline?.globalToTrackOffset(globalPos) ?: (audio.currentIndex to audio.positionMs)
        val localTrackUri = timeline?.tracks?.getOrNull(trackIdx)?.uri ?: track.uri.toString()

        // 1. Trigger 7.0s lookahead slice once per unindexed chapter while visible & screen-on.
        val chapterAlreadyAligned = activeAnchors.any { it.chapterIndex == activeWin.chapterIndex }
        if (!chapterAlreadyAligned &&
            (lastLookaheadAttemptBookKey != bookKey || lastLookaheadChapterIdx != activeWin.chapterIndex) &&
            lookaheadJob?.isActive != true
        ) {
            lastLookaheadAttemptBookKey = bookKey
            lastLookaheadChapterIdx = activeWin.chapterIndex
            lookaheadJob = scope.launch {
                val segs = adapter.segmentsForChapter(activeWin.chapterIndex)
                val chDesc = adapter.chapters.firstOrNull { it.chapterIndex == activeWin.chapterIndex }
                val prompt = VocabularyPromptBuilder.buildInitialPrompt(
                    chapterTitle = chDesc?.title.orEmpty(),
                    segments = segs,
                    characterNotes = audio.activeCharacterNotes
                )
                val snippet = chapterAligner.transcribeLookaheadSlice(
                    sourceUriOrPath = localTrackUri,
                    mountId = "",
                    sliceStartMs = localStartMs,
                    sliceDurationMs = ReadAlongTier0AndLookaheadAligner.LOOKAHEAD_WINDOW_MS,
                    initialPrompt = prompt.takeIf { it.isNotBlank() },
                    bucketId = track.bucketId,
                    isHiddenNomedia = false
                ) ?: return@launch
                val predFrac = if (activeWin.durationMs > 0L) {
                    ((globalPos - activeWin.startMs).toFloat() / activeWin.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f
                val hit = ReadAlongTier0AndLookaheadAligner.matchLookaheadSnippet(
                    segments = segs,
                    predictedFraction = predFrac,
                    transcriptSnippet = snippet,
                    currentWpm = _state.value.measuredWpm
                ) ?: return@launch
                val hitSeg = segs.firstOrNull { it.segmentIndex == hit.segmentIndex } ?: return@launch
                lookaheadSnapSeg = hitSeg to globalPos
                _state.update { it.copy(measuredWpm = hit.estimatedWpm, syncTier = ReadAlongSyncTier.LOOKAHEAD_WPM) }
            }
        }

        // 2. Align Chapter N progressively, then pre-align Chapter N+1 one chapter ahead.
        if (progressiveAlignJob?.isActive == true) return
        val nextWin = windows.firstOrNull { it.chapterIndex > activeWin.chapterIndex }
        val needActive = !chapterAlreadyAligned
        val needNext = nextWin != null && activeAnchors.none { it.chapterIndex == nextWin.chapterIndex }
        if (!needActive && !needNext) return

        progressiveAlignJob = scope.launch {
            alignMutex.withLock {
                if (needActive) {
                    _state.update { it.copy(isAligningActiveChapter = true) }
                    try {
                        alignWindow(bookKey, companion.companionId, adapter, activeWin, audio)
                        reloadCheckpointsAndAnchors(bookKey, companion.companionId)
                    } finally {
                        _state.update { it.copy(isAligningActiveChapter = false) }
                    }
                }
                if (nextWin != null && needNext && isReaderVisible && isScreenOn) {
                    _state.update { it.copy(isPreAligningNextChapter = true) }
                    try {
                        alignWindow(bookKey, companion.companionId, adapter, nextWin, audio)
                        reloadCheckpointsAndAnchors(bookKey, companion.companionId)
                    } finally {
                        _state.update { it.copy(isPreAligningNextChapter = false) }
                    }
                }
            }
        }
    }

    private suspend fun alignWindow(
        bookKey: String,
        companionId: String,
        adapter: ReadAlongDocumentAdapter,
        win: ChapterAudioWindow,
        audio: FolderAudioSessionState
    ) {
        val ch = adapter.chapters.firstOrNull { it.chapterIndex == win.chapterIndex } ?: return
        val segs = adapter.segmentsForChapter(win.chapterIndex)
        if (segs.isEmpty()) return
        val timeline = audio.activeBookTimeline
        val track = audio.currentTrack ?: return
        val (trackIdx, trackLocalStart) = timeline?.globalToTrackOffset(win.startMs) ?: (audio.currentIndex to win.startMs)
        val audioUri = timeline?.tracks?.getOrNull(trackIdx)?.uri ?: track.uri.toString()
        runCatching {
            chapterAligner.alignAndPersistChapter(
                bookKey = bookKey,
                companionId = companionId,
                chapter = ch,
                segments = segs,
                audioSourceUriOrPath = audioUri,
                audioMountId = "",
                chapterAudioStartMs = trackLocalStart,
                chapterAudioDurationMs = win.durationMs.coerceAtLeast(1_000L),
                baseGlobalOffsetMs = win.startMs,
                characterNotes = audio.activeCharacterNotes,
                requestedEngine = ReadAlongAsrEngineChoice.AUTO,
                bucketId = track.bucketId,
                isHiddenNomedia = false,
                fallbackWpm = _state.value.measuredWpm
            )
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    private fun releaseIdleOnnxLeases() {
        val pool = onnxSessionPool ?: return
        scope.launch {
            runCatching { pool.releaseAll() }
        }
    }

    private fun resolveCurrentBookKey(audio: FolderAudioSessionState?): String? {
        if (audio == null || !audio.hasActiveSession) return null
        audio.activeBookTimeline?.bookKey?.let { return it }
        val tr = audio.currentTrack ?: return null
        return AudiobookBookTimeline.bookKeyForFolder(audio.bucketId ?: tr.bucketId, listOf(tr))
    }
}
