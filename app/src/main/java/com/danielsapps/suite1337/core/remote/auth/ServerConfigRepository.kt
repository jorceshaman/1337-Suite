package com.danielsapps.suite1337.core.remote.auth

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Encrypted server & BYOK credential vault backed by Android Keystore AES-256-GCM + DataStore.
 *
 * All URLs, API keys, refresh tokens, usernames, and passwords are serialized and encrypted as a
 * single authenticated ciphertext per [RemoteServiceId]. Orphaned ciphertext (e.g., if a user
 * restores app data without the original hardware Keystore key) is detected and purged cleanly
 * without crashing, notifying the UI via [orphanedServicesFlow].
 */
class ServerConfigRepository(
    private val vaultStore: EncryptedVaultStore,
    private val cipher: VaultCipher,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    constructor(context: Context) : this(
        vaultStore = DataStoreEncryptedVaultStore(context.applicationContext),
        cipher = AndroidKeystoreAesGcmCipher()
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val writeMutex = Mutex()
    private val saveGeneration = ConcurrentHashMap<RemoteServiceId, Long>()
    private val generationCounter = AtomicLong(0L)

    fun close() {
        scope.cancel()
    }

    private val initialConfigsLoaded = CompletableDeferred<Unit>()
    private val initialExtrasLoaded = CompletableDeferred<Unit>()

    private val _orphanedServices = MutableStateFlow<Set<RemoteServiceId>>(emptySet())
    val orphanedServicesFlow: StateFlow<Set<RemoteServiceId>> = _orphanedServices.asStateFlow()

    val configsFlow: StateFlow<Map<RemoteServiceId, RemoteServiceConfig>> =
        vaultStore.entriesFlow
            .catch { emit(emptyMap()) }
            .map { rawMap -> decodeAndCleanAll(rawMap) }
            .onEach { initialConfigsLoaded.complete(Unit) }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = defaultConfigMap()
            )

    val extraProfilesFlow: StateFlow<List<SavedRemoteServerProfile>> =
        vaultStore.entriesFlow
            .catch { emit(emptyMap()) }
            .map { rawMap -> decodeExtraProfiles(rawMap) }
            .onEach { initialExtrasLoaded.complete(Unit) }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )

    /** True once the first real DataStore snapshot has replaced the empty `initialValue` defaults. */
    val isInitialSnapshotLoaded: Boolean
        get() = initialConfigsLoaded.isCompleted && initialExtrasLoaded.isCompleted

    /**
     * Suspends until [configsFlow] / [extraProfilesFlow] hold the first real DataStore snapshot
     * (bounded by [timeoutMs]). Cold-start transfer reconciliation, WorkManager retries and the
     * 2-tier endpoint resolver call this so they never observe the empty default config map and
     * report a false `UNREACHABLE` right after launch / an APK update.
     *
     * @return `true` when the snapshot is loaded, `false` if the timeout elapsed.
     */
    suspend fun awaitInitialSnapshot(timeoutMs: Long = INITIAL_SNAPSHOT_TIMEOUT_MS): Boolean {
        if (isInitialSnapshotLoaded) return true
        return withTimeoutOrNull(timeoutMs) {
            initialConfigsLoaded.await()
            initialExtrasLoaded.await()
            true
        } ?: false
    }

    suspend fun awaitLoadedConfigs(): Map<RemoteServiceId, RemoteServiceConfig> {
        val rawMap = vaultStore.entriesFlow.first()
        return decodeAndCleanAll(rawMap)
    }

    suspend fun awaitLoadedExtraProfiles(): List<SavedRemoteServerProfile> {
        val rawMap = vaultStore.entriesFlow.first()
        return decodeExtraProfiles(rawMap)
    }

    suspend fun getExtraProfile(profileId: String): SavedRemoteServerProfile? =
        awaitLoadedExtraProfiles().firstOrNull { it.profileId == profileId }

    suspend fun saveExtraProfile(
        profileId: String,
        config: RemoteServiceConfig
    ): SavedRemoteServerProfile {
        val cleanId = profileId.trim().ifBlank { generateExtraProfileId() }
        return writeMutex.withLock {
            val normalized = normalizeConfigFields(config)
            val encrypted = cipher.encrypt(RemoteServiceConfigCodec.serialize(normalized))
            val existingKeys = vaultStore.entriesFlow.first().keys
                .filter { it.startsWith(EXTRA_KEY_PREFIX) && it.substringAfter("__") == cleanId }
            val targetKey = extraPrefKeyFor(normalized.serviceId, cleanId)
            existingKeys.filter { it != targetKey }.forEach { vaultStore.remove(it) }
            vaultStore.put(targetKey, encrypted)
            SavedRemoteServerProfile(cleanId, normalized)
        }
    }

    suspend fun removeExtraProfile(profileId: String) {
        val cleanId = profileId.trim()
        if (cleanId.isEmpty()) return
        writeMutex.withLock {
            val matching = vaultStore.entriesFlow.first().keys
                .filter { it.startsWith(EXTRA_KEY_PREFIX) && it.substringAfter("__") == cleanId }
            matching.forEach { vaultStore.remove(it) }
        }
    }

    /**
     * Saves an account from the guided Add Server flow.
     * - If [existingProfileId] is non-blank, updates that extra profile.
     * - If [forcePrimarySlot] is true or the primary slot for `config.serviceId` is empty, saves to the primary slot (returning `null` profileId).
     * - Otherwise creates a new extra profile (returning the generated `profileId`).
     */
    suspend fun upsertExplorerServerAccount(
        existingProfileId: String?,
        config: RemoteServiceConfig,
        forcePrimarySlot: Boolean = false
    ): Pair<String?, RemoteServiceConfig> {
        if (!existingProfileId.isNullOrBlank()) {
            val saved = saveExtraProfile(existingProfileId, config)
            return saved.profileId to saved.config
        }
        return writeMutex.withLock {
            val currentPrimary = getConfigLocked(config.serviceId)
            val primaryOccupied = !forcePrimarySlot &&
                (currentPrimary.isEnabled || currentPrimary.hasAnyEndpoint || currentPrimary.hasSavedCredentials)
            if (!primaryOccupied) {
                val saved = saveConfigLocked(config)
                null to saved
            } else {
                val newId = generateExtraProfileId()
                val normalized = normalizeConfigFields(config)
                val encrypted = cipher.encrypt(RemoteServiceConfigCodec.serialize(normalized))
                vaultStore.put(extraPrefKeyFor(normalized.serviceId, newId), encrypted)
                newId to normalized
            }
        }
    }

    suspend fun getConfig(serviceId: RemoteServiceId): RemoteServiceConfig {
        return awaitLoadedConfigs()[serviceId] ?: RemoteServiceConfig(serviceId)
    }

    suspend fun saveConfig(config: RemoteServiceConfig) {
        writeMutex.withLock {
            saveConfigLocked(config)
        }
    }

    suspend fun updateConfig(
        serviceId: RemoteServiceId,
        transform: (RemoteServiceConfig) -> RemoteServiceConfig
    ): RemoteServiceConfig {
        return writeMutex.withLock {
            val current = getConfigLocked(serviceId)
            saveConfigLocked(transform(current))
        }
    }

    suspend fun saveOAuthTokens(
        serviceId: RemoteServiceId,
        accessToken: String,
        refreshToken: String?,
        expiresAtMs: Long,
        scopes: String? = null,
        accountLabel: String? = null,
        enableService: Boolean = true
    ): RemoteServiceConfig {
        return writeMutex.withLock {
            val current = getConfigLocked(serviceId)
            if (!enableService && (!current.isEnabled || current.refreshToken.isBlank())) {
                throw IllegalStateException("${serviceId.displayName} was disabled or disconnected during token refresh.")
            }
            val updated = current.copy(
                isEnabled = if (enableService) true else current.isEnabled,
                apiKeyOrToken = accessToken.trim(),
                refreshToken = refreshToken?.trim()?.takeIf { it.isNotBlank() } ?: current.refreshToken,
                accessTokenExpiresAtMs = expiresAtMs.coerceAtLeast(0L),
                oauthScopes = scopes?.trim()?.takeIf { it.isNotBlank() } ?: current.oauthScopes,
                oauthAccountEmailOrName = accountLabel?.trim()?.takeIf { it.isNotBlank() } ?: current.oauthAccountEmailOrName
            )
            saveConfigLocked(updated)
        }
    }

    suspend fun disconnectOAuthTokens(
        serviceId: RemoteServiceId,
        clearClientCredentials: Boolean = false
    ): RemoteServiceConfig {
        return writeMutex.withLock {
            val current = getConfigLocked(serviceId)
            val updated = current.copy(
                isEnabled = false,
                apiKeyOrToken = "",
                refreshToken = "",
                accessTokenExpiresAtMs = 0L,
                oauthAccountEmailOrName = "",
                oauthClientId = if (clearClientCredentials) "" else current.oauthClientId,
                oauthClientSecret = if (clearClientCredentials) "" else current.oauthClientSecret
            )
            saveConfigLocked(updated)
        }
    }

    private suspend fun getConfigLocked(serviceId: RemoteServiceId): RemoteServiceConfig {
        val rawMap = vaultStore.entriesFlow.first()
        return decodeAndCleanAll(rawMap)[serviceId] ?: RemoteServiceConfig(serviceId)
    }

    private suspend fun saveConfigLocked(config: RemoteServiceConfig): RemoteServiceConfig {
        val normalized = normalizeConfigFields(config)
        val serialized = RemoteServiceConfigCodec.serialize(normalized)
        val encrypted = cipher.encrypt(serialized)
        saveGeneration[config.serviceId] = generationCounter.incrementAndGet()
        vaultStore.put(prefKeyFor(config.serviceId), encrypted)
        _orphanedServices.update { it - config.serviceId }
        return normalized
    }

    private fun normalizeConfigFields(config: RemoteServiceConfig): RemoteServiceConfig =
        config.copy(
            displayLabel = config.displayLabel.trim().ifBlank { config.serviceId.displayName },
            tier1LocalUrl = config.tier1LocalUrl.trim(),
            tier2HostedUrl = config.tier2HostedUrl.trim(),
            probePathOverride = config.probePathOverride.trim(),
            apiKeyOrToken = config.apiKeyOrToken.trim(),
            refreshToken = config.refreshToken.trim(),
            username = config.username.trim(),
            domainOrShare = config.domainOrShare.trim(),
            smbDomain = config.smbDomain.trim(),
            modelName = config.modelName.trim(),
            imageModelName = config.imageModelName.trim(),
            rpmLimit = config.rpmLimit.coerceIn(1, 600),
            dailyRequestCap = config.dailyRequestCap.coerceAtLeast(0),
            monthlyRequestCap = config.monthlyRequestCap.coerceAtLeast(0),
            dailyTokenCap = config.dailyTokenCap.coerceAtLeast(0L),
            monthlyTokenCap = config.monthlyTokenCap.coerceAtLeast(0L),
            dailyImageCallCap = config.dailyImageCallCap.coerceAtLeast(0),
            monthlyImageCallCap = config.monthlyImageCallCap.coerceAtLeast(0),
            updatedAtMs = clockMs(),
            remoteRootPath = config.remoteRootPath.trim(),
            sshPrivateKeyPem = config.sshPrivateKeyPem.trim(),
            pinnedHostFingerprint = config.pinnedHostFingerprint.trim(),
            oauthClientId = config.oauthClientId.trim(),
            oauthClientSecret = config.oauthClientSecret.trim(),
            accessTokenExpiresAtMs = config.accessTokenExpiresAtMs.coerceAtLeast(0L),
            oauthScopes = config.oauthScopes.trim(),
            oauthAccountEmailOrName = config.oauthAccountEmailOrName.trim(),
            oauthTenantId = config.oauthTenantId.trim().ifBlank { "common" },
            s3Region = config.s3Region.trim().ifBlank { "us-east-1" },
            s3BucketName = config.s3BucketName.trim(),
            s3KeyPrefix = config.s3KeyPrefix.trim().trim('/'),
            s3QuotaLimitBytes = config.s3QuotaLimitBytes.coerceAtLeast(0L),
            s3SessionToken = config.s3SessionToken.trim(),
            jellyfinUserId = config.jellyfinUserId.trim(),
            jellyfinDeviceId = config.jellyfinDeviceId.trim(),
            absDefaultLibraryId = config.absDefaultLibraryId.trim(),
            podcastSyncProvider = config.podcastSyncProvider.trim().ifBlank { "GPODDER_V2" },
            gpodderDeviceId = config.gpodderDeviceId.trim().ifBlank { "suite1337-android" },
            listenBrainzBackend = config.listenBrainzBackend.trim().ifBlank { "LISTENBRAINZ" },
            wolMacAddress = com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine
                .normalizeMacOrEmpty(config.wolMacAddress)
                .ifBlank { config.wolMacAddress.trim() },
            wolBroadcastAddress = config.wolBroadcastAddress.trim(),
            wolBootWaitSeconds = config.wolBootWaitSeconds.coerceIn(10, 180)
        )

    suspend fun setServiceEnabled(serviceId: RemoteServiceId, enabled: Boolean) {
        updateConfig(serviceId) { it.copy(isEnabled = enabled) }
    }

    suspend fun clearCredentials(serviceId: RemoteServiceId) {
        writeMutex.withLock {
            saveGeneration[serviceId] = generationCounter.incrementAndGet()
            vaultStore.remove(prefKeyFor(serviceId))
            _orphanedServices.update { it - serviceId }
        }
    }

    fun dismissOrphanedNotice(serviceId: RemoteServiceId? = null) {
        if (serviceId == null) {
            _orphanedServices.value = emptySet()
        } else {
            _orphanedServices.update { it - serviceId }
        }
    }

    private fun decodeAndCleanAll(rawMap: Map<String, String>): Map<RemoteServiceId, RemoteServiceConfig> {
        val result = defaultConfigMap().toMutableMap()
        val orphanedToPurge = mutableListOf<Triple<RemoteServiceId, String, Long>>()

        RemoteServiceId.entries.forEach { serviceId ->
            val key = prefKeyFor(serviceId)
            val encoded = rawMap[key] ?: return@forEach
            val genBefore = saveGeneration[serviceId] ?: 0L
            when (val decrypted = cipher.decrypt(encoded)) {
                is VaultDecryptResult.Plaintext -> {
                    val parsed = RemoteServiceConfigCodec.deserialize(serviceId, decrypted.value)
                    if (parsed != null) {
                        result[serviceId] = parsed
                    } else {
                        orphanedToPurge += Triple(serviceId, encoded, genBefore)
                    }
                }
                VaultDecryptResult.OrphanedOrCorrupt -> {
                    orphanedToPurge += Triple(serviceId, encoded, genBefore)
                }
                VaultDecryptResult.Unavailable -> {
                    // Transient Keystore failure: leave ciphertext untouched and do not mark orphaned.
                }
            }
        }

        if (orphanedToPurge.isNotEmpty()) {
            val freshOrphans = orphanedToPurge.filter { (serviceId, _, genBefore) ->
                (saveGeneration[serviceId] ?: 0L) == genBefore
            }
            if (freshOrphans.isNotEmpty()) {
                _orphanedServices.update { current -> current + freshOrphans.map { it.first } }
            }
            scope.launch {
                writeMutex.withLock {
                    orphanedToPurge.forEach { (serviceId, expectedEncoded, genBefore) ->
                        if ((saveGeneration[serviceId] ?: 0L) == genBefore) {
                            runCatching { vaultStore.removeIfEquals(prefKeyFor(serviceId), expectedEncoded) }
                        }
                    }
                }
            }
        }
        return result
    }

    private fun decodeExtraProfiles(rawMap: Map<String, String>): List<SavedRemoteServerProfile> {
        val out = ArrayList<SavedRemoteServerProfile>()
        val orphanedToPurge = mutableListOf<Pair<String, String>>()
        rawMap.forEach { (key, encoded) ->
            if (!key.startsWith(EXTRA_KEY_PREFIX)) return@forEach
            val body = key.removePrefix(EXTRA_KEY_PREFIX)
            val sep = body.indexOf("__")
            if (sep <= 0 || sep + 2 >= body.length) {
                orphanedToPurge += key to encoded
                return@forEach
            }
            val serviceId = RemoteServiceId.fromId(body.substring(0, sep))
            val profileId = body.substring(sep + 2)
            if (serviceId == null || profileId.isBlank()) {
                orphanedToPurge += key to encoded
                return@forEach
            }
            when (val decrypted = cipher.decrypt(encoded)) {
                is VaultDecryptResult.Plaintext -> {
                    val parsed = RemoteServiceConfigCodec.deserialize(serviceId, decrypted.value)
                    if (parsed != null) {
                        out += SavedRemoteServerProfile(profileId, parsed)
                    } else {
                        orphanedToPurge += key to encoded
                    }
                }
                VaultDecryptResult.OrphanedOrCorrupt -> orphanedToPurge += key to encoded
                VaultDecryptResult.Unavailable -> Unit
            }
        }
        if (orphanedToPurge.isNotEmpty()) {
            scope.launch {
                writeMutex.withLock {
                    orphanedToPurge.forEach { (k, expected) ->
                        runCatching { vaultStore.removeIfEquals(k, expected) }
                    }
                }
            }
        }
        return out.sortedWith(compareBy({ it.config.serviceId.id }, { it.config.displayLabel.lowercase() }, { it.profileId }))
    }

    companion object {
        const val DATASTORE_NAME = "remote_server_vault"
        const val INITIAL_SNAPSHOT_TIMEOUT_MS = 10_000L
        private const val KEY_PREFIX = "svc_cfg_"
        private const val EXTRA_KEY_PREFIX = "svc_extra_"

        fun prefKeyFor(serviceId: RemoteServiceId): String = "$KEY_PREFIX${serviceId.id}"

        fun extraPrefKeyFor(serviceId: RemoteServiceId, profileId: String): String =
            "$EXTRA_KEY_PREFIX${serviceId.id}__$profileId"

        fun generateExtraProfileId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

        fun defaultConfigMap(): Map<RemoteServiceId, RemoteServiceConfig> =
            RemoteServiceId.entries.associateWith { RemoteServiceConfig(serviceId = it) }
    }
}
