package com.danielsapps.suite1337.core.security.keepass

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import java.util.Arrays
import java.util.UUID

open class KeePassException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class KeePassInvalidCredentialsException(message: String, cause: Throwable? = null) : KeePassException(message, cause)
class KeePassIntegrityException(message: String, cause: Throwable? = null) : KeePassException(message, cause)
class KeePassConflictException(
    val vaultName: String,
    val remoteEtag: String?,
    val remoteModifiedMs: Long,
    message: String = "Vault modified externally since unlock."
) : KeePassException(message)

/**
 * Holds a secret in RAM masked with an instance-specific random XOR pad.
 * Never retains a plaintext `String`, and [toString] always returns a redacted marker.
 */
class ProtectedSecretValue private constructor(
    private val maskedUtf8: ByteArray,
    private val xorPad: ByteArray
) {
    @Volatile
    private var cleared: Boolean = false

    val byteLength: Int
        get() = if (cleared) 0 else maskedUtf8.size

    val isEmpty: Boolean
        get() = cleared || maskedUtf8.isEmpty()

    @Synchronized
    fun unmaskToUtf8Bytes(): ByteArray {
        if (cleared) return ByteArray(0)
        val out = ByteArray(maskedUtf8.size)
        for (i in maskedUtf8.indices) {
            out[i] = (maskedUtf8[i].toInt() xor xorPad[i].toInt()).toByte()
        }
        return out
    }

    @Synchronized
    fun unmaskToChars(): CharArray {
        val utf8 = unmaskToUtf8Bytes()
        return try {
            val cb = Charsets.UTF_8.decode(ByteBuffer.wrap(utf8))
            val out = CharArray(cb.remaining())
            cb.get(out)
            if (cb.hasArray()) Arrays.fill(cb.array(), '\u0000')
            out
        } finally {
            Arrays.fill(utf8, 0.toByte())
        }
    }

    @Synchronized
    fun copy(): ProtectedSecretValue {
        if (cleared) return empty()
        val raw = unmaskToUtf8Bytes()
        return fromUtf8Bytes(raw, zeroSource = true)
    }

    @Synchronized
    fun zeroize() {
        Arrays.fill(maskedUtf8, 0.toByte())
        Arrays.fill(xorPad, 0.toByte())
        cleared = true
    }

    /** Debug/inspection helper verifying masked storage never contains raw plaintext bytes. */
    @Synchronized
    internal fun snapshotMaskedBytesForTest(): ByteArray = maskedUtf8.copyOf()

    override fun toString(): String = "ProtectedSecretValue(***)"

    companion object {
        private val secureRandom = SecureRandom()

        fun empty(): ProtectedSecretValue = ProtectedSecretValue(ByteArray(0), ByteArray(0))

        fun fromUtf8Bytes(bytes: ByteArray, zeroSource: Boolean = false): ProtectedSecretValue {
            val pad = ByteArray(bytes.size)
            if (pad.isNotEmpty()) secureRandom.nextBytes(pad)
            val masked = ByteArray(bytes.size)
            for (i in bytes.indices) {
                masked[i] = (bytes[i].toInt() xor pad[i].toInt()).toByte()
            }
            if (zeroSource) Arrays.fill(bytes, 0.toByte())
            return ProtectedSecretValue(masked, pad)
        }

        fun fromChars(chars: CharArray, zeroSource: Boolean = false): ProtectedSecretValue {
            val byteBuf = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
            val utf8 = ByteArray(byteBuf.remaining())
            byteBuf.get(utf8)
            if (byteBuf.hasArray()) Arrays.fill(byteBuf.array(), 0.toByte())
            if (zeroSource) Arrays.fill(chars, '\u0000')
            return fromUtf8Bytes(utf8, zeroSource = true)
        }
    }
}

enum class KeePassFormatVersion(val major: Int, val minor: Int) {
    V3_1(3, 1),
    V4_0(4, 0),
    V4_1(4, 1);

    val versionInt: Int get() = (major shl 16) or minor
    val isV4: Boolean get() = major >= 4

    companion object {
        fun fromVersionInt(raw: Int): KeePassFormatVersion = when (raw) {
            V3_1.versionInt -> V3_1
            V4_0.versionInt -> V4_0
            V4_1.versionInt -> V4_1
            else -> throw KeePassException("Unsupported KDBX version: ${raw ushr 16}.${raw and 0xFFFF}")
        }
    }
}

