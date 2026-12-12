package com.danielsapps.suite1337.ui.transfer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDashboardState
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TransfersQueueUiState(
    val dashboard: TransfersQueueDashboardState = TransfersQueueDashboardState(),
    val statusFilter: TransfersQueueStatusFilter = TransfersQueueStatusFilter.ALL_INCOMPLETE,
    val directionFilter: TransfersQueueDirectionFilter = TransfersQueueDirectionFilter.ALL,
    val mechanismFilter: TransfersQueueMechanismFilter = TransfersQueueMechanismFilter.ALL,
    val filteredItems: List<UnifiedTransferItem> = emptyList(),
    val pendingCancelItem: UnifiedTransferItem? = null,
    val focusedTransferId: String? = null,
    val focusedHighlightNonce: String? = null
)

class TransfersQueueViewModel(
    private val registry: UnifiedTransferRegistry
) : ViewModel() {
    private val statusFilter = MutableStateFlow(TransfersQueueStatusFilter.ALL_INCOMPLETE)
    private val directionFilter = MutableStateFlow(TransfersQueueDirectionFilter.ALL)
    private val mechanismFilter = MutableStateFlow(TransfersQueueMechanismFilter.ALL)
    private val pendingCancelItem = MutableStateFlow<UnifiedTransferItem?>(null)
    private val focusedTransferId = MutableStateFlow<String?>(null)
    private val focusedHighlightNonce = MutableStateFlow<String?>(null)

    val uiState: StateFlow<TransfersQueueUiState> = combine(
        registry.dashboardState,
        statusFilter,
        directionFilter,
        mechanismFilter,
        pendingCancelItem,
        focusedTransferId,
        focusedHighlightNonce
    ) { values ->
        val dashboard = values[0] as TransfersQueueDashboardState
        val status = values[1] as TransfersQueueStatusFilter
        val dir = values[2] as TransfersQueueDirectionFilter
        val mech = values[3] as TransfersQueueMechanismFilter
        val pendingCancel = values[4] as UnifiedTransferItem?
        val focusId = values[5] as String?
        val focusNonce = values[6] as String?
        val filtered = QueueDeepLinkFocusResolver.filterTransfers(dashboard.items, status, dir, mech)
        TransfersQueueUiState(
            dashboard = dashboard,
            statusFilter = status,
            directionFilter = dir,
            mechanismFilter = mech,
            filteredItems = filtered,
            pendingCancelItem = pendingCancel,
            focusedTransferId = focusId,
            focusedHighlightNonce = focusNonce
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

    fun setStatusFilter(filter: TransfersQueueStatusFilter) {
        statusFilter.value = filter
    }

    fun setDirectionFilter(filter: TransfersQueueDirectionFilter) {
        directionFilter.value = filter
    }

    fun setMechanismFilter(filter: TransfersQueueMechanismFilter) {
        mechanismFilter.value = filter
    }

    fun requestCancelConfirm(item: UnifiedTransferItem?) {
        pendingCancelItem.value = item
    }

    fun pauseTransfer(transferId: String) = viewModelScope.launch {
        registry.pauseTransfer(transferId)
    }

    fun resumeTransfer(transferId: String) = viewModelScope.launch {
        registry.resumeTransfer(transferId)
    }

    fun allowMobileData(transferId: String) = viewModelScope.launch {
        registry.allowMobileDataForTransfer(transferId)
    }

    fun confirmCancelAndDelete(transferId: String) = viewModelScope.launch {
        pendingCancelItem.value = null
        registry.cancelAndDeletePartial(transferId)
    }

    fun resumeAll() = viewModelScope.launch { registry.resumeAll() }
    fun pauseAll() = viewModelScope.launch { registry.pauseAll() }
    fun allowMobileDataForQueued() = viewModelScope.launch { registry.allowMobileDataForQueued() }
    fun clearCompleted() = viewModelScope.launch { registry.clearCompleted() }
    fun cleanAbandonedPartials() = viewModelScope.launch { registry.cleanAbandonedPartials() }

    class Factory(
        private val registry: UnifiedTransferRegistry
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            TransfersQueueViewModel(registry) as T
    }
}
