package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class CryptomatorVaultBookmark(
    val vaultId: String,
    val label: String,
    val backingMountId: String,
    val backingVaultPath: String,
    val exposeInAndroidSaf: Boolean = false,
    val addedAtMs: Long = System.currentTimeMillis()
) {
    val mountId: String
        get() = "$MOUNT_ID_PREFIX$vaultId"

    companion object {
        const val MOUNT_ID_PREFIX = "cryptomator_"
    }
}

object CryptomatorBookmarkCodec {
    private const val FIELD_SEP = "\u001F"

    fun parse(raw: String?): List<CryptomatorVaultBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence()
            .mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val parts = line.split(FIELD_SEP)
                if (parts.size < 4) return@mapNotNull null
                val vaultId = parts[0].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val label = parts[1].trim().ifBlank { vaultId }
                val mountId = parts[2].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val vaultPath = runCatching { ExplorerPathUtils.normalizePath(parts[3]) }.getOrNull()
                    ?: return@mapNotNull null
                val exposeSaf = parts.getOrNull(4)?.toBooleanStrictOrNull() ?: false
                val addedMs = parts.getOrNull(5)?.toLongOrNull() ?: 0L
                CryptomatorVaultBookmark(
                    vaultId = vaultId,
                    label = label,
                    backingMountId = mountId,
                    backingVaultPath = vaultPath,
                    exposeInAndroidSaf = exposeSaf,
                    addedAtMs = addedMs
                )
            }
            .distinctBy { it.vaultId }
            .toList()
    }

    fun serialize(bookmarks: List<CryptomatorVaultBookmark>): String =
        bookmarks
            .distinctBy { it.vaultId }
            .joinToString("\n") { b ->
                listOf(
                    sanitizeField(b.vaultId),
                    sanitizeField(b.label),
                    sanitizeField(b.backingMountId),
                    sanitizeField(ExplorerPathUtils.normalizePath(b.backingVaultPath)),
                    b.exposeInAndroidSaf.toString(),
                    b.addedAtMs.toString()
                ).joinToString(FIELD_SEP)
            }

    private fun sanitizeField(value: String): String =
        value.replace(FIELD_SEP, " ").replace("\n", " ").replace("\r", " ").trim()
}

data class CryptomatorVaultStatus(
    val bookmark: CryptomatorVaultBookmark,
    val isUnlocked: Boolean,
    val isBackingMountAvailable: Boolean,
    val shorteningThreshold: Int = VaultConfig.DEFAULT_SHORTENING_THRESHOLD
)

/**
 * Coordinates persisted Cryptomator Format 8 vault bookmarks, in-memory unlocked sessions,
 * `MountRegistry` + `SyncStorageProviderRegistry` registration, `SuiteDocumentsProvider` root
 * refresh, and immediate master-key zeroing on manual lock, `PrivacyLockManager` lock, or `ON_STOP`.
 */
