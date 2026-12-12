package com.danielsapps.suite1337.ui.gallery

import android.content.IntentSender
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.providers.AiBatchRenameInput
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenamePreviewRow
import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.gallery.DateFixSourceMode
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.vision.QuotaBlockPromptState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BatchRenameTab(@param:StringRes @get:StringRes val labelRes: Int) {
    RENAME(R.string.batch_rename_tab_rename),
    DATE_FIX(R.string.batch_rename_tab_date_fix)
}

data class BatchRenameUiState(
    val activeTab: BatchRenameTab = BatchRenameTab.RENAME,
    val items: List<GalleryMediaItem> = emptyList(),
    val renameSpec: BatchRenameSpec = BatchRenameSpec(pattern = "{date}_{original}_{index}"),
    val dateMode: DateFixSourceMode = DateFixSourceMode.FROM_EXIF_DATE_TAKEN,
    val customDateInput: String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
    val writeExifJpeg: Boolean = true,
    val renamePreviews: List<BatchRenamePreviewRow> = emptyList(),
    val datePreviews: List<BatchRenamePreviewRow> = emptyList(),
    val isApplying: Boolean = false,
    val isSuggestingAiNames: Boolean = false,
    val aiStyleHint: String = "",
    val availableAiTargets: List<AiExecutionTarget> = emptyList(),
    val selectedAiTarget: AiExecutionTarget? = null,
    val aiSuggestionReasons: Map<String, String> = emptyMap(),
    val quotaBlockPrompt: QuotaBlockPromptState? = null,
    val pendingWriteIntentSender: IntentSender? = null,
    val statusMessage: UiText? = null
)

