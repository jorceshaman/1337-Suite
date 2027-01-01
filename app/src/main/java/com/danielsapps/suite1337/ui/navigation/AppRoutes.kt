package com.danielsapps.suite1337.ui.navigation

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import androidx.compose.material.icons.filled.Folder
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.music.surface.MusicSurfaceMode
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.trimconvert.EditorToolMode

object AppRoutes {
    // Top-Level Explorer & Power Viewers
    const val GALLERY = "gallery"
    const val EXPLORER = "explorer?mountId={mountId}&path={path}"
    const val CRYPTOMATOR_VAULTS = "cryptomator_vaults?mountId={mountId}&path={path}"
    const val STORAGE_TREEMAP = "storage_treemap?mountId={mountId}&path={path}"
    const val APP_MANAGER = "app_manager?tab={tab}&pkg={pkg}"
    const val PERMISSION_PILOT = "permission_pilot?tab={tab}&pkg={pkg}"
    const val SMART_OPEN_WITH = "smart_open_with?tab={tab}"
    const val SYSTEM_MAID = "system_maid?tab={tab}"
    const val SMS_CALL_BACKUP = "sms_call_backup?tab={tab}"
    const val KEEPASS_VAULT = "keepass_vault?mountId={mountId}&path={path}&name={name}"
    const val WATCH_FOLDER_RULES = "watch_folder_rules"
    const val FOLDER_VISUAL_DIFF = "folder_visual_diff?leftMount={leftMount}&leftPath={leftPath}&rightMount={rightMount}&rightPath={rightPath}"
    const val SSH_TERMINAL = "ssh_terminal?profileId={profileId}&mode={mode}"
    const val TELEPHONY_BACKUP_VIEWER = "telephony_backup_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val STORAGE_SWIPER = "storage_swiper?mountId={mountId}&path={path}&preset={preset}"
    const val QUICK_CROP = "quick_crop?uri={uri}&name={name}"
    const val EXPLORER_BATCH_RENAME = "explorer_batch_rename?mountId={mountId}&path={path}&selected={selected}"
    const val TEXT_CODE_EDITOR = "text_code_editor?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val TEXT_CODE_COMPARE = "text_code_compare?mountId={mountId}&path={path}&compareMountId={compareMountId}&comparePath={comparePath}"
    const val HEX_VIEWER = "hex_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val SQLITE_VIEWER = "sqlite_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val PDF_VIEWER = "pdf_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}&mode={mode}"
    const val DOCUMENT_SCANNER = "document_scanner"
    const val COMIC_READER = "comic_reader?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val EPUB_READER = "epub_reader?mountId={mountId}&path={path}&uri={uri}&name={name}"
    const val PAPERLESS_BROWSER = "paperless_browser"
    const val OPDS_BROWSER = "opds_browser"
    const val BOOKS_DOCS_SHELF = "books_docs_shelf"
    const val DEVICE_HOST_SERVER = "device_host_server"
    const val IMMICH_BROWSER = "immich_browser"
    const val CLOUD_ACCOUNTS = "cloud_accounts"
    const val FOLDER_SYNC = "folder_sync"
    const val HOME = "home"
    const val BATCH_QUEUE = "batch_queue"
    const val EDIT_HISTORY = "edit_history"
    const val TRANSFERS_QUEUE = "transfers_queue"
    const val TRANSFERS_QUEUE_PATTERN = "transfers_queue?tab={tab}"

    // Gallery Folder, Full-Screen Viewer & Gallery Power Tools
    const val FOLDER_DETAIL = "folder_detail/{bucketId}/{folderName}"
    const val MEDIA_VIEWER = "media_viewer/{bucketId}/{itemId}"
    const val MEDIA_VIEWER_STANDALONE = "media_viewer_standalone?uri={uri}&mime={mime}"
    const val SEARCH = "search?query={query}&bucketId={bucketId}"
    const val PLACES = "places"
    const val QUICK_COMPARE = "quick_compare"
    const val RECYCLE_BIN = "recycle_bin"
    const val HEALTH_SCANNER = "health_scanner"
    const val BATCH_RENAME = "batch_rename"

    // First-Run Onboarding Wizard (re-runnable from Settings)
    const val SETUP_WIZARD = "setup_wizard"

    // Settings
    const val SETTINGS = "settings"
    const val SETTINGS_PATTERN = "settings?category={category}"

    fun settingsRoute(categoryName: String? = null): String {
        val clean = categoryName?.trim().orEmpty()
        return if (clean.isEmpty()) SETTINGS else "settings?category=${Uri.encode(clean)}"
    }

