package com.danielsapps.suite1337.core.system.maid

import android.content.Context
import android.os.StatFs
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions
import com.danielsapps.suite1337.data.local.StorageFreeSnapshotEntity
import com.danielsapps.suite1337.data.local.StorageSnapshotDao
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class MaidProtectedContext(
    val thumbnailsRootPath: String = AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
    val apkBackupFolderPath: String = AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH,
    val recycleBinDirPath: String = "",
    val cryptomatorVaultPaths: Set<String> = emptySet(),
    val exclusions: List<MaidExclusionEntry> = emptyList(),
    val explicitlyTargetedPaths: Set<String> = emptySet()
)

object MaidSafetyGuard {
    private val ANDROID_SKELETON_RELATIVE_PATHS = setOf(
        "android",
        "android/data",
        "android/obb",
        "android/media",
        "dcim",
        "pictures",
        "movies",
        "music",
        "download",
        "downloads",
        "documents",
        "alarms",
        "notifications",
        "ringtones",
        "podcasts",
        "audiobooks",
        "recordings",
        "lost.dir"
    )

    private val PROTECTED_TEMP_SUFFIXES = listOf(
        ".1337part",
        "thumbs.1337db.tmp",
        "hashes.1337hash.tmp",
        "thumbs.1337db",
        "hashes.1337hash"
    )

    fun normalize(path: String): String {
        val slash = path.trim().replace('\\', '/')
        return if (slash.isEmpty()) "" else ExplorerPathUtils.normalizePath(slash)
    }

    fun isSameOrInside(rootPath: String, candidatePath: String): Boolean {
        val r = normalize(rootPath)
        val c = normalize(candidatePath)
        if (r.isEmpty() || c.isEmpty()) return false
        return c.equals(r, ignoreCase = true) ||
            c.startsWith(if (r.endsWith('/')) r else "$r/", ignoreCase = true)
    }

    fun isPackageExcluded(packageName: String, ctx: MaidProtectedContext): Boolean {
        val cleanPkg = packageName.trim().lowercase(Locale.US)
        if (cleanPkg.isEmpty()) return false
        return ctx.exclusions.any {
            it.kind == MaidExclusionKind.PACKAGE_NAME &&
                it.value.trim().equals(cleanPkg, ignoreCase = true)
        }
    }

    fun isProtectedPath(
        rawPath: String,
        ctx: MaidProtectedContext,
        attributedPackage: String? = null
    ): Boolean {
        val norm = normalize(rawPath)
        if (norm.isEmpty()) return true
        val lower = norm.lowercase(Locale.US)

        val explicitlyAllowed = ctx.explicitlyTargetedPaths.any { isSameOrInside(it, norm) }

        if (!explicitlyAllowed) {
            if (ctx.thumbnailsRootPath.isNotBlank() && isSameOrInside(ctx.thumbnailsRootPath, norm)) {
                return true
            }
            if (ctx.apkBackupFolderPath.isNotBlank() && isSameOrInside(ctx.apkBackupFolderPath, norm)) {
                return true
            }
            if (ctx.recycleBinDirPath.isNotBlank() && isSameOrInside(ctx.recycleBinDirPath, norm)) {
                return true
            }
            if (norm.split('/').any { it.equals(".1337trash", ignoreCase = true) }) {
                return true
            }
            val fileName = norm.substringAfterLast('/').lowercase(Locale.US)
            if (PROTECTED_TEMP_SUFFIXES.any { suffix -> fileName == suffix || fileName.endsWith(suffix) }) {
                return true
            }
            if (lower.endsWith(".c9r") || lower.endsWith(".c9s") ||
                lower.contains(".c9r/") || lower.contains(".c9s/") ||
                fileName == "vault.cryptomator" || fileName == "masterkey.cryptomator"
            ) {
                return true
            }
            if (ctx.cryptomatorVaultPaths.any { vault -> vault.isNotBlank() && isSameOrInside(vault, norm) }) {
                return true
            }
        }

        if (attributedPackage != null && isPackageExcluded(attributedPackage, ctx)) {
            return true
        }
        return ctx.exclusions.any { ex ->
            ex.kind == MaidExclusionKind.PATH_PREFIX &&
                ex.value.isNotBlank() &&
                isSameOrInside(ex.value, norm)
        }
    }

