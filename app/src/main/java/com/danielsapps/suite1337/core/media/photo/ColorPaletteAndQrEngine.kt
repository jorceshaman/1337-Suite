package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ColorSample(
    val argb: Int,
    val r: Int,
    val g: Int,
    val b: Int,
    val hueDeg: Int,
    val saturationPct: Int,
    val lightnessPct: Int,
    val hex: String,
    val rgbLabel: String,
    val hslLabel: String
)

enum class QrPayloadType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    TEXT(R.string.qr_type_text, "Plain Text"),
    URL(R.string.qr_type_url, "Website URL"),
    WIFI(R.string.qr_type_wifi, "Wi-Fi Network")
}

enum class WifiSecurityType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String,
    val qrToken: String
) {
    WPA(R.string.wifi_sec_wpa, "WPA / WPA2 / WPA3", "WPA"),
    WEP(R.string.wifi_sec_wep, "WEP", "WEP"),
    OPEN(R.string.wifi_sec_open, "Open (No Password)", "nopass")
}

data class QrScanResult(
    val rawText: String,
    val formatName: String,
    val isUrl: Boolean,
    val isWifi: Boolean,
    val wifiSsid: String? = null,
    val wifiPassword: String? = null
)

/**
 * 100% offline engine for:
 * - Pixel color sampling & HEX / RGB / HSL conversion
 * - 6-color dominant palette extraction (bucketed quantization + perceptual separation)
 * - Offline QR Code generation via ZXing Core (`com.google.zxing:core`)
 * - Offline QR & multi-format Barcode scanning from photos/screenshots via ZXing Core
 */
object ColorPaletteAndQrEngine {

    fun sampleColor(argb: Int): ColorSample {
        val opaque = argb or (0xFF shl 24)
        val r = (opaque ushr 16) and 0xFF
        val g = (opaque ushr 8) and 0xFF
        val b = opaque and 0xFF

        val rf = r / 255.0
        val gf = g / 255.0
        val bf = b / 255.0
        val maxC = max(rf, max(gf, bf))
        val minC = min(rf, min(gf, bf))
        val delta = maxC - minC

        val l = (maxC + minC) / 2.0
        val s = if (delta == 0.0) {
            0.0
        } else {
            delta / (1.0 - abs(2.0 * l - 1.0))
        }
        var h = when {
            delta == 0.0 -> 0.0
            maxC == rf -> 60.0 * (((gf - bf) / delta) % 6.0)
            maxC == gf -> 60.0 * (((bf - rf) / delta) + 2.0)
            else -> 60.0 * (((rf - gf) / delta) + 4.0)
        }
        if (h < 0.0) h += 360.0

        val hueDeg = h.roundToInt() % 360
        val satPct = (s * 100.0).roundToInt().coerceIn(0, 100)
        val lightPct = (l * 100.0).roundToInt().coerceIn(0, 100)
        val hex = String.format(Locale.US, "#%02X%02X%02X", r, g, b)
        val rgbLabel = "rgb($r, $g, $b)"
        val hslLabel = "hsl($hueDeg°, $satPct%, $lightPct%)"

        return ColorSample(
            argb = opaque,
            r = r,
            g = g,
            b = b,
            hueDeg = hueDeg,
            saturationPct = satPct,
            lightnessPct = lightPct,
            hex = hex,
            rgbLabel = rgbLabel,
            hslLabel = hslLabel
        )
    }

    fun samplePixelAtNormalized(bitmap: Bitmap, normX: Float, normY: Float): ColorSample {
        val x = (normX.coerceIn(0f, 1f) * (bitmap.width - 1).coerceAtLeast(0)).roundToInt()
        val y = (normY.coerceIn(0f, 1f) * (bitmap.height - 1).coerceAtLeast(0)).roundToInt()
        return sampleColor(bitmap.getPixel(x, y))
    }

