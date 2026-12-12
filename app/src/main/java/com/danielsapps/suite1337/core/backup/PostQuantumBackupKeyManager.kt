package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.CharBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

/**
 * Public half of a hybrid `X25519 + ML-KEM-768` unattended backup key.
 * Only this public key is persisted on device for scheduled `WorkManager` backups.
 */
data class HybridPqPublicKey(
    val keyIdBytes: ByteArray,
    val x25519Public: ByteArray,
    val mlkem768Public: ByteArray
) {
    init {
        require(keyIdBytes.size == KEY_ID_BYTES) { "Expected $KEY_ID_BYTES-byte keyId." }
        require(x25519Public.size == X25519_PUBLIC_BYTES) { "Expected $X25519_PUBLIC_BYTES-byte X25519 public key." }
        require(mlkem768Public.size == MLKEM768_PUBLIC_BYTES) { "Expected $MLKEM768_PUBLIC_BYTES-byte ML-KEM-768 public key." }
    }

    val keyIdHex: String
        get() = keyIdBytes.joinToString("") { "%02X".format(Locale.US, it) }

    fun encodeToBase64(): String {
        val raw = ByteArray(X25519_PUBLIC_BYTES + MLKEM768_PUBLIC_BYTES)
        System.arraycopy(x25519Public, 0, raw, 0, X25519_PUBLIC_BYTES)
        System.arraycopy(mlkem768Public, 0, raw, X25519_PUBLIC_BYTES, MLKEM768_PUBLIC_BYTES)
        return Base64.getEncoder().encodeToString(raw)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HybridPqPublicKey) return false
        return keyIdBytes.contentEquals(other.keyIdBytes) &&
            x25519Public.contentEquals(other.x25519Public) &&
            mlkem768Public.contentEquals(other.mlkem768Public)
    }

    override fun hashCode(): Int {
        var result = keyIdBytes.contentHashCode()
        result = 31 * result + x25519Public.contentHashCode()
        result = 31 * result + mlkem768Public.contentHashCode()
        return result
    }

    companion object {
        const val KEY_ID_BYTES = 8
        const val X25519_PUBLIC_BYTES = 32
        const val MLKEM768_PUBLIC_BYTES = 1184

        fun fromRawPublicKeys(x25519Public: ByteArray, mlkem768Public: ByteArray): HybridPqPublicKey {
            val id = PostQuantumBackupKeyManager.computeKeyId(x25519Public, mlkem768Public)
            return HybridPqPublicKey(
                keyIdBytes = id,
                x25519Public = x25519Public.copyOf(),
                mlkem768Public = mlkem768Public.copyOf()
            )
        }

        fun decodeFromBase64(encoded: String): HybridPqPublicKey? {
            if (encoded.isBlank()) return null
            return runCatching {
                val raw = Base64.getDecoder().decode(encoded.trim())
                if (raw.size != X25519_PUBLIC_BYTES + MLKEM768_PUBLIC_BYTES) return null
                val xPub = raw.copyOfRange(0, X25519_PUBLIC_BYTES)
                val mlPub = raw.copyOfRange(X25519_PUBLIC_BYTES, raw.size)
                fromRawPublicKeys(xPub, mlPub)
            }.getOrNull()
        }
    }
}

data class GeneratedPqBackupKeyBundle(
    val publicKey: HybridPqPublicKey,
    val encryptedRecoveryKeyBytes: ByteArray
)

internal class UnlockedHybridPqKeyPair(
    val publicKey: HybridPqPublicKey,
    val x25519Private: ByteArray,
    val mlkem768Private: ByteArray
) : AutoCloseable {
    override fun close() {
        Arrays.fill(x25519Private, 0.toByte())
        Arrays.fill(mlkem768Private, 0.toByte())
    }
}

data class HybridPqEncapsulationResult(
    val ephemeralX25519Public: ByteArray,
    val mlkem768Ciphertext: ByteArray,
    val wrappingKey: ByteArray
)

/**
 * Generates, exports, unlocks, and applies hybrid `X25519 + ML-KEM-768` keys for unattended
 * `.1337backup` v2 archives and `Argon2id`-encrypted `.1337recoverykey` files.
 */
object PostQuantumBackupKeyManager {

