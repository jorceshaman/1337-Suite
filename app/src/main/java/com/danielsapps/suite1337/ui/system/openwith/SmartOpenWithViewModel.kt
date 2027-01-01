package com.danielsapps.suite1337.ui.system.openwith

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.openwith.AppLinkActionOutcome
import com.danielsapps.suite1337.core.system.openwith.DomainRuleAction
import com.danielsapps.suite1337.core.system.openwith.DomainRuleMatcher
import com.danielsapps.suite1337.core.system.openwith.SmartOpenAliasController
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCandidateTarget
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategory
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategoryConfig
import com.danielsapps.suite1337.core.system.openwith.SmartOpenConfig
import com.danielsapps.suite1337.core.system.openwith.SmartOpenDomainRule
import com.danielsapps.suite1337.core.system.openwith.SmartOpenGlobalDefaults
import com.danielsapps.suite1337.core.system.openwith.SmartOpenIntentForwarder
import com.danielsapps.suite1337.core.system.openwith.SmartOpenRulesRepository
import com.danielsapps.suite1337.core.system.openwith.VerifiedAppLinkEntry
import com.danielsapps.suite1337.core.system.openwith.VerifiedAppLinksController
import com.danielsapps.suite1337.core.ui.UiText
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SmartOpenTab(val routeArg: String) {
    CATEGORIES("categories"),
    BROWSER_RULES("rules"),
    VERIFIED_LINKS("links");

    companion object {
        fun fromRouteArg(raw: String?): SmartOpenTab =
            entries.firstOrNull { it.routeArg.equals(raw?.trim(), ignoreCase = true) } ?: CATEGORIES
    }
}

enum class VerifiedLinksFilter { ALL, HIJACKING, RELEASED }

@Immutable
data class SmartOpenWithUiState(
    val activeTab: SmartOpenTab = SmartOpenTab.CATEGORIES,
    val config: SmartOpenConfig = SmartOpenConfig(),
    val isBrowserRoleAvailable: Boolean = false,
    val isBrowserRoleHeld: Boolean = false,
    val editingCategory: SmartOpenCategory? = null,
    val editingCategoryCandidates: List<SmartOpenCandidateTarget> = emptyList(),
    val isLoadingCategoryApps: Boolean = false,
    val browserCandidates: List<SmartOpenCandidateTarget> = emptyList(),
    val verifiedLinks: List<VerifiedAppLinkEntry> = emptyList(),
    val isScanningLinks: Boolean = false,
    val isMutatingLinks: Boolean = false,
    val linkBackend: PrivilegedControlBackend = PrivilegedControlBackend.STOCK_UNPRIVILEGED,
    val linksFilter: VerifiedLinksFilter = VerifiedLinksFilter.ALL,
    val statusNotice: UiText? = null,
    val pendingLaunchIntent: Intent? = null
)

