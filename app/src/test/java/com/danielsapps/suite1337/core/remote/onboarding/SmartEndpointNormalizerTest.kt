package com.danielsapps.suite1337.core.remote.onboarding

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartEndpointNormalizerTest {

    @Test
    fun `normalizes bare IPv4, IPv6, hostname, and Windows UNC for SMB`() {
        val bareIp = SmartEndpointNormalizer.normalize(RemoteServiceId.SMB, "192.168.47.182")
        assertTrue(bareIp.isValid)
        assertEquals("smb://192.168.47.182", bareIp.normalizedUrl)
        assertEquals("smb://192.168.47.182/", bareIp.displayPreviewUrl)
        assertEquals(445, bareIp.port)
        assertEquals("", bareIp.smbShareName)

        val host = SmartEndpointNormalizer.normalize(RemoteServiceId.SMB, "KESTREL04")
        assertTrue(host.isValid)
        assertEquals("smb://KESTREL04", host.normalizedUrl)
        assertTrue(host.isPrivateOrLocal)

        val ipv6 = SmartEndpointNormalizer.normalize(RemoteServiceId.SMB, "fd00::10")
        assertTrue(ipv6.isValid)
        assertEquals("smb://[fd00::10]", ipv6.normalizedUrl)
        assertTrue(ipv6.isPrivateOrLocal)

        val unc = SmartEndpointNormalizer.normalize(RemoteServiceId.SMB, """\\192.168.47.182\Private\Clips""")
        assertTrue(unc.isValid)
        assertEquals("smb://192.168.47.182/Private/Clips", unc.normalizedUrl)
        assertEquals("Private", unc.smbShareName)
        assertEquals("Clips", unc.smbSubPath)

        val normalizedCfg = SmartEndpointNormalizer.normalizeConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = """\\192.168.47.182\Media\Movies"""
            )
        )
        assertEquals("smb://192.168.47.182/Media/Movies", normalizedCfg.tier1LocalUrl)
        assertEquals("Media", normalizedCfg.domainOrShare)
        assertEquals("Movies", normalizedCfg.remoteRootPath)
    }

    @Test
    fun `normalizes SFTP and FTPS bare hosts with default ports and explicit overrides`() {
        val sftpDefault = SmartEndpointNormalizer.normalize(RemoteServiceId.SFTP, "nas.local")
        assertTrue(sftpDefault.isValid)
        assertEquals("sftp://nas.local:22", sftpDefault.normalizedUrl)
        assertEquals(22, sftpDefault.port)

        val sftpCustom = SmartEndpointNormalizer.normalize(RemoteServiceId.SFTP, "nas.local:2222/srv/data")
        assertTrue(sftpCustom.isValid)
        assertEquals("sftp://nas.local:2222/srv/data", sftpCustom.normalizedUrl)
        assertEquals(2222, sftpCustom.port)

        val ftpsExplicit = SmartEndpointNormalizer.normalize(RemoteServiceId.FTPS, "192.168.47.50")
        assertTrue(ftpsExplicit.isValid)
        assertEquals("ftps://192.168.47.50:21", ftpsExplicit.normalizedUrl)

        val ftpsImplicit = SmartEndpointNormalizer.normalize(
            RemoteServiceId.FTPS,
            "192.168.47.50",
            ftpsImplicitTls = true
        )
        assertTrue(ftpsImplicit.isValid)
        assertEquals("ftps://192.168.47.50:990", ftpsImplicit.normalizedUrl)

        val tier2ClearFtp = SmartEndpointNormalizer.normalize(RemoteServiceId.FTPS, "ftp://example.com", tier = 2)
        assertFalse(tier2ClearFtp.isValid)
    }

    @Test
    fun `normalizes WebDAV and Nextcloud with LAN http default, public https default, and probe fallback`() {
        val lanWebDav = SmartEndpointNormalizer.normalize(RemoteServiceId.WEBDAV, "192.168.47.182")
        assertEquals("http://192.168.47.182", lanWebDav.normalizedUrl)
        val probeOrder = SmartEndpointNormalizer.candidateProbeUrls(RemoteServiceId.WEBDAV, "192.168.47.182", tier = 1)
        assertEquals(listOf("https://192.168.47.182", "http://192.168.47.182"), probeOrder)

        val publicWebDav = SmartEndpointNormalizer.normalize(RemoteServiceId.WEBDAV, "cloud.example.com")
        assertEquals("https://cloud.example.com", publicWebDav.normalizedUrl)

        val ncWithSuffix = SmartEndpointNormalizer.normalize(
            RemoteServiceId.NEXTCLOUD,
            "192.168.47.182/remote.php/dav/files/alice/"
        )
        assertEquals("http://192.168.47.182", ncWithSuffix.normalizedUrl)
        assertEquals(
            "http://192.168.47.182/remote.php/dav/files/alice/",
            SmartEndpointNormalizer.resolveNextcloudWebDavUrl("192.168.47.182", "alice")
        )
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/alice%20smith/",
            SmartEndpointNormalizer.resolveNextcloudWebDavUrl("cloud.example.com", "alice smith")
        )
    }

    @Test
    fun `autofills default ports for self-hosted services and preserves explicit port or subpath`() {
        val expectations = listOf(
            RemoteServiceId.IMMICH to 2283,
            RemoteServiceId.JELLYFIN to 8096,
            RemoteServiceId.NAVIDROME to 4533,
            RemoteServiceId.AUDIOBOOKSHELF to 13378,
            RemoteServiceId.PAPERLESS_NGX to 8000,
            RemoteServiceId.OPDS to 5000,
            RemoteServiceId.IOPAINT to 8080,
            RemoteServiceId.COMFYUI to 8188,
            RemoteServiceId.SD_WEBUI_FORGE to 7860,
            RemoteServiceId.SELF_HOSTED_LLM to 11434,
            RemoteServiceId.FASTER_WHISPER to 8000
        )
        expectations.forEach { (svc, port) ->
            val norm = SmartEndpointNormalizer.normalize(svc, "192.168.47.182", tier = 1)
            assertTrue("Expected valid for $svc", norm.isValid)
            assertEquals("Expected default URL for $svc", "http://192.168.47.182:$port", norm.normalizedUrl)
            assertTrue(norm.autoAppliedDefaultPort)
        }

        val explicitOverride = SmartEndpointNormalizer.normalize(
            RemoteServiceId.IMMICH,
            "192.168.47.182:9999/immich",
            tier = 1
        )
        assertEquals("http://192.168.47.182:9999/immich", explicitOverride.normalizedUrl)
        assertFalse(explicitOverride.autoAppliedDefaultPort)

        val opdsCandidates = SmartEndpointNormalizer.candidateProbeUrls(RemoteServiceId.OPDS, "192.168.47.182", tier = 1)
        assertTrue(opdsCandidates.contains("http://192.168.47.182:5000/api/opds"))
        assertTrue(opdsCandidates.contains("http://192.168.47.182:25600/opds"))
        assertTrue(opdsCandidates.contains("http://192.168.47.182:8083/opds"))
    }

    @Test
    fun `mirrorDisplayName mirrors typed host until user manually edits display name`() {
        val (d1, auto1) = SmartEndpointNormalizer.mirrorDisplayName(
            rawHostInput = """\\192.168.47.182\Private""",
            currentDisplayName = "",
            lastAutoDisplayName = ""
        )
        assertEquals("192.168.47.182", d1)
        assertEquals("192.168.47.182", auto1)

        val (d2, auto2) = SmartEndpointNormalizer.mirrorDisplayName(
            rawHostInput = "KESTREL04",
            currentDisplayName = d1,
            lastAutoDisplayName = auto1
        )
        assertEquals("KESTREL04", d2)
        assertEquals("KESTREL04", auto2)

        // Once user manually renames Display Name to "Home NAS", further host edits must not overwrite it.
        val (d3, auto3) = SmartEndpointNormalizer.mirrorDisplayName(
            rawHostInput = "192.168.47.250",
            currentDisplayName = "Home NAS",
            lastAutoDisplayName = auto2
        )
        assertEquals("Home NAS", d3)
        assertEquals("KESTREL04", auto3)
    }
}
