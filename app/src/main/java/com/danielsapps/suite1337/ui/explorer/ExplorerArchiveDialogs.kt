package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveConflictPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArchiveCreateDialog(
    sources: List<ArchiveSourceRef>,
    destinationSummary: String,
    onConfirm: (
        archiveFileName: String,
        format: ArchiveFormat,
        level: ArchiveCompressionLevel,
        password: CharArray?,
        splitSizeBytes: Long?
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val allowSingleStream = sources.size == 1 && !sources.first().isDirectory
    val availableFormats = remember(allowSingleStream) {
        ArchiveFormat.creatableFormats.filter { it.isContainer || allowSingleStream }
    }
    var selectedFormat by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var selectedLevel by remember { mutableStateOf(ArchiveCompressionLevel.NORMAL) }
    val defaultArchiveName = stringResource(R.string.archive_dlg_default_name)
    val defaultStem = remember(sources, defaultArchiveName) {
        if (sources.size == 1) {
            val raw = sources.first().name
            if (sources.first().isDirectory) raw else raw.substringBeforeLast('.').ifBlank { raw }
        } else {
            defaultArchiveName
        }
    }
    var stemText by remember(defaultStem) { mutableStateOf(defaultStem) }
    var passwordText by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var selectedSplitMb by remember { mutableStateOf<Int?>(null) }

    val fullArchiveName = remember(stemText, selectedFormat, defaultArchiveName) {
        val clean = stemText.trim().ifBlank { defaultArchiveName }
        val ext = selectedFormat.primaryExtension
        if (clean.endsWith(".$ext", ignoreCase = true)) clean else "$clean.$ext"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(pluralStringResource(R.plurals.archive_dlg_compress_title, sources.size, sources.size))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.archive_dlg_dest, destinationSummary),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = stemText,
                    onValueChange = { stemText = it },
                    label = { Text(stringResource(R.string.archive_dlg_name_label)) },
                    supportingText = { Text(stringResource(R.string.archive_dlg_output_hint, fullArchiveName)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = stringResource(R.string.archive_dlg_format),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableFormats.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = {
                                selectedFormat = fmt
                                if (!fmt.supportsEncryption) passwordText = ""
                                if (!fmt.supportsSplitVolumes) selectedSplitMb = null
                            },
                            label = { Text(stringResource(fmt.labelRes)) }
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.archive_dlg_compression),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ArchiveCompressionLevel.entries.forEach { lvl ->
                        FilterChip(
                            selected = selectedLevel == lvl,
                            onClick = { selectedLevel = lvl },
                            label = { Text(stringResource(lvl.labelRes)) }
                        )
                    }
                }

                if (selectedFormat.supportsEncryption) {
                    OutlinedTextField(
                        value = passwordText,
                        onValueChange = { passwordText = it },
                        label = { Text(stringResource(R.string.archive_dlg_password_optional)) },
                        leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(R.string.common_toggle_password_visibility)
                                )
                            }
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (selectedFormat.supportsSplitVolumes) {
                    Text(
                        text = stringResource(R.string.archive_dlg_split_heading),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf<Int?>(null, 10, 25, 100, 500).forEach { mb ->
                            val chipLabel = if (mb == null) {
                                stringResource(R.string.archive_dlg_split_single)
                            } else {
                                stringResource(R.string.archive_dlg_split_mb, mb)
                            }
                            FilterChip(
                                selected = selectedSplitMb == mb,
                                onClick = { selectedSplitMb = mb },
                                label = { Text(chipLabel) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val pwdChars = passwordText.takeIf { it.isNotEmpty() }?.toCharArray()
                    passwordText = ""
                    val splitBytes = selectedSplitMb?.let { it.toLong() * 1024L * 1024L }
                    try {
                        onConfirm(fullArchiveName, selectedFormat, selectedLevel, pwdChars, splitBytes)
                    } finally {
                        pwdChars?.fill('\u0000')
                    }
                },
                enabled = stemText.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.archive_dlg_btn_compress))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArchiveExtractDialog(
    archiveName: String,
    destinationSummary: String,
    selectedEntryCount: Int?,
    defaultIntoSubfolder: Boolean = true,
    onConfirm: (
        extractIntoSubfolder: Boolean,
        conflictPolicy: ArchiveConflictPolicy,
        password: CharArray?
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var intoSubfolder by remember(archiveName, defaultIntoSubfolder) { mutableStateOf(defaultIntoSubfolder) }
    var conflictPolicy by remember { mutableStateOf(ArchiveConflictPolicy.KEEP_BOTH) }
    var passwordText by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val defaultExtracted = stringResource(R.string.archive_dlg_default_extracted)
    val subfolderHint = remember(archiveName, defaultExtracted) {
        ArchiveFormatDetector.stripArchiveExtension(archiveName).ifBlank { defaultExtracted }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (selectedEntryCount != null && selectedEntryCount > 0) {
                    pluralStringResource(R.plurals.archive_dlg_extract_selected_title, selectedEntryCount, selectedEntryCount)
                } else {
                    stringResource(R.string.archive_dlg_extract_named_title, archiveName)
                }
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.archive_dlg_dest, destinationSummary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = intoSubfolder,
                        onCheckedChange = { intoSubfolder = it }
                    )
                    Text(
                        text = stringResource(R.string.archive_dlg_into_subfolder, subfolderHint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = stringResource(R.string.archive_dlg_conflict_heading),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ArchiveConflictPolicy.entries.forEach { policy ->
                        FilterChip(
                            selected = conflictPolicy == policy,
                            onClick = { conflictPolicy = policy },
                            label = { Text(stringResource(policy.labelRes)) }
                        )
                    }
                }

                OutlinedTextField(
                    value = passwordText,
                    onValueChange = { passwordText = it },
                    label = { Text(stringResource(R.string.archive_dlg_password_if_encrypted)) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.common_toggle_password_visibility)
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val pwd = passwordText.takeIf { it.isNotEmpty() }?.toCharArray()
                    passwordText = ""
                    try {
                        onConfirm(intoSubfolder, conflictPolicy, pwd)
                    } finally {
                        pwd?.fill('\u0000')
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.archive_dlg_btn_extract))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
fun ArchivePasswordDialog(
    archiveName: String,
    wrongPassword: Boolean,
    onSubmit: (CharArray) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember(archiveName, wrongPassword) { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.archive_dlg_encrypted_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (wrongPassword) {
                        stringResource(R.string.archive_dlg_pwd_wrong, archiveName)
                    } else {
                        stringResource(R.string.archive_dlg_pwd_prompt, archiveName)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (wrongPassword) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.archive_dlg_pwd_label)) },
                    leadingIcon = { Icon(Icons.Rounded.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.common_toggle_password_visibility)
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chars = password.toCharArray()
                    password = ""
                    try {
                        onSubmit(chars)
                    } finally {
                        chars.fill('\u0000')
                    }
                },
                enabled = password.isNotEmpty()
            ) {
                Text(stringResource(R.string.archive_dlg_btn_unlock))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