    fun isDirectoryCryptomatorVault(dir: File): Boolean = runCatching {
        File(dir, "vault.cryptomator").exists() || File(dir, "masterkey.cryptomator").exists()
    }.getOrDefault(false)

    fun isProtectedTempFileName(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.US)
        return PROTECTED_TEMP_SUFFIXES.any { lower == it || lower.endsWith(it) }
    }

    fun isAndroidSkeletonOrNomediaProtectedDir(dir: File, volumeRoot: File): Boolean {
        val normRoot = normalize(volumeRoot.absolutePath)
        val normDir = normalize(dir.absolutePath)
        if (normDir.equals(normRoot, ignoreCase = true)) return true
        val rel = normDir.removePrefix(normRoot).trimStart('/').lowercase(Locale.US)
        if (rel.isEmpty() || rel in ANDROID_SKELETON_RELATIVE_PATHS) return true
        if (rel.startsWith("android/data/") && rel.count { it == '/' } <= 2) return true
        if (rel.startsWith("android/obb/") && rel.count { it == '/' } <= 2) return true
        if (rel.startsWith("android/media/") && rel.count { it == '/' } <= 2) return true
        if (runCatching { File(dir, ".nomedia").exists() }.getOrDefault(false)) return true
        if (isDirectoryCryptomatorVault(dir)) return true
        return false
    }

    /**
     * Prunes both `thumbs.1337db` and co-located `hashes.1337hash` entries for deleted local
     * files and directories in a single pass per mirrored parent folder.
     */
    suspend fun pruneMirroredStoresForDeletedPaths(
        thumbDbStore: MirroredThumbDbStore?,
        deletedFilePaths: Collection<String>,
        deletedDirPaths: Collection<String> = emptyList()
    ): Pair<Int, Int> {
        if (thumbDbStore == null || (deletedFilePaths.isEmpty() && deletedDirPaths.isEmpty())) {
            return 0 to 0
        }
        val filesByParent = deletedFilePaths
            .filter { it.isNotBlank() }
            .groupBy { normalize(File(it).parent ?: "/") }
        val dirsByParent = deletedDirPaths
            .filter { it.isNotBlank() }
            .groupBy { normalize(File(it).parent ?: "/") }
        val allParents = LinkedHashSet<String>().apply {
            addAll(filesByParent.keys)
            addAll(dirsByParent.keys)
        }
        var totalThumbEntries = 0
        var totalHashEntries = 0
        for (parent in allParents) {
            val spec = MirroredThumbFolderSpec(
                mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                providerType = ExplorerProviderType.LOCAL_DIRECT,
                folderPath = parent
            )
            val fileNames = filesByParent[parent]?.map { File(it).name }.orEmpty()
            val dirNames = dirsByParent[parent]?.map { File(it).name }.orEmpty()
            val res = runCatching {
                thumbDbStore.pruneDeletedEntries(spec, fileNames, dirNames)
            }.getOrNull()
            if (res != null) {
                totalThumbEntries += res.prunedEntries + res.deletedChildSubtrees
                totalHashEntries += res.prunedHashEntries
            }
        }
        return totalThumbEntries to totalHashEntries
    }

    suspend fun pruneMirroredStoresForExplorerNodes(
        thumbDbStore: MirroredThumbDbStore?,
        nodes: Collection<ExplorerNode>,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ) {
        MirroredThumbMutationHelper.pruneDeletedNodes(
            store = thumbDbStore,
            nodes = nodes,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
    }
}

object SystemMaidConfigCodec {
    private const val SCHEMA_VERSION = 1

