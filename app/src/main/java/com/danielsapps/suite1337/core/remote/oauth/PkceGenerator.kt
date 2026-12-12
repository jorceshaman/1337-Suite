package com.danielsapps.suite1337.core.remote.oauth

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Pure-Kotlin RFC 7636 PKCE (`S256`) verifier, challenge, and CSRF `state` generator.
 */
object PkceGenerator {

    private val secureRandom = SecureRandom()
    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()

    fun generateCodeVerifier(byteLength: Int = 48): String {
        val clamped = byteLength.coerceIn(32, 96)
        val bytes = ByteArray(clamped)
        secureRandom.nextBytes(bytes)
        return urlEncoder.encodeToString(bytes)
    }

    fun computeCodeChallengeS256(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
        return urlEncoder.encodeToString(digest)
    }

    fun generateStateNonce(byteLength: Int = 24): String {
        val clamped = byteLength.coerceIn(16, 64)
        val bytes = ByteArray(clamped)
        secureRandom.nextBytes(bytes)
        return urlEncoder.encodeToString(bytes)
    }
}
