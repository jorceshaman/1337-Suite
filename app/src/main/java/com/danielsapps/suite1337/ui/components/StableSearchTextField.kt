package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Pure-Kotlin synchronous search input state holder used by [StableSearchTextField] and JVM unit
 * tests to guarantee rapid typing (`"a"` -> `"ap"` -> `"apk"` -> `"apk 2026"`) is never truncated,
 * overwritten, or cursor-reset by delayed asynchronous search emissions.
 */
class SearchQueryInputController(initialQuery: String = "") {
    private var didApplyInitialQuery: Boolean = false

    var text: String = ""
        private set

    var selectionStart: Int = 0
        private set

    var selectionEnd: Int = 0
        private set

    init {
        applyInitialQueryOnce(initialQuery)
    }

    fun applyInitialQueryOnce(initialQuery: String) {
        if (didApplyInitialQuery) return
        didApplyInitialQuery = true
        text = initialQuery
        selectionStart = initialQuery.length
        selectionEnd = initialQuery.length
    }

    fun onUserEdit(newText: String, newSelectionStart: Int = newText.length, newSelectionEnd: Int = newText.length) {
        text = newText
        selectionStart = newSelectionStart.coerceIn(0, newText.length)
        selectionEnd = newSelectionEnd.coerceIn(0, newText.length)
    }

    /** Explicitly ignores stale async query snapshots from ViewModels / StateFlows. */
    @Suppress("UNUSED_PARAMETER")
    fun onAsyncResultEmitted(emittedQuery: String) {
        // Intentionally no-op: user keystrokes own the active edit buffer.
    }

    fun clear() {
        text = ""
        selectionStart = 0
        selectionEnd = 0
    }
}

/**
 * Stable single-node search input driven strictly by synchronous main-thread [TextFieldValue]
 * state so background Room / MediaStore / filesystem / AI-tag queries can never truncate typing or
 * reset cursor selection.
 *
 * Callers should mount this composable **outside** any conditional `if (query.isEmpty())` or lazy
 * list branches so Compose keeps the exact same node mounted across empty, loading, and results.
 */
@Composable
fun StableSearchTextField(
    initialQuery: String = "",
    onQueryChanged: (String) -> Unit,
    placeholderText: String,
    modifier: Modifier = Modifier,
    clearSignal: Int = 0,
    autoFocusIfEmpty: Boolean = false,
    shape: Shape = RoundedCornerShape(14.dp),
    trailingContent: (@Composable (() -> Unit))? = null,
    onClearClicked: (() -> Unit)? = null,
    onFocusGained: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null
) {
    var didApplyInitial by rememberSaveable { mutableStateOf(false) }
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val seed = if (!didApplyInitial) initialQuery else ""
        mutableStateOf(
            TextFieldValue(
                text = seed,
                selection = TextRange(seed.length)
            )
        )
    }
    var lastHandledClearSignal by rememberSaveable { mutableStateOf(clearSignal) }
    var isAttached by rememberSaveable { mutableStateOf(false) }
    var didAutoFocus by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!didApplyInitial) {
            didApplyInitial = true
            if (textFieldValue.text.isEmpty() && initialQuery.isNotEmpty()) {
                textFieldValue = TextFieldValue(
                    text = initialQuery,
                    selection = TextRange(initialQuery.length)
                )
            }
        }
    }

    LaunchedEffect(clearSignal) {
        if (clearSignal != lastHandledClearSignal) {
            lastHandledClearSignal = clearSignal
            if (textFieldValue.text.isNotEmpty()) {
                textFieldValue = TextFieldValue(text = "", selection = TextRange.Zero)
            }
            onQueryChanged("")
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { textFieldValue.text }
            .distinctUntilChanged()
            .collect { latest ->
                onQueryChanged(latest)
            }
    }

    if (autoFocusIfEmpty && focusRequester != null) {
        LaunchedEffect(isAttached) {
            if (isAttached && !didAutoFocus && textFieldValue.text.isEmpty()) {
                didAutoFocus = true
                runCatching { focusRequester.requestFocus() }
            }
        }
    }

    OutlinedTextField(
        value = textFieldValue,
        onValueChange = { next ->
            textFieldValue = next
            onFocusGained?.invoke()
            onQueryChanged(next.text)
        },
        placeholder = { Text(placeholderText) },
        leadingIcon = {
            Icon(Icons.Default.Search, contentDescription = null)
        },
        trailingIcon = {
            when {
                trailingContent != null -> trailingContent()
                textFieldValue.text.isNotEmpty() -> {
                    IconButton(
                        onClick = {
                            textFieldValue = TextFieldValue(text = "", selection = TextRange.Zero)
                            onQueryChanged("")
                            onClearClicked?.invoke()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.common_clear_search)
                        )
                    }
                }
            }
        },
        singleLine = true,
        shape = shape,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .let { base ->
                if (focusRequester != null) base.focusRequester(focusRequester) else base
            }
            .onGloballyPositioned { isAttached = true }
    )
}
