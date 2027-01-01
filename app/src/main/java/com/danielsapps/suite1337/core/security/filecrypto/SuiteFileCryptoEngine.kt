package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.backup.HybridPqPublicKey
import com.danielsapps.suite1337.core.backup.PostQuantumBackupKeyManager
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class FileCryptoMode(val code: Byte) {
    ARGON2ID_PASSPHRASE(0x01),
    HYBRID_PQC_X25519_MLKEM768(0x02);

    companion object {
        fun fromCode(code: Int): FileCryptoMode =
            entries.firstOrNull { (it.code.toInt() and 0xFF) == code }
                ?: throw FileCryptoException("Unsupported .1337enc encryption mode: $code")
    }
}

data class FileCryptoHeaderInfo(
    val mode: FileCryptoMode,
    val chunkSizeBytes: Int,
    val keyIdHex: String? = null,
    val argon2MemoryKiB: Int = 0,
    val argon2Iterations: Int = 0,
    val argon2Lanes: Int = 0
)

/**
 * Streaming single-file `.1337enc` encryption engine using constant `64 KiB` RAM chunks.
 *
 * - **Mode `0x01` (Passphrase):** `Argon2id` (`65536 KiB`, `3` iters, `2` lanes, 16B random salt)
 * - **Mode `0x02` (Hybrid PQC):** `X25519 + ML-KEM-768` + `HKDF-SHA256(..., "1337Suite-FileEnc-v1-X25519-MLKEM768")`
 * - **Chunk Framing:** `isFinal(1B) || cipherLen(4B BE) || ciphertextWithGcmTag[cipherLen]`
 *   with `AAD = headerSha256(32B) || chunkIndex(8B BE) || isFinal(1B) || plainLen(4B BE)`,
 *   so reordering, truncation, flag flips, or trailing bytes fail closed immediately.
 */
object SuiteFileCryptoEngine {

    val MAGIC_BYTES: ByteArray = "1337FENC".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION: Int = 1
    const val DEFAULT_CHUNK_SIZE_BYTES: Int = 65_536
    private const val SALT_BYTES = 16
    private const val NONCE_PREFIX_BYTES = 12
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128

    // Mode 0x01: Magic(8) + ver(1) + mode(1) + chunkSize(4) + memKiB(4) + iters(2) + lanes(2) + salt(16) + noncePrefix(12) = 50B
    private const val ARGON2_HEADER_BYTES = 8 + 1 + 1 + 4 + 4 + 2 + 2 + SALT_BYTES + NONCE_PREFIX_BYTES

    // Mode 0x02 pre-wrap: Magic(8) + ver(1) + mode(1) + chunkSize(4) + keyId(8) + hkdfSalt(16) + ephX25519(32) + mlkemCt(1088) + wrapIv(12) = 1170B
    private const val HYBRID_PRE_WRAP_BYTES = 8 + 1 + 1 + 4 + 8 + 16 + 32 + 1088 + 12

    // Mode 0x02 full: preWrap + wrappedKey(48) + noncePrefix(12) = 1230B
    private const val HYBRID_HEADER_BYTES = HYBRID_PRE_WRAP_BYTES + (KEY_BYTES + GCM_TAG_BYTES) + NONCE_PREFIX_BYTES

    private val HKDF_INFO_PASSPHRASE = "1337Suite-FileEnc-v1-Argon2id-ChunkKey".toByteArray(Charsets.UTF_8)

    fun encryptWithPassphrase(
        input: InputStream,
        output: OutputStream,
        passphrase: CharArray,
        totalBytesHint: Long = -1L,
        memoryKiB: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_MEMORY_KIB,
        iterations: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_ITERATIONS,
        lanes: Int = PostQuantumBackupKeyManager.DEFAULT_ARGON2_LANES,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        secureRandom: SecureRandom = SecureRandom(),
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) {
        require(passphrase.size >= 8) { "Passphrase must be at least 8 characters." }
        require(chunkSizeBytes in 1024..(1024 * 1024)) { "Invalid chunk size: $chunkSizeBytes" }
        PostQuantumBackupKeyManager.validateArgon2Params(memoryKiB, iterations, lanes)

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also { secureRandom.nextBytes(it) }
        val header = ByteBuffer.allocate(ARGON2_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
            put(MAGIC_BYTES)
            put(FORMAT_VERSION.toByte())
            put(FileCryptoMode.ARGON2ID_PASSPHRASE.code)
            putInt(chunkSizeBytes)
            putInt(memoryKiB)
            putShort(iterations.toShort())
            putShort(lanes.toShort())
            put(salt)
            put(noncePrefix)
        }.array()

        val rawDerived = PostQuantumBackupKeyManager.deriveArgon2idKey(passphrase, salt, memoryKiB, iterations, lanes)
        val contentKey = PostQuantumBackupKeyManager.hkdfSha256(rawDerived, salt, HKDF_INFO_PASSPHRASE, KEY_BYTES)
        Arrays.fill(rawDerived, 0.toByte())
        try {
            streamEncryptChunks(input, output, header, contentKey, noncePrefix, chunkSizeBytes, totalBytesHint, onProgress)
        } finally {
            Arrays.fill(contentKey, 0.toByte())
        }
    }

