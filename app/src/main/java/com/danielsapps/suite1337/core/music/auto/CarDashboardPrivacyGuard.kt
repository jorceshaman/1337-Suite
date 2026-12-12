package com.danielsapps.suite1337.core.music.auto

import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorBookmarkCodec
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin privacy and path-safety guard enforced across every Android Auto surface:
 * 5-tab browse tree, cold-start resumption, `MEDIA_PLAY_FROM_SEARCH`, and [AutoArtworkContentProvider].
 */
object CarDashboardPrivacyGuard {

    private val APP_PRIVATE_TOKENS = listOf(
        "/data/data/",
        "/data/user/",
        "/databases/",
        "/datastore/",
        "/shared_prefs/",
        "/recycle_bin/",
        "/.1337trash/"
    )

    private val CRYPTOMATOR_RAW_MARKERS = listOf(
        ".c9r",
        ".c9s",
        "masterkey.cryptomator",
        "vault.cryptomator",
        "vault.cryptomator.bkup"
    )

    /**
     * Unlocked hidden folders are revealed on the car screen ONLY when the user explicitly turns on
     * the off-by-default setting AND `hidden_folders` is enabled AND `PrivacyLockManager` is unlocked
     * (and when Privacy Lock isn't required, `showHiddenFolders` must be active).
     */
    fun isHiddenPermittedInCar(
        settings: AppSettings,
        isPrivacyUnlocked: Boolean
    ): Boolean {
        if (!settings.includeUnlockedHiddenInAndroidAuto) return false
        if (!settings.isHiddenFoldersFeatureEnabled) return false
        if (!isPrivacyUnlocked) return false
        return settings.showHiddenFolders || settings.requirePrivacyAuth
    }

    fun isSafeUriOrPath(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        if ('\u0000' in raw) return false
        val decoded = decodePercentSafe(raw)
        if ('\u0000' in decoded) return false
        val norm = decoded.replace('\\', '/')
        if (hasTraversalSegment(raw) || hasTraversalSegment(norm)) return false
        val lower = norm.lowercase(Locale.ROOT)
        if (APP_PRIVATE_TOKENS.any { token -> lower.contains(token) }) return false
        return true
    }

    fun isBucketAllowed(
        bucketId: String?,
        settings: AppSettings
    ): Boolean {
        val clean = bucketId?.trim().orEmpty()
        if (clean.isEmpty()) return true
        return when (settings.filterMode) {
            FolderFilterMode.EXCLUDE_MODE -> clean !in settings.excludedBucketIds
            FolderFilterMode.INCLUDE_ONLY_MODE ->
                settings.includedBucketIds.isEmpty() || clean in settings.includedBucketIds
        }
    }

    fun isLanFolderPermitted(
        tieToHiddenToggle: Boolean,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean
    ): Boolean {
        return when (settings.lanGalleryVisibilityPolicy) {
            LanGalleryVisibilityPolicy.HIDE_ALL_LAN_FOLDERS -> false
            LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE ->
                isHiddenPermittedInCar(settings, isPrivacyUnlocked)
            LanGalleryVisibilityPolicy.PER_FOLDER_SETTING -> {
                if (tieToHiddenToggle) {
                    isHiddenPermittedInCar(settings, isPrivacyUnlocked)
                } else {
                    settings.showUnlockedLanFolders
                }
            }
        }
    }

