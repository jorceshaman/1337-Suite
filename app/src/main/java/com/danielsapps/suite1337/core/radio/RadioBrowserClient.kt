package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class RadioHttpResponse(
    val statusCode: Int,
    val body: String,
    val contentType: String? = null,
    val locationHeader: String? = null,
    val effectiveUrl: String = ""
)

fun interface RadioHttpExecutor {
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        maxBytes: Int
    ): RadioHttpResponse
}

data class UnwrappedRadioStream(
    val playableUrl: String,
    val isHls: Boolean,
    val redirectChainDepth: Int
)

/**
 * Zero-SDK HTTP client for the public-domain 50,000+ station `RadioBrowser` API.
 * - Resolves mirrors via `all.api.radio-browser.info` DNS lookup merged with hardcoded mirrors
 *   (`de1`, `nl1`, `at1.api.radio-browser.info`).
 * - Automatic mirror failover on connection error, timeout, HTTP `429`, or HTTP `5xx`.
 * - Sends `User-Agent: 1337Suite/<versionName> (Android)` on every request.
 * - Posts tune-in clicks to `/json/url/{stationuuid}`.
 * - Unwraps 1–2 levels of nested `.pls`/`.m3u`/`.asx` redirects and preserves HLS `.m3u8` URLs.
 */
