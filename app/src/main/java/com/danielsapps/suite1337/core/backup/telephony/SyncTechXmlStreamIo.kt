package com.danielsapps.suite1337.core.backup.telephony

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import org.xmlpull.v1.XmlPullParser

class StreamingSmsXmlSession internal constructor(
    private val ser: StreamingTelephonyXmlSerializer,
    private val includeMmsMedia: Boolean,
    private val onProgress: ((writtenCount: Int) -> Unit)?
) : Closeable {
    var writtenCount: Int = 0
        private set
    private var closed = false

    fun writeSms(sms: SmsMessageRecord) {
        check(!closed) { "StreamingSmsXmlSession is already closed." }
        SyncTechXmlStreamWriter.writeSmsElement(ser, sms)
        writtenCount++
        if (writtenCount % 50 == 0) onProgress?.invoke(writtenCount)
    }

    fun writeMms(mms: MmsMessageRecord) {
        check(!closed) { "StreamingSmsXmlSession is already closed." }
        SyncTechXmlStreamWriter.writeMmsElement(ser, mms, includeMmsMedia)
        writtenCount++
        if (writtenCount % 20 == 0) onProgress?.invoke(writtenCount)
    }

    override fun close() {
        if (closed) return
        closed = true
        ser.endTag(null, "smses")
        ser.writeRawNewline()
        ser.endDocument()
        onProgress?.invoke(writtenCount)
    }
}

class StreamingCallsXmlSession internal constructor(
    private val ser: StreamingTelephonyXmlSerializer,
    private val onProgress: ((writtenCount: Int) -> Unit)?
) : Closeable {
    var writtenCount: Int = 0
        private set
    private var closed = false

    fun writeCall(call: CallLogRecord) {
        check(!closed) { "StreamingCallsXmlSession is already closed." }
        SyncTechXmlStreamWriter.writeCallElement(ser, call)
        writtenCount++
        if (writtenCount % 100 == 0) onProgress?.invoke(writtenCount)
    }

    override fun close() {
        if (closed) return
        closed = true
        ser.endTag(null, "calls")
        ser.writeRawNewline()
        ser.endDocument()
        onProgress?.invoke(writtenCount)
    }
}

object SyncTechXmlStreamWriter {
    fun openSmsesSession(
        output: OutputStream,
        count: Int,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis(),
        type: TelephonyBackupType = TelephonyBackupType.FULL,
        includeMmsMedia: Boolean = true,
        onProgress: ((writtenCount: Int) -> Unit)? = null
    ): StreamingSmsXmlSession {
        val ser = StreamingTelephonyXmlSerializer(output)
        ser.startDocument("UTF-8", true)
        ser.startTag(null, "smses")
        ser.attribute(null, "count", count.coerceAtLeast(0).toString())
        ser.attribute(null, "backup_set", backupSetUuid)
        ser.attribute(null, "backup_date", backupDateMs.toString())
        ser.attribute(null, "type", type.xmlValue)
        ser.writeRawNewline()
        return StreamingSmsXmlSession(ser, includeMmsMedia, onProgress)
    }

    fun openCallsSession(
        output: OutputStream,
        count: Int,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis(),
        type: TelephonyBackupType = TelephonyBackupType.FULL,
        onProgress: ((writtenCount: Int) -> Unit)? = null
    ): StreamingCallsXmlSession {
        val ser = StreamingTelephonyXmlSerializer(output)
        ser.startDocument("UTF-8", true)
        ser.startTag(null, "calls")
        ser.attribute(null, "count", count.coerceAtLeast(0).toString())
        ser.attribute(null, "backup_set", backupSetUuid)
        ser.attribute(null, "backup_date", backupDateMs.toString())
        if (type != TelephonyBackupType.FULL) {
            ser.attribute(null, "type", type.xmlValue)
        }
        ser.writeRawNewline()
        return StreamingCallsXmlSession(ser, onProgress)
    }

    fun writeSmses(
        output: OutputStream,
        count: Int,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis(),
        type: TelephonyBackupType = TelephonyBackupType.FULL,
        smsSequence: Sequence<SmsMessageRecord> = emptySequence(),
        mmsSequence: Sequence<MmsMessageRecord> = emptySequence(),
        includeMmsMedia: Boolean = true,
        onProgress: ((writtenCount: Int) -> Unit)? = null
    ): Int = openSmsesSession(
        output = output,
        count = count,
        backupSetUuid = backupSetUuid,
        backupDateMs = backupDateMs,
        type = type,
        includeMmsMedia = includeMmsMedia,
        onProgress = onProgress
    ).use { session ->
        for (sms in smsSequence) session.writeSms(sms)
        for (mms in mmsSequence) session.writeMms(mms)
        session.writtenCount
    }

