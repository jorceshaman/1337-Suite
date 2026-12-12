package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Base64

class CryptomatorFormat8Test {

    @Test
    fun `masterkey scrypt wrap and vault JWT HS256 round-trip and reject wrong password or tamper`() {
        val originalKey = VaultMasterKey.generate(SecureRandom())
        val password = "CorrectHorseVaultPass!".toCharArray()
        val masterkeyJson = MasterkeyFileCodec.createMasterkeyJson(
            masterKey = originalKey,
            password = password,
            scryptCostParam = 1024,
            scryptBlockSize = 8
        )
        val jwt = VaultConfigJwtCodec.createSignedJwt(
            masterKey = originalKey,
            shorteningThreshold = 220,
            jti = "test-vault-jti"
        )

        val (unlocked, version) = MasterkeyFileCodec.unlockMasterkeyJson(masterkeyJson, password)
        assertEquals(MasterkeyFileCodec.FORMAT_8_MASTERKEY_VERSION, version)
        assertArrayEquals(originalKey.copyRawCombinedKey(), unlocked.copyRawCombinedKey())

        val config = VaultConfigJwtCodec.verifyAndParse(jwt, unlocked)
        assertEquals(8, config.format)
        assertEquals("SIV_GCM", config.cipherCombo)
        assertEquals(220, config.shorteningThreshold)
        assertEquals("test-vault-jti", config.jti)

        // Wrong password rejected
        try {
            MasterkeyFileCodec.unlockMasterkeyJson(masterkeyJson, "WrongPassword!".toCharArray())
            fail("Expected CryptomatorInvalidPasswordException")
        } catch (_: CryptomatorInvalidPasswordException) {
            // expected
        }

        // Tampered JWT signature rejected
        val parts = jwt.split('.')
        val sigBytes = Base64.getUrlDecoder().decode(parts[2])
        sigBytes[0] = (sigBytes[0].toInt() xor 0xFF).toByte()
        val badSig = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        val tamperedJwt = "${parts[0]}.${parts[1]}.$badSig"
        try {
            VaultConfigJwtCodec.verifyAndParse(tamperedJwt, unlocked)
            fail("Expected CryptomatorAuthenticationException")
        } catch (_: CryptomatorAuthenticationException) {
            // expected
        }

        // Unsupported format 7 signed with valid key rejected
        val b64Url = Base64.getUrlEncoder().withoutPadding()
        val badHeader = b64Url.encodeToString("""{"kid":"masterkeyfile:masterkey.cryptomator","typ":"JWT","alg":"HS256"}""".toByteArray())
        val badPayload = b64Url.encodeToString("""{"jti":"v7","format":7,"cipherCombo":"SIV_CTRMAC","shorteningThreshold":220}""".toByteArray())
        val rawCombined = unlocked.copyRawCombinedKey()
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply {
            init(javax.crypto.spec.SecretKeySpec(rawCombined, "HmacSHA256"))
        }
        val badFormatSig = b64Url.encodeToString(mac.doFinal("$badHeader.$badPayload".toByteArray(StandardCharsets.US_ASCII)))
        try {
            VaultConfigJwtCodec.verifyAndParse("$badHeader.$badPayload.$badFormatSig", unlocked)
            fail("Expected CryptomatorUnsupportedFormatException")
        } catch (_: CryptomatorUnsupportedFormatException) {
            // expected
        }

        originalKey.zeroize()
        unlocked.zeroize()
        assertTrue(unlocked.isDestroyed)
        try {
            unlocked.copyRawCombinedKey()
            fail("Expected CryptomatorVaultLockedException after zeroize")
        } catch (_: CryptomatorVaultLockedException) {
            // expected
        }
    }

