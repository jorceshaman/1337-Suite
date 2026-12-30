package com.danielsapps.suite1337.core.remote.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.util.EnumSet
import java.util.UUID
import kotlin.math.min

/**
 * `smbj`-backed [SmbServerCopyMoveOps.SmbDiskShareRenameAdapter] supporting handle-safe directory
 * enumeration, `FILE_ATTRIBUTE_READONLY` clearing, `DELETE | GENERIC_READ` rename opens, and
 * `FSCTL_SRV_COPYCHUNK` -> `.1337part` stream overwrite fallback.
 */
internal class SmbjDiskShareRenameAdapter(
    private val share: DiskShare,
    private val writeChunkSizeBytes: Int = 64 * 1024
) : SmbServerCopyMoveOps.SmbDiskShareRenameAdapter {
    override fun folderExists(path: String): Boolean = share.folderExists(path)
    override fun fileExists(path: String): Boolean = share.fileExists(path)
    override fun mkdir(path: String) { share.mkdir(path) }
    override fun rm(path: String) { share.rm(path) }
    override fun rmdir(path: String, recursive: Boolean) { share.rmdir(path, recursive) }

    override fun openDirectoryForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle {
        val entry = share.openDirectory(
            path,
            EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
        return object : SmbServerCopyMoveOps.SmbRenameHandle {
            override fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean) {
                entry.rename(newShareRelativeBackslashPath, replaceIfExists)
            }
            override fun close() { entry.close() }
        }
    }

    override fun openFileForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle {
        val entry = try {
            share.openFile(
                path,
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_ACCESS_DENIED || e.statusCode == 0xC0000022L) {
                share.openFile(
                    path,
                    EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                )
            } else {
                throw e
            }
        }
        return object : SmbServerCopyMoveOps.SmbRenameHandle {
            override fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean) {
                entry.rename(newShareRelativeBackslashPath, replaceIfExists)
            }
            override fun queryOpenFileSizeOrZero(): Long = runCatching {
                entry.getFileInformation(FileStandardInformation::class.java).endOfFile.coerceAtLeast(0L)
            }.getOrDefault(0L)
            override fun close() { entry.close() }
        }
    }

    override fun queryIsDirectoryOrNull(path: String): Boolean? = runCatching {
        val info = share.getFileInformation(path)
        info.standardInformation.isDirectory ||
            (info.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
    }.getOrNull()

    override fun queryFileSizeOrZero(path: String): Long = runCatching {
        share.getFileInformation(path).standardInformation.endOfFile.coerceAtLeast(0L)
    }.getOrDefault(0L)

    override fun listDirectoryChildren(dirBackslashPath: String): List<SmbServerMergeAndOverwriteOps.SmbDirChildEntry> {
        val out = ArrayList<SmbServerMergeAndOverwriteOps.SmbDirChildEntry>()
        share.openDirectory(
            dirBackslashPath,
            EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE)
        ).use { dir ->
            val iter = dir.iterator(FileIdBothDirectoryInformation::class.java, null)
            while (iter.hasNext()) {
                val child = iter.next() ?: continue
                val name = SmbUriAndHostResolver.sanitizeNdrString(child.fileName)
                if (name.isEmpty() || name == "." || name == "..") continue
                val isDir = (child.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                val modMs = runCatching { child.lastWriteTime?.toEpochMillis() }.getOrNull()?.coerceAtLeast(0L) ?: 0L
                out += SmbServerMergeAndOverwriteOps.SmbDirChildEntry(
                    name = name,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else child.endOfFile.coerceAtLeast(0L),
                    lastModifiedMs = modMs
                )
            }
        }
        return out
    }

    override fun clearReadOnlyAttributeIfSet(path: String): Boolean = runCatching {
        val info = share.getFileInformation(path)
        val b = info.basicInformation
        val roBit = FileAttributes.FILE_ATTRIBUTE_READONLY.value
        if ((b.fileAttributes and roBit) == 0L) return@runCatching false
        val cleaned = (b.fileAttributes and roBit.inv()).let {
            if (it == 0L) FileAttributes.FILE_ATTRIBUTE_NORMAL.value else it
        }
        val updated = FileBasicInformation(
            b.creationTime,
            b.lastAccessTime,
            b.lastWriteTime,
            b.changeTime,
            cleaned
        )
        val setDirect = runCatching {
            share.setFileInformation(path, updated)
            true
        }.getOrDefault(false)
        if (!setDirect) {
            val isDir = info.standardInformation.isDirectory ||
                (b.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            if (isDir) {
                share.openDirectory(
                    path,
                    EnumSet.of(AccessMask.FILE_WRITE_ATTRIBUTES),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                ).use { it.setFileInformation(updated) }
            } else {
                share.openFile(
                    path,
                    EnumSet.of(AccessMask.FILE_WRITE_ATTRIBUTES),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                ).use { it.setFileInformation(updated) }
            }
        }
        true
    }.getOrDefault(false)

    override fun copyOrStreamOverwriteFile(srcPath: String, dstPath: String): Long {
        runCatching { clearReadOnlyAttributeIfSet(dstPath) }
        val chunkCopied = runCatching {
            SmbServerCopyMoveOps.copyFileRemoteChunk(share, srcPath, share, dstPath, overwrite = true)
        }.getOrNull()
        if (chunkCopied != null) return chunkCopied

        val chunkSize = writeChunkSizeBytes.coerceIn(16 * 1024, 64 * 1024)
        val partRel = "$dstPath.1337part_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        var written = 0L
        var srcSize = 0L
        try {
            SmbStreamAndThumbIoOps.openSmbFileForRead(share, srcPath).use { srcFile ->
                srcSize = srcFile.getFileInformation(FileAllInformation::class.java)
                    .standardInformation.endOfFile.coerceAtLeast(0L)
                share.openFile(
                    partRel,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { partFile ->
                    val buf = ByteArray(chunkSize)
                    while (written < srcSize) {
                        val want = min(buf.size.toLong(), srcSize - written).toInt()
                        val n = srcFile.read(buf, written, 0, want)
                        if (n <= 0) break
                        val w = partFile.write(buf, written, 0, n).toInt()
                        if (w <= 0) throw IOException("SMB short write ($w) during overwrite fallback")
                        written += w
                    }
                    partFile.flush()
                }
            }
            if (written != srcSize) {
                throw IOException("SMB overwrite fallback size mismatch: expected $srcSize, got $written")
            }
            runCatching { clearReadOnlyAttributeIfSet(dstPath) }
            val replacedViaRename = runCatching {
                if (share.fileExists(dstPath)) share.rm(dstPath)
                openFileForRename(partRel).use { it.rename(dstPath, false) }
                true
            }.getOrDefault(false)
            if (!replacedViaRename) {
                share.openFile(
                    partRel,
                    EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { partIn ->
                    share.openFile(
                        dstPath,
                        EnumSet.of(AccessMask.GENERIC_WRITE),
                        EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OVERWRITE_IF,
                        EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                    ).use { dstOut ->
                        val buf = ByteArray(chunkSize)
                        var copied = 0L
                        while (copied < written) {
                            val want = min(buf.size.toLong(), written - copied).toInt()
                            val n = partIn.read(buf, copied, 0, want)
                            if (n <= 0) break
                            val w = dstOut.write(buf, copied, 0, n).toInt()
                            if (w <= 0) throw IOException("SMB short write ($w) into target")
                            copied += w
                        }
                        dstOut.flush()
                    }
                }
                runCatching { share.rm(partRel) }
            }
            val finalLen = share.getFileInformation(dstPath).standardInformation.endOfFile.coerceAtLeast(0L)
            if (finalLen != srcSize) {
                throw IOException("SMB final overwrite size mismatch: expected $srcSize, got $finalLen")
            }
            return finalLen
        } catch (t: Throwable) {
            runCatching { if (share.fileExists(partRel)) share.rm(partRel) }
            throw t
        }
    }
}
