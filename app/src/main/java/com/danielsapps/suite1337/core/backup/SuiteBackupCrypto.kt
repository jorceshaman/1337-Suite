package com.danielsapps.suite1337.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Arrays
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupDecryptionException(message: String) : GeneralSecurityException(message)

class SuiteBackupFormatException(
    val kind: Kind,
    val numericArg: Int = 0,
    message: String
) : IllegalArgumentException(message) {
    enum class Kind {
        INVALID_ARCHIVE,
        UNSUPPORTED_VERSION,
        TOO_LARGE
    }
}

data class SuiteBackupHeader(
    val formatVersion: Int,
    val includesServerCredentials: Boolean,
    val pbkdf2Iterations: Int = 0,
    val salt: ByteArray,
    val iv: ByteArray,
    val encryptionMode: Int = 0,
    val isUnattendedHybridPq: Boolean = false,
    val keyIdHex: String? = null,
    val argon2MemoryKiB: Int = 0,
    val argon2Iterations: Int = 0,
    val argon2Lanes: Int = 0,
    val headerLengthBytes: Int = SuiteBackupCrypto.V1_HEADER_BYTES_LENGTH,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SuiteBackupHeader) return false
        return formatVersion == other.formatVersion &&
            includesServerCredentials == other.includesServerCredentials &&
            pbkdf2Iterations == other.pbkdf2Iterations &&
            encryptionMode == other.encryptionMode &&
            isUnattendedHybridPq == other.isUnattendedHybridPq &&
            keyIdHex == other.keyIdHex &&
            argon2MemoryKiB == other.argon2MemoryKiB &&
            argon2Iterations == other.argon2Iterations &&
            argon2Lanes == other.argon2Lanes &&
            headerLengthBytes == other.headerLengthBytes &&
            salt.contentEquals(other.salt) &&
            iv.contentEquals(other.iv)
    }

    override fun hashCode(): Int {
        var result = formatVersion
        result = 31 * result + includesServerCredentials.hashCode()
        result = 31 * result + pbkdf2Iterations
        result = 31 * result + encryptionMode
        result = 31 * result + isUnattendedHybridPq.hashCode()
        result = 31 * result + (keyIdHex?.hashCode() ?: 0)
        result = 31 * result + argon2MemoryKiB
        result = 31 * result + argon2Iterations
        result = 31 * result + argon2Lanes
        result = 31 * result + headerLengthBytes
        result = 31 * result + salt.contentHashCode()
        result = 31 * result + iv.contentHashCode()
        return result
    }
}

data class DecryptedSuiteBackup(
    val header: SuiteBackupHeader,
    val jsonPayload: String,
)

/**
 * Cryptographic envelope codec for portable `.1337backup` archives:
 *
 * - **Format v1 (read-only backward compatibility):** `PBKDF2-HMAC-SHA256` (58B header bound as AAD)
 * - **Format v2 Mode `0x01` (passphrase default):** `Argon2id` (`65536 KiB`, `3` iters, `2` lanes, 16B salt, 47B header bound as AAD)
 * - **Format v2 Mode `0x02` (unattended auto-backup):** Hybrid `X25519 + ML-KEM-768` + `HKDF-SHA256` wrapping a fresh 32B `AES-256-GCM` payload key (1227B header bound as AAD)
 */
object SuiteBackupCrypto {

    val MAGIC_BYTES: ByteArray = "1337BKUP".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION_V1: Int = 1
    const val CURRENT_FORMAT_VERSION: Int = 2
    const val FLAG_INCLUDES_SERVER_CREDENTIALS: Int = 0x01
    const val FLAG_UNATTENDED_HYBRID_PQ: Int = 0x02
    const val ENCRYPTION_MODE_ARGON2ID_PASSPHRASE: Int = 0x01
    const val ENCRYPTION_MODE_HYBRID_PQ_X25519_MLKEM768: Int = 0x02

    const val DEFAULT_PBKDF2_ITERATIONS: Int = 600_000
    const val DEFAULT_ARGON2_MEMORY_KIB: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_MEMORY_KIB
    const val DEFAULT_ARGON2_ITERATIONS: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_ITERATIONS
    const val DEFAULT_ARGON2_LANES: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_LANES
    const val MIN_PASSPHRASE_LENGTH: Int = 8

