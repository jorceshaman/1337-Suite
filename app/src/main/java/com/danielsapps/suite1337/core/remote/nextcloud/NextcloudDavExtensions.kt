package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.protocols.ResolvedRemoteEndpoint
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object NextcloudDavExtensions {
    fun throwDavStatus(statusCode: Int, message: String): Nothing {
        when (statusCode) {
            412 -> throw NextcloudEtagConflictException(message = message)
            423 -> throw NextcloudLockedException(message)
            507 -> throw NextcloudQuotaExceededException(message)
            else -> throw WebDavStorageClient.DavHttpStatusException(statusCode, message)
        }
    }

    fun decodeUrlPath(rawPath: String): String =
        runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(rawPath)

    suspend fun listTrashbin(
        delegate: WebDavStorageClient,
        resolved: ResolvedRemoteEndpoint,
        userId: String
    ): List<NextcloudTrashItem> {
        val url = NextcloudUrlUtils.davTrashbinUrl(resolved.activeUrl, userId)
        val resp = delegate.executeRawDavRequest(
            method = "PROPFIND",
            url = url,
            headers = mapOf(
                "Depth" to "1",
                "OCS-APIRequest" to "true",
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            bodyBytes = PROPFIND_TRASHBIN_BODY.toByteArray(StandardCharsets.UTF_8),
            config = resolved.config,
            isLocalTier = resolved.isLocalTier
        )
        if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
            throwDavStatus(resp.statusCode, "Nextcloud Trashbin failed (${resp.statusCode})")
        }
        val baseDecoded = decodeUrlPath(URI(url).rawPath ?: "/").trimEnd('/')
        return WebDavStorageClient.parseExtendedMultiStatusXml(resp.bodyBytes).mapNotNull { entry ->
            val entryDecoded = decodeUrlPath(entry.hrefPath).trimEnd('/')
            if (entryDecoded == baseDecoded) return@mapNotNull null
            val trashFile = entry.trashbinFilename ?: entryDecoded.substringAfterLast('/')
            if (trashFile.isBlank()) return@mapNotNull null
            val origLoc = entry.trashbinOriginalLocation ?: "/$trashFile"
            val origName = origLoc.substringAfterLast('/').ifBlank { trashFile }
            NextcloudTrashItem(
                trashFileName = trashFile,
                originalFileName = origName,
                originalLocation = origLoc,
                deletionEpochSec = entry.trashbinDeletionTimeSec,
                sizeBytes = entry.ocSizeBytes ?: entry.contentLength,
                isDirectory = entry.isCollection,
                contentType = entry.contentType,
                remoteFileId = entry.remoteFileId,
                hrefPath = entry.hrefPath
            )
        }.sortedByDescending { it.deletionEpochSec }
    }

    suspend fun listFileVersions(
        delegate: WebDavStorageClient,
        resolved: ResolvedRemoteEndpoint,
        userId: String,
        fileId: String
    ): List<NextcloudFileVersion> {
        val url = NextcloudUrlUtils.davVersionsCollectionUrl(resolved.activeUrl, userId, fileId)
        val resp = delegate.executeRawDavRequest(
            method = "PROPFIND",
            url = url,
            headers = mapOf(
                "Depth" to "1",
                "OCS-APIRequest" to "true",
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            bodyBytes = PROPFIND_VERSIONS_BODY.toByteArray(StandardCharsets.UTF_8),
            config = resolved.config,
            isLocalTier = resolved.isLocalTier
        )
        if (resp.statusCode == 404) return emptyList()
        if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
            throwDavStatus(resp.statusCode, "Nextcloud Versions failed (${resp.statusCode})")
        }
        val baseDecoded = decodeUrlPath(URI(url).rawPath ?: "/").trimEnd('/')
        return WebDavStorageClient.parseExtendedMultiStatusXml(resp.bodyBytes).mapNotNull { entry ->
            val decoded = decodeUrlPath(entry.hrefPath).trimEnd('/')
            if (decoded == baseDecoded || entry.isCollection) return@mapNotNull null
            val versionId = decoded.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return@mapNotNull null
            NextcloudFileVersion(
                fileId = fileId,
                versionId = versionId,
                hrefPath = entry.hrefPath,
                sizeBytes = entry.contentLength,
                lastModifiedMs = entry.lastModifiedMs,
                contentType = entry.contentType
            )
        }.sortedByDescending { it.lastModifiedMs }
    }

    suspend fun openVersionInputStream(
        delegate: WebDavStorageClient,
        ocsClient: NextcloudOcsClient,
        transferPolicy: ServiceTransferPolicy,
        mountId: String,
        version: NextcloudFileVersion
    ): InputStream {
        val resolved = ocsClient.resolveServerEndpoint(forceRefresh = false)
        val userId = ocsClient.resolveUserId()
        val permit = transferPolicy.acquirePermit(
            serviceId = com.danielsapps.suite1337.core.remote.auth.RemoteServiceId.NEXTCLOUD,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = mountId
        )
        val url = "${NextcloudUrlUtils.davVersionsCollectionUrl(resolved.activeUrl, userId, version.fileId)}${NextcloudUrlUtils.encodeSegment(version.versionId)}"
        return withContext(Dispatchers.IO) {
            delegate.openRawDavStream(
                method = "GET",
                url = url,
                headers = mapOf("OCS-APIRequest" to "true"),
                config = resolved.config,
                isLocalTier = resolved.isLocalTier,
                permit = permit
            )
        }
    }

    suspend fun searchIndexed(
        delegate: WebDavStorageClient,
        resolved: ResolvedRemoteEndpoint,
        userId: String,
        scopePath: String,
        query: String,
        includeHidden: Boolean,
        limit: Int,
        buildScopeHref: (userId: String, rootPath: String, scopePath: String) -> String,
        toNode: (WebDavStorageClient.DavPropEntry, String, String) -> ExplorerNode
    ): List<ExplorerNode> {
        val searchUrl = NextcloudUrlUtils.davSearchRootUrl(resolved.activeUrl)
        val filesScope = buildScopeHref(userId, resolved.config.remoteRootPath, scopePath)
        val xml = buildBasicSearchXml(filesScope, query, limit).toByteArray(StandardCharsets.UTF_8)
        val resp = delegate.executeRawDavRequest(
            method = "SEARCH",
            url = searchUrl,
            headers = mapOf(
                "OCS-APIRequest" to "true",
                "Content-Type" to "text/xml; charset=utf-8"
            ),
            bodyBytes = xml,
            config = resolved.config,
            isLocalTier = resolved.isLocalTier
        )
        if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
            throwDavStatus(resp.statusCode, "Nextcloud SEARCH failed (${resp.statusCode})")
        }
        val entries = WebDavStorageClient.parseExtendedMultiStatusXml(resp.bodyBytes)
        val filesMarker = "/remote.php/dav/files/$userId"
        val rootSub = resolved.config.remoteRootPath.trim().trim('/')
        val prefixToStrip = if (rootSub.isEmpty()) filesMarker else "$filesMarker/$rootSub"
        return entries.mapNotNull { entry ->
            val decoded = decodeUrlPath(entry.hrefPath).trimEnd('/')
            val idx = decoded.indexOf(prefixToStrip, ignoreCase = true)
            val relPath = if (idx >= 0) {
                ExplorerPathUtils.normalizePath(decoded.substring(idx + prefixToStrip.length).ifBlank { "/" })
            } else {
                return@mapNotNull null
            }
            if (relPath == "/") return@mapNotNull null
            val name = relPath.substringAfterLast('/').ifBlank { entry.displayName ?: return@mapNotNull null }
            if (!includeHidden && name.startsWith(".")) return@mapNotNull null
            toNode(entry, relPath, name)
        }
    }

    fun buildProppatchFavoriteXml(favorite: Boolean): String {
        val flag = if (favorite) "1" else "0"
        return """<?xml version="1.0" encoding="utf-8"?>
<d:propertyupdate xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
  <d:set>
    <d:prop>
      <oc:favorite>$flag</oc:favorite>
    </d:prop>
  </d:set>
</d:propertyupdate>"""
    }

    fun buildProppatchTagsXml(tags: List<String>): String {
        val inner = tags.map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("") { "<oc:tag>${escapeXml(it)}</oc:tag>" }
        return """<?xml version="1.0" encoding="utf-8"?>
<d:propertyupdate xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
  <d:set>
    <d:prop>
      <oc:tags>$inner</oc:tags>
    </d:prop>
  </d:set>
</d:propertyupdate>"""
    }

    fun buildBasicSearchXml(hrefScope: String, query: String, limit: Int = 200): String {
        val safePattern = "%${escapeXml(query.replace("%", "").replace("_", ""))}%"
        val safeScope = escapeXml(hrefScope.ifBlank { "/" })
        val safeLimit = limit.coerceIn(1, 500)
        return """<?xml version="1.0" encoding="UTF-8"?>
<d:searchrequest xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
  <d:basicsearch>
    <d:select>
      <d:prop>
        <oc:fileid/>
        <d:displayname/>
        <d:resourcetype/>
        <d:getcontentlength/>
        <oc:size/>
        <d:getlastmodified/>
        <d:getcontenttype/>
        <d:getetag/>
        <oc:permissions/>
        <oc:favorite/>
        <oc:tags/>
        <nc:has-preview/>
        <nc:is-encrypted/>
      </d:prop>
    </d:select>
    <d:from>
      <d:scope>
        <d:href>$safeScope</d:href>
        <d:depth>infinity</d:depth>
      </d:scope>
    </d:from>
    <d:where>
      <d:like>
        <d:prop><d:displayname/></d:prop>
        <d:literal>$safePattern</d:literal>
      </d:like>
    </d:where>
    <d:limit>
      <d:nresults>$safeLimit</d:nresults>
    </d:limit>
  </d:basicsearch>
</d:searchrequest>"""
    }

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    const val PROPFIND_NEXTCLOUD_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:getcontenttype/>
    <d:getetag/>
    <oc:fileid/>
    <oc:size/>
    <oc:permissions/>
    <oc:favorite/>
    <oc:tags/>
    <nc:has-preview/>
    <nc:is-encrypted/>
  </d:prop>
</d:propfind>"""

    private const val PROPFIND_TRASHBIN_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns" xmlns:nc="http://nextcloud.org/ns">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getcontenttype/>
    <oc:fileid/>
    <oc:size/>
    <nc:trashbin-filename/>
    <nc:trashbin-original-location/>
    <nc:trashbin-deletion-time/>
  </d:prop>
</d:propfind>"""

    private const val PROPFIND_VERSIONS_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:getcontenttype/>
  </d:prop>
</d:propfind>"""
}
