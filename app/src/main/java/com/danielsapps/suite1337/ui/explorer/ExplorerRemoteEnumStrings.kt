package com.danielsapps.suite1337.ui.explorer

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveConflictPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerStatus
import com.danielsapps.suite1337.core.explorer.viewers.SqliteExportFormat
import com.danielsapps.suite1337.core.explorer.viewers.SqliteObjectType
import com.danielsapps.suite1337.core.remote.immich.ImmichAssetType
import com.danielsapps.suite1337.core.remote.sync.FolderSyncMode
import com.danielsapps.suite1337.core.remote.sync.FolderSyncRunStatus
import com.danielsapps.suite1337.core.remote.sync.HiddenDotfileSyncRule
import com.danielsapps.suite1337.core.remote.sync.NomediaSyncRule
import com.danielsapps.suite1337.core.remote.sync.SyncActionType
import com.danielsapps.suite1337.core.remote.sync.SyncConflictKind
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.ResourceLane
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.ui.activity.ActivityHubTab
import com.danielsapps.suite1337.ui.activity.HistoryCategoryFilter
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.explorer.viewers.SqliteInspectorTab
import com.danielsapps.suite1337.ui.remote.immich.ImmichBrowserTab
import com.danielsapps.suite1337.ui.remote.immich.ImmichEditorTarget

@get:StringRes
val ArchiveFormat.labelRes: Int
    get() = when (this) {
        ArchiveFormat.ZIP -> R.string.archive_fmt_zip
        ArchiveFormat.SEVEN_Z -> R.string.archive_fmt_7z
        ArchiveFormat.RAR -> R.string.archive_fmt_rar
        ArchiveFormat.TAR -> R.string.archive_fmt_tar
        ArchiveFormat.TAR_GZ -> R.string.archive_fmt_tar_gz
        ArchiveFormat.TAR_BZ2 -> R.string.archive_fmt_tar_bz2
        ArchiveFormat.TAR_XZ -> R.string.archive_fmt_tar_xz
        ArchiveFormat.TAR_ZST -> R.string.archive_fmt_tar_zst
        ArchiveFormat.GZ -> R.string.archive_fmt_gz
        ArchiveFormat.BZ2 -> R.string.archive_fmt_bz2
        ArchiveFormat.XZ -> R.string.archive_fmt_xz
        ArchiveFormat.ZSTD -> R.string.archive_fmt_zstd
        ArchiveFormat.ISO -> R.string.archive_fmt_iso
        ArchiveFormat.CAB -> R.string.archive_fmt_cab
    }

@get:StringRes
val ArchiveCompressionLevel.labelRes: Int
    get() = when (this) {
        ArchiveCompressionLevel.STORE -> R.string.archive_comp_store
        ArchiveCompressionLevel.FAST -> R.string.archive_comp_fast
        ArchiveCompressionLevel.NORMAL -> R.string.archive_comp_normal
        ArchiveCompressionLevel.MAXIMUM -> R.string.archive_comp_maximum
    }

@get:StringRes
val ArchiveConflictPolicy.labelRes: Int
    get() = when (this) {
        ArchiveConflictPolicy.OVERWRITE -> R.string.archive_conflict_overwrite
        ArchiveConflictPolicy.SKIP -> R.string.archive_conflict_skip
        ArchiveConflictPolicy.KEEP_BOTH -> R.string.archive_conflict_keep_both
    }

@get:StringRes
val ExplorerProviderType.labelRes: Int
    get() = when (this) {
        ExplorerProviderType.LOCAL_DIRECT -> R.string.explorer_provider_local
        ExplorerProviderType.SAF_TREE -> R.string.explorer_provider_linked_folder
        ExplorerProviderType.SHIZUKU -> R.string.explorer_provider_shizuku
        ExplorerProviderType.ROOT -> R.string.explorer_provider_root
        ExplorerProviderType.ARCHIVE -> R.string.explorer_provider_archive
        ExplorerProviderType.SMB -> R.string.explorer_provider_smb
        ExplorerProviderType.SFTP -> R.string.explorer_provider_sftp
        ExplorerProviderType.FTPS -> R.string.explorer_provider_ftps
        ExplorerProviderType.WEBDAV -> R.string.explorer_provider_webdav
        ExplorerProviderType.NEXTCLOUD -> R.string.explorer_provider_nextcloud
        ExplorerProviderType.GOOGLE_DRIVE -> R.string.explorer_provider_gdrive
        ExplorerProviderType.DROPBOX -> R.string.explorer_provider_dropbox
        ExplorerProviderType.ONEDRIVE -> R.string.explorer_provider_onedrive
        ExplorerProviderType.BOX -> R.string.explorer_provider_box
        ExplorerProviderType.S3 -> R.string.explorer_provider_s3
        ExplorerProviderType.CRYPTOMATOR -> R.string.explorer_provider_cryptomator
    }

