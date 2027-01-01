package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.engines.StructuredDataConverterEngine
import com.danielsapps.suite1337.core.conversion.engines.WorkbookSheet
import com.danielsapps.suite1337.core.conversion.engines.XlsxAndSqliteConverterEngine
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataReport
import com.danielsapps.suite1337.core.explorer.viewers.SqliteDatabaseSession
import com.danielsapps.suite1337.core.explorer.viewers.SqliteExportFormat
import com.danielsapps.suite1337.core.explorer.viewers.SqliteObjectType
import com.danielsapps.suite1337.core.explorer.viewers.SqliteQueryPage
import com.danielsapps.suite1337.core.explorer.viewers.SqliteSchemaObject
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.explorer.labelRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class SqliteInspectorTab(val title: String) {
    DATA_GRID("Data Grid"),
    SCHEMA("Schema"),
    SQL_RUNNER("SQL Runner")
}

data class SqliteViewerUiState(
    val hasDatabase: Boolean = false,
    val fileName: String = "",
    val isStagedSnapshot: Boolean = false,
    val isLoading: Boolean = false,
    val activeTab: SqliteInspectorTab = SqliteInspectorTab.DATA_GRID,
    val schemaObjects: List<SqliteSchemaObject> = emptyList(),
    val selectedObjectName: String? = null,
    val dataPage: SqliteQueryPage? = null,
    val sortColumn: String? = null,
    val sortAscending: Boolean = true,
    val sqlInput: String = "",
    val sqlResultPage: SqliteQueryPage? = null,
    val sqlError: UiText? = null,
    val isRunningSql: Boolean = false,
    val isExporting: Boolean = false,
    val errorMessage: UiText? = null,
    val statusMessage: UiText? = null,
    val apkReport: ApkMetadataReport? = null,
    val isInspectingApk: Boolean = false,
    val apkError: UiText? = null,
    val showApkSheet: Boolean = false
)

class SqliteViewerViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val apkMetadataAnalyzer: ApkMetadataAnalyzer
) : ViewModel() {

    private val _uiState = MutableStateFlow(SqliteViewerUiState())
    val uiState: StateFlow<SqliteViewerUiState> = _uiState.asStateFlow()

    private val session = SqliteDatabaseSession(appContext, mountRegistry)
    private var loadJob: Job? = null
    private var pageJob: Job? = null
    private var sqlJob: Job? = null
    private var apkJob: Job? = null
    private var exportJob: Job? = null

    fun loadTarget(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileNameHint: String? = null
    ) {
        if (mountId.isNullOrBlank() && path.isNullOrBlank() && uri == null) return
        val resolvedName = fileNameHint?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.let(::resolveDisplayNameFromUri)
            ?: appContext.getString(R.string.sqlite_default_filename)

        if (resolvedName.endsWith(".apk", ignoreCase = true)) {
            inspectApk(mountId, path, uri, resolvedName)
            return
        }

        loadJob?.cancel()
        pageJob?.cancel()
        sqlJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.value = SqliteViewerUiState(
                hasDatabase = true,
                fileName = resolvedName,
                isLoading = true
            )
            try {
                if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                    session.openReadOnly(mountId, path, resolvedName)
                } else if (uri != null) {
                    session.openReadOnlyUri(uri, resolvedName)
                } else {
                    throw IllegalArgumentException(appContext.getString(R.string.sqlite_err_no_db))
                }
                val objects = session.loadSchemaObjects()
                val initialTable = objects.firstOrNull {
                    it.type == SqliteObjectType.TABLE || it.type == SqliteObjectType.VIEW
                }?.name
                val initialPage = initialTable?.let {
                    session.queryTablePage(it, pageIndex = 0)
                }
                val defaultSql = initialTable?.let { "SELECT * FROM \"$it\" LIMIT 100" }
                    ?: "SELECT name, type, sql FROM sqlite_master"
                _uiState.update {
                    it.copy(
                        hasDatabase = true,
                        isLoading = false,
                        isStagedSnapshot = session.isStagedSnapshot,
                        schemaObjects = objects,
                        selectedObjectName = initialTable,
                        dataPage = initialPage,
                        sqlInput = defaultSql,
                        errorMessage = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun inspectApk(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileName: String
    ) {
        apkJob?.cancel()
        apkJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showApkSheet = true,
                    isInspectingApk = true,
                    apkReport = null,
                    apkError = null
                )
            }
            try {
                val report = if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                    val fs = mountRegistry.getFileSystem(mountId)
                        ?: throw IllegalStateException(appContext.getString(R.string.sqlite_err_mount_unavailable))
                    val node = fs.stat(path) ?: throw IllegalStateException(appContext.getString(R.string.sqlite_err_no_apk))
                    apkMetadataAnalyzer.inspect(node)
                } else if (uri != null) {
                    apkMetadataAnalyzer.inspectUri(uri, fileName)
                } else {
                    throw IllegalArgumentException(appContext.getString(R.string.sqlite_err_no_apk))
                }
                _uiState.update {
                    it.copy(
                        isInspectingApk = false,
                        apkReport = report,
                        apkError = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isInspectingApk = false,
                        apkError = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun dismissApkSheet() {
        _uiState.update { it.copy(showApkSheet = false) }
    }

    fun selectTab(tab: SqliteInspectorTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectTableOrView(name: String) {
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedObjectName = name,
                    sortColumn = null,
                    sortAscending = true,
                    isLoading = true
                )
            }
            try {
                val page = session.queryTablePage(tableName = name, pageIndex = 0)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        dataPage = page,
                        sqlInput = "SELECT * FROM \"$name\" LIMIT 100",
                        activeTab = SqliteInspectorTab.DATA_GRID
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun toggleSortColumn(column: String) {
        val table = _uiState.value.selectedObjectName ?: return
        val nextAsc = if (_uiState.value.sortColumn == column) !_uiState.value.sortAscending else true
        loadTablePage(table, pageIndex = 0, sortCol = column, ascending = nextAsc)
    }

    fun loadTablePage(
        tableName: String = _uiState.value.selectedObjectName ?: "",
        pageIndex: Int,
        sortCol: String? = _uiState.value.sortColumn,
        ascending: Boolean = _uiState.value.sortAscending
    ) {
        if (tableName.isBlank()) return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val page = session.queryTablePage(
                    tableName = tableName,
                    pageIndex = pageIndex.coerceAtLeast(0),
                    orderByColumn = sortCol,
                    ascending = ascending
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        dataPage = page,
                        sortColumn = sortCol,
                        sortAscending = ascending
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun updateSqlInput(sql: String) {
        _uiState.update { it.copy(sqlInput = sql) }
    }

    fun runSqlQuery(pageIndex: Int = 0) {
        val sql = _uiState.value.sqlInput
        sqlJob?.cancel()
        sqlJob = viewModelScope.launch {
            _uiState.update { it.copy(isRunningSql = true, sqlError = null) }
            try {
                val page = session.executeReadOnlyQuery(sql, pageIndex = pageIndex)
                _uiState.update {
                    it.copy(
                        isRunningSql = false,
                        sqlResultPage = page,
                        sqlError = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isRunningSql = false,
                        sqlError = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun exportToUri(
        destUri: Uri,
        format: SqliteExportFormat,
        fromSqlTab: Boolean
    ) {
        val table = _uiState.value.selectedObjectName
        val sql = _uiState.value.sqlInput
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            try {
                withContext(Dispatchers.IO) {
                    val out = appContext.contentResolver.openOutputStream(destUri, "wt")
                        ?: appContext.contentResolver.openOutputStream(destUri)
                        ?: throw IllegalStateException(appContext.getString(R.string.error_saf_permission_denied))
                    out.use { stream ->
                        if (format == SqliteExportFormat.SQL_DUMP) {
                            session.exportSqlDump(stream)
                        } else if (fromSqlTab && sql.isNotBlank()) {
                            session.exportQuery(sql, format, stream)
                        } else if (!table.isNullOrBlank()) {
                            session.exportTable(table, format, stream)
                        } else {
                            throw IllegalStateException(appContext.getString(R.string.sqlite_err_no_export_target))
                        }
                    }
                }
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusMessage = if (format == SqliteExportFormat.SQL_DUMP) {
                            UiText.StringResource(
                                R.string.sqlite_export_sql_success,
                                _uiState.value.fileName.ifBlank { "database.sqlite" }
                            )
                        } else {
                            UiText.StringResource(
                                R.string.sqlite_status_exported,
                                UiText.StringResource(format.labelRes)
                            )
                        }
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun importCsvOrJsonTable(sourceUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val (dbFile, tableName, inserted) = withContext(Dispatchers.IO) {
                    var pickedName = "imported.csv"
                    appContext.contentResolver.query(sourceUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) pickedName = c.getString(0)?.takeIf { it.isNotBlank() } ?: pickedName
                    }
                    val ext = pickedName.substringAfterLast('.', "csv").lowercase(Locale.US)
                    val stem = XlsxAndSqliteConverterEngine.sanitizeSqlIdentifier(pickedName.substringBeforeLast('.'))
                    val rawText = appContext.contentResolver.openInputStream(sourceUri)?.use { inp ->
                        inp.bufferedReader(Charsets.UTF_8).readText()
                    } ?: throw IllegalStateException(appContext.getString(R.string.error_saf_permission_denied))
                    val value = StructuredDataConverterEngine.parse(rawText, ext)
                    val (headers, rows) = StructuredDataConverterEngine.toTableRows(value)
                    val dir = File(appContext.cacheDir, "sqlite_imports").apply { mkdirs() }
                    val targetDb = File(dir, "${stem}_${System.currentTimeMillis()}.sqlite")
                    val count = XlsxAndSqliteConverterEngine.importSheetsIntoSqlite(
                        listOf(WorkbookSheet(stem, headers, rows)),
                        targetDb
                    )
                    Triple(targetDb, stem, count)
                }
                loadTarget(null, null, Uri.fromFile(dbFile), dbFile.name)
                showNotice(UiText.StringResource(R.string.sqlite_import_success, tableName, inserted))
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update { it.copy(isLoading = false) }
                showNotice(UiText.StringResource(R.string.sqlite_import_failed, UserFriendlyErrorMapper.map(err)))
            }
        }
    }

    fun showNotice(msg: UiText) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    fun showNotice(msg: String) {
        _uiState.update { it.copy(statusMessage = UiText.DynamicString(msg)) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun resolveDisplayNameFromUri(uri: Uri): String {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).name
        }
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: appContext.getString(R.string.sqlite_default_filename)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: appContext.getString(R.string.sqlite_default_filename)
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        pageJob?.cancel()
        sqlJob?.cancel()
        apkJob?.cancel()
        exportJob?.cancel()
        session.close()
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            apkMetadataAnalyzer: ApkMetadataAnalyzer
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SqliteViewerViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    apkMetadataAnalyzer = apkMetadataAnalyzer
                ) as T
            }
        }
    }
}