    fun writeCalls(
        output: OutputStream,
        count: Int,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis(),
        type: TelephonyBackupType = TelephonyBackupType.FULL,
        callsSequence: Sequence<CallLogRecord>,
        onProgress: ((writtenCount: Int) -> Unit)? = null
    ): Int = openCallsSession(
        output = output,
        count = count,
        backupSetUuid = backupSetUuid,
        backupDateMs = backupDateMs,
        type = type,
        onProgress = onProgress
    ).use { session ->
        for (call in callsSequence) session.writeCall(call)
        session.writtenCount
    }

    internal fun writeCallElement(ser: StreamingTelephonyXmlSerializer, call: CallLogRecord) {
        ser.text("  ")
        ser.startTag(null, "call")
        ser.attribute(null, "number", call.number)
        ser.attribute(null, "duration", call.durationSec.toString())
        ser.attribute(null, "date", call.dateMs.toString())
        ser.attribute(null, "type", call.type.toString())
        ser.attribute(null, "presentation", call.presentation.toString())
        ser.attribute(null, "subscription_id", call.subscriptionId ?: "null")
        call.subscriptionComponentName?.let { ser.attribute(null, "subscription_component_name", it) }
        call.postDialDigits?.let { ser.attribute(null, "post_dial_digits", it) }
        ser.attribute(null, "readable_date", call.readableDate)
        ser.attribute(null, "contact_name", call.contactName.ifBlank { TelephonyBackupRules.UNKNOWN_CONTACT })
        ser.endTag(null, "call")
        ser.writeRawNewline()
    }

    internal fun writeSmsElement(ser: StreamingTelephonyXmlSerializer, sms: SmsMessageRecord) {
        ser.text("  ")
        ser.startTag(null, "sms")
        ser.attribute(null, "protocol", sms.protocol.toString())
        ser.attribute(null, "address", sms.address)
        ser.attribute(null, "date", sms.dateMs.toString())
        ser.attribute(null, "type", sms.type.toString())
        ser.attribute(null, "subject", sms.subject ?: "null")
        ser.attribute(null, "body", sms.body)
        ser.attribute(null, "toa", sms.toa ?: "null")
        ser.attribute(null, "sc_toa", sms.scToa ?: "null")
        ser.attribute(null, "service_center", sms.serviceCenter ?: "null")
        ser.attribute(null, "read", sms.read.toString())
        ser.attribute(null, "status", sms.status.toString())
        ser.attribute(null, "locked", sms.locked.toString())
        ser.attribute(null, "date_sent", sms.dateSentMs.toString())
        ser.attribute(null, "sub_id", sms.subId.toString())
        ser.attribute(null, "readable_date", sms.readableDate)
        ser.attribute(null, "contact_name", sms.contactName.ifBlank { TelephonyBackupRules.UNKNOWN_CONTACT })
        ser.endTag(null, "sms")
        ser.writeRawNewline()
    }

