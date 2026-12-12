package com.danielsapps.suite1337.core.remote.immich

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

class ImmichNotConfiguredException(message: String) : IOException(message)

class ImmichUnreachableException(message: String) : IOException(message)

class ImmichDeferredForTier1Exception(message: String) : IOException(message)

class ImmichHttpException(
    val statusCode: Int,
    override val message: String,
    val isRetryable: Boolean = statusCode >= 500 || statusCode == 429,
    val retryAfterSeconds: Long? = null
) : IOException(message)

data class ImmichHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyText: String
)

interface ImmichHttpTransport {
    suspend fun requestJson(
        method: String,
        url: String,
        headers: Map<String, String>,
        jsonBody: String? = null,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): ImmichHttpResponse

    suspend fun <T> streamGet(
        url: String,
        headers: Map<String, String>,
        offsetBytes: Long = 0L,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        consumer: suspend (statusCode: Int, contentType: String?, contentLength: Long, bodyStream: InputStream) -> T
    ): T

    suspend fun uploadMultipart(
        url: String,
        headers: Map<String, String>,
        fields: List<Pair<String, String>>,
        fileFieldName: String,
        fileName: String,
        fileMimeType: String,
        fileBytes: Long,
        input: InputStream,
        bufferSizeBytes: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        isCancelled: () -> Boolean,
        onBytesSent: suspend (Long) -> Unit
    ): ImmichHttpResponse
}

class HttpUrlConnectionImmichTransport(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ImmichHttpTransport {

    override suspend fun requestJson(
        method: String,
        url: String,
        headers: Map<String, String>,
        jsonBody: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): ImmichHttpResponse = withContext(ioDispatcher) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (jsonBody != null) {
                    val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(bytes.size)
                    outputStream.use { it.write(bytes) }
                }
            }
            val code = conn.responseCode
            val body = readBodyText(conn, code)
            ImmichHttpResponse(
                statusCode = code,
                headers = extractHeaders(conn),
                bodyText = body
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    override suspend fun <T> streamGet(
        url: String,
        headers: Map<String, String>,
        offsetBytes: Long,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        consumer: suspend (statusCode: Int, contentType: String?, contentLength: Long, bodyStream: InputStream) -> T
    ): T = withContext(ioDispatcher) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (offsetBytes > 0L) {
                    setRequestProperty("Range", "bytes=$offsetBytes-")
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) {
                conn.inputStream
            } else {
                val errBody = readBodyText(conn, code)
                throw buildHttpException(code, errBody, extractHeaders(conn))
            }
            val contentLength = conn.contentLengthLong
            val contentType = conn.contentType
            stream.use { bodyStream ->
                consumer(code, contentType, contentLength, bodyStream)
            }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    override suspend fun uploadMultipart(
        url: String,
        headers: Map<String, String>,
        fields: List<Pair<String, String>>,
        fileFieldName: String,
        fileName: String,
        fileMimeType: String,
        fileBytes: Long,
        input: InputStream,
        bufferSizeBytes: Int,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        isCancelled: () -> Boolean,
        onBytesSent: suspend (Long) -> Unit
    ): ImmichHttpResponse = withContext(ioDispatcher) {
        val boundary = "----Suite1337Immich${UUID.randomUUID().toString().replace("-", "")}"
        val cleanFieldName = sanitizeHeaderToken(fileFieldName, fallback = "assetData")
        val cleanFileName = sanitizeHeaderToken(fileName, fallback = "upload.bin")
        val cleanMime = fileMimeType.replace("\r", "").replace("\n", "").ifBlank { "application/octet-stream" }

        val preamble = buildString {
            for ((name, value) in fields) {
                val cleanName = sanitizeHeaderToken(name, fallback = "field")
                append("--").append(boundary).append("\r\n")
                append("Content-Disposition: form-data; name=\"").append(cleanName).append("\"\r\n\r\n")
                append(value).append("\r\n")
            }
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"").append(cleanFieldName)
                .append("\"; filename=\"").append(cleanFileName).append("\"\r\n")
            append("Content-Type: ").append(cleanMime).append("\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)

        val trailer = "\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (fileBytes >= 0L) {
                    setFixedLengthStreamingMode(preamble.size.toLong() + fileBytes + trailer.size.toLong())
                } else {
                    setChunkedStreamingMode(bufferSizeBytes.coerceIn(16 * 1024, 128 * 1024))
                }
            }

            conn.outputStream.use { out ->
                out.write(preamble)
                val buf = ByteArray(bufferSizeBytes.coerceIn(16 * 1024, 256 * 1024))
                var totalSent = 0L
                var lastProgressBytes = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Upload cancelled")
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        out.write(buf, 0, read)
                        totalSent += read
                        if (totalSent - lastProgressBytes >= PROGRESS_NOTIFY_STEP_BYTES) {
                            lastProgressBytes = totalSent
                            onBytesSent(totalSent)
                        }
                    }
                }
                if (fileBytes >= 0L && totalSent != fileBytes) {
                    throw IOException("Multipart upload length mismatch: expected $fileBytes bytes, read $totalSent.")
                }
                onBytesSent(totalSent)
                out.write(trailer)
                out.flush()
            }

            val code = conn.responseCode
            val body = readBodyText(conn, code)
            ImmichHttpResponse(
                statusCode = code,
                headers = extractHeaders(conn),
                bodyText = body
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun readBodyText(conn: HttpURLConnection, code: Int): String = runCatching {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
    }.getOrDefault("")

    private fun extractHeaders(conn: HttpURLConnection): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        conn.headerFields?.forEach { (key, values) ->
            if (!key.isNullOrBlank() && !values.isNullOrEmpty()) {
                map[key.lowercase(Locale.US)] = values.firstOrNull().orEmpty()
            }
        }
        return map
    }

    private fun sanitizeHeaderToken(raw: String, fallback: String): String =
        raw.replace("\r", "")
            .replace("\n", "")
            .replace("\"", "_")
            .trim()
            .ifBlank { fallback }

    companion object {
        private const val USER_AGENT = "Suite1337-Immich/1.0"
        private const val PROGRESS_NOTIFY_STEP_BYTES = 256L * 1024L
    }
}

