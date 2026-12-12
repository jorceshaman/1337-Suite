package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.SafFileSystem
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class TrashedMediaItem(
    val id: String,
    val originalDisplayName: String,
    val originalRelativePath: String,
    val mimeType: String,
    val extension: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val dateTakenMs: Long,
    val trashedAtMs: Long,
    val expiresAtMs: Long,
    val binFilePath: String,
    val originalAbsolutePath: String = "",
    val originalSafTreeUri: String = "",
    val originalSafRelativeDir: String = ""
) {
    val binUri: Uri get() = Uri.fromFile(File(binFilePath))

    fun daysRemaining(nowMs: Long = System.currentTimeMillis()): Int {
        val remMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
        return ((remMs + 86_399_999L) / 86_400_000L).toInt()
    }
}

data class MoveToTrashResult(
    val backedUpCount: Int,
    val deletedOriginalsCount: Int,
    val pendingDeleteIntentSender: IntentSender? = null,
    val pendingDeleteCount: Int = 0,
    val pendingRollbackEntryIds: List<String> = emptyList(),
    val failures: List<Pair<GalleryMediaItem, String>> = emptyList()
)

data class ExplorerTrashResult(
    val trashedCount: Int,
    val deletedLocalPaths: List<String> = emptyList(),
    val failures: List<Pair<String, String>> = emptyList()
)

/**
 * Toggleable App Recycle Bin (`filesDir/recycle_bin/`).
 *
 * When enabled in Settings, copies items into app-private storage with sidecar JSON metadata
 * before deleting the MediaStore originals (via [GalleryFileOperations.deleteItems]).
 * Supports restoring back to original folder, permanent deletion, emptying trash, and auto-expiry.
 */
