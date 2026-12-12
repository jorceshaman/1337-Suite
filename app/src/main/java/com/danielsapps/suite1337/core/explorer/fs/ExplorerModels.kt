package com.danielsapps.suite1337.core.explorer.fs

import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import java.io.Closeable
import java.util.Locale

enum class ExplorerProviderType(
    val id: String,
    val label: String,
    val isLocal: Boolean
) {
    LOCAL_DIRECT("local_direct", "Local Storage", true),
    SAF_TREE("saf_tree", "SD / USB / SAF", true),
    SHIZUKU("shizuku", "Shizuku", true),
    ROOT("root", "Root", true),
    ARCHIVE("archive", "Archive (Virtual)", true),
    SMB("smb", "SMB Share", false),
    SFTP("sftp", "SFTP Server", false),
    FTPS("ftps", "FTP / FTPS Server", false),
    WEBDAV("webdav", "WebDAV Server", false),
    NEXTCLOUD("nextcloud", "Nextcloud", false),
    GOOGLE_DRIVE("google_drive", "Google Drive", false),
    DROPBOX("dropbox", "Dropbox", false),
    ONEDRIVE("onedrive", "OneDrive", false),
    BOX("box", "Box", false),
    S3("s3", "S3 Bucket", false),
    CRYPTOMATOR("cryptomator", "Cryptomator Vault", false)
}

enum class ExplorerNodeKind {
    FILE,
    DIRECTORY,
    SYMLINK
}

/**
 * Compatibility alias pointing at the compact shared-parent [ExplorerEntry] representation.
 */
typealias ExplorerNode = ExplorerEntry

data class ExplorerStorageQuota(
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes <= 0L) {
            0f
        } else {
            (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }
}

data class ExplorerMount(
    val mountId: String,
    val displayName: String,
    val subtitle: String,
    val providerType: ExplorerProviderType,
    val rootPath: String,
    val rootUriString: String? = null,
    val isRemovable: Boolean = false,
    val isReadOnly: Boolean = false,
    val isGrantValid: Boolean = true
)

data class ExplorerBookmark(
    val id: String,
    val label: String,
    val mountId: String,
    val path: String,
    val addedAtMs: Long = 0L
)

data class ExplorerBreadcrumb(
    val label: String,
    val path: String
)

interface ExplorerRandomAccess : Closeable {
    val length: Long
    fun seek(position: Long)
    fun read(buffer: ByteArray, offset: Int = 0, byteCount: Int = buffer.size): Int
}

/**
 * Pure-Kotlin path, segment validation, breadcrumb, and MIME helpers shared across
 * [ExplorerFileSystem] backends and JVM unit tests.
 */
object ExplorerPathUtils {

    private val EXTRA_MIME_BY_EXT: Map<String, String> = mapOf(
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "log" to "text/plain",
        "csv" to "text/csv",
        "tsv" to "text/tab-separated-values",
        "json" to "application/json",
        "xml" to "application/xml",
        "yaml" to "application/yaml",
        "yml" to "application/yaml",
        "html" to "text/html",
        "htm" to "text/html",
        "css" to "text/css",
        "js" to "application/javascript",
        "ts" to "text/typescript",
        "kt" to "text/x-kotlin",
        "kts" to "text/x-kotlin",
        "java" to "text/x-java-source",
        "py" to "text/x-python",
        "sh" to "application/x-sh",
        "zip" to "application/zip",
        "7z" to "application/x-7z-compressed",
        "rar" to "application/vnd.rar",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "tgz" to "application/gzip",
        "bz2" to "application/x-bzip2",
        "tbz2" to "application/x-bzip2",
        "xz" to "application/x-xz",
        "txz" to "application/x-xz",
        "zst" to "application/zstd",
        "zstd" to "application/zstd",
        "tzst" to "application/zstd",
        "iso" to "application/x-iso9660-image",
        "udf" to "application/x-iso9660-image",
        "cab" to "application/vnd.ms-cab-compressed",
        "db" to "application/vnd.sqlite3",
        "sqlite" to "application/vnd.sqlite3",
        "sqlite3" to "application/vnd.sqlite3",
        "db3" to "application/vnd.sqlite3",
        "s3db" to "application/vnd.sqlite3",
        "apk" to "application/vnd.android.package-archive",
        "apks" to "application/vnd.android.package-archive",
        "xapk" to "application/vnd.android.package-archive",
        "apkm" to "application/vnd.android.package-archive",
        "onnx" to "application/octet-stream",
        "sf2" to "audio/x-soundfont",
        "sf3" to "audio/x-soundfont",
        "srt" to "application/x-subrip",
        "ass" to "text/x-ssa",
        "vtt" to "text/vtt",
        "lrc" to "text/plain"
    )

    fun validateSingleName(rawName: String): String {
        val trimmed = rawName.trim()
        require(trimmed.isNotEmpty()) { "Name cannot be empty." }
        require(trimmed != "." && trimmed != "..") { "Invalid name: $trimmed" }
        require('/' !in trimmed && '\\' !in trimmed && '\u0000' !in trimmed) {
            "Name cannot contain path separators or null characters."
        }
        return trimmed
    }

