package com.danielsapps.suite1337.core.backup.telephony

import android.content.Context
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lightweight unified message item for conversation display, PDF printing, HTML/CSV/JSON export. */
data class TelephonyConversationMessage(
    val isMms: Boolean,
    val isOutgoing: Boolean,
    val address: String,
    val contactName: String,
    val dateMs: Long,
    val body: String,
    val attachments: List<String> = emptyList(),
    val trId: String? = null
)

data class MmsMediaExtractSummary(
    val extractedCount: Int,
    val totalBytes: Long,
    val outputDir: File,
    val files: List<File>
)

/**
 * Extracts all embedded MMS/RCS binary attachments directly from plain XML, `.zip`,
 * WinZip AE-2 AES-256 `.zip`, or `.1337enc` backups—strictly preserving each parent
 * `<mms date="...">` timestamp via `File.setLastModified`.
 */
object TelephonyMmsMediaExtractor {

    suspend fun extractAllMedia(
        backupFile: File,
        outputDir: File,
        passphrase: CharArray? = null,
        archiveManager: ArchiveManager? = null,
        tempDir: File? = null,
        onProgress: (extracted: Int, fileName: String) -> Unit = { _, _ -> }
    ): MmsMediaExtractSummary = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val workDir = File(
            tempDir ?: outputDir.parentFile ?: outputDir,
            ".mms_extract_${UUID.randomUUID().toString().take(8)}"
        ).apply { mkdirs() }
        val extractedFiles = mutableListOf<File>()
        val usedNames = HashSet<String>()
        var totalBytes = 0L
        var seqCounter = 0

        try {
            TelephonyArchivePackaging.openBackupXmlStream(backupFile, passphrase, archiveManager, workDir).use { handle ->
                SyncTechXmlStreamReader.readSmses(
                    input = handle.inputStream,
                    partTempDir = workDir,
                    onMms = { mms ->
                        for (part in mms.parts) {
                            val src = part.binarySource as? MmsBinarySource.TempFile ?: continue
                            if (part.isSmil || part.isPlainText || !src.file.isFile || src.file.length() <= 0L) {
                                runCatching { src.file.delete() }
                                continue
                            }
                            seqCounter++
                            val baseName = part.preferredFileName(seqCounter)
                            val uniqueName = makeUniqueName(baseName, usedNames)
                            usedNames += uniqueName.lowercase(Locale.US)
                            val dest = File(outputDir, uniqueName)
                            FileInputStream(src.file).use { inp ->
                                FileOutputStream(dest).use { out ->
                                    inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                                    out.flush()
                                }
                            }
                            runCatching { src.file.delete() }
                            if (mms.dateMs > 0L) {
                                dest.setLastModified(mms.dateMs)
                            }
                            totalBytes += dest.length()
                            extractedFiles += dest
                            onProgress(extractedFiles.size, uniqueName)
                        }
                    }
                )
            }
            MmsMediaExtractSummary(extractedFiles.size, totalBytes, outputDir, extractedFiles)
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    suspend fun extractAllMediaToFs(
        backupFile: File,
        targetFs: ExplorerFileSystem,
        targetFolderPath: String,
        passphrase: CharArray? = null,
        archiveManager: ArchiveManager? = null,
        tempDir: File
    ): Int = withContext(Dispatchers.IO) {
        val localTemp = File(tempDir, "fs_mms_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val summary = extractAllMedia(backupFile, localTemp, passphrase, archiveManager, tempDir)
            var count = 0
            for (f in summary.files) {
                val destPath = ExplorerPathUtils.joinPath(targetFolderPath, f.name)
                FileInputStream(f).use { inp ->
                    targetFs.openOutputStream(destPath, append = false).use { out ->
                        inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                        out.flush()
                    }
                }
                count++
            }
            count
        } finally {
            runCatching { localTemp.deleteRecursively() }
        }
    }

    private fun makeUniqueName(baseName: String, usedLower: Set<String>): String {
        if (baseName.lowercase(Locale.US) !in usedLower) return baseName
        val stem = baseName.substringBeforeLast('.')
        val ext = baseName.substringAfterLast('.', "")
        var idx = 1
        while (true) {
            val cand = if (ext.isNotEmpty()) "${stem}_$idx.$ext" else "${stem}_$idx"
            if (cand.lowercase(Locale.US) !in usedLower) return cand
            idx++
        }
    }
}

/**
 * Exports SMS/MMS/RCS conversations and Call Logs to styled printable `.pdf` (via PDFBox),
 * standalone responsive `.html`, RFC 4180 `.csv`, or structured `.json`.
 */
object TelephonyConversationExporter {

