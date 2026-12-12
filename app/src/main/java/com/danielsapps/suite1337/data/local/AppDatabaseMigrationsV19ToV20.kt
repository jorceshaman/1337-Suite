package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV19ToV20 {
    val MIGRATION_19_20: Migration = object : Migration(19, 20) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `audiobook_companion_links` (
                    `bookKey` TEXT NOT NULL,
                    `audioFolderOrUri` TEXT NOT NULL,
                    `companionUriOrPath` TEXT NOT NULL,
                    `companionMountId` TEXT NOT NULL,
                    `companionPath` TEXT NOT NULL,
                    `companionDisplayName` TEXT NOT NULL,
                    `companionFormat` TEXT NOT NULL,
                    `isPreTimed` INTEGER NOT NULL,
                    `isManualOverride` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`bookKey`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_companion_links_companionUriOrPath` " +
                    "ON `audiobook_companion_links` (`companionUriOrPath`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_audiobook_companion_links_updatedAtMs` " +
                    "ON `audiobook_companion_links` (`updatedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `read_along_anchors` (
                    `bookKey` TEXT NOT NULL,
                    `companionId` TEXT NOT NULL,
                    `chapterIndex` INTEGER NOT NULL,
                    `segmentIndex` INTEGER NOT NULL,
                    `blockIndex` INTEGER NOT NULL,
                    `startChar` INTEGER NOT NULL,
                    `endChar` INTEGER NOT NULL,
                    `startMs` INTEGER NOT NULL,
                    `endMs` INTEGER NOT NULL,
                    `confidence` REAL NOT NULL,
                    `isInterpolated` INTEGER NOT NULL,
                    `isApproximateChapter` INTEGER NOT NULL,
                    `textPreview` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`bookKey`, `companionId`, `chapterIndex`, `segmentIndex`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_read_along_anchors_bookKey_companionId_startMs` " +
                    "ON `read_along_anchors` (`bookKey`, `companionId`, `startMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_read_along_anchors_bookKey_companionId_chapterIndex` " +
                    "ON `read_along_anchors` (`bookKey`, `companionId`, `chapterIndex`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `read_along_chapter_checkpoints` (
                    `bookKey` TEXT NOT NULL,
                    `companionId` TEXT NOT NULL,
                    `chapterIndex` INTEGER NOT NULL,
                    `chapterAudioStartMs` INTEGER NOT NULL,
                    `chapterAudioEndMs` INTEGER NOT NULL,
                    `anchorCount` INTEGER NOT NULL,
                    `matchConfidence` REAL NOT NULL,
                    `isApproximate` INTEGER NOT NULL,
                    `engineId` TEXT NOT NULL,
                    `measuredWpm` REAL NOT NULL,
                    `completedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`bookKey`, `companionId`, `chapterIndex`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_read_along_chapter_checkpoints_bookKey_companionId` " +
                    "ON `read_along_chapter_checkpoints` (`bookKey`, `companionId`)"
            )
        }
    }
}
