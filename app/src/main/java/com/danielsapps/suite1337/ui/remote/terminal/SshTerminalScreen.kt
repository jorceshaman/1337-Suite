package com.danielsapps.suite1337.ui.remote.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.ssh.TerminalBackendKind
import com.danielsapps.suite1337.core.remote.ssh.TerminalColor
import com.danielsapps.suite1337.core.remote.ssh.TerminalScreenSnapshot
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SshTerminalScreen(
    viewModel: SshTerminalViewModel,
    onRequestPrivacyUnlock: (reason: String, onGranted: () -> Unit) -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val lanGate = rememberLocalNetworkPermissionGate()

    var inputText by remember { mutableStateOf("") }
    var showKeysSheet by remember { mutableStateOf(false) }
    var showMacrosSheet by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onLifecycleStop()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onLifecycleStop()
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatus()
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        viewModel.showStatus(UiText.StringResource(R.string.terminal_copied_notice))
    }

    fun pasteFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (text.isNotEmpty()) {
            if (state.isConnected) viewModel.sendRawPaste(text) else inputText += text
        }
    }

    val activeSsh = viewModel.activeSshProfile()
    val subtitle = if (state.isConnected) {
        stringResource(R.string.terminal_subtitle_connected, state.activeLabel, state.snapshot.cols, state.snapshot.rows)
    } else {
        stringResource(R.string.terminal_subtitle_disconnected)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.terminal_screen_title),
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showKeysSheet = true }) {
                        Icon(Icons.Rounded.Key, contentDescription = stringResource(R.string.terminal_keys_btn))
                    }
                    IconButton(onClick = { showMacrosSheet = true }) {
                        Icon(Icons.Rounded.Code, contentDescription = stringResource(R.string.terminal_macros_btn))
                    }
                    Box {
                        IconButton(onClick = { showOverflow = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.explorer_scr_more_options_cd))
                        }
                        DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.terminal_copy_all)) },
                                leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                onClick = { showOverflow = false; copyToClipboard("terminal", viewModel.getVisibleText()) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.terminal_paste)) },
                                leadingIcon = { Icon(Icons.Rounded.ContentPaste, contentDescription = null) },
                                onClick = { showOverflow = false; pasteFromClipboard() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.terminal_clear)) },
                                leadingIcon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null) },
                                onClick = { showOverflow = false; viewModel.clearScreen() }
                            )
                            if (activeSsh?.config?.hasWolMacAddress == true) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.wol_action_wake_server)) },
                                    leadingIcon = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null) },
                                    onClick = {
                                        showOverflow = false
                                        lanGate.runOrRequest { viewModel.wakeActiveProfile() }
                                    }
                                )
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
                .imePadding()
                .navigationBarsPadding()
        ) {
            // Host / shell selector bar
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = state.backendKind == TerminalBackendKind.LOCAL_SANDBOX_SH,
                    onClick = { viewModel.selectBackend(TerminalBackendKind.LOCAL_SANDBOX_SH) },
                    label = { Text(stringResource(R.string.terminal_backend_local_sh), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
                if (state.rootAvailable) {
                    FilterChip(
                        selected = state.backendKind == TerminalBackendKind.ROOT_SU_SHELL,
                        onClick = { viewModel.selectBackend(TerminalBackendKind.ROOT_SU_SHELL) },
                        label = { Text(stringResource(R.string.terminal_backend_root), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
                state.sshProfiles.forEach { p ->
                    FilterChip(
                        selected = state.backendKind == TerminalBackendKind.SSH_PROFILE && state.selectedProfileKey == p.profileKey,
                        onClick = { viewModel.selectBackend(TerminalBackendKind.SSH_PROFILE, p.profileKey) },
                        label = { Text(p.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
                if (state.isConnected) {
                    OutlinedButton(onClick = viewModel::disconnect, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.terminal_disconnect_btn))
                    }
                } else {
                    Button(
                        onClick = {
                            if (state.backendKind == TerminalBackendKind.SSH_PROFILE) {
                                lanGate.runOrRequest { viewModel.connect() }
                            } else {
                                viewModel.connect()
                            }
                        },
                        enabled = !state.isConnecting,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.terminal_connect_btn))
                    }
                }
                StatusBadgeChip(stringResource(R.string.terminal_font_size_label, state.fontSizeSp.toInt()))
            }

            // LTR-pinned VT100 / xterm-256color viewport with pinch-zoom font size & selection copy
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color(TerminalColor.DEFAULT_BG_ARGB))
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                if (zoom != 1f) viewModel.adjustFontSize(zoom)
                                if (kotlin.math.abs(pan.y) > 12f) {
                                    viewModel.scrollLines(if (pan.y > 0f) 1 else -1)
                                }
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    val approxCharWidthDp = state.fontSizeSp * 0.62f
                    val approxLineHeightDp = state.fontSizeSp * 1.32f
                    val cols = (maxWidth.value / approxCharWidthDp).toInt().coerceIn(24, 200)
                    val rows = (maxHeight.value / approxLineHeightDp).toInt().coerceIn(8, 80)
                    LaunchedEffect(cols, rows) {
                        viewModel.resizeGrid(cols, rows)
                    }
                    val rendered = remember(state.snapshot) { renderSnapshotAnnotated(state.snapshot) }
                    SelectionContainer {
                        Text(
                            text = rendered,
                            fontFamily = FontFamily.Monospace,
                            fontSize = state.fontSizeSp.sp,
                            lineHeight = (state.fontSizeSp * 1.25f).sp,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                        )
                    }
                }
            }

            TerminalExtraKeysBar(
                ctrlActive = state.ctrlActive,
                altActive = state.altActive,
                onToggleCtrl = viewModel::toggleCtrl,
                onToggleAlt = viewModel::toggleAlt,
                onExtraKey = viewModel::sendExtraKey
            )

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text(stringResource(R.string.terminal_input_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                viewModel.sendLine(inputText)
                                inputText = ""
                            }
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            viewModel.sendLine(inputText)
                            inputText = ""
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = stringResource(R.string.terminal_send_cd))
                    }
                }
            }
        }
    }

    if (showKeysSheet) {
        SshKeygenSheet(
            keys = state.storedKeys,
            activeSshProfileLabel = activeSsh?.label,
            onGenerateKey = viewModel::generateKey,
            onCopyPublicKey = { meta -> copyToClipboard("ssh_pub", meta.publicKeyOpenSsh) },
            onApplyToActiveProfile = viewModel::applyKeyToActiveProfile,
            onPushToAuthorizedKeys = { meta -> lanGate.runOrRequest { viewModel.pushPublicKeyToActiveProfile(meta) } },
            onDeleteKey = viewModel::deleteKey,
            onDismiss = { showKeysSheet = false }
        )
    }

    if (showMacrosSheet) {
        SshMacrosSheet(
            macros = state.macros,
            sshProfiles = state.sshProfiles,
            defaultProfileKey = state.selectedProfileKey,
            onSaveMacro = viewModel::saveMacro,
            onDeleteMacro = viewModel::deleteMacro,
            onRunMacro = { macro ->
                showMacrosSheet = false
                if (macro.requireBiometricConfirm) {
                    onRequestPrivacyUnlock(resources.getString(R.string.terminal_macros_unlock_reason, macro.name)) {
                        lanGate.runOrRequest { viewModel.runMacro(macro) }
                    }
                } else {
                    lanGate.runOrRequest { viewModel.runMacro(macro) }
                }
            },
            onDismiss = { showMacrosSheet = false }
        )
    }

    state.macroOutput?.let { out ->
        SshMacroOutputSheet(
            macroName = out.macroName,
            isRunning = out.isRunning,
            stdoutText = out.stdoutText,
            stderrText = out.stderrText,
            exitCode = out.exitCode,
            durationMs = out.durationMs,
            onStop = viewModel::cancelRunningMacro,
            onCopy = { text -> copyToClipboard("macro_output", text) },
            onDismiss = viewModel::dismissMacroOutput
        )
    }
}

