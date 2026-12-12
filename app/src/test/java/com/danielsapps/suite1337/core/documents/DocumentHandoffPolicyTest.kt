package com.danielsapps.suite1337.core.documents

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Visibility + routing rules for the Gallery / Media Viewer "Archive to Paperless-ngx" and
 * "Scan as document" handoffs.
 */
class DocumentHandoffPolicyTest {

    private val visibleSettings = AppSettings(showAllFeatures = false)

    private fun paperless(
        enabled: Boolean = true,
        url: String = "http://192.168.1.20:8000",
        token: String = "tok-123"
    ) = RemoteServiceConfig(
        serviceId = RemoteServiceId.PAPERLESS_NGX,
        isEnabled = enabled,
        tier1LocalUrl = url,
        apiKeyOrToken = token
    )

    // --- Paperless availability ---------------------------------------------------------------------

    @Test
    fun `paperless is offered only when enabled, credentialed and not hidden`() {
        assertTrue(DocumentHandoffPolicy.isPaperlessAvailable(listOf(paperless()), visibleSettings))
    }

    @Test
    fun `paperless is hidden when its feature id is in hiddenFeatureIds`() {
        val hidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.PAPERLESS_NGX.id))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(listOf(paperless()), hidden))
    }

    @Test
    fun `paperless is hidden without saved credentials or when disabled`() {
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(listOf(paperless(token = "")), visibleSettings))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(listOf(paperless(enabled = false)), visibleSettings))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(listOf(paperless(url = "")), visibleSettings))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(emptyList(), visibleSettings))
    }

    @Test
    fun `paperless availability from the active service set matches the config rule`() {
        assertTrue(DocumentHandoffPolicy.isPaperlessAvailable(setOf(RemoteServiceId.PAPERLESS_NGX)))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(setOf(RemoteServiceId.IMMICH, RemoteServiceId.NAVIDROME)))
        assertFalse(DocumentHandoffPolicy.isPaperlessAvailable(emptySet()))
    }

    // --- Paperless MIME routing ---------------------------------------------------------------------

    @Test
    fun `pdf and paperless supported photo types are routed with a canonical upload mime`() {
        assertEquals("application/pdf", DocumentHandoffPolicy.paperlessUploadMime("application/pdf", "pdf"))
        assertEquals("image/jpeg", DocumentHandoffPolicy.paperlessUploadMime("image/jpeg", "jpg"))
        assertEquals("image/jpeg", DocumentHandoffPolicy.paperlessUploadMime("image/jpg", "jpg"))
        assertEquals("image/png", DocumentHandoffPolicy.paperlessUploadMime("IMAGE/PNG; charset=binary", "png"))
        assertEquals("image/tiff", DocumentHandoffPolicy.paperlessUploadMime("image/tiff", "tif"))
        assertEquals("image/webp", DocumentHandoffPolicy.paperlessUploadMime("image/webp", "webp"))
    }

    @Test
    fun `blank or generic mime falls back to the file extension`() {
        assertEquals("application/pdf", DocumentHandoffPolicy.paperlessUploadMime("", ".PDF"))
        assertEquals("image/jpeg", DocumentHandoffPolicy.paperlessUploadMime("application/octet-stream", "jpeg"))
    }

    @Test
    fun `video audio raw and heic are never offered to paperless`() {
        assertNull(DocumentHandoffPolicy.paperlessUploadMime("video/mp4", "mp4"))
        assertNull(DocumentHandoffPolicy.paperlessUploadMime("audio/mpeg", "mp3"))
        assertNull(DocumentHandoffPolicy.paperlessUploadMime("image/x-adobe-dng", "dng"))
        assertNull(DocumentHandoffPolicy.paperlessUploadMime("image/heic", "heic"))
        // A lying extension must not override an explicit non-document mime type.
        assertNull(DocumentHandoffPolicy.paperlessUploadMime("video/mp4", "pdf"))
    }

    // --- Scan as document ---------------------------------------------------------------------------

    @Test
    fun `scan as document is offered for decodable stills only`() {
        assertTrue(DocumentHandoffPolicy.canScanAsDocument("image/jpeg", "jpg", isVideo = false, settings = visibleSettings))
        assertTrue(DocumentHandoffPolicy.canScanAsDocument("image/png", "png", isVideo = false, settings = visibleSettings))
        assertTrue(DocumentHandoffPolicy.canScanAsDocument("image/heic", "heic", isVideo = false, settings = visibleSettings))
        assertTrue(DocumentHandoffPolicy.canScanAsDocument("", "webp", isVideo = false, settings = visibleSettings))

        assertFalse(DocumentHandoffPolicy.canScanAsDocument("image/gif", "gif", isVideo = false, settings = visibleSettings))
        assertFalse(DocumentHandoffPolicy.canScanAsDocument("image/tiff", "tif", isVideo = false, settings = visibleSettings))
        assertFalse(DocumentHandoffPolicy.canScanAsDocument("image/x-adobe-dng", "dng", isVideo = false, settings = visibleSettings))
        assertFalse(DocumentHandoffPolicy.canScanAsDocument("video/mp4", "mp4", isVideo = true, settings = visibleSettings))
        assertFalse(DocumentHandoffPolicy.canScanAsDocument("application/pdf", "pdf", isVideo = false, settings = visibleSettings))
    }

    @Test
    fun `scan as document disappears when the document scanner feature is hidden`() {
        val hidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.PDF_DOCUMENT_SCANNER.id))
        assertFalse(DocumentHandoffPolicy.canScanAsDocument("image/jpeg", "jpg", isVideo = false, settings = hidden))
        assertTrue(DocumentHandoffPolicy.canScanAsDocument("image/jpeg", "jpg", isVideo = false, settings = visibleSettings))
    }
}
