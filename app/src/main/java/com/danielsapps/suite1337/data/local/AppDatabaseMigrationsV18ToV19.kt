package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV18ToV19 {
    val MIGRATION_18_19: Migration = object : Migration(18, 19) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `included_network_gallery_folders` (
                    `folderId` TEXT NOT NULL,
                    `rootUri` TEXT NOT NULL,
                    `mountId` TEXT NOT NULL,
                    `remotePath` TEXT NOT NULL,
                    `serverId` TEXT NOT NULL,
                    `protocolLabel` TEXT NOT NULL,
                    `serverDisplayName` TEXT NOT NULL,
                    `customDisplayName` TEXT NOT NULL,
                    `includeSubfolders` INTEGER NOT NULL,
                    `tieToHiddenToggle` INTEGER NOT NULL,
                    `addedAtMs` INTEGER NOT NULL,
                    `lastSyncedAtMs` INTEGER NOT NULL,
                    `cachedItemCount` INTEGER NOT NULL,
                    `cachedSubfolderCount` INTEGER NOT NULL,
                    `cachedCoverRelativePath` TEXT NOT NULL,
                    `cachedCoverIsVideo` INTEGER NOT NULL,
                    `cachedCoverSizeBytes` INTEGER NOT NULL,
                    `cachedCoverModifiedMs` INTEGER NOT NULL,
                    `cachedAlbumsJson` TEXT NOT NULL,
                    PRIMARY KEY(`folderId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_included_network_gallery_folders_rootUri` " +
                    "ON `included_network_gallery_folders` (`rootUri`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_included_network_gallery_folders_serverId` " +
                    "ON `included_network_gallery_folders` (`serverId`)"
            )
        }
    }
}
