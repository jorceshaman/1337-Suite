package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.ui.UiText
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-JVM resolver mapping every folder URI or `(mountId, providerType, folderPath)` tuple to a
 * deterministic [StorageLocationQueueKey] for per-storage-location FIFO thumbnail queuing.
 */
internal object StorageLocationQueueKeyResolver {

    private data class RemoteCandidate(
        val serverId: String,
        val mountId: String,
        val isPrimarySlot: Boolean,
        val serviceId: RemoteServiceId,
        val canonicalScheme: String,
        val config: RemoteServiceConfig,
        val hostLower: String,
        val port: Int,
        val hostOrLabel: String
    )

    private val PRIMARY_INTERNAL_PREFIXES = listOf(
        "/storage/emulated/",
        "/storage/self/primary",
        "/sdcard"
    )

    fun resolveByUri(
        folderUri: String,
        serverConfigRepository: ServerConfigRepository? = null,
        mountRegistry: MountRegistry? = null,
        cryptomatorBackingProvider: ((String) -> Pair<ExplorerFileSystem, String>?)? = null
    ): StorageLocationQueueKey {
        val raw = folderUri.trim()
        if (raw.isEmpty()) return localPrimaryKey()

        if (raw.startsWith("cryptomator://", ignoreCase = true)) {
            val withoutScheme = raw.substringAfter("://")
            val authority = SmbUriAndHostResolver.decodeSingleUriSegment(withoutScheme.substringBefore('/')).trim()
            val path = "/" + withoutScheme.substringAfter('/', "").trimStart('/')
            return resolve(
                mountId = authority,
                providerType = ExplorerProviderType.CRYPTOMATOR,
                folderPath = path,
                serverLabelOrHost = "",
                shareOrVolumeLabel = "",
                serverConfigRepository = serverConfigRepository,
                mountRegistry = mountRegistry,
                cryptomatorBackingProvider = cryptomatorBackingProvider,
                depth = 0
            )
        }

        if (raw.startsWith("content://", ignoreCase = true)) {
            val volumeId = extractSafVolumeId(raw)
            return if (volumeId == null || isPrimaryVolumeToken(volumeId)) {
                localPrimaryKey()
            } else {
                removableVolumeKey(volumeId)
            }
        }

        if (raw.startsWith("file://", ignoreCase = true)) {
            val stripped = decodeFileUriPath(raw)
            return resolveLocalPathKey(mountId = "", mount = null, folderPath = stripped, shareOrVolumeLabel = "")
        }

        if (raw.startsWith("/")) {
            return resolveLocalPathKey(mountId = "", mount = null, folderPath = raw, shareOrVolumeLabel = "")
        }

        val schemeSep = raw.indexOf("://")
        if (schemeSep > 0) {
            val scheme = raw.substring(0, schemeSep).lowercase(Locale.ROOT)
            val parsed = SmbUriAndHostResolver.parseLooseSmbUrl(raw)
            val authority = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(
                parsed?.host?.trim().orEmpty()
            )
            val path = if (parsed == null || parsed.decodedSegments.isEmpty()) {
                "/"
            } else {
                "/" + parsed.decodedSegments.joinToString("/")
            }
            val providerType = providerForUriScheme(scheme, authority, serverConfigRepository, mountRegistry)
            if (providerType != null) {
                return resolveRemoteKey(
                    rawMountId = authority,
                    providerType = providerType,
                    explicitHost = authority,
                    explicitPort = parsed?.port,
                    explicitScheme = scheme,
                    serverLabelOrHost = "",
                    serverConfigRepository = serverConfigRepository,
                    mountRegistry = mountRegistry
                )
            }
        }

        return localPrimaryKey()
    }