    fun encode(config: SystemMaidConfig): String {
        val root = ImmichJson.obj(
            "schemaVersion" to SCHEMA_VERSION,
            "exclusions" to ImmichJson.arr(
                config.exclusions.map { ex ->
                    ImmichJson.obj(
                        "id" to ex.id,
                        "kind" to ex.kind.name,
                        "value" to ex.value,
                        "addedAtMs" to ex.addedAtMs
                    )
                }
            ),
            "enabledBuiltInRules" to ImmichJson.arr(config.enabledBuiltInRules.map { it.name }.sorted()),
            "customRules" to ImmichJson.arr(
                config.customRules.map { r ->
                    ImmichJson.obj(
                        "id" to r.id,
                        "name" to r.name,
                        "enabled" to r.enabled,
                        "targetRoots" to ImmichJson.arr(r.targetRoots),
                        "namePattern" to r.namePattern,
                        "useRegex" to r.useRegex,
                        "extensions" to ImmichJson.arr(r.extensions),
                        "minAgeDays" to r.minAgeDays,
                        "minSizeBytes" to r.minSizeBytes,
                        "maxSizeBytes" to r.maxSizeBytes
                    )
                }
            ),
            "customSqliteFolders" to ImmichJson.arr(config.customSqliteFolders),
            "includeRootSqliteDatabases" to config.includeRootSqliteDatabases,
            "schedule" to ImmichJson.obj(
                "frequency" to config.schedule.frequency.name,
                "mode" to config.schedule.mode.name,
                "requiresCharging" to config.schedule.requiresCharging,
                "requiresDeviceIdle" to config.schedule.requiresDeviceIdle,
                "enabledModules" to ImmichJson.arr(config.schedule.enabledModules.map { it.name }.sorted()),
                "autoCleanSafeRules" to ImmichJson.arr(config.schedule.autoCleanSafeRules.map { it.name }.sorted()),
                "lastRunAtMs" to config.schedule.lastRunAtMs,
                "lastRunSummary" to config.schedule.lastRunSummary
            )
        )
        return ImmichJson.stringify(root)
    }

    fun decode(rawJson: String): SystemMaidConfig? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val exclusions = root.array("exclusions")?.objects()?.mapNotNull { o ->
            val value = o.nonBlankString("value") ?: return@mapNotNull null
            MaidExclusionEntry(
                id = o.nonBlankString("id") ?: value,
                kind = MaidExclusionKind.fromStored(o.string("kind")),
                value = value,
                addedAtMs = o.long("addedAtMs") ?: 0L
            )
        }.orEmpty()

        val builtInArr = root.array("enabledBuiltInRules")
        val enabledBuiltIn = if (builtInArr != null) {
            builtInArr.strings().mapNotNull(BuiltInCleanerRuleId::fromStored).toSet()
        } else {
            BuiltInCleanerRuleId.defaultEnabledIds
        }

        val customRules = root.array("customRules")?.objects()?.mapNotNull { o ->
            val name = o.nonBlankString("name") ?: return@mapNotNull null
            val roots = o.array("targetRoots")?.strings().orEmpty()
            val exts = o.array("extensions")?.strings().orEmpty()
            CustomCleanerRule(
                id = o.nonBlankString("id") ?: name,
                name = name,
                enabled = o.boolean("enabled") ?: true,
                targetRoots = roots,
                namePattern = o.string("namePattern").orEmpty(),
                useRegex = o.boolean("useRegex") ?: false,
                extensions = exts,
                minAgeDays = (o.int("minAgeDays") ?: 0).coerceAtLeast(0),
                minSizeBytes = (o.long("minSizeBytes") ?: 0L).coerceAtLeast(0L),
                maxSizeBytes = o.long("maxSizeBytes")?.takeIf { it >= 0L }
            )
        }.orEmpty()

        val sqliteFolders = root.array("customSqliteFolders")?.strings()
            ?.filter { it.isNotBlank() }.orEmpty()

