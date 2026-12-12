package com.danielsapps.suite1337.core.explorer.thumbs

import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

enum class ThumbHashScopeMode {
    ALL_READABLE_FILES,
    THUMBNAILED_MEDIA_ONLY;

    companion object {
        fun fromStored(raw: String?): ThumbHashScopeMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: ALL_READABLE_FILES
    }
}

enum class ThumbHashFullReadThreshold {
    SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
    SAMPLE_FIRST_192KB,
    UP_TO_1MB,
    UP_TO_4MB,
    UP_TO_16MB,
    UP_TO_64MB,
    ALWAYS_FULL_SHA256;

    fun maxFullReadBytes(isLocal: Boolean, isTier1LanRemote: Boolean): Long = when (this) {
        SMART_TIERED_16MB_LOCAL_4MB_REMOTE -> when {
            isLocal -> LOCAL_SMART_LIMIT_BYTES
            isTier1LanRemote -> TIER1_REMOTE_SMART_LIMIT_BYTES
            else -> TIER2_REMOTE_SMART_LIMIT_BYTES
        }
        SAMPLE_FIRST_192KB -> TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES
        UP_TO_1MB -> 1_048_576L
        UP_TO_4MB -> 4_194_304L
        UP_TO_16MB -> 16_777_216L
        UP_TO_64MB -> 67_108_864L
        ALWAYS_FULL_SHA256 -> Long.MAX_VALUE
    }

    companion object {
        const val LOCAL_SMART_LIMIT_BYTES = 16L * 1024L * 1024L
        const val TIER1_REMOTE_SMART_LIMIT_BYTES = 4L * 1024L * 1024L
        const val TIER2_REMOTE_SMART_LIMIT_BYTES = 1L * 1024L * 1024L

        fun fromStored(raw: String?): ThumbHashFullReadThreshold =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: SMART_TIERED_16MB_LOCAL_4MB_REMOTE
    }
}

data class TwoTierSha256Result(
    val sampleSha256: String,
    val fullSha256: String?,
    val sizeBytes: Long,
)

/**
 * Computes unified 2-tier SHA-256 digests:
 * - `fullSha256`: standard raw-file SHA-256 (64-char lowercase hex) matching `sha256sum`,
 *   Google Drive `sha256Checksum`, OneDrive `sha256Hash`, Nextcloud `OC-Checksum: SHA256:...`,
 *   and S3 `x-amz-checksum-sha256`.
 * - `sampleSha256`: when `sizeBytes <= 196_608` (192 KiB), equals `fullSha256`.
 *   When `sizeBytes > 196_608`, SHA-256 of `[8-byte big-endian sizeBytes]` followed by
 *   three strictly non-overlapping, ascending 64 KiB windows:
 *   `head = [0, 65_536)`, `mid = [(sizeBytes - 65_536) / 2, +65_536)`,
 *   and `tail = [sizeBytes - 65_536, sizeBytes)`.
 */
object TwoTierFileSha256Hasher {
    const val WINDOW_BYTES: Int = 65_536
    const val SAMPLE_THRESHOLD_BYTES: Long = 3L * WINDOW_BYTES.toLong() // 196_608L (192 KiB)
    const val EMPTY_SHA256: String =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun isValidSha256Hex(raw: String?): Boolean {
        if (raw == null || raw.length != 64) return false
        for (i in 0 until 64) {
            val c = raw[i]
            val ok = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
            if (!ok) return false
        }
        return true
    }

