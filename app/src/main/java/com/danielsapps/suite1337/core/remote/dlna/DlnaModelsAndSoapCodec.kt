package com.danielsapps.suite1337.core.remote.dlna

import java.net.URI
import java.util.Locale

data class DlnaRendererDevice(
    val udn: String,
    val friendlyName: String,
    val manufacturer: String = "",
    val modelName: String = "",
    val locationUrl: String,
    val avTransportControlUrl: String,
    val renderingControlUrl: String? = null
) {
    val host: String
        get() = runCatching { URI(locationUrl).host.orEmpty() }.getOrDefault("")
}

enum class DlnaTransportState {
    STOPPED,
    PLAYING,
    PAUSED,
    TRANSITIONING,
    NO_MEDIA,
    UNKNOWN;

    companion object {
        fun fromRaw(raw: String?): DlnaTransportState = when (raw?.trim()?.uppercase(Locale.US)) {
            "PLAYING" -> PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING", "PAUSED" -> PAUSED
            "TRANSITIONING" -> TRANSITIONING
            "NO_MEDIA_PRESENT" -> NO_MEDIA
            "STOPPED" -> STOPPED
            else -> UNKNOWN
        }
    }
}

data class DlnaPositionInfo(
    val relTimeMs: Long = 0L,
    val trackDurationMs: Long = 0L,
    val trackUri: String = ""
)

data class DlnaCastMediaSpec(
    val title: String,
    val mimeType: String,
    val isVideo: Boolean,
    val sourceUri: String,
    val displayFileName: String,
    val artistOrSubtitle: String = "",
    val durationMs: Long = 0L,
    val startPositionMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val subtitleUrlOrUri: String? = null,
    val subtitleMimeType: String = "application/x-subrip",
    val subtitleExtension: String = "srt",
    val subtitleHeaders: Map<String, String> = emptyMap(),
    val httpHeaders: Map<String, String> = emptyMap(),
    val directHttpUrlIfUnauthenticated: String? = null
)

data class DlnaSoapRequest(
    val soapActionHeader: String,
    val xmlBody: String
)

/**
 * Pure-Kotlin UPnP/DLNA `AVTransport:1`, `RenderingControl:1`, `DIDL-Lite` (with subtitle tags),
 * SSDP header, and Device Description XML codec with strict XML escaping and zero external SDKs.
 */
object DlnaSoapCodec {

    const val SERVICE_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    const val SERVICE_RENDERING_CONTROL = "urn:schemas-upnp-org:service:RenderingControl:1"
    const val DEFAULT_DLNA_VIDEO_CLASS = "object.item.videoItem.movie"
    const val DEFAULT_DLNA_AUDIO_CLASS = "object.item.audioItem.musicTrack"

    fun escapeXml(raw: String): String = buildString(raw.length + 16) {
        raw.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    fun unescapeXml(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    fun formatDlnaTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)
    }

