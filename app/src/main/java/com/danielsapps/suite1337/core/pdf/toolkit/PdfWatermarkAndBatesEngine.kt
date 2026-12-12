package com.danielsapps.suite1337.core.pdf.toolkit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class PdfTiledWatermarkConfig(
    val enabled: Boolean = true,
    val text: String = DEFAULT_WATERMARK_TEXT,
    val fontSizePt: Float = 26f,
    val angleDegrees: Float = -35f,
    val opacity: Float = 0.22f,
    val colorArgb: Int = 0xFFD32F2F.toInt(),
    val horizontalSpacingPt: Float = 210f,
    val verticalSpacingPt: Float = 150f,
    val staggerAlternateRows: Boolean = true
) {
    companion object {
        const val DEFAULT_WATERMARK_TEXT = "FOR VERIFICATION ONLY"
    }
}

enum class PdfPageNumberingMode {
    NONE,
    PAGE_X_OF_Y,
    PAGE_X,
    BATES
}

enum class PdfHeaderFooterSlot {
    HEADER_LEFT,
    HEADER_CENTER,
    HEADER_RIGHT,
    FOOTER_LEFT,
    FOOTER_CENTER,
    FOOTER_RIGHT
}

data class PdfPageAndBatesConfig(
    val mode: PdfPageNumberingMode = PdfPageNumberingMode.NONE,
    val slot: PdfHeaderFooterSlot = PdfHeaderFooterSlot.FOOTER_RIGHT,
    val batesPrefix: String = "DOC-",
    val batesSuffix: String = "",
    val batesDigits: Int = 6,
    val startNumber: Int = 1,
    val marginPt: Float = 28f,
    val fontSizePt: Float = 9.5f,
    val colorArgb: Int = 0xFF37474F.toInt()
)

data class WatermarkTilePlacement(
    val centerXPt: Float,
    val centerYPt: Float,
    val angleDegrees: Float,
    val rowIndex: Int,
    val colIndex: Int
)

/**
 * Pure-JVM coordinate planner for staggered anti-counterfeit tiled diagonal watermarks and
 * `Page X of Y` / zero-padded Bates numbering labels.
 */
object PdfWatermarkLayoutPlanner {

