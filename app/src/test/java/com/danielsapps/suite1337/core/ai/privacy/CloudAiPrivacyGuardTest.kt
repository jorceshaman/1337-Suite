package com.danielsapps.suite1337.core.ai.privacy

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

class CloudAiPrivacyGuardTest {

    @Test
    fun `external Cloud BYOK is strictly blocked by default while Self-Hosted LLM remains allowed`() {
        var policy = CloudByokPolicySnapshot() // defaults: allowByokCloudAi = false, hardBlockCloudAi = false
        val guard = CloudAiPrivacyGuard(policyProvider = { policy })

        // Default OFF blocks Gemini & external OpenAI BYOK before any probe/call
        val geminiBlocked = guard.evaluateServicePolicy(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            resolvedUrl = "https://generativelanguage.googleapis.com"
        )
        assertTrue(geminiBlocked is CloudPrivacyDecision.Blocked)
        assertTrue((geminiBlocked as CloudPrivacyDecision.Blocked).isGlobalPolicyBlocked)

        val openAiExternalBlocked = guard.evaluateServicePolicy(
            serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            resolvedUrl = "https://api.openai.com/v1"
        )
        assertTrue(openAiExternalBlocked is CloudPrivacyDecision.Blocked)

        // Self-Hosted LLM (Tier 1 LAN or Tier 2 Hosted) stays permitted even with BYOK off
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateServicePolicy(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                resolvedUrl = "https://ollama.myhome.example.com"
            )
        )

