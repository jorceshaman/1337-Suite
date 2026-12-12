package com.danielsapps.suite1337.ui.settings.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@get:StringRes
val ThumbHashScopeMode.labelRes: Int
    get() = when (this) {
        ThumbHashScopeMode.ALL_READABLE_FILES -> R.string.thumb_hash_scope_all_readable
        ThumbHashScopeMode.THUMBNAILED_MEDIA_ONLY -> R.string.thumb_hash_scope_media_only
    }

@get:StringRes
val ThumbHashFullReadThreshold.labelRes: Int
    get() = when (this) {
        ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE ->
            R.string.thumb_hash_threshold_smart_tiered
        ThumbHashFullReadThreshold.SAMPLE_FIRST_192KB ->
            R.string.thumb_hash_threshold_sample_first
        ThumbHashFullReadThreshold.UP_TO_1MB -> R.string.thumb_hash_threshold_1mb
        ThumbHashFullReadThreshold.UP_TO_4MB -> R.string.thumb_hash_threshold_4mb
        ThumbHashFullReadThreshold.UP_TO_16MB -> R.string.thumb_hash_threshold_16mb
        ThumbHashFullReadThreshold.UP_TO_64MB -> R.string.thumb_hash_threshold_64mb
        ThumbHashFullReadThreshold.ALWAYS_FULL_SHA256 -> R.string.thumb_hash_threshold_always_full
    }

@Composable
fun ThumbHashSettingsControls(
    enabled: Boolean,
    scopeMode: ThumbHashScopeMode,
    fullReadThreshold: ThumbHashFullReadThreshold,
    onSetEnabled: (Boolean) -> Unit,
    onSetScopeMode: (ThumbHashScopeMode) -> Unit,
    onSetFullReadThreshold: (ThumbHashFullReadThreshold) -> Unit,
    switchEnabled: Boolean = true,
) {
    val scopeLabels = ThumbHashScopeMode.entries.associateWith { stringResource(it.labelRes) }
    val thresholdLabels = ThumbHashFullReadThreshold.entries.associateWith { stringResource(it.labelRes) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = stringResource(R.string.thumb_hash_toggle_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(R.string.thumb_hash_toggle_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SuiteSwitch(
                checked = enabled,
                enabled = switchEnabled,
                onCheckedChange = onSetEnabled,
            )
        }
        if (enabled && switchEnabled) {
            SettingsDropdownRow(
                title = stringResource(R.string.thumb_hash_scope_title),
                subtitle = stringResource(R.string.thumb_hash_scope_sub),
                options = ThumbHashScopeMode.entries,
                selectedOption = scopeMode,
                optionLabel = { scopeLabels[it] ?: it.name },
                onOptionSelected = onSetScopeMode,
            )
            SettingsDropdownRow(
                title = stringResource(R.string.thumb_hash_threshold_title),
                subtitle = stringResource(R.string.thumb_hash_threshold_sub),
                options = ThumbHashFullReadThreshold.entries,
                selectedOption = fullReadThreshold,
                optionLabel = { thresholdLabels[it] ?: it.name },
                onOptionSelected = onSetFullReadThreshold,
            )
        }
    }
}