    fun normalizeSha256HexOrNull(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf(::isValidSha256Hex)

    /** Returns the three ascending window start offsets for files larger than 192 KiB. */
    fun sampleWindowOffsets(sizeBytes: Long): LongArray {
        if (sizeBytes <= SAMPLE_THRESHOLD_BYTES) return LongArray(0)
        val w = WINDOW_BYTES.toLong()
        val headStart = 0L
        val midStart = (sizeBytes - w) / 2L
        val tailStart = sizeBytes - w
        return longArrayOf(headStart, midStart, tailStart)
    }

    fun bigEndianSizePrefix(sizeBytes: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(sizeBytes).array()

    fun hashCompleteByteArray(bytes: ByteArray): TwoTierSha256Result {
        val size = bytes.size.toLong()
        val fullMd = newSha256()
        fullMd.update(bytes)
        val fullHex = toHex(fullMd.digest())
        if (size <= SAMPLE_THRESHOLD_BYTES) {
            return TwoTierSha256Result(
                sampleSha256 = fullHex,
                fullSha256 = fullHex,
                sizeBytes = size,
            )
        }
        val sampleMd = newSha256()
        sampleMd.update(bigEndianSizePrefix(size))
        for (offset in sampleWindowOffsets(size)) {
            sampleMd.update(bytes, offset.toInt(), WINDOW_BYTES)
        }
        return TwoTierSha256Result(
            sampleSha256 = toHex(sampleMd.digest()),
            fullSha256 = fullHex,
            sizeBytes = size,
        )
    }

    fun hashFileSync(file: File): TwoTierSha256Result {
        val size = file.length()
        if (size <= 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        val hasher = StreamingTwoTierHasher(size)
        val buf = ByteArray(WINDOW_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                hasher.update(buf, 0, read)
            }
        }
        return hasher.finish()
    }

    fun hashFileSampleOnlySync(file: File): TwoTierSha256Result {
        val size = file.length()
        if (size <= 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        if (size <= SAMPLE_THRESHOLD_BYTES) {
            return hashFileSync(file)
        }
        val sampleMd = newSha256()
        sampleMd.update(bigEndianSizePrefix(size))
        val buf = ByteArray(WINDOW_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            for (offset in sampleWindowOffsets(size)) {
                raf.seek(offset)
                readFullyOrThrow(raf, buf, WINDOW_BYTES)
                sampleMd.update(buf, 0, WINDOW_BYTES)
            }
        }
        return TwoTierSha256Result(
            sampleSha256 = toHex(sampleMd.digest()),
            fullSha256 = null,
            sizeBytes = size,
        )
    }

    fun hashPfdSampleOnlySync(pfd: ParcelFileDescriptor, sizeBytes: Long): TwoTierSha256Result {
        if (sizeBytes <= 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        val fd = pfd.fileDescriptor
        if (sizeBytes <= SAMPLE_THRESHOLD_BYTES) {
            val md = newSha256()
            val buf = ByteArray(WINDOW_BYTES)
            var offset = 0L
            while (offset < sizeBytes) {
                val want = minOf(WINDOW_BYTES.toLong(), sizeBytes - offset).toInt()
                val read = Os.pread(fd, buf, 0, want, offset)
                if (read <= 0) throw IOException("Unexpected EOF reading PFD at offset $offset")
                md.update(buf, 0, read)
                offset += read
            }
            val hex = toHex(md.digest())
            return TwoTierSha256Result(sampleSha256 = hex, fullSha256 = hex, sizeBytes = sizeBytes)
        }
        val sampleMd = newSha256()
        sampleMd.update(bigEndianSizePrefix(sizeBytes))
        val buf = ByteArray(WINDOW_BYTES)
        for (start in sampleWindowOffsets(sizeBytes)) {
            var filled = 0
            while (filled < WINDOW_BYTES) {
                val read = Os.pread(fd, buf, filled, WINDOW_BYTES - filled, start + filled)
                if (read <= 0) throw IOException("Unexpected EOF reading PFD window at offset ${start + filled}")
                filled += read
            }
            sampleMd.update(buf, 0, WINDOW_BYTES)
        }
        return TwoTierSha256Result(
            sampleSha256 = toHex(sampleMd.digest()),
            fullSha256 = null,
            sizeBytes = sizeBytes,
        )
    }

    suspend fun computeSampleOnlyFromWindows(
        sizeBytes: Long,
        readWindow: suspend (offset: Long, length: Int) -> ByteArray,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result {
        if (sizeBytes <= 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        if (sizeBytes <= SAMPLE_THRESHOLD_BYTES) {
            val md = newSha256()
            var offset = 0L
            while (offset < sizeBytes) {
                coroutineContext.ensureActive()
                onChunkHook()
                val want = minOf(WINDOW_BYTES.toLong(), sizeBytes - offset).toInt()
                val chunk = readWindow(offset, want)
                if (chunk.isEmpty()) throw IOException("Unexpected empty read at offset $offset")
                val take = minOf(want, chunk.size)
                md.update(chunk, 0, take)
                offset += take
            }
            val hex = toHex(md.digest())
            return TwoTierSha256Result(sampleSha256 = hex, fullSha256 = hex, sizeBytes = sizeBytes)
        }
        val sampleMd = newSha256()
        sampleMd.update(bigEndianSizePrefix(sizeBytes))
        for (start in sampleWindowOffsets(sizeBytes)) {
            var filled = 0
            while (filled < WINDOW_BYTES) {
                coroutineContext.ensureActive()
                onChunkHook()
                val want = WINDOW_BYTES - filled
                val chunk = readWindow(start + filled, want)
                if (chunk.isEmpty()) {
                    throw IOException("Unexpected EOF reading sample window at offset ${start + filled}")
                }
                val take = minOf(want, chunk.size)
                sampleMd.update(chunk, 0, take)
                filled += take
            }
        }
        return TwoTierSha256Result(
            sampleSha256 = toHex(sampleMd.digest()),
            fullSha256 = null,
            sizeBytes = sizeBytes,
        )
    }

    suspend fun computeFullFromStream(
        sizeBytes: Long,
        openStream: suspend () -> InputStream,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result {
        if (sizeBytes == 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        val hasher = StreamingTwoTierHasher(sizeBytes)
        val buf = ByteArray(WINDOW_BYTES)
        openStream().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                onChunkHook()
                val read = input.read(buf)
                if (read <= 0) break
                hasher.update(buf, 0, read)
            }
        }
        return hasher.finish()
    }

    suspend fun computeForThreshold(
        sizeBytes: Long,
        threshold: ThumbHashFullReadThreshold,
        isLocal: Boolean,
        isTier1LanRemote: Boolean,
        openFullStream: suspend () -> InputStream,
        readWindow: suspend (offset: Long, length: Int) -> ByteArray,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result {
        if (sizeBytes <= 0L) {
            return TwoTierSha256Result(EMPTY_SHA256, EMPTY_SHA256, 0L)
        }
        val cutoff = threshold.maxFullReadBytes(
            isLocal = isLocal,
            isTier1LanRemote = isTier1LanRemote,
        )
        return if (sizeBytes <= cutoff) {
            computeFullFromStream(
                sizeBytes = sizeBytes,
                openStream = openFullStream,
                onChunkHook = onChunkHook,
            )
        } else {
            computeSampleOnlyFromWindows(
                sizeBytes = sizeBytes,
                readWindow = readWindow,
                onChunkHook = onChunkHook,
            )
        }
    }

    fun newSha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    private fun readFullyOrThrow(raf: RandomAccessFile, buf: ByteArray, length: Int) {
        var total = 0
        while (total < length) {
            val read = raf.read(buf, total, length - total)
            if (read <= 0) throw IOException("Unexpected EOF reading sample window")
            total += read
        }
    }
}

/**
 * Single-pass sequential consumer computing both `sampleSha256` and `fullSha256`
 * simultaneously with zero extra seeks and constant memory.
 */
class StreamingTwoTierHasher(
    private val expectedSizeBytes: Long,
) {
    private val fullMd: MessageDigest = TwoTierFileSha256Hasher.newSha256()
    private val useSampleWindows: Boolean =
        expectedSizeBytes > TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES
    private val sampleMd: MessageDigest? = if (useSampleWindows) {
        TwoTierFileSha256Hasher.newSha256().apply {
            update(TwoTierFileSha256Hasher.bigEndianSizePrefix(expectedSizeBytes))
        }
    } else {
        null
    }
    private val windowStarts: LongArray = if (useSampleWindows) {
        TwoTierFileSha256Hasher.sampleWindowOffsets(expectedSizeBytes)
    } else {
        LongArray(0)
    }
    private var bytesProcessed: Long = 0L
    private var invalidated: Boolean = false

    fun bytesRead(): Long = bytesProcessed

    fun invalidate() {
        invalidated = true
    }

    fun update(buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0 || invalidated) return
        val chunkStart = bytesProcessed
        val chunkEnd = chunkStart + length.toLong()
        fullMd.update(buffer, offset, length)
        if (useSampleWindows && sampleMd != null) {
            val w = TwoTierFileSha256Hasher.WINDOW_BYTES.toLong()
            for (i in windowStarts.indices) {
                val wStart = windowStarts[i]
                val wEnd = wStart + w
                if (chunkEnd <= wStart) break
                if (chunkStart >= wEnd) continue
                val overlapStart = maxOf(chunkStart, wStart)
                val overlapEnd = minOf(chunkEnd, wEnd)
                val relOffset = (overlapStart - chunkStart).toInt()
                val relLen = (overlapEnd - overlapStart).toInt()
                if (relLen > 0) {
                    sampleMd.update(buffer, offset + relOffset, relLen)
                }
            }
        }
        bytesProcessed = chunkEnd
    }

    fun updateSingleByte(value: Int) {
        val single = byteArrayOf(value.toByte())
        update(single, 0, 1)
    }

    fun finishOrNull(): TwoTierSha256Result? {
        if (invalidated) return null
        if (expectedSizeBytes >= 0L && bytesProcessed != expectedSizeBytes) {
            return null
        }
        val fullHex = TwoTierFileSha256Hasher.toHex(fullMd.digest())
        val sampleHex = if (useSampleWindows && sampleMd != null) {
            TwoTierFileSha256Hasher.toHex(sampleMd.digest())
        } else {
            if (bytesProcessed > TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES) return null
            fullHex
        }
        return TwoTierSha256Result(
            sampleSha256 = sampleHex,
            fullSha256 = fullHex,
            sizeBytes = bytesProcessed,
        )
    }

    fun finish(): TwoTierSha256Result {
        if (invalidated) {
            throw IOException("Two-tier SHA-256 stream was invalidated (e.g. skip called)")
        }
        if (expectedSizeBytes >= 0L && bytesProcessed != expectedSizeBytes) {
            throw IOException(
                "Two-tier SHA-256 byte count mismatch: expected=$expectedSizeBytes actual=$bytesProcessed"
            )
        }
        val fullHex = TwoTierFileSha256Hasher.toHex(fullMd.digest())
        val sampleHex = if (useSampleWindows && sampleMd != null) {
            TwoTierFileSha256Hasher.toHex(sampleMd.digest())
        } else {
            if (bytesProcessed > TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES) {
                throw IOException(
                    "Stream exceeded 192 KiB without known expectedSizeBytes ($bytesProcessed)"
                )
            }
            fullHex
        }
        return TwoTierSha256Result(
            sampleSha256 = sampleHex,
            fullSha256 = fullHex,
            sizeBytes = bytesProcessed,
        )
    }
}

class TwoTierTeeInputStream(
    delegate: InputStream,
    expectedSizeBytes: Long,
) : FilterInputStream(delegate) {
    val hasher: StreamingTwoTierHasher = StreamingTwoTierHasher(expectedSizeBytes)

    override fun read(): Int {
        val b = super.read()
        if (b >= 0) hasher.updateSingleByte(b)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) hasher.update(b, off, n)
        return n
    }

    override fun skip(n: Long): Long {
        val skipped = super.skip(n)
        if (skipped > 0L) hasher.invalidate()
        return skipped
    }

    override fun markSupported(): Boolean = false
}

class TwoTierTeeOutputStream(
    delegate: OutputStream,
    expectedSizeBytes: Long,
) : FilterOutputStream(delegate) {
    val hasher: StreamingTwoTierHasher = StreamingTwoTierHasher(expectedSizeBytes)

    override fun write(b: Int) {
        out.write(b)
        hasher.updateSingleByte(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        if (len > 0) hasher.update(b, off, len)
    }
}
