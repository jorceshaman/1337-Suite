package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CryptomatorEncryptedFileBacking(
    val physicalPath: String,
    val encryptedSizeBytes: Long,
    val cleartextSizeBytes: Long,
    val lastModifiedMs: Long,
    val backingFs: ExplorerFileSystem,
    val headerSizeBytes: Int = CryptomatorContentCrypto.HEADER_SIZE,
    val cleartextChunkSizeBytes: Int = CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE,
    val encryptedChunkSizeBytes: Int = CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE
)

/**
 * Wraps **any** [ExplorerFileSystem] as a client-side encrypted **Cryptomator Format 8** filesystem.
 */
class CryptomatorExplorerFileSystem(
    override val mountId: String,
    override val displayName: String,
    val backingFs: ExplorerFileSystem,
    val backingVaultRootPath: String,
    val vaultConfig: VaultConfig,
    private val masterKey: VaultMasterKey
) : ExplorerFileSystem, Closeable {

    override val providerType: ExplorerProviderType = ExplorerProviderType.CRYPTOMATOR
    override val rootPath: String = "/"

    internal val masterKeyInternal: VaultMasterKey get() = masterKey
    private val normVaultRoot: String = ExplorerPathUtils.normalizePath(backingVaultRootPath)
    private val dirIdCache = ConcurrentHashMap<String, ResolvedDir>()

    internal data class ResolvedDir(
        val dirId: String,
        val physicalBucketPath: String
    )

    internal sealed interface PhysicalEntryMatch {
        val physicalPath: String
        val isShortened: Boolean
        val fullC9rName: String
        val rawNode: ExplorerNode

        data class FileEntry(
            override val physicalPath: String,
            override val isShortened: Boolean,
            override val fullC9rName: String,
            override val rawNode: ExplorerNode,
            val containerDirPath: String?
        ) : PhysicalEntryMatch

        data class DirectoryEntry(
            override val physicalPath: String,
            override val isShortened: Boolean,
            override val fullC9rName: String,
            override val rawNode: ExplorerNode,
            val dirIdFilePath: String
        ) : PhysicalEntryMatch

        data class SymlinkEntry(
            override val physicalPath: String,
            override val isShortened: Boolean,
            override val fullC9rName: String,
            override val rawNode: ExplorerNode,
            val symlinkFilePath: String
        ) : PhysicalEntryMatch
    }

    val isLocked: Boolean get() = masterKey.isDestroyed

    fun lock() {
        dirIdCache.clear()
        masterKey.zeroize()
    }

    override fun close() = lock()

    internal fun requireUnlockedInternal() {
        if (masterKey.isDestroyed) throw CryptomatorVaultLockedException()
    }

    internal fun bucketPhysicalPathInternal(dirId: String): String {
        val hash = CryptomatorPathCodec.hashDirectoryId(masterKey, dirId)
        val dPath = ExplorerPathUtils.joinPath(normVaultRoot, "d")
        val prefixPath = ExplorerPathUtils.joinPath(dPath, hash.substring(0, 2))
        return ExplorerPathUtils.joinPath(prefixPath, hash.substring(2))
    }

    internal suspend fun ensureBucketExistsInternal(dirId: String): String {
        val hash = CryptomatorPathCodec.hashDirectoryId(masterKey, dirId)
        val dRoot = ensureSubdirInternal(normVaultRoot, "d")
        val prefixDir = ensureSubdirInternal(dRoot, hash.substring(0, 2))
        return ensureSubdirInternal(prefixDir, hash.substring(2))
    }

    internal suspend fun ensureSubdirInternal(parentPath: String, name: String): String {
        val candidate = ExplorerPathUtils.joinPath(parentPath, name)
        val existing = backingFs.stat(candidate)
        if (existing != null) {
            if (!existing.isDirectory) {
                throw IOException("Expected folder at '$candidate' inside vault storage.")
            }
            return existing.path
        }
        return backingFs.createDirectory(parentPath, name).path
    }

    internal suspend fun resolveDirectoryInternal(virtualPath: String): ResolvedDir? {
        requireUnlockedInternal()
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        dirIdCache[norm]?.let { return it }

        if (norm == "/") {
            val rootBucket = bucketPhysicalPathInternal(CryptomatorPathCodec.ROOT_DIR_ID)
            val resolved = ResolvedDir(CryptomatorPathCodec.ROOT_DIR_ID, rootBucket)
            dirIdCache["/"] = resolved
            return resolved
        }

        val segments = norm.split('/').filter { it.isNotEmpty() }
        var currentPath = ""
        var currentDir = ResolvedDir(
            dirId = CryptomatorPathCodec.ROOT_DIR_ID,
            physicalBucketPath = bucketPhysicalPathInternal(CryptomatorPathCodec.ROOT_DIR_ID)
        )
        dirIdCache["/"] = currentDir

        for (seg in segments) {
            currentPath = "$currentPath/$seg"
            val cached = dirIdCache[currentPath]
            if (cached != null) {
                currentDir = cached
                continue
            }
            val match = findEntryInBucketInternal(currentDir, seg) as? PhysicalEntryMatch.DirectoryEntry
                ?: return null
            val childDirId = readUtf8SmallFileInternal(match.dirIdFilePath).trim()
            if (childDirId.isEmpty()) return null
            val nextDir = ResolvedDir(childDirId, bucketPhysicalPathInternal(childDirId))
            cacheDirInternal(currentPath, nextDir)
            currentDir = nextDir
        }
        return currentDir
    }

    internal fun cacheDirInternal(virtualPath: String, resolved: ResolvedDir) {
        if (dirIdCache.size > MAX_DIR_CACHE_ENTRIES) dirIdCache.clear()
        dirIdCache[virtualPath] = resolved
    }

    internal fun invalidateCacheSubtreeInternal(virtualPath: String) {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        if (norm == "/") {
            dirIdCache.clear()
            return
        }
        val prefix = "$norm/"
        dirIdCache.keys.removeIf { key -> key == norm || key.startsWith(prefix) }
    }

    internal suspend fun readUtf8SmallFileInternal(path: String): String {
        val out = ByteArrayOutputStream()
        backingFs.openInputStream(path).use { input ->
            val buf = ByteArray(1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_METADATA_FILE_BYTES) {
                    throw IOException("Vault metadata file exceeds safe size limit.")
                }
                out.write(buf, 0, n)
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    internal suspend fun writeUtf8SmallFileInternal(parentPath: String, fileName: String, content: String) {
        val targetPath = ExplorerPathUtils.joinPath(parentPath, fileName)
        backingFs.openOutputStream(targetPath, mimeType = "text/plain", append = false).use { out ->
            out.write(content.toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
    }

    private suspend fun readShortenedFullName(shortDirPath: String, children: List<ExplorerNode>? = null): String? {
        val list = children ?: runCatching { backingFs.listDirectory(shortDirPath, includeHidden = true) }.getOrNull().orEmpty()
        val nameNode = list.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.SHORTENED_NAME_FILE }
            ?: list.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.LEGACY_SHORTENED_NAME_FILE }
            ?: return null
        return runCatching { readUtf8SmallFileInternal(nameNode.path).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    internal suspend fun findEntryInBucketInternal(
        parentDir: ResolvedDir,
        cleartextName: String
    ): PhysicalEntryMatch? {
        val encName = CryptomatorPathCodec.encryptName(
            masterKey = masterKey,
            parentDirId = parentDir.dirId,
            cleartextName = cleartextName,
            shorteningThreshold = vaultConfig.shorteningThreshold
        )
        val candidatePath = ExplorerPathUtils.joinPath(parentDir.physicalBucketPath, encName.storageName)
        val directNode = runCatching { backingFs.stat(candidatePath) }.getOrNull() ?: return null
        return inspectPhysicalEntryInternal(directNode, encName.fullC9rName, encName is EncryptedEntryName.Shortened)
    }

    internal suspend fun inspectPhysicalEntryInternal(
        rawNode: ExplorerNode,
        knownFullC9rName: String?,
        isShortened: Boolean
    ): PhysicalEntryMatch? {
        if (!isShortened) {
            if (!rawNode.name.endsWith(CryptomatorPathCodec.EXT_C9R)) return null
            if (!rawNode.isDirectory) {
                return PhysicalEntryMatch.FileEntry(rawNode.path, false, knownFullC9rName ?: rawNode.name, rawNode, null)
            }
            val children = runCatching { backingFs.listDirectory(rawNode.path, includeHidden = true) }.getOrNull().orEmpty()
            val dirNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.DIR_FILE_NAME }
            if (dirNode != null) {
                return PhysicalEntryMatch.DirectoryEntry(rawNode.path, false, knownFullC9rName ?: rawNode.name, rawNode, dirNode.path)
            }
            val symNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.SYMLINK_FILE_NAME }
            if (symNode != null) {
                return PhysicalEntryMatch.SymlinkEntry(rawNode.path, false, knownFullC9rName ?: rawNode.name, rawNode, symNode.path)
            }
            val contentsNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.CONTENTS_FILE_NAME }
            if (contentsNode != null) {
                return PhysicalEntryMatch.FileEntry(contentsNode.path, false, knownFullC9rName ?: rawNode.name, contentsNode, rawNode.path)
            }
            return null
        }

        if (!rawNode.isDirectory || !rawNode.name.endsWith(CryptomatorPathCodec.EXT_C9S)) return null
        val children = runCatching { backingFs.listDirectory(rawNode.path, includeHidden = true) }.getOrNull().orEmpty()
        val resolvedFullName = knownFullC9rName ?: readShortenedFullName(rawNode.path, children) ?: return null
        val dirNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.DIR_FILE_NAME }
        if (dirNode != null) {
            return PhysicalEntryMatch.DirectoryEntry(rawNode.path, true, resolvedFullName, rawNode, dirNode.path)
        }
        val symNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.SYMLINK_FILE_NAME }
        if (symNode != null) {
            return PhysicalEntryMatch.SymlinkEntry(rawNode.path, true, resolvedFullName, rawNode, symNode.path)
        }
        val contentsNode = children.firstOrNull { it.isFile && it.name == CryptomatorPathCodec.CONTENTS_FILE_NAME }
        if (contentsNode != null) {
            return PhysicalEntryMatch.FileEntry(contentsNode.path, true, resolvedFullName, contentsNode, rawNode.path)
        }
        return null
    }

    internal fun toExplorerNodeInternal(
        parentVirtualPath: String,
        cleartextName: String,
        match: PhysicalEntryMatch
    ): ExplorerNode {
        val normParent = ExplorerPathUtils.normalizePath(parentVirtualPath)
        val vPath = if (normParent == "/") "/$cleartextName" else "$normParent/$cleartextName"
        val isDir = match is PhysicalEntryMatch.DirectoryEntry
        val kind = when (match) {
            is PhysicalEntryMatch.DirectoryEntry -> ExplorerNodeKind.DIRECTORY
            is PhysicalEntryMatch.SymlinkEntry -> ExplorerNodeKind.SYMLINK
            is PhysicalEntryMatch.FileEntry -> ExplorerNodeKind.FILE
        }
        val clearSize = if (match is PhysicalEntryMatch.FileEntry) {
            CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(match.rawNode.sizeBytes)
        } else {
            0L
        }
        val ext = if (isDir) "" else ExplorerPathUtils.splitStemAndExtension(cleartextName, false).second
        return ExplorerNode(
            mountId = mountId,
            providerType = ExplorerProviderType.CRYPTOMATOR,
            path = vPath,
            name = cleartextName,
            kind = kind,
            sizeBytes = clearSize,
            lastModifiedMs = match.rawNode.lastModifiedMs,
            mimeType = ExplorerPathUtils.guessMimeType(cleartextName, isDirectory = isDir),
            extension = ext,
            uriString = "cryptomator://$mountId$vPath",
            isHidden = cleartextName.startsWith("."),
            isReadable = match.rawNode.isReadable,
            isWritable = match.rawNode.isWritable,
            isEncrypted = true
        )
    }

    internal fun splitParentAndNameInternal(virtualPath: String): Pair<String, String>? {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        if (norm == "/") return null
        val parent = ExplorerPathUtils.parentPath(norm, "/") ?: "/"
        val name = norm.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return null
        return parent to name
    }

    /**
     * Resolves a virtual cleartext file path inside the unlocked vault to its backing encrypted
     * ciphertext metadata using this repo's Format 8 `SIV_GCM` sizing (`68-byte` header,
     * `32,768-byte` cleartext chunks, `32,796-byte` encrypted chunks).
     */
    suspend fun resolveEncryptedFileBacking(virtualPath: String): CryptomatorEncryptedFileBacking =
        withContext(Dispatchers.IO) {
            requireUnlockedInternal()
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val (parentPath, name) = splitParentAndNameInternal(normPath)
                ?: throw IOException("Cannot resolve vault root as a file.")
            val parentDir = resolveDirectoryInternal(parentPath)
                ?: throw IOException("Parent folder missing: $parentPath")
            val match = findEntryInBucketInternal(parentDir, name) as? PhysicalEntryMatch.FileEntry
                ?: throw IOException("Encrypted file not found: $normPath")
            CryptomatorEncryptedFileBacking(
                physicalPath = match.physicalPath,
                encryptedSizeBytes = match.rawNode.sizeBytes.coerceAtLeast(0L),
                cleartextSizeBytes = CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(match.rawNode.sizeBytes),
                lastModifiedMs = match.rawNode.lastModifiedMs,
                backingFs = backingFs
            )
        }

    internal fun decryptHeaderBytes(headerBytes: ByteArray): CryptomatorContentCrypto.DecryptedHeader {
        requireUnlockedInternal()
        return CryptomatorContentCrypto.decryptHeader(masterKey, headerBytes)
    }

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
        withContext(Dispatchers.IO) {
            requireUnlockedInternal()
            val normPath = ExplorerPathUtils.normalizePath(path)
            val resolvedDir = resolveDirectoryInternal(normPath)
                ?: throw IOException("Encrypted folder does not exist: $normPath")
            val rawChildren = runCatching {
                backingFs.listDirectory(resolvedDir.physicalBucketPath, includeHidden = true)
            }.getOrElse {
                if (normPath == "/") return@withContext emptyList()
                throw it
            }

            val hintsBuilder = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.collectHintsBuilder()
            val result = ArrayList<ExplorerNode>(rawChildren.size)
            for (raw in rawChildren) {
                val isShort = raw.isDirectory && raw.name.endsWith(CryptomatorPathCodec.EXT_C9S)
                val isInline = raw.name.endsWith(CryptomatorPathCodec.EXT_C9R)
                if (!isShort && !isInline) continue
                val match = inspectPhysicalEntryInternal(raw, knownFullC9rName = null, isShortened = isShort) ?: continue
                val cleartextName = runCatching {
                    CryptomatorPathCodec.decryptName(masterKey, resolvedDir.dirId, match.fullC9rName)
                }.getOrNull() ?: continue
                hintsBuilder.observe(cleartextName)
                if (com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(
                        cleartextName, includeHidden, cleartextName.startsWith(".")
                    )
                ) continue
                result += toExplorerNodeInternal(normPath, cleartextName, match)
            }
            com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry.record(
                mountId = mountId,
                folderPath = normPath,
                hints = hintsBuilder.build()
            )
            result
        }

    override suspend fun stat(path: String): ExplorerNode? = withContext(Dispatchers.IO) {
        requireUnlockedInternal()
        val normPath = ExplorerPathUtils.normalizePath(path)
        if (normPath == "/") {
            return@withContext ExplorerNode(
                mountId = mountId,
                providerType = ExplorerProviderType.CRYPTOMATOR,
                path = "/",
                name = displayName,
                kind = ExplorerNodeKind.DIRECTORY,
                sizeBytes = 0L,
                lastModifiedMs = 0L,
                mimeType = "vnd.android.document/directory",
                extension = "",
                uriString = "cryptomator://$mountId/",
                isHidden = false,
                isReadable = true,
                isWritable = true,
                isEncrypted = true
            )
        }
        val (parentPath, name) = splitParentAndNameInternal(normPath) ?: return@withContext null
        val parentDir = resolveDirectoryInternal(parentPath) ?: return@withContext null
        val match = findEntryInBucketInternal(parentDir, name) ?: return@withContext null
        toExplorerNodeInternal(parentPath, name, match)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val backing = resolveEncryptedFileBacking(path)
        CryptomatorDecryptingInputStream(backingFs.openInputStream(backing.physicalPath), masterKey)
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        requireUnlockedInternal()
        val normPath = ExplorerPathUtils.normalizePath(path)
        val (parentPath, name) = splitParentAndNameInternal(normPath)
            ?: throw IOException("Cannot write to vault root.")
        val cleanName = ExplorerPathUtils.validateSingleName(name)
        val parentDir = resolveDirectoryInternal(parentPath)
            ?: throw IOException("Parent folder missing: $parentPath")
        val bucketPath = ensureBucketExistsInternal(parentDir.dirId)
        val existing = findEntryInBucketInternal(parentDir, cleanName)
        if (existing is PhysicalEntryMatch.DirectoryEntry) {
            throw IOException("A folder named '$cleanName' already exists.")
        }
        val encName = CryptomatorPathCodec.encryptName(
            masterKey = masterKey,
            parentDirId = parentDir.dirId,
            cleartextName = cleanName,
            shorteningThreshold = vaultConfig.shorteningThreshold
        )
        val targetFilePath = when (encName) {
            is EncryptedEntryName.Inline -> ExplorerPathUtils.joinPath(bucketPath, encName.fullC9rName)
            is EncryptedEntryName.Shortened -> {
                val shortDir = ensureSubdirInternal(bucketPath, encName.shortDirName)
                writeUtf8SmallFileInternal(shortDir, CryptomatorPathCodec.SHORTENED_NAME_FILE, encName.fullC9rName)
                ExplorerPathUtils.joinPath(shortDir, CryptomatorPathCodec.CONTENTS_FILE_NAME)
            }
        }
        if (append && existing is PhysicalEntryMatch.FileEntry) {
            val previousBytes = ByteArrayOutputStream().use { copy ->
                CryptomatorDecryptingInputStream(backingFs.openInputStream(existing.physicalPath), masterKey).use { dec ->
                    dec.copyTo(copy)
                }
                copy.toByteArray()
            }
            val rawOut = backingFs.openOutputStream(targetFilePath, mimeType = "application/octet-stream", append = false)
            val encOut = CryptomatorEncryptingOutputStream(rawOut, masterKey)
            encOut.write(previousBytes)
            previousBytes.fill(0)
            return@withContext encOut
        }
        val rawOut = backingFs.openOutputStream(targetFilePath, mimeType = "application/octet-stream", append = false)
        object : FilterOutputStream(CryptomatorEncryptingOutputStream(rawOut, masterKey)) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() = out.close()
        }
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess = withContext(Dispatchers.IO) {
        val backing = resolveEncryptedFileBacking(path)
        CryptomatorChunkRandomAccess(backingFs.openRandomAccess(backing.physicalPath), masterKey)
    }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        CryptomatorExplorerFsMutations.createDirectory(this, parentPath, name)

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        CryptomatorExplorerFsMutations.rename(this, path, newName)

    override suspend fun moveOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? =
        CryptomatorExplorerFsMutations.withinVaultServerTransfer(this, sourceFs, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)

    override suspend fun copyOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? =
        CryptomatorExplorerFsMutations.withinVaultServerTransfer(this, sourceFs, sourcePath, targetParentPath, targetName, overwrite, isCopy = true, onProgress = onProgress)

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode =
        CryptomatorExplorerFsMutations.copyMoveStream(this, sourceFs, sourcePath, targetParentPath, targetName, move, overwrite, onProgress)

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        CryptomatorExplorerFsMutations.delete(this, path, recursive)

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        runCatching { backingFs.getStorageQuota() }.getOrNull()
    }

    companion object {
        private const val MAX_DIR_CACHE_ENTRIES = 1024
        private const val MAX_METADATA_FILE_BYTES = 16 * 1024

        suspend fun initializeEmptyVault(
            backingFs: ExplorerFileSystem,
            parentPath: String,
            vaultFolderName: String,
            password: CharArray,
            scryptCostParam: Int = MasterkeyFileCodec.DEFAULT_SCRYPT_COST,
            scryptBlockSize: Int = MasterkeyFileCodec.DEFAULT_SCRYPT_BLOCK_SIZE
        ): Pair<ExplorerNode, VaultMasterKey> = withContext(Dispatchers.IO) {
            val cleanName = ExplorerPathUtils.validateSingleName(vaultFolderName)
            val normParent = ExplorerPathUtils.normalizePath(parentPath)
            val vaultDirPath = ExplorerPathUtils.joinPath(normParent, cleanName)
            val existing = runCatching { backingFs.stat(vaultDirPath) }.getOrNull()
            val vaultDirNode = if (existing != null && existing.isDirectory) {
                val children = backingFs.listDirectory(existing.path, includeHidden = true)
                if (children.any { it.name == VaultConfig.VAULT_CONFIG_FILENAME || it.name == VaultConfig.MASTERKEY_FILENAME }) {
                    throw IOException("A Cryptomator vault already exists in '$cleanName'.")
                }
                existing
            } else if (existing != null) {
                throw IOException("A file named '$cleanName' already exists.")
            } else {
                backingFs.createDirectory(normParent, cleanName)
            }

            val masterKey = VaultMasterKey.generate()
            try {
                val masterkeyJson = MasterkeyFileCodec.createMasterkeyJson(masterKey, password, scryptCostParam, scryptBlockSize)
                val vaultJwt = VaultConfigJwtCodec.createSignedJwt(masterKey)
                backingFs.openOutputStream(
                    ExplorerPathUtils.joinPath(vaultDirNode.path, VaultConfig.MASTERKEY_FILENAME),
                    mimeType = "application/json",
                    append = false
                ).use { out ->
                    out.write(masterkeyJson.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }
                backingFs.openOutputStream(
                    ExplorerPathUtils.joinPath(vaultDirNode.path, VaultConfig.VAULT_CONFIG_FILENAME),
                    mimeType = "text/plain",
                    append = false
                ).use { out ->
                    out.write(vaultJwt.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }
                val rootHash = CryptomatorPathCodec.hashDirectoryId(masterKey, CryptomatorPathCodec.ROOT_DIR_ID)
                val dDir = backingFs.createDirectory(vaultDirNode.path, "d")
                val prefixDir = backingFs.createDirectory(dDir.path, rootHash.substring(0, 2))
                backingFs.createDirectory(prefixDir.path, rootHash.substring(2))
                vaultDirNode to masterKey
            } catch (t: Throwable) {
                masterKey.zeroize()
                throw t
            }
        }

        suspend fun openVault(
            mountId: String,
            displayName: String,
            backingFs: ExplorerFileSystem,
            vaultRootPath: String,
            password: CharArray
        ): CryptomatorExplorerFileSystem = withContext(Dispatchers.IO) {
            val normRoot = ExplorerPathUtils.normalizePath(vaultRootPath)
            val masterkeyPath = ExplorerPathUtils.joinPath(normRoot, VaultConfig.MASTERKEY_FILENAME)
            val vaultConfigPath = ExplorerPathUtils.joinPath(normRoot, VaultConfig.VAULT_CONFIG_FILENAME)
            val masterkeyNode = runCatching { backingFs.stat(masterkeyPath) }.getOrNull()
            val configNode = runCatching { backingFs.stat(vaultConfigPath) }.getOrNull()
            if (masterkeyNode == null || configNode == null) {
                throw CryptomatorUnsupportedFormatException("Missing vault.cryptomator or masterkey.cryptomator in $normRoot")
            }
            val masterkeyJson = readText(backingFs, masterkeyNode.path)
            val vaultJwt = readText(backingFs, configNode.path)
            val (masterKey, _) = MasterkeyFileCodec.unlockMasterkeyJson(masterkeyJson, password)
            try {
                val config = VaultConfigJwtCodec.verifyAndParse(vaultJwt, masterKey)
                CryptomatorExplorerFileSystem(mountId, displayName, backingFs, normRoot, config, masterKey)
            } catch (t: Throwable) {
                masterKey.zeroize()
                throw t
            }
        }

        private suspend fun readText(fs: ExplorerFileSystem, path: String): String {
            val out = ByteArrayOutputStream()
            fs.openInputStream(path).use { input ->
                val buf = ByteArray(1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 64 * 1024) throw IOException("Vault configuration file is unexpectedly large.")
                    out.write(buf, 0, n)
                }
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }
}