@get:StringRes
val ExplorerSortField.labelRes: Int
    get() = when (this) {
        ExplorerSortField.NAME -> R.string.explorer_sort_name
        ExplorerSortField.NATURAL_NUMERIC -> R.string.explorer_sort_natural
        ExplorerSortField.DATE -> R.string.explorer_sort_date
        ExplorerSortField.SIZE -> R.string.explorer_sort_size
        ExplorerSortField.EXTENSION -> R.string.explorer_sort_extension
    }

@get:StringRes
val ExplorerViewMode.labelRes: Int
    get() = when (this) {
        ExplorerViewMode.DETAILED_LIST -> R.string.explorer_view_detailed_list
        ExplorerViewMode.COMPACT_LIST -> R.string.explorer_view_list
        ExplorerViewMode.GRID -> R.string.explorer_view_grid
    }

@get:StringRes
val LanProtocol.labelRes: Int
    get() = when (this) {
        LanProtocol.FTP -> R.string.lan_host_proto_ftp
        LanProtocol.WEBDAV -> R.string.lan_host_proto_webdav
        LanProtocol.SMB -> R.string.lan_host_proto_smb
    }

@get:StringRes
val LanServerStatus.labelRes: Int
    get() = when (this) {
        LanServerStatus.STOPPED -> R.string.lan_host_status_stopped
        LanServerStatus.STARTING -> R.string.lan_host_status_starting
        LanServerStatus.RUNNING -> R.string.lan_host_status_running
        LanServerStatus.ERROR -> R.string.lan_host_status_error
    }

@get:StringRes
val SqliteInspectorTab.titleRes: Int
    get() = when (this) {
        SqliteInspectorTab.DATA_GRID -> R.string.sqlite_tab_data
        SqliteInspectorTab.SCHEMA -> R.string.sqlite_tab_schema
        SqliteInspectorTab.SQL_RUNNER -> R.string.sqlite_tab_sql
    }

@get:StringRes
val SqliteObjectType.labelRes: Int
    get() = when (this) {
        SqliteObjectType.TABLE -> R.string.sqlite_obj_tables
        SqliteObjectType.VIEW -> R.string.sqlite_obj_views
        SqliteObjectType.INDEX -> R.string.sqlite_obj_indices
    }

@get:StringRes
val SqliteExportFormat.labelRes: Int
    get() = when (this) {
        SqliteExportFormat.CSV -> R.string.sqlite_export_csv
        SqliteExportFormat.JSON -> R.string.sqlite_export_json
        SqliteExportFormat.SQL_DUMP -> R.string.conversion_target_sql_dump
    }

@get:StringRes
val LocalAiStudioTool.titleRes: Int
    get() = when (this) {
        LocalAiStudioTool.BACKGROUND_REMOVER -> R.string.explorer_local_ai_bg_remover
        LocalAiStudioTool.MAGIC_ERASER -> R.string.explorer_local_ai_magic_eraser
        LocalAiStudioTool.UPSCALER_AND_FACE -> R.string.explorer_local_ai_upscale_face
        LocalAiStudioTool.OFFLINE_OCR -> R.string.explorer_local_ai_ocr
        LocalAiStudioTool.AUTO_TAGGER -> R.string.explorer_local_ai_auto_tagger
    }

@get:StringRes
val ActivityHubTab.titleRes: Int
    get() = when (this) {
        ActivityHubTab.ACTIVE_QUEUED -> R.string.activity_tab_active
        ActivityHubTab.HISTORY_RERUN -> R.string.activity_tab_history
        ActivityHubTab.SERVICE_LIMITS -> R.string.activity_tab_limits
    }

@get:StringRes
val HistoryCategoryFilter.labelRes: Int
    get() = when (this) {
        HistoryCategoryFilter.ALL -> R.string.activity_filter_all
        HistoryCategoryFilter.EDITS_ARCHIVES -> R.string.activity_filter_edits_archives
        HistoryCategoryFilter.AI_PASSES -> R.string.activity_filter_ai_passes
        HistoryCategoryFilter.TRANSFERS_SYNC -> R.string.activity_filter_transfers_sync
    }

