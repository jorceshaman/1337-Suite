package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale

/** On-device AI model selection, auto-tagging controls and AI privacy options. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AiPrivacySettingsSection(
    settings: AppSettings,
    installedAiModels: List<LocalAiModelState>,
    availableAiCapabilities: Set<LocalAiCapability>,
    onSetAiModelSelectionAuto: (Boolean) -> Unit,
    onSetPreferredAiModel: (LocalAiCapability, String?) -> Unit,
    onSetAllowMobileDataTransfers: (Boolean) -> Unit,
    onSetAutoTagNewPhotosWhenCharging: (Boolean) -> Unit,
    onOpenOnnxModelManager: ((LocalAiCapability?) -> Unit)?,
    autoTagProgress: LibraryAutoTagLiveProgress,
    onOpenAutoTagLibrary: (() -> Unit)?,
    onPauseAutoTagLibrary: (() -> Unit)?,
    onResumeAutoTagLibrary: (() -> Unit)?,
    onCancelAutoTagLibrary: (() -> Unit)?,
    q: String
) {
    // ---- 0c. On-Device AI (ONNX Runtime) ----
    val anyLocalAiVisible = listOf(
        AppFeature.LOCAL_AI_MODEL_MANAGER,
        AppFeature.LOCAL_AI_BG_REMOVER,
        AppFeature.LOCAL_AI_MAGIC_ERASER,
        AppFeature.LOCAL_AI_UPSCALER_FACE,
        AppFeature.LOCAL_AI_OCR,
        AppFeature.LOCAL_AI_AUTO_TAGGING,
        AppFeature.AI_IMAGE_ENHANCER,
        AppFeature.AI_SUBTITLES_STEMS
    ).any { settings.isFeatureVisible(it) }

    if (anyLocalAiVisible &&
        settingsQueryMatches(q, "ai", "onnx", "model", "local", "background", "eraser", "upscale", "ocr", "tag", "auto", "mobile data", "charging")
    ) {
        SettingsSectionCard(title = stringResource(R.string.settings_local_ai_section_title)) {
            val hasTagger = LocalAiCapability.AUTO_IMAGE_TAGGER in availableAiCapabilities
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.settings_local_ai_summary,
                            pluralStringResource(
                                R.plurals.common_models_installed_count,
                                installedAiModels.size,
                                installedAiModels.size
                            ),
                            availableAiCapabilities.size,
                            LocalAiCapability.entries.size
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.settings_local_ai_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (onOpenOnnxModelManager != null && settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                Button(
                    onClick = { onOpenOnnxModelManager(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null)
                    Text("  " + stringResource(R.string.settings_local_ai_open_manager))
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            val autoLabel = stringResource(R.string.settings_local_ai_auto_chip)
            val manualLabel = stringResource(R.string.settings_local_ai_manual_chip)
            SettingsDropdownRow(
                title = stringResource(R.string.settings_local_ai_selection_title),
                subtitle = stringResource(
                    if (settings.aiModelSelectionAuto) {
                        R.string.settings_local_ai_auto_desc
                    } else {
                        R.string.settings_local_ai_manual_desc
                    }
                ),
                options = listOf(true, false),
                selectedOption = settings.aiModelSelectionAuto,
                optionLabel = { isAuto -> if (isAuto) autoLabel else manualLabel },
                onOptionSelected = onSetAiModelSelectionAuto
            )

            if (!settings.aiModelSelectionAuto) {
                LocalAiCapability.entries.forEach { cap ->
                    val compatibleInstalled = installedAiModels
                        .filter { it.spec.supports(cap) }
                        .sortedByDescending { it.spec.ratingFor(cap) }
                    val currentPreferred = settings.preferredAiModelsByCapability[cap.id]
                        ?: compatibleInstalled.firstOrNull()?.spec?.id

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (compatibleInstalled.isEmpty()) {
                            Text(
                                text = stringResource(cap.displayNameRes),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            val compatibleNames = LocalAiModelRegistry.compatibleModelsFor(cap)
                                .joinToString(", ") { it.name }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_local_ai_model_required, compatibleNames),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (onOpenOnnxModelManager != null &&
                                    settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
                                ) {
                                    TextButton(
                                        onClick = { onOpenOnnxModelManager(cap) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.settings_local_ai_get_model))
                                    }
                                }
                            }
                        } else {
                            val selectedModel = compatibleInstalled.firstOrNull { it.spec.id == currentPreferred }
                                ?: compatibleInstalled.first()
                            val modelLabels = compatibleInstalled.associate { m ->
                                val ratingStr = String.format(Locale.US, "%.1f", m.spec.ratingFor(cap))
                                m.spec.id to stringResource(R.string.settings_local_ai_model_chip, m.spec.name, ratingStr)
                            }
                            SettingsDropdownRow(
                                title = stringResource(cap.displayNameRes),
                                subtitle = stringResource(R.string.settings_local_ai_capability_model_label),
                                options = compatibleInstalled,
                                selectedOption = selectedModel,
                                optionLabel = { modelLabels[it.spec.id] ?: it.spec.name },
                                onOptionSelected = { onSetPreferredAiModel(cap, it.spec.id) }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            SettingsSwitchRow(
                title = stringResource(R.string.settings_local_ai_mobile_data_title),
                subtitle = stringResource(
                    if (settings.allowMobileDataTransfers) {
                        R.string.settings_local_ai_mobile_data_on
                    } else {
                        R.string.settings_local_ai_mobile_data_off
                    }
                ),
                checked = settings.allowMobileDataTransfers,
                onCheckedChange = onSetAllowMobileDataTransfers
            )

            if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_local_ai_autotag_title),
                    subtitle = stringResource(
                        if (hasTagger) {
                            R.string.settings_local_ai_autotag_on
                        } else {
                            R.string.settings_local_ai_autotag_missing
                        }
                    ),
                    checked = settings.autoTagNewPhotosWhenCharging && hasTagger,
                    onCheckedChange = { enabled ->
                        if (hasTagger) {
                            onSetAutoTagNewPhotosWhenCharging(enabled)
                        } else if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                            onOpenOnnxModelManager?.invoke(LocalAiCapability.AUTO_IMAGE_TAGGER)
                        }
                    }
                )
                if (autoTagProgress.isActive) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val statusText = when {
                                autoTagProgress.isPaused -> stringResource(
                                    R.string.ai_autotag_progress_paused,
                                    autoTagProgress.tagged,
                                    autoTagProgress.total
                                )
                                autoTagProgress.isWaitingForCharging -> stringResource(
                                    R.string.ai_autotag_progress_waiting_charging,
                                    autoTagProgress.tagged,
                                    autoTagProgress.total
                                )
                                autoTagProgress.total > 0 -> stringResource(
                                    R.string.ai_autotag_progress_tagged_of,
                                    autoTagProgress.tagged,
                                    autoTagProgress.total
                                )
                                else -> stringResource(R.string.ai_autotag_progress_preparing)
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (autoTagProgress.total > 0) {
                                LinearProgressIndicator(
                                    progress = {
                                        (autoTagProgress.processed.toFloat() / autoTagProgress.total.toFloat())
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else if (autoTagProgress.isPaused) {
                                LinearProgressIndicator(
                                    progress = { 0f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (autoTagProgress.isPaused) {
                                    if (onResumeAutoTagLibrary != null) {
                                        OutlinedButton(
                                            onClick = onResumeAutoTagLibrary,
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text(stringResource(R.string.ai_autotag_btn_resume))
                                        }
                                    }
                                } else if (onPauseAutoTagLibrary != null) {
                                    OutlinedButton(
                                        onClick = onPauseAutoTagLibrary,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.ai_autotag_btn_pause))
                                    }
                                }
                                if (onCancelAutoTagLibrary != null) {
                                    TextButton(
                                        onClick = onCancelAutoTagLibrary,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.ai_autotag_btn_cancel))
                                    }
                                }
                            }
                        }
                    }
                }
                if (onOpenAutoTagLibrary != null) {
                    OutlinedButton(
                        onClick = onOpenAutoTagLibrary,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null)
                        Spacer(modifier = Modifier.padding(start = 6.dp))
                        Text(stringResource(R.string.ai_autotag_title))
                    }
                }
                if (!hasTagger &&
                    onOpenOnnxModelManager != null &&
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
                ) {
                    OutlinedButton(
                        onClick = { onOpenOnnxModelManager(LocalAiCapability.AUTO_IMAGE_TAGGER) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.settings_local_ai_autotag_download))
                    }
                }
            }
        }
    }
}
