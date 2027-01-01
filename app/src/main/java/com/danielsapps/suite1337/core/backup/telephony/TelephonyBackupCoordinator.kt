package com.danielsapps.suite1337.core.backup.telephony

import android.content.Context
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.util.Arrays
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coordinates streaming SyncTech-compatible SMS/MMS/RCS/Call Log backups, Archive merges,
 * WinZip AE-2 AES-256 `.zip` / `.1337enc` packaging, multi-target local/NAS/cloud uploads
 * (reporting uploads in Tab 1 [UnifiedTransferRegistry] and jobs in Tab 2 [UnifiedEditConversionRegistry]),
 * automatic retention pruning, catalog discovery, deduplicated restores, and double-confirmed cleanup.
 */
class TelephonyBackupCoordinator(
    private val context: Context?,
    private val storeGateway: TelephonyStoreGateway,
    private val configRepository: TelephonyBackupConfigRepository,
    private val mountRegistry: MountRegistry,
    private val archiveManager: ArchiveManager? = null,
    private val editConversionRegistry: UnifiedEditConversionRegistry? = null,
    private val transferRegistry: UnifiedTransferRegistry? = null,
    private val notificationController: EditConversionNotificationController? = null,
    private val stagingRootDir: File = context?.let { File(it.cacheDir, "telephony_backup_stage") }
        ?: File(System.getProperty("java.io.tmpdir", "."), "telephony_backup_stage"),
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val cancelled = AtomicBoolean(false)

    suspend fun runScheduledBackup(): TelephonyBackupRunSummary {
        val cfg = configRepository.awaitLoadedConfig()
        val pwd = if (cfg.packageFormat.requiresPassword) configRepository.readSchedulePassphrase() else null
        return try {
            runBackup(cfg, explicitPassphrase = pwd)
        } finally {
            pwd?.let { Arrays.fill(it, '\u0000') }
        }
    }

    suspend fun runBackup(
        config: TelephonyBackupConfig,
        explicitPassphrase: CharArray? = null,
        onStatus: (String) -> Unit = {}
    ): TelephonyBackupRunSummary = withContext(Dispatchers.IO) {
        cancelled.set(false)
        val passCopy = explicitPassphrase?.copyOf()
        val jobId = "telephony_bk_${UUID.randomUUID().toString().take(8)}"
        val workDir = File(stagingRootDir, jobId).apply { mkdirs() }
        val nowMs = clockMs()
        val minSmsMs = if (config.backupType == TelephonyBackupType.INCREMENTAL) config.lastSmsMaxDateMs else 0L
        val minMmsMs = if (config.backupType == TelephonyBackupType.INCREMENTAL) config.lastMmsMaxDateMs else 0L
        val minCallMs = if (config.backupType == TelephonyBackupType.INCREMENTAL) config.lastCallMaxDateMs else 0L

        publishJob(jobId, "SMS & Calls", EditConversionJobState.RUNNING, 5, "Preparing backup…")
        notificationController?.startOrAdoptSession(
            sessionId = jobId,
            title = "SMS & Call Log Backup",
            preferredNotificationId = EditConversionNotificationController.TELEPHONY_BACKUP_NOTIFICATION_ID,
            onCancel = { cancelled.set(true) }
        )

        try {
            var smsCount = 0
            var mmsCount = 0
            var callCount = 0
            var maxSmsSeen = config.lastSmsMaxDateMs
            var maxMmsSeen = config.lastMmsMaxDateMs
            var maxCallSeen = config.lastCallMaxDateMs
            var smsArtifact: PackagedBackupArtifact? = null
            var callsArtifact: PackagedBackupArtifact? = null
            var smsFileName: String? = null
            var callsFileName: String? = null

            val wantsMessages = config.filter.includeSms || config.filter.includeMms
            if (wantsMessages) {
                onStatus("Exporting messages…")
                publishJob(jobId, "SMS & MMS", EditConversionJobState.RUNNING, 15, "Streaming messages…")
                val smsXmlFile = File(workDir, "sms_stage.xml")
                if (config.backupType == TelephonyBackupType.ARCHIVE) {
                    val existingXml = stageExistingArchiveXmlIfPresent(
                        config = config,
                        isCalls = false,
                        passphrase = passCopy,
                        workDir = workDir
                    )
                    val smsList = mutableListOf<SmsMessageRecord>()
                    val mmsList = mutableListOf<MmsMessageRecord>()
                    storeGateway.streamSms(config.filter, minDateExclusiveMs = 0L) { sms ->
                        smsList += sms
                        if (sms.dateMs > maxSmsSeen) maxSmsSeen = sms.dateMs
                    }
                    storeGateway.streamMms(config.filter, minDateExclusiveMs = 0L, includeMedia = config.filter.includeMmsMedia) { mms ->
                        mmsList += mms
                        if (mms.dateMs > maxMmsSeen) maxMmsSeen = mms.dateMs
                    }
                    val stats = TelephonyArchivePackaging.mergeArchiveSmsXml(
                        existingXml = existingXml,
                        newSms = smsList,
                        newMms = mmsList,
                        outputXml = smsXmlFile,
                        backupDateMs = nowMs,
                        includeMmsMedia = config.filter.includeMmsMedia,
                        workTempDir = workDir
                    )
                    smsCount = stats.newlyAppended
                    mmsCount = mmsList.size
                } else {
                    val totalSms = if (config.filter.includeSms) storeGateway.countSms(config.filter, minSmsMs) else 0
                    val totalMms = if (config.filter.includeMms) storeGateway.countMms(config.filter, minMmsMs) else 0
                    smsCount = totalSms
                    mmsCount = totalMms
                    FileOutputStream(smsXmlFile).use { fos ->
                        SyncTechXmlStreamWriter.openSmsesSession(
                            output = fos,
                            count = totalSms + totalMms,
                            backupDateMs = nowMs,
                            type = config.backupType,
                            includeMmsMedia = config.filter.includeMmsMedia,
                            onProgress = { written ->
                                val pct = 15 + ((written.toLong() * 35L) / (totalSms + totalMms).coerceAtLeast(1)).toInt()
                                publishJob(jobId, "SMS & MMS", EditConversionJobState.RUNNING, pct.coerceIn(15, 50), "$written messages")
                            }
                        ).use { session ->
                            if (config.filter.includeSms) {
                                storeGateway.streamSms(config.filter, minSmsMs) { s ->
                                    if (s.dateMs > maxSmsSeen) maxSmsSeen = s.dateMs
                                    session.writeSms(s)
                                }
                            }
                            if (config.filter.includeMms) {
                                storeGateway.streamMms(config.filter, minMmsMs, includeMedia = config.filter.includeMmsMedia) { m ->
                                    if (m.dateMs > maxMmsSeen) maxMmsSeen = m.dateMs
                                    session.writeMms(m)
                                }
                            }
                        }
                    }
                }
                smsFileName = TelephonyBackupRules.buildBackupFileName(false, nowMs, config.packageFormat, config.backupType)
                smsArtifact = TelephonyArchivePackaging.packageBackupFile(
                    xmlFile = smsXmlFile,
                    format = config.packageFormat,
                    outputDir = File(workDir, "pkg"),
                    finalFileName = smsFileName,
                    passphrase = passCopy,
                    archiveManager = archiveManager
                )
            }

            if (config.filter.includeCalls) {
                onStatus("Exporting call logs…")
                publishJob(jobId, "Call Logs", EditConversionJobState.RUNNING, 55, "Streaming call logs…")
                val callsXmlFile = File(workDir, "calls_stage.xml")
                if (config.backupType == TelephonyBackupType.ARCHIVE) {
                    val existingXml = stageExistingArchiveXmlIfPresent(
                        config = config,
                        isCalls = true,
                        passphrase = passCopy,
                        workDir = workDir
                    )
                    val callList = mutableListOf<CallLogRecord>()
                    storeGateway.streamCalls(config.filter, minDateExclusiveMs = 0L) { call ->
                        callList += call
                        if (call.dateMs > maxCallSeen) maxCallSeen = call.dateMs
                    }
                    val stats = TelephonyArchivePackaging.mergeArchiveCallsXml(
                        existingXml = existingXml,
                        newCalls = callList,
                        outputXml = callsXmlFile,
                        backupDateMs = nowMs
                    )
                    callCount = stats.newlyAppended
                } else {
                    val totalCalls = storeGateway.countCalls(config.filter, minCallMs)
                    callCount = totalCalls
                    FileOutputStream(callsXmlFile).use { fos ->
                        SyncTechXmlStreamWriter.openCallsSession(
                            output = fos,
                            count = totalCalls,
                            backupDateMs = nowMs,
                            type = config.backupType
                        ).use { session ->
                            storeGateway.streamCalls(config.filter, minCallMs) { c ->
                                if (c.dateMs > maxCallSeen) maxCallSeen = c.dateMs
                                session.writeCall(c)
                            }
                        }
                    }
                }
                callsFileName = TelephonyBackupRules.buildBackupFileName(true, nowMs, config.packageFormat, config.backupType)
                callsArtifact = TelephonyArchivePackaging.packageBackupFile(
                    xmlFile = callsXmlFile,
                    format = config.packageFormat,
                    outputDir = File(workDir, "pkg"),
                    finalFileName = callsFileName,
                    passphrase = passCopy,
                    archiveManager = archiveManager
                )
            }

            var uploaded = 0
            var failed = 0
            var totalPruned = 0
            var savedLocalSms: File? = null
            var savedLocalCalls: File? = null
            val errors = mutableListOf<String>()

            val targets = config.targets.ifEmpty { listOf(TelephonyBackupConfig.DEFAULT_LOCAL_TARGET) }
            targets.forEachIndexed { idx, target ->
                val pct = 65 + ((idx.toLong() * 30L) / targets.size.coerceAtLeast(1)).toInt()
                publishJob(jobId, target.displayLabel, EditConversionJobState.RUNNING, pct, "Saving to ${target.displayLabel}…")
                val res = runCatching {
                    val fs = resolveTargetFs(target)
                    ensureDir(fs, target.folderPath)
                    smsArtifact?.let { art ->
                        val destPath = uploadArtifactToTarget(fs, target, art, config.packageFormat.mimeType)
                        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) savedLocalSms = File(destPath)
                    }
                    callsArtifact?.let { art ->
                        val destPath = uploadArtifactToTarget(fs, target, art, config.packageFormat.mimeType)
                        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) savedLocalCalls = File(destPath)
                    }
                    val pruned = TelephonyBackupRetentionPruner.pruneOnFileSystem(
                        fs = fs,
                        folderPath = target.folderPath,
                        mode = config.retentionMode,
                        keepDays = config.retentionKeepDays,
                        keepLatestCount = config.retentionKeepLatestCount,
                        nowMs = nowMs
                    )
                    totalPruned += pruned
                }
                if (res.isSuccess) {
                    uploaded++
                } else {
                    failed++
                    errors += "${target.displayLabel}: ${res.exceptionOrNull()?.message ?: "Upload failed"}"
                }
            }

            if (uploaded > 0) {
                configRepository.updateConfig { cur ->
                    cur.copy(
                        lastSmsMaxDateMs = maxOf(cur.lastSmsMaxDateMs, maxSmsSeen),
                        lastMmsMaxDateMs = maxOf(cur.lastMmsMaxDateMs, maxMmsSeen),
                        lastCallMaxDateMs = maxOf(cur.lastCallMaxDateMs, maxCallSeen),
                        lastBackupEpochMs = nowMs,
                        lastSmsCount = if (smsArtifact != null) smsCount else cur.lastSmsCount,
                        lastMmsCount = if (smsArtifact != null) mmsCount else cur.lastMmsCount,
                        lastCallCount = if (callsArtifact != null) callCount else cur.lastCallCount,
                        lastVerifiedSmsSha256 = smsArtifact?.sha256Hex ?: cur.lastVerifiedSmsSha256,
                        lastVerifiedSmsFileName = smsFileName ?: cur.lastVerifiedSmsFileName,
                        lastVerifiedCallsSha256 = callsArtifact?.sha256Hex ?: cur.lastVerifiedCallsSha256,
                        lastVerifiedCallsFileName = callsFileName ?: cur.lastVerifiedCallsFileName
                    )
                }
            }

            val finalState = if (failed > 0 && uploaded == 0) EditConversionJobState.FAILED else EditConversionJobState.COMPLETED
            publishJob(jobId, "SMS & Calls", finalState, 100, "$smsCount SMS • $mmsCount MMS • $callCount calls")
            notificationController?.endSession(jobId)

            TelephonyBackupRunSummary(
                smsBackedUp = smsCount,
                mmsBackedUp = mmsCount,
                callsBackedUp = callCount,
                smsFileName = smsFileName,
                callsFileName = callsFileName,
                smsSha256 = smsArtifact?.sha256Hex.orEmpty(),
                callsSha256 = callsArtifact?.sha256Hex.orEmpty(),
                targetsUploaded = uploaded,
                targetsFailed = failed,
                prunedCount = totalPruned,
                localSmsFile = savedLocalSms,
                localCallsFile = savedLocalCalls,
                errorSummary = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
            )
        } catch (t: Throwable) {
            publishJob(jobId, "SMS & Calls", EditConversionJobState.FAILED, 0, t.message.orEmpty(), error = t.message)
            notificationController?.endSession(jobId)
            TelephonyBackupRunSummary(targetsFailed = 1, errorSummary = t.message)
        } finally {
            passCopy?.let { Arrays.fill(it, '\u0000') }
            runCatching { workDir.deleteRecursively() }
        }
    }

    suspend fun restoreFromBackupFile(
        sourceFile: File,
        passphrase: CharArray? = null,
        restoreSms: Boolean = true,
        restoreMms: Boolean = true,
        restoreCalls: Boolean = true,
        onStatus: (String) -> Unit = {}
    ): TelephonyRestoreSummary = withContext(Dispatchers.IO) {
        val passCopy = passphrase?.copyOf()
        val jobId = "telephony_rs_${UUID.randomUUID().toString().take(8)}"
        val workDir = File(stagingRootDir, jobId).apply { mkdirs() }
        val partDir = File(workDir, "parts").apply { mkdirs() }
        publishJob(jobId, sourceFile.name, EditConversionJobState.RUNNING, 5, "Opening backup…")
        try {
            val isCalls = TelephonyBackupRules.isCallLogBackupFileName(sourceFile.name)
            val dedupIndex = storeGateway.buildExistingDedupIndex(
                includeMessages = !isCalls && (restoreSms || restoreMms),
                includeCalls = isCalls && restoreCalls
            )
            var smsRestored = 0
            var smsSkipped = 0
            var mmsRestored = 0
            var mmsSkipped = 0
            var callsRestored = 0
            var callsSkipped = 0
            val smsBatch = ArrayList<SmsMessageRecord>(50)
            val callsBatch = ArrayList<CallLogRecord>(50)

            TelephonyArchivePackaging.openBackupXmlStream(sourceFile, passCopy, archiveManager, workDir).use { handle ->
                if (isCalls) {
                    onStatus("Restoring call logs…")
                    SyncTechXmlStreamReader.readCalls(handle.inputStream) { call ->
                        if (!restoreCalls) return@readCalls
                        callsBatch += call
                        if (callsBatch.size >= 50) {
                            val (ins, sk) = storeGateway.restoreCallBatch(callsBatch, dedupIndex)
                            callsRestored += ins; callsSkipped += sk
                            callsBatch.clear()
                        }
                    }
                    if (callsBatch.isNotEmpty()) {
                        val (ins, sk) = storeGateway.restoreCallBatch(callsBatch, dedupIndex)
                        callsRestored += ins; callsSkipped += sk
                    }
                } else {
                    onStatus("Restoring messages…")
                    SyncTechXmlStreamReader.readSmses(
                        input = handle.inputStream,
                        partTempDir = if (restoreMms) partDir else null,
                        onSms = { sms ->
                            if (!restoreSms) return@readSmses
                            smsBatch += sms
                            if (smsBatch.size >= 50) {
                                val (ins, sk) = storeGateway.restoreSmsBatch(smsBatch, dedupIndex)
                                smsRestored += ins; smsSkipped += sk
                                smsBatch.clear()
                            }
                        },
                        onMms = { mms ->
                            if (!restoreMms) return@readSmses
                            val ok = storeGateway.restoreMmsRecord(mms, dedupIndex)
                            if (ok) mmsRestored++ else mmsSkipped++
                            mms.parts.forEach { p ->
                                val src = p.binarySource
                                if (src is MmsBinarySource.TempFile && src.deleteOnClose) {
                                    runCatching { src.file.delete() }
                                }
                            }
                        }
                    )
                    if (smsBatch.isNotEmpty()) {
                        val (ins, sk) = storeGateway.restoreSmsBatch(smsBatch, dedupIndex)
                        smsRestored += ins; smsSkipped += sk
                    }
                }
            }
            publishJob(jobId, sourceFile.name, EditConversionJobState.COMPLETED, 100, "Restored $smsRestored SMS • $mmsRestored MMS • $callsRestored calls")
            TelephonyRestoreSummary(smsRestored, smsSkipped, mmsRestored, mmsSkipped, callsRestored, callsSkipped)
        } finally {
            passCopy?.let { Arrays.fill(it, '\u0000') }
            runCatching { workDir.deleteRecursively() }
        }
    }

    suspend fun discoverBackupsAcrossTargets(): List<TelephonyBackupFileInfo> = withContext(Dispatchers.IO) {
        val cfg = configRepository.awaitLoadedConfig()
        val found = mutableListOf<TelephonyBackupFileInfo>()
        for (target in cfg.targets) {
            runCatching {
                val fs = resolveTargetFs(target)
                val nodes = fs.listDirectory(target.folderPath, includeHidden = false)
                nodes.filter { !it.isDirectory && TelephonyBackupRules.isTelephonyBackupFileName(it.name) }
                    .forEach { n ->
                        found += TelephonyBackupFileInfo(
                            mountId = target.mountId,
                            path = n.path,
                            fileName = n.name,
                            isCallsBackup = TelephonyBackupRules.isCallLogBackupFileName(n.name),
                            isEncrypted = n.name.endsWith(".1337enc", true),
                            sizeBytes = n.sizeBytes,
                            lastModifiedMs = n.lastModifiedMs,
                            targetLabel = target.displayLabel
                        )
                    }
            }
        }
        found.sortedByDescending { it.lastModifiedMs }
    }

    suspend fun stageRemoteBackupToLocal(info: TelephonyBackupFileInfo): File = withContext(Dispatchers.IO) {
        val fs = mountRegistry.getFileSystem(info.mountId)
            ?: throw IOException("Backup storage mount unavailable: ${info.mountId}")
        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            return@withContext File(info.path)
        }
        val stageDir = File(stagingRootDir, "viewer_stage").apply { mkdirs() }
        val localFile = File(stageDir, info.fileName)
        fs.openInputStream(info.path).use { inp ->
            FileOutputStream(localFile).use { out ->
                inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                out.flush()
            }
        }
        localFile
    }

    suspend fun freeUpPhoneSpaceOlderThan(cutoffEpochMs: Long, includeCalls: Boolean): Triple<Int, Int, Int> =
        withContext(Dispatchers.IO) {
            val cfg = configRepository.awaitLoadedConfig()
            check(cfg.hasVerifiedSmsBackup) { "Cannot delete messages without a verified SMS backup checksum." }
            val (smsDel, mmsDel) = storeGateway.deleteSmsAndMmsOlderThan(cutoffEpochMs)
            val callsDel = if (includeCalls && cfg.hasVerifiedCallsBackup) {
                storeGateway.deleteCallsOlderThan(cutoffEpochMs)
            } else 0
            Triple(smsDel, mmsDel, callsDel)
        }

    private suspend fun stageExistingArchiveXmlIfPresent(
        config: TelephonyBackupConfig,
        isCalls: Boolean,
        passphrase: CharArray?,
        workDir: File
    ): File? {
        val target = config.targets.firstOrNull() ?: return null
        val fileName = TelephonyBackupRules.buildBackupFileName(isCalls, 0L, config.packageFormat, TelephonyBackupType.ARCHIVE)
        val fs = runCatching { resolveTargetFs(target) }.getOrNull() ?: return null
        val remotePath = ExplorerPathUtils.joinPath(target.folderPath, fileName)
        val exists = runCatching { fs.stat(remotePath) != null }.getOrDefault(false)
        if (!exists) return null
        val localArchive = File(workDir, "existing_$fileName")
        runCatching {
            fs.openInputStream(remotePath).use { inp ->
                FileOutputStream(localArchive).use { out -> inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES) }
            }
        }.onFailure { return null }
        val extracted = File(workDir, "existing_${if (isCalls) "calls" else "sms"}.xml")
        TelephonyArchivePackaging.openBackupXmlStream(localArchive, passphrase, archiveManager, workDir).use { handle ->
            FileOutputStream(extracted).use { out ->
                handle.inputStream.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
            }
        }
        return extracted.takeIf { it.isFile && it.length() > 0L }
    }

    private suspend fun uploadArtifactToTarget(
        fs: ExplorerFileSystem,
        target: TelephonyBackupTargetRef,
        artifact: PackagedBackupArtifact,
        mimeType: String
    ): String {
        val finalName = artifact.file.name
        val destPath = ExplorerPathUtils.joinPath(target.folderPath, finalName)
        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val dst = File(destPath)
            dst.parentFile?.mkdirs()
            val part = File(dst.parentFile, ".$finalName.1337part")
            FileInputStream(artifact.file).use { inp ->
                FileOutputStream(part).use { out ->
                    inp.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                    out.flush()
                    runCatching { out.fd.sync() }
                }
            }
            TelephonyArchivePackaging.moveAtomic(part, dst)
            return dst.absolutePath
        }

        val transferId = "telephony_up_${UUID.randomUUID().toString().take(8)}"
        val ledger = transferRegistry?.ledger
        ledger?.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = "telephony_backup",
            direction = TransferRecordDirection.UPLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMS Backup • ${fs.providerType.label}",
            serverId = target.mountId,
            title = finalName,
            sourceUri = artifact.file.absolutePath,
            destParentUri = target.folderPath,
            destDisplayName = finalName,
            partUriOrToken = ".$finalName.1337part",
            totalBytes = artifact.sizeBytes
        )
        ledger?.markActive(transferId, routeTierLabel = target.providerLabel)

        val partName = ".$finalName.1337part"
        val partPath = ExplorerPathUtils.joinPath(target.folderPath, partName)
        var bytesSent = 0L
        try {
            FileInputStream(artifact.file).use { rawIn ->
                val tracked = object : FilterInputStream(rawIn) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val r = super.read(b, off, len)
                        if (r > 0) {
                            bytesSent += r
                            transferRegistry?.updateLiveProgress(
                                transferId = transferId,
                                currentBytes = bytesSent,
                                totalBytes = artifact.sizeBytes,
                                routeTierLabel = target.providerLabel,
                                state = ResumableTransferState.ACTIVE
                            )
                        }
                        return r
                    }
                }
                fs.openOutputStream(partPath, mimeType = mimeType, append = false).use { out ->
                    tracked.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
                    out.flush()
                }
            }
            runCatching { fs.delete(destPath, recursive = false) }
            fs.rename(partPath, finalName)
            transferRegistry?.clearLiveProgress(transferId)
            ledger?.markCompleted(transferId, artifact.sizeBytes)
            return destPath
        } catch (t: Throwable) {
            runCatching { fs.delete(partPath, recursive = false) }
            transferRegistry?.clearLiveProgress(transferId)
            ledger?.flushCheckpointOnStopOrDisconnect(
                transferId = transferId,
                confirmedBytes = bytesSent,
                totalBytes = artifact.sizeBytes,
                newState = ResumableTransferState.FAILED,
                delayReason = TransferDelayReason.CONNECTION_LOST_RETRYING,
                lastError = t.message
            )
            throw t
        }
    }

    private fun resolveTargetFs(target: TelephonyBackupTargetRef): ExplorerFileSystem {
        mountRegistry.getFileSystem(target.mountId)?.let { return it }
        if (target.mountId == TelephonyBackupRules.DEFAULT_LOCAL_MOUNT_ID) {
            val dir = File(target.folderPath)
            dir.mkdirs()
            return LocalDirectFileSystem(target.mountId, target.displayLabel, dir.parentFile ?: dir)
        }
        throw IOException("Backup destination mount unavailable: ${target.displayLabel}")
    }

    private suspend fun ensureDir(fs: ExplorerFileSystem, path: String) {
        val norm = ExplorerPathUtils.normalizePath(path)
        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            File(norm).mkdirs(); return
        }
        if (fs.stat(norm)?.isDirectory == true) return
        val rootNorm = ExplorerPathUtils.normalizePath(fs.rootPath).trimEnd('/')
        val rel = norm.removePrefix(rootNorm).trim('/')
        var cursor = rootNorm.ifEmpty { "/" }
        for (seg in rel.split('/').filter { it.isNotBlank() }) {
            val next = ExplorerPathUtils.joinPath(cursor, seg)
            if (fs.stat(next)?.isDirectory != true) fs.createDirectory(cursor, seg)
            cursor = next
        }
    }

    private fun publishJob(
        jobId: String,
        rootLabel: String,
        state: EditConversionJobState,
        percent: Int,
        detail: String,
        error: String? = null
    ) {
        val item = EditConversionJobItem(
            jobId = jobId,
            kind = EditConversionKind.TELEPHONY_BACKUP_RESTORE,
            rootLabel = rootLabel,
            activePath = detail,
            state = state,
            percent = percent.coerceIn(0, 100),
            errorDetail = error
        )
        val actions = object : EditConversionJobActions {
            override fun pause() {}
            override fun resume() {}
            override fun cancel() { cancelled.set(true) }
            override fun retry() {}
        }
        editConversionRegistry?.register(item, actions)
    }
}
