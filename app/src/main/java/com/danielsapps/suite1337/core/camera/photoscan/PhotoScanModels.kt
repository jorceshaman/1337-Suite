package com.danielsapps.suite1337.core.camera.photoscan

import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-JVM ARGB raster container (`0xAARRGGBB`) used by PhotoScan registration, glare fusion,
 * Polaroid border detection, upright rotation, and vintage color restoration so every core
 * algorithm executes on host JVM unit tests without `android.graphics.Bitmap`.
 */
data class PhotoScanRgbImage(
    val width: Int,
    val height: Int,
    val argb: IntArray
) {
    init {
        require(width > 0 && height > 0) { "PhotoScanRgbImage dimensions must be positive." }
        require(argb.size >= width * height) {
            "PhotoScanRgbImage buffer size ${argb.size} < ${width * height}."
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhotoScanRgbImage) return false
        return width == other.width && height == other.height && argb.contentEquals(other.argb)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + argb.contentHashCode()
        return result
    }
}

enum class PhotoScanGuideStage {
    IDLE,
    BASE_CAPTURED,
    DOT_1,
    DOT_2,
    DOT_3,
    DOT_4,
    COMPLETE
}

data class PhotoScanTargetDot(
    val index: Int,
    val baseX: Float,
    val baseY: Float,
    val liveX: Float,
    val liveY: Float,
    val captured: Boolean
)

data class PhotoScanGuideUpdate(
    val stage: PhotoScanGuideStage = PhotoScanGuideStage.IDLE,
    val glareRemovalEnabled: Boolean = true,
    val baseQuad: DocumentQuad? = null,
    val dots: List<PhotoScanTargetDot> = emptyList(),
    val activeDotIndex: Int? = null,
    val arrowDx: Float = 0f,
    val arrowDy: Float = 0f,
    val dwellProgress: Float = 0f,
    val isTiltExcessive: Boolean = false,
    val tiltDeltaDeg: Float = 0f,
    val isBlurry: Boolean = false,
    val isJittering: Boolean = false,
    val triggerAutoCaptureDotIndex: Int? = null,
    val fastSingleShotBypassed: Boolean = false,
    val completedDotCount: Int = 0
)

enum class PolaroidBorderSide {
    NONE,
    UNIFORM,
    BOTTOM,
    TOP,
    LEFT,
    RIGHT
}

data class PhotoScanInnerCropBounds(
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float,
    val isPolaroidChinDetected: Boolean,
    val widestBorderSide: PolaroidBorderSide
) {
    fun toDocumentQuad(): DocumentQuad = DocumentQuad(
        topLeft = Point2D(leftNorm.coerceIn(0f, 1f), topNorm.coerceIn(0f, 1f)),
        topRight = Point2D(rightNorm.coerceIn(0f, 1f), topNorm.coerceIn(0f, 1f)),
        bottomRight = Point2D(rightNorm.coerceIn(0f, 1f), bottomNorm.coerceIn(0f, 1f)),
        bottomLeft = Point2D(leftNorm.coerceIn(0f, 1f), bottomNorm.coerceIn(0f, 1f))
    )
}

data class PhotoScanFusionConfig(
    val maxOutputEdgePx: Int = 1600,
    val glareExcessStrength: Float = 14f,
    val edgeMarginFraction: Float = 0.08f,
    val enableSubPixelTileRefinement: Boolean = true
)

data class PhotoScanFusionResult(
    val fusedImage: PhotoScanRgbImage,
    val innerCropBounds: PhotoScanInnerCropBounds?,
    val suggestedRotationDegrees: Int,
    val framesFusedCount: Int,
    val usedMultiAngleFusion: Boolean,
    val glarePixelsSuppressedFraction: Float
)

/**
 * Sticky batch archival print date stamped onto `EXIF DateTimeOriginal` across consecutive scans
 * in an album session (e.g., `1996-08-15` -> `"1996:08:15 12:00:00"`).
 */
data class PhotoScanArchivalDate(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int = 12,
    val minute: Int = 0,
    val second: Int = 0
)

object PhotoScanArchivalDateCodec {
    const val MIN_YEAR = 1826
    const val MAX_YEAR = 2100

    fun formatExifDateTimeOriginal(date: PhotoScanArchivalDate): String {
        val safe = clamp(date)
        return String.format(
            Locale.US,
            "%04d:%02d:%02d %02d:%02d:%02d",
            safe.year, safe.month, safe.day, safe.hour, safe.minute, safe.second
        )
    }

    fun formatIsoDate(date: PhotoScanArchivalDate): String {
        val safe = clamp(date)
        return String.format(Locale.US, "%04d-%02d-%02d", safe.year, safe.month, safe.day)
    }

    fun parseIsoDate(raw: String?): PhotoScanArchivalDate? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val match = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").matchEntire(clean) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        if (year !in MIN_YEAR..MAX_YEAR || month !in 1..12) return null
        val maxDay = YearMonth.of(year, month).lengthOfMonth()
        if (day !in 1..maxDay) return null
        return PhotoScanArchivalDate(year = year, month = month, day = day)
    }

    fun clamp(date: PhotoScanArchivalDate): PhotoScanArchivalDate {
        val y = date.year.coerceIn(MIN_YEAR, MAX_YEAR)
        val m = date.month.coerceIn(1, 12)
        val maxDay = YearMonth.of(y, m).lengthOfMonth()
        val d = date.day.coerceIn(1, maxDay)
        val hr = date.hour.coerceIn(0, 23)
        val min = date.minute.coerceIn(0, 59)
        val sec = date.second.coerceIn(0, 59)
        return PhotoScanArchivalDate(y, m, d, hr, min, sec)
    }

    fun toEpochMillis(
        date: PhotoScanArchivalDate,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val safe = clamp(date)
        val localDate = LocalDate.of(safe.year, safe.month, safe.day)
        val localTime = LocalTime.of(safe.hour, safe.minute, safe.second)
        return ZonedDateTime.of(localDate, localTime, zoneId).toInstant().toEpochMilli()
    }
}

enum class PhotoScanAiHandoffPreset {
    GFPGAN_FACE_RESTORE,
    DDCOLOR_BW_COLORIZE
}

/**
 * Process-local one-shot handoff bus so PhotoScan can launch `AiEnhancerStudioScreen` with
 * `GFPGAN` Face Restore or `DDColor` B&W Colorize pre-selected without altering existing route
 * URI patterns asserted by `DrawerDestinationRegistryTest`.
 */
object PhotoScanAiHandoffBus {
    private val pendingRef = AtomicReference<PhotoScanAiHandoffPreset?>(null)

    fun setPending(preset: PhotoScanAiHandoffPreset) {
        pendingRef.set(preset)
    }

    fun consumePending(): PhotoScanAiHandoffPreset? = pendingRef.getAndSet(null)
}