    @Test
    fun `AES-SIV determinism, dirId AAD binding, Base32 dir hash, c9r inline and c9s shortening`() {
        val key = VaultMasterKey.generate(SecureRandom())
        try {
            // Directory hash must be Base32 (32 chars) under d/<2>/<30>
            val dirHash = CryptomatorPathCodec.hashDirectoryId(key, CryptomatorPathCodec.ROOT_DIR_ID)
            assertEquals(32, dirHash.length)
            assertTrue(dirHash.all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567" })
            val bucketPath = CryptomatorPathCodec.relativeDirBucketPath(key, CryptomatorPathCodec.ROOT_DIR_ID)
            assertEquals("d/${dirHash.substring(0, 2)}/${dirHash.substring(2)}", bucketPath)

            // Deterministic AES-SIV encryption & AAD binding
            val ct1 = key.withKeys { enc, mac ->
                AesSivCipher.encrypt(mac, enc, "secret.txt".toByteArray(), "dirA".toByteArray())
            }
            val ct2 = key.withKeys { enc, mac ->
                AesSivCipher.encrypt(mac, enc, "secret.txt".toByteArray(), "dirA".toByteArray())
            }
            assertArrayEquals(ct1, ct2)
            val pt = key.withKeys { enc, mac ->
                AesSivCipher.decrypt(mac, enc, ct1, "dirA".toByteArray())
            }
            assertEquals("secret.txt", String(pt, StandardCharsets.UTF_8))

            // Wrong dirId AAD must fail authentication
            try {
                key.withKeys { enc, mac ->
                    AesSivCipher.decrypt(mac, enc, ct1, "dirB".toByteArray())
                }
                fail("Expected CryptomatorAuthenticationException on AAD mismatch")
            } catch (_: CryptomatorAuthenticationException) {
                // expected
            }

            // Inline .c9r name round-trip
            val inline = CryptomatorPathCodec.encryptName(key, "dir1", "report-2026.pdf", 220)
            assertTrue(inline is EncryptedEntryName.Inline)
            assertTrue(inline.storageName.endsWith(".c9r"))
            assertEquals("report-2026.pdf", CryptomatorPathCodec.decryptName(key, "dir1", inline.fullC9rName))

            // Shortened .c9s name round-trip (>220 chars)
            val longName = "a".repeat(200) + ".txt"
            val shortened = CryptomatorPathCodec.encryptName(key, "dir1", longName, 220)
            assertTrue(shortened is EncryptedEntryName.Shortened)
            assertTrue(shortened.storageName.endsWith(".c9s"))
            assertTrue(shortened.fullC9rName.length > 220)
            assertEquals(longName, CryptomatorPathCodec.decryptName(key, "dir1", shortened.fullC9rName))
            assertNotEquals(inline.storageName, shortened.storageName)
        } finally {
            key.zeroize()
        }
    }

    @Test
    fun `streaming 32 KiB AES-256-GCM chunks, framing sizes, random seek, and tamper rejection`() {
        val key = VaultMasterKey.generate(SecureRandom())
        val rng = SecureRandom()
        try {
            val sizes = listOf(0, 19, 32 * 1024, 100_000)
            for (size in sizes) {
                val payload = ByteArray(size).also(rng::nextBytes)
                val out = ByteArrayOutputStream()
                CryptomatorEncryptingOutputStream(out, key, rng).use { enc ->
                    enc.write(payload)
                }
                val ciphertext = out.toByteArray()
                assertEquals(
                    CryptomatorContentCrypto.encryptedSizeFromCleartextSize(size.toLong()),
                    ciphertext.size.toLong()
                )
                assertEquals(
                    size.toLong(),
                    CryptomatorContentCrypto.cleartextSizeFromEncryptedSize(ciphertext.size.toLong())
                )

                // Full streaming decrypt
                val decrypted = CryptomatorDecryptingInputStream(ByteArrayInputStream(ciphertext), key).use {
                    it.readBytes()
                }
                assertArrayEquals("Mismatch for size=$size", payload, decrypted)

                // Mid-chunk random access seek
                if (size >= 100_000) {
                    val backing = ByteArrayRandomAccess(ciphertext)
                    CryptomatorChunkRandomAccess(backing, key).use { ra ->
                        assertEquals(size.toLong(), ra.length)
                        val slice = ByteArray(40_000)
                        val seekPos = 32_700L // spans chunk 0 -> chunk 1 -> chunk 2
                        ra.seek(seekPos)
                        var readTotal = 0
                        while (readTotal < slice.size) {
                            val n = ra.read(slice, readTotal, slice.size - readTotal)
                            if (n < 0) break
                            readTotal += n
                        }
                        assertEquals(slice.size, readTotal)
                        assertArrayEquals(
                            payload.copyOfRange(seekPos.toInt(), seekPos.toInt() + slice.size),
                            slice
                        )
                    }

                    // Tamper a single ciphertext byte in chunk 1 -> must fail authentication
                    val tampered = ciphertext.copyOf()
                    val flipIndex = CryptomatorContentCrypto.HEADER_SIZE + CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE + 20
                    tampered[flipIndex] = (tampered[flipIndex].toInt() xor 0x01).toByte()
                    try {
                        CryptomatorDecryptingInputStream(ByteArrayInputStream(tampered), key).use { it.readBytes() }
                        fail("Expected CryptomatorAuthenticationException for tampered byte")
                    } catch (_: CryptomatorAuthenticationException) {
                        // expected
                    }

                    // Swap chunk 0 and chunk 1 -> AAD chunkIndex mismatch must fail authentication
                    val swapped = ciphertext.copyOf()
                    val c0Start = CryptomatorContentCrypto.HEADER_SIZE
                    val c1Start = c0Start + CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE
                    val c0 = swapped.copyOfRange(c0Start, c1Start)
                    val c1 = swapped.copyOfRange(c1Start, c1Start + CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE)
                    System.arraycopy(c1, 0, swapped, c0Start, c0.size)
                    System.arraycopy(c0, 0, swapped, c1Start, c1.size)
                    try {
                        CryptomatorDecryptingInputStream(ByteArrayInputStream(swapped), key).use { it.readBytes() }
                        fail("Expected CryptomatorAuthenticationException for swapped chunk order")
                    } catch (_: CryptomatorAuthenticationException) {
                        // expected
                    }
                }
            }
        } finally {
            key.zeroize()
        }
    }

    @Test
    fun `CryptomatorExplorerFileSystem and SyncStorageProvider CRUD, name lng fallback, and lock zeroize`() = runBlocking {
        val tempRoot = Files.createTempDirectory("suite1337_cryptomator_test_").toFile()
        try {
            val backingFs = LocalDirectFileSystem("local_test", "Temp", tempRoot)
            val password = "VaultIntegrationPass42!".toCharArray()
            val (vaultDir, initKey) = CryptomatorExplorerFileSystem.initializeEmptyVault(
                backingFs = backingFs,
                parentPath = backingFs.rootPath,
                vaultFolderName = "MyVault",
                password = password,
                scryptCostParam = 1024,
                scryptBlockSize = 8
            )
            initKey.zeroize()

            val cryptoFs = CryptomatorExplorerFileSystem.openVault(
                mountId = "cryptomator_test",
                displayName = "MyVault",
                backingFs = backingFs,
                vaultRootPath = vaultDir.path,
                password = password
            )

            // Verify vault files exist on disk
            assertTrue(File(vaultDir.path, VaultConfig.MASTERKEY_FILENAME).isFile)
            assertTrue(File(vaultDir.path, VaultConfig.VAULT_CONFIG_FILENAME).isFile)

            // Create nested directory & file
            cryptoFs.createDirectory("/", "Secrets")
            val payload = "Zero-knowledge Format 8 payload 🚀".repeat(2500).toByteArray(StandardCharsets.UTF_8)
            cryptoFs.openOutputStream("/Secrets/notes.txt", "text/plain", append = false).use {
                it.write(payload)
            }

            // Long filename triggering .c9s shortening
            val longFileName = "very_long_document_".repeat(10) + "end.txt"
            cryptoFs.openOutputStream("/Secrets/$longFileName", "text/plain", append = false).use {
                it.write("long-name-body".toByteArray(StandardCharsets.UTF_8))
            }

            val rootItems = cryptoFs.listDirectory("/", includeHidden = true)
            assertEquals(listOf("Secrets"), rootItems.map { it.name })

            val secretsItems = cryptoFs.listDirectory("/Secrets", includeHidden = true)
            assertEquals(2, secretsItems.size)
            assertTrue(secretsItems.any { it.name == "notes.txt" && it.sizeBytes == payload.size.toLong() })
            assertTrue(secretsItems.any { it.name == longFileName })

            // Read back decrypted content
            val readBack = cryptoFs.openInputStream("/Secrets/notes.txt").use { it.readBytes() }
            assertArrayEquals(payload, readBack)

            // Rename file & verify legacy name.lng fallback inside a .c9s directory
            val renamed = cryptoFs.rename("/Secrets/notes.txt", "diary.txt")
            assertEquals("diary.txt", renamed.name)
            assertEquals(
                payload.size,
                cryptoFs.openInputStream("/Secrets/diary.txt").use { it.readBytes() }.size
            )

            val legacyKey = MasterkeyFileCodec.unlockMasterkeyJson(
                File(vaultDir.path, VaultConfig.MASTERKEY_FILENAME).readText(),
                password
            ).first
            val rootBucketDir = File(
                vaultDir.path,
                CryptomatorPathCodec.relativeDirBucketPath(
                    legacyKey,
                    CryptomatorPathCodec.ROOT_DIR_ID
                )
            )
            try {
                val legacyName = "legacy_name_".repeat(16) + "ok.txt"
                val encShort = CryptomatorPathCodec.encryptName(
                    legacyKey,
                    CryptomatorPathCodec.ROOT_DIR_ID,
                    legacyName,
                    220
                ) as EncryptedEntryName.Shortened
                val shortDir = File(rootBucketDir, encShort.shortDirName).apply { mkdirs() }
                File(shortDir, CryptomatorPathCodec.LEGACY_SHORTENED_NAME_FILE).writeText(encShort.fullC9rName)
                val contentsFile = File(shortDir, CryptomatorPathCodec.CONTENTS_FILE_NAME)
                CryptomatorEncryptingOutputStream(contentsFile.outputStream(), legacyKey).use {
                    it.write("legacy-lng".toByteArray(StandardCharsets.UTF_8))
                }
                val rootAfterLegacy = cryptoFs.listDirectory("/", includeHidden = true)
                assertTrue(rootAfterLegacy.any { it.name == legacyName })
                assertEquals(
                    "legacy-lng",
                    String(cryptoFs.openInputStream("/$legacyName").use { it.readBytes() }, StandardCharsets.UTF_8)
                )
            } finally {
                legacyKey.zeroize()
            }

            // SyncStorageProvider recursive listing & delete
            val syncProvider = CryptomatorSyncStorageProvider(cryptoFs)
            val page = syncProvider.listChangesOrChildren(SyncListingRequest(parentPathOrId = "/", recursive = true))
            assertNotNull(page.items.firstOrNull { it.name == "diary.txt" })
            assertTrue(cryptoFs.delete("/Secrets/diary.txt", recursive = false))
            assertFalse(cryptoFs.listDirectory("/Secrets", includeHidden = true).any { it.name == "diary.txt" })

            // Lock zeros master key immediately
            cryptoFs.lock()
            assertTrue(cryptoFs.isLocked)
            try {
                cryptoFs.listDirectory("/", includeHidden = true)
                fail("Expected CryptomatorVaultLockedException after lock()")
            } catch (_: CryptomatorVaultLockedException) {
                // expected
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private class ByteArrayRandomAccess(private val data: ByteArray) : ExplorerRandomAccess {
        private var pos = 0
        override val length: Long get() = data.size.toLong()
        override fun seek(position: Long) {
            pos = position.toInt().coerceIn(0, data.size)
        }

        override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(byteCount, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, n)
            pos += n
            return n
        }

        override fun close() = Unit
    }
}
