package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.util.Locale

data class CanonicalRemoteUriResult(
    val canonicalUri: String,
    val canonicalMountId: String,
    val providerType: ExplorerProviderType,
    val normalizedVirtualPath: String,
    val canonicalServerSegment: String
)

/**
 * Single source of truth for canonicalizing remote server identities, URIs, and mirrored
 * `<ThumbRoot>/<Protocol>/<Server>/<Share>/<Folder>/` directory segments across Explorer,
 * Gallery, `ExplorerThumbnailCoilFetcher`, `ThumbnailLocationQueueCoordinator`,
 * `MirroredThumbDbStore`, and `MirroredHashListStore`.
 *
 * Strictly forbids UI protocol badges (e.g., `"SMB • KESTREL04"`) from ever entering URIs,
 * mount IDs, server segments, or filesystem directory names.
 */
object RemoteCanonicalIdentity {

    private val PROTOCOL_BADGE_PREFIX_REGEX = Regex(
        "^(?i)(smb|cifs|sftp|ftps|ftp|webdav|nextcloud|google\\s*drive|gdrive|dropbox|onedrive|box|cloud|s3|lan)\\s*[•·\\-|:]\\s*"
    )

    private val KNOWN_PRIMARY_MOUNT_IDS = setOf(
        "smb_primary",
        "sftp_primary",
        "ftps_primary",
        "webdav_primary",
        "nextcloud_primary",
        "gdrive_primary",
        "dropbox_primary",
        "onedrive_primary",
        "box_primary",
        "s3_primary"
    )

    fun hasProtocolBadgePrefix(raw: String): Boolean =
        PROTOCOL_BADGE_PREFIX_REGEX.containsMatchIn(
            SmbUriAndHostResolver.stripNullsAndPercentZero(raw)
        )

    /**
     * Repeatedly strips any leading UI protocol badge prefix (`"SMB • "`, `"SFTP - "`, `"SMB · "`,
     * `"LAN: "`, etc.) and any stray NDR null terminators.
     */
    fun stripProtocolBadgePrefix(raw: String): String {
        var cur = SmbUriAndHostResolver.stripNullsAndPercentZero(raw)
        var iterations = 0
        while (iterations < 4) {
            val stripped = PROTOCOL_BADGE_PREFIX_REGEX.replaceFirst(cur, "").trim()
            if (stripped == cur) break
            cur = stripped
            iterations++
        }
        return cur
    }

