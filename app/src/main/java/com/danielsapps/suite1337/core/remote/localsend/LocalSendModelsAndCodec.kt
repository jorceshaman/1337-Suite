package com.danielsapps.suite1337.core.remote.localsend

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale

const val LOCALSEND_DEFAULT_PORT = 53317
const val LOCALSEND_MULTICAST_GROUP = "224.0.0.167"
const val LOCALSEND_PROTOCOL_VERSION = "2.1"
const val LOCALSEND_NSD_SERVICE_TYPE = "_localsend._tcp."

data class LocalSendInfoDto(
    val alias: String,
    val version: String = LOCALSEND_PROTOCOL_VERSION,
    val deviceModel: String? = null,
    val deviceType: String = "mobile",
    val fingerprint: String,
    val download: Boolean = false
) {
    fun toJsonObject(): ImmichJsonObject = ImmichJson.obj(
        "alias" to alias,
        "version" to version,
        "deviceModel" to deviceModel,
        "deviceType" to deviceType,
        "fingerprint" to LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
        "download" to download
    )

    fun toJsonString(): String = ImmichJson.stringify(toJsonObject())

    companion object {
        fun fromJsonObject(obj: ImmichJsonObject): LocalSendInfoDto? {
            val alias = obj.nonBlankString("alias") ?: return null
            val fingerprint = obj.nonBlankString("fingerprint") ?: return null
            return LocalSendInfoDto(
                alias = alias,
                version = obj.nonBlankString("version") ?: LOCALSEND_PROTOCOL_VERSION,
                deviceModel = obj.nonBlankString("deviceModel"),
                deviceType = obj.nonBlankString("deviceType") ?: "mobile",
                fingerprint = LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
                download = obj.boolean("download") ?: false
            )
        }

        fun fromJsonString(raw: String): LocalSendInfoDto? =
            ImmichJson.parseObjectOrNull(raw)?.let(::fromJsonObject)
    }
}

data class LocalSendRegisterDto(
    val alias: String,
    val version: String = LOCALSEND_PROTOCOL_VERSION,
    val deviceModel: String? = null,
    val deviceType: String = "mobile",
    val fingerprint: String,
    val port: Int,
    val protocol: String = "https",
    val download: Boolean = false
) {
    fun toJsonObject(): ImmichJsonObject = ImmichJson.obj(
        "alias" to alias,
        "version" to version,
        "deviceModel" to deviceModel,
        "deviceType" to deviceType,
        "fingerprint" to LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
        "port" to port,
        "protocol" to protocol,
        "download" to download
    )

    fun toJsonString(): String = ImmichJson.stringify(toJsonObject())

    companion object {
        fun fromJsonObject(obj: ImmichJsonObject): LocalSendRegisterDto? {
            val alias = obj.nonBlankString("alias") ?: return null
            val fingerprint = obj.nonBlankString("fingerprint") ?: return null
            val port = obj.int("port")?.takeIf { it in 1..65535 } ?: LOCALSEND_DEFAULT_PORT
            val protocol = obj.nonBlankString("protocol")?.lowercase(Locale.US)
                ?.takeIf { it == "https" || it == "http" } ?: "https"
            return LocalSendRegisterDto(
                alias = alias,
                version = obj.nonBlankString("version") ?: LOCALSEND_PROTOCOL_VERSION,
                deviceModel = obj.nonBlankString("deviceModel"),
                deviceType = obj.nonBlankString("deviceType") ?: "mobile",
                fingerprint = LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
                port = port,
                protocol = protocol,
                download = obj.boolean("download") ?: false
            )
        }

        fun fromJsonString(raw: String): LocalSendRegisterDto? =
            ImmichJson.parseObjectOrNull(raw)?.let(::fromJsonObject)
    }
}

