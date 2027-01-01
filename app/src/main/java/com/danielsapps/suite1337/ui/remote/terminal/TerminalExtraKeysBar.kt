package com.danielsapps.suite1337.ui.remote.terminal

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.ssh.TerminalExtraKey

/**
 * Termux-style scrollable extra-keys row pinned to `LayoutDirection.Ltr`:
 * `ESC`, `TAB`, sticky `CTRL`, sticky `ALT`, `/`, `-`, `|`, `~`, `↑↓←→`, `HOME`, `END`, `PGUP`, `PGDN`.
 */
@Composable
fun TerminalExtraKeysBar(
    ctrlActive: Boolean,
    altActive: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onExtraKey: (TerminalExtraKey) -> Unit,
    modifier: Modifier = Modifier
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExtraKeyButton(stringResource(R.string.terminal_extra_esc)) { onExtraKey(TerminalExtraKey.ESC) }
                ExtraKeyButton(stringResource(R.string.terminal_extra_tab)) { onExtraKey(TerminalExtraKey.TAB) }
                ExtraKeyButton(
                    label = stringResource(R.string.terminal_extra_ctrl),
                    active = ctrlActive,
                    onClick = onToggleCtrl
                )
                ExtraKeyButton(
                    label = stringResource(R.string.terminal_extra_alt),
                    active = altActive,
                    onClick = onToggleAlt
                )
                ExtraKeyButton("/") { onExtraKey(TerminalExtraKey.SLASH) }
                ExtraKeyButton("-") { onExtraKey(TerminalExtraKey.DASH) }
                ExtraKeyButton("|") { onExtraKey(TerminalExtraKey.PIPE) }
                ExtraKeyButton("~") { onExtraKey(TerminalExtraKey.TILDE) }
                ExtraKeyButton("↑") { onExtraKey(TerminalExtraKey.UP) }
                ExtraKeyButton("↓") { onExtraKey(TerminalExtraKey.DOWN) }
                ExtraKeyButton("←") { onExtraKey(TerminalExtraKey.LEFT) }
                ExtraKeyButton("→") { onExtraKey(TerminalExtraKey.RIGHT) }
                ExtraKeyButton(stringResource(R.string.terminal_extra_home)) { onExtraKey(TerminalExtraKey.HOME) }
                ExtraKeyButton(stringResource(R.string.terminal_extra_end)) { onExtraKey(TerminalExtraKey.END) }
                ExtraKeyButton(stringResource(R.string.terminal_extra_pgup)) { onExtraKey(TerminalExtraKey.PAGE_UP) }
                ExtraKeyButton(stringResource(R.string.terminal_extra_pgdn)) { onExtraKey(TerminalExtraKey.PAGE_DOWN) }
            }
        }
    }
}

@Composable
private fun ExtraKeyButton(
    label: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val bg = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLowest
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        )
    }
}
