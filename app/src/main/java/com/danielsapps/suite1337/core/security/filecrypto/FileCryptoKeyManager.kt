package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.backup.HybridPqEncapsulationResult
import com.danielsapps.suite1337.core.backup.HybridPqPublicKey
import com.danielsapps.suite1337.core.backup.PostQuantumBackupKeyManager
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.core.security.SecretVault
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

class FileCryptoException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

data class GeneratedFileCryptoKeyBundle(
    val publicKey: HybridPqPublicKey,
    val publicKeyFileBytes: ByteArray,
    val encryptedPrivateKeyBytes: ByteArray
)

class UnlockedFileCryptoKeyPair(
    val publicKey: HybridPqPublicKey,
    val x25519Private: ByteArray,
    val mlkem768Private: ByteArray
) : AutoCloseable {
    override fun close() {
        Arrays.fill(x25519Private, 0.toByte())
        Arrays.fill(mlkem768Private, 0.toByte())
    }
}

data class Ed25519SigningKeySummary(
    val rawPublicKey: ByteArray,
    val fingerprintHex: String,
    val pemPublicKey: String,
    val openPgpArmoredPublicKey: String
)

/**
 * Generates, exports, unlocks, and applies hybrid `X25519 + ML-KEM-768` file encryption keys
 * (`.1337pubkey` / `.1337privkey`, also unlocking `SuiteBackupManager`'s `.1337recoverykey`)
 * plus user-managed `Ed25519` detached signing keys persisted in [SecretVault].
 */