    fun resolve(
        mountId: String,
        providerType: ExplorerProviderType,
        folderPath: String,
        serverLabelOrHost: String = "",
        shareOrVolumeLabel: String = "",
        serverConfigRepository: ServerConfigRepository? = null,
        mountRegistry: MountRegistry? = null,
        cryptomatorBackingProvider: ((String) -> Pair<ExplorerFileSystem, String>?)? = null,
        depth: Int = 0
    ): StorageLocationQueueKey {
        if (depth >= MAX_RESOLVE_DEPTH) return localPrimaryKey()

        val isCryptomator = providerType == ExplorerProviderType.CRYPTOMATOR ||
            mountId.startsWith("cryptomator:", ignoreCase = true) ||
            mountId.startsWith("cryptomator_", ignoreCase = true)
        if (isCryptomator) {
            val backing = cryptomatorBackingProvider?.invoke(mountId)
                ?: mountRegistry?.getCryptomatorFileSystem(mountId)?.let { it.backingFs to it.backingVaultRootPath }
            if (backing != null) {
                val (backingFs, backingRootPath) = backing
                return resolve(
                    mountId = backingFs.mountId,
                    providerType = backingFs.providerType,
                    folderPath = backingRootPath,
                    serverLabelOrHost = serverLabelOrHost,
                    shareOrVolumeLabel = shareOrVolumeLabel,
                    serverConfigRepository = serverConfigRepository,
                    mountRegistry = mountRegistry,
                    cryptomatorBackingProvider = cryptomatorBackingProvider,
                    depth = depth + 1
                )
            }
            if (folderPath.startsWith("/storage/", ignoreCase = true) ||
                folderPath.startsWith("/mnt/media_rw/", ignoreCase = true)
            ) {
                return resolveLocalPathKey(mountId, null, folderPath, shareOrVolumeLabel)
            }
            return localPrimaryKey()
        }

        val mount = mountId.takeIf { it.isNotBlank() }?.let { mountRegistry?.getMount(it) }
        return when (providerType) {
            ExplorerProviderType.LOCAL_DIRECT,
            ExplorerProviderType.SHIZUKU,
            ExplorerProviderType.ROOT,
            ExplorerProviderType.ARCHIVE -> resolveLocalPathKey(mountId, mount, folderPath, shareOrVolumeLabel)

            ExplorerProviderType.SAF_TREE -> {
                val uriStr = mount?.rootUriString.orEmpty()
                val volFromUri = if (uriStr.startsWith("content://", ignoreCase = true)) extractSafVolumeId(uriStr) else null
                val volId = when {
                    !volFromUri.isNullOrBlank() && !isPrimaryVolumeToken(volFromUri) -> volFromUri
                    !volFromUri.isNullOrBlank() && isPrimaryVolumeToken(volFromUri) -> return localPrimaryKey()
                    folderPath.startsWith("/storage/", ignoreCase = true) -> extractFilesystemVolumeId(folderPath)
                    shareOrVolumeLabel.isNotBlank() -> sanitizeVolumeId(shareOrVolumeLabel)
                    else -> sanitizeVolumeId(mountId.removePrefix("saf_").ifBlank { "saf" })
                }
                if (volId.isNullOrBlank() || isPrimaryVolumeToken(volId)) {
                    localPrimaryKey()
                } else {
                    removableVolumeKey(volId)
                }
            }

            ExplorerProviderType.SMB,
            ExplorerProviderType.SFTP,
            ExplorerProviderType.FTPS,
            ExplorerProviderType.WEBDAV,
            ExplorerProviderType.NEXTCLOUD,
            ExplorerProviderType.GOOGLE_DRIVE,
            ExplorerProviderType.DROPBOX,
            ExplorerProviderType.ONEDRIVE,
            ExplorerProviderType.BOX,
            ExplorerProviderType.S3 -> resolveRemoteKey(
                rawMountId = mountId,
                providerType = providerType,
                explicitHost = null,
                explicitPort = null,
                explicitScheme = null,
                serverLabelOrHost = serverLabelOrHost,
                serverConfigRepository = serverConfigRepository,
                mountRegistry = mountRegistry
            )

            ExplorerProviderType.CRYPTOMATOR -> localPrimaryKey()
        }
    }

    private fun resolveLocalPathKey(
        mountId: String,
        mount: ExplorerMount?,
        folderPath: String,
        shareOrVolumeLabel: String
    ): StorageLocationQueueKey {
        val normPath = ExplorerPathUtils.normalizePath(folderPath.ifBlank { mount?.rootPath.orEmpty() }.ifBlank { "/" })
        val volumeFromPath = extractFilesystemVolumeId(normPath)
        if (!volumeFromPath.isNullOrBlank()) {
            return if (isPrimaryVolumeToken(volumeFromPath)) localPrimaryKey() else removableVolumeKey(volumeFromPath)
        }
        val mountVolumeFromRoot = mount?.rootPath?.let(::extractFilesystemVolumeId)
        if (!mountVolumeFromRoot.isNullOrBlank()) {
            return if (isPrimaryVolumeToken(mountVolumeFromRoot)) localPrimaryKey() else removableVolumeKey(mountVolumeFromRoot)
        }
        if (isPrimaryInternalPath(normPath)) {
            return localPrimaryKey()
        }
        if (mountId.startsWith("local:volume:", ignoreCase = true)) {
            val id = sanitizeVolumeId(mountId.substringAfter("local:volume:"))
            return if (id.isNotBlank()) removableVolumeKey(id) else localPrimaryKey()
        }
        if (mountId.startsWith("local_vol_", ignoreCase = true) || mount?.isRemovable == true) {
            val candidate = shareOrVolumeLabel.takeIf { it.isNotBlank() }
                ?: mount?.subtitle?.takeIf { it.isNotBlank() && '/' !in it }
                ?: mountId.removePrefix("local_vol_")
            val clean = sanitizeVolumeId(candidate)
            return if (clean.isNotBlank()) removableVolumeKey(clean) else localPrimaryKey()
        }
        return localPrimaryKey()
    }

