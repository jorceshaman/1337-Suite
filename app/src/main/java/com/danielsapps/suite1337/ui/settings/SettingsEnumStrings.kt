package com.danielsapps.suite1337.ui.settings

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.s3.S3ProviderPreset
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.data.local.FgsQuotaType

@get:StringRes
val StorageBucketId.titleRes: Int
    get() = when (this) {
        StorageBucketId.AI_MODELS -> R.string.bucket_ai_models_title
        StorageBucketId.AI_MODEL_ORPHAN_PARTS -> R.string.bucket_ai_model_orphan_parts_title
        StorageBucketId.RECYCLE_BIN -> R.string.bucket_recycle_bin_title
        StorageBucketId.OFFLINE_MUSIC -> R.string.bucket_offline_music_title
        StorageBucketId.OFFLINE_AUDIOBOOKS -> R.string.bucket_offline_audiobooks_title
        StorageBucketId.OFFLINE_PODCASTS -> R.string.bucket_offline_podcasts_title
        StorageBucketId.OFFLINE_VIDEOS -> R.string.bucket_offline_videos_title
        StorageBucketId.STUDIO_DRAFTS -> R.string.bucket_studio_drafts_title
        StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA -> R.string.bucket_orphan_parts_temp_data_title
        StorageBucketId.DATABASES -> R.string.bucket_databases_title
        StorageBucketId.OTHER_APP_DATA -> R.string.bucket_other_app_data_title
        StorageBucketId.MEDIA_SCRATCH -> R.string.bucket_media_scratch_title
        StorageBucketId.WAVEFORMS -> R.string.bucket_waveforms_title
        StorageBucketId.SMART_SHARE -> R.string.bucket_smart_share_title
        StorageBucketId.APK_INSTALL_STAGING -> R.string.bucket_apk_staging_title
        StorageBucketId.THUMBNAILS -> R.string.bucket_thumbnails_title
        StorageBucketId.OTHER_CACHE -> R.string.bucket_other_cache_title
    }

@get:StringRes
val StorageBucketId.subtitleRes: Int
    get() = when (this) {
        StorageBucketId.AI_MODELS -> R.string.bucket_ai_models_sub
        StorageBucketId.AI_MODEL_ORPHAN_PARTS -> R.string.bucket_ai_model_orphan_parts_sub
        StorageBucketId.RECYCLE_BIN -> R.string.bucket_recycle_bin_sub
        StorageBucketId.OFFLINE_MUSIC -> R.string.bucket_offline_music_sub
        StorageBucketId.OFFLINE_AUDIOBOOKS -> R.string.bucket_offline_audiobooks_sub
        StorageBucketId.OFFLINE_PODCASTS -> R.string.bucket_offline_podcasts_sub
        StorageBucketId.OFFLINE_VIDEOS -> R.string.bucket_offline_videos_sub
        StorageBucketId.STUDIO_DRAFTS -> R.string.bucket_studio_drafts_sub
        StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA -> R.string.bucket_orphan_parts_temp_data_sub
        StorageBucketId.DATABASES -> R.string.bucket_databases_sub
        StorageBucketId.OTHER_APP_DATA -> R.string.bucket_other_app_data_sub
        StorageBucketId.MEDIA_SCRATCH -> R.string.bucket_media_scratch_sub
        StorageBucketId.WAVEFORMS -> R.string.bucket_waveforms_sub
        StorageBucketId.SMART_SHARE -> R.string.bucket_smart_share_sub
        StorageBucketId.APK_INSTALL_STAGING -> R.string.bucket_apk_staging_sub
        StorageBucketId.THUMBNAILS -> R.string.bucket_thumbnails_sub
        StorageBucketId.OTHER_CACHE -> R.string.bucket_other_cache_sub
    }

@get:StringRes
val VideoCodecOption.labelRes: Int
    get() = when (this) {
        VideoCodecOption.MATCH_SOURCE -> R.string.video_codec_match_source
        VideoCodecOption.H264 -> R.string.video_codec_h264
        VideoCodecOption.HEVC -> R.string.video_codec_hevc
        VideoCodecOption.AV1 -> R.string.video_codec_av1
        VideoCodecOption.VP9 -> R.string.video_codec_vp9
        VideoCodecOption.VP8 -> R.string.video_codec_vp8
        VideoCodecOption.APV -> R.string.video_codec_apv
        VideoCodecOption.PRORES -> R.string.video_codec_prores
    }

