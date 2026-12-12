package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.documents.OpdsUrlResolver
import com.danielsapps.suite1337.core.remote.immich.ImmichAuthHeaders
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinAuthHeaderBuilder
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeProtocol
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import java.util.Base64

internal object EndpointProbeRequestBuilder {
    fun buildProbeUrl(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        baseUrl: String
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val override = config.probePathOverride.trim()
        if (override.isNotEmpty()) {
            val path = if (override.startsWith("/")) override else "/$override"
            return "$cleanBase$path"
        }
        return when (serviceId) {
            RemoteServiceId.IMMICH -> "${cleanBase.removeSuffix("/api")}/api/server/ping"
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.OPENAI_COMPATIBLE ->
                if (cleanBase.endsWith("/v1")) "$cleanBase/models" else "$cleanBase/v1/models"
            RemoteServiceId.GEMINI_CLOUD -> "$cleanBase/v1beta/models"
            RemoteServiceId.GOOGLE_DRIVE -> "$cleanBase/about?fields=storageQuota"
            RemoteServiceId.DROPBOX -> "$cleanBase/users/get_space_usage"
            RemoteServiceId.ONEDRIVE -> "$cleanBase/me/drive?\$select=id,quota"
            RemoteServiceId.BOX -> "$cleanBase/users/me?fields=id,space_amount,space_used"
            RemoteServiceId.IOPAINT -> "$cleanBase/api/v1/server-config"
            RemoteServiceId.SNAPOTTER -> "$cleanBase/api/v1/pipelines"
            RemoteServiceId.FASTER_WHISPER ->
                if (cleanBase.endsWith("/v1")) "$cleanBase/models" else "$cleanBase/v1/models"
            RemoteServiceId.COMFYUI -> "$cleanBase/system_stats"
            RemoteServiceId.SD_WEBUI_FORGE -> "$cleanBase/sdapi/v1/memory"
            RemoteServiceId.NAVIDROME ->
                "${cleanBase.removeSuffix("/rest")}/rest/getOpenSubsonicExtensions" +
                    "?v=${NavidromeProtocol.SUBSONIC_API_VERSION}" +
                    "&f=${NavidromeProtocol.SUBSONIC_FORMAT}" +
                    "&c=${NavidromeProtocol.SUBSONIC_CLIENT_NAME}"
            RemoteServiceId.JELLYFIN ->
                if (config.apiKeyOrToken.isNotBlank()) "$cleanBase/System/Info" else "$cleanBase/System/Info/Public"
            RemoteServiceId.AUDIOBOOKSHELF -> {
                val absRoot = cleanBase.removeSuffix("/api")
                if (config.apiKeyOrToken.isNotBlank()) "$absRoot/api/me" else "$absRoot/ping"
            }
            RemoteServiceId.GPODDER -> {
                if (config.podcastSyncProvider.equals("NEXTCLOUD_GPODDERSYNC", ignoreCase = true)) {
                    val root = stripNextcloudKnownSuffix(cleanBase)
                    "$root/index.php/apps/gpoddersync/subscriptions"
                } else {
                    val user = config.username.trim()
                    if (user.isNotEmpty()) "$cleanBase/api/2/devices/$user.json" else cleanBase
                }
            }
            RemoteServiceId.LISTENBRAINZ -> {
                if (config.listenBrainzBackend.equals("MALOJA", ignoreCase = true)) {
                    val root = cleanBase.removeSuffix("/apis/mlj_1").removeSuffix("/apis/listenbrainz/1")
                    "$root/apis/listenbrainz/1/validate-token"
                } else {
                    "${cleanBase.removeSuffix("/1")}/1/validate-token"
                }
            }
            RemoteServiceId.NEXTCLOUD -> {
                val root = stripNextcloudKnownSuffix(cleanBase)
                if (config.username.isNotBlank() && (config.password.isNotBlank() || config.apiKeyOrToken.isNotBlank())) {
                    "$root/ocs/v2.php/cloud/capabilities?format=json"
                } else {
                    "$root/status.php"
                }
            }
            RemoteServiceId.PAPERLESS_NGX ->
                "${cleanBase.removeSuffix("/api")}/api/documents/?page_size=1"
            RemoteServiceId.OPDS ->
                OpdsUrlResolver.resolveRootFeedUrl(cleanBase, config)
            RemoteServiceId.S3,
            RemoteServiceId.SMB,
            RemoteServiceId.SFTP,
            RemoteServiceId.FTPS,
            RemoteServiceId.WEBDAV -> cleanBase
        }
    }

