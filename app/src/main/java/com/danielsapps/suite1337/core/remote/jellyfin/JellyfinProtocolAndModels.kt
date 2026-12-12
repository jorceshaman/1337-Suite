package com.danielsapps.suite1337.core.remote.jellyfin

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

object JellyfinProtocol {
    const val CLIENT_NAME = "1337 Suite"
    const val DEVICE_NAME = "Android"
    const val CLIENT_VERSION = "1.0"
    const val DEFAULT_SERVER_ID = "default"
    const val TICKS_PER_MS = 10_000L
    const val TICKS_PER_SECOND = 10_000_000L
    const val DEFAULT_USER_AGENT = "1337Suite-Jellyfin/1.0"

    const val VIDEO_URI_SCHEME = "jellyfin-video"
    const val IMAGE_URI_SCHEME = "jellyfin-img"

    fun ticksToMs(ticks: Long): Long = if (ticks <= 0L) 0L else ticks / TICKS_PER_MS
    fun msToTicks(ms: Long): Long = if (ms <= 0L) 0L else ms * TICKS_PER_MS

    fun normalizeBaseUrl(rawUrl: String): String =
        rawUrl.trim().trimEnd('/')

    fun urlEncode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun urlDecode(raw: String): String =
        URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
}

// ---- Typed Exceptions mapped by UserFriendlyErrorMapper ----

class JellyfinNotConfiguredException(
    message: String = "Jellyfin / Emby server is disabled or missing credentials."
) : IOException(message)

class JellyfinUnreachableException(
    message: String = "Jellyfin / Emby server is unreachable."
) : IOException(message)

class JellyfinHttpException(
    val statusCode: Int,
    message: String = "HTTP $statusCode"
) : IOException(message)

class JellyfinQuickConnectDisabledException(
    message: String = "Quick Connect is disabled on this server."
) : IOException(message)

class JellyfinCacheCapExceededException(
    val usedFormatted: String,
    val capFormatted: String
) : IOException("Jellyfin offline cache limit exceeded ($usedFormatted / $capFormatted).")

/**
 * Builds RFC-compliant `MediaBrowser` authorization headers for Jellyfin and Emby servers.
 * Never embeds tokens in query strings and sanitizes header values against injection/quoting bugs.
 */
object JellyfinAuthHeaderBuilder {

    fun ensureDeviceId(existing: String?): String {
        val cleaned = sanitizeParam(existing.orEmpty())
        return cleaned.ifBlank { UUID.randomUUID().toString() }
    }

    fun sanitizeParam(raw: String): String = raw
        .replace("\r", "")
        .replace("\n", "")
        .replace("\"", "")
        .replace("\\", "")
        .trim()

    fun buildAuthorizationHeader(
        deviceId: String,
        token: String? = null,
        clientName: String = JellyfinProtocol.CLIENT_NAME,
        deviceName: String = JellyfinProtocol.DEVICE_NAME,
        version: String = JellyfinProtocol.CLIENT_VERSION
    ): String {
        val safeClient = sanitizeParam(clientName).ifBlank { JellyfinProtocol.CLIENT_NAME }
        val safeDevice = sanitizeParam(deviceName).ifBlank { JellyfinProtocol.DEVICE_NAME }
        val safeDeviceId = ensureDeviceId(deviceId)
        val safeVersion = sanitizeParam(version).ifBlank { JellyfinProtocol.CLIENT_VERSION }
        val safeToken = sanitizeParam(token.orEmpty())
        return buildString {
            append("MediaBrowser ")
            append("Client=\"").append(safeClient).append("\", ")
            append("Device=\"").append(safeDevice).append("\", ")
            append("DeviceId=\"").append(safeDeviceId).append("\", ")
            append("Version=\"").append(safeVersion).append('"')
            if (safeToken.isNotEmpty()) {
                append(", Token=\"").append(safeToken).append('"')
            }
        }
    }

