package com.danielsapps.suite1337.core.remote.jellyfin

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import java.io.File

sealed interface JellyfinResolvedPlayback {
    data class LocalPinned(
        val itemId: String,
        val mediaSourceId: String,
        val fileUri: Uri,
        val container: String,
        val durationMs: Long,
        val subtitleFiles: List<Pair<String, File>>
    ) : JellyfinResolvedPlayback

    data class RemoteStream(
        val plan: JellyfinPlaybackPlan,
        val streamUri: Uri,
        val tierState: TwoTierConnectionState
    ) : JellyfinResolvedPlayback
}

/**
 * Resolves offline-pinned Jellyfin files or queries `/Items/{id}/PlaybackInfo` to produce an
 * origin-locked Media3 [MediaSource] supporting Direct Play, remote HLS transcoding, audio track
 * selection, and external `.srt`/`.vtt`/`.ass` subtitle sidecars.
 */
@OptIn(UnstableApi::class)
class JellyfinMedia3StreamFactory(
    private val context: Context,
    private val apiClient: JellyfinApiClient,
    private val offlineDownloadManager: JellyfinOfflineDownloadManager,
    private val settingsPreferences: AppSettingsPreferences,
    private val isCellularOrMeteredProvider: () -> Boolean = { false }
) {

    suspend fun preparePlayback(
        rawJellyfinUri: Uri,
        forceHlsTranscode: Boolean = false,
        overrideMaxBitrateMbps: Int? = null,
        overrideMaxResolutionHeight: Int? = null,
        overrideAudioStreamIndex: Int? = null,
        overrideSubtitleStreamIndex: Int? = null,
        isLiveTv: Boolean = false,
        audioOnlyMode: Boolean = false
    ): JellyfinResolvedPlayback {
        val parsed = JellyfinUriCodec.parseVideoUri(rawJellyfinUri.toString())
            ?: throw IllegalArgumentException("Invalid Jellyfin video URI.")

        // 1. Offline-pinned file takes priority when available and no transcode/live override requested
        if (!forceHlsTranscode && !isLiveTv) {
            val pinned = offlineDownloadManager.resolvePinnedEntry(parsed.serverId, parsed.itemId)
            if (pinned != null) {
                val file = File(pinned.localFilePath)
                if (file.isFile && file.length() > 0L) {
                    val subs = offlineDownloadManager.parseSubtitleFiles(pinned.subtitlePathsSerialized)
                    return JellyfinResolvedPlayback.LocalPinned(
                        itemId = pinned.itemId,
                        mediaSourceId = pinned.mediaSourceId,
                        fileUri = Uri.fromFile(file),
                        container = pinned.container,
                        durationMs = JellyfinProtocol.ticksToMs(pinned.durationTicks),
                        subtitleFiles = subs
                    )
                }
            }
        }

        val settings = settingsPreferences.settingsState.value
        val maxBitrateMbps = overrideMaxBitrateMbps ?: parsed.maxBitrateMbps ?: settings.jellyfinRemoteMaxBitrateMbps
        val maxHeight = overrideMaxResolutionHeight ?: parsed.maxResolutionHeight ?: settings.jellyfinRemoteMaxResolutionHeight
        val audioIdx = overrideAudioStreamIndex ?: parsed.audioStreamIndex
        val subIdx = overrideSubtitleStreamIndex ?: parsed.subtitleStreamIndex

        val (target, playbackInfo) = apiClient.getPlaybackInfo(
            itemId = parsed.itemId,
            maxStreamingBitrateBps = maxBitrateMbps.coerceIn(1, 120).toLong() * 1_000_000L,
            audioStreamIndex = audioIdx,
            subtitleStreamIndex = subIdx,
            forceTranscode = forceHlsTranscode
        )
        val headers = JellyfinAuthHeaderBuilder.buildHeaders(
            config = target.config,
            includeToken = true,
            deviceIdOverride = target.deviceId
        )
        val preferAudioOnly = com.danielsapps.suite1337.core.player.AudioOnlyTrackPolicy
            .shouldPreferJellyfinAudioOnlyTranscode(
                audioOnlyMode = audioOnlyMode,
                tierState = target.tierState,
                isMeteredOrCellular = isCellularOrMeteredProvider()
            )
        val plan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = target.baseUrl,
            itemId = parsed.itemId,
            deviceId = target.deviceId,
            tierState = target.tierState,
            playbackInfo = playbackInfo,
            headers = headers,
            preferredMediaSourceId = parsed.mediaSourceId,
            selectedAudioStreamIndex = audioIdx,
            selectedSubtitleStreamIndex = if (preferAudioOnly) null else subIdx,
            remoteMaxBitrateMbps = maxBitrateMbps,
            remoteMaxResolutionHeight = maxHeight,
            forceHlsTranscode = forceHlsTranscode,
            isLiveTv = isLiveTv,
            preferAudioOnlyTranscode = preferAudioOnly
        )

        val streamUri = Uri.parse(plan.streamUrl)
        ImmichMedia3StreamFactory.registerStreamAuth(streamUri, plan.allowedAuthority, plan.headers)
        plan.externalSubtitles.forEach { sub ->
            ImmichMedia3StreamFactory.registerStreamAuth(Uri.parse(sub.url), plan.allowedAuthority, plan.headers)
        }

        return JellyfinResolvedPlayback.RemoteStream(
            plan = plan,
            streamUri = streamUri,
            tierState = target.tierState
        )
    }

    fun createMediaSource(resolved: JellyfinResolvedPlayback.RemoteStream): MediaSource {
        val factory = ImmichMedia3StreamFactory.buildMediaSourceFactory(
            context = context,
            uri = resolved.streamUri,
            headers = resolved.plan.headers,
            allowedAuthority = resolved.plan.allowedAuthority,
            tierState = resolved.tierState
        )
        val subConfigs = resolved.plan.externalSubtitles.map { extSub ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(extSub.url))
                .setMimeType(extSub.mimeType)
                .setLanguage(extSub.language.ifBlank { null })
                .setLabel(extSub.label)
                .setSelectionFlags(
                    if (resolved.plan.selectedSubtitleStreamIndex == extSub.streamIndex) {
                        C.SELECTION_FLAG_DEFAULT
                    } else 0
                )
                .build()
        }
        val mediaItemBuilder = MediaItem.Builder()
            .setUri(resolved.streamUri)
            .setSubtitleConfigurations(subConfigs)
        if (resolved.plan.mode == JellyfinStreamMode.HLS_TRANSCODE) {
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        return factory.createMediaSource(mediaItemBuilder.build())
    }

    fun createLocalPinnedMediaSource(resolved: JellyfinResolvedPlayback.LocalPinned): MediaItem {
        val subConfigs = resolved.subtitleFiles.map { (label, file) ->
            val mime = when (file.extension.lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
                .setMimeType(mime)
                .setLabel(label)
                .build()
        }
        return MediaItem.Builder()
            .setUri(resolved.fileUri)
            .setSubtitleConfigurations(subConfigs)
            .build()
    }
}
