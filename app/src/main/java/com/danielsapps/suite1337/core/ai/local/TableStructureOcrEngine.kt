package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxTensor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Supported on-demand multilingual PaddleOCR v4/v5 recognizer scripts.
 * All weights remain 0 KB bundled and are leased sequentially via [OnnxSessionPool].
 */
enum class OcrScript(
    val modelId: String,
    val displayLabel: String,
    val isRtl: Boolean = false
) {
    ENGLISH("paddleocr-mobile", "English"),
    LATIN("ppocr-v5-latin", "Latin (EU)"),
    CJK("ppocr-v5-cjk", "CJK (ZH/JA)"),
    CYRILLIC("ppocr-v4-cyrillic", "Cyrillic"),
    ARABIC("ppocr-v4-arabic", "Arabic (RTL)", isRtl = true),
    DEVANAGARI("ppocr-v4-devanagari", "Devanagari"),
    KOREAN("ppocr-v4-korean", "Korean");

    val resolvedCatalogModelId: String
        get() = LocalAiModelRegistry.normalizeCatalogModelId(modelId) ?: modelId

    /**
     * Converts visual left-to-right CTC decoding output into logical reading order for RTL scripts
     * while leaving embedded Latin/digit runs in natural left-to-right order.
     */
    fun normalizeVisualToLogical(text: String): String {
        if (!isRtl || text.isBlank()) return text
        val hasArabic = text.any { c ->
            c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\uFB50'..'\uFEFF'
        }
        if (!hasArabic) return text
        // Keep strings that already start with an RTL codepoint as logical; reverse visual-order segments.
        val trimmed = text.trim()
        val firstStrong = trimmed.firstOrNull { !it.isWhitespace() && it !in ".,;:!?()[]{}<>-–—/" }
        val lastStrong = trimmed.lastOrNull { !it.isWhitespace() && it !in ".,;:!?()[]{}<>-–—/" }
        val startsLtr = firstStrong != null && firstStrong.code < 0x0590
        val endsRtl = lastStrong != null && lastStrong in '\u0590'..'\u08FF'
        if (startsLtr && !endsRtl) return trimmed

        // Reverse characters outside contiguous ASCII alphanumeric runs.
        val reversed = StringBuilder(trimmed.length)
        var i = trimmed.length - 1
        while (i >= 0) {
            val ch = trimmed[i]
            if (ch.isAsciiAlnum()) {
                val end = i
                while (i > 0 && (trimmed[i - 1].isAsciiAlnum() || trimmed[i - 1] in ".,/-:")) {
                    i--
                }
                reversed.append(trimmed.substring(i, end + 1))
                i--
            } else {
                reversed.append(mirrorBracket(ch))
                i--
            }
        }
        return reversed.toString()
    }

    private fun Char.isAsciiAlnum(): Boolean =
        this in '0'..'9' || this in 'a'..'z' || this in 'A'..'Z'

    private fun mirrorBracket(ch: Char): Char = when (ch) {
        '(' -> ')'
        ')' -> '('
        '[' -> ']'
        ']' -> '['
        '{' -> '}'
        '}' -> '{'
        '<' -> '>'
        '>' -> '<'
        else -> ch
    }
}

data class OcrTableCell(
    val row: Int,
    val col: Int,
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
    val text: String,
    val isHeader: Boolean = false,
    val bounds: Rect? = null
)

data class OcrTableGrid(
    val rows: Int,
    val cols: Int,
    val cells: List<OcrTableCell>,
    val rawStructureHtml: String = "",
    val usedSlanetModel: Boolean = false,
    val script: OcrScript = OcrScript.ENGLISH
) {
    /**
     * Expands merged spans into a dense `rows x cols` rectangular matrix placing each cell's text
     * at its anchor `[row][col]` (repeating empty string in spanned slots for RFC 4180 CSV export).
     */
    fun cellMatrix(): List<List<String>> {
        if (rows <= 0 || cols <= 0) return emptyList()
        val matrix = Array(rows) { Array(cols) { "" } }
        for (cell in cells) {
            if (cell.row in 0 until rows && cell.col in 0 until cols) {
                matrix[cell.row][cell.col] = cell.text
            }
        }
        return matrix.map { it.toList() }
    }
}

