package com.danielsapps.suite1337.core.remote.documents

import android.content.Context
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutionResult
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutor
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/**
 * 2-tier OPDS v1.2 / v2.0 catalog client for **Kavita**, **Komga**, and **Calibre-Web**.
 */
class OpdsCatalogClient(
    private val appContext: Context,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy
) {

    suspend fun fetchRootFeed(): OpdsFeed = withContext(Dispatchers.IO) {
        val (baseUrl, config) = resolveBaseUrlAndConfig()
        val rootUrl = OpdsUrlResolver.resolveRootFeedUrl(baseUrl, config)
        try {
            fetchFeedInternal(rootUrl, config)
        } catch (firstErr: OpdsUnreachableException) {
            val is404 = firstErr.message?.contains("HTTP 404") == true
            if (!is404 || config.remoteRootPath.isNotBlank()) throw firstErr
            val opdsRoot = baseUrl.trimEnd('/')
                .removeSuffix("/api/opds")
                .removeSuffix("/opds/v1.2/catalog")
                .removeSuffix("/opds")
            var lastErr: OpdsUnreachableException = firstErr
            for (suffix in SmartEndpointNormalizer.OPDS_FALLBACK_PATHS) {
                val candidate = "$opdsRoot$suffix"
                if (candidate.equals(rootUrl, ignoreCase = true)) continue
                try {
                    return@withContext fetchFeedInternal(candidate, config)
                } catch (e: OpdsUnreachableException) {
                    lastErr = e
                    if (e.message?.contains("HTTP 404") != true) throw e
                }
            }
            throw lastErr
        }
    }

    suspend fun fetchFeed(feedUrl: String): OpdsFeed = withContext(Dispatchers.IO) {
        val (_, config) = resolveBaseUrlAndConfig()
        fetchFeedInternal(feedUrl, config)
    }

    suspend fun search(feed: OpdsFeed, query: String): OpdsFeed = withContext(Dispatchers.IO) {
        val (_, config) = resolveBaseUrlAndConfig()
        val template = feed.searchUrlTemplate
            ?: feed.openSearchDescriptionUrl?.let { descUrl ->
                runCatching {
                    val xml = executeTextGet(descUrl, config)
                    OpdsFeedParser.parseOpenSearchTemplate(xml, descUrl)
                }.getOrNull()
            }
            ?: throw OpdsFeedParseException("Catalog does not advertise a search endpoint.")
        val resolvedUrl = OpdsUrlResolver.expandSearchTemplate(template, query)
        fetchFeedInternal(resolvedUrl, config)
    }

    suspend fun <T> fetchCoverStream(
        coverUrl: String,
        block: suspend (InputStream, String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val (_, config) = resolveBaseUrlAndConfig()
        val conn = openConnection(coverUrl, config, accept = "image/*, */*")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("OPDS cover HTTP $code")
            }
            val mime = conn.contentType?.substringBefore(';')?.trim()
            conn.inputStream.use { stream -> block(stream, mime) }
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadAcquisitionToFile(
        href: String,
        targetFile: File,
        isStopped: () -> Boolean = { false },
        onProgressBytes: suspend (Long) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val (_, config) = resolveBaseUrlAndConfig()
        targetFile.parentFile?.mkdirs()
        val partFile = File(
            targetFile.parentFile ?: File("."),
            com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger.hiddenPartFileName(targetFile.name)
        )
        val existingLen = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L

        transferPolicy.withTransferPermit(
            serviceId = RemoteServiceId.OPDS,
            direction = TransferDirection.DOWNLOAD,
            sizeBytes = 0L,
            sessionKey = RemoteServiceId.OPDS.id
        ) {
            val conn = openConnection(href, config, accept = "*/*").apply {
                if (existingLen > 0L) setRequestProperty("Range", "bytes=$existingLen-")
            }
            val sink = com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink(partFile, targetFile.parentFile ?: File("."))
            try {
                val code = conn.responseCode
                if (code !in 200..299 && code != 416) {
                    throw IOException("OPDS download failed (HTTP $code)")
                }
                var total = 0L
                if (code == 416 && existingLen > 0L) {
                    total = existingLen
                } else {
                    val rangeStart = if (code == 206 && existingLen > 0L) {
                        com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
                            .parseContentRangeStartAndTotal(conn.getHeaderField("Content-Range"))?.first
                    } else null
                    val resumed = code == 206 && existingLen > 0L && rangeStart == existingLen
                    total = if (resumed) existingLen else 0L
                    if (!resumed && sink.currentLength > 0L) sink.truncate(0L)
                    sink.seek(total)
                    val buf = ByteArray(64 * 1024)
                    conn.inputStream.use { input ->
                        while (true) {
                            if (isStopped()) throw IOException("OPDS_PAUSED")
                            val read = input.read(buf)
                            if (read < 0) break
                            if (read > 0) {
                                sink.write(buf, 0, read)
                                total += read
                                if (total % (256 * 1024) < read) onProgressBytes(total)
                            }
                        }
                    }
                }
                sink.commitAtomic(targetFile.name)
                onProgressBytes(total)
                targetFile
            } catch (t: Throwable) {
                sink.sync()
                sink.close()
                if (t.message != "OPDS_PAUSED") {
                    runCatching { partFile.delete() }
                }
                throw t
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun downloadToStagingForReader(
        title: String,
        link: OpdsAcquisitionLink
    ): File = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "explorer_staging/opds").apply { mkdirs() }
        val safeStem = sanitizeFileStem(title)
        val target = File(dir, "${safeStem}.${link.format.extension}")
        downloadAcquisitionToFile(link.href, target)
    }

    private fun fetchFeedInternal(url: String, config: RemoteServiceConfig): OpdsFeed {
        val conn = openConnection(
            urlStr = url,
            config = config,
            accept = "application/atom+xml, application/opds+json, application/xml, application/json;q=0.9, */*;q=0.8"
        )
        return try {
            val code = conn.responseCode
            val contentType = conn.contentType
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(StandardCharsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (code !in 200..299) {
                throw OpdsUnreachableException("OPDS server returned HTTP $code")
            }
            OpdsFeedParser.parse(body, url, contentType)
        } catch (e: OpdsFeedParseException) {
            throw e
        } catch (e: OpdsUnreachableException) {
            throw e
        } catch (t: Throwable) {
            throw OpdsUnreachableException(
                SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "OPDS feed fetch failed.",
                t
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun executeTextGet(url: String, config: RemoteServiceConfig): String {
        val conn = openConnection(url, config, accept = "application/opensearchdescription+xml, application/xml, */*")
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun resolveBaseUrlAndConfig(): Pair<String, RemoteServiceConfig> {
        val config = configRepository.getConfig(RemoteServiceId.OPDS)
        if (!config.isEnabled || !config.hasSavedCredentials || !config.hasAnyEndpoint) {
            throw OpdsNotConfiguredException()
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.OPDS)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.OPDS, configOverride = config)
        }
        val activeUrl = snap.activeBaseUrl?.trim()?.trimEnd('/')
            ?: throw OpdsUnreachableException()
        return activeUrl to config
    }

    private fun openConnection(
        urlStr: String,
        config: RemoteServiceConfig,
        accept: String
    ): HttpURLConnection {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = ServiceTransferPolicy.readTimeoutMs(RemoteServiceId.OPDS, 0L).toInt()
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", accept)
            NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (k, v) ->
                setRequestProperty(k, v)
            }
            if (config.username.isNotBlank()) {
                val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
            } else if (config.apiKeyOrToken.isNotBlank()) {
                setRequestProperty("X-API-Key", config.apiKeyOrToken.trim())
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

    private fun sanitizeFileStem(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9._ -]"), "_").take(64).ifBlank { "book" }
}

/**
 * [RemoteTransferExecutor] backing background OPDS offline book/comic downloads inside
 * `RemoteTransferQueue` and exporting completed items via [ExportDestinationManager].
 */
class OpdsTransferExecutor(
    private val appContext: Context,
    private val catalogClient: OpdsCatalogClient,
    private val exportDestinationManager: ExportDestinationManager
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        val href = task.remotePath.removePrefix(OPDS_TRANSFER_PREFIX)
        val fmt = OpdsBookFormat.fromMimeOrUrl(task.mimeType, href) ?: OpdsBookFormat.EPUB
        val safeTitle = task.title.removePrefix("OPDS: ")
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .trim()
            .take(72)
            .ifBlank { "book" }
        val tmpDir = File(appContext.cacheDir, "explorer_staging/opds_dl").apply { mkdirs() }
        val tmpFile = File(tmpDir, "${task.id}.${fmt.extension}")

        return try {
            catalogClient.downloadAcquisitionToFile(
                href = href,
                targetFile = tmpFile,
                isStopped = isStopped,
                onProgressBytes = { bytes -> onCheckpoint(bytes, null, 0L) }
            )
            val displayName = if (safeTitle.endsWith(".${fmt.extension}", true)) {
                safeTitle
            } else {
                "$safeTitle.${fmt.extension}"
            }
            val exportedUri = exportDestinationManager.exportFile(
                sourceFile = tmpFile,
                extension = fmt.extension,
                mimeType = fmt.mimeType,
                filenameContext = ExportFilenameContext(originalName = safeTitle, tool = "opds"),
                useDirectDisplayName = displayName,
                recordInTransferRegistry = false
            )
            RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = tmpFile.length(),
                outputUriString = exportedUri.toString()
            )
        } catch (t: Throwable) {
            if (t.message == "OPDS_PAUSED") {
                RemoteTransferExecutionResult.Checkpointed(
                    bytesTransferred = tmpFile.length().coerceAtLeast(0L),
                    resumableSessionUri = null,
                    resumableSessionCreatedAtMs = 0L,
                    detail = "Paused"
                )
            } else {
                RemoteTransferExecutionResult.Failed(
                    errorMessage = SensitiveErrorSanitizer.sanitizeMessage(t.message) ?: "OPDS download failed.",
                    isRetryable = true
                )
            }
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    companion object {
        const val OPDS_TRANSFER_PREFIX = "opds://"
    }
}
