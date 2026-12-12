package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV17ToV18 {
    val MIGRATION_17_18: Migration = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audiobook_book_timelines` (
                    `bookKey` TEXT NOT NULL,
                    `displayTitle` TEXT NOT NULL,
                    `bucketId` TEXT NOT NULL,
                    `authorOrFolder` TEXT NOT NULL,
                    `trackUrisJson` TEXT NOT NULL,
                    `trackDurationsMsJson` TEXT NOT NULL,
                    `totalDurationMs` INTEGER NOT NULL,
                    `currentTrackIndex` INTEGER NOT NULL,
                    `globalPositionMs` INTEGER NOT NULL,
                    `statusOverride` TEXT,
                    `coverUri` TEXT,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`bookKey`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_book_timelines_bucketId` " +
                    "ON `audiobook_book_timelines` (`bucketId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_book_timelines_updatedAtMs` " +
                    "ON `audiobook_book_timelines` (`updatedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audiobook_character_notes` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `bookKey` TEXT NOT NULL,
                    `characterName` TEXT NOT NULL,
                    `roleOrNotes` TEXT NOT NULL,
                    `firstTimestampMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_character_notes_bookKey_firstTimestampMs` " +
                    "ON `audiobook_character_notes` (`bookKey`, `firstTimestampMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_character_notes_bookKey_characterName` " +
                    "ON `audiobook_character_notes` (`bookKey`, `characterName`)"
            )
        }
    }
}
