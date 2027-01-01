package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.explorer.apk.ApkSplitBundlePlanner
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupCatalogClassifier
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupNaming
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupPackager
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupSidecarMetadata
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep
import com.danielsapps.suite1337.core.system.appbackup.ApkIncrementalDeltaPlanner
import com.danielsapps.suite1337.core.system.appbackup.AppBackupRetentionPolicy
import com.danielsapps.suite1337.core.system.appbackup.BackedUpApkVersion
import com.danielsapps.suite1337.core.system.appbackup.BackupCatalogStatus
import com.danielsapps.suite1337.core.system.appbackup.ObbSourceEntry
import com.danielsapps.suite1337.core.system.appbackup.PackageUpdateAutoBackupPolicy
import com.danielsapps.suite1337.core.system.appbackup.RetentionVersionEntry
import com.danielsapps.suite1337.core.system.appbackup.VersionComparisonStatus
import com.danielsapps.suite1337.core.system.appmanager.AppInstallSourceKind
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import com.danielsapps.suite1337.core.system.appmanager.LiveLogcatParser
import com.danielsapps.suite1337.core.system.appmanager.LogcatFilterState
import com.danielsapps.suite1337.core.system.appmanager.LogcatLevel
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MilestoneV120AppManagerAndBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---- (a) Version bump ----

    @Test
    fun versionNameIs120AndBuildStampIsNonBlank() {
        assertEquals("1.2.0", BuildConfig.VERSION_NAME)
        assertTrue("BUILD_STAMP_UTC must be non-blank", BuildConfig.BUILD_STAMP_UTC.isNotBlank())
    }

    // ---- (b) Standalone .apk byte-identical copy vs. multi-split .apks STORED bundle + 16 KB ELF ----

    @Test
    fun standaloneApkCopyIsByteIdenticalAndDetects16KbVs4KbElfAlignment() {
        val dir = tempFolder.newFolder("apk_standalone")
        val alignedApk = File(dir, "aligned_base.apk")
        val legacyApk = File(dir, "legacy_base.apk")
        writeSyntheticApk(alignedApk, "lib/arm64-v8a/libfoo.so", buildSyntheticElf64(alignBytes = 16_384L))
        writeSyntheticApk(legacyApk, "lib/arm64-v8a/libbar.so", buildSyntheticElf64(alignBytes = 4_096L))

        val outName = ApkBackupNaming.buildArchiveFileName("Kestrel App/Beta", "2.1.0", 210L, "apk")
        assertEquals("Kestrel_App_Beta_v2.1.0_(210).apk", outName)
        val outApk = File(dir, outName)

        val packaged = ApkBackupPackager.packageStandaloneApk(alignedApk, outApk)
        assertEquals(alignedApk.length(), packaged.sizeBytes)
        assertArrayEquals(alignedApk.readBytes(), outApk.readBytes())
        assertEquals(
            TwoTierFileSha256Hasher.hashFileSync(alignedApk).fullSha256,
            packaged.hashResult.fullSha256
        )

        val alignedAudit = ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(outApk, listOf("arm64-v8a"))
        assertEquals(NativePageAlignmentStatus.ALIGNED_16KB, alignedAudit.pageAlignmentStatus)
        assertEquals(listOf("arm64-v8a"), alignedAudit.detectedAbis)

        val legacyAudit = ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(legacyApk, listOf("arm64-v8a"))
        assertEquals(NativePageAlignmentStatus.LEGACY_4KB, legacyAudit.pageAlignmentStatus)
    }

    @Test
    fun splitApksBundleUsesStoredEntriesRoundTripsAndMergesAlignmentAudit() {
        val dir = tempFolder.newFolder("apk_splits")
        val baseApk = File(dir, "base.apk")
        val splitArm64 = File(dir, "split_config.arm64_v8a.apk")
        val splitLegacy = File(dir, "split_config.armeabi_v7a.apk")
        writeSyntheticApk(baseApk, "classes.dex", ByteArray(512) { 0x42 })
        writeSyntheticApk(splitArm64, "lib/arm64-v8a/libnative.so", buildSyntheticElf64(alignBytes = 16_384L))
        writeSyntheticApk(splitLegacy, "lib/armeabi-v7a/libold.so", buildSyntheticElf64(alignBytes = 4_096L))

        val obbPayload = ByteArray(1024) { (it % 127).toByte() }
        val iconPayload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val outBundle = File(dir, "Sample_Game_v3.0_(300).xapk")
        val meta = ApkBackupSidecarMetadata(
            packageName = "org.example.samplegame",
            appLabel = "Sample Game",
            versionName = "3.0",
            versionCode = 300L,
            minSdkVersion = 31,
            targetSdkVersion = 37,
            certSha256s = listOf("AA:BB:CC:DD"),
            abis = listOf("arm64-v8a"),
            pageAlignment16KbStatus = NativePageAlignmentStatus.ALIGNED_16KB.name,
            createdAtMs = 1_765_000_000_000L
        )

        val result = ApkBackupPackager.packageSplitBundle(
            baseApkFile = baseApk,
            splitApkFiles = listOf(splitArm64),
            obbEntries = listOf(
                ObbSourceEntry(
                    relativeZipPath = "Android/obb/org.example.samplegame/main.300.org.example.samplegame.obb",
                    sizeBytes = obbPayload.size.toLong(),
                    openStream = { ByteArrayInputStream(obbPayload) }
                )
            ),
            iconPngBytes = iconPayload,
            meta = meta,
            outputFile = outBundle
        )
        assertTrue(result.sizeBytes > 0L)
        assertTrue(result.entryCount >= 6)

        ZipFile(outBundle).use { zip ->
            val en = zip.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                assertEquals("Entry ${e.name} must use ZipEntry.STORED", ZipEntry.STORED, e.method)
            }
            assertArrayEquals(baseApk.readBytes(), zip.getInputStream(zip.getEntry("base.apk")).use { it.readBytes() })
            assertArrayEquals(splitArm64.readBytes(), zip.getInputStream(zip.getEntry("split_config.arm64_v8a.apk")).use { it.readBytes() })
            assertArrayEquals(
                obbPayload,
                zip.getInputStream(zip.getEntry("Android/obb/org.example.samplegame/main.300.org.example.samplegame.obb")).use { it.readBytes() }
            )
            assertNotNull(zip.getEntry(ApkBackupSidecarMetadata.SAI_INFO_FILE_NAME))
            assertNotNull(zip.getEntry(ApkBackupSidecarMetadata.XAPK_MANIFEST_FILE_NAME))
            val parsedMeta = ApkBackupSidecarMetadata.fromMetaJson(
                zip.getInputStream(zip.getEntry(ApkBackupSidecarMetadata.META_FILE_NAME)).use { ApkBackupPackager.readBoundedUtf8(it) }
            )
            assertNotNull(parsedMeta)
            assertEquals("org.example.samplegame", parsedMeta!!.packageName)
            assertEquals(300L, parsedMeta.versionCode)
            assertEquals(listOf("AA:BB:CC:DD"), parsedMeta.certSha256s)
        }

        val auditOk = ApkSplitBundlePlanner.mergeNativeAudits(
            listOf(
                ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(baseApk, listOf("arm64-v8a")),
                ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(splitArm64, listOf("arm64-v8a"))
            ),
            listOf("arm64-v8a")
        )
        assertEquals(NativePageAlignmentStatus.ALIGNED_16KB, auditOk.pageAlignmentStatus)

        val auditMixed = ApkSplitBundlePlanner.mergeNativeAudits(
            listOf(
                ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(splitArm64, listOf("arm64-v8a")),
                ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(splitLegacy, listOf("arm64-v8a"))
            ),
            listOf("arm64-v8a")
        )
        assertEquals(NativePageAlignmentStatus.LEGACY_4KB, auditMixed.pageAlignmentStatus)
    }

    // ---- (c) Retention pruning (keepLastK = 3), incremental delta & auto-backup policy ----

    @Test
    fun retentionPolicyKeepLast3PrunesOnlyOlderExcessBuilds() {
        val entries = listOf(
            RetentionVersionEntry("v1", 10L, 100L, "App_v1_(10).apk"),
            RetentionVersionEntry("v5", 50L, 500L, "App_v5_(50).apk"),
            RetentionVersionEntry("v3", 30L, 300L, "App_v3_(30).apk"),
            RetentionVersionEntry("v2", 20L, 200L, "App_v2_(20).apk"),
            RetentionVersionEntry("v4", 40L, 400L, "App_v4_(40).apk")
        )
        assertEquals(listOf("v2", "v1"), AppBackupRetentionPolicy.selectVersionsToPrune(entries, 3))
        assertEquals(listOf("v4", "v3", "v2", "v1"), AppBackupRetentionPolicy.selectVersionsToPrune(entries, 1))
        assertTrue(AppBackupRetentionPolicy.selectVersionsToPrune(entries, ApkBackupVersionsToKeep.KEEP_ALL).isEmpty())
    }

    @Test
    fun incrementalDeltaAndAutoBackupPolicySelectExpectedPackages() {
        val installed = listOf(
            fakeInstalled("com.example.missing", 10L, isSystem = false, installer = "dev.imranr.obtainium"),
            fakeInstalled("com.example.outdated", 25L, isSystem = false, installer = "com.android.vending"),
            fakeInstalled("com.example.current", 30L, isSystem = false, installer = "com.android.vending"),
            fakeInstalled("com.android.sys", 99L, isSystem = true, installer = null)
        )
        val catalog = mapOf(
            "com.example.outdated" to ApkBackupCatalogClassifier.classifyGroup(
                "com.example.outdated", "Outdated", 25L, "2.5", emptySet(),
                listOf(fakeBackup("com.example.outdated", 20L))
            ),
            "com.example.current" to ApkBackupCatalogClassifier.classifyGroup(
                "com.example.current", "Current", 30L, "3.0", emptySet(),
                listOf(fakeBackup("com.example.current", 30L))
            )
        )
        val delta = ApkIncrementalDeltaPlanner.selectPackagesNeedingBackup(installed, catalog, includeSystemApps = false)
        assertEquals(listOf("com.example.missing", "com.example.outdated"), delta.map { it.packageName })

        assertFalse(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.OFF, "com.example.missing", null, false, emptySet()))
        assertTrue(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.ALL_USER_APPS, "com.example.current", "com.android.vending", false, emptySet()))
        assertFalse(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.ALL_USER_APPS, "com.android.sys", null, true, emptySet()))
        assertTrue(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.SIDELOADED_AND_OBTAINIUM, "com.example.missing", "dev.imranr.obtainium", false, emptySet()))
        assertFalse(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.SIDELOADED_AND_OBTAINIUM, "com.example.current", "com.android.vending", false, emptySet()))
        assertTrue(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.STARRED_WATCHLIST, "com.example.current", "com.android.vending", false, setOf("com.example.current")))
        assertFalse(PackageUpdateAutoBackupPolicy.shouldAutoBackup(ApkAutoBackupMode.STARRED_WATCHLIST, "com.example.missing", null, false, setOf("com.example.current")))
    }

    // ---- (d) Catalog status matrix, cert mismatch, drawer visibility, Logcat parser & .1337backup v2 ----

    @Test
    fun catalogClassifierHandlesAllStatusesAndCertMismatch() {
        val certA = "AA:BB:CC:11"
        val certB = "FF:EE:DD:99"

        val notInstalled = ApkBackupCatalogClassifier.classifyGroup(
            "com.example.gone", "Gone", null, null, emptySet(),
            listOf(fakeBackup("com.example.gone", 10L, setOf(certA)))
        )
        assertEquals(BackupCatalogStatus.NOT_INSTALLED, notInstalled.status)
        assertFalse(notInstalled.hasCertMismatch)

        val current = ApkBackupCatalogClassifier.classifyGroup(
            "com.example.ok", "OK", 10L, "1.0", setOf(certA),
            listOf(fakeBackup("com.example.ok", 10L, setOf("aabbcc11")))
        )
        assertEquals(BackupCatalogStatus.INSTALLED_CURRENT, current.status)
        assertFalse(current.hasCertMismatch)

        val outdated = ApkBackupCatalogClassifier.classifyGroup(
            "com.example.old", "Old", 20L, "2.0", setOf(certA),
            listOf(fakeBackup("com.example.old", 15L, setOf(certA)))
        )
        assertEquals(BackupCatalogStatus.BACKUP_OUTDATED, outdated.status)
        assertEquals(VersionComparisonStatus.DOWNGRADE_CANDIDATE, outdated.versions.first().comparisonStatus)

        val rollbackReady = ApkBackupCatalogClassifier.classifyGroup(
            "com.example.rb", "RB", 20L, "2.0", setOf(certA),
            listOf(fakeBackup("com.example.rb", 20L, setOf(certA)), fakeBackup("com.example.rb", 18L, setOf(certA)))
        )
        assertEquals(BackupCatalogStatus.OLDER_BACKUP_AVAILABLE, rollbackReady.status)
        assertEquals(1, rollbackReady.rollbackCandidates.size)

        val mismatch = ApkBackupCatalogClassifier.classifyGroup(
            "com.example.bad", "Bad", 20L, "2.0", setOf(certA),
            listOf(fakeBackup("com.example.bad", 20L, setOf(certB)))
        )
        assertTrue(mismatch.hasCertMismatch)
        assertTrue(mismatch.versions.first().isCertMismatch)
    }

    @Test
    fun backupV2RoundTripsAppBackupSettingsAndDrawerHidesAppManagerWhenDisabled() = runBlocking {
        val sourceSettings = AppSettings(
            apkBackupMountId = "smb_kestrel04",
            apkBackupFolderPath = "/Backups/APKs",
            apkBackupFolderLabel = "KESTREL04 • /Backups/APKs",
            apkBackupFolderLayout = ApkBackupFolderLayout.FLAT_FOLDER,
            apkAutoBackupMode = ApkAutoBackupMode.SIDELOADED_AND_OBTAINIUM,
            apkBackupVersionsToKeep = ApkBackupVersionsToKeep.KEEP_5,
            apkBackupIncludeObb = true,
            apkBackupIncludeExternalData = true,
            apkBackupIncludeRootData = false,
            apkBackupRequireWifiForRemote = false,
            apkBackupStarredPackages = setOf("com.example.alpha", "com.example.beta")
        )
        val sourceDs = TestAppBackupDataSource(sourceSettings)
        val targetDs = TestAppBackupDataSource(AppSettings())
        val archive = SuiteBackupManager(sourceDs).exportBackupBytes(
            passphrase = "TestBackupPassword!2027".toCharArray(),
            includeServerCredentials = false,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1
        )
        SuiteBackupManager(targetDs).restoreBackupBytes(
            archiveBytes = archive,
            passphrase = "TestBackupPassword!2027".toCharArray(),
            restoreMode = BackupRestoreMode.REPLACE,
            importServerCredentials = false
        )
        val restored = targetDs.appSettings
        assertEquals("smb_kestrel04", restored.apkBackupMountId)
        assertEquals("/Backups/APKs", restored.apkBackupFolderPath)
        assertEquals("KESTREL04 • /Backups/APKs", restored.apkBackupFolderLabel)
        assertEquals(ApkBackupFolderLayout.FLAT_FOLDER, restored.apkBackupFolderLayout)
        assertEquals(ApkAutoBackupMode.SIDELOADED_AND_OBTAINIUM, restored.apkAutoBackupMode)
        assertEquals(ApkBackupVersionsToKeep.KEEP_5, restored.apkBackupVersionsToKeep)
        assertTrue(restored.apkBackupIncludeObb)
        assertTrue(restored.apkBackupIncludeExternalData)
        assertFalse(restored.apkBackupIncludeRootData)
        assertFalse(restored.apkBackupRequireWifiForRemote)
        assertEquals(setOf("com.example.alpha", "com.example.beta"), restored.apkBackupStarredPackages)

        // Drawer registry visibility check
        assertNotNull(DrawerDestinationRegistry.findItemByRouteOrId(DrawerDestinationRegistry.ITEM_APP_MANAGER))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("app_manager?tab=backups", AppSettings()))
        val hidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.APP_MANAGER.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("app_manager?tab=installed", hidden))

        // Live Logcat parser & filters
        val line1 = LiveLogcatParser.parseLine(1L, "01-01 16:40:02.123  1234  5678 W AppMgr  : com.example.alpha warning")
        val line2 = LiveLogcatParser.parseLine(2L, "01-01 16:40:02.200  1234  5678 D NetSvc  : debug heartbeat")
        assertEquals(LogcatLevel.WARN, line1.level)
        assertEquals("AppMgr", line1.tag)
        val filtered = LiveLogcatParser.filterLines(
            listOf(line1, line2),
            LogcatFilterState(minLevel = LogcatLevel.INFO, tagQuery = "app", packageQuery = "com.example.alpha", textQuery = "warning")
        )
        assertEquals(listOf(line1), filtered)
    }

    private fun fakeInstalled(pkg: String, versionCode: Long, isSystem: Boolean, installer: String?) =
        InstalledAppRecord(
            packageName = pkg,
            appLabel = pkg,
            versionName = "$versionCode.0",
            versionCode = versionCode,
            minSdkVersion = 31,
            targetSdkVersion = 37,
            isSystemApp = isSystem,
            isEnabled = true,
            isSplitApp = false,
            splitCount = 1,
            baseApkPath = "/data/app/$pkg/base.apk",
            splitApkPaths = emptyList(),
            totalApkSizeBytes = 1024L,
            firstInstallTimeMs = 100L,
            lastUpdateTimeMs = 200L,
            installerPackageName = installer,
            installSourceKind = if (isSystem) AppInstallSourceKind.SYSTEM else AppInstallSourceKind.SIDELOADED
        )

    private fun fakeBackup(pkg: String, versionCode: Long, certs: Set<String> = emptySet()) =
        BackedUpApkVersion(
            packageName = pkg,
            appLabel = pkg,
            versionName = "$versionCode.0",
            versionCode = versionCode,
            fileName = "${pkg}_v${versionCode}.0_($versionCode).apk",
            archivePath = "/backups/$pkg/${pkg}_v${versionCode}.0_($versionCode).apk",
            mountId = "local_primary",
            extension = "apk",
            sizeBytes = 2048L,
            modifiedMs = 500L,
            certSha256s = certs
        )

    private fun writeSyntheticApk(outFile: File, entryName: String, entryBytes: ByteArray) {
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            val e = ZipEntry(entryName)
            zos.putNextEntry(e)
            zos.write(entryBytes)
            zos.closeEntry()
        }
    }

    /** Builds a valid minimal little-endian ELF64 binary with one `PT_LOAD` segment at [alignBytes]. */
    private fun buildSyntheticElf64(alignBytes: Long): ByteArray {
        val bytes = ByteArray(128)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0x7F.toByte()
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // ELFCLASS64
        bytes[5] = 1 // ELFDATA2LSB
        bb.putLong(32, 64L) // e_phoff
        bb.putShort(54, 56.toShort()) // e_phentsize
        bb.putShort(56, 1.toShort()) // e_phnum
        // PT_LOAD entry at offset 64
        bb.putInt(64 + 0, 1) // p_type = PT_LOAD
        bb.putLong(64 + 8, 0L) // p_offset
        bb.putLong(64 + 16, alignBytes) // p_vaddr (congruent mod 16384 when alignBytes == 16384)
        bb.putLong(64 + 48, alignBytes) // p_align
        return bytes
    }

    private class TestAppBackupDataSource(
        var appSettings: AppSettings
    ) : com.danielsapps.suite1337.core.backup.SuiteBackupDataSource {
        private val syncDao = InMemoryFolderSyncDao()
        private val serverRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())

        override suspend fun readAppSettings(): AppSettings = appSettings
        override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) {
            appSettings = restored
        }
        override suspend fun readSyncProfiles(): List<SyncProfileEntity> = syncDao.getAllProfiles()
        override suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int = 0
        override suspend fun exportEnhancerPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun exportMediaPresets(): ImmichJsonObject = ImmichJsonObject(emptyMap())
        override suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int = 0
        override suspend fun exportCustomModelsManifest(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun listMissingCustomModelWeights(): List<String> = emptyList()
        override suspend fun exportWorkflowPresets(): ImmichJsonArray = ImmichJsonArray(emptyList())
        override suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int = 0
        override suspend fun readServerConfigs() = serverRepo.configsFlow.value.values.toList()
        override suspend fun writeServerConfigs(configs: List<com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig>, merge: Boolean): Int = 0
    }
}
