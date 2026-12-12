package com.danielsapps.suite1337.core.media

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.DeviceCodecCapabilityChecker
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import java.util.Locale

enum class CompatibilitySeverity {
    BLOCKING,
    ADVISORY
}

sealed interface CompatibilityQuickFix {
    val chipLabel: UiText

    data class SwitchContainer(val container: ContainerFormat) : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(
            R.string.compat_fix_switch_format,
            container.extension.uppercase(Locale.US)
        )
    }

    data class SwitchVideoCodec(val codec: VideoCodecOption) : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(
            R.string.compat_fix_convert_video,
            codec.label.substringBefore(" (")
        )
    }

    data class SwitchAudioCodec(val codec: AudioCodecOption) : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(
            R.string.compat_fix_convert_audio,
            codec.label.substringBefore(" (")
        )
    }

    data object BurnInSubtitles : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(R.string.compat_fix_burn_subtitles)
    }

    data object StripSubtitles : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(R.string.compat_fix_remove_subtitles)
    }

    data object EnableHdrToSdrToneMap : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(R.string.compat_fix_hdr_to_sdr)
    }

    data object MuteAudio : CompatibilityQuickFix {
        override val chipLabel: UiText = UiText.StringResource(R.string.compat_fix_remove_audio)
    }
}

data class CompatibilityIssue(
    val id: String,
    val severity: CompatibilitySeverity,
    val title: UiText,
    val message: UiText,
    val quickFixes: List<CompatibilityQuickFix> = emptyList()
)

enum class ExportEngineTarget(
    @param:StringRes @get:StringRes val badgeLabelRes: Int
) {
    MEDIA3_HARDWARE(R.string.compat_engine_hw),
    FFMPEG_GPL(R.string.compat_engine_sw)
}

data class EngineRoutingDecision(
    val target: ExportEngineTarget,
    val muxerOrEncoderLabel: UiText,
    val reason: UiText
)

data class CompatibilityReport(
    val issues: List<CompatibilityIssue>,
    val routing: EngineRoutingDecision
) {
    val blockingIssues: List<CompatibilityIssue>
        get() = issues.filter { it.severity == CompatibilitySeverity.BLOCKING }

    val advisoryIssues: List<CompatibilityIssue>
        get() = issues.filter { it.severity == CompatibilitySeverity.ADVISORY }

    val isExportBlocked: Boolean
        get() = blockingIssues.isNotEmpty()
}

data class StudioCompatibilityInput(
    val container: ContainerFormat,
    val videoCodec: VideoCodecOption,
    val audioCodec: AudioCodecOption,
    val extractAudioOnly: Boolean,
    val hasCoverImageToVideo: Boolean,
    val hdrToSdrToneMap: Boolean,
    val subtitleAction: StudioSubtitleAction,
    val hasExternalSubtitle: Boolean,
    val externalSubtitleExtension: String? = null,
    val selectedAudioTrackIndex: Int = 0,
    val selectedSubtitleTrackIndex: Int = 0,
    val hasComplexFfmpegFilters: Boolean = false,
    val hasMultiCutRipple: Boolean = false
)

/**
 * Real-time container, video codec, audio codec, subtitle format, and 10-bit HDR compatibility
 * validator + hardware/software encoder router for the unified `MediaStudioScreen`.
 */
object ContainerCodecCompatibilityGuard {

    fun evaluate(
        input: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        capabilities: EncoderCapabilitySnapshot = DeviceCodecCapabilityChecker.encoderCapabilities
    ): CompatibilityReport {
        val issues = mutableListOf<CompatibilityIssue>()
        val isAudioOnlyOutput = input.extractAudioOnly || input.container.isAudioOnly
        val hasSourceVideo = source?.hasVideo == true
        val effectiveHasVideo = (!isAudioOnlyOutput && (hasSourceVideo || input.hasCoverImageToVideo))
        val effectiveHasAudio = (source?.hasAudio != false) && input.audioCodec != AudioCodecOption.MUTE && !input.container.isAnimatedImage

        val effectiveVideoTag = resolveEffectiveVideoTag(input.videoCodec, source?.videoStream, input.hasCoverImageToVideo)
        val selectedAudioStream = source?.audioStreams?.getOrNull(input.selectedAudioTrackIndex) ?: source?.audioStream
        val effectiveAudioTag = resolveEffectiveAudioTag(input.audioCodec, selectedAudioStream, source?.isTrackerOrMidi == true)

        // 1. Video stream vs Container checks
        if (effectiveHasVideo && !input.container.isAnimatedImage) {
            if (input.container.isAudioOnly) {
                issues += CompatibilityIssue(
                    id = "video_in_audio_container",
                    severity = CompatibilitySeverity.BLOCKING,
                    title = UiText.StringResource(R.string.compat_issue_audio_only_title),
                    message = UiText.StringResource(
                        R.string.compat_issue_audio_only_msg,
                        UiText.StringResource(input.container.labelRes)
                    ),
                    quickFixes = listOf(
                        CompatibilityQuickFix.SwitchContainer(ContainerFormat.MP4),
                        CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV)
                    )
                )
            } else {
                validateVideoInContainer(
                    container = input.container,
                    videoTag = effectiveVideoTag,
                    requestedCodec = input.videoCodec,
                    capabilities = capabilities,
                    issues = issues
                )
            }
        }

