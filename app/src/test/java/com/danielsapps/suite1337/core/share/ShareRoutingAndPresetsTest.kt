package com.danielsapps.suite1337.core.share

import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Test

/** Incoming-share routing/sanitising plus platform share-preset limits (merged to cut per-class fork overhead). */
class ShareRoutingAndPresetsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `NAV-5 sanitizeIncomingDisplayName and sanitizeExtension strip path traversal and control chars`() {
        assertEquals("____etc_passwd", IncomingShareRouter.sanitizeIncomingDisplayName("../../etc/passwd"))
        assertEquals("____secret.jpg", IncomingShareRouter.sanitizeIncomingDisplayName("..\\..\\secret.jpg"))
        assertEquals("clean_file.png", IncomingShareRouter.sanitizeIncomingDisplayName("clean\u0000_file\n.png"))
        assertEquals("shared_file", IncomingShareRouter.sanitizeIncomingDisplayName(".."))
        assertEquals("shared_file", IncomingShareRouter.sanitizeIncomingDisplayName("."))
        assertEquals("shared_file", IncomingShareRouter.sanitizeIncomingDisplayName("   "))

        val display = IncomingShareRouter.sanitizeIncomingDisplayName("../nested\\../../photo.jpg")
        assertFalse(display.contains('/'))
        assertFalse(display.contains('\\'))
        assertFalse(display.contains(".."))

        assertEquals("sqlite3", IncomingShareRouter.sanitizeExtension(".sqlite3"))
        assertEquals("safetensors", IncomingShareRouter.sanitizeExtension("safetensors"))
        assertEquals("properties", IncomingShareRouter.sanitizeExtension("properties"))
        assertEquals("", IncomingShareRouter.sanitizeExtension("db/../../evil"))
        assertEquals("", IncomingShareRouter.sanitizeExtension("toolongextensionname"))
        assertEquals("", IncomingShareRouter.sanitizeExtension("png\u0000"))

