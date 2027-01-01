package com.danielsapps.suite1337.core.worker

import android.content.res.Resources
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.ui.UiText
import java.text.NumberFormat

/**
 * Localized one-line strings for an [EditConversionJobItem], shared by `TransfersQueueScreen` Tab 2 and the
 * single-slot foreground notification so both always read identically.
 */
object EditConversionJobText {

    fun resolveUiText(res: Resources, text: UiText): String = when (text) {
        is UiText.DynamicString -> text.value
        is UiText.StringResource -> {
            if (text.args.isEmpty()) {
                res.getString(text.id)
            } else {
                val resolved = Array<Any>(text.args.size) { i ->
                    val arg = text.args[i]
                    if (arg is UiText) resolveUiText(res, arg) else arg
                }
                res.getString(text.id, *resolved)
            }
        }
        is UiText.PluralResource -> {
            if (text.args.isEmpty()) {
                res.getQuantityString(text.id, text.count, text.count)
            } else {
                val resolved = Array<Any>(text.args.size) { i ->
                    val arg = text.args[i]
                    if (arg is UiText) resolveUiText(res, arg) else arg
                }
                res.getQuantityString(text.id, text.count, *resolved)
            }
        }
    }

    fun title(res: Resources, item: EditConversionJobItem): String = when (item.kind) {
        EditConversionKind.THUMB_DB_PRUNE_COMPACT -> res.getString(R.string.edit_conv_title_thumb_prune_compact)
        EditConversionKind.RECURSIVE_THUMBNAILS -> res.getString(R.string.recursive_thumbs_job_title, item.rootLabel)
        EditConversionKind.LIVE_STREAM_DVR -> res.getString(R.string.edit_conv_title_live_stream_dvr, item.rootLabel)
        EditConversionKind.NEURAL_AUDIOBOOK_M4B -> res.getString(R.string.neural_tts_m4b_job_title, item.rootLabel)
        EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC -> res.getString(R.string.read_along_sync_job_title, item.rootLabel)
        EditConversionKind.PDF_OCR_AND_SYNC -> res.getString(R.string.pdf_ocr_sync_job_title, item.rootLabel)
        EditConversionKind.DOCUMENT_TOOLKIT_EXPORT -> res.getString(R.string.doc_toolkit_job_title, item.rootLabel)
        EditConversionKind.APP_BACKUP_RESTORE -> res.getString(R.string.app_backup_job_title, item.rootLabel)
        EditConversionKind.SYSTEM_MAID -> res.getString(R.string.system_maid_job_title, item.rootLabel)
        EditConversionKind.TELEPHONY_BACKUP_RESTORE -> res.getString(R.string.telephony_backup_job_title, item.rootLabel)
        EditConversionKind.FIND_IN_FILES -> res.getString(R.string.notepad_find_in_files_job_title, item.rootLabel)
        EditConversionKind.WATCH_FOLDER_AUTOMATION -> res.getString(R.string.watch_folder_job_title, item.rootLabel)
        EditConversionKind.FILE_EDIT_OR_CONVERSION -> item.rootLabel
    }