    private const val V1_SALT_BYTES = 32
    private const val V2_SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BYTES = 32
    private const val KEY_BITS = 256
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128

    // v1: Magic(8) + ver(1) + flags(1) + iter(4) + salt(32) + iv(12) = 58 bytes
    const val V1_HEADER_BYTES_LENGTH: Int = 8 + 1 + 1 + 4 + V1_SALT_BYTES + IV_BYTES
    const val HEADER_BYTES_LENGTH: Int = V1_HEADER_BYTES_LENGTH

    // v2 Mode 0x01: Magic(8) + ver(1) + flags(1) + mode(1) + memKiB(4) + iters(2) + lanes(2) + salt(16) + iv(12) = 47 bytes
    const val V2_ARGON2_HEADER_BYTES: Int = 8 + 1 + 1 + 1 + 4 + 2 + 2 + V2_SALT_BYTES + IV_BYTES

    // v2 Mode 0x02:
    // Magic(8) + ver(1) + flags(1) + mode(1) + keyId(8) + hkdfSalt(16) + ephX25519(32) + mlkemCt(1088)
    // + wrapIv(12) + wrappedKeyWithTag(48) + payloadIv(12) = 1227 bytes
    const val V2_HYBRID_PRE_WRAP_HEADER_BYTES: Int =
        8 + 1 + 1 + 1 +
            HybridPqPublicKey.KEY_ID_BYTES +
            PostQuantumBackupKeyManager.HKDF_SALT_BYTES +
            HybridPqPublicKey.X25519_PUBLIC_BYTES +
            PostQuantumBackupKeyManager.MLKEM768_CIPHERTEXT_BYTES +
            IV_BYTES
    const val V2_HYBRID_HEADER_BYTES: Int =
        V2_HYBRID_PRE_WRAP_HEADER_BYTES + (KEY_BYTES + GCM_TAG_BYTES) + IV_BYTES

    private const val MIN_SUPPORTED_ITERATIONS = 100_000
    private const val MAX_SUPPORTED_ITERATIONS = 5_000_000
    private const val MAX_DECOMPRESSED_JSON_BYTES = 32 * 1024 * 1024

    /**
     * Encrypts [jsonPayload] into `.1337backup` **v2** (`Argon2id`, `65536 KiB`, `3` iterations, `2` lanes,
     * 16B salt, full header bound as `AES-256-GCM` AAD).
     */
    fun encryptJsonPayload(
        jsonPayload: String,
        passphrase: CharArray,
        includesServerCredentials: Boolean,
        memoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
        iterations: Int = DEFAULT_ARGON2_ITERATIONS,
        lanes: Int = DEFAULT_ARGON2_LANES,
        secureRandom: SecureRandom = SecureRandom(),
    ): ByteArray {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
            "Backup passphrase must be at least $MIN_PASSPHRASE_LENGTH characters."
        }
        PostQuantumBackupKeyManager.validateArgon2Params(memoryKiB, iterations, lanes)

