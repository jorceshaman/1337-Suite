package com.danielsapps.suite1337.core.worker

import com.danielsapps.suite1337.core.ui.UiText
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Engine families surfaced as a badge on `TransfersQueueScreen` Tab 2 (*Edits & Conversions*). */
enum class EditConversionKind {
    /** Recursive folder + subfolder `thumbs.1337db` pre-generation. */
    RECURSIVE_THUMBNAILS,
    /** Global missing-file pruning and atomic compaction across mirrored `thumbs.1337db` files. */
    THUMB_DB_PRUNE_COMPACT,
    /** Independent background Internet Radio / HLS / Live TV lossless DVR recorder. */
    LIVE_STREAM_DVR,
    /** Offline Kokoro / Piper neural TTS chaptered `.m4b` audiobook export. */
    NEURAL_AUDIOBOOK_M4B,
    /** Progressive full-book Audiobook Companion Read-Along self-corrected alignment & sidecar export. */
    AUDIOBOOK_READ_ALONG_SYNC,
    /** Full-PDF rolling PP-OCR indexing + Read-Along sync for scanned PDFs. */
    PDF_OCR_AND_SYNC,
    /** Editable OpenXML `.pptx`, Vertical Long Image, Watermark/Bates, or Overlay Translation export. */
    DOCUMENT_TOOLKIT_EXPORT,
    /** App Manager APK/APKS/XAPK backup, auto-archive, retention pruning, and batch restore jobs. */
    APP_BACKUP_RESTORE,
    /** System Maid & Cleaner scans, safe cleans, SQLite VACUUM, and scheduled maintenance runs. */
    SYSTEM_MAID,
    /** SMS, MMS, RCS & Call Log streaming backup, archive merge, restore, and media extraction jobs. */
    TELEPHONY_BACKUP_RESTORE,
    /** Async Find & Replace in Files directory scans and confirmed batch `.1337part` writes. */
    FIND_IN_FILES,
    /** Debounced local Watch-Folder automation rules (convert, strip EXIF/GPS, compress, sort). */
    WATCH_FOLDER_AUTOMATION,
    /** General media/archive/AI/workflow/format-conversion batch jobs mirrored from WorkManager FGS sessions. */
    FILE_EDIT_OR_CONVERSION
}

enum class EditConversionJobState {
    QUEUED,
    RUNNING,
    PAUSED,

    /** Parked by the system (transfer yield, Wi-Fi drop, FGS timeout) — see [EditConversionDelayReason]. */
    DELAYED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
    val isIncomplete: Boolean get() = !isTerminal
}

enum class EditConversionDelayReason {
    NONE,
    USER_PAUSED,

    /** An SMB file transfer on the same `serverId` is moving bytes (`PAUSED_FOR_TRANSFER`). */
    PAUSED_FOR_TRANSFER,
    WAITING_FOR_NETWORK,

    /** `mediaProcessing` FGS `onTimeout()` checkpoint; resumes automatically via WorkManager retry. */
    FGS_TIMEOUT_CHECKPOINT
}

/**
 * Immutable snapshot of one edit/conversion job as shown in Tab 2. Strings shown to the user are
 * composed in the UI from these fields via `@StringRes`; only user data (folder names / paths) is stored.
 */
data class EditConversionJobItem(
    val jobId: String,
    val kind: EditConversionKind,
    val rootLabel: String,
    val activePath: String = "",
    val state: EditConversionJobState = EditConversionJobState.QUEUED,
    val delayReason: EditConversionDelayReason = EditConversionDelayReason.NONE,
    val percent: Int = 0,
    val unitsDone: Int = 0,
    val unitsTotal: Int = 0,
    val itemsDone: Int = 0,
    val itemsTotal: Int = 0,
    val itemsPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
    val failedItems: Int = 0,
    val errorDetail: String? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val locationKeyId: String = "",
    val locationDisplayName: UiText? = null,
    val locationProtocolBadge: String = "",
    val locationShortLabel: UiText? = null,
    val queuePosition: Int = 0,
    val queuedCountForLocation: Int = 0,
    val transferHostLabel: String = ""
) {
    val canPause: Boolean get() = state == EditConversionJobState.RUNNING || state == EditConversionJobState.DELAYED
    val canResume: Boolean get() = state == EditConversionJobState.PAUSED
    val canCancel: Boolean get() = state.isIncomplete
    val canRetry: Boolean get() = state == EditConversionJobState.FAILED || state == EditConversionJobState.CANCELLED
    val showRunNext: Boolean get() = state == EditConversionJobState.QUEUED && queuePosition > 0
    val canRunNext: Boolean get() = state == EditConversionJobState.QUEUED && queuePosition > 1
    val canCancelQueuedForLocation: Boolean get() = locationKeyId.isNotBlank() && queuedCountForLocation > 0
}

