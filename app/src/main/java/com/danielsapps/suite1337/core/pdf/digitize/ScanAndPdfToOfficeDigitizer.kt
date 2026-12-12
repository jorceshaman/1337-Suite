package com.danielsapps.suite1337.core.pdf.digitize

import android.content.Context
import android.graphics.Bitmap
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTableCell
import com.danielsapps.suite1337.core.ai.local.OcrTableGrid
import com.danielsapps.suite1337.core.ai.local.OcrTextRegion
import com.danielsapps.suite1337.core.ai.local.TableStructureOcrEngine
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfLayoutHygieneProcessor
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normHeight
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Typed cell value parsed from OCR / PDF text so numeric & currency cells serialize as true
 * Excel numbers (`<v>1245.5</v>`) rather than plain text strings.
 */
sealed interface DigitizedCellValue {
    data class Text(val value: String) : DigitizedCellValue
    data class NumberValue(val value: Double, val numFmtId: Int = 0) : DigitizedCellValue
}

data class DigitizedSheetSpec(
    val name: String,
    val grid: OcrTableGrid
)

sealed interface DigitizedDocxElement {
    data class Heading(val text: String, val level: Int = 1, val rtl: Boolean = false) : DigitizedDocxElement
    data class Paragraph(val text: String, val rtl: Boolean = false) : DigitizedDocxElement
    data class Table(val grid: OcrTableGrid) : DigitizedDocxElement
    data class Figure(val bytes: ByteArray, val extension: String = "png", val widthEmu: Long = 5_000_000L, val heightEmu: Long = 3_200_000L, val altText: String = "Figure") : DigitizedDocxElement {
        override fun equals(other: Any?): Boolean =
            other is Figure && extension == other.extension && widthEmu == other.widthEmu &&
                heightEmu == other.heightEmu && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = bytes.contentHashCode() * 31 + extension.hashCode()
    }
}

data class DigitizedDocxPage(
    val elements: List<DigitizedDocxElement>
)

/**
 * Pure-ZIP/XML OpenXML `.xlsx` writer supporting multi-sheet workbooks, `rowSpan`/`colSpan`
 * `<mergeCells>`, auto `<cols>` widths, bold header rows, and true numeric/currency `<v>` cells.
 */
object OpenXmlDigitizedXlsxWriter {

    private val CURRENCY_REGEX = Regex("""^[\$€£¥]\s*\(?\s*-?\d{1,3}(?:,\d{3})*(?:\.\d+)?\s*\)?$|^[\$€£¥]\s*-?\d+(?:\.\d+)?$""")
    private val PERCENT_REGEX = Regex("""^-?\d+(?:\.\d+)?%$""")
    private val PLAIN_NUMBER_REGEX = Regex("""^-?\d{1,3}(?:,\d{3})*(?:\.\d+)?$|^-?\d+(?:\.\d+)?$""")

    fun parseNumericOrCurrencyCell(raw: String): DigitizedCellValue {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return DigitizedCellValue.Text("")
        // Keep leading-zero IDs/ZIPs/phone codes (e.g. "00142") as text
        if (trimmed.length > 1 && trimmed.startsWith('0') && !trimmed.startsWith("0.") && trimmed.all(Char::isDigit)) {
            return DigitizedCellValue.Text(trimmed)
        }
        return when {
            CURRENCY_REGEX.matches(trimmed) -> {
                val neg = trimmed.contains('(') && trimmed.contains(')') || trimmed.contains('-')
                val clean = trimmed.replace(Regex("""[^0-9.]"""), "")
                val num = clean.toDoubleOrNull()
                if (num != null && num.isFinite()) {
                    DigitizedCellValue.NumberValue(if (neg) -num else num, numFmtId = 164)
                } else DigitizedCellValue.Text(trimmed)
            }
            PERCENT_REGEX.matches(trimmed) -> {
                val num = trimmed.removeSuffix("%").toDoubleOrNull()
                if (num != null && num.isFinite()) {
                    DigitizedCellValue.NumberValue(num / 100.0, numFmtId = 10)
                } else DigitizedCellValue.Text(trimmed)
            }
            PLAIN_NUMBER_REGEX.matches(trimmed) -> {
                val clean = trimmed.replace(",", "")
                val num = clean.toDoubleOrNull()
                if (num != null && num.isFinite()) {
                    val hasDec = clean.contains('.')
                    DigitizedCellValue.NumberValue(num, numFmtId = if (hasDec) 2 else 0)
                } else DigitizedCellValue.Text(trimmed)
            }
            else -> DigitizedCellValue.Text(trimmed)
        }
    }

