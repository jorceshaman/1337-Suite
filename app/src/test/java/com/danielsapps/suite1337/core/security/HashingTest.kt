package com.danielsapps.suite1337.core.security

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class HashingTest {

    @Test
    fun `sha256 matches NIST vectors for bytes, text and streams`() {
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, Hashing.sha256Hex("abc".toByteArray()))
        assertEquals(expected, Hashing.sha256Hex("abc"))
        assertEquals(expected, Hashing.sha256Hex(ByteArrayInputStream("abc".toByteArray())))
    }

    @Test
    fun `text digest can be truncated to a byte prefix`() {
        val full = Hashing.sha256Hex("abc")
        assertEquals(full.take(24), Hashing.sha256Hex("abc", 12))
        assertEquals(full.take(32), Hashing.sha256Hex("abc", 16))
        assertEquals(full.take(12), Hashing.sha256Hex("abc", 6))
        assertEquals("", Hashing.sha256Hex("abc", 0))
    }

    @Test
    fun `sha1 and md5 match known vectors`() {
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Hashing.sha1Hex(ByteArrayInputStream("abc".toByteArray())))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Hashing.md5Hex("abc"))
    }

    @Test
    fun `streams larger than the read buffer hash identically to the in-memory digest`() {
        val payload = ByteArray(300_000) { (it % 251).toByte() }
        assertEquals(Hashing.sha256Hex(payload), Hashing.sha256Hex(ByteArrayInputStream(payload)))
    }

    @Test
    fun `lower hex pads single digit bytes and handles negative bytes`() {
        assertEquals("000fff80", Hashing.toLowerHex(byteArrayOf(0x00, 0x0F, 0xFF.toByte(), 0x80.toByte())))
        assertEquals("000f", Hashing.toLowerHex(byteArrayOf(0x00, 0x0F, 0xFF.toByte()), byteCount = 2))
    }

    @Test
    fun `hex output equals the legacy per-byte format used before consolidation`() {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("legacy".toByteArray())
        assertEquals(digest.joinToString("") { "%02x".format(it) }, Hashing.toLowerHex(digest))
    }
}
