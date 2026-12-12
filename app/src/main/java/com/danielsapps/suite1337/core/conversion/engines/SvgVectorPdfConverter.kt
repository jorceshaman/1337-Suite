package com.danielsapps.suite1337.core.conversion.engines

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure vector `.svg` / `.svgz` -> **Vector `.pdf`** converter.
 * On Android runtime, draws native vector paths onto `android.graphics.pdf.PdfDocument` `Page.canvas`
 * so `SkPDF` emits scalable vector curves. If `PdfDocument.startPage` returns null (pure-JVM host
 * tests or headless fallback), emits identical PDF vector operators (`m`, `l`, `c`, `h`, `f`, `S`)
 * directly via `PDFBox` `PDPageContentStream` with zero rasterization.
 */
object SvgVectorPdfConverter {

    private data class Affine2D(
        val a: Double = 1.0,
        val b: Double = 0.0,
        val c: Double = 0.0,
        val d: Double = 1.0,
        val e: Double = 0.0,
        val f: Double = 0.0
    ) {
        fun multiply(o: Affine2D): Affine2D = Affine2D(
            a = a * o.a + c * o.b,
            b = b * o.a + d * o.b,
            c = a * o.c + c * o.d,
            d = b * o.c + d * o.d,
            e = a * o.e + c * o.f + e,
            f = b * o.e + d * o.f + f
        )

        fun mapX(x: Double, y: Double): Double = a * x + c * y + e
        fun mapY(x: Double, y: Double): Double = b * x + d * y + f
    }

    private sealed interface PathCmd {
        data class Move(val x: Double, val y: Double) : PathCmd
        data class Line(val x: Double, val y: Double) : PathCmd
        data class Cubic(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val x: Double, val y: Double) : PathCmd
        data object Close : PathCmd
    }

    private data class SvgStyle(
        val fillColor: Int? = 0xFF000000.toInt(),
        val strokeColor: Int? = null,
        val strokeWidth: Float = 1f,
        val opacity: Float = 1f
    )

    private sealed interface VectorOp {
        val style: SvgStyle
        val transform: Affine2D

        data class DrawPath(
            val commands: List<PathCmd>,
            override val style: SvgStyle,
            override val transform: Affine2D
        ) : VectorOp

        data class DrawText(
            val text: String,
            val x: Double,
            val y: Double,
            val fontSize: Float,
            override val style: SvgStyle,
            override val transform: Affine2D
        ) : VectorOp
    }

    private data class ParsedSvg(
        val widthPt: Float,
        val heightPt: Float,
        val viewMinX: Double,
        val viewMinY: Double,
        val viewW: Double,
        val viewH: Double,
        val ops: List<VectorOp>
    )

    fun convertSvgBytesToVectorPdf(
        context: Context?,
        rawBytes: ByteArray,
        out: OutputStream
    ) {
        val svgXml = decompressIfGzipped(rawBytes)
        val parsed = parseSvg(svgXml)
        val renderedViaAndroid = runCatching {
            renderWithAndroidPdfDocument(parsed, out)
        }.getOrDefault(false)
        if (!renderedViaAndroid) {
            renderWithPdfBoxVectorStreams(context, parsed, out)
        }
    }