    /**
     * Returns `true` when [candidate] looks like an internal mount ID (`smb_primary`,
     * `smb_extra_<uuid>`, etc.) rather than an SMB share name.
     */
    fun isLikelyMountIdNotShare(candidate: String, mountId: String = ""): Boolean {
        val clean = stripProtocolBadgePrefix(candidate).trim()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.ROOT)
        if (mountId.isNotBlank() && lower == mountId.trim().lowercase(Locale.ROOT)) return true
        if (lower in KNOWN_PRIMARY_MOUNT_IDS) return true
        if ("_extra_" in lower) return true
        return false
    }

    fun providerToServiceId(providerType: ExplorerProviderType): RemoteServiceId? = when (providerType) {
        ExplorerProviderType.SMB -> RemoteServiceId.SMB
        ExplorerProviderType.SFTP -> RemoteServiceId.SFTP
        ExplorerProviderType.FTPS -> RemoteServiceId.FTPS
        ExplorerProviderType.WEBDAV -> RemoteServiceId.WEBDAV
        ExplorerProviderType.NEXTCLOUD -> RemoteServiceId.NEXTCLOUD
        ExplorerProviderType.GOOGLE_DRIVE -> RemoteServiceId.GOOGLE_DRIVE
        ExplorerProviderType.DROPBOX -> RemoteServiceId.DROPBOX
        ExplorerProviderType.ONEDRIVE -> RemoteServiceId.ONEDRIVE
        ExplorerProviderType.BOX -> RemoteServiceId.BOX
        ExplorerProviderType.S3 -> RemoteServiceId.S3
        else -> null
    }

    fun providerFromScheme(scheme: String?): ExplorerProviderType? = when (scheme?.lowercase(Locale.ROOT)) {
        "smb", "cifs" -> ExplorerProviderType.SMB
        "sftp" -> ExplorerProviderType.SFTP
        "ftps", "ftp" -> ExplorerProviderType.FTPS
        "webdav", "dav", "davs" -> ExplorerProviderType.WEBDAV
        "nextcloud" -> ExplorerProviderType.NEXTCLOUD
        "gdrive" -> ExplorerProviderType.GOOGLE_DRIVE
        "dropbox" -> ExplorerProviderType.DROPBOX
        "onedrive" -> ExplorerProviderType.ONEDRIVE
        "box" -> ExplorerProviderType.BOX
        "s3" -> ExplorerProviderType.S3
        else -> null
    }

    /**
     * Normalizes any remote URI (`smb://<uuid>/Private/MediaArchive`,
     * `smb://192.168.47.182/Private/MediaArchive/`, `smb://KESTREL04/Private/MediaArchive`,
     * `smb://SMB%20%E2%80%A2%20KESTREL04/Private/MediaArchive`, or UNC `\\host\share\...`)
     * to a single canonical mount ID, single-encoded RFC-3986 path (no trailing slash on
     * subfolders), and canonical mirrored server segment.
     */
    fun canonicalizeRemoteUri(
        rawUri: String,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
        extraProfiles: List<SavedRemoteServerProfile> = emptyList(),
        activeMountIds: Set<String> = emptySet(),
        preferredService: RemoteServiceId? = null
    ): CanonicalRemoteUriResult? {
        val cleanedRaw = SmbUriAndHostResolver.stripNullsAndPercentZero(rawUri)
        if (cleanedRaw.isEmpty()) return null
        val isUnc = cleanedRaw.startsWith("\\\\")
        val parsed = SmbUriAndHostResolver.parseLooseSmbUrl(cleanedRaw) ?: return null
        val provider = if (isUnc) {
            ExplorerProviderType.SMB
        } else {
            providerFromScheme(parsed.scheme) ?: return null
        }
        val svcHint = preferredService ?: providerToServiceId(provider)
        val decodedAuthority = stripProtocolBadgePrefix(
            SmbUriAndHostResolver.decodeSingleUriSegment(parsed.host)
        ).ifBlank { parsed.host.trim() }
        val resolvedMountId = SmbServerAuthorityMatcher.resolveCanonicalMountId(
            rawAuthorityOrMountId = decodedAuthority,
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles,
            activeMountIds = activeMountIds,
            preferredService = svcHint
        ) ?: decodedAuthority

        // Reject traversal segments ("..") while single-decoding each segment exactly once.
        val rawPathAfterAuthority = extractRawPathAfterAuthority(cleanedRaw, isUnc)
        val cleanSegments = if (rawPathAfterAuthority.isEmpty()) {
            emptyList()
        } else {
            rawPathAfterAuthority.replace('\\', '/').split('/')
                .map { SmbUriAndHostResolver.decodeSingleUriSegment(it).trim() }
                .filter { it.isNotEmpty() && it != "." }
        }
        if (cleanSegments.any { it == ".." }) return null

        val normPath = if (cleanSegments.isEmpty()) {
            "/"
        } else {
            ExplorerPathUtils.normalizeVirtualPath("/" + cleanSegments.joinToString("/"))
        }
        val canonicalUri = RemoteStreamUri.build(provider, resolvedMountId, normPath)
        val serverSeg = resolveCanonicalMirroredServerSegment(
            mountId = resolvedMountId,
            providerType = provider,
            rawServerLabelOrHost = decodedAuthority,
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles
        )
        return CanonicalRemoteUriResult(
            canonicalUri = canonicalUri,
            canonicalMountId = resolvedMountId,
            providerType = provider,
            normalizedVirtualPath = normPath,
            canonicalServerSegment = serverSeg
        )
    }

    /**
     * Resolves the canonical filesystem segment under `<ThumbRoot>/<Protocol>/<Server>/...`
     * strictly from [primaryConfigs] / [extraProfiles], unconditionally ignoring any leading UI
     * protocol badge (`"SMB • "`, etc.).
     */
    fun resolveCanonicalMirroredServerSegment(
        mountId: String,
        providerType: ExplorerProviderType,
        rawServerLabelOrHost: String = "",
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
        extraProfiles: List<SavedRemoteServerProfile> = emptyList()
    ): String {
        val svcHint = providerToServiceId(providerType)
        val cleanMount = stripProtocolBadgePrefix(SmbUriAndHostResolver.decodeSingleUriSegment(mountId))
        val cleanRawLabel = stripProtocolBadgePrefix(SmbUriAndHostResolver.decodeSingleUriSegment(rawServerLabelOrHost))

        val matchedConfig = findMatchingConfig(
            cleanMount = cleanMount,
            cleanRawLabel = cleanRawLabel,
            svcHint = svcHint,
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles
        )
        if (matchedConfig != null) {
            val url = matchedConfig.tier1LocalUrl.takeIf { it.isNotBlank() }
                ?: matchedConfig.effectiveTier2Url
            val cleanHost = if (url.isNotBlank()) {
                SmbUriAndHostResolver.extractCleanHost(url)
            } else ""
            val cleanDisplay = stripProtocolBadgePrefix(matchedConfig.displayLabel)
            val customDisplay = cleanDisplay.takeIf {
                it.isNotBlank() && !it.equals(matchedConfig.serviceId.displayName, ignoreCase = true)
            }
            val configuredChosen = customDisplay ?: cleanHost.takeIf { it.isNotBlank() }
            if (!configuredChosen.isNullOrBlank()) {
                return MirroredThumbDbHelpers.sanitizeSegment(configuredChosen)
            }
        }

        val fallbackCandidate = when {
            cleanRawLabel.isNotBlank() && !isLikelyMountIdNotShare(cleanRawLabel, cleanMount) ->
                cleanHostOrRaw(cleanRawLabel)
            cleanMount.isNotBlank() -> cleanHostOrRaw(cleanMount)
            else -> "server"
        }
        return MirroredThumbDbHelpers.sanitizeSegment(fallbackCandidate)
    }

    private fun findMatchingConfig(
        cleanMount: String,
        cleanRawLabel: String,
        svcHint: RemoteServiceId?,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>
    ): RemoteServiceConfig? {
        // 1. Direct mountId / extra profile lookup
        if (cleanMount.isNotBlank()) {
            RemoteStorageCoordinator.extraProfileIdFromMountId(cleanMount)?.let { profileId ->
                extraProfiles.firstOrNull { it.profileId.equals(profileId, ignoreCase = true) }
                    ?.config?.let { return it }
            }
            if (svcHint != null && VirtualProtocolRoots.primaryMountIdFor(svcHint).equals(cleanMount, ignoreCase = true)) {
                primaryConfigs[svcHint]?.let { return it }
            }
            primaryConfigs.values.firstOrNull {
                it.serviceId.supportsExplorerMount &&
                    VirtualProtocolRoots.primaryMountIdFor(it.serviceId).equals(cleanMount, ignoreCase = true)
            }?.let { return it }
            extraProfiles.firstOrNull { it.profileId.equals(cleanMount, ignoreCase = true) }
                ?.config?.let { return it }
        }

        // 2. Authority / alias / IPv4 / NetBIOS resolution against ServerConfigRepository
        val needles = listOfNotNull(
            cleanMount.takeIf { it.isNotBlank() },
            cleanRawLabel.takeIf { it.isNotBlank() && !it.equals(cleanMount, ignoreCase = true) }
        )
        for (needle in needles) {
            val resolvedMountId = SmbServerAuthorityMatcher.resolveCanonicalMountId(
                rawAuthorityOrMountId = needle,
                primaryConfigs = primaryConfigs,
                extraProfiles = extraProfiles,
                preferredService = svcHint
            ) ?: continue
            RemoteStorageCoordinator.extraProfileIdFromMountId(resolvedMountId)?.let { profileId ->
                extraProfiles.firstOrNull { it.profileId.equals(profileId, ignoreCase = true) }
                    ?.config?.let { return it }
            }
            val matchedSvc = RemoteStorageCoordinator.serviceIdForMountId(resolvedMountId)
            if (matchedSvc != null) {
                primaryConfigs[matchedSvc]?.let { return it }
            }
        }
        return null
    }

    private fun cleanHostOrRaw(value: String): String {
        val stripped = stripProtocolBadgePrefix(value)
        if (stripped.isEmpty()) return ""
        return if ("://" in stripped || stripped.startsWith("\\\\")) {
            SmbUriAndHostResolver.extractCleanHost(stripped).ifBlank { stripped }
        } else {
            stripped
        }
    }

    private fun extractRawPathAfterAuthority(cleanedRaw: String, isUnc: Boolean): String {
        val slashFixed = cleanedRaw.replace('\\', '/')
        val afterScheme = if (isUnc) {
            slashFixed.trimStart('/')
        } else {
            val sep = slashFixed.indexOf("://")
            if (sep >= 0) slashFixed.substring(sep + 3) else slashFixed.trimStart('/')
        }
        val pathStart = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        return if (pathStart >= 0 && afterScheme[pathStart] == '/') {
            afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
        } else ""
    }
}
