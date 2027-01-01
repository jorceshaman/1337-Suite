package com.danielsapps.suite1337.ui.settings

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.util.Locale

/**
 * 7 hub-and-spoke categories for [SettingsScreen].
 */
enum class SettingsCategory(
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val defaultSubtitleRes: Int
) {
    NAVIGATION_FEATURES_LANGUAGE(
        titleRes = R.string.settings_cat_nav_lang_title,
        defaultSubtitleRes = R.string.settings_cat_nav_lang_sub
    ),
    GALLERY_VIEWER_PRIVACY(
        titleRes = R.string.settings_cat_gallery_privacy_title,
        defaultSubtitleRes = R.string.settings_cat_gallery_privacy_sub
    ),
    STORAGE_EXPORTS(
        titleRes = R.string.settings_cat_storage_exports_title,
        defaultSubtitleRes = R.string.settings_cat_storage_exports_sub
    ),
    PLAYBACK_AUDIO_CASTING(
        titleRes = R.string.settings_cat_playback_audio_title,
        defaultSubtitleRes = R.string.settings_cat_playback_audio_sub
    ),
    NETWORK_SERVERS_SYNC(
        titleRes = R.string.settings_cat_network_sync_title,
        defaultSubtitleRes = R.string.settings_cat_network_sync_sub
    ),
    AI_MODELS_REMOTE_AI(
        titleRes = R.string.settings_cat_ai_models_title,
        defaultSubtitleRes = R.string.settings_cat_ai_models_sub
    ),
    SYSTEM_BACKUP_ABOUT(
        titleRes = R.string.settings_cat_system_about_title,
        defaultSubtitleRes = R.string.settings_cat_system_about_sub
    );

    companion object {
        fun fromStored(raw: String?): SettingsCategory? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

data class SettingsSearchEntry(
    val id: String,
    val category: SettingsCategory,
    val title: String,
    val subtitle: String,
    val keywords: List<String> = emptyList()
)

/**
 * Pure-JVM searchable index across all 7 [SettingsCategory] sections.
 */
typealias SettingsSearchIndex = SettingsSearchCatalog

object SettingsSearchCatalog {

    fun filter(
        entries: List<SettingsSearchEntry>,
        rawQuery: String,
        categoryTitleProvider: (SettingsCategory) -> String = { it.name }
    ): List<SettingsSearchEntry> {
        val tokens = rawQuery.trim()
            .lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return entries
        return entries.filter { entry ->
            val haystack = buildString {
                append(entry.title).append(' ')
                append(entry.subtitle).append(' ')
                append(categoryTitleProvider(entry.category)).append(' ')
                entry.keywords.forEach { append(it).append(' ') }
            }.lowercase(Locale.ROOT)
            tokens.all { token -> haystack.contains(token) }
        }
    }

    fun buildEntries(resolve: (Int) -> String): List<SettingsSearchEntry> = listOf(
        // 1. Navigation, Features & Language
        SettingsSearchEntry(
            id = "app_language",
            category = SettingsCategory.NAVIGATION_FEATURES_LANGUAGE,
            title = resolve(R.string.settings_language_section_title),
            subtitle = resolve(R.string.settings_language_section_subtitle),
            keywords = listOf("language", "locale", "translation", "english", "rtl", "pseudolocale", "endonym", "59", "arabic", "persian", "hebrew", "urdu", "spanish", "chinese", "japanese")
        ),
        SettingsSearchEntry(
            id = "app_theme",
            category = SettingsCategory.NAVIGATION_FEATURES_LANGUAGE,
            title = resolve(R.string.settings_theme_mode_title),
            subtitle = resolve(R.string.settings_theme_mode_sub),
            keywords = listOf("theme", "dark", "amoled", "pitch black", "light", "system", "appearance")
        ),
        SettingsSearchEntry(
            id = "startup_screen",
            category = SettingsCategory.NAVIGATION_FEATURES_LANGUAGE,
            title = resolve(R.string.settings_item_startup_screen_title),
            subtitle = resolve(R.string.settings_item_startup_screen_sub),
            keywords = listOf("startup", "default", "home", "drawer", "navigation", "start")
        ),
        SettingsSearchEntry(
            id = "menu_order_features",
            category = SettingsCategory.NAVIGATION_FEATURES_LANGUAGE,
            title = resolve(R.string.settings_item_menu_order_title),
            subtitle = resolve(R.string.settings_item_menu_order_sub),
            keywords = listOf("menu", "order", "reorder", "feature", "toggle", "hide", "drawer", "hiddenFeatureIds")
        ),
        SettingsSearchEntry(
            id = "setup_wizard",
            category = SettingsCategory.NAVIGATION_FEATURES_LANGUAGE,
            title = resolve(R.string.settings_item_setup_wizard_title),
            subtitle = resolve(R.string.settings_item_setup_wizard_sub),
            keywords = listOf("setup", "wizard", "onboarding", "rerun", "reset")
        ),

        // 2. Gallery, Viewer & Privacy
        SettingsSearchEntry(
            id = "thumbnail_fit_grid",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_item_thumbnail_grid_title),
            subtitle = resolve(R.string.settings_item_thumbnail_grid_sub),
            keywords = listOf("gallery", "thumbnail", "fit", "crop", "square", "grid", "columns", "sort")
        ),
        SettingsSearchEntry(
            id = "collapsible_folders",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_gallery_collapse_audio_title),
            subtitle = resolve(R.string.settings_gallery_collapse_nested_title),
            keywords = listOf("collapse", "system", "audio", "ringtones", "nested", "subfolder", "folder", "depth", "nesting depth", "grid tiles", "horizontal strip", "subfolder display")
        ),
        SettingsSearchEntry(
            id = "video_auto_hide_gallery",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_video_autohide_title),
            subtitle = resolve(R.string.settings_video_autohide_sub),
            keywords = listOf("video", "controls", "auto-hide", "autohide", "delay", "seconds", "viewer", "never", "3s")
        ),
        SettingsSearchEntry(
            id = "opened_media_brightness_gallery",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_opened_brightness_title),
            subtitle = resolve(R.string.settings_opened_brightness_sub),
            keywords = listOf("brightness", "100%", "custom", "remember", "viewer", "photo", "raw", "video", "screen")
        ),
        SettingsSearchEntry(
            id = "nomedia_auto_hide_policy",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_nomedia_policy_title),
            subtitle = resolve(R.string.settings_nomedia_policy_sub),
            keywords = listOf("hidden", "nomedia", ".nomedia", "auto-hide", "background", "closed", "manual", "privacy")
        ),
        SettingsSearchEntry(
            id = "lan_gallery_visibility_policy",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_lan_gallery_policy_title),
            subtitle = resolve(R.string.settings_lan_gallery_policy_sub),
            keywords = resolve(R.string.settings_lan_gallery_search_keywords)
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        ),
        SettingsSearchEntry(
            id = "privacy_lock",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_item_privacy_lock_title),
            subtitle = resolve(R.string.settings_item_privacy_lock_sub),
            keywords = listOf("biometric", "pin", "fingerprint", "privacy", "lock", "vault", "auth")
        ),
        SettingsSearchEntry(
            id = "recycle_bin_protected",
            category = SettingsCategory.GALLERY_VIEWER_PRIVACY,
            title = resolve(R.string.settings_gallery_recycle_bin_title),
            subtitle = resolve(R.string.settings_gallery_protected_folders),
            keywords = listOf("recycle", "bin", "trash", "retention", "days", "protected", "folder")
        ),

        // 3. Storage & Exports
        SettingsSearchEntry(
            id = "explorer_defaults_back_scroll",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.settings_explorer_back_scroll_title),
            subtitle = resolve(R.string.settings_explorer_back_scroll_sub),
            keywords = listOf("explorer", "back", "scroll", "previous spot", "scroll to top", "default view", "default sort", "folders first", "ascending")
        ),
        SettingsSearchEntry(
            id = "export_folders",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.settings_item_export_folder_title),
            subtitle = resolve(R.string.settings_item_export_folder_sub),
            keywords = listOf("export", "folder", "storage", "opendocumenttree", "saf", "save", "destination")
        ),
        SettingsSearchEntry(
            id = "filename_template",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.settings_item_filename_template_title),
            subtitle = resolve(R.string.settings_item_filename_template_sub),
            keywords = listOf("filename", "template", "collision", "overwrite", "increment", "rename", "export")
        ),
        SettingsSearchEntry(
            id = "thumbnails_root_folder",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.thumbs_db_root_folder_label),
            subtitle = resolve(R.string.thumbs_db_settings_card_sub),
            keywords = listOf("thumbnail", "thumbnails", "thumbs.1337db", "database", "smb", "cache", "folder", "migrate", "sha256", "hash", "hashes.1337hash", "192 kb", "sample hash")
        ),
        SettingsSearchEntry(
            id = "thumb_hash_generation",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.thumb_hash_toggle_title),
            subtitle = resolve(R.string.thumb_hash_toggle_sub),
            keywords = listOf("calculate file hashes", "sha256", "sha-256", "hashes.1337hash", "sample hash", "192 kb", "192 kib", "duplicate", "threshold", "16 mb", "4 mb")
        ),
        SettingsSearchEntry(
            id = "storage_cache_analyzer",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.settings_item_storage_cache_title),
            subtitle = resolve(R.string.settings_item_storage_cache_sub),
            keywords = listOf("storage", "cache", "cleaner", "analyzer", "data", "temp", "space", "clear", "apk", "apk_install_staging", "1337part", "part", "onnx", "offline", "podcasts", "audiobooks", "database", "wal", "drafts")
        ),
        SettingsSearchEntry(
            id = "editing_codecs",
            category = SettingsCategory.STORAGE_EXPORTS,
            title = resolve(R.string.settings_editing_section_title),
            subtitle = resolve(R.string.settings_item_editing_codecs_sub),
            keywords = listOf("codec", "h264", "hevc", "aac", "mp3", "opus", "jpeg", "webp", "smart share", "ffmpeg")
        ),

        // 4. Playback, Audio & Casting
        SettingsSearchEntry(
            id = "video_auto_hide_playback",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_video_autohide_title),
            subtitle = resolve(R.string.settings_video_autohide_sub),
            keywords = listOf("video", "controls", "auto-hide", "autohide", "delay", "playback", "overlay", "3s")
        ),
        SettingsSearchEntry(
            id = "opened_media_brightness_playback",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_opened_brightness_title),
            subtitle = resolve(R.string.settings_opened_brightness_sub),
            keywords = listOf("brightness", "100%", "custom", "remember", "viewer", "video", "seek", "volume key", "boost", "200%")
        ),
        SettingsSearchEntry(
            id = "player_decoder_pip",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_playback_section_title),
            subtitle = resolve(R.string.settings_item_decoder_pip_sub),
            keywords = listOf("exoplayer", "libvlc", "vlc", "decoder", "pip", "picture", "background audio", "cast", "dlna", "chromecast")
        ),
        SettingsSearchEntry(
            id = "music_dsp_surface",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_music_scope_title),
            subtitle = resolve(R.string.settings_music_scope_sub),
            keywords = listOf("music", "2d", "surface", "dsp", "equalizer", "eq", "10-band", "listenbrainz", "maloja", "scrobble")
        ),
        SettingsSearchEntry(
            id = "midi_soundfont",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_playback_midi_title),
            subtitle = resolve(R.string.settings_playback_midi_default),
            keywords = listOf("tracker", "midi", "kar", "soundfont", "sf2", ".sf2", "sf3", ".sf3", "mod", "xm", "s3m", "it", "mptm", "libopenmpt", "tinysoundfont", "libgme", "chiptune", "spc", "nsf", "vgm", "gbs", "hes", "ay")
        ),
        SettingsSearchEntry(
            id = "parametric_eq_autoeq",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.dsp_peq_title),
            subtitle = resolve(R.string.settings_peq_search_sub),
            keywords = listOf("peq", "parametric", "equalizer", "eq", "autoeq", "biquad", "q-factor", "low-shelf", "high-shelf", "peaking", "unlimited")
        ),
        SettingsSearchEntry(
            id = "bs2b_headphone_crossfeed",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.dsp_bs2b_title),
            subtitle = resolve(R.string.dsp_bs2b_subtitle),
            keywords = listOf("bs2b", "bauer", "crossfeed", "binaural", "headphone", "cmoy", "jmeier", "meier")
        ),
        SettingsSearchEntry(
            id = "usb_dac_bit_perfect",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.dsp_usb_dac_title),
            subtitle = resolve(R.string.settings_usb_dac_search_sub),
            keywords = listOf("usb", "dac", "bit-perfect", "bitperfect", "lossless", "bypass", "android 14", "api 34", "mixer")
        ),
        SettingsSearchEntry(
            id = "playback_transitions_skin_visualizer",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_playback_replaygain_title),
            subtitle = resolve(R.string.settings_playback_smart_rewind_sub),
            keywords = listOf("replaygain", "crossfade", "gapless", "skin", "player theme", "visualizer", "audiobook", "smart rewind", "skip silence", "threshold", "decibel")
        ),
        SettingsSearchEntry(
            id = "podcast_audiobook_scanner",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_item_scanner_podcast_title),
            subtitle = resolve(R.string.settings_item_scanner_podcast_sub),
            keywords = listOf("podcast", "audiobook", "rewind", "skip silence", "duplicate", "corrupt", "health", "scanner")
        ),
        SettingsSearchEntry(
            id = "internet_radio_dvr_alarms",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_radio_section_title),
            subtitle = resolve(R.string.settings_radio_search_sub),
            keywords = listOf("radio", "radiobrowser", "internet radio", "headset pause", "save data", "timeshift", "logos", "favicon", "dvr", "alarm", "icy", "chromecast", "cast")
        ),
        SettingsSearchEntry(
            id = "volume_booster",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.feature_volume_booster_title),
            subtitle = resolve(R.string.feature_volume_booster_desc),
            keywords = listOf("volume", "booster", "loudness", "loudnessenhancer", "gain", "db", "anti-clip", "limiter", "speaker", "headset", "goodev", "external", "tile", "leveler", "movie night", "dialogue", "ads", "whisper", "excluded")
        ),
        SettingsSearchEntry(
            id = "android_auto_car_playback",
            category = SettingsCategory.PLAYBACK_AUDIO_CASTING,
            title = resolve(R.string.settings_auto_card_title),
            subtitle = resolve(R.string.settings_auto_card_sub),
            keywords = listOf("android auto", "car", "automotive", "videos (audio)", "cabin voice focus", "unknown sources", "sideload", "hidden folders")
        ),

        // 5. Network, Servers & Folder Sync
        SettingsSearchEntry(
            id = "transfers_queue",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.feature_transfers_queue_title),
            subtitle = resolve(R.string.settings_transfers_queue_search_sub),
            keywords = listOf("upload", "download", "transfer", "activity", "quotas", "limits", "history", "queue", "partial", "1337part", "resume", "pause", "wifi", "delay")
        ),
        SettingsSearchEntry(
            id = "wifi_only_transfers",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.settings_local_ai_mobile_data_title),
            subtitle = resolve(R.string.servers_mobile_data_off),
            keywords = listOf("wifi", "wi-fi", "mobile data", "cellular", "metered", "remote", "transfer")
        ),
        SettingsSearchEntry(
            id = "stream_read_ahead_buffer",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.settings_item_read_ahead_title),
            subtitle = resolve(R.string.settings_item_read_ahead_sub),
            keywords = listOf("stream", "read-ahead", "buffer", "seconds", "navidrome", "jellyfin", "subsonic")
        ),
        SettingsSearchEntry(
            id = "network_thumb_sync_history",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.settings_network_explorer_thumb_mode_title),
            subtitle = resolve(R.string.settings_network_sync_conflict_sub),
            keywords = listOf("explorer", "thumbnail", "mirrored", "icons only", "sync", "conflict", "keep both", "history", "retention", "days", "sha256", "hashes.1337hash", "duplicate", "rename", "replace", "calculate file hashes")
        ),
        SettingsSearchEntry(
            id = "servers_cloud_mounts",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.servers_section_title),
            subtitle = resolve(R.string.servers_section_subtitle),
            keywords = listOf("server", "tier", "immich", "jellyfin", "emby", "navidrome", "audiobookshelf", "smb", "sftp", "webdav", "nextcloud", "cloud", "s3", "drive", "dropbox", "onedrive", "1337thumbs.pack", "paperless", "opds")
        ),
        SettingsSearchEntry(
            id = "folder_sync_lan_host",
            category = SettingsCategory.NETWORK_SERVERS_SYNC,
            title = resolve(R.string.settings_item_sync_lan_title),
            subtitle = resolve(R.string.settings_item_sync_lan_sub),
            keywords = listOf("sync", "folder sync", "7-mode", "lan", "host", "localsend", "ftp", "ftps")
        ),

        // 6. AI Models & Remote AI
        SettingsSearchEntry(
            id = "onnx_model_manager",
            category = SettingsCategory.AI_MODELS_REMOTE_AI,
            title = resolve(R.string.settings_item_onnx_title),
            subtitle = resolve(R.string.settings_item_onnx_sub),
            keywords = listOf("onnx", "local ai", "model", "manager", "auto-tag", "charging", "offline", "ocr", "upscale")
        ),
        SettingsSearchEntry(
            id = "self_hosted_gpu_ai",
            category = SettingsCategory.AI_MODELS_REMOTE_AI,
            title = resolve(R.string.settings_item_remote_gpu_ai_title),
            subtitle = resolve(R.string.settings_item_remote_gpu_ai_sub),
            keywords = listOf("iopaint", "comfyui", "forge", "snapotter", "faster-whisper", "ollama", "llm", "gpu", "self-hosted")
        ),
        SettingsSearchEntry(
            id = "remote_ai_timeout_tier",
            category = SettingsCategory.AI_MODELS_REMOTE_AI,
            title = resolve(R.string.settings_remote_ai_timeout_title),
            subtitle = resolve(R.string.settings_remote_ai_tier_pref_sub),
            keywords = listOf("remote ai", "timeout", "minutes", "unlimited", "tier", "lan", "hosted", "endpoint preference")
        ),
        SettingsSearchEntry(
            id = "cloud_byok_privacy_guard",
            category = SettingsCategory.AI_MODELS_REMOTE_AI,
            title = resolve(R.string.servers_ai_privacy_title),
            subtitle = resolve(R.string.servers_ai_hard_block_sub),
            keywords = listOf("byok", "cloud ai", "gemini", "openai", "kill switch", "guard", "budget", "quota", "privacy")
        ),

        // 7. System, Backup & About
        SettingsSearchEntry(
            id = "backup_restore",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_item_backup_title),
            subtitle = resolve(R.string.settings_item_backup_sub),
            keywords = listOf("backup", "restore", "1337backup", ".1337backup", "export", "import", "argon2", "argon2id", "passphrase", "v2")
        ),
        SettingsSearchEntry(
            id = "unattended_pq_backup_key",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.pq_backup_card_title),
            subtitle = resolve(R.string.pq_backup_card_desc),
            keywords = listOf("unattended", "post-quantum", "quantum", "ml-kem", "mlkem", "x25519", "recovery", "1337recoverykey", "auto-backup", "schedule", "hybrid")
        ),
        SettingsSearchEntry(
            id = "cryptomator_automation",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_item_vault_automation_title),
            subtitle = resolve(R.string.settings_item_vault_automation_sub),
            keywords = listOf("cryptomator", "documentsprovider", "saf", "tasker", "macrodroid", "automation")
        ),
        SettingsSearchEntry(
            id = "keepass_vault_autofill",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_item_keepass_vault_title),
            subtitle = resolve(R.string.settings_item_keepass_vault_sub),
            keywords = listOf("keepass", "kdbx", "password", "vault", "totp", "otpauth", "2fa", "autofill", "clipboard", "argon2", "chacha20")
        ),
        SettingsSearchEntry(
            id = "file_crypto_signatures",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_item_file_crypto_title),
            subtitle = resolve(R.string.settings_item_file_crypto_sub),
            keywords = listOf("1337enc", "encrypt", "decrypt", "post-quantum", "ml-kem", "x25519", "argon2id", "signature", "sig", "asc", "openpgp", "ed25519", "minisig")
        ),
        SettingsSearchEntry(
            id = "all_files_shizuku_root",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_item_privileges_title),
            subtitle = resolve(R.string.settings_item_privileges_sub),
            keywords = listOf("all files", "manage_external_storage", "shizuku", "root", "explorer", "android/data", "obb")
        ),
        SettingsSearchEntry(
            id = "about_licenses",
            category = SettingsCategory.SYSTEM_BACKUP_ABOUT,
            title = resolve(R.string.settings_about_section_title),
            subtitle = resolve(R.string.settings_about_open_licenses),
            keywords = listOf("about", "license", "gpl", "gplv3", "version", "open source", "credits")
        )
    )
}
