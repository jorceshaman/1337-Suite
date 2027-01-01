package com.danielsapps.suite1337.core.system.appbackup

import com.danielsapps.suite1337.core.explorer.apk.ApkPackageComparison
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.system.appmanager.AppBackupSyncBadge
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class BackupCatalogStatus {
    NOT_INSTALLED,
    INSTALLED_CURRENT,
    BACKUP_OUTDATED,
    OLDER_BACKUP_AVAILABLE,
    BACKUP_NEWER_AVAILABLE
}

enum class VersionComparisonStatus {
    NOT_INSTALLED,
    CURRENT_MATCH,
    UPGRADE_AVAILABLE,
    DOWNGRADE_CANDIDATE
}

data class BackedUpApkVersion(
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val fileName: String,
    val archivePath: String,
    val mountId: String,
    val extension: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val certSha256s: Set<String> = emptySet(),
    val isCertMismatch: Boolean = false,
    val comparisonStatus: VersionComparisonStatus = VersionComparisonStatus.NOT_INSTALLED,
    val hasObb: Boolean = false,
    val extDataSidecarPath: String? = null,
    val rootDataSidecarPath: String? = null,
    val rootDataEncrypted: Boolean = false,
    val abis: List<String> = emptyList(),
    val pageAlignment16KbStatus: String = ""
)

data class BackedUpAppGroup(
    val packageName: String,
    val appLabel: String,
    val installedVersionName: String?,
    val installedVersionCode: Long?,
    val installedCertSha256s: Set<String>,
    val status: BackupCatalogStatus,
    val hasCertMismatch: Boolean,
    val versions: List<BackedUpApkVersion>
) {
    val latestVersion: BackedUpApkVersion? get() = versions.maxByOrNull { it.versionCode }
    val rollbackCandidates: List<BackedUpApkVersion>
        get() = versions.filter { it.comparisonStatus == VersionComparisonStatus.DOWNGRADE_CANDIDATE }
}

/**
 * Pure-JVM classifier covering the full catalog status matrix:
 * *Not Installed*, *Installed [Current]*, *Backup Outdated*, *Older Backup Available [Rollback Candidate]*,
 * *Backup Newer Available*, and signing-cert mismatch detection.
 */
object ApkBackupCatalogClassifier {

    fun hasCertMismatch(archiveCerts: Set<String>, installedCerts: Set<String>): Boolean {
        val a = archiveCerts.map(ApkPackageComparison::normalizeSha256).filter { it.isNotEmpty() }.toSet()
        val i = installedCerts.map(ApkPackageComparison::normalizeSha256).filter { it.isNotEmpty() }.toSet()
        return a.isNotEmpty() && i.isNotEmpty() && a.intersect(i).isEmpty()
    }

    fun classifyGroup(
        packageName: String,
        appLabel: String,
        installedVersionCode: Long?,
        installedVersionName: String?,
        installedCertSha256s: Set<String>,
        rawVersions: List<BackedUpApkVersion>
    ): BackedUpAppGroup {
        val sortedVersions = rawVersions
            .sortedWith(compareByDescending<BackedUpApkVersion> { it.versionCode }.thenByDescending { it.modifiedMs })
            .map { v ->
                val mismatch = installedVersionCode != null && hasCertMismatch(v.certSha256s, installedCertSha256s)
                val cmp = when {
                    installedVersionCode == null -> VersionComparisonStatus.NOT_INSTALLED
                    v.versionCode == installedVersionCode -> VersionComparisonStatus.CURRENT_MATCH
                    v.versionCode > installedVersionCode -> VersionComparisonStatus.UPGRADE_AVAILABLE
                    else -> VersionComparisonStatus.DOWNGRADE_CANDIDATE
                }
                v.copy(isCertMismatch = mismatch, comparisonStatus = cmp)
            }

        val maxBackupCode = sortedVersions.maxOfOrNull { it.versionCode }
        val status = when {
            installedVersionCode == null -> BackupCatalogStatus.NOT_INSTALLED
            maxBackupCode == null -> BackupCatalogStatus.NOT_INSTALLED
            maxBackupCode < installedVersionCode -> BackupCatalogStatus.BACKUP_OUTDATED
            maxBackupCode > installedVersionCode -> BackupCatalogStatus.BACKUP_NEWER_AVAILABLE
            sortedVersions.any { it.versionCode < installedVersionCode } -> BackupCatalogStatus.OLDER_BACKUP_AVAILABLE
            else -> BackupCatalogStatus.INSTALLED_CURRENT
        }
        val anyMismatch = sortedVersions.any { it.isCertMismatch }
        return BackedUpAppGroup(
            packageName = packageName,
            appLabel = appLabel.ifBlank { sortedVersions.firstOrNull()?.appLabel ?: packageName },
            installedVersionName = installedVersionName,
            installedVersionCode = installedVersionCode,
            installedCertSha256s = installedCertSha256s,
            status = status,
            hasCertMismatch = anyMismatch,
            versions = sortedVersions
        )
    }

