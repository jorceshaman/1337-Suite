package com.danielsapps.suite1337.core.ai.local

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams a little-endian float32 / float16 embedding table into a [FloatArray] using a small
 * reusable chunk buffer, instead of materialising the whole file as a second `ByteArray` copy.
 */
object EmbeddingTableReader {
    private const val CHUNK_BYTES = 64 * 1024 // multiple of both 2 and 4

    fun read(file: File, expectedTags: Int, dim: Int): FloatArray {
        if (!file.isFile) return FloatArray(0)
        return file.inputStream().use { read(it, file.length(), expectedTags, dim) }
    }

    fun read(input: InputStream, sizeBytes: Long, expectedTags: Int, dim: Int): FloatArray {
        val expectedFloat32Bytes = expectedTags.toLong() * dim * 4L
        val expectedFloat16Bytes = expectedTags.toLong() * dim * 2L
        val bytesPerElement = when {
            sizeBytes >= expectedFloat32Bytes -> 4
            sizeBytes >= expectedFloat16Bytes || sizeBytes % 2L == 0L -> 2
            else -> return FloatArray(0)
        }
        val count = sizeBytes / bytesPerElement
        if (count > Int.MAX_VALUE) return FloatArray(0)

        val out = FloatArray(count.toInt())
        val chunk = ByteArray(CHUNK_BYTES)
        val bb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
        var written = 0
        while (written < out.size) {
            val wanted = minOf(CHUNK_BYTES.toLong(), (out.size - written).toLong() * bytesPerElement).toInt()
            var filled = 0
            while (filled < wanted) {
                val n = input.read(chunk, filled, wanted - filled)
                if (n < 0) break
                filled += n
            }
            val elements = filled / bytesPerElement
            if (elements == 0) break
            bb.clear()
            if (bytesPerElement == 4) {
                for (i in 0 until elements) out[written + i] = bb.float
            } else {
                for (i in 0 until elements) {
                    out[written + i] = LocalAiMathAndTiling.halfToFloat(bb.short.toInt() and 0xFFFF)
                }
            }
            written += elements
            if (filled < wanted) break
        }
        return out
    }
}