    fun buildHeaders(
        config: RemoteServiceConfig,
        includeToken: Boolean = true,
        deviceIdOverride: String? = null
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val token = if (includeToken) config.apiKeyOrToken.trim().takeIf { it.isNotEmpty() } else null
        val deviceId = deviceIdOverride?.takeIf { it.isNotBlank() } ?: config.jellyfinDeviceId.ifBlank {
            "suite1337-${config.serviceId.id}"
        }
        val custom = NavidromeCustomHeaders.parse(config.customHeadersRaw)
        custom.forEach { (key, value) ->
            if (!key.equals("Authorization", ignoreCase = true) &&
                !key.equals("X-Emby-Token", ignoreCase = true) &&
                !key.equals("X-MediaBrowser-Token", ignoreCase = true)
            ) {
                out[key] = value
            }
        }
        out["Authorization"] = buildAuthorizationHeader(
            deviceId = deviceId,
            token = token
        )
        out["User-Agent"] = JellyfinProtocol.DEFAULT_USER_AGENT
        return out
    }

    fun stripApiKeyQueryParam(rawUrl: String): String {
        val qIdx = rawUrl.indexOf('?')
        if (qIdx < 0) return rawUrl
        val base = rawUrl.substring(0, qIdx)
        val query = rawUrl.substring(qIdx + 1)
        val kept = query.split('&')
            .filter { pair ->
                val key = pair.substringBefore('=').lowercase(Locale.US)
                pair.isNotBlank() &&
                    key != "api_key" &&
                    key != "apikey" &&
                    key != "x-emby-token" &&
                    key != "x-mediabrowser-token"
            }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }
}

data class ParsedJellyfinVideoUri(
    val serverId: String,
    val itemId: String,
    val mediaSourceId: String? = null,
    val audioStreamIndex: Int? = null,
    val subtitleStreamIndex: Int? = null,
    val maxBitrateMbps: Int? = null,
    val maxResolutionHeight: Int? = null
)

sealed interface ParsedJellyfinImageUri {
    val serverId: String
    val itemId: String

    data class ItemImage(
        override val serverId: String,
        override val itemId: String,
        val imageType: String,
        val maxWidth: Int,
        val tag: String?
    ) : ParsedJellyfinImageUri

    data class TrickplaySheet(
        override val serverId: String,
        override val itemId: String,
        val width: Int,
        val sheetIndex: Int,
        val mediaSourceId: String?
    ) : ParsedJellyfinImageUri
}

/**
 * Pure-Kotlin URI codec for Jellyfin video & image handles so server addresses and tokens never
 * appear inside player URIs, Room tables, Coil cache keys, or navigation route arguments.
 */
object JellyfinUriCodec {

    fun isJellyfinVideoUri(raw: String?): Boolean =
        raw?.startsWith("${JellyfinProtocol.VIDEO_URI_SCHEME}://", ignoreCase = true) == true

    fun isJellyfinImageUri(raw: String?): Boolean =
        raw?.startsWith("${JellyfinProtocol.IMAGE_URI_SCHEME}://", ignoreCase = true) == true

