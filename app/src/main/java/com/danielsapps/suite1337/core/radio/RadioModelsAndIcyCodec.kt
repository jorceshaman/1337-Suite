package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.conversion.engines.PlaylistEntryItem
import com.danielsapps.suite1337.core.conversion.engines.TimedTextAndPlaylistConverter
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import org.xmlpull.v1.XmlPullParser
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

enum class RadioTopListKind(val apiPath: String) {
    TOP_VOTE("/json/stations/topvote"),
    TOP_CLICK("/json/stations/topclick"),
    LAST_CHANGE("/json/stations/lastchange")
}

enum class RadioNetworkTransport {
    WIFI_OR_ETHERNET,
    CELLULAR,
    OTHER_OR_NONE
}

data class RadioBrowserStationDto(
    val stationUuid: String,
    val name: String,
    val url: String,
    val urlResolved: String,
    val homepage: String = "",
    val favicon: String = "",
    val tags: String = "",
    val country: String = "",
    val countryCode: String = "",
    val state: String = "",
    val language: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val hls: Boolean = false,
    val votes: Int = 0,
    val clickCount: Int = 0,
    val lastCheckOk: Boolean = true
) {
    val preferredStreamUrl: String
        get() = urlResolved.trim().ifBlank { url.trim() }

    fun toEntity(
        folderName: String = "",
        isFavorite: Boolean = false,
        eqPresetId: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): RadioStationEntity {
        val primaryUrl = url.trim().ifBlank { urlResolved.trim() }
        val resolved = urlResolved.trim().ifBlank { primaryUrl }
        val stableId = if (stationUuid.isNotBlank()) "rb:$stationUuid" else RadioIdSupport.customStationId(primaryUrl)
        return RadioStationEntity(
            stationId = stableId,
            stationUuid = stationUuid,
            name = name.trim().ifBlank { primaryUrl },
            streamUrl = primaryUrl,
            resolvedStreamUrl = resolved,
            homepageUrl = homepage.trim(),
            faviconUrl = favicon.trim(),
            country = country.trim(),
            countryCode = countryCode.trim(),
            stateRegion = state.trim(),
            language = language.trim(),
            tagsCsv = tags.trim(),
            codec = codec.trim().uppercase(Locale.US),
            bitrateKbps = bitrate.coerceAtLeast(0),
            isHls = hls || RadioPlaylistCodec.looksLikeHlsUrl(resolved),
            votes = votes.coerceAtLeast(0),
            clickCount = clickCount.coerceAtLeast(0),
            sourceType = RadioStationEntity.SOURCE_RADIO_BROWSER,
            folderName = folderName.trim(),
            isFavorite = isFavorite,
            eqPresetId = eqPresetId,
            addedAtMs = nowMs
        )
    }
}

data class RadioSearchFilter(
    val query: String = "",
    val countryCode: String = "",
    val language: String = "",
    val tag: String = "",
    val codec: String = "",
    val order: String = "votes",
    val reverse: Boolean = true,
    val hideBroken: Boolean = true
)

data class RadioFacetOption(
    val name: String,
    val code: String = "",
    val stationCount: Int = 0
)

data class ParsedIcyTrack(
    val rawStreamTitle: String,
    val artist: String,
    val title: String,
    val streamUrl: String = "",
    val sourceKind: String = RadioSongHistoryEntity.SOURCE_ICY
) {
    val displayLabel: String
        get() = when {
            artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
            title.isNotBlank() -> title
            else -> rawStreamTitle
        }
}

data class RadioDataUsageSnapshot(
    val sessionWifiBytes: Long = 0L,
    val sessionCellularBytes: Long = 0L,
    val rolling24hWifiBytes: Long = 0L,
    val rolling24hCellularBytes: Long = 0L,
    val rolling30dWifiBytes: Long = 0L,
    val rolling30dCellularBytes: Long = 0L,
    val activeTransport: RadioNetworkTransport = RadioNetworkTransport.WIFI_OR_ETHERNET
) {
    val sessionTotalBytes: Long get() = sessionWifiBytes + sessionCellularBytes
    val rolling24hTotalBytes: Long get() = rolling24hWifiBytes + rolling24hCellularBytes
    val rolling30dTotalBytes: Long get() = rolling30dWifiBytes + rolling30dCellularBytes
}

