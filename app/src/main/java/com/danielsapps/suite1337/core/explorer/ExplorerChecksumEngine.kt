package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class FileChecksums(
    val blake3: String,
    val sha256: String,
    val md5: String,
    val bytesProcessed: Long,
    val elapsedMs: Long,
    val sha1: String = "",
    val crc32: String = ""
)

data class HashComparisonResult(
    val isMatch: Boolean,
    val matchedAlgorithm: String?,
    val cleanedExpected: String
)

/**
 * Pure-Kotlin streaming BLAKE3 cryptographic hasher (256-bit default output),
 * implementing the official BLAKE3 Merkle-tree specification without external dependencies.
 */
class Blake3Hasher {

    private val keyWords = IV.copyOf()
    private val cvStack = Array(54) { IntArray(8) }
    private var cvStackLen = 0
    private var chunkState = ChunkState(keyWords = keyWords, chunkCounter = 0L, flags = 0)

    fun update(input: ByteArray, offset: Int = 0, length: Int = input.size - offset) {
        if (length <= 0) return
        var pos = offset
        var remaining = length
        while (remaining > 0) {
            if (chunkState.len() == CHUNK_LEN) {
                val chunkCv = chunkState.output().chainingValue()
                val totalChunks = chunkState.chunkCounter + 1L
                addChunkChainingValue(chunkCv, totalChunks)
                chunkState = ChunkState(keyWords = keyWords, chunkCounter = totalChunks, flags = 0)
            }
            val want = CHUNK_LEN - chunkState.len()
            val take = minOf(want, remaining)
            chunkState.update(input, pos, take)
            pos += take
            remaining -= take
        }
    }

    fun digest(outByteLength: Int = OUT_LEN): ByteArray {
        var output = chunkState.output()
        var parentNodesRemaining = cvStackLen
        while (parentNodesRemaining > 0) {
            parentNodesRemaining--
            output = parentOutput(
                leftChildCv = cvStack[parentNodesRemaining],
                rightChildCv = output.chainingValue(),
                keyWords = keyWords,
                flags = 0
            )
        }
        return output.rootOutputBytes(outByteLength)
    }

    fun digestHex(): String = digest().toLowerHex()

    private fun pushStack(cv: IntArray) {
        cvStack[cvStackLen++] = cv
    }

    private fun popStack(): IntArray {
        return cvStack[--cvStackLen]
    }

    private fun addChunkChainingValue(newCv: IntArray, totalChunks: Long) {
        var cv = newCv
        var tc = totalChunks
        while ((tc and 1L) == 0L) {
            cv = parentCv(
                leftChildCv = popStack(),
                rightChildCv = cv,
                keyWords = keyWords,
                flags = 0
            )
            tc = tc ushr 1
        }
        pushStack(cv)
    }

    private class ChunkState(
        keyWords: IntArray,
        val chunkCounter: Long,
        private val flags: Int
    ) {
        private var cv: IntArray = keyWords.copyOf()
        private val block = ByteArray(BLOCK_LEN)
        private var blockLen = 0
        private var blocksCompressed = 0

        fun len(): Int = BLOCK_LEN * blocksCompressed + blockLen

        private fun startFlag(): Int = if (blocksCompressed == 0) CHUNK_START else 0

        fun update(input: ByteArray, offset: Int, length: Int) {
            var pos = offset
            var remaining = length
            while (remaining > 0) {
                if (blockLen == BLOCK_LEN) {
                    val blockWords = bytesToLittleEndianWords(block)
                    cv = compressFirst8(
                        chainingValue = cv,
                        blockWords = blockWords,
                        counter = chunkCounter,
                        blockLen = BLOCK_LEN,
                        flags = flags or startFlag()
                    )
                    blocksCompressed++
                    block.fill(0)
                    blockLen = 0
                }
                val want = BLOCK_LEN - blockLen
                val take = minOf(want, remaining)
                System.arraycopy(input, pos, block, blockLen, take)
                pos += take
                blockLen += take
                remaining -= take
            }
        }

        fun output(): Output {
            val blockWords = bytesToLittleEndianWords(block)
            return Output(
                inputChainingValue = cv.copyOf(),
                blockWords = blockWords,
                counter = chunkCounter,
                blockLen = blockLen,
                flags = flags or startFlag() or CHUNK_END
            )
        }
    }

