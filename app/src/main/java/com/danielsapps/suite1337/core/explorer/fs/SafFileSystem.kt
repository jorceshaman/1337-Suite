package com.danielsapps.suite1337.core.explorer.fs

import android.content.Context
import android.net.Uri
import android.system.Os
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Storage Access Framework (`DocumentFile` tree) implementation of [ExplorerFileSystem]
 * for SD cards, USB OTG drives, and user-granted scoped folders with persisted URI grants.
 */
class SafFileSystem(
    private val context: Context,
    override val mountId: String,
    override val displayName: String,
    val treeUri: Uri
) : ExplorerFileSystem {

    override val providerType: ExplorerProviderType = ExplorerProviderType.SAF_TREE
    override val rootPath: String = "/"

    private val uriCache = ConcurrentHashMap<String, Uri>()

    private fun rootDocument(): DocumentFile {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("SAF storage tree is no longer accessible: $displayName")
        uriCache["/"] = root.uri
        return root
    }

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean
    ): List<ExplorerNode> = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val dir = resolveDocument(normPath)
            ?: throw FileNotFoundException("Directory not found: $normPath")
        if (!dir.isDirectory) {
            throw IOException("Not a directory: $normPath")
        }

        val children = dir.listFiles()
        val hintsBuilder = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.collectHintsBuilder()
        val results = ArrayList<ExplorerNode>(children.size)
        for (child in children) {
            val childName = child.name ?: continue
            hintsBuilder.observe(childName)
            val isHidden = childName.startsWith(".")
            if (com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(childName, includeHidden, isHidden)) continue
            val childPath = ExplorerPathUtils.joinPath(normPath, childName)
            uriCache[childPath] = child.uri
            results += toNode(child, childPath, childName, inspectNomedia = false)
        }
        com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry.record(
            mountId = mountId,
            folderPath = normPath,
            hints = hintsBuilder.build()
        )
        results
    }

    override suspend fun stat(path: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val doc = resolveDocument(normPath) ?: return@withContext null
        val name = if (normPath == "/") displayName else (doc.name ?: normPath.substringAfterLast('/'))
        toNode(doc, normPath, name, inspectNomedia = true)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        val doc = resolveDocument(normPath)
            ?: throw FileNotFoundException("File not found: $normPath")
        if (doc.isDirectory) {
            throw IOException("Cannot open directory for reading: $normPath")
        }
        context.contentResolver.openInputStream(doc.uri)
            ?: throw IOException("Failed to open SAF input stream for $normPath")
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
        if (normPath == "/") {
            throw IOException("Cannot write directly to SAF root.")
        }
        val parentStr = ExplorerPathUtils.parentPath(normPath, rootPath)
            ?: throw IOException("Invalid SAF parent path for $normPath")
        val childName = ExplorerPathUtils.validateSingleName(normPath.substringAfterLast('/'))
        val parentDoc = resolveDocument(parentStr)
            ?: throw FileNotFoundException("Parent directory missing: $parentStr")
        if (!parentDoc.isDirectory) {
            throw IOException("Parent is not a directory: $parentStr")
        }

        val existing = parentDoc.findFile(childName)
        val targetDoc = if (existing != null) {
            if (existing.isDirectory) {
                throw IOException("Cannot overwrite directory '$childName' with a file.")
            }
            existing
        } else {
            parentDoc.createFile(mimeType.ifBlank { "application/octet-stream" }, childName)
                ?: throw IOException("Failed to create SAF file '$childName'.")
        }
        uriCache[normPath] = targetDoc.uri

        val mode = if (append) "wa" else "wt"
        context.contentResolver.openOutputStream(targetDoc.uri, mode)
            ?: context.contentResolver.openOutputStream(targetDoc.uri)
            ?: throw IOException("Failed to open SAF output stream for $normPath")
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
            val doc = resolveDocument(normPath)
                ?: throw FileNotFoundException("File not found: $normPath")
            if (doc.isDirectory) {
                throw IOException("Cannot open random access on directory: $normPath")
            }
            val pfd = context.contentResolver.openFileDescriptor(doc.uri, "r")
                ?: throw IOException("Unable to open file descriptor for $normPath")
            try {
                val fis = FileInputStream(pfd.fileDescriptor)
                val channel = fis.channel
                val knownLength = runCatching {
                    pfd.statSize.takeIf { it >= 0L } ?: channel.size()
                }.getOrElse { doc.length() }

                object : ExplorerRandomAccess {
                    override val length: Long = knownLength

                    override fun seek(position: Long) {
                        channel.position(position.coerceAtLeast(0L))
                    }

                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                        if (byteCount <= 0) return 0
                        val bb = ByteBuffer.wrap(buffer, offset, byteCount)
                        return channel.read(bb)
                    }

                    override fun close() {
                        runCatching { fis.close() }
                        runCatching { pfd.close() }
                    }
                }
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
        }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val cleanName = ExplorerPathUtils.validateSingleName(name)
            val normParent = ExplorerPathUtils.normalizeVirtualPath(parentPath)
            val parentDoc = resolveDocument(normParent)
                ?: throw FileNotFoundException("Parent directory missing: $normParent")
            if (!parentDoc.isDirectory) {
                throw IOException("Parent is not a directory: $normParent")
            }
            val existing = parentDoc.findFile(cleanName)
            val targetPath = ExplorerPathUtils.joinPath(normParent, cleanName)
            if (existing != null) {
                if (existing.isDirectory) {
                    uriCache[targetPath] = existing.uri
                    return@withContext toNode(existing, targetPath, cleanName, inspectNomedia = true)
                }
                throw IOException("A file named '$cleanName' already exists.")
            }
            val created = parentDoc.createDirectory(cleanName)
                ?: throw IOException("Failed to create SAF folder '$cleanName'.")
            uriCache[targetPath] = created.uri
            toNode(created, targetPath, created.name ?: cleanName, inspectNomedia = false)
        }

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        withContext(Dispatchers.IO) {
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
            if (normPath == "/") throw IOException("Root storage cannot be renamed.")
            val parentPath = ExplorerPathUtils.parentPath(normPath, rootPath)
                ?: throw IOException("Cannot resolve parent directory for $normPath")

            val doc = resolveDocument(normPath)
                ?: throw FileNotFoundException("Entry not found: $normPath")
            val currentName = doc.name ?: normPath.substringAfterLast('/')
            if (currentName == cleanName) {
                return@withContext toNode(doc, normPath, cleanName, inspectNomedia = true)
            }

            val parentDoc = resolveDocument(parentPath)
            val isCaseOnly = currentName.equals(cleanName, ignoreCase = true)
            if (!isCaseOnly && parentDoc?.findFile(cleanName) != null) {
                throw IOException("Target '$cleanName' already exists.")
            }

            val renamedOk = runCatching { doc.renameTo(cleanName) }.getOrDefault(false)
            invalidatePrefix(normPath)
            val newPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
            if (renamedOk) {
                val updated = parentDoc?.findFile(cleanName) ?: doc
                uriCache[newPath] = updated.uri
                return@withContext toNode(updated, newPath, updated.name ?: cleanName, inspectNomedia = true)
            }

            // Fallback when an SAF provider rejects renameTo (e.g., case-only rename)
            if (!doc.isDirectory) {
                return@withContext ExplorerStreamTransfer.copyMoveBetweenFileSystems(
                    sourceFs = this@SafFileSystem,
                    sourcePath = normPath,
                    targetFs = this@SafFileSystem,
                    targetParentPath = parentPath,
                    targetName = cleanName,
                    move = true,
                    overwrite = isCaseOnly
                )
            }
            throw IOException("Storage provider rejected renaming folder '$currentName'.")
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
        val normTargetParent = ExplorerPathUtils.normalizeVirtualPath(targetParentPath)
        val result = ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = this,
            targetParentPath = normTargetParent,
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
        invalidatePrefix(result.path)
        uriCache[result.path] = Uri.parse(result.uriString)
        return result
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val normPath = ExplorerPathUtils.normalizeVirtualPath(path)
            if (normPath == "/") throw IOException("Cannot delete SAF mount root.")
            val doc = resolveDocument(normPath) ?: return@withContext false
            if (doc.isDirectory && !recursive && doc.listFiles().isNotEmpty()) {
                return@withContext false
            }
            val deleted = doc.delete()
            if (deleted) {
                invalidatePrefix(normPath)
            }
            deleted
        }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        runCatching {
            val rootUri = rootDocument().uri
            context.contentResolver.openFileDescriptor(rootUri, "r")?.use { pfd ->
                val vfs = Os.fstatvfs(pfd.fileDescriptor)
                val total = vfs.f_blocks * vfs.f_frsize
                val avail = vfs.f_bavail * vfs.f_frsize
                if (total > 0L) {
                    ExplorerStorageQuota(
                        totalBytes = total,
                        usedBytes = (total - avail).coerceAtLeast(0L),
                        availableBytes = avail.coerceAtLeast(0L)
                    )
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun resolveDocument(virtualPath: String): DocumentFile? {
        val normPath = ExplorerPathUtils.normalizeVirtualPath(virtualPath)
        val root = rootDocument()
        if (normPath == "/") return root

        uriCache[normPath]?.let { cachedUri ->
            val cachedDoc = DocumentFile.fromTreeUri(context, cachedUri)
                ?: DocumentFile.fromSingleUri(context, cachedUri)
            if (cachedDoc != null && cachedDoc.exists()) {
                return cachedDoc
            }
            uriCache.remove(normPath)
        }

        val segments = normPath.trim('/').split('/').filter { it.isNotBlank() }
        var current: DocumentFile = root
        var runningPath = ""
        for (segment in segments) {
            val next = current.findFile(segment) ?: return null
            runningPath = "$runningPath/$segment"
            uriCache[runningPath] = next.uri
            current = next
        }
        return current
    }

    private fun invalidatePrefix(virtualPath: String) {
        val norm = ExplorerPathUtils.normalizeVirtualPath(virtualPath)
        val prefix = if (norm == "/") "/" else "$norm/"
        val keys = uriCache.keys.filter { it == norm || it.startsWith(prefix) }
        keys.forEach { uriCache.remove(it) }
    }

    private fun toNode(
        doc: DocumentFile,
        virtualPath: String,
        resolvedName: String,
        inspectNomedia: Boolean
    ): ExplorerNode {
        val isDir = doc.isDirectory
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(resolvedName, isDir)
        val mime = doc.type?.takeIf { it.isNotBlank() }
            ?: ExplorerPathUtils.guessMimeType(resolvedName, isDir)
        val hasNomedia = if (isDir && inspectNomedia) {
            runCatching { doc.findFile(".nomedia") != null }.getOrDefault(false)
        } else {
            false
        }
        return ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = virtualPath,
            name = resolvedName,
            kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = if (isDir) 0L else doc.length().coerceAtLeast(0L),
            lastModifiedMs = doc.lastModified().coerceAtLeast(0L),
            mimeType = mime,
            extension = ext,
            uriString = doc.uri.toString(),
            isHidden = resolvedName.startsWith("."),
            hasNomediaSentinel = hasNomedia,
            isReadable = doc.canRead(),
            isWritable = doc.canWrite(),
            childCountHint = null,
            permissionsLabel = buildString {
                val r = if (doc.canRead()) 'r' else '-'
                val w = if (doc.canWrite()) 'w' else '-'
                val x = if (isDir) 'x' else '-'
                append(r).append(w).append(x)
                append(r).append(w).append(x)
                append("---")
            }
        )
    }
}