    /**
     * Extracts up to [count] (default 6) perceptually distinct dominant colors from [bitmap].
     */
    fun extractDominantPalette(bitmap: Bitmap, count: Int = 6): List<ColorSample> {
        val maxSide = 96
        val longest = max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val sampleBmp = if (longest > maxSide) {
            val scale = maxSide.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        return try {
            val pixels = IntArray(sampleBmp.width * sampleBmp.height)
            sampleBmp.getPixels(pixels, 0, sampleBmp.width, 0, 0, sampleBmp.width, sampleBmp.height)
            extractDominantPaletteFromPixels(pixels, count)
        } finally {
            if (sampleBmp !== bitmap && !sampleBmp.isRecycled) {
                sampleBmp.recycle()
            }
        }
    }

    /**
     * Pure JVM-testable dominant palette extractor using 4-bit per-channel quantized buckets
     * followed by greedy RGB-distance separation so extracted swatches remain distinct.
     */
    fun extractDominantPaletteFromPixels(pixels: IntArray, count: Int = 6): List<ColorSample> {
        if (pixels.isEmpty() || count <= 0) return emptyList()

        data class Bucket(var count: Int = 0, var rSum: Long = 0, var gSum: Long = 0, var bSum: Long = 0)
        val buckets = HashMap<Int, Bucket>(256)

        for (px in pixels) {
            val a = (px ushr 24) and 0xFF
            if (a < 32) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val key = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
            val bucket = buckets.getOrPut(key) { Bucket() }
            bucket.count++
            bucket.rSum += r
            bucket.gSum += g
            bucket.bSum += b
        }

        if (buckets.isEmpty()) return emptyList()

        val sorted = buckets.values
            .sortedByDescending { it.count }
            .map { b ->
                val avgR = (b.rSum / b.count).toInt().coerceIn(0, 255)
                val avgG = (b.gSum / b.count).toInt().coerceIn(0, 255)
                val avgB = (b.bSum / b.count).toInt().coerceIn(0, 255)
                (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
            }

        val chosen = mutableListOf<Int>()
        // Pass 1: pick distinct colors at least ~46 RGB Euclidean distance apart
        val minDistSq = 46 * 46
        for (color in sorted) {
            if (chosen.size >= count) break
            val distinct = chosen.all { existing -> colorDistanceSq(existing, color) >= minDistSq }
            if (distinct) chosen += color
        }
        // Pass 2: if image is monochrome/low-variety, relax distance to fill requested swatches
        if (chosen.size < count) {
            for (color in sorted) {
                if (chosen.size >= count) break
                if (color !in chosen) chosen += color
            }
        }
        return chosen.map(::sampleColor)
    }

    private fun colorDistanceSq(c1: Int, c2: Int): Int {
        val dr = ((c1 ushr 16) and 0xFF) - ((c2 ushr 16) and 0xFF)
        val dg = ((c1 ushr 8) and 0xFF) - ((c2 ushr 8) and 0xFF)
        val db = (c1 and 0xFF) - (c2 and 0xFF)
        return dr * dr + dg * dg + db * db
    }

    /**
     * Builds a standard ZXing-compatible Wi-Fi QR payload string (`WIFI:T:WPA;S:...;P:...;;`).
     */
    fun buildWifiPayload(
        ssid: String,
        password: String,
        security: WifiSecurityType,
        hidden: Boolean = false
    ): String {
        fun escape(raw: String): String = raw
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace(":", "\\:")

        val s = escape(ssid.trim())
        val p = if (security == WifiSecurityType.OPEN) "" else escape(password)
        val h = if (hidden) "H:true;" else ""
        return "WIFI:T:${security.qrToken};S:$s;P:$p;$h;"
    }

    /**
     * Generates a crisp offline QR code matrix as an [IntArray] (JVM unit-testable) or [Bitmap].
     */
    fun encodeQrMatrix(
        content: String,
        sizePx: Int = 1024,
        foregroundArgb: Int = 0xFF000000.toInt(),
        backgroundArgb: Int = 0xFFFFFFFF.toInt(),
        marginModules: Int = 2
    ): Pair<Int, IntArray> {
        require(content.isNotBlank()) { "QR code content cannot be empty." }
        val dim = sizePx.coerceIn(128, 2048)
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to marginModules.coerceIn(0, 8)
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, dim, dim, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                pixels[rowOffset + x] = if (matrix[x, y]) foregroundArgb else backgroundArgb
            }
        }
        return w to pixels
    }

