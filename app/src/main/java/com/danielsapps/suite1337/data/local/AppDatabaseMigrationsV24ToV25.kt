package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object AppDatabaseMigrationsV24ToV25 {
    val MIGRATION_24_25: Migration = object : Migration(24, 25) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `media_clip_embeddings` (" +
                    "`uri` TEXT NOT NULL, " +
                    "`modelId` TEXT NOT NULL, " +
                    "`embeddingDim` INTEGER NOT NULL, " +
                    "`embeddingFp16` BLOB NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`uri`))"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_media_clip_embeddings_modelId` " +
                    "ON `media_clip_embeddings` (`modelId`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_media_clip_embeddings_updatedAtMs` " +
                    "ON `media_clip_embeddings` (`updatedAtMs`)"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `video_transcript_index` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`uri` TEXT NOT NULL, " +
                    "`startMs` INTEGER NOT NULL, " +
                    "`endMs` INTEGER NOT NULL, " +
                    "`text` TEXT NOT NULL, " +
                    "`languageCode` TEXT, " +
                    "`updatedAtMs` INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_video_transcript_index_uri` " +
                    "ON `video_transcript_index` (`uri`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_video_transcript_index_uri_startMs` " +
                    "ON `video_transcript_index` (`uri`, `startMs`)"
            )
        }
    }
}
