package com.danielsapps.suite1337.core.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.PremadeThumbDbSeeder
import com.danielsapps.suite1337.core.explorer.thumbs.PremadeThumbNormalizer
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.cloud.BoxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.CloudExplorerFileSystem
import com.danielsapps.suite1337.core.remote.cloud.DropboxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.GoogleDriveStorageClient
import com.danielsapps.suite1337.core.remote.cloud.OneDriveStorageClient
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.FtpsStorageClient
import com.danielsapps.suite1337.core.remote.protocols.ProtocolExplorerFileSystem
import com.danielsapps.suite1337.core.remote.protocols.SftpStorageClient
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

internal data class ExtraClientHandle(
    val profileId: String,
    val serviceId: RemoteServiceId,
    val mountId: String,
    val fileSystem: ExplorerFileSystem,
    val smbClient: SmbStorageClient? = null,
    val openStream: suspend (virtualPath: String, offsetBytes: Long) -> InputStream,
    val openRandomAccess: suspend (virtualPath: String) -> RemoteRandomAccessSource,
    val evict: () -> Unit
)

internal data class StorageServiceSpec(
    val serviceId: RemoteServiceId,
    val mountId: String,
    val scheme: String,
    val providerType: ExplorerProviderType,
    val shortLabel: String
)

/**
 * Remote mount spec registry, subtitle formatter, and universal `.1337thumbs.pack` v2 +
 * pre-made DB seeder builders extracted from [RemoteStorageCoordinator].
 */
internal object RemoteStorageMountSpecs {
    val SPECS = listOf(
        StorageServiceSpec(RemoteServiceId.SMB, SmbStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_SMB, ExplorerProviderType.SMB, "SMB"),
        StorageServiceSpec(RemoteServiceId.SFTP, SftpStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_SFTP, ExplorerProviderType.SFTP, "SFTP"),
        StorageServiceSpec(RemoteServiceId.FTPS, FtpsStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_FTPS, ExplorerProviderType.FTPS, "FTPS"),
        StorageServiceSpec(RemoteServiceId.WEBDAV, WebDavStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_WEBDAV, ExplorerProviderType.WEBDAV, "WebDAV"),
        StorageServiceSpec(RemoteServiceId.NEXTCLOUD, NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_NEXTCLOUD, ExplorerProviderType.NEXTCLOUD, "Nextcloud"),
        StorageServiceSpec(RemoteServiceId.GOOGLE_DRIVE, GoogleDriveStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_GOOGLE_DRIVE, ExplorerProviderType.GOOGLE_DRIVE, "Google Drive"),
        StorageServiceSpec(RemoteServiceId.DROPBOX, DropboxStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_DROPBOX, ExplorerProviderType.DROPBOX, "Dropbox"),
        StorageServiceSpec(RemoteServiceId.ONEDRIVE, OneDriveStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_ONEDRIVE, ExplorerProviderType.ONEDRIVE, "OneDrive"),
        StorageServiceSpec(RemoteServiceId.BOX, BoxStorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_BOX, ExplorerProviderType.BOX, "Box"),
        StorageServiceSpec(RemoteServiceId.S3, S3StorageClient.DEFAULT_MOUNT_ID, RemoteStreamUri.SCHEME_S3, ExplorerProviderType.S3, "S3")
    )

    val REMOTE_MOUNT_IDS: Set<String> = SPECS.map { it.mountId }.toSet()

    fun createUniversalThumbStore(fallbackCacheRootDir: File): UniversalFolderThumbPackStore =
        UniversalFolderThumbPackStore(
            fallbackCacheRootDir = fallbackCacheRootDir,
            v1LegacyDecoder = { raw ->
                runCatching { SmbThumbnailPackCache.decodePack(raw) }.getOrNull()?.entries?.values?.map { e ->
                    PackWriteItem(
                        fileName = e.fileName,
                        sourceSizeBytes = e.sourceSizeBytes,
                        sourceModifiedMs = e.sourceLastModifiedMs,
                        width = e.width,
                        height = e.height,
                        format = ThumbPackFormatCode.fromCode(e.format.code),
                        encodedBytes = e.encodedBytes
                    )
                }
            }
        )

