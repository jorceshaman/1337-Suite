package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.pdf.PdfEncryptionCipher
import com.danielsapps.suite1337.core.documents.pdf.PdfFormFieldKind
import com.danielsapps.suite1337.core.documents.pdf.PdfOutlineNode
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

enum class PdfProTab {
    FORMS,
    OUTLINE,
    SECURITY,
    IMAGES,
    SIGNATURES,
    PDFA
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfProToolsSheet(
    state: PdfViewerUiState,
    initialTab: PdfProTab = PdfProTab.FORMS,
    onLoadFormFields: () -> Unit,
    onSaveFilledForm: (textValues: Map<String, String>, checkValues: Map<String, Boolean>, flatten: Boolean, outputName: String) -> Unit,
    onSaveOutline: (nodes: List<PdfOutlineNode>, outputName: String) -> Unit,
    onSaveEncrypted: (userPassword: CharArray, ownerPassword: CharArray?, cipher: PdfEncryptionCipher, outputName: String) -> Unit,
    onUnlockPdf: (currentPassword: CharArray, outputName: String) -> Unit = { p, _ -> p.fill('\u0000') },
    onExtractImages: () -> Unit,
    onVerifySignatures: () -> Unit,
    onOpenWetInkSigner: () -> Unit = {},
    onSignWithPkcs12: (pkcs12Uri: Uri, keystorePassword: CharArray, reason: String, location: String, outputName: String) -> Unit,
    onExportPdfA2b: (title: String, author: String, outputName: String) -> Unit,
    onOpenExported: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    val baseStem = remember(state.displayName) {
        state.displayName.substringBeforeLast('.').ifBlank { "document" }
    }
    var outputName by remember(baseStem) { mutableStateOf("${baseStem}_pro") }

    val draftTextValues = remember(state.acroFormFields) {
        mutableStateOf(state.acroFormFields.associate { it.name to it.textValue })
    }
    val draftCheckValues = remember(state.acroFormFields) {
        mutableStateOf(state.acroFormFields.associate { it.name to it.checked })
    }

    val draftOutline = remember(state.outline) {
        mutableStateListOf<PdfOutlineNode>().apply {
            fun flatten(nodes: List<PdfOutlineNode>) {
                for (n in nodes) {
                    add(n.copy(children = emptyList()))
                    if (n.children.isNotEmpty()) flatten(n.children)
                }
            }
            flatten(state.outline)
        }
    }
    var newBookmarkTitle by remember { mutableStateOf("") }
    var newBookmarkPage by remember(state.currentPageIndex) { mutableStateOf((state.currentPageIndex + 1).toString()) }

    var cipher by remember { mutableStateOf(PdfEncryptionCipher.AES_256) }
    var userPwdDraft by remember { mutableStateOf("") }
    var ownerPwdDraft by remember { mutableStateOf("") }
    var unlockPwdDraft by remember { mutableStateOf("") }
    var flattenFormOnSave by remember { mutableStateOf(false) }
    var secError by remember { mutableStateOf<String?>(null) }

    var pickedP12Uri by remember { mutableStateOf<Uri?>(null) }
    var p12PwdDraft by remember { mutableStateOf("") }
    var sigReasonDraft by remember { mutableStateOf("Approved in 1337 Suite") }
    var sigLocationDraft by remember { mutableStateOf("") }

    var pdfaTitle by remember(baseStem) { mutableStateOf(baseStem) }
    var pdfaAuthor by remember { mutableStateOf("1337 Suite") }

    val p12Picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pickedP12Uri = uri
    }