    internal fun writeMmsElement(
        ser: StreamingTelephonyXmlSerializer,
        mms: MmsMessageRecord,
        includeMmsMedia: Boolean
    ) {
        val effectiveAddr = mms.effectiveAddress
        ser.text("  ")
        ser.startTag(null, "mms")
        ser.attribute(null, "date", mms.dateMs.toString())
        ser.attribute(null, "date_sent", mms.dateSentMs.toString())
        ser.attribute(null, "msg_box", mms.msgBox.toString())
        ser.attribute(null, "m_id", mms.mId ?: "null")
        ser.attribute(null, "tr_id", mms.trId ?: "null")
        ser.attribute(null, "sub", mms.subject ?: "null")
        ser.attribute(null, "ct_t", mms.ctT)
        ser.attribute(null, "text_only", mms.textOnly.toString())
        ser.attribute(null, "sub_id", mms.subId.toString())
        mms.restricted?.takeIf { it.isNotBlank() }?.let { ser.attribute(null, "restricted", it) }
        ser.attribute(null, "read", mms.read.toString())
        ser.attribute(null, "m_type", mms.mType.toString())
        ser.attribute(null, "m_size", mms.mSize.toString())
        ser.attribute(null, "v", mms.version.toString())
        ser.attribute(null, "locked", mms.locked.toString())
        ser.attribute(null, "seen", mms.seen.toString())
        ser.attribute(null, "readable_date", mms.readableDate)
        ser.attribute(null, "contact_name", mms.contactName.ifBlank { TelephonyBackupRules.UNKNOWN_CONTACT })
        if (effectiveAddr.isNotBlank()) {
            ser.attribute(null, "address", effectiveAddr)
        }
        ser.writeRawNewline()

        // SyncTech strictly writes <parts> BEFORE <addrs>.
        ser.text("    ")
        ser.startTag(null, "parts")
        ser.writeRawNewline()
        for (part in mms.parts) {
            ser.text("      ")
            ser.startTag(null, "part")
            ser.attribute(null, "seq", part.seq.toString())
            ser.attribute(null, "ct", part.contentType)
            ser.attribute(null, "name", part.name ?: "null")
            ser.attribute(null, "chset", part.charset ?: "null")
            ser.attribute(null, "cd", part.contentDisposition ?: "null")
            ser.attribute(null, "fn", part.fileName ?: "null")
            ser.attribute(null, "cid", part.contentId ?: "null")
            ser.attribute(null, "cl", part.contentLocation ?: "null")
            ser.attribute(null, "ctt_s", part.cttS ?: "null")
            ser.attribute(null, "ctt_t", part.cttT ?: "null")
            ser.attribute(null, "text", part.text ?: "null")
            if (includeMmsMedia && part.binarySource != null && !part.isPlainText) {
                val stream = openBinarySource(part.binarySource)
                if (stream != null) {
                    stream.use { ser.streamBase64Attribute("data", it) }
                }
            }
            ser.endTag(null, "part")
            ser.writeRawNewline()
        }
        ser.text("    ")
        ser.endTag(null, "parts")
        ser.writeRawNewline()

        ser.text("    ")
        ser.startTag(null, "addrs")
        ser.writeRawNewline()
        for (addr in mms.addrs) {
            ser.text("      ")
            ser.startTag(null, "addr")
            ser.attribute(null, "address", addr.address)
            ser.attribute(null, "type", addr.type.toString())
            ser.attribute(null, "charset", addr.charset.toString())
            ser.endTag(null, "addr")
            ser.writeRawNewline()
        }
        ser.text("    ")
        ser.endTag(null, "addrs")
        ser.writeRawNewline()

        ser.text("  ")
        ser.endTag(null, "mms")
        ser.writeRawNewline()
    }

    private fun openBinarySource(source: MmsBinarySource): InputStream? = when (source) {
        is MmsBinarySource.InlineBytes -> ByteArrayInputStream(source.bytes)
        is MmsBinarySource.TempFile -> if (source.file.isFile) FileInputStream(source.file) else null
        is MmsBinarySource.StreamProvider -> runCatching { source.open() }.getOrNull()
        is MmsBinarySource.SkippedByteSpan -> null
    }
}

