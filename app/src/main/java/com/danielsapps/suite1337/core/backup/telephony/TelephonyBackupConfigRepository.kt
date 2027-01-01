package com.danielsapps.suite1337.core.backup.telephony

import android.content.Context
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Atomic JSON repository persisting [TelephonyBackupConfig] (`filesDir/telephony_backup_config.json`)
 * and delegating optional scheduled encryption passphrases strictly to Android Keystore [SecretVault].
 */
class TelephonyBackupConfigRepository(
    context: Context?,
    private val secretVault: SecretVault? = null,
    explicitConfigFile: File? = null
) {
    private val configFile: File = explicitConfigFile
        ?: File(context!!.applicationContext.filesDir, CONFIG_FILE_NAME)
    private val mutex = Mutex()
    private val _configFlow = MutableStateFlow(TelephonyBackupConfig())
    val configFlow: StateFlow<TelephonyBackupConfig> = _configFlow.asStateFlow()

    @Volatile
    private var loaded = false

    suspend fun awaitLoadedConfig(): TelephonyBackupConfig = mutex.withLock {
        if (!loaded) {
            val disk = readFromDisk()
            val hasPwd = !secretVault?.getSecret(VAULT_PASSPHRASE_KEY).isNullOrEmpty()
            _configFlow.value = disk.copy(hasStoredSchedulePassphrase = hasPwd)
            loaded = true
        }
        _configFlow.value
    }

    suspend fun updateConfig(transform: (TelephonyBackupConfig) -> TelephonyBackupConfig): TelephonyBackupConfig =
        mutex.withLock {
            val current = if (!loaded) {
                val disk = readFromDisk()
                val hasPwd = !secretVault?.getSecret(VAULT_PASSPHRASE_KEY).isNullOrEmpty()
                loaded = true
                disk.copy(hasStoredSchedulePassphrase = hasPwd)
            } else _configFlow.value
            val updated = transform(current)
            writeToDisk(updated)
            _configFlow.value = updated
            updated
        }

    suspend fun saveSchedulePassphrase(passphrase: CharArray?) {
        val copy = passphrase?.copyOf()
        try {
            if (copy == null || copy.isEmpty()) {
                secretVault?.removeSecret(VAULT_PASSPHRASE_KEY)
                updateConfig { it.copy(hasStoredSchedulePassphrase = false) }
            } else {
                secretVault?.putSecret(VAULT_PASSPHRASE_KEY, String(copy))
                updateConfig { it.copy(hasStoredSchedulePassphrase = true) }
            }
        } finally {
            copy?.let { Arrays.fill(it, '\u0000') }
        }
    }

    suspend fun readSchedulePassphrase(): CharArray? {
        val raw = secretVault?.getSecret(VAULT_PASSPHRASE_KEY) ?: return null
        return if (raw.isEmpty()) null else raw.toCharArray()
    }

    suspend fun applyRecommendedSetup(
        cadence: TelephonyScheduleCadence = TelephonyScheduleCadence.DAILY,
        targets: List<TelephonyBackupTargetRef> = listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET),
        keepLatestCount: Int = 7
    ): TelephonyBackupConfig = updateConfig { cur ->
        cur.copy(
            backupType = TelephonyBackupType.FULL,
            packageFormat = if (cur.hasStoredSchedulePassphrase) {
                TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2
            } else {
                TelephonyBackupPackageFormat.ZIP
            },
            scheduleCadence = cadence,
            scheduleIntervalHours = when (cadence) {
                TelephonyScheduleCadence.EVERY_N_HOURS -> cur.scheduleIntervalHours.coerceIn(1, 168)
                TelephonyScheduleCadence.DAILY -> 24
                TelephonyScheduleCadence.WEEKLY -> 168
                TelephonyScheduleCadence.OFF -> 24
            },
            retentionMode = TelephonyRetentionMode.KEEP_LATEST_COUNT,
            retentionKeepLatestCount = keepLatestCount.coerceIn(1, 365),
            targets = targets.ifEmpty { listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET) },
            requireWifiForRemote = true
        )
    }

    suspend fun exportBackupJson(): String =
        encodeConfig(awaitLoadedConfig())

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int {
        if (rawJson.isBlank()) return 0
        val decoded = decodeConfig(rawJson) ?: return 0
        updateConfig { current ->
            if (!merge) {
                decoded.copy(hasStoredSchedulePassphrase = current.hasStoredSchedulePassphrase)
            } else {
                val mergedTargets = (current.targets + decoded.targets)
                    .distinctBy { "${it.mountId}::${it.folderPath}" }
                decoded.copy(
                    targets = mergedTargets.ifEmpty { listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET) },
                    lastSmsMaxDateMs = maxOf(current.lastSmsMaxDateMs, decoded.lastSmsMaxDateMs),
                    lastMmsMaxDateMs = maxOf(current.lastMmsMaxDateMs, decoded.lastMmsMaxDateMs),
                    lastCallMaxDateMs = maxOf(current.lastCallMaxDateMs, decoded.lastCallMaxDateMs),
                    hasStoredSchedulePassphrase = current.hasStoredSchedulePassphrase
                )
            }
        }
        return 1
    }

    private suspend fun readFromDisk(): TelephonyBackupConfig = withContext(Dispatchers.IO) {
        if (!configFile.isFile) return@withContext TelephonyBackupConfig()
        val raw = runCatching { configFile.readText(StandardCharsets.UTF_8) }.getOrNull()
            ?: return@withContext TelephonyBackupConfig()
        decodeConfig(raw) ?: TelephonyBackupConfig()
    }

    private suspend fun writeToDisk(cfg: TelephonyBackupConfig) = withContext(Dispatchers.IO) {
        configFile.parentFile?.mkdirs()
        val part = File(configFile.parentFile, ".${configFile.name}.1337part")
        part.writeText(encodeConfig(cfg), StandardCharsets.UTF_8)
        TelephonyArchivePackaging.moveAtomic(part, configFile)
    }

    companion object {
        const val CONFIG_FILE_NAME = "telephony_backup_config.json"
        private const val VAULT_PASSPHRASE_KEY = "telephony_backup_schedule_passphrase"

        fun encodeConfig(cfg: TelephonyBackupConfig): String = ImmichJson.stringify(
            ImmichJson.obj(
                "backupType" to cfg.backupType.name,
                "packageFormat" to cfg.packageFormat.name,
                "scheduleCadence" to cfg.scheduleCadence.name,
                "scheduleIntervalHours" to cfg.scheduleIntervalHours,
                "retentionMode" to cfg.retentionMode.name,
                "retentionKeepDays" to cfg.retentionKeepDays,
                "retentionKeepLatestCount" to cfg.retentionKeepLatestCount,
                "targets" to ImmichJson.arr(
                    cfg.targets.map { t ->
                        ImmichJson.obj(
                            "mountId" to t.mountId,
                            "folderPath" to t.folderPath,
                            "displayLabel" to t.displayLabel,
                            "providerLabel" to t.providerLabel
                        )
                    }
                ),
                "filter" to ImmichJson.obj(
                    "allowedAddresses" to ImmichJson.arr(cfg.filter.allowedAddresses.sorted()),
                    "minDateMs" to cfg.filter.minDateMs,
                    "maxDateMs" to cfg.filter.maxDateMs,
                    "includeMmsMedia" to cfg.filter.includeMmsMedia,
                    "includeSms" to cfg.filter.includeSms,
                    "includeMms" to cfg.filter.includeMms,
                    "includeCalls" to cfg.filter.includeCalls
                ),
                "requireWifiForRemote" to cfg.requireWifiForRemote,
                "requireCharging" to cfg.requireCharging,
                "includeProtectedRcsViaDefaultSmsApp" to cfg.includeProtectedRcsViaDefaultSmsApp,
                "lastSmsMaxDateMs" to cfg.lastSmsMaxDateMs,
                "lastMmsMaxDateMs" to cfg.lastMmsMaxDateMs,
                "lastCallMaxDateMs" to cfg.lastCallMaxDateMs,
                "lastBackupEpochMs" to cfg.lastBackupEpochMs,
                "lastSmsCount" to cfg.lastSmsCount,
                "lastMmsCount" to cfg.lastMmsCount,
                "lastCallCount" to cfg.lastCallCount,
                "lastVerifiedSmsSha256" to cfg.lastVerifiedSmsSha256,
                "lastVerifiedCallsSha256" to cfg.lastVerifiedCallsSha256,
                "lastVerifiedSmsFileName" to cfg.lastVerifiedSmsFileName,
                "lastVerifiedCallsFileName" to cfg.lastVerifiedCallsFileName
            )
        )

        fun decodeConfig(rawJson: String): TelephonyBackupConfig? {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
            val targets = root.array("targets")?.objects()?.mapNotNull { o ->
                val mountId = o.nonBlankString("mountId") ?: return@mapNotNull null
                val folderPath = o.nonBlankString("folderPath") ?: return@mapNotNull null
                TelephonyBackupTargetRef(
                    mountId = mountId,
                    folderPath = folderPath,
                    displayLabel = o.string("displayLabel").orEmpty().ifBlank { mountId },
                    providerLabel = o.string("providerLabel").orEmpty().ifBlank { "Storage" }
                )
            }?.takeIf { it.isNotEmpty() } ?: listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET)
            val filterObj: ImmichJsonObject? = root.obj("filter")
            val allowed = filterObj?.array("allowedAddresses")?.strings().orEmpty().toSet()
            return TelephonyBackupConfig(
                backupType = TelephonyBackupType.fromName(root.string("backupType")),
                packageFormat = TelephonyBackupPackageFormat.fromName(root.string("packageFormat")),
                scheduleCadence = TelephonyScheduleCadence.fromName(root.string("scheduleCadence")),
                scheduleIntervalHours = (root.int("scheduleIntervalHours") ?: 24).coerceIn(1, 168),
                retentionMode = TelephonyRetentionMode.fromName(root.string("retentionMode")),
                retentionKeepDays = (root.int("retentionKeepDays") ?: 30).coerceIn(1, 3650),
                retentionKeepLatestCount = (root.int("retentionKeepLatestCount") ?: 7).coerceIn(1, 365),
                targets = targets,
                filter = TelephonyBackupFilter(
                    allowedAddresses = allowed,
                    minDateMs = filterObj?.long("minDateMs")?.takeIf { it > 0L },
                    maxDateMs = filterObj?.long("maxDateMs")?.takeIf { it > 0L },
                    includeMmsMedia = filterObj?.boolean("includeMmsMedia") ?: true,
                    includeSms = filterObj?.boolean("includeSms") ?: true,
                    includeMms = filterObj?.boolean("includeMms") ?: true,
                    includeCalls = filterObj?.boolean("includeCalls") ?: true
                ),
                requireWifiForRemote = root.boolean("requireWifiForRemote") ?: true,
                requireCharging = root.boolean("requireCharging") ?: false,
                includeProtectedRcsViaDefaultSmsApp = root.boolean("includeProtectedRcsViaDefaultSmsApp") ?: false,
                lastSmsMaxDateMs = (root.long("lastSmsMaxDateMs") ?: 0L).coerceAtLeast(0L),
                lastMmsMaxDateMs = (root.long("lastMmsMaxDateMs") ?: 0L).coerceAtLeast(0L),
                lastCallMaxDateMs = (root.long("lastCallMaxDateMs") ?: 0L).coerceAtLeast(0L),
                lastBackupEpochMs = (root.long("lastBackupEpochMs") ?: 0L).coerceAtLeast(0L),
                lastSmsCount = (root.int("lastSmsCount") ?: 0).coerceAtLeast(0),
                lastMmsCount = (root.int("lastMmsCount") ?: 0).coerceAtLeast(0),
                lastCallCount = (root.int("lastCallCount") ?: 0).coerceAtLeast(0),
                lastVerifiedSmsSha256 = root.string("lastVerifiedSmsSha256").orEmpty(),
                lastVerifiedCallsSha256 = root.string("lastVerifiedCallsSha256").orEmpty(),
                lastVerifiedSmsFileName = root.string("lastVerifiedSmsFileName").orEmpty(),
                lastVerifiedCallsFileName = root.string("lastVerifiedCallsFileName").orEmpty()
            )
        }
    }
}