    fun writeWorkbook(sheets: List<DigitizedSheetSpec>, out: OutputStream) {
        val safeSheets = sheets.ifEmpty {
            listOf(DigitizedSheetSpec("Page 1", OcrTableGrid(1, 1, listOf(OcrTableCell(0, 0, text = "")))))
        }
        val sharedStrings = ArrayList<String>()
        val sharedIndex = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = sharedIndex.getOrPut(s) { sharedStrings.size.also { sharedStrings += s } }

        val sheetXmls = safeSheets.map { sheet ->
            val grid = sheet.grid
            val colMaxLens = IntArray(grid.cols.coerceAtLeast(1)) { 10 }
            val byRow = grid.cells.groupBy { it.row }
            val merges = ArrayList<String>()
            val rowsBuf = StringBuilder()

            for (r in 0 until grid.rows) {
                val rowCells = byRow[r].orEmpty().sortedBy { it.col }
                if (rowCells.isEmpty()) continue
                rowsBuf.append("    <row r=\"").append(r + 1).append("\">")
                for (cell in rowCells) {
                    val ref = cellRef(cell.col, cell.row)
                    val colIdx = cell.col.coerceIn(0, colMaxLens.lastIndex)
                    colMaxLens[colIdx] = max(colMaxLens[colIdx], cell.text.length.coerceAtMost(48) + 2)
                    val typed = if (cell.isHeader) DigitizedCellValue.Text(cell.text) else parseNumericOrCurrencyCell(cell.text)
                    when (typed) {
                        is DigitizedCellValue.NumberValue -> {
                            // style 2 = currency, 3 = percent, 4 = decimal, 0 = general
                            val styleIdx = when (typed.numFmtId) {
                                164 -> 2
                                10 -> 3
                                2 -> 4
                                else -> 0
                            }
                            val sAttr = if (styleIdx > 0) " s=\"$styleIdx\"" else ""
                            rowsBuf.append("<c r=\"").append(ref).append('"').append(sAttr).append("><v>")
                                .append(formatExcelNumber(typed.value)).append("</v></c>")
                        }
                        is DigitizedCellValue.Text -> {
                            val ssIdx = intern(typed.value)
                            val sAttr = if (cell.isHeader) " s=\"1\"" else ""
                            rowsBuf.append("<c r=\"").append(ref).append("\" t=\"s\"").append(sAttr).append("><v>")
                                .append(ssIdx).append("</v></c>")
                        }
                    }
                    if (cell.rowSpan > 1 || cell.colSpan > 1) {
                        val endRef = cellRef(cell.col + cell.colSpan - 1, cell.row + cell.rowSpan - 1)
                        merges += "$ref:$endRef"
                    }
                }
                rowsBuf.append("</row>\n")
            }

            val colsXml = buildString {
                append("  <cols>\n")
                colMaxLens.forEachIndexed { idx, w ->
                    append("    <col min=\"").append(idx + 1).append("\" max=\"").append(idx + 1)
                        .append("\" width=\"").append(w.coerceIn(10, 52)).append("\" customWidth=\"1\"/>\n")
                }
                append("  </cols>\n")
            }
            val mergesXml = if (merges.isEmpty()) "" else buildString {
                append("  <mergeCells count=\"").append(merges.size).append("\">\n")
                merges.forEach { append("    <mergeCell ref=\"").append(it).append("\"/>\n") }
                append("  </mergeCells>\n")
            }
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
$colsXml  <sheetData>
$rowsBuf  </sheetData>
$mergesXml</worksheet>"""
        }

        ZipOutputStream(out).use { zos ->
            val overrides = safeSheets.indices.joinToString("\n") { i ->
                """  <Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
            }
            putUtf8(
                zos,
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
$overrides
</Types>"""
            )
            putUtf8(
                zos,
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""
            )
            val sheetsXml = safeSheets.mapIndexed { idx, sh ->
                val clean = sh.name.replace(Regex("[\\\\/?*\\[\\]:]"), " ").trim().take(31).ifBlank { "Sheet${idx + 1}" }
                """    <sheet name="${xmlEsc(clean)}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>"""
            }.joinToString("\n")
            putUtf8(
                zos,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
$sheetsXml
  </sheets>
</workbook>"""
            )
            val sheetRels = safeSheets.indices.joinToString("\n") { i ->
                """  <Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>"""
            }
            val ssRel = safeSheets.size + 1
            val stRel = safeSheets.size + 2
            putUtf8(
                zos,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$sheetRels
  <Relationship Id="rId$ssRel" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
  <Relationship Id="rId$stRel" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""
            )
            putUtf8(
                zos,
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <numFmts count="1">
    <numFmt numFmtId="164" formatCode="&quot;$&quot;#,##0.00"/>
  </numFmts>
  <fonts count="2">
    <font><sz val="11"/><name val="Calibri"/></font>
    <font><b/><sz val="11"/><name val="Calibri"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFE5E7EB"/></patternFill></fill>
  </fills>
  <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="5">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
    <xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
    <xf numFmtId="10" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
    <xf numFmtId="2" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
  </cellXfs>
</styleSheet>"""
            )
            val ssItems = sharedStrings.joinToString("") { s ->
                val pres = if (s.startsWith(' ') || s.endsWith(' ') || s.contains('\n')) """ xml:space="preserve"""" else ""
                "<si><t$pres>${xmlEsc(s)}</t></si>"
            }
            putUtf8(
                zos,
                "xl/sharedStrings.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${sharedStrings.size}" uniqueCount="${sharedStrings.size}">$ssItems</sst>"""
            )
            sheetXmls.forEachIndexed { i, xml -> putUtf8(zos, "xl/worksheets/sheet${i + 1}.xml", xml) }
            zos.finish()
        }
    }

    private fun formatExcelNumber(value: Double): String =
        if (value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e14) value.toLong().toString()
        else String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')

    private fun cellRef(col: Int, row: Int): String {
        var c = col.coerceAtLeast(0)
        val sb = StringBuilder()
        do {
            sb.insert(0, ('A'.code + (c % 26)).toChar())
            c = c / 26 - 1
        } while (c >= 0)
        return "$sb${row.coerceAtLeast(0) + 1}"
    }
}

/**
 * Pure-ZIP/XML OpenXML `.docx` writer producing editable Word documents with headings,
 * paragraphs (including RTL `<w:bidi/>`), structured `<w:tbl>` tables (`<w:gridSpan>` + `<w:vMerge>`),
 * and valid DrawingML `<w:drawing><wp:inline>` embedded figures.
 */
object OpenXmlDigitizedDocxWriter {

    fun writeDocx(
        pages: List<DigitizedDocxPage>,
        title: String = "Digitized Document",
        author: String = "1337 Suite",
        out: OutputStream
    ) {
        val mediaItems = ArrayList<Triple<String, String, ByteArray>>()
        val usedExts = LinkedHashSet<String>()
        val bodyBuf = StringBuilder()
        var relCounter = 2
        var docPrId = 1

        pages.forEachIndexed { pIdx, page ->
            if (pIdx > 0) {
                bodyBuf.append("    <w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>\n")
            }
            for (el in page.elements) {
                when (el) {
                    is DigitizedDocxElement.Heading -> {
                        val lv = el.level.coerceIn(1, 3)
                        val bidi = if (el.rtl) "<w:bidi/>" else ""
                        bodyBuf.append("    <w:p><w:pPr><w:pStyle w:val=\"Heading$lv\"/>$bidi</w:pPr><w:r><w:t xml:space=\"preserve\">")
                            .append(xmlEsc(el.text)).append("</w:t></w:r></w:p>\n")
                    }
                    is DigitizedDocxElement.Paragraph -> {
                        val bidi = if (el.rtl) "<w:pPr><w:bidi/></w:pPr>" else ""
                        bodyBuf.append("    <w:p>$bidi<w:r><w:t xml:space=\"preserve\">")
                            .append(xmlEsc(el.text)).append("</w:t></w:r></w:p>\n")
                    }
                    is DigitizedDocxElement.Table -> {
                        appendDocxTable(bodyBuf, el.grid)
                    }
                    is DigitizedDocxElement.Figure -> {
                        if (el.bytes.isEmpty()) continue
                        val ext = el.extension.lowercase(Locale.US).let { if (it == "jpeg") "jpg" else it }
                            .takeIf { it in setOf("png", "jpg", "gif") } ?: "png"
                        usedExts += ext
                        val rId = "rId$relCounter"
                        val path = "media/image${relCounter - 1}.$ext"
                        relCounter++
                        mediaItems += Triple(rId, path, el.bytes)
                        val id = docPrId++
                        val cx = el.widthEmu.coerceIn(400_000L, 5_900_000L)
                        val cy = el.heightEmu.coerceIn(300_000L, 7_600_000L)
                        bodyBuf.append(
                            """    <w:p><w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$id" name="Figure $id" descr="${xmlEsc(el.altText)}"/><a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic><pic:nvPicPr><pic:cNvPr id="$id" name="Figure $id"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="$rId"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
"""
                        )
                    }
                }
            }
        }

        ZipOutputStream(out).use { zos ->
            val imgDefs = buildString {
                if ("png" in usedExts) append("  <Default Extension=\"png\" ContentType=\"image/png\"/>\n")
                if ("jpg" in usedExts) append("  <Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>\n")
                if ("gif" in usedExts) append("  <Default Extension=\"gif\" ContentType=\"image/gif\"/>\n")
            }
            putUtf8(
                zos,
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
$imgDefs  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>"""
            )
            putUtf8(
                zos,
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/package/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""
            )
            putUtf8(
                zos,
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <dc:title>${xmlEsc(title)}</dc:title>
  <dc:creator>${xmlEsc(author)}</dc:creator>
</cp:coreProperties>"""
            )
            putUtf8(
                zos,
                "docProps/app.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>1337 Media and File Suite</Application>
</Properties>"""
            )
            val docRels = buildString {
                append("""  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""" + "\n")
                mediaItems.forEach { (rId, path, bytes) ->
                    append("""  <Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$path"/>""" + "\n")
                    putBytes(zos, "word/$path", bytes)
                }
            }
            putUtf8(
                zos,
                "word/_rels/document.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$docRels</Relationships>"""
            )
            putUtf8(
                zos,
                "word/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
  <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="34"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="26"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:rPr><w:b/><w:sz w:val="22"/></w:rPr></w:style>
</w:styles>"""
            )
            putUtf8(
                zos,
                "word/document.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
  <w:body>
$bodyBuf    <w:sectPr/>
  </w:body>
</w:document>"""
            )
            zos.finish()
        }
    }

    private fun appendDocxTable(buf: StringBuilder, grid: OcrTableGrid) {
        if (grid.rows <= 0 || grid.cols <= 0) return
        val cellMap = grid.cells.associateBy { it.row to it.col }
        val spannedContinue = HashSet<Pair<Int, Int>>()
        val spannedHoriz = HashSet<Pair<Int, Int>>()
        val vMergeAnchorSpan = HashMap<Pair<Int, Int>, Int>()

        for (cell in grid.cells) {
            if (cell.rowSpan > 1) {
                for (dc in 0 until cell.colSpan) {
                    vMergeAnchorSpan[cell.row to (cell.col + dc)] = cell.rowSpan
                    for (dr in 1 until cell.rowSpan) {
                        spannedContinue += (cell.row + dr) to (cell.col + dc)
                    }
                }
            }
            if (cell.colSpan > 1) {
                for (dc in 1 until cell.colSpan) {
                    spannedHoriz += cell.row to (cell.col + dc)
                }
            }
        }

        buf.append("    <w:tbl><w:tblPr><w:tblBorders><w:top w:val=\"single\" w:sz=\"4\" w:color=\"CBD5E1\"/><w:left w:val=\"single\" w:sz=\"4\" w:color=\"CBD5E1\"/><w:bottom w:val=\"single\" w:sz=\"4\" w:color=\"CBD5E1\"/><w:right w:val=\"single\" w:sz=\"4\" w:color=\"CBD5E1\"/><w:insideH w:val=\"single\" w:sz=\"4\" w:color=\"E2E8F0\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:color=\"E2E8F0\"/></w:tblBorders></w:tblPr>\n")
        for (r in 0 until grid.rows) {
            buf.append("      <w:tr>")
            var c = 0
            while (c < grid.cols) {
                val key = r to c
                if (key in spannedHoriz) { c++; continue }
                val cell = cellMap[key]
                val isCont = key in spannedContinue
                val colSpan = cell?.colSpan?.coerceAtLeast(1) ?: 1
                val tcPr = buildString {
                    if (colSpan > 1) append("<w:gridSpan w:val=\"").append(colSpan).append("\"/>")
                    if (isCont) append("<w:vMerge/>")
                    else if (key in vMergeAnchorSpan) append("<w:vMerge w:val=\"restart\"/>")
                    if (cell?.isHeader == true) append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"E5E7EB\"/>")
                }
                val text = if (isCont) "" else cell?.text.orEmpty()
                val bold = if (cell?.isHeader == true) "<w:rPr><w:b/></w:rPr>" else ""
                buf.append("<w:tc><w:tcPr>").append(tcPr).append("</w:tcPr><w:p><w:r>")
                    .append(bold).append("<w:t xml:space=\"preserve\">").append(xmlEsc(text))
                    .append("</w:t></w:r></w:p></w:tc>")
                c += colSpan
            }
            buf.append("</w:tr>\n")
        }
        buf.append("    </w:tbl>\n")
    }
}

