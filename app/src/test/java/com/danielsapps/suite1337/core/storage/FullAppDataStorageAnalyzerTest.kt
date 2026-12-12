package com.danielsapps.suite1337.core.storage

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FullAppDataStorageAnalyzerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeSizedFile(file: File, sizeBytes: Int, fill: Byte = 0x2A): File {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(sizeBytes) { fill })
        return file
    }

    @Test
    fun `analyzer accounts for 100 percent of bytes, surfaces large subfolders, and protects datastore and active parts`() = runBlocking {
        val filesDir = tempFolder.newFolder("files")
        val noBackupDir = tempFolder.newFolder("no_backup")
        val extFilesDir = tempFolder.newFolder("ext_files")
        val dbsDir = tempFolder.newFolder("databases")
        val cacheDir = tempFolder.newFolder("cache")
        val extCacheDir = tempFolder.newFolder("ext_cache")

        // Data files
        val verifiedOnnx = writeSizedFile(File(filesDir, "ai_models/model_a/model.onnx"), 100_000)
        val activeModelPart = writeSizedFile(File(filesDir, "ai_models/model_active/weights.onnx.part"), 20_000)
        val orphanModelPart = writeSizedFile(File(filesDir, "ai_models/model_orphan/weights.onnx.part"), 15_000)
        val recycleItem = writeSizedFile(File(filesDir, "recycle_bin/trashed.jpg"), 30_000)
        val offlineMusic = writeSizedFile(File(filesDir, "navidrome_offline_cache/s1/track.flac"), 40_000)
        val offlineBook = writeSizedFile(File(filesDir, "abs_offline_cache/s1/book.m4b"), 50_000)
        val offlinePodcast = writeSizedFile(File(filesDir, "podcasts/ep1.mp3"), 60_000)
        val offlineVideo = writeSizedFile(File(filesDir, "jellyfin_offline_cache/s1/vid.mp4"), 70_000)
        val studioDraft = writeSizedFile(File(filesDir, "studio_drafts/draft.json"), 5_000)
        val datastoreFile = writeSizedFile(File(filesDir, "datastore/settings.preferences_pb"), 8_000)
        val orphanDataPart = writeSizedFile(File(filesDir, "video.mp4.1337part"), 12_000)
        val mysteryBloat = writeSizedFile(File(filesDir, "mystery_bloat/blob.bin"), 1_200_000)
        val noBackupCert = writeSizedFile(File(noBackupDir, "tls/cert.p12"), 4_000)
        val extOrphanPart = writeSizedFile(File(extFilesDir, "stale.mkv.1337part"), 18_000)
        val extActivePart = writeSizedFile(File(extFilesDir, "active.mkv.1337part"), 22_000)

        // DB files
        val dbMain = writeSizedFile(File(dbsDir, "suite1337.db"), 200_000)
        val dbWal = writeSizedFile(File(dbsDir, "suite1337.db-wal"), 80_000)
        val dbShm = writeSizedFile(File(dbsDir, "suite1337.db-shm"), 32_768)

        // Cache files
        val smartShare = writeSizedFile(File(cacheDir, "smart_share/out.jpg"), 9_000)
        val apkStaging = writeSizedFile(File(cacheDir, "apk_install_staging/app.apk"), 25_000)
        val thumbFallback = writeSizedFile(File(cacheDir, "thumb_pack_fallback/abc.pack"), 11_000)
        val miscCache = writeSizedFile(File(cacheDir, "misc_cache.bin"), 7_000)
        val extCacheFile = writeSizedFile(File(extCacheDir, "ext_tmp.bin"), 6_000)

        val expectedTotalBytes = listOf(
            verifiedOnnx, activeModelPart, orphanModelPart, recycleItem,
            offlineMusic, offlineBook, offlinePodcast, offlineVideo,
            studioDraft, datastoreFile, orphanDataPart, mysteryBloat,
            noBackupCert, extOrphanPart, extActivePart,
            dbMain, dbWal, dbShm,
            smartShare, apkStaging, thumbFallback, miscCache, extCacheFile
        ).sumOf { it.length() }

        val walCompacted = java.util.concurrent.atomic.AtomicBoolean(false)
        val analyzer = StorageCacheAnalyzer(
            roots = StorageRoots(
                filesDir = filesDir,
                noBackupFilesDir = noBackupDir,
                externalFilesDirs = listOf(extFilesDir),
                databasesDir = dbsDir,
                databaseNamesProvider = { listOf("suite1337.db") },
                databaseFileResolver = { File(dbsDir, it) },
                cacheDir = cacheDir,
                externalCacheDirs = listOf(extCacheDir)
            ),
            activeProtectedPartPathsProvider = {
                setOf(activeModelPart.absolutePath, extActivePart.absolutePath)
            },
            onCompactDatabasesWal = {
                walCompacted.set(true)
                dbWal.writeBytes(ByteArray(0))
            }
        )

        val report = analyzer.analyze()
        assertEquals(
            "100% of bytes must be accounted for without double counting",
            expectedTotalBytes,
            report.totalAppStorageBytes
        )
        assertEquals(report.totalDataBytes + report.totalCacheBytes, report.totalAppStorageBytes)
        val byId = report.buckets.associateBy { it.id }
        assertEquals(120_000L, byId[StorageBucketId.AI_MODELS]!!.bytes) // verified + active .part
        assertEquals(15_000L, byId[StorageBucketId.AI_MODEL_ORPHAN_PARTS]!!.bytes)
        assertEquals(30_000L, byId[StorageBucketId.RECYCLE_BIN]!!.bytes)
        assertEquals(40_000L, byId[StorageBucketId.OFFLINE_MUSIC]!!.bytes)
        assertEquals(50_000L, byId[StorageBucketId.OFFLINE_AUDIOBOOKS]!!.bytes)
        assertEquals(60_000L, byId[StorageBucketId.OFFLINE_PODCASTS]!!.bytes)
        assertEquals(70_000L, byId[StorageBucketId.OFFLINE_VIDEOS]!!.bytes)
        assertEquals(5_000L, byId[StorageBucketId.STUDIO_DRAFTS]!!.bytes)
        assertEquals(30_000L, byId[StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA]!!.bytes) // 12k + 18k
        assertEquals(dbMain.length() + dbWal.length() + dbShm.length(), byId[StorageBucketId.DATABASES]!!.bytes)
        assertEquals(13_000L, byId[StorageBucketId.OTHER_CACHE]!!.bytes) // 7k + 6k

        assertTrue(
            "mystery_bloat (> 1 MB) must be explicitly surfaced",
            report.largeOtherDataSubfolders.any { it.displayPath == "filesDir/mystery_bloat" && it.bytes == 1_200_000L }
        )
        assertEquals(1, report.databaseEntries.size)
        assertEquals(80_000L, report.databaseEntries.first().walBytes)

        // Sweep orphaned .part/.1337part files (must spare active parts + verified models + datastore)
        val swept = analyzer.sweepOrphanedPartAndTempDataFiles()
        assertEquals(45_000L, swept) // 15k model orphan + 12k + 18k
        assertFalse(orphanModelPart.exists())
        assertFalse(orphanDataPart.exists())
        assertFalse(extOrphanPart.exists())
        assertTrue(verifiedOnnx.exists())
        assertTrue(activeModelPart.exists())
        assertTrue(extActivePart.exists())
        assertTrue(datastoreFile.exists())

        // 1-tap bucket cleanups
        assertEquals(30_000L, analyzer.clearBucket(StorageBucketId.RECYCLE_BIN))
        assertEquals(40_000L, analyzer.clearBucket(StorageBucketId.OFFLINE_MUSIC))
        assertEquals(50_000L, analyzer.clearBucket(StorageBucketId.OFFLINE_AUDIOBOOKS))
        assertEquals(60_000L, analyzer.clearBucket(StorageBucketId.OFFLINE_PODCASTS))
        assertEquals(70_000L, analyzer.clearBucket(StorageBucketId.OFFLINE_VIDEOS))
        assertEquals(5_000L, analyzer.clearBucket(StorageBucketId.STUDIO_DRAFTS))
        assertEquals(80_000L, analyzer.clearBucket(StorageBucketId.DATABASES))
        assertTrue(walCompacted.get())
        assertEquals(0L, analyzer.clearBucket(StorageBucketId.AI_MODELS))
        assertEquals(0L, analyzer.clearBucket(StorageBucketId.OTHER_APP_DATA))
        analyzer.clearAllSafeCaches()

        assertTrue("datastore must stay intact", datastoreFile.exists())
        assertTrue("verified ONNX model must stay intact", verifiedOnnx.exists())
        assertTrue("active .part files must stay intact", activeModelPart.exists() && extActivePart.exists())
        assertTrue("noBackupFilesDir cert must stay intact", noBackupCert.exists())
        assertTrue("DB main file must stay intact", dbMain.exists())
        assertFalse("temp smart_share must be cleared", smartShare.exists())
        assertFalse("apk_install_staging must be cleared", apkStaging.exists())
        assertFalse("thumb_pack_fallback must be cleared", thumbFallback.exists())
    }
}
