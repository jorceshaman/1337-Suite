package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.music.lyrics.LrcParser
import com.danielsapps.suite1337.core.music.lyrics.LyricLine
import com.danielsapps.suite1337.core.music.lyrics.LyricsDocument
import com.danielsapps.suite1337.core.music.lyrics.LyricsSource
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.ui.SubsonicApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

data class NavidromeHttpResponse(
    val statusCode: Int,
    val contentType: String?,
    val headers: Map<String, String>,
    val bodyText: String
)

data class NavidromeConnectionCheckResult(
    val capabilities: OpenSubsonicCapabilities,
    val resolvedUsername: String?,
    val tierState: TwoTierConnectionState
)

interface NavidromeHttpTransport {
    suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        formBody: String? = null,
        pinnedHostFingerprint: String = "",
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): NavidromeHttpResponse

    suspend fun <T> streamGet(
        url: String,
        headers: Map<String, String>,
        offsetBytes: Long = 0L,
        pinnedHostFingerprint: String = "",
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        consumer: suspend (statusCode: Int, contentType: String?, contentLength: Long, bodyStream: InputStream) -> T
    ): T
}

class HttpUrlConnectionNavidromeTransport(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : NavidromeHttpTransport {

    override suspend fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        formBody: String?,
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): NavidromeHttpResponse = withContext(ioDispatcher) {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url, method, headers, pinnedHostFingerprint, connectTimeoutMs, readTimeoutMs)
            if (formBody != null && method.equals("POST", ignoreCase = true)) {
                val bytes = formBody.toByteArray(StandardCharsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = runCatching {
                stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            NavidromeHttpResponse(
                statusCode = code,
                contentType = conn.contentType,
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
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        consumer: suspend (statusCode: Int, contentType: String?, contentLength: Long, bodyStream: InputStream) -> T
    ): T = withContext(ioDispatcher) {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url, "GET", headers, pinnedHostFingerprint, connectTimeoutMs, readTimeoutMs)
            if (offsetBytes > 0L) {
                conn.setRequestProperty("Range", "bytes=$offsetBytes-")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                throw NavidromeApiClient.buildHttpException(code, errBody, extractHeaders(conn))
            }
            val contentLength = conn.contentLengthLong
            val contentType = conn.contentType
            conn.inputStream.use { bodyStream ->
                consumer(code, contentType, contentLength, bodyStream)
            }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun openConnection(
        url: String,
        method: String,
        headers: Map<String, String>,
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = pinnedHostFingerprint,
                    useClassicalTlsFallback = useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json, */*")
            setRequestProperty("User-Agent", NavidromeProtocol.DEFAULT_USER_AGENT)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }

    private fun extractHeaders(conn: HttpURLConnection): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        conn.headerFields?.forEach { (k, v) ->
            if (!k.isNullOrBlank() && !v.isNullOrEmpty()) {
                map[k.lowercase(Locale.US)] = v.firstOrNull().orEmpty()
            }
        }
        return map
    }
}

private data class ResolvedNavidromeEndpoint(
    val config: RemoteServiceConfig,
    val baseUrl: String,
    val tierState: TwoTierConnectionState
)

/**
 * Dedicated 2-tier OpenSubsonic / Navidrome REST client enforcing:
 * 1. HTTP status validation strictly BEFORE Subsonic JSON parsing.
 * 2. Hard lockout circuit breaker on Subsonic Error `40` and `44` (zero retries, zero failover).
 * 3. Mutual exclusion between API Key (`apiKey`) and Salted Token (`u`/`t`/`s`) auth (zero Error `43`).
 * 4. All entity IDs parsed strictly as `String` (only `musicFolderId` is `Int`).
 * 5. Fixed `c=1337Suite`, `v=1.16.1`, `f=json`, and `User-Agent: 1337Suite/1.0 (Android)`.
 */
class NavidromeApiClient(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    val circuitBreaker: NavidromeAuthCircuitBreaker,
    private val transport: NavidromeHttpTransport = HttpUrlConnectionNavidromeTransport(),
    private val saltGenerator: () -> String = { NavidromeAuthParams.generateSaltHex() },
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val _capabilities = MutableStateFlow(OpenSubsonicCapabilities())
    val capabilities: StateFlow<OpenSubsonicCapabilities> = _capabilities.asStateFlow()

    private val _resolvedUsername = MutableStateFlow<String?>(null)
    val resolvedUsername: StateFlow<String?> = _resolvedUsername.asStateFlow()

    fun currentCapabilities(): OpenSubsonicCapabilities = _capabilities.value

    suspend fun getOpenSubsonicExtensions(
        configOverride: RemoteServiceConfig? = null
    ): OpenSubsonicCapabilities = executeWithTierFailover(
        requiresAuth = false,
        configOverride = configOverride
    ) { ep ->
        val params = NavidromeAuthParams.buildBaseParams()
        val url = buildUrl(ep.baseUrl, "getOpenSubsonicExtensions", params)
        val headers = NavidromeCustomHeaders.parse(ep.config.customHeadersRaw)
        val resp = transport.execute(
            method = "GET",
            url = url,
            headers = headers,
            pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
            connectTimeoutMs = connectTimeoutFor(ep.tierState),
            readTimeoutMs = readTimeoutFor(ep.tierState)
        )
        val sub = parseSubsonicResponseCheckingHttpFirst(resp)
        val extMap = LinkedHashMap<String, List<Int>>()
        val rawExts = sub.array("openSubsonicExtensions")
            ?: sub.obj("openSubsonicExtensions")?.array("extension")
        rawExts?.objects()?.forEach { ext ->
            val name = ext.nonBlankString("name") ?: return@forEach
            val versions = ext.array("versions")?.elements
                ?.mapNotNull { (it as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive)?.asInt }
                .orEmpty()
            extMap[name] = versions
        }
        val caps = OpenSubsonicCapabilities(
            extensions = extMap,
            serverType = sub.string("type").orEmpty(),
            serverVersion = sub.string("serverVersion").orEmpty(),
            probedAtMs = clockMs()
        )
        _capabilities.value = caps
        caps
    }

    suspend fun verifyConnectionAndCapabilities(
        configOverride: RemoteServiceConfig? = null
    ): NavidromeConnectionCheckResult {
        val caps = runCatching { getOpenSubsonicExtensions(configOverride) }
            .getOrDefault(_capabilities.value)
        val cfg = configOverride ?: configRepository.getConfig(RemoteServiceId.NAVIDROME)
        val username: String? = if (cfg.apiKeyOrToken.trim().isNotEmpty()) {
            try {
                getTokenInfo(configOverride).username
            } catch (err: SubsonicApiException) {
                if (err.errorCode == 40 || err.errorCode == 44) throw err
                // Older servers may omit tokenInfo even with valid API key; verify via ping.
                ping(configOverride)
                null
            }
        } else {
            ping(configOverride)
            cfg.username.trim().takeIf { it.isNotEmpty() }
        }
        _resolvedUsername.value = username
        val tierState = endpointResolver.getSnapshot(RemoteServiceId.NAVIDROME).state
        return NavidromeConnectionCheckResult(
            capabilities = caps,
            resolvedUsername = username,
            tierState = tierState
        )
    }

    suspend fun getTokenInfo(
        configOverride: RemoteServiceConfig? = null
    ): NavidromeTokenInfo = executeWithTierFailover(
        requiresAuth = true,
        configOverride = configOverride
    ) { ep ->
        val sub = callAuthenticated(ep, "tokenInfo", emptyList(), preferPost = false)
        val infoObj = sub.obj("tokenInfo") ?: sub
        val user = infoObj.nonBlankString("username") ?: infoObj.nonBlankString("user").orEmpty()
        if (user.isNotEmpty()) {
            _resolvedUsername.value = user
        }
        NavidromeTokenInfo(username = user)
    }

    suspend fun ping(
        configOverride: RemoteServiceConfig? = null
    ): Boolean = executeWithTierFailover(
        requiresAuth = true,
        configOverride = configOverride
    ) { ep ->
        callAuthenticated(ep, "ping", emptyList(), preferPost = false)
        true
    }

    suspend fun getMusicFolders(
        configOverride: RemoteServiceConfig? = null
    ): List<NavidromeMusicFolder> = executeWithTierFailover(
        requiresAuth = true,
        configOverride = configOverride
    ) { ep ->
        val sub = callAuthenticated(ep, "getMusicFolders", emptyList(), preferPost = false)
        val container = sub.obj("musicFolders") ?: return@executeWithTierFailover emptyList()
        extractObjectsList(container, "musicFolder").mapNotNull { obj ->
            val id = obj.int("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: "Folder $id"
            NavidromeMusicFolder(id = id, name = name)
        }
    }

    suspend fun getGenres(): List<NavidromeGenre> = executeWithTierFailover(requiresAuth = true) { ep ->
        val sub = callAuthenticated(ep, "getGenres", emptyList(), preferPost = false)
        val container = sub.obj("genres") ?: return@executeWithTierFailover emptyList()
        extractObjectsList(container, "genre").mapNotNull { obj ->
            val name = obj.nonBlankString("value") ?: obj.nonBlankString("name") ?: return@mapNotNull null
            NavidromeGenre(
                name = name,
                songCount = obj.int("songCount") ?: 0,
                albumCount = obj.int("albumCount") ?: 0
            )
        }
    }

    suspend fun getArtists(musicFolderId: Int? = null): List<NavidromeArtist> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val extra = buildList {
                musicFolderId?.let { add("musicFolderId" to it.toString()) }
            }
            val sub = callAuthenticated(ep, "getArtists", extra, preferPost = false)
            val artistsObj = sub.obj("artists") ?: return@executeWithTierFailover emptyList()
            val indexes = extractObjectsList(artistsObj, "index")
            val out = ArrayList<NavidromeArtist>()
            indexes.forEach { idx ->
                extractObjectsList(idx, "artist").forEach { obj ->
                    parseArtist(obj)?.let(out::add)
                }
            }
            out
        }

    suspend fun getArtist(artistId: String): Pair<NavidromeArtist?, List<NavidromeAlbum>> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(ep, "getArtist", listOf("id" to artistId), preferPost = false)
            val obj = sub.obj("artist") ?: return@executeWithTierFailover (null to emptyList())
            val artist = parseArtist(obj)
            val albums = extractObjectsList(obj, "album").mapNotNull(::parseAlbum)
            artist to albums
        }

    suspend fun getAlbum(albumId: String): Pair<NavidromeAlbum?, List<NavidromeSong>> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(ep, "getAlbum", listOf("id" to albumId), preferPost = false)
            val obj = sub.obj("album") ?: return@executeWithTierFailover (null to emptyList())
            val album = parseAlbum(obj)
            val songs = extractObjectsList(obj, "song").mapNotNull(::parseSong)
            album to songs
        }

    suspend fun getAlbumList2(
        type: String,
        size: Int = 200,
        offset: Int = 0,
        musicFolderId: Int? = null,
        genre: String? = null
    ): List<NavidromeAlbum> = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            add("type" to type)
            add("size" to size.coerceIn(1, 500).toString())
            add("offset" to offset.coerceAtLeast(0).toString())
            musicFolderId?.let { add("musicFolderId" to it.toString()) }
            genre?.takeIf { it.isNotBlank() }?.let { add("genre" to it) }
        }
        val sub = callAuthenticated(ep, "getAlbumList2", extra, preferPost = false)
        val container = sub.obj("albumList2") ?: return@executeWithTierFailover emptyList()
        extractObjectsList(container, "album").mapNotNull(::parseAlbum)
    }

    suspend fun search3(
        query: String,
        artistCount: Int = 25,
        albumCount: Int = 50,
        songCount: Int = 100,
        musicFolderId: Int? = null
    ): NavidromeSearchResult = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            add("query" to query)
            add("artistCount" to artistCount.coerceIn(0, 200).toString())
            add("albumCount" to albumCount.coerceIn(0, 200).toString())
            add("songCount" to songCount.coerceIn(0, 500).toString())
            musicFolderId?.let { add("musicFolderId" to it.toString()) }
        }
        val sub = callAuthenticated(ep, "search3", extra, preferPost = false)
        val container = sub.obj("searchResult3") ?: return@executeWithTierFailover NavidromeSearchResult()
        NavidromeSearchResult(
            artists = extractObjectsList(container, "artist").mapNotNull(::parseArtist),
            albums = extractObjectsList(container, "album").mapNotNull(::parseAlbum),
            songs = extractObjectsList(container, "song").mapNotNull(::parseSong)
        )
    }

    suspend fun <T> fetchCoverArtStream(
        coverArtId: String,
        sizePx: Int? = null,
        consumer: suspend (InputStream, String?) -> T
    ): T = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            add("id" to coverArtId)
            if (sizePx != null && sizePx > 0) add("size" to sizePx.toString())
        }
        val url = buildUrl(ep.baseUrl, "getCoverArt", NavidromeAuthParams.buildAuthenticatedParams(ep.config, saltGenerator) + extra)
        val headers = NavidromeCustomHeaders.parse(ep.config.customHeadersRaw)
        transport.streamGet(
            url = url,
            headers = headers,
            pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
            connectTimeoutMs = connectTimeoutFor(ep.tierState),
            readTimeoutMs = readTimeoutFor(ep.tierState)
        ) { _, contentType, _, bodyStream ->
            if (isSubsonicStructuredErrorContentType(contentType)) {
                val errBody = bodyStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                parseSubsonicResponseCheckingHttpFirst(
                    NavidromeHttpResponse(200, contentType, emptyMap(), errBody)
                )
                throw IOException("Unexpected non-image response for cover art")
            }
            consumer(bodyStream, contentType)
        }
    }

    /**
     * Resolves a fresh authenticated `/rest/stream` URL + headers for ExoPlayer streaming.
     * Enforces circuit-breaker guard before constructing URLs.
     */
    suspend fun buildStreamHttpSpec(
        songId: String,
        quality: NavidromeStreamQuality,
        timeOffsetSec: Long = 0L
    ): NavidromeResolvedStreamSpec {
        circuitBreaker.ensurePermitted()
        val ep = resolveEndpoint(requiresAuth = true, configOverride = null)
        val extra = buildList {
            add("id" to songId)
            if (quality.isTranscoded) {
                add("format" to quality.formatParam)
                add("estimateContentLength" to "true")
                quality.maxBitRateKbps?.let { add("maxBitRate" to it.toString()) }
                if (timeOffsetSec > 0L) {
                    add("timeOffset" to timeOffsetSec.toString())
                }
            } else {
                add("format" to "raw")
            }
        }
        val url = buildUrl(
            baseUrl = ep.baseUrl,
            endpoint = "stream",
            params = NavidromeAuthParams.buildAuthenticatedParams(ep.config, saltGenerator) + extra
        )
        return NavidromeResolvedStreamSpec(
            url = url,
            headers = NavidromeCustomHeaders.parse(ep.config.customHeadersRaw),
            pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
            tierState = ep.tierState,
            quality = quality,
            timeOffsetSec = if (quality.isTranscoded) timeOffsetSec.coerceAtLeast(0L) else 0L,
            supportsTranscodeOffset = _capabilities.value.transcodeOffset
        )
    }

    suspend fun downloadSongStream(
        songId: String,
        output: OutputStream,
        offsetBytes: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Pair<Long, TwoTierConnectionState> = transferPolicy.withTransferPermit(
        serviceId = RemoteServiceId.NAVIDROME,
        direction = TransferDirection.DOWNLOAD
    ) {
        executeWithTierFailover(requiresAuth = true) { ep ->
            val extra = listOf("id" to songId, "format" to "raw")
            val url = buildUrl(
                baseUrl = ep.baseUrl,
                endpoint = "download",
                params = NavidromeAuthParams.buildAuthenticatedParams(ep.config, saltGenerator) + extra
            )
            val headers = NavidromeCustomHeaders.parse(ep.config.customHeadersRaw)
            val bytes = transport.streamGet(
                url = url,
                headers = headers,
                offsetBytes = offsetBytes,
                pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
                connectTimeoutMs = connectTimeoutFor(ep.tierState),
                readTimeoutMs = 120_000
            ) { statusCode, contentType, contentLength, bodyStream ->
                if (isSubsonicStructuredErrorContentType(contentType)) {
                    val errText = bodyStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                    parseSubsonicResponseCheckingHttpFirst(
                        NavidromeHttpResponse(statusCode, contentType, emptyMap(), errText)
                    )
                    throw IOException("Unexpected JSON response for audio download")
                }
                val expectedTotal = if (contentLength > 0L) contentLength + offsetBytes else -1L
                val buf = ByteArray(64 * 1024)
                var written = offsetBytes.coerceAtLeast(0L)
                var lastReport = written
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Navidrome download cancelled")
                    val read = bodyStream.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        output.write(buf, 0, read)
                        written += read
                        if (written - lastReport >= 128L * 1024L) {
                            lastReport = written
                            onProgress(written, expectedTotal)
                        }
                    }
                }
                output.flush()
                onProgress(written, expectedTotal)
                written - offsetBytes.coerceAtLeast(0L)
            }
            if (bytes > 0L) {
                runCatching {
                    quotaMonitor.recordTransferCompleted(
                        serviceId = RemoteServiceId.NAVIDROME,
                        downloadedBytes = bytes
                    )
                }
            }
            bytes to ep.tierState
        }
    }

    suspend fun scrobble(
        songId: String,
        submission: Boolean,
        timeEpochMs: Long? = null
    ) = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            add("id" to songId)
            add("submission" to submission.toString())
            if (submission && timeEpochMs != null && timeEpochMs > 0L) {
                add("time" to timeEpochMs.toString())
            }
        }
        callAuthenticated(ep, "scrobble", extra, preferPost = _capabilities.value.formPost)
    }

    suspend fun reportPlaybackOpenSubsonic(
        songId: String,
        positionMs: Long,
        state: String = "played"
    ) {
        if (!_capabilities.value.playbackReport) return
        executeWithTierFailover(requiresAuth = true) { ep ->
            callAuthenticated(
                ep = ep,
                endpoint = "playbackReport",
                extraParams = listOf(
                    "id" to songId,
                    "mediaType" to "song",
                    "position" to positionMs.coerceAtLeast(0L).toString(),
                    "state" to state
                ),
                preferPost = _capabilities.value.formPost
            )
        }
    }

    suspend fun star(
        songIds: List<String> = emptyList(),
        albumIds: List<String> = emptyList(),
        artistIds: List<String> = emptyList()
    ) = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            songIds.forEach { add("id" to it) }
            albumIds.forEach { add("albumId" to it) }
            artistIds.forEach { add("artistId" to it) }
        }
        if (extra.isEmpty()) return@executeWithTierFailover
        callAuthenticated(ep, "star", extra, preferPost = _capabilities.value.formPost)
    }

    suspend fun unstar(
        songIds: List<String> = emptyList(),
        albumIds: List<String> = emptyList(),
        artistIds: List<String> = emptyList()
    ) = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            songIds.forEach { add("id" to it) }
            albumIds.forEach { add("albumId" to it) }
            artistIds.forEach { add("artistId" to it) }
        }
        if (extra.isEmpty()) return@executeWithTierFailover
        callAuthenticated(ep, "unstar", extra, preferPost = _capabilities.value.formPost)
    }

    suspend fun setRating(id: String, rating: Int) = executeWithTierFailover(requiresAuth = true) { ep ->
        callAuthenticated(
            ep = ep,
            endpoint = "setRating",
            extraParams = listOf(
                "id" to id,
                "rating" to rating.coerceIn(0, 5).toString()
            ),
            preferPost = _capabilities.value.formPost
        )
    }

    suspend fun getPlaylists(): List<NavidromePlaylist> = executeWithTierFailover(requiresAuth = true) { ep ->
        val sub = callAuthenticated(ep, "getPlaylists", emptyList(), preferPost = false)
        val container = sub.obj("playlists") ?: return@executeWithTierFailover emptyList()
        extractObjectsList(container, "playlist").mapNotNull(::parsePlaylist)
    }

    suspend fun getPlaylist(playlistId: String): Pair<NavidromePlaylist, List<NavidromeSong>> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(ep, "getPlaylist", listOf("id" to playlistId), preferPost = false)
            val obj = sub.obj("playlist") ?: throw SubsonicApiException(70, "Playlist not found")
            val pl = parsePlaylist(obj) ?: throw SubsonicApiException(70, "Playlist missing id")
            val songs = extractObjectsList(obj, "entry").mapNotNull(::parseSong)
            pl to songs
        }

    suspend fun createPlaylist(name: String, songIds: List<String> = emptyList()): NavidromePlaylist? =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val extra = buildList {
                add("name" to name)
                songIds.forEach { add("songId" to it) }
            }
            val sub = callAuthenticated(ep, "createPlaylist", extra, preferPost = true)
            sub.obj("playlist")?.let(::parsePlaylist)
        }

    suspend fun updatePlaylist(
        playlistId: String,
        name: String? = null,
        comment: String? = null,
        isPublic: Boolean? = null,
        songIdsToAdd: List<String> = emptyList(),
        songIndexesToRemove: List<Int> = emptyList()
    ) = executeWithTierFailover(requiresAuth = true) { ep ->
        val extra = buildList {
            add("playlistId" to playlistId)
            name?.let { add("name" to it) }
            comment?.let { add("comment" to it) }
            isPublic?.let { add("public" to it.toString()) }
            songIdsToAdd.forEach { add("songIdToAdd" to it) }
            songIndexesToRemove.sortedDescending().forEach { add("songIndexToRemove" to it.toString()) }
        }
        callAuthenticated(ep, "updatePlaylist", extra, preferPost = true)
    }

    suspend fun deletePlaylist(playlistId: String) = executeWithTierFailover(requiresAuth = true) { ep ->
        callAuthenticated(ep, "deletePlaylist", listOf("id" to playlistId), preferPost = true)
    }

    suspend fun getLyricsBySongId(
        songId: String,
        artistFallback: String? = null,
        titleFallback: String? = null
    ): LyricsDocument? = executeWithTierFailover(requiresAuth = true) { ep ->
        if (_capabilities.value.songLyrics || _capabilities.value.extensions.isEmpty()) {
            val structured = runCatching {
                val sub = callAuthenticated(ep, "getLyricsBySongId", listOf("id" to songId), preferPost = false)
                parseStructuredLyrics(sub)
            }.getOrNull()
            if (structured != null && !structured.isEmpty) {
                return@executeWithTierFailover structured
            }
        }
        if (!artistFallback.isNullOrBlank() || !titleFallback.isNullOrBlank()) {
            val extra = buildList {
                if (!artistFallback.isNullOrBlank()) add("artist" to artistFallback)
                if (!titleFallback.isNullOrBlank()) add("title" to titleFallback)
            }
            val sub = runCatching { callAuthenticated(ep, "getLyrics", extra, preferPost = false) }.getOrNull()
            val text = sub?.obj("lyrics")?.nonBlankString("value")
            if (!text.isNullOrBlank()) {
                val parsed = LrcParser.parse(text, source = LyricsSource.NAVIDROME)
                if (!parsed.isEmpty) return@executeWithTierFailover parsed
            }
        }
        null
    }

    suspend fun getPlayQueue(): NavidromePlayQueue? = executeWithTierFailover(requiresAuth = true) { ep ->
        val useIndex = _capabilities.value.indexBasedQueue
        val endpoint = if (useIndex) "getPlayQueueByIndex" else "getPlayQueue"
        val sub = try {
            callAuthenticated(ep, endpoint, emptyList(), preferPost = false)
        } catch (err: SubsonicApiException) {
            if (useIndex && err.errorCode != 40 && err.errorCode != 44) {
                callAuthenticated(ep, "getPlayQueue", emptyList(), preferPost = false)
            } else throw err
        }
        val pq = sub.obj("playQueueByIndex") ?: sub.obj("playQueue") ?: return@executeWithTierFailover null
        val entries = extractObjectsList(pq, "entry").mapNotNull(::parseSong)
        NavidromePlayQueue(
            currentSongId = pq.nonBlankString("current"),
            currentIndex = pq.int("currentIndex"),
            positionMs = (pq.long("position") ?: 0L).coerceAtLeast(0L),
            changedBy = pq.string("changedBy").orEmpty(),
            songIds = entries.map { it.id },
            songs = entries
        )
    }

    suspend fun savePlayQueue(
        songIds: List<String>,
        currentSongId: String? = null,
        currentIndex: Int? = null,
        positionMs: Long = 0L
    ) = executeWithTierFailover(requiresAuth = true) { ep ->
        val useIndex = _capabilities.value.indexBasedQueue && currentIndex != null
        val endpoint = if (useIndex) "savePlayQueueByIndex" else "savePlayQueue"
        val extra = buildList {
            songIds.forEach { add("id" to it) }
            if (useIndex) {
                add("currentIndex" to currentIndex!!.coerceAtLeast(0).toString())
            } else if (!currentSongId.isNullOrBlank()) {
                add("current" to currentSongId)
            }
            add("position" to positionMs.coerceAtLeast(0L).toString())
        }
        callAuthenticated(ep, endpoint, extra, preferPost = _capabilities.value.formPost)
    }

    suspend fun getSimilarSongs2(id: String, count: Int = 50): List<NavidromeSong> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(
                ep = ep,
                endpoint = "getSimilarSongs2",
                extraParams = listOf("id" to id, "count" to count.coerceIn(1, 200).toString()),
                preferPost = false
            )
            val container = sub.obj("similarSongs2") ?: return@executeWithTierFailover emptyList()
            extractObjectsList(container, "song").mapNotNull(::parseSong)
        }

    suspend fun getTopSongs(artistName: String, count: Int = 50): List<NavidromeSong> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(
                ep = ep,
                endpoint = "getTopSongs",
                extraParams = listOf("artist" to artistName, "count" to count.coerceIn(1, 200).toString()),
                preferPost = false
            )
            val container = sub.obj("topSongs") ?: return@executeWithTierFailover emptyList()
            extractObjectsList(container, "song").mapNotNull(::parseSong)
        }

    suspend fun getInternetRadioStations(): List<NavidromeRadioStation> =
        executeWithTierFailover(requiresAuth = true) { ep ->
            val sub = callAuthenticated(ep, "getInternetRadioStations", emptyList(), preferPost = false)
            val container = sub.obj("internetRadioStations") ?: return@executeWithTierFailover emptyList()
            extractObjectsList(container, "internetRadioStation").mapNotNull { obj ->
                val id = obj.nonBlankString("id") ?: return@mapNotNull null
                val streamUrl = obj.nonBlankString("streamUrl") ?: return@mapNotNull null
                NavidromeRadioStation(
                    id = id,
                    name = obj.nonBlankString("name") ?: streamUrl,
                    streamUrl = streamUrl,
                    homePageUrl = obj.string("homePageUrl").orEmpty()
                )
            }
        }

    private suspend fun callAuthenticated(
        ep: ResolvedNavidromeEndpoint,
        endpoint: String,
        extraParams: List<Pair<String, String>>,
        preferPost: Boolean
    ): ImmichJsonObject {
        circuitBreaker.ensurePermitted()
        val requestGeneration = circuitBreaker.currentGeneration()
        val params = NavidromeAuthParams.buildAuthenticatedParams(ep.config, saltGenerator).apply {
            addAll(extraParams)
        }
        val headers = NavidromeCustomHeaders.parse(ep.config.customHeadersRaw)
        val usePost = preferPost && _capabilities.value.formPost
        val resp = if (usePost) {
            transport.execute(
                method = "POST",
                url = "${ep.baseUrl}/rest/$endpoint",
                headers = headers,
                formBody = NavidromeAuthParams.encodeFormQuery(params),
                pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
                connectTimeoutMs = connectTimeoutFor(ep.tierState),
                readTimeoutMs = readTimeoutFor(ep.tierState)
            )
        } else {
            transport.execute(
                method = "GET",
                url = buildUrl(ep.baseUrl, endpoint, params),
                headers = headers,
                pinnedHostFingerprint = ep.config.pinnedHostFingerprint,
                connectTimeoutMs = connectTimeoutFor(ep.tierState),
                readTimeoutMs = readTimeoutFor(ep.tierState)
            )
        }
        return parseSubsonicResponseCheckingHttpFirst(resp, requestGeneration)
    }

    /**
     * Checks HTTP status strictly BEFORE parsing Subsonic JSON, and trips the circuit breaker
     * immediately on Subsonic Error `40` or `44`.
     */
    internal fun parseSubsonicResponseCheckingHttpFirst(
        response: NavidromeHttpResponse,
        requestGeneration: Long = circuitBreaker.currentGeneration()
    ): ImmichJsonObject {
        if (response.statusCode !in 200..299) {
            throw buildHttpException(response.statusCode, response.bodyText, response.headers)
        }
        val root = ImmichJson.parseObjectOrNull(response.bodyText)
            ?: throw IOException("Server returned an unreadable response.")
        val sub = root.obj("subsonic-response")
            ?: throw IOException("Response is not a valid OpenSubsonic payload.")
        val status = sub.string("status")?.lowercase(Locale.US).orEmpty()
        if (status == "failed") {
            val errObj = sub.obj("error")
            val code = errObj?.int("code") ?: 0
            val rawMsg = errObj?.string("message").orEmpty()
            val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(rawMsg)?.ifBlank { "Subsonic error $code" }
                ?: "Subsonic error $code"
            circuitBreaker.onSubsonicError(code, safeMsg, requestGeneration)
            throw SubsonicApiException(errorCode = code, message = safeMsg)
        }
        return sub
    }

    private suspend fun <T> executeWithTierFailover(
        requiresAuth: Boolean,
        configOverride: RemoteServiceConfig? = null,
        block: suspend (ResolvedNavidromeEndpoint) -> T
    ): T {
        if (requiresAuth) {
            circuitBreaker.ensurePermitted()
        }
        val primary = resolveEndpoint(requiresAuth = requiresAuth, configOverride = configOverride)
        return try {
            block(primary)
        } catch (err: NavidromeAuthPausedException) {
            throw err
        } catch (err: SubsonicApiException) {
            // Never auto-retry or fail over on Subsonic auth/protocol errors.
            throw err
        } catch (http: NavidromeHttpException) {
            // Never auto-retry HTTP 401/403 or non-retryable client errors.
            throw http
        } catch (io: IOException) {
            if (primary.tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL &&
                primary.config.hasTier2Endpoint
            ) {
                val fallback = resolveFallbackTier2(primary.config) ?: throw io
                block(fallback)
            } else {
                throw io
            }
        }
    }

    private suspend fun resolveEndpoint(
        requiresAuth: Boolean,
        configOverride: RemoteServiceConfig?
    ): ResolvedNavidromeEndpoint {
        val cfg = configOverride ?: configRepository.getConfig(RemoteServiceId.NAVIDROME)
        if (requiresAuth) {
            if (!cfg.isEnabled || !cfg.hasSavedCredentials) {
                throw NavidromeNotConfiguredException("Navidrome is disabled or missing credentials.")
            }
        } else if (!cfg.hasAnyEndpoint) {
            throw NavidromeNotConfiguredException("Navidrome endpoint URL is missing.")
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.NAVIDROME)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.NAVIDROME, configOverride = cfg)
        }
        val baseUrl = snap.activeBaseUrl?.takeIf { snap.state.isReachable && it.isNotBlank() }
            ?.let(::normalizeBaseUrl)
            ?: throw NavidromeUnreachableException(snap.statusMessage ?: "Navidrome server unreachable")
        return ResolvedNavidromeEndpoint(cfg, baseUrl, snap.state)
    }

    private suspend fun resolveFallbackTier2(config: RemoteServiceConfig): ResolvedNavidromeEndpoint? {
        val snap = endpointResolver.resolve(RemoteServiceId.NAVIDROME, configOverride = config)
        val base = snap.activeBaseUrl?.takeIf { snap.state.isReachable && it.isNotBlank() }
            ?.let(::normalizeBaseUrl) ?: return null
        return ResolvedNavidromeEndpoint(config, base, snap.state)
    }

    private fun parseArtist(obj: ImmichJsonObject): NavidromeArtist? {
        val id = obj.nonBlankString("id") ?: return null
        val name = obj.nonBlankString("name") ?: return null
        return NavidromeArtist(
            id = id,
            name = name,
            albumCount = obj.int("albumCount") ?: 0,
            coverArtId = obj.nonBlankString("coverArt"),
            starredAtMs = ImmichJson.parseIsoTimestampMs(obj.string("starred")),
            userRating = (obj.int("userRating") ?: 0).coerceIn(0, 5)
        )
    }

    private fun parseAlbum(obj: ImmichJsonObject): NavidromeAlbum? {
        val id = obj.nonBlankString("id") ?: return null
        val name = obj.nonBlankString("name") ?: obj.nonBlankString("title") ?: return null
        return NavidromeAlbum(
            id = id,
            name = name,
            artist = obj.nonBlankString("artist") ?: "",
            artistId = obj.nonBlankString("artistId"),
            coverArtId = obj.nonBlankString("coverArt"),
            songCount = obj.int("songCount") ?: 0,
            durationSec = obj.int("duration") ?: 0,
            year = obj.int("year") ?: 0,
            genre = obj.nonBlankString("genre").orEmpty(),
            playCount = obj.int("playCount") ?: 0,
            starredAtMs = ImmichJson.parseIsoTimestampMs(obj.string("starred")),
            userRating = (obj.int("userRating") ?: 0).coerceIn(0, 5),
            createdIso = obj.string("created").orEmpty()
        )
    }

    private fun parseSong(obj: ImmichJsonObject): NavidromeSong? {
        val id = obj.nonBlankString("id") ?: return null
        val rg = obj.obj("replayGain")
        return NavidromeSong(
            id = id,
            title = obj.nonBlankString("title") ?: id,
            artist = obj.nonBlankString("artist").orEmpty(),
            albumArtist = obj.nonBlankString("albumArtist") ?: obj.nonBlankString("displayAlbumArtist").orEmpty(),
            album = obj.nonBlankString("album").orEmpty(),
            artistId = obj.nonBlankString("artistId"),
            albumId = obj.nonBlankString("albumId"),
            coverArtId = obj.nonBlankString("coverArt"),
            trackNumber = obj.int("track") ?: 0,
            discNumber = obj.int("discNumber") ?: 0,
            year = obj.int("year") ?: 0,
            genre = obj.nonBlankString("genre").orEmpty(),
            durationSec = obj.int("duration") ?: 0,
            bitRateKbps = obj.int("bitRate") ?: 0,
            samplingRateHz = obj.int("samplingRate") ?: 0,
            suffix = obj.nonBlankString("suffix").orEmpty(),
            contentType = obj.nonBlankString("contentType").orEmpty(),
            sizeBytes = (obj.long("size") ?: 0L).coerceAtLeast(0L),
            path = obj.string("path").orEmpty(),
            playCount = (obj.int("playCount") ?: 0).coerceAtLeast(0),
            starredAtMs = ImmichJson.parseIsoTimestampMs(obj.string("starred")),
            userRating = (obj.int("userRating") ?: 0).coerceIn(0, 5),
            createdAtMs = ImmichJson.parseIsoTimestampMs(obj.string("created")),
            replayGainTrackDb = rg?.double("trackGain")?.toFloat(),
            replayGainAlbumDb = rg?.double("albumGain")?.toFloat(),
            replayGainTrackPeak = rg?.double("trackPeak")?.toFloat(),
            replayGainAlbumPeak = rg?.double("albumPeak")?.toFloat()
        )
    }

    private fun parsePlaylist(obj: ImmichJsonObject): NavidromePlaylist? {
        val id = obj.nonBlankString("id") ?: return null
        val readOnlyFlag = obj.boolean("readonly") == true ||
            obj.string("comment")?.contains("smart playlist", ignoreCase = true) == true
        return NavidromePlaylist(
            id = id,
            name = obj.nonBlankString("name") ?: id,
            comment = obj.string("comment").orEmpty(),
            owner = obj.string("owner").orEmpty(),
            isPublic = obj.boolean("public") ?: false,
            songCount = obj.int("songCount") ?: 0,
            durationSec = (obj.long("duration") ?: 0L).coerceAtLeast(0L),
            coverArtId = obj.nonBlankString("coverArt"),
            isReadOnlySmartPlaylist = readOnlyFlag
        )
    }

    private fun parseStructuredLyrics(sub: ImmichJsonObject): LyricsDocument? {
        val list = sub.obj("lyricsList") ?: return null
        val blocks = extractObjectsList(list, "structuredLyrics")
        if (blocks.isEmpty()) return null
        val chosen = blocks.firstOrNull { it.boolean("synced") == true } ?: blocks.first()
        val isSynced = chosen.boolean("synced") == true
        val offsetMs = (chosen.int("offset") ?: 0).coerceIn(-15_000, 15_000)
        val rawLines = extractObjectsList(chosen, "line")
        if (rawLines.isEmpty()) return null
        val lines = rawLines.mapNotNull { lineObj ->
            val value = lineObj.string("value").orEmpty()
            val startMs = (lineObj.long("start") ?: 0L).coerceAtLeast(0L)
            if (isSynced || value.isNotBlank()) LyricLine(startMs, value) else null
        }
        if (lines.isEmpty()) return null
        val rawText = if (isSynced) {
            lines.joinToString("\n") { line ->
                val totalSec = line.timestampMs / 1000L
                val min = totalSec / 60L
                val sec = totalSec % 60L
                val cs = (line.timestampMs % 1000L) / 10L
                String.format(Locale.US, "[%02d:%02d.%02d]%s", min, sec, cs, line.text)
            }
        } else {
            lines.joinToString("\n") { it.text }
        }
        return LyricsDocument(
            lines = lines,
            isSynced = isSynced,
            embeddedOffsetMs = offsetMs,
            source = LyricsSource.NAVIDROME,
            rawText = rawText
        )
    }

    private fun extractObjectsList(parent: ImmichJsonObject, key: String): List<ImmichJsonObject> {
        return when (val el = parent[key]) {
            is ImmichJsonArray -> el.objects()
            is ImmichJsonObject -> listOf(el)
            else -> emptyList()
        }
    }

    private fun buildUrl(
        baseUrl: String,
        endpoint: String,
        params: List<Pair<String, String>>
    ): String {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val query = NavidromeAuthParams.encodeFormQuery(params)
        return "$cleanBase/rest/$endpoint?$query"
    }

    private fun connectTimeoutFor(tierState: TwoTierConnectionState): Int =
        if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 1_500 else 5_000

    private fun readTimeoutFor(tierState: TwoTierConnectionState): Int =
        if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 8_000 else 20_000

    private fun isSubsonicStructuredErrorContentType(contentType: String?): Boolean {
        val lower = contentType?.lowercase(Locale.US).orEmpty()
        return lower.contains("application/json") || lower.contains("text/xml") || lower.contains("application/xml")
    }

    companion object {
        fun normalizeBaseUrl(rawUrl: String): String =
            rawUrl.trim().trimEnd('/').removeSuffix("/rest")

        fun buildHttpException(
            statusCode: Int,
            bodyText: String,
            headers: Map<String, String>
        ): NavidromeHttpException {
            val safeBody = SensitiveErrorSanitizer.sanitizeMessage(bodyText)?.take(180).orEmpty()
            val retryAfter = headers["retry-after"]?.trim()?.toLongOrNull()
            val msg = if (safeBody.isNotBlank()) "HTTP $statusCode: $safeBody" else "HTTP $statusCode"
            return NavidromeHttpException(
                statusCode = statusCode,
                message = msg,
                isRetryable = statusCode >= 500 || statusCode == 429,
                retryAfterSeconds = retryAfter
            )
        }
    }
}

data class NavidromeResolvedStreamSpec(
    val url: String,
    val headers: Map<String, String>,
    val pinnedHostFingerprint: String,
    val tierState: TwoTierConnectionState,
    val quality: NavidromeStreamQuality,
    val timeOffsetSec: Long,
    val supportsTranscodeOffset: Boolean
)
