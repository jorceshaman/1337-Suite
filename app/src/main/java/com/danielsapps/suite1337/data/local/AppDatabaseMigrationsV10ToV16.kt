package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV10ToV16 {
    val MIGRATION_10_11: Migration = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `nextcloud_chunk_sessions` (
                    `sessionKey` TEXT NOT NULL,
                    `transferUuid` TEXT NOT NULL,
                    `destinationPath` TEXT NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `lastModifiedMs` INTEGER NOT NULL,
                    `completedChunks` INTEGER NOT NULL,
                    `bytesUploaded` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`sessionKey`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_chunk_sessions_destinationPath` " +
                    "ON `nextcloud_chunk_sessions` (`destinationPath`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_chunk_sessions_updatedAtMs` " +
                    "ON `nextcloud_chunk_sessions` (`updatedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `nextcloud_notes_cache` (
                    `noteId` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `favorite` INTEGER NOT NULL,
                    `modifiedEpochSec` INTEGER NOT NULL,
                    `etag` TEXT NOT NULL,
                    `readonly` INTEGER NOT NULL,
                    `hasPendingOfflineSave` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`noteId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_notes_cache_category` " +
                    "ON `nextcloud_notes_cache` (`category`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_notes_cache_favorite_modifiedEpochSec` " +
                    "ON `nextcloud_notes_cache` (`favorite`, `modifiedEpochSec`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `nextcloud_notes_pending_saves` (
                    `queueId` TEXT NOT NULL,
                    `noteId` INTEGER NOT NULL,
                    `isNewNote` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `content` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `favorite` INTEGER NOT NULL,
                    `baseEtag` TEXT NOT NULL,
                    `queuedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`queueId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_notes_pending_saves_noteId` " +
                    "ON `nextcloud_notes_pending_saves` (`noteId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_nextcloud_notes_pending_saves_queuedAtMs` " +
                    "ON `nextcloud_notes_pending_saves` (`queuedAtMs`)"
            )
        }
    }

    val MIGRATION_11_12: Migration = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `jellyfin_pending_sync` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `mediaSourceId` TEXT NOT NULL,
                    `actionType` TEXT NOT NULL,
                    `positionTicks` INTEGER NOT NULL,
                    `playMethod` TEXT NOT NULL,
                    `playSessionId` TEXT NOT NULL,
                    `eventTimestampMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_jellyfin_pending_sync_serverId_createdAtMs` " +
                    "ON `jellyfin_pending_sync` (`serverId`, `createdAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_jellyfin_pending_sync_serverId_itemId_actionType` " +
                    "ON `jellyfin_pending_sync` (`serverId`, `itemId`, `actionType`)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `jellyfin_pinned_items` (
                    `serverId` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `mediaSourceId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `seriesName` TEXT NOT NULL,
                    `seasonNumber` INTEGER,
                    `episodeNumber` INTEGER,
                    `itemType` TEXT NOT NULL,
                    `overview` TEXT NOT NULL,
                    `localFilePath` TEXT NOT NULL,
                    `subtitlePathsSerialized` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `container` TEXT NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `durationTicks` INTEGER NOT NULL,
                    `resumePositionTicks` INTEGER NOT NULL,
                    `isPlayed` INTEGER NOT NULL,
                    `imageTag` TEXT,
                    `pinnedAtMs` INTEGER NOT NULL,
                    `lastAccessedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `itemId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_jellyfin_pinned_items_serverId_lastAccessedAtMs` " +
                    "ON `jellyfin_pinned_items` (`serverId`, `lastAccessedAtMs`)"
            )
        }
    }

    val MIGRATION_12_13: Migration = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `abs_pending_sync` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `sessionId` TEXT NOT NULL,
                    `actionType` TEXT NOT NULL,
                    `currentTimeMs` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `timeListenedMs` INTEGER NOT NULL,
                    `isFinished` INTEGER NOT NULL,
                    `bookmarkTimeSec` REAL NOT NULL,
                    `bookmarkTitle` TEXT NOT NULL,
                    `clientUpdatedAtMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_abs_pending_sync_serverId_createdAtMs` " +
                    "ON `abs_pending_sync` (`serverId`, `createdAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_abs_pending_sync_serverId_itemId_actionType` " +
                    "ON `abs_pending_sync` (`serverId`, `itemId`, `actionType`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `abs_pinned_books` (
                    `serverId` TEXT NOT NULL,
                    `itemId` TEXT NOT NULL,
                    `libraryId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL,
                    `authorName` TEXT NOT NULL,
                    `narratorName` TEXT NOT NULL,
                    `seriesName` TEXT NOT NULL,
                    `seriesSequence` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `sizeBytes` INTEGER NOT NULL,
                    `localDirPath` TEXT NOT NULL,
                    `tracksJson` TEXT NOT NULL,
                    `chaptersJson` TEXT NOT NULL,
                    `resumePositionMs` INTEGER NOT NULL,
                    `isFinished` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    `pinnedAtMs` INTEGER NOT NULL,
                    `lastAccessedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`serverId`, `itemId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_abs_pinned_books_serverId_lastAccessedAtMs` " +
                    "ON `abs_pinned_books` (`serverId`, `lastAccessedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `podcast_shows` (
                    `feedUrl` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `author` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `artworkUrl` TEXT NOT NULL,
                    `websiteUrl` TEXT NOT NULL,
                    `podcastGuid` TEXT NOT NULL,
                    `etag` TEXT NOT NULL,
                    `lastModifiedHeader` TEXT NOT NULL,
                    `playbackSpeed` REAL NOT NULL,
                    `skipSilence` INTEGER NOT NULL,
                    `autoDownloadNew` INTEGER NOT NULL,
                    `keepEpisodeCount` INTEGER NOT NULL,
                    `isSubscribed` INTEGER NOT NULL,
                    `subscribedAtMs` INTEGER NOT NULL,
                    `lastRefreshedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`feedUrl`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_podcast_shows_isSubscribed_title` " +
                    "ON `podcast_shows` (`isSubscribed`, `title`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `podcast_episodes` (
                    `episodeId` TEXT NOT NULL,
                    `feedUrl` TEXT NOT NULL,
                    `guid` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `author` TEXT NOT NULL,
                    `pubDateMs` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `enclosureUrl` TEXT NOT NULL,
                    `enclosureMimeType` TEXT NOT NULL,
                    `enclosureBytes` INTEGER NOT NULL,
                    `artworkUrl` TEXT NOT NULL,
                    `showNotesText` TEXT NOT NULL,
                    `seasonNumber` INTEGER,
                    `episodeNumber` INTEGER,
                    `chaptersUrl` TEXT NOT NULL,
                    `chaptersType` TEXT NOT NULL,
                    `inlineChaptersJson` TEXT NOT NULL,
                    `transcriptsJson` TEXT NOT NULL,
                    `playedPositionMs` INTEGER NOT NULL,
                    `isPlayed` INTEGER NOT NULL,
                    `lastPlayedAtMs` INTEGER NOT NULL,
                    `completedAtMs` INTEGER NOT NULL,
                    `localFilePath` TEXT NOT NULL,
                    `downloadedBytes` INTEGER NOT NULL,
                    `downloadStatus` TEXT NOT NULL,
                    PRIMARY KEY(`episodeId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_podcast_episodes_feedUrl_pubDateMs` " +
                    "ON `podcast_episodes` (`feedUrl`, `pubDateMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_podcast_episodes_pubDateMs` " +
                    "ON `podcast_episodes` (`pubDateMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_podcast_episodes_downloadStatus_isPlayed_completedAtMs` " +
                    "ON `podcast_episodes` (`downloadStatus`, `isPlayed`, `completedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `podcast_pending_sync_actions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `actionKind` TEXT NOT NULL,
                    `feedUrl` TEXT NOT NULL,
                    `episodeUrl` TEXT NOT NULL,
                    `startedSec` INTEGER NOT NULL,
                    `positionSec` INTEGER NOT NULL,
                    `totalSec` INTEGER NOT NULL,
                    `timestampEpochSec` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_podcast_pending_sync_actions_createdAtMs` " +
                    "ON `podcast_pending_sync_actions` (`createdAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `playback_session_logs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `trackUri` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `albumArtist` TEXT NOT NULL,
                    `album` TEXT NOT NULL,
                    `genre` TEXT NOT NULL,
                    `albumArtUri` TEXT,
                    `sourceType` TEXT NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `listenedMs` INTEGER NOT NULL,
                    `eventType` TEXT NOT NULL,
                    `isFirstDiscovery` INTEGER NOT NULL,
                    `isHiddenNomedia` INTEGER NOT NULL,
                    `playedAtMs` INTEGER NOT NULL,
                    `localDayEpoch` INTEGER NOT NULL,
                    `localHourOfDay` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playback_session_logs_playedAtMs` " +
                    "ON `playback_session_logs` (`playedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playback_session_logs_eventType_playedAtMs` " +
                    "ON `playback_session_logs` (`eventType`, `playedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playback_session_logs_trackUri` " +
                    "ON `playback_session_logs` (`trackUri`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_playback_session_logs_localDayEpoch` " +
                    "ON `playback_session_logs` (`localDayEpoch`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `listenbrainz_pending_scrobbles` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `listenedAtSec` INTEGER NOT NULL,
                    `trackTitle` TEXT NOT NULL,
                    `artistName` TEXT NOT NULL,
                    `releaseName` TEXT NOT NULL,
                    `durationMs` INTEGER NOT NULL,
                    `trackNumber` INTEGER NOT NULL,
                    `originSource` TEXT NOT NULL,
                    `attemptCount` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_listenbrainz_pending_scrobbles_listenedAtSec` " +
                    "ON `listenbrainz_pending_scrobbles` (`listenedAtSec`)"
            )
        }
    }

    val MIGRATION_13_14: Migration = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `explorer_rename_batches` (
                    `batchId` TEXT NOT NULL PRIMARY KEY,
                    `mountId` TEXT NOT NULL,
                    `parentPath` TEXT NOT NULL,
                    `summaryLabel` TEXT NOT NULL,
                    `itemCount` INTEGER NOT NULL,
                    `isUndone` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_explorer_rename_batches_createdAtMs` " +
                    "ON `explorer_rename_batches` (`createdAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_explorer_rename_batches_mountId_parentPath` " +
                    "ON `explorer_rename_batches` (`mountId`, `parentPath`)"
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `explorer_rename_items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `batchId` TEXT NOT NULL,
                    `orderIndex` INTEGER NOT NULL,
                    `oldPath` TEXT NOT NULL,
                    `oldName` TEXT NOT NULL,
                    `newPath` TEXT NOT NULL,
                    `newName` TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_explorer_rename_items_batchId_orderIndex` " +
                    "ON `explorer_rename_items` (`batchId`, `orderIndex`)"
            )
        }
    }

    val MIGRATION_14_15: Migration = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `folder_category_overrides` (
                    `folderKey` TEXT NOT NULL,
                    `categoryType` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`folderKey`)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `folder_visibility_rules` (
                    `folderKey` TEXT NOT NULL,
                    `scope` TEXT NOT NULL,
                    `ruleMode` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`folderKey`, `scope`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_folder_visibility_rules_scope` " +
                    "ON `folder_visibility_rules` (`scope`)"
            )
        }
    }

    val MIGRATION_15_16: Migration = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `resumable_transfers` (
                    `transferId` TEXT NOT NULL,
                    `batchId` TEXT NOT NULL,
                    `direction` TEXT NOT NULL,
                    `mechanism` TEXT NOT NULL,
                    `protocolLabel` TEXT NOT NULL,
                    `serverId` TEXT,
                    `title` TEXT NOT NULL,
                    `sourceUri` TEXT NOT NULL,
                    `destParentUri` TEXT NOT NULL,
                    `destDisplayName` TEXT NOT NULL,
                    `partUriOrToken` TEXT,
                    `confirmedBytes` INTEGER NOT NULL,
                    `totalBytes` INTEGER NOT NULL,
                    `validatorModifiedMs` INTEGER NOT NULL,
                    `validatorEtag` TEXT,
                    `isMoveDeleteSource` INTEGER NOT NULL,
                    `allowMeteredOverride` INTEGER NOT NULL,
                    `state` TEXT NOT NULL,
                    `delayReason` TEXT,
                    `queuePosition` INTEGER NOT NULL,
                    `nextRetryAtMs` INTEGER NOT NULL,
                    `lastError` TEXT,
                    `updatedAtMs` INTEGER NOT NULL,
                    `attemptCount` INTEGER NOT NULL,
                    `activeSlotsUsed` INTEGER NOT NULL,
                    `activeSlotsMax` INTEGER NOT NULL,
                    `slotPoolLabel` TEXT,
                    `requiredBytes` INTEGER NOT NULL,
                    `availableBytes` INTEGER NOT NULL,
                    `routeTierLabel` TEXT,
                    PRIMARY KEY(`transferId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_state_updatedAtMs` " +
                    "ON `resumable_transfers` (`state`, `updatedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_mechanism_state` " +
                    "ON `resumable_transfers` (`mechanism`, `state`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_serverId_state` " +
                    "ON `resumable_transfers` (`serverId`, `state`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_batchId` " +
                    "ON `resumable_transfers` (`batchId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_updatedAtMs` " +
                    "ON `resumable_transfers` (`updatedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_resumable_transfers_sourceUri_destParentUri_destDisplayName` " +
                    "ON `resumable_transfers` (`sourceUri`, `destParentUri`, `destDisplayName`)"
            )
        }
    }

    internal fun readLargePlaylistColumn(
        db: SupportSQLiteDatabase,
        playlistId: String,
        columnName: String
    ): String {
        val totalLen = db.query(
            "SELECT LENGTH(`$columnName`) FROM `playlists` WHERE `playlistId` = ?",
            arrayOf(playlistId)
        ).use { lenCursor ->
            if (lenCursor.moveToFirst() && !lenCursor.isNull(0)) lenCursor.getInt(0) else 0
        }
        if (totalLen <= 0) return ""
        val chunkLen = 200_000
        if (totalLen <= chunkLen) {
            return db.query(
                "SELECT `$columnName` FROM `playlists` WHERE `playlistId` = ?",
                arrayOf(playlistId)
            ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
        }
        val sb = StringBuilder(totalLen)
        var offset = 1 // SQLite substr is 1-indexed
        while (offset <= totalLen) {
            val part = db.query(
                "SELECT substr(`$columnName`, ?, ?) FROM `playlists` WHERE `playlistId` = ?",
                arrayOf(offset.toString(), chunkLen.toString(), playlistId)
            ).use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
            if (part.isEmpty()) break
            sb.append(part)
            offset += part.length
        }
        return sb.toString()
    }
}
