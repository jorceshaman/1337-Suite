package com.danielsapps.suite1337.core.documents

import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale

/**
 * Single source of truth for when the Gallery / Media Viewer may offer
 * **"Archive to Paperless-ngx"** and **"Scan / Deskew as Document"**.
 *
 * Pure Kotlin (no Android types) so visibility and routing are unit-testable on the JVM.
 */
object DocumentHandoffPolicy {

    private val PAPERLESS_EXTENSION_TO_MIME: Map<String, String> = mapOf(
        "pdf" to "application/pdf",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "tif" to "image/tiff",
        "tiff" to "image/tiff",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp"
    )

    private val PAPERLESS_MIMES: Set<String> = PAPERLESS_EXTENSION_TO_MIME.values.toSet()

    /** Still-image formats the scanner's `decodeOrientedBitmap` can decode on-device (no RAW / TIFF / animated). */
    private val SCANNABLE_MIMES: Set<String> = setOf(
        "image/jpeg", "image/png", "image/webp", "image/bmp", "image/heic", "image/heif", "image/avif"
    )
    private val SCANNABLE_EXTENSIONS: Map<String, String> = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "avif" to "image/avif"
    )

    /**
     * Paperless-ngx is offered only when it is enabled, its credentials are saved, and its feature id is
     * not in `hiddenFeatureIds`. The set comes from `AppContainer.configuredRemoteServicesFlow`.
     */
    fun isPaperlessAvailable(activeConfiguredServices: Set<RemoteServiceId>): Boolean =
        RemoteServiceId.PAPERLESS_NGX in activeConfiguredServices

    /** Same rule evaluated straight from stored configs (used by tests and non-Compose callers). */
    fun isPaperlessAvailable(configs: Collection<RemoteServiceConfig>, settings: AppSettings): Boolean =
        configs.any { it.serviceId == RemoteServiceId.PAPERLESS_NGX && it.isActivelyConfigured(settings) }

    /** Upload MIME type for a file Paperless-ngx can ingest, or `null` when it cannot (video, audio, RAW, HEIC...). */
    fun paperlessUploadMime(mimeType: String, extension: String): String? {
        val mime = mimeType.trim().lowercase(Locale.US).substringBefore(';')
        val ext = extension.trim().trimStart('.').lowercase(Locale.US)
        if (mime == "image/jpg") return "image/jpeg"
        if (mime in PAPERLESS_MIMES) return mime
        if (mime.isBlank() || mime == "application/octet-stream") return PAPERLESS_EXTENSION_TO_MIME[ext]
        return null
    }

    fun canScanAsDocument(mimeType: String, extension: String, isVideo: Boolean, settings: AppSettings): Boolean {
        if (isVideo) return false
        if (!settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) return false
        val mime = mimeType.trim().lowercase(Locale.US).substringBefore(';')
        val ext = extension.trim().trimStart('.').lowercase(Locale.US)
        return mime == "image/jpg" || mime in SCANNABLE_MIMES ||
            ((mime.isBlank() || mime == "application/octet-stream") && ext in SCANNABLE_EXTENSIONS)
    }

    // --- GalleryMediaItem adapters -------------------------------------------------------------

    fun paperlessUploadMime(item: GalleryMediaItem): String? =
        if (item.isVideo || item.isAudio) null else paperlessUploadMime(item.mimeType, item.extension)

    fun archivableToPaperless(items: List<GalleryMediaItem>): List<GalleryMediaItem> =
        items.filter { paperlessUploadMime(it) != null }

    fun canArchiveToPaperless(
        items: List<GalleryMediaItem>,
        activeConfiguredServices: Set<RemoteServiceId>
    ): Boolean = isPaperlessAvailable(activeConfiguredServices) && archivableToPaperless(items).isNotEmpty()

    fun canScanAsDocument(item: GalleryMediaItem, settings: AppSettings): Boolean =
        !item.isAudio && canScanAsDocument(item.mimeType, item.extension, item.isVideo, settings)

    fun scannableItems(items: List<GalleryMediaItem>, settings: AppSettings): List<GalleryMediaItem> =
        items.filter { canScanAsDocument(it, settings) }
}