    private fun resolveRemoteKey(
        rawMountId: String,
        providerType: ExplorerProviderType,
        explicitHost: String?,
        explicitPort: Int?,
        explicitScheme: String?,
        serverLabelOrHost: String,
        serverConfigRepository: ServerConfigRepository?,
        mountRegistry: MountRegistry?
    ): StorageLocationQueueKey {
        val canonicalScheme = canonicalSchemeFor(providerType, explicitScheme)
        val defaultBadge = badgeFor(providerType, canonicalScheme)
        val cleanMountOrAuthority = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(
            stripSchemePrefix(rawMountId.trim(), canonicalScheme)
        )
        val cleanExplicitHost = explicitHost?.let {
            com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(it)
        }
        val cleanServerLabel = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverLabelOrHost)
        val extraProfileHint = RemoteStorageCoordinator.extraProfileIdFromMountId(cleanMountOrAuthority)

        val candidates = collectCandidates(serverConfigRepository)
        val sameSchemeCandidates = candidates.filter { it.canonicalScheme == canonicalScheme }

        val needleList = buildList {
            if (cleanMountOrAuthority.isNotBlank()) add(cleanMountOrAuthority)
            if (!extraProfileHint.isNullOrBlank()) add(extraProfileHint)
            if (!cleanExplicitHost.isNullOrBlank()) add(cleanExplicitHost)
            if (cleanServerLabel.isNotBlank()) add(cleanServerLabel)
            SmbNetBiosHostResolver.lookupCachedAlias(cleanMountOrAuthority)?.let(::add)
            if (!cleanExplicitHost.isNullOrBlank()) SmbNetBiosHostResolver.lookupCachedAlias(cleanExplicitHost)?.let(::add)
        }.map { it.trim() }.filter { it.isNotBlank() }.distinct()

        val matched = matchCandidate(sameSchemeCandidates, needleList, explicitPort, canonicalScheme)
        if (matched != null) {
            val group = if (matched.hostLower.isNotBlank() && !isCloudScheme(canonicalScheme)) {
                sameSchemeCandidates.filter { it.hostLower == matched.hostLower && it.port == matched.port }
                    .ifEmpty { listOf(matched) }
            } else {
                listOf(matched)
            }
            val canonicalMember = group.firstOrNull { it.isPrimarySlot }
                ?: group.minByOrNull { it.serverId }
                ?: matched
            val keyId = "$canonicalScheme:${canonicalMember.serverId}"
            val labelHost = serverLabelOrHost.trim().takeIf { it.isNotBlank() }
                ?: canonicalMember.hostOrLabel.ifBlank { canonicalMember.serverId }
            val badge = badgeForServiceId(canonicalMember.serviceId, canonicalScheme)
            val display = displayNameFor(canonicalMember.serviceId, canonicalScheme, badge, labelHost, canonicalMember.config.displayLabel)
            val shortLabel = shortLabelFor(canonicalMember.serviceId, canonicalScheme, badge, labelHost)
            val transferAliases = if (canonicalScheme == "smb") {
                buildSmbTransferAliases(keyId, group, rawMountId, sameSchemeCandidates)
            } else {
                emptySet()
            }
            return StorageLocationQueueKey(
                keyId = keyId,
                displayName = display,
                protocolBadge = badge,
                shortTargetLabel = shortLabel,
                transferServerAliases = transferAliases,
                transferHostLabel = if (canonicalScheme == "smb") labelHost else ""
            )
        }

