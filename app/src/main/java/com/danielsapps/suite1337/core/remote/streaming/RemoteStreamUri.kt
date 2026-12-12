package com.danielsapps.suite1337.core.remote.streaming

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.util.Locale

data class ParsedRemoteStreamUri(
    val providerType: ExplorerProviderType,
    val mountId: String,
    val virtualPath: String,
    val rawUri: String
) {
    val serviceId: RemoteServiceId
        get() = when (providerType) {
            ExplorerProviderType.SMB -> RemoteServiceId.SMB
            ExplorerProviderType.SFTP -> RemoteServiceId.SFTP
            ExplorerProviderType.FTPS -> RemoteServiceId.FTPS
            ExplorerProviderType.WEBDAV -> RemoteServiceId.WEBDAV
            ExplorerProviderType.NEXTCLOUD -> RemoteServiceId.NEXTCLOUD
            ExplorerProviderType.GOOGLE_DRIVE -> RemoteServiceId.GOOGLE_DRIVE
            ExplorerProviderType.DROPBOX -> RemoteServiceId.DROPBOX
            ExplorerProviderType.ONEDRIVE -> RemoteServiceId.ONEDRIVE
            ExplorerProviderType.BOX -> RemoteServiceId.BOX
            ExplorerProviderType.S3 -> RemoteServiceId.S3
            else -> error("Unsupported remote stream provider: $providerType")
        }

    val fileName: String
        get() = virtualPath.trimEnd('/').substringAfterLast('/').ifBlank { mountId }
}

/**
 * Pure-Kotlin URI codec mapping virtual remote Explorer paths (`smb://`, `sftp://`, `ftps://`,
 * `webdav://`, `gdrive://`, `dropbox://`, `onedrive://`, `box://`, `s3://`) to mount IDs without
 * embedding credentials or server hostnames in URIs.
 */
object RemoteStreamUri {

    const val SCHEME_SMB = "smb"
    const val SCHEME_SFTP = "sftp"
    const val SCHEME_FTPS = "ftps"
    const val SCHEME_WEBDAV = "webdav"
    const val SCHEME_NEXTCLOUD = "nextcloud"
    const val SCHEME_GOOGLE_DRIVE = "gdrive"
    const val SCHEME_DROPBOX = "dropbox"
    const val SCHEME_ONEDRIVE = "onedrive"
    const val SCHEME_BOX = "box"
    const val SCHEME_S3 = "s3"

    val REMOTE_SCHEMES: Set<String> = setOf(
        SCHEME_SMB,
        SCHEME_SFTP,
        SCHEME_FTPS,
        SCHEME_WEBDAV,
        SCHEME_NEXTCLOUD,
        SCHEME_GOOGLE_DRIVE,
        SCHEME_DROPBOX,
        SCHEME_ONEDRIVE,
        SCHEME_BOX,
        SCHEME_S3
    )

    fun schemeFor(providerType: ExplorerProviderType): String? = when (providerType) {
        ExplorerProviderType.SMB -> SCHEME_SMB
        ExplorerProviderType.SFTP -> SCHEME_SFTP
        ExplorerProviderType.FTPS -> SCHEME_FTPS
        ExplorerProviderType.WEBDAV -> SCHEME_WEBDAV
        ExplorerProviderType.NEXTCLOUD -> SCHEME_NEXTCLOUD
        ExplorerProviderType.GOOGLE_DRIVE -> SCHEME_GOOGLE_DRIVE
        ExplorerProviderType.DROPBOX -> SCHEME_DROPBOX
        ExplorerProviderType.ONEDRIVE -> SCHEME_ONEDRIVE
        ExplorerProviderType.BOX -> SCHEME_BOX
        ExplorerProviderType.S3 -> SCHEME_S3
        else -> null
    }

    fun providerForScheme(scheme: String?): ExplorerProviderType? = when (scheme?.lowercase(Locale.US)) {
        SCHEME_SMB -> ExplorerProviderType.SMB
        SCHEME_SFTP -> ExplorerProviderType.SFTP
        SCHEME_FTPS -> ExplorerProviderType.FTPS
        SCHEME_WEBDAV -> ExplorerProviderType.WEBDAV
        SCHEME_NEXTCLOUD -> ExplorerProviderType.NEXTCLOUD
        SCHEME_GOOGLE_DRIVE -> ExplorerProviderType.GOOGLE_DRIVE
        SCHEME_DROPBOX -> ExplorerProviderType.DROPBOX
        SCHEME_ONEDRIVE -> ExplorerProviderType.ONEDRIVE
        SCHEME_BOX -> ExplorerProviderType.BOX
        SCHEME_S3 -> ExplorerProviderType.S3
        else -> null
    }

    fun isRemoteScheme(scheme: String?): Boolean =
        scheme?.lowercase(Locale.US) in REMOTE_SCHEMES

    fun isRemoteUriString(rawUri: String?): Boolean =
        parse(rawUri) != null

    fun build(
        providerType: ExplorerProviderType,
        mountId: String,
        virtualPath: String
    ): String {
        val scheme = schemeFor(providerType)
            ?: throw IllegalArgumentException("Unsupported remote provider: $providerType")
        val cleanMount = SmbUriAndHostResolver.sanitizeNdrString(mountId).trim('/').also {
            require(it.isNotEmpty() && '/' !in it && '\\' !in it) {
                "Invalid remote mountId: $mountId"
            }
        }
        val cleanVirtual = SmbUriAndHostResolver.sanitizePersistedPath(virtualPath)
        val normPath = ExplorerPathUtils.normalizeVirtualPath(cleanVirtual.ifBlank { "/" })
        val encodedPath = if (normPath == "/") {
            "/"
        } else {
            "/" + normPath.trimStart('/').split('/')
                .map { SmbUriAndHostResolver.decodeSingleUriSegment(it) }
                .filter { it.isNotEmpty() }
                .joinToString("/") { segment ->
                    SmbUriAndHostResolver.encodeSingleUriSegment(segment)
                }
        }
        return "$scheme://$cleanMount$encodedPath"
    }

    fun parse(rawUri: String?): ParsedRemoteStreamUri? {
        val trimmed = rawUri?.replace(Regex("(?i)%00"), "")?.replace("\u0000", "")?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
        val provider = providerForScheme(scheme) ?: return null

        val afterScheme = trimmed.substring(schemeEnd + 3)
        val pathStart = afterScheme.indexOfFirst { it == '/' || it == '\\' }
        val rawAuthority = if (pathStart >= 0) afterScheme.substring(0, pathStart) else afterScheme
        val rawPath = if (pathStart >= 0) afterScheme.substring(pathStart).replace('\\', '/') else ""
        val mountId = SmbUriAndHostResolver.sanitizeNdrString(
            SmbUriAndHostResolver.decodeSingleUriSegment(rawAuthority)
        ).takeIf { it.isNotEmpty() && '/' !in it } ?: return null

        val decodedPath = if (rawPath.isEmpty() || rawPath == "/") {
            "/"
        } else {
            val segments = rawPath.trimStart('/').split('/')
                .map { SmbUriAndHostResolver.decodeSingleUriSegment(it) }
                .filter { it.isNotEmpty() && it != "." }
            if (segments.any { it == ".." }) return null
            if (segments.isEmpty()) {
                "/"
            } else {
                ExplorerPathUtils.normalizeVirtualPath("/" + segments.joinToString("/"))
            }
        }
        return ParsedRemoteStreamUri(
            providerType = provider,
            mountId = mountId,
            virtualPath = decodedPath,
            rawUri = trimmed
        )
    }
}