    fun computeWatermarkTileGrid(
        pageWidthPt: Float,
        pageHeightPt: Float,
        config: PdfTiledWatermarkConfig
    ): List<WatermarkTilePlacement> {
        if (!config.enabled || config.text.isBlank() || pageWidthPt <= 0f || pageHeightPt <= 0f) {
            return emptyList()
        }
        val angle = config.angleDegrees.coerceIn(-90f, 90f)
        val stepX = config.horizontalSpacingPt.coerceIn(60f, 800f)
        val stepY = config.verticalSpacingPt.coerceIn(48f, 600f)
        val cx = pageWidthPt * 0.5f
        val cy = pageHeightPt * 0.5f
        // Cover full rotated bounding box around page center so corners never have empty gaps.
        val diagRadius = hypot(pageWidthPt.toDouble(), pageHeightPt.toDouble()).toFloat() * 0.5f + maxOf(stepX, stepY)
        val rad = Math.toRadians(angle.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val halfCols = (diagRadius / stepX).toInt() + 1
        val halfRows = (diagRadius / stepY).toInt() + 1
        val prunePad = maxOf(stepX, stepY) * 0.75f

        val out = ArrayList<WatermarkTilePlacement>()
        for (row in -halfRows..halfRows) {
            val stagger = if (config.staggerAlternateRows && (abs(row) % 2 == 1)) stepX * 0.5f else 0f
            val localY = row * stepY
            for (col in -halfCols..halfCols) {
                val localX = col * stepX + stagger
                val x = cx + localX * cosA - localY * sinA
                val y = cy + localX * sinA + localY * cosA
                if (x < -prunePad || x > pageWidthPt + prunePad || y < -prunePad || y > pageHeightPt + prunePad) {
                    continue
                }
                out += WatermarkTilePlacement(
                    centerXPt = x,
                    centerYPt = y,
                    angleDegrees = angle,
                    rowIndex = row,
                    colIndex = col
                )
            }
        }
        return out
    }

    fun formatPageOrBatesLabel(
        config: PdfPageAndBatesConfig,
        zeroBasedPageIndex: Int,
        totalPages: Int,
        selectedOrderIndex: Int = zeroBasedPageIndex
    ): String {
        val totalSafe = totalPages.coerceAtLeast(1)
        val pageOneBased = (zeroBasedPageIndex + 1).coerceIn(1, totalSafe)
        val seqNum = (config.startNumber + selectedOrderIndex).coerceAtLeast(0)
        return when (config.mode) {
            PdfPageNumberingMode.NONE -> ""
            PdfPageNumberingMode.PAGE_X_OF_Y -> "Page $pageOneBased of $totalSafe"
            PdfPageNumberingMode.PAGE_X -> "Page $pageOneBased"
            PdfPageNumberingMode.BATES -> {
                val digits = config.batesDigits.coerceIn(1, 12)
                val padded = seqNum.toString().padStart(digits, '0')
                "${config.batesPrefix}$padded${config.batesSuffix}"
            }
        }
    }

    /** Computes PDF-origin (bottom-left) `(x, y)` anchor for a header/footer stamp label. */
    fun computeStampAnchorPt(
        pageWidthPt: Float,
        pageHeightPt: Float,
        labelWidthPt: Float,
        config: PdfPageAndBatesConfig
    ): Pair<Float, Float> {
        val margin = config.marginPt.coerceIn(8f, 120f)
        val fontH = config.fontSizePt.coerceIn(6f, 36f)
        val x = when (config.slot) {
            PdfHeaderFooterSlot.HEADER_LEFT, PdfHeaderFooterSlot.FOOTER_LEFT -> margin
            PdfHeaderFooterSlot.HEADER_CENTER, PdfHeaderFooterSlot.FOOTER_CENTER ->
                ((pageWidthPt - labelWidthPt) * 0.5f).coerceAtLeast(margin)
            PdfHeaderFooterSlot.HEADER_RIGHT, PdfHeaderFooterSlot.FOOTER_RIGHT ->
                (pageWidthPt - margin - labelWidthPt).coerceAtLeast(margin)
        }
        val y = when (config.slot) {
            PdfHeaderFooterSlot.HEADER_LEFT,
            PdfHeaderFooterSlot.HEADER_CENTER,
            PdfHeaderFooterSlot.HEADER_RIGHT -> (pageHeightPt - margin - fontH).coerceAtLeast(margin)
            PdfHeaderFooterSlot.FOOTER_LEFT,
            PdfHeaderFooterSlot.FOOTER_CENTER,
            PdfHeaderFooterSlot.FOOTER_RIGHT -> margin
        }
        return x to y
    }

    fun isWinAnsiRepresentable(text: String): Boolean =
        text.all { ch -> ch.code in 0x20..0x7E || ch.code in 0xA0..0xFF }
}

/**
 * Applies non-destructive tiled anti-counterfeit diagonal text watermarks and customizable
 * header/footer `Page X of Y` or Bates stamps using `PDFBox-Android`, preserving vector PDF content.
 * Falls back transparently to a crisp ARGB PNG stamp image when watermark text contains non-WinAnsi
 * Unicode glyphs (CJK, Arabic, Cyrillic, Devanagari, emoji, etc.).
 */
object PdfWatermarkAndBatesEngine {