    /**
     * Normalizes a virtual or local filesystem path using `/` separators and rejects `..`
     * traversal segments. Preserves Windows drive prefixes (e.g. `C:/folder`) for JVM tests.
     */
    fun normalizePath(rawPath: String): String {
        val slashFixed = rawPath.trim().replace('\\', '/')
        if (slashFixed.isEmpty() || slashFixed == "/") return "/"

        val isWindowsDrive = slashFixed.length >= 2 && slashFixed[0].isLetter() && slashFixed[1] == ':'
        val collapsed = slashFixed.replace(Regex("/+"), "/")
        val trimmed = when {
            isWindowsDrive && collapsed.length == 2 -> "$collapsed/"
            isWindowsDrive && collapsed.length == 3 && collapsed.endsWith('/') -> collapsed
            collapsed.length > 1 -> collapsed.trimEnd('/')
            else -> collapsed
        }

        val segments = trimmed.split('/')
        for (segment in segments) {
            require(segment != ".." && '\u0000' !in segment) {
                "Path traversal is not permitted: $rawPath"
            }
        }
        return trimmed
    }

    fun normalizeVirtualPath(rawPath: String): String {
        val normalized = normalizePath(rawPath)
        return if (normalized.startsWith("/")) {
            normalized
        } else {
            "/$normalized"
        }
    }

    fun isSameOrDescendantPath(parentPath: String, candidatePath: String): Boolean {
        val normParent = normalizePath(parentPath)
        val normCandidate = normalizePath(candidatePath)
        if (normParent.equals(normCandidate, ignoreCase = isWindowsDrivePath(normParent))) {
            return true
        }
        val prefix = if (normParent.endsWith("/")) normParent else "$normParent/"
        return normCandidate.startsWith(prefix, ignoreCase = isWindowsDrivePath(normParent))
    }

    fun joinPath(parentPath: String, childName: String): String {
        val cleanChild = validateSingleName(childName)
        val normParent = normalizePath(parentPath)
        return if (normParent.endsWith("/")) {
            "$normParent$cleanChild"
        } else {
            "$normParent/$cleanChild"
        }
    }

    fun parentPath(path: String, rootPath: String): String? {
        val normPath = normalizePath(path)
        val normRoot = normalizePath(rootPath)
        val ignoreCase = isWindowsDrivePath(normRoot)
        if (normPath.equals(normRoot, ignoreCase = ignoreCase)) return null
        if (!isSameOrDescendantPath(normRoot, normPath)) return null

        val lastSlash = normPath.lastIndexOf('/')
        if (lastSlash < 0) return null
        val parent = when {
            lastSlash == 0 -> "/"
            isWindowsDrivePath(normPath) && lastSlash == 2 -> normPath.substring(0, 3)
            else -> normPath.substring(0, lastSlash)
        }
        return if (isSameOrDescendantPath(normRoot, parent)) parent else normRoot
    }

    fun buildBreadcrumbs(
        rootPath: String,
        rootLabel: String,
        currentPath: String
    ): List<ExplorerBreadcrumb> {
        val normRoot = normalizePath(rootPath)
        val normCurrent = normalizePath(currentPath)
        val ignoreCase = isWindowsDrivePath(normRoot)
        val crumbs = mutableListOf(ExplorerBreadcrumb(label = rootLabel, path = normRoot))
        if (normCurrent.equals(normRoot, ignoreCase = ignoreCase)) {
            return crumbs
        }
        if (!isSameOrDescendantPath(normRoot, normCurrent)) {
            return crumbs
        }

        val rootPrefix = if (normRoot.endsWith("/")) normRoot else "$normRoot/"
        val relative = if (normCurrent.length >= rootPrefix.length) {
            normCurrent.substring(rootPrefix.length)
        } else {
            ""
        }
        var running = normRoot
        relative.split('/')
            .filter { it.isNotBlank() }
            .forEach { segment ->
                running = if (running.endsWith("/")) "$running$segment" else "$running/$segment"
                crumbs += ExplorerBreadcrumb(label = segment, path = running)
            }
        return crumbs
    }

    fun splitStemAndExtension(name: String, isDirectory: Boolean): Pair<String, String> {
        if (isDirectory) return name to ""
        val lastDot = name.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == name.lastIndex) {
            return name to ""
        }
        return name.substring(0, lastDot) to name.substring(lastDot + 1).lowercase(Locale.US)
    }

    fun guessMimeType(name: String, isDirectory: Boolean): String {
        if (isDirectory) return "inode/directory"
        val (_, ext) = splitStemAndExtension(name, isDirectory = false)
        if (ext.isBlank()) return "application/octet-stream"
        MediaFormatRegistry.fromExtension(ext)?.canonicalMime?.let { return it }
        return EXTRA_MIME_BY_EXT[ext] ?: "application/octet-stream"
    }

    fun formatPathSummary(rootPath: String, rootLabel: String, currentPath: String): String {
        val normRoot = normalizePath(rootPath)
        val normCurrent = normalizePath(currentPath)
        if (normCurrent == normRoot) return rootLabel
        val prefix = if (normRoot.endsWith("/")) normRoot else "$normRoot/"
        return if (normCurrent.startsWith(prefix)) {
            "$rootLabel/${normCurrent.removePrefix(prefix)}"
        } else {
            normCurrent
        }
    }

    private fun isWindowsDrivePath(path: String): Boolean {
        return path.length >= 2 && path[0].isLetter() && path[1] == ':'
    }
}