@get:StringRes
val AudioCodecOption.labelRes: Int
    get() = when (this) {
        AudioCodecOption.MATCH_SOURCE -> R.string.audio_codec_match_source
        AudioCodecOption.AAC -> R.string.audio_codec_aac
        AudioCodecOption.OPUS -> R.string.audio_codec_opus
        AudioCodecOption.VORBIS -> R.string.audio_codec_vorbis
        AudioCodecOption.FLAC -> R.string.audio_codec_flac
        AudioCodecOption.ALAC -> R.string.audio_codec_alac
        AudioCodecOption.MP3 -> R.string.audio_codec_mp3
        AudioCodecOption.PCM_16 -> R.string.audio_codec_pcm16
        AudioCodecOption.PCM_24 -> R.string.audio_codec_pcm24
        AudioCodecOption.AC3 -> R.string.audio_codec_ac3
        AudioCodecOption.EAC3 -> R.string.audio_codec_eac3
        AudioCodecOption.MUTE -> R.string.audio_codec_mute
    }

@get:StringRes
val ImageOutputFormat.labelRes: Int
    get() = when (this) {
        ImageOutputFormat.JPEG -> R.string.image_format_jpeg
        ImageOutputFormat.PNG -> R.string.image_format_png
        ImageOutputFormat.WEBP -> R.string.image_format_webp_lossy
        ImageOutputFormat.WEBP_LOSSLESS -> R.string.image_format_webp_lossless
        ImageOutputFormat.AVIF -> R.string.image_format_avif
        ImageOutputFormat.HEIC -> R.string.image_format_heic
        ImageOutputFormat.JXL -> R.string.image_format_jxl
        ImageOutputFormat.TIFF -> R.string.image_format_tiff
        ImageOutputFormat.BMP -> R.string.image_format_bmp
    }

@get:StringRes
val ShizukuStatus.labelRes: Int
    get() = when (this) {
        ShizukuStatus.DISABLED -> R.string.shizuku_status_disabled
        ShizukuStatus.NOT_RUNNING -> R.string.shizuku_status_not_running
        ShizukuStatus.PERMISSION_REQUIRED -> R.string.shizuku_status_permission_required
        ShizukuStatus.CONNECTING -> R.string.shizuku_status_connecting
        ShizukuStatus.CONNECTED -> R.string.shizuku_status_connected
        ShizukuStatus.ERROR -> R.string.shizuku_status_error
    }

@get:StringRes
val RootStatus.labelRes: Int
    get() = when (this) {
        RootStatus.DISABLED -> R.string.root_status_disabled
        RootStatus.UNVERIFIED -> R.string.root_status_unverified
        RootStatus.CHECKING -> R.string.root_status_checking
        RootStatus.GRANTED -> R.string.root_status_granted
        RootStatus.DENIED_OR_UNAVAILABLE -> R.string.root_status_denied
    }

@get:StringRes
val TwoTierConnectionState.labelRes: Int
    get() = when (this) {
        TwoTierConnectionState.CONNECTING -> R.string.connection_state_connecting
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> R.string.connection_state_local
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> R.string.connection_state_remote
        TwoTierConnectionState.UNREACHABLE -> R.string.connection_state_unreachable
    }

@get:StringRes
val RemoteServiceId.displayNameRes: Int
    get() = when (this) {
        RemoteServiceId.IMMICH -> R.string.service_immich_name
        RemoteServiceId.SMB -> R.string.service_smb_name
        RemoteServiceId.SFTP -> R.string.service_sftp_name
        RemoteServiceId.FTPS -> R.string.service_ftps_name
        RemoteServiceId.WEBDAV -> R.string.service_webdav_name
        RemoteServiceId.NEXTCLOUD -> R.string.service_nextcloud_name
        RemoteServiceId.IOPAINT -> R.string.service_iopaint_name
        RemoteServiceId.SNAPOTTER -> R.string.service_snapotter_name
        RemoteServiceId.GOOGLE_DRIVE -> R.string.service_gdrive_name
        RemoteServiceId.DROPBOX -> R.string.service_dropbox_name
        RemoteServiceId.ONEDRIVE -> R.string.service_onedrive_name
        RemoteServiceId.BOX -> R.string.service_box_name
        RemoteServiceId.S3 -> R.string.service_s3_name
        RemoteServiceId.SELF_HOSTED_LLM -> R.string.service_self_hosted_llm_name
        RemoteServiceId.OPENAI_COMPATIBLE -> R.string.service_openai_byok_name
        RemoteServiceId.GEMINI_CLOUD -> R.string.service_gemini_byok_name
        RemoteServiceId.NAVIDROME -> R.string.service_navidrome_name
        RemoteServiceId.JELLYFIN -> R.string.service_jellyfin_name
        RemoteServiceId.AUDIOBOOKSHELF -> R.string.service_audiobookshelf_name
        RemoteServiceId.GPODDER -> R.string.service_gpodder_name
        RemoteServiceId.LISTENBRAINZ -> R.string.service_listenbrainz_name
        RemoteServiceId.FASTER_WHISPER -> R.string.service_faster_whisper_name
        RemoteServiceId.COMFYUI -> R.string.service_comfyui_name
        RemoteServiceId.SD_WEBUI_FORGE -> R.string.service_sd_forge_name
        RemoteServiceId.PAPERLESS_NGX -> R.string.service_paperless_name
        RemoteServiceId.OPDS -> R.string.service_opds_name
    }