internal object PaddleOcrTensorShapeResolver {
    fun resolveRecognizerInputHeight(shape: LongArray?, fallbackRecHeight: Int = 32): Int {
        val fallback = fallbackRecHeight.coerceIn(24, 96)
        if (shape == null || shape.size < 4) return fallback
        val heightDim = if (shape[1] == 1L || shape[1] == 3L || shape[1] == 4L) {
            shape[2]
        } else if (shape[3] == 1L || shape[3] == 3L || shape[3] == 4L) {
            shape[1]
        } else {
            shape[2]
        }
        return heightDim.toInt().takeIf { it in 24..96 } ?: fallback
    }
}

/**
 * Pure-Kotlin / On-Device `SLANet` table structure recognition engine paired with multilingual
 * PaddleOCR text recognizers, producing cell-aligned HTML, CSV, and OpenXML `.xlsx` exports.
 *
 * When `slanet-table-ocr` is not yet installed, [recognizeTable] falls back deterministically to
 * geometric Y-row / X-column clustering over recognized [OcrTextRegion] bounding boxes so table
 * export always remains available offline without bundling weights in `assets/`.
 */
class TableStructureOcrEngine(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val imageEngine: LocalAiImageEngine
) {
    suspend fun recognizeTable(
        bitmap: Bitmap,
        script: OcrScript = OcrScript.ENGLISH,
        recycleInput: Boolean = false
    ): Result<OcrTableGrid> = withContext(Dispatchers.Default) {
        runCatching {
            try {
                sessionPool.withSequentialInference(consumer = "pp_ocr_table") {
                    val ocrResult = imageEngine.recognizeTextFromBitmap(
                        bitmap = bitmap,
                        recycleInput = false,
                        perJobOverrideModelId = script.resolvedCatalogModelId
                    ).getOrThrow()

                    val slanetModel = modelRepository.resolveModelForCapability(
                        capability = LocalAiCapability.LOCAL_OCR,
                        requiredPipelineKind = LocalAiPipelineKind.SLANET_TABLE_STRUCTURE
                    )

                    if (slanetModel != null) {
                        val runAttempt = runCatching {
                            runSlanetOnBitmap(bitmap, slanetModel, ocrResult.regions, script)
                        }.getOrNull()
                        if (runAttempt != null && runAttempt.cells.isNotEmpty()) {
                            return@withSequentialInference runAttempt
                        }
                    }

                    buildTableGridFromRegions(ocrResult.regions, script = script)
                }
            } finally {
                if (recycleInput && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private suspend fun runSlanetOnBitmap(
        source: Bitmap,
        resolved: ResolvedLocalModel,
        regions: List<OcrTextRegion>,
        script: OcrScript
    ): OcrTableGrid {
        val targetSide = resolved.spec.inputSize.coerceIn(256, 640)
        val scale = min(
            targetSide.toFloat() / source.width.coerceAtLeast(1).toFloat(),
            targetSide.toFloat() / source.height.coerceAtLeast(1).toFloat()
        )
        val scaledW = (source.width * scale).roundToInt().coerceIn(1, targetSide)
        val scaledH = (source.height * scale).roundToInt().coerceIn(1, targetSide)

        val padded = Bitmap.createBitmap(targetSide, targetSide, Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(source, scaledW, scaledH, true)
        try {
            val canvas = Canvas(padded)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(scaled, 0f, 0f, null)
        } finally {
            if (scaled !== source) scaled.recycle()
        }

        val vocabFile = resolved.fileForRole(LocalAiArtifact.ROLE_VOCAB, LocalAiArtifact.ROLE_LABELS)
        val vocab = sessionPool.leaseManager.getOrLoadPaddleCharset(
            modelKey = resolved.spec.id,
            charsetFile = vocabFile,
            fallback = DEFAULT_SLANET_TOKENS
        )

        val pixels = IntArray(targetSide * targetSide)
        try {
            padded.getPixels(pixels, 0, targetSide, 0, 0, targetSide, targetSide)
        } finally {
            padded.recycle()
        }
        val planeSize = targetSide * targetSide
        val floats = FloatArray(3 * planeSize)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (i in 0 until planeSize) {
            val px = pixels[i]
            floats[i] = ((Color.red(px) / 255f) - mean[0]) / std[0]
            floats[planeSize + i] = ((Color.green(px) / 255f) - mean[1]) / std[1]
            floats[2 * planeSize + i] = ((Color.blue(px) / 255f) - mean[2]) / std[2]
        }

        val (tokens, boxesNorm) = sessionPool.withSession(
            resolved.primaryFile,
            slot = OnnxSessionPool.SLOT_SECONDARY
        ) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session)
            OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(floats),
                longArrayOf(1, 3, targetSide.toLong(), targetSide.toLong())
            ).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    if (result.size() == 0) return@use emptyList<String>() to emptyList<FloatArray>()
                    val first = result.get(0) as? OnnxTensor ?: return@use emptyList<String>() to emptyList<FloatArray>()
                    val decodedTokens = decodeStructureLogits(first, vocab)
                    val decodedBoxes = if (result.size() >= 2) {
                        val locTensor = result.get(1) as? OnnxTensor
                        if (locTensor != null) decodeStructureBoxes(locTensor, scaledW, scaledH, targetSide) else emptyList()
                    } else {
                        emptyList()
                    }
                    decodedTokens to decodedBoxes
                }
            }
        }

        if (tokens.isEmpty()) {
            return buildTableGridFromRegions(regions, script = script)
        }
        val cellTexts = assignRegionsToCellBoxes(regions, boxesNorm)
        return assembleGridFromStructureTokens(
            tokens = tokens,
            cellTexts = cellTexts,
            script = script,
            usedSlanetModel = true
        )
    }

    private fun decodeStructureLogits(tensor: OnnxTensor, vocab: List<String>): List<String> {
        val shape = tensor.info.shape
        val buf = tensor.floatBuffer ?: return emptyList()
        val total = buf.remaining()
        val arr = FloatArray(total)
        buf.duplicate().get(arr)
        val steps = shape.getOrNull(shape.lastIndex - 1)?.toInt() ?: return emptyList()
        val classes = shape.lastOrNull()?.toInt() ?: return emptyList()
        if (steps <= 0 || classes <= 0 || arr.size < steps * classes) return emptyList()

        val out = ArrayList<String>(steps)
        for (t in 0 until steps) {
            val base = t * classes
            var bestIdx = 0
            var bestScore = Float.NEGATIVE_INFINITY
            for (c in 0 until classes) {
                val v = arr[base + c]
                if (v > bestScore) {
                    bestScore = v
                    bestIdx = c
                }
            }
            if (bestIdx == 0) continue // sos/blank
            val tok = vocab.getOrNull(bestIdx - 1).orEmpty()
            if (tok.equals("eos", ignoreCase = true) || tok == "</s>") break
            if (tok.isNotBlank()) out += tok
        }
        return out
    }

    private fun decodeStructureBoxes(
        tensor: OnnxTensor,
        scaledW: Int,
        scaledH: Int,
        targetSide: Int
    ): List<FloatArray> {
        val shape = tensor.info.shape
        val buf = tensor.floatBuffer ?: return emptyList()
        val arr = FloatArray(buf.remaining())
        buf.duplicate().get(arr)
        val steps = shape.getOrNull(shape.lastIndex - 1)?.toInt() ?: return emptyList()
        val coords = shape.lastOrNull()?.toInt() ?: return emptyList()
        if (steps <= 0 || coords < 4) return emptyList()
        val normScaleX = targetSide.toFloat() / scaledW.coerceAtLeast(1).toFloat()
        val normScaleY = targetSide.toFloat() / scaledH.coerceAtLeast(1).toFloat()
        val out = ArrayList<FloatArray>(steps)
        for (t in 0 until steps) {
            val base = t * coords
            if (base + coords > arr.size) break
            // SLANet emits either 4-coord [x1,y1,x2,y2] or 8-coord polygon [x1,y1..x4,y4] normalized to padded square.
            val (l, tp, r, b) = if (coords >= 8) {
                val xs = listOf(arr[base], arr[base + 2], arr[base + 4], arr[base + 6])
                val ys = listOf(arr[base + 1], arr[base + 3], arr[base + 5], arr[base + 7])
                listOf(xs.min(), ys.min(), xs.max(), ys.max())
            } else {
                listOf(arr[base], arr[base + 1], arr[base + 2], arr[base + 3])
            }
            out += floatArrayOf(
                (l * normScaleX).coerceIn(0f, 1f),
                (tp * normScaleY).coerceIn(0f, 1f),
                (r * normScaleX).coerceIn(0f, 1f),
                (b * normScaleY).coerceIn(0f, 1f)
            )
        }
        return out
    }

    private fun assignRegionsToCellBoxes(
        regions: List<OcrTextRegion>,
        cellBoxes: List<FloatArray>
    ): List<String> {
        if (cellBoxes.isEmpty()) return regions.map { it.text }
        val assigned = Array(cellBoxes.size) { mutableListOf<OcrTextRegion>() }
        for (region in regions) {
            val cx = (region.leftNorm + region.rightNorm) * 0.5f
            val cy = (region.topNorm + region.bottomNorm) * 0.5f
            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in cellBoxes.indices) {
                val box = cellBoxes[i]
                val inside = cx in box[0]..box[2] && cy in box[1]..box[3]
                val bcx = (box[0] + box[2]) * 0.5f
                val bcy = (box[1] + box[3]) * 0.5f
                val dist = abs(cx - bcx) + abs(cy - bcy)
                if (inside && (bestIdx < 0 || dist < bestDist)) {
                    bestIdx = i
                    bestDist = dist
                }
            }
            if (bestIdx >= 0) assigned[bestIdx] += region
        }
        return assigned.map { bucket ->
            bucket.sortedWith(compareBy<OcrTextRegion> { it.topNorm }.thenBy { it.leftNorm })
                .joinToString(" ") { it.text.trim() }
                .trim()
        }
    }

    companion object {
        private val SPAN_REGEX = Regex("""(rowspan|colspan)\s*=\s*["']?(\d+)["']?""", RegexOption.IGNORE_CASE)

        private val DEFAULT_SLANET_TOKENS = listOf(
            "<thead>", "</thead>", "<tbody>", "</tbody>", "<tr>", "</tr>",
            "<td>", "</td>", "<th>", "</th>", "<td", "</td>", ">",
            " colspan=\"2\"", " colspan=\"3\"", " colspan=\"4\"",
            " rowspan=\"2\"", " rowspan=\"3\"", " rowspan=\"4\""
        )

        /**
         * Pure-JVM assembler turning SLANet HTML structure tokens (including multi-token `<td`,
         * `colspan="2"`, `rowspan="2"`, `>`) and sequential cell text strings into a normalized
         * [OcrTableGrid] with accurate row/col occupancy tracking.
         */
        fun assembleGridFromStructureTokens(
            tokens: List<String>,
            cellTexts: List<String>,
            script: OcrScript = OcrScript.ENGLISH,
            usedSlanetModel: Boolean = false
        ): OcrTableGrid {
            val cells = mutableListOf<OcrTableCell>()
            val occupied = mutableSetOf<Pair<Int, Int>>()
            var inHead = false
            var row = -1
            var col = 0
            var maxCols = 0
            var cellIdx = 0
            var pendingOpenTag: StringBuilder? = null
            var inCell = false
            var curRowSpan = 1
            var curColSpan = 1
            var curIsHeader = false

            fun advanceToFreeCol() {
                while ((row to col) in occupied) col++
            }

            fun openCell(header: Boolean, rowSpan: Int, colSpan: Int) {
                if (row < 0) row = 0
                advanceToFreeCol()
                val safeRowSpan = rowSpan.coerceIn(1, 64)
                val safeColSpan = colSpan.coerceIn(1, 64)
                val text = cellTexts.getOrNull(cellIdx++).orEmpty().trim()
                cells += OcrTableCell(
                    row = row,
                    col = col,
                    rowSpan = safeRowSpan,
                    colSpan = safeColSpan,
                    text = text,
                    isHeader = header || inHead
                )
                for (dr in 0 until safeRowSpan) {
                    for (dc in 0 until safeColSpan) {
                        occupied += (row + dr) to (col + dc)
                    }
                }
                col += safeColSpan
                maxCols = max(maxCols, col)
                inCell = true
            }

            for (raw in tokens) {
                val tok = raw.trim()
                if (tok.isEmpty()) continue
                val lower = tok.lowercase(Locale.US)

                if (pendingOpenTag != null) {
                    pendingOpenTag.append(' ').append(tok)
                    if (tok.contains('>')) {
                        val tagStr = pendingOpenTag.toString()
                        pendingOpenTag = null
                        val spans = parseSpans(tagStr)
                        openCell(
                            header = tagStr.lowercase(Locale.US).startsWith("<th"),
                            rowSpan = spans.first,
                            colSpan = spans.second
                        )
                    }
                    continue
                }

                when {
                    lower.startsWith("<thead") -> inHead = true
                    lower.startsWith("</thead") -> inHead = false
                    lower.startsWith("<tr") -> {
                        row++
                        col = 0
                        inCell = false
                    }
                    lower.startsWith("</tr") -> {
                        inCell = false
                        maxCols = max(maxCols, col)
                    }
                    lower == "<td>" || lower == "<th>" -> {
                        openCell(header = lower == "<th>", rowSpan = 1, colSpan = 1)
                    }
                    lower.startsWith("<td") || lower.startsWith("<th") -> {
                        if (tok.contains('>')) {
                            val spans = parseSpans(tok)
                            openCell(
                                header = lower.startsWith("<th"),
                                rowSpan = spans.first,
                                colSpan = spans.second
                            )
                        } else {
                            pendingOpenTag = StringBuilder(tok)
                            curRowSpan = 1
                            curColSpan = 1
                            curIsHeader = lower.startsWith("<th")
                        }
                    }
                    lower == "</td>" || lower == "</th>" -> {
                        if (!inCell) {
                            // Unpaired closing tag still keeps text aligned gracefully
                            openCell(header = curIsHeader, rowSpan = curRowSpan, colSpan = curColSpan)
                        }
                        inCell = false
                    }
                }
            }

            val rowCount = if (cells.isEmpty()) 0 else cells.maxOf { it.row + it.rowSpan }
            val colCount = max(maxCols, cells.maxOfOrNull { it.col + it.colSpan } ?: 0)
            val provisional = OcrTableGrid(
                rows = rowCount,
                cols = colCount,
                cells = cells,
                usedSlanetModel = usedSlanetModel,
                script = script
            )
            return provisional.copy(rawStructureHtml = TableOcrExporter.toHtml(provisional))
        }

        private fun parseSpans(tag: String): Pair<Int, Int> {
            var rSpan = 1
            var cSpan = 1
            SPAN_REGEX.findAll(tag).forEach { m ->
                val attr = m.groupValues[1].lowercase(Locale.US)
                val v = m.groupValues[2].toIntOrNull()?.coerceIn(1, 64) ?: 1
                if (attr == "rowspan") rSpan = v else cSpan = v
            }
            return rSpan to cSpan
        }

        /**
         * Pure-JVM geometric fallback clustering normalized [OcrTextRegion] bounding boxes
         * into rows (Y-center overlap) and aligned columns (X-center clustering).
         */
        fun buildTableGridFromRegions(
            regions: List<OcrTextRegion>,
            script: OcrScript = OcrScript.ENGLISH
        ): OcrTableGrid {
            val clean = regions.filter { it.text.isNotBlank() }
            if (clean.isEmpty()) return OcrTableGrid(0, 0, emptyList(), script = script)

            val sortedByY = clean.sortedBy { (it.topNorm + it.bottomNorm) * 0.5f }
            val rowBuckets = mutableListOf<MutableList<OcrTextRegion>>()
            for (r in sortedByY) {
                val cy = (r.topNorm + r.bottomNorm) * 0.5f
                val h = (r.bottomNorm - r.topNorm).coerceAtLeast(0.015f)
                val match = rowBuckets.lastOrNull { bucket ->
                    val bcy = bucket.map { (it.topNorm + it.bottomNorm) * 0.5f }.average().toFloat()
                    val bh = bucket.map { (it.bottomNorm - it.topNorm).coerceAtLeast(0.015f) }.average().toFloat()
                    abs(cy - bcy) <= max(h, bh) * 0.65f
                }
                if (match != null) match += r else rowBuckets += mutableListOf(r)
            }

            // Build global column anchors by clustering region left/center X positions.
            val centers = clean.map { it.leftNorm }.sorted()
            val colAnchors = mutableListOf<Float>()
            val colTolerance = 0.08f
            for (x in centers) {
                val existingIdx = colAnchors.indexOfFirst { abs(it - x) <= colTolerance }
                if (existingIdx >= 0) {
                    colAnchors[existingIdx] = (colAnchors[existingIdx] + x) * 0.5f
                } else {
                    colAnchors += x
                }
            }
            colAnchors.sort()

            val cells = mutableListOf<OcrTableCell>()
            rowBuckets.forEachIndexed { rIdx, bucket ->
                val ordered = if (script.isRtl) {
                    bucket.sortedByDescending { it.rightNorm }
                } else {
                    bucket.sortedBy { it.leftNorm }
                }
                val perCol = LinkedHashMap<Int, MutableList<String>>()
                for (region in ordered) {
                    val cIdx = colAnchors.indices.minByOrNull { abs(colAnchors[it] - region.leftNorm) } ?: 0
                    val mappedCol = if (script.isRtl) (colAnchors.lastIndex - cIdx).coerceAtLeast(0) else cIdx
                    perCol.getOrPut(mappedCol) { mutableListOf() }.add(region.text.trim())
                }
                for ((cIdx, texts) in perCol) {
                    cells += OcrTableCell(
                        row = rIdx,
                        col = cIdx,
                        text = texts.joinToString(" "),
                        isHeader = rIdx == 0 && rowBuckets.size > 1
                    )
                }
            }

            val provisional = OcrTableGrid(
                rows = rowBuckets.size,
                cols = colAnchors.size.coerceAtLeast(1),
                cells = cells.sortedWith(compareBy<OcrTableCell> { it.row }.thenBy { it.col }),
                usedSlanetModel = false,
                script = script
            )
            return provisional.copy(rawStructureHtml = TableOcrExporter.toHtml(provisional))
        }
    }
}

