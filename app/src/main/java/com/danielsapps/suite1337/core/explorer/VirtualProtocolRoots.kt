package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.cloud.BoxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.DropboxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.GoogleDriveStorageClient
import com.danielsapps.suite1337.core.remote.cloud.OneDriveStorageClient
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.protocols.FtpsStorageClient
import com.danielsapps.suite1337.core.remote.protocols.SftpStorageClient
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.settings.AppSettings

/**
 * Saved remote account row displayed inside virtual protocol-root Explorer tabs
 * (`smb://`, `sftp://`, `webdav://`, `cloud://`).
 */
data class VirtualServerAccountEntry(
    val key: String,
    val serviceId: RemoteServiceId,
    val profileId: String?,
    val mountId: String,
    val displayName: String,
    val hostLabel: String,
    val userLabel: String,
    val config: RemoteServiceConfig
)

/**
 * Pure-Kotlin definitions and resolution helpers for Root Explorer-style virtual server-list roots.
 */
object VirtualProtocolRoots {
    const val VIRTUAL_SMB = "virtual_root_smb"
    const val VIRTUAL_SFTP = "virtual_root_sftp"
    const val VIRTUAL_WEBDAV = "virtual_root_webdav"
    const val VIRTUAL_CLOUD = "virtual_root_cloud"

    private val ALL_VIRTUAL_ROOTS: Set<String> = setOf(
        VIRTUAL_SMB,
        VIRTUAL_SFTP,
        VIRTUAL_WEBDAV,
        VIRTUAL_CLOUD
    )

    fun isVirtualMountId(mountId: String?): Boolean =
        mountId != null && mountId in ALL_VIRTUAL_ROOTS

    fun schemeForVirtualMountId(mountId: String?): String? = when (mountId) {
        VIRTUAL_SMB -> "smb://"
        VIRTUAL_SFTP -> "sftp://"
        VIRTUAL_WEBDAV -> "webdav://"
        VIRTUAL_CLOUD -> "cloud://"
        else -> null
    }

    fun servicesForVirtualMountId(mountId: String?): List<RemoteServiceId> = when (mountId) {
        VIRTUAL_SMB -> listOf(RemoteServiceId.SMB)
        VIRTUAL_SFTP -> listOf(RemoteServiceId.SFTP, RemoteServiceId.FTPS, RemoteServiceId.WEBDAV)
        VIRTUAL_WEBDAV -> listOf(RemoteServiceId.WEBDAV, RemoteServiceId.NEXTCLOUD)
        VIRTUAL_CLOUD -> listOf(
            RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX,
            RemoteServiceId.ONEDRIVE,
            RemoteServiceId.BOX,
            RemoteServiceId.S3
        )
        else -> emptyList()
    }

    fun defaultServiceForVirtualMountId(mountId: String?): RemoteServiceId? = when (mountId) {
        VIRTUAL_SMB -> RemoteServiceId.SMB
        VIRTUAL_SFTP -> RemoteServiceId.SFTP
        VIRTUAL_WEBDAV -> RemoteServiceId.WEBDAV
        VIRTUAL_CLOUD -> RemoteServiceId.S3
        else -> null
    }

    fun primaryMountIdFor(serviceId: RemoteServiceId): String = when (serviceId) {
        RemoteServiceId.SMB -> SmbStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.SFTP -> SftpStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.FTPS -> FtpsStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.WEBDAV -> WebDavStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.NEXTCLOUD -> NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID
        RemoteServiceId.GOOGLE_DRIVE -> GoogleDriveStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.DROPBOX -> DropboxStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.ONEDRIVE -> OneDriveStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.BOX -> BoxStorageClient.DEFAULT_MOUNT_ID
        RemoteServiceId.S3 -> S3StorageClient.DEFAULT_MOUNT_ID
        else -> serviceId.id
    }

    fun buildAccountEntries(
        virtualMountId: String,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>,
        settings: AppSettings
    ): List<VirtualServerAccountEntry> {
        val allowedServices = servicesForVirtualMountId(virtualMountId)
            .filter { svc -> svc.featureIds.all { settings.isFeatureIdVisible(it) } }
            .toSet()
        if (allowedServices.isEmpty()) return emptyList()

        val out = ArrayList<VirtualServerAccountEntry>()
        allowedServices.forEach { svc ->
            val cfg = primaryConfigs[svc]
            if (cfg != null && (cfg.hasAnyEndpoint || cfg.hasSavedCredentials) && cfg.isEnabled) {
                out += toEntry(
                    profileId = null,
                    mountId = primaryMountIdFor(svc),
                    config = cfg
                )
            }
        }
        extraProfiles
            .filter { it.config.serviceId in allowedServices && it.config.isEnabled }
            .forEach { profile ->
                out += toEntry(
                    profileId = profile.profileId,
                    mountId = RemoteStorageCoordinator.extraMountIdFor(profile.config.serviceId, profile.profileId),
                    config = profile.config
                )
            }
        return out.sortedWith(compareBy({ it.serviceId.ordinal }, { it.displayName.lowercase() }))
    }

