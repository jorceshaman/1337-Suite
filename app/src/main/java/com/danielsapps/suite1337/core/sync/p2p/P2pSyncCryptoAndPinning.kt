package com.danielsapps.suite1337.core.sync.p2p

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Arrays
import java.util.Date
import java.util.Locale
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

data class P2pDeviceIdentity(
    val deviceId: String,
    val deviceName: String,
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
    val certSha256Hex: String,
    val keyAlgorithm: String
)

data class P2pPairingPayload(
    val peerId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val certSha256Hex: String,
    val sharedRootLabel: String = "Shared"
) {
    fun toPairingUri(): String {
        val encName = URLEncoder.encode(deviceName, StandardCharsets.UTF_8.name())
        val encRoot = URLEncoder.encode(sharedRootLabel, StandardCharsets.UTF_8.name())
        return "$SCHEME://pair?id=${URLEncoder.encode(peerId, StandardCharsets.UTF_8.name())}" +
            "&name=$encName&host=${URLEncoder.encode(host, StandardCharsets.UTF_8.name())}" +
            "&port=$port&fp=${certSha256Hex.lowercase(Locale.US)}&root=$encRoot"
    }

    companion object {
        const val SCHEME = "suite1337p2p"

        fun parseOrNull(rawUri: String?): P2pPairingPayload? {
            if (rawUri.isNullOrBlank()) return null
            val uri = runCatching { URI(rawUri.trim()) }.getOrNull() ?: return null
            if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
            val params = uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else {
                    val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                    val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                    k to v
                }
            }.toMap()
            val id = params["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val host = params["host"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val fp = P2pCertificatePinning.normalizeSha256HexOrNull(params["fp"]) ?: return null
            val name = params["name"]?.trim()?.ifBlank { host } ?: host
            val root = params["root"]?.trim()?.ifBlank { "Shared" } ?: "Shared"
            return P2pPairingPayload(id, name, host, port, fp, root)
        }
    }
}

object P2pCertificatePinning {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun sha256Hex(cert: X509Certificate): String = sha256Hex(cert.encoded)

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun normalizeSha256HexOrNull(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("SHA-256:")
            .removePrefix("sha-256:")
            .removePrefix("SHA256:")
            .removePrefix("sha256:")
            .replace(":", "")
            .replace(" ", "")
            .lowercase(Locale.US)
        if (cleaned.length != 64) return null
        if (!cleaned.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return cleaned
    }

    fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hex[i * 2].digitToInt(16)
            val lo = hex[i * 2 + 1].digitToInt(16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun formatColonFingerprint(hex: String): String =
        hex.uppercase(Locale.US).chunked(2).joinToString(":")

    fun matchesAnyPinnedDigest(cert: X509Certificate, allowedHexFingerprints: Set<String>): Boolean {
        if (allowedHexFingerprints.isEmpty()) return false
        val actualDigest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        for (raw in allowedHexFingerprints) {
            val norm = normalizeSha256HexOrNull(raw) ?: continue
            val expected = hexToBytes(norm)
            if (MessageDigest.isEqual(actualDigest, expected)) return true
        }
        return false
    }
}

/**
 * Fail-closed mutual-TLS `X509TrustManager` pinning peer leaf certificates strictly by SHA-256.
 */
class PinnedPeerTrustManager(
    private val allowedFingerprintsProvider: () -> Set<String>
) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        verifyLeaf(chain, "client")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        verifyLeaf(chain, "server")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun verifyLeaf(chain: Array<out X509Certificate>?, role: String) {
        val leaf = chain?.firstOrNull()
            ?: throw CertificateException("Missing P2P $role certificate chain.")
        val allowed = allowedFingerprintsProvider()
        if (!P2pCertificatePinning.matchesAnyPinnedDigest(leaf, allowed)) {
            throw CertificateException("P2P $role certificate SHA-256 fingerprint pin mismatch.")
        }
    }
}

object P2pIdentityAndTlsFactory {
    private const val KEYSTORE_FILENAME = "p2p_sync_identity.p12"
    private const val KEYSTORE_TYPE = "PKCS12"
    private const val KEY_ALIAS = "suite1337_p2p"
    private const val VAULT_KEY_PASS = "p2p_sync_identity_p12_pass"

