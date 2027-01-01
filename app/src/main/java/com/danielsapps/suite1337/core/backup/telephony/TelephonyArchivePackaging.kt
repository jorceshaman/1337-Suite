package com.danielsapps.suite1337.core.backup.telephony

import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompressionLevel
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCreateRequest
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormat
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupPackager
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Arrays
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PackagedBackupArtifact(
    val file: File,
    val sha256Hex: String,
    val sizeBytes: Long
)

data class BackupXmlStreamHandle(
    val inputStream: InputStream,
    val innerEntryName: String,
    private val cleanup: () -> Unit
) : Closeable {
    override fun close() {
        runCatching { inputStream.close() }
        runCatching { cleanup() }
    }
}

data class BackupRetentionCandidate(
    val path: String,
    val fileName: String,
    val lastModifiedMs: Long
)

data class ArchiveMergeStats(
    val totalWritten: Int,
    val existingPreserved: Int,
    val newlyAppended: Int,
    val skippedDuplicates: Int
)

/**
 * Packaging, WinZip AE-2 AES-256 `.zip` & `.1337enc` encryption/decryption (reusing [ArchiveManager]
 * and [ApkBackupPackager]), Archive-mode (`type="archive"`) streaming merge, and retention pruning.
 */
object TelephonyArchivePackaging {

    suspend fun packageBackupFile(
        xmlFile: File,
        format: TelephonyBackupPackageFormat,
        outputDir: File,
        finalFileName: String,
        passphrase: CharArray? = null,
        archiveManager: ArchiveManager? = null
    ): PackagedBackupArtifact = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        val destFile = File(outputDir, finalFileName)
        val passCopy = passphrase?.copyOf()
        try {
            when (format) {
                TelephonyBackupPackageFormat.PLAIN_XML -> {
                    val part = File(outputDir, ".$finalFileName.1337part")
                    try {
                        xmlFile.inputStream().use { inp ->
                            FileOutputStream(part).use { out ->
                                inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                                out.flush()
                                runCatching { out.fd.sync() }
                            }
                        }
                        moveAtomic(part, destFile)
                    } catch (t: Throwable) {
                        runCatching { part.delete() }
                        throw t
                    }
                }
                TelephonyBackupPackageFormat.ZIP,
                TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2 -> {
                    val encrypt = format == TelephonyBackupPackageFormat.ENCRYPTED_ZIP_AE2
                    if (encrypt && (passCopy == null || passCopy.isEmpty())) {
                        throw ArchivePasswordRequiredException("A passphrase is required for AES-256 ZIP encryption.")
                    }
                    val stageDir = File(outputDir, ".stage_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
                    val localFsIn = LocalDirectFileSystem("tmp_in", "In", xmlFile.parentFile ?: outputDir)
                    val localFsOut = LocalDirectFileSystem("tmp_out", "Out", outputDir)
                    val localRegistry = MountRegistry.forTesting(
                        listOf(
                            ExplorerMount("tmp_in", "In", "", ExplorerProviderType.LOCAL_DIRECT, localFsIn.rootPath) to localFsIn,
                            ExplorerMount("tmp_out", "Out", "", ExplorerProviderType.LOCAL_DIRECT, localFsOut.rootPath) to localFsOut
                        )
                    )
                    val mgr = ArchiveManager(
                        context = null,
                        mountRegistry = localRegistry,
                        explicitStagingRoot = stageDir
                    )
                    val req = ArchiveCreateRequest(
                        sources = listOf(
                            ArchiveSourceRef(
                                mountId = "tmp_in",
                                path = ExplorerPathUtils.normalizePath(xmlFile.absolutePath),
                                name = xmlFile.name,
                                isDirectory = false
                            )
                        ),
                        targetMountId = "tmp_out",
                        targetParentPath = ExplorerPathUtils.normalizePath(outputDir.absolutePath),
                        archiveFileName = finalFileName,
                        format = ArchiveFormat.ZIP,
                        compressionLevel = ArchiveCompressionLevel.NORMAL
                    )
                    try {
                        if (encrypt) {
                            mgr.createArchiveWithPassword(req, passCopy!!.copyOf())
                        } else {
                            mgr.createArchive(req)
                        }
                    } finally {
                        runCatching { stageDir.deleteRecursively() }
                    }
                }
                TelephonyBackupPackageFormat.ENCRYPTED_1337ENC -> {
                    if (passCopy == null || passCopy.isEmpty()) {
                        throw ArchivePasswordRequiredException("A passphrase is required for .1337enc encryption.")
                    }
                    ApkBackupPackager.encryptFile1337Enc(
                        inputFile = xmlFile,
                        outEncFile = destFile,
                        passphrase = passCopy
                    )
                }
            }
            val sha = TelephonyBackupRules.computeFileSha256Hex(destFile)
            PackagedBackupArtifact(destFile, sha, destFile.length())
        } finally {
            passCopy?.let { Arrays.fill(it, '\u0000') }
        }
    }

