package com.danielsapps.suite1337.core.explorer.host

import android.content.Context
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateFormatter
import com.danielsapps.suite1337.core.security.SecretVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

data class TlsServerMaterial(
    val sslContext: SSLContext,
    val summary: TlsCertificateSummary
)

/**
 * Generates and persists an offline 2048-bit RSA X.509v3 self-signed certificate (PKCS#12)
 * for Explicit FTPS (`AUTH TLS` / `PROT P`) using Bouncy Castle, displaying SHA-256 & SHA-1
 * fingerprints to the user for verification.
 */
class SelfSignedTlsCertificateManager(
    private val keystoreFile: File?,
    private val secretVault: SecretVault?
) {

    constructor(context: Context, secretVault: SecretVault) : this(
        keystoreFile = File(context.noBackupFilesDir, KEYSTORE_FILENAME),
        secretVault = secretVault
    )

    suspend fun getOrCreateTlsMaterial(lanIpv4: String?): TlsServerMaterial =
        withContext(Dispatchers.IO) {
            val file = keystoreFile
            val vault = secretVault
            if (file != null && vault != null && file.exists()) {
                val pass = vault.getSecret(VAULT_KEY_PKCS12_PASSWORD)
                if (!pass.isNullOrBlank()) {
                    val loaded = runCatching { loadMaterialFromDisk(file, pass) }.getOrNull()
                    if (loaded != null) return@withContext loaded
                }
            }
            generateAndStore(lanIpv4)
        }

    suspend fun regenerateCertificate(lanIpv4: String?): TlsServerMaterial =
        withContext(Dispatchers.IO) {
            generateAndStore(lanIpv4)
        }

    private suspend fun generateAndStore(lanIpv4: String?): TlsServerMaterial {
        val random = SecureRandom()
        val password = generateRandomPassphrase(random)
        val generated = generateInMemoryMaterial(lanIpv4, password, random)

        val file = keystoreFile
        val vault = secretVault
        if (file != null && vault != null) {
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            FileOutputStream(file).use { out ->
                generated.first.store(out, password.toCharArray())
            }
            vault.putSecret(VAULT_KEY_PKCS12_PASSWORD, password)
        }
        return generated.second
    }

    private fun loadMaterialFromDisk(file: File, password: String): TlsServerMaterial {
        val ks = KeyStore.getInstance(KEYSTORE_TYPE)
        FileInputStream(file).use { input ->
            ks.load(input, password.toCharArray())
        }
        val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
            ?: error("Missing FTPS certificate entry.")
        if (cert.notAfter.before(Date(System.currentTimeMillis() + 86_400_000L))) {
            error("Stored FTPS certificate is expired or expiring soon.")
        }
        return buildMaterialFromKeyStore(ks, password, cert)
    }

    companion object {
        private const val KEYSTORE_FILENAME = "lan_host_ftps.p12"
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val KEY_ALIAS = "suite1337_ftps"
        private const val VAULT_KEY_PKCS12_PASSWORD = "lan_ftps_pkcs12_password"

        fun generateInMemory(lanIpv4: String? = "127.0.0.1"): TlsServerMaterial {
            val random = SecureRandom()
            val password = generateRandomPassphrase(random)
            return generateInMemoryMaterial(lanIpv4, password, random).second
        }

        private fun generateInMemoryMaterial(
            lanIpv4: String?,
            password: String,
            random: SecureRandom
        ): Pair<KeyStore, TlsServerMaterial> {
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, random)
            val keyPair = kpg.generateKeyPair()

            val nowMs = System.currentTimeMillis()
            val notBefore = Date(nowMs - 60_000L)
            val notAfter = Date(nowMs + 825L * 86_400_000L)
            val serial = BigInteger(128, random).abs().max(BigInteger.ONE)
            val subject = X500Name("CN=1337 Suite LAN Server, O=1337 Media and File Suite")

            val builder = JcaX509v3CertificateBuilder(
                subject,
                serial,
                notBefore,
                notAfter,
                subject,
                keyPair.public
            )
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            builder.addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
            )
            builder.addExtension(
                Extension.extendedKeyUsage,
                false,
                ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth)
            )

            val sanNames = mutableListOf(GeneralName(GeneralName.dNSName, "suite1337.local"))
            val cleanIp = lanIpv4?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanIp != null) {
                runCatching {
                    sanNames += GeneralName(GeneralName.iPAddress, cleanIp)
                }
            }
            builder.addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(sanNames.toTypedArray())
            )

            val signer = JcaContentSignerBuilder("SHA256WithRSA").build(keyPair.private)
            val holder = builder.build(signer)
            val cert = JcaX509CertificateConverter().getCertificate(holder)

            val ks = KeyStore.getInstance(KEYSTORE_TYPE)
            ks.load(null, null)
            ks.setKeyEntry(KEY_ALIAS, keyPair.private, password.toCharArray(), arrayOf(cert))

            return ks to buildMaterialFromKeyStore(ks, password, cert)
        }

        private fun buildMaterialFromKeyStore(
            ks: KeyStore,
            password: String,
            cert: X509Certificate
        ): TlsServerMaterial {
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, password.toCharArray())
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(kmf.keyManagers, null, SecureRandom())

            val encoded = cert.encoded
            val sha256 = ApkCertificateFormatter.digestColonHex("SHA-256", encoded)
            val sha1 = ApkCertificateFormatter.digestColonHex("SHA-1", encoded)
            val sanList = runCatching {
                cert.subjectAlternativeNames?.mapNotNull { entry ->
                    entry.getOrNull(1)?.toString()
                }.orEmpty()
            }.getOrDefault(emptyList())

            val summary = TlsCertificateSummary(
                subjectDn = cert.subjectX500Principal?.name ?: "CN=1337 Suite LAN Server",
                sha256Fingerprint = sha256,
                sha1Fingerprint = sha1,
                validFromMs = cert.notBefore?.time ?: 0L,
                validUntilMs = cert.notAfter?.time ?: 0L,
                sanSummary = sanList.joinToString(", ").ifBlank { "suite1337.local" }
            )
            return TlsServerMaterial(sslContext = sslContext, summary = summary)
        }

        private fun generateRandomPassphrase(random: SecureRandom): String {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            return buildString(24) {
                repeat(24) { append(chars[random.nextInt(chars.length)]) }
            }
        }
    }
}