class RecycleBinManager(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val fileOps: GalleryFileOperations
) {
    private val binDir: File
        get() = File(context.filesDir, "recycle_bin").apply { mkdirs() }

    private val binMutex = Mutex()

    private val _trashedItems = MutableStateFlow<List<TrashedMediaItem>>(emptyList())
    val trashedItems: StateFlow<List<TrashedMediaItem>> = _trashedItems.asStateFlow()

    suspend fun refresh(): List<TrashedMediaItem> = withContext(Dispatchers.IO) {
        binMutex.withLock {
            val items = loadAllTrashedItems()
            _trashedItems.value = items
            items
        }
    }

    suspend fun purgeExpired(retentionDays: Int): Int = withContext(Dispatchers.IO) {
        binMutex.withLock {
            val now = System.currentTimeMillis()
            val maxAgeMs = retentionDays.coerceAtLeast(1) * 86_400_000L
            var removed = 0
            for (item in loadAllTrashedItems()) {
                val expired = now >= item.expiresAtMs || (now - item.trashedAtMs) > maxAgeMs
                if (expired) {
                    deleteBinEntry(item.id)
                    removed++
                }
            }
            _trashedItems.value = loadAllTrashedItems()
            removed
        }
    }

    suspend fun moveToTrash(
        items: List<GalleryMediaItem>,
        retentionDays: Int
    ): MoveToTrashResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext MoveToTrashResult(0, 0)

        val now = System.currentTimeMillis()
        val expiresAt = now + retentionDays.coerceAtLeast(1) * 86_400_000L
        val backedUp = mutableListOf<GalleryMediaItem>()
        val entryIdsByItemId = LinkedHashMap<String, String>()
        val failures = mutableListOf<Pair<GalleryMediaItem, String>>()

        binMutex.withLock {
            for (item in items) {
                val entryId = UUID.randomUUID().toString()
                val safeExt = item.extension.ifBlank { if (item.isVideo) "mp4" else "jpg" }
                val dataFile = File(binDir, "$entryId.$safeExt")
                val metaFile = File(binDir, "$entryId.json")

                try {
                    val input = storage.openInputStream(item.uri)
                        ?: throw IllegalStateException("Cannot read ${item.displayName}")
                    var bytesCopied = 0L
                    input.use { src ->
                        dataFile.outputStream().use { dst ->
                            bytesCopied = src.copyTo(dst, bufferSize = 64 * 1024)
                        }
                    }
                    val copiedSize = dataFile.length()
                    if (!dataFile.exists() ||
                        copiedSize <= 0L ||
                        bytesCopied != copiedSize ||
                        (item.sizeBytes > 0L && copiedSize != item.sizeBytes)
                    ) {
                        throw IOException("Verified trash backup size mismatch for ${item.displayName}")
                    }
                    val meta = JSONObject().apply {
                        put("id", entryId)
                        put("originalDisplayName", item.displayName)
                        put("originalRelativePath", item.relativePath)
                        put("mimeType", item.mimeType)
                        put("extension", safeExt)
                        put("isVideo", item.isVideo)
                        put("sizeBytes", copiedSize)
                        put("dateTakenMs", item.dateTakenMs)
                        put("trashedAtMs", now)
                        put("expiresAtMs", expiresAt)
                        put("binFilePath", dataFile.absolutePath)
                    }
                    metaFile.writeText(meta.toString())
                    backedUp += item
                    entryIdsByItemId[item.id] = entryId
                } catch (t: Throwable) {
                    dataFile.delete()
                    metaFile.delete()
                    failures += item to (t.message ?: t.javaClass.simpleName)
                }
            }

            _trashedItems.value = loadAllTrashedItems()
        }

        if (backedUp.isEmpty()) {
            return@withContext MoveToTrashResult(
                backedUpCount = 0,
                deletedOriginalsCount = 0,
                failures = failures
            )
        }

        val deleteResult = fileOps.deleteItems(backedUp)
        // Only content:// items whose originals require user confirmation via IntentSender
        // should be rolled back if the user cancels the system delete dialog.
        val pendingRollbackIds = if (deleteResult.pendingDeleteIntentSender != null) {
            backedUp
                .filter { it.uri.scheme == "content" }
                .mapNotNull { entryIdsByItemId[it.id] }
        } else {
            emptyList()
        }
        MoveToTrashResult(
            backedUpCount = backedUp.size,
            deletedOriginalsCount = deleteResult.deletedDirectlyCount,
            pendingDeleteIntentSender = deleteResult.pendingDeleteIntentSender,
            pendingDeleteCount = deleteResult.pendingDeleteCount,
            pendingRollbackEntryIds = pendingRollbackIds,
            failures = failures
        )
    }

    /**
     * Rolls back staged trash backups when the user cancels the system delete confirmation dialog,
     * preventing duplicate full-size copies from remaining in `filesDir/recycle_bin/`.
     */
    suspend fun rollbackPendingTrash(entryIds: Collection<String>): Int {
        if (entryIds.isEmpty()) return 0
        return permanentlyDelete(entryIds)
    }

    /**
     * Moves File Explorer nodes (files and recursively expanded directories) into the
     * Recycle Bin before deleting the originals via the active [ExplorerFileSystem].
     * Preserves original absolute paths / SAF tree relative dirs so restore puts files back in place.
     */
    suspend fun moveExplorerNodesToTrash(
        nodes: List<ExplorerNode>,
        resolveFs: (mountId: String) -> ExplorerFileSystem?,
        retentionDays: Int
    ): ExplorerTrashResult = withContext(Dispatchers.IO) {
        if (nodes.isEmpty()) return@withContext ExplorerTrashResult(0)

        binMutex.withLock {
            val now = System.currentTimeMillis()
            val expiresAt = now + retentionDays.coerceAtLeast(1) * 86_400_000L
            var trashedCount = 0
            val deletedLocalPaths = mutableListOf<String>()
            val failures = mutableListOf<Pair<String, String>>()

            suspend fun expandFiles(
                fs: ExplorerFileSystem,
                node: ExplorerNode,
                outFiles: MutableList<ExplorerNode>,
                outDirsPostOrder: MutableList<ExplorerNode>
            ) {
                if (!node.isDirectory) {
                    outFiles += node
                    return
                }
                val children = fs.listDirectory(node.path, includeHidden = true)
                for (child in children) {
                    expandFiles(fs, child, outFiles, outDirsPostOrder)
                }
                outDirsPostOrder += node
            }

            for (rootNode in nodes) {
                val fs = resolveFs(rootNode.mountId)
                if (fs == null) {
                    failures += rootNode.name to "Storage mount is unavailable."
                    continue
                }

                val filesToTrash = mutableListOf<ExplorerNode>()
                val dirsPostOrder = mutableListOf<ExplorerNode>()
                val expandFailed = runCatching {
                    expandFiles(fs, rootNode, filesToTrash, dirsPostOrder)
                }.exceptionOrNull()
                if (expandFailed != null) {
                    failures += rootNode.name to (expandFailed.message ?: "Failed to read folder contents.")
                    continue
                }

                var rootHasFileFailures = false
                for (fileNode in filesToTrash) {
                    val entryId = UUID.randomUUID().toString()
                    val safeExt = fileNode.extension.ifBlank { "bin" }
                    val dataFile = File(binDir, "$entryId.$safeExt")
                    val metaFile = File(binDir, "$entryId.json")

                    try {
                        var bytesCopied = 0L
                        fs.openInputStream(fileNode.path).use { src ->
                            dataFile.outputStream().use { dst ->
                                bytesCopied = src.copyTo(dst, bufferSize = 64 * 1024)
                            }
                        }
                        if (fileNode.sizeBytes > 0L && bytesCopied != fileNode.sizeBytes) {
                            throw IOException("Verified backup mismatch for ${fileNode.name}")
                        }

                        val parentVirt = ExplorerPathUtils.parentPath(fileNode.path, fs.rootPath).orEmpty()
                        val isLocal = fs.providerType == ExplorerProviderType.LOCAL_DIRECT
                        val safTreeUri = (fs as? SafFileSystem)?.treeUri?.toString().orEmpty()
                        val meta = JSONObject().apply {
                            put("id", entryId)
                            put("originalDisplayName", fileNode.name)
                            put("originalRelativePath", parentVirt.trimStart('/'))
                            put("mimeType", fileNode.mimeType.ifBlank { "application/octet-stream" })
                            put("extension", safeExt)
                            put("isVideo", fileNode.isVideo)
                            put("sizeBytes", dataFile.length())
                            put("dateTakenMs", fileNode.lastModifiedMs)
                            put("trashedAtMs", now)
                            put("expiresAtMs", expiresAt)
                            put("binFilePath", dataFile.absolutePath)
                            if (isLocal) {
                                put("originalAbsolutePath", fileNode.path)
                            }
                            if (safTreeUri.isNotBlank()) {
                                put("originalSafTreeUri", safTreeUri)
                                put("originalSafRelativeDir", parentVirt)
                            }
                        }
                        metaFile.writeText(meta.toString())

                        val deleted = fs.delete(fileNode.path, recursive = false)
                        if (!deleted) {
                            throw IOException("Could not delete original ${fileNode.name}")
                        }
                        if (isLocal) {
                            deletedLocalPaths += fileNode.path
                        }
                        trashedCount++
                    } catch (t: Throwable) {
                        dataFile.delete()
                        metaFile.delete()
                        rootHasFileFailures = true
                        failures += fileNode.name to (t.message ?: t.javaClass.simpleName)
                    }
                }

                if (!rootHasFileFailures && dirsPostOrder.isNotEmpty()) {
                    for (dirNode in dirsPostOrder) {
                        runCatching { fs.delete(dirNode.path, recursive = false) }
                    }
                }
            }

            _trashedItems.value = loadAllTrashedItems()
            ExplorerTrashResult(
                trashedCount = trashedCount,
                deletedLocalPaths = deletedLocalPaths,
                failures = failures
            )
        }
    }

    suspend fun restoreItem(item: TrashedMediaItem): Uri = withContext(Dispatchers.IO) {
        binMutex.withLock {
            val binFile = File(item.binFilePath)
            require(binFile.exists()) { "Trashed file no longer exists on disk." }

            if (item.originalAbsolutePath.isNotBlank()) {
                val restoredLocal = runCatching {
                    restoreToDirectPath(binFile, item)
                }.getOrNull()
                if (restoredLocal != null) {
                    deleteBinEntry(item.id)
                    _trashedItems.value = loadAllTrashedItems()
                    return@withLock restoredLocal
                }
            }

            if (item.originalSafTreeUri.isNotBlank()) {
                val restoredSaf = runCatching {
                    restoreToSafTree(binFile, item)
                }.getOrNull()
                if (restoredSaf != null) {
                    deleteBinEntry(item.id)
                    _trashedItems.value = loadAllTrashedItems()
                    return@withLock restoredSaf
                }
            }

            val restoredUri = storage.insertFileIntoMediaStore(
                sourceFile = binFile,
                displayName = item.originalDisplayName,
                mimeType = item.mimeType,
                explicitRelativePath = item.originalRelativePath.takeIf { it.isNotBlank() },
                dateTakenMs = item.dateTakenMs.takeIf { it > 0L }
            )
            deleteBinEntry(item.id)
            _trashedItems.value = loadAllTrashedItems()
            restoredUri
        }
    }

    private fun restoreToDirectPath(binFile: File, item: TrashedMediaItem): Uri {
        val original = File(item.originalAbsolutePath)
        val parent = original.parentFile ?: throw IOException("Missing parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Cannot recreate ${parent.absolutePath}")
        }
        val target = resolveAvailableLocalTarget(parent, item.originalDisplayName)
        binFile.inputStream().use { input ->
            target.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        if (target.length() != binFile.length()) {
            target.delete()
            throw IOException("Restored file verification failed")
        }
        if (item.dateTakenMs > 0L) {
            target.setLastModified(item.dateTakenMs)
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        }
        return Uri.fromFile(target)
    }

    private fun restoreToSafTree(binFile: File, item: TrashedMediaItem): Uri {
        val treeUri = Uri.parse(item.originalSafTreeUri)
        var current = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("SAF tree unavailable")
        val segments = item.originalSafRelativeDir.trim('/').split('/').filter { it.isNotBlank() }
        for (segment in segments) {
            current = current.findFile(segment) ?: current.createDirectory(segment)
                ?: throw IOException("Unable to recreate SAF directory $segment")
        }
        val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(item.originalDisplayName, isDirectory = false)
        var candidateName = item.originalDisplayName
        var suffix = 1
        while (current.findFile(candidateName) != null) {
            candidateName = if (ext.isBlank()) "${stem}_$suffix" else "${stem}_$suffix.$ext"
            suffix++
        }
        val created = current.createFile(item.mimeType.ifBlank { "application/octet-stream" }, candidateName)
            ?: throw IOException("Unable to create SAF file $candidateName")
        try {
            val out = context.contentResolver.openOutputStream(created.uri)
                ?: throw IOException("Cannot open SAF output stream")
            out.use { output ->
                binFile.inputStream().use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            return created.uri
        } catch (t: Throwable) {
            runCatching { created.delete() }
            throw t
        }
    }

    private fun resolveAvailableLocalTarget(parent: File, originalName: String): File {
        val candidate = File(parent, originalName)
        if (!candidate.exists()) return candidate
        val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(originalName, isDirectory = false)
        var index = 1
        while (true) {
            val name = if (ext.isBlank()) "${stem}_$index" else "${stem}_$index.$ext"
            val next = File(parent, name)
            if (!next.exists()) return next
            index++
        }
    }

    suspend fun permanentlyDelete(ids: Collection<String>): Int = withContext(Dispatchers.IO) {
        binMutex.withLock {
            var deleted = 0
            ids.forEach { id ->
                if (deleteBinEntry(id)) deleted++
            }
            _trashedItems.value = loadAllTrashedItems()
            deleted
        }
    }

    suspend fun emptyTrash(): Int = withContext(Dispatchers.IO) {
        binMutex.withLock {
            val all = loadAllTrashedItems()
            var deleted = 0
            all.forEach { item ->
                if (deleteBinEntry(item.id)) deleted++
            }
            // Remove any orphaned files in binDir while serialized under binMutex
            binDir.listFiles()?.forEach { it.delete() }
            _trashedItems.value = emptyList()
            deleted
        }
    }

    private fun deleteBinEntry(id: String): Boolean {
        val metaFile = File(binDir, "$id.json")
        var deletedAny = false
        if (metaFile.exists()) {
            runCatching {
                val json = JSONObject(metaFile.readText())
                val path = json.optString("binFilePath", "")
                if (path.isNotBlank()) {
                    File(path).delete()
                }
            }
            if (metaFile.delete()) deletedAny = true
        }
        binDir.listFiles { _, name -> name.startsWith("$id.") }?.forEach {
            if (it.delete()) deletedAny = true
        }
        return deletedAny
    }

    private fun loadAllTrashedItems(): List<TrashedMediaItem> {
        val metaFiles = binDir.listFiles { _, name -> name.endsWith(".json") } ?: return emptyList()
        val list = mutableListOf<TrashedMediaItem>()
        for (metaFile in metaFiles) {
            runCatching {
                val json = JSONObject(metaFile.readText())
                val binPath = json.getString("binFilePath")
                val binFile = File(binPath)
                if (!binFile.exists()) {
                    metaFile.delete()
                    return@runCatching
                }
                list += TrashedMediaItem(
                    id = json.getString("id"),
                    originalDisplayName = json.getString("originalDisplayName"),
                    originalRelativePath = json.optString("originalRelativePath", ""),
                    mimeType = json.optString("mimeType", "application/octet-stream"),
                    extension = json.optString("extension", binFile.extension),
                    isVideo = json.optBoolean("isVideo", false),
                    sizeBytes = json.optLong("sizeBytes", binFile.length()),
                    dateTakenMs = json.optLong("dateTakenMs", 0L),
                    trashedAtMs = json.optLong("trashedAtMs", binFile.lastModified()),
                    expiresAtMs = json.optLong("expiresAtMs", binFile.lastModified() + 30L * 86_400_000L),
                    binFilePath = binPath,
                    originalAbsolutePath = json.optString("originalAbsolutePath", ""),
                    originalSafTreeUri = json.optString("originalSafTreeUri", ""),
                    originalSafRelativeDir = json.optString("originalSafRelativeDir", "")
                )
            }
        }
        return list.sortedByDescending { it.trashedAtMs }
    }
}
