package com.danielsapps.suite1337.core.remote.provider

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

enum class SyncItemKind {
    FILE,
    FOLDER
}

data class SyncRemoteItem(
    val providerId: String,
    val remoteId: String,
    val path: String,
    val name: String,
    val kind: SyncItemKind,
    val sizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
    val createdAtMs: Long = lastModifiedMs,
    val mimeType: String = "application/octet-stream",
    val checksumSha1: String? = null,
    val checksumSha256: String? = null,
    val etagOrRevision: String? = null,
    val isFavorite: Boolean = false,
    val isTrashed: Boolean = false,
    val parentIdOrPath: String? = null
) {
    val isFolder: Boolean
        get() = kind == SyncItemKind.FOLDER

    val isFile: Boolean
        get() = kind == SyncItemKind.FILE
}

enum class SyncChangeType {
    UPSERT,
    DELETED
}

data class SyncChangeRecord(
    val changeType: SyncChangeType,
    val remoteId: String,
    val path: String,
    val item: SyncRemoteItem? = null,
    val changedAtMs: Long = 0L
)

data class SyncListingRequest(
    val parentPathOrId: String = "/",
    val cursorOrChangeToken: String? = null,
    val pageToken: String? = null,
    val pageSize: Int = 200,
    val includeHidden: Boolean = false,
    val recursive: Boolean = false
)

data class SyncListingPage(
    val items: List<SyncRemoteItem>,
    val changes: List<SyncChangeRecord> = emptyList(),
    val nextPageToken: String? = null,
    val nextChangeToken: String? = null,
    val isDeltaResult: Boolean = false
)

data class SyncUploadMetadata(
    val targetParentPathOrId: String = "/",
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    val totalBytes: Long = -1L,
    val lastModifiedMs: Long = System.currentTimeMillis(),
    val createdAtMs: Long = lastModifiedMs,
    val sha1Hex: String? = null,
    val sha256Hex: String? = null,
    val deviceAssetId: String? = null,
    val overwriteExisting: Boolean = true,
    val resumableSessionUri: String? = null,
    val resumeOffsetBytes: Long = 0L,
    val onSessionCheckpoint: (suspend (bytesWritten: Long, resumableSessionUri: String?, sessionCreatedAtMs: Long) -> Unit)? = null
)

data class SyncUploadResult(
    val item: SyncRemoteItem,
    val bytesUploaded: Long,
    val wasDeduplicated: Boolean = false,
    val activeTierLabel: String? = null
)

data class SyncProviderQuota(
    val usedBytes: Long?,
    val totalBytes: Long?,
    val availableBytes: Long?,
    val note: String? = null
) {
    val effectiveAvailableBytes: Long?
        get() = availableBytes ?: if (totalBytes != null && usedBytes != null) {
            (totalBytes - usedBytes).coerceAtLeast(0L)
        } else {
            null
        }
}

/**
 * Unified stream-based contract shared across self-hosted servers (Immich), network shares (SMB),
 * cloud drives (Google Drive), local folders ([LocalStorageSyncProvider]), and `FolderSyncEngine`.
 *
 * Pure-Kotlin path/ID strings keep all provider logic runnable directly in JVM unit tests.
 */
interface SyncStorageProvider {
    val providerId: String
    val displayName: String
    val remoteServiceId: RemoteServiceId?
        get() = null

    suspend fun listChangesOrChildren(request: SyncListingRequest = SyncListingRequest()): SyncListingPage

    suspend fun statRemote(remotePathOrId: String): SyncRemoteItem?

    suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long

    /**
     * Reads up to [length] bytes starting at [offsetBytes] for fast `192 KiB` 3-point sample
     * hashing. Implementations backed by random-access/Range/SMB should override this to avoid
     * downloading past [length] bytes.
     */
    suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean = { false }
    ): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream(length)
        val stopSignal = WindowReadCompleteException()
        val bounded = object : OutputStream() {
            override fun write(b: Int) {
                if (out.size() >= length) throw stopSignal
                out.write(b)
                if (out.size() >= length) throw stopSignal
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                val rem = length - out.size()
                if (rem <= 0) throw stopSignal
                val take = minOf(rem, len)
                if (take > 0) out.write(b, off, take)
                if (out.size() >= length) throw stopSignal
            }
        }
        try {
            downloadStream(
                remotePathOrId = remotePathOrId,
                output = bounded,
                offsetBytes = offsetBytes.coerceAtLeast(0L),
                isCancelled = isCancelled,
            )
        } catch (_: WindowReadCompleteException) {
            // Expected early stop once the requested window is full.
        }
        return out.toByteArray()
    }

    suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): SyncUploadResult

    suspend fun createRemoteFolder(parentPathOrId: String, folderName: String): SyncRemoteItem

    suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean = false): Boolean

    suspend fun fetchQuota(): SyncProviderQuota?
}

private class WindowReadCompleteException : RuntimeException()

/**
 * Thread-safe registry of active [SyncStorageProvider] implementations keyed by [SyncStorageProvider.providerId].
 */
class SyncStorageProviderRegistry {
    private val providersById = ConcurrentHashMap<String, SyncStorageProvider>()

    fun register(provider: SyncStorageProvider) {
        providersById[provider.providerId] = provider
    }

    fun unregister(providerId: String) {
        providersById.remove(providerId)
    }

    fun getById(providerId: String): SyncStorageProvider? = providersById[providerId]

    fun getByService(serviceId: RemoteServiceId): SyncStorageProvider? =
        providersById.values.firstOrNull { it.remoteServiceId == serviceId }

    fun allProviders(): List<SyncStorageProvider> = providersById.values.sortedBy { it.providerId }
}
