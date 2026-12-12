package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

class ExplorerChecksumEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `blake3 matches official test vectors for empty and abc`() {
        val emptyHasher = Blake3Hasher()
        assertEquals(
            "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
            emptyHasher.digestHex()
        )

        val abcHasher = Blake3Hasher()
        abcHasher.update("abc".toByteArray(Charsets.US_ASCII))
        assertEquals(
            "6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85",
            abcHasher.digestHex()
        )
    }

    @Test
    fun `blake3 streaming across chunk boundaries matches single-shot digest`() {
        val boundaryLengths = listOf(0, 1, 63, 64, 65, 1023, 1024, 1025, 2048, 2049, 8192)
        val chunkSizes = listOf(1, 7, 37, 64, 513, 1024)

        for (len in boundaryLengths) {
            val payload = ByteArray(len) { idx -> (idx % 251).toByte() }
            val singleShot = Blake3Hasher().apply { update(payload) }.digestHex()

            for (step in chunkSizes) {
                val streaming = Blake3Hasher()
                var offset = 0
                while (offset < payload.size) {
                    val take = minOf(step, payload.size - offset)
                    streaming.update(payload, offset, take)
                    offset += take
                }
                assertEquals(
                    "Mismatch for length=$len step=$step",
                    singleShot,
                    streaming.digestHex()
                )
            }
        }
    }

    @Test
    fun `computeChecksums computes BLAKE3, SHA-256, and MD5 simultaneously and compareHash matches cleanly`() =
        runBlocking {
            val root = tempFolder.newFolder("checksum_root")
            val fs = LocalDirectFileSystem("local_test", "Test", root)
            val payload = ByteArray(4096) { idx -> ((idx * 17) and 0xFF).toByte() }
            val file = File(root, "sample.bin").apply { writeBytes(payload) }

            val expectedSha256 = MessageDigest.getInstance("SHA-256").digest(payload)
                .joinToString("") { "%02x".format(it) }
            val expectedMd5 = MessageDigest.getInstance("MD5").digest(payload)
                .joinToString("") { "%02x".format(it) }
            val expectedBlake3 = Blake3Hasher().apply { update(payload) }.digestHex()

            val result = ExplorerChecksumEngine.computeChecksums(
                fs = fs,
                path = file.absolutePath,
                expectedTotalBytes = payload.size.toLong()
            )

            assertEquals(expectedBlake3, result.blake3)
            assertEquals(expectedSha256, result.sha256)
            assertEquals(expectedMd5, result.md5)
            assertEquals(payload.size.toLong(), result.bytesProcessed)

            val b3Match = ExplorerChecksumEngine.compareHash(result, "  BLAKE3: ${expectedBlake3.uppercase()}  ")
            assertTrue(b3Match.isMatch)
            assertEquals("BLAKE3", b3Match.matchedAlgorithm)

            val shaLineMatch = ExplorerChecksumEngine.compareHash(result, "$expectedSha256  sample.bin")
            assertTrue(shaLineMatch.isMatch)
            assertEquals("SHA-256", shaLineMatch.matchedAlgorithm)

            val md5Match = ExplorerChecksumEngine.compareHash(result, expectedMd5)
            assertTrue(md5Match.isMatch)
            assertEquals("MD5", md5Match.matchedAlgorithm)

            val mismatch = ExplorerChecksumEngine.compareHash(result, "0000deadbeef")
            assertFalse(mismatch.isMatch)
            assertNull(mismatch.matchedAlgorithm)

            // Verify stream helper also accepts empty streams cleanly
            val emptyResult = ExplorerChecksumEngine.computeChecksumsFromStream(ByteArrayInputStream(ByteArray(0)))
            assertEquals(
                "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
                emptyResult.blake3
            )
            assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                emptyResult.sha256
            )
            assertEquals("d41d8cd98f00b204e9800998ecf8427e", emptyResult.md5)
        }
}
