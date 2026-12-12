package com.danielsapps.suite1337.core.remote.sync

internal data class RemoteSyncFileEntry(
    val relativePath: String,
    val remotePath: String,
    val remoteId: String,
    val remoteTargetKey: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val sha1Hex: String?,
    val checksumSha256: String? = null,
    val etagOrRevision: String?,
    val isHidden: Boolean,
    val insideNomediaFolder: Boolean
) {
    val fileName: String
        get() = relativePath.substringAfterLast('/')

    fun toRevisionToken(): String {
        val rev = etagOrRevision?.takeIf { it.isNotBlank() }
        if (rev != null) return "rev:$rev"
        val id = remoteId.takeIf { it.isNotBlank() } ?: remotePath
        return "id:$id"
    }
}

internal data class RemoteScanSnapshot(
    val files: List<RemoteSyncFileEntry>,
    val rootExists: Boolean,
    val existingDirectories: Set<String> = emptySet()
)