enum class KeePassOuterCipher(val uuidHex: String, val ivLength: Int) {
    AES_256_CBC("31C1F2E6BF714350BE5805216AFC5AFF", 16),
    CHACHA20("D6038A2B8B6F4CB5A524339A31DBB59A", 12);

    val uuidBytes: ByteArray get() = hexToBytes(uuidHex)

    companion object {
        fun fromUuidBytes(bytes: ByteArray): KeePassOuterCipher {
            val hex = bytesToHexUpper(bytes)
            return entries.firstOrNull { it.uuidHex == hex }
                ?: throw KeePassException("Unsupported KDBX outer cipher UUID: $hex")
        }
    }
}

enum class KeePassInnerStreamCipher(val id: Int) {
    NONE(0),
    SALSA20(2),
    CHACHA20(3);

    companion object {
        fun fromId(id: Int): KeePassInnerStreamCipher =
            entries.firstOrNull { it.id == id }
                ?: throw KeePassException("Unsupported KDBX inner stream cipher id: $id")
    }
}

sealed interface KeePassKdfConfig {
    data class Argon2(
        val isArgon2id: Boolean,
        val salt: ByteArray,
        val memoryBytes: Long,
        val iterations: Long,
        val parallelism: Int,
        val version: Int = 0x13,
        val secretKey: ByteArray? = null,
        val assocData: ByteArray? = null
    ) : KeePassKdfConfig {
        fun zeroize() {
            Arrays.fill(salt, 0.toByte())
            secretKey?.let { Arrays.fill(it, 0.toByte()) }
            assocData?.let { Arrays.fill(it, 0.toByte()) }
        }
    }

    data class AesKdf(
        val seed: ByteArray,
        val rounds: Long
    ) : KeePassKdfConfig {
        fun zeroize() {
            Arrays.fill(seed, 0.toByte())
        }
    }

    companion object {
        const val ARGON2D_UUID_HEX = "EF636DDF8C29444B91F7A9A403E30A0C"
        const val ARGON2ID_UUID_HEX = "9E298B1956DB4773B23DFC3EC6F0A1E6"
        const val AES_KDF_V4_UUID_HEX = "C9D9F39A628A4460BF740D08C18A4FEA"
        const val AES_KDF_V3_UUID_HEX = "7C02BB8279A74AC0927D114A00648238"
    }
}

data class KeePassCustomField(
    val key: String,
    val isProtected: Boolean,
    val plainValue: String = "",
    val protectedValue: ProtectedSecretValue? = null
) {
    fun copySecret(): KeePassCustomField = copy(protectedValue = protectedValue?.copy())
    fun zeroize() {
        protectedValue?.zeroize()
    }
}

data class KeePassBinaryAttachment(
    val name: String,
    val data: ByteArray,
    val isProtected: Boolean = true
) {
    fun zeroize() {
        Arrays.fill(data, 0.toByte())
    }
}

data class KeePassEntry(
    val uuid: UUID = UUID.randomUUID(),
    val iconId: Int = 0,
    val title: String = "",
    val username: String = "",
    val password: ProtectedSecretValue = ProtectedSecretValue.empty(),
    val url: String = "",
    val notes: String = "",
    val tags: String = "",
    val customFields: List<KeePassCustomField> = emptyList(),
    val attachments: List<KeePassBinaryAttachment> = emptyList(),
    val createdEpochSec: Long = System.currentTimeMillis() / 1000L,
    val lastModifiedEpochSec: Long = System.currentTimeMillis() / 1000L,
    val lastAccessedEpochSec: Long = System.currentTimeMillis() / 1000L,
    val expires: Boolean = false,
    val expiryEpochSec: Long = 0L,
    val history: List<KeePassEntry> = emptyList(),
    val rawExtraStrings: List<Pair<String, String>> = emptyList()
) {
    fun findCustomField(name: String): KeePassCustomField? =
        customFields.firstOrNull { it.key.equals(name, ignoreCase = true) }

    fun copyWithSecrets(): KeePassEntry = copy(
        password = password.copy(),
        customFields = customFields.map { it.copySecret() },
        attachments = attachments.map { it.copy(data = it.data.copyOf()) },
        history = history.map { it.copyWithSecrets() }
    )

    fun zeroize() {
        password.zeroize()
        customFields.forEach { it.zeroize() }
        attachments.forEach { it.zeroize() }
        history.forEach { it.zeroize() }
    }
}