        val salt = ByteArray(V2_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val flags = if (includesServerCredentials) FLAG_INCLUDES_SERVER_CREDENTIALS else 0

        val headerBytes = ByteBuffer.allocate(V2_ARGON2_HEADER_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .apply {
                put(MAGIC_BYTES)
                put(CURRENT_FORMAT_VERSION.toByte())
                put(flags.toByte())
                put(ENCRYPTION_MODE_ARGON2ID_PASSPHRASE.toByte())
                putInt(memoryKiB)
                putShort(iterations.toShort())
                putShort(lanes.toShort())
                put(salt)
                put(iv)
            }
            .array()

        val gzippedPlaintext = gzipCompress(jsonPayload.toByteArray(Charsets.UTF_8))
        val derivedKey = PostQuantumBackupKeyManager.deriveArgon2idKey(
            passphrase = passphrase,
            salt = salt,
            memoryKiB = memoryKiB,
            iterations = iterations,
            lanes = lanes,
        )
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerBytes)
            val ciphertext = cipher.doFinal(gzippedPlaintext)

            ByteArray(headerBytes.size + ciphertext.size).also { out ->
                System.arraycopy(headerBytes, 0, out, 0, headerBytes.size)
                System.arraycopy(ciphertext, 0, out, headerBytes.size, ciphertext.size)
            }
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }
    }

    /**
     * Encrypts [jsonPayload] into legacy `.1337backup` **v1** (`PBKDF2-HMAC-SHA256`) for
     * backward-compatibility testing.
     */
    fun encryptJsonPayloadV1(
        jsonPayload: String,
        passphrase: CharArray,
        includesServerCredentials: Boolean,
        iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
        secureRandom: SecureRandom = SecureRandom(),
    ): ByteArray {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
            "Backup passphrase must be at least $MIN_PASSPHRASE_LENGTH characters."
        }
        require(iterations in MIN_SUPPORTED_ITERATIONS..MAX_SUPPORTED_ITERATIONS) {
            "PBKDF2 iteration count ($iterations) out of safe bounds."
        }

        val salt = ByteArray(V1_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val flags = if (includesServerCredentials) FLAG_INCLUDES_SERVER_CREDENTIALS else 0

        val headerBytes = ByteBuffer.allocate(V1_HEADER_BYTES_LENGTH)
            .order(ByteOrder.BIG_ENDIAN)
            .apply {
                put(MAGIC_BYTES)
                put(FORMAT_VERSION_V1.toByte())
                put(flags.toByte())
                putInt(iterations)
                put(salt)
                put(iv)
            }
            .array()

        val gzippedPlaintext = gzipCompress(jsonPayload.toByteArray(Charsets.UTF_8))
        val derivedKey = derivePbkdf2Key(passphrase, salt, iterations)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerBytes)
            val ciphertext = cipher.doFinal(gzippedPlaintext)

            ByteArray(headerBytes.size + ciphertext.size).also { out ->
                System.arraycopy(headerBytes, 0, out, 0, headerBytes.size)
                System.arraycopy(ciphertext, 0, out, headerBytes.size, ciphertext.size)
            }
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }
    }

    /**
     * Encrypts [jsonPayload] into an unattended `.1337backup` **v2** archive using ONLY the
     * recipient's hybrid `X25519 + ML-KEM-768` public key.
     */
    fun encryptJsonPayloadHybridPq(
        jsonPayload: String,
        recipientPublicKey: HybridPqPublicKey,
        includesServerCredentials: Boolean,
        secureRandom: SecureRandom = SecureRandom(),
    ): ByteArray {
        val hkdfSalt = ByteArray(PostQuantumBackupKeyManager.HKDF_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val wrapIv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val payloadIv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val payloadKey = ByteArray(KEY_BYTES).also { secureRandom.nextBytes(it) }
        val flags = FLAG_UNATTENDED_HYBRID_PQ or
            (if (includesServerCredentials) FLAG_INCLUDES_SERVER_CREDENTIALS else 0)

        val encap = PostQuantumBackupKeyManager.encapsulateWrappingKey(
            recipientPublicKey = recipientPublicKey,
            hkdfSalt = hkdfSalt,
            secureRandom = secureRandom,
        )
        val wrappingKey = encap.wrappingKey
        return try {
            val preWrapHeader = ByteBuffer.allocate(V2_HYBRID_PRE_WRAP_HEADER_BYTES)
                .order(ByteOrder.BIG_ENDIAN)
                .apply {
                    put(MAGIC_BYTES)
                    put(CURRENT_FORMAT_VERSION.toByte())
                    put(flags.toByte())
                    put(ENCRYPTION_MODE_HYBRID_PQ_X25519_MLKEM768.toByte())
                    put(recipientPublicKey.keyIdBytes)
                    put(hkdfSalt)
                    put(encap.ephemeralX25519Public)
                    put(encap.mlkem768Ciphertext)
                    put(wrapIv)
                }
                .array()

            val wrapCipher = Cipher.getInstance("AES/GCM/NoPadding")
            wrapCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(wrappingKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, wrapIv))
            wrapCipher.updateAAD(preWrapHeader)
            val wrappedKey = wrapCipher.doFinal(payloadKey) // 32B + 16B tag = 48B

            val fullHeader = ByteBuffer.allocate(V2_HYBRID_HEADER_BYTES)
                .order(ByteOrder.BIG_ENDIAN)
                .apply {
                    put(preWrapHeader)
                    put(wrappedKey)
                    put(payloadIv)
                }
                .array()

            val gzippedPlaintext = gzipCompress(jsonPayload.toByteArray(Charsets.UTF_8))
            val payloadCipher = Cipher.getInstance("AES/GCM/NoPadding")
            payloadCipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(payloadKey, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, payloadIv),
            )
            payloadCipher.updateAAD(fullHeader)
            val ciphertext = payloadCipher.doFinal(gzippedPlaintext)

            ByteArray(fullHeader.size + ciphertext.size).also { out ->
                System.arraycopy(fullHeader, 0, out, 0, fullHeader.size)
                System.arraycopy(ciphertext, 0, out, fullHeader.size, ciphertext.size)
            }
        } finally {
            Arrays.fill(wrappingKey, 0.toByte())
            Arrays.fill(payloadKey, 0.toByte())
        }
    }

    fun inspectHeader(archiveBytes: ByteArray): SuiteBackupHeader {
        if (archiveBytes.size < 16) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Backup file is truncated or not a valid .1337backup archive."
            )
        }
        for (i in MAGIC_BYTES.indices) {
            if (archiveBytes[i] != MAGIC_BYTES[i]) {
                throw SuiteBackupFormatException(
                    kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                    message = "Invalid backup file header (expected 1337BKUP magic)."
                )
            }
        }
        val version = archiveBytes[MAGIC_BYTES.size].toInt() and 0xFF
        return when (version) {
            FORMAT_VERSION_V1 -> inspectV1Header(archiveBytes)
            CURRENT_FORMAT_VERSION -> inspectV2Header(archiveBytes)
            else -> throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.UNSUPPORTED_VERSION,
                numericArg = version,
                message = "Unsupported backup archive version: v$version"
            )
        }
    }

    private fun inspectV1Header(archiveBytes: ByteArray): SuiteBackupHeader {
        if (archiveBytes.size < V1_HEADER_BYTES_LENGTH + GCM_TAG_BYTES) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Truncated v1 .1337backup archive."
            )
        }
        val buf = ByteBuffer.wrap(archiveBytes, 0, V1_HEADER_BYTES_LENGTH).order(ByteOrder.BIG_ENDIAN)
        buf.position(MAGIC_BYTES.size + 1)
        val flags = buf.get().toInt() and 0xFF
        val iterations = buf.int
        if (iterations < MIN_SUPPORTED_ITERATIONS || iterations > MAX_SUPPORTED_ITERATIONS) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Refusing backup archive with unsafe PBKDF2 iteration count: $iterations"
            )
        }
        val salt = ByteArray(V1_SALT_BYTES).also { buf.get(it) }
        val iv = ByteArray(IV_BYTES).also { buf.get(it) }
        return SuiteBackupHeader(
            formatVersion = FORMAT_VERSION_V1,
            includesServerCredentials = (flags and FLAG_INCLUDES_SERVER_CREDENTIALS) != 0,
            pbkdf2Iterations = iterations,
            salt = salt,
            iv = iv,
            headerLengthBytes = V1_HEADER_BYTES_LENGTH,
        )
    }

    private fun inspectV2Header(archiveBytes: ByteArray): SuiteBackupHeader {
        if (archiveBytes.size < MAGIC_BYTES.size + 3 + GCM_TAG_BYTES) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Truncated v2 .1337backup archive."
            )
        }
        val flags = archiveBytes[MAGIC_BYTES.size + 1].toInt() and 0xFF
        val mode = archiveBytes[MAGIC_BYTES.size + 2].toInt() and 0xFF
        return when (mode) {
            ENCRYPTION_MODE_ARGON2ID_PASSPHRASE -> {
                if (archiveBytes.size < V2_ARGON2_HEADER_BYTES + GCM_TAG_BYTES) {
                    throw SuiteBackupFormatException(
                        kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                        message = "Truncated v2 Argon2id .1337backup archive."
                    )
                }
                val buf = ByteBuffer.wrap(archiveBytes, 0, V2_ARGON2_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
                buf.position(MAGIC_BYTES.size + 3)
                val memoryKiB = buf.int
                val iterations = buf.short.toInt() and 0xFFFF
                val lanes = buf.short.toInt() and 0xFFFF
                PostQuantumBackupKeyManager.validateArgon2Params(memoryKiB, iterations, lanes)
                val salt = ByteArray(V2_SALT_BYTES).also { buf.get(it) }
                val iv = ByteArray(IV_BYTES).also { buf.get(it) }
                SuiteBackupHeader(
                    formatVersion = CURRENT_FORMAT_VERSION,
                    includesServerCredentials = (flags and FLAG_INCLUDES_SERVER_CREDENTIALS) != 0,
                    salt = salt,
                    iv = iv,
                    encryptionMode = mode,
                    isUnattendedHybridPq = false,
                    argon2MemoryKiB = memoryKiB,
                    argon2Iterations = iterations,
                    argon2Lanes = lanes,
                    headerLengthBytes = V2_ARGON2_HEADER_BYTES,
                )
            }
            ENCRYPTION_MODE_HYBRID_PQ_X25519_MLKEM768 -> {
                if (archiveBytes.size < V2_HYBRID_HEADER_BYTES + GCM_TAG_BYTES) {
                    throw SuiteBackupFormatException(
                        kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                        message = "Truncated v2 hybrid PQ .1337backup archive."
                    )
                }
                val buf = ByteBuffer.wrap(archiveBytes, 0, V2_HYBRID_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
                buf.position(MAGIC_BYTES.size + 3)
                val keyId = ByteArray(HybridPqPublicKey.KEY_ID_BYTES).also { buf.get(it) }
                val hkdfSalt = ByteArray(PostQuantumBackupKeyManager.HKDF_SALT_BYTES).also { buf.get(it) }
                val payloadIv = archiveBytes.copyOfRange(V2_HYBRID_HEADER_BYTES - IV_BYTES, V2_HYBRID_HEADER_BYTES)
                SuiteBackupHeader(
                    formatVersion = CURRENT_FORMAT_VERSION,
                    includesServerCredentials = (flags and FLAG_INCLUDES_SERVER_CREDENTIALS) != 0,
                    salt = hkdfSalt,
                    iv = payloadIv,
                    encryptionMode = mode,
                    isUnattendedHybridPq = true,
                    keyIdHex = keyId.joinToString("") { "%02X".format(Locale.US, it) },
                    headerLengthBytes = V2_HYBRID_HEADER_BYTES,
                )
            }
            else -> throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Unsupported v2 backup encryption mode: $mode"
            )
        }
    }

    fun decryptJsonPayload(
        archiveBytes: ByteArray,
        passphrase: CharArray,
    ): DecryptedSuiteBackup {
        require(passphrase.isNotEmpty()) { "Passphrase is required to decrypt .1337backup archive." }
        val header = inspectHeader(archiveBytes)
        if (header.isUnattendedHybridPq) {
            throw BackupDecryptionException(
                "This backup uses an unattended post-quantum key. Select your .1337recoverykey file to restore."
            )
        }
        val headerBytes = archiveBytes.copyOfRange(0, header.headerLengthBytes)
        val ciphertext = archiveBytes.copyOfRange(header.headerLengthBytes, archiveBytes.size)

        val derivedKey = if (header.formatVersion == FORMAT_VERSION_V1) {
            derivePbkdf2Key(passphrase, header.salt, header.pbkdf2Iterations)
        } else {
            PostQuantumBackupKeyManager.deriveArgon2idKey(
                passphrase = passphrase,
                salt = header.salt,
                memoryKiB = header.argon2MemoryKiB,
                iterations = header.argon2Iterations,
                lanes = header.argon2Lanes,
            )
        }
        val gzippedPlaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, header.iv))
            cipher.updateAAD(headerBytes)
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw BackupDecryptionException("Incorrect passphrase or tampered backup archive.")
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }

        val jsonBytes = gzipDecompressBounded(gzippedPlaintext)
        return DecryptedSuiteBackup(
            header = header,
            jsonPayload = String(jsonBytes, Charsets.UTF_8),
        )
    }

    fun decryptJsonPayloadHybridPq(
        archiveBytes: ByteArray,
        recoveryKeyBytes: ByteArray,
        recoveryPassphrase: CharArray,
    ): DecryptedSuiteBackup {
        val header = inspectHeader(archiveBytes)
        if (!header.isUnattendedHybridPq) {
            throw BackupDecryptionException("This archive is passphrase-encrypted, not an unattended PQ backup.")
        }
        val fullHeader = archiveBytes.copyOfRange(0, V2_HYBRID_HEADER_BYTES)
        val preWrapHeader = archiveBytes.copyOfRange(0, V2_HYBRID_PRE_WRAP_HEADER_BYTES)
        val buf = ByteBuffer.wrap(fullHeader).order(ByteOrder.BIG_ENDIAN)
        buf.position(MAGIC_BYTES.size + 3)
        val keyId = ByteArray(HybridPqPublicKey.KEY_ID_BYTES).also { buf.get(it) }
        val hkdfSalt = ByteArray(PostQuantumBackupKeyManager.HKDF_SALT_BYTES).also { buf.get(it) }
        val ephXPub = ByteArray(HybridPqPublicKey.X25519_PUBLIC_BYTES).also { buf.get(it) }
        val mlCiphertext = ByteArray(PostQuantumBackupKeyManager.MLKEM768_CIPHERTEXT_BYTES).also { buf.get(it) }
        val wrapIv = ByteArray(IV_BYTES).also { buf.get(it) }
        val wrappedKey = ByteArray(KEY_BYTES + GCM_TAG_BYTES).also { buf.get(it) }
        val payloadIv = ByteArray(IV_BYTES).also { buf.get(it) }
        val ciphertext = archiveBytes.copyOfRange(V2_HYBRID_HEADER_BYTES, archiveBytes.size)

        val gzippedPlaintext = PostQuantumBackupKeyManager.unlockRecoveryKey(
            recoveryKeyBytes = recoveryKeyBytes,
            passphrase = recoveryPassphrase,
        ).use { unlocked ->
            val wrappingKey = PostQuantumBackupKeyManager.decapsulateWrappingKey(
                unlockedKeyPair = unlocked,
                expectedKeyId = keyId,
                ephemeralX25519Public = ephXPub,
                mlkem768Ciphertext = mlCiphertext,
                hkdfSalt = hkdfSalt,
            )
            val payloadKey = try {
                val wrapCipher = Cipher.getInstance("AES/GCM/NoPadding")
                wrapCipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(wrappingKey, "AES"),
                    GCMParameterSpec(GCM_TAG_BITS, wrapIv),
                )
                wrapCipher.updateAAD(preWrapHeader)
                wrapCipher.doFinal(wrappedKey)
            } catch (_: AEADBadTagException) {
                throw BackupDecryptionException("Tampered hybrid PQ backup header or wrong recovery key.")
            } finally {
                Arrays.fill(wrappingKey, 0.toByte())
            }
            try {
                val payloadCipher = Cipher.getInstance("AES/GCM/NoPadding")
                payloadCipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(payloadKey, "AES"),
                    GCMParameterSpec(GCM_TAG_BITS, payloadIv),
                )
                payloadCipher.updateAAD(fullHeader)
                payloadCipher.doFinal(ciphertext)
            } catch (_: AEADBadTagException) {
                throw BackupDecryptionException("Tampered backup archive or invalid payload authentication tag.")
            } finally {
                Arrays.fill(payloadKey, 0.toByte())
            }
        }

        val jsonBytes = gzipDecompressBounded(gzippedPlaintext)
        return DecryptedSuiteBackup(
            header = header,
            jsonPayload = String(jsonBytes, Charsets.UTF_8),
        )
    }

    private fun derivePbkdf2Key(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzipCompress(raw: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(maxOf(256, raw.size / 2))
        GZIPOutputStream(baos).use { gzip ->
            gzip.write(raw)
        }
        return baos.toByteArray()
    }

    private fun gzipDecompressBounded(gzipped: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        GZIPInputStream(ByteArrayInputStream(gzipped)).use { gzip ->
            while (true) {
                val read = gzip.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_DECOMPRESSED_JSON_BYTES) {
                    throw SuiteBackupFormatException(
                        kind = SuiteBackupFormatException.Kind.TOO_LARGE,
                        message = "Decrypted backup JSON exceeds safe size limit."
                    )
                }
                baos.write(buf, 0, read)
            }
        }
        return baos.toByteArray()
    }
}
