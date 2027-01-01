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
}

class AndroidSuiteBackupDataSource(
    private val settingsPreferences: AppSettingsPreferences,
    private val folderSyncDao: FolderSyncDao,
    private val presetRepository: PresetRepository,
    private val localAiModelRepository: LocalAiModelRepository,
    private val workflowPresetRepository: WorkflowPresetRepository,
    private val serverConfigRepository: ServerConfigRepository,
    private val podcastDao: com.danielsapps.suite1337.data.local.PodcastDao? = null,
    private val lutRepository: com.danielsapps.suite1337.core.studio.color.LutRepository? = null,
    private val externalAutomationManager: com.danielsapps.suite1337.core.automation.ExternalAutomationManager? = null,
    private val folderRulesDao: FolderRulesDao? = null,
    private val internetRadioDao: InternetRadioDao? = null,
    private val onRadioRestoredCallback: (suspend () -> Unit)? = null,
    private val audiobookDao: AudiobookDao? = null,
    private val includedNetworkGalleryFolderDao: IncludedNetworkGalleryFolderDao? = null,
    private val readAlongDao: ReadAlongDao? = null,
    private val pdfSignatureStampVault: com.danielsapps.suite1337.core.pdf.security.PdfSignatureStampVault? = null,
    private val photoLookRepository: com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository? = null,
) : SuiteBackupDataSource {

    override suspend fun readAppSettings(): AppSettings =
        settingsPreferences.awaitLoadedSettings()

    override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) {
        settingsPreferences.applyBackupSnapshot(restored = restored, mergeCollections = mergeCollections)
    }

    override suspend fun readSyncProfiles(): List<SyncProfileEntity> =
        folderSyncDao.getAllProfiles()

    override suspend fun writeSyncProfiles(profiles: List<SyncProfileEntity>, merge: Boolean): Int {
        folderSyncDao.replaceProfilesTransactional(profiles, merge = merge)
        return profiles.size
    }

    override suspend fun exportEnhancerPresets(): ImmichJsonArray =
        presetRepository.exportEnhancerPresetsImmichArray()

    override suspend fun importEnhancerPresets(array: ImmichJsonArray, merge: Boolean): Int =
        presetRepository.importEnhancerPresetsImmichArray(array, merge = merge)

    override suspend fun exportMediaPresets(): ImmichJsonObject =
        presetRepository.exportMediaPresetsImmichObj()

    override suspend fun importMediaPresets(obj: ImmichJsonObject, merge: Boolean): Int {
        val (exportCount, ffmpegCount) = presetRepository.importMediaPresetsImmichObj(obj, merge = merge)
        return exportCount + ffmpegCount
    }

    override suspend fun exportCustomModelsManifest(): ImmichJsonArray =
        localAiModelRepository.exportCustomModelsManifestJson()

    override suspend fun importCustomModelsManifest(array: ImmichJsonArray, merge: Boolean): Int =
        localAiModelRepository.importCustomModelsManifestJson(array, merge = merge)

    override suspend fun listMissingCustomModelWeights(): List<String> =
        localAiModelRepository.listMissingCustomManifestModels()

    override suspend fun exportWorkflowPresets(): ImmichJsonArray =
        workflowPresetRepository.exportCustomPresetsImmichArray()

    override suspend fun importWorkflowPresets(array: ImmichJsonArray, merge: Boolean): Int =
        workflowPresetRepository.importCustomPresetsImmichArray(array, merge = merge)

    override suspend fun readServerConfigs(): List<RemoteServiceConfig> {
        val map = serverConfigRepository.awaitLoadedConfigs()
        return RemoteServiceId.entries.mapNotNull { id ->
            map[id]?.takeIf { cfg ->
                cfg.isEnabled ||
                    cfg.hasSavedCredentials ||
                    cfg.tier1LocalUrl.isNotBlank() ||
                    cfg.tier2HostedUrl.isNotBlank() ||
                    cfg.jellyfinUserId.isNotBlank() ||
                    cfg.absDefaultLibraryId.isNotBlank() ||
                    cfg.customHeadersRaw.isNotBlank()
            }
        }
    }

    override suspend fun writeServerConfigs(configs: List<RemoteServiceConfig>, merge: Boolean): Int {
        val byId = configs.associateBy { it.serviceId }
        if (!merge) {
            for (serviceId in RemoteServiceId.entries) {
                if (serviceId !in byId) {
                    serverConfigRepository.saveConfig(RemoteServiceConfig(serviceId = serviceId))
                }
            }
        }
        for (cfg in configs) {
            serverConfigRepository.saveConfig(cfg)
        }
        return configs.size
    }

    override suspend fun readExtraServerProfiles(): List<SavedRemoteServerProfile> =
        serverConfigRepository.awaitLoadedExtraProfiles()

    override suspend fun writeExtraServerProfiles(
        profiles: List<SavedRemoteServerProfile>,
        merge: Boolean
    ): Int {
        if (!merge) {
            val keepIds = profiles.map { it.profileId }.toSet()
            serverConfigRepository.awaitLoadedExtraProfiles()
                .filter { it.profileId !in keepIds }
                .forEach { serverConfigRepository.removeExtraProfile(it.profileId) }
        }
        profiles.forEach { p ->
            serverConfigRepository.saveExtraProfile(p.profileId, p.config)
        }
        return profiles.size
    }

    override suspend fun exportPodcastOpml(): String {
        val dao = podcastDao ?: return ""
        val shows = dao.getAllShows()
        return if (shows.isEmpty()) "" else com.danielsapps.suite1337.core.music.podcasts.OpmlCodec.exportOpml(shows)
    }

    override suspend fun importPodcastOpml(opmlXml: String, merge: Boolean): Int {
        val dao = podcastDao ?: return 0
        if (opmlXml.isBlank()) return 0
        val subs = runCatching {
            com.danielsapps.suite1337.core.music.podcasts.OpmlCodec.parseOpml(opmlXml)
        }.getOrDefault(emptyList())
        if (!merge) {
            dao.deleteAllShows()
        }
        var count = 0
        for (sub in subs) {
            val existing = dao.getShow(sub.feedUrl)
            if (existing == null) {
                dao.upsertShow(
                    com.danielsapps.suite1337.data.local.PodcastShowEntity(
                        feedUrl = sub.feedUrl,
                        title = sub.title,
                        websiteUrl = sub.htmlUrl,
                        isSubscribed = true
                    )
                )
                count++
            } else if (!merge) {
                dao.upsertShow(existing.copy(title = sub.title, websiteUrl = sub.htmlUrl, isSubscribed = true))
                count++
            }
        }
        return count
    }

    override suspend fun exportCustomLuts(): ImmichJsonArray =
        lutRepository?.exportCustomLutsJson() ?: ImmichJsonArray(emptyList())

    override suspend fun importCustomLuts(array: ImmichJsonArray, merge: Boolean): Int =
        lutRepository?.importCustomLutsJson(array, merge = merge) ?: 0

    override suspend fun readAutomationToken(): String? =
        externalAutomationManager?.getTokenOrNull()

    override suspend fun writeAutomationToken(token: String) {
        externalAutomationManager?.setRestoredToken(token)
    }

    override suspend fun readFolderCategoryOverrides(): List<FolderCategoryOverrideEntity> =
        folderRulesDao?.getAllCategoryOverrides().orEmpty()

    override suspend fun writeFolderCategoryOverrides(
        overrides: List<FolderCategoryOverrideEntity>,
        merge: Boolean
    ): Int {
        val dao = folderRulesDao ?: return 0
        dao.replaceCategoryOverridesChunked(overrides, merge = merge)
        return overrides.size
    }

    override suspend fun readFolderVisibilityRules(): List<FolderVisibilityRuleEntity> =
        folderRulesDao?.getAllVisibilityRules().orEmpty()

    override suspend fun writeFolderVisibilityRules(
        rules: List<FolderVisibilityRuleEntity>,
        merge: Boolean
    ): Int {
        val dao = folderRulesDao ?: return 0
        dao.replaceVisibilityRulesChunked(rules, merge = merge)
        return rules.size
    }

    override suspend fun readRadioStations(): List<RadioStationEntity> =
        internetRadioDao?.getAllStations().orEmpty()

    override suspend fun writeRadioStations(stations: List<RadioStationEntity>, merge: Boolean): Int {
        val dao = internetRadioDao ?: return 0
        dao.replaceStationsChunked(stations, merge = merge)
        return stations.size
    }

    override suspend fun readRadioSongHistory(): List<RadioSongHistoryEntity> =
        internetRadioDao?.getRecentSongHistory(limit = 2000).orEmpty()

    override suspend fun writeRadioSongHistory(entries: List<RadioSongHistoryEntity>, merge: Boolean): Int {
        val dao = internetRadioDao ?: return 0
        dao.replaceSongHistoryChunked(entries, merge = merge)
        return entries.size
    }

    override suspend fun readRadioAlarms(): List<RadioAlarmEntity> =
        internetRadioDao?.getAllAlarms().orEmpty()

    override suspend fun writeRadioAlarms(alarms: List<RadioAlarmEntity>, merge: Boolean): Int {
        val dao = internetRadioDao ?: return 0
        dao.replaceAlarmsChunked(alarms, merge = merge)
        return alarms.size
    }

    override suspend fun readRadioSchedules(): List<RadioScheduleEntity> =
        internetRadioDao?.getAllSchedules().orEmpty()

    override suspend fun writeRadioSchedules(schedules: List<RadioScheduleEntity>, merge: Boolean): Int {
        val dao = internetRadioDao ?: return 0
        dao.replaceSchedulesChunked(schedules, merge = merge)
        return schedules.size
    }

    override suspend fun onRadioAlarmsAndSchedulesRestored() {
        onRadioRestoredCallback?.invoke()
    }

    override suspend fun readAudiobookTimelines(): List<AudiobookBookTimelineEntity> =
        audiobookDao?.getAllTimelines().orEmpty()

    override suspend fun writeAudiobookTimelines(
        timelines: List<AudiobookBookTimelineEntity>,
        merge: Boolean
    ): Int {
        val dao = audiobookDao ?: return 0
        dao.replaceTimelinesChunked(timelines, merge = merge)
        return timelines.size
    }

    override suspend fun readAudiobookCharacterNotes(): List<AudiobookCharacterNoteEntity> =
        audiobookDao?.getAllCharacterNotes().orEmpty()

    override suspend fun writeAudiobookCharacterNotes(
        notes: List<AudiobookCharacterNoteEntity>,
        merge: Boolean
    ): Int {
        val dao = audiobookDao ?: return 0
        dao.replaceCharacterNotesChunked(notes, merge = merge)
        return notes.size
    }

    override suspend fun readAudiobookCompanionLinks(): List<AudiobookCompanionLinkEntity> =
        readAlongDao?.getAllCompanionLinks().orEmpty()

    override suspend fun writeAudiobookCompanionLinks(
        links: List<AudiobookCompanionLinkEntity>,
        merge: Boolean
    ): Int {
        val dao = readAlongDao ?: return 0
        dao.replaceCompanionLinksChunked(links, merge = merge)
        return links.size
    }

    override suspend fun exportIncludedNetworkGalleryFolders(): List<IncludedNetworkGalleryFolderEntity> =
        includedNetworkGalleryFolderDao?.getAll().orEmpty()

    override suspend fun restoreIncludedNetworkGalleryFolders(
        items: List<IncludedNetworkGalleryFolderEntity>,
        merge: Boolean
    ): Int {
        val dao = includedNetworkGalleryFolderDao ?: return 0
        dao.restoreFromBackup(items, merge = merge)
        return items.size
    }

    override suspend fun exportPdfVectorSignaturesJson(): String =
        pdfSignatureStampVault?.exportBackupJson().orEmpty()

    override suspend fun restorePdfVectorSignaturesJson(rawJson: String, merge: Boolean): Int =
        pdfSignatureStampVault?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun exportPhotoLooksJson(): String =
        photoLookRepository?.exportBackupJson().orEmpty()

    override suspend fun restorePhotoLooksJson(rawJson: String, merge: Boolean): Int =
        photoLookRepository?.importBackupJson(rawJson, merge = merge) ?: 0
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