    // Standalone & Integrated Editor Routes
    const val MUSIC_SURFACE = "music_surface?mode={mode}"
    const val SMART_AUDIOBOOKS = "smart_audiobooks"
    const val SMART_PLAYLISTS = "smart_playlists?playlistId={playlistId}"
    const val NAVIDROME_MUSIC = "navidrome_music?tab={tab}"
    const val JELLYFIN_VIDEO_TV = "jellyfin_video_tv?tab={tab}"
    const val AUDIOBOOKSHELF = "audiobookshelf?tab={tab}"
    const val PODCASTS = "podcasts?tab={tab}"
    const val LISTENING_STATS = "listening_stats?range={range}"
    const val INTERNET_RADIO = "internet_radio?tab={tab}"
    const val VOLUME_BOOSTER = "volume_booster"
    const val INSPECTOR = "inspector?uri={uri}"
    const val MEDIA_PLAYER = "media_player?uri={uri}"
    const val MEDIA_REPAIR = "media_repair?uri={uri}"
    const val TRACKS_AUDIO_SYNC = "tracks_audio_sync?uri={uri}"
    const val TRIM_CONVERT = "trim_convert/{mode}"
    const val MERGE = "merge"
    const val BATCH_IMAGE = "batch_image?tab={tab}"
    const val IMAGE_STITCH_SPLIT = "image_stitch_split"
    const val BATCH_WATERMARK_BORDER = "batch_watermark_border"
    const val SVG_ANIMATED_FRAME = "svg_animated_frame"
    const val COLOR_QR_TOOLS = "color_qr_tools"
    const val LAYER_PHOTO_STUDIO = "layer_photo_studio"
    const val RAW_LUT_STUDIO = "raw_lut_studio?uri={uri}"
    const val PRO_RAW_CAMERA = "pro_raw_camera"
    const val PHOTO_SCAN = "photo_scan"
    const val PHOTO_EDIT_STACK = "photo_edit_stack?uri={uri}&look={look}"
    const val PORTRAIT_STUDIO = "portrait_studio?uri={uri}"
    const val BEST_TAKE_STUDIO = "best_take_studio"
    const val COLLAGE_MAKER = "collage_maker"
    const val MEDIA_STUDIO =
        "media_studio?uri={uri}&panel={panel}&leveling={leveling}&voiceFocus={voiceFocus}&extractAudio={extractAudio}"
    const val OPEN_SOURCE_LICENSES = "open_source_licenses"
    const val ONNX_MODEL_MANAGER = "onnx_model_manager?capability={capability}&importUri={importUri}"
    const val LOCAL_AI_STUDIO = "local_ai_studio?tool={tool}&uri={uri}"
    const val IOPAINT_STUDIO = "iopaint_studio?uri={uri}"
    const val VISION_AI_STUDIO = "vision_ai_studio?uri={uri}&bucketId={bucketId}&prompt={prompt}"
    const val AI_ENHANCER_STUDIO = "ai_enhancer_studio?uri={uri}"
    const val SNAPOTTER_STUDIO = "snapotter_studio?uri={uri}"
    const val WORKFLOW_BUILDER = "workflow_builder?uri={uri}"
    const val AI_SUBTITLES_STEMS = "ai_subtitles_stems?uri={uri}&tab={tab}"
    const val LOCALSEND_LAN_DROP = "localsend_lan_drop"

    fun onnxModelManagerRoute(
        capability: LocalAiCapability? = null,
        importUri: Uri? = null
    ): String {
        val cap = capability?.let { Uri.encode(it.id) }.orEmpty()
        val imp = importUri?.let { NavArgCodec.encode(it.toString()) }.orEmpty()
        return "onnx_model_manager?capability=$cap&importUri=$imp"
    }