    fun badgeForInstalledApp(
        installedVersionCode: Long,
        group: BackedUpAppGroup?
    ): AppBackupSyncBadge {
        if (group == null || group.versions.isEmpty()) return AppBackupSyncBadge.NOT_BACKED_UP
        val maxCode = group.versions.maxOf { it.versionCode }
        return when {
            maxCode < installedVersionCode -> AppBackupSyncBadge.OUTDATED
            group.versions.any { it.versionCode < installedVersionCode } -> AppBackupSyncBadge.OLDER_AVAILABLE
            else -> AppBackupSyncBadge.CURRENT
        }
    }
}

/** Pure-JVM incremental delta selector ("Back Up Changed / Missing Apps"). */
object ApkIncrementalDeltaPlanner {
    fun selectPackagesNeedingBackup(
        installedApps: List<InstalledAppRecord>,
        catalogByPackage: Map<String, BackedUpAppGroup>,
        includeSystemApps: Boolean = false
    ): List<InstalledAppRecord> = installedApps.filter { app ->
        if (!includeSystemApps && app.isSystemApp) return@filter false
        val group = catalogByPackage[app.packageName.lowercase()]
        val maxBackedUp = group?.versions?.maxOfOrNull { it.versionCode }
        maxBackedUp == null || maxBackedUp < app.versionCode
    }
}

/**
 * Scans any local or remote [ExplorerFileSystem] backup directory (both flat and per-app subfolder
 * layouts), merges `.1337apk_catalog.json` + local embedded `meta.1337apk.json`/`info.json` +
 * filename parsing, links `.extdata.tar.zst` & `.rootdata.tar.zst`/`.1337enc` sidecars, and
 * groups versions by `packageName` against live installed packages.
 */
