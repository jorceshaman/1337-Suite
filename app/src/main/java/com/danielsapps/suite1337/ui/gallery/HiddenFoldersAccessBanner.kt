package com.danielsapps.suite1337.ui.gallery

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.AllFilesAccess

/**
 * Compact, non-blocking banner shown when Hidden Folders is enabled but All-files access is missing
 * on Android 11+ (so `.nomedia` folders cannot be crawled). Launches
 * `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`, falls back to a SAF tree picker, and triggers a
 * rescan on `Lifecycle.Event.ON_RESUME` after the user returns from Settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HiddenFoldersAccessBanner(
    hiddenFoldersEnabled: Boolean,
    onAccessMayHaveChanged: () -> Unit,
    onSafTreePicked: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    onWillLaunchExternalSystemUi: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(AllFilesAccess.isGranted()) }
    var launchedSettings by remember { mutableStateOf(false) }
    val currentOnChanged by rememberUpdatedState(onAccessMayHaveChanged)

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowGranted = AllFilesAccess.isGranted()
                val changed = nowGranted != granted
                granted = nowGranted
                if (changed || launchedSettings) {
                    launchedSettings = false
                    currentOnChanged()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val safLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            onSafTreePicked(treeUri)
        }
    }

    if (!AllFilesAccess.shouldPrompt(hiddenFoldersEnabled, Build.VERSION.SDK_INT, granted)) return

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.FolderOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(R.string.hidden_folders_banner_text),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TextButton(
            onClick = {
                launchedSettings = true
                onWillLaunchExternalSystemUi?.invoke()
                if (!AllFilesAccess.launchSettings(context)) {
                    launchedSettings = false
                    onWillLaunchExternalSystemUi?.invoke()
                    safLauncher.launch(null)
                }
            },
            modifier = Modifier.heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.common_grant_access)) }
        TextButton(
            onClick = {
                onWillLaunchExternalSystemUi?.invoke()
                safLauncher.launch(null)
            },
            modifier = Modifier.heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.hidden_folders_pick_folder)) }
    }
}