data class KeePassGroup(
    val uuid: UUID = UUID.randomUUID(),
    val name: String = "Root",
    val notes: String = "",
    val iconId: Int = 48,
    val isExpanded: Boolean = true,
    val createdEpochSec: Long = System.currentTimeMillis() / 1000L,
    val lastModifiedEpochSec: Long = System.currentTimeMillis() / 1000L,
    val entries: List<KeePassEntry> = emptyList(),
    val subGroups: List<KeePassGroup> = emptyList()
) {
    fun findGroup(targetUuid: UUID): KeePassGroup? {
        if (uuid == targetUuid) return this
        for (sub in subGroups) {
            sub.findGroup(targetUuid)?.let { return it }
        }
        return null
    }

    fun flattenEntries(excludeGroupUuid: UUID? = null): List<Pair<UUID, KeePassEntry>> {
        if (excludeGroupUuid != null && uuid == excludeGroupUuid) return emptyList()
        val out = mutableListOf<Pair<UUID, KeePassEntry>>()
        entries.forEach { out += uuid to it }
        subGroups.forEach { out += it.flattenEntries(excludeGroupUuid) }
        return out
    }

    fun flattenGroups(): List<KeePassGroup> = buildList {
        add(this@KeePassGroup)
        subGroups.forEach { addAll(it.flattenGroups()) }
    }

    fun zeroize() {
        entries.forEach { it.zeroize() }
        subGroups.forEach { it.zeroize() }
    }
}

data class KeePassMeta(
    val databaseName: String = "1337 Suite Vault",
    val databaseDescription: String = "",
    val recycleBinEnabled: Boolean = true,
    val recycleBinUuid: UUID? = null,
    val historyMaxItems: Int = 10,
    val historyMaxSizeBytes: Long = 6L * 1024L * 1024L,
    val generatorName: String = "1337 Media and File Suite"
)

