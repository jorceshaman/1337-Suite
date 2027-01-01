package com.danielsapps.suite1337.ui.system.openwith

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.openwith.VerifiedAppLinkEntry
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VerifiedLinksManagerSection(
    entries: List<VerifiedAppLinkEntry>,
    filter: VerifiedLinksFilter,
    backend: PrivilegedControlBackend,
    isMutating: Boolean,
    onFilterChange: (VerifiedLinksFilter) -> Unit,
    onToggleAppLinks: (String, Boolean) -> Unit,
    onBatchSetAppLinks: (List<String>, Boolean) -> Unit,
    onOpenSystemLinkSettings: (String) -> Unit
) {
    var searchValue by remember { mutableStateOf(TextFieldValue("")) }
    var expandedPkg by remember { mutableStateOf<String?>(null) }
    var pendingBatchAllow by remember { mutableStateOf<Boolean?>(null) }

    val canToggleInline = backend != PrivilegedControlBackend.STOCK_UNPRIVILEGED
    val query = searchValue.text.trim().lowercase()

    val filtered = remember(entries, filter, query) {
        entries.filter { entry ->
            val filterMatch = when (filter) {
                VerifiedLinksFilter.ALL -> true
                VerifiedLinksFilter.HIJACKING -> entry.isLinkHandlingAllowed
                VerifiedLinksFilter.RELEASED -> !entry.isLinkHandlingAllowed
            }
            val queryMatch = query.isEmpty() ||
                entry.appLabel.lowercase().contains(query) ||
                entry.packageName.lowercase().contains(query) ||
                entry.domains.any { it.host.lowercase().contains(query) }
            filterMatch && queryMatch
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            OutlinedTextField(
                value = searchValue,
                onValueChange = { searchValue = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.smart_open_links_search_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (searchValue.text.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchValue = TextFieldValue("") }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.smart_open_links_clear_search_cd)
                            )
                        }
                    }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            )
        }

        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(
                    text = when (backend) {
                        PrivilegedControlBackend.ROOT -> stringResource(R.string.smart_open_links_backend_root)
                        PrivilegedControlBackend.SHIZUKU -> stringResource(R.string.smart_open_links_backend_shizuku)
                        PrivilegedControlBackend.STOCK_UNPRIVILEGED -> stringResource(R.string.smart_open_links_backend_stock)
                    }
                )
                FilterChip(
                    selected = filter == VerifiedLinksFilter.ALL,
                    onClick = { onFilterChange(VerifiedLinksFilter.ALL) },
                    label = { Text(stringResource(R.string.smart_open_links_filter_all)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = filter == VerifiedLinksFilter.HIJACKING,
                    onClick = { onFilterChange(VerifiedLinksFilter.HIJACKING) },
                    label = { Text(stringResource(R.string.smart_open_links_filter_hijacking)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = filter == VerifiedLinksFilter.RELEASED,
                    onClick = { onFilterChange(VerifiedLinksFilter.RELEASED) },
                    label = { Text(stringResource(R.string.smart_open_links_filter_released)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (!canToggleInline) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.smart_open_links_stock_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        } else if (filtered.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { pendingBatchAllow = false },
                        enabled = !isMutating,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.smart_open_links_batch_release),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { pendingBatchAllow = true },
                        enabled = !isMutating,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.smart_open_links_batch_restore),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.smart_open_links_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else {
            items(filtered, key = { it.packageName }) { entry ->
                val expanded = expandedPkg == entry.packageName
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { expandedPkg = if (expanded) null else entry.packageName },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (entry.icon != null) {
                                Image(
                                    bitmap = entry.icon.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(36.dp)
                                )
                            } else {
                                Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(36.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.appLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = entry.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (canToggleInline) {
                                SuiteSwitch(
                                    checked = entry.isLinkHandlingAllowed,
                                    enabled = !isMutating,
                                    onCheckedChange = { allowed -> onToggleAppLinks(entry.packageName, allowed) }
                                )
                            }
                            Icon(
                                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            StatusBadgeChip(
                                text = stringResource(
                                    if (entry.isLinkHandlingAllowed) R.string.smart_open_links_state_hijacking
                                    else R.string.smart_open_links_state_released
                                )
                            )
                            StatusBadgeChip(
                                text = pluralStringResource(
                                    R.plurals.smart_open_verified_domains_count,
                                    entry.domains.size,
                                    entry.domains.size
                                )
                            )
                        }

                        OutlinedButton(
                            onClick = { onOpenSystemLinkSettings(entry.packageName) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.smart_open_links_open_system_btn),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        AnimatedVisibility(visible = expanded) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    entry.domains.forEach { domain ->
                                        Text(
                                            text = domain.host,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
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

    pendingBatchAllow?.let { allow ->
        AlertDialog(
            onDismissRequest = { pendingBatchAllow = null },
            title = {
                Text(
                    stringResource(
                        if (allow) R.string.smart_open_links_batch_confirm_restore_title
                        else R.string.smart_open_links_batch_confirm_release_title
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (allow) R.string.smart_open_links_batch_confirm_restore_body
                        else R.string.smart_open_links_batch_confirm_release_body,
                        filtered.size
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targets = filtered.map { it.packageName }
                        pendingBatchAllow = null
                        onBatchSetAppLinks(targets, allow)
                    }
                ) {
                    Text(stringResource(R.string.smart_open_links_confirm_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBatchAllow = null }) {
                    Text(stringResource(R.string.smart_open_rule_cancel_btn))
                }
            }
        )
    }
}
