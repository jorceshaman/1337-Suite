package com.danielsapps.suite1337.core.remote.auth

import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings

/**
 * Canonical identifiers for optional self-hosted servers, cloud storage, and opt-in BYOK AI routes.
 */
enum class RemoteServiceId(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val supportsTwoTier: Boolean,
    val isCloudByok: Boolean,
    val supportsTransferUploads: Boolean,
    val featureIds: Set<String>
) {
    IMMICH(
        id = "immich",
        displayName = "Immich Server",
        subtitle = "Self-hosted photo & video library with SHA-1 dedup and Tier 1 LAN priority",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.IMMICH.id)
    ),
    SMB(
        id = "smb",
        displayName = "SMB2/3 Network Share",
        subtitle = "LAN / VPN file share with negotiated buffer sizing and 2 concurrent slots",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.IMMICH_SMB_MEDIA.id)
    ),
    SFTP(
        id = "sftp",
        displayName = "SFTP (SSH Storage)",
        subtitle = "SSH2 SFTP with password or Ed25519/RSA key auth and host-key pinning",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.SFTP_STORAGE.id)
    ),
    FTPS(
        id = "ftps",
        displayName = "FTPS / FTP Server",
        subtitle = "Explicit/Implicit TLS FTP with session reuse and passive NAT handling",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.FTPS_STORAGE.id)
    ),
    WEBDAV(
        id = "webdav",
        displayName = "WebDAV (Nextcloud / OwnCloud)",
        subtitle = "PROPFIND browsing, chunked uploads, Range streaming, and quota headers",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.WEBDAV_STORAGE.id)
    ),
    NEXTCLOUD(
        id = "nextcloud",
        displayName = "Nextcloud",
        subtitle = "Login Flow v2, Chunked Upload v2, OCS Shares, Trashbin, Versions, Notes & Previews",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.NEXTCLOUD_STORAGE.id)
    ),
    IOPAINT(
        id = "iopaint",
        displayName = "Self-Hosted IOPaint",
        subtitle = "LAN or hosted GPU inpainting & object removal server (1/1 GPU mutex)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.IOPAINT_STUDIO.id)
    ),
    SNAPOTTER(
        id = "snapotter",
        displayName = "Self-Hosted SnapOtter",
        subtitle = "LAN or hosted restoration, cleanup, upscaling & generative endpoint (1/1 GPU mutex)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.IOPAINT_SNAPOTTER.id)
    ),
    GOOGLE_DRIVE(
        id = "google_drive",
        displayName = "Google Drive",
        subtitle = "My Drive & Shared Drives, 8 MiB resumable chunks, 730 GB 24h cap, OAuth2 PKCE",
        supportsTwoTier = false,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.GOOGLE_DRIVE_STORAGE.id)
    ),
    DROPBOX(
        id = "dropbox",
        displayName = "Dropbox",
        subtitle = "API v2 folder cursor delta sync, upload_session chunking & OAuth2 PKCE",
        supportsTwoTier = false,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.DROPBOX_STORAGE.id)
    ),
    ONEDRIVE(
        id = "onedrive",
        displayName = "Microsoft OneDrive",
        subtitle = "Graph v1.0 Personal & Business drives, delta links & resumable sessions",
        supportsTwoTier = false,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.ONEDRIVE_STORAGE.id)
    ),
    BOX(
        id = "box",
        displayName = "Box",
        subtitle = "REST v2.0 paginated browsing, chunked upload sessions & OAuth2 PKCE",
        supportsTwoTier = false,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.BOX_STORAGE.id)
    ),
    S3(
        id = "s3",
        displayName = "S3 Object Storage",
        subtitle = "AWS SigV4 for MinIO (2-tier LAN), Cloudflare R2, Backblaze B2 & standard S3",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = true,
        featureIds = setOf(AppFeature.S3_STORAGE.id)
    ),
    SELF_HOSTED_LLM(
        id = "self_hosted_llm",
        displayName = "Self-Hosted Ollama / LLM & Vision",
        subtitle = "Private 2-tier LAN/Hosted Ollama, LM Studio, or vLLM vision & text models (uncapped)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.AI_VISION_LLM_STUDIO.id)
    ),
    OPENAI_COMPATIBLE(
        id = "openai_compatible",
        displayName = "OpenAI-Compatible Cloud BYOK",
        subtitle = "Opt-in cloud OpenAI-compatible REST endpoint with RPM pacing and hard caps",
        supportsTwoTier = true,
        isCloudByok = true,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.AI_VISION_LLM_STUDIO.id)
    ),
    GEMINI_CLOUD(
        id = "gemini_cloud",
        displayName = "Gemini Cloud BYOK",
        subtitle = "Pure REST BYOK multimodal & Nano Banana/Imagen endpoint with hard caps",
        supportsTwoTier = false,
        isCloudByok = true,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.AI_VISION_LLM_STUDIO.id)
    ),
    NAVIDROME(
        id = "navidrome",
        displayName = "Navidrome / OpenSubsonic",
        subtitle = "Self-hosted music library with OpenSubsonic streaming, offline pinning, and Local Wi-Fi priority",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.NAVIDROME_MUSIC.id)
    ),
    JELLYFIN(
        id = "jellyfin",
        displayName = "Jellyfin / Emby",
        subtitle = "Self-hosted movies, series, Live TV, Direct Play on Wi-Fi, remote HLS transcoding, and offline pins",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.JELLYFIN_VIDEO_TV.id)
    ),
    AUDIOBOOKSHELF(
        id = "audiobookshelf",
        displayName = "Audiobookshelf",
        subtitle = "Self-hosted audiobooks with chapters, bookmarks, progress sync, and offline pinning",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.AUDIOBOOKSHELF.id)
    ),
    GPODDER(
        id = "gpodder",
        displayName = "gPodder Sync",
        subtitle = "Optional two-way podcast subscriptions and playback progress sync",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.PODCASTS.id)
    ),
    LISTENBRAINZ(
        id = "listenbrainz",
        displayName = "ListenBrainz / Maloja",
        subtitle = "Opt-in music listening history scrobbling with offline queueing",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.LISTENING_STATS.id)
    ),
    FASTER_WHISPER(
        id = "faster_whisper",
        displayName = "Self-Hosted faster-whisper",
        subtitle = "Private 2-tier OpenAI-compatible audio transcription server (1/1 GPU mutex)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.AI_SUBTITLES_STEMS.id)
    ),
    COMFYUI(
        id = "comfyui",
        displayName = "Self-Hosted ComfyUI",
        subtitle = "Node-based diffusion workflows with live WebSocket progress & VRAM stats (1/1 GPU mutex)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.WORKFLOW_BUILDER.id)
    ),
    SD_WEBUI_FORGE(
        id = "sd_webui_forge",
        displayName = "Self-Hosted SD WebUI / Forge",
        subtitle = "AUTOMATIC1111 & Forge REST API for txt2img, img2img & masked inpainting (1/1 GPU mutex)",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.WORKFLOW_BUILDER.id)
    ),
    PAPERLESS_NGX(
        id = "paperless_ngx",
        displayName = "Paperless-ngx",
        subtitle = "Self-hosted document archive with token auth, search, thumbnails & 1-tap PDF upload",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.PAPERLESS_NGX.id)
    ),
    OPDS(
        id = "opds",
        displayName = "OPDS Books & Comics",
        subtitle = "OPDS v1.2 / v2.0 catalog browser for Kavita, Komga & Calibre-Web",
        supportsTwoTier = true,
        isCloudByok = false,
        supportsTransferUploads = false,
        featureIds = setOf(AppFeature.OPDS_BOOKS_COMICS.id)
    );

    val defaultHostedUrl: String
        get() = when (this) {
            GOOGLE_DRIVE -> "https://www.googleapis.com/drive/v3"
            DROPBOX -> "https://api.dropboxapi.com/2"
            ONEDRIVE -> "https://graph.microsoft.com/v1.0"
            BOX -> "https://api.box.com/2.0"
            GEMINI_CLOUD -> "https://generativelanguage.googleapis.com"
            LISTENBRAINZ -> "https://api.listenbrainz.org"
            else -> ""
        }

    val isOAuthConsumerCloud: Boolean
        get() = this == GOOGLE_DRIVE || this == DROPBOX || this == ONEDRIVE || this == BOX

    val isSelfHostedAi: Boolean
        get() = this == IOPAINT ||
            this == SNAPOTTER ||
            this == SELF_HOSTED_LLM ||
            this == FASTER_WHISPER ||
            this == COMFYUI ||
            this == SD_WEBUI_FORGE

    val supportsExplorerMount: Boolean
        get() = supportsTransferUploads && this != IMMICH

    val supportsMusicCatalogSync: Boolean
        get() = this == NAVIDROME || supportsExplorerMount

    companion object {
        fun fromId(raw: String?): RemoteServiceId? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Full configuration & credentials for a remote service, persisted strictly encrypted inside the
 * Android Keystore AES-256-GCM vault (`ServerConfigRepository`).
 */
data class RemoteServiceConfig(
    val serviceId: RemoteServiceId,
    val isEnabled: Boolean = false,
    val displayLabel: String = serviceId.displayName,
    val tier1LocalUrl: String = "",
    val tier2HostedUrl: String = "",
    val probePathOverride: String = "",
    val apiKeyOrToken: String = "",
    val refreshToken: String = "",
    val username: String = "",
    val password: String = "",
    val domainOrShare: String = "",
    val smbDomain: String = "",
    val allowKeylessLocalAuth: Boolean = false,
    val modelName: String = "",
    val imageModelName: String = "",
    val rpmLimit: Int = 15,
    val dailyRequestCap: Int = 0,
    val monthlyRequestCap: Int = 0,
    val dailyTokenCap: Long = 0L,
    val monthlyTokenCap: Long = 0L,
    val dailyImageCallCap: Int = 0,
    val monthlyImageCallCap: Int = 0,
    val updatedAtMs: Long = 0L,
    val remoteRootPath: String = "",
    val sshPrivateKeyPem: String = "",
    val sshPrivateKeyPassphrase: String = "",
    val pinnedHostFingerprint: String = "",
    val ftpsImplicitTls: Boolean = false,
    val smbThumbPackEnabled: Boolean = true,
    val smbWriteThumbPackToShare: Boolean = false,
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val accessTokenExpiresAtMs: Long = 0L,
    val oauthScopes: String = "",
    val oauthAccountEmailOrName: String = "",
    val oauthTenantId: String = "common",
    val s3Region: String = "us-east-1",
    val s3BucketName: String = "",
    val s3KeyPrefix: String = "",
    val s3ForcePathStyle: Boolean = true,
    val s3QuotaLimitBytes: Long = 0L,
    val s3SessionToken: String = "",
    val customHeadersRaw: String = "",
    val navidromeMusicFolderId: Int? = null,
    val jellyfinUserId: String = "",
    val jellyfinDeviceId: String = "",
    val absDefaultLibraryId: String = "",
    val podcastSyncProvider: String = "GPODDER_V2",
    val gpodderDeviceId: String = "suite1337-android",
    val listenBrainzBackend: String = "LISTENBRAINZ",
    val useClassicalTlsFallback: Boolean = false,
    val useLegacySshKex: Boolean = false,
    val wolMacAddress: String = "",
    val wolBroadcastAddress: String = "",
    val wolAutoWakeBeforeJobs: Boolean = false,
    val wolBootWaitSeconds: Int = 45
) {
    val hasWolMacAddress: Boolean
        get() = com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine.isValidMacAddress(wolMacAddress)
    val effectiveS3Bucket: String
        get() = s3BucketName.trim().ifBlank { domainOrShare.trim() }

    val effectiveS3Prefix: String
        get() = s3KeyPrefix.trim().trim('/').ifBlank { remoteRootPath.trim().trim('/') }

    val effectiveS3AccessKey: String
        get() = username.trim().ifBlank { apiKeyOrToken.trim() }

    val effectiveNextcloudSecret: String
        get() = password.ifEmpty { apiKeyOrToken }

    val hasTier1Endpoint: Boolean
        get() = serviceId.supportsTwoTier && tier1LocalUrl.isNotBlank()

    val effectiveTier2Url: String
        get() = when {
            tier2HostedUrl.trim().isNotBlank() -> tier2HostedUrl.trim()
            serviceId == RemoteServiceId.S3 && tier1LocalUrl.isBlank() && effectiveS3Bucket.isNotBlank() ->
                "https://s3.${s3Region.trim().ifBlank { "us-east-1" }}.amazonaws.com"
            serviceId == RemoteServiceId.GPODDER &&
                tier1LocalUrl.isBlank() &&
                !podcastSyncProvider.equals("NEXTCLOUD_GPODDERSYNC", ignoreCase = true) ->
                "https://gpodder.net"
            serviceId == RemoteServiceId.LISTENBRAINZ &&
                tier1LocalUrl.isBlank() &&
                !listenBrainzBackend.equals("MALOJA", ignoreCase = true) ->
                "https://api.listenbrainz.org"
            else -> if (serviceId == RemoteServiceId.LISTENBRAINZ &&
                listenBrainzBackend.equals("MALOJA", ignoreCase = true)
            ) "" else serviceId.defaultHostedUrl
        }

    val hasTier2Endpoint: Boolean
        get() = when (serviceId) {
            RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX,
            RemoteServiceId.ONEDRIVE,
            RemoteServiceId.BOX,
            RemoteServiceId.GEMINI_CLOUD -> true
            RemoteServiceId.S3,
            RemoteServiceId.GPODDER,
            RemoteServiceId.LISTENBRAINZ -> effectiveTier2Url.isNotBlank()
            else -> tier2HostedUrl.isNotBlank()
        }

    val hasAnyEndpoint: Boolean
        get() = hasTier1Endpoint || effectiveTier2Url.isNotBlank()

    val hasSavedCredentials: Boolean
        get() = when (serviceId) {
            RemoteServiceId.IMMICH ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) && apiKeyOrToken.isNotBlank()
            RemoteServiceId.SMB ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (username.isNotBlank() || password.isNotBlank() || allowKeylessLocalAuth)
            RemoteServiceId.SFTP ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    username.isNotBlank() &&
                    (password.isNotBlank() || sshPrivateKeyPem.isNotBlank())
            RemoteServiceId.FTPS ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (username.isNotBlank() || password.isNotBlank() || allowKeylessLocalAuth)
            RemoteServiceId.WEBDAV ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() || username.isNotBlank() || password.isNotBlank() || allowKeylessLocalAuth)
            RemoteServiceId.NEXTCLOUD ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    username.isNotBlank() &&
                    (password.isNotBlank() || apiKeyOrToken.isNotBlank())
            RemoteServiceId.SELF_HOSTED_LLM ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() ||
                        password.isNotBlank() ||
                        allowKeylessLocalAuth ||
                        (hasTier1Endpoint && tier2HostedUrl.isBlank()))
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.FASTER_WHISPER,
            RemoteServiceId.OPENAI_COMPATIBLE ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() ||
                        password.isNotBlank() ||
                        allowKeylessLocalAuth ||
                        (serviceId.isSelfHostedAi && hasTier1Endpoint && tier2HostedUrl.isBlank()))
            RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX,
            RemoteServiceId.ONEDRIVE,
            RemoteServiceId.BOX ->
                apiKeyOrToken.isNotBlank() || (refreshToken.isNotBlank() && oauthClientId.isNotBlank())
            RemoteServiceId.S3 ->
                hasAnyEndpoint &&
                    effectiveS3Bucket.isNotBlank() &&
                    effectiveS3AccessKey.isNotBlank() &&
                    password.isNotBlank()
            RemoteServiceId.GEMINI_CLOUD ->
                apiKeyOrToken.isNotBlank()
            RemoteServiceId.NAVIDROME ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() ||
                        (username.isNotBlank() && (password.isNotBlank() || allowKeylessLocalAuth)))
            RemoteServiceId.JELLYFIN ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) && apiKeyOrToken.isNotBlank()
            RemoteServiceId.AUDIOBOOKSHELF ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) && apiKeyOrToken.isNotBlank()
            RemoteServiceId.GPODDER ->
                hasAnyEndpoint && username.isNotBlank() && (password.isNotBlank() || apiKeyOrToken.isNotBlank())
            RemoteServiceId.LISTENBRAINZ ->
                hasAnyEndpoint && apiKeyOrToken.isNotBlank()
            RemoteServiceId.PAPERLESS_NGX ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() || (username.isNotBlank() && password.isNotBlank()))
            RemoteServiceId.OPDS ->
                (hasTier1Endpoint || tier2HostedUrl.isNotBlank()) &&
                    (apiKeyOrToken.isNotBlank() || (username.isNotBlank() && password.isNotBlank()) || allowKeylessLocalAuth)
        }

    /**
     * Returns true strictly when this service is enabled, holds valid credentials + endpoint,
     * satisfies BYOK opt-in if external cloud, and none of its owning [AppFeature] IDs are hidden.
     */
    fun isActivelyConfigured(settings: AppSettings): Boolean {
        if (!isEnabled || !hasSavedCredentials || !hasAnyEndpoint) return false
        if (serviceId.isCloudByok && !settings.isExternalCloudByokPermitted) return false
        return serviceId.featureIds.all { settings.isFeatureIdVisible(it) }
    }
}

