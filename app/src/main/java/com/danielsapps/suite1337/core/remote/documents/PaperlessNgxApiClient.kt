package com.danielsapps.suite1337.core.remote.documents

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/**
 * 2-tier self-hosted **Paperless-ngx** REST API client using `ServerConfigRepository`,
 * [TwoTierEndpointResolver], [RemoteTlsPinning], [ServiceTransferPolicy], and [ServiceQuotaMonitor].
 */
class PaperlessNgxApiClient(
    private val appContext: Context,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor
) {

    suspend fun listDocuments(
        query: String = "",
        page: Int = 1,
        pageSize: Int = 25,
        correspondentId: Int? = null,
        documentTypeId: Int? = null,
        tagIds: List<Int> = emptyList()
    ): PaperlessPage<PaperlessDocument> = withContext(Dispatchers.IO) {
        val params = ArrayList<String>()
        params.add("page=$page")
        params.add("page_size=${pageSize.coerceIn(1, 100)}")
        params.add("ordering=-created")
        val cleanQuery = query.trim()
        if (cleanQuery.isNotEmpty()) {
            params.add("query=${urlEncode(cleanQuery)}")
        }
        if (correspondentId != null) {
            params.add("correspondent__id=$correspondentId")
        }
        if (documentTypeId != null) {
            params.add("document_type__id=$documentTypeId")
        }
        if (tagIds.isNotEmpty()) {
            params.add("tags__id__all=${tagIds.joinToString(",")}")
        }
        val body = requestJson("/api/documents/?${params.joinToString("&")}")
        val parsed = PaperlessNgxParser.parseDocumentsPage(body, page)
        if (page == 1 && cleanQuery.isEmpty() && correspondentId == null && documentTypeId == null && tagIds.isEmpty()) {
            publishQuota(parsed.count)
        }
        parsed
    }

    suspend fun fetchMetadataCatalogs(): PaperlessMetadataCatalogs = withContext(Dispatchers.IO) {
        val tags = runCatching {
            PaperlessNgxParser.parseTags(requestJson("/api/tags/?page_size=200"))
        }.getOrDefault(emptyList())
        val correspondents = runCatching {
            PaperlessNgxParser.parseCorrespondents(requestJson("/api/correspondents/?page_size=200"))
        }.getOrDefault(emptyList())
        val docTypes = runCatching {
            PaperlessNgxParser.parseDocumentTypes(requestJson("/api/document_types/?page_size=200"))
        }.getOrDefault(emptyList())
        PaperlessMetadataCatalogs(
            tags = tags.sortedBy { it.name.lowercase() },
            correspondents = correspondents.sortedBy { it.name.lowercase() },
            documentTypes = docTypes.sortedBy { it.name.lowercase() }
        )
    }

    suspend fun <T> fetchThumbnailStream(
        documentId: Int,
        block: suspend (InputStream, String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val (baseRoot, config) = resolveEndpointAndConfig()
        val url = "$baseRoot/api/documents/$documentId/thumb/"
        val conn = openConnection(url, "GET", config, accept = "image/*, */*")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw PaperlessHttpException(code, "Paperless thumbnail HTTP $code")
            }
            val contentType = conn.contentType?.substringBefore(';')?.trim()
            conn.inputStream.use { stream ->
                block(stream, contentType)
            }
        } catch (e: PaperlessHttpException) {
            throw e
        } catch (t: Throwable) {
            throw PaperlessUnreachableException(
                SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "Paperless thumbnail fetch failed.",
                t
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadDocumentToStaging(
        documentId: Int,
        suggestedFileName: String
    ): File = withContext(Dispatchers.IO) {
        val (baseRoot, config) = resolveEndpointAndConfig()
        val dir = File(appContext.cacheDir, "explorer_staging/paperless").apply { mkdirs() }
        val safeName = suggestedFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "paperless_$documentId.pdf" }
            .let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }
        val target = File(dir, "doc_${documentId}_$safeName")
        val partFile = File(dir, com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger.hiddenPartFileName(target.name))
        val existingLen = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L

        transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.PAPERLESS_NGX,
            direction = TransferDirection.DOWNLOAD,
            sizeBytes = 0L,
            sessionKey = RemoteServiceId.PAPERLESS_NGX.id
        ) {
            val url = "$baseRoot/api/documents/$documentId/download/"
            val conn = openConnection(url, "GET", config, accept = "application/pdf, */*").apply {
                if (existingLen > 0L) setRequestProperty("Range", "bytes=$existingLen-")
            }
            val sink = com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink(partFile, dir)
            try {
                val code = conn.responseCode
                if (code !in 200..299 && code != 416) {
                    throw PaperlessHttpException(code, "Paperless download HTTP $code")
                }
                if (code != 416) {
                    val rangeStart = if (code == 206 && existingLen > 0L) {
                        com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
                            .parseContentRangeStartAndTotal(conn.getHeaderField("Content-Range"))?.first
                    } else null
                    val resumed = code == 206 && existingLen > 0L && rangeStart == existingLen
                    if (!resumed && sink.currentLength > 0L) sink.truncate(0L)
                    sink.seek(if (resumed) existingLen else 0L)
                    val buf = ByteArray(64 * 1024)
                    conn.inputStream.use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) sink.write(buf, 0, n)
                        }
                    }
                }
                sink.commitAtomic(target.name)
                target
            } catch (e: PaperlessHttpException) {
                sink.sync()
                sink.close()
                runCatching { partFile.delete() }
                throw e
            } catch (t: Throwable) {
                sink.sync()
                sink.close()
                throw PaperlessUnreachableException(
                    SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "Paperless download failed.",
                    t
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Streams a multipart `POST /api/documents/post_document/` upload without buffering the whole
     * document in RAM. Returns the server task UUID string (or empty string if omitted).
     */
    suspend fun uploadDocument(
        request: PaperlessUploadRequest,
        onBytesSent: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): String = withContext(Dispatchers.IO) {
        if (!request.file.isFile || request.file.length() <= 0L) {
            throw IOException("Document file is empty or missing.")
        }
        val (baseRoot, config) = resolveEndpointAndConfig()
        val boundary = "----Suite1337Paperless${UUID.randomUUID().toString().replace("-", "")}"
        val crlf = "\r\n"

        transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.PAPERLESS_NGX,
            direction = TransferDirection.UPLOAD,
            sizeBytes = request.file.length(),
            sessionKey = RemoteServiceId.PAPERLESS_NGX.id
        ) {
            val url = "$baseRoot/api/documents/post_document/"
            val conn = openConnection(url, "POST", config, accept = "application/json; version=5")
            try {
                conn.doOutput = true
                conn.setChunkedStreamingMode(64 * 1024)
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

                BufferedOutputStream(conn.outputStream, 64 * 1024).use { out ->
                    fun writeFormField(name: String, value: String) {
                        val header = "--$boundary$crlf" +
                            "Content-Disposition: form-data; name=\"$name\"$crlf$crlf" +
                            value + crlf
                        out.write(header.toByteArray(StandardCharsets.UTF_8))
                    }

                    if (request.title.isNotBlank()) {
                        writeFormField("title", request.title.trim())
                    }
                    request.correspondentId?.let {
                        writeFormField("correspondent", it.toString())
                    }
                    request.documentTypeId?.let {
                        writeFormField("document_type", it.toString())
                    }
                    request.tagIds.distinct().forEach { tagId ->
                        writeFormField("tags", tagId.toString())
                    }

                    val safeUploadName = request.displayFileName
                        .replace("\"", "_")
                        .replace("\r", "")
                        .replace("\n", "")
                        .ifBlank { "document.pdf" }
                    val filePartHeader = "--$boundary$crlf" +
                        "Content-Disposition: form-data; name=\"document\"; filename=\"$safeUploadName\"$crlf" +
                        "Content-Type: ${request.mimeType.ifBlank { "application/pdf" }}$crlf$crlf"
                    out.write(filePartHeader.toByteArray(StandardCharsets.UTF_8))
                    FileInputStream(request.file).use { input ->
                        val buf = ByteArray(64 * 1024)
                        val totalLen = request.file.length()
                        var sent = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                out.write(buf, 0, n)
                                sent += n
                                onBytesSent(sent, totalLen)
                            }
                        }
                    }
                    out.write("$crlf--$boundary--$crlf".toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }

                val code = conn.responseCode
                val body = readResponseBody(conn, isError = code !in 200..299)
                if (code !in 200..299) {
                    throw PaperlessHttpException(
                        code,
                        SensitiveErrorSanitizer.sanitizeMessage(body) ?: "Upload failed (HTTP $code)"
                    )
                }
                PaperlessNgxParser.parsePostDocumentTaskId(body)
            } catch (e: PaperlessHttpException) {
                throw e
            } catch (t: Throwable) {
                throw PaperlessUnreachableException(
                    SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "Paperless upload failed.",
                    t
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun pollTaskStatus(taskId: String): PaperlessTaskStatus? = withContext(Dispatchers.IO) {
        val clean = taskId.trim()
        if (clean.isEmpty()) return@withContext null
        val body = requestJson("/api/tasks/?task_id=${urlEncode(clean)}")
        PaperlessNgxParser.parseTaskStatus(body, clean)
    }

    suspend fun refreshQuota() {
        runCatching {
            val page = listDocuments(page = 1, pageSize = 1)
            publishQuota(page.count)
        }
    }

    private suspend fun publishQuota(docCount: Int) {
        val note = appContext.getString(R.string.paperless_quota_note_docs, docCount)
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.PAPERLESS_NGX,
            usedBytes = 0L,
            totalBytes = 0L,
            availableBytes = 0L,
            note = note
        )
    }

    private suspend fun requestJson(pathWithQuery: String): String {
        val (baseRoot, config) = resolveEndpointAndConfig()
        val url = "$baseRoot$pathWithQuery"
        val conn = openConnection(url, "GET", config, accept = "application/json; version=5")
        return try {
            val code = conn.responseCode
            val body = readResponseBody(conn, isError = code !in 200..299)
            if (code !in 200..299) {
                throw PaperlessHttpException(
                    code,
                    SensitiveErrorSanitizer.sanitizeMessage(body) ?: "Paperless HTTP $code"
                )
            }
            body
        } catch (e: PaperlessHttpException) {
            throw e
        } catch (t: Throwable) {
            throw PaperlessUnreachableException(
                SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "Paperless request failed.",
                t
            )
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun resolveEndpointAndConfig(): Pair<String, RemoteServiceConfig> {
        val config = configRepository.getConfig(RemoteServiceId.PAPERLESS_NGX)
        if (!config.isEnabled || !config.hasSavedCredentials || !config.hasAnyEndpoint) {
            throw PaperlessNotConfiguredException()
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.PAPERLESS_NGX)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.PAPERLESS_NGX, configOverride = config)
        }
        val activeUrl = snap.activeBaseUrl?.trim()?.trimEnd('/')?.removeSuffix("/api")
            ?: throw PaperlessUnreachableException()
        return activeUrl to config
    }

    private fun openConnection(
        urlStr: String,
        method: String,
        config: RemoteServiceConfig,
        accept: String
    ): HttpURLConnection {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = ServiceTransferPolicy.readTimeoutMs(RemoteServiceId.PAPERLESS_NGX, 0L).toInt()
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", accept)
            NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (k, v) ->
                setRequestProperty(k, v)
            }
            val token = config.apiKeyOrToken.trim()
            if (token.isNotEmpty()) {
                setRequestProperty("Authorization", "Token $token")
            } else if (config.username.isNotBlank() && config.password.isNotBlank()) {
                val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
            }
        }
        if (conn is HttpsURLConnection) {
            RemoteTlsPinning.applyToHttpsConnection(
                conn = conn,
                pinnedFingerprint = config.pinnedHostFingerprint,
                useClassicalTlsFallback = config.useClassicalTlsFallback
            )
        }
        return conn
    }

    private fun readResponseBody(conn: HttpURLConnection, isError: Boolean): String {
        val stream = if (isError) conn.errorStream else conn.inputStream
        return stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun urlEncode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name())
}