    fun encryptWithHybridPqPublicKey(
        input: InputStream,
        output: OutputStream,
        recipientPublicKey: HybridPqPublicKey,
        totalBytesHint: Long = -1L,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        secureRandom: SecureRandom = SecureRandom(),
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) {
        require(chunkSizeBytes in 1024..(1024 * 1024)) { "Invalid chunk size: $chunkSizeBytes" }
        val hkdfSalt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val wrapIv = ByteArray(NONCE_PREFIX_BYTES).also { secureRandom.nextBytes(it) }
        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also { secureRandom.nextBytes(it) }
        val contentKey = ByteArray(KEY_BYTES).also { secureRandom.nextBytes(it) }
        val encap = FileCryptoKeyManager.encapsulateFileWrappingKey(recipientPublicKey, hkdfSalt, secureRandom)
        try {
            val preWrap = ByteBuffer.allocate(HYBRID_PRE_WRAP_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
                put(MAGIC_BYTES)
                put(FORMAT_VERSION.toByte())
                put(FileCryptoMode.HYBRID_PQC_X25519_MLKEM768.code)
                putInt(chunkSizeBytes)
                put(recipientPublicKey.keyIdBytes)
                put(hkdfSalt)
                put(encap.ephemeralX25519Public)
                put(encap.mlkem768Ciphertext)
                put(wrapIv)
            }.array()
            val wrapCipher = Cipher.getInstance("AES/GCM/NoPadding")
            wrapCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encap.wrappingKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, wrapIv))
            wrapCipher.updateAAD(preWrap)
            val wrappedKey = wrapCipher.doFinal(contentKey)

