package com.danielsapps.suite1337.core.player

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.AudiobookHardwareSensorBridge
import com.danielsapps.suite1337.core.audiobook.AudiobookShelfStatus
import com.danielsapps.suite1337.core.audiobook.SeekHistoryEntry
import com.danielsapps.suite1337.core.audiobook.SeekHistoryReason
import com.danielsapps.suite1337.core.audiobook.SeekHistoryUndoStack
import com.danielsapps.suite1337.core.audiobook.SleepTimerPreset
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.dsp.AudioOutputRouteMonitor
import com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor
import com.danielsapps.suite1337.core.media.dsp.ReplayGainCalculator
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.library.MusicLedgerEvent
import com.danielsapps.suite1337.core.music.library.MusicPlayLedgerTracker
import com.danielsapps.suite1337.core.radio.InternetRadioRepository
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfSessionSyncManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookDao
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FolderAudioSessionState(
    val playlistId: String? = null,
    val bucketId: String? = null,
    val folderName: String = "",
    val launchMode: FolderLaunchMode = FolderLaunchMode.STANDARD,
    val isAudiobookMode: Boolean = false,
    val isVideoAudioHandoff: Boolean = false,
    val isLiveRadio: Boolean = false,
    val activeRadioStationId: String? = null,
    val activeRadioStationName: String? = null,
    val activeRadioStreamTitle: String? = null,
    val activeRadioArtworkUrl: String? = null,
    val activeRadioBitrateKbps: Int? = null,
    val isLiveRadioStoppedForDataSave: Boolean = false,
    val orderedTracks: List<GalleryMediaItem> = emptyList(),
    val tracks: List<GalleryMediaItem> = emptyList(),
    val currentIndex: Int = 0,
    val currentTrack: GalleryMediaItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val pitchSemitones: Float = 0f,
    val tune432Hz: Boolean = false,
    val skipSilenceEnabled: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: String = PlaylistEntity.REPEAT_ALL,
    val savedResumeTrackTitle: String? = null,
    val savedResumePositionMs: Long = 0L,
    val smartRewindNotice: UiText? = null,
    val chapters: List<MediaChapter> = emptyList(),
    val currentChapter: MediaChapter? = null,
    val bookmarks: List<AudiobookBookmarkEntity> = emptyList(),
    val sleepTimerRemainingMs: Long? = null,
    val sleepTimerPreset: SleepTimerPreset = SleepTimerPreset.OFF,
    val sleepTimerFadeEnabled: Boolean = true,
    val sleepTimerChimeEnabled: Boolean = true,
    val shakeToExtendEnabled: Boolean = false,
    val faceDownAutoPauseEnabled: Boolean = false,
    val faceDownAutoResumeEnabled: Boolean = true,
    val activeBookTimeline: AudiobookBookTimeline? = null,
    val globalBookPositionMs: Long = 0L,
    val globalBookDurationMs: Long = 0L,
    val bookShelfStatus: AudiobookShelfStatus = AudiobookShelfStatus.NEW,
    val seekHistory: List<SeekHistoryEntry> = emptyList(),
    val canUndoSeek: Boolean = false,
    val activeCharacterNotes: List<AudiobookCharacterNoteEntity> = emptyList(),
    val audioEffects: AudioEffectsState = AudioEffectsState(),
    val savedPlaylists: List<PlaylistRecord> = emptyList(),
    val activeEngine: ActivePlayerEngine = ActivePlayerEngine.EXO_PLAYER,
    val fallbackReason: String? = null,
    val errorMessage: String? = null
) {
    val hasActiveSession: Boolean get() = currentTrack != null
}

/**
 * Unified persistent offline audio/tracker/MIDI/audiobook playback controller powering persistent
 * shuffle, Smart AudioBook Player timelines/shelves/sleep/sensors/notes, DSP, and `MediaSession`.
 */