class RadioBrowserClient(
    appVersionName: String = "1.0",
    private val httpExecutor: RadioHttpExecutor = defaultHttpExecutor,
    private val dnsMirrorResolver: () -> List<String> = defaultDnsMirrorResolver,
    private val fallbackMirrors: List<String> = DEFAULT_FALLBACK_MIRRORS,
    facetCacheFile: File? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val defaultCountryCodeProvider: () -> String = { Locale.getDefault().country }
) {
    val userAgent: String = "1337Suite/${appVersionName.trim().ifBlank { "1.0" }} (Android)"

    private val orderedMirrors = CopyOnWriteArrayList<String>()
    private val diskCache: RadioFacetDiskCache? = facetCacheFile?.let(::RadioFacetDiskCache)

    @Volatile
    private var dnsResolvedOnce = false

    @Volatile
    private var cachedCountries: RadioFacetBucket? = null

    @Volatile
    private var cachedLanguages: RadioFacetBucket? = null

    @Volatile
    private var cachedTags: RadioFacetBucket? = null

    @Volatile
    private var cachedCodecs: RadioFacetBucket? = null

    private val cachedStatesByCountry = ConcurrentHashMap<String, RadioFacetBucket>()

    suspend fun searchStations(
        filter: RadioSearchFilter,
        offset: Int = 0,
        limit: Int = RadioSearchFilter.DEFAULT_PAGE_SIZE
    ): List<RadioBrowserStationDto> = withContext(Dispatchers.IO) {
        val queryString = encodeParams(filter.toQueryParams(offset = offset, limit = limit))
        val body = requestWithFailover("GET", "/json/stations/search?$queryString")
        parseStationList(body)
    }

    suspend fun fetchTopStations(
        kind: RadioTopListKind,
        limit: Int = RadioSearchFilter.DEFAULT_PAGE_SIZE
    ): List<RadioBrowserStationDto> = withContext(Dispatchers.IO) {
        val body = requestWithFailover(
            "GET",
            "${kind.apiPath}/${limit.coerceIn(1, RadioSearchFilter.MAX_PAGE_SIZE)}?hidebroken=true"
        )
        parseStationList(body)
    }

    suspend fun fetchCountries(forceRefresh: Boolean = false): List<RadioFacetOption> =
        withContext(Dispatchers.IO) {
            val now = clockMs()
            val localeCode = defaultCountryCodeProvider()
            if (!forceRefresh) {
                cachedCountries?.takeIf { RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now) }?.let {
                    return@withContext RadioFacetCatalogSupport.pinMyCountry(it.items, localeCode)
                }
                diskCache?.read()?.countries?.takeIf {
                    it.items.isNotEmpty() && RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now)
                }?.let { bucket ->
                    cachedCountries = bucket
                    return@withContext RadioFacetCatalogSupport.pinMyCountry(bucket.items, localeCode)
                }
            }
            val body = requestWithFailover("GET", "/json/countries?order=stationcount&reverse=true&hidebroken=true")
            val parsed = parseFacetList(body, isCountry = true, maxItems = 300)
            val bucket = RadioFacetBucket(updatedAtMs = now, items = parsed)
            cachedCountries = bucket
            diskCache?.update { it.copy(countries = bucket) }
            RadioFacetCatalogSupport.pinMyCountry(parsed, localeCode)
        }

    suspend fun fetchStatesForCountry(
        countryName: String,
        forceRefresh: Boolean = false
    ): List<RadioFacetOption> = withContext(Dispatchers.IO) {
        val cleanCountry = countryName.trim()
        if (cleanCountry.isEmpty()) return@withContext emptyList()
        val key = cleanCountry.lowercase(Locale.US)
        val now = clockMs()
        if (!forceRefresh) {
            cachedStatesByCountry[key]?.takeIf { RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now) }?.let {
                return@withContext it.items
            }
            diskCache?.read()?.statesByCountry?.get(key)?.takeIf {
                RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now)
            }?.let { bucket ->
                cachedStatesByCountry[key] = bucket
                return@withContext bucket.items
            }
        }
        val encodedCountry = encodePathSegment(cleanCountry)
        val body = requestWithFailover(
            "GET",
            "/json/states/$encodedCountry/?order=stationcount&reverse=true&hidebroken=true"
        )
        val parsed = parseFacetList(body, isCountry = false, maxItems = 300)
        val bucket = RadioFacetBucket(updatedAtMs = now, items = parsed)
        cachedStatesByCountry[key] = bucket
        diskCache?.update { snap ->
            snap.copy(statesByCountry = snap.statesByCountry + (key to bucket))
        }
        parsed
    }

    suspend fun fetchLanguages(forceRefresh: Boolean = false): List<RadioFacetOption> =
        withContext(Dispatchers.IO) {
            val now = clockMs()
            if (!forceRefresh) {
                cachedLanguages?.takeIf { RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now) }?.let {
                    return@withContext it.items
                }
                diskCache?.read()?.languages?.takeIf {
                    it.items.isNotEmpty() && RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now)
                }?.let { bucket ->
                    cachedLanguages = bucket
                    return@withContext bucket.items
                }
            }
            val body = requestWithFailover("GET", "/json/languages?order=stationcount&reverse=true&hidebroken=true")
            val parsed = parseFacetList(body, isCountry = false, maxItems = 250)
            val bucket = RadioFacetBucket(updatedAtMs = now, items = parsed)
            cachedLanguages = bucket
            diskCache?.update { it.copy(languages = bucket) }
            parsed
        }

    suspend fun fetchCodecs(forceRefresh: Boolean = false): List<RadioFacetOption> =
        withContext(Dispatchers.IO) {
            val now = clockMs()
            if (!forceRefresh) {
                cachedCodecs?.takeIf { RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now) }?.let {
                    return@withContext it.items
                }
                diskCache?.read()?.codecs?.takeIf {
                    it.items.isNotEmpty() && RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now)
                }?.let { bucket ->
                    cachedCodecs = bucket
                    return@withContext bucket.items
                }
            }
            val body = requestWithFailover("GET", "/json/codecs?order=stationcount&reverse=true&hidebroken=true")
            val parsed = parseFacetList(body, isCountry = false, maxItems = 100)
            val bucket = RadioFacetBucket(updatedAtMs = now, items = parsed)
            cachedCodecs = bucket
            diskCache?.update { it.copy(codecs = bucket) }
            parsed
        }

    suspend fun fetchTopTags(limit: Int = 250, forceRefresh: Boolean = false): List<RadioFacetOption> =
        withContext(Dispatchers.IO) {
            val now = clockMs()
            val safeLimit = limit.coerceIn(10, 500)
            if (!forceRefresh) {
                cachedTags?.takeIf {
                    RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now) && it.items.size >= minOf(safeLimit, 60)
                }?.let { return@withContext it.items.take(safeLimit) }
                diskCache?.read()?.tags?.takeIf {
                    it.items.isNotEmpty() && RadioFacetCatalogSupport.isFresh(it.updatedAtMs, now)
                }?.let { bucket ->
                    cachedTags = bucket
                    return@withContext bucket.items.take(safeLimit)
                }
            }
            val body = requestWithFailover(
                "GET",
                "/json/tags?order=stationcount&reverse=true&hidebroken=true&limit=$safeLimit"
            )
            val parsed = parseFacetList(body, isCountry = false, maxItems = safeLimit)
            val bucket = RadioFacetBucket(updatedAtMs = now, items = parsed)
            cachedTags = bucket
            diskCache?.update { it.copy(tags = bucket) }
            parsed
        }

    suspend fun searchTagsByPrefix(prefix: String, limit: Int = 40): List<RadioFacetOption> =
        withContext(Dispatchers.IO) {
            val clean = prefix.trim().lowercase(Locale.US)
            if (clean.isEmpty()) return@withContext emptyList()
            val encodedPrefix = encodePathSegment(clean)
            val body = requestWithFailover(
                "GET",
                "/json/tags/$encodedPrefix?order=stationcount&reverse=true&hidebroken=true&limit=${limit.coerceIn(5, 100)}"
            )
            parseFacetList(body, isCountry = false, maxItems = limit.coerceIn(5, 100))
        }

    /** Submits a community upvote (`GET /json/vote/{stationuuid}`) for a station. */
    suspend fun voteForStation(stationUuid: String): RadioVoteResponse = withContext(Dispatchers.IO) {
        val cleanUuid = stationUuid.trim()
        if (cleanUuid.isEmpty()) return@withContext RadioVoteResponse(ok = false, message = "Missing station UUID")
        val encoded = encodePathSegment(cleanUuid)
        val body = requestWithFailover("GET", "/json/vote/$encoded")
        val obj = ImmichJson.parseObjectOrNull(body)
        if (obj == null) {
            RadioVoteResponse(ok = false, message = "Invalid response")
        } else {
            RadioVoteResponse(
                ok = obj.boolean("ok") == true,
                message = obj.string("message").orEmpty()
            )
        }
    }

    /** Reports tune-in click per RadioBrowser community guidelines (`POST /json/url/{stationuuid}`). */
    suspend fun reportStationClick(stationUuid: String): String? = withContext(Dispatchers.IO) {
        val cleanUuid = stationUuid.trim()
        if (cleanUuid.isEmpty()) return@withContext null
        val encoded = encodePathSegment(cleanUuid)
        val body = runCatching {
            requestWithFailover("POST", "/json/url/$encoded")
        }.getOrNull() ?: return@withContext null
        ImmichJson.parseObjectOrNull(body)?.nonBlankString("url")
    }

    /**
     * Unwraps up to [maxDepth] levels (default `2`) of HTTP redirects and nested `.pls` / `.m3u` /
     * non-HLS `.m3u8` / `.asx` / `.xspf` playlist references while supporting cleartext `http://`
     * Icecast/SHOUTcast endpoints and keeping adaptive HLS manifests intact.
     */
    suspend fun unwrapPlayableStreamUrl(
        rawUrl: String,
        maxDepth: Int = 2
    ): UnwrappedRadioStream = withContext(Dispatchers.IO) {
        val initial = rawUrl.trim()
        if (!RadioPlaylistCodec.isHttpOrHttpsUrl(initial)) {
            return@withContext UnwrappedRadioStream(initial, isHls = false, redirectChainDepth = 0)
        }
        var currentUrl = initial
        var depth = 0
        val visited = HashSet<String>()
        val safeMaxDepth = maxDepth.coerceIn(1, 3)

        while (depth < safeMaxDepth && visited.add(currentUrl)) {
            val looksPlaylist = RadioPlaylistCodec.looksLikePlaylistUrl(currentUrl)
            // Probe playlist URLs directly; avoid consuming raw binary audio streams for non-playlist URLs.
            if (!looksPlaylist && depth > 0) {
                break
            }
            val resp = try {
                httpExecutor.execute(
                    method = "GET",
                    url = currentUrl,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Accept" to "*/*",
                        "Connection" to "close"
                    ),
                    maxBytes = MAX_PLAYLIST_PROBE_BYTES
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                break
            }

            if (resp.statusCode in 300..399 && !resp.locationHeader.isNullOrBlank()) {
                val next = RadioPlaylistCodec.resolveRelativeUrl(currentUrl, resp.locationHeader)
                if (next != null && RadioPlaylistCodec.isHttpOrHttpsUrl(next)) {
                    currentUrl = next
                    depth++
                    continue
                }
                break
            }

            val ct = resp.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            val isAudioStream = ct.startsWith("audio/") && !ct.contains("mpegurl") && !ct.contains("scpls") && !ct.contains("wax")
            if (isAudioStream) {
                val finalUrl = resp.effectiveUrl.takeIf { RadioPlaylistCodec.isHttpOrHttpsUrl(it) } ?: currentUrl
                return@withContext UnwrappedRadioStream(finalUrl, isHls = false, redirectChainDepth = depth)
            }

            if (resp.statusCode in 200..299 && resp.body.isNotEmpty()) {
                if (RadioPlaylistCodec.isHlsManifestContent(resp.body)) {
                    val hlsUrl = resp.effectiveUrl.takeIf { RadioPlaylistCodec.isHttpOrHttpsUrl(it) } ?: currentUrl
                    return@withContext UnwrappedRadioStream(hlsUrl, isHls = true, redirectChainDepth = depth)
                }
                val candidates = RadioPlaylistCodec.extractRedirectCandidates(currentUrl, resp.body, resp.contentType)
                if (candidates.isNotEmpty()) {
                    currentUrl = candidates.first()
                    depth++
                    continue
                }
            }
            break
        }
        UnwrappedRadioStream(
            playableUrl = currentUrl,
            isHls = RadioPlaylistCodec.looksLikeHlsUrl(currentUrl),
            redirectChainDepth = depth
        )
    }

    fun snapshotMirrors(): List<String> {
        ensureMirrorsInitialized()
        return orderedMirrors.toList()
    }

    private fun ensureMirrorsInitialized() {
        if (dnsResolvedOnce && orderedMirrors.isNotEmpty()) return
        synchronized(this) {
            if (!dnsResolvedOnce) {
                dnsResolvedOnce = true
                val resolved = runCatching { dnsMirrorResolver() }.getOrDefault(emptyList())
                val merged = LinkedHashSet<String>()
                resolved.forEach { normalizeBaseUrl(it)?.let(merged::add) }
                fallbackMirrors.forEach { normalizeBaseUrl(it)?.let(merged::add) }
                orderedMirrors.clear()
                orderedMirrors.addAll(merged)
            } else if (orderedMirrors.isEmpty()) {
                fallbackMirrors.forEach { normalizeBaseUrl(it)?.let(orderedMirrors::add) }
            }
        }
    }

    private fun requestWithFailover(method: String, pathAndQuery: String): String {
        ensureMirrorsInitialized()
        val mirrors = orderedMirrors.toList().ifEmpty { fallbackMirrors }
        var lastError: Throwable? = null
        for (base in mirrors) {
            val url = "${base.trimEnd('/')}$pathAndQuery"
            try {
                val resp = httpExecutor.execute(
                    method = method,
                    url = url,
                    headers = mapOf(
                        "User-Agent" to userAgent,
                        "Accept" to "application/json",
                        "Connection" to "close"
                    ),
                    maxBytes = MAX_API_RESPONSE_BYTES
                )
                if (resp.statusCode in 200..299) {
                    promoteMirror(base)
                    return resp.body
                }
                if (resp.statusCode == 429 || resp.statusCode >= 500) {
                    lastError = IOException("RadioBrowser mirror HTTP ${resp.statusCode}")
                    continue
                }
                throw IOException("RadioBrowser returned HTTP ${resp.statusCode}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                lastError = err
            }
        }
        throw (lastError ?: IOException("All RadioBrowser mirrors failed."))
    }

    private fun promoteMirror(base: String) {
        synchronized(this) {
            if (orderedMirrors.firstOrNull() != base) {
                orderedMirrors.remove(base)
                orderedMirrors.add(0, base)
            }
        }
    }

    private fun normalizeBaseUrl(raw: String): String? {
        val clean = raw.trim().trimEnd('/')
        if (clean.isEmpty()) return null
        return if (clean.startsWith("https://", true) || clean.startsWith("http://", true)) clean
        else "https://$clean"
    }

    private fun parseStationList(rawJson: String): List<RadioBrowserStationDto> {
        val arr = ImmichJson.parse(rawJson) as? ImmichJsonArray ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val streamUrl = obj.nonBlankString("url") ?: obj.nonBlankString("url_resolved") ?: return@mapNotNull null
            RadioBrowserStationDto(
                stationUuid = obj.string("stationuuid").orEmpty(),
                name = obj.string("name").orEmpty().trim().ifBlank { streamUrl },
                url = streamUrl,
                urlResolved = obj.string("url_resolved").orEmpty().trim(),
                homepage = obj.string("homepage").orEmpty().trim(),
                favicon = obj.string("favicon").orEmpty().trim(),
                tags = obj.string("tags").orEmpty().trim(),
                country = obj.string("country").orEmpty().trim(),
                countryCode = obj.string("countrycode").orEmpty().trim(),
                state = obj.string("state").orEmpty().trim(),
                language = obj.string("language").orEmpty().trim(),
                codec = obj.string("codec").orEmpty().trim(),
                bitrate = (obj.int("bitrate") ?: 0).coerceAtLeast(0),
                hls = (obj.int("hls") ?: 0) == 1 || (obj.boolean("hls") == true),
                votes = (obj.int("votes") ?: 0).coerceAtLeast(0),
                clickCount = (obj.int("clickcount") ?: 0).coerceAtLeast(0),
                clickTrend = obj.int("clicktrend") ?: 0,
                changeTimestamp = obj.string("changetimestamp").orEmpty().trim(),
                lastCheckOk = (obj.int("lastcheckok") ?: 1) != 0
            )
        }
    }

    private fun parseFacetList(rawJson: String, isCountry: Boolean, maxItems: Int = 250): List<RadioFacetOption> {
        val arr = ImmichJson.parse(rawJson) as? ImmichJsonArray ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val name = obj.nonBlankString("name") ?: return@mapNotNull null
            val code = if (isCountry) obj.string("iso_3166_1").orEmpty() else ""
            val count = (obj.int("stationcount") ?: 0).coerceAtLeast(0)
            if (count <= 0) null else RadioFacetOption(name = name, code = code, stationCount = count)
        }.take(maxItems.coerceAtLeast(1))
    }

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun encodeParams(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8.name())}=${URLEncoder.encode(v, StandardCharsets.UTF_8.name())}"
        }

    companion object {
        const val DNS_POOL_HOST = "all.api.radio-browser.info"
        const val MAX_API_RESPONSE_BYTES = 4 * 1024 * 1024
        const val MAX_PLAYLIST_PROBE_BYTES = 64 * 1024

        val DEFAULT_FALLBACK_MIRRORS: List<String> = listOf(
            "https://de1.api.radio-browser.info",
            "https://nl1.api.radio-browser.info",
            "https://at1.api.radio-browser.info"
        )

        val defaultDnsMirrorResolver: () -> List<String> = {
            runCatching {
                InetAddress.getAllByName(DNS_POOL_HOST)
                    .mapNotNull { addr -> addr.canonicalHostName?.takeIf { it.contains("radio-browser.info", true) } }
                    .distinct()
                    .map { "https://$it" }
            }.getOrDefault(emptyList())
        }

        val defaultHttpExecutor: RadioHttpExecutor = RadioHttpExecutor { method, url, headers, maxBytes ->
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = 6_000
                readTimeout = 8_000
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            try {
                val code = conn.responseCode
                val contentType = conn.contentType
                val location = conn.getHeaderField("Location")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bodyBytes = if (stream != null) {
                    val isAudioBinary = contentType?.startsWith("audio/", true) == true &&
                        !contentType.contains("mpegurl", true) &&
                        !contentType.contains("scpls", true)
                    if (isAudioBinary) ByteArray(0)
                    else stream.use { inp ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8 * 1024)
                        var total = 0
                        while (total < maxBytes) {
                            val read = inp.read(buf, 0, minOf(buf.size, maxBytes - total))
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            total += read
                        }
                        out.toByteArray()
                    }
                } else ByteArray(0)
                RadioHttpResponse(
                    statusCode = code,
                    body = String(bodyBytes, StandardCharsets.UTF_8),
                    contentType = contentType,
                    locationHeader = location,
                    effectiveUrl = conn.url?.toString() ?: url
                )
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }
}