/**
 * Pure-JVM exporters for [OcrTableGrid]: HTML `<table>`, RFC 4180 CSV, and zero-dependency
 * OpenXML `.xlsx` spreadsheet ZIP with `<mergeCells>` support.
 */
object TableOcrExporter {

    fun toHtml(grid: OcrTableGrid): String {
        val sb = StringBuilder()
        sb.append("<table>\n")
        val byRow = grid.cells.groupBy { it.row }
        for (r in 0 until grid.rows) {
            val rowCells = byRow[r].orEmpty().sortedBy { it.col }
            if (rowCells.isEmpty()) continue
            sb.append("  <tr>")
            for (cell in rowCells) {
                val tag = if (cell.isHeader) "th" else "td"
                sb.append('<').append(tag)
                if (cell.rowSpan > 1) sb.append(" rowspan=\"").append(cell.rowSpan).append('"')
                if (cell.colSpan > 1) sb.append(" colspan=\"").append(cell.colSpan).append('"')
                sb.append('>').append(escapeXml(cell.text)).append("</").append(tag).append('>')
            }
            sb.append("</tr>\n")
        }
        sb.append("</table>")
        return sb.toString()
    }

    fun toCsv(grid: OcrTableGrid): String {
        val matrix = grid.cellMatrix()
        return matrix.joinToString("\r\n") { row ->
            row.joinToString(",") { escapeCsvField(it) }
        }
    }

