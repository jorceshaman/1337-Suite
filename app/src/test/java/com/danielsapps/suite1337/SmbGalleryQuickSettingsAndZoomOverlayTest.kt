package com.danielsapps.suite1337

import androidx.compose.ui.geometry.Offset
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.explorer.PersistedExplorerTab
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.resolveExplorerErrorCardActions
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.discovery.NetBiosNodeStatusCodec
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.smb.HybridHardwareAesSecurityProvider
import com.danielsapps.suite1337.core.remote.smb.SmbClientConfigFactory
import com.danielsapps.suite1337.core.remote.smb.SmbEndpointSpec
import com.danielsapps.suite1337.core.remote.smb.SmbEnumeratedShare
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbServerAuthorityMatcher
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbSrvsvcRpcCodec
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ui.XmlResourcesTestContext
import com.danielsapps.suite1337.ui.gallery.GALLERY_QUICK_MEDIA_FILTERS
import com.danielsapps.suite1337.ui.gallery.GalleryQuickSettingsMenuState
import com.danielsapps.suite1337.ui.gallery.GalleryQuickSortField
import com.danielsapps.suite1337.ui.viewer.VideoControlsAutoHidePolicy
import com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine
import com.danielsapps.suite1337.ui.viewer.ViewerZoomPanState
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.DerivationFunction
import com.hierynomus.security.Mac
import com.hierynomus.security.MessageDigest
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.NoSuchAlgorithmException
import java.security.Security
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SmbGalleryQuickSettingsAndZoomOverlayTest {

    private val testContext = XmlResourcesTestContext.create()

    // (a) smbj SecurityProvider algorithm resolution under Conscrypt-like JCA constraints
    @Test
    fun `smb hybrid SecurityProvider resolves and runs MD4 HMACT64 AESCMAC AES-CCM and AES-GCM without SecurityException`() {
        com.danielsapps.suite1337.core.security.BouncyCastleInitializer.ensureInstalled()
        val beforeProviders = Security.getProviders().map { it.name }
        val delegateJce = JceSecurityProvider()
        val conscryptLikeJce = object : SecurityProvider {
            override fun getDigest(name: String): MessageDigest {
                if (name.equals("MD4", ignoreCase = true)) {
                    throw NoSuchAlgorithmException("MD4 unavailable on Conscrypt")
                }
                return delegateJce.getDigest(name)
            }

            override fun getMac(name: String): Mac {
                if (name.equals("HMACT64", ignoreCase = true) ||
                    name.equals("AESCMAC", ignoreCase = true)
                ) {
                    throw NoSuchAlgorithmException("$name unavailable on Conscrypt")
                }
                return delegateJce.getMac(name)
            }

            override fun getCipher(name: String): Cipher = delegateJce.getCipher(name)

            override fun getAEADBlockCipher(name: String): AEADBlockCipher {
                if (name.equals("AES/CCM/NoPadding", ignoreCase = true)) {
                    throw com.hierynomus.security.SecurityException("AES/CCM incompatible with JceAEADCipher")
                }
                return delegateJce.getAEADBlockCipher(name)
            }

            override fun getDerivationFunction(name: String): DerivationFunction =
                delegateJce.getDerivationFunction(name)
        }

        val provider = HybridHardwareAesSecurityProvider(jceProvider = conscryptLikeJce)
        val key16 = ByteArray(16) { (it + 1).toByte() }
        val sample = "1337 Suite SMB3".toByteArray(StandardCharsets.UTF_8)

        val md4 = provider.getDigest("MD4")
        md4.update(sample)
        assertEquals(16, md4.digest().size)

        val hmacT64 = provider.getMac("HMACT64")
        hmacT64.init(key16)
        hmacT64.update(sample)
        assertTrue(hmacT64.doFinal().isNotEmpty())

        val cmac = provider.getMac("AESCMAC")
        cmac.init(key16)
        cmac.update(sample)
        assertEquals(16, cmac.doFinal().size)

        val ccm = provider.getAEADBlockCipher("AES/CCM/NoPadding")
        ccm.init(Cipher.CryptMode.ENCRYPT, key16, GCMParameterSpec(128, ByteArray(11) { 0x05 }))
        assertTrue(ccm.doFinal(sample, 0, sample.size).size > sample.size)

        val gcm = provider.getAEADBlockCipher("AES/GCM/NoPadding")
        gcm.init(Cipher.CryptMode.ENCRYPT, key16, GCMParameterSpec(128, ByteArray(12) { 0x07 }))
        assertTrue(gcm.doFinal(sample, 0, sample.size).size > sample.size)

        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            provider.backendForAlgorithm("digest:MD4")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            provider.backendForAlgorithm("mac:HMACT64")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            provider.backendForAlgorithm("mac:AESCMAC")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            provider.backendForAlgorithm("aead:AES/CCM/NoPadding")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            provider.backendForAlgorithm("aead:AES/GCM/NoPadding")
        )

        val smbConfig = SmbClientConfigFactory.buildSmbConfig(provider, isLocalTier = true)
        assertTrue(smbConfig.isUseMultiProtocolNegotiate)
        assertFalse(smbConfig.isDfsEnabled)
        assertFalse(smbConfig.isEncryptData)

        // Ensure global java.security.Security provider list was never mutated
        assertEquals(beforeProviders, Security.getProviders().map { it.name })
    }

    // (b) NDR null stripping, authority matching, NetBIOS fallback, starting-share de-duplication & backslash paths
    @Test
    fun `NDR null stripping authority resolution NetBIOS fallback and share deduplication behave accurately`() {
        // 1. NDR NetrShareEnum with trailing \u0000 and garbage after null terminator
        val stub = buildRawShareEnumStub(
            listOf(
                Triple("Media\u0000\u0000garbage", SmbEnumeratedShare.STYPE_DISKTREE, "Videos\u0000extra"),
                Triple("1337 Suite\u0000", SmbEnumeratedShare.STYPE_DISKTREE, "Releases\u0000")
            )
        )
        val frag = wrapRpcResponse(stub)
        val shares = SmbSrvsvcRpcCodec.parseNetrShareEnumLevel1Response(listOf(frag))
        assertEquals(listOf("Media", "1337 Suite"), shares.map { it.name })
        assertEquals(listOf("Videos", "Releases"), shares.map { it.remark })

        // 2. Persisted tab & bookmark %00 / \u0000 sanitization
        val dirtyTabs = ExplorerStateCodec.serializeTabs(
            listOf(PersistedExplorerTab("tab_1", "smb_primary\u0000", "/ShareA%00/1337%20Suite\u0000", "ShareA\u0000"))
        )
        val cleanTabs = ExplorerStateCodec.parseTabs(dirtyTabs)
        assertEquals(1, cleanTabs.size)
        assertEquals("smb_primary", cleanTabs[0].mountId)
        assertEquals("/ShareA/1337%20Suite", cleanTabs[0].path)

        val dirtyBookmarks = ExplorerStateCodec.serializeBookmarks(
            listOf(ExplorerBookmark("bm_1", "Media%00", "smb_primary", "/Media\u0000/Release APK%00", 10L))
        )
        val cleanBookmarks = ExplorerStateCodec.parseBookmarks(dirtyBookmarks)
        assertEquals("Media", cleanBookmarks[0].label)
        assertEquals("/Media/Release APK", cleanBookmarks[0].path)

        // 3. Spaces and special symbols (&, #, [, ]) never double-encode or throw URISyntaxException
        val norm = SmartEndpointNormalizer.normalize(
            RemoteServiceId.SMB,
            "smb://192.168.47.182/1337 Suite/Release APK [v1] & #2",
            tier = 1
        )
        assertTrue(norm.isValid)
        assertEquals("1337 Suite", norm.smbShareName)
        assertEquals("Release APK [v1] & #2", norm.smbSubPath)
        val renorm = SmartEndpointNormalizer.normalize(RemoteServiceId.SMB, norm.normalizedUrl, tier = 1)
        assertEquals(norm.normalizedUrl, renorm.normalizedUrl)
        assertFalse(renorm.normalizedUrl.contains("%2520"))

        val streamUri = RemoteStreamUri.build(
            ExplorerProviderType.SMB,
            "smb_primary",
            "/1337 Suite/Release APK [v1] & #2"
        )
        val parsedStream = RemoteStreamUri.parse(streamUri)
        assertNotNull(parsedStream)
        assertEquals("smb_primary", parsedStream!!.mountId)
        assertEquals("/1337 Suite/Release APK [v1] & #2", parsedStream.virtualPath)

        // 4. ServerConfig authority matching across mountId, profileId, displayLabel (CI), Tier 1 IP, Tier 2 host
        val primaryCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            displayLabel = "KESTREL04",
            tier1LocalUrl = "smb://192.168.47.182/ShareA",
            tier2HostedUrl = "smb://nas.example.org/ShareA",
            username = "alice",
            password = "pw",
            domainOrShare = "ShareA"
        )
        val extraProfile = SavedRemoteServerProfile(
            profileId = "nas_extra_1",
            config = RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                displayLabel = "BackupBox",
                tier1LocalUrl = "smb://192.168.47.190/Backups"
            )
        )
        val primaries = mapOf(RemoteServiceId.SMB to primaryCfg)
        val extras = listOf(extraProfile)
        assertEquals("smb_primary", SmbServerAuthorityMatcher.resolveCanonicalMountId("smb_primary", primaries, extras))
        assertEquals("smb_primary", SmbServerAuthorityMatcher.resolveCanonicalMountId("kestrel04", primaries, extras))
        assertEquals("smb_primary", SmbServerAuthorityMatcher.resolveCanonicalMountId("192.168.47.182", primaries, extras))
        assertEquals("smb_primary", SmbServerAuthorityMatcher.resolveCanonicalMountId("nas.example.org", primaries, extras))
        assertEquals("smb_extra_nas_extra_1", SmbServerAuthorityMatcher.resolveCanonicalMountId("nas_extra_1", primaries, extras))
        assertEquals("smb_extra_nas_extra_1", SmbServerAuthorityMatcher.resolveCanonicalMountId("backupbox", primaries, extras))

        // 5. NetBIOS fallback when standard DNS fails
        SmbNetBiosHostResolver.clearCacheForTesting()
        try {
            val queryPkt = NetBiosNodeStatusCodec.buildNameQueryPacket("KESTREL04", transactionId = 0x4242)
            assertEquals(50, queryPkt.size)
            val resolvedIp = SmbNetBiosHostResolver.resolveConnectHost(
                host = "KESTREL04",
                fallbackConfigs = emptyList(),
                dnsLookup = { throw UnknownHostException("Unresolvable bare hostname") },
                netBiosBroadcastLookup = { name -> if (name.equals("KESTREL04", true)) "192.168.47.182" else null }
            )
            assertEquals("192.168.47.182", resolvedIp)

            // Parse RFC 1002 positive Name Query response IPv4
            val nbResp = buildNetBiosNameQueryResponse(0x4242, byteArrayOf(192.toByte(), 168.toByte(), 47, 182.toByte()))
            assertEquals("192.168.47.182", NetBiosNodeStatusCodec.parseNameQueryIpv4(nbResp, 0x4242))
        } finally {
            SmbNetBiosHostResolver.clearCacheForTesting()
        }

        // 6. Starting-share de-duplication & "" root vs backslash subpaths (never ShareA/ShareA)
        val spec = SmbEndpointSpec.parse("smb://192.168.47.182/ShareA", primaryCfg)
        assertEquals("ShareA", spec.shareName)
        assertEquals("", spec.toShareRelativePath("/"))
        assertEquals("", spec.toShareRelativePath("/ShareA"))
        assertEquals("FolderA\\Subfolder B", spec.toShareRelativePath("/ShareA/FolderA/Subfolder B"))
        assertEquals("FolderA\\Subfolder B", spec.toShareRelativePath("/FolderA/Subfolder B/"))

        val auth = SmbClientConfigFactory.buildAuthenticationContext(primaryCfg, shareName = "IPC$")
        assertEquals("", auth.domain)

        // 7. IPC$ must never be pooled in SmbSessionPool
        val pool = SmbSessionPool()
        try {
            runBlocking {
                pool.acquire(
                    spec = SmbEndpointSpec("192.168.47.182", 445, "IPC$", ""),
                    config = primaryCfg,
                    isLocalTier = true
                )
            }
            fail("Expected IllegalArgumentException when attempting to pool IPC$")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    // (c) UserFriendlyErrorMapper SMB diagnostics + remote-tab Retry / Edit Server card actions
    @Test
    fun `UserFriendlyErrorMapper maps SMB failures cleanly and remote error cards omit Choose Folder`() {
        val cases = listOf(
            R.string.error_smb_permission_denied to SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2MessageCommandCode.SMB2_CREATE,
                null
            ),
            R.string.error_smb_share_not_found to SMBApiException(
                NtStatus.STATUS_BAD_NETWORK_NAME.value,
                SMB2MessageCommandCode.SMB2_TREE_CONNECT,
                null
            ),
            R.string.error_smb_wrong_credentials to SMBApiException(
                NtStatus.STATUS_LOGON_FAILURE.value,
                SMB2MessageCommandCode.SMB2_SESSION_SETUP,
                null
            ),
            R.string.error_smb_path_not_found to SMBApiException(
                NtStatus.STATUS_OBJECT_NAME_INVALID.value,
                SMB2MessageCommandCode.SMB2_CREATE,
                null
            ),
            R.string.error_smb_security_negotiation to SMBRuntimeException(
                com.hierynomus.security.SecurityException("AES/CCM missing")
            ),
            R.string.error_smb_unreachable_wifi to SMBRuntimeException(
                ConnectException("Connection refused")
            )
        )
        for ((expectedRes, err) in cases) {
            val mapped = UserFriendlyErrorMapper.map(err)
            assertEquals(UiText.StringResource(expectedRes), mapped)
            val resolved = mapped.asString(testContext)
            assertTrue("Expected two sentences: $resolved", resolved.split('.').count { it.isNotBlank() } >= 2)
        }

        // Remote schemes never show local SAF Choose Folder button
        listOf(
            Triple("smb_primary", "smb://smb_primary/ShareA", ExplorerProviderType.SMB),
            Triple("sftp_primary", "sftp://sftp_primary/home", ExplorerProviderType.SFTP),
            Triple("ftps_primary", "ftps://ftps_primary/", ExplorerProviderType.FTPS),
            Triple("webdav_primary", "webdav://webdav_primary/files", ExplorerProviderType.WEBDAV),
            Triple(VirtualProtocolRoots.VIRTUAL_CLOUD, "cloud://", ExplorerProviderType.S3)
        ).forEach { (mountId, path, provider) ->
            val mount = ExplorerMount(mountId, "Remote", "", provider, "/", isGrantValid = true)
            val actions = resolveExplorerErrorCardActions(
                mountId = mountId,
                currentPath = path,
                mount = mount,
                errorMessage = UiText.StringResource(R.string.error_smb_permission_denied)
            )
            assertTrue(actions.isRemoteTab)
            assertTrue(actions.showRetry)
            assertTrue(actions.showEditServer)
            assertFalse(actions.showChooseSafFolder)
        }

        // Local SAF permission denial shows Choose Folder + Retry, never Edit Server
        val localMount = ExplorerMount("saf_1", "SD Card", "", ExplorerProviderType.SAF_TREE, "/", isGrantValid = false)
        val localActions = resolveExplorerErrorCardActions(
            mountId = "saf_1",
            currentPath = "/",
            mount = localMount,
            errorMessage = UiText.StringResource(R.string.error_saf_permission_denied)
        )
        assertFalse(localActions.isRemoteTab)
        assertTrue(localActions.showRetry)
        assertFalse(localActions.showEditServer)
        assertTrue(localActions.showChooseSafFolder)
    }

    // (d) Single-button Gallery Quick Settings dropdown state + "More Settings…" handoff
    @Test
    fun `Gallery quick settings dropdown state sort mappings filters and More Settings handoff work cleanly`() {
        var menu = GalleryQuickSettingsMenuState()
        assertFalse(menu.isQuickDropdownOpen)
        assertFalse(menu.isMoreSettingsSheetOpen)

        menu = menu.onTopBarSettingsButtonClicked()
        assertTrue(menu.isQuickDropdownOpen)
        assertFalse(menu.isMoreSettingsSheetOpen)

        menu = menu.onOpenMoreSettingsClicked()
        assertFalse(menu.isQuickDropdownOpen)
        assertTrue(menu.isMoreSettingsSheetOpen)

        menu = menu.onDismissMoreSettingsSheet()
        assertFalse(menu.isQuickDropdownOpen)
        assertFalse(menu.isMoreSettingsSheetOpen)

        assertEquals(GalleryQuickSortField.DATE_TAKEN to false, GalleryQuickSortField.fromSortOption(GallerySortOption.DATE_TAKEN_DESC))
        assertEquals(GallerySortOption.DATE_TAKEN_ASC, GalleryQuickSortField.toggleDirection(GallerySortOption.DATE_TAKEN_DESC))
        assertEquals(GallerySortOption.DATE_DESC, GalleryQuickSortField.toSortOption(GalleryQuickSortField.DATE_MODIFIED, ascending = false))
        assertEquals(GallerySortOption.NAME_ASC, GalleryQuickSortField.toSortOption(GalleryQuickSortField.NAME, ascending = true))
        assertEquals(GallerySortOption.SIZE_DESC, GalleryQuickSortField.toSortOption(GalleryQuickSortField.FILE_SIZE, ascending = false))
        assertEquals(GallerySortOption.RESOLUTION_ASC, GalleryQuickSortField.toSortOption(GalleryQuickSortField.RESOLUTION, ascending = true))

        assertEquals(
            listOf(
                GalleryMediaFilter.ALL,
                GalleryMediaFilter.PHOTOS,
                GalleryMediaFilter.VIDEOS,
                GalleryMediaFilter.RAW_DNG,
                GalleryMediaFilter.GIF_ANIMATED
            ),
            GALLERY_QUICK_MEDIA_FILTERS
        )
        assertEquals(1, GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS)
        assertEquals(5, GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS)
        assertEquals(1, GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS)
        assertEquals(8, GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS)
    }

    // (e) Zoomed viewer single-tap overlay toggle at 2.5x and 5.0x preserving (scale, panOffset)
    @Test
    fun `zoomed viewer single-tap toggles overlay at 2_5x and 5_0x while preserving scale and panOffset`() {
        val zoom25 = ViewerZoomPanState(scale = 2.5f, panOffset = Offset(180f, -95f))
        val (c1, s1, z1) = ViewerGestureEngine.toggleOverlayOnSingleTap(
            chromeVisible = true,
            slideshowActive = false,
            zoomPan = zoom25
        )
        assertFalse(c1)
        assertFalse(s1)
        assertEquals(zoom25, z1)

        val (c2, s2, z2) = ViewerGestureEngine.toggleOverlayOnSingleTap(
            chromeVisible = c1,
            slideshowActive = s1,
            zoomPan = z1
        )
        assertTrue(c2)
        assertFalse(s2)
        assertEquals(zoom25, z2)

        val zoom50 = ViewerZoomPanState(scale = 5.0f, panOffset = Offset(-420f, 310f))
        val (c3, s3, z3) = ViewerGestureEngine.toggleOverlayOnSingleTap(
            chromeVisible = false,
            slideshowActive = true,
            zoomPan = zoom50
        )
        assertTrue(c3)
        assertFalse(s3)
        assertEquals(zoom50, z3)

        // Stationary single-tap below touchSlop must NOT be consumed as pan while zoomed
        assertFalse(
            ViewerGestureEngine.shouldConsumeZoomedGestureEvent(
                pointerCount = 1,
                sawMultiTouch = false,
                scale = 2.5f,
                panSlopExceeded = ViewerGestureEngine.hasExceededPanTouchSlop(displacementPx = 6f, touchSlopPx = 18f)
            )
        )
        assertTrue(
            ViewerGestureEngine.shouldConsumeZoomedGestureEvent(
                pointerCount = 1,
                sawMultiTouch = false,
                scale = 5.0f,
                panSlopExceeded = ViewerGestureEngine.hasExceededPanTouchSlop(displacementPx = 24f, touchSlopPx = 18f)
            )
        )

        // Video controls 3s auto-hide pauses while any overflow menu is open or while scrubbing
        assertFalse(
            VideoControlsAutoHidePolicy.shouldRunAutoHideCountdown(
                isVideo = true,
                chromeVisible = true,
                autoHideSeconds = 3,
                isPlaying = true,
                isEnded = false,
                isScrubbingSeekbar = false,
                isAnySheetOrDialogOpen = false,
                isAccessibilityTouchExplorationEnabled = false,
                isAnyMenuOpen = true
            )
        )
        assertFalse(
            VideoControlsAutoHidePolicy.shouldRunAutoHideCountdown(
                isVideo = true,
                chromeVisible = true,
                autoHideSeconds = 3,
                isPlaying = true,
                isEnded = false,
                isScrubbingSeekbar = true,
                isAnySheetOrDialogOpen = false,
                isAccessibilityTouchExplorationEnabled = false,
                isAnyMenuOpen = false
            )
        )
        assertTrue(
            VideoControlsAutoHidePolicy.shouldRunAutoHideCountdown(
                isVideo = true,
                chromeVisible = true,
                autoHideSeconds = 3,
                isPlaying = true,
                isEnded = false,
                isScrubbingSeekbar = false,
                isAnySheetOrDialogOpen = false,
                isAccessibilityTouchExplorationEnabled = false,
                isAnyMenuOpen = false
            )
        )
    }

    private fun buildRawShareEnumStub(entries: List<Triple<String, Int, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        writeIntLE(out, 1) // Level = 1
        writeIntLE(out, 1) // SwitchIs = 1
        writeIntLE(out, 0x00020004)
        writeIntLE(out, entries.size)
        writeIntLE(out, 0x00020008)
        writeIntLE(out, entries.size)
        entries.forEachIndexed { idx, (_, type, _) ->
            writeIntLE(out, 0x00021000 + idx * 8)
            writeIntLE(out, type)
            writeIntLE(out, 0x00021004 + idx * 8)
        }
        entries.forEach { (name, _, remark) ->
            writeNdrRawString(out, name)
            writeNdrRawString(out, remark)
        }
        writeIntLE(out, entries.size)
        writeIntLE(out, 0)
        writeIntLE(out, 0)
        return out.toByteArray()
    }

    private fun wrapRpcResponse(stub: ByteArray): ByteArray {
        val total = 24 + stub.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(5); buf.put(0); buf.put(2); buf.put(0x03)
        buf.put(0x10); buf.put(0); buf.put(0); buf.put(0)
        buf.putShort(total.toShort()); buf.putShort(0); buf.putInt(2)
        buf.putInt(stub.size); buf.putShort(0); buf.put(0); buf.put(0)
        buf.put(stub)
        return buf.array()
    }

    private fun writeNdrRawString(out: ByteArrayOutputStream, text: String) {
        val rem = out.size() % 4
        if (rem != 0) repeat(4 - rem) { out.write(0) }
        val bytes = text.toByteArray(StandardCharsets.UTF_16LE)
        val chars = bytes.size / 2
        writeIntLE(out, chars)
        writeIntLE(out, 0)
        writeIntLE(out, chars)
        out.write(bytes)
        val rem2 = out.size() % 4
        if (rem2 != 0) repeat(4 - rem2) { out.write(0) }
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun buildNetBiosNameQueryResponse(txId: Int, ipv4: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x85); out.write(0x00) // Response, AA, RCODE=0
        out.write(0x00); out.write(0x00) // QDCOUNT=0
        out.write(0x00); out.write(0x01) // ANCOUNT=1
        out.write(0x00); out.write(0x00) // NSCOUNT=0
        out.write(0x00); out.write(0x00) // ARCOUNT=0
        // Answer name (single root label for synthetic test)
        out.write(0x00)
        out.write(0x00); out.write(0x20) // TYPE = NB
        out.write(0x00); out.write(0x01) // CLASS = IN
        out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x3C) // TTL=60
        out.write(0x00); out.write(0x06) // RDLENGTH=6
        out.write(0x00); out.write(0x00) // NB_FLAGS
        out.write(ipv4)
        return out.toByteArray()
    }
}
