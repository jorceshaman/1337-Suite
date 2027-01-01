package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrationsV23ToV24 {
    val MIGRATION_23_24: Migration = object : Migration(23, 24) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE radio_stations ADD COLUMN userRating INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE radio_stations ADD COLUMN localPlayCount INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE radio_stations ADD COLUMN lastVotedAtMs INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE radio_stations ADD COLUMN clickTrend INTEGER NOT NULL DEFAULT 0"
            )
        }
    }
}