    /** `"Folder 14 / 38 • 3,420 / 12,800 thumbnails"`. */
    fun progressLine(res: Resources, item: EditConversionJobItem): String {
        val fmt = NumberFormat.getIntegerInstance()
        if (item.kind == EditConversionKind.THUMB_DB_PRUNE_COMPACT) {
            return res.getString(
                R.string.edit_conv_progress_thumb_prune_compact,
                fmt.format(item.unitsDone),
                fmt.format(item.unitsTotal),
                fmt.format(item.itemsDone)
            )
        }
        if (item.kind == EditConversionKind.LIVE_STREAM_DVR) {
            val captured = ServiceQuotaMonitor.formatBytes(item.itemsDone.toLong().coerceAtLeast(0L) * 1024L)
            return if (item.unitsDone > 0) {
                res.getString(R.string.edit_conv_progress_live_stream_dvr, captured, item.unitsDone)
            } else {
                res.getString(R.string.edit_conv_progress_live_stream_dvr_simple, captured)
            }
        }
        if (item.kind == EditConversionKind.NEURAL_AUDIOBOOK_M4B) {
            return if (item.activePath.isNotBlank()) item.activePath else res.getString(R.string.neural_tts_m4b_job_detail_chapter, item.unitsDone, item.unitsTotal.coerceAtLeast(1), item.rootLabel)
        }
        if (item.kind == EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC) {
            return if (item.activePath.isNotBlank()) item.activePath else res.getString(R.string.read_along_sync_job_detail, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.PDF_OCR_AND_SYNC) {
            return if (item.activePath.isNotBlank()) item.activePath else res.getString(R.string.pdf_ocr_sync_job_detail, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.DOCUMENT_TOOLKIT_EXPORT) {
            return if (item.activePath.isNotBlank()) item.activePath else res.getString(R.string.doc_toolkit_job_detail, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.APP_BACKUP_RESTORE) {
            return if (item.activePath.isNotBlank()) item.activePath
            else res.getString(R.string.app_backup_job_progress, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.SYSTEM_MAID) {
            return if (item.activePath.isNotBlank()) item.activePath
            else res.getString(R.string.system_maid_job_progress, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.TELEPHONY_BACKUP_RESTORE) {
            return if (item.activePath.isNotBlank()) item.activePath
            else res.getString(R.string.telephony_backup_job_default_title)
        }
        if (item.kind == EditConversionKind.FIND_IN_FILES) {
            return if (item.activePath.isNotBlank()) item.activePath
            else res.getString(R.string.notepad_find_in_files_job_progress, item.unitsDone, item.unitsTotal.coerceAtLeast(1), item.itemsDone)
        }
        if (item.kind == EditConversionKind.WATCH_FOLDER_AUTOMATION) {
            return if (item.activePath.isNotBlank()) item.activePath
            else res.getString(R.string.watch_folder_job_progress, item.unitsDone, item.unitsTotal.coerceAtLeast(1))
        }
        if (item.kind == EditConversionKind.FILE_EDIT_OR_CONVERSION) {
            return item.activePath
        }
        return res.getString(
            R.string.thumb_queue_progress_active,
            fmt.format((item.unitsDone + 1).coerceAtMost(item.unitsTotal.coerceAtLeast(1))),
            fmt.format(item.unitsTotal),
            fmt.format(item.itemsDone),
            fmt.format(item.itemsTotal)
        )
    }

    /** `"Folder 14 / 38 • 3,420 / 12,800 thumbnails • 23.4 items/s"` while running with a live rate. */
    fun activeTelemetryLine(res: Resources, item: EditConversionJobItem): String {
        val base = progressLine(res, item)
        if (item.state != EditConversionJobState.RUNNING || item.itemsPerSecond <= 0.05) return base
        val speed = res.getString(
            R.string.edit_conversion_speed_items,
            NumberFormat.getNumberInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }.format(item.itemsPerSecond)
        )
        return "$base • $speed"
    }

    /** `"Queued #1 on Local Internal Storage — starts automatically when current Local job finishes"`. */
    fun queuedStatusLine(res: Resources, item: EditConversionJobItem): String? {
        if (item.state != EditConversionJobState.QUEUED || item.queuePosition <= 0) return null
        val locName = item.locationDisplayName?.let { resolveUiText(res, it) }.orEmpty()
        if (locName.isBlank()) return res.getString(R.string.thumb_queue_state_queued_pos, item.queuePosition)
        val shortName = item.locationShortLabel?.let { resolveUiText(res, it) }?.ifBlank { locName } ?: locName
        return if (item.queuePosition == 1) {
            res.getString(R.string.thumb_queue_waiting_slot_one, 1, locName, shortName)
        } else {
            res.getString(R.string.thumb_queue_waiting_slot_later, item.queuePosition, locName)
        }
    }

    /** `"23.4 items/s • ETA 6 min"`, or `null` while no rate is known yet. */
    fun speedAndEta(res: Resources, item: EditConversionJobItem): String? {
        if (item.state != EditConversionJobState.RUNNING || item.itemsPerSecond <= 0.05) return null
        val speed = res.getString(
            R.string.edit_conversion_speed_items,
            NumberFormat.getNumberInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 1
            }.format(item.itemsPerSecond)
        )
        val eta = item.etaSeconds?.let { res.getString(R.string.edit_conversion_eta, duration(res, it)) }
        return listOfNotNull(speed, eta).joinToString(" • ")
    }

    fun delayLabel(res: Resources, item: EditConversionJobItem): String? = when (item.delayReason) {
        EditConversionDelayReason.NONE -> null
        EditConversionDelayReason.USER_PAUSED -> res.getString(R.string.edit_conversion_delay_user_paused)
        EditConversionDelayReason.PAUSED_FOR_TRANSFER -> {
            if (item.transferHostLabel.isNotBlank()) {
                res.getString(R.string.edit_conversion_delay_transfer_on_host, item.transferHostLabel)
            } else {
                res.getString(R.string.edit_conversion_delay_transfer)
            }
        }
        EditConversionDelayReason.WAITING_FOR_NETWORK -> res.getString(R.string.edit_conversion_delay_network)
        EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT -> res.getString(R.string.edit_conversion_delay_fgs_timeout)
    }

    fun stateLabel(res: Resources, item: EditConversionJobItem): String = when (item.state) {
        EditConversionJobState.QUEUED -> {
            if (item.queuePosition > 0) {
                res.getString(R.string.thumb_queue_state_queued_pos, item.queuePosition)
            } else {
                res.getString(R.string.edit_conversion_state_queued)
            }
        }
        EditConversionJobState.RUNNING -> res.getString(R.string.edit_conversion_state_running)
        EditConversionJobState.PAUSED -> res.getString(R.string.edit_conversion_delay_user_paused)
        EditConversionJobState.DELAYED -> delayLabel(res, item) ?: res.getString(R.string.edit_conversion_state_queued)
        EditConversionJobState.COMPLETED -> res.getString(R.string.edit_conversion_state_completed)
        EditConversionJobState.FAILED -> res.getString(R.string.edit_conversion_state_failed)
        EditConversionJobState.CANCELLED -> res.getString(R.string.edit_conversion_state_cancelled)
    }

    /** Notification body: delay reason when parked, queued slot when waiting, else unit progress plus speed / ETA. */
    fun notificationDetail(res: Resources, item: EditConversionJobItem): String {
        queuedStatusLine(res, item)?.let { return it }
        val parts = buildList {
            delayLabel(res, item)?.let { add(it) }
            add(progressLine(res, item))
            speedAndEta(res, item)?.let { add(it) }
        }
        return parts.joinToString(" • ")
    }

    fun duration(res: Resources, seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        return when {
            s < 60L -> res.getString(R.string.edit_conversion_duration_seconds, s.toInt())
            s < 3_600L -> res.getString(R.string.edit_conversion_duration_minutes, (s / 60L).toInt())
            else -> res.getString(R.string.edit_conversion_duration_hours_minutes, (s / 3_600L).toInt(), ((s % 3_600L) / 60L).toInt())
        }
    }
}