    private fun decompressIfGzipped(rawBytes: ByteArray): String {
        val bytes = if (rawBytes.size >= 2 &&
            rawBytes[0] == 0x1F.toByte() &&
            rawBytes[1] == 0x8B.toByte()
        ) {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { it.readBytes() }
        } else {
            rawBytes
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun renderWithAndroidPdfDocument(parsed: ParsedSvg, out: OutputStream): Boolean {
        val doc = PdfDocument()
        try {
            val wInt = parsed.widthPt.roundToInt().coerceIn(72, 4096)
            val hInt = parsed.heightPt.roundToInt().coerceIn(72, 4096)
            val pageInfo = PdfDocument.PageInfo.Builder(wInt, hInt, 1).create()
            val page = doc.startPage(pageInfo) ?: return false
            val canvas = page.canvas ?: return false
            val sx = wInt.toDouble() / parsed.viewW.coerceAtLeast(1.0)
            val sy = hInt.toDouble() / parsed.viewH.coerceAtLeast(1.0)
            val baseTransform = Affine2D(
                a = sx, d = sy,
                e = -parsed.viewMinX * sx,
                f = -parsed.viewMinY * sy
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            for (op in parsed.ops) {
                val t = baseTransform.multiply(op.transform)
                val alphaByte = (op.style.opacity.coerceIn(0f, 1f) * 255f).roundToInt()
                when (op) {
                    is VectorOp.DrawPath -> {
                        val path = Path()
                        for (cmd in op.commands) {
                            when (cmd) {
                                is PathCmd.Move -> path.moveTo(
                                    t.mapX(cmd.x, cmd.y).toFloat(),
                                    t.mapY(cmd.x, cmd.y).toFloat()
                                )
                                is PathCmd.Line -> path.lineTo(
                                    t.mapX(cmd.x, cmd.y).toFloat(),
                                    t.mapY(cmd.x, cmd.y).toFloat()
                                )
                                is PathCmd.Cubic -> path.cubicTo(
                                    t.mapX(cmd.x1, cmd.y1).toFloat(),
                                    t.mapY(cmd.x1, cmd.y1).toFloat(),
                                    t.mapX(cmd.x2, cmd.y2).toFloat(),
                                    t.mapY(cmd.x2, cmd.y2).toFloat(),
                                    t.mapX(cmd.x, cmd.y).toFloat(),
                                    t.mapY(cmd.x, cmd.y).toFloat()
                                )
                                PathCmd.Close -> path.close()
                            }
                        }
                        op.style.fillColor?.let { col ->
                            paint.style = Paint.Style.FILL
                            paint.color = col
                            paint.alpha = ((Color.alpha(col) / 255f) * alphaByte).roundToInt()
                            canvas.drawPath(path, paint)
                        }
                        op.style.strokeColor?.let { col ->
                            paint.style = Paint.Style.STROKE
                            paint.color = col
                            paint.alpha = ((Color.alpha(col) / 255f) * alphaByte).roundToInt()
                            paint.strokeWidth = (op.style.strokeWidth * hypot(t.a, t.b)).toFloat().coerceAtLeast(0.5f)
                            canvas.drawPath(path, paint)
                        }
                    }
                    is VectorOp.DrawText -> {
                        op.style.fillColor?.let { col ->
                            paint.style = Paint.Style.FILL
                            paint.color = col
                            paint.alpha = alphaByte
                            paint.textSize = (op.fontSize * hypot(t.a, t.d)).toFloat().coerceAtLeast(4f)
                            canvas.drawText(
                                op.text,
                                t.mapX(op.x, op.y).toFloat(),
                                t.mapY(op.x, op.y).toFloat(),
                                paint
                            )
                        }
                    }
                }
            }
            doc.finishPage(page)
            doc.writeTo(out)
            return true
        } finally {
            doc.close()
        }
    }

    private fun renderWithPdfBoxVectorStreams(
        context: Context?,
        parsed: ParsedSvg,
        out: OutputStream
    ) {
        PdfBoxInitializer.ensureInitialized(context)
        PDDocument().use { doc ->
            val wPt = parsed.widthPt.coerceIn(72f, 4096f)
            val hPt = parsed.heightPt.coerceIn(72f, 4096f)
            val page = PDPage(PDRectangle(wPt, hPt))
            doc.addPage(page)

            val sx = wPt.toDouble() / parsed.viewW.coerceAtLeast(1.0)
            val sy = hPt.toDouble() / parsed.viewH.coerceAtLeast(1.0)
            val baseTransform = Affine2D(
                a = sx, d = sy,
                e = -parsed.viewMinX * sx,
                f = -parsed.viewMinY * sy
            )

            PDPageContentStream(doc, page).use { cs ->
                for (op in parsed.ops) {
                    val t = baseTransform.multiply(op.transform)
                    when (op) {
                        is VectorOp.DrawPath -> {
                            val fill = op.style.fillColor
                            val stroke = op.style.strokeColor
                            if (fill == null && stroke == null) continue

                            fill?.let { col ->
                                cs.setNonStrokingColor(
                                    ((col shr 16) and 0xFF) / 255f,
                                    ((col shr 8) and 0xFF) / 255f,
                                    (col and 0xFF) / 255f
                                )
                            }
                            stroke?.let { col ->
                                cs.setStrokingColor(
                                    ((col shr 16) and 0xFF) / 255f,
                                    ((col shr 8) and 0xFF) / 255f,
                                    (col and 0xFF) / 255f
                                )
                                cs.setLineWidth((op.style.strokeWidth * hypot(t.a, t.b)).toFloat().coerceAtLeast(0.25f))
                            }
                            for (cmd in op.commands) {
                                when (cmd) {
                                    is PathCmd.Move -> cs.moveTo(
                                        t.mapX(cmd.x, cmd.y).toFloat(),
                                        hPt - t.mapY(cmd.x, cmd.y).toFloat()
                                    )
                                    is PathCmd.Line -> cs.lineTo(
                                        t.mapX(cmd.x, cmd.y).toFloat(),
                                        hPt - t.mapY(cmd.x, cmd.y).toFloat()
                                    )
                                    is PathCmd.Cubic -> cs.curveTo(
                                        t.mapX(cmd.x1, cmd.y1).toFloat(),
                                        hPt - t.mapY(cmd.x1, cmd.y1).toFloat(),
                                        t.mapX(cmd.x2, cmd.y2).toFloat(),
                                        hPt - t.mapY(cmd.x2, cmd.y2).toFloat(),
                                        t.mapX(cmd.x, cmd.y).toFloat(),
                                        hPt - t.mapY(cmd.x, cmd.y).toFloat()
                                    )
                                    PathCmd.Close -> cs.closePath()
                                }
                            }
                            when {
                                fill != null && stroke != null -> cs.fillAndStroke()
                                fill != null -> cs.fill()
                                else -> cs.stroke()
                            }
                        }
                        is VectorOp.DrawText -> {
                            val fill = op.style.fillColor ?: continue
                            val safe = sanitizeWinAnsi(op.text)
                            if (safe.isEmpty()) continue
                            cs.setNonStrokingColor(
                                ((fill shr 16) and 0xFF) / 255f,
                                ((fill shr 8) and 0xFF) / 255f,
                                (fill and 0xFF) / 255f
                            )
                            cs.beginText()
                            cs.setFont(PDType1Font.HELVETICA, (op.fontSize * sy.toFloat()).coerceAtLeast(4f))
                            cs.newLineAtOffset(
                                t.mapX(op.x, op.y).toFloat(),
                                hPt - t.mapY(op.x, op.y).toFloat()
                            )
                            cs.showText(safe)
                            cs.endText()
                        }
                    }
                }
            }
            doc.save(out)
        }
    }

    private fun parseSvg(xml: String): ParsedSvg {
        val parser = PodcastXmlPullParserSupport.newPullParser(xml)

        var widthPt = 612f
        var heightPt = 792f
        var viewMinX = 0.0
        var viewMinY = 0.0
        var viewW = 612.0
        var viewH = 792.0
        var hasViewBox = false
        val ops = mutableListOf<VectorOp>()
        val styleStack = ArrayDeque<SvgStyle>().apply { addLast(SvgStyle()) }
        val transformStack = ArrayDeque<Affine2D>().apply { addLast(Affine2D()) }
        var textPending: Triple<Double, Double, Float>? = null
        var textStyle = SvgStyle()
        var textTransform = Affine2D()
        val textBuf = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    val attrs = (0 until parser.attributeCount).associate {
                        parser.getAttributeName(it).lowercase(Locale.US) to parser.getAttributeValue(it)
                    }
                    val mergedStyle = mergeStyle(styleStack.last(), attrs)
                    val localT = parseTransform(attrs["transform"])
                    val mergedT = transformStack.last().multiply(localT)
                    styleStack.addLast(mergedStyle)
                    transformStack.addLast(mergedT)

                    when (tag) {
                        "svg" -> {
                            attrs["width"]?.let { parseLength(it)?.let { v -> widthPt = v.toFloat() } }
                            attrs["height"]?.let { parseLength(it)?.let { v -> heightPt = v.toFloat() } }
                            attrs["viewbox"]?.let { vb ->
                                val nums = NUM_REGEX.findAll(vb).mapNotNull { it.value.toDoubleOrNull() }.toList()
                                if (nums.size >= 4 && nums[2] > 0 && nums[3] > 0) {
                                    viewMinX = nums[0]; viewMinY = nums[1]; viewW = nums[2]; viewH = nums[3]
                                    hasViewBox = true
                                }
                            }
                            if (!hasViewBox) {
                                viewW = widthPt.toDouble()
                                viewH = heightPt.toDouble()
                            } else if (attrs["width"] == null || attrs["height"] == null) {
                                widthPt = viewW.toFloat()
                                heightPt = viewH.toFloat()
                            }
                        }
                        "path" -> attrs["d"]?.let { d ->
                            val cmds = parsePathData(d)
                            if (cmds.isNotEmpty()) ops += VectorOp.DrawPath(cmds, mergedStyle, mergedT)
                        }
                        "rect" -> {
                            val x = parseLength(attrs["x"]) ?: 0.0
                            val y = parseLength(attrs["y"]) ?: 0.0
                            val w = parseLength(attrs["width"]) ?: 0.0
                            val h = parseLength(attrs["height"]) ?: 0.0
                            if (w > 0 && h > 0) {
                                ops += VectorOp.DrawPath(
                                    listOf(
                                        PathCmd.Move(x, y),
                                        PathCmd.Line(x + w, y),
                                        PathCmd.Line(x + w, y + h),
                                        PathCmd.Line(x, y + h),
                                        PathCmd.Close
                                    ),
                                    mergedStyle,
                                    mergedT
                                )
                            }
                        }
                        "line" -> {
                            val x1 = parseLength(attrs["x1"]) ?: 0.0
                            val y1 = parseLength(attrs["y1"]) ?: 0.0
                            val x2 = parseLength(attrs["x2"]) ?: 0.0
                            val y2 = parseLength(attrs["y2"]) ?: 0.0
                            ops += VectorOp.DrawPath(
                                listOf(PathCmd.Move(x1, y1), PathCmd.Line(x2, y2)),
                                mergedStyle.copy(fillColor = null),
                                mergedT
                            )
                        }
                        "circle" -> {
                            val cx = parseLength(attrs["cx"]) ?: 0.0
                            val cy = parseLength(attrs["cy"]) ?: 0.0
                            val r = parseLength(attrs["r"]) ?: 0.0
                            if (r > 0) ops += VectorOp.DrawPath(ellipseCommands(cx, cy, r, r), mergedStyle, mergedT)
                        }
                        "ellipse" -> {
                            val cx = parseLength(attrs["cx"]) ?: 0.0
                            val cy = parseLength(attrs["cy"]) ?: 0.0
                            val rx = parseLength(attrs["rx"]) ?: 0.0
                            val ry = parseLength(attrs["ry"]) ?: 0.0
                            if (rx > 0 && ry > 0) ops += VectorOp.DrawPath(ellipseCommands(cx, cy, rx, ry), mergedStyle, mergedT)
                        }
                        "polyline", "polygon" -> attrs["points"]?.let { pts ->
                            val nums = NUM_REGEX.findAll(pts).mapNotNull { it.value.toDoubleOrNull() }.toList()
                            if (nums.size >= 4) {
                                val cmds = mutableListOf<PathCmd>(PathCmd.Move(nums[0], nums[1]))
                                var i = 2
                                while (i + 1 < nums.size) {
                                    cmds += PathCmd.Line(nums[i], nums[i + 1])
                                    i += 2
                                }
                                if (tag == "polygon") cmds += PathCmd.Close
                                ops += VectorOp.DrawPath(cmds, mergedStyle, mergedT)
                            }
                        }
                        "text" -> {
                            val x = parseLength(attrs["x"]) ?: 0.0
                            val y = parseLength(attrs["y"]) ?: 0.0
                            val fs = parseLength(attrs["font-size"])?.toFloat() ?: 14f
                            textPending = Triple(x, y, fs)
                            textStyle = mergedStyle
                            textTransform = mergedT
                            textBuf.setLength(0)
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (textPending != null) textBuf.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase(Locale.US).orEmpty()
                    if (tag == "text" && textPending != null) {
                        val txt = textBuf.toString().trim()
                        if (txt.isNotEmpty()) {
                            ops += VectorOp.DrawText(txt, textPending.first, textPending.second, textPending.third, textStyle, textTransform)
                        }
                        textPending = null
                    }
                    if (styleStack.size > 1) styleStack.removeLast()
                    if (transformStack.size > 1) transformStack.removeLast()
                }
            }
            event = parser.next()
        }
        return ParsedSvg(widthPt, heightPt, viewMinX, viewMinY, viewW, viewH, ops)
    }

    private fun ellipseCommands(cx: Double, cy: Double, rx: Double, ry: Double): List<PathCmd> {
        val k = 0.5522847498307936
        val ox = rx * k
        val oy = ry * k
        return listOf(
            PathCmd.Move(cx + rx, cy),
            PathCmd.Cubic(cx + rx, cy + oy, cx + ox, cy + ry, cx, cy + ry),
            PathCmd.Cubic(cx - ox, cy + ry, cx - rx, cy + oy, cx - rx, cy),
            PathCmd.Cubic(cx - rx, cy - oy, cx - ox, cy - ry, cx, cy - ry),
            PathCmd.Cubic(cx + ox, cy - ry, cx + rx, cy - oy, cx + rx, cy),
            PathCmd.Close
        )
    }

    private fun parsePathData(d: String): List<PathCmd> {
        val tokens = PATH_TOKEN_REGEX.findAll(d).map { it.value }.toList()
        val out = mutableListOf<PathCmd>()
        var i = 0
        var cmd = ' '
        var cx = 0.0; var cy = 0.0
        var sx = 0.0; var sy = 0.0
        var lastCtrlX = 0.0; var lastCtrlY = 0.0
        var lastCmd = ' '

        fun hasNum(): Boolean = i < tokens.size && tokens[i].length > 0 && !tokens[i][0].isLetter()
        fun nextNum(): Double = tokens[i++].toDoubleOrNull() ?: 0.0

        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.length == 1 && tok[0].isLetter()) {
                cmd = tok[0]
                i++
            }
            when (cmd) {
                'M', 'm' -> {
                    var first = true
                    while (hasNum() && i + 1 < tokens.size) {
                        val x = nextNum() + if (cmd == 'm') cx else 0.0
                        val y = nextNum() + if (cmd == 'm') cy else 0.0
                        if (first) {
                            out += PathCmd.Move(x, y); sx = x; sy = y; first = false
                        } else {
                            out += PathCmd.Line(x, y)
                        }
                        cx = x; cy = y
                    }
                    lastCmd = cmd
                }
                'L', 'l' -> {
                    while (hasNum() && i + 1 < tokens.size) {
                        val x = nextNum() + if (cmd == 'l') cx else 0.0
                        val y = nextNum() + if (cmd == 'l') cy else 0.0
                        out += PathCmd.Line(x, y)
                        cx = x; cy = y
                    }
                    lastCmd = cmd
                }
                'H', 'h' -> {
                    while (hasNum()) {
                        val x = nextNum() + if (cmd == 'h') cx else 0.0
                        out += PathCmd.Line(x, cy); cx = x
                    }
                    lastCmd = cmd
                }
                'V', 'v' -> {
                    while (hasNum()) {
                        val y = nextNum() + if (cmd == 'v') cy else 0.0
                        out += PathCmd.Line(cx, y); cy = y
                    }
                    lastCmd = cmd
                }
                'C', 'c' -> {
                    while (hasNum() && i + 5 < tokens.size) {
                        val rel = cmd == 'c'
                        val x1 = nextNum() + if (rel) cx else 0.0
                        val y1 = nextNum() + if (rel) cy else 0.0
                        val x2 = nextNum() + if (rel) cx else 0.0
                        val y2 = nextNum() + if (rel) cy else 0.0
                        val x = nextNum() + if (rel) cx else 0.0
                        val y = nextNum() + if (rel) cy else 0.0
                        out += PathCmd.Cubic(x1, y1, x2, y2, x, y)
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y
                    }
                    lastCmd = cmd
                }
                'S', 's' -> {
                    while (hasNum() && i + 3 < tokens.size) {
                        val rel = cmd == 's'
                        val x1 = if (lastCmd in "CcSs") 2 * cx - lastCtrlX else cx
                        val y1 = if (lastCmd in "CcSs") 2 * cy - lastCtrlY else cy
                        val x2 = nextNum() + if (rel) cx else 0.0
                        val y2 = nextNum() + if (rel) cy else 0.0
                        val x = nextNum() + if (rel) cx else 0.0
                        val y = nextNum() + if (rel) cy else 0.0
                        out += PathCmd.Cubic(x1, y1, x2, y2, x, y)
                        lastCtrlX = x2; lastCtrlY = y2; cx = x; cy = y; lastCmd = cmd
                    }
                }
                'Q', 'q' -> {
                    while (hasNum() && i + 3 < tokens.size) {
                        val rel = cmd == 'q'
                        val qx = nextNum() + if (rel) cx else 0.0
                        val qy = nextNum() + if (rel) cy else 0.0
                        val x = nextNum() + if (rel) cx else 0.0
                        val y = nextNum() + if (rel) cy else 0.0
                        val c1x = cx + (2.0 / 3.0) * (qx - cx)
                        val c1y = cy + (2.0 / 3.0) * (qy - cy)
                        val c2x = x + (2.0 / 3.0) * (qx - x)
                        val c2y = y + (2.0 / 3.0) * (qy - y)
                        out += PathCmd.Cubic(c1x, c1y, c2x, c2y, x, y)
                        lastCtrlX = qx; lastCtrlY = qy; cx = x; cy = y; lastCmd = cmd
                    }
                }
                'T', 't' -> {
                    while (hasNum() && i + 1 < tokens.size) {
                        val rel = cmd == 't'
                        val qx = if (lastCmd in "QqTt") 2 * cx - lastCtrlX else cx
                        val qy = if (lastCmd in "QqTt") 2 * cy - lastCtrlY else cy
                        val x = nextNum() + if (rel) cx else 0.0
                        val y = nextNum() + if (rel) cy else 0.0
                        out += PathCmd.Cubic(cx + (2.0 / 3.0) * (qx - cx), cy + (2.0 / 3.0) * (qy - cy), x + (2.0 / 3.0) * (qx - x), y + (2.0 / 3.0) * (qy - y), x, y)
                        lastCtrlX = qx; lastCtrlY = qy; cx = x; cy = y; lastCmd = cmd
                    }
                }
                'A', 'a' -> {
                    while (hasNum() && i + 6 < tokens.size) {
                        val rx = kotlin.math.abs(nextNum())
                        val ry = kotlin.math.abs(nextNum())
                        val xRot = nextNum()
                        val large = nextNum() != 0.0
                        val sweep = nextNum() != 0.0
                        val x = nextNum() + if (cmd == 'a') cx else 0.0
                        val y = nextNum() + if (cmd == 'a') cy else 0.0
                        if (rx > 1e-4 && ry > 1e-4) {
                            arcToCubics(cx, cy, rx, ry, xRot, large, sweep, x, y, out)
                        } else {
                            out += PathCmd.Line(x, y)
                        }
                        cx = x; cy = y; lastCmd = cmd
                    }
                }
                'Z', 'z' -> {
                    out += PathCmd.Close
                    cx = sx; cy = sy; lastCmd = cmd
                }
                else -> i++
            }
        }
        return out
    }

