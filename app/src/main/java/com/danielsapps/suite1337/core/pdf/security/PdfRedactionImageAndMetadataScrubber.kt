package com.danielsapps.suite1337.core.pdf.security

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Companion scrubber for [PdfTrueRedactionEngine] handling DocumentInfo/XMP/outline/AcroForm
 * sanitization and permanent raster pixel scrubbing inside intersecting `PDImageXObject` streams.
 */
internal object PdfRedactionImageAndMetadataScrubber {

    fun scrubPageImages(
        doc: PDDocument,
        page: PDPage,
        pageBoxes: List<PdfNormRect>,
        originX: Float,
        originY: Float,
        pageW: Float,
        pageH: Float,
        fillColorArgb: Int
    ): Int {
        var scrubbed = 0
        val imgTracker = ImageDrawCollector(pageBoxes, originX, originY, pageW, pageH)
        runCatching { imgTracker.processPage(page) }
        for (imgRef in imgTracker.hitImages) {
            if (scrubImageObjectPixels(doc, page.resources, imgRef.resourceName, imgRef.image, imgRef.localNormBoxes, fillColorArgb)) {
                scrubbed++
            }
        }
        return scrubbed
    }

    fun scrubDocumentMetadataAndForms(doc: PDDocument, matchers: List<Regex>): Int {
        var scrubbed = 0
        val info = doc.documentInformation
        fun scrubVal(raw: String?): String? {
            if (raw.isNullOrBlank() || matchers.isEmpty()) return raw
            var v: String = raw
            var hit = false
            for (rx in matchers) {
                if (rx.containsMatchIn(v)) {
                    hit = true
                    v = rx.replace(v, "[REDACTED]")
                }
            }
            if (hit) scrubbed++
            return v
        }

        info.title = scrubVal(info.title)
        info.author = scrubVal(info.author)
        info.subject = scrubVal(info.subject)
        info.keywords = scrubVal(info.keywords)
        info.creator = scrubVal(info.creator)
        info.producer = scrubVal(info.producer)
        info.metadataKeys.toList().forEach { key ->
            val v = info.getCustomMetadataValue(key)
            if (v != null && (matchers.isEmpty() || matchers.any { it.containsMatchIn(v) })) {
                info.setCustomMetadataValue(key, null)
                scrubbed++
            }
        }

        val meta = doc.documentCatalog.metadata
        if (meta != null) {
            runCatching {
                val xmpStr = meta.exportXMPMetadata().use { it.readBytes().toString(StandardCharsets.UTF_8) }
                var updated = xmpStr
                for (rx in matchers) {
                    if (rx.containsMatchIn(updated)) {
                        updated = rx.replace(updated, "")
                        scrubbed++
                    }
                }
                if (updated != xmpStr || matchers.isEmpty()) {
                    val fresh = PDMetadata(doc)
                    fresh.importXMPMetadata(if (updated != xmpStr) updated.toByteArray(StandardCharsets.UTF_8) else ByteArray(0))
                    doc.documentCatalog.metadata = if (updated != xmpStr) fresh else null
                    if (matchers.isEmpty()) scrubbed++
                }
            }
        }

        doc.documentCatalog.documentOutline?.let { outline ->
            scrubbed += scrubOutline(outline, matchers)
        }

        doc.documentCatalog.acroForm?.let { form ->
            for (field in form.fieldTree) {
                val v = field.valueAsString.orEmpty()
                if (v.isNotEmpty() && matchers.any { it.containsMatchIn(v) }) {
                    runCatching { field.setValue("") }
                    scrubbed++
                }
            }
        }
        return scrubbed
    }

    private fun scrubOutline(parent: PDOutlineNode, matchers: List<Regex>): Int {
        var cnt = 0
        var child = parent.firstChild
        while (child != null) {
            val t = child.title.orEmpty()
            if (matchers.any { it.containsMatchIn(t) }) {
                var clean = t
                matchers.forEach { rx -> clean = rx.replace(clean, "[REDACTED]") }
                child.title = clean
                cnt++
            }
            cnt += scrubOutline(child, matchers)
            child = child.nextSibling
        }
        return cnt
    }

    private data class HitImageRef(
        val resourceName: COSName,
        val image: PDImageXObject,
        val localNormBoxes: List<PdfNormRect>
    )

