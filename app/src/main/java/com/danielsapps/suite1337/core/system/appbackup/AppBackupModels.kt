package com.danielsapps.suite1337.core.system.appbackup

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.util.Locale

enum class ApkAutoBackupMode(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    OFF(R.string.app_backup_auto_mode_off),
    ALL_USER_APPS(R.string.app_backup_auto_mode_all_user),
    SIDELOADED_AND_OBTAINIUM(R.string.app_backup_auto_mode_sideloaded),
    STARRED_WATCHLIST(R.string.app_backup_auto_mode_watchlist);

    companion object {
        fun fromStored(raw: String?): ApkAutoBackupMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

enum class ApkBackupFolderLayout(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    PER_APP_SUBFOLDERS(R.string.app_backup_layout_per_app),
    FLAT_FOLDER(R.string.app_backup_layout_flat);

    companion object {
        fun fromStored(raw: String?): ApkBackupFolderLayout =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PER_APP_SUBFOLDERS
    }
}

enum class ApkBackupVersionsToKeep(
    val maxVersions: Int?,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    KEEP_1(1, R.string.app_backup_keep_1),
    KEEP_2(2, R.string.app_backup_keep_2),
    KEEP_3(3, R.string.app_backup_keep_3),
    KEEP_5(5, R.string.app_backup_keep_5),
    KEEP_ALL(null, R.string.app_backup_keep_all);

    companion object {
        fun fromStored(raw: String?): ApkBackupVersionsToKeep =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: KEEP_3
    }
}

data class AppBackupOptions(
    val includeObb: Boolean = false,
    val includeExternalData: Boolean = false,
    val includeRootData: Boolean = false,
    val encryptRootDataPassphrase: CharArray? = null,
    val folderLayout: ApkBackupFolderLayout = ApkBackupFolderLayout.PER_APP_SUBFOLDERS,
    val versionsToKeep: ApkBackupVersionsToKeep = ApkBackupVersionsToKeep.KEEP_3,
    val targetMountId: String = DEFAULT_BACKUP_MOUNT_ID,
    val targetFolderPath: String = DEFAULT_BACKUP_FOLDER_PATH
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AppBackupOptions) return false
        return includeObb == other.includeObb &&
            includeExternalData == other.includeExternalData &&
            includeRootData == other.includeRootData &&
            folderLayout == other.folderLayout &&
            versionsToKeep == other.versionsToKeep &&
            targetMountId == other.targetMountId &&
            targetFolderPath == other.targetFolderPath
    }

    override fun hashCode(): Int {
        var r = includeObb.hashCode()
        r = 31 * r + includeExternalData.hashCode()
        r = 31 * r + includeRootData.hashCode()
        r = 31 * r + folderLayout.hashCode()
        r = 31 * r + versionsToKeep.hashCode()
        r = 31 * r + targetMountId.hashCode()
        r = 31 * r + targetFolderPath.hashCode()
        return r
    }

    companion object {
        const val DEFAULT_BACKUP_MOUNT_ID = "local_primary"
        const val DEFAULT_BACKUP_FOLDER_PATH = "/storage/emulated/0/1337 Suite/APK Backups"
    }
}