    fun isItemPermitted(
        uriOrPath: String?,
        bucketId: String? = null,
        relativePath: String? = null,
        isHiddenNomedia: Boolean = false,
        isHiddenFile: Boolean = false,
        isLanTiedToHidden: Boolean = false,
        isLanItem: Boolean = false,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String> = emptySet(),
        privateDirPaths: Set<String> = emptySet(),
        checkDiskNomedia: Boolean = false
    ): Boolean {
        if (!isSafeUriOrPath(uriOrPath)) return false
        val raw = uriOrPath!!
        val decoded = decodePercentSafe(raw).replace('\\', '/')
        val lower = decoded.lowercase(Locale.ROOT)

        // Block explicit app-private directories passed by Android runtime (filesDir, noBackupFilesDir, etc.)
        for (priv in privateDirPaths) {
            val cleanPriv = priv.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
            if (cleanPriv.isNotEmpty() && (lower == cleanPriv || lower.startsWith("$cleanPriv/") || lower.contains("file://$cleanPriv/"))) {
                return false
            }
        }

        // Check excluded/included buckets
        if (!isBucketAllowed(bucketId, settings)) return false

        // Always reject raw encrypted Cryptomator vault backing files or locked virtual mounts
        val bookmarks = CryptomatorBookmarkCodec.parse(settings.cryptomatorBookmarksRaw)
        if (isRawCryptomatorPath(lower, bookmarks.map { it.backingVaultPath })) return false
        val virtualVaultId = extractCryptomatorVaultId(decoded, bucketId)
        if (virtualVaultId != null) {
            if (virtualVaultId !in unlockedVaultIds) return false
            if (!isHiddenPermittedInCar(settings, isPrivacyUnlocked)) return false
        }

        // Check LAN policy
        if (isLanItem && !isLanFolderPermitted(isLanTiedToHidden, settings, isPrivacyUnlocked)) {
            return false
        }

        // Check hidden (.nomedia / dot-segment / hidden: scheme / on-disk ancestor .nomedia)
        val hiddenSignal = isHiddenNomedia ||
            isHiddenFile ||
            lower.startsWith("hidden:") ||
            hasHiddenDotSegment(decoded) ||
            (relativePath != null && hasHiddenDotSegment(relativePath.replace('\\', '/'))) ||
            (checkDiskNomedia && hasAncestorNomediaOnDisk(decoded))

        if (hiddenSignal && !isHiddenPermittedInCar(settings, isPrivacyUnlocked)) {
            return false
        }
        return true
    }

    fun extractCryptomatorVaultId(uriOrPath: String, bucketId: String? = null): String? {
        val candidates = listOfNotNull(uriOrPath, bucketId)
        for (candidate in candidates) {
            val idx = candidate.indexOf("cryptomator_", ignoreCase = true)
            if (idx >= 0) {
                val tail = candidate.substring(idx + "cryptomator_".length)
                val id = tail.substringBefore('/').substringBefore(':').substringBefore('?').trim()
                if (id.isNotEmpty()) return id
            }
        }
        return null
    }

    private fun isRawCryptomatorPath(lowerNorm: String, backingPaths: List<String>): Boolean {
        if (CRYPTOMATOR_RAW_MARKERS.any { lowerNorm.endsWith(it) || lowerNorm.contains("/$it/") || lowerNorm.contains("/$it?") }) {
            return true
        }
        for (bp in backingPaths) {
            val normBp = bp.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
            if (normBp.isNotEmpty() && (lowerNorm.contains(normBp) || lowerNorm.startsWith("file://$normBp"))) {
                return true
            }
        }
        return false
    }

    private fun hasTraversalSegment(path: String): Boolean {
        val withoutQuery = path.substringBefore('?').substringBefore('#')
        return withoutQuery.split('/').any { seg -> seg == ".." }
    }

    fun hasHiddenDotSegment(path: String): Boolean {
        val withoutScheme = path.substringAfter("://", path)
        val withoutQuery = withoutScheme.substringBefore('?').substringBefore('#')
        val segments = withoutQuery.split('/')
        return segments.any { seg ->
            seg.startsWith('.') && seg != "." && seg != ".." && !seg.equals(".nomedia", ignoreCase = false).not()
        } || segments.any { seg ->
            seg.startsWith('.') && seg.length > 1 && seg != ".."
        }
    }

    private fun hasAncestorNomediaOnDisk(rawOrFileUri: String): Boolean {
        val localPath = when {
            rawOrFileUri.startsWith("file://", ignoreCase = true) -> rawOrFileUri.removePrefix("file://")
            rawOrFileUri.startsWith("/") -> rawOrFileUri
            rawOrFileUri.length >= 3 && rawOrFileUri[0].isLetter() && rawOrFileUri[1] == ':' && rawOrFileUri[2] == '/' -> rawOrFileUri
            else -> return false
        }.substringBefore('?').substringBefore('#')
        val file = File(localPath)
        var dir: File? = if (file.isDirectory) file else file.parentFile
        var depth = 0
        while (dir != null && depth < 12) {
            if (runCatching { File(dir, ".nomedia").exists() }.getOrDefault(false)) {
                return true
            }
            val parent = dir.parentFile ?: break
            if (parent.absolutePath == dir.absolutePath) break
            dir = parent
            depth++
        }
        return false
    }

    internal fun decodePercentSafe(raw: String): String {
        var cur = raw
        repeat(2) {
            if ('%' !in cur) return cur
            val next = runCatching {
                URLDecoder.decode(cur.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            }.getOrDefault(cur)
            if (next == cur) return cur
            cur = next
        }
        return cur
    }
}
