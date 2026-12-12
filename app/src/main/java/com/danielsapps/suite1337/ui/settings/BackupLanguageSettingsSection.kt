package com.danielsapps.suite1337.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import com.danielsapps.suite1337.ui.settings.components.SettingsSelectorLaunchRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.BuildConfig
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.AppLocaleController
import com.danielsapps.suite1337.ui.components.AppLanguagePickerSheet
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Locale
import kotlinx.coroutines.launch

/** Searchable 59-language app language picker backed by AppCompatDelegate per-app locales. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LanguageSettingsSection(
    q: String
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val displayLocale = remember(configuration) {
        configuration.locales.get(0) ?: Locale.getDefault()
    }
    var showPickerSheet by remember { mutableStateOf(false) }

    // ---- 0a. App Language (59 Offline Languages + Debug Pseudolocales) ----
    if (settingsQueryMatches(
            q,
            "language", "locale", "english", "pseudo", "en-xa", "ar-xb", "translation",
            "rtl", "arabic", "persian", "hebrew", "urdu", "spanish", "chinese", "japanese", "endonym"
        )
    ) {
        val localeOptions = remember(context) { AppLocaleController.availableOptions(context) }
        var currentLocaleTag by remember {
            mutableStateOf(AppLocaleController.currentAppLocaleTag(context))
        }
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    currentLocaleTag = AppLocaleController.currentAppLocaleTag(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val selectedOptionTag = remember(currentLocaleTag, localeOptions) {
            AppLocaleController.resolveSelectedOptionTag(currentLocaleTag, localeOptions)
        }
        val activeOption = localeOptions.firstOrNull { it.tag == selectedOptionTag }
        val activeLabel = activeOption?.label?.asString()
            ?: currentLocaleTag.ifBlank { stringResource(R.string.settings_language_system_default) }
        val activeSubtitle = activeOption?.takeIf { it.tag.isNotBlank() }?.let { opt ->
            stringResource(
                R.string.settings_language_subtitle_format,
                AppLocaleController.localizedSubtitle(opt, displayLocale),
                opt.tag
            )
        } ?: stringResource(R.string.settings_language_system_default_sub)

        val quickChipTags = remember(localeOptions, selectedOptionTag, context) {
            buildList {
                add("")
                if (selectedOptionTag.isNotBlank()) add(selectedOptionTag)
                if (AppLocaleController.isDebuggable(context)) {
                    add("en-XA")
                    add("ar-XB")
                }
            }.distinct()
        }
        val quickChips = remember(localeOptions, quickChipTags) {
            quickChipTags.mapNotNull { tag -> localeOptions.firstOrNull { it.tag == tag } }
        }

        SettingsSectionCard(title = stringResource(R.string.settings_language_section_title)) {
            SettingsSelectorLaunchRow(
                title = stringResource(R.string.settings_language_current, activeLabel),
                subtitle = activeSubtitle,
                valueLabel = activeLabel,
                onClick = { showPickerSheet = true }
            )

            if (AppLocaleController.isSystemPerAppSettingsSupported()) {
                OutlinedButton(
                    onClick = { AppLocaleController.openSystemAppLanguageSettings(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.settings_language_open_system))
                }
            }
        }

        if (showPickerSheet) {
            AppLanguagePickerSheet(
                options = localeOptions,
                selectedTag = selectedOptionTag,
                onSelectOption = { option ->
                    showPickerSheet = false
                    AppLocaleController.setAppLocaleTag(context, option.tag)
                    currentLocaleTag = AppLocaleController.currentAppLocaleTag(context)
                },
                onDismiss = { showPickerSheet = false }
            )
        }
    }
}

/** Backup and restore, external automation token and About cards. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BackupLanguageSettingsSection(
    settings: AppSettings,
    onOpenLicenses: () -> Unit,
    backupUiState: BackupRestoreUiState,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit,
    onExportBackupToUri: (Uri, String, Boolean) -> Unit,
    onStageBackupImportUri: (Uri) -> Unit,
    onDismissPendingBackupImport: () -> Unit,
    onConfirmBackupImport: (String, BackupRestoreMode, Boolean) -> Unit,
    onConfirmUnattendedBackupImport: (Uri, String, BackupRestoreMode, Boolean) -> Unit = { _, _, _, _ -> },
    onGeneratePqRecoveryKey: (Uri, String) -> Unit = { _, _ -> },
    onSetPqAutoBackupFolderUri: (Uri) -> Unit = {},
    onSetPqAutoBackupIntervalHours: (Int) -> Unit = {},
    onSetPqAutoBackupIncludeCredentials: (Boolean) -> Unit = {},
    onRunPqBackupNow: () -> Unit = {},
    onRevokePqPublicKey: () -> Unit = {},
    automationTokenMasked: String,
    onSetExternalAutomationEnabled: (Boolean) -> Unit,
    onSetAutomationAllowSyncPair: (Boolean) -> Unit,
    onSetAutomationAllowAiWorkflow: (Boolean) -> Unit,
    onSetAutomationAllowLocalServer: (Boolean) -> Unit,
    onCopyAutomationToken: ((String) -> Unit) -> Unit,
    onRotateAutomationToken: (() -> Unit) -> Unit,
    q: String
) {
    val context = LocalContext.current

    // ---- 5b. Encrypted Backup & Restore (.1337backup) ----
    if (settingsQueryMatches(q, "backup", "restore", "1337backup", "passphrase", "export settings", "migrate", "credentials", "presets", "argon2", "argon2id")) {
        BackupRestoreSettingsSection(
            uiState = backupUiState,
            requirePrivacyAuth = settings.requirePrivacyAuth,
            onRequestPrivacyUnlock = onRequestPrivacyUnlock,
            onExportBackupToUri = onExportBackupToUri,
            onStageImportUri = onStageBackupImportUri,
            onDismissPendingImport = onDismissPendingBackupImport,
            onConfirmImport = onConfirmBackupImport,
            onConfirmUnattendedImport = onConfirmUnattendedBackupImport,
        )
    }

    // ---- 5b-2. Unattended Post-Quantum Backup Key (X25519 + ML-KEM-768) ----
    if (settingsQueryMatches(q, "backup", "unattended", "post-quantum", "quantum", "ml-kem", "mlkem", "x25519", "recovery", "1337recoverykey", "auto-backup", "schedule", "hybrid")) {
        UnattendedPqBackupSettingsCard(
            settings = settings,
            isBusy = backupUiState.isBusy,
            onRequestPrivacyUnlock = onRequestPrivacyUnlock,
            onGenerateAndSaveRecoveryKey = onGeneratePqRecoveryKey,
            onSetAutoBackupFolderUri = onSetPqAutoBackupFolderUri,
            onSetAutoBackupIntervalHours = onSetPqAutoBackupIntervalHours,
            onSetAutoBackupIncludeCredentials = onSetPqAutoBackupIncludeCredentials,
            onRunUnattendedBackupNow = onRunPqBackupNow,
            onRevokePublicKey = onRevokePqPublicKey,
        )
    }

    // ---- 5c. External Automation (Tasker / MacroDroid) ----
    if (settingsQueryMatches(q, "automation", "tasker", "macrodroid", "broadcast", "token", "shortcuts")) {
        SettingsSectionCard(title = stringResource(R.string.automation_settings_title)) {
            Text(
                text = stringResource(R.string.automation_settings_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.automation_enable_label),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.automation_enable_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                com.danielsapps.suite1337.ui.components.SuiteSwitch(
                    checked = settings.externalAutomationEnabled,
                    onCheckedChange = onSetExternalAutomationEnabled
                )
            }
            if (settings.externalAutomationEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.automation_allow_sync_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    com.danielsapps.suite1337.ui.components.SuiteSwitch(
                        checked = settings.automationAllowSyncPair,
                        onCheckedChange = onSetAutomationAllowSyncPair
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.automation_allow_workflow_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    com.danielsapps.suite1337.ui.components.SuiteSwitch(
                        checked = settings.automationAllowAiWorkflow,
                        onCheckedChange = onSetAutomationAllowAiWorkflow
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.automation_allow_server_label),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    com.danielsapps.suite1337.ui.components.SuiteSwitch(
                        checked = settings.automationAllowLocalServer,
                        onCheckedChange = onSetAutomationAllowLocalServer
                    )
                }
                Text(
                    text = stringResource(R.string.automation_token_display, automationTokenMasked),
                    style = MaterialTheme.typography.labelMedium
                )
                val clipboard = androidx.compose.ui.platform.LocalClipboard.current
                val clipboardScope = androidx.compose.runtime.rememberCoroutineScope()
                val copiedMsg = stringResource(R.string.automation_token_copied)
                val rotatedMsg = stringResource(R.string.automation_token_rotated)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onCopyAutomationToken { token ->
                                val clipData = android.content.ClipData.newPlainText("", token).apply {
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                        description.extras = android.os.PersistableBundle().apply {
                                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                        }
                                    }
                                }
                                clipboardScope.launch {
                                    clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(clipData))
                                }
                                android.widget.Toast.makeText(context, copiedMsg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.automation_token_copy))
                    }
                    OutlinedButton(
                        onClick = {
                            onRotateAutomationToken {
                                android.widget.Toast.makeText(context, rotatedMsg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.automation_token_rotate))
                    }
                }
                Text(
                    text = stringResource(R.string.automation_actions_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // ---- 6. About, Privacy & Licenses ----
    if (settingsQueryMatches(q, "about", "license", "gpl", "offline", "privacy", "open source", "version", "build", "utc")) {
        val versionName = remember(context) {
            resolveInstalledVersionName(
                runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull()
            )
        }
        SettingsSectionCard(title = stringResource(R.string.settings_about_section_title)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(
                    R.string.settings_about_version_build,
                    versionName,
                    BuildConfig.BUILD_STAMP_UTC
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.settings_about_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onOpenLicenses,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Description, contentDescription = null)
                Text("  " + stringResource(R.string.settings_about_open_licenses))
            }
        }
    }
}