data class LocalSendMulticastDto(
    val alias: String,
    val version: String = LOCALSEND_PROTOCOL_VERSION,
    val deviceModel: String? = null,
    val deviceType: String = "mobile",
    val fingerprint: String,
    val port: Int,
    val protocol: String = "https",
    val download: Boolean = false,
    val announce: Boolean = true
) {
    fun toJsonObject(): ImmichJsonObject = ImmichJson.obj(
        "alias" to alias,
        "version" to version,
        "deviceModel" to deviceModel,
        "deviceType" to deviceType,
        "fingerprint" to LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
        "port" to port,
        "protocol" to protocol,
        "download" to download,
        "announce" to announce
    )

    fun toJsonString(): String = ImmichJson.stringify(toJsonObject())

    companion object {
        fun fromJsonObject(obj: ImmichJsonObject): LocalSendMulticastDto? {
            val alias = obj.nonBlankString("alias") ?: return null
            val fingerprint = obj.nonBlankString("fingerprint") ?: return null
            val port = obj.int("port")?.takeIf { it in 1..65535 } ?: LOCALSEND_DEFAULT_PORT
            val protocol = obj.nonBlankString("protocol")?.lowercase(Locale.US)
                ?.takeIf { it == "https" || it == "http" } ?: "https"
            return LocalSendMulticastDto(
                alias = alias,
                version = obj.nonBlankString("version") ?: LOCALSEND_PROTOCOL_VERSION,
                deviceModel = obj.nonBlankString("deviceModel"),
                deviceType = obj.nonBlankString("deviceType") ?: "mobile",
                fingerprint = LocalSendFingerprintFormatter.normalizeHex64(fingerprint),
                port = port,
                protocol = protocol,
                download = obj.boolean("download") ?: false,
                announce = obj.boolean("announce") ?: (obj.boolean("announcement") ?: true)
            )
        }

        fun fromJsonString(raw: String): LocalSendMulticastDto? =
            ImmichJson.parseObjectOrNull(raw)?.let(::fromJsonObject)
    }
}

data class LocalSendFileDto(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null,
    val preview: String? = null
) {
    fun toJsonObject(): ImmichJsonObject = ImmichJson.obj(
        "id" to id,
        "fileName" to fileName,
        "size" to size,
        "fileType" to fileType,
        "sha256" to sha256,
        "preview" to preview
    )

    companion object {
        fun fromJsonObject(fallbackId: String, obj: ImmichJsonObject): LocalSendFileDto? {
            val id = obj.nonBlankString("id") ?: fallbackId
            val fileName = obj.nonBlankString("fileName") ?: return null
            val size = obj.long("size")?.coerceAtLeast(0L) ?: return null
            return LocalSendFileDto(
                id = id,
                fileName = fileName,
                size = size,
                fileType = obj.nonBlankString("fileType") ?: "application/octet-stream",
                sha256 = obj.nonBlankString("sha256"),
                preview = obj.nonBlankString("preview")
            )
        }
    }
}

data class LocalSendPrepareUploadRequest(
    val info: LocalSendRegisterDto,
    val files: Map<String, LocalSendFileDto>
) {
    fun toJsonString(): String {
        val filePairs = files.entries.map { (k, v) -> k to v.toJsonObject() }.toTypedArray()
        return ImmichJson.stringify(
            ImmichJson.obj(
                "info" to info.toJsonObject(),
                "files" to ImmichJson.obj(*filePairs)
            )
        )
    }

    companion object {
        fun fromJsonString(raw: String): LocalSendPrepareUploadRequest? {
            val root = ImmichJson.parseObjectOrNull(raw) ?: return null
            val infoObj = root.obj("info") ?: return null
            val info = LocalSendRegisterDto.fromJsonObject(infoObj) ?: return null
            val filesObj = root.obj("files") ?: return null
            val parsedFiles = LinkedHashMap<String, LocalSendFileDto>()
            filesObj.fields.forEach { (key, elem) ->
                val obj = elem as? ImmichJsonObject ?: return@forEach
                val dto = LocalSendFileDto.fromJsonObject(key, obj) ?: return@forEach
                parsedFiles[key] = dto
            }
            if (parsedFiles.isEmpty()) return null
            return LocalSendPrepareUploadRequest(info = info, files = parsedFiles)
        }
    }
}

