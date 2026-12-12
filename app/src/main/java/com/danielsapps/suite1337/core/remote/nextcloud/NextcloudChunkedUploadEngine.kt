package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.protocols.ResolvedRemoteEndpoint
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.data.local.NextcloudChunkSessionEntity
import com.danielsapps.suite1337.data.local.NextcloudDao
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object NextcloudChunkedUploadEngine {
    suspend fun executeChunkedUploadV2(
        delegate: WebDavStorageClient,
        nextcloudDao: NextcloudDao,
        chunkSizeBytes: Long,
        clockMs: () -> Long,
        resolved: ResolvedRemoteEndpoint,
        userId: String,
        destinationVirtualPath: String,
        destinationUrl: String,
        mimeType: String,
        totalBytesHint: Long,
        lastModifiedMs: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        resumableSessionUuid: String?,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit,
        onSessionCheckpoint: (suspend (bytesWritten: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit)?,
        ifMatchEtag: String?,
        lockToken: String?
    ): Long {
        val uploadsBase = NextcloudUrlUtils.davUploadsBaseUrl(resolved.activeUrl, userId)
        val sessionKey = buildChunkSessionKey(destinationVirtualPath, totalBytesHint, lastModifiedMs)
        val existingRow = nextcloudDao.getChunkSession(sessionKey)
        val transferUuid = resumableSessionUuid?.takeIf { it.isNotBlank() }
            ?: existingRow?.transferUuid?.takeIf { it.isNotBlank() }
            ?: "suite1337-${UUID.randomUUID()}"
        val stagingUrl = "$uploadsBase/$transferUuid"

        val existingChunkSizes = LinkedHashMap<String, Long>()
        var stagingExists = false
        if (existingRow != null || !resumableSessionUuid.isNullOrBlank()) {
            val probeResp = withContext(Dispatchers.IO) {
                runCatching {
                    delegate.executeRawDavRequest(
                        method = "PROPFIND",
                        url = "$stagingUrl/",
                        headers = mapOf(
                            "Depth" to "1",
                            "OCS-APIRequest" to "true",
                            "Content-Type" to "application/xml; charset=utf-8"
                        ),
                        bodyBytes = PROPFIND_CHUNKS_BODY.toByteArray(StandardCharsets.UTF_8),
                        config = resolved.config,
                        isLocalTier = resolved.isLocalTier
                    )
                }.getOrNull()
            }
            if (probeResp != null && (probeResp.statusCode == 207 || probeResp.statusCode in 200..299)) {
                stagingExists = true
                WebDavStorageClient.parseExtendedMultiStatusXml(probeResp.bodyBytes).forEach { entry ->
                    if (!entry.isCollection) {
                        val name = decodeUrlPath(entry.hrefPath).substringAfterLast('/')
                        if (name.isNotBlank() && name != ".file") {
                            existingChunkSizes[name] = entry.contentLength
                        }
                    }
                }
            }
        }

        val nowCreated = existingRow?.createdAtMs ?: clockMs()
        if (!stagingExists) {
            withContext(Dispatchers.IO) {
                val mkcol = delegate.executeRawDavRequest(
                    method = "MKCOL",
                    url = stagingUrl,
                    headers = mapOf("OCS-APIRequest" to "true"),
                    bodyBytes = null,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier
                )
                if (mkcol.statusCode == 507) {
                    throw NextcloudQuotaExceededException("Nextcloud storage full (HTTP 507) on upload init.")
                }
                if (mkcol.statusCode !in 200..299) {
                    NextcloudDavExtensions.throwDavStatus(mkcol.statusCode, "Nextcloud chunk MKCOL failed (${mkcol.statusCode})")
                }
            }
            nextcloudDao.upsertChunkSession(
                NextcloudChunkSessionEntity(
                    sessionKey = sessionKey,
                    transferUuid = transferUuid,
                    destinationPath = destinationVirtualPath,
                    totalBytes = totalBytesHint,
                    lastModifiedMs = lastModifiedMs,
                    completedChunks = 0,
                    bytesUploaded = 0L,
                    createdAtMs = nowCreated,
                    updatedAtMs = clockMs()
                )
            )
            onSessionCheckpoint?.invoke(0L, transferUuid, nowCreated)
        }

        val safeChunkSize = chunkSizeBytes.coerceIn(64L * 1024L, 64L * 1024L * 1024L).toInt()
        val buf = ByteArray(safeChunkSize)
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        var chunkIndex = 1
        var keepSessionForResume = false

        try {
            while (true) {
                if (isCancelled()) {
                    keepSessionForResume = true
                    throw CancellationException("Nextcloud chunked upload paused")
                }
                var filled = 0
                while (filled < buf.size) {
                    val n = withContext(Dispatchers.IO) { input.read(buf, filled, buf.size - filled) }
                    if (n < 0) break
                    filled += n
                }
                if (filled == 0 && chunkIndex > 1) break

                digest.update(buf, 0, filled)
                val chunkName = chunkIndex.toString().padStart(16, '0')
                val alreadySize = existingChunkSizes[chunkName]
                val chunkUrl = "$stagingUrl/$chunkName"

                if (alreadySize != null && alreadySize == filled.toLong()) {
                    totalBytes += filled
                } else {
                    val payload = if (filled == buf.size) buf else buf.copyOf(filled)
                    val putHeaders = buildMap {
                        put("OCS-APIRequest", "true")
                        put("Content-Type", "application/octet-stream")
                        put("Destination", destinationUrl)
                        if (totalBytesHint >= 0L) {
                            put("OC-Total-Length", totalBytesHint.toString())
                        }
                    }
                    val putResp = withContext(Dispatchers.IO) {
                        delegate.executeRawDavRequest(
                            method = "PUT",
                            url = chunkUrl,
                            headers = putHeaders,
                            bodyBytes = payload,
                            config = resolved.config,
                            isLocalTier = resolved.isLocalTier,
                            maxResponseBytes = 64 * 1024
                        )
                    }
                    if (putResp.statusCode == 507) {
                        cleanupStagingAndSession(delegate, nextcloudDao, resolved, stagingUrl, sessionKey)
                        throw NextcloudQuotaExceededException("Nextcloud storage full (HTTP 507) during chunk upload.")
                    }
                    if (putResp.statusCode !in 200..299) {
                        keepSessionForResume = isTransientHttpStatus(putResp.statusCode)
                        NextcloudDavExtensions.throwDavStatus(
                            putResp.statusCode,
                            "Nextcloud chunk PUT failed (${putResp.statusCode})"
                        )
                    }
                    totalBytes += filled
                }

                nextcloudDao.upsertChunkSession(
                    NextcloudChunkSessionEntity(
                        sessionKey = sessionKey,
                        transferUuid = transferUuid,
                        destinationPath = destinationVirtualPath,
                        totalBytes = if (totalBytesHint >= 0L) totalBytesHint else totalBytes,
                        lastModifiedMs = lastModifiedMs,
                        completedChunks = chunkIndex,
                        bytesUploaded = totalBytes,
                        createdAtMs = nowCreated,
                        updatedAtMs = clockMs()
                    )
                )
                onSessionCheckpoint?.invoke(totalBytes, transferUuid, nowCreated)
                onProgress(totalBytes, if (totalBytesHint >= 0L) totalBytesHint else totalBytes)
                chunkIndex++
                if (filled < buf.size) break
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            val moveHeaders = buildMap {
                put("OCS-APIRequest", "true")
                put("Destination", destinationUrl)
                put("Overwrite", if (overwriteExisting) "T" else "F")
                put("OC-Total-Length", totalBytes.toString())
                put("X-File-MimeType", mimeType)
                if (lastModifiedMs > 0L) put("X-OC-MTime", (lastModifiedMs / 1000L).toString())
                put("OC-Checksum", "SHA256:$sha256Hex")
                if (!ifMatchEtag.isNullOrBlank()) {
                    val clean = ifMatchEtag.trim()
                    put("If-Match", if (clean.startsWith("\"")) clean else "\"$clean\"")
                }
                if (!lockToken.isNullOrBlank()) {
                    put("If", WebDavStorageClient.formatLockIfHeader(lockToken))
                }
            }
            val moveResp = withContext(Dispatchers.IO) {
                delegate.executeRawDavRequest(
                    method = "MOVE",
                    url = "$stagingUrl/.file",
                    headers = moveHeaders,
                    bodyBytes = null,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier,
                    maxResponseBytes = 64 * 1024
                )
            }
            if (moveResp.statusCode == 507) {
                cleanupStagingAndSession(delegate, nextcloudDao, resolved, stagingUrl, sessionKey)
                throw NextcloudQuotaExceededException("Nextcloud storage full (HTTP 507) during chunk assembly.")
            }
            if (moveResp.statusCode !in 200..299) {
                keepSessionForResume = isTransientHttpStatus(moveResp.statusCode)
                NextcloudDavExtensions.throwDavStatus(
                    moveResp.statusCode,
                    "Nextcloud chunk assembly MOVE failed (${moveResp.statusCode})"
                )
            }
            nextcloudDao.deleteChunkSession(sessionKey)
            return totalBytes
        } catch (t: Throwable) {
            if (t is CancellationException || t is IOException) {
                // Keep staging chunks on transient socket drops and pauses so retry resumes next missing chunk.
                if (t !is NextcloudQuotaExceededException && !isPermanentDavException(t)) {
                    keepSessionForResume = true
                }
            }
            if (!keepSessionForResume && t !is NextcloudQuotaExceededException) {
                cleanupStagingAndSession(delegate, nextcloudDao, resolved, stagingUrl, sessionKey)
            }
            throw t
        }
    }

    suspend fun abortChunkUploadByUuid(
        delegate: WebDavStorageClient,
        nextcloudDao: NextcloudDao,
        resolved: ResolvedRemoteEndpoint,
        userId: String,
        transferUuid: String
    ): Boolean {
        val cleanUuid = transferUuid.trim().takeIf { it.isNotEmpty() } ?: return false
        val uploadsBase = NextcloudUrlUtils.davUploadsBaseUrl(resolved.activeUrl, userId)
        val stagingUrl = "$uploadsBase/$cleanUuid"
        val deletedRemote = withContext(Dispatchers.IO) {
            runCatching {
                val resp = delegate.executeRawDavRequest(
                    method = "DELETE",
                    url = stagingUrl,
                    headers = mapOf("OCS-APIRequest" to "true"),
                    bodyBytes = null,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier,
                    maxResponseBytes = 16 * 1024
                )
                resp.statusCode in 200..299 || resp.statusCode == 404
            }.getOrDefault(false)
        }
        runCatching {
            nextcloudDao.getChunkSessionByUuid(cleanUuid)?.let { nextcloudDao.deleteChunkSession(it.sessionKey) }
        }
        return deletedRemote
    }

    internal fun isTransientHttpStatus(statusCode: Int): Boolean =
        statusCode == 408 || statusCode == 429 || statusCode >= 500

    private fun isPermanentDavException(t: Throwable): Boolean =
        t is NextcloudEtagConflictException ||
            t is NextcloudLockedException ||
            t is NextcloudQuotaExceededException ||
            (t is WebDavStorageClient.DavHttpStatusException && !isTransientHttpStatus(t.statusCode))

    private suspend fun cleanupStagingAndSession(
        delegate: WebDavStorageClient,
        nextcloudDao: NextcloudDao,
        resolved: ResolvedRemoteEndpoint,
        stagingUrl: String,
        sessionKey: String
    ) {
        withContext(Dispatchers.IO) {
            runCatching {
                delegate.executeRawDavRequest(
                    method = "DELETE",
                    url = stagingUrl,
                    headers = mapOf("OCS-APIRequest" to "true"),
                    bodyBytes = null,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier,
                    maxResponseBytes = 16 * 1024
                )
            }
        }
        nextcloudDao.deleteChunkSession(sessionKey)
    }

    fun buildChunkSessionKey(destinationPath: String, totalBytes: Long, lastModifiedMs: Long): String =
        "${ExplorerPathUtils.normalizePath(destinationPath)}|$totalBytes|$lastModifiedMs"

    private fun decodeUrlPath(rawPath: String): String =
        runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(rawPath)

    private const val PROPFIND_CHUNKS_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:resourcetype/>
    <d:getcontentlength/>
  </d:prop>
</d:propfind>"""
}
