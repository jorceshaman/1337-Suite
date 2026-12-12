package com.danielsapps.suite1337.core.explorer.apk

import com.danielsapps.suite1337.core.explorer.archive.Elf16KbAlignmentVerifier
import com.danielsapps.suite1337.core.storage.BoundedStreams
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile
import org.json.JSONObject

enum class ApkContainerKind(val extension: String, val isSplitBundle: Boolean) {
    SINGLE_APK("apk", false),
    APKS_BUNDLE("apks", true),
    XAPK_BUNDLE("xapk", true),
    APKM_BUNDLE("apkm", true)
}

enum class ApkInstallClassification {
    NEW_INSTALL,
    UPGRADE,
    SAME_VERSION,
    DOWNGRADE_WARNING,
    SIGNATURE_MISMATCH_WARNING
}

enum class NativePageAlignmentStatus {
    PURE_KOTLIN_JAVA,
    ALIGNED_16KB,
    LEGACY_4KB
}

enum class SilentInstallBackend {
    ROOT,
    SHIZUKU
}

data class SplitApkSelectionPlan(
    val containerKind: ApkContainerKind,
    val baseEntryName: String?,
    val selectedApkEntries: List<String>,
    val skippedApkEntries: List<String>,
    val obbEntryNames: List<String>,
    val selectedAbi: String?,
    val bundleAbis: List<String>,
    val hasIncompatibleAbiOnly: Boolean
)

data class ApkNativeLibAudit(
    val detectedAbis: List<String>,
    val isAbiCompatible: Boolean,
    val pageAlignmentStatus: NativePageAlignmentStatus,
    val checkedSoCount: Int
)

/**
 * Pure-Kotlin / pure-JVM APK classification, ZIP header checks, split-bundle ABI planning,
 * `16 KB` native ELF page-alignment auditing, staging cache reuse/24h pruning, and
 * unknown-sources install-gate state machine.
 */
object ApkPackageComparison {
    fun normalizeSha256(raw: String): String =
        raw.trim().replace(":", "").replace(" ", "").uppercase(Locale.US)

    fun classifyApkInstallComparison(
        archiveVersionCode: Long,
        archiveCertSha256s: Set<String>,
        installedVersionCode: Long?,
        installedCertSha256s: Set<String>
    ): ApkInstallClassification {
        if (installedVersionCode == null) return ApkInstallClassification.NEW_INSTALL
        val archiveNorm = archiveCertSha256s.map(::normalizeSha256).filter { it.isNotEmpty() }.toSet()
        val installedNorm = installedCertSha256s.map(::normalizeSha256).filter { it.isNotEmpty() }.toSet()
        if (archiveNorm.isNotEmpty() && installedNorm.isNotEmpty() && archiveNorm.intersect(installedNorm).isEmpty()) {
            return ApkInstallClassification.SIGNATURE_MISMATCH_WARNING
        }
        return when {
            archiveVersionCode > installedVersionCode -> ApkInstallClassification.UPGRADE
            archiveVersionCode == installedVersionCode -> ApkInstallClassification.SAME_VERSION
            else -> ApkInstallClassification.DOWNGRADE_WARNING
        }
    }
}

object ApkSplitBundlePlanner {
    private const val MAX_HEADER_SO_PREFIX_BYTES = 65_536

    private val CANONICAL_ABI_TOKENS: List<Pair<String, Regex>> = listOf(
        "arm64-v8a" to Regex("(^|[._/-])arm64[-_]v8a([._/-]|$)", RegexOption.IGNORE_CASE),
        "armeabi-v7a" to Regex("(^|[._/-])armeabi[-_]v7a([._/-]|$)", RegexOption.IGNORE_CASE),
        "x86_64" to Regex("(^|[._/-])x86[-_]64([._/-]|$)", RegexOption.IGNORE_CASE),
        "x86" to Regex("(^|[._/-])x86([._/-]|$)(?!64)", RegexOption.IGNORE_CASE),
        "riscv64" to Regex("(^|[._/-])riscv64([._/-]|$)", RegexOption.IGNORE_CASE)
    )