    private fun escapeCsvField(value: String): String {
        val needsQuote = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        return if (!needsQuote) value else "\"${value.replace("\"", "\"\"")}\""
    }

    fun toXlsxBytes(grid: OcrTableGrid, sheetName: String = "OCR Table"): ByteArray {
        val safeSheet = sheetName.replace(Regex("[\\\\/?*\\[\\]:]"), " ").trim().take(31).ifBlank { "OCR Table" }
        val sharedList = mutableListOf<String>()
        val sharedIndex = LinkedHashMap<String, Int>()

        fun intern(text: String): Int = sharedIndex.getOrPut(text) {
            val idx = sharedList.size
            sharedList += text
            idx
        }

        val byRow = grid.cells.groupBy { it.row }
        val mergeRefs = mutableListOf<String>()
        val sheetData = StringBuilder()

        for (r in 0 until grid.rows) {
            val rowCells = byRow[r].orEmpty().sortedBy { it.col }
            if (rowCells.isEmpty()) continue
            sheetData.append("    <row r=\"").append(r + 1).append("\">")
            for (cell in rowCells) {
                val ref = cellRef(cell.col, cell.row)
                val sIdx = intern(cell.text)
                val styleAttr = if (cell.isHeader) " s=\"1\"" else ""
                sheetData.append("<c r=\"").append(ref).append("\" t=\"s\"").append(styleAttr).append(">")
                    .append("<v>").append(sIdx).append("</v></c>")
                if (cell.rowSpan > 1 || cell.colSpan > 1) {
                    val endRef = cellRef(cell.col + cell.colSpan - 1, cell.row + cell.rowSpan - 1)
                    mergeRefs += "$ref:$endRef"
                }
            }
            sheetData.append("</row>\n")
        }

        val mergeXml = if (mergeRefs.isEmpty()) {
            ""
        } else {
            buildString {
                append("  <mergeCells count=\"").append(mergeRefs.size).append("\">\n")
                for (mr in mergeRefs) {
                    append("    <mergeCell ref=\"").append(mr).append("\"/>\n")
                }
                append("  </mergeCells>\n")
            }
        }

        val sharedStringsXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append('\n')
            append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${sharedList.size}" uniqueCount="${sharedList.size}">""")
            for (str in sharedList) {
                val preserve = if (str.startsWith(' ') || str.endsWith(' ') || str.contains('\n')) """ xml:space="preserve"""" else ""
                append("<si><t").append(preserve).append('>').append(escapeXml(str)).append("</t></si>")
            }
            append("</sst>")
        }

        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
            $sheetData  </sheetData>
            $mergeXml</worksheet>
        """.trimIndent()

        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="${escapeXml(safeSheet)}" sheetId="1" r:id="rId1"/>
              </sheets>
            </workbook>
        """.trimIndent()

        val workbookRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
              <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>
        """.trimIndent()

        val rootRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent()

        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <fonts count="2">
                <font><sz val="11"/><name val="Calibri"/></font>
                <font><b/><sz val="11"/><name val="Calibri"/></font>
              </fonts>
              <fills count="2">
                <fill><patternFill patternType="none"/></fill>
                <fill><patternFill patternType="gray125"/></fill>
              </fills>
              <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
              <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
              <cellXfs count="2">
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
              </cellXfs>
            </styleSheet>
        """.trimIndent()

        val contentTypesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
              <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
              <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
              <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
            </Types>
        """.trimIndent()

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", contentTypesXml)
            put("_rels/.rels", rootRels)
            put("xl/workbook.xml", workbookXml)
            put("xl/_rels/workbook.xml.rels", workbookRels)
            put("xl/styles.xml", stylesXml)
            put("xl/sharedStrings.xml", sharedStringsXml)
            put("xl/worksheets/sheet1.xml", sheetXml)
        }
        return baos.toByteArray()
    }

    internal fun cellRef(zeroBasedCol: Int, zeroBasedRow: Int): String {
        var c = zeroBasedCol.coerceAtLeast(0)
        val colName = StringBuilder()
        do {
            colName.insert(0, ('A'.code + (c % 26)).toChar())
            c = c / 26 - 1
        } while (c >= 0)
        return "$colName${zeroBasedRow.coerceAtLeast(0) + 1}"
    }

    private fun escapeXml(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (ch.code >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') append(ch)
            }
        }
    }
}