data class KeePassDatabase(
    val formatVersion: KeePassFormatVersion = KeePassFormatVersion.V4_1,
    val outerCipher: KeePassOuterCipher = KeePassOuterCipher.CHACHA20,
    val innerStreamCipher: KeePassInnerStreamCipher = KeePassInnerStreamCipher.CHACHA20,
    val compressed: Boolean = true,
    val kdfConfig: KeePassKdfConfig = defaultArgon2idKdf(),
    val meta: KeePassMeta = KeePassMeta(),
    val rootGroup: KeePassGroup = KeePassGroup(name = "Root", iconId = 49)
) {
    fun ensureRecycleBinGroup(): Pair<KeePassDatabase, UUID> {
        val existingId = meta.recycleBinUuid
        if (existingId != null && rootGroup.findGroup(existingId) != null) {
            return this to existingId
        }
        val binGroup = KeePassGroup(name = "Recycle Bin", iconId = 43)
        val updatedRoot = rootGroup.copy(subGroups = rootGroup.subGroups + binGroup)
        val updatedMeta = meta.copy(recycleBinEnabled = true, recycleBinUuid = binGroup.uuid)
        return copy(meta = updatedMeta, rootGroup = updatedRoot) to binGroup.uuid
    }

    fun allEntries(includeRecycleBin: Boolean = false): List<Pair<UUID, KeePassEntry>> =
        rootGroup.flattenEntries(excludeGroupUuid = if (includeRecycleBin) null else meta.recycleBinUuid)

    fun searchEntries(query: String, includeRecycleBin: Boolean = false): List<Pair<UUID, KeePassEntry>> {
        val q = query.trim().lowercase()
        val all = allEntries(includeRecycleBin)
        if (q.isEmpty()) return all
        return all.filter { (_, entry) ->
            entry.title.lowercase().contains(q) ||
                entry.username.lowercase().contains(q) ||
                entry.url.lowercase().contains(q) ||
                entry.notes.lowercase().contains(q) ||
                entry.tags.lowercase().contains(q)
        }
    }

    fun findEntry(entryUuid: UUID): Pair<UUID, KeePassEntry>? =
        allEntries(includeRecycleBin = true).firstOrNull { it.second.uuid == entryUuid }

    fun upsertEntry(targetGroupUuid: UUID, entry: KeePassEntry): KeePassDatabase {
        val now = System.currentTimeMillis() / 1000L
        val existing = findEntry(entry.uuid)
        val stampedEntry = if (existing != null) {
            val prevCopy = existing.second.copy(history = emptyList()).copyWithSecrets()
            val mergedHistory = (existing.second.history + prevCopy).takeLast(meta.historyMaxItems.coerceAtLeast(1))
            entry.copy(lastModifiedEpochSec = now, lastAccessedEpochSec = now, history = mergedHistory)
        } else {
            entry.copy(createdEpochSec = now, lastModifiedEpochSec = now, lastAccessedEpochSec = now)
        }
        val stripped = if (existing != null) removeEntryByUuid(rootGroup, entry.uuid) else rootGroup
        val updatedRoot = addEntryToGroup(stripped, targetGroupUuid, stampedEntry)
            ?: stripped.copy(entries = stripped.entries + stampedEntry)
        return copy(rootGroup = updatedRoot)
    }

    fun moveEntryToRecycleBinOrDelete(entryUuid: UUID): Pair<KeePassDatabase, Boolean> {
        val existing = findEntry(entryUuid) ?: return this to false
        val binId = meta.recycleBinUuid
        if (!meta.recycleBinEnabled || (binId != null && existing.first == binId)) {
            existing.second.zeroize()
            return copy(rootGroup = removeEntryByUuid(rootGroup, entryUuid)) to true
        }
        val (withBin, ensuredBinId) = ensureRecycleBinGroup()
        val stripped = removeEntryByUuid(withBin.rootGroup, entryUuid)
        val moved = addEntryToGroup(stripped, ensuredBinId, existing.second.copy(lastModifiedEpochSec = System.currentTimeMillis() / 1000L))
            ?: stripped
        return withBin.copy(rootGroup = moved) to false
    }

    fun restoreEntry(entryUuid: UUID, targetGroupUuid: UUID = rootGroup.uuid): KeePassDatabase {
        val existing = findEntry(entryUuid) ?: return this
        val stripped = removeEntryByUuid(rootGroup, entryUuid)
        val restored = existing.second.copy(lastModifiedEpochSec = System.currentTimeMillis() / 1000L)
        val updated = addEntryToGroup(stripped, targetGroupUuid, restored)
            ?: stripped.copy(entries = stripped.entries + restored)
        return copy(rootGroup = updated)
    }

    fun addSubGroup(parentUuid: UUID, name: String): KeePassDatabase {
        val clean = name.trim()
        if (clean.isEmpty()) return this
        val newGroup = KeePassGroup(name = clean)
        val updated = addGroupToParent(rootGroup, parentUuid, newGroup)
            ?: rootGroup.copy(subGroups = rootGroup.subGroups + newGroup)
        return copy(rootGroup = updated)
    }

    /**
     * Optimistically merges [other] (remote revision) into `this` (local edits) by UUID and
     * `lastModifiedEpochSec`, retaining whichever version is newer and preserving the older copy in `history`.
     */
    fun mergeWith(other: KeePassDatabase): KeePassDatabase {
        val localMap = allEntries(includeRecycleBin = true).associateBy { it.second.uuid }
        val remoteMap = other.allEntries(includeRecycleBin = true).associateBy { it.second.uuid }
        var result = this
        for ((uuid, remotePair) in remoteMap) {
            val localPair = localMap[uuid]
            if (localPair == null) {
                val targetGroup = if (result.rootGroup.findGroup(remotePair.first) != null) remotePair.first else result.rootGroup.uuid
                val updated = addEntryToGroup(result.rootGroup, targetGroup, remotePair.second.copyWithSecrets()) ?: result.rootGroup
                result = result.copy(rootGroup = updated)
            } else if (remotePair.second.lastModifiedEpochSec > localPair.second.lastModifiedEpochSec) {
                val prevLocal = localPair.second.copy(history = emptyList()).copyWithSecrets()
                val winner = remotePair.second.copyWithSecrets().copy(
                    history = (remotePair.second.history + prevLocal).takeLast(meta.historyMaxItems.coerceAtLeast(1))
                )
                val stripped = removeEntryByUuid(result.rootGroup, uuid)
                val targetGroup = if (stripped.findGroup(remotePair.first) != null) remotePair.first else stripped.uuid
                val updated = addEntryToGroup(stripped, targetGroup, winner) ?: stripped.copy(entries = stripped.entries + winner)
                result = result.copy(rootGroup = updated)
            }
        }
        return result
    }

    fun zeroize() {
        rootGroup.zeroize()
        when (kdfConfig) {
            is KeePassKdfConfig.Argon2 -> kdfConfig.zeroize()
            is KeePassKdfConfig.AesKdf -> kdfConfig.zeroize()
        }
    }

    companion object {
        fun defaultArgon2idKdf(secureRandom: SecureRandom = SecureRandom()): KeePassKdfConfig.Argon2 =
            KeePassKdfConfig.Argon2(
                isArgon2id = true,
                salt = ByteArray(32).also { secureRandom.nextBytes(it) },
                memoryBytes = 64L * 1024L * 1024L,
                iterations = 2L,
                parallelism = 2,
                version = 0x13
            )

        private fun removeEntryByUuid(group: KeePassGroup, entryUuid: UUID): KeePassGroup =
            group.copy(
                entries = group.entries.filterNot { it.uuid == entryUuid },
                subGroups = group.subGroups.map { removeEntryByUuid(it, entryUuid) }
            )

        private fun addEntryToGroup(group: KeePassGroup, targetUuid: UUID, entry: KeePassEntry): KeePassGroup? {
            if (group.uuid == targetUuid) return group.copy(entries = group.entries + entry)
            var matched = false
            val newSubs = group.subGroups.map { sub ->
                val updated = addEntryToGroup(sub, targetUuid, entry)
                if (updated != null) { matched = true; updated } else sub
            }
            return if (matched) group.copy(subGroups = newSubs) else null
        }

        private fun addGroupToParent(group: KeePassGroup, parentUuid: UUID, child: KeePassGroup): KeePassGroup? {
            if (group.uuid == parentUuid) return group.copy(subGroups = group.subGroups + child)
            var matched = false
            val newSubs = group.subGroups.map { sub ->
                val updated = addGroupToParent(sub, parentUuid, child)
                if (updated != null) { matched = true; updated } else sub
            }
            return if (matched) group.copy(subGroups = newSubs) else null
        }
    }
}

