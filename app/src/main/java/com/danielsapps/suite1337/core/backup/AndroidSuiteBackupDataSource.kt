package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.automation.ExternalAutomationManager
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupConfigRepository
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRuleRepository
import com.danielsapps.suite1337.core.music.podcasts.OpmlCodec
import com.danielsapps.suite1337.core.pdf.security.PdfSignatureStampVault
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.ssh.SshCommandMacroRepository
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository
import com.danielsapps.suite1337.core.sync.p2p.P2pPeerRepository
import com.danielsapps.suite1337.core.system.maid.SystemMaidConfigRepository
import com.danielsapps.suite1337.core.system.openwith.SmartOpenRulesRepository
import com.danielsapps.suite1337.core.workflow.WorkflowPresetRepository
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity
import com.danielsapps.suite1337.data.local.AudiobookDao
import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderRulesDao
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.PodcastDao
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.data.local.ReadAlongDao
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import com.danielsapps.suite1337.data.presets.PresetRepository

/**
 * Production Android implementation of [SuiteBackupDataSource], extracted from [SuiteBackupManager]
 * so both files remain comfortably under 800 lines.
 */
class AndroidSuiteBackupDataSource(
    private val settingsPreferences: AppSettingsPreferences,
    private val folderSyncDao: FolderSyncDao,
    private val presetRepository: PresetRepository,
    private val localAiModelRepository: LocalAiModelRepository,
    private val workflowPresetRepository: WorkflowPresetRepository,
    private val serverConfigRepository: ServerConfigRepository,
    private val podcastDao: PodcastDao? = null,
    private val lutRepository: LutRepository? = null,
    private val externalAutomationManager: ExternalAutomationManager? = null,
    private val folderRulesDao: FolderRulesDao? = null,
    private val internetRadioDao: InternetRadioDao? = null,
    private val onRadioRestoredCallback: (suspend () -> Unit)? = null,
    private val audiobookDao: AudiobookDao? = null,
    private val includedNetworkGalleryFolderDao: IncludedNetworkGalleryFolderDao? = null,
    private val readAlongDao: ReadAlongDao? = null,
    private val pdfSignatureStampVault: PdfSignatureStampVault? = null,
    private val photoLookRepository: PhotoLookRepository? = null,
    private val smartOpenRulesRepository: SmartOpenRulesRepository? = null,
    private val onSmartOpenWithRestoredCallback: (suspend () -> Unit)? = null,
    private val systemMaidConfigRepository: SystemMaidConfigRepository? = null,
    private val onSystemMaidRestoredCallback: (suspend () -> Unit)? = null,
    private val telephonyBackupConfigRepository: TelephonyBackupConfigRepository? = null,
    private val onTelephonyBackupRestoredCallback: (suspend () -> Unit)? = null,
    private val sshCommandMacroRepository: SshCommandMacroRepository? = null,
    private val watchFolderRuleRepository: WatchFolderRuleRepository? = null,
    private val onWatchFolderRulesRestoredCallback: (suspend () -> Unit)? = null,
    private val p2pPeerRepository: P2pPeerRepository? = null,
    private val onP2pPeersRestoredCallback: (suspend () -> Unit)? = null,
) : SuiteBackupDataSource {

    override suspend fun readAppSettings(): AppSettings = settingsPreferences.awaitLoadedSettings()

    override suspend fun writeAppSettings(restored: AppSettings, mergeCollections: Boolean) {
        settingsPreferences.applyBackupSnapshot(restored = restored, mergeCollections = mergeCollections)
    }

    override suspend fun readSyncProfiles(): List<SyncProfileEntity> = folderSyncDao.getAllProfiles()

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
                    cfg.customHeadersRaw.isNotBlank() ||
                    cfg.hasWolMacAddress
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
        configs.forEach { serverConfigRepository.saveConfig(it) }
        return configs.size
    }

    override suspend fun readExtraServerProfiles(): List<SavedRemoteServerProfile> =
        serverConfigRepository.awaitLoadedExtraProfiles()

    override suspend fun writeExtraServerProfiles(profiles: List<SavedRemoteServerProfile>, merge: Boolean): Int {
        if (!merge) {
            val keepIds = profiles.map { it.profileId }.toSet()
            serverConfigRepository.awaitLoadedExtraProfiles()
                .filter { it.profileId !in keepIds }
                .forEach { serverConfigRepository.removeExtraProfile(it.profileId) }
        }
        profiles.forEach { serverConfigRepository.saveExtraProfile(it.profileId, it.config) }
        return profiles.size
    }

    override suspend fun exportPodcastOpml(): String {
        val dao = podcastDao ?: return ""
        val shows = dao.getAllShows()
        return if (shows.isEmpty()) "" else OpmlCodec.exportOpml(shows)
    }

    override suspend fun importPodcastOpml(opmlXml: String, merge: Boolean): Int {
        val dao = podcastDao ?: return 0
        if (opmlXml.isBlank()) return 0
        val subs = runCatching { OpmlCodec.parseOpml(opmlXml) }.getOrDefault(emptyList())
        if (!merge) dao.deleteAllShows()
        var count = 0
        for (sub in subs) {
            val existing = dao.getShow(sub.feedUrl)
            if (existing == null) {
                dao.upsertShow(
                    PodcastShowEntity(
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

    override suspend fun readAutomationToken(): String? = externalAutomationManager?.getTokenOrNull()

    override suspend fun writeAutomationToken(token: String) {
        externalAutomationManager?.setRestoredToken(token)
    }

    override suspend fun readFolderCategoryOverrides(): List<FolderCategoryOverrideEntity> =
        folderRulesDao?.getAllCategoryOverrides().orEmpty()

    override suspend fun writeFolderCategoryOverrides(overrides: List<FolderCategoryOverrideEntity>, merge: Boolean): Int {
        val dao = folderRulesDao ?: return 0
        dao.replaceCategoryOverridesChunked(overrides, merge = merge)
        return overrides.size
    }

    override suspend fun readFolderVisibilityRules(): List<FolderVisibilityRuleEntity> =
        folderRulesDao?.getAllVisibilityRules().orEmpty()

    override suspend fun writeFolderVisibilityRules(rules: List<FolderVisibilityRuleEntity>, merge: Boolean): Int {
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

    override suspend fun writeAudiobookTimelines(timelines: List<AudiobookBookTimelineEntity>, merge: Boolean): Int {
        val dao = audiobookDao ?: return 0
        dao.replaceTimelinesChunked(timelines, merge = merge)
        return timelines.size
    }

    override suspend fun readAudiobookCharacterNotes(): List<AudiobookCharacterNoteEntity> =
        audiobookDao?.getAllCharacterNotes().orEmpty()

    override suspend fun writeAudiobookCharacterNotes(notes: List<AudiobookCharacterNoteEntity>, merge: Boolean): Int {
        val dao = audiobookDao ?: return 0
        dao.replaceCharacterNotesChunked(notes, merge = merge)
        return notes.size
    }

    override suspend fun readAudiobookCompanionLinks(): List<AudiobookCompanionLinkEntity> =
        readAlongDao?.getAllCompanionLinks().orEmpty()

    override suspend fun writeAudiobookCompanionLinks(links: List<AudiobookCompanionLinkEntity>, merge: Boolean): Int {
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

    override suspend fun exportSmartOpenWithJson(): String =
        smartOpenRulesRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreSmartOpenWithJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else smartOpenRulesRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun onSmartOpenWithRestored() {
        onSmartOpenWithRestoredCallback?.invoke()
    }

    override suspend fun exportSystemMaidJson(): String =
        systemMaidConfigRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreSystemMaidJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else systemMaidConfigRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun onSystemMaidRestored() {
        onSystemMaidRestoredCallback?.invoke()
    }

    override suspend fun exportTelephonyBackupJson(): String =
        telephonyBackupConfigRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreTelephonyBackupJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else telephonyBackupConfigRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun onTelephonyBackupRestored() {
        onTelephonyBackupRestoredCallback?.invoke()
    }

    override suspend fun exportSshCommandMacrosJson(): String =
        sshCommandMacroRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreSshCommandMacrosJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else sshCommandMacroRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun exportWatchFolderRulesJson(): String =
        watchFolderRuleRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreWatchFolderRulesJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else watchFolderRuleRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun onWatchFolderRulesRestored() {
        onWatchFolderRulesRestoredCallback?.invoke()
    }

    override suspend fun exportP2pSyncPeersJson(): String =
        p2pPeerRepository?.exportBackupJson().orEmpty()

    override suspend fun restoreP2pSyncPeersJson(rawJson: String, merge: Boolean): Int =
        if (rawJson.isBlank()) 0 else p2pPeerRepository?.importBackupJson(rawJson, merge = merge) ?: 0

    override suspend fun onP2pPeersRestored() {
        onP2pPeersRestoredCallback?.invoke()
    }
}
