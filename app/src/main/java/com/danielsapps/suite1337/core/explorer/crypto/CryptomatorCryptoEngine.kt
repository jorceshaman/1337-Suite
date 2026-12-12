package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.AESWrapEngine
import org.bouncycastle.crypto.generators.SCrypt
import org.bouncycastle.crypto.macs.CMac
import org.bouncycastle.crypto.params.KeyParameter
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed class CryptomatorException(message: String, cause: Throwable? = null) : IOException(message, cause)

class CryptomatorInvalidPasswordException(message: String = "Incorrect vault password.") :
    CryptomatorException(message)

class CryptomatorUnsupportedFormatException(message: String) :
    CryptomatorException(message)

class CryptomatorAuthenticationException(message: String, cause: Throwable? = null) :
    CryptomatorException(message, cause)

class CryptomatorVaultLockedException(message: String = "Cryptomator vault is locked.") :
    CryptomatorException(message)

/**
 * Holds the raw 256-bit encryption key (`encKey`) and 256-bit MAC key (`macKey`) strictly in
 * mutable heap byte arrays and overwrites them immediately upon [lock] / [close].
 */
class VaultMasterKey internal constructor(
    private val encKeyBytes: ByteArray,
    private val macKeyBytes: ByteArray
) : Closeable {

    init {
        require(encKeyBytes.size == KEY_BYTES) { "encKey must be $KEY_BYTES bytes" }
        require(macKeyBytes.size == KEY_BYTES) { "macKey must be $KEY_BYTES bytes" }
    }

    @Volatile
    var isDestroyed: Boolean = false
        private set

    private val lockObj = Any()

    internal fun <T> withKeys(block: (encKey: ByteArray, macKey: ByteArray) -> T): T =
        synchronized(lockObj) {
            if (isDestroyed) throw CryptomatorVaultLockedException()
            block(encKeyBytes, macKeyBytes)
        }

    fun copyRawCombinedKey(): ByteArray = synchronized(lockObj) {
        if (isDestroyed) throw CryptomatorVaultLockedException()
        val combined = ByteArray(KEY_BYTES * 2)
        System.arraycopy(encKeyBytes, 0, combined, 0, KEY_BYTES)
        System.arraycopy(macKeyBytes, 0, combined, KEY_BYTES, KEY_BYTES)
        combined
    }

    fun zeroize() {
        synchronized(lockObj) {
            encKeyBytes.fill(0)
            macKeyBytes.fill(0)
            isDestroyed = true
        }
    }

    override fun close() = zeroize()

    companion object {
        const val KEY_BYTES = 32

        fun generate(random: SecureRandom = SecureRandom()): VaultMasterKey {
            val enc = ByteArray(KEY_BYTES)
            val mac = ByteArray(KEY_BYTES)
            random.nextBytes(enc)
            random.nextBytes(mac)
            return VaultMasterKey(enc, mac)
        }

        fun fromRawCopies(encKey: ByteArray, macKey: ByteArray): VaultMasterKey =
            VaultMasterKey(encKey.copyOf(), macKey.copyOf())
    }
}

data class VaultConfig(
    val jti: String,
    val format: Int,
    val cipherCombo: String,
    val shorteningThreshold: Int,
    val kid: String = MASTERKEY_KID
) {
    companion object {
        const val SUPPORTED_FORMAT = 8
        const val SUPPORTED_CIPHER_COMBO = "SIV_GCM"
        const val DEFAULT_SHORTENING_THRESHOLD = 220
        const val MIN_SHORTENING_THRESHOLD = 36
        const val MAX_SHORTENING_THRESHOLD = 220
        const val MASTERKEY_KID = "masterkeyfile:masterkey.cryptomator"
        const val VAULT_CONFIG_FILENAME = "vault.cryptomator"
        const val MASTERKEY_FILENAME = "masterkey.cryptomator"
    }
}

/**
 * Codec for `masterkey.cryptomator` using `scrypt` key derivation, RFC 3394 `AESWrapEngine`,
 * and `HMAC-SHA256` `versionMac` verification.
 */
object MasterkeyFileCodec {
    const val FORMAT_8_MASTERKEY_VERSION = 999
    const val DEFAULT_SCRYPT_COST = 32_768
    const val DEFAULT_SCRYPT_BLOCK_SIZE = 8
    private const val SCRYPT_PARALLELIZATION = 1
    private const val KEK_BYTES = 32
    private const val SALT_BYTES = 8

    fun createMasterkeyJson(
        masterKey: VaultMasterKey,
        password: CharArray,
        scryptCostParam: Int = DEFAULT_SCRYPT_COST,
        scryptBlockSize: Int = DEFAULT_SCRYPT_BLOCK_SIZE,
        version: Int = FORMAT_8_MASTERKEY_VERSION,
        random: SecureRandom = SecureRandom()
    ): String {
        require(password.isNotEmpty()) { "Vault password must not be empty." }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val pwBytes = charArrayToUtf8Bytes(password)
        val kek = try {
            SCrypt.generate(pwBytes, salt, scryptCostParam, scryptBlockSize, SCRYPT_PARALLELIZATION, KEK_BYTES)
        } finally {
            pwBytes.fill(0)
        }
        try {
            val (wrappedPrimary, wrappedHmac, versionMac) = masterKey.withKeys { encKey, macKey ->
                val wrapper = AESWrapEngine()
                wrapper.init(true, KeyParameter(kek))
                val wEnc = wrapper.wrap(encKey, 0, encKey.size)
                val wMac = wrapper.wrap(macKey, 0, macKey.size)
                val vMac = computeVersionMac(macKey, version)
                Triple(wEnc, wMac, vMac)
            }
            val b64 = Base64.getEncoder()
            val obj = ImmichJson.obj(
                "version" to version,
                "scryptSalt" to b64.encodeToString(salt),
                "scryptCostParam" to scryptCostParam,
                "scryptBlockSize" to scryptBlockSize,
                "primaryMasterKey" to b64.encodeToString(wrappedPrimary),
                "hmacMasterKey" to b64.encodeToString(wrappedHmac),
                "versionMac" to b64.encodeToString(versionMac)
            )
            return ImmichJson.stringify(obj)
        } finally {
            kek.fill(0)
        }
    }

