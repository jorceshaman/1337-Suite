package com.danielsapps.suite1337.core.system.appbackup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.ApkInstallEvent
import com.danielsapps.suite1337.core.explorer.apk.ApkInstallStatusBus
import com.danielsapps.suite1337.core.explorer.apk.ApkLocalPackageInspector
import com.danielsapps.suite1337.core.explorer.apk.ApkSessionInstaller
import com.danielsapps.suite1337.core.explorer.apk.ApkStagingCachePolicy
import com.danielsapps.suite1337.core.explorer.apk.ObbExpansionStager
import com.danielsapps.suite1337.core.explorer.apk.PendingApkInstallRequest
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BatchRestoreQueueState(
    val isRunning: Boolean = false,
    val currentIndex: Int = 0,
    val totalCount: Int = 0,
    val currentAppLabel: String = "",
    val currentPhaseText: UiText? = null,
    val succeededCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val lastError: String? = null
)

data class GuidedDowngradeState(
    val version: BackedUpApkVersion,
    val stagedLocalFile: File,
    val uninstallCompleted: Boolean = false
)

/**
 * Stages local or remote NAS/Cloud APK/APKS/XAPK backups sequentially via
 * `externalCacheDir/apk_install_staging/`, runs data-preserving in-place downgrade
 * (`pm install-create -r -d`) when Shizuku/Root is active or a guided 2-step
 * `ACTION_DELETE` -> `PackageInstaller.Session` reinstall on stock Android, and supports
 * optional sidecar data restore (`restorecon` + live UID `chown`) strictly under Root.
 */
