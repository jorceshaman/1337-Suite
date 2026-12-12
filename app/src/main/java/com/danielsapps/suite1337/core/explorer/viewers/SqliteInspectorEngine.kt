package com.danielsapps.suite1337.core.explorer.viewers

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

enum class SqliteObjectType(val label: String) {
    TABLE("Tables"),
    VIEW("Views"),
    INDEX("Indices")
}

data class SqliteColumnInfo(
    val cid: Int,
    val name: String,
    val type: String,
    val notNull: Boolean,
    val defaultValue: String?,
    val isPrimaryKey: Boolean
)

data class SqliteSchemaObject(
    val name: String,
    val type: SqliteObjectType,
    val sql: String?,
    val rowCount: Long?,
    val columns: List<SqliteColumnInfo> = emptyList()
)

sealed interface SqliteCellValue {
    val displayText: String
    val rawExportValue: Any?

    data object Null : SqliteCellValue {
        override val displayText: String = "NULL"
        override val rawExportValue: Any? = null
    }

    data class Integer(val value: Long) : SqliteCellValue {
        override val displayText: String = value.toString()
        override val rawExportValue: Any = value
    }

    data class Real(val value: Double) : SqliteCellValue {
        override val displayText: String = value.toString()
        override val rawExportValue: Any = value
    }

    data class Text(val value: String) : SqliteCellValue {
        override val displayText: String = value
        override val rawExportValue: Any = value
    }

    data class Blob(
        val byteCount: Int,
        val previewHex: String,
        val exportHex: String? = null
    ) : SqliteCellValue {
        override val displayText: String = "<BLOB $byteCount B: $previewHex>"
        override val rawExportValue: Any = "0x${exportHex ?: previewHex}"
    }
}

data class SqliteQueryPage(
    val columns: List<String>,
    val rows: List<List<SqliteCellValue>>,
    val totalRowsEstimate: Long?,
    val pageIndex: Int,
    val pageSize: Int,
    val hasNextPage: Boolean,
    val elapsedMs: Long
)

enum class SqliteExportFormat(val label: String, val extension: String, val mimeType: String) {
    CSV("CSV (RFC 4180)", "csv", "text/csv"),
    JSON("JSON Array", "json", "application/json"),
    SQL_DUMP("SQL Dump (.sql)", "sql", "application/sql")
}

/**
 * Pure-Kotlin strict read-only SQL query validator allowing only single read-only
 * `SELECT` / `WITH ... SELECT` / `EXPLAIN SELECT` / read-only `PRAGMA` statements.
 */
object SqliteReadOnlyQueryGuard {

    private val ALLOWED_START_KEYWORDS = setOf("SELECT", "WITH", "EXPLAIN", "PRAGMA")
    private val FORBIDDEN_KEYWORDS = setOf(
        "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "CREATE",
        "ATTACH", "DETACH", "VACUUM", "REINDEX", "ANALYZE",
        "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT", "RELEASE", "TRIGGER"
    )
    private val MUTATING_PRAGMAS = setOf(
        "WRITABLE_SCHEMA", "JOURNAL_MODE", "SYNCHRONOUS", "USER_VERSION",
        "SCHEMA_VERSION", "WAL_CHECKPOINT", "AUTO_VACUUM", "ENCODING", "FOREIGN_KEYS",
        "INCREMENTAL_VACUUM", "OPTIMIZE"
    )
    private val REPLACE_KEYWORD_REGEX = Regex("\\bREPLACE\\b", RegexOption.IGNORE_CASE)

    fun validateReadOnlySql(rawSql: String): Result<String> {
        val strippedComments = stripSqlCommentsAndLiteralsSummary(rawSql)
        val cleaned = rawSql.trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a SELECT query."))
        }

        val normalizedForTokens = strippedComments.trim()
        val trailingTrimmed = normalizedForTokens.trimEnd(';', ' ', '\t', '\r', '\n')
        if (';' in trailingTrimmed) {
            return Result.failure(IllegalArgumentException("Multiple SQL statements are not allowed in read-only mode."))
        }

        val tokens = Regex("[A-Za-z_][A-Za-z0-9_]*")
            .findAll(trailingTrimmed)
            .map { it.value.uppercase(Locale.US) }
            .toList()

        val first = tokens.firstOrNull()
            ?: return Result.failure(IllegalArgumentException("Enter a valid SELECT query."))

