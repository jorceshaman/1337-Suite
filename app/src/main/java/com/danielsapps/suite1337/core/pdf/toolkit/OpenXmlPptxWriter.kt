package com.danielsapps.suite1337.core.pdf.toolkit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTableGrid
import com.danielsapps.suite1337.core.ai.local.OcrTextRegion
import com.danielsapps.suite1337.core.ai.local.TableStructureOcrEngine
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfLayoutHygieneProcessor
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normHeight
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normWidth
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Editable elements written onto one OpenXML `.pptx` slide in normalized `[0f..1f]` page coordinates.
 */
sealed interface PptxSlideElement {
    data class TextBox(
        val text: String,
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float,
        val fontSizePt: Float = 14f,
        val bold: Boolean = false,
        val colorHex: String = "1F2937"
    ) : PptxSlideElement

    data class Table(
        val grid: OcrTableGrid,
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float,
        val fontSizePt: Float = 10f
    ) : PptxSlideElement

    data class Image(
        val imageBytes: ByteArray,
        val extension: String = "png",
        val leftNorm: Float,
        val topNorm: Float,
        val rightNorm: Float,
        val bottomNorm: Float,
        val altText: String = "Figure"
    ) : PptxSlideElement {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Image) return false
            return extension == other.extension &&
                leftNorm == other.leftNorm &&
                topNorm == other.topNorm &&
                rightNorm == other.rightNorm &&
                bottomNorm == other.bottomNorm &&
                imageBytes.contentEquals(other.imageBytes)
        }

        override fun hashCode(): Int {
            var res = imageBytes.contentHashCode()
            res = 31 * res + extension.hashCode()
            res = 31 * res + leftNorm.toBits()
            res = 31 * res + topNorm.toBits()
            res = 31 * res + rightNorm.toBits()
            res = 31 * res + bottomNorm.toBits()
            return res
        }
    }
}

data class PptxSlideSpec(
    val widthPt: Float = 720f,
    val heightPt: Float = 405f,
    val elements: List<PptxSlideElement> = emptyList(),
    val backgroundColorHex: String = "FFFFFF",
    val notesText: String = ""
)

/**
 * Pure-ZIP/XML OpenXML `.pptx` writer producing editable PowerPoint decks (`ppt/presentation.xml`,
 * `ppt/slides/slideN.xml`, DrawingML positioned text boxes, editable `<a:tbl>` tables, and
 * embedded `<p:pic>` figures) with **zero third-party Office SDKs**.
 */
object OpenXmlPptxWriter {

    private const val EMU_PER_POINT = 12_700.0
    private const val DEFAULT_SLIDE_W_EMU = 9_144_000L // 10 inches (16:9 / 720pt)
    private const val DEFAULT_SLIDE_H_EMU = 5_143_500L // 5.625 inches (405pt)

