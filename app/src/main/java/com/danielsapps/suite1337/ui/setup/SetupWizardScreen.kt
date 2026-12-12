package com.danielsapps.suite1337.ui.setup

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.ui.AppLocaleController
import com.danielsapps.suite1337.ui.components.AppLanguagePickerSheet
import com.danielsapps.suite1337.ui.gallery.GalleryPermissionState
import java.util.Locale
import com.danielsapps.suite1337.ui.gallery.HiddenFoldersAccessBanner
import com.danielsapps.suite1337.ui.gallery.evaluateGalleryPermissionState
import com.danielsapps.suite1337.ui.gallery.galleryRequestPermissions
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.launch

/**
 * 3-step skippable first-run onboarding wizard (also re-runnable from Settings):
 * - Top bar "Skip for Defaults" immediately applies defaults and opens Gallery.
 * - Step 1: Welcome & scoped media permission grant.
 * - Step 2: 9 interactive feature overview cards with instant switches bound to [AppSettingsPreferences].
 * - Step 3: Default vs. custom `OpenDocumentTree` save folder picker + Finish.
 */
@Composable
fun SetupWizardScreen(
    settingsPreferences: AppSettingsPreferences,
    exportDestinationManager: ExportDestinationManager,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit = { _, onGranted -> onGranted() },
    onOpenAddServer: (() -> Unit)? = null,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings by settingsPreferences.settingsState.collectAsStateWithLifecycle()

    var permissionState by remember { mutableStateOf(evaluateGalleryPermissionState(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionState = evaluateGalleryPermissionState(context)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val displayName = exportDestinationManager.resolveTreeDisplayName(treeUri)
            scope.launch {
                settingsPreferences.setCustomExportTreeUri(treeUri.toString(), displayName)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionState = evaluateGalleryPermissionState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SetupWizardContent(
        settings = settings,
        permissionState = permissionState,
        onSkipForDefaults = {
            scope.launch {
                settingsPreferences.applyWizardDefaults()
                onCompleted()
            }
        },
        onRequestPermissions = {
            permissionLauncher.launch(galleryRequestPermissions())
        },
        onOpenAppSettings = {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            )
            context.startActivity(intent)
        },
        onNomediaSafTreePicked = { treeUri ->
            scope.launch { settingsPreferences.addNomediaSafTree(treeUri.toString()) }
        },
        onSetShowHiddenFolders = { enabled ->
            if (enabled && settings.requirePrivacyAuth) {
                onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                    scope.launch { settingsPreferences.setShowHiddenFolders(true) }
                }
            } else {
                scope.launch { settingsPreferences.setShowHiddenFolders(enabled) }
            }
        },
        onSetRecycleBinEnabled = { enabled ->
            scope.launch {
                settingsPreferences.setRecycleBinEnabled(enabled)
                settingsPreferences.setFeatureEnabled(AppFeature.RECYCLE_BIN, enabled)
            }
        },
        onSetFeatureGroupEnabled = { features, enabled ->
            scope.launch { settingsPreferences.setFeatureGroupEnabled(features, enabled) }
        },
        onUseDefaultExportFolder = {
            scope.launch { settingsPreferences.resetExportDestinationToDefault() }
        },
        onPickCustomExportFolder = {
            folderPickerLauncher.launch(null)
        },
        onFinish = {
            scope.launch {
                settingsPreferences.setHasCompletedSetup(true)
                onCompleted()
            }
        },
        onOpenAddServer = onOpenAddServer
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SetupWizardContent(
    settings: AppSettings,
    permissionState: GalleryPermissionState,
    initialStep: Int = 0,
    onSkipForDefaults: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSetShowHiddenFolders: (Boolean) -> Unit,
    onSetRecycleBinEnabled: (Boolean) -> Unit,
    onSetFeatureGroupEnabled: (Set<AppFeature>, Boolean) -> Unit,
    onUseDefaultExportFolder: () -> Unit,
    onPickCustomExportFolder: () -> Unit,
    onFinish: () -> Unit,
    onNomediaSafTreePicked: (Uri) -> Unit = {},
    onOpenAddServer: (() -> Unit)? = null
) {
    var currentStep by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 2)) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.setup_title_step, currentStep + 1, 3),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    TextButton(
                        onClick = onSkipForDefaults,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.setup_skip_defaults),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            LinearProgressIndicator(
                progress = { (currentStep + 1) / 3f },
                modifier = Modifier.fillMaxWidth()
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (currentStep) {
                    0 -> StepWelcomeAndPermissions(
                        permissionState = permissionState,
                        onRequestPermissions = onRequestPermissions,
                        onOpenAppSettings = onOpenAppSettings
                    )
                    1 -> StepFeatureOverviewCards(
                        settings = settings,
                        onSetShowHiddenFolders = onSetShowHiddenFolders,
                        onSetRecycleBinEnabled = onSetRecycleBinEnabled,
                        onSetFeatureGroupEnabled = onSetFeatureGroupEnabled,
                        onNomediaSafTreePicked = onNomediaSafTreePicked
                    )
                    else -> StepExportDestination(
                        settings = settings,
                        onUseDefaultExportFolder = onUseDefaultExportFolder,
                        onPickCustomExportFolder = onPickCustomExportFolder,
                        onOpenAddServer = onOpenAddServer
                    )
                }
            }

            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (currentStep > 0) {
                        OutlinedButton(
                            onClick = { currentStep-- },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_back))
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (currentStep < 2) {
                        Button(
                            onClick = { currentStep++ },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_continue))
                        }
                    } else {
                        Button(
                            onClick = onFinish,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.setup_finish_open_gallery))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepWelcomeAndPermissions(
    permissionState: GalleryPermissionState,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    val fullAppName = stringResource(R.string.app_name)
    Text(
        text = stringResource(R.string.setup_welcome_title, fullAppName),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold
    )
    Text(
        text = stringResource(R.string.setup_welcome_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val displayLocale = remember(configuration) {
        configuration.locales.get(0) ?: Locale.getDefault()
    }
    val localeOptions = remember(context) { AppLocaleController.availableOptions(context) }
    var currentLocaleTag by remember { mutableStateOf(AppLocaleController.currentAppLocaleTag(context)) }
    var showLanguagePicker by remember { mutableStateOf(false) }
    val selectedOptionTag = remember(currentLocaleTag, localeOptions) {
        AppLocaleController.resolveSelectedOptionTag(currentLocaleTag, localeOptions)
    }
    val activeOption = localeOptions.firstOrNull { it.tag == selectedOptionTag }
    val activeLanguageLabel = activeOption?.label?.asString()
        ?: currentLocaleTag.ifBlank { stringResource(R.string.settings_language_system_default) }
    val activeLanguageSubtitle = activeOption?.takeIf { it.tag.isNotBlank() }?.let { opt ->
        stringResource(
            R.string.settings_language_subtitle_format,
            AppLocaleController.localizedSubtitle(opt, displayLocale),
            opt.tag
        )
    } ?: stringResource(R.string.settings_language_system_default_sub)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.setup_language_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.setup_language_card_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_language_current, activeLanguageLabel),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = activeLanguageSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { showLanguagePicker = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Text(stringResource(R.string.settings_language_choose_btn))
            }
        }
    }

    if (showLanguagePicker) {
        AppLanguagePickerSheet(
            options = localeOptions,
            selectedTag = selectedOptionTag,
            onSelectOption = { option ->
                showLanguagePicker = false
                AppLocaleController.setAppLocaleTag(context, option.tag)
                currentLocaleTag = AppLocaleController.currentAppLocaleTag(context)
            },
            onDismiss = { showLanguagePicker = false }
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.setup_media_access_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = stringResource(R.string.setup_media_access_body, fullAppName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val statusText = when (permissionState) {
                GalleryPermissionState.FULL_ACCESS -> stringResource(R.string.setup_perm_full)
                GalleryPermissionState.PARTIAL_ACCESS -> stringResource(R.string.setup_perm_partial)
                GalleryPermissionState.DENIED -> stringResource(R.string.setup_perm_denied)
            }
            Surface(
                color = if (permissionState == GalleryPermissionState.FULL_ACCESS) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (permissionState == GalleryPermissionState.FULL_ACCESS) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (permissionState == GalleryPermissionState.FULL_ACCESS) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    )
                }
            }

            if (permissionState != GalleryPermissionState.FULL_ACCESS) {
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(
                            if (permissionState == GalleryPermissionState.PARTIAL_ACCESS) {
                                R.string.setup_grant_full_access
                            } else {
                                R.string.setup_grant_permissions
                            }
                        )
                    )
                }
                OutlinedButton(
                    onClick = onOpenAppSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.setup_open_app_settings))
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.setup_offline_defaults_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(
                        R.string.setup_offline_defaults_body,
                        ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH,
                        ExportDestinationManager.DEFAULT_AUDIO_RELATIVE_PATH
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private data class WizardFeatureCardSpec(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val checked: Boolean,
    val onToggle: (Boolean) -> Unit
)

@Composable
private fun StepFeatureOverviewCards(
    settings: AppSettings,
    onSetShowHiddenFolders: (Boolean) -> Unit,
    onSetRecycleBinEnabled: (Boolean) -> Unit,
    onSetFeatureGroupEnabled: (Set<AppFeature>, Boolean) -> Unit,
    onNomediaSafTreePicked: (Uri) -> Unit = {}
) {
    Text(
        text = stringResource(R.string.setup_customize_title),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold
    )
    Text(
        text = stringResource(R.string.setup_customize_subtitle),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    val cards = listOf(
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_hidden_folders_title),
            subtitle = stringResource(R.string.setup_card_hidden_folders_sub),
            icon = Icons.Default.Visibility,
            checked = settings.showHiddenFolders,
            onToggle = onSetShowHiddenFolders
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_video_audio_title),
            subtitle = stringResource(R.string.setup_card_video_audio_sub),
            icon = Icons.Default.Movie,
            checked = VIDEO_AUDIO_STUDIO_GROUP.any { settings.isFeatureVisible(it) },
            onToggle = { enabled -> onSetFeatureGroupEnabled(VIDEO_AUDIO_STUDIO_GROUP, enabled) }
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_player_title),
            subtitle = stringResource(R.string.setup_card_player_sub),
            icon = Icons.Default.MusicNote,
            checked = PLAYER_TRACKER_GROUP.any { settings.isFeatureVisible(it) },
            onToggle = { enabled -> onSetFeatureGroupEnabled(PLAYER_TRACKER_GROUP, enabled) }
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_photo_title),
            subtitle = stringResource(R.string.setup_card_photo_sub),
            icon = Icons.Default.Layers,
            checked = PHOTO_LAYER_GROUP.any { settings.isFeatureVisible(it) },
            onToggle = { enabled -> onSetFeatureGroupEnabled(PHOTO_LAYER_GROUP, enabled) }
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_repair_title),
            subtitle = stringResource(R.string.setup_card_repair_sub),
            icon = Icons.Default.Healing,
            checked = REPAIR_SCANNER_GROUP.any { settings.isFeatureVisible(it) },
            onToggle = { enabled -> onSetFeatureGroupEnabled(REPAIR_SCANNER_GROUP, enabled) }
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_local_ai_title),
            subtitle = stringResource(R.string.setup_card_local_ai_sub),
            icon = Icons.Default.AutoAwesome,
            checked = LOCAL_AI_GROUP.any { settings.isFeatureVisible(it) },
            onToggle = { enabled -> onSetFeatureGroupEnabled(LOCAL_AI_GROUP, enabled) }
        ),
        WizardFeatureCardSpec(
            title = stringResource(R.string.setup_card_recycle_bin_title),
            subtitle = pluralStringResource(
                R.plurals.setup_recycle_bin_card_subtitle,
                settings.recycleBinRetentionDays,
                settings.recycleBinRetentionDays
            ),
            icon = Icons.Default.DeleteOutline,
            checked = settings.isRecycleBinActive,
            onToggle = onSetRecycleBinEnabled
        )
    )

    cards.forEachIndexed { index, card ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = card.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = card.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = card.checked,
                    onCheckedChange = card.onToggle
                )
            }
        }
        // Opt-in step: Android 11+ needs All-files access (or a SAF tree) to see `.nomedia` folders.
        if (index == 0 && settings.showHiddenFolders && settings.isHiddenFoldersFeatureEnabled) {
            HiddenFoldersAccessBanner(
                hiddenFoldersEnabled = true,
                onAccessMayHaveChanged = {},
                onSafTreePicked = onNomediaSafTreePicked
            )
        }
    }
}

