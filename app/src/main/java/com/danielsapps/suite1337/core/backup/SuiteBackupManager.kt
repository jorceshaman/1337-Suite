package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.workflow.WorkflowPresetRepository
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity
import com.danielsapps.suite1337.data.local.AudiobookDao
import com.danielsapps.suite1337.data.local.ReadAlongDao
import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderRulesDao
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import com.danielsapps.suite1337.data.presets.PresetRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Arrays

interface SuiteBackupDataSource {
    suspend fun readAppSettings(): AppSettings
    suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean)

    suspend fun readSyncProfiles(): List<SyncProfileEntity>
    suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int

    suspend fun exportEnhancerPresets(): ImmichJsonArray
    suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int

    suspend fun exportMediaPresets(): ImmichJsonObject
    suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int

    suspend fun exportCustomModelsManifest(): ImmichJsonArray
    suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int
    suspend fun listMissingCustomModelWeights(): List<String>

    suspend fun exportWorkflowPresets(): ImmichJsonArray
    suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int

    suspend fun readServerConfigs(): List<RemoteServiceConfig>
    suspend fun writeServerConfigs(configs: List<RemoteServiceConfig>, merge: Boolean): Int

    suspend fun readExtraServerProfiles(): List<SavedRemoteServerProfile> = emptyList()
    suspend fun writeExtraServerProfiles(profiles: List<SavedRemoteServerProfile>, merge: Boolean): Int = 0

    suspend fun exportPodcastOpml(): String = ""
    suspend fun importPodcastOpml(opmlXml: String, merge: Boolean): Int = 0

    suspend fun exportCustomLuts(): ImmichJsonArray = ImmichJsonArray(emptyList())
    suspend fun importCustomLuts(array: ImmichJsonArray, merge: Boolean): Int = 0

    suspend fun readAutomationToken(): String? = null
    suspend fun writeAutomationToken(token: String) = Unit

    suspend fun readFolderCategoryOverrides(): List<FolderCategoryOverrideEntity> = emptyList()
    suspend fun writeFolderCategoryOverrides(overrides: List<FolderCategoryOverrideEntity>, merge: Boolean): Int = 0

    suspend fun readFolderVisibilityRules(): List<FolderVisibilityRuleEntity> = emptyList()
    suspend fun writeFolderVisibilityRules(rules: List<FolderVisibilityRuleEntity>, merge: Boolean): Int = 0

    suspend fun readRadioStations(): List<RadioStationEntity> = emptyList()
    suspend fun writeRadioStations(stations: List<RadioStationEntity>, merge: Boolean): Int = 0

    suspend fun readRadioSongHistory(): List<RadioSongHistoryEntity> = emptyList()
    suspend fun writeRadioSongHistory(entries: List<RadioSongHistoryEntity>, merge: Boolean): Int = 0

    suspend fun readRadioAlarms(): List<RadioAlarmEntity> = emptyList()
    suspend fun writeRadioAlarms(alarms: List<RadioAlarmEntity>, merge: Boolean): Int = 0

    suspend fun readRadioSchedules(): List<RadioScheduleEntity> = emptyList()
    suspend fun writeRadioSchedules(schedules: List<RadioScheduleEntity>, merge: Boolean): Int = 0

    suspend fun onRadioAlarmsAndSchedulesRestored() = Unit

    suspend fun readAudiobookTimelines(): List<AudiobookBookTimelineEntity> = emptyList()
    suspend fun writeAudiobookTimelines(timelines: List<AudiobookBookTimelineEntity>, merge: Boolean): Int = 0

    suspend fun readAudiobookCharacterNotes(): List<AudiobookCharacterNoteEntity> = emptyList()
    suspend fun writeAudiobookCharacterNotes(notes: List<AudiobookCharacterNoteEntity>, merge: Boolean): Int = 0

    suspend fun readAudiobookCompanionLinks(): List<AudiobookCompanionLinkEntity> = emptyList()
    suspend fun writeAudiobookCompanionLinks(links: List<AudiobookCompanionLinkEntity>, merge: Boolean): Int = 0

    suspend fun exportIncludedNetworkGalleryFolders(): List<IncludedNetworkGalleryFolderEntity> = emptyList()
    suspend fun restoreIncludedNetworkGalleryFolders(
        items: List<IncludedNetworkGalleryFolderEntity>,
        merge: Boolean
    ): Int = 0

    suspend fun exportPdfVectorSignaturesJson(): String = ""
    suspend fun restorePdfVectorSignaturesJson(rawJson: String, merge: Boolean): Int = 0

    suspend fun exportPhotoLooksJson(): String = ""
    suspend fun restorePhotoLooksJson(rawJson: String, merge: Boolean): Int = 0

    suspend fun exportSmartOpenWithJson(): String = ""
    suspend fun restoreSmartOpenWithJson(rawJson: String, merge: Boolean): Int = 0
    suspend fun onSmartOpenWithRestored() = Unit

    suspend fun exportSystemMaidJson(): String = ""
    suspend fun restoreSystemMaidJson(rawJson: String, merge: Boolean): Int = 0
    suspend fun onSystemMaidRestored() = Unit

    suspend fun exportTelephonyBackupJson(): String = ""
    suspend fun restoreTelephonyBackupJson(rawJson: String, merge: Boolean): Int = 0
    suspend fun onTelephonyBackupRestored() = Unit

    suspend fun exportSshCommandMacrosJson(): String = ""
    suspend fun restoreSshCommandMacrosJson(rawJson: String, merge: Boolean): Int = 0

    suspend fun exportWatchFolderRulesJson(): String = ""
    suspend fun restoreWatchFolderRulesJson(rawJson: String, merge: Boolean): Int = 0
    suspend fun onWatchFolderRulesRestored() = Unit

    suspend fun exportP2pSyncPeersJson(): String = ""
    suspend fun restoreP2pSyncPeersJson(rawJson: String, merge: Boolean): Int = 0
    suspend fun onP2pPeersRestored() = Unit
}

