package com.danielsapps.suite1337.core.settings

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R

enum class FeatureCategory(@param:StringRes @get:StringRes val titleRes: Int) {
    GALLERY_TOOLS(R.string.feature_cat_gallery),
    FILE_EXPLORER(R.string.feature_cat_explorer),
    VIDEO_AUDIO_TOOLS(R.string.feature_cat_video_audio),
    PHOTO_TOOLS(R.string.feature_cat_photo),
    PLAYBACK_FEATURES(R.string.feature_cat_playback),
    AI_AND_SELF_HOSTED(R.string.feature_cat_ai_remote)
}

/**
 * Canonical registry of toggleable app features controlled by [AppSettingsPreferences].
 * When a feature is hidden (`!settings.isFeatureVisible(feature)`), all entry points across
 * the Tools grid, Gallery menus, Multi-Select bar, and MediaViewerScreen are hidden.
 */
enum class AppFeature(
    val id: String,
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int,
    val category: FeatureCategory,
    val isImplemented: Boolean = true
) {
    // Gallery Tools
    GALLERY_SEARCH(
        id = "gallery_search",
        titleRes = R.string.feature_gallery_search_title,
        descriptionRes = R.string.feature_gallery_search_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    GALLERY_PLACES(
        id = "gallery_places",
        titleRes = R.string.feature_gallery_places_title,
        descriptionRes = R.string.feature_gallery_places_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    PHOTO_QUICK_COMPARE(
        id = "photo_quick_compare",
        titleRes = R.string.feature_photo_quick_compare_title,
        descriptionRes = R.string.feature_photo_quick_compare_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    HIDDEN_FOLDERS(
        id = "hidden_folders",
        titleRes = R.string.feature_hidden_folders_title,
        descriptionRes = R.string.feature_hidden_folders_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    RECYCLE_BIN(
        id = "recycle_bin",
        titleRes = R.string.feature_recycle_bin_title,
        descriptionRes = R.string.feature_recycle_bin_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    HEALTH_SCANNER(
        id = "health_scanner",
        titleRes = R.string.feature_health_scanner_title,
        descriptionRes = R.string.feature_health_scanner_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    BATCH_RENAME(
        id = "batch_rename",
        titleRes = R.string.feature_batch_rename_title,
        descriptionRes = R.string.feature_batch_rename_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    MOTION_PHOTO_EXTRACTOR(
        id = "motion_photo_extractor",
        titleRes = R.string.feature_motion_photo_title,
        descriptionRes = R.string.feature_motion_photo_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),
    SMART_SHARE(
        id = "smart_share",
        titleRes = R.string.feature_smart_share_title,
        descriptionRes = R.string.feature_smart_share_desc,
        category = FeatureCategory.GALLERY_TOOLS
    ),

    // File Explorer
    FILE_EXPLORER(
        id = "file_explorer",
        titleRes = R.string.feature_file_explorer_title,
        descriptionRes = R.string.feature_file_explorer_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    ARCHIVE_TOOLS(
        id = "archive_tools",
        titleRes = R.string.feature_archive_tools_title,
        descriptionRes = R.string.feature_archive_tools_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    TEXT_CODE_EDITOR(
        id = "text_code_editor",
        titleRes = R.string.feature_text_code_editor_title,
        descriptionRes = R.string.feature_text_code_editor_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    HEX_VIEWER(
        id = "hex_viewer",
        titleRes = R.string.feature_hex_viewer_title,
        descriptionRes = R.string.feature_hex_viewer_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    SQLITE_APK_INSPECTOR(
        id = "sqlite_apk_inspector",
        titleRes = R.string.feature_sqlite_apk_title,
        descriptionRes = R.string.feature_sqlite_apk_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    LAN_FILE_SERVER(
        id = "lan_file_server",
        titleRes = R.string.feature_lan_server_title,
        descriptionRes = R.string.feature_lan_server_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    PDF_DOCUMENT_SCANNER(
        id = "pdf_document_scanner",
        titleRes = R.string.feature_pdf_scanner_title,
        descriptionRes = R.string.feature_pdf_scanner_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    BOOKS_DOCS_SHELF(
        id = "books_docs_shelf",
        titleRes = R.string.feature_books_docs_shelf_title,
        descriptionRes = R.string.feature_books_docs_shelf_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    CRYPTOMATOR_VAULTS(
        id = "cryptomator_vaults",
        titleRes = R.string.feature_cryptomator_vaults_title,
        descriptionRes = R.string.feature_cryptomator_vaults_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    STORAGE_TREEMAP(
        id = "storage_treemap",
        titleRes = R.string.feature_storage_treemap_title,
        descriptionRes = R.string.feature_storage_treemap_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    APP_MANAGER(
        id = "app_manager",
        titleRes = R.string.feature_app_manager_title,
        descriptionRes = R.string.feature_app_manager_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    PERMISSION_PILOT(
        id = "permission_pilot",
        titleRes = R.string.feature_permission_pilot_title,
        descriptionRes = R.string.feature_permission_pilot_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    SMART_OPEN_WITH(
        id = "smart_open_with",
        titleRes = R.string.feature_smart_open_with_title,
        descriptionRes = R.string.feature_smart_open_with_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    SYSTEM_MAID(
        id = "system_maid",
        titleRes = R.string.feature_system_maid_title,
        descriptionRes = R.string.feature_system_maid_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    SMS_CALL_BACKUP(
        id = "sms_call_backup",
        titleRes = R.string.feature_sms_call_backup_title,
        descriptionRes = R.string.feature_sms_call_backup_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    KEEPASS_VAULT(
        id = "keepass_vault",
        titleRes = R.string.feature_keepass_vault_title,
        descriptionRes = R.string.feature_keepass_vault_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),

    // Video & Audio Tools
    MEDIA_STUDIO(
        id = "media_studio",
        titleRes = R.string.feature_media_studio_title,
        descriptionRes = R.string.feature_media_studio_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    STUDIO_TOOLS_HUB(
        id = "studio_tools_hub",
        titleRes = R.string.feature_tools_hub_title,
        descriptionRes = R.string.feature_tools_hub_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    MOVIE_AUDIO_LEVELER(
        id = "movie_audio_leveler",
        titleRes = R.string.feature_movie_leveler_title,
        descriptionRes = R.string.feature_movie_leveler_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    CUSTOM_FFMPEG_CONSOLE(
        id = "custom_ffmpeg_console",
        titleRes = R.string.feature_custom_ffmpeg_title,
        descriptionRes = R.string.feature_custom_ffmpeg_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    TRIM(
        id = "trim",
        titleRes = R.string.feature_trim_title,
        descriptionRes = R.string.feature_trim_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    SPLIT(
        id = "split",
        titleRes = R.string.feature_split_title,
        descriptionRes = R.string.feature_split_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    MERGE(
        id = "merge",
        titleRes = R.string.studio_feature_multi_clip_merger_title,
        descriptionRes = R.string.studio_feature_multi_clip_merger_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    CONVERT_COMPRESS(
        id = "convert_compress",
        titleRes = R.string.feature_convert_compress_title,
        descriptionRes = R.string.feature_convert_compress_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    EXTRACT_AUDIO(
        id = "extract_audio",
        titleRes = R.string.feature_extract_audio_title,
        descriptionRes = R.string.feature_extract_audio_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    INSPECTOR(
        id = "inspector",
        titleRes = R.string.feature_inspector_title,
        descriptionRes = R.string.feature_inspector_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    CROP_ROTATE_ASPECT(
        id = "crop_rotate_aspect",
        titleRes = R.string.feature_crop_rotate_title,
        descriptionRes = R.string.feature_crop_rotate_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    SPEED_AUDIO_REPLACE(
        id = "speed_audio_replace",
        titleRes = R.string.feature_speed_audio_title,
        descriptionRes = R.string.feature_speed_audio_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    FRAME_GRAB(
        id = "frame_grab",
        titleRes = R.string.feature_frame_grab_title,
        descriptionRes = R.string.feature_frame_grab_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    STABILIZE_VIDEO(
        id = "stabilize_video",
        titleRes = R.string.feature_stabilize_title,
        descriptionRes = R.string.feature_stabilize_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    GIF_WEBP(
        id = "gif_webp",
        titleRes = R.string.feature_gif_webp_title,
        descriptionRes = R.string.feature_gif_webp_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    AUDIO_LAB(
        id = "audio_lab",
        titleRes = R.string.feature_audio_lab_title,
        descriptionRes = R.string.feature_audio_lab_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    REVERSE_VIDEO(
        id = "reverse_video",
        titleRes = R.string.feature_reverse_title,
        descriptionRes = R.string.feature_reverse_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    SUBTITLES(
        id = "subtitles",
        titleRes = R.string.feature_subtitles_title,
        descriptionRes = R.string.feature_subtitles_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    LEGACY_CONTAINERS(
        id = "legacy_containers",
        titleRes = R.string.feature_legacy_containers_title,
        descriptionRes = R.string.feature_legacy_containers_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    TRACKS_AUDIO_SYNC(
        id = "tracks_audio_sync",
        titleRes = R.string.feature_tracks_sync_title,
        descriptionRes = R.string.feature_tracks_sync_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    METADATA_TAGS(
        id = "metadata_tags",
        titleRes = R.string.feature_metadata_tags_title,
        descriptionRes = R.string.feature_metadata_tags_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    MEDIA_REPAIR(
        id = "media_repair",
        titleRes = R.string.feature_media_repair_title,
        descriptionRes = R.string.feature_media_repair_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS
    ),
    AUDIO_MAGIC_ERASER(
        id = "audio_magic_eraser",
        titleRes = R.string.feature_audio_magic_eraser_title,
        descriptionRes = R.string.feature_audio_magic_eraser_desc,
        category = FeatureCategory.VIDEO_AUDIO_TOOLS,
        isImplemented = true
    ),

    // Photo Tools
    BATCH_IMAGE(
        id = "batch_image",
        titleRes = R.string.feature_batch_image_title,
        descriptionRes = R.string.feature_batch_image_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    PHOTO_SLIDESHOW(
        id = "photo_slideshow",
        titleRes = R.string.feature_photo_slideshow_title,
        descriptionRes = R.string.feature_photo_slideshow_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    LAYER_COLLAGE_STUDIO(
        id = "layer_collage_studio",
        titleRes = R.string.feature_layer_studio_title,
        descriptionRes = R.string.feature_layer_studio_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    COLLAGE_MAKER(
        id = "collage_maker",
        titleRes = R.string.feature_collage_maker_title,
        descriptionRes = R.string.feature_collage_maker_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    IMAGE_STITCH_SPLIT(
        id = "image_stitch_split",
        titleRes = R.string.feature_image_stitch_split_title,
        descriptionRes = R.string.feature_image_stitch_split_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    BATCH_WATERMARK_BORDER(
        id = "batch_watermark_border",
        titleRes = R.string.feature_watermark_border_title,
        descriptionRes = R.string.feature_watermark_border_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    SVG_ANIMATED_FRAME_TOOLS(
        id = "svg_animated_frame_tools",
        titleRes = R.string.feature_svg_animated_title,
        descriptionRes = R.string.feature_svg_animated_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    COLOR_QR_TOOLS(
        id = "color_qr_tools",
        titleRes = R.string.feature_color_qr_title,
        descriptionRes = R.string.feature_color_qr_desc,
        category = FeatureCategory.PHOTO_TOOLS
    ),
    RAW_LUT_STUDIO(
        id = "raw_lut_studio",
        titleRes = R.string.studio_feature_raw_lut_title,
        descriptionRes = R.string.studio_feature_raw_lut_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),
    PRO_RAW_CAMERA(
        id = "pro_raw_camera",
        titleRes = R.string.feature_pro_raw_camera_title,
        descriptionRes = R.string.feature_pro_raw_camera_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),
    PHOTO_SCAN(
        id = "photo_scan",
        titleRes = R.string.feature_photo_scan_title,
        descriptionRes = R.string.feature_photo_scan_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),
    PHOTO_EDIT_STACK(
        id = "photo_edit_stack",
        titleRes = R.string.feature_photo_edit_stack_title,
        descriptionRes = R.string.feature_photo_edit_stack_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),
    PORTRAIT_RELIGHT_STUDIO(
        id = "portrait_relight_studio",
        titleRes = R.string.feature_portrait_relight_title,
        descriptionRes = R.string.feature_portrait_relight_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),
    BEST_TAKE_SWAP(
        id = "best_take_swap",
        titleRes = R.string.feature_best_take_title,
        descriptionRes = R.string.feature_best_take_desc,
        category = FeatureCategory.PHOTO_TOOLS,
        isImplemented = true
    ),

    // Playback Features
    MUSIC_SURFACE_LIBRARY(
        id = "music_surface_library",
        titleRes = R.string.feature_music_surface_title,
        descriptionRes = R.string.feature_music_surface_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    SMART_PLAYLISTS(
        id = "smart_playlists",
        titleRes = R.string.feature_smart_playlists_title,
        descriptionRes = R.string.feature_smart_playlists_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    UNIVERSAL_PLAYER(
        id = "universal_player",
        titleRes = R.string.feature_universal_player_title,
        descriptionRes = R.string.feature_universal_player_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    TRACKER_MIDI_AUDIOBOOK_PLAYER(
        id = "tracker_midi_audiobook_player",
        titleRes = R.string.feature_tracker_midi_title,
        descriptionRes = R.string.feature_tracker_midi_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    PIP_PLAYBACK(
        id = "pip_playback",
        titleRes = R.string.feature_pip_title,
        descriptionRes = R.string.feature_pip_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    BACKGROUND_AUDIO(
        id = "background_audio",
        titleRes = R.string.feature_background_audio_title,
        descriptionRes = R.string.feature_background_audio_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    MANUAL_DECODER_OVERRIDE(
        id = "manual_decoder_override",
        titleRes = R.string.feature_manual_decoder_title,
        descriptionRes = R.string.feature_manual_decoder_desc,
        category = FeatureCategory.PLAYBACK_FEATURES
    ),
    DLNA_CASTING(
        id = "dlna_casting",
        titleRes = R.string.feature_dlna_casting_title,
        descriptionRes = R.string.feature_dlna_casting_desc,
        category = FeatureCategory.PLAYBACK_FEATURES,
        isImplemented = true
    ),
    PODCASTS(
        id = "podcasts",
        titleRes = R.string.feature_podcasts_title,
        descriptionRes = R.string.feature_podcasts_desc,
        category = FeatureCategory.PLAYBACK_FEATURES,
        isImplemented = true
    ),
    LISTENING_STATS(
        id = "listening_stats",
        titleRes = R.string.feature_listening_stats_title,
        descriptionRes = R.string.feature_listening_stats_desc,
        category = FeatureCategory.PLAYBACK_FEATURES,
        isImplemented = true
    ),
    INTERNET_RADIO(
        id = "internet_radio",
        titleRes = R.string.feature_internet_radio_title,
        descriptionRes = R.string.feature_internet_radio_desc,
        category = FeatureCategory.PLAYBACK_FEATURES,
        isImplemented = true
    ),
    VOLUME_BOOSTER(
        id = "volume_booster",
        titleRes = R.string.feature_volume_booster_title,
        descriptionRes = R.string.feature_volume_booster_desc,
        category = FeatureCategory.PLAYBACK_FEATURES,
        isImplemented = true
    ),

    // Local AI & Self-Hosted Integrations
    LOCAL_AI_MODEL_MANAGER(
        id = "local_ai_model_manager",
        titleRes = R.string.feature_onnx_manager_title,
        descriptionRes = R.string.feature_onnx_manager_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    LOCAL_AI_BG_REMOVER(
        id = "local_ai_bg_remover",
        titleRes = R.string.feature_local_bg_remover_title,
        descriptionRes = R.string.feature_local_bg_remover_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    LOCAL_AI_MAGIC_ERASER(
        id = "local_ai_magic_eraser",
        titleRes = R.string.feature_local_magic_eraser_title,
        descriptionRes = R.string.feature_local_magic_eraser_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    LOCAL_AI_UPSCALER_FACE(
        id = "local_ai_upscaler_face",
        titleRes = R.string.feature_local_upscaler_title,
        descriptionRes = R.string.feature_local_upscaler_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    LOCAL_AI_OCR(
        id = "local_ai_ocr",
        titleRes = R.string.feature_local_ocr_title,
        descriptionRes = R.string.feature_local_ocr_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    LOCAL_AI_AUTO_TAGGING(
        id = "local_ai_auto_tagging",
        titleRes = R.string.feature_local_auto_tag_title,
        descriptionRes = R.string.feature_local_auto_tag_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED
    ),
    IMMICH(
        id = "immich",
        titleRes = R.string.feature_immich_title,
        descriptionRes = R.string.feature_immich_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    IMMICH_SMB_MEDIA(
        id = "immich_smb_media",
        titleRes = R.string.feature_smb_title,
        descriptionRes = R.string.feature_smb_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    SFTP_STORAGE(
        id = "sftp_storage",
        titleRes = R.string.feature_sftp_title,
        descriptionRes = R.string.feature_sftp_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    FTPS_STORAGE(
        id = "ftps_storage",
        titleRes = R.string.feature_ftps_title,
        descriptionRes = R.string.feature_ftps_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    WEBDAV_STORAGE(
        id = "webdav_storage",
        titleRes = R.string.feature_webdav_title,
        descriptionRes = R.string.feature_webdav_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    NEXTCLOUD_STORAGE(
        id = "nextcloud_storage",
        titleRes = R.string.feature_nextcloud_title,
        descriptionRes = R.string.feature_nextcloud_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    NEXTCLOUD_NOTES(
        id = "nextcloud_notes",
        titleRes = R.string.feature_nextcloud_notes_title,
        descriptionRes = R.string.feature_nextcloud_notes_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    CLOUD_ACCOUNTS_HUB(
        id = "cloud_accounts_hub",
        titleRes = R.string.feature_cloud_hub_title,
        descriptionRes = R.string.feature_cloud_hub_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    GOOGLE_DRIVE_STORAGE(
        id = "google_drive",
        titleRes = R.string.feature_gdrive_title,
        descriptionRes = R.string.feature_gdrive_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    DROPBOX_STORAGE(
        id = "dropbox_storage",
        titleRes = R.string.feature_dropbox_title,
        descriptionRes = R.string.feature_dropbox_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    ONEDRIVE_STORAGE(
        id = "onedrive_storage",
        titleRes = R.string.feature_onedrive_title,
        descriptionRes = R.string.feature_onedrive_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    BOX_STORAGE(
        id = "box_storage",
        titleRes = R.string.feature_box_title,
        descriptionRes = R.string.feature_box_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    S3_STORAGE(
        id = "s3_storage",
        titleRes = R.string.feature_s3_title,
        descriptionRes = R.string.feature_s3_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    FOLDER_SYNC(
        id = "folder_sync",
        titleRes = R.string.feature_folder_sync_title,
        descriptionRes = R.string.feature_folder_sync_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    IOPAINT_STUDIO(
        id = "iopaint_studio",
        titleRes = R.string.feature_iopaint_title,
        descriptionRes = R.string.feature_iopaint_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    IOPAINT_SNAPOTTER(
        id = "iopaint_snapotter",
        titleRes = R.string.feature_snapotter_title,
        descriptionRes = R.string.feature_snapotter_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    WORKFLOW_BUILDER(
        id = "workflow_builder",
        titleRes = R.string.feature_workflow_title,
        descriptionRes = R.string.feature_workflow_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    AI_VISION_LLM_STUDIO(
        id = "ai_vision_llm_studio",
        titleRes = R.string.feature_vision_llm_title,
        descriptionRes = R.string.feature_vision_llm_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    AI_IMAGE_ENHANCER(
        id = "ai_image_enhancer",
        titleRes = R.string.feature_ai_enhancer_title,
        descriptionRes = R.string.feature_ai_enhancer_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    NAVIDROME_MUSIC(
        id = "navidrome_music",
        titleRes = R.string.feature_navidrome_title,
        descriptionRes = R.string.feature_navidrome_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    JELLYFIN_VIDEO_TV(
        id = "jellyfin_video_tv",
        titleRes = R.string.feature_jellyfin_title,
        descriptionRes = R.string.feature_jellyfin_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    AUDIOBOOKSHELF(
        id = "audiobookshelf",
        titleRes = R.string.feature_audiobookshelf_title,
        descriptionRes = R.string.feature_audiobookshelf_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    AI_SUBTITLES_STEMS(
        id = "ai_subtitles_stems",
        titleRes = R.string.feature_ai_subtitles_stems_title,
        descriptionRes = R.string.feature_ai_subtitles_stems_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    LOCALSEND_LAN_DROP(
        id = "localsend_lan_drop",
        titleRes = R.string.feature_localsend_title,
        descriptionRes = R.string.feature_localsend_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    PAPERLESS_NGX(
        id = "paperless_ngx",
        titleRes = R.string.feature_paperless_title,
        descriptionRes = R.string.feature_paperless_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    OPDS_BOOKS_COMICS(
        id = "opds_books_comics",
        titleRes = R.string.feature_opds_title,
        descriptionRes = R.string.feature_opds_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    TRANSFERS_QUEUE(
        id = "transfers_queue",
        titleRes = R.string.feature_transfers_queue_title,
        descriptionRes = R.string.feature_transfers_queue_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    ),
    SSH_TERMINAL(
        id = "ssh_terminal",
        titleRes = R.string.feature_ssh_terminal_title,
        descriptionRes = R.string.feature_ssh_terminal_desc,
        category = FeatureCategory.AI_AND_SELF_HOSTED,
        isImplemented = true
    ),
    WATCH_FOLDER_RULES(
        id = "watch_folder_rules",
        titleRes = R.string.feature_watch_folder_rules_title,
        descriptionRes = R.string.feature_watch_folder_rules_desc,
        category = FeatureCategory.FILE_EXPLORER,
        isImplemented = true
    );

    companion object {
        val implementedEntries: List<AppFeature>
            get() = entries.filter { it.isImplemented }

        fun fromId(id: String): AppFeature? = entries.firstOrNull { it.id == id }
    }
}
