package com.danielsapps.suite1337.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TrashedMediaItem
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RecycleBinUiState(
    val items: List<TrashedMediaItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val settings: AppSettings = AppSettings(),
    val isBusy: Boolean = false,
    val statusMessage: UiText? = null
) {
    val totalSizeBytes: Long get() = items.sumOf { it.sizeBytes }
}

class RecycleBinViewModel(
    private val recycleBinManager: RecycleBinManager,
    private val mediaStoreRepository: MediaStoreRepository,
    private val appSettingsPreferences: AppSettingsPreferences
) : ViewModel() {

    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val isBusy = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<UiText?>(null)

    val uiState: StateFlow<RecycleBinUiState> = combine(
        recycleBinManager.trashedItems,
        selectedIds,
        appSettingsPreferences.settingsFlow,
        isBusy,
        statusMessage
    ) { items, sel, settings, busy, status ->
        RecycleBinUiState(
            items = items,
            selectedIds = sel.intersect(items.map { it.id }.toSet()),
            settings = settings,
            isBusy = busy,
            statusMessage = status
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RecycleBinUiState())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            recycleBinManager.refresh()
        }
    }

    fun toggleSelect(id: String) {
        val current = selectedIds.value
        selectedIds.value = if (id in current) current - id else current + id
    }

    fun selectAll() {
        selectedIds.value = uiState.value.items.map { it.id }.toSet()
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun restoreItem(item: TrashedMediaItem) {
        viewModelScope.launch {
            isBusy.value = true
            runCatching {
                recycleBinManager.restoreItem(item)
            }.onSuccess {
                mediaStoreRepository.refresh()
                statusMessage.value = UiText.StringResource(
                    R.string.recycle_status_restored_single,
                    item.originalDisplayName
                )
            }.onFailure { err ->
                statusMessage.value = UiText.StringResource(
                    R.string.recycle_status_restore_failed,
                    err.message?.takeIf { it.isNotBlank() } ?: UiText.StringResource(R.string.common_unknown)
                )
            }
            isBusy.value = false
        }
    }

    fun restoreSelected() {
        val ids = selectedIds.value
        val toRestore = uiState.value.items.filter { it.id in ids }
        if (toRestore.isEmpty()) return
        selectedIds.value = emptySet()
        viewModelScope.launch {
            isBusy.value = true
            var ok = 0
            var failed = 0
            for (item in toRestore) {
                runCatching { recycleBinManager.restoreItem(item) }
                    .onSuccess { ok++ }
                    .onFailure { failed++ }
            }
            mediaStoreRepository.refresh()
            statusMessage.value = if (failed == 0) {
                UiText.PluralResource(R.plurals.recycle_status_restored_batch, ok)
            } else {
                UiText.PluralResource(R.plurals.recycle_status_restored_partial, ok, ok, failed)
            }
            isBusy.value = false
        }
    }

    fun permanentlyDeleteSelected() {
        val ids = selectedIds.value
        if (ids.isEmpty()) return
        selectedIds.value = emptySet()
        viewModelScope.launch {
            isBusy.value = true
            val deleted = recycleBinManager.permanentlyDelete(ids)
            statusMessage.value = UiText.PluralResource(R.plurals.health_status_permanently_deleted, deleted)
            isBusy.value = false
        }
    }

    fun permanentlyDeleteItem(item: TrashedMediaItem) {
        viewModelScope.launch {
            isBusy.value = true
            recycleBinManager.permanentlyDelete(listOf(item.id))
            statusMessage.value = UiText.StringResource(
                R.string.recycle_status_deleted_single,
                item.originalDisplayName
            )
            isBusy.value = false
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            isBusy.value = true
            val count = recycleBinManager.emptyTrash()
            selectedIds.value = emptySet()
            statusMessage.value = UiText.PluralResource(R.plurals.recycle_status_emptied, count)
            isBusy.value = false
        }
    }

    fun clearStatusMessage() {
        statusMessage.value = null
    }

    companion object {
        fun factory(
            recycleBinManager: RecycleBinManager,
            mediaStoreRepository: MediaStoreRepository,
            appSettingsPreferences: AppSettingsPreferences
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return RecycleBinViewModel(
                    recycleBinManager = recycleBinManager,
                    mediaStoreRepository = mediaStoreRepository,
                    appSettingsPreferences = appSettingsPreferences
                ) as T
            }
        }
    }
}
