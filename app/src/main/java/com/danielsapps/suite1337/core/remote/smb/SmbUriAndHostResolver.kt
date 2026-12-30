package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.discovery.NetBiosNodeStatusCodec
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ParsedSmbAuthorityAndPath(
    val scheme: String,
    val host: String,
    val port: Int?,
    val decodedSegments: List<String>
)

data class ResolvedSmbShareTarget(
    val shareName: String,
    val diskShareRelativePath: String,
    val virtualSubPath: String
)

data class CanonicalSmbLocation(
    val canonicalServerIdOrHost: String,
    val shareNameLower: String,
    val shareNameRaw: String,
    val decodedRelPath: String
) {
    val diskShareBackslashPath: String
        get() = SmbUriAndHostResolver.formatShareRelativeBackslashPath(
            decodedRelPath.replace('\\', '/').split('/')
        )

    fun isSameShareAs(other: CanonicalSmbLocation): Boolean =
        shareNameLower.isNotEmpty() &&
            shareNameLower == other.shareNameLower &&
            canonicalServerIdOrHost.equals(other.canonicalServerIdOrHost, ignoreCase = true)
}

/**
 * Pure-JVM helpers for sanitizing NDR UTF-16LE / persisted `%00` null terminators,
 * single-decoding/single-encoding SMB URI segments without throwing `URISyntaxException`
 * on spaces or symbols (`1337 Suite`, `Release APK`, `&`, `#`, `[`, `]`), and resolving
 * starting-share de-duplicated `DiskShare` backslash paths.
 */
object SmbUriAndHostResolver {

    private val PERCENT_NULL_REGEX = Regex("(?i)%00")

    fun sanitizeNdrString(raw: String): String =
        raw.substringBefore('\u0000').trim()

    fun stripNullsAndPercentZero(raw: String): String =
        raw.replace(PERCENT_NULL_REGEX, "")
            .substringBefore('\u0000')
            .trim()

    /**
     * Strips `smb://`, `cifs://`, `http(s)://`, `sftp://`, `ftps://`, `\\` UNC prefixes, userinfo,
     * ports, paths, and trailing slashes, returning a bare unbracketed hostname or IP literal.
     */
    fun extractCleanHost(rawHostOrUrl: String): String {
        val cleaned = stripNullsAndPercentZero(rawHostOrUrl)
        if (cleaned.isEmpty()) return ""
        val parsed = parseLooseSmbUrl(cleaned) ?: return ""
        return sanitizeNdrString(parsed.host)
            .removeSurrounding("[", "]")
            .trim()
            .trim('/', '\\')
    }