    fun buildVideoUri(
        itemId: String,
        serverId: String = JellyfinProtocol.DEFAULT_SERVER_ID,
        mediaSourceId: String? = null,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        maxBitrateMbps: Int? = null,
        maxResolutionHeight: Int? = null
    ): String {
        val params = buildList {
            if (!mediaSourceId.isNullOrBlank()) add("ms=${JellyfinProtocol.urlEncode(mediaSourceId)}")
            if (audioStreamIndex != null) add("audio=$audioStreamIndex")
            if (subtitleStreamIndex != null) add("sub=$subtitleStreamIndex")
            if (maxBitrateMbps != null && maxBitrateMbps > 0) add("br=$maxBitrateMbps")
            if (maxResolutionHeight != null && maxResolutionHeight > 0) add("h=$maxResolutionHeight")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return "${JellyfinProtocol.VIDEO_URI_SCHEME}://${JellyfinProtocol.urlEncode(serverId)}/" +
            "${JellyfinProtocol.urlEncode(itemId)}$query"
    }

    fun parseVideoUri(raw: String?): ParsedJellyfinVideoUri? {
        if (!isJellyfinVideoUri(raw)) return null
        val withoutScheme = raw!!.substringAfter("://")
        val pathPart = withoutScheme.substringBefore('?')
        val queryPart = withoutScheme.substringAfter('?', "")
        val segments = pathPart.split('/').filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val serverId = JellyfinProtocol.urlDecode(segments[0])
        val itemId = JellyfinProtocol.urlDecode(segments[1])
        val queryMap = parseQuery(queryPart)
        return ParsedJellyfinVideoUri(
            serverId = serverId,
            itemId = itemId,
            mediaSourceId = queryMap["ms"]?.takeIf { it.isNotBlank() },
            audioStreamIndex = queryMap["audio"]?.toIntOrNull(),
            subtitleStreamIndex = queryMap["sub"]?.toIntOrNull(),
            maxBitrateMbps = queryMap["br"]?.toIntOrNull()?.takeIf { it > 0 },
            maxResolutionHeight = queryMap["h"]?.toIntOrNull()?.takeIf { it > 0 }
        )
    }

    fun buildItemImageUri(
        itemId: String,
        imageType: String = "Primary",
        maxWidth: Int = 480,
        tag: String? = null,
        serverId: String = JellyfinProtocol.DEFAULT_SERVER_ID
    ): String {
        val params = buildList {
            add("maxWidth=${maxWidth.coerceIn(64, 1920)}")
            if (!tag.isNullOrBlank()) add("tag=${JellyfinProtocol.urlEncode(tag)}")
        }
        return "${JellyfinProtocol.IMAGE_URI_SCHEME}://${JellyfinProtocol.urlEncode(serverId)}/item/" +
            "${JellyfinProtocol.urlEncode(itemId)}/${JellyfinProtocol.urlEncode(imageType)}?${params.joinToString("&")}"
    }

    fun buildTrickplaySheetUri(
        itemId: String,
        width: Int,
        sheetIndex: Int,
        mediaSourceId: String? = null,
        serverId: String = JellyfinProtocol.DEFAULT_SERVER_ID
    ): String {
        val q = if (!mediaSourceId.isNullOrBlank()) {
            "?ms=${JellyfinProtocol.urlEncode(mediaSourceId)}"
        } else ""
        return "${JellyfinProtocol.IMAGE_URI_SCHEME}://${JellyfinProtocol.urlEncode(serverId)}/trickplay/" +
            "${JellyfinProtocol.urlEncode(itemId)}/${width.coerceAtLeast(160)}/${sheetIndex.coerceAtLeast(0)}$q"
    }

    fun parseImageUri(raw: String?): ParsedJellyfinImageUri? {
        if (!isJellyfinImageUri(raw)) return null
        val withoutScheme = raw!!.substringAfter("://")
        val pathPart = withoutScheme.substringBefore('?')
        val queryPart = withoutScheme.substringAfter('?', "")
        val segments = pathPart.split('/').filter { it.isNotEmpty() }
        if (segments.size < 4) return null
        val serverId = JellyfinProtocol.urlDecode(segments[0])
        val kind = segments[1].lowercase(Locale.US)
        val itemId = JellyfinProtocol.urlDecode(segments[2])
        val queryMap = parseQuery(queryPart)
        return when (kind) {
            "item" -> ParsedJellyfinImageUri.ItemImage(
                serverId = serverId,
                itemId = itemId,
                imageType = JellyfinProtocol.urlDecode(segments[3]),
                maxWidth = queryMap["maxWidth"]?.toIntOrNull()?.coerceIn(64, 1920) ?: 480,
                tag = queryMap["tag"]?.takeIf { it.isNotBlank() }
            )
            "trickplay" -> {
                if (segments.size < 5) return null
                val width = segments[3].toIntOrNull() ?: return null
                val index = segments[4].toIntOrNull() ?: return null
                ParsedJellyfinImageUri.TrickplaySheet(
                    serverId = serverId,
                    itemId = itemId,
                    width = width,
                    sheetIndex = index,
                    mediaSourceId = queryMap["ms"]?.takeIf { it.isNotBlank() }
                )
            }
            else -> null
        }
    }

    private fun parseQuery(queryPart: String): Map<String, String> {
        if (queryPart.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        queryPart.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = JellyfinProtocol.urlDecode(pair.substring(0, idx))
                val value = JellyfinProtocol.urlDecode(pair.substring(idx + 1))
                out[key] = value
            }
        }
        return out
    }
}

