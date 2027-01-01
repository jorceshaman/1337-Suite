package com.danielsapps.suite1337.core.backup.telephony

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class TelephonyBackupType(val xmlValue: String) {
    FULL("full"),
    INCREMENTAL("incremental"),
    ARCHIVE("archive");

    companion object {
        fun fromXml(raw: String?): TelephonyBackupType =
            entries.firstOrNull { it.xmlValue.equals(raw?.trim(), ignoreCase = true) } ?: FULL

        fun fromName(raw: String?): TelephonyBackupType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: FULL
    }
}

enum class TelephonyBackupPackageFormat(val suffix: String, val mimeType: String, val requiresPassword: Boolean) {
    PLAIN_XML(".xml", "application/xml", false),
    ZIP(".zip", "application/zip", false),
    ENCRYPTED_ZIP_AE2(".zip", "application/zip", true),
    ENCRYPTED_1337ENC(".xml.1337enc", "application/octet-stream", true);

    companion object {
        fun fromName(raw: String?): TelephonyBackupPackageFormat =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ENCRYPTED_ZIP_AE2
    }
}

enum class TelephonyScheduleCadence {
    OFF,
    EVERY_N_HOURS,
    DAILY,
    WEEKLY;

    companion object {
        fun fromName(raw: String?): TelephonyScheduleCadence =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

enum class TelephonyRetentionMode {
    OFF,
    KEEP_DAYS,
    KEEP_LATEST_COUNT;

    companion object {
        fun fromName(raw: String?): TelephonyRetentionMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

sealed interface MmsBinarySource {
    data class TempFile(val file: File, val deleteOnClose: Boolean = true) : MmsBinarySource
    data class InlineBytes(val bytes: ByteArray) : MmsBinarySource {
        override fun equals(other: Any?): Boolean = other is InlineBytes && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class StreamProvider(val open: () -> InputStream) : MmsBinarySource
    data class SkippedByteSpan(val byteOffset: Long, val byteLength: Long) : MmsBinarySource
}

data class SmsMessageRecord(
    val protocol: Int = 0,
    val address: String,
    val dateMs: Long,
    val type: Int = 1,
    val subject: String? = null,
    val body: String = "",
    val toa: String? = null,
    val scToa: String? = null,
    val serviceCenter: String? = null,
    val read: Int = 1,
    val status: Int = -1,
    val locked: Int = 0,
    val dateSentMs: Long = 0L,
    val subId: Int = -1,
    val readableDate: String = TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
    val contactName: String = TelephonyBackupRules.UNKNOWN_CONTACT
)

data class MmsPartRecord(
    val seq: Int = 0,
    val contentType: String = "application/octet-stream",
    val name: String? = null,
    val charset: String? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val cttS: String? = null,
    val cttT: String? = null,
    val text: String? = null,
    val binarySource: MmsBinarySource? = null,
    val decodedSizeHintBytes: Long = 0L,
    val partIndex: Int = -1
) {
    val isSmil: Boolean get() = contentType.equals("application/smil", ignoreCase = true)
    val isPlainText: Boolean get() = contentType.equals("text/plain", ignoreCase = true)
    val isMediaOrAttachment: Boolean get() = !isSmil && !isPlainText && (binarySource != null || decodedSizeHintBytes > 0L)

    fun preferredFileName(fallbackIndex: Int): String {
        val candidate = listOf(contentLocation, fileName, name)
            .firstOrNull { !it.isNullOrBlank() && it != "null" }
            ?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.trim('.', '_', '-')
        if (!candidate.isNullOrBlank()) {
            val hasExt = candidate.contains('.') && candidate.substringAfterLast('.').length in 1..5
            return if (hasExt) candidate else "$candidate.${TelephonyBackupRules.extensionForMime(contentType)}"
        }
        val ext = TelephonyBackupRules.extensionForMime(contentType)
        return "mms_part_${fallbackIndex.toString().padStart(4, '0')}.$ext"
    }
}

data class MmsAddressRecord(
    val address: String,
    val type: Int = TYPE_FROM,
    val charset: Int = 106
) {
    companion object {
        const val TYPE_BCC = 129
        const val TYPE_CC = 130
        const val TYPE_FROM = 137
        const val TYPE_TO = 151
    }
}

data class MmsMessageRecord(
    val dateMs: Long,
    val dateSentMs: Long = 0L,
    val msgBox: Int = 1,
    val mId: String? = null,
    val trId: String? = null,
    val subject: String? = null,
    val ctT: String = "application/vnd.wap.multipart.related",
    val textOnly: Int = 0,
    val subId: Int = -1,
    val restricted: String? = null,
    val read: Int = 1,
    val mType: Int = 132,
    val mSize: Long = 0L,
    val version: Int = 18,
    val locked: Int = 0,
    val seen: Int = 1,
    val readableDate: String = TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
    val contactName: String = TelephonyBackupRules.UNKNOWN_CONTACT,
    val address: String = "",
    val parts: List<MmsPartRecord> = emptyList(),
    val addrs: List<MmsAddressRecord> = emptyList()
) {
    val effectiveAddress: String
        get() = address.takeIf { it.isNotBlank() && it != "null" }
            ?: TelephonyBackupRules.synthesizeGroupAddress(addrs)

    val displayBody: String
        get() = parts.firstOrNull { it.isPlainText && !it.text.isNullOrBlank() }?.text
            ?: subject?.takeIf { it.isNotBlank() && it != "null" }
            ?: ""
}

data class CallLogRecord(
    val number: String,
    val durationSec: Long = 0L,
    val dateMs: Long,
    val type: Int = 1,
    val presentation: Int = 1,
    val subscriptionId: String? = null,
    val subscriptionComponentName: String? = null,
    val postDialDigits: String? = null,
    val readableDate: String = TelephonyBackupRules.formatSyncTechReadableDate(dateMs),
    val contactName: String = TelephonyBackupRules.UNKNOWN_CONTACT
)

data class TelephonyXmlHeader(
    val count: Int = 0,
    val backupSetUuid: String = UUID.randomUUID().toString(),
    val backupDateMs: Long = System.currentTimeMillis(),
    val type: TelephonyBackupType = TelephonyBackupType.FULL
)

data class TelephonyBackupTargetRef(
    val mountId: String,
    val folderPath: String,
    val displayLabel: String,
    val providerLabel: String
)

data class TelephonyBackupFilter(
    val allowedAddresses: Set<String> = emptySet(),
    val minDateMs: Long? = null,
    val maxDateMs: Long? = null,
    val includeMmsMedia: Boolean = true,
    val includeSms: Boolean = true,
    val includeMms: Boolean = true,
    val includeCalls: Boolean = true
) {
    fun matchesDate(dateMs: Long, minExclusiveMs: Long? = null): Boolean {
        if (minExclusiveMs != null && dateMs <= minExclusiveMs) return false
        val min = minDateMs
        if (min != null && dateMs < min) return false
        val max = maxDateMs
        if (max != null && dateMs > max) return false
        return true
    }

    fun matchesAddress(rawAddress: String): Boolean {
        if (allowedAddresses.isEmpty()) return true
        val allowedNorm = allowedAddresses.mapTo(HashSet()) { TelephonyBackupRules.normalizeSingleAddress(it) }
        val parts = rawAddress.split('~').map { TelephonyBackupRules.normalizeSingleAddress(it) }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        return parts.any { it in allowedNorm }
    }
}

data class TelephonyBackupConfig(
    val backupType: TelephonyBackupType = TelephonyBackupType.FULL,
    val packageFormat: TelephonyBackupPackageFormat = TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2,
    val scheduleCadence: TelephonyScheduleCadence = TelephonyScheduleCadence.OFF,
    val scheduleIntervalHours: Int = 24,
    val retentionMode: TelephonyRetentionMode = TelephonyRetentionMode.KEEP_LATEST_COUNT,
    val retentionKeepDays: Int = 30,
    val retentionKeepLatestCount: Int = 7,
    val targets: List<TelephonyBackupTargetRef> = listOf(DEFAULT_LOCAL_TARGET),
    val filter: TelephonyBackupFilter = TelephonyBackupFilter(),
    val requireWifiForRemote: Boolean = true,
    val requireCharging: Boolean = false,
    val includeProtectedRcsViaDefaultSmsApp: Boolean = false,
    val lastSmsMaxDateMs: Long = 0L,
    val lastMmsMaxDateMs: Long = 0L,
    val lastCallMaxDateMs: Long = 0L,
    val lastBackupEpochMs: Long = 0L,
    val lastSmsCount: Int = 0,
    val lastMmsCount: Int = 0,
    val lastCallCount: Int = 0,
    val lastVerifiedSmsSha256: String = "",
    val lastVerifiedCallsSha256: String = "",
    val lastVerifiedSmsFileName: String = "",
    val lastVerifiedCallsFileName: String = "",
    val hasStoredSchedulePassphrase: Boolean = false
) {
    val hasVerifiedSmsBackup: Boolean
        get() = lastVerifiedSmsSha256.length == 64 && lastVerifiedSmsFileName.isNotBlank()

    val hasVerifiedCallsBackup: Boolean
        get() = lastVerifiedCallsSha256.length == 64 && lastVerifiedCallsFileName.isNotBlank()

    val hasRemoteTarget: Boolean
        get() = targets.any { it.mountId != TelephonyBackupRules.DEFAULT_LOCAL_MOUNT_ID }

    companion object {
        val DEFAULT_LOCAL_TARGET = TelephonyBackupTargetRef(
            mountId = TelephonyBackupRules.DEFAULT_LOCAL_MOUNT_ID,
            folderPath = TelephonyBackupRules.DEFAULT_LOCAL_FOLDER_PATH,
            displayLabel = "Local Storage",
            providerLabel = "Local"
        )
    }
}

data class TelephonyBackupFileInfo(
    val mountId: String,
    val path: String,
    val fileName: String,
    val isCallsBackup: Boolean,
    val isEncrypted: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val targetLabel: String
)

data class TelephonyBackupRunSummary(
    val smsBackedUp: Int = 0,
    val mmsBackedUp: Int = 0,
    val callsBackedUp: Int = 0,
    val smsFileName: String? = null,
    val callsFileName: String? = null,
    val smsSha256: String = "",
    val callsSha256: String = "",
    val targetsUploaded: Int = 0,
    val targetsFailed: Int = 0,
    val prunedCount: Int = 0,
    val localSmsFile: File? = null,
    val localCallsFile: File? = null,
    val errorSummary: String? = null
)

data class TelephonyRestoreSummary(
    val smsRestored: Int = 0,
    val smsSkippedDuplicates: Int = 0,
    val mmsRestored: Int = 0,
    val mmsSkippedDuplicates: Int = 0,
    val callsRestored: Int = 0,
    val callsSkippedDuplicates: Int = 0,
    val incomingBufferedCount: Int = 0
)

object TelephonyBackupRules {
    const val DEFAULT_LOCAL_MOUNT_ID = "local_primary"
    const val DEFAULT_LOCAL_FOLDER_PATH = "/storage/emulated/0/1337 Suite/Backups/SMS & Calls"
    const val UNKNOWN_CONTACT = "(Unknown)"
    const val PROTO_TR_ID_PREFIX = "proto:"
    const val SMSBR_TR_ID_PREFIX = "smsbr-"
    const val STREAM_BUFFER_BYTES = 64 * 1024

    private val SMS_FILE_REGEX = Regex(
        "^sms-\\d{8,}.*\\.(xml|zip|xml\\.1337enc|zip\\.1337enc)$",
        RegexOption.IGNORE_CASE
    )
    private val CALLS_FILE_REGEX = Regex(
        "^calls-\\d{8,}.*\\.(xml|zip|xml\\.1337enc|zip\\.1337enc)$",
        RegexOption.IGNORE_CASE
    )
    private val SIMPLE_BACKUP_REGEX = Regex(
        "^(sms|calls)-.+\\.(xml|zip|xml\\.1337enc|zip\\.1337enc)$",
        RegexOption.IGNORE_CASE
    )

    fun isTelephonyBackupFileName(name: String): Boolean {
        val clean = name.trim()
        return SMS_FILE_REGEX.matches(clean) ||
            CALLS_FILE_REGEX.matches(clean) ||
            SIMPLE_BACKUP_REGEX.matches(clean)
    }

    fun isSmsBackupFileName(name: String): Boolean =
        isTelephonyBackupFileName(name) && name.trim().lowercase(Locale.US).startsWith("sms-")

    fun isCallLogBackupFileName(name: String): Boolean =
        isTelephonyBackupFileName(name) && name.trim().lowercase(Locale.US).startsWith("calls-")

    fun is1337EncFileName(name: String): Boolean =
        name.trim().lowercase(Locale.US).endsWith(".1337enc")

    fun buildBackupFileName(
        isCalls: Boolean,
        epochMs: Long,
        format: TelephonyBackupPackageFormat,
        type: TelephonyBackupType
    ): String {
        val prefix = if (isCalls) "calls" else "sms"
        val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        val stamp = if (type == TelephonyBackupType.ARCHIVE) {
            "archive"
        } else {
            sdf.format(Date(epochMs))
        }
        return "$prefix-$stamp${format.suffix}"
    }

    fun formatSyncTechReadableDate(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return SimpleDateFormat("MMM d, yyyy h:mm:ss a", Locale.US).format(Date(epochMs))
    }

    fun normalizeSingleAddress(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "insert-address-token") return ""
        val keepLeadingPlus = trimmed.startsWith("+")
        val cleaned = buildString(trimmed.length) {
            if (keepLeadingPlus) append('+')
            for (ch in trimmed) {
                when {
                    ch.isDigit() -> append(ch)
                    ch.isLetter() -> append(ch.lowercaseChar())
                    ch == '@' || ch == '.' || ch == '_' -> append(ch)
                }
            }
        }
        return cleaned
    }

    fun normalizeAddress(raw: String): String {
        if (raw.isBlank() || raw == "null") return ""
        return raw.split('~')
            .map(::normalizeSingleAddress)
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString("~")
    }

    fun synthesizeGroupAddress(addrs: List<MmsAddressRecord>): String {
        val nonSelf = addrs
            .map { it.address.trim() }
            .filter { it.isNotEmpty() && !it.equals("insert-address-token", ignoreCase = true) && it != "null" }
            .distinct()
        return nonSelf.joinToString("~")
    }

    /**
     * Rewrites Google/Samsung RCS `tr_id` values starting with `proto:` to `smsbr-<suffix>`
     * on Restore so Google Messages indexes restored RCS/MMS conversations cleanly.
     */
    fun rewriteProtoTrIdForRestore(trId: String?): String? {
        val trimmed = trId?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed == "null") return null
        return if (trimmed.startsWith(PROTO_TR_ID_PREFIX, ignoreCase = true)) {
            SMSBR_TR_ID_PREFIX + trimmed.substring(PROTO_TR_ID_PREFIX.length)
        } else {
            trimmed
        }
    }

    /**
     * Normalizes `proto:<X>` and `smsbr-<X>` to the exact same canonical ID for duplicate detection.
     */
    fun canonicalTrId(trId: String?): String {
        val trimmed = trId?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return ""
        return when {
            trimmed.startsWith(PROTO_TR_ID_PREFIX, ignoreCase = true) ->
                trimmed.substring(PROTO_TR_ID_PREFIX.length)
            trimmed.startsWith(SMSBR_TR_ID_PREFIX, ignoreCase = true) ->
                trimmed.substring(SMSBR_TR_ID_PREFIX.length)
            else -> trimmed
        }
    }

    fun dedupKeyForSms(sms: SmsMessageRecord): String {
        val addr = normalizeAddress(sms.address)
        val bodyHash = shortSha256(sms.body)
        return "sms:${sms.dateMs}:${sms.type}:$addr:$bodyHash"
    }

    fun dedupKeyForMms(mms: MmsMessageRecord): String {
        val canonTr = canonicalTrId(mms.trId)
        if (canonTr.isNotEmpty()) {
            return "mms_tr:$canonTr"
        }
        val dateSec = mms.dateMs / 1000L
        val addr = normalizeAddress(mms.effectiveAddress)
        val textSig = shortSha256(mms.displayBody)
        return "mms:$dateSec:${mms.msgBox}:$addr:$textSig"
    }

    fun dedupKeyForCall(call: CallLogRecord): String {
        val num = normalizeSingleAddress(call.number)
        return "call:${call.dateMs}:${call.type}:${call.durationSec}:$num"
    }

    fun shortSha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
        val hex = CharArray(16)
        val alphabet = "0123456789abcdef"
        for (i in 0 until 8) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = alphabet[v ushr 4]
            hex[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hex)
    }

    fun computeFileSha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                if (r > 0) md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun extensionForMime(mimeType: String): String {
        val lower = mimeType.trim().lowercase(Locale.US).substringBefore(';')
        return when (lower) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            "image/bmp" -> "bmp"
            "video/mp4" -> "mp4"
            "video/3gpp" -> "3gp"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/aac", "audio/m4a" -> "m4a"
            "audio/amr" -> "amr"
            "audio/ogg" -> "ogg"
            "audio/wav", "audio/x-wav" -> "wav"
            "application/pdf" -> "pdf"
            "text/x-vcard", "text/vcard" -> "vcf"
            "text/calendar" -> "ics"
            "text/plain" -> "txt"
            else -> "bin"
        }
    }
}