    LaunchedEffect(selectedTab) {
        when (selectedTab) {
            PdfProTab.FORMS -> if (state.acroFormFields.isEmpty()) onLoadFormFields()
            PdfProTab.SIGNATURES -> if (state.signatureVerifications.isEmpty()) onVerifySignatures()
            else -> Unit
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.pdf_pro_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.pdf_viewer_action_close))
                }
            }

            ScrollableTabRow(
                selectedTabIndex = PdfProTab.entries.indexOf(selectedTab).coerceAtLeast(0),
                edgePadding = 12.dp
            ) {
                PdfProTab.entries.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = {
                            Text(
                                text = stringResource(
                                    when (tab) {
                                        PdfProTab.FORMS -> R.string.pdf_pro_tab_forms
                                        PdfProTab.OUTLINE -> R.string.pdf_pro_tab_outline
                                        PdfProTab.SECURITY -> R.string.pdf_pro_tab_security
                                        PdfProTab.IMAGES -> R.string.pdf_pro_tab_images
                                        PdfProTab.SIGNATURES -> R.string.pdf_pro_tab_signatures
                                        PdfProTab.PDFA -> R.string.pdf_pro_tab_pdfa
                                    }
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (state.isToolkitBusy) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.pdf_toolkit_status_working))
                }
            }

            state.lastExportedUri?.let { exportedUri ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = { onOpenExported(exportedUri) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.pdf_toolkit_status_open))
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (selectedTab) {
                    PdfProTab.FORMS -> {
                        OutlinedButton(
                            onClick = onLoadFormFields,
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_forms_load_btn))
                        }
                        if (state.acroFormFields.isEmpty()) {
                            Text(
                                text = stringResource(R.string.pdf_pro_forms_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.acroFormFields.forEach { field ->
                                val title = field.label.ifBlank { field.name }
                                when (field.kind) {
                                    PdfFormFieldKind.CHECKBOX -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = draftCheckValues.value[field.name] ?: field.checked,
                                                enabled = !field.isReadOnly,
                                                onCheckedChange = { v ->
                                                    draftCheckValues.value = draftCheckValues.value + (field.name to v)
                                                }
                                            )
                                            Text(
                                                text = if (field.isReadOnly) {
                                                    "$title (${stringResource(R.string.pdf_pro_forms_readonly)})"
                                                } else title,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    PdfFormFieldKind.SIGNATURE -> {
                                        Text(
                                            text = "$title (${field.kind.name})",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    else -> {
                                        if (field.options.size >= 3) {
                                            SettingsDropdownRow(
                                                title = title,
                                                options = field.options,
                                                selectedOption = (draftTextValues.value[field.name] ?: field.textValue)
                                                    .takeIf { it in field.options } ?: field.options.first(),
                                                optionLabel = { it },
                                                onOptionSelected = { opt ->
                                                    if (!field.isReadOnly) {
                                                        draftTextValues.value = draftTextValues.value + (field.name to opt)
                                                    }
                                                }
                                            )
                                        } else {
                                            OutlinedTextField(
                                                value = draftTextValues.value[field.name] ?: field.textValue,
                                                onValueChange = { v ->
                                                    draftTextValues.value = draftTextValues.value + (field.name to v)
                                                },
                                                label = { Text(title) },
                                                enabled = !field.isReadOnly,
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            if (field.options.isNotEmpty()) {
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    field.options.forEach { opt ->
                                                        FilterChip(
                                                            selected = (draftTextValues.value[field.name] ?: field.textValue) == opt,
                                                            onClick = {
                                                                if (!field.isReadOnly) {
                                                                    draftTextValues.value = draftTextValues.value + (field.name to opt)
                                                                }
                                                            },
                                                            label = { Text(opt, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                            modifier = Modifier.heightIn(min = 48.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(stringResource(R.string.pdf_pro_forms_flatten_label), modifier = Modifier.weight(1f))
                                SuiteSwitch(checked = flattenFormOnSave, onCheckedChange = { flattenFormOnSave = it })
                            }
                            OutlinedTextField(
                                value = outputName,
                                onValueChange = { outputName = it },
                                label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    onSaveFilledForm(
                                        draftTextValues.value,
                                        draftCheckValues.value,
                                        flattenFormOnSave,
                                        outputName.ifBlank { "${baseStem}_filled" }
                                    )
                                },
                                enabled = !state.isToolkitBusy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.pdf_pro_forms_save_btn))
                            }
                        }
                    }

                    PdfProTab.OUTLINE -> {
                        OutlinedTextField(
                            value = newBookmarkTitle,
                            onValueChange = { newBookmarkTitle = it },
                            label = { Text(stringResource(R.string.pdf_pro_outline_add_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = newBookmarkPage,
                                onValueChange = { newBookmarkPage = it.filter(Char::isDigit) },
                                label = { Text(stringResource(R.string.pdf_pro_outline_add_page, state.pageCount.coerceAtLeast(1))) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    val title = newBookmarkTitle.trim()
                                    val pg = (newBookmarkPage.toIntOrNull() ?: 1)
                                        .coerceIn(1, state.pageCount.coerceAtLeast(1)) - 1
                                    if (title.isNotEmpty()) {
                                        draftOutline += PdfOutlineNode(title = title, pageIndex = pg, depth = 0)
                                        newBookmarkTitle = ""
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.pdf_pro_outline_add_btn))
                            }
                        }
                        if (draftOutline.isEmpty()) {
                            Text(
                                text = stringResource(R.string.pdf_pro_outline_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            draftOutline.forEachIndexed { idx, node ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(node.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            text = stringResource(R.string.pdf_toolkit_page_label, node.pageIndex + 1),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { draftOutline.removeAt(idx) }) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.pdf_pro_outline_delete_cd)
                                        )
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onSaveOutline(draftOutline.toList(), outputName.ifBlank { "${baseStem}_outline" })
                            },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_outline_save_btn))
                        }
                    }

                    PdfProTab.SECURITY -> {
                        Text(
                            text = stringResource(R.string.pdf_pro_sec_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SettingsDropdownRow(
                            title = stringResource(R.string.pdf_pro_sec_cipher_label),
                            options = PdfEncryptionCipher.entries.toList(),
                            selectedOption = cipher,
                            optionLabel = { it.label },
                            onOptionSelected = { cipher = it }
                        )
                        OutlinedTextField(
                            value = userPwdDraft,
                            onValueChange = {
                                userPwdDraft = it
                                secError = null
                            },
                            label = { Text(stringResource(R.string.pdf_pro_sec_user_pwd)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = ownerPwdDraft,
                            onValueChange = { ownerPwdDraft = it },
                            label = { Text(stringResource(R.string.pdf_pro_sec_owner_pwd)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        val needPwdMsg = stringResource(R.string.pdf_pro_sec_need_pwd)
                        if (secError != null) {
                            Text(secError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                if (userPwdDraft.isEmpty()) {
                                    secError = needPwdMsg
                                } else {
                                    val userChars = userPwdDraft.toCharArray()
                                    val ownerChars = ownerPwdDraft.takeIf { it.isNotEmpty() }?.toCharArray()
                                    userPwdDraft = ""
                                    ownerPwdDraft = ""
                                    onSaveEncrypted(userChars, ownerChars, cipher, outputName.ifBlank { "${baseStem}_encrypted" })
                                }
                            },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_sec_save_btn))
                        }
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.pdf_pro_sec_unlock_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        OutlinedTextField(
                            value = unlockPwdDraft,
                            onValueChange = { unlockPwdDraft = it; secError = null },
                            label = { Text(stringResource(R.string.pdf_pro_sec_unlock_pwd)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        val needUnlockPwd = stringResource(R.string.pdf_pro_sec_unlock_need_pwd)
                        OutlinedButton(
                            onClick = {
                                if (unlockPwdDraft.isEmpty()) {
                                    secError = needUnlockPwd
                                } else {
                                    val chars = unlockPwdDraft.toCharArray()
                                    unlockPwdDraft = ""
                                    onUnlockPdf(chars, outputName.ifBlank { "${baseStem}_unlocked" })
                                }
                            },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_sec_unlock_btn))
                        }
                    }

                    PdfProTab.IMAGES -> {
                        Button(
                            onClick = onExtractImages,
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_images_extract_btn))
                        }
                        if (state.extractedImageCount != null) {
                            Text(
                                text = if (state.extractedImageCount == 0) {
                                    stringResource(R.string.pdf_pro_images_empty)
                                } else {
                                    stringResource(R.string.pdf_pro_images_status, state.extractedImageCount)
                                },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    PdfProTab.SIGNATURES -> {
                        OutlinedButton(
                            onClick = onVerifySignatures,
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_sig_verify_btn))
                        }
                        if (state.signatureVerifications.isEmpty()) {
                            Text(
                                text = stringResource(R.string.pdf_pro_sig_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            state.signatureVerifications.forEach { sig ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (sig.signatureValid) Icons.Rounded.VerifiedUser else Icons.Rounded.Warning,
                                            contentDescription = null,
                                            tint = if (sig.signatureValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = sig.signerName.ifBlank { sig.fieldName },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (sig.signatureValid) R.string.pdf_pro_sig_valid else R.string.pdf_pro_sig_invalid
                                                ),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (sig.coversWholeDocument) R.string.pdf_pro_sig_whole_doc else R.string.pdf_pro_sig_partial_doc
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = stringResource(
                                                    if (sig.chainVerified) R.string.pdf_pro_sig_chain_verified
                                                    else R.string.pdf_pro_sig_chain_unverified,
                                                    sig.certChainLength
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                        OutlinedButton(
                            onClick = onOpenWetInkSigner,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_sig_open_wet_ink_btn))
                        }
                        OutlinedButton(
                            onClick = {
                                markTransientLaunch()
                                p12Picker.launch(arrayOf("application/x-pkcs12", "application/octet-stream", "*/*"))
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = pickedP12Uri?.lastPathSegment?.substringAfterLast('/')
                                    ?: stringResource(R.string.pdf_pro_sig_pick_p12),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedTextField(
                            value = p12PwdDraft,
                            onValueChange = { p12PwdDraft = it },
                            label = { Text(stringResource(R.string.pdf_pro_sig_p12_pwd)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = sigReasonDraft,
                            onValueChange = { sigReasonDraft = it },
                            label = { Text(stringResource(R.string.pdf_pro_sig_reason)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = sigLocationDraft,
                            onValueChange = { sigLocationDraft = it },
                            label = { Text(stringResource(R.string.pdf_pro_sig_location)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                val uri = pickedP12Uri ?: return@Button
                                val pwdChars = p12PwdDraft.toCharArray()
                                p12PwdDraft = ""
                                onSignWithPkcs12(
                                    uri,
                                    pwdChars,
                                    sigReasonDraft.trim(),
                                    sigLocationDraft.trim(),
                                    outputName.ifBlank { "${baseStem}_signed" }
                                )
                            },
                            enabled = !state.isToolkitBusy && pickedP12Uri != null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_sig_sign_btn))
                        }
                    }

                    PdfProTab.PDFA -> {
                        Text(
                            text = stringResource(R.string.pdf_pro_pdfa_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = pdfaTitle,
                            onValueChange = { pdfaTitle = it },
                            label = { Text(stringResource(R.string.pdf_pro_pdfa_title_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = pdfaAuthor,
                            onValueChange = { pdfaAuthor = it },
                            label = { Text(stringResource(R.string.pdf_pro_pdfa_author_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onExportPdfA2b(
                                    pdfaTitle.ifBlank { baseStem },
                                    pdfaAuthor.ifBlank { "1337 Suite" },
                                    outputName.ifBlank { "${baseStem}_pdfa2b" }
                                )
                            },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_pro_pdfa_export_btn))
                        }
                    }
                }
            }
        }
    }
}
