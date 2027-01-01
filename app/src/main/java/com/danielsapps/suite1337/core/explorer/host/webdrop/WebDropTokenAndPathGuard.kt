package com.danielsapps.suite1337.core.explorer.host.webdrop

import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

data class WebDropSessionToken(
    val tokenUuid: String,
    val pinCode: String?,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    @Volatile var revoked: Boolean = false
) {
    fun isValid(
        candidateToken: String?,
        candidatePin: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (revoked) return false
        if (nowMs >= expiresAtMs) return false
        if (candidateToken.isNullOrBlank()) return false
        if (!WebDropTokenAndPathGuard.constantTimeEquals(tokenUuid, candidateToken.trim())) return false
        val expectedPin = pinCode?.takeIf { it.isNotEmpty() }
        if (expectedPin != null) {
            if (candidatePin.isNullOrBlank()) return false
            if (!WebDropTokenAndPathGuard.constantTimeEquals(expectedPin, candidatePin.trim())) return false
        }
        return true
    }

    fun revoke() {
        revoked = true
    }
}

/**
 * Security guard for the QR Browser LAN Web-Drop portal:
 * - Ephemeral UUID token + optional 6-digit PIN with constant-time comparison & TTL expiry
 * - Strict filename traversal / NUL / control / reserved-name sanitization
 * - Collision-free `.1337part` destination resolution contained strictly inside `destDir`
 * - `StatFs` free-space reservation check (`507 Insufficient Storage` guard)
 */
object WebDropTokenAndPathGuard {
    const val DEFAULT_TTL_MS: Long = 30L * 60L * 1_000L
    const val MIN_FREE_RESERVE_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_CLIPBOARD_BYTES: Int = 256 * 1024

    private val WINDOWS_RESERVED_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    private val secureRandom = SecureRandom()

    fun generateSessionToken(
        requirePin: Boolean = true,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): WebDropSessionToken {
        val uuid = UUID.randomUUID().toString().replace("-", "")
        val pin = if (requirePin) {
            String.format(Locale.US, "%06d", secureRandom.nextInt(1_000_000))
        } else {
            null
        }
        return WebDropSessionToken(
            tokenUuid = uuid,
            pinCode = pin,
            createdAtMs = nowMs,
            expiresAtMs = nowMs + ttlMs.coerceIn(60_000L, 4L * 60L * 60L * 1_000L)
        )
    }

    fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            actual.toByteArray(StandardCharsets.UTF_8)
        )

    /**
     * Sanitizes an untrusted browser upload filename:
     * - Strips any directory components (`/` or `\`)
     * - Rejects traversal (`..`, `.`), NUL / ASCII control chars, blank names, and leading-dot hidden names
     * - Replaces OS-illegal punctuation with `_` and neutralizes Windows reserved device names
     * - Caps total length at `180` characters preserving extension
     */
    fun sanitizeUploadFileName(rawName: String?): String? {
        if (rawName.isNullOrBlank()) return null
        if (rawName.any { it == '\u0000' || it.code < 0x20 || it.code == 0x7F }) return null
        // Reject raw parent-traversal sequences anywhere in the untrusted filename
        val normalizedSlashes = rawName.replace('\\', '/')
        val segments = normalizedSlashes.split('/')
        if (segments.any { it == ".." }) return null
        val leaf = segments.lastOrNull { it.isNotEmpty() }?.trim() ?: return null
        if (leaf == "." || leaf == ".." || leaf.startsWith(".")) return null

        val replaced = leaf.replace(Regex("""[<>:"/\\|?*]"""), "_").trim().trimEnd('.')
        if (replaced.isEmpty() || replaced == "." || replaced == "..") return null

        val dotIdx = replaced.lastIndexOf('.')
        val rawStem = if (dotIdx > 0) replaced.substring(0, dotIdx) else replaced
        val rawExt = if (dotIdx > 0) replaced.substring(dotIdx) else ""
        val safeStem = if (rawStem.uppercase(Locale.US) in WINDOWS_RESERVED_NAMES) "_$rawStem" else rawStem
        val safeExt = rawExt.take(24)
        val maxStem = (180 - safeExt.length).coerceAtLeast(16)
        val finalName = safeStem.take(maxStem).trimEnd(' ', '.') + safeExt
        return finalName.takeIf { it.isNotBlank() && !it.startsWith(".") }
    }

    /**
     * Resolves a collision-free output [File] guaranteed to sit directly inside [destDir].
     */
    fun resolveCollisionFreeFile(destDir: File, safeName: String): File {
        val canonicalRoot = destDir.canonicalFile
        val baseCandidate = File(canonicalRoot, safeName)
        ensureContained(canonicalRoot, baseCandidate)
        if (!baseCandidate.exists()) return baseCandidate

        val dotIdx = safeName.lastIndexOf('.')
        val stem = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        var counter = 2
        while (counter < 10_000) {
            val candidate = File(canonicalRoot, "$stem ($counter)$ext")
            ensureContained(canonicalRoot, candidate)
            if (!candidate.exists()) return candidate
            counter++
        }
        val fallback = File(canonicalRoot, "${stem}_${UUID.randomUUID().toString().take(8)}$ext")
        ensureContained(canonicalRoot, fallback)
        return fallback
    }

    fun checkAvailableSpace(
        availableBytes: Long,
        contentLengthBytes: Long,
        reserveBytes: Long = MIN_FREE_RESERVE_BYTES
    ): Boolean {
        if (availableBytes <= 0L) return false
        val needed = if (contentLengthBytes > 0L) contentLengthBytes + reserveBytes else reserveBytes
        return availableBytes >= needed
    }

    private fun ensureContained(root: File, candidate: File) {
        val cRoot = root.canonicalPath
        val cPath = candidate.canonicalPath
        require(cPath.startsWith(cRoot + File.separator) || cPath == cRoot) {
            "Upload path escapes Web-Drop target directory."
        }
    }
}
