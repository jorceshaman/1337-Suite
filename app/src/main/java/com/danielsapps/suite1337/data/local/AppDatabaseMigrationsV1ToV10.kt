package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV1ToV10 {
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playlists` (
                    `playlistId` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `sourceFolderId` TEXT,
                    `orderedTrackUrisSerialized` TEXT NOT NULL,
                    `shuffledTrackUrisSerialized` TEXT NOT NULL,
                    `isShuffled` INTEGER NOT NULL,
                    `currentTrackIndex` INTEGER NOT NULL,
                    `currentPositionMs` INTEGER NOT NULL,
                    `repeatMode` TEXT NOT NULL,
                    `isActiveQueue` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`playlistId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlists_sourceFolderId` ON `playlists` (`sourceFolderId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlists_isActiveQueue` ON `playlists` (`isActiveQueue`)")
            db.execSQL(
                """
                INSERT OR REPLACE INTO `playlists` (
                    `playlistId`, `name`, `sourceFolderId`,
                    `orderedTrackUrisSerialized`, `shuffledTrackUrisSerialized`,
                    `isShuffled`, `currentTrackIndex`, `currentPositionMs`,
                    `repeatMode`, `isActiveQueue`, `updatedAtMs`
                )
                SELECT
                    'folder:' || `bucketId`,
                    `bucketId`,
                    `bucketId`,
                    `queueUrisSerialized`,
                    '',
                    `shuffleEnabled`,
                    `currentIndex`,
                    `currentPositionMs`,
                    `repeatMode`,
                    0,
                    `updatedAtMs`
                FROM `folder_playlists`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE IF EXISTS `folder_playlists`")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playback_progress_new` (
                    `mediaUri` TEXT NOT NULL,
                    `bucketId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `positionMs` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `playbackSpeed` REAL NOT NULL,
                    `lastPausedAtEpochMs` INTEGER NOT NULL,
                    `isAudiobookMode` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`mediaUri`)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR REPLACE INTO `playback_progress_new` (
                    `mediaUri`, `bucketId`, `title`, `positionMs`, `durationMs`,
                    `playbackSpeed`, `lastPausedAtEpochMs`, `isAudiobookMode`, `updatedAtMs`
                )
                SELECT
                    `lastUri`, `bucketId`, `lastTitle`, `positionMs`, `durationMs`,
                    `playbackSpeed`, `updatedAtMs`, 1, `updatedAtMs`
                FROM `playback_progress`
                WHERE `lastUri` IS NOT NULL AND `lastUri` != ''
                """.trimIndent()
            )
            db.execSQL("DROP TABLE IF EXISTS `playback_progress`")
            db.execSQL("ALTER TABLE `playback_progress_new` RENAME TO `playback_progress`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_progress_bucketId` ON `playback_progress` (`bucketId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_progress_updatedAtMs` ON `playback_progress` (`updatedAtMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audiobook_bookmarks` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `mediaUri` TEXT NOT NULL,
                    `positionMs` INTEGER NOT NULL,
                    `label` TEXT NOT NULL,
                    `chapterTitle` TEXT,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobook_bookmarks_mediaUri` ON `audiobook_bookmarks` (`mediaUri`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobook_bookmarks_positionMs` ON `audiobook_bookmarks` (`positionMs`)")
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `media_tags` ADD COLUMN `modelId` TEXT")
        }
    }

    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `activity_history` (
                    `id` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `serviceId` TEXT,
                    `engineOrTierLabel` TEXT,
                    `primaryOutputUri` TEXT,
                    `allOutputUrisSerialized` TEXT NOT NULL,
                    `rerunType` TEXT NOT NULL,
                    `rerunPayload` TEXT NOT NULL,
                    `bytesProcessed` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `errorMessage` TEXT,
                    `completedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_history_completedAtMs` ON `activity_history` (`completedAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_history_category` ON `activity_history` (`category`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `remote_transfer_tasks` (
                    `id` TEXT NOT NULL,
                    `workRequestId` TEXT,
                    `serviceId` TEXT NOT NULL,
                    `direction` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `localUriOrPath` TEXT NOT NULL,
                    `remotePath` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `bytesTransferred` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `statusDetail` TEXT,
                    `activeTierLabel` TEXT,
                    `allowCellularOverride` INTEGER NOT NULL,
                    `isAutoUpload` INTEGER NOT NULL,
                    `resumableSessionUri` TEXT,
                    `resumableSessionCreatedAtMs` INTEGER NOT NULL,
                    `sha1Hex` TEXT,
                    `attemptCount` INTEGER NOT NULL,
                    `outputUriString` TEXT,
                    `errorMessage` TEXT,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_status` ON `remote_transfer_tasks` (`status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_serviceId` ON `remote_transfer_tasks` (`serviceId`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_createdAtMs` ON `remote_transfer_tasks` (`createdAtMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `service_usage_entries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serviceId` TEXT NOT NULL,
                    `uploadedBytes` INTEGER NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `requestCount` INTEGER NOT NULL,
                    `tokenCount` INTEGER NOT NULL,
                    `timestampMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_service_usage_entries_serviceId_timestampMs` ON `service_usage_entries` (`serviceId`, `timestampMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `service_quota_cache` (
                    `serviceId` TEXT NOT NULL,
                    `usedBytes` INTEGER,
                    `totalBytes` INTEGER,
                    `availableBytes` INTEGER,
                    `note` TEXT,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serviceId`)
                )
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `fgs_runtime_sessions` (
                    `sessionId` TEXT NOT NULL,
                    `fgsType` TEXT NOT NULL,
                    `sourceTag` TEXT NOT NULL,
                    `startedAtMs` INTEGER NOT NULL,
                    `endedAtMs` INTEGER,
                    PRIMARY KEY(`sessionId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_fgs_runtime_sessions_fgsType_startedAtMs` ON `fgs_runtime_sessions` (`fgsType`, `startedAtMs`)")
        }
    }

    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `folder_sync_profiles` (
                    `profileId` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `isEnabled` INTEGER NOT NULL,
                    `localMountId` TEXT NOT NULL,
                    `localPath` TEXT NOT NULL,
                    `remoteProviderId` TEXT NOT NULL,
                    `remoteServiceId` TEXT,
                    `remotePath` TEXT NOT NULL,
                    `syncMode` TEXT NOT NULL,
                    `conflictPolicy` TEXT NOT NULL,
                    `includeGlobsRaw` TEXT NOT NULL,
                    `excludeGlobsRaw` TEXT NOT NULL,
                    `includeRegex` TEXT NOT NULL,
                    `excludeRegex` TEXT NOT NULL,
                    `minSizeBytes` INTEGER NOT NULL,
                    `maxSizeBytes` INTEGER NOT NULL,
                    `hiddenDotfileRule` TEXT NOT NULL,
                    `nomediaRule` TEXT NOT NULL,
                    `authorizeProtectedVaultFolders` INTEGER NOT NULL,
                    `useRecycleBinForLocalDeletes` INTEGER NOT NULL,
                    `circuitBreakerEnabled` INTEGER NOT NULL,
                    `circuitBreakerMaxDeletePercent` INTEGER NOT NULL,
                    `circuitBreakerMaxDeleteCount` INTEGER NOT NULL,
                    `scheduleIntervalMinutes` INTEGER NOT NULL,
                    `allowMobileData` INTEGER NOT NULL,
                    `tier1LanOnly` INTEGER NOT NULL,
                    `requiresCharging` INTEGER NOT NULL,
                    `requiresBatteryNotLow` INTEGER NOT NULL,
                    `lastSyncAtMs` INTEGER NOT NULL,
                    `lastSyncStatus` TEXT NOT NULL,
                    `lastSyncSummary` TEXT NOT NULL,
                    `lastUploadedCount` INTEGER NOT NULL,
                    `lastDownloadedCount` INTEGER NOT NULL,
                    `lastDeletedCount` INTEGER NOT NULL,
                    `lastConflictCount` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`profileId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_sync_profiles_isEnabled` ON `folder_sync_profiles` (`isEnabled`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_sync_profiles_remoteProviderId` ON `folder_sync_profiles` (`remoteProviderId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sync_state_ledger` (
                    `profileId` TEXT NOT NULL,
                    `relativePath` TEXT NOT NULL,
                    `localMtime` INTEGER NOT NULL,
                    `localSize` INTEGER NOT NULL,
                    `remoteIdOrEtag` TEXT NOT NULL,
                    `remoteMtime` INTEGER NOT NULL,
                    `remoteSize` INTEGER NOT NULL,
                    `contentHash` TEXT,
                    `syncedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`profileId`, `relativePath`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_state_ledger_profileId` ON `sync_state_ledger` (`profileId`)")
        }
    }

    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `service_usage_entries` ADD COLUMN `promptTokens` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `service_usage_entries` ADD COLUMN `outputTokens` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `service_usage_entries` ADD COLUMN `imageCallCount` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `service_usage_entries` ADD COLUMN `modelName` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `service_usage_entries` ADD COLUMN `operationType` TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE `media_metadata_cache` ADD COLUMN `aiCaption` TEXT")
            db.execSQL("ALTER TABLE `media_metadata_cache` ADD COLUMN `aiOcrText` TEXT")
        }
    }

    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP INDEX IF EXISTS `index_media_tags_uri`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_tags_source_uri` ON `media_tags` (`source`, `uri`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_tags_createdAtMs` ON `media_tags` (`createdAtMs`)")

            db.execSQL("DROP INDEX IF EXISTS `index_media_metadata_cache_cameraMake`")
            db.execSQL("DROP INDEX IF EXISTS `index_media_metadata_cache_cameraModel`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_metadata_cache_dateTakenMs` ON `media_metadata_cache` (`dateTakenMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_metadata_cache_placeLabel` ON `media_metadata_cache` (`placeLabel`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_metadata_cache_lastModifiedSec` ON `media_metadata_cache` (`lastModifiedSec`)")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_progress_bucketId_updatedAtMs` ON `playback_progress` (`bucketId`, `updatedAtMs`)")
            db.execSQL("DROP INDEX IF EXISTS `index_audiobook_bookmarks_mediaUri`")
            db.execSQL("DROP INDEX IF EXISTS `index_audiobook_bookmarks_positionMs`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_audiobook_bookmarks_mediaUri_positionMs` ON `audiobook_bookmarks` (`mediaUri`, `positionMs`)")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlists_isActiveQueue_updatedAtMs` ON `playlists` (`isActiveQueue`, `updatedAtMs`)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playlist_tracks` (
                    `playlistId` TEXT NOT NULL,
                    `orderIndex` INTEGER NOT NULL,
                    `shuffleIndex` INTEGER NOT NULL,
                    `trackUri` TEXT NOT NULL,
                    PRIMARY KEY(`playlistId`, `orderIndex`),
                    FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`playlistId`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_tracks_playlistId_shuffleIndex` ON `playlist_tracks` (`playlistId`, `shuffleIndex`)")
            val playlistIds = mutableListOf<String>()
            db.query("SELECT `playlistId` FROM `playlists`").use { idCursor ->
                while (idCursor.moveToNext()) {
                    idCursor.getString(0)?.let { playlistIds += it }
                }
            }
            val stmt = db.compileStatement(
                "INSERT OR REPLACE INTO `playlist_tracks` (`playlistId`, `orderIndex`, `shuffleIndex`, `trackUri`) VALUES (?, ?, ?, ?)"
            )
            try {
                for (pid in playlistIds) {
                    val orderedRaw = AppDatabaseMigrationsV10ToV16.readLargePlaylistColumn(db, pid, "orderedTrackUrisSerialized")
                    val shuffledRaw = AppDatabaseMigrationsV10ToV16.readLargePlaylistColumn(db, pid, "shuffledTrackUrisSerialized")
                    val ordered = orderedRaw.split('\n').filter { it.isNotBlank() }
                    val shuffled = shuffledRaw.split('\n').filter { it.isNotBlank() }
                    val shufflePosByUri = HashMap<String, Int>(shuffled.size * 2)
                    shuffled.forEachIndexed { idx, uri -> shufflePosByUri.putIfAbsent(uri, idx) }
                    ordered.forEachIndexed { orderIdx, uri ->
                        stmt.clearBindings()
                        stmt.bindString(1, pid)
                        stmt.bindLong(2, orderIdx.toLong())
                        stmt.bindLong(3, (shufflePosByUri[uri] ?: orderIdx).toLong())
                        stmt.bindString(4, uri)
                        stmt.executeInsert()
                    }
                }
            } finally {
                stmt.close()
            }
            db.execSQL("UPDATE `playlists` SET `orderedTrackUrisSerialized` = '', `shuffledTrackUrisSerialized` = ''")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_history_category_completedAtMs` ON `activity_history` (`category`, `completedAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_history_serviceId_completedAtMs` ON `activity_history` (`serviceId`, `completedAtMs`)")

            db.execSQL("ALTER TABLE `remote_transfer_tasks` ADD COLUMN `priority` INTEGER NOT NULL DEFAULT 100")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_status_priority_totalBytes_createdAtMs` " +
                    "ON `remote_transfer_tasks` (`status`, `priority`, `totalBytes`, `createdAtMs`)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_serviceId_sha1Hex` ON `remote_transfer_tasks` (`serviceId`, `sha1Hex`)")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_service_usage_entries_timestampMs` ON `service_usage_entries` (`timestampMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_fgs_runtime_sessions_endedAtMs_startedAtMs` ON `fgs_runtime_sessions` (`endedAtMs`, `startedAtMs`)")

            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_sync_profiles_isEnabled_scheduleIntervalMinutes_createdAtMs` ON `folder_sync_profiles` (`isEnabled`, `scheduleIntervalMinutes`, `createdAtMs`)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `sync_state_ledger_new` (
                    `profileId` TEXT NOT NULL,
                    `relativePath` TEXT NOT NULL,
                    `localMtime` INTEGER NOT NULL,
                    `localSize` INTEGER NOT NULL,
                    `remoteIdOrEtag` TEXT NOT NULL,
                    `remoteMtime` INTEGER NOT NULL,
                    `remoteSize` INTEGER NOT NULL,
                    `contentHash` TEXT,
                    `syncedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`profileId`, `relativePath`),
                    FOREIGN KEY(`profileId`) REFERENCES `folder_sync_profiles`(`profileId`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR REPLACE INTO `sync_state_ledger_new` (
                    `profileId`, `relativePath`, `localMtime`, `localSize`,
                    `remoteIdOrEtag`, `remoteMtime`, `remoteSize`, `contentHash`, `syncedAtMs`
                )
                SELECT
                    l.`profileId`, l.`relativePath`, l.`localMtime`, l.`localSize`,
                    l.`remoteIdOrEtag`, l.`remoteMtime`, l.`remoteSize`, l.`contentHash`, l.`syncedAtMs`
                FROM `sync_state_ledger` l
                INNER JOIN `folder_sync_profiles` p ON p.`profileId` = l.`profileId`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE IF EXISTS `sync_state_ledger`")
            db.execSQL("ALTER TABLE `sync_state_ledger_new` RENAME TO `sync_state_ledger`")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_state_ledger_profileId_contentHash` ON `sync_state_ledger` (`profileId`, `contentHash`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `favorite_media` (
                    `uri` TEXT NOT NULL,
                    `addedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`uri`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_favorite_media_addedAtMs` ON `favorite_media` (`addedAtMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `batch_jobs` (
                    `id` TEXT NOT NULL,
                    `workRequestId` TEXT,
                    `jobKind` TEXT NOT NULL,
                    `lane` TEXT NOT NULL,
                    `priority` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `serializedJobPayload` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `progressPercent` INTEGER NOT NULL,
                    `statusDetail` TEXT,
                    `engineName` TEXT,
                    `wasRemuxed` INTEGER NOT NULL,
                    `primaryOutputUri` TEXT,
                    `outputUrisPayload` TEXT NOT NULL,
                    `errorMessage` TEXT,
                    `technicalDetails` TEXT,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_batch_jobs_status_priority_createdAtMs` ON `batch_jobs` (`status`, `priority`, `createdAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_batch_jobs_lane_status_priority_createdAtMs` ON `batch_jobs` (`lane`, `status`, `priority`, `createdAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_batch_jobs_updatedAtMs` ON `batch_jobs` (`updatedAtMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `batch_job_items` (
                    `batchId` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `itemOrder` INTEGER NOT NULL,
                    `displayName` TEXT NOT NULL,
                    `serializedItemJob` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `progressPercent` INTEGER NOT NULL,
                    `outputUri` TEXT,
                    `allOutputsSerialized` TEXT NOT NULL,
                    `wasRemuxed` INTEGER NOT NULL,
                    `warningMessage` TEXT,
                    `errorReason` TEXT,
                    `technicalDetails` TEXT,
                    `engineName` TEXT,
                    PRIMARY KEY(`batchId`, `itemOrder`),
                    FOREIGN KEY(`batchId`) REFERENCES `batch_jobs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_batch_job_items_batchId_status` ON `batch_job_items` (`batchId`, `status`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_batch_job_items_batchId_itemId` ON `batch_job_items` (`batchId`, `itemId`)")
        }
    }

    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_updatedAtMs` " +
                    "ON `remote_transfer_tasks` (`updatedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_remote_transfer_tasks_status_updatedAtMs` " +
                    "ON `remote_transfer_tasks` (`status`, `updatedAtMs`)"
            )
        }
    }

    val MIGRATION_8_9: Migration = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `music_tracks` (
                    `trackUri` TEXT NOT NULL,
                    `mediaStoreId` INTEGER,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `albumArtist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `albumId` INTEGER,
                    `albumArtUri` TEXT,
                    `trackNumber` INTEGER NOT NULL,
                    `discNumber` INTEGER NOT NULL,
                    `year` INTEGER NOT NULL,
                    `genre` TEXT NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `bitrateKbps` INTEGER NOT NULL,
                    `sampleRateHz` INTEGER NOT NULL,
                    `format` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `folderBucketId` TEXT NOT NULL,
                    `folderBucketName` TEXT NOT NULL,
                    `relativePath` TEXT NOT NULL,
                    `isHiddenNomedia` INTEGER NOT NULL,
                    `userRating` INTEGER NOT NULL,
                    `isFavorite` INTEGER NOT NULL,
                    `playCount` INTEGER NOT NULL,
                    `skipCount` INTEGER NOT NULL,
                    `lastPlayedAtMs` INTEGER NOT NULL,
                    `dateAddedMs` INTEGER NOT NULL,
                    `dateModifiedMs` INTEGER NOT NULL,
                    `replayGainTrackDb` REAL,
                    `replayGainAlbumDb` REAL,
                    `sourceType` TEXT NOT NULL,
                    PRIMARY KEY(`trackUri`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_sourceType_folderBucketId_isHiddenNomedia` ON `music_tracks` (`sourceType`, `folderBucketId`, `isHiddenNomedia`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_artist_album_discNumber_trackNumber` ON `music_tracks` (`artist`, `album`, `discNumber`, `trackNumber`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_albumArtist_album_discNumber_trackNumber` ON `music_tracks` (`albumArtist`, `album`, `discNumber`, `trackNumber`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_genre_artist_album` ON `music_tracks` (`genre`, `artist`, `album`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_year_artist_album` ON `music_tracks` (`year`, `artist`, `album`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_playCount_lastPlayedAtMs` ON `music_tracks` (`playCount`, `lastPlayedAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_lastPlayedAtMs` ON `music_tracks` (`lastPlayedAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_dateAddedMs` ON `music_tracks` (`dateAddedMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_isFavorite_userRating` ON `music_tracks` (`isFavorite`, `userRating`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_music_tracks_format_bitrateKbps` ON `music_tracks` (`format`, `bitrateKbps`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `smart_playlists` (
                    `playlistId` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `specJson` TEXT NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`playlistId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_smart_playlists_updatedAtMs` ON `smart_playlists` (`updatedAtMs`)")
        }
    }

    val MIGRATION_9_10: Migration = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `navidrome_pending_actions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `actionType` TEXT NOT NULL,
                    `targetType` TEXT NOT NULL,
                    `targetId` TEXT NOT NULL,
                    `rating` INTEGER NOT NULL,
                    `eventTimestampMs` INTEGER NOT NULL,
                    `playedDurationMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_pending_actions_serverId_createdAtMs` ON `navidrome_pending_actions` (`serverId`, `createdAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_pending_actions_serverId_targetType_targetId` ON `navidrome_pending_actions` (`serverId`, `targetType`, `targetId`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `navidrome_pinned_tracks` (
                    `serverId` TEXT NOT NULL,
                    `songId` TEXT NOT NULL,
                    `trackUri` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `localFilePath` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `format` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `pinnedAtMs` INTEGER NOT NULL,
                    `lastAccessedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `songId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_pinned_tracks_serverId_lastAccessedAtMs` ON `navidrome_pinned_tracks` (`serverId`, `lastAccessedAtMs`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_pinned_tracks_trackUri` ON `navidrome_pinned_tracks` (`trackUri`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `navidrome_album_sync_state` (
                    `serverId` TEXT NOT NULL,
                    `albumId` TEXT NOT NULL,
                    `fingerprint` TEXT NOT NULL,
                    `songCount` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `albumId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_album_sync_state_serverId_updatedAtMs` ON `navidrome_album_sync_state` (`serverId`, `updatedAtMs`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `navidrome_playlists` (
                    `serverId` TEXT NOT NULL,
                    `remotePlaylistId` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `comment` TEXT NOT NULL,
                    `owner` TEXT NOT NULL,
                    `isPublic` INTEGER NOT NULL,
                    `isReadOnlySmartPlaylist` INTEGER NOT NULL,
                    `songCount` INTEGER NOT NULL,
                    `durationSec` INTEGER NOT NULL,
                    `coverArtId` TEXT,
                    `songIdsSerialized` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `remotePlaylistId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_playlists_serverId_name` ON `navidrome_playlists` (`serverId`, `name`)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `navidrome_radio_stations` (
                    `serverId` TEXT NOT NULL,
                    `stationId` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `streamUrl` TEXT NOT NULL,
                    `homePageUrl` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `stationId`)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_navidrome_radio_stations_serverId_name` ON `navidrome_radio_stations` (`serverId`, `name`)")
        }
    }
}
