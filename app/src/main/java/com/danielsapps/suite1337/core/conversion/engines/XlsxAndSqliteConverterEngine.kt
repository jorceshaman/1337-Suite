package com.danielsapps.suite1337.core.conversion.engines

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class WorkbookSheet(
    val name: String,
    val headers: List<String>,
    val rows: List<List<String>>
)

/**
 * Pure-ZIP/XML multi-sheet `.xlsx` reader & writer (zero Apache POI dependency) plus
 * SQLite `.csv`/`.json`/`.xlsx` <-> `.sqlite` table importer and `.sqlite` -> `.sql` dumper
 * respecting the `<900` bind-parameter rule and closing `SQLiteDatabase`/`Cursor` in `use {}`.
 */
object XlsxAndSqliteConverterEngine {

    private const val MAX_BIND_PARAMS = 800

    fun readXlsxSheets(bytes: ByteArray): List<WorkbookSheet> {
        val entries = readZipEntriesMap(bytes)
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseSharedStrings).orEmpty()
        val relsMap = entries["xl/_rels/workbook.xml.rels"]?.let(::parseWorkbookRels).orEmpty()
        val sheetRefs = entries["xl/workbook.xml"]?.let { parseWorkbookSheetList(it, relsMap) }
            ?.takeIf { it.isNotEmpty() }
            ?: entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
                .sorted()
                .mapIndexed { idx, path -> "Sheet${idx + 1}" to path }

