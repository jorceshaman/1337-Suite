package com.danielsapps.suite1337.core.storage

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Single home for size-limited stream reads. Use these instead of `InputStream.readBytes()` whenever the
 * source is untrusted or can be arbitrarily large (network bodies, archive entries, user-imported files).
 */
object BoundedStreams {
    @PublishedApi
    internal const val CHUNK = 16 * 1024

    /** Reads at most [maxBytes] and silently stops there (header/prefix sniffing). Does not close [input]. */
    fun readPrefix(input: InputStream, maxBytes: Int): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be >= 0" }
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buf = ByteArray(CHUNK)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    /** Reads the whole stream but throws the exception from [overflow] as soon as more than [maxBytes] arrive. */
    inline fun readOrThrow(input: InputStream, maxBytes: Long, overflow: () -> Throwable): ByteArray {
        val out = ByteArrayOutputStream(8 * 1024)
        val buf = ByteArray(CHUNK)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw overflow()
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