@Composable
private fun StepExportDestination(
    settings: AppSettings,
    onUseDefaultExportFolder: () -> Unit,
    onPickCustomExportFolder: () -> Unit,
    onOpenAddServer: (() -> Unit)? = null
) {
    val hasCustom = !settings.customExportTreeUri.isNullOrBlank()

    Text(
        text = stringResource(R.string.setup_export_title),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold
    )
    Text(
        text = stringResource(R.string.setup_export_subtitle),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (!hasCustom) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.setup_default_folders_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(
                    R.string.setup_default_folders_paths,
                    ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH,
                    ExportDestinationManager.DEFAULT_AUDIO_RELATIVE_PATH
                ),
                style = MaterialTheme.typography.bodySmall
            )
            if (hasCustom) {
                OutlinedButton(
                    onClick = onUseDefaultExportFolder,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_use_default_save_folders))
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (hasCustom) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Text(
                    text = stringResource(R.string.setup_custom_folder_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = if (hasCustom) {
                    stringResource(
                        R.string.setup_custom_folder_active,
                        settings.customExportDisplayName ?: stringResource(R.string.common_custom_folder_fallback)
                    )
                } else {
                    stringResource(R.string.setup_custom_folder_prompt)
                },
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = onPickCustomExportFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    stringResource(
                        if (hasCustom) R.string.common_change_save_folder else R.string.common_choose_save_folder
                    )
                )
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.setup_filename_template_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(
                    R.string.setup_filename_template_summary,
                    settings.exportFilenameTemplate,
                    stringResource(settings.exportCollisionRule.labelRes)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.setup_filename_template_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (onOpenAddServer != null && settings.hasAnyVisibleRemoteStorageFeature()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.setup_connect_nas_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.setup_connect_nas_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = onOpenAddServer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.setup_connect_nas_cta))
                }
            }
        }
    }
}