    fun hasValidZipLocalHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    fun detectContainerKind(fileName: String): ApkContainerKind =
        when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "apks" -> ApkContainerKind.APKS_BUNDLE
            "xapk" -> ApkContainerKind.XAPK_BUNDLE
            "apkm" -> ApkContainerKind.APKM_BUNDLE
            else -> ApkContainerKind.SINGLE_APK
        }

    fun isSafeZipEntryPath(entryName: String): Boolean {
        val norm = entryName.replace('\\', '/')
        if (norm.isBlank() || norm.startsWith("/") || norm.contains('\u0000')) return false
        return norm.split('/').none { it == ".." }
    }

    fun detectAbiToken(entryName: String): String? {
        val clean = entryName.substringAfterLast('/').removeSuffix(".apk")
        for ((canonical, regex) in CANONICAL_ABI_TOKENS) {
            if (regex.containsMatchIn(clean)) return canonical
        }
        return null
    }

    fun planSplitApkSelection(
        entryNames: List<String>,
        deviceSupportedAbis: List<String>,
        xapkManifestJson: String? = null,
        fileNameHint: String = "bundle.apks"
    ): SplitApkSelectionPlan {
        val containerKind = detectContainerKind(fileNameHint)
        val safeEntries = entryNames
            .map { it.replace('\\', '/') }
            .filter { it.isNotBlank() && !it.endsWith("/") && isSafeZipEntryPath(it) }

        val manifestDeclaredSplits = parseXapkManifestSplitIds(xapkManifestJson)
        val allApkEntries = safeEntries.filter { it.lowercase(Locale.US).endsWith(".apk") }
        val obbEntries = safeEntries.filter {
            val lower = it.lowercase(Locale.US)
            lower.startsWith("android/obb/") && lower.endsWith(".obb")
        }

        if (allApkEntries.isEmpty()) {
            return SplitApkSelectionPlan(
                containerKind = containerKind,
                baseEntryName = null,
                selectedApkEntries = emptyList(),
                skippedApkEntries = emptyList(),
                obbEntryNames = obbEntries,
                selectedAbi = null,
                bundleAbis = emptyList(),
                hasIncompatibleAbiOnly = false
            )
        }

        val orderedCandidates = if (manifestDeclaredSplits.isNotEmpty()) {
            val byFile = allApkEntries.associateBy { it.substringAfterLast('/') }
            val fromManifest = manifestDeclaredSplits.mapNotNull { fileName ->
                byFile[fileName] ?: allApkEntries.firstOrNull { it.equals(fileName, ignoreCase = true) }
            }
            val remainder = allApkEntries.filterNot { it in fromManifest }
            fromManifest + remainder
        } else {
            allApkEntries
        }

        val baseEntry = orderedCandidates.firstOrNull { entry ->
            val leaf = entry.substringAfterLast('/').lowercase(Locale.US)
            leaf == "base.apk" ||
                leaf == "base-master.apk" ||
                leaf == "universal.apk" ||
                leaf.endsWith("-master.apk") ||
                leaf == "master.apk"
        } ?: orderedCandidates.firstOrNull { entry ->
            val leaf = entry.substringAfterLast('/').lowercase(Locale.US)
            !leaf.startsWith("split_config.") &&
                !leaf.startsWith("config.") &&
                detectAbiToken(entry) == null
        } ?: orderedCandidates.first()

        val abiByEntry = orderedCandidates.associateWith { entry ->
            if (entry == baseEntry) null else detectAbiToken(entry)
        }
        val bundleAbis = abiByEntry.values.filterNotNull().distinct()
        val chosenAbi = deviceSupportedAbis.firstOrNull { supported ->
            bundleAbis.any { it.equals(supported, ignoreCase = true) }
        }
        val hasIncompatibleAbiOnly = bundleAbis.isNotEmpty() && chosenAbi == null

        val selected = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (entry in orderedCandidates) {
            val entryAbi = abiByEntry[entry]
            if (entry == baseEntry || entryAbi == null) {
                selected += entry
            } else if (chosenAbi != null && entryAbi.equals(chosenAbi, ignoreCase = true)) {
                selected += entry
            } else {
                skipped += entry
            }
        }

        return SplitApkSelectionPlan(
            containerKind = containerKind,
            baseEntryName = baseEntry,
            selectedApkEntries = selected,
            skippedApkEntries = skipped,
            obbEntryNames = obbEntries,
            selectedAbi = chosenAbi,
            bundleAbis = bundleAbis.sorted(),
            hasIncompatibleAbiOnly = hasIncompatibleAbiOnly
        )
    }

    private fun parseXapkManifestSplitIds(manifestJson: String?): List<String> {
        if (manifestJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(manifestJson)
            val arr = root.optJSONArray("split_apks") ?: return@runCatching emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val file = obj.optString("file").trim()
                    if (file.isNotEmpty() && isSafeZipEntryPath(file)) {
                        add(file)
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun scanApkNativeLibsAndAlignment(
        apkFile: File,
        deviceSupportedAbis: List<String>
    ): ApkNativeLibAudit {
        val abis = LinkedHashSet<String>()
        var checkedSo = 0
        var anyUnaligned = false
        ZipFile(apkFile).use { zip ->
            val en = zip.entries()
            while (en.hasMoreElements()) {
                val entry = en.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (!name.startsWith("lib/") || !name.endsWith(".so", ignoreCase = true)) continue
                val parts = name.split('/')
                if (parts.size < 3 || parts[1].isBlank()) continue
                abis += parts[1]
                checkedSo++
                if (!anyUnaligned) {
                    val aligned = runCatching {
                        zip.getInputStream(entry).use { inspectElfAlignment16Kb(it) }
                    }.getOrDefault(true)
                    if (!aligned) anyUnaligned = true
                }
            }
        }
        val detected = abis.sorted()
        val compatible = detected.isEmpty() || deviceSupportedAbis.isEmpty() ||
            detected.any { abi -> deviceSupportedAbis.any { it.equals(abi, ignoreCase = true) } }
        val status = when {
            checkedSo == 0 -> NativePageAlignmentStatus.PURE_KOTLIN_JAVA
            anyUnaligned -> NativePageAlignmentStatus.LEGACY_4KB
            else -> NativePageAlignmentStatus.ALIGNED_16KB
        }
        return ApkNativeLibAudit(
            detectedAbis = detected,
            isAbiCompatible = compatible,
            pageAlignmentStatus = status,
            checkedSoCount = checkedSo
        )
    }

    fun mergeNativeAudits(audits: List<ApkNativeLibAudit>, deviceSupportedAbis: List<String>): ApkNativeLibAudit {
        val allAbis = audits.flatMap { it.detectedAbis }.distinct().sorted()
        val totalSo = audits.sumOf { it.checkedSoCount }
        val compatible = allAbis.isEmpty() || deviceSupportedAbis.isEmpty() ||
            allAbis.any { abi -> deviceSupportedAbis.any { it.equals(abi, ignoreCase = true) } }
        val status = when {
            totalSo == 0 -> NativePageAlignmentStatus.PURE_KOTLIN_JAVA
            audits.any { it.pageAlignmentStatus == NativePageAlignmentStatus.LEGACY_4KB } -> NativePageAlignmentStatus.LEGACY_4KB
            else -> NativePageAlignmentStatus.ALIGNED_16KB
        }
        return ApkNativeLibAudit(
            detectedAbis = allAbis,
            isAbiCompatible = compatible,
            pageAlignmentStatus = status,
            checkedSoCount = totalSo
        )
    }

    private fun inspectElfAlignment16Kb(input: InputStream): Boolean {
        val prefix = BoundedStreams.readPrefix(input, MAX_HEADER_SO_PREFIX_BYTES)
        if (prefix.size < 64) return true
        val isElf = prefix[0] == 0x7F.toByte() &&
            prefix[1] == 'E'.code.toByte() &&
            prefix[2] == 'L'.code.toByte() &&
            prefix[3] == 'F'.code.toByte()
        if (!isElf) return true
        return Elf16KbAlignmentVerifier.verify16KbLoadAlignment(prefix)
    }
}

object ApkStagingCachePolicy {
    const val STAGING_DIR_NAME = "apk_install_staging"
    const val SIDECAR_SUFFIX = ".1337meta"
    const val STAGING_RETENTION_MS = 24L * 60L * 60L * 1000L

    fun sanitizeStagingFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val replaced = base.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val trimmed = replaced.trimStart('.').ifBlank { "package.apk" }
        val lower = trimmed.lowercase(Locale.US)
        val hasPkgExt = lower.endsWith(".apk") ||
            lower.endsWith(".apks") ||
            lower.endsWith(".xapk") ||
            lower.endsWith(".apkm")
        val withExt = if (hasPkgExt) trimmed else "$trimmed.apk"
        return if (withExt.length <= 120) withExt else {
            val ext = withExt.substringAfterLast('.')
            "${withExt.take(120 - ext.length - 1)}.$ext"
        }
    }

    /** Matches `<stem>_<sizeBytes>_<modifiedMs|0><.ext>`; the modified key is 10+ digits (epoch ms) or `0`. */
    private val KEYED_NAME_REGEX = Regex("^(.+)_(\\d+)_(\\d{10,}|0)(\\.[A-Za-z0-9]+)$")

    /**
     * Cache-key-bearing staged name, e.g. `1337Suite-arm64-release.apk` + `(227450607, 1798577000000)`
     * -> `1337Suite-arm64-release_227450607_1798577000000.apk`, so a rebuilt APK with the same file
     * name on a share can never resolve to an older staged copy. Always `<= 120` chars (idempotent
     * under [sanitizeStagingFileName]).
     */
    fun keyedStagingFileName(rawName: String, sizeBytes: Long, sourceModifiedMs: Long): String {
        val sanitized = sanitizeStagingFileName(rawName)
        val ext = "." + sanitized.substringAfterLast('.')
        val stem = sanitized.removeSuffix(ext)
        val key = "_${sizeBytes.coerceAtLeast(0L)}_${sourceModifiedMs.coerceAtLeast(0L)}"
        val maxStem = (120 - ext.length - key.length).coerceAtLeast(1)
        return stem.take(maxStem) + key + ext
    }

    /** Strips the `_<size>_<modifiedMs>` key from a staged name (identity for un-keyed names). */
    fun stagingBaseName(stagedName: String): String {
        val m = KEYED_NAME_REGEX.matchEntire(stagedName) ?: return stagedName
        return m.groupValues[1] + m.groupValues[4]
    }

    /** Deletes every other staged copy (plus sidecars) sharing [keepFile]'s base name. Returns files removed. */
    fun pruneSupersededCopies(stagingDir: File, keepFile: File): Int {
        val base = stagingBaseName(keepFile.name)
        var removed = 0
        stagingDir.listFiles()?.forEach { candidate ->
            if (!candidate.isFile || candidate.name.startsWith(".") || candidate.name == keepFile.name) return@forEach
            if (stagingBaseName(candidate.name) != base) return@forEach
            if (runCatching { candidate.delete() }.getOrDefault(false)) removed++
            runCatching { sidecarFileFor(stagingDir, candidate.name).delete() }
        }
        return removed
    }

    fun sidecarFileFor(stagingDir: File, sanitizedName: String): File =
        File(stagingDir, ".$sanitizedName$SIDECAR_SUFFIX")

    fun resolveReusableStagedFile(
        stagingDir: File,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long,
        sourceId: String? = null
    ): File? {
        val sanitized = sanitizeStagingFileName(fileName)
        val candidate = File(stagingDir, sanitized)
        val sidecar = sidecarFileFor(stagingDir, sanitized)
        if (!candidate.isFile || candidate.length() <= 0L || !sidecar.isFile) return null
        val meta = readSidecarMetadata(sidecar) ?: return null
        val recordedSize = meta["sizeBytes"]?.toLongOrNull() ?: -1L
        val recordedModified = meta["remoteModifiedMs"]?.toLongOrNull() ?: -1L
        val recordedSource = meta["sourceId"].orEmpty()
        if (expectedSizeBytes > 0L && (candidate.length() != expectedSizeBytes || recordedSize != expectedSizeBytes)) {
            return null
        }
        if (expectedModifiedMs > 0L && recordedModified != expectedModifiedMs) return null
        if (sourceId != null && recordedSource.isNotEmpty() && recordedSource != sourceId) return null
        return candidate
    }

    fun recordStagedFile(
        stagingDir: File,
        stagedFile: File,
        sizeBytes: Long,
        remoteModifiedMs: Long,
        sourceId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!stagingDir.exists()) stagingDir.mkdirs()
        val sanitized = sanitizeStagingFileName(stagedFile.name)
        val sidecar = sidecarFileFor(stagingDir, sanitized)
        val effectiveSize = if (sizeBytes > 0L) sizeBytes else stagedFile.length().coerceAtLeast(0L)
        val payload = buildString {
            append("sizeBytes=").append(effectiveSize).append('\n')
            append("remoteModifiedMs=").append(remoteModifiedMs).append('\n')
            append("stagedAtMs=").append(nowMs).append('\n')
            if (!sourceId.isNullOrBlank()) {
                val safeSource = sourceId.replace('\r', ' ').replace('\n', ' ')
                append("sourceId=").append(safeSource).append('\n')
            }
        }
        runCatching { sidecar.writeText(payload) }
        runCatching { stagedFile.setLastModified(nowMs) }
        runCatching { sidecar.setLastModified(nowMs) }
    }

    private fun readSidecarMetadata(sidecar: File): Map<String, String>? {
        val text = runCatching { sidecar.readText() }.getOrNull() ?: return null
        if (text.isBlank()) return null
        val map = LinkedHashMap<String, String>()
        for (rawLine in text.lineSequence()) {
            val idx = rawLine.indexOf('=')
            if (idx <= 0) continue
            val key = rawLine.substring(0, idx).trim()
            val value = rawLine.substring(idx + 1)
            if (key.isNotEmpty()) map[key] = value
        }
        return map.takeIf { it.isNotEmpty() }
    }

    fun pruneExpiredStagingFiles(
        stagingDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STAGING_RETENTION_MS
    ): Int {
        if (!stagingDir.isDirectory) return 0
        val files = stagingDir.listFiles() ?: return 0
        var removedCount = 0
        val activeStagedNames = HashSet<String>()
        for (file in files) {
            if (!file.isFile) continue
            if (file.name.endsWith(SIDECAR_SUFFIX)) continue
            val ageMs = nowMs - file.lastModified()
            if (ageMs > maxAgeMs) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removedCount++
                }
                val companion = sidecarFileFor(stagingDir, file.name)
                if (companion.exists()) {
                    if (runCatching { companion.delete() }.getOrDefault(false)) removedCount++
                }
            } else {
                activeStagedNames += file.name
            }
        }
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(SIDECAR_SUFFIX)) continue
            val targetName = file.name.removePrefix(".").removeSuffix(SIDECAR_SUFFIX)
            val isOrphan = targetName !in activeStagedNames && !File(stagingDir, targetName).exists()
            val ageMs = nowMs - file.lastModified()
            if (isOrphan || ageMs > maxAgeMs) {
                if (runCatching { file.delete() }.getOrDefault(false)) removedCount++
            }
        }
        return removedCount
    }
}