        // Unconfigured raw URI with host (or explicit port): fallback to <scheme>:<normalizedHost>:<port>
        val mount = cleanMountOrAuthority.takeIf { it.isNotBlank() }?.let { mountRegistry?.getMount(it) }
        val looksLikeRawUriHost = !explicitHost.isNullOrBlank() &&
            !cleanMountOrAuthority.contains("_extra_") &&
            cleanMountOrAuthority != "smb_primary" &&
            cleanMountOrAuthority != "sftp_primary" &&
            cleanMountOrAuthority != "ftps_primary" &&
            cleanMountOrAuthority != "webdav_primary" &&
            cleanMountOrAuthority != "nextcloud_primary" &&
            cleanMountOrAuthority != "gdrive_primary" &&
            cleanMountOrAuthority != "dropbox_primary" &&
            cleanMountOrAuthority != "onedrive_primary" &&
            cleanMountOrAuthority != "box_primary" &&
            cleanMountOrAuthority != "s3_primary" &&
            mount == null &&
            !isCloudScheme(canonicalScheme) &&
            (explicitPort != null || '.' in explicitHost || explicitHost.all { it.isLetterOrDigit() || it == '-' } &&
                !cleanMountOrAuthority.startsWith("srv_") &&
                cleanMountOrAuthority.equals(explicitHost, ignoreCase = true) &&
                serverConfigRepository?.extraProfilesFlow?.value.orEmpty().none { it.profileId.equals(explicitHost, ignoreCase = true) })

        if (looksLikeRawUriHost && !explicitHost.isNullOrBlank()) {
            val hostClean = SmbUriAndHostResolver.extractCleanHost(explicitHost).ifBlank { explicitHost }
            val hostLower = hostClean.lowercase(Locale.ROOT)
            val port = explicitPort ?: defaultPortForScheme(canonicalScheme, explicitScheme)
            val keyId = "$canonicalScheme:$hostLower:$port"
            val labelHost = serverLabelOrHost.trim().ifBlank { hostClean }
            val aliases = if (canonicalScheme == "smb") {
                buildSet {
                    add(keyId.lowercase(Locale.ROOT))
                    add(hostLower)
                    add(rawMountId.trim().lowercase(Locale.ROOT))
                }.filter { it.isNotBlank() }.toSet()
            } else {
                emptySet()
            }
            return StorageLocationQueueKey(
                keyId = keyId,
                displayName = displayNameFor(serviceIdForProvider(providerType), canonicalScheme, defaultBadge, labelHost, ""),
                protocolBadge = defaultBadge,
                shortTargetLabel = shortLabelFor(serviceIdForProvider(providerType), canonicalScheme, defaultBadge, labelHost),
                transferServerAliases = aliases,
                transferHostLabel = if (canonicalScheme == "smb") labelHost else ""
            )
        }

