package com.danielsapps.suite1337.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object AppDatabaseMigrationsV20ToV21 {
    val MIGRATION_20_21: Migration = object : Migration(20, 21) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pdf_ocr_page_cache` (
                    `docContentHash` TEXT NOT NULL,
                    `pageIndex` INTEGER NOT NULL,
                    `lineIndex` INTEGER NOT NULL,
                    `text` TEXT NOT NULL,
                    `quadBoundsJson` TEXT NOT NULL,
                    `confidence` REAL NOT NULL,
                    `scriptId` TEXT NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`docContentHash`, `pageIndex`, `lineIndex`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_pdf_ocr_page_cache_docContentHash_pageIndex` " +
                    "ON `pdf_ocr_page_cache` (`docContentHash`, `pageIndex`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_pdf_ocr_page_cache_updatedAtMs` " +
                    "ON `pdf_ocr_page_cache` (`updatedAtMs`)"
            )
        }
    }
}
