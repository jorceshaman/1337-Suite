package com.danielsapps.suite1337.ui.music.surface

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.tags.AudioTagRepository
import com.danielsapps.suite1337.core.music.tags.CoverArtGrabberClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.music.eq.MusicEqualizerPanel
import com.danielsapps.suite1337.ui.music.smartplaylist.SmartPlaylistEditorSheet
import com.danielsapps.suite1337.ui.music.smartplaylist.SmartPlaylistViewModel
import com.danielsapps.suite1337.ui.music.smartplaylist.SmartPlaylistsContent
import com.danielsapps.suite1337.ui.music.tags.TagEditorSheet

@Composable
fun MusicSurfaceScreen(
    viewModel: MusicSurfaceViewModel,
    smartPlaylistViewModel: SmartPlaylistViewModel,
    localImageLoader: ImageLoader,
    remoteImageLoader: ImageLoader,
    activeRemoteServices: Set<RemoteServiceId>,
    fftSpectrumTap: LazyFftSpectrumTap?,
    audioTagRepository: AudioTagRepository? = null,
    coverArtGrabberClient: CoverArtGrabberClient? = null,
    onRegisterLodTrimCallback: ((level: Int) -> Unit) -> Unit,
    onUnregisterLodTrimCallback: ((level: Int) -> Unit) -> Unit,
    hasMiniPlayerAboveSystemBar: Boolean,
    onBack: () -> Unit,
    onOpenNavidromeMusic: (() -> Unit)? = null,
    onOpenServerSettings: (() -> Unit)? = null,
    listenBrainzConfig: com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig? = null,
    listenBrainzPendingCount: Int = 0,
    onSaveAndValidateListenBrainz: ((com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig) -> Unit)? = null,
    onFlushListenBrainzPending: (() -> Unit)? = null,
    onDisconnectListenBrainz: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val effectsState by viewModel.effectsState.collectAsStateWithLifecycle()
    val smartUiState by smartPlaylistViewModel.uiState.collectAsStateWithLifecycle()
    val navidromeLockout by viewModel.navidromeLockoutState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var editingTagTracks by remember { mutableStateOf<List<MusicTrackEntity>>(emptyList()) }

    val lodCache = remember(localImageLoader, remoteImageLoader) {
        SurfaceBitmapLodCache(
            context = context.applicationContext,
            localImageLoader = localImageLoader,
            remoteImageLoader = remoteImageLoader
        )
    }

    DisposableEffect(lodCache) {
        val trimHandler: (Int) -> Unit = { level -> lodCache.onTrimMemory(level) }
        onRegisterLodTrimCallback(trimHandler)
        onDispose {
            onUnregisterLodTrimCallback(trimHandler)
            lodCache.dispose()
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.consumeStatusMessage()
    }

    LaunchedEffect(smartUiState.statusMessage) {
        val msg = smartUiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        smartPlaylistViewModel.consumeStatusMessage()
    }

    val smartPlaylistsEnabled = settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS)
    val availableModes = remember(smartPlaylistsEnabled) {
        MusicSurfaceMode.entries.filter {
            it != MusicSurfaceMode.SMART_PLAYLISTS || smartPlaylistsEnabled
        }
    }
    val effectiveMode = if (uiState.mode == MusicSurfaceMode.SMART_PLAYLISTS && !smartPlaylistsEnabled) {
        MusicSurfaceMode.SURFACE_2D
    } else {
        uiState.mode
    }

    val subtitle = stringResource(
        R.string.music_surface_subtitle,
        pluralStringResource(R.plurals.music_artists_count, uiState.aggregates.artists.size, uiState.aggregates.artists.size),
        pluralStringResource(R.plurals.music_tracks_count, uiState.tracks.size, uiState.tracks.size)
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.music_surface_title),
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    if (uiState.isScanning) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .size(20.dp)
                        )
                    } else {
                        IconButton(onClick = viewModel::rescanLocalLibrary) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.music_rescan_library)
                            )
                        }
                    }
                    IconButton(onClick = viewModel::openScopeSheet) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = stringResource(R.string.music_scope_settings_cd)
                        )
                    }
                    if (RemoteServiceId.NAVIDROME in activeRemoteServices && onOpenNavidromeMusic != null) {
                        androidx.compose.material3.TextButton(
                            onClick = onOpenNavidromeMusic,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.music_open_navidrome_btn))
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutBanner()
                MusicQuickModeBar(
                    modes = availableModes,
                    activeMode = effectiveMode,
                    onSelectMode = viewModel::selectMode
                )
                if (navidromeLockout.isTripped) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.music_navidrome_auth_paused_banner,
                                    navidromeLockout.errorCode ?: 40
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    onOpenServerSettings?.invoke() ?: viewModel.retryNavidromeAuth()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.music_navidrome_update_creds_btn))
                            }
                        }
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (effectiveMode) {
                MusicSurfaceMode.SURFACE_2D -> {
                    if (uiState.tracks.isEmpty()) {
                        EmptyMusicCatalogState(
                            isScanning = uiState.isScanning,
                            onRescan = viewModel::rescanLocalLibrary,
                            onOpenScope = viewModel::openScopeSheet
                        )
                    } else {
                        MusicSurfaceCanvas(
                            layout = uiState.layout,
                            groupingMode = uiState.groupingMode,
                            lodCache = lodCache,
                            isPopCardOpen = uiState.selectedAlbum != null,
                            onGroupingModeChange = viewModel::setGroupingMode,
                            onOpenAlbumCard = viewModel::openAlbumCard
                        )
                    }
                }

                MusicSurfaceMode.CLASSIC -> {
                    ClassicMusicLibraryView(
                        aggregates = uiState.aggregates,
                        allTracks = uiState.tracks,
                        searchQuery = uiState.searchQuery,
                        localImageLoader = localImageLoader,
                        remoteImageLoader = remoteImageLoader,
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onOpenAlbumCard = viewModel::openAlbumCard,
                        onPlayTracks = viewModel::playTracks,
                        onPlayNext = viewModel::playNext,
                        onAddToQueue = viewModel::addToQueue,
                        onToggleFavorite = viewModel::toggleTrackFavorite,
                        onSetRating = viewModel::setTrackRating,
                        onHideArtist = viewModel::hideArtist,
                        onHideAlbum = viewModel::hideAlbum,
                        onEditTags = { tracks -> editingTagTracks = tracks }
                    )
                }

                MusicSurfaceMode.FOLDERS -> {
                    if (uiState.aggregates.folders.isEmpty()) {
                        EmptyMusicCatalogState(
                            isScanning = uiState.isScanning,
                            onRescan = viewModel::rescanLocalLibrary,
                            onOpenScope = viewModel::openScopeSheet
                        )
                    } else {
                        MusicFoldersView(
                            folders = uiState.aggregates.folders,
                            onPlayFolder = viewModel::playFolder,
                            onPlayNext = viewModel::playNext,
                            onAddToQueue = viewModel::addToQueue
                        )
                    }
                }

                MusicSurfaceMode.SMART_PLAYLISTS -> {
                    SmartPlaylistsContent(
                        uiState = smartUiState,
                        onSelectPlaylist = smartPlaylistViewModel::selectPlaylist,
                        onNewPlaylist = smartPlaylistViewModel::openNewEditor,
                        onEditOrDuplicate = smartPlaylistViewModel::openEditOrDuplicateEditor,
                        onPlaySelected = { shuffle, idx -> smartPlaylistViewModel.playSelected(shuffle, idx) },
                        onPlaySummary = smartPlaylistViewModel::playSummary,
                        onExportM3u8 = { smartPlaylistViewModel.exportSelectedM3u8() },
                        onPlayNext = smartPlaylistViewModel::playNext,
                        onAddToQueue = smartPlaylistViewModel::addToQueue,
                        onToggleFavorite = smartPlaylistViewModel::toggleTrackFavorite,
                        onSetRating = smartPlaylistViewModel::setTrackRating,
                        onRescan = smartPlaylistViewModel::rescanLibrary
                    )
                }

                MusicSurfaceMode.EQUALIZER -> {
                    MusicEqualizerPanel(
                        effectsState = effectsState,
                        fftSpectrumTap = fftSpectrumTap,
                        onSetEqEnabled = viewModel::setEqEnabled,
                        onApplyPreset = viewModel::applyEqPreset,
                        onResetFlat = viewModel::resetEqFlat,
                        onSetBandGain = viewModel::setEqBandGain,
                        onSetPreampDb = viewModel::setPreampDb,
                        onSetSoftLimiterEnabled = viewModel::setSoftLimiterEnabled,
                        onSetBassBoostPercent = viewModel::setBassBoostPercent,
                        onSetTrebleEnhancePercent = viewModel::setTrebleEnhancePercent,
                        onSetVirtualizerPercent = viewModel::setVirtualizerPercent,
                        onSetRoomReverbPreset = viewModel::setRoomReverbPreset,
                        onSetChannelBalancePercent = viewModel::setChannelBalancePercent,
                        onSetMonoDownmix = viewModel::setMonoDownmix,
                        onSaveUserPreset = viewModel::saveUserPreset,
                        onApplyUserPreset = viewModel::applyUserPreset,
                        onDeleteUserPreset = viewModel::deleteUserPreset,
                        onImportAutoEqCurve = viewModel::importAutoEqCurve,
                        onSetReplayGainMode = viewModel::setReplayGainMode,
                        onSetReplayGainPreventClipping = viewModel::setReplayGainPreventClipping,
                        onSetCrossfadeDurationSec = viewModel::setCrossfadeDurationSec,
                        onSetSmoothPauseResumeFade = viewModel::setSmoothPauseResumeFade,
                        onSetAutoOutputProfilesEnabled = viewModel::setAutoOutputProfilesEnabled,
                        onSetPerBluetoothDeviceProfiles = viewModel::setPerBluetoothDeviceProfiles,
                        onSelectOutputProfileForEditing = viewModel::selectOutputProfileForEditing,
                        onSetLevelingMode = viewModel::setLevelingMode,
                        onSetVoiceFocusMode = viewModel::setVoiceFocusMode,
                        onSetVisualizerEnabled = viewModel::setVisualizerEnabled,
                        onSetPeqEnabled = viewModel::setPeqEnabled,
                        onSetPeqPreampDb = viewModel::setPeqPreampDb,
                        onAddPeqBand = viewModel::addPeqBand,
                        onUpdatePeqBand = viewModel::updatePeqBand,
                        onRemovePeqBand = viewModel::removePeqBand,
                        onClearPeqBands = viewModel::clearPeqBands,
                        onSetBs2bPreset = viewModel::setBs2bPreset,
                        onSetBs2bCustomParams = viewModel::setBs2bCustomParams,
                        onSetBitPerfectUsbDacEnabled = viewModel::setBitPerfectUsbDacEnabled
                    )
                }
            }
                }
            }

            // Stage 3 Floating Album Pop-Card over the 2D wall (or from Classic Albums tap)
            uiState.selectedAlbum?.let { album ->
                FloatingAlbumPopCard(
                    album = album,
                    localImageLoader = localImageLoader,
                    remoteImageLoader = remoteImageLoader,
                    onDismiss = viewModel::closeAlbumCard,
                    onPlayAlbum = { startIdx ->
                        viewModel.playTracks("album:${album.albumKey}", album.album, album.tracks, startIdx, false)
                    },
                    onShuffleAlbum = {
                        viewModel.playTracks("album:${album.albumKey}", album.album, album.tracks, 0, true)
                    },
                    onPlayNext = viewModel::playNext,
                    onAddToQueue = viewModel::addToQueue,
                    onSetAlbumRating = { rating -> viewModel.setAlbumRating(album, rating) },
                    onSetTrackRating = viewModel::setTrackRating,
                    onToggleTrackFavorite = viewModel::toggleTrackFavorite,
                    onHideAlbum = { viewModel.hideAlbum(album) },
                    onHideArtist = { viewModel.hideArtist(album.artist) },
                    onEditAlbumTags = { editingTagTracks = album.tracks },
                    onEditTrackTags = { track -> editingTagTracks = listOf(track) },
                    onPinOffline = { tracks -> viewModel.pinNavidromeTracksOffline(tracks) },
                    onDownloadToMusicSuite = { tracks -> viewModel.downloadNavidromeTracksToSuite(tracks) },
                    onStartInstantMix = { track -> viewModel.startNavidromeInstantMix(track) }
                )
            }
        }
    }

    if (uiState.showScopeSheet) {
        MusicScopeSettingsSheet(
            settings = settings,
            discoveredFolders = uiState.discoveredScope.folders,
            activeRemoteServices = activeRemoteServices,
            onSelectSourceFilter = viewModel::setSourceFilter,
            onToggleFolderBucket = viewModel::toggleAllowedFolderBucket,
            onUnhideArtist = viewModel::unhideArtist,
            onUnhideAlbum = viewModel::unhideAlbum,
            onSyncRemoteService = viewModel::syncRemoteService,
            onResetAll = viewModel::resetScopeFilters,
            onDismiss = viewModel::closeScopeSheet,
            eligibleFoldersOnly = FolderVisibilityScope.MUSIC in settings.eligibleFoldersOnlyScopes,
            onSetEligibleFoldersOnly = viewModel::setMusicEligibleFoldersOnly,
            listenBrainzConfig = listenBrainzConfig,
            listenBrainzPendingCount = listenBrainzPendingCount,
            onSaveAndValidateListenBrainz = onSaveAndValidateListenBrainz,
            onFlushListenBrainzPending = onFlushListenBrainzPending,
            onDisconnectListenBrainz = onDisconnectListenBrainz
        )
    }

    if (editingTagTracks.isNotEmpty() && audioTagRepository != null && coverArtGrabberClient != null) {
        TagEditorSheet(
            tracks = editingTagTracks,
            audioTagRepository = audioTagRepository,
            coverArtGrabberClient = coverArtGrabberClient,
            onSaved = { msg ->
                editingTagTracks = emptyList()
                viewModel.postStatusMessage(msg)
            },
            onDismiss = { editingTagTracks = emptyList() }
        )
    }

    smartUiState.editingSpec?.let { editing ->
        SmartPlaylistEditorSheet(
            initialSpec = editing,
            isExistingCustom = smartUiState.customSummaries.any { it.spec.id == editing.id },
            previewCount = smartUiState.editorPreviewCount,
            onPreviewChanged = smartPlaylistViewModel::refreshEditorPreview,
            onSave = smartPlaylistViewModel::saveSmartPlaylist,
            onDelete = if (smartUiState.customSummaries.any { it.spec.id == editing.id }) {
                { smartPlaylistViewModel.deleteSmartPlaylist(editing) }
            } else null,
            onDismiss = smartPlaylistViewModel::dismissEditor
        )
    }
}