        // 2. Audio stream vs Container checks
        if (effectiveHasAudio) {
            validateAudioInContainer(
                container = input.container,
                audioTag = effectiveAudioTag,
                requestedCodec = input.audioCodec,
                isAudioOnlyOutput = isAudioOnlyOutput,
                issues = issues
            )
        } else if (input.container.isAnimatedImage && input.audioCodec != AudioCodecOption.MUTE && source?.hasAudio == true) {
            val extUpper = input.container.extension.uppercase(Locale.US)
            issues += CompatibilityIssue(
                id = "animated_mutes_audio",
                severity = CompatibilitySeverity.ADVISORY,
                title = UiText.StringResource(R.string.compat_issue_animated_no_audio_title, extUpper),
                message = UiText.StringResource(R.string.compat_issue_animated_no_audio_msg, extUpper),
                quickFixes = listOf(CompatibilityQuickFix.MuteAudio)
            )
        }

        // 3. Subtitle compatibility checks
        val activeSubtitle = resolveActiveSubtitleInfo(input, source)
        if (effectiveHasVideo && !input.container.isAnimatedImage && activeSubtitle != null && input.subtitleAction == StudioSubtitleAction.COPY_SOFT) {
            validateSubtitleInContainer(
                container = input.container,
                subtitle = activeSubtitle,
                issues = issues
            )
        }

        // 4. 10-bit HDR compatibility checks
        val sourceIsHdr = source?.videoStream?.isTenBitOrHdr == true
        if (effectiveHasVideo && sourceIsHdr && !input.hdrToSdrToneMap) {
            validateHdrCompatibility(
                container = input.container,
                videoTag = effectiveVideoTag,
                requestedCodec = input.videoCodec,
                capabilities = capabilities,
                issues = issues
            )
        }

        val routing = decideEngineRouting(
            input = input,
            source = source,
            effectiveVideoTag = effectiveVideoTag,
            effectiveAudioTag = effectiveAudioTag,
            isAudioOnlyOutput = isAudioOnlyOutput,
            capabilities = capabilities
        )

