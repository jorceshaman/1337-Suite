package com.danielsapps.suite1337.core.remote.immich

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ImmichVideoStreamConfig(
    val assetId: String,
    val playbackUri: Uri,
    val originalFallbackUri: Uri,
    val headers: Map<String, String>,
    val allowedAuthority: String,
    val tierState: TwoTierConnectionState
)

/**
 * Builds authenticated, origin-locked Media3 / ExoPlayer [MediaSource.Factory] instances for direct
 * Immich video streaming over Tier 1 LAN or Tier 2 Hosted Web without exposing credentials in URLs.
 */
@OptIn(UnstableApi::class)
class ImmichMedia3StreamFactory(
    private val context: Context,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver
) {

    suspend fun resolveVideoStreamConfig(assetId: String): ImmichVideoStreamConfig {
        val config = configRepository.getConfig(RemoteServiceId.IMMICH)
        if (!config.isEnabled || !config.hasSavedCredentials) {
            throw ImmichNotConfiguredException("Immich is disabled or missing saved server credentials.")
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.IMMICH)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.IMMICH, configOverride = config)
        }
        val baseUrl = snap.activeBaseUrl?.takeIf { snap.state.isReachable && it.isNotBlank() }
            ?.let(ImmichApiClient::normalizeBaseUrl)
            ?: throw ImmichUnreachableException(snap.statusMessage ?: "Immich server unreachable")

        val encodedId = Uri.encode(assetId)
        val playbackUri = Uri.parse("$baseUrl/api/assets/$encodedId/video/playback")
        val originalUri = Uri.parse("$baseUrl/api/assets/$encodedId/original")
        val headers = ImmichAuthHeaders.buildHeaders(config)
        val authority = playbackUri.authority.orEmpty()

        registerStreamAuth(playbackUri, authority, headers)
        registerStreamAuth(originalUri, authority, headers)

        return ImmichVideoStreamConfig(
            assetId = assetId,
            playbackUri = playbackUri,
            originalFallbackUri = originalUri,
            headers = headers,
            allowedAuthority = authority,
            tierState = snap.state
        )
    }

    fun createMediaSourceFactory(streamConfig: ImmichVideoStreamConfig): MediaSource.Factory {
        return buildMediaSourceFactory(
            context = context,
            uri = streamConfig.playbackUri,
            headers = streamConfig.headers,
            allowedAuthority = streamConfig.allowedAuthority,
            tierState = streamConfig.tierState
        )
    }

    private class OriginLockedHttpDataSourceFactory(
        private val allowedAuthority: String,
        private val headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ) : DataSource.Factory {
        private val delegateFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Suite1337-Media3/1.0")
            .setConnectTimeoutMs(connectTimeoutMs)
            .setReadTimeoutMs(readTimeoutMs)
            .setAllowCrossProtocolRedirects(false)

        override fun createDataSource(): DataSource {
            return OriginLockedHttpDataSource(
                allowedAuthority = allowedAuthority,
                headers = headers,
                delegate = delegateFactory.createDataSource()
            )
        }
    }

    private class OriginLockedHttpDataSource(
        private val allowedAuthority: String,
        private val headers: Map<String, String>,
        private val delegate: HttpDataSource
    ) : DataSource {
        override fun addTransferListener(transferListener: TransferListener) {
            delegate.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            delegate.clearAllRequestProperties()
            val scheme = dataSpec.uri.scheme?.lowercase(Locale.US)
            val authority = dataSpec.uri.authority
            if (scheme in setOf("http", "https") &&
                authority != null &&
                authority.equals(allowedAuthority, ignoreCase = true)
            ) {
                headers.forEach { (key, value) ->
                    delegate.setRequestProperty(key, value)
                }
            }
            return delegate.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate.read(buffer, offset, length)

        override fun getUri(): Uri? = delegate.uri

        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

        override fun close() = delegate.close()
    }

    companion object {
        private const val MAX_REGISTERED_STREAM_ENTRIES = 128
        private val registeredStreamAuth = object : java.util.LinkedHashMap<String, Pair<String, Map<String, String>>>(
            MAX_REGISTERED_STREAM_ENTRIES + 1,
            0.75f,
            true
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Pair<String, Map<String, String>>>?
            ): Boolean = size > MAX_REGISTERED_STREAM_ENTRIES
        }
        private val registryLock = Any()

        fun registerStreamAuth(
            uri: Uri,
            allowedAuthority: String,
            headers: Map<String, String>
        ) {
            if (headers.isEmpty()) return
            synchronized(registryLock) {
                registeredStreamAuth[uri.toString()] = allowedAuthority to headers
            }
        }

        fun lookupAuthForUri(uri: Uri): Pair<String, Map<String, String>>? =
            synchronized(registryLock) { registeredStreamAuth[uri.toString()] }

        fun clearRegisteredStreams() {
            synchronized(registryLock) { registeredStreamAuth.clear() }
        }

        fun buildMediaSourceFactory(
            context: Context,
            uri: Uri,
            headers: Map<String, String>,
            allowedAuthority: String = uri.authority.orEmpty(),
            tierState: TwoTierConnectionState? = null
        ): MediaSource.Factory {
            val connectMs = if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 4_000 else 10_000
            val readMs = if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 30_000 else 60_000
            val httpFactory = OriginLockedHttpDataSourceFactory(
                allowedAuthority = allowedAuthority,
                headers = headers,
                connectTimeoutMs = connectMs,
                readTimeoutMs = readMs
            )
            val upstreamFactory = DefaultDataSource.Factory(context.applicationContext, httpFactory)
            return DefaultMediaSourceFactory(upstreamFactory)
        }
    }
}

