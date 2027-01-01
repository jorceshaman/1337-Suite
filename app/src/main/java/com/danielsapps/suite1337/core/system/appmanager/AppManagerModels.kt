package com.danielsapps.suite1337.core.system.appmanager

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import java.util.Locale
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class AppInstallSourceKind(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    PLAY_STORE(R.string.app_mgr_source_store),
    OBTAINIUM(R.string.app_mgr_source_obtainium),
    SIDELOADED(R.string.app_mgr_source_sideloaded),
    SYSTEM(R.string.app_mgr_source_system)
}

enum class AppManagerFilter(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ALL(R.string.app_mgr_filter_all),
    USER(R.string.app_mgr_filter_user),
    SYSTEM(R.string.app_mgr_filter_system),
    SIDELOADED_OR_OBTAINIUM(R.string.app_mgr_filter_sideloaded),
    SPLIT_APPS(R.string.app_mgr_filter_split),
    NOT_BACKED_UP(R.string.app_mgr_filter_not_backed_up),
    BACKUP_OUTDATED(R.string.app_mgr_filter_backup_outdated),
    FROZEN_DISABLED(R.string.app_mgr_filter_frozen)
}

enum class AppManagerSort(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NAME(R.string.app_mgr_sort_name),
    TOTAL_SIZE(R.string.app_mgr_sort_size),
    LAST_UPDATED(R.string.app_mgr_sort_updated),
    INSTALL_DATE(R.string.app_mgr_sort_installed),
    TARGET_SDK(R.string.app_mgr_sort_target_sdk),
    ALIGNMENT_16KB(R.string.app_mgr_sort_16kb)
}

enum class PrivilegedControlBackend {
    ROOT,
    SHIZUKU,
    STOCK_UNPRIVILEGED
}

enum class AppBackupSyncBadge(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NOT_BACKED_UP(R.string.app_mgr_backup_status_none),
    CURRENT(R.string.app_mgr_backup_status_current),
    OUTDATED(R.string.app_mgr_backup_status_outdated),
    OLDER_AVAILABLE(R.string.app_mgr_backup_status_older_available)
}

data class InstalledAppRecord(
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val minSdkVersion: Int,
    val targetSdkVersion: Int,
    val isSystemApp: Boolean,
    val isEnabled: Boolean,
    val isSplitApp: Boolean,
    val splitCount: Int,
    val baseApkPath: String,
    val splitApkPaths: List<String>,
    val totalApkSizeBytes: Long,
    val obbSizeBytes: Long = 0L,
    val hasObb: Boolean = false,
    val firstInstallTimeMs: Long,
    val lastUpdateTimeMs: Long,
    val installerPackageName: String?,
    val installSourceKind: AppInstallSourceKind,
    val certSha256s: Set<String> = emptySet(),
    val detectedAbis: List<String> = emptyList(),
    val pageAlignmentStatus: NativePageAlignmentStatus? = null,
    val uid: Int = -1,
    val isWatchlisted: Boolean = false,
    val backupBadge: AppBackupSyncBadge = AppBackupSyncBadge.NOT_BACKED_UP,
    val latestBackedUpVersionCode: Long? = null
) {
    val totalSizeBytes: Long get() = totalApkSizeBytes + obbSizeBytes
    val primaryCertSha256: String? get() = certSha256s.firstOrNull()
    val isFrozen: Boolean get() = !isEnabled
}

/** In-process event bus triggered by [com.danielsapps.suite1337.core.system.appbackup.PackageUpdateEventReceiver]. */
object PackageChangeEventBus {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val events: SharedFlow<String> = _events.asSharedFlow()

    fun emit(packageName: String) {
        if (packageName.isNotBlank()) {
            _events.tryEmit(packageName)
        }
    }
}

/**
 * Pure-JVM source classification, filtering, and deterministic sorting for installed apps.
 */
object AppInventoryQueryEngine {

    private val KNOWN_STORE_INSTALLERS = setOf(
        "com.android.vending",
        "com.sec.android.app.samsungapps",
        "com.amazon.venezia",
        "com.huawei.appmarket"
    )

