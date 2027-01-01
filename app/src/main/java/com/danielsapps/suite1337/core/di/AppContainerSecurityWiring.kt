package com.danielsapps.suite1337.core.di

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerFsThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.LegacyAppCacheThumbnailMigrator
import com.danielsapps.suite1337.core.explorer.thumbs.SmbFolderThumbPackBackend
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier
import com.danielsapps.suite1337.core.security.filecrypto.FileCryptoBatchCoordinator
import com.danielsapps.suite1337.core.security.filecrypto.FileCryptoKeyManager
import com.danielsapps.suite1337.core.security.keepass.KeePassBiometricQuickUnlockStore
import com.danielsapps.suite1337.core.security.keepass.KeePassVaultRepository
import com.danielsapps.suite1337.core.security.keepass.SensitiveClipboardController
import com.danielsapps.suite1337.core.security.keepass.autofill.KeePassAutofillComponentController
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory handoff buffer for launching editors pre-populated with single or multiple URIs
 * selected from the Gallery, Full-Screen Media Viewer, or incoming Android Share Intents.
 */
class GallerySelectionHolder {
    private val pendingUrisRef = AtomicReference<List<Uri>>(emptyList())
    private val pendingScannerUrisRef = AtomicReference<List<Uri>>(emptyList())

    fun setPendingScannerUris(uris: List<Uri>) { pendingScannerUrisRef.set(uris) }
    fun consumePendingScannerUris(): List<Uri> = pendingScannerUrisRef.getAndSet(emptyList())

    private var pendingLayerOverlayUri: Uri? = null
    private var pendingIOPaintPrompts: Pair<String, String>? = null

    fun setPendingIOPaintPrompts(positive: String, negative: String) { pendingIOPaintPrompts = positive to negative }
    fun consumePendingIOPaintPrompts(): Pair<String, String>? = pendingIOPaintPrompts.also { pendingIOPaintPrompts = null }

    private val _incomingShareUris = MutableStateFlow<List<Uri>>(emptyList())
    val incomingShareUris: StateFlow<List<Uri>> = _incomingShareUris.asStateFlow()

    private val _pendingRoute = MutableStateFlow<String?>(null)
    val pendingRoute: StateFlow<String?> = _pendingRoute.asStateFlow()

    fun setPendingUris(uris: List<Uri>) { pendingUrisRef.set(uris) }
    fun consumePendingUris(): List<Uri> = pendingUrisRef.getAndSet(emptyList())

    fun setPendingLayerOverlayUri(uri: Uri?) { pendingLayerOverlayUri = uri }
    fun consumePendingLayerOverlayUri(): Uri? = pendingLayerOverlayUri.also { pendingLayerOverlayUri = null }

    fun postIncomingShare(uris: List<Uri>) { if (uris.isNotEmpty()) _incomingShareUris.value = uris }
    fun clearIncomingShare() { _incomingShareUris.value = emptyList() }
    fun postPendingRoute(route: String?) { if (!route.isNullOrBlank()) _pendingRoute.value = route }
    fun clearPendingRoute() { _pendingRoute.value = null }
}

data class QueueBadgeSummary(
    val runningCount: Int = 0,
    val queuedCount: Int = 0,
    val activeCount: Int = 0
)

/**
 * Lazy DI wiring for KeePass `.kdbx` Password & TOTP Vault, opt-in `AutofillService`,
 * `.1337enc` Post-Quantum File Crypto, Detached Signature Verifier, and startup helpers
 * extracted from [AppContainer] to keep it comfortably under 800 lines.
 */