/**
 * Manages the bounded LRU working cache (`cacheDir/immich_working_cache/`) used when staging
 * original Immich assets for offline **Unified Media Studio**, **Layer Photo Studio**, **Batch
 * Image Studio**, or **Local AI Studio** editing without touching user gallery folders.
 */
class ImmichWorkingCacheManager(
    private val context: Context,
    private val apiClient: ImmichApiClient,
    private val scopedMediaStorage: ScopedMediaStorage,
    private val localSpaceProbe: LocalDiskSpaceProbe
) {
    val workingCacheDir: File
        get() = File(context.applicationContext.cacheDir, WORKING_CACHE_DIR_NAME).apply { mkdirs() }

    suspend fun stageOriginalForEditing(
        asset: ImmichAsset,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Uri = withContext(Dispatchers.IO) {
        val resolved = if (asset.fileSizeBytes <= 0L || asset.originalFileName.startsWith("immich_")) {
            runCatching { apiClient.getAssetDetails(asset.id) }.getOrNull() ?: asset
        } else {
            asset
        }

        val fallbackName = if (resolved.isVideo) {
            "immich_${resolved.id.take(8)}.mp4"
        } else {
            "immich_${resolved.id.take(8)}.jpg"
        }
        val cleanName = sanitizeDisplayName(resolved.originalFileName.ifBlank { fallbackName }, fallbackName)
        val assetFolderName = resolved.id.replace(Regex("[^a-zA-Z0-9_-]"), "").take(16).ifBlank { "asset" }
        val assetDir = File(workingCacheDir, assetFolderName).apply { mkdirs() }
        val targetFile = File(assetDir, cleanName)
        val expectedBytes = resolved.fileSizeBytes

        if (targetFile.exists() && targetFile.length() > 0L &&
            (expectedBytes <= 0L || targetFile.length() == expectedBytes)
        ) {
            runCatching { targetFile.setLastModified(System.currentTimeMillis()) }
            onProgress(targetFile.length(), targetFile.length())
            return@withContext scopedMediaStorage.fileProviderUriFor(targetFile)
        }

        pruneLruIfNeeded(incomingBytes = expectedBytes.coerceAtLeast(0L))

        val freeBytes = localSpaceProbe.availableBytes(workingCacheDir.absolutePath)
        if (expectedBytes > 0L && freeBytes != null && freeBytes < expectedBytes + HEADROOM_BYTES) {
            throw IOException("Insufficient local cache space to download ${resolved.originalFileName} for editing.")
        }

        val partFile = File(assetDir, "$cleanName.part")
        try {
            FileOutputStream(partFile, false).use { output ->
                apiClient.downloadOriginalStream(
                    assetId = resolved.id,
                    output = output,
                    offsetBytes = 0L,
                    expectedTotalBytes = expectedBytes,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
            }
            if (!partFile.exists() || partFile.length() == 0L) {
                throw IOException("Downloaded asset file was empty.")
            }
            if (expectedBytes > 0L && partFile.length() != expectedBytes) {
                throw IOException(
                    "Incomplete download for ${resolved.originalFileName}: got ${partFile.length()} of $expectedBytes bytes."
                )
            }
            Files.move(partFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            runCatching { targetFile.setLastModified(System.currentTimeMillis()) }
            scopedMediaStorage.fileProviderUriFor(targetFile)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    fun clearAll() {
        runCatching {
            val dir = File(context.applicationContext.cacheDir, WORKING_CACHE_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.deleteRecursively() }
            }
        }
    }

    private fun pruneLruIfNeeded(incomingBytes: Long) {
        val dir = workingCacheDir
        val files = dir.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.lastModified() }
            .toList()
        var currentTotal = files.sumOf { it.length().coerceAtLeast(0L) }
        val limit = (MAX_WORKING_CACHE_BYTES - incomingBytes).coerceAtLeast(64L * 1024L * 1024L)
        for (file in files) {
            if (currentTotal <= limit) break
            val size = file.length().coerceAtLeast(0L)
            if (file.delete()) {
                currentTotal -= size
                file.parentFile?.let { parent ->
                    if (parent != dir && parent.listFiles().isNullOrEmpty()) {
                        parent.delete()
                    }
                }
            }
        }
    }

    private fun sanitizeDisplayName(raw: String, fallback: String): String {
        val candidate = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[/\\\\:*?\"<>|\\r\\n\\t]"), "_")
            .trim()
            .take(120)
        return runCatching { ExplorerPathUtils.validateSingleName(candidate) }.getOrElse { fallback }
    }

    companion object {
        const val WORKING_CACHE_DIR_NAME = "immich_working_cache"
        const val MAX_WORKING_CACHE_BYTES = 512L * 1024L * 1024L
        private const val HEADROOM_BYTES = 32L * 1024L * 1024L
    }
}
