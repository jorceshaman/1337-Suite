package com.danielsapps.suite1337

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.ai.enhancer.SafeWeightAndMnnReaders
import com.danielsapps.suite1337.core.ai.enhancer.UnsafeModelFormatException
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.ai.privacy.ExifByteSanitizer
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.core.explorer.archive.ZipSlipSecurityException
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.LanAuthMatcher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.Principal
import java.security.PublicKey
import java.security.SignatureException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecurityAndPrivacyAuditRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `SensitiveErrorSanitizer scrubs Bearer tokens, URL creds, query secrets, JSON tokens, and IPv4 endpoints`() {
        val raw = "POST https://user:superpass@192.168.1.77:8443/api/upload?api_key=SECRET123&X-Amz-Signature=deadbeef " +
            "Authorization: Bearer eyJhbGciOi.payload.sig " +
            """body={"access_token":"tok_abc","password":"pw123"}"""

        val cleaned = SensitiveErrorSanitizer.sanitizeMessage(raw).orEmpty()
        assertFalse(cleaned.contains("superpass"))
        assertFalse(cleaned.contains("SECRET123"))
        assertFalse(cleaned.contains("deadbeef"))
        assertFalse(cleaned.contains("eyJhbGciOi"))
        assertFalse(cleaned.contains("tok_abc"))
        assertFalse(cleaned.contains("pw123"))
        assertFalse(cleaned.contains("192.168.1.77"))
        assertTrue(cleaned.contains("[redacted]"))
    }

    @Test
    fun `CloudAiPrivacyGuard blocks ancestor nomedia folders, hidden buckets, BYOK disabled, and unknown image containers`() {
        val root = tempFolder.newFolder("gallery_root")
        File(root, ".nomedia").writeText("")
        val nestedDir = File(root, "trips/day1").apply { mkdirs() }
        val photoInAncestorNomedia = File(nestedDir, "IMG_0001.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val normalDir = tempFolder.newFolder("normal_album")
        val cleanPhoto = File(normalDir, "IMG_0002.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        var policy = CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = false)
        var vaultGranted = true
        val guard = CloudAiPrivacyGuard(
            policyProvider = { policy },
            isVaultAccessGrantedProvider = { vaultGranted }
        )

        assertFalse(guard.isProtectedMediaLocation(cleanPhoto.absolutePath))
        assertTrue(guard.isProtectedMediaLocation(photoInAncestorNomedia.absolutePath))
        val nomediaDecision = guard.evaluateTarget(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = photoInAncestorNomedia.absolutePath,
            isBatchOrAutoUpload = true
        )
        assertTrue(nomediaDecision is CloudPrivacyDecision.Blocked)
        assertTrue((nomediaDecision as CloudPrivacyDecision.Blocked).isProtectedPath)

        // Vault lock blocks single-session override path too.
        vaultGranted = false
        val vaultDecision = guard.evaluateTarget(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            localPathOrUri = "/storage/emulated/0/DCIM/Camera/IMG.jpg",
            bucketId = "bucket_locked",
            protectedBucketIds = setOf("bucket_locked")
        )
        assertTrue(vaultDecision is CloudPrivacyDecision.Blocked)
        assertTrue((vaultDecision as CloudPrivacyDecision.Blocked).requiresUnlock)

        // BYOK off blocks external cloud, while Tier-1 self-hosted LAN remains allowed.
        policy = CloudByokPolicySnapshot(allowByokCloudAi = false, hardBlockCloudAi = false)
        val cloudDisabled = guard.evaluateServicePolicy(
            serviceId = RemoteServiceId.GEMINI_CLOUD,
            config = RemoteServiceConfig(RemoteServiceId.GEMINI_CLOUD, isEnabled = true, apiKeyOrToken = "k")
        )
        assertTrue(cloudDisabled is CloudPrivacyDecision.Blocked)

        val tier1LanAllowed = guard.evaluateServicePolicy(
            serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
            config = RemoteServiceConfig(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.55:11434/v1"
            ),
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
            resolvedUrl = "http://192.168.1.55:11434/v1"
        )
        assertEquals(CloudPrivacyDecision.Allowed, tier1LanAllowed)

        // Prompt sanitizer strips file paths and GPS coordinates (both labeled and bare pairs) for external endpoints.
        val scrubbedPrompt = guard.sanitizePromptTextForCloud(
            rawText = "Analyze /storage/emulated/0/DCIM/secret.jpg at lat=37.774929 near 37.774929, -122.419416",
            serviceId = RemoteServiceId.GEMINI_CLOUD
        )
        assertFalse(scrubbedPrompt.contains("/storage/emulated/0"))
        assertFalse(scrubbedPrompt.contains("37.774929"))
        assertFalse(scrubbedPrompt.contains("-122.419416"))

        // Unknown raw container bytes must never bypass EXIF stripping silently.
        assertThrows(SecurityException::class.java) {
            guard.sanitizeEncodedBytesInMemory(
                rawBytes = "NOT_AN_IMAGE_CONTAINER_WITH_RAW_BYTES".toByteArray(),
                mimeType = "application/octet-stream"
            )
        }
    }

    @Test
    fun `ArchiveSecurityValidator blocks Zip-Slip traversal, drive paths, absolute paths, and null bytes`() {
        val destDir = tempFolder.newFolder("extract_root")
        listOf(
            "../../etc/passwd",
            "..\\..\\Windows\\System32\\cmd.exe",
            "subdir/../../../escape.txt",
            "/abs/root.txt",
            "C:\\Users\\evil.txt",
            "normal\u0000.jpg"
        ).forEach { malicious ->
            assertThrows(ZipSlipSecurityException::class.java) {
                ArchiveSecurityValidator.resolveSafeLocalTarget(destDir, malicious)
            }
        }

        val safe = ArchiveSecurityValidator.resolveSafeLocalTarget(destDir, "nested/album/photo.jpg")
        assertTrue(safe.canonicalPath.startsWith(destDir.canonicalPath))
    }

    @Test
    fun `SafeWeightAndMnnReaders blocks legacy raw pickle, malicious pickle opcodes, and oversized tensors`() {
        val rawPickleFile = tempFolder.newFile("legacy.pt").apply {
            writeBytes(byteArrayOf(0x80.toByte(), 0x02, 'c'.code.toByte()))
        }
        assertThrows(UnsafeModelFormatException::class.java) {
            SafeWeightAndMnnReaders.readPyTorchZipArchive(rawPickleFile)
        }

        // ZIP-packaged checkpoint containing GLOBAL opcode (`cposix\nsystem\n`) in data.pkl
        val maliciousZip = tempFolder.newFile("malicious_zip.pt")
        ZipOutputStream(maliciousZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("archive/data.pkl"))
            // Protocol 2 + GLOBAL 'posix\nsystem\n' + SHORT_BINUNICODE 'id' + TUPLE1 + REDUCE + STOP
            val pkl = ByteArrayOutputStream().apply {
                write(0x80)
                write(0x02)
                write("cposix\nsystem\n".toByteArray(Charsets.US_ASCII))
                write(0x8C)
                write(2)
                write("id".toByteArray(Charsets.US_ASCII))
                write(0x85) // TUPLE1
                write('R'.code) // REDUCE
                write('.'.code) // STOP
            }.toByteArray()
            zos.write(pkl)
            zos.closeEntry()
        }
        assertThrows(SecurityException::class.java) {
            SafeWeightAndMnnReaders.readPyTorchZipArchive(maliciousZip)
        }

        // Oversized safetensors header length (> 16 MiB)
        val badSafetensors = tempFolder.newFile("huge_hdr.safetensors")
        val hdrLen = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(64L * 1024L * 1024L)
            .array()
        badSafetensors.writeBytes(hdrLen + ByteArray(32))
        assertThrows(Exception::class.java) {
            SafeWeightAndMnnReaders.readSafetensors(badSafetensors)
        }

        // Integer overflow / excessive tensor element counts must be rejected safely.
        assertThrows(UnsafeModelFormatException::class.java) {
            SafeWeightAndMnnReaders.checkedTensorElementCount(longArrayOf(100_000L, 100_000L), "boom")
        }
    }

    @Test
    fun `LanAuthMatcher and ScopedHostFileSystem enforce credential equality and root jail isolation`() {
        assertTrue(LanAuthMatcher.verifyCredentials("admin", "s3cr3t", "admin", "s3cr3t"))
        assertFalse(LanAuthMatcher.verifyCredentials("admin", "s3cr3t", "admin", "wrong"))
        assertFalse(LanAuthMatcher.verifyCredentials("admin", "s3cr3t", "other", "s3cr3t"))

        val privateRoot = tempFolder.newFolder("app_private")
        assertThrows(IllegalArgumentException::class.java) {
            ScopedHostFileSystem(
                rootDirectory = privateRoot,
                readOnly = false,
                disallowedPrivateRoots = listOf(privateRoot)
            )
        }

        val shareRoot = tempFolder.newFolder("public_share")
        File(shareRoot, "hello.txt").writeText("hi")
        val hiddenDir = File(shareRoot, ".secret").apply { mkdirs() }
        File(hiddenDir, "key.txt").writeText("hidden")

        val fs = ScopedHostFileSystem(
            rootDirectory = shareRoot,
            readOnly = false,
            disallowedPrivateRoots = listOf(privateRoot)
        )
        val entries = fs.listDirectory("/")
        assertEquals(listOf("hello.txt"), entries.map { it.name })
        assertNotNull(fs.stat("/hello.txt"))
        assertThrows(IllegalArgumentException::class.java) {
            fs.stat("/../../etc/passwd")
        }
        assertEquals(null, fs.stat("/.secret/key.txt"))
    }

    @Test
    fun `SEC-Minor-3 SensitiveErrorSanitizer redacts query secrets at start of string`() {
        val cleaned = SensitiveErrorSanitizer.sanitizeMessage("access_token=topsecret_abc&other=ok&api_key=key99").orEmpty()
        assertFalse(cleaned.contains("topsecret_abc"))
        assertFalse(cleaned.contains("key99"))
        assertTrue(cleaned.startsWith("access_token=[redacted]"))
        assertTrue(cleaned.contains("api_key=[redacted]"))
    }

    @Test
    fun `SEC-10 default CloudAiPrivacyGuard fails closed and stripJpegSegments truncates trailing post-EOI payload`() {
        val defaultGuard = CloudAiPrivacyGuard()
        assertFalse(defaultGuard.currentPolicy().allowByokCloudAi)
        assertTrue(
            defaultGuard.evaluateServicePolicy(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                resolvedUrl = "https://generativelanguage.googleapis.com"
            ) is CloudPrivacyDecision.Blocked
        )
        assertTrue(
            defaultGuard.evaluateServicePolicy(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                resolvedUrl = "https://api.openai.com/v1"
            ) is CloudPrivacyDecision.Blocked
        )
        assertEquals(
            CloudPrivacyDecision.Allowed,
            defaultGuard.evaluateServicePolicy(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                resolvedUrl = "http://192.168.1.50:11434"
            )
        )

        // Baseline JPEG with APP1 EXIF + SOS + EOI + trailing Motion-Photo trailer after EOI
        val baselineJpeg = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
            write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x00, 0x06, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte())) // APP1
            write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x02)) // SOS
            write(byteArrayOf(0x11, 0xFF.toByte(), 0x00, 0x22)) // stuffed 0xFF 0x00 inside entropy
            write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
            write("POST_EOI_MOTION_PHOTO_TRAILER".toByteArray(Charsets.US_ASCII))
        }.toByteArray()

        val stripped = ExifByteSanitizer.stripMetadataInMemory(baselineJpeg, "image/jpeg")
        val outStr = String(stripped.bytes, Charsets.US_ASCII)
        assertFalse(outStr.contains("Exif"))
        assertFalse(outStr.contains("POST_EOI_MOTION_PHOTO_TRAILER"))
        assertTrue(stripped.bytes.size >= 4)
        assertEquals(0xFF, stripped.bytes[stripped.bytes.size - 2].toInt() and 0xFF)
        assertEquals(0xD9, stripped.bytes[stripped.bytes.size - 1].toInt() and 0xFF)
        assertArrayEquals(
            byteArrayOf(
                0xFF.toByte(), 0xD8.toByte(),
                0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x02,
                0x11, 0xFF.toByte(), 0x00, 0x22,
                0xFF.toByte(), 0xD9.toByte()
            ),
            stripped.bytes
        )
    }

    @Test
    fun `SEC-9 RemoteTlsPinning rejects unverified attacker leaf chained before pinned intermediate`() {
        val rootKey = object : PublicKey {
            override fun getAlgorithm() = "RSA"
            override fun getFormat() = "X.509"
            override fun getEncoded() = byteArrayOf(1, 2, 3, 4)
        }
        val leafKey = object : PublicKey {
            override fun getAlgorithm() = "RSA"
            override fun getFormat() = "X.509"
            override fun getEncoded() = byteArrayOf(5, 6, 7, 8)
        }

        fun fakeCert(encodedBytes: ByteArray, key: PublicKey, verifier: (PublicKey) -> Unit): X509Certificate {
            return object : X509Certificate() {
                override fun checkValidity() = Unit
                override fun checkValidity(date: Date?) = Unit
                override fun getVersion() = 3
                override fun getSerialNumber(): BigInteger = BigInteger.ONE
                override fun getIssuerDN(): Principal = Principal { "CN=Test" }
                override fun getSubjectDN(): Principal = Principal { "CN=Test" }
                override fun getNotBefore() = Date(0L)
                override fun getNotAfter() = Date(Long.MAX_VALUE)
                override fun getTBSCertificate() = encodedBytes
                override fun getSignature() = encodedBytes
                override fun getSigAlgName() = "SHA256withRSA"
                override fun getSigAlgOID() = "1.2.840.113549.1.1.11"
                override fun getSigAlgParams(): ByteArray? = null
                override fun getIssuerUniqueID(): BooleanArray? = null
                override fun getSubjectUniqueID(): BooleanArray? = null
                override fun getKeyUsage(): BooleanArray? = null
                override fun getBasicConstraints() = -1
                override fun getEncoded() = encodedBytes
                override fun verify(key: PublicKey) = verifier(key)
                override fun verify(key: PublicKey, sigProvider: String?) = verifier(key)
                override fun toString() = "FakeCert"
                override fun getPublicKey() = key
                override fun hasUnsupportedCriticalExtension() = false
                override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
                override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
                override fun getExtensionValue(oid: String?): ByteArray? = null
            }
        }

        val pinnedRoot = fakeCert("PINNED_ROOT_CERT".toByteArray(), rootKey) { }
        val pinnedRootHex = RemoteTlsPinning.computeCertSha256ColonHex(pinnedRoot)
        val tm = RemoteTlsPinning.createTrustManager(pinnedFingerprint = pinnedRootHex)

        val attackerLeaf = fakeCert("ATTACKER_LEAF".toByteArray(), leafKey) {
            throw SignatureException("Signature invalid")
        }
        val legitimateLeaf = fakeCert("LEGIT_LEAF".toByteArray(), leafKey) { k ->
            if (k != rootKey) throw SignatureException("Wrong signer")
        }

        // Attacker leaf + pinned cert appended MUST FAIL
        assertThrows(CertificateException::class.java) {
            tm.checkServerTrusted(arrayOf(attackerLeaf, pinnedRoot), "RSA")
        }

        // Validly signed leaf chaining to pinned root MUST SUCCEED
        tm.checkServerTrusted(arrayOf(legitimateLeaf, pinnedRoot), "RSA")

        // Direct leaf pin match MUST SUCCEED
        tm.checkServerTrusted(arrayOf(pinnedRoot), "RSA")
    }

    @Test
    fun `SensitiveErrorSanitizer redacts ListenBrainz, Paperless, Nextcloud, ABS, Navidrome, and Cryptomator secrets without hiding normal prose`() {
        val raw = "Authorization: Token lb_secret_token_99 " +
            "Authorization: Bearer abc.def.ghi " +
            """payload={"appPassword":"nc-app-pw","token":"abs-tok","masterKey":"cm-master"} """ +
            "query appPassword=qp_secret&t=sub_tok&s=sub_salt&p=enc:deadbeef " +
            "key=qp_key header nds_a1b2c3d4e5f6 Status: Token expired"

        val cleaned = SensitiveErrorSanitizer.sanitizeMessage(raw, maxLen = 500).orEmpty()
        assertFalse(cleaned.contains("lb_secret_token_99"))
        assertFalse(cleaned.contains("abc.def.ghi"))
        assertFalse(cleaned.contains("nc-app-pw"))
        assertFalse(cleaned.contains("abs-tok"))
        assertFalse(cleaned.contains("cm-master"))
        assertFalse(cleaned.contains("qp_secret"))
        assertFalse(cleaned.contains("sub_tok"))
        assertFalse(cleaned.contains("sub_salt"))
        assertFalse(cleaned.contains("deadbeef"))
        assertFalse(cleaned.contains("qp_key"))
        assertFalse(cleaned.contains("nds_a1b2c3d4e5f6"))
        assertTrue(cleaned.contains("Authorization: Token [redacted]"))
        assertTrue(cleaned.contains("nds_[redacted]"))
        assertTrue(cleaned.contains("Token expired"))
    }

    @Test
    fun `proguard-rules and keepRules are byte-identical and retain all R8-sensitive components`() {
        val proguardFile = listOf(File("app/proguard-rules.pro"), File("proguard-rules.pro"))
            .first { it.isFile }
        val keepRulesFile = listOf(File("app/src/main/keepRules/rules.keep"), File("src/main/keepRules/rules.keep"))
            .first { it.isFile }

        val proguardText = proguardFile.readText(Charsets.UTF_8)
        val keepRulesText = keepRulesFile.readText(Charsets.UTF_8)
        assertEquals(proguardText, keepRulesText)

        val requiredRules = listOf(
            "androidx.glance.appwidget.GlanceAppWidget",
            "androidx.glance.appwidget.GlanceAppWidgetReceiver",
            "androidx.glance.appwidget.action.ActionCallback",
            "com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService",
            "com.danielsapps.suite1337.core.explorer.provider.SuiteDocumentsProvider",
            "android.service.quicksettings.TileService",
            "-keep class org.bouncycastle.** { *; }",
            "-keep interface org.bouncycastle.** { *; }",
            "-dontwarn org.bouncycastle.**",
            "-dontwarn javax.naming.**",
            "org.bouncycastle.crypto.generators.SCrypt",
            "org.bouncycastle.crypto.engines.AESWrapEngine",
            "org.bouncycastle.crypto.macs.CMac",
            "@kotlinx.serialization.Serializable",
            "com.danielsapps.suite1337.core.remote.navidrome.**",
            "com.danielsapps.suite1337.core.remote.nextcloud.**",
            "com.danielsapps.suite1337.core.remote.jellyfin.**",
            "com.danielsapps.suite1337.core.remote.audiobookshelf.**",
            "com.danielsapps.suite1337.core.remote.localsend.**",
            "com.danielsapps.suite1337.core.remote.documents.**",
            "com.danielsapps.suite1337.core.music.stats.**",
            "com.danielsapps.suite1337.core.ai.remote.**",
            "com.danielsapps.suite1337.core.explorer.crypto.**",
            "com.danielsapps.suite1337.core.music.tags.**"
        )
        requiredRules.forEach { token ->
            assertTrue("Missing keep rule token: $token", proguardText.contains(token))
        }
    }

    @Test
    fun `process-death queue restoration preserves track cursor, offset, flags, and locks hidden tracks`() {
        val uri1 = "file:///storage/emulated/0/Music/one.flac"
        val uri2 = "file:///storage/emulated/0/Music/two.mp3"
        val record = com.danielsapps.suite1337.core.player.PlaylistRecord(
            playlistId = "pl_1",
            name = "Late Night",
            sourceFolderId = "bucket_music",
            orderedTrackUris = listOf(uri1, uri2),
            shuffledTrackUris = listOf(uri2, uri1),
            isShuffled = true,
            currentTrackIndex = 1,
            currentPositionMs = 42_500L,
            repeatMode = "ONE",
            isActiveQueue = true
        )
        val item1 = com.danielsapps.suite1337.core.gallery.GalleryMediaItem(
            id = uri1,
            mediaStoreId = null,
            uri = TestUriSupport.create(uri1),
            displayName = "one.flac",
            mimeType = "audio/flac",
            extension = "flac",
            sizeBytes = 100L,
            width = 0,
            height = 0,
            durationMs = 180_000L,
            dateModifiedSec = 0L,
            dateTakenMs = 0L,
            bucketId = "bucket_music",
            bucketName = "Music",
            relativePath = "Music/",
            isVideo = false,
            mediaFamily = com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
        )
        val item2 = item1.copy(
            id = uri2,
            uri = TestUriSupport.create(uri2),
            displayName = "two.mp3",
            mimeType = "audio/mpeg",
            extension = "mp3"
        )

        val restored = com.danielsapps.suite1337.core.player.FolderAudioSessionController.buildRestoredSessionState(
            current = com.danielsapps.suite1337.core.player.FolderAudioSessionState(),
            record = record,
            resolved = listOf(item1, item2),
            uriOf = { it.id }
        )
        assertNotNull(restored)
        assertFalse(restored!!.isPlaying)
        assertTrue(restored.hasActiveSession)
        assertTrue(restored.shuffleEnabled)
        assertEquals("ONE", restored.repeatMode)
        assertEquals(1, restored.currentIndex)
        assertEquals(uri1, restored.currentTrack?.id)
        assertEquals(42_500L, restored.positionMs)

        val widgetPublic = com.danielsapps.suite1337.ui.widgets.SuiteMusicGlanceWidget.buildRestoredSnapshotFromQueue(
            activeQueue = record,
            dbRow = com.danielsapps.suite1337.data.local.MusicTrackEntity(
                trackUri = uri1,
                title = "Track One",
                artist = "Artist A",
                albumArtist = "Artist A",
                album = "Album B",
                isHiddenNomedia = false
            ),
            allowHidden = false,
            favoriteUris = setOf(uri1)
        )
        assertTrue(widgetPublic.hasActiveTrack)
        assertFalse(widgetPublic.isPrivateTrackLocked)
        assertFalse(widgetPublic.isPlaying)
        assertTrue(widgetPublic.isFavorite)
        assertEquals("Track One", widgetPublic.title)
        assertEquals(1, widgetPublic.currentQueueIndex)
        assertEquals(listOf("two", "one"), widgetPublic.queueTitles)

        val widgetLocked = com.danielsapps.suite1337.ui.widgets.SuiteMusicGlanceWidget.buildRestoredSnapshotFromQueue(
            activeQueue = record,
            dbRow = com.danielsapps.suite1337.data.local.MusicTrackEntity(
                trackUri = uri1,
                title = "Secret",
                artist = "Hidden",
                albumArtist = "Hidden",
                album = "Vault",
                isHiddenNomedia = true
            ),
            allowHidden = false,
            favoriteUris = emptySet()
        )
        assertTrue(widgetLocked.hasActiveTrack)
        assertTrue(widgetLocked.isPrivateTrackLocked)
        assertEquals("", widgetLocked.title)
    }

    @Test
    fun noDeprecatedSheetStateSliderOrWorkerCoroutineContextRemainInMainSources() {
        val mainRoot = File("app/src/main/java/com/danielsapps/suite1337")
            .takeIf { it.isDirectory }
            ?: File("src/main/java/com/danielsapps/suite1337")
        assertTrue("Expected main source root at ${mainRoot.path}", mainRoot.isDirectory)

        val sliderImportRegex = Regex("""import\s+androidx\.compose\.material3\.(Range)?Slider[\r\n]""")
        val workerContextRegex = Regex("""(?<!current)coroutineContext\s*\[\s*Job\s*]""")
        val violations = mutableListOf<String>()

        mainRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                if (text.contains("rememberModalBottomSheetState")) {
                    violations += "${file.path}: contains rememberModalBottomSheetState"
                }
                if (file.name != "SuiteToggleControls.kt" && sliderImportRegex.containsMatchIn(text)) {
                    violations += "${file.path}: imports deprecated Material 3 Slider/RangeSlider directly"
                }
                val normalizedPath = file.invariantSeparatorsPath
                if (normalizedPath.contains("/core/worker/") && workerContextRegex.containsMatchIn(text)) {
                    violations += "${file.path}: references deprecated CoroutineWorker.coroutineContext[Job]"
                }
            }

        assertTrue(
            "Found deprecated API usages:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }
}
