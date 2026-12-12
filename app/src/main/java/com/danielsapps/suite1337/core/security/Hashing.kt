package com.danielsapps.suite1337.core.security

import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Single home for message-digest helpers (SHA-256 / SHA-1 / MD5 hex, stream and file hashing).
 * Output is always lower-case hex and text is always hashed as UTF-8, so every caller that used to
 * carry its own `MessageDigest` boilerplate produces byte-identical results.
 */
object Hashing {
    private const val BUFFER_BYTES = 64 * 1024
    private const val HEX_DIGITS = "0123456789abcdef"

    /** Lower-case hex of the first [byteCount] bytes of [bytes] (the whole array by default). */
    fun toLowerHex(bytes: ByteArray, byteCount: Int = bytes.size): String {
        val n = byteCount.coerceIn(0, bytes.size)
        val out = CharArray(n * 2)
        for (i in 0 until n) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_DIGITS[v ushr 4]
            out[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(out)
    }

    fun sha256Hex(bytes: ByteArray): String =
        toLowerHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** SHA-256 of [text] (UTF-8), hex-encoded and truncated to the first [byteCount] digest bytes. */
    fun sha256Hex(text: String, byteCount: Int = 32): String =
        toLowerHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)), byteCount)

    fun sha256Hex(input: InputStream): String = digestHex("SHA-256", input)

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    fun sha1Hex(input: InputStream): String = digestHex("SHA-1", input)

    fun md5Hex(text: String): String =
        toLowerHex(MessageDigest.getInstance("MD5").digest(text.toByteArray(StandardCharsets.UTF_8)))

    private fun digestHex(algorithm: String, input: InputStream): String {
        val digest = MessageDigest.getInstance(algorithm)
        val buf = ByteArray(BUFFER_BYTES)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) digest.update(buf, 0, n)
        }
        return toLowerHex(digest.digest())
    }
}
