package com.danielsapps.suite1337.core.explorer.fs

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import com.danielsapps.suite1337.core.explorer.privileged.AndroidUidResolver
import com.danielsapps.suite1337.core.explorer.privileged.PosixFileDetails
import com.danielsapps.suite1337.core.explorer.privileged.PosixMode
import com.danielsapps.suite1337.core.explorer.privileged.PrivilegedFileOperations
import com.danielsapps.suite1337.core.explorer.privileged.SystemPartitionSafeguard
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Direct `java.io.File` / NIO implementation of [ExplorerFileSystem] covering primary
 * internal shared storage and readable secondary volumes, honoring optional opt-in
 * `MANAGE_EXTERNAL_STORAGE` when granted by the user without forcing permission prompts.
 */
class LocalDirectFileSystem(
    override val mountId: String,
    override val displayName: String,
    private val rootDir: File,
    private val enforceRootBoundary: Boolean = true
) : ExplorerFileSystem, PrivilegedFileOperations {

    override val providerType: ExplorerProviderType = ExplorerProviderType.LOCAL_DIRECT

    private val canonicalRoot: File by lazy {
        runCatching { rootDir.canonicalFile }.getOrElse { rootDir.absoluteFile }
    }

    override val rootPath: String
        get() = ExplorerPathUtils.normalizePath(canonicalRoot.absolutePath)

    /**
     * Returns `false` if [path] is an existing directory whose listing is blocked (`listFiles() == null`)
     * by Scoped Storage restrictions (e.g., `Android/data` without All-Files Access or SAF).
     */
    fun isDirectoryListingPermitted(path: String): Boolean {
        val dir = resolveCheckedFile(path)
        if (!dir.exists() || !dir.isDirectory) return true
        return runCatching { dir.listFiles() != null }.getOrDefault(false)
    }

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean
    ): List<ExplorerNode> = listDirectory(path, includeHidden, onScanProgress = null)

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> = withContext(Dispatchers.IO) {
        val dir = resolveCheckedFile(path)
        if (!dir.exists()) {
            throw FileNotFoundException("Directory not found: ${dir.absolutePath}")
        }
        if (!dir.isDirectory) {
            throw IOException("Not a directory: ${dir.absolutePath}")
        }
        val throttler = ExplorerScanProgressThrottler(onScanProgress)
        val hintsBuilder = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.collectHintsBuilder()
        val sharedParentPath = ExplorerPathUtils.normalizePath(dir.absolutePath)
        val sharedParentUri = ExplorerEntry.buildParentUri(providerType, mountId, sharedParentPath)
        val result = ArrayList<ExplorerNode>(256)
        var hasNomedia = false
        var scanned = 0
        try {
            Files.newDirectoryStream(dir.toPath()).use { stream ->
                for (entryPath in stream) {
                    if ((++scanned and 0xFF) == 0) coroutineContext.ensureActive()
                    val childName = entryPath.fileName?.toString().orEmpty()
                    if (childName.isEmpty()) continue
                    hintsBuilder.observe(childName)
                    if (childName.equals(".nomedia", ignoreCase = true)) hasNomedia = true
                    val hidden = childName.startsWith(".")
                    if (com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(childName, includeHidden, hidden)) {
                        continue
                    }
                    result.add(toListedEntry(entryPath, childName, sharedParentPath, sharedParentUri, hidden))
                    throttler.onItemDiscovered(result.size)
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            throw IOException("Permission denied listing ${dir.name} (enable All-Files Access or mount via SAF).")
        } catch (_: java.nio.file.AccessDeniedException) {
            throw IOException("Permission denied listing ${dir.name} (enable All-Files Access or mount via SAF).")
        } catch (ioe: IOException) {
            if (!isDirectoryListingPermitted(path)) {
                throw IOException("Permission denied listing ${dir.name} (enable All-Files Access or mount via SAF).", ioe)
            }
            throw ioe
        }
        if (hasNomedia) {
            for (i in result.indices) {
                val n = result[i]
                if (!n.isDirectory) result[i] = n.withNomediaSentinel(true)
            }
        }
        throttler.flushFinal(result.size)
        com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry.record(
            mountId = mountId,
            folderPath = sharedParentPath,
            hints = hintsBuilder.build()
        )
        result
    }

    override suspend fun stat(path: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val file = resolveCheckedFile(path)
        if (!file.exists() && !Files.isSymbolicLink(file.toPath())) return@withContext null
        toNode(file)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val file = resolveCheckedFile(path)
        if (!file.exists() || file.isDirectory) {
            throw FileNotFoundException("Cannot open file for reading: ${file.absolutePath}")
        }
        FileInputStream(file)
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        val file = resolveCheckedFile(path)
        if (file.exists() && file.isDirectory) {
            throw IOException("Cannot open directory for writing: ${file.absolutePath}")
        }
        file.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        FileOutputStream(file, append)
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val file = resolveCheckedFile(path)
            if (!file.exists() || file.isDirectory) {
                throw FileNotFoundException("Cannot open random access file: ${file.absolutePath}")
            }
            val raf = RandomAccessFile(file, "r")
            object : ExplorerRandomAccess {
                override val length: Long = runCatching { raf.length() }.getOrDefault(file.length())
                override fun seek(position: Long) = raf.seek(position)
                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                    raf.read(buffer, offset, byteCount)

                override fun close() = raf.close()
            }
        }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val cleanName = ExplorerPathUtils.validateSingleName(name)
            val parent = resolveCheckedFile(parentPath)
            if (!parent.exists() || !parent.isDirectory) {
                throw IOException("Parent directory does not exist: ${parent.absolutePath}")
            }
            val target = resolveCheckedChild(parent, cleanName)
            if (target.exists()) {
                if (target.isDirectory) return@withContext toNode(target)
                throw IOException("A file named '$cleanName' already exists.")
            }
            if (!target.mkdir()) {
                throw IOException("Failed to create folder '$cleanName'.")
            }
            toNode(target)
        }

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val src = resolveCheckedFile(path)
            if (!src.exists()) {
                throw FileNotFoundException("Cannot rename missing entry: ${src.absolutePath}")
            }
            val parent = src.parentFile
                ?: throw IOException("Root directory cannot be renamed.")
            if (src.name == cleanName) {
                return@withContext toNode(src)
            }

            if (src.isFile) {
                val renamedFile = BatchRenameDateFixer.renameLocalFileSafely(src, cleanName)
                return@withContext toNode(renamedFile)
            }

            // Directory rename (including safe two-step case-only rename on FUSE/VFAT)
            val dst = resolveCheckedChild(parent, cleanName)
            val isCaseOnly = src.name.equals(cleanName, ignoreCase = true)
            if (!isCaseOnly && dst.exists()) {
                throw IOException("Target folder already exists: $cleanName")
            }

            if (isCaseOnly) {
                val tempSibling = File(parent, ".ren_dir_${UUID.randomUUID().toString().take(8)}_$cleanName")
                Files.move(src.toPath(), tempSibling.toPath())
                try {
                    Files.move(tempSibling.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (t: Throwable) {
                    runCatching { Files.move(tempSibling.toPath(), src.toPath()) }
                    throw t
                }
            } else {
                Files.move(src.toPath(), dst.toPath())
            }
            toNode(dst)
        }

    override suspend fun moveOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcLocal = sourceFs as? LocalDirectFileSystem ?: return@withContext null
        val srcFile = srcLocal.resolveCheckedFile(sourcePath)
        if (!srcFile.exists()) return@withContext null
        val sameAsRoot = runCatching { srcFile.canonicalPath == srcLocal.canonicalRoot.canonicalPath }
            .getOrDefault(false)
        if (sameAsRoot) return@withContext null
        val targetParentDir = resolveCheckedFile(targetParentPath)
        if (!targetParentDir.exists() || !targetParentDir.isDirectory) return@withContext null
        val cleanName = ExplorerPathUtils.validateSingleName(targetName ?: srcFile.name)
        val dstFile = resolveCheckedChild(targetParentDir, cleanName)
        val sameCanonical = runCatching { srcFile.canonicalPath == dstFile.canonicalPath }
            .getOrDefault(srcFile.absolutePath == dstFile.absolutePath)
        if (sameCanonical) return@withContext toNode(srcFile)
        val normSrc = ExplorerPathUtils.normalizePath(srcFile.absolutePath)
        val normDst = ExplorerPathUtils.normalizePath(dstFile.absolutePath)
        if (srcFile.isDirectory && ExplorerPathUtils.isSameOrDescendantPath(normSrc, normDst)) {
            return@withContext null
        }
        if (dstFile.exists() && (!overwrite || dstFile.isDirectory != srcFile.isDirectory)) {
            return@withContext null
        }
        val moved = com.danielsapps.suite1337.core.explorer.ExplorerBatchTransferEngine
            .tryMoveLocalSameVolume(srcFile, dstFile, overwrite)
        if (moved) toNode(dstFile) else null
    }

    override suspend fun moveOnServerWithStats(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean?,
        sourceSizeBytesHint: Long,
        onProgress: ServerTransferProgressCallback?
    ): ServerTransferResult = withContext(Dispatchers.IO) {
        val srcLocal = sourceFs as? LocalDirectFileSystem ?: return@withContext ServerTransferResult.UNSUPPORTED
        val srcFile = srcLocal.resolveCheckedFile(sourcePath)
        if (!srcFile.exists()) return@withContext ServerTransferResult.UNSUPPORTED
        val preIsDir = sourceIsDirectory ?: srcFile.isDirectory
        val preSize = if (preIsDir) 0L else maxOf(srcFile.length().coerceAtLeast(0L), sourceSizeBytesHint)
        val node = moveOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite)
            ?: return@withContext ServerTransferResult.UNSUPPORTED
        if (!node.isDirectory) {
            onProgress?.invoke(1, 0, preSize, node.name)
            return@withContext ServerTransferResult(node, ServerTransferStats(true, 1, 0, preSize))
        }
        val dstDir = resolveCheckedFile(node.path)
        val deadlineMs = (System.nanoTime() / 1_000_000L) + 400L
        var filesCount = 0; var bytesCount = 0L; var truncated = false
        val stack = ArrayDeque<File>().apply { addLast(dstDir) }
        while (stack.isNotEmpty()) {
            if ((System.nanoTime() / 1_000_000L) >= deadlineMs) { truncated = true; break }
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            var seen = 0
            for (ch in children) {
                if (ch.isDirectory) stack.addLast(ch) else { filesCount++; bytesCount += ch.length().coerceAtLeast(0L) }
                if ((++seen and 63) == 0 && (System.nanoTime() / 1_000_000L) >= deadlineMs) { truncated = true; break }
            }
            if (truncated) break
        }
        onProgress?.invoke(filesCount, 1, bytesCount, node.name)
        ServerTransferResult(node, ServerTransferStats(true, filesCount, 1, bytesCount, truncated))
    }

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode = withContext(Dispatchers.IO) {
        if (move) {
            moveOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite)?.let {
                return@withContext it
            }
        }
        val sourceNode = sourceFs.stat(sourcePath)
            ?: throw FileNotFoundException("Source does not exist: $sourcePath")
        val targetParentDir = resolveCheckedFile(targetParentPath)
        if (!targetParentDir.exists() || !targetParentDir.isDirectory) {
            throw IOException("Destination folder does not exist: ${targetParentDir.absolutePath}")
        }

        // Fast verified local staging for single files (atomic .part sibling -> move)
        if (!sourceNode.isDirectory) {
            val cleanName = ExplorerPathUtils.validateSingleName(targetName ?: sourceNode.name)
            val dstFile = resolveCheckedChild(targetParentDir, cleanName)
            if (sourceFs.mountId == mountId) {
                val srcFile = resolveCheckedFile(sourceNode.path)
                val sameCanonical = runCatching { srcFile.canonicalPath == dstFile.canonicalPath }
                    .getOrDefault(srcFile.absolutePath == dstFile.absolutePath)
                if (sameCanonical) {
                    return@withContext toNode(srcFile)
                }
            }
            if (dstFile.exists()) {
                if (!overwrite) {
                    throw IOException("Destination already exists: $cleanName")
                }
                if (dstFile.isDirectory) {
                    throw IOException("Cannot overwrite folder '$cleanName' with a file.")
                }
            }

            val totalBytes = sourceNode.sizeBytes.coerceAtLeast(0L)
            val tempSibling = File(
                targetParentDir,
                ".copy_${UUID.randomUUID().toString().take(8)}_$cleanName.part"
            )
            var bytesCopied = 0L
            try {
                if (sourceFs is LocalDirectFileSystem) {
                    val srcFile = sourceFs.resolveCheckedFile(sourceNode.path)
                    bytesCopied = com.danielsapps.suite1337.core.explorer.ExplorerBatchTransferEngine.copyLocalNioChunked(
                        srcFile = srcFile,
                        tempPartFile = tempSibling,
                        checkActive = {
                            if (coroutineContext[kotlinx.coroutines.Job]?.isActive == false) {
                                throw kotlinx.coroutines.CancellationException("Local NIO copy cancelled")
                            }
                        },
                        onProgress = onProgress
                    )
                } else if (sourceFs is com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem) {
                    FileOutputStream(tempSibling).use { output ->
                        bytesCopied = sourceFs.client.downloadPipelinedToStream(
                            virtualPath = sourceNode.path,
                            output = output,
                            offsetBytes = 0L,
                            isCancelled = { coroutineContext[kotlinx.coroutines.Job]?.isActive == false },
                            onProgress = { copied, total -> onProgress(copied, total) }
                        )
                    }
                } else {
                    sourceFs.openInputStream(sourceNode.path).use { input ->
                        FileOutputStream(tempSibling).use { output ->
                            bytesCopied = ExplorerStreamTransfer.copyStreamDoubleBuffered(
                                input = input,
                                output = output
                            ) { delta ->
                                bytesCopied += delta
                                onProgress(bytesCopied, totalBytes)
                            }
                        }
                    }
                }
                if (sourceNode.sizeBytes > 0L && bytesCopied != sourceNode.sizeBytes) {
                    throw IOException(
                        "Verified copy failed for ${sourceNode.name}: wrote $bytesCopied of ${sourceNode.sizeBytes} bytes."
                    )
                }
                if (sourceNode.lastModifiedMs > 0L) {
                    tempSibling.setLastModified(sourceNode.lastModifiedMs)
                }
                if (overwrite && dstFile.exists()) {
                    Files.move(tempSibling.toPath(), dstFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(tempSibling.toPath(), dstFile.toPath())
                }
                if (sourceNode.lastModifiedMs > 0L) {
                    dstFile.setLastModified(sourceNode.lastModifiedMs)
                }
            } catch (t: Throwable) {
                runCatching { tempSibling.delete() }
                throw t
            }

            if (move) {
                if (!sourceFs.delete(sourceNode.path, recursive = false)) {
                    throw IOException("Copied ${sourceNode.name}, but failed to delete original.")
                }
            }
            return@withContext toNode(dstFile)
        }

        ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = this@LocalDirectFileSystem,
            targetParentPath = ExplorerPathUtils.normalizePath(targetParentDir.absolutePath),
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val target = resolveCheckedFile(path)
            val sameAsRoot = runCatching { target.canonicalPath == canonicalRoot.canonicalPath }
                .getOrDefault(false)
            if (sameAsRoot) {
                throw IOException("Cannot delete storage root directory.")
            }
            val isSymlink = Files.isSymbolicLink(target.toPath())
            if (!target.exists() && !isSymlink) return@withContext false

            if (target.isDirectory && !isSymlink) {
                val children = target.listFiles().orEmpty()
                if (!recursive && children.isNotEmpty()) {
                    return@withContext false
                }
                for (child in children) {
                    coroutineContext.ensureActive()
                    deleteFileTreeSafe(child)
                }
            }
            target.delete()
        }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        val statFsResult = runCatching {
            val stat = StatFs(canonicalRoot.absolutePath)
            val total = stat.totalBytes
            val avail = stat.availableBytes
            if (total > 0L) {
                ExplorerStorageQuota(
                    totalBytes = total,
                    usedBytes = (total - avail).coerceAtLeast(0L),
                    availableBytes = avail.coerceAtLeast(0L)
                )
            } else {
                null
            }
        }.getOrNull()
        if (statFsResult != null) return@withContext statFsResult

        val total = canonicalRoot.totalSpace
        if (total <= 0L) return@withContext null
        val avail = canonicalRoot.usableSpace.coerceAtLeast(0L)
        ExplorerStorageQuota(
            totalBytes = total,
            usedBytes = (total - avail).coerceAtLeast(0L),
            availableBytes = avail
        )
    }

    override suspend fun inspectPosixDetails(path: String): PosixFileDetails =
        withContext(Dispatchers.IO) {
            val file = resolveCheckedFile(path)
            val isSymlink = Files.isSymbolicLink(file.toPath())
            val osStat = runCatching { Os.lstat(file.absolutePath) }.getOrNull()
            val kind = when {
                osStat != null && OsConstants.S_ISLNK(osStat.st_mode) -> ExplorerNodeKind.SYMLINK
                osStat != null && OsConstants.S_ISDIR(osStat.st_mode) -> ExplorerNodeKind.DIRECTORY
                isSymlink -> ExplorerNodeKind.SYMLINK
                file.isDirectory -> ExplorerNodeKind.DIRECTORY
                else -> ExplorerNodeKind.FILE
            }
            val mode = if (osStat != null) {
                PosixMode.fromOctalInt(osStat.st_mode)
            } else {
                PosixMode(
                    ownerRead = file.canRead(),
                    ownerWrite = file.canWrite(),
                    ownerExecute = file.canExecute(),
                    groupRead = file.canRead(),
                    groupWrite = false,
                    groupExecute = file.canExecute(),
                    otherRead = false,
                    otherWrite = false,
                    otherExecute = false
                )
            }
            val uid = osStat?.st_uid ?: 0
            val gid = osStat?.st_gid ?: 0
            val symlinkTarget = if (kind == ExplorerNodeKind.SYMLINK) {
                runCatching { Os.readlink(file.absolutePath) }.getOrNull()
                    ?: runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
            } else {
                null
            }
            val normalizedPath = ExplorerPathUtils.normalizePath(file.absolutePath)
            val mounts = runCatching {
                SystemPartitionSafeguard.parseProcMounts(File("/proc/mounts").readText())
            }.getOrDefault(emptyList())
            val safety = SystemPartitionSafeguard.evaluatePath(normalizedPath, mounts)

            PosixFileDetails(
                path = normalizedPath,
                kind = kind,
                mode = mode,
                uid = uid,
                gid = gid,
                ownerName = AndroidUidResolver.resolveName(uid),
                groupName = AndroidUidResolver.resolveName(gid),
                selinuxContext = null,
                mountPoint = safety.mountPoint,
                fsType = safety.fsType,
                isReadOnlyPartition = safety.isReadOnly,
                readOnlyReason = safety.reason,
                symlinkTarget = symlinkTarget
            )
        }

    override suspend fun setPermissions(path: String, mode: PosixMode, recursive: Boolean) {
        withContext(Dispatchers.IO) {
            val file = resolveCheckedFile(path)
            val normalizedPath = ExplorerPathUtils.normalizePath(file.absolutePath)
            SystemPartitionSafeguard.ensureRecursiveChmodAllowed(normalizedPath, recursive)
            val mounts = runCatching {
                SystemPartitionSafeguard.parseProcMounts(File("/proc/mounts").readText())
            }.getOrDefault(emptyList())
            SystemPartitionSafeguard.ensureWritable(normalizedPath, mounts)
            val modeBits = mode.toOctalInt()
            if (!recursive) {
                Os.chmod(file.absolutePath, modeBits)
            } else {
                chmodLocalTree(file, modeBits)
            }
        }
    }

    private fun chmodLocalTree(target: File, modeBits: Int) {
        if (Files.isSymbolicLink(target.toPath())) return
        Os.chmod(target.absolutePath, modeBits)
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                chmodLocalTree(child, modeBits)
            }
        }
    }

    private fun deleteFileTreeSafe(file: File): Boolean {
        val isSymlink = Files.isSymbolicLink(file.toPath())
        if (file.isDirectory && !isSymlink) {
            file.listFiles()?.forEach { child ->
                deleteFileTreeSafe(child)
            }
        }
        return file.delete()
    }

    fun resolvePhysicalFile(rawPath: String): File = resolveCheckedFile(rawPath)

    private fun resolveCheckedFile(rawPath: String): File {
        val normalized = ExplorerPathUtils.normalizePath(rawPath)
        val candidate = File(normalized)
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrElse { candidate.absoluteFile }
        if (enforceRootBoundary) {
            val rootStr = canonicalRoot.path
            val candStr = canonicalCandidate.path
            val same = candStr == rootStr
            val inside = candStr.startsWith(
                if (rootStr.endsWith(File.separator)) rootStr else "$rootStr${File.separator}"
            )
            require(same || inside) {
                "Path escapes mount boundary: $rawPath"
            }
        }
        return canonicalCandidate
    }

    private fun resolveCheckedChild(parentDir: File, childName: String): File {
        val clean = ExplorerPathUtils.validateSingleName(childName)
        val candidate = File(parentDir, clean)
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrElse { candidate.absoluteFile }
        val parentPath = runCatching { parentDir.canonicalPath }.getOrElse { parentDir.absolutePath }
        val childParentPath = canonicalCandidate.parentFile?.path
        require(childParentPath == parentPath) {
            "Child escapes parent directory: $childName"
        }
        return canonicalCandidate
    }

    private fun toListedEntry(
        entryPath: java.nio.file.Path,
        childName: String,
        sharedParentPath: String,
        sharedParentUri: String,
        isHidden: Boolean
    ): ExplorerEntry {
        val osStat = if (OS_LSTAT_AVAILABLE) {
            runCatching { Os.lstat(entryPath.toString()) }.getOrNull()
        } else null
        if (osStat != null) {
            val mode = osStat.st_mode
            val isSymlink = OsConstants.S_ISLNK(mode)
            val isDir = OsConstants.S_ISDIR(mode) && !isSymlink
            val size = if (isDir) 0L else osStat.st_size.coerceAtLeast(0L)
            val modMs = (osStat.st_mtime * 1000L).coerceAtLeast(0L)
            val rwxBits = mode and 0xFFF
            val symlinkTarget = if (isSymlink) runCatching { Os.readlink(entryPath.toString()) }.getOrNull() else null
            val hasNomedia = isDir && runCatching { File(entryPath.toFile(), ".nomedia").exists() }.getOrDefault(false)
            return ExplorerEntry.createListed(
                parentUri = sharedParentUri,
                parentPath = sharedParentPath,
                mountId = mountId,
                providerType = providerType,
                name = childName,
                sizeBytes = size,
                modifiedMs = modMs,
                isDirectory = isDir,
                isHidden = isHidden,
                isSymlink = isSymlink,
                rwxModeBits = rwxBits,
                hasNomediaSentinel = hasNomedia,
                symlinkTarget = symlinkTarget
            )
        }
        val attrs = runCatching {
            Files.readAttributes(
                entryPath,
                java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            )
        }.getOrNull()
        val isSymlink = attrs?.isSymbolicLink ?: false
        val isDir = (attrs?.isDirectory ?: false) && !isSymlink
        val size = if (isDir) 0L else (attrs?.size() ?: 0L).coerceAtLeast(0L)
        val modMs = attrs?.lastModifiedTime()?.toMillis()?.coerceAtLeast(0L) ?: 0L
        val symlinkTarget = if (isSymlink) runCatching { Files.readSymbolicLink(entryPath).toString() }.getOrNull() else null
        val hasNomedia = isDir && runCatching { File(entryPath.toFile(), ".nomedia").exists() }.getOrDefault(false)
        return ExplorerEntry.createListed(
            parentUri = sharedParentUri,
            parentPath = sharedParentPath,
            mountId = mountId,
            providerType = providerType,
            name = childName,
            sizeBytes = size,
            modifiedMs = modMs,
            isDirectory = isDir,
            isHidden = isHidden,
            isSymlink = isSymlink,
            rwxModeBits = if (isDir) 0b111_101_000 else 0b110_100_000,
            hasNomediaSentinel = hasNomedia,
            symlinkTarget = symlinkTarget
        )
    }

    private fun toNode(file: File): ExplorerNode {
        val isSymlink = Files.isSymbolicLink(file.toPath())
        val isDir = file.isDirectory && !isSymlink
        val kind = when {
            isSymlink -> ExplorerNodeKind.SYMLINK
            file.isDirectory -> ExplorerNodeKind.DIRECTORY
            else -> ExplorerNodeKind.FILE
        }
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(file.name, isDir)
        val hasNomedia = isDir && runCatching { File(file, ".nomedia").exists() }.getOrDefault(false)
        val lstat = runCatching { Os.lstat(file.absolutePath) }.getOrNull()
        val rawModeOctal = lstat?.let { it.st_mode and 0xFFF }
        val nioAttrs = runCatching {
            java.nio.file.Files.readAttributes(
                file.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            )
        }.getOrNull()
        val nioPosix = runCatching {
            java.nio.file.Files.getPosixFilePermissions(
                file.toPath(),
                java.nio.file.LinkOption.NOFOLLOW_LINKS
            )
        }.getOrNull()
        val perms = when {
            rawModeOctal != null -> PosixMode.fromOctalInt(rawModeOctal).toSymbolicString(kind).substring(1)
            nioPosix != null -> java.nio.file.attribute.PosixFilePermissions.toString(nioPosix)
            else -> buildFallbackNineCharPosix(file, isDir)
        }
        val symlinkTarget = if (isSymlink) {
            runCatching { Os.readlink(file.absolutePath) }.getOrNull()
                ?: runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
        } else null
        val ownerGroup = lstat?.let {
            val u = AndroidUidResolver.resolveName(it.st_uid)
            val g = AndroidUidResolver.resolveName(it.st_gid)
            "$u:$g"
        }
        val allocatedBytes = lstat?.let { (it.st_blocks * 512L).coerceAtLeast(0L) } ?: -1L
        val accessedMs = lstat?.let { (it.st_atime * 1000L).coerceAtLeast(0L) }
            ?: nioAttrs?.lastAccessTime()?.toMillis()?.coerceAtLeast(0L) ?: 0L
        val createdMs = nioAttrs?.creationTime()?.toMillis()?.coerceAtLeast(0L)
            ?: lstat?.let { (it.st_ctime * 1000L).coerceAtLeast(0L) } ?: 0L
        val normalizedPath = ExplorerPathUtils.normalizePath(file.absolutePath)
        val uriStr = if (normalizedPath.startsWith("/")) {
            "file://$normalizedPath"
        } else {
            "file:///$normalizedPath"
        }

        return ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = normalizedPath,
            name = file.name.ifBlank { displayName },
            kind = kind,
            sizeBytes = if (isDir) 0L else file.length().coerceAtLeast(0L),
            lastModifiedMs = file.lastModified().coerceAtLeast(0L),
            mimeType = ExplorerPathUtils.guessMimeType(file.name, isDir),
            extension = ext,
            uriString = uriStr,
            isHidden = file.name.startsWith("."),
            hasNomediaSentinel = hasNomedia,
            isReadable = file.canRead(),
            isWritable = file.canWrite(),
            childCountHint = null,
            permissionsLabel = perms,
            ownerGroupLabel = ownerGroup,
            modeOctal = rawModeOctal,
            symlinkTarget = symlinkTarget,
            createdAtMs = createdMs,
            lastAccessedMs = accessedMs,
            allocatedBytes = allocatedBytes
        )
    }

    private fun buildFallbackNineCharPosix(file: File, isDir: Boolean): String {
        val r = if (file.canRead()) 'r' else '-'
        val w = if (file.canWrite()) 'w' else '-'
        val x = if (isDir || file.canExecute()) 'x' else '-'
        return "$r$w$x$r$w$x---"
    }

    companion object {
        private val OS_LSTAT_AVAILABLE: Boolean = runCatching {
            Os.lstat("/")
            true
        }.getOrDefault(false)

        fun hasAllFilesAccess(): Boolean {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
        }

        fun createAllFilesAccessIntent(packageName: String): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
            }
        }

        fun createFallbackAllFilesAccessIntent(): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            } else {
                Intent(Settings.ACTION_SETTINGS)
            }
        }
    }
}
