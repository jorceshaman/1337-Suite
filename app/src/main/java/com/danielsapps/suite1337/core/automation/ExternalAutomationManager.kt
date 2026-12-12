package com.danielsapps.suite1337.core.automation

import com.danielsapps.suite1337.core.security.SecretVault
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Manages the encrypted shared secret token for the off-by-default **External Automation
 * (Tasker / MacroDroid)** broadcast receiver using [SecretVault] (Android Keystore AES-256-GCM)
 * and constant-time SHA-256 digest comparison (`MessageDigest.isEqual`).
 */
class ExternalAutomationManager(
    private val secretVault: SecretVault,
    private val random: SecureRandom = SecureRandom()
) {
    private val mutex = Mutex()

    suspend fun getTokenOrNull(): String? = mutex.withLock {
        secretVault.getSecret(VAULT_KEY_AUTOMATION_TOKEN)?.takeIf { it.isNotBlank() }
    }

    suspend fun getOrCreateToken(): String = mutex.withLock {
        val existing = secretVault.getSecret(VAULT_KEY_AUTOMATION_TOKEN)?.takeIf { it.isNotBlank() }
        if (existing != null) return@withLock existing
        val generated = generateTokenBytes()
        secretVault.putSecret(VAULT_KEY_AUTOMATION_TOKEN, generated)
        generated
    }

    suspend fun rotateToken(): String = mutex.withLock {
        val generated = generateTokenBytes()
        secretVault.putSecret(VAULT_KEY_AUTOMATION_TOKEN, generated)
        generated
    }

    suspend fun setRestoredToken(token: String) = mutex.withLock {
        val clean = token.trim()
        if (clean.isEmpty()) {
            secretVault.removeSecret(VAULT_KEY_AUTOMATION_TOKEN)
        } else {
            secretVault.putSecret(VAULT_KEY_AUTOMATION_TOKEN, clean)
        }
    }

    suspend fun verifyToken(
        isAutomationEnabled: Boolean,
        incomingToken: String?
    ): Boolean {
        if (!isAutomationEnabled) return false
        val candidate = incomingToken?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        val expected = getTokenOrNull() ?: return false
        return constantTimeEquals(expected, candidate)
    }

    private fun generateTokenBytes(): String {
        val bytes = ByteArray(TOKEN_ENTROPY_BYTES)
        random.nextBytes(bytes)
        return try {
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    companion object {
        const val VAULT_KEY_AUTOMATION_TOKEN = "external_automation_secret_token"
        private const val TOKEN_ENTROPY_BYTES = 32

        fun constantTimeEquals(expected: String, candidate: String): Boolean {
            if (expected.isEmpty() || candidate.isEmpty()) return false
            val md = MessageDigest.getInstance("SHA-256")
            val expectedHash = md.digest(expected.toByteArray(StandardCharsets.UTF_8))
            md.reset()
            val candidateHash = md.digest(candidate.toByteArray(StandardCharsets.UTF_8))
            return MessageDigest.isEqual(expectedHash, candidateHash)
        }

        fun maskedPreview(token: String?): String {
            if (token.isNullOrBlank()) return "••••"
            if (token.length <= 8) return "••••${token.takeLast(2)}"
            return "${token.take(4)}••••••••${token.takeLast(4)}"
        }
    }
}