data class LocalSendPrepareUploadResponse(
    val sessionId: String,
    val files: Map<String, String>
) {
    fun toJsonString(): String {
        val tokenPairs = files.entries.map { (k, v) -> k to v }.toTypedArray()
        return ImmichJson.stringify(
            ImmichJson.obj(
                "sessionId" to sessionId,
                "files" to ImmichJson.obj(*tokenPairs)
            )
        )
    }

    companion object {
        fun fromJsonString(raw: String): LocalSendPrepareUploadResponse? {
            val root = ImmichJson.parseObjectOrNull(raw) ?: return null
            val sessionId = root.nonBlankString("sessionId") ?: return null
            val filesObj = root.obj("files") ?: return null
            val tokens = LinkedHashMap<String, String>()
            filesObj.fields.forEach { (k, elem) ->
                val tok = (elem as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive)?.asString
                if (!tok.isNullOrBlank()) {
                    tokens[k] = tok
                }
            }
            return LocalSendPrepareUploadResponse(sessionId = sessionId, files = tokens)
        }
    }
}

data class LocalSendPeer(
    val id: String,
    val alias: String,
    val deviceModel: String?,
    val ipAddress: String,
    val port: Int,
    val protocol: String,
    val fingerprint: String,
    val verifiedTls: Boolean = false
)

data class IncomingLocalSendPrompt(
    val sessionId: String,
    val senderAlias: String,
    val senderModel: String,
    val senderIp: String,
    val senderFingerprint: String,
    val files: List<LocalSendFileDto>
)

data class LocalSendPinChallenge(
    val peer: LocalSendPeer,
    val uris: List<String>,
    val failedAttempt: Boolean = false
)

sealed interface LocalSendTransferState {
    data object Idle : LocalSendTransferState
    data class WaitingForReceiver(val peerAlias: String) : LocalSendTransferState
    data class Sending(val fileName: String, val percent: Int) : LocalSendTransferState
    data class Receiving(val fileName: String, val percent: Int) : LocalSendTransferState
    data class Completed(val fileCount: Int) : LocalSendTransferState
    data object Declined : LocalSendTransferState
    data class Failed(val reason: String) : LocalSendTransferState
}

/**
 * Rejects traversal sequences, separators, Windows drive prefixes, and control characters
 * before writing incoming LAN drop files to disk or MediaStore.
 */
object LocalSendFilenameSanitizer {
    private const val MAX_FILENAME_LENGTH = 180

    fun sanitizeOrReject(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) {
            throw SecurityException("Incoming filename is empty.")
        }
        if (trimmed.any { it.code < 32 || it.code == 127 }) {
            throw SecurityException("Incoming filename contains control characters.")
        }
        if (trimmed.contains('/') || trimmed.contains('\\')) {
            throw SecurityException("Incoming filename contains forbidden path separators.")
        }
        if (trimmed == "." || trimmed == ".." || trimmed.contains("..")) {
            throw SecurityException("Incoming filename contains path traversal sequence.")
        }
        if (Regex("^[A-Za-z]:.*").matches(trimmed)) {
            throw SecurityException("Incoming filename contains a drive prefix.")
        }
        val cleaned = trimmed.replace(':', '_').trimEnd('.', ' ')
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
            throw SecurityException("Incoming filename is invalid after sanitization.")
        }
        return if (cleaned.length <= MAX_FILENAME_LENGTH) {
            cleaned
        } else {
            val dotIdx = cleaned.lastIndexOf('.')
            if (dotIdx in 1 until cleaned.length - 1) {
                val ext = cleaned.substring(dotIdx)
                val keepBase = (MAX_FILENAME_LENGTH - ext.length).coerceAtLeast(16)
                cleaned.substring(0, keepBase) + ext
            } else {
                cleaned.take(MAX_FILENAME_LENGTH)
            }
        }
    }
}

object LocalSendFingerprintFormatter {

    fun normalizeHex64(raw: String): String =
        raw.trim()
            .removePrefix("SHA256:")
            .removePrefix("sha256:")
            .removePrefix("SHA-256:")
            .removePrefix("sha-256:")
            .replace(":", "")
            .replace("-", "")
            .replace(" ", "")
            .lowercase(Locale.US)

    fun computeCertHex64(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return bytesToLowerHex(digest)
    }

    fun bytesToLowerHex(bytes: ByteArray): String =
        buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }

    fun formatColonHex(raw: String): String {
        val hex = normalizeHex64(raw).uppercase(Locale.US)
        if (hex.isEmpty()) return ""
        return hex.chunked(2).joinToString(":")
    }

    fun shortVerifyCode(raw: String): String {
        val hex = normalizeHex64(raw).uppercase(Locale.US).take(8)
        return if (hex.length > 4) "${hex.substring(0, 4)}-${hex.substring(4)}" else hex
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
