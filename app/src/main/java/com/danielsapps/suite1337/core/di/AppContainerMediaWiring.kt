package com.danielsapps.suite1337.core.di

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaHealthScanner
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.MediaUriMigrationCoordinator
import com.danielsapps.suite1337.core.gallery.OfflineMediaSearchEngine
import com.danielsapps.suite1337.core.gallery.OfflinePlacesClusterer
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.RoomFolderRulesStore
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.gallery.places.NonDestructivePhotoGeotagger
import com.danielsapps.suite1337.core.gallery.places.OfflineGeoNamesReverseGeocoder
import com.danielsapps.suite1337.core.media.FfmpegEngine
import com.danielsapps.suite1337.core.media.FullGplFfmpegDelegate
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.Media3Engine
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.media.MotionPhotoExtractor
import com.danielsapps.suite1337.core.media.NativeImageEngine
import com.danielsapps.suite1337.core.media.UnfinalizedMp4Recoverer
import com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor
import com.danielsapps.suite1337.core.media.dsp.EqPresetSerializer
import com.danielsapps.suite1337.core.media.photo.CollageRenderer
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.PhotoStitchSplitProcessor
import com.danielsapps.suite1337.core.media.photo.SvgAndAnimatedFrameProcessor
import com.danielsapps.suite1337.core.media.photo.WatermarkBorderProcessor
import com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.dsp.ParametricEqAndBs2bAudioProcessor
import com.danielsapps.suite1337.core.music.dsp.ParametricEqMath
import com.danielsapps.suite1337.core.music.dsp.UsbDacBitPerfectController
import com.danielsapps.suite1337.core.music.library.AudioTagHeaderProbe
import com.danielsapps.suite1337.core.music.library.MusicCatalogRepository
import com.danielsapps.suite1337.core.music.library.MusicLedgerEvent
import com.danielsapps.suite1337.core.music.library.toGalleryMediaItem
import com.danielsapps.suite1337.core.music.lyrics.LyricsRepository
import com.danielsapps.suite1337.core.music.stats.ListenBrainzPayloadCodec
import com.danielsapps.suite1337.core.music.stats.ListenSubmissionTrack
import com.danielsapps.suite1337.core.music.tags.AudioTagRepository
import com.danielsapps.suite1337.core.music.tags.CoverArtGrabberClient
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.player.PlaylistStore
import com.danielsapps.suite1337.core.player.ReplayGainMode
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.share.IncomingShareBatch
import com.danielsapps.suite1337.core.share.IncomingShareRouter
import com.danielsapps.suite1337.core.share.ShareDispatcher
import com.danielsapps.suite1337.core.share.SmartShareOptimizer
import com.danielsapps.suite1337.core.storage.StorageCacheAnalyzer
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.raw.RawDevelopEngine
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackSessionLogEntity
import com.danielsapps.suite1337.data.presets.PresetRepository
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import coil3.ImageLoader
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class AppContainerMediaWiring(
    private val appContext: Context,
    private val maintenanceScope: CoroutineScope,
    private val host: AppContainer,
    private val passiveAudioSessionFlow: MutableStateFlow<FolderAudioSessionState>,
    private val passiveIncomingShareBatchFlow: MutableStateFlow<IncomingShareBatch?>
) {
    val wideFormatImageLoaderLazy = lazy { WideFormatImageLoader.create(context = appContext) }
    val wideFormatImageLoader: ImageLoader get() = wideFormatImageLoaderLazy.value
    val isWideFormatImageLoaderInitialized: Boolean get() = wideFormatImageLoaderLazy.isInitialized()

    val remoteImageLoaderLazy = lazy {
        WideFormatImageLoader.create(
            context = appContext,
            immichApiClient = host.immichApiClient,
            jellyfinApiClient = host.jellyfinApiClient,
            navidromeApiClient = host.navidromeApiClient,
            audiobookshelfApiClient = host.audiobookshelfApiClient,
            podcastFeedClient = host.podcastFeedClient,
            radioFaviconUserAgentProvider = { host.radioUserAgent },
            nextcloudOcsClient = host.remoteStorageCoordinator.nextcloudOcsClient,
            remoteStorageCoordinator = host.remoteStorageCoordinator,
            paperlessNgxApiClient = host.paperlessNgxApiClient,
            opdsCatalogClient = host.opdsCatalogClient,
            diskCacheDirName = WideFormatImageLoader.REMOTE_DISK_CACHE_DIR_NAME,
            sharedMemoryCache = { wideFormatImageLoader.memoryCache }
        )
    }
    val remoteImageLoader: ImageLoader get() = remoteImageLoaderLazy.value
    val isRemoteImageLoaderInitialized: Boolean get() = remoteImageLoaderLazy.isInitialized()

    val explorerThumbnailImageLoaderLazy = lazy {
        ImageLoader.Builder(appContext)
            .coroutineContext(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
            .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
            .memoryCache {
                wideFormatImageLoader.memoryCache
                    ?: coil3.memory.MemoryCache.Builder()
                        .maxSizePercent(appContext, 0.25)
                        .build()
            }
            .components {
                add(com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailKeyer())
                add(
                    com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailCoilFetcher.Factory(
                        context = appContext,
                        mirroredStore = host.remoteStorageCoordinator.mirroredThumbDbStore,
                        remoteStorageCoordinator = host.remoteStorageCoordinator,
                        isExplorerShowThumbnailsEnabled = {
                            host.appSettingsPreferences.settingsState.value.explorerShowThumbnails
                        }
                    )
                )
                add(com.danielsapps.suite1337.core.remote.RemoteExplorerCoilKeyer())
                add(com.danielsapps.suite1337.core.remote.RemoteExplorerCoilFetcher.Factory(host.remoteStorageCoordinator))
                add(
                    com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewKeyer()
                )
                add(
                    com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewFetcher.Factory(
                        host.remoteStorageCoordinator.nextcloudOcsClient
                    )
                )
                add(coil3.gif.AnimatedImageDecoder.Factory())
                add(coil3.svg.SvgDecoder.Factory())
                add(coil3.video.VideoFrameDecoder.Factory())
                add(com.awxkee.jxlcoder.coil.AnimatedJxlDecoder.Factory())
                add(com.t8rin.tiff_coder.coil.TiffDecoder.Factory())
                add(com.t8rin.raw_coder.coil.RawDecoder.Factory())
                add(com.t8rin.psd.coil.PsdDecoder.Factory())
                add(com.t8rin.qoi_coder.coil.QoiDecoder.Factory())
            }
            .build()
    }
    val explorerThumbnailImageLoader: ImageLoader get() = explorerThumbnailImageLoaderLazy.value
    val isExplorerThumbnailImageLoaderInitialized: Boolean get() = explorerThumbnailImageLoaderLazy.isInitialized()

    val folderMediaClassifier: FolderMediaClassifier by lazy { FolderMediaClassifier(appContext) }
    val galleryFilterPreferences: GalleryFilterPreferences by lazy { GalleryFilterPreferences(host.appSettingsPreferences) }

    val mediaStoreRepository: MediaStoreRepository by lazy {
        MediaStoreRepository(
            context = appContext,
            preferences = galleryFilterPreferences,
            appSettingsPreferences = host.appSettingsPreferences,
            folderMediaClassifier = folderMediaClassifier,
            privacyLockManager = host.privacyLockManager,
            folderSummaryCache = com.danielsapps.suite1337.core.gallery.GalleryFolderSummaryCache(
                java.io.File(appContext.filesDir, com.danielsapps.suite1337.core.gallery.GalleryFolderSummaryCache.DEFAULT_FILE_NAME)
            ),
            onEvictStaleUri = { uri, filePath ->
                if (wideFormatImageLoaderLazy.isInitialized()) {
                    WideFormatImageLoader.evictStaleMedia(wideFormatImageLoader, appContext, uri, filePath)
                }
            }
        )
    }

    val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository by lazy {
        AppContainerLanGalleryWiring.createLanGalleryRepository(appContext, host, maintenanceScope)
    }

    val incomingShareRouter: IncomingShareRouter by lazy {
        IncomingShareRouter(
            context = appContext,
            storage = host.scopedMediaStorage,
            exportDestinationManager = host.exportDestinationManager
        ).also { router ->
            maintenanceScope.launch { router.incomingBatch.collect { passiveIncomingShareBatchFlow.value = it } }
        }
    }

    val galleryFileOperations: GalleryFileOperations by lazy { GalleryFileOperations(appContext) }

    val mediaUriMigrationCoordinator: MediaUriMigrationCoordinator by lazy {
        MediaUriMigrationCoordinator(
            favoriteMediaDao = host.appDatabase.favoriteMediaDao(),
            mediaTagDao = host.appDatabase.mediaTagDao(),
            metadataCacheDao = host.appDatabase.mediaMetadataCacheDao(),
            playbackProgressDao = host.appDatabase.playbackProgressDao(),
            audiobookBookmarkDao = host.appDatabase.audiobookBookmarkDao(),
            mediaClipEmbeddingDao = host.appDatabase.mediaClipEmbeddingDao(),
            videoTranscriptIndexDao = host.appDatabase.videoTranscriptIndexDao()
        )
    }

    val transferNotificationController: TransferProgressNotificationController by lazy {
        TransferProgressNotificationController(
            context = appContext,
            fgsQuotaTracker = host.foregroundServiceQuotaTracker
        )
    }

    val editConversionNotificationController: com.danielsapps.suite1337.core.worker.EditConversionNotificationController by lazy {
        com.danielsapps.suite1337.core.worker.EditConversionNotificationController(
            context = appContext
        )
    }

    val fileTransferManager: FileTransferManager by lazy {
        FileTransferManager(
            context = appContext,
            fallbackOps = galleryFileOperations,
            mountRegistryProvider = { host.mountRegistry },
            uriMigrationCoordinatorProvider = { mediaUriMigrationCoordinator },
            onEvictStaleUri = { uri, filePath ->
                if (wideFormatImageLoaderLazy.isInitialized()) {
                    WideFormatImageLoader.evictStaleMedia(wideFormatImageLoader, appContext, uri, filePath)
                }
                if (!filePath.isNullOrBlank() && host.isRemoteStorageCoordinatorInitialized) {
                    maintenanceScope.launch {
                        com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper
                            .pruneDeletedLocalPaths(host.remoteStorageCoordinator.mirroredThumbDbStore, listOf(filePath))
                    }
                }
            },
            onRefreshHiddenMedia = { mediaStoreRepository.refresh() },
            notificationController = transferNotificationController,
            unifiedTransferRegistry = host.unifiedTransferRegistry
        )
    }

    val playlistStore: PlaylistStore by lazy { PlaylistStore(playlistDao = host.appDatabase.playlistDao()) }

    val playbackProgressStore: PlaybackProgressStore by lazy {
        PlaybackProgressStore(
            progressDao = host.appDatabase.playbackProgressDao(),
            bookmarkDao = host.appDatabase.audiobookBookmarkDao()
        )
    }

    val channelBalanceAndGainAudioProcessor: ChannelBalanceAndGainAudioProcessor by lazy { ChannelBalanceAndGainAudioProcessor() }
    val parametricEqAndBs2bAudioProcessor: ParametricEqAndBs2bAudioProcessor by lazy { ParametricEqAndBs2bAudioProcessor() }
    val usbDacBitPerfectController: UsbDacBitPerfectController by lazy { UsbDacBitPerfectController(appContext) }

    val playbackAudioEffectsController: PlaybackAudioEffectsController by lazy {
        PlaybackAudioEffectsController(
            channelProcessor = channelBalanceAndGainAudioProcessor,
            peqAndBs2bProcessor = parametricEqAndBs2bAudioProcessor,
            usbDacController = usbDacBitPerfectController,
            onPersistDspState = { fx ->
                maintenanceScope.launch {
                    runCatching {
                        host.appSettingsPreferences.saveMusicDspState(
                            userPresetsJson = EqPresetSerializer.serializeUserPresets(fx.userPresets),
                            outputProfilesJson = EqPresetSerializer.serializeOutputProfiles(fx.outputProfiles),
                            autoOutputProfilesEnabled = fx.autoOutputProfilesEnabled,
                            perBtDeviceProfiles = fx.perBluetoothDeviceProfiles,
                            replayGainMode = fx.replayGainMode.name,
                            replayGainPreventClipping = fx.replayGainPreventClipping,
                            softLimiterEnabled = fx.softLimiterEnabled,
                            crossfadeSeconds = fx.crossfadeDurationSec,
                            smoothPauseResumeFade = fx.smoothPauseResumeFade,
                            peqEnabled = fx.peqEnabled,
                            peqBandsJson = ParametricEqMath.serializeBands(fx.peqBands),
                            peqPreampDb = fx.peqPreampDb,
                            bs2bPreset = fx.bs2bPreset.name,
                            bs2bCutoffHz = fx.bs2bCutoffHz,
                            bs2bFeedDb = fx.bs2bFeedDb,
                            bitPerfectUsbDacEnabled = fx.bitPerfectUsbDacEnabled
                        )
                    }
                }
            },
            onSessionPlaybackChanged = { sessionId, isPlaying ->
                host.radioAndCast.onPlaybackAudioSessionChanged(sessionId, isPlaying)
            }
        ).also { ctrl ->
            maintenanceScope.launch {
                val s = runCatching { host.appSettingsPreferences.awaitLoadedSettings() }
                    .getOrDefault(host.appSettingsPreferences.settingsState.value)
                ctrl.hydratePersistedState(
                    userPresets = EqPresetSerializer.deserializeUserPresets(s.musicEqUserPresetsJson),
                    outputProfiles = EqPresetSerializer.deserializeOutputProfiles(s.musicDspOutputProfilesJson),
                    autoOutputProfilesEnabled = s.musicAutoOutputProfilesEnabled,
                    perBluetoothDeviceProfiles = s.musicPerBtDeviceProfiles,
                    replayGainMode = runCatching { ReplayGainMode.valueOf(s.musicReplayGainMode) }.getOrDefault(ReplayGainMode.OFF),
                    replayGainPreventClipping = s.musicReplayGainPreventClipping,
                    softLimiterEnabled = s.musicSoftLimiterEnabled,
                    crossfadeDurationSec = s.musicCrossfadeSeconds,
                    smoothPauseResumeFade = s.musicSmoothPauseResumeFade,
                    peqEnabled = s.musicPeqEnabled,
                    peqBands = ParametricEqMath.deserializeBands(s.musicPeqBandsJson),
                    peqPreampDb = s.musicPeqPreampDb,
                    bs2bPreset = runCatching { Bs2bCrossfeedPreset.valueOf(s.musicBs2bPreset) }.getOrDefault(Bs2bCrossfeedPreset.OFF),
                    bs2bCutoffHz = s.musicBs2bCutoffHz,
                    bs2bFeedDb = s.musicBs2bFeedDb,
                    bitPerfectUsbDacEnabled = s.bitPerfectUsbDacEnabled
                )
            }
        }
    }

    val lazyFftSpectrumTapLazy = lazy { LazyFftSpectrumTap() }
    val lazyFftSpectrumTap: LazyFftSpectrumTap get() = lazyFftSpectrumTapLazy.value
    val isLazyFftSpectrumTapInitialized: Boolean get() = lazyFftSpectrumTapLazy.isInitialized()

    val lyricsRepository: LyricsRepository by lazy {
        LyricsRepository(
            context = appContext,
            navidromeLyricsProvider = { songId, artist, title ->
                if (!host.navidromeAuthCircuitBreaker.isTripped) {
                    host.navidromeApiClient.getLyricsBySongId(songId, artistFallback = artist, titleFallback = title)
                } else null
            },
            navidromePinnedFileResolver = { srvId, songId -> host.navidromeOfflineCacheManager.resolvePinnedFile(srvId, songId) },
            podcastTranscriptProvider = { uriStr ->
                val ep = host.appDatabase.podcastDao().getEpisodeByEnclosureUrl(uriStr)
                if (ep == null) null else {
                    val cues = host.podcastRepository.loadEpisodeTranscript(ep)
                    if (cues.isEmpty()) null else {
                        com.danielsapps.suite1337.core.music.lyrics.LyricsDocument(
                            lines = cues.map { cue ->
                                val prefix = if (cue.speaker.isNotBlank()) "${cue.speaker}: " else ""
                                com.danielsapps.suite1337.core.music.lyrics.LyricLine(
                                    timestampMs = cue.startMs,
                                    text = "$prefix${cue.text.replace('\r', ' ').replace('\n', ' ').trim()}"
                                )
                            }.sortedBy { it.timestampMs },
                            isSynced = true,
                            source = com.danielsapps.suite1337.core.music.lyrics.LyricsSource.PODCAST_TRANSCRIPT
                        )
                    }
                }
            }
        )
    }

    val coverArtGrabberClient: CoverArtGrabberClient by lazy { CoverArtGrabberClient(appContext) }

    val audioTagRepository: AudioTagRepository by lazy {
        AudioTagRepository(
            context = appContext,
            musicLibraryDao = host.appDatabase.musicLibraryDao(),
            lyricsRepository = lyricsRepository,
            onEvictCoilUri = { uri, path ->
                if (wideFormatImageLoaderLazy.isInitialized()) {
                    WideFormatImageLoader.evictStaleMedia(wideFormatImageLoader, appContext, uri, path)
                }
                SuiteMusicWidgetUpdater.requestUpdate(appContext)
            }
        )
    }

    val musicCatalogRepositoryLazy = lazy {
        MusicCatalogRepository(
            context = appContext,
            musicLibraryDao = host.appDatabase.musicLibraryDao(),
            mediaStoreRepository = mediaStoreRepository,
            settingsPreferences = host.appSettingsPreferences,
            privacyLockManager = host.privacyLockManager,
            configuredRemoteServicesFlow = host.configuredRemoteServicesFlow,
            syncStorageProviderRegistryProvider = { host.syncStorageProviderRegistry },
            navidromeSyncEngineProvider = { host.navidromeSyncEngine },
            navidromeInteractionSyncManagerProvider = { host.navidromeInteractionSyncManager }
        )
    }
    val musicCatalogRepository: MusicCatalogRepository get() = musicCatalogRepositoryLazy.value
    val isMusicCatalogRepositoryInitialized: Boolean get() = musicCatalogRepositoryLazy.isInitialized()

    val folderAudioSessionControllerLazy = lazy {
        FolderAudioSessionController(
            context = appContext,
            playlistStore = playlistStore,
            progressStore = playbackProgressStore,
            audioEffectsController = playbackAudioEffectsController,
            settingsPreferences = host.appSettingsPreferences,
            fftSpectrumTap = lazyFftSpectrumTap,
            channelProcessor = channelBalanceAndGainAudioProcessor,
            peqAndBs2bProcessor = parametricEqAndBs2bAudioProcessor,
            replayGainProvider = { uriStr ->
                val dbRow = if (host.isAppDatabaseInitialized) {
                    runCatching { host.appDatabase.musicLibraryDao().getTrackByUri(uriStr) }.getOrNull()
                } else null
                val probe = if (!NavidromeUriCodec.isNavidromeTrackUri(uriStr)) {
                    val uri = Uri.parse(uriStr)
                    runCatching {
                        appContext.contentResolver.openInputStream(uri)?.use { stream ->
                            AudioTagHeaderProbe.probeStream(stream, uri.lastPathSegment?.substringAfterLast('.', "").orEmpty())
                        }
                    }.getOrNull()
                } else null
                ((probe?.replayGainTrackDb ?: dbRow?.replayGainTrackDb) to (probe?.replayGainAlbumDb ?: dbRow?.replayGainAlbumDb)) to
                    (probe?.replayGainTrackPeak to probe?.replayGainAlbumPeak)
            },
            onPlayLedgerEvent = { event -> handlePlayLedgerEvent(event) },
            navidromeStreamFactoryProvider = { host.navidromeMedia3StreamFactory },
            jellyfinStreamFactoryProvider = { host.jellyfinMedia3StreamFactory },
            audiobookshelfStreamFactoryProvider = { host.audiobookshelfMedia3StreamFactory },
            radioDataUsageTrackerProvider = { host.radioDataUsageTracker },
            radioUserAgentProvider = { host.radioUserAgent },
            internetRadioRepositoryProvider = { host.internetRadioRepository },
            ensureRemoteStreamRegistryReady = { host.remoteStorageCoordinator.let {} },
            trackResolverByUris = { uris -> resolveTracksByUris(uris) },
            audiobookDaoProvider = { host.appDatabase.audiobookDao() },
            audiobookshelfSyncProvider = { host.audiobookshelfSessionSyncManager },
            mountRegistryProvider = { host.mountRegistry }
        ).also { ctrl ->
            maintenanceScope.launch { ctrl.state.collect { passiveAudioSessionFlow.value = it } }
        }
    }
    val folderAudioSessionController: FolderAudioSessionController get() = folderAudioSessionControllerLazy.value
    val isFolderAudioSessionControllerInitialized: Boolean get() = folderAudioSessionControllerLazy.isInitialized()

    private fun handlePlayLedgerEvent(event: MusicLedgerEvent) {
        maintenanceScope.launch {
            runCatching {
                when (event) {
                    is MusicLedgerEvent.NowPlayingStarted -> {
                        if (NavidromeUriCodec.isNavidromeTrackUri(event.trackUri)) {
                            host.navidromeInteractionSyncManager.onNowPlayingStarted(event.trackUri)
                        }
                        if (!event.isHidden && !event.isAudiobookOrPodcast) {
                            val dbRow = if (host.isAppDatabaseInitialized) {
                                runCatching { host.appDatabase.musicLibraryDao().getTrackByUri(event.trackUri) }.getOrNull()
                            } else null
                            val (cleanTitle, cleanArtist) = ListenBrainzPayloadCodec.normalizeMetadata(
                                rawTitle = dbRow?.title?.ifBlank { event.title } ?: event.title,
                                rawArtist = dbRow?.artist?.ifBlank { event.artist } ?: event.artist,
                                rawAlbum = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                extensionOrHint = dbRow?.format?.ifBlank { event.extension } ?: event.extension
                            )
                            val origin = resolveStatsSourceType(event.trackUri, event.extension, dbRow?.sourceType)
                            runCatching {
                                host.listenBrainzScrobbleManager.submitPlayingNow(
                                    ListenSubmissionTrack(
                                        trackTitle = cleanTitle,
                                        artistName = cleanArtist,
                                        releaseName = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                        durationMs = dbRow?.durationMs?.takeIf { it > 0L } ?: event.durationMs,
                                        trackNumber = dbRow?.trackNumber ?: 0,
                                        originSource = origin,
                                        isHiddenNomedia = event.isHidden || (dbRow?.isHiddenNomedia == true),
                                        isAudiobookOrPodcast = event.isAudiobookOrPodcast
                                    )
                                )
                            }
                        }
                    }
                    is MusicLedgerEvent.Played -> {
                        musicCatalogRepository.recordPlay(event.trackUri, event.timestampMs)
                        if (NavidromeUriCodec.isNavidromeTrackUri(event.trackUri)) {
                            host.navidromeInteractionSyncManager.onTrackThresholdPlayed(
                                trackUri = event.trackUri,
                                timestampMs = event.timestampMs,
                                playedDurationMs = event.listenedMs
                            )
                        }
                        if (!event.isAudiobookOrPodcast) {
                            val dbRow = if (host.isAppDatabaseInitialized) {
                                runCatching { host.appDatabase.musicLibraryDao().getTrackByUri(event.trackUri) }.getOrNull()
                            } else null
                            val isHidden = event.isHidden || (dbRow?.isHiddenNomedia == true)
                            val (cleanTitle, cleanArtist) = ListenBrainzPayloadCodec.normalizeMetadata(
                                rawTitle = dbRow?.title?.ifBlank { event.title } ?: event.title,
                                rawArtist = dbRow?.artist?.ifBlank { event.artist } ?: event.artist,
                                rawAlbum = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                extensionOrHint = dbRow?.format?.ifBlank { event.extension } ?: event.extension
                            )
                            val origin = resolveStatsSourceType(event.trackUri, event.extension, dbRow?.sourceType)
                            val zoned = Instant.ofEpochMilli(event.timestampMs).atZone(ZoneId.systemDefault())
                            val priorPlays = runCatching {
                                host.appDatabase.playbackSessionLogDao().countPlaysForTrack(event.trackUri)
                            }.getOrDefault(0)
                            runCatching {
                                host.appDatabase.playbackSessionLogDao().insertLog(
                                    PlaybackSessionLogEntity(
                                        trackUri = event.trackUri,
                                        title = cleanTitle,
                                        artist = cleanArtist,
                                        albumArtist = dbRow?.albumArtist?.ifBlank { cleanArtist } ?: cleanArtist,
                                        album = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                        genre = dbRow?.genre?.ifBlank { event.genre } ?: event.genre,
                                        albumArtUri = dbRow?.albumArtUri,
                                        sourceType = origin,
                                        durationMs = dbRow?.durationMs?.takeIf { it > 0L } ?: event.durationMs,
                                        listenedMs = event.listenedMs.takeIf { it > 0L } ?: (dbRow?.durationMs ?: event.durationMs),
                                        eventType = PlaybackSessionLogEntity.EVENT_PLAYED,
                                        isFirstDiscovery = priorPlays == 0,
                                        isHiddenNomedia = isHidden,
                                        playedAtMs = event.timestampMs,
                                        localDayEpoch = zoned.toLocalDate().toEpochDay(),
                                        localHourOfDay = zoned.hour
                                    )
                                )
                            }
                            if (!isHidden) {
                                runCatching {
                                    host.listenBrainzScrobbleManager.recordAndSubmitListen(
                                        track = ListenSubmissionTrack(
                                            trackTitle = cleanTitle,
                                            artistName = cleanArtist,
                                            releaseName = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                            durationMs = dbRow?.durationMs?.takeIf { it > 0L } ?: event.durationMs,
                                            trackNumber = dbRow?.trackNumber ?: 0,
                                            originSource = origin,
                                            isHiddenNomedia = false,
                                            isAudiobookOrPodcast = false
                                        ),
                                        listenedAtMs = event.timestampMs
                                    )
                                }
                            }
                        }
                    }
                    is MusicLedgerEvent.Skipped -> {
                        musicCatalogRepository.recordManualSkip(event.trackUri)
                        if (!event.isAudiobookOrPodcast) {
                            val dbRow = if (host.isAppDatabaseInitialized) {
                                runCatching { host.appDatabase.musicLibraryDao().getTrackByUri(event.trackUri) }.getOrNull()
                            } else null
                            val (cleanTitle, cleanArtist) = ListenBrainzPayloadCodec.normalizeMetadata(
                                rawTitle = dbRow?.title?.ifBlank { event.title } ?: event.title,
                                rawArtist = dbRow?.artist?.ifBlank { event.artist } ?: event.artist,
                                rawAlbum = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                extensionOrHint = dbRow?.format?.ifBlank { event.extension } ?: event.extension
                            )
                            val origin = resolveStatsSourceType(event.trackUri, event.extension, dbRow?.sourceType)
                            val zoned = Instant.ofEpochMilli(event.timestampMs).atZone(ZoneId.systemDefault())
                            runCatching {
                                host.appDatabase.playbackSessionLogDao().insertLog(
                                    PlaybackSessionLogEntity(
                                        trackUri = event.trackUri,
                                        title = cleanTitle,
                                        artist = cleanArtist,
                                        albumArtist = dbRow?.albumArtist?.ifBlank { cleanArtist } ?: cleanArtist,
                                        album = dbRow?.album?.ifBlank { event.album } ?: event.album,
                                        genre = dbRow?.genre?.ifBlank { event.genre } ?: event.genre,
                                        albumArtUri = dbRow?.albumArtUri,
                                        sourceType = origin,
                                        durationMs = dbRow?.durationMs?.takeIf { it > 0L } ?: event.durationMs,
                                        listenedMs = 0L,
                                        eventType = PlaybackSessionLogEntity.EVENT_SKIPPED,
                                        isFirstDiscovery = false,
                                        isHiddenNomedia = event.isHidden || (dbRow?.isHiddenNomedia == true),
                                        playedAtMs = event.timestampMs,
                                        localDayEpoch = zoned.toLocalDate().toEpochDay(),
                                        localHourOfDay = zoned.hour
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveTracksByUris(uris: List<String>): List<GalleryMediaItem> {
        val settings = runCatching { host.appSettingsPreferences.awaitLoadedSettings() }
            .getOrDefault(host.appSettingsPreferences.settingsState.value)
        val allowHidden = settings.showHiddenFolders && host.privacyLockManager.isAccessGranted(settings)
        val dbByUri = runCatching {
            host.appDatabase.musicLibraryDao().getTracksByUrisChunked(uris).associateBy { it.trackUri }
        }.getOrDefault(emptyMap())
        return uris.mapNotNull { uriStr ->
            val dbRow = dbByUri[uriStr]
            if (dbRow != null) {
                if (dbRow.isHiddenNomedia && !allowHidden) null else dbRow.toGalleryMediaItem()
            } else {
                val parsed = Uri.parse(uriStr)
                val isHiddenLocal = parsed.scheme == "file" && uriStr.contains("/.")
                if (isHiddenLocal && !allowHidden) {
                    null
                } else {
                    val name = parsed.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { uriStr }
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val family = MediaFormatRegistry.fromExtension(ext)?.family ?: MediaFamily.AUDIO
                    GalleryMediaItem(
                        id = uriStr,
                        mediaStoreId = null,
                        uri = parsed,
                        displayName = name,
                        mimeType = MediaFormatRegistry.fromExtension(ext)?.canonicalMime ?: "audio/*",
                        extension = ext,
                        sizeBytes = 0L,
                        width = 0,
                        height = 0,
                        durationMs = 0L,
                        dateModifiedSec = 0L,
                        dateTakenMs = 0L,
                        bucketId = "music",
                        bucketName = "",
                        relativePath = "",
                        isVideo = false,
                        isHiddenFile = isHiddenLocal,
                        mediaFamily = family
                    )
                }
            }
        }
    }

    private fun resolveStatsSourceType(trackUri: String, ext: String, dbSourceType: String?): String {
        val lowerExt = ext.lowercase()
        return when {
            lowerExt in setOf("xm", "it", "s3m", "mod", "mptm", "med", "669", "mtm", "okt", "far", "umx", "mid", "midi") ->
                PlaybackSessionLogEntity.SOURCE_TRACKER
            NavidromeUriCodec.isNavidromeTrackUri(trackUri) ->
                PlaybackSessionLogEntity.SOURCE_NAVIDROME
            dbSourceType != null && dbSourceType != MusicTrackEntity.SOURCE_LOCAL ->
                PlaybackSessionLogEntity.SOURCE_REMOTE
            trackUri.startsWith("http://") || trackUri.startsWith("https://") || AudiobookshelfUriCodec.isAudiobookshelfAudioUri(trackUri) ->
                PlaybackSessionLogEntity.SOURCE_REMOTE
            else -> PlaybackSessionLogEntity.SOURCE_LOCAL
        }
    }

    val offlineMediaSearchEngine: OfflineMediaSearchEngine by lazy {
        OfflineMediaSearchEngine(appContext, host.scopedMediaStorage, host.appDatabase.mediaTagDao(), host.appDatabase.mediaMetadataCacheDao())
    }
    val offlineGeoNamesReverseGeocoder: OfflineGeoNamesReverseGeocoder by lazy { OfflineGeoNamesReverseGeocoder(appContext) }
    val offlinePlacesClusterer: OfflinePlacesClusterer by lazy {
        OfflinePlacesClusterer(appContext, offlineMediaSearchEngine, host.appDatabase.mediaMetadataCacheDao(), offlineGeoNamesReverseGeocoder)
    }
    val nonDestructivePhotoGeotagger: NonDestructivePhotoGeotagger by lazy {
        NonDestructivePhotoGeotagger(appContext, host.scopedMediaStorage, host.appDatabase.mediaMetadataCacheDao(), offlineGeoNamesReverseGeocoder)
    }
    val recycleBinManager: RecycleBinManager by lazy { RecycleBinManager(appContext, host.scopedMediaStorage, galleryFileOperations) }
    val mediaHealthScanner: MediaHealthScanner by lazy {
        MediaHealthScanner(
            context = appContext,
            storage = host.scopedMediaStorage,
            mirroredHashListStoreProvider = { host.remoteStorageCoordinator.mirroredThumbDbStore.hashListStore },
            mountRegistryProvider = { host.mountRegistry },
            remoteCoordinatorProvider = { host.remoteStorageCoordinator },
            settingsProvider = { host.appSettingsPreferences.settingsState.value },
            mediaClipEmbeddingDaoProvider = { host.appDatabase.mediaClipEmbeddingDao() },
        )
    }
    val batchRenameDateFixer: BatchRenameDateFixer by lazy { BatchRenameDateFixer(appContext, host.scopedMediaStorage) }
    val motionPhotoExtractor: MotionPhotoExtractor by lazy { MotionPhotoExtractor(storage = host.scopedMediaStorage) }
    val motionPhotoOperations: com.danielsapps.suite1337.core.media.MotionPhotoOperations by lazy {
        com.danielsapps.suite1337.core.media.MotionPhotoOperations(appContext, host.scopedMediaStorage, motionPhotoExtractor)
    }
    val audioSpectrogramAnalyzer: com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer by lazy {
        com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer(appContext, host.scopedMediaStorage, host.exportDestinationManager)
    }
    val audioRingtoneSetter: com.danielsapps.suite1337.core.media.AudioRingtoneSetter by lazy {
        com.danielsapps.suite1337.core.media.AudioRingtoneSetter(appContext, host.scopedMediaStorage)
    }
    val videoAdvancedToolsEngine: com.danielsapps.suite1337.core.studio.video.VideoAdvancedToolsEngine by lazy {
        com.danielsapps.suite1337.core.studio.video.VideoAdvancedToolsEngine(
            context = appContext,
            storage = host.scopedMediaStorage,
            inspector = mediaInspector,
            exportDestinationManager = host.exportDestinationManager,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            modelRepository = host.localAiModelRepository,
            sessionPool = host.onnxSessionPool
        )
    }
    val mediaChapterEditorService: com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService by lazy {
        com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService(
            context = appContext,
            storage = host.scopedMediaStorage,
            exportDestinationManager = host.exportDestinationManager,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }
    val stickerAndIdPhotoEngine: com.danielsapps.suite1337.core.media.photo.StickerAndIdPhotoEngine by lazy {
        com.danielsapps.suite1337.core.media.photo.StickerAndIdPhotoEngine(
            context = appContext,
            storage = host.scopedMediaStorage,
            localAiImageEngine = host.localAiImageEngine,
            exportDestinationManager = host.exportDestinationManager
        )
    }
    val unfinalizedMp4Recoverer: UnfinalizedMp4Recoverer by lazy { UnfinalizedMp4Recoverer(appContext, host.scopedMediaStorage) }
    val mediaInspector: MediaInspector by lazy { MediaInspector(appContext) }
    val mediaStreamInspector: MediaStreamInspector by lazy { MediaStreamInspector(appContext, mediaInspector) }

    val storageCacheAnalyzer: StorageCacheAnalyzer by lazy {
        StorageCacheAnalyzer(
            context = appContext,
            recycleBinManager = recycleBinManager,
            imageLoaderProvider = { if (isWideFormatImageLoaderInitialized) wideFormatImageLoader else null },
            remoteImageLoaderProvider = { if (isRemoteImageLoaderInitialized) remoteImageLoader else null },
            onClearExtraThumbCaches = {
                if (host.isApkArchiveIconFetcherInitialized) host.apkArchiveIconFetcher.clearDiskAndMemoryCache()
            },
            activeProtectedPartPathsProvider = {
                val protected = HashSet<String>()
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    val incomplete = runCatching { host.unifiedTransferRegistry.ledger.getIncomplete() }
                        .getOrDefault(emptyList())
                    val aiModelsDir = java.io.File(appContext.filesDir, "ai_models")
                    incomplete.forEach { entity ->
                        entity.partUriOrToken?.takeIf { it.isNotBlank() && it.startsWith("/") }?.let { raw ->
                            protected += raw
                            protected += "$raw.etag"
                        }
                        if (entity.destParentUri.startsWith("/") && entity.destDisplayName.isNotBlank()) {
                            val hidden = java.io.File(
                                entity.destParentUri,
                                com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
                                    .hiddenPartFileName(entity.destDisplayName)
                            )
                            protected += hidden.absolutePath
                        }
                        if (entity.mechanism == com.danielsapps.suite1337.data.local.TransferMechanism.AI_MODEL.name) {
                            val safeId = entity.transferId.removePrefix("ai_model:").replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            java.io.File(aiModelsDir, safeId).walkTopDown().filter { it.isFile }.forEach {
                                protected += it.absolutePath
                            }
                        }
                    }
                    runCatching { host.onnxModelDownloadManager.activeOrQueuedModelIds() }
                        .getOrDefault(emptySet())
                        .forEach { id ->
                            val safeId = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            java.io.File(aiModelsDir, safeId).walkTopDown().filter { it.isFile }.forEach {
                                protected += it.absolutePath
                            }
                        }
                }
                protected
            },
            onClearOfflineMusic = {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching { host.navidromeOfflineCacheManager.clearPinnedCache() }
                }
            },
            onClearOfflineAudiobooks = {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching { host.audiobookshelfOfflineCacheManager.clearPinnedCache() }
                }
            },
            onClearOfflinePodcasts = {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching { host.podcastRepository.clearAllDownloadedEpisodes() }
                }
            },
            onClearOfflineVideos = {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching { host.jellyfinOfflineDownloadManager.clearPinnedCache() }
                }
            },
            onClearStudioDrafts = { runCatching { studioDraftManager.clearAllDrafts() } },
            onCompactDatabasesWal = {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching {
                        host.appDatabase.openHelper.writableDatabase
                            .query("PRAGMA wal_checkpoint(TRUNCATE)").close()
                    }
                }
            }
        )
    }

    val lutRepositoryLazy = lazy { LutRepository(appContext, host.scopedMediaStorage) }
    val lutRepository: LutRepository get() = lutRepositoryLazy.value
    val rawDevelopEngineLazy = lazy {
        RawDevelopEngine(
            appContext,
            imageFormatTranscoder,
            host.scopedMediaStorage,
            lutRepository,
            mountRegistryProvider = { host.mountRegistry },
            remoteStorageCoordinatorProvider = { host.remoteStorageCoordinator }
        )
    }
    val rawDevelopEngine: RawDevelopEngine get() = rawDevelopEngineLazy.value
    val imageFormatTranscoder: ImageFormatTranscoder by lazy { ImageFormatTranscoder(appContext, host.scopedMediaStorage, wideFormatImageLoader) }
    val photoStitchSplitProcessor: PhotoStitchSplitProcessor by lazy { PhotoStitchSplitProcessor(imageFormatTranscoder, mediaInspector, host.scopedMediaStorage) }
    val watermarkBorderProcessor: WatermarkBorderProcessor by lazy { WatermarkBorderProcessor(appContext, imageFormatTranscoder, mediaInspector, host.scopedMediaStorage) }
    val svgAndAnimatedFrameProcessor: SvgAndAnimatedFrameProcessor by lazy { SvgAndAnimatedFrameProcessor(imageFormatTranscoder, mediaInspector, host.scopedMediaStorage) }
    val layerCompositor: LayerCompositor by lazy { LayerCompositor(imageFormatTranscoder, mediaInspector, host.scopedMediaStorage, lutRepository) }
    val collageRenderer: CollageRenderer by lazy { CollageRenderer(imageFormatTranscoder, host.scopedMediaStorage) }

    private val media3Engine: Media3Engine by lazy { Media3Engine(appContext, mediaInspector, host.scopedMediaStorage, lutRepository) }
    private val nativeImageEngine: NativeImageEngine by lazy {
        NativeImageEngine(
            context = appContext,
            inspector = mediaInspector,
            storage = host.scopedMediaStorage,
            transcoder = imageFormatTranscoder,
            stitchSplitProcessor = photoStitchSplitProcessor,
            watermarkBorderProcessor = watermarkBorderProcessor,
            svgAnimatedProcessor = svgAndAnimatedFrameProcessor,
            layerCompositor = layerCompositor,
            collageRenderer = collageRenderer,
            lutRepository = lutRepository,
            rawDevelopEngine = rawDevelopEngine
        )
    }
    val ffmpegEngine: FfmpegEngine by lazy {
        FfmpegEngine(FullGplFfmpegDelegate(appContext, mediaInspector, host.scopedMediaStorage, mediaStreamInspector, lutRepository))
    }
    val mediaJobRouter: MediaJobRouter by lazy {
        MediaJobRouter(mediaInspector, media3Engine, nativeImageEngine, ffmpegEngine, mediaStreamInspector) { resId -> appContext.getString(resId) }
    }
    val smartShareOptimizer: SmartShareOptimizer by lazy { SmartShareOptimizer(mediaInspector, mediaJobRouter, host.scopedMediaStorage) }
    val shareDispatcher: ShareDispatcher by lazy { ShareDispatcher(appContext) }
    val presetRepository: PresetRepository by lazy { PresetRepository(appContext) }
    val studioDraftManager: StudioDraftManager by lazy { StudioDraftManager(File(appContext.filesDir, "studio_drafts")) }
    val folderVisibilityRepository: FolderVisibilityRepository by lazy {
        FolderVisibilityRepository(RoomFolderRulesStore(host.appDatabase.folderRulesDao()))
    }
}