    fun localAiStudioRoute(
        tool: LocalAiStudioTool = LocalAiStudioTool.BACKGROUND_REMOVER,
        uri: Uri? = null
    ): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "local_ai_studio?tool=${Uri.encode(tool.id)}&uri=$encodedUri"
    }

    fun iopaintStudioRoute(uri: Uri? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "iopaint_studio?uri=$encodedUri"
    }

    fun aiEnhancerStudioRoute(uri: Uri? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "ai_enhancer_studio?uri=$encodedUri"
    }

    fun snapOtterStudioRoute(uri: Uri? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "snapotter_studio?uri=$encodedUri"
    }

    fun workflowBuilderRoute(uri: Uri? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "workflow_builder?uri=$encodedUri"
    }

    fun aiSubtitlesStemsRoute(uri: Uri? = null, tab: String = "SUBTITLES"): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "ai_subtitles_stems?uri=$encodedUri&tab=${Uri.encode(tab)}"
    }

    fun rawLutStudioRoute(uri: Uri? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        return "raw_lut_studio?uri=$encodedUri"
    }

    fun photoEditStackRoute(uri: Uri? = null, lookPayload: String? = null): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        val encodedLook = lookPayload?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode) ?: ""
        return "photo_edit_stack?uri=$encodedUri&look=$encodedLook"
    }

    fun visionAiStudioRoute(
        uri: Uri? = null,
        bucketId: String? = null,
        prompt: String? = null
    ): String {
        val u = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        val b = bucketId?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode) ?: ""
        val p = prompt?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode) ?: ""
        return "vision_ai_studio?uri=$u&bucketId=$b&prompt=$p"
    }

    fun mediaStudioRoute(
        uri: Uri? = null,
        panel: StudioPanel = StudioPanel.OVERVIEW,
        leveling: AudioLevelingMode? = null,
        voiceFocus: VoiceFocusMode? = null,
        extractAudio: Boolean = false
    ): String {
        val encodedUri = uri?.let { NavArgCodec.encode(it.toString()) } ?: ""
        val levelingArg = leveling?.name ?: ""
        val voiceFocusArg = voiceFocus?.name ?: ""
        return "media_studio?uri=$encodedUri&panel=${panel.name}&leveling=$levelingArg&voiceFocus=$voiceFocusArg&extractAudio=$extractAudio"
    }

    /**
     * True when a concrete route points at a `"hidden:..."` folder or item. Bucket/item ids are
     * Base64-encoded in routes, so the check decodes the id segments instead of string-matching.
     */
    fun routeTargetsHiddenFolder(route: String): Boolean {
        if (route.contains("hidden:", ignoreCase = true)) return true
        val basePath = route.substringBefore('?')
        val parts = basePath.split('/')
        return when (parts.firstOrNull()) {
            "folder_detail", "media_viewer" ->
                parts.drop(1).take(2).any { NavArgCodec.isHiddenId(NavArgCodec.decode(it)) }
            "search", "vision_ai_studio" -> {
                val queryPart = route.substringAfter('?', "")
                val bucketToken = queryPart.split('&')
                    .firstOrNull { it.startsWith("bucketId=") }
                    ?.removePrefix("bucketId=")
                NavArgCodec.isHiddenId(NavArgCodec.decode(bucketToken))
            }
            else -> false
        }
    }

    fun searchRoute(query: String? = null, bucketId: String? = null): String {
        val q = query?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val b = bucketId?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "search?query=$q&bucketId=$b"
    }

    fun folderDetailRoute(bucketId: String, folderName: String): String {
        return "folder_detail/${NavArgCodec.encode(bucketId)}/${NavArgCodec.encode(folderName)}"
    }

    fun mediaViewerRoute(bucketId: String, itemId: String): String {
        return "media_viewer/${NavArgCodec.encode(bucketId)}/${NavArgCodec.encode(itemId)}"
    }

    fun mediaViewerStandaloneRoute(uri: Uri, mimeType: String? = null): String {
        val u = NavArgCodec.encode(uri.toString())
        val m = mimeType?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "media_viewer_standalone?uri=$u&mime=$m"
    }

    fun inspectorRoute(uri: Uri? = null): String {
        return if (uri == null) "inspector" else "inspector?uri=${NavArgCodec.encode(uri.toString())}"
    }

    fun portraitStudioRoute(uri: Uri? = null): String {
        val u = uri?.let { NavArgCodec.encode(it.toString()) }.orEmpty()
        return "portrait_studio?uri=$u"
    }

    fun musicSurfaceRoute(mode: MusicSurfaceMode = MusicSurfaceMode.SURFACE_2D): String =
        "music_surface?mode=${Uri.encode(mode.name)}"

    fun navidromeMusicRoute(tab: String = "LIBRARY"): String =
        "navidrome_music?tab=${Uri.encode(tab)}"

    fun jellyfinVideoTvRoute(tab: String = "HOME"): String =
        "jellyfin_video_tv?tab=${Uri.encode(tab)}"

    fun audiobookshelfRoute(tab: String = "IN_PROGRESS"): String =
        "audiobookshelf?tab=${Uri.encode(tab)}"

    fun podcastsRoute(tab: String = "SHOWS"): String =
        "podcasts?tab=${Uri.encode(tab)}"

    fun listeningStatsRoute(range: String = "DAYS_30"): String =
        "listening_stats?range=${Uri.encode(range)}"

    fun internetRadioRoute(tab: String = "FAVORITES"): String =
        "internet_radio?tab=${Uri.encode(tab)}"

    fun smartPlaylistsRoute(playlistId: String? = null): String {
        val pid = playlistId?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "smart_playlists?playlistId=$pid"
    }

    fun mediaPlayerRoute(uri: Uri? = null): String {
        return if (uri == null) "media_player" else "media_player?uri=${NavArgCodec.encode(uri.toString())}"
    }

    fun mediaRepairRoute(uri: Uri? = null): String {
        return if (uri == null) "media_repair" else "media_repair?uri=${NavArgCodec.encode(uri.toString())}"
    }

    fun tracksAudioSyncRoute(uri: Uri? = null): String {
        return if (uri == null) "tracks_audio_sync" else "tracks_audio_sync?uri=${NavArgCodec.encode(uri.toString())}"
    }

    fun trimConvertRoute(mode: EditorToolMode): String = "trim_convert/${mode.name}"

    fun batchImageRoute(tab: BatchImageTab? = null): String {
        return if (tab == null) "batch_image" else "batch_image?tab=${tab.name}"
    }

    /** Opens TransfersQueueScreen directly on [tab] (e.g. QueueHubTab.EDITS_CONVERSIONS). */
    fun transfersQueueRoute(tab: com.danielsapps.suite1337.ui.transfer.QueueHubTab? = null): String =
        if (tab == null) TRANSFERS_QUEUE else "transfers_queue?tab=${tab.routeArg}"

    fun explorerRoute(mountId: String? = null, path: String? = null): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "explorer?mountId=$m&path=$p"
    }

    fun cryptomatorVaultsRoute(mountId: String? = null, path: String? = null): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "cryptomator_vaults?mountId=$m&path=$p"
    }

    fun storageTreemapRoute(mountId: String? = null, path: String? = null): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "storage_treemap?mountId=$m&path=$p"
    }

    fun appManagerRoute(tab: String? = null, pkg: String? = null): String {
        val t = tab?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = pkg?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return if (p.isEmpty()) "app_manager?tab=$t" else "app_manager?tab=$t&pkg=$p"
    }

    fun permissionPilotRoute(tab: String? = null, pkg: String? = null): String {
        val t = tab?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = pkg?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "permission_pilot?tab=$t&pkg=$p"
    }

    fun smartOpenWithRoute(tab: String? = null): String {
        val t = tab?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "smart_open_with?tab=$t"
    }

    fun systemMaidRoute(tab: String? = null): String {
        val t = tab?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "system_maid?tab=$t"
    }

    fun storageSwiperRoute(
        mountId: String? = null,
        path: String? = null,
        preset: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val pr = preset?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "storage_swiper?mountId=$m&path=$p&preset=$pr"
    }

    fun quickCropRoute(uri: Uri? = null, name: String? = null): String {
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "quick_crop?uri=$u&name=$n"
    }

    fun explorerBatchRenameRoute(
        mountId: String,
        path: String,
        selectedPaths: Collection<String> = emptyList()
    ): String {
        val m = mountId.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val s = selectedPaths.filter { it.isNotBlank() }.joinToString("\n")
            .takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "explorer_batch_rename?mountId=$m&path=$p&selected=$s"
    }

    fun textCodeCompareRoute(
        mountId: String,
        path: String,
        compareMountId: String,
        comparePath: String
    ): String {
        val m = Uri.encode(mountId)
        val p = NavArgCodec.encode(path)
        val cm = Uri.encode(compareMountId)
        val cp = NavArgCodec.encode(comparePath)
        return "text_code_compare?mountId=$m&path=$p&compareMountId=$cm&comparePath=$cp"
    }

    fun textCodeEditorRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "text_code_editor?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun hexViewerRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "hex_viewer?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun sqliteViewerRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "sqlite_viewer?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun pdfViewerRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null,
        mode: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val md = mode?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "pdf_viewer?mountId=$m&path=$p&uri=$u&name=$n&mode=$md"
    }

    fun comicReaderRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "comic_reader?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun epubReaderRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "epub_reader?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun smsCallBackupRoute(tab: String? = null): String {
        val t = tab?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "sms_call_backup?tab=$t"
    }

    fun telephonyBackupViewerRoute(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val u = uri?.toString()?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "telephony_backup_viewer?mountId=$m&path=$p&uri=$u&name=$n"
    }

    fun keepassVaultRoute(
        mountId: String? = null,
        path: String? = null,
        name: String? = null
    ): String {
        val m = mountId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val p = path?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val n = name?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "keepass_vault?mountId=$m&path=$p&name=$n"
    }

    fun sshTerminalRoute(
        profileId: String? = null,
        mode: String? = null
    ): String {
        val p = profileId?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val m = mode?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        return "ssh_terminal?profileId=$p&mode=$m"
    }

    fun folderVisualDiffRoute(
        leftMount: String? = null,
        leftPath: String? = null,
        rightMount: String? = null,
        rightPath: String? = null
    ): String {
        val lm = leftMount?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val lp = leftPath?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        val rm = rightMount?.takeIf { it.isNotBlank() }?.let(Uri::encode).orEmpty()
        val rp = rightPath?.takeIf { it.isNotBlank() }?.let(NavArgCodec::encode).orEmpty()
        return "folder_visual_diff?leftMount=$lm&leftPath=$lp&rightMount=$rm&rightPath=$rp"
    }
}
