package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.ApkInspectionSummary
import com.danielsapps.suite1337.core.explorer.apk.ApkInstallPhase
import com.danielsapps.suite1337.core.explorer.apk.ApkSheetSessionState
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * `Self-Update` badge + installed vs selected `versionName` / `lastUpdateTime` comparison + the
 * default-ON `Restart app after update` switch, shown when the archive's package is this app.
 */
@Composable
internal fun SelfUpdateCard(
    summary: ApkInspectionSummary,
    apkFile: File,
    installedLastUpdateTimeMs: Long,
    restartAfterUpdate: Boolean,
    enabled: Boolean,
    onRestartAfterUpdateChange: (Boolean) -> Unit
) {
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusBadgeChip(text = stringResource(R.string.self_update_badge))
            Text(
                text = stringResource(
                    R.string.self_update_installed_line,
                    summary.installedVersionName.orEmpty().ifBlank { "N/A" },
                    dateFormat.format(Date(installedLastUpdateTimeMs))
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = stringResource(
                    R.string.self_update_selected_line,
                    summary.versionName,
                    dateFormat.format(Date(apkFile.lastModified()))
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.self_update_restart_switch),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = restartAfterUpdate, onCheckedChange = onRestartAfterUpdateChange, enabled = enabled)
            }
        }
    }
}

/**
 * Live install-session phase: `Staging... X%` -> `Verifying & launching Android installer...` ->
 * `Waiting for confirmation`. The sheet stays open through all phases (Android needs 2-4 s to verify
 * a large APK before `STATUS_PENDING_USER_ACTION`).
 */
@Composable
internal fun ApkInstallPhaseStatus(state: ApkSheetSessionState.Ready) {
    when (state.installPhase) {
        ApkInstallPhase.IDLE -> Unit
        ApkInstallPhase.WRITING_SESSION -> PhaseColumn(
            label = stringResource(R.string.apk_install_phase_staging, state.stagingPercent),
            progress = (state.stagingPercent / 100f).coerceIn(0f, 1f)
        )
        ApkInstallPhase.VERIFYING_AND_LAUNCHING -> PhaseColumn(
            label = stringResource(R.string.apk_install_phase_verifying),
            progress = null
        )
        ApkInstallPhase.AWAITING_USER_CONFIRMATION -> PhaseColumn(
            label = stringResource(R.string.apk_install_phase_awaiting_confirm),
            progress = null
        )
    }
}

@Composable
private fun PhaseColumn(label: String, progress: Float?) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