    fun unlockMasterkeyJson(
        rawJson: String,
        password: CharArray
    ): Pair<VaultMasterKey, Int> {
        if (password.isEmpty()) throw CryptomatorInvalidPasswordException("Enter a vault password.")
        val root = ImmichJson.parseObjectOrNull(rawJson)
            ?: throw CryptomatorUnsupportedFormatException("Invalid masterkey.cryptomator JSON.")
        val version = root.int("version")
            ?: throw CryptomatorUnsupportedFormatException("Missing masterkey version.")
        val saltB64 = root.nonBlankString("scryptSalt")
            ?: throw CryptomatorUnsupportedFormatException("Missing scryptSalt.")
        val costParam = root.int("scryptCostParam")
            ?: throw CryptomatorUnsupportedFormatException("Missing scryptCostParam.")
        val blockSize = root.int("scryptBlockSize")
            ?: throw CryptomatorUnsupportedFormatException("Missing scryptBlockSize.")
        val primaryB64 = root.nonBlankString("primaryMasterKey")
            ?: throw CryptomatorUnsupportedFormatException("Missing primaryMasterKey.")
        val hmacB64 = root.nonBlankString("hmacMasterKey")
            ?: throw CryptomatorUnsupportedFormatException("Missing hmacMasterKey.")
        val versionMacB64 = root.nonBlankString("versionMac")

        if (costParam <= 1 || (costParam and (costParam - 1)) != 0 || costParam > 1_048_576) {
            throw CryptomatorUnsupportedFormatException("Unsupported scrypt cost parameter: $costParam")
        }
        if (blockSize < 1 || blockSize > 64) {
            throw CryptomatorUnsupportedFormatException("Unsupported scrypt block size: $blockSize")
        }

        val b64 = Base64.getDecoder()
        val salt = decodeBase64Strict(saltB64, b64, "scryptSalt")
        val wrappedPrimary = decodeBase64Strict(primaryB64, b64, "primaryMasterKey")
        val wrappedHmac = decodeBase64Strict(hmacB64, b64, "hmacMasterKey")
        val expectedVersionMac = versionMacB64?.let { decodeBase64Strict(it, b64, "versionMac") }

        val pwBytes = charArrayToUtf8Bytes(password)
        val kek = try {
            SCrypt.generate(pwBytes, salt, costParam, blockSize, SCRYPT_PARALLELIZATION, KEK_BYTES)
        } finally {
            pwBytes.fill(0)
        }

        var encKey: ByteArray? = null
        var macKey: ByteArray? = null
        try {
            val wrapper = AESWrapEngine()
            wrapper.init(false, KeyParameter(kek))
            encKey = try {
                wrapper.unwrap(wrappedPrimary, 0, wrappedPrimary.size)
            } catch (_: InvalidCipherTextException) {
                throw CryptomatorInvalidPasswordException()
            }
            macKey = try {
                wrapper.unwrap(wrappedHmac, 0, wrappedHmac.size)
            } catch (_: InvalidCipherTextException) {
                encKey.fill(0)
                throw CryptomatorInvalidPasswordException()
            }
            if (encKey.size != VaultMasterKey.KEY_BYTES || macKey.size != VaultMasterKey.KEY_BYTES) {
                encKey.fill(0)
                macKey.fill(0)
                throw CryptomatorUnsupportedFormatException("Unwrapped master keys have invalid lengths.")
            }
            if (expectedVersionMac != null) {
                val actualMac = computeVersionMac(macKey, version)
                if (!MessageDigest.isEqual(actualMac, expectedVersionMac)) {
                    encKey.fill(0)
                    macKey.fill(0)
                    throw CryptomatorAuthenticationException("Masterkey version MAC verification failed.")
                }
            }
            return VaultMasterKey(encKey, macKey) to version
        } finally {
            kek.fill(0)
        }
    }

    private fun computeVersionMac(macKey: ByteArray, version: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(macKey, "HmacSHA256"))
        val versionBytes = ByteBuffer.allocate(4).putInt(version).array()
        return mac.doFinal(versionBytes)
    }

    private fun charArrayToUtf8Bytes(chars: CharArray): ByteArray {
        val byteBuf = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val out = ByteArray(byteBuf.remaining())
        byteBuf.get(out)
        if (byteBuf.hasArray()) {
            byteBuf.array().fill(0)
        }
        return out
    }

    private fun decodeBase64Strict(value: String, decoder: Base64.Decoder, label: String): ByteArray =
        try {
            decoder.decode(value.trim())
        } catch (e: IllegalArgumentException) {
            throw CryptomatorUnsupportedFormatException("Malformed base64 field '$label': ${e.message}")
        }
}

