package com.danielsapps.suite1337.ui.viewer

import coil3.memory.MemoryCache
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewer.EphemeralViewerPhotoLoader
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge

import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenamePreviewRow
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TiffPageHelper
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MotionPhotoExtractor
import com.danielsapps.suite1337.core.media.MotionPhotoProbe
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.media.photo.QrScanResult
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.PlayerTrackOption
import com.danielsapps.suite1337.core.player.VideoScaleMode
import com.danielsapps.suite1337.core.player.takeOverVideoForViewer
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TiffPageState(
    val uri: Uri? = null,
    val pageCount: Int = 1,
    val currentPage: Int = 0,
    val decodedBitmap: Bitmap? = null,
    val isLoadingPage: Boolean = false
)

data class AbLoopState(
    val startMs: Long? = null,
    val endMs: Long? = null,
    val isEnabled: Boolean = false
) {
    val isReady: Boolean get() = startMs != null && endMs != null && endMs > startMs
}

data class MediaViewerUiState(
    val items: List<GalleryMediaItem> = emptyList(),
    val allFolders: List<GalleryFolder> = emptyList(),
    val activeMetadata: MediaMetadataInfo? = null,
    val isLoadingMetadata: Boolean = false,
    val activeTags: List<MediaTagEntity> = emptyList(),
    val favoriteUris: Set<String> = emptySet(),
    val videoScaleMode: VideoScaleMode = VideoScaleMode.FIT,
    val videoChapters: List<com.danielsapps.suite1337.core.player.MediaChapter> = emptyList(),
    val abLoop: AbLoopState = AbLoopState(),
    val tiffState: TiffPageState = TiffPageState(),
    val motionPhotoUri: Uri? = null,
    val motionPhotoProbe: MotionPhotoProbe? = null,
    val activeAiCache: MediaMetadataCacheEntity? = null,
    val isScanningQr: Boolean = false,
    val qrScanResult: QrScanResult? = null,
    val isAutoTaggerInstalled: Boolean = false,
    val isAutoTagging: Boolean = false,
    val isTransferring: Boolean = false,
    val statusMessage: UiText? = null,
    val pendingDeleteIntentSender: IntentSender? = null,
    val cropRefreshEpoch: Int = 0,
    val pendingCropWriteIntentSender: IntentSender? = null
)