    fun applyWatermarkAndNumbering(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        watermark: PdfTiledWatermarkConfig,
        numbering: PdfPageAndBatesConfig,
        targetPageIndices: Set<Int>? = null,
        outputStream: OutputStream
    ) {
        PdfBoxProEngine.withLoadedDocument(context, sourceBytes, password) { doc ->
            val totalPages = doc.numberOfPages
            val orderedTargets = (0 until totalPages).filter { idx ->
                targetPageIndices == null || idx in targetPageIndices
            }
            val rWm = ((watermark.colorArgb ushr 16) and 0xFF) / 255f
            val gWm = ((watermark.colorArgb ushr 8) and 0xFF) / 255f
            val bWm = (watermark.colorArgb and 0xFF) / 255f

            val rNum = ((numbering.colorArgb ushr 16) and 0xFF) / 255f
            val gNum = ((numbering.colorArgb ushr 8) and 0xFF) / 255f
            val bNum = (numbering.colorArgb and 0xFF) / 255f

            val useVectorWm = PdfWatermarkLayoutPlanner.isWinAnsiRepresentable(watermark.text)
            val fallbackStampBmp = if (watermark.enabled && watermark.text.isNotBlank() && !useVectorWm && context != null) {
                renderUnicodeWatermarkBitmap(watermark)
            } else {
                null
            }
            val fallbackStampImg = fallbackStampBmp?.let { bmp ->
                runCatching { LosslessFactory.createFromImage(doc, bmp) }.getOrNull()
            }

            try {
                val wmFont = if (useVectorWm) PDType1Font.HELVETICA_BOLD else null
                val numFont = PDType1Font.HELVETICA
                val wmAlpha = watermark.opacity.coerceIn(0.03f, 1f)
                val wmFontSize = watermark.fontSizePt.coerceIn(8f, 96f)
                val numFontSize = numbering.fontSizePt.coerceIn(6f, 36f)

                orderedTargets.forEachIndexed { seqIdx, pageIdx ->
                    val page = doc.getPage(pageIdx)
                    val box = page.cropBox ?: page.mediaBox
                    val pw = box.width.coerceAtLeast(1f)
                    val ph = box.height.coerceAtLeast(1f)
                    val originX = box.lowerLeftX
                    val originY = box.lowerLeftY

                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true
                    ).use { cs ->
                        if (watermark.enabled && watermark.text.isNotBlank()) {
                            val tiles = PdfWatermarkLayoutPlanner.computeWatermarkTileGrid(pw, ph, watermark)
                            val gs = PDExtendedGraphicsState().apply {
                                nonStrokingAlphaConstant = wmAlpha
                            }
                            cs.saveGraphicsState()
                            cs.setGraphicsStateParameters(gs)
                            if (useVectorWm && wmFont != null) {
                                val textW = runCatching {
                                    wmFont.getStringWidth(watermark.text) / 1000f * wmFontSize
                                }.getOrDefault(watermark.text.length * wmFontSize * 0.55f)
                                cs.setNonStrokingColor(rWm, gWm, bWm)
                                cs.setFont(wmFont, wmFontSize)
                                for (tile in tiles) {
                                    cs.saveGraphicsState()
                                    val rad = Math.toRadians(tile.angleDegrees.toDouble())
                                    val mat = Matrix.getRotateInstance(
                                        rad,
                                        originX + tile.centerXPt,
                                        originY + tile.centerYPt
                                    )
                                    cs.transform(mat)
                                    cs.beginText()
                                    cs.newLineAtOffset(-textW * 0.5f, -wmFontSize * 0.32f)
                                    cs.showText(watermark.text)
                                    cs.endText()
                                    cs.restoreGraphicsState()
                                }
                            } else if (fallbackStampImg != null) {
                                val stampW = fallbackStampImg.width.toFloat() * 0.5f
                                val stampH = fallbackStampImg.height.toFloat() * 0.5f
                                for (tile in tiles) {
                                    cs.saveGraphicsState()
                                    val rad = Math.toRadians(tile.angleDegrees.toDouble())
                                    val mat = Matrix.getRotateInstance(
                                        rad,
                                        originX + tile.centerXPt,
                                        originY + tile.centerYPt
                                    )
                                    cs.transform(mat)
                                    cs.drawImage(fallbackStampImg, -stampW * 0.5f, -stampH * 0.5f, stampW, stampH)
                                    cs.restoreGraphicsState()
                                }
                            }
                            cs.restoreGraphicsState()
                        }

                        val stampLabel = PdfWatermarkLayoutPlanner.formatPageOrBatesLabel(
                            config = numbering,
                            zeroBasedPageIndex = pageIdx,
                            totalPages = totalPages,
                            selectedOrderIndex = seqIdx
                        )
                        if (stampLabel.isNotBlank() && PdfWatermarkLayoutPlanner.isWinAnsiRepresentable(stampLabel)) {
                            val labelW = runCatching {
                                numFont.getStringWidth(stampLabel) / 1000f * numFontSize
                            }.getOrDefault(stampLabel.length * numFontSize * 0.52f)
                            val (ax, ay) = PdfWatermarkLayoutPlanner.computeStampAnchorPt(
                                pageWidthPt = pw,
                                pageHeightPt = ph,
                                labelWidthPt = labelW,
                                config = numbering
                            )
                            cs.saveGraphicsState()
                            cs.setNonStrokingColor(rNum, gNum, bNum)
                            cs.setFont(numFont, numFontSize)
                            cs.beginText()
                            cs.newLineAtOffset(originX + ax, originY + ay)
                            cs.showText(stampLabel)
                            cs.endText()
                            cs.restoreGraphicsState()
                        }
                    }
                }
                doc.save(outputStream)
                outputStream.flush()
            } finally {
                if (fallbackStampBmp != null && !fallbackStampBmp.isRecycled) {
                    fallbackStampBmp.recycle()
                }
            }
        }
    }

    private fun renderUnicodeWatermarkBitmap(config: PdfTiledWatermarkConfig): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, Color.red(config.colorArgb), Color.green(config.colorArgb), Color.blue(config.colorArgb))
            textSize = (config.fontSizePt * 2f).coerceIn(18f, 160f)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        val textW = paint.measureText(config.text).toInt().coerceIn(64, 1400)
        val fm = paint.fontMetrics
        val textH = (fm.descent - fm.ascent).toInt().coerceIn(32, 320)
        val bmp = Bitmap.createBitmap(textW + 24, textH + 20, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawText(config.text, bmp.width * 0.5f, (bmp.height * 0.5f) - (fm.ascent + fm.descent) * 0.5f, paint)
        return bmp
    }
}