class CryptomatorVaultManager(
    private val settingsPreferences: AppSettingsPreferences?,
    private val mountRegistry: MountRegistry,
    private val syncProviderRegistry: SyncStorageProviderRegistry?,
    private val privacyLockManager: PrivacyLockManager?,
    private val onSafRootsChanged: () -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val unlockedSessions = ConcurrentHashMap<String, CryptomatorExplorerFileSystem>()

    private val _bookmarks = MutableStateFlow<List<CryptomatorVaultBookmark>>(emptyList())
    val bookmarks: StateFlow<List<CryptomatorVaultBookmark>> = _bookmarks.asStateFlow()

    private val _unlockedVaultIds = MutableStateFlow<Set<String>>(emptySet())
    val unlockedVaultIds: StateFlow<Set<String>> = _unlockedVaultIds.asStateFlow()

    init {
        settingsPreferences?.let { prefs ->
            _bookmarks.value = CryptomatorBookmarkCodec.parse(prefs.settingsState.value.cryptomatorBookmarksRaw)
            scope.launch {
                prefs.settingsFlow
                    .map { it.cryptomatorBookmarksRaw }
                    .distinctUntilChanged()
                    .collect { raw ->
                        _bookmarks.value = CryptomatorBookmarkCodec.parse(raw)
                        onSafRootsChanged()
                    }
            }
        }
        privacyLockManager?.let { lockMgr ->
            scope.launch {
                var wasUnlocked = lockMgr.isUnlocked.value
                lockMgr.isUnlocked.collect { nowUnlocked ->
                    if (wasUnlocked && !nowUnlocked) {
                        lockAllVaults()
                    }
                    wasUnlocked = nowUnlocked
                }
            }
        }
    }

    fun unlockedSafVaultMountIds(): Set<String> {
        val currentUnlocked = unlockedSessions.keys
        return _bookmarks.value
            .asSequence()
            .filter { it.exposeInAndroidSaf && it.vaultId in currentUnlocked }
            .map { it.mountId }
            .toSet()
    }

    fun getUnlockedFileSystem(vaultId: String): CryptomatorExplorerFileSystem? =
        unlockedSessions[vaultId]

    suspend fun createVault(
        backingMountId: String,
        parentPath: String,
        vaultFolderName: String,
        displayLabel: String,
        password: CharArray,
        exposeInAndroidSaf: Boolean = false
    ): Result<CryptomatorVaultBookmark> = withContext(Dispatchers.IO) {
        val pwCopy = password.copyOf()
        password.fill('\u0000')
        try {
            val backingFs = mountRegistry.getFileSystem(backingMountId)
                ?: throw IOException("Storage mount is unavailable: $backingMountId")
            val (vaultDirNode, createdKey) = CryptomatorExplorerFileSystem.initializeEmptyVault(
                backingFs = backingFs,
                parentPath = parentPath,
                vaultFolderName = vaultFolderName,
                password = pwCopy
            )
            val vaultId = UUID.randomUUID().toString().replace("-", "").take(12)
            val label = displayLabel.trim().ifBlank { vaultDirNode.name }
            val bookmark = CryptomatorVaultBookmark(
                vaultId = vaultId,
                label = label,
                backingMountId = backingMountId,
                backingVaultPath = vaultDirNode.path,
                exposeInAndroidSaf = exposeInAndroidSaf,
                addedAtMs = System.currentTimeMillis()
            )
            val cryptoFs = CryptomatorExplorerFileSystem(
                mountId = bookmark.mountId,
                displayName = bookmark.label,
                backingFs = backingFs,
                backingVaultRootPath = bookmark.backingVaultPath,
                vaultConfig = VaultConfig(
                    jti = UUID.randomUUID().toString(),
                    format = VaultConfig.SUPPORTED_FORMAT,
                    cipherCombo = VaultConfig.SUPPORTED_CIPHER_COMBO,
                    shorteningThreshold = VaultConfig.DEFAULT_SHORTENING_THRESHOLD
                ),
                masterKey = createdKey
            )
            upsertBookmark(bookmark)
            attachUnlockedSession(bookmark, cryptoFs)
            Result.success(bookmark)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            pwCopy.fill('\u0000')
        }
    }

    suspend fun addExistingVaultBookmark(
        backingMountId: String,
        vaultPath: String,
        displayLabel: String,
        exposeInAndroidSaf: Boolean = false
    ): Result<CryptomatorVaultBookmark> = withContext(Dispatchers.IO) {
        runCatching {
            val backingFs = mountRegistry.getFileSystem(backingMountId)
                ?: throw IOException("Storage mount is unavailable: $backingMountId")
            val normPath = ExplorerPathUtils.normalizePath(vaultPath)
            val cfgNode = backingFs.stat(ExplorerPathUtils.joinPath(normPath, VaultConfig.VAULT_CONFIG_FILENAME))
            val mkNode = backingFs.stat(ExplorerPathUtils.joinPath(normPath, VaultConfig.MASTERKEY_FILENAME))
            if (cfgNode == null || mkNode == null) {
                throw CryptomatorUnsupportedFormatException(
                    "Folder does not contain vault.cryptomator and masterkey.cryptomator."
                )
            }
            val existing = _bookmarks.value.firstOrNull {
                it.backingMountId == backingMountId &&
                    ExplorerPathUtils.normalizePath(it.backingVaultPath) == normPath
            }
            if (existing != null) {
                return@runCatching existing
            }
            val folderName = normPath.trimEnd('/').substringAfterLast('/').ifBlank { "Vault" }
            val bookmark = CryptomatorVaultBookmark(
                vaultId = UUID.randomUUID().toString().replace("-", "").take(12),
                label = displayLabel.trim().ifBlank { folderName },
                backingMountId = backingMountId,
                backingVaultPath = normPath,
                exposeInAndroidSaf = exposeInAndroidSaf,
                addedAtMs = System.currentTimeMillis()
            )
            upsertBookmark(bookmark)
            bookmark
        }
    }

    suspend fun unlockVault(
        vaultId: String,
        password: CharArray
    ): Result<CryptomatorExplorerFileSystem> = withContext(Dispatchers.IO) {
        val pwCopy = password.copyOf()
        password.fill('\u0000')
        try {
            val bookmark = _bookmarks.value.firstOrNull { it.vaultId == vaultId }
                ?: throw IOException("Vault bookmark not found.")
            unlockedSessions[vaultId]?.let { existing ->
                if (!existing.isLocked) return@withContext Result.success(existing)
            }
            val backingFs = mountRegistry.getFileSystem(bookmark.backingMountId)
                ?: throw IOException("Backing storage mount is unavailable: ${bookmark.backingMountId}")
            val cryptoFs = CryptomatorExplorerFileSystem.openVault(
                mountId = bookmark.mountId,
                displayName = bookmark.label,
                backingFs = backingFs,
                vaultRootPath = bookmark.backingVaultPath,
                password = pwCopy
            )
            attachUnlockedSession(bookmark, cryptoFs)
            Result.success(cryptoFs)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            pwCopy.fill('\u0000')
        }
    }

    suspend fun unlockOrLinkVaultAtPath(
        backingMountId: String,
        vaultPath: String,
        password: CharArray,
        label: String? = null
    ): Result<CryptomatorVaultBookmark> {
        val pwCopy = password.copyOf()
        password.fill('\u0000')
        return try {
            val folderName = ExplorerPathUtils.normalizePath(vaultPath)
                .trimEnd('/')
                .substringAfterLast('/')
                .ifBlank { "Vault" }
            val bookmark = addExistingVaultBookmark(
                backingMountId = backingMountId,
                vaultPath = vaultPath,
                displayLabel = label?.takeIf { it.isNotBlank() } ?: folderName
            ).getOrElse { return Result.failure(it) }
            unlockVault(bookmark.vaultId, pwCopy).getOrElse { return Result.failure(it) }
            Result.success(bookmark)
        } finally {
            pwCopy.fill('\u0000')
        }
    }

    suspend fun setExposeInAndroidSaf(vaultId: String, expose: Boolean) = withContext(Dispatchers.IO) {
        val updated = _bookmarks.value.map { b ->
            if (b.vaultId == vaultId) b.copy(exposeInAndroidSaf = expose) else b
        }
        persistBookmarks(updated)
        onSafRootsChanged()
    }

    suspend fun removeBookmark(vaultId: String) = withContext(Dispatchers.IO) {
        lockVault(vaultId)
        val updated = _bookmarks.value.filterNot { it.vaultId == vaultId }
        persistBookmarks(updated)
        onSafRootsChanged()
    }

    var onVaultLocked: ((mountId: String?) -> Unit)? = null

    fun lockVault(vaultId: String): Boolean {
        val removed = unlockedSessions.remove(vaultId)
        val mountId = "${CryptomatorVaultBookmark.MOUNT_ID_PREFIX}$vaultId"
        removed?.lock()
        mountRegistry.unregisterCryptomatorMount(mountId)
        syncProviderRegistry?.unregister(mountId)
        onVaultLocked?.invoke(mountId)
        _unlockedVaultIds.value = unlockedSessions.keys.toSet()
        onSafRootsChanged()
        return removed != null
    }

    fun lockAllVaults() {
        val ids = unlockedSessions.keys.toList()
        ids.forEach { vaultId ->
            val removed = unlockedSessions.remove(vaultId)
            val mountId = "${CryptomatorVaultBookmark.MOUNT_ID_PREFIX}$vaultId"
            removed?.lock()
            mountRegistry.unregisterCryptomatorMount(mountId)
            syncProviderRegistry?.unregister(mountId)
            onVaultLocked?.invoke(mountId)
        }
        onVaultLocked?.invoke(null)
        mountRegistry.clearCryptomatorMounts()
        _unlockedVaultIds.value = emptySet()
        onSafRootsChanged()
    }

    private fun attachUnlockedSession(
        bookmark: CryptomatorVaultBookmark,
        cryptoFs: CryptomatorExplorerFileSystem
    ) {
        val backingMount = mountRegistry.getMount(bookmark.backingMountId)
        val mount = ExplorerMount(
            mountId = bookmark.mountId,
            displayName = bookmark.label,
            subtitle = backingMount?.displayName ?: bookmark.backingMountId,
            providerType = ExplorerProviderType.CRYPTOMATOR,
            rootPath = "/",
            rootUriString = "cryptomator://${bookmark.mountId}/",
            isRemovable = true,
            isReadOnly = backingMount?.isReadOnly == true,
            isGrantValid = true
        )
        unlockedSessions.put(bookmark.vaultId, cryptoFs)?.lock()
        mountRegistry.registerCryptomatorMount(mount, cryptoFs)
        val backingServiceId = backingMount?.providerType?.let { p ->
            when (p) {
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
        }
        syncProviderRegistry?.register(CryptomatorSyncStorageProvider(cryptoFs, backingServiceId))
        _unlockedVaultIds.value = unlockedSessions.keys.toSet()
        onSafRootsChanged()
    }

    private suspend fun upsertBookmark(bookmark: CryptomatorVaultBookmark) {
        val updated = _bookmarks.value.filterNot { it.vaultId == bookmark.vaultId } + bookmark
        persistBookmarks(updated)
    }

    private suspend fun persistBookmarks(list: List<CryptomatorVaultBookmark>) {
        _bookmarks.value = list
        settingsPreferences?.setCryptomatorBookmarksRaw(CryptomatorBookmarkCodec.serialize(list))
    }
}