    val RECOVERY_MAGIC_BYTES: ByteArray = "1337RKEY".toByteArray(Charsets.US_ASCII)
    const val RECOVERY_FORMAT_VERSION: Int = 1
    const val X25519_PRIVATE_BYTES = 32
    const val MLKEM768_PRIVATE_BYTES = 2400
    const val MLKEM768_CIPHERTEXT_BYTES = 1088
    const val HKDF_SALT_BYTES = 16
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val ARGON2_SALT_BYTES = 16
    const val DEFAULT_ARGON2_MEMORY_KIB = 65_536
    const val DEFAULT_ARGON2_ITERATIONS = 3
    const val DEFAULT_ARGON2_LANES = 2
    const val MIN_ARGON2_MEMORY_KIB = 8_192
    const val MAX_ARGON2_MEMORY_KIB = 262_144
    const val MIN_ARGON2_ITERATIONS = 1
    const val MAX_ARGON2_ITERATIONS = 16
    const val MIN_ARGON2_LANES = 1
    const val MAX_ARGON2_LANES = 8
    const val KEY_BYTES = 32

    private val HKDF_INFO_BYTES = "1337Suite-Backup-v2-X25519-MLKEM768".toByteArray(Charsets.UTF_8)

    // "1337RKEY"(8) + ver(1) + keyId(8) + memKiB(4) + iters(2) + lanes(2) + salt(16) + iv(12) = 53B
    const val RECOVERY_HEADER_BYTES = 8 + 1 + HybridPqPublicKey.KEY_ID_BYTES + 4 + 2 + 2 + ARGON2_SALT_BYTES + GCM_IV_BYTES
    private const val RECOVERY_PLAINTEXT_BYTES =
        HybridPqPublicKey.X25519_PUBLIC_BYTES +
            X25519_PRIVATE_BYTES +
            HybridPqPublicKey.MLKEM768_PUBLIC_BYTES +
            MLKEM768_PRIVATE_BYTES

    fun computeKeyId(x25519Public: ByteArray, mlkem768Public: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(x25519Public)
        md.update(mlkem768Public)
        return md.digest().copyOfRange(0, HybridPqPublicKey.KEY_ID_BYTES)
    }

