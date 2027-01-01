package com.danielsapps.suite1337.core.backup.telephony

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.LinkedHashMap

class TelephonyDedupIndex(
    val smsKeys: MutableSet<String> = HashSet(),
    val mmsKeys: MutableSet<String> = HashSet(),
    val mmsCanonicalTrIds: MutableSet<String> = HashSet(),
    val callKeys: MutableSet<String> = HashSet()
) {
    fun containsSms(sms: SmsMessageRecord): Boolean = TelephonyBackupRules.dedupKeyForSms(sms) in smsKeys
    fun addSms(sms: SmsMessageRecord) { smsKeys += TelephonyBackupRules.dedupKeyForSms(sms) }

    fun containsMms(mms: MmsMessageRecord): Boolean {
        val canonTr = TelephonyBackupRules.canonicalTrId(mms.trId)
        if (canonTr.isNotEmpty() && canonTr in mmsCanonicalTrIds) return true
        return TelephonyBackupRules.dedupKeyForMms(mms) in mmsKeys
    }

    fun addMms(mms: MmsMessageRecord) {
        val canonTr = TelephonyBackupRules.canonicalTrId(mms.trId)
        if (canonTr.isNotEmpty()) mmsCanonicalTrIds += canonTr
        mmsKeys += TelephonyBackupRules.dedupKeyForMms(mms)
    }

    fun containsCall(call: CallLogRecord): Boolean = TelephonyBackupRules.dedupKeyForCall(call) in callKeys
    fun addCall(call: CallLogRecord) { callKeys += TelephonyBackupRules.dedupKeyForCall(call) }
}

/**
 * Pure-JVM testable abstraction over Android SMS, MMS, CallLog, and Contacts ContentProviders.
 * Android `Telephony.Mms.DATE` / `DATE_SENT` are stored in seconds and converted cleanly to/from
 * SyncTech millisecond timestamps inside [AndroidTelephonyStoreGateway].
 */
interface TelephonyStoreGateway {
    fun countSms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long = 0L): Int
    fun streamSms(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long = 0L,
        onItem: (SmsMessageRecord) -> Unit
    )

    fun countMms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long = 0L): Int
    fun streamMms(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long = 0L,
        includeMedia: Boolean = true,
        onItem: (MmsMessageRecord) -> Unit
    )

    fun countCalls(filter: TelephonyBackupFilter, minDateExclusiveMs: Long = 0L): Int
    fun streamCalls(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long = 0L,
        onItem: (CallLogRecord) -> Unit
    )

    fun buildExistingDedupIndex(includeMessages: Boolean, includeCalls: Boolean): TelephonyDedupIndex
    fun restoreSmsBatch(records: List<SmsMessageRecord>, dedupIndex: TelephonyDedupIndex): Pair<Int, Int>
    fun restoreMmsRecord(record: MmsMessageRecord, dedupIndex: TelephonyDedupIndex): Boolean
    fun restoreCallBatch(records: List<CallLogRecord>, dedupIndex: TelephonyDedupIndex): Pair<Int, Int>

    fun deleteSmsAndMmsOlderThan(cutoffEpochMs: Long): Pair<Int, Int>
    fun deleteCallsOlderThan(cutoffEpochMs: Long): Int

    fun listConversationsSummary(): List<Pair<String, String>> = emptyList()
}

