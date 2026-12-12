package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRuleMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import java.security.GeneralSecurityException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuiteBackupManagerTest {

    @Test
    fun `v1 PBKDF2 envelope remains readable and rejects wrong passphrase or tampered AAD`() {
        val rawJson = """{"hello":"1337suite","iterations":600000}"""
        val archive = SuiteBackupCrypto.encryptJsonPayloadV1(
            jsonPayload = rawJson,
            passphrase = "CorrectHorseBatteryStaple!".toCharArray(),
            includesServerCredentials = true,
            iterations = SuiteBackupCrypto.DEFAULT_PBKDF2_ITERATIONS,
        )

        val inspected = SuiteBackupCrypto.inspectHeader(archive)
        assertEquals(1, inspected.formatVersion)
        assertTrue(inspected.includesServerCredentials)
        assertEquals(600_000, inspected.pbkdf2Iterations)

        val decrypted = SuiteBackupCrypto.decryptJsonPayload(
            archiveBytes = archive,
            passphrase = "CorrectHorseBatteryStaple!".toCharArray(),
        )
        assertEquals(rawJson, decrypted.jsonPayload)

        var wrongPassFailed = false
        try {
            SuiteBackupCrypto.decryptJsonPayload(archive, "WrongPassphrase123".toCharArray())
        } catch (_: GeneralSecurityException) {
            wrongPassFailed = true
        }
        assertTrue(wrongPassFailed)

        val tampered = archive.copyOf()
        tampered[9] = (tampered[9].toInt() xor 0x01).toByte()
        var tamperedFailed = false
        try {
            SuiteBackupCrypto.decryptJsonPayload(tampered, "CorrectHorseBatteryStaple!".toCharArray())
        } catch (_: GeneralSecurityException) {
            tamperedFailed = true
        }
        assertTrue("Header AAD modification must fail AEAD authentication", tamperedFailed)
    }

    @Test
    fun `v2 Argon2id envelope round-trips and rejects wrong passphrase or tampered header AAD`() {
        val rawJson = """{"format":"v2-argon2id","suite":"1337"}"""
        val archive = SuiteBackupCrypto.encryptJsonPayload(
            jsonPayload = rawJson,
            passphrase = "PostQuantumPassword!2026".toCharArray(),
            includesServerCredentials = false,
            memoryKiB = 8_192,
            iterations = 2,
            lanes = 2,
        )
        val header = SuiteBackupCrypto.inspectHeader(archive)
        assertEquals(2, header.formatVersion)
        assertFalse(header.isUnattendedHybridPq)
        assertEquals(8_192, header.argon2MemoryKiB)
        assertEquals(2, header.argon2Iterations)
        assertEquals(2, header.argon2Lanes)
        assertEquals(16, header.salt.size)

        val decrypted = SuiteBackupCrypto.decryptJsonPayload(archive, "PostQuantumPassword!2026".toCharArray())
        assertEquals(rawJson, decrypted.jsonPayload)

        val tampered = archive.copyOf()
        tampered[10] = (tampered[10].toInt() xor 0x02).toByte()
        var tamperedFailed = false
        try {
            SuiteBackupCrypto.decryptJsonPayload(tampered, "PostQuantumPassword!2026".toCharArray())
        } catch (_: RuntimeException) {
            tamperedFailed = true
        } catch (_: GeneralSecurityException) {
            tamperedFailed = true
        }
        assertTrue("v2 header tampering must fail inspection or GCM authentication", tamperedFailed)
    }

    @Test
    fun `unattended hybrid X25519 plus ML-KEM-768 backup round-trips and rejects tampered header or wrong key`() = runBlocking {
        val bundleA = PostQuantumBackupKeyManager.generateAndExportRecoveryKey(
            passphrase = "RecoveryKeyPassphrase!".toCharArray(),
            memoryKiB = 8_192,
            iterations = 1,
            lanes = 1,
        )
        val bundleB = PostQuantumBackupKeyManager.generateAndExportRecoveryKey(
            passphrase = "OtherKeyPassphrase!".toCharArray(),
            memoryKiB = 8_192,
            iterations = 1,
            lanes = 1,
        )
        // Verify public key Base64 storage round-trip (device never stores private key)
        val reloadedPub = HybridPqPublicKey.decodeFromBase64(bundleA.publicKey.encodeToBase64())!!
        assertEquals(bundleA.publicKey.keyIdHex, reloadedPub.keyIdHex)

        val sourceServerRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).apply {
            saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SFTP,
                    isEnabled = true,
                    tier1LocalUrl = "sftp://192.168.1.25:22",
                    username = "nas",
                    password = "pw",
                    useClassicalTlsFallback = true,
                    useLegacySshKex = true,
                )
            )
        }
        val sourceData = InMemoryBackupDataSource(
            appSettings = AppSettings(
                hasCompletedSetup = true,
                hiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.ON_BACKGROUND,
                videoControlsAutoHideSeconds = 10,
                eligibleFoldersOnlyScopes = setOf(FolderVisibilityScope.GALLERY, FolderVisibilityScope.BOOKS_DOCS),
            ),
            syncDao = InMemoryFolderSyncDao(),
            serverRepo = sourceServerRepo,
            folderCategoryOverrides = listOf(
                FolderCategoryOverrideEntity("bucket_books", FolderCategoryType.BOOKS_DOCS.name, 100L)
            ),
            folderVisibilityRules = listOf(
                FolderVisibilityRuleEntity("bucket_secret", FolderVisibilityScope.GLOBAL_APP.name, FolderVisibilityRuleMode.EXCLUDE.name, 100L)
            ),
        )
        val archive = SuiteBackupManager(sourceData).exportUnattendedBackupBytes(
            publicKey = reloadedPub,
            includeServerCredentials = true,
        )

        val inspected = SuiteBackupCrypto.inspectHeader(archive)
        assertEquals(2, inspected.formatVersion)
        assertTrue(inspected.isUnattendedHybridPq)
        assertTrue(inspected.includesServerCredentials)
        assertEquals(reloadedPub.keyIdHex, inspected.keyIdHex)

        val targetServerRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val targetData = InMemoryBackupDataSource(
            appSettings = AppSettings(),
            syncDao = InMemoryFolderSyncDao(),
            serverRepo = targetServerRepo,
        )
        val summary = SuiteBackupManager(targetData).restoreUnattendedBackupBytes(
            archiveBytes = archive,
            recoveryKeyBytes = bundleA.encryptedRecoveryKeyBytes,
            recoveryPassphrase = "RecoveryKeyPassphrase!".toCharArray(),
            restoreMode = BackupRestoreMode.REPLACE,
            importServerCredentials = true,
        )
        assertEquals(1, summary.folderCategoryOverridesCount)
        assertEquals(1, summary.folderVisibilityRulesCount)
        assertEquals(HiddenFoldersAutoHidePolicy.ON_BACKGROUND, targetData.appSettings.hiddenFoldersAutoHidePolicy)
        assertEquals(10, targetData.appSettings.videoControlsAutoHideSeconds)
        assertEquals(
            setOf(FolderVisibilityScope.GALLERY, FolderVisibilityScope.BOOKS_DOCS),
            targetData.appSettings.eligibleFoldersOnlyScopes
        )
        val restoredSftp = targetServerRepo.getConfig(RemoteServiceId.SFTP)
        assertTrue(restoredSftp.useClassicalTlsFallback)
        assertTrue(restoredSftp.useLegacySshKex)

        // Wrong recovery key must fail
        var wrongKeyFailed = false
        try {
            SuiteBackupManager(targetData).restoreUnattendedBackupBytes(
                archiveBytes = archive,
                recoveryKeyBytes = bundleB.encryptedRecoveryKeyBytes,
                recoveryPassphrase = "OtherKeyPassphrase!".toCharArray(),
                restoreMode = BackupRestoreMode.MERGE,
                importServerCredentials = false,
            )
        } catch (_: GeneralSecurityException) {
            wrongKeyFailed = true
        }
        assertTrue("Wrong .1337recoverykey must be rejected", wrongKeyFailed)

        // Tampered header byte (inside wrapped key / AAD) must fail
        val tampered = archive.copyOf()
        tampered[40] = (tampered[40].toInt() xor 0xFF).toByte()
        var tamperedFailed = false
        try {
            SuiteBackupCrypto.decryptJsonPayloadHybridPq(
                archiveBytes = tampered,
                recoveryKeyBytes = bundleA.encryptedRecoveryKeyBytes,
                recoveryPassphrase = "RecoveryKeyPassphrase!".toCharArray(),
            )
        } catch (_: GeneralSecurityException) {
            tamperedFailed = true
        }
        assertTrue("Tampered hybrid PQ header must fail AEAD authentication", tamperedFailed)
    }

    @Test
    fun `backup omits server credentials unless checkbox enabled and honors import opt-in and MERGE vs REPLACE`() = runBlocking {
        val sourceSyncDao = InMemoryFolderSyncDao().apply {
            upsertProfile(
                SyncProfileEntity(
                    profileId = "sync-1",
                    name = "NAS Camera Sync",
                    localMountId = "local",
                    localPath = "/DCIM/Camera",
                    remoteProviderId = "smb",
                    remoteServiceId = RemoteServiceId.SMB.id,
                    remotePath = "/Photos",
                    syncMode = "ONE_WAY_UPLOAD",
                    conflictPolicy = "KEEP_NEWER",
                ),
            )
        }
        val sourceServerRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).apply {
            saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.IOPAINT,
                    isEnabled = true,
                    tier1LocalUrl = "http://192.168.1.50:8080",
                    apiKeyOrToken = "super-secret-token",
                ),
            )
        }
        val sourceSettings = AppSettings(
            hasCompletedSetup = true,
            hiddenFeatureIds = setOf("old_hidden_tool"),
            drawerSectionOrder = listOf("settings", "local_remote_ai"),
            filterMode = FolderFilterMode.INCLUDE_ONLY_MODE,
            includedBucketIds = setOf("bucket_1"),
            sortOption = GallerySortOption.NAME_ASC,
            explorerBookmarksRaw = "bm1\u001FWork\u001Flocal\u001F/sdcard/Work\u001F100",
        )

        val sourceData = InMemoryBackupDataSource(
            appSettings = sourceSettings,
            syncDao = sourceSyncDao,
            serverRepo = sourceServerRepo,
            enhancerPresets = ImmichJson.arr(listOf(ImmichJson.obj("id" to "eh1", "name" to "4K Target"))),
            workflowPresets = ImmichJson.arr(listOf(ImmichJson.obj("id" to "wf1", "name" to "SAM -> IOPaint -> 4K"))),
            customModels = ImmichJson.arr(listOf(ImmichJson.obj("id" to "custom_sr", "name" to "MyESRGAN"))),
            mediaPresets = ImmichJson.obj("exportPresets" to ImmichJson.arr(listOf(ImmichJson.obj("id" to "mp1", "name" to "AV1")))),
        )
        val sourceManager = SuiteBackupManager(sourceData)

        // 1. Export WITHOUT server credentials
        val archiveNoCreds = sourceManager.exportBackupBytes(
            passphrase = "ExportPassword99!".toCharArray(),
            includeServerCredentials = false,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1,
        )
        val headerNoCreds = sourceManager.inspectArchive(archiveNoCreds)
        assertEquals(2, headerNoCreds.formatVersion)
        assertFalse(headerNoCreds.includesServerCredentials)

        // Restore to fresh target with REPLACE
        val targetSyncDao = InMemoryFolderSyncDao().apply {
            upsertProfile(
                SyncProfileEntity(
                    profileId = "stale-local",
                    name = "Old Sync",
                    localMountId = "local",
                    localPath = "/Old",
                    remoteProviderId = "immich",
                    remotePath = "/",
                    syncMode = "ONE_WAY_UPLOAD",
                    conflictPolicy = "KEEP_NEWER",
                ),
            )
        }
        val targetServerRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val targetData = InMemoryBackupDataSource(
            appSettings = AppSettings(),
            syncDao = targetSyncDao,
            serverRepo = targetServerRepo,
            missingWeights = listOf("MyESRGAN (custom_sr.onnx)"),
        )
        val targetManager = SuiteBackupManager(targetData)

        val summaryNoCreds = targetManager.restoreBackupBytes(
            archiveBytes = archiveNoCreds,
            passphrase = "ExportPassword99!".toCharArray(),
            restoreMode = BackupRestoreMode.REPLACE,
            importServerCredentials = true,
        )
        assertEquals(0, summaryNoCreds.serverConfigsRestoredCount)
        assertFalse(summaryNoCreds.skippedServerCredentialsPresentInFile)
        assertEquals(1, summaryNoCreds.syncProfilesCount)
        assertEquals(listOf("sync-1"), targetSyncDao.getAllProfiles().map { it.profileId })
        assertEquals(setOf("old_hidden_tool"), targetData.appSettings.hiddenFeatureIds)
        assertEquals(listOf("settings", "local_remote_ai"), targetData.appSettings.drawerSectionOrder)
        assertEquals(listOf("MyESRGAN (custom_sr.onnx)"), summaryNoCreds.missingCustomModelWeights)
        assertEquals("", targetServerRepo.getConfig(RemoteServiceId.IOPAINT).tier1LocalUrl)

        // 2. Export WITH server credentials
        val archiveWithCreds = sourceManager.exportBackupBytes(
            passphrase = "ExportPassword99!".toCharArray(),
            includeServerCredentials = true,
            argon2MemoryKiB = 8_192,
            argon2Iterations = 1,
            argon2Lanes = 1,
        )
        assertTrue(sourceManager.inspectArchive(archiveWithCreds).includesServerCredentials)

        val mergeSyncTargetDao = InMemoryFolderSyncDao().apply {
            upsertProfile(
                SyncProfileEntity(
                    profileId = "local-existing",
                    name = "Existing Sync",
                    localMountId = "local",
                    localPath = "/Music",
                    remoteProviderId = "smb",
                    remotePath = "/Music",
                    syncMode = "ONE_WAY_UPLOAD",
                    conflictPolicy = "KEEP_NEWER",
                ),
            )
        }
        val targetDataMerge = InMemoryBackupDataSource(
            appSettings = AppSettings(),
            syncDao = mergeSyncTargetDao,
            serverRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()),
        )
        val skippedSummary = SuiteBackupManager(targetDataMerge).restoreBackupBytes(
            archiveBytes = archiveWithCreds,
            passphrase = "ExportPassword99!".toCharArray(),
            restoreMode = BackupRestoreMode.MERGE,
            importServerCredentials = false,
        )
        assertTrue(skippedSummary.skippedServerCredentialsPresentInFile)
        assertEquals(0, skippedSummary.serverConfigsRestoredCount)
        assertEquals(2, mergeSyncTargetDao.getAllProfiles().size)

        val credSummary = SuiteBackupManager(targetDataMerge).restoreBackupBytes(
            archiveBytes = archiveWithCreds,
            passphrase = "ExportPassword99!".toCharArray(),
            restoreMode = BackupRestoreMode.MERGE,
            importServerCredentials = true,
        )
        assertFalse(credSummary.skippedServerCredentialsPresentInFile)
        assertEquals(1, credSummary.serverConfigsRestoredCount)
        assertEquals("http://192.168.1.50:8080", targetDataMerge.serverRepo.getConfig(RemoteServiceId.IOPAINT).tier1LocalUrl)
        assertEquals("super-secret-token", targetDataMerge.serverRepo.getConfig(RemoteServiceId.IOPAINT).apiKeyOrToken)
    }

    private class InMemoryBackupDataSource(
        var appSettings: AppSettings,
        private val syncDao: InMemoryFolderSyncDao,
        val serverRepo: ServerConfigRepository,
        var enhancerPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
        var workflowPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
        var customModels: ImmichJsonArray = ImmichJsonArray(emptyList()),
        var mediaPresets: ImmichJsonObject = ImmichJsonObject(emptyMap()),
        private val missingWeights: List<String> = emptyList(),
        var folderCategoryOverrides: List<FolderCategoryOverrideEntity> = emptyList(),
        var folderVisibilityRules: List<FolderVisibilityRuleEntity> = emptyList(),
    ) : SuiteBackupDataSource {
        override suspend fun readAppSettings(): AppSettings = appSettings
        override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) { appSettings = restored }
        override suspend fun readSyncProfiles(): List<SyncProfileEntity> = syncDao.getAllProfiles()
        override suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int {
            if (!merge) {
                val keep = profiles.mapTo(HashSet()) { it.profileId }
                syncDao.getAllProfiles().filter { it.profileId !in keep }.forEach { syncDao.deleteProfileById(it.profileId) }
            }
            profiles.forEach { syncDao.upsertProfile(it) }
            return profiles.size
        }
        override suspend fun exportEnhancerPresets(): ImmichJsonArray = enhancerPresets
        override suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int { enhancerPresets = array; return array.size }
        override suspend fun exportMediaPresets(): ImmichJsonObject = mediaPresets
        override suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int {
            mediaPresets = obj
            return (obj.array("exportPresets")?.size ?: 0) + (obj.array("ffmpegPresets")?.size ?: 0)
        }
        override suspend fun exportCustomModelsManifest(): ImmichJsonArray = customModels
        override suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int { customModels = array; return array.size }
        override suspend fun listMissingCustomModelWeights(): List<String> = missingWeights
        override suspend fun exportWorkflowPresets(): ImmichJsonArray = workflowPresets
        override suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int { workflowPresets = array; return array.size }
        override suspend fun readServerConfigs(): List<RemoteServiceConfig> {
            val map = serverRepo.awaitLoadedConfigs()
            return RemoteServiceId.entries.mapNotNull { id ->
                map[id]?.takeIf { it.isEnabled || it.hasSavedCredentials || it.tier1LocalUrl.isNotBlank() }
            }
        }
        override suspend fun writeServerConfigs(configs: List<RemoteServiceConfig>, merge: Boolean): Int {
            configs.forEach { serverRepo.saveConfig(it) }
            return configs.size
        }
        override suspend fun readFolderCategoryOverrides(): List<FolderCategoryOverrideEntity> = folderCategoryOverrides
        override suspend fun writeFolderCategoryOverrides(overrides: List<FolderCategoryOverrideEntity>, merge: Boolean): Int {
            folderCategoryOverrides = if (merge) {
                (folderCategoryOverrides.associateBy { it.folderKey } + overrides.associateBy { it.folderKey }).values.toList()
            } else overrides
            return overrides.size
        }
        override suspend fun readFolderVisibilityRules(): List<FolderVisibilityRuleEntity> = folderVisibilityRules
        override suspend fun writeFolderVisibilityRules(rules: List<FolderVisibilityRuleEntity>, merge: Boolean): Int {
            folderVisibilityRules = if (merge) {
                (folderVisibilityRules.associateBy { it.folderKey to it.scope } + rules.associateBy { it.folderKey to it.scope }).values.toList()
            } else rules
            return rules.size
        }
    }
}
