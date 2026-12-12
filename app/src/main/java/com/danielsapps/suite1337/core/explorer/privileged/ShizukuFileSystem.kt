package com.danielsapps.suite1337.core.explorer.privileged

import android.os.ParcelFileDescriptor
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
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * [ExplorerFileSystem] backed by Shizuku's Binder `UserService` (`ADB` / shell privileges)
 * for `/Android/data`, `/Android/obb`, and shared storage without requiring root.
 */
class ShizukuFileSystem(
    override val mountId: String,
    override val displayName: String,
    override val rootPath: String,
    private val gateway: ShizukuGateway
) : ExplorerFileSystem, PrivilegedFileOperations {

    override val providerType: ExplorerProviderType = ExplorerProviderType.SHIZUKU

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> {
        val checked = checkPathWithinRoot(path)
        return gateway.listDirectory(checked, includeHidden).map(::toExplorerNode)
    }

    override suspend fun stat(path: String): ExplorerNode? {
        val checked = checkPathWithinRoot(path)
        return gateway.stat(checked)?.let(::toExplorerNode)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val checked = checkPathWithinRoot(path)
        val pfd = gateway.openReadFd(checked)
        ParcelFileDescriptor.AutoCloseInputStream(pfd)
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        val checked = checkPathWithinRoot(path)
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(checked, mounts)
        val pfd = gateway.openWriteFd(checked, append)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd)
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val checked = checkPathWithinRoot(path)
            val node = stat(checked) ?: throw FileNotFoundException("File not found: $checked")
            if (node.isDirectory) {
                throw IOException("Cannot open directory for random access: $checked")
            }
            val pfd = gateway.openReadFd(checked)
            val fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            val channel: FileChannel = fis.channel
            val totalLen = runCatching { channel.size() }.getOrDefault(node.sizeBytes)

            object : ExplorerRandomAccess {
                private var cursor = 0L
                override val length: Long = totalLen

                override fun seek(position: Long) {
                    require(position >= 0L) { "Negative seek position: $position" }
                    cursor = position
                }

                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                    if (byteCount == 0) return 0
                    val buf = ByteBuffer.wrap(buffer, offset, byteCount)
                    val read = channel.read(buf, cursor)
                    if (read > 0) cursor += read
                    return read
                }

                override fun close() {
                    runCatching { channel.close() }
                    runCatching { fis.close() }
                }
            }
        }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode {
        val checkedParent = checkPathWithinRoot(parentPath)
        val cleanName = ExplorerPathUtils.validateSingleName(name)
        val targetPath = ExplorerPathUtils.joinPath(checkedParent, cleanName)
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(targetPath, mounts)
        return toExplorerNode(gateway.createDirectory(checkedParent, cleanName))
    }

    override suspend fun rename(path: String, newName: String): ExplorerNode {
        val checked = checkPathWithinRoot(path)
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(checked, mounts)
        val parent = ExplorerPathUtils.parentPath(checked, rootPath)
        if (parent != null) {
            SystemPartitionSafeguard.ensureWritable(ExplorerPathUtils.joinPath(parent, cleanName), mounts)
        }
        return toExplorerNode(gateway.rename(checked, cleanName))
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
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(checkedParent, mounts)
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

    override suspend fun delete(path: String, recursive: Boolean): Boolean {
        val checked = checkPathWithinRoot(path)
        if (ExplorerPathUtils.normalizePath(checked) == ExplorerPathUtils.normalizePath(rootPath)) {
            throw IOException("Cannot delete storage root directory.")
        }
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(checked, mounts)
        return gateway.delete(checked, recursive)
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val pair = runCatching { gateway.getStatFs(rootPath) }.getOrNull() ?: return null
        val (total, avail) = pair
        if (total <= 0L) return null
        return ExplorerStorageQuota(
            totalBytes = total,
            usedBytes = (total - avail).coerceAtLeast(0L),
            availableBytes = avail.coerceAtLeast(0L)
        )
    }

    override suspend fun inspectPosixDetails(path: String): PosixFileDetails {
        val checked = checkPathWithinRoot(path)
        val remote = gateway.inspectPosix(checked)
            ?: throw FileNotFoundException("Entry not found: $checked")
        val mounts = gateway.readProcMounts()
        val safety = SystemPartitionSafeguard.evaluatePath(checked, mounts)
        return PosixFileDetails(
            path = remote.path,
            kind = remote.kind,
            mode = PosixMode.fromOctalInt(remote.modeRaw),
            uid = remote.uid,
            gid = remote.gid,
            ownerName = remote.ownerName,
            groupName = remote.groupName,
            selinuxContext = null,
            mountPoint = safety.mountPoint,
            fsType = safety.fsType,
            isReadOnlyPartition = safety.isReadOnly,
            readOnlyReason = safety.reason,
            readOnlyReasonUiText = safety.reasonUiText,
            symlinkTarget = remote.symlinkTarget
        )
    }

    override suspend fun setPermissions(path: String, mode: PosixMode, recursive: Boolean) {
        val checked = checkPathWithinRoot(path)
        SystemPartitionSafeguard.ensureRecursiveChmodAllowed(checked, recursive)
        val mounts = gateway.readProcMounts()
        SystemPartitionSafeguard.ensureWritable(checked, mounts)
        val ok = gateway.chmod(checked, mode.toOctalInt(), recursive)
        if (!ok) {
            throw IOException("chmod failed on $checked (requires higher privileges or mutable filesystem).")
        }
    }

    private fun checkPathWithinRoot(rawPath: String): String {
        val normPath = ExplorerPathUtils.normalizePath(rawPath)
        val normRoot = ExplorerPathUtils.normalizePath(rootPath)
        require(ExplorerPathUtils.isSameOrDescendantPath(normRoot, normPath)) {
            "Path escapes Shizuku mount root: $rawPath"
        }
        return normPath
    }

    private fun toExplorerNode(entry: ShizukuRemoteEntry): ExplorerNode {
        val isDir = entry.kind == ExplorerNodeKind.DIRECTORY
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(entry.name, isDir)
        val uriStr = if (entry.path.startsWith("/")) "file://${entry.path}" else "file:///${entry.path}"
        return ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = entry.path,
            name = entry.name,
            kind = entry.kind,
            sizeBytes = entry.sizeBytes,
            lastModifiedMs = entry.lastModifiedMs,
            mimeType = ExplorerPathUtils.guessMimeType(entry.name, isDir),
            extension = ext,
            uriString = uriStr,
            isHidden = entry.name.startsWith("."),
            hasNomediaSentinel = entry.hasNomedia,
            isReadable = entry.isReadable,
            isWritable = entry.isWritable,
            childCountHint = entry.childCountHint,
            permissionsLabel = entry.permissionsLabel,
            ownerGroupLabel = entry.ownerGroupLabel,
            modeOctal = entry.modeOctal,
            symlinkTarget = entry.symlinkTarget
        )
    }
}