    /**
     * Extracts a normalized POSIX virtual path from either an already-virtual Explorer path
     * (`/Everything/Subfolder`) or a full SMB/UNC URI (`smb://192.168.47.182/Everything/Subfolder`,
     * `\\192.168.47.182\Everything\Subfolder`).
     */
    fun extractVirtualPathFromSmbInput(rawPathOrUri: String): String {
        val cleaned = rawPathOrUri.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "").trim()
        if (cleaned.isEmpty()) return "/"
        if (cleaned.startsWith("smb://", ignoreCase = true) ||
            cleaned.startsWith("cifs://", ignoreCase = true) ||
            cleaned.startsWith("\\\\")
        ) {
            val parsed = parseLooseSmbUrl(cleaned) ?: return "/"
            return if (parsed.decodedSegments.isEmpty()) {
                "/"
            } else {
                "/" + parsed.decodedSegments.joinToString("/")
            }
        }
        return sanitizePersistedPath(cleaned)
    }

    /**
     * Cleans persisted Explorer tab/bookmark paths containing stray `\u0000` or `%00`
     * sequences from older NDR `NetrShareEnum` responses while keeping separators intact.
     */
    fun sanitizePersistedPath(raw: String): String {
        if (raw.isEmpty()) return ""
        val withoutPercentNull = raw.replace(PERCENT_NULL_REGEX, "")
        val slashFixed = withoutPercentNull.replace('\\', '/')
        val isAbsolute = slashFixed.startsWith("/")
        val cleanSegments = slashFixed
            .split('/')
            .map { seg -> seg.replace("\u0000", "").trim() }
            .filter { it.isNotEmpty() }
        if (cleanSegments.isEmpty()) {
            return if (isAbsolute) "/" else ""
        }
        val joined = cleanSegments.joinToString("/")
        return when {
            isAbsolute -> "/$joined"
            else -> joined
        }
    }

    /**
     * Percent-decodes valid UTF-8 `%XX` sequences in a single URI path segment exactly once,
     * preserving literal `+`, spaces, `&`, `#`, `[`, and `]`.
     */
    fun decodeSingleUriSegment(rawSegment: String): String {
        val cleaned = rawSegment.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "")
        if ('%' !in cleaned) return cleaned
        val out = ByteArrayOutputStream(cleaned.length)
        var i = 0
        while (i < cleaned.length) {
            val ch = cleaned[i]
            if (ch == '%' && i + 2 < cleaned.length) {
                val hi = cleaned[i + 1].digitToIntOrNull(16)
                val lo = cleaned[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    val value = (hi shl 4) or lo
                    if (value != 0) {
                        out.write(value)
                    }
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i++
        }
        return out.toString(StandardCharsets.UTF_8.name())
            .substringBefore('\u0000')
    }

    /**
     * Percent-encodes a single already-decoded URI path segment for safe RFC-3986 URIs.
     * Calling `encodeSingleUriSegment(decodeSingleUriSegment(x))` never double-encodes `%20`.
     */
    fun encodeSingleUriSegment(decodedSegment: String): String {
        val cleaned = sanitizeNdrString(decodedSegment)
        if (cleaned.isEmpty()) return ""
        return URLEncoder.encode(cleaned, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
    }

    /**
     * Parses `smb://`, `cifs://`, UNC `\\host\share\...`, or bare `host/share/...` inputs
     * without passing unencoded spaces or symbols (`&`, `#`, `[`, `]`) to `java.net.URI`.
     */
    fun parseLooseSmbUrl(rawInput: String): ParsedSmbAuthorityAndPath? {
        val trimmed = rawInput.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "").trim()
        if (trimmed.isEmpty()) return null
        val slashFixed = trimmed.replace('\\', '/')
        val schemeSep = slashFixed.indexOf("://")
        val scheme: String
        val afterScheme: String
        if (schemeSep > 0) {
            scheme = slashFixed.substring(0, schemeSep).lowercase(Locale.US)
            afterScheme = slashFixed.substring(schemeSep + 3)
        } else {
            scheme = "smb"
            afterScheme = slashFixed.trimStart('/')
        }
        if (afterScheme.isEmpty()) return null

        val pathStart = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val rawAuthority = if (pathStart >= 0) afterScheme.substring(0, pathStart) else afterScheme
        val rawPathAndQuery = if (pathStart >= 0) afterScheme.substring(pathStart) else ""
        val rawPath = if (rawPathAndQuery.startsWith("/")) {
            rawPathAndQuery
        } else {
            ""
        }

        val authorityNoUser = rawAuthority.substringAfterLast('@').trim()
        if (authorityNoUser.isEmpty()) return null

        val host: String
        val port: Int?
        if (authorityNoUser.startsWith("[")) {
            val closeIdx = authorityNoUser.indexOf(']')
            if (closeIdx <= 1) return null
            host = sanitizeNdrString(authorityNoUser.substring(1, closeIdx))
            val remainder = authorityNoUser.substring(closeIdx + 1)
            port = if (remainder.startsWith(":")) {
                remainder.substring(1).toIntOrNull()?.takeIf { it in 1..65535 }
            } else {
                null
            }
        } else {
            val lastColon = authorityNoUser.lastIndexOf(':')
            if (lastColon > 0 && authorityNoUser.indexOf(':') == lastColon) {
                val portCandidate = authorityNoUser.substring(lastColon + 1)
                val parsedPort = portCandidate.toIntOrNull()
                if (parsedPort != null && parsedPort in 1..65535) {
                    host = sanitizeNdrString(authorityNoUser.substring(0, lastColon))
                    port = parsedPort
                } else {
                    host = sanitizeNdrString(authorityNoUser)
                    port = null
                }
            } else {
                host = sanitizeNdrString(authorityNoUser)
                port = null
            }
        }
        if (host.isEmpty()) return null

        val segments = rawPath.split('/')
            .map { decodeSingleUriSegment(it).trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }

        return ParsedSmbAuthorityAndPath(
            scheme = scheme,
            host = host,
            port = port,
            decodedSegments = segments
        )
    }

    /**
     * Resolves a virtual Explorer path against [rootSpec]:
     * - For whole-server roots (`smb://host/`), first segment is the share name.
     * - For starting-share configs (`ShareA`), de-duplicates a leading `ShareA` segment so
     *   `/ShareA` opens `DiskShare("ShareA").list("")` instead of `DiskShare("ShareA").list("ShareA")`.
     * - Formats nested `diskShareRelativePath` strictly with `\` backslashes and no leading or trailing slash.
     */
    fun resolveShareTarget(
        rootSpec: SmbEndpointSpec,
        rawVirtualPath: String
    ): ResolvedSmbShareTarget {
        val cleaned = extractVirtualPathFromSmbInput(rawVirtualPath)
        val rawSegments = cleaned
            .split('/')
            .map { decodeSingleUriSegment(it).trim() }
            .filter { it.isNotEmpty() && it != "." }
        for (seg in rawSegments) {
            require(seg != "..") { "Path traversal is not permitted: $rawVirtualPath" }
        }

        if (rootSpec.isWholeServerRoot) {
            if (rawSegments.isEmpty()) {
                return ResolvedSmbShareTarget(
                    shareName = "",
                    diskShareRelativePath = "",
                    virtualSubPath = "/"
                )
            }
            val shareName = sanitizeNdrString(rawSegments.first())
            val childSegments = rawSegments.drop(1).map(::sanitizeNdrString).filter { it.isNotEmpty() }
            return ResolvedSmbShareTarget(
                shareName = shareName,
                diskShareRelativePath = childSegments.joinToString("\\"),
                virtualSubPath = if (childSegments.isEmpty()) "/" else "/" + childSegments.joinToString("/")
            )
        }

        val shareName = sanitizeNdrString(rootSpec.shareName)
        val dedupedVirtualSegments = if (
            rawSegments.firstOrNull()?.equals(shareName, ignoreCase = true) == true
        ) {
            rawSegments.drop(1)
        } else {
            rawSegments
        }.map(::sanitizeNdrString).filter { it.isNotEmpty() }

        val rootSubSegments = rootSpec.rootSubPath
            .replace('\\', '/')
            .split('/')
            .map { sanitizeNdrString(decodeSingleUriSegment(it)) }
            .filter { it.isNotEmpty() && it != "." && it != ".." }

        val combinedSegments = when {
            rootSubSegments.isEmpty() -> dedupedVirtualSegments
            dedupedVirtualSegments.size >= rootSubSegments.size &&
                dedupedVirtualSegments.take(rootSubSegments.size)
                    .zip(rootSubSegments)
                    .all { (a, b) -> a.equals(b, ignoreCase = true) } -> dedupedVirtualSegments
            else -> rootSubSegments + dedupedVirtualSegments
        }

        val virtualSubPath = if (dedupedVirtualSegments.isEmpty()) {
            "/"
        } else {
            "/" + dedupedVirtualSegments.joinToString("/")
        }

        return ResolvedSmbShareTarget(
            shareName = shareName,
            diskShareRelativePath = combinedSegments.joinToString("\\"),
            virtualSubPath = virtualSubPath
        )
    }

    fun formatShareRelativeBackslashPath(segments: List<String>): String =
        segments.map { sanitizeNdrString(it).trim('/', '\\') }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("\\")

    /**
     * Resolves any SMB URI (`smb://<serverId>/...`, `smb://<displayName>/...`, `smb://<ip>/...`,
     * UNC `\\host\share\...`, or compact `(parentUri, name)` pair) to a canonical
     * `(canonicalServerIdOrHost, shareNameLower, decodedRelPath)` triple.
     */
    fun resolveCanonicalSmbLocation(
        uriOrParentPath: String,
        entryName: String? = null,
        fallbackServerIdOrHost: String? = null,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
        extraProfiles: List<SavedRemoteServerProfile> = emptyList(),
        activeMountIds: Set<String> = emptySet()
    ): CanonicalSmbLocation? {
        val trimmedParent = uriOrParentPath.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "").trim()
        val combined = when {
            entryName.isNullOrBlank() -> trimmedParent
            trimmedParent.isEmpty() -> entryName.trim()
            else -> "${trimmedParent.trimEnd('/', '\\')}/${entryName.trimStart('/', '\\')}"
        }
        val parsed = if (combined.startsWith("smb://", ignoreCase = true) ||
            combined.startsWith("cifs://", ignoreCase = true) ||
            combined.startsWith("\\\\")
        ) {
            parseLooseSmbUrl(combined)
        } else {
            val host = fallbackServerIdOrHost?.trim().orEmpty()
            if (host.isEmpty()) return null
            val segs = combined.replace('\\', '/')
                .split('/')
                .map { decodeSingleUriSegment(it).trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
            ParsedSmbAuthorityAndPath("smb", host, null, segs)
        } ?: return null

        val rawAuthority = parsed.host
        val canonicalServer = SmbServerAuthorityMatcher.resolveCanonicalMountId(
            rawAuthorityOrMountId = rawAuthority,
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles,
            activeMountIds = activeMountIds,
            preferredService = RemoteServiceId.SMB
        ) ?: SmbNetBiosHostResolver.lookupCachedAlias(rawAuthority)
            ?.lowercase(Locale.ROOT)
            ?: extractCleanHost(rawAuthority).lowercase(Locale.ROOT)

        val shareRaw = parsed.decodedSegments.firstOrNull()?.let(::sanitizeNdrString).orEmpty()
        val relSegs = parsed.decodedSegments.drop(1).map(::sanitizeNdrString).filter { it.isNotEmpty() }
        return CanonicalSmbLocation(
            canonicalServerIdOrHost = canonicalServer.lowercase(Locale.ROOT),
            shareNameLower = shareRaw.lowercase(Locale.ROOT),
            shareNameRaw = shareRaw,
            decodedRelPath = relSegs.joinToString("/")
        )
    }
}

