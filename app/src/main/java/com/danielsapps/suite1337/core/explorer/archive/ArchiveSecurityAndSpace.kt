package com.danielsapps.suite1337.core.explorer.archive

import android.os.StatFs
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * Enforces strict Zip-Slip path-traversal validation across every archive container format
 * (ZIP, 7z, TAR, RAR) before any directory or output file is created or resolved.
 */
object ArchiveSecurityValidator {

    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:.*")

    /**
     * Validates an archive entry path and returns clean, relative path segments.
     * Rejects null bytes, leading `/` or `\`, UNC paths, Windows drive letters,
     * empty paths, and any `..` traversal segment.
     */
    fun sanitizeEntryPath(rawEntryPath: String): List<String> {
        if ('\u0000' in rawEntryPath) {
            throw ZipSlipSecurityException("Archive entry contains illegal null byte.")
        }
        val normalizedSlashes = rawEntryPath.replace('\\', '/').trim()
        if (normalizedSlashes.isEmpty()) {
            throw ZipSlipSecurityException("Archive entry path cannot be empty.")
        }
        if (normalizedSlashes.startsWith("/") || WINDOWS_DRIVE_PREFIX.matches(normalizedSlashes)) {
            throw ZipSlipSecurityException("Unsafe absolute path in archive entry: $rawEntryPath")
        }

        val rawSegments = normalizedSlashes.split('/')
        val cleanSegments = ArrayList<String>(rawSegments.size)
        for (segment in rawSegments) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty() || trimmed == ".") continue
            if (trimmed == "..") {
                throw ZipSlipSecurityException("Zip-Slip path traversal blocked: $rawEntryPath")
            }
            if ('\u0000' in trimmed || '/' in trimmed || '\\' in trimmed) {
                throw ZipSlipSecurityException("Invalid characters in archive entry: $rawEntryPath")
            }
            cleanSegments += trimmed
        }
        if (cleanSegments.isEmpty()) {
            throw ZipSlipSecurityException("Archive entry resolves to empty relative path: $rawEntryPath")
        }
        return cleanSegments
    }

    fun sanitizeEntryPathOrNull(rawEntryPath: String): String? {
        return runCatching { sanitizeEntryPath(rawEntryPath).joinToString("/") }.getOrNull()
    }

    /**
     * Resolves [rawEntryPath] strictly inside [destinationRootDir], verifying canonical containment
     * and guarding against symlink traversal inside the extraction target.
     */
    fun resolveSafeLocalTarget(destinationRootDir: File, rawEntryPath: String): File {
        val segments = sanitizeEntryPath(rawEntryPath)
        val canonicalRoot = runCatching { destinationRootDir.canonicalFile }
            .getOrElse { err ->
                throw ZipSlipSecurityException("Unable to canonicalize extraction root: ${err.message}")
            }
        val rootPrefix = if (canonicalRoot.path.endsWith(File.separator)) {
            canonicalRoot.path
        } else {
            "${canonicalRoot.path}${File.separator}"
        }

        var cursor = canonicalRoot
        for ((index, seg) in segments.withIndex()) {
            val next = File(cursor, seg)
            if (Files.isSymbolicLink(next.toPath())) {
                throw ZipSlipSecurityException("Refusing to traverse symbolic link during extraction: $rawEntryPath")
            }
            val canonicalNext = runCatching { next.canonicalFile }
                .getOrElse { err ->
                    throw ZipSlipSecurityException("Unable to canonicalize extraction path: ${err.message}")
                }
            val inside = canonicalNext.path == canonicalRoot.path ||
                canonicalNext.path.startsWith(rootPrefix)
            if (!inside) {
                throw ZipSlipSecurityException(
                    "Extracted target escapes destination root ($canonicalRoot): $rawEntryPath"
                )
            }
            if (index == segments.lastIndex) {
                return canonicalNext
            }
            cursor = canonicalNext
        }
        throw ZipSlipSecurityException("Unable to resolve safe destination for: $rawEntryPath")
    }

    /**
     * Resolves a safe relative path string inside an [ExplorerFileSystem] destination folder.
     */
    fun resolveSafeTargetPath(destinationRootPath: String, rawEntryPath: String): Pair<List<String>, String> {
        val segments = sanitizeEntryPath(rawEntryPath)
        val normRoot = ExplorerPathUtils.normalizePath(destinationRootPath)
        var running = normRoot
        for (seg in segments) {
            running = ExplorerPathUtils.joinPath(running, seg)
        }
        if (!ExplorerPathUtils.isSameOrDescendantPath(normRoot, running)) {
            throw ZipSlipSecurityException("Extracted target escapes destination folder: $rawEntryPath")
        }
        return segments to running
    }

    /**
     * Checks whether a local staging or destination directory path looks canonical and safe.
     */
    fun isNormalizedArchiveRootEntry(entryName: String): Boolean =
        entryName.trim().lowercase(Locale.US) in setOf("", ".", "./", "/")
}

