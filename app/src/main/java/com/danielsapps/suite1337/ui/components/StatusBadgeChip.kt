package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Read-only "this is on / this applies" badge. Replaces a selected filter chip with an empty click handler,
 * which TalkBack announces as a toggleable button ("double-tap to toggle") even though nothing happens.
 *
 * Built on [StatusChip], so it exposes no click, role or toggle semantics and draws no ripple. It uses the
 * selected-chip tonal colours so the visual language matches the old chips, grows with the font scale
 * (`heightIn(min = 32.dp)`), and wraps up to [maxLines] lines before ellipsizing.
 */
@Composable
fun StatusBadgeChip(
    text: String,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    maxLines: Int = StatusBadgeChipDefaults.MAX_LINES
) {
    StatusChip(
        modifier = modifier.heightIn(min = 32.dp),
        leadingIcon = leadingIcon,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
        iconColor = MaterialTheme.colorScheme.onSecondaryContainer,
        borderColor = MaterialTheme.colorScheme.secondaryContainer,
        label = {
            Text(
                text = text,
                maxLines = maxLines.coerceAtLeast(1),
                overflow = TextOverflow.Ellipsis
            )
        }
    )
}

object StatusBadgeChipDefaults {
    const val MAX_LINES = 3
}