class ApkBatchRestoreInstaller(
    context: Context,
    private val destinationWriter: AppBackupDestinationWriter,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val shizukuProvider: () -> ShizukuPrivilegeManager?,
    private val isShizukuInitialized: () -> Boolean,
    private val rootProvider: () -> RootPrivilegeManager?,
    private val isRootInitialized: () -> Boolean
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionInstaller = ApkSessionInstaller(
        context = appContext,
        shizukuProvider = { if (isShizukuInitialized()) shizukuProvider() else null },
        rootProvider = { if (isRootInitialized()) rootProvider() else null }
    )

    val stagingDir: File
        get() = File(appContext.externalCacheDir ?: appContext.cacheDir, ApkStagingCachePolicy.STAGING_DIR_NAME)
            .apply { if (!exists()) mkdirs() }

    private val _queueState = MutableStateFlow(BatchRestoreQueueState())
    val queueState: StateFlow<BatchRestoreQueueState> = _queueState.asStateFlow()

    private val _guidedDowngrade = MutableStateFlow<GuidedDowngradeState?>(null)
    val guidedDowngrade: StateFlow<GuidedDowngradeState?> = _guidedDowngrade.asStateFlow()

    private var batchJob: Job? = null
    @Volatile
    private var skipCurrentRequested = false

    fun detectBackend(): PrivilegedControlBackend = when {
        isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED -> PrivilegedControlBackend.ROOT
        isShizukuInitialized() && shizukuProvider()?.isActivelyAuthorized == true -> PrivilegedControlBackend.SHIZUKU
        else -> PrivilegedControlBackend.STOCK_UNPRIVILEGED
    }

    suspend fun stageArchiveLocally(version: BackedUpApkVersion, rootFolderPath: String): File =
        withContext(Dispatchers.IO) {
            val fs = destinationWriter.resolveTargetFileSystem(version.mountId, rootFolderPath)
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && File(version.archivePath).isFile) {
                return@withContext File(version.archivePath)
            }
            val keyedName = ApkStagingCachePolicy.keyedStagingFileName(
                version.fileName,
                version.sizeBytes,
                version.modifiedMs
            )
            val cached = ApkStagingCachePolicy.resolveReusableStagedFile(
                stagingDir = stagingDir,
                fileName = keyedName,
                expectedSizeBytes = version.sizeBytes,
                expectedModifiedMs = version.modifiedMs,
                sourceId = "${version.mountId}::${version.archivePath}"
            )?.takeIf { TransferIntegrity.isCachedFileUsable(it, version.sizeBytes) }
            if (cached != null) return@withContext cached

            val partFile = File(stagingDir, ".${keyedName}.1337part")
            val finalFile = File(stagingDir, keyedName)
            try {
                fs.openInputStream(version.archivePath).use { inp ->
                    FileOutputStream(partFile).use { out ->
                        inp.copyTo(out, 128 * 1024)
                        out.flush()
                        out.fd.sync()
                    }
                }
                TransferIntegrity.verifyOrDelete(partFile, version.fileName, version.sizeBytes)
                ApkBackupPackager.commitPartAtomic(partFile, finalFile)
                ApkStagingCachePolicy.recordStagedFile(
                    stagingDir, finalFile, finalFile.length(), version.modifiedMs,
                    "${version.mountId}::${version.archivePath}"
                )
                runCatching { ApkStagingCachePolicy.pruneSupersededCopies(stagingDir, finalFile) }
                finalFile
            } catch (t: Throwable) {
                runCatching { partFile.delete() }
                throw t
            }
        }

    suspend fun installOrRollbackSingle(
        version: BackedUpApkVersion,
        rootFolderPath: String,
        restoreRootData: Boolean = false,
        rootDataPassphrase: CharArray? = null,
        onLaunchUninstallIntent: (Intent) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val localFile = stageArchiveLocally(version, rootFolderPath)
            val isDowngrade = version.comparisonStatus == VersionComparisonStatus.DOWNGRADE_CANDIDATE
            val backend = detectBackend()
            if (isDowngrade && backend == PrivilegedControlBackend.STOCK_UNPRIVILEGED) {
                _guidedDowngrade.value = GuidedDowngradeState(version, localFile, uninstallCompleted = false)
                val uninstallIntent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${version.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                onLaunchUninstallIntent(uninstallIntent)
                return@runCatching "GUIDED_UNINSTALL_LAUNCHED"
            }
            val resultMsg = installStagedFile(localFile, version, allowDowngrade = isDowngrade, backend = backend)
            if (restoreRootData && version.rootDataSidecarPath != null &&
                backend == PrivilegedControlBackend.ROOT
            ) {
                restoreRootDataSidecar(version, rootFolderPath, rootDataPassphrase)
            }
            resultMsg
        }
    }

    suspend fun continueGuidedDowngradeInstall(): Result<String> = withContext(Dispatchers.IO) {
        val state = _guidedDowngrade.value ?: return@withContext Result.failure(IllegalStateException("No pending downgrade."))
        runCatching {
            val summary = ApkLocalPackageInspector.inspectLocalPackageFile(
                appContext, stagingDir, state.stagedLocalFile, state.version.fileName
            )
            sessionInstaller.install(
                request = PendingApkInstallRequest(state.stagedLocalFile, summary, null, restartAfterUpdate = false),
                onWriteProgress = {},
                beforeCommit = {}
            )
            _guidedDowngrade.value = null
            "SESSION_COMMITTED"
        }
    }

    fun dismissGuidedDowngrade() {
        _guidedDowngrade.value = null
    }

    fun startBatchRestore(
        versions: List<BackedUpApkVersion>,
        rootFolderPath: String
    ) {
        if (versions.isEmpty()) return
        batchJob?.cancel()
        skipCurrentRequested = false
        val jobId = "apk_restore_${UUID.randomUUID().toString().take(8)}"
        val backend = detectBackend()
        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.APP_BACKUP_RESTORE,
                rootLabel = "Batch Restore (${versions.size})",
                activePath = versions.first().appLabel,
                state = EditConversionJobState.RUNNING,
                percent = 0,
                unitsDone = 0,
                unitsTotal = versions.size
            ),
            object : EditConversionJobActions {
                override fun pause() = Unit
                override fun resume() = Unit
                override fun cancel() { cancelBatchRestore() }
                override fun retry() = Unit
            }
        )
        batchJob = scope.launch {
            var ok = 0
            var skipped = 0
            var failed = 0
            var lastErr: String? = null
            try {
                versions.forEachIndexed { idx, version ->
                    skipCurrentRequested = false
                    val pct = (idx * 100 / versions.size).coerceIn(0, 99)
                    _queueState.value = BatchRestoreQueueState(
                        isRunning = true,
                        currentIndex = idx + 1,
                        totalCount = versions.size,
                        currentAppLabel = version.appLabel,
                        currentPhaseText = UiText.StringResource(R.string.app_backup_restore_staging, version.appLabel),
                        succeededCount = ok,
                        skippedCount = skipped,
                        failedCount = failed,
                        lastError = lastErr
                    )
                    editConversionRegistry.publish(
                        EditConversionJobItem(
                            jobId = jobId,
                            kind = EditConversionKind.APP_BACKUP_RESTORE,
                            rootLabel = "Batch Restore (${versions.size})",
                            activePath = version.appLabel,
                            state = EditConversionJobState.RUNNING,
                            percent = pct,
                            unitsDone = idx,
                            unitsTotal = versions.size
                        )
                    )
                    try {
                        val localFile = stageArchiveLocally(version, rootFolderPath)
                        if (skipCurrentRequested) {
                            skipped++
                            return@forEachIndexed
                        }
                        val allowDowngrade = version.comparisonStatus == VersionComparisonStatus.DOWNGRADE_CANDIDATE
                        _queueState.update {
                            it.copy(currentPhaseText = UiText.StringResource(R.string.app_backup_restore_installing, version.appLabel))
                        }
                        installStagedFile(localFile, version, allowDowngrade = allowDowngrade, backend = backend)
                        ok++
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        failed++
                        lastErr = "${version.appLabel}: ${t.message ?: t.javaClass.simpleName}"
                    }
                }
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.APP_BACKUP_RESTORE,
                        rootLabel = "Batch Restore (${versions.size})",
                        state = if (failed > 0 && ok == 0) EditConversionJobState.FAILED else EditConversionJobState.COMPLETED,
                        percent = 100,
                        unitsDone = ok,
                        unitsTotal = versions.size,
                        failedItems = failed,
                        errorDetail = lastErr
                    )
                )
            } catch (_: CancellationException) {
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.APP_BACKUP_RESTORE,
                        rootLabel = "Batch Restore (${versions.size})",
                        state = EditConversionJobState.CANCELLED,
                        unitsDone = ok,
                        unitsTotal = versions.size
                    )
                )
            } finally {
                _queueState.value = BatchRestoreQueueState(
                    isRunning = false,
                    currentIndex = versions.size,
                    totalCount = versions.size,
                    succeededCount = ok,
                    skippedCount = skipped,
                    failedCount = failed,
                    lastError = lastErr
                )
            }
        }
    }

    fun skipCurrent() {
        skipCurrentRequested = true
    }

    fun cancelBatchRestore() {
        batchJob?.cancel()
        batchJob = null
    }

    private suspend fun installStagedFile(
        localFile: File,
        version: BackedUpApkVersion,
        allowDowngrade: Boolean,
        backend: PrivilegedControlBackend
    ): String {
        val summary = ApkLocalPackageInspector.inspectLocalPackageFile(appContext, stagingDir, localFile, version.fileName)
        if (backend == PrivilegedControlBackend.STOCK_UNPRIVILEGED) {
            val result = coroutineScope {
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    ApkInstallStatusBus.events.first { it is ApkInstallEvent.Success || it is ApkInstallEvent.Failure }
                }
                try {
                    sessionInstaller.install(
                        request = PendingApkInstallRequest(localFile, summary, null, restartAfterUpdate = false),
                        onWriteProgress = {},
                        beforeCommit = {}
                    )
                    waiter.await()
                } catch (t: Throwable) {
                    waiter.cancel()
                    throw t
                }
            }
            return when (result) {
                is ApkInstallEvent.Success -> "Success"
                is ApkInstallEvent.Failure -> throw IOException(result.message.asString(appContext))
                else -> "Committed"
            }
        }

        val tempDir = File(stagingDir, ".restore_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            if (summary.containerKind.isSplitBundle && !summary.splitPlan?.obbEntryNames.isNullOrEmpty()) {
                ZipFile(localFile).use { zip ->
                    ObbExpansionStager.stageObbsFromZip(
                        zip = zip,
                        obbEntryNames = summary.splitPlan!!.obbEntryNames,
                        packageNameHint = summary.packageName,
                        externalStorageRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull(),
                        shizukuProvider = { if (isShizukuInitialized()) shizukuProvider() else null },
                        rootProvider = { if (isRootInitialized()) rootProvider() else null }
                    )
                }
            }
            val apks = if (!summary.containerKind.isSplitBundle) {
                listOf(localFile)
            } else {
                val plan = summary.splitPlan ?: throw IOException("No split plan available.")
                ZipFile(localFile).use { zip ->
                    plan.selectedApkEntries.mapIndexedNotNull { idx, entryName ->
                        val e = zip.getEntry(entryName) ?: return@mapIndexedNotNull null
                        val dst = File(tempDir, entryName.substringAfterLast('/').ifBlank { "split_$idx.apk" })
                        zip.getInputStream(e).use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out, 128 * 1024) } }
                        dst
                    }
                }
            }
            return when (backend) {
                PrivilegedControlBackend.SHIZUKU ->
                    shizukuProvider()?.silentInstallApks(apks, allowDowngrade = allowDowngrade)?.getOrThrow()
                        ?: throw IOException("Shizuku unavailable.")
                PrivilegedControlBackend.ROOT -> installViaRoot(apks, allowDowngrade)
                PrivilegedControlBackend.STOCK_UNPRIVILEGED -> "Committed"
            }
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private suspend fun installViaRoot(apkFiles: List<File>, allowDowngrade: Boolean): String {
        val root = rootProvider() ?: throw IOException("Root unavailable.")
        val totalSize = apkFiles.sumOf { it.length().coerceAtLeast(0L) }
        val flags = if (allowDowngrade) "-r -d" else "-r"
        val createRes = root.daemon.execute("pm install-create $flags -S $totalSize")
        val sessionId = Regex("\\[(\\d+)]").find(createRes.stdoutText)?.groupValues?.get(1)
            ?: throw IOException(createRes.stdoutText.ifBlank { createRes.stderr.ifBlank { "pm install-create failed" } })
        try {
            apkFiles.forEachIndexed { idx, f ->
                val safeName = f.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val w = root.daemon.execute("pm install-write -S ${f.length()} $sessionId $safeName ${PosixShellEscape.quote(f.absolutePath)}")
                if (!w.isSuccess) throw IOException(w.stderr.ifBlank { "pm install-write failed (#$idx)" })
            }
            val c = root.daemon.execute("pm install-commit $sessionId")
            if (!c.isSuccess || !c.stdoutText.contains("Success", ignoreCase = true)) {
                throw IOException(c.stdoutText.ifBlank { c.stderr.ifBlank { "pm install-commit failed" } })
            }
            return c.stdoutText.trim()
        } catch (t: Throwable) {
            runCatching { root.daemon.execute("pm install-abandon $sessionId") }
            throw t
        }
    }

    private suspend fun restoreRootDataSidecar(
        version: BackedUpApkVersion,
        rootFolderPath: String,
        passphrase: CharArray?
    ) {
        val sidecarPath = version.rootDataSidecarPath ?: return
        val root = rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED } ?: return
        val liveUid = runCatching { appContext.packageManager.getApplicationInfo(version.packageName, 0).uid }.getOrNull() ?: return
        val fs = destinationWriter.resolveTargetFileSystem(version.mountId, rootFolderPath)
        val tempDir = File(stagingDir, ".rdata_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val localSidecar = File(tempDir, sidecarPath.substringAfterLast('/'))
            fs.openInputStream(sidecarPath).use { inp -> FileOutputStream(localSidecar).use { inp.copyTo(it) } }
            val zstFile = if (version.rootDataEncrypted || localSidecar.name.endsWith(".1337enc")) {
                val pass = passphrase ?: throw IOException("Passphrase required to decrypt .1337enc root data.")
                File(tempDir, "decrypted.tar.zst").also { out ->
                    ApkBackupPackager.decryptFile1337Enc(localSidecar, out, pass)
                }
            } else {
                localSidecar
            }
            val extracted = File(tempDir, "extracted").apply { mkdirs() }
            ApkBackupPackager.extractTarZstToDirectory(zstFile, extracted)
            val dataTar = File(extracted, "data.tar")
            if (dataTar.isFile) {
                val pkg = version.packageName
                val qTar = PosixShellEscape.quote(dataTar.absolutePath)
                val qDataDir = PosixShellEscape.quote("/data/data/$pkg")
                root.daemon.execute("am force-stop $pkg")
                root.daemon.execute("tar -xf $qTar -C /data/data")
                root.daemon.execute("chown -R $liveUid:$liveUid -- $qDataDir")
                root.daemon.execute("restorecon -RF -- $qDataDir 2>/dev/null || true")
            }
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }
}