private val VIDEO_AUDIO_STUDIO_GROUP: Set<AppFeature> = setOf(
    AppFeature.MEDIA_STUDIO,
    AppFeature.STUDIO_TOOLS_HUB,
    AppFeature.MOVIE_AUDIO_LEVELER,
    AppFeature.CUSTOM_FFMPEG_CONSOLE,
    AppFeature.TRIM,
    AppFeature.SPLIT,
    AppFeature.MERGE,
    AppFeature.CONVERT_COMPRESS,
    AppFeature.EXTRACT_AUDIO,
    AppFeature.CROP_ROTATE_ASPECT,
    AppFeature.SPEED_AUDIO_REPLACE,
    AppFeature.FRAME_GRAB,
    AppFeature.STABILIZE_VIDEO,
    AppFeature.GIF_WEBP,
    AppFeature.AUDIO_LAB,
    AppFeature.REVERSE_VIDEO,
    AppFeature.SUBTITLES,
    AppFeature.LEGACY_CONTAINERS,
    AppFeature.TRACKS_AUDIO_SYNC,
    AppFeature.METADATA_TAGS
)

private val LOCAL_AI_GROUP: Set<AppFeature> = setOf(
    AppFeature.LOCAL_AI_MODEL_MANAGER,
    AppFeature.LOCAL_AI_BG_REMOVER,
    AppFeature.LOCAL_AI_MAGIC_ERASER,
    AppFeature.LOCAL_AI_UPSCALER_FACE,
    AppFeature.LOCAL_AI_OCR,
    AppFeature.LOCAL_AI_AUTO_TAGGING,
    AppFeature.AI_IMAGE_ENHANCER,
    AppFeature.AI_SUBTITLES_STEMS
)

