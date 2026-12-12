package com.danielsapps.suite1337.core.remote.onboarding

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin result of normalizing a user-typed bare IP, hostname, Windows UNC path,
 * or full URL for any supported network share or self-hosted server.
 */
data class NormalizedEndpoint(
    val rawInput: String,
    val normalizedUrl: String,
    val displayPreviewUrl: String,
    val scheme: String,
    val host: String,
    val port: Int?,
    val path: String = "",
    val smbShareName: String = "",
    val smbSubPath: String = "",
    val hadExplicitScheme: Boolean = false,
    val hadExplicitPort: Boolean = false,
    val isPrivateOrLocal: Boolean = false,
    val autoAppliedDefaultPort: Boolean = false,
    val warningOrError: String? = null
) {
    val isValid: Boolean
        get() = warningOrError == null && host.isNotBlank() && normalizedUrl.isNotBlank()
}

/**
 * Pure-Kotlin normalizer turning bare IPv4/IPv6 addresses, local hostnames (`KESTREL04`,
 * `nas.local`), Windows UNC paths (`\\192.168.47.182\Private`), or domain names into
 * canonical endpoints with service-appropriate schemes and default ports.
 */
object SmartEndpointNormalizer {

    private val NEXTCLOUD_SUFFIX_MARKERS = listOf(
        "/remote.php/",
        "/index.php/",
        "/ocs/",
        "/status.php"
    )

    val OPDS_FALLBACK_PATHS: List<String> = listOf(
        "/api/opds",
        "/opds",
        "/opds/v1.2/catalog"
    )

    private val LOCAL_TLD_SUFFIXES = listOf(
        ".local",
        ".lan",
        ".home",
        ".home.arpa",
        ".internal",
        ".arpa"
    )

