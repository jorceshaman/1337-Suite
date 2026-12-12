package com.danielsapps.suite1337.core.explorer.privileged

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Isolated `su` shell/daemon [ExplorerFileSystem] with read-only system partition safeguards
 * and full POSIX permission (`chmod`) + owner/group/SELinux inspection.
 */
class RootFileSystem(
    override val mountId: String,
    override val displayName: String,
    override val rootPath: String = "/",
    private val shell: RootShellBridge
) : ExplorerFileSystem, PrivilegedFileOperations {

    override val providerType: ExplorerProviderType = ExplorerProviderType.ROOT

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
        withContext(Dispatchers.IO) {
            val target = checkPathWithinRoot(path)
            val qTarget = PosixShellEscape.quote(target)
            val statPrimary = "stat -c '%f\\x1f%u\\x1f%g\\x1f%U\\x1f%G\\x1f%s\\x1f%Y\\x1f%C\\x1f%N'"
            val statFallback = "stat -c '%f\\x1f%u\\x1f%g\\x1f%U\\x1f%G\\x1f%s\\x1f%Y\\x1f?\\x1f%N'"
            val cmd = buildString {
                append("d=$qTarget; ")
                append("[ -d \"\$d\" ] || exit 2; ")
                append("for p in \"\$d\"/* \"\$d\"/.*; do ")
                append("b=\${p##*/}; ")
                append("[ \"\$b\" = \".\" ] || [ \"\$b\" = \"..\" ] && continue; ")
                append("[ -e \"\$p\" ] || [ -L \"\$p\" ] || continue; ")
                append("$statPrimary \"\$p\" 2>/dev/null || $statFallback \"\$p\" 2>/dev/null; ")
                append("done; true")
            }
            val result = shell.execute(cmd)
            if (result.exitCode == 2) {
                throw FileNotFoundException("Directory not found: $target")
            }
            if (!result.isSuccess) {
                throw IOException(result.stderr.ifBlank { "Root directory listing failed for $target" })
            }

            result.stdoutLines.mapNotNull { line ->
                val rec = ToyboxStatParser.parseRecord(line) ?: return@mapNotNull null
                if (!includeHidden && rec.name.startsWith(".")) return@mapNotNull null
                toExplorerNode(rec, hasNomedia = false)
            }
        }

    override suspend fun stat(path: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val target = checkPathWithinRoot(path)
        val rec = statRecord(target) ?: return@withContext null
        val hasNomedia = if (rec.kind == ExplorerNodeKind.DIRECTORY) {
            val nmQuoted = PosixShellEscape.quote(ExplorerPathUtils.joinPath(target, ".nomedia"))
            shell.execute("[ -e $nmQuoted ]").isSuccess
        } else {
            false
        }
        toExplorerNode(rec, hasNomedia = hasNomedia)
    }

    override suspend fun openInputStream(path: String): InputStream {
        val target = checkPathWithinRoot(path)
        val rec = statRecord(target) ?: throw FileNotFoundException("File not found: $target")
        if (rec.kind == ExplorerNodeKind.DIRECTORY) {
            throw IOException("Cannot read directory as file stream: $target")
        }
        return shell.openReadStream(target)
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream {
        val target = checkPathWithinRoot(path)
        ensurePathWritable(target)
        val parent = ExplorerPathUtils.parentPath(target, rootPath)
        if (parent != null) {
            val qParent = PosixShellEscape.quote(parent)
            shell.execute("mkdir -p -- $qParent")
        }
        return shell.openWriteStream(target, append)
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val target = checkPathWithinRoot(path)
            val rec = statRecord(target) ?: throw FileNotFoundException("File not found: $target")
            if (rec.kind == ExplorerNodeKind.DIRECTORY) {
                throw IOException("Cannot open directory for random access: $target")
            }
            val totalLength = rec.sizeBytes.coerceAtLeast(0L)
            object : ExplorerRandomAccess {
                private var cursor = 0L
                private var cachedOffset = -1L
                private var cachedWindow = ByteArray(0)
                override val length: Long = totalLength

                override fun seek(position: Long) {
                    require(position >= 0L) { "Negative seek position: $position" }
                    cursor = position
                }

                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                    if (byteCount == 0) return 0
                    if (cursor >= totalLength) return -1
                    val toRead = minOf(byteCount.toLong(), totalLength - cursor).toInt()
                    val windowSize = maxOf(toRead, RANDOM_ACCESS_WINDOW_BYTES)

                    val inCache = cachedOffset >= 0L &&
                        cursor >= cachedOffset &&
                        cursor < cachedOffset + cachedWindow.size
                    if (!inCache) {
                        val readRes = kotlinx.coroutines.runBlocking {
                            shell.readBytesAt(target, cursor, windowSize)
                        }
                        cachedOffset = cursor
                        cachedWindow = readRes
                    }

                    val rel = (cursor - cachedOffset).toInt()
                    val availInCache = (cachedWindow.size - rel).coerceAtLeast(0)
                    if (availInCache <= 0) return -1
                    val copyLen = minOf(toRead, availInCache)
                    System.arraycopy(cachedWindow, rel, buffer, offset, copyLen)
                    cursor += copyLen
                    return copyLen
                }

                override fun close() {
                    cachedWindow = ByteArray(0)
                }
            }
        }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val checkedParent = checkPathWithinRoot(parentPath)
            val cleanName = ExplorerPathUtils.validateSingleName(name)
            val dest = ExplorerPathUtils.joinPath(checkedParent, cleanName)
            ensurePathWritable(dest)
            val qDest = PosixShellEscape.quote(dest)
            val res = shell.execute("mkdir -p -- $qDest")
            if (!res.isSuccess) {
                throw IOException(res.stderr.ifBlank { "Root mkdir failed for $dest" })
            }
            stat(dest) ?: throw IOException("Created folder missing after mkdir: $dest")
        }

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val checked = checkPathWithinRoot(path)
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val parent = ExplorerPathUtils.parentPath(checked, rootPath)
                ?: throw IOException("Cannot rename root directory.")
            val dst = ExplorerPathUtils.joinPath(parent, cleanName)
            ensurePathWritable(checked)
            ensurePathWritable(dst)
            val srcName = checked.substringAfterLast('/')
            if (srcName == cleanName) {
                return@withContext stat(checked) ?: throw FileNotFoundException("Missing $checked")
            }

            val qSrc = PosixShellEscape.quote(checked)
            val qDst = PosixShellEscape.quote(dst)
            val caseOnly = srcName.equals(cleanName, ignoreCase = true)
            val res = if (caseOnly) {
                val tmp = ExplorerPathUtils.joinPath(
                    parent,
                    ".ren_root_${UUID.randomUUID().toString().take(8)}_$cleanName"
                )
                val qTmp = PosixShellEscape.quote(tmp)
                shell.execute("mv -- $qSrc $qTmp && mv -- $qTmp $qDst")
            } else {
                shell.execute("[ ! -e $qDst ] && mv -- $qSrc $qDst")
            }
            if (!res.isSuccess) {
                throw IOException(res.stderr.ifBlank { "Root rename failed for $checked" })
            }
            stat(dst) ?: throw IOException("Renamed target missing: $dst")
        }

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode {
        val checkedParent = checkPathWithinRoot(targetParentPath)
        ensurePathWritable(checkedParent)
        return ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = this,
            targetParentPath = checkedParent,
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val checked = checkPathWithinRoot(path)
            if (ExplorerPathUtils.normalizePath(checked) == ExplorerPathUtils.normalizePath(rootPath)) {
                throw IOException("Cannot delete root filesystem mount directory.")
            }
            ensurePathWritable(checked)
            val qPath = PosixShellEscape.quote(checked)
            val cmd = if (recursive) {
                "rm -rf -- $qPath"
            } else {
                "([ -d $qPath ] && rmdir -- $qPath) || rm -f -- $qPath"
            }
            shell.execute(cmd).isSuccess
        }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        val quotaPath = if (rootPath == "/") "/data" else rootPath
        val qPath = PosixShellEscape.quote(quotaPath)
        val res = shell.execute("df -k $qPath 2>/dev/null | tail -n 1")
        if (!res.isSuccess) return@withContext null
        val tokens = res.stdoutLines.lastOrNull()?.trim()?.split(Regex("\\s+")).orEmpty()
        // Typical df -k output: Filesystem 1K-blocks Used Available Use% Mounted
        if (tokens.size < 4) return@withContext null
        val totalKb = tokens[1].toLongOrNull() ?: return@withContext null
        val usedKb = tokens[2].toLongOrNull() ?: return@withContext null
        val availKb = tokens[3].toLongOrNull() ?: return@withContext null
        if (totalKb <= 0L) return@withContext null
        ExplorerStorageQuota(
            totalBytes = totalKb * 1024L,
            usedBytes = usedKb * 1024L,
            availableBytes = availKb * 1024L
        )
    }

    override suspend fun inspectPosixDetails(path: String): PosixFileDetails =
        withContext(Dispatchers.IO) {
            val checked = checkPathWithinRoot(path)
            val rec = statRecord(checked) ?: throw FileNotFoundException("Entry not found: $checked")
            val mounts = readProcMounts()
            val safety = SystemPartitionSafeguard.evaluatePath(checked, mounts)
            PosixFileDetails(
                path = rec.path,
                kind = rec.kind,
                mode = PosixMode.fromOctalInt(rec.modeRaw),
                uid = rec.uid,
                gid = rec.gid,
                ownerName = rec.ownerName,
                groupName = rec.groupName,
                selinuxContext = rec.selinuxContext,
                mountPoint = safety.mountPoint,
                fsType = safety.fsType,
                isReadOnlyPartition = safety.isReadOnly,
                readOnlyReason = safety.reason,
                readOnlyReasonUiText = safety.reasonUiText,
                symlinkTarget = rec.symlinkTarget
            )
        }

    override suspend fun setPermissions(path: String, mode: PosixMode, recursive: Boolean) {
        withContext(Dispatchers.IO) {
            val checked = checkPathWithinRoot(path)
            SystemPartitionSafeguard.ensureRecursiveChmodAllowed(checked, recursive)
            ensurePathWritable(checked)
            val octal = mode.toOctalString()
            val qPath = PosixShellEscape.quote(checked)
            val cmd = if (recursive) {
                "chmod -R $octal -- $qPath"
            } else {
                "chmod $octal -- $qPath"
            }
            val res = shell.execute(cmd)
            if (!res.isSuccess) {
                throw IOException(res.stderr.ifBlank { "chmod $octal failed for $checked" })
            }
        }
    }

    suspend fun isMountPointWritable(path: String): Boolean = withContext(Dispatchers.IO) {
        val checked = checkPathWithinRoot(path)
        val mounts = readProcMounts()
        val match = findBestMountEntry(checked, mounts) ?: return@withContext false
        !match.isReadOnlyOption
    }

    suspend fun remountPartition(path: String, writable: Boolean): String = withContext(Dispatchers.IO) {
        val checked = checkPathWithinRoot(path)
        val mounts = readProcMounts()
        val entry = findBestMountEntry(checked, mounts)
            ?: throw IOException("Could not determine mount point for $checked")
        val mp = entry.mountPoint
        val fsLower = entry.fsType.lowercase()
        if (mp == "/proc" || mp.startsWith("/proc/") ||
            mp == "/sys" || mp.startsWith("/sys/") ||
            mp == "/dev" || mp.startsWith("/dev/")
        ) {
            throw IOException("Refused remount of virtual kernel filesystem $mp ($fsLower).")
        }
        if (writable && (fsLower == "erofs" || fsLower == "squashfs" || (fsLower == "overlay" && entry.isReadOnlyOption))) {
            throw IOException("Partition $mp uses immutable filesystem ($fsLower) and cannot be remounted R/W.")
        }
        val modeArg = if (writable) "remount,rw" else "remount,ro"
        val qMp = PosixShellEscape.quote(mp)
        val res = shell.execute("mount -o $modeArg $qMp")
        if (!res.isSuccess) {
            throw IOException(res.stderr.ifBlank { "mount -o $modeArg $mp failed (exit ${res.exitCode})" })
        }
        mp
    }

    private fun findBestMountEntry(path: String, mounts: List<ProcMountEntry>): ProcMountEntry? {
        val norm = ExplorerPathUtils.normalizePath(path)
        return mounts
            .filter { entry ->
                val mp = entry.mountPoint.trimEnd('/').ifEmpty { "/" }
                norm == mp || mp == "/" || norm.startsWith("$mp/")
            }
            .maxByOrNull { it.mountPoint.length }
    }

    private suspend fun statRecord(target: String): StatEntryRecord? {
        val qTarget = PosixShellEscape.quote(target)
        val cmd = "stat -c '%f\\x1f%u\\x1f%g\\x1f%U\\x1f%G\\x1f%s\\x1f%Y\\x1f%C\\x1f%N' $qTarget 2>/dev/null " +
            "|| stat -c '%f\\x1f%u\\x1f%g\\x1f%U\\x1f%G\\x1f%s\\x1f%Y\\x1f?\\x1f%N' $qTarget 2>/dev/null"
        val res = shell.execute(cmd)
        if (!res.isSuccess) return null
        val firstLine = res.stdoutLines.firstOrNull { it.isNotBlank() } ?: return null
        return ToyboxStatParser.parseRecord(firstLine, fallbackPath = target)
    }

    private suspend fun readProcMounts(): List<ProcMountEntry> {
        val res = shell.execute("cat /proc/mounts 2>/dev/null")
        if (!res.isSuccess) return emptyList()
        return SystemPartitionSafeguard.parseProcMounts(res.stdoutText)
    }

    private suspend fun ensurePathWritable(path: String) {
        val mounts = readProcMounts()
        SystemPartitionSafeguard.ensureWritable(path, mounts)
    }

    private fun checkPathWithinRoot(rawPath: String): String {
        val normPath = ExplorerPathUtils.normalizePath(rawPath)
        val normRoot = ExplorerPathUtils.normalizePath(rootPath)
        require(ExplorerPathUtils.isSameOrDescendantPath(normRoot, normPath)) {
            "Path escapes Root mount boundary: $rawPath"
        }
        return normPath
    }

    private fun toExplorerNode(rec: StatEntryRecord, hasNomedia: Boolean): ExplorerNode {
        val isDir = rec.kind == ExplorerNodeKind.DIRECTORY
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(rec.name, isDir)
        val mode = PosixMode.fromOctalInt(rec.modeRaw)
        val permStr = "${mode.toOctalString()} (${mode.toSymbolicString(rec.kind)})"
        val uriStr = if (rec.path.startsWith("/")) "file://${rec.path}" else "file:///${rec.path}"
        return ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = rec.path,
            name = rec.name,
            kind = rec.kind,
            sizeBytes = rec.sizeBytes,
            lastModifiedMs = rec.lastModifiedMs,
            mimeType = ExplorerPathUtils.guessMimeType(rec.name, isDir),
            extension = ext,
            uriString = uriStr,
            isHidden = rec.name.startsWith(".") && rec.name != "/",
            hasNomediaSentinel = hasNomedia,
            isReadable = mode.ownerRead || mode.groupRead || mode.otherRead,
            isWritable = mode.ownerWrite || mode.groupWrite || mode.otherWrite,
            childCountHint = null,
            permissionsLabel = permStr,
            ownerGroupLabel = "${rec.ownerName}:${rec.groupName}",
            modeOctal = mode.toOctalInt(),
            symlinkTarget = rec.symlinkTarget
        )
    }

    companion object {
        private const val RANDOM_ACCESS_WINDOW_BYTES = 64 * 1024
    }
}
