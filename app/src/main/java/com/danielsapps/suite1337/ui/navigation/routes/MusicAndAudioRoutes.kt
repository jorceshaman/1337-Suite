package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkAutoGateEffect
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.music.smartplaylist.SmartPlaylistViewModel
import com.danielsapps.suite1337.ui.music.smartplaylist.SmartPlaylistsScreen
import com.danielsapps.suite1337.ui.music.surface.MusicSurfaceMode
import com.danielsapps.suite1337.ui.music.surface.MusicSurfaceScreen
import com.danielsapps.suite1337.ui.music.surface.MusicSurfaceViewModel
import com.danielsapps.suite1337.ui.player.MediaPlayerScreen
import com.danielsapps.suite1337.ui.player.MediaPlayerViewModel
import com.danielsapps.suite1337.ui.power.TracksAudioSyncScreen
import com.danielsapps.suite1337.ui.power.TracksAudioSyncViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.ui.navigation.*

/**
 * Playback destinations: universal player, music surface, library servers, podcasts, playlists and audio tools.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.musicAndAudioRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    resources: Resources,
    navScope: CoroutineScope,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    showMiniPlayer: Boolean,
    openRepair: (Uri?) -> Unit,
    activeSmartShareUrisState: MutableState<List<Uri>>
) {
    var activeSmartShareUris by activeSmartShareUrisState

    // Lossless Track Stripper & Audio Sync Shifter
    composable(
        route = AppRoutes.TRACKS_AUDIO_SYNC,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val parsedUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val vm: TracksAudioSyncViewModel = viewModel(
            factory = TracksAudioSyncViewModel.factory(
                mediaEngine = container.mediaEngine,
                inspector = container.mediaInspector,
                storage = container.scopedMediaStorage,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync
            )
        )
        TracksAudioSyncScreen(
            viewModel = vm,
            initialUri = parsedUri,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.MUSIC_SURFACE,
        arguments = listOf(
            navArgument("mode") {
                type = NavType.StringType
                nullable = true
                defaultValue = MusicSurfaceMode.SURFACE_2D.name
            }
        )
    ) { entry ->
        val modeArg = entry.arguments?.getString("mode")
        val initialMode = MusicSurfaceMode.fromArg(modeArg)
        val context = LocalContext.current
        val musicVm: MusicSurfaceViewModel = viewModel(
            factory = MusicSurfaceViewModel.factory(
                context = context,
                musicCatalogRepository = container.musicCatalogRepository,
                audioSessionController = container.folderAudioSessionController,
                audioEffectsController = container.playbackAudioEffectsController,
                settingsPreferences = container.appSettingsPreferences,
                initialMode = initialMode,
                navidromeOfflineCacheManager = container.navidromeOfflineCacheManager,
                navidromeApiClient = container.navidromeApiClient
            )
        )
        val smartVm: SmartPlaylistViewModel = viewModel(
            factory = SmartPlaylistViewModel.factory(
                context = context,
                musicLibraryDao = container.appDatabase.musicLibraryDao(),
                musicCatalogRepository = container.musicCatalogRepository,
                audioSessionController = container.folderAudioSessionController,
                exportDestinationManager = container.exportDestinationManager
            )
        )
        val musicRemoteConfigs by container.serverConfigRepository.configsFlow
            .collectAsStateWithLifecycle()
        val lbPendingCount by container.listenBrainzScrobbleManager.observePendingCount()
            .collectAsStateWithLifecycle(initialValue = 0)
        MusicSurfaceScreen(
            viewModel = musicVm,
            smartPlaylistViewModel = smartVm,
            localImageLoader = container.wideFormatImageLoader,
            remoteImageLoader = container.remoteImageLoader,
            activeRemoteServices = activeConfiguredRemoteServices,
            fftSpectrumTap = container.lazyFftSpectrumTap,
            audioTagRepository = container.audioTagRepository,
            coverArtGrabberClient = container.coverArtGrabberClient,
            onRegisterLodTrimCallback = container::registerSurfaceLodTrimCallback,
            onUnregisterLodTrimCallback = container::unregisterSurfaceLodTrimCallback,
            hasMiniPlayerAboveSystemBar = showMiniPlayer,
            onBack = { navController.popBackStack() },
            onOpenNavidromeMusic = if (settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC) &&
                RemoteServiceId.NAVIDROME in activeConfiguredRemoteServices
            ) {
                { navController.navigate(AppRoutes.navidromeMusicRoute("LIBRARY")) }
            } else null,
            onOpenServerSettings = { navController.navigate(AppRoutes.SETTINGS) },
            listenBrainzConfig = musicRemoteConfigs[RemoteServiceId.LISTENBRAINZ]
                ?: com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig(RemoteServiceId.LISTENBRAINZ),
            listenBrainzPendingCount = lbPendingCount,
            onSaveAndValidateListenBrainz = { cfg ->
                navScope.launch {
                    container.serverConfigRepository.saveConfig(cfg)
                    if (cfg.isEnabled && cfg.hasAnyEndpoint) {
                        container.twoTierEndpointResolver.resolve(RemoteServiceId.LISTENBRAINZ, configOverride = cfg)
                    } else {
                        container.twoTierEndpointResolver.clearState(RemoteServiceId.LISTENBRAINZ)
                    }
                    if (cfg.isEnabled && cfg.apiKeyOrToken.isNotBlank()) {
                        runCatching { container.listenBrainzScrobbleManager.validateToken(cfg) }
                            .onSuccess { user ->
                                if (!user.isNullOrBlank()) {
                                    container.serverConfigRepository.saveConfig(cfg.copy(username = user))
                                }
                            }
                    }
                }
            },
            onFlushListenBrainzPending = {
                navScope.launch {
                    runCatching { container.listenBrainzScrobbleManager.flushPendingQueue() }
                }
            },
            onDisconnectListenBrainz = {
                navScope.launch {
                    container.serverConfigRepository.clearCredentials(RemoteServiceId.LISTENBRAINZ)
                    container.twoTierEndpointResolver.clearState(RemoteServiceId.LISTENBRAINZ)
                }
            }
        )
    }

    composable(
        route = AppRoutes.AUDIOBOOKSHELF,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = "IN_PROGRESS"
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = com.danielsapps.suite1337.ui.remote.audiobookshelf.AudiobookshelfTab.fromArg(tabArg)
        val absVm: com.danielsapps.suite1337.ui.remote.audiobookshelf.AudiobookshelfBrowserViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.remote.audiobookshelf.AudiobookshelfBrowserViewModel.factory(
                apiClient = container.audiobookshelfApiClient,
                syncManager = container.audiobookshelfSessionSyncManager,
                offlineCacheManager = container.audiobookshelfOfflineCacheManager,
                progressStore = container.playbackProgressStore,
                configRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                audioSessionController = container.folderAudioSessionController,
                initialTab = initialTab
            )
        )
        val absConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val absUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(absConfigs[RemoteServiceId.AUDIOBOOKSHELF])
        LocalNetworkAutoGateEffect(requiresLan = absUsesLan, key = AppRoutes.AUDIOBOOKSHELF) {
            absVm.refreshAll()
        }
        com.danielsapps.suite1337.ui.remote.audiobookshelf.AudiobookshelfBrowserScreen(
            viewModel = absVm,
            remoteImageLoader = container.remoteImageLoader,
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.PODCASTS,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = "SHOWS"
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = com.danielsapps.suite1337.ui.music.podcasts.PodcastsTab.fromArg(tabArg)
        val podVm: com.danielsapps.suite1337.ui.music.podcasts.PodcastsViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.music.podcasts.PodcastsViewModel.factory(
                context = context,
                repository = container.podcastRepository,
                feedClient = container.podcastFeedClient,
                gpodderSyncEngine = container.gpodderSyncEngine,
                configRepository = container.serverConfigRepository,
                settingsPreferences = container.appSettingsPreferences,
                exportDestinationManager = container.exportDestinationManager,
                audioSessionController = container.folderAudioSessionController,
                initialTab = initialTab
            )
        )
        com.danielsapps.suite1337.ui.music.podcasts.PodcastsScreen(
            viewModel = podVm,
            remoteImageLoader = container.remoteImageLoader,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.LISTENING_STATS,
        arguments = listOf(
            navArgument("range") {
                type = NavType.StringType
                nullable = true
                defaultValue = "DAYS_30"
            }
        )
    ) { entry ->
        val rangeArg = entry.arguments?.getString("range")
        val initialRange = com.danielsapps.suite1337.core.music.stats.StatsTimeRange.fromArg(rangeArg)
        val statsVm: com.danielsapps.suite1337.ui.music.stats.ListeningStatsViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.music.stats.ListeningStatsViewModel.factory(
                context = context,
                sessionLogDao = container.appDatabase.playbackSessionLogDao(),
                musicLibraryDao = container.appDatabase.musicLibraryDao(),
                scrobbleManager = container.listenBrainzScrobbleManager,
                configRepository = container.serverConfigRepository,
                storage = container.scopedMediaStorage,
                audioSessionController = container.folderAudioSessionController,
                initialRange = initialRange
            )
        )
        com.danielsapps.suite1337.ui.music.stats.ListeningStatsScreen(
            viewModel = statsVm,
            onShareWrappedCard = { uri -> activeSmartShareUris = listOf(uri) },
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.NAVIDROME_MUSIC,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = "LIBRARY"
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = com.danielsapps.suite1337.ui.remote.navidrome.NavidromeTab.fromArg(tabArg)
        val ndVm: com.danielsapps.suite1337.ui.remote.navidrome.NavidromeBrowserViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.remote.navidrome.NavidromeBrowserViewModel.factory(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                apiClient = container.navidromeApiClient,
                syncEngine = container.navidromeSyncEngine,
                interactionSyncManager = container.navidromeInteractionSyncManager,
                offlineCacheManager = container.navidromeOfflineCacheManager,
                navidromeDao = container.appDatabase.navidromeDao(),
                musicLibraryDao = container.appDatabase.musicLibraryDao(),
                audioSessionController = container.folderAudioSessionController,
                initialTab = initialTab
            )
        )
        val ndConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val ndUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(ndConfigs[RemoteServiceId.NAVIDROME])
        LocalNetworkAutoGateEffect(requiresLan = ndUsesLan, key = AppRoutes.NAVIDROME_MUSIC) {
            ndVm.refreshActiveTab()
        }
        com.danielsapps.suite1337.ui.remote.navidrome.NavidromeBrowserScreen(
            viewModel = ndVm,
            remoteImageLoader = container.remoteImageLoader,
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenMusicSurface = {
                navController.navigate(AppRoutes.musicSurfaceRoute(MusicSurfaceMode.SURFACE_2D))
            },
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.JELLYFIN_VIDEO_TV,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = "HOME"
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = com.danielsapps.suite1337.ui.remote.jellyfin.JellyfinTab.fromArg(tabArg)
        val jfVm: com.danielsapps.suite1337.ui.remote.jellyfin.JellyfinBrowserViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.remote.jellyfin.JellyfinBrowserViewModel.factory(
                context = context,
                apiClient = container.jellyfinApiClient,
                offlineManager = container.jellyfinOfflineDownloadManager,
                progressSyncManager = container.jellyfinProgressSyncManager,
                streamFactory = container.jellyfinMedia3StreamFactory,
                configRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                settingsPreferences = container.appSettingsPreferences,
                initialTab = initialTab
            )
        )
        val jfConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val jfUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(jfConfigs[RemoteServiceId.JELLYFIN])
        LocalNetworkAutoGateEffect(requiresLan = jfUsesLan, key = AppRoutes.JELLYFIN_VIDEO_TV) {
            jfVm.refreshAll()
        }
        if (settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)) {
            val jfPlayerState by jfVm.hybridPlayer.state.collectAsStateWithLifecycle()
            val jfBoosterState by container.volumeBoosterEngine.state.collectAsStateWithLifecycle()
            com.danielsapps.suite1337.ui.music.booster.VolumeBoosterSessionBinder(
                engine = container.volumeBoosterEngine,
                sourceTag = "jellyfin_player",
                audioSessionId = jfPlayerState.audioSessionId,
                isPlaying = jfPlayerState.isPlaying,
                isVideo = true
            )
            androidx.compose.runtime.LaunchedEffect(
                jfBoosterState.levelerMode,
                jfBoosterState.config.levelerStrengthPercent,
                jfBoosterState.config.voiceClarityLift,
                jfBoosterState.config.autoEnableLevelerForInAppVideos,
                jfBoosterState.hardwareDpFailedForInApp
            ) {
                val effMode = container.volumeBoosterEngine.resolveEffectiveInAppLevelerMode(isVideoPlayback = true)
                jfVm.hybridPlayer.setLiveLevelerConfig(
                    com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig(
                        mode = effMode,
                        strengthPercent = jfBoosterState.config.levelerStrengthPercent,
                        voiceClarityLift = jfBoosterState.config.voiceClarityLift
                    ),
                    hardwareDpActive = effMode != com.danielsapps.suite1337.core.media.booster.LiveLevelerMode.OFF &&
                        !jfBoosterState.hardwareDpFailedForInApp
                )
            }
        }
        com.danielsapps.suite1337.ui.remote.jellyfin.JellyfinBrowserScreen(
            viewModel = jfVm,
            remoteImageLoader = container.remoteImageLoader,
            dlnaCastController = container.dlnaCastSessionController,
            showCastButton = settings.isFeatureVisible(AppFeature.DLNA_CASTING),
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onBack = { navController.popBackStack() },
            onPlayAsBackgroundAudio = { title, subtitle, uri, positionMs, _ ->
                val handoffItem = GalleryMediaItem(
                    id = "jf:$uri",
                    mediaStoreId = null,
                    uri = uri,
                    displayName = title,
                    mimeType = "video/mp4",
                    extension = "mp4",
                    sizeBytes = 0L,
                    width = 0,
                    height = 0,
                    durationMs = 0L,
                    dateModifiedSec = 0L,
                    dateTakenMs = 0L,
                    bucketId = "jellyfin",
                    bucketName = subtitle.ifBlank { resources.getString(R.string.drawer_item_jellyfin_video_tv) },
                    relativePath = "",
                    isVideo = true
                )
                container.folderAudioSessionController.handoffVideoAsBackgroundAudio(
                    item = handoffItem,
                    resumePositionMs = positionMs,
                    sourceLabel = subtitle
                )
            }
        )
    }

    composable(
        route = AppRoutes.SMART_PLAYLISTS,
        arguments = listOf(
            navArgument("playlistId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawId = entry.arguments?.getString("playlistId")
        val decodedId = NavArgCodec.decodeOrNull(rawId)
        val context = LocalContext.current
        val smartVm: SmartPlaylistViewModel = viewModel(
            factory = SmartPlaylistViewModel.factory(
                context = context,
                musicLibraryDao = container.appDatabase.musicLibraryDao(),
                musicCatalogRepository = container.musicCatalogRepository,
                audioSessionController = container.folderAudioSessionController,
                exportDestinationManager = container.exportDestinationManager,
                initialPlaylistId = decodedId
            )
        )
        SmartPlaylistsScreen(
            viewModel = smartVm,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.MEDIA_PLAYER,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val parsedUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val context = LocalContext.current
        val vm: MediaPlayerViewModel = viewModel(
            factory = MediaPlayerViewModel.factory(
                context = context,
                inspector = container.mediaInspector,
                storage = container.scopedMediaStorage,
                soundFontPathProvider = {
                    container.appSettingsPreferences.settingsState.value.midiSoundFontPath
                },
                initialEnginePreference = settings.defaultPlayerEngine,
                mountRegistryProvider = { container.mountRegistry }
            )
        )
        if (settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)) {
            val mpState by vm.playerState.collectAsStateWithLifecycle()
            val mpBoosterState by container.volumeBoosterEngine.state.collectAsStateWithLifecycle()
            val mpIsVideo = mpState.videoWidth > 0 && mpState.videoHeight > 0
            com.danielsapps.suite1337.ui.music.booster.VolumeBoosterSessionBinder(
                engine = container.volumeBoosterEngine,
                sourceTag = "universal_player",
                audioSessionId = mpState.audioSessionId,
                isPlaying = mpState.isPlaying,
                isVideo = mpIsVideo
            )
            androidx.compose.runtime.LaunchedEffect(
                mpIsVideo,
                mpBoosterState.levelerMode,
                mpBoosterState.config.levelerStrengthPercent,
                mpBoosterState.config.voiceClarityLift,
                mpBoosterState.config.autoEnableLevelerForInAppVideos,
                mpBoosterState.hardwareDpFailedForInApp
            ) {
                val effMode = container.volumeBoosterEngine.resolveEffectiveInAppLevelerMode(isVideoPlayback = mpIsVideo)
                vm.player.setLiveLevelerConfig(
                    com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig(
                        mode = effMode,
                        strengthPercent = mpBoosterState.config.levelerStrengthPercent,
                        voiceClarityLift = mpBoosterState.config.voiceClarityLift
                    ),
                    hardwareDpActive = effMode != com.danielsapps.suite1337.core.media.booster.LiveLevelerMode.OFF &&
                        !mpBoosterState.hardwareDpFailedForInApp
                )
            }
        }
        MediaPlayerScreen(
            viewModel = vm,
            initialUri = parsedUri,
            settings = settings,
            onInspectUri = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { uri -> navController.navigate(AppRoutes.inspectorRoute(uri)) }
            } else null,
            onTryRepairUri = if (settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) openRepair else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.INTERNET_RADIO,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = "FAVORITES"
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val radioVm: com.danielsapps.suite1337.ui.radio.InternetRadioViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.radio.InternetRadioViewModel.factory(
                context = context,
                repository = container.internetRadioRepository,
                browserClient = container.radioBrowserClient,
                radioDao = container.appDatabase.internetRadioDao(),
                audioSessionController = container.folderAudioSessionController,
                dataUsageTracker = container.radioDataUsageTracker,
                dvrManager = container.liveStreamDvrManager,
                scheduleCoordinator = container.radioScheduleCoordinator,
                alarmCoordinator = container.radioAlarmCoordinator,
                settingsPreferences = container.appSettingsPreferences,
                exportDestinationManager = container.exportDestinationManager,
                volumeBoosterEngine = if (settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)) container.volumeBoosterEngine else null,
                initialTabName = tabArg
            )
        )
        com.danielsapps.suite1337.ui.radio.InternetRadioScreen(
            viewModel = radioVm,
            remoteImageLoader = container.remoteImageLoader,
            dlnaCastController = container.dlnaCastSessionController,
            unifiedCastController = container.unifiedCastSessionController,
            onOpenQueue = { navController.navigate(AppRoutes.TRANSFERS_QUEUE) },
            onOpenVolumeBooster = if (settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)) {
                { navController.navigate(AppRoutes.VOLUME_BOOSTER) { launchSingleTop = true } }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(route = AppRoutes.VOLUME_BOOSTER) {
        com.danielsapps.suite1337.ui.music.booster.VolumeBoosterScreen(
            engine = container.volumeBoosterEngine,
            onBack = { navController.popBackStack() }
        )
    }

    composable(route = AppRoutes.SMART_AUDIOBOOKS) {
        val audiobookVm: com.danielsapps.suite1337.ui.audiobook.AudiobookLibraryViewModel = viewModel(
            factory = com.danielsapps.suite1337.ui.audiobook.AudiobookLibraryViewModel.factory(
                audiobookDao = container.appDatabase.audiobookDao(),
                audioSessionController = container.folderAudioSessionController
            )
        )
        com.danielsapps.suite1337.ui.audiobook.AudiobookLibraryScreen(
            viewModel = audiobookVm,
            onOpenNowPlaying = { navController.navigate(AppRoutes.musicSurfaceRoute(MusicSurfaceMode.SURFACE_2D)) },
            onBrowseFolders = { navController.navigate(AppRoutes.explorerRoute("", "")) },
            onBack = { navController.popBackStack() }
        )
    }
}