    fun attachAuthHeaders(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        conn: HttpURLConnection
    ) {
        val token = config.apiKeyOrToken.trim()
        when (serviceId) {
            RemoteServiceId.IMMICH -> {
                ImmichAuthHeaders.buildHeaders(config).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
            }
            RemoteServiceId.NAVIDROME -> {
                NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
            }
            RemoteServiceId.JELLYFIN -> {
                JellyfinAuthHeaderBuilder.buildHeaders(
                    config = config,
                    includeToken = config.apiKeyOrToken.isNotBlank()
                ).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
            }
            RemoteServiceId.AUDIOBOOKSHELF -> {
                NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
                if (token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer $token")
                }
            }
            RemoteServiceId.GPODDER -> {
                if (config.podcastSyncProvider.equals("NEXTCLOUD_GPODDERSYNC", ignoreCase = true)) {
                    conn.setRequestProperty("OCS-APIRequest", "true")
                }
                val secret = config.password.ifEmpty { config.apiKeyOrToken }
                if (config.username.isNotBlank() && secret.isNotEmpty()) {
                    val creds = "${config.username}:$secret".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                }
            }
            RemoteServiceId.LISTENBRAINZ -> {
                if (token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Token $token")
                }
            }
            RemoteServiceId.PAPERLESS_NGX -> {
                NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
                conn.setRequestProperty("Accept", "application/json; version=5")
                if (token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Token $token")
                } else if (config.username.isNotBlank() && config.password.isNotBlank()) {
                    val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                }
            }
            RemoteServiceId.OPDS -> {
                NavidromeCustomHeaders.parse(config.customHeadersRaw).forEach { (header, value) ->
                    conn.setRequestProperty(header, value)
                }
                conn.setRequestProperty(
                    "Accept",
                    "application/atom+xml, application/opds+json, application/xml, application/json;q=0.9, */*;q=0.8"
                )
                if (config.username.isNotBlank()) {
                    val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                } else if (token.isNotEmpty()) {
                    conn.setRequestProperty("X-API-Key", token)
                }
            }
            RemoteServiceId.GEMINI_CLOUD -> {
                if (token.isNotEmpty()) conn.setRequestProperty("x-goog-api-key", token)
            }
            RemoteServiceId.SELF_HOSTED_LLM -> {
                if (token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer $token")
                } else if (!config.allowKeylessLocalAuth &&
                    (config.username.isNotBlank() || config.password.isNotBlank())
                ) {
                    val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                }
            }
            RemoteServiceId.OPENAI_COMPATIBLE,
            RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX,
            RemoteServiceId.ONEDRIVE,
            RemoteServiceId.BOX -> {
                if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
            }
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.FASTER_WHISPER,
            RemoteServiceId.WEBDAV -> {
                if (token.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer $token")
                } else if (config.username.isNotBlank() || config.password.isNotBlank()) {
                    val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                }
            }
            RemoteServiceId.NEXTCLOUD -> {
                conn.setRequestProperty("OCS-APIRequest", "true")
                conn.setRequestProperty("Accept", "application/json")
                val secret = config.effectiveNextcloudSecret
                if (config.username.isNotBlank() && secret.isNotEmpty()) {
                    val creds = "${config.username}:$secret".toByteArray(StandardCharsets.UTF_8)
                    conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
                }
            }
            RemoteServiceId.S3,
            RemoteServiceId.SMB,
            RemoteServiceId.SFTP,
            RemoteServiceId.FTPS -> Unit
        }
    }

    fun stripNextcloudKnownSuffix(rawBase: String): String {
        val clean = rawBase.trim().trimEnd('/')
        val markers = listOf("/remote.php/", "/index.php/", "/ocs/", "/status.php")
        for (marker in markers) {
            val idx = clean.indexOf(marker, ignoreCase = true)
            if (idx > 0) return clean.substring(0, idx).trimEnd('/')
        }
        return clean
    }
}
