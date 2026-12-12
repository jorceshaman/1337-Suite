package com.danielsapps.suite1337.core.gallery.places

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class BatchGeotagResult(
    val taggedCount: Int,
    val skippedCount: Int
)

/**
 * Non-destructive photo EXIF GPS writer backed by [ScopedMediaStorage] + [ExifInterface]
 * (`DCIM/1337 Suite`), updating [MediaMetadataCacheDao] immediately so `PlacesScreen` reflects
 * new Drag-to-Map and batch `.gpx` geotags without modifying original media files.
 */
class NonDestructivePhotoGeotagger(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val metadataCacheDao: MediaMetadataCacheDao,
    private val reverseGeocoder: OfflineGeoNamesReverseGeocoder
) {
    suspend fun geotagPhotoCopy(
        item: GalleryMediaItem,
        latitude: Double,
        longitude: Double,
        elevationMeters: Double? = null
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val ext = item.displayName.substringAfterLast('.', "jpg").lowercase(Locale.US)
            val safeExt = if (ext in setOf("jpg", "jpeg", "png", "webp", "dng")) ext else "jpg"
            val scratch = storage.copyUriToScratchFile(item.uri, "geotag", safeExt)
            try {
                val exif = ExifInterface(scratch.absolutePath)
                exif.setLatLong(latitude, longitude)
                if (elevationMeters != null && elevationMeters.isFinite()) {
                    exif.setAltitude(elevationMeters)
                }
                exif.saveAttributes()

                val baseName = item.displayName.substringBeforeLast('.').ifBlank { "photo" }
                val mime = when (safeExt) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "dng" -> "image/x-adobe-dng"
                    else -> "image/jpeg"
                }
                val savedUri = storage.commitScratchFile(
                    scratchFile = scratch,
                    explicitTargetUri = null,
                    suggestedBaseName = "${baseName}_geo",
                    extension = safeExt,
                    mimeType = mime,
                    toolLabel = "geotag"
                )
                val placeLabel = reverseGeocoder.resolveLabel(latitude, longitude)
                val existing = metadataCacheDao.getByUri(savedUri.toString())
                metadataCacheDao.upsert(
                    (existing ?: MediaMetadataCacheEntity(uri = savedUri.toString())).copy(
                        dateTakenMs = item.effectiveDateTakenMs,
                        latitude = latitude,
                        longitude = longitude,
                        placeLabel = placeLabel,
                        lastModifiedSec = System.currentTimeMillis() / 1000L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                savedUri
            } finally {
                scratch.delete()
            }
        }
    }

    suspend fun batchGeotagFromTrack(
        items: List<GalleryMediaItem>,
        track: GeoTrackOverlay
    ): BatchGeotagResult = withContext(Dispatchers.IO) {
        val timed = track.timedPoints
        if (timed.isEmpty()) return@withContext BatchGeotagResult(0, items.size)
        var tagged = 0
        var skipped = 0
        for (item in items) {
            if (item.isVideo || item.isAudio) {
                skipped++
                continue
            }
            val coord = GpxKmlTrackCodecAndInterpolator.interpolateCoordinateAt(
                sortedTimedPoints = timed,
                photoTimestampMs = item.effectiveDateTakenMs
            )
            if (coord == null) {
                skipped++
                continue
            }
            val ok = geotagPhotoCopy(item, coord.latitude, coord.longitude, coord.elevationMeters).isSuccess
            if (ok) tagged++ else skipped++
        }
        BatchGeotagResult(taggedCount = tagged, skippedCount = skipped)
    }
}
