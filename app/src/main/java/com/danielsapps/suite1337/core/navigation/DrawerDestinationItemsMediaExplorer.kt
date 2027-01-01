package com.danielsapps.suite1337.core.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BrandingWatermark
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesomeMosaic
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoFilter
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.WifiTethering
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature

internal fun buildMediaAndExplorerDrawerItems(): List<DrawerItemSpec> = listOf(
    // ---- Gallery ----
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_GALLERY_FOLDERS,
        route = "gallery",
        titleRes = R.string.drawer_item_gallery_folders,
        subtitleRes = R.string.drawer_sub_gallery_folders,
        icon = Icons.Rounded.PhotoLibrary,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 0,
        featureId = null
    ),
    DrawerItemSpec(
        id = "gallery_search",
        route = "search?query=&bucketId=",
        titleRes = R.string.drawer_item_gallery_search,
        subtitleRes = R.string.feature_gallery_search_desc,
        icon = Icons.Rounded.Search,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 1,
        featureId = AppFeature.GALLERY_SEARCH.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SEARCH
    ),
    DrawerItemSpec(
        id = "gallery_places",
        route = "places",
        titleRes = R.string.drawer_item_gallery_places,
        subtitleRes = R.string.feature_gallery_places_desc,
        icon = Icons.Rounded.LocationOn,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 2,
        featureId = AppFeature.GALLERY_PLACES.id
    ),
    DrawerItemSpec(
        id = "health_scanner",
        route = "health_scanner",
        titleRes = R.string.drawer_item_health_scanner,
        subtitleRes = R.string.drawer_sub_health_scanner,
        icon = Icons.Rounded.FindInPage,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 3,
        featureId = AppFeature.HEALTH_SCANNER.id
    ),
    DrawerItemSpec(
        id = "batch_rename",
        route = "batch_rename",
        titleRes = R.string.drawer_item_batch_rename,
        subtitleRes = R.string.drawer_sub_batch_rename,
        icon = Icons.Rounded.DriveFileRenameOutline,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 4,
        featureId = AppFeature.BATCH_RENAME.id
    ),
    DrawerItemSpec(
        id = "recycle_bin",
        route = "recycle_bin",
        titleRes = R.string.drawer_item_recycle_bin,
        subtitleRes = R.string.feature_recycle_bin_desc,
        icon = Icons.Rounded.DeleteOutline,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 5,
        featureId = AppFeature.RECYCLE_BIN.id,
        requiresPrivacyUnlock = true
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PRO_RAW_CAMERA_GALLERY,
        route = DrawerDestinationRegistry.PATTERN_PRO_RAW_CAMERA,
        titleRes = R.string.drawer_item_pro_raw_camera,
        subtitleRes = R.string.drawer_sub_pro_raw_camera,
        icon = Icons.Rounded.PhotoCamera,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 6,
        featureId = AppFeature.PRO_RAW_CAMERA.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PRO_RAW_CAMERA
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PHOTO_SCAN_GALLERY,
        route = DrawerDestinationRegistry.PATTERN_PHOTO_SCAN,
        titleRes = R.string.drawer_item_photo_scan,
        subtitleRes = R.string.drawer_sub_photo_scan,
        icon = Icons.Rounded.DocumentScanner,
        parentGroupId = DrawerDestinationRegistry.GROUP_GALLERY,
        defaultOrder = 7,
        featureId = AppFeature.PHOTO_SCAN.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PHOTO_SCAN
    ),

    // ---- File Explorer ----
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_FILE_EXPLORER,
        route = "explorer?mountId=&path=",
        titleRes = R.string.drawer_item_file_explorer,
        subtitleRes = R.string.drawer_sub_file_explorer,
        icon = Icons.Rounded.Folder,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 0,
        featureId = AppFeature.FILE_EXPLORER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_EXPLORER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_TEXT_CODE_EDITOR,
        route = "text_code_editor?mountId=&path=&uri=&name=",
        titleRes = R.string.drawer_item_text_code_editor,
        subtitleRes = R.string.drawer_sub_text_code_editor,
        icon = Icons.Rounded.Code,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 1,
        featureId = AppFeature.TEXT_CODE_EDITOR.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_TEXT_CODE_EDITOR
    ),
    DrawerItemSpec(
        id = "hex_viewer",
        route = "hex_viewer?mountId=&path=&uri=&name=",
        titleRes = R.string.drawer_item_hex_viewer,
        subtitleRes = R.string.drawer_sub_hex_viewer,
        icon = Icons.Rounded.Memory,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 2,
        featureId = AppFeature.HEX_VIEWER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_HEX_VIEWER
    ),
    DrawerItemSpec(
        id = "sqlite_apk_inspector",
        route = "sqlite_viewer?mountId=&path=&uri=&name=",
        titleRes = R.string.drawer_item_sqlite_apk_inspector,
        subtitleRes = R.string.drawer_sub_sqlite_apk_inspector,
        icon = Icons.Rounded.Storage,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 3,
        featureId = AppFeature.SQLITE_APK_INSPECTOR.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SQLITE_VIEWER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_HOST_DEVICE_FILES,
        route = "device_host_server",
        titleRes = R.string.drawer_item_host_device_files,
        subtitleRes = R.string.drawer_sub_host_device_files,
        icon = Icons.Rounded.WifiTethering,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 4,
        featureId = AppFeature.LAN_FILE_SERVER.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_BOOKS_DOCS_SHELF,
        route = "books_docs_shelf",
        titleRes = R.string.drawer_item_books_docs_shelf,
        subtitleRes = R.string.drawer_sub_books_docs_shelf,
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 4,
        featureId = AppFeature.BOOKS_DOCS_SHELF.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PDF_DOCUMENT_SCANNER,
        route = "pdf_viewer?mountId=&path=&uri=&name=&mode=",
        titleRes = R.string.drawer_item_pdf_scanner,
        subtitleRes = R.string.drawer_sub_pdf_scanner,
        icon = Icons.Rounded.DocumentScanner,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 5,
        featureId = AppFeature.PDF_DOCUMENT_SCANNER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PDF_VIEWER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_CRYPTOMATOR_VAULTS,
        route = "cryptomator_vaults?mountId=&path=",
        titleRes = R.string.drawer_item_cryptomator_vaults,
        subtitleRes = R.string.drawer_sub_cryptomator_vaults,
        icon = Icons.Rounded.EnhancedEncryption,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 6,
        featureId = AppFeature.CRYPTOMATOR_VAULTS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_CRYPTOMATOR_VAULTS
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_STORAGE_TREEMAP,
        route = "storage_treemap?mountId=&path=",
        titleRes = R.string.drawer_item_storage_treemap,
        subtitleRes = R.string.drawer_sub_storage_treemap,
        icon = Icons.Rounded.PieChart,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 7,
        featureId = AppFeature.STORAGE_TREEMAP.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_STORAGE_TREEMAP
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_APP_MANAGER,
        route = "app_manager?tab=",
        titleRes = R.string.drawer_item_app_manager,
        subtitleRes = R.string.drawer_sub_app_manager,
        icon = Icons.Rounded.Apps,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 8,
        featureId = AppFeature.APP_MANAGER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_APP_MANAGER
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PERMISSION_PILOT,
        route = "permission_pilot?tab=&pkg=",
        titleRes = R.string.drawer_item_permission_pilot,
        subtitleRes = R.string.drawer_sub_permission_pilot,
        icon = Icons.Rounded.AdminPanelSettings,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 9,
        featureId = AppFeature.PERMISSION_PILOT.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PERMISSION_PILOT
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SMART_OPEN_WITH,
        route = "smart_open_with?tab=",
        titleRes = R.string.drawer_item_smart_open_with,
        subtitleRes = R.string.drawer_sub_smart_open_with,
        icon = Icons.AutoMirrored.Rounded.OpenInNew,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 10,
        featureId = AppFeature.SMART_OPEN_WITH.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SMART_OPEN_WITH
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SYSTEM_MAID,
        route = "system_maid?tab=",
        titleRes = R.string.drawer_item_system_maid,
        subtitleRes = R.string.drawer_sub_system_maid,
        icon = Icons.Rounded.CleaningServices,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 11,
        featureId = AppFeature.SYSTEM_MAID.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SYSTEM_MAID
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SMS_CALL_BACKUP,
        route = "sms_call_backup?tab=",
        titleRes = R.string.drawer_item_sms_call_backup,
        subtitleRes = R.string.drawer_sub_sms_call_backup,
        icon = Icons.Rounded.Sms,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 12,
        featureId = AppFeature.SMS_CALL_BACKUP.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SMS_CALL_BACKUP
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_KEEPASS_VAULT,
        route = "keepass_vault?mountId=&path=&name=",
        titleRes = R.string.drawer_item_keepass_vault,
        subtitleRes = R.string.drawer_sub_keepass_vault,
        icon = Icons.Rounded.VpnKey,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 13,
        featureId = AppFeature.KEEPASS_VAULT.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_KEEPASS_VAULT
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_WATCH_FOLDER_RULES,
        route = "watch_folder_rules",
        titleRes = R.string.drawer_item_watch_folder_rules,
        subtitleRes = R.string.drawer_sub_watch_folder_rules,
        icon = Icons.Rounded.SyncAlt,
        parentGroupId = DrawerDestinationRegistry.GROUP_FILE_EXPLORER,
        defaultOrder = 14,
        featureId = AppFeature.WATCH_FOLDER_RULES.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_WATCH_FOLDER_RULES
    ),

    // ---- Media Studio ----
    DrawerItemSpec(
        id = "studio_overview",
        route = "media_studio?uri=&panel=OVERVIEW&leveling=&voiceFocus=&extractAudio=false",
        titleRes = R.string.drawer_item_studio_overview,
        subtitleRes = R.string.drawer_sub_studio_overview,
        icon = Icons.Rounded.MovieFilter,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 0,
        featureId = AppFeature.MEDIA_STUDIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_STUDIO,
        studioPanelArg = "OVERVIEW"
    ),
    DrawerItemSpec(
        id = "tools_hub",
        route = "home",
        titleRes = R.string.drawer_item_tools_hub,
        subtitleRes = R.string.feature_tools_hub_desc,
        icon = Icons.Rounded.Build,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 1,
        featureId = AppFeature.STUDIO_TOOLS_HUB.id
    ),
    DrawerItemSpec(
        id = "split_video",
        route = "trim_convert/SPLIT",
        titleRes = R.string.drawer_item_split_video,
        subtitleRes = R.string.feature_split_desc,
        icon = Icons.AutoMirrored.Rounded.CallSplit,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 2,
        featureId = AppFeature.SPLIT.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_TRIM_CONVERT,
        trimModeArg = "SPLIT"
    ),
    DrawerItemSpec(
        id = "merge_clips",
        route = "merge",
        titleRes = R.string.studio_drawer_multi_clip_merger_title,
        subtitleRes = R.string.studio_drawer_multi_clip_merger_sub,
        icon = Icons.AutoMirrored.Rounded.MergeType,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 3,
        featureId = AppFeature.MERGE.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_RAW_LUT_STUDIO,
        route = "raw_lut_studio",
        titleRes = R.string.studio_drawer_raw_lut_title,
        subtitleRes = R.string.studio_drawer_raw_lut_sub,
        icon = Icons.Rounded.RawOn,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.RAW_LUT_STUDIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_RAW_LUT_STUDIO
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PRO_RAW_CAMERA_STUDIO,
        route = DrawerDestinationRegistry.PATTERN_PRO_RAW_CAMERA,
        titleRes = R.string.drawer_item_pro_raw_camera,
        subtitleRes = R.string.drawer_sub_pro_raw_camera,
        icon = Icons.Rounded.PhotoCamera,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.PRO_RAW_CAMERA.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PRO_RAW_CAMERA
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PHOTO_SCAN_STUDIO,
        route = DrawerDestinationRegistry.PATTERN_PHOTO_SCAN,
        titleRes = R.string.drawer_item_photo_scan,
        subtitleRes = R.string.drawer_sub_photo_scan,
        icon = Icons.Rounded.DocumentScanner,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.PHOTO_SCAN.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PHOTO_SCAN
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PHOTO_EDIT_STACK,
        route = "photo_edit_stack?uri=&look=",
        titleRes = R.string.drawer_item_photo_edit_stack,
        subtitleRes = R.string.drawer_sub_photo_edit_stack,
        icon = Icons.Rounded.PhotoFilter,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.PHOTO_EDIT_STACK.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PHOTO_EDIT_STACK
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PORTRAIT_STUDIO,
        route = "portrait_studio?uri=",
        titleRes = R.string.drawer_item_portrait_studio,
        subtitleRes = R.string.feature_portrait_relight_desc,
        icon = Icons.Rounded.PhotoFilter,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.PORTRAIT_RELIGHT_STUDIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PORTRAIT_STUDIO
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_BEST_TAKE,
        route = "best_take_studio",
        titleRes = R.string.drawer_item_best_take,
        subtitleRes = R.string.feature_best_take_desc,
        icon = Icons.Rounded.BurstMode,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.BEST_TAKE_SWAP.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_BEST_TAKE
    ),
    DrawerItemSpec(
        id = "layer_photo_studio",
        route = "layer_photo_studio",
        titleRes = R.string.drawer_item_layer_photo_studio,
        subtitleRes = R.string.drawer_sub_layer_photo_studio,
        icon = Icons.Rounded.Layers,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 4,
        featureId = AppFeature.LAYER_COLLAGE_STUDIO.id
    ),
    DrawerItemSpec(
        id = "collage_maker",
        route = "collage_maker",
        titleRes = R.string.drawer_item_collage_maker,
        subtitleRes = R.string.drawer_sub_collage_maker,
        icon = Icons.Rounded.AutoAwesomeMosaic,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 5,
        featureId = AppFeature.COLLAGE_MAKER.id
    ),
    DrawerItemSpec(
        id = "batch_image",
        route = "batch_image",
        titleRes = R.string.drawer_item_batch_image,
        subtitleRes = R.string.drawer_sub_batch_image,
        icon = Icons.Rounded.PhotoFilter,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 6,
        featureId = AppFeature.BATCH_IMAGE.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_BATCH_IMAGE
    ),
    DrawerItemSpec(
        id = "image_stitch_split",
        route = "image_stitch_split",
        titleRes = R.string.drawer_item_image_stitch_split,
        subtitleRes = R.string.drawer_sub_image_stitch_split,
        icon = Icons.Rounded.ViewCarousel,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 7,
        featureId = AppFeature.IMAGE_STITCH_SPLIT.id
    ),
    DrawerItemSpec(
        id = "batch_watermark_border",
        route = "batch_watermark_border",
        titleRes = R.string.drawer_item_batch_watermark_border,
        subtitleRes = R.string.drawer_sub_batch_watermark_border,
        icon = Icons.AutoMirrored.Rounded.BrandingWatermark,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 8,
        featureId = AppFeature.BATCH_WATERMARK_BORDER.id
    ),
    DrawerItemSpec(
        id = "svg_animated_frame",
        route = "svg_animated_frame",
        titleRes = R.string.drawer_item_svg_animated_frame,
        subtitleRes = R.string.drawer_sub_svg_animated_frame,
        icon = Icons.Rounded.BurstMode,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 9,
        featureId = AppFeature.SVG_ANIMATED_FRAME_TOOLS.id
    ),
    DrawerItemSpec(
        id = "color_qr_tools",
        route = "color_qr_tools",
        titleRes = R.string.drawer_item_color_qr_tools,
        subtitleRes = R.string.drawer_sub_color_qr_tools,
        icon = Icons.Rounded.QrCode2,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 10,
        featureId = AppFeature.COLOR_QR_TOOLS.id
    ),
    DrawerItemSpec(
        id = "photo_slideshow",
        route = "media_studio?uri=&panel=SLIDESHOW&leveling=&voiceFocus=&extractAudio=false",
        titleRes = R.string.drawer_item_photo_slideshow,
        subtitleRes = R.string.drawer_sub_photo_slideshow,
        icon = Icons.Rounded.Slideshow,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 11,
        featureId = AppFeature.PHOTO_SLIDESHOW.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_STUDIO,
        studioPanelArg = "SLIDESHOW"
    ),
    DrawerItemSpec(
        id = "tracks_audio_sync",
        route = "tracks_audio_sync",
        titleRes = R.string.drawer_item_tracks_audio_sync,
        subtitleRes = R.string.drawer_sub_tracks_audio_sync,
        icon = Icons.Rounded.SyncAlt,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 12,
        featureId = AppFeature.TRACKS_AUDIO_SYNC.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_TRACKS_AUDIO_SYNC
    ),
    DrawerItemSpec(
        id = "media_repair",
        route = "media_repair",
        titleRes = R.string.drawer_item_media_repair,
        subtitleRes = R.string.drawer_sub_media_repair,
        icon = Icons.Rounded.Healing,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 13,
        featureId = AppFeature.MEDIA_REPAIR.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_REPAIR
    ),
    DrawerItemSpec(
        id = "inspector",
        route = "inspector",
        titleRes = R.string.drawer_item_inspector,
        subtitleRes = R.string.feature_inspector_desc,
        icon = Icons.Rounded.Info,
        parentGroupId = DrawerDestinationRegistry.GROUP_MEDIA_STUDIO,
        defaultOrder = 14,
        featureId = AppFeature.INSPECTOR.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_INSPECTOR
    ),

    // ---- Music & Audiobooks ----
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_MUSIC_SURFACE_LIBRARY,
        route = "music_surface?mode=SURFACE_2D",
        titleRes = R.string.drawer_item_music_surface,
        subtitleRes = R.string.drawer_sub_music_surface,
        icon = Icons.Rounded.LibraryMusic,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 0,
        featureId = AppFeature.MUSIC_SURFACE_LIBRARY.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MUSIC_SURFACE
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SMART_AUDIOBOOKS,
        route = "smart_audiobooks",
        titleRes = R.string.drawer_item_smart_audiobooks,
        subtitleRes = R.string.drawer_sub_smart_audiobooks,
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 1,
        featureId = AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER.id
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_SMART_PLAYLISTS,
        route = "smart_playlists?playlistId=",
        titleRes = R.string.drawer_item_smart_playlists,
        subtitleRes = R.string.drawer_sub_smart_playlists,
        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 1,
        featureId = AppFeature.SMART_PLAYLISTS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_SMART_PLAYLISTS
    ),
    DrawerItemSpec(
        id = "universal_media_player",
        route = "media_player",
        titleRes = R.string.drawer_item_universal_player,
        subtitleRes = R.string.drawer_sub_universal_player,
        icon = Icons.Rounded.PlayCircle,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 2,
        featureId = AppFeature.UNIVERSAL_PLAYER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_PLAYER
    ),
    DrawerItemSpec(
        id = "audio_lab",
        route = "media_studio?uri=&panel=AUDIO_FX&leveling=&voiceFocus=&extractAudio=false",
        titleRes = R.string.drawer_item_audio_lab,
        subtitleRes = R.string.drawer_sub_audio_lab,
        icon = Icons.Rounded.GraphicEq,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 3,
        featureId = AppFeature.AUDIO_LAB.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_STUDIO,
        studioPanelArg = "AUDIO_FX"
    ),
    DrawerItemSpec(
        id = "movie_audio_leveler",
        route = "media_studio?uri=&panel=AUDIO_LEVELER&leveling=GENTLE&voiceFocus=&extractAudio=false",
        titleRes = R.string.drawer_item_movie_audio_leveler,
        subtitleRes = R.string.drawer_sub_movie_audio_leveler,
        icon = Icons.Rounded.Equalizer,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 4,
        featureId = AppFeature.MOVIE_AUDIO_LEVELER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_STUDIO,
        studioPanelArg = "AUDIO_LEVELER",
        studioLevelingArg = "GENTLE"
    ),
    DrawerItemSpec(
        id = "metadata_tags",
        route = "media_studio?uri=&panel=TAGS_ART&leveling=&voiceFocus=&extractAudio=false",
        titleRes = R.string.drawer_item_metadata_tags,
        subtitleRes = R.string.drawer_sub_metadata_tags,
        icon = Icons.Rounded.EditNote,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 5,
        featureId = AppFeature.METADATA_TAGS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_MEDIA_STUDIO,
        studioPanelArg = "TAGS_ART"
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_MUSIC_NAVIDROME_LINK,
        route = "navidrome_music?tab=LIBRARY",
        titleRes = R.string.drawer_item_navidrome_music_link,
        subtitleRes = R.string.drawer_sub_navidrome_music_link,
        icon = Icons.Rounded.LibraryMusic,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 6,
        featureId = AppFeature.NAVIDROME_MUSIC.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_NAVIDROME_MUSIC,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.NAVIDROME)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_MUSIC_AUDIOBOOKSHELF_LINK,
        route = "audiobookshelf?tab=IN_PROGRESS",
        titleRes = R.string.drawer_item_audiobookshelf_music_link,
        subtitleRes = R.string.drawer_sub_audiobookshelf_music_link,
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 7,
        featureId = AppFeature.AUDIOBOOKSHELF.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_AUDIOBOOKSHELF,
        requiredAnyConfiguredServices = setOf(RemoteServiceId.AUDIOBOOKSHELF)
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_PODCASTS,
        route = "podcasts?tab=SHOWS",
        titleRes = R.string.drawer_item_podcasts,
        subtitleRes = R.string.drawer_sub_podcasts,
        icon = Icons.Rounded.Podcasts,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 8,
        featureId = AppFeature.PODCASTS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_PODCASTS
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_LISTENING_STATS,
        route = "listening_stats?range=DAYS_30",
        titleRes = R.string.drawer_item_listening_stats,
        subtitleRes = R.string.drawer_sub_listening_stats,
        icon = Icons.Rounded.AutoGraph,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 9,
        featureId = AppFeature.LISTENING_STATS.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_LISTENING_STATS
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_INTERNET_RADIO,
        route = "internet_radio?tab=FAVORITES",
        titleRes = R.string.drawer_item_internet_radio,
        subtitleRes = R.string.drawer_sub_internet_radio,
        icon = Icons.Rounded.Radio,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 10,
        featureId = AppFeature.INTERNET_RADIO.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_INTERNET_RADIO
    ),
    DrawerItemSpec(
        id = DrawerDestinationRegistry.ITEM_VOLUME_BOOSTER,
        route = "volume_booster",
        titleRes = R.string.drawer_item_volume_booster,
        subtitleRes = R.string.drawer_sub_volume_booster,
        icon = Icons.AutoMirrored.Rounded.VolumeUp,
        parentGroupId = DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS,
        defaultOrder = 11,
        featureId = AppFeature.VOLUME_BOOSTER.id,
        navGraphRoutePattern = DrawerDestinationRegistry.PATTERN_VOLUME_BOOSTER
    )
)