    private fun toEntry(
        profileId: String?,
        mountId: String,
        config: RemoteServiceConfig
    ): VirtualServerAccountEntry {
        val hostLabel = when {
            config.serviceId.isOAuthConsumerCloud -> config.oauthAccountEmailOrName.trim().ifBlank { config.serviceId.displayName }
            config.serviceId == RemoteServiceId.S3 -> buildString {
                val host = SmartEndpointNormalizer.extractMirrorLabel(config.tier1LocalUrl.ifBlank { config.effectiveTier2Url })
                if (host.isNotBlank()) append(host)
                val bucket = config.effectiveS3Bucket
                if (bucket.isNotBlank()) {
                    if (isNotEmpty()) append('/')
                    append(bucket)
                }
            }
            else -> SmartEndpointNormalizer.extractMirrorLabel(config.tier1LocalUrl.ifBlank { config.effectiveTier2Url })
                .ifBlank { config.tier1LocalUrl.ifBlank { config.effectiveTier2Url } }
        }
        val userLabel = when {
            config.serviceId.isOAuthConsumerCloud -> config.oauthAccountEmailOrName.trim()
            config.serviceId == RemoteServiceId.S3 -> config.effectiveS3AccessKey
            config.username.isNotBlank() -> config.username.trim()
            config.allowKeylessLocalAuth -> ""
            else -> ""
        }
        val title = config.displayLabel.takeIf { it.isNotBlank() && it != config.serviceId.displayName }
            ?: hostLabel.ifBlank { config.serviceId.displayName }
        return VirtualServerAccountEntry(
            key = mountId,
            serviceId = config.serviceId,
            profileId = profileId,
            mountId = mountId,
            displayName = title,
            hostLabel = hostLabel,
            userLabel = userLabel,
            config = config
        )
    }
}

data class ExplorerErrorCardActions(
    val isRemoteTab: Boolean,
    val showRetry: Boolean,
    val showEditServer: Boolean,
    val showChooseSafFolder: Boolean,
    val showAllowLocalNetwork: Boolean = false
)

/**
 * Determines which buttons appear inside the Explorer folder-error card:
 * remote tabs (`smb://`, `sftp://`, `ftps://`, `webdav://`, `cloud://`) show strictly
 * `Retry` and `Edit Server` (plus `Allow Local Network` on API 37 permission denial) —
 * never the local SAF `Choose Folder` button.
 */
fun resolveExplorerErrorCardActions(
    mountId: String,
    currentPath: String,
    mount: com.danielsapps.suite1337.core.explorer.fs.ExplorerMount?,
    errorMessage: com.danielsapps.suite1337.core.ui.UiText?
): ExplorerErrorCardActions {
    val isLocalNetPermError =
        errorMessage is com.danielsapps.suite1337.core.ui.UiText.StringResource &&
            errorMessage.id == com.danielsapps.suite1337.R.string.error_local_network_permission_required
    val isRemote = VirtualProtocolRoots.isVirtualMountId(mountId) ||
        RemoteStorageCoordinator.isRemoteMountId(mountId) ||
        mount?.providerType?.isLocal == false ||
        com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri.isRemoteUriString(currentPath) ||
        currentPath.startsWith("cloud://", ignoreCase = true) ||
        currentPath.startsWith("smb://", ignoreCase = true) ||
        currentPath.startsWith("sftp://", ignoreCase = true) ||
        currentPath.startsWith("ftps://", ignoreCase = true) ||
        currentPath.startsWith("webdav://", ignoreCase = true)
    if (isRemote) {
        return ExplorerErrorCardActions(
            isRemoteTab = true,
            showRetry = true,
            showEditServer = true,
            showChooseSafFolder = false,
            showAllowLocalNetwork = isLocalNetPermError
        )
    }
    val showSaf = mount?.providerType == com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.SAF_TREE ||
        mount?.isGrantValid == false ||
        (errorMessage is com.danielsapps.suite1337.core.ui.UiText.StringResource &&
            errorMessage.id == com.danielsapps.suite1337.R.string.error_saf_permission_denied)
    return ExplorerErrorCardActions(
        isRemoteTab = false,
        showRetry = true,
        showEditServer = false,
        showChooseSafFolder = showSaf,
        showAllowLocalNetwork = isLocalNetPermError
    )
}
