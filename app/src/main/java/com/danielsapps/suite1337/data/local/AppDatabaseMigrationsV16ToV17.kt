package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV16ToV17 {
    val MIGRATION_16_17: Migration = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `radio_stations` (
                    `stationId` TEXT NOT NULL,
                    `stationUuid` TEXT NOT NULL,
                    `name` TEXT NOT NULL,
                    `streamUrl` TEXT NOT NULL,
                    `resolvedStreamUrl` TEXT NOT NULL,
                    `homepageUrl` TEXT NOT NULL,
                    `faviconUrl` TEXT NOT NULL,
                    `country` TEXT NOT NULL,
                    `countryCode` TEXT NOT NULL,
                    `stateRegion` TEXT NOT NULL,
                    `language` TEXT NOT NULL,
                    `tagsCsv` TEXT NOT NULL,
                    `codec` TEXT NOT NULL,
                    `bitrateKbps` INTEGER NOT NULL,
                    `isHls` INTEGER NOT NULL,
                    `votes` INTEGER NOT NULL,
                    `clickCount` INTEGER NOT NULL,
                    `sourceType` TEXT NOT NULL,
                    `folderName` TEXT NOT NULL,
                    `isFavorite` INTEGER NOT NULL,
                    `eqPresetId` TEXT,
                    `customUserAgent` TEXT NOT NULL,
                    `sortOrder` INTEGER NOT NULL,
                    `lastIcyTitle` TEXT NOT NULL,
                    `lastPlayedAtMs` INTEGER NOT NULL,
                    `addedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`stationId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_stations_folderName_sortOrder` " +
                    "ON `radio_stations` (`folderName`, `sortOrder`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_stations_isFavorite_name` " +
                    "ON `radio_stations` (`isFavorite`, `name`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_stations_sourceType` " +
                    "ON `radio_stations` (`sourceType`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_stations_lastPlayedAtMs` " +
                    "ON `radio_stations` (`lastPlayedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `radio_song_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `stationId` TEXT NOT NULL,
                    `stationName` TEXT NOT NULL,
                    `rawStreamTitle` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `artworkUrl` TEXT NOT NULL,
                    `sourceKind` TEXT NOT NULL,
                    `loggedAtMs` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_song_history_loggedAtMs` " +
                    "ON `radio_song_history` (`loggedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_song_history_stationId_loggedAtMs` " +
                    "ON `radio_song_history` (`stationId`, `loggedAtMs`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `radio_alarms` (
                    `alarmId` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `hourOfDay` INTEGER NOT NULL,
                    `minute` INTEGER NOT NULL,
                    `repeatDaysMask` INTEGER NOT NULL,
                    `isEnabled` INTEGER NOT NULL,
                    `stationId` TEXT NOT NULL,
                    `stationName` TEXT NOT NULL,
                    `streamUrl` TEXT NOT NULL,
                    `fallbackAudioUri` TEXT NOT NULL,
                    `fallbackDisplayName` TEXT NOT NULL,
                    `targetVolumePercent` INTEGER NOT NULL,
                    `progressiveFadeInSec` INTEGER NOT NULL,
                    `snoozeMinutes` INTEGER NOT NULL,
                    `vibrateEnabled` INTEGER NOT NULL,
                    `autoStopMinutes` INTEGER NOT NULL,
                    `lastTriggeredAtMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`alarmId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_alarms_isEnabled_hourOfDay_minute` " +
                    "ON `radio_alarms` (`isEnabled`, `hourOfDay`, `minute`)"
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `radio_schedules` (
                    `scheduleId` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `scheduleMode` TEXT NOT NULL,
                    `stationId` TEXT NOT NULL,
                    `stationName` TEXT NOT NULL,
                    `streamUrl` TEXT NOT NULL,
                    `recurrenceKind` TEXT NOT NULL,
                    `specificEpochMs` INTEGER NOT NULL,
                    `hourOfDay` INTEGER NOT NULL,
                    `minute` INTEGER NOT NULL,
                    `repeatDaysMask` INTEGER NOT NULL,
                    `durationMinutes` INTEGER NOT NULL,
                    `targetVolumePercent` INTEGER NOT NULL,
                    `autoSplitOnIcyChange` INTEGER NOT NULL,
                    `preferredContainerExt` TEXT NOT NULL,
                    `isEnabled` INTEGER NOT NULL,
                    `nextTriggerAtMs` INTEGER NOT NULL,
                    `lastRunAtMs` INTEGER NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`scheduleId`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_radio_schedules_isEnabled_nextTriggerAtMs` " +
                    "ON `radio_schedules` (`isEnabled`, `nextTriggerAtMs`)"
            )
        }
    }
}
