package com.danielsapps.suite1337.ui.remote.onboarding

import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinAuthHeaderBuilder
import com.danielsapps.suite1337.core.remote.network.DefaultNetworkEndpointProber
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure draft state for the guided Root Explorer-style Add / Edit Server dialog.
 */
data class GuidedServerDraft(
    val serviceId: RemoteServiceId = RemoteServiceId.SMB,
    val existingProfileId: String? = null,
    val forcePrimarySlot: Boolean = false,
    val serverInput: String = "",
    val displayName: String = "",
    val lastAutoDisplayName: String = "",
    val username: String = "",
    val password: String = "",
    val apiKeyOrToken: String = "",
    val guestAnonymous: Boolean = false,
    val smbDomain: String = "",
    val optionalShare: String = "",
    val customPortText: String = "",
    val tier2RemoteUrl: String = "",
    val optionalSubPath: String = "",
    val ftpsImplicitTls: Boolean = false,
    val s3BucketName: String = "",
    val wolMacAddress: String = "",
    val wolBroadcastAddress: String = ""
) {
    fun buildNormalizedConfig(base: RemoteServiceConfig? = null): RemoteServiceConfig {
        val portOverride = customPortText.trim().toIntOrNull()?.takeIf { it in 1..65535 }
        val rawServer = serverInput.trim()
        val normT1 = if (rawServer.isNotEmpty()) {
            SmartEndpointNormalizer.normalize(
                serviceId = serviceId,
                rawInput = rawServer,
                tier = 1,
                ftpsImplicitTls = ftpsImplicitTls,
                customPortOverride = portOverride
            )
        } else null

        val tier1Url = when {
            serviceId == RemoteServiceId.SMB && rawServer.isNotEmpty() -> {
                SmartEndpointNormalizer.buildSmbConfigUrl(
                    rawHost = rawServer,
                    port = portOverride,
                    startingShare = optionalShare,
                    subPath = optionalSubPath
                )
            }
            normT1?.isValid == true -> normT1.normalizedUrl
            else -> rawServer
        }

        val rawT2 = tier2RemoteUrl.trim()
        val normT2 = if (rawT2.isNotEmpty()) {
            SmartEndpointNormalizer.normalize(
                serviceId = serviceId,
                rawInput = rawT2,
                tier = 2,
                ftpsImplicitTls = ftpsImplicitTls
            ).takeIf { it.isValid }?.normalizedUrl ?: rawT2
        } else {
            ""
        }

        val resolvedShare = if (serviceId == RemoteServiceId.SMB) {
            optionalShare.trim().trim('/', '\\').ifBlank { normT1?.smbShareName.orEmpty() }
        } else {
            base?.domainOrShare.orEmpty()
        }

        val resolvedRootPath = if (serviceId == RemoteServiceId.SMB) {
            optionalSubPath.trim().trim('/', '\\').ifBlank { normT1?.smbSubPath.orEmpty() }
        } else {
            optionalSubPath.trim().ifBlank { base?.remoteRootPath.orEmpty() }
        }

        val effectiveLabel = displayName.trim()
            .ifBlank { normT1?.host.orEmpty() }
            .ifBlank { serviceId.displayName }

        val effectiveApiKey = when (serviceId) {
            RemoteServiceId.S3 -> username.trim()
            else -> apiKeyOrToken.trim()
        }

        return (base ?: RemoteServiceConfig(serviceId = serviceId)).copy(
            serviceId = serviceId,
            isEnabled = true,
            displayLabel = effectiveLabel,
            tier1LocalUrl = tier1Url,
            tier2HostedUrl = normT2,
            username = if (guestAnonymous) "" else username.trim(),
            password = if (guestAnonymous) "" else password,
            apiKeyOrToken = effectiveApiKey,
            domainOrShare = resolvedShare,
            smbDomain = smbDomain.trim(),
            allowKeylessLocalAuth = guestAnonymous || serviceId.isSelfHostedAi || serviceId == RemoteServiceId.OPDS,
            remoteRootPath = resolvedRootPath,
            ftpsImplicitTls = ftpsImplicitTls,
            s3BucketName = if (serviceId == RemoteServiceId.S3) s3BucketName.trim() else base?.s3BucketName.orEmpty(),
            wolMacAddress = wolMacAddress.trim(),
            wolBroadcastAddress = wolBroadcastAddress.trim()
        )
    }

    companion object {
        fun fromExisting(
            config: RemoteServiceConfig,
            profileId: String?,
            forcePrimarySlot: Boolean = false
        ): GuidedServerDraft {
            val rawHost = config.tier1LocalUrl.ifBlank { config.tier2HostedUrl }
            val mirror = SmartEndpointNormalizer.extractMirrorLabel(rawHost)
            val norm = if (rawHost.isNotBlank()) {
                SmartEndpointNormalizer.normalize(
                    serviceId = config.serviceId,
                    rawInput = rawHost,
                    tier = if (config.tier1LocalUrl.isNotBlank()) 1 else 2,
                    ftpsImplicitTls = config.ftpsImplicitTls
                )
            } else null
            return GuidedServerDraft(
                serviceId = config.serviceId,
                existingProfileId = profileId,
                forcePrimarySlot = forcePrimarySlot,
                serverInput = rawHost,
                displayName = config.displayLabel.takeIf { it.isNotBlank() && it != config.serviceId.displayName } ?: mirror,
                lastAutoDisplayName = mirror,
                username = if (config.serviceId == RemoteServiceId.S3) config.effectiveS3AccessKey else config.username,
                password = config.password,
                apiKeyOrToken = if (config.serviceId == RemoteServiceId.S3) "" else config.apiKeyOrToken,
                guestAnonymous = config.allowKeylessLocalAuth && config.username.isBlank() && config.password.isBlank(),
                smbDomain = config.smbDomain,
                optionalShare = if (config.serviceId == RemoteServiceId.SMB) {
                    config.domainOrShare.ifBlank { norm?.smbShareName.orEmpty() }
                } else "",
                customPortText = if (norm?.hadExplicitPort == true && norm.port != null) norm.port.toString() else "",
                tier2RemoteUrl = if (config.tier1LocalUrl.isNotBlank()) config.tier2HostedUrl else "",
                optionalSubPath = config.remoteRootPath,
                ftpsImplicitTls = config.ftpsImplicitTls,
                s3BucketName = config.s3BucketName,
                wolMacAddress = config.wolMacAddress,
                wolBroadcastAddress = config.wolBroadcastAddress
            )
        }
    }
}

