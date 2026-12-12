package com.danielsapps.suite1337.core.pdf.security

import android.content.Context
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.security.SecretVault
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.OutputStream
import java.util.UUID

enum class SignatureStampKind {
    WET_INK_SIGNATURE,
    INITIALS,
    DATE_TEXT_STAMP
}

data class VectorInkPoint(
    val xNorm: Float,
    val yNorm: Float
)

data class VectorInkStroke(
    val points: List<VectorInkPoint>,
    val strokeWidthPt: Float = 2.2f,
    val colorArgb: Int = 0xFF0D47A1.toInt()
)

data class SavedPdfSignatureStamp(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val kind: SignatureStampKind = SignatureStampKind.WET_INK_SIGNATURE,
    val strokes: List<VectorInkStroke> = emptyList(),
    val stampText: String = "",
    val colorArgb: Int = 0xFF0D47A1.toInt(),
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PdfSignaturePlacement(
    val pageIndex: Int,
    val boundsNorm: PdfNormRect,
    val item: SavedPdfSignatureStamp
)

/**
 * Pure-JSON codec + Keystore `AES-256-GCM` ([SecretVault]) encrypted repository for reusable
 * vector wet-ink signatures, initials, and approval/date stamps (also synced inside `.1337backup` v2).
 */
class PdfSignatureStampVault(
    private val secretVault: SecretVault
) {
    suspend fun loadAll(): List<SavedPdfSignatureStamp> {
        val raw = secretVault.getSecret(VAULT_KEY) ?: return emptyList()
        return decodeListJson(raw)
    }

    suspend fun save(item: SavedPdfSignatureStamp): List<SavedPdfSignatureStamp> {
        val current = loadAll().toMutableList()
        val idx = current.indexOfFirst { it.id == item.id }
        if (idx >= 0) current[idx] = item else current.add(0, item)
        val trimmed = current.take(MAX_SAVED_STAMPS)
        secretVault.putSecret(VAULT_KEY, encodeListJson(trimmed))
        return trimmed
    }

    suspend fun delete(id: String): List<SavedPdfSignatureStamp> {
        val updated = loadAll().filterNot { it.id == id }
        secretVault.putSecret(VAULT_KEY, encodeListJson(updated))
        return updated
    }

    suspend fun exportBackupJson(): String = encodeListJson(loadAll())

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int {
        if (rawJson.isBlank()) return 0
        val incoming = decodeListJson(rawJson)
        if (incoming.isEmpty() && merge) return 0
        val combined = if (merge) {
            val map = LinkedHashMap<String, SavedPdfSignatureStamp>()
            loadAll().forEach { map[it.id] = it }
            incoming.forEach { map[it.id] = it }
            map.values.toList().take(MAX_SAVED_STAMPS)
        } else {
            incoming.take(MAX_SAVED_STAMPS)
        }
        secretVault.putSecret(VAULT_KEY, encodeListJson(combined))
        return incoming.size
    }

    companion object {
        const val VAULT_KEY = "pdf_saved_vector_signatures_v1"
        private const val MAX_SAVED_STAMPS = 32

        fun encodeListJson(items: List<SavedPdfSignatureStamp>): String {
            val arr = ImmichJson.arr(
                items.map { item ->
                    ImmichJson.obj(
                        "id" to item.id,
                        "label" to item.label,
                        "kind" to item.kind.name,
                        "stampText" to item.stampText,
                        "colorArgb" to item.colorArgb,
                        "createdAtMs" to item.createdAtMs,
                        "strokes" to ImmichJson.arr(
                            item.strokes.map { stroke ->
                                ImmichJson.obj(
                                    "strokeWidthPt" to stroke.strokeWidthPt.toDouble(),
                                    "colorArgb" to stroke.colorArgb,
                                    "points" to ImmichJson.arr(
                                        stroke.points.map { pt ->
                                            ImmichJson.obj("x" to pt.xNorm.toDouble(), "y" to pt.yNorm.toDouble())
                                        }
                                    )
                                )
                            }
                        )
                    )
                }
            )
            return ImmichJson.stringify(ImmichJson.obj("items" to arr))
        }

        fun decodeListJson(rawJson: String): List<SavedPdfSignatureStamp> {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyList()
            val arr = root["items"] as? ImmichJsonArray ?: return emptyList()
            return arr.elements.mapNotNull { elem ->
                val o = elem as? ImmichJsonObject ?: return@mapNotNull null
                val id = o.nonBlankString("id") ?: return@mapNotNull null
                val label = o.string("label").orEmpty().ifBlank { "Signature" }
                val kind = SignatureStampKind.entries.firstOrNull {
                    it.name.equals(o.string("kind"), ignoreCase = true)
                } ?: SignatureStampKind.WET_INK_SIGNATURE
                val strokes = (o["strokes"] as? ImmichJsonArray)?.elements?.mapNotNull { sElem ->
                    val so = sElem as? ImmichJsonObject ?: return@mapNotNull null
                    val pts = (so["points"] as? ImmichJsonArray)?.elements?.mapNotNull { pElem ->
                        val po = pElem as? ImmichJsonObject ?: return@mapNotNull null
                        val x = po.double("x")?.toFloat() ?: return@mapNotNull null
                        val y = po.double("y")?.toFloat() ?: return@mapNotNull null
                        VectorInkPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                    }.orEmpty()
                    if (pts.isEmpty()) null else VectorInkStroke(
                        points = pts,
                        strokeWidthPt = (so.double("strokeWidthPt")?.toFloat() ?: 2.2f).coerceIn(0.6f, 12f),
                        colorArgb = so.int("colorArgb") ?: 0xFF0D47A1.toInt()
                    )
                }.orEmpty()
                SavedPdfSignatureStamp(
                    id = id,
                    label = label,
                    kind = kind,
                    strokes = strokes,
                    stampText = o.string("stampText").orEmpty(),
                    colorArgb = o.int("colorArgb") ?: 0xFF0D47A1.toInt(),
                    createdAtMs = o.long("createdAtMs") ?: 0L
                )
            }
        }
    }
}

/**
 * Pure-PDFBox renderer drawing crisp vector wet-ink signatures, initials, and bordered approval/date
 * stamps onto existing PDF pages, plus RAM-only AES/RC4 PDF decryption/unlock helper.
 */
object PdfVectorSignatureAndUnlockEngine {

    fun placeVectorSignaturesAndStampsOnPdf(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        placements: List<PdfSignaturePlacement>,
        flattenAcroForms: Boolean = false,
        outputStream: OutputStream
    ) {
        PdfBoxProEngine.withLoadedDocument(context, sourceBytes, password) { doc ->
            val byPage = placements.groupBy { it.pageIndex }
            for ((pageIdx, items) in byPage) {
                if (pageIdx !in 0 until doc.numberOfPages) continue
                val page = doc.getPage(pageIdx)
                val box = page.cropBox ?: page.mediaBox
                val ox = box.lowerLeftX
                val oy = box.lowerLeftY
                val pw = box.width.coerceAtLeast(1f)
                val ph = box.height.coerceAtLeast(1f)

                PDPageContentStream(
                    doc,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { cs ->
                    for (placement in items) {
                        val b = placement.boundsNorm
                        val rectX = ox + b.left.coerceIn(0f, 0.99f) * pw
                        val rectTopY = oy + (1f - b.top.coerceIn(0f, 0.99f)) * ph
                        val rectBottomY = oy + (1f - b.bottom.coerceIn(0.01f, 1f)) * ph
                        val rectW = ((b.right - b.left).coerceAtLeast(0.02f) * pw)
                        val rectH = (rectTopY - rectBottomY).coerceAtLeast(12f)

                        val item = placement.item
                        if (item.kind == SignatureStampKind.DATE_TEXT_STAMP || item.strokes.isEmpty()) {
                            val label = sanitizeWinAnsi(item.stampText.ifBlank { item.label })
                            val r = ((item.colorArgb ushr 16) and 0xFF) / 255f
                            val g = ((item.colorArgb ushr 8) and 0xFF) / 255f
                            val bl = (item.colorArgb and 0xFF) / 255f
                            cs.saveGraphicsState()
                            cs.setStrokingColor(r, g, bl)
                            cs.setNonStrokingColor(r, g, bl)
                            cs.setLineWidth(1.6f)
                            cs.addRect(rectX, rectBottomY, rectW, rectH)
                            cs.stroke()
                            val font = PDType1Font.HELVETICA_BOLD
                            val fontSize = (rectH * 0.42f).coerceIn(7f, 20f)
                            val txtW = runCatching { font.getStringWidth(label) / 1000f * fontSize }.getOrDefault(rectW * 0.6f)
                            val tx = rectX + ((rectW - txtW) * 0.5f).coerceAtLeast(4f)
                            val ty = rectBottomY + (rectH - fontSize * 0.72f) * 0.5f
                            cs.beginText()
                            cs.setFont(font, fontSize)
                            cs.newLineAtOffset(tx, ty)
                            cs.showText(label)
                            cs.endText()
                            cs.restoreGraphicsState()
                        } else {
                            cs.saveGraphicsState()
                            cs.setLineCapStyle(1)
                            cs.setLineJoinStyle(1)
                            for (stroke in item.strokes) {
                                if (stroke.points.size < 2) continue
                                val r = ((stroke.colorArgb ushr 16) and 0xFF) / 255f
                                val g = ((stroke.colorArgb ushr 8) and 0xFF) / 255f
                                val bl = (stroke.colorArgb and 0xFF) / 255f
                                cs.setStrokingColor(r, g, bl)
                                cs.setLineWidth(stroke.strokeWidthPt.coerceIn(0.8f, 8f))
                                val p0 = stroke.points.first()
                                cs.moveTo(rectX + p0.xNorm * rectW, rectTopY - p0.yNorm * rectH)
                                for (i in 1 until stroke.points.size) {
                                    val pt = stroke.points[i]
                                    cs.lineTo(rectX + pt.xNorm * rectW, rectTopY - pt.yNorm * rectH)
                                }
                                cs.stroke()
                            }
                            cs.restoreGraphicsState()
                        }
                    }
                }
            }
            if (flattenAcroForms) {
                runCatching { doc.documentCatalog.acroForm?.flatten() }
            }
            doc.save(outputStream)
            outputStream.flush()
        }
    }

    /**
     * Removes standard PDF encryption (AES-256 / AES-128 / RC4-128) strictly in RAM and zeroes
     * [password] in `finally`.
     */
    fun unlockAndDecryptPdf(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray,
        outputStream: OutputStream
    ) {
        try {
            PdfBoxProEngine.withLoadedDocument(context, sourceBytes, password) { doc ->
                doc.isAllSecurityToBeRemoved = true
                doc.save(outputStream)
                outputStream.flush()
            }
        } finally {
            password.fill('\u0000')
        }
    }

    private fun sanitizeWinAnsi(raw: String): String =
        raw.trim().map { if (it.code in 0x20..0x7E || it.code in 0xA0..0xFF) it else ' ' }.joinToString("")
}
