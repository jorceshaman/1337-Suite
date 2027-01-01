package com.danielsapps.suite1337.core.system.appmanager

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import com.danielsapps.suite1337.core.explorer.apk.ApkNativeLibAudit
import com.danielsapps.suite1337.core.explorer.apk.ApkSplitBundlePlanner
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateFormatter
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupNaming
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupPackager
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupSidecarMetadata
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Loads installed user & system packages via `PackageManager`, caches per-build `16 KB` native
 * `.so` ELF alignment audits, renders app icons, and stages byte-identical `.apk` / `STORED`
 * `.apks` packages for 1-tap sharing (`SmartShareBottomSheet` / `LocalSend`).
 */
class InstalledAppInventoryRepository(
    context: Context
) {
    private val appContext = context.applicationContext
    private val pm: PackageManager get() = appContext.packageManager

    private val auditCache = ConcurrentHashMap<String, ApkNativeLibAudit>()
    private val auditSemaphore = Semaphore(4)

    val shareStagingDir: File
        get() = File(appContext.externalCacheDir ?: appContext.cacheDir, SHARE_STAGING_DIR_NAME)
            .apply { if (!exists()) mkdirs() }

    suspend fun loadInstalledApps(
        starredPackages: Set<String> = emptySet()
    ): List<InstalledAppRecord> = withContext(Dispatchers.IO) {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val packages: List<PackageInfo> = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(flags)
            }
        }.getOrDefault(emptyList())

        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val starredLower = starredPackages.mapTo(HashSet()) { it.lowercase() }

        packages.mapNotNull { pkgInfo ->
            val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null
            buildRecord(pkgInfo, appInfo, extRoot, appInfo.packageName.lowercase() in starredLower)
        }.sortedBy { it.appLabel.lowercase() }
    }

    suspend fun getInstalledApp(
        packageName: String,
        starredPackages: Set<String> = emptySet()
    ): InstalledAppRecord? = withContext(Dispatchers.IO) {
        val pkgInfo = querySinglePackage(packageName) ?: return@withContext null
        val appInfo = pkgInfo.applicationInfo ?: return@withContext null
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        buildRecord(pkgInfo, appInfo, extRoot, packageName.lowercase() in starredPackages.map { it.lowercase() })
    }

    suspend fun runNativeAlignmentAudits(
        records: List<InstalledAppRecord>,
        onBatchUpdated: (Map<String, ApkNativeLibAudit>) -> Unit
    ) = withContext(Dispatchers.IO) {
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        val updates = ConcurrentHashMap<String, ApkNativeLibAudit>()
        val pending = records.filter { it.pageAlignmentStatus == null }
        if (pending.isEmpty()) return@withContext

        pending.chunked(12).forEach { chunk ->
            coroutineScope {
                chunk.map { rec ->
                    async {
                        auditSemaphore.withPermit {
                            val audit = auditPackageNativeLibs(rec, supportedAbis)
                            updates[rec.packageName] = audit
                        }
                    }
                }.awaitAll()
            }
            onBatchUpdated(HashMap(updates))
        }
    }

    fun auditPackageNativeLibs(
        record: InstalledAppRecord,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList()
    ): ApkNativeLibAudit {
        val cacheKey = "${record.packageName}:${record.versionCode}:${record.lastUpdateTimeMs}"
        auditCache[cacheKey]?.let { return it }
        val apkFiles = (listOf(record.baseApkPath) + record.splitApkPaths)
            .map { File(it) }
            .filter { it.isFile }
        val audits = apkFiles.mapNotNull { file ->
            runCatching { ApkSplitBundlePlanner.scanApkNativeLibsAndAlignment(file, supportedAbis) }.getOrNull()
        }
        val merged = if (audits.isEmpty()) {
            ApkNativeLibAudit(emptyList(), true, NativePageAlignmentStatus.PURE_KOTLIN_JAVA, 0)
        } else {
            ApkSplitBundlePlanner.mergeNativeAudits(audits, supportedAbis)
        }
        auditCache[cacheKey] = merged
        return merged
    }

    fun loadAppIconBitmap(packageName: String, maxSizePx: Int = 128): Bitmap? = runCatching {
        val drawable = pm.getApplicationIcon(packageName)
        drawableToBitmap(drawable, maxSizePx)
    }.getOrNull()

    fun encodeAppIconPng(packageName: String, maxSizePx: Int = 192): ByteArray? = runCatching {
        val bmp = loadAppIconBitmap(packageName, maxSizePx) ?: return@runCatching null
        ByteArrayOutputStream().use { bos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 95, bos)
            bos.toByteArray()
        }
    }.getOrNull()

    suspend fun stagePackageForShare(record: InstalledAppRecord): File = withContext(Dispatchers.IO) {
        pruneOldShareStaging()
        val ext = if (record.isSplitApp) "apks" else "apk"
        val fileName = ApkBackupNaming.buildArchiveFileName(
            appLabel = record.appLabel,
            versionName = record.versionName,
            versionCode = record.versionCode,
            extension = ext
        )
        val outFile = File(shareStagingDir, fileName)
        val baseFile = File(record.baseApkPath)
        if (!baseFile.isFile) {
            throw IOException("Base APK is not readable for ${record.packageName}")
        }
        if (!record.isSplitApp) {
            ApkBackupPackager.packageStandaloneApk(baseFile, outFile)
        } else {
            val splitFiles = record.splitApkPaths.map { File(it) }.filter { it.isFile }
            val meta = ApkBackupSidecarMetadata(
                packageName = record.packageName,
                appLabel = record.appLabel,
                versionName = record.versionName,
                versionCode = record.versionCode,
                minSdkVersion = record.minSdkVersion,
                targetSdkVersion = record.targetSdkVersion,
                splitEntries = splitFiles.map { it.name },
                certSha256s = record.certSha256s.toList(),
                abis = record.detectedAbis,
                pageAlignment16KbStatus = (record.pageAlignmentStatus ?: NativePageAlignmentStatus.PURE_KOTLIN_JAVA).name,
                installerPackageName = record.installerPackageName,
                isSystemApp = record.isSystemApp,
                createdAtMs = System.currentTimeMillis(),
                containerExtension = ext,
                archiveFileName = fileName
            )
            ApkBackupPackager.packageSplitBundle(
                baseApkFile = baseFile,
                splitApkFiles = splitFiles,
                obbEntries = emptyList(),
                iconPngBytes = encodeAppIconPng(record.packageName),
                meta = meta,
                outputFile = outFile
            )
        }
        outFile
    }

    fun pruneOldShareStaging(maxAgeMs: Long = 6L * 60L * 60L * 1000L) {
        val now = System.currentTimeMillis()
        shareStagingDir.listFiles()?.forEach { file ->
            if (file.isFile && (now - file.lastModified()) > maxAgeMs) {
                runCatching { file.delete() }
            }
        }
    }

    fun clearAuditCache() {
        auditCache.clear()
    }

    private fun buildRecord(
        pkgInfo: PackageInfo,
        appInfo: ApplicationInfo,
        extRoot: File?,
        isWatchlisted: Boolean
    ): InstalledAppRecord {
        val basePath = appInfo.publicSourceDir ?: appInfo.sourceDir.orEmpty()
        val splits = appInfo.splitPublicSourceDirs?.filter { it.isNotBlank() }.orEmpty()
        val baseSize = basePath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).length() }.getOrDefault(0L) } ?: 0L
        val splitsSize = splits.sumOf { p -> runCatching { File(p).length() }.getOrDefault(0L) }
        val obbDir = extRoot?.let { File(it, "Android/obb/${pkgInfo.packageName}") }
        val obbFiles = runCatching { obbDir?.listFiles { f -> f.isFile && f.name.endsWith(".obb", ignoreCase = true) } }
            .getOrNull().orEmpty()
        val obbSize = obbFiles.sumOf { it.length().coerceAtLeast(0L) }
        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        val installer = resolveInstallerPackage(pkgInfo.packageName)
        val certs = extractCertSha256s(pkgInfo)
        val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: pkgInfo.packageName
        val cacheKey = "${pkgInfo.packageName}:${pkgInfo.longVersionCode}:${pkgInfo.lastUpdateTime}"
        val cachedAudit = auditCache[cacheKey]
        return InstalledAppRecord(
            packageName = pkgInfo.packageName,
            appLabel = label,
            versionName = pkgInfo.versionName.orEmpty().ifBlank { "N/A" },
            versionCode = pkgInfo.longVersionCode,
            minSdkVersion = appInfo.minSdkVersion,
            targetSdkVersion = appInfo.targetSdkVersion,
            isSystemApp = isSystem,
            isEnabled = appInfo.enabled,
            isSplitApp = splits.isNotEmpty(),
            splitCount = splits.size + 1,
            baseApkPath = basePath,
            splitApkPaths = splits,
            totalApkSizeBytes = baseSize + splitsSize,
            obbSizeBytes = obbSize,
            hasObb = obbFiles.isNotEmpty(),
            firstInstallTimeMs = pkgInfo.firstInstallTime,
            lastUpdateTimeMs = pkgInfo.lastUpdateTime,
            installerPackageName = installer,
            installSourceKind = AppInventoryQueryEngine.classifyInstallSource(installer, isSystem),
            certSha256s = certs,
            detectedAbis = cachedAudit?.detectedAbis.orEmpty(),
            pageAlignmentStatus = cachedAudit?.pageAlignmentStatus,
            uid = appInfo.uid,
            isWatchlisted = isWatchlisted
        )
    }

    private fun querySinglePackage(packageName: String): PackageInfo? = runCatching {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }.getOrNull()

    private fun resolveInstallerPackage(packageName: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    }.getOrNull()

    private fun extractCertSha256s(pkgInfo: PackageInfo): Set<String> {
        val signingInfo = pkgInfo.signingInfo ?: return emptySet()
        val sigs = signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?: signingInfo.signingCertificateHistory
            ?: return emptySet()
        return sigs.flatMap { sig ->
            runCatching { ApkCertificateFormatter.parseCertificates(sig.toByteArray()).map { it.sha256 } }
                .getOrDefault(emptyList())
        }.toSet()
    }

    private fun drawableToBitmap(drawable: Drawable, maxSizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null &&
            drawable.bitmap.width <= maxSizePx && drawable.bitmap.height <= maxSizePx
        ) {
            return drawable.bitmap
        }
        val w = drawable.intrinsicWidth.coerceIn(48, maxSizePx)
        val h = drawable.intrinsicHeight.coerceIn(48, maxSizePx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    companion object {
        const val SHARE_STAGING_DIR_NAME = "apk_share_staging"
    }
}
