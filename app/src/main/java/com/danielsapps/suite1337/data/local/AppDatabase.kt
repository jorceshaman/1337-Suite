package com.danielsapps.suite1337.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

@Database(
    entities = [
        MediaTagEntity::class,
        FolderTagOverrideEntity::class,
        MediaMetadataCacheEntity::class,
        PlaybackProgressEntity::class,
        AudiobookBookmarkEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        ActivityHistoryEntity::class,
        RemoteTransferEntity::class,
        ResumableTransferEntity::class,
        ServiceUsageEntryEntity::class,
        ServiceQuotaCacheEntity::class,
        FgsRuntimeSessionEntity::class,
        SyncProfileEntity::class,
        SyncStateLedgerEntity::class,
        FavoriteMediaEntity::class,
        BatchJobEntity::class,
        BatchJobItemEntity::class,
        MusicTrackEntity::class,
        SmartPlaylistEntity::class,
        NavidromePendingActionEntity::class,
        NavidromePinnedTrackEntity::class,
        NavidromeAlbumSyncStateEntity::class,
        NavidromePlaylistEntity::class,
        NavidromeRadioStationEntity::class,
        NextcloudChunkSessionEntity::class,
        NextcloudNoteCacheEntity::class,
        NextcloudPendingNoteSaveEntity::class,
        JellyfinPendingSyncEntity::class,
        JellyfinPinnedItemEntity::class,
        AudiobookshelfPendingSyncEntity::class,
        AudiobookshelfPinnedBookEntity::class,
        PodcastShowEntity::class,
        PodcastEpisodeEntity::class,
        PodcastPendingSyncActionEntity::class,
        PlaybackSessionLogEntity::class,
        ListenBrainzPendingScrobbleEntity::class,
        ExplorerRenameBatchEntity::class,
        ExplorerRenameItemEntity::class,
        FolderCategoryOverrideEntity::class,
        FolderVisibilityRuleEntity::class,
        RadioStationEntity::class,
        RadioSongHistoryEntity::class,
        RadioAlarmEntity::class,
        RadioScheduleEntity::class,
        AudiobookBookTimelineEntity::class,
        AudiobookCharacterNoteEntity::class,
        IncludedNetworkGalleryFolderEntity::class,
        AudiobookCompanionLinkEntity::class,
        ReadAlongAnchorEntity::class,
        ReadAlongChapterCheckpointEntity::class,
        PdfOcrPageCacheEntity::class,
        MediaClipEmbeddingEntity::class,
        VideoTranscriptIndexEntity::class,
        PackagePermissionSnapshotEntity::class,
        PermissionWatcherEventEntity::class,
        StorageFreeSnapshotEntity::class
    ],
    version = 27,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun mediaTagDao(): MediaTagDao
    abstract fun folderTagDao(): FolderTagDao
    abstract fun mediaMetadataCacheDao(): MediaMetadataCacheDao
    abstract fun playbackProgressDao(): PlaybackProgressDao
    abstract fun audiobookBookmarkDao(): AudiobookBookmarkDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun activityHistoryDao(): ActivityHistoryDao
    abstract fun remoteTransferDao(): RemoteTransferDao
    abstract fun resumableTransferDao(): ResumableTransferDao
    abstract fun serviceUsageDao(): ServiceUsageDao
    abstract fun folderSyncDao(): FolderSyncDao
    abstract fun favoriteMediaDao(): FavoriteMediaDao
    abstract fun batchJobDao(): BatchJobDao
    abstract fun musicLibraryDao(): MusicLibraryDao
    abstract fun navidromeDao(): NavidromeDao
    abstract fun nextcloudDao(): NextcloudDao
    abstract fun jellyfinDao(): JellyfinDao
    abstract fun audiobookshelfDao(): AudiobookshelfDao
    abstract fun podcastDao(): PodcastDao
    abstract fun playbackSessionLogDao(): PlaybackSessionLogDao
    abstract fun explorerRenameHistoryDao(): ExplorerRenameHistoryDao
    abstract fun folderRulesDao(): FolderRulesDao
    abstract fun internetRadioDao(): InternetRadioDao
    abstract fun audiobookDao(): AudiobookDao
    abstract fun includedNetworkGalleryFolderDao(): IncludedNetworkGalleryFolderDao
    abstract fun readAlongDao(): ReadAlongDao
    abstract fun pdfOcrPageCacheDao(): PdfOcrPageCacheDao
    abstract fun mediaClipEmbeddingDao(): MediaClipEmbeddingDao
    abstract fun videoTranscriptIndexDao(): VideoTranscriptIndexDao
    abstract fun permissionWatcherDao(): PermissionWatcherDao
    abstract fun storageSnapshotDao(): StorageSnapshotDao

    companion object {
        const val DB_NAME = "video_editor_offline_gallery.db"

        val MIGRATION_1_2: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_1_2
        val MIGRATION_2_3: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_2_3
        val MIGRATION_3_4: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_3_4
        val MIGRATION_4_5: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_4_5
        val MIGRATION_5_6: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_5_6
        val MIGRATION_6_7: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_6_7
        val MIGRATION_7_8: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_7_8
        val MIGRATION_8_9: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_8_9
        val MIGRATION_9_10: Migration = AppDatabaseMigrationsV1ToV10.MIGRATION_9_10
        val MIGRATION_10_11: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_10_11
        val MIGRATION_11_12: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_11_12
        val MIGRATION_12_13: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_12_13
        val MIGRATION_13_14: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_13_14
        val MIGRATION_14_15: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_14_15
        val MIGRATION_15_16: Migration = AppDatabaseMigrationsV10ToV16.MIGRATION_15_16
        val MIGRATION_16_17: Migration = AppDatabaseMigrationsV16ToV17.MIGRATION_16_17
        val MIGRATION_17_18: Migration = AppDatabaseMigrationsV17ToV18.MIGRATION_17_18
        val MIGRATION_18_19: Migration = AppDatabaseMigrationsV18ToV19.MIGRATION_18_19
        val MIGRATION_19_20: Migration = AppDatabaseMigrationsV19ToV20.MIGRATION_19_20
        val MIGRATION_20_21: Migration = AppDatabaseMigrationsV20ToV21.MIGRATION_20_21
        val MIGRATION_21_22: Migration = AppDatabaseMigrationsV21ToV22.MIGRATION_21_22
        val MIGRATION_22_23: Migration = AppDatabaseMigrationsV22ToV23.MIGRATION_22_23
        val MIGRATION_23_24: Migration = AppDatabaseMigrationsV23ToV24.MIGRATION_23_24
        val MIGRATION_24_25: Migration = AppDatabaseMigrationsV24ToV25.MIGRATION_24_25
        val MIGRATION_25_26: Migration = AppDatabaseMigrationsV25ToV26.MIGRATION_25_26
        val MIGRATION_26_27: Migration = AppDatabaseMigrationsV26ToV27.MIGRATION_26_27

        fun create(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                DB_NAME
            )
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                    MIGRATION_23_24,
                    MIGRATION_24_25,
                    MIGRATION_25_26,
                    MIGRATION_26_27
                )
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
        }
    }
}