/**
 * Verifies and signs Format 8 `vault.cryptomator` compact HMAC JWTs (`HS256`, `HS384`, `HS512`).
 */
object VaultConfigJwtCodec {

    fun createSignedJwt(
        masterKey: VaultMasterKey,
        shorteningThreshold: Int = VaultConfig.DEFAULT_SHORTENING_THRESHOLD,
        jti: String = UUID.randomUUID().toString(),
        kid: String = VaultConfig.MASTERKEY_KID
    ): String {
        val clampedThreshold = shorteningThreshold.coerceIn(
            VaultConfig.MIN_SHORTENING_THRESHOLD,
            VaultConfig.MAX_SHORTENING_THRESHOLD
        )
        val headerJson = ImmichJson.stringify(
            ImmichJson.obj(
                "kid" to kid,
                "typ" to "JWT",
                "alg" to "HS256"
            )
        )
        val payloadJson = ImmichJson.stringify(
            ImmichJson.obj(
                "jti" to jti,
                "format" to VaultConfig.SUPPORTED_FORMAT,
                "cipherCombo" to VaultConfig.SUPPORTED_CIPHER_COMBO,
                "shorteningThreshold" to clampedThreshold
            )
        )
        val b64Url = Base64.getUrlEncoder().withoutPadding()
        val signingInput = "${b64Url.encodeToString(headerJson.toByteArray(StandardCharsets.UTF_8))}." +
            b64Url.encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8))
        val rawKey = masterKey.copyRawCombinedKey()
        val sig = try {
            computeHmac("HmacSHA256", rawKey, signingInput.toByteArray(StandardCharsets.US_ASCII))
        } finally {
            rawKey.fill(0)
        }
        return "$signingInput.${b64Url.encodeToString(sig)}"
    }

    fun verifyAndParse(jwtCompact: String, masterKey: VaultMasterKey): VaultConfig {
        val trimmed = jwtCompact.trim()
        val parts = trimmed.split('.')
        if (parts.size != 3 || parts.any { it.isBlank() }) {
            throw CryptomatorUnsupportedFormatException("Invalid vault.cryptomator JWT structure.")
        }
        val b64Url = Base64.getUrlDecoder()
        val headerJson = try {
            String(b64Url.decode(parts[0]), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw CryptomatorUnsupportedFormatException("Malformed vault.cryptomator JWT header.")
        }
        val headerObj = ImmichJson.parseObjectOrNull(headerJson)
            ?: throw CryptomatorUnsupportedFormatException("Invalid vault.cryptomator JWT header JSON.")
        val alg = headerObj.nonBlankString("alg")
            ?: throw CryptomatorUnsupportedFormatException("Missing JWT alg header.")
        val jcaAlg = when (alg) {
            "HS256" -> "HmacSHA256"
            "HS384" -> "HmacSHA384"
            "HS512" -> "HmacSHA512"
            else -> throw CryptomatorUnsupportedFormatException("Unsupported vault JWT algorithm: $alg")
        }

        val signingInput = "${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.US_ASCII)
        val providedSig = try {
            b64Url.decode(parts[2])
        } catch (_: IllegalArgumentException) {
            throw CryptomatorAuthenticationException("Malformed vault.cryptomator JWT signature.")
        }
        val rawKey = masterKey.copyRawCombinedKey()
        val expectedSig = try {
            computeHmac(jcaAlg, rawKey, signingInput)
        } finally {
            rawKey.fill(0)
        }
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            throw CryptomatorAuthenticationException("Vault configuration JWT signature verification failed.")
        }

        val payloadJson = try {
            String(b64Url.decode(parts[1]), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            throw CryptomatorUnsupportedFormatException("Malformed vault.cryptomator JWT payload.")
        }
        val payloadObj = ImmichJson.parseObjectOrNull(payloadJson)
            ?: throw CryptomatorUnsupportedFormatException("Invalid vault.cryptomator JWT payload JSON.")
        val format = payloadObj.int("format")
            ?: throw CryptomatorUnsupportedFormatException("Missing vault format claim.")
        val cipherCombo = payloadObj.nonBlankString("cipherCombo")
            ?: throw CryptomatorUnsupportedFormatException("Missing vault cipherCombo claim.")
        if (format != VaultConfig.SUPPORTED_FORMAT || cipherCombo != VaultConfig.SUPPORTED_CIPHER_COMBO) {
            throw CryptomatorUnsupportedFormatException(
                "Unsupported vault format ($format) or cipherCombo ($cipherCombo)."
            )
        }
        val threshold = (payloadObj.int("shorteningThreshold") ?: VaultConfig.DEFAULT_SHORTENING_THRESHOLD)
            .coerceIn(VaultConfig.MIN_SHORTENING_THRESHOLD, VaultConfig.MAX_SHORTENING_THRESHOLD)
        return VaultConfig(
            jti = payloadObj.nonBlankString("jti").orEmpty(),
            format = format,
            cipherCombo = cipherCombo,
            shorteningThreshold = threshold,
            kid = headerObj.nonBlankString("kid") ?: VaultConfig.MASTERKEY_KID
        )
    }

    private fun computeHmac(algorithm: String, keyBytes: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(keyBytes, algorithm))
        return mac.doFinal(data)
    }
}

/**
 * Pure-Kotlin RFC 5297 `AES-SIV` deterministic AEAD using BouncyCastle `CMac(AESEngine)` and
 * Android/JVM JCA `AES/CTR/NoPadding`.
 */
