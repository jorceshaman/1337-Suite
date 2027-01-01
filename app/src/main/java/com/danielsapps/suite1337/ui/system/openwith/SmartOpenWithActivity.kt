package com.danielsapps.suite1337.ui.system.openwith

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterAltOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.system.openwith.CleanedUrlResult
import com.danielsapps.suite1337.core.system.openwith.DomainRuleAction
import com.danielsapps.suite1337.core.system.openwith.DomainRuleMatcher
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCandidateTarget
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategory
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCountdownMachine
import com.danielsapps.suite1337.core.system.openwith.SmartOpenEffectiveCategoryPolicy
import com.danielsapps.suite1337.core.system.openwith.SmartOpenIncomingRequest
import com.danielsapps.suite1337.core.system.openwith.SmartOpenIntentForwarder
import com.danielsapps.suite1337.core.system.openwith.SmartOpenPopupLayout
import com.danielsapps.suite1337.core.system.openwith.SmartOpenRulesRepository
import com.danielsapps.suite1337.core.system.openwith.SmartOpenTimerMode
import com.danielsapps.suite1337.core.system.openwith.TempOverrideMode
import com.danielsapps.suite1337.core.system.openwith.TrackingUrlCleaner
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight translucent chooser activity targeted by all 11 disabled-by-default
 * `SmartOpen*Alias` `<activity-alias>` entries. Never boots `MainActivity`'s heavy UI graph.
 */
class SmartOpenWithActivity : ComponentActivity() {

    private var disableAnimation = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val incoming = intent ?: run { finish(); return }
        val rawUri = incoming.data ?: run { finish(); return }
        val container = (application as VideoEditorApplication).container
        val repository = container.smartOpenRulesRepository
        val settings = container.appSettingsPreferences.settingsState.value
        val config = repository.loadSyncIfNeeded()

        if (!settings.isFeatureVisible(AppFeature.SMART_OPEN_WITH)) {
            container.smartOpenAliasController.disableAllAliases()
            finish(); return
        }

        val resolvedMime = incoming.type?.takeIf { it.isNotBlank() && it != "*/*" }
            ?: if (rawUri.scheme.equals("content", ignoreCase = true)) {
                runCatching { contentResolver.getType(rawUri) }.getOrNull()?.takeIf { it.isNotBlank() && it != "*/*" }
            } else null

        val displayName = queryDisplayName(rawUri)
        val category = SmartOpenCategory.resolveForIncoming(
            aliasClassName = incoming.component?.className,
            scheme = rawUri.scheme,
            mimeType = resolvedMime,
            fileName = displayName
        )
        val policy = config.effectivePolicyFor(category)
        disableAnimation = policy.disablePopupAnimation
        if (disableAnimation) suppressTransition()

        val incomingUriString = rawUri.toString()
        val cleanedResult = if (category == SmartOpenCategory.BROWSER) {
            TrackingUrlCleaner.clean(incomingUriString, config.trackingCleaner)
        } else {
            CleanedUrlResult(incomingUriString, incomingUriString, emptyList())
        }
        val request = SmartOpenIncomingRequest(
            uriString = cleanedResult.cleanedUrl,
            mimeType = resolvedMime,
            displayName = displayName,
            hasIncomingWriteGrant = (incoming.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0,
            incomingAction = incoming.action ?: Intent.ACTION_VIEW
        )
        val candidates = SmartOpenIntentForwarder.queryCandidatesForCategory(
            context = this, category = category, settings = settings, policy = policy,
            liveUri = rawUri, liveMimeType = resolvedMime, includeHidden = false
        )
        if (candidates.isEmpty()) { finish(); return }

        val matchedRule = if (category == SmartOpenCategory.BROWSER) {
            DomainRuleMatcher.findBestMatch(cleanedResult.cleanedUrl, config.domainRules)
        } else null
        val matchedRuleTarget = matchedRule?.let { r -> candidates.firstOrNull { it.targetKey == r.targetKey } }
        val hasRuleMatch = matchedRule != null && matchedRuleTarget != null

        if (matchedRule?.action == DomainRuleAction.AUTO_OPEN && matchedRuleTarget != null) {
            launchAndRecord(repository, category, matchedRuleTarget, request, incoming, cleanedResult.cleanedUrl, TempOverrideMode.JUST_ONCE)
            return
        }

        val activeOverrideTargetKey = config.activeOverrides[category.id]?.targetKey
        if (!activeOverrideTargetKey.isNullOrBlank()) {
            lifecycleScope.launch {
                val ovTarget = repository.consumeTemporaryOverride(category)?.let { key ->
                    candidates.firstOrNull { it.targetKey == key }
                }
                if (ovTarget != null) {
                    launchAndRecord(repository, category, ovTarget, request, incoming, cleanedResult.cleanedUrl, TempOverrideMode.JUST_ONCE)
                } else {
                    renderChooser(repository, category, policy, settings.appThemeMode, request, incoming, cleanedResult, candidates, matchedRuleTarget ?: candidates.firstOrNull { it.isStarred }, hasRuleMatch)
                }
            }
            return
        }

        val preselected = matchedRuleTarget ?: candidates.firstOrNull { it.isStarred }
        val isInstant = policy.timerMode == SmartOpenTimerMode.INSTANT ||
            (policy.timerMode == SmartOpenTimerMode.COUNTDOWN && policy.countdownSeconds == 0)
        if (isInstant && preselected != null) {
            launchAndRecord(repository, category, preselected, request, incoming, cleanedResult.cleanedUrl, TempOverrideMode.JUST_ONCE)
            return
        }
        renderChooser(repository, category, policy, settings.appThemeMode, request, incoming, cleanedResult, candidates, preselected, hasRuleMatch)
    }

