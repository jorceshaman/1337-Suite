package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrationsV22ToV23 {
    val MIGRATION_22_23: Migration = object : Migration(22, 23) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE folder_sync_profiles ADD COLUMN useHashVerification INTEGER NOT NULL DEFAULT 1"
            )
            db.execSQL(
                "ALTER TABLE folder_sync_profiles ADD COLUMN ignoreDuplicateHashFiles INTEGER NOT NULL DEFAULT 1"
            )
            db.execSQL(
                "ALTER TABLE folder_sync_profiles ADD COLUMN sameNameDifferentHashPolicy TEXT NOT NULL DEFAULT 'ASK_ON_MANUAL_RENAME_BACKGROUND'"
            )
        }
    }
}