    fun generateInMemoryIdentity(
        deviceId: String,
        deviceName: String,
        preferEd25519: Boolean = true
    ): P2pDeviceIdentity {
        BouncyCastleInitializer.ensureInstalled()
        val random = SecureRandom()
        // Try JDK Ed25519 when supported by the runtime TLS stack; fall back cleanly to EC P-256.
        val (kp, sigAlg, algoLabel) = if (preferEd25519) {
            runCatching {
                val g = KeyPairGenerator.getInstance("Ed25519")
                Triple(g.generateKeyPair(), "Ed25519", "Ed25519")
            }.getOrElse {
                generateEcP256KeyPair(random)
            }
        } else {
            generateEcP256KeyPair(random)
        }
        val cert = buildSelfSignedCert(deviceId, deviceName, kp, sigAlg, random)
        return P2pDeviceIdentity(
            deviceId = deviceId,
            deviceName = deviceName,
            certificate = cert,
            privateKey = kp.private,
            certSha256Hex = P2pCertificatePinning.sha256Hex(cert),
            keyAlgorithm = algoLabel
        )
    }

    suspend fun loadOrCreatePersistentIdentity(
        noBackupDir: File,
        secretVault: SecretVault,
        deviceId: String,
        deviceName: String
    ): P2pDeviceIdentity {
        val file = File(noBackupDir, KEYSTORE_FILENAME)
        if (file.isFile) {
            val savedPw = secretVault.getSecret(VAULT_KEY_PASS)
            if (!savedPw.isNullOrBlank()) {
                val pwChars = savedPw.toCharArray()
                try {
                    val ks = KeyStore.getInstance(KEYSTORE_TYPE)
                    FileInputStream(file).use { ks.load(it, pwChars) }
                    val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
                    val priv = ks.getKey(KEY_ALIAS, pwChars) as? PrivateKey
                    if (cert != null && priv != null && cert.notAfter.after(Date())) {
                        return P2pDeviceIdentity(
                            deviceId = deviceId,
                            deviceName = deviceName,
                            certificate = cert,
                            privateKey = priv,
                            certSha256Hex = P2pCertificatePinning.sha256Hex(cert),
                            keyAlgorithm = priv.algorithm
                        )
                    }
                } catch (_: Throwable) {
                    // Regenerate below if keystore entry is missing/corrupt.
                } finally {
                    Arrays.fill(pwChars, '\u0000')
                }
            }
        }

        val identity = generateInMemoryIdentity(deviceId, deviceName, preferEd25519 = false)
        val pw = generateRandomPassphrase()
        val pwChars = pw.toCharArray()
        try {
            val ks = KeyStore.getInstance(KEYSTORE_TYPE)
            ks.load(null, null)
            ks.setKeyEntry(KEY_ALIAS, identity.privateKey, pwChars, arrayOf(identity.certificate))
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { ks.store(it, pwChars) }
            secretVault.putSecret(VAULT_KEY_PASS, pw)
        } finally {
            Arrays.fill(pwChars, '\u0000')
        }
        return identity
    }

    fun createMutualTlsContext(
        identity: P2pDeviceIdentity,
        allowedPeerFingerprintsProvider: () -> Set<String>
    ): SSLContext {
        val ephemeralChars = generateRandomPassphrase().toCharArray()
        try {
            val ks = KeyStore.getInstance(KEYSTORE_TYPE)
            ks.load(null, null)
            ks.setKeyEntry(KEY_ALIAS, identity.privateKey, ephemeralChars, arrayOf(identity.certificate))
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, ephemeralChars)
            val tm = PinnedPeerTrustManager(allowedPeerFingerprintsProvider)
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(kmf.keyManagers, arrayOf<TrustManager>(tm), SecureRandom())
            return ctx
        } finally {
            Arrays.fill(ephemeralChars, '\u0000')
        }
    }

    private fun generateEcP256KeyPair(random: SecureRandom): Triple<KeyPair, String, String> {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), random)
        return Triple(gen.generateKeyPair(), "SHA256withECDSA", "EC-P256")
    }

    private fun buildSelfSignedCert(
        deviceId: String,
        deviceName: String,
        kp: KeyPair,
        sigAlg: String,
        random: SecureRandom
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val cleanCn = deviceName.replace(Regex("[^a-zA-Z0-9._ -]"), "").ifBlank { "Suite1337" }.take(48)
        val subject = X500Name("CN=$cleanCn, OU=$deviceId, O=1337 Suite P2P")
        val serial = BigInteger(128, random).abs().max(BigInteger.ONE)
        val builder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            Date(now - 60_000L),
            Date(now + 10L * 365L * 86_400_000L),
            subject,
            kp.public
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyAgreement)
        )
        builder.addExtension(
            Extension.extendedKeyUsage,
            false,
            ExtendedKeyUsage(arrayOf(KeyPurposeId.id_kp_serverAuth, KeyPurposeId.id_kp_clientAuth))
        )
        val signer = JcaContentSignerBuilder(sigAlg).build(kp.private)
        return JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }

    private fun generateRandomPassphrase(): String {
        val random = SecureRandom()
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        return buildString(28) { repeat(28) { append(chars[random.nextInt(chars.length)]) } }
    }
}
