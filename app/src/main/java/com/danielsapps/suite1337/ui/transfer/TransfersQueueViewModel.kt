package com.danielsapps.suite1337.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.FgsQuotaSummary
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDashboardState
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HistoryRetentionPolicy
import com.danielsapps.suite1337.core.transfer.TransferConversionHistoryManager
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryCategory
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryFilterState
import com.danielsapps.suite1337.core.transfer.UnifiedHistoryRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TransfersQueueUiState(
    val dashboard: TransfersQueueDashboardState = TransfersQueueDashboardState(),
    val statusFilter: TransfersQueueStatusFilter = TransfersQueueStatusFilter.ALL_INCOMPLETE,
    val directionFilter: TransfersQueueDirectionFilter = TransfersQueueDirectionFilter.ALL,
    val mechanismFilter: TransfersQueueMechanismFilter = TransfersQueueMechanismFilter.ALL,
    val filteredItems: List<UnifiedTransferItem> = emptyList(),
    val pendingCancelItem: UnifiedTransferItem? = null,
    val focusedTransferId: String? = null,
    val focusedHighlightNonce: String? = null,
    val historyFilter: UnifiedHistoryFilterState = UnifiedHistoryFilterState(),
    val historyRecords: List<UnifiedHistoryRecord> = emptyList(),
    val availableHistoryMechanisms: List<String> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val serverConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
    val serviceQuotas: List<ServiceQuotaSnapshot> = emptyList(),
    val fgsQuotaSummary: FgsQuotaSummary = FgsQuotaSummary(),
    val radioDataUsage: RadioDataUsageSnapshot = RadioDataUsageSnapshot()
)

