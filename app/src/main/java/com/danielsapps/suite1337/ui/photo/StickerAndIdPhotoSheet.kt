package com.danielsapps.suite1337.ui.photo

import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.IdPhotoPreset
import com.danielsapps.suite1337.core.media.photo.StickerAndIdPhotoEngine
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StickerAndIdPhotoSheet(
    sourceUri: Uri,
    engine: StickerAndIdPhotoEngine,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0 = Sticker 512x512, 1 = ID Photo 4x6 Sheet
    var whiteBorder by remember { mutableStateOf(true) }
    var includeTray by remember { mutableStateOf(true) }
    var idPreset by remember { mutableStateOf(IdPhotoPreset.US_2X2_IN) }
    var bgColor by remember { mutableIntStateOf(Color.WHITE) }
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.viewer_action_sticker_id_maker), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.sticker_tab_label), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.id_photo_tab_label), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }

            if (tab == 0) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.sticker_white_border))
                    SuiteSwitch(checked = whiteBorder, onCheckedChange = { whiteBorder = it })
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.sticker_include_tray_icon))
                    SuiteSwitch(checked = includeTray, onCheckedChange = { includeTray = it })
                }
                Button(
                    enabled = !isWorking,
                    onClick = {
                        scope.launch {
                            isWorking = true
                            runCatching { engine.createWebpSticker512(sourceUri, whiteBorder, includeTray) }
                                .onSuccess { res ->
                                    statusText = resources.getString(R.string.sticker_export_done_fmt, res.stickerBytes / 1024)
                                }
                                .onFailure { statusText = it.message }
                            isWorking = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.sticker_btn_export))
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    IdPhotoPreset.entries.forEach { preset ->
                        SuiteFilterChip(
                            selected = idPreset == preset,
                            onClick = { idPreset = preset },
                            label = { Text(preset.label) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Color.WHITE to R.string.id_bg_white,
                        Color.rgb(245, 245, 245) to R.string.id_bg_light_gray,
                        Color.rgb(220, 238, 255) to R.string.id_bg_light_blue
                    ).forEach { (col, lbl) ->
                        SuiteFilterChip(
                            selected = bgColor == col,
                            onClick = { bgColor = col },
                            label = { Text(stringResource(lbl)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Button(
                    enabled = !isWorking,
                    onClick = {
                        scope.launch {
                            isWorking = true
                            runCatching { engine.createPassportIdPhotosAndSheet(sourceUri, idPreset, bgColor) }
                                .onSuccess { res ->
                                    statusText = resources.getString(R.string.id_photo_export_done_fmt, res.copiesOnSheet)
                                }
                                .onFailure { statusText = it.message }
                            isWorking = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.id_photo_btn_export_sheet))
                }
            }
            if (isWorking) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            statusText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}