class SmartOpenWithViewModel(
    context: Context,
    private val repository: SmartOpenRulesRepository,
    private val aliasController: SmartOpenAliasController,
    private val verifiedLinksController: VerifiedAppLinksController,
    private val settingsPreferences: AppSettingsPreferences,
    initialTab: SmartOpenTab = SmartOpenTab.CATEGORIES
) : ViewModel() {

    private val appContext = context.applicationContext

    private val _uiState = MutableStateFlow(SmartOpenWithUiState(activeTab = initialTab))
    val uiState: StateFlow<SmartOpenWithUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.awaitLoadedConfig()
            refreshBrowserRoleState()
            loadBrowserCandidates()
            refreshVerifiedLinks()
        }
        viewModelScope.launch {
            repository.configFlow.collect { cfg ->
                _uiState.update { it.copy(config = cfg) }
                val activeCat = _uiState.value.editingCategory
                if (activeCat != null) {
                    reloadCategoryCandidates(activeCat, cfg)
                }
            }
        }
    }

    fun selectTab(tab: SmartOpenTab) {
        _uiState.update { it.copy(activeTab = tab) }
        if (tab == SmartOpenTab.BROWSER_RULES) {
            viewModelScope.launch { loadBrowserCandidates() }
        } else if (tab == SmartOpenTab.VERIFIED_LINKS && _uiState.value.verifiedLinks.isEmpty()) {
            refreshVerifiedLinks()
        }
    }

    fun refreshBrowserRoleState() {
        _uiState.update {
            it.copy(
                isBrowserRoleAvailable = aliasController.isBrowserRoleAvailable(),
                isBrowserRoleHeld = aliasController.isBrowserRoleHeld(),
                linkBackend = verifiedLinksController.detectBackend()
            )
        }
    }

    fun requestBrowserRole() {
        viewModelScope.launch {
            val isVisible = settingsPreferences.settingsState.value.isFeatureVisible(AppFeature.SMART_OPEN_WITH)
            if (!isVisible) return@launch
            repository.setCategoryEnabled(SmartOpenCategory.BROWSER, true)
            val intent = aliasController.createRequestBrowserRoleIntent(isFeatureVisible = true)
            if (intent != null) {
                _uiState.update { it.copy(pendingLaunchIntent = intent) }
            }
        }
    }

    fun setCategoryEnabled(category: SmartOpenCategory, enabled: Boolean) {
        viewModelScope.launch {
            val isVisible = settingsPreferences.settingsState.value.isFeatureVisible(AppFeature.SMART_OPEN_WITH)
            repository.setCategoryEnabled(category, enabled)
            aliasController.setCategoryAliasEnabled(category, enabled, isVisible)
            refreshBrowserRoleState()
        }
    }

    fun updateGlobalDefaults(transform: (SmartOpenGlobalDefaults) -> SmartOpenGlobalDefaults) {
        viewModelScope.launch {
            val next = transform(_uiState.value.config.globalDefaults)
            repository.updateGlobalDefaults(next)
        }
    }

    fun openCategoryEditor(category: SmartOpenCategory) {
        _uiState.update { it.copy(editingCategory = category, isLoadingCategoryApps = true) }
        viewModelScope.launch {
            reloadCategoryCandidates(category, _uiState.value.config)
            _uiState.update { it.copy(isLoadingCategoryApps = false) }
        }
    }

    fun closeCategoryEditor() {
        _uiState.update { it.copy(editingCategory = null, editingCategoryCandidates = emptyList()) }
    }

    fun updateCategoryConfig(
        category: SmartOpenCategory,
        transform: (SmartOpenCategoryConfig) -> SmartOpenCategoryConfig
    ) {
        viewModelScope.launch {
            repository.updateCategoryConfig(category, transform)
        }
    }

    fun toggleStarredDefault(category: SmartOpenCategory, targetKey: String) {
        viewModelScope.launch {
            val current = _uiState.value.config.categoryConfig(category).starredTargetKey
            repository.setStarredDefault(category, if (current == targetKey) null else targetKey)
        }
    }

    fun toggleTargetHidden(category: SmartOpenCategory, targetKey: String, hidden: Boolean) {
        viewModelScope.launch {
            repository.setTargetHidden(category, targetKey, hidden)
        }
    }

    fun moveTarget(category: SmartOpenCategory, targetKey: String, delta: Int) {
        val currentOrder = _uiState.value.editingCategoryCandidates.map { it.targetKey }
        viewModelScope.launch {
            repository.moveTargetInManualOrder(category, currentOrder, targetKey, delta)
        }
    }

    fun clearTemporaryOverride(category: SmartOpenCategory) {
        viewModelScope.launch {
            repository.clearTemporaryOverride(category)
        }
    }

    fun setTrackingCleanerEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setTrackingCleanerEnabled(enabled) }
    }

    fun addCustomTrackingKey(key: String) {
        viewModelScope.launch { repository.addCustomTrackingKey(key) }
    }

    fun removeCustomTrackingKey(key: String) {
        viewModelScope.launch { repository.removeCustomTrackingKey(key) }
    }

    fun saveDomainRule(
        existingId: String?,
        hostPattern: String,
        pathPrefix: String,
        targetKey: String,
        targetLabel: String,
        action: DomainRuleAction
    ): UiText? {
        if (!DomainRuleMatcher.isValidHostPattern(hostPattern)) {
            return UiText.StringResource(R.string.smart_open_rule_invalid_host)
        }
        if (targetKey.isBlank()) {
            return UiText.StringResource(R.string.smart_open_rule_no_target)
        }
        viewModelScope.launch {
            repository.upsertDomainRule(
                SmartOpenDomainRule(
                    id = existingId ?: UUID.randomUUID().toString(),
                    hostPattern = hostPattern,
                    pathPrefix = pathPrefix,
                    targetKey = targetKey,
                    targetLabel = targetLabel,
                    action = action,
                    enabled = true
                )
            )
        }
        return null
    }

    fun deleteDomainRule(ruleId: String) {
        viewModelScope.launch { repository.deleteDomainRule(ruleId) }
    }

    fun setDomainRuleEnabled(ruleId: String, enabled: Boolean) {
        viewModelScope.launch { repository.setDomainRuleEnabled(ruleId, enabled) }
    }

    fun setLinksFilter(filter: VerifiedLinksFilter) {
        _uiState.update { it.copy(linksFilter = filter) }
    }

    fun refreshVerifiedLinks() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanningLinks = true,
                    linkBackend = verifiedLinksController.detectBackend()
                )
            }
            val list = verifiedLinksController.scanVerifiedAppLinks()
            _uiState.update {
                it.copy(
                    verifiedLinks = list,
                    isScanningLinks = false,
                    linkBackend = verifiedLinksController.detectBackend()
                )
            }
        }
    }

    fun setAppLinksAllowed(packageName: String, allowed: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isMutatingLinks = true) }
            when (val outcome = verifiedLinksController.setAppLinksAllowed(packageName, allowed)) {
                is AppLinkActionOutcome.Succeeded -> {
                    _uiState.update { state ->
                        state.copy(
                            isMutatingLinks = false,
                            verifiedLinks = state.verifiedLinks.map {
                                if (it.packageName == packageName) it.copy(isLinkHandlingAllowed = allowed) else it
                            },
                            statusNotice = outcome.message
                        )
                    }
                }
                is AppLinkActionOutcome.Failed -> {
                    _uiState.update { it.copy(isMutatingLinks = false, statusNotice = outcome.error) }
                }
            }
        }
    }

    fun setAppLinksAllowedBatch(packageNames: List<String>, allowed: Boolean) {
        if (packageNames.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutatingLinks = true) }
            val (count, err) = verifiedLinksController.setAppLinksAllowedBatch(packageNames, allowed)
            val refreshed = verifiedLinksController.scanVerifiedAppLinks()
            _uiState.update {
                it.copy(
                    isMutatingLinks = false,
                    verifiedLinks = refreshed,
                    statusNotice = if (count > 0) {
                        UiText.PluralResource(R.plurals.smart_open_batch_updated_count, count, count)
                    } else {
                        err
                    }
                )
            }
        }
    }

    fun openSystemLinkSettings(packageName: String) {
        val intent = verifiedLinksController.buildOpenByDefaultIntent(packageName)
        _uiState.update { it.copy(pendingLaunchIntent = intent) }
    }

    fun clearNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun consumePendingIntent() {
        _uiState.update { it.copy(pendingLaunchIntent = null) }
    }

    private suspend fun reloadCategoryCandidates(category: SmartOpenCategory, config: SmartOpenConfig) {
        val settings = settingsPreferences.settingsState.value
        val policy = config.effectivePolicyFor(category)
        val candidates = withContext(Dispatchers.IO) {
            SmartOpenIntentForwarder.queryCandidatesForCategory(
                context = appContext,
                category = category,
                settings = settings,
                policy = policy,
                includeHidden = true
            )
        }
        _uiState.update { state ->
            if (state.editingCategory == category) state.copy(editingCategoryCandidates = candidates) else state
        }
    }

    private suspend fun loadBrowserCandidates() {
        val settings = settingsPreferences.settingsState.value
        val policy = _uiState.value.config.effectivePolicyFor(SmartOpenCategory.BROWSER)
        val list = withContext(Dispatchers.IO) {
            SmartOpenIntentForwarder.queryCandidatesForCategory(
                context = appContext,
                category = SmartOpenCategory.BROWSER,
                settings = settings,
                policy = policy,
                includeHidden = true
            )
        }
        _uiState.update { it.copy(browserCandidates = list) }
    }

    companion object {
        fun factory(
            context: Context,
            repository: SmartOpenRulesRepository,
            aliasController: SmartOpenAliasController,
            verifiedLinksController: VerifiedAppLinksController,
            settingsPreferences: AppSettingsPreferences,
            initialTab: SmartOpenTab = SmartOpenTab.CATEGORIES
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SmartOpenWithViewModel(
                context = context,
                repository = repository,
                aliasController = aliasController,
                verifiedLinksController = verifiedLinksController,
                settingsPreferences = settingsPreferences,
                initialTab = initialTab
            ) as T
        }
    }
}