        if (first !in ALLOWED_START_KEYWORDS) {
            return Result.failure(
                IllegalArgumentException("Only read-only SELECT, WITH, EXPLAIN, or inspection PRAGMA queries are allowed (found $first).")
            )
        }

        if (first == "PRAGMA") {
            if ('=' in trailingTrimmed) {
                return Result.failure(IllegalArgumentException("Mutating PRAGMA assignments are blocked."))
            }
            val pragmaName = tokens.getOrNull(1)
            val hasParens = '(' in trailingTrimmed
            if (pragmaName != null && pragmaName in MUTATING_PRAGMAS && (hasParens || '=' in trailingTrimmed)) {
                return Result.failure(IllegalArgumentException("PRAGMA $pragmaName is blocked in read-only mode."))
            }
        }

        val badKeyword = tokens.firstOrNull { it in FORBIDDEN_KEYWORDS }
        if (badKeyword != null) {
            return Result.failure(
                IllegalArgumentException("Write or schema-modifying keyword '$badKeyword' is blocked in read-only inspector.")
            )
        }

        // Allow SQL scalar `replace(x, y, z)` function calls, while blocking `REPLACE INTO` / `OR REPLACE`.
        for (match in REPLACE_KEYWORD_REGEX.findAll(trailingTrimmed)) {
            var lookahead = match.range.last + 1
            while (lookahead < trailingTrimmed.length && trailingTrimmed[lookahead].isWhitespace()) {
                lookahead++
            }
            if (lookahead >= trailingTrimmed.length || trailingTrimmed[lookahead] != '(') {
                return Result.failure(
                    IllegalArgumentException("Write keyword 'REPLACE' is blocked in read-only inspector.")
                )
            }
        }

        // Allow `CASE ... END` expressions while rejecting standalone transaction `END`.
        var caseDepth = 0
        for (token in tokens) {
            when (token) {
                "CASE" -> caseDepth++
                "END" -> {
                    if (caseDepth <= 0) {
                        return Result.failure(
                            IllegalArgumentException("Write or schema-modifying keyword 'END' is blocked in read-only inspector.")
                        )
                    }
                    caseDepth--
                }
            }
        }

