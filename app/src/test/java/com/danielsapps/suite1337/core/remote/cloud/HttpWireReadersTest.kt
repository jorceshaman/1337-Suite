package com.danielsapps.suite1337.core.remote.cloud

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class HttpWireReadersTest {

    private fun stream(s: String) = ByteArrayInputStream(s.toByteArray(Charsets.US_ASCII))

    @Test
    fun `readAsciiLine strips CRLF and returns null on EOF`() {
        val s = stream("HTTP/1.1 200 OK\r\nX: y\n")
        assertEquals("HTTP/1.1 200 OK", HttpWireReaders.readAsciiLine(s))
        assertEquals("X: y", HttpWireReaders.readAsciiLine(s))
        assertNull(HttpWireReaders.readAsciiLine(s))
    }

    @Test
    fun `readAsciiLine rejects unbounded header line`() {
        val endless = stream("A".repeat(10_000))
        assertThrows(IOException::class.java) { HttpWireReaders.readAsciiLine(endless, maxBytes = 1024) }
    }

    @Test
    fun `readChunkedBody concatenates chunks and consumes trailers`() {
        val body = "4\r\nWiki\r\n5;ext=1\r\npedia\r\n0\r\nTrailer: x\r\n\r\n"
        val out = HttpWireReaders.readChunkedBody(stream(body))
        assertArrayEquals("Wikipedia".toByteArray(), out)
    }

    @Test
    fun `readChunkedBody enforces total cap across chunks`() {
        val chunk = "A".repeat(10)
        val body = buildString { repeat(10) { append("a\r\n$chunk\r\n") }; append("0\r\n\r\n") }
        assertThrows(IOException::class.java) { HttpWireReaders.readChunkedBody(stream(body), maxBytes = 50) }
    }

    @Test
    fun `readExactLength rejects oversize bodies instead of truncating silently`() {
        assertThrows(IOException::class.java) {
            HttpWireReaders.readExactLength(ByteArrayInputStream(ByteArray(8)), 100L, maxBytes = 16)
        }
        assertEquals(8, HttpWireReaders.readExactLength(ByteArrayInputStream(ByteArray(8)), 8L, maxBytes = 16).size)
    }

    @Test
    fun `readAllCapped fails once the cap is crossed`() {
        assertEquals(100, HttpWireReaders.readAllCapped(ByteArrayInputStream(ByteArray(100)), maxBytes = 100).size)
        assertThrows(IOException::class.java) {
            HttpWireReaders.readAllCapped(ByteArrayInputStream(ByteArray(101)), maxBytes = 100)
        }
    }
}
