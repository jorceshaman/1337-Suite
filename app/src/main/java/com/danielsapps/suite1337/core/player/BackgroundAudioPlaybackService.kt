package com.danielsapps.suite1337.core.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.music.auto.AutoBrowseIds
import com.danielsapps.suite1337.core.music.auto.AutoBrowseTreeEngine
import com.danielsapps.suite1337.core.music.auto.AutoCabinButtonAction
import com.danielsapps.suite1337.core.music.auto.AutoCabinButtonSpec
import com.danielsapps.suite1337.core.music.auto.AutoCabinControlsPlanner
import com.danielsapps.suite1337.core.music.auto.toMedia3Item
import com.danielsapps.suite1337.core.music.service.AutoLibraryRuntimeBridge
import com.danielsapps.suite1337.core.music.service.AutoVoiceSearchQuery
import com.danielsapps.suite1337.core.music.service.HybridMediaSessionPlayer
import com.danielsapps.suite1337.core.radio.dvr.LiveDvrRequest
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.danielsapps.suite1337.core.navigation.AudioSurfaceKind
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter
import com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget

/**
 * Browseable Media3 [MediaLibraryService] exposing lock-screen, Quick Panel, and **Android Auto**
 * 5-tab browsing (*For You*, *Music*, *Videos (Audio)*, *Audiobooks & Podcasts*, *Live Radio*),
 * voice search (`onSearch`/`onGetSearchResult`/`MEDIA_PLAY_FROM_SEARCH`), cold-start playback
 * resumption, zero-video-decoder `audioOnlyMode`, Car/Bluetooth DSP auto-profile, and context-aware
 * cabin `CommandButton`s.
 */