    /**
     * Generates a fresh hybrid `X25519 + ML-KEM-768` keypair, encrypts the full key material with
     * `Argon2id` + `AES-256-GCM` into a `.1337recoverykey` blob (header bound as AAD), zeroes all
     * private key material in `finally`, and returns ONLY the public key + encrypted recovery blob.
     */
    fun generateAndExportRecoveryKey(
        passphrase: CharArray,
        memoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
        iterations: Int = DEFAULT_ARGON2_ITERATIONS,
        lanes: Int = DEFAULT_ARGON2_LANES,
        secureRandom: SecureRandom = SecureRandom()
    ): GeneratedPqBackupKeyBundle {
        require(passphrase.size >= SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH) {
            "Recovery key passphrase must be at least ${SuiteBackupCrypto.MIN_PASSPHRASE_LENGTH} characters."
        }
        validateArgon2Params(memoryKiB, iterations, lanes)
        BouncyCastleInitializer.ensureInstalled()

        val xGen = X25519KeyPairGenerator()
        xGen.init(X25519KeyGenerationParameters(secureRandom))
        val xPair = xGen.generateKeyPair()
        val xPub = (xPair.public as X25519PublicKeyParameters).encoded
        val xPriv = (xPair.private as X25519PrivateKeyParameters).encoded

        val mlGen = MLKEMKeyPairGenerator()
        mlGen.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_768))
        val mlPair = mlGen.generateKeyPair()
        val mlPub = (mlPair.public as MLKEMPublicKeyParameters).encoded
        val mlPriv = (mlPair.private as MLKEMPrivateKeyParameters).encoded

        val publicKey = HybridPqPublicKey.fromRawPublicKeys(xPub, mlPub)
        val salt = ByteArray(ARGON2_SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }

        val header = ByteBuffer.allocate(RECOVERY_HEADER_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .apply {
                put(RECOVERY_MAGIC_BYTES)
                put(RECOVERY_FORMAT_VERSION.toByte())
                put(publicKey.keyIdBytes)
                putInt(memoryKiB)
                putShort(iterations.toShort())
                putShort(lanes.toShort())
                put(salt)
                put(iv)
            }
            .array()

        val plaintext = ByteArray(RECOVERY_PLAINTEXT_BYTES)
        val derivedKey = deriveArgon2idKey(passphrase, salt, memoryKiB, iterations, lanes)
        return try {
            var pos = 0
            System.arraycopy(xPub, 0, plaintext, pos, xPub.size); pos += xPub.size
            System.arraycopy(xPriv, 0, plaintext, pos, xPriv.size); pos += xPriv.size
            System.arraycopy(mlPub, 0, plaintext, pos, mlPub.size); pos += mlPub.size
            System.arraycopy(mlPriv, 0, plaintext, pos, mlPriv.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)
            val ciphertext = cipher.doFinal(plaintext)

            val out = ByteArray(header.size + ciphertext.size)
            System.arraycopy(header, 0, out, 0, header.size)
            System.arraycopy(ciphertext, 0, out, header.size, ciphertext.size)
            GeneratedPqBackupKeyBundle(publicKey = publicKey, encryptedRecoveryKeyBytes = out)
        } finally {
            Arrays.fill(xPriv, 0.toByte())
            Arrays.fill(mlPriv, 0.toByte())
            Arrays.fill(plaintext, 0.toByte())
            Arrays.fill(derivedKey, 0.toByte())
        }
    }

    internal fun unlockRecoveryKey(
        recoveryKeyBytes: ByteArray,
        passphrase: CharArray
    ): UnlockedHybridPqKeyPair {
        require(passphrase.isNotEmpty()) { "Recovery key passphrase is required." }
        if (recoveryKeyBytes.size < RECOVERY_HEADER_BYTES + RECOVERY_PLAINTEXT_BYTES + 16) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Recovery key file is truncated or not a valid .1337recoverykey file."
            )
        }
        for (i in RECOVERY_MAGIC_BYTES.indices) {
            if (recoveryKeyBytes[i] != RECOVERY_MAGIC_BYTES[i]) {
                throw SuiteBackupFormatException(
                    kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                    message = "Invalid recovery key header (expected 1337RKEY magic)."
                )
            }
        }
        val headerBytes = recoveryKeyBytes.copyOfRange(0, RECOVERY_HEADER_BYTES)
        val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(RECOVERY_MAGIC_BYTES.size)
        val version = buf.get().toInt() and 0xFF
        if (version != RECOVERY_FORMAT_VERSION) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.UNSUPPORTED_VERSION,
                numericArg = version,
                message = "Unsupported recovery key format version: v$version"
            )
        }
        val keyIdBytes = ByteArray(HybridPqPublicKey.KEY_ID_BYTES).also { buf.get(it) }
        val memoryKiB = buf.int
        val iterations = buf.short.toInt() and 0xFFFF
        val lanes = buf.short.toInt() and 0xFFFF
        validateArgon2Params(memoryKiB, iterations, lanes)
        val salt = ByteArray(ARGON2_SALT_BYTES).also { buf.get(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { buf.get(it) }
        val ciphertext = recoveryKeyBytes.copyOfRange(RECOVERY_HEADER_BYTES, recoveryKeyBytes.size)

        val derivedKey = deriveArgon2idKey(passphrase, salt, memoryKiB, iterations, lanes)
        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerBytes)
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw BackupDecryptionException("Incorrect recovery key passphrase or tampered .1337recoverykey file.")
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }

        if (plaintext.size != RECOVERY_PLAINTEXT_BYTES) {
            Arrays.fill(plaintext, 0.toByte())
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Invalid decrypted recovery key material length."
            )
        }
        return try {
            var pos = 0
            val xPub = plaintext.copyOfRange(pos, pos + HybridPqPublicKey.X25519_PUBLIC_BYTES)
            pos += HybridPqPublicKey.X25519_PUBLIC_BYTES
            val xPriv = plaintext.copyOfRange(pos, pos + X25519_PRIVATE_BYTES)
            pos += X25519_PRIVATE_BYTES
            val mlPub = plaintext.copyOfRange(pos, pos + HybridPqPublicKey.MLKEM768_PUBLIC_BYTES)
            pos += HybridPqPublicKey.MLKEM768_PUBLIC_BYTES
            val mlPriv = plaintext.copyOfRange(pos, pos + MLKEM768_PRIVATE_BYTES)
            val computedId = computeKeyId(xPub, mlPub)
            if (!MessageDigest.isEqual(computedId, keyIdBytes)) {
                Arrays.fill(xPriv, 0.toByte())
                Arrays.fill(mlPriv, 0.toByte())
                throw BackupDecryptionException("Recovery key ID verification failed.")
            }
            UnlockedHybridPqKeyPair(
                publicKey = HybridPqPublicKey(keyIdBytes, xPub, mlPub),
                x25519Private = xPriv,
                mlkem768Private = mlPriv
            )
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
    }

    /**
     * Encapsulates a fresh 32-byte AES wrapping key to [recipientPublicKey] via hybrid
     * `X25519 + ML-KEM-768` and `HKDF-SHA256(x25519Secret || mlkemSecret, hkdfSalt, "1337Suite-Backup-v2-X25519-MLKEM768")`.
     */
    fun encapsulateWrappingKey(
        recipientPublicKey: HybridPqPublicKey,
        hkdfSalt: ByteArray,
        secureRandom: SecureRandom = SecureRandom()
    ): HybridPqEncapsulationResult {
        require(hkdfSalt.size == HKDF_SALT_BYTES) { "Expected $HKDF_SALT_BYTES-byte HKDF salt." }
        BouncyCastleInitializer.ensureInstalled()

        val ephGen = X25519KeyPairGenerator()
        ephGen.init(X25519KeyGenerationParameters(secureRandom))
        val ephPair = ephGen.generateKeyPair()
        val ephPriv = ephPair.private as X25519PrivateKeyParameters
        val ephPubBytes = (ephPair.public as X25519PublicKeyParameters).encoded
        val ephPrivBytes = ephPriv.encoded

        val recipientMlkem = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, recipientPublicKey.mlkem768Public)
        val encap = MLKEMGenerator(secureRandom).generateEncapsulated(recipientMlkem)
        val mlSecret = encap.secret.copyOf()
        val mlCiphertext = encap.encapsulation.copyOf()
        val xSecret = ByteArray(KEY_BYTES)
        val ikm = ByteArray(xSecret.size + mlSecret.size)
        return try {
            val agreement = X25519Agreement()
            agreement.init(ephPriv)
            agreement.calculateAgreement(X25519PublicKeyParameters(recipientPublicKey.x25519Public, 0), xSecret, 0)
            if (isAllZero(xSecret)) {
                throw BackupDecryptionException("Invalid X25519 recipient public key (all-zero shared secret).")
            }
            System.arraycopy(xSecret, 0, ikm, 0, xSecret.size)
            System.arraycopy(mlSecret, 0, ikm, xSecret.size, mlSecret.size)
            val wrappingKey = hkdfSha256(ikm = ikm, salt = hkdfSalt, info = HKDF_INFO_BYTES, length = KEY_BYTES)
            HybridPqEncapsulationResult(
                ephemeralX25519Public = ephPubBytes,
                mlkem768Ciphertext = mlCiphertext,
                wrappingKey = wrappingKey
            )
        } finally {
            Arrays.fill(ephPrivBytes, 0.toByte())
            Arrays.fill(xSecret, 0.toByte())
            Arrays.fill(mlSecret, 0.toByte())
            Arrays.fill(ikm, 0.toByte())
            runCatching { encap.destroy() }
        }
    }

    internal fun decapsulateWrappingKey(
        unlockedKeyPair: UnlockedHybridPqKeyPair,
        expectedKeyId: ByteArray,
        ephemeralX25519Public: ByteArray,
        mlkem768Ciphertext: ByteArray,
        hkdfSalt: ByteArray
    ): ByteArray {
        if (!MessageDigest.isEqual(unlockedKeyPair.publicKey.keyIdBytes, expectedKeyId)) {
            throw BackupDecryptionException("Recovery key does not match the backup archive key ID.")
        }
        BouncyCastleInitializer.ensureInstalled()
        val xPriv = X25519PrivateKeyParameters(unlockedKeyPair.x25519Private, 0)
        val mlPriv = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, unlockedKeyPair.mlkem768Private)
        val xSecret = ByteArray(KEY_BYTES)
        val mlSecret = MLKEMExtractor(mlPriv).extractSecret(mlkem768Ciphertext)
        val ikm = ByteArray(xSecret.size + mlSecret.size)
        return try {
            val agreement = X25519Agreement()
            agreement.init(xPriv)
            agreement.calculateAgreement(X25519PublicKeyParameters(ephemeralX25519Public, 0), xSecret, 0)
            if (isAllZero(xSecret)) {
                throw BackupDecryptionException("Invalid ephemeral X25519 public key (all-zero shared secret).")
            }
            System.arraycopy(xSecret, 0, ikm, 0, xSecret.size)
            System.arraycopy(mlSecret, 0, ikm, xSecret.size, mlSecret.size)
            hkdfSha256(ikm = ikm, salt = hkdfSalt, info = HKDF_INFO_BYTES, length = KEY_BYTES)
        } finally {
            Arrays.fill(xSecret, 0.toByte())
            Arrays.fill(mlSecret, 0.toByte())
            Arrays.fill(ikm, 0.toByte())
        }
    }

    fun deriveArgon2idKey(
        passphrase: CharArray,
        salt: ByteArray,
        memoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
        iterations: Int = DEFAULT_ARGON2_ITERATIONS,
        lanes: Int = DEFAULT_ARGON2_LANES
    ): ByteArray {
        validateArgon2Params(memoryKiB, iterations, lanes)
        BouncyCastleInitializer.ensureInstalled()
        val charBuf = CharBuffer.wrap(passphrase)
        val byteBuf = Charsets.UTF_8.encode(charBuf)
        val passwordBytes = ByteArray(byteBuf.remaining())
        byteBuf.get(passwordBytes)
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(lanes)
            .withSalt(salt)
            .build()
        val out = ByteArray(KEY_BYTES)
        return try {
            val generator = Argon2BytesGenerator()
            generator.init(params)
            generator.generateBytes(passwordBytes, out)
            out
        } finally {
            Arrays.fill(passwordBytes, 0.toByte())
            if (byteBuf.hasArray()) {
                Arrays.fill(byteBuf.array(), 0.toByte())
            }
            params.clear()
        }
    }

    fun validateArgon2Params(memoryKiB: Int, iterations: Int, lanes: Int) {
        if (memoryKiB !in MIN_ARGON2_MEMORY_KIB..MAX_ARGON2_MEMORY_KIB ||
            iterations !in MIN_ARGON2_ITERATIONS..MAX_ARGON2_ITERATIONS ||
            lanes !in MIN_ARGON2_LANES..MAX_ARGON2_LANES
        ) {
            throw SuiteBackupFormatException(
                kind = SuiteBackupFormatException.Kind.INVALID_ARCHIVE,
                message = "Refusing archive with unsafe Argon2id parameters (mem=${memoryKiB}KiB, iter=$iterations, lanes=$lanes)."
            )
        }
    }

    /** RFC 5869 HKDF-SHA256 returning exactly [length] bytes (zeroing intermediate PRK). */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int
    ): ByteArray {
        require(length in 1..(255 * 32)) { "Invalid HKDF length: $length" }
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        return try {
            var offset = 0
            var counter = 1
            while (offset < length) {
                val input = ByteArray(t.size + info.size + 1)
                System.arraycopy(t, 0, input, 0, t.size)
                System.arraycopy(info, 0, input, t.size, info.size)
                input[t.size + info.size] = counter.toByte()
                val nextT = hmacSha256(prk, input)
                Arrays.fill(input, 0.toByte())
                Arrays.fill(t, 0.toByte())
                t = nextT
                val toCopy = minOf(t.size, length - offset)
                System.arraycopy(t, 0, out, offset, toCopy)
                offset += toCopy
                counter++
            }
            out
        } finally {
            Arrays.fill(prk, 0.toByte())
            Arrays.fill(t, 0.toByte())
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun isAllZero(bytes: ByteArray): Boolean {
        var acc = 0
        for (b in bytes) acc = acc or b.toInt()
        return acc == 0
    }
}