/** Control surface the owning engine registers so Tab 2 buttons and the notification can drive it. */
interface EditConversionJobActions {
    fun pause()
    fun resume()
    fun cancel()
    fun retry()
    fun runNext() {}
    fun cancelQueuedForLocation() {}
}

/**
 * Process-wide registry behind `TransfersQueueScreen` **Tab 2: Edits & Conversions**. Engines publish
 * [EditConversionJobItem] snapshots (callers throttle to `500 ms`; state changes are always immediate)
 * and register [EditConversionJobActions]; the UI observes [items] and calls the `pause/resume/cancel/retry`
 * entry points below.
 */
class UnifiedEditConversionRegistry(
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val _items = MutableStateFlow<List<EditConversionJobItem>>(emptyList())
    val items: StateFlow<List<EditConversionJobItem>> = _items.asStateFlow()

    private val actions = ConcurrentHashMap<String, EditConversionJobActions>()

    fun register(item: EditConversionJobItem, jobActions: EditConversionJobActions) {
        actions[item.jobId] = jobActions
        publish(item)
    }

    /** Inserts or replaces the snapshot for [EditConversionJobItem.jobId], preserving list order. */
    fun publish(item: EditConversionJobItem) {
        val stamped = item.copy(
            createdAtMs = item.createdAtMs.takeIf { it > 0L } ?: clockMs(),
            updatedAtMs = clockMs()
        )
        _items.update { current ->
            val idx = current.indexOfFirst { it.jobId == stamped.jobId }
            if (idx < 0) current + stamped
            else current.toMutableList().also { it[idx] = stamped.copy(createdAtMs = current[idx].createdAtMs) }
        }
    }

    fun get(jobId: String): EditConversionJobItem? = _items.value.firstOrNull { it.jobId == jobId }

    fun pause(jobId: String) { actions[jobId]?.pause() }
    fun resume(jobId: String) { actions[jobId]?.resume() }
    fun cancel(jobId: String) { actions[jobId]?.cancel() }
    fun retry(jobId: String) { actions[jobId]?.retry() }
    fun runNext(jobId: String) { actions[jobId]?.runNext() }

    fun cancelQueuedForLocation(locationKeyId: String) {
        if (locationKeyId.isBlank()) return
        val matching = _items.value.filter { it.locationKeyId == locationKeyId }
        val action = matching.firstOrNull { it.state == EditConversionJobState.QUEUED }?.let { actions[it.jobId] }
            ?: matching.firstOrNull { it.state.isIncomplete }?.let { actions[it.jobId] }
            ?: matching.firstNotNullOfOrNull { actions[it.jobId] }
        if (action != null) {
            action.cancelQueuedForLocation()
        } else {
            matching.filter { it.state == EditConversionJobState.QUEUED }.forEach { cancel(it.jobId) }
        }
    }

    fun pauseAll() = _items.value.filter { it.canPause }.forEach { pause(it.jobId) }
    fun resumeAll() = _items.value.filter { it.canResume }.forEach { resume(it.jobId) }

    fun remove(jobId: String) {
        actions.remove(jobId)
        _items.update { list -> list.filterNot { it.jobId == jobId } }
    }

    /** Drops completed / failed / cancelled rows (the history roll-over target). */
    fun clearFinished() {
        val finished = _items.value.filter { it.state.isTerminal }.map { it.jobId }
        finished.forEach { actions.remove(it) }
        _items.update { list -> list.filterNot { it.state.isTerminal } }
    }

    fun activeCount(): Int = _items.value.count { it.state.isIncomplete }
}