object RadioIdSupport {
    fun customStationId(streamUrl: String): String = "custom:${shortHash(streamUrl.trim().lowercase(Locale.US))}"
    fun subsonicStationId(serverId: String, remoteId: String): String = "subsonic:${shortHash("$serverId:$remoteId")}"
    fun importedStationId(streamUrl: String): String = "import:${shortHash(streamUrl.trim().lowercase(Locale.US))}"

    fun shortHash(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(16) {
            for (i in 0 until 8) append("%02x".format(digest[i]))
        }
    }
}

/**
 * Pure-Kotlin parser for raw Icecast/SHOUTcast `StreamTitle='...';` metadata blocks,
 * Media3 `IcyInfo`, and HLS ID3 `TIT2`/`TPE1` frames, plus safe DVR track filename sanitization.
 */
object RadioIcyMetadataParser {

    private val EMPTY_OR_NOISE_TITLES = setOf(
        "-", "--", "unknown", "unknown - unknown", "stream", "live", "on air", "no title", "n/a"
    )
    private val INVALID_FILE_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")
    private val STREAM_URL_REGEX = Regex("""StreamUrl='((?:[^';]|'(?!;))*)'""", RegexOption.IGNORE_CASE)

    /**
     * Parses a raw ICY metadata string like `StreamTitle='AC/DC - Don't Stop';StreamUrl='';`.
     * Handles apostrophes inside song/artist names safely (scans up to `';` or trailing `'`).
     */
    fun parseRawIcyBlock(rawMetadataBytes: ByteArray): ParsedIcyTrack? {
        if (rawMetadataBytes.isEmpty()) return null
        val trimmedLen = rawMetadataBytes.indexOfFirst { it == 0.toByte() }.let { if (it < 0) rawMetadataBytes.size else it }
        if (trimmedLen <= 0) return null
        val utf8 = String(rawMetadataBytes, 0, trimmedLen, Charsets.UTF_8)
        val raw = if (utf8.contains('\uFFFD')) {
            String(rawMetadataBytes, 0, trimmedLen, Charsets.ISO_8859_1)
        } else utf8
        val title = extractIcyField(raw, "StreamTitle") ?: return null
        val url = STREAM_URL_REGEX.find(raw)?.groupValues?.get(1).orEmpty().trim()
        return fromStreamTitle(title, streamUrl = url, sourceKind = RadioSongHistoryEntity.SOURCE_ICY)
    }

    fun extractIcyField(raw: String, fieldName: String): String? {
        val needle = "$fieldName='"
        val idx = raw.indexOf(needle, ignoreCase = true)
        if (idx < 0) return null
        val valStart = idx + needle.length
        // Search for `';` delimiter followed by end-of-string or another key= value, preserving apostrophes inside titles.
        var cursor = valStart
        while (cursor < raw.length) {
            val quoteIdx = raw.indexOf('\'', cursor)
            if (quoteIdx < 0) {
                return raw.substring(valStart).trim().takeIf { it.isNotEmpty() }
            }
            val nextChar = raw.getOrNull(quoteIdx + 1)
            if (nextChar == null || nextChar == ';') {
                val remainder = if (nextChar == ';') raw.substring(quoteIdx + 2).trimStart() else ""
                if (remainder.isEmpty() || remainder.startsWith("Stream", ignoreCase = true) ||
                    remainder.startsWith("adw_", ignoreCase = true) || remainder.contains('=')
                ) {
                    return raw.substring(valStart, quoteIdx).trim().takeIf { it.isNotEmpty() }
                }
            }
            cursor = quoteIdx + 1
        }
        return raw.substring(valStart).trimEnd('\'', ';', ' ').trim().takeIf { it.isNotEmpty() }
    }

    fun fromStreamTitle(
        rawTitle: String?,
        streamUrl: String = "",
        sourceKind: String = RadioSongHistoryEntity.SOURCE_ICY
    ): ParsedIcyTrack? {
        val clean = rawTitle
            ?.replace('\u0000', ' ')
            ?.replace('\r', ' ')
            ?.replace('\n', ' ')
            ?.replace(MULTI_SPACE_REGEX, " ")
            ?.trim()
            .orEmpty()
        if (clean.isEmpty()) return null
        if (clean.lowercase(Locale.US) in EMPTY_OR_NOISE_TITLES) return null
        val (artist, title) = splitArtistAndTitle(clean)
        return ParsedIcyTrack(
            rawStreamTitle = clean,
            artist = artist,
            title = title,
            streamUrl = streamUrl,
            sourceKind = sourceKind
        )
    }