class AndroidTelephonyStoreGateway(
    context: Context
) : TelephonyStoreGateway {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver

    private val contactCache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 256
    }

    private fun hasReadContacts(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun resolveContactName(rawAddress: String): String {
        val clean = rawAddress.trim()
        if (clean.isEmpty() || clean.contains('~') || !hasReadContacts()) return TelephonyBackupRules.UNKNOWN_CONTACT
        synchronized(contactCache) { contactCache[clean]?.let { return it } }
        val resolved = runCatching {
            val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(clean))
            resolver.query(lookupUri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull() ?: TelephonyBackupRules.UNKNOWN_CONTACT
        synchronized(contactCache) { contactCache[clean] = resolved }
        return resolved
    }

    override fun countSms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long): Int {
        if (!filter.includeSms) return 0
        var count = 0
        streamSms(filter, minDateExclusiveMs) { count++ }
        return count
    }

    override fun streamSms(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long,
        onItem: (SmsMessageRecord) -> Unit
    ) {
        if (!filter.includeSms) return
        val proj = arrayOf(
            Telephony.Sms.PROTOCOL, Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.TYPE,
            Telephony.Sms.SUBJECT, Telephony.Sms.BODY, Telephony.Sms.SERVICE_CENTER, Telephony.Sms.READ,
            Telephony.Sms.STATUS, Telephony.Sms.LOCKED, Telephony.Sms.DATE_SENT, Telephony.Sms.SUBSCRIPTION_ID
        )
        val sel = if (minDateExclusiveMs > 0L) "${Telephony.Sms.DATE} > ?" else null
        val args = if (minDateExclusiveMs > 0L) arrayOf(minDateExclusiveMs.toString()) else null
        runCatching {
            resolver.query(Telephony.Sms.CONTENT_URI, proj, sel, args, "${Telephony.Sms.DATE} ASC")?.use { c ->
                val iProto = c.getColumnIndex(Telephony.Sms.PROTOCOL)
                val iAddr = c.getColumnIndex(Telephony.Sms.ADDRESS)
                val iDate = c.getColumnIndex(Telephony.Sms.DATE)
                val iType = c.getColumnIndex(Telephony.Sms.TYPE)
                val iSubj = c.getColumnIndex(Telephony.Sms.SUBJECT)
                val iBody = c.getColumnIndex(Telephony.Sms.BODY)
                val iSc = c.getColumnIndex(Telephony.Sms.SERVICE_CENTER)
                val iRead = c.getColumnIndex(Telephony.Sms.READ)
                val iStatus = c.getColumnIndex(Telephony.Sms.STATUS)
                val iLocked = c.getColumnIndex(Telephony.Sms.LOCKED)
                val iDateSent = c.getColumnIndex(Telephony.Sms.DATE_SENT)
                val iSubId = c.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                while (c.moveToNext()) {
                    val dateMs = if (iDate >= 0) c.getLong(iDate) else 0L
                    val addr = if (iAddr >= 0) c.getString(iAddr).orEmpty() else ""
                    if (!filter.matchesDate(dateMs, if (minDateExclusiveMs > 0L) minDateExclusiveMs else null)) continue
                    if (!filter.matchesAddress(addr)) continue
                    onItem(
                        SmsMessageRecord(
                            protocol = if (iProto >= 0 && !c.isNull(iProto)) c.getInt(iProto) else 0,
                            address = addr,
                            dateMs = dateMs,
                            type = if (iType >= 0) c.getInt(iType) else 1,
                            subject = if (iSubj >= 0) c.getString(iSubj) else null,
                            body = if (iBody >= 0) c.getString(iBody).orEmpty() else "",
                            serviceCenter = if (iSc >= 0) c.getString(iSc) else null,
                            read = if (iRead >= 0) c.getInt(iRead) else 1,
                            status = if (iStatus >= 0) c.getInt(iStatus) else -1,
                            locked = if (iLocked >= 0) c.getInt(iLocked) else 0,
                            dateSentMs = if (iDateSent >= 0) c.getLong(iDateSent) else 0L,
                            subId = if (iSubId >= 0) c.getInt(iSubId) else -1,
                            contactName = resolveContactName(addr)
                        )
                    )
                }
            }
        }
    }

    override fun countMms(filter: TelephonyBackupFilter, minDateExclusiveMs: Long): Int {
        if (!filter.includeMms) return 0
        var count = 0
        streamMms(filter, minDateExclusiveMs, includeMedia = false) { count++ }
        return count
    }

    override fun streamMms(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long,
        includeMedia: Boolean,
        onItem: (MmsMessageRecord) -> Unit
    ) {
        if (!filter.includeMms) return
        val minSec = if (minDateExclusiveMs > 0L) minDateExclusiveMs / 1000L else 0L
        val sel = if (minSec > 0L) "${Telephony.Mms.DATE} > ?" else null
        val args = if (minSec > 0L) arrayOf(minSec.toString()) else null
        val proj = arrayOf(
            Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.DATE_SENT, Telephony.Mms.MESSAGE_BOX,
            Telephony.Mms.MESSAGE_ID, Telephony.Mms.TRANSACTION_ID, Telephony.Mms.SUBJECT,
            Telephony.Mms.CONTENT_TYPE, Telephony.Mms.TEXT_ONLY, Telephony.Mms.SUBSCRIPTION_ID,
            Telephony.Mms.READ, Telephony.Mms.MESSAGE_TYPE, Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.MMS_VERSION, Telephony.Mms.LOCKED, Telephony.Mms.SEEN, "restricted"
        )
        runCatching {
            resolver.query(Telephony.Mms.CONTENT_URI, proj, sel, args, "${Telephony.Mms.DATE} ASC")?.use { c ->
                val iId = c.getColumnIndex(Telephony.Mms._ID)
                val iDate = c.getColumnIndex(Telephony.Mms.DATE)
                val iDateSent = c.getColumnIndex(Telephony.Mms.DATE_SENT)
                val iBox = c.getColumnIndex(Telephony.Mms.MESSAGE_BOX)
                val iMId = c.getColumnIndex(Telephony.Mms.MESSAGE_ID)
                val iTrId = c.getColumnIndex(Telephony.Mms.TRANSACTION_ID)
                val iSubj = c.getColumnIndex(Telephony.Mms.SUBJECT)
                val iCtT = c.getColumnIndex(Telephony.Mms.CONTENT_TYPE)
                val iTextOnly = c.getColumnIndex(Telephony.Mms.TEXT_ONLY)
                val iSubId = c.getColumnIndex(Telephony.Mms.SUBSCRIPTION_ID)
                val iRead = c.getColumnIndex(Telephony.Mms.READ)
                val iMType = c.getColumnIndex(Telephony.Mms.MESSAGE_TYPE)
                val iMSize = c.getColumnIndex(Telephony.Mms.MESSAGE_SIZE)
                val iVer = c.getColumnIndex(Telephony.Mms.MMS_VERSION)
                val iLocked = c.getColumnIndex(Telephony.Mms.LOCKED)
                val iSeen = c.getColumnIndex(Telephony.Mms.SEEN)
                val iRestricted = c.getColumnIndex("restricted")
                while (c.moveToNext()) {
                    val mmsId = if (iId >= 0) c.getLong(iId) else continue
                    // Android stores MMS dates in epoch seconds; SyncTech XML expects epoch ms.
                    val rawDateSec = if (iDate >= 0) c.getLong(iDate) else 0L
                    val dateMs = if (rawDateSec in 1L..9_999_999_999L) rawDateSec * 1000L else rawDateSec
                    val rawSentSec = if (iDateSent >= 0) c.getLong(iDateSent) else 0L
                    val dateSentMs = if (rawSentSec in 1L..9_999_999_999L) rawSentSec * 1000L else rawSentSec
                    if (!filter.matchesDate(dateMs, if (minDateExclusiveMs > 0L) minDateExclusiveMs else null)) continue

                    val addrs = queryMmsAddresses(mmsId)
                    val groupAddr = TelephonyBackupRules.synthesizeGroupAddress(addrs)
                    if (!filter.matchesAddress(groupAddr)) continue
                    val parts = queryMmsParts(mmsId, includeMedia)
                    onItem(
                        MmsMessageRecord(
                            dateMs = dateMs,
                            dateSentMs = dateSentMs,
                            msgBox = if (iBox >= 0) c.getInt(iBox) else 1,
                            mId = if (iMId >= 0) c.getString(iMId) else null,
                            trId = if (iTrId >= 0) c.getString(iTrId) else null,
                            subject = if (iSubj >= 0) c.getString(iSubj) else null,
                            ctT = (if (iCtT >= 0) c.getString(iCtT) else null) ?: "application/vnd.wap.multipart.related",
                            textOnly = if (iTextOnly >= 0) c.getInt(iTextOnly) else 0,
                            subId = if (iSubId >= 0) c.getInt(iSubId) else -1,
                            restricted = if (iRestricted >= 0 && !c.isNull(iRestricted)) c.getString(iRestricted) else null,
                            read = if (iRead >= 0) c.getInt(iRead) else 1,
                            mType = if (iMType >= 0) c.getInt(iMType) else 132,
                            mSize = if (iMSize >= 0) c.getLong(iMSize) else 0L,
                            version = if (iVer >= 0) c.getInt(iVer) else 18,
                            locked = if (iLocked >= 0) c.getInt(iLocked) else 0,
                            seen = if (iSeen >= 0) c.getInt(iSeen) else 1,
                            contactName = resolveContactName(groupAddr),
                            address = groupAddr,
                            parts = parts,
                            addrs = addrs
                        )
                    )
                }
            }
        }
    }

    private fun queryMmsAddresses(mmsId: Long): List<MmsAddressRecord> {
        val out = mutableListOf<MmsAddressRecord>()
        val uri = Uri.parse("content://mms/$mmsId/addr")
        runCatching {
            resolver.query(uri, arrayOf("address", "type", "charset"), null, null, null)?.use { c ->
                val iAddr = c.getColumnIndex("address")
                val iType = c.getColumnIndex("type")
                val iCs = c.getColumnIndex("charset")
                while (c.moveToNext()) {
                    val addr = if (iAddr >= 0) c.getString(iAddr).orEmpty() else ""
                    if (addr.isBlank()) continue
                    out += MmsAddressRecord(
                        address = addr,
                        type = if (iType >= 0) c.getInt(iType) else MmsAddressRecord.TYPE_FROM,
                        charset = if (iCs >= 0) c.getInt(iCs) else 106
                    )
                }
            }
        }
        return out
    }

    private fun queryMmsParts(mmsId: Long, includeMedia: Boolean): List<MmsPartRecord> {
        val out = mutableListOf<MmsPartRecord>()
        val uri = Uri.parse("content://mms/part")
        runCatching {
            resolver.query(uri, null, "mid=?", arrayOf(mmsId.toString()), "seq ASC")?.use { c ->
                val iId = c.getColumnIndex("_id")
                val iSeq = c.getColumnIndex("seq")
                val iCt = c.getColumnIndex("ct")
                val iName = c.getColumnIndex("name")
                val iChset = c.getColumnIndex("chset")
                val iCd = c.getColumnIndex("cd")
                val iFn = c.getColumnIndex("fn")
                val iCid = c.getColumnIndex("cid")
                val iCl = c.getColumnIndex("cl")
                val iCttS = c.getColumnIndex("ctt_s")
                val iCttT = c.getColumnIndex("ctt_t")
                val iText = c.getColumnIndex("text")
                val iData = c.getColumnIndex("_data")
                while (c.moveToNext()) {
                    val partId = if (iId >= 0) c.getLong(iId) else continue
                    val ct = (if (iCt >= 0) c.getString(iCt) else null) ?: "application/octet-stream"
                    val hasBinaryData = iData >= 0 && !c.getString(iData).isNullOrBlank()
                    val binarySource = if (includeMedia && hasBinaryData && !ct.equals("text/plain", true)) {
                        val partUri = Uri.parse("content://mms/part/$partId")
                        MmsBinarySource.StreamProvider {
                            resolver.openInputStream(partUri) ?: throw IOException("Cannot open MMS part $partUri")
                        }
                    } else null
                    out += MmsPartRecord(
                        seq = if (iSeq >= 0) c.getInt(iSeq) else 0,
                        contentType = ct,
                        name = if (iName >= 0) c.getString(iName) else null,
                        charset = if (iChset >= 0) c.getString(iChset) else null,
                        contentDisposition = if (iCd >= 0) c.getString(iCd) else null,
                        fileName = if (iFn >= 0) c.getString(iFn) else null,
                        contentId = if (iCid >= 0) c.getString(iCid) else null,
                        contentLocation = if (iCl >= 0) c.getString(iCl) else null,
                        cttS = if (iCttS >= 0) c.getString(iCttS) else null,
                        cttT = if (iCttT >= 0) c.getString(iCttT) else null,
                        text = if (iText >= 0) c.getString(iText) else null,
                        binarySource = binarySource
                    )
                }
            }
        }
        return out
    }

    override fun countCalls(filter: TelephonyBackupFilter, minDateExclusiveMs: Long): Int {
        if (!filter.includeCalls) return 0
        var count = 0
        streamCalls(filter, minDateExclusiveMs) { count++ }
        return count
    }

    override fun streamCalls(
        filter: TelephonyBackupFilter,
        minDateExclusiveMs: Long,
        onItem: (CallLogRecord) -> Unit
    ) {
        if (!filter.includeCalls) return
        val proj = arrayOf(
            CallLog.Calls.NUMBER, CallLog.Calls.DURATION, CallLog.Calls.DATE, CallLog.Calls.TYPE,
            CallLog.Calls.NUMBER_PRESENTATION, CallLog.Calls.PHONE_ACCOUNT_ID,
            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME, CallLog.Calls.POST_DIAL_DIGITS
        )
        val sel = if (minDateExclusiveMs > 0L) "${CallLog.Calls.DATE} > ?" else null
        val args = if (minDateExclusiveMs > 0L) arrayOf(minDateExclusiveMs.toString()) else null
        runCatching {
            resolver.query(CallLog.Calls.CONTENT_URI, proj, sel, args, "${CallLog.Calls.DATE} ASC")?.use { c ->
                val iNum = c.getColumnIndex(CallLog.Calls.NUMBER)
                val iDur = c.getColumnIndex(CallLog.Calls.DURATION)
                val iDate = c.getColumnIndex(CallLog.Calls.DATE)
                val iType = c.getColumnIndex(CallLog.Calls.TYPE)
                val iPres = c.getColumnIndex(CallLog.Calls.NUMBER_PRESENTATION)
                val iSubId = c.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_ID)
                val iSubComp = c.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME)
                val iPost = c.getColumnIndex(CallLog.Calls.POST_DIAL_DIGITS)
                while (c.moveToNext()) {
                    val dateMs = if (iDate >= 0) c.getLong(iDate) else 0L
                    val num = if (iNum >= 0) c.getString(iNum).orEmpty() else ""
                    if (!filter.matchesDate(dateMs, if (minDateExclusiveMs > 0L) minDateExclusiveMs else null)) continue
                    if (!filter.matchesAddress(num)) continue
                    onItem(
                        CallLogRecord(
                            number = num,
                            durationSec = if (iDur >= 0) c.getLong(iDur) else 0L,
                            dateMs = dateMs,
                            type = if (iType >= 0) c.getInt(iType) else 1,
                            presentation = if (iPres >= 0) c.getInt(iPres) else 1,
                            subscriptionId = if (iSubId >= 0) c.getString(iSubId) else null,
                            subscriptionComponentName = if (iSubComp >= 0) c.getString(iSubComp) else null,
                            postDialDigits = if (iPost >= 0) c.getString(iPost) else null,
                            contactName = resolveContactName(num)
                        )
                    )
                }
            }
        }
    }

    override fun buildExistingDedupIndex(includeMessages: Boolean, includeCalls: Boolean): TelephonyDedupIndex {
        val index = TelephonyDedupIndex()
        val allFilter = TelephonyBackupFilter()
        if (includeMessages) {
            streamSms(allFilter) { index.addSms(it) }
            streamMms(allFilter, includeMedia = false) { index.addMms(it) }
        }
        if (includeCalls) {
            streamCalls(allFilter) { index.addCall(it) }
        }
        return index
    }

    override fun restoreSmsBatch(
        records: List<SmsMessageRecord>,
        dedupIndex: TelephonyDedupIndex
    ): Pair<Int, Int> {
        var inserted = 0
        var skipped = 0
        val ops = ArrayList<ContentProviderOperation>(records.size)
        val pendingIndexAdds = ArrayList<SmsMessageRecord>(records.size)
        for (sms in records) {
            if (dedupIndex.containsSms(sms)) {
                skipped++
                continue
            }
            val values = ContentValues().apply {
                put(Telephony.Sms.PROTOCOL, sms.protocol)
                put(Telephony.Sms.ADDRESS, sms.address)
                put(Telephony.Sms.DATE, sms.dateMs)
                put(Telephony.Sms.TYPE, sms.type)
                sms.subject?.let { put(Telephony.Sms.SUBJECT, it) }
                put(Telephony.Sms.BODY, sms.body)
                sms.serviceCenter?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
                put(Telephony.Sms.READ, sms.read)
                put(Telephony.Sms.STATUS, sms.status)
                put(Telephony.Sms.LOCKED, sms.locked)
                if (sms.dateSentMs > 0L) put(Telephony.Sms.DATE_SENT, sms.dateSentMs)
                if (sms.subId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, sms.subId)
                runCatching {
                    val threadId = Telephony.Threads.getOrCreateThreadId(appContext, sms.address)
                    put(Telephony.Sms.THREAD_ID, threadId)
                }
            }
            ops += ContentProviderOperation.newInsert(Telephony.Sms.CONTENT_URI).withValues(values).build()
            pendingIndexAdds += sms
        }
        if (ops.isNotEmpty()) {
            val result = runCatching { resolver.applyBatch(Telephony.Sms.CONTENT_URI.authority!!, ops) }
            if (result.isSuccess) {
                inserted = ops.size
                pendingIndexAdds.forEach(dedupIndex::addSms)
            } else {
                for (sms in pendingIndexAdds) {
                    val v = ContentValues().apply {
                        put(Telephony.Sms.ADDRESS, sms.address)
                        put(Telephony.Sms.DATE, sms.dateMs)
                        put(Telephony.Sms.TYPE, sms.type)
                        put(Telephony.Sms.BODY, sms.body)
                        put(Telephony.Sms.READ, sms.read)
                    }
                    if (runCatching { resolver.insert(Telephony.Sms.CONTENT_URI, v) != null }.getOrDefault(false)) {
                        inserted++
                        dedupIndex.addSms(sms)
                    }
                }
            }
        }
        return inserted to skipped
    }

    override fun restoreMmsRecord(
        record: MmsMessageRecord,
        dedupIndex: TelephonyDedupIndex
    ): Boolean {
        if (dedupIndex.containsMms(record)) return false
        val recipients = record.addrs
            .map { it.address.trim() }
            .filter { it.isNotEmpty() && !it.equals("insert-address-token", ignoreCase = true) }
            .toSet()
            .ifEmpty {
                record.effectiveAddress.split('~').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
        val threadId = if (recipients.isNotEmpty()) {
            runCatching { Telephony.Threads.getOrCreateThreadId(appContext, recipients) }.getOrNull()
        } else null
        // Rewrite Google/Samsung RCS `proto:` tr_id -> `smsbr-` so Google Messages indexes restored rows.
        val rewrittenTrId = TelephonyBackupRules.rewriteProtoTrIdForRestore(record.trId)
        val dateSec = if (record.dateMs > 9_999_999_999L) record.dateMs / 1000L else record.dateMs
        val sentSec = if (record.dateSentMs > 9_999_999_999L) record.dateSentMs / 1000L else record.dateSentMs

        val mmsValues = ContentValues().apply {
            put(Telephony.Mms.DATE, dateSec)
            if (sentSec > 0L) put(Telephony.Mms.DATE_SENT, sentSec)
            put(Telephony.Mms.MESSAGE_BOX, record.msgBox)
            record.mId?.let { put(Telephony.Mms.MESSAGE_ID, it) }
            rewrittenTrId?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
            record.subject?.let { put(Telephony.Mms.SUBJECT, it) }
            put(Telephony.Mms.CONTENT_TYPE, record.ctT)
            put(Telephony.Mms.TEXT_ONLY, record.textOnly)
            if (record.subId >= 0) put(Telephony.Mms.SUBSCRIPTION_ID, record.subId)
            record.restricted?.toIntOrNull()?.let { put("restricted", it) }
            put(Telephony.Mms.READ, record.read)
            put(Telephony.Mms.MESSAGE_TYPE, record.mType)
            if (record.mSize > 0L) put(Telephony.Mms.MESSAGE_SIZE, record.mSize)
            put(Telephony.Mms.MMS_VERSION, record.version)
            put(Telephony.Mms.LOCKED, record.locked)
            put(Telephony.Mms.SEEN, record.seen)
            if (threadId != null) put(Telephony.Mms.THREAD_ID, threadId)
        }
        val mmsUri = runCatching { resolver.insert(Telephony.Mms.CONTENT_URI, mmsValues) }.getOrNull()
            ?: return false
        val mmsId = runCatching { ContentUris.parseId(mmsUri) }.getOrNull() ?: return false

        for (addr in record.addrs) {
            val av = ContentValues().apply {
                put("address", addr.address)
                put("type", addr.type)
                put("charset", addr.charset)
            }
            runCatching { resolver.insert(Uri.parse("content://mms/$mmsId/addr"), av) }
        }
        for (part in record.parts) {
            val pv = ContentValues().apply {
                put("mid", mmsId)
                put("seq", part.seq)
                put("ct", part.contentType)
                part.name?.let { put("name", it) }
                part.charset?.let { put("chset", it) }
                part.contentDisposition?.let { put("cd", it) }
                part.fileName?.let { put("fn", it) }
                part.contentId?.let { put("cid", it) }
                part.contentLocation?.let { put("cl", it) }
                part.cttS?.let { put("ctt_s", it) }
                part.cttT?.let { put("ctt_t", it) }
                part.text?.let { put("text", it) }
            }
            val partUri = runCatching { resolver.insert(Uri.parse("content://mms/$mmsId/part"), pv) }.getOrNull()
            val binSrc = part.binarySource
            if (partUri != null && binSrc != null) {
                val input: InputStream? = when (binSrc) {
                    is MmsBinarySource.InlineBytes -> binSrc.bytes.inputStream()
                    is MmsBinarySource.TempFile -> if (binSrc.file.isFile) FileInputStream(binSrc.file) else null
                    is MmsBinarySource.StreamProvider -> runCatching { binSrc.open() }.getOrNull()
                    is MmsBinarySource.SkippedByteSpan -> null
                }
                input?.use { inp ->
                    runCatching {
                        resolver.openOutputStream(partUri)?.use { out ->
                            inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                            out.flush()
                        }
                    }
                }
            }
        }
        dedupIndex.addMms(record.copy(trId = rewrittenTrId ?: record.trId))
        return true
    }

    override fun restoreCallBatch(
        records: List<CallLogRecord>,
        dedupIndex: TelephonyDedupIndex
    ): Pair<Int, Int> {
        var inserted = 0
        var skipped = 0
        val ops = ArrayList<ContentProviderOperation>(records.size)
        val pending = ArrayList<CallLogRecord>(records.size)
        for (call in records) {
            if (dedupIndex.containsCall(call)) {
                skipped++
                continue
            }
            val cv = ContentValues().apply {
                put(CallLog.Calls.NUMBER, call.number)
                put(CallLog.Calls.DURATION, call.durationSec)
                put(CallLog.Calls.DATE, call.dateMs)
                put(CallLog.Calls.TYPE, call.type)
                put(CallLog.Calls.NUMBER_PRESENTATION, call.presentation)
                call.subscriptionId?.let { put(CallLog.Calls.PHONE_ACCOUNT_ID, it) }
                call.subscriptionComponentName?.let { put(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME, it) }
                call.postDialDigits?.let { put(CallLog.Calls.POST_DIAL_DIGITS, it) }
                put(CallLog.Calls.NEW, 0)
            }
            ops += ContentProviderOperation.newInsert(CallLog.Calls.CONTENT_URI).withValues(cv).build()
            pending += call
        }
        if (ops.isNotEmpty()) {
            val result = runCatching { resolver.applyBatch(CallLog.AUTHORITY, ops) }
            if (result.isSuccess) {
                inserted = ops.size
                pending.forEach(dedupIndex::addCall)
            }
        }
        return inserted to skipped
    }

    override fun deleteSmsAndMmsOlderThan(cutoffEpochMs: Long): Pair<Int, Int> {
        val smsDeleted = runCatching {
            resolver.delete(Telephony.Sms.CONTENT_URI, "${Telephony.Sms.DATE} < ?", arrayOf(cutoffEpochMs.toString()))
        }.getOrDefault(0)
        val cutoffSec = cutoffEpochMs / 1000L
        val mmsDeleted = runCatching {
            resolver.delete(Telephony.Mms.CONTENT_URI, "${Telephony.Mms.DATE} < ?", arrayOf(cutoffSec.toString()))
        }.getOrDefault(0)
        return smsDeleted to mmsDeleted
    }

    override fun deleteCallsOlderThan(cutoffEpochMs: Long): Int =
        runCatching {
            resolver.delete(CallLog.Calls.CONTENT_URI, "${CallLog.Calls.DATE} < ?", arrayOf(cutoffEpochMs.toString()))
        }.getOrDefault(0)

    override fun listConversationsSummary(): List<Pair<String, String>> {
        val seen = LinkedHashMap<String, String>()
        runCatching {
            resolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS), null, null, "${Telephony.Sms.DATE} DESC")?.use { c ->
                val iAddr = c.getColumnIndex(Telephony.Sms.ADDRESS)
                while (c.moveToNext() && seen.size < 200) {
                    val addr = if (iAddr >= 0) c.getString(iAddr).orEmpty().trim() else ""
                    if (addr.isNotEmpty() && addr !in seen) {
                        seen[addr] = resolveContactName(addr)
                    }
                }
            }
        }
        return seen.entries.map { it.key to it.value }
    }
}
