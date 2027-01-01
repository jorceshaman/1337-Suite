package com.danielsapps.suite1337.core.navigation

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import java.util.Objects
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioSurfaceKind {
    AUDIO_OR_AUDIOBOOK,
    LIVE_RADIO,
    VIDEO;

    companion object {
        fun fromStored(raw: String?): AudioSurfaceKind =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: AUDIO_OR_AUDIOBOOK
    }
}

sealed interface NotificationDeepLinkTarget {
    val kindKey: String
    val itemIdKey: String

    data class TransfersTab1(val focusTransferId: String? = null) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_TRANSFERS_TAB1
        override val itemIdKey: String = focusTransferId.orEmpty()
    }

    data class EditsConversionsTab2(val focusJobId: String? = null) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_EDITS_TAB2
        override val itemIdKey: String = focusJobId.orEmpty()
    }

    data class HistoryTab3(val focusRecordId: String? = null) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_HISTORY_TAB3
        override val itemIdKey: String = focusRecordId.orEmpty()
    }

    data class QuotasLimitsTab4(val focusServiceId: String? = null) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_QUOTAS_TAB4
        override val itemIdKey: String = focusServiceId.orEmpty()
    }

    data class FolderSyncScreenTarget(
        val focusProfileId: String? = null,
        val openConflictSheet: Boolean = false
    ) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_FOLDER_SYNC
        override val itemIdKey: String = focusProfileId.orEmpty()
    }

    data class ActiveAudioPlayer(
        val playerSurface: AudioSurfaceKind = AudioSurfaceKind.AUDIO_OR_AUDIOBOOK,
        val requiresPrivacyUnlock: Boolean = false
    ) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_AUDIO_PLAYER
        override val itemIdKey: String = playerSurface.name
    }

    data class RingingRadioAlarm(val alarmId: String? = null) : NotificationDeepLinkTarget {
        override val kindKey: String = KIND_RADIO_ALARM
        override val itemIdKey: String = alarmId.orEmpty()
    }

    companion object {
        const val KIND_TRANSFERS_TAB1 = "transfers_tab1"
        const val KIND_EDITS_TAB2 = "edits_tab2"
        const val KIND_HISTORY_TAB3 = "history_tab3"
        const val KIND_QUOTAS_TAB4 = "quotas_tab4"
        const val KIND_FOLDER_SYNC = "folder_sync"
        const val KIND_AUDIO_PLAYER = "audio_player"
        const val KIND_RADIO_ALARM = "radio_alarm"
    }
}

data class NotificationDeepLinkEvent(
    val eventNonce: String,
    val target: NotificationDeepLinkTarget
)

/**
 * Pure-JVM intent codec + deterministic `PendingIntent` builder so concurrent notifications
 * (e.g. thumbnail generation, file edit, transfer, sync summary, audio, alarm) never overwrite
 * each other's extras and cold-start / warm-tap replays are deduplicated by `eventNonce`.
 */
object NotificationDeepLinkRouter {
    const val EXTRA_DEEP_LINK_KIND = "extra_suite1337_dl_kind"
    const val EXTRA_DEEP_LINK_ITEM_ID = "extra_suite1337_dl_item_id"
    const val EXTRA_DEEP_LINK_AUDIO_SURFACE = "extra_suite1337_dl_audio_surface"
    const val EXTRA_DEEP_LINK_REQUIRES_UNLOCK = "extra_suite1337_dl_requires_unlock"
    const val EXTRA_DEEP_LINK_OPEN_CONFLICTS = "extra_suite1337_dl_open_sync_conflicts"
    const val EXTRA_DEEP_LINK_NONCE = "extra_suite1337_dl_nonce"

    fun computeRequestCode(targetKind: String, targetItemId: String?): Int =
        Objects.hash(targetKind, targetItemId.orEmpty())

    fun computeRequestCode(target: NotificationDeepLinkTarget): Int =
        computeRequestCode(target.kindKey, target.itemIdKey)