object AesSivCipher {
    private const val BLOCK_SIZE = 16
    private val ZERO_BLOCK = ByteArray(BLOCK_SIZE)

    fun encrypt(
        macKey: ByteArray,
        encKey: ByteArray,
        plaintext: ByteArray,
        vararg associatedData: ByteArray
    ): ByteArray {
        val v = s2v(macKey, associatedData, plaintext)
        val q = clearCounterBits(v)
        val cipherText = aesCtr(Cipher.ENCRYPT_MODE, encKey, q, plaintext)
        val out = ByteArray(BLOCK_SIZE + cipherText.size)
        System.arraycopy(v, 0, out, 0, BLOCK_SIZE)
        System.arraycopy(cipherText, 0, out, BLOCK_SIZE, cipherText.size)
        return out
    }

    fun decrypt(
        macKey: ByteArray,
        encKey: ByteArray,
        sivCiphertext: ByteArray,
        vararg associatedData: ByteArray
    ): ByteArray {
        if (sivCiphertext.size < BLOCK_SIZE) {
            throw CryptomatorAuthenticationException("Ciphertext shorter than 16-byte SIV tag.")
        }
        val v = sivCiphertext.copyOfRange(0, BLOCK_SIZE)
        val q = clearCounterBits(v)
        val cipherOnly = sivCiphertext.copyOfRange(BLOCK_SIZE, sivCiphertext.size)
        val plaintext = aesCtr(Cipher.DECRYPT_MODE, encKey, q, cipherOnly)
        val expectedV = s2v(macKey, associatedData, plaintext)
        if (!MessageDigest.isEqual(v, expectedV)) {
            plaintext.fill(0)
            throw CryptomatorAuthenticationException("AES-SIV authentication failed.")
        }
        return plaintext
    }

    internal fun s2v(macKey: ByteArray, associatedData: Array<out ByteArray>, plaintext: ByteArray): ByteArray {
        var d = aesCmac(macKey, ZERO_BLOCK)
        for (ad in associatedData) {
            d = xor(dbl(d), aesCmac(macKey, ad))
        }
        val t = if (plaintext.size >= BLOCK_SIZE) {
            val copy = plaintext.copyOf()
            val start = copy.size - BLOCK_SIZE
            for (i in 0 until BLOCK_SIZE) {
                copy[start + i] = (copy[start + i].toInt() xor d[i].toInt()).toByte()
            }
            copy
        } else {
            val padded = ByteArray(BLOCK_SIZE)
            System.arraycopy(plaintext, 0, padded, 0, plaintext.size)
            padded[plaintext.size] = 0x80.toByte()
            xor(dbl(d), padded)
        }
        return aesCmac(macKey, t)
    }

    private fun aesCmac(key: ByteArray, input: ByteArray): ByteArray {
        val cmac = CMac(AESEngine.newInstance())
        cmac.init(KeyParameter(key))
        cmac.update(input, 0, input.size)
        val out = ByteArray(BLOCK_SIZE)
        cmac.doFinal(out, 0)
        return out
    }

    private fun aesCtr(mode: Int, encKey: ByteArray, iv: ByteArray, input: ByteArray): ByteArray {
        if (input.isEmpty()) return ByteArray(0)
        return try {
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(mode, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv))
            cipher.doFinal(input)
        } catch (e: GeneralSecurityException) {
            throw CryptomatorAuthenticationException("AES-CTR operation failed.", e)
        }
    }

    private fun clearCounterBits(v: ByteArray): ByteArray {
        val q = v.copyOf()
        q[8] = (q[8].toInt() and 0x7F).toByte()
        q[12] = (q[12].toInt() and 0x7F).toByte()
        return q
    }

    private fun dbl(block: ByteArray): ByteArray {
        val out = ByteArray(BLOCK_SIZE)
        var carry = 0
        for (i in BLOCK_SIZE - 1 downTo 0) {
            val b = block[i].toInt() and 0xFF
            out[i] = ((b shl 1) or carry).toByte()
            carry = (b ushr 7) and 1
        }
        if (carry != 0) {
            out[BLOCK_SIZE - 1] = (out[BLOCK_SIZE - 1].toInt() xor 0x87).toByte()
        }
        return out
    }

    private fun xor(a: ByteArray, b: ByteArray): ByteArray {
        val out = ByteArray(a.size)
        for (i in a.indices) {
            out[i] = (a[i].toInt() xor b[i].toInt()).toByte()
        }
        return out
    }
}

sealed interface EncryptedEntryName {
    val storageName: String
    val fullC9rName: String

    data class Inline(override val fullC9rName: String) : EncryptedEntryName {
        override val storageName: String get() = fullC9rName
    }

    data class Shortened(
        val shortDirName: String,
        override val fullC9rName: String
    ) : EncryptedEntryName {
        override val storageName: String get() = shortDirName
    }
}

/**
 * Cryptomator Format 8 directory hashing (`SHA-1` + RFC 4648 Base32) and filename encryption
 * (Base64url `.c9r` / `.c9s` shortened directories).
 */
object CryptomatorPathCodec {
    const val EXT_C9R = ".c9r"
    const val EXT_C9S = ".c9s"
    const val DIR_FILE_NAME = "dir.c9r"
    const val SYMLINK_FILE_NAME = "symlink.c9r"
    const val CONTENTS_FILE_NAME = "contents.c9r"
    const val SHORTENED_NAME_FILE = "name.c9s"
    const val LEGACY_SHORTENED_NAME_FILE = "name.lng"
    const val ROOT_DIR_ID = ""

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun hashDirectoryId(masterKey: VaultMasterKey, dirId: String): String {
        val encrypted = masterKey.withKeys { encKey, macKey ->
            AesSivCipher.encrypt(
                macKey = macKey,
                encKey = encKey,
                plaintext = dirId.toByteArray(StandardCharsets.UTF_8)
            )
        }
        val sha1 = MessageDigest.getInstance("SHA-1").digest(encrypted)
        return encodeBase32NoPad(sha1)
    }