data class KeePassVaultBookmark(
    val vaultId: String,
    val displayName: String,
    val mountId: String,
    val path: String,
    val keyfileMountId: String? = null,
    val keyfilePath: String? = null,
    val biometricEnabled: Boolean = false
) {
    companion object {
        fun parseList(rawJson: String): List<KeePassVaultBookmark> {
            if (rawJson.isBlank()) return emptyList()
            val arr = runCatching { ImmichJson.parseArrayOrNull(rawJson) }.getOrNull() ?: return emptyList()
            return arr.elements.mapNotNull { el ->
                val obj = el as? ImmichJsonObject ?: return@mapNotNull null
                val id = obj.string("vaultId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val mountId = obj.string("mountId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val path = obj.string("path")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                KeePassVaultBookmark(
                    vaultId = id,
                    displayName = obj.string("displayName").orEmpty().ifBlank { path.substringAfterLast('/') },
                    mountId = mountId,
                    path = path,
                    keyfileMountId = obj.string("keyfileMountId")?.takeIf { it.isNotBlank() },
                    keyfilePath = obj.string("keyfilePath")?.takeIf { it.isNotBlank() },
                    biometricEnabled = obj.boolean("biometricEnabled") ?: false
                )
            }
        }

        fun serializeList(list: List<KeePassVaultBookmark>): String {
            val arr = ImmichJsonArray(
                list.map { bm ->
                    ImmichJson.obj(
                        "vaultId" to bm.vaultId,
                        "displayName" to bm.displayName,
                        "mountId" to bm.mountId,
                        "path" to bm.path,
                        "keyfileMountId" to bm.keyfileMountId,
                        "keyfilePath" to bm.keyfilePath,
                        "biometricEnabled" to bm.biometricEnabled
                    )
                }
            )
            return ImmichJson.stringify(arr)
        }
    }
}

internal fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim().replace(" ", "")
    require(clean.length % 2 == 0) { "Odd hex string length" }
    return ByteArray(clean.length / 2) { i ->
        clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}

internal fun bytesToHexUpper(bytes: ByteArray): String =
    bytes.joinToString("") { "%02X".format(it) }