    suspend fun openBackupXmlStream(
        sourceFile: File,
        passphrase: CharArray? = null,
        archiveManager: ArchiveManager? = null,
        tempDir: File? = null
    ): BackupXmlStreamHandle = withContext(Dispatchers.IO) {
        val workDir = (tempDir ?: sourceFile.parentFile ?: File(System.getProperty("java.io.tmpdir", "."))).let {
            File(it, "tb_open_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        }
        val passCopy = passphrase?.copyOf()
        try {
            val lower = sourceFile.name.lowercase(Locale.US)
            val actualFile = if (lower.endsWith(".1337enc")) {
                if (passCopy == null || passCopy.isEmpty()) {
                    throw ArchivePasswordRequiredException("Passphrase required to decrypt ${sourceFile.name}.")
                }
                val decryptedName = sourceFile.name.removeSuffix(".1337enc").removeSuffix(".1337ENC")
                val decryptedFile = File(workDir, decryptedName.ifBlank { "backup.xml" })
                ApkBackupPackager.decryptFile1337Enc(sourceFile, decryptedFile, passCopy)
                decryptedFile
            } else {
                sourceFile
            }

            if (actualFile.name.lowercase(Locale.US).endsWith(".zip")) {
                val localFs = LocalDirectFileSystem("tmp_zip", "Zip", actualFile.parentFile ?: workDir)
                val reg = MountRegistry.forTesting(
                    listOf(
                        ExplorerMount("tmp_zip", "Zip", "", ExplorerProviderType.LOCAL_DIRECT, localFs.rootPath) to localFs
                    )
                )
                val mgr = ArchiveManager(
                    context = null,
                    mountRegistry = reg,
                    explicitStagingRoot = workDir
                )
                val archPath = ExplorerPathUtils.normalizePath(actualFile.absolutePath)
                val pwdKey = if (passCopy != null && passCopy.isNotEmpty()) {
                    val key = "tb_read_${UUID.randomUUID()}"
                    mgr.passwordStore.putPassword(key, passCopy.copyOf())
                    key
                } else null
                try {
                    val entries = mgr.listEntries("tmp_zip", archPath, actualFile.name, pwdKey)
                    val xmlEntry = entries.firstOrNull {
                        !it.isDirectory && it.name.lowercase(Locale.US).endsWith(".xml")
                    } ?: throw IOException("No SyncTech XML file found inside ${sourceFile.name}.")
                    if (xmlEntry.isEncrypted && pwdKey == null) {
                        throw ArchivePasswordRequiredException("Passphrase required to read ${sourceFile.name}.")
                    }
                    val stream = mgr.openEntryInputStream(
                        mountId = "tmp_zip",
                        archivePath = archPath,
                        archiveName = actualFile.name,
                        entryPath = xmlEntry.entryPath,
                        passwordSessionKey = pwdKey
                    )
                    BackupXmlStreamHandle(
                        inputStream = stream,
                        innerEntryName = xmlEntry.name,
                        cleanup = {
                            if (pwdKey != null) mgr.passwordStore.removePassword(pwdKey)
                            runCatching { workDir.deleteRecursively() }
                        }
                    )
                } catch (t: Throwable) {
                    if (pwdKey != null) mgr.passwordStore.removePassword(pwdKey)
                    throw t
                }
            } else {
                BackupXmlStreamHandle(
                    inputStream = FileInputStream(actualFile),
                    innerEntryName = actualFile.name,
                    cleanup = { runCatching { workDir.deleteRecursively() } }
                )
            }
        } catch (t: Throwable) {
            runCatching { workDir.deleteRecursively() }
            throw t
        } finally {
            passCopy?.let { Arrays.fill(it, '\u0000') }
        }
    }

    /**
     * Merges new SMS & MMS records into an existing Archive XML (`type="archive"`) using
     * constant-memory streaming passes (skipping Base64 bytes on pass 1, streaming temp part files
     * on pass 2) and deduplicating via `canonicalTrId` (`proto:<X>` == `smsbr-<X>`).
     */
    fun mergeArchiveSmsXml(
        existingXml: File?,
        newSms: List<SmsMessageRecord>,
        newMms: List<MmsMessageRecord>,
        outputXml: File,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis(),
        includeMmsMedia: Boolean = true,
        workTempDir: File
    ): ArchiveMergeStats {
        workTempDir.mkdirs()
        val existingKeys = HashSet<String>()
        var existingCount = 0
        if (existingXml != null && existingXml.isFile && existingXml.length() > 0L) {
            existingXml.inputStream().use { inp ->
                SyncTechXmlStreamReader.readSmses(
                    input = inp,
                    partTempDir = null,
                    onSms = { sms ->
                        existingKeys += TelephonyBackupRules.dedupKeyForSms(sms)
                        existingCount++
                    },
                    onMms = { mms ->
                        existingKeys += TelephonyBackupRules.dedupKeyForMms(mms)
                        existingCount++
                    }
                )
            }
        }

        val pendingSms = mutableListOf<SmsMessageRecord>()
        val pendingMms = mutableListOf<MmsMessageRecord>()
        var skippedDuplicates = 0
        for (sms in newSms) {
            val key = TelephonyBackupRules.dedupKeyForSms(sms)
            if (existingKeys.add(key)) pendingSms += sms else skippedDuplicates++
        }
        for (mms in newMms) {
            val key = TelephonyBackupRules.dedupKeyForMms(mms)
            if (existingKeys.add(key)) pendingMms += mms else skippedDuplicates++
        }

        val totalCount = existingCount + pendingSms.size + pendingMms.size
        val partFile = File(outputXml.parentFile ?: workTempDir, ".${outputXml.name}.1337part")
        val mergeTempParts = File(workTempDir, "merge_parts_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            FileOutputStream(partFile).use { fos ->
                val ser = StreamingTelephonyXmlSerializer(fos)
                ser.startDocument("UTF-8", true)
                ser.startTag(null, "smses")
                ser.attribute(null, "count", totalCount.toString())
                ser.attribute(null, "backup_set", backupSetUuid)
                ser.attribute(null, "backup_date", backupDateMs.toString())
                ser.attribute(null, "type", TelephonyBackupType.ARCHIVE.xmlValue)
                ser.writeRawNewline()

                val emitSms: (SmsMessageRecord) -> Unit = { sms ->
                    writeSingleSmsInline(ser, sms)
                }
                val emitMms: (MmsMessageRecord) -> Unit = { mms ->
                    writeSingleMmsInline(ser, mms, includeMmsMedia)
                    mms.parts.forEach { p ->
                        val src = p.binarySource
                        if (src is MmsBinarySource.TempFile && src.deleteOnClose) {
                            runCatching { src.file.delete() }
                        }
                    }
                }

                if (existingXml != null && existingXml.isFile && existingXml.length() > 0L) {
                    existingXml.inputStream().use { inp ->
                        SyncTechXmlStreamReader.readSmses(
                            input = inp,
                            partTempDir = if (includeMmsMedia) mergeTempParts else null,
                            onSms = emitSms,
                            onMms = emitMms
                        )
                    }
                }
                pendingSms.forEach(emitSms)
                pendingMms.forEach(emitMms)

                ser.endTag(null, "smses")
                ser.writeRawNewline()
                ser.endDocument()
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            moveAtomic(partFile, outputXml)
            return ArchiveMergeStats(
                totalWritten = totalCount,
                existingPreserved = existingCount,
                newlyAppended = pendingSms.size + pendingMms.size,
                skippedDuplicates = skippedDuplicates
            )
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        } finally {
            runCatching { mergeTempParts.deleteRecursively() }
        }
    }

    fun mergeArchiveCallsXml(
        existingXml: File?,
        newCalls: List<CallLogRecord>,
        outputXml: File,
        backupSetUuid: String = UUID.randomUUID().toString(),
        backupDateMs: Long = System.currentTimeMillis()
    ): ArchiveMergeStats {
        val existingKeys = HashSet<String>()
        var existingCount = 0
        if (existingXml != null && existingXml.isFile && existingXml.length() > 0L) {
            existingXml.inputStream().use { inp ->
                SyncTechXmlStreamReader.readCalls(inp) { call ->
                    existingKeys += TelephonyBackupRules.dedupKeyForCall(call)
                    existingCount++
                }
            }
        }
        val toAppend = mutableListOf<CallLogRecord>()
        var skipped = 0
        for (call in newCalls) {
            val key = TelephonyBackupRules.dedupKeyForCall(call)
            if (existingKeys.add(key)) toAppend += call else skipped++
        }
        val total = existingCount + toAppend.size
        val partFile = File(outputXml.parentFile ?: outputXml.absoluteFile.parentFile, ".${outputXml.name}.1337part")
        try {
            FileOutputStream(partFile).use { fos ->
                val ser = StreamingTelephonyXmlSerializer(fos)
                ser.startDocument("UTF-8", true)
                ser.startTag(null, "calls")
                ser.attribute(null, "count", total.toString())
                ser.attribute(null, "backup_set", backupSetUuid)
                ser.attribute(null, "backup_date", backupDateMs.toString())
                ser.attribute(null, "type", TelephonyBackupType.ARCHIVE.xmlValue)
                ser.writeRawNewline()
                val writeOne: (CallLogRecord) -> Unit = { call ->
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
                if (existingXml != null && existingXml.isFile && existingXml.length() > 0L) {
                    existingXml.inputStream().use { inp -> SyncTechXmlStreamReader.readCalls(inp, onCall = writeOne) }
                }
                toAppend.forEach(writeOne)
                ser.endTag(null, "calls")
                ser.writeRawNewline()
                ser.endDocument()
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            moveAtomic(partFile, outputXml)
            return ArchiveMergeStats(total, existingCount, toAppend.size, skipped)
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    private fun writeSingleSmsInline(ser: StreamingTelephonyXmlSerializer, sms: SmsMessageRecord) {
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

    private fun writeSingleMmsInline(
        ser: StreamingTelephonyXmlSerializer,
        mms: MmsMessageRecord,
        includeMedia: Boolean
    ) {
        val effAddr = mms.effectiveAddress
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
        if (effAddr.isNotBlank()) ser.attribute(null, "address", effAddr)
        ser.writeRawNewline()

        ser.text("    "); ser.startTag(null, "parts"); ser.writeRawNewline()
        for (part in mms.parts) {
            ser.text("      "); ser.startTag(null, "part")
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
            if (includeMedia && part.binarySource != null && !part.isPlainText) {
                val inp: InputStream? = when (val s = part.binarySource) {
                    is MmsBinarySource.InlineBytes -> s.bytes.inputStream()
                    is MmsBinarySource.TempFile -> if (s.file.isFile) FileInputStream(s.file) else null
                    is MmsBinarySource.StreamProvider -> runCatching { s.open() }.getOrNull()
                    is MmsBinarySource.SkippedByteSpan -> null
                }
                inp?.use { ser.streamBase64Attribute("data", it) }
            }
            ser.endTag(null, "part"); ser.writeRawNewline()
        }
        ser.text("    "); ser.endTag(null, "parts"); ser.writeRawNewline()

        ser.text("    "); ser.startTag(null, "addrs"); ser.writeRawNewline()
        for (addr in mms.addrs) {
            ser.text("      "); ser.startTag(null, "addr")
            ser.attribute(null, "address", addr.address)
            ser.attribute(null, "type", addr.type.toString())
            ser.attribute(null, "charset", addr.charset.toString())
            ser.endTag(null, "addr"); ser.writeRawNewline()
        }
        ser.text("    "); ser.endTag(null, "addrs"); ser.writeRawNewline()

        ser.text("  "); ser.endTag(null, "mms"); ser.writeRawNewline()
    }

    internal fun moveAtomic(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Throwable) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

object TelephonyBackupRetentionPruner {
    fun selectFilesToPrune(
        entries: List<BackupRetentionCandidate>,
        mode: TelephonyRetentionMode,
        keepDays: Int,
        keepLatestCount: Int,
        nowMs: Long
    ): List<BackupRetentionCandidate> {
        if (mode == TelephonyRetentionMode.OFF) return emptyList()
        val smsGroup = entries
            .filter { TelephonyBackupRules.isSmsBackupFileName(it.fileName) && !it.fileName.contains("archive", ignoreCase = true) }
            .sortedWith(compareByDescending<BackupRetentionCandidate> { it.lastModifiedMs }.thenByDescending { it.fileName })
        val callsGroup = entries
            .filter { TelephonyBackupRules.isCallLogBackupFileName(it.fileName) && !it.fileName.contains("archive", ignoreCase = true) }
            .sortedWith(compareByDescending<BackupRetentionCandidate> { it.lastModifiedMs }.thenByDescending { it.fileName })
        return pruneFamily(smsGroup, mode, keepDays, keepLatestCount, nowMs) +
            pruneFamily(callsGroup, mode, keepDays, keepLatestCount, nowMs)
    }

    private fun pruneFamily(
        sortedNewestFirst: List<BackupRetentionCandidate>,
        mode: TelephonyRetentionMode,
        keepDays: Int,
        keepLatestCount: Int,
        nowMs: Long
    ): List<BackupRetentionCandidate> {
        if (sortedNewestFirst.size <= 1) return emptyList()
        return when (mode) {
            TelephonyRetentionMode.OFF -> emptyList()
            TelephonyRetentionMode.KEEP_LATEST_COUNT -> {
                val keep = keepLatestCount.coerceAtLeast(1)
                if (sortedNewestFirst.size <= keep) emptyList() else sortedNewestFirst.drop(keep)
            }
            TelephonyRetentionMode.KEEP_DAYS -> {
                val cutoffMs = nowMs - TimeUnit.DAYS.toMillis(keepDays.coerceAtLeast(1).toLong())
                // Always keep at least the single newest backup file.
                sortedNewestFirst.drop(1).filter { it.lastModifiedMs in 1L until cutoffMs }
            }
        }
    }

    suspend fun pruneOnFileSystem(
        fs: ExplorerFileSystem,
        folderPath: String,
        mode: TelephonyRetentionMode,
        keepDays: Int,
        keepLatestCount: Int,
        nowMs: Long = System.currentTimeMillis()
    ): Int = withContext(Dispatchers.IO) {
        if (mode == TelephonyRetentionMode.OFF) return@withContext 0
        val nodes = runCatching { fs.listDirectory(folderPath, includeHidden = false) }.getOrDefault(emptyList())
        val candidates = nodes.filter { !it.isDirectory }.map {
            BackupRetentionCandidate(it.path, it.name, it.lastModifiedMs)
        }
        val toDelete = selectFilesToPrune(candidates, mode, keepDays, keepLatestCount, nowMs)
        var deleted = 0
        for (item in toDelete) {
            if (runCatching { fs.delete(item.path, recursive = false) }.getOrDefault(false)) {
                deleted++
            }
        }
        deleted
    }
}
