package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.BuildConfig
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppSettings

internal fun resolveInstalledVersionName(rawPackageVersionName: String?): String =
    rawPackageVersionName?.trim().orEmpty().ifBlank { BuildConfig.VERSION_NAME }

internal val AI_REMOTE_SERVICE_IDS: Set<RemoteServiceId> = setOf(
    RemoteServiceId.IOPAINT,
    RemoteServiceId.COMFYUI,
    RemoteServiceId.SD_WEBUI_FORGE,
    RemoteServiceId.SNAPOTTER,
    RemoteServiceId.FASTER_WHISPER,
    RemoteServiceId.SELF_HOSTED_LLM,
    RemoteServiceId.GEMINI_CLOUD,
    RemoteServiceId.OPENAI_COMPATIBLE
)

internal fun SettingsCategory.iconVector(): ImageVector = when (this) {
    SettingsCategory.NAVIGATION_FEATURES_LANGUAGE -> Icons.Rounded.Navigation
    SettingsCategory.GALLERY_VIEWER_PRIVACY -> Icons.Rounded.PhotoLibrary
    SettingsCategory.STORAGE_EXPORTS -> Icons.Rounded.FolderOpen
    SettingsCategory.PLAYBACK_AUDIO_CASTING -> Icons.Rounded.PlayCircle
    SettingsCategory.NETWORK_SERVERS_SYNC -> Icons.Rounded.CloudSync
    SettingsCategory.AI_MODELS_REMOTE_AI -> Icons.Rounded.AutoAwesome
    SettingsCategory.SYSTEM_BACKUP_ABOUT -> Icons.Rounded.Info
}

@Composable
internal fun SettingsCategorySummaryText(
    category: SettingsCategory,
    settings: AppSettings,
    installedAiModels: List<LocalAiModelState>,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>
): String {
    val autoHideLabel = if (settings.videoControlsAutoHideSeconds <= 0) {
        stringResource(R.string.settings_summary_auto_hide_never)
    } else {
        stringResource(R.string.settings_summary_auto_hide_seconds, settings.videoControlsAutoHideSeconds)
    }
    return when (category) {
        SettingsCategory.NAVIGATION_FEATURES_LANGUAGE ->
            stringResource(R.string.settings_summary_startup, settings.defaultStartDestination)
        SettingsCategory.GALLERY_VIEWER_PRIVACY ->
            "${hiddenFoldersPolicyTitle(settings.hiddenFoldersAutoHidePolicy)} • $autoHideLabel"
        SettingsCategory.STORAGE_EXPORTS ->
            settings.customExportDisplayName?.let { "$it • ${settings.exportFilenameTemplate}" }
                ?: stringResource(R.string.settings_summary_export_default, settings.exportFilenameTemplate)
        SettingsCategory.PLAYBACK_AUDIO_CASTING ->
            "${stringResource(settings.defaultPlayerEngine.labelRes)} • $autoHideLabel"
        SettingsCategory.NETWORK_SERVERS_SYNC -> {
            val configured = serverConfigs.count { (id, cfg) ->
                id !in AI_REMOTE_SERVICE_IDS && cfg.isActivelyConfigured(settings)
            }
            val transferMode = stringResource(
                if (settings.allowMobileDataTransfers) {
                    R.string.settings_summary_mobile_allowed
                } else {
                    R.string.settings_summary_wifi_only
                }
            )
            stringResource(R.string.settings_summary_server_count, configured, transferMode)
        }
        SettingsCategory.AI_MODELS_REMOTE_AI -> {
            val installedCount = installedAiModels.count { it.isInstalled }
            val cloudStatus = stringResource(
                when {
                    settings.hardBlockCloudAi -> R.string.settings_summary_cloud_blocked
                    settings.isExternalCloudByokPermitted -> R.string.settings_summary_cloud_byok_on
                    else -> R.string.settings_summary_cloud_local_only
                }
            )
            stringResource(R.string.settings_summary_ai_models, installedCount, cloudStatus)
        }
        SettingsCategory.SYSTEM_BACKUP_ABOUT -> {
            val ctx = LocalContext.current
            val versionName = androidx.compose.runtime.remember(ctx) {
                resolveInstalledVersionName(
                    runCatching {
                        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                    }.getOrNull()
                )
            }
            stringResource(R.string.settings_about_version_build, versionName, BuildConfig.BUILD_STAMP_UTC)
        }
    }
}

@Composable
internal fun SettingsCategoryHubCard(
    category: SettingsCategory,
    summarySubtitle: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = category.iconVector(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(8.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(category.titleRes),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = summarySubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SettingsSearchResultRow(
    entry: SettingsSearchEntry,
    onOpenCategory: (SettingsCategory) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable { onOpenCategory(entry.category) },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = entry.category.iconVector(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = entry.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(entry.category.titleRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = stringResource(
                    R.string.settings_search_open_category,
                    stringResource(entry.category.titleRes)
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