internal class AppContainerSecurityWiring(
    private val appContext: Context,
    private val host: AppContainer
) {
    private val keePassRepoLazy = lazy {
        KeePassVaultRepository(
            mountRegistry = host.mountRegistry,
            biometricStore = KeePassBiometricQuickUnlockStore(host.secretVault),
            clipboardController = SensitiveClipboardController(appContext)
        )
    }
    val keePassVaultRepository: KeePassVaultRepository get() = keePassRepoLazy.value
    val isKeePassRepositoryInitialized: Boolean get() = keePassRepoLazy.isInitialized()

    val keePassAutofillComponentController: KeePassAutofillComponentController by lazy {
        KeePassAutofillComponentController(appContext)
    }

    val fileCryptoKeyManager: FileCryptoKeyManager by lazy {
        FileCryptoKeyManager(host.secretVault)
    }

    val fileCryptoBatchCoordinator: FileCryptoBatchCoordinator by lazy {
        FileCryptoBatchCoordinator(
            mountRegistry = host.mountRegistry,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            historyManager = host.transferConversionHistoryManager
        )
    }

    val detachedSignatureVerifier: DetachedSignatureVerifier by lazy {
        DetachedSignatureVerifier()
    }

    suspend fun warmRemoteService(cfg: RemoteServiceConfig) {
        val snap = runCatching { host.twoTierEndpointResolver.resolve(cfg.serviceId, cfg) }.getOrNull()
        val reachable = snap?.state?.isReachable == true
        when {
            cfg.serviceId == RemoteServiceId.IMMICH && cfg.hasSavedCredentials && reachable ->
                runCatching { host.immichApiClient.fetchAndPublishQuota() }
            cfg.serviceId == RemoteServiceId.NAVIDROME && cfg.hasSavedCredentials && reachable && !host.navidromeAuthCircuitBreaker.isTripped -> {
                runCatching { host.navidromeApiClient.getOpenSubsonicExtensions(cfg) }
                runCatching { host.navidromeOfflineCacheManager.publishQuotaToMonitor() }
                runCatching { host.navidromeInteractionSyncManager.flushPendingQueue() }
            }
            cfg.serviceId == RemoteServiceId.JELLYFIN && cfg.hasSavedCredentials && reachable -> {
                runCatching { host.jellyfinOfflineDownloadManager.publishQuotaToMonitor() }
                runCatching { host.jellyfinProgressSyncManager.flushPendingQueue() }
            }
            cfg.serviceId == RemoteServiceId.AUDIOBOOKSHELF && cfg.hasSavedCredentials && reachable -> {
                runCatching { host.audiobookshelfOfflineCacheManager.publishQuotaToMonitor() }
                runCatching { host.audiobookshelfSessionSyncManager.flushPendingQueue() }
            }
            cfg.serviceId == RemoteServiceId.LISTENBRAINZ && cfg.hasSavedCredentials && reachable ->
                runCatching { host.listenBrainzScrobbleManager.flushPendingQueue() }
            cfg.serviceId == RemoteServiceId.GPODDER && cfg.hasSavedCredentials && reachable ->
                runCatching { host.gpodderSyncEngine.syncNow() }
            cfg.serviceId == RemoteServiceId.IOPAINT && cfg.hasSavedCredentials && reachable ->
                runCatching { host.iopaintApiClient.fetchServerCapabilities() }
            cfg.serviceId == RemoteServiceId.SNAPOTTER && cfg.hasSavedCredentials && reachable ->
                runCatching { host.snapOtterApiClient.fetchCapabilities() }
            cfg.serviceId == RemoteServiceId.COMFYUI && cfg.hasSavedCredentials && reachable ->
                runCatching { host.comfyUiApiClient.fetchSystemStats() }
            cfg.serviceId == RemoteServiceId.SD_WEBUI_FORGE && cfg.hasSavedCredentials && reachable ->
                runCatching { host.sdWebUiForgeApiClient.fetchMemoryStats() }
            cfg.serviceId.supportsExplorerMount && cfg.hasSavedCredentials && (reachable || cfg.serviceId.isOAuthConsumerCloud) ->
                runCatching { host.remoteStorageCoordinator.refreshQuotaForService(cfg.serviceId) }
        }
    }

    suspend fun runLegacyThumbCacheMigration() {
        LegacyAppCacheThumbnailMigrator.runAndroidStartupMigration(
            appContext,
            host.remoteStorageCoordinator.universalThumbPackStore,
            { host.appSettingsPreferences.awaitLoadedSettings().hasCompletedAppCacheThumbPurgeV1 },
            { host.appSettingsPreferences.setHasCompletedAppCacheThumbPurgeV1(true) },
            {
                if (host.isWideFormatImageLoaderInitialized) runCatching { host.wideFormatImageLoader.diskCache?.clear() }
                if (host.isRemoteImageLoaderInitialized) runCatching { host.remoteImageLoader.diskCache?.clear() }
            },
            { host.appSettingsPreferences.awaitLoadedSettings().allowMobileDataTransfers },
            { host.networkChangeMonitor.topologyFlow.value.let { !it.isUnmetered && !it.hasLanOrVpn } },
            { uri ->
                val p = RemoteStreamUri.parse(uri) ?: return@runAndroidStartupMigration null
                val b = host.remoteStorageCoordinator.smbClientForMountId(p.mountId)?.let { SmbFolderThumbPackBackend(it, p.virtualPath) }
                    ?: host.remoteStorageCoordinator.fileSystemForMountId(p.mountId)?.let { ExplorerFsThumbPackBackend(it, p.virtualPath) }
                    ?: return@runAndroidStartupMigration null
                "${p.mountId}::${p.virtualPath}" to b
            }
        )
    }
}