/**
 * Matches an SMB/remote URI authority (canonical `mountId`, extra `profileId`, case-insensitive
 * `displayLabel`, Tier 1 LAN host/IP, Tier 2 host, or cached NetBIOS alias) back to its canonical
 * `MountRegistry` mount ID so remote tabs never drop credentials or fall back to local storage.
 */
object SmbServerAuthorityMatcher {

    private data class CandidateAccount(
        val mountId: String,
        val profileId: String?,
        val config: RemoteServiceConfig
    )

    fun resolveCanonicalMountId(
        rawAuthorityOrMountId: String,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>,
        activeMountIds: Set<String> = emptySet(),
        preferredService: RemoteServiceId? = null
    ): String? {
        val unbadged = RemoteCanonicalIdentity.stripProtocolBadgePrefix(
            SmbUriAndHostResolver.decodeSingleUriSegment(rawAuthorityOrMountId)
        )
        val clean = SmbUriAndHostResolver.extractCleanHost(unbadged)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(unbadged) }
        if (clean.isEmpty()) return null

        // 1. Virtual protocol roots
        if (VirtualProtocolRoots.isVirtualMountId(clean)) return clean

        // 2. Exact match in active mount IDs or known primary/extra mount IDs
        if (clean in activeMountIds) return clean
        val exactPrimary = RemoteServiceId.entries
            .filter { it.supportsExplorerMount }
            .firstOrNull { VirtualProtocolRoots.primaryMountIdFor(it).equals(clean, ignoreCase = true) }
        if (exactPrimary != null) {
            return VirtualProtocolRoots.primaryMountIdFor(exactPrimary)
        }
        val exactExtraMount = extraProfiles.firstOrNull { profile ->
            RemoteStorageCoordinator.extraMountIdFor(profile.config.serviceId, profile.profileId)
                .equals(clean, ignoreCase = true)
        }
        if (exactExtraMount != null) {
            return RemoteStorageCoordinator.extraMountIdFor(exactExtraMount.config.serviceId, exactExtraMount.profileId)
        }

