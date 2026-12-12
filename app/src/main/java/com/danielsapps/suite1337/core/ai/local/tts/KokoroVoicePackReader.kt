package com.danielsapps.suite1337.core.ai.local.tts

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-JVM random-access reader for `kokoro_v1_voices_6pack.bin`:
 * 6 contiguous raw little-endian `float32` tensors of shape `[510, 256]` (`522,240` bytes/voice,
 * `3,133,440` bytes total).
 */
object KokoroVoicePackReader {

    const val VOICE_COUNT = 6
    const val MAX_TOKEN_LENGTH = 510
    const val STYLE_DIM = 256
    const val FLOAT_BYTES = 4L
    const val VOICE_SLICE_BYTES = MAX_TOKEN_LENGTH.toLong() * STYLE_DIM.toLong() * FLOAT_BYTES // 522,240
    const val ROW_BYTES = STYLE_DIM.toLong() * FLOAT_BYTES // 1,024
    const val EXPECTED_TOTAL_BYTES = VOICE_COUNT.toLong() * VOICE_SLICE_BYTES // 3,133,440

    /** Computes exact byte offset inside `kokoro_v1_voices_6pack.bin` for `(voiceIndex, innerTokenLength)`. */
    fun computeVoiceSliceByteOffset(voiceIndex: Int, innerTokenLength: Int): Long {
        val safeVoice = voiceIndex.coerceIn(0, VOICE_COUNT - 1).toLong()
        val safeLenIdx = (innerTokenLength.coerceIn(1, MAX_TOKEN_LENGTH) - 1).toLong()
        return (safeVoice * VOICE_SLICE_BYTES) + (safeLenIdx * ROW_BYTES)
    }

    /** Reads the `[256]` float32 style embedding for [voiceIndex] and [innerTokenLength]. */
    fun readStyleVector(file: File, voiceIndex: Int, innerTokenLength: Int): FloatArray {
        val offset = computeVoiceSliceByteOffset(voiceIndex, innerTokenLength)
        val raw = ByteArray(ROW_BYTES.toInt())
        RandomAccessFile(file, "r").use { raf ->
            require(raf.length() >= offset + ROW_BYTES) {
                "Voice pack truncated: size=${raf.length()}, required>=${offset + ROW_BYTES}"
            }
            raf.seek(offset)
            raf.readFully(raw)
        }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val vec = FloatArray(STYLE_DIM)
        buf.get(vec)
        return vec
    }
}