class TransfersQueueViewModel(
    private val registry: UnifiedTransferRegistry,
    private val historyManager: TransferConversionHistoryManager? = null,
    private val serviceQuotaMonitor: ServiceQuotaMonitor? = null,
    settingsFlow: Flow<AppSettings> = flowOf(AppSettings()),
    serverConfigsFlow: Flow<Map<RemoteServiceId, RemoteServiceConfig>> = flowOf(emptyMap())
) : ViewModel() {
    private val statusFilter = MutableStateFlow(TransfersQueueStatusFilter.ALL_INCOMPLETE)
    private val directionFilter = MutableStateFlow(TransfersQueueDirectionFilter.ALL)
    private val mechanismFilter = MutableStateFlow(TransfersQueueMechanismFilter.ALL)
    private val pendingCancelItem = MutableStateFlow<UnifiedTransferItem?>(null)
    private val focusedTransferId = MutableStateFlow<String?>(null)
    private val focusedHighlightNonce = MutableStateFlow<String?>(null)
    private val historyFilter = MutableStateFlow(UnifiedHistoryFilterState())

    private val unfilteredHistoryFlow: Flow<List<UnifiedHistoryRecord>> =
        historyManager?.observeUnfilteredRecords() ?: flowOf(emptyList())

    private val quotaSnapshotsFlow: Flow<List<ServiceQuotaSnapshot>> =
        serviceQuotaMonitor?.quotas ?: flowOf(emptyList())

    private val fgsQuotaFlow: Flow<FgsQuotaSummary> =
        serviceQuotaMonitor?.fgsQuotaSummary ?: flowOf(FgsQuotaSummary())

    private val radioUsageFlow: Flow<RadioDataUsageSnapshot> =
        serviceQuotaMonitor?.radioDataUsage ?: flowOf(RadioDataUsageSnapshot())

    val uiState: StateFlow<TransfersQueueUiState> = combine(
        listOf(
            registry.dashboardState,
            statusFilter,
            directionFilter,
            mechanismFilter,
            pendingCancelItem,
            focusedTransferId,
            focusedHighlightNonce,
            historyFilter,
            unfilteredHistoryFlow,
            settingsFlow,
            serverConfigsFlow,
            quotaSnapshotsFlow,
            fgsQuotaFlow,
            radioUsageFlow
        )
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val dashboard = values[0] as TransfersQueueDashboardState
        val status = values[1] as TransfersQueueStatusFilter
        val dir = values[2] as TransfersQueueDirectionFilter
        val mech = values[3] as TransfersQueueMechanismFilter
        val pendingCancel = values[4] as UnifiedTransferItem?
        val focusId = values[5] as String?
        val focusNonce = values[6] as String?
        val hFilter = values[7] as UnifiedHistoryFilterState
        @Suppress("UNCHECKED_CAST")
        val allHistory = values[8] as List<UnifiedHistoryRecord>
        val settings = values[9] as AppSettings
        @Suppress("UNCHECKED_CAST")
        val configs = values[10] as Map<RemoteServiceId, RemoteServiceConfig>
        @Suppress("UNCHECKED_CAST")
        val quotas = values[11] as List<ServiceQuotaSnapshot>
        val fgs = values[12] as FgsQuotaSummary
        val radio = values[13] as RadioDataUsageSnapshot

        val filteredTransfers = QueueDeepLinkFocusResolver.filterTransfers(dashboard.items, status, dir, mech)
        val filteredHistory = TransferConversionHistoryManager.applyFilter(allHistory, hFilter)
        val mechanisms = allHistory.map { it.mechanismLabel }.filter { it.isNotBlank() }.distinct().sorted()
        TransfersQueueUiState(
            dashboard = dashboard,
            statusFilter = status,
            directionFilter = dir,
            mechanismFilter = mech,
            filteredItems = filteredTransfers,
            pendingCancelItem = pendingCancel,
            focusedTransferId = focusId,
            focusedHighlightNonce = focusNonce,
            historyFilter = hFilter,
            historyRecords = filteredHistory,
            availableHistoryMechanisms = mechanisms,
            settings = settings,
            serverConfigs = configs,
            serviceQuotas = quotas,
            fgsQuotaSummary = fgs,
            radioDataUsage = radio
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TransfersQueueUiState()
    )

    fun applyTransferFocus(transferId: String?, nonce: String): Int? {
        if (transferId.isNullOrBlank()) return null
        val plan = QueueDeepLinkFocusResolver.resolveTransferFocus(
            allItems = registry.dashboardState.value.items,
            focusTransferId = transferId,
            currentStatus = statusFilter.value,
            currentDirection = directionFilter.value,
            currentMechanism = mechanismFilter.value
        )
        statusFilter.value = plan.statusFilter
        directionFilter.value = plan.directionFilter
        mechanismFilter.value = plan.mechanismFilter
        focusedTransferId.value = transferId
        focusedHighlightNonce.value = nonce
        return plan.targetListIndex
    }

    fun setStatusFilter(filter: TransfersQueueStatusFilter) { statusFilter.value = filter }
    fun setDirectionFilter(filter: TransfersQueueDirectionFilter) { directionFilter.value = filter }
    fun setMechanismFilter(filter: TransfersQueueMechanismFilter) { mechanismFilter.value = filter }
    fun requestCancelConfirm(item: UnifiedTransferItem?) { pendingCancelItem.value = item }

    fun pauseTransfer(transferId: String) = viewModelScope.launch { registry.pauseTransfer(transferId) }
    fun resumeTransfer(transferId: String) = viewModelScope.launch { registry.resumeTransfer(transferId) }
    fun allowMobileData(transferId: String) = viewModelScope.launch { registry.allowMobileDataForTransfer(transferId) }
    fun confirmCancelAndDelete(transferId: String) = viewModelScope.launch {
        pendingCancelItem.value = null
        registry.cancelAndDeletePartial(transferId)
    }

    fun resumeAll() = viewModelScope.launch { registry.resumeAll() }
    fun pauseAll() = viewModelScope.launch { registry.pauseAll() }
    fun allowMobileDataForQueued() = viewModelScope.launch { registry.allowMobileDataForQueued() }
    fun clearCompleted() = viewModelScope.launch { registry.clearCompleted() }
    fun cleanAbandonedPartials() = viewModelScope.launch { registry.cleanAbandonedPartials() }

    // ---- Tab 3: History controls (strictly log-only) ----
    fun setHistoryCategory(category: UnifiedHistoryCategory) {
        historyFilter.update { it.copy(category = category) }
    }

    fun setHistoryMechanism(mechanismLabel: String?) {
        historyFilter.update { it.copy(mechanismLabel = mechanismLabel) }
    }

    fun setHistorySearchQuery(query: String) {
        historyFilter.update { it.copy(searchQuery = query) }
    }

    fun setSaveHistoryEnabled(enabled: Boolean) = viewModelScope.launch {
        historyManager?.setSaveHistoryEnabled(enabled)
    }

    fun setHistoryRetentionPolicy(policy: HistoryRetentionPolicy) = viewModelScope.launch {
        historyManager?.setRetentionPolicy(policy)
    }

    fun setExcludePrivateHidden(exclude: Boolean) = viewModelScope.launch {
        historyManager?.setExcludePrivateHidden(exclude)
    }

    fun deleteHistoryRecordLogOnly(record: UnifiedHistoryRecord) = viewModelScope.launch {
        historyManager?.deleteRecordLogOnly(record)
    }

    fun deleteHistoryRecordsLogOnly(records: List<UnifiedHistoryRecord>) = viewModelScope.launch {
        historyManager?.deleteRecordsLogOnly(records)
    }

    fun purgeAllHistoryLogsOnly() = viewModelScope.launch {
        historyManager?.purgeAllFinalizedLogsOnly()
    }

    class Factory(
        private val registry: UnifiedTransferRegistry,
        private val historyManager: TransferConversionHistoryManager? = null,
        private val serviceQuotaMonitor: ServiceQuotaMonitor? = null,
        private val settingsFlow: Flow<AppSettings> = flowOf(AppSettings()),
        private val serverConfigsFlow: Flow<Map<RemoteServiceId, RemoteServiceConfig>> = flowOf(emptyMap())
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            TransfersQueueViewModel(
                registry = registry,
                historyManager = historyManager,
                serviceQuotaMonitor = serviceQuotaMonitor,
                settingsFlow = settingsFlow,
                serverConfigsFlow = serverConfigsFlow
            ) as T
    }
}
