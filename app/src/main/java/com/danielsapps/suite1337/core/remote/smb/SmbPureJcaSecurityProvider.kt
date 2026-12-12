package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.DerivationFunction
import com.hierynomus.security.Mac
import com.hierynomus.security.MessageDigest
import com.hierynomus.security.SecurityException as SmbSecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.jce.derivationfunction.CounterDerivationParameters
import com.hierynomus.security.jce.derivationfunction.DerivationParameters
import java.security.GeneralSecurityException
import java.security.InvalidAlgorithmParameterException
import java.security.NoSuchAlgorithmException
import java.security.Provider
import java.security.spec.AlgorithmParameterSpec
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.jcajce.spec.AEADParameterSpec
import org.bouncycastle.jce.provider.BouncyCastleProvider

/**
 * Pure-JCA SMBJ [SecurityProvider] with zero dependency on `com.hierynomus.security.bc.*`
 * (which calls removed/private BouncyCastle 1.7x constructors and throws `IllegalAccessError` /
 * `NoSuchMethodError` under `bcprov-jdk18on:1.87`).
 *
 * Prefers default hardware-accelerated Android JCE/Conscrypt strictly for allowlisted algorithms
 * (`AES/GCM/NoPadding`, `AES/CBC/NoPadding`, `AES/CTR/NoPadding`, `AES/ECB/NoPadding`, `SHA-256`,
 * `SHA-512`, `HmacSHA256`, `HmacSHA512`). Routes legacy/NTLMv2/SMB3 algorithms (`MD4`, `MD5`,
 * `HmacMD5`, `AESCMAC`, `AES/CCM/NoPadding`, `RC4`/`ARC4`, `DES/ECB/NoPadding`) through an
 * explicit [BouncyCastleProvider] instance (initialized lazily via [BouncyCastleInitializer]), and
 * implements `HMACT64` and `KDF/Counter/HMACSHA256` directly over standard JCA APIs.
 *
 * Intentionally never mutates global `java.security.Security` ordering after lazy BC install,
 * preserving Android Keystore and Conscrypt TLS 1.3 `X25519MLKEM768` behavior.
 */
