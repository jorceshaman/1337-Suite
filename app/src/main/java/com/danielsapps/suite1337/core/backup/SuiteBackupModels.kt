package com.danielsapps.suite1337.core.backup

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity
import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.data.local.SyncProfileEntity

enum class BackupRestoreMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int,
) {
    MERGE(
        labelRes = R.string.backup_mode_merge_label,
        descriptionRes = R.string.backup_mode_merge_desc,
    ),
    REPLACE(
        labelRes = R.string.backup_mode_replace_label,
        descriptionRes = R.string.backup_mode_replace_desc,
    ),
}

data class SuiteBackupInspectResult(
    val formatVersion: Int,
    val includesServerCredentials: Boolean,
    val pbkdf2Iterations: Int = 0,
    val isUnattendedHybridPq: Boolean = false,
    val keyIdHex: String? = null,
    val argon2MemoryKiB: Int = 0,
    val argon2Iterations: Int = 0,
    val argon2Lanes: Int = 0,
)

data class SuiteRestoreSummary(
    val settingsRestored: Boolean,
    val enhancerPresetsCount: Int,
    val workflowPresetsCount: Int,
    val mediaPresetsCount: Int,
    val syncProfilesCount: Int,
    val customModelEntriesCount: Int,
    val missingCustomModelWeights: List<String>,
    val serverConfigsRestoredCount: Int,
    val skippedServerCredentialsPresentInFile: Boolean,
    val podcastFeedsRestoredCount: Int = 0,
    val customLutsRestoredCount: Int = 0,
    val folderCategoryOverridesCount: Int = 0,
    val folderVisibilityRulesCount: Int = 0,
    val radioStationsRestoredCount: Int = 0,
    val radioSongHistoryRestoredCount: Int = 0,
    val radioAlarmsRestoredCount: Int = 0,
    val radioSchedulesRestoredCount: Int = 0,
    val audiobookTimelinesRestoredCount: Int = 0,
    val audiobookCharacterNotesRestoredCount: Int = 0,
    val audiobookCompanionLinksRestoredCount: Int = 0,
    val includedNetworkGalleryFoldersRestoredCount: Int = 0,
    val pdfVectorSignaturesRestoredCount: Int = 0,
    val photoLooksRestoredCount: Int = 0,
    val smartOpenWithRestoredCount: Int = 0,
    val systemMaidRestoredCount: Int = 0,
    val telephonyBackupRestoredCount: Int = 0,
    val sshCommandMacrosRestoredCount: Int = 0,
    val watchFolderRulesRestoredCount: Int = 0,
    val p2pSyncPeersRestoredCount: Int = 0,
)

data class SuiteBackupArchivePayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val appSettings: AppSettings,
    val syncProfiles: List<SyncProfileEntity> = emptyList(),
    val aiEnhancerPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val mediaPresetsBundle: ImmichJsonObject = ImmichJsonObject(emptyMap()),
    val customAiModelsManifest: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val workflowPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val serverConfigs: List<RemoteServiceConfig>? = null,
    val extraServerProfiles: List<SavedRemoteServerProfile>? = null,
    val podcastOpmlXml: String = "",
    val customLuts: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val automationSecretToken: String? = null,
    val folderCategoryOverrides: List<FolderCategoryOverrideEntity> = emptyList(),
    val folderVisibilityRules: List<FolderVisibilityRuleEntity> = emptyList(),
    val radioStations: List<RadioStationEntity> = emptyList(),
    val radioSongHistory: List<RadioSongHistoryEntity> = emptyList(),
    val radioAlarms: List<RadioAlarmEntity> = emptyList(),
    val radioSchedules: List<RadioScheduleEntity> = emptyList(),
    val audiobookTimelines: List<AudiobookBookTimelineEntity> = emptyList(),
    val audiobookCharacterNotes: List<AudiobookCharacterNoteEntity> = emptyList(),
    val audiobookCompanionLinks: List<AudiobookCompanionLinkEntity> = emptyList(),
    val includedNetworkGalleryFolders: List<IncludedNetworkGalleryFolderEntity> = emptyList(),
    val pdfVectorSignaturesJson: String = "",
    val photoLooksJson: String = "",
    val smartOpenWithJson: String = "",
    val systemMaidJson: String = "",
    val telephonyBackupJson: String = "",
    val sshCommandMacrosJson: String = "",
    val watchFolderRulesJson: String = "",
    val p2pSyncPeersJson: String = "",
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

