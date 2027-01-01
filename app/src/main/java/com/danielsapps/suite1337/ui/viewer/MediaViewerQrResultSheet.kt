package com.danielsapps.suite1337.ui.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.QrScanResult
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipeCodec
import com.danielsapps.suite1337.ui.studio.photo.stack.LocalPhotoStackLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Decoded QR / Barcode result sheet extracted from [MediaViewerSheetsHost], enhanced to detect
 * portable `1337LOOK1:` QR Look Cards and offer 1-tap Preview & Apply in Photo Edit Stack Studio.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MediaViewerQrResultSheet(
    scan: QrScanResult,
    sourcePhotoUri: Uri?,
    settings: AppSettings,
    context: Context,
    resources: android.content.res.Resources,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit
) {
    val photoStackLauncher = LocalPhotoStackLauncher.current
    val lookRecipe = remember(scan.rawText) {
        if (PhotoLookRecipeCodec.isLookQrPayload(scan.rawText)) {
            PhotoLookRecipeCodec.decodeFromQrPayload(scan.rawText)
        } else null
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.QrCodeScanner,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = if (lookRecipe != null) {
                        stringResource(R.string.pstack_qr_detected_look_title, lookRecipe.name)
                    } else {
                        stringResource(R.string.viewer_qr_detected_title, scan.formatName)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            if (lookRecipe != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = lookRecipe.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = pluralStringResource(
                                R.plurals.pstack_look_step_count,
                                lookRecipe.stack.steps.size,
                                lookRecipe.stack.steps.size
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                if (sourcePhotoUri != null && photoStackLauncher != null &&
                    settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)
                ) {
                    Button(
                        onClick = {
                            onDismiss()
                            photoStackLauncher(sourcePhotoUri, scan.rawText)
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null)
                        Text(
                            stringResource(R.string.pstack_qr_apply_look_btn),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (scan.isWifi && !scan.wifiSsid.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.viewer_qr_wifi_network, scan.wifiSsid),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!scan.wifiPassword.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.viewer_qr_wifi_password, scan.wifiPassword),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        Text(text = scan.rawText, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(
                            ClipData.newPlainText(resources.getString(R.string.viewer_qr_clip_label), scan.rawText)
                        )
                        onDismiss()
                        scope.launch {
                            snackbarHostState.showSnackbar(resources.getString(R.string.viewer_qr_copied_text))
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                    Text(stringResource(R.string.viewer_qr_copy_text), modifier = Modifier.padding(start = 6.dp))
                }

                if (scan.isUrl) {
                    OutlinedButton(
                        onClick = {
                            val normalized = if (scan.rawText.startsWith("http://", ignoreCase = true) ||
                                scan.rawText.startsWith("https://", ignoreCase = true)
                            ) scan.rawText else "https://${scan.rawText}"
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(normalized)))
                            }.onFailure {
                                scope.launch {
                                    snackbarHostState.showSnackbar(resources.getString(R.string.viewer_qr_open_link_error))
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                        Text(stringResource(R.string.viewer_qr_open_link), modifier = Modifier.padding(start = 6.dp))
                    }
                }

                if (scan.isWifi && !scan.wifiPassword.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(
                                ClipData.newPlainText(
                                    resources.getString(R.string.viewer_qr_wifi_clip_label),
                                    scan.wifiPassword
                                )
                            )
                            scope.launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.viewer_qr_copied_wifi_pw))
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.viewer_qr_copy_wifi_pw))
                    }
                }
            }
        }
    }
}