    fun fromId3Frames(titleFrame: String?, artistFrame: String?): ParsedIcyTrack? {
        val title = titleFrame?.trim().orEmpty()
        val artist = artistFrame?.trim().orEmpty()
        if (title.isEmpty() && artist.isEmpty()) return null
        val combined = when {
            artist.isNotEmpty() && title.isNotEmpty() -> "$artist - $title"
            title.isNotEmpty() -> title
            else -> artist
        }
        return fromStreamTitle(combined, sourceKind = RadioSongHistoryEntity.SOURCE_HLS_ID3)?.copy(
            artist = artist,
            title = title.ifBlank { combined }
        )
    }

    fun splitArtistAndTitle(rawTitle: String): Pair<String, String> {
        val separators = listOf(" - ", " – ", " — ")
        for (sep in separators) {
            val idx = rawTitle.indexOf(sep)
            if (idx > 0 && idx + sep.length < rawTitle.length) {
                val left = rawTitle.substring(0, idx).trim()
                val right = rawTitle.substring(idx + sep.length).trim()
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    return left to right
                }
            }
        }
        return "" to rawTitle.trim()
    }

    /**
     * Produces a safe, cross-platform filename stem (`Artist - Title`) capped to 120 chars for
     * lossless DVR auto-split files. Never includes path separators, reserved symbols, or trailing dots.
     */
    fun sanitizeTrackFileStem(
        artist: String,
        title: String,
        fallbackName: String = "recording"
    ): String {
        val raw = when {
            artist.isNotBlank() && title.isNotBlank() -> "${artist.trim()} - ${title.trim()}"
            title.isNotBlank() -> title.trim()
            artist.isNotBlank() -> artist.trim()
            else -> fallbackName.trim().ifBlank { "recording" }
        }
        val cleaned = raw
            .replace(INVALID_FILE_CHARS, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .replace("..", ".")
            .trim(' ', '.', '-', '_')
            .take(120)
            .trim(' ', '.', '-')
        return cleaned.ifBlank { "recording" }
    }

    fun sanitizeFolderSegment(rawName: String, fallback: String = "Radio"): String {
        val cleaned = rawName
            .replace(INVALID_FILE_CHARS, "_")
            .replace(MULTI_SPACE_REGEX, " ")
            .replace("..", "_")
            .trim(' ', '.', '_', '-')
            .take(64)
        return cleaned.ifBlank { fallback }
    }
}

/**
 * Pure-Kotlin radio playlist parser/exporter (`.m3u`, `.m3u8`, `.pls`, `.xspf`, `.asx`)
 * supporting custom `#EXTGRP:` folders, `#EXTIMG:` / `tvg-logo` favicons, HLS manifest detection,
 * and nested playlist redirect extraction.
 */
object RadioPlaylistCodec {

    private val ASX_REF_REGEX = Regex("""<ref[^>]*href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val TVG_LOGO_REGEX = Regex("""tvg-logo\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val PLAYLIST_EXTS = setOf("m3u", "m3u8", "pls", "xspf", "asx", "ram")

    fun isHttpOrHttpsUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    fun looksLikeHlsUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return path.endsWith(".m3u8") && (
            path.contains("hls") || path.contains("master") ||
                path.contains("index") || path.contains("chunklist") || path.contains("playlist")
            )
    }

    fun isHlsManifestContent(body: String): Boolean {
        val upper = body.take(8_192).uppercase(Locale.US)
        return upper.contains("#EXT-X-TARGETDURATION") ||
            upper.contains("#EXT-X-STREAM-INF") ||
            upper.contains("#EXT-X-MEDIA-SEQUENCE") ||
            upper.contains("#EXT-X-VERSION:")
    }

