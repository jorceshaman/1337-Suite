package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrationsV26ToV27 {
    val MIGRATION_26_27: Migration = object : Migration(26, 27) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `storage_free_snapshots` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`volumeKey` TEXT NOT NULL, " +
                    "`dayEpoch` INTEGER NOT NULL, " +
                    "`totalBytes` INTEGER NOT NULL, " +
                    "`freeBytes` INTEGER NOT NULL, " +
                    "`recordedAtMs` INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_storage_free_snapshots_volumeKey_dayEpoch` " +
                    "ON `storage_free_snapshots` (`volumeKey`, `dayEpoch`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_storage_free_snapshots_recordedAtMs` " +
                    "ON `storage_free_snapshots` (`recordedAtMs`)"
            )
        }
    }
}
