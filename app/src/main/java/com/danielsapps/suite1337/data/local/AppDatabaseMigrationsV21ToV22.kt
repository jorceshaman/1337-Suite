package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV21ToV22 {
    val MIGRATION_21_22: Migration = object : Migration(21, 22) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `folder_sync_profiles` " +
                    "ADD COLUMN `sourceFolderUrisJson` TEXT NOT NULL DEFAULT '[]'"
            )
            db.execSQL(
                "ALTER TABLE `folder_sync_profiles` " +
                    "ADD COLUMN `excludedSubfoldersJson` TEXT NOT NULL DEFAULT '[]'"
            )
            db.execSQL(
                "ALTER TABLE `folder_sync_profiles` " +
                    "ADD COLUMN `multiFolderLayoutMode` TEXT NOT NULL DEFAULT 'SUBFOLDER_PER_SOURCE'"
            )
            // Backfill legacy single-root profiles so multi-folder logic sees [localPath] immediately.
            db.execSQL(
                "UPDATE `folder_sync_profiles` " +
                    "SET `sourceFolderUrisJson` = '[\"' || REPLACE(REPLACE(`localPath`, '\\', '\\\\'), '\"', '\\\"') || '\"]' " +
                    "WHERE (`sourceFolderUrisJson` = '[]' OR `sourceFolderUrisJson` = '') AND TRIM(`localPath`) != ''"
            )
        }
    }
}
