package com.danielsapps.suite1337.core.system.maid

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import java.util.UUID

enum class MaidPrivilegeTier {
    UNPRIVILEGED,
    SHIZUKU,
    ROOT
}

enum class MaidModuleId {
    CORPSE_FINDER,
    APP_CLEANER,
    SYSTEM_CLEANER,
    SQLITE_VACUUM,
    SWIPER
}

enum class CorpseLocationBadge {
    PUBLIC_MEDIA,
    SD_CARD,
    APP_DATA,
    OBB_RESOURCES,
    DALVIK_CACHE
}

enum class BuiltInCleanerRuleId(val defaultEnabled: Boolean, val safeForAutoClean: Boolean) {
    EMPTY_DIRECTORIES(defaultEnabled = true, safeForAutoClean = true),
    TEMPORARY_FILES(defaultEnabled = true, safeForAutoClean = true),
    LOG_CRASH_FILES(defaultEnabled = true, safeForAutoClean = true),
    DOWNLOADED_APKS(defaultEnabled = true, safeForAutoClean = false),
    DESKTOP_METADATA_JUNK(defaultEnabled = true, safeForAutoClean = true),
    LOST_DIR_FRAGMENTS(defaultEnabled = true, safeForAutoClean = false);

    companion object {
        fun fromStored(raw: String?): BuiltInCleanerRuleId? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

        val defaultEnabledIds: Set<BuiltInCleanerRuleId> =
            entries.filter { it.defaultEnabled }.toSet()

        val defaultAutoCleanSafeRules: Set<BuiltInCleanerRuleId> =
            entries.filter { it.safeForAutoClean }.toSet()
    }
}

enum class ApkInstallerAgeFlag(val defaultSelected: Boolean) {
    ALREADY_INSTALLED_SAME(true),
    OLDER_THAN_INSTALLED(true),
    NEWER_THAN_INSTALLED(false),
    NOT_INSTALLED(false),
    INVALID_APK(true)
}

enum class MaidExclusionKind {
    PATH_PREFIX,
    PACKAGE_NAME;

    companion object {
        fun fromStored(raw: String?): MaidExclusionKind =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PATH_PREFIX
    }
}

enum class MaidScheduleFrequency(val intervalDays: Long) {
    OFF(0L),
    DAILY(1L),
    EVERY_3_DAYS(3L),
    WEEKLY(7L);