    private val OBTAINIUM_OR_FOSS_INSTALLERS = setOf(
        "dev.imranr.obtainium",
        "dev.imranr.obtainium.fdroid",
        "org.fdroid.fdroid",
        "com.looker.droidify",
        "com.machiav3lli.fdroid",
        "org.izzyondroid.app"
    )

    fun classifyInstallSource(
        installerPackageName: String?,
        isSystemApp: Boolean
    ): AppInstallSourceKind {
        if (isSystemApp) return AppInstallSourceKind.SYSTEM
        val clean = installerPackageName?.trim()?.lowercase(Locale.US).orEmpty()
        return when {
            clean in OBTAINIUM_OR_FOSS_INSTALLERS || clean.contains("obtainium") -> AppInstallSourceKind.OBTAINIUM
            clean in KNOWN_STORE_INSTALLERS -> AppInstallSourceKind.PLAY_STORE
            else -> AppInstallSourceKind.SIDELOADED
        }
    }

    fun isSideloadedOrObtainium(source: AppInstallSourceKind): Boolean =
        source == AppInstallSourceKind.SIDELOADED || source == AppInstallSourceKind.OBTAINIUM

    fun filterApps(
        apps: List<InstalledAppRecord>,
        query: String,
        filter: AppManagerFilter
    ): List<InstalledAppRecord> {
        val needle = query.trim().lowercase(Locale.US)
        return apps.filter { app ->
            val matchesFilter = when (filter) {
                AppManagerFilter.ALL -> true
                AppManagerFilter.USER -> !app.isSystemApp
                AppManagerFilter.SYSTEM -> app.isSystemApp
                AppManagerFilter.SIDELOADED_OR_OBTAINIUM -> isSideloadedOrObtainium(app.installSourceKind)
                AppManagerFilter.SPLIT_APPS -> app.isSplitApp
                AppManagerFilter.NOT_BACKED_UP -> app.backupBadge == AppBackupSyncBadge.NOT_BACKED_UP
                AppManagerFilter.BACKUP_OUTDATED -> app.backupBadge == AppBackupSyncBadge.OUTDATED
                AppManagerFilter.FROZEN_DISABLED -> app.isFrozen
            }
            if (!matchesFilter) return@filter false
            if (needle.isEmpty()) return@filter true
            app.appLabel.lowercase(Locale.US).contains(needle) ||
                app.packageName.lowercase(Locale.US).contains(needle) ||
                app.versionName.lowercase(Locale.US).contains(needle)
        }
    }

    fun sortApps(
        apps: List<InstalledAppRecord>,
        sort: AppManagerSort
    ): List<InstalledAppRecord> {
        val comparator: Comparator<InstalledAppRecord> = when (sort) {
            AppManagerSort.NAME -> compareBy<InstalledAppRecord>(
                { it.appLabel.lowercase(Locale.US) },
                { it.packageName.lowercase(Locale.US) }
            )
            AppManagerSort.TOTAL_SIZE -> compareByDescending<InstalledAppRecord> { it.totalSizeBytes }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            AppManagerSort.LAST_UPDATED -> compareByDescending<InstalledAppRecord> { it.lastUpdateTimeMs }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            AppManagerSort.INSTALL_DATE -> compareByDescending<InstalledAppRecord> { it.firstInstallTimeMs }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            AppManagerSort.TARGET_SDK -> compareBy<InstalledAppRecord> { it.targetSdkVersion }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            AppManagerSort.ALIGNMENT_16KB -> compareBy<InstalledAppRecord>(
                { alignmentSortBucket(it.pageAlignmentStatus) },
                { it.appLabel.lowercase(Locale.US) }
            )
        }
        return apps.sortedWith(comparator)
    }

    private fun alignmentSortBucket(status: NativePageAlignmentStatus?): Int = when (status) {
        NativePageAlignmentStatus.LEGACY_4KB -> 0
        null -> 1
        NativePageAlignmentStatus.ALIGNED_16KB -> 2
        NativePageAlignmentStatus.PURE_KOTLIN_JAVA -> 3
    }
}