object SyncTechXmlStreamReader {
    fun readSmses(
        input: InputStream,
        partTempDir: File? = null,
        onHeader: (TelephonyXmlHeader) -> Unit = {},
        onSms: (SmsMessageRecord) -> Unit = {},
        onMms: (MmsMessageRecord) -> Unit = {}
    ): TelephonyXmlHeader {
        val stagedParts = HashMap<Int, File>()
        val partConsumer: ((Int, InputStream) -> Unit)? = if (partTempDir != null) {
            partTempDir.mkdirs()
            val lambda: (Int, InputStream) -> Unit = { partIdx, decoded ->
                val tmp = File(partTempDir, "mms_part_${partIdx}_${System.nanoTime()}.bin")
                try {
                    FileOutputStream(tmp).use { out ->
                        decoded.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                    }
                    if (tmp.length() > 0L) stagedParts[partIdx] = tmp else tmp.delete()
                } catch (t: Throwable) {
                    runCatching { tmp.delete() }
                    throw IOException("Failed streaming MMS part #$partIdx", t)
                }
            }
            lambda
        } else null

        val parser = StreamingTelephonyXmlPullParser(input, partConsumer)
        var header = TelephonyXmlHeader()
        var currentMmsAttrs: Map<String, String>? = null
        val currentParts = mutableListOf<MmsPartRecord>()
        val currentAddrs = mutableListOf<MmsAddressRecord>()

        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name?.lowercase()) {
                        "smses" -> {
                            header = TelephonyXmlHeader(
                                count = parser.attrOrNull("count")?.toIntOrNull() ?: 0,
                                backupSetUuid = parser.attrOrNull("backup_set").orEmpty(),
                                backupDateMs = parser.attrOrNull("backup_date")?.toLongOrNull() ?: 0L,
                                type = TelephonyBackupType.fromXml(parser.attrOrNull("type"))
                            )
                            onHeader(header)
                        }
                        "sms" -> {
                            val dateMs = parser.attrOrNull("date")?.toLongOrNull() ?: 0L
                            onSms(
                                SmsMessageRecord(
                                    protocol = parser.attrOrNull("protocol")?.toIntOrNull() ?: 0,
                                    address = parser.attrOrNull("address").orEmpty(),
                                    dateMs = dateMs,
                                    type = parser.attrOrNull("type")?.toIntOrNull() ?: 1,
                                    subject = parser.attrCleanOrNull("subject"),
                                    body = parser.attrOrNull("body").orEmpty(),
                                    toa = parser.attrCleanOrNull("toa"),
                                    scToa = parser.attrCleanOrNull("sc_toa"),
                                    serviceCenter = parser.attrCleanOrNull("service_center"),
                                    read = parser.attrOrNull("read")?.toIntOrNull() ?: 1,
                                    status = parser.attrOrNull("status")?.toIntOrNull() ?: -1,
                                    locked = parser.attrOrNull("locked")?.toIntOrNull() ?: 0,
                                    dateSentMs = parser.attrOrNull("date_sent")?.toLongOrNull() ?: 0L,
                                    subId = parser.attrOrNull("sub_id")?.toIntOrNull() ?: -1,
                                    readableDate = parser.attrCleanOrNull("readable_date")
                                        ?: TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
                                    contactName = parser.attrCleanOrNull("contact_name")
                                        ?: TelephonyBackupRules.UNKNOWN_CONTACT
                                )
                            )
                        }
                        "mms" -> {
                            currentMmsAttrs = parser.snapshotAttrs()
                            currentParts.clear()
                            currentAddrs.clear()
                        }
                        "part" -> if (currentMmsAttrs != null) {
                            val pIdx = parser.currentPartIndex
                            val tempFile = stagedParts.remove(pIdx)
                            val binarySource: MmsBinarySource? = when {
                                tempFile != null -> MmsBinarySource.TempFile(tempFile, deleteOnClose = true)
                                parser.lastPartDataByteOffset >= 0L -> MmsBinarySource.SkippedByteSpan(
                                    parser.lastPartDataByteOffset,
                                    parser.lastPartDataByteLength
                                )
                                else -> null
                            }
                            currentParts += MmsPartRecord(
                                seq = parser.attrOrNull("seq")?.toIntOrNull() ?: 0,
                                contentType = parser.attrCleanOrNull("ct") ?: "application/octet-stream",
                                name = parser.attrCleanOrNull("name"),
                                charset = parser.attrCleanOrNull("chset"),
                                contentDisposition = parser.attrCleanOrNull("cd"),
                                fileName = parser.attrCleanOrNull("fn"),
                                contentId = parser.attrCleanOrNull("cid"),
                                contentLocation = parser.attrCleanOrNull("cl"),
                                cttS = parser.attrCleanOrNull("ctt_s"),
                                cttT = parser.attrCleanOrNull("ctt_t"),
                                text = parser.attrCleanOrNull("text"),
                                binarySource = binarySource,
                                decodedSizeHintBytes = tempFile?.length() ?: parser.lastPartDataDecodedEstimateBytes,
                                partIndex = pIdx
                            )
                        }
                        "addr" -> if (currentMmsAttrs != null) {
                            currentAddrs += MmsAddressRecord(
                                address = parser.attrOrNull("address").orEmpty(),
                                type = parser.attrOrNull("type")?.toIntOrNull() ?: MmsAddressRecord.TYPE_FROM,
                                charset = parser.attrOrNull("charset")?.toIntOrNull() ?: 106
                            )
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name?.equals("mms", ignoreCase = true) == true && currentMmsAttrs != null) {
                        val attrs = currentMmsAttrs
                        currentMmsAttrs = null
                        val dateMs = attrs["date"]?.toLongOrNull() ?: 0L
                        val rawAddr = attrs["address"]?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        val addrsCopy = currentAddrs.toList()
                        val resolvedAddr = rawAddr.ifBlank { TelephonyBackupRules.synthesizeGroupAddress(addrsCopy) }
                        onMms(
                            MmsMessageRecord(
                                dateMs = dateMs,
                                dateSentMs = attrs["date_sent"]?.toLongOrNull() ?: 0L,
                                msgBox = attrs["msg_box"]?.toIntOrNull() ?: 1,
                                mId = attrs.cleanOrNull("m_id"),
                                trId = attrs.cleanOrNull("tr_id"),
                                subject = attrs.cleanOrNull("sub"),
                                ctT = attrs.cleanOrNull("ct_t") ?: "application/vnd.wap.multipart.related",
                                textOnly = attrs["text_only"]?.toIntOrNull() ?: 0,
                                subId = attrs["sub_id"]?.toIntOrNull() ?: -1,
                                restricted = attrs.cleanOrNull("restricted"),
                                read = attrs["read"]?.toIntOrNull() ?: 1,
                                mType = attrs["m_type"]?.toIntOrNull() ?: 132,
                                mSize = attrs["m_size"]?.toLongOrNull() ?: 0L,
                                version = attrs["v"]?.toIntOrNull() ?: 18,
                                locked = attrs["locked"]?.toIntOrNull() ?: 0,
                                seen = attrs["seen"]?.toIntOrNull() ?: 1,
                                readableDate = attrs.cleanOrNull("readable_date")
                                    ?: TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
                                contactName = attrs.cleanOrNull("contact_name")
                                    ?: TelephonyBackupRules.UNKNOWN_CONTACT,
                                address = resolvedAddr,
                                parts = currentParts.toList(),
                                addrs = addrsCopy
                            )
                        )
                        currentParts.clear()
                        currentAddrs.clear()
                    }
                }
            }
            event = parser.next()
        }
        stagedParts.values.forEach { runCatching { it.delete() } }
        return header
    }

    fun readCalls(
        input: InputStream,
        onHeader: (TelephonyXmlHeader) -> Unit = {},
        onCall: (CallLogRecord) -> Unit = {}
    ): TelephonyXmlHeader {
        val parser = StreamingTelephonyXmlPullParser(input, partDataConsumer = null)
        var header = TelephonyXmlHeader()
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name?.lowercase()) {
                    "calls" -> {
                        header = TelephonyXmlHeader(
                            count = parser.attrOrNull("count")?.toIntOrNull() ?: 0,
                            backupSetUuid = parser.attrOrNull("backup_set").orEmpty(),
                            backupDateMs = parser.attrOrNull("backup_date")?.toLongOrNull() ?: 0L,
                            type = TelephonyBackupType.fromXml(parser.attrOrNull("type"))
                        )
                        onHeader(header)
                    }
                    "call" -> {
                        val dateMs = parser.attrOrNull("date")?.toLongOrNull() ?: 0L
                        onCall(
                            CallLogRecord(
                                number = parser.attrOrNull("number").orEmpty(),
                                durationSec = parser.attrOrNull("duration")?.toLongOrNull() ?: 0L,
                                dateMs = dateMs,
                                type = parser.attrOrNull("type")?.toIntOrNull() ?: 1,
                                presentation = parser.attrOrNull("presentation")?.toIntOrNull() ?: 1,
                                subscriptionId = parser.attrCleanOrNull("subscription_id"),
                                subscriptionComponentName = parser.attrCleanOrNull("subscription_component_name"),
                                postDialDigits = parser.attrCleanOrNull("post_dial_digits"),
                                readableDate = parser.attrCleanOrNull("readable_date")
                                    ?: TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
                                contactName = parser.attrCleanOrNull("contact_name")
                                    ?: TelephonyBackupRules.UNKNOWN_CONTACT
                            )
                        )
                    }
                }
            }
            event = parser.next()
        }
        return header
    }

    private fun XmlPullParser.attrOrNull(name: String): String? = getAttributeValue(null, name)
    private fun XmlPullParser.attrCleanOrNull(name: String): String? =
        getAttributeValue(null, name)?.takeIf { it.isNotEmpty() && it != "null" }
    private fun XmlPullParser.snapshotAttrs(): Map<String, String> =
        buildMap {
            for (i in 0 until attributeCount) {
                put(getAttributeName(i), getAttributeValue(i))
            }
        }
    private fun Map<String, String>.cleanOrNull(key: String): String? =
        this[key]?.takeIf { it.isNotEmpty() && it != "null" }
}
