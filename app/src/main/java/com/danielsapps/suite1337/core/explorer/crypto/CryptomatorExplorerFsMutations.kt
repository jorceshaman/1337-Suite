package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object CryptomatorExplorerFsMutations {
    suspend fun createDirectory(
        fs: CryptomatorExplorerFileSystem,
        parentPath: String,
        name: String
    ): ExplorerNode = withContext(Dispatchers.IO) {
        fs.requireUnlockedInternal()
        val cleanName = ExplorerPathUtils.validateSingleName(name)
        val normParent = ExplorerPathUtils.normalizePath(parentPath)
        val parentDir = fs.resolveDirectoryInternal(normParent)
            ?: throw IOException("Parent folder missing: $normParent")
        val existing = fs.findEntryInBucketInternal(parentDir, cleanName)
        if (existing != null) {
            if (existing is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry) {
                return@withContext fs.toExplorerNodeInternal(normParent, cleanName, existing)
            }
            throw IOException("A file named '$cleanName' already exists.")
        }

        val parentBucket = fs.ensureBucketExistsInternal(parentDir.dirId)
        val encName = CryptomatorPathCodec.encryptName(
            masterKey = fs.masterKeyInternal,
            parentDirId = parentDir.dirId,
            cleartextName = cleanName,
            shorteningThreshold = fs.vaultConfig.shorteningThreshold
        )
        val entryDirPath = fs.ensureSubdirInternal(parentBucket, encName.storageName)
        if (encName is EncryptedEntryName.Shortened) {
            fs.writeUtf8SmallFileInternal(entryDirPath, CryptomatorPathCodec.SHORTENED_NAME_FILE, encName.fullC9rName)
        }
        val newDirId = UUID.randomUUID().toString()
        fs.writeUtf8SmallFileInternal(entryDirPath, CryptomatorPathCodec.DIR_FILE_NAME, newDirId)
        val newBucket = fs.ensureBucketExistsInternal(newDirId)
        val vPath = if (normParent == "/") "/$cleanName" else "$normParent/$cleanName"
        fs.cacheDirInternal(vPath, CryptomatorExplorerFileSystem.ResolvedDir(newDirId, newBucket))
        ExplorerNode(
            mountId = fs.mountId,
            providerType = ExplorerProviderType.CRYPTOMATOR,
            path = vPath,
            name = cleanName,
            kind = ExplorerNodeKind.DIRECTORY,
            sizeBytes = 0L,
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = "vnd.android.document/directory",
            extension = "",
            uriString = "cryptomator://${fs.mountId}$vPath",
            isHidden = cleanName.startsWith("."),
            isReadable = true,
            isWritable = true,
            isEncrypted = true
        )
    }

    suspend fun rename(
        fs: CryptomatorExplorerFileSystem,
        path: String,
        newName: String
    ): ExplorerNode = withContext(Dispatchers.IO) {
        fs.requireUnlockedInternal()
        val normPath = ExplorerPathUtils.normalizePath(path)
        val (parentPath, oldName) = fs.splitParentAndNameInternal(normPath)
            ?: throw IOException("Cannot rename vault root.")
        val cleanNewName = ExplorerPathUtils.validateSingleName(newName)
        if (cleanNewName == oldName) {
            return@withContext fs.stat(normPath) ?: throw IOException("Entry not found: $normPath")
        }
        val parentDir = fs.resolveDirectoryInternal(parentPath)
            ?: throw IOException("Parent folder missing: $parentPath")
        val existingMatch = fs.findEntryInBucketInternal(parentDir, oldName)
            ?: throw IOException("Entry not found: $normPath")
        if (fs.findEntryInBucketInternal(parentDir, cleanNewName) != null) {
            throw IOException("An entry named '$cleanNewName' already exists.")
        }

        val newEnc = CryptomatorPathCodec.encryptName(
            masterKey = fs.masterKeyInternal,
            parentDirId = parentDir.dirId,
            cleartextName = cleanNewName,
            shorteningThreshold = fs.vaultConfig.shorteningThreshold
        )
        val oldStoragePath = when (existingMatch) {
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry -> existingMatch.physicalPath
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.SymlinkEntry -> existingMatch.physicalPath
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry -> existingMatch.containerDirPath ?: existingMatch.physicalPath
        }

        when {
            existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry &&
                !existingMatch.isShortened &&
                existingMatch.containerDirPath == null &&
                newEnc is EncryptedEntryName.Inline -> {
                fs.backingFs.rename(oldStoragePath, newEnc.fullC9rName)
            }
            existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry &&
                !existingMatch.isShortened &&
                newEnc is EncryptedEntryName.Inline -> {
                fs.backingFs.rename(oldStoragePath, newEnc.fullC9rName)
            }
            existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry &&
                newEnc is EncryptedEntryName.Shortened -> {
                val renamedDir = fs.backingFs.rename(oldStoragePath, newEnc.shortDirName)
                fs.writeUtf8SmallFileInternal(renamedDir.path, CryptomatorPathCodec.SHORTENED_NAME_FILE, newEnc.fullC9rName)
            }
            existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry &&
                existingMatch.isShortened &&
                newEnc is EncryptedEntryName.Inline -> {
                val renamedDir = fs.backingFs.rename(oldStoragePath, newEnc.fullC9rName)
                runCatching { fs.backingFs.delete(ExplorerPathUtils.joinPath(renamedDir.path, CryptomatorPathCodec.SHORTENED_NAME_FILE), false) }
                runCatching { fs.backingFs.delete(ExplorerPathUtils.joinPath(renamedDir.path, CryptomatorPathCodec.LEGACY_SHORTENED_NAME_FILE), false) }
            }
            existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry &&
                existingMatch.isShortened &&
                newEnc is EncryptedEntryName.Shortened -> {
                val dirPath = existingMatch.containerDirPath ?: throw IOException("Corrupt shortened file entry.")
                val renamedDir = fs.backingFs.rename(dirPath, newEnc.shortDirName)
                fs.writeUtf8SmallFileInternal(renamedDir.path, CryptomatorPathCodec.SHORTENED_NAME_FILE, newEnc.fullC9rName)
            }
            else -> {
                val bucket = fs.ensureBucketExistsInternal(parentDir.dirId)
                val targetEncPath = when (newEnc) {
                    is EncryptedEntryName.Inline -> ExplorerPathUtils.joinPath(bucket, newEnc.fullC9rName)
                    is EncryptedEntryName.Shortened -> {
                        val sDir = fs.ensureSubdirInternal(bucket, newEnc.shortDirName)
                        fs.writeUtf8SmallFileInternal(sDir, CryptomatorPathCodec.SHORTENED_NAME_FILE, newEnc.fullC9rName)
                        ExplorerPathUtils.joinPath(sDir, CryptomatorPathCodec.CONTENTS_FILE_NAME)
                    }
                }
                if (existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry) {
                    fs.backingFs.openInputStream(existingMatch.physicalPath).use { src ->
                        fs.backingFs.openOutputStream(targetEncPath, append = false).use { dst ->
                            src.copyTo(dst)
                            dst.flush()
                        }
                    }
                    fs.backingFs.delete(oldStoragePath, recursive = true)
                } else {
                    fs.backingFs.rename(oldStoragePath, newEnc.storageName)
                }
            }
        }

        fs.invalidateCacheSubtreeInternal(normPath)
        val newVirtualPath = if (parentPath == "/") "/$cleanNewName" else "$parentPath/$cleanNewName"
        fs.stat(newVirtualPath) ?: throw IOException("Renamed entry could not be read back: $newVirtualPath")
    }

    suspend fun withinVaultServerTransfer(
        fs: CryptomatorExplorerFileSystem,
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        isCopy: Boolean,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        if (sourceFs !== fs) return@withContext null
        fs.requireUnlockedInternal()
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
        val (srcParentPath, srcName) = fs.splitParentAndNameInternal(normSrc) ?: return@withContext null
        val cleanNewName = ExplorerPathUtils.validateSingleName(targetName ?: srcName)
        val dstVirtual = ExplorerPathUtils.joinPath(normDstParent, cleanNewName)
        if (!isCopy && normSrc == dstVirtual) return@withContext fs.stat(dstVirtual)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtual)) {
            throw IOException("Cannot ${if (isCopy) "copy" else "move"} a folder into itself or a subfolder.")
        }

        val srcParentDir = fs.resolveDirectoryInternal(srcParentPath) ?: return@withContext null
        val dstParentDir = fs.resolveDirectoryInternal(normDstParent) ?: return@withContext null
        val existingMatch = fs.findEntryInBucketInternal(srcParentDir, srcName) ?: return@withContext null
        if (!overwrite && fs.findEntryInBucketInternal(dstParentDir, cleanNewName) != null) {
            throw IOException("An entry named '$cleanNewName' already exists.")
        }

        val isInlineFile = existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry &&
            !existingMatch.isShortened &&
            existingMatch.containerDirPath == null
        val isDir = existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry
        if (isCopy && isDir) return@withContext null

        val newEnc = CryptomatorPathCodec.encryptName(
            masterKey = fs.masterKeyInternal,
            parentDirId = dstParentDir.dirId,
            cleartextName = cleanNewName,
            shorteningThreshold = fs.vaultConfig.shorteningThreshold
        )
        val shapeCompatible = when {
            isInlineFile && newEnc is EncryptedEntryName.Inline -> true
            isDir && !existingMatch.isShortened && newEnc is EncryptedEntryName.Inline -> true
            isDir && existingMatch.isShortened && newEnc is EncryptedEntryName.Shortened -> true
            else -> false
        }
        if (!shapeCompatible) return@withContext null

        val dstBucket = fs.ensureBucketExistsInternal(dstParentDir.dirId)
        val oldStoragePath = when (existingMatch) {
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry -> existingMatch.physicalPath
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.SymlinkEntry -> existingMatch.physicalPath
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry -> existingMatch.containerDirPath ?: existingMatch.physicalPath
        }
        val movedOrCopied = if (isCopy) {
            fs.backingFs.copyOnServer(
                sourceFs = fs.backingFs,
                sourcePath = oldStoragePath,
                targetParentPath = dstBucket,
                targetName = newEnc.storageName,
                overwrite = overwrite,
                onProgress = onProgress
            )
        } else {
            fs.backingFs.moveOnServer(
                sourceFs = fs.backingFs,
                sourcePath = oldStoragePath,
                targetParentPath = dstBucket,
                targetName = newEnc.storageName,
                overwrite = overwrite
            ) ?: if (srcParentDir.dirId == dstParentDir.dirId) {
                fs.backingFs.rename(oldStoragePath, newEnc.storageName)
            } else {
                null
            }
        } ?: return@withContext null

        if (isDir && newEnc is EncryptedEntryName.Shortened) {
            fs.writeUtf8SmallFileInternal(movedOrCopied.path, CryptomatorPathCodec.SHORTENED_NAME_FILE, newEnc.fullC9rName)
        }
        if (!isCopy) fs.invalidateCacheSubtreeInternal(normSrc)
        val clearSize = if (existingMatch is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry) {
            CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(existingMatch.rawNode.sizeBytes)
        } else {
            0L
        }
        ExplorerNode(
            mountId = fs.mountId,
            providerType = ExplorerProviderType.CRYPTOMATOR,
            path = dstVirtual,
            name = cleanNewName,
            kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = clearSize,
            lastModifiedMs = movedOrCopied.lastModifiedMs,
            mimeType = ExplorerPathUtils.guessMimeType(cleanNewName, isDirectory = isDir),
            extension = if (isDir) "" else ExplorerPathUtils.splitStemAndExtension(cleanNewName, false).second,
            uriString = "cryptomator://${fs.mountId}$dstVirtual",
            isHidden = cleanNewName.startsWith("."),
            isReadable = true,
            isWritable = true,
            isEncrypted = true
        )
    }

    suspend fun copyMoveStream(
        fs: CryptomatorExplorerFileSystem,
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode = withContext(Dispatchers.IO) {
        val fastPath = if (move) {
            withinVaultServerTransfer(fs, sourceFs, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)
        } else {
            withinVaultServerTransfer(fs, sourceFs, sourcePath, targetParentPath, targetName, overwrite, isCopy = true, onProgress = onProgress)
        }
        if (fastPath != null) return@withContext fastPath

        ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = fs,
            targetParentPath = targetParentPath,
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
    }

    suspend fun delete(
        fs: CryptomatorExplorerFileSystem,
        path: String,
        recursive: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        fs.requireUnlockedInternal()
        val normPath = ExplorerPathUtils.normalizePath(path)
        val (parentPath, name) = fs.splitParentAndNameInternal(normPath)
            ?: throw IOException("Cannot delete vault root.")
        val parentDir = fs.resolveDirectoryInternal(parentPath) ?: return@withContext false
        val match = fs.findEntryInBucketInternal(parentDir, name) ?: return@withContext false

        when (match) {
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.FileEntry -> {
                val deleteTarget = match.containerDirPath ?: match.physicalPath
                fs.backingFs.delete(deleteTarget, recursive = match.containerDirPath != null)
            }
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.SymlinkEntry -> {
                fs.backingFs.delete(match.physicalPath, recursive = true)
            }
            is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry -> {
                val childDirId = runCatching { fs.readUtf8SmallFileInternal(match.dirIdFilePath).trim() }.getOrNull().orEmpty()
                if (childDirId.isNotEmpty()) {
                    val childBucket = fs.bucketPhysicalPathInternal(childDirId)
                    if (!recursive) {
                        val existingChildren = runCatching {
                            fs.backingFs.listDirectory(childBucket, includeHidden = true)
                        }.getOrDefault(emptyList())
                        if (existingChildren.any {
                                it.name.endsWith(CryptomatorPathCodec.EXT_C9R) ||
                                    it.name.endsWith(CryptomatorPathCodec.EXT_C9S)
                            }
                        ) {
                            throw IOException("Folder is not empty: $normPath")
                        }
                    } else {
                        deleteBucketRecursive(fs, childDirId, visited = HashSet())
                    }
                    runCatching { fs.backingFs.delete(childBucket, recursive = true) }
                }
                val ok = fs.backingFs.delete(match.physicalPath, recursive = true)
                fs.invalidateCacheSubtreeInternal(normPath)
                ok
            }
        }
    }

    private suspend fun deleteBucketRecursive(
        fs: CryptomatorExplorerFileSystem,
        dirId: String,
        visited: MutableSet<String>
    ) {
        if (!visited.add(dirId)) return
        val bucket = fs.bucketPhysicalPathInternal(dirId)
        val entries = runCatching { fs.backingFs.listDirectory(bucket, includeHidden = true) }.getOrDefault(emptyList())
        for (raw in entries) {
            val isShort = raw.isDirectory && raw.name.endsWith(CryptomatorPathCodec.EXT_C9S)
            val isInline = raw.name.endsWith(CryptomatorPathCodec.EXT_C9R)
            if (!isShort && !isInline) continue
            val match = fs.inspectPhysicalEntryInternal(raw, knownFullC9rName = null, isShortened = isShort)
            if (match is CryptomatorExplorerFileSystem.PhysicalEntryMatch.DirectoryEntry) {
                val subDirId = runCatching { fs.readUtf8SmallFileInternal(match.dirIdFilePath).trim() }.getOrNull().orEmpty()
                if (subDirId.isNotEmpty()) {
                    deleteBucketRecursive(fs, subDirId, visited)
                    runCatching { fs.backingFs.delete(fs.bucketPhysicalPathInternal(subDirId), recursive = true) }
                }
            }
        }
    }
}