class FolderAudioSessionController(
    context: Context,
    val playlistStore: PlaylistStore,
    val progressStore: PlaybackProgressStore,
    val audioEffectsController: PlaybackAudioEffectsController,
    internal val settingsPreferences: AppSettingsPreferences? = null,
    private val fftSpectrumTap: LazyFftSpectrumTap? = null,
    private val channelProcessor: ChannelBalanceAndGainAudioProcessor? = null,
    private val peqAndBs2bProcessor: com.danielsapps.suite1337.core.music.dsp.ParametricEqAndBs2bAudioProcessor? = null,
    private val replayGainProvider: (suspend (trackUri: String) -> Pair<Pair<Float?, Float?>, Pair<Float?, Float?>>)? = null,
    internal val onPlayLedgerEvent: ((MusicLedgerEvent) -> Unit)? = null,
    private val navidromeStreamFactoryProvider: (() -> NavidromeMedia3StreamFactory?)? = null,
    private val jellyfinStreamFactoryProvider: (() -> JellyfinMedia3StreamFactory?)? = null,
    private val audiobookshelfStreamFactoryProvider: (() -> AudiobookshelfMedia3StreamFactory?)? = null,
    internal val radioDataUsageTrackerProvider: (() -> RadioDataUsageTracker?)? = null,
    internal val radioUserAgentProvider: (() -> String)? = null,
    internal val internetRadioRepositoryProvider: (() -> InternetRadioRepository?)? = null,
    internal val ensureRemoteStreamRegistryReady: (() -> Unit)? = null,
    private val trackResolverByUris: (suspend (List<String>) -> List<GalleryMediaItem>)? = null,
    internal val audiobookDaoProvider: (() -> AudiobookDao?)? = null,
    internal val audiobookshelfSyncProvider: (() -> AudiobookshelfSessionSyncManager?)? = null,
    private val mountRegistryProvider: (() -> com.danielsapps.suite1337.core.explorer.fs.MountRegistry?)? = null
) {
    internal val appContext = context.applicationContext
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val playLedgerTracker = MusicPlayLedgerTracker()
    private val outputRouteMonitor = AudioOutputRouteMonitor(appContext)
    private var outputRouteJob: Job? = null
    internal var crossfadeTriggeredForUri: String? = null
    internal val seekHistoryStack = SeekHistoryUndoStack()

    internal var player: HybridMediaPlayer? = null
    private var playerObserverJob: Job? = null
    private var positionPollJob: Job? = null
    private var persistenceTickerJob: Job? = null
    private var bookmarksObserverJob: Job? = null
    internal var characterNotesJob: Job? = null
    private var chapterExtractionJob: Job? = null
    internal var sleepTimerJob: Job? = null

    private var currentFolderTags: Set<FolderMediaTag> = emptySet()
    internal val trackCatalogByUri = LinkedHashMap<String, GalleryMediaItem>()

    @Volatile
    internal var isAppInForeground: Boolean = true

    internal val _state = MutableStateFlow(FolderAudioSessionState())
    val state: StateFlow<FolderAudioSessionState> = _state.asStateFlow()

    internal val sensorBridge by lazy {
        AudiobookHardwareSensorBridge(
            context = appContext,
            onShakeDetected = { scope.launch { handleShakeExtendExt() } },
            onFaceDownAction = { action -> scope.launch { handleFaceDownActionExt(action) } },
            isPlayingProvider = { _state.value.isPlaying },
            autoResumeProvider = { _state.value.faceDownAutoResumeEnabled }
        )
    }

    init {
        scope.launch {
            var lastRgMode = audioEffectsController.state.value.replayGainMode
            var lastPreventClip = audioEffectsController.state.value.replayGainPreventClipping
            var lastPreamp = audioEffectsController.state.value.preampDb
            audioEffectsController.state.collect { fx ->
                _state.update { it.copy(audioEffects = fx) }
                if (fx.replayGainMode != lastRgMode || fx.replayGainPreventClipping != lastPreventClip || fx.preampDb != lastPreamp) {
                    lastRgMode = fx.replayGainMode
                    lastPreventClip = fx.replayGainPreventClipping
                    lastPreamp = fx.preampDb
                    refreshActiveReplayGainOffset()
                }
            }
        }
        scope.launch {
            playlistStore.observeAllPlaylists().collect { lists ->
                _state.update { it.copy(savedPlaylists = lists) }
            }
        }
        settingsPreferences?.let { prefs ->
            scope.launch {
                prefs.settingsFlow.collect { s ->
                    _state.update { cur ->
                        cur.copy(
                            sleepTimerFadeEnabled = s.audiobookSleepFadeOutEnabled,
                            sleepTimerChimeEnabled = s.audiobookSleepChimeEnabled,
                            shakeToExtendEnabled = s.audiobookShakeToExtendEnabled,
                            faceDownAutoPauseEnabled = s.audiobookFaceDownPauseEnabled,
                            faceDownAutoResumeEnabled = s.audiobookFaceDownAutoResumeEnabled
                        )
                    }
                    syncSleepShakeSensorExt()
                    syncFaceDownSensorExt()
                }
            }
        }
    }

    internal fun startOutputRouteMonitoring() {
        outputRouteMonitor.start()
        if (outputRouteJob != null) return
        outputRouteJob = scope.launch {
            outputRouteMonitor.activeRoute.collect { route -> audioEffectsController.onOutputRouteChanged(route) }
        }
    }

    private fun stopOutputRouteMonitoring() {
        outputRouteJob?.cancel()
        outputRouteJob = null
        outputRouteMonitor.stop()
    }

    internal fun ensurePlayer(): HybridMediaPlayer {
        player?.let { return it }
        val created = HybridMediaPlayer(
            context = appContext,
            soundFontPathProvider = { settingsPreferences?.settingsState?.value?.midiSoundFontPath },
            initialEnginePreference = settingsPreferences?.settingsState?.value?.defaultPlayerEngine ?: PlayerEnginePreference.AUTO,
            fftSpectrumTap = fftSpectrumTap,
            channelProcessor = channelProcessor,
            peqAndBs2bProcessor = peqAndBs2bProcessor,
            streamReadAheadBufferSecProvider = { settingsPreferences?.settingsState?.value?.streamReadAheadBufferSec ?: 30 },
            navidromeStreamFactoryProvider = navidromeStreamFactoryProvider,
            jellyfinStreamFactoryProvider = jellyfinStreamFactoryProvider,
            audiobookshelfStreamFactoryProvider = audiobookshelfStreamFactoryProvider,
            radioDataUsageTrackerProvider = radioDataUsageTrackerProvider,
            radioUserAgentProvider = radioUserAgentProvider,
            audioOnlyMode = true,
            initialMountRegistryProvider = mountRegistryProvider
        )
        created.onTrackEnded = { scope.launch { handleTrackCompleted() } }
        created.onGaplessTrackTransitioned = { newIdx, newUri -> scope.launch { handleGaplessTransition(newIdx, newUri?.toString()) } }
        created.onLiveStreamMetadataChanged = { parsed -> handleLiveRadioMetadataExt(parsed) }
        player = created

        playerObserverJob?.cancel()
        var lastPlaying = false
        playerObserverJob = scope.launch {
            created.state.collect { pState ->
                audioEffectsController.setPlaybackActive(pState.isPlaying)
                audioEffectsController.attachToAudioSession(pState.audioSessionId)
                val activeUri = _state.value.currentTrack?.uri?.toString()
                if (activeUri != null) {
                    val effectiveDur = pState.durationMs.takeIf { d -> d > 0L }
                        ?: _state.value.currentTrack?.durationMs ?: _state.value.durationMs
                    if (playLedgerTracker.onPlaybackTick(pState.positionMs, effectiveDur, pState.isPlaying)) {
                        val activeTrackItem = _state.value.currentTrack
                        onPlayLedgerEvent?.invoke(
                            MusicLedgerEvent.Played(
                                trackUri = activeUri,
                                timestampMs = System.currentTimeMillis(),
                                listenedMs = playLedgerTracker.currentAccumulatedPlayedMs(),
                                title = activeTrackItem?.displayName.orEmpty(),
                                artist = activeTrackItem?.bucketName.orEmpty(),
                                durationMs = effectiveDur,
                                extension = activeTrackItem?.extension.orEmpty(),
                                isAudiobookOrPodcast = _state.value.isAudiobookMode ||
                                    AudiobookshelfUriCodec.isAudiobookshelfAudioUri(activeUri) ||
                                    activeTrackItem?.bucketId?.startsWith("podcast:") == true,
                                isHidden = activeUri.startsWith("hidden:") || activeTrackItem?.isHiddenFile == true
                            )
                        )
                    }
                    if (!pState.isPlaying && fftSpectrumTap?.isEnabled() == true) fftSpectrumTap.clearBars()
                    maybeTriggerCrossfade(created, activeUri, pState.activeEngine, pState.isPlaying, pState.positionMs, effectiveDur)
                }
                _state.update { cur ->
                    val dur = pState.durationMs.takeIf { d -> d > 0L } ?: cur.currentTrack?.durationMs ?: cur.durationMs
                    val pos = pState.positionMs
                    val globalPos = cur.activeBookTimeline?.trackToGlobalOffset(cur.currentIndex, pos) ?: pos
                    val globalDur = cur.activeBookTimeline?.totalDurationMs ?: dur
                    cur.copy(
                        isPlaying = pState.isPlaying,
                        isBuffering = pState.isBuffering,
                        positionMs = pos,
                        durationMs = dur,
                        globalBookPositionMs = globalPos,
                        globalBookDurationMs = globalDur,
                        bookShelfStatus = cur.activeBookTimeline?.shelfStatus(globalPos) ?: cur.bookShelfStatus,
                        playbackSpeed = pState.playbackSpeed,
                        currentChapter = resolveChapterAt(cur.chapters, pos),
                        activeEngine = pState.activeEngine,
                        activeRadioBitrateKbps = pState.liveStreamBitrateKbps ?: cur.activeRadioBitrateKbps,
                        fallbackReason = pState.fallbackReason,
                        errorMessage = pState.errorMessage
                    )
                }
                if (pState.isPlaying != lastPlaying) {
                    lastPlaying = pState.isPlaying
                    syncSleepShakeSensorExt()
                }
                syncFaceDownSensorExt()
            }
        }

        positionPollJob?.cancel()
        positionPollJob = scope.launch {
            created.state.map { it.uri != null && it.isPlaying }.distinctUntilChanged().collectLatest { activelyPlaying ->
                if (activelyPlaying) {
                    while (isActive) {
                        created.pollPlaybackPosition()
                        delay(if (isAppInForeground) 250L else 1_000L)
                    }
                }
            }
        }
        startPersistenceTicker()
        return created
    }

    private fun maybeTriggerCrossfade(
        created: HybridMediaPlayer,
        activeUri: String,
        activeEngine: ActivePlayerEngine,
        isPlaying: Boolean,
        positionMs: Long,
        effectiveDur: Long
    ) {
        val crossfadeSec = audioEffectsController.state.value.crossfadeDurationSec
        val curState = _state.value
        if (crossfadeSec <= 0 || curState.isAudiobookMode || !isPlaying || activeEngine != ActivePlayerEngine.EXO_PLAYER ||
            effectiveDur <= (crossfadeSec * 1000L + 2_000L) || positionMs < effectiveDur - crossfadeSec * 1000L ||
            crossfadeTriggeredForUri == activeUri || curState.repeatMode == PlaylistEntity.REPEAT_ONE
        ) return
        val nextIdx = resolveNextTrackIndex(curState) ?: return
        val nextTrack = curState.tracks[nextIdx]
        crossfadeTriggeredForUri = activeUri
        created.startCrossfadeToNext(nextTrack.uri, nextTrack.extension, crossfadeSec * 1000L) {
            _state.update { it.copy(currentIndex = nextIdx, currentTrack = nextTrack, positionMs = 0L, durationMs = nextTrack.durationMs) }
            refreshActiveReplayGainOffset()
            SuiteMusicWidgetUpdater.requestUpdate(appContext)
        }
    }

    private fun startPersistenceTicker() {
        persistenceTickerJob?.cancel()
        persistenceTickerJob = scope.launch(Dispatchers.IO) {
            _state.map { it.currentTrack != null && it.isPlaying }.distinctUntilChanged().collectLatest { activelyPlaying ->
                if (activelyPlaying) {
                    while (isActive) {
                        delay(PlaybackProgressStore.PERSIST_INTERVAL_MS)
                        persistCurrentStateSnapshot(markPausedNow = false)
                    }
                }
            }
        }
    }

    fun onAppForegrounded() {
        isAppInForeground = true
        syncSleepShakeSensorExt()
        syncFaceDownSensorExt()
        player?.let { if (it.state.value.uri != null) it.pollPlaybackPosition() }
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        fftSpectrumTap?.setEnabled(false)
        audioEffectsController.setVisualizerEnabled(false)
        val cur = _state.value
        if (!cur.isPlaying) sensorBridge.unregisterAll() else syncSleepShakeSensorExt()
        if (cur.currentTrack == null) return
        val wasPlaying = cur.isPlaying
        scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = !wasPlaying) }
    }

    suspend fun ensureRestoredFromActiveQueue(): Boolean {
        if (_state.value.currentTrack != null) return true
        val record = runCatching { playlistStore.getActiveQueue() }.getOrNull() ?: return false
        if (record.activeTrackUris.isEmpty()) return false
        val resolver = trackResolverByUris ?: return false
        val resolved = runCatching { resolver(record.activeTrackUris) }.getOrDefault(emptyList())
        if (resolved.isEmpty()) return false
        val restored = buildRestoredSessionState(_state.value, record, resolved) ?: return false
        withContext(Dispatchers.Main.immediate) {
            if (_state.value.currentTrack != null) return@withContext
            restored.tracks.forEach { trackCatalogByUri[it.uri.toString()] = it }
            _state.value = restored
        }
        return true
    }

    fun bindFolder(
        bucketId: String,
        folderName: String,
        launchMode: FolderLaunchMode,
        items: List<GalleryMediaItem>,
        folderTags: Set<FolderMediaTag> = emptySet()
    ) {
        val playable = items.filter { it.isAudio || it.isVideo }
        playable.forEach { trackCatalogByUri[it.uri.toString()] = it }
        if (launchMode == FolderLaunchMode.STANDARD || playable.isEmpty()) {
            _state.update {
                if (it.bucketId == bucketId && !it.isPlaying && it.currentTrack == null) {
                    it.copy(launchMode = launchMode, orderedTracks = playable, tracks = playable, folderName = folderName)
                } else it
            }
            return
        }
        scope.launch {
            val record = playlistStore.getOrSyncFolderPlaylist(bucketId, folderName, playable.map { it.uri.toString() }, markActive = false)
            val savedBucketProgress = progressStore.getLatestForBucket(bucketId)
            val byUri = playable.associateBy { it.uri.toString() }
            val activeQueue = record.activeTrackUris.mapNotNull { byUri[it] }.ifEmpty { playable }
            val effectiveFolderTags = if (launchMode == FolderLaunchMode.AUDIOBOOK_RESUME) folderTags + FolderMediaTag.AUDIOBOOKS else folderTags
            val current = _state.value
            val keepLiveSameFolder = current.bucketId == bucketId && current.currentTrack != null
            if (current.bucketId != null && current.bucketId != bucketId && current.isPlaying) return@launch
            currentFolderTags = effectiveFolderTags
            val restoredIndex = if (launchMode == FolderLaunchMode.AUDIOBOOK_RESUME && savedBucketProgress != null) {
                activeQueue.indexOfFirst { it.uri.toString() == savedBucketProgress.mediaUri }.takeIf { it >= 0 }
                    ?: record.currentTrackIndex.coerceIn(0, (activeQueue.size - 1).coerceAtLeast(0))
            } else record.currentTrackIndex.coerceIn(0, (activeQueue.size - 1).coerceAtLeast(0))
            val chosenTrack = if (keepLiveSameFolder) current.currentTrack else activeQueue.getOrNull(restoredIndex)
            val trackProgress = chosenTrack?.let { progressStore.getProgress(it.uri.toString()) } ?: savedBucketProgress
            val isAudiobook = chosenTrack != null && (
                PlaybackProgressStore.shouldActivateAudiobookMode(
                    extension = chosenTrack.extension, durationMs = chosenTrack.durationMs, folderTags = effectiveFolderTags
                ) || AudiobookshelfUriCodec.isAudiobookshelfAudioUri(chosenTrack.uri.toString())
            )
            _state.update {
                it.copy(
                    playlistId = record.playlistId, bucketId = bucketId, folderName = folderName, launchMode = launchMode,
                    isAudiobookMode = if (keepLiveSameFolder) it.isAudiobookMode else isAudiobook,
                    orderedTracks = playable, tracks = activeQueue,
                    currentIndex = if (keepLiveSameFolder) activeQueue.indexOfFirst { t -> t.uri == current.currentTrack?.uri }.takeIf { idx -> idx >= 0 } ?: restoredIndex else restoredIndex,
                    currentTrack = chosenTrack,
                    playbackSpeed = trackProgress?.playbackSpeed?.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED) ?: it.playbackSpeed,
                    shuffleEnabled = record.isShuffled, repeatMode = record.repeatMode,
                    savedResumeTrackTitle = trackProgress?.title ?: chosenTrack?.displayName,
                    savedResumePositionMs = trackProgress?.positionMs ?: record.currentPositionMs
                )
            }
            if (chosenTrack != null && !keepLiveSameFolder) {
                observeBookmarksFor(chosenTrack.uri.toString())
                extractChaptersFor(chosenTrack)
                buildAndBindTimelineExt(bucketId, folderName, playable, restoredIndex, trackProgress?.positionMs ?: 0L)
            }
        }
    }

    fun handoffVideoAsBackgroundAudio(item: GalleryMediaItem, resumePositionMs: Long, playbackSpeed: Float = 1.0f, sourceLabel: String? = null) =
        handoffVideoAsBackgroundAudioExt(item, resumePositionMs, playbackSpeed, sourceLabel)

    fun playOrResumeFolder() {
        val track = _state.value.currentTrack ?: _state.value.tracks.firstOrNull() ?: return
        playTrack(track = track, applySavedResume = true)
    }

    fun playTrackAt(index: Int, startPositionMs: Long? = null) {
        val track = _state.value.tracks.getOrNull(index) ?: return
        playTrack(track = track, explicitStartPositionMs = startPositionMs, applySavedResume = startPositionMs == null)
    }

    fun playTrack(
        track: GalleryMediaItem,
        explicitStartPositionMs: Long? = null,
        applySavedResume: Boolean = true,
        folderTagsOverride: Set<FolderMediaTag>? = null,
        folderTracks: List<GalleryMediaItem>? = null,
        folderNameOverride: String? = null
    ) {
        trackCatalogByUri[track.uri.toString()] = track
        folderTracks?.forEach { trackCatalogByUri[it.uri.toString()] = it }
        scope.launch {
            val cur = _state.value
            val isAudiobook = PlaybackProgressStore.shouldActivateAudiobookMode(track.extension, track.durationMs, folderTagsOverride ?: currentFolderTags) ||
                AudiobookshelfUriCodec.isAudiobookshelfAudioUri(track.uri.toString())
            val saved = progressStore.getProgress(track.uri.toString())
            val effectiveSpeed = if (isAudiobook && saved != null) saved.playbackSpeed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
                else cur.playbackSpeed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
            var smartRewindNotice: UiText? = null
            var rewindFromMs: Long? = null
            val startPosMs = when {
                explicitStartPositionMs != null -> explicitStartPositionMs.coerceAtLeast(0L)
                isAudiobook && applySavedResume && saved != null -> {
                    val rewind = progressStore.resolveResumePosition(track.uri.toString())
                    if (rewind.appliedSmartRewind) {
                        rewindFromMs = saved.positionMs
                        val secs = (rewind.rewindAmountMs / 1000L).coerceAtLeast(1L)
                        smartRewindNotice = UiText.PluralResource(R.plurals.player_smart_rewind_notice, secs.toInt())
                    }
                    rewind.resumePositionMs
                }
                else -> 0L
            }
            val inCurrentQueue = cur.tracks.any { it.uri == track.uri }
            val isSameFolder = cur.bucketId == track.bucketId && cur.playlistId != null
            val effectiveBucketId = if (inCurrentQueue && cur.bucketId != null) cur.bucketId else track.bucketId
            val effectiveFolderName = folderNameOverride?.takeIf { it.isNotBlank() } ?: if (inCurrentQueue || isSameFolder) cur.folderName.ifBlank { track.bucketName } else track.bucketName
            val effectivePlaylistId = if ((inCurrentQueue || isSameFolder) && cur.playlistId != null) cur.playlistId else PlaylistEntity.folderPlaylistId(effectiveBucketId)
            val queue = when {
                inCurrentQueue -> cur.tracks
                !folderTracks.isNullOrEmpty() && folderTracks.any { it.uri == track.uri } -> {
                    if (isAudiobook && !effectiveBucketId.startsWith("abs:")) {
                        folderTracks.sortedWith { a, b -> AudiobookBookTimeline.naturalCompare(a.displayName, b.displayName) }
                    } else {
                        folderTracks
                    }
                }
                else -> listOf(track)
            }
            val orderedQueue = if (inCurrentQueue && cur.orderedTracks.isNotEmpty()) cur.orderedTracks else queue
            val idx = queue.indexOfFirst { it.uri == track.uri }.coerceAtLeast(0)
            if (!inCurrentQueue || playlistStore.getPlaylist(effectivePlaylistId) == null) {
                playlistStore.getOrSyncFolderPlaylist(effectiveBucketId, effectiveFolderName, orderedQueue.map { it.uri.toString() }, markActive = true)
            }
            val hybrid = ensurePlayer()
            if (!track.bucketId.startsWith("podcast:") && _state.value.skipSilenceEnabled) {
                hybrid.setSkipSilenceEnabled(false)
                _state.update { it.copy(skipSilenceEnabled = false) }
            }
            startOutputRouteMonitoring()
            if (RemoteStreamUri.isRemoteUriString(track.uri.toString())) ensureRemoteStreamRegistryReady?.invoke()
            crossfadeTriggeredForUri = null
            playLedgerTracker.onTrackStarted(track.uri.toString(), track.durationMs, startPosMs)
            onPlayLedgerEvent?.invoke(
                MusicLedgerEvent.NowPlayingStarted(
                    trackUri = track.uri.toString(), timestampMs = System.currentTimeMillis(), title = track.displayName,
                    artist = track.bucketName, durationMs = track.durationMs, extension = track.extension,
                    isAudiobookOrPodcast = isAudiobook || AudiobookshelfUriCodec.isAudiobookshelfAudioUri(track.uri.toString()) || track.bucketId.startsWith("podcast:"),
                    isHidden = track.uri.toString().startsWith("hidden:") || track.isHiddenFile
                )
            )
            _state.update {
                it.copy(
                    playlistId = effectivePlaylistId, bucketId = effectiveBucketId, folderName = effectiveFolderName,
                    isAudiobookMode = isAudiobook, isVideoAudioHandoff = false, isLiveRadio = false, isLiveRadioStoppedForDataSave = false,
                    activeRadioStationId = null, activeRadioStationName = null, activeRadioStreamTitle = null, activeRadioArtworkUrl = null, activeRadioBitrateKbps = null,
                    orderedTracks = orderedQueue, tracks = queue, currentIndex = idx, currentTrack = track,
                    playbackSpeed = effectiveSpeed, savedResumeTrackTitle = track.displayName, savedResumePositionMs = startPosMs, smartRewindNotice = smartRewindNotice
                )
            }
            if (rewindFromMs != null) {
                recordSeekHistoryExt(idx, rewindFromMs, idx, startPosMs, SeekHistoryReason.SMART_REWIND, track.displayName)
            }
            hybrid.load(uri = track.uri, extensionHint = track.extension, startPositionMs = startPosMs, autoPlay = true)
            hybrid.setPlaybackSpeed(effectiveSpeed)
            if (!isAudiobook && audioEffectsController.state.value.crossfadeDurationSec == 0 && queue.size > 1) {
                hybrid.syncGaplessUpcomingTracks(queue.map { it.uri to it.extension }, idx)
            }
            refreshActiveReplayGainOffset()
            SuiteMusicWidgetUpdater.requestUpdate(appContext)
            observeBookmarksFor(track.uri.toString())
            extractChaptersFor(track)
            buildAndBindTimelineExt(effectiveBucketId, effectiveFolderName, orderedQueue, idx, startPosMs)
            syncFaceDownSensorExt()
            if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) BackgroundAudioPlaybackService.ensureRunning(appContext)
            scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = false) }
        }
    }

    fun playRadioStation(station: RadioStationEntity, explicitPlayableUrl: String? = null) = playRadioStationExt(station, explicitPlayableUrl)
    fun playLiveDvrChaseStream(stagingFile: File, stationName: String) = playLiveDvrChaseStreamExt(stagingFile, stationName)

    fun play() {
        val cur = _state.value
        if (resumeStoppedLiveRadioIfNeededExt()) return
        val activeHybrid = player
        if (activeHybrid == null || activeHybrid.state.value.uri == null) { playOrResumeFolder(); return }
        if (cur.isAudiobookMode && !cur.isPlaying && cur.currentTrack != null) {
            scope.launch {
                val saved = progressStore.getProgress(cur.currentTrack.uri.toString())
                val rewind = progressStore.resolveResumePosition(cur.currentTrack.uri.toString())
                if (rewind.appliedSmartRewind) {
                    recordSeekHistoryExt(cur.currentIndex, saved?.positionMs ?: cur.positionMs, cur.currentIndex, rewind.resumePositionMs, SeekHistoryReason.SMART_REWIND)
                    activeHybrid.seekTo(rewind.resumePositionMs)
                    val secs = (rewind.rewindAmountMs / 1000L).coerceAtLeast(1L)
                    _state.update { it.copy(positionMs = rewind.resumePositionMs, smartRewindNotice = UiText.PluralResource(R.plurals.player_smart_rewind_notice, secs.toInt())) }
                }
                activeHybrid.playWithSmoothFade(audioEffectsController.state.value.smoothPauseResumeFade)
                if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) BackgroundAudioPlaybackService.ensureRunning(appContext)
            }
        } else {
            activeHybrid.playWithSmoothFade(audioEffectsController.state.value.smoothPauseResumeFade)
            if (settingsPreferences?.settingsState?.value?.backgroundAudioEnabled != false) BackgroundAudioPlaybackService.ensureRunning(appContext)
        }
    }

    fun pause() {
        if (pauseLiveRadioWithPolicyExt()) return
        player?.pauseWithSmoothFade(audioEffectsController.state.value.smoothPauseResumeFade)
        _state.update { it.copy(isPlaying = false) }
        audioEffectsController.setPlaybackActive(false)
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
        scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = true) }
    }

    fun togglePlayPause() { if (_state.value.isPlaying) pause() else play() }

    fun seekTo(positionMs: Long, reason: SeekHistoryReason = SeekHistoryReason.MANUAL_SEEK, label: String = "") {
        val cur = _state.value
        val clamped = positionMs.coerceAtLeast(0L)
        recordSeekHistoryExt(cur.currentIndex, cur.positionMs, cur.currentIndex, clamped, reason, label)
        seekToInternalWithoutHistory(clamped)
    }

    internal fun seekToInternalWithoutHistory(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        player?.seekTo(clamped)
        _state.update { cur ->
            val gPos = cur.activeBookTimeline?.trackToGlobalOffset(cur.currentIndex, clamped) ?: clamped
            cur.copy(positionMs = clamped, globalBookPositionMs = gPos, currentChapter = resolveChapterAt(cur.chapters, clamped), smartRewindNotice = null)
        }
        scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = !_state.value.isPlaying) }
    }

    fun seekGlobalBook(
        targetGlobalMs: Long,
        reason: SeekHistoryReason = SeekHistoryReason.MANUAL_SEEK,
        label: String = ""
    ) = seekGlobalBookExt(targetGlobalMs, reason, label)
    fun undoLastSeek() = undoLastSeekExt()
    fun jumpToSeekHistory(entry: SeekHistoryEntry) = jumpToSeekHistoryExt(entry)
    fun markCurrentBookFinished() = markCurrentBookStatusExt(AudiobookShelfStatus.FINISHED)
    fun resetCurrentBookToNew() = markCurrentBookStatusExt(AudiobookShelfStatus.NEW)
    fun clearBookStatusOverride() = markCurrentBookStatusExt(null)
    fun saveCharacterNote(name: String, roleOrNotes: String, timestampMs: Long, existingId: Long = 0L) = saveCharacterNoteExt(name, roleOrNotes, timestampMs, existingId)
    fun deleteCharacterNote(noteId: Long) = deleteCharacterNoteExt(noteId)

    fun seekBy(deltaMs: Long) {
        val cur = _state.value
        val maxDur = cur.durationMs.takeIf { it > 0L } ?: (cur.positionMs + deltaMs.coerceAtLeast(0L))
        seekTo((cur.positionMs + deltaMs).coerceIn(0L, maxDur.coerceAtLeast(0L)), SeekHistoryReason.SKIP_BUTTON)
    }

    fun skipBackAudiobook() = seekBy(PlaybackProgressStore.SKIP_BACK_MS)
    fun skipForwardAudiobook() = seekBy(PlaybackProgressStore.SKIP_FORWARD_MS)
    fun jumpToChapter(chapter: MediaChapter) = seekTo(chapter.startMs, SeekHistoryReason.CHAPTER_JUMP, chapter.title)
    fun jumpToBookmark(bookmark: AudiobookBookmarkEntity) = seekTo(bookmark.positionMs, SeekHistoryReason.BOOKMARK_JUMP, bookmark.label)

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
        player?.setPlaybackSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
        scope.launch(Dispatchers.IO) { persistCurrentStateSnapshot(markPausedNow = !_state.value.isPlaying) }
    }

    fun setPitchSemitones(semitones: Float) {
        val clamped = semitones.coerceIn(PlaybackPitchMath.MIN_SEMITONES, PlaybackPitchMath.MAX_SEMITONES)
        player?.setPitchSemitones(clamped)
        _state.update { it.copy(pitchSemitones = clamped) }
    }

    fun setTune432Hz(enabled: Boolean) {
        player?.setTune432Hz(enabled)
        _state.update { it.copy(tune432Hz = enabled) }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        player?.setSkipSilenceEnabled(enabled)
        _state.update { it.copy(skipSilenceEnabled = enabled) }
    }

    fun overrideCurrentChapters(chapters: List<MediaChapter>) {
        if (chapters.isEmpty()) return
        chapterExtractionJob?.cancel()
        _state.update { cur -> cur.copy(chapters = chapters, currentChapter = resolveChapterAt(chapters, cur.positionMs)) }
    }

    fun playCustomQueue(playlistId: String, queueName: String, tracks: List<GalleryMediaItem>, startIndex: Int = 0, shuffle: Boolean = false) = playCustomQueueExt(playlistId, queueName, tracks, startIndex, shuffle)
    fun playNext(tracksToInsert: List<GalleryMediaItem>, fallbackQueueName: String = "") = playNextExt(tracksToInsert, fallbackQueueName)
    fun addToQueue(tracksToAppend: List<GalleryMediaItem>, fallbackQueueName: String = "") = addToQueueExt(tracksToAppend, fallbackQueueName)
    fun skipNext() = skipNextExt()
    fun skipPrevious() = skipPreviousExt()
    fun toggleShuffle() = toggleShuffleExt()
    fun reshuffle() = reshuffleExt()
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = moveQueueItemExt(fromIndex, toIndex)
    fun saveCurrentQueueAsNamedPlaylist(name: String) = saveCurrentQueueAsNamedPlaylistExt(name)
    fun cycleRepeatMode() = cycleRepeatModeExt()
    fun addBookmark(customLabel: String = "") = addBookmarkExt(customLabel)
    fun deleteBookmark(bookmarkId: Long) = deleteBookmarkExt(bookmarkId)
    fun setSleepTimerMinutes(minutes: Int?) = setSleepTimerMinutesExt(minutes)
    fun setSleepTimerPreset(preset: SleepTimerPreset) = setSleepTimerPresetExt(preset)
    fun setSleepTimerFadeEnabled(enabled: Boolean) {
        _state.update { it.copy(sleepTimerFadeEnabled = enabled) }
        settingsPreferences?.let { scope.launch { it.setAudiobookSleepFadeOutEnabled(enabled) } }
    }
    fun setSleepTimerChimeEnabled(enabled: Boolean) {
        _state.update { it.copy(sleepTimerChimeEnabled = enabled) }
        settingsPreferences?.let { scope.launch { it.setAudiobookSleepChimeEnabled(enabled) } }
    }
    fun setShakeToExtendEnabled(enabled: Boolean) {
        _state.update { it.copy(shakeToExtendEnabled = enabled) }
        syncSleepShakeSensorExt()
        settingsPreferences?.let { scope.launch { it.setAudiobookShakeToExtendEnabled(enabled) } }
    }
    fun setFaceDownAutoPauseEnabled(enabled: Boolean) {
        _state.update { it.copy(faceDownAutoPauseEnabled = enabled) }
        syncFaceDownSensorExt()
        settingsPreferences?.let { scope.launch { it.setAudiobookFaceDownPauseEnabled(enabled) } }
    }
    fun setFaceDownAutoResumeEnabled(enabled: Boolean) {
        _state.update { it.copy(faceDownAutoResumeEnabled = enabled) }
        syncFaceDownSensorExt()
        settingsPreferences?.let { scope.launch { it.setAudiobookFaceDownAutoResumeEnabled(enabled) } }
    }
    fun setAudioLevelingMode(mode: AudioLevelingMode) = audioEffectsController.setLevelingMode(mode)
    fun setVoiceFocusMode(mode: VoiceFocusMode) = audioEffectsController.setVoiceFocusMode(mode)
    fun dismissSmartRewindNotice() { _state.update { it.copy(smartRewindNotice = null) } }

    fun stopSession() {
        val currentState = _state.value
        sleepTimerJob?.cancel(); sleepTimerJob = null
        bookmarksObserverJob?.cancel(); bookmarksObserverJob = null
        characterNotesJob?.cancel(); characterNotesJob = null
        chapterExtractionJob?.cancel(); chapterExtractionJob = null
        persistenceTickerJob?.cancel(); persistenceTickerJob = null
        positionPollJob?.cancel(); positionPollJob = null
        playerObserverJob?.cancel(); playerObserverJob = null
        sensorBridge.unregisterAll()
        val capturedPosMs = runCatching { player?.currentPositionMs() }.getOrNull() ?: currentState.positionMs
        player?.setVolumeGain(1f)
        if (currentState.currentTrack != null && !currentState.isLiveRadio) {
            scope.launch(Dispatchers.IO) {
                persistStateSnapshot(currentState, markPausedNow = true, capturedPositionMs = capturedPosMs)
            }
        }
        fftSpectrumTap?.setEnabled(false)
        stopOutputRouteMonitoring()
        audioEffectsController.setPlaybackActive(false)
        audioEffectsController.detachFromAudioSession()
        playLedgerTracker.reset()
        player?.release(); player = null
        BackgroundAudioPlaybackService.stopBackgroundPlayback(appContext)
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
        _state.update { it.copy(isPlaying = false, isBuffering = false, sleepTimerRemainingMs = null, sleepTimerPreset = SleepTimerPreset.OFF) }
    }

    fun dismissMiniPlayer() {
        stopSession()
        trackCatalogByUri.clear()
        seekHistoryStack.clear()
        _state.update {
            it.copy(
                currentTrack = null, isVideoAudioHandoff = false, isLiveRadio = false, isLiveRadioStoppedForDataSave = false,
                activeRadioStationId = null, activeRadioStationName = null, activeRadioStreamTitle = null, activeRadioArtworkUrl = null, activeRadioBitrateKbps = null,
                chapters = emptyList(), currentChapter = null, bookmarks = emptyList(), smartRewindNotice = null,
                activeBookTimeline = null, activeCharacterNotes = emptyList(), seekHistory = emptyList(), canUndoSeek = false
            )
        }
    }

    internal fun applyUpdatedPlaylistRecord(record: PlaylistRecord) {
        val cur = _state.value
        val lookup = buildMap<String, GalleryMediaItem> {
            cur.orderedTracks.forEach { put(it.uri.toString(), it) }
            cur.tracks.forEach { put(it.uri.toString(), it) }
            putAll(trackCatalogByUri)
        }
        val resolvedActive = record.activeTrackUris.mapNotNull { lookup[it] }
        val resolvedOrdered = record.orderedTrackUris.mapNotNull { lookup[it] }
        _state.update {
            it.copy(
                playlistId = record.playlistId, orderedTracks = resolvedOrdered.ifEmpty { it.orderedTracks },
                tracks = resolvedActive.ifEmpty { it.tracks },
                currentIndex = record.currentTrackIndex.coerceIn(0, (resolvedActive.size - 1).coerceAtLeast(0)),
                shuffleEnabled = record.isShuffled, repeatMode = record.repeatMode
            )
        }
    }

    private fun observeBookmarksFor(mediaUri: String) {
        bookmarksObserverJob?.cancel()
        bookmarksObserverJob = scope.launch { progressStore.observeBookmarks(mediaUri).collect { list -> _state.update { it.copy(bookmarks = list) } } }
    }

    private fun extractChaptersFor(track: GalleryMediaItem) {
        chapterExtractionJob?.cancel()
        _state.update { it.copy(chapters = emptyList(), currentChapter = null) }
        chapterExtractionJob = scope.launch {
            val chapters = ChapterExtractor.extractChapters(appContext, track.uri, track.extension, track.durationMs)
            _state.update { cur -> if (cur.currentTrack?.uri == track.uri) cur.copy(chapters = chapters, currentChapter = resolveChapterAt(chapters, cur.positionMs)) else cur }
        }
    }

    private fun resolveChapterAt(chapters: List<MediaChapter>, positionMs: Long): MediaChapter? =
        if (chapters.isEmpty()) null else chapters.lastOrNull { positionMs >= it.startMs } ?: chapters.firstOrNull()

    private fun resolveNextTrackIndex(cur: FolderAudioSessionState): Int? =
        if (cur.tracks.isEmpty()) null else when (cur.repeatMode) {
            PlaylistEntity.REPEAT_ONE -> cur.currentIndex
            PlaylistEntity.REPEAT_OFF -> (cur.currentIndex + 1).takeIf { it < cur.tracks.size }
            else -> if (cur.currentIndex + 1 < cur.tracks.size) cur.currentIndex + 1 else 0
        }

    private fun handleGaplessTransition(newIdx: Int, newUriStr: String?) {
        val cur = _state.value
        val resolvedIdx = if (newUriStr != null) cur.tracks.indexOfFirst { it.uri.toString() == newUriStr }.takeIf { it >= 0 } ?: newIdx else newIdx
        val nextTrack = cur.tracks.getOrNull(resolvedIdx) ?: return
        cur.currentTrack?.uri?.toString()?.let { prevUri ->
            if (playLedgerTracker.onTrackCompletedNaturally(cur.durationMs)) {
                onPlayLedgerEvent?.invoke(MusicLedgerEvent.Played(prevUri, System.currentTimeMillis(), playLedgerTracker.currentAccumulatedPlayedMs()))
            }
        }
        crossfadeTriggeredForUri = null
        playLedgerTracker.onTrackStarted(nextTrack.uri.toString(), nextTrack.durationMs, 0L)
        onPlayLedgerEvent?.invoke(MusicLedgerEvent.NowPlayingStarted(nextTrack.uri.toString(), System.currentTimeMillis()))
        _state.update { it.copy(currentIndex = resolvedIdx, currentTrack = nextTrack, positionMs = 0L, durationMs = nextTrack.durationMs) }
        refreshActiveReplayGainOffset()
        SuiteMusicWidgetUpdater.requestUpdate(appContext)
    }

    private fun refreshActiveReplayGainOffset() {
        val cur = _state.value
        val track = cur.currentTrack ?: return
        val fx = audioEffectsController.state.value
        if (fx.replayGainMode == ReplayGainMode.OFF) { audioEffectsController.setActiveReplayGainOffsetDb(0f); return }
        val provider = replayGainProvider ?: return
        val isAlbumContext = !cur.shuffleEnabled && (cur.playlistId?.startsWith("album:") == true || cur.tracks.map { it.bucketId }.distinct().size == 1)
        scope.launch(Dispatchers.IO) {
            val (gains, peaks) = runCatching { provider(track.uri.toString()) }.getOrDefault((null to null) to (null to null))
            val offset = ReplayGainCalculator.resolveEffectiveGainDb(
                fx.replayGainMode, isAlbumContext, gains.first, gains.second, peaks.first, peaks.second,
                if (fx.eqEnabled) fx.preampDb else 0f, fx.replayGainPreventClipping
            )
            audioEffectsController.setActiveReplayGainOffsetDb(offset)
        }
    }

    private fun handleTrackCompleted() {
        val cur = _state.value
        if (cur.tracks.isEmpty()) return
        cur.currentTrack?.uri?.toString()?.let { uri ->
            if (playLedgerTracker.onTrackCompletedNaturally(cur.durationMs)) {
                onPlayLedgerEvent?.invoke(MusicLedgerEvent.Played(uri, System.currentTimeMillis()))
            }
        }
        when (cur.repeatMode) {
            PlaylistEntity.REPEAT_ONE -> playTrackAt(cur.currentIndex, startPositionMs = 0L)
            PlaylistEntity.REPEAT_OFF -> if (cur.currentIndex < cur.tracks.lastIndex) playTrackAt(cur.currentIndex + 1, startPositionMs = 0L)
            else -> playTrackAt(if (cur.currentIndex + 1 < cur.tracks.size) cur.currentIndex + 1 else 0, startPositionMs = 0L)
        }
    }

    internal suspend fun persistCurrentStateSnapshot(markPausedNow: Boolean, capturedPositionMs: Long? = null) =
        persistStateSnapshot(_state.value, markPausedNow, capturedPositionMs)

    private suspend fun persistStateSnapshot(
        stateSnapshot: FolderAudioSessionState,
        markPausedNow: Boolean,
        capturedPositionMs: Long? = null
    ) {
        val track = stateSnapshot.currentTrack ?: return
        if (stateSnapshot.isLiveRadio) return
        val trackUriStr = track.uri.toString()
        if (trackUriStr.contains("cryptomator_", ignoreCase = true)) return
        val livePosMs = (capturedPositionMs ?: runCatching {
            withContext(Dispatchers.Main.immediate) { player?.currentPositionMs() }
        }.getOrNull() ?: stateSnapshot.positionMs).coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        runCatching {
            VideoAudioProgressSync.recordProgress(
                progressStore = progressStore,
                mediaUri = trackUriStr,
                bucketId = stateSnapshot.bucketId ?: track.bucketId,
                title = track.displayName,
                positionMs = livePosMs,
                durationMs = stateSnapshot.durationMs.coerceAtLeast(0L),
                playbackSpeed = stateSnapshot.playbackSpeed,
                isAudiobookMode = stateSnapshot.isAudiobookMode,
                markPausedNow = markPausedNow,
                nowEpochMs = now
            )
            stateSnapshot.playlistId?.let { pid ->
                playlistStore.updatePlaybackCursor(pid, stateSnapshot.currentIndex, livePosMs, stateSnapshot.repeatMode, setAsActiveQueue = true)
            }
            syncTimelineProgressInRoomExt(stateSnapshot.copy(positionMs = livePosMs), now)
        }
    }

    fun release() {
        sleepTimerJob?.cancel(); bookmarksObserverJob?.cancel(); characterNotesJob?.cancel()
        chapterExtractionJob?.cancel(); persistenceTickerJob?.cancel(); positionPollJob?.cancel(); playerObserverJob?.cancel()
        sensorBridge.unregisterAll()
        fftSpectrumTap?.setEnabled(false); stopOutputRouteMonitoring()
        audioEffectsController.setPlaybackActive(false); audioEffectsController.release()
        playLedgerTracker.reset()
        player?.setVolumeGain(1f); player?.release(); player = null
    }

    companion object {
        fun buildRestoredSessionState(current: FolderAudioSessionState, record: PlaylistRecord, resolved: List<GalleryMediaItem>, uriOf: (GalleryMediaItem) -> String = { it.uri.toString() }): FolderAudioSessionState? {
            if (resolved.isEmpty()) return null
            val byUri = resolved.associateBy(uriOf)
            val ordered = record.orderedTrackUris.mapNotNull { byUri[it] }.ifEmpty { resolved }
            val active = record.activeTrackUris.mapNotNull { byUri[it] }.ifEmpty { resolved }
            val restoredIdx = record.currentTrackIndex.coerceIn(0, active.lastIndex)
            val activeTrack = active[restoredIdx]
            return current.copy(
                bucketId = record.sourceFolderId ?: activeTrack.bucketId, playlistId = record.playlistId, folderName = record.name.ifBlank { activeTrack.bucketName },
                orderedTracks = ordered, tracks = active, currentIndex = restoredIdx, currentTrack = activeTrack,
                positionMs = record.currentPositionMs.coerceAtLeast(0L), durationMs = activeTrack.durationMs.coerceAtLeast(0L),
                shuffleEnabled = record.isShuffled, repeatMode = record.repeatMode, isPlaying = false
            )
        }
    }
}
