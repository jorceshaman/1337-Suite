package com.danielsapps.suite1337.ui.music

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioRingtoneSetter
import com.danielsapps.suite1337.core.media.RingtoneSetResult
import com.danielsapps.suite1337.core.media.SystemRingtoneKind
import kotlinx.coroutines.launch

@Composable
fun SetRingtoneDialog(
    uri: Uri,
    displayName: String,
    ringtoneSetter: AudioRingtoneSetter,
    onResultMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }

    fun assign(kind: SystemRingtoneKind) {
        if (isWorking) return
        isWorking = true
        scope.launch {
            when (val res = ringtoneSetter.setAsDefault(uri, displayName, kind)) {
                is RingtoneSetResult.Success -> {
                    val label = resources.getString(
                        when (kind) {
                            SystemRingtoneKind.RINGTONE -> R.string.ringtone_kind_ringtone
                            SystemRingtoneKind.NOTIFICATION -> R.string.ringtone_kind_notification
                            SystemRingtoneKind.ALARM -> R.string.ringtone_kind_alarm
                        }
                    )
                    onResultMessage(resources.getString(R.string.ringtone_set_success, label))
                    onDismiss()
                }
                is RingtoneSetResult.NeedsWriteSettingsPermission -> {
                    runCatching { context.startActivity(res.settingsIntent) }
                    onResultMessage(resources.getString(R.string.ringtone_permission_prompt))
                }
                is RingtoneSetResult.Error -> {
                    onResultMessage(res.message)
                }
            }
            isWorking = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ringtone_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    enabled = !isWorking,
                    onClick = { assign(SystemRingtoneKind.RINGTONE) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.ringtone_kind_ringtone)) }
                OutlinedButton(
                    enabled = !isWorking,
                    onClick = { assign(SystemRingtoneKind.NOTIFICATION) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.ringtone_kind_notification)) }
                OutlinedButton(
                    enabled = !isWorking,
                    onClick = { assign(SystemRingtoneKind.ALARM) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.ringtone_kind_alarm)) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