// ---- Domain Models ----

data class JellyfinSystemInfo(
    val serverName: String,
    val version: String,
    val id: String,
    val productName: String = "Jellyfin"
)

data class JellyfinAuthSession(
    val accessToken: String,
    val userId: String,
    val userName: String,
    val serverId: String = ""
)

data class JellyfinQuickConnectState(
    val secret: String,
    val code: String,
    val authenticated: Boolean
)

data class JellyfinLibraryView(
    val id: String,
    val name: String,
    val collectionType: String,
    val primaryImageTag: String? = null
)

data class JellyfinTrickplaySpec(
    val width: Int,
    val height: Int,
    val tileWidth: Int,
    val tileHeight: Int,
    val thumbnailCount: Int,
    val intervalMs: Int
)

data class JellyfinTrickplayTileCrop(
    val sheetIndex: Int,
    val srcX: Int,
    val srcY: Int,
    val tileWidth: Int,
    val tileHeight: Int,
    val sheetColumns: Int,
    val sheetRows: Int
)

/**
 * Pure-Kotlin trickplay sprite sheet coordinate calculator matching Jellyfin `/Videos/{id}/Trickplay/{w}/{i}.jpg`.
 */
object JellyfinTrickplayCalculator {
    fun resolveTile(spec: JellyfinTrickplaySpec, positionMs: Long): JellyfinTrickplayTileCrop? {
        if (spec.intervalMs <= 0 || spec.thumbnailCount <= 0 || spec.tileWidth <= 0 || spec.tileHeight <= 0) {
            return null
        }
        if (spec.width <= 0 || spec.height <= 0) return null
        val frameIndex = (positionMs.coerceAtLeast(0L) / spec.intervalMs.toLong())
            .toInt()
            .coerceIn(0, spec.thumbnailCount - 1)
        val perSheet = spec.tileWidth * spec.tileHeight
        val sheetIndex = frameIndex / perSheet
        val indexInSheet = frameIndex % perSheet
        val col = indexInSheet % spec.tileWidth
        val row = indexInSheet / spec.tileWidth
        return JellyfinTrickplayTileCrop(
            sheetIndex = sheetIndex,
            srcX = col * spec.width,
            srcY = row * spec.height,
            tileWidth = spec.width,
            tileHeight = spec.height,
            sheetColumns = spec.tileWidth,
            sheetRows = spec.tileHeight
        )
    }
}

enum class JellyfinStreamType {
    VIDEO,
    AUDIO,
    SUBTITLE,
    OTHER
}

data class JellyfinMediaStream(
    val index: Int,
    val type: JellyfinStreamType,
    val codec: String = "",
    val language: String = "",
    val title: String = "",
    val displayTitle: String = "",
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isExternal: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val bitRate: Long = 0L,
    val channels: Int = 0,
    val deliveryMethod: String = "",
    val deliveryUrl: String? = null
) {
    val isTextSubtitle: Boolean
        get() = type == JellyfinStreamType.SUBTITLE && codec.lowercase(Locale.US) in setOf(
            "srt", "subrip", "vtt", "webvtt", "ass", "ssa", "text", "mov_text"
        )

    val subtitleExtension: String
        get() = when (codec.lowercase(Locale.US)) {
            "vtt", "webvtt" -> "vtt"
            "ass", "ssa" -> "ass"
            else -> "srt"
        }

    val subtitleMimeType: String
        get() = when (subtitleExtension) {
            "vtt" -> "text/vtt"
            "ass" -> "text/x-ssa"
            else -> "application/x-subrip"
        }
}

data class JellyfinMediaSource(
    val id: String,
    val container: String = "mp4",
    val sizeBytes: Long = 0L,
    val bitrateBps: Long = 0L,
    val runTimeTicks: Long = 0L,
    val supportsDirectPlay: Boolean = true,
    val supportsDirectStream: Boolean = true,
    val supportsTranscoding: Boolean = true,
    val transcodingUrl: String? = null,
    val isInfiniteStream: Boolean = false,
    val mediaStreams: List<JellyfinMediaStream> = emptyList()
) {
    val videoStream: JellyfinMediaStream?
        get() = mediaStreams.firstOrNull { it.type == JellyfinStreamType.VIDEO }

    val audioStreams: List<JellyfinMediaStream>
        get() = mediaStreams.filter { it.type == JellyfinStreamType.AUDIO }

    val subtitleStreams: List<JellyfinMediaStream>
        get() = mediaStreams.filter { it.type == JellyfinStreamType.SUBTITLE }
}