        // Bare mountId / profileId fallback (e.g. "srv_1", "smb_extra_srv_1", "smb_primary", "gdrive_1")
        val fallbackServerId = when {
            !extraProfileHint.isNullOrBlank() -> extraProfileHint
            cleanMountOrAuthority.isNotBlank() -> cleanMountOrAuthority
            serverLabelOrHost.isNotBlank() -> serverLabelOrHost.trim().lowercase(Locale.ROOT)
            else -> "default"
        }.trim()
        val keyId = "$canonicalScheme:$fallbackServerId"
        val labelHost = serverLabelOrHost.trim().ifBlank {
            mount?.displayName?.takeIf { it.isNotBlank() } ?: fallbackServerId
        }
        val aliases = if (canonicalScheme == "smb") {
            buildSet {
                add(keyId.lowercase(Locale.ROOT))
                add(fallbackServerId.lowercase(Locale.ROOT))
                if (cleanMountOrAuthority.isNotBlank()) add(cleanMountOrAuthority.lowercase(Locale.ROOT))
                if (fallbackServerId != "smb_primary") add("smb_extra_${fallbackServerId.lowercase(Locale.ROOT)}")
                if (fallbackServerId.equals("smb_primary", ignoreCase = true)) add("smb")
                if (serverLabelOrHost.isNotBlank()) add(serverLabelOrHost.trim().lowercase(Locale.ROOT))
            }
        } else {
            emptySet()
        }
        return StorageLocationQueueKey(
            keyId = keyId,
            displayName = displayNameFor(serviceIdForProvider(providerType), canonicalScheme, defaultBadge, labelHost, mount?.displayName.orEmpty()),
            protocolBadge = defaultBadge,
            shortTargetLabel = shortLabelFor(serviceIdForProvider(providerType), canonicalScheme, defaultBadge, labelHost),
            transferServerAliases = aliases,
            transferHostLabel = if (canonicalScheme == "smb") labelHost else ""
        )
    }

    private fun collectCandidates(repo: ServerConfigRepository?): List<RemoteCandidate> {
        if (repo == null) return emptyList()
        val out = ArrayList<RemoteCandidate>()
        repo.configsFlow.value.values.forEach { cfg ->
            if (!cfg.serviceId.supportsExplorerMount) return@forEach
            if (!cfg.isEnabled && !cfg.hasAnyEndpoint && !cfg.hasSavedCredentials) return@forEach
            val scheme = canonicalSchemeForService(cfg.serviceId)
            val mountId = VirtualProtocolRoots.primaryMountIdFor(cfg.serviceId)
            val (host, port) = extractHostAndPort(cfg, scheme)
            out += RemoteCandidate(
                serverId = mountId,
                mountId = mountId,
                isPrimarySlot = true,
                serviceId = cfg.serviceId,
                canonicalScheme = scheme,
                config = cfg,
                hostLower = host.lowercase(Locale.ROOT),
                port = port,
                hostOrLabel = resolveDisplayHostOrLabel(cfg, host)
            )
        }
        repo.extraProfilesFlow.value.forEach { profile ->
            val cfg = profile.config
            if (!cfg.serviceId.supportsExplorerMount) return@forEach
            val scheme = canonicalSchemeForService(cfg.serviceId)
            val mountId = RemoteStorageCoordinator.extraMountIdFor(cfg.serviceId, profile.profileId)
            val (host, port) = extractHostAndPort(cfg, scheme)
            out += RemoteCandidate(
                serverId = profile.profileId,
                mountId = mountId,
                isPrimarySlot = false,
                serviceId = cfg.serviceId,
                canonicalScheme = scheme,
                config = cfg,
                hostLower = host.lowercase(Locale.ROOT),
                port = port,
                hostOrLabel = resolveDisplayHostOrLabel(cfg, host)
            )
        }
        return out
    }

    private fun matchCandidate(
        candidates: List<RemoteCandidate>,
        needles: List<String>,
        explicitPort: Int?,
        canonicalScheme: String
    ): RemoteCandidate? {
        if (candidates.isEmpty() || needles.isEmpty()) return null
        for (needle in needles) {
            candidates.firstOrNull {
                it.mountId.equals(needle, ignoreCase = true) ||
                    it.serverId.equals(needle, ignoreCase = true)
            }?.let { return it }
        }
        for (needle in needles) {
            val lower = needle.lowercase(Locale.ROOT)
            candidates.firstOrNull { cand ->
                cand.hostLower.isNotBlank() &&
                    cand.hostLower == lower &&
                    (explicitPort == null || cand.port == explicitPort || isCloudScheme(canonicalScheme))
            }?.let { return it }
        }
        for (needle in needles) {
            candidates.firstOrNull { cand ->
                cand.config.displayLabel.trim().equals(needle, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private fun buildSmbTransferAliases(
        keyId: String,
        group: List<RemoteCandidate>,
        rawMountId: String,
        allSmbCandidates: List<RemoteCandidate>
    ): Set<String> {
        val out = LinkedHashSet<String>()
        out += keyId.lowercase(Locale.ROOT)
        if (rawMountId.isNotBlank()) out += rawMountId.trim().lowercase(Locale.ROOT)
        group.forEach { member ->
            out += member.serverId.lowercase(Locale.ROOT)
            out += member.mountId.lowercase(Locale.ROOT)
            out += "smb:${member.serverId.lowercase(Locale.ROOT)}"
            if (!member.isPrimarySlot) {
                out += "smb_extra_${member.serverId.lowercase(Locale.ROOT)}"
            } else {
                out += "smb"
            }
            if (member.hostLower.isNotBlank()) {
                val sameHostDifferentPort = allSmbCandidates.any {
                    it.hostLower == member.hostLower && it.port != member.port
                }
                if (!sameHostDifferentPort) {
                    out += member.hostLower
                }
            }
            val labelLower = member.config.displayLabel.trim().lowercase(Locale.ROOT)
            if (labelLower.isNotBlank() && labelLower != member.serviceId.displayName.lowercase(Locale.ROOT)) {
                val sameLabelDifferentPort = allSmbCandidates.any {
                    it.config.displayLabel.trim().lowercase(Locale.ROOT) == labelLower && it.port != member.port
                }
                if (!sameLabelDifferentPort) {
                    out += labelLower
                }
            }
        }
        return out
    }

    private fun extractHostAndPort(cfg: RemoteServiceConfig, canonicalScheme: String): Pair<String, Int> {
        val url = cfg.tier1LocalUrl.takeIf { it.isNotBlank() } ?: cfg.effectiveTier2Url.trim()
        if (url.isBlank()) return "" to defaultPortForScheme(canonicalScheme, null)
        val parsed = SmbUriAndHostResolver.parseLooseSmbUrl(url)
        val host = parsed?.host?.let(SmbUriAndHostResolver::extractCleanHost).orEmpty()
        val port = parsed?.port ?: defaultPortForScheme(canonicalScheme, parsed?.scheme)
        return host to port
    }

    private fun resolveDisplayHostOrLabel(cfg: RemoteServiceConfig, extractedHost: String): String {
        val customLabel = cfg.displayLabel.trim()
            .takeIf { it.isNotBlank() && it != cfg.serviceId.displayName }
        return customLabel ?: extractedHost
    }

    private fun displayNameFor(
        serviceId: RemoteServiceId?,
        canonicalScheme: String,
        badge: String,
        hostOrLabel: String,
        customDisplayLabel: String
    ): UiText = when (serviceId) {
        RemoteServiceId.NEXTCLOUD -> {
            val clean = customDisplayLabel.trim()
            if (clean.isNotBlank() && clean != serviceId.displayName) UiText.DynamicString(clean)
            else UiText.StringResource(R.string.thumb_queue_loc_nextcloud)
        }
        RemoteServiceId.WEBDAV -> {
            val clean = customDisplayLabel.trim()
            when {
                clean.isNotBlank() && clean != serviceId.displayName -> UiText.DynamicString(clean)
                hostOrLabel.isNotBlank() && hostOrLabel != "default" && hostOrLabel != "webdav_primary" ->
                    UiText.StringResource(R.string.thumb_queue_loc_protocol_host, "WebDAV", hostOrLabel)
                else -> UiText.StringResource(R.string.thumb_queue_loc_webdav)
            }
        }
        RemoteServiceId.GOOGLE_DRIVE -> UiText.StringResource(R.string.thumb_queue_loc_google_drive)
        RemoteServiceId.DROPBOX -> UiText.StringResource(R.string.thumb_queue_loc_dropbox)
        RemoteServiceId.ONEDRIVE -> UiText.StringResource(R.string.thumb_queue_loc_onedrive)
        RemoteServiceId.BOX -> UiText.StringResource(R.string.thumb_queue_loc_box)
        RemoteServiceId.S3 -> {
            if (hostOrLabel.isNotBlank() && hostOrLabel != "s3_primary") {
                UiText.StringResource(R.string.thumb_queue_loc_protocol_host, "S3", hostOrLabel)
            } else {
                UiText.StringResource(R.string.thumb_queue_loc_s3)
            }
        }
        else -> when (canonicalScheme) {
            "cloud" -> when {
                hostOrLabel.contains("gdrive", ignoreCase = true) || hostOrLabel.contains("google", ignoreCase = true) ->
                    UiText.StringResource(R.string.thumb_queue_loc_google_drive)
                hostOrLabel.contains("dropbox", ignoreCase = true) ->
                    UiText.StringResource(R.string.thumb_queue_loc_dropbox)
                hostOrLabel.contains("onedrive", ignoreCase = true) ->
                    UiText.StringResource(R.string.thumb_queue_loc_onedrive)
                hostOrLabel.contains("box", ignoreCase = true) ->
                    UiText.StringResource(R.string.thumb_queue_loc_box)
                else -> UiText.StringResource(R.string.thumb_queue_loc_protocol_host, badge, hostOrLabel)
            }
            else -> UiText.StringResource(R.string.thumb_queue_loc_protocol_host, badge, hostOrLabel)
        }
    }

    private fun shortLabelFor(
        serviceId: RemoteServiceId?,
        canonicalScheme: String,
        badge: String,
        hostOrLabel: String
    ): UiText = when (serviceId) {
        RemoteServiceId.NEXTCLOUD -> UiText.StringResource(R.string.thumb_queue_loc_nextcloud)
        RemoteServiceId.GOOGLE_DRIVE -> UiText.StringResource(R.string.thumb_queue_loc_google_drive)
        RemoteServiceId.DROPBOX -> UiText.StringResource(R.string.thumb_queue_loc_dropbox)
        RemoteServiceId.ONEDRIVE -> UiText.StringResource(R.string.thumb_queue_loc_onedrive)
        RemoteServiceId.BOX -> UiText.StringResource(R.string.thumb_queue_loc_box)
        else -> UiText.StringResource(R.string.thumb_queue_loc_protocol_host, badge, hostOrLabel)
    }

    private fun localPrimaryKey(): StorageLocationQueueKey = StorageLocationQueueKey(
        keyId = LOCAL_PRIMARY_KEY_ID,
        displayName = UiText.StringResource(R.string.thumb_queue_loc_local_primary),
        protocolBadge = "LOCAL",
        shortTargetLabel = UiText.StringResource(R.string.thumb_queue_short_local)
    )

    private fun removableVolumeKey(volumeId: String): StorageLocationQueueKey {
        val clean = sanitizeVolumeId(volumeId).ifBlank { "external" }
        return StorageLocationQueueKey(
            keyId = "$LOCAL_VOLUME_PREFIX$clean",
            displayName = UiText.StringResource(R.string.thumb_queue_loc_removable_volume, clean),
            protocolBadge = "SD/USB",
            shortTargetLabel = UiText.StringResource(R.string.thumb_queue_short_sd_usb)
        )
    }

    private fun extractSafVolumeId(contentUri: String): String? {
        val decoded = runCatching { URLDecoder.decode(contentUri, StandardCharsets.UTF_8.name()) }
            .getOrDefault(contentUri)
        val marker = when {
            "/tree/" in decoded -> decoded.substringAfter("/tree/")
            "/document/" in decoded -> decoded.substringAfter("/document/")
            else -> return null
        }.substringBefore('?').substringBefore('#')
        val volumeToken = marker.substringBefore(':').trim('/')
        if (volumeToken.isBlank()) return null
        return sanitizeVolumeId(volumeToken)
    }

    private fun extractFilesystemVolumeId(normPath: String): String? {
        val parts = normPath.trim('/').split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return when {
            parts[0].equals("storage", ignoreCase = true) -> {
                val seg = parts[1]
                when {
                    seg.equals("emulated", ignoreCase = true) -> "primary"
                    seg.equals("self", ignoreCase = true) -> "primary"
                    else -> sanitizeVolumeId(seg)
                }
            }
            parts[0].equals("mnt", ignoreCase = true) && parts.size >= 3 &&
                parts[1].equals("media_rw", ignoreCase = true) -> sanitizeVolumeId(parts[2])
            else -> null
        }
    }

    private fun isPrimaryInternalPath(normPath: String): Boolean =
        PRIMARY_INTERNAL_PREFIXES.any { prefix ->
            normPath.equals(prefix, ignoreCase = true) || normPath.startsWith("$prefix/", ignoreCase = true)
        }

    private fun isPrimaryVolumeToken(token: String): Boolean =
        token.equals("primary", ignoreCase = true) || token.equals("home", ignoreCase = true)

    private fun sanitizeVolumeId(raw: String): String =
        raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun decodeFileUriPath(raw: String): String {
        val after = raw.removePrefix("file://").removePrefix("FILE://")
        val noHost = if (after.startsWith("localhost/", ignoreCase = true)) {
            after.substring("localhost".length)
        } else {
            after
        }
        return runCatching { URLDecoder.decode(noHost.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(noHost)
    }

    private fun stripSchemePrefix(raw: String, canonicalScheme: String): String =
        when {
            raw.startsWith("$canonicalScheme:", ignoreCase = true) -> raw.substring(canonicalScheme.length + 1)
            raw.startsWith("nextcloud:", ignoreCase = true) -> raw.substring("nextcloud:".length)
            raw.startsWith("gdrive:", ignoreCase = true) -> raw.substring("gdrive:".length)
            raw.startsWith("dropbox:", ignoreCase = true) -> raw.substring("dropbox:".length)
            raw.startsWith("onedrive:", ignoreCase = true) -> raw.substring("onedrive:".length)
            raw.startsWith("box:", ignoreCase = true) -> raw.substring("box:".length)
            else -> raw
        }

    private fun canonicalSchemeFor(providerType: ExplorerProviderType, explicitScheme: String?): String = when (providerType) {
        ExplorerProviderType.SMB -> "smb"
        ExplorerProviderType.SFTP -> "sftp"
        ExplorerProviderType.FTPS -> "ftps"
        ExplorerProviderType.WEBDAV, ExplorerProviderType.NEXTCLOUD -> "webdav"
        ExplorerProviderType.GOOGLE_DRIVE,
        ExplorerProviderType.DROPBOX,
        ExplorerProviderType.ONEDRIVE,
        ExplorerProviderType.BOX -> "cloud"
        ExplorerProviderType.S3 -> "s3"
        else -> explicitScheme?.lowercase(Locale.ROOT) ?: "remote"
    }

    private fun canonicalSchemeForService(serviceId: RemoteServiceId): String = when (serviceId) {
        RemoteServiceId.SMB -> "smb"
        RemoteServiceId.SFTP -> "sftp"
        RemoteServiceId.FTPS -> "ftps"
        RemoteServiceId.WEBDAV, RemoteServiceId.NEXTCLOUD -> "webdav"
        RemoteServiceId.GOOGLE_DRIVE,
        RemoteServiceId.DROPBOX,
        RemoteServiceId.ONEDRIVE,
        RemoteServiceId.BOX -> "cloud"
        RemoteServiceId.S3 -> "s3"
        else -> serviceId.id
    }

    private fun badgeFor(providerType: ExplorerProviderType, canonicalScheme: String): String = when (providerType) {
        ExplorerProviderType.SMB -> "SMB"
        ExplorerProviderType.SFTP -> "SFTP"
        ExplorerProviderType.FTPS -> "FTPS"
        ExplorerProviderType.NEXTCLOUD -> "NEXTCLOUD"
        ExplorerProviderType.WEBDAV -> "WEBDAV"
        ExplorerProviderType.S3 -> "S3"
        ExplorerProviderType.GOOGLE_DRIVE,
        ExplorerProviderType.DROPBOX,
        ExplorerProviderType.ONEDRIVE,
        ExplorerProviderType.BOX -> "CLOUD"
        else -> canonicalScheme.uppercase(Locale.ROOT)
    }

    private fun badgeForServiceId(serviceId: RemoteServiceId, canonicalScheme: String): String = when (serviceId) {
        RemoteServiceId.SMB -> "SMB"
        RemoteServiceId.SFTP -> "SFTP"
        RemoteServiceId.FTPS -> "FTPS"
        RemoteServiceId.NEXTCLOUD -> "NEXTCLOUD"
        RemoteServiceId.WEBDAV -> "WEBDAV"
        RemoteServiceId.S3 -> "S3"
        RemoteServiceId.GOOGLE_DRIVE,
        RemoteServiceId.DROPBOX,
        RemoteServiceId.ONEDRIVE,
        RemoteServiceId.BOX -> "CLOUD"
        else -> canonicalScheme.uppercase(Locale.ROOT)
    }

    private fun serviceIdForProvider(providerType: ExplorerProviderType): RemoteServiceId? = when (providerType) {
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

    private fun providerForUriScheme(
        scheme: String,
        authority: String,
        repo: ServerConfigRepository?,
        mountRegistry: MountRegistry?
    ): ExplorerProviderType? = when (scheme) {
        "smb", "cifs" -> ExplorerProviderType.SMB
        "sftp" -> ExplorerProviderType.SFTP
        "ftps", "ftp" -> ExplorerProviderType.FTPS
        "webdav", "webdavs" -> ExplorerProviderType.WEBDAV
        "nextcloud" -> ExplorerProviderType.NEXTCLOUD
        "gdrive" -> ExplorerProviderType.GOOGLE_DRIVE
        "dropbox" -> ExplorerProviderType.DROPBOX
        "onedrive" -> ExplorerProviderType.ONEDRIVE
        "box" -> ExplorerProviderType.BOX
        "s3" -> ExplorerProviderType.S3
        "cloud" -> {
            val svc = RemoteStorageCoordinator.serviceIdForMountId(authority)
                ?: repo?.extraProfilesFlow?.value?.firstOrNull { it.profileId.equals(authority, ignoreCase = true) }?.config?.serviceId
            when {
                svc == RemoteServiceId.DROPBOX || authority.contains("dropbox", ignoreCase = true) -> ExplorerProviderType.DROPBOX
                svc == RemoteServiceId.ONEDRIVE || authority.contains("onedrive", ignoreCase = true) -> ExplorerProviderType.ONEDRIVE
                svc == RemoteServiceId.BOX || authority.contains("box", ignoreCase = true) -> ExplorerProviderType.BOX
                else -> mountRegistry?.getMount(authority)?.providerType ?: ExplorerProviderType.GOOGLE_DRIVE
            }
        }
        else -> null
    }

    private fun defaultPortForScheme(canonicalScheme: String, explicitScheme: String?): Int = when (canonicalScheme) {
        "smb" -> 445
        "sftp" -> 22
        "ftps" -> if (explicitScheme.equals("ftp", ignoreCase = true)) 21 else 990
        "webdav", "s3", "cloud" -> if (explicitScheme.equals("http", ignoreCase = true)) 80 else 443
        else -> 443
    }

    private fun isCloudScheme(canonicalScheme: String): Boolean = canonicalScheme == "cloud"

    const val LOCAL_PRIMARY_KEY_ID = "local:primary"
    const val LOCAL_VOLUME_PREFIX = "local:volume:"
    private const val MAX_RESOLVE_DEPTH = 4
}