    private class ImageDrawCollector(
        private val pageBoxes: List<PdfNormRect>,
        private val originX: Float,
        private val originY: Float,
        private val pageW: Float,
        private val pageH: Float
    ) : PDFGraphicsStreamEngine(null) {
        val hitImages = ArrayList<HitImageRef>()

        override fun processPage(page: PDPage) {
            super.processPage(page)
        }

        override fun drawImage(pdImage: PDImage) {
            val imgObj = pdImage as? PDImageXObject ?: return
            val ctm = graphicsState.currentTransformationMatrix
            val x0 = ctm.translateX
            val y0 = ctm.translateY
            val w = abs(ctm.scaleX).coerceAtLeast(1f)
            val h = abs(ctm.scaleY).coerceAtLeast(1f)
            val imgPageNorm = PdfNormRect(
                left = ((x0 - originX) / pageW).coerceIn(0f, 1f),
                top = (1f - ((y0 + h - originY) / pageH)).coerceIn(0f, 1f),
                right = ((x0 + w - originX) / pageW).coerceIn(0f, 1f),
                bottom = (1f - ((y0 - originY) / pageH)).coerceIn(0f, 1f)
            )
            val localBoxes = ArrayList<PdfNormRect>()
            for (pb in pageBoxes) {
                if (rectsOverlap(pb, imgPageNorm)) {
                    val imgNW = (imgPageNorm.right - imgPageNorm.left).coerceAtLeast(1e-4f)
                    val imgNH = (imgPageNorm.bottom - imgPageNorm.top).coerceAtLeast(1e-4f)
                    localBoxes += PdfNormRect(
                        left = ((max(pb.left, imgPageNorm.left) - imgPageNorm.left) / imgNW).coerceIn(0f, 1f),
                        top = ((max(pb.top, imgPageNorm.top) - imgPageNorm.top) / imgNH).coerceIn(0f, 1f),
                        right = ((min(pb.right, imgPageNorm.right) - imgPageNorm.left) / imgNW).coerceIn(0f, 1f),
                        bottom = ((min(pb.bottom, imgPageNorm.bottom) - imgPageNorm.top) / imgNH).coerceIn(0f, 1f)
                    )
                }
            }
            if (localBoxes.isNotEmpty()) {
                val res = resources
                val matchName = res?.xObjectNames?.firstOrNull { n ->
                    runCatching { res.getXObject(n)?.cosObject === imgObj.cosObject }.getOrDefault(false)
                }
                if (matchName != null) {
                    hitImages += HitImageRef(matchName, imgObj, localBoxes)
                }
            }
        }

        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) = Unit
        override fun clip(windingRule: Path.FillType) = Unit
        override fun moveTo(x: Float, y: Float) = Unit
        override fun lineTo(x: Float, y: Float) = Unit
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = Unit
        override fun getCurrentPoint(): PointF = PointF(0f, 0f)
        override fun closePath() = Unit
        override fun endPath() = Unit
        override fun strokePath() = Unit
        override fun fillPath(windingRule: Path.FillType) = Unit
        override fun fillAndStrokePath(windingRule: Path.FillType) = Unit
        override fun shadingFill(shadingName: COSName) = Unit
    }

    /**
     * Scrubs intersecting pixel boxes inside a `PDImageXObject` and replaces its resource stream so
     * redacted pixel data is permanently removed (Android `Bitmap` + pure-JVM RGB/Gray FLATE).
     */
    private fun scrubImageObjectPixels(
        doc: PDDocument,
        resources: PDResources?,
        resName: COSName,
        img: PDImageXObject,
        localBoxes: List<PdfNormRect>,
        fillColorArgb: Int
    ): Boolean {
        if (resources == null) return false
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return false
        val fr = (fillColorArgb ushr 16) and 0xFF
        val fg = (fillColorArgb ushr 8) and 0xFF
        val fb = fillColorArgb and 0xFF

        val androidBmp = runCatching { img.image }.getOrNull()
        if (androidBmp != null) {
            val mutable = runCatching { androidBmp.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
            if (mutable != null) {
                try {
                    val canvas = Canvas(mutable)
                    val paint = Paint().apply { color = fillColorArgb; style = Paint.Style.FILL }
                    for (b in localBoxes) {
                        val r = Rect(
                            (b.left * w).toInt().coerceIn(0, w - 1),
                            (b.top * h).toInt().coerceIn(0, h - 1),
                            (b.right * w).roundToInt().coerceIn(1, w),
                            (b.bottom * h).roundToInt().coerceIn(1, h)
                        )
                        canvas.drawRect(r, paint)
                    }
                    resources.put(resName, LosslessFactory.createFromImage(doc, mutable))
                    return true
                } finally {
                    if (!mutable.isRecycled) mutable.recycle()
                    if (androidBmp !== mutable && !androidBmp.isRecycled) androidBmp.recycle()
                }
            }
            if (!androidBmp.isRecycled) androidBmp.recycle()
        }

        val raw = runCatching { img.createInputStream().use { it.readBytes() } }.getOrNull() ?: return false
        val isRgb = raw.size >= w * h * 3
        val isGray = !isRgb && raw.size >= w * h
        if (!isRgb && !isGray) return false
        val copy = raw.copyOf()
        val grayFill = ((fr * 77 + fg * 150 + fb * 29) ushr 8).toByte()
        for (b in localBoxes) {
            val x0 = (b.left * w).toInt().coerceIn(0, w - 1)
            val x1 = (b.right * w).roundToInt().coerceIn(x0 + 1, w)
            val y0 = (b.top * h).toInt().coerceIn(0, h - 1)
            val y1 = (b.bottom * h).roundToInt().coerceIn(y0 + 1, h)
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    if (isRgb) {
                        val off = (y * w + x) * 3
                        copy[off] = fr.toByte(); copy[off + 1] = fg.toByte(); copy[off + 2] = fb.toByte()
                    } else {
                        copy[y * w + x] = grayFill
                    }
                }
            }
        }
        val deflated = ByteArrayOutputStream().also { bos ->
            DeflaterOutputStream(bos).use { it.write(copy) }
        }.toByteArray()
        val cs = if (isRgb) PDDeviceRGB.INSTANCE else PDDeviceGray.INSTANCE
        resources.put(resName, PDImageXObject(doc, ByteArrayInputStream(deflated), COSName.FLATE_DECODE, w, h, 8, cs))
        return true
    }

    fun rectsOverlap(a: PdfNormRect, b: PdfNormRect): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}