@get:StringRes
val ActivityCategory.labelRes: Int
    get() = when (this) {
        ActivityCategory.MEDIA_EDIT -> R.string.activity_cat_media_edit
        ActivityCategory.ARCHIVE -> R.string.activity_cat_archive
        ActivityCategory.LOCAL_AI -> R.string.activity_cat_local_ai
        ActivityCategory.REMOTE_TRANSFER -> R.string.activity_cat_remote_transfer
        ActivityCategory.SYNC -> R.string.activity_cat_sync
    }

@get:StringRes
val BatchJobStatus.labelRes: Int
    get() = when (this) {
        BatchJobStatus.QUEUED -> R.string.queue_status_queued
        BatchJobStatus.RUNNING -> R.string.queue_status_running
        BatchJobStatus.PAUSED -> R.string.queue_status_paused
        BatchJobStatus.SUCCEEDED -> R.string.queue_status_succeeded
        BatchJobStatus.PARTIAL_SUCCESS -> R.string.queue_status_partial
        BatchJobStatus.FAILED -> R.string.queue_status_failed
        BatchJobStatus.CANCELLED -> R.string.queue_status_cancelled
    }

@get:StringRes
val JobPriority.labelRes: Int
    get() = when (this) {
        JobPriority.INTERACTIVE -> R.string.queue_priority_interactive
        JobPriority.HIGH -> R.string.queue_priority_high
        JobPriority.NORMAL -> R.string.queue_priority_normal
        JobPriority.LOW_BACKGROUND -> R.string.queue_priority_background
    }

@get:StringRes
val ResourceLane.shortTitleRes: Int
    get() = when (this) {
        ResourceLane.NETWORK_TRANSFER -> R.string.queue_lane_network
        ResourceLane.DISK_ARCHIVE_IO -> R.string.queue_lane_disk_archive
        ResourceLane.REMOTE_AI -> R.string.queue_lane_remote_ai
        ResourceLane.HEAVY_LOCAL_COMPUTE -> R.string.queue_lane_local_compute
    }

@get:StringRes
val RemoteTransferDirection.labelRes: Int
    get() = when (this) {
        RemoteTransferDirection.UPLOAD -> R.string.transfer_dir_upload
        RemoteTransferDirection.DOWNLOAD -> R.string.transfer_dir_download
        RemoteTransferDirection.SYNC -> R.string.transfer_dir_sync
    }

@get:StringRes
val RemoteTransferStatus.labelRes: Int
    get() = when (this) {
        RemoteTransferStatus.QUEUED -> R.string.transfer_status_queued
        RemoteTransferStatus.RUNNING -> R.string.transfer_status_running
        RemoteTransferStatus.PAUSED -> R.string.transfer_status_paused
        RemoteTransferStatus.WAITING_FOR_WIFI -> R.string.transfer_status_waiting_wifi
        RemoteTransferStatus.WAITING_FOR_SERVER -> R.string.transfer_status_waiting_server
        RemoteTransferStatus.DEFERRED_FOR_TIER_1 -> R.string.transfer_status_waiting_local_wifi
        RemoteTransferStatus.SUCCEEDED -> R.string.transfer_status_succeeded
        RemoteTransferStatus.FAILED -> R.string.transfer_status_failed
        RemoteTransferStatus.CANCELLED -> R.string.transfer_status_cancelled
    }

@get:StringRes
val ImmichBrowserTab.titleRes: Int
    get() = when (this) {
        ImmichBrowserTab.TIMELINE -> R.string.immich_tab_timeline
        ImmichBrowserTab.ALBUMS -> R.string.immich_tab_albums
        ImmichBrowserTab.FAVORITES -> R.string.immich_tab_favorites
        ImmichBrowserTab.SEARCH -> R.string.immich_tab_search
    }

@get:StringRes
val ImmichAssetType.labelRes: Int
    get() = when (this) {
        ImmichAssetType.IMAGE -> R.string.immich_asset_photo
        ImmichAssetType.VIDEO -> R.string.immich_asset_video
        ImmichAssetType.AUDIO -> R.string.immich_asset_audio
        ImmichAssetType.OTHER -> R.string.immich_asset_other
    }