    fun looksLikePlaylistUrl(url: String, contentType: String? = null): Boolean {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (ct in setOf(
                "audio/x-mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl",
                "audio/x-scpls", "application/pls+xml", "video/x-ms-asf", "video/x-ms-wax",
                "audio/x-ms-wax", "application/xspf+xml"
            )
        ) return true
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.US)
        return ext in PLAYLIST_EXTS
    }

    /**
     * Extracts candidate target URLs from a playlist response body (`.pls`, `.m3u`, non-HLS `.m3u8`,
     * `.asx`, `.xspf`). Returns empty list if the body is an HLS adaptive manifest (`.m3u8` with
     * `#EXT-X-*` directives) because ExoPlayer/FFmpeg consume HLS manifests directly.
     */
    fun extractRedirectCandidates(baseUrl: String, body: String, contentType: String? = null): List<String> {
        val trimmed = body.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList()
        if (isHlsManifestContent(trimmed)) return emptyList()
        val ext = baseUrl.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.US)
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val rawUrls = when {
            ext == "pls" || ct.contains("scpls") || trimmed.startsWith("[playlist]", ignoreCase = true) ->
                TimedTextAndPlaylistConverter.parsePls(trimmed).map { it.location }
            ext == "asx" || ct.contains("asf") || ct.contains("wax") || trimmed.startsWith("<asx", ignoreCase = true) ->
                ASX_REF_REGEX.findAll(trimmed).map { it.groupValues[1].replace("&amp;", "&").trim() }.toList()
            ext == "xspf" || ct.contains("xspf") || trimmed.contains("<trackList", ignoreCase = true) ->
                TimedTextAndPlaylistConverter.parseXspf(trimmed).map { it.location }
            ext == "m3u" || ext == "m3u8" || ct.contains("mpegurl") || trimmed.startsWith("#EXTM3U", ignoreCase = true) ||
                looksLikePlainUrlList(trimmed) ->
                TimedTextAndPlaylistConverter.parseM3u(trimmed).map { it.location }
            else -> emptyList()
        }
        return rawUrls.mapNotNull { resolveRelativeUrl(baseUrl, it) }.filter(::isHttpOrHttpsUrl).distinct()
    }

    fun resolveRelativeUrl(baseUrl: String, candidate: String): String? {
        val clean = candidate.trim()
        if (clean.isEmpty()) return null
        if (isHttpOrHttpsUrl(clean)) return clean
        return runCatching { URI(baseUrl).resolve(clean).toString() }.getOrNull()
    }

    private fun looksLikePlainUrlList(trimmed: String): Boolean {
        val firstNonComment = trimmed.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return false
        return isHttpOrHttpsUrl(firstNonComment)
    }

    fun importStations(rawContent: String, extensionHint: String, nowMs: Long = System.currentTimeMillis()): List<RadioStationEntity> {
        val clean = rawContent.removePrefix("\uFEFF")
        val ext = extensionHint.trimStart('.').lowercase(Locale.US)
        return when {
            ext == "pls" || clean.trimStart().startsWith("[playlist]", ignoreCase = true) ->
                TimedTextAndPlaylistConverter.parsePls(clean)
                    .filter { isHttpOrHttpsUrl(it.location) }
                    .mapIndexed { idx, item ->
                        RadioStationEntity(
                            stationId = RadioIdSupport.importedStationId(item.location),
                            name = item.title.ifBlank { item.location },
                            streamUrl = item.location,
                            resolvedStreamUrl = item.location,
                            isHls = looksLikeHlsUrl(item.location),
                            sourceType = RadioStationEntity.SOURCE_IMPORTED,
                            sortOrder = idx,
                            addedAtMs = nowMs
                        )
                    }
            ext == "xspf" || clean.contains("<trackList", ignoreCase = true) ->
                parseXspfRadioStations(clean, nowMs)
            else -> parseM3uRadioStations(clean, nowMs)
        }
    }

    private fun parseM3uRadioStations(clean: String, nowMs: Long): List<RadioStationEntity> {
        val out = mutableListOf<RadioStationEntity>()
        var pendingTitle = ""
        var pendingFolder = ""
        var pendingLogo = ""
        for (line in clean.lines()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#EXTM3U", ignoreCase = true)) continue
            when {
                t.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val afterColon = t.substringAfter(':')
                    pendingLogo = TVG_LOGO_REGEX.find(afterColon)?.groupValues?.get(1).orEmpty().trim()
                    pendingTitle = afterColon.substringAfter(',', "").trim()
                }
                t.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    pendingFolder = t.substringAfter(':').trim()
                }
                t.startsWith("#EXTIMG:", ignoreCase = true) -> {
                    pendingLogo = t.substringAfter(':').trim()
                }
                t.startsWith("#") -> Unit
                isHttpOrHttpsUrl(t) -> {
                    out += RadioStationEntity(
                        stationId = RadioIdSupport.importedStationId(t),
                        name = pendingTitle.ifBlank { t },
                        streamUrl = t,
                        resolvedStreamUrl = t,
                        faviconUrl = pendingLogo,
                        isHls = looksLikeHlsUrl(t),
                        sourceType = RadioStationEntity.SOURCE_IMPORTED,
                        folderName = pendingFolder,
                        sortOrder = out.size,
                        addedAtMs = nowMs
                    )
                    pendingTitle = ""
                    pendingFolder = ""
                    pendingLogo = ""
                }
            }
        }
        return out
    }

    private fun parseXspfRadioStations(clean: String, nowMs: Long): List<RadioStationEntity> {
        val out = mutableListOf<RadioStationEntity>()
        runCatching {
            val parser = PodcastXmlPullParserSupport.newPullParser(clean)
            var event = parser.eventType
            var inTrack = false
            var activeTag: String? = null
            var loc = ""; var title = ""; var image = ""; var album = ""
            val buf = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if (tag == "track") { inTrack = true; loc = ""; title = ""; image = ""; album = "" }
                        else if (inTrack && tag in setOf("location", "title", "image", "album")) {
                            activeTag = tag; buf.setLength(0)
                        }
                    }
                    XmlPullParser.TEXT -> if (activeTag != null) buf.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name?.lowercase(Locale.US)
                        if (tag == activeTag) {
                            when (tag) {
                                "location" -> loc = buf.toString().trim()
                                "title" -> title = buf.toString().trim()
                                "image" -> image = buf.toString().trim()
                                "album" -> album = buf.toString().trim()
                            }
                            activeTag = null
                        } else if (tag == "track" && inTrack) {
                            if (isHttpOrHttpsUrl(loc)) {
                                out += RadioStationEntity(
                                    stationId = RadioIdSupport.importedStationId(loc),
                                    name = title.ifBlank { loc },
                                    streamUrl = loc,
                                    resolvedStreamUrl = loc,
                                    faviconUrl = image,
                                    isHls = looksLikeHlsUrl(loc),
                                    sourceType = RadioStationEntity.SOURCE_IMPORTED,
                                    folderName = album,
                                    sortOrder = out.size,
                                    addedAtMs = nowMs
                                )
                            }
                            inTrack = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        return out
    }

    fun exportStations(stations: List<RadioStationEntity>, formatExt: String): String {
        val ext = formatExt.trimStart('.').lowercase(Locale.US)
        return when (ext) {
            "pls" -> TimedTextAndPlaylistConverter.formatPls(
                stations.map { PlaylistEntryItem(location = it.streamUrl, title = it.name, durationSec = -1L) }
            )
            "xspf" -> buildString {
                appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                appendLine("""<playlist version="1" xmlns="http://xspf.org/ns/0/">""")
                appendLine("  <trackList>")
                stations.forEach { s ->
                    appendLine("    <track>")
                    appendLine("      <location>${xmlEsc(s.streamUrl)}</location>")
                    appendLine("      <title>${xmlEsc(s.name)}</title>")
                    if (s.folderName.isNotBlank()) appendLine("      <album>${xmlEsc(s.folderName)}</album>")
                    if (s.faviconUrl.isNotBlank()) appendLine("      <image>${xmlEsc(s.faviconUrl)}</image>")
                    appendLine("    </track>")
                }
                appendLine("  </trackList>")
                appendLine("</playlist>")
            }
            else -> buildString {
                appendLine("#EXTM3U")
                stations.forEach { s ->
                    val logoAttr = if (s.faviconUrl.isNotBlank()) """ tvg-logo="${s.faviconUrl.replace("\"", "")}"""" else ""
                    appendLine("#EXTINF:-1$logoAttr,${s.name}")
                    if (s.folderName.isNotBlank()) appendLine("#EXTGRP:${s.folderName}")
                    if (s.faviconUrl.isNotBlank()) appendLine("#EXTIMG:${s.faviconUrl}")
                    appendLine(s.streamUrl)
                }
            }
        }
    }

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