    fun buildActivityIntent(
        context: Context,
        target: NotificationDeepLinkTarget,
        eventNonce: String = newNonce(target)
    ): Intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(EXTRA_DEEP_LINK_KIND, target.kindKey)
        putExtra(EXTRA_DEEP_LINK_ITEM_ID, target.itemIdKey)
        putExtra(EXTRA_DEEP_LINK_NONCE, eventNonce)
        when (target) {
            is NotificationDeepLinkTarget.ActiveAudioPlayer -> {
                putExtra(EXTRA_DEEP_LINK_AUDIO_SURFACE, target.playerSurface.name)
                putExtra(EXTRA_DEEP_LINK_REQUIRES_UNLOCK, target.requiresPrivacyUnlock)
            }
            is NotificationDeepLinkTarget.FolderSyncScreenTarget -> {
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "folder_sync")
                if (target.openConflictSheet) {
                    putExtra(EXTRA_DEEP_LINK_OPEN_CONFLICTS, true)
                }
            }
            is NotificationDeepLinkTarget.TransfersTab1 -> {
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "transfers_queue?tab=uploads")
            }
            is NotificationDeepLinkTarget.EditsConversionsTab2 -> {
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "transfers_queue?tab=edits")
            }
            is NotificationDeepLinkTarget.HistoryTab3 -> {
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "transfers_queue?tab=history")
            }
            is NotificationDeepLinkTarget.QuotasLimitsTab4 -> {
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "transfers_queue?tab=quotas")
            }
            is NotificationDeepLinkTarget.RingingRadioAlarm -> {
                putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, target.alarmId.orEmpty())
            }
        }
    }

    fun buildPendingIntent(
        context: Context,
        target: NotificationDeepLinkTarget,
        eventNonce: String = newNonce(target)
    ): PendingIntent = PendingIntent.getActivity(
        context,
        computeRequestCode(target),
        buildActivityIntent(context, target, eventNonce),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun newNonce(target: NotificationDeepLinkTarget): String =
        "${target.kindKey}:${target.itemIdKey}:${SystemClock.elapsedRealtimeNanos()}"

    fun parseTarget(
        kind: String?,
        itemId: String?,
        audioSurface: String? = null,
        requiresPrivacyUnlock: Boolean = false,
        legacyRoute: String? = null,
        legacyAlarmId: String? = null,
        openConflictSheet: Boolean = false
    ): NotificationDeepLinkTarget? {
        val cleanKind = kind?.trim().orEmpty()
        val cleanId = itemId?.trim()?.takeIf { it.isNotEmpty() }
        return when (cleanKind) {
            NotificationDeepLinkTarget.KIND_TRANSFERS_TAB1 ->
                NotificationDeepLinkTarget.TransfersTab1(focusTransferId = cleanId)
            NotificationDeepLinkTarget.KIND_EDITS_TAB2 ->
                NotificationDeepLinkTarget.EditsConversionsTab2(focusJobId = cleanId)
            NotificationDeepLinkTarget.KIND_HISTORY_TAB3 ->
                NotificationDeepLinkTarget.HistoryTab3(focusRecordId = cleanId)
            NotificationDeepLinkTarget.KIND_QUOTAS_TAB4 ->
                NotificationDeepLinkTarget.QuotasLimitsTab4(focusServiceId = cleanId)
            NotificationDeepLinkTarget.KIND_FOLDER_SYNC ->
                NotificationDeepLinkTarget.FolderSyncScreenTarget(
                    focusProfileId = cleanId,
                    openConflictSheet = openConflictSheet
                )
            NotificationDeepLinkTarget.KIND_AUDIO_PLAYER ->
                NotificationDeepLinkTarget.ActiveAudioPlayer(
                    playerSurface = AudioSurfaceKind.fromStored(audioSurface),
                    requiresPrivacyUnlock = requiresPrivacyUnlock
                )
            NotificationDeepLinkTarget.KIND_RADIO_ALARM ->
                NotificationDeepLinkTarget.RingingRadioAlarm(alarmId = cleanId)
            else -> when {
                !legacyAlarmId.isNullOrBlank() ->
                    NotificationDeepLinkTarget.RingingRadioAlarm(alarmId = legacyAlarmId.trim())
                legacyRoute == "folder_sync" ->
                    NotificationDeepLinkTarget.FolderSyncScreenTarget(
                        focusProfileId = cleanId,
                        openConflictSheet = openConflictSheet
                    )
                legacyRoute == "transfers_queue" ->
                    NotificationDeepLinkTarget.TransfersTab1(focusTransferId = cleanId)
                legacyRoute == "transfers_queue?tab=uploads" ->
                    NotificationDeepLinkTarget.TransfersTab1(focusTransferId = cleanId)
                legacyRoute == "batch_queue" || legacyRoute == "transfers_queue?tab=edits" ->
                    NotificationDeepLinkTarget.EditsConversionsTab2(focusJobId = cleanId)
                legacyRoute == "edit_history" || legacyRoute == "transfers_queue?tab=history" ->
                    NotificationDeepLinkTarget.HistoryTab3(focusRecordId = cleanId)
                legacyRoute == "service_limits" || legacyRoute == "quotas" || legacyRoute == "transfers_queue?tab=quotas" ->
                    NotificationDeepLinkTarget.QuotasLimitsTab4(focusServiceId = cleanId)
                else -> null
            }
        }
    }

    fun parseEventFromIntent(intent: Intent?): NotificationDeepLinkEvent? {
        if (intent == null) return null
        val kind = intent.getStringExtra(EXTRA_DEEP_LINK_KIND)
        val itemId = intent.getStringExtra(EXTRA_DEEP_LINK_ITEM_ID)
        val surface = intent.getStringExtra(EXTRA_DEEP_LINK_AUDIO_SURFACE)
        val requiresUnlock = intent.getBooleanExtra(EXTRA_DEEP_LINK_REQUIRES_UNLOCK, false)
        val openConflicts = intent.getBooleanExtra(EXTRA_DEEP_LINK_OPEN_CONFLICTS, false)
        val legacyRoute = intent.getStringExtra(MainActivity.EXTRA_OPEN_ROUTE)
        val legacyAlarmId = intent.getStringExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID)
        val target = parseTarget(
            kind = kind,
            itemId = itemId,
            audioSurface = surface,
            requiresPrivacyUnlock = requiresUnlock,
            legacyRoute = legacyRoute,
            legacyAlarmId = legacyAlarmId,
            openConflictSheet = openConflicts
        ) ?: return null
        val nonce = intent.getStringExtra(EXTRA_DEEP_LINK_NONCE)
            ?.takeIf { it.isNotBlank() }
            ?: "legacy:${target.kindKey}:${target.itemIdKey}"
        return NotificationDeepLinkEvent(eventNonce = nonce, target = target)
    }

    fun clearIntentExtras(intent: Intent?) {
        if (intent == null) return
        intent.removeExtra(EXTRA_DEEP_LINK_KIND)
        intent.removeExtra(EXTRA_DEEP_LINK_ITEM_ID)
        intent.removeExtra(EXTRA_DEEP_LINK_AUDIO_SURFACE)
        intent.removeExtra(EXTRA_DEEP_LINK_REQUIRES_UNLOCK)
        intent.removeExtra(EXTRA_DEEP_LINK_OPEN_CONFLICTS)
        intent.removeExtra(EXTRA_DEEP_LINK_NONCE)
        intent.removeExtra(MainActivity.EXTRA_OPEN_ROUTE)
        intent.removeExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID)
    }
}

