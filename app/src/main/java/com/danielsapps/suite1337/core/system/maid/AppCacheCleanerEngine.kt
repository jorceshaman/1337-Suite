package com.danielsapps.suite1337.core.system.maid

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootShellBridge
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuGateway
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.system.appmanager.AppPrivilegedActionsController
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Privilege-tiered **AppCleaner** (zero Accessibility screen-tapping):
 * - Unprivileged: `StorageStatsManager` reporting (when Usage Access is granted) + direct external
 *   cache / `.Trash` cleanup + 1-tap System Storage settings shortcut per app.
 * - Shizuku (`uid 2000`): deletes `/Android/data/<pkg>/cache`, `code_cache`, `files/.Trash`,
 *   WebView cache, and invokes `pm trim-caches`.
 * - Root (`su`): surgically deletes **contents** of `/data/data/<pkg>/cache` & `code_cache` and
 *   `/data/user_de/0/<pkg>/cache` & `code_cache` while leaving `databases/`, `shared_prefs/`, and `files/` intact.
 */
class AppCacheCleanerEngine(
    private val context: Context,
    private val shizukuProvider: () -> ShizukuPrivilegeManager? = { null },
    private val isShizukuInitialized: () -> Boolean = { false },
    private val rootProvider: () -> RootPrivilegeManager? = { null },
    private val isRootInitialized: () -> Boolean = { false }
) {
    private val appContext = context.applicationContext

    fun hasUsageAccessPermission(): Boolean = hasUsageAccessPermission(appContext)

    fun detectPrivilegeTier(): MaidPrivilegeTier = when {
        isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED -> MaidPrivilegeTier.ROOT
        isShizukuInitialized() && shizukuProvider()?.isActivelyAuthorized == true -> MaidPrivilegeTier.SHIZUKU
        else -> MaidPrivilegeTier.UNPRIVILEGED
    }

    suspend fun scan(
        protectedContext: MaidProtectedContext,
        includeSystemApps: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): List<AppCacheFinding> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val statsManager = appContext.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
        val hasUsageStats = hasUsageAccessPermission(appContext)
        val tier = detectPrivilegeTier()
        val shizuku = if (isShizukuInitialized()) shizukuProvider()?.takeIf { it.isActivelyAuthorized } else null
        val rootShell = if (isRootInitialized()) rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }?.daemon else null
        val primaryRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("/storage/emulated/0")

        val packages = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())

        val results = ArrayList<AppCacheFinding>()
        for (pkgInfo in packages) {
            currentCoroutineContext().ensureActive()
            val appInfo = pkgInfo.applicationInfo ?: continue
            val pkg = pkgInfo.packageName
            if (pkg == appContext.packageName) continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (isSystem && !includeSystemApps) continue
            if (MaidSafetyGuard.isPackageExcluded(pkg, protectedContext)) continue

            onProgress(pkg)
            val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: pkg

            val reportedCacheBytes = if (hasUsageStats && statsManager != null) {
                runCatching {
                    statsManager.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle()).cacheBytes
                }.getOrDefault(0L).coerceAtLeast(0L)
            } else 0L

            val candidatePaths = mutableListOf<String>()
            var directBytes = 0L

            val externalRelSubdirs = listOf(
                "Android/data/$pkg/cache",
                "Android/data/$pkg/code_cache",
                "Android/data/$pkg/files/.Trash",
                "Android/data/$pkg/files/thumbnails"
            )
            for (rel in externalRelSubdirs) {
                val fullPath = "$primaryRoot/$rel"
                if (MaidSafetyGuard.isProtectedPath(fullPath, protectedContext, pkg)) continue
                val f = File(fullPath)
                if (f.isDirectory && f.canRead()) {
                    val b = measureLocalBytes(f)
                    if (b > 0L) {
                        candidatePaths += fullPath
                        directBytes += b
                    }
                } else if (shizuku != null) {
                    val b = measureShizukuBytes(shizuku, fullPath)
                    if (b > 0L) {
                        candidatePaths += fullPath
                        directBytes += b
                    }
                }
            }

            if (rootShell != null && AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(pkg)) {
                val rootTargets = listOf(
                    "/data/data/$pkg/cache",
                    "/data/data/$pkg/code_cache",
                    "/data/data/$pkg/app_webview/Cache",
                    "/data/user_de/0/$pkg/cache",
                    "/data/user_de/0/$pkg/code_cache"
                )
                for (rPath in rootTargets) {
                    if (MaidSafetyGuard.isProtectedPath(rPath, protectedContext, pkg)) continue
                    val b = measureRootBytes(rootShell, rPath)
                    if (b > 0L) {
                        candidatePaths += rPath
                        directBytes += b
                    }
                }
            }

            if (reportedCacheBytes > 0L || directBytes > 0L) {
                results += AppCacheFinding(
                    id = "appcache:$pkg",
                    packageName = pkg,
                    appLabel = label,
                    reportedCacheBytes = reportedCacheBytes,
                    reclaimableDirectBytes = directBytes,
                    accessibleCachePaths = candidatePaths.distinct(),
                    privilegeTier = when {
                        rootShell != null -> MaidPrivilegeTier.ROOT
                        shizuku != null -> MaidPrivilegeTier.SHIZUKU
                        else -> tier
                    },
                    isSystemApp = isSystem,
                    isSelected = directBytes > 0L
                )
            }
        }
        results.sortedByDescending { it.displayBytes }
    }

    suspend fun cleanSelected(
        selectedFindings: List<AppCacheFinding>,
        protectedContext: MaidProtectedContext,
        thumbDbStore: MirroredThumbDbStore? = null,
        shizukuGatewayOverride: ShizukuGateway? = null,
        rootShellOverride: RootShellBridge? = null
    ): MaidCleanSummary = withContext(Dispatchers.IO) {
        var deletedCount = 0
        var failedCount = 0
        var skippedProtected = 0
        var reclaimedBytes = 0L
        var usedTrimCaches = false
        val deletedDirs = ArrayList<String>()
        val failures = ArrayList<String>()

        val shizuku = shizukuGatewayOverride ?: if (isShizukuInitialized()) {
            shizukuProvider()?.takeIf { it.isActivelyAuthorized }
        } else null
        val rootShell = rootShellOverride ?: if (isRootInitialized()) {
            rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }?.daemon
        } else null

        for (finding in selectedFindings) {
            currentCoroutineContext().ensureActive()
            if (MaidSafetyGuard.isPackageExcluded(finding.packageName, protectedContext)) {
                skippedProtected++
                continue
            }
            if (!AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(finding.packageName)) {
                failedCount++
                failures.add(finding.packageName)
                continue
            }
            var appAnyDeleted = false
            for (path in finding.accessibleCachePaths) {
                if (MaidSafetyGuard.isProtectedPath(path, protectedContext, finding.packageName)) {
                    skippedProtected++
                    continue
                }
                if (!isAllowedCacheOnlyPath(path, finding.packageName)) {
                    skippedProtected++
                    continue
                }
                val isRootPrivate = path.startsWith("/data/data/") || path.startsWith("/data/user_de/")
                val ok = when {
                    isRootPrivate && rootShell != null -> clearRootDirectoryContentsOnly(rootShell, path)
                    shizuku != null && path.contains("/Android/data/") -> runCatching {
                        shizuku.delete(path, recursive = true)
                    }.getOrDefault(false)
                    else -> clearLocalDirectoryContents(File(path))
                }
                if (ok) {
                    appAnyDeleted = true
                    deletedDirs.add(path)
                } else {
                    failedCount++
                    failures.add(path)
                }
            }
            if (appAnyDeleted) {
                deletedCount++
                reclaimedBytes += finding.reclaimableDirectBytes.coerceAtLeast(0L)
            }
        }

        if (shizukuGatewayOverride == null && isShizukuInitialized()) {
            val mgr = shizukuProvider()
            if (mgr != null && mgr.isActivelyAuthorized && selectedFindings.isNotEmpty()) {
                usedTrimCaches = mgr.trimCaches().isSuccess
            }
        }

        val (prunedThumbs, prunedHashes) = MaidSafetyGuard.pruneMirroredStoresForDeletedPaths(
            thumbDbStore = thumbDbStore,
            deletedFilePaths = emptyList(),
            deletedDirPaths = deletedDirs
        )
        MaidCleanSummary(
            deletedCount = deletedCount,
            failedCount = failedCount,
            skippedProtectedCount = skippedProtected,
            reclaimedBytes = reclaimedBytes,
            prunedThumbEntries = prunedThumbs,
            prunedHashEntries = prunedHashes,
            usedShellTrimCaches = usedTrimCaches,
            deletedPaths = deletedDirs,
            failures = failures
        )
    }

    private fun clearLocalDirectoryContents(dir: File): Boolean {
        if (!dir.exists()) return true
        if (!dir.isDirectory) return false
        var allOk = true
        dir.listFiles()?.forEach { child ->
            val ok = if (child.isDirectory) child.deleteRecursively() else child.delete()
            if (!ok) allOk = false
        }
        return allOk
    }

    private suspend fun clearRootDirectoryContentsOnly(shell: RootShellBridge, dirPath: String): Boolean {
        val q = PosixShellEscape.quote(dirPath)
        val cmd = "[ -d $q ] && find $q -mindepth 1 -maxdepth 1 -exec rm -rf -- {} + || true"
        return runCatching { shell.execute(cmd).isSuccess }.getOrDefault(false)
    }

    private fun measureLocalBytes(dir: File, maxEntries: Int = 1_500): Long {
        var count = 0
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty() && count < maxEntries) {
            val cur = stack.removeLast()
            val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
            for (c in children) {
                count++
                if (c.isFile) total += c.length().coerceAtLeast(0L)
                else if (c.isDirectory && count < maxEntries) stack.addLast(c)
                if (count >= maxEntries) break
            }
        }
        return total
    }

    private suspend fun measureShizukuBytes(gateway: ShizukuGateway, dirPath: String, maxEntries: Int = 300): Long {
        val entries = runCatching { gateway.listDirectory(dirPath, includeHidden = true) }.getOrNull() ?: return 0L
        var count = 0
        var total = 0L
        val stack = ArrayDeque<String>()
        entries.forEach { e ->
            count++
            if (e.kind == ExplorerNodeKind.FILE) total += e.sizeBytes.coerceAtLeast(0L)
            else if (e.kind == ExplorerNodeKind.DIRECTORY && count < maxEntries) stack.addLast(e.path)
        }
        while (stack.isNotEmpty() && count < maxEntries) {
            val cur = stack.removeLast()
            val kids = runCatching { gateway.listDirectory(cur, includeHidden = true) }.getOrDefault(emptyList())
            for (k in kids) {
                count++
                if (k.kind == ExplorerNodeKind.FILE) total += k.sizeBytes.coerceAtLeast(0L)
                else if (k.kind == ExplorerNodeKind.DIRECTORY && count < maxEntries) stack.addLast(k.path)
                if (count >= maxEntries) break
            }
        }
        return total
    }

    private suspend fun measureRootBytes(shell: RootShellBridge, dirPath: String): Long {
        val q = PosixShellEscape.quote(dirPath)
        val res = runCatching { shell.execute("du -sk -- $q 2>/dev/null") }.getOrNull() ?: return 0L
        val kb = res.stdoutLines.firstOrNull()?.trim()?.substringBefore('\t')?.substringBefore(' ')?.toLongOrNull() ?: 0L
        return (kb * 1024L).coerceAtLeast(0L)
    }

    companion object {
        fun isAllowedCacheOnlyPath(rawPath: String, packageName: String): Boolean {
            val norm = MaidSafetyGuard.normalize(rawPath)
            val marker = "/$packageName/"
            if (!norm.contains(marker)) return false
            val tail = norm.substringAfter(marker).trimEnd('/')
            return tail == "cache" ||
                tail == "code_cache" ||
                tail == "files/.Trash" ||
                tail == "files/thumbnails" ||
                tail == "app_webview/Cache"
        }

        @Suppress("DEPRECATION")
        fun hasUsageAccessPermission(context: Context): Boolean = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

        fun usageAccessSettingsIntent(packageName: String): Intent =
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun appStorageSettingsIntent(packageName: String): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