data class JellyfinMediaItem(
    val id: String,
    val name: String,
    val type: String,
    val overview: String = "",
    val productionYear: Int? = null,
    val seriesName: String = "",
    val seriesId: String? = null,
    val seasonId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val channelNumber: String? = null,
    val currentProgramTitle: String? = null,
    val runTimeTicks: Long = 0L,
    val playbackPositionTicks: Long = 0L,
    val isPlayed: Boolean = false,
    val unplayedItemCount: Int? = null,
    val primaryImageTag: String? = null,
    val backdropImageTag: String? = null,
    val seriesPrimaryImageTag: String? = null,
    val communityRating: Double? = null,
    val mediaSources: List<JellyfinMediaSource> = emptyList(),
    val trickplaySpec: JellyfinTrickplaySpec? = null
) {
    val isLiveTvChannel: Boolean
        get() = type.equals("TvChannel", ignoreCase = true)

    val isSeries: Boolean
        get() = type.equals("Series", ignoreCase = true)

    val isSeason: Boolean
        get() = type.equals("Season", ignoreCase = true)

    val isCollection: Boolean
        get() = type.equals("BoxSet", ignoreCase = true)

    val isEpisode: Boolean
        get() = type.equals("Episode", ignoreCase = true)

    val durationMs: Long
        get() = JellyfinProtocol.ticksToMs(runTimeTicks)

    val resumePositionMs: Long
        get() = JellyfinProtocol.ticksToMs(playbackPositionTicks)

    val progressFraction: Float
        get() = if (runTimeTicks > 0L) {
            (playbackPositionTicks.toFloat() / runTimeTicks.toFloat()).coerceIn(0f, 1f)
        } else 0f

    val posterItemId: String
        get() = if (isEpisode && !seriesId.isNullOrBlank() && primaryImageTag.isNullOrBlank()) seriesId else id

    val posterImageTag: String?
        get() = primaryImageTag ?: seriesPrimaryImageTag

    val displaySubtitle: String
        get() = when {
            isEpisode && seriesName.isNotBlank() -> seriesName
            isLiveTvChannel && !currentProgramTitle.isNullOrBlank() -> currentProgramTitle
            productionYear != null -> productionYear.toString()
            else -> type
        }
}

data class JellyfinPlaybackInfoResponse(
    val playSessionId: String,
    val mediaSources: List<JellyfinMediaSource>
)

// ---- Pure-Kotlin JSON Parsers ----

object JellyfinJsonParsers {

    fun parseSystemInfo(raw: String): JellyfinSystemInfo {
        val obj = ImmichJson.parse(raw) as? ImmichJsonObject
            ?: return JellyfinSystemInfo("Jellyfin", "", "")
        return JellyfinSystemInfo(
            serverName = obj.nonBlankString("ServerName") ?: "Jellyfin",
            version = obj.string("Version").orEmpty(),
            id = obj.string("Id").orEmpty(),
            productName = obj.nonBlankString("ProductName") ?: "Jellyfin"
        )
    }

    fun parseAuthSession(raw: String): JellyfinAuthSession {
        val obj = ImmichJson.parse(raw) as? ImmichJsonObject
            ?: throw IOException("Invalid sign-in response from server.")
        val token = obj.nonBlankString("AccessToken")
            ?: throw IOException("Server response did not contain an access token.")
        val userObj = obj.obj("User")
        return JellyfinAuthSession(
            accessToken = token,
            userId = userObj?.nonBlankString("Id").orEmpty(),
            userName = userObj?.nonBlankString("Name").orEmpty(),
            serverId = obj.nonBlankString("ServerId").orEmpty()
        )
    }

