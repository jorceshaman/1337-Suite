package com.danielsapps.suite1337.ui.radio

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.radio.RadioFacetOption
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.util.Locale

enum class RadioFilterSheetFocus {
    ALL,
    COUNTRY,
    GENRE_TAGS
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RadioFilterSheet(
    initialFilter: RadioSearchFilter,
    focus: RadioFilterSheetFocus,
    localeCountryCode: String,
    countries: List<RadioFacetOption>,
    statesForCountry: List<RadioFacetOption>,
    statesLoading: Boolean,
    tags: List<RadioFacetOption>,
    tagAutocompleteResults: List<RadioFacetOption>,
    languages: List<RadioFacetOption>,
    codecs: List<RadioFacetOption>,
    showHideBrokenToggle: Boolean,
    onCountrySelectedForStates: (String) -> Unit,
    onTagPrefixChanged: (String) -> Unit,
    onApply: (RadioSearchFilter) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var draft by remember(initialFilter) { mutableStateOf(initialFilter) }
    var countryQuery by remember { mutableStateOf(TextFieldValue("")) }
    var tagQuery by remember { mutableStateOf(TextFieldValue("")) }
    var languageQuery by remember { mutableStateOf(TextFieldValue("")) }

    val selectedTags = draft.normalizedTags
    val cleanLocaleCc = remember(localeCountryCode) { localeCountryCode.trim().uppercase(Locale.US) }

    LaunchedEffect(draft.countryName) {
        if (draft.countryName.isNotBlank()) {
            onCountrySelectedForStates(draft.countryName)
        }
    }

    val visibleCountries = remember(countries, countryQuery.text, draft.countryCode) {
        val q = countryQuery.text.trim().lowercase(Locale.US)
        val filtered = if (q.isEmpty()) countries else countries.filter {
            it.name.lowercase(Locale.US).contains(q) || it.code.lowercase(Locale.US).contains(q)
        }
        filtered.take(24)
    }

    val visibleTags = remember(tags, tagAutocompleteResults, tagQuery.text, selectedTags) {
        val q = tagQuery.text.trim().lowercase(Locale.US)
        val source = if (q.length >= 2 && tagAutocompleteResults.isNotEmpty()) {
            tagAutocompleteResults
        } else if (q.isNotEmpty()) {
            tags.filter { it.name.lowercase(Locale.US).contains(q) }
        } else {
            tags
        }
        source.filterNot { it.name.lowercase(Locale.US) in selectedTags }.take(24)
    }

    val visibleLanguages = remember(languages, languageQuery.text) {
        val q = languageQuery.text.trim().lowercase(Locale.US)
        val filtered = if (q.isEmpty()) languages else languages.filter {
            it.name.lowercase(Locale.US).contains(q)
        }
        filtered.take(18)
    }

    val codecOptions = remember(codecs) {
        val base = RadioSearchFilter.SUPPORTED_CODECS
        val extras = codecs.map { it.name.uppercase(Locale.US) }
            .filter { it !in base && it.length in 2..8 }
            .take(4)
        base + extras
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.radio_filter_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (focus == RadioFilterSheetFocus.ALL || focus == RadioFilterSheetFocus.COUNTRY) {
                    SectionHeading(stringResource(R.string.radio_filter_country_section))
                    OutlinedTextField(
                        value = countryQuery,
                        onValueChange = { countryQuery = it },
                        placeholder = { Text(stringResource(R.string.radio_filter_country_search_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = draft.countryCode.isBlank(),
                            onClick = { draft = draft.copy(countryCode = "", countryName = "", stateRegion = "") },
                            label = { Text(stringResource(R.string.radio_catalog_filter_any)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        visibleCountries.forEach { option ->
                            val isSelected = draft.countryCode.equals(option.code, ignoreCase = true)
                            val isMyCountry = cleanLocaleCc.length == 2 &&
                                option.code.equals(cleanLocaleCc, ignoreCase = true)
                            val label = if (isMyCountry) {
                                stringResource(R.string.radio_filter_country_pinned_label, option.name)
                            } else {
                                stringResource(R.string.radio_filter_facet_with_count, option.name, option.stationCount)
                            }
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    draft = if (isSelected) {
                                        draft.copy(countryCode = "", countryName = "", stateRegion = "")
                                    } else {
                                        draft.copy(
                                            countryCode = option.code.uppercase(Locale.US),
                                            countryName = option.name,
                                            stateRegion = ""
                                        )
                                    }
                                },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    if (draft.countryName.isNotBlank()) {
                        SectionHeading(stringResource(R.string.radio_filter_state_section))
                        when {
                            statesLoading -> Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(
                                    stringResource(R.string.radio_filter_state_loading),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            statesForCountry.isEmpty() -> Text(
                                stringResource(R.string.radio_filter_state_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            else -> FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = draft.stateRegion.isBlank(),
                                    onClick = { draft = draft.copy(stateRegion = "") },
                                    label = { Text(stringResource(R.string.radio_catalog_filter_any)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                statesForCountry.take(24).forEach { st ->
                                    val selected = draft.stateRegion.equals(st.name, ignoreCase = true)
                                    FilterChip(
                                        selected = selected,
                                        onClick = { draft = draft.copy(stateRegion = if (selected) "" else st.name) },
                                        label = {
                                            Text(
                                                stringResource(R.string.radio_filter_facet_with_count, st.name, st.stationCount),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }

                if (focus == RadioFilterSheetFocus.ALL || focus == RadioFilterSheetFocus.GENRE_TAGS) {
                    SectionHeading(stringResource(R.string.radio_filter_tags_section, selectedTags.size))
                    if (selectedTags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            selectedTags.forEach { tag ->
                                InputChip(
                                    selected = true,
                                    onClick = {
                                        val next = selectedTags.filterNot { it == tag }
                                        draft = draft.copy(tag = "", tagList = next)
                                    },
                                    label = { Text(tag) },
                                    trailingIcon = {
                                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = tagQuery,
                        onValueChange = {
                            tagQuery = it
                            onTagPrefixChanged(it.text)
                        },
                        placeholder = { Text(stringResource(R.string.radio_filter_tags_hint)) },
                        supportingText = { Text(stringResource(R.string.radio_filter_tags_limit_note)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        visibleTags.forEach { tagOption ->
                            val canAdd = selectedTags.size < RadioSearchFilter.MAX_TAG_LIST_COUNT
                            FilterChip(
                                selected = false,
                                enabled = canAdd,
                                onClick = {
                                    val clean = tagOption.name.trim().lowercase(Locale.US)
                                    val next = (selectedTags + clean).distinct().take(RadioSearchFilter.MAX_TAG_LIST_COUNT)
                                    draft = draft.copy(tag = "", tagList = next)
                                    tagQuery = TextFieldValue("")
                                    onTagPrefixChanged("")
                                },
                                label = {
                                    Text(
                                        stringResource(R.string.radio_filter_facet_with_count, tagOption.name, tagOption.stationCount),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    if (focus == RadioFilterSheetFocus.ALL) HorizontalDivider()
                }

                if (focus == RadioFilterSheetFocus.ALL) {
                    SectionHeading(stringResource(R.string.radio_filter_language_section))
                    OutlinedTextField(
                        value = languageQuery,
                        onValueChange = { languageQuery = it },
                        placeholder = { Text(stringResource(R.string.radio_filter_language_search_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = draft.language.isBlank(),
                            onClick = { draft = draft.copy(language = "") },
                            label = { Text(stringResource(R.string.radio_catalog_filter_any)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        visibleLanguages.forEach { lang ->
                            val selected = draft.language.equals(lang.name, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { draft = draft.copy(language = if (selected) "" else lang.name) },
                                label = {
                                    Text(
                                        stringResource(R.string.radio_filter_facet_with_count, lang.name, lang.stationCount),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    HorizontalDivider()
                    SectionHeading(stringResource(R.string.radio_filter_codec_section))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = draft.codec.isBlank(),
                            onClick = { draft = draft.copy(codec = "") },
                            label = { Text(stringResource(R.string.radio_catalog_filter_any)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        codecOptions.forEach { codec ->
                            val selected = draft.codec.equals(codec, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { draft = draft.copy(codec = if (selected) "" else codec) },
                                label = { Text(codec) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    SectionHeading(stringResource(R.string.radio_filter_bitrate_section))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RadioSearchFilter.BITRATE_MIN_OPTIONS.forEach { kbps ->
                            FilterChip(
                                selected = draft.bitrateMinKbps == kbps,
                                onClick = { draft = draft.copy(bitrateMinKbps = kbps) },
                                label = {
                                    Text(
                                        if (kbps <= 0) stringResource(R.string.radio_catalog_filter_any)
                                        else stringResource(R.string.radio_filter_bitrate_kbps, kbps)
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    HorizontalDivider()
                    FilterToggleRow(
                        title = stringResource(R.string.radio_filter_https_only),
                        subtitle = stringResource(R.string.radio_filter_https_only_sub),
                        checked = draft.httpsOnly,
                        onCheckedChange = { draft = draft.copy(httpsOnly = it) }
                    )
                    if (showHideBrokenToggle) {
                        FilterToggleRow(
                            title = stringResource(R.string.radio_filter_hide_broken),
                            subtitle = stringResource(R.string.radio_filter_hide_broken_sub),
                            checked = draft.hideBroken,
                            onCheckedChange = { draft = draft.copy(hideBroken = it) }
                        )
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { draft = draft.clearFacetsOnly() },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_filter_reset_btn))
                }
                Button(
                    onClick = {
                        onApply(draft)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_filter_apply_btn))
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun FilterToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