    fun relativeDirBucketPath(masterKey: VaultMasterKey, dirId: String): String {
        val hash = hashDirectoryId(masterKey, dirId)
        return "d/${hash.substring(0, 2)}/${hash.substring(2)}"
    }

    fun encryptName(
        masterKey: VaultMasterKey,
        parentDirId: String,
        cleartextName: String,
        shorteningThreshold: Int = VaultConfig.DEFAULT_SHORTENING_THRESHOLD
    ): EncryptedEntryName {
        val siv = masterKey.withKeys { encKey, macKey ->
            AesSivCipher.encrypt(
                macKey,
                encKey,
                cleartextName.toByteArray(StandardCharsets.UTF_8),
                parentDirId.toByteArray(StandardCharsets.UTF_8)
            )
        }
        val c9rName = Base64.getUrlEncoder().encodeToString(siv) + EXT_C9R
        return if (c9rName.length > shorteningThreshold) {
            val sha1 = MessageDigest.getInstance("SHA-1")
                .digest(c9rName.toByteArray(StandardCharsets.UTF_8))
            val shortBase = Base64.getUrlEncoder().withoutPadding().encodeToString(sha1)
            EncryptedEntryName.Shortened(
                shortDirName = shortBase + EXT_C9S,
                fullC9rName = c9rName
            )
        } else {
            EncryptedEntryName.Inline(c9rName)
        }
    }

    fun decryptName(
        masterKey: VaultMasterKey,
        parentDirId: String,
        c9rName: String
    ): String {
        if (!c9rName.endsWith(EXT_C9R)) {
            throw CryptomatorUnsupportedFormatException("Expected .c9r name but got: $c9rName")
        }
        val b64Body = c9rName.removeSuffix(EXT_C9R)
        val decoded = try {
            Base64.getUrlDecoder().decode(b64Body)
        } catch (e: IllegalArgumentException) {
            throw CryptomatorAuthenticationException("Malformed encrypted entry name.", e)
        }
        val plainBytes = masterKey.withKeys { encKey, macKey ->
            AesSivCipher.decrypt(
                macKey,
                encKey,
                decoded,
                parentDirId.toByteArray(StandardCharsets.UTF_8)
            )
        }
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    internal fun encodeBase32NoPad(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bitsLeft = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                val idx = (buffer shr (bitsLeft - 5)) and 0x1F
                sb.append(BASE32_ALPHABET[idx])
                bitsLeft -= 5
            }
        }
        if (bitsLeft > 0) {
            val idx = (buffer shl (5 - bitsLeft)) and 0x1F
            sb.append(BASE32_ALPHABET[idx])
        }
        return sb.toString()
    }
}

/**
 * Streaming Cryptomator Format 8 `SIV_GCM` content cryptor:
 * - `68-byte` file header (`12-byte` nonce + `40-byte` encrypted `[8x 0xFF || 32-byte contentKey]` + `16-byte` tag)
 * - `32 KiB` cleartext chunks -> `32,796-byte` encrypted chunks (`12-byte` nonce + ciphertext + `16-byte` tag)
 * - AAD per chunk = `BigEndianInt64(chunkIndex) || headerNonce` (`20` bytes)
 */
object CryptomatorContentCrypto {
    const val HEADER_NONCE_SIZE = 12
    const val HEADER_PAYLOAD_SIZE = 40
    const val HEADER_TAG_SIZE = 16
    const val HEADER_SIZE = HEADER_NONCE_SIZE + HEADER_PAYLOAD_SIZE + HEADER_TAG_SIZE // 68 bytes
    const val CONTENT_KEY_SIZE = 32
    const val CLEARTEXT_CHUNK_SIZE = 32 * 1024 // 32 KiB
    const val CHUNK_NONCE_SIZE = 12
    const val CHUNK_TAG_SIZE = 16
    const val ENCRYPTED_CHUNK_OVERHEAD = CHUNK_NONCE_SIZE + CHUNK_TAG_SIZE // 28 bytes
    const val ENCRYPTED_CHUNK_SIZE = CLEARTEXT_CHUNK_SIZE + ENCRYPTED_CHUNK_OVERHEAD // 32,796 bytes

    private val HEADER_RESERVED_PREFIX = ByteArray(8) { 0xFF.toByte() }

    fun cleartextSizeFromEncryptedSize(encryptedBytes: Long): Long {
        if (encryptedBytes <= HEADER_SIZE.toLong()) return 0L
        val payloadBytes = encryptedBytes - HEADER_SIZE.toLong()
        val fullChunks = payloadBytes / ENCRYPTED_CHUNK_SIZE.toLong()
        val remainder = payloadBytes % ENCRYPTED_CHUNK_SIZE.toLong()
        val extraClear = when {
            remainder == 0L -> 0L
            remainder <= ENCRYPTED_CHUNK_OVERHEAD.toLong() -> 0L
            else -> remainder - ENCRYPTED_CHUNK_OVERHEAD.toLong()
        }
        return fullChunks * CLEARTEXT_CHUNK_SIZE.toLong() + extraClear
    }