    fun parseQuickConnectState(raw: String): JellyfinQuickConnectState {
        val obj = ImmichJson.parse(raw) as? ImmichJsonObject
            ?: throw IOException("Invalid Quick Connect response.")
        return JellyfinQuickConnectState(
            secret = obj.string("Secret").orEmpty(),
            code = obj.string("Code").orEmpty(),
            authenticated = obj.boolean("Authenticated") ?: false
        )
    }

    fun parseUserId(raw: String): String? {
        val obj = ImmichJson.parse(raw) as? ImmichJsonObject ?: return null
        return obj.nonBlankString("Id")
    }

    fun parseViews(raw: String): List<JellyfinLibraryView> {
        val root = ImmichJson.parse(raw) as? ImmichJsonObject ?: return emptyList()
        val items = root.array("Items")?.objects().orEmpty()
        return items.mapNotNull { obj ->
            val id = obj.nonBlankString("Id") ?: return@mapNotNull null
            val imageTags = obj.obj("ImageTags")
            JellyfinLibraryView(
                id = id,
                name = obj.nonBlankString("Name") ?: id,
                collectionType = obj.string("CollectionType").orEmpty(),
                primaryImageTag = imageTags?.nonBlankString("Primary")
            )
        }
    }

    fun parseItemsEnvelope(raw: String): List<JellyfinMediaItem> {
        val parsed = ImmichJson.parse(raw)
        val objects = when (parsed) {
            is ImmichJsonObject -> parsed.array("Items")?.objects()
                ?: parsed.array("SearchHints")?.objects()
                ?: emptyList()
            is com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray -> parsed.objects()
            else -> emptyList()
        }
        return objects.mapNotNull(::parseMediaItem)
    }

    fun parseMediaItem(obj: ImmichJsonObject): JellyfinMediaItem? {
        val id = obj.nonBlankString("Id") ?: obj.nonBlankString("ItemId") ?: return null
        val userData = obj.obj("UserData")
        val imageTags = obj.obj("ImageTags")
        val backdropTags = obj.array("BackdropImageTags")?.strings()
        val currentProgram = obj.obj("CurrentProgram")
        val mediaSources = obj.array("MediaSources")?.objects()?.mapNotNull(::parseMediaSource).orEmpty()
        val trickplay = parseTrickplaySpec(obj.obj("Trickplay"))
        return JellyfinMediaItem(
            id = id,
            name = obj.nonBlankString("Name") ?: id,
            type = obj.nonBlankString("Type") ?: "Video",
            overview = obj.string("Overview").orEmpty(),
            productionYear = obj.int("ProductionYear"),
            seriesName = obj.string("SeriesName").orEmpty(),
            seriesId = obj.nonBlankString("SeriesId"),
            seasonId = obj.nonBlankString("SeasonId"),
            seasonNumber = obj.int("ParentIndexNumber"),
            episodeNumber = obj.int("IndexNumber"),
            channelNumber = obj.nonBlankString("ChannelNumber") ?: obj.nonBlankString("Number"),
            currentProgramTitle = currentProgram?.nonBlankString("Name"),
            runTimeTicks = obj.long("RunTimeTicks") ?: mediaSources.firstOrNull()?.runTimeTicks ?: 0L,
            playbackPositionTicks = userData?.long("PlaybackPositionTicks") ?: 0L,
            isPlayed = userData?.boolean("Played") ?: false,
            unplayedItemCount = userData?.int("UnplayedItemCount"),
            primaryImageTag = imageTags?.nonBlankString("Primary") ?: obj.nonBlankString("PrimaryImageTag"),
            backdropImageTag = backdropTags?.firstOrNull(),
            seriesPrimaryImageTag = obj.nonBlankString("SeriesPrimaryImageTag"),
            communityRating = obj.double("CommunityRating"),
            mediaSources = mediaSources,
            trickplaySpec = trickplay
        )
    }

    fun parsePlaybackInfo(raw: String): JellyfinPlaybackInfoResponse {
        val obj = ImmichJson.parse(raw) as? ImmichJsonObject
            ?: return JellyfinPlaybackInfoResponse("", emptyList())
        return JellyfinPlaybackInfoResponse(
            playSessionId = obj.string("PlaySessionId").orEmpty(),
            mediaSources = obj.array("MediaSources")?.objects()?.mapNotNull(::parseMediaSource).orEmpty()
        )
    }