    fun parseDlnaTimeToMs(raw: String?): Long {
        if (raw.isNullOrBlank() || raw.equals("NOT_IMPLEMENTED", ignoreCase = true)) return 0L
        val parts = raw.trim().substringBefore('.').split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: 0L
                val m = parts[1].toLongOrNull() ?: 0L
                val s = parts[2].toLongOrNull() ?: 0L
                (h * 3600L + m * 60L + s) * 1000L
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: 0L
                val s = parts[1].toLongOrNull() ?: 0L
                (m * 60L + s) * 1000L
            }
            else -> 0L
        }.coerceAtLeast(0L)
    }

    fun buildDidlLiteXml(
        title: String,
        mediaUrl: String,
        mimeType: String,
        isVideo: Boolean,
        durationMs: Long = 0L,
        sizeBytes: Long = 0L,
        artistOrSubtitle: String = "",
        subtitleUrl: String? = null,
        subtitleExtension: String = "srt"
    ): String {
        val safeTitle = escapeXml(title.ifBlank { "1337 Suite Media" })
        val safeUrl = escapeXml(mediaUrl)
        val safeMime = escapeXml(mimeType.ifBlank { if (isVideo) "video/mp4" else "audio/mpeg" })
        val upnpClass = if (isVideo) DEFAULT_DLNA_VIDEO_CLASS else DEFAULT_DLNA_AUDIO_CLASS
        val durationAttr = if (durationMs > 0L) " duration=\"${formatDlnaTime(durationMs)}\"" else ""
        val sizeAttr = if (sizeBytes > 0L) " size=\"$sizeBytes\"" else ""
        val subExt = subtitleExtension.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "srt" }
        val subMime = when (subExt) {
            "vtt" -> "text/vtt"
            "ass", "ssa" -> "text/x-ssa"
            else -> "text/srt"
        }
        val protocolInfo = "http-get:*:$safeMime:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

        return buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
            append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
            append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
            append("xmlns:sec=\"http://www.sec.co.kr/\" ")
            append("xmlns:pv=\"http://www.pv.com/pvns/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
            append("<dc:title>").append(safeTitle).append("</dc:title>")
            if (artistOrSubtitle.isNotBlank()) {
                append("<dc:creator>").append(escapeXml(artistOrSubtitle)).append("</dc:creator>")
            }
            append("<upnp:class>").append(upnpClass).append("</upnp:class>")
            append("<res protocolInfo=\"").append(protocolInfo).append('"')
                .append(durationAttr).append(sizeAttr).append('>')
                .append(safeUrl).append("</res>")
            if (!subtitleUrl.isNullOrBlank()) {
                val safeSub = escapeXml(subtitleUrl)
                append("<res protocolInfo=\"http-get:*:").append(subMime).append(":*\">")
                    .append(safeSub).append("</res>")
                append("<sec:CaptionInfoEx sec:type=\"").append(subExt).append("\">")
                    .append(safeSub).append("</sec:CaptionInfoEx>")
                append("<sec:CaptionInfo sec:type=\"").append(subExt).append("\">")
                    .append(safeSub).append("</sec:CaptionInfo>")
                append("<pv:subtitleFileUri>").append(safeSub).append("</pv:subtitleFileUri>")
                append("<pv:subtitleFileType>").append(subExt).append("</pv:subtitleFileType>")
            }
            append("</item></DIDL-Lite>")
        }
    }

    fun buildSetAvTransportUri(
        mediaUrl: String,
        didlLiteXml: String,
        instanceId: Int = 0
    ): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "SetAVTransportURI",
        innerBody = "<InstanceID>$instanceId</InstanceID>" +
            "<CurrentURI>${escapeXml(mediaUrl)}</CurrentURI>" +
            "<CurrentURIMetaData>${escapeXml(didlLiteXml)}</CurrentURIMetaData>"
    )

    fun buildPlay(instanceId: Int = 0, speed: String = "1"): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "Play",
        innerBody = "<InstanceID>$instanceId</InstanceID><Speed>${escapeXml(speed)}</Speed>"
    )

    fun buildPause(instanceId: Int = 0): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "Pause",
        innerBody = "<InstanceID>$instanceId</InstanceID>"
    )

    fun buildStop(instanceId: Int = 0): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "Stop",
        innerBody = "<InstanceID>$instanceId</InstanceID>"
    )

    fun buildSeek(positionMs: Long, instanceId: Int = 0): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "Seek",
        innerBody = "<InstanceID>$instanceId</InstanceID>" +
            "<Unit>REL_TIME</Unit>" +
            "<Target>${formatDlnaTime(positionMs)}</Target>"
    )

    fun buildGetPositionInfo(instanceId: Int = 0): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "GetPositionInfo",
        innerBody = "<InstanceID>$instanceId</InstanceID>"
    )

    fun buildGetTransportInfo(instanceId: Int = 0): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_AV_TRANSPORT,
        action = "GetTransportInfo",
        innerBody = "<InstanceID>$instanceId</InstanceID>"
    )

    fun buildSetVolume(volumePercent: Int, instanceId: Int = 0, channel: String = "Master"): DlnaSoapRequest {
        val clamped = volumePercent.coerceIn(0, 100)
        return wrapSoap(
            serviceType = SERVICE_RENDERING_CONTROL,
            action = "SetVolume",
            innerBody = "<InstanceID>$instanceId</InstanceID>" +
                "<Channel>${escapeXml(channel)}</Channel>" +
                "<DesiredVolume>$clamped</DesiredVolume>"
        )
    }

    fun buildGetVolume(instanceId: Int = 0, channel: String = "Master"): DlnaSoapRequest = wrapSoap(
        serviceType = SERVICE_RENDERING_CONTROL,
        action = "GetVolume",
        innerBody = "<InstanceID>$instanceId</InstanceID><Channel>${escapeXml(channel)}</Channel>"
    )

    fun parsePositionInfo(xml: String): DlnaPositionInfo = DlnaPositionInfo(
        relTimeMs = parseDlnaTimeToMs(extractTagValue(xml, "RelTime")),
        trackDurationMs = parseDlnaTimeToMs(extractTagValue(xml, "TrackDuration")),
        trackUri = unescapeXml(extractTagValue(xml, "TrackURI").orEmpty())
    )

    fun parseTransportState(xml: String): DlnaTransportState =
        DlnaTransportState.fromRaw(extractTagValue(xml, "CurrentTransportState"))

    fun parseVolume(xml: String): Int? =
        extractTagValue(xml, "CurrentVolume")?.trim()?.toIntOrNull()?.coerceIn(0, 100)

    fun parseSoapFault(xml: String): String? {
        if (!xml.contains("Fault", ignoreCase = true)) return null
        return extractTagValue(xml, "errorDescription")
            ?: extractTagValue(xml, "faultstring")
    }

    fun parseSsdpHeaders(rawPacket: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        rawPacket.lineSequence().drop(1).forEach { line ->
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
            }
        }
        return out
    }

    fun parseDeviceDescription(locationUrl: String, xml: String): DlnaRendererDevice? {
        val baseUri = runCatching { URI(locationUrl) }.getOrNull() ?: return null
        val urlBaseRaw = extractTagValue(xml, "URLBase")?.trim()?.takeIf { it.isNotBlank() }
        val baseForResolve = urlBaseRaw?.let { runCatching { URI(it) }.getOrNull() } ?: baseUri

        val serviceBlocks = Regex("(?is)<service\\b[^>]*>(.*?)</service>").findAll(xml)
        var avTransportUrl: String? = null
        var renderingControlUrl: String? = null

        for (match in serviceBlocks) {
            val block = match.groupValues[1]
            val serviceType = extractTagValue(block, "serviceType").orEmpty()
            val controlUrl = extractTagValue(block, "controlURL").orEmpty().trim()
            if (controlUrl.isEmpty()) continue
            val resolved = resolveControlUrl(baseForResolve, controlUrl) ?: continue
            when {
                serviceType.contains("AVTransport", ignoreCase = true) && avTransportUrl == null ->
                    avTransportUrl = resolved
                serviceType.contains("RenderingControl", ignoreCase = true) && renderingControlUrl == null ->
                    renderingControlUrl = resolved
            }
        }

        if (avTransportUrl == null) return null
        val friendlyName = unescapeXml(extractTagValue(xml, "friendlyName").orEmpty())
            .ifBlank { baseUri.host ?: "DLNA Renderer" }
        val udn = unescapeXml(extractTagValue(xml, "UDN").orEmpty()).ifBlank { locationUrl }
        return DlnaRendererDevice(
            udn = udn,
            friendlyName = friendlyName,
            manufacturer = unescapeXml(extractTagValue(xml, "manufacturer").orEmpty()),
            modelName = unescapeXml(extractTagValue(xml, "modelName").orEmpty()),
            locationUrl = locationUrl,
            avTransportControlUrl = avTransportUrl,
            renderingControlUrl = renderingControlUrl
        )
    }

    private fun resolveControlUrl(base: URI, controlUrl: String): String? {
        return runCatching {
            val resolved = base.resolve(controlUrl)
            val scheme = resolved.scheme?.lowercase(Locale.US)
            if (scheme == "http" || scheme == "https") resolved.toString() else null
        }.getOrNull()
    }

    private fun extractTagValue(xml: String, tagName: String): String? {
        val pattern = Regex("(?is)<(?:[A-Za-z0-9_-]+:)?$tagName\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?$tagName>")
        return pattern.find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun wrapSoap(
        serviceType: String,
        action: String,
        innerBody: String
    ): DlnaSoapRequest {
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body>")
            append("<u:").append(action).append(" xmlns:u=\"").append(serviceType).append("\">")
            append(innerBody)
            append("</u:").append(action).append('>')
            append("</s:Body></s:Envelope>")
        }
        return DlnaSoapRequest(
            soapActionHeader = "\"$serviceType#$action\"",
            xmlBody = xml
        )
    }
}