            val fullHeader = ByteBuffer.allocate(HYBRID_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
                put(preWrap)
                put(wrappedKey)
                put(noncePrefix)
            }.array()
            streamEncryptChunks(input, output, fullHeader, contentKey, noncePrefix, chunkSizeBytes, totalBytesHint, onProgress)
        } finally {
            Arrays.fill(encap.wrappingKey, 0.toByte())
            Arrays.fill(contentKey, 0.toByte())
        }
    }

    fun inspectHeader(input: InputStream): FileCryptoHeaderInfo {
        val prefix = readExact(input, 14)
        verifyMagicAndVersion(prefix)
        val mode = FileCryptoMode.fromCode(prefix[9].toInt() and 0xFF)
        val chunkSize = ByteBuffer.wrap(prefix, 10, 4).order(ByteOrder.BIG_ENDIAN).int
        if (chunkSize !in 1024..(1024 * 1024)) throw FileCryptoException("Invalid chunk size in header: $chunkSize")
        return when (mode) {
            FileCryptoMode.ARGON2ID_PASSPHRASE -> {
                val rest = readExact(input, ARGON2_HEADER_BYTES - 14)
                val buf = ByteBuffer.wrap(rest).order(ByteOrder.BIG_ENDIAN)
                val memKiB = buf.int
                val iters = buf.short.toInt() and 0xFFFF
                val lanes = buf.short.toInt() and 0xFFFF
                FileCryptoHeaderInfo(mode, chunkSize, argon2MemoryKiB = memKiB, argon2Iterations = iters, argon2Lanes = lanes)
            }
            FileCryptoMode.HYBRID_PQC_X25519_MLKEM768 -> {
                val keyId = readExact(input, 8)
                FileCryptoHeaderInfo(mode, chunkSize, keyIdHex = keyId.joinToString("") { "%02X".format(it) })
            }
        }
    }

    fun decrypt(
        input: InputStream,
        output: OutputStream,
        passphrase: CharArray? = null,
        unlockedPrivateKey: UnlockedFileCryptoKeyPair? = null,
        totalBytesHint: Long = -1L,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) {
        val prefix = readExact(input, 14)
        verifyMagicAndVersion(prefix)
        val mode = FileCryptoMode.fromCode(prefix[9].toInt() and 0xFF)
        val chunkSize = ByteBuffer.wrap(prefix, 10, 4).order(ByteOrder.BIG_ENDIAN).int
        if (chunkSize !in 1024..(1024 * 1024)) throw FileCryptoException("Invalid chunk size in .1337enc header.")

        when (mode) {
            FileCryptoMode.ARGON2ID_PASSPHRASE -> {
                val pw = passphrase ?: throw FileCryptoException("Passphrase required to decrypt this .1337enc file.")
                val rest = readExact(input, ARGON2_HEADER_BYTES - 14)
                val fullHeader = prefix + rest
                val buf = ByteBuffer.wrap(rest).order(ByteOrder.BIG_ENDIAN)
                val memKiB = buf.int
                val iters = buf.short.toInt() and 0xFFFF
                val lanes = buf.short.toInt() and 0xFFFF
                PostQuantumBackupKeyManager.validateArgon2Params(memKiB, iters, lanes)
                val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
                val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also { buf.get(it) }
                val rawDerived = PostQuantumBackupKeyManager.deriveArgon2idKey(pw, salt, memKiB, iters, lanes)
                val contentKey = PostQuantumBackupKeyManager.hkdfSha256(rawDerived, salt, HKDF_INFO_PASSPHRASE, KEY_BYTES)
                Arrays.fill(rawDerived, 0.toByte())
                try {
                    streamDecryptChunks(input, output, fullHeader, contentKey, noncePrefix, chunkSize, totalBytesHint, onProgress)
                } finally {
                    Arrays.fill(contentKey, 0.toByte())
                }
            }
            FileCryptoMode.HYBRID_PQC_X25519_MLKEM768 -> {
                val keyPair = unlockedPrivateKey ?: throw FileCryptoException("Unlocked recipient private key required.")
                val rest = readExact(input, HYBRID_HEADER_BYTES - 14)
                val fullHeader = prefix + rest
                val preWrap = fullHeader.copyOfRange(0, HYBRID_PRE_WRAP_BYTES)
                val buf = ByteBuffer.wrap(rest).order(ByteOrder.BIG_ENDIAN)
                val keyId = ByteArray(8).also { buf.get(it) }
                val hkdfSalt = ByteArray(SALT_BYTES).also { buf.get(it) }
                val ephX = ByteArray(32).also { buf.get(it) }
                val mlCt = ByteArray(1088).also { buf.get(it) }
                val wrapIv = ByteArray(NONCE_PREFIX_BYTES).also { buf.get(it) }
                val wrappedKey = ByteArray(KEY_BYTES + GCM_TAG_BYTES).also { buf.get(it) }
                val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also { buf.get(it) }

                val wrappingKey = FileCryptoKeyManager.decapsulateFileWrappingKey(keyPair, keyId, ephX, mlCt, hkdfSalt)
                val contentKey = try {
                    val wc = Cipher.getInstance("AES/GCM/NoPadding")
                    wc.init(Cipher.DECRYPT_MODE, SecretKeySpec(wrappingKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, wrapIv))
                    wc.updateAAD(preWrap)
                    wc.doFinal(wrappedKey)
                } catch (e: AEADBadTagException) {
                    throw FileCryptoException("Hybrid PQC key unwrap failed or header tampered.", e)
                } finally {
                    Arrays.fill(wrappingKey, 0.toByte())
                }
                try {
                    streamDecryptChunks(input, output, fullHeader, contentKey, noncePrefix, chunkSize, totalBytesHint, onProgress)
                } finally {
                    Arrays.fill(contentKey, 0.toByte())
                }
            }
        }
    }

    private fun streamEncryptChunks(
        input: InputStream,
        output: OutputStream,
        headerBytes: ByteArray,
        contentKey: ByteArray,
        noncePrefix: ByteArray,
        chunkSize: Int,
        totalBytesHint: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        output.write(headerBytes)
        val headerSha256 = MessageDigest.getInstance("SHA-256").digest(headerBytes)
        val keySpec = SecretKeySpec(contentKey, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val readBuf = ByteArray(chunkSize)
        var pendingCount = readUpTo(input, readBuf, 0, chunkSize)
        var chunkIndex = 0L
        var totalRead = 0L

        while (true) {
            val nextBuf = ByteArray(chunkSize)
            val nextCount = if (pendingCount == chunkSize) readUpTo(input, nextBuf, 0, chunkSize) else 0
            val isFinal = nextCount <= 0
            val flagByte: Byte = if (isFinal) 0x01 else 0x00
            val plainLen = pendingCount.coerceAtLeast(0)
            val iv = deriveChunkIv(noncePrefix, chunkIndex)
            val aad = buildChunkAad(headerSha256, chunkIndex, flagByte, plainLen)
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(readBuf, 0, plainLen)
            output.write(flagByte.toInt())
            output.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(ct.size).array())
            output.write(ct)
            totalRead += plainLen
            onProgress(totalRead, totalBytesHint)
            if (isFinal) break
            System.arraycopy(nextBuf, 0, readBuf, 0, nextCount)
            pendingCount = nextCount
            chunkIndex++
        }
        output.flush()
    }

    private fun streamDecryptChunks(
        input: InputStream,
        output: OutputStream,
        headerBytes: ByteArray,
        contentKey: ByteArray,
        noncePrefix: ByteArray,
        chunkSize: Int,
        totalBytesHint: Long,
        onProgress: (Long, Long) -> Unit
    ) {
        val headerSha256 = MessageDigest.getInstance("SHA-256").digest(headerBytes)
        val keySpec = SecretKeySpec(contentKey, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val maxCipherLen = chunkSize + GCM_TAG_BYTES
        var chunkIndex = 0L
        var totalWritten = 0L
        var sawFinal = false

        while (true) {
            val flagInt = input.read()
            if (flagInt < 0) break
            if (flagInt != 0 && flagInt != 1) {
                throw FileCryptoException("Corrupted .1337enc chunk final flag: $flagInt")
            }
            val lenBytes = readExact(input, 4)
            val cipherLen = ByteBuffer.wrap(lenBytes).order(ByteOrder.BIG_ENDIAN).int
            if (cipherLen < GCM_TAG_BYTES || cipherLen > maxCipherLen) {
                throw FileCryptoException("Invalid .1337enc chunk length: $cipherLen")
            }
            val plainLen = cipherLen - GCM_TAG_BYTES
            if (flagInt == 0 && plainLen == 0) {
                throw FileCryptoException("Unexpected empty non-final chunk in .1337enc stream.")
            }
            val ct = readExact(input, cipherLen)
            val iv = deriveChunkIv(noncePrefix, chunkIndex)
            val aad = buildChunkAad(headerSha256, chunkIndex, flagInt.toByte(), plainLen)
            val plain = try {
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(aad)
                cipher.doFinal(ct)
            } catch (e: AEADBadTagException) {
                throw FileCryptoException("Authentication failed at chunk $chunkIndex (wrong key, reorder, or tamper).", e)
            }
            try {
                if (plain.isNotEmpty()) output.write(plain)
                totalWritten += plain.size
                onProgress(totalWritten, totalBytesHint)
            } finally {
                Arrays.fill(plain, 0.toByte())
            }
            chunkIndex++
            if (flagInt == 1) {
                sawFinal = true
                break
            }
        }
        if (!sawFinal) {
            throw FileCryptoException("Truncated .1337enc file: missing authenticated final chunk.")
        }
        if (input.read() >= 0) {
            throw FileCryptoException("Unexpected trailing bytes after final authenticated .1337enc chunk.")
        }
        output.flush()
    }

    internal fun deriveChunkIv(noncePrefix: ByteArray, chunkIndex: Long): ByteArray {
        val iv = noncePrefix.copyOf()
        val counterBase = ByteBuffer.wrap(iv, 4, 8).order(ByteOrder.BIG_ENDIAN).long
        ByteBuffer.wrap(iv, 4, 8).order(ByteOrder.BIG_ENDIAN).putLong(counterBase xor chunkIndex)
        return iv
    }

    internal fun buildChunkAad(headerSha256: ByteArray, chunkIndex: Long, isFinal: Byte, plainLen: Int): ByteArray =
        ByteBuffer.allocate(32 + 8 + 1 + 4).order(ByteOrder.BIG_ENDIAN).apply {
            put(headerSha256)
            putLong(chunkIndex)
            put(isFinal)
            putInt(plainLen)
        }.array()

    private fun verifyMagicAndVersion(prefix: ByteArray) {
        if (!prefix.copyOfRange(0, 8).contentEquals(MAGIC_BYTES)) {
            throw FileCryptoException("Not a valid .1337enc file (missing 1337FENC magic).")
        }
        val version = prefix[8].toInt() and 0xFF
        if (version != FORMAT_VERSION) {
            throw FileCryptoException("Unsupported .1337enc format version: v$version")
        }
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = input.read(buf, offset + total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var got = 0
        while (got < count) {
            val n = input.read(out, got, count - got)
            if (n <= 0) throw FileCryptoException("Truncated .1337enc stream (expected $count bytes, got $got).")
            got += n
        }
        return out
    }
}
