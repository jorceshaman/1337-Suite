package com.danielsapps.suite1337.ui.explorer.viewers.epub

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpubTocAndBookmarksSheet(
    toc: List<EpubTocEntry>,
    bookmarks: List<AudiobookBookmarkEntity>,
    currentSpineIndex: Int,
    onSelectChapter: (Int) -> Unit,
    onJumpToBookmark: (AudiobookBookmarkEntity) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var tabIdx by remember { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.epub_reader_toc_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            TabRow(selectedTabIndex = tabIdx) {
                Tab(
                    selected = tabIdx == 0,
                    onClick = { tabIdx = 0 },
                    text = { Text(stringResource(R.string.epub_reader_tab_toc)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                Tab(
                    selected = tabIdx == 1,
                    onClick = { tabIdx = 1 },
                    text = { Text(stringResource(R.string.epub_reader_tab_bookmarks)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (tabIdx == 0) {
                if (toc.isEmpty()) {
                    Text(
                        stringResource(R.string.epub_reader_toc_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(toc) { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        onDismiss()
                                        onSelectChapter(entry.spineIndex)
                                    }
                                    .padding(
                                        start = (16 + entry.depth * 14).dp,
                                        end = 16.dp,
                                        top = 10.dp,
                                        bottom = 10.dp
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = entry.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (entry.spineIndex == currentSpineIndex) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Text(
                        stringResource(R.string.epub_reader_bookmarks_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        onDismiss()
                                        onJumpToBookmark(bm)
                                    }
                                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = bm.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = stringResource(R.string.pdf_viewer_bookmark_delete_cd)
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpubSearchSheet(
    searchQuery: String,
    isSearching: Boolean,
    searchHits: List<EpubSearchHit>,
    onQueryChange: (String) -> Unit,
    onRunSearch: () -> Unit,
    onJumpToHit: (EpubSearchHit) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                stringResource(R.string.epub_reader_search_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onQueryChange,
                    placeholder = { Text(stringResource(R.string.epub_reader_search_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onRunSearch() }),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = onRunSearch,
                    enabled = !isSearching,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.epub_reader_search_btn))
                }
            }
            if (isSearching) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else if (searchHits.isEmpty() && searchQuery.isNotBlank()) {
                Text(
                    stringResource(R.string.epub_reader_search_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    items(searchHits) { hit ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    onJumpToHit(hit)
                                }
                                .padding(vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.epub_reader_search_chapter_label,
                                    hit.spineIndex + 1,
                                    hit.chapterTitle
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = hit.snippet,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EpubTypographySheet(
    state: EpubReaderUiState,
    onSetTheme: (EpubTheme) -> Unit,
    onSetFontFamily: (EpubFontFamily) -> Unit,
    onSetFontSizeSp: (Int) -> Unit,
    onSetLineHeightMultiplier: (Float) -> Unit,
    onSetMarginDp: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                stringResource(R.string.epub_reader_typo_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(stringResource(R.string.epub_reader_theme_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    EpubTheme.PAPER to R.string.epub_reader_theme_paper,
                    EpubTheme.SEPIA to R.string.epub_reader_theme_sepia,
                    EpubTheme.DARK to R.string.epub_reader_theme_dark,
                    EpubTheme.AMOLED to R.string.epub_reader_theme_amoled
                ).forEach { (theme, labelRes) ->
                    FilterChip(
                        selected = state.theme == theme,
                        onClick = { onSetTheme(theme) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Text(stringResource(R.string.epub_reader_font_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    EpubFontFamily.SERIF to R.string.epub_reader_font_serif,
                    EpubFontFamily.SANS to R.string.epub_reader_font_sans,
                    EpubFontFamily.MONO to R.string.epub_reader_font_mono
                ).forEach { (fam, labelRes) ->
                    FilterChip(
                        selected = state.fontFamily == fam,
                        onClick = { onSetFontFamily(fam) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Text(
                stringResource(R.string.epub_reader_size_label, state.fontSizeSp),
                style = MaterialTheme.typography.labelLarge
            )
            SuiteSlider(
                value = state.fontSizeSp.toFloat(),
                onValueChange = { onSetFontSizeSp(it.roundToInt()) },
                valueRange = 12f..32f
            )
            Text(
                stringResource(
                    R.string.epub_reader_spacing_label,
                    String.format(Locale.US, "%.2f", state.lineHeightMultiplier)
                ),
                style = MaterialTheme.typography.labelLarge
            )
            SuiteSlider(
                value = state.lineHeightMultiplier,
                onValueChange = onSetLineHeightMultiplier,
                valueRange = 1.15f..2.2f
            )
            Text(
                stringResource(R.string.epub_reader_margin_label, state.marginDp),
                style = MaterialTheme.typography.labelLarge
            )
            SuiteSlider(
                value = state.marginDp.toFloat(),
                onValueChange = { onSetMarginDp(it.roundToInt()) },
                valueRange = 8f..48f
            )
        }
    }
}