@get:StringRes
val ImmichEditorTarget.labelRes: Int
    get() = when (this) {
        ImmichEditorTarget.MEDIA_STUDIO -> R.string.immich_editor_media_studio
        ImmichEditorTarget.LAYER_PHOTO_STUDIO -> R.string.immich_editor_layer_photo
        ImmichEditorTarget.BATCH_IMAGE_STUDIO -> R.string.immich_editor_batch_image
        ImmichEditorTarget.AI_ENHANCER_STUDIO -> R.string.immich_editor_ai_enhancer
        ImmichEditorTarget.IOPAINT_STUDIO -> R.string.immich_editor_iopaint
        ImmichEditorTarget.VISION_AI_STUDIO -> R.string.immich_editor_vision_ai
        ImmichEditorTarget.WORKFLOW_BUILDER -> R.string.immich_editor_workflow
        ImmichEditorTarget.INSPECTOR -> R.string.immich_editor_inspector
        ImmichEditorTarget.LOCAL_AI_BG_REMOVER -> R.string.immich_editor_local_bg_remover
        ImmichEditorTarget.LOCAL_AI_MAGIC_ERASER -> R.string.immich_editor_local_magic_eraser
        ImmichEditorTarget.LOCAL_AI_UPSCALER_FACE -> R.string.immich_editor_local_upscale_face
        ImmichEditorTarget.LOCAL_AI_OCR -> R.string.immich_editor_local_ocr
        ImmichEditorTarget.LOCAL_AI_AUTO_TAGGER -> R.string.immich_editor_local_auto_tagger
    }

@get:StringRes
val FolderSyncMode.labelRes: Int
    get() = when (this) {
        FolderSyncMode.TWO_WAY -> R.string.sync_mode_two_way_label
        FolderSyncMode.UPLOAD_ONLY -> R.string.sync_mode_upload_only_label
        FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> R.string.sync_mode_upload_offload_label
        FolderSyncMode.UPLOAD_MIRROR -> R.string.sync_mode_upload_mirror_label
        FolderSyncMode.DOWNLOAD_ONLY -> R.string.sync_mode_download_only_label
        FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> R.string.sync_mode_download_offload_label
        FolderSyncMode.DOWNLOAD_MIRROR -> R.string.sync_mode_download_mirror_label
    }

@get:StringRes
val FolderSyncMode.shortBadgeRes: Int
    get() = when (this) {
        FolderSyncMode.TWO_WAY -> R.string.sync_mode_two_way_badge
        FolderSyncMode.UPLOAD_ONLY -> R.string.sync_mode_upload_only_badge
        FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> R.string.sync_mode_upload_offload_badge
        FolderSyncMode.UPLOAD_MIRROR -> R.string.sync_mode_upload_mirror_badge
        FolderSyncMode.DOWNLOAD_ONLY -> R.string.sync_mode_download_only_badge
        FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> R.string.sync_mode_download_offload_badge
        FolderSyncMode.DOWNLOAD_MIRROR -> R.string.sync_mode_download_mirror_badge
    }

@get:StringRes
val FolderSyncMode.subtitleRes: Int
    get() = when (this) {
        FolderSyncMode.TWO_WAY -> R.string.sync_mode_two_way_sub
        FolderSyncMode.UPLOAD_ONLY -> R.string.sync_mode_upload_only_sub
        FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> R.string.sync_mode_upload_offload_sub
        FolderSyncMode.UPLOAD_MIRROR -> R.string.sync_mode_upload_mirror_sub
        FolderSyncMode.DOWNLOAD_ONLY -> R.string.sync_mode_download_only_sub
        FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> R.string.sync_mode_download_offload_sub
        FolderSyncMode.DOWNLOAD_MIRROR -> R.string.sync_mode_download_mirror_sub
    }

@get:StringRes
val SyncConflictPolicy.labelRes: Int
    get() = when (this) {
        SyncConflictPolicy.KEEP_BOTH -> R.string.sync_conflict_keep_both_label
        SyncConflictPolicy.PREFER_NEWER -> R.string.sync_conflict_prefer_newer_label
        SyncConflictPolicy.PREFER_LARGER -> R.string.sync_conflict_prefer_larger_label
        SyncConflictPolicy.PREFER_LOCAL -> R.string.sync_conflict_prefer_local_label
        SyncConflictPolicy.PREFER_REMOTE -> R.string.sync_conflict_prefer_remote_label
        SyncConflictPolicy.SKIP_AND_FLAG -> R.string.sync_conflict_skip_flag_label
    }

@get:StringRes
val SyncConflictPolicy.subtitleRes: Int
    get() = when (this) {
        SyncConflictPolicy.KEEP_BOTH -> R.string.sync_conflict_keep_both_sub
        SyncConflictPolicy.PREFER_NEWER -> R.string.sync_conflict_prefer_newer_sub
        SyncConflictPolicy.PREFER_LARGER -> R.string.sync_conflict_prefer_larger_sub
        SyncConflictPolicy.PREFER_LOCAL -> R.string.sync_conflict_prefer_local_sub
        SyncConflictPolicy.PREFER_REMOTE -> R.string.sync_conflict_prefer_remote_sub
        SyncConflictPolicy.SKIP_AND_FLAG -> R.string.sync_conflict_skip_flag_sub
    }

