package com.danielsapps.suite1337.ui.remote.onboarding

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import kotlinx.coroutines.launch

private enum class OnboardingPickerStep {
    GROUPS,
    CLOUD_SUBPICKER,
    SELF_HOSTED_SUBPICKER,
    FORM
}

/**
 * Guided Root Explorer-style Add / Edit Server dialog with:
 * - Step 1: Service picker filtered by `settings.hiddenFeatureIds`
 * - Step 2: Clutter-free form (bare IP/hostname autofill, live Display Name mirroring,
 *   live preview `StatusBadgeChip`, collapsed "Advanced Options", `SCAN` / `CANCEL` / `OK`)
 * - Fast `2s` connection test with offline "Save Anyway (Connect When Reachable)" fallback
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuidedAddServerDialog(
    controller: GuidedAddServerController,
    settings: AppSettings,
    initialServiceId: RemoteServiceId? = null,
    existingConfig: RemoteServiceConfig? = null,
    existingProfileId: String? = null,
    forcePrimarySlot: Boolean = false,
    onDismiss: () -> Unit,
    onSaved: (GuidedSaveOutcome) -> Unit,
    onStartNextcloudBrowserLogin: ((RemoteServiceConfig) -> Unit)? = null,
    onOpenOAuthCloudSettings: ((RemoteServiceId) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val lanPermissionGate = rememberLocalNetworkPermissionGate()
    val startInForm = existingConfig != null || initialServiceId != null
    var step by remember {
        mutableStateOf(if (startInForm) OnboardingPickerStep.FORM else OnboardingPickerStep.GROUPS)
    }
    var draft by remember(existingConfig, existingProfileId, initialServiceId) {
        mutableStateOf(
            when {
                existingConfig != null -> GuidedServerDraft.fromExisting(
                    config = existingConfig,
                    profileId = existingProfileId,
                    forcePrimarySlot = forcePrimarySlot
                )
                initialServiceId != null -> GuidedServerDraft(
                    serviceId = initialServiceId,
                    forcePrimarySlot = forcePrimarySlot
                )
                else -> GuidedServerDraft(forcePrimarySlot = forcePrimarySlot)
            }
        )
    }
    var showPassword by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var showScanSheet by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var inlineError by remember { mutableStateOf<String?>(null) }
    var unreachablePrompt by remember { mutableStateOf<GuidedSaveOutcome.UnreachablePromptSaveAnyway?>(null) }

    val errHostRequired = stringResource(R.string.onboarding_error_host_required)
    val errS3Required = stringResource(R.string.onboarding_error_s3_required)
    val errCredsRequired = stringResource(R.string.onboarding_error_creds_required)

    val visibleCloudServices = remember(settings) {
        listOf(
            RemoteServiceId.GOOGLE_DRIVE,
            RemoteServiceId.DROPBOX,
            RemoteServiceId.ONEDRIVE,
            RemoteServiceId.BOX,
            RemoteServiceId.S3
        ).filter { svc -> svc.featureIds.all { settings.isFeatureIdVisible(it) } }
    }
    val visibleSelfHostedServices = remember(settings) {
        listOf(
            RemoteServiceId.IMMICH,
            RemoteServiceId.JELLYFIN,
            RemoteServiceId.NAVIDROME,
            RemoteServiceId.AUDIOBOOKSHELF,
            RemoteServiceId.PAPERLESS_NGX,
            RemoteServiceId.OPDS,
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER
        ).filter { svc -> svc.featureIds.all { settings.isFeatureIdVisible(it) } }
    }

    if (showScanSheet) {
        val savedTier1Hints = remember(controller) { controller.savedTier1EndpointsSnapshot() }
        LanScanDiscoverySheet(
            serviceId = draft.serviceId,
            currentServerInput = draft.serverInput,
            savedTier1Endpoints = savedTier1Hints,
            onServerSelected = { discovered ->
                val (mirrored, nextAuto) = SmartEndpointNormalizer.mirrorDisplayName(
                    rawHostInput = discovered.displayName.ifBlank { discovered.host },
                    currentDisplayName = draft.displayName,
                    lastAutoDisplayName = draft.lastAutoDisplayName
                )
                draft = draft.copy(
                    serverInput = discovered.host,
                    displayName = mirrored,
                    lastAutoDisplayName = nextAuto,
                    customPortText = if (
                        discovered.port > 0 &&
                        discovered.port != SmartEndpointNormalizer.primaryDefaultPort(draft.serviceId)
                    ) {
                        discovered.port.toString()
                    } else {
                        draft.customPortText
                    }
                )
                inlineError = null
                showScanSheet = false
            },
            onDismiss = { showScanSheet = false }
        )
    }

    unreachablePrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { unreachablePrompt = null },
            title = { Text(stringResource(R.string.onboarding_unreachable_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.onboarding_unreachable_body,
                        prompt.probeTarget,
                        prompt.reason
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val saved = controller.saveAnyway(
                                existingProfileId = draft.existingProfileId,
                                config = prompt.pendingConfig,
                                forcePrimarySlot = draft.forcePrimarySlot
                            )
                            unreachablePrompt = null
                            onSaved(saved)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_save_anyway))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { unreachablePrompt = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_cancel))
                }
            }
        )
    }

    AlertDialog(
        onDismissRequest = { if (!isTesting) onDismiss() },
        title = {
            val titleRes = if (existingConfig != null) {
                R.string.onboarding_edit_server_title
            } else {
                R.string.onboarding_add_server_title
            }
            Text(
                text = if (step == OnboardingPickerStep.FORM) {
                    draft.serviceId.displayName
                } else {
                    stringResource(titleRes)
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (step) {
                    OnboardingPickerStep.GROUPS -> {
                        GuidedServerGroupsPicker(
                            settings = settings,
                            visibleCloudServices = visibleCloudServices,
                            visibleSelfHostedServices = visibleSelfHostedServices,
                            onSelectDirectService = { svc ->
                                draft = GuidedServerDraft(svc, forcePrimarySlot = forcePrimarySlot)
                                step = OnboardingPickerStep.FORM
                            },
                            onOpenCloudSubpicker = { step = OnboardingPickerStep.CLOUD_SUBPICKER },
                            onOpenSelfHostedSubpicker = { step = OnboardingPickerStep.SELF_HOSTED_SUBPICKER }
                        )
                    }

                    OnboardingPickerStep.CLOUD_SUBPICKER -> {
                        GuidedCloudSubpicker(
                            visibleCloudServices = visibleCloudServices,
                            onSelectService = { svc ->
                                if (svc.isOAuthConsumerCloud && onOpenOAuthCloudSettings != null) {
                                    onDismiss()
                                    onOpenOAuthCloudSettings(svc)
                                } else {
                                    draft = GuidedServerDraft(svc, forcePrimarySlot = forcePrimarySlot)
                                    step = OnboardingPickerStep.FORM
                                }
                            }
                        )
                    }

                    OnboardingPickerStep.SELF_HOSTED_SUBPICKER -> {
                        GuidedSelfHostedSubpicker(
                            visibleSelfHostedServices = visibleSelfHostedServices,
                            onSelectService = { svc ->
                                draft = GuidedServerDraft(svc, forcePrimarySlot = forcePrimarySlot)
                                step = OnboardingPickerStep.FORM
                            }
                        )
                    }

                    OnboardingPickerStep.FORM -> {
                        val svc = draft.serviceId
                        if (svc.isOAuthConsumerCloud) {
                            Text(
                                text = svc.subtitle,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenOAuthCloudSettings?.invoke(svc)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.onboarding_btn_open_oauth_settings))
                            }
                        } else {
                            val portOverride = draft.customPortText.trim().toIntOrNull()?.takeIf { it in 1..65535 }
                            val previewNorm = if (draft.serverInput.isNotBlank()) {
                                SmartEndpointNormalizer.normalize(
                                    serviceId = svc,
                                    rawInput = draft.serverInput,
                                    tier = 1,
                                    ftpsImplicitTls = draft.ftpsImplicitTls,
                                    customPortOverride = portOverride
                                )
                            } else null

                            OutlinedTextField(
                                value = draft.displayName,
                                onValueChange = { draft = draft.copy(displayName = it) },
                                label = { Text(stringResource(R.string.onboarding_field_display_name)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = draft.serverInput,
                                onValueChange = { raw ->
                                    val (mirrored, nextAuto) = SmartEndpointNormalizer.mirrorDisplayName(
                                        rawHostInput = raw,
                                        currentDisplayName = draft.displayName,
                                        lastAutoDisplayName = draft.lastAutoDisplayName
                                    )
                                    draft = draft.copy(
                                        serverInput = raw,
                                        displayName = mirrored,
                                        lastAutoDisplayName = nextAuto
                                    )
                                    inlineError = null
                                },
                                label = { Text(stringResource(R.string.onboarding_field_server)) },
                                placeholder = {
                                    Text(
                                        stringResource(
                                            if (svc == RemoteServiceId.SMB) {
                                                R.string.onboarding_field_server_placeholder_smb
                                            } else {
                                                R.string.onboarding_field_server_placeholder_generic
                                            }
                                        )
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            if (previewNorm != null && previewNorm.isValid) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    StatusBadgeChip(
                                        text = stringResource(
                                            R.string.onboarding_preview_prefix,
                                            previewNorm.displayPreviewUrl
                                        ),
                                        maxLines = 2
                                    )
                                }
                            }

                            if (svc == RemoteServiceId.NEXTCLOUD) {
                                Text(
                                    text = stringResource(R.string.onboarding_nextcloud_dav_auto),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (onStartNextcloudBrowserLogin != null) {
                                    OutlinedButton(
                                        onClick = {
                                            val cfg = draft.buildNormalizedConfig(existingConfig)
                                            onDismiss()
                                            onStartNextcloudBrowserLogin(cfg)
                                        },
                                        enabled = draft.serverInput.isNotBlank(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.onboarding_btn_nextcloud_browser_login))
                                    }
                                }
                            }

                            if (svc == RemoteServiceId.S3) {
                                OutlinedTextField(
                                    value = draft.s3BucketName,
                                    onValueChange = { draft = draft.copy(s3BucketName = it) },
                                    label = { Text(stringResource(R.string.onboarding_field_s3_bucket)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (svc == RemoteServiceId.SMB ||
                                svc == RemoteServiceId.SFTP ||
                                svc == RemoteServiceId.FTPS ||
                                svc == RemoteServiceId.WEBDAV
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.onboarding_guest_anonymous_toggle),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    SuiteSwitch(
                                        checked = draft.guestAnonymous,
                                        onCheckedChange = { draft = draft.copy(guestAnonymous = it) }
                                    )
                                }
                            }

                            val showUserPass = !draft.guestAnonymous && (
                                svc == RemoteServiceId.SMB ||
                                    svc == RemoteServiceId.SFTP ||
                                    svc == RemoteServiceId.FTPS ||
                                    svc == RemoteServiceId.WEBDAV ||
                                    svc == RemoteServiceId.NEXTCLOUD ||
                                    svc == RemoteServiceId.S3 ||
                                    svc == RemoteServiceId.JELLYFIN ||
                                    svc == RemoteServiceId.AUDIOBOOKSHELF ||
                                    svc == RemoteServiceId.NAVIDROME ||
                                    svc == RemoteServiceId.OPDS ||
                                    svc == RemoteServiceId.PAPERLESS_NGX
                                )

                            if (showUserPass) {
                                OutlinedTextField(
                                    value = draft.username,
                                    onValueChange = { draft = draft.copy(username = it) },
                                    label = {
                                        Text(
                                            stringResource(
                                                if (svc == RemoteServiceId.S3) {
                                                    R.string.onboarding_field_s3_access_key
                                                } else {
                                                    R.string.onboarding_field_user_id
                                                }
                                            )
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = draft.password,
                                    onValueChange = { draft = draft.copy(password = it) },
                                    label = {
                                        Text(
                                            stringResource(
                                                if (svc == RemoteServiceId.S3) {
                                                    R.string.onboarding_field_s3_secret_key
                                                } else {
                                                    R.string.onboarding_field_password
                                                }
                                            )
                                        )
                                    },
                                    singleLine = true,
                                    visualTransformation = if (showPassword) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailingIcon = {
                                        IconButton(onClick = { showPassword = !showPassword }) {
                                            Icon(
                                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = stringResource(
                                                    if (showPassword) {
                                                        R.string.onboarding_hide_password_cd
                                                    } else {
                                                        R.string.onboarding_show_password_cd
                                                    }
                                                )
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if (svc != RemoteServiceId.SMB &&
                                svc != RemoteServiceId.SFTP &&
                                svc != RemoteServiceId.FTPS &&
                                svc != RemoteServiceId.S3 &&
                                svc != RemoteServiceId.NEXTCLOUD
                            ) {
                                OutlinedTextField(
                                    value = draft.apiKeyOrToken,
                                    onValueChange = { draft = draft.copy(apiKeyOrToken = it) },
                                    label = { Text(stringResource(R.string.onboarding_field_api_token)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            // Collapsed Advanced Options
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { advancedExpanded = !advancedExpanded },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.onboarding_advanced_options),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Icon(
                                    imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            AnimatedVisibility(visible = advancedExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (svc == RemoteServiceId.SMB) {
                                        OutlinedTextField(
                                            value = draft.smbDomain,
                                            onValueChange = { draft = draft.copy(smbDomain = it) },
                                            label = { Text(stringResource(R.string.onboarding_field_domain_workgroup)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = draft.optionalShare,
                                            onValueChange = { draft = draft.copy(optionalShare = it) },
                                            label = { Text(stringResource(R.string.onboarding_field_optional_share)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        OutlinedTextField(
                                            value = draft.optionalSubPath,
                                            onValueChange = { draft = draft.copy(optionalSubPath = it) },
                                            label = { Text(stringResource(R.string.onboarding_field_remote_root_path)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    if (svc == RemoteServiceId.FTPS) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = stringResource(R.string.onboarding_ftps_implicit_toggle),
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.weight(1f)
                                            )
                                            SuiteSwitch(
                                                checked = draft.ftpsImplicitTls,
                                                onCheckedChange = { draft = draft.copy(ftpsImplicitTls = it) }
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = draft.customPortText,
                                        onValueChange = { v ->
                                            draft = draft.copy(customPortText = v.filter { it.isDigit() }.take(5))
                                        },
                                        label = { Text(stringResource(R.string.onboarding_field_custom_port)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = draft.tier2RemoteUrl,
                                        onValueChange = { draft = draft.copy(tier2RemoteUrl = it) },
                                        label = { Text(stringResource(R.string.onboarding_field_tier2_remote_url)) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (svc.supportsTwoTier) {
                                        OutlinedTextField(
                                            value = draft.wolMacAddress,
                                            onValueChange = { draft = draft.copy(wolMacAddress = it) },
                                            label = { Text(stringResource(R.string.servers_wol_mac_label)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        OutlinedTextField(
                                            value = draft.wolBroadcastAddress,
                                            onValueChange = { draft = draft.copy(wolBroadcastAddress = it) },
                                            label = { Text(stringResource(R.string.servers_wol_broadcast_label)) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }

                            inlineError?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }

                            if (isTesting) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text(
                                        text = stringResource(R.string.onboarding_testing_connection),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (step == OnboardingPickerStep.FORM && !draft.serviceId.isOAuthConsumerCloud) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    TextButton(
                        onClick = { lanPermissionGate.runOrRequest { showScanSheet = true } },
                        enabled = !isTesting,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.onboarding_btn_scan))
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isTesting,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.onboarding_btn_cancel))
                    }
                    TextButton(
                        onClick = {
                            val runTestAndSave = {
                                isTesting = true
                                inlineError = null
                                scope.launch {
                                    val outcome = controller.testAndSave(draft, existingConfig)
                                    isTesting = false
                                    when (outcome) {
                                        is GuidedSaveOutcome.ValidationError -> {
                                            inlineError = when (outcome.messageKey) {
                                                ValidationErrorKind.HOST_REQUIRED -> errHostRequired
                                                ValidationErrorKind.S3_REQUIRED -> errS3Required
                                                ValidationErrorKind.CREDS_REQUIRED -> errCredsRequired
                                            }
                                        }
                                        is GuidedSaveOutcome.UnreachablePromptSaveAnyway -> {
                                            unreachablePrompt = outcome
                                        }
                                        is GuidedSaveOutcome.ConnectedAndSaved,
                                        is GuidedSaveOutcome.SavedOffline -> {
                                            onSaved(outcome)
                                        }
                                    }
                                }
                                Unit
                            }
                            val needsLan = LocalNetworkPermissionCoordinator.isNonLoopbackLanHost(draft.serverInput) ||
                                (draft.serviceId == RemoteServiceId.SMB && draft.tier2RemoteUrl.isBlank())
                            if (needsLan) lanPermissionGate.runOrRequest(runTestAndSave) else runTestAndSave()
                        },
                        enabled = !isTesting,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.onboarding_btn_ok))
                    }
                }
            }
        },
        dismissButton = {
            if (step != OnboardingPickerStep.FORM || draft.serviceId.isOAuthConsumerCloud) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (step != OnboardingPickerStep.GROUPS && !startInForm) {
                        TextButton(
                            onClick = { step = OnboardingPickerStep.GROUPS },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.onboarding_btn_back))
                        }
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.onboarding_btn_cancel))
                    }
                }
            } else if (!startInForm) {
                TextButton(
                    onClick = { step = OnboardingPickerStep.GROUPS },
                    enabled = !isTesting,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_back))
                }
            }
        }
    )
}