    private fun arcToCubics(
        x1: Double, y1: Double, rxIn: Double, ryIn: Double, phiDeg: Double,
        largeArc: Boolean, sweep: Boolean, x2: Double, y2: Double, out: MutableList<PathCmd>
    ) {
        val phi = Math.toRadians(phiDeg % 360.0)
        val cosP = cos(phi); val sinP = sin(phi)
        val dx = (x1 - x2) / 2.0; val dy = (y1 - y2) / 2.0
        val x1p = cosP * dx + sinP * dy
        val y1p = -sinP * dx + cosP * dy
        var rx = rxIn; var ry = ryIn
        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1.0) { val s = sqrt(lambda); rx *= s; ry *= s }
        val num = (rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p).coerceAtLeast(0.0)
        val den = (rx * rx * y1p * y1p + ry * ry * x1p * x1p).coerceAtLeast(1e-9)
        val factor = (if (largeArc == sweep) -1.0 else 1.0) * sqrt(num / den)
        val cxp = factor * rx * y1p / ry
        val cyp = -factor * ry * x1p / rx
        val cx = cosP * cxp - sinP * cyp + (x1 + x2) / 2.0
        val cy = sinP * cxp + cosP * cyp + (y1 + y2) / 2.0
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val mag = (hypot(ux, uy) * hypot(vx, vy)).coerceAtLeast(1e-9)
            val ang = acos((dot / mag).coerceIn(-1.0, 1.0))
            return if (ux * vy - uy * vx < 0) -ang else ang
        }
        val t1 = angle(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
        var dt = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if (!sweep && dt > 0) dt -= 2 * PI
        if (sweep && dt < 0) dt += 2 * PI
        val segs = ceil(kotlin.math.abs(dt) / (PI / 2.0)).toInt().coerceAtLeast(1)
        val step = dt / segs
        val alpha = 4.0 / 3.0 * tan(step / 4.0)
        var ang = t1
        repeat(segs) {
            val next = ang + step
            val p1x = cos(ang); val p1y = sin(ang)
            val p2x = cos(next); val p2y = sin(next)
            val c1x = cx + rx * cosP * (p1x - alpha * p1y) - ry * sinP * (p1y + alpha * p1x)
            val c1y = cy + rx * sinP * (p1x - alpha * p1y) + ry * cosP * (p1y + alpha * p1x)
            val c2x = cx + rx * cosP * (p2x + alpha * p2y) - ry * sinP * (p2y - alpha * p2x)
            val c2y = cy + rx * sinP * (p2x + alpha * p2y) + ry * cosP * (p2y - alpha * p2x)
            val ex = cx + rx * cosP * p2x - ry * sinP * p2y
            val ey = cy + rx * sinP * p2x + ry * cosP * p2y
            out += PathCmd.Cubic(c1x, c1y, c2x, c2y, ex, ey)
            ang = next
        }
    }

    private fun mergeStyle(parent: SvgStyle, attrs: Map<String, String>): SvgStyle {
        val styleMap = LinkedHashMap<String, String>()
        attrs["style"]?.split(';')?.forEach { decl ->
            val idx = decl.indexOf(':')
            if (idx > 0) styleMap[decl.substring(0, idx).trim().lowercase(Locale.US)] = decl.substring(idx + 1).trim()
        }
        fun prop(key: String): String? = styleMap[key] ?: attrs[key]
        val fill = prop("fill")?.let { if (it.equals("none", true)) null else parseColor(it) } ?: parent.fillColor
        val fillOut = if (prop("fill")?.equals("none", true) == true) null else fill
        val stroke = prop("stroke")?.let { if (it.equals("none", true)) null else parseColor(it) } ?: parent.strokeColor
        val strokeOut = if (prop("stroke")?.equals("none", true) == true) null else stroke
        val sw = prop("stroke-width")?.let { parseLength(it)?.toFloat() } ?: parent.strokeWidth
        val op = prop("opacity")?.toFloatOrNull() ?: parent.opacity
        return SvgStyle(fillOut, strokeOut, sw, op)
    }

    private fun parseTransform(raw: String?): Affine2D {
        if (raw.isNullOrBlank()) return Affine2D()
        var out = Affine2D()
        for (m in TRANSFORM_REGEX.findAll(raw)) {
            val fn = m.groupValues[1].lowercase(Locale.US)
            val nums = NUM_REGEX.findAll(m.groupValues[2]).mapNotNull { it.value.toDoubleOrNull() }.toList()
            val cur = when (fn) {
                "translate" -> Affine2D(e = nums.getOrElse(0) { 0.0 }, f = nums.getOrElse(1) { 0.0 })
                "scale" -> {
                    val sx = nums.getOrElse(0) { 1.0 }
                    Affine2D(a = sx, d = nums.getOrElse(1) { sx })
                }
                "rotate" -> {
                    val rad = Math.toRadians(nums.getOrElse(0) { 0.0 })
                    val c = cos(rad); val s = sin(rad)
                    if (nums.size >= 3) {
                        val cx = nums[1]; val cy = nums[2]
                        Affine2D(e = cx, f = cy).multiply(Affine2D(a = c, b = s, c = -s, d = c)).multiply(Affine2D(e = -cx, f = -cy))
                    } else {
                        Affine2D(a = c, b = s, c = -s, d = c)
                    }
                }
                "matrix" -> if (nums.size >= 6) Affine2D(nums[0], nums[1], nums[2], nums[3], nums[4], nums[5]) else Affine2D()
                else -> Affine2D()
            }
            out = out.multiply(cur)
        }
        return out
    }

    private fun parseColor(raw: String): Int? {
        val c = raw.trim().lowercase(Locale.US)
        if (c.startsWith("#")) {
            val hex = c.drop(1)
            return when (hex.length) {
                3 -> {
                    val expanded = "${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}"
                    (0xFF000000L or expanded.toLong(16)).toInt()
                }
                6 -> (0xFF000000L or (hex.toLongOrNull(16) ?: return null)).toInt()
                8 -> {
                    val rgba = hex.toLongOrNull(16) ?: return null
                    val r = (rgba shr 24) and 0xFF
                    val g = (rgba shr 16) and 0xFF
                    val b = (rgba shr 8) and 0xFF
                    val a = rgba and 0xFF
                    ((a shl 24) or (r shl 16) or (g shl 8) or b).toInt()
                }
                else -> null
            }
        }
        if (c.startsWith("rgb(") && c.endsWith(")")) {
            val nums = NUM_REGEX.findAll(c).mapNotNull { it.value.toDoubleOrNull()?.roundToInt() }.toList()
            if (nums.size >= 3) {
                return (0xFF000000.toInt()) or ((nums[0].coerceIn(0, 255)) shl 16) or ((nums[1].coerceIn(0, 255)) shl 8) or nums[2].coerceIn(0, 255)
            }
        }
        return NAMED_COLORS[c]
    }

    private fun parseLength(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val m = LENGTH_REGEX.find(raw.trim()) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase(Locale.US)) {
            "in" -> value * 72.0
            "cm" -> value * 72.0 / 2.54
            "mm" -> value * 72.0 / 25.4
            "pt" -> value
            else -> value
        }
    }

    private fun sanitizeWinAnsi(raw: String): String =
        raw.map { if (it.code in 0x20..0x7E) it else ' ' }.joinToString("")

    private val NUM_REGEX = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")
    private val LENGTH_REGEX = Regex("""^([-+]?(?:\d+\.?\d*|\.\d+))([a-z%]*)$""", RegexOption.IGNORE_CASE)
    private val TRANSFORM_REGEX = Regex("""([a-zA-Z]+)\s*\(([^)]*)\)""")
    private val PATH_TOKEN_REGEX = Regex("""[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")
    private val NAMED_COLORS = mapOf(
        "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt(), "red" to 0xFFFF0000.toInt(),
        "green" to 0xFF008000.toInt(), "blue" to 0xFF0000FF.toInt(), "yellow" to 0xFFFFFF00.toInt(),
        "cyan" to 0xFF00FFFF.toInt(), "magenta" to 0xFFFF00FF.toInt(), "gray" to 0xFF808080.toInt(),
        "grey" to 0xFF808080.toInt(), "orange" to 0xFFFFA500.toInt(), "purple" to 0xFF800080.toInt()
    )
}