        val schedObj = root.obj("schedule")
        val schedule = if (schedObj != null) decodeSchedule(schedObj) else MaidScheduleConfig()

        return SystemMaidConfig(
            exclusions = exclusions,
            enabledBuiltInRules = enabledBuiltIn,
            customRules = customRules,
            customSqliteFolders = sqliteFolders,
            includeRootSqliteDatabases = root.boolean("includeRootSqliteDatabases") ?: false,
            schedule = schedule
        )
    }

    private fun decodeSchedule(o: ImmichJsonObject): MaidScheduleConfig {
        val modsArr = o.array("enabledModules")
        val mods = if (modsArr != null) {
            modsArr.strings().mapNotNull { raw ->
                runCatching { MaidModuleId.valueOf(raw.trim().uppercase(Locale.US)) }.getOrNull()
            }.toSet()
        } else {
            MaidScheduleConfig().enabledModules
        }
        val safeRulesArr = o.array("autoCleanSafeRules")
        val safeRules = if (safeRulesArr != null) {
            safeRulesArr.strings().mapNotNull(BuiltInCleanerRuleId::fromStored)
                .filter { it.safeForAutoClean }.toSet()
        } else {
            BuiltInCleanerRuleId.defaultAutoCleanSafeRules
        }
        return MaidScheduleConfig(
            frequency = MaidScheduleFrequency.fromStored(o.string("frequency")),
            mode = MaidScheduleMode.fromStored(o.string("mode")),
            requiresCharging = o.boolean("requiresCharging") ?: true,
            requiresDeviceIdle = o.boolean("requiresDeviceIdle") ?: true,
            enabledModules = mods,
            autoCleanSafeRules = safeRules,
            lastRunAtMs = o.long("lastRunAtMs") ?: 0L,
            lastRunSummary = o.string("lastRunSummary").orEmpty()
        )
    }

    fun mergeConfigs(existing: SystemMaidConfig, imported: SystemMaidConfig): SystemMaidConfig {
        val mergedExclusions = LinkedHashMap<String, MaidExclusionEntry>()
        (existing.exclusions + imported.exclusions).forEach { e ->
            mergedExclusions["${e.kind.name}:${e.value.trim().lowercase(Locale.US)}"] = e
        }
        val mergedRules = LinkedHashMap<String, CustomCleanerRule>()
        (existing.customRules + imported.customRules).forEach { r ->
            mergedRules[r.id] = r
        }
        val mergedSqlite = LinkedHashSet<String>().apply {
            addAll(existing.customSqliteFolders)
            addAll(imported.customSqliteFolders)
        }.toList()
        return existing.copy(
            exclusions = mergedExclusions.values.toList(),
            enabledBuiltInRules = existing.enabledBuiltInRules + imported.enabledBuiltInRules,
            customRules = mergedRules.values.toList(),
            customSqliteFolders = mergedSqlite,
            includeRootSqliteDatabases = existing.includeRootSqliteDatabases || imported.includeRootSqliteDatabases,
            schedule = if (imported.schedule.frequency != MaidScheduleFrequency.OFF) imported.schedule else existing.schedule
        )
    }
}