    private fun parseMediaSource(obj: ImmichJsonObject): JellyfinMediaSource? {
        val id = obj.nonBlankString("Id") ?: return null
        val streams = obj.array("MediaStreams")?.objects()?.mapNotNull(::parseMediaStream).orEmpty()
        return JellyfinMediaSource(
            id = id,
            container = obj.nonBlankString("Container")?.substringBefore(',') ?: "mp4",
            sizeBytes = obj.long("Size") ?: 0L,
            bitrateBps = obj.long("Bitrate") ?: streams.firstOrNull { it.type == JellyfinStreamType.VIDEO }?.bitRate ?: 0L,
            runTimeTicks = obj.long("RunTimeTicks") ?: 0L,
            supportsDirectPlay = obj.boolean("SupportsDirectPlay") ?: true,
            supportsDirectStream = obj.boolean("SupportsDirectStream") ?: true,
            supportsTranscoding = obj.boolean("SupportsTranscoding") ?: true,
            transcodingUrl = obj.nonBlankString("TranscodingUrl"),
            isInfiniteStream = obj.boolean("IsInfiniteStream") ?: false,
            mediaStreams = streams
        )
    }

    private fun parseMediaStream(obj: ImmichJsonObject): JellyfinMediaStream? {
        val idx = obj.int("Index") ?: return null
        val type = when (obj.string("Type")?.lowercase(Locale.US)) {
            "video" -> JellyfinStreamType.VIDEO
            "audio" -> JellyfinStreamType.AUDIO
            "subtitle" -> JellyfinStreamType.SUBTITLE
            else -> JellyfinStreamType.OTHER
        }
        return JellyfinMediaStream(
            index = idx,
            type = type,
            codec = obj.string("Codec").orEmpty(),
            language = obj.string("Language").orEmpty(),
            title = obj.string("Title").orEmpty(),
            displayTitle = obj.nonBlankString("DisplayTitle")
                ?: listOfNotNull(
                    obj.nonBlankString("Title"),
                    obj.nonBlankString("Language")?.uppercase(Locale.US),
                    obj.nonBlankString("Codec")?.uppercase(Locale.US)
                ).joinToString(" • "),
            isDefault = obj.boolean("IsDefault") ?: false,
            isForced = obj.boolean("IsForced") ?: false,
            isExternal = obj.boolean("IsExternal") ?: false,
            width = obj.int("Width") ?: 0,
            height = obj.int("Height") ?: 0,
            bitRate = obj.long("BitRate") ?: 0L,
            channels = obj.int("Channels") ?: 0,
            deliveryMethod = obj.string("DeliveryMethod").orEmpty(),
            deliveryUrl = obj.nonBlankString("DeliveryUrl")
        )
    }

    private fun parseTrickplaySpec(trickplayObj: ImmichJsonObject?): JellyfinTrickplaySpec? {
        if (trickplayObj == null || trickplayObj.fields.isEmpty()) return null
        // Jellyfin nests as Trickplay[mediaSourceId][widthStr] = { Width, Height, TileWidth, TileHeight, ThumbnailCount, Interval }
        for ((_, msElem) in trickplayObj.fields) {
            val byWidth = msElem as? ImmichJsonObject ?: continue
            var best: JellyfinTrickplaySpec? = null
            for ((_, specElem) in byWidth.fields) {
                val specObj = specElem as? ImmichJsonObject ?: continue
                val candidate = JellyfinTrickplaySpec(
                    width = specObj.int("Width") ?: continue,
                    height = specObj.int("Height") ?: continue,
                    tileWidth = specObj.int("TileWidth") ?: continue,
                    tileHeight = specObj.int("TileHeight") ?: continue,
                    thumbnailCount = specObj.int("ThumbnailCount") ?: continue,
                    intervalMs = specObj.int("Interval") ?: continue
                )
                if (best == null || (candidate.width in 240..480 && best.width > 480) || candidate.width > best.width && candidate.width <= 480) {
                    best = candidate
                }
            }
            if (best != null) return best
        }
        return null
    }
}
