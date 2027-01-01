package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FileCryptoAndDetachedSignatureTest {

    @Test
    fun `1337enc Argon2id multi-chunk round-trip succeeds and rejects reorder truncation and flag flip`() {
        val payload = ByteArray(200 * 1024 + 317) { (it * 31 + 17).toByte() } // 4 chunks at 64 KiB
        val pw = "PostQuantumFile#2027".toCharArray()
        val encOut = ByteArrayOutputStream()
        SuiteFileCryptoEngine.encryptWithPassphrase(
            input = ByteArrayInputStream(payload),
            output = encOut,
            passphrase = pw,
            memoryKiB = 8_192,
            iterations = 1,
            lanes = 1,
            chunkSizeBytes = 65_536
        )
        val encrypted = encOut.toByteArray()

        // Valid decrypt round-trip
        val decOut = ByteArrayOutputStream()
        SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(encrypted), decOut, passphrase = pw)
        assertArrayEquals(payload, decOut.toByteArray())

        // Wrong passphrase fails closed
        try {
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(encrypted), ByteArrayOutputStream(), passphrase = "WrongPassphrase!".toCharArray())
            fail("Expected wrong passphrase rejection")
        } catch (_: FileCryptoException) {
            // ok
        }

        // Parse chunk boundaries after 50B Argon2id header
        val headerSize = 50
        val chunkStarts = mutableListOf<Int>()
        val chunkEnds = mutableListOf<Int>()
        var pos = headerSize
        while (pos < encrypted.size) {
            chunkStarts += pos
            val len = ByteBuffer.wrap(encrypted, pos + 1, 4).order(ByteOrder.BIG_ENDIAN).int
            pos += 1 + 4 + len
            chunkEnds += pos
        }
        assertEquals(4, chunkStarts.size)

        // Chunk reorder attack (swap chunk 0 and chunk 1) must fail closed
        val reordered = ByteArrayOutputStream().apply {
            write(encrypted, 0, headerSize)
            write(encrypted, chunkStarts[1], chunkEnds[1] - chunkStarts[1])
            write(encrypted, chunkStarts[0], chunkEnds[0] - chunkStarts[0])
            write(encrypted, chunkStarts[2], encrypted.size - chunkStarts[2])
        }.toByteArray()
        try {
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(reordered), ByteArrayOutputStream(), passphrase = pw)
            fail("Expected chunk reorder rejection")
        } catch (_: FileCryptoException) {
            // ok
        }

        // Truncation of final chunk must fail closed
        val truncated = encrypted.copyOf(chunkStarts[3])
        try {
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(truncated), ByteArrayOutputStream(), passphrase = pw)
            fail("Expected truncation rejection")
        } catch (_: FileCryptoException) {
            // ok
        }

        // Flip isFinal flag on chunk 0 (0 -> 1) must fail closed via GCM AAD
        val flagFlipped = encrypted.copyOf()
        flagFlipped[chunkStarts[0]] = 0x01
        try {
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(flagFlipped), ByteArrayOutputStream(), passphrase = pw)
            fail("Expected final-flag flip rejection")
        } catch (_: FileCryptoException) {
            // ok
        }

        // Trailing bytes after final authenticated chunk must fail closed
        try {
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(encrypted + byteArrayOf(0x00)), ByteArrayOutputStream(), passphrase = pw)
            fail("Expected trailing byte rejection")
        } catch (_: FileCryptoException) {
            // ok
        }
    }

    @Test
    fun `1337enc hybrid X25519 plus ML-KEM-768 multi-chunk round-trip with pubkey and privkey files`() {
        val bundle = FileCryptoKeyManager.generateRecipientKeyPair(
            passphrase = "KeyWrapPassword#99".toCharArray(),
            memoryKiB = 8_192,
            iterations = 1,
            lanes = 1
        )
        val parsedPub = FileCryptoKeyManager.parsePublicKey(bundle.publicKeyFileBytes)
        assertNotNull(parsedPub)
        assertEquals(bundle.publicKey.keyIdHex, parsedPub!!.keyIdHex)

        val payload = ByteArray(150 * 1024 + 19) { (it * 13 + 5).toByte() }
        val encOut = ByteArrayOutputStream()
        SuiteFileCryptoEngine.encryptWithHybridPqPublicKey(
            input = ByteArrayInputStream(payload),
            output = encOut,
            recipientPublicKey = parsedPub,
            chunkSizeBytes = 65_536
        )
        val encrypted = encOut.toByteArray()
        val info = SuiteFileCryptoEngine.inspectHeader(ByteArrayInputStream(encrypted))
        assertEquals(FileCryptoMode.HYBRID_PQC_X25519_MLKEM768, info.mode)
        assertEquals(parsedPub.keyIdHex, info.keyIdHex)

        FileCryptoKeyManager.unlockPrivateKey(bundle.encryptedPrivateKeyBytes, "KeyWrapPassword#99".toCharArray()).use { unlocked ->
            val decOut = ByteArrayOutputStream()
            SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(encrypted), decOut, unlockedPrivateKey = unlocked)
            assertArrayEquals(payload, decOut.toByteArray())
        }

        // Wrong recipient key must fail closed
        val otherBundle = FileCryptoKeyManager.generateRecipientKeyPair("OtherPass#11".toCharArray(), 8_192, 1, 1)
        FileCryptoKeyManager.unlockPrivateKey(otherBundle.encryptedPrivateKeyBytes, "OtherPass#11".toCharArray()).use { wrong ->
            try {
                SuiteFileCryptoEngine.decrypt(ByteArrayInputStream(encrypted), ByteArrayOutputStream(), unlockedPrivateKey = wrong)
                fail("Expected wrong recipient key rejection")
            } catch (_: FileCryptoException) {
                // ok
            }
        }
    }

    @Test
    fun `detached streaming Ed25519 OpenPGP asc and X509 RSA verification pass vs 1-bit flip reject`() {
        BouncyCastleInitializer.ensureInstalled()
        val payload = ByteArray(140 * 1024 + 55) { (it * 29 + 11).toByte() }
        val flipped = payload.copyOf().also { it[70_000] = (it[70_000].toInt() xor 0x01).toByte() }
        val verifier = DetachedSignatureVerifier()

        // 1. Raw Ed25519 detached .sig
        val edGen = Ed25519KeyPairGenerator().apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
        val edPriv = edGen.generateKeyPair().private as Ed25519PrivateKeyParameters
        val edSeed = edPriv.encoded
        val edPub = edPriv.generatePublicKey().encoded
        val (rawSig, edFp) = verifier.signDetachedRawEd25519(ByteArrayInputStream(payload), edSeed)
        val rawOk = verifier.verifyStreaming({ ByteArrayInputStream(payload) }, rawSig, edPub)
        assertTrue(rawOk.isAuthentic)
        assertEquals(edFp, rawOk.fingerprintHex)
        val rawBad = verifier.verifyStreaming({ ByteArrayInputStream(flipped) }, rawSig, edPub)
        assertEquals(SignatureVerificationStatus.SIGNATURE_MISMATCH, rawBad.status)

        // 2. OpenPGP armored .asc (EdDSA Ed25519 + SHA-256)
        val (ascSig, pgpFp) = OpenPgpDetachedVerifier.signDetachedEd25519(ByteArrayInputStream(payload), edSeed, armored = true)
        val pgpPubArmor = OpenPgpDetachedVerifier.exportEd25519PublicKeyArmor(edPub, userId = "Suite Test <test@kestrel.local>").toByteArray(Charsets.UTF_8)
        val pgpOk = verifier.verifyStreaming({ ByteArrayInputStream(payload) }, ascSig, pgpPubArmor)
        assertTrue("Expected OpenPGP .asc authentic, got $pgpOk", pgpOk.isAuthentic)
        assertEquals(pgpFp, pgpOk.fingerprintHex)
        assertEquals("Suite Test <test@kestrel.local>", pgpOk.signerIdentity)
        val pgpBad = verifier.verifyStreaming({ ByteArrayInputStream(flipped) }, ascSig, pgpPubArmor)
        assertFalse(pgpBad.isAuthentic)
        assertEquals(SignatureVerificationStatus.SIGNATURE_MISMATCH, pgpBad.status)

        // 3. Binary OpenPGP .sig packet
        val (binSig, _) = OpenPgpDetachedVerifier.signDetachedEd25519(ByteArrayInputStream(payload), edSeed, armored = false)
        assertTrue(verifier.verifyStreaming({ ByteArrayInputStream(payload) }, binSig, pgpPubArmor).isAuthentic)
        assertEquals(SignatureVerificationStatus.SIGNATURE_MISMATCH, verifier.verifyStreaming({ ByteArrayInputStream(flipped) }, binSig, pgpPubArmor).status)

        // 4. X.509 PEM SPKI RSA SHA256withRSA detached signature
        val rsaPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val rsaSig = Signature.getInstance("SHA256withRSA").apply {
            initSign(rsaPair.private)
            update(payload)
        }.sign()
        val rsaPem = buildString {
            append("-----BEGIN PUBLIC KEY-----\n")
            Base64.getEncoder().encodeToString(rsaPair.public.encoded).chunked(64).forEach { append(it).append('\n') }
            append("-----END PUBLIC KEY-----\n")
        }.toByteArray(Charsets.UTF_8)
        assertTrue(verifier.verifyStreaming({ ByteArrayInputStream(payload) }, rsaSig, rsaPem).isAuthentic)
        assertEquals(SignatureVerificationStatus.SIGNATURE_MISMATCH, verifier.verifyStreaming({ ByteArrayInputStream(flipped) }, rsaSig, rsaPem).status)
    }
}
