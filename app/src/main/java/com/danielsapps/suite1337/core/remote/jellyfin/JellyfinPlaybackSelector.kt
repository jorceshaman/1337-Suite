package com.danielsapps.suite1337.core.remote.jellyfin

import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import java.util.Locale

enum class JellyfinStreamMode(val playMethod: String) {
    DIRECT_PLAY("DirectPlay"),
    HLS_TRANSCODE("Transcode")
}

data class JellyfinExternalSubtitle(
    val streamIndex: Int,
    val url: String,
    val mimeType: String,
    val language: String,
    val label: String,
    val extension: String
)

data class JellyfinPlaybackPlan(
    val itemId: String,
    val mediaSourceId: String,
    val playSessionId: String,
    val mode: JellyfinStreamMode,
    val streamUrl: String,
    val container: String,
    val isLiveStream: Boolean,
    val selectedAudioStreamIndex: Int?,
    val selectedSubtitleStreamIndex: Int?,
    val maxBitrateBps: Long,
    val maxResolutionHeight: Int,
    val externalSubtitles: List<JellyfinExternalSubtitle>,
    val audioStreams: List<JellyfinMediaStream>,
    val subtitleStreams: List<JellyfinMediaStream>,
    val headers: Map<String, String>,
    val allowedAuthority: String
)

/**
 * Pure-Kotlin Jellyfin / Emby playback selector implementing:
 * - **Tier 1 Local Wi-Fi**: prefers **Direct Play** (`/Videos/{id}/stream.{ext}?Static=true`)
 *   when the source is Direct-Play compatible and no explicit downscale cap forces transcoding.
 * - **Tier 2 Remote Web** (or Live TV / incompatible container / bitrate or resolution cap):
 *   selects **HLS Hardware Transcoding** (`/Videos/{id}/master.m3u8`) with bitrate, resolution,
 *   audio stream switching, and external `.srt` / `.vtt` / `.ass` subtitle delivery.
 */
object JellyfinPlaybackSelector {

    private val DIRECT_PLAY_CONTAINERS = setOf("mp4", "m4v", "mkv", "webm", "mov", "ts", "m2ts")
    private val DIRECT_PLAY_VIDEO_CODECS = setOf("h264", "hevc", "h265", "av1", "vp9", "vp8")

    fun buildPlaybackInfoRequestJson(
        maxStreamingBitrateBps: Long,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        forceTranscode: Boolean = false
    ): String = buildString {
        append('{')
        append("\"MaxStreamingBitrate\":").append(maxStreamingBitrateBps.coerceAtLeast(500_000L))
        if (audioStreamIndex != null) {
            append(",\"AudioStreamIndex\":").append(audioStreamIndex)
        }
        if (subtitleStreamIndex != null) {
            append(",\"SubtitleStreamIndex\":").append(subtitleStreamIndex)
        }
        append(",\"EnableDirectPlay\":").append(!forceTranscode)
        append(",\"EnableDirectStream\":").append(!forceTranscode)
        append(",\"EnableTranscoding\":true")
        append(",\"AutoOpenLiveStream\":true")
        append(",\"DeviceProfile\":{")
        append("\"Name\":\"1337 Suite Android\",")
        append("\"MaxStreamingBitrate\":").append(maxStreamingBitrateBps.coerceAtLeast(500_000L)).append(',')
        append("\"DirectPlayProfiles\":[")
        append("{\"Container\":\"mp4,m4v,mkv,webm,mov,ts,m2ts\",\"Type\":\"Video\",")
        append("\"VideoCodec\":\"h264,hevc,av1,vp9,vp8\",")
        append("\"AudioCodec\":\"aac,mp3,opus,flac,ac3,eac3,vorbis,dts\"}")
        append("],")
        append("\"TranscodingProfiles\":[")
        append("{\"Container\":\"ts\",\"Type\":\"Video\",\"VideoCodec\":\"h264,hevc\",")
        append("\"AudioCodec\":\"aac,opus,mp3\",\"Protocol\":\"hls\",\"Context\":\"Streaming\",")
        append("\"MaxAudioChannels\":\"6\",\"MinSegments\":1,\"BreakOnNonKeyFrames\":true}")
        append("],")
        append("\"SubtitleProfiles\":[")
        append("{\"Format\":\"srt\",\"Method\":\"External\"},")
        append("{\"Format\":\"vtt\",\"Method\":\"External\"},")
        append("{\"Format\":\"ass\",\"Method\":\"External\"},")
        append("{\"Format\":\"ssa\",\"Method\":\"External\"},")
        append("{\"Format\":\"srt\",\"Method\":\"Embed\"},")
        append("{\"Format\":\"vtt\",\"Method\":\"Embed\"},")
        append("{\"Format\":\"ass\",\"Method\":\"Embed\"},")
        append("{\"Format\":\"pgssub\",\"Method\":\"Embed\"},")
        append("{\"Format\":\"dvdsub\",\"Method\":\"Embed\"}")
        append("]")
        append('}')
        append('}')
    }