object SuiteBackupJsonCodec {

    fun encodePayload(payload: SuiteBackupArchivePayload): String {
        val root = ImmichJson.obj(
            "schemaVersion" to payload.schemaVersion,
            "exportedAtEpochMs" to payload.exportedAtEpochMs,
            "appSettings" to encodeAppSettings(payload.appSettings),
            "syncProfiles" to ImmichJson.arr(payload.syncProfiles.map(::encodeSyncProfile)),
            "aiEnhancerPresets" to payload.aiEnhancerPresets,
            "mediaPresetsBundle" to payload.mediaPresetsBundle,
            "customAiModelsManifest" to payload.customAiModelsManifest,
            "workflowPresets" to payload.workflowPresets,
            "serverConfigs" to payload.serverConfigs?.let { list ->
                ImmichJson.arr(list.map(::encodeRemoteServiceConfig))
            },
            "extraServerProfiles" to payload.extraServerProfiles?.let { list ->
                ImmichJson.arr(
                    list.map { p ->
                        ImmichJson.obj(
                            "profileId" to p.profileId,
                            "config" to encodeRemoteServiceConfig(p.config)
                        )
                    }
                )
            },
            "podcastOpmlXml" to payload.podcastOpmlXml,
            "customLuts" to payload.customLuts,
            "automationSecretToken" to payload.automationSecretToken,
            "folderCategoryOverrides" to ImmichJson.arr(payload.folderCategoryOverrides.map { r ->
                ImmichJson.obj("folderKey" to r.folderKey, "categoryType" to r.categoryType, "updatedAtMs" to r.updatedAtMs)
            }),
            "folderVisibilityRules" to ImmichJson.arr(payload.folderVisibilityRules.map { r ->
                ImmichJson.obj("folderKey" to r.folderKey, "scope" to r.scope, "ruleMode" to r.ruleMode, "updatedAtMs" to r.updatedAtMs)
            }),
            "radioStations" to SuiteBackupRadioCodec.encodeStations(payload.radioStations),
            "radioSongHistory" to SuiteBackupRadioCodec.encodeSongHistory(payload.radioSongHistory),
            "radioAlarms" to SuiteBackupRadioCodec.encodeAlarms(payload.radioAlarms),
            "radioSchedules" to SuiteBackupRadioCodec.encodeSchedules(payload.radioSchedules),
            "audiobookTimelines" to SuiteBackupAudiobookCodec.encodeTimelines(payload.audiobookTimelines),
            "audiobookCharacterNotes" to SuiteBackupAudiobookCodec.encodeCharacterNotes(payload.audiobookCharacterNotes),
            "audiobookCompanionLinks" to SuiteBackupAudiobookCodec.encodeCompanionLinks(payload.audiobookCompanionLinks),
            "includedNetworkGalleryFolders" to SuiteBackupLanGalleryCodec.encode(payload.includedNetworkGalleryFolders),
            "pdfVectorSignaturesJson" to payload.pdfVectorSignaturesJson,
            "photoLooksJson" to payload.photoLooksJson,
            "smartOpenWithJson" to payload.smartOpenWithJson,
            "systemMaidJson" to payload.systemMaidJson,
            "telephonyBackupJson" to payload.telephonyBackupJson,
            "sshCommandMacrosJson" to payload.sshCommandMacrosJson,
            "watchFolderRulesJson" to payload.watchFolderRulesJson,
            "p2pSyncPeersJson" to payload.p2pSyncPeersJson,
        )
        return ImmichJson.stringify(root)
    }

