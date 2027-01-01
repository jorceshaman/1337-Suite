package com.danielsapps.suite1337.core.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoFilter
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WifiTethering
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature

internal fun buildAiRemoteAndStandaloneDrawerItems(): List<DrawerItemSpec> = listOf(
    // ---- Local & Remote AI ----
    DrawerItemSpec(
        id = "ai_bg_remover",
        route = "local_ai_studio?tool=bg_remover&uri=",
        titleRes = R.string.drawer_item_ai_bg_remover,
        subtitleRes = R.string.drawer_sub_ai_bg_remover,
        icon = Icons.Rounded.PersonRemove,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 0,
        featureId = AppFeature.LOCAL_AI_BG_REMOVER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LOCAL_AI_STUDIO,
        localAiToolArg = "bg_remover"
    ),
    DrawerItemSpec(
        id = "ai_magic_eraser",
        route = "local_ai_studio?tool=magic_eraser&uri=",
        titleRes = R.string.drawer_item_ai_magic_eraser,
        subtitleRes = R.string.drawer_sub_ai_magic_eraser,
        icon = Icons.Rounded.AutoFixHigh,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 1,
        featureId = AppFeature.LOCAL_AI_MAGIC_ERASER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LOCAL_AI_STUDIO,
        localAiToolArg = "magic_eraser"
    ),
    DrawerItemSpec(
        id = "ai_upscaler_face",
        route = "local_ai_studio?tool=upscaler_face&uri=",
        titleRes = R.string.drawer_item_ai_upscaler_face,
        subtitleRes = R.string.drawer_sub_ai_upscaler_face,
        icon = Icons.Rounded.FaceRetouchingNatural,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 2,
        featureId = AppFeature.LOCAL_AI_UPSCALER_FACE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LOCAL_AI_STUDIO,
        localAiToolArg = "upscaler_face"
    ),
    DrawerItemSpec(
        id = "ai_offline_ocr",
        route = "local_ai_studio?tool=offline_ocr&uri=",
        titleRes = R.string.drawer_item_ai_offline_ocr,
        subtitleRes = R.string.drawer_sub_ai_offline_ocr,
        icon = Icons.Rounded.DocumentScanner,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 3,
        featureId = AppFeature.LOCAL_AI_OCR.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LOCAL_AI_STUDIO,
        localAiToolArg = "offline_ocr"
    ),
    DrawerItemSpec(
        id = "ai_auto_tagger",
        route = "local_ai_studio?tool=auto_tagger&uri=",
        titleRes = R.string.drawer_item_ai_auto_tagger,
        subtitleRes = R.string.drawer_sub_ai_auto_tagger,
        icon = Icons.Rounded.Sell,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 4,
        featureId = AppFeature.LOCAL_AI_AUTO_TAGGING.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LOCAL_AI_STUDIO,
        localAiToolArg = "auto_tagger"
    ),
    DrawerItemSpec(
        id = "onnx_model_manager",
        route = "onnx_model_manager?capability=&importUri=",
        titleRes = R.string.drawer_item_onnx_model_manager,
        subtitleRes = R.string.feature_onnx_manager_desc,
        icon = Icons.Rounded.Memory,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 5,
        featureId = AppFeature.LOCAL_AI_MODEL_MANAGER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_ONNX_MODEL_MANAGER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_IOPAINT_STUDIO,
        route = "iopaint_studio?uri=",
        titleRes = R.string.drawer_item_iopaint_studio,
        subtitleRes = R.string.drawer_sub_iopaint_studio,
        icon = Icons.Rounded.AutoAwesome,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 6,
        featureId = AppFeature.IOPAINT_STUDIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_IOPAINT_STUDIO,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.IOPAINT)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_VISION_AI_STUDIO,
        route = "vision_ai_studio?uri=&bucketId=&prompt=",
        titleRes = R.string.drawer_item_vision_ai_studio,
        subtitleRes = R.string.feature_vision_llm_desc,
        icon = Icons.Rounded.AutoAwesome,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 7,
        featureId = AppFeature.AI_VISION_LLM_STUDIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_VISION_AI_STUDIO,
        requiredAnyConfiguredServices = setOf(
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.OPENAI_COMPATIBLE,
            RemoteServiceId.GEMINI_CLOUD
        )
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_AI_IMAGE_ENHANCER,
        route = "ai_enhancer_studio?uri=",
        titleRes = R.string.drawer_item_ai_enhancer,
        subtitleRes = R.string.drawer_sub_ai_enhancer,
        icon = Icons.Rounded.AutoFixHigh,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 8,
        featureId = AppFeature.AI_IMAGE_ENHANCER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_AI_ENHANCER_STUDIO
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SNAPOTTER_STUDIO,
        route = "snapotter_studio?uri=",
        titleRes = R.string.drawer_item_snapotter_studio,
        subtitleRes = R.string.drawer_sub_snapotter_studio,
        icon = Icons.Rounded.PhotoFilter,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 9,
        featureId = AppFeature.IOPAINT_SNAPOTTER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SNAPOTTER_STUDIO,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.SNAPOTTER)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_WORKFLOW_BUILDER,
        route = "workflow_builder?uri=",
        titleRes = R.string.drawer_item_workflow_builder,
        subtitleRes = R.string.drawer_sub_workflow_builder,
        icon = Icons.Rounded.Build,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 10,
        featureId = AppFeature.WORKFLOW_BUILDER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_WORKFLOW_BUILDER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_AI_SUBTITLES_STEMS,
        route = "ai_subtitles_stems?uri=&tab=SUBTITLES",
        titleRes = R.string.drawer_item_ai_subtitles_stems,
        subtitleRes = R.string.drawer_sub_ai_subtitles_stems,
        icon = Icons.Rounded.GraphicEq,
        parentGroupId = DrawerDestinationRegistry.GROUP_LOCAL_REMOTE_AI,
        defaultOrder = 11,
        featureId = AppFeature.AI_SUBTITLES_STEMS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_AI_SUBTITLES_STEMS
    ),

    // ---- Remote Servers ----
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_IMMICH_BROWSER,
        route = "immich_browser",
        titleRes = R.string.brand_immich,
        subtitleRes = R.string.feature_immich_desc,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 0,
        featureId = AppFeature.IMMICH.id,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.IMMICH)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_NAVIDROME_MUSIC,
        route = "navidrome_music?tab=LIBRARY",
        titleRes = R.string.drawer_item_navidrome_music,
        subtitleRes = R.string.drawer_sub_navidrome_music,
        icon = Icons.Rounded.LibraryMusic,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 1,
        featureId = AppFeature.NAVIDROME_MUSIC.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_NAVIDROME_MUSIC,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.NAVIDROME)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_JELLYFIN_VIDEO_TV,
        route = "jellyfin_video_tv?tab=HOME",
        titleRes = R.string.drawer_item_jellyfin_video_tv,
        subtitleRes = R.string.drawer_sub_jellyfin_video_tv,
        icon = Icons.Rounded.LiveTv,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 2,
        featureId = AppFeature.JELLYFIN_VIDEO_TV.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_JELLYFIN_VIDEO_TV,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.JELLYFIN)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_AUDIOBOOKSHELF,
        route = "audiobookshelf?tab=IN_PROGRESS",
        titleRes = R.string.drawer_item_audiobookshelf,
        subtitleRes = R.string.drawer_sub_audiobookshelf,
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 3,
        featureId = AppFeature.AUDIOBOOKSHELF.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_AUDIOBOOKSHELF,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.AUDIOBOOKSHELF)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SMB_SHARE,
        route = "explorer?mountId=smb_primary&path=",
        titleRes = R.string.drawer_item_smb_share,
        subtitleRes = R.string.feature_smb_desc,
        icon = Icons.Rounded.FolderShared,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 1,
        featureId = AppFeature.IMMICH_SMB_MEDIA.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "smb_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.SMB)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SFTP_SERVER,
        route = "explorer?mountId=sftp_primary&path=",
        titleRes = R.string.drawer_item_sftp_server,
        subtitleRes = R.string.feature_sftp_desc,
        icon = Icons.Rounded.Terminal,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 2,
        featureId = AppFeature.SFTP_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "sftp_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.SFTP)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_FTPS_SERVER,
        route = "explorer?mountId=ftps_primary&path=",
        titleRes = R.string.drawer_item_ftps_server,
        subtitleRes = R.string.feature_ftps_desc,
        icon = Icons.Rounded.Dns,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 3,
        featureId = AppFeature.FTPS_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "ftps_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.FTPS)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_WEBDAV_SERVER,
        route = "explorer?mountId=webdav_primary&path=",
        titleRes = R.string.drawer_item_webdav_server,
        subtitleRes = R.string.feature_webdav_desc,
        icon = Icons.Rounded.Cloud,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 4,
        featureId = AppFeature.WEBDAV_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "webdav_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.WEBDAV)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_NEXTCLOUD_SERVER,
        route = "explorer?mountId=nextcloud_primary&path=",
        titleRes = R.string.drawer_item_nextcloud_server,
        subtitleRes = R.string.drawer_sub_nextcloud_server,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 5,
        featureId = AppFeature.NEXTCLOUD_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "nextcloud_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.NEXTCLOUD)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_NEXTCLOUD_NOTES,
        route = "text_code_editor?mountId=nextcloud_notes&path=&uri=&name=",
        titleRes = R.string.drawer_item_nextcloud_notes,
        subtitleRes = R.string.drawer_sub_nextcloud_notes,
        icon = Icons.Rounded.EditNote,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 6,
        featureId = AppFeature.NEXTCLOUD_NOTES.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_TEXT_CODE_EDITOR,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.NEXTCLOUD)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_CLOUD_ACCOUNTS,
        route = "cloud_accounts",
        titleRes = R.string.drawer_item_cloud_accounts,
        subtitleRes = R.string.feature_cloud_hub_desc,
        icon = Icons.Rounded.Cloud,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 5,
        featureId = AppFeature.CLOUD_ACCOUNTS_HUB.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_GOOGLE_DRIVE,
        route = "explorer?mountId=gdrive_primary&path=",
        titleRes = R.string.drawer_item_google_drive,
        subtitleRes = R.string.feature_gdrive_desc,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 6,
        featureId = AppFeature.GOOGLE_DRIVE_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "gdrive_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.GOOGLE_DRIVE)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_DROPBOX,
        route = "explorer?mountId=dropbox_primary&path=",
        titleRes = R.string.drawer_item_dropbox,
        subtitleRes = R.string.feature_dropbox_desc,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 7,
        featureId = AppFeature.DROPBOX_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "dropbox_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.DROPBOX)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_ONEDRIVE,
        route = "explorer?mountId=onedrive_primary&path=",
        titleRes = R.string.drawer_item_onedrive,
        subtitleRes = R.string.feature_onedrive_desc,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 8,
        featureId = AppFeature.ONEDRIVE_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "onedrive_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.ONEDRIVE)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_BOX,
        route = "explorer?mountId=box_primary&path=",
        titleRes = R.string.drawer_item_box,
        subtitleRes = R.string.feature_box_desc,
        icon = Icons.Rounded.CloudQueue,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 9,
        featureId = AppFeature.BOX_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "box_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.BOX)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_S3_STORAGE,
        route = "explorer?mountId=s3_primary&path=",
        titleRes = R.string.drawer_item_s3_storage,
        subtitleRes = R.string.feature_s3_desc,
        icon = Icons.Rounded.Storage,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 10,
        featureId = AppFeature.S3_STORAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER,
        explorerMountIdArg = "s3_primary",
        requiredAnyConfiguredServices = setOf(RemoteServiceId.S3)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_FOLDER_SYNC,
        route = "folder_sync",
        titleRes = R.string.drawer_item_folder_sync,
        subtitleRes = R.string.drawer_sub_folder_sync,
        icon = Icons.Rounded.SyncAlt,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 11,
        featureId = AppFeature.FOLDER_SYNC.id,
        requiredAnyConfiguredServices = setOf(
            RemoteServiceId.SMB, RemoteServiceId.SFTP, RemoteServiceId.FTPS,
            RemoteServiceId.WEBDAV, RemoteServiceId.NEXTCLOUD, RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX, RemoteServiceId.ONEDRIVE, RemoteServiceId.BOX,
            RemoteServiceId.S3, RemoteServiceId.IMMICH
        )
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_LOCALSEND_LAN_DROP,
        route = "localsend_lan_drop",
        titleRes = R.string.drawer_item_localsend,
        subtitleRes = R.string.drawer_sub_localsend,
        icon = Icons.Rounded.WifiTethering,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 12,
        featureId = AppFeature.LOCALSEND_LAN_DROP.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PAPERLESS_NGX,
        route = "paperless_browser",
        titleRes = R.string.drawer_item_paperless,
        subtitleRes = R.string.drawer_sub_paperless,
        icon = Icons.Rounded.DocumentScanner,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 13,
        featureId = AppFeature.PAPERLESS_NGX.id,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.PAPERLESS_NGX)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_OPDS_BOOKS_COMICS,
        route = "opds_browser",
        titleRes = R.string.drawer_item_opds,
        subtitleRes = R.string.drawer_sub_opds,
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 14,
        featureId = AppFeature.OPDS_BOOKS_COMICS.id,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.OPDS)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SSH_TERMINAL,
        route = "ssh_terminal?profileId=&mode=",
        titleRes = R.string.drawer_item_ssh_terminal,
        subtitleRes = R.string.drawer_sub_ssh_terminal,
        icon = Icons.Rounded.Terminal,
        parentGroupId = DrawerDestinationRegistry.GROUP_REMOTE_SERVERS,
        defaultOrder = 15,
        featureId = AppFeature.SSH_TERMINAL.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SSH_TERMINAL
    ),

    // ---- Standalone Top-Level Destinations ----
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_TRANSFERS_QUEUE,
        route = "transfers_queue",
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_TRANSFERS_QUEUE,
        titleRes = R.string.drawer_item_transfers_activity_quotas,
        subtitleRes = R.string.drawer_sub_transfers_activity_quotas,
        icon = Icons.Rounded.SwapVert,
        parentGroupId = null,
        defaultOrder = 6,
        featureId = AppFeature.TRANSFERS_QUEUE.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SETTINGS,
        route = "settings",
        navGraphRoutePattern = "settings?category={category}",
        titleRes = R.string.drawer_item_settings,
        subtitleRes = R.string.settings_title,
        icon = Icons.Rounded.Settings,
        parentGroupId = null,
        defaultOrder = 7,
        featureId = null
    )
)