    fun encryptedSizeFromCleartextSize(cleartextBytes: Long): Long {
        if (cleartextBytes <= 0L) return HEADER_SIZE.toLong()
        val fullChunks = cleartextBytes / CLEARTEXT_CHUNK_SIZE.toLong()
        val remainder = cleartextBytes % CLEARTEXT_CHUNK_SIZE.toLong()
        return HEADER_SIZE.toLong() +
            fullChunks * ENCRYPTED_CHUNK_SIZE.toLong() +
            if (remainder > 0L) remainder + ENCRYPTED_CHUNK_OVERHEAD.toLong() else 0L
    }

    internal data class DecryptedHeader(
        val headerNonce: ByteArray,
        val contentKey: ByteArray
    ) : Closeable {
        override fun close() {
            contentKey.fill(0)
        }
    }

    internal fun createEncryptedHeader(
        masterKey: VaultMasterKey,
        random: SecureRandom = SecureRandom()
    ): Pair<ByteArray, DecryptedHeader> {
        val headerNonce = ByteArray(HEADER_NONCE_SIZE).also(random::nextBytes)
        val contentKey = ByteArray(CONTENT_KEY_SIZE).also(random::nextBytes)
        val plainHeader = ByteArray(HEADER_PAYLOAD_SIZE)
        System.arraycopy(HEADER_RESERVED_PREFIX, 0, plainHeader, 0, 8)
        System.arraycopy(contentKey, 0, plainHeader, 8, CONTENT_KEY_SIZE)
        try {
            val encrypted = masterKey.withKeys { encKey, _ ->
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, headerNonce))
                cipher.doFinal(plainHeader)
            }
            val header = ByteArray(HEADER_SIZE)
            System.arraycopy(headerNonce, 0, header, 0, HEADER_NONCE_SIZE)
            System.arraycopy(encrypted, 0, header, HEADER_NONCE_SIZE, encrypted.size)
            return header to DecryptedHeader(headerNonce, contentKey)
        } catch (e: GeneralSecurityException) {
            contentKey.fill(0)
            throw CryptomatorAuthenticationException("Failed to encrypt file header.", e)
        } finally {
            plainHeader.fill(0)
        }
    }

    internal fun decryptHeader(masterKey: VaultMasterKey, headerBytes: ByteArray): DecryptedHeader {
        if (headerBytes.size != HEADER_SIZE) {
            throw CryptomatorAuthenticationException("Invalid encrypted file header length: ${headerBytes.size}")
        }
        val headerNonce = headerBytes.copyOfRange(0, HEADER_NONCE_SIZE)
        val encPayload = headerBytes.copyOfRange(HEADER_NONCE_SIZE, HEADER_SIZE)
        val plainHeader = try {
            masterKey.withKeys { encKey, _ ->
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, headerNonce))
                cipher.doFinal(encPayload)
            }
        } catch (e: GeneralSecurityException) {
            throw CryptomatorAuthenticationException("File header authentication failed.", e)
        }
        try {
            if (plainHeader.size != HEADER_PAYLOAD_SIZE) {
                throw CryptomatorAuthenticationException("Unexpected decrypted header size.")
            }
            val contentKey = plainHeader.copyOfRange(8, HEADER_PAYLOAD_SIZE)
            return DecryptedHeader(headerNonce, contentKey)
        } finally {
            plainHeader.fill(0)
        }
    }

    internal fun buildChunkAad(chunkIndex: Long, headerNonce: ByteArray): ByteArray {
        val aad = ByteArray(8 + HEADER_NONCE_SIZE)
        ByteBuffer.wrap(aad, 0, 8).putLong(chunkIndex)
        System.arraycopy(headerNonce, 0, aad, 8, HEADER_NONCE_SIZE)
        return aad
    }

    internal fun encryptChunk(
        header: DecryptedHeader,
        chunkIndex: Long,
        cleartext: ByteArray,
        offset: Int,
        length: Int,
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        val nonce = ByteArray(CHUNK_NONCE_SIZE).also(random::nextBytes)
        val aad = buildChunkAad(chunkIndex, header.headerNonce)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(header.contentKey, "AES"),
                GCMParameterSpec(128, nonce)
            )
            cipher.updateAAD(aad)
            val enc = cipher.doFinal(cleartext, offset, length)
            val out = ByteArray(CHUNK_NONCE_SIZE + enc.size)
            System.arraycopy(nonce, 0, out, 0, CHUNK_NONCE_SIZE)
            System.arraycopy(enc, 0, out, CHUNK_NONCE_SIZE, enc.size)
            out
        } catch (e: GeneralSecurityException) {
            throw CryptomatorAuthenticationException("Failed to encrypt chunk $chunkIndex.", e)
        }
    }

    internal fun decryptChunk(
        header: DecryptedHeader,
        chunkIndex: Long,
        encryptedChunk: ByteArray,
        length: Int
    ): ByteArray {
        if (length < ENCRYPTED_CHUNK_OVERHEAD) {
            throw CryptomatorAuthenticationException("Encrypted chunk $chunkIndex is truncated ($length bytes).")
        }
        val nonce = encryptedChunk.copyOfRange(0, CHUNK_NONCE_SIZE)
        val aad = buildChunkAad(chunkIndex, header.headerNonce)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(header.contentKey, "AES"),
                GCMParameterSpec(128, nonce)
            )
            cipher.updateAAD(aad)
            cipher.doFinal(encryptedChunk, CHUNK_NONCE_SIZE, length - CHUNK_NONCE_SIZE)
        } catch (e: GeneralSecurityException) {
            throw CryptomatorAuthenticationException("Chunk $chunkIndex failed authentication.", e)
        }
    }

    internal fun readFully(input: InputStream, buffer: ByteArray, offset: Int = 0, maxBytes: Int = buffer.size): Int {
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buffer, offset + total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        return total
    }
}

