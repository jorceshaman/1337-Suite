package com.danielsapps.suite1337.core.security

import java.security.Security
import net.schmizz.sshj.common.SecurityUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider

/**
 * Thread-safe, strictly lazy installer for the full BouncyCastle 1.87 JCA & PQC providers.
 *
 * On Android, the OS registers a stripped `"BC"` provider (`com.android.org.bouncycastle...`)
 * that lacks `ML-KEM-768`, `sntrup761`, and `Argon2BytesGenerator`. This helper replaces that
 * stripped `"BC"` provider in-place **after** platform TLS/Keystore providers (`AndroidOpenSSL`,
 * `Conscrypt`, `AndroidKeyStore`, `AndroidKeyStoreBCWorkaround`, `GmsCore_OpenSSL`) so:
 * - Conscrypt retains TLS 1.3 `X25519MLKEM768` negotiation.
 * - Android Keystore retains hardware-backed `AES-256-GCM`.
 * - SSHJ 0.50.0 and `.1337backup` v2 resolve full `ML-KEM-768`, `sntrup761`, `X25519`, and `Argon2id`.
 *
 * Never call [ensureInstalled] from `Application.onCreate()`.
 */
object BouncyCastleInitializer {

    private val PLATFORM_PRIORITY_PROVIDERS = setOf(
        "AndroidOpenSSL",
        "Conscrypt",
        "AndroidKeyStore",
        "AndroidKeyStoreBCWorkaround",
        "GmsCore_OpenSSL",
        "SUN",
        "SunRsaSign",
        "SunEC",
        "SunJSSE",
        "SunJCE",
        "SunMSCAPI"
    )

    @Volatile
    private var installed: Boolean = false
    private val lock = Any()

    fun ensureInstalled() {
        if (isFullyInstalled()) return
        synchronized(lock) {
            if (isFullyInstalled()) return

            val existingBc = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            val existingBcPos = if (existingBc != null) findProviderPosition(BouncyCastleProvider.PROVIDER_NAME) else -1
            val needsBcReplace = existingBc == null || existingBc.javaClass != BouncyCastleProvider::class.java

            if (needsBcReplace) {
                if (existingBc != null) {
                    Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                }
                val highestPlatformPos = findHighestPlatformProviderPosition()
                val targetPos = when {
                    highestPlatformPos > 0 -> highestPlatformPos + 1
                    existingBcPos > 0 -> existingBcPos
                    else -> 1
                }
                Security.insertProviderAt(BouncyCastleProvider(), targetPos)
            }

            if (Security.getProvider(BouncyCastlePQCProvider.PROVIDER_NAME) == null) {
                val bcPos = findProviderPosition(BouncyCastleProvider.PROVIDER_NAME)
                val pqcPos = if (bcPos > 0) bcPos + 1 else (findHighestPlatformProviderPosition() + 1).coerceAtLeast(1)
                Security.insertProviderAt(BouncyCastlePQCProvider(), pqcPos)
            }

            runCatching {
                SecurityUtils.setSecurityProvider(BouncyCastleProvider.PROVIDER_NAME)
            }
            installed = true
        }
    }

    fun isFullyInstalled(): Boolean {
        if (!installed) return false
        val bc = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) ?: return false
        if (bc.javaClass != BouncyCastleProvider::class.java) return false
        return Security.getProvider(BouncyCastlePQCProvider.PROVIDER_NAME) != null
    }

    fun resetForTesting() {
        synchronized(lock) {
            installed = false
        }
    }

    private fun findProviderPosition(name: String): Int {
        val providers = Security.getProviders()
        for (i in providers.indices) {
            if (providers[i].name == name) return i + 1
        }
        return -1
    }

    private fun findHighestPlatformProviderPosition(): Int {
        val providers = Security.getProviders()
        var highest = 0
        for (i in providers.indices) {
            if (providers[i].name in PLATFORM_PRIORITY_PROVIDERS) {
                highest = i + 1
            }
        }
        return highest
    }
}