    private val DAY_FORMAT = SimpleDateFormat("EEE, MMM d, yyyy", Locale.US)
    private val TIME_FORMAT = SimpleDateFormat("h:mm a", Locale.US)

    suspend fun convertStagedBackup(
        context: Context?,
        stagedFile: File,
        targetId: String,
        passphrase: CharArray?,
        archiveManager: ArchiveManager?,
        outFile: File
    ) = withContext(Dispatchers.IO) {
        val isCalls = TelephonyBackupRules.isCallLogBackupFileName(stagedFile.name)
        val title = stagedFile.nameWithoutExtension
        val workDir = File(outFile.parentFile ?: stagedFile.parentFile, ".tb_conv_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            if (isCalls) {
                val calls = mutableListOf<CallLogRecord>()
                TelephonyArchivePackaging.openBackupXmlStream(stagedFile, passphrase, archiveManager, workDir).use { handle ->
                    SyncTechXmlStreamReader.readCalls(handle.inputStream) { calls += it }
                }
                FileOutputStream(outFile).use { fos ->
                    when (targetId) {
                        FormatConversionRegistry.TELEPHONY_PDF -> exportCallsToPdf(context, title, calls, fos)
                        FormatConversionRegistry.TELEPHONY_HTML -> exportCallsToHtml(title, calls, fos)
                        FormatConversionRegistry.TELEPHONY_CSV -> exportCallsToCsv(calls, fos)
                        FormatConversionRegistry.TELEPHONY_JSON -> exportCallsToJson(calls, fos)
                        else -> exportCallsToHtml(title, calls, fos)
                    }
                }
            } else {
                val msgs = mutableListOf<TelephonyConversationMessage>()
                TelephonyArchivePackaging.openBackupXmlStream(stagedFile, passphrase, archiveManager, workDir).use { handle ->
                    SyncTechXmlStreamReader.readSmses(
                        input = handle.inputStream,
                        partTempDir = null,
                        onSms = { sms ->
                            msgs += TelephonyConversationMessage(
                                isMms = false,
                                isOutgoing = sms.type == 2 || sms.type == 4 || sms.type == 6,
                                address = sms.address,
                                contactName = sms.contactName,
                                dateMs = sms.dateMs,
                                body = sms.body
                            )
                        },
                        onMms = { mms ->
                            val atts = mms.parts.filter { !it.isSmil && !it.isPlainText }
                                .mapIndexed { i, p -> p.preferredFileName(i + 1) }
                            msgs += TelephonyConversationMessage(
                                isMms = true,
                                isOutgoing = mms.msgBox == 2 || mms.msgBox == 4,
                                address = mms.effectiveAddress,
                                contactName = mms.contactName,
                                dateMs = mms.dateMs,
                                body = mms.displayBody,
                                attachments = atts,
                                trId = mms.trId
                            )
                        }
                    )
                }
                msgs.sortBy { it.dateMs }
                FileOutputStream(outFile).use { fos ->
                    when (targetId) {
                        FormatConversionRegistry.TELEPHONY_PDF -> exportMessagesToPdf(context, title, msgs, fos)
                        FormatConversionRegistry.TELEPHONY_HTML -> exportMessagesToHtml(title, msgs, fos)
                        FormatConversionRegistry.TELEPHONY_CSV -> exportMessagesToCsv(msgs, fos)
                        FormatConversionRegistry.TELEPHONY_JSON -> exportMessagesToJson(msgs, fos)
                        else -> exportMessagesToHtml(title, msgs, fos)
                    }
                }
            }
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    fun exportMessagesToPdf(
        context: Context?,
        title: String,
        messages: List<TelephonyConversationMessage>,
        out: OutputStream
    ) {
        PdfBoxInitializer.ensureInitialized(context)
        PDDocument().use { doc ->
            val pageW = PDRectangle.LETTER.width
            val pageH = PDRectangle.LETTER.height
            val margin = 44f
            val bubbleMaxW = (pageW - margin * 2f) * 0.72f
            var page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = pageH - margin

            fun newPage() {
                cs.close()
                page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                cs = PDPageContentStream(doc, page)
                y = pageH - margin
            }

            try {
                // Header banner
                cs.setNonStrokingColor(24, 52, 92)
                cs.addRect(margin, y - 34f, pageW - margin * 2f, 34f)
                cs.fill()
                cs.beginText()
                cs.setNonStrokingColor(255, 255, 255)
                cs.setFont(PDType1Font.HELVETICA_BOLD, 13f)
                cs.newLineAtOffset(margin + 12f, y - 22f)
                cs.showText(sanitizeWinAnsi(title.ifBlank { "SMS & MMS Conversation Export" }).take(72))
                cs.endText()
                y -= 48f

                var lastDay = ""
                for (msg in messages) {
                    val dayLabel = if (msg.dateMs > 0L) DAY_FORMAT.format(Date(msg.dateMs)) else ""
                    if (dayLabel.isNotBlank() && dayLabel != lastDay) {
                        if (y - 26f < margin) newPage()
                        cs.beginText()
                        cs.setNonStrokingColor(100, 110, 125)
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 8.5f)
                        cs.newLineAtOffset(pageW / 2f - 45f, y - 10f)
                        cs.showText(sanitizeWinAnsi(dayLabel))
                        cs.endText()
                        y -= 20f
                        lastDay = dayLabel
                    }

                    val bodyCombined = buildString {
                        if (msg.body.isNotBlank()) append(msg.body)
                        if (msg.attachments.isNotEmpty()) {
                            if (isNotEmpty()) append("\n")
                            append("[Attachments: ").append(msg.attachments.joinToString(", ")).append(']')
                        }
                        if (isEmpty()) append("(empty)")
                    }
                    val lines = wrapLines(sanitizeWinAnsi(bodyCombined), PDType1Font.HELVETICA, 9.5f, bubbleMaxW - 18f)
                    val metaText = sanitizeWinAnsi(
                        "${if (msg.isOutgoing) "You" else msg.contactName.takeIf { it != TelephonyBackupRules.UNKNOWN_CONTACT } ?: msg.address} • ${if (msg.dateMs > 0L) TIME_FORMAT.format(Date(msg.dateMs)) else ""}"
                    )
                    val boxH = 18f + (lines.size * 12.5f) + 10f
                    if (y - boxH < margin) newPage()

                    val boxX = if (msg.isOutgoing) pageW - margin - bubbleMaxW else margin
                    if (msg.isOutgoing) {
                        cs.setNonStrokingColor(219, 234, 254)
                    } else {
                        cs.setNonStrokingColor(241, 245, 249)
                    }
                    cs.addRect(boxX, y - boxH, bubbleMaxW, boxH)
                    cs.fill()

                    cs.beginText()
                    cs.setNonStrokingColor(71, 85, 105)
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 7.5f)
                    cs.newLineAtOffset(boxX + 9f, y - 11f)
                    cs.showText(metaText.take(68))
                    cs.endText()

                    var lineY = y - 24f
                    cs.setNonStrokingColor(15, 23, 42)
                    for (line in lines) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 9.5f)
                        cs.newLineAtOffset(boxX + 9f, lineY)
                        cs.showText(line)
                        cs.endText()
                        lineY -= 12.5f
                    }
                    y -= (boxH + 8f)
                }
            } finally {
                cs.close()
            }
            doc.save(out)
        }
    }

    fun exportCallsToPdf(
        context: Context?,
        title: String,
        calls: List<CallLogRecord>,
        out: OutputStream
    ) {
        PdfBoxInitializer.ensureInitialized(context)
        PDDocument().use { doc ->
            val pageW = PDRectangle.LETTER.width
            val pageH = PDRectangle.LETTER.height
            val margin = 44f
            var page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = pageH - margin

            fun newPage() {
                cs.close()
                page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                cs = PDPageContentStream(doc, page)
                y = pageH - margin
            }

            try {
                cs.beginText()
                cs.setNonStrokingColor(15, 23, 42)
                cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                cs.newLineAtOffset(margin, y - 16f)
                cs.showText(sanitizeWinAnsi(title.ifBlank { "Call Log Export" }).take(72))
                cs.endText()
                y -= 30f

                for (call in calls) {
                    if (y - 16f < margin) newPage()
                    val dir = when (call.type) {
                        1 -> "IN"
                        2 -> "OUT"
                        3 -> "MISS"
                        5 -> "REJ"
                        else -> "TYPE ${call.type}"
                    }
                    val row = sanitizeWinAnsi(
                        "${call.readableDate} | $dir | ${call.contactName} (${call.number}) | ${call.durationSec}s"
                    ).take(102)
                    cs.beginText()
                    cs.setFont(PDType1Font.COURIER, 8.5f)
                    cs.newLineAtOffset(margin, y - 10f)
                    cs.showText(row)
                    cs.endText()
                    y -= 13.5f
                }
            } finally {
                cs.close()
            }
            doc.save(out)
        }
    }

    fun exportMessagesToHtml(title: String, messages: List<TelephonyConversationMessage>, out: OutputStream) {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">")
        sb.append("<title>").append(escHtml(title)).append("</title>")
        sb.append("<style>body{font-family:system-ui,sans-serif;max-width:760px;margin:0 auto;padding:16px;background:#f8fafc;color:#0f172a}")
        sb.append(".msg{margin:8px 0;padding:10px 14px;border-radius:12px;max-width:78%;word-wrap:break-word}")
        sb.append(".in{background:#e2e8f0;margin-right:auto}.out{background:#bfdbfe;margin-left:auto}")
        sb.append(".meta{font-size:12px;color:#475569;margin-bottom:4px}.att{font-size:12px;color:#1d4ed8;margin-top:4px}</style></head><body>")
        sb.append("<h1>").append(escHtml(title)).append("</h1>")
        for (m in messages) {
            val cls = if (m.isOutgoing) "msg out" else "msg in"
            val who = if (m.isOutgoing) "You" else m.contactName.takeIf { it != TelephonyBackupRules.UNKNOWN_CONTACT } ?: m.address
            val ts = TelephonyBackupRules.formatSyncTechReadableDate(m.dateMs)
            sb.append("<div class=\"").append(cls).append("\"><div class=\"meta\">")
                .append(escHtml(who)).append(" &bull; ").append(escHtml(ts)).append("</div><div>")
                .append(escHtml(m.body).replace("\n", "<br/>")).append("</div>")
            if (m.attachments.isNotEmpty()) {
                sb.append("<div class=\"att\">Attachments: ").append(escHtml(m.attachments.joinToString(", "))).append("</div>")
            }
            sb.append("</div>")
        }
        sb.append("</body></html>")
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
    }

    fun exportCallsToHtml(title: String, calls: List<CallLogRecord>, out: OutputStream) {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><title>")
            .append(escHtml(title)).append("</title><style>body{font-family:system-ui,sans-serif;padding:16px}")
            .append("table{border-collapse:collapse;width:100%}th,td{border:1px solid #cbd5e1;padding:6px 8px;text-align:left}</style></head><body>")
        sb.append("<h1>").append(escHtml(title)).append("</h1><table><tr><th>Date</th><th>Type</th><th>Contact</th><th>Number</th><th>Duration (s)</th></tr>")
        for (c in calls) {
            sb.append("<tr><td>").append(escHtml(c.readableDate)).append("</td><td>")
                .append(c.type).append("</td><td>").append(escHtml(c.contactName)).append("</td><td>")
                .append(escHtml(c.number)).append("</td><td>").append(c.durationSec).append("</td></tr>")
        }
        sb.append("</table></body></html>")
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
    }

    fun exportMessagesToCsv(messages: List<TelephonyConversationMessage>, out: OutputStream) {
        val sb = StringBuilder("direction,kind,date_ms,readable_date,address,contact_name,body,attachments\n")
        for (m in messages) {
            sb.append(csvCell(if (m.isOutgoing) "outgoing" else "incoming")).append(',')
                .append(csvCell(if (m.isMms) "MMS" else "SMS")).append(',')
                .append(m.dateMs).append(',')
                .append(csvCell(TelephonyBackupRules.formatSyncTechReadableDate(m.dateMs))).append(',')
                .append(csvCell(m.address)).append(',')
                .append(csvCell(m.contactName)).append(',')
                .append(csvCell(m.body)).append(',')
                .append(csvCell(m.attachments.joinToString("; "))).append('\n')
        }
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
    }

    fun exportCallsToCsv(calls: List<CallLogRecord>, out: OutputStream) {
        val sb = StringBuilder("date_ms,readable_date,type,number,contact_name,duration_sec\n")
        for (c in calls) {
            sb.append(c.dateMs).append(',')
                .append(csvCell(c.readableDate)).append(',')
                .append(c.type).append(',')
                .append(csvCell(c.number)).append(',')
                .append(csvCell(c.contactName)).append(',')
                .append(c.durationSec).append('\n')
        }
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
    }

    fun exportMessagesToJson(messages: List<TelephonyConversationMessage>, out: OutputStream) {
        val json = ImmichJson.stringify(
            ImmichJson.obj(
                "count" to messages.size,
                "messages" to ImmichJson.arr(
                    messages.map { m ->
                        ImmichJson.obj(
                            "kind" to if (m.isMms) "MMS" else "SMS",
                            "outgoing" to m.isOutgoing,
                            "dateMs" to m.dateMs,
                            "address" to m.address,
                            "contactName" to m.contactName,
                            "body" to m.body,
                            "attachments" to ImmichJson.arr(m.attachments),
                            "trId" to m.trId
                        )
                    }
                )
            )
        )
        out.write(json.toByteArray(StandardCharsets.UTF_8))
    }

    fun exportCallsToJson(calls: List<CallLogRecord>, out: OutputStream) {
        val json = ImmichJson.stringify(
            ImmichJson.obj(
                "count" to calls.size,
                "calls" to ImmichJson.arr(
                    calls.map { c ->
                        ImmichJson.obj(
                            "dateMs" to c.dateMs,
                            "readableDate" to c.readableDate,
                            "type" to c.type,
                            "number" to c.number,
                            "contactName" to c.contactName,
                            "durationSec" to c.durationSec
                        )
                    }
                )
            )
        )
        out.write(json.toByteArray(StandardCharsets.UTF_8))
    }

    private fun csvCell(raw: String): String {
        val escaped = raw.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun escHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    internal fun sanitizeWinAnsi(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when {
                ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                ch.code in 0x20..0x7E || ch.code in 0xA0..0xFF -> append(ch)
                ch == '•' || ch == '\u2013' || ch == '\u2014' -> append('-')
                ch == '\u2018' || ch == '\u2019' -> append('\'')
                ch == '\u201C' || ch == '\u201D' -> append('"')
                ch == '\u2026' -> append("...")
                else -> append('?')
            }
        }
    }

    private fun wrapLines(text: String, font: PDType1Font, size: Float, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (para in text.split('\n')) {
            val words = para.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                out += ""
                continue
            }
            var cur = words.first()
            for (w in words.drop(1)) {
                val cand = "$cur $w"
                val wPx = runCatching { font.getStringWidth(cand) / 1000f * size }.getOrDefault(cand.length * size * 0.5f)
                if (wPx <= maxWidth) cur = cand else {
                    out += cur
                    cur = w
                }
            }
            out += cur
        }
        return out.ifEmpty { listOf("") }
    }
}