@get:StringRes
val HiddenDotfileSyncRule.labelRes: Int
    get() = when (this) {
        HiddenDotfileSyncRule.EXCLUDE_DOTFILES -> R.string.sync_dotfile_exclude_label
        HiddenDotfileSyncRule.INCLUDE_DOTFILES -> R.string.sync_dotfile_include_label
    }

@get:StringRes
val HiddenDotfileSyncRule.subtitleRes: Int
    get() = when (this) {
        HiddenDotfileSyncRule.EXCLUDE_DOTFILES -> R.string.sync_dotfile_exclude_sub
        HiddenDotfileSyncRule.INCLUDE_DOTFILES -> R.string.sync_dotfile_include_sub
    }

@get:StringRes
val NomediaSyncRule.labelRes: Int
    get() = when (this) {
        NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS -> R.string.sync_nomedia_exclude_label
        NomediaSyncRule.SYNC_NOMEDIA_TIER1_ONLY -> R.string.sync_nomedia_local_wifi_label
        NomediaSyncRule.INCLUDE_NOMEDIA_IF_PERMITTED -> R.string.sync_nomedia_guarded_label
    }

@get:StringRes
val NomediaSyncRule.subtitleRes: Int
    get() = when (this) {
        NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS -> R.string.sync_nomedia_exclude_sub
        NomediaSyncRule.SYNC_NOMEDIA_TIER1_ONLY -> R.string.sync_nomedia_local_wifi_sub
        NomediaSyncRule.INCLUDE_NOMEDIA_IF_PERMITTED -> R.string.sync_nomedia_guarded_sub
    }

@get:StringRes
val FolderSyncRunStatus.labelRes: Int
    get() = when (this) {
        FolderSyncRunStatus.IDLE -> R.string.sync_run_status_idle
        FolderSyncRunStatus.RUNNING -> R.string.sync_run_status_running
        FolderSyncRunStatus.SUCCEEDED -> R.string.sync_run_status_succeeded
        FolderSyncRunStatus.PARTIAL -> R.string.sync_run_status_partial
        FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED -> R.string.sync_run_status_breaker
        FolderSyncRunStatus.CONFLICTS_FLAGGED -> R.string.sync_run_status_conflicts
        FolderSyncRunStatus.DEFERRED_TIER1 -> R.string.sync_run_status_waiting_local_wifi
        FolderSyncRunStatus.WAITING_WIFI -> R.string.sync_run_status_waiting_wifi
        FolderSyncRunStatus.CHECKPOINTED -> R.string.sync_run_status_checkpointed
        FolderSyncRunStatus.FAILED -> R.string.sync_run_status_failed
    }

@get:StringRes
val SyncActionType.labelRes: Int
    get() = when (this) {
        SyncActionType.UPLOAD -> R.string.sync_action_upload
        SyncActionType.UPLOAD_AND_DELETE_LOCAL -> R.string.sync_action_upload_delete
        SyncActionType.DOWNLOAD -> R.string.sync_action_download
        SyncActionType.DOWNLOAD_AND_DELETE_REMOTE -> R.string.sync_action_download_delete
        SyncActionType.DELETE_LOCAL -> R.string.sync_action_delete_local
        SyncActionType.DELETE_REMOTE -> R.string.sync_action_delete_remote
        SyncActionType.KEEP_BOTH_CONFLICT -> R.string.sync_action_keep_both
        SyncActionType.CONFLICT_SKIPPED -> R.string.sync_action_conflict_skipped
        SyncActionType.SEED_LEDGER_ONLY -> R.string.sync_action_seed_baseline
    }

@get:StringRes
val SyncConflictKind.labelRes: Int
    get() = when (this) {
        SyncConflictKind.EDIT_EDIT -> R.string.sync_conflict_kind_edit_edit
        SyncConflictKind.LOCAL_EDIT_REMOTE_DELETE -> R.string.sync_conflict_kind_local_edit_remote_del
        SyncConflictKind.LOCAL_DELETE_REMOTE_EDIT -> R.string.sync_conflict_kind_local_del_remote_edit
        SyncConflictKind.PRE_EXISTING_DIVERGENT -> R.string.sync_conflict_kind_divergent
    }