class SystemMaidConfigRepository(
    private val configFile: File
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, DEFAULT_FILE_NAME))

    private val mutex = Mutex()
    private val _configFlow = MutableStateFlow(SystemMaidConfig())
    val configFlow: StateFlow<SystemMaidConfig> = _configFlow.asStateFlow()

    @Volatile
    private var loaded = false

    suspend fun awaitLoadedConfig(): SystemMaidConfig = withContext(Dispatchers.IO) {
        if (loaded) return@withContext _configFlow.value
        mutex.withLock {
            if (!loaded) {
                val parsed = if (configFile.isFile) {
                    runCatching {
                        SystemMaidConfigCodec.decode(configFile.readText(StandardCharsets.UTF_8))
                    }.getOrNull()
                } else null
                _configFlow.value = parsed ?: SystemMaidConfig()
                loaded = true
            }
            _configFlow.value
        }
    }

    suspend fun update(transform: (SystemMaidConfig) -> SystemMaidConfig): SystemMaidConfig =
        withContext(Dispatchers.IO) {
            awaitLoadedConfig()
            mutex.withLock {
                val next = transform(_configFlow.value)
                writeAtomicLocked(next)
                _configFlow.value = next
                next
            }
        }

    suspend fun addExclusion(kind: MaidExclusionKind, rawValue: String, nowMs: Long = System.currentTimeMillis()) {
        val clean = if (kind == MaidExclusionKind.PATH_PREFIX) MaidSafetyGuard.normalize(rawValue) else rawValue.trim()
        if (clean.isBlank()) return
        update { cfg ->
            val exists = cfg.exclusions.any {
                it.kind == kind && it.value.equals(clean, ignoreCase = true)
            }
            if (exists) cfg
            else cfg.copy(exclusions = cfg.exclusions + MaidExclusionEntry(kind = kind, value = clean, addedAtMs = nowMs))
        }
    }

    suspend fun removeExclusion(id: String) {
        update { cfg -> cfg.copy(exclusions = cfg.exclusions.filterNot { it.id == id }) }
    }

    suspend fun setBuiltInRuleEnabled(ruleId: BuiltInCleanerRuleId, enabled: Boolean) {
        update { cfg ->
            val next = if (enabled) cfg.enabledBuiltInRules + ruleId else cfg.enabledBuiltInRules - ruleId
            cfg.copy(enabledBuiltInRules = next)
        }
    }

    suspend fun upsertCustomRule(rule: CustomCleanerRule) {
        update { cfg ->
            val idx = cfg.customRules.indexOfFirst { it.id == rule.id }
            val updated = if (idx >= 0) {
                cfg.customRules.toMutableList().apply { set(idx, rule) }
            } else {
                cfg.customRules + rule
            }
            cfg.copy(customRules = updated)
        }
    }

    suspend fun deleteCustomRule(ruleId: String) {
        update { cfg -> cfg.copy(customRules = cfg.customRules.filterNot { it.id == ruleId }) }
    }

    suspend fun addCustomSqliteFolder(rawPath: String) {
        val norm = MaidSafetyGuard.normalize(rawPath)
        if (norm.isBlank()) return
        update { cfg ->
            if (cfg.customSqliteFolders.any { it.equals(norm, ignoreCase = true) }) cfg
            else cfg.copy(customSqliteFolders = cfg.customSqliteFolders + norm)
        }
    }

    suspend fun removeCustomSqliteFolder(path: String) {
        update { cfg ->
            cfg.copy(customSqliteFolders = cfg.customSqliteFolders.filterNot { it.equals(path, ignoreCase = true) })
        }
    }

    suspend fun setIncludeRootSqliteDatabases(enabled: Boolean) {
        update { cfg -> cfg.copy(includeRootSqliteDatabases = enabled) }
    }

    suspend fun updateSchedule(schedule: MaidScheduleConfig) {
        update { cfg -> cfg.copy(schedule = schedule) }
    }

    suspend fun exportBackupJson(): String = SystemMaidConfigCodec.encode(awaitLoadedConfig())

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int {
        val decoded = SystemMaidConfigCodec.decode(rawJson) ?: return 0
        update { current ->
            if (merge) SystemMaidConfigCodec.mergeConfigs(current, decoded) else decoded
        }
        return decoded.exclusions.size + decoded.customRules.size + decoded.customSqliteFolders.size + 1
    }

    private fun writeAtomicLocked(config: SystemMaidConfig) {
        configFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(configFile.parentFile, "${configFile.name}.tmp")
        tmp.writeText(SystemMaidConfigCodec.encode(config), StandardCharsets.UTF_8)
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(SystemMaidConfigCodec.encode(config), StandardCharsets.UTF_8)
            runCatching { tmp.delete() }
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "system_maid_config.json"
    }
}