    fun selectPlaybackPlan(
        baseUrl: String,
        itemId: String,
        deviceId: String,
        tierState: TwoTierConnectionState,
        playbackInfo: JellyfinPlaybackInfoResponse,
        headers: Map<String, String>,
        preferredMediaSourceId: String? = null,
        selectedAudioStreamIndex: Int? = null,
        selectedSubtitleStreamIndex: Int? = null,
        remoteMaxBitrateMbps: Int = 8,
        remoteMaxResolutionHeight: Int = 1080,
        forceHlsTranscode: Boolean = false,
        isLiveTv: Boolean = false,
        preferAudioOnlyTranscode: Boolean = false
    ): JellyfinPlaybackPlan {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(baseUrl)
        val authority = extractAuthority(cleanBase)
        val source = playbackInfo.mediaSources.firstOrNull {
            !preferredMediaSourceId.isNullOrBlank() && it.id == preferredMediaSourceId
        } ?: playbackInfo.mediaSources.firstOrNull()
            ?: JellyfinMediaSource(id = preferredMediaSourceId ?: itemId)

        val playSessionId = playbackInfo.playSessionId.ifBlank { "suite1337-${itemId.take(12)}" }
        val maxBitrateBps = remoteMaxBitrateMbps.coerceIn(1, 120).toLong() * 1_000_000L
        val maxHeight = remoteMaxResolutionHeight.coerceIn(360, 2160)

        val videoStream = source.videoStream
        val containerLower = source.container.lowercase(Locale.US)
        val videoCodecLower = videoStream?.codec?.lowercase(Locale.US).orEmpty()
        val codecDirectPlayOk = containerLower in DIRECT_PLAY_CONTAINERS &&
            (videoCodecLower.isEmpty() || videoCodecLower in DIRECT_PLAY_VIDEO_CODECS)
        val exceedsRemoteBitrate = source.bitrateBps > maxBitrateBps
        val exceedsRemoteResolution = (videoStream?.height ?: 0) > maxHeight
        val isLocalWifi = tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL

        val useDirectPlay = !preferAudioOnlyTranscode &&
            !forceHlsTranscode &&
            !isLiveTv &&
            !source.isInfiniteStream &&
            source.supportsDirectPlay &&
            codecDirectPlayOk &&
            (isLocalWifi || (!exceedsRemoteBitrate && !exceedsRemoteResolution))

        val effectiveAudioIdx = selectedAudioStreamIndex
            ?: source.audioStreams.firstOrNull { it.isDefault }?.index
            ?: source.audioStreams.firstOrNull()?.index

        val externalSubs = if (preferAudioOnlyTranscode) {
            emptyList()
        } else {
            resolveExternalSubtitles(
                cleanBase = cleanBase,
                itemId = itemId,
                mediaSource = source
            )
        }

        val effectiveMaxBitrateBps = if (preferAudioOnlyTranscode) {
            com.danielsapps.suite1337.core.player.AudioOnlyTrackPolicy.AUDIO_ONLY_MAX_BITRATE_BPS
        } else maxBitrateBps

        val streamUrl = if (useDirectPlay) {
            val ext = containerLower.replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
            val query = buildList {
                add("Static=true")
                add("mediaSourceId=${JellyfinProtocol.urlEncode(source.id)}")
                add("deviceId=${JellyfinProtocol.urlEncode(JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId))}")
                add("PlaySessionId=${JellyfinProtocol.urlEncode(playSessionId)}")
            }.joinToString("&")
            "$cleanBase/Videos/${JellyfinProtocol.urlEncode(itemId)}/stream.$ext?$query"
        } else if (preferAudioOnlyTranscode) {
            val audioBitrate = com.danielsapps.suite1337.core.player.AudioOnlyTrackPolicy.AUDIO_ONLY_STREAM_BITRATE_BPS
            val query = buildList {
                add("MediaSourceId=${JellyfinProtocol.urlEncode(source.id)}")
                add("DeviceId=${JellyfinProtocol.urlEncode(JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId))}")
                add("PlaySessionId=${JellyfinProtocol.urlEncode(playSessionId)}")
                add("AudioCodec=aac,opus,mp3")
                add("AudioBitrate=$audioBitrate")
                add("MaxStreamingBitrate=$effectiveMaxBitrateBps")
                add("SegmentContainer=ts")
                add("MinSegments=1")
                if (effectiveAudioIdx != null) {
                    add("AudioStreamIndex=$effectiveAudioIdx")
                }
            }.joinToString("&")
            "$cleanBase/Videos/${JellyfinProtocol.urlEncode(itemId)}/master.m3u8?$query"
        } else {
            val serverUrl = source.transcodingUrl?.takeIf { it.isNotBlank() }?.let { raw ->
                val full = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                    raw
                } else {
                    val path = if (raw.startsWith("/")) raw else "/$raw"
                    "$cleanBase$path"
                }
                JellyfinAuthHeaderBuilder.stripApiKeyQueryParam(full)
            }
            if (serverUrl != null && serverUrl.contains("master.m3u8", ignoreCase = true) && !forceHlsTranscode) {
                appendMissingHlsParams(
                    url = serverUrl,
                    audioStreamIndex = effectiveAudioIdx,
                    maxBitrateBps = effectiveMaxBitrateBps,
                    maxHeight = maxHeight,
                    includeCaps = !isLocalWifi || forceHlsTranscode
                )
            } else {
                val videoBitrate = (maxBitrateBps - 192_000L).coerceAtLeast(350_000L)
                val query = buildList {
                    add("MediaSourceId=${JellyfinProtocol.urlEncode(source.id)}")
                    add("DeviceId=${JellyfinProtocol.urlEncode(JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId))}")
                    add("PlaySessionId=${JellyfinProtocol.urlEncode(playSessionId)}")
                    add("VideoCodec=h264,hevc")
                    add("AudioCodec=aac,opus,mp3")
                    add("SegmentContainer=ts")
                    add("MinSegments=1")
                    add("BreakOnNonKeyFrames=True")
                    add("MaxStreamingBitrate=$maxBitrateBps")
                    add("VideoBitrate=$videoBitrate")
                    add("MaxHeight=$maxHeight")
                    if (effectiveAudioIdx != null) {
                        add("AudioStreamIndex=$effectiveAudioIdx")
                    }
                    if (selectedSubtitleStreamIndex != null) {
                        // Burn-in only for image-based subtitles (PGS/DVD); text subs (.srt/.vtt/.ass) deliver externally.
                        val sub = source.subtitleStreams.firstOrNull { it.index == selectedSubtitleStreamIndex }
                        if (sub != null && !sub.isTextSubtitle) {
                            add("SubtitleStreamIndex=$selectedSubtitleStreamIndex")
                            add("SubtitleMethod=Encode")
                        }
                    }
                }.joinToString("&")
                "$cleanBase/Videos/${JellyfinProtocol.urlEncode(itemId)}/master.m3u8?$query"
            }
        }