        // 3. Exact extra profileId match
        val exactProfileId = extraProfiles.firstOrNull { it.profileId.equals(clean, ignoreCase = true) }
        if (exactProfileId != null) {
            return RemoteStorageCoordinator.extraMountIdFor(exactProfileId.config.serviceId, exactProfileId.profileId)
        }

        // 4. Match across configured displayLabel, Tier 1 host/IP, Tier 2 host, and NetBIOS cache aliases
        val allCandidates = buildList {
            primaryConfigs.values.forEach { cfg ->
                if (cfg.serviceId.supportsExplorerMount && (cfg.isEnabled || cfg.hasAnyEndpoint)) {
                    add(CandidateAccount(VirtualProtocolRoots.primaryMountIdFor(cfg.serviceId), null, cfg))
                }
            }
            extraProfiles.forEach { profile ->
                val cfg = profile.config
                if (cfg.serviceId.supportsExplorerMount && (cfg.isEnabled || cfg.hasAnyEndpoint)) {
                    add(
                        CandidateAccount(
                            RemoteStorageCoordinator.extraMountIdFor(cfg.serviceId, profile.profileId),
                            profile.profileId,
                            cfg
                        )
                    )
                }
            }
        }
        val ordered = if (preferredService != null) {
            allCandidates.filter { it.config.serviceId == preferredService } +
                allCandidates.filter { it.config.serviceId != preferredService }
        } else {
            allCandidates
        }