    companion object {
        fun fromStored(raw: String?): MaidScheduleFrequency =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

enum class MaidScheduleMode {
    SCAN_NOTIFY_ONLY,
    AUTO_CLEAN_SAFE_RULES;

    companion object {
        fun fromStored(raw: String?): MaidScheduleMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SCAN_NOTIFY_ONLY
    }
}

data class CorpseFinding(
    val id: String,
    val path: String,
    val displayName: String,
    val attributedPackage: String,
    val formerLabel: String,
    val locationBadge: CorpseLocationBadge,
    val privilegeTier: MaidPrivilegeTier,
    val itemCount: Int,
    val sizeBytes: Long,
    val isDirectory: Boolean = true,
    val isSelected: Boolean = true
)

data class AppCacheFinding(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val reportedCacheBytes: Long,
    val reclaimableDirectBytes: Long,
    val accessibleCachePaths: List<String>,
    val privilegeTier: MaidPrivilegeTier,
    val isSystemApp: Boolean = false,
    val isSelected: Boolean = reclaimableDirectBytes > 0L
) {
    val displayBytes: Long
        get() = maxOf(reclaimableDirectBytes, reportedCacheBytes)
}

data class CustomCleanerRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val targetRoots: List<String> = emptyList(),
    val namePattern: String = "",
    val useRegex: Boolean = false,
    val extensions: List<String> = emptyList(),
    val minAgeDays: Int = 0,
    val minSizeBytes: Long = 0L,
    val maxSizeBytes: Long? = null
)

data class SystemCleanerFinding(
    val id: String,
    val path: String,
    val displayName: String,
    val ruleLabel: String,
    val builtInRuleId: BuiltInCleanerRuleId? = null,
    val customRuleId: String? = null,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isDirectory: Boolean = false,
    val apkAgeFlag: ApkInstallerAgeFlag? = null,
    val apkPackageName: String? = null,
    val apkVersionLabel: String? = null,
    val isSelected: Boolean = true
)

data class SqliteDatabaseFinding(
    val id: String,
    val path: String,
    val displayName: String,
    val ownerPackage: String? = null,
    val sizeBytes: Long,
    val pageSizeBytes: Int,
    val pageCount: Long,
    val freelistCount: Long,
    val reclaimableBytes: Long,
    val journalMode: String,
    val privilegeTier: MaidPrivilegeTier,
    val isLockedOrActive: Boolean = false,
    val isSelected: Boolean = !isLockedOrActive && reclaimableBytes > 0L
)

data class SqliteVacuumOutcome(
    val path: String,
    val beforeBytes: Long,
    val afterBytes: Long,
    val succeeded: Boolean,
    val skippedLocked: Boolean = false,
    val errorDetail: String? = null
) {
    val reclaimedBytes: Long
        get() = if (succeeded) (beforeBytes - afterBytes).coerceAtLeast(0L) else 0L
}

data class BiggestOrRecentFileItem(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val extension: String,
    val mountId: String,
    val rawNode: ExplorerNode? = null
)

data class BiggestRecentSnapshot(
    val biggestFiles: List<BiggestOrRecentFileItem> = emptyList(),
    val recent24hFiles: List<BiggestOrRecentFileItem> = emptyList(),
    val recent7dFiles: List<BiggestOrRecentFileItem> = emptyList(),
    val scannedFiles: Int = 0
)

data class MaidExclusionEntry(
    val id: String = UUID.randomUUID().toString(),
    val kind: MaidExclusionKind,
    val value: String,
    val addedAtMs: Long = 0L
)

data class MaidScheduleConfig(
    val frequency: MaidScheduleFrequency = MaidScheduleFrequency.OFF,
    val mode: MaidScheduleMode = MaidScheduleMode.SCAN_NOTIFY_ONLY,
    val requiresCharging: Boolean = true,
    val requiresDeviceIdle: Boolean = true,
    val enabledModules: Set<MaidModuleId> = setOf(
        MaidModuleId.CORPSE_FINDER,
        MaidModuleId.APP_CLEANER,
        MaidModuleId.SYSTEM_CLEANER
    ),
    val autoCleanSafeRules: Set<BuiltInCleanerRuleId> = BuiltInCleanerRuleId.defaultAutoCleanSafeRules,
    val lastRunAtMs: Long = 0L,
    val lastRunSummary: String = ""
)

data class SystemMaidConfig(
    val exclusions: List<MaidExclusionEntry> = emptyList(),
    val enabledBuiltInRules: Set<BuiltInCleanerRuleId> = BuiltInCleanerRuleId.defaultEnabledIds,
    val customRules: List<CustomCleanerRule> = emptyList(),
    val customSqliteFolders: List<String> = emptyList(),
    val includeRootSqliteDatabases: Boolean = false,
    val schedule: MaidScheduleConfig = MaidScheduleConfig()
)

data class StorageForecastResult(
    val volumeKey: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val sampleCount: Int,
    val dailySlopeBytesPerDay: Double,
    val isTrendingDown: Boolean,
    val daysUntilFull: Int?
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
}

data class MaidCleanSummary(
    val deletedCount: Int = 0,
    val failedCount: Int = 0,
    val skippedProtectedCount: Int = 0,
    val reclaimedBytes: Long = 0L,
    val prunedThumbEntries: Int = 0,
    val prunedHashEntries: Int = 0,
    val usedShellTrimCaches: Boolean = false,
    val deletedPaths: List<String> = emptyList(),
    val failures: List<String> = emptyList()
)

data class ApkArchiveVersionInfo(
    val packageName: String,
    val versionCode: Long,
    val versionName: String
)
