package com.danielsapps.suite1337.ui.explorer.watch

import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderCoordinator
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRule
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRuleRepository
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class WatchFolderRulesUiState(
    val rules: List<WatchFolderRule> = emptyList(),
    val statusMessage: UiText? = null
)

class WatchFolderRulesViewModel(
    private val repository: WatchFolderRuleRepository,
    private val coordinator: WatchFolderCoordinator,
    private val settingsPreferences: AppSettingsPreferences
) : ViewModel() {

    private val statusMessageFlow = MutableStateFlow<UiText?>(null)

    val uiState: StateFlow<WatchFolderRulesUiState> = combine(
        repository.rulesFlow,
        statusMessageFlow
    ) { rules, msg ->
        WatchFolderRulesUiState(rules = rules, statusMessage = msg)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WatchFolderRulesUiState())

    init {
        viewModelScope.launch { repository.loadRules() }
    }

    fun saveRule(rule: WatchFolderRule) = viewModelScope.launch {
        val saved = repository.upsertRule(rule)
        coordinator.reconcileVisibility(settingsPreferences.settingsState.value)
        statusMessageFlow.value = UiText.StringResource(R.string.watch_folder_saved, saved.name)
    }

    fun setRuleEnabled(ruleId: String, enabled: Boolean) = viewModelScope.launch {
        repository.setRuleEnabled(ruleId, enabled)
        coordinator.reconcileVisibility(settingsPreferences.settingsState.value)
    }

    fun deleteRule(ruleId: String) = viewModelScope.launch {
        repository.deleteRule(ruleId)
        coordinator.reconcileVisibility(settingsPreferences.settingsState.value)
    }

    fun scanNow(rule: WatchFolderRule) {
        coordinator.triggerImmediateScan(ruleId = rule.id, bypassDebounce = true)
        statusMessageFlow.value = UiText.StringResource(R.string.watch_folder_scan_queued, rule.name)
    }

    fun clearMessage() {
        statusMessageFlow.value = null
    }

    fun defaultPresetPath(preset: String): String {
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            ?: File("/storage/emulated/0")
        return when (preset) {
            "screenshots" -> File(root, "Pictures/Screenshots").absolutePath
            "documents" -> File(root, "Documents").absolutePath
            else -> File(root, "Download").absolutePath
        }
    }

    companion object {
        fun factory(
            repository: WatchFolderRuleRepository,
            coordinator: WatchFolderCoordinator,
            settingsPreferences: AppSettingsPreferences
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                WatchFolderRulesViewModel(repository, coordinator, settingsPreferences) as T
        }
    }
}
