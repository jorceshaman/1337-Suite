package com.danielsapps.suite1337.core.security

import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.protocols.Sntrup761X25519Sha512KeyExchange
import com.danielsapps.suite1337.core.remote.protocols.SshjConfigFactory
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Provider
import java.security.Security
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostQuantumCryptoAndSshjKexTest {

    private class FakeAndroidOpenSslProvider : Provider("AndroidOpenSSL", 1.0, "Simulated Conscrypt")
    private class FakeStrippedBcProvider : Provider("BC", 1.0, "Simulated stripped Android BC")

    @Test
    fun `BouncyCastleInitializer replaces stripped BC after AndroidOpenSSL without displacing it`() {
        val originalProviders = Security.getProviders().toList()
        try {
            Security.removeProvider("BC")
            Security.removeProvider("BCPQC")
            Security.removeProvider("AndroidOpenSSL")
            Security.insertProviderAt(FakeAndroidOpenSslProvider(), 1)
            Security.insertProviderAt(FakeStrippedBcProvider(), 2)
            BouncyCastleInitializer.resetForTesting()

            BouncyCastleInitializer.ensureInstalled()

            val providers = Security.getProviders()
            val openSslIdx = providers.indexOfFirst { it.name == "AndroidOpenSSL" }
            val bcIdx = providers.indexOfFirst { it.name == "BC" }
            val pqcIdx = providers.indexOfFirst { it.name == "BCPQC" }

            assertTrue("AndroidOpenSSL must remain ahead of BC", openSslIdx in 0 until bcIdx)
            assertEquals(BouncyCastleProvider::class.java, providers[bcIdx].javaClass)
            assertTrue("BCPQC must be registered", pqcIdx >= 0)
            assertEquals(BouncyCastlePQCProvider::class.java, providers[pqcIdx].javaClass)

            // Verify ML-KEM-768, X25519, and Argon2BytesGenerator resolve cleanly
            KeyPairGenerator.getInstance("ML-KEM-768", "BC")
            KeyFactory.getInstance("ML-KEM-768", "BC")
            KeyPairGenerator.getInstance("X25519", "BC")

            val out = ByteArray(32)
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(8_192)
                .withIterations(1)
                .withParallelism(1)
                .withSalt(ByteArray(16) { 0x42 })
                .build()
            Argon2BytesGenerator().apply {
                init(params)
                generateBytes("test-passphrase".toByteArray(Charsets.UTF_8), out)
            }
            assertTrue(out.any { it.toInt() != 0 })
        } finally {
            Security.getProviders().forEach { Security.removeProvider(it.name) }
            originalProviders.forEach { Security.addProvider(it) }
            BouncyCastleInitializer.resetForTesting()
            BouncyCastleInitializer.ensureInstalled()
        }
    }

    @Test
    fun `SshjConfigFactory prioritizes hybrid PQ KEX and honors useLegacySshKex toggle`() {
        val pqNames = SshjConfigFactory.proposedKexNames(useLegacySshKex = false)
        assertTrue("Expected mlkem768x25519-sha256 at index 0, got $pqNames", pqNames.first() == "mlkem768x25519-sha256")
        assertEquals(
            listOf(
                "mlkem768x25519-sha256",
                "sntrup761x25519-sha512",
                "sntrup761x25519-sha512@openssh.com"
            ),
            pqNames.take(3)
        )

        val legacyNames = SshjConfigFactory.proposedKexNames(useLegacySshKex = true)
        assertFalse(legacyNames.any { it.startsWith("mlkem") || it.startsWith("sntrup") })
        assertTrue(legacyNames.any { it.contains("curve25519") })
    }

    @Test
    fun `sntrup761x25519-sha512 hybrid agreement matches and rejects tampered ciphertext`() {
        val (clientOk, serverOk) = Sntrup761X25519Sha512KeyExchange.performSelfTestAgreement(tamperCiphertext = false)
        assertEquals(64, clientOk.size)
        assertArrayEquals(serverOk, clientOk)

        val (clientTampered, serverTampered) = Sntrup761X25519Sha512KeyExchange.performSelfTestAgreement(tamperCiphertext = true)
        assertNotEquals(
            serverTampered.toList(),
            clientTampered.toList()
        )
    }

    @Test
    fun `RemoteTlsPinning keeps MODERN_TLS unpinned by default and wraps classical fallback`() {
        val defaultClient = RemoteTlsPinning.configureOkHttpTls(OkHttpClient.Builder()).build()
        assertTrue(defaultClient.connectionSpecs.contains(ConnectionSpec.MODERN_TLS))
        assertFalse(defaultClient.sslSocketFactory is RemoteTlsPinning.ClassicalTlsFallbackSocketFactory)

        val fallbackFactory = RemoteTlsPinning.buildSslSocketFactory(
            pinnedFingerprint = "",
            useClassicalTlsFallback = true
        )
        assertTrue(fallbackFactory is RemoteTlsPinning.ClassicalTlsFallbackSocketFactory)
    }
}