/**
 * Single-consumption coordinator guaranteeing cold-start (`onCreate`) and warm (`onNewIntent`)
 * notification taps dispatch once even across configuration changes.
 */
class NotificationDeepLinkCoordinator {
    private val lock = Any()
    private val consumedNonces = LinkedHashSet<String>()
    private val _pendingEvent = MutableStateFlow<NotificationDeepLinkEvent?>(null)
    val pendingEvent: StateFlow<NotificationDeepLinkEvent?> = _pendingEvent.asStateFlow()

    fun ingestIntent(intent: Intent?): Boolean {
        val event = NotificationDeepLinkRouter.parseEventFromIntent(intent) ?: return false
        val accepted = ingestEvent(event)
        if (accepted) {
            NotificationDeepLinkRouter.clearIntentExtras(intent)
        }
        return accepted
    }

    fun ingestEvent(event: NotificationDeepLinkEvent): Boolean {
        synchronized(lock) {
            if (event.eventNonce in consumedNonces) return false
            if (_pendingEvent.value?.eventNonce == event.eventNonce) return false
            _pendingEvent.value = event
            return true
        }
    }

    fun markConsumed(eventNonce: String) {
        synchronized(lock) {
            consumedNonces.add(eventNonce)
            while (consumedNonces.size > MAX_CONSUMED_NONCES) {
                val iter = consumedNonces.iterator()
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
            if (_pendingEvent.value?.eventNonce == eventNonce) {
                _pendingEvent.value = null
            }
        }
    }

    fun isConsumed(eventNonce: String): Boolean = synchronized(lock) { eventNonce in consumedNonces }

    companion object {
        private const val MAX_CONSUMED_NONCES = 256
    }
}
