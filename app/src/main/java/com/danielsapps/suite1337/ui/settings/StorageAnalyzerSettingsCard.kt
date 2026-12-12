package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.storage.StorageBucketUsage
import com.danielsapps.suite1337.core.ui.UiText

/**
 * Full `Data` vs `Cache` Storage Analyzer & 1-tap safe reclaimer card for `SettingsScreen`.
 * All interactive targets keep `>= 48.dp` height and wrap cleanly at 200% font scaling.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StorageAnalyzerSettingsCard(
    storageReport: StorageAnalysisReport?,
    isScanningStorage: Boolean,
    storageStatusMessage: UiText?,
    onRefreshStorage: () -> Unit,
    onClearStorageBucket: (StorageBucketId) -> Unit,
    onClearAllSafeCaches: () -> Unit,
    onOpenOnnxModelManager: (() -> Unit)? = null,
    q: String
) {
    if (!settingsQueryMatches(
            q,
            "storage", "cache", "clean", "analyzer", "data", "scratch", "waveform",
            "thumbnail", "space", "disk", "recycle", "apk", "apk_install_staging",
            "part", "1337part", "orphan", "onnx", "model", "offline", "podcast",
            "audiobook", "music", "video", "draft", "database", "room", "wal", "subfolder"
        )
    ) return

    SettingsSectionCard(title = stringResource(R.string.settings_cache_section_title)) {
        val report = storageReport
        Text(
            text = if (report != null) {
                stringResource(
                    R.string.settings_storage_total_breakdown,
                    MediaMetadataInfo.formatBytes(report.totalAppStorageBytes),
                    MediaMetadataInfo.formatBytes(report.totalDataBytes),
                    MediaMetadataInfo.formatBytes(report.totalCacheBytes)
                )
            } else if (isScanningStorage) {
                stringResource(R.string.settings_cache_scanning)
            } else {
                stringResource(R.string.settings_cache_idle_desc)
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (report != null) FontWeight.SemiBold else FontWeight.Normal,
            color = if (report != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )

        storageStatusMessage?.let { status ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = status.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (report != null) {
            val dataBuckets = report.buckets.filter { it.id.isDataBucket }
            val cacheBuckets = report.buckets.filter { !it.id.isDataBucket }

            Text(
                text = stringResource(
                    R.string.settings_storage_group_data,
                    MediaMetadataInfo.formatBytes(report.totalDataBytes)
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            dataBuckets.forEach { bucket ->
                StorageBucketRow(
                    bucket = bucket,
                    isScanning = isScanningStorage,
                    onClearStorageBucket = onClearStorageBucket,
                    onOpenOnnxModelManager = onOpenOnnxModelManager
                )
            }

            if (report.databaseEntries.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.settings_storage_db_header),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                report.databaseEntries.forEach { db ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = db.name,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_storage_db_row_size,
                                MediaMetadataInfo.formatBytes(db.totalBytes),
                                MediaMetadataInfo.formatBytes(db.walBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (report.largeOtherDataSubfolders.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.settings_storage_other_subfolders_header),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                report.largeOtherDataSubfolders.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = sub.displayPath,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_cache_bucket_usage,
                                MediaMetadataInfo.formatBytes(sub.bytes),
                                pluralStringResource(R.plurals.common_files_count, sub.fileCount, sub.fileCount)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = stringResource(
                    R.string.settings_storage_group_cache,
                    MediaMetadataInfo.formatBytes(report.totalCacheBytes)
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            cacheBuckets.forEach { bucket ->
                StorageBucketRow(
                    bucket = bucket,
                    isScanning = isScanningStorage,
                    onClearStorageBucket = onClearStorageBucket,
                    onOpenOnnxModelManager = null
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onClearAllSafeCaches,
                enabled = !isScanningStorage && (report == null || report.totalSafeCacheBytes > 0L),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.settings_storage_action_clean_temp_staging))
            }
            OutlinedButton(
                onClick = onRefreshStorage,
                enabled = !isScanningStorage,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    stringResource(
                        if (isScanningStorage) R.string.settings_cache_scanning else R.string.settings_cache_rescan
                    )
                )
            }
        }
    }
}

@Composable
private fun StorageBucketRow(
    bucket: StorageBucketUsage,
    isScanning: Boolean,
    onClearStorageBucket: (StorageBucketId) -> Unit,
    onOpenOnnxModelManager: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = stringResource(bucket.id.titleRes),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(
                        R.string.settings_cache_bucket_usage,
                        MediaMetadataInfo.formatBytes(bucket.bytes),
                        pluralStringResource(R.plurals.common_files_count, bucket.fileCount, bucket.fileCount)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(bucket.id.subtitleRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                bucket.id == StorageBucketId.AI_MODELS && onOpenOnnxModelManager != null -> {
                    TextButton(
                        onClick = onOpenOnnxModelManager,
                        enabled = !isScanning,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.settings_storage_action_manage_models))
                    }
                }
                bucket.id.isClearable -> {
                    val labelRes = when (bucket.id) {
                        StorageBucketId.RECYCLE_BIN -> R.string.settings_storage_action_empty_bin
                        StorageBucketId.AI_MODEL_ORPHAN_PARTS -> R.string.settings_storage_action_clean_parts
                        StorageBucketId.DATABASES -> R.string.settings_storage_action_compact_wal
                        else -> R.string.common_clear
                    }
                    TextButton(
                        onClick = { onClearStorageBucket(bucket.id) },
                        enabled = !isScanning && bucket.bytes > 0L,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(labelRes))
                    }
                }
            }
        }
    }
}