object StorageForecastEngine {
    const val MS_PER_DAY = 86_400_000L
    const val MAX_FORECAST_DAYS = 3_650
    const val DEFAULT_MIN_DOWNWARD_SLOPE_BYTES_PER_DAY = 1_024.0

    fun computeForecast(
        snapshots: List<StorageFreeSnapshotEntity>,
        currentFreeBytes: Long,
        totalBytes: Long,
        volumeKey: String = "internal",
        minDownwardSlopeBytesPerDay: Double = DEFAULT_MIN_DOWNWARD_SLOPE_BYTES_PER_DAY
    ): StorageForecastResult {
        val safeFree = currentFreeBytes.coerceAtLeast(0L)
        val safeTotal = maxOf(totalBytes, safeFree)
        val distinct = snapshots
            .sortedBy { it.dayEpoch }
            .associateBy { it.dayEpoch }
            .values
            .toList()
        if (distinct.size < 2) {
            return StorageForecastResult(
                volumeKey = volumeKey,
                totalBytes = safeTotal,
                freeBytes = safeFree,
                sampleCount = distinct.size,
                dailySlopeBytesPerDay = 0.0,
                isTrendingDown = false,
                daysUntilFull = null
            )
        }
        val baseDay = distinct.first().dayEpoch.toDouble()
        val n = distinct.size.toDouble()
        var sumX = 0.0
        var sumY = 0.0
        for (s in distinct) {
            sumX += (s.dayEpoch.toDouble() - baseDay)
            sumY += s.freeBytes.toDouble()
        }
        val meanX = sumX / n
        val meanY = sumY / n
        var cov = 0.0
        var varX = 0.0
        for (s in distinct) {
            val dx = (s.dayEpoch.toDouble() - baseDay) - meanX
            val dy = s.freeBytes.toDouble() - meanY
            cov += dx * dy
            varX += dx * dx
        }
        val slope = if (varX > 0.0) cov / varX else 0.0
        val trendingDown = slope < -minDownwardSlopeBytesPerDay
        val daysUntilFull = if (trendingDown) {
            if (safeFree <= 0L) 0
            else ceil(safeFree.toDouble() / abs(slope)).toInt().coerceIn(1, MAX_FORECAST_DAYS)
        } else {
            null
        }
        return StorageForecastResult(
            volumeKey = volumeKey,
            totalBytes = safeTotal,
            freeBytes = safeFree,
            sampleCount = distinct.size,
            dailySlopeBytesPerDay = slope,
            isTrendingDown = trendingDown,
            daysUntilFull = daysUntilFull
        )
    }

    suspend fun recordDailyInternalSnapshot(
        dao: StorageSnapshotDao,
        storageDir: File,
        volumeKey: String = "internal",
        nowMs: Long = System.currentTimeMillis()
    ): StorageForecastResult = withContext(Dispatchers.IO) {
        val statFs = runCatching { StatFs(storageDir.absolutePath) }.getOrNull()
        val total = statFs?.totalBytes?.coerceAtLeast(0L) ?: 0L
        val free = statFs?.availableBytes?.coerceAtLeast(0L) ?: 0L
        val dayEpoch = nowMs / MS_PER_DAY
        if (total > 0L) {
            runCatching {
                dao.upsertSnapshot(
                    StorageFreeSnapshotEntity(
                        volumeKey = volumeKey,
                        dayEpoch = dayEpoch,
                        totalBytes = total,
                        freeBytes = free,
                        recordedAtMs = nowMs
                    )
                )
                dao.pruneOlderThan(dayEpoch - 120L)
            }
        }
        val recent = runCatching { dao.getRecentSnapshots(volumeKey, limit = 90) }.getOrDefault(emptyList())
        computeForecast(
            snapshots = recent,
            currentFreeBytes = free,
            totalBytes = total,
            volumeKey = volumeKey
        )
    }
}