    fun decodePayload(rawJson: String): SuiteBackupArchivePayload? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val settingsObj = root.obj("appSettings") ?: return null
        val settings = decodeAppSettings(settingsObj)
        val syncProfiles = root.array("syncProfiles")?.objects()
            ?.mapNotNull(::decodeSyncProfile)
            .orEmpty()
        val serverConfigsArr = root.array("serverConfigs")
        val serverConfigs = serverConfigsArr?.objects()?.mapNotNull(::decodeRemoteServiceConfig)
        val extraServerProfiles = root.array("extraServerProfiles")?.objects()?.mapNotNull { entry ->
            val pid = entry.nonBlankString("profileId") ?: return@mapNotNull null
            val cfgObj = entry.obj("config") ?: return@mapNotNull null
            val cfg = decodeRemoteServiceConfig(cfgObj) ?: return@mapNotNull null
            SavedRemoteServerProfile(pid, cfg)
        }
        return SuiteBackupArchivePayload(
            schemaVersion = root.int("schemaVersion") ?: SuiteBackupArchivePayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = root.long("exportedAtEpochMs") ?: 0L,
            appSettings = settings,
            syncProfiles = syncProfiles,
            aiEnhancerPresets = root.array("aiEnhancerPresets") ?: ImmichJsonArray(emptyList()),
            mediaPresetsBundle = root.obj("mediaPresetsBundle") ?: ImmichJsonObject(emptyMap()),
            customAiModelsManifest = root.array("customAiModelsManifest") ?: ImmichJsonArray(emptyList()),
            workflowPresets = root.array("workflowPresets") ?: ImmichJsonArray(emptyList()),
            serverConfigs = serverConfigs,
            extraServerProfiles = extraServerProfiles,
            podcastOpmlXml = root.string("podcastOpmlXml").orEmpty(),
            customLuts = root.array("customLuts") ?: ImmichJsonArray(emptyList()),
            automationSecretToken = root.nonBlankString("automationSecretToken"),
            folderCategoryOverrides = root.array("folderCategoryOverrides")?.objects()?.mapNotNull { o ->
                val key = o.nonBlankString("folderKey") ?: return@mapNotNull null
                val cat = o.nonBlankString("categoryType") ?: return@mapNotNull null
                FolderCategoryOverrideEntity(key, cat, o.long("updatedAtMs") ?: 0L)
            }.orEmpty(),
            folderVisibilityRules = root.array("folderVisibilityRules")?.objects()?.mapNotNull { o ->
                val key = o.nonBlankString("folderKey") ?: return@mapNotNull null
                val scope = o.nonBlankString("scope") ?: return@mapNotNull null
                val mode = o.nonBlankString("ruleMode") ?: return@mapNotNull null
                FolderVisibilityRuleEntity(key, scope, mode, o.long("updatedAtMs") ?: 0L)
            }.orEmpty(),
            radioStations = SuiteBackupRadioCodec.decodeStations(root.array("radioStations")),
            radioSongHistory = SuiteBackupRadioCodec.decodeSongHistory(root.array("radioSongHistory")),
            radioAlarms = SuiteBackupRadioCodec.decodeAlarms(root.array("radioAlarms")),
            radioSchedules = SuiteBackupRadioCodec.decodeSchedules(root.array("radioSchedules")),
            audiobookTimelines = SuiteBackupAudiobookCodec.decodeTimelines(root.array("audiobookTimelines")),
            audiobookCharacterNotes = SuiteBackupAudiobookCodec.decodeCharacterNotes(root.array("audiobookCharacterNotes")),
            audiobookCompanionLinks = SuiteBackupAudiobookCodec.decodeCompanionLinks(root.array("audiobookCompanionLinks")),
            includedNetworkGalleryFolders = SuiteBackupLanGalleryCodec.decode(root.array("includedNetworkGalleryFolders")),
            pdfVectorSignaturesJson = root.string("pdfVectorSignaturesJson").orEmpty(),
            photoLooksJson = root.string("photoLooksJson").orEmpty(),
            smartOpenWithJson = root.string("smartOpenWithJson").orEmpty(),
            systemMaidJson = root.string("systemMaidJson").orEmpty(),
            telephonyBackupJson = root.string("telephonyBackupJson").orEmpty(),
            sshCommandMacrosJson = root.string("sshCommandMacrosJson").orEmpty(),
            watchFolderRulesJson = root.string("watchFolderRulesJson").orEmpty(),
            p2pSyncPeersJson = root.string("p2pSyncPeersJson").orEmpty(),
        )
    }

    fun encodeAppSettings(s: AppSettings): ImmichJsonObject =
        SuiteBackupSettingsCodec.encodeAppSettings(s)

    fun decodeAppSettings(obj: ImmichJsonObject): AppSettings =
        SuiteBackupSettingsCodec.decodeAppSettings(obj)

    fun encodeSyncProfile(p: SyncProfileEntity): ImmichJsonObject = ImmichJson.obj(
        "profileId" to p.profileId,
        "name" to p.name,
        "isEnabled" to p.isEnabled,
        "localMountId" to p.localMountId,
        "localPath" to p.localPath,
        "remoteProviderId" to p.remoteProviderId,
        "remoteServiceId" to p.remoteServiceId,
        "remotePath" to p.remotePath,
        "syncMode" to p.syncMode,
        "conflictPolicy" to p.conflictPolicy,
        "includeGlobsRaw" to p.includeGlobsRaw,
        "excludeGlobsRaw" to p.excludeGlobsRaw,
        "includeRegex" to p.includeRegex,
        "excludeRegex" to p.excludeRegex,
        "minSizeBytes" to p.minSizeBytes,
        "maxSizeBytes" to p.maxSizeBytes,
        "hiddenDotfileRule" to p.hiddenDotfileRule,
        "nomediaRule" to p.nomediaRule,
        "authorizeProtectedVaultFolders" to p.authorizeProtectedVaultFolders,
        "useRecycleBinForLocalDeletes" to p.useRecycleBinForLocalDeletes,
        "circuitBreakerEnabled" to p.circuitBreakerEnabled,
        "circuitBreakerMaxDeletePercent" to p.circuitBreakerMaxDeletePercent,
        "circuitBreakerMaxDeleteCount" to p.circuitBreakerMaxDeleteCount,
        "scheduleIntervalMinutes" to p.scheduleIntervalMinutes,
        "allowMobileData" to p.allowMobileData,
        "tier1LanOnly" to p.tier1LanOnly,
        "requiresCharging" to p.requiresCharging,
        "requiresBatteryNotLow" to p.requiresBatteryNotLow,
        "createdAtMs" to p.createdAtMs,
        "updatedAtMs" to p.updatedAtMs,
        "sourceFolderUrisJson" to p.sourceFolderUrisJson,
        "excludedSubfoldersJson" to p.excludedSubfoldersJson,
        "multiFolderLayoutMode" to p.multiFolderLayoutMode,
        "useHashVerification" to p.useHashVerification,
        "ignoreDuplicateHashFiles" to p.ignoreDuplicateHashFiles,
        "sameNameDifferentHashPolicy" to p.sameNameDifferentHashPolicy,
    )

    fun decodeSyncProfile(obj: ImmichJsonObject): SyncProfileEntity? {
        val id = obj.nonBlankString("profileId") ?: return null
        val name = obj.nonBlankString("name") ?: return null
        val rawLocalPath = obj.string("localPath").orEmpty()
        val rawSourcesJson = obj.string("sourceFolderUrisJson").orEmpty()
        val decodedRoots = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.resolveRoots(
            com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.decodePathListJson(rawSourcesJson),
            rawLocalPath
        )
        val normalizedSourcesJson = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
            .encodePathListJson(decodedRoots)
        val normalizedLocalPath = decodedRoots.firstOrNull() ?: rawLocalPath
        val rawExcludedJson = obj.string("excludedSubfoldersJson").orEmpty()
        val normalizedExcludedJson = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
            .encodePathListJson(
                com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.decodePathListJson(rawExcludedJson)
            )
        val layoutMode = com.danielsapps.suite1337.core.remote.sync.MultiFolderLayoutMode
            .fromName(obj.nonBlankString("multiFolderLayoutMode")).name
        return SyncProfileEntity(
            profileId = id,
            name = name,
            isEnabled = obj.boolean("isEnabled") ?: true,
            localMountId = obj.string("localMountId").orEmpty(),
            localPath = normalizedLocalPath,
            remoteProviderId = obj.string("remoteProviderId").orEmpty(),
            remoteServiceId = obj.nonBlankString("remoteServiceId"),
            remotePath = obj.string("remotePath").orEmpty(),
            syncMode = obj.nonBlankString("syncMode") ?: "ONE_WAY_UPLOAD",
            conflictPolicy = obj.nonBlankString("conflictPolicy") ?: "KEEP_NEWER",
            includeGlobsRaw = obj.string("includeGlobsRaw").orEmpty(),
            excludeGlobsRaw = obj.string("excludeGlobsRaw").orEmpty(),
            includeRegex = obj.string("includeRegex").orEmpty(),
            excludeRegex = obj.string("excludeRegex").orEmpty(),
            minSizeBytes = obj.long("minSizeBytes") ?: 0L,
            maxSizeBytes = obj.long("maxSizeBytes") ?: 0L,
            hiddenDotfileRule = obj.nonBlankString("hiddenDotfileRule") ?: "EXCLUDE_DOTFILES",
            nomediaRule = obj.nonBlankString("nomediaRule") ?: "EXCLUDE_NOMEDIA_FOLDERS",
            authorizeProtectedVaultFolders = obj.boolean("authorizeProtectedVaultFolders") ?: false,
            useRecycleBinForLocalDeletes = obj.boolean("useRecycleBinForLocalDeletes") ?: true,
            circuitBreakerEnabled = obj.boolean("circuitBreakerEnabled") ?: true,
            circuitBreakerMaxDeletePercent = obj.int("circuitBreakerMaxDeletePercent") ?: 25,
            circuitBreakerMaxDeleteCount = obj.int("circuitBreakerMaxDeleteCount") ?: 50,
            scheduleIntervalMinutes = obj.int("scheduleIntervalMinutes") ?: 0,
            allowMobileData = obj.boolean("allowMobileData") ?: false,
            tier1LanOnly = obj.boolean("tier1LanOnly") ?: false,
            requiresCharging = obj.boolean("requiresCharging") ?: false,
            requiresBatteryNotLow = obj.boolean("requiresBatteryNotLow") ?: true,
            createdAtMs = obj.long("createdAtMs") ?: 0L,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
            sourceFolderUrisJson = normalizedSourcesJson,
            excludedSubfoldersJson = normalizedExcludedJson,
            multiFolderLayoutMode = layoutMode,
            useHashVerification = obj.boolean("useHashVerification") ?: true,
            ignoreDuplicateHashFiles = obj.boolean("ignoreDuplicateHashFiles") ?: true,
            sameNameDifferentHashPolicy = obj.nonBlankString("sameNameDifferentHashPolicy")
                ?: "ASK_ON_MANUAL_RENAME_BACKGROUND",
        )
    }

    fun encodeRemoteServiceConfig(c: RemoteServiceConfig): ImmichJsonObject = ImmichJson.obj(
        "serviceId" to c.serviceId.id,
        "isEnabled" to c.isEnabled,
        "displayLabel" to c.displayLabel,
        "tier1LocalUrl" to c.tier1LocalUrl,
        "tier2HostedUrl" to c.tier2HostedUrl,
        "probePathOverride" to c.probePathOverride,
        "apiKeyOrToken" to c.apiKeyOrToken,
        "refreshToken" to c.refreshToken,
        "username" to c.username,
        "password" to c.password,
        "domainOrShare" to c.domainOrShare,
        "smbDomain" to c.smbDomain,
        "allowKeylessLocalAuth" to c.allowKeylessLocalAuth,
        "modelName" to c.modelName,
        "imageModelName" to c.imageModelName,
        "rpmLimit" to c.rpmLimit,
        "dailyRequestCap" to c.dailyRequestCap,
        "monthlyRequestCap" to c.monthlyRequestCap,
        "dailyTokenCap" to c.dailyTokenCap,
        "monthlyTokenCap" to c.monthlyTokenCap,
        "dailyImageCallCap" to c.dailyImageCallCap,
        "monthlyImageCallCap" to c.monthlyImageCallCap,
        "updatedAtMs" to c.updatedAtMs,
        "remoteRootPath" to c.remoteRootPath,
        "sshPrivateKeyPem" to c.sshPrivateKeyPem,
        "sshPrivateKeyPassphrase" to c.sshPrivateKeyPassphrase,
        "pinnedHostFingerprint" to c.pinnedHostFingerprint,
        "ftpsImplicitTls" to c.ftpsImplicitTls,
        "smbThumbPackEnabled" to c.smbThumbPackEnabled,
        "smbWriteThumbPackToShare" to c.smbWriteThumbPackToShare,
        "oauthClientId" to c.oauthClientId,
        "oauthClientSecret" to c.oauthClientSecret,
        "accessTokenExpiresAtMs" to c.accessTokenExpiresAtMs,
        "oauthScopes" to c.oauthScopes,
        "oauthAccountEmailOrName" to c.oauthAccountEmailOrName,
        "oauthTenantId" to c.oauthTenantId,
        "s3Region" to c.s3Region,
        "s3BucketName" to c.s3BucketName,
        "s3KeyPrefix" to c.s3KeyPrefix,
        "s3ForcePathStyle" to c.s3ForcePathStyle,
        "s3QuotaLimitBytes" to c.s3QuotaLimitBytes,
        "s3SessionToken" to c.s3SessionToken,
        "customHeadersRaw" to c.customHeadersRaw,
        "navidromeMusicFolderId" to c.navidromeMusicFolderId,
        "jellyfinUserId" to c.jellyfinUserId,
        "jellyfinDeviceId" to c.jellyfinDeviceId,
        "absDefaultLibraryId" to c.absDefaultLibraryId,
        "podcastSyncProvider" to c.podcastSyncProvider,
        "gpodderDeviceId" to c.gpodderDeviceId,
        "listenBrainzBackend" to c.listenBrainzBackend,
        "useClassicalTlsFallback" to c.useClassicalTlsFallback,
        "useLegacySshKex" to c.useLegacySshKex,
        "wolMacAddress" to c.wolMacAddress,
        "wolBroadcastAddress" to c.wolBroadcastAddress,
        "wolAutoWakeBeforeJobs" to c.wolAutoWakeBeforeJobs,
        "wolBootWaitSeconds" to c.wolBootWaitSeconds,
    )

    fun decodeRemoteServiceConfig(obj: ImmichJsonObject): RemoteServiceConfig? {
        val serviceId = RemoteServiceId.fromId(obj.string("serviceId")) ?: return null
        return RemoteServiceConfig(
            serviceId = serviceId,
            isEnabled = obj.boolean("isEnabled") ?: false,
            displayLabel = obj.nonBlankString("displayLabel") ?: serviceId.displayName,
            tier1LocalUrl = obj.string("tier1LocalUrl").orEmpty(),
            tier2HostedUrl = obj.string("tier2HostedUrl").orEmpty(),
            probePathOverride = obj.string("probePathOverride").orEmpty(),
            apiKeyOrToken = obj.string("apiKeyOrToken").orEmpty(),
            refreshToken = obj.string("refreshToken").orEmpty(),
            username = obj.string("username").orEmpty(),
            password = obj.string("password").orEmpty(),
            domainOrShare = obj.string("domainOrShare").orEmpty(),
            smbDomain = obj.string("smbDomain").orEmpty(),
            allowKeylessLocalAuth = obj.boolean("allowKeylessLocalAuth") ?: false,
            modelName = obj.string("modelName").orEmpty(),
            imageModelName = obj.string("imageModelName").orEmpty(),
            rpmLimit = obj.int("rpmLimit") ?: 15,
            dailyRequestCap = obj.int("dailyRequestCap") ?: 0,
            monthlyRequestCap = obj.int("monthlyRequestCap") ?: 0,
            dailyTokenCap = obj.long("dailyTokenCap") ?: 0L,
            monthlyTokenCap = obj.long("monthlyTokenCap") ?: 0L,
            dailyImageCallCap = obj.int("dailyImageCallCap") ?: 0,
            monthlyImageCallCap = obj.int("monthlyImageCallCap") ?: 0,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
            remoteRootPath = obj.string("remoteRootPath").orEmpty(),
            sshPrivateKeyPem = obj.string("sshPrivateKeyPem").orEmpty(),
            sshPrivateKeyPassphrase = obj.string("sshPrivateKeyPassphrase").orEmpty(),
            pinnedHostFingerprint = obj.string("pinnedHostFingerprint").orEmpty(),
            ftpsImplicitTls = obj.boolean("ftpsImplicitTls") ?: false,
            smbThumbPackEnabled = obj.boolean("smbThumbPackEnabled") ?: true,
            smbWriteThumbPackToShare = obj.boolean("smbWriteThumbPackToShare") ?: false,
            oauthClientId = obj.string("oauthClientId").orEmpty(),
            oauthClientSecret = obj.string("oauthClientSecret").orEmpty(),
            accessTokenExpiresAtMs = obj.long("accessTokenExpiresAtMs") ?: 0L,
            oauthScopes = obj.string("oauthScopes").orEmpty(),
            oauthAccountEmailOrName = obj.string("oauthAccountEmailOrName").orEmpty(),
            oauthTenantId = obj.nonBlankString("oauthTenantId") ?: "common",
            s3Region = obj.nonBlankString("s3Region") ?: "us-east-1",
            s3BucketName = obj.string("s3BucketName").orEmpty(),
            s3KeyPrefix = obj.string("s3KeyPrefix").orEmpty(),
            s3ForcePathStyle = obj.boolean("s3ForcePathStyle") ?: true,
            s3QuotaLimitBytes = obj.long("s3QuotaLimitBytes") ?: 0L,
            s3SessionToken = obj.string("s3SessionToken").orEmpty(),
            customHeadersRaw = obj.string("customHeadersRaw").orEmpty(),
            navidromeMusicFolderId = obj.int("navidromeMusicFolderId"),
            jellyfinUserId = obj.string("jellyfinUserId").orEmpty(),
            jellyfinDeviceId = obj.string("jellyfinDeviceId").orEmpty(),
            absDefaultLibraryId = obj.string("absDefaultLibraryId").orEmpty(),
            podcastSyncProvider = obj.nonBlankString("podcastSyncProvider") ?: "GPODDER_V2",
            gpodderDeviceId = obj.nonBlankString("gpodderDeviceId") ?: "suite1337-android",
            listenBrainzBackend = obj.nonBlankString("listenBrainzBackend") ?: "LISTENBRAINZ",
            useClassicalTlsFallback = obj.boolean("useClassicalTlsFallback") ?: false,
            useLegacySshKex = obj.boolean("useLegacySshKex") ?: false,
            wolMacAddress = obj.string("wolMacAddress").orEmpty(),
            wolBroadcastAddress = obj.string("wolBroadcastAddress").orEmpty(),
            wolAutoWakeBeforeJobs = obj.boolean("wolAutoWakeBeforeJobs") ?: false,
            wolBootWaitSeconds = (obj.int("wolBootWaitSeconds") ?: 45).coerceIn(10, 180),
        )
    }

    private fun encodeStringMap(map: Map<String, String>): ImmichJsonObject =
        ImmichJson.obj(*map.entries.map { (k, v) -> k to v }.toTypedArray())

    private fun decodeStringMap(obj: ImmichJsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return buildMap {
            for ((k, v) in obj.fields) {
                (v as? ImmichJsonPrimitive)?.asString?.let { put(k, it) }
            }
        }
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, fallback: E): E =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