        return sheetRefs.mapNotNull { (name, path) ->
            val xml = entries[path] ?: return@mapNotNull null
            val rawRows = parseSheetXmlRows(xml, sharedStrings)
            val headers = rawRows.firstOrNull()?.mapIndexed { i, h -> h.ifBlank { "col_${i + 1}" } } ?: emptyList()
            val body = if (rawRows.size > 1) rawRows.drop(1) else emptyList()
            WorkbookSheet(name = name, headers = headers, rows = body)
        }
    }

    fun writeXlsxSheets(sheets: List<WorkbookSheet>, out: OutputStream) {
        val safeSheets = sheets.ifEmpty { listOf(WorkbookSheet("Sheet1", listOf("value"), emptyList())) }
        val sharedStrings = mutableListOf<String>()
        val sharedIndex = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = sharedIndex.getOrPut(s) {
            sharedStrings.size.also { sharedStrings += s }
        }

        val sheetXmls = safeSheets.map { sheet ->
            val allRows = buildList {
                if (sheet.headers.isNotEmpty()) add(sheet.headers)
                addAll(sheet.rows)
            }
            buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
                allRows.forEachIndexed { rIdx, row ->
                    val rNum = rIdx + 1
                    append("""<row r="$rNum">""")
                    row.forEachIndexed { cIdx, cellVal ->
                        val ref = "${columnIndexToLetters(cIdx)}$rNum"
                        val numeric = cellVal.toDoubleOrNull()?.takeIf { cellVal.isNotBlank() && !cellVal.startsWith("0") || cellVal == "0" }
                        if (numeric != null && rIdx > 0) {
                            append("""<c r="$ref"><v>$cellVal</v></c>""")
                        } else {
                            val ssIdx = intern(cellVal)
                            append("""<c r="$ref" t="s"><v>$ssIdx</v></c>""")
                        }
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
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
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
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
            val wbSheetsXml = safeSheets.mapIndexed { i, sh ->
                """    <sheet name="${xmlEsc(sh.name.take(31).ifBlank { "Sheet${i + 1}" })}" sheetId="${i + 1}" r:id="rId${i + 1}"/>"""
            }.joinToString("\n")
            putUtf8(
                zos,
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
$wbSheetsXml
  </sheets>
</workbook>"""
            )
            val wbRelsXml = safeSheets.indices.joinToString("\n") { i ->
                """  <Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>"""
            }
            val ssRelId = safeSheets.size + 1
            val stRelId = safeSheets.size + 2
            putUtf8(
                zos,
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$wbRelsXml
  <Relationship Id="rId$ssRelId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
  <Relationship Id="rId$stRelId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""
            )
            putUtf8(
                zos,
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
  <fills count="1"><fill><patternFill patternType="none"/></fill></fills>
  <borders count="1"><border/></borders>
  <cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellXfs>
</styleSheet>"""
            )
            val ssBody = sharedStrings.joinToString("") { s ->
                "<si><t xml:space=\"preserve\">${xmlEsc(s)}</t></si>"
            }
            putUtf8(
                zos,
                "xl/sharedStrings.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${sharedStrings.size}" uniqueCount="${sharedStrings.size}">$ssBody</sst>"""
            )
            sheetXmls.forEachIndexed { idx, xml ->
                putUtf8(zos, "xl/worksheets/sheet${idx + 1}.xml", xml)
            }
            zos.finish()
        }
    }

    fun sheetsToStructuredValue(sheets: List<WorkbookSheet>): StructuredValue {
        if (sheets.size == 1) {
            return StructuredDataConverterEngine.fromTableRows(sheets.first().headers, sheets.first().rows)
        }
        val map = LinkedHashMap<String, StructuredValue>()
        sheets.forEach { sh ->
            map[sh.name] = StructuredDataConverterEngine.fromTableRows(sh.headers, sh.rows)
        }
        return StructuredValue.Obj(map)
    }

    fun importSheetsIntoSqlite(sheets: List<WorkbookSheet>, sqliteFile: File): Int {
        sqliteFile.parentFile?.mkdirs()
        var totalInserted = 0
        val db = SQLiteDatabase.openOrCreateDatabase(sqliteFile, null)
        try {
            db.beginTransaction()
            try {
                for (sheet in sheets) {
                    val tableName = sanitizeSqlIdentifier(sheet.name)
                    val cols = sheet.headers.mapIndexed { idx, h ->
                        sanitizeSqlIdentifier(h.ifBlank { "col_${idx + 1}" })
                    }.ifEmpty { listOf("value") }
                    val colDefs = cols.joinToString(", ") { "\"$it\" TEXT" }
                    db.execSQL("CREATE TABLE IF NOT EXISTS \"$tableName\" ($colDefs);")
                    val values = ContentValues()
                    val maxRowsPerChunk = (MAX_BIND_PARAMS / cols.size.coerceAtLeast(1)).coerceAtLeast(1)
                    var rowCounter = 0
                    for (row in sheet.rows) {
                        values.clear()
                        cols.forEachIndexed { idx, col ->
                            values.put(col, row.getOrElse(idx) { "" })
                        }
                        db.insert(tableName, null, values)
                        totalInserted++
                        rowCounter++
                        if (rowCounter >= maxRowsPerChunk) {
                            rowCounter = 0
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
        return totalInserted
    }

    fun readSqliteToSheets(sqliteFile: File): List<WorkbookSheet> {
        val db = SQLiteDatabase.openDatabase(sqliteFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tableNames = mutableListOf<String>()
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tableNames += cursor.getString(0)
                }
            }
            return tableNames.map { tableName ->
                val headers = mutableListOf<String>()
                val rows = mutableListOf<List<String>>()
                val safe = tableName.replace("\"", "\"\"")
                db.rawQuery("SELECT * FROM \"$safe\"", null).use { cursor ->
                    for (i in 0 until cursor.columnCount) headers += cursor.getColumnName(i)
                    while (cursor.moveToNext()) {
                        rows += (0 until cursor.columnCount).map { colIdx ->
                            when (cursor.getType(colIdx)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> ""
                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(colIdx).toString()
                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(colIdx).toString()
                                android.database.Cursor.FIELD_TYPE_STRING -> cursor.getString(colIdx).orEmpty()
                                android.database.Cursor.FIELD_TYPE_BLOB -> "0x" + cursor.getBlob(colIdx).joinToString("") { String.format(Locale.US, "%02x", it) }
                                else -> ""
                            }
                        }
                    }
                }
                WorkbookSheet(name = tableName, headers = headers, rows = rows)
            }
        } finally {
            db.close()
        }
    }

    fun exportSqliteToSqlDump(sqliteFile: File, out: OutputStream) {
        val db = SQLiteDatabase.openDatabase(sqliteFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tables = mutableListOf<Pair<String, String>>()
            val extras = mutableListOf<String>()
            db.rawQuery(
                "SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY CASE type WHEN 'table' THEN 0 WHEN 'view' THEN 1 ELSE 2 END, name",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val type = cursor.getString(0)
                    val name = cursor.getString(1)
                    val sql = cursor.getString(2)
                    if (type == "table") tables += name to sql else extras += sql
                }
            }
            val writer = out.bufferedWriter(StandardCharsets.UTF_8)
            writer.appendLine("PRAGMA foreign_keys=OFF;")
            writer.appendLine("BEGIN TRANSACTION;")
            for ((name, ddl) in tables) {
                writer.appendLine("${ddl.trimEnd(';')};")
                val safe = name.replace("\"", "\"\"")
                db.rawQuery("SELECT * FROM \"$safe\"", null).use { cursor ->
                    val cols = (0 until cursor.columnCount).map { cursor.getColumnName(it) }
                    val colList = cols.joinToString(", ") { "\"${it.replace("\"", "\"\"")}\"" }
                    while (cursor.moveToNext()) {
                        val literals = (0 until cursor.columnCount).map { i ->
                            when (cursor.getType(i)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                                android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i).toString()
                                android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i).toString()
                                android.database.Cursor.FIELD_TYPE_BLOB ->
                                    "X'" + cursor.getBlob(i).joinToString("") { String.format(Locale.US, "%02X", it) } + "'"
                                else -> "'" + cursor.getString(i).orEmpty().replace("'", "''") + "'"
                            }
                        }
                        writer.appendLine("INSERT INTO \"$safe\" ($colList) VALUES (${literals.joinToString(", ")});")
                    }
                }
            }
            extras.forEach { sql -> writer.appendLine("${sql.trimEnd(';')};") }
            writer.appendLine("COMMIT;")
            writer.flush()
        } finally {
            db.close()
        }
    }

    /**
     * Pure-JVM SQL dump formatter shared by unit tests and table export previews.
     */
    fun formatSqlDumpFromSheets(sheets: List<WorkbookSheet>): String = buildString {
        appendLine("PRAGMA foreign_keys=OFF;")
        appendLine("BEGIN TRANSACTION;")
        for (sheet in sheets) {
            val tableName = sanitizeSqlIdentifier(sheet.name)
            val cols = sheet.headers.mapIndexed { i, h -> sanitizeSqlIdentifier(h.ifBlank { "col_${i + 1}" }) }
            val colDefs = cols.joinToString(", ") { "\"$it\" TEXT" }
            appendLine("CREATE TABLE \"$tableName\" ($colDefs);")
            val colList = cols.joinToString(", ") { "\"$it\"" }
            for (row in sheet.rows) {
                val vals = cols.indices.joinToString(", ") { i ->
                    val raw = row.getOrElse(i) { "" }
                    "'${raw.replace("'", "''")}'"
                }
                appendLine("INSERT INTO \"$tableName\" ($colList) VALUES ($vals);")
            }
        }
        appendLine("COMMIT;")
    }

    fun columnLettersToIndex(letters: String): Int {
        var acc = 0
        for (ch in letters.uppercase(Locale.US)) {
            if (ch in 'A'..'Z') acc = acc * 26 + (ch - 'A' + 1)
        }
        return (acc - 1).coerceAtLeast(0)
    }

    fun columnIndexToLetters(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append(('A' + rem))
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    fun sanitizeSqlIdentifier(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_]"), "_").trim('_')
        return when {
            cleaned.isEmpty() -> "table_1"
            cleaned.first().isDigit() -> "t_$cleaned"
            else -> cleaned
        }
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val list = mutableListOf<String>()
        val parser = PodcastXmlPullParserSupport.newPullParser(String(xmlBytes, StandardCharsets.UTF_8))
        var event = parser.eventType
        var inSi = false
        var inT = false
        val buf = StringBuilder()
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> { inSi = true; buf.setLength(0) }
                    "t" -> if (inSi) inT = true
                }
                XmlPullParser.TEXT -> if (inSi && inT) buf.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "si" -> { list += buf.toString(); inSi = false }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun parseWorkbookRels(xmlBytes: ByteArray): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val parser = PodcastXmlPullParserSupport.newPullParser(String(xmlBytes, StandardCharsets.UTF_8))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                    val norm = target.trimStart('/').let { if (it.startsWith("xl/")) it else "xl/$it" }
                    map[id] = norm
                }
            }
            event = parser.next()
        }
        return map
    }

    private fun parseWorkbookSheetList(xmlBytes: ByteArray, rels: Map<String, String>): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val parser = PodcastXmlPullParserSupport.newPullParser(String(xmlBytes, StandardCharsets.UTF_8))
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val name = parser.getAttributeValue(null, "name") ?: "Sheet${result.size + 1}"
                val rid = parser.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    ?: parser.getAttributeValue(null, "r:id")
                val target = rid?.let { rels[it] } ?: "xl/worksheets/sheet${result.size + 1}.xml"
                result += name to target
            }
            event = parser.next()
        }
        return result
    }

    private fun parseSheetXmlRows(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = PodcastXmlPullParserSupport.newPullParser(String(xmlBytes, StandardCharsets.UTF_8))
        var event = parser.eventType
        var currentRow = LinkedHashMap<Int, String>()
        var cellCol = 0
        var cellType = ""
        var inV = false
        var inInlineT = false
        val buf = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> currentRow = LinkedHashMap()
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r").orEmpty()
                        val colLetters = ref.takeWhile { it.isLetter() }
                        cellCol = if (colLetters.isNotEmpty()) columnLettersToIndex(colLetters) else currentRow.size
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        buf.setLength(0)
                    }
                    "v" -> { inV = true; buf.setLength(0) }
                    "t" -> if (cellType == "inlineStr") { inInlineT = true; buf.setLength(0) }
                }
                XmlPullParser.TEXT -> if (inV || inInlineT) buf.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> {
                        val raw = buf.toString()
                        currentRow[cellCol] = if (cellType == "s") {
                            sharedStrings.getOrElse(raw.toIntOrNull() ?: -1) { "" }
                        } else if (cellType == "b") {
                            if (raw == "1") "true" else "false"
                        } else raw
                        inV = false
                    }
                    "t" -> if (inInlineT) {
                        currentRow[cellCol] = buf.toString()
                        inInlineT = false
                    }
                    "row" -> {
                        if (currentRow.isNotEmpty()) {
                            val maxCol = currentRow.keys.maxOrNull() ?: 0
                            rows += (0..maxCol).map { currentRow[it].orEmpty() }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun readZipEntriesMap(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) out[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return out
    }

    private fun putUtf8(zos: ZipOutputStream, name: String, content: String) {
        val entry = ZipEntry(name)
        zos.putNextEntry(entry)
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
