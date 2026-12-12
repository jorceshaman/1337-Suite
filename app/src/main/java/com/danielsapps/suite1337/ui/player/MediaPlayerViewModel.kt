package com.danielsapps.suite1337.ui.player

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.PlayerTrackOption
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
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

data class MediaPlayerUiMeta(
    val displayName: String? = null,
    val metadata: MediaMetadataInfo? = null
)

class MediaPlayerViewModel(
    context: Context,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    soundFontPathProvider: () -> String? = { null },
    initialEnginePreference: PlayerEnginePreference = PlayerEnginePreference.AUTO,
    mountRegistryProvider: (() -> com.danielsapps.suite1337.core.explorer.fs.MountRegistry?)? = null
) : ViewModel() {

    val player = HybridMediaPlayer(
        context = context.applicationContext,
        soundFontPathProvider = soundFontPathProvider,
        initialEnginePreference = initialEnginePreference,
        initialMountRegistryProvider = mountRegistryProvider
    )
    val playerState: StateFlow<HybridPlayerState> = player.state

    private val _metaState = MutableStateFlow(MediaPlayerUiMeta())
    val metaState: StateFlow<MediaPlayerUiMeta> = _metaState.asStateFlow()

    init {
        viewModelScope.launch {
            player.state
                .map { it.uri != null && it.isPlaying }
                .distinctUntilChanged()
                .collectLatest { activelyPlaying ->
                    if (activelyPlaying) {
                        while (isActive) {
                            player.pollPlaybackPosition()
                            delay(120L)
                        }
                    } else if (player.state.value.uri != null) {
                        player.pollPlaybackPosition()
                    }
                }
        }
    }

    fun openUri(uri: Uri) {
        storage.tryTakePersistableReadPermission(uri)
        val name = storage.resolveDisplayName(uri)
        _metaState.update { it.copy(displayName = name) }

        viewModelScope.launch {
            val inspected = runCatching { inspector.inspect(uri) }.getOrNull()
            _metaState.update {
                it.copy(
                    displayName = inspected?.fileName ?: name,
                    metadata = inspected
                )
            }
            val videoMimes = listOfNotNull(inspected?.videoStream?.codecMime)
            val audioMimes = inspected?.audioStreams?.map { it.codecMime }.orEmpty()
            val subMimes = inspected?.subtitleTracks?.map { it.mimeType }.orEmpty()
            player.load(
                uri = uri,
                extensionHint = inspected?.containerExtension,
                videoMimeTypes = videoMimes,
                audioMimeTypes = audioMimes,
                subtitleMimeTypes = subMimes,
                startPositionMs = 0L,
                autoPlay = true
            )
        }
    }

    fun setEnginePreference(pref: PlayerEnginePreference) = player.setEnginePreference(pref)
    fun togglePlayPause() = player.togglePlayPause()
    fun pause() = player.pause()
    fun seekTo(ms: Long) = player.seekTo(ms)
    fun jumpBy(deltaMs: Long) {
        val current = player.currentPositionMs()
        val duration = player.state.value.durationMs
        val target = (current + deltaMs).let {
            if (duration > 0L) it.coerceIn(0L, duration) else it.coerceAtLeast(0L)
        }
        player.seekTo(target)
    }

    fun setPlaybackSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    fun selectAudioTrack(option: PlayerTrackOption) = player.selectAudioTrack(option)
    fun selectSubtitleTrack(option: PlayerTrackOption?) = player.selectSubtitleTrack(option)

    override fun onCleared() {
        super.onCleared()
        player.release()
    }

    companion object {
        fun factory(
            context: Context,
            inspector: MediaInspector,
            storage: ScopedMediaStorage,
            soundFontPathProvider: () -> String? = { null },
            initialEnginePreference: PlayerEnginePreference = PlayerEnginePreference.AUTO,
            mountRegistryProvider: (() -> com.danielsapps.suite1337.core.explorer.fs.MountRegistry?)? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MediaPlayerViewModel(
                    context = context,
                    inspector = inspector,
                    storage = storage,
                    soundFontPathProvider = soundFontPathProvider,
                    initialEnginePreference = initialEnginePreference,
                    mountRegistryProvider = mountRegistryProvider
                ) as T
            }
        }
    }
}