/**
 * Orchestrates PDF / scan-image digitization into editable `.xlsx` spreadsheets and `.docx` Word
 * documents by pairing digital `PdfBoxProEngine` text/image streams OR on-demand `PP-OCR` +
 * `SLANet` table structure (`TableStructureOcrEngine` with deterministic geometric grid fallback).
 */
object ScanAndPdfToOfficeDigitizer {

    suspend fun convertPdfBytesToXlsx(
        context: Context,
        pdfBytes: ByteArray,
        password: CharArray? = null,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        localAiImageEngine: LocalAiImageEngine? = null,
        pageBitmapRenderer: (suspend (pageIndex: Int) -> Bitmap?)? = null,
        outputStream: OutputStream,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val pageCount = PdfBoxProEngine.withLoadedDocument(context, pdfBytes, password) { it.numberOfPages }
        val sheets = ArrayList<DigitizedSheetSpec>(pageCount)
        for (pageIdx in 0 until pageCount) {
            onPageProgress(pageIdx, pageCount)
            val digitalSpans = runCatching {
                PdfBoxProEngine.extractPageTextAndBoxes(context, pdfBytes, pageIdx, password)
            }.getOrDefault(emptyList())

            val grid = if (digitalSpans.isNotEmpty()) {
                val regions = digitalSpans.mapNotNull { span ->
                    val r = span.boundsNorm.firstOrNull() ?: return@mapNotNull null
                    OcrTextRegion(span.text, 1f, r.left, r.top, r.right, r.bottom)
                }
                TableStructureOcrEngine.buildTableGridFromRegions(regions, ocrScript)
            } else if (pageBitmapRenderer != null && localAiImageEngine != null) {
                val bmp = pageBitmapRenderer(pageIdx)
                if (bmp != null) {
                    runCatching {
                        localAiImageEngine.createTableStructureOcrEngine()
                            .recognizeTable(bmp, script = ocrScript, recycleInput = false)
                            .getOrNull()
                    }.getOrNull()
                } else null
            } else null

            if (grid != null && grid.rows > 0) {
                sheets += DigitizedSheetSpec("Page ${pageIdx + 1}", grid)
            }
            onPageProgress(pageIdx + 1, pageCount)
        }
        OpenXmlDigitizedXlsxWriter.writeWorkbook(sheets, outputStream)
    }

