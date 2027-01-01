package com.danielsapps.suite1337.core.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.ui.graphics.vector.ImageVector
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings

data class DrawerGroupSpec(
    val id: String,
    @param:StringRes @get:StringRes val titleRes: Int,
    val icon: ImageVector,
    val defaultOrder: Int,
    val isReserved: Boolean = false
)

data class DrawerItemSpec(
    val id: String,
    val route: String,
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int? = null,
    val icon: ImageVector,
    val parentGroupId: String?,
    val defaultOrder: Int,
    val featureId: String?,
    val navGraphRoutePattern: String = route,
    val requiresPrivacyUnlock: Boolean = false,
    val studioPanelArg: String? = null,
    val studioLevelingArg: String? = null,
    val localAiToolArg: String? = null,
    val trimModeArg: String? = null,
    val explorerMountIdArg: String? = null,
    val requiredAnyConfiguredServices: Set<RemoteServiceId> = emptySet()
)

sealed interface DrawerTopLevelEntry {
    val sectionId: String
    val defaultOrder: Int

    data class Group(
        val group: DrawerGroupSpec,
        val items: List<DrawerItemSpec>
    ) : DrawerTopLevelEntry {
        override val sectionId: String get() = group.id
        override val defaultOrder: Int get() = group.defaultOrder
    }

    data class Standalone(
        val item: DrawerItemSpec
    ) : DrawerTopLevelEntry {
        override val sectionId: String get() = item.id
        override val defaultOrder: Int get() = item.defaultOrder
    }
}

object DrawerDestinationRegistry {
    const val GROUP_GALLERY = "gallery"
    const val GROUP_FILE_EXPLORER = "file_explorer"
    const val GROUP_MEDIA_STUDIO = "media_studio"
    const val GROUP_MUSIC_AUDIOBOOKS = "music_audiobooks"
    const val GROUP_LOCAL_REMOTE_AI = "local_remote_ai"
    const val GROUP_REMOTE_SERVERS = "remote_servers"

    const val ITEM_GALLERY_FOLDERS = "gallery_folders"
    const val ITEM_RAW_LUT_STUDIO = "raw_lut_studio"
    const val ITEM_PRO_RAW_CAMERA_GALLERY = "pro_raw_camera_gallery"
    const val ITEM_PRO_RAW_CAMERA_STUDIO = "pro_raw_camera_studio"
    const val ITEM_PHOTO_SCAN_GALLERY = "photo_scan_gallery"
    const val ITEM_PHOTO_SCAN_STUDIO = "photo_scan_studio"
    const val ITEM_PHOTO_EDIT_STACK = "photo_edit_stack"
    const val ITEM_PORTRAIT_STUDIO = "portrait_studio"
    const val ITEM_BEST_TAKE = "best_take_studio"
    const val ITEM_IOPAINT_STUDIO = "iopaint_studio"
    const val ITEM_VISION_AI_STUDIO = "ai_vision_llm_studio"
    const val ITEM_AI_IMAGE_ENHANCER = "ai_image_enhancer"
    const val ITEM_SNAPOTTER_STUDIO = "snapotter_studio"
    const val ITEM_WORKFLOW_BUILDER = "workflow_builder"
    const val ITEM_AI_SUBTITLES_STEMS = "ai_subtitles_stems"
    const val ITEM_LOCALSEND_LAN_DROP = "localsend_lan_drop"
    const val ITEM_MUSIC_SURFACE_LIBRARY = "music_surface_library"
    const val ITEM_SMART_AUDIOBOOKS = "smart_audiobooks"
    const val ITEM_SMART_PLAYLISTS = "smart_playlists"
    const val ITEM_FILE_EXPLORER = "file_explorer_workspace"
    const val ITEM_TEXT_CODE_EDITOR = "text_code_editor"
    const val ITEM_BOOKS_DOCS_SHELF = "books_docs_shelf"
    const val ITEM_PDF_DOCUMENT_SCANNER = "pdf_document_scanner"
    const val ITEM_CRYPTOMATOR_VAULTS = "cryptomator_vaults"
    const val ITEM_STORAGE_TREEMAP = "storage_treemap"
    const val ITEM_APP_MANAGER = "app_manager"
    const val ITEM_PERMISSION_PILOT = "permission_pilot"
    const val ITEM_SMART_OPEN_WITH = "smart_open_with"
    const val ITEM_SYSTEM_MAID = "system_maid"
    const val ITEM_SMS_CALL_BACKUP = "sms_call_backup"
    const val ITEM_KEEPASS_VAULT = "keepass_vault"
    const val ITEM_WATCH_FOLDER_RULES = "watch_folder_rules"
    const val ITEM_SSH_TERMINAL = "ssh_terminal"
    const val ITEM_HOST_DEVICE_FILES = "host_device_files"
    const val ITEM_IMMICH_BROWSER = "immich_browser"
    const val ITEM_NAVIDROME_MUSIC = "navidrome_music"
    const val ITEM_JELLYFIN_VIDEO_TV = "jellyfin_video_tv"
    const val ITEM_MUSIC_NAVIDROME_LINK = "music_navidrome_link"
    const val ITEM_PODCASTS = "podcasts"
    const val ITEM_LISTENING_STATS = "listening_stats"
    const val ITEM_INTERNET_RADIO = "internet_radio"
    const val ITEM_VOLUME_BOOSTER = "volume_booster"
    const val ITEM_AUDIOBOOKSHELF = "audiobookshelf_server"
    const val ITEM_MUSIC_AUDIOBOOKSHELF_LINK = "music_audiobookshelf_link"
    const val ITEM_SMB_SHARE = "remote_smb_share"
    const val ITEM_SFTP_SERVER = "remote_sftp_server"
    const val ITEM_FTPS_SERVER = "remote_ftps_server"
    const val ITEM_WEBDAV_SERVER = "remote_webdav_server"
    const val ITEM_NEXTCLOUD_SERVER = "remote_nextcloud_server"
    const val ITEM_NEXTCLOUD_NOTES = "remote_nextcloud_notes"
    const val ITEM_CLOUD_ACCOUNTS = "cloud_accounts"
    const val ITEM_GOOGLE_DRIVE = "remote_google_drive"
    const val ITEM_DROPBOX = "remote_dropbox"
    const val ITEM_ONEDRIVE = "remote_onedrive"
    const val ITEM_BOX = "remote_box"
    const val ITEM_S3_STORAGE = "remote_s3_storage"
    const val ITEM_PAPERLESS_NGX = "paperless_ngx"
    const val ITEM_OPDS_BOOKS_COMICS = "opds_books_comics"
    const val ITEM_FOLDER_SYNC = "folder_sync"
    const val ITEM_TRANSFERS_QUEUE = "transfers_queue"
    const val ITEM_ACTIVITY_QUOTAS = "activity_quotas"
    const val LEGACY_ITEM_EDIT_HISTORY = "edit_history"
    const val ITEM_SETTINGS = "settings"