        return Result.success(cleaned.trimEnd().trimEnd(';').trim())
    }

    /**
     * Replaces SQL comments (`-- ...`, `/* ... */`) and string/identifier literals (`'...'`, `"..."`, `[...]`, `` `...` ``)
     * with single spaces so keyword & semicolon checks cannot be bypassed or fooled by literal strings.
     */
    private fun stripSqlCommentsAndLiteralsSummary(sql: String): String {
        val out = StringBuilder(sql.length)
        var i = 0
        val n = sql.length
        while (i < n) {
            val c = sql[i]
            val next = if (i + 1 < n) sql[i + 1] else '\u0000'
            when {
                c == '-' && next == '-' -> {
                    i += 2
                    while (i < n && sql[i] != '\n') i++
                    out.append(' ')
                }
                c == '/' && next == '*' -> {
                    i += 2
                    while (i + 1 < n && !(sql[i] == '*' && sql[i + 1] == '/')) i++
                    i = (i + 2).coerceAtMost(n)
                    out.append(' ')
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val quote = c
                    i++
                    while (i < n) {
                        if (sql[i] == quote) {
                            if (i + 1 < n && sql[i + 1] == quote) {
                                i += 2
                            } else {
                                i++
                                break
                            }
                        } else {
                            i++
                        }
                    }
                    out.append(" LITERAL ")
                }
                c == '[' -> {
                    i++
                    while (i < n && sql[i] != ']') i++
                    if (i < n) i++
                    out.append(" IDENT ")
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}

/**
 * Pure-Kotlin RFC-4180 CSV and JSON row exporter tested directly in JVM unit tests.
 */
object SqliteTableExporter {

    fun writeCsv(
        columns: List<String>,
        rows: Sequence<List<SqliteCellValue>>,
        output: OutputStream
    ) {
        val writer = OutputStreamWriter(output, StandardCharsets.UTF_8)
        writer.write(columns.joinToString(",") { escapeCsvCell(it) })
        writer.write("\r\n")
        for (row in rows) {
            val line = columns.indices.joinToString(",") { colIdx ->
                val cell = row.getOrNull(colIdx) ?: SqliteCellValue.Null
                when (cell) {
                    SqliteCellValue.Null -> ""
                    is SqliteCellValue.Integer -> cell.value.toString()
                    is SqliteCellValue.Real -> cell.value.toString()
                    is SqliteCellValue.Text -> escapeCsvCell(cell.value)
                    is SqliteCellValue.Blob -> escapeCsvCell(
                        cell.exportHex?.let { "0x$it" } ?: cell.displayText
                    )
                }
            }
            writer.write(line)
            writer.write("\r\n")
        }
        writer.flush()
    }

    fun writeJson(
        columns: List<String>,
        rows: Sequence<List<SqliteCellValue>>,
        output: OutputStream
    ) {
        val writer = OutputStreamWriter(output, StandardCharsets.UTF_8)
        writer.write("[\n")
        var firstRow = true
        for (row in rows) {
            if (!firstRow) writer.write(",\n")
            firstRow = false
            writer.write("  {")
            columns.forEachIndexed { idx, col ->
                if (idx > 0) writer.write(", ")
                writer.write(quoteJsonString(col))
                writer.write(": ")
                val cell = row.getOrNull(idx) ?: SqliteCellValue.Null
                writer.write(formatJsonCell(cell))
            }
            writer.write("}")
        }
        writer.write("\n]\n")
        writer.flush()
    }

    private fun escapeCsvCell(raw: String): String {
        val needsQuotes = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuotes) return raw
        return "\"${raw.replace("\"", "\"\"")}\""
    }

    private fun formatJsonCell(cell: SqliteCellValue): String = when (cell) {
        SqliteCellValue.Null -> "null"
        is SqliteCellValue.Integer -> cell.value.toString()
        is SqliteCellValue.Real -> {
            if (cell.value.isFinite()) cell.value.toString() else "null"
        }
        is SqliteCellValue.Text -> quoteJsonString(cell.value)
        is SqliteCellValue.Blob -> quoteJsonString("0x${cell.exportHex ?: cell.previewHex}")
    }

    private fun quoteJsonString(raw: String): String {
        val sb = StringBuilder(raw.length + 4)
        sb.append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}

/**
 * Strict read-only SQLite database inspection session. Stages SAF / archive / WAL-locked
 * databases safely into `cacheDir/explorer_staging/` when needed and closes every cursor
 * and database handle deterministically.
 */
class SqliteDatabaseSession(
    private val context: Context,
    private val mountRegistry: MountRegistry
) : Closeable {

    private val dbMutex = Mutex()
    private val activeSignalsLock = Any()
    private val activeSignals = LinkedHashSet<CancellationSignal>()
    private val closedFlag = AtomicBoolean(false)
    private val cachedTableRowCounts = HashMap<String, Long>()
    private val cachedViewNames = HashSet<String>()

    private var database: SQLiteDatabase? = null
    private var stagedDir: File? = null
    var displayName: String = ""
        private set
    var isStagedSnapshot: Boolean = false
        private set

    suspend fun openReadOnly(
        mountId: String,
        path: String,
        fileName: String
    ) = dbMutex.withLock {
        withContext(Dispatchers.IO) {
            closedFlag.set(false)
            closeLocked()
            displayName = fileName
            val fs = mountRegistry.getFileSystem(mountId)
                ?: throw IOException("Storage mount unavailable: $mountId")

            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                val localFile = File(ExplorerPathUtils.normalizePath(path))
                if (!localFile.exists()) throw IOException("Database file not found: $path")
                val openedDirect = runCatching {
                    SQLiteDatabase.openDatabase(
                        localFile.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                    )
                }.getOrNull()
                if (openedDirect != null) {
                    database = openedDirect
                    isStagedSnapshot = false
                    return@withContext
                }
            }

            // Stage into app cache for SAF, virtual archive entries, or WAL read-only databases
            val key = "${mountId}:$path".hashCode().toUInt().toString(16)
            val dir = File(File(context.cacheDir, "explorer_staging"), "sqlite_$key").apply { mkdirs() }
            stagedDir = dir
            val safeBase = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "inspect.db" }
            val stagedDb = File(dir, safeBase)
            copyStreamToFile(fs, path, stagedDb)

            // Also stage -wal / -shm companions when present in same directory
            val parent = ExplorerPathUtils.parentPath(path, fs.rootPath)
            if (parent != null) {
                for (suffix in listOf("-wal", "-shm", "-journal")) {
                    val sidecarPath = ExplorerPathUtils.joinPath(parent, "${fileName}$suffix")
                    if (runCatching { fs.stat(sidecarPath) != null }.getOrDefault(false)) {
                        runCatching { copyStreamToFile(fs, sidecarPath, File(dir, "$safeBase$suffix")) }
                    }
                }
            }

            database = SQLiteDatabase.openDatabase(
                stagedDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            isStagedSnapshot = true
        }
    }

    suspend fun openReadOnlyUri(
        uri: Uri,
        fileName: String
    ) = dbMutex.withLock {
        withContext(Dispatchers.IO) {
            closedFlag.set(false)
            closeLocked()
            displayName = fileName
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val localFile = File(uri.path!!)
                if (!localFile.exists()) throw IOException("Database file not found: ${localFile.absolutePath}")
                val openedDirect = runCatching {
                    SQLiteDatabase.openDatabase(
                        localFile.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                    )
                }.getOrNull()
                if (openedDirect != null) {
                    database = openedDirect
                    isStagedSnapshot = false
                    return@withContext
                }
            }

            val key = uri.toString().hashCode().toUInt().toString(16)
            val dir = File(File(context.cacheDir, "explorer_staging"), "sqlite_uri_$key").apply { mkdirs() }
            stagedDir = dir
            val safeBase = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "inspect.db" }
            val stagedDb = File(dir, safeBase)
            val inStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open SQLite file: $uri")
            inStream.use { input ->
                FileOutputStream(stagedDb).use { output ->
                    input.copyTo(output, 64 * 1024)
                }
            }
            database = SQLiteDatabase.openDatabase(
                stagedDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            isStagedSnapshot = true
        }
    }

    private suspend fun <T> withDbLockedCancellable(
        block: (SQLiteDatabase, CancellationSignal) -> T
    ): T = dbMutex.withLock {
        withContext(Dispatchers.IO) {
            val db = requireDb()
            val signal = CancellationSignal()
            synchronized(activeSignalsLock) { activeSignals += signal }
            val jobHandle = coroutineContext[Job]?.invokeOnCompletion { signal.cancel() }
            try {
                coroutineContext.ensureActive()
                block(db, signal)
            } finally {
                jobHandle?.dispose()
                synchronized(activeSignalsLock) { activeSignals -= signal }
                if (closedFlag.get()) {
                    closeLocked()
                }
            }
        }
    }

    suspend fun loadSchemaObjects(): List<SqliteSchemaObject> = withDbLockedCancellable { db, signal ->
        val rawItems = mutableListOf<Triple<String, SqliteObjectType, String?>>()
        db.rawQuery(
            "SELECT name, type, sql FROM sqlite_master WHERE type IN ('table','view','index') AND name NOT LIKE 'sqlite_%' ORDER BY type, name",
            null,
            signal
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                val typeStr = cursor.getString(1)?.lowercase(Locale.US)
                val sql = cursor.getString(2)
                val objType = when (typeStr) {
                    "table" -> SqliteObjectType.TABLE
                    "view" -> SqliteObjectType.VIEW
                    "index" -> SqliteObjectType.INDEX
                    else -> continue
                }
                rawItems += Triple(name, objType, sql)
            }
        }
        cachedViewNames.clear()
        cachedTableRowCounts.clear()
        rawItems.forEach { (name, objType, _) ->
            if (objType == SqliteObjectType.VIEW) cachedViewNames += name
        }

        // Skip upfront full-table SELECT COUNT(*) across every table/view so opening multi-GB DBs is instant.
        rawItems.map { (name, objType, sql) ->
            signal.throwIfCanceled()
            val columns = if (objType == SqliteObjectType.TABLE || objType == SqliteObjectType.VIEW) {
                loadColumns(db, name, signal)
            } else {
                emptyList()
            }
            SqliteSchemaObject(
                name = name,
                type = objType,
                sql = sql,
                rowCount = cachedTableRowCounts[name],
                columns = columns
            )
        }
    }

    suspend fun queryTablePage(
        tableName: String,
        pageIndex: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        orderByColumn: String? = null,
        ascending: Boolean = true
    ): SqliteQueryPage = withDbLockedCancellable { db, signal ->
        val startMs = System.currentTimeMillis()
        val quotedTable = quoteIdentifier(tableName)
        val totalCount = if (tableName in cachedViewNames) {
            null
        } else {
            cachedTableRowCounts[tableName] ?: runCatching {
                db.rawQuery("SELECT COUNT(*) FROM $quotedTable", null, signal).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else null
                }
            }.getOrNull()?.also { count -> cachedTableRowCounts[tableName] = count }
        }

        val orderClause = orderByColumn?.takeIf { it.isNotBlank() }?.let { col ->
            " ORDER BY ${quoteIdentifier(col)} ${if (ascending) "ASC" else "DESC"}"
        }.orEmpty()
        val offset = (pageIndex.coerceAtLeast(0)) * pageSize
        val sql = "SELECT * FROM $quotedTable$orderClause LIMIT ${pageSize + 1} OFFSET $offset"

        db.rawQuery(sql, null, signal).use { cursor ->
            val columns = cursor.columnNames.toList()
            val rows = ArrayList<List<SqliteCellValue>>(pageSize)
            var hasNext = false
            while (cursor.moveToNext()) {
                signal.throwIfCanceled()
                if (rows.size >= pageSize) {
                    hasNext = true
                    break
                }
                rows += readCursorRow(cursor, fullBlobExport = false)
            }
            SqliteQueryPage(
                columns = columns,
                rows = rows,
                totalRowsEstimate = totalCount,
                pageIndex = pageIndex,
                pageSize = pageSize,
                hasNextPage = hasNext,
                elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
        }
    }

    suspend fun executeReadOnlyQuery(
        rawSql: String,
        pageIndex: Int = 0,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ): SqliteQueryPage = withDbLockedCancellable { db, signal ->
        val validatedSql = SqliteReadOnlyQueryGuard.validateReadOnlySql(rawSql).getOrThrow()
        val startMs = System.currentTimeMillis()
        val startRow = pageIndex.coerceAtLeast(0) * pageSize
        val endExclusive = startRow + pageSize

        db.rawQuery(validatedSql, null, signal).use { cursor ->
            val columns = cursor.columnNames.toList()
            val rows = ArrayList<List<SqliteCellValue>>(pageSize)
            var idx = 0
            var hasNext = false
            while (cursor.moveToNext()) {
                signal.throwIfCanceled()
                if (idx in startRow until endExclusive) {
                    rows += readCursorRow(cursor, fullBlobExport = false)
                } else if (idx >= endExclusive) {
                    hasNext = true
                    break
                }
                idx++
            }
            SqliteQueryPage(
                columns = columns,
                rows = rows,
                totalRowsEstimate = null,
                pageIndex = pageIndex,
                pageSize = pageSize,
                hasNextPage = hasNext,
                elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            )
        }
    }

    suspend fun exportTable(
        tableName: String,
        format: SqliteExportFormat,
        output: OutputStream
    ) {
        val sql = "SELECT * FROM ${quoteIdentifier(tableName)}"
        exportQuery(sql, format, output)
    }

    suspend fun exportQuery(
        rawSql: String,
        format: SqliteExportFormat,
        output: OutputStream
    ) = withDbLockedCancellable { db, signal ->
        val validatedSql = SqliteReadOnlyQueryGuard.validateReadOnlySql(rawSql).getOrThrow()
        db.rawQuery(validatedSql, null, signal).use { cursor ->
            val columns = cursor.columnNames.toList()
            val rowSequence = sequence {
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled()
                    yield(readCursorRow(cursor, fullBlobExport = true))
                }
            }
            when (format) {
                SqliteExportFormat.CSV -> SqliteTableExporter.writeCsv(columns, rowSequence, output)
                SqliteExportFormat.JSON -> SqliteTableExporter.writeJson(columns, rowSequence, output)
                SqliteExportFormat.SQL_DUMP -> {
                    val path = db.path ?: throw IOException("SQLite backing file path is unavailable.")
                    com.danielsapps.suite1337.core.conversion.engines.XlsxAndSqliteConverterEngine
                        .exportSqliteToSqlDump(File(path), output)
                }
            }
        }
    }

    suspend fun exportSqlDump(output: OutputStream) = withDbLockedCancellable { db, _ ->
        val path = db.path ?: throw IOException("SQLite backing file path is unavailable.")
        com.danielsapps.suite1337.core.conversion.engines.XlsxAndSqliteConverterEngine
            .exportSqliteToSqlDump(File(path), output)
    }

    private fun loadColumns(
        db: SQLiteDatabase,
        tableName: String,
        signal: CancellationSignal
    ): List<SqliteColumnInfo> {
        val list = mutableListOf<SqliteColumnInfo>()
        runCatching {
            db.rawQuery("PRAGMA table_info(${quoteIdentifier(tableName)})", null, signal).use { cursor ->
                while (cursor.moveToNext()) {
                    list += SqliteColumnInfo(
                        cid = cursor.getInt(0),
                        name = cursor.getString(1).orEmpty(),
                        type = cursor.getString(2).orEmpty().ifBlank { "ANY" },
                        notNull = cursor.getInt(3) != 0,
                        defaultValue = if (cursor.isNull(4)) null else cursor.getString(4),
                        isPrimaryKey = cursor.getInt(5) != 0
                    )
                }
            }
        }
        return list
    }

    private fun readCursorRow(
        cursor: Cursor,
        fullBlobExport: Boolean
    ): List<SqliteCellValue> {
        val colCount = cursor.columnCount
        val cells = ArrayList<SqliteCellValue>(colCount)
        for (i in 0 until colCount) {
            val cell = try {
                when (cursor.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> SqliteCellValue.Null
                    Cursor.FIELD_TYPE_INTEGER -> SqliteCellValue.Integer(cursor.getLong(i))
                    Cursor.FIELD_TYPE_FLOAT -> SqliteCellValue.Real(cursor.getDouble(i))
                    Cursor.FIELD_TYPE_STRING -> {
                        val raw = cursor.getString(i).orEmpty()
                        val display = if (!fullBlobExport && raw.length > MAX_DISPLAY_TEXT_CHARS) {
                            "${raw.take(MAX_DISPLAY_TEXT_CHARS)}… (${raw.length} chars)"
                        } else {
                            raw
                        }
                        SqliteCellValue.Text(display)
                    }
                    Cursor.FIELD_TYPE_BLOB -> {
                        val bytes = cursor.getBlob(i)
                        val previewHex = bytes.take(16).joinToString("") {
                            String.format(Locale.US, "%02X", it.toInt() and 0xFF)
                        } + if (bytes.size > 16) "…" else ""
                        val exportHex = if (fullBlobExport) {
                            val exportBytes = if (bytes.size > MAX_EXPORT_BLOB_BYTES) {
                                bytes.copyOf(MAX_EXPORT_BLOB_BYTES)
                            } else {
                                bytes
                            }
                            exportBytes.joinToString("") {
                                String.format(Locale.US, "%02X", it.toInt() and 0xFF)
                            } + if (bytes.size > MAX_EXPORT_BLOB_BYTES) "…[truncated]" else ""
                        } else {
                            null
                        }
                        SqliteCellValue.Blob(
                            byteCount = bytes.size,
                            previewHex = previewHex,
                            exportHex = exportHex
                        )
                    }
                    else -> SqliteCellValue.Null
                }
            } catch (_: SQLiteBlobTooBigException) {
                SqliteCellValue.Text(context.getString(R.string.sqlite_insp_cell_too_large))
            } catch (_: Throwable) {
                SqliteCellValue.Text(context.getString(R.string.sqlite_insp_cell_unreadable))
            }
            cells += cell
        }
        return cells
    }

    private suspend fun copyStreamToFile(fs: ExplorerFileSystem, path: String, dest: File) {
        fs.openInputStream(path).use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output, 64 * 1024)
            }
        }
    }

    private fun quoteIdentifier(identifier: String): String =
        "\"${identifier.replace("\"", "\"\"")}\""

    private fun requireDb(): SQLiteDatabase =
        database ?: throw IllegalStateException("No SQLite database is currently open.")

    private fun closeLocked() {
        runCatching { database?.close() }
        database = null
        cachedTableRowCounts.clear()
        cachedViewNames.clear()
        stagedDir?.let { runCatching { it.deleteRecursively() } }
        stagedDir = null
    }

    override fun close() {
        closedFlag.set(true)
        synchronized(activeSignalsLock) {
            activeSignals.forEach { runCatching { it.cancel() } }
        }
        if (dbMutex.tryLock()) {
            try {
                closeLocked()
            } finally {
                dbMutex.unlock()
            }
        }
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 100
        const val MAX_DISPLAY_TEXT_CHARS = 8_192
        const val MAX_EXPORT_BLOB_BYTES = 1_048_576
    }
}