/**
 * Streaming encrypting [OutputStream] emitting a Cryptomator Format 8 `68-byte` header followed
 * by `32 KiB` `AES-256-GCM` chunks. Zeros content key and cleartext buffer immediately in [close].
 */
class CryptomatorEncryptingOutputStream(
    private val delegate: OutputStream,
    private val masterKey: VaultMasterKey,
    private val random: SecureRandom = SecureRandom()
) : OutputStream() {

    private val headerAndKey = CryptomatorContentCrypto.createEncryptedHeader(masterKey, random)
    private var headerWritten = false
    private val cleartextBuf = ByteArray(CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE)
    private var bufPos = 0
    private var chunkIndex = 0L
    private var closed = false

    private fun ensureHeaderWritten() {
        if (!headerWritten) {
            delegate.write(headerAndKey.first)
            headerWritten = true
        }
    }

    override fun write(b: Int) {
        checkOpen()
        cleartextBuf[bufPos++] = b.toByte()
        if (bufPos == cleartextBuf.size) {
            flushChunk()
        }
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        checkOpen()
        if (len <= 0) return
        var cursor = off
        var remaining = len
        while (remaining > 0) {
            val space = cleartextBuf.size - bufPos
            val toCopy = minOf(space, remaining)
            System.arraycopy(b, cursor, cleartextBuf, bufPos, toCopy)
            bufPos += toCopy
            cursor += toCopy
            remaining -= toCopy
            if (bufPos == cleartextBuf.size) {
                flushChunk()
            }
        }
    }

    private fun flushChunk() {
        if (bufPos <= 0) return
        ensureHeaderWritten()
        val enc = CryptomatorContentCrypto.encryptChunk(
            header = headerAndKey.second,
            chunkIndex = chunkIndex++,
            cleartext = cleartextBuf,
            offset = 0,
            length = bufPos,
            random = random
        )
        delegate.write(enc)
        cleartextBuf.fill(0)
        bufPos = 0
    }

    override fun flush() {
        if (!closed) {
            ensureHeaderWritten()
            delegate.flush()
        }
    }

    override fun close() {
        if (closed) return
        var error: Throwable? = null
        try {
            ensureHeaderWritten()
            if (bufPos > 0) {
                flushChunk()
            }
            delegate.flush()
        } catch (t: Throwable) {
            error = t
        } finally {
            closed = true
            cleartextBuf.fill(0)
            headerAndKey.second.close()
            try {
                delegate.close()
            } catch (closeErr: Throwable) {
                if (error == null) error = closeErr
            }
        }
        if (error != null) throw error
    }

    private fun checkOpen() {
        if (closed) throw IOException("Cryptomator output stream is closed.")
        if (masterKey.isDestroyed) {
            // Wipe the pending cleartext and content key; the partial ciphertext is the caller's to discard.
            closed = true
            cleartextBuf.fill(0)
            headerAndKey.second.close()
            runCatching { delegate.close() }
            throw CryptomatorVaultLockedException()
        }
    }
}

/**
 * Streaming decrypting [InputStream] authenticating the `68-byte` header and each `32 KiB`
 * `AES-256-GCM` chunk on demand. Zeros content key and buffers immediately on [close].
 */