/**
 * Preflight free-space verifier backed by Android `StatFs`, `ExplorerFileSystem.getStorageQuota()`
 * (`Os.fstatvfs` for SAF trees), and `File.usableSpace` fallback in JVM unit tests.
 */
class ArchiveSpaceChecker(
    private val availableBytesOverride: ((mountId: String, targetPath: String) -> Long?)? = null
) {

    suspend fun queryAvailableBytes(fs: ExplorerFileSystem, targetPath: String): Long? {
        availableBytesOverride?.invoke(fs.mountId, targetPath)?.let { return it }

        val localDir = File(targetPath)
        if (localDir.exists() || localDir.parentFile?.exists() == true) {
            val probeDir = if (localDir.exists()) localDir else localDir.parentFile!!
            val statFsAvailable = runCatching {
                val stat = StatFs(probeDir.absolutePath)
                if (stat.totalBytes > 0L) stat.availableBytes.coerceAtLeast(0L) else null
            }.getOrNull()
            if (statFsAvailable != null) return statFsAvailable

            val usable = runCatching {
                if (probeDir.totalSpace > 0L) probeDir.usableSpace.coerceAtLeast(0L) else null
            }.getOrNull()
            if (usable != null) return usable
        }

        return runCatching { fs.getStorageQuota()?.availableBytes }.getOrNull()
    }

    suspend fun ensureSufficientSpace(
        fs: ExplorerFileSystem,
        targetPath: String,
        requiredBytes: Long
    ) {
        if (requiredBytes <= 0L) return
        val available = queryAvailableBytes(fs, targetPath) ?: return
        val margin = minOf(1024L * 1024L, requiredBytes / 10L)
        if (available < requiredBytes + margin) {
            throw ArchiveInsufficientSpaceException(
                requiredBytes = requiredBytes,
                availableBytes = available,
                message = "Insufficient storage space: need about ${formatBytes(requiredBytes)} free, " +
                    "only ${formatBytes(available)} available."
            )
        }
    }

    fun queryLocalDirectoryAvailableBytes(dir: File): Long? {
        availableBytesOverride?.invoke("local", dir.absolutePath)?.let { return it }
        val statFsAvailable = runCatching {
            val stat = StatFs(dir.absolutePath)
            if (stat.totalBytes > 0L) stat.availableBytes.coerceAtLeast(0L) else null
        }.getOrNull()
        if (statFsAvailable != null) return statFsAvailable
        return runCatching {
            if (dir.totalSpace > 0L) dir.usableSpace.coerceAtLeast(0L) else null
        }.getOrNull()
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GiB", safe / (1024.0 * 1024.0 * 1024.0))
            safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f MiB", safe / (1024.0 * 1024.0))
            safe >= 1024L -> String.format(Locale.US, "%.1f KiB", safe / 1024.0)
            else -> "$safe B"
        }
    }
}