    private fun renderChooser(
        repository: SmartOpenRulesRepository, category: SmartOpenCategory,
        policy: SmartOpenEffectiveCategoryPolicy, themeMode: AppThemeMode,
        request: SmartOpenIncomingRequest, incomingIntent: Intent,
        cleanedResult: CleanedUrlResult, candidates: List<SmartOpenCandidateTarget>,
        preselectedTarget: SmartOpenCandidateTarget?, matchedDomainRule: Boolean
    ) {
        setContent {
            val dark = when (themeMode) {
                AppThemeMode.DARK, AppThemeMode.AMOLED_BLACK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            _1337VideoEditorTheme(darkTheme = dark, amoledBlack = themeMode == AppThemeMode.AMOLED_BLACK) {
                SmartOpenChooserSheetUi(
                    category = category, policy = policy,
                    subtitleText = buildHeaderSubtitle(category, request, cleanedResult),
                    cleanedResult = cleanedResult, initialCandidates = candidates,
                    preselectedTarget = preselectedTarget, matchedDomainRule = matchedDomainRule,
                    repository = repository,
                    onOpenTarget = { target, overrideMode, useOriginalUrl ->
                        val uri = if (useOriginalUrl) cleanedResult.originalUrl else cleanedResult.cleanedUrl
                        launchAndRecord(repository, category, target, request, incomingIntent, uri, overrideMode)
                    },
                    onOpenSettings = {
                        runCatching {
                            startActivity(Intent(this, MainActivity::class.java).apply {
                                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "smart_open_with")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            })
                        }
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }

    private fun launchAndRecord(
        repository: SmartOpenRulesRepository, category: SmartOpenCategory,
        target: SmartOpenCandidateTarget, request: SmartOpenIncomingRequest,
        incomingIntent: Intent, finalUriString: String, overrideMode: TempOverrideMode
    ): Result<Unit> {
        val result = SmartOpenIntentForwarder.launchTarget(this, target, request, incomingIntent, finalUriString)
        if (result.isSuccess) {
            lifecycleScope.launch {
                runCatching { repository.recordTargetUsed(category, target.targetKey) }
                if (overrideMode != TempOverrideMode.JUST_ONCE) {
                    runCatching { repository.startTemporaryOverride(category, target.targetKey, target.displayLabel, overrideMode) }
                }
            }
            finish()
        }
        return result
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotBlank() }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun buildHeaderSubtitle(category: SmartOpenCategory, request: SmartOpenIncomingRequest, cleaned: CleanedUrlResult): String {
        if (category == SmartOpenCategory.BROWSER) {
            DomainRuleMatcher.parseHttpUrl(cleaned.cleanedUrl)?.host?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return request.displayName?.takeIf { it.isNotBlank() } ?: request.uriString
    }

    private fun suppressTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun finish() {
        super.finish()
        if (disableAnimation) suppressTransition()
    }
}

@Composable
private fun SmartOpenChooserSheetUi(
    category: SmartOpenCategory, policy: SmartOpenEffectiveCategoryPolicy,
    subtitleText: String, cleanedResult: CleanedUrlResult,
    initialCandidates: List<SmartOpenCandidateTarget>, preselectedTarget: SmartOpenCandidateTarget?,
    matchedDomainRule: Boolean, repository: SmartOpenRulesRepository,
    onOpenTarget: (SmartOpenCandidateTarget, TempOverrideMode, Boolean) -> Result<Unit>,
    onOpenSettings: () -> Unit, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    var candidates by remember(initialCandidates) { mutableStateOf(initialCandidates) }
    var selectedOverrideMode by remember { mutableStateOf(TempOverrideMode.JUST_ONCE) }
    var useOriginalUrl by remember { mutableStateOf(false) }
    var launchError by remember { mutableStateOf<String?>(null) }

    var countdown by remember(preselectedTarget?.targetKey, policy.timerMode, policy.countdownSeconds) {
        mutableStateOf(SmartOpenCountdownMachine.initial(policy.timerMode, policy.countdownSeconds, preselectedTarget?.targetKey))
    }

    val triggerLaunch: (SmartOpenCandidateTarget) -> Unit = { target ->
        countdown = SmartOpenCountdownMachine.cancel(countdown)
        val res = onOpenTarget(target, selectedOverrideMode, useOriginalUrl)
        if (res.isFailure) {
            launchError = resources.getString(R.string.smart_open_popup_open_failed, target.displayLabel, res.exceptionOrNull()?.message.orEmpty())
        }
    }

    LaunchedEffect(countdown.isPaused, countdown.isFired, countdown.isCancelled, preselectedTarget?.targetKey) {
        val target = preselectedTarget ?: return@LaunchedEffect
        if (countdown.mode != SmartOpenTimerMode.COUNTDOWN || countdown.isPaused || countdown.isCancelled) return@LaunchedEffect
        while (!countdown.isPaused && !countdown.isFired && !countdown.isCancelled) {
            delay(100L)
            countdown = SmartOpenCountdownMachine.tick(countdown, 100L)
        }
        if (countdown.isFired) triggerLaunch(target)
    }

    val onToggleStar: (SmartOpenCandidateTarget) -> Unit = { target ->
        val nextStar = if (target.isStarred) null else target.targetKey
        candidates = candidates.map { it.copy(isStarred = it.targetKey == nextStar) }
        scope.launch { repository.setStarredDefault(category, nextStar) }
    }
    val onHide: (SmartOpenCandidateTarget) -> Unit = { target ->
        candidates = candidates.filterNot { it.targetKey == target.targetKey }
        scope.launch { repository.setTargetHidden(category, target.targetKey, true) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.40f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            if (!countdown.isPaused && countdown.mode == SmartOpenTimerMode.COUNTDOWN) {
                                countdown = SmartOpenCountdownMachine.pauseOnUserInteraction(countdown)
                            }
                        }
                    }
                },
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(category.titleRes), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(subtitleText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.smart_open_popup_cd_settings)) }
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.smart_open_popup_cd_close)) }
                }

                if (matchedDomainRule || cleanedResult.wasModified) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (matchedDomainRule) StatusBadgeChip(text = stringResource(R.string.smart_open_popup_domain_rule_badge))
                        if (cleanedResult.wasModified) {
                            AssistChip(
                                onClick = {
                                    countdown = SmartOpenCountdownMachine.pauseOnUserInteraction(countdown)
                                    useOriginalUrl = !useOriginalUrl
                                },
                                leadingIcon = { Icon(Icons.Rounded.FilterAltOff, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                label = {
                                    Text(
                                        text = if (useOriginalUrl) stringResource(R.string.smart_open_popup_using_original_url)
                                        else pluralStringResource(R.plurals.smart_open_stripped_trackers_pill, cleanedResult.strippedParamNames.size, cleanedResult.strippedParamNames.size) +
                                            " · " + stringResource(R.string.smart_open_popup_use_original_url),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                if (!policy.hideCountdownBar && countdown.mode == SmartOpenTimerMode.COUNTDOWN && preselectedTarget != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (countdown.isPaused) stringResource(R.string.smart_open_popup_countdown_paused)
                            else stringResource(R.string.smart_open_popup_countdown_label, preselectedTarget.displayLabel, countdown.remainingWholeSeconds),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        LinearProgressIndicator(progress = { countdown.progressFraction }, modifier = Modifier.fillMaxWidth())
                    }
                } else if (preselectedTarget == null || countdown.mode == SmartOpenTimerMode.MANUAL) {
                    Text(stringResource(R.string.smart_open_popup_manual_hint), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                launchError?.let { err ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(10.dp))
                    }
                }

                when (policy.layout) {
                    SmartOpenPopupLayout.DETAILED_LIST -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(candidates, key = { it.targetKey }) { target ->
                            ChooserListRow(target, target.targetKey == preselectedTarget?.targetKey, { triggerLaunch(target) }, { onToggleStar(target) }, { onHide(target) })
                        }
                    }
                    SmartOpenPopupLayout.GRID, SmartOpenPopupLayout.ICON_ONLY -> LazyVerticalGrid(
                        columns = GridCells.Fixed(policy.columns),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(candidates, key = { it.targetKey }) { target ->
                            ChooserGridTile(target, policy.layout == SmartOpenPopupLayout.ICON_ONLY, target.targetKey == preselectedTarget?.targetKey, { triggerLaunch(target) }, { onToggleStar(target) }, { onHide(target) })
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.smart_open_override_section_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TempOverrideMode.entries.forEach { mode ->
                            FilterChip(
                                selected = selectedOverrideMode == mode,
                                onClick = {
                                    countdown = SmartOpenCountdownMachine.pauseOnUserInteraction(countdown)
                                    selectedOverrideMode = mode
                                },
                                label = { Text(stringResource(mode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberTargetIcon(target: SmartOpenCandidateTarget): Bitmap? {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val bitmap by produceState<Bitmap?>(null, target.packageName, target.className, target.isInternalSuiteTarget) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                val drawable = if (target.isInternalSuiteTarget) pm.getApplicationIcon(context.packageName)
                else pm.getActivityIcon(ComponentName(target.packageName, target.className))
                drawable.toBitmap(96, 96)
            }.getOrNull()
        }
    }
    return bitmap
}

@Composable
private fun TargetOverflowMenu(expanded: Boolean, isStarred: Boolean, onDismiss: () -> Unit, onToggleStar: () -> Unit, onHide: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(if (isStarred) R.string.smart_open_popup_menu_unstar else R.string.smart_open_popup_menu_star)) },
            onClick = { onDismiss(); onToggleStar() }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.smart_open_popup_menu_hide)) },
            onClick = { onDismiss(); onHide() }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChooserGridTile(
    target: SmartOpenCandidateTarget, iconOnly: Boolean, isPreselected: Boolean,
    onClick: () -> Unit, onToggleStar: () -> Unit, onHide: () -> Unit
) {
    val icon = rememberTargetIcon(target)
    var showMenu by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = if (isPreselected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Transparent,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(onClick = onClick, onLongClick = { showMenu = true })
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    if (icon != null) Image(bitmap = icon.asImageBitmap(), contentDescription = target.displayLabel, modifier = Modifier.size(44.dp))
                    else Icon(Icons.Rounded.Android, contentDescription = target.displayLabel, modifier = Modifier.size(44.dp))
                    if (target.isStarred) Icon(Icons.Rounded.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                }
                if (!iconOnly) {
                    Text(target.displayLabel, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
        TargetOverflowMenu(showMenu, target.isStarred, { showMenu = false }, onToggleStar, onHide)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChooserListRow(
    target: SmartOpenCandidateTarget, isPreselected: Boolean,
    onClick: () -> Unit, onToggleStar: () -> Unit, onHide: () -> Unit
) {
    val icon = rememberTargetIcon(target)
    var showMenu by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = if (isPreselected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).combinedClickable(onClick = onClick, onLongClick = { showMenu = true })
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) Image(bitmap = icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(36.dp))
                else Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(36.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(target.displayLabel, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (target.isInternalSuiteTarget) stringResource(R.string.smart_open_badge_suite) else target.packageName,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (target.isStarred) Icon(Icons.Rounded.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
        }
        TargetOverflowMenu(showMenu, target.isStarred, { showMenu = false }, onToggleStar, onHide)
    }
}