    fun createPremadeThumbDbSeeder(
        appContext: Context?,
        packStore: UniversalFolderThumbPackStore
    ): PremadeThumbDbSeeder = PremadeThumbDbSeeder(
        packStore = packStore,
        normalizer = PremadeThumbNormalizer { raw, maxEdgePx ->
            val dims = FolderThumbPackCodec.parseImageDimensions(raw)
            if (FolderThumbPackCodec.isWebpBytes(raw) && dims != null && dims.first <= maxEdgePx && dims.second <= maxEdgePx) {
                return@PremadeThumbNormalizer raw to dims
            }
            if (appContext != null) {
                encodeToWebpWithAndroidBitmap(raw, maxEdgePx)?.let { return@PremadeThumbNormalizer it }
            }
            PremadeThumbDbSeeder.defaultNormalizer().normalize(raw, maxEdgePx)
        }
    )

    fun encodeToWebpWithAndroidBitmap(raw: ByteArray, maxEdgePx: Int): Pair<ByteArray, Pair<Int, Int>>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdgePx * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        var scaled: Bitmap? = null
        return try {
            val side = max(decoded.width, decoded.height)
            val target = if (side > maxEdgePx) {
                val scale = maxEdgePx.toFloat() / side.toFloat()
                val w = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                val h = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, w, h, true).also { scaled = it }
            } else decoded
            val out = ByteArrayOutputStream()
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else { @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP }
            if (!target.compress(fmt, 80, out)) return null
            out.toByteArray() to (target.width to target.height)
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded.recycle()
        }
    }

    fun formatMountSubtitle(
        ctx: Context?,
        spec: StorageServiceSpec,
        cfg: RemoteServiceConfig,
        snap: EndpointResolutionSnapshot?,
        hostLabel: String
    ): String {
        if (spec.serviceId.isOAuthConsumerCloud) {
            return when (snap?.state) {
                TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
                    if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_oauth_host, hostLabel) ?: "Connected • $hostLabel"
                    else ctx?.getString(R.string.remote_mount_sub_oauth_connected) ?: "Connected"
                TwoTierConnectionState.CONNECTING -> ctx?.getString(R.string.remote_mount_sub_connecting) ?: "Connecting…"
                TwoTierConnectionState.UNREACHABLE ->
                    if (snap.lastResolvedAtMs > 0L) {
                        if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_unreachable_host, hostLabel) ?: "Unreachable • $hostLabel"
                        else ctx?.getString(R.string.remote_mount_sub_unreachable) ?: "Unreachable"
                    } else if (hostLabel.isNotBlank()) {
                        ctx?.getString(R.string.remote_mount_sub_oauth_host, hostLabel) ?: "Connected • $hostLabel"
                    } else cfg.serviceId.displayName
                TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, null ->
                    if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_oauth_host, hostLabel) ?: "Connected • $hostLabel"
                    else cfg.serviceId.displayName
            }
        }
        return when (snap?.state) {
            TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ->
                if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_local_wifi_host, hostLabel) ?: "Local Wi-Fi Address • $hostLabel"
                else ctx?.getString(R.string.remote_mount_sub_local_wifi) ?: "Local Wi-Fi Address"
            TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
                if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_remote_web_host, hostLabel) ?: "Remote Web Address • $hostLabel"
                else ctx?.getString(R.string.remote_mount_sub_remote_web) ?: "Remote Web Address"
            TwoTierConnectionState.CONNECTING -> ctx?.getString(R.string.remote_mount_sub_connecting) ?: "Connecting…"
            TwoTierConnectionState.UNREACHABLE ->
                if (snap.lastResolvedAtMs > 0L) {
                    if (hostLabel.isNotBlank()) ctx?.getString(R.string.remote_mount_sub_unreachable_host, hostLabel) ?: "Unreachable • $hostLabel"
                    else ctx?.getString(R.string.remote_mount_sub_unreachable) ?: "Unreachable"
                } else hostLabel.ifBlank { cfg.serviceId.displayName }
            null -> hostLabel.ifBlank { cfg.serviceId.displayName }
        }
    }

    fun createExtraHandle(
        profile: SavedRemoteServerProfile,
        serverConfigRepository: ServerConfigRepository,
        endpointResolver: TwoTierEndpointResolver,
        transferPolicy: ServiceTransferPolicy,
        quotaMonitor: ServiceQuotaMonitor,
        smbSessionPool: SmbSessionPool,
        thumbPackCache: SmbThumbnailPackCache,
        mirroredThumbDbStoreProvider: (() -> com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore?)? = null,
        serverLabelProvider: ((String) -> String)? = null
    ): ExtraClientHandle? {
        val cfg = profile.config
        if (SPECS.none { it.serviceId == cfg.serviceId }) return null
        val mountId = RemoteStorageCoordinator.extraMountIdFor(cfg.serviceId, profile.profileId)
        val provider: suspend () -> RemoteServiceConfig? = { serverConfigRepository.getExtraProfile(profile.profileId)?.config }
        return when (cfg.serviceId) {
            RemoteServiceId.SMB -> {
                val c = SmbStorageClient(serverConfigRepository, endpointResolver, transferPolicy, quotaMonitor, smbSessionPool, thumbPackCache, mountId, configProvider = provider).also { client ->
                    client.mirroredThumbDbStoreProvider = mirroredThumbDbStoreProvider
                    client.serverLabelProvider = serverLabelProvider?.let { fn -> { fn(mountId) } }
                }
                ExtraClientHandle(profile.profileId, cfg.serviceId, mountId, SmbExplorerFileSystem(c, mountId, cfg.displayLabel), c, { p, o -> c.openInputStream(p, o) }, { p -> c.openRemoteRandomAccessSource(p) }, { smbSessionPool.evictAll() })
            }
            RemoteServiceId.SFTP -> {
                val c = SftpStorageClient(serverConfigRepository, endpointResolver, transferPolicy, quotaMonitor, mountId = mountId, configProvider = provider)
                ExtraClientHandle(profile.profileId, cfg.serviceId, mountId, ProtocolExplorerFileSystem(c), openStream = { p, o -> c.openInputStream(p, o) }, openRandomAccess = { p -> c.openRemoteRandomAccessSource(p) }, evict = { c.evictConnections() })
            }
            RemoteServiceId.FTPS -> {
                val c = FtpsStorageClient(serverConfigRepository, endpointResolver, transferPolicy, quotaMonitor, mountId = mountId, configProvider = provider)
                ExtraClientHandle(profile.profileId, cfg.serviceId, mountId, ProtocolExplorerFileSystem(c), openStream = { p, o -> c.openInputStream(p, o) }, openRandomAccess = { p -> c.openRemoteRandomAccessSource(p) }, evict = { c.evictConnections() })
            }
            RemoteServiceId.WEBDAV -> {
                val c = WebDavStorageClient(serverConfigRepository, endpointResolver, transferPolicy, quotaMonitor, mountId = mountId, configProvider = provider)
                ExtraClientHandle(profile.profileId, cfg.serviceId, mountId, ProtocolExplorerFileSystem(c), openStream = { p, o -> c.openInputStream(p, o) }, openRandomAccess = { p -> c.openRemoteRandomAccessSource(p) }, evict = { c.evictConnections() })
            }
            RemoteServiceId.S3 -> {
                val c = S3StorageClient(serverConfigRepository, endpointResolver, transferPolicy, quotaMonitor, mountId = mountId, configProvider = provider)
                ExtraClientHandle(profile.profileId, cfg.serviceId, mountId, CloudExplorerFileSystem(c), openStream = { p, o -> c.openInputStream(p, o) }, openRandomAccess = { p -> c.openRemoteRandomAccessSource(p) }, evict = { c.evictConnections() })
            }
            else -> null
        }
    }
}