    fun generateQrBitmap(
        content: String,
        sizePx: Int = 1024,
        foregroundArgb: Int = 0xFF000000.toInt(),
        backgroundArgb: Int = 0xFFFFFFFF.toInt(),
        marginModules: Int = 2
    ): Bitmap {
        val (dim, pixels) = encodeQrMatrix(content, sizePx, foregroundArgb, backgroundArgb, marginModules)
        return Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, dim, 0, 0, dim, dim)
        }
    }

    /**
     * Decodes a QR code or 1D/2D barcode from raw ARGB pixels (pure JVM-testable).
     */
    fun scanPixels(width: Int, height: Int, pixels: IntArray): QrScanResult? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
            DecodeHintType.POSSIBLE_FORMATS to SUPPORTED_BARCODE_FORMATS
        )
        val reader = MultiFormatReader().apply { setHints(hints) }
        val source = RGBLuminanceSource(width, height, pixels)

        val attempts = listOf(
            { BinaryBitmap(HybridBinarizer(source)) },
            { BinaryBitmap(GlobalHistogramBinarizer(source)) },
            { BinaryBitmap(HybridBinarizer(source.invert())) }
        )

        for (buildBitmap in attempts) {
            val result = runCatching { reader.decodeWithState(buildBitmap()) }.getOrNull()
            reader.reset()
            if (result != null && !result.text.isNullOrBlank()) {
                return parseScanResult(result.text, result.barcodeFormat.name)
            }
        }
        return null
    }

    /**
     * Scans a photo or screenshot [Bitmap] for QR codes and barcodes using ZXing Core.
     * Tries native scale (capped at 1600px) and a 900px downscale fallback for dense screenshots.
     */
    fun scanQrOrBarcode(bitmap: Bitmap): QrScanResult? {
        val scales = listOf(1600, 900)
        for (maxDim in scales) {
            val longest = max(bitmap.width, bitmap.height).coerceAtLeast(1)
            val working = if (longest > maxDim) {
                val ratio = maxDim.toFloat() / longest.toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * ratio).roundToInt().coerceAtLeast(32),
                    (bitmap.height * ratio).roundToInt().coerceAtLeast(32),
                    true
                )
            } else {
                bitmap
            }
            try {
                val pixels = IntArray(working.width * working.height)
                working.getPixels(pixels, 0, working.width, 0, 0, working.width, working.height)
                val found = scanPixels(working.width, working.height, pixels)
                if (found != null) return found
            } finally {
                if (working !== bitmap && !working.isRecycled) working.recycle()
            }
        }
        return null
    }

    private fun parseScanResult(rawText: String, formatName: String): QrScanResult {
        val trimmed = rawText.trim()
        val isUrl = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        val isWifi = trimmed.startsWith("WIFI:", ignoreCase = true)
        var wifiSsid: String? = null
        var wifiPass: String? = null
        if (isWifi) {
            val fields = parseWifiFields(trimmed.substringAfter(':'))
            wifiSsid = fields["S"]
            wifiPass = fields["P"]
        }
        return QrScanResult(
            rawText = trimmed,
            formatName = formatName,
            isUrl = isUrl,
            isWifi = isWifi,
            wifiSsid = wifiSsid,
            wifiPassword = wifiPass
        )
    }

    private fun parseWifiFields(body: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var i = 0
        while (i < body.length) {
            val colonIdx = body.indexOf(':', startIndex = i)
            if (colonIdx < 0) break
            val key = body.substring(i, colonIdx)
            val sb = StringBuilder()
            var j = colonIdx + 1
            while (j < body.length) {
                val c = body[j]
                if (c == '\\' && j + 1 < body.length) {
                    sb.append(body[j + 1])
                    j += 2
                } else if (c == ';') {
                    j++
                    break
                } else {
                    sb.append(c)
                    j++
                }
            }
            if (key.isNotEmpty()) {
                result[key] = sb.toString()
            }
            i = j
        }
        return result
    }

    private val SUPPORTED_BARCODE_FORMATS = listOf(
        BarcodeFormat.QR_CODE,
        BarcodeFormat.AZTEC,
        BarcodeFormat.DATA_MATRIX,
        BarcodeFormat.PDF_417,
        BarcodeFormat.EAN_13,
        BarcodeFormat.EAN_8,
        BarcodeFormat.UPC_A,
        BarcodeFormat.UPC_E,
        BarcodeFormat.CODE_128,
        BarcodeFormat.CODE_39,
        BarcodeFormat.CODE_93,
        BarcodeFormat.ITF,
        BarcodeFormat.CODABAR
    )
}