class CryptomatorDecryptingInputStream(
    delegate: InputStream,
    private val masterKey: VaultMasterKey
) : FilterInputStream(delegate) {

    private val header: CryptomatorContentCrypto.DecryptedHeader
    private val encBuf = ByteArray(CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE)
    private var clearChunk: ByteArray = ByteArray(0)
    private var clearPos = 0
    private var clearLen = 0
    private var chunkIndex = 0L
    private var eof = false
    private var closed = false

    init {
        val headerBytes = ByteArray(CryptomatorContentCrypto.HEADER_SIZE)
        val n = CryptomatorContentCrypto.readFully(delegate, headerBytes)
        if (n != CryptomatorContentCrypto.HEADER_SIZE) {
            runCatching { delegate.close() }
            throw CryptomatorAuthenticationException("Encrypted file is missing its 68-byte Cryptomator header.")
        }
        header = try {
            CryptomatorContentCrypto.decryptHeader(masterKey, headerBytes)
        } catch (t: Throwable) {
            runCatching { delegate.close() }
            throw t
        }
    }

    override fun read(): Int {
        val single = ByteArray(1)
        val r = read(single, 0, 1)
        return if (r < 0) -1 else single[0].toInt() and 0xFF
    }

    /** A vault lock (manual, privacy lock or ON_STOP) must also stop streams that already hold a per-file content key. */
    private fun failIfVaultLocked() {
        if (masterKey.isDestroyed) {
            close()
            throw CryptomatorVaultLockedException()
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("Cryptomator input stream is closed.")
        failIfVaultLocked()
        if (len == 0) return 0
        if (clearPos >= clearLen) {
            if (!loadNextChunk()) return -1
        }
        val available = clearLen - clearPos
        val toCopy = minOf(available, len)
        System.arraycopy(clearChunk, clearPos, b, off, toCopy)
        clearPos += toCopy
        return toCopy
    }

    /** `FilterInputStream.skip` would skip raw *ciphertext* and desynchronize chunk indices; skip cleartext instead. */
    override fun skip(n: Long): Long {
        if (closed) throw IOException("Cryptomator input stream is closed.")
        if (n <= 0L) return 0L
        var remaining = n
        while (remaining > 0L) {
            if (clearPos >= clearLen && !loadNextChunk()) break
            val step = minOf((clearLen - clearPos).toLong(), remaining).toInt()
            clearPos += step
            remaining -= step.toLong()
        }
        return n - remaining
    }

    /** Cleartext bytes buffered in the current chunk (the delegate's count is ciphertext and misleading). */
    override fun available(): Int = if (closed) 0 else (clearLen - clearPos).coerceAtLeast(0)

    // Marking the delegate would rewind raw ciphertext under our chunk state.
    override fun markSupported(): Boolean = false
    override fun mark(readlimit: Int) = Unit
    override fun reset() = throw IOException("mark/reset is not supported on a Cryptomator stream.")

    private fun loadNextChunk(): Boolean {
        if (eof) return false
        clearChunk.fill(0)
        val readEnc = CryptomatorContentCrypto.readFully(
            `in`,
            encBuf,
            0,
            CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE
        )
        if (readEnc <= 0) {
            eof = true
            clearLen = 0
            clearPos = 0
            return false
        }
        clearChunk = CryptomatorContentCrypto.decryptChunk(header, chunkIndex++, encBuf, readEnc)
        clearPos = 0
        clearLen = clearChunk.size
        if (readEnc < CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE) {
            eof = true
        }
        return clearLen > 0
    }

    override fun close() {
        if (closed) return
        closed = true
        clearChunk.fill(0)
        encBuf.fill(0)
        header.close()
        super.close()
    }
}

/**
 * Random-access chunked decryptor over any backing [ExplorerRandomAccess] (powering seeking
 * video playback, PDF paging, and `SuiteDocumentsProvider.openProxyFileDescriptor`).
 */
class CryptomatorChunkRandomAccess(
    private val backing: ExplorerRandomAccess,
    private val masterKey: VaultMasterKey
) : ExplorerRandomAccess {

    private val header: CryptomatorContentCrypto.DecryptedHeader
    override val length: Long
    private var position: Long = 0L
    private var cachedChunkIndex: Long = -1L
    private var cachedPlainChunk: ByteArray = ByteArray(0)
    private val encBuf = ByteArray(CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE)
    private var closed = false

    init {
        length = CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(backing.length)
        val headerBytes = ByteArray(CryptomatorContentCrypto.HEADER_SIZE)
        backing.seek(0L)
        var got = 0
        while (got < headerBytes.size) {
            val n = backing.read(headerBytes, got, headerBytes.size - got)
            if (n <= 0) break
            got += n
        }
        if (got != CryptomatorContentCrypto.HEADER_SIZE) {
            runCatching { backing.close() }
            throw CryptomatorAuthenticationException("Encrypted file is missing its 68-byte header.")
        }
        header = try {
            CryptomatorContentCrypto.decryptHeader(masterKey, headerBytes)
        } catch (t: Throwable) {
            runCatching { backing.close() }
            throw t
        }
    }

    override fun seek(position: Long) {
        if (closed) throw IOException("Cryptomator random access is closed.")
        this.position = position.coerceIn(0L, length)
    }

    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
        if (closed) throw IOException("Cryptomator random access is closed.")
        if (masterKey.isDestroyed) {
            close()
            throw CryptomatorVaultLockedException()
        }
        if (byteCount <= 0) return 0
        if (position >= length) return -1

        var totalRead = 0
        while (totalRead < byteCount && position < length) {
            val chunkIdx = position / CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE.toLong()
            val withinChunk = (position % CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE.toLong()).toInt()
            ensureChunkLoaded(chunkIdx)
            val available = cachedPlainChunk.size - withinChunk
            if (available <= 0) break
            val copyLen = minOf(available, byteCount - totalRead)
            System.arraycopy(cachedPlainChunk, withinChunk, buffer, offset + totalRead, copyLen)
            totalRead += copyLen
            position += copyLen.toLong()
        }
        return if (totalRead == 0) -1 else totalRead
    }

    private fun ensureChunkLoaded(chunkIdx: Long) {
        if (cachedChunkIndex == chunkIdx) return
        // Invalidate BEFORE wiping: if the next chunk fails authentication we must not leave a zeroed buffer
        // registered as the still-valid cached chunk (it would be served back as silent zero bytes).
        cachedChunkIndex = -1L
        cachedPlainChunk.fill(0)
        val fileOffset = CryptomatorContentCrypto.HEADER_SIZE.toLong() +
            chunkIdx * CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE.toLong()
        backing.seek(fileOffset)
        var got = 0
        while (got < encBuf.size) {
            val n = backing.read(encBuf, got, encBuf.size - got)
            if (n <= 0) break
            got += n
        }
        if (got <= 0) {
            cachedPlainChunk = ByteArray(0)
            cachedChunkIndex = chunkIdx
            return
        }
        cachedPlainChunk = CryptomatorContentCrypto.decryptChunk(header, chunkIdx, encBuf, got)
        cachedChunkIndex = chunkIdx
    }

    override fun close() {
        if (closed) return
        closed = true
        cachedPlainChunk.fill(0)
        encBuf.fill(0)
        header.close()
        backing.close()
    }
}
