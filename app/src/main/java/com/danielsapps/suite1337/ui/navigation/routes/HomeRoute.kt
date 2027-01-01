package com.danielsapps.suite1337.ui.navigation.routes

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BrandingWatermark
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BurstMode
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CropRotate
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FaceRetouchingNatural
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GifBox
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.VideoStable
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.home.HomeScreen
import com.danielsapps.suite1337.ui.home.ToolCardSpec
import com.danielsapps.suite1337.ui.home.defaultCoreTools
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.trimconvert.EditorToolMode

/**
 * Tools Hub ([AppRoutes.HOME]) destination split out of [galleryAndHomeRoutes].
 * Route pattern, tool visibility filtering, and navigation actions are unchanged.
 */
internal fun NavGraphBuilder.homeRoute(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    availableAiCapabilities: Set<LocalAiCapability>,
    installedAiModels: List<LocalAiModelState>,
    activeQueueCount: Int,
    openRepair: (Uri?) -> Unit,
    openRecycleBinGuarded: () -> Unit
) {
    // Tab 2: Tools Hub (Filtered by Global Feature Visibility in Settings)
    composable(AppRoutes.HOME) {
        LaunchedEffect(Unit) {
            container.localAiModelRepository.refreshInstalledModels()
        }
        val studioHeroTool = if (settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)) {
            listOf(
                ToolCardSpec(
                    id = "unified_media_studio",
                    title = stringResource(R.string.home_tool_media_studio_title),
                    subtitle = stringResource(R.string.drawer_sub_studio_overview),
                    icon = Icons.Default.MovieFilter,
                    badgeLabel = stringResource(R.string.home_badge_unified),
                    onClick = { navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.OVERVIEW)) }
                )
            )
        } else {
            emptyList()
        }

        val coreTools = studioHeroTool + defaultCoreTools(
            onOpenTrim = { navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.TIMELINE)) },
            onOpenSplit = {
                navController.navigate(
                    AppRoutes.trimConvertRoute(
                        EditorToolMode.SPLIT
                    )
                )
            },
            onOpenMerge = { navController.navigate(AppRoutes.MERGE) },
            onOpenConvert = { navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO)) },
            onOpenExtractAudio = {
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        panel = StudioPanel.AUDIO_FX,
                        extractAudio = true
                    )
                )
            },
            onOpenInspector = { navController.navigate(AppRoutes.inspectorRoute()) }
        ).filter { spec ->
            val feature = when (spec.id) {
                "trim" -> AppFeature.TRIM
                "split" -> AppFeature.SPLIT
                "merge" -> AppFeature.MERGE
                "convert" -> AppFeature.CONVERT_COMPRESS
                "extract_audio" -> AppFeature.EXTRACT_AUDIO
                "inspector" -> AppFeature.INSPECTOR
                else -> null
            }
            feature == null || settings.isFeatureVisible(feature)
        }

        val galleryPowerTools = buildList {
            if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                add(
                    ToolCardSpec(
                        id = "file_explorer",
                        title = stringResource(R.string.home_tool_file_explorer_title),
                        subtitle = stringResource(R.string.drawer_sub_file_explorer),
                        icon = Icons.Default.Folder,
                        badgeLabel = stringResource(R.string.home_badge_workspace),
                        onClick = { navController.navigate(AppRoutes.explorerRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) {
                add(
                    ToolCardSpec(
                        id = "host_device_files",
                        title = stringResource(R.string.home_tool_host_files_title),
                        subtitle = stringResource(R.string.drawer_sub_host_device_files),
                        icon = Icons.Default.WifiTethering,
                        badgeLabel = stringResource(R.string.home_badge_lan_server),
                        onClick = { navController.navigate(AppRoutes.DEVICE_HOST_SERVER) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) {
                add(
                    ToolCardSpec(
                        id = "folder_sync",
                        title = stringResource(R.string.drawer_item_folder_sync),
                        subtitle = stringResource(R.string.drawer_sub_folder_sync),
                        icon = Icons.Default.SyncAlt,
                        badgeLabel = stringResource(R.string.home_badge_7_mode),
                        onClick = { navController.navigate(AppRoutes.FOLDER_SYNC) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                add(
                    ToolCardSpec(
                        id = "text_code_editor",
                        title = stringResource(R.string.drawer_item_text_code_editor),
                        subtitle = stringResource(R.string.drawer_sub_text_code_editor),
                        icon = Icons.Default.Code,
                        badgeLabel = stringResource(R.string.home_badge_viewer),
                        onClick = { navController.navigate(AppRoutes.textCodeEditorRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                add(
                    ToolCardSpec(
                        id = "hex_viewer",
                        title = stringResource(R.string.drawer_item_hex_viewer),
                        subtitle = stringResource(R.string.drawer_sub_hex_viewer),
                        icon = Icons.Default.Memory,
                        badgeLabel = stringResource(R.string.home_badge_inspector),
                        onClick = { navController.navigate(AppRoutes.hexViewerRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)) {
                add(
                    ToolCardSpec(
                        id = "sqlite_apk_inspector",
                        title = stringResource(R.string.drawer_item_sqlite_apk_inspector),
                        subtitle = stringResource(R.string.drawer_sub_sqlite_apk_inspector),
                        icon = Icons.Default.TableChart,
                        badgeLabel = stringResource(R.string.home_badge_database),
                        onClick = { navController.navigate(AppRoutes.sqliteViewerRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.HEALTH_SCANNER)) {
                add(
                    ToolCardSpec(
                        id = "health_scanner",
                        title = stringResource(R.string.drawer_item_health_scanner),
                        subtitle = stringResource(R.string.drawer_sub_health_scanner),
                        icon = Icons.Default.FindInPage,
                        badgeLabel = stringResource(R.string.home_badge_cleanup),
                        onClick = { navController.navigate(AppRoutes.HEALTH_SCANNER) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.BATCH_RENAME)) {
                add(
                    ToolCardSpec(
                        id = "batch_rename",
                        title = stringResource(R.string.drawer_item_batch_rename),
                        subtitle = stringResource(R.string.drawer_sub_batch_rename),
                        icon = Icons.Default.DriveFileRenameOutline,
                        badgeLabel = stringResource(R.string.home_badge_batch),
                        onClick = { navController.navigate(AppRoutes.BATCH_RENAME) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.RECYCLE_BIN)) {
                add(
                    ToolCardSpec(
                        id = "recycle_bin",
                        title = stringResource(R.string.drawer_item_recycle_bin),
                        subtitle = if (settings.recycleBinEnabled) {
                            pluralStringResource(
                                R.plurals.home_recycle_bin_on_subtitle,
                                settings.recycleBinRetentionDays,
                                settings.recycleBinRetentionDays
                            )
                        } else {
                            stringResource(R.string.drawer_sub_recycle_bin_off)
                        },
                        icon = Icons.Default.DeleteOutline,
                        badgeLabel = stringResource(
                            if (settings.recycleBinEnabled) R.string.common_on else R.string.common_off
                        ),
                        onClick = openRecycleBinGuarded
                    )
                )
            }
        }

        val everydayTools = buildList {
            if (settings.isFeatureVisible(AppFeature.MOVIE_AUDIO_LEVELER)) {
                add(
                    ToolCardSpec(
                        id = "movie_audio_leveler",
                        title = stringResource(R.string.home_tool_movie_leveler_title),
                        subtitle = stringResource(R.string.drawer_sub_movie_audio_leveler),
                        icon = Icons.Default.Equalizer,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(
                                AppRoutes.mediaStudioRoute(
                                    panel = StudioPanel.AUDIO_LEVELER,
                                    leveling = AudioLevelingMode.GENTLE
                                )
                            )
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                add(
                    ToolCardSpec(
                        id = "universal_player",
                        title = stringResource(R.string.home_tool_universal_player_title),
                        subtitle = stringResource(R.string.drawer_sub_universal_player),
                        icon = Icons.Default.PlayCircle,
                        badgeLabel = stringResource(R.string.home_badge_hybrid),
                        onClick = { navController.navigate(AppRoutes.mediaPlayerRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.CROP_ROTATE_ASPECT)) {
                add(
                    ToolCardSpec(
                        id = "crop_rotate_aspect",
                        title = stringResource(R.string.home_tool_crop_blur_title),
                        subtitle = stringResource(R.string.home_tool_crop_blur_sub),
                        icon = Icons.Default.CropRotate,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.CROP_BLUR))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.SPEED_AUDIO_REPLACE)) {
                add(
                    ToolCardSpec(
                        id = "speed_audio_replace",
                        title = stringResource(R.string.home_tool_speed_mix_title),
                        subtitle = stringResource(R.string.home_tool_speed_mix_sub),
                        icon = Icons.Default.Speed,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.FRAME_GRAB)) {
                add(
                    ToolCardSpec(
                        id = "frame_grab",
                        title = stringResource(R.string.home_tool_frame_grab_title),
                        subtitle = stringResource(R.string.home_tool_frame_grab_sub),
                        icon = Icons.Default.CameraAlt,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.GIF_FRAME))
                        }
                    )
                )
            }
            add(
                ToolCardSpec(
                    id = "transfers_queue",
                    title = stringResource(R.string.drawer_item_transfers_activity_quotas),
                    subtitle = stringResource(R.string.drawer_sub_transfers_activity_quotas),
                    icon = Icons.Default.Queue,
                    badgeLabel = if (activeQueueCount > 0) {
                        pluralStringResource(R.plurals.nav_queue_active_count, activeQueueCount, activeQueueCount)
                    } else null,
                    onClick = {
                        navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                            launchSingleTop = true
                        }
                    }
                )
            )
        }

        val imageTools = buildList {
            if (settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                add(
                    ToolCardSpec(
                        id = "raw_lut_studio",
                        title = stringResource(R.string.studio_drawer_raw_lut_title),
                        subtitle = stringResource(R.string.studio_drawer_raw_lut_sub),
                        icon = Icons.Default.RawOn,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = { navController.navigate(AppRoutes.rawLutStudioRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                add(
                    ToolCardSpec(
                        id = "layer_photo_studio",
                        title = stringResource(R.string.drawer_item_layer_photo_studio),
                        subtitle = stringResource(R.string.drawer_sub_layer_photo_studio),
                        icon = Icons.Default.Layers,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = { navController.navigate(AppRoutes.LAYER_PHOTO_STUDIO) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.COLLAGE_MAKER)) {
                add(
                    ToolCardSpec(
                        id = "collage_maker",
                        title = stringResource(R.string.drawer_item_collage_maker),
                        subtitle = stringResource(R.string.drawer_sub_collage_maker),
                        icon = Icons.Default.AutoAwesomeMosaic,
                        badgeLabel = stringResource(R.string.home_badge_grid_count),
                        onClick = { navController.navigate(AppRoutes.COLLAGE_MAKER) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                add(
                    ToolCardSpec(
                        id = "batch_image",
                        title = stringResource(R.string.drawer_item_batch_image),
                        subtitle = stringResource(R.string.drawer_sub_batch_image),
                        icon = Icons.Default.PhotoLibrary,
                        badgeLabel = stringResource(R.string.home_badge_batch),
                        onClick = { navController.navigate(AppRoutes.batchImageRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.IMAGE_STITCH_SPLIT)) {
                add(
                    ToolCardSpec(
                        id = "image_stitch_split",
                        title = stringResource(R.string.drawer_item_image_stitch_split),
                        subtitle = stringResource(R.string.drawer_sub_image_stitch_split),
                        icon = Icons.Default.ViewCarousel,
                        badgeLabel = stringResource(R.string.home_badge_grid),
                        onClick = { navController.navigate(AppRoutes.IMAGE_STITCH_SPLIT) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.BATCH_WATERMARK_BORDER)) {
                add(
                    ToolCardSpec(
                        id = "batch_watermark_border",
                        title = stringResource(R.string.drawer_item_batch_watermark_border),
                        subtitle = stringResource(R.string.drawer_sub_batch_watermark_border),
                        icon = Icons.AutoMirrored.Filled.BrandingWatermark,
                        badgeLabel = stringResource(R.string.home_badge_batch),
                        onClick = { navController.navigate(AppRoutes.BATCH_WATERMARK_BORDER) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.SVG_ANIMATED_FRAME_TOOLS)) {
                add(
                    ToolCardSpec(
                        id = "svg_animated_frame",
                        title = stringResource(R.string.drawer_item_svg_animated_frame),
                        subtitle = stringResource(R.string.drawer_sub_svg_animated_frame),
                        icon = Icons.Default.BurstMode,
                        badgeLabel = stringResource(R.string.home_badge_frames),
                        onClick = { navController.navigate(AppRoutes.SVG_ANIMATED_FRAME) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.COLOR_QR_TOOLS)) {
                add(
                    ToolCardSpec(
                        id = "color_qr_tools",
                        title = stringResource(R.string.drawer_item_color_qr_tools),
                        subtitle = stringResource(R.string.drawer_sub_color_qr_tools),
                        icon = Icons.Default.QrCode2,
                        badgeLabel = stringResource(R.string.home_badge_offline),
                        onClick = { navController.navigate(AppRoutes.COLOR_QR_TOOLS) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW)) {
                add(
                    ToolCardSpec(
                        id = "photo_slideshow",
                        title = stringResource(R.string.drawer_item_photo_slideshow),
                        subtitle = stringResource(R.string.drawer_sub_photo_slideshow),
                        icon = Icons.Default.Slideshow,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.SLIDESHOW))
                        }
                    )
                )
            }
        }

        val powerTools = buildList {
            if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                add(
                    ToolCardSpec(
                        id = "pdf_document_scanner",
                        title = stringResource(R.string.home_tool_pdf_scanner_title),
                        subtitle = stringResource(R.string.home_tool_pdf_scanner_sub),
                        icon = Icons.Default.PictureAsPdf,
                        badgeLabel = stringResource(R.string.drawer_group_file_explorer),
                        onClick = { navController.navigate(AppRoutes.pdfViewerRoute()) }
                    )
                )
            }
            if (RemoteServiceId.PAPERLESS_NGX in activeConfiguredRemoteServices) {
                add(
                    ToolCardSpec(
                        id = "paperless_ngx",
                        title = stringResource(R.string.home_tool_paperless_title),
                        subtitle = stringResource(R.string.home_tool_paperless_sub),
                        icon = Icons.Default.DocumentScanner,
                        badgeLabel = stringResource(R.string.home_badge_local_remote_ai),
                        onClick = { navController.navigate(AppRoutes.PAPERLESS_BROWSER) }
                    )
                )
            }
            if (RemoteServiceId.OPDS in activeConfiguredRemoteServices) {
                add(
                    ToolCardSpec(
                        id = "opds_books_comics",
                        title = stringResource(R.string.home_tool_opds_title),
                        subtitle = stringResource(R.string.home_tool_opds_sub),
                        icon = Icons.AutoMirrored.Filled.MenuBook,
                        badgeLabel = stringResource(R.string.home_badge_local_remote_ai),
                        onClick = { navController.navigate(AppRoutes.OPDS_BROWSER) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) {
                add(
                    ToolCardSpec(
                        id = "media_repair",
                        title = stringResource(R.string.drawer_item_media_repair),
                        subtitle = stringResource(R.string.drawer_sub_media_repair),
                        icon = Icons.Default.Healing,
                        badgeLabel = stringResource(R.string.home_badge_repair),
                        onClick = { openRepair(null) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.TRACKS_AUDIO_SYNC)) {
                add(
                    ToolCardSpec(
                        id = "tracks_audio_sync",
                        title = stringResource(R.string.drawer_item_tracks_audio_sync),
                        subtitle = stringResource(R.string.drawer_sub_tracks_audio_sync),
                        icon = Icons.Default.SyncAlt,
                        badgeLabel = stringResource(R.string.home_badge_lossless),
                        onClick = { navController.navigate(AppRoutes.tracksAudioSyncRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.STABILIZE_VIDEO)) {
                add(
                    ToolCardSpec(
                        id = "stabilize_video",
                        title = stringResource(R.string.home_tool_stabilize_title),
                        subtitle = stringResource(R.string.home_tool_stabilize_sub),
                        icon = Icons.Default.VideoStable,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.GIF_WEBP)) {
                add(
                    ToolCardSpec(
                        id = "gif_webp",
                        title = stringResource(R.string.home_tool_gif_webp_title),
                        subtitle = stringResource(R.string.home_tool_gif_webp_sub),
                        icon = Icons.Default.GifBox,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.GIF_FRAME))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.AUDIO_LAB)) {
                add(
                    ToolCardSpec(
                        id = "audio_lab",
                        title = stringResource(R.string.home_tool_audio_lab_title),
                        subtitle = stringResource(R.string.drawer_sub_audio_lab),
                        icon = Icons.Default.GraphicEq,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.AUDIO_FX))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.REVERSE_VIDEO)) {
                add(
                    ToolCardSpec(
                        id = "reverse_video",
                        title = stringResource(R.string.home_tool_reverse_title),
                        subtitle = stringResource(R.string.home_tool_reverse_sub),
                        icon = Icons.Default.History,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.SUBTITLES)) {
                add(
                    ToolCardSpec(
                        id = "subtitles",
                        title = stringResource(R.string.home_tool_subtitles_title),
                        subtitle = stringResource(R.string.home_tool_subtitles_sub),
                        icon = Icons.Default.Subtitles,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.SUBTITLES))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LEGACY_CONTAINERS)) {
                add(
                    ToolCardSpec(
                        id = "legacy_containers",
                        title = stringResource(R.string.home_tool_legacy_title),
                        subtitle = stringResource(R.string.home_tool_legacy_sub),
                        icon = Icons.Default.VideoFile,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO))
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.METADATA_TAGS)) {
                add(
                    ToolCardSpec(
                        id = "metadata_tags",
                        title = stringResource(R.string.home_tool_tags_title),
                        subtitle = stringResource(R.string.drawer_sub_metadata_tags),
                        icon = Icons.Default.EditNote,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.mediaStudioRoute(panel = StudioPanel.TAGS_ART))
                        }
                    )
                )
            }
        }

        val remoteServerConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val ioPaintConfigured = remoteServerConfigs[RemoteServiceId.IOPAINT]
            ?.isActivelyConfigured(settings) == true
        val snapOtterConfigured = remoteServerConfigs[RemoteServiceId.SNAPOTTER]
            ?.isActivelyConfigured(settings) == true
        val localAiTools = buildList {
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                add(
                    ToolCardSpec(
                        id = "onnx_model_manager",
                        title = stringResource(R.string.drawer_item_onnx_model_manager),
                        subtitle = stringResource(R.string.drawer_sub_onnx_model_manager, installedAiModels.size),
                        icon = Icons.Default.Memory,
                        badgeLabel = stringResource(
                            R.string.home_badge_ready_ratio,
                            availableAiCapabilities.size,
                            LocalAiCapability.entries.size
                        ),
                        onClick = { navController.navigate(AppRoutes.onnxModelManagerRoute()) }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER)) {
                val unlocked = LocalAiCapability.BACKGROUND_REMOVAL in availableAiCapabilities
                val compatNames = LocalAiModelRegistry.compatibleModelsFor(
                    LocalAiCapability.BACKGROUND_REMOVAL
                ).joinToString(", ") { it.name }
                add(
                    ToolCardSpec(
                        id = "local_ai_bg_remover",
                        title = stringResource(R.string.drawer_item_ai_bg_remover),
                        subtitle = if (unlocked) {
                            stringResource(R.string.drawer_sub_ai_bg_remover)
                        } else {
                            stringResource(R.string.home_tool_model_required_sub, compatNames)
                        },
                        icon = Icons.Default.PersonRemove,
                        badgeLabel = stringResource(
                            if (unlocked) R.string.brand_onnx else R.string.home_tool_model_required_badge
                        ),
                        isLockedModelRequired = !unlocked,
                        onClick = {
                            if (unlocked) {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.BACKGROUND_REMOVER)
                                )
                            } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                                navController.navigate(
                                    AppRoutes.onnxModelManagerRoute(LocalAiCapability.BACKGROUND_REMOVAL)
                                )
                            } else {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.BACKGROUND_REMOVER)
                                )
                            }
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)) {
                val unlocked = LocalAiCapability.OBJECT_ERASE_INPAINT in availableAiCapabilities
                val compatNames = LocalAiModelRegistry.compatibleModelsFor(
                    LocalAiCapability.OBJECT_ERASE_INPAINT
                ).joinToString(", ") { it.name }
                add(
                    ToolCardSpec(
                        id = "local_ai_magic_eraser",
                        title = stringResource(R.string.drawer_item_ai_magic_eraser),
                        subtitle = if (unlocked) {
                            stringResource(R.string.drawer_sub_ai_magic_eraser)
                        } else {
                            stringResource(R.string.home_tool_model_required_sub, compatNames)
                        },
                        icon = Icons.Default.AutoFixHigh,
                        badgeLabel = stringResource(
                            if (unlocked) R.string.brand_onnx else R.string.home_tool_model_required_badge
                        ),
                        isLockedModelRequired = !unlocked,
                        onClick = {
                            if (unlocked) {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.MAGIC_ERASER)
                                )
                            } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                                navController.navigate(
                                    AppRoutes.onnxModelManagerRoute(LocalAiCapability.OBJECT_ERASE_INPAINT)
                                )
                            } else {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.MAGIC_ERASER)
                                )
                            }
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_UPSCALER_FACE)) {
                val hasUpscale = LocalAiCapability.SUPER_RES_UPSCALE in availableAiCapabilities
                val hasFace = LocalAiCapability.FACE_RESTORATION in availableAiCapabilities
                val unlocked = hasUpscale || hasFace
                add(
                    ToolCardSpec(
                        id = "local_ai_upscaler_face",
                        title = stringResource(R.string.drawer_item_ai_upscaler_face),
                        subtitle = if (unlocked) {
                            stringResource(R.string.drawer_sub_ai_upscaler_face)
                        } else {
                            stringResource(R.string.home_tool_model_required_sub, "SPAN-4x, Real-ESRGAN-x4plus, GFPGAN v1.4")
                        },
                        icon = Icons.Default.FaceRetouchingNatural,
                        badgeLabel = stringResource(
                            if (unlocked) R.string.home_badge_upscale_range else R.string.home_tool_model_required_badge
                        ),
                        isLockedModelRequired = !unlocked,
                        onClick = {
                            if (unlocked) {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.UPSCALER_AND_FACE)
                                )
                            } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                                navController.navigate(
                                    AppRoutes.onnxModelManagerRoute(LocalAiCapability.SUPER_RES_UPSCALE)
                                )
                            } else {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.UPSCALER_AND_FACE)
                                )
                            }
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR)) {
                val unlocked = LocalAiCapability.LOCAL_OCR in availableAiCapabilities
                add(
                    ToolCardSpec(
                        id = "local_ai_ocr",
                        title = stringResource(R.string.drawer_item_ai_offline_ocr),
                        subtitle = if (unlocked) {
                            stringResource(R.string.drawer_sub_ai_offline_ocr)
                        } else {
                            stringResource(R.string.home_tool_model_required_sub, "PaddleOCR Mobile")
                        },
                        icon = Icons.Default.DocumentScanner,
                        badgeLabel = stringResource(
                            if (unlocked) R.string.home_badge_ocr else R.string.home_tool_model_required_badge
                        ),
                        isLockedModelRequired = !unlocked,
                        onClick = {
                            if (unlocked) {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.OFFLINE_OCR)
                                )
                            } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                                navController.navigate(
                                    AppRoutes.onnxModelManagerRoute(LocalAiCapability.LOCAL_OCR)
                                )
                            } else {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.OFFLINE_OCR)
                                )
                            }
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)) {
                val unlocked = LocalAiCapability.AUTO_IMAGE_TAGGER in availableAiCapabilities
                add(
                    ToolCardSpec(
                        id = "local_ai_auto_tagger",
                        title = stringResource(R.string.home_tool_auto_tagger_title),
                        subtitle = if (unlocked) {
                            stringResource(R.string.drawer_sub_ai_auto_tagger)
                        } else {
                            stringResource(R.string.home_tool_model_required_sub, "MobileCLIP2-S0, WD-ViT-Tagger-v3")
                        },
                        icon = Icons.Default.Sell,
                        badgeLabel = stringResource(
                            if (unlocked) R.string.home_badge_auto_tag else R.string.home_tool_model_required_badge
                        ),
                        isLockedModelRequired = !unlocked,
                        onClick = {
                            if (unlocked) {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.AUTO_TAGGER)
                                )
                            } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                                navController.navigate(
                                    AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER)
                                )
                            } else {
                                navController.navigate(
                                    AppRoutes.localAiStudioRoute(LocalAiStudioTool.AUTO_TAGGER)
                                )
                            }
                        }
                    )
                )
            }
            if (ioPaintConfigured && settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO)) {
                add(
                    ToolCardSpec(
                        id = "iopaint_studio",
                        title = stringResource(R.string.home_tool_iopaint_title),
                        subtitle = stringResource(R.string.drawer_sub_iopaint_studio),
                        icon = Icons.Default.AutoAwesome,
                        badgeLabel = stringResource(R.string.home_badge_local_remote_gpu),
                        onClick = {
                            navController.navigate(AppRoutes.iopaintStudioRoute())
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                add(
                    ToolCardSpec(
                        id = "ai_image_enhancer",
                        title = stringResource(R.string.drawer_item_ai_enhancer),
                        subtitle = stringResource(R.string.drawer_sub_ai_enhancer),
                        icon = Icons.Default.AutoFixHigh,
                        badgeLabel = stringResource(R.string.home_badge_studio),
                        onClick = {
                            navController.navigate(AppRoutes.aiEnhancerStudioRoute())
                        }
                    )
                )
            }
            if (snapOtterConfigured && settings.isFeatureVisible(AppFeature.IOPAINT_SNAPOTTER)) {
                add(
                    ToolCardSpec(
                        id = "snapotter_studio",
                        title = stringResource(R.string.drawer_item_snapotter_studio),
                        subtitle = stringResource(R.string.drawer_sub_snapotter_studio),
                        icon = Icons.Default.AutoAwesome,
                        badgeLabel = stringResource(R.string.home_badge_local_remote_ai),
                        onClick = {
                            navController.navigate(AppRoutes.snapOtterStudioRoute())
                        }
                    )
                )
            }
            if (settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)) {
                add(
                    ToolCardSpec(
                        id = "workflow_builder",
                        title = stringResource(R.string.drawer_item_workflow_builder),
                        subtitle = stringResource(R.string.drawer_sub_workflow_builder),
                        icon = Icons.Default.AutoFixHigh,
                        badgeLabel = stringResource(R.string.home_badge_pipeline),
                        onClick = {
                            navController.navigate(AppRoutes.workflowBuilderRoute())
                        }
                    )
                )
            }
        }

        HomeScreen(
            primaryTools = coreTools,
            extraSections = listOf(
                stringResource(R.string.home_section_local_remote_ai) to localAiTools,
                stringResource(R.string.home_section_gallery_cleanup) to galleryPowerTools,
                stringResource(R.string.home_section_player_utilities) to everydayTools,
                stringResource(R.string.home_section_photo_tools) to imageTools,
                stringResource(R.string.home_section_power_tools) to powerTools
            ),
            activeQueueCount = activeQueueCount,
            onOpenBatchQueue = {
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                    launchSingleTop = true
                }
            },
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenLicenses = { navController.navigate(AppRoutes.OPEN_SOURCE_LICENSES) }
        )
    }
}