/**
 * Exports and restores encrypted portable `.1337backup` archives:
 * - v1 (`PBKDF2-HMAC-SHA256`, restore compatibility)
 * - v2 Mode `0x01` (`Argon2id` `65536 KiB / 3 / 2`, 16B salt + `AES-256-GCM`)
 * - v2 Mode `0x02` (unattended hybrid `X25519 + ML-KEM-768` + `HKDF-SHA256`)
 */
class SuiteBackupManager(
    private val dataSource: SuiteBackupDataSource,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {

    private suspend fun buildPayload(includeServerCredentials: Boolean): SuiteBackupArchivePayload =
        SuiteBackupArchivePayload(
            exportedAtEpochMs = clockMs(),
            appSettings = dataSource.readAppSettings(),
            syncProfiles = dataSource.readSyncProfiles(),
            aiEnhancerPresets = dataSource.exportEnhancerPresets(),
            mediaPresetsBundle = dataSource.exportMediaPresets(),
            customAiModelsManifest = dataSource.exportCustomModelsManifest(),
            workflowPresets = dataSource.exportWorkflowPresets(),
            serverConfigs = if (includeServerCredentials) dataSource.readServerConfigs() else null,
            extraServerProfiles = if (includeServerCredentials) dataSource.readExtraServerProfiles() else null,
            podcastOpmlXml = dataSource.exportPodcastOpml(),
            customLuts = dataSource.exportCustomLuts(),
            automationSecretToken = if (includeServerCredentials) dataSource.readAutomationToken() else null,
            folderCategoryOverrides = dataSource.readFolderCategoryOverrides(),
            folderVisibilityRules = dataSource.readFolderVisibilityRules(),
            radioStations = dataSource.readRadioStations(),
            radioSongHistory = dataSource.readRadioSongHistory(),
            radioAlarms = dataSource.readRadioAlarms(),
            radioSchedules = dataSource.readRadioSchedules(),
            audiobookTimelines = dataSource.readAudiobookTimelines(),
            audiobookCharacterNotes = dataSource.readAudiobookCharacterNotes(),
            audiobookCompanionLinks = dataSource.readAudiobookCompanionLinks(),
            includedNetworkGalleryFolders = dataSource.exportIncludedNetworkGalleryFolders(),
            pdfVectorSignaturesJson = dataSource.exportPdfVectorSignaturesJson(),
            photoLooksJson = dataSource.exportPhotoLooksJson(),
            smartOpenWithJson = dataSource.exportSmartOpenWithJson(),
            systemMaidJson = dataSource.exportSystemMaidJson(),
            telephonyBackupJson = dataSource.exportTelephonyBackupJson(),
            sshCommandMacrosJson = dataSource.exportSshCommandMacrosJson(),
            watchFolderRulesJson = dataSource.exportWatchFolderRulesJson(),
            p2pSyncPeersJson = dataSource.exportP2pSyncPeersJson(),
        )

    private suspend fun applyPayload(
        payload: SuiteBackupArchivePayload,
        restoreMode: BackupRestoreMode,
        importServerCredentials: Boolean,
    ): SuiteRestoreSummary {
        val merge = restoreMode == BackupRestoreMode.MERGE

        dataSource.writeAppSettings(payload.appSettings, mergeCollections = merge)
        val syncCount = dataSource.writeSyncProfiles(payload.syncProfiles, merge = merge)
        val enhancerCount = dataSource.importEnhancerPresets(payload.aiEnhancerPresets, merge = merge)
        val mediaCount = dataSource.importMediaPresets(payload.mediaPresetsBundle, merge = merge)
        val workflowCount = dataSource.importWorkflowPresets(payload.workflowPresets, merge = merge)
        val customModelCount = dataSource.importCustomModelsManifest(payload.customAiModelsManifest, merge = merge)
        val missingWeights = dataSource.listMissingCustomModelWeights()
        val podcastCount = dataSource.importPodcastOpml(payload.podcastOpmlXml, merge = merge)
        val lutCount = dataSource.importCustomLuts(payload.customLuts, merge = merge)
        val catCount = dataSource.writeFolderCategoryOverrides(payload.folderCategoryOverrides, merge = merge)
        val visCount = dataSource.writeFolderVisibilityRules(payload.folderVisibilityRules, merge = merge)
        val radioStationsCount = dataSource.writeRadioStations(payload.radioStations, merge = merge)
        val radioHistoryCount = dataSource.writeRadioSongHistory(payload.radioSongHistory, merge = merge)
        val radioAlarmsCount = dataSource.writeRadioAlarms(payload.radioAlarms, merge = merge)
        val radioSchedulesCount = dataSource.writeRadioSchedules(payload.radioSchedules, merge = merge)
        val audiobookTimelinesCount = dataSource.writeAudiobookTimelines(payload.audiobookTimelines, merge = merge)
        val audiobookNotesCount = dataSource.writeAudiobookCharacterNotes(payload.audiobookCharacterNotes, merge = merge)
        val audiobookLinksCount = dataSource.writeAudiobookCompanionLinks(payload.audiobookCompanionLinks, merge = merge)
        val includedLanFoldersCount = dataSource.restoreIncludedNetworkGalleryFolders(
            payload.includedNetworkGalleryFolders,
            merge = merge
        )
        val pdfSigsCount = dataSource.restorePdfVectorSignaturesJson(
            payload.pdfVectorSignaturesJson,
            merge = merge
        )
        val photoLooksCount = dataSource.restorePhotoLooksJson(
            payload.photoLooksJson,
            merge = merge
        )
        val smartOpenCount = dataSource.restoreSmartOpenWithJson(
            payload.smartOpenWithJson,
            merge = merge
        )
        runCatching { dataSource.onSmartOpenWithRestored() }
        val systemMaidCount = dataSource.restoreSystemMaidJson(
            payload.systemMaidJson,
            merge = merge
        )
        runCatching { dataSource.onSystemMaidRestored() }
        val telephonyBackupCount = dataSource.restoreTelephonyBackupJson(
            payload.telephonyBackupJson,
            merge = merge
        )
        if (telephonyBackupCount > 0) {
            runCatching { dataSource.onTelephonyBackupRestored() }
        }
        val sshMacrosCount = dataSource.restoreSshCommandMacrosJson(payload.sshCommandMacrosJson, merge = merge)
        val watchRulesCount = dataSource.restoreWatchFolderRulesJson(payload.watchFolderRulesJson, merge = merge)
        runCatching { dataSource.onWatchFolderRulesRestored() }
        val p2pPeersCount = dataSource.restoreP2pSyncPeersJson(payload.p2pSyncPeersJson, merge = merge)
        if (p2pPeersCount > 0) {
            runCatching { dataSource.onP2pPeersRestored() }
        }
        if (radioAlarmsCount > 0 || radioSchedulesCount > 0) {
            runCatching { dataSource.onRadioAlarmsAndSchedulesRestored() }
        }

        val savedServerConfigs = payload.serverConfigs
        val hasServerConfigsInFile = !savedServerConfigs.isNullOrEmpty()
        val restoredServerCount = if (importServerCredentials && savedServerConfigs != null) {
            dataSource.writeServerConfigs(savedServerConfigs, merge = merge)
        } else {
            0
        }
        val extraProfiles = payload.extraServerProfiles
        val restoredExtraCount = if (importServerCredentials && extraProfiles != null) {
            dataSource.writeExtraServerProfiles(extraProfiles, merge = merge)
        } else {
            0
        }
        if (importServerCredentials && !payload.automationSecretToken.isNullOrBlank()) {
            dataSource.writeAutomationToken(payload.automationSecretToken)
        }

        return SuiteRestoreSummary(
            settingsRestored = true,
            enhancerPresetsCount = enhancerCount,
            workflowPresetsCount = workflowCount,
            mediaPresetsCount = mediaCount,
            syncProfilesCount = syncCount,
            customModelEntriesCount = customModelCount,
            missingCustomModelWeights = missingWeights,
            serverConfigsRestoredCount = restoredServerCount + restoredExtraCount,
            skippedServerCredentialsPresentInFile = hasServerConfigsInFile && !importServerCredentials,
            podcastFeedsRestoredCount = podcastCount,
            customLutsRestoredCount = lutCount,
            folderCategoryOverridesCount = catCount,
            folderVisibilityRulesCount = visCount,
            radioStationsRestoredCount = radioStationsCount,
            radioSongHistoryRestoredCount = radioHistoryCount,
            radioAlarmsRestoredCount = radioAlarmsCount,
            radioSchedulesRestoredCount = radioSchedulesCount,
            audiobookTimelinesRestoredCount = audiobookTimelinesCount,
            audiobookCharacterNotesRestoredCount = audiobookNotesCount,
            audiobookCompanionLinksRestoredCount = audiobookLinksCount,
            includedNetworkGalleryFoldersRestoredCount = includedLanFoldersCount,
            pdfVectorSignaturesRestoredCount = pdfSigsCount,
            photoLooksRestoredCount = photoLooksCount,
            smartOpenWithRestoredCount = smartOpenCount,
            systemMaidRestoredCount = systemMaidCount,
            telephonyBackupRestoredCount = telephonyBackupCount,
            sshCommandMacrosRestoredCount = sshMacrosCount,
            watchFolderRulesRestoredCount = watchRulesCount,
            p2pSyncPeersRestoredCount = p2pPeersCount,
        )
    }

    suspend fun exportBackupBytes(
        passphrase: CharArray,
        includeServerCredentials: Boolean,
        argon2MemoryKiB: Int = SuiteBackupCrypto.DEFAULT_ARGON2_MEMORY_KIB,
        argon2Iterations: Int = SuiteBackupCrypto.DEFAULT_ARGON2_ITERATIONS,
        argon2Lanes: Int = SuiteBackupCrypto.DEFAULT_ARGON2_LANES,
    ): ByteArray = withContext(ioDispatcher) {
        val copyChars = passphrase.copyOf()
        try {
            val json = SuiteBackupJsonCodec.encodePayload(buildPayload(includeServerCredentials))
            SuiteBackupCrypto.encryptJsonPayload(
                jsonPayload = json,
                passphrase = copyChars,
                includesServerCredentials = includeServerCredentials,
                memoryKiB = argon2MemoryKiB,
                iterations = argon2Iterations,
                lanes = argon2Lanes,
            )
        } finally {
            Arrays.fill(copyChars, '\u0000')
        }
    }

    suspend fun exportUnattendedBackupBytes(
        publicKey: HybridPqPublicKey,
        includeServerCredentials: Boolean,
    ): ByteArray = withContext(ioDispatcher) {
        val json = SuiteBackupJsonCodec.encodePayload(buildPayload(includeServerCredentials))
        SuiteBackupCrypto.encryptJsonPayloadHybridPq(
            jsonPayload = json,
            recipientPublicKey = publicKey,
            includesServerCredentials = includeServerCredentials,
        )
    }

    suspend fun exportToOutputStream(
        outputStream: OutputStream,
        passphrase: CharArray,
        includeServerCredentials: Boolean,
    ): Int = withContext(ioDispatcher) {
        val bytes = exportBackupBytes(
            passphrase = passphrase,
            includeServerCredentials = includeServerCredentials,
        )
        outputStream.use { out ->
            out.write(bytes)
            out.flush()
        }
        bytes.size
    }

    suspend fun inspectArchive(bytes: ByteArray): SuiteBackupInspectResult =
        withContext(ioDispatcher) {
            val header = SuiteBackupCrypto.inspectHeader(bytes)
            SuiteBackupInspectResult(
                formatVersion = header.formatVersion,
                includesServerCredentials = header.includesServerCredentials,
                pbkdf2Iterations = header.pbkdf2Iterations,
                isUnattendedHybridPq = header.isUnattendedHybridPq,
                keyIdHex = header.keyIdHex,
                argon2MemoryKiB = header.argon2MemoryKiB,
                argon2Iterations = header.argon2Iterations,
                argon2Lanes = header.argon2Lanes,
            )
        }

    suspend fun readAndInspectStream(inputStream: InputStream): Pair<ByteArray, SuiteBackupInspectResult> =
        withContext(ioDispatcher) {
            val bytes = readBoundedStream(inputStream)
            val info = inspectArchive(bytes)
            bytes to info
        }

    suspend fun restoreBackupBytes(
        archiveBytes: ByteArray,
        passphrase: CharArray,
        restoreMode: BackupRestoreMode,
        importServerCredentials: Boolean,
    ): SuiteRestoreSummary = withContext(ioDispatcher) {
        val copyChars = passphrase.copyOf()
        val decrypted = try {
            SuiteBackupCrypto.decryptJsonPayload(
                archiveBytes = archiveBytes,
                passphrase = copyChars,
            )
        } finally {
            Arrays.fill(copyChars, '\u0000')
        }

        val payload = SuiteBackupJsonCodec.decodePayload(decrypted.jsonPayload)
            ?: throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Corrupt backup payload inside .1337backup archive."
            )
        applyPayload(payload, restoreMode, importServerCredentials)
    }

    suspend fun restoreUnattendedBackupBytes(
        archiveBytes: ByteArray,
        recoveryKeyBytes: ByteArray,
        recoveryPassphrase: CharArray,
        restoreMode: BackupRestoreMode,
        importServerCredentials: Boolean,
    ): SuiteRestoreSummary = withContext(ioDispatcher) {
        val copyChars = recoveryPassphrase.copyOf()
        val decrypted = try {
            SuiteBackupCrypto.decryptJsonPayloadHybridPq(
                archiveBytes = archiveBytes,
                recoveryKeyBytes = recoveryKeyBytes,
                recoveryPassphrase = copyChars,
            )
        } finally {
            Arrays.fill(copyChars, '\u0000')
        }

        val payload = SuiteBackupJsonCodec.decodePayload(decrypted.jsonPayload)
            ?: throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Corrupt backup payload inside unattended .1337backup archive."
            )
        applyPayload(payload, restoreMode, importServerCredentials)
    }

    suspend fun restoreFromInputStream(
        inputStream: InputStream,
        passphrase: CharArray,
        restoreMode: BackupRestoreMode,
        importServerCredentials: Boolean,
    ): SuiteRestoreSummary = withContext(ioDispatcher) {
        val bytes = readBoundedStream(inputStream)
        restoreBackupBytes(
            archiveBytes = bytes,
            passphrase = passphrase,
            restoreMode = restoreMode,
            importServerCredentials = importServerCredentials,
        )
    }

    private fun readBoundedStream(input: InputStream): ByteArray = input.use { stream ->
        com.danielsapps.suite1337.core.storage.BoundedStreams.readOrThrow(stream, MAX_BACKUP_ARCHIVE_BYTES) {
            SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.TOO_LARGE,
                message = "Backup file exceeds maximum supported size (64 MiB)."
            )
        }
    }

    companion object {
        private const val MAX_BACKUP_ARCHIVE_BYTES = 64L * 1024L * 1024L
    }
}