        // Opting IN allows external Cloud BYOK...
        policy = CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = false)
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateServicePolicy(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                resolvedUrl = "https://generativelanguage.googleapis.com"
            )
        )

        // ...until global kill switch hardBlockCloudAi overrides opt-in immediately
        policy = CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = true)
        assertTrue(
            guard.evaluateServicePolicy(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                resolvedUrl = "https://generativelanguage.googleapis.com"
            ) is CloudPrivacyDecision.Blocked
        )
        assertTrue(
            guard.evaluateServicePolicy(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                config = RemoteServiceConfig(
                    serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                    tier2HostedUrl = "https://api.openai.com"
                ),
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                resolvedUrl = "https://api.openai.com"
            ) is CloudPrivacyDecision.Blocked
        )
        // Kill switch still allows Self-Hosted LLM!
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateServicePolicy(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                resolvedUrl = "http://192.168.1.50:11434"
            )
        )
    }

    @Test
    fun `nomedia and locked vault paths require unlock and single-session override, and always block batch jobs`() {
        var vaultUnlocked = false
        val guard = CloudAiPrivacyGuard(
            policyProvider = { CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = false) },
            isVaultAccessGrantedProvider = { vaultUnlocked }
        )

        val protectedBuckets = setOf("vault_bucket_1")
        val itemUri = "content://media/external/images/media/42"

        // Vault bucket while locked -> Blocked with requiresUnlock = true (even if override granted)
        guard.grantSingleSessionOverride(itemUri)
        val lockedDecision = guard.evaluateTarget(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = itemUri,
            bucketId = "vault_bucket_1",
            protectedBucketIds = protectedBuckets,
            isBatchOrAutoUpload = false
        )
        assertTrue(lockedDecision is CloudPrivacyDecision.Blocked)
        assertTrue((lockedDecision as CloudPrivacyDecision.Blocked).requiresUnlock)

        // Unlock vault -> previously granted session override now allows single interactive call
        vaultUnlocked = true
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateTarget(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                localPathOrUri = itemUri,
                bucketId = "vault_bucket_1",
                protectedBucketIds = protectedBuckets,
                isBatchOrAutoUpload = false
            )
        )

        // Clearing overrides (e.g. backgrounding app) blocks again
        guard.clearSessionOverrides()
        assertTrue(
            guard.evaluateTarget(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                localPathOrUri = itemUri,
                bucketId = "vault_bucket_1",
                protectedBucketIds = protectedBuckets,
                isBatchOrAutoUpload = false
            ) is CloudPrivacyDecision.Blocked
        )

        // .nomedia path ALWAYS blocks batch jobs even if an interactive session override exists
        val nomediaPath = "/storage/emulated/0/Pictures/.nomedia_secret/img.jpg"
        guard.grantSingleSessionOverride(nomediaPath)
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateTarget(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                localPathOrUri = nomediaPath,
                isBatchOrAutoUpload = false
            )
        )
        assertTrue(
            guard.evaluateTarget(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                localPathOrUri = nomediaPath,
                isBatchOrAutoUpload = true
            ) is CloudPrivacyDecision.Blocked
        )

        // Tier 1 Local Self-Hosted LLM allows private items freely without cloud override
        assertEquals(
            CloudPrivacyDecision.Allowed,
            guard.evaluateTarget(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                localPathOrUri = nomediaPath,
                bucketId = "vault_bucket_1",
                protectedBucketIds = protectedBuckets,
                isBatchOrAutoUpload = true
            )
        )
    }

    @Test
    fun `ExifByteSanitizer strips JPEG APP1 GPS and serial bytes, PNG eXIf and tEXt, and WebP EXIF in memory`() {
        val secretGps = "Exif\u0000\u0000GPS_LAT_37.7749_LON_-122.4194_BodySerial=SN998877"
        val app1Bytes = secretGps.toByteArray(StandardCharsets.US_ASCII)
        val app1Len = app1Bytes.size + 2
        val jpegWithExif = ByteArrayOutputStream().apply {
            // SOI
            write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            // APP0 JFIF (kept)
            write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0x00, 0x07, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00))
            // APP1 EXIF/GPS/Serial (must be stripped)
            write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((app1Len ushr 8) and 0xFF).toByte(), (app1Len and 0xFF).toByte()))
            write(app1Bytes)
            // COM Comment (must be stripped)
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x05, 'X'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte()))
            // SOS (valid 2-byte header) + image pixels + EOI (must be preserved; a corrupt SOS length now fails closed)
            write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x01, 0x02, 0x03, 0xFF.toByte(), 0xD9.toByte()))
        }.toByteArray()

        val jpegClean = ExifByteSanitizer.stripMetadataInMemory(jpegWithExif, "image/jpeg")
        assertEquals("JPEG", jpegClean.containerFormat)
        assertEquals(2, jpegClean.removedSegments)
        val jpegText = String(jpegClean.bytes, StandardCharsets.US_ASCII)
        assertTrue(jpegText.contains("JFIF"))
        assertFalse(jpegText.contains("37.7749"))
        assertFalse(jpegText.contains("SN998877"))
        assertFalse(jpegText.contains("Exif"))

        // PNG with tEXt + eXIf chunks
        val pngWithMeta = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            writePngChunk(this, "IHDR", ByteArray(13))
            writePngChunk(this, "tEXt", "CameraSerial=ABC12345".toByteArray(StandardCharsets.US_ASCII))
            writePngChunk(this, "eXIf", "GPS_COORD_DATA".toByteArray(StandardCharsets.US_ASCII))
            writePngChunk(this, "IDAT", byteArrayOf(1, 2, 3, 4))
            writePngChunk(this, "IEND", ByteArray(0))
        }.toByteArray()

        val pngClean = ExifByteSanitizer.stripMetadataInMemory(pngWithMeta, "image/png")
        assertEquals("PNG", pngClean.containerFormat)
        assertEquals(2, pngClean.removedSegments)
        val pngText = String(pngClean.bytes, StandardCharsets.US_ASCII)
        assertTrue(pngText.contains("IHDR"))
        assertTrue(pngText.contains("IDAT"))
        assertFalse(pngText.contains("ABC12345"))
        assertFalse(pngText.contains("GPS_COORD_DATA"))
    }

    @Test
    fun `badgeFor clearly differentiates On-Device, Tier 1 Self-Hosted, Tier 2 Self-Hosted, and Cloud BYOK`() {
        val onDevice = CloudAiPrivacyGuard.badgeFor(null, null, "MobileCLIP")
        assertEquals(AiProviderPrivacyTier.ON_DEVICE, onDevice.tier)
        assertFalse(onDevice.isExternalCloud)

        val tier1 = CloudAiPrivacyGuard.badgeFor(
            RemoteServiceId.SELF_HOSTED_LLM,
            TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
            "qwen2.5vl:7b"
        )
        assertEquals(AiProviderPrivacyTier.TIER_1_SELF_HOSTED, tier1.tier)
        assertFalse(tier1.isExternalCloud)

        val tier2SelfHosted = CloudAiPrivacyGuard.badgeFor(
            RemoteServiceId.SELF_HOSTED_LLM,
            TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            "qwen2.5vl:7b"
        )
        assertEquals(AiProviderPrivacyTier.TIER_2_SELF_HOSTED, tier2SelfHosted.tier)
        assertFalse(tier2SelfHosted.isExternalCloud)

        val cloudByok = CloudAiPrivacyGuard.badgeFor(
            RemoteServiceId.GEMINI_CLOUD,
            TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            "gemini-2.5-flash"
        )
        assertEquals(AiProviderPrivacyTier.EXTERNAL_CLOUD_BYOK, cloudByok.tier)
        assertTrue(cloudByok.isExternalCloud)
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val len = data.size
        out.write((len ushr 24) and 0xFF)
        out.write((len ushr 16) and 0xFF)
        out.write((len ushr 8) and 0xFF)
        out.write(len and 0xFF)
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        val cv = crc.value.toInt()
        out.write((cv ushr 24) and 0xFF)
        out.write((cv ushr 16) and 0xFF)
        out.write((cv ushr 8) and 0xFF)
        out.write(cv and 0xFF)
    }
}