sealed interface UnknownSourcesGateAction<out T> {
    data class ProceedNow<T>(val request: T) : UnknownSourcesGateAction<T>
    data class RequestPermissionInSettings<T>(val request: T) : UnknownSourcesGateAction<T>
}

sealed interface UnknownSourcesResumeAction<out T> {
    data class AutoResumeInstall<T>(val request: T) : UnknownSourcesResumeAction<T>
    data class StillDenied<T>(val request: T) : UnknownSourcesResumeAction<T>
    data object NoPendingInstall : UnknownSourcesResumeAction<Nothing>
}

/**
 * Pure-Kotlin state machine coordinating Android's `ACTION_MANAGE_UNKNOWN_APP_SOURCES` round-trip
 * so toggling "Install unknown apps" automatically resumes the exact pending APK / bundle install.
 */
class UnknownSourcesInstallGateStateMachine<T : Any> {
    private val lock = Any()
    private var pendingRequest: T? = null

    fun peekPending(): T? = synchronized(lock) { pendingRequest }

    fun clear() = synchronized(lock) { pendingRequest = null }

    fun evaluateInstallAttempt(
        request: T,
        canRequestPackageInstalls: Boolean
    ): UnknownSourcesGateAction<T> = synchronized(lock) {
        if (canRequestPackageInstalls) {
            pendingRequest = null
            UnknownSourcesGateAction.ProceedNow(request)
        } else {
            pendingRequest = request
            UnknownSourcesGateAction.RequestPermissionInSettings(request)
        }
    }

    fun onSettingsActivityReturned(
        canRequestPackageInstalls: Boolean
    ): UnknownSourcesResumeAction<T> = synchronized(lock) {
        val pending = pendingRequest ?: return UnknownSourcesResumeAction.NoPendingInstall
        pendingRequest = null
        if (canRequestPackageInstalls) {
            UnknownSourcesResumeAction.AutoResumeInstall(pending)
        } else {
            UnknownSourcesResumeAction.StillDenied(pending)
        }
    }
}
