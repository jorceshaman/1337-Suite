package com.danielsapps.suite1337.core.security.keepass

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Arrays
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class KeePassConflictResolution {
    AUTO_MERGE,
    SAVE_CONFLICT_COPY,
    OVERWRITE
}

data class OpenedVaultRevision(
    val etag: String?,
    val modifiedMs: Long,
    val sizeBytes: Long,
    val sha256Hex: String
)

data class UnlockedVaultSummary(
    val vaultId: String,
    val displayName: String,
    val mountId: String,
    val path: String,
    val entryCount: Int,
    val isDirty: Boolean,
    val formatVersion: KeePassFormatVersion,
    val outerCipher: KeePassOuterCipher
)

class SensitiveClipboardController(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private var clearJob: Job? = null

    fun copySensitive(
        label: String,
        value: CharArray,
        clearAfterSeconds: Int,
        onCleared: (() -> Unit)? = null
    ) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = String(value)
        val clip = ClipData.newPlainText(label, text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(EXTRA_IS_SENSITIVE_KEY, true)
            }
        }
        cm.setPrimaryClip(clip)
        clearJob?.cancel()
        val timeoutMs = clearAfterSeconds.coerceIn(5, 300) * 1000L
        clearJob = scope.launch {
            delay(timeoutMs)
            runCatching { cm.clearPrimaryClip() }
            onCleared?.invoke()
        }
    }

    fun copyPlain(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
    }

    fun cancelAndClearNow() {
        clearJob?.cancel()
        clearJob = null
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { cm?.clearPrimaryClip() }
    }

    companion object {
        const val EXTRA_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"
    }
}

class KeePassBiometricQuickUnlockStore(
    private val secretVault: SecretVault
) {
    suspend fun saveCompositeKey(vaultId: String, compositeKey: ByteArray) {
        secretVault.putSecret(keyFor(vaultId), Base64.getEncoder().encodeToString(compositeKey))
    }

    suspend fun loadCompositeKey(vaultId: String): ByteArray? {
        val encoded = secretVault.getSecret(keyFor(vaultId)) ?: return null
        return runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
    }

    suspend fun hasKey(vaultId: String): Boolean = secretVault.getSecret(keyFor(vaultId)) != null

    suspend fun removeKey(vaultId: String) {
        secretVault.removeSecret(keyFor(vaultId))
    }

    private fun keyFor(vaultId: String): String = "keepass_biometric_key_$vaultId"
}

data class SaveVaultOutcome(
    val savedPath: String,
    val mergedRemote: Boolean = false,
    val conflictCopyName: String? = null
)

/**
 * Coordinates open KeePass `.kdbx` vault sessions in RAM over any [ExplorerFileSystem],
 * enforcing masked `ProtectedSecretValue` memory, optimistic conflict checks on save,
 * atomic `.1337part` replacement, and deterministic zeroing on lock/background.
 */
