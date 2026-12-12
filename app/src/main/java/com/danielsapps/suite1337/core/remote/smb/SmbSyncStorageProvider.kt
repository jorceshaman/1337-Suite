package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [SyncStorageProvider] bridge for configured SMB2/SMB3 shares, integrated into
 * `SyncStorageProviderRegistry`, `FolderSyncEngine`, and **Remote Servers**.
 */
class SmbSyncStorageProvider(
    private val client: SmbStorageClient,
    override val providerId: String = "smb",
    override val displayName: String = "SMB Share"
) : SyncStorageProvider {

    override val remoteServiceId: RemoteServiceId = RemoteServiceId.SMB

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage =
        withContext(Dispatchers.IO) {
            val parentPath = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
            val collected = ArrayList<SyncRemoteItem>()
            if (request.recursive) {
                val queue = ArrayDeque<String>()
                queue.addLast(parentPath)
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    val children = client.listDirectory(current, includeHidden = request.includeHidden)
                    for (child in children) {
                        collected += child.toSyncRemoteItem(current)
                        if (child.isDirectory) {
                            queue.addLast(child.path)
                        }
                    }
                }
            } else {
                val children = client.listDirectory(parentPath, includeHidden = request.includeHidden)
                children.forEach { child ->
                    collected += child.toSyncRemoteItem(parentPath)
                }
            }
            SyncListingPage(items = collected)
        }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? =
        withContext(Dispatchers.IO) {
            val node = client.stat(remotePathOrId) ?: return@withContext null
            val parent = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
            node.toSyncRemoteItem(parent)
        }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        client.downloadPipelinedToStream(
            virtualPath = remotePathOrId,
            output = output,
            offsetBytes = offsetBytes,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    override suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean
    ): ByteArray = withContext(Dispatchers.IO) {
        if (length <= 0 || isCancelled()) return@withContext ByteArray(0)
        client.withThumbnailSmbFile(virtualPath = remotePathOrId) { smbFile, _, maxReadStep ->
            val buf = ByteArray(length)
            var filled = 0
            var pos = offsetBytes.coerceAtLeast(0L)
            while (filled < length) {
                if (isCancelled()) throw CancellationException("SMB window read cancelled")
                val want = minOf(length - filled, maxReadStep.coerceAtLeast(1))
                val n = smbFile.read(buf, pos, filled, want)
                if (n <= 0) break
                filled += n
                pos += n
            }
            if (filled == buf.size) buf else buf.copyOf(filled)
        } ?: ByteArray(0)
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = withContext(Dispatchers.IO) {
        val parentPath = ExplorerPathUtils.normalizePath(metadata.targetParentPathOrId.ifBlank { "/" })
        val (node, tierLabel) = client.uploadAtomicFromStream(
            targetParentVirtualPath = parentPath,
            fileName = metadata.fileName,
            input = input,
            totalBytesHint = metadata.totalBytes,
            overwriteExisting = metadata.overwriteExisting,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
        SyncUploadResult(
            item = node.toSyncRemoteItem(parentPath),
            bytesUploaded = node.sizeBytes,
            wasDeduplicated = false,
            activeTierLabel = tierLabel
        )
    }

    override suspend fun createRemoteFolder(
        parentPathOrId: String,
        folderName: String
    ): SyncRemoteItem = withContext(Dispatchers.IO) {
        val parentPath = ExplorerPathUtils.normalizePath(parentPathOrId.ifBlank { "/" })
        val node = client.createDirectory(parentPath, folderName)
        node.toSyncRemoteItem(parentPath)
    }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(remotePathOrId, recursive = true) }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        val q = client.getStorageQuota() ?: return@withContext null
        SyncProviderQuota(
            usedBytes = q.usedBytes,
            totalBytes = q.totalBytes,
            availableBytes = q.availableBytes,
            note = "SMB Share Quota"
        )
    }

    private fun ExplorerNode.toSyncRemoteItem(parentPath: String): SyncRemoteItem =
        SyncRemoteItem(
            providerId = providerId,
            remoteId = path,
            path = path,
            name = name,
            kind = if (isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            createdAtMs = lastModifiedMs,
            mimeType = mimeType,
            parentIdOrPath = parentPath
        )
}