    suspend fun convertScanBitmapsToXlsx(
        bitmaps: List<Bitmap>,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        localAiImageEngine: LocalAiImageEngine?,
        outputStream: OutputStream,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val sheets = ArrayList<DigitizedSheetSpec>(bitmaps.size)
        bitmaps.forEachIndexed { idx, bmp ->
            onPageProgress(idx, bitmaps.size)
            val grid = if (localAiImageEngine != null) {
                runCatching {
                    localAiImageEngine.createTableStructureOcrEngine()
                        .recognizeTable(bmp, script = ocrScript, recycleInput = false)
                        .getOrNull()
                }.getOrNull()
            } else null
            sheets += DigitizedSheetSpec(
                name = "Page ${idx + 1}",
                grid = grid ?: OcrTableGrid(1, 1, listOf(OcrTableCell(0, 0, text = "")))
            )
            onPageProgress(idx + 1, bitmaps.size)
        }
        OpenXmlDigitizedXlsxWriter.writeWorkbook(sheets, outputStream)
    }

    suspend fun convertPdfBytesToDocx(
        context: Context,
        pdfBytes: ByteArray,
        password: CharArray? = null,
        title: String,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        localAiImageEngine: LocalAiImageEngine? = null,
        pageBitmapRenderer: (suspend (pageIndex: Int) -> Bitmap?)? = null,
        outputStream: OutputStream,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val pageCount = PdfBoxProEngine.withLoadedDocument(context, pdfBytes, password) { it.numberOfPages }
        val embeddedByPage = runCatching {
            PdfBoxProEngine.extractEmbeddedImages(context, pdfBytes, password)
        }.getOrDefault(emptyList()).groupBy { it.pageIndex }

        val pages = ArrayList<DigitizedDocxPage>(pageCount)
        for (pageIdx in 0 until pageCount) {
            onPageProgress(pageIdx, pageCount)
            val digitalSpans = runCatching {
                PdfBoxProEngine.extractPageTextAndBoxes(context, pdfBytes, pageIdx, password)
            }.getOrDefault(emptyList())
            val elements = ArrayList<DigitizedDocxElement>()

            if (digitalSpans.isNotEmpty()) {
                val ordered = PdfLayoutHygieneProcessor.sortLinesInReadingOrder(
                    digitalSpans.mapNotNull { span ->
                        val r = span.boundsNorm.firstOrNull() ?: return@mapNotNull null
                        PdfRawTextLine(span.text, normRectF(r.left, r.top, r.right, r.bottom))
                    }
                )
                val medianH = ordered.map { it.bounds.normHeight() }.sorted()
                    .let { if (it.isEmpty()) 0.02f else it[it.size / 2] }
                    .coerceAtLeast(0.01f)
                for (ln in ordered) {
                    val h = ln.bounds.normHeight()
                    if (h >= medianH * 1.38f && ln.text.length <= 120) {
                        elements += DigitizedDocxElement.Heading(ln.text, level = if (h >= medianH * 1.8f) 1 else 2, rtl = ocrScript.isRtl)
                    } else {
                        elements += DigitizedDocxElement.Paragraph(ln.text, rtl = ocrScript.isRtl)
                    }
                }
                embeddedByPage[pageIdx].orEmpty().take(8).forEach { img ->
                    if (img.bytes.isNotEmpty()) {
                        val wEmu = (img.width.coerceIn(100, 1600) * 3_500L)
                        val hEmu = (img.height.coerceIn(80, 1600) * 3_500L)
                        elements += DigitizedDocxElement.Figure(img.bytes, img.format, wEmu, hEmu)
                    }
                }
            } else if (pageBitmapRenderer != null) {
                val bmp = pageBitmapRenderer(pageIdx)
                if (bmp != null) {
                    elements += extractDocxElementsFromBitmap(bmp, ocrScript, localAiImageEngine)
                }
            }
            pages += DigitizedDocxPage(elements)
            onPageProgress(pageIdx + 1, pageCount)
        }
        OpenXmlDigitizedDocxWriter.writeDocx(pages = pages, title = title, out = outputStream)
    }

