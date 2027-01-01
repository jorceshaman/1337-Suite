package com.danielsapps.suite1337.core.system.maid

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.UserManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootShellBridge
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuGateway
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface InstalledPackageProvider {
    fun getAllInstalledPackageNames(): Set<String>
    fun getInstalledLabel(packageName: String): String? = null
}

class AndroidInstalledPackageProvider(context: Context) : InstalledPackageProvider {
    private val appContext = context.applicationContext

    override fun getAllInstalledPackageNames(): Set<String> {
        val result = HashSet<String>()
        val pm = appContext.packageManager
        runCatching {
            val pkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
            pkgs.forEach { result.add(it.packageName.lowercase(Locale.US)) }
        }
        val um = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
        val la = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        if (um != null && la != null) {
            runCatching {
                for (profile in um.userProfiles) {
                    runCatching {
                        la.getActivityList(null, profile).forEach { info ->
                            info.applicationInfo?.packageName?.let {
                                result.add(it.lowercase(Locale.US))
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    override fun getInstalledLabel(packageName: String): String? = runCatching {
        val pm = appContext.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        }
        pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
    }.getOrNull()
}

/**
 * SD Maid SE-parity **CorpseFinder**: scans accessible storage tiers (shared storage, SD/OTG,
 * Shizuku `/Android/data|obb|media`, and strictly opt-in Root `/data/data|user_de|app|dalvik-cache`)
 * and attributes orphaned directories/files whose owning package is absent across all user profiles.
 */
class CorpseFinderScanner(
    private val packageProvider: InstalledPackageProvider,
    private val shizukuProvider: () -> ShizukuPrivilegeManager? = { null },
    private val isShizukuInitialized: () -> Boolean = { false },
    private val rootProvider: () -> RootPrivilegeManager? = { null },
    private val isRootInitialized: () -> Boolean = { false }
) {
    suspend fun scan(
        protectedContext: MaidProtectedContext,
        storageRoots: List<Pair<File, Boolean>> = defaultStorageRoots(),
        includeShizuku: Boolean = true,
        includeRoot: Boolean = false,
        shizukuGatewayOverride: ShizukuGateway? = null,
        rootShellOverride: RootShellBridge? = null,
        onProgress: (status: String) -> Unit = {}
    ): List<CorpseFinding> = withContext(Dispatchers.IO) {
        val installed = packageProvider.getAllInstalledPackageNames()
            .mapTo(HashSet()) { it.lowercase(Locale.US) }
        val findings = LinkedHashMap<String, CorpseFinding>()

        // Tier 1: Shared storage & removable SD/OTG volumes
        for ((root, isRemovable) in storageRoots) {
            currentCoroutineContext().ensureActive()
            if (!root.isDirectory || !root.canRead()) continue
            onProgress(root.absolutePath)
            scanLocalSharedRoot(root, isRemovable, installed, protectedContext, findings)
        }

        // Tier 2: Shizuku (/Android/data, /Android/obb, /Android/media)
        val shizukuGateway = shizukuGatewayOverride ?: if (includeShizuku && isShizukuInitialized()) {
            shizukuProvider()?.takeIf { it.isActivelyAuthorized }
        } else null
        if (shizukuGateway != null) {
            val primaryPath = MaidSafetyGuard.normalize(
                storageRoots.firstOrNull { !it.second }?.first?.absolutePath
                    ?: "/storage/emulated/0"
            ).trimEnd('/')
            val shizukuDirs = listOf(
                "$primaryPath/Android/data" to CorpseLocationBadge.APP_DATA,
                "$primaryPath/Android/obb" to CorpseLocationBadge.OBB_RESOURCES,
                "$primaryPath/Android/media" to CorpseLocationBadge.PUBLIC_MEDIA
            )
            for ((dirPath, badge) in shizukuDirs) {
                currentCoroutineContext().ensureActive()
                onProgress(dirPath)
                scanShizukuPackageContainer(
                    gateway = shizukuGateway,
                    containerPath = dirPath,
                    badge = badge,
                    installed = installed,
                    protectedContext = protectedContext,
                    findings = findings
                )
            }
        }

        // Tier 3: Root (/data/data, /data/user_de/0, /data/app, /data/dalvik-cache)
        val rootShell = rootShellOverride ?: if (includeRoot && isRootInitialized()) {
            rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }?.daemon
        } else null
        if (rootShell != null) {
            scanRootContainers(rootShell, installed, protectedContext, findings, onProgress)
        }

        findings.values.sortedByDescending { it.sizeBytes }
    }

    suspend fun cleanSelected(
        selectedFindings: List<CorpseFinding>,
        protectedContext: MaidProtectedContext,
        thumbDbStore: MirroredThumbDbStore? = null,
        shizukuGatewayOverride: ShizukuGateway? = null,
        rootShellOverride: RootShellBridge? = null
    ): MaidCleanSummary = withContext(Dispatchers.IO) {
        var deletedCount = 0
        var failedCount = 0
        var skippedProtected = 0
        var reclaimedBytes = 0L
        val deletedFiles = ArrayList<String>()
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
            if (MaidSafetyGuard.isProtectedPath(finding.path, protectedContext, finding.attributedPackage)) {
                skippedProtected++
                continue
            }
            val ok = when (finding.privilegeTier) {
                MaidPrivilegeTier.UNPRIVILEGED -> {
                    val f = File(finding.path)
                    if (!f.exists()) true
                    else if (f.isDirectory) f.deleteRecursively()
                    else f.delete()
                }
                MaidPrivilegeTier.SHIZUKU -> {
                    if (shizuku == null) false
                    else runCatching { shizuku.delete(finding.path, recursive = true) }.getOrDefault(false)
                }
                MaidPrivilegeTier.ROOT -> {
                    if (rootShell == null) false
                    else {
                        val q = PosixShellEscape.quote(finding.path)
                        runCatching { rootShell.execute("rm -rf -- $q").isSuccess }.getOrDefault(false)
                    }
                }
            }
            if (ok) {
                deletedCount++
                reclaimedBytes += finding.sizeBytes.coerceAtLeast(0L)
                if (finding.isDirectory) deletedDirs.add(finding.path) else deletedFiles.add(finding.path)
            } else {
                failedCount++
                failures.add(finding.path)
            }
        }
        val (prunedThumbs, prunedHashes) = MaidSafetyGuard.pruneMirroredStoresForDeletedPaths(
            thumbDbStore = thumbDbStore,
            deletedFilePaths = deletedFiles,
            deletedDirPaths = deletedDirs
        )
        MaidCleanSummary(
            deletedCount = deletedCount,
            failedCount = failedCount,
            skippedProtectedCount = skippedProtected,
            reclaimedBytes = reclaimedBytes,
            prunedThumbEntries = prunedThumbs,
            prunedHashEntries = prunedHashes,
            deletedPaths = deletedFiles + deletedDirs,
            failures = failures
        )
    }

    private fun scanLocalSharedRoot(
        root: File,
        isRemovable: Boolean,
        installed: Set<String>,
        protectedContext: MaidProtectedContext,
        findings: MutableMap<String, CorpseFinding>
    ) {
        val defaultBadge = if (isRemovable) CorpseLocationBadge.SD_CARD else CorpseLocationBadge.PUBLIC_MEDIA
        val topChildren = runCatching { root.listFiles() }.getOrNull().orEmpty()
        for (child in topChildren) {
            if (!child.isDirectory) continue
            val normPath = MaidSafetyGuard.normalize(child.absolutePath)
            if (MaidSafetyGuard.isProtectedPath(normPath, protectedContext)) continue

            val knownOwners = KNOWN_PUBLIC_FOLDER_OWNERS[child.name.lowercase(Locale.US)]
            if (knownOwners != null) {
                if (knownOwners.none { it in installed }) {
                    val primaryOwner = knownOwners.first()
                    if (!MaidSafetyGuard.isProtectedPath(normPath, protectedContext, primaryOwner)) {
                        val (count, bytes) = measureLocalDir(child)
                        findings[normPath] = CorpseFinding(
                            id = "corpse:$normPath",
                            path = normPath,
                            displayName = child.name,
                            attributedPackage = primaryOwner,
                            formerLabel = prettyLabelForPackage(primaryOwner, child.name),
                            locationBadge = defaultBadge,
                            privilegeTier = MaidPrivilegeTier.UNPRIVILEGED,
                            itemCount = count,
                            sizeBytes = bytes
                        )
                    }
                }
                continue
            }

            val inferredPkg = extractPackageFromDirName(child.name, requireThreeSegments = true)
            if (inferredPkg != null && inferredPkg !in installed && !isSystemExcludedPackage(inferredPkg)) {
                if (!MaidSafetyGuard.isProtectedPath(normPath, protectedContext, inferredPkg)) {
                    val (count, bytes) = measureLocalDir(child)
                    findings[normPath] = CorpseFinding(
                        id = "corpse:$normPath",
                        path = normPath,
                        displayName = child.name,
                        attributedPackage = inferredPkg,
                        formerLabel = prettyLabelForPackage(inferredPkg, child.name),
                        locationBadge = defaultBadge,
                        privilegeTier = MaidPrivilegeTier.UNPRIVILEGED,
                        itemCount = count,
                        sizeBytes = bytes
                    )
                }
            }
        }

        val androidSubDirs = listOf(
            File(root, "Android/media") to defaultBadge,
            File(root, "Android/obb") to CorpseLocationBadge.OBB_RESOURCES,
            File(root, "Android/data") to CorpseLocationBadge.APP_DATA
        )
        for ((container, badge) in androidSubDirs) {
            if (!container.isDirectory || !container.canRead()) continue
            val entries = runCatching { container.listFiles() }.getOrNull().orEmpty()
            for (entry in entries) {
                if (!entry.isDirectory) continue
                val pkg = extractPackageFromDirName(entry.name, requireThreeSegments = false) ?: continue
                if (pkg in installed || isSystemExcludedPackage(pkg)) continue
                val normPath = MaidSafetyGuard.normalize(entry.absolutePath)
                if (MaidSafetyGuard.isProtectedPath(normPath, protectedContext, pkg)) continue
                val (count, bytes) = measureLocalDir(entry)
                findings[normPath] = CorpseFinding(
                    id = "corpse:$normPath",
                    path = normPath,
                    displayName = entry.name,
                    attributedPackage = pkg,
                    formerLabel = prettyLabelForPackage(pkg, entry.name),
                    locationBadge = badge,
                    privilegeTier = MaidPrivilegeTier.UNPRIVILEGED,
                    itemCount = count,
                    sizeBytes = bytes
                )
            }
        }
    }

    private suspend fun scanShizukuPackageContainer(
        gateway: ShizukuGateway,
        containerPath: String,
        badge: CorpseLocationBadge,
        installed: Set<String>,
        protectedContext: MaidProtectedContext,
        findings: MutableMap<String, CorpseFinding>
    ) {
        val entries = runCatching { gateway.listDirectory(containerPath, includeHidden = true) }
            .getOrDefault(emptyList())
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            if (entry.kind != ExplorerNodeKind.DIRECTORY) continue
            val normPath = MaidSafetyGuard.normalize(entry.path)
            if (findings.containsKey(normPath)) continue
            val pkg = extractPackageFromDirName(entry.name, requireThreeSegments = false) ?: continue
            if (pkg in installed || isSystemExcludedPackage(pkg)) continue
            if (MaidSafetyGuard.isProtectedPath(normPath, protectedContext, pkg)) continue
            val (count, bytes) = measureShizukuDir(gateway, normPath)
            findings[normPath] = CorpseFinding(
                id = "corpse:$normPath",
                path = normPath,
                displayName = entry.name,
                attributedPackage = pkg,
                formerLabel = prettyLabelForPackage(pkg, entry.name),
                locationBadge = badge,
                privilegeTier = MaidPrivilegeTier.SHIZUKU,
                itemCount = count,
                sizeBytes = bytes
            )
        }
    }

    private suspend fun scanRootContainers(
        shell: RootShellBridge,
        installed: Set<String>,
        protectedContext: MaidProtectedContext,
        findings: MutableMap<String, CorpseFinding>,
        onProgress: (String) -> Unit
    ) {
        val dataRoots = listOf(
            "/data/data" to CorpseLocationBadge.APP_DATA,
            "/data/user_de/0" to CorpseLocationBadge.APP_DATA
        )
        for ((container, badge) in dataRoots) {
            currentCoroutineContext().ensureActive()
            onProgress(container)
            val q = PosixShellEscape.quote(container)
            val res = runCatching { shell.execute("ls -1A -- $q 2>/dev/null") }.getOrNull() ?: continue
            if (!res.isSuccess) continue
            for (rawName in res.stdoutLines) {
                val name = rawName.trim()
                if (name.isEmpty()) continue
                val pkg = extractPackageFromDirName(name, requireThreeSegments = false) ?: continue
                if (pkg in installed || isSystemExcludedPackage(pkg)) continue
                val fullPath = "$container/$name"
                if (MaidSafetyGuard.isProtectedPath(fullPath, protectedContext, pkg)) continue
                val (count, bytes) = measureRootPath(shell, fullPath)
                findings[fullPath] = CorpseFinding(
                    id = "corpse:$fullPath",
                    path = fullPath,
                    displayName = name,
                    attributedPackage = pkg,
                    formerLabel = prettyLabelForPackage(pkg, name),
                    locationBadge = badge,
                    privilegeTier = MaidPrivilegeTier.ROOT,
                    itemCount = count,
                    sizeBytes = bytes
                )
            }
        }

        // /data/app (supports both Android 11+ randomized outer dirs and flat dirs)
        onProgress("/data/app")
        val dataAppRes = runCatching {
            shell.execute("find /data/app -maxdepth 2 -mindepth 1 -type d 2>/dev/null")
        }.getOrNull()
        if (dataAppRes != null && dataAppRes.isSuccess) {
            for (line in dataAppRes.stdoutLines) {
                val path = line.trim().trimEnd('/')
                if (path.isEmpty() || !path.startsWith("/data/app/")) continue
                val seg = path.substringAfterLast('/')
                val pkg = extractPackageFromDataAppSegment(seg) ?: continue
                if (pkg in installed || isSystemExcludedPackage(pkg)) continue
                if (MaidSafetyGuard.isProtectedPath(path, protectedContext, pkg)) continue
                val (count, bytes) = measureRootPath(shell, path)
                findings[path] = CorpseFinding(
                    id = "corpse:$path",
                    path = path,
                    displayName = seg,
                    attributedPackage = pkg,
                    formerLabel = prettyLabelForPackage(pkg, seg),
                    locationBadge = CorpseLocationBadge.APP_DATA,
                    privilegeTier = MaidPrivilegeTier.ROOT,
                    itemCount = count,
                    sizeBytes = bytes
                )
            }
        }

        // /data/dalvik-cache
        for (abiDir in listOf("/data/dalvik-cache/arm64", "/data/dalvik-cache/arm", "/data/dalvik-cache/x86_64")) {
            currentCoroutineContext().ensureActive()
            onProgress(abiDir)
            val q = PosixShellEscape.quote(abiDir)
            val res = runCatching { shell.execute("ls -1A -- $q 2>/dev/null") }.getOrNull() ?: continue
            if (!res.isSuccess) continue
            for (rawName in res.stdoutLines) {
                val name = rawName.trim()
                val pkg = extractPackageFromDalvikCacheName(name) ?: continue
                if (pkg in installed || isSystemExcludedPackage(pkg)) continue
                val fullPath = "$abiDir/$name"
                if (MaidSafetyGuard.isProtectedPath(fullPath, protectedContext, pkg)) continue
                val (_, bytes) = measureRootPath(shell, fullPath)
                findings[fullPath] = CorpseFinding(
                    id = "corpse:$fullPath",
                    path = fullPath,
                    displayName = name,
                    attributedPackage = pkg,
                    formerLabel = prettyLabelForPackage(pkg, name),
                    locationBadge = CorpseLocationBadge.DALVIK_CACHE,
                    privilegeTier = MaidPrivilegeTier.ROOT,
                    itemCount = 1,
                    sizeBytes = bytes,
                    isDirectory = false
                )
            }
        }
    }

    private fun measureLocalDir(dir: File, maxEntries: Int = 2_500): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty() && count < maxEntries) {
            val cur = stack.removeLast()
            val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
            for (c in children) {
                count++
                if (c.isFile) bytes += c.length().coerceAtLeast(0L)
                else if (c.isDirectory && count < maxEntries) stack.addLast(c)
                if (count >= maxEntries) break
            }
        }
        return count to bytes
    }

    private suspend fun measureShizukuDir(
        gateway: ShizukuGateway,
        dirPath: String,
        maxEntries: Int = 600
    ): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        val stack = ArrayDeque<String>()
        stack.addLast(dirPath)
        while (stack.isNotEmpty() && count < maxEntries) {
            val cur = stack.removeLast()
            val children = runCatching { gateway.listDirectory(cur, includeHidden = true) }
                .getOrDefault(emptyList())
            for (c in children) {
                count++
                if (c.kind == ExplorerNodeKind.FILE) bytes += c.sizeBytes.coerceAtLeast(0L)
                else if (c.kind == ExplorerNodeKind.DIRECTORY && count < maxEntries) stack.addLast(c.path)
                if (count >= maxEntries) break
            }
        }
        return count to bytes
    }