        val netBiosAliasTarget = SmbNetBiosHostResolver.lookupCachedAlias(clean)
        val matched = ordered.firstOrNull { candidate ->
            matchesConfig(candidate.config, clean) ||
                (netBiosAliasTarget != null && matchesConfig(candidate.config, netBiosAliasTarget))
        }
        return matched?.mountId
    }

    private fun matchesConfig(config: RemoteServiceConfig, needle: String): Boolean {
        val label = SmbUriAndHostResolver.sanitizeNdrString(config.displayLabel)
        if (label.isNotEmpty() && label.equals(needle, ignoreCase = true)) return true
        val t1Host = extractLooseHost(config.tier1LocalUrl)
        if (t1Host.isNotEmpty() && t1Host.equals(needle, ignoreCase = true)) return true
        val t2Host = extractLooseHost(config.tier2HostedUrl)
        if (t2Host.isNotEmpty() && t2Host.equals(needle, ignoreCase = true)) return true
        return false
    }

    private fun extractLooseHost(rawUrl: String): String {
        val trimmed = SmbUriAndHostResolver.sanitizeNdrString(rawUrl)
        if (trimmed.isEmpty()) return ""
        return SmbUriAndHostResolver.extractCleanHost(trimmed)
            .ifBlank { SmartEndpointNormalizer.extractMirrorLabel(trimmed) }
    }
}

/**
 * Resolves bare NetBIOS hostnames (e.g. `KESTREL04` discovered via LAN `SCAN`) to IPv4 addresses
 * when standard Android DNS fails, backed by an in-memory discovery cache and RFC 1002 UDP `:137`
 * broadcast Name Query fallback.
 */
object SmbNetBiosHostResolver {

    private const val NETBIOS_QUERY_TIMEOUT_MS = 450
    private val discoveredByHostname = ConcurrentHashMap<String, String>()
    private val hostnameByIp = ConcurrentHashMap<String, String>()

    val dnsLookupCount = AtomicInteger(0)
    val netBiosLookupCount = AtomicInteger(0)

    fun resetLookupCountersForTest() {
        dnsLookupCount.set(0)
        netBiosLookupCount.set(0)
    }

    /**
     * Parses numeric IPv4 or IPv6 literals directly into raw bytes and constructs an [InetAddress]
     * via the 2-arg [InetAddress.getByAddress] overload (`host` pre-populated), performing **0**
     * forward DNS, reverse-DNS (`PTR`), or NetBIOS UDP `:137` lookups.
     */
    fun parseNumericInetAddressOrNull(rawHost: String): InetAddress? {
        val stripped = rawHost.trim()
            .removeSurrounding("[", "]")
            .substringBefore('%')
            .trim()
        if (stripped.isEmpty()) return null
        parseIpv4BytesOrNull(stripped)?.let { bytes ->
            return InetAddress.getByAddress(stripped, bytes)
        }
        if (':' in stripped) {
            parseIpv6BytesOrNull(stripped)?.let { bytes ->
                return InetAddress.getByAddress(stripped, bytes)
            }
        }
        return null
    }

