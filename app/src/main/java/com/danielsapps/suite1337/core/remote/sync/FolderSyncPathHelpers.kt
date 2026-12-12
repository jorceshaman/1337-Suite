package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.security.Hashing
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Resolves the provider for [profile] by explicit id first, then by remote service. */
internal fun SyncStorageProviderRegistry.resolveProviderFor(profile: SyncProfile): SyncStorageProvider? {
    getById(profile.remoteProviderId)?.let { return it }
    return profile.remoteServiceId?.let { getByService(it) }
}

internal fun toRemoteRelativePath(
    remoteRoot: String,
    item: SyncRemoteItem,
    isImmich: Boolean
): String? {
    val normItemPath = ExplorerPathUtils.normalizePath(item.path)
    if (normItemPath == remoteRoot) return null
    if (remoteRoot == "/") {
        val trimmed = normItemPath.trimStart('/')
        return trimmed.takeIf { it.isNotEmpty() }
    }
    val prefix = if (remoteRoot.endsWith("/")) remoteRoot else "$remoteRoot/"
    if (normItemPath.startsWith(prefix, ignoreCase = isImmich)) {
        return normItemPath.substring(prefix.length).trimStart('/').takeIf { it.isNotEmpty() }
    }
    // Fallback when provider returns relative name/id under flat album
    return if (isImmich && '/' !in item.path.trim('/')) {
        item.path.trim('/')
    } else {
        null
    }
}

internal fun buildRemoteParentPath(remoteRoot: String, relativePath: String): String {
    val relParent = relativePath.substringBeforeLast('/', "")
    if (relParent.isEmpty()) return remoteRoot
    val cleanRoot = remoteRoot.trimEnd('/')
    return if (cleanRoot.isEmpty()) "/$relParent" else "$cleanRoot/$relParent"
}

internal fun buildRemoteFilePath(remoteRoot: String, relativePath: String): String {
    val cleanRoot = remoteRoot.trimEnd('/')
    return if (cleanRoot.isEmpty()) "/$relativePath" else "$cleanRoot/$relativePath"
}

internal fun toLedgerToken(item: SyncRemoteItem): String {
    val rev = item.etagOrRevision?.takeIf { it.isNotBlank() }
    if (rev != null) return "rev:$rev"
    val id = item.remoteId.takeIf { it.isNotBlank() } ?: item.path
    return "id:$id"
}

internal fun parentFolderOf(relativePath: String): String {
    val slash = relativePath.lastIndexOf('/')
    return if (slash <= 0) "/" else "/${relativePath.substring(0, slash)}"
}

internal fun generateKeepBothPath(relativePath: String, timestampMs: Long): String {
    val parent = relativePath.substringBeforeLast('/', "")
    val name = relativePath.substringAfterLast('/')
    val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDirectory = false)
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
    val newName = if (ext.isBlank()) {
        "${stem}_conflict_$stamp"
    } else {
        "${stem}_conflict_$stamp.$ext"
    }
    return if (parent.isEmpty()) newName else "$parent/$newName"
}

internal fun ensureUniqueKeepBothPath(
    baseSuffixed: String,
    localExisting: Set<String>
): String {
    if (baseSuffixed !in localExisting) return baseSuffixed
    val parent = baseSuffixed.substringBeforeLast('/', "")
    val name = baseSuffixed.substringAfterLast('/')
    val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDirectory = false)
    var idx = 1
    while (true) {
        val candidateName = if (ext.isBlank()) "${stem}_$idx" else "${stem}_$idx.$ext"
        val candidateRel = if (parent.isEmpty()) candidateName else "$parent/$candidateName"
        if (candidateRel !in localExisting) return candidateRel
        idx++
    }
}

internal fun isRemoteDirUnderNomedia(remoteDir: String, nomediaDirs: Set<String>): Boolean {
    if (nomediaDirs.isEmpty()) return false
    var cursor = ExplorerPathUtils.normalizePath(remoteDir)
    while (true) {
        if (cursor in nomediaDirs) return true
        if (cursor == "/") return false
        val slash = cursor.lastIndexOf('/')
        cursor = if (slash <= 0) "/" else cursor.substring(0, slash)
    }
}

internal fun isRelativeDirUnderNomedia(relParent: String, nomediaDirs: Set<String>): Boolean {
    if (nomediaDirs.isEmpty()) return false
    var cursor = relParent
    while (cursor.isNotEmpty()) {
        if (cursor in nomediaDirs) return true
        val slash = cursor.lastIndexOf('/')
        cursor = if (slash <= 0) "" else cursor.substring(0, slash)
    }
    return false
}

internal fun safeFileKey(raw: String): String {
    val hex12 = Hashing.sha256Hex(raw, 6)
    val clean = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)
    return "${hex12}_$clean"
}

internal fun isNotFoundError(t: Throwable): Boolean {
    if (t is FileNotFoundException) return true
    val msg = t.message?.lowercase(Locale.US).orEmpty()
    return "404" in msg || "not found" in msg || "no such file" in msg
}

internal fun isNonFatalUnreadableError(t: Throwable): Boolean =
    t is SecurityException ||
        t is AccessDeniedException ||
        t is FileNotFoundException

internal suspend fun computeLocalSha1(
    localEndpoint: LocalSyncEndpoint,
    relativePath: String
): String = localEndpoint.openInputStream(relativePath).use { computeStreamSha1(it) }

internal fun computeStreamSha1(input: java.io.InputStream): String = Hashing.sha1Hex(input)

internal fun modeLabelRes(mode: FolderSyncMode): Int = when (mode) {
    FolderSyncMode.TWO_WAY -> R.string.sync_mode_two_way_label
    FolderSyncMode.UPLOAD_ONLY -> R.string.sync_mode_upload_only_label
    FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> R.string.sync_mode_upload_offload_label
    FolderSyncMode.UPLOAD_MIRROR -> R.string.sync_mode_upload_mirror_label
    FolderSyncMode.DOWNLOAD_ONLY -> R.string.sync_mode_download_only_label
    FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> R.string.sync_mode_download_offload_label
    FolderSyncMode.DOWNLOAD_MIRROR -> R.string.sync_mode_download_mirror_label
}
