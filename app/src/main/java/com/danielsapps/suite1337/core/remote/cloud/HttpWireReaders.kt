package com.danielsapps.suite1337.core.remote.cloud

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import com.danielsapps.suite1337.core.storage.BoundedStreams

/**
 * Hardened, size-capped readers for the hand-rolled HTTP/1.1 client in [CloudHttpSupport].
 * A hostile or buggy server can never make us allocate more than the stated limits.
 */
internal object HttpWireReaders {
    const val MAX_RESPONSE_BODY_BYTES: Int = 16 * 1024 * 1024
    const val MAX_LINE_BYTES: Int = 8 * 1024

    /** Reads an ASCII line (CRLF or LF terminated). Returns null on immediate EOF; throws if the line is absurdly long. */
    fun readAsciiLine(input: InputStream, maxBytes: Int = MAX_LINE_BYTES): String? {
        val buf = ByteArrayOutputStream(64)
        var any = false
        while (true) {
            val b = input.read()
            if (b < 0) return if (!any) null else buf.toString(StandardCharsets.US_ASCII.name())
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (buf.size() >= maxBytes) throw IOException("HTTP line exceeds $maxBytes bytes")
                buf.write(b)
            }
        }
        return buf.toString(StandardCharsets.US_ASCII.name())
    }

    /** Reads exactly [length] bytes (or until EOF). Bodies above [maxBytes] are rejected instead of silently truncated. */
    fun readExactLength(input: InputStream, length: Long, maxBytes: Int = MAX_RESPONSE_BODY_BYTES): ByteArray {
        if (length > maxBytes) throw IOException("HTTP body of $length bytes exceeds $maxBytes byte limit")
        val safeLen = length.coerceAtLeast(0L).toInt()
        val out = ByteArray(safeLen)
        var offset = 0
        while (offset < safeLen) {
            val n = input.read(out, offset, safeLen - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == safeLen) out else out.copyOf(offset)
    }

    /** Reads a chunked transfer-encoded body, bounded by [maxBytes] in total. */
    fun readChunkedBody(input: InputStream, maxBytes: Int = MAX_RESPONSE_BODY_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size < 0) throw IOException("Negative HTTP chunk size")
            if (size == 0) {
                while (true) {
                    val trailer = readAsciiLine(input)
                    if (trailer.isNullOrEmpty()) break
                }
                break
            }
            if (out.size().toLong() + size > maxBytes) {
                throw IOException("Chunked HTTP body exceeds $maxBytes byte limit")
            }
            out.write(readExactLength(input, size.toLong(), maxBytes))
            readAsciiLine(input)
        }
        return out.toByteArray()
    }

    /** Drains [input] into memory, failing once more than [maxBytes] have been produced. */
    fun readAllCapped(input: InputStream, maxBytes: Int = MAX_RESPONSE_BODY_BYTES): ByteArray =
        BoundedStreams.readOrThrow(input, maxBytes.toLong()) { IOException("HTTP body exceeds $maxBytes byte limit") }
}
