package com.danielsapps.suite1337.core.music.service

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController
import com.danielsapps.suite1337.core.music.auto.AutoArtworkContentProvider
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.currentLivePositionMs
import com.danielsapps.suite1337.core.player.setRepeatModeFromAuto
import com.danielsapps.suite1337.core.player.setShuffleModeEnabledFromAuto
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Media3 [SimpleBasePlayer] bridging [FolderAudioSessionController] (both `ExoPlayer` AND
 * `LibVLC` `:no-video` fallback streams) plus `LiveReaderAloudController` into `MediaLibrarySession`
 * so Android Auto play/pause, scrubbing, duration, queue skip, shuffle, repeat, and artwork work
 * identically across all containers (`.mp4`, `.mkv`, `.avi`, `.wmv`, `DTS`, trackers, books, radio).
 */
@OptIn(UnstableApi::class)
class HybridMediaSessionPlayer(
    private val sessionLooper: Looper,
    private val controller: FolderAudioSessionController,
    private val readerAloudProvider: () -> LiveReaderAloudController?,
    private val context: Context,
    private val fallbackAppName: String,
    private val connectedPackagesProvider: () -> Set<String> = { emptySet() }
) : SimpleBasePlayer(sessionLooper) {

    private val mainHandler = android.os.Handler(sessionLooper)
    private val sessionAudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    fun notifyControllerStateChanged() {
        if (Looper.myLooper() == sessionLooper) {
            invalidateState()
        } else {
            mainHandler.post { invalidateState() }
        }
    }

    override fun getState(): State {
        val aloud = readerAloudProvider()?.state?.value
        if (aloud != null && aloud.isActive) {
            val commands = Player.Commands.Builder()
                .addAll(
                    COMMAND_PREPARE,
                    COMMAND_PLAY_PAUSE,
                    COMMAND_SEEK_BACK,
                    COMMAND_SEEK_FORWARD,
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    COMMAND_STOP,
                    COMMAND_SET_SPEED_AND_PITCH,
                    COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_TIMELINE,
                    COMMAND_GET_METADATA
                )
                .build()
            val item = MediaItem.Builder()
                .setMediaId(aloud.documentUri ?: "reader_aloud")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(aloud.documentTitle.ifBlank { fallbackAppName })
                        .setArtist(
                            context.getString(
                                R.string.reader_aloud_sentence_counter,
                                aloud.activeSentenceIndex + 1,
                                aloud.sentences.size.coerceAtLeast(1)
                            )
                        )
                        .build()
                )
                .build()
            val data = MediaItemData.Builder("reader_aloud").setMediaItem(item).build()
            return State.Builder()
                .setAvailableCommands(commands)
                .setAudioAttributes(sessionAudioAttributes)
                .setPlayWhenReady(aloud.isPlaying, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(if (aloud.isSynthesizing) STATE_BUFFERING else STATE_READY)
                .setPlaybackParameters(PlaybackParameters(aloud.speed))
                .setPlaylist(listOf(data))
                .setCurrentMediaItemIndex(0)
                .build()
        }

        val s = controller.state.value
        val activeTrack = s.currentTrack
        val commands = Player.Commands.Builder()
            .addAll(
                COMMAND_PREPARE,
                COMMAND_SET_MEDIA_ITEM,
                COMMAND_CHANGE_MEDIA_ITEMS,
                COMMAND_PLAY_PAUSE,
                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                COMMAND_SEEK_TO_MEDIA_ITEM,
                COMMAND_SEEK_BACK,
                COMMAND_SEEK_FORWARD,
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SET_SHUFFLE_MODE,
                COMMAND_SET_REPEAT_MODE,
                COMMAND_STOP,
                COMMAND_SET_SPEED_AND_PITCH,
                COMMAND_GET_CURRENT_MEDIA_ITEM,
                COMMAND_GET_TIMELINE,
                COMMAND_GET_METADATA
            )
            .build()

        val playbackState = when {
            activeTrack == null -> STATE_IDLE
            s.isBuffering -> STATE_BUFFERING
            else -> STATE_READY
        }

        val subtitle = buildString {
            when {
                s.isLiveRadio -> append(s.activeRadioStreamTitle ?: context.getString(R.string.drawer_item_internet_radio))
                s.isVideoAudioHandoff -> append(context.getString(R.string.auto_subtitle_audio_only))
                s.isAudiobookMode -> append(s.currentChapter?.title ?: context.getString(R.string.player_audiobook_label))
                else -> append(s.folderName.ifBlank { fallbackAppName })
            }
            append(" · ")
            append(context.getString(s.activeEngine.labelRes))
        }

        val media3Repeat = when (s.repeatMode) {
            PlaylistEntity.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            PlaylistEntity.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setAudioAttributes(sessionAudioAttributes)
            .setPlayWhenReady(s.isPlaying, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .setPlaybackParameters(PlaybackParameters(s.playbackSpeed))
            .setShuffleModeEnabled(s.shuffleEnabled)
            .setRepeatMode(media3Repeat)
            .setSeekBackIncrementMs(15_000L)
            .setSeekForwardIncrementMs(30_000L)

        if (activeTrack != null) {
            val queue = s.tracks.ifEmpty { listOf(activeTrack) }
            val connectedPkgs = connectedPackagesProvider()
            val itemsData = queue.mapIndexed { idx, track ->
                val isCurrent = idx == s.currentIndex
                val durUs = if (isCurrent && s.durationMs > 0L) {
                    s.durationMs * 1000L
                } else if (track.durationMs > 0L) {
                    track.durationMs * 1000L
                } else {
                    C.TIME_UNSET
                }
                val rawArtSource = when {
                    s.isLiveRadio && isCurrent -> s.activeRadioArtworkUrl
                    else -> track.uri.toString()
                }
                val artKind = when {
                    s.isLiveRadio -> "radio"
                    track.isVideo || s.isVideoAudioHandoff -> "video"
                    s.isAudiobookMode -> "book"
                    else -> "album"
                }
                val localFileExists = when {
                    rawArtSource.isNullOrBlank() -> false
                    rawArtSource.startsWith("http://", true) || rawArtSource.startsWith("https://", true) -> s.isLiveRadio
                    rawArtSource.startsWith("content://", true) -> true
                    rawArtSource.startsWith("file://", true) ->
                        runCatching { java.io.File(android.net.Uri.parse(rawArtSource).path.orEmpty()).isFile }.getOrDefault(false)
                    rawArtSource.startsWith("/") ->
                        runCatching { java.io.File(rawArtSource).isFile }.getOrDefault(false)
                    else -> false
                }
                val isCarConnected = connectedPkgs.any { pkg ->
                    val lower = pkg.lowercase()
                    lower.contains("gearhead") || lower.contains("android.auto") || lower.contains("car.app") || lower.contains("automotive")
                }
                val allowArtUri = localFileExists && (!isCarConnected ||
                    (!track.isHiddenFile && !rawArtSource.orEmpty().startsWith("hidden:")))
                val artUri = if (allowArtUri) {
                    AutoArtworkContentProvider.buildArtworkUri(context, artKind, rawArtSource, track.bucketId)
                } else null
                if (artUri != null && connectedPkgs.isNotEmpty()) {
                    AutoArtworkContentProvider.grantReadPermissionToControllers(context, artUri, connectedPkgs)
                }
                val item = MediaItem.Builder()
                    .setMediaId(track.uri.toString())
                    .setUri(track.uri)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(
                                if (s.isLiveRadio && isCurrent) s.activeRadioStationName ?: track.displayName
                                else track.displayName.substringBeforeLast('.').ifBlank { track.displayName }
                            )
                            .setArtist(if (isCurrent) subtitle else track.bucketName.ifBlank { fallbackAppName })
                            .setAlbumTitle(s.folderName.ifBlank { fallbackAppName })
                            .setArtworkUri(artUri)
                            .build()
                    )
                    .build()
                MediaItemData.Builder("${idx}_${track.uri}")
                    .setMediaItem(item)
                    .setDurationUs(durUs)
                    .setIsSeekable(!s.isLiveRadio)
                    .build()
            }
            val safeIdx = s.currentIndex.coerceIn(0, itemsData.lastIndex)
            builder
                .setPlaylist(itemsData)
                .setCurrentMediaItemIndex(safeIdx)
                .setContentPositionMs { controller.currentLivePositionMs() }
        }
        return builder.build()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val aloud = readerAloudProvider()
        if (aloud == null || !aloud.state.value.isActive) {
            if (controller.state.value.currentTrack != null && !controller.state.value.isPlaying) {
                // Ready for play / resumption without auto-starting prematurely
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> {
        // Actual resolution and playback dispatch occur in MediaLibrarySession.Callback.onSetMediaItems
        return Futures.immediateVoidFuture()
    }

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: MutableList<MediaItem>
    ): ListenableFuture<*> {
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        controller.setShuffleModeEnabledFromAuto(shuffleModeEnabled)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        val mapped = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> PlaylistEntity.REPEAT_ONE
            Player.REPEAT_MODE_ALL -> PlaylistEntity.REPEAT_ALL
            else -> PlaylistEntity.REPEAT_OFF
        }
        controller.setRepeatModeFromAuto(mapped)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val aloud = readerAloudProvider()
        if (aloud != null && aloud.state.value.isActive) {
            if (playWhenReady) aloud.resume() else aloud.pause()
        } else {
            if (playWhenReady) controller.play() else controller.pause()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        val aloud = readerAloudProvider()
        if (aloud != null && aloud.state.value.isActive) {
            when (seekCommand) {
                COMMAND_SEEK_FORWARD, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> aloud.skipNextSentence()
                COMMAND_SEEK_BACK, COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> aloud.skipPreviousSentence()
            }
            return Futures.immediateVoidFuture()
        }
        val s = controller.state.value
        when (seekCommand) {
            COMMAND_SEEK_BACK -> controller.skipBackAudiobook()
            COMMAND_SEEK_FORWARD -> controller.skipForwardAudiobook()
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> {
                if (s.isAudiobookMode || s.isVideoAudioHandoff) {
                    if (s.tracks.size > 1 && s.currentIndex < s.tracks.lastIndex) controller.skipNext()
                    else controller.skipForwardAudiobook()
                } else {
                    controller.skipNext()
                }
            }
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> {
                if (s.isAudiobookMode || s.isVideoAudioHandoff) {
                    if (s.tracks.size > 1 && s.positionMs <= 4_000L && s.currentIndex > 0) controller.skipPrevious()
                    else controller.skipBackAudiobook()
                } else {
                    controller.skipPrevious()
                }
            }
            COMMAND_SEEK_TO_MEDIA_ITEM -> {
                if (mediaItemIndex in s.tracks.indices) {
                    controller.playTrackAt(mediaItemIndex, positionMs.takeIf { it != C.TIME_UNSET })
                }
            }
            else -> {
                if (positionMs != C.TIME_UNSET) {
                    controller.seekTo(positionMs)
                }
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        val aloud = readerAloudProvider()
        if (aloud != null && aloud.state.value.isActive) {
            aloud.selectSpeed(playbackParameters.speed)
        } else {
            controller.setPlaybackSpeed(playbackParameters.speed)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        val aloud = readerAloudProvider()
        if (aloud != null && aloud.state.value.isActive) {
            aloud.stop()
        } else {
            controller.stopSession()
        }
        return Futures.immediateVoidFuture()
    }
}
