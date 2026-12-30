package com.danielsapps.suite1337.core.gallery

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.danielsapps.suite1337.core.explorer.ExplorerBatchTransferEngine
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class FileTransferDestinationWriters(
    private val context: Context?,
    private val mountRegistryProvider: (() -> MountRegistry)?,
    private val notificationController: TransferProgressNotificationController?,
    private val localFileUriResolver: (File) -> Uri = { Uri.fromFile(it) }
) {
    suspend fun dispatchCopySingleItem(
        item: GalleryMediaItem,
        destination: TransferDestination,
        sessionId: String,
        cancelFlag: AtomicBoolean,
        touchedHiddenLocal: AtomicBoolean,
        targetFileNameOverride: String? = null,
        onItemBytes: (Long) -> Unit
    ): Uri = when (destination) {
        is TransferDestination.LocalDirectory -> {
            if (FileTransferManager.isHiddenOrNomediaDirectory(destination.directory)) touchedHiddenLocal.set(true)
            copyItemToLocalDirectory(item, destination.directory, sessionId, cancelFlag, targetFileNameOverride, onItemBytes)
        }
        is TransferDestination.SafTreeDirectory ->
            copyItemToSafTree(item, destination.treeOrDocUri, sessionId, cancelFlag, targetFileNameOverride, onItemBytes)
        is TransferDestination.ExplorerMountDirectory ->
            copyItemToExplorerMount(item, destination.mountId, destination.remotePath, sessionId, cancelFlag, targetFileNameOverride, onItemBytes)
    }

    suspend fun tryServerSideTransfer(
        item: GalleryMediaItem,
        targetMountId: String,
        targetParentPath: String,
        move: Boolean
    ): Pair<Uri, com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats>? {
        if (!isRemoteSchemeUri(item.uri)) return null
        val (srcMountId, srcPath) = parseRemoteMountAndPath(item.uri) ?: return null
        val registry = mountRegistryProvider?.invoke() ?: return null
        val srcFs = registry.getFileSystem(srcMountId) ?: return null
        val dstFs = registry.getFileSystem(targetMountId) ?: return null
        val cleanName = ExplorerPathUtils.validateSingleName(item.displayName)
        var targetName = cleanName
        var attempt = 1
        while (dstFs.stat(ExplorerPathUtils.joinPath(targetParentPath, targetName)) != null && attempt < 500) {
            targetName = FileTransferManager.appendDuplicateSuffix(cleanName, attempt)
            attempt++
        }
        val result = if (move) {
            dstFs.moveOnServerWithStats(
                srcFs, srcPath, targetParentPath, targetName, overwrite = false,
                sourceIsDirectory = false, sourceSizeBytesHint = item.sizeBytes.coerceAtLeast(0L)
            )
        } else {
            dstFs.copyOnServerWithStats(
                srcFs, srcPath, targetParentPath, targetName, overwrite = false,
                sourceIsDirectory = false, sourceSizeBytesHint = item.sizeBytes.coerceAtLeast(0L)
            )
        }
        val resultNode = if (result.supported) result.node else null
        resultNode ?: return null
        val destUri = Uri.Builder().scheme("suite-mount").authority(targetMountId).path(resultNode.path).build()
        return destUri to result.stats
    }

    fun isRemoteSchemeUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        return scheme == "suite-mount" || scheme in REMOTE_SCHEMES || RemoteStreamUri.isRemoteUriString(uri.toString())
    }

    fun deleteRemoteUriDirectly(uri: Uri): Boolean {
        val (mountId, path) = parseRemoteMountAndPath(uri) ?: return false
        val registry = mountRegistryProvider?.invoke() ?: return false
        val fs = registry.getFileSystem(mountId) ?: return false
        return runBlocking(Dispatchers.IO) { fs.delete(path, recursive = true) }
    }

    private suspend fun copyItemToLocalDirectory(
        item: GalleryMediaItem,
        targetDir: File,
        sessionId: String,
        cancelFlag: AtomicBoolean,
        targetFileNameOverride: String?,
        onBytes: (Long) -> Unit
    ): Uri {
        val desiredName = targetFileNameOverride?.takeIf { it.isNotBlank() } ?: item.displayName
        val hasAllFiles = if (context != null) LocalDirectFileSystem.hasAllFilesAccess() else true
        val canWriteDirect = hasAllFiles || runCatching { targetDir.mkdirs(); targetDir.canWrite() }.getOrDefault(false)
        if (canWriteDirect) {
            if (!targetDir.exists() && !targetDir.mkdirs()) throw IOException("Could not create folder ${targetDir.absolutePath}")
            val finalFile = FileTransferManager.resolveNonCollidingChildFile(targetDir, desiredName)
            val tempFile = File(targetDir, ".${finalFile.name}.1337part")
            val cleanupKey = tempFile.absolutePath
            notificationController?.registerTempCleanup(sessionId, cleanupKey) { runCatching { tempFile.delete() } }
            try {
                val bytesCopied = if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
                    ExplorerBatchTransferEngine.copyLocalNioChunked(
                        srcFile = File(item.uri.path!!),
                        tempPartFile = tempFile,
                        checkActive = { if (cancelFlag.get()) throw CancellationException("Transfer cancelled") },
                        onProgress = { copied, _ -> onBytes(copied) }
                    )
                } else {
                    val input = openInputStream(item.uri) ?: throw IOException("Cannot read source file: ${item.displayName}")
                    var count: Long
                    input.use { src ->
                        FileOutputStream(tempFile).use { fos ->
                            count = ExplorerBatchTransferEngine.copyStreamWithProgress(src, fos, cancelFlag, onBytes)
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                    }
                    count
                }
                if (bytesCopied <= 0L && item.sizeBytes > 0L) throw IOException("Zero bytes copied for ${item.displayName}")
                // Assert exact byte length for remote sources + ZIP Central Directory for archive-like names
                // before the part file is renamed to its final name.
                com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity.verifyOrDelete(
                    tempFile, finalFile.name,
                    if (isRemoteSchemeUri(item.uri) && item.sizeBytes > 0L) item.sizeBytes else 0L
                )
                if (!tempFile.renameTo(finalFile)) {
                    ExplorerBatchTransferEngine.copyLocalNioChunked(tempFile, finalFile)
                    runCatching { tempFile.delete() }
                }
                if (item.dateTakenMs > 0L) runCatching { finalFile.setLastModified(item.dateTakenMs) }
            } catch (t: Throwable) {
                runCatching { tempFile.delete() }
                throw t
            } finally {
                notificationController?.unregisterTempCleanup(sessionId, cleanupKey)
            }
            if (context == null || FileTransferManager.isHiddenOrNomediaDirectory(targetDir)) return localFileUriResolver(finalFile)
            return scanFileAndGetUri(finalFile, item.mimeType) ?: localFileUriResolver(finalFile)
        }

        val storageRoot = Environment.getExternalStorageDirectory()
        val exactRelPath = FileTransferManager.computeRelativePathFromStorageRoot(targetDir, storageRoot)
            ?: throw SecurityException("Folder write access required for ${targetDir.absolutePath}")
        if (!FileTransferManager.canWriteViaMediaStoreRelativePath(targetDir, storageRoot)) {
            throw SecurityException("Grant All Files Access or pick a SAF folder for ${targetDir.absolutePath}")
        }
        return copyItemViaMediaStoreRelativePath(item, exactRelPath, sessionId, cancelFlag, desiredName, onBytes)
    }

    private suspend fun copyItemViaMediaStoreRelativePath(
        item: GalleryMediaItem,
        relativePath: String,
        sessionId: String,
        cancelFlag: AtomicBoolean,
        desiredName: String,
        onBytes: (Long) -> Unit
    ): Uri {
        val resolver = (context ?: throw IOException("Android context required for MediaStore copy")).contentResolver
        val topSegment = relativePath.trim('/').substringBefore('/').lowercase(Locale.US)
        val collectionUri = when {
            topSegment in setOf("dcim", "pictures") && item.isImage && !item.isRawOrExotic ->
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            topSegment in setOf("dcim", "movies") && item.isVideo ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            topSegment in setOf("music", "audiobooks", "podcasts", "ringtones", "notifications", "alarms") && item.isAudio ->
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, desiredName)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath.trimEnd('/') + "/")
            if (item.dateTakenMs > 0L && !item.isAudio) put(MediaStore.MediaColumns.DATE_TAKEN, item.dateTakenMs)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val insertedUri = resolver.insert(collectionUri, values)
            ?: resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Could not create MediaStore entry in $relativePath")
        val cleanupKey = insertedUri.toString()
        notificationController?.registerTempCleanup(sessionId, cleanupKey) { runCatching { resolver.delete(insertedUri, null, null) } }
        try {
            val input = openInputStream(item.uri) ?: throw IOException("Cannot read source file: ${item.displayName}")
            val output = resolver.openOutputStream(insertedUri) ?: throw IOException("Cannot open destination stream for ${item.displayName}")
            val bytesCopied = input.use { src -> output.use { dst -> ExplorerBatchTransferEngine.copyStreamWithProgress(src, dst, cancelFlag, onBytes) } }
            if (bytesCopied <= 0L && item.sizeBytes > 0L) throw IOException("Zero bytes copied for ${item.displayName}")
            resolver.update(insertedUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return insertedUri
        } catch (t: Throwable) {
            runCatching { resolver.delete(insertedUri, null, null) }
            throw t
        } finally {
            notificationController?.unregisterTempCleanup(sessionId, cleanupKey)
        }
    }

    private suspend fun copyItemToSafTree(
        item: GalleryMediaItem,
        treeOrDocUri: Uri,
        sessionId: String,
        cancelFlag: AtomicBoolean,
        targetFileNameOverride: String?,
        onBytes: (Long) -> Unit
    ): Uri {
        val ctx = context ?: throw IOException("Android context required for SAF copy")
        val resolver = ctx.contentResolver
        val parentDocUri = if (DocumentsContract.isDocumentUri(ctx, treeOrDocUri)) treeOrDocUri else {
            DocumentsContract.buildDocumentUriUsingTree(treeOrDocUri, DocumentsContract.getTreeDocumentId(treeOrDocUri))
        }
        val desiredName = targetFileNameOverride?.takeIf { it.isNotBlank() } ?: item.displayName
        val createdUri = DocumentsContract.createDocument(
            resolver, parentDocUri, item.mimeType.ifBlank { "application/octet-stream" }, desiredName
        ) ?: throw IOException("Could not create document in selected folder.")
        val cleanupKey = createdUri.toString()
        notificationController?.registerTempCleanup(sessionId, cleanupKey) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
        }
        try {
            val input = openInputStream(item.uri) ?: throw IOException("Cannot read source file: ${item.displayName}")
            val output = resolver.openOutputStream(createdUri) ?: throw IOException("Cannot open destination stream for ${item.displayName}")
            val bytesCopied = input.use { src -> output.use { dst -> ExplorerBatchTransferEngine.copyStreamWithProgress(src, dst, cancelFlag, onBytes) } }
            if (bytesCopied <= 0L && item.sizeBytes > 0L) throw IOException("Zero bytes copied for ${item.displayName}")
            return createdUri
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            throw t
        } finally {
            notificationController?.unregisterTempCleanup(sessionId, cleanupKey)
        }
    }

    private suspend fun copyItemToExplorerMount(
        item: GalleryMediaItem,
        mountId: String,
        remotePath: String,
        sessionId: String,
        cancelFlag: AtomicBoolean,
        targetFileNameOverride: String?,
        onBytes: (Long) -> Unit
    ): Uri {
        tryServerSideTransfer(item, mountId, remotePath, move = false)?.let { (uri, stats) ->
            val bytes = maxOf(item.sizeBytes, stats.logicalBytesProcessed).coerceAtLeast(0L)
            if (bytes > 0L) onBytes(bytes)
            return uri
        }
        val registry = mountRegistryProvider?.invoke() ?: throw IOException("Storage mount registry unavailable.")
        val fs = registry.getFileSystem(mountId) ?: throw IOException("Destination storage mount is not active.")
        val cleanName = ExplorerPathUtils.validateSingleName(targetFileNameOverride?.takeIf { it.isNotBlank() } ?: item.displayName)
        var targetName = cleanName
        var attempt = 1
        while (fs.stat(ExplorerPathUtils.joinPath(remotePath, targetName)) != null && attempt < 500) {
            targetName = FileTransferManager.appendDuplicateSuffix(cleanName, attempt)
            attempt++
        }
        val fullPath = ExplorerPathUtils.joinPath(remotePath, targetName)
        val input = openInputStream(item.uri) ?: throw IOException("Cannot read source file: ${item.displayName}")
        val cleanupKey = "remote:$mountId:$fullPath"
        notificationController?.registerTempCleanup(sessionId, cleanupKey) {
            runBlocking(Dispatchers.IO) { runCatching { fs.delete(fullPath, recursive = false) } }
        }
        val bytesCopied = try {
            input.use { src ->
                fs.openOutputStream(fullPath, item.mimeType.ifBlank { "application/octet-stream" }, append = false).use { out ->
                    val count = ExplorerBatchTransferEngine.copyStreamWithProgress(src, out, cancelFlag, onBytes)
                    out.flush()
                    count
                }
            }
        } catch (t: Throwable) {
            runCatching { fs.delete(fullPath, recursive = false) }
            throw t
        } finally {
            notificationController?.unregisterTempCleanup(sessionId, cleanupKey)
        }
        if (bytesCopied <= 0L && item.sizeBytes > 0L) {
            runCatching { fs.delete(fullPath, recursive = false) }
            throw IOException("Zero bytes copied for ${item.displayName}")
        }
        return Uri.Builder().scheme("suite-mount").authority(mountId).path(fullPath).build()
    }

    private fun parseRemoteMountAndPath(uri: Uri): Pair<String, String>? {
        val uriStr = uri.toString()
        if (uri.scheme.equals("suite-mount", ignoreCase = true)) {
            val mountId = uri.authority?.takeIf { it.isNotBlank() } ?: return null
            val path = uri.path?.takeIf { it.isNotBlank() } ?: return null
            return mountId to ExplorerPathUtils.normalizePath(path)
        }
        val parsed = RemoteStreamUri.parse(uriStr) ?: return null
        return parsed.mountId to ExplorerPathUtils.normalizePath(parsed.virtualPath)
    }

    private suspend fun scanFileAndGetUri(file: File, mimeType: String): Uri? {
        val ctx = context ?: return null
        return withTimeoutOrNull(2_500L) {
            suspendCancellableCoroutine { cont ->
                MediaScannerConnection.scanFile(ctx, arrayOf(file.absolutePath), arrayOf(mimeType)) { _, uri ->
                    if (cont.isActive) cont.resume(uri)
                }
            }
        }
    }

    private fun openInputStream(uri: Uri): InputStream? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) return File(uri.path!!).inputStream()
        return context?.contentResolver?.openInputStream(uri)
    }

    companion object {
        private val REMOTE_SCHEMES = setOf(
            "smb", "cifs", "sftp", "ftps", "webdav", "webdavs", "nextcloud",
            "cloud", "gdrive", "dropbox", "onedrive", "box", "s3"
        )
    }
}
