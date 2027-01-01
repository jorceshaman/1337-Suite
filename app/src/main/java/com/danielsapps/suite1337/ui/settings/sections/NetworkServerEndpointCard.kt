package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.activity.ServiceQuotaCard
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.remote.onboarding.LanScanDiscoverySheet
import com.danielsapps.suite1337.ui.settings.displayNameRes
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.launch

private const val S3_GIB_BYTES = 1024L * 1024L * 1024L
private val KEYLESS_LAN_SERVICES = setOf(
    RemoteServiceId.IOPAINT, RemoteServiceId.SNAPOTTER, RemoteServiceId.COMFYUI,
    RemoteServiceId.SD_WEBUI_FORGE, RemoteServiceId.FASTER_WHISPER, RemoteServiceId.SELF_HOSTED_LLM,
    RemoteServiceId.OPENAI_COMPATIBLE, RemoteServiceId.SMB, RemoteServiceId.FTPS, RemoteServiceId.WEBDAV, RemoteServiceId.OPDS
)
private val STORAGE_FIELD_SERVICES = setOf(
    RemoteServiceId.SMB, RemoteServiceId.SFTP, RemoteServiceId.FTPS, RemoteServiceId.WEBDAV,
    RemoteServiceId.NEXTCLOUD, RemoteServiceId.GOOGLE_DRIVE, RemoteServiceId.DROPBOX,
    RemoteServiceId.ONEDRIVE, RemoteServiceId.BOX, RemoteServiceId.S3
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServiceEndpointEditorCard(
    config: RemoteServiceConfig,
    endpointSnapshot: EndpointResolutionSnapshot?,
    quotaSnapshot: ServiceQuotaSnapshot?,
    diagnosticReport: TwoTierDiagnosticReport?,
    isTesting: Boolean,
    oauthRedirectUri: String,
    onSave: (RemoteServiceConfig) -> Unit,
    onTestConnection: (RemoteServiceConfig) -> Unit,
    onRetryNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    onClearCredentials: () -> Unit,
    onStartOAuthPkceSignIn: ((RemoteServiceConfig) -> Unit)? = null,
    onDisconnectOAuthService: (() -> Unit)? = null,
    settings: AppSettings = AppSettings(),
    navidromeLockoutState: NavidromeAuthLockoutState = NavidromeAuthLockoutState(),
    navidromeCapabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
    navidromeResolvedUser: String? = null,
    navidromeMusicFolders: List<NavidromeMusicFolder> = emptyList(),
    isLoadingNavidromeFolders: Boolean = false,
    onLoadNavidromeFolders: (RemoteServiceConfig) -> Unit = {},
    onManualRetryNavidromeAuth: (RemoteServiceConfig) -> Unit = {},
    onSetNavidromeWifiQuality: (String) -> Unit = {},
    onSetNavidromeRemoteQuality: (String) -> Unit = {},
    onSetStreamReadAheadBufferSec: (Int) -> Unit = {},
    onSetNavidromeOfflineCacheCapGb: (Int) -> Unit = {},
    nextcloudCapabilities: NextcloudCapabilities? = null,
    isNextcloudLoginPolling: Boolean = false,
    onStartNextcloudLoginFlow: ((RemoteServiceConfig) -> Unit)? = null,
    onCancelNextcloudLoginFlow: () -> Unit = {},
    onConnectNextcloudMusicSubsonic: ((RemoteServiceConfig) -> Unit)? = null,
    onOpenNextcloudNotes: (() -> Unit)? = null,
    jellyfinQuickConnectCode: String? = null,
    isJellyfinQuickConnectPolling: Boolean = false,
    isJellyfinSigningIn: Boolean = false,
    onSignInJellyfinByName: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onStartJellyfinQuickConnect: (RemoteServiceConfig) -> Unit = {},
    onCancelJellyfinQuickConnect: () -> Unit = {},
    onSetJellyfinRemoteMaxBitrateMbps: (Int) -> Unit = {},
    onSetJellyfinRemoteMaxResolutionHeight: (Int) -> Unit = {},
    onSetJellyfinOfflineCacheCapGb: (Int) -> Unit = {},
    isAudiobookshelfSigningIn: Boolean = false,
    onSignInAudiobookshelf: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onSetAudiobookshelfOfflineCacheCapGb: (Int) -> Unit = {}
) {
    val id = config.serviceId
    var expanded by remember(id) { mutableStateOf(false) }
    var enabled by remember(id, config.isEnabled) { mutableStateOf(config.isEnabled) }
    var tier1Url by remember(id, config.tier1LocalUrl) { mutableStateOf(config.tier1LocalUrl) }
    var tier2Url by remember(id, config.tier2HostedUrl) { mutableStateOf(config.tier2HostedUrl) }
    var apiKey by remember(id, config.apiKeyOrToken) { mutableStateOf(config.apiKeyOrToken) }
    var username by remember(id, config.username) { mutableStateOf(config.username) }
    var password by remember(id, config.password) { mutableStateOf(config.password) }
    var shareOrDomain by remember(id, config.domainOrShare) { mutableStateOf(config.domainOrShare) }
    var smbDomain by remember(id, config.smbDomain) { mutableStateOf(config.smbDomain) }
    var showLanScanSheet by remember(id) { mutableStateOf(false) }
    var remoteRootPath by remember(id, config.remoteRootPath) { mutableStateOf(config.remoteRootPath) }
    var sshPrivateKeyPem by remember(id, config.sshPrivateKeyPem) { mutableStateOf(config.sshPrivateKeyPem) }
    var sshPrivateKeyPassphrase by remember(id, config.sshPrivateKeyPassphrase) { mutableStateOf(config.sshPrivateKeyPassphrase) }
    var pinnedHostFingerprint by remember(id, config.pinnedHostFingerprint) { mutableStateOf(config.pinnedHostFingerprint) }
    var ftpsImplicitTls by remember(id, config.ftpsImplicitTls) { mutableStateOf(config.ftpsImplicitTls) }
    var useClassicalTlsFallback by remember(id, config.useClassicalTlsFallback) { mutableStateOf(config.useClassicalTlsFallback) }
    var useLegacySshKex by remember(id, config.useLegacySshKex) { mutableStateOf(config.useLegacySshKex) }
    var wolMacAddress by remember(id, config.wolMacAddress) { mutableStateOf(config.wolMacAddress) }
    var wolBroadcastAddress by remember(id, config.wolBroadcastAddress) { mutableStateOf(config.wolBroadcastAddress) }
    var wolAutoWakeBeforeJobs by remember(id, config.wolAutoWakeBeforeJobs) { mutableStateOf(config.wolAutoWakeBeforeJobs) }
    var wolBootWaitSecondsText by remember(id, config.wolBootWaitSeconds) { mutableStateOf(config.wolBootWaitSeconds.toString()) }
    var wolStatusText by remember(id) { mutableStateOf<String?>(null) }
    var isWaking by remember(id) { mutableStateOf(false) }
    val wolScope = androidx.compose.runtime.rememberCoroutineScope()
    val wolResources = androidx.compose.ui.platform.LocalResources.current
    val wolLanGate = com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate()
    var smbThumbPackEnabled by remember(id, config.smbThumbPackEnabled) { mutableStateOf(config.smbThumbPackEnabled) }
    var smbWriteThumbPackToShare by remember(id, config.smbWriteThumbPackToShare) { mutableStateOf(config.smbWriteThumbPackToShare) }
    var allowKeylessLocalAuth by remember(id, config.allowKeylessLocalAuth) { mutableStateOf(config.allowKeylessLocalAuth) }
    var modelName by remember(id, config.modelName) { mutableStateOf(config.modelName) }
    var imageModelName by remember(id, config.imageModelName) { mutableStateOf(config.imageModelName) }
    var rpmLimitText by remember(id, config.rpmLimit) { mutableStateOf(config.rpmLimit.toString()) }
    var dailyCapText by remember(id, config.dailyRequestCap) { mutableStateOf(if (config.dailyRequestCap > 0) config.dailyRequestCap.toString() else "") }
    var monthlyReqCapText by remember(id, config.monthlyRequestCap) { mutableStateOf(if (config.monthlyRequestCap > 0) config.monthlyRequestCap.toString() else "") }
    var dailyTokenCapText by remember(id, config.dailyTokenCap) { mutableStateOf(if (config.dailyTokenCap > 0L) config.dailyTokenCap.toString() else "") }
    var monthlyTokenCapText by remember(id, config.monthlyTokenCap) { mutableStateOf(if (config.monthlyTokenCap > 0L) config.monthlyTokenCap.toString() else "") }
    var dailyImgCapText by remember(id, config.dailyImageCallCap) { mutableStateOf(if (config.dailyImageCallCap > 0) config.dailyImageCallCap.toString() else "") }
    var monthlyImgCapText by remember(id, config.monthlyImageCallCap) { mutableStateOf(if (config.monthlyImageCallCap > 0) config.monthlyImageCallCap.toString() else "") }
    var oauthClientId by remember(id, config.oauthClientId) { mutableStateOf(config.oauthClientId) }
    var oauthClientSecret by remember(id, config.oauthClientSecret) { mutableStateOf(config.oauthClientSecret) }
    var oauthTenantId by remember(id, config.oauthTenantId) { mutableStateOf(config.oauthTenantId) }
    var oauthScopes by remember(id, config.oauthScopes) { mutableStateOf(config.oauthScopes) }
    var s3Region by remember(id, config.s3Region) { mutableStateOf(config.s3Region) }
    var s3BucketName by remember(id, config.s3BucketName, config.domainOrShare) { mutableStateOf(if (id == RemoteServiceId.S3) config.effectiveS3Bucket else config.s3BucketName) }
    var s3KeyPrefix by remember(id, config.s3KeyPrefix, config.remoteRootPath) { mutableStateOf(if (id == RemoteServiceId.S3) config.effectiveS3Prefix else config.s3KeyPrefix) }
    var s3ForcePathStyle by remember(id, config.s3ForcePathStyle) { mutableStateOf(config.s3ForcePathStyle) }
    var s3QuotaCapGibText by remember(id, config.s3QuotaLimitBytes) { mutableStateOf(if (config.s3QuotaLimitBytes > 0L) (config.s3QuotaLimitBytes / S3_GIB_BYTES).coerceAtLeast(1L).toString() else "") }
    var s3SessionToken by remember(id, config.s3SessionToken) { mutableStateOf(config.s3SessionToken) }
    var customHeadersRaw by remember(id, config.customHeadersRaw) { mutableStateOf(config.customHeadersRaw) }
    var navidromeMusicFolderId by remember(id, config.navidromeMusicFolderId) { mutableStateOf(config.navidromeMusicFolderId) }
    var showSecret by remember(id) { mutableStateOf(false) }

    fun buildDraftConfig(): RemoteServiceConfig = SmartEndpointNormalizer.normalizeConfig(
        config.copy(
            isEnabled = enabled, tier1LocalUrl = tier1Url, tier2HostedUrl = tier2Url, apiKeyOrToken = apiKey,
            username = username, password = password, domainOrShare = if (id == RemoteServiceId.S3) s3BucketName else shareOrDomain,
            smbDomain = smbDomain, allowKeylessLocalAuth = allowKeylessLocalAuth, modelName = modelName, imageModelName = imageModelName,
            rpmLimit = rpmLimitText.toIntOrNull()?.coerceIn(1, 600) ?: 15,
            dailyRequestCap = dailyCapText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            monthlyRequestCap = monthlyReqCapText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            dailyTokenCap = dailyTokenCapText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            monthlyTokenCap = monthlyTokenCapText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            dailyImageCallCap = dailyImgCapText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            monthlyImageCallCap = monthlyImgCapText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            remoteRootPath = if (id == RemoteServiceId.S3) s3KeyPrefix else remoteRootPath,
            sshPrivateKeyPem = sshPrivateKeyPem, sshPrivateKeyPassphrase = sshPrivateKeyPassphrase,
            pinnedHostFingerprint = pinnedHostFingerprint, ftpsImplicitTls = ftpsImplicitTls,
            useClassicalTlsFallback = useClassicalTlsFallback, useLegacySshKex = useLegacySshKex,
            wolMacAddress = wolMacAddress, wolBroadcastAddress = wolBroadcastAddress,
            wolAutoWakeBeforeJobs = wolAutoWakeBeforeJobs,
            wolBootWaitSeconds = (wolBootWaitSecondsText.toIntOrNull() ?: 45).coerceIn(10, 180),
            smbThumbPackEnabled = smbThumbPackEnabled, smbWriteThumbPackToShare = smbWriteThumbPackToShare,
            oauthClientId = oauthClientId, oauthClientSecret = oauthClientSecret, oauthTenantId = oauthTenantId, oauthScopes = oauthScopes,
            s3Region = s3Region, s3BucketName = s3BucketName, s3KeyPrefix = s3KeyPrefix, s3ForcePathStyle = s3ForcePathStyle,
            s3QuotaLimitBytes = (s3QuotaCapGibText.toLongOrNull()?.coerceAtLeast(0L) ?: 0L) * S3_GIB_BYTES,
            s3SessionToken = s3SessionToken, customHeadersRaw = customHeadersRaw, navidromeMusicFolderId = navidromeMusicFolderId
        )
    )

    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val serviceTitle = stringResource(id.displayNameRes)
            Row(modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(serviceTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val stateSummary = when {
                        !config.isEnabled -> stringResource(R.string.servers_state_disabled)
                        !config.hasSavedCredentials -> stringResource(R.string.servers_state_creds_required)
                        endpointSnapshot != null -> endpointSnapshot.activeLatencyMs?.let { stringResource(R.string.servers_state_with_latency, stringResource(endpointSnapshot.state.labelRes), it) } ?: stringResource(endpointSnapshot.state.labelRes)
                        else -> stringResource(R.string.servers_state_configured)
                    }
                    Text(stateSummary, style = MaterialTheme.typography.bodySmall, color = if (endpointSnapshot?.state == TwoTierConnectionState.UNREACHABLE && config.isEnabled && config.hasSavedCredentials) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, stringResource(if (expanded) R.string.common_collapse else R.string.common_expand))
            }
            if (quotaSnapshot != null) ServiceQuotaCard(quotaSnapshot, onRetryNow, onRecheckLocalIp, compact = true)

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.servers_enable_service, serviceTitle), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        SuiteSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                    if (id != RemoteServiceId.S3 && !id.isOAuthConsumerCloud) {
                        if (id.supportsTwoTier) {
                            if (showLanScanSheet) {
                                LanScanDiscoverySheet(
                                    serviceId = id, currentServerInput = tier1Url,
                                    savedTier1Endpoints = listOfNotNull(config.tier1LocalUrl.takeIf { it.isNotBlank() }),
                                    onServerSelected = { discovered ->
                                        val norm = SmartEndpointNormalizer.normalize(id, discovered.host, tier = 1, customPortOverride = discovered.port.takeIf { it > 0 })
                                        tier1Url = if (norm.isValid) norm.normalizedUrl else discovered.host; showLanScanSheet = false
                                    },
                                    onDismiss = { showLanScanSheet = false }
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(tier1Url, { tier1Url = it }, label = { Text(stringResource(localUrlLabelRes(id))) }, singleLine = true, modifier = Modifier.weight(1f))
                                TextButton(onClick = { showLanScanSheet = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.onboarding_btn_scan)) }
                            }
                            val t1Preview = remember(id, tier1Url, ftpsImplicitTls) {
                                if (tier1Url.isBlank()) null else SmartEndpointNormalizer.normalize(id, tier1Url, tier = 1, ftpsImplicitTls = ftpsImplicitTls).takeIf { it.isValid }
                            }
                            if (t1Preview != null) StatusBadgeChip(text = stringResource(R.string.onboarding_preview_prefix, t1Preview.displayPreviewUrl), maxLines = 2)
                        }
                        OutlinedTextField(tier2Url, { tier2Url = it }, label = { Text(remoteUrlLabel(id)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (id in STORAGE_FIELD_SERVICES) {
                        NetworkStorageServerFields(
                            id, config, settings, enabled, tier1Url, { tier1Url = it }, tier2Url, { tier2Url = it }, username, { username = it }, password, { password = it },
                            apiKey, { apiKey = it }, shareOrDomain, { shareOrDomain = it }, smbDomain, { smbDomain = it },
                            remoteRootPath, { remoteRootPath = it }, sshPrivateKeyPem, { sshPrivateKeyPem = it },
                            sshPrivateKeyPassphrase, { sshPrivateKeyPassphrase = it }, pinnedHostFingerprint, { pinnedHostFingerprint = it },
                            ftpsImplicitTls, { ftpsImplicitTls = it }, useLegacySshKex, { useLegacySshKex = it },
                            smbThumbPackEnabled, { smbThumbPackEnabled = it }, smbWriteThumbPackToShare, { smbWriteThumbPackToShare = it },
                            oauthRedirectUri, oauthClientId, { oauthClientId = it }, oauthClientSecret, { oauthClientSecret = it },
                            oauthTenantId, { oauthTenantId = it }, oauthScopes, { oauthScopes = it }, s3Region, { s3Region = it },
                            s3BucketName, { s3BucketName = it }, s3KeyPrefix, { s3KeyPrefix = it }, s3ForcePathStyle, { s3ForcePathStyle = it },
                            s3QuotaCapGibText, { s3QuotaCapGibText = it }, s3SessionToken, { s3SessionToken = it }, showSecret, { showSecret = !showSecret },
                            nextcloudCapabilities, isNextcloudLoginPolling, onStartNextcloudLoginFlow, onCancelNextcloudLoginFlow, onConnectNextcloudMusicSubsonic, onOpenNextcloudNotes
                        )
                    } else {
                        NetworkMediaServerFields(
                            id, config, settings, username, { username = it }, password, { password = it }, apiKey, { apiKey = it },
                            remoteRootPath, { remoteRootPath = it }, customHeadersRaw, { customHeadersRaw = it },
                            navidromeMusicFolderId, { navidromeMusicFolderId = it }, showSecret, { showSecret = !showSecret },
                            ::buildDraftConfig, navidromeLockoutState, navidromeCapabilities, navidromeResolvedUser,
                            navidromeMusicFolders, isLoadingNavidromeFolders, onLoadNavidromeFolders, onManualRetryNavidromeAuth,
                            onSetNavidromeWifiQuality, onSetNavidromeRemoteQuality, onSetStreamReadAheadBufferSec, onSetNavidromeOfflineCacheCapGb,
                            jellyfinQuickConnectCode, isJellyfinQuickConnectPolling, isJellyfinSigningIn, onSignInJellyfinByName,
                            onStartJellyfinQuickConnect, onCancelJellyfinQuickConnect, onSetJellyfinRemoteMaxBitrateMbps,
                            onSetJellyfinRemoteMaxResolutionHeight, onSetJellyfinOfflineCacheCapGb, isAudiobookshelfSigningIn,
                            onSignInAudiobookshelf, onSetAudiobookshelfOfflineCacheCapGb
                        )
                    }
                    if (id in KEYLESS_LAN_SERVICES) {
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.servers_trusted_lan_host), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                            SuiteSwitch(allowKeylessLocalAuth, { allowKeylessLocalAuth = it })
                        }
                    }
                    if (id == RemoteServiceId.SELF_HOSTED_LLM || id == RemoteServiceId.FASTER_WHISPER) {
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(stringResource(if (id == RemoteServiceId.FASTER_WHISPER) R.string.servers_whisper_default_model else R.string.servers_llm_default_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (id.isCloudByok) {
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(stringResource(if (id == RemoteServiceId.GEMINI_CLOUD) R.string.servers_gemini_text_model else R.string.servers_openai_text_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(imageModelName, { imageModelName = it }, label = { Text(stringResource(if (id == RemoteServiceId.GEMINI_CLOUD) R.string.servers_gemini_image_model else R.string.servers_openai_image_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(rpmLimitText, { rpmLimitText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_rpm_limit)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(dailyCapText, { dailyCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_24h_req)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(monthlyReqCapText, { monthlyReqCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_30d_req)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(dailyTokenCapText, { dailyTokenCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_24h_tokens)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(monthlyTokenCapText, { monthlyTokenCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_30d_tokens)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(dailyImgCapText, { dailyImgCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_24h_img)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(monthlyImgCapText, { monthlyImgCapText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.servers_cap_30d_img)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                        }
                    }
                    if (id != RemoteServiceId.SMB && id != RemoteServiceId.SFTP) {
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(stringResource(R.string.servers_classical_tls_fallback_title), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.servers_classical_tls_fallback_desc), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SuiteSwitch(useClassicalTlsFallback, { useClassicalTlsFallback = it })
                        }
                    }
                    if (id.supportsTwoTier) {
                        Text(stringResource(R.string.servers_wol_section_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(wolMacAddress, { wolMacAddress = it }, label = { Text(stringResource(R.string.servers_wol_mac_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(wolBroadcastAddress, { wolBroadcastAddress = it }, label = { Text(stringResource(R.string.servers_wol_broadcast_label)) }, singleLine = true, modifier = Modifier.weight(1.4f))
                            OutlinedTextField(wolBootWaitSecondsText, { wolBootWaitSecondsText = it.filter(Char::isDigit).take(3) }, label = { Text(stringResource(R.string.servers_wol_boot_wait_label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(0.9f))
                        }
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.servers_wol_auto_wake_label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
                            SuiteSwitch(wolAutoWakeBeforeJobs, { wolAutoWakeBeforeJobs = it })
                        }
                        wolStatusText?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    diagnosticReport?.let { diag ->
                        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(R.string.servers_diag_result, stringResource(diag.resolvedState.labelRes)), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                diag.tier1Outcome?.let { t1 ->
                                    Text(stringResource(R.string.servers_diag_local, stringResource(if (t1.reachable) R.string.servers_diag_ok else R.string.servers_diag_fail), t1.message), style = MaterialTheme.typography.bodySmall, color = if (t1.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    t1.negotiatedSecuritySummary?.takeIf { it.isNotBlank() }?.let { StatusBadgeChip(stringResource(R.string.servers_diag_negotiated_security, it)) }
                                }
                                diag.tier2Outcome?.let { t2 ->
                                    Text(stringResource(R.string.servers_diag_remote, stringResource(if (t2.reachable) R.string.servers_diag_ok else R.string.servers_diag_fail), t2.message), style = MaterialTheme.typography.bodySmall, color = if (t2.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    t2.negotiatedSecuritySummary?.takeIf { it.isNotBlank() }?.let { StatusBadgeChip(stringResource(R.string.servers_diag_negotiated_security, it)) }
                                }
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (id.isOAuthConsumerCloud && onStartOAuthPkceSignIn != null) {
                            Button(onClick = { onStartOAuthPkceSignIn(buildDraftConfig().copy(isEnabled = true)) }, enabled = oauthClientId.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.Login, null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(if (config.hasSavedCredentials) R.string.servers_oauth_reauth else R.string.servers_oauth_signin))
                            }
                        }
                        Button(onClick = { onSave(buildDraftConfig()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Save, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.servers_save_encrypted))
                        }
                        OutlinedButton(onClick = { onTestConnection(buildDraftConfig()) }, enabled = !isTesting, modifier = Modifier.heightIn(min = 48.dp)) {
                            if (isTesting) { CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp); Text("  " + stringResource(R.string.servers_testing)) }
                            else { Icon(Icons.Rounded.NetworkCheck, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.servers_test_connection)) }
                        }
                        if (id.supportsTwoTier && com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine.isValidMacAddress(wolMacAddress)) {
                            OutlinedButton(
                                onClick = {
                                    val draft = buildDraftConfig()
                                    wolLanGate.runOrRequest {
                                        isWaking = true
                                        wolScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                            val res = com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine.sendMagicPacket(
                                                macAddress = draft.wolMacAddress,
                                                broadcastAddress = draft.wolBroadcastAddress,
                                                tier1LocalUrl = draft.tier1LocalUrl
                                            )
                                            wolStatusText = res.fold(
                                                onSuccess = { out -> wolResources.getString(R.string.wol_status_packet_sent, out.macNormalized, out.broadcastAddress) },
                                                onFailure = { err -> wolResources.getString(R.string.wol_error_send_failed, err.message.orEmpty()) }
                                            )
                                            isWaking = false
                                        }
                                    }
                                },
                                enabled = !isWaking,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(if (isWaking) R.string.servers_wol_waking else R.string.servers_wol_wake_btn))
                            }
                        }
                        if (endpointSnapshot?.state == TwoTierConnectionState.UNREACHABLE && config.hasAnyEndpoint) {
                            OutlinedButton(onClick = onRetryNow, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.common_retry_now)) }
                        }
                        if (endpointSnapshot?.state == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && config.hasTier1Endpoint) {
                            OutlinedButton(onClick = onRecheckLocalIp, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.Lan, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.servers_recheck_local_ip)) }
                        }
                        if (id.isOAuthConsumerCloud && config.hasSavedCredentials && onDisconnectOAuthService != null) {
                            TextButton(onClick = onDisconnectOAuthService, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.LinkOff, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.common_disconnect)) }
                        }
                        if (config.hasSavedCredentials || config.hasAnyEndpoint) {
                            TextButton(onClick = onClearCredentials, modifier = Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp)); Text("  " + stringResource(R.string.common_clear)) }
                        }
                    }
                }
            }
        }
    }
}

private fun localUrlLabelRes(id: RemoteServiceId): Int = when (id) {
    RemoteServiceId.SMB -> R.string.servers_local_url_smb
    RemoteServiceId.SFTP -> R.string.servers_local_url_sftp
    RemoteServiceId.FTPS -> R.string.servers_local_url_ftps
    RemoteServiceId.WEBDAV -> R.string.servers_local_url_webdav
    RemoteServiceId.NEXTCLOUD -> R.string.servers_local_url_nextcloud
    RemoteServiceId.AUDIOBOOKSHELF -> R.string.servers_abs_local_url_hint
    RemoteServiceId.PAPERLESS_NGX -> R.string.servers_paperless_local_url
    RemoteServiceId.OPDS -> R.string.servers_opds_local_url
    else -> R.string.servers_local_url_default
}

@Composable
private fun remoteUrlLabel(id: RemoteServiceId): String = when {
    id.defaultHostedUrl.isNotBlank() -> stringResource(R.string.servers_remote_url_default_known, id.defaultHostedUrl)
    id == RemoteServiceId.SMB -> stringResource(R.string.servers_remote_url_smb)
    id == RemoteServiceId.SFTP -> stringResource(R.string.servers_remote_url_sftp)
    id == RemoteServiceId.FTPS -> stringResource(R.string.servers_remote_url_ftps)
    id == RemoteServiceId.WEBDAV -> stringResource(R.string.servers_remote_url_webdav)
    id == RemoteServiceId.NEXTCLOUD -> stringResource(R.string.servers_remote_url_nextcloud)
    id == RemoteServiceId.AUDIOBOOKSHELF -> stringResource(R.string.servers_abs_remote_url_hint)
    id == RemoteServiceId.PAPERLESS_NGX -> stringResource(R.string.servers_paperless_remote_url)
    id == RemoteServiceId.OPDS -> stringResource(R.string.servers_opds_remote_url)
    else -> stringResource(R.string.servers_remote_url_generic)
}