class ApkBackupCatalogScanner(
    private val destinationWriter: AppBackupDestinationWriter
) {
    suspend fun scanCatalog(
        mountId: String,
        rootFolderPath: String,
        installedApps: List<InstalledAppRecord>
    ): List<BackedUpAppGroup> = withContext(Dispatchers.IO) {
        val fs = runCatching { destinationWriter.resolveTargetFileSystem(mountId, rootFolderPath) }.getOrNull()
            ?: return@withContext emptyList()
        scanCatalog(fs, rootFolderPath, installedApps)
    }

    suspend fun scanCatalog(
        fs: ExplorerFileSystem,
        rootFolderPath: String,
        installedApps: List<InstalledAppRecord>
    ): List<BackedUpAppGroup> = withContext(Dispatchers.IO) {
        val rootNorm = ExplorerPathUtils.normalizePath(rootFolderPath)
        if (fs.stat(rootNorm)?.isDirectory != true) return@withContext emptyList()
        val catalogMap = destinationWriter.readCatalogMap(fs, rootNorm)
        val installedByPkg = installedApps.associateBy { it.packageName.lowercase() }

        val discovered = mutableListOf<BackedUpApkVersion>()
        val rootNodes = runCatching { fs.listDirectory(rootNorm, includeHidden = true) }.getOrDefault(emptyList())
        val sidecarsByDir = HashMap<String, Set<String>>()

        suspend fun scanFolder(folderPath: String, relPrefix: String) {
            val nodes = if (folderPath == rootNorm) rootNodes
            else runCatching { fs.listDirectory(folderPath, includeHidden = true) }.getOrDefault(emptyList())
            val namesInDir = nodes.filterNot { it.isDirectory }.mapTo(HashSet()) { it.name }
            sidecarsByDir[folderPath] = namesInDir

            for (node in nodes) {
                if (node.isDirectory) {
                    if (relPrefix.isEmpty() && !node.name.startsWith(".")) {
                        scanFolder(node.path, node.name)
                    }
                    continue
                }
                if (!ApkBackupNaming.isBackupArchiveFileName(node.name)) continue
                val relKey = if (relPrefix.isEmpty()) node.name else "$relPrefix/${node.name}"
                val meta = catalogMap[relKey]
                    ?: if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        readLocalZipMetadata(File(node.path))
                    } else null
                val parsedName = ApkBackupNaming.parseArchiveFileName(node.name)
                val pkgName = meta?.packageName
                    ?: relPrefix.takeIf { it.contains('.') }
                    ?: parsedName?.sanitizedLabel
                    ?: node.name.substringBeforeLast('.')
                val appLabel = meta?.appLabel ?: parsedName?.sanitizedLabel?.replace('_', ' ') ?: pkgName
                val versionName = meta?.versionName ?: parsedName?.versionName ?: "N/A"
                val versionCode = meta?.versionCode?.takeIf { it > 0L } ?: parsedName?.versionCode ?: 0L
                val ext = meta?.containerExtension?.takeIf { it.isNotBlank() }
                    ?: parsedName?.extension
                    ?: node.name.substringAfterLast('.', "apk").lowercase()

                val extSidecar = meta?.extDataSidecarName?.takeIf { it in namesInDir }
                    ?.let { ExplorerPathUtils.joinPath(folderPath, it) }
                val rootSidecar = meta?.rootDataSidecarName?.takeIf { it in namesInDir }
                    ?.let { ExplorerPathUtils.joinPath(folderPath, it) }

                discovered += BackedUpApkVersion(
                    packageName = pkgName,
                    appLabel = appLabel,
                    versionName = versionName,
                    versionCode = versionCode,
                    fileName = node.name,
                    archivePath = node.path,
                    mountId = fs.mountId,
                    extension = ext,
                    sizeBytes = node.sizeBytes.coerceAtLeast(meta?.archiveSizeBytes ?: 0L),
                    modifiedMs = node.lastModifiedMs.takeIf { it > 0L } ?: meta?.createdAtMs ?: 0L,
                    certSha256s = meta?.certSha256s?.toSet().orEmpty(),
                    hasObb = !meta?.obbEntries.isNullOrEmpty() || ext == "xapk",
                    extDataSidecarPath = extSidecar,
                    rootDataSidecarPath = rootSidecar,
                    rootDataEncrypted = meta?.rootDataEncrypted == true || (rootSidecar?.endsWith(".1337enc") == true),
                    abis = meta?.abis.orEmpty(),
                    pageAlignment16KbStatus = meta?.pageAlignment16KbStatus.orEmpty()
                )
            }
        }

        scanFolder(rootNorm, "")

        discovered
            .groupBy { it.packageName.lowercase() }
            .map { (_, versions) ->
                val canonicalPkg = versions.first().packageName
                val installed = installedByPkg[canonicalPkg.lowercase()]
                ApkBackupCatalogClassifier.classifyGroup(
                    packageName = canonicalPkg,
                    appLabel = installed?.appLabel ?: versions.first().appLabel,
                    installedVersionCode = installed?.versionCode,
                    installedVersionName = installed?.versionName,
                    installedCertSha256s = installed?.certSha256s.orEmpty(),
                    rawVersions = versions
                )
            }
            .sortedBy { it.appLabel.lowercase() }
    }

    private fun readLocalZipMetadata(file: File): ApkBackupSidecarMetadata? = runCatching {
        if (!file.isFile) return@runCatching null
        ZipFile(file).use { zip ->
            zip.getEntry(ApkBackupSidecarMetadata.META_FILE_NAME)?.let { e ->
                zip.getInputStream(e).use { inp ->
                    return@runCatching ApkBackupSidecarMetadata.fromMetaJson(ApkBackupPackager.readBoundedUtf8(inp))
                }
            }
            zip.getEntry(ApkBackupSidecarMetadata.SAI_INFO_FILE_NAME)?.let { e ->
                zip.getInputStream(e).use { inp ->
                    return@runCatching ApkBackupSidecarMetadata.fromSaiInfoJson(ApkBackupPackager.readBoundedUtf8(inp))
                }
            }
            null
        }
    }.getOrNull()
}
