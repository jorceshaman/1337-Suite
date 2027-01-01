package com.danielsapps.suite1337.core.backup.telephony.role

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.danielsapps.suite1337.core.backup.telephony.SmsMessageRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory buffer capturing incoming SMS/MMS events received during the brief window where
 * 1337 Suite holds `RoleManager.ROLE_SMS` so zero messages are ever dropped.
 */
object IncomingSmsRoleBuffer {
    private val _receivedCount = MutableStateFlow(0)
    val receivedCount: StateFlow<Int> = _receivedCount.asStateFlow()

    private val lock = Any()
    private val bufferedSms = mutableListOf<SmsMessageRecord>()

    fun recordIncomingSms(record: SmsMessageRecord) {
        synchronized(lock) { bufferedSms += record }
        _receivedCount.update { it + 1 }
    }

    fun recordIncomingMmsNotification() {
        _receivedCount.update { it + 1 }
    }

    fun drainAndReset(): List<SmsMessageRecord> {
        val copy = synchronized(lock) {
            val snapshot = bufferedSms.toList()
            bufferedSms.clear()
            snapshot
        }
        _receivedCount.value = 0
        return copy
    }
}

/**
 * Disabled-by-default `SMS_DELIVER` receiver enabled strictly during temporary `ROLE_SMS`
 * restore/backup/delete windows. Reconstructs multi-part PDUs and writes directly into
 * `Telephony.Sms.Inbox.CONTENT_URI`.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return
        val grouped = LinkedHashMap<String, StringBuilder>()
        var dateMs = System.currentTimeMillis()
        var serviceCenter: String? = null
        var protocol = 0
        for (part in messages) {
            val sender = part.displayOriginatingAddress ?: part.originatingAddress ?: ""
            grouped.getOrPut(sender) { StringBuilder() }.append(part.messageBody.orEmpty())
            if (part.timestampMillis > 0L) dateMs = part.timestampMillis
            if (serviceCenter == null) serviceCenter = part.serviceCenterAddress
            protocol = part.protocolIdentifier
        }
        val resolver = context.contentResolver
        for ((address, bodyBuilder) in grouped) {
            val body = bodyBuilder.toString()
            val cv = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, dateMs)
                put(Telephony.Sms.DATE_SENT, dateMs)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                put(Telephony.Sms.PROTOCOL, protocol)
                serviceCenter?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
                runCatching {
                    put(Telephony.Sms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(context, address))
                }
            }
            runCatching { resolver.insert(Telephony.Sms.Inbox.CONTENT_URI, cv) }
            IncomingSmsRoleBuffer.recordIncomingSms(
                SmsMessageRecord(
                    protocol = protocol,
                    address = address,
                    dateMs = dateMs,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    body = body,
                    serviceCenter = serviceCenter,
                    read = 0,
                    dateSentMs = dateMs
                )
            )
        }
    }
}