class HybridHardwareAesSecurityProvider(
    private val jceProvider: SecurityProvider? = null
) : SecurityProvider {

    enum class CryptoBackend {
        HARDWARE_JCE,
        BOUNCY_CASTLE
    }

    private val jceHits = AtomicLong(0L)
    private val bcFallbacks = AtomicLong(0L)
    private val backendByAlgorithm = ConcurrentHashMap<String, CryptoBackend>()
    private val explicitBcProviderLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BouncyCastleInitializer.ensureInstalled()
        BouncyCastleProvider()
    }

    val jceDispatchCount: Long
        get() = jceHits.get()

    val bouncyCastleFallbackCount: Long
        get() = bcFallbacks.get()

    fun backendForAlgorithm(algorithm: String): CryptoBackend? = backendByAlgorithm[algorithm]

    override fun getDigest(name: String): MessageDigest {
        val key = "digest:$name"
        val jcaAlg = normalizeDigestName(name)
        if (!isAllowlistedJceDigest(jcaAlg)) {
            return dispatchBcOnly(key) {
                createJcaDigest(jcaAlg, explicitBcProviderLazy.value)
            }
        }
        return dispatchAllowlisted(
            key = key,
            jceCall = {
                jceProvider?.getDigest(name) ?: createJcaDigest(jcaAlg, provider = null)
            },
            bcCall = {
                createJcaDigest(jcaAlg, explicitBcProviderLazy.value)
            }
        )
    }

    override fun getMac(name: String): Mac {
        val key = "mac:$name"
        val upper = name.trim().uppercase(Locale.US)
        if (upper == "HMACT64") {
            return dispatchBcOnly(key) {
                val md5 = try {
                    java.security.MessageDigest.getInstance("MD5", explicitBcProviderLazy.value)
                } catch (e: GeneralSecurityException) {
                    throw SmbSecurityException(e)
                }
                PureJcaHmacT64(md5)
            }
        }
        val jcaAlg = normalizeMacName(name)
        if (!isAllowlistedJceMac(jcaAlg)) {
            return dispatchBcOnly(key) {
                val keyAlg = if (jcaAlg.equals("AESCMAC", ignoreCase = true)) "AES" else jcaAlg
                createJcaMac(jcaAlg, keyAlg, explicitBcProviderLazy.value)
            }
        }
        return dispatchAllowlisted(
            key = key,
            jceCall = {
                jceProvider?.getMac(name) ?: createJcaMac(jcaAlg, jcaAlg, provider = null)
            },
            bcCall = {
                createJcaMac(jcaAlg, jcaAlg, explicitBcProviderLazy.value)
            }
        )
    }

    override fun getCipher(name: String): Cipher {
        val key = "cipher:$name"
        val jcaTransform = normalizeCipherName(name)
        if (!isAllowlistedJceCipher(jcaTransform)) {
            return dispatchBcOnly(key) {
                createJcaCipher(jcaTransform, explicitBcProviderLazy.value)
            }
        }
        return dispatchAllowlisted(
            key = key,
            jceCall = {
                jceProvider?.getCipher(name) ?: createJcaCipher(jcaTransform, provider = null)
            },
            bcCall = {
                createJcaCipher(jcaTransform, explicitBcProviderLazy.value)
            }
        )
    }

    override fun getAEADBlockCipher(name: String): AEADBlockCipher {
        val key = "aead:$name"
        val upper = name.trim().uppercase(Locale.US)
        // Route AES/CCM/NoPadding strictly through explicit BouncyCastleProvider with
        // AEADParameterSpec (falling back to GCMParameterSpec) so CCM never crashes on Conscrypt.
        if (upper != "AES/GCM/NOPADDING") {
            return dispatchBcOnly(key) {
                createJcaAeadCipher(normalizeAeadName(name), explicitBcProviderLazy.value, useCcmSpec = true)
            }
        }
        return dispatchAllowlisted(
            key = key,
            jceCall = {
                jceProvider?.getAEADBlockCipher(name)
                    ?: createJcaAeadCipher("AES/GCM/NoPadding", provider = null, useCcmSpec = false)
            },
            bcCall = {
                createJcaAeadCipher("AES/GCM/NoPadding", explicitBcProviderLazy.value, useCcmSpec = false)
            }
        )
    }

    override fun getDerivationFunction(name: String): DerivationFunction {
        val key = "kdf:$name"
        val upper = name.trim().uppercase(Locale.US)
        if (upper != "KDF/COUNTER/HMACSHA256") {
            throw SmbSecurityException("Unsupported derivation function: $name")
        }
        return dispatchAllowlisted(
            key = key,
            jceCall = {
                jceProvider?.getDerivationFunction(name) ?: PureJcaKdfCounterHmacSha256(provider = null)
            },
            bcCall = {
                PureJcaKdfCounterHmacSha256(provider = explicitBcProviderLazy.value)
            }
        )
    }

    private inline fun <T> dispatchBcOnly(
        key: String,
        bcCall: () -> T
    ): T {
        backendByAlgorithm[key] = CryptoBackend.BOUNCY_CASTLE
        bcFallbacks.incrementAndGet()
        return bcCall()
    }

    private inline fun <T> dispatchAllowlisted(
        key: String,
        jceCall: () -> T,
        bcCall: () -> T
    ): T {
        if (backendByAlgorithm[key] == CryptoBackend.BOUNCY_CASTLE) {
            bcFallbacks.incrementAndGet()
            return bcCall()
        }
        return try {
            val result = jceCall()
            backendByAlgorithm[key] = CryptoBackend.HARDWARE_JCE
            jceHits.incrementAndGet()
            result
        } catch (t: Throwable) {
            if (isUnsupportedAlgorithmError(t)) {
                backendByAlgorithm[key] = CryptoBackend.BOUNCY_CASTLE
                bcFallbacks.incrementAndGet()
                bcCall()
            } else {
                throw t
            }
        }
    }

    private fun createJcaDigest(alg: String, provider: Provider?): MessageDigest = try {
        val md = if (provider != null) {
            java.security.MessageDigest.getInstance(alg, provider)
        } else {
            java.security.MessageDigest.getInstance(alg)
        }
        PureJcaMessageDigest(md)
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }

    private fun createJcaMac(alg: String, keyAlg: String, provider: Provider?): Mac = try {
        val mac = if (provider != null) {
            javax.crypto.Mac.getInstance(alg, provider)
        } else {
            javax.crypto.Mac.getInstance(alg)
        }
        PureJcaMac(mac, keyAlg)
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }

    private fun createJcaCipher(transform: String, provider: Provider?): Cipher = try {
        val jcaCipher = if (provider != null) {
            javax.crypto.Cipher.getInstance(transform, provider)
        } else {
            javax.crypto.Cipher.getInstance(transform)
        }
        val upper = transform.uppercase(Locale.US)
        val keyAlg = when {
            upper.startsWith("AES/") -> "AES"
            upper.startsWith("DES/") -> "DES"
            upper == "ARC4" || upper == "RC4" || upper == "ARCFOUR" -> "ARC4"
            else -> transform.substringBefore('/')
        }
        val fixedZeroIv = upper == "AES/CBC/NOPADDING" || upper == "AES/CTR/NOPADDING"
        PureJcaCipher(
            cipher = jcaCipher,
            keyAlgorithm = keyAlg,
            fixedZeroIv = fixedZeroIv,
            expandDesKey = keyAlg == "DES"
        )
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }

    private fun createJcaAeadCipher(
        transform: String,
        provider: Provider?,
        useCcmSpec: Boolean
    ): AEADBlockCipher = try {
        val jcaCipher = if (provider != null) {
            javax.crypto.Cipher.getInstance(transform, provider)
        } else {
            javax.crypto.Cipher.getInstance(transform)
        }
        PureJcaAeadBlockCipher(cipher = jcaCipher, useCcmSpec = useCcmSpec)
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }

    private fun isAllowlistedJceDigest(alg: String): Boolean =
        alg.equals("SHA-256", ignoreCase = true) || alg.equals("SHA-512", ignoreCase = true)

    private fun isAllowlistedJceMac(alg: String): Boolean =
        alg.equals("HmacSHA256", ignoreCase = true) || alg.equals("HmacSHA512", ignoreCase = true)

    private fun isAllowlistedJceCipher(transform: String): Boolean =
        when (transform.uppercase(Locale.US)) {
            "AES/CBC/NOPADDING", "AES/CTR/NOPADDING", "AES/ECB/NOPADDING" -> true
            else -> false
        }

    private fun normalizeDigestName(name: String): String =
        when (name.trim().uppercase(Locale.US)) {
            "SHA-256", "SHA256", "SHA_256" -> "SHA-256"
            "SHA-512", "SHA512", "SHA_512" -> "SHA-512"
            "MD4" -> "MD4"
            "MD5" -> "MD5"
            else -> name.trim()
        }

    private fun normalizeMacName(name: String): String =
        when (name.trim().uppercase(Locale.US)) {
            "HMACSHA256", "HMAC-SHA256", "HMAC-SHA-256" -> "HmacSHA256"
            "HMACSHA512", "HMAC-SHA512", "HMAC-SHA-512" -> "HmacSHA512"
            "HMACMD5", "HMAC-MD5" -> "HmacMD5"
            "AESCMAC", "AES-CMAC", "AES_128_CMAC" -> "AESCMAC"
            else -> name.trim()
        }

    private fun normalizeCipherName(name: String): String =
        when (name.trim().uppercase(Locale.US)) {
            "ARC4", "ARCFOUR", "RC4" -> "ARC4"
            "DES/ECB/NOPADDING" -> "DES/ECB/NoPadding"
            "AES/CBC/NOPADDING" -> "AES/CBC/NoPadding"
            "AES/CTR/NOPADDING" -> "AES/CTR/NoPadding"
            "AES/ECB/NOPADDING" -> "AES/ECB/NoPadding"
            else -> name.trim()
        }

    private fun normalizeAeadName(name: String): String =
        when (name.trim().uppercase(Locale.US)) {
            "AES/CCM/NOPADDING", "AES_128_CCM" -> "AES/CCM/NoPadding"
            "AES/GCM/NOPADDING", "AES_128_GCM" -> "AES/GCM/NoPadding"
            else -> name.trim()
        }

    private fun isUnsupportedAlgorithmError(t: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var cur: Throwable? = t
        while (cur != null && seen.add(cur)) {
            if (cur is SmbSecurityException ||
                cur is NoSuchAlgorithmException ||
                cur is GeneralSecurityException ||
                cur is UnsupportedOperationException ||
                cur is IllegalArgumentException
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
}

private class PureJcaMessageDigest(
    private val md: java.security.MessageDigest
) : MessageDigest {
    override fun update(b: Byte) = md.update(b)
    override fun update(array: ByteArray) = md.update(array)
    override fun update(array: ByteArray, offset: Int, length: Int) = md.update(array, offset, length)
    override fun digest(): ByteArray = md.digest()
    override fun reset() = md.reset()
    override fun getDigestLength(): Int = md.digestLength
}

private class PureJcaMac(
    private val mac: javax.crypto.Mac,
    private val keyAlgorithm: String
) : Mac {
    override fun init(key: ByteArray) {
        try {
            mac.init(SecretKeySpec(key, keyAlgorithm))
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
    }

    override fun update(b: Byte) = mac.update(b)
    override fun update(array: ByteArray) = mac.update(array)
    override fun update(array: ByteArray, offset: Int, length: Int) = mac.update(array, offset, length)
    override fun doFinal(): ByteArray = mac.doFinal()
    override fun reset() = mac.reset()
}

/**
 * Pure-Kotlin/JCA RFC 2104 / MS-NLMP `HMACT64` using MD5 where keys shorter than 64 bytes are
 * zero-padded and keys longer than 64 bytes are truncated (never hashed) to 64 bytes.
 */
private class PureJcaHmacT64(
    private val md5: java.security.MessageDigest
) : Mac {
    private val ipad = ByteArray(BLOCK_LENGTH)
    private val opad = ByteArray(BLOCK_LENGTH)

    override fun init(key: ByteArray) {
        val len = minOf(key.size, BLOCK_LENGTH)
        for (i in 0 until len) {
            val kb = key[i].toInt()
            ipad[i] = (kb xor IPAD_BYTE).toByte()
            opad[i] = (kb xor OPAD_BYTE).toByte()
        }
        for (i in len until BLOCK_LENGTH) {
            ipad[i] = IPAD_BYTE.toByte()
            opad[i] = OPAD_BYTE.toByte()
        }
        reset()
    }

    override fun update(b: Byte) = md5.update(b)
    override fun update(array: ByteArray) = md5.update(array)
    override fun update(array: ByteArray, offset: Int, length: Int) = md5.update(array, offset, length)

    override fun doFinal(): ByteArray {
        return try {
            val innerDigest = md5.digest()
            md5.reset()
            md5.update(opad)
            md5.update(innerDigest)
            md5.digest()
        } finally {
            reset()
        }
    }

    override fun reset() {
        md5.reset()
        md5.update(ipad)
    }

    companion object {
        private const val BLOCK_LENGTH = 64
        private const val IPAD_BYTE = 0x36
        private const val OPAD_BYTE = 0x5C
    }
}

private class PureJcaCipher(
    private val cipher: javax.crypto.Cipher,
    private val keyAlgorithm: String,
    private val fixedZeroIv: Boolean,
    private val expandDesKey: Boolean
) : Cipher {
    private var lastOpMode: Int? = null
    private var lastKeySpec: SecretKeySpec? = null

    override fun init(mode: Cipher.CryptMode, key: ByteArray) {
        val opMode = if (mode == Cipher.CryptMode.DECRYPT) {
            javax.crypto.Cipher.DECRYPT_MODE
        } else {
            javax.crypto.Cipher.ENCRYPT_MODE
        }
        val normalizedKey = if (expandDesKey) normalizeDesKey(key) else key
        val keySpec = SecretKeySpec(normalizedKey, keyAlgorithm)
        try {
            if (fixedZeroIv) {
                cipher.init(opMode, keySpec, IvParameterSpec(ByteArray(16)))
            } else {
                cipher.init(opMode, keySpec)
            }
            lastOpMode = opMode
            lastKeySpec = keySpec
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
    }

    override fun update(inBuf: ByteArray, inOff: Int, bytes: Int, outBuf: ByteArray, outOff: Int): Int {
        return try {
            cipher.update(inBuf, inOff, bytes, outBuf, outOff)
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
    }

    override fun doFinal(outBuf: ByteArray, outOff: Int): Int {
        return try {
            cipher.doFinal(outBuf, outOff)
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
    }

    override fun reset() {
        val opMode = lastOpMode ?: return
        val keySpec = lastKeySpec ?: return
        runCatching {
            if (fixedZeroIv) {
                cipher.init(opMode, keySpec, IvParameterSpec(ByteArray(16)))
            } else {
                cipher.init(opMode, keySpec)
            }
        }
    }

    private fun normalizeDesKey(raw: ByteArray): ByteArray {
        if (raw.size == 7) {
            val out = ByteArray(8)
            out[0] = ((raw[0].toInt() and 0xFF) ushr 1).toByte()
            out[1] = (((raw[0].toInt() and 0x01) shl 6) or ((raw[1].toInt() and 0xFF) ushr 2)).toByte()
            out[2] = (((raw[1].toInt() and 0x03) shl 5) or ((raw[2].toInt() and 0xFF) ushr 3)).toByte()
            out[3] = (((raw[2].toInt() and 0x07) shl 4) or ((raw[3].toInt() and 0xFF) ushr 4)).toByte()
            out[4] = (((raw[3].toInt() and 0x0F) shl 3) or ((raw[4].toInt() and 0xFF) ushr 5)).toByte()
            out[5] = (((raw[4].toInt() and 0x1F) shl 2) or ((raw[5].toInt() and 0xFF) ushr 6)).toByte()
            out[6] = (((raw[5].toInt() and 0x3F) shl 1) or ((raw[6].toInt() and 0xFF) ushr 7)).toByte()
            out[7] = (raw[6].toInt() and 0x7F).toByte()
            for (i in out.indices) {
                out[i] = (out[i].toInt() shl 1).toByte()
            }
            return out
        }
        return if (raw.size > 8) raw.copyOf(8) else raw
    }
}

private class PureJcaAeadBlockCipher(
    private val cipher: javax.crypto.Cipher,
    private val useCcmSpec: Boolean
) : AEADBlockCipher {
    private var lastOpMode: Int? = null
    private var lastKeySpec: SecretKeySpec? = null
    private var lastParamSpec: AlgorithmParameterSpec? = null

    override fun init(mode: Cipher.CryptMode, key: ByteArray, paramSpec: GCMParameterSpec) {
        val opMode = if (mode == Cipher.CryptMode.DECRYPT) {
            javax.crypto.Cipher.DECRYPT_MODE
        } else {
            javax.crypto.Cipher.ENCRYPT_MODE
        }
        val keySpec = SecretKeySpec(key, "AES")
        val selectedSpec: AlgorithmParameterSpec = try {
            if (useCcmSpec) {
                val ccmSpec = AEADParameterSpec(paramSpec.iv, paramSpec.tLen)
                try {
                    cipher.init(opMode, keySpec, ccmSpec)
                    ccmSpec
                } catch (_: InvalidAlgorithmParameterException) {
                    cipher.init(opMode, keySpec, paramSpec)
                    paramSpec
                }
            } else {
                cipher.init(opMode, keySpec, paramSpec)
                paramSpec
            }
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
        lastOpMode = opMode
        lastKeySpec = keySpec
        lastParamSpec = selectedSpec
    }

    override fun updateAAD(aad: ByteArray, offset: Int, length: Int) {
        cipher.updateAAD(aad, offset, length)
    }

    override fun update(data: ByteArray, offset: Int, length: Int): ByteArray =
        cipher.update(data, offset, length) ?: ByteArray(0)

    override fun doFinal(data: ByteArray, offset: Int, length: Int): ByteArray = try {
        cipher.doFinal(data, offset, length) ?: ByteArray(0)
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }

    override fun reset() {
        val opMode = lastOpMode ?: return
        val keySpec = lastKeySpec ?: return
        val spec = lastParamSpec ?: return
        runCatching {
            cipher.init(opMode, keySpec, spec)
        }
    }
}

private class PureJcaKdfCounterHmacSha256(
    provider: Provider?
) : DerivationFunction {
    private val mac: javax.crypto.Mac = try {
        if (provider != null) {
            javax.crypto.Mac.getInstance("HmacSHA256", provider)
        } else {
            javax.crypto.Mac.getInstance("HmacSHA256")
        }
    } catch (e: GeneralSecurityException) {
        throw SmbSecurityException(e)
    }
    private var fixedSuffix: ByteArray? = null

    override fun init(params: DerivationParameters) {
        require(params is CounterDerivationParameters) {
            "Parameters should be a CounterDerivationParameters"
        }
        try {
            mac.init(SecretKeySpec(params.seed, "HmacSHA256"))
            fixedSuffix = params.fixedCounterSuffix ?: ByteArray(0)
        } catch (e: GeneralSecurityException) {
            throw SmbSecurityException(e)
        }
    }

    override fun generateBytes(out: ByteArray, outOff: Int, len: Int): Int {
        if (len <= 0) return 0
        val suffix = fixedSuffix ?: ByteArray(0)
        val rounds = (len + 31) / 32
        var generated = 0
        var cursor = outOff
        val counter = ByteArray(4)
        for (i in 1..rounds) {
            counter[0] = (i ushr 24).toByte()
            counter[1] = (i ushr 16).toByte()
            counter[2] = (i ushr 8).toByte()
            counter[3] = i.toByte()
            mac.update(counter)
            mac.update(suffix)
            val digest = mac.doFinal()
            val copyLen = minOf(digest.size, len - generated)
            System.arraycopy(digest, 0, out, cursor, copyLen)
            generated += copyLen
            cursor += copyLen
        }
        return len
    }
}