@OptIn(UnstableApi::class)
class BackgroundAudioPlaybackService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sessionPlayer: HybridMediaSessionPlayer? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var stateSyncJob: Job? = null
    private var headsetRouter: HeadsetButtonGestureRouter? = null
    private val connectedControllerPackages = ConcurrentHashMap.newKeySet<String>()
    private val carControllerPackages = ConcurrentHashMap.newKeySet<String>()

    private val container get() = (application as VideoEditorApplication).container
    private val sessionController: FolderAudioSessionController
        get() = container.folderAudioSessionController
    private val readerAloudController get() = container.liveReaderAloudController

    override fun onCreate() {
        super.onCreate()
        val adapter = HybridMediaSessionPlayer(
            sessionLooper = Looper.getMainLooper(),
            controller = sessionController,
            readerAloudProvider = { if (container.isLiveReaderAloudInitialized) readerAloudController else null },
            context = this,
            fallbackAppName = getString(R.string.app_name_short),
            connectedPackagesProvider = { connectedControllerPackages.toSet() }
        )
        sessionPlayer = adapter

        headsetRouter = HeadsetButtonGestureRouter(
            onSinglePress = { sessionController.togglePlayPause() },
            onAction = ::dispatchHeadsetAction,
            mappingProvider = {
                val s = container.appSettingsPreferences.settingsState.value
                HeadsetButtonMapping(
                    doublePress = HeadsetButtonAction.fromName(s.musicHeadsetDoubleAction, HeadsetButtonAction.NEXT_TRACK),
                    triplePress = HeadsetButtonAction.fromName(s.musicHeadsetTripleAction, HeadsetButtonAction.PREVIOUS_TRACK),
                    longPress = HeadsetButtonAction.fromName(s.musicHeadsetLongAction, HeadsetButtonAction.TOGGLE_FAVORITE)
                )
            }
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, adapter, libraryCallback)
            .setId("1337_universal_audio_session")
            .setSessionActivity(buildCurrentSessionActivityPendingIntent())
            .setCustomLayout(buildCabinCommandButtons())
            .build()

        stateSyncJob = serviceScope.launch {
            launch {
                sessionController.state.collect {
                    adapter.notifyControllerStateChanged()
                    mediaLibrarySession?.setSessionActivity(buildCurrentSessionActivityPendingIntent())
                    mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
                    SuiteMusicWidgetUpdater.requestUpdate(this@BackgroundAudioPlaybackService)
                }
            }
            launch {
                container.playbackAudioEffectsController.state.collect {
                    mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
                }
            }
            launch {
                container.appSettingsPreferences.settingsFlow.collect {
                    mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
                }
            }
            launch {
                readerAloudController.state.collect { adapter.notifyControllerStateChanged() }
            }
        }
    }

    private fun buildCabinCommandButtons(): List<CommandButton> {
        val s = sessionController.state.value
        val fx = container.playbackAudioEffectsController.state.value
        val settings = container.appSettingsPreferences.settingsState.value
        val ctx = AutoCabinControlsPlanner.resolveContext(s)
        val isFav = if (s.isLiveRadio) {
            false
        } else {
            s.currentTrack?.uri?.toString()?.let { it in settings.favoriteUris } == true
        }
        val isRecordingDvr = s.isLiveRadio && s.activeRadioStationId != null &&
            container.isLiveStreamDvrManagerInitialized &&
            container.liveStreamDvrManager.activeSessions.value.values.any { it.stationId == s.activeRadioStationId }

        return AutoCabinControlsPlanner.planButtons(
            context = ctx,
            shuffleEnabled = s.shuffleEnabled,
            repeatMode = s.repeatMode,
            isCurrentFavorite = isFav,
            isRadioRecordingDvr = isRecordingDvr,
            playbackSpeed = s.playbackSpeed,
            voiceFocusMode = fx.voiceFocusMode
        ).map(::toMedia3CommandButton)
    }

    private fun toMedia3CommandButton(spec: AutoCabinButtonSpec): CommandButton {
        val iconAndTitle: Pair<Int, String> = when (spec.action) {
            AutoCabinButtonAction.TOGGLE_SHUFFLE ->
                (if (spec.isActive) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF) to
                    getString(if (spec.isActive) R.string.auto_cmd_shuffle_on else R.string.auto_cmd_shuffle_off)
            AutoCabinButtonAction.CYCLE_REPEAT ->
                (if (spec.repeatMode == "ONE") CommandButton.ICON_REPEAT_ONE else if (spec.isActive) CommandButton.ICON_REPEAT_ALL else CommandButton.ICON_REPEAT_OFF) to
                    getString(R.string.auto_cmd_repeat)
            AutoCabinButtonAction.TOGGLE_FAVORITE ->
                (if (spec.isActive) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED) to
                    getString(R.string.auto_cmd_favorite)
            AutoCabinButtonAction.TOGGLE_RADIO_FAVORITE ->
                (if (spec.isActive) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED) to
                    getString(R.string.auto_cmd_favorite_station)
            AutoCabinButtonAction.TOGGLE_RADIO_DVR ->
                (if (spec.isActive) CommandButton.ICON_STOP else CommandButton.ICON_RADIO) to
                    getString(if (spec.isActive) R.string.auto_cmd_record_dvr_stop else R.string.auto_cmd_record_dvr_start)
            AutoCabinButtonAction.REWIND_15S ->
                CommandButton.ICON_SKIP_BACK_15 to getString(R.string.auto_cmd_rewind_15s)
            AutoCabinButtonAction.FAST_FORWARD_30S ->
                CommandButton.ICON_SKIP_FORWARD_30 to getString(R.string.auto_cmd_ffwd_30s)
            AutoCabinButtonAction.CYCLE_SPEED ->
                CommandButton.ICON_PLAYBACK_SPEED to getString(R.string.auto_cmd_speed_cycle, "%.2g".format(spec.speedLabel ?: 1.0f))
            AutoCabinButtonAction.TOGGLE_CABIN_VOICE_FOCUS ->
                (if (spec.isActive) CommandButton.ICON_SIGNAL else CommandButton.ICON_SETTINGS) to
                    getString(if (spec.isActive) R.string.auto_cmd_cabin_voice_focus_on else R.string.auto_cmd_cabin_voice_focus_off)
        }
        val (icon, title) = iconAndTitle
        return CommandButton.Builder(icon)
            .setDisplayName(title)
            .setSessionCommand(SessionCommand(spec.action.sessionCommandId, Bundle.EMPTY))
            .build()
    }

    private fun dispatchHeadsetAction(action: HeadsetButtonAction) {
        when (action) {
            HeadsetButtonAction.NEXT_TRACK -> sessionController.skipNext()
            HeadsetButtonAction.PREVIOUS_TRACK -> sessionController.skipPrevious()
            HeadsetButtonAction.FAST_FORWARD_30S -> sessionController.skipForwardAudiobook()
            HeadsetButtonAction.REWIND_15S -> sessionController.skipBackAudiobook()
            HeadsetButtonAction.TOGGLE_FAVORITE -> toggleCurrentFavorite()
            HeadsetButtonAction.ADD_BOOKMARK -> sessionController.addBookmark()
            HeadsetButtonAction.CYCLE_REPEAT -> sessionController.cycleRepeatMode()
            HeadsetButtonAction.TOGGLE_SHUFFLE -> sessionController.toggleShuffle()
            HeadsetButtonAction.CYCLE_EQ_PRESET -> container.playbackAudioEffectsController.cycleNextGenrePreset()
            HeadsetButtonAction.NONE -> Unit
        }
    }

    private fun toggleCurrentFavorite() {
        val track = sessionController.state.value.currentTrack ?: return
        serviceScope.launch {
            val uri = track.uri.toString()
            val isFav = uri in container.appSettingsPreferences.settingsState.value.favoriteUris
            container.musicCatalogRepository.setTrackFavorite(uri, !isFav)
            SuiteMusicWidgetUpdater.requestUpdate(this@BackgroundAudioPlaybackService)
            mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
        }
    }

    private fun toggleRadioDvrRecording() {
        val s = sessionController.state.value
        val stationId = s.activeRadioStationId ?: return
        val streamUrl = s.currentTrack?.uri?.toString() ?: return
        val dvr = container.liveStreamDvrManager
        val active = dvr.activeSessions.value.values.firstOrNull { it.stationId == stationId }
        if (active != null) {
            dvr.stopRecording(active.jobId)
        } else {
            dvr.startRecording(
                LiveDvrRequest(
                    stationId = stationId,
                    stationName = s.activeRadioStationName.orEmpty().ifBlank { s.folderName },
                    streamUrl = streamUrl,
                    containerExt = s.currentTrack?.extension ?: "mp3",
                    isHlsOrVideoStream = streamUrl.contains(".m3u8", ignoreCase = true)
                )
            )
        }
        mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
    }

    private fun isCarControllerPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("gearhead") || lower.contains("android.auto") || lower.contains("car.app") || lower.contains("automotive")
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            connectedControllerPackages.add(controller.packageName)
            if (isCarControllerPackage(controller.packageName)) {
                carControllerPackages.add(controller.packageName)
                val autoVoice = container.appSettingsPreferences.settingsState.value.autoVoiceFocusInCar
                container.playbackAudioEffectsController.onAndroidAutoConnectionChanged(true, autoVoice)
            }
            val cmdBuilder = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            AutoCabinButtonAction.entries.forEach { cmdBuilder.add(SessionCommand(it.sessionCommandId, Bundle.EMPTY)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmdBuilder.build())
                .build()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            connectedControllerPackages.remove(controller.packageName)
            if (carControllerPackages.remove(controller.packageName) && carControllerPackages.isEmpty()) {
                container.playbackAudioEffectsController.onAndroidAutoConnectionChanged(false, false)
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (AutoCabinButtonAction.entries.firstOrNull { it.sessionCommandId == customCommand.customAction }) {
                AutoCabinButtonAction.TOGGLE_SHUFFLE -> sessionController.toggleShuffle()
                AutoCabinButtonAction.CYCLE_REPEAT -> sessionController.cycleRepeatMode()
                AutoCabinButtonAction.TOGGLE_FAVORITE -> toggleCurrentFavorite()
                AutoCabinButtonAction.TOGGLE_RADIO_FAVORITE -> {
                    val sid = sessionController.state.value.activeRadioStationId
                    if (sid != null) {
                        serviceScope.launch(Dispatchers.IO) {
                            val st = container.appDatabase.internetRadioDao().getStationById(sid) ?: return@launch
                            container.internetRadioRepository.toggleFavorite(st)
                            serviceScope.launch(Dispatchers.Main.immediate) {
                                mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
                            }
                        }
                    }
                }
                AutoCabinButtonAction.TOGGLE_RADIO_DVR -> toggleRadioDvrRecording()
                AutoCabinButtonAction.REWIND_15S -> sessionController.skipBackAudiobook()
                AutoCabinButtonAction.FAST_FORWARD_30S -> sessionController.skipForwardAudiobook()
                AutoCabinButtonAction.CYCLE_SPEED -> {
                    val next = AutoCabinControlsPlanner.nextCarPlaybackSpeed(sessionController.state.value.playbackSpeed)
                    sessionController.setPlaybackSpeed(next)
                }
                AutoCabinButtonAction.TOGGLE_CABIN_VOICE_FOCUS -> {
                    val fx = container.playbackAudioEffectsController
                    val nextMode = if (fx.state.value.voiceFocusMode == VoiceFocusMode.VOICE_FOCUS) {
                        VoiceFocusMode.OFF
                    } else VoiceFocusMode.VOICE_FOCUS
                    fx.setVoiceFocusMode(nextMode)
                }
                null -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            mediaLibrarySession?.setCustomLayout(buildCabinCommandButtons())
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent
        ): Boolean {
            @Suppress("DEPRECATION")
            val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            if (event != null && headsetRouter?.handleKeyEvent(event) == true) return true
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val settings = container.appSettingsPreferences.settingsState.value
            if (!AutoBrowseTreeEngine.isAnyCarFeatureVisible(settings)) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            }
            val rootSpec = AutoBrowseTreeEngine.buildRootNode(AutoLibraryRuntimeBridge.loadStrings(this@BackgroundAudioPlaybackService))
            val rootItem = rootSpec.toMedia3Item()
            val extras = Bundle().apply {
                params?.extras?.let(::putAll)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, LibraryParams.Builder().setExtras(extras).build()))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                val list = runCatching {
                    val settings = container.appSettingsPreferences.awaitLoadedSettings()
                    val (snap, unlocked, vaults) = AutoLibraryRuntimeBridge.loadSnapshot(this@BackgroundAudioPlaybackService, container, settings)
                    val normalizedParent = if (parentId == LEGACY_NODE_ROOT) AutoBrowseIds.NODE_ROOT else parentId
                    val specs = AutoBrowseTreeEngine.getChildren(
                        parentId = normalizedParent,
                        snapshot = snap,
                        settings = settings,
                        isPrivacyUnlocked = unlocked,
                        unlockedVaultIds = vaults,
                        strings = AutoLibraryRuntimeBridge.loadStrings(this@BackgroundAudioPlaybackService),
                        checkDiskNomedia = true
                    )
                    specs.map { spec ->
                        spec.toMedia3Item { src, kind, bId ->
                            AutoLibraryRuntimeBridge.convertArtUri(this@BackgroundAudioPlaybackService, { connectedControllerPackages.toSet() }, src, kind, bId)
                        }
                    }
                }.getOrDefault(emptyList())
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(list), params))
            }
            return future
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch(Dispatchers.IO) {
                val settings = container.appSettingsPreferences.awaitLoadedSettings()
                val (snap, unlocked, vaults) = AutoLibraryRuntimeBridge.loadSnapshot(this@BackgroundAudioPlaybackService, container, settings)
                val res = AutoLibraryRuntimeBridge.resolveAndDispatchVoiceQuery(
                    this@BackgroundAudioPlaybackService,
                    container,
                    sessionController,
                    AutoVoiceSearchQuery(rawQuery = mediaId.substringAfterLast('/').substringAfter(':'))
                ) { connectedControllerPackages.toSet() }
                val match = res.browseResults.firstOrNull { it.mediaId == mediaId }
                if (match != null) {
                    future.set(LibraryResult.ofItem(match.toMedia3Item { src, kind, bId ->
                        AutoLibraryRuntimeBridge.convertArtUri(this@BackgroundAudioPlaybackService, { connectedControllerPackages.toSet() }, src, kind, bId)
                    }, null))
                } else {
                    val directTrack = snap.musicTracks.firstOrNull { "${AutoBrowseIds.PREFIX_TRACK}${it.trackUri}" == mediaId || it.trackUri == mediaId }
                    if (directTrack != null) {
                        val node = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_FAVORITES, snap.copy(musicTracks = listOf(directTrack)), settings.copy(favoriteUris = setOf(directTrack.trackUri)), unlocked, vaults).firstOrNull()
                        if (node != null) {
                            future.set(LibraryResult.ofItem(node.toMedia3Item { src, kind, bId ->
                                AutoLibraryRuntimeBridge.convertArtUri(this@BackgroundAudioPlaybackService, { connectedControllerPackages.toSet() }, src, kind, bId)
                            }, null))
                            return@launch
                        }
                    }
                    future.set(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                }
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    AutoLibraryRuntimeBridge.resolveAndDispatchVoiceQuery(
                        this@BackgroundAudioPlaybackService, container, sessionController,
                        AutoVoiceSearchQuery(rawQuery = query)
                    ) { connectedControllerPackages.toSet() }
                }.getOrNull()
                withContext(Dispatchers.Main.immediate) {
                    runCatching {
                        session.notifySearchResultChanged(browser, query, res?.browseResults?.size ?: 0, params)
                    }
                }
                future.set(LibraryResult.ofVoid(params))
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                val items = runCatching {
                    AutoLibraryRuntimeBridge.resolveAndDispatchVoiceQuery(
                        this@BackgroundAudioPlaybackService, container, sessionController,
                        AutoVoiceSearchQuery(rawQuery = query)
                    ) { connectedControllerPackages.toSet() }.browseResults.map { spec ->
                        spec.toMedia3Item { src, kind, bId ->
                            AutoLibraryRuntimeBridge.convertArtUri(this@BackgroundAudioPlaybackService, { connectedControllerPackages.toSet() }, src, kind, bId)
                        }
                    }
                }.getOrDefault(emptyList())
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
            }
            return future
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val future = SettableFuture.create<MutableList<MediaItem>>()
            serviceScope.launch(Dispatchers.IO) {
                val (items, _, _) = AutoLibraryRuntimeBridge.resolvePlayableSelection(
                    this@BackgroundAudioPlaybackService, container, sessionController, mediaItems, 0, 0L
                )
                future.set(items.toMutableList())
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch(Dispatchers.IO) {
                val (items, idx, pos) = AutoLibraryRuntimeBridge.resolvePlayableSelection(
                    this@BackgroundAudioPlaybackService, container, sessionController, mediaItems, startIndex, startPositionMs
                )
                future.set(MediaSession.MediaItemsWithStartPosition(items, idx, pos))
            }
            return future
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch(Dispatchers.IO) {
                val resolved = runCatching {
                    AutoLibraryRuntimeBridge.resolveColdResumption(
                        this@BackgroundAudioPlaybackService, container, sessionController
                    )
                }.getOrNull()
                if (resolved == null || resolved.first.isEmpty()) {
                    future.set(MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L))
                } else {
                    future.set(MediaSession.MediaItemsWithStartPosition(resolved.first, resolved.second, resolved.third))
                }
            }
            return future
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true) {
            ensurePreparingForegroundNotification()
        }
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_SYNC_SESSION -> {
                sessionPlayer?.notifyControllerStateChanged()
                if (!sessionController.state.value.hasActiveSession) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
            ACTION_PLAY_FROM_SEARCH -> {
                val q = AutoVoiceSearchQuery(
                    rawQuery = intent.getStringExtra(SearchManager.QUERY).orEmpty(),
                    mediaFocus = intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS),
                    artist = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST),
                    album = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM),
                    title = intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE),
                    genre = intent.getStringExtra(MediaStore.EXTRA_MEDIA_GENRE),
                    playlist = intent.getStringExtra(MediaStore.EXTRA_MEDIA_PLAYLIST)
                )
                serviceScope.launch(Dispatchers.IO) {
                    val res = AutoLibraryRuntimeBridge.resolveAndDispatchVoiceQuery(
                        this@BackgroundAudioPlaybackService, container, sessionController, q
                    ) { connectedControllerPackages.toSet() }
                    AutoLibraryRuntimeBridge.dispatchPlaybackMatch(
                        this@BackgroundAudioPlaybackService, container, sessionController, res.primaryMatch
                    )
                }
            }
            ACTION_PLAY_URI -> {
                val uriStr = intent.getStringExtra(EXTRA_MEDIA_URI)
                val title = intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty()
                    .ifBlank { getString(R.string.player_bg_default_title) }
                val startPosMs = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L).coerceAtLeast(0L)
                if (!uriStr.isNullOrBlank()) {
                    val uri = Uri.parse(uriStr)
                    val ext = title.substringAfterLast('.', "").ifBlank { uri.lastPathSegment?.substringAfterLast('.', "").orEmpty() }
                    val spec = MediaFormatRegistry.fromExtension(ext)
                    val syntheticItem = GalleryMediaItem(
                        id = "bg:$uri", mediaStoreId = null, uri = uri, displayName = title,
                        mimeType = spec?.canonicalMime ?: "audio/*", extension = ext.ifBlank { "mp3" },
                        sizeBytes = 0L, width = 0, height = 0, durationMs = 0L,
                        dateModifiedSec = System.currentTimeMillis() / 1000L, dateTakenMs = System.currentTimeMillis(),
                        bucketId = "background_audio", bucketName = getString(R.string.player_now_playing_label),
                        relativePath = "", isVideo = false, mediaFamily = spec?.family ?: MediaFamily.AUDIO
                    )
                    sessionController.playTrack(syntheticItem, explicitStartPositionMs = startPosMs, applySavedResume = false)
                }
            }
            ACTION_STOP -> {
                sessionController.pause()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        runCatching { mediaLibrarySession }.getOrNull()

    private fun buildCurrentSessionActivityPendingIntent(): android.app.PendingIntent {
        val s = sessionController.state.value
        val surface = when {
            s.isLiveRadio -> AudioSurfaceKind.LIVE_RADIO
            s.isVideoAudioHandoff || s.currentTrack?.isVideo == true -> AudioSurfaceKind.VIDEO
            else -> AudioSurfaceKind.AUDIO_OR_AUDIOBOOK
        }
        val trackUriStr = s.currentTrack?.uri?.toString().orEmpty()
        val requiresUnlock = s.currentTrack?.isHiddenFile == true || trackUriStr.startsWith("hidden:")
        return NotificationDeepLinkRouter.buildPendingIntent(
            context = this,
            target = NotificationDeepLinkTarget.ActiveAudioPlayer(
                playerSurface = surface,
                requiresPrivacyUnlock = requiresUnlock
            )
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!sessionController.state.value.isPlaying) stopSelf()
    }

    override fun onDestroy() {
        if (carControllerPackages.isNotEmpty()) {
            container.playbackAudioEffectsController.onAndroidAutoConnectionChanged(false, false)
            carControllerPackages.clear()
        }
        connectedControllerPackages.clear()
        headsetRouter?.release()
        headsetRouter = null
        stateSyncJob?.cancel()
        serviceScope.cancel()
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        sessionPlayer = null
        super.onDestroy()
    }

    private fun ensurePreparingForegroundNotification() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(PREPARING_CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(PREPARING_CHANNEL_ID, getString(R.string.audio_notification_channel_name), NotificationManager.IMPORTANCE_LOW)
                        .apply { setShowBadge(false) }
                )
            }
            val trackTitle = sessionController.state.value.currentTrack?.displayName
                ?.substringBeforeLast('.')?.ifBlank { null }
                ?: getString(R.string.player_preparing_playback)
            val notification: Notification = NotificationCompat.Builder(this, PREPARING_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(trackTitle)
                .setContentText(getString(R.string.app_name_short))
                .setContentIntent(buildCurrentSessionActivityPendingIntent())
                .setOngoing(true)
                .setSilent(true)
                .build()
            ServiceCompat.startForeground(this, PREPARING_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }
    }

    companion object {
        const val ACTION_SYNC_SESSION = "com.danielsapps.suite1337.action.BG_AUDIO_SYNC"
        const val ACTION_PLAY_URI = "com.danielsapps.suite1337.action.BG_AUDIO_PLAY"
        const val ACTION_PLAY_FROM_SEARCH = "com.danielsapps.suite1337.action.BG_AUDIO_PLAY_FROM_SEARCH"
        const val ACTION_STOP = "com.danielsapps.suite1337.action.BG_AUDIO_STOP"
        const val EXTRA_MEDIA_URI = "extra_media_uri"
        const val EXTRA_MEDIA_TITLE = "extra_media_title"
        const val EXTRA_START_POSITION_MS = "extra_start_position_ms"
        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_as_foreground"
        private const val PREPARING_CHANNEL_ID = "suite1337_audio_playback"
        private const val PREPARING_NOTIFICATION_ID = 41337
        private const val LEGACY_NODE_ROOT = "root"
        const val CMD_TOGGLE_FAVORITE = "com.danielsapps.suite1337.cmd.TOGGLE_FAVORITE"

        private fun startServiceSafely(context: Context, intent: Intent) {
            val startedNormal = runCatching { context.startService(intent); true }.getOrDefault(false)
            if (!startedNormal) {
                intent.putExtra(EXTRA_STARTED_AS_FOREGROUND, true)
                runCatching { ContextCompat.startForegroundService(context, intent) }
            }
        }

        fun ensureRunning(context: Context) {
            startServiceSafely(context, Intent(context, BackgroundAudioPlaybackService::class.java).apply {
                action = ACTION_SYNC_SESSION
            })
        }

        fun playFromVoiceSearchIntent(context: Context, sourceIntent: Intent) {
            val forward = Intent(context, BackgroundAudioPlaybackService::class.java).apply {
                action = ACTION_PLAY_FROM_SEARCH
                sourceIntent.extras?.let(::putExtras)
            }
            startServiceSafely(context, forward)
        }

        fun startBackgroundPlayback(context: Context, uri: Uri, title: String, positionMs: Long = 0L) {
            startServiceSafely(context, Intent(context, BackgroundAudioPlaybackService::class.java).apply {
                action = ACTION_PLAY_URI
                putExtra(EXTRA_MEDIA_URI, uri.toString())
                putExtra(EXTRA_MEDIA_TITLE, title)
                putExtra(EXTRA_START_POSITION_MS, positionMs)
            })
        }

        fun stopBackgroundPlayback(context: Context) {
            runCatching {
                context.startService(Intent(context, BackgroundAudioPlaybackService::class.java).apply { action = ACTION_STOP })
            }
        }
    }
}