class FileCryptoKeyManager(
    private val secretVault: SecretVault? = null
) {
    suspend fun getOrCreateUserEd25519SigningKey(): Ed25519SigningKeySummary {
        val vault = secretVault ?: throw FileCryptoException("Secret vault is unavailable.")
        BouncyCastleInitializer.ensureInstalled()
        val existing = vault.getSecret(VAULT_KEY_ED25519_SEED)
        val seedBytes = if (!existing.isNullOrBlank()) {
            runCatching { Base64.getDecoder().decode(existing) }.getOrNull()?.takeIf { it.size == 32 }
        } else null
        val activeSeed = seedBytes ?: ByteArray(32).also {
            SecureRandom().nextBytes(it)
            vault.putSecret(VAULT_KEY_ED25519_SEED, Base64.getEncoder().encodeToString(it))
        }
        return try {
            summarizeEd25519Seed(activeSeed)
        } finally {
            Arrays.fill(activeSeed, 0.toByte())
        }
    }

    suspend fun loadUserEd25519PrivateSeedOrNull(): ByteArray? {
        val existing = secretVault?.getSecret(VAULT_KEY_ED25519_SEED) ?: return null
        return runCatching { Base64.getDecoder().decode(existing) }.getOrNull()?.takeIf { it.size == 32 }
    }

    suspend fun hasUserEd25519SigningKey(): Boolean =
        !secretVault?.getSecret(VAULT_KEY_ED25519_SEED).isNullOrBlank()

    suspend fun generateNewUserEd25519SigningKey(): Ed25519SigningKeySummary {
        val vault = secretVault ?: throw FileCryptoException("Secret vault is unavailable.")
        BouncyCastleInitializer.ensureInstalled()
        val gen = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
        val priv = gen.generateKeyPair().private as Ed25519PrivateKeyParameters
        val seed = priv.encoded
        return try {
            vault.putSecret(VAULT_KEY_ED25519_SEED, Base64.getEncoder().encodeToString(seed))
            summarizeEd25519Seed(seed)
        } finally {
            Arrays.fill(seed, 0.toByte())
        }
    }

    private fun summarizeEd25519Seed(seed: ByteArray): Ed25519SigningKeySummary {
        val priv = Ed25519PrivateKeyParameters(seed, 0)
        val pub = priv.generatePublicKey().encoded
        val fp = MessageDigest.getInstance("SHA-256").digest(pub).joinToString("") { "%02X".format(it) }
        val spki = SubjectPublicKeyInfo(AlgorithmIdentifier(EdECObjectIdentifiers.id_Ed25519), pub).getEncoded(ASN1Encoding.DER)
        val pem = buildString {
            append("-----BEGIN PUBLIC KEY-----\n")
            val b64 = Base64.getEncoder().encodeToString(spki)
            b64.chunked(64).forEach { append(it).append('\n') }
            append("-----END PUBLIC KEY-----\n")
        }
        val pgpArmored = OpenPgpDetachedVerifier.exportEd25519PublicKeyArmor(pub, userId = "1337 Suite User")
        return Ed25519SigningKeySummary(
            rawPublicKey = pub,
            fingerprintHex = fp,
            pemPublicKey = pem,
            openPgpArmoredPublicKey = pgpArmored
        )
    }

    companion object {
        const val VAULT_KEY_ED25519_SEED = "filecrypto_ed25519_signing_seed_b64"
        val PUBKEY_MAGIC = "1337PUBK".toByteArray(Charsets.US_ASCII)
        val PRIVKEY_MAGIC = "1337PRIV".toByteArray(Charsets.US_ASCII)
        val BACKUP_RKEY_MAGIC = PostQuantumBackupKeyManager.RECOVERY_MAGIC_BYTES
        val HKDF_INFO_FILE_ENC = "1337Suite-FileEnc-v1-X25519-MLKEM768".toByteArray(Charsets.UTF_8)

        private const val PUBKEY_ARMOR_BEGIN = "-----BEGIN 1337SUITE PQC PUBLIC KEY-----"
        private const val PUBKEY_ARMOR_END = "-----END 1337SUITE PQC PUBLIC KEY-----"
        private const val KEY_VERSION: Int = 1
        private const val PRIV_HEADER_BYTES = 8 + 1 + HybridPqPublicKey.KEY_ID_BYTES + 4 + 2 + 2 + 16 + 12
        private const val PRIV_PLAINTEXT_BYTES =
            HybridPqPublicKey.X25519_PUBLIC_BYTES +
                PostQuantumBackupKeyManager.X25519_PRIVATE_BYTES +
                HybridPqPublicKey.MLKEM768_PUBLIC_BYTES +
                PostQuantumBackupKeyManager.MLKEM768_PRIVATE_BYTES

        fun generateRecipientKeyPair(
            passphrase: CharArray,
            memoryKiB: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_MEMORY_KIB,
            iterations: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_ITERATIONS,
            lanes: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_LANES,
            secureRandom: SecureRandom = SecureRandom()
        ): GeneratedFileCryptoKeyBundle {
            require(passphrase.size >= 8) { "Key passphrase must be at least 8 characters." }
            PostQuantumBackupKeyManager.validateArgon2Params(memoryKiB, iterations, lanes)
            BouncyCastleInitializer.ensureInstalled()

            val xGen = X25519KeyPairGenerator().apply { init(X25519KeyGenerationParameters(secureRandom)) }
            val xPair = xGen.generateKeyPair()
            val xPub = (xPair.public as X25519PublicKeyParameters).encoded
            val xPriv = (xPair.private as X25519PrivateKeyParameters).encoded

            val mlGen = MLKEMKeyPairGenerator().apply { init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_768)) }
            val mlPair = mlGen.generateKeyPair()
            val mlPub = (mlPair.public as MLKEMPublicKeyParameters).encoded
            val mlPriv = (mlPair.private as MLKEMPrivateKeyParameters).encoded

            val pubKey = HybridPqPublicKey.fromRawPublicKeys(xPub, mlPub)
            val pubFileBytes = encodePublicKeyArmor(pubKey).toByteArray(Charsets.UTF_8)

            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
            val header = ByteBuffer.allocate(PRIV_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
                put(PRIVKEY_MAGIC)
                put(KEY_VERSION.toByte())
                put(pubKey.keyIdBytes)
                putInt(memoryKiB)
                putShort(iterations.toShort())
                putShort(lanes.toShort())
                put(salt)
                put(iv)
            }.array()

            val plaintext = ByteArray(PRIV_PLAINTEXT_BYTES)
            val derivedKey = PostQuantumBackupKeyManager.deriveArgon2idKey(passphrase, salt, memoryKiB, iterations, lanes)
            return try {
                var pos = 0
                System.arraycopy(xPub, 0, plaintext, pos, xPub.size); pos += xPub.size
                System.arraycopy(xPriv, 0, plaintext, pos, xPriv.size); pos += xPriv.size
                System.arraycopy(mlPub, 0, plaintext, pos, mlPub.size); pos += mlPub.size
                System.arraycopy(mlPriv, 0, plaintext, pos, mlPriv.size)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(128, iv))
                cipher.updateAAD(header)
                val ct = cipher.doFinal(plaintext)
                val out = ByteArray(header.size + ct.size)
                System.arraycopy(header, 0, out, 0, header.size)
                System.arraycopy(ct, 0, out, header.size, ct.size)
                GeneratedFileCryptoKeyBundle(pubKey, pubFileBytes, out)
            } finally {
                Arrays.fill(xPriv, 0.toByte())
                Arrays.fill(mlPriv, 0.toByte())
                Arrays.fill(plaintext, 0.toByte())
                Arrays.fill(derivedKey, 0.toByte())
            }
        }

        fun encodePublicKeyArmor(publicKey: HybridPqPublicKey): String {
            val raw = ByteBuffer.allocate(8 + 1 + 8 + 32 + 1184).order(ByteOrder.BIG_ENDIAN).apply {
                put(PUBKEY_MAGIC)
                put(KEY_VERSION.toByte())
                put(publicKey.keyIdBytes)
                put(publicKey.x25519Public)
                put(publicKey.mlkem768Public)
            }.array()
            val b64 = Base64.getEncoder().encodeToString(raw)
            return buildString {
                append(PUBKEY_ARMOR_BEGIN).append('\n')
                append("Key-ID: ").append(publicKey.keyIdHex).append("\n\n")
                b64.chunked(64).forEach { append(it).append('\n') }
                append(PUBKEY_ARMOR_END).append('\n')
            }
        }

        fun parsePublicKey(rawBytesOrText: ByteArray): HybridPqPublicKey? {
            val text = runCatching { String(rawBytesOrText, Charsets.UTF_8) }.getOrNull().orEmpty()
            val b64Payload = if (text.contains(PUBKEY_ARMOR_BEGIN)) {
                text.substringAfter(PUBKEY_ARMOR_BEGIN)
                    .substringBefore(PUBKEY_ARMOR_END)
                    .lines()
                    .filterNot { it.trim().startsWith("Key-ID:", ignoreCase = true) || it.isBlank() }
                    .joinToString("") { it.trim() }
            } else {
                // Allow raw binary 1337PUBK or Base64 from SuiteBackupManager
                if (rawBytesOrText.size == 8 + 1 + 8 + 32 + 1184 &&
                    rawBytesOrText.copyOfRange(0, 8).contentEquals(PUBKEY_MAGIC)
                ) {
                    return decodeBinaryPublicKey(rawBytesOrText)
                }
                text.trim().replace(Regex("\\s+"), "")
            }
            val decoded = runCatching { Base64.getDecoder().decode(b64Payload) }.getOrNull() ?: return null
            if (decoded.size == 8 + 1 + 8 + 32 + 1184 && decoded.copyOfRange(0, 8).contentEquals(PUBKEY_MAGIC)) {
                return decodeBinaryPublicKey(decoded)
            }
            return HybridPqPublicKey.decodeFromBase64(b64Payload)
        }

        private fun decodeBinaryPublicKey(raw: ByteArray): HybridPqPublicKey? {
            val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
            buf.position(8)
            val version = buf.get().toInt() and 0xFF
            if (version != KEY_VERSION) return null
            val keyId = ByteArray(8).also { buf.get(it) }
            val xPub = ByteArray(32).also { buf.get(it) }
            val mlPub = ByteArray(1184).also { buf.get(it) }
            val computed = PostQuantumBackupKeyManager.computeKeyId(xPub, mlPub)
            if (!MessageDigest.isEqual(computed, keyId)) return null
            return HybridPqPublicKey(keyId, xPub, mlPub)
        }

        fun unlockPrivateKey(keyBytes: ByteArray, passphrase: CharArray): UnlockedFileCryptoKeyPair {
            require(passphrase.isNotEmpty()) { "Private key passphrase is required." }
            if (keyBytes.size < PRIV_HEADER_BYTES + PRIV_PLAINTEXT_BYTES + 16) {
                throw FileCryptoException("Truncated or invalid .1337privkey / .1337recoverykey file.")
            }
            val magic = keyBytes.copyOfRange(0, 8)
            if (!magic.contentEquals(PRIVKEY_MAGIC) && !magic.contentEquals(BACKUP_RKEY_MAGIC)) {
                throw FileCryptoException("Invalid private key magic (expected 1337PRIV or 1337RKEY).")
            }
            val header = keyBytes.copyOfRange(0, PRIV_HEADER_BYTES)
            val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            buf.position(8)
            val version = buf.get().toInt() and 0xFF
            if (version != KEY_VERSION) throw FileCryptoException("Unsupported private key version: v$version")
            val keyId = ByteArray(8).also { buf.get(it) }
            val memKiB = buf.int
            val iters = buf.short.toInt() and 0xFFFF
            val lanes = buf.short.toInt() and 0xFFFF
            PostQuantumBackupKeyManager.validateArgon2Params(memKiB, iters, lanes)
            val salt = ByteArray(16).also { buf.get(it) }
            val iv = ByteArray(12).also { buf.get(it) }
            val ct = keyBytes.copyOfRange(PRIV_HEADER_BYTES, keyBytes.size)
            val derived = PostQuantumBackupKeyManager.deriveArgon2idKey(passphrase, salt, memKiB, iters, lanes)
            val plain = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derived, "AES"), GCMParameterSpec(128, iv))
                cipher.updateAAD(header)
                cipher.doFinal(ct)
            } catch (e: AEADBadTagException) {
                throw FileCryptoException("Wrong private key passphrase or tampered key file.", e)
            } finally {
                Arrays.fill(derived, 0.toByte())
            }
            if (plain.size != PRIV_PLAINTEXT_BYTES) {
                Arrays.fill(plain, 0.toByte())
                throw FileCryptoException("Invalid decrypted private key length.")
            }
            return try {
                var pos = 0
                val xPub = plain.copyOfRange(pos, pos + 32); pos += 32
                val xPriv = plain.copyOfRange(pos, pos + 32); pos += 32
                val mlPub = plain.copyOfRange(pos, pos + 1184); pos += 1184
                val mlPriv = plain.copyOfRange(pos, pos + 2400)
                val computed = PostQuantumBackupKeyManager.computeKeyId(xPub, mlPub)
                if (!MessageDigest.isEqual(computed, keyId)) {
                    Arrays.fill(xPriv, 0.toByte())
                    Arrays.fill(mlPriv, 0.toByte())
                    throw FileCryptoException("Private key ID verification failed.")
                }
                UnlockedFileCryptoKeyPair(HybridPqPublicKey(keyId, xPub, mlPub), xPriv, mlPriv)
            } finally {
                Arrays.fill(plain, 0.toByte())
            }
        }

        fun encapsulateFileWrappingKey(
            recipientPublicKey: HybridPqPublicKey,
            hkdfSalt: ByteArray,
            secureRandom: SecureRandom = SecureRandom()
        ): HybridPqEncapsulationResult {
            require(hkdfSalt.size == 16) { "Expected 16-byte HKDF salt." }
            BouncyCastleInitializer.ensureInstalled()
            val ephGen = X25519KeyPairGenerator().apply { init(X25519KeyGenerationParameters(secureRandom)) }
            val ephPair = ephGen.generateKeyPair()
            val ephPriv = ephPair.private as X25519PrivateKeyParameters
            val ephPubBytes = (ephPair.public as X25519PublicKeyParameters).encoded
            val ephPrivBytes = ephPriv.encoded

            val encap = MLKEMGenerator(secureRandom)
                .generateEncapsulated(MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, recipientPublicKey.mlkem768Public))
            val mlSecret = encap.secret.copyOf()
            val mlCt = encap.encapsulation.copyOf()
            val xSecret = ByteArray(32)
            val ikm = ByteArray(32 + mlSecret.size)
            return try {
                val agree = X25519Agreement().apply { init(ephPriv) }
                agree.calculateAgreement(X25519PublicKeyParameters(recipientPublicKey.x25519Public, 0), xSecret, 0)
                if (xSecret.all { it.toInt() == 0 }) throw FileCryptoException("Invalid X25519 public key.")
                System.arraycopy(xSecret, 0, ikm, 0, 32)
                System.arraycopy(mlSecret, 0, ikm, 32, mlSecret.size)
                val wrappingKey = PostQuantumBackupKeyManager.hkdfSha256(ikm, hkdfSalt, HKDF_INFO_FILE_ENC, 32)
                HybridPqEncapsulationResult(ephPubBytes, mlCt, wrappingKey)
            } finally {
                Arrays.fill(ephPrivBytes, 0.toByte())
                Arrays.fill(xSecret, 0.toByte())
                Arrays.fill(mlSecret, 0.toByte())
                Arrays.fill(ikm, 0.toByte())
                runCatching { encap.destroy() }
            }
        }

        fun decapsulateFileWrappingKey(
            unlockedKeyPair: UnlockedFileCryptoKeyPair,
            expectedKeyId: ByteArray,
            ephemeralX25519Public: ByteArray,
            mlkem768Ciphertext: ByteArray,
            hkdfSalt: ByteArray
        ): ByteArray {
            if (!MessageDigest.isEqual(unlockedKeyPair.publicKey.keyIdBytes, expectedKeyId)) {
                throw FileCryptoException("Private key ID does not match encrypted file recipient.")
            }
            BouncyCastleInitializer.ensureInstalled()
            val xPriv = X25519PrivateKeyParameters(unlockedKeyPair.x25519Private, 0)
            val mlPriv = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, unlockedKeyPair.mlkem768Private)
            val xSecret = ByteArray(32)
            val mlSecret = MLKEMExtractor(mlPriv).extractSecret(mlkem768Ciphertext)
            val ikm = ByteArray(32 + mlSecret.size)
            return try {
                val agree = X25519Agreement().apply { init(xPriv) }
                agree.calculateAgreement(X25519PublicKeyParameters(ephemeralX25519Public, 0), xSecret, 0)
                if (xSecret.all { it.toInt() == 0 }) throw FileCryptoException("Invalid ephemeral X25519 public key.")
                System.arraycopy(xSecret, 0, ikm, 0, 32)
                System.arraycopy(mlSecret, 0, ikm, 32, mlSecret.size)
                PostQuantumBackupKeyManager.hkdfSha256(ikm, hkdfSalt, HKDF_INFO_FILE_ENC, 32)
            } finally {
                Arrays.fill(xSecret, 0.toByte())
                Arrays.fill(mlSecret, 0.toByte())
                Arrays.fill(ikm, 0.toByte())
            }
        }
    }
}