private fun renderSnapshotAnnotated(snapshot: TerminalScreenSnapshot): AnnotatedString = buildAnnotatedString {
    val lines = snapshot.lines
    for (r in lines.indices) {
        val row = lines[r]
        var end = row.size
        if (r != snapshot.cursorRow) {
            while (end > 0 && row[end - 1].char == ' ' && row[end - 1].style.bg == TerminalColor.Default && !row[end - 1].style.isInverse) {
                end--
            }
        }
        val renderCols = if (r == snapshot.cursorRow) maxOf(end, (snapshot.cursorCol + 1).coerceAtMost(row.size)) else end
        for (c in 0 until renderCols) {
            val cell = row[c]
            val isCursor = snapshot.cursorVisible && r == snapshot.cursorRow && c == snapshot.cursorCol
            val inv = cell.style.isInverse xor isCursor
            val fgArgb = if (inv) cell.style.bg.toArgb(false) else cell.style.fg.toArgb(true)
            val bgArgb = if (inv) cell.style.fg.toArgb(true) else cell.style.bg.toArgb(false)
            val deco = when {
                cell.style.isUnderline && cell.style.isStrikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                cell.style.isUnderline -> TextDecoration.Underline
                cell.style.isStrikethrough -> TextDecoration.LineThrough
                else -> TextDecoration.None
            }
            pushStyle(
                SpanStyle(
                    color = Color(fgArgb),
                    background = Color(bgArgb),
                    fontWeight = if (cell.style.isBold) FontWeight.Bold else FontWeight.Normal,
                    fontStyle = if (cell.style.isItalic) FontStyle.Italic else FontStyle.Normal,
                    textDecoration = deco
                )
            )
            append(cell.char)
            pop()
        }
        if (r < lines.lastIndex) append('\n')
    }
}