@get:StringRes
val RemoteServiceId.subtitleRes: Int
    get() = when (this) {
        RemoteServiceId.IMMICH -> R.string.service_immich_sub
        RemoteServiceId.SMB -> R.string.service_smb_sub
        RemoteServiceId.SFTP -> R.string.service_sftp_sub
        RemoteServiceId.FTPS -> R.string.service_ftps_sub
        RemoteServiceId.WEBDAV -> R.string.service_webdav_sub
        RemoteServiceId.NEXTCLOUD -> R.string.service_nextcloud_sub
        RemoteServiceId.IOPAINT -> R.string.service_iopaint_sub
        RemoteServiceId.SNAPOTTER -> R.string.service_snapotter_sub
        RemoteServiceId.GOOGLE_DRIVE -> R.string.service_gdrive_sub
        RemoteServiceId.DROPBOX -> R.string.service_dropbox_sub
        RemoteServiceId.ONEDRIVE -> R.string.service_onedrive_sub
        RemoteServiceId.BOX -> R.string.service_box_sub
        RemoteServiceId.S3 -> R.string.service_s3_sub
        RemoteServiceId.SELF_HOSTED_LLM -> R.string.service_self_hosted_llm_sub
        RemoteServiceId.OPENAI_COMPATIBLE -> R.string.service_openai_byok_sub
        RemoteServiceId.GEMINI_CLOUD -> R.string.service_gemini_byok_sub
        RemoteServiceId.NAVIDROME -> R.string.service_navidrome_sub
        RemoteServiceId.JELLYFIN -> R.string.service_jellyfin_sub
        RemoteServiceId.AUDIOBOOKSHELF -> R.string.service_audiobookshelf_sub
        RemoteServiceId.GPODDER -> R.string.service_gpodder_sub
        RemoteServiceId.LISTENBRAINZ -> R.string.service_listenbrainz_sub
        RemoteServiceId.FASTER_WHISPER -> R.string.service_faster_whisper_sub
        RemoteServiceId.COMFYUI -> R.string.service_comfyui_sub
        RemoteServiceId.SD_WEBUI_FORGE -> R.string.service_sd_forge_sub
        RemoteServiceId.PAPERLESS_NGX -> R.string.service_paperless_sub
        RemoteServiceId.OPDS -> R.string.service_opds_sub
    }

@get:StringRes
val LocalAiCapability.displayNameRes: Int
    get() = when (this) {
        LocalAiCapability.BACKGROUND_REMOVAL -> R.string.ai_cap_bg_removal
        LocalAiCapability.OBJECT_ERASE_INPAINT -> R.string.ai_cap_magic_eraser
        LocalAiCapability.SMART_TAP_SELECT -> R.string.ai_cap_tap_select
        LocalAiCapability.SUPER_RES_UPSCALE -> R.string.ai_cap_upscale
        LocalAiCapability.FACE_RESTORATION -> R.string.ai_cap_face_restore
        LocalAiCapability.LOCAL_OCR -> R.string.ai_cap_ocr
        LocalAiCapability.AUTO_IMAGE_TAGGER -> R.string.ai_cap_auto_tag
        LocalAiCapability.PHOTO_COLORIZATION -> R.string.ai_cap_colorize
        LocalAiCapability.SPEECH_TO_SUBTITLES -> R.string.ai_cap_speech_subtitles
        LocalAiCapability.AUDIO_STEM_SEPARATION -> R.string.ai_cap_stem_split
        LocalAiCapability.NEURAL_TTS -> R.string.ai_capability_neural_tts
        LocalAiCapability.DEPTH_ESTIMATION -> R.string.ai_capability_depth_estimation
        LocalAiCapability.FACE_LANDMARKS -> R.string.ai_capability_face_landmarks
        LocalAiCapability.SEMANTIC_TEXT_SEARCH -> R.string.ai_capability_semantic_text_search
        LocalAiCapability.VOICE_ACTIVITY_DETECTION -> R.string.ai_capability_voice_activity_detection
        LocalAiCapability.SPEECH_DENOISING -> R.string.ai_capability_speech_denoising
    }

@get:StringRes
val S3ProviderPreset.labelRes: Int
    get() = when (this) {
        S3ProviderPreset.MINIO -> R.string.s3_preset_minio
        S3ProviderPreset.CLOUDFLARE_R2 -> R.string.s3_preset_r2
        S3ProviderPreset.BACKBLAZE_B2 -> R.string.s3_preset_b2
        S3ProviderPreset.AWS_S3 -> R.string.s3_preset_aws
        S3ProviderPreset.CUSTOM -> R.string.s3_preset_custom
    }

@get:StringRes
val FgsQuotaType.labelRes: Int
    get() = when (this) {
        FgsQuotaType.DATA_SYNC -> R.string.bg_quota_file_sync_label
        FgsQuotaType.MEDIA_PROCESSING -> R.string.bg_quota_media_ai_label
    }