class KeePassVaultRepository(
    private val mountRegistry: MountRegistry,
    val biometricStore: KeePassBiometricQuickUnlockStore,
    val clipboardController: SensitiveClipboardController? = null
) {
    private class ActiveSession(
        val vaultId: String,
        val displayName: String,
        val mountId: String,
        val path: String,
        var database: KeePassDatabase,
        val compositeKeyProtected: ProtectedSecretValue,
        var revision: OpenedVaultRevision,
        var isDirty: Boolean
    ) {
        fun toSummary(): UnlockedVaultSummary = UnlockedVaultSummary(
            vaultId = vaultId,
            displayName = displayName,
            mountId = mountId,
            path = path,
            entryCount = database.allEntries(includeRecycleBin = false).size,
            isDirty = isDirty,
            formatVersion = database.formatVersion,
            outerCipher = database.outerCipher
        )

        fun zeroize() {
            database.zeroize()
            compositeKeyProtected.zeroize()
        }
    }

    private val mutex = Mutex()
    private val sessions = ConcurrentHashMap<String, ActiveSession>()

    private val _unlockedSummaries = MutableStateFlow<Map<String, UnlockedVaultSummary>>(emptyMap())
    val unlockedSummaries: StateFlow<Map<String, UnlockedVaultSummary>> = _unlockedSummaries.asStateFlow()

    private val _activeVaultId = MutableStateFlow<String?>(null)
    val activeVaultId: StateFlow<String?> = _activeVaultId.asStateFlow()

    fun isVaultUnlocked(vaultId: String): Boolean = sessions.containsKey(vaultId)
    fun hasAnyUnlockedVault(): Boolean = sessions.isNotEmpty()
    fun getDatabaseSnapshot(vaultId: String): KeePassDatabase? = sessions[vaultId]?.database
    fun allUnlockedDatabases(): List<Pair<String, KeePassDatabase>> =
        sessions.values.map { it.vaultId to it.database }

    suspend fun openVault(
        vaultId: String,
        displayName: String,
        mountId: String,
        path: String,
        masterPassword: CharArray?,
        keyfileBytes: ByteArray? = null,
        enrollBiometric: Boolean = false
    ): UnlockedVaultSummary = withContext(Dispatchers.IO) {
        val composite = KeePassCryptoPrimitives.deriveCompositeKey(masterPassword, keyfileBytes)
        try {
            openVaultWithCompositeKey(vaultId, displayName, mountId, path, composite, enrollBiometric)
        } finally {
            Arrays.fill(composite, 0.toByte())
        }
    }

    suspend fun openVaultWithBiometricKey(
        vaultId: String,
        displayName: String,
        mountId: String,
        path: String
    ): UnlockedVaultSummary = withContext(Dispatchers.IO) {
        val key = biometricStore.loadCompositeKey(vaultId)
            ?: throw KeePassInvalidCredentialsException("No biometric quick-unlock key stored for this vault.")
        try {
            openVaultWithCompositeKey(vaultId, displayName, mountId, path, key, enrollBiometric = false)
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    private suspend fun openVaultWithCompositeKey(
        vaultId: String,
        displayName: String,
        mountId: String,
        path: String,
        compositeKey: ByteArray,
        enrollBiometric: Boolean
    ): UnlockedVaultSummary = mutex.withLock {
        val fs = mountRegistry.getFileSystem(mountId)
            ?: throw KeePassException("Storage mount is unavailable: $mountId")
        val node = fs.stat(path)
        val rawBytes = readAllBytes(fs, path)
        val shaHex = bytesToHexUpper(MessageDigest.getInstance("SHA-256").digest(rawBytes))
        val db = KeePassKdbxCodec.readWithCompositeKey(rawBytes, compositeKey)
        if (enrollBiometric) {
            biometricStore.saveCompositeKey(vaultId, compositeKey)
        }
        sessions.remove(vaultId)?.zeroize()
        val session = ActiveSession(
            vaultId = vaultId,
            displayName = displayName,
            mountId = mountId,
            path = path,
            database = db,
            compositeKeyProtected = ProtectedSecretValue.fromUtf8Bytes(compositeKey.copyOf(), zeroSource = true),
            revision = OpenedVaultRevision(
                etag = node?.etag,
                modifiedMs = node?.modifiedMs ?: 0L,
                sizeBytes = rawBytes.size.toLong(),
                sha256Hex = shaHex
            ),
            isDirty = false
        )
        sessions[vaultId] = session
        _activeVaultId.value = vaultId
        publishSummaries()
        session.toSummary()
    }

    suspend fun createNewVault(
        vaultId: String,
        displayName: String,
        mountId: String,
        parentFolderPath: String,
        fileName: String,
        masterPassword: CharArray?,
        keyfileBytes: ByteArray? = null,
        formatVersion: KeePassFormatVersion = KeePassFormatVersion.V4_1,
        outerCipher: KeePassOuterCipher = KeePassOuterCipher.CHACHA20,
        useArgon2id: Boolean = true,
        useArgon2d: Boolean = false,
        enrollBiometric: Boolean = false
    ): Pair<String, UnlockedVaultSummary> = withContext(Dispatchers.IO) {
        val safeName = if (fileName.endsWith(".kdbx", ignoreCase = true)) fileName else "$fileName.kdbx"
        val cleanName = ExplorerPathUtils.validateSingleName(safeName)
        val fullPath = ExplorerPathUtils.joinPath(parentFolderPath, cleanName)
        val kdf = when {
            !formatVersion.isV4 -> KeePassKdfConfig.AesKdf(ByteArray(32), 60_000L)
            useArgon2id -> KeePassDatabase.defaultArgon2idKdf()
            useArgon2d -> KeePassDatabase.defaultArgon2idKdf().copy(isArgon2id = false)
            else -> KeePassKdfConfig.AesKdf(ByteArray(32), 60_000L)
        }
        val db = KeePassDatabase(
            formatVersion = formatVersion,
            outerCipher = outerCipher,
            innerStreamCipher = if (formatVersion.isV4) KeePassInnerStreamCipher.CHACHA20 else KeePassInnerStreamCipher.SALSA20,
            compressed = true,
            kdfConfig = kdf,
            meta = KeePassMeta(databaseName = displayName),
            rootGroup = KeePassGroup(name = displayName, iconId = 49)
        ).ensureRecycleBinGroup().first

        val composite = KeePassCryptoPrimitives.deriveCompositeKey(masterPassword, keyfileBytes)
        try {
            val encoded = KeePassKdbxCodec.writeWithCompositeKey(db, composite)
            val fs = mountRegistry.getFileSystem(mountId)
                ?: throw KeePassException("Storage mount is unavailable: $mountId")
            writeAtomic(fs, fullPath, encoded)
            val node = fs.stat(fullPath)
            val shaHex = bytesToHexUpper(MessageDigest.getInstance("SHA-256").digest(encoded))
            if (enrollBiometric) {
                biometricStore.saveCompositeKey(vaultId, composite)
            }
            mutex.withLock {
                sessions.remove(vaultId)?.zeroize()
                val session = ActiveSession(
                    vaultId = vaultId,
                    displayName = displayName,
                    mountId = mountId,
                    path = fullPath,
                    database = db,
                    compositeKeyProtected = ProtectedSecretValue.fromUtf8Bytes(composite.copyOf(), zeroSource = true),
                    revision = OpenedVaultRevision(
                        etag = node?.etag,
                        modifiedMs = node?.modifiedMs ?: 0L,
                        sizeBytes = encoded.size.toLong(),
                        sha256Hex = shaHex
                    ),
                    isDirty = false
                )
                sessions[vaultId] = session
                _activeVaultId.value = vaultId
                publishSummaries()
                fullPath to session.toSummary()
            }
        } finally {
            Arrays.fill(composite, 0.toByte())
        }
    }

    suspend fun mutateDatabase(vaultId: String, transform: (KeePassDatabase) -> KeePassDatabase): KeePassDatabase? =
        mutex.withLock {
            val session = sessions[vaultId] ?: return@withLock null
            session.database = transform(session.database)
            session.isDirty = true
            publishSummaries()
            session.database
        }

    suspend fun saveVault(
        vaultId: String,
        conflictResolution: KeePassConflictResolution? = null
    ): SaveVaultOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val session = sessions[vaultId] ?: throw KeePassException("Vault is locked.")
            val fs = mountRegistry.getFileSystem(session.mountId)
                ?: throw KeePassException("Storage mount is unavailable: ${session.mountId}")
            val composite = session.compositeKeyProtected.unmaskToUtf8Bytes()
            try {
                val remoteStat = runCatching { fs.stat(session.path) }.getOrNull()
                var mergedRemote = false
                val changedExternally = remoteStat != null && (
                    (!session.revision.etag.isNullOrBlank() && !remoteStat.etag.isNullOrBlank() && remoteStat.etag != session.revision.etag) ||
                        (remoteStat.modifiedMs > 0L && session.revision.modifiedMs > 0L && remoteStat.modifiedMs != session.revision.modifiedMs) ||
                        (remoteStat.sizeBytes > 0L && remoteStat.sizeBytes != session.revision.sizeBytes)
                    )
                if (changedExternally) {
                    val remoteBytes = runCatching { readAllBytes(fs, session.path) }.getOrNull()
                    val remoteSha = remoteBytes?.let { bytesToHexUpper(MessageDigest.getInstance("SHA-256").digest(it)) }
                    if (remoteBytes != null && remoteSha != session.revision.sha256Hex) {
                        when (conflictResolution) {
                            null -> throw KeePassConflictException(
                                vaultName = session.displayName,
                                remoteEtag = remoteStat?.etag,
                                remoteModifiedMs = remoteStat?.modifiedMs ?: 0L
                            )
                            KeePassConflictResolution.AUTO_MERGE -> {
                                val remoteDb = KeePassKdbxCodec.readWithCompositeKey(remoteBytes, composite)
                                session.database = session.database.mergeWith(remoteDb)
                                remoteDb.zeroize()
                                mergedRemote = true
                            }
                            KeePassConflictResolution.SAVE_CONFLICT_COPY -> {
                                val parent = ExplorerPathUtils.parentPath(session.path, fs.rootPath) ?: fs.rootPath
                                val origName = session.path.substringAfterLast('/')
                                val stem = origName.removeSuffix(".kdbx").removeSuffix(".KDBX")
                                val copyName = "${stem}_conflict_${System.currentTimeMillis() / 1000L}.kdbx"
                                val copyPath = ExplorerPathUtils.joinPath(parent, copyName)
                                val encoded = KeePassKdbxCodec.writeWithCompositeKey(session.database, composite)
                                writeAtomic(fs, copyPath, encoded)
                                session.isDirty = false
                                publishSummaries()
                                return@withLock SaveVaultOutcome(savedPath = copyPath, conflictCopyName = copyName)
                            }
                            KeePassConflictResolution.OVERWRITE -> Unit
                        }
                    }
                }
                val encoded = KeePassKdbxCodec.writeWithCompositeKey(session.database, composite)
                writeAtomic(fs, session.path, encoded)
                val freshStat = runCatching { fs.stat(session.path) }.getOrNull()
                session.revision = OpenedVaultRevision(
                    etag = freshStat?.etag,
                    modifiedMs = freshStat?.modifiedMs ?: System.currentTimeMillis(),
                    sizeBytes = encoded.size.toLong(),
                    sha256Hex = bytesToHexUpper(MessageDigest.getInstance("SHA-256").digest(encoded))
                )
                session.isDirty = false
                publishSummaries()
                SaveVaultOutcome(savedPath = session.path, mergedRemote = mergedRemote)
            } finally {
                Arrays.fill(composite, 0.toByte())
            }
        }
    }

    fun lockVault(vaultId: String) {
        sessions.remove(vaultId)?.zeroize()
        if (_activeVaultId.value == vaultId) {
            _activeVaultId.value = sessions.keys.firstOrNull()
        }
        publishSummaries()
    }

    fun lockAllVaults() {
        val keys = sessions.keys.toList()
        keys.forEach { id -> sessions.remove(id)?.zeroize() }
        _activeVaultId.value = null
        publishSummaries()
    }

    private fun publishSummaries() {
        _unlockedSummaries.value = sessions.mapValues { it.value.toSummary() }
    }

    private suspend fun readAllBytes(fs: ExplorerFileSystem, path: String): ByteArray {
        val maxBytes = 64 * 1024 * 1024
        return fs.openInputStream(path).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) throw KeePassException("KDBX file exceeds 64 MiB limit.")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    private suspend fun writeAtomic(fs: ExplorerFileSystem, targetPath: String, bytes: ByteArray) {
        val parent = ExplorerPathUtils.parentPath(targetPath, fs.rootPath) ?: fs.rootPath
        val targetName = targetPath.substringAfterLast('/')
        val partName = "$targetName.1337part"
        val partPath = ExplorerPathUtils.joinPath(parent, partName)
        val backupName = "$targetName.1337ovw_${UUID.randomUUID().toString().take(8)}"
        val backupPath = ExplorerPathUtils.joinPath(parent, backupName)

        fs.openOutputStream(partPath, mimeType = "application/octet-stream", append = false).use { out ->
            out.write(bytes)
            out.flush()
        }
        val written = fs.stat(partPath)?.sizeBytes ?: -1L
        if (written in 0L until bytes.size.toLong()) {
            runCatching { fs.delete(partPath, recursive = false) }
            throw KeePassIntegrityException("Atomic save size verification failed.")
        }
        val targetExists = runCatching { fs.stat(targetPath) != null }.getOrDefault(false)
        if (!targetExists) {
            fs.rename(partPath, targetName)
            return
        }
        // Rollback-safe overwrite: move existing aside, promote .1337part, then remove backup
        val movedOld = runCatching { fs.rename(targetPath, backupName); true }.getOrDefault(false)
        if (movedOld) {
            try {
                fs.rename(partPath, targetName)
                runCatching { fs.delete(backupPath, recursive = false) }
            } catch (e: Exception) {
                runCatching { fs.rename(backupPath, targetName) }
                runCatching { fs.delete(partPath, recursive = false) }
                throw e
            }
        } else {
            fs.openOutputStream(targetPath, mimeType = "application/octet-stream", append = false).use { out ->
                out.write(bytes)
                out.flush()
            }
            runCatching { fs.delete(partPath, recursive = false) }
        }
    }
}
