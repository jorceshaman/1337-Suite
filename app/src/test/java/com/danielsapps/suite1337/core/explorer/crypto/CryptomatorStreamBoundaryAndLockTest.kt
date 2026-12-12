package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random

/** Chunk-boundary, skip/seek, auth-failure and vault-lock behaviour of the Cryptomator Format 8 streams. */
class CryptomatorStreamBoundaryAndLockTest {

    private val chunk = CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE
    private val encChunk = CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE
    private val header = CryptomatorContentCrypto.HEADER_SIZE

    private fun plaintext(size: Int): ByteArray = ByteArray(size).also { Random(42).nextBytes(it) }

    private fun encrypt(key: VaultMasterKey, data: ByteArray): ByteArray {
        val sink = ByteArrayOutputStream()
        CryptomatorEncryptingOutputStream(sink, key).use { it.write(data) }
        return sink.toByteArray()
    }

    private class ByteArrayRandomAccess(private val data: ByteArray) : ExplorerRandomAccess {
        private var pos = 0
        override val length: Long get() = data.size.toLong()
        override fun seek(position: Long) { pos = position.coerceIn(0L, data.size.toLong()).toInt() }
        override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(byteCount, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, n)
            pos += n
            return n
        }
        override fun close() = Unit
    }

    @Test
    fun `round trip at empty, one byte, chunk minus one, exact chunk, chunk plus one and multi chunk sizes`() {
        for (size in listOf(0, 1, chunk - 1, chunk, chunk + 1, 2 * chunk, 3 * chunk + 17)) {
            val key = VaultMasterKey.generate()
            val data = plaintext(size)
            val enc = encrypt(key, data)
            assertEquals("encrypted size for $size", CryptomatorContentCrypto.encryptedSizeFromCleartextSize(size.toLong()), enc.size.toLong())
            assertEquals("cleartext size for $size", size.toLong(), CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(enc.size.toLong()))
            val decoded = CryptomatorDecryptingInputStream(ByteArrayInputStream(enc), key).use { it.readBytes() }
            assertArrayEquals("stream round trip for $size", data, decoded)

            val ra = CryptomatorChunkRandomAccess(ByteArrayRandomAccess(enc), key)
            val out = ByteArray(size)
            var read = 0
            while (read < size) {
                val n = ra.read(out, read, size - read)
                if (n < 0) break
                read += n
            }
            ra.close()
            assertArrayEquals("random access round trip for $size", data, out)
        }
    }

    /**
     * `FilterInputStream.skip` forwards to the *ciphertext* stream. Skipping N bytes then desynchronised the chunk index
     * and either failed authentication or silently returned the wrong bytes.
     */
    @Test
    fun `skip advances the cleartext position across a chunk boundary`() {
        val key = VaultMasterKey.generate()
        val data = plaintext(3 * chunk + 100)
        val enc = encrypt(key, data)

        CryptomatorDecryptingInputStream(ByteArrayInputStream(enc), key).use { stream ->
            val skipTarget = chunk + 1234L
            assertEquals(skipTarget, stream.skip(skipTarget))
            val next = ByteArray(64)
            assertEquals(64, stream.readNBytes(next, 0, 64))
            assertArrayEquals(data.copyOfRange(skipTarget.toInt(), skipTarget.toInt() + 64), next)

            // Skipping past EOF returns only what was left.
            val remaining = data.size - (skipTarget.toInt() + 64)
            assertEquals(remaining.toLong(), stream.skip(1_000_000L))
            assertEquals(-1, stream.read())
        }
    }

    @Test
    fun `mark reset and available are not delegated to the ciphertext stream`() {
        val key = VaultMasterKey.generate()
        val enc = encrypt(key, plaintext(chunk + 5))
        CryptomatorDecryptingInputStream(ByteArrayInputStream(enc), key).use { stream ->
            assertFalse(stream.markSupported())
            assertThrows(IOException::class.java) { stream.reset() }
            assertEquals(0, stream.available())
            stream.read()
            assertEquals(chunk - 1, stream.available())
        }
    }

    /**
     * If chunk N+1 fails authentication, the cache used to be zero-filled while still labelled as chunk N, so
     * seeking back to N returned a block of zero bytes as if it were valid data.
     */
    @Test
    fun `failed chunk authentication does not poison the cached chunk with zeros`() {
        val key = VaultMasterKey.generate()
        val data = plaintext(2 * chunk)
        val enc = encrypt(key, data)
        // Corrupt one ciphertext byte inside the second chunk.
        enc[header + encChunk + 100] = (enc[header + encChunk + 100].toInt() xor 0x55).toByte()

        val ra = CryptomatorChunkRandomAccess(ByteArrayRandomAccess(enc), key)
        val first = ByteArray(chunk)
        ra.seek(0)
        assertEquals(chunk, ra.read(first, 0, chunk))
        assertArrayEquals(data.copyOfRange(0, chunk), first)

        ra.seek(chunk.toLong())
        assertThrows(CryptomatorAuthenticationException::class.java) { ra.read(ByteArray(16), 0, 16) }

        ra.seek(0)
        val again = ByteArray(chunk)
        assertEquals(chunk, ra.read(again, 0, chunk))
        assertArrayEquals("chunk 0 must still decrypt correctly after a failed neighbour", data.copyOfRange(0, chunk), again)
        ra.close()
    }

    @Test
    fun `locking the vault stops already-open readers and writers`() {
        val key = VaultMasterKey.generate()
        val data = plaintext(3 * chunk)
        val enc = encrypt(key, data)

        val stream = CryptomatorDecryptingInputStream(ByteArrayInputStream(enc), key)
        assertEquals(10, stream.read(ByteArray(10), 0, 10))
        val ra = CryptomatorChunkRandomAccess(ByteArrayRandomAccess(enc), key)
        assertEquals(10, ra.read(ByteArray(10), 0, 10))
        val sink = ByteArrayOutputStream()
        val writer = CryptomatorEncryptingOutputStream(sink, key)
        writer.write(ByteArray(10))

        key.zeroize() // what lockVault / lockAllVaults / ON_STOP does

        assertThrows(CryptomatorVaultLockedException::class.java) { stream.read(ByteArray(10), 0, 10) }
        assertThrows(CryptomatorVaultLockedException::class.java) { ra.read(ByteArray(10), 0, 10) }
        assertThrows(CryptomatorVaultLockedException::class.java) { writer.write(ByteArray(10)) }
    }
}
