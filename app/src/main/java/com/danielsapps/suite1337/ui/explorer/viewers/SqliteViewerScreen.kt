package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine
import com.danielsapps.suite1337.core.explorer.viewers.SqliteCellValue
import com.danielsapps.suite1337.core.explorer.viewers.SqliteExportFormat
import com.danielsapps.suite1337.core.explorer.viewers.SqliteObjectType
import com.danielsapps.suite1337.core.explorer.viewers.SqliteQueryPage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.explorer.titleRes

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SqliteViewerScreen(
    viewModel: SqliteViewerViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    aiTextAssistantEngine: AiTextAssistantEngine? = null,
    onOpenInHexViewer: ((mountId: String?, path: String?, uri: Uri?, name: String?) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showExportMenu by remember { mutableStateOf(false) }
    var pendingExportFormat by remember { mutableStateOf(SqliteExportFormat.CSV) }
    var inspectedCell by remember { mutableStateOf<Pair<String, SqliteCellValue>?>(null) }

    val openDbOrApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            viewModel.loadTarget(null, null, pickedUri, null)
        }
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        if (destUri != null) {
            viewModel.exportToUri(
                destUri = destUri,
                format = pendingExportFormat,
                fromSqlTab = state.activeTab == SqliteInspectorTab.SQL_RUNNER
            )
        }
    }

    val importTableLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            viewModel.importCsvOrJsonTable(pickedUri)
        }
    }

    LaunchedEffect(initialMountId, initialPath, initialUri) {
        if (!initialMountId.isNullOrBlank() || !initialPath.isNullOrBlank() || initialUri != null) {
            viewModel.loadTarget(initialMountId, initialPath, initialUri, initialName)
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState, modifier = Modifier.navigationBarsPadding())
        },
        topBar = {
            AppTopBar(
                title = state.fileName.ifBlank { stringResource(R.string.sqlite_screen_title) },
                subtitle = if (state.hasDatabase && !state.isLoading) {
                    val tableCount = state.schemaObjects.count { it.type == SqliteObjectType.TABLE }
                    val mode = stringResource(
                        if (state.isStagedSnapshot) R.string.sqlite_mode_snapshot else R.string.sqlite_mode_readonly
                    )
                    pluralStringResource(R.plurals.sqlite_subtitle_loaded, tableCount, mode, tableCount)
                } else {
                    stringResource(R.string.sqlite_subtitle_idle)
                },
                onBack = onBack,
                actions = {
                    if (state.hasDatabase && !state.isLoading) {
                        Box {
                            IconButton(
                                onClick = { showExportMenu = true },
                                enabled = !state.isExporting
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.sqlite_cd_export))
                            }
                            DropdownMenu(
                                expanded = showExportMenu,
                                onDismissRequest = { showExportMenu = false }
                            ) {
                                val base = (state.selectedObjectName ?: "query_result")
                                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sqlite_menu_export_csv)) },
                                    onClick = {
                                        showExportMenu = false
                                        pendingExportFormat = SqliteExportFormat.CSV
                                        exportDocLauncher.launch("$base.csv")
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sqlite_menu_export_json)) },
                                    onClick = {
                                        showExportMenu = false
                                        pendingExportFormat = SqliteExportFormat.JSON
                                        exportDocLauncher.launch("$base.json")
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sqlite_menu_export_sql)) },
                                    onClick = {
                                        showExportMenu = false
                                        pendingExportFormat = SqliteExportFormat.SQL_DUMP
                                        exportDocLauncher.launch("${state.fileName.substringBeforeLast('.').ifBlank { base }}.sql")
                                    }
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sqlite_menu_import_table)) },
                                    onClick = {
                                        showExportMenu = false
                                        importTableLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "application/json", "*/*"))
                                    }
                                )
                                val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                                val appSettings = com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot.current
                                val dbRef = remember(initialMountId, initialPath, initialUri, state.fileName) {
                                    com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                                        mountId = initialMountId,
                                        path = initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" },
                                        uriString = initialUri?.toString().orEmpty(),
                                        displayName = state.fileName.ifBlank { initialName ?: "database.sqlite" },
                                        mimeType = "application/x-sqlite3"
                                    )
                                }
                                if (conversionLauncher != null &&
                                    com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(dbRef), appSettings)
                                ) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = {
                                            showExportMenu = false
                                            conversionLauncher(listOf(dbRef))
                                        }
                                    )
                                }
                            }
                        }
                    }
                    if ((state.hasDatabase || state.apkReport != null) && !state.isLoading && onOpenInHexViewer != null) {
                        IconButton(
                            onClick = {
                                onOpenInHexViewer(
                                    initialMountId,
                                    initialPath,
                                    initialUri,
                                    state.fileName.ifBlank { initialName }
                                )
                            }
                        ) {
                            Icon(Icons.Rounded.Memory, contentDescription = stringResource(R.string.sqlite_cd_open_hex))
                        }
                    }
                    IconButton(onClick = { openDbOrApkLauncher.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.sqlite_cd_open_file))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            when {
                !state.hasDatabase -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = stringResource(R.string.sqlite_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.sqlite_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { openDbOrApkLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.sqlite_btn_open_file))
                            }
                        }
                    }
                }

                state.isLoading && state.schemaObjects.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                state.errorMessage != null -> {
                    val err = state.errorMessage!!
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Text(
                                text = err.asString(),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }

                else -> {
                    // Table / View Selector Strip
                    val browsableObjects = state.schemaObjects.filter {
                        it.type == SqliteObjectType.TABLE || it.type == SqliteObjectType.VIEW
                    }
                    if (browsableObjects.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(browsableObjects, key = { "${it.type}_${it.name}" }) { obj ->
                                val selected = obj.name == state.selectedObjectName
                                Surface(
                                    onClick = { viewModel.selectTableOrView(obj.name) },
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    border = if (selected) {
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                    } else null,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = obj.rowCount?.let {
                                                stringResource(R.string.sqlite_table_row_count, obj.name, it)
                                            } ?: obj.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }

                    ScrollableTabRow(
                        selectedTabIndex = state.activeTab.ordinal,
                        edgePadding = 12.dp
                    ) {
                        SqliteInspectorTab.entries.forEach { tab ->
                            Tab(
                                selected = state.activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                text = {
                                    Text(
                                        stringResource(tab.titleRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )
                        }
                    }

                    when (state.activeTab) {
                        SqliteInspectorTab.DATA_GRID -> {
                            val page = state.dataPage
                            if (page == null) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        stringResource(R.string.sqlite_select_table_hint),
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            } else {
                                SqlitePagedGridView(
                                    page = page,
                                    sortColumn = state.sortColumn,
                                    sortAscending = state.sortAscending,
                                    onHeaderClick = viewModel::toggleSortColumn,
                                    onPrevPage = {
                                        viewModel.loadTablePage(pageIndex = page.pageIndex - 1)
                                    },
                                    onNextPage = {
                                        viewModel.loadTablePage(pageIndex = page.pageIndex + 1)
                                    },
                                    onCellClick = { col, value -> inspectedCell = col to value },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        SqliteInspectorTab.SCHEMA -> {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.schemaObjects, key = { "${it.type}_${it.name}" }) { obj ->
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = stringResource(
                                                        R.string.sqlite_schema_item_title,
                                                        stringResource(obj.type.labelRes),
                                                        obj.name
                                                    ),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                if (obj.type != SqliteObjectType.INDEX) {
                                                    TextButton(onClick = { viewModel.selectTableOrView(obj.name) }) {
                                                        Text(stringResource(R.string.sqlite_schema_browse_rows))
                                                    }
                                                }
                                            }
                                            if (obj.columns.isNotEmpty()) {
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    obj.columns.forEach { col ->
                                                        Text(
                                                            text = stringResource(
                                                                R.string.sqlite_schema_col_line,
                                                                col.name,
                                                                col.type,
                                                                if (col.isPrimaryKey) " [PK]" else "",
                                                                if (col.notNull) " NOT NULL" else ""
                                                            ),
                                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                                        )
                                                    }
                                                }
                                            }
                                            obj.sql?.let { ddl ->
                                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                    Text(
                                                        text = ddl,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SqliteInspectorTab.SQL_RUNNER -> {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (aiTextAssistantEngine != null) {
                                    SqliteAiQueryAssistantPanel(
                                        schemaObjects = state.schemaObjects,
                                        assistantEngine = aiTextAssistantEngine,
                                        sourcePathOrUri = initialPath ?: initialUri?.toString(),
                                        onApplyValidatedSql = { sql, runNow ->
                                            viewModel.updateSqlInput(sql)
                                            if (runNow) viewModel.runSqlQuery(pageIndex = 0)
                                        }
                                    )
                                }
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    OutlinedTextField(
                                        value = state.sqlInput,
                                        onValueChange = viewModel::updateSqlInput,
                                        label = { Text(stringResource(R.string.sqlite_sql_field_label)) },
                                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace),
                                        minLines = 3,
                                        maxLines = 6,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(
                                        onClick = { viewModel.runSqlQuery(pageIndex = 0) },
                                        enabled = !state.isRunningSql && state.sqlInput.isNotBlank(),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.sqlite_sql_run_btn))
                                    }
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        AssistChip(
                                            onClick = {
                                                viewModel.updateSqlInput("SELECT name, type, sql FROM sqlite_master ORDER BY type, name")
                                            },
                                            label = { Text(stringResource(R.string.sqlite_sql_master_chip)) }
                                        )
                                    }
                                }

                                state.sqlError?.let { err ->
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                                        Text(
                                            text = err.asString(),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }

                                state.sqlResultPage?.let { resPage ->
                                    SqlitePagedGridView(
                                        page = resPage,
                                        sortColumn = null,
                                        sortAscending = true,
                                        onHeaderClick = {},
                                        onPrevPage = { viewModel.runSqlQuery(pageIndex = resPage.pageIndex - 1) },
                                        onNextPage = { viewModel.runSqlQuery(pageIndex = resPage.pageIndex + 1) },
                                        onCellClick = { col, value -> inspectedCell = col to value },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    inspectedCell?.let { (colName, cellValue) ->
        AlertDialog(
            onDismissRequest = { inspectedCell = null },
            title = { Text(colName) },
            text = {
                Text(
                    text = cellValue.displayText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(colName, cellValue.displayText))
                        viewModel.showNotice(UiText.StringResource(R.string.sqlite_copied_cell_value, colName))
                        inspectedCell = null
                    }
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.sqlite_btn_copy))
                }
            },
            dismissButton = {
                TextButton(onClick = { inspectedCell = null }) {
                    Text(stringResource(R.string.sqlite_btn_close))
                }
            }
        )
    }

    if (state.showApkSheet) {
        ApkInspectorSheet(
            report = state.apkReport,
            isLoading = state.isInspectingApk,
            errorMessage = state.apkError?.asString(),
            onNotice = viewModel::showNotice,
            onDismiss = viewModel::dismissApkSheet
        )
    }
}

@Composable
private fun SqlitePagedGridView(
    page: SqliteQueryPage,
    sortColumn: String?,
    sortAscending: Boolean,
    onHeaderClick: (String) -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onCellClick: (String, SqliteCellValue) -> Unit,
    modifier: Modifier = Modifier
) {
    val hScroll = rememberScrollState()
    val columnWidths = remember(page.columns) {
        page.columns.map { col -> (col.length * 10 + 44).coerceIn(110, 220).dp }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Pagination bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.sqlite_page_summary,
                        page.rows.size,
                        page.pageIndex + 1,
                        page.rows.size,
                        page.elapsedMs
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onPrevPage,
                        enabled = page.pageIndex > 0
                    ) {
                        Text(stringResource(R.string.sqlite_btn_prev))
                    }
                    TextButton(
                        onClick = onNextPage,
                        enabled = page.hasNextPage
                    ) {
                        Text(stringResource(R.string.sqlite_btn_next))
                    }
                }
            }
        }

        // Horizontally synchronized header + vertically scrollable rows
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .horizontalScroll(hScroll)
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(modifier = Modifier.padding(vertical = 6.dp, horizontal = 6.dp)) {
                    page.columns.forEachIndexed { idx, col ->
                        Row(
                            modifier = Modifier
                                .width(columnWidths[idx])
                                .clickable { onHeaderClick(col) }
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = col,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (sortColumn == col) {
                                Icon(
                                    imageVector = if (sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider()

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                itemsIndexed(page.rows) { rowIdx, rowCells ->
                    Surface(
                        color = if (rowIdx % 2 == 0) {
                            MaterialTheme.colorScheme.surface
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        }
                    ) {
                        Row(modifier = Modifier.padding(vertical = 6.dp, horizontal = 6.dp)) {
                            page.columns.forEachIndexed { colIdx, colName ->
                                val cell = rowCells.getOrNull(colIdx) ?: SqliteCellValue.Null
                                Text(
                                    text = cell.displayText,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (cell is SqliteCellValue.Null) {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .width(columnWidths[colIdx])
                                        .clickable { onCellClick(colName, cell) }
                                        .padding(horizontal = 6.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }
}