private data class ResolvedImmichEndpoint(
    val config: RemoteServiceConfig,
    val baseUrl: String,
    val tierState: TwoTierConnectionState
)

private data class TierTransportPolicy(
    val connectTimeoutMs: Int,
    val readTimeoutMs: Int,
    val streamBufferBytes: Int,
    val bulkCheckBatchSize: Int,
    val defaultPageSize: Int
)

/**
 * Dedicated 2-tier Immich REST client wired to [ServerConfigRepository], [TwoTierEndpointResolver],
 * [ServiceTransferPolicy], and [ServiceQuotaMonitor].
 *
 * - Always resolves Tier 1 Local LAN first at full speed (128 KiB buffers, 500-item dedup batches,
 *   unlimited payload size) and automatically fails over to Tier 2 Hosted Web (32 KiB buffers,
 *   100-item batches, >95 MB upload deferral) when off-LAN or if Tier 1 drops mid-session.
 * - Authenticates strictly via `x-api-key` or `Authorization: Bearer` headers (never in URLs).
 */
class ImmichApiClient(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val transport: ImmichHttpTransport = HttpUrlConnectionImmichTransport()
) {

    suspend fun fetchAndPublishQuota(): ImmichQuotaStats = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)

        val userResp = transport.requestJson(
            method = "GET",
            url = "${ep.baseUrl}/api/users/me",
            headers = headers,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        ensureSuccess(userResp)
        val userObj = ImmichJson.parseObjectOrNull(userResp.bodyText)

        val storageObj = runCatching {
            val storageResp = transport.requestJson(
                method = "GET",
                url = "${ep.baseUrl}/api/server/storage",
                headers = headers,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            if (storageResp.statusCode in 200..299) {
                ImmichJson.parseObjectOrNull(storageResp.bodyText)
            } else {
                null
            }
        }.getOrNull()

        val userQuota = userObj?.long("quotaSizeInBytes")?.takeIf { it > 0L }
        val userUsed = userObj?.long("quotaUsageInBytes")?.coerceAtLeast(0L)
        val diskTotal = storageObj?.long("diskSizeRaw")?.takeIf { it > 0L }
        val diskUsed = storageObj?.long("diskUseRaw")?.coerceAtLeast(0L)
        val diskAvail = storageObj?.long("diskAvailableRaw")?.coerceAtLeast(0L)

        val effectiveTotal = userQuota ?: diskTotal
        val effectiveUsed = if (userQuota != null) {
            userUsed ?: 0L
        } else {
            diskUsed
        }
        val effectiveAvail = if (userQuota != null) {
            (userQuota - (userUsed ?: 0L)).coerceAtLeast(0L)
        } else {
            diskAvail ?: if (diskTotal != null && diskUsed != null) {
                (diskTotal - diskUsed).coerceAtLeast(0L)
            } else {
                null
            }
        }

        val note = buildList {
            if (userQuota != null) {
                add("User quota")
                if (diskAvail != null) {
                    add("Server free: ${ServiceQuotaMonitor.formatBytes(diskAvail)}")
                }
            } else {
                if (userUsed != null) {
                    add("Library: ${ServiceQuotaMonitor.formatBytes(userUsed)}")
                }
                add("Server disk")
            }
            add(ep.tierState.label)
        }.joinToString(" • ")

        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.IMMICH,
            usedBytes = effectiveUsed,
            totalBytes = effectiveTotal,
            availableBytes = effectiveAvail,
            note = note
        )

        ImmichQuotaStats(
            userId = userObj?.nonBlankString("id"),
            userName = userObj?.nonBlankString("name") ?: userObj?.nonBlankString("email"),
            userQuotaBytes = userQuota,
            userUsedBytes = userUsed,
            serverDiskTotalBytes = diskTotal,
            serverDiskUsedBytes = diskUsed,
            serverDiskAvailableBytes = diskAvail
        )
    }

    suspend fun listTimeBuckets(
        albumId: String? = null,
        isFavorite: Boolean? = null
    ): List<ImmichTimeBucket> = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val queryParts = mutableListOf(
            "size=MONTH",
            "withPartners=true",
            "isArchived=false"
        )
        if (!albumId.isNullOrBlank()) queryParts += "albumId=${encodeQuery(albumId)}"
        if (isFavorite != null) queryParts += "isFavorite=$isFavorite"

        val url = "${ep.baseUrl}/api/timeline/buckets?${queryParts.joinToString("&")}"
        val resp = transport.requestJson(
            method = "GET",
            url = url,
            headers = headers,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        if (resp.statusCode == 404) {
            val fallbackAssets = searchAssetsInternal(
                ep = ep,
                filter = ImmichSearchFilter(
                    favoritesOnly = isFavorite == true,
                    page = 1,
                    pageSize = policy.defaultPageSize
                )
            )
            return@executeWithTierFailover fallbackAssets
                .groupBy { it.dateBucketKey }
                .entries
                .sortedByDescending { it.key }
                .map { (key, items) ->
                    ImmichTimeBucket(
                        timeBucket = key,
                        label = ImmichAsset.formatBucketLabel(key),
                        count = items.size
                    )
                }
        }
        ensureSuccess(resp)
        parseTimeBuckets(resp.bodyText)
    }

    suspend fun getTimeBucketAssets(
        timeBucket: String,
        albumId: String? = null,
        isFavorite: Boolean? = null
    ): List<ImmichAsset> = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val queryParts = mutableListOf(
            "timeBucket=${encodeQuery(timeBucket)}",
            "size=MONTH",
            "withPartners=true",
            "isArchived=false"
        )
        if (!albumId.isNullOrBlank()) queryParts += "albumId=${encodeQuery(albumId)}"
        if (isFavorite != null) queryParts += "isFavorite=$isFavorite"

        val url = "${ep.baseUrl}/api/timeline/bucket?${queryParts.joinToString("&")}"
        val resp = transport.requestJson(
            method = "GET",
            url = url,
            headers = headers,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        ensureSuccess(resp)
        parseTimelineBucketAssets(resp.bodyText)
    }

    suspend fun listAlbums(includeShared: Boolean = true): List<ImmichAlbum> = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val ownedResp = transport.requestJson(
            method = "GET",
            url = "${ep.baseUrl}/api/albums",
            headers = headers,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        ensureSuccess(ownedResp)
        val byId = LinkedHashMap<String, ImmichAlbum>()
        parseAlbums(ownedResp.bodyText, defaultShared = false).forEach { album ->
            byId[album.id] = album
        }
        if (includeShared) {
            runCatching {
                val sharedResp = transport.requestJson(
                    method = "GET",
                    url = "${ep.baseUrl}/api/albums?shared=true",
                    headers = headers,
                    connectTimeoutMs = policy.connectTimeoutMs,
                    readTimeoutMs = policy.readTimeoutMs
                )
                if (sharedResp.statusCode in 200..299) {
                    parseAlbums(sharedResp.bodyText, defaultShared = true).forEach { album ->
                        byId.putIfAbsent(album.id, album)
                    }
                }
            }
        }
        byId.values.sortedByDescending { it.updatedAtMs }
    }

    suspend fun getAlbumAssets(albumId: String): Pair<ImmichAlbum, List<ImmichAsset>> =
        executeWithTierFailover { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val resp = transport.requestJson(
                method = "GET",
                url = "${ep.baseUrl}/api/albums/${encodePathSegment(albumId)}",
                headers = headers,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            ensureSuccess(resp)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText)
                ?: throw IOException("Malformed album response from Immich")
            val album = parseAlbum(obj, defaultShared = false)
                ?: throw IOException("Album ID missing in Immich response")
            val assets = obj.array("assets")?.objects()?.mapNotNull(::parseAsset).orEmpty()
            album.copy(assetCount = maxOf(album.assetCount, assets.size)) to assets
        }

    suspend fun createAlbum(albumName: String, description: String = ""): ImmichAlbum =
        executeWithTierFailover(allowRetryFailover = false) { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val body = ImmichJson.stringify(
                ImmichJson.obj(
                    "albumName" to albumName.trim(),
                    "description" to description.trim().takeIf { it.isNotEmpty() }
                )
            )
            val resp = transport.requestJson(
                method = "POST",
                url = "${ep.baseUrl}/api/albums",
                headers = headers,
                jsonBody = body,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            ensureSuccess(resp)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText)
                ?: throw IOException("Malformed create-album response")
            parseAlbum(obj, defaultShared = false)
                ?: throw IOException("Album creation returned empty ID")
        }

    suspend fun addAssetsToAlbum(albumId: String, assetIds: List<String>) {
        if (assetIds.isEmpty()) return
        executeWithTierFailover(allowRetryFailover = false) { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val body = ImmichJson.stringify(ImmichJson.obj("ids" to assetIds))
            val resp = transport.requestJson(
                method = "PUT",
                url = "${ep.baseUrl}/api/albums/${encodePathSegment(albumId)}/assets",
                headers = headers,
                jsonBody = body,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            ensureSuccess(resp)
        }
    }

    suspend fun findOrCreateAlbumByName(albumName: String): ImmichAlbum {
        val clean = albumName.trim()
        require(clean.isNotEmpty()) { "Album name cannot be blank" }
        val existing = listAlbums(includeShared = false).firstOrNull {
            it.albumName.equals(clean, ignoreCase = true)
        }
        return existing ?: createAlbum(clean)
    }

    suspend fun listFavorites(page: Int = 1, pageSize: Int = 150): List<ImmichAsset> =
        searchAssets(ImmichSearchFilter(favoritesOnly = true, page = page, pageSize = pageSize))

    suspend fun setAssetFavorite(assetId: String, isFavorite: Boolean): ImmichAsset? =
        executeWithTierFailover(allowRetryFailover = false) { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val body = ImmichJson.stringify(ImmichJson.obj("isFavorite" to isFavorite))
            val resp = transport.requestJson(
                method = "PUT",
                url = "${ep.baseUrl}/api/assets/${encodePathSegment(assetId)}",
                headers = headers,
                jsonBody = body,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            ensureSuccess(resp)
            ImmichJson.parseObjectOrNull(resp.bodyText)?.let(::parseAsset)
        }

    suspend fun searchAssets(filter: ImmichSearchFilter): List<ImmichAsset> =
        executeWithTierFailover { ep ->
            searchAssetsInternal(ep, filter)
        }

    private suspend fun searchAssetsInternal(
        ep: ResolvedImmichEndpoint,
        filter: ImmichSearchFilter
    ): List<ImmichAsset> {
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val effectivePageSize = filter.pageSize.coerceIn(1, policy.defaultPageSize)

        if (filter.query.isNotBlank()) {
            val smartBody = ImmichJson.stringify(
                ImmichJson.obj(
                    "query" to filter.query.trim(),
                    "type" to filter.mediaType?.apiValue,
                    "isFavorite" to true.takeIf { filter.favoritesOnly },
                    "make" to filter.cameraMake.trim().takeIf { it.isNotEmpty() },
                    "model" to filter.cameraModel.trim().takeIf { it.isNotEmpty() },
                    "city" to filter.city.trim().takeIf { it.isNotEmpty() },
                    "country" to filter.country.trim().takeIf { it.isNotEmpty() },
                    "takenAfter" to filter.takenAfterIso.trim().takeIf { it.isNotEmpty() },
                    "takenBefore" to filter.takenBeforeIso.trim().takeIf { it.isNotEmpty() },
                    "withExif" to true,
                    "page" to filter.page,
                    "size" to effectivePageSize
                )
            )
            val smartResp = transport.requestJson(
                method = "POST",
                url = "${ep.baseUrl}/api/search/smart",
                headers = headers,
                jsonBody = smartBody,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            if (smartResp.statusCode in 200..299) {
                return parseSearchResults(smartResp.bodyText)
            }
            if (smartResp.statusCode !in setOf(400, 404, 501, 503)) {
                ensureSuccess(smartResp)
            }
        }

        val metadataBody = ImmichJson.stringify(
            ImmichJson.obj(
                "type" to filter.mediaType?.apiValue,
                "isFavorite" to true.takeIf { filter.favoritesOnly },
                "make" to filter.cameraMake.trim().takeIf { it.isNotEmpty() },
                "model" to filter.cameraModel.trim().takeIf { it.isNotEmpty() },
                "city" to filter.city.trim().takeIf { it.isNotEmpty() },
                "country" to filter.country.trim().takeIf { it.isNotEmpty() },
                "takenAfter" to filter.takenAfterIso.trim().takeIf { it.isNotEmpty() },
                "takenBefore" to filter.takenBeforeIso.trim().takeIf { it.isNotEmpty() },
                "withExif" to true,
                "page" to filter.page,
                "size" to effectivePageSize
            )
        )
        val metaResp = transport.requestJson(
            method = "POST",
            url = "${ep.baseUrl}/api/search/metadata",
            headers = headers,
            jsonBody = metadataBody,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        ensureSuccess(metaResp)
        val items = parseSearchResults(metaResp.bodyText)
        val q = filter.query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return items
        return items.filter { asset ->
            asset.originalFileName.lowercase(Locale.US).contains(q) ||
                asset.exif?.cameraSummary?.lowercase(Locale.US)?.contains(q) == true ||
                asset.exif?.locationSummary?.lowercase(Locale.US)?.contains(q) == true ||
                asset.exif?.description?.lowercase(Locale.US)?.contains(q) == true
        }
    }

    suspend fun getAssetDetails(assetId: String): ImmichAsset? = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val resp = transport.requestJson(
            method = "GET",
            url = "${ep.baseUrl}/api/assets/${encodePathSegment(assetId)}",
            headers = headers,
            connectTimeoutMs = policy.connectTimeoutMs,
            readTimeoutMs = policy.readTimeoutMs
        )
        if (resp.statusCode == 404) return@executeWithTierFailover null
        ensureSuccess(resp)
        ImmichJson.parseObjectOrNull(resp.bodyText)?.let(::parseAsset)
    }

    suspend fun deleteAssets(assetIds: List<String>, forcePermanent: Boolean = false) {
        if (assetIds.isEmpty()) return
        executeWithTierFailover(allowRetryFailover = false) { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val body = ImmichJson.stringify(
                ImmichJson.obj(
                    "ids" to assetIds,
                    "force" to forcePermanent
                )
            )
            val resp = transport.requestJson(
                method = "DELETE",
                url = "${ep.baseUrl}/api/assets",
                headers = headers,
                jsonBody = body,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            )
            ensureSuccess(resp)
        }
    }

    /**
     * Pre-checks files against the Immich server using SHA-1 hashes (`POST /api/assets/bulk-upload-check`)
     * before uploading any payload bytes.
     */
    suspend fun checkBulkDuplicates(items: List<ImmichBulkCheckItem>): List<ImmichBulkCheckResult> {
        if (items.isEmpty()) return emptyList()
        return executeWithTierFailover { ep ->
            val headers = ImmichAuthHeaders.buildHeaders(ep.config)
            val policy = policyFor(ep.tierState)
            val out = ArrayList<ImmichBulkCheckResult>(items.size)
            items.chunked(policy.bulkCheckBatchSize).forEach { chunk ->
                val payload = ImmichJson.stringify(
                    ImmichJson.obj(
                        "assets" to chunk.map { item ->
                            mapOf(
                                "id" to item.localId,
                                "checksum" to item.sha1Hex.trim().lowercase(Locale.US)
                            )
                        }
                    )
                )
                val resp = transport.requestJson(
                    method = "POST",
                    url = "${ep.baseUrl}/api/assets/bulk-upload-check",
                    headers = headers,
                    jsonBody = payload,
                    connectTimeoutMs = policy.connectTimeoutMs,
                    readTimeoutMs = policy.readTimeoutMs
                )
                ensureSuccess(resp)
                val root = ImmichJson.parseObjectOrNull(resp.bodyText)
                val results = root?.array("results")?.objects().orEmpty()
                results.forEach { r ->
                    val id = r.nonBlankString("id") ?: return@forEach
                    val action = r.nonBlankString("action")?.lowercase(Locale.US).orEmpty()
                    val reason = r.nonBlankString("reason")
                    val existingAssetId = r.nonBlankString("assetId")
                    val isDup = action == "reject" && reason.equals("duplicate", ignoreCase = true)
                    out += ImmichBulkCheckResult(
                        localId = id,
                        isDuplicate = isDup,
                        existingAssetId = existingAssetId,
                        reason = reason
                    )
                }
            }
            out
        }
    }

    suspend fun <T> fetchThumbnailStream(
        assetId: String,
        size: ImmichThumbSize = ImmichThumbSize.THUMBNAIL,
        consumer: suspend (InputStream, String?) -> T
    ): T = executeWithTierFailover { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val url = "${ep.baseUrl}/api/assets/${encodePathSegment(assetId)}/thumbnail?size=${size.apiValue}"
        transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.IMMICH,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = "immich:${ep.baseUrl}"
        ) {
            transport.streamGet(
                url = url,
                headers = headers,
                offsetBytes = 0L,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = policy.readTimeoutMs
            ) { _, contentType, _, bodyStream ->
                consumer(bodyStream, contentType)
            }
        }
    }

    suspend fun downloadOriginalStream(
        assetId: String,
        output: OutputStream,
        offsetBytes: Long = 0L,
        expectedTotalBytes: Long = -1L,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long = executeWithTierFailover(allowRetryFailover = offsetBytes == 0L) { ep ->
        val headers = ImmichAuthHeaders.buildHeaders(ep.config)
        val policy = policyFor(ep.tierState)
        val url = "${ep.baseUrl}/api/assets/${encodePathSegment(assetId)}/original"
        val readTimeout = ServiceTransferPolicy.readTimeoutMs(
            RemoteServiceId.IMMICH,
            expectedTotalBytes.coerceAtLeast(0L)
        ).toInt()

        transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.IMMICH,
            direction = TransferDirection.DOWNLOAD,
            sizeBytes = expectedTotalBytes.coerceAtLeast(0L),
            sessionKey = "immich:${ep.baseUrl}"
        ) {
            transport.streamGet(
                url = url,
                headers = headers,
                offsetBytes = offsetBytes.coerceAtLeast(0L),
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = readTimeout
            ) { statusCode, _, contentLength, bodyStream ->
                val effectiveOffset = if (offsetBytes > 0L && statusCode == 206) offsetBytes else 0L
                val totalBytes = when {
                    expectedTotalBytes > 0L -> expectedTotalBytes
                    contentLength > 0L -> effectiveOffset + contentLength
                    else -> -1L
                }
                val buffer = ByteArray(policy.streamBufferBytes)
                var bytesRead = 0L
                var lastNotified = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Immich download cancelled")
                    val read = bodyStream.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        output.write(buffer, 0, read)
                        bytesRead += read
                        if (bytesRead - lastNotified >= PROGRESS_NOTIFY_BYTES) {
                            lastNotified = bytesRead
                            onProgress(effectiveOffset + bytesRead, totalBytes)
                        }
                    }
                }
                output.flush()
                onProgress(effectiveOffset + bytesRead, totalBytes)
                bytesRead
            }
        }
    }

    suspend fun uploadAssetStream(
        fileName: String,
        mimeType: String,
        fileBytes: Long,
        input: InputStream,
        deviceAssetId: String,
        createdAtMs: Long,
        modifiedAtMs: Long,
        sha1Hex: String? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ImmichUploadOutcome {
        val ep = resolveActiveEndpoint()
        val effectiveEndpoint = if (
            ep.tierState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED &&
            fileBytes > ServiceTransferPolicy.IMMICH_TIER_2_CEILING_BYTES
        ) {
            if (ep.config.hasTier1Endpoint) {
                val upgraded = endpointResolver.recheckLocalTier1(RemoteServiceId.IMMICH)
                if (upgraded.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL &&
                    !upgraded.activeBaseUrl.isNullOrBlank()
                ) {
                    ep.copy(
                        baseUrl = normalizeBaseUrl(upgraded.activeBaseUrl),
                        tierState = upgraded.state
                    )
                } else {
                    throw ImmichDeferredForTier1Exception(
                        "Uploads over 95 MB are deferred on Tier 2 Hosted until Tier 1 Local IP connects."
                    )
                }
            } else {
                throw ImmichDeferredForTier1Exception(
                    "Uploads over 95 MB exceed Immich Tier 2 payload ceiling."
                )
            }
        } else {
            ep
        }

        val policy = policyFor(effectiveEndpoint.tierState)
        val headers = LinkedHashMap<String, String>(ImmichAuthHeaders.buildHeaders(effectiveEndpoint.config))
        sha1Hex?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let { hex ->
            headers["x-immich-checksum"] = hex
        }
        val fields = listOf(
            "deviceAssetId" to deviceAssetId,
            "deviceId" to DEVICE_ID,
            "fileCreatedAt" to ImmichJson.formatIsoUtc(createdAtMs),
            "fileModifiedAt" to ImmichJson.formatIsoUtc(modifiedAtMs)
        )
        val readTimeout = ServiceTransferPolicy.readTimeoutMs(
            RemoteServiceId.IMMICH,
            fileBytes.coerceAtLeast(0L)
        ).toInt()

        val resp = transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.IMMICH,
            direction = TransferDirection.UPLOAD,
            sizeBytes = fileBytes.coerceAtLeast(0L),
            sessionKey = "immich:${effectiveEndpoint.baseUrl}"
        ) {
            transport.uploadMultipart(
                url = "${effectiveEndpoint.baseUrl}/api/assets",
                headers = headers,
                fields = fields,
                fileFieldName = "assetData",
                fileName = fileName,
                fileMimeType = mimeType,
                fileBytes = fileBytes,
                input = input,
                bufferSizeBytes = policy.streamBufferBytes,
                connectTimeoutMs = policy.connectTimeoutMs,
                readTimeoutMs = readTimeout,
                isCancelled = isCancelled,
                onBytesSent = { sent -> onProgress(sent, fileBytes) }
            )
        }
        ensureSuccess(resp)

        val obj = ImmichJson.parseObjectOrNull(resp.bodyText)
        val assetId = obj?.nonBlankString("id")
            ?: throw IOException("Immich upload succeeded without returning asset ID")
        val status = obj.nonBlankString("status") ?: "created"
        val isDup = status.equals("duplicate", ignoreCase = true) ||
            obj.boolean("duplicate") == true

        return ImmichUploadOutcome(
            assetId = assetId,
            status = status,
            isDuplicate = isDup,
            bytesTransferred = fileBytes.coerceAtLeast(0L),
            tierState = effectiveEndpoint.tierState
        )
    }

    private suspend fun resolveActiveEndpoint(): ResolvedImmichEndpoint {
        val config = configRepository.getConfig(RemoteServiceId.IMMICH)
        if (!config.isEnabled || !config.hasSavedCredentials) {
            throw ImmichNotConfiguredException("Immich is disabled or missing saved server credentials.")
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.IMMICH)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.IMMICH, configOverride = config)
        }
        val baseUrl = snap.activeBaseUrl?.takeIf { it.isNotBlank() && snap.state.isReachable }
            ?: throw ImmichUnreachableException(snap.statusMessage ?: "Immich server unreachable")
        return ResolvedImmichEndpoint(
            config = config,
            baseUrl = normalizeBaseUrl(baseUrl),
            tierState = snap.state
        )
    }

    private suspend fun <T> executeWithTierFailover(
        allowRetryFailover: Boolean = true,
        block: suspend (ResolvedImmichEndpoint) -> T
    ): T {
        val primary = resolveActiveEndpoint()
        return try {
            block(primary)
        } catch (ce: CancellationException) {
            throw ce
        } catch (httpEx: ImmichHttpException) {
            throw httpEx
        } catch (deferred: ImmichDeferredForTier1Exception) {
            throw deferred
        } catch (io: IOException) {
            if (!allowRetryFailover ||
                primary.tierState != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
                !primary.config.hasTier2Endpoint
            ) {
                throw io
            }
            val reResolved = endpointResolver.resolve(RemoteServiceId.IMMICH, configOverride = primary.config)
            val fallbackUrl = reResolved.activeBaseUrl?.takeIf {
                reResolved.state == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && it.isNotBlank()
            } ?: throw io
            block(
                ResolvedImmichEndpoint(
                    config = primary.config,
                    baseUrl = normalizeBaseUrl(fallbackUrl),
                    tierState = reResolved.state
                )
            )
        }
    }

    private fun policyFor(state: TwoTierConnectionState): TierTransportPolicy {
        return if (state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
            TierTransportPolicy(
                connectTimeoutMs = 3_000,
                readTimeoutMs = 30_000,
                streamBufferBytes = 128 * 1024,
                bulkCheckBatchSize = 500,
                defaultPageSize = 200
            )
        } else {
            TierTransportPolicy(
                connectTimeoutMs = 8_000,
                readTimeoutMs = 60_000,
                streamBufferBytes = 32 * 1024,
                bulkCheckBatchSize = 100,
                defaultPageSize = 80
            )
        }
    }

    private fun ensureSuccess(response: ImmichHttpResponse) {
        if (response.statusCode in 200..299) return
        throw buildHttpException(response.statusCode, response.bodyText, response.headers)
    }

    private fun parseTimeBuckets(raw: String): List<ImmichTimeBucket> {
        val arr = ImmichJson.parseArrayOrNull(raw) ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val key = obj.nonBlankString("timeBucket") ?: return@mapNotNull null
            val count = obj.int("count") ?: 0
            ImmichTimeBucket(
                timeBucket = key,
                label = ImmichAsset.formatBucketLabel(key),
                count = count
            )
        }
    }

    private fun parseTimelineBucketAssets(raw: String): List<ImmichAsset> {
        val parsed = runCatching { ImmichJson.parse(raw) }.getOrNull() ?: return emptyList()
        return when (parsed) {
            is ImmichJsonArray -> parsed.objects().mapNotNull(::parseAsset)
            is ImmichJsonObject -> parseColumnarAssets(parsed)
            else -> emptyList()
        }
    }

    private fun parseColumnarAssets(obj: ImmichJsonObject): List<ImmichAsset> {
        val ids = obj.array("id")?.strings().orEmpty()
        if (ids.isEmpty()) return emptyList()

        val isImageCol = obj.array("isImage")?.elements.orEmpty()
        val typeCol = obj.array("type")?.elements.orEmpty()
        val nameCol = obj.array("originalFileName")?.elements.orEmpty()
        val mimeCol = obj.array("originalMimeType")?.elements.orEmpty()
        val checksumCol = obj.array("checksum")?.elements.orEmpty()
        val createdCol = obj.array("fileCreatedAt")?.elements.orEmpty()
        val modifiedCol = obj.array("fileModifiedAt")?.elements.orEmpty()
        val durationCol = obj.array("duration")?.elements.orEmpty()
        val favCol = obj.array("isFavorite")?.elements.orEmpty()
        val trashedCol = obj.array("isTrashed")?.elements.orEmpty()
        val archivedCol = obj.array("isArchived")?.elements.orEmpty()
        val liveCol = obj.array("livePhotoVideoId")?.elements.orEmpty()
        val cityCol = obj.array("city")?.elements.orEmpty()
        val countryCol = obj.array("country")?.elements.orEmpty()
        val latCol = obj.array("latitude")?.elements.orEmpty()
        val lonCol = obj.array("longitude")?.elements.orEmpty()

        return ids.mapIndexed { idx, id ->
            val isImageFlag = (isImageCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asBoolean
            val rawType = (typeCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString
            val type = when {
                rawType != null -> ImmichAssetType.fromApi(rawType)
                isImageFlag == true -> ImmichAssetType.IMAGE
                isImageFlag == false -> ImmichAssetType.VIDEO
                else -> ImmichAssetType.IMAGE
            }
            val createdIso = (createdCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString.orEmpty()
            val modifiedIso = (modifiedCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString ?: createdIso
            val defaultExt = if (type == ImmichAssetType.VIDEO) "mp4" else "jpg"
            val fileName = (nameCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString
                ?.takeIf { it.isNotBlank() }
                ?: "immich_${id.take(8)}.$defaultExt"
            val city = (cityCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString
            val country = (countryCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString
            val lat = (latCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asDouble
            val lon = (lonCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asDouble
            val exif = if (city != null || country != null || lat != null || lon != null) {
                ImmichExifInfo(city = city, country = country, latitude = lat, longitude = lon)
            } else null

            ImmichAsset(
                id = id,
                type = type,
                originalFileName = fileName,
                originalMimeType = (mimeCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString,
                checksum = (checksumCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString,
                fileCreatedAtIso = createdIso,
                fileModifiedAtIso = modifiedIso,
                createdAtMs = ImmichJson.parseIsoTimestampMs(createdIso),
                modifiedAtMs = ImmichJson.parseIsoTimestampMs(modifiedIso),
                durationText = (durationCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString
                    ?.takeIf { it.isNotBlank() && it != "0:00:00.00000" && it != "0:00:00.000000" },
                isFavorite = (favCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asBoolean == true,
                isTrashed = (trashedCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asBoolean == true,
                isArchived = (archivedCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asBoolean == true,
                livePhotoVideoId = (liveCol.getOrNull(idx) as? ImmichJsonPrimitive)?.asString,
                exif = exif
            )
        }
    }

    private fun parseSearchResults(raw: String): List<ImmichAsset> {
        val root = ImmichJson.parseObjectOrNull(raw) ?: return emptyList()
        val itemsArray = root.obj("assets")?.array("items")
            ?: root.array("items")
            ?: return emptyList()
        return itemsArray.objects().mapNotNull(::parseAsset)
    }

    private fun parseAlbums(raw: String, defaultShared: Boolean): List<ImmichAlbum> {
        val arr = ImmichJson.parseArrayOrNull(raw) ?: return emptyList()
        return arr.objects().mapNotNull { parseAlbum(it, defaultShared) }
    }

    private fun parseAlbum(obj: ImmichJsonObject, defaultShared: Boolean): ImmichAlbum? {
        val id = obj.nonBlankString("id") ?: return null
        val name = obj.nonBlankString("albumName") ?: "Untitled Album"
        val thumbId = obj.nonBlankString("albumThumbnailAssetId")
            ?: obj.nonBlankString("thumbnailAssetId")
        val updatedMs = ImmichJson.parseIsoTimestampMs(
            obj.nonBlankString("updatedAt") ?: obj.nonBlankString("createdAt")
        )
        return ImmichAlbum(
            id = id,
            albumName = name,
            description = obj.string("description").orEmpty(),
            assetCount = obj.int("assetCount") ?: 0,
            thumbnailAssetId = thumbId,
            isShared = obj.boolean("shared") ?: defaultShared,
            updatedAtMs = updatedMs
        )
    }

    private fun parseAsset(obj: ImmichJsonObject): ImmichAsset? {
        val id = obj.nonBlankString("id") ?: return null
        val type = ImmichAssetType.fromApi(obj.nonBlankString("type"))
        val defaultExt = if (type == ImmichAssetType.VIDEO) "mp4" else "jpg"
        val fileName = obj.nonBlankString("originalFileName") ?: "immich_${id.take(8)}.$defaultExt"
        val createdIso = obj.nonBlankString("fileCreatedAt")
            ?: obj.nonBlankString("localDateTime")
            ?: obj.nonBlankString("createdAt")
            .orEmpty()
        val modifiedIso = obj.nonBlankString("fileModifiedAt")
            ?: obj.nonBlankString("updatedAt")
            ?: createdIso

        val exifObj = obj.obj("exifInfo")
        val exif = exifObj?.let { ex ->
            ImmichExifInfo(
                make = ex.nonBlankString("make"),
                model = ex.nonBlankString("model"),
                lensModel = ex.nonBlankString("lensModel"),
                fNumber = ex.double("fNumber"),
                focalLength = ex.double("focalLength"),
                iso = ex.int("iso"),
                exposureTime = ex.nonBlankString("exposureTime"),
                width = ex.int("exifImageWidth"),
                height = ex.int("exifImageHeight"),
                fileSizeBytes = ex.long("fileSizeInByte")?.coerceAtLeast(0L),
                city = ex.nonBlankString("city"),
                state = ex.nonBlankString("state"),
                country = ex.nonBlankString("country"),
                latitude = ex.double("latitude"),
                longitude = ex.double("longitude"),
                description = ex.nonBlankString("description")
            )
        }
        val rawDuration = obj.nonBlankString("duration")
            ?.takeIf { it != "0:00:00.00000" && it != "0:00:00.000000" }

        return ImmichAsset(
            id = id,
            type = type,
            originalFileName = fileName,
            originalMimeType = obj.nonBlankString("originalMimeType"),
            checksum = obj.nonBlankString("checksum"),
            fileCreatedAtIso = createdIso,
            fileModifiedAtIso = modifiedIso,
            createdAtMs = ImmichJson.parseIsoTimestampMs(createdIso),
            modifiedAtMs = ImmichJson.parseIsoTimestampMs(modifiedIso),
            durationText = rawDuration,
            isFavorite = obj.boolean("isFavorite") == true,
            isTrashed = obj.boolean("isTrashed") == true,
            isArchived = obj.boolean("isArchived") == true,
            livePhotoVideoId = obj.nonBlankString("livePhotoVideoId"),
            exif = exif
        )
    }

    private fun encodeQuery(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name())

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    companion object {
        const val DEVICE_ID = "Suite1337-Android"
        private const val PROGRESS_NOTIFY_BYTES = 128L * 1024L

        fun normalizeBaseUrl(raw: String): String =
            raw.trim().trimEnd('/').removeSuffix("/api")
    }
}

private fun buildHttpException(
    statusCode: Int,
    bodyText: String,
    headers: Map<String, String>
): ImmichHttpException {
    val retryAfter = headers["retry-after"]?.trim()?.toLongOrNull()
    val parsedMsg = ImmichJson.parseObjectOrNull(bodyText)?.nonBlankString("message")
        ?: bodyText.trim().take(200).ifBlank { "HTTP $statusCode" }
    val retryable = statusCode == 408 || statusCode == 429 || statusCode >= 500
    val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(parsedMsg) ?: "HTTP $statusCode"
    return ImmichHttpException(
        statusCode = statusCode,
        message = "Immich HTTP $statusCode: $safeMsg",
        isRetryable = retryable,
        retryAfterSeconds = retryAfter
    )
}