    private suspend fun measureRootPath(shell: RootShellBridge, path: String): Pair<Int, Long> {
        val q = PosixShellEscape.quote(path)
        val duRes = runCatching { shell.execute("du -sk -- $q 2>/dev/null") }.getOrNull()
        val kb = duRes?.stdoutLines?.firstOrNull()?.trim()?.substringBefore('\t')?.substringBefore(' ')?.toLongOrNull() ?: 0L
        val cntRes = runCatching { shell.execute("find $q -mindepth 1 2>/dev/null | wc -l") }.getOrNull()
        val count = cntRes?.stdoutLines?.firstOrNull()?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return count to (kb * 1024L).coerceAtLeast(0L)
    }

    companion object {
        private val PACKAGE_SEGMENT_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
        private val DATA_APP_PKG_REGEX = Regex("^([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)(?:-[A-Za-z0-9_+=]+)?$")

        private val SYSTEM_EXCLUDED_EXACT = setOf(
            "android",
            "com.android.providers.media",
            "com.android.providers.downloads",
            "com.android.externalstorage",
            "com.google.android.gms",
            "com.google.android.gsf"
        )

        private val SYSTEM_EXCLUDED_PREFIXES = listOf(
            "com.android.",
            "com.google.android.overlay.",
            "com.sec.",
            "com.samsung.android.",
            "com.qualcomm.",
            "vendor.",
            "org.lineageos."
        )

        /** Known shared-storage folder names mapped to all legitimate owning package candidates. */
        val KNOWN_PUBLIC_FOLDER_OWNERS: Map<String, Set<String>> = mapOf(
            "whatsapp" to setOf("com.whatsapp"),
            "whatsapp business" to setOf("com.whatsapp.w4b"),
            "telegram" to setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"),
            "viber" to setOf("com.viber.voip"),
            "signal" to setOf("org.thoughtcrime.securesms"),
            "snapchat" to setOf("com.snapchat.android"),
            "tiktok" to setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "instagram" to setOf("com.instagram.android"),
            "spotify" to setOf("com.spotify.music"),
            "audible" to setOf("com.audible.application"),
            "kindle" to setOf("com.amazon.kindle"),
            "discord" to setOf("com.discord"),
            "reddit" to setOf("com.reddit.frontpage"),
            "bilibili" to setOf("tv.danmaku.bili", "com.bilibili.app.in"),
            "tachiyomi" to setOf("eu.kanade.tachiyomi", "app.mihon"),
            "mihon" to setOf("app.mihon"),
            "retroarch" to setOf("com.retroarch", "com.retroarch.aarch64"),
            "ppsspp" to setOf("org.ppsspp.ppsspp", "org.ppsspp.ppssppgold"),
            "dolphin-emu" to setOf("org.dolphinemu.dolphinemu"),
            "osmand" to setOf("net.osmand", "net.osmand.plus"),
            "syncthing" to setOf("com.nutomic.syncthingandroid", "com.github.catfriend1.syncthingandroid")
        )

        fun defaultStorageRoots(): List<Pair<File, Boolean>> {
            val primary = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            return if (primary != null && primary.isDirectory) listOf(primary to false) else emptyList()
        }

        fun extractPackageFromDirName(name: String, requireThreeSegments: Boolean): String? {
            val clean = name.trim().lowercase(Locale.US)
            if (clean.isEmpty() || clean.startsWith(".")) return null
            if (!PACKAGE_SEGMENT_REGEX.matches(clean)) return null
            val parts = clean.split('.')
            val minSegs = if (requireThreeSegments) 3 else 2
            if (parts.size < minSegs) return null
            if (parts.first() !in setOf("com", "org", "net", "io", "dev", "app", "me", "tv", "eu", "de", "uk", "jp", "ru", "co", "xyz", "ai")) {
                if (requireThreeSegments) return null
            }
            return clean
        }

        fun extractPackageFromDataAppSegment(segment: String): String? {
            val match = DATA_APP_PKG_REGEX.find(segment.trim()) ?: return null
            val pkg = match.groupValues[1].lowercase(Locale.US)
            return pkg.takeIf { '.' in it }
        }

        fun extractPackageFromDalvikCacheName(fileName: String): String? {
            val lower = fileName.trim().lowercase(Locale.US)
            if (!lower.endsWith(".dex") && !lower.endsWith(".vdex") && !lower.endsWith(".art")) return null
            if (!lower.startsWith("data@app@")) return null
            for (token in lower.split('@')) {
                val base = token.substringBefore('-').substringBefore('=')
                if (PACKAGE_SEGMENT_REGEX.matches(base) && base.count { it == '.' } >= 2) {
                    return base
                }
            }
            return null
        }

        fun isSystemExcludedPackage(pkg: String): Boolean {
            val lower = pkg.lowercase(Locale.US)
            if (lower in SYSTEM_EXCLUDED_EXACT) return true
            return SYSTEM_EXCLUDED_PREFIXES.any { lower.startsWith(it) }
        }

        fun prettyLabelForPackage(pkg: String, fallbackDirName: String): String {
            val last = pkg.substringAfterLast('.').trim()
            return if (last.length >= 2) {
                last.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercaseChar() }
            } else {
                fallbackDirName
            }
        }
    }
}