/**
 * Additional saved server profile stored alongside the primary slot per [RemoteServiceId]
 * (e.g., multiple SMB NAS hosts, SFTP servers, WebDAV shares, or S3 buckets).
 */
data class SavedRemoteServerProfile(
    val profileId: String,
    val config: RemoteServiceConfig
)

/**
 * Pure-Kotlin lossless key-value codec for [RemoteServiceConfig] (avoids `org.json` so JVM unit tests run natively).
 */
object RemoteServiceConfigCodec {
    private const val RECORD_SEP = "\u001E"
    private const val KV_SEP = "\u001F"

    private fun escape(raw: String): String = buildString(raw.length) {
        raw.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '\u001E' -> append("\\u001E")
                '\u001F' -> append("\\u001F")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(ch)
            }
        }
    }

    private fun unescape(encoded: String): String = buildString(encoded.length) {
        var i = 0
        while (i < encoded.length) {
            val ch = encoded[i]
            if (ch == '\\' && i + 1 < encoded.length) {
                when {
                    encoded[i + 1] == '\\' -> {
                        append('\\'); i += 2; continue
                    }
                    encoded[i + 1] == 'n' -> {
                        append('\n'); i += 2; continue
                    }
                    encoded[i + 1] == 'r' -> {
                        append('\r'); i += 2; continue
                    }
                    encoded.startsWith("\\u001E", startIndex = i) -> {
                        append('\u001E'); i += 6; continue
                    }
                    encoded.startsWith("\\u001F", startIndex = i) -> {
                        append('\u001F'); i += 6; continue
                    }
                }
            }
            append(ch)
            i++
        }
    }

    fun serialize(config: RemoteServiceConfig): String {
        val entries = listOf(
            "enabled" to config.isEnabled.toString(),
            "label" to config.displayLabel,
            "t1" to config.tier1LocalUrl,
            "t2" to config.tier2HostedUrl,
            "probe" to config.probePathOverride,
            "key" to config.apiKeyOrToken,
            "refresh" to config.refreshToken,
            "user" to config.username,
            "pass" to config.password,
            "share" to config.domainOrShare,
            "smbDom" to config.smbDomain,
            "keyless" to config.allowKeylessLocalAuth.toString(),
            "model" to config.modelName,
            "imgModel" to config.imageModelName,
            "rpm" to config.rpmLimit.toString(),
            "dailyCap" to config.dailyRequestCap.toString(),
            "monthlyReqCap" to config.monthlyRequestCap.toString(),
            "dailyTokenCap" to config.dailyTokenCap.toString(),
            "tokenCap" to config.monthlyTokenCap.toString(),
            "dailyImgCap" to config.dailyImageCallCap.toString(),
            "monthlyImgCap" to config.monthlyImageCallCap.toString(),
            "updated" to config.updatedAtMs.toString(),
            "remoteRoot" to config.remoteRootPath,
            "sshKey" to config.sshPrivateKeyPem,
            "sshPass" to config.sshPrivateKeyPassphrase,
            "pinFp" to config.pinnedHostFingerprint,
            "ftpsImplicit" to config.ftpsImplicitTls.toString(),
            "smbPack" to config.smbThumbPackEnabled.toString(),
            "smbPackWrite" to config.smbWriteThumbPackToShare.toString(),
            "oauthClient" to config.oauthClientId,
            "oauthSecret" to config.oauthClientSecret,
            "tokenExp" to config.accessTokenExpiresAtMs.toString(),
            "oauthScopes" to config.oauthScopes,
            "oauthAcct" to config.oauthAccountEmailOrName,
            "oauthTenant" to config.oauthTenantId,
            "s3Region" to config.s3Region,
            "s3Bucket" to config.s3BucketName,
            "s3Prefix" to config.s3KeyPrefix,
            "s3PathStyle" to config.s3ForcePathStyle.toString(),
            "s3QuotaCap" to config.s3QuotaLimitBytes.toString(),
            "s3Session" to config.s3SessionToken,
            "customHdrs" to config.customHeadersRaw,
            "ndFolderId" to (config.navidromeMusicFolderId?.toString().orEmpty()),
            "jfUserId" to config.jellyfinUserId,
            "jfDevId" to config.jellyfinDeviceId,
            "absLibId" to config.absDefaultLibraryId,
            "podSyncProv" to config.podcastSyncProvider,
            "gpoDevId" to config.gpodderDeviceId,
            "lbBackend" to config.listenBrainzBackend,
            "classicTls" to config.useClassicalTlsFallback.toString(),
            "legacySshKex" to config.useLegacySshKex.toString(),
            "wolMac" to config.wolMacAddress,
            "wolBcast" to config.wolBroadcastAddress,
            "wolAuto" to config.wolAutoWakeBeforeJobs.toString(),
            "wolWait" to config.wolBootWaitSeconds.toString()
        )
        return entries.joinToString(RECORD_SEP) { (k, v) -> "$k$KV_SEP${escape(v)}" }
    }

    fun deserialize(serviceId: RemoteServiceId, raw: String): RemoteServiceConfig? {
        if (raw.isBlank()) return null
        val map = LinkedHashMap<String, String>()
        raw.split(RECORD_SEP).forEach { entry ->
            val sep = entry.indexOf(KV_SEP)
            if (sep > 0) {
                val key = entry.substring(0, sep)
                val value = unescape(entry.substring(sep + 1))
                map[key] = value
            }
        }
        if (map.isEmpty()) return null
        return RemoteServiceConfig(
            serviceId = serviceId,
            isEnabled = map["enabled"]?.toBooleanStrictOrNull() ?: false,
            displayLabel = map["label"]?.takeIf { it.isNotBlank() } ?: serviceId.displayName,
            tier1LocalUrl = map["t1"].orEmpty(),
            tier2HostedUrl = map["t2"].orEmpty(),
            probePathOverride = map["probe"].orEmpty(),
            apiKeyOrToken = map["key"].orEmpty(),
            refreshToken = map["refresh"].orEmpty(),
            username = map["user"].orEmpty(),
            password = map["pass"].orEmpty(),
            domainOrShare = map["share"].orEmpty(),
            smbDomain = map["smbDom"].orEmpty(),
            allowKeylessLocalAuth = map["keyless"]?.toBooleanStrictOrNull() ?: false,
            modelName = map["model"].orEmpty(),
            imageModelName = map["imgModel"].orEmpty(),
            rpmLimit = (map["rpm"]?.toIntOrNull() ?: 15).coerceIn(1, 600),
            dailyRequestCap = (map["dailyCap"]?.toIntOrNull() ?: 0).coerceAtLeast(0),
            monthlyRequestCap = (map["monthlyReqCap"]?.toIntOrNull() ?: 0).coerceAtLeast(0),
            dailyTokenCap = (map["dailyTokenCap"]?.toLongOrNull() ?: 0L).coerceAtLeast(0L),
            monthlyTokenCap = (map["tokenCap"]?.toLongOrNull() ?: 0L).coerceAtLeast(0L),
            dailyImageCallCap = (map["dailyImgCap"]?.toIntOrNull() ?: 0).coerceAtLeast(0),
            monthlyImageCallCap = (map["monthlyImgCap"]?.toIntOrNull() ?: 0).coerceAtLeast(0),
            updatedAtMs = map["updated"]?.toLongOrNull() ?: 0L,
            remoteRootPath = map["remoteRoot"].orEmpty(),
            sshPrivateKeyPem = map["sshKey"].orEmpty(),
            sshPrivateKeyPassphrase = map["sshPass"].orEmpty(),
            pinnedHostFingerprint = map["pinFp"].orEmpty(),
            ftpsImplicitTls = map["ftpsImplicit"]?.toBooleanStrictOrNull() ?: false,
            smbThumbPackEnabled = map["smbPack"]?.toBooleanStrictOrNull() ?: true,
            smbWriteThumbPackToShare = map["smbPackWrite"]?.toBooleanStrictOrNull() ?: false,
            oauthClientId = map["oauthClient"].orEmpty(),
            oauthClientSecret = map["oauthSecret"].orEmpty(),
            accessTokenExpiresAtMs = (map["tokenExp"]?.toLongOrNull() ?: 0L).coerceAtLeast(0L),
            oauthScopes = map["oauthScopes"].orEmpty(),
            oauthAccountEmailOrName = map["oauthAcct"].orEmpty(),
            oauthTenantId = map["oauthTenant"]?.takeIf { it.isNotBlank() } ?: "common",
            s3Region = map["s3Region"]?.takeIf { it.isNotBlank() } ?: "us-east-1",
            s3BucketName = map["s3Bucket"].orEmpty(),
            s3KeyPrefix = map["s3Prefix"].orEmpty(),
            s3ForcePathStyle = map["s3PathStyle"]?.toBooleanStrictOrNull() ?: true,
            s3QuotaLimitBytes = (map["s3QuotaCap"]?.toLongOrNull() ?: 0L).coerceAtLeast(0L),
            s3SessionToken = map["s3Session"].orEmpty(),
            customHeadersRaw = map["customHdrs"].orEmpty(),
            navidromeMusicFolderId = map["ndFolderId"]?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull(),
            jellyfinUserId = map["jfUserId"].orEmpty(),
            jellyfinDeviceId = map["jfDevId"].orEmpty(),
            absDefaultLibraryId = map["absLibId"].orEmpty(),
            podcastSyncProvider = map["podSyncProv"]?.takeIf { it.isNotBlank() } ?: "GPODDER_V2",
            gpodderDeviceId = map["gpoDevId"]?.takeIf { it.isNotBlank() } ?: "suite1337-android",
            listenBrainzBackend = map["lbBackend"]?.takeIf { it.isNotBlank() } ?: "LISTENBRAINZ",
            useClassicalTlsFallback = map["classicTls"]?.toBooleanStrictOrNull() ?: false,
            useLegacySshKex = map["legacySshKex"]?.toBooleanStrictOrNull() ?: false,
            wolMacAddress = map["wolMac"].orEmpty(),
            wolBroadcastAddress = map["wolBcast"].orEmpty(),
            wolAutoWakeBeforeJobs = map["wolAuto"]?.toBooleanStrictOrNull() ?: false,
            wolBootWaitSeconds = (map["wolWait"]?.toIntOrNull() ?: 45).coerceIn(10, 180)
        )
    }
}
