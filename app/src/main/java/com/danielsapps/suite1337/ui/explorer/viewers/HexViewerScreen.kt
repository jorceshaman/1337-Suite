package com.danielsapps.suite1337.ui.explorer.viewers

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.viewers.HexPagedReader
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HexViewerScreen(
    viewModel: HexViewerViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    onOpenInTextEditor: ((mountId: String?, path: String?, uri: Uri?, name: String?) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    var showJumpDialog by remember { mutableStateOf(false) }

    val openFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            viewModel.loadTarget(null, null, pickedUri, null)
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

    LaunchedEffect(state.scrollRequestVersion) {
        val targetRow = state.scrollRequestRowIndex ?: return@LaunchedEffect
        if (targetRow in 0 until state.windowRowCount) {
            listState.scrollToItem(targetRow)
        }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState, modifier = Modifier.navigationBarsPadding())
        },
        topBar = {
            AppTopBar(
                title = state.fileName.ifBlank { stringResource(R.string.hex_screen_title) },
                subtitle = if (state.hasFile && !state.isLoading) {
                    val sizeText = Formatter.formatFileSize(context, state.fileLengthBytes)
                    val magic = state.magicInfo
                    if (magic != null) {
                        stringResource(R.string.hex_subtitle_loaded_sig, sizeText, magic.formatLabel)
                    } else {
                        sizeText
                    }
                } else {
                    stringResource(R.string.hex_subtitle_idle)
                },
                onBack = onBack,
                actions = {
                    if (state.hasFile) {
                        IconButton(onClick = { showJumpDialog = true }) {
                            Icon(Icons.Rounded.Tag, contentDescription = stringResource(R.string.hex_cd_jump_offset))
                        }
                        IconButton(onClick = viewModel::toggleSearchBar) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.hex_cd_search))
                        }
                        if (onOpenInTextEditor != null) {
                            IconButton(
                                onClick = {
                                    onOpenInTextEditor(
                                        initialMountId,
                                        initialPath,
                                        initialUri,
                                        state.fileName.ifBlank { initialName }
                                    )
                                }
                            ) {
                                Icon(Icons.Rounded.Code, contentDescription = stringResource(R.string.hex_cd_open_text_editor))
                            }
                        }
                    }
                    IconButton(onClick = { openFileLauncher.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.hex_cd_open_file))
                    }
                    if (state.hasFile) {
                        val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                        val appSettings = com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot.current
                        val hexRef = remember(initialMountId, initialPath, initialUri, state.fileName) {
                            com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                                mountId = initialMountId,
                                path = initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" },
                                uriString = initialUri?.toString().orEmpty(),
                                displayName = state.fileName.ifBlank { initialName ?: "file.bin" },
                                sizeBytes = state.fileLengthBytes
                            )
                        }
                        if (conversionLauncher != null &&
                            (hexRef.path != null || hexRef.uriString.isNotBlank()) &&
                            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(hexRef), appSettings)
                        ) {
                            var showOverflow by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { showOverflow = true }) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.viewer_cd_more_options))
                                }
                                DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = {
                                            showOverflow = false
                                            conversionLauncher(listOf(hexRef))
                                        }
                                    )
                                }
                            }
                        }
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
            state.magicInfo?.let { magic ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.hex_signature_banner, magic.formatLabel, magic.detail),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            if (state.isSearchVisible && state.hasFile) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CompositionLocalProvider(
                                LocalLayoutDirection provides if (state.searchIsHexMode) LayoutDirection.Ltr else LocalLayoutDirection.current
                            ) {
                                OutlinedTextField(
                                    value = state.searchQuery,
                                    onValueChange = viewModel::updateSearchQuery,
                                    label = {
                                        Text(
                                            stringResource(
                                                if (state.searchIsHexMode) R.string.hex_search_hint_hex else R.string.hex_search_hint_text
                                            )
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.searchNext(forward = false) },
                                enabled = !state.isSearching && state.searchQuery.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.KeyboardArrowUp,
                                    contentDescription = stringResource(R.string.hex_cd_prev_match),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Button(
                                onClick = { viewModel.searchNext(forward = true) },
                                enabled = !state.isSearching && state.searchQuery.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = stringResource(R.string.hex_cd_next_match),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = !state.searchIsHexMode,
                                onClick = { viewModel.setSearchHexMode(false) },
                                label = { Text(stringResource(R.string.hex_search_mode_ascii)) }
                            )
                            FilterChip(
                                selected = state.searchIsHexMode,
                                onClick = { viewModel.setSearchHexMode(true) },
                                label = { Text(stringResource(R.string.hex_search_mode_hex)) }
                            )
                            if (state.isSearching) {
                                TextButton(onClick = viewModel::cancelSearch) {
                                    Text(stringResource(R.string.hex_search_cancel_pct, (state.searchProgressFraction * 100).toInt()))
                                }
                            } else if (state.lastMatchOffset != null) {
                                Text(
                                    text = stringResource(
                                        R.string.hex_search_found_at,
                                        HexPagedReader.formatOffsetHex(state.lastMatchOffset!!, state.fileLengthBytes)
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                            }
                        }
                        if (state.isSearching) {
                            LinearProgressIndicator(
                                progress = { state.searchProgressFraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                HorizontalDivider()
            }

            when {
                !state.hasFile -> {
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
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = stringResource(R.string.hex_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.hex_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { openFileLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.hex_btn_open_file))
                            }
                        }
                    }
                }

                state.isLoading -> {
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
                    val hexHorizontalScroll = rememberScrollState()
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    // Column header bar
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(hexHorizontalScroll)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.hex_col_offset),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.widthIn(min = 76.dp)
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                for (colIdx in 0 until 16) {
                                    Text(
                                        text = String.format(Locale.US, "%02X", colIdx),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(
                                            start = if (colIdx == 8) 4.dp else 1.dp,
                                            end = 1.dp
                                        )
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.hex_col_ascii),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    LaunchedEffect(
                        listState.firstVisibleItemIndex,
                        state.windowStartRow,
                        state.readerVersion,
                        state.windowRowCount
                    ) {
                        viewModel.prefetchWindowRows(listState.firstVisibleItemIndex)
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        items(
                            count = state.windowRowCount,
                            key = { rowIdx -> "${state.readerVersion}_${state.windowStartRow + rowIdx}" }
                        ) { rowIdx ->
                            val globalRow = state.windowStartRow + rowIdx
                            val row = state.visibleRows[globalRow]
                            if (row == null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 40.dp)
                                )
                                return@items
                            }
                            val isSelectedRow = state.selectedOffset != null &&
                                state.selectedOffset!! >= row.offset &&
                                state.selectedOffset!! < row.offset + row.bytes.size

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isSelectedRow) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        }
                                    )
                                    .heightIn(min = 40.dp)
                                    .clickable { viewModel.selectByteOffset(row.offset) }
                                    .horizontalScroll(hexHorizontalScroll)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = HexPagedReader.formatOffsetHex(row.offset, state.fileLengthBytes),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.widthIn(min = 76.dp)
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    row.bytes.forEachIndexed { byteIdx, byteVal ->
                                        val absOffset = row.offset + byteIdx
                                        val isByteSelected = absOffset == state.selectedOffset
                                        val isMatch = state.lastMatchOffset != null &&
                                            absOffset >= state.lastMatchOffset!! &&
                                            absOffset < state.lastMatchOffset!! + state.lastMatchLength
                                        val bgColor = when {
                                            isByteSelected -> MaterialTheme.colorScheme.primary
                                            isMatch -> MaterialTheme.colorScheme.tertiaryContainer
                                            else -> MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                                        }
                                        val fgColor = when {
                                            isByteSelected -> MaterialTheme.colorScheme.onPrimary
                                            isMatch -> MaterialTheme.colorScheme.onTertiaryContainer
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                        Text(
                                            text = String.format(Locale.US, "%02X", byteVal.toInt() and 0xFF),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = fgColor,
                                            modifier = Modifier
                                                .background(bgColor, RoundedCornerShape(3.dp))
                                                .clickable { viewModel.selectByteOffset(absOffset) }
                                                .padding(
                                                    start = if (byteIdx == 8) 4.dp else 1.dp,
                                                    end = 1.dp,
                                                    top = 4.dp,
                                                    bottom = 4.dp
                                                )
                                        )
                                    }
                                    if (row.bytes.size < 16) {
                                        for (padIdx in row.bytes.size until 16) {
                                            Text(
                                                text = "  ",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                modifier = Modifier.padding(
                                                    start = if (padIdx == 8) 4.dp else 1.dp,
                                                    end = 1.dp
                                                )
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = row.ascii.padEnd(16, ' '),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Selected Byte Inspector Panel
                    state.selectedInterpretation?.let { interp ->
                        HorizontalDivider()
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.hex_byte_summary,
                                        HexPagedReader.formatOffsetHex(interp.offset, state.fileLengthBytes),
                                        interp.offset,
                                        interp.hexByte,
                                        interp.binaryBits,
                                        interp.asciiChar.toString()
                                    ),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.hex_val_int8, interp.int8, interp.uint8),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                    )
                                    interp.int16Le?.let {
                                        Text(
                                            text = stringResource(R.string.hex_val_int16, it, interp.int16Be ?: 0),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                        )
                                    }
                                    interp.int32Le?.let {
                                        Text(
                                            text = stringResource(R.string.hex_val_int32, it, interp.int32Be ?: 0),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                        )
                                    }
                                    interp.int64Le?.let {
                                        Text(
                                            text = stringResource(R.string.hex_val_int64, it),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                        )
                                    }
                                    interp.float32Le?.let {
                                        Text(
                                            text = stringResource(R.string.hex_val_float32, it),
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }

    if (showJumpDialog) {
        var offsetText by remember { mutableStateOf("0x") }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            title = { Text(stringResource(R.string.hex_jump_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.hex_jump_dialog_hint, (state.fileLengthBytes - 1).coerceAtLeast(0L)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = offsetText,
                        onValueChange = { offsetText = it },
                        label = { Text(stringResource(R.string.hex_jump_field_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.jumpToOffsetInput(offsetText)
                        showJumpDialog = false
                    },
                    enabled = offsetText.isNotBlank()
                ) {
                    Text(stringResource(R.string.hex_jump_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
