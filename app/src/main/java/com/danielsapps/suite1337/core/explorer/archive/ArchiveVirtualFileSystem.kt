package com.danielsapps.suite1337.core.explorer.archive

import android.content.Context
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Read-only virtual [ExplorerFileSystem] exposing an archive (`.zip`, `.7z`, `.rar`, `.tar.*`,
 * `.gz`, `.bz2`, `.xz`, `.zst`, or split volume set) as a standard browsable folder tree
 * inside [com.danielsapps.suite1337.ui.explorer.ExplorerScreen].
 */
class ArchiveVirtualFileSystem(
    context: Context?,
    override val mountId: String,
    val hostMountId: String,
    val hostArchivePath: String,
    val hostArchiveName: String,
    private val archiveManager: ArchiveManager,
    explicitStagingRoot: File? = null
) : ExplorerFileSystem {

    override val displayName: String = hostArchiveName
    override val providerType: ExplorerProviderType = ExplorerProviderType.ARCHIVE
    override val rootPath: String = "/"

    var passwordSessionKey: String = ArchiveSessionPasswordStore.archiveKey(hostMountId, hostArchivePath)

    private val stagingRootDir: File by lazy {
        val base = explicitStagingRoot
            ?: context?.let { File(it.cacheDir, "explorer_staging") }
            ?: File(System.getProperty("java.io.tmpdir") ?: ".", "suite1337_explorer_staging")
        File(base, "archive_entries").apply { mkdirs() }
    }

    private data class VirtualTreeSnapshot(
        val nodesByPath: Map<String, ExplorerNode>,
        val childrenByParent: Map<String, List<ExplorerNode>>
    )

    private val indexMutex = Mutex()

    @Volatile
    private var cachedSnapshot: VirtualTreeSnapshot? = null

    fun invalidateCache() {
        cachedSnapshot = null
    }

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean
    ): List<ExplorerNode> = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val snapshot = ensureIndexLoaded()
        val targetNode = snapshot.nodesByPath[normPath]
            ?: throw FileNotFoundException("Archive folder not found: $normPath")
        if (!targetNode.isDirectory) {
            throw IOException("Not a directory inside archive: $normPath")
        }
        val children = snapshot.childrenByParent[normPath].orEmpty()
        if (includeHidden) {
            children
        } else {
            children.filterNot { it.isHidden }
        }
    }

    override suspend fun stat(path: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val snapshot = ensureIndexLoaded()
        snapshot.nodesByPath[normPath]
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val node = stat(normPath)
            ?: throw FileNotFoundException("Entry not found inside archive: $normPath")
        if (node.isDirectory) {
            throw IOException("Cannot stream virtual directory: $normPath")
        }
        val entryRelPath = normPath.trimStart('/')
        archiveManager.openEntryInputStream(
            mountId = hostMountId,
            archivePath = hostArchivePath,
            archiveName = hostArchiveName,
            entryPath = entryRelPath,
            passwordSessionKey = passwordSessionKey
        )
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream {
        throw IOException("Archive browsing is read-only. Extract archive to modify files.")
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
            val node = stat(normPath)
                ?: throw FileNotFoundException("Entry not found inside archive: $normPath")
            if (node.isDirectory) {
                throw IOException("Cannot open random access on directory: $normPath")
            }
            if (node.sizeBytes > MAX_VFS_PREVIEW_ENTRY_BYTES) {
                throw IOException(
                    "Archive entry exceeds inline preview cap (${node.sizeBytes} bytes > $MAX_VFS_PREVIEW_ENTRY_BYTES). Extract it to disk instead."
                )
            }
            val availSpace = runCatching { stagingRootDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
            if (availSpace < VFS_FREE_DISK_RESERVE_BYTES) {
                throw IOException("Insufficient local cache space to open archive entry.")
            }

            val safeName = node.name.replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(64).ifBlank { "entry" }
            val key = "${mountId}:$normPath:${node.sizeBytes}:${node.lastModifiedMs}"
                .hashCode().toUInt().toString(16)
            val stagedFile = File(stagingRootDir, "${key}_$safeName")

            if (!stagedFile.exists() || (node.sizeBytes >= 0L && stagedFile.length() != node.sizeBytes)) {
                var written = 0L
                val buf = ByteArray(64 * 1024)
                try {
                    openInputStream(normPath).use { input ->
                        FileOutputStream(stagedFile).use { output ->
                            while (true) {
                                val r = input.read(buf)
                                if (r < 0) break
                                if (r > 0) {
                                    written += r
                                    if (written > MAX_VFS_PREVIEW_ENTRY_BYTES) {
                                        throw IOException("Archive entry stream exceeded 256 MiB preview cap.")
                                    }
                                    output.write(buf, 0, r)
                                }
                            }
                            output.flush()
                        }
                    }
                } catch (t: Throwable) {
                    runCatching { stagedFile.delete() }
                    throw t
                }
            }

            val raf = RandomAccessFile(stagedFile, "r")
            object : ExplorerRandomAccess {
                override val length: Long = runCatching { raf.length() }.getOrDefault(stagedFile.length())
                override fun seek(position: Long) = raf.seek(position)
                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                    raf.read(buffer, offset, byteCount)

                override fun close() = raf.close()
            }
        }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode {
        throw IOException("Archive browsing is read-only. Extract archive to create folders.")
    }

    override suspend fun rename(path: String, newName: String): ExplorerNode {
        throw IOException("Archive browsing is read-only. Extract archive to rename files.")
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
        throw IOException("Archive browsing is read-only. Extract or copy files out to a writable folder.")
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean {
        throw IOException("Archive browsing is read-only.")
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = null

    private suspend fun ensureIndexLoaded(): VirtualTreeSnapshot {
        cachedSnapshot?.let { return it }
        return indexMutex.withLock {
            cachedSnapshot?.let { return@withLock it }
            val entries = archiveManager.listEntries(
                mountId = hostMountId,
                archivePath = hostArchivePath,
                archiveName = hostArchiveName,
                passwordSessionKey = passwordSessionKey
            )
            val built = buildSnapshot(entries)
            cachedSnapshot = built
            built
        }
    }

    private fun buildSnapshot(entries: List<ArchiveEntryInfo>): VirtualTreeSnapshot {
        val nodes = LinkedHashMap<String, ExplorerNode>()
        val childrenSets = LinkedHashMap<String, LinkedHashSet<String>>()

        fun registerChild(parentPath: String, childPath: String) {
            childrenSets.getOrPut(parentPath) { LinkedHashSet() }.add(childPath)
        }

        fun ensureDirNode(virtualDirPath: String, name: String, lastModifiedMs: Long) {
            if (virtualDirPath in nodes) return
            nodes[virtualDirPath] = ExplorerNode(
                mountId = mountId,
                providerType = ExplorerProviderType.ARCHIVE,
                path = virtualDirPath,
                name = name,
                kind = ExplorerNodeKind.DIRECTORY,
                sizeBytes = 0L,
                lastModifiedMs = lastModifiedMs,
                mimeType = "inode/directory",
                extension = "",
                uriString = "archive://$mountId$virtualDirPath",
                isHidden = name.startsWith("."),
                hasNomediaSentinel = false,
                isReadable = true,
                isWritable = false,
                permissionsLabel = "r--"
            )
            if (virtualDirPath != "/") {
                val parent = ExplorerPathUtils.parentPath(virtualDirPath, "/") ?: "/"
                registerChild(parent, virtualDirPath)
            }
        }

        ensureDirNode("/", hostArchiveName, 0L)

        for (entry in entries) {
            val cleanSegments = runCatching {
                ArchiveSecurityValidator.sanitizeEntryPath(entry.entryPath)
            }.getOrNull() ?: continue

            var parentPath = "/"
            val dirSegmentsCount = if (entry.isDirectory) cleanSegments.size else cleanSegments.size - 1
            for (i in 0 until dirSegmentsCount) {
                val seg = cleanSegments[i]
                val dirPath = ExplorerPathUtils.joinPath(parentPath, seg)
                val dirMod = if (entry.isDirectory && i == cleanSegments.lastIndex) entry.lastModifiedMs else 0L
                ensureDirNode(dirPath, seg, dirMod)
                parentPath = dirPath
            }

            if (!entry.isDirectory) {
                val fileName = cleanSegments.last()
                val filePath = ExplorerPathUtils.joinPath(parentPath, fileName)
                val (_, ext) = ExplorerPathUtils.splitStemAndExtension(fileName, isDirectory = false)
                nodes[filePath] = ExplorerNode(
                    mountId = mountId,
                    providerType = ExplorerProviderType.ARCHIVE,
                    path = filePath,
                    name = fileName,
                    kind = ExplorerNodeKind.FILE,
                    sizeBytes = entry.uncompressedSizeBytes.coerceAtLeast(0L),
                    lastModifiedMs = entry.lastModifiedMs,
                    mimeType = ExplorerPathUtils.guessMimeType(fileName, isDirectory = false),
                    extension = ext,
                    uriString = "archive://$mountId$filePath",
                    isHidden = fileName.startsWith("."),
                    hasNomediaSentinel = false,
                    isReadable = true,
                    isWritable = false,
                    permissionsLabel = if (entry.isEncrypted) "r-- (AES)" else "r--"
                )
                registerChild(parentPath, filePath)
            }
        }

        // Populate directory childCountHint & .nomedia flag
        val childrenMap = LinkedHashMap<String, List<ExplorerNode>>()
        for ((dirPath, childPaths) in childrenSets) {
            val childNodes = childPaths.mapNotNull { nodes[it] }
            childrenMap[dirPath] = childNodes
            val dirNode = nodes[dirPath]
            if (dirNode != null && dirNode.isDirectory) {
                nodes[dirPath] = dirNode.copy(
                    childCountHint = childNodes.size,
                    hasNomediaSentinel = childNodes.any { it.name.equals(".nomedia", ignoreCase = true) }
                )
            }
        }

        return VirtualTreeSnapshot(
            nodesByPath = nodes,
            childrenByParent = childrenMap
        )
    }

    companion object {
        private const val MAX_VFS_PREVIEW_ENTRY_BYTES = 256L * 1024L * 1024L
        private const val VFS_FREE_DISK_RESERVE_BYTES = 512L * 1024L * 1024L

        fun buildMountId(hostMountId: String, hostArchivePath: String): String {
            val raw = "${hostMountId}::${ExplorerPathUtils.normalizePath(hostArchivePath)}"
            val hash = raw.hashCode().toUInt().toString(16)
            return "arc_$hash"
        }
    }
}
