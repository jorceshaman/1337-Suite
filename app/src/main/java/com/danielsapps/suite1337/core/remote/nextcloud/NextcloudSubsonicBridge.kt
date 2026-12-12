package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId

/**
 * Pure-Kotlin 1-tap bridge mapping an active Nextcloud account into the OpenSubsonic client
 * (`RemoteServiceId.NAVIDROME`) pointing at `<root>/index.php/apps/music/subsonic`.
 *
 * Strictly clears `apiKeyOrToken` so `NavidromeApiClient` never mixes `apiKey` with `u`/`t`/`s`
 * query parameters (OpenSubsonic Error 43).
 */
object NextcloudSubsonicBridge {

    fun buildSubsonicConfigFromNextcloud(
        nextcloudConfig: RemoteServiceConfig,
        existingNavidromeConfig: RemoteServiceConfig? = null,
        nowMs: Long = System.currentTimeMillis()
    ): RemoteServiceConfig {
        require(nextcloudConfig.hasAnyEndpoint && nextcloudConfig.hasSavedCredentials) {
            "Nextcloud server address and credentials are required before bridging Nextcloud Music."
        }
        val tier1MusicUrl = nextcloudConfig.tier1LocalUrl.trim().takeIf { it.isNotBlank() }?.let {
            NextcloudUrlUtils.subsonicMusicEndpoint(it)
        }.orEmpty()
        val tier2MusicUrl = nextcloudConfig.tier2HostedUrl.trim().takeIf { it.isNotBlank() }?.let {
            NextcloudUrlUtils.subsonicMusicEndpoint(it)
        }.orEmpty()
        return (existingNavidromeConfig ?: RemoteServiceConfig(serviceId = RemoteServiceId.NAVIDROME)).copy(
            serviceId = RemoteServiceId.NAVIDROME,
            isEnabled = true,
            displayLabel = "Nextcloud Music",
            tier1LocalUrl = tier1MusicUrl,
            tier2HostedUrl = tier2MusicUrl,
            username = nextcloudConfig.username.trim(),
            password = nextcloudConfig.effectiveNextcloudSecret,
            apiKeyOrToken = "",
            allowKeylessLocalAuth = false,
            pinnedHostFingerprint = nextcloudConfig.pinnedHostFingerprint,
            updatedAtMs = nowMs
        )
    }
}