        return JellyfinPlaybackPlan(
            itemId = itemId,
            mediaSourceId = source.id,
            playSessionId = playSessionId,
            mode = if (useDirectPlay) JellyfinStreamMode.DIRECT_PLAY else JellyfinStreamMode.HLS_TRANSCODE,
            streamUrl = streamUrl,
            container = if (useDirectPlay) containerLower else "m3u8",
            isLiveStream = isLiveTv || source.isInfiniteStream,
            selectedAudioStreamIndex = effectiveAudioIdx,
            selectedSubtitleStreamIndex = selectedSubtitleStreamIndex,
            maxBitrateBps = effectiveMaxBitrateBps,
            maxResolutionHeight = maxHeight,
            externalSubtitles = externalSubs,
            audioStreams = source.audioStreams,
            subtitleStreams = source.subtitleStreams,
            headers = headers,
            allowedAuthority = authority
        )
    }

    fun resolveExternalSubtitles(
        cleanBase: String,
        itemId: String,
        mediaSource: JellyfinMediaSource
    ): List<JellyfinExternalSubtitle> {
        val base = JellyfinProtocol.normalizeBaseUrl(cleanBase)
        return mediaSource.subtitleStreams
            .filter { it.isTextSubtitle }
            .map { sub ->
                val ext = sub.subtitleExtension
                val url = if (!sub.deliveryUrl.isNullOrBlank()) {
                    val raw = if (sub.deliveryUrl.startsWith("http://", true) || sub.deliveryUrl.startsWith("https://", true)) {
                        sub.deliveryUrl
                    } else {
                        val path = if (sub.deliveryUrl.startsWith("/")) sub.deliveryUrl else "/${sub.deliveryUrl}"
                        "$base$path"
                    }
                    JellyfinAuthHeaderBuilder.stripApiKeyQueryParam(raw)
                } else {
                    "$base/Videos/${JellyfinProtocol.urlEncode(itemId)}/" +
                        "${JellyfinProtocol.urlEncode(mediaSource.id)}/Subtitles/${sub.index}/0/Stream.$ext"
                }
                JellyfinExternalSubtitle(
                    streamIndex = sub.index,
                    url = url,
                    mimeType = sub.subtitleMimeType,
                    language = sub.language,
                    label = sub.displayTitle.ifBlank { sub.language.uppercase(Locale.US).ifBlank { "Subtitle ${sub.index}" } },
                    extension = ext
                )
            }
    }

    private fun appendMissingHlsParams(
        url: String,
        audioStreamIndex: Int?,
        maxBitrateBps: Long,
        maxHeight: Int,
        includeCaps: Boolean
    ): String {
        val lower = url.lowercase(Locale.US)
        val extras = mutableListOf<String>()
        if (audioStreamIndex != null && !lower.contains("audiostreamindex=")) {
            extras += "AudioStreamIndex=$audioStreamIndex"
        }
        if (includeCaps && !lower.contains("maxstreamingbitrate=")) {
            extras += "MaxStreamingBitrate=$maxBitrateBps"
        }
        if (includeCaps && !lower.contains("maxheight=")) {
            extras += "MaxHeight=$maxHeight"
        }
        if (extras.isEmpty()) return url
        val sep = if ('?' in url) '&' else '?'
        return "$url$sep${extras.joinToString("&")}"
    }

    private fun extractAuthority(baseUrl: String): String {
        val afterScheme = baseUrl.substringAfter("://", baseUrl)
        return afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    }
}