sealed interface GuidedSaveOutcome {
    data class ConnectedAndSaved(
        val config: RemoteServiceConfig,
        val profileId: String?,
        val latencyMs: Long?
    ) : GuidedSaveOutcome

    data class UnreachablePromptSaveAnyway(
        val pendingConfig: RemoteServiceConfig,
        val probeTarget: String,
        val reason: String
    ) : GuidedSaveOutcome

    data class SavedOffline(
        val config: RemoteServiceConfig,
        val profileId: String?
    ) : GuidedSaveOutcome

    data class ValidationError(val messageKey: ValidationErrorKind) : GuidedSaveOutcome
}

enum class ValidationErrorKind {
    HOST_REQUIRED,
    S3_REQUIRED,
    CREDS_REQUIRED
}

/**
 * Coordinates the fast `2s` connection test, protocol fallbacks (`https://` -> `http://` for
 * WebDAV/Nextcloud, multi-port/path OPDS probing, optional Jellyfin/ABS login exchange), and
 * encrypted vault persistence for [GuidedAddServerDialog].
 */
class GuidedAddServerController(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val prober: EndpointProber = DefaultNetworkEndpointProber(),
    private val jellyfinApiClient: JellyfinApiClient? = null,
    private val audiobookshelfApiClient: AudiobookshelfApiClient? = null,
    private val onAfterSave: (suspend (serviceId: RemoteServiceId, profileId: String?, config: RemoteServiceConfig) -> Unit)? = null
) {

    fun savedTier1EndpointsSnapshot(): List<String> {
        val primary = serverConfigRepository.configsFlow.value.values.map { it.tier1LocalUrl }
        val extras = serverConfigRepository.extraProfilesFlow.value.map { it.config.tier1LocalUrl }
        return (primary + extras).filter { it.isNotBlank() }.distinct()
    }

    suspend fun testAndSave(
        draft: GuidedServerDraft,
        existingBaseConfig: RemoteServiceConfig? = null
    ): GuidedSaveOutcome {
        val rawServer = draft.serverInput.trim()
        if (rawServer.isEmpty()) {
            return GuidedSaveOutcome.ValidationError(ValidationErrorKind.HOST_REQUIRED)
        }
        if (draft.serviceId == RemoteServiceId.S3 &&
            (draft.s3BucketName.isBlank() || draft.username.isBlank() || draft.password.isBlank())
        ) {
            return GuidedSaveOutcome.ValidationError(ValidationErrorKind.S3_REQUIRED)
        }
        if (draft.serviceId == RemoteServiceId.SFTP &&
            draft.username.isBlank() &&
            existingBaseConfig?.sshPrivateKeyPem.isNullOrBlank()
        ) {
            return GuidedSaveOutcome.ValidationError(ValidationErrorKind.CREDS_REQUIRED)
        }

        var candidate = draft.buildNormalizedConfig(existingBaseConfig)
        val probeTarget = candidate.tier1LocalUrl.ifBlank { candidate.effectiveTier2Url }
        val tier = if (candidate.tier1LocalUrl.isNotBlank()) 1 else 2

        val probeResult = runFastProbeWithFallbacks(draft, candidate, tier, probeTarget)
        if (probeResult != null && probeResult.reachable) {
            if (tier == 1 && probeResult.targetUrl.isNotBlank()) {
                candidate = candidate.copy(tier1LocalUrl = probeResult.targetUrl)
            } else if (tier == 2 && probeResult.targetUrl.isNotBlank()) {
                candidate = candidate.copy(tier2HostedUrl = probeResult.targetUrl)
            }
            candidate = maybeExchangeMediaToken(candidate, draft)
            val (profileId, saved) = serverConfigRepository.upsertExplorerServerAccount(
                existingProfileId = draft.existingProfileId,
                config = candidate,
                forcePrimarySlot = draft.forcePrimarySlot
            )
            if (profileId == null) {
                runCatching { endpointResolver?.resolve(saved.serviceId, configOverride = saved) }
            }
            runCatching { onAfterSave?.invoke(saved.serviceId, profileId, saved) }
            return GuidedSaveOutcome.ConnectedAndSaved(
                config = saved,
                profileId = profileId,
                latencyMs = probeResult.latencyMs
            )
        }

        return GuidedSaveOutcome.UnreachablePromptSaveAnyway(
            pendingConfig = candidate,
            probeTarget = probeTarget,
            reason = probeResult?.message ?: "Timed out after 2s"
        )
    }

    suspend fun saveAnyway(
        existingProfileId: String?,
        config: RemoteServiceConfig,
        forcePrimarySlot: Boolean = false
    ): GuidedSaveOutcome.SavedOffline {
        val (profileId, saved) = serverConfigRepository.upsertExplorerServerAccount(
            existingProfileId = existingProfileId,
            config = config,
            forcePrimarySlot = forcePrimarySlot
        )
        runCatching { onAfterSave?.invoke(saved.serviceId, profileId, saved) }
        return GuidedSaveOutcome.SavedOffline(config = saved, profileId = profileId)
    }

    private suspend fun runFastProbeWithFallbacks(
        draft: GuidedServerDraft,
        config: RemoteServiceConfig,
        tier: Int,
        primaryTarget: String
    ): TierProbeOutcome? = withTimeoutOrNull(FAST_PROBE_TOTAL_MS) {
        val portOverride = draft.customPortText.trim().toIntOrNull()?.takeIf { it in 1..65535 }
        val candidates = if (config.serviceId == RemoteServiceId.WEBDAV ||
            config.serviceId == RemoteServiceId.NEXTCLOUD ||
            config.serviceId == RemoteServiceId.OPDS
        ) {
            SmartEndpointNormalizer.candidateProbeUrls(
                serviceId = config.serviceId,
                rawInput = draft.serverInput.trim(),
                tier = tier,
                customPortOverride = portOverride
            ).ifEmpty { listOf(primaryTarget) }
        } else {
            listOf(primaryTarget)
        }

        var lastOutcome: TierProbeOutcome? = null
        val perCandidateTimeoutMs = (FAST_PROBE_SINGLE_MS).coerceAtLeast(500)
        for (url in candidates) {
            try {
                val probeUrl = if (config.serviceId == RemoteServiceId.OPDS && config.remoteRootPath.isBlank()) {
                    url
                } else {
                    url
                }
                val outcome = prober.probe(
                    serviceId = config.serviceId,
                    config = config,
                    tier = tier,
                    baseUrl = probeUrl,
                    connectTimeoutMs = perCandidateTimeoutMs,
                    readTimeoutMs = perCandidateTimeoutMs
                )
                lastOutcome = outcome
                if (outcome.reachable) return@withTimeoutOrNull outcome
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastOutcome = TierProbeOutcome(tier, url, false, null, message = t.message ?: t.javaClass.simpleName)
            }
        }
        lastOutcome
    }

    private suspend fun maybeExchangeMediaToken(
        config: RemoteServiceConfig,
        draft: GuidedServerDraft
    ): RemoteServiceConfig {
        val baseUrl = config.tier1LocalUrl.ifBlank { config.effectiveTier2Url }
        if (config.apiKeyOrToken.isNotBlank() || draft.username.isBlank() || draft.password.isEmpty()) {
            return config
        }
        return when (config.serviceId) {
            RemoteServiceId.JELLYFIN -> {
                val client = jellyfinApiClient ?: return config
                runCatching {
                    val deviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(config.jellyfinDeviceId)
                    val session = client.authenticateByName(
                        rawBaseUrl = baseUrl,
                        username = draft.username.trim(),
                        password = draft.password,
                        deviceId = deviceId,
                        pinnedFingerprint = config.pinnedHostFingerprint,
                        customHeadersRaw = config.customHeadersRaw
                    )
                    config.copy(
                        apiKeyOrToken = session.accessToken,
                        jellyfinUserId = session.userId,
                        jellyfinDeviceId = deviceId,
                        password = ""
                    )
                }.getOrDefault(config)
            }
            RemoteServiceId.AUDIOBOOKSHELF -> {
                val client = audiobookshelfApiClient ?: return config
                runCatching {
                    val session = client.login(
                        rawBaseUrl = baseUrl,
                        username = draft.username.trim(),
                        password = draft.password,
                        pinnedFingerprint = config.pinnedHostFingerprint,
                        customHeadersRaw = config.customHeadersRaw
                    )
                    config.copy(
                        apiKeyOrToken = session.token,
                        username = session.username.ifBlank { draft.username.trim() },
                        absDefaultLibraryId = session.defaultLibraryId.ifBlank { config.absDefaultLibraryId },
                        password = ""
                    )
                }.getOrDefault(config)
            }
            else -> config
        }
    }

    companion object {
        const val FAST_PROBE_TOTAL_MS = 2_000L
        const val FAST_PROBE_SINGLE_MS = 1_500
    }
}
