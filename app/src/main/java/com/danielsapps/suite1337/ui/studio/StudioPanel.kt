package com.danielsapps.suite1337.ui.studio

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.StudioSection

/**
 * Deep-linkable tool panels inside the unified stream-aware [MediaStudioScreen].
 * Specialized Tools tab cards open [MediaStudioScreen] with the matching panel expanded.
 */
enum class StudioPanel(
    val title: String,
    @param:StringRes @get:StringRes val titleRes: Int
) {
    OVERVIEW("Overview", R.string.studio_panel_overview),
    TIMELINE("Waveform & Multi-Cut", R.string.studio_panel_timeline),
    VIDEO("Video & Export", R.string.studio_panel_video),
    CROP_BLUR("Crop & Blur-Pad", R.string.studio_panel_crop_blur),
    AUDIO_LEVELER("Movie Audio Leveler", R.string.studio_panel_audio_leveler),
    AUDIO_FX("Audio Mix, Pitch & EQ", R.string.studio_panel_audio_fx),
    SUBTITLES("Subtitles", R.string.studio_panel_subtitles),
    TAGS_ART("Album Art & Tags", R.string.studio_panel_tags_art),
    PHOTO("Photo & RAW", R.string.studio_panel_photo),
    GIF_FRAME("GIF / WebP & Frame Grab", R.string.studio_panel_gif_frame),
    SLIDESHOW("Slideshow Maker", R.string.studio_panel_slideshow),
    MERGE("Multi-Clip Merger", R.string.studio_panel_merge);

    /** Section of the unified single-pass form this deep-link scrolls to after the file loads. */
    val section: StudioSection?
        get() = when (this) {
            OVERVIEW, SLIDESHOW, MERGE -> null
            TIMELINE -> StudioSection.TIMELINE
            VIDEO -> StudioSection.VIDEO
            CROP_BLUR -> StudioSection.CROP_PAD
            AUDIO_LEVELER, AUDIO_FX -> StudioSection.AUDIO
            SUBTITLES -> StudioSection.SUBTITLES
            TAGS_ART -> StudioSection.TAGS
            PHOTO -> StudioSection.PHOTO
            GIF_FRAME -> StudioSection.EXTRAS
        }

    companion object {
        fun fromNameOrDefault(name: String?): StudioPanel {
            if (name.isNullOrBlank()) return OVERVIEW
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OVERVIEW
        }
    }
}
