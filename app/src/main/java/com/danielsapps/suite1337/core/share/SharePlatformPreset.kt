package com.danielsapps.suite1337.core.share

import android.content.Context
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.ui.UiText

enum class ShareMediaKind {
    VIDEO,
    AUDIO,
    IMAGE,
    GIF
}

/**
 * Shared platform limit presets used by regular Video, Audio, and Photo editors
 * as well as [SmartShareOptimizer] and [SmartShareBottomSheet].
 */
data class SharePlatformPreset(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val shortLabelRes: Int,
    val targetPackage: String? = null,
    val maxVideoBytes: Long? = null,
    val maxImageBytes: Long? = null,
    val maxAudioBytes: Long? = null,
    val maxGifBytes: Long? = null,
    val maxDurationMs: Long? = null,
    val preferredAspectRatio: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
    val videoCodec: VideoCodecOption = VideoCodecOption.H264,
    val audioCodec: AudioCodecOption = AudioCodecOption.AAC,
    val containerFormat: ContainerFormat = ContainerFormat.MP4,
    val imageFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val maxVideoHeightPx: Int? = 1080,
    val maxImageDimensionPx: Int? = 2048,
    val safeFallbackVideoBytes: Long? = null,
    @param:StringRes @get:StringRes val notesRes: Int
) {
    fun maxBytesFor(kind: ShareMediaKind, useSafeLimit: Boolean = false): Long? = when (kind) {
        ShareMediaKind.VIDEO -> if (useSafeLimit && safeFallbackVideoBytes != null) {
            safeFallbackVideoBytes
        } else {
            maxVideoBytes
        }
        ShareMediaKind.IMAGE -> maxImageBytes ?: maxVideoBytes
        ShareMediaKind.AUDIO -> maxAudioBytes ?: maxVideoBytes
        ShareMediaKind.GIF -> maxGifBytes ?: maxImageBytes ?: maxVideoBytes
    }

    fun summaryParts(kind: ShareMediaKind = ShareMediaKind.VIDEO, useSafeLimit: Boolean = false): List<UiText> {
        val parts = mutableListOf<UiText>()
        maxBytesFor(kind, useSafeLimit)?.let { bytes ->
            val mb = bytes / (1024.0 * 1024.0)
            parts += if (mb >= 1024.0) {
                UiText.StringResource(R.string.share_limit_gb_max, mb / 1024.0)
            } else {
                UiText.StringResource(R.string.share_limit_mb_max, mb)
            }
        }
        maxDurationMs?.let { dur ->
            val sec = dur / 1000L
            parts += when {
                sec >= 60L && sec % 60L == 0L -> UiText.StringResource(R.string.share_limit_min_max, sec / 60L)
                sec >= 60L -> UiText.StringResource(R.string.share_limit_min_sec_max, sec / 60L, sec % 60L)
                else -> UiText.StringResource(R.string.share_limit_sec_max, sec)
            }
        }
        if (preferredAspectRatio != AspectRatioPreset.ORIGINAL) {
            parts += UiText.DynamicString(preferredAspectRatio.label)
        }
        return parts
    }

    fun summarySubtitle(
        context: Context,
        kind: ShareMediaKind = ShareMediaKind.VIDEO,
        useSafeLimit: Boolean = false
    ): String {
        val parts = summaryParts(kind, useSafeLimit)
        return if (parts.isEmpty()) {
            context.getString(R.string.share_limit_manual_custom)
        } else {
            parts.joinToString(" • ") { it.asString(context) }
        }
    }

    companion object {
        private const val MB = 1024L * 1024L
        private const val GB = 1024L * MB

        val NONE_CUSTOM = SharePlatformPreset(
            id = "none_custom",
            labelRes = R.string.share_preset_custom_label,
            shortLabelRes = R.string.share_preset_custom_short,
            targetPackage = null,
            maxVideoBytes = null,
            maxImageBytes = null,
            maxAudioBytes = null,
            maxDurationMs = null,
            preferredAspectRatio = AspectRatioPreset.ORIGINAL,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = null,
            maxImageDimensionPx = null,
            notesRes = R.string.share_preset_custom_notes
        )

        val DISCORD_FREE = SharePlatformPreset(
            id = "discord_free",
            labelRes = R.string.share_preset_discord_free_label,
            shortLabelRes = R.string.share_preset_discord_free_short,
            targetPackage = "com.discord",
            maxVideoBytes = 20L * MB,
            maxImageBytes = 20L * MB,
            maxAudioBytes = 20L * MB,
            maxGifBytes = 20L * MB,
            maxDurationMs = null,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.WEBP,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 2048,
            notesRes = R.string.share_preset_discord_free_notes
        )

        val DISCORD_NITRO_BASIC = SharePlatformPreset(
            id = "discord_nitro_basic",
            labelRes = R.string.share_preset_discord_nitro_label,
            shortLabelRes = R.string.share_preset_discord_nitro_short,
            targetPackage = "com.discord",
            maxVideoBytes = 50L * MB,
            maxImageBytes = 50L * MB,
            maxAudioBytes = 50L * MB,
            maxGifBytes = 50L * MB,
            maxDurationMs = null,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.WEBP,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 4096,
            notesRes = R.string.share_preset_discord_nitro_notes
        )

        val WHATSAPP_CHAT = SharePlatformPreset(
            id = "whatsapp_chat",
            labelRes = R.string.share_preset_whatsapp_label,
            shortLabelRes = R.string.share_preset_whatsapp_short,
            targetPackage = "com.whatsapp",
            maxVideoBytes = 64L * MB,
            maxImageBytes = 16L * MB,
            maxAudioBytes = 16L * MB,
            maxGifBytes = 16L * MB,
            maxDurationMs = null,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 2048,
            safeFallbackVideoBytes = 16L * MB,
            notesRes = R.string.share_preset_whatsapp_notes
        )

        val WHATSAPP_STATUS = SharePlatformPreset(
            id = "whatsapp_status",
            labelRes = R.string.share_preset_wa_status_label,
            shortLabelRes = R.string.share_preset_wa_status_short,
            targetPackage = "com.whatsapp",
            maxVideoBytes = 64L * MB,
            maxImageBytes = 16L * MB,
            maxDurationMs = 90_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_9_16,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1920,
            safeFallbackVideoBytes = 16L * MB,
            notesRes = R.string.share_preset_wa_status_notes
        )

        val GMAIL = SharePlatformPreset(
            id = "gmail",
            labelRes = R.string.share_preset_gmail_label,
            shortLabelRes = R.string.share_preset_gmail_short,
            targetPackage = "com.google.android.gm",
            maxVideoBytes = 25L * MB,
            maxImageBytes = 25L * MB,
            maxAudioBytes = 25L * MB,
            maxDurationMs = null,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 2560,
            notesRes = R.string.share_preset_gmail_notes
        )

        val INSTAGRAM_REELS = SharePlatformPreset(
            id = "instagram_reels",
            labelRes = R.string.share_preset_ig_reels_label,
            shortLabelRes = R.string.share_preset_ig_reels_short,
            targetPackage = "com.instagram.android",
            maxVideoBytes = 650L * MB,
            maxImageBytes = 30L * MB,
            maxDurationMs = 15L * 60_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_9_16,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1920,
            notesRes = R.string.share_preset_ig_reels_notes
        )

        val INSTAGRAM_STORIES = SharePlatformPreset(
            id = "instagram_stories",
            labelRes = R.string.share_preset_ig_story_label,
            shortLabelRes = R.string.share_preset_ig_story_short,
            targetPackage = "com.instagram.android",
            maxVideoBytes = 650L * MB,
            maxImageBytes = 30L * MB,
            maxDurationMs = 60_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_9_16,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1920,
            notesRes = R.string.share_preset_ig_story_notes
        )

        val INSTAGRAM_FEED = SharePlatformPreset(
            id = "instagram_feed",
            labelRes = R.string.share_preset_ig_feed_label,
            shortLabelRes = R.string.share_preset_ig_feed_short,
            targetPackage = "com.instagram.android",
            maxVideoBytes = 650L * MB,
            maxImageBytes = 30L * MB,
            maxDurationMs = 60_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_4_5,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1440,
            notesRes = R.string.share_preset_ig_feed_notes
        )

        val TIKTOK = SharePlatformPreset(
            id = "tiktok",
            labelRes = R.string.share_preset_tiktok_label,
            shortLabelRes = R.string.share_preset_tiktok_short,
            targetPackage = "com.zhiliaoapp.musically",
            maxVideoBytes = 72L * MB,
            maxImageBytes = 20L * MB,
            maxDurationMs = 10L * 60_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_9_16,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1920,
            notesRes = R.string.share_preset_tiktok_notes
        )

        val YOUTUBE_SHORTS = SharePlatformPreset(
            id = "youtube_shorts",
            labelRes = R.string.share_preset_yt_shorts_label,
            shortLabelRes = R.string.share_preset_yt_shorts_short,
            targetPackage = "com.google.android.youtube",
            maxVideoBytes = 500L * MB,
            maxImageBytes = 20L * MB,
            maxDurationMs = 3L * 60_000L,
            preferredAspectRatio = AspectRatioPreset.RATIO_9_16,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 1920,
            notesRes = R.string.share_preset_yt_shorts_notes
        )

        val X_TWITTER_FREE = SharePlatformPreset(
            id = "x_twitter_free",
            labelRes = R.string.share_preset_x_twitter_label,
            shortLabelRes = R.string.share_preset_x_twitter_short,
            targetPackage = "com.twitter.android",
            maxVideoBytes = 512L * MB,
            maxImageBytes = 5L * MB,
            maxAudioBytes = 512L * MB,
            maxGifBytes = 15L * MB,
            maxDurationMs = 140_000L,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = 1080,
            maxImageDimensionPx = 2048,
            notesRes = R.string.share_preset_x_twitter_notes
        )

        val TELEGRAM = SharePlatformPreset(
            id = "telegram",
            labelRes = R.string.share_preset_telegram_label,
            shortLabelRes = R.string.share_preset_telegram_short,
            targetPackage = "org.telegram.messenger",
            maxVideoBytes = 2L * GB,
            maxImageBytes = 20L * MB,
            maxAudioBytes = 2L * GB,
            maxDurationMs = null,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            containerFormat = ContainerFormat.MP4,
            imageFormat = ImageOutputFormat.JPEG,
            maxVideoHeightPx = null,
            maxImageDimensionPx = null,
            notesRes = R.string.share_preset_telegram_notes
        )

        val allPresets: List<SharePlatformPreset> = listOf(
            NONE_CUSTOM,
            DISCORD_FREE,
            DISCORD_NITRO_BASIC,
            WHATSAPP_CHAT,
            WHATSAPP_STATUS,
            GMAIL,
            INSTAGRAM_REELS,
            INSTAGRAM_STORIES,
            INSTAGRAM_FEED,
            TIKTOK,
            YOUTUBE_SHORTS,
            X_TWITTER_FREE,
            TELEGRAM
        )

        val shareablePresets: List<SharePlatformPreset> = allPresets.filter { it.id != NONE_CUSTOM.id }

        fun findById(id: String?): SharePlatformPreset =
            allPresets.firstOrNull { it.id == id } ?: NONE_CUSTOM
    }
}