/**
 * Compact 1-tap wrapping quick-mode filter bar directly under `AppTopBar` inside `MusicSurfaceScreen`
 * (zero bottom navigation bar; wraps cleanly at `360dp` width and `200%` font scale).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MusicQuickModeBar(
    modes: List<MusicSurfaceMode>,
    activeMode: MusicSurfaceMode,
    onSelectMode: (MusicSurfaceMode) -> Unit
) {
    Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                modes.forEach { mode ->
                    val selected = mode == activeMode
                    val icon = when (mode) {
                        MusicSurfaceMode.SURFACE_2D -> Icons.Rounded.GridView
                        MusicSurfaceMode.CLASSIC -> Icons.Rounded.LibraryMusic
                        MusicSurfaceMode.FOLDERS -> Icons.Rounded.Folder
                        MusicSurfaceMode.SMART_PLAYLISTS -> Icons.Rounded.AutoAwesome
                        MusicSurfaceMode.EQUALIZER -> Icons.Rounded.GraphicEq
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectMode(mode) },
                        leadingIcon = {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(mode.labelRes),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyMusicCatalogState(
    isScanning: Boolean,
    onRescan: () -> Unit,
    onOpenScope: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        Icon(
            imageVector = Icons.Rounded.LibraryMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp)
        )
        Text(
            text = stringResource(
                if (isScanning) R.string.music_rescan_in_progress else R.string.music_empty_title
            ),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(R.string.music_empty_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onRescan,
                enabled = !isScanning,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null)
                Text(
                    text = stringResource(R.string.music_rescan_library),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                onClick = onOpenScope,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null)
                    Text(
                        text = stringResource(R.string.music_scope_settings_cd),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}