    /**
     * Returns true for loopback, RFC 1918 IPv4, link-local, CGNAT, IPv6 ULA/link-local,
     * single-label LAN hostnames (e.g. `KESTREL04`), and `.local`/`.lan`/`.home`/`.internal` names.
     */
    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").lowercase(Locale.US)
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host == "0.0.0.0") return true
        if (LOCAL_TLD_SUFFIXES.any { host.endsWith(it) }) return true

        // Check IPv4
        val ipv4 = parseIpv4Octets(host)
        if (ipv4 != null) {
            val (a, b, _, _) = ipv4
            return a == 10 ||
                a == 127 ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 100 && b in 64..127)
        }

        // Check IPv6 literal
        if (':' in host) {
            return host.startsWith("fc") ||
                host.startsWith("fd") ||
                host.startsWith("fe8") ||
                host.startsWith("fe9") ||
                host.startsWith("fea") ||
                host.startsWith("feb") ||
                host == "::1"
        }

        // Single-label hostname like KESTREL04 or truenas
        if ('.' !in host) return true
        return false
    }

    /**
     * Candidate default ports for a service (primary port first). Used both for autofill
     * and by LAN `SCAN` socket sweeps.
     */
    fun defaultServicePorts(serviceId: RemoteServiceId): List<Int> = when (serviceId) {
        RemoteServiceId.SMB -> listOf(445)
        RemoteServiceId.SFTP -> listOf(22)
        RemoteServiceId.FTPS -> listOf(21, 990)
        RemoteServiceId.IMMICH -> listOf(2283)
        RemoteServiceId.JELLYFIN -> listOf(8096)
        RemoteServiceId.NAVIDROME -> listOf(4533)
        RemoteServiceId.AUDIOBOOKSHELF -> listOf(13378)
        RemoteServiceId.PAPERLESS_NGX -> listOf(8000)
        RemoteServiceId.OPDS -> listOf(5000, 25600, 8083)
        RemoteServiceId.IOPAINT -> listOf(8080)
        RemoteServiceId.COMFYUI -> listOf(8188)
        RemoteServiceId.SD_WEBUI_FORGE -> listOf(7860)
        RemoteServiceId.SELF_HOSTED_LLM -> listOf(11434)
        RemoteServiceId.FASTER_WHISPER -> listOf(8000)
        RemoteServiceId.SNAPOTTER -> listOf(8000)
        RemoteServiceId.S3 -> listOf(9000)
        RemoteServiceId.LISTENBRAINZ -> listOf(42010)
        RemoteServiceId.WEBDAV,
        RemoteServiceId.NEXTCLOUD,
        RemoteServiceId.GPODDER -> listOf(443, 80)
        RemoteServiceId.GOOGLE_DRIVE,
        RemoteServiceId.DROPBOX,
        RemoteServiceId.ONEDRIVE,
        RemoteServiceId.BOX,
        RemoteServiceId.OPENAI_COMPATIBLE,
        RemoteServiceId.GEMINI_CLOUD -> emptyList()
    }

    fun primaryDefaultPort(serviceId: RemoteServiceId): Int? = when (serviceId) {
        RemoteServiceId.WEBDAV,
        RemoteServiceId.NEXTCLOUD,
        RemoteServiceId.GPODDER -> null
        else -> defaultServicePorts(serviceId).firstOrNull()
    }

    /**
     * Normalizes a user-typed server input according to [serviceId] and [tier].
     *
     * When [tier] == 2, cleartext `http://` and `ftp://` schemes are rejected.
     */
    fun normalize(
        serviceId: RemoteServiceId,
        rawInput: String,
        tier: Int = 1,
        ftpsImplicitTls: Boolean = false,
        customPortOverride: Int? = null,
        listenBrainzBackend: String = "LISTENBRAINZ"
    ): NormalizedEndpoint {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return NormalizedEndpoint(
                rawInput = rawInput,
                normalizedUrl = "",
                displayPreviewUrl = "",
                scheme = "",
                host = "",
                port = null,
                warningOrError = "Address is blank."
            )
        }
        return when (serviceId) {
            RemoteServiceId.SMB -> normalizeSmb(trimmed, customPortOverride)
            RemoteServiceId.SFTP -> normalizeSftp(trimmed, customPortOverride)
            RemoteServiceId.FTPS -> normalizeFtps(trimmed, tier, ftpsImplicitTls, customPortOverride)
            RemoteServiceId.WEBDAV -> normalizeHttpLike(
                serviceId = serviceId,
                trimmed = trimmed,
                tier = tier,
                customPortOverride = customPortOverride,
                stripNextcloudSuffix = false,
                defaultTier1Port = null
            )
            RemoteServiceId.NEXTCLOUD -> normalizeHttpLike(
                serviceId = serviceId,
                trimmed = trimmed,
                tier = tier,
                customPortOverride = customPortOverride,
                stripNextcloudSuffix = true,
                defaultTier1Port = null
            )
            else -> {
                val defaultPort = if (serviceId == RemoteServiceId.LISTENBRAINZ &&
                    !listenBrainzBackend.equals("MALOJA", ignoreCase = true)
                ) {
                    null
                } else {
                    primaryDefaultPort(serviceId)
                }
                normalizeHttpLike(
                    serviceId = serviceId,
                    trimmed = trimmed,
                    tier = tier,
                    customPortOverride = customPortOverride,
                    stripNextcloudSuffix = false,
                    defaultTier1Port = defaultPort
                )
            }
        }
    }

    private fun normalizeSmb(raw: String, customPortOverride: Int?): NormalizedEndpoint {
        val hadExplicitScheme = "://" in raw
        val parsed = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.parseLooseSmbUrl(raw)
            ?: return invalid(raw, "Invalid SMB address.")
        if (parsed.scheme != "smb" && parsed.scheme != "cifs") {
            return invalid(raw, "SMB endpoint must use smb://host[:port].")
        }
        val host = parsed.host
        val explicitPort = parsed.port
        val finalPort = customPortOverride?.takeIf { it in 1..65535 } ?: explicitPort
        if (explicitPort != null && explicitPort !in 1..65535) {
            return invalid(raw, "Invalid SMB port: $explicitPort")
        }
        val rawSegments = parsed.decodedSegments
        val shareName = rawSegments.firstOrNull().orEmpty()
        val subPath = if (rawSegments.size > 1) rawSegments.drop(1).joinToString("/") else ""
        val hostPart = formatHostForUrl(host)
        val portPart = if (finalPort != null) ":$finalPort" else ""
        val encodedSegments = rawSegments.map {
            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.encodeSingleUriSegment(it)
        }.filter { it.isNotEmpty() }
        val pathPart = if (encodedSegments.isNotEmpty()) "/${encodedSegments.joinToString("/")}" else ""
        val normalizedUrl = "smb://$hostPart$portPart$pathPart"
        val preview = if (pathPart.isEmpty()) "smb://$hostPart$portPart/" else normalizedUrl
        return NormalizedEndpoint(
            rawInput = raw,
            normalizedUrl = normalizedUrl,
            displayPreviewUrl = preview,
            scheme = "smb",
            host = host.removeSurrounding("[", "]"),
            port = finalPort ?: 445,
            path = pathPart,
            smbShareName = shareName,
            smbSubPath = subPath,
            hadExplicitScheme = hadExplicitScheme,
            hadExplicitPort = explicitPort != null || customPortOverride != null,
            isPrivateOrLocal = isPrivateOrLocalHost(host),
            autoAppliedDefaultPort = explicitPort == null && customPortOverride == null
        )
    }

    private fun normalizeSftp(raw: String, customPortOverride: Int?): NormalizedEndpoint {
        val hadExplicitScheme = "://" in raw
        val cleaned = raw.trimEnd('/')
        val candidate = if (hadExplicitScheme) cleaned else "sftp://${wrapBareIpv6Authority(cleaned)}"
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return invalid(raw, "Invalid SFTP address.")
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "sftp") {
            return invalid(raw, "SFTP endpoint must use sftp://host[:port][/path].")
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: return invalid(raw, "SFTP host is missing.")
        val explicitPort = uri.port.takeIf { it != -1 }
        if (explicitPort != null && explicitPort !in 1..65535) {
            return invalid(raw, "Invalid SFTP port: $explicitPort")
        }
        val port = customPortOverride?.takeIf { it in 1..65535 } ?: explicitPort ?: 22
        val hostPart = formatHostForUrl(host)
        val path = uri.rawPath?.trimEnd('/').orEmpty()
        val normalized = "sftp://$hostPart:$port$path"
        return NormalizedEndpoint(
            rawInput = raw,
            normalizedUrl = normalized,
            displayPreviewUrl = normalized,
            scheme = "sftp",
            host = host.removeSurrounding("[", "]"),
            port = port,
            path = path,
            hadExplicitScheme = hadExplicitScheme,
            hadExplicitPort = explicitPort != null || customPortOverride != null,
            isPrivateOrLocal = isPrivateOrLocalHost(host),
            autoAppliedDefaultPort = explicitPort == null && customPortOverride == null
        )
    }

    private fun normalizeFtps(
        raw: String,
        tier: Int,
        ftpsImplicitTls: Boolean,
        customPortOverride: Int?
    ): NormalizedEndpoint {
        val hadExplicitScheme = "://" in raw
        val cleaned = raw.trimEnd('/')
        val candidate = if (hadExplicitScheme) cleaned else "ftps://${wrapBareIpv6Authority(cleaned)}"
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return invalid(raw, "Invalid FTP/FTPS address.")
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme !in setOf("ftp", "ftps")) {
            return invalid(raw, "FTP endpoint must use ftps:// or ftp://host[:port].")
        }
        if (tier == 2 && scheme != "ftps") {
            return invalid(
                raw,
                "Tier 2 Hosted FTP addresses must use ftps:// (cleartext ftp:// is allowed only on Tier 1 LAN/VPN)."
            )
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: return invalid(raw, "FTP/FTPS host is missing.")
        val explicitPort = uri.port.takeIf { it != -1 }
        if (explicitPort != null && explicitPort !in 1..65535) {
            return invalid(raw, "Invalid FTP port: $explicitPort")
        }
        val defaultPort = if (ftpsImplicitTls) 990 else 21
        val port = customPortOverride?.takeIf { it in 1..65535 } ?: explicitPort ?: defaultPort
        val hostPart = formatHostForUrl(host)
        val path = uri.rawPath?.trimEnd('/').orEmpty()
        val normalized = "$scheme://$hostPart:$port$path"
        return NormalizedEndpoint(
            rawInput = raw,
            normalizedUrl = normalized,
            displayPreviewUrl = normalized,
            scheme = scheme,
            host = host.removeSurrounding("[", "]"),
            port = port,
            path = path,
            hadExplicitScheme = hadExplicitScheme,
            hadExplicitPort = explicitPort != null || customPortOverride != null,
            isPrivateOrLocal = isPrivateOrLocalHost(host),
            autoAppliedDefaultPort = explicitPort == null && customPortOverride == null
        )
    }

    private fun normalizeHttpLike(
        serviceId: RemoteServiceId,
        trimmed: String,
        tier: Int,
        customPortOverride: Int?,
        stripNextcloudSuffix: Boolean,
        defaultTier1Port: Int?
    ): NormalizedEndpoint {
        val schemeFixed = when {
            trimmed.startsWith("davs://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("dav://", ignoreCase = true) -> "http://" + trimmed.substring(6)
            else -> trimmed
        }.trimEnd('/')

        val hadExplicitScheme = "://" in schemeFixed
        val probeForHost = if (hadExplicitScheme) {
            schemeFixed
        } else {
            "http://${wrapBareIpv6Authority(schemeFixed)}"
        }
        val parsed = runCatching { URI(probeForHost) }.getOrNull()
            ?: return invalid(trimmed, "Malformed URL.")
        val rawHost = parsed.host?.takeIf { it.isNotBlank() }
            ?: return invalid(trimmed, "URL host is missing.")
        val isLocal = isPrivateOrLocalHost(rawHost)

        val chosenScheme = if (hadExplicitScheme) {
            parsed.scheme?.lowercase(Locale.US).orEmpty()
        } else if (tier == 2 || !isLocal) {
            "https"
        } else {
            "http"
        }

        if (chosenScheme !in setOf("http", "https")) {
            return invalid(trimmed, "URL must start with http:// or https://")
        }
        if (tier == 2 && chosenScheme != "https") {
            return invalid(
                trimmed,
                "Tier 2 Hosted Web addresses must use https:// (cleartext http:// is allowed only on Tier 1 LAN/VPN)."
            )
        }

        val explicitPort = parsed.port.takeIf { it != -1 }
        if (explicitPort != null && explicitPort !in 1..65535) {
            return invalid(trimmed, "Invalid TCP port: $explicitPort")
        }

        var path = parsed.rawPath?.trimEnd('/').orEmpty()
        if (stripNextcloudSuffix) {
            path = stripNextcloudKnownSuffix(path)
        }

        val shouldApplyDefaultPort = customPortOverride == null &&
            explicitPort == null &&
            tier == 1 &&
            isLocal &&
            defaultTier1Port != null &&
            (!hadExplicitScheme || (chosenScheme == "http" && path.isEmpty()))

        val effectivePort = when {
            customPortOverride != null && customPortOverride in 1..65535 -> customPortOverride
            explicitPort != null -> explicitPort
            shouldApplyDefaultPort -> defaultTier1Port
            else -> null
        }

        val defaultPortForScheme = if (chosenScheme == "https") 443 else 80
        val portPart = when {
            effectivePort != null && (explicitPort != null || customPortOverride != null || effectivePort != defaultPortForScheme) ->
                ":$effectivePort"
            else -> ""
        }
        val hostPart = formatHostForUrl(rawHost)
        val normalized = "$chosenScheme://$hostPart$portPart$path"
        return NormalizedEndpoint(
            rawInput = trimmed,
            normalizedUrl = normalized,
            displayPreviewUrl = normalized,
            scheme = chosenScheme,
            host = rawHost.removeSurrounding("[", "]"),
            port = effectivePort,
            path = path,
            hadExplicitScheme = hadExplicitScheme,
            hadExplicitPort = explicitPort != null || customPortOverride != null,
            isPrivateOrLocal = isLocal,
            autoAppliedDefaultPort = shouldApplyDefaultPort
        )
    }

    /**
     * Builds a clean `smb://` configuration URL with optional port, starting share, and subpath.
     */
    fun buildSmbConfigUrl(
        rawHost: String,
        port: Int? = null,
        startingShare: String = "",
        subPath: String = ""
    ): String {
        val base = normalizeSmb(rawHost.trim(), port)
        if (!base.isValid) return ""
        val hostPart = formatHostForUrl(base.host)
        val effectivePort = port?.takeIf { it in 1..65535 }
            ?: if (base.hadExplicitPort) base.port else null
        val portPart = if (effectivePort != null && effectivePort != 445) ":$effectivePort" else ""
        val share = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.decodeSingleUriSegment(
            startingShare.trim().trim('/', '\\')
        ).ifBlank { base.smbShareName }
        val cleanSub = subPath.trim().trim('/', '\\').ifBlank { base.smbSubPath }
        return buildString {
            append("smb://").append(hostPart).append(portPart)
            if (share.isNotEmpty()) {
                append('/').append(
                    com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.encodeSingleUriSegment(share)
                )
                if (cleanSub.isNotEmpty()) {
                    val encodedSub = cleanSub.replace('\\', '/')
                        .split('/')
                        .map { com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.decodeSingleUriSegment(it).trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("/") {
                            com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver.encodeSingleUriSegment(it)
                        }
                    if (encodedSub.isNotEmpty()) {
                        append('/').append(encodedSub)
                    }
                }
            }
        }
    }

    /**
     * Resolves Nextcloud's WebDAV files root without asking the user to type `/remote.php/dav/files/...`.
     */
    fun resolveNextcloudWebDavUrl(rawServerRoot: String, username: String): String {
        val norm = normalize(RemoteServiceId.NEXTCLOUD, rawServerRoot, tier = 1)
        if (!norm.isValid || username.isBlank()) return ""
        val encodedUser = URLEncoder.encode(username.trim(), StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "${norm.normalizedUrl}/remote.php/dav/files/$encodedUser/"
    }

    /**
     * Returns candidate probe URLs for connection testing. When the user omitted a scheme for
     * WebDAV or Nextcloud on a LAN/local host, tries `https://` first then `http://`.
     * For OPDS without a path, appends `/api/opds`, `/opds`, and `/opds/v1.2/catalog` candidates.
     */
    fun candidateProbeUrls(
        serviceId: RemoteServiceId,
        rawInput: String,
        tier: Int = 1,
        customPortOverride: Int? = null
    ): List<String> {
        val norm = normalize(serviceId, rawInput, tier = tier, customPortOverride = customPortOverride)
        if (!norm.isValid) return emptyList()
        val hostPart = formatHostForUrl(norm.host)

        if (serviceId == RemoteServiceId.WEBDAV || serviceId == RemoteServiceId.NEXTCLOUD) {
            if (!norm.hadExplicitScheme && tier == 1 && norm.isPrivateOrLocal) {
                val portPart = if (norm.hadExplicitPort && norm.port != null) ":${norm.port}" else ""
                val httpsCandidate = "https://$hostPart$portPart${norm.path}"
                val httpCandidate = "http://$hostPart$portPart${norm.path}"
                return listOf(httpsCandidate, httpCandidate).distinct()
            }
            return listOf(norm.normalizedUrl)
        }

        if (serviceId == RemoteServiceId.OPDS && norm.path.isEmpty()) {
            val baseUrls = if (!norm.hadExplicitPort && tier == 1 && norm.isPrivateOrLocal) {
                defaultServicePorts(RemoteServiceId.OPDS).map { p -> "${norm.scheme}://$hostPart:$p" }
            } else {
                listOf(norm.normalizedUrl)
            }
            return buildList {
                baseUrls.forEach { base ->
                    add(base)
                    OPDS_FALLBACK_PATHS.forEach { suffix -> add("$base$suffix") }
                }
            }.distinct()
        }

        return listOf(norm.normalizedUrl)
    }

    /**
     * Extracts a concise human-readable host label from a raw input (stripping schemes, UNC slashes,
     * and paths) for live Display Name mirroring.
     */
    fun extractMirrorLabel(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        val withoutSlashes = trimmed
            .replace('\\', '/')
            .substringAfter("://", missingDelimiterValue = trimmed.replace('\\', '/'))
            .trimStart('/')
        val authority = withoutSlashes.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isBlank()) return ""
        val withoutUserInfo = authority.substringAfterLast('@')
        return if (withoutUserInfo.startsWith("[")) {
            withoutUserInfo.substringAfter('[').substringBefore(']')
        } else {
            val colonCount = withoutUserInfo.count { it == ':' }
            if (colonCount == 1) withoutUserInfo.substringBefore(':') else withoutUserInfo
        }.trim()
    }

    /**
     * Mirrors the typed/scanned host into Display Name in real time until the user manually edits
     * Display Name.
     */
    fun mirrorDisplayName(
        rawHostInput: String,
        currentDisplayName: String,
        lastAutoDisplayName: String,
        defaultFallbackName: String = ""
    ): Pair<String, String> {
        val nextAuto = extractMirrorLabel(rawHostInput)
        val userCustomized = currentDisplayName.isNotBlank() &&
            currentDisplayName != lastAutoDisplayName &&
            currentDisplayName != defaultFallbackName
        return if (userCustomized) {
            currentDisplayName to lastAutoDisplayName
        } else {
            nextAuto to nextAuto
        }
    }

    /**
     * Normalizes both tiers of a [RemoteServiceConfig] before persisting or probing.
     * Also extracts an SMB share/subpath if pasted as a Windows UNC path (`\\host\Share\Sub`).
     */
    fun normalizeConfig(config: RemoteServiceConfig): RemoteServiceConfig {
        val rawT1 = config.tier1LocalUrl.trim()
        val rawT2 = config.tier2HostedUrl.trim()
        val normT1 = if (rawT1.isNotEmpty()) {
            normalize(
                serviceId = config.serviceId,
                rawInput = rawT1,
                tier = 1,
                ftpsImplicitTls = config.ftpsImplicitTls,
                listenBrainzBackend = config.listenBrainzBackend
            )
        } else null
        val normT2 = if (rawT2.isNotEmpty()) {
            normalize(
                serviceId = config.serviceId,
                rawInput = rawT2,
                tier = 2,
                ftpsImplicitTls = config.ftpsImplicitTls,
                listenBrainzBackend = config.listenBrainzBackend
            )
        } else null

        val extractedShare = if (config.serviceId == RemoteServiceId.SMB) {
            normT1?.smbShareName?.takeIf { it.isNotBlank() }
                ?: normT2?.smbShareName?.takeIf { it.isNotBlank() }
                ?: config.domainOrShare.trim()
        } else {
            config.domainOrShare
        }

        val extractedRoot = if (config.serviceId == RemoteServiceId.SMB && config.remoteRootPath.isBlank()) {
            normT1?.smbSubPath?.takeIf { it.isNotBlank() }
                ?: normT2?.smbSubPath?.takeIf { it.isNotBlank() }
                ?: ""
        } else {
            config.remoteRootPath
        }

        return config.copy(
            tier1LocalUrl = normT1?.takeIf { it.isValid }?.normalizedUrl ?: rawT1,
            tier2HostedUrl = normT2?.takeIf { it.isValid }?.normalizedUrl ?: rawT2,
            domainOrShare = extractedShare,
            remoteRootPath = extractedRoot
        )
    }

    private fun stripNextcloudKnownSuffix(path: String): String {
        var clean = path.trimEnd('/')
        for (marker in NEXTCLOUD_SUFFIX_MARKERS) {
            val idx = clean.indexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                clean = clean.substring(0, idx).trimEnd('/')
                break
            }
        }
        return clean
    }

    private fun formatHostForUrl(host: String): String {
        val bare = host.removeSurrounding("[", "]")
        return if (':' in bare) "[$bare]" else bare
    }

    private fun wrapBareIpv6Authority(raw: String): String {
        if (raw.startsWith("[")) return raw
        val authority = raw.substringBefore('/').substringBefore('?').substringBefore('#')
        val rest = raw.substring(authority.length)
        val colonCount = authority.count { it == ':' }
        return if (colonCount >= 2) "[$authority]$rest" else raw
    }

    private fun parseIpv4Octets(host: String): List<Int>? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { p ->
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
            p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        }
        return octets
    }

    private fun invalid(raw: String, message: String): NormalizedEndpoint = NormalizedEndpoint(
        rawInput = raw,
        normalizedUrl = "",
        displayPreviewUrl = "",
        scheme = "",
        host = "",
        port = null,
        warningOrError = message
    )
}
