package com.danielsapps.suite1337.core.explorer.host

import android.os.StatFs
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

data class ScopedHostEntry(
    val virtualPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val isReadOnly: Boolean
)

/**
 * Strictly jail-scoped local filesystem wrapper used by FTP/FTPS, WebDAV, and SMB2/3 servers.
 *
 * Security invariants enforced on every operation:
 * 1. Candidate root directories may never overlap app-internal private dirs (`filesDir`, `cacheDir`,
 *    `dataDir`, `/data/data`, `/data/user`), OS system mounts (`/system`, `/proc`, `/sys`, `/dev`),
 *    `.nomedia` directories, or privacy-locked folders.
 * 2. Every path resolves strictly inside [canonicalRoot] after symlink canonicalization.
 * 3. `.nomedia` folders/files, dot-prefixed hidden privacy items, and [protectedFolderPaths] are
 *    never listed or served over LAN.
 * 4. When [readOnly] is `true`, all mutating operations throw [SecurityException] / [IOException].
 */
class ScopedHostFileSystem(
    rootDirectory: File,
    val readOnly: Boolean,
    disallowedPrivateRoots: List<File> = emptyList(),
    protectedFolderPaths: Set<String> = emptySet()
) {
    val canonicalRoot: File = validateCandidateRoot(
        candidate = rootDirectory,
        disallowedPrivateRoots = disallowedPrivateRoots,
        protectedFolderPaths = protectedFolderPaths
    )

    private val canonicalRootPath: String = canonicalRoot.path
    private val normalizedProtectedPaths: Set<String> = protectedFolderPaths.mapNotNull { raw ->
        runCatching { File(raw).canonicalPath }.getOrNull()
    }.toHashSet()

    fun listDirectory(virtualPath: String): List<ScopedHostEntry> {
        val dir = resolveExistingEntry(virtualPath)
        if (!dir.isDirectory) {
            throw IOException("Not a directory: $virtualPath")
        }
        if (isHiddenOrProtectedDir(dir)) {
            throw SecurityException("Access denied to privacy-protected directory.")
        }
        val children = dir.listFiles() ?: throw IOException("Unable to list directory: $virtualPath")
        return children.mapNotNull { child ->
            if (!isChildExposable(child)) return@mapNotNull null
            toEntry(child, virtualChildPath(virtualPath, child.name))
        }.sortedWith(compareBy<ScopedHostEntry>({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))
    }

    fun stat(virtualPath: String): ScopedHostEntry? {
        val norm = normalizeVirtualPath(virtualPath)
        val file = resolveCheckedFileOrNull(norm) ?: return null
        if (!file.exists()) return null
        if (norm != "/" && !isSelfAndAncestorsExposable(file)) return null
        return toEntry(file, norm)
    }

    fun openInputStream(virtualPath: String): InputStream {
        val file = resolveExistingEntry(virtualPath)
        if (file.isDirectory) throw IOException("Cannot read directory as stream: $virtualPath")
        return FileInputStream(file)
    }

    fun openRandomAccessRead(virtualPath: String): RandomAccessFile {
        val file = resolveExistingEntry(virtualPath)
        if (file.isDirectory) throw IOException("Cannot open directory for random access: $virtualPath")
        return RandomAccessFile(file, "r")
    }

    fun openOutputStream(virtualPath: String, append: Boolean = false): OutputStream {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        if (norm == "/") throw IOException("Cannot overwrite root directory.")
        val target = resolveWritableTarget(norm)
        if (target.exists() && target.isDirectory) {
            throw IOException("Target is a directory: $norm")
        }
        val parent = target.parentFile ?: throw IOException("Missing parent directory.")
        if (!parent.exists()) parent.mkdirs()
        return FileOutputStream(target, append)
    }

    fun writeStreamAtomically(virtualPath: String, input: InputStream, expectedLength: Long? = null): ScopedHostEntry {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        if (norm == "/") throw IOException("Cannot write root directory.")
        val target = resolveWritableTarget(norm)
        if (target.exists() && target.isDirectory) {
            throw IOException("Cannot replace directory with file: $norm")
        }
        val parent = target.parentFile ?: throw IOException("Missing parent directory.")
        if (!parent.exists()) parent.mkdirs()

        val tempSibling = File(parent, ".upload_${UUID.randomUUID().toString().take(8)}_${target.name}")
        try {
            var total = 0L
            val buf = ByteArray(64 * 1024)
            FileOutputStream(tempSibling).use { fos ->
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    if (r > 0) {
                        fos.write(buf, 0, r)
                        total += r
                    }
                }
                fos.flush()
            }
            if (expectedLength != null && expectedLength >= 0L && total != expectedLength) {
                throw IOException("Upload truncated: expected $expectedLength bytes, received $total bytes.")
            }
            Files.move(tempSibling.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            runCatching { tempSibling.delete() }
            throw t
        }
        return toEntry(target, norm)
    }

    fun openRandomAccessWrite(virtualPath: String, truncate: Boolean = false): RandomAccessFile {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        if (norm == "/") throw IOException("Cannot open root as file.")
        val target = resolveWritableTarget(norm)
        if (target.exists() && target.isDirectory) {
            throw IOException("Target is a directory: $norm")
        }
        val parent = target.parentFile ?: throw IOException("Missing parent directory.")
        if (!parent.exists()) parent.mkdirs()
        val raf = RandomAccessFile(target, "rw")
        if (truncate) {
            raf.setLength(0L)
        }
        return raf
    }

    fun createDirectory(virtualPath: String): ScopedHostEntry {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        if (norm == "/") return toEntry(canonicalRoot, "/")
        val target = resolveWritableTarget(norm)
        if (target.exists()) {
            if (target.isDirectory) return toEntry(target, norm)
            throw IOException("A file already exists at $norm")
        }
        if (!target.mkdirs() && !target.isDirectory) {
            throw IOException("Failed to create folder: $norm")
        }
        return toEntry(target, norm)
    }

    fun rename(fromVirtualPath: String, toVirtualPath: String, overwrite: Boolean = false): ScopedHostEntry {
        ensureWritable()
        val srcNorm = normalizeVirtualPath(fromVirtualPath)
        val dstNorm = normalizeVirtualPath(toVirtualPath)
        if (srcNorm == "/" || dstNorm == "/") {
            throw IOException("Root directory cannot be renamed or overwritten.")
        }
        val src = resolveExistingEntry(srcNorm)
        val dst = resolveWritableTarget(dstNorm)
        if (src.canonicalPath == dst.canonicalPath) {
            return toEntry(src, dstNorm)
        }
        if (dst.exists()) {
            if (!overwrite) throw IOException("Destination already exists: $dstNorm")
            if (dst.isDirectory) throw IOException("Cannot overwrite directory: $dstNorm")
            dst.delete()
        }
        dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
        if (overwrite && dst.exists()) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } else {
            Files.move(src.toPath(), dst.toPath())
        }
        return toEntry(dst, dstNorm)
    }

    fun copy(fromVirtualPath: String, toVirtualPath: String, overwrite: Boolean = false): ScopedHostEntry {
        ensureWritable()
        val srcNorm = normalizeVirtualPath(fromVirtualPath)
        val dstNorm = normalizeVirtualPath(toVirtualPath)
        if (dstNorm == "/") throw IOException("Cannot overwrite root directory.")
        val src = resolveExistingEntry(srcNorm)
        val dst = resolveWritableTarget(dstNorm)
        if (src.canonicalPath == dst.canonicalPath) return toEntry(src, dstNorm)
        if (src.isDirectory && isInsidePath(src.canonicalPath, dst.canonicalPath)) {
            throw IOException("Cannot copy a directory into itself.")
        }
        copyRecursive(src, dst, overwrite)
        return toEntry(dst, dstNorm)
    }

    fun delete(virtualPath: String): Boolean {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        if (norm == "/") throw SecurityException("Cannot delete shared root directory.")
        val target = resolveExistingEntry(norm)
        return deleteTree(target)
    }

    fun setLastModified(virtualPath: String, millis: Long): Boolean {
        ensureWritable()
        val norm = normalizeVirtualPath(virtualPath)
        val target = resolveExistingEntry(norm)
        if (millis <= 0L) return true
        return target.setLastModified(millis)
    }

    fun getQuota(): ExplorerStorageQuota {
        val statFs = runCatching {
            val sf = StatFs(canonicalRoot.absolutePath)
            val total = sf.totalBytes
            val avail = sf.availableBytes
            if (total > 0L) {
                ExplorerStorageQuota(total, (total - avail).coerceAtLeast(0L), avail.coerceAtLeast(0L))
            } else {
                null
            }
        }.getOrNull()
        if (statFs != null) return statFs
        val total = canonicalRoot.totalSpace.coerceAtLeast(0L)
        val avail = canonicalRoot.usableSpace.coerceAtLeast(0L)
        return ExplorerStorageQuota(total, (total - avail).coerceAtLeast(0L), avail)
    }

    private fun ensureWritable() {
        if (readOnly) {
            throw SecurityException("LAN Server is in Read-Only mode.")
        }
    }

    private fun copyRecursive(src: File, dst: File, overwrite: Boolean) {
        if (src.isDirectory) {
            if (!dst.exists() && !dst.mkdirs()) {
                throw IOException("Could not create destination folder ${dst.name}")
            }
            src.listFiles()?.forEach { child ->
                if (isChildExposable(child)) {
                    copyRecursive(child, File(dst, child.name), overwrite)
                }
            }
        } else {
            if (dst.exists()) {
                if (!overwrite) throw IOException("Target exists: ${dst.name}")
                if (dst.isDirectory) throw IOException("Cannot replace folder with file: ${dst.name}")
            }
            dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
        }
    }

    private fun deleteTree(file: File): Boolean {
        if (file.isDirectory && !Files.isSymbolicLink(file.toPath())) {
            file.listFiles()?.forEach { deleteTree(it) }
        }
        return file.delete()
    }

    private fun resolveExistingEntry(virtualPath: String): File {
        val norm = normalizeVirtualPath(virtualPath)
        val file = resolveCheckedFileOrNull(norm) ?: throw SecurityException("Access denied: $virtualPath")
        if (!file.exists()) throw FileNotFoundException("Not found: $virtualPath")
        if (norm != "/" && !isSelfAndAncestorsExposable(file)) {
            throw SecurityException("Access denied to privacy-protected entry.")
        }
        return file
    }

    private fun resolveWritableTarget(normVirtualPath: String): File {
        val relSegments = normVirtualPath.trimStart('/').split('/').filter { it.isNotEmpty() }
        val inServerTrash = relSegments.firstOrNull() == ALLOWED_SERVER_TRASH_DIR
        for ((idx, seg) in relSegments.withIndex()) {
            val isAllowedLeaf = idx == relSegments.lastIndex && seg in ALLOWED_THUMB_PACK_FILES
            val isTrashDir = idx == 0 && seg == ALLOWED_SERVER_TRASH_DIR
            require(!seg.startsWith(".") || isAllowedLeaf || isTrashDir || inServerTrash) {
                "Dot-prefixed hidden entries cannot be modified over LAN."
            }
            ExplorerPathUtils.validateSingleName(seg)
        }
        var cursor = canonicalRoot
        for (seg in relSegments) {
            cursor = File(cursor, seg)
            if (Files.isSymbolicLink(cursor.toPath())) {
                throw SecurityException("Symbolic links cannot be traversed or written over LAN.")
            }
        }
        val candidate = File(canonicalRoot, relSegments.joinToString(File.separator))
        val parentCanonical = runCatching { candidate.parentFile?.canonicalFile }.getOrNull()
            ?: throw SecurityException("Invalid destination path.")
        require(isInsideOrEqual(canonicalRootPath, parentCanonical.path)) {
            "Path escapes shared root boundary."
        }
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrElse {
            throw SecurityException("Unable to canonicalize LAN destination target.")
        }
        require(isInsideOrEqual(canonicalRootPath, canonicalCandidate.path)) {
            "Canonical target escapes shared root boundary."
        }
        if (isHiddenOrProtectedPath(canonicalCandidate)) {
            throw SecurityException("Target is privacy-protected.")
        }
        return canonicalCandidate
    }

    private fun resolveCheckedFileOrNull(normVirtualPath: String): File? {
        if (normVirtualPath == "/") return canonicalRoot
        val rel = normVirtualPath.trimStart('/')
        val candidate = File(canonicalRoot, rel.replace('/', File.separatorChar))
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (!isInsideOrEqual(canonicalRootPath, canonical.path)) return null
        if (Files.isSymbolicLink(candidate.toPath())) return null
        return canonical
    }

    private fun isChildExposable(child: File): Boolean {
        if (child.name.startsWith(".")) return false
        if (Files.isSymbolicLink(child.toPath())) return false
        val canonical = runCatching { child.canonicalFile }.getOrNull() ?: return false
        if (!isInsideOrEqual(canonicalRootPath, canonical.path)) return false
        if (isHiddenOrProtectedPath(canonical)) return false
        return true
    }

    private fun isSelfAndAncestorsExposable(file: File): Boolean {
        val trashRoot = File(canonicalRoot, ALLOWED_SERVER_TRASH_DIR).path
        val insideTrash = isInsideOrEqual(trashRoot, file.path)
        var cur: File? = file
        while (cur != null && isInsideOrEqual(canonicalRootPath, cur.path)) {
            if (cur.path == canonicalRootPath) return true
            val isAllowedThumbPack = cur === file && !cur.isDirectory && cur.name in ALLOWED_THUMB_PACK_FILES
            val isTrashNode = cur.path == trashRoot || insideTrash
            if ((!isAllowedThumbPack && !isTrashNode && cur.name.startsWith(".")) ||
                Files.isSymbolicLink(cur.toPath()) ||
                isHiddenOrProtectedPath(cur)
            ) {
                return false
            }
            cur = cur.parentFile
        }
        return false
    }

    private fun isHiddenOrProtectedDir(dir: File): Boolean {
        if (dir.path != canonicalRootPath && dir.name.startsWith(".")) return true
        return isHiddenOrProtectedPath(dir)
    }

    private fun isHiddenOrProtectedPath(file: File): Boolean {
        val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (normalizedProtectedPaths.any { prot -> isInsideOrEqual(prot, path) }) return true
        if (file.isDirectory && File(file, ".nomedia").exists()) return true
        return false
    }

    private fun toEntry(file: File, virtualPath: String): ScopedHostEntry {
        val isDir = file.isDirectory
        val name = if (virtualPath == "/") canonicalRoot.name.ifBlank { "Shared" } else file.name
        return ScopedHostEntry(
            virtualPath = virtualPath,
            name = name,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else file.length().coerceAtLeast(0L),
            lastModifiedMs = file.lastModified().coerceAtLeast(0L),
            mimeType = ExplorerPathUtils.guessMimeType(name, isDir),
            isReadOnly = readOnly || !file.canWrite()
        )
    }

    companion object {
        private const val ALLOWED_THUMB_PACK_FILE = ".1337thumbs.pack"
        private const val ALLOWED_THUMB_PACK_TMP_FILE = ".1337thumbs.pack.tmp"
        private const val ALLOWED_SERVER_TRASH_DIR = ".1337trash"
        private val ALLOWED_THUMB_PACK_FILES = setOf(ALLOWED_THUMB_PACK_FILE, ALLOWED_THUMB_PACK_TMP_FILE)
        private val FORBIDDEN_SYSTEM_PREFIXES = listOf(
            "/data/data", "/data/user", "/data/user_de",
            "/system", "/vendor", "/product", "/system_ext", "/odm", "/apex",
            "/proc", "/sys", "/dev", "/acct", "/sbin"
        )

        fun normalizeVirtualPath(rawPath: String): String {
            val fixed = rawPath.trim().replace('\\', '/')
            if (fixed.isEmpty() || fixed == "/") return "/"
            val collapsed = fixed.replace(Regex("/+"), "/").trimEnd('/')
            val withLeading = if (collapsed.startsWith("/")) collapsed else "/$collapsed"
            val parts = withLeading.split('/')
            for (seg in parts) {
                require(seg != ".." && seg != "." && '\u0000' !in seg) {
                    "Invalid path segment in '$rawPath'"
                }
            }
            return withLeading
        }

        fun virtualChildPath(parentVirtual: String, childName: String): String {
            val cleanParent = normalizeVirtualPath(parentVirtual)
            val cleanChild = ExplorerPathUtils.validateSingleName(childName)
            return if (cleanParent == "/") "/$cleanChild" else "$cleanParent/$cleanChild"
        }

        fun validateCandidateRoot(
            candidate: File,
            disallowedPrivateRoots: List<File> = emptyList(),
            protectedFolderPaths: Set<String> = emptySet()
        ): File {
            require(candidate.exists() && candidate.isDirectory) {
                "Shared root directory does not exist: ${candidate.absolutePath}"
            }
            val canonical = candidate.canonicalFile
            val canonPath = canonical.path
            val normCanon = ExplorerPathUtils.normalizePath(canonPath)

            require(normCanon != "/") {
                "Filesystem root '/' cannot be shared over LAN."
            }
            for (sysPrefix in FORBIDDEN_SYSTEM_PREFIXES) {
                require(!ExplorerPathUtils.isSameOrDescendantPath(sysPrefix, normCanon) &&
                    !ExplorerPathUtils.isSameOrDescendantPath(normCanon, sysPrefix)
                ) {
                    "Protected OS/app directory '$normCanon' cannot be shared over LAN."
                }
            }
            for (priv in disallowedPrivateRoots) {
                val privCanon = runCatching { priv.canonicalPath }.getOrDefault(priv.absolutePath)
                require(!isInsideOrEqual(privCanon, canonPath) && !isInsideOrEqual(canonPath, privCanon)) {
                    "App-internal private directory cannot be exposed over LAN: $canonPath"
                }
            }
            if (canonical.name.startsWith(".") || File(canonical, ".nomedia").exists()) {
                throw IllegalArgumentException("Hidden or .nomedia folder cannot be shared as LAN root.")
            }
            for (protRaw in protectedFolderPaths) {
                val protCanon = runCatching { File(protRaw).canonicalPath }.getOrNull() ?: continue
                require(!isInsideOrEqual(protCanon, canonPath)) {
                    "Privacy-protected folder cannot be exposed over LAN."
                }
            }
            return canonical
        }

        private fun isInsidePath(parentCanonical: String, childCanonical: String): Boolean {
            if (parentCanonical == childCanonical) return true
            val prefix = if (parentCanonical.endsWith(File.separator)) parentCanonical else "$parentCanonical${File.separator}"
            return childCanonical.startsWith(prefix)
        }

        private fun isInsideOrEqual(parentCanonical: String, candidateCanonical: String): Boolean {
            val ignoreCase = File.separatorChar == '\\'
            if (parentCanonical.equals(candidateCanonical, ignoreCase = ignoreCase)) return true
            val prefix = if (parentCanonical.endsWith(File.separator)) parentCanonical else "$parentCanonical${File.separator}"
            return candidateCanonical.startsWith(prefix, ignoreCase = ignoreCase)
        }
    }
}