        val (kind, ext, _) = IncomingShareRouter.classifyPayload(
            fileName = "../../attack.safetensors",
            mimeType = null,
            headerBytes = null
        )
        assertEquals(IncomingPayloadKind.CUSTOM_AI_WEIGHTS, kind)
        assertEquals("safetensors", ext)
    }

    @Test
    fun `SEC-7 NAV-4 isPrivateAppFilePath blocks private app roots and allows incoming staging or external files`() {
        val dataRoot = tempFolder.newFolder("app_data")
        val filesDir = File(dataRoot, "files").apply { mkdirs() }
        val dbDir = File(dataRoot, "databases").apply { mkdirs() }
        val cacheDir = File(dataRoot, "cache").apply { mkdirs() }
        val smartShareDir = File(cacheDir, "smart_share").apply { mkdirs() }
        val incomingStagingDir = File(cacheDir, "incoming_share").apply { mkdirs() }
        val externalDir = tempFolder.newFolder("external_dcim")

        val vaultFile = File(filesDir, "datastore/remote_server_vault.preferences_pb").apply {
            parentFile?.mkdirs()
            writeText("secret")
        }
        val dbFile = File(dbDir, "video_editor_offline_gallery.db").apply { writeText("db") }
        val traversalIntoDb = File(incomingStagingDir, "../cache/../databases/video_editor_offline_gallery.db")
        val smartShareFile = File(smartShareDir, "share_1.jpg").apply { writeText("tmp") }
        val validStagedFile = File(incomingStagingDir, "incoming_1.jpg").apply { writeText("ok") }
        val validExternalFile = File(externalDir, "IMG_1001.jpg").apply { writeText("ok") }

        val blockedRoots = listOf(dataRoot, filesDir, dbDir, cacheDir)

        assertTrue(IncomingShareRouter.isPrivateAppFilePath(vaultFile, incomingStagingDir, blockedRoots))
        assertTrue(IncomingShareRouter.isPrivateAppFilePath(dbFile, incomingStagingDir, blockedRoots))
        assertTrue(IncomingShareRouter.isPrivateAppFilePath(traversalIntoDb, incomingStagingDir, blockedRoots))
        assertTrue(IncomingShareRouter.isPrivateAppFilePath(smartShareFile, incomingStagingDir, blockedRoots))

        assertFalse(IncomingShareRouter.isPrivateAppFilePath(validStagedFile, incomingStagingDir, blockedRoots))
        assertFalse(IncomingShareRouter.isPrivateAppFilePath(validExternalFile, incomingStagingDir, blockedRoots))
    }

    // ---- SharePlatformPreset ----


    private val mb = 1024L * 1024L
    private val gb = 1024L * mb

    @Test
    fun allPresetsHaveUniqueIdsAndLookupFallsBackToNoneCustom() {
        val ids = SharePlatformPreset.allPresets.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertFalse(SharePlatformPreset.shareablePresets.any { it.id == SharePlatformPreset.NONE_CUSTOM.id })
        assertEquals(SharePlatformPreset.allPresets.size - 1, SharePlatformPreset.shareablePresets.size)

        assertEquals(SharePlatformPreset.DISCORD_FREE, SharePlatformPreset.findById("discord_free"))
        assertEquals(SharePlatformPreset.NONE_CUSTOM, SharePlatformPreset.findById("non_existent_id"))
        assertEquals(SharePlatformPreset.NONE_CUSTOM, SharePlatformPreset.findById(null))
    }

    @Test
    fun whatsappSupportsStandard64MbAndSafe16MbFallback() {
        val wa = SharePlatformPreset.WHATSAPP_CHAT
        assertEquals(64L * mb, wa.maxBytesFor(ShareMediaKind.VIDEO, useSafeLimit = false))
        assertEquals(16L * mb, wa.maxBytesFor(ShareMediaKind.VIDEO, useSafeLimit = true))
        assertEquals(16L * mb, wa.maxBytesFor(ShareMediaKind.IMAGE))
        assertNull(wa.maxDurationMs)

        val status = SharePlatformPreset.WHATSAPP_STATUS
        assertEquals(90_000L, status.maxDurationMs)
        assertEquals(AspectRatioPreset.RATIO_9_16, status.preferredAspectRatio)
    }

    @Test
    fun xTwitterEnforcesDistinctVideoImageGifLimitsAnd140sDuration() {
        val x = SharePlatformPreset.X_TWITTER_FREE
        assertEquals(512L * mb, x.maxBytesFor(ShareMediaKind.VIDEO))
        assertEquals(5L * mb, x.maxBytesFor(ShareMediaKind.IMAGE))
        assertEquals(15L * mb, x.maxBytesFor(ShareMediaKind.GIF))
        assertEquals(140_000L, x.maxDurationMs)
        assertTrue(x.summaryParts(ShareMediaKind.VIDEO).contains(UiText.StringResource(R.string.share_limit_min_sec_max, 2L, 20L)))
    }

    @Test
    fun socialPresetsDefineExpectedAspectRatiosDurationsAndSizeCaps() {
        assertEquals(20L * mb, SharePlatformPreset.DISCORD_FREE.maxBytesFor(ShareMediaKind.VIDEO))
        assertEquals(50L * mb, SharePlatformPreset.DISCORD_NITRO_BASIC.maxBytesFor(ShareMediaKind.VIDEO))
        assertEquals(25L * mb, SharePlatformPreset.GMAIL.maxBytesFor(ShareMediaKind.VIDEO))
        assertEquals(72L * mb, SharePlatformPreset.TIKTOK.maxBytesFor(ShareMediaKind.VIDEO))
        assertEquals(10L * 60_000L, SharePlatformPreset.TIKTOK.maxDurationMs)
        assertEquals(AspectRatioPreset.RATIO_9_16, SharePlatformPreset.TIKTOK.preferredAspectRatio)

        assertEquals(60_000L, SharePlatformPreset.INSTAGRAM_STORIES.maxDurationMs)
        assertEquals(AspectRatioPreset.RATIO_9_16, SharePlatformPreset.INSTAGRAM_STORIES.preferredAspectRatio)
        assertEquals(AspectRatioPreset.RATIO_4_5, SharePlatformPreset.INSTAGRAM_FEED.preferredAspectRatio)
        assertEquals(3L * 60_000L, SharePlatformPreset.YOUTUBE_SHORTS.maxDurationMs)
        assertEquals(2L * gb, SharePlatformPreset.TELEGRAM.maxBytesFor(ShareMediaKind.VIDEO))
    }
}