class BatchRenameViewModel(
    private val fixer: BatchRenameDateFixer,
    private val repository: MediaStoreRepository,
    private val inspector: MediaInspector,
    private val aiCoordinator: AiVisionAndCloudCoordinator? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(BatchRenameUiState())
    val uiState: StateFlow<BatchRenameUiState> = combine(
        _uiState,
        aiCoordinator?.observeAvailableTargets() ?: flowOf(emptyList())
    ) { state, targets ->
        val llmTargets = targets.filter { it != AiExecutionTarget.ON_DEVICE }
        val activeTarget = if (state.selectedAiTarget in llmTargets) {
            state.selectedAiTarget
        } else {
            llmTargets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM } ?: llmTargets.firstOrNull()
        }
        state.copy(
            availableAiTargets = llmTargets,
            selectedAiTarget = activeTarget
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BatchRenameUiState()
    )

    fun setActiveTab(tab: BatchRenameTab) {
        _uiState.update { it.copy(activeTab = tab) }
        if (tab == BatchRenameTab.DATE_FIX) {
            refreshDatePreviews()
        }
    }

    fun loadUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val allMedia = runCatching { repository.observeAllMedia().first() }.getOrDefault(emptyList())
            val byUri = allMedia.associateBy { it.uri }
            val resolved = uris.mapIndexed { idx, uri ->
                byUri[uri] ?: buildFallbackGalleryItem(uri, idx)
            }
            _uiState.update { it.copy(items = resolved, statusMessage = null) }
            refreshRenamePreviews()
            refreshDatePreviews()
        }
    }

    private suspend fun buildFallbackGalleryItem(uri: Uri, idx: Int): GalleryMediaItem {
        val meta = runCatching { inspector.inspect(uri) }.getOrNull()
        val name = meta?.fileName?.ifBlank { "media_${idx + 1}" } ?: "media_${idx + 1}"
        val ext = meta?.containerExtension ?: name.substringAfterLast('.', "")
        val isVideo = meta?.hasVideo == true
        return GalleryMediaItem(
            id = uri.toString(),
            mediaStoreId = null,
            uri = uri,
            displayName = name,
            mimeType = meta?.containerMimeType ?: if (isVideo) "video/mp4" else "image/jpeg",
            sizeBytes = meta?.fileSizeBytes ?: 0L,
            width = meta?.videoStream?.displayWidth ?: meta?.imageStream?.width ?: 0,
            height = meta?.videoStream?.displayHeight ?: meta?.imageStream?.height ?: 0,
            durationMs = meta?.durationMs ?: 0L,
            dateModifiedSec = System.currentTimeMillis() / 1000L,
            dateTakenMs = System.currentTimeMillis(),
            bucketId = "picked",
            bucketName = "",
            relativePath = "",
            isVideo = isVideo,
            extension = ext,
            isHiddenFile = false
        )
    }

    fun updatePattern(pattern: String) {
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(pattern = pattern)) }
        refreshRenamePreviews()
    }

    fun appendToken(token: String) {
        val cur = _uiState.value.renameSpec.pattern
        val sep = if (cur.isNotEmpty() && !cur.endsWith("_") && !cur.endsWith("-")) "_" else ""
        updatePattern("$cur$sep$token")
    }

    fun updatePrefix(prefix: String) {
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(prefix = prefix)) }
        refreshRenamePreviews()
    }

    fun updateSuffix(suffix: String) {
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(suffix = suffix)) }
        refreshRenamePreviews()
    }

    fun updateFindText(find: String) {
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(findText = find)) }
        refreshRenamePreviews()
    }

    fun updateReplaceText(replace: String) {
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(replaceText = replace)) }
        refreshRenamePreviews()
    }

    fun updateStartIndex(input: String) {
        val parsed = input.toIntOrNull()?.coerceIn(0, 99999) ?: 1
        _uiState.update { it.copy(renameSpec = it.renameSpec.copy(startIndex = parsed)) }
        refreshRenamePreviews()
    }

    fun setDateMode(mode: DateFixSourceMode) {
        _uiState.update { it.copy(dateMode = mode) }
        refreshDatePreviews()
    }

    fun updateCustomDateInput(input: String) {
        _uiState.update { it.copy(customDateInput = input) }
        refreshDatePreviews()
    }

    fun setWriteExifJpeg(enabled: Boolean) {
        _uiState.update { it.copy(writeExifJpeg = enabled) }
    }

    private fun refreshRenamePreviews() {
        val state = _uiState.value
        val previews = fixer.buildRenamePreviews(state.items, state.renameSpec)
        _uiState.update { it.copy(renamePreviews = previews) }
    }

    private fun refreshDatePreviews() {
        viewModelScope.launch {
            val state = _uiState.value
            val customMs = parseCustomDateMs(state.customDateInput) ?: System.currentTimeMillis()
            val previews = fixer.previewDateFixes(state.items, state.dateMode, customMs)
            _uiState.update { it.copy(datePreviews = previews) }
        }
    }

    private enum class PendingWriteAction { RENAME, DATE_FIX }
    private var pendingWriteAction: PendingWriteAction? = null

    fun applyRename() {
        val previews = _uiState.value.renamePreviews
        if (previews.isEmpty()) return
        val writeSender = fixer.createWriteRequestIfNeeded(previews.map { it.item })
        if (writeSender != null) {
            pendingWriteAction = PendingWriteAction.RENAME
            _uiState.update { it.copy(pendingWriteIntentSender = writeSender) }
            return
        }
        executeRenameNow()
    }

    fun applyDateFixes() {
        val rows = _uiState.value.datePreviews.filter { it.parsedTimestampMs != null }
        if (rows.isEmpty()) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.batch_rename_status_no_timestamps)) }
            return
        }
        val writeSender = fixer.createWriteRequestIfNeeded(rows.map { it.item })
        if (writeSender != null) {
            pendingWriteAction = PendingWriteAction.DATE_FIX
            _uiState.update { it.copy(pendingWriteIntentSender = writeSender) }
            return
        }
        executeDateFixesNow()
    }

    fun onWriteRequestCompleted(granted: Boolean) {
        val action = pendingWriteAction
        pendingWriteAction = null
        _uiState.update { it.copy(pendingWriteIntentSender = null) }
        if (!granted) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.batch_rename_status_write_denied)) }
            return
        }
        when (action) {
            PendingWriteAction.RENAME -> executeRenameNow()
            PendingWriteAction.DATE_FIX -> executeDateFixesNow()
            null -> Unit
        }
    }

    private fun executeRenameNow() {
        val previews = _uiState.value.renamePreviews
        if (previews.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isApplying = true, statusMessage = null) }
            val res = fixer.applyBatchRename(previews)
            repository.refresh()
            _uiState.update {
                it.copy(
                    isApplying = false,
                    statusMessage = if (res.failures.isEmpty()) {
                        UiText.PluralResource(R.plurals.batch_rename_status_renamed, res.succeededCount)
                    } else {
                        UiText.PluralResource(
                            R.plurals.batch_rename_status_renamed_partial,
                            res.succeededCount,
                            res.succeededCount,
                            res.failures.size
                        )
                    }
                )
            }
        }
    }

    private fun executeDateFixesNow() {
        val rows = _uiState.value.datePreviews.filter { it.parsedTimestampMs != null }
        if (rows.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isApplying = true, statusMessage = null) }
            val res = fixer.applyDateFixes(rows, writeExifDateForJpeg = _uiState.value.writeExifJpeg)
            repository.refresh()
            _uiState.update {
                it.copy(
                    isApplying = false,
                    statusMessage = if (res.failures.isEmpty()) {
                        UiText.PluralResource(R.plurals.batch_rename_status_dates_updated, res.succeededCount)
                    } else {
                        UiText.PluralResource(
                            R.plurals.batch_rename_status_dates_partial,
                            res.succeededCount,
                            res.succeededCount,
                            res.failures.size
                        )
                    }
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun selectAiTarget(target: AiExecutionTarget) {
        _uiState.update { it.copy(selectedAiTarget = target) }
    }

    fun updateAiStyleHint(hint: String) {
        _uiState.update { it.copy(aiStyleHint = hint) }
    }

    fun dismissQuotaBlockPrompt() {
        _uiState.update { it.copy(quotaBlockPrompt = null) }
    }

    fun suggestFilenamesWithAi(
        defaultStyleHint: String = "",
        defaultQuotaReason: String = ""
    ) {
        val coord = aiCoordinator ?: return
        val state = uiState.value
        val target = state.selectedAiTarget ?: return
        if (state.items.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSuggestingAiNames = true, statusMessage = null) }
            try {
                val protectedBuckets = coord.protectedBucketIds()
                val allowedItems = if (target.isExternalCloud) {
                    state.items.filterNot { item ->
                        val locPath = if (item.relativePath.isNotBlank()) {
                            "/storage/emulated/0/${item.relativePath.trim('/')}/${item.displayName}"
                        } else {
                            item.uri.toString()
                        }
                        item.isHiddenFile ||
                            item.bucketId.startsWith("hidden:", ignoreCase = true) ||
                            coord.privacyGuard.isProtectedMediaLocation(
                                localPathOrUri = locPath,
                                bucketId = item.bucketId,
                                protectedBucketIds = protectedBuckets
                            )
                    }
                } else {
                    state.items
                }
                val skippedCount = state.items.size - allowedItems.size
                if (allowedItems.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isSuggestingAiNames = false,
                            statusMessage = UiText.StringResource(R.string.batch_rename_status_ai_blocked_private)
                        )
                    }
                    return@launch
                }
                val inputs = allowedItems.map { item ->
                    AiBatchRenameInput(
                        id = item.id,
                        currentFileName = item.displayName,
                        exifDateIso = if (item.effectiveDateTakenMs > 0L) {
                            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(item.effectiveDateTakenMs))
                        } else null
                    )
                }
                val (suggestions, usage) = coord.suggestBatchRename(
                    target = target,
                    items = inputs,
                    namingStyleHint = state.aiStyleHint.ifBlank { defaultStyleHint }
                )
                val byId = suggestions.associateBy { it.id }
                val usedNames = HashSet<String>()
                val updatedRows = state.items.mapIndexed { idx, item ->
                    val ext = item.extension.ifBlank { item.displayName.substringAfterLast('.', "") }
                    val rawStem = byId[item.id]?.suggestedStem
                        ?: item.displayName.substringBeforeLast('.')
                    var candidate = if (ext.isNotBlank()) "${rawStem}.$ext" else rawStem
                    if (!usedNames.add(candidate.lowercase(Locale.US))) {
                        candidate = if (ext.isNotBlank()) "${rawStem}_${idx + 1}.$ext" else "${rawStem}_${idx + 1}"
                        usedNames.add(candidate.lowercase(Locale.US))
                    }
                    BatchRenamePreviewRow(item = item, newDisplayName = candidate)
                }
                val reasons = suggestions.associate { it.id to it.reason }
                val skipNote: Any = if (skippedCount > 0) {
                    UiText.StringResource(R.string.batch_rename_status_ai_skipped_note, skippedCount)
                } else {
                    ""
                }
                _uiState.update {
                    it.copy(
                        renamePreviews = updatedRows,
                        aiSuggestionReasons = reasons,
                        isSuggestingAiNames = false,
                        statusMessage = UiText.PluralResource(
                            R.plurals.batch_rename_status_ai_suggested,
                            suggestions.size,
                            suggestions.size,
                            skipNote,
                            usage.totalTokens
                        )
                    )
                }
            } catch (quotaEx: RemoteAiQuotaExceededException) {
                _uiState.update {
                    it.copy(
                        isSuggestingAiNames = false,
                        quotaBlockPrompt = QuotaBlockPromptState(
                            serviceId = quotaEx.serviceId,
                            reason = quotaEx.message ?: defaultQuotaReason,
                            capMetric = quotaEx.capMetric,
                            usedValue = quotaEx.usedValue,
                            capValue = quotaEx.capValue
                        )
                    )
                }
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        isSuggestingAiNames = false,
                        statusMessage = err.message?.takeIf { msg -> msg.isNotBlank() }?.let { msg ->
                            UiText.DynamicString(msg)
                        } ?: UiText.StringResource(R.string.batch_rename_status_ai_failed)
                    )
                }
            }
        }
    }

    private fun parseCustomDateMs(text: String): Long? {
        val formats = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")
        for (fmt in formats) {
            val parsed = runCatching {
                SimpleDateFormat(fmt, Locale.US).apply { isLenient = false }.parse(text.trim())?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    companion object {
        fun factory(
            fixer: BatchRenameDateFixer,
            repository: MediaStoreRepository,
            inspector: MediaInspector,
            aiCoordinator: AiVisionAndCloudCoordinator? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return BatchRenameViewModel(fixer, repository, inspector, aiCoordinator) as T
            }
        }
    }
}
