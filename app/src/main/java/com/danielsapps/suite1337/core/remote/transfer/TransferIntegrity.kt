package com.danielsapps.suite1337.core.remote.transfer

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Raised when a completed (or resumed) transfer fails a byte-length or archive Central Directory
 * check. The offending `.1337part` / staged file is always deleted before this is thrown so a
 * truncated or zero-padded file can never be exposed under its final name.
 */
class TransferIntegrityException(
    message: String,
    val kind: Kind,
    cause: Throwable? = null
) : IOException(message, cause) {
    enum class Kind { SIZE_MISMATCH, CORRUPT_ARCHIVE }
}

/**
 * Post-transfer verification shared by `FileChannelPartSink.commitAtomic`, the APK install staging
 * area (`apk_install_staging/`) and Smart Share staging (`smart_share/`).
 */
object TransferIntegrity {
    val ZIP_BASED_EXTENSIONS: Set<String> = setOf(
        "apk", "apks", "xapk", "apkm", "zip", "cbz", "epub", "docx", "xlsx", "3mf"
    )

    fun extensionOf(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)

    fun isZipBasedName(fileName: String): Boolean = extensionOf(fileName) in ZIP_BASED_EXTENSIONS

    /** `ZipFile(file).use { it.size() >= 0 }`: opening parses the EOF Central Directory. */
    fun hasValidZipCentralDirectory(file: File): Boolean = try {
        ZipFile(file).use { it.size() >= 0 }
    } catch (_: Throwable) {
        false
    }

    /**
     * Verifies [file] holds exactly [expectedSizeBytes] (when `> 0`) and, for ZIP-based names, that
     * its Central Directory parses (plus [apkArchiveCheck] for `.apk`). On failure the file is
     * deleted and a [TransferIntegrityException] is thrown.
     *
     * @param nameForTypeCheck user-visible final file name used for the extension test.
     */
    fun verifyOrDelete(
        file: File,
        nameForTypeCheck: String,
        expectedSizeBytes: Long,
        apkArchiveCheck: ((File) -> Boolean)? = null
    ) {
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            val actual = file.length()
            runCatching { file.delete() }
            throw TransferIntegrityException(
                "Size mismatch for $nameForTypeCheck: wrote $actual of $expectedSizeBytes bytes",
                TransferIntegrityException.Kind.SIZE_MISMATCH
            )
        }
        if (isZipBasedName(nameForTypeCheck)) {
            val zipOk = hasValidZipCentralDirectory(file)
            val apkOk = !(extensionOf(nameForTypeCheck) == "apk" && apkArchiveCheck != null) || apkArchiveCheck(file)
            if (!zipOk || !apkOk) {
                runCatching { file.delete() }
                throw TransferIntegrityException(
                    "Corrupt archive (missing or unreadable ZIP Central Directory): $nameForTypeCheck",
                    TransferIntegrityException.Kind.CORRUPT_ARCHIVE
                )
            }
        }
    }

    /** Non-throwing variant for reusing cached staged files; deletes the file when corrupt. */
    fun isCachedFileUsable(
        file: File,
        expectedSizeBytes: Long,
        apkArchiveCheck: ((File) -> Boolean)? = null
    ): Boolean {
        if (!file.isFile) return false
        return try {
            verifyOrDelete(file, file.name, expectedSizeBytes, apkArchiveCheck)
            true
        } catch (_: TransferIntegrityException) {
            false
        }
    }

    /**
     * Compact failure tag appended to user-visible failed transfer notifications/cards:
     * `[stage:RootExceptionSimpleName]` or `[stage:SMBApiException/STATUS_SHARING_VIOLATION]`.
     */
    fun formatFailureStageTag(throwable: Throwable, defaultStage: String = "transfer"): String {
        val stage = com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper.diagnosticStageOf(throwable)
            ?.takeIf { it.isNotBlank() }
            ?: defaultStage
        val seen = HashSet<Throwable>()
        val chain = generateSequence(throwable) { cur ->
            if (!seen.add(cur)) null
            else (cur as? java.lang.reflect.InvocationTargetException)?.targetException
                ?: cur.cause?.takeIf { it !== cur }
        }.toList()
        val smbApi = chain.firstOrNull { it is com.hierynomus.mssmb2.SMBApiException }
            as? com.hierynomus.mssmb2.SMBApiException
        val root = chain.lastOrNull() ?: throwable
        val rootName = root.javaClass.simpleName.ifBlank { "Error" }
        val statusSuffix = if (smbApi != null) {
            val statusName = runCatching { smbApi.status?.name }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: ("0x" + java.lang.Long.toHexString(smbApi.statusCode).uppercase(java.util.Locale.ROOT))
            "/$statusName"
        } else {
            ""
        }
        return "[$stage:$rootName$statusSuffix]"
    }

    fun appendStageTagIfAbsent(message: String, throwable: Throwable?, defaultStage: String = "transfer"): String {
        if (throwable == null) return message
        if (message.contains("[stage=") || Regex("""\[[a-zA-Z0-9_]+:[A-Za-z0-9_]+(?:/[A-Za-z0-9_]+)?]""").containsMatchIn(message)) {
            return message
        }
        val tag = formatFailureStageTag(throwable, defaultStage)
        return if (message.isBlank()) tag else "$message $tag"
    }

    /** `[stage=... ExceptionClass]` suffix recorded in `ResumableTransferEntity.lastError`. */
    fun describeForLedger(throwable: Throwable, defaultStage: String): String {
        val stage = com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper.diagnosticStageOf(throwable)
            ?.takeIf { it.isNotBlank() }
        val root = generateSequence(throwable) { it.cause?.takeIf { c -> c !== it } }.last()
        val msg = (throwable.message ?: root.message).orEmpty().take(300)
        val tag = "[stage=${stage ?: defaultStage} ${throwable.javaClass.simpleName}]"
        return if (msg.isBlank()) tag else "$msg $tag"
    }
}
