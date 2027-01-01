package com.danielsapps.suite1337.core.system.maid

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface ApkArchiveVersionInspector {
    fun inspect(apkFile: File): ApkArchiveVersionInfo?
}

class AndroidApkArchiveVersionInspector(context: Context) : ApkArchiveVersionInspector {
    private val pm = context.applicationContext.packageManager

    override fun inspect(apkFile: File): ApkArchiveVersionInfo? = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } ?: return null
        ApkArchiveVersionInfo(
            packageName = info.packageName,
            versionCode = info.longVersionCode,
            versionName = info.versionName.orEmpty().ifBlank { info.longVersionCode.toString() }
        )
    }.getOrNull()
}

/**
 * SD Maid SE-parity **SystemCleaner**: toggleable built-in rules (iterative bottom-up empty dir
 * pruning skipping `.nomedia` & Android skeleton dirs, temp files, logs/crashes, downloaded `.apk`
 * version comparison, desktop metadata junk, `LOST.DIR` fragments) plus user-defined custom rules.
 */
class SystemFilterCleanerEngine(
    private val apkInspector: ApkArchiveVersionInspector? = null
) {
    suspend fun scan(
        roots: List<File>,
        enabledBuiltInRules: Set<BuiltInCleanerRuleId>,
        customRules: List<CustomCleanerRule>,
        protectedContext: MaidProtectedContext,
        installedPackageVersions: Map<String, Long> = emptyMap(),
        apkInspectorOverride: ApkArchiveVersionInspector? = apkInspector,
        nowMs: Long = System.currentTimeMillis(),
        maxVisitedNodes: Int = 80_000,
        onProgress: (String) -> Unit = {}
    ): List<SystemCleanerFinding> = withContext(Dispatchers.IO) {
        val findings = LinkedHashMap<String, SystemCleanerFinding>()
        val activeCustom = customRules.filter { it.enabled }.map { rule ->
            CompiledCustomRule(
                rule = rule,
                regex = compilePattern(rule.namePattern, rule.useRegex),
                extensionsLower = rule.extensions.map { it.trim().trimStart('.').lowercase(Locale.US) }
                    .filter { it.isNotEmpty() }.toSet(),
                rootsNorm = rule.targetRoots.map(MaidSafetyGuard::normalize).filter { it.isNotEmpty() }
            )
        }

        val installedLower = installedPackageVersions.entries.associate { (k, v) ->
            k.lowercase(Locale.US) to v
        }
        val emptyDirCandidates = HashSet<String>()
        var visited = 0

        for (root in roots) {
            if (!root.isDirectory || !root.canRead()) continue
            val rootNorm = MaidSafetyGuard.normalize(root.absolutePath)
            onProgress(rootNorm)

            // Post-order DFS traversal for bottom-up empty directory detection + single-pass file checks
            val stack = ArrayDeque<WalkFrame>()
            stack.addLast(WalkFrame(root, visitedChildren = false))
            val nonEmptyDirs = HashSet<String>()

            while (stack.isNotEmpty() && visited < maxVisitedNodes) {
                currentCoroutineContext().ensureActive()
                val frame = stack.removeLast()
                val dir = frame.dir
                val dirNorm = MaidSafetyGuard.normalize(dir.absolutePath)

                if (!frame.visitedChildren) {
                    if (MaidSafetyGuard.isProtectedPath(dirNorm, protectedContext) ||
                        MaidSafetyGuard.isDirectoryCryptomatorVault(dir)
                    ) {
                        markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                        continue
                    }
                    visited++
                    stack.addLast(WalkFrame(dir, visitedChildren = true))
                    val children = runCatching { dir.listFiles() }.getOrNull()
                    if (children == null) {
                        markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                        continue
                    }
                    val insideLostDir = isInsideLostDir(dirNorm)
                    for (child in children) {
                        if (visited >= maxVisitedNodes) break
                        if (child.isDirectory) {
                            stack.addLast(WalkFrame(child, visitedChildren = false))
                        } else {
                            visited++
                            val fileNorm = MaidSafetyGuard.normalize(child.absolutePath)
                            if (MaidSafetyGuard.isProtectedPath(fileNorm, protectedContext)) {
                                markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                                continue
                            }
                            val matchedBuiltIn = classifyBuiltInFile(
                                file = child,
                                fileNorm = fileNorm,
                                insideLostDir = insideLostDir,
                                enabledBuiltInRules = enabledBuiltInRules,
                                installedLower = installedLower,
                                apkInspector = apkInspectorOverride
                            )
                            if (matchedBuiltIn != null) {
                                findings[matchedBuiltIn.id] = matchedBuiltIn
                            } else {
                                markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                            }
                            if (matchedBuiltIn == null && activeCustom.isNotEmpty()) {
                                for (compiled in activeCustom) {
                                    if (matchesCustomRule(child, fileNorm, compiled, nowMs)) {
                                        val id = "sys:custom:${compiled.rule.id}:$fileNorm"
                                        findings[id] = SystemCleanerFinding(
                                            id = id,
                                            path = fileNorm,
                                            displayName = child.name,
                                            ruleLabel = compiled.rule.name,
                                            customRuleId = compiled.rule.id,
                                            sizeBytes = child.length().coerceAtLeast(0L),
                                            lastModifiedMs = child.lastModified().coerceAtLeast(0L),
                                            isDirectory = false,
                                            isSelected = true
                                        )
                                        break
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (BuiltInCleanerRuleId.EMPTY_DIRECTORIES !in enabledBuiltInRules) continue
                    val dirProtected = MaidSafetyGuard.isAndroidSkeletonOrNomediaProtectedDir(dir, root) ||
                        MaidSafetyGuard.isProtectedPath(dirNorm, protectedContext)
                    if (dirProtected || dirNorm in nonEmptyDirs) {
                        markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                        continue
                    }
                    // Verify every child directory was flagged empty and no unflagged files exist
                    val children = runCatching { dir.listFiles() }.getOrNull()
                    if (children == null) {
                        markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                        continue
                    }
                    val hasRealSurvivor = children.any { child ->
                        val cNorm = MaidSafetyGuard.normalize(child.absolutePath)
                        if (child.isDirectory) cNorm !in emptyDirCandidates
                        else {
                            val fileHasFinding = findings.values.any { !it.isDirectory && it.path == cNorm }
                            !fileHasFinding
                        }
                    }
                    if (hasRealSurvivor) {
                        markAncestorsNonEmpty(dirNorm, rootNorm, nonEmptyDirs)
                    } else {
                        emptyDirCandidates += dirNorm
                        val id = "sys:empty:$dirNorm"
                        findings[id] = SystemCleanerFinding(
                            id = id,
                            path = dirNorm,
                            displayName = dir.name,
                            ruleLabel = BuiltInCleanerRuleId.EMPTY_DIRECTORIES.name,
                            builtInRuleId = BuiltInCleanerRuleId.EMPTY_DIRECTORIES,
                            sizeBytes = 0L,
                            lastModifiedMs = dir.lastModified().coerceAtLeast(0L),
                            isDirectory = true,
                            isSelected = true
                        )
                    }
                }
            }
        }

        // Also scan any custom-rule targetRoots not already covered by `roots`
        if (activeCustom.isNotEmpty()) {
            val coveredNorms = roots.map { MaidSafetyGuard.normalize(it.absolutePath) }
            for (compiled in activeCustom) {
                for (customRootStr in compiled.rootsNorm) {
                    if (coveredNorms.any { MaidSafetyGuard.isSameOrInside(it, customRootStr) }) continue
                    val customRoot = File(customRootStr)
                    if (!customRoot.isDirectory || !customRoot.canRead()) continue
                    onProgress(customRootStr)
                    scanCustomRootOnly(customRoot, compiled, protectedContext, nowMs, findings)
                }
            }
        }

        findings.values.sortedWith(
            compareByDescending<SystemCleanerFinding> { it.sizeBytes }
                .thenByDescending { it.path.length }
        )
    }

    suspend fun cleanSelected(
        selectedFindings: List<SystemCleanerFinding>,
        protectedContext: MaidProtectedContext,
        thumbDbStore: MirroredThumbDbStore? = null
    ): MaidCleanSummary = withContext(Dispatchers.IO) {
        var deletedCount = 0
        var failedCount = 0
        var skippedProtected = 0
        var reclaimedBytes = 0L
        val deletedFiles = ArrayList<String>()
        val deletedDirs = ArrayList<String>()
        val failures = ArrayList<String>()

        val files = selectedFindings.filterNot { it.isDirectory }
        val dirs = selectedFindings.filter { it.isDirectory }
            .sortedByDescending { it.path.length }

        for (finding in files) {
            currentCoroutineContext().ensureActive()
            if (MaidSafetyGuard.isProtectedPath(finding.path, protectedContext)) {
                skippedProtected++
                continue
            }
            val file = File(finding.path)
            val ok = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
            if (ok) {
                deletedCount++
                reclaimedBytes += finding.sizeBytes.coerceAtLeast(0L)
                deletedFiles.add(finding.path)
            } else {
                failedCount++
                failures.add(finding.path)
            }
        }

        for (finding in dirs) {
            currentCoroutineContext().ensureActive()
            if (MaidSafetyGuard.isProtectedPath(finding.path, protectedContext)) {
                skippedProtected++
                continue
            }
            val dir = File(finding.path)
            if (!dir.exists()) {
                deletedCount++
                continue
            }
            val children = runCatching { dir.list() }.getOrNull()
            if (children == null || children.isNotEmpty()) {
                // Bottom-up safety: skip non-empty directory (e.g. user unchecked a file inside)
                skippedProtected++
                continue
            }
            val ok = runCatching { dir.delete() }.getOrDefault(false)
            if (ok) {
                deletedCount++
                deletedDirs.add(finding.path)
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

    private fun classifyBuiltInFile(
        file: File,
        fileNorm: String,
        insideLostDir: Boolean,
        enabledBuiltInRules: Set<BuiltInCleanerRuleId>,
        installedLower: Map<String, Long>,
        apkInspector: ApkArchiveVersionInspector?
    ): SystemCleanerFinding? {
        val name = file.name
        val lower = name.lowercase(Locale.US)
        if (MaidSafetyGuard.isProtectedTempFileName(name)) return null
        val size = file.length().coerceAtLeast(0L)
        val mtime = file.lastModified().coerceAtLeast(0L)

        if (BuiltInCleanerRuleId.LOST_DIR_FRAGMENTS in enabledBuiltInRules && insideLostDir) {
            return SystemCleanerFinding(
                id = "sys:lost:$fileNorm",
                path = fileNorm,
                displayName = name,
                ruleLabel = BuiltInCleanerRuleId.LOST_DIR_FRAGMENTS.name,
                builtInRuleId = BuiltInCleanerRuleId.LOST_DIR_FRAGMENTS,
                sizeBytes = size,
                lastModifiedMs = mtime
            )
        }
        if (BuiltInCleanerRuleId.DESKTOP_METADATA_JUNK in enabledBuiltInRules && isDesktopMetadataJunk(lower)) {
            return SystemCleanerFinding(
                id = "sys:junk:$fileNorm",
                path = fileNorm,
                displayName = name,
                ruleLabel = BuiltInCleanerRuleId.DESKTOP_METADATA_JUNK.name,
                builtInRuleId = BuiltInCleanerRuleId.DESKTOP_METADATA_JUNK,
                sizeBytes = size,
                lastModifiedMs = mtime
            )
        }
        if (BuiltInCleanerRuleId.TEMPORARY_FILES in enabledBuiltInRules && isTempFileName(lower)) {
            return SystemCleanerFinding(
                id = "sys:tmp:$fileNorm",
                path = fileNorm,
                displayName = name,
                ruleLabel = BuiltInCleanerRuleId.TEMPORARY_FILES.name,
                builtInRuleId = BuiltInCleanerRuleId.TEMPORARY_FILES,
                sizeBytes = size,
                lastModifiedMs = mtime
            )
        }
        if (BuiltInCleanerRuleId.LOG_CRASH_FILES in enabledBuiltInRules && isLogOrCrashFile(lower)) {
            return SystemCleanerFinding(
                id = "sys:log:$fileNorm",
                path = fileNorm,
                displayName = name,
                ruleLabel = BuiltInCleanerRuleId.LOG_CRASH_FILES.name,
                builtInRuleId = BuiltInCleanerRuleId.LOG_CRASH_FILES,
                sizeBytes = size,
                lastModifiedMs = mtime
            )
        }
        if (BuiltInCleanerRuleId.DOWNLOADED_APKS in enabledBuiltInRules && lower.endsWith(".apk")) {
            val apkInfo = apkInspector?.inspect(file)
            val ageFlag = classifyApkAge(apkInfo, installedLower)
            return SystemCleanerFinding(
                id = "sys:apk:$fileNorm",
                path = fileNorm,
                displayName = name,
                ruleLabel = BuiltInCleanerRuleId.DOWNLOADED_APKS.name,
                builtInRuleId = BuiltInCleanerRuleId.DOWNLOADED_APKS,
                sizeBytes = size,
                lastModifiedMs = mtime,
                apkAgeFlag = ageFlag,
                apkPackageName = apkInfo?.packageName,
                apkVersionLabel = apkInfo?.versionName,
                isSelected = ageFlag.defaultSelected
            )
        }
        return null
    }

    private suspend fun scanCustomRootOnly(
        root: File,
        compiled: CompiledCustomRule,
        protectedContext: MaidProtectedContext,
        nowMs: Long,
        findings: MutableMap<String, SystemCleanerFinding>
    ) {
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 20_000) {
            currentCoroutineContext().ensureActive()
            val cur = stack.removeLast()
            val curNorm = MaidSafetyGuard.normalize(cur.absolutePath)
            if (MaidSafetyGuard.isProtectedPath(curNorm, protectedContext) ||
                MaidSafetyGuard.isDirectoryCryptomatorVault(cur)
            ) continue
            val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
            for (c in children) {
                visited++
                if (c.isDirectory) stack.addLast(c)
                else {
                    val fileNorm = MaidSafetyGuard.normalize(c.absolutePath)
                    if (MaidSafetyGuard.isProtectedPath(fileNorm, protectedContext)) continue
                    if (matchesCustomRule(c, fileNorm, compiled, nowMs)) {
                        val id = "sys:custom:${compiled.rule.id}:$fileNorm"
                        findings[id] = SystemCleanerFinding(
                            id = id,
                            path = fileNorm,
                            displayName = c.name,
                            ruleLabel = compiled.rule.name,
                            customRuleId = compiled.rule.id,
                            sizeBytes = c.length().coerceAtLeast(0L),
                            lastModifiedMs = c.lastModified().coerceAtLeast(0L),
                            isDirectory = false,
                            isSelected = true
                        )
                    }
                }
            }
        }
    }

    private fun markAncestorsNonEmpty(dirNorm: String, rootNorm: String, nonEmptyDirs: MutableSet<String>) {
        var cur = dirNorm
        while (cur.isNotEmpty()) {
            if (!nonEmptyDirs.add(cur)) break
            if (cur.equals(rootNorm, ignoreCase = true)) break
            val slash = cur.lastIndexOf('/')
            if (slash <= 0) break
            cur = cur.substring(0, slash)
        }
    }

    private data class WalkFrame(val dir: File, val visitedChildren: Boolean)

    private data class CompiledCustomRule(
        val rule: CustomCleanerRule,
        val regex: Regex?,
        val extensionsLower: Set<String>,
        val rootsNorm: List<String>
    )

    companion object {
        const val MS_PER_DAY = 86_400_000L

        fun isInsideLostDir(normalizedPath: String): Boolean =
            normalizedPath.split('/').any { it.equals("LOST.DIR", ignoreCase = true) }

        fun isDesktopMetadataJunk(lowerName: String): Boolean =
            lowerName == ".ds_store" ||
                lowerName.startsWith("._") ||
                lowerName == "desktop.ini" ||
                lowerName == "thumbs.db"

        fun isTempFileName(lowerName: String): Boolean =
            lowerName.endsWith(".tmp") ||
                lowerName.endsWith(".temp") ||
                lowerName.endsWith(".bak~") ||
                lowerName.endsWith("~") ||
                lowerName.endsWith(".swp") ||
                lowerName.endsWith(".swo") ||
                (lowerName.endsWith(".part") && !lowerName.endsWith(".1337part"))

        fun isLogOrCrashFile(lowerName: String): Boolean =
            lowerName.endsWith(".log") ||
                Regex("\\.log\\.\\d+$").containsMatchIn(lowerName) ||
                lowerName.startsWith("tombstone_") ||
                lowerName.endsWith(".tombstone") ||
                lowerName.startsWith("anr_") ||
                lowerName == "traces.txt" ||
                lowerName.endsWith(".crash") ||
                lowerName.endsWith(".dmp")

        fun classifyApkAge(
            apkInfo: ApkArchiveVersionInfo?,
            installedVersionsLower: Map<String, Long>
        ): ApkInstallerAgeFlag {
            if (apkInfo == null) return ApkInstallerAgeFlag.INVALID_APK
            val installedCode = installedVersionsLower[apkInfo.packageName.lowercase(Locale.US)]
                ?: return ApkInstallerAgeFlag.NOT_INSTALLED
            return when {
                apkInfo.versionCode == installedCode -> ApkInstallerAgeFlag.ALREADY_INSTALLED_SAME
                apkInfo.versionCode < installedCode -> ApkInstallerAgeFlag.OLDER_THAN_INSTALLED
                else -> ApkInstallerAgeFlag.NEWER_THAN_INSTALLED
            }
        }

        fun compilePattern(pattern: String, useRegex: Boolean): Regex? {
            val trimmed = pattern.trim()
            if (trimmed.isEmpty()) return null
            return runCatching {
                if (useRegex) {
                    Regex(trimmed, RegexOption.IGNORE_CASE)
                } else {
                    val escaped = buildString {
                        append('^')
                        for (ch in trimmed) {
                            when (ch) {
                                '*' -> append(".*")
                                '?' -> append('.')
                                '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                                    append('\\'); append(ch)
                                }
                                else -> append(ch)
                            }
                        }
                        append('$')
                    }
                    Regex(escaped, RegexOption.IGNORE_CASE)
                }
            }.getOrNull()
        }

        private fun matchesCustomRule(
            file: File,
            fileNorm: String,
            compiled: CompiledCustomRule,
            nowMs: Long
        ): Boolean {
            val rule = compiled.rule
            if (compiled.rootsNorm.isNotEmpty() &&
                compiled.rootsNorm.none { MaidSafetyGuard.isSameOrInside(it, fileNorm) }
            ) return false
            if (compiled.extensionsLower.isNotEmpty()) {
                val ext = file.name.substringAfterLast('.', "").lowercase(Locale.US)
                if (ext !in compiled.extensionsLower) return false
            }
            if (compiled.regex != null && !compiled.regex.containsMatchIn(file.name)) {
                return false
            }
            val size = file.length().coerceAtLeast(0L)
            if (size < rule.minSizeBytes) return false
            val maxBytes = rule.maxSizeBytes
            if (maxBytes != null && size > maxBytes) return false
            if (rule.minAgeDays > 0) {
                val ageMs = (nowMs - file.lastModified()).coerceAtLeast(0L)
                if (ageMs < rule.minAgeDays.toLong() * MS_PER_DAY) return false
            }
            return true
        }
    }
}