    suspend fun convertScanBitmapsToDocx(
        bitmaps: List<Bitmap>,
        title: String,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        localAiImageEngine: LocalAiImageEngine?,
        outputStream: OutputStream,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val pages = ArrayList<DigitizedDocxPage>(bitmaps.size)
        bitmaps.forEachIndexed { idx, bmp ->
            onPageProgress(idx, bitmaps.size)
            pages += DigitizedDocxPage(extractDocxElementsFromBitmap(bmp, ocrScript, localAiImageEngine))
            onPageProgress(idx + 1, bitmaps.size)
        }
        OpenXmlDigitizedDocxWriter.writeDocx(pages = pages, title = title, out = outputStream)
    }

    private suspend fun extractDocxElementsFromBitmap(
        bitmap: Bitmap,
        ocrScript: OcrScript,
        localAiImageEngine: LocalAiImageEngine?
    ): List<DigitizedDocxElement> {
        val elements = ArrayList<DigitizedDocxElement>()
        val ocr = localAiImageEngine?.recognizeTextFromBitmap(
            bitmap = bitmap,
            recycleInput = false,
            perJobOverrideModelId = ocrScript.modelId
        )?.getOrNull()

        if (ocr == null || ocr.regions.isEmpty()) {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, baos)
            val aspect = bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)
            val wEmu = 5_000_000L
            return listOf(DigitizedDocxElement.Figure(baos.toByteArray(), "jpg", wEmu, (wEmu * aspect).toLong()))
        }

        val tableGrid = if (ocr.regions.size >= 4) {
            runCatching {
                localAiImageEngine.createTableStructureOcrEngine()
                    .recognizeTable(bitmap, script = ocrScript, recycleInput = false)
                    .getOrNull()
            }.getOrNull()?.takeIf { it.rows >= 2 && it.cols >= 2 }
        } else null

        if (tableGrid != null) {
            elements += DigitizedDocxElement.Table(tableGrid)
        } else {
            val medianH = ocr.regions.map { (it.bottomNorm - it.topNorm).coerceAtLeast(0.01f) }
                .sorted().let { it[it.size / 2] }
            for (reg in ocr.regions) {
                val h = (reg.bottomNorm - reg.topNorm).coerceAtLeast(0.01f)
                if (h >= medianH * 1.4f && reg.text.length <= 100) {
                    elements += DigitizedDocxElement.Heading(reg.text, level = 2, rtl = ocrScript.isRtl)
                } else {
                    elements += DigitizedDocxElement.Paragraph(reg.text, rtl = ocrScript.isRtl)
                }
            }
        }
        return elements
    }

    suspend fun convertStagedPdfOrImageToDocx(
        context: Context,
        sourceExt: String,
        stagedFile: java.io.File,
        password: CharArray?,
        title: String,
        localAiImageEngine: LocalAiImageEngine?,
        decodeBitmap: suspend () -> Bitmap,
        outputStream: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        if (sourceExt == "pdf") {
            convertPdfBytesToDocx(context, stagedFile.readBytes(), password, title, localAiImageEngine = localAiImageEngine, outputStream = outputStream, onPageProgress = onProgress)
        } else {
            val bmp = decodeBitmap()
            try {
                convertScanBitmapsToDocx(listOf(bmp), title, localAiImageEngine = localAiImageEngine, outputStream = outputStream, onPageProgress = onProgress)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    suspend fun convertStagedPdfOrImageToXlsx(
        context: Context,
        sourceExt: String,
        stagedFile: java.io.File,
        password: CharArray?,
        localAiImageEngine: LocalAiImageEngine?,
        decodeBitmap: suspend () -> Bitmap,
        outputStream: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        if (sourceExt == "pdf") {
            convertPdfBytesToXlsx(context, stagedFile.readBytes(), password, localAiImageEngine = localAiImageEngine, outputStream = outputStream, onPageProgress = onProgress)
        } else {
            val bmp = decodeBitmap()
            try {
                convertScanBitmapsToXlsx(listOf(bmp), localAiImageEngine = localAiImageEngine, outputStream = outputStream, onPageProgress = onProgress)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }
}

private fun putUtf8(zos: ZipOutputStream, entryName: String, xml: String) =
    putBytes(zos, entryName, xml.toByteArray(StandardCharsets.UTF_8))

private fun putBytes(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
    zos.putNextEntry(ZipEntry(entryName))
    zos.write(bytes)
    zos.closeEntry()
}

private fun xmlEsc(raw: String): String = buildString(raw.length + 12) {
    for (c in raw) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (c.code >= 0x20 || c == '\t' || c == '\n' || c == '\r') append(c)
        }
    }
}