data class ApkBackupSidecarMetadata(
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val minSdkVersion: Int = 0,
    val targetSdkVersion: Int = 0,
    val splitEntries: List<String> = emptyList(),
    val obbEntries: List<String> = emptyList(),
    val certSha256s: List<String> = emptyList(),
    val abis: List<String> = emptyList(),
    val pageAlignment16KbStatus: String = "PURE_KOTLIN_JAVA",
    val installerPackageName: String? = null,
    val isSystemApp: Boolean = false,
    val createdAtMs: Long = 0L,
    val containerExtension: String = "apk",
    val archiveFileName: String = "",
    val archiveSizeBytes: Long = 0L,
    val sampleSha256: String = "",
    val fullSha256: String? = null,
    val extDataSidecarName: String? = null,
    val rootDataSidecarName: String? = null,
    val rootDataEncrypted: Boolean = false,
    val rootDataUid: Int = -1
) {
    fun toMetaJson(): String = ImmichJson.stringify(
        ImmichJson.obj(
            "schema" to META_SCHEMA_VERSION,
            "packageName" to packageName,
            "appLabel" to appLabel,
            "versionName" to versionName,
            "versionCode" to versionCode,
            "minSdkVersion" to minSdkVersion,
            "targetSdkVersion" to targetSdkVersion,
            "splitEntries" to ImmichJson.arr(splitEntries),
            "obbEntries" to ImmichJson.arr(obbEntries),
            "certSha256s" to ImmichJson.arr(certSha256s),
            "abis" to ImmichJson.arr(abis),
            "pageAlignment16KbStatus" to pageAlignment16KbStatus,
            "installerPackageName" to installerPackageName,
            "isSystemApp" to isSystemApp,
            "createdAtMs" to createdAtMs,
            "containerExtension" to containerExtension,
            "archiveFileName" to archiveFileName,
            "archiveSizeBytes" to archiveSizeBytes,
            "sampleSha256" to sampleSha256.takeIf { it.isNotBlank() },
            "fullSha256" to fullSha256?.takeIf { it.isNotBlank() },
            "extDataSidecarName" to extDataSidecarName,
            "rootDataSidecarName" to rootDataSidecarName,
            "rootDataEncrypted" to rootDataEncrypted,
            "rootDataUid" to rootDataUid.takeIf { it >= 0 }
        )
    )

    /** SAI-compatible `info.json` bundled inside `.apks` archives. */
    fun toSaiInfoJson(): String = ImmichJson.stringify(
        ImmichJson.obj(
            "package_name" to packageName,
            "label" to appLabel,
            "version_name" to versionName,
            "version_code" to versionCode,
            "min_sdk" to minSdkVersion,
            "target_sdk" to targetSdkVersion,
            "export_timestamp" to createdAtMs,
            "split_configs" to ImmichJson.arr(splitEntries),
            "backup_components" to ImmichJson.arr(
                buildList {
                    add("apk")
                    if (obbEntries.isNotEmpty()) add("obb")
                }
            )
        )
    )

    /** XAPK-compatible `manifest.json` bundled inside `.xapk` archives containing OBBs. */
    fun toXapkManifestJson(totalBytes: Long, obbSizes: Map<String, Long>): String {
        val splitItems = buildList {
            add(ImmichJson.obj("file" to "base.apk", "id" to "base"))
            for (split in splitEntries) {
                if (split == "base.apk") continue
                add(ImmichJson.obj("file" to split, "id" to split.removeSuffix(".apk")))
            }
        }
        val expansionItems = if (obbEntries.isNotEmpty()) {
            obbEntries.map { obb ->
                ImmichJson.obj(
                    "file" to obb,
                    "install_location" to "EXTERNAL_STORAGE",
                    "install_path" to obb,
                    "size" to obbSizes[obb]
                )
            }
        } else {
            null
        }
        return ImmichJson.stringify(
            ImmichJson.obj(
                "xapk_version" to 2,
                "package_name" to packageName,
                "name" to appLabel,
                "version_code" to versionCode.toString(),
                "version_name" to versionName,
                "min_sdk_version" to minSdkVersion.toString(),
                "target_sdk_version" to targetSdkVersion.toString(),
                "total_size" to totalBytes,
                "icon" to if (iconShouldBeIncluded()) "icon.png" else null,
                "split_apks" to ImmichJson.arr(splitItems),
                "expansions" to expansionItems?.let { ImmichJson.arr(it) }
            )
        )
    }

    private fun iconShouldBeIncluded(): Boolean = true

    companion object {
        const val META_FILE_NAME = "meta.1337apk.json"
        const val SAI_INFO_FILE_NAME = "info.json"
        const val XAPK_MANIFEST_FILE_NAME = "manifest.json"
        const val META_SCHEMA_VERSION = 1

        fun fromMetaJson(rawJson: String): ApkBackupSidecarMetadata? =
            ImmichJson.parseObjectOrNull(rawJson)?.let(::fromMetaJsonObject)

        fun fromMetaJsonObject(o: ImmichJsonObject): ApkBackupSidecarMetadata? {
            val pkg = o.string("packageName")?.trim().orEmpty()
            if (pkg.isEmpty()) return null
            return ApkBackupSidecarMetadata(
                packageName = pkg,
                appLabel = o.nonBlankString("appLabel") ?: pkg,
                versionName = o.nonBlankString("versionName") ?: "1.0",
                versionCode = o.long("versionCode") ?: 0L,
                minSdkVersion = o.int("minSdkVersion") ?: 0,
                targetSdkVersion = o.int("targetSdkVersion") ?: 0,
                splitEntries = o.array("splitEntries").toTrimmedStringList(),
                obbEntries = o.array("obbEntries").toTrimmedStringList(),
                certSha256s = o.array("certSha256s").toTrimmedStringList(),
                abis = o.array("abis").toTrimmedStringList(),
                pageAlignment16KbStatus = o.nonBlankString("pageAlignment16KbStatus") ?: "PURE_KOTLIN_JAVA",
                installerPackageName = o.nonBlankString("installerPackageName"),
                isSystemApp = o.boolean("isSystemApp") ?: false,
                createdAtMs = o.long("createdAtMs") ?: 0L,
                containerExtension = o.nonBlankString("containerExtension") ?: "apk",
                archiveFileName = o.string("archiveFileName").orEmpty(),
                archiveSizeBytes = o.long("archiveSizeBytes") ?: 0L,
                sampleSha256 = o.string("sampleSha256").orEmpty(),
                fullSha256 = o.nonBlankString("fullSha256"),
                extDataSidecarName = o.nonBlankString("extDataSidecarName"),
                rootDataSidecarName = o.nonBlankString("rootDataSidecarName"),
                rootDataEncrypted = o.boolean("rootDataEncrypted") ?: false,
                rootDataUid = o.int("rootDataUid") ?: -1
            )
        }

        fun fromSaiInfoJson(rawJson: String): ApkBackupSidecarMetadata? {
            val o = ImmichJson.parseObjectOrNull(rawJson) ?: return null
            val pkg = o.string("package_name")?.trim().orEmpty()
            if (pkg.isEmpty()) return null
            return ApkBackupSidecarMetadata(
                packageName = pkg,
                appLabel = o.nonBlankString("label") ?: pkg,
                versionName = o.nonBlankString("version_name") ?: "1.0",
                versionCode = o.long("version_code") ?: 0L,
                minSdkVersion = o.int("min_sdk") ?: 0,
                targetSdkVersion = o.int("target_sdk") ?: 0,
                splitEntries = o.array("split_configs").toTrimmedStringList(),
                createdAtMs = o.long("export_timestamp") ?: 0L
            )
        }

        private fun ImmichJsonArray?.toTrimmedStringList(): List<String> =
            this?.strings()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    }
}