    fun writePptx(
        slides: List<PptxSlideSpec>,
        title: String = "1337 Suite Presentation",
        author: String = "1337 Suite",
        out: OutputStream
    ) {
        val effectiveSlides = slides.ifEmpty { listOf(PptxSlideSpec()) }
        val firstSlide = effectiveSlides.first()
        val slideWEmu = (firstSlide.widthPt.coerceIn(144f, 1440f) * EMU_PER_POINT).toLong()
            .coerceAtLeast(DEFAULT_SLIDE_W_EMU / 2)
        val slideHEmu = (firstSlide.heightPt.coerceIn(144f, 1440f) * EMU_PER_POINT).toLong()
            .coerceAtLeast(DEFAULT_SLIDE_H_EMU / 2)

        val mediaEntries = ArrayList<Pair<String, ByteArray>>()
        val usedImageExts = LinkedHashSet<String>()

        ZipOutputStream(out).use { zos ->
            val slideXmlList = ArrayList<Triple<Int, String, String>>() // (num, slideXml, relsXml)
            effectiveSlides.forEachIndexed { idx, slide ->
                val slideNum = idx + 1
                val relsBuf = StringBuilder()
                relsBuf.append(
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
"""
                )
                val spTree = StringBuilder()
                var shapeId = 2
                var relId = 2
                for (el in slide.elements) {
                    when (el) {
                        is PptxSlideElement.TextBox -> {
                            if (el.text.isBlank()) continue
                            val (x, y, cx, cy) = toEmuBox(el.leftNorm, el.topNorm, el.rightNorm, el.bottomNorm, slideWEmu, slideHEmu)
                            val fontSzHundredths = (el.fontSizePt.coerceIn(6f, 96f) * 100f).roundToInt()
                            val boldAttr = if (el.bold) " b=\"1\"" else ""
                            val color = el.colorHex.trimStart('#').uppercase().takeIf { it.length == 6 } ?: "1F2937"
                            val paras = el.text.split(Regex("""\r?\n""")).joinToString("") { line ->
                                """<a:p><a:r><a:rPr lang="en-US" sz="$fontSzHundredths"$boldAttr dirty="0"><a:solidFill><a:srgbClr val="$color"/></a:solidFill></a:rPr><a:t>${xmlEsc(line)}</a:t></a:r></a:p>"""
                            }
                            spTree.append(
                                """    <p:sp>
      <p:nvSpPr>
        <p:cNvPr id="$shapeId" name="TextBox $shapeId"/>
        <p:cNvSpPr txBox="1"/>
        <p:nvPr/>
      </p:nvSpPr>
      <p:spPr>
        <a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
        <a:noFill/>
      </p:spPr>
      <p:txBody>
        <a:bodyPr wrap="square" lIns="25400" tIns="12700" rIns="25400" bIns="12700"><a:spAutoFit/></a:bodyPr>
        <a:lstStyle/>
        $paras
      </p:txBody>
    </p:sp>
"""
                            )
                            shapeId++
                        }

                        is PptxSlideElement.Table -> {
                            val grid = el.grid
                            if (grid.rows <= 0 || grid.cols <= 0) continue
                            val (x, y, cx, cy) = toEmuBox(el.leftNorm, el.topNorm, el.rightNorm, el.bottomNorm, slideWEmu, slideHEmu)
                            val colW = (cx / grid.cols.coerceAtLeast(1)).coerceAtLeast(120_000L)
                            val rowH = (cy / grid.rows.coerceAtLeast(1)).coerceAtLeast(180_000L)
                            val fontSzHundredths = (el.fontSizePt.coerceIn(6f, 36f) * 100f).roundToInt()
                            val gridColsXml = (0 until grid.cols).joinToString("") { "<a:gridCol w=\"$colW\"/>" }
                            val matrix = grid.cellMatrix()
                            val rowsXml = matrix.mapIndexed { rIdx, rowCells ->
                                val cellsXml = rowCells.joinToString("") { cellText ->
                                    val isHeader = rIdx == 0
                                    val fillHex = if (isHeader) "E5E7EB" else "FFFFFF"
                                    val boldAttr = if (isHeader) " b=\"1\"" else ""
                                    """<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="$fontSzHundredths"$boldAttr dirty="0"/><a:t>${xmlEsc(cellText)}</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="$fillHex"/></a:solidFill></a:tcPr></a:tc>"""
                                }
                                "<a:tr h=\"$rowH\">$cellsXml</a:tr>"
                            }.joinToString("")

                            spTree.append(
                                """    <p:graphicFrame>
      <p:nvGraphicFramePr>
        <p:cNvPr id="$shapeId" name="Table $shapeId"/>
        <p:cNvGraphicFramePr><a:graphicFrameLocks noGrp="1"/></p:cNvGraphicFramePr>
        <p:nvPr/>
      </p:nvGraphicFramePr>
      <p:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></p:xfrm>
      <a:graphic>
        <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table">
          <a:tbl>
            <a:tblPr firstRow="1" bandRow="1"/>
            <a:tblGrid>$gridColsXml</a:tblGrid>
            $rowsXml
          </a:tbl>
        </a:graphicData>
      </a:graphic>
    </p:graphicFrame>
"""
                            )
                            shapeId++
                        }

                        is PptxSlideElement.Image -> {
                            if (el.imageBytes.isEmpty()) continue
                            val ext = el.extension.lowercase().let { if (it == "jpeg") "jpg" else it }
                                .takeIf { it in setOf("png", "jpg", "webp") } ?: "png"
                            usedImageExts += ext
                            val mediaIndex = mediaEntries.size + 1
                            val mediaFileName = "image$mediaIndex.$ext"
                            mediaEntries += ("ppt/media/$mediaFileName" to el.imageBytes)
                            val rId = "rId$relId"
                            relId++
                            relsBuf.append(
                                """  <Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$mediaFileName"/>
"""
                            )
                            val (x, y, cx, cy) = toEmuBox(el.leftNorm, el.topNorm, el.rightNorm, el.bottomNorm, slideWEmu, slideHEmu)
                            spTree.append(
                                """    <p:pic>
      <p:nvPicPr>
        <p:cNvPr id="$shapeId" name="Picture $shapeId" descr="${xmlEsc(el.altText)}"/>
        <p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr>
        <p:nvPr/>
      </p:nvPicPr>
      <p:blipFill>
        <a:blip r:embed="$rId"/>
        <a:stretch><a:fillRect/></a:stretch>
      </p:blipFill>
      <p:spPr>
        <a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
      </p:spPr>
    </p:pic>
"""
                            )
                            shapeId++
                        }
                    }
                }
                relsBuf.append("</Relationships>")
                val bgHex = slide.backgroundColorHex.trimStart('#').uppercase().takeIf { it.length == 6 } ?: "FFFFFF"
                val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:bg><p:bgPr><a:solidFill><a:srgbClr val="$bgHex"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
$spTree    </p:spTree>
  </p:cSld>
  <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sld>"""
                slideXmlList += Triple(slideNum, slideXml, relsBuf.toString())
            }

            // [Content_Types].xml
            val slideOverrides = slideXmlList.joinToString("\n") { (num, _, _) ->
                """  <Override PartName="/ppt/slides/slide$num.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>"""
            }
            val imgDefaults = buildString {
                if ("png" in usedImageExts) append("  <Default Extension=\"png\" ContentType=\"image/png\"/>\n")
                if ("jpg" in usedImageExts) append("  <Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>\n")
                if ("webp" in usedImageExts) append("  <Default Extension=\"webp\" ContentType=\"image/webp\"/>\n")
            }
            putUtf8(
                zos,
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
$imgDefaults  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
  <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
  <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
  <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
$slideOverrides
</Types>"""
            )

            putUtf8(
                zos,
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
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
  <Slides>${slideXmlList.size}</Slides>
</Properties>"""
            )

            val sldIdLst = slideXmlList.joinToString("\n") { (num, _, _) ->
                """    <p:sldId id="${255 + num}" r:id="rId${num + 2}"/>"""
            }
            putUtf8(
                zos,
                "ppt/presentation.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
  <p:sldIdLst>
$sldIdLst
  </p:sldIdLst>
  <p:sldSz cx="$slideWEmu" cy="$slideHEmu"/>
  <p:notesSz cx="$slideHEmu" cy="$slideWEmu"/>
</p:presentation>"""
            )

            val slideRels = slideXmlList.joinToString("\n") { (num, _, _) ->
                """  <Relationship Id="rId${num + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$num.xml"/>"""
            }
            putUtf8(
                zos,
                "ppt/_rels/presentation.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>
$slideRels
</Relationships>"""
            )

            putUtf8(zos, "ppt/theme/theme1.xml", MINIMAL_THEME_XML)
            putUtf8(zos, "ppt/slideMasters/slideMaster1.xml", MINIMAL_SLIDE_MASTER_XML)
            putUtf8(
                zos,
                "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
</Relationships>"""
            )
            putUtf8(zos, "ppt/slideLayouts/slideLayout1.xml", MINIMAL_SLIDE_LAYOUT_XML)
            putUtf8(
                zos,
                "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""
            )

            slideXmlList.forEach { (num, slideXml, relsXml) ->
                putUtf8(zos, "ppt/slides/slide$num.xml", slideXml)
                putUtf8(zos, "ppt/slides/_rels/slide$num.xml.rels", relsXml)
            }
            mediaEntries.forEach { (path, bytes) ->
                putBytes(zos, path, bytes)
            }
            zos.finish()
        }
    }

    private fun toEmuBox(
        leftNorm: Float,
        topNorm: Float,
        rightNorm: Float,
        bottomNorm: Float,
        slideWEmu: Long,
        slideHEmu: Long
    ): LongArray {
        val l = min(leftNorm, rightNorm).coerceIn(0f, 0.99f)
        val t = min(topNorm, bottomNorm).coerceIn(0f, 0.99f)
        val r = max(leftNorm, rightNorm).coerceIn(l + 0.01f, 1f)
        val b = max(topNorm, bottomNorm).coerceIn(t + 0.01f, 1f)
        val x = (l * slideWEmu).toLong().coerceAtLeast(0L)
        val y = (t * slideHEmu).toLong().coerceAtLeast(0L)
        val cx = ((r - l) * slideWEmu).toLong().coerceAtLeast(63_500L)
        val cy = ((b - t) * slideHEmu).toLong().coerceAtLeast(63_500L)
        return longArrayOf(x, y, cx, cy)
    }

    private fun putUtf8(zos: ZipOutputStream, entryName: String, xml: String) {
        putBytes(zos, entryName, xml.toByteArray(StandardCharsets.UTF_8))
    }

    private fun putBytes(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun xmlEsc(raw: String): String = buildString(raw.length + 16) {
        for (c in raw) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\u0000' -> Unit
                else -> if (c.code >= 0x20 || c == '\n' || c == '\r' || c == '\t') append(c)
            }
        }
    }

    private const val MINIMAL_THEME_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Suite1337">
  <a:themeElements>
    <a:clrScheme name="Suite1337">
      <a:dk1><a:srgbClr val="111827"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
      <a:dk2><a:srgbClr val="1F2937"/></a:dk2><a:lt2><a:srgbClr val="F3F4F6"/></a:lt2>
      <a:accent1><a:srgbClr val="2563EB"/></a:accent1><a:accent2><a:srgbClr val="0891B2"/></a:accent2>
      <a:accent3><a:srgbClr val="16A34A"/></a:accent3><a:accent4><a:srgbClr val="D97706"/></a:accent4>
      <a:accent5><a:srgbClr val="7C3AED"/></a:accent5><a:accent6><a:srgbClr val="DC2626"/></a:accent6>
      <a:hlink><a:srgbClr val="2563EB"/></a:hlink><a:folHlink><a:srgbClr val="7C3AED"/></a:folHlink>
    </a:clrScheme>
    <a:fontScheme name="Suite1337">
      <a:majorFont><a:latin typeface="Calibri"/></a:majorFont>
      <a:minorFont><a:latin typeface="Calibri"/></a:minorFont>
    </a:fontScheme>
    <a:fmtScheme name="Suite1337"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme>
  </a:themeElements>
</a:theme>"""

    private const val MINIMAL_SLIDE_MASTER_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld>
  <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
  <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""

    private const val MINIMAL_SLIDE_LAYOUT_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank" preserve="1">
  <p:cSld name="Blank"><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr></p:spTree></p:cSld>
  <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sldLayout>"""
}

/**
 * Converts digital or scanned PDF pages and whiteboard/slide scans into editable `.pptx` slides
 * using `PdfBoxProEngine` text boxes, `PP-OCR` + `SLANet` table structure recognition, and
 * embedded/cropped figures.
 */
object PdfAndScanToPptxConverter {

    suspend fun convertPdfBytesToPptx(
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
        val embeddedImages = runCatching {
            PdfBoxProEngine.extractEmbeddedImages(context, pdfBytes, password)
        }.getOrDefault(emptyList()).groupBy { it.pageIndex }

        val slides = ArrayList<PptxSlideSpec>(pageCount)
        for (pageIdx in 0 until pageCount) {
            onPageProgress(pageIdx, pageCount)
            val (pw, ph) = PdfBoxProEngine.withLoadedDocument(context, pdfBytes, password) { doc ->
                val box = doc.getPage(pageIdx).cropBox ?: doc.getPage(pageIdx).mediaBox
                box.width.coerceAtLeast(1f) to box.height.coerceAtLeast(1f)
            }
            val digitalSpans = runCatching {
                PdfBoxProEngine.extractPageTextAndBoxes(context, pdfBytes, pageIdx, password)
            }.getOrDefault(emptyList())

            val elements = ArrayList<PptxSlideElement>()
            if (digitalSpans.isNotEmpty()) {
                val ordered = PdfLayoutHygieneProcessor.sortLinesInReadingOrder(
                    digitalSpans.mapNotNull { span ->
                        val r = span.boundsNorm.firstOrNull() ?: return@mapNotNull null
                        PdfRawTextLine(span.text, normRectF(r.left, r.top, r.right, r.bottom))
                    }
                )
                ordered.forEachIndexed { idx, ln ->
                    val estFontPt = (ln.bounds.normHeight() * ph * 0.72f).coerceIn(8f, 38f)
                    elements += PptxSlideElement.TextBox(
                        text = ln.text,
                        leftNorm = ln.bounds.left,
                        topNorm = ln.bounds.top,
                        rightNorm = ln.bounds.right,
                        bottomNorm = ln.bounds.bottom,
                        fontSizePt = estFontPt,
                        bold = idx == 0 && estFontPt >= 16f
                    )
                }
                val pageImgs = embeddedImages[pageIdx].orEmpty()
                pageImgs.take(6).forEachIndexed { imgIdx, info ->
                    if (info.bytes.isNotEmpty()) {
                        val top = (0.12f + imgIdx * 0.22f).coerceAtMost(0.75f)
                        elements += PptxSlideElement.Image(
                            imageBytes = info.bytes,
                            extension = info.format,
                            leftNorm = 0.55f,
                            topNorm = top,
                            rightNorm = 0.94f,
                            bottomNorm = (top + 0.20f).coerceAtMost(0.95f)
                        )
                    }
                }
            } else if (pageBitmapRenderer != null) {
                val bmp = pageBitmapRenderer(pageIdx)
                if (bmp != null) {
                    val slideElements = analyzeScanBitmapToElements(
                        bitmap = bmp,
                        slideHeightPt = ph,
                        script = ocrScript,
                        localAiImageEngine = localAiImageEngine
                    )
                    elements.addAll(slideElements)
                }
            }
            slides += PptxSlideSpec(widthPt = pw, heightPt = ph, elements = elements)
            onPageProgress(pageIdx + 1, pageCount)
        }
        OpenXmlPptxWriter.writePptx(slides = slides, title = title, out = outputStream)
    }

    suspend fun convertScanBitmapsToPptx(
        bitmaps: List<Bitmap>,
        title: String,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        localAiImageEngine: LocalAiImageEngine? = null,
        outputStream: OutputStream,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val slides = ArrayList<PptxSlideSpec>(bitmaps.size)
        bitmaps.forEachIndexed { idx, bmp ->
            onPageProgress(idx, bitmaps.size)
            val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
            val (wPt, hPt) = if (aspect >= 1f) 720f to (720f / aspect).coerceIn(240f, 720f)
            else (540f * aspect).coerceIn(240f, 540f) to 540f
            val els = analyzeScanBitmapToElements(bmp, hPt, ocrScript, localAiImageEngine)
            slides += PptxSlideSpec(widthPt = wPt, heightPt = hPt, elements = els)
            onPageProgress(idx + 1, bitmaps.size)
        }
        OpenXmlPptxWriter.writePptx(slides = slides, title = title, out = outputStream)
    }

    private suspend fun analyzeScanBitmapToElements(
        bitmap: Bitmap,
        slideHeightPt: Float,
        script: OcrScript,
        localAiImageEngine: LocalAiImageEngine?
    ): List<PptxSlideElement> {
        val engine = localAiImageEngine ?: return listOf(bitmapAsFullImage(bitmap))
        val elements = ArrayList<PptxSlideElement>()
        val ocr = engine.recognizeTextFromBitmap(bitmap, recycleInput = false, perJobOverrideModelId = script.modelId).getOrNull()
        val tableGrid = if (ocr != null && ocr.regions.size >= 4) {
            runCatching {
                engine.createTableStructureOcrEngine().recognizeTable(bitmap, script = script, recycleInput = false).getOrNull()
            }.getOrNull()?.takeIf { it.rows >= 2 && it.cols >= 2 }
        } else null

        if (ocr == null || ocr.regions.isEmpty()) {
            return listOf(bitmapAsFullImage(bitmap))
        }

        if (tableGrid != null) {
            elements += PptxSlideElement.Table(
                grid = tableGrid,
                leftNorm = 0.06f,
                topNorm = 0.14f,
                rightNorm = 0.94f,
                bottomNorm = 0.88f
            )
        } else {
            ocr.regions.forEach { reg: OcrTextRegion ->
                val hNorm = (reg.bottomNorm - reg.topNorm).coerceAtLeast(0.015f)
                val fontPt = (hNorm * slideHeightPt * 0.72f).coerceIn(8f, 36f)
                elements += PptxSlideElement.TextBox(
                    text = reg.text,
                    leftNorm = reg.leftNorm,
                    topNorm = reg.topNorm,
                    rightNorm = reg.rightNorm,
                    bottomNorm = reg.bottomNorm,
                    fontSizePt = fontPt
                )
            }
        }
        return elements
    }

    private fun bitmapAsFullImage(bitmap: Bitmap): PptxSlideElement.Image {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, baos)
        return PptxSlideElement.Image(
            imageBytes = baos.toByteArray(),
            extension = "jpg",
            leftNorm = 0.02f,
            topNorm = 0.02f,
            rightNorm = 0.98f,
            bottomNorm = 0.98f
        )
    }
}