        return CompatibilityReport(issues = issues, routing = routing)
    }

    private fun validateVideoInContainer(
        container: ContainerFormat,
        videoTag: String,
        requestedCodec: VideoCodecOption,
        capabilities: EncoderCapabilitySnapshot,
        issues: MutableList<CompatibilityIssue>
    ) {
        // APV requires Android 16 (API 36) hardware support
        if (requestedCodec == VideoCodecOption.APV && !capabilities.supportsEncoder(
                DeviceCodecCapabilityChecker.MIME_APV)) {
            issues += CompatibilityIssue(
                id = "apv_unsupported_device",
                severity = CompatibilitySeverity.BLOCKING,
                title = UiText.StringResource(R.string.compat_issue_apv_unsupported_title),
                message = UiText.StringResource(R.string.compat_issue_apv_unsupported_msg),
                quickFixes = listOf(
                    CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.HEVC),
                    CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.H264)
                )
            )
        }

        when (container) {
            ContainerFormat.MP4, ContainerFormat.M4V -> {
                val allowed = setOf("h264", "hevc", "av1", "apv", "mpeg4")
                if (videoTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "mp4_video_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_mp4_video_title,
                            videoTag.uppercase(Locale.US),
                            container.extension
                        ),
                        message = UiText.StringResource(R.string.compat_issue_mp4_video_msg, container.extension),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.H264),
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.HEVC)
                        )
                    )
                }
            }
            ContainerFormat.WEBM -> {
                val allowed = setOf("vp8", "vp9", "av1")
                if (videoTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "webm_video_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_webm_video_title,
                            videoTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_webm_video_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.VP9),
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.AV1),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV)
                        )
                    )
                }
            }
            ContainerFormat.MOV -> {
                val allowed = setOf("h264", "hevc", "prores", "mpeg4")
                if (videoTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "mov_video_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_mov_video_title,
                            videoTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_mov_video_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.HEVC),
                            CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.PRORES)
                        )
                    )
                }
            }
            ContainerFormat.MKV -> {
                // Universal lossless container: all video codecs allowed!
            }
            else -> Unit
        }
    }

    private fun validateAudioInContainer(
        container: ContainerFormat,
        audioTag: String,
        requestedCodec: AudioCodecOption,
        isAudioOnlyOutput: Boolean,
        issues: MutableList<CompatibilityIssue>
    ) {
        if (audioTag == "none") return

        when (container) {
            ContainerFormat.MP4, ContainerFormat.M4V -> {
                val allowed = setOf("aac", "opus", "flac", "ac3", "eac3", "mp3")
                if (audioTag !in allowed) {
                    val tagUpper = audioTag.uppercase(Locale.US)
                    issues += CompatibilityIssue(
                        id = "mp4_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_mp4_audio_title,
                            tagUpper,
                            container.extension
                        ),
                        message = UiText.StringResource(
                            R.string.compat_issue_mp4_audio_msg,
                            container.extension,
                            tagUpper
                        ),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.AAC),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.OPUS)
                        )
                    )
                }
            }
            ContainerFormat.WEBM -> {
                val allowed = setOf("opus", "vorbis")
                if (audioTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "webm_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_webm_audio_title,
                            audioTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_webm_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.OPUS),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV)
                        )
                    )
                }
            }
            ContainerFormat.MOV -> {
                val allowed = setOf("aac", "alac", "pcm", "mp3")
                if (audioTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "mov_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_mov_audio_title,
                            audioTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_mov_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.AAC),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.ALAC),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV)
                        )
                    )
                }
            }
            ContainerFormat.M4A -> {
                val allowed = setOf("aac", "alac", "flac")
                if (audioTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "m4a_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_m4a_audio_title,
                            audioTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_m4a_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.AAC),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.ALAC),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.FLAC)
                        )
                    )
                }
            }
            ContainerFormat.OPUS -> {
                if (audioTag != "opus") {
                    issues += CompatibilityIssue(
                        id = "opus_container_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_opus_audio_title),
                        message = UiText.StringResource(R.string.compat_issue_opus_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.OPUS),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.OPUS_OGG)
                        )
                    )
                }
            }
            ContainerFormat.OPUS_OGG -> {
                val allowed = setOf("opus", "vorbis", "flac")
                if (audioTag !in allowed) {
                    issues += CompatibilityIssue(
                        id = "ogg_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_ogg_audio_title,
                            audioTag.uppercase(Locale.US)
                        ),
                        message = UiText.StringResource(R.string.compat_issue_ogg_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.OPUS),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.VORBIS),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.FLAC)
                        )
                    )
                }
            }
            ContainerFormat.FLAC -> {
                if (audioTag != "flac") {
                    issues += CompatibilityIssue(
                        id = "flac_container_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_flac_audio_title),
                        message = UiText.StringResource(R.string.compat_issue_flac_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.FLAC),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.M4A)
                        )
                    )
                }
            }
            ContainerFormat.MP3 -> {
                if (audioTag != "mp3") {
                    issues += CompatibilityIssue(
                        id = "mp3_container_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_mp3_audio_title),
                        message = UiText.StringResource(R.string.compat_issue_mp3_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.MP3),
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.M4A)
                        )
                    )
                }
            }
            ContainerFormat.WAV -> {
                if (audioTag != "pcm") {
                    issues += CompatibilityIssue(
                        id = "wav_container_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_wav_audio_title),
                        message = UiText.StringResource(R.string.compat_issue_wav_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.PCM_16),
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.PCM_24)
                        )
                    )
                }
            }
            ContainerFormat.AC3 -> {
                if (audioTag != "ac3") {
                    issues += CompatibilityIssue(
                        id = "ac3_container_audio_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_ac3_audio_title),
                        message = UiText.StringResource(R.string.compat_issue_ac3_audio_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.AC3),
                            CompatibilityQuickFix.SwitchContainer(if (isAudioOnlyOutput) ContainerFormat.M4A else ContainerFormat.MKV)
                        )
                    )
                }
            }
            ContainerFormat.MKV -> {
                // Universal lossless container: all audio codecs allowed
            }
            else -> Unit
        }
    }

    private fun validateSubtitleInContainer(
        container: ContainerFormat,
        subtitle: SubtitleProbeDescriptor,
        issues: MutableList<CompatibilityIssue>
    ) {
        when (container) {
            ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.MOV -> {
                if (subtitle.isBitmap) {
                    issues += CompatibilityIssue(
                        id = "mp4_bitmap_subs",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(
                            R.string.compat_issue_bitmap_subs_title,
                            subtitle.label,
                            container.extension
                        ),
                        message = UiText.StringResource(R.string.compat_issue_bitmap_subs_msg, container.extension),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.BurnInSubtitles,
                            CompatibilityQuickFix.StripSubtitles
                        )
                    )
                } else if (subtitle.isAssOrSsa) {
                    issues += CompatibilityIssue(
                        id = "mp4_ass_subs",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_ass_subs_title, container.extension),
                        message = UiText.StringResource(R.string.compat_issue_ass_subs_msg, container.extension),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.BurnInSubtitles,
                            CompatibilityQuickFix.StripSubtitles
                        )
                    )
                }
            }
            ContainerFormat.WEBM -> {
                if (subtitle.isBitmap || subtitle.isAssOrSsa || !subtitle.isWebVttCompatible) {
                    issues += CompatibilityIssue(
                        id = "webm_subs_incompatible",
                        severity = CompatibilitySeverity.BLOCKING,
                        title = UiText.StringResource(R.string.compat_issue_webm_subs_title, subtitle.label),
                        message = UiText.StringResource(R.string.compat_issue_webm_subs_msg),
                        quickFixes = listOf(
                            CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV),
                            CompatibilityQuickFix.BurnInSubtitles,
                            CompatibilityQuickFix.StripSubtitles
                        )
                    )
                }
            }
            ContainerFormat.MKV -> Unit
            else -> Unit
        }
    }

    private fun validateHdrCompatibility(
        container: ContainerFormat,
        videoTag: String,
        requestedCodec: VideoCodecOption,
        capabilities: EncoderCapabilitySnapshot,
        issues: MutableList<CompatibilityIssue>
    ) {
        if (container.isAnimatedImage || videoTag == "vp8") {
            issues += CompatibilityIssue(
                id = "hdr_8bit_only_target",
                severity = CompatibilitySeverity.BLOCKING,
                title = UiText.StringResource(
                    R.string.compat_issue_hdr_8bit_title,
                    UiText.StringResource(container.labelRes)
                ),
                message = UiText.StringResource(
                    R.string.compat_issue_hdr_8bit_msg,
                    videoTag.uppercase(Locale.US)
                ),
                quickFixes = listOf(
                    CompatibilityQuickFix.EnableHdrToSdrToneMap
                )
            )
            return
        }

        if (videoTag == "h264" && requestedCodec != VideoCodecOption.MATCH_SOURCE) {
            issues += CompatibilityIssue(
                id = "hdr_h264_warning",
                severity = CompatibilitySeverity.BLOCKING,
                title = UiText.StringResource(R.string.compat_issue_hdr_h264_title),
                message = UiText.StringResource(R.string.compat_issue_hdr_h264_msg),
                quickFixes = listOf(
                    CompatibilityQuickFix.EnableHdrToSdrToneMap,
                    CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.HEVC),
                    CompatibilityQuickFix.SwitchVideoCodec(VideoCodecOption.AV1)
                )
            )
            return
        }

        val targetMime = requestedCodec.media3Mime
        if (requestedCodec != VideoCodecOption.MATCH_SOURCE &&
            targetMime != null &&
            !capabilities.supports10BitEncoder(targetMime)
        ) {
            issues += CompatibilityIssue(
                id = "hdr_sw_fallback_advisory",
                severity = CompatibilitySeverity.ADVISORY,
                title = UiText.StringResource(
                    R.string.compat_issue_hdr_sw_advisory_title,
                    UiText.StringResource(requestedCodec.labelRes)
                ),
                message = UiText.StringResource(R.string.compat_issue_hdr_sw_advisory_msg),
                quickFixes = listOf(
                    CompatibilityQuickFix.EnableHdrToSdrToneMap
                )
            )
        }
    }

    private fun decideEngineRouting(
        input: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        effectiveVideoTag: String,
        effectiveAudioTag: String,
        isAudioOnlyOutput: Boolean,
        capabilities: EncoderCapabilitySnapshot
    ): EngineRoutingDecision {
        // Complex filters, tracker/MIDI, multi-cut, subtitles burn-in, cover art, MKV/MOV/FLAC/MP3/AC3/GIF/WebP -> FFmpeg GPL
        if (source?.isTrackerOrMidi == true) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(R.string.compat_route_tracker_label),
                reason = UiText.StringResource(R.string.compat_route_tracker_reason)
            )
        }
        if (input.hasComplexFfmpegFilters || input.hasCoverImageToVideo) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(
                    R.string.compat_route_filters_label,
                    encoderSummaryUiText(input, isAudioOnlyOutput)
                ),
                reason = UiText.StringResource(R.string.compat_route_filters_reason)
            )
        }
        if (input.subtitleAction == StudioSubtitleAction.BURN_IN ||
            input.hasExternalSubtitle ||
            (!isAudioOnlyOutput &&
                input.subtitleAction == StudioSubtitleAction.COPY_SOFT &&
                source?.subtitleTracks?.isNotEmpty() == true)
        ) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(R.string.compat_route_subs_label),
                reason = UiText.StringResource(R.string.compat_route_subs_reason)
            )
        }
        if (input.container in setOf(
                ContainerFormat.MKV,
                ContainerFormat.MOV,
                ContainerFormat.FLAC,
                ContainerFormat.MP3,
                ContainerFormat.AC3,
                ContainerFormat.GIF,
                ContainerFormat.WEBP,
                ContainerFormat.AVI,
                ContainerFormat.WMV,
                ContainerFormat.FLV,
                ContainerFormat.TS
            )
        ) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(
                    R.string.compat_route_container_label,
                    UiText.StringResource(
                        R.string.compat_codec_pair_container,
                        input.container.extension.uppercase(Locale.US),
                        encoderSummaryUiText(input, isAudioOnlyOutput)
                    )
                ),
                reason = UiText.StringResource(
                    R.string.compat_route_container_reason,
                    UiText.StringResource(input.container.labelRes)
                )
            )
        }

        // Check Media3 muxer eligibility + hardware encoder availability
        val videoNeedsEncode = !isAudioOnlyOutput && input.videoCodec != VideoCodecOption.MATCH_SOURCE
        val videoMime = input.videoCodec.media3Mime
        val hasHwOrMediaCodecVideo = !videoNeedsEncode || (videoMime != null && capabilities.supportsEncoder(videoMime))
        if (!hasHwOrMediaCodecVideo) {
            val vName = input.videoCodec.label.substringBefore(" (")
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(R.string.compat_route_no_hw_video_label, vName),
                reason = UiText.StringResource(
                    R.string.compat_route_no_hw_video_reason,
                    UiText.StringResource(input.videoCodec.labelRes)
                )
            )
        }

        val audioNeedsEncode = input.audioCodec != AudioCodecOption.MATCH_SOURCE && input.audioCodec != AudioCodecOption.MUTE
        val audioMime = input.audioCodec.media3Mime
        val hasMediaCodecAudio = !audioNeedsEncode ||
            input.audioCodec == AudioCodecOption.PCM_16 ||
            (audioMime != null && capabilities.supportsEncoder(audioMime))
        if (!hasMediaCodecAudio || input.audioCodec in setOf(
                AudioCodecOption.FLAC,
                AudioCodecOption.ALAC,
                AudioCodecOption.MP3,
                AudioCodecOption.VORBIS,
                AudioCodecOption.AC3,
                AudioCodecOption.EAC3,
                AudioCodecOption.PCM_24
            )
        ) {
            val aName = input.audioCodec.label.substringBefore(" (")
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(R.string.compat_route_audio_sw_label, aName),
                reason = UiText.StringResource(
                    R.string.compat_route_audio_sw_reason,
                    UiText.StringResource(input.audioCodec.labelRes)
                )
            )
        }

        val media3Muxer = when (input.container) {
            ContainerFormat.MP4, ContainerFormat.M4V -> "MP4"
            ContainerFormat.M4A -> if (effectiveAudioTag == "aac") "M4A" else null
            ContainerFormat.WEBM -> if (effectiveVideoTag in setOf("vp8", "vp9") && effectiveAudioTag in setOf("opus", "vorbis", "none")) "WebM" else null
            ContainerFormat.OPUS, ContainerFormat.OPUS_OGG -> if (effectiveAudioTag == "opus") "OGG" else null
            ContainerFormat.WAV -> if (input.audioCodec == AudioCodecOption.PCM_16) "WAV" else null
            else -> null
        }

        if (media3Muxer == null) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(
                    R.string.compat_route_mux_sw_label,
                    encoderSummaryUiText(input, isAudioOnlyOutput)
                ),
                reason = UiText.StringResource(R.string.compat_route_mux_sw_reason)
            )
        }

        // Source HDR 10-bit without 10-bit hardware encoder routes to FFmpeg
        if (!isAudioOnlyOutput && source?.videoStream?.isTenBitOrHdr == true && videoNeedsEncode && videoMime != null && !capabilities.supports10BitEncoder(videoMime)) {
            return EngineRoutingDecision(
                target = ExportEngineTarget.FFMPEG_GPL,
                muxerOrEncoderLabel = UiText.StringResource(
                    R.string.compat_route_hdr_sw_label,
                    input.videoCodec.label.substringBefore(" (")
                ),
                reason = UiText.StringResource(R.string.compat_route_hdr_sw_reason)
            )
        }

        val hasHwVideo = !isAudioOnlyOutput && videoMime != null && capabilities.supportsHardwareEncoder(videoMime)
        return EngineRoutingDecision(
            target = ExportEngineTarget.MEDIA3_HARDWARE,
            muxerOrEncoderLabel = UiText.StringResource(
                if (hasHwVideo) R.string.compat_route_hw_fast_label else R.string.compat_route_hw_fast_label_direct,
                media3Muxer
            ),
            reason = UiText.StringResource(R.string.compat_route_hw_fast_reason)
        )
    }

    private fun encoderSummaryUiText(input: StudioCompatibilityInput, isAudioOnly: Boolean): UiText {
        val videoPart: UiText? = when {
            isAudioOnly -> null
            input.videoCodec == VideoCodecOption.MATCH_SOURCE -> UiText.StringResource(R.string.compat_codec_copy_tag)
            else -> UiText.DynamicString(input.videoCodec.label.substringBefore(" ("))
        }
        val audioPart: UiText = when (input.audioCodec) {
            AudioCodecOption.MUTE -> UiText.StringResource(R.string.compat_audio_off)
            AudioCodecOption.MATCH_SOURCE -> UiText.StringResource(R.string.compat_codec_copy_tag)
            else -> UiText.DynamicString(input.audioCodec.label.substringBefore(" ("))
        }
        return if (videoPart != null) {
            UiText.StringResource(R.string.compat_codec_pair_format, videoPart, audioPart)
        } else {
            audioPart
        }
    }

    private fun resolveEffectiveVideoTag(
        requested: VideoCodecOption,
        source: VideoStreamInfo?,
        hasCoverImageToVideo: Boolean
    ): String {
        if (hasCoverImageToVideo && requested == VideoCodecOption.MATCH_SOURCE) return "h264"
        return when (requested) {
            VideoCodecOption.H264 -> "h264"
            VideoCodecOption.HEVC -> "hevc"
            VideoCodecOption.AV1 -> "av1"
            VideoCodecOption.VP9 -> "vp9"
            VideoCodecOption.VP8 -> "vp8"
            VideoCodecOption.APV -> "apv"
            VideoCodecOption.PRORES -> "prores"
            VideoCodecOption.MATCH_SOURCE -> normalizeVideoTag(source?.codecNameRaw ?: source?.codecMime)
        }
    }

    private fun resolveEffectiveAudioTag(
        requested: AudioCodecOption,
        source: AudioStreamInfo?,
        isTrackerOrMidi: Boolean
    ): String {
        if (isTrackerOrMidi && requested == AudioCodecOption.MATCH_SOURCE) return "pcm"
        return when (requested) {
            AudioCodecOption.MUTE -> "none"
            AudioCodecOption.AAC -> "aac"
            AudioCodecOption.OPUS -> "opus"
            AudioCodecOption.VORBIS -> "vorbis"
            AudioCodecOption.FLAC -> "flac"
            AudioCodecOption.ALAC -> "alac"
            AudioCodecOption.MP3 -> "mp3"
            AudioCodecOption.PCM_16, AudioCodecOption.PCM_24 -> "pcm"
            AudioCodecOption.AC3 -> "ac3"
            AudioCodecOption.EAC3 -> "eac3"
            AudioCodecOption.MATCH_SOURCE -> normalizeAudioTag(source?.codecNameRaw ?: source?.codecMime)
        }
    }

    private fun normalizeVideoTag(raw: String?): String {
        val s = raw.orEmpty().lowercase(Locale.US)
        return when {
            s.contains("264") || s.contains("avc") -> "h264"
            s.contains("265") || s.contains("hevc") -> "hevc"
            s.contains("av1") || s.contains("av01") -> "av1"
            s.contains("vp9") -> "vp9"
            s.contains("vp8") -> "vp8"
            s.contains("apv") -> "apv"
            s.contains("prores") -> "prores"
            s.contains("mpeg4") || s.contains("mp4v") -> "mpeg4"
            s.contains("mpeg2") -> "mpeg2"
            s.contains("wmv") || s.contains("vc1") -> "wmv"
            s.isBlank() -> "h264"
            else -> s.substringAfter('/')
        }
    }

    private fun normalizeAudioTag(raw: String?): String {
        val s = raw.orEmpty().lowercase(Locale.US)
        return when {
            s.contains("aac") || s.contains("mp4a") -> "aac"
            s.contains("opus") -> "opus"
            s.contains("vorbis") -> "vorbis"
            s.contains("flac") -> "flac"
            s.contains("alac") -> "alac"
            s.contains("mp3") || s.contains("mpeg") -> "mp3"
            s.contains("eac3") || s.contains("ec-3") -> "eac3"
            s.contains("ac3") || s.contains("ac-3") -> "ac3"
            s.contains("dts") || s.contains("dca") -> "dts"
            s.contains("truehd") || s.contains("true-hd") || s.contains("mlp") -> "truehd"
            s.contains("pcm") || s.contains("raw") -> "pcm"
            s.isBlank() -> "aac"
            else -> s.substringAfter('/')
        }
    }

    private data class SubtitleProbeDescriptor(
        val label: String,
        val isBitmap: Boolean,
        val isAssOrSsa: Boolean,
        val isWebVttCompatible: Boolean
    )

    private fun resolveActiveSubtitleInfo(
        input: StudioCompatibilityInput,
        source: MediaMetadataInfo?
    ): SubtitleProbeDescriptor? {
        if (input.hasExternalSubtitle) {
            val ext = input.externalSubtitleExtension?.lowercase(Locale.US).orEmpty()
            return SubtitleProbeDescriptor(
                label = ext.ifBlank { "SRT" }.uppercase(Locale.US),
                isBitmap = ext in setOf("sup", "sub", "idx"),
                isAssOrSsa = ext in setOf("ass", "ssa"),
                isWebVttCompatible = ext in setOf("vtt", "srt", "")
            )
        }
        val embedded = source?.subtitleTracks?.getOrNull(input.selectedSubtitleTrackIndex)
            ?: source?.subtitleTracks?.firstOrNull()
            ?: return null
        val raw = (embedded.codecNameRaw ?: embedded.mimeType).lowercase(Locale.US)
        return SubtitleProbeDescriptor(
            label = (embedded.codecNameRaw ?: embedded.mimeType.substringAfter('/')).uppercase(Locale.US),
            isBitmap = embedded.isBitmapSubtitle || raw.contains("pgs") || raw.contains("vobsub") || raw.contains("dvd_subtitle"),
            isAssOrSsa = raw.contains("ass") || raw.contains("ssa"),
            isWebVttCompatible = raw.contains("vtt") || raw.contains("subrip") || raw.contains("srt") || raw.contains("mov_text")
        )
    }

    /**
     * Validates whether [sources] can be concatenated losslessly with `-f concat -safe 0 -c copy`
     * (matching video codec, profile, resolution, pixel format, and audio codec/sample rate/layout).
     */
    fun evaluateLosslessConcat(
        sources: List<MediaMetadataInfo>,
        hasTransition: Boolean = false,
        hasGainOrLoudnorm: Boolean = false,
        videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
        audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
        targetHeightPx: Int? = null,
        targetFps: Int? = null
    ): com.danielsapps.suite1337.core.studio.merge.LosslessConcatReport {
        val reasons = LinkedHashSet<com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason>()
        if (sources.size < 2) {
            reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.TOO_FEW_CLIPS
            return com.danielsapps.suite1337.core.studio.merge.LosslessConcatReport(false, reasons.toList())
        }
        if (hasTransition) {
            reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.TRANSITION_REQUIRES_ENCODE
        }
        if (hasGainOrLoudnorm) {
            reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.AUDIO_FILTER_OR_GAIN_ACTIVE
        }
        if (videoCodec != VideoCodecOption.MATCH_SOURCE ||
            audioCodec != AudioCodecOption.MATCH_SOURCE ||
            targetHeightPx != null ||
            targetFps != null
        ) {
            reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.CODEC_OR_SCALE_OVERRIDE
        }

        val first = sources.first()
        for (i in 1 until sources.size) {
            val cur = sources[i]
            if (cur.hasVideo != first.hasVideo || cur.hasAudio != first.hasAudio) {
                reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.STREAM_PRESENCE_MISMATCH
                continue
            }
            if (first.hasVideo) {
                val fv = first.videoStream!!
                val cv = cur.videoStream!!
                val fCodec = normalizeVideoTag(fv.codecNameRaw ?: fv.codecMime)
                val cCodec = normalizeVideoTag(cv.codecNameRaw ?: cv.codecMime)
                if (fCodec != cCodec) {
                    reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.VIDEO_CODEC_MISMATCH
                }
                val fProf = fv.profileName?.trim()?.lowercase(Locale.US)
                val cProf = cv.profileName?.trim()?.lowercase(Locale.US)
                val profileIntDiff = (fv.profile != null && cv.profile != null && fv.profile != cv.profile)
                val profileNameDiff = (!fProf.isNullOrEmpty() && !cProf.isNullOrEmpty() && fProf != cProf)
                if (profileIntDiff || profileNameDiff) {
                    reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.VIDEO_PROFILE_MISMATCH
                }
                if (fv.displayWidth != cv.displayWidth ||
                    fv.displayHeight != cv.displayHeight ||
                    fv.width != cv.width ||
                    fv.height != cv.height ||
                    fv.rotationDegrees != cv.rotationDegrees
                ) {
                    reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.VIDEO_RESOLUTION_MISMATCH
                }
                val fPix = fv.pixelFormat?.trim()?.lowercase(Locale.US)
                val cPix = cv.pixelFormat?.trim()?.lowercase(Locale.US)
                val pixFmtDiff = (!fPix.isNullOrEmpty() && !cPix.isNullOrEmpty() && fPix != cPix)
                if (pixFmtDiff || fv.bitDepth != cv.bitDepth || fv.isHdr != cv.isHdr) {
                    reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.VIDEO_PIXEL_FORMAT_MISMATCH
                }
            }
            if (first.hasAudio) {
                val fa = first.audioStream ?: first.audioStreams.firstOrNull()
                val ca = cur.audioStream ?: cur.audioStreams.firstOrNull()
                if (fa != null && ca != null) {
                    val fACodec = normalizeAudioTag(fa.codecNameRaw ?: fa.codecMime)
                    val cACodec = normalizeAudioTag(ca.codecNameRaw ?: ca.codecMime)
                    if (fACodec != cACodec) {
                        reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.AUDIO_CODEC_MISMATCH
                    }
                    val fLayout = fa.channelLayout?.trim()?.lowercase(Locale.US)
                    val cLayout = ca.channelLayout?.trim()?.lowercase(Locale.US)
                    val layoutDiff = (!fLayout.isNullOrEmpty() && !cLayout.isNullOrEmpty() && fLayout != cLayout)
                    if (fa.sampleRateHz != ca.sampleRateHz || fa.channelCount != ca.channelCount || layoutDiff) {
                        reasons += com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason.AUDIO_LAYOUT_MISMATCH
                    }
                }
            }
        }
        return com.danielsapps.suite1337.core.studio.merge.LosslessConcatReport(
            canLosslessConcat = reasons.isEmpty(),
            reasons = reasons.toList()
        )
    }
}