    /**
     * Returns a zero-DNS [InetAddress] for numeric IPv4/IPv6 literals, falling back to DNS
     * only for non-numeric hostnames.
     */
    fun resolveInetAddressFast(rawHost: String): InetAddress {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(rawHost)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(rawHost) }
            .removeSurrounding("[", "]")
            .trim()
        parseNumericInetAddressOrNull(cleanHost)?.let { return it }
        dnsLookupCount.incrementAndGet()
        return InetAddress.getByName(cleanHost)
    }

    private fun parseIpv4BytesOrNull(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            val v = part.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    private fun parseIpv6BytesOrNull(host: String): ByteArray? {
        val candidate = host.trim()
        if (candidate.isEmpty() || candidate.contains("...")) return null
        val doubleColonIdx = candidate.indexOf("::")
        if (doubleColonIdx >= 0 && candidate.indexOf("::", doubleColonIdx + 2) >= 0) return null

        val hasTrailingIpv4 = '.' in candidate
        val working: String
        val trailingIpv4: ByteArray?
        if (hasTrailingIpv4) {
            val lastColon = candidate.lastIndexOf(':')
            if (lastColon < 0) return null
            trailingIpv4 = parseIpv4BytesOrNull(candidate.substring(lastColon + 1)) ?: return null
            working = candidate.substring(0, lastColon + 1) + "0:0"
        } else {
            trailingIpv4 = null
            working = candidate
        }

        val leftGroups: List<String>
        val rightGroups: List<String>
        if (doubleColonIdx >= 0) {
            val leftPart = working.substringBefore("::")
            val rightPart = working.substringAfter("::")
            leftGroups = if (leftPart.isEmpty()) emptyList() else leftPart.split(':')
            rightGroups = if (rightPart.isEmpty()) emptyList() else rightPart.split(':')
            if (leftGroups.size + rightGroups.size >= 8) return null
        } else {
            leftGroups = working.split(':')
            rightGroups = emptyList()
            if (leftGroups.size != 8) return null
        }

        val out = ByteArray(16)
        var outIndex = 0
        fun writeGroup(group: String): Boolean {
            if (group.isEmpty() || group.length > 4) return false
            val v = group.toIntOrNull(16) ?: return false
            if (v !in 0..0xFFFF) return false
            out[outIndex++] = (v ushr 8).toByte()
            out[outIndex++] = (v and 0xFF).toByte()
            return true
        }

        for (g in leftGroups) {
            if (!writeGroup(g)) return null
        }
        val missingGroups = 8 - leftGroups.size - rightGroups.size
        outIndex += missingGroups * 2
        for (g in rightGroups) {
            if (!writeGroup(g)) return null
        }
        if (trailingIpv4 != null) {
            System.arraycopy(trailingIpv4, 0, out, 12, 4)
        }
        return out
    }

    fun recordDiscoveredHost(hostname: String, ipAddress: String) {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(hostname)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(hostname) }
        val cleanIp = SmbUriAndHostResolver.extractCleanHost(ipAddress)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(ipAddress) }
        if (cleanHost.isEmpty() || cleanIp.isEmpty()) return
        if (cleanHost.equals(cleanIp, ignoreCase = true)) return
        if (isIpv4Literal(cleanIp)) {
            discoveredByHostname[cleanHost.lowercase(Locale.US)] = cleanIp
            hostnameByIp[cleanIp] = cleanHost
        }
    }

    fun lookupCachedAlias(hostOrIp: String): String? {
        val clean = SmbUriAndHostResolver.extractCleanHost(hostOrIp)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(hostOrIp) }
        if (clean.isEmpty()) return null
        return discoveredByHostname[clean.lowercase(Locale.US)]
            ?: hostnameByIp[clean]
    }

    fun clearCacheForTesting() {
        discoveredByHostname.clear()
        hostnameByIp.clear()
    }

    fun isIpv4Literal(host: String): Boolean = parseIpv4BytesOrNull(host.trim()) != null

    fun isIpv6Literal(host: String): Boolean =
        ':' in host && parseIpv6BytesOrNull(host.trim().removeSurrounding("[", "]").substringBefore('%')) != null

    fun isBareNetBiosCandidate(host: String): Boolean {
        val clean = SmbUriAndHostResolver.extractCleanHost(host)
        if (clean.isEmpty() || isIpv4Literal(clean) || isIpv6Literal(clean)) return false
        return '.' !in clean || clean.endsWith(".local", ignoreCase = true)
    }

    suspend fun resolveConnectHostAsync(
        host: String,
        fallbackConfigs: List<RemoteServiceConfig> = emptyList(),
        dnsLookup: (String) -> String? = ::defaultDnsLookup,
        netBiosBroadcastLookup: (String) -> String? = ::defaultNetBiosBroadcastQuery
    ): String = withContext(Dispatchers.IO) {
        resolveConnectHost(host, fallbackConfigs, dnsLookup, netBiosBroadcastLookup)
    }

    fun resolveConnectHost(
        host: String,
        fallbackConfigs: List<RemoteServiceConfig> = emptyList(),
        dnsLookup: (String) -> String? = ::defaultDnsLookup,
        netBiosBroadcastLookup: (String) -> String? = ::defaultNetBiosBroadcastQuery
    ): String {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(host)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(host) }
        if (cleanHost.isEmpty()) return cleanHost
        // Fast-path numeric IPv4/IPv6 literals with 0 DNS and 0 NetBIOS lookups.
        if (parseNumericInetAddressOrNull(cleanHost) != null) return cleanHost

        // 1. Standard DNS resolution
        dnsLookupCount.incrementAndGet()
        val dnsIp = runCatching { dnsLookup(cleanHost) }.getOrNull()
        if (!dnsIp.isNullOrBlank()) {
            return cleanHost
        }

        // 2. Cached LAN / NetBIOS discovery IP
        discoveredByHostname[cleanHost.lowercase(Locale.US)]?.let { return it }

        // 3. Saved ServerConfig displayLabel -> Tier 1 IPv4 fallback
        fallbackConfigs.forEach { cfg ->
            if (cfg.displayLabel.trim().equals(cleanHost, ignoreCase = true)) {
                val cfgHost = SmbUriAndHostResolver.extractCleanHost(cfg.tier1LocalUrl)
                if (isIpv4Literal(cfgHost)) {
                    recordDiscoveredHost(cleanHost, cfgHost)
                    return cfgHost
                }
            }
        }

        // 4. Broadcast NetBIOS Name Query (UDP :137) for bare LAN hostnames
        if (isBareNetBiosCandidate(cleanHost)) {
            val nbName = cleanHost.substringBefore('.')
            netBiosLookupCount.incrementAndGet()
            val resolvedIp = runCatching { netBiosBroadcastLookup(nbName) }.getOrNull()
            if (!resolvedIp.isNullOrBlank() && isIpv4Literal(resolvedIp)) {
                recordDiscoveredHost(cleanHost, resolvedIp)
                return resolvedIp
            }
        }

        return cleanHost
    }

    private fun defaultDnsLookup(host: String): String? =
        InetAddress.getByName(host).hostAddress

    private fun defaultNetBiosBroadcastQuery(netBiosName: String): String? {
        val targets = linkedSetOf("255.255.255.255")
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                iface.interfaceAddresses.forEach { ia ->
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address && !bcast.isLoopbackAddress) {
                        bcast.hostAddress?.let { targets += it }
                    } else {
                        val addr = ia.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val parts = addr.hostAddress?.split('.')
                            if (parts?.size == 4) {
                                targets += "${parts[0]}.${parts[1]}.${parts[2]}.255"
                            }
                        }
                    }
                }
            }
        }

        val txId = (netBiosName.hashCode() and 0x7FFF) xor 0x1338
        val packetBytes = NetBiosNodeStatusCodec.buildNameQueryPacket(
            netBiosName = netBiosName,
            transactionId = txId
        )
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = NETBIOS_QUERY_TIMEOUT_MS
            for (targetIp in targets) {
                runCatching {
                    val addr = InetAddress.getByName(targetIp)
                    socket.send(
                        DatagramPacket(
                            packetBytes,
                            packetBytes.size,
                            addr,
                            NetBiosNodeStatusCodec.NETBIOS_NS_PORT
                        )
                    )
                }
            }
            val recvBuf = ByteArray(512)
            val deadlineNs = System.nanoTime() + NETBIOS_QUERY_TIMEOUT_MS * 1_000_000L
            while (System.nanoTime() < deadlineNs) {
                val resp = DatagramPacket(recvBuf, recvBuf.size)
                try {
                    socket.receive(resp)
                    val ip = NetBiosNodeStatusCodec.parseNameQueryIpv4(
                        resp.data.copyOf(resp.length),
                        expectedTransactionId = txId
                    )
                    if (!ip.isNullOrBlank()) return ip
                } catch (_: Throwable) {
                    break
                }
            }
        }
        return null
    }
}