/**
 * ViewModel for the full-screen folder-scoped [MediaViewerScreen].
 *
 * - Strictly queries only [bucketId] (or All Media when [bucketId] == [ALL_MEDIA_SCOPE]),
 *   so horizontal swiping never bleeds into other folders.
 * - Manages an embedded [HybridMediaPlayer] (ExoPlayer + LibVLC auto-fallback) with
 *   Audio/Subtitle track selection, `Fit`/`Zoom to Fill` scaling, playback speed, and A-B looping.
 * - Loads multi-page TIFF directories, Motion Photo probes, Room AI/custom tags (`MediaTagDao`),
 *   EXIF Date/Time editing (`ExifInterface.TAG_DATETIME_ORIGINAL`), and non-destructive photo
 *   rotate/mirror copy export.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaViewerViewModel(
    internal val appContext: Context,
    internal val bucketId: String,
    internal val repository: MediaStoreRepository,
    internal val fileOperations: GalleryFileOperations,
    internal val inspector: MediaInspector,
    internal val recycleBinManager: RecycleBinManager? = null,
    internal val settingsPreferences: AppSettingsPreferences? = null,
    internal val motionPhotoExtractor: MotionPhotoExtractor? = null,
    internal val fileTransferManager: FileTransferManager? = null,
    internal val mediaTagDao: MediaTagDao? = null,
    internal val metadataCacheDao: MediaMetadataCacheDao? = null,
    internal val batchRenameDateFixer: BatchRenameDateFixer? = null,
    internal val scopedStorage: ScopedMediaStorage? = null,
    internal val imageFormatTranscoder: ImageFormatTranscoder? = null,
    internal val localAiImageEngine: LocalAiImageEngine? = null,
    internal val localAiModelRepository: LocalAiModelRepository? = null,
    internal val standaloneUri: Uri? = null,
    internal val standaloneMimeType: String? = null,
    internal val jellyfinStreamFactoryProvider: (() -> JellyfinMedia3StreamFactory?)? = null,
    internal val mountRegistryProvider: (() -> MountRegistry?)? = null,
    internal val playbackProgressStore: com.danielsapps.suite1337.core.player.PlaybackProgressStore? = null,
    internal val folderAudioSessionController: com.danielsapps.suite1337.core.player.FolderAudioSessionController? = null,
    internal val exportDestinationManager: com.danielsapps.suite1337.core.storage.ExportDestinationManager? = null,
    internal val remoteStorageCoordinatorProvider: (() -> com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator?)? = null,
    internal val memoryCacheEvictor: (MemoryCache.Key) -> Unit = {},
    private val coroutineScopeOverride: CoroutineScope? = null
) : ViewModel() {
    internal val vmScope: CoroutineScope = coroutineScopeOverride ?: viewModelScope
    internal val isExplorerSession: Boolean = ExplorerMediaGalleryBridge.isSessionScope(bucketId)
    internal val initialGallerySession: GalleryViewerSessionBridge.GalleryViewerSession? =
        if (isExplorerSession) null else GalleryViewerSessionBridge.getSession(bucketId)
    internal val boundGallerySessionToken: String? = initialGallerySession?.sessionToken
    val viewerReturnScopeKey: String = when {
        isExplorerSession -> bucketId
        initialGallerySession != null -> initialGallerySession.sourceScopeKey
        bucketId == ALL_MEDIA_SCOPE -> "gallery:all_media"
        else -> "gallery:folder:$bucketId"
    }
    val ephemeralPhotoLoader: EphemeralViewerPhotoLoader = EphemeralViewerPhotoLoader(memoryCacheEvictor = memoryCacheEvictor)
    internal var pendingTrashRollbackIds: List<String> = emptyList()
    internal var pendingSystemDeleteItem: GalleryMediaItem? = null

    val hybridPlayer = HybridMediaPlayer(
        context = appContext,
        soundFontPathProvider = { settingsPreferences?.settingsState?.value?.midiSoundFontPath },
        initialEnginePreference = settingsPreferences?.settingsState?.value?.defaultPlayerEngine
            ?: PlayerEnginePreference.AUTO,
        jellyfinStreamFactoryProvider = jellyfinStreamFactoryProvider
    )
    val playerState: StateFlow<HybridPlayerState> = hybridPlayer.state

    internal val activeItemUriFlow = MutableStateFlow<Uri?>(null)
    internal val activeMetadataFlow = MutableStateFlow<MediaMetadataInfo?>(null)
    internal val isLoadingMetadataFlow = MutableStateFlow(false)
    internal val tiffStateFlow = MutableStateFlow(TiffPageState())
    internal val motionPhotoFlow = MutableStateFlow<Pair<Uri?, MotionPhotoProbe?>>(null to null)
    internal val qrScanStateFlow = MutableStateFlow<Pair<Boolean, QrScanResult?>>(false to null)
    internal val isAutoTaggingFlow = MutableStateFlow(false)
    internal val isTransferringFlow = MutableStateFlow(false)
    internal val statusMessageFlow = MutableStateFlow<UiText?>(null)
    internal val pendingDeleteSenderFlow = MutableStateFlow<IntentSender?>(null)
    internal val cropRefreshEpochFlow = MutableStateFlow(0)
    internal val pendingCropWriteSenderFlow = MutableStateFlow<IntentSender?>(null)
    internal var pendingCropWriteRetry: PendingCropWriteRetry? = null
    internal val videoScaleModeFlow = MutableStateFlow(VideoScaleMode.FIT)
    internal val videoChaptersFlow = MutableStateFlow<List<com.danielsapps.suite1337.core.player.MediaChapter>>(emptyList())
    internal val abLoopFlow = MutableStateFlow(AbLoopState())

    internal var activeVideoUri: Uri? = null
    internal var activeVideoItem: GalleryMediaItem? = null
    internal var lastViewerProgressPersistMs: Long = 0L
    internal var inspectJob: Job? = null
    internal var tiffJob: Job? = null
    internal var chapterJob: Job? = null
    internal var motionProbeJob: Job? = null
    internal var qrScanJob: Job? = null
    internal var positionPollJob: Job? = null

    internal val scopedItemsFlow = when {
        bucketId == STANDALONE_URI_SCOPE && standaloneUri != null -> kotlinx.coroutines.flow.flow {
            emit(listOf(buildStandaloneItem(standaloneUri, standaloneMimeType)))
        }
        // Explorer sessions (local, smb://, sftp://, .nomedia folders) read siblings exclusively from the
        // in-memory bridge; MediaStore bucket queries return 0 rows for these ids ("No items in this folder").
        isExplorerSession -> ExplorerMediaGalleryBridge.sessionRevisions.map {
            ExplorerMediaGalleryBridge.getSession(bucketId)?.lazyMediaItems.orEmpty()
        }
        // Gallery sessions lock the pager to the exact sorted & filtered media-only list published by
        // the originating grid so MediaStore default queries can never overwrite swipe order.
        initialGallerySession != null && boundGallerySessionToken != null ->
            GalleryViewerSessionBridge.observeSessionItems(bucketId, boundGallerySessionToken)
                .map { it.orEmpty() }
        GalleryViewerSessionBridge.isSessionScope(bucketId) -> flowOf(emptyList())
        bucketId == ALL_MEDIA_SCOPE -> repository.observeAllMedia()
        else -> repository.observeMediaInFolder(bucketId = bucketId)
    }

    fun initialItemsSnapshot(): List<GalleryMediaItem> = when {
        isExplorerSession -> ExplorerMediaGalleryBridge.getSession(bucketId)?.lazyMediaItems.orEmpty()
        initialGallerySession != null -> initialGallerySession.items
        else -> emptyList()
    }

    /** Pager start page: exact session/URI match first, then id/displayName fallback. */
    fun resolveInitialPage(items: List<GalleryMediaItem>, initialItemId: String): Int {
        if (items.isEmpty()) return 0
        if (isExplorerSession) {
            val sessionIdx = ExplorerMediaGalleryBridge.getSession(bucketId)?.initialIndex
            if (sessionIdx != null && sessionIdx in items.indices) return sessionIdx
        }
        val gSession = initialGallerySession
        if (gSession != null) {
            if (gSession.initialUri.isNotBlank()) {
                val bySessionUri = items.indexOfFirst { runCatching { it.uri.toString() }.getOrNull() == gSession.initialUri }
                if (bySessionUri >= 0) return bySessionUri
            }
            val byUri = items.indexOfFirst { runCatching { it.uri.toString() }.getOrNull() == initialItemId }
            if (byUri >= 0) return byUri
            val byId = items.indexOfFirst { it.id == initialItemId || it.id == gSession.initialItemId }
            if (byId >= 0) return byId
            if (gSession.initialIndex in items.indices) return gSession.initialIndex
        }
        val byUri = items.indexOfFirst { runCatching { it.uri.toString() }.getOrNull() == initialItemId }
        if (byUri >= 0) return byUri
        return items.indexOfFirst {
            it.id == initialItemId || it.displayName == initialItemId
        }.coerceAtLeast(0)
    }

    internal suspend fun refreshActiveGallerySessionAfterMutation() = refreshActiveGallerySessionAfterMutationExt()

    internal fun buildStandaloneItem(uri: Uri, mimeHint: String?): GalleryMediaItem = buildStandaloneItemExt(uri, mimeHint)

    internal val activeTagsFlow = activeItemUriFlow.flatMapLatest { uri ->
        if (uri != null && mediaTagDao != null) {
            mediaTagDao.observeTagsForUri(uri.toString())
        } else {
            flowOf(emptyList())
        }
    }

    internal val activeAiCacheFlow = activeItemUriFlow.flatMapLatest { uri ->
        if (uri != null && metadataCacheDao != null) {
            metadataCacheDao.observeByUri(uri.toString())
        } else {
            flowOf(null)
        }
    }

    internal val favoriteUrisFlow = settingsPreferences?.settingsState
        ?.map { it.favoriteUris }
        ?: flowOf(emptySet())

    internal val autoTagStateFlow = combine(
        localAiModelRepository?.availableCapabilities ?: flowOf(emptySet()),
        isAutoTaggingFlow
    ) { caps, tagging ->
        (LocalAiCapability.AUTO_IMAGE_TAGGER in caps) to tagging
    }

    val uiState: StateFlow<MediaViewerUiState> = combine(
        combine(
            scopedItemsFlow,
            repository.observeAllDiscoveredFolders(),
            activeMetadataFlow,
            isLoadingMetadataFlow
        ) { items, folders, meta, loadingMeta ->
            Quad(items, folders, meta, loadingMeta)
        },
        combine(
            tiffStateFlow,
            isTransferringFlow,
            statusMessageFlow,
            pendingDeleteSenderFlow,
            activeAiCacheFlow
        ) { tiff, transferring, msg, sender, aiCache ->
            Penta(tiff, transferring, msg, sender, aiCache)
        },
        combine(
            motionPhotoFlow,
            activeTagsFlow,
            favoriteUrisFlow,
            combine(videoScaleModeFlow, videoChaptersFlow) { sm, ch -> sm to ch },
            combine(
                combine(abLoopFlow, qrScanStateFlow, autoTagStateFlow) { ab, qr, ai -> Triple(ab, qr, ai) },
                cropRefreshEpochFlow,
                pendingCropWriteSenderFlow
            ) { tri, cropEpoch, cropSender -> Triple(tri, cropEpoch, cropSender) }
        ) { motionPair, tags, favs, scaleAndChapters, outer ->
            Extras(motionPair, tags, favs, scaleAndChapters.first, scaleAndChapters.second, outer.first.first, outer.first.second, outer.first.third, outer.second, outer.third)
        }
    ) { first, second, extras ->
        MediaViewerUiState(
            items = first.a,
            allFolders = first.b,
            activeMetadata = first.c,
            isLoadingMetadata = first.d,
            activeTags = extras.tags,
            favoriteUris = extras.favs,
            videoScaleMode = extras.scaleMode,
            videoChapters = extras.chapters,
            abLoop = extras.abLoop,
            tiffState = second.a,
            motionPhotoUri = extras.motionPair.first,
            motionPhotoProbe = extras.motionPair.second,
            activeAiCache = second.e,
            isScanningQr = extras.qrState.first,
            qrScanResult = extras.qrState.second,
            isAutoTaggerInstalled = extras.autoTagState.first,
            isAutoTagging = extras.autoTagState.second,
            isTransferring = second.b,
            statusMessage = second.c,
            pendingDeleteIntentSender = second.d,
            cropRefreshEpoch = extras.cropRefreshEpoch,
            pendingCropWriteIntentSender = extras.pendingCropWriteSender
        )
    }.stateIn(
        scope = vmScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MediaViewerUiState(items = initialItemsSnapshot())
    )

    init {
        if (isExplorerSession || initialGallerySession?.hasRemoteStreamItems == true) {
            hybridPlayer.setEphemeralExplorerMode(true, mountRegistryProvider)
        }
        startPositionPolling()
    }

    fun onViewerPageChanged(pageIndex: Int) {
        if (isExplorerSession) ephemeralPhotoLoader.evictOffPage(pageIndex)
    }

    fun notifyViewerPageSettled(item: GalleryMediaItem?) {
        if (item == null) return
        val uriStr = runCatching { item.uri.toString() }.getOrNull()
        if (isExplorerSession) {
            ExplorerMediaGalleryBridge.recordPageSettled(bucketId, item)
            if (ViewerReturnScrollCoordinator.Default.hasActiveAlias(bucketId)) {
                ViewerReturnScrollCoordinator.Default.onViewerItemSettled(bucketId, item.id, uriStr)
            }
        } else {
            ViewerReturnScrollCoordinator.Default
                .onViewerItemSettled(viewerReturnScopeKey, item.id, uriStr)
        }
    }

    fun notifyViewerClosing(currentItem: GalleryMediaItem?) {
        val uriStr = currentItem?.let { runCatching { it.uri.toString() }.getOrNull() }
        if (isExplorerSession) {
            ExplorerMediaGalleryBridge.recordViewerClosing(bucketId, currentItem)
            if (ViewerReturnScrollCoordinator.Default.hasActiveAlias(bucketId)) {
                ViewerReturnScrollCoordinator.Default.onViewerClosing(bucketId, currentItem?.id, uriStr)
            }
        } else {
            ViewerReturnScrollCoordinator.Default
                .onViewerClosing(viewerReturnScopeKey, currentItem?.id, uriStr)
        }
    }

    /**
     * Frees RAM-only viewer state (decoded bitmaps, Coil keys, video decoder). Deliberately does **not**
     * clear the [ExplorerMediaGalleryBridge] session: NavHost enter/exit transitions and recompositions
     * dispose composables while the route is still alive. The session is released strictly in [onCleared].
     */
    fun releaseEphemeralSessionOnClose() {
        ephemeralPhotoLoader.purgeAll()
        if (isExplorerSession) {
            hybridPlayer.releaseVideoDecoderAndStop()
        }
    }

    internal fun startPositionPolling() {
        positionPollJob?.cancel()
        positionPollJob = vmScope.launch {
            hybridPlayer.state
                .map { it.uri != null && it.isPlaying }
                .distinctUntilChanged()
                .collectLatest { activelyPlaying ->
                    if (activelyPlaying) {
                        while (isActive) {
                            if (activeVideoUri != null) {
                                val pos = hybridPlayer.pollPlaybackPosition()
                                val loop = abLoopFlow.value
                                if (loop.isEnabled && loop.startMs != null && loop.endMs != null && loop.endMs > loop.startMs) {
                                    if (pos >= loop.endMs) {
                                        hybridPlayer.seekTo(loop.startMs)
                                    }
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastViewerProgressPersistMs >= com.danielsapps.suite1337.core.player.PlaybackProgressStore.PERSIST_INTERVAL_MS) {
                                    lastViewerProgressPersistMs = now
                                    persistActiveVideoProgress(markPausedNow = false)
                                }
                            }
                            delay(200L)
                        }
                    } else if (activeVideoUri != null) {
                        hybridPlayer.pollPlaybackPosition()
                    }
                }
        }
    }

    fun onActiveItemChanged(item: GalleryMediaItem?) {
        activeItemUriFlow.value = item?.uri
        abLoopFlow.value = AbLoopState()
        qrScanJob?.cancel()
        qrScanStateFlow.value = false to null
        if (item != null) notifyViewerPageSettled(item)

        if (item == null) {
            persistActiveVideoProgress(markPausedNow = true)
            pauseVideo()
            activeVideoUri = null
            activeVideoItem = null
            return
        }

        // Video & Audio/Tracker/MIDI playback management
        if (item.isVideo || item.isAudio) {
            if (activeVideoUri != item.uri) {
                persistActiveVideoProgress(markPausedNow = true)
                activeVideoUri = item.uri
                activeVideoItem = item
                lastViewerProgressPersistMs = System.currentTimeMillis()
                if (ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(runCatching { item.uri.toString() }.getOrNull())) {
                    hybridPlayer.setEphemeralExplorerMode(true, mountRegistryProvider)
                }
                hybridPlayer.setAudioOnlyMode(false)
                chapterJob?.cancel()
                videoChaptersFlow.value = emptyList()
                if (item.isVideo) {
                    chapterJob = viewModelScope.launch {
                        val chs = runCatching {
                            com.danielsapps.suite1337.core.player.ChapterExtractor.extractChapters(
                                appContext, item.uri, item.extension, item.durationMs
                            )
                        }.getOrDefault(emptyList())
                        if (activeVideoUri == item.uri) videoChaptersFlow.value = chs
                    }
                    val handoff = folderAudioSessionController?.takeOverVideoForViewer(item.uri)
                    if (handoff != null) {
                        hybridPlayer.load(
                            uri = item.uri,
                            extensionHint = item.extension,
                            startPositionMs = handoff.first,
                            autoPlay = true
                        )
                        hybridPlayer.setPlaybackSpeed(handoff.second)
                        hybridPlayer.setVideoScaleMode(videoScaleModeFlow.value)
                    } else {
                        val store = playbackProgressStore
                        if (store != null && !item.uri.toString().contains("cryptomator_", ignoreCase = true)) {
                            viewModelScope.launch {
                                val saved = runCatching { store.getProgress(item.uri.toString()) }.getOrNull()
                                if (activeVideoUri != item.uri) return@launch
                                val resumeMs = com.danielsapps.suite1337.core.player.VideoAudioProgressSync.resolveResumePositionMs(saved)
                                hybridPlayer.load(
                                    uri = item.uri,
                                    extensionHint = item.extension,
                                    startPositionMs = resumeMs,
                                    autoPlay = true
                                )
                                saved?.playbackSpeed?.let { hybridPlayer.setPlaybackSpeed(it) }
                                hybridPlayer.setVideoScaleMode(videoScaleModeFlow.value)
                            }
                        } else {
                            hybridPlayer.load(
                                uri = item.uri,
                                extensionHint = item.extension,
                                autoPlay = true
                            )
                            hybridPlayer.setVideoScaleMode(videoScaleModeFlow.value)
                        }
                    }
                } else {
                    hybridPlayer.load(
                        uri = item.uri,
                        extensionHint = item.extension,
                        autoPlay = true
                    )
                }
            }
        } else {
            if (activeVideoUri != null) {
                persistActiveVideoProgress(markPausedNow = true)
                hybridPlayer.pause()
                activeVideoUri = null
                activeVideoItem = null
            }
        }

        // Multi-page TIFF inspection
        tiffJob?.cancel()
        if (item.isTiff) {
            tiffJob = viewModelScope.launch {
                val count = TiffPageHelper.getPageCount(appContext, item.uri)
                if (count > 1) {
                    tiffStateFlow.value = TiffPageState(
                        uri = item.uri,
                        pageCount = count,
                        currentPage = 0,
                        isLoadingPage = true
                    )
                    val firstBmp = TiffPageHelper.decodePage(appContext, item.uri, 0)
                    tiffStateFlow.value = TiffPageState(
                        uri = item.uri,
                        pageCount = count,
                        currentPage = 0,
                        decodedBitmap = firstBmp,
                        isLoadingPage = false
                    )
                } else {
                    tiffStateFlow.value = TiffPageState(uri = item.uri, pageCount = 1)
                }
            }
        } else {
            tiffStateFlow.value = TiffPageState()
        }

        // Motion Photo probe (JPEG with embedded MP4 clip)
        motionProbeJob?.cancel()
        if (!item.isVideo && motionPhotoExtractor != null &&
            item.extension.lowercase() in setOf("jpg", "jpeg")
        ) {
            motionProbeJob = viewModelScope.launch {
                val probe = runCatching { motionPhotoExtractor.probe(item.uri) }.getOrNull()
                if (probe != null && probe.isMotionPhoto) {
                    motionPhotoFlow.value = item.uri to probe
                } else {
                    motionPhotoFlow.value = null to null
                }
            }
        } else {
            motionPhotoFlow.value = null to null
        }
    }

    fun inspectItem(item: GalleryMediaItem) {
        inspectJob?.cancel()
        inspectJob = viewModelScope.launch {
            isLoadingMetadataFlow.value = true
            val info = runCatching { inspector.inspect(item.uri) }.getOrNull()
            activeMetadataFlow.value = info
            isLoadingMetadataFlow.value = false
            // Opportunistically cache EXIF camera/GPS into Room for Offline Search & Places
            if (info != null && metadataCacheDao != null) {
                val exif = info.imageStream?.exif
                val existing = runCatching { metadataCacheDao.getByUri(item.uri.toString()) }.getOrNull()
                runCatching {
                    metadataCacheDao.upsert(
                        MediaMetadataCacheEntity(
                            uri = item.uri.toString(),
                            dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                            cameraMake = exif?.cameraMake ?: existing?.cameraMake,
                            cameraModel = exif?.cameraModel ?: existing?.cameraModel,
                            latitude = exif?.gpsLatitude ?: existing?.latitude,
                            longitude = exif?.gpsLongitude ?: existing?.longitude,
                            placeLabel = existing?.placeLabel,
                            codecSummary = info.videoStream?.codecLabel
                                ?: info.imageStream?.formatLabel,
                            lastModifiedSec = item.dateModifiedSec
                        )
                    )
                }
            }
        }
    }

    fun addMediaTag(item: GalleryMediaItem, rawTag: String) {
        val cleaned = rawTag.trim().lowercase()
        if (cleaned.isEmpty()) return
        val dao = mediaTagDao ?: return
        viewModelScope.launch {
            dao.upsertTag(
                MediaTagEntity(
                    uri = item.uri.toString(),
                    tag = cleaned,
                    confidence = 1.0f,
                    source = MediaTagEntity.SOURCE_USER
                )
            )
            statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_added_tag, cleaned)
        }
    }

    fun removeMediaTag(item: GalleryMediaItem, tag: String) {
        val dao = mediaTagDao ?: return
        viewModelScope.launch {
            dao.deleteTag(item.uri.toString(), tag)
            statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_removed_tag, tag)
        }
    }

    fun autoTagPhoto(item: GalleryMediaItem) {
        if (item.isVideo || item.isAudio) return
        val engine = localAiImageEngine ?: return
        if (isAutoTaggingFlow.value) return
        viewModelScope.launch {
            isAutoTaggingFlow.value = true
            engine.autoTagPhoto(item.uri, persistToRoom = true)
                .onSuccess { res ->
                    statusMessageFlow.value = UiText.PluralResource(
                        R.plurals.viewer_added_ai_tags_count,
                        res.tags.size,
                        res.tags.size,
                        res.modelName,
                        res.inferenceMs
                    )
                }
                .onFailure { err ->
                    statusMessageFlow.value = err.message?.takeIf { it.isNotBlank() }?.let {
                        UiText.DynamicString(it)
                    } ?: UiText.StringResource(R.string.viewer_status_auto_tag_failed)
                }
            isAutoTaggingFlow.value = false
        }
    }


    fun updateExifDateTime(item: GalleryMediaItem, newTimestampMs: Long) = updateExifDateTimeExt(item, newTimestampMs)
    fun toggleFavorite(item: GalleryMediaItem) = toggleFavoriteExt(item)
    fun setAsFolderCover(item: GalleryMediaItem) = setAsFolderCoverExt(item)
    fun saveTransformedPhotoCopy( item: GalleryMediaItem, rotationDegrees: Int, mirrorHorizontal: Boolean ) = saveTransformedPhotoCopyExt(item, rotationDegrees, mirrorHorizontal)
    fun scanQrBarcode(item: GalleryMediaItem) = scanQrBarcodeExt(item)
    fun clearQrScanResult() = clearQrScanResultExt()
    fun resolveGrantableUri(item: GalleryMediaItem): Uri = resolveGrantableUriExt(item)
    fun extractMotionPhotoVideo(item: GalleryMediaItem) = extractMotionPhotoVideoExt(item)
    fun saveCleanMotionPhotoStill(item: GalleryMediaItem) = saveCleanMotionPhotoStillExt(item)
    fun selectTiffPage(pageIndex: Int) = selectTiffPageExt(pageIndex)
    fun togglePlayPause() = togglePlayPauseExt()
    fun toggleMute() = hybridPlayer.toggleMute()
    fun saveQuickCroppedPhoto(
        item: GalleryMediaItem,
        cropState: com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState,
        saveMode: com.danielsapps.suite1337.ui.gallery.viewer.QuickCropSaveMode,
        onCompleted: (Boolean) -> Unit = {}
    ) = saveQuickCroppedPhotoExt(item, cropState, saveMode, onCompleted)
    fun onSystemCropWriteCompleted(granted: Boolean, onDone: (Boolean) -> Unit = {}) = onSystemCropWriteCompletedExt(granted, onDone)
    fun renameCurrentItem(item: GalleryMediaItem, newName: String) = renameCurrentItemExt(item, newName)
    fun pauseVideo() = pauseVideoExt()
    fun releaseVideoForBackgroundAudioHandoff(): Long = releaseVideoForBackgroundAudioHandoffExt()
    fun seekTo(ms: Long) = seekToExt(ms)
    fun seekDeltaMs(deltaMs: Long) = seekDeltaMsExt(deltaMs)
    fun setEnginePreference(pref: PlayerEnginePreference) = setEnginePreferenceExt(pref)
    fun setPlaybackSpeed(speed: Float) = setPlaybackSpeedExt(speed)
    fun selectAudioTrack(option: PlayerTrackOption) = selectAudioTrackExt(option)
    fun selectSubtitleTrack(option: PlayerTrackOption?) = selectSubtitleTrackExt(option)
    fun toggleVideoScaleMode() = toggleVideoScaleModeExt()
    fun cycleVideoScaleMode(): VideoScaleMode = cycleVideoScaleModeExt()
    fun setAudioDelayMs(delayMs: Long) = setAudioDelayMsExt(delayMs)
    fun stepAudioDelayMs(deltaMs: Long) = stepAudioDelayMsExt(deltaMs)
    fun setSubtitleDelayMs(delayMs: Long) = setSubtitleDelayMsExt(delayMs)
    fun stepSubtitleDelayMs(deltaMs: Long) = stepSubtitleDelayMsExt(deltaMs)
    fun setLiveLevelerConfig(
        config: com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig,
        hardwareDpActive: Boolean = false
    ) = setLiveLevelerConfigExt(config, hardwareDpActive)
    fun setVlcOverAmplifiedVolume(percent: Int) = setVlcOverAmplifiedVolumeExt(percent)
    fun setVideoHorizontalDragSeekEnabled(enabled: Boolean) = setVideoHorizontalDragSeekEnabledExt(enabled)
    fun setRememberedViewerBrightnessPercent(percent: Int) = setRememberedViewerBrightnessPercentExt(percent)
    fun setAbLoopStart() = setAbLoopStartExt()
    fun setAbLoopEnd() = setAbLoopEndExt()
    fun toggleAbLoop() = toggleAbLoopExt()
    fun clearAbLoop() = clearAbLoopExt()
    fun copyItemToDestination( item: GalleryMediaItem, destination: com.danielsapps.suite1337.core.gallery.TransferDestination ) = copyItemToDestinationExt(item, destination)
    fun moveItemToDestination( item: GalleryMediaItem, destination: com.danielsapps.suite1337.core.gallery.TransferDestination ) = moveItemToDestinationExt(item, destination)
    fun stopPlaybackForViewerExit() = stopPlaybackForViewerExitExt()
    fun copyItemToAlbum(item: GalleryMediaItem, albumName: String) = copyItemToAlbumExt(item, albumName)
    fun moveItemToAlbum(item: GalleryMediaItem, albumName: String) = moveItemToAlbumExt(item, albumName)
    fun deleteItem(item: GalleryMediaItem) = deleteItemExt(item)
    fun onSystemDeleteCompleted(confirmed: Boolean) = onSystemDeleteCompletedExt(confirmed)
    fun clearStatusMessage() = clearStatusMessageExt()

    internal fun persistActiveVideoProgress(markPausedNow: Boolean) {
        val store = playbackProgressStore ?: return
        val item = activeVideoItem ?: return
        if (!item.isVideo) return
        val uriStr = item.uri.toString()
        if (uriStr.contains("cryptomator_", ignoreCase = true) || bucketId.contains("cryptomator_", ignoreCase = true)) return
        val posMs = hybridPlayer.currentPositionMs().coerceAtLeast(0L)
        val durMs = playerState.value.durationMs.takeIf { it > 0L } ?: item.durationMs
        val speed = playerState.value.playbackSpeed
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                com.danielsapps.suite1337.core.player.VideoAudioProgressSync.recordProgress(
                    store, uriStr, item.bucketId, item.displayName, posMs, durMs, speed,
                    isAudiobookMode = false, markPausedNow = markPausedNow
                )
            }
        }
    }

    override fun onCleared() {
        persistActiveVideoProgress(markPausedNow = true)
        super.onCleared()
        positionPollJob?.cancel(); inspectJob?.cancel(); tiffJob?.cancel()
        chapterJob?.cancel(); motionProbeJob?.cancel(); qrScanJob?.cancel()
        ephemeralPhotoLoader.purgeAll()
        if (isExplorerSession) ExplorerMediaGalleryBridge.releaseSession(bucketId)
        GalleryViewerSessionBridge.releaseSession(bucketId, boundGallerySessionToken)
        hybridPlayer.release()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
    private data class Penta<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
    private data class Extras(
        val motionPair: Pair<Uri?, MotionPhotoProbe?>,
        val tags: List<MediaTagEntity>,
        val favs: Set<String>,
        val scaleMode: VideoScaleMode,
        val chapters: List<com.danielsapps.suite1337.core.player.MediaChapter>,
        val abLoop: AbLoopState,
        val qrState: Pair<Boolean, QrScanResult?>,
        val autoTagState: Pair<Boolean, Boolean>,
        val cropRefreshEpoch: Int,
        val pendingCropWriteSender: IntentSender?
    )

    companion object {
        const val ALL_MEDIA_SCOPE = "__ALL_MEDIA__"
        const val STANDALONE_URI_SCOPE = "__STANDALONE_URI__"

        fun factory(
            context: Context, bucketId: String, repository: MediaStoreRepository,
            fileOperations: GalleryFileOperations, inspector: MediaInspector,
            recycleBinManager: RecycleBinManager? = null, settingsPreferences: AppSettingsPreferences? = null,
            motionPhotoExtractor: MotionPhotoExtractor? = null, fileTransferManager: FileTransferManager? = null,
            mediaTagDao: MediaTagDao? = null, metadataCacheDao: MediaMetadataCacheDao? = null,
            batchRenameDateFixer: BatchRenameDateFixer? = null, scopedStorage: ScopedMediaStorage? = null,
            imageFormatTranscoder: ImageFormatTranscoder? = null, localAiImageEngine: LocalAiImageEngine? = null,
            localAiModelRepository: LocalAiModelRepository? = null, standaloneUri: Uri? = null,
            standaloneMimeType: String? = null,
            jellyfinStreamFactoryProvider: (() -> JellyfinMedia3StreamFactory?)? = null,
            mountRegistryProvider: (() -> MountRegistry?)? = null,
            playbackProgressStore: com.danielsapps.suite1337.core.player.PlaybackProgressStore? = null,
            folderAudioSessionController: com.danielsapps.suite1337.core.player.FolderAudioSessionController? = null,
            exportDestinationManager: com.danielsapps.suite1337.core.storage.ExportDestinationManager? = null,
            remoteStorageCoordinatorProvider: (() -> com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator?)? = null,
            memoryCacheEvictor: (MemoryCache.Key) -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MediaViewerViewModel(
                context.applicationContext, bucketId, repository, fileOperations, inspector,
                recycleBinManager, settingsPreferences, motionPhotoExtractor, fileTransferManager,
                mediaTagDao, metadataCacheDao, batchRenameDateFixer, scopedStorage,
                imageFormatTranscoder, localAiImageEngine, localAiModelRepository,
                standaloneUri, standaloneMimeType, jellyfinStreamFactoryProvider, mountRegistryProvider,
                playbackProgressStore, folderAudioSessionController, exportDestinationManager,
                remoteStorageCoordinatorProvider, memoryCacheEvictor
            ) as T
        }
    }
}
