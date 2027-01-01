package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrationsV25ToV26 {
    val MIGRATION_25_26: Migration = object : Migration(25, 26) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `package_permission_snapshots` (" +
                    "`profileKey` TEXT NOT NULL, " +
                    "`packageName` TEXT NOT NULL, " +
                    "`profileUserId` INTEGER NOT NULL, " +
                    "`appLabel` TEXT NOT NULL, " +
                    "`versionName` TEXT NOT NULL, " +
                    "`versionCode` INTEGER NOT NULL, " +
                    "`isSystemApp` INTEGER NOT NULL, " +
                    "`requestedPermsCsv` TEXT NOT NULL, " +
                    "`grantedPermsCsv` TEXT NOT NULL, " +
                    "`specialGrantedCsv` TEXT NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`profileKey`))"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_package_permission_snapshots_profileUserId` " +
                    "ON `package_permission_snapshots` (`profileUserId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_package_permission_snapshots_updatedAtMs` " +
                    "ON `package_permission_snapshots` (`updatedAtMs`)"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `permission_watcher_events` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`profileKey` TEXT NOT NULL, " +
                    "`packageName` TEXT NOT NULL, " +
                    "`appLabel` TEXT NOT NULL, " +
                    "`eventType` TEXT NOT NULL, " +
                    "`oldVersionName` TEXT, " +
                    "`newVersionName` TEXT, " +
                    "`oldVersionCode` INTEGER, " +
                    "`newVersionCode` INTEGER, " +
                    "`addedPermsCsv` TEXT NOT NULL, " +
                    "`removedPermsCsv` TEXT NOT NULL, " +
                    "`grantedPermsCsv` TEXT NOT NULL, " +
                    "`revokedPermsCsv` TEXT NOT NULL, " +
                    "`addedDangerousCount` INTEGER NOT NULL, " +
                    "`occurredAtMs` INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_permission_watcher_events_occurredAtMs` " +
                    "ON `permission_watcher_events` (`occurredAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_permission_watcher_events_packageName` " +
                    "ON `permission_watcher_events` (`packageName`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_permission_watcher_events_eventType` " +
                    "ON `permission_watcher_events` (`eventType`)"
            )
        }
    }
}