    internal const val PATTERN_TRANSFERS_QUEUE = "transfers_queue?tab={tab}"

    internal const val PATTERN_SEARCH = "search?query={query}&bucketId={bucketId}"
    internal const val PATTERN_EXPLORER = "explorer?mountId={mountId}&path={path}"
    internal const val PATTERN_TEXT_CODE_EDITOR = "text_code_editor?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_HEX_VIEWER = "hex_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_SQLITE_VIEWER = "sqlite_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_PDF_VIEWER = "pdf_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}&mode={mode}"
    internal const val PATTERN_CRYPTOMATOR_VAULTS = "cryptomator_vaults?mountId={mountId}&path={path}"
    internal const val PATTERN_STORAGE_TREEMAP = "storage_treemap?mountId={mountId}&path={path}"
    internal const val PATTERN_APP_MANAGER = "app_manager?tab={tab}"
    internal const val PATTERN_APP_MANAGER_WITH_PKG = "app_manager?tab={tab}&pkg={pkg}"
    internal const val PATTERN_PERMISSION_PILOT = "permission_pilot?tab={tab}&pkg={pkg}"
    internal const val PATTERN_SMART_OPEN_WITH = "smart_open_with?tab={tab}"
    internal const val PATTERN_SYSTEM_MAID = "system_maid?tab={tab}"
    internal const val PATTERN_SMS_CALL_BACKUP = "sms_call_backup?tab={tab}"
    internal const val PATTERN_KEEPASS_VAULT = "keepass_vault?mountId={mountId}&path={path}&name={name}"
    internal const val PATTERN_WATCH_FOLDER_RULES = "watch_folder_rules"
    internal const val PATTERN_FOLDER_VISUAL_DIFF = "folder_visual_diff?leftMount={leftMount}&leftPath={leftPath}&rightMount={rightMount}&rightPath={rightPath}"
    internal const val PATTERN_SSH_TERMINAL = "ssh_terminal?profileId={profileId}&mode={mode}"
    internal const val PATTERN_TELEPHONY_BACKUP_VIEWER = "telephony_backup_viewer?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_STORAGE_SWIPER = "storage_swiper?mountId={mountId}&path={path}&preset={preset}"
    internal const val PATTERN_COMIC_READER = "comic_reader?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_EPUB_READER = "epub_reader?mountId={mountId}&path={path}&uri={uri}&name={name}"
    internal const val PATTERN_MEDIA_STUDIO =
        "media_studio?uri={uri}&panel={panel}&leveling={leveling}&voiceFocus={voiceFocus}&extractAudio={extractAudio}"
    internal const val PATTERN_LOCAL_AI_STUDIO = "local_ai_studio?tool={tool}&uri={uri}"
    internal const val PATTERN_RAW_LUT_STUDIO = "raw_lut_studio?uri={uri}"
    internal const val PATTERN_PRO_RAW_CAMERA = "pro_raw_camera"
    internal const val PATTERN_PHOTO_SCAN = "photo_scan"
    internal const val PATTERN_PHOTO_EDIT_STACK = "photo_edit_stack?uri={uri}&look={look}"
    internal const val PATTERN_PORTRAIT_STUDIO = "portrait_studio?uri={uri}"
    internal const val PATTERN_BEST_TAKE = "best_take_studio"
    internal const val PATTERN_IOPAINT_STUDIO = "iopaint_studio?uri={uri}"
    internal const val PATTERN_VISION_AI_STUDIO = "vision_ai_studio?uri={uri}&bucketId={bucketId}&prompt={prompt}"
    internal const val PATTERN_AI_ENHANCER_STUDIO = "ai_enhancer_studio?uri={uri}"
    internal const val PATTERN_SNAPOTTER_STUDIO = "snapotter_studio?uri={uri}"
    internal const val PATTERN_WORKFLOW_BUILDER = "workflow_builder?uri={uri}"
    internal const val PATTERN_AI_SUBTITLES_STEMS = "ai_subtitles_stems?uri={uri}&tab={tab}"
    internal const val PATTERN_ONNX_MODEL_MANAGER = "onnx_model_manager?capability={capability}&importUri={importUri}"
    internal const val PATTERN_MUSIC_SURFACE = "music_surface?mode={mode}"
    internal const val PATTERN_SMART_PLAYLISTS = "smart_playlists?playlistId={playlistId}"
    internal const val PATTERN_NAVIDROME_MUSIC = "navidrome_music?tab={tab}"
    internal const val PATTERN_JELLYFIN_VIDEO_TV = "jellyfin_video_tv?tab={tab}"
    internal const val PATTERN_AUDIOBOOKSHELF = "audiobookshelf?tab={tab}"
    internal const val PATTERN_PODCASTS = "podcasts?tab={tab}"
    internal const val PATTERN_LISTENING_STATS = "listening_stats?range={range}"
    internal const val PATTERN_INTERNET_RADIO = "internet_radio?tab={tab}"
    internal const val PATTERN_VOLUME_BOOSTER = "volume_booster"
    internal const val PATTERN_MEDIA_PLAYER = "media_player?uri={uri}"
    internal const val PATTERN_INSPECTOR = "inspector?uri={uri}"
    internal const val PATTERN_MEDIA_REPAIR = "media_repair?uri={uri}"
    internal const val PATTERN_TRACKS_AUDIO_SYNC = "tracks_audio_sync?uri={uri}"
    internal const val PATTERN_TRIM_CONVERT = "trim_convert/{mode}"
    internal const val PATTERN_BATCH_IMAGE = "batch_image?tab={tab}"

    val groups: List<DrawerGroupSpec> = listOf(
        DrawerGroupSpec(GROUP_GALLERY, R.string.drawer_group_gallery, Icons.Rounded.PhotoLibrary, defaultOrder = 0),
        DrawerGroupSpec(GROUP_FILE_EXPLORER, R.string.drawer_group_file_explorer, Icons.Rounded.Folder, defaultOrder = 1),
        DrawerGroupSpec(GROUP_MEDIA_STUDIO, R.string.drawer_group_media_studio, Icons.Rounded.MovieFilter, defaultOrder = 2),
        DrawerGroupSpec(GROUP_MUSIC_AUDIOBOOKS, R.string.drawer_group_music_audiobooks, Icons.Rounded.LibraryMusic, defaultOrder = 3),
        DrawerGroupSpec(GROUP_LOCAL_REMOTE_AI, R.string.drawer_group_local_remote_ai, Icons.Rounded.AutoAwesome, defaultOrder = 4),
        DrawerGroupSpec(GROUP_REMOTE_SERVERS, R.string.drawer_group_remote_servers, Icons.Rounded.Dns, defaultOrder = 5)
    )

    val items: List<DrawerItemSpec> =
        buildMediaAndExplorerDrawerItems() + buildAiRemoteAndStandaloneDrawerItems()

    val defaultGalleryItem: DrawerItemSpec = items.first { it.id == ITEM_GALLERY_FOLDERS }

    fun findGroupById(groupId: String): DrawerGroupSpec? = groups.firstOrNull { it.id == groupId }

    private val LEGACY_TRANSFERS_HUB_IDS = setOf(ITEM_ACTIVITY_QUOTAS, "batch_queue", LEGACY_ITEM_EDIT_HISTORY)

    fun migrateStartDestination(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        return when {
            clean.isEmpty() -> ITEM_GALLERY_FOLDERS
            clean in LEGACY_TRANSFERS_HUB_IDS -> ITEM_TRANSFERS_QUEUE
            clean.startsWith("transfers_queue") -> ITEM_TRANSFERS_QUEUE
            else -> clean
        }
    }

    fun migrateDrawerSectionOrder(savedOrder: List<String>): List<String> {
        if (savedOrder.isEmpty()) return savedOrder
        val seen = LinkedHashSet<String>()
        savedOrder.forEach { raw ->
            val mapped = if (raw in LEGACY_TRANSFERS_HUB_IDS) ITEM_TRANSFERS_QUEUE else raw
            if (mapped.isNotBlank()) seen.add(mapped)
        }
        return seen.toList()
    }

    fun migrateHiddenFeatureIds(hiddenIds: Set<String>): Set<String> {
        if (hiddenIds.isEmpty()) return hiddenIds
        var hasLegacy = false
        val out = LinkedHashSet<String>(hiddenIds.size)
        hiddenIds.forEach { id ->
            if (id in LEGACY_TRANSFERS_HUB_IDS) {
                hasLegacy = true
            } else {
                out.add(id)
            }
        }
        if (hasLegacy) {
            out.add(AppFeature.TRANSFERS_QUEUE.id)
        }
        return out
    }

    fun findItemByRouteOrId(raw: String?): DrawerItemSpec? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        if (clean in LEGACY_TRANSFERS_HUB_IDS || clean.startsWith("transfers_queue")) {
            return items.firstOrNull { it.id == ITEM_TRANSFERS_QUEUE }
        }
        return items.firstOrNull { it.id == clean }
            ?: items.firstOrNull { it.route == clean }
            ?: items.firstOrNull { it.navGraphRoutePattern == clean }
    }

    fun isItemVisible(
        item: DrawerItemSpec,
        settings: AppSettings,
        configuredRemoteServices: Set<RemoteServiceId>? = null
    ): Boolean {
        if (!settings.isFeatureIdVisible(item.featureId)) return false
        if (item.parentGroupId == GROUP_FILE_EXPLORER &&
            (item.featureId == null || item.featureId == AppFeature.FILE_EXPLORER.id) &&
            !settings.isFeatureVisible(AppFeature.FILE_EXPLORER)
        ) return false
        if (configuredRemoteServices != null &&
            item.requiredAnyConfiguredServices.isNotEmpty() &&
            item.requiredAnyConfiguredServices.none { it in configuredRemoteServices }
        ) return false
        return true
    }

    fun resolveOrderedTopLevelEntries(
        settings: AppSettings,
        includeHidden: Boolean = false,
        configuredRemoteServices: Set<RemoteServiceId>? = null
    ): List<DrawerTopLevelEntry> {
        val itemsByGroup = items.filter { it.parentGroupId != null }.groupBy { it.parentGroupId!! }
        val sectionOrderLookup = settings.drawerSectionOrder.withIndex().associate { it.value to it.index }
        val topLevel = buildList<DrawerTopLevelEntry> {
            groups.forEach { group ->
                if (group.isReserved) return@forEach
                if (!includeHidden && group.id == GROUP_FILE_EXPLORER && !settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) return@forEach
                val groupItems = itemsByGroup[group.id].orEmpty()
                if (groupItems.isEmpty()) return@forEach
                val filtered = if (includeHidden) groupItems else groupItems.filter { isItemVisible(it, settings, configuredRemoteServices) }
                if (filtered.isEmpty()) return@forEach
                val orderedChildren = applyOrder(filtered, settings.drawerSubItemOrder[group.id].orEmpty(), { it.id }, { it.defaultOrder })
                add(DrawerTopLevelEntry.Group(group = group, items = orderedChildren))
            }
            items.filter { it.parentGroupId == null }.forEach { standalone ->
                if (includeHidden || isItemVisible(standalone, settings, configuredRemoteServices)) {
                    add(DrawerTopLevelEntry.Standalone(standalone))
                }
            }
        }
        return topLevel.sortedWith(
            compareBy<DrawerTopLevelEntry>({ sectionOrderLookup[it.sectionId] ?: Int.MAX_VALUE }, { it.defaultOrder })
        )
    }

    fun resolveEffectiveStartItem(
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        configuredRemoteServices: Set<RemoteServiceId>? = null
    ): DrawerItemSpec {
        val candidate = findItemByRouteOrId(settings.defaultStartDestination) ?: return defaultGalleryItem
        if (!isItemVisible(candidate, settings, configuredRemoteServices)) return defaultGalleryItem
        if (candidate.requiresPrivacyUnlock && settings.requirePrivacyAuth && !isPrivacyUnlocked) return defaultGalleryItem
        return candidate
    }

    fun isRouteAccessible(
        routePatternOrRaw: String?,
        settings: AppSettings,
        configuredRemoteServices: Set<RemoteServiceId>? = null,
        argLookup: (String) -> String? = { null }
    ): Boolean {
        val raw = routePatternOrRaw?.trim().orEmpty()
        if (raw.isEmpty()) return true
        val basePath = raw.substringBefore('?')
        val queryParams = raw.substringAfter('?', "")
            .split('&')
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null else pair.substring(0, idx) to pair.substring(idx + 1)
            }
            .toMap()
        val combinedLookup: (String) -> String? = { key -> argLookup(key)?.takeIf { it.isNotBlank() } ?: queryParams[key] }

        when {
            basePath == "gallery" || basePath == "settings" || basePath == "setup_wizard" ||
                basePath == "open_source_licenses" ||
                basePath.startsWith("folder_detail") || basePath.startsWith("media_viewer") -> return true
            basePath == "transfers_queue" || basePath == "batch_queue" || basePath == "edit_history" ->
                return settings.isFeatureVisible(AppFeature.TRANSFERS_QUEUE)
            basePath == "quick_compare" -> return settings.isFeatureVisible(AppFeature.PHOTO_QUICK_COMPARE)
            basePath == "raw_lut_studio" -> return settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)
            basePath == "pro_raw_camera" -> return settings.isFeatureVisible(AppFeature.PRO_RAW_CAMERA)
            basePath == "photo_scan" -> return settings.isFeatureVisible(AppFeature.PHOTO_SCAN)
            basePath == "photo_edit_stack" -> return settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)
            basePath == "portrait_studio" -> return settings.isFeatureVisible(AppFeature.PORTRAIT_RELIGHT_STUDIO)
            basePath == "best_take_studio" -> return settings.isFeatureVisible(AppFeature.BEST_TAKE_SWAP)
            basePath == "pdf_viewer" || basePath == "document_scanner" || basePath == "comic_reader" || basePath == "epub_reader" ->
                return settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)
            basePath == "cryptomator_vaults" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)
            basePath == "storage_treemap" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.STORAGE_TREEMAP)
            basePath == "app_manager" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.APP_MANAGER)
            basePath == "permission_pilot" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.PERMISSION_PILOT)
            basePath == "smart_open_with" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.SMART_OPEN_WITH)
            basePath == "system_maid" || basePath == "storage_swiper" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.SYSTEM_MAID)
            basePath == "sms_call_backup" || basePath == "telephony_backup_viewer" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)
            basePath == "keepass_vault" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)
            basePath == "watch_folder_rules" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.WATCH_FOLDER_RULES)
            basePath == "folder_visual_diff" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER)
            basePath == "ssh_terminal" ->
                return settings.isFeatureVisible(AppFeature.SSH_TERMINAL)
            basePath == "quick_crop" ->
                return settings.isFeatureVisible(AppFeature.CROP_ROTATE_ASPECT)
            basePath == "explorer_batch_rename" ->
                return settings.isFeatureVisible(AppFeature.FILE_EXPLORER) && settings.isFeatureVisible(AppFeature.BATCH_RENAME)
            basePath == "text_code_compare" -> return settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)
            basePath.startsWith("media_repair") -> return settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)
            basePath.startsWith("onnx_model_manager") -> return settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            basePath == "explorer" -> {
                if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) return false
                val mountId = combinedLookup("mountId")?.trim().orEmpty()
                if (mountId.startsWith("cryptomator_") && !settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)) return false
                if (mountId.isNotEmpty()) {
                    val mountItem = items.firstOrNull { it.navGraphRoutePattern == PATTERN_EXPLORER && it.explorerMountIdArg == mountId }
                    if (mountItem != null) return isItemVisible(mountItem, settings, configuredRemoteServices)
                }
                return true
            }
            basePath.startsWith("trim_convert/") -> {
                val mode = basePath.removePrefix("trim_convert/").let { if (it == "{mode}") combinedLookup("mode").orEmpty() else it }.uppercase()
                val reqFeature = when (mode) {
                    "SPLIT" -> AppFeature.SPLIT
                    "TRIM" -> AppFeature.TRIM
                    "CONVERT" -> AppFeature.CONVERT_COMPRESS
                    "EXTRACT_AUDIO" -> AppFeature.EXTRACT_AUDIO
                    else -> AppFeature.MEDIA_STUDIO
                }
                return settings.isFeatureVisible(reqFeature)
            }
            basePath == "media_studio" -> {
                val panel = combinedLookup("panel")?.trim()?.uppercase().orEmpty()
                val reqFeature = when (panel) {
                    "SLIDESHOW" -> AppFeature.PHOTO_SLIDESHOW
                    "MERGE" -> AppFeature.MERGE
                    "AUDIO_FX" -> AppFeature.AUDIO_LAB
                    "AUDIO_LEVELER" -> AppFeature.MOVIE_AUDIO_LEVELER
                    "TAGS_ART" -> AppFeature.METADATA_TAGS
                    "VIDEO", "CONVERT" -> AppFeature.CONVERT_COMPRESS
                    "TIMELINE", "TRIM" -> AppFeature.TRIM
                    "CROP_BLUR", "CROP" -> AppFeature.CROP_ROTATE_ASPECT
                    "SUBTITLES" -> AppFeature.SUBTITLES
                    "PHOTO" -> AppFeature.MEDIA_STUDIO
                    "GIF_FRAME", "EXPORT_STILL" -> AppFeature.GIF_WEBP
                    else -> AppFeature.MEDIA_STUDIO
                }
                return settings.isFeatureVisible(reqFeature)
            }
        }

        val matched = matchActiveItem(
            routePattern = when (basePath) {
                "search" -> PATTERN_SEARCH
                "local_ai_studio" -> PATTERN_LOCAL_AI_STUDIO
                "raw_lut_studio" -> PATTERN_RAW_LUT_STUDIO
                "pro_raw_camera" -> PATTERN_PRO_RAW_CAMERA
                "photo_scan" -> PATTERN_PHOTO_SCAN
                "photo_edit_stack" -> PATTERN_PHOTO_EDIT_STACK
                "portrait_studio" -> PATTERN_PORTRAIT_STUDIO
                "best_take_studio" -> PATTERN_BEST_TAKE
                "text_code_editor" -> PATTERN_TEXT_CODE_EDITOR
                "hex_viewer" -> PATTERN_HEX_VIEWER
                "sqlite_viewer" -> PATTERN_SQLITE_VIEWER
                "inspector" -> PATTERN_INSPECTOR
                "music_surface" -> PATTERN_MUSIC_SURFACE
                "smart_playlists" -> PATTERN_SMART_PLAYLISTS
                "navidrome_music" -> PATTERN_NAVIDROME_MUSIC
                "jellyfin_video_tv" -> PATTERN_JELLYFIN_VIDEO_TV
                "audiobookshelf" -> PATTERN_AUDIOBOOKSHELF
                "podcasts" -> PATTERN_PODCASTS
                "listening_stats" -> PATTERN_LISTENING_STATS
                "internet_radio" -> PATTERN_INTERNET_RADIO
                "volume_booster" -> PATTERN_VOLUME_BOOSTER
                "media_player" -> PATTERN_MEDIA_PLAYER
                "tracks_audio_sync" -> PATTERN_TRACKS_AUDIO_SYNC
                "batch_image" -> PATTERN_BATCH_IMAGE
                "iopaint_studio" -> PATTERN_IOPAINT_STUDIO
                "vision_ai_studio" -> PATTERN_VISION_AI_STUDIO
                "ai_enhancer_studio" -> PATTERN_AI_ENHANCER_STUDIO
                "snapotter_studio" -> PATTERN_SNAPOTTER_STUDIO
                "workflow_builder" -> PATTERN_WORKFLOW_BUILDER
                "ai_subtitles_stems" -> PATTERN_AI_SUBTITLES_STEMS
                "localsend_lan_drop" -> "localsend_lan_drop"
                "pdf_viewer" -> PATTERN_PDF_VIEWER
                "cryptomator_vaults" -> PATTERN_CRYPTOMATOR_VAULTS
                "storage_treemap" -> PATTERN_STORAGE_TREEMAP
                "app_manager" -> PATTERN_APP_MANAGER
                "permission_pilot" -> PATTERN_PERMISSION_PILOT
                "smart_open_with" -> PATTERN_SMART_OPEN_WITH
                "system_maid" -> PATTERN_SYSTEM_MAID
                "sms_call_backup" -> PATTERN_SMS_CALL_BACKUP
                "keepass_vault" -> PATTERN_KEEPASS_VAULT
                "watch_folder_rules" -> PATTERN_WATCH_FOLDER_RULES
                "folder_visual_diff" -> PATTERN_FOLDER_VISUAL_DIFF
                "ssh_terminal" -> PATTERN_SSH_TERMINAL
                "telephony_backup_viewer" -> PATTERN_TELEPHONY_BACKUP_VIEWER
                "storage_swiper" -> PATTERN_STORAGE_SWIPER
                "comic_reader" -> PATTERN_COMIC_READER
                "epub_reader" -> PATTERN_EPUB_READER
                "paperless_browser" -> "paperless_browser"
                "opds_browser" -> "opds_browser"
                else -> raw
            },
            argLookup = combinedLookup
        ) ?: return true
        return isItemVisible(matched, settings, configuredRemoteServices)
    }

    fun matchActiveItem(routePattern: String?, argLookup: (String) -> String? = { null }): DrawerItemSpec? {
        if (routePattern.isNullOrBlank()) return null
        return when (routePattern) {
            PATTERN_RAW_LUT_STUDIO -> items.firstOrNull { it.id == ITEM_RAW_LUT_STUDIO }
            PATTERN_PRO_RAW_CAMERA -> items.firstOrNull { it.id == ITEM_PRO_RAW_CAMERA_GALLERY }
            PATTERN_PHOTO_SCAN -> items.firstOrNull { it.id == ITEM_PHOTO_SCAN_GALLERY }
            PATTERN_PHOTO_EDIT_STACK -> items.firstOrNull { it.id == ITEM_PHOTO_EDIT_STACK }
            PATTERN_PORTRAIT_STUDIO -> items.firstOrNull { it.id == ITEM_PORTRAIT_STUDIO }
            PATTERN_BEST_TAKE -> items.firstOrNull { it.id == ITEM_BEST_TAKE }
            PATTERN_EXPLORER -> {
                val mountIdArg = argLookup("mountId")?.trim().orEmpty()
                (if (mountIdArg.isNotEmpty()) {
                    items.firstOrNull { it.navGraphRoutePattern == PATTERN_EXPLORER && it.explorerMountIdArg == mountIdArg }
                } else null) ?: items.firstOrNull { it.id == ITEM_FILE_EXPLORER }
            }
            PATTERN_LOCAL_AI_STUDIO -> {
                val toolArg = argLookup("tool")?.trim()?.lowercase().orEmpty()
                items.firstOrNull { it.navGraphRoutePattern == PATTERN_LOCAL_AI_STUDIO && it.localAiToolArg == toolArg }
                    ?: items.firstOrNull { it.id == "ai_bg_remover" }
            }
            PATTERN_MEDIA_STUDIO -> {
                val panelArg = argLookup("panel")?.trim()?.uppercase().orEmpty()
                items.firstOrNull { it.navGraphRoutePattern == PATTERN_MEDIA_STUDIO && it.studioPanelArg == panelArg }
                    ?: items.firstOrNull { it.id == "studio_overview" }
            }
            PATTERN_TRIM_CONVERT -> {
                val modeArg = argLookup("mode")?.trim()?.uppercase().orEmpty()
                items.firstOrNull { it.navGraphRoutePattern == PATTERN_TRIM_CONVERT && it.trimModeArg == modeArg }
            }
            PATTERN_NAVIDROME_MUSIC -> items.firstOrNull { it.id == ITEM_NAVIDROME_MUSIC }
            PATTERN_JELLYFIN_VIDEO_TV -> items.firstOrNull { it.id == ITEM_JELLYFIN_VIDEO_TV }
            PATTERN_AUDIOBOOKSHELF -> items.firstOrNull { it.id == ITEM_AUDIOBOOKSHELF }
            PATTERN_PODCASTS -> items.firstOrNull { it.id == ITEM_PODCASTS }
            PATTERN_LISTENING_STATS -> items.firstOrNull { it.id == ITEM_LISTENING_STATS }
            PATTERN_INTERNET_RADIO -> items.firstOrNull { it.id == ITEM_INTERNET_RADIO }
            PATTERN_VOLUME_BOOSTER -> items.firstOrNull { it.id == ITEM_VOLUME_BOOSTER }
            PATTERN_AI_SUBTITLES_STEMS -> items.firstOrNull { it.id == ITEM_AI_SUBTITLES_STEMS }
            PATTERN_PDF_VIEWER, PATTERN_COMIC_READER, PATTERN_EPUB_READER, "document_scanner" ->
                items.firstOrNull { it.id == ITEM_PDF_DOCUMENT_SCANNER }
            PATTERN_CRYPTOMATOR_VAULTS -> items.firstOrNull { it.id == ITEM_CRYPTOMATOR_VAULTS }
            PATTERN_STORAGE_TREEMAP -> items.firstOrNull { it.id == ITEM_STORAGE_TREEMAP }
            PATTERN_APP_MANAGER, PATTERN_APP_MANAGER_WITH_PKG -> items.firstOrNull { it.id == ITEM_APP_MANAGER }
            PATTERN_PERMISSION_PILOT, "permission_pilot?tab={tab}", "permission_pilot" -> items.firstOrNull { it.id == ITEM_PERMISSION_PILOT }
            PATTERN_SMART_OPEN_WITH, "smart_open_with" -> items.firstOrNull { it.id == ITEM_SMART_OPEN_WITH }
            PATTERN_SYSTEM_MAID, "system_maid", PATTERN_STORAGE_SWIPER, "storage_swiper" -> items.firstOrNull { it.id == ITEM_SYSTEM_MAID }
            PATTERN_SMS_CALL_BACKUP, "sms_call_backup", PATTERN_TELEPHONY_BACKUP_VIEWER, "telephony_backup_viewer" ->
                items.firstOrNull { it.id == ITEM_SMS_CALL_BACKUP }
            PATTERN_KEEPASS_VAULT, "keepass_vault" ->
                items.firstOrNull { it.id == ITEM_KEEPASS_VAULT }
            PATTERN_WATCH_FOLDER_RULES, "watch_folder_rules" ->
                items.firstOrNull { it.id == ITEM_WATCH_FOLDER_RULES }
            PATTERN_SSH_TERMINAL, "ssh_terminal" ->
                items.firstOrNull { it.id == ITEM_SSH_TERMINAL }
            "books_docs_shelf" -> items.firstOrNull { it.id == ITEM_BOOKS_DOCS_SHELF }
            "paperless_browser" -> items.firstOrNull { it.id == ITEM_PAPERLESS_NGX }
            "opds_browser" -> items.firstOrNull { it.id == ITEM_OPDS_BOOKS_COMICS }
            PATTERN_TRANSFERS_QUEUE, "transfers_queue", "batch_queue", "edit_history", ITEM_ACTIVITY_QUOTAS ->
                items.firstOrNull { it.id == ITEM_TRANSFERS_QUEUE }
            PATTERN_TEXT_CODE_EDITOR -> if (argLookup("mountId")?.trim() == "nextcloud_notes") {
                items.firstOrNull { it.id == ITEM_NEXTCLOUD_NOTES }
            } else items.firstOrNull { it.id == "text_code_editor" }
            else -> items.firstOrNull { it.route == routePattern || it.navGraphRoutePattern == routePattern }
        }
    }

    fun moveOrderEntry(currentSavedOrder: List<String>, canonicalIds: List<String>, targetId: String, directionDelta: Int): List<String> {
        val merged = mergeOrder(currentSavedOrder, canonicalIds)
        val idx = merged.indexOf(targetId)
        if (idx < 0) return merged
        val targetIdx = (idx + directionDelta).coerceIn(0, merged.lastIndex)
        if (targetIdx == idx) return merged
        return merged.toMutableList().apply { add(targetIdx, removeAt(idx)) }
    }

    fun moveOrderEntryToIndex(currentSavedOrder: List<String>, canonicalIds: List<String>, targetId: String, targetIndex: Int): List<String> {
        val merged = mergeOrder(currentSavedOrder, canonicalIds)
        val idx = merged.indexOf(targetId)
        if (idx < 0 || merged.isEmpty()) return merged
        val clamped = targetIndex.coerceIn(0, merged.lastIndex)
        if (clamped == idx) return merged
        return merged.toMutableList().apply { add(clamped, removeAt(idx)) }
    }

    fun mergeOrder(savedOrder: List<String>, canonicalIds: List<String>): List<String> {
        val validSet = canonicalIds.toHashSet()
        val ordered = LinkedHashSet<String>()
        savedOrder.forEach { if (it in validSet) ordered.add(it) }
        canonicalIds.forEach { ordered.add(it) }
        return ordered.toList()
    }

    private fun <T> applyOrder(entries: List<T>, savedOrder: List<String>, idSelector: (T) -> String, defaultOrderSelector: (T) -> Int): List<T> {
        val indexById = savedOrder.withIndex().associate { it.value to it.index }
        return entries.sortedWith(compareBy<T>({ indexById[idSelector(it)] ?: Int.MAX_VALUE }, { defaultOrderSelector(it) }))
    }
}