private val PLAYER_TRACKER_GROUP: Set<AppFeature> = setOf(
    AppFeature.UNIVERSAL_PLAYER,
    AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER,
    AppFeature.PIP_PLAYBACK,
    AppFeature.BACKGROUND_AUDIO,
    AppFeature.MANUAL_DECODER_OVERRIDE,
    AppFeature.DLNA_CASTING
)

private val PHOTO_LAYER_GROUP: Set<AppFeature> = setOf(
    AppFeature.BATCH_IMAGE,
    AppFeature.PHOTO_SLIDESHOW,
    AppFeature.LAYER_COLLAGE_STUDIO,
    AppFeature.RAW_LUT_STUDIO,
    AppFeature.COLLAGE_MAKER,
    AppFeature.IMAGE_STITCH_SPLIT,
    AppFeature.BATCH_WATERMARK_BORDER,
    AppFeature.SVG_ANIMATED_FRAME_TOOLS,
    AppFeature.COLOR_QR_TOOLS,
    AppFeature.MOTION_PHOTO_EXTRACTOR
)

private val REPAIR_SCANNER_GROUP: Set<AppFeature> = setOf(
    AppFeature.MEDIA_REPAIR,
    AppFeature.HEALTH_SCANNER,
    AppFeature.BATCH_RENAME,
    AppFeature.INSPECTOR
)

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun SetupWizardStep1Preview() {
    _1337VideoEditorTheme {
        SetupWizardContent(
            settings = AppSettings(),
            permissionState = GalleryPermissionState.DENIED,
            initialStep = 0,
            onSkipForDefaults = {},
            onRequestPermissions = {},
            onOpenAppSettings = {},
            onSetShowHiddenFolders = {},
            onSetRecycleBinEnabled = {},
            onSetFeatureGroupEnabled = { _, _ -> },
            onUseDefaultExportFolder = {},
            onPickCustomExportFolder = {},
            onFinish = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun SetupWizardStep2Preview() {
    _1337VideoEditorTheme {
        SetupWizardContent(
            settings = AppSettings(),
            permissionState = GalleryPermissionState.FULL_ACCESS,
            initialStep = 1,
            onSkipForDefaults = {},
            onRequestPermissions = {},
            onOpenAppSettings = {},
            onSetShowHiddenFolders = {},
            onSetRecycleBinEnabled = {},
            onSetFeatureGroupEnabled = { _, _ -> },
            onUseDefaultExportFolder = {},
            onPickCustomExportFolder = {},
            onFinish = {}
        )
    }
}