    private class Output(
        val inputChainingValue: IntArray,
        val blockWords: IntArray,
        val counter: Long,
        val blockLen: Int,
        val flags: Int
    ) {
        fun chainingValue(): IntArray {
            return compressFirst8(inputChainingValue, blockWords, counter, blockLen, flags)
        }

        fun rootOutputBytes(outLen: Int): ByteArray {
            val out = ByteArray(outLen)
            var outputBlockCounter = 0L
            var offset = 0
            while (offset < outLen) {
                val words = compress(
                    chainingValue = inputChainingValue,
                    blockWords = blockWords,
                    counter = outputBlockCounter,
                    blockLen = blockLen,
                    flags = flags or ROOT
                )
                val take = minOf(64, outLen - offset)
                writeWordsLittleEndian(words, out, offset, take)
                offset += take
                outputBlockCounter++
            }
            return out
        }
    }

    companion object {
        private const val OUT_LEN = 32
        private const val BLOCK_LEN = 64
        private const val CHUNK_LEN = 1024

        private const val CHUNK_START = 1 shl 0
        private const val CHUNK_END = 1 shl 1
        private const val PARENT = 1 shl 2
        private const val ROOT = 1 shl 3

        private val IV = intArrayOf(
            0x6A09E667,
            0xBB67AE85.toInt(),
            0x3C6EF372,
            0xA54FF53A.toInt(),
            0x510E527F,
            0x9B05688C.toInt(),
            0x1F83D9AB,
            0x5BE0CD19
        )

        private val MSG_PERMUTATION = intArrayOf(
            2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8
        )

        private fun parentOutput(
            leftChildCv: IntArray,
            rightChildCv: IntArray,
            keyWords: IntArray,
            flags: Int
        ): Output {
            val blockWords = IntArray(16)
            System.arraycopy(leftChildCv, 0, blockWords, 0, 8)
            System.arraycopy(rightChildCv, 0, blockWords, 8, 8)
            return Output(
                inputChainingValue = keyWords.copyOf(),
                blockWords = blockWords,
                counter = 0L,
                blockLen = BLOCK_LEN,
                flags = PARENT or flags
            )
        }

        private fun parentCv(
            leftChildCv: IntArray,
            rightChildCv: IntArray,
            keyWords: IntArray,
            flags: Int
        ): IntArray = parentOutput(leftChildCv, rightChildCv, keyWords, flags).chainingValue()

        private fun g(
            state: IntArray,
            a: Int,
            b: Int,
            c: Int,
            d: Int,
            mx: Int,
            my: Int
        ) {
            state[a] = state[a] + state[b] + mx
            state[d] = Integer.rotateRight(state[d] xor state[a], 16)
            state[c] = state[c] + state[d]
            state[b] = Integer.rotateRight(state[b] xor state[c], 12)
            state[a] = state[a] + state[b] + my
            state[d] = Integer.rotateRight(state[d] xor state[a], 8)
            state[c] = state[c] + state[d]
            state[b] = Integer.rotateRight(state[b] xor state[c], 7)
        }

        private fun round(state: IntArray, m: IntArray) {
            // Mix columns
            g(state, 0, 4, 8, 12, m[0], m[1])
            g(state, 1, 5, 9, 13, m[2], m[3])
            g(state, 2, 6, 10, 14, m[4], m[5])
            g(state, 3, 7, 11, 15, m[6], m[7])
            // Mix diagonals
            g(state, 0, 5, 10, 15, m[8], m[9])
            g(state, 1, 6, 11, 12, m[10], m[11])
            g(state, 2, 7, 8, 13, m[12], m[13])
            g(state, 3, 4, 9, 14, m[14], m[15])
        }

        private fun permute(m: IntArray) {
            val permuted = IntArray(16)
            for (i in 0 until 16) {
                permuted[i] = m[MSG_PERMUTATION[i]]
            }
            System.arraycopy(permuted, 0, m, 0, 16)
        }

        private fun compress(
            chainingValue: IntArray,
            blockWords: IntArray,
            counter: Long,
            blockLen: Int,
            flags: Int
        ): IntArray {
            val state = intArrayOf(
                chainingValue[0], chainingValue[1], chainingValue[2], chainingValue[3],
                chainingValue[4], chainingValue[5], chainingValue[6], chainingValue[7],
                IV[0], IV[1], IV[2], IV[3],
                counter.toInt(), (counter ushr 32).toInt(), blockLen, flags
            )
            val m = blockWords.copyOf()
            round(state, m)
            permute(m)
            round(state, m)
            permute(m)
            round(state, m)
            permute(m)
            round(state, m)
            permute(m)
            round(state, m)
            permute(m)
            round(state, m)
            permute(m)
            round(state, m)

            for (i in 0 until 8) {
                state[i] = state[i] xor state[i + 8]
                state[i + 8] = state[i + 8] xor chainingValue[i]
            }
            return state
        }

        private fun compressFirst8(
            chainingValue: IntArray,
            blockWords: IntArray,
            counter: Long,
            blockLen: Int,
            flags: Int
        ): IntArray {
            return compress(chainingValue, blockWords, counter, blockLen, flags).copyOfRange(0, 8)
        }

        private fun bytesToLittleEndianWords(bytes: ByteArray): IntArray {
            val words = IntArray(16)
            for (i in 0 until 16) {
                val base = i * 4
                words[i] = (bytes[base].toInt() and 0xFF) or
                    ((bytes[base + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[base + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[base + 3].toInt() and 0xFF) shl 24)
            }
            return words
        }

        private fun writeWordsLittleEndian(words: IntArray, dest: ByteArray, destOffset: Int, byteCount: Int) {
            for (i in 0 until byteCount) {
                val word = words[i ushr 2]
                val shift = (i and 3) * 8
                dest[destOffset + i] = ((word ushr shift) and 0xFF).toByte()
            }
        }
    }
}

/**
 * Single-pass streaming BLAKE3, SHA-256, and MD5 checksum engine with one-tap hash comparison.
 */
object ExplorerChecksumEngine {

    private const val STREAM_BUFFER_SIZE = 64 * 1024

    suspend fun computeChecksums(
        fs: ExplorerFileSystem,
        path: String,
        expectedTotalBytes: Long = -1L,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): FileChecksums = withContext(Dispatchers.IO) {
        val knownSize = if (expectedTotalBytes >= 0L) {
            expectedTotalBytes
        } else {
            fs.stat(path)?.sizeBytes ?: -1L
        }
        fs.openInputStream(path).use { input ->
            computeChecksumsFromStream(
                input = input,
                expectedTotalBytes = knownSize,
                onProgress = onProgress
            )
        }
    }

    suspend fun computeChecksumsFromStream(
        input: InputStream,
        expectedTotalBytes: Long = -1L,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): FileChecksums = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val blake3 = Blake3Hasher()
        val sha256 = MessageDigest.getInstance("SHA-256")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val md5 = MessageDigest.getInstance("MD5")
        val crc32 = java.util.zip.CRC32()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var totalRead = 0L

        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                blake3.update(buffer, 0, read)
                sha256.update(buffer, 0, read)
                sha1.update(buffer, 0, read)
                md5.update(buffer, 0, read)
                crc32.update(buffer, 0, read)
                totalRead += read
                onProgress(totalRead, expectedTotalBytes)
            }
        }

        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        FileChecksums(
            blake3 = blake3.digestHex(),
            sha256 = sha256.digest().toLowerHex(),
            md5 = md5.digest().toLowerHex(),
            bytesProcessed = totalRead,
            elapsedMs = elapsed,
            sha1 = sha1.digest().toLowerHex(),
            crc32 = String.format(Locale.US, "%08x", crc32.value)
        )
    }

    fun compareHash(checksums: FileChecksums, rawExpectedInput: String): HashComparisonResult {
        var cleaned = rawExpectedInput.trim()
        cleaned = cleaned
            .replace(Regex("^(?i)(blake3|b3|sha-?256|sha-?1|crc-?32|md5)\\s*[:=]\\s*"), "")
            .trim()
        val firstToken = cleaned.split(Regex("\\s+")).firstOrNull().orEmpty()
            .lowercase(Locale.US)

        if (firstToken.isEmpty()) {
            return HashComparisonResult(
                isMatch = false,
                matchedAlgorithm = null,
                cleanedExpected = ""
            )
        }

        val matched = when (firstToken) {
            checksums.blake3.lowercase(Locale.US) -> "BLAKE3"
            checksums.sha256.lowercase(Locale.US) -> "SHA-256"
            checksums.sha1.lowercase(Locale.US).takeIf { it.isNotEmpty() } -> "SHA-1"
            checksums.md5.lowercase(Locale.US) -> "MD5"
            checksums.crc32.lowercase(Locale.US).takeIf { it.isNotEmpty() } -> "CRC32"
            else -> null
        }

        return HashComparisonResult(
            isMatch = matched != null,
            matchedAlgorithm = matched,
            cleanedExpected = firstToken
        )
    }
}

private fun ByteArray.toLowerHex(): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val b = this[i].toInt() and 0xFF
        out[i * 2] = hexChars[b ushr 4]
        out[i * 2 + 1] = hexChars[b and 0x0F]
    }
    return String(out)
}
