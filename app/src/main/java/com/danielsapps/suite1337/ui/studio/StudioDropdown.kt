package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * One entry of a [StudioDropdown]. [enabled] = false renders the option greyed out with its
 * [note] (the inline `ContainerCodecCompatibilityGuard` flag, e.g. "Incompatible with MP4").
 */
data class StudioOption<T>(
    val value: T,
    val label: String,
    val enabled: Boolean = true,
    val note: String? = null
)

/**
 * Material 3 `ExposedDropdownMenuBox` used for every discrete Studio selector. The first option is
 * always the **Original (<probed spec>)** entry. Min height 48 dp; text wraps (no fixed heights) so
 * labels survive 200% font scaling.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> StudioDropdown(
    label: String,
    options: List<StudioOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.value == selected } ?: options.firstOrNull()

    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = current?.label.orEmpty(),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            supportingText = supportingText?.let { text -> { Text(text) } },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            minLines = 1,
            maxLines = 3,
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (option.note != null) "${option.label} — ${option.note}" else option.label,
                            color = if (option.enabled) Color.Unspecified else MaterialTheme.colorScheme.outline
                        )
                    },
                    enabled = option.enabled,
                    onClick = {
                        expanded = false
                        onSelect(option.value)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}