data class ParsedApkBackupFileName(
    val sanitizedLabel: String,
    val versionName: String,
    val versionCode: Long,
    val extension: String
)

object ApkBackupNaming {
    val SUPPORTED_ARCHIVE_EXTENSIONS: Set<String> = setOf("apk", "apks", "xapk", "apkm")
    private val ARCHIVE_NAME_REGEX = Regex("^(.+)_v(.+)_\\((\\d+)\\)\\.(apk|apks|xapk|apkm)$", RegexOption.IGNORE_CASE)

    fun sanitizeAppLabel(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
        return cleaned.ifBlank { "App" }.take(64)
    }

    fun sanitizeVersionName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\s\\p{Cntrl}]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
        return cleaned.ifBlank { "0" }.take(40)
    }

    fun sanitizePackageSubfolder(packageName: String): String {
        val cleaned = packageName.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.trimStart('.').ifBlank { "unknown.package" }.take(120)
    }

    /** Formats `<SanitizedAppLabel>_v<VersionName>_(<VersionCode>).<ext>`. */
    fun buildArchiveFileName(
        appLabel: String,
        versionName: String,
        versionCode: Long,
        extension: String
    ): String {
        val safeLabel = sanitizeAppLabel(appLabel)
        val safeVersion = sanitizeVersionName(versionName)
        val ext = extension.trim().trimStart('.').lowercase(Locale.US)
            .takeIf { it in SUPPORTED_ARCHIVE_EXTENSIONS } ?: "apk"
        return "${safeLabel}_v${safeVersion}_(${versionCode.coerceAtLeast(0L)}).$ext"
    }

    fun parseArchiveFileName(fileName: String): ParsedApkBackupFileName? {
        val match = ARCHIVE_NAME_REGEX.matchEntire(fileName.trim()) ?: return null
        val versionCode = match.groupValues[3].toLongOrNull() ?: return null
        return ParsedApkBackupFileName(
            sanitizedLabel = match.groupValues[1],
            versionName = match.groupValues[2],
            versionCode = versionCode,
            extension = match.groupValues[4].lowercase(Locale.US)
        )
    }

    fun isBackupArchiveFileName(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in SUPPORTED_ARCHIVE_EXTENSIONS
    }
}

data class RetentionVersionEntry<T>(
    val payload: T,
    val versionCode: Long,
    val modifiedMs: Long,
    val fileName: String
)

/**
 * Pure-JVM per-app version retention pruning policy.
 * Always retains the newest `keepLastK` builds (`versionCode DESC`, `modifiedMs DESC`, `fileName DESC`)
 * and returns only excess older builds to delete after a newly created archive passes verification.
 */
object AppBackupRetentionPolicy {
    fun <T> selectVersionsToPrune(
        versions: List<RetentionVersionEntry<T>>,
        keepLastK: Int?
    ): List<T> {
        if (keepLastK == null || keepLastK <= 0 || versions.size <= keepLastK) {
            return emptyList()
        }
        val sortedNewestFirst = versions.sortedWith(
            compareByDescending<RetentionVersionEntry<T>> { it.versionCode }
                .thenByDescending { it.modifiedMs }
                .thenByDescending { it.fileName }
        )
        return sortedNewestFirst.drop(keepLastK).map { it.payload }
    }

    fun <T> selectVersionsToPrune(
        versions: List<RetentionVersionEntry<T>>,
        policy: ApkBackupVersionsToKeep
    ): List<T> = selectVersionsToPrune(versions, policy.maxVersions)
}
