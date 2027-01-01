package com.danielsapps.suite1337.core.security.keepass

import com.danielsapps.suite1337.core.security.keepass.autofill.KeePassAutofillMatcher
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.security.keepass.autofill.KeePassAutofillComponentController
import com.danielsapps.suite1337.core.system.openwith.ComponentStateGateway
import java.security.SecureRandom
import java.util.Arrays
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeePassKdbxTotpAndAutofillTest {

    @Test
    fun `kdbx v4 Argon2id ChaCha20 HMAC block stream inner ChaCha20 and keyfile round-trips and masks secrets`() {
        val rawPassword = "correct-horse-battery-staple!".toCharArray()
        val secretFieldChars = "sk_live_998877665544".toCharArray()
        val keyfile = ByteArray(32) { (it * 7 + 3).toByte() }
        val masterPw = "VaultMaster#2027".toCharArray()
        val attachmentBytes = "recovery-code-alpha-beta".toByteArray(Charsets.UTF_8)

        val entry = KeePassEntry(
            title = "Kestrel Homelab",
            username = "mediauser",
            password = ProtectedSecretValue.fromChars(rawPassword.copyOf(), zeroSource = true),
            url = "https://192.168.47.182:8443/login",
            notes = "Admin login",
            tags = "homelab;ssh",
            customFields = listOf(
                KeePassCustomField("otp", isProtected = true, protectedValue = ProtectedSecretValue.fromChars("otpauth://totp/Homelab:mediauser?secret=JBSWY3DPEHPK3PXP&issuer=Homelab".toCharArray())),
                KeePassCustomField("API Key", isProtected = true, protectedValue = ProtectedSecretValue.fromChars(secretFieldChars.copyOf(), zeroSource = true)),
                KeePassCustomField("Rack", isProtected = false, plainValue = "KESTREL04")
            ),
            attachments = listOf(KeePassBinaryAttachment("recovery.txt", attachmentBytes))
        )

        // Verify in-memory XOR masking does NOT store raw plaintext bytes
        val maskedSnapshot = entry.password.snapshotMaskedBytesForTest()
        assertFalse(maskedSnapshot.contentEquals(String(rawPassword).toByteArray(Charsets.UTF_8)))
        assertEquals("ProtectedSecretValue(***)", entry.password.toString())

        val db = KeePassDatabase(
            formatVersion = KeePassFormatVersion.V4_1,
            outerCipher = KeePassOuterCipher.CHACHA20,
            innerStreamCipher = KeePassInnerStreamCipher.CHACHA20,
            compressed = true,
            kdfConfig = KeePassKdfConfig.Argon2(
                isArgon2id = true,
                salt = ByteArray(32) { 0x11 },
                memoryBytes = 8L * 1024L * 1024L,
                iterations = 1L,
                parallelism = 1
            ),
            meta = KeePassMeta(databaseName = "Suite Test Vault")
        ).ensureRecycleBinGroup().first.let { d ->
            d.upsertEntry(d.rootGroup.uuid, entry)
        }

        val kdbxBytes = KeePassKdbxCodec.write(db, masterPw, keyfile, SecureRandom())
        assertTrue("Expected non-trivial KDBX4 blob", kdbxBytes.size > 128)

        // Round-trip read with master password + keyfile
        val reopened = KeePassKdbxCodec.read(kdbxBytes, masterPw.copyOf(), keyfile)
        assertEquals(KeePassFormatVersion.V4_1, reopened.formatVersion)
        assertEquals(KeePassOuterCipher.CHACHA20, reopened.outerCipher)
        assertEquals(KeePassInnerStreamCipher.CHACHA20, reopened.innerStreamCipher)

        val entries = reopened.allEntries(includeRecycleBin = false)
        assertEquals(1, entries.size)
        val loaded = entries.first().second
        assertEquals("Kestrel Homelab", loaded.title)
        assertEquals("mediauser", loaded.username)
        assertEquals("KESTREL04", loaded.findCustomField("Rack")?.plainValue)
        val unmaskedPw = loaded.password.unmaskToChars()
        assertArrayEquals(rawPassword, unmaskedPw)
        Arrays.fill(unmaskedPw, '\u0000')
        val unmaskedApi = loaded.findCustomField("API Key")!!.protectedValue!!.unmaskToChars()
        assertArrayEquals(secretFieldChars, unmaskedApi)
        assertArrayEquals(attachmentBytes, loaded.attachments.single().data)

        // Ensure zeroize wipes secret material in memory
        reopened.zeroize()
        assertTrue(loaded.password.isEmpty)
        assertEquals(0, loaded.password.unmaskToChars().size)

        // Wrong password must fail closed
        try {
            KeePassKdbxCodec.read(kdbxBytes, "WrongPassword!".toCharArray(), keyfile)
            fail("Expected wrong password rejection")
        } catch (_: KeePassInvalidCredentialsException) {
            // ok
        }

        // Missing keyfile must fail closed
        try {
            KeePassKdbxCodec.read(kdbxBytes, masterPw.copyOf(), null)
            fail("Expected missing keyfile rejection")
        } catch (_: KeePassInvalidCredentialsException) {
            // ok
        }

        // Header tamper (flip a byte inside outer header) must fail closed
        val headerTampered = kdbxBytes.copyOf()
        headerTampered[20] = (headerTampered[20].toInt() xor 0x01).toByte()
        try {
            KeePassKdbxCodec.read(headerTampered, masterPw.copyOf(), keyfile)
            fail("Expected header tamper rejection")
        } catch (_: KeePassException) {
            // ok
        }

        // HMAC block stream tamper (flip last ciphertext byte before terminal block) must fail closed
        val bodyTampered = kdbxBytes.copyOf()
        bodyTampered[bodyTampered.size - 10] = (bodyTampered[bodyTampered.size - 10].toInt() xor 0x80).toByte()
        try {
            KeePassKdbxCodec.read(bodyTampered, masterPw.copyOf(), keyfile)
            fail("Expected HMAC block tamper rejection")
        } catch (_: KeePassIntegrityException) {
            // ok
        }

        // Truncation of terminal HMAC block must fail closed
        try {
            KeePassKdbxCodec.read(kdbxBytes.copyOf(kdbxBytes.size - 12), masterPw.copyOf(), keyfile)
            fail("Expected truncation rejection")
        } catch (_: KeePassIntegrityException) {
            // ok
        }
    }

    @Test
    fun `kdbx v3_1 AES-KDF AES-256-CBC Salsa20 round-trips cleanly`() {
        val db = KeePassDatabase(
            formatVersion = KeePassFormatVersion.V3_1,
            outerCipher = KeePassOuterCipher.AES_256_CBC,
            innerStreamCipher = KeePassInnerStreamCipher.SALSA20,
            compressed = true,
            kdfConfig = KeePassKdfConfig.AesKdf(ByteArray(32) { 0x5A }, rounds = 250L),
            meta = KeePassMeta(databaseName = "Legacy V3")
        ).let { d ->
            d.upsertEntry(
                d.rootGroup.uuid,
                KeePassEntry(
                    title = "Legacy Entry",
                    username = "admin",
                    password = ProtectedSecretValue.fromChars("LegacySecret42".toCharArray())
                )
            )
        }
        val bytes = KeePassKdbxCodec.write(db, "LegacyMaster".toCharArray())
        val loaded = KeePassKdbxCodec.read(bytes, "LegacyMaster".toCharArray())
        assertEquals(KeePassFormatVersion.V3_1, loaded.formatVersion)
        assertArrayEquals("LegacySecret42".toCharArray(), loaded.allEntries().single().second.password.unmaskToChars())
    }

    @Test
    fun `RFC 6238 official TOTP vectors and otpauth URI parsing match exact expected codes`() {
        val sha1Seed = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        val sha256Seed = "12345678901234567890123456789012".toByteArray(Charsets.US_ASCII)

        // Official RFC 6238 Appendix B test vectors (8 digits)
        assertEquals("94287082", TotpGenerator.generateCode(TotpConfig(sha1Seed, TotpAlgorithm.SHA1, 8, 30), 59L).code)
        assertEquals("07081804", TotpGenerator.generateCode(TotpConfig(sha1Seed, TotpAlgorithm.SHA1, 8, 30), 1111111109L).code)
        assertEquals("89005924", TotpGenerator.generateCode(TotpConfig(sha1Seed, TotpAlgorithm.SHA1, 8, 30), 1234567890L).code)
        assertEquals("69279037", TotpGenerator.generateCode(TotpConfig(sha1Seed, TotpAlgorithm.SHA1, 8, 30), 2000000000L).code)

        assertEquals("46119246", TotpGenerator.generateCode(TotpConfig(sha256Seed, TotpAlgorithm.SHA256, 8, 30), 59L).code)
        assertEquals("68084774", TotpGenerator.generateCode(TotpConfig(sha256Seed, TotpAlgorithm.SHA256, 8, 30), 1111111109L).code)
        assertEquals("91819424", TotpGenerator.generateCode(TotpConfig(sha256Seed, TotpAlgorithm.SHA256, 8, 30), 1234567890L).code)
        assertEquals("90698825", TotpGenerator.generateCode(TotpConfig(sha256Seed, TotpAlgorithm.SHA256, 8, 30), 2000000000L).code)

        // 6-digit truncation matches trailing 6 digits of 8-digit vectors
        assertEquals("287082", TotpGenerator.generateCode(TotpConfig(sha1Seed, TotpAlgorithm.SHA1, 6, 30), 59L).code)
        assertEquals("119246", TotpGenerator.generateCode(TotpConfig(sha256Seed, TotpAlgorithm.SHA256, 6, 30), 59L).code)

        // otpauth:// URI parsing
        val parsed = TotpGenerator.parseOtpAuthUri(
            "otpauth://totp/Example:mediauser%40kestrel.local?secret=JBSWY3DPEHPK3PXP&issuer=Example&algorithm=SHA256&digits=8&period=60"
        )
        assertNotNull(parsed)
        assertEquals(TotpAlgorithm.SHA256, parsed!!.algorithm)
        assertEquals(8, parsed.digits)
        assertEquals(60, parsed.periodSeconds)
        assertEquals("Example", parsed.issuer)
        assertEquals("mediauser@kestrel.local", parsed.accountName)

        // TimeOtp-* entry field parsing
        val timeOtpEntry = KeePassEntry(
            title = "GitHost",
            customFields = listOf(
                KeePassCustomField("TimeOtp-Secret-Base32", true, protectedValue = ProtectedSecretValue.fromChars("JBSWY3DPEHPK3PXP".toCharArray())),
                KeePassCustomField("TimeOtp-Algorithm", false, plainValue = "HMAC-SHA-256"),
                KeePassCustomField("TimeOtp-Length", false, plainValue = "8"),
                KeePassCustomField("TimeOtp-Period", false, plainValue = "30")
            )
        )
        val extracted = TotpGenerator.extractFromEntry(timeOtpEntry)
        assertNotNull(extracted)
        assertEquals(TotpAlgorithm.SHA256, extracted!!.algorithm)
        assertEquals(8, extracted.digits)
    }

    @Test
    fun `autofill matcher and hidden feature gating enforce strict domain matching and self-fill block`() {
        val db = KeePassDatabase().let { d ->
            val e1 = KeePassEntry(title = "Example Web", username = "u1", url = "https://login.example.org/auth")
            val e2 = KeePassEntry(title = "Mail App", username = "u2", url = "androidapp://org.example.mail")
            d.upsertEntry(d.rootGroup.uuid, e1).upsertEntry(d.rootGroup.uuid, e2)
        }
        assertEquals(listOf("Example Web"), KeePassAutofillMatcher.matchEntries(db, "com.android.chrome", "example.org").map { it.title })
        assertEquals(listOf("Mail App"), KeePassAutofillMatcher.matchEntries(db, "org.example.mail", null).map { it.title })
        assertTrue(KeePassAutofillMatcher.matchEntries(db, "com.danielsapps.suite1337", null).isEmpty())
        assertTrue(KeePassAutofillMatcher.matchEntries(db, "com.android.chrome", null).isEmpty())

        val fakeGateway = object : ComponentStateGateway {
            var enabled = false
            override fun getComponentEnabledSetting(className: String): Int = if (enabled) 1 else 2
            override fun setComponentEnabledSetting(className: String, enabled: Boolean) { this.enabled = enabled }
        }
        val controller = KeePassAutofillComponentController(fakeGateway)
        assertTrue(controller.syncComponentState(AppSettings(keepassAutofillEnabled = true)))
        assertFalse(
            controller.syncComponentState(
                AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.KEEPASS_VAULT.id), keepassAutofillEnabled = true)
            )
        )
        assertNull(TotpGenerator.parseOtpAuthUri("otpauth://hotp/Test?secret=AAA"))
    }
}
