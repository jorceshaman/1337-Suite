package com.danielsapps.suite1337.ui.scanner

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.pdf.scanner.BusinessCardContact
import com.danielsapps.suite1337.core.pdf.scanner.BusinessCardVcfExtractor
import com.danielsapps.suite1337.core.pdf.scanner.GalleryDocumentCandidate
import com.danielsapps.suite1337.core.pdf.scanner.IdCardPhysicalStandard
import com.danielsapps.suite1337.core.pdf.scanner.ScanTimestampNoteStampConfig
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BusinessCardVcfSheet(
    initialContact: BusinessCardContact,
    isBusy: Boolean,
    onExportVcf: (contact: BusinessCardContact, version4: Boolean) -> Unit,
    onNoContactsApp: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)

    var fullName by remember(initialContact) { mutableStateOf(initialContact.fullName) }
    var jobTitle by remember(initialContact) { mutableStateOf(initialContact.jobTitle) }
    var company by remember(initialContact) { mutableStateOf(initialContact.company) }
    var phonesRaw by remember(initialContact) { mutableStateOf(initialContact.phones.joinToString(", ")) }
    var emailsRaw by remember(initialContact) { mutableStateOf(initialContact.emails.joinToString(", ")) }
    var url by remember(initialContact) { mutableStateOf(initialContact.urls.firstOrNull().orEmpty()) }
    var address by remember(initialContact) { mutableStateOf(initialContact.address) }
    var useV4 by remember { mutableStateOf(true) }

    fun currentContact(): BusinessCardContact = BusinessCardContact(
        fullName = fullName.trim(),
        jobTitle = jobTitle.trim(),
        company = company.trim(),
        phones = phonesRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        emails = emailsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        urls = listOf(url.trim()).filter { it.isNotEmpty() },
        address = address.trim()
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.doc_scan_vcard_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(fullName, { fullName = it }, label = { Text(stringResource(R.string.doc_scan_vcard_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(jobTitle, { jobTitle = it }, label = { Text(stringResource(R.string.doc_scan_vcard_title_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(company, { company = it }, label = { Text(stringResource(R.string.doc_scan_vcard_company_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(phonesRaw, { phonesRaw = it }, label = { Text(stringResource(R.string.doc_scan_vcard_phone_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(emailsRaw, { emailsRaw = it }, label = { Text(stringResource(R.string.doc_scan_vcard_email_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.doc_scan_vcard_url_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(address, { address = it }, label = { Text(stringResource(R.string.doc_scan_vcard_address_label)) }, modifier = Modifier.fillMaxWidth())

            SettingsDropdownRow(
                title = stringResource(R.string.doc_scan_vcard_version_label),
                options = listOf(true, false),
                selectedOption = useV4,
                optionLabel = { resources.getString(if (it) R.string.doc_scan_vcard_v4 else R.string.doc_scan_vcard_v3) },
                onOptionSelected = { useV4 = it }
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    enabled = !isBusy,
                    onClick = { onExportVcf(currentContact(), useV4) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(18.dp))
                    else Text(stringResource(R.string.doc_scan_vcard_export_btn))
                }
                OutlinedButton(
                    onClick = {
                        val intent = BusinessCardVcfExtractor.buildContactsInsertIntent(currentContact())
                        if (launchSafe(context, intent, markTransientLaunch)) {
                            onDismiss()
                        } else {
                            onNoContactsApp()
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_scan_vcard_add_contact_btn))
                }
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pdf_viewer_cancel))
                }
            }
        }
    }
}

private fun launchSafe(context: Context, intent: android.content.Intent, markTransient: () -> Unit): Boolean =
    runCatching {
        if (intent.resolveActivity(context.packageManager) != null) {
            markTransient()
            context.startActivity(intent)
            true
        } else false
    }.getOrDefault(false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindGalleryDocumentsSheet(
    candidates: List<GalleryDocumentCandidate>,
    isScanning: Boolean,
    onImportSelected: (List<Uri>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val selectedIds = remember(candidates) { mutableStateListOf<String>() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.doc_scan_find_gallery_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            when {
                isScanning -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 16.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                    Text(stringResource(R.string.doc_scan_find_gallery_scanning))
                }
                candidates.isEmpty() -> Text(
                    text = stringResource(R.string.doc_scan_find_gallery_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(candidates, key = { it.item.id }) { cand ->
                            val checked = cand.item.id in selectedIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        if (checked) selectedIds.remove(cand.item.id)
                                        else selectedIds.add(cand.item.id)
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on ->
                                        if (on) { if (!checked) selectedIds.add(cand.item.id) }
                                        else selectedIds.remove(cand.item.id)
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cand.item.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = cand.item.bucketName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pdf_viewer_cancel))
                        }
                        Button(
                            enabled = selectedIds.isNotEmpty(),
                            onClick = {
                                val uris = candidates.filter { it.item.id in selectedIds }.map { it.item.uri }
                                onImportSelected(uris)
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.doc_scan_find_gallery_import_btn, selectedIds.size))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScannerStampAndLayoutOptionsCard(
    stampConfig: ScanTimestampNoteStampConfig,
    sheetSizePreset: PdfPageSizePreset,
    idStandard: IdCardPhysicalStandard,
    idAddAntiCopyWatermark: Boolean,
    showIdControls: Boolean,
    showSheetSize: Boolean,
    onStampConfigChange: (ScanTimestampNoteStampConfig) -> Unit,
    onSheetSizeChange: (PdfPageSizePreset) -> Unit,
    onIdStandardChange: (IdCardPhysicalStandard) -> Unit,
    onIdWatermarkToggle: (Boolean) -> Unit
) {
    val resources = LocalResources.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showSheetSize) {
            SettingsDropdownRow(
                title = stringResource(R.string.doc_scan_collage_sheet_size),
                options = listOf(PdfPageSizePreset.A4, PdfPageSizePreset.US_LETTER),
                selectedOption = if (sheetSizePreset == PdfPageSizePreset.US_LETTER) PdfPageSizePreset.US_LETTER else PdfPageSizePreset.A4,
                optionLabel = {
                    resources.getString(
                        if (it == PdfPageSizePreset.US_LETTER) R.string.pdf_toolkit_imgs_size_letter
                        else R.string.pdf_toolkit_imgs_size_a4
                    )
                },
                onOptionSelected = onSheetSizeChange
            )
        }
        if (showIdControls) {
            SettingsDropdownRow(
                title = stringResource(R.string.doc_scan_id_standard_label),
                options = IdCardPhysicalStandard.entries.toList(),
                selectedOption = idStandard,
                optionLabel = {
                    resources.getString(
                        if (it == IdCardPhysicalStandard.PASSPORT_TD3) R.string.doc_scan_id_standard_passport
                        else R.string.doc_scan_id_standard_cr80
                    )
                },
                onOptionSelected = onIdStandardChange
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.doc_scan_id_watermark_toggle), modifier = Modifier.weight(1f))
                SuiteSwitch(checked = idAddAntiCopyWatermark, onCheckedChange = onIdWatermarkToggle)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.doc_scan_stamp_title), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.doc_scan_stamp_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SuiteSwitch(
                checked = stampConfig.enabled,
                onCheckedChange = { onStampConfigChange(stampConfig.copy(enabled = it)) }
            )
        }
        if (stampConfig.enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = stampConfig.includeDate, onCheckedChange = { onStampConfigChange(stampConfig.copy(includeDate = it)) })
                    Text(stringResource(R.string.doc_scan_stamp_date_toggle))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = stampConfig.includeTime, onCheckedChange = { onStampConfigChange(stampConfig.copy(includeTime = it)) })
                    Text(stringResource(R.string.doc_scan_stamp_time_toggle))
                }
            }
            OutlinedTextField(
                value = stampConfig.projectNoteLabel,
                onValueChange = { onStampConfigChange(stampConfig.copy(projectNoteLabel = it.take(64))) },
                label = { Text(stringResource(R.string.doc_scan_stamp_note_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
