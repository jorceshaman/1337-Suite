package com.danielsapps.suite1337.core.explorer.apk

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerResumableTransferBridge
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
import com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates local zero-copy `.apk`, split-bundle (`.apks`/`.xapk`/`.apkm`), archive, and
 * remote (SMB/SFTP/WebDAV/Nextcloud/Cloud/Vault) staging, inspection, unknown-sources gating,
 * `FileProvider` / `PackageInstaller.Session` launches, optional active Shizuku/Root silent
 * installs, and 24-hour self-update-safe staging retention.
 */
class ApkPackageInstallerCoordinator(
    context: Context,
    private val mountRegistry: MountRegistry,
    private val unifiedTransferRegistryProvider: () -> UnifiedTransferRegistry?,
    private val notificationControllerProvider: () -> TransferProgressNotificationController?,
    private val shizukuProvider: () -> ShizukuPrivilegeManager?,
    private val isShizukuInitialized: () -> Boolean,
    private val rootProvider: () -> RootPrivilegeManager?,
    private val isRootInitialized: () -> Boolean
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val unknownSourcesGate = UnknownSourcesInstallGateStateMachine<PendingApkInstallRequest>()

    val stagingDir: File
        get() = File(appContext.externalCacheDir ?: appContext.cacheDir, ApkStagingCachePolicy.STAGING_DIR_NAME)
            .apply { if (!exists()) mkdirs() }

    private val _sheetState = MutableStateFlow<ApkSheetSessionState?>(null)
    val sheetState: StateFlow<ApkSheetSessionState?> = _sheetState.asStateFlow()

    val installEvents: SharedFlow<ApkInstallEvent> = ApkInstallStatusBus.events

    private var activeJob: Job? = null
    private var installJob: Job? = null
    private var activeTransferId: String? = null
    private val sessionInstaller = ApkSessionInstaller(
        context = appContext,
        shizukuProvider = { if (isShizukuInitialized()) shizukuProvider() else null },
        rootProvider = { if (isRootInitialized()) rootProvider() else null }
    )

    /** `mountId::path` of the folder the user was browsing; persisted in the self-update restart marker. */
    @Volatile
    var activeExplorerUri: String? = null

    init {
        scope.launch { ApkInstallStatusBus.events.collect(::onInstallEvent) }
    }

    fun pruneExpiredStagingOnStartup() {
        scope.launch { runCatching { ApkStagingCachePolicy.pruneExpiredStagingFiles(stagingDir) } }
    }

    fun availableSilentInstallBackend(): SilentInstallBackend? {
        if (isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED) {
            return SilentInstallBackend.ROOT
        }
        if (isShizukuInitialized() && shizukuProvider()?.isActivelyAuthorized == true) {
            return SilentInstallBackend.SHIZUKU
        }
        return null
    }

    fun dismissSheet() {
        activeJob?.cancel()
        activeJob = null
        installJob?.cancel()
        installJob = null
        activeTransferId?.let { notificationControllerProvider()?.cancelTransferSession(it) }
        activeTransferId = null
        _sheetState.value = null
    }

    fun requestAutoInstallDuringStaging() {
        val current = _sheetState.value as? ApkSheetSessionState.Staging ?: return
        _sheetState.value = current.copy(autoInstallWhenReady = true)
    }

    fun cancelActiveStaging() = dismissSheet()

    fun openForExplorerNode(
        node: ExplorerNode,
        autoInstall: Boolean = false,
        onLaunchUnknownSourcesSettings: ((Intent) -> Unit)? = null
    ) {
        activeJob?.cancel()
        val sourceId = "${node.mountId}::${ExplorerPathUtils.normalizePath(node.path)}"
        // `<name>_<sizeBytes>_<modifiedMs>.apk`: a rebuilt APK with the same name never reuses an older staged copy.
        val stagedName = ApkStagingCachePolicy.keyedStagingFileName(node.name, node.sizeBytes, node.lastModifiedMs)
        val isLocalDirect = node.providerType == ExplorerProviderType.LOCAL_DIRECT &&
            node.path.isNotBlank() && File(node.path).isFile

        activeJob = scope.launch {
            try {
                if (isLocalDirect) {
                    val file = File(node.path)
                    val summary = ApkLocalPackageInspector.inspectLocalPackageFile(appContext, stagingDir, file, node.name)
                    _sheetState.value = ApkSheetSessionState.Ready(node, file, summary, wasReusedFromCache = false)
                    if (autoInstall && onLaunchUnknownSourcesSettings != null) initiateInstall(onLaunchUnknownSourcesSettings)
                    return@launch
                }

                val cached = ApkStagingCachePolicy.resolveReusableStagedFile(
                    stagingDir = stagingDir,
                    fileName = stagedName,
                    expectedSizeBytes = node.sizeBytes,
                    expectedModifiedMs = node.lastModifiedMs,
                    sourceId = sourceId
                )?.takeIf { TransferIntegrity.isCachedFileUsable(it, node.sizeBytes, ::isReadableApkArchive) }
                if (cached != null) {
                    runCatching { ApkStagingCachePolicy.pruneSupersededCopies(stagingDir, cached) }
                    val summary = ApkLocalPackageInspector.inspectLocalPackageFile(appContext, stagingDir, cached, node.name)
                    _sheetState.value = ApkSheetSessionState.Ready(node, cached, summary, wasReusedFromCache = true)
                    if (autoInstall && onLaunchUnknownSourcesSettings != null) initiateInstall(onLaunchUnknownSourcesSettings)
                    return@launch
                }

                val stagedFile = stageNodeToCache(node, sourceId, stagedName, autoInstall)
                val summary = ApkLocalPackageInspector.inspectLocalPackageFile(appContext, stagingDir, stagedFile, node.name)
                val shouldAuto = (_sheetState.value as? ApkSheetSessionState.Staging)?.autoInstallWhenReady ?: autoInstall
                _sheetState.value = ApkSheetSessionState.Ready(node, stagedFile, summary, wasReusedFromCache = false)
                if (shouldAuto && onLaunchUnknownSourcesSettings != null) initiateInstall(onLaunchUnknownSourcesSettings)
            } catch (_: CancellationException) {
                // Dismissed or superseded
            } catch (t: Throwable) {
                reportStagingError(node, node.name, t)
            } finally {
                activeTransferId = null
            }
        }
    }

    fun openForIncomingFileOrUri(uri: Uri, displayName: String, stagedFile: File?) {
        activeJob?.cancel()
        val safeName = ApkStagingCachePolicy.sanitizeStagingFileName(displayName)
        activeJob = scope.launch {
            try {
                val targetFile = if (stagedFile != null && stagedFile.isFile) {
                    val persisted = File(stagingDir, safeName)
                    if (stagedFile.canonicalPath != persisted.canonicalPath) {
                        stagedFile.copyTo(persisted, overwrite = true)
                        TransferIntegrity.verifyOrDelete(persisted, safeName, stagedFile.length(), ::isReadableApkArchive)
                        ApkStagingCachePolicy.recordStagedFile(stagingDir, persisted, persisted.length(), stagedFile.lastModified(), uri.toString())
                    }
                    persisted
                } else {
                    val persisted = File(stagingDir, safeName)
                    val part = File(stagingDir, ResumableTransferLedger.hiddenPartFileName(safeName))
                    val sink = FileChannelPartSink(part, stagingDir)
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IOException("Unable to open package URI.")
                    input.use { stream ->
                        val buf = ByteArray(128 * 1024)
                        var copied = 0L
                        while (true) {
                            val r = stream.read(buf)
                            if (r < 0) break
                            if (r > 0) { sink.write(buf, 0, r); copied += r }
                        }
                        sink.commitAtomic(safeName, copied)
                        TransferIntegrity.verifyOrDelete(persisted, safeName, copied, ::isReadableApkArchive)
                        ApkStagingCachePolicy.recordStagedFile(stagingDir, persisted, copied, System.currentTimeMillis(), uri.toString())
                    }
                    persisted
                }
                val syntheticNode = ExplorerNode(
                    mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                    providerType = ExplorerProviderType.LOCAL_DIRECT,
                    path = targetFile.absolutePath,
                    name = displayName,
                    kind = ExplorerNodeKind.FILE,
                    sizeBytes = targetFile.length(),
                    lastModifiedMs = targetFile.lastModified(),
                    mimeType = "application/vnd.android.package-archive",
                    extension = displayName.substringAfterLast('.', "apk"),
                    uriString = Uri.fromFile(targetFile).toString(),
                    isHidden = false
                )
                val summary = ApkLocalPackageInspector.inspectLocalPackageFile(appContext, stagingDir, targetFile, displayName)
                _sheetState.value = ApkSheetSessionState.Ready(syntheticNode, targetFile, summary, wasReusedFromCache = false)
            } catch (_: CancellationException) {
                // Dismissed
            } catch (t: Throwable) {
                reportStagingError(null, displayName, t)
            }
        }
    }

    fun setRestartAfterUpdate(enabled: Boolean) {
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        _sheetState.value = ready.copy(restartAfterUpdate = enabled)
    }

    fun initiateInstall(onLaunchUnknownSourcesSettings: (Intent) -> Unit) {
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        if (ready.isInstallingSession) return
        val request = PendingApkInstallRequest(ready.localFile, ready.summary, ready.node, ready.restartAfterUpdate)
        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else true
        when (val decision = unknownSourcesGate.evaluateInstallAttempt(request, canInstall)) {
            is UnknownSourcesGateAction.RequestPermissionInSettings ->
                onLaunchUnknownSourcesSettings(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appContext.packageName}")))
            is UnknownSourcesGateAction.ProceedNow -> performSystemInstall(decision.request)
        }
    }

    fun onUnknownSourcesSettingsReturned() {
        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else true
        when (val resumed = unknownSourcesGate.onSettingsActivityReturned(canInstall)) {
            is UnknownSourcesResumeAction.AutoResumeInstall -> performSystemInstall(resumed.request)
            is UnknownSourcesResumeAction.StillDenied ->
                updateReadyError(UiText.StringResource(R.string.apk_install_err_unknown_sources_denied), notify = false)
            UnknownSourcesResumeAction.NoPendingInstall -> Unit
        }
    }

    fun performSilentInstall(backend: SilentInstallBackend, allowDowngrade: Boolean = false) {
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        _sheetState.value = ready.copy(installPhase = ApkInstallPhase.VERIFYING_AND_LAUNCHING, installError = null)
        val request = PendingApkInstallRequest(ready.localFile, ready.summary, ready.node, ready.restartAfterUpdate)
        scope.launch {
            val tempDir = File(stagingDir, ".silent_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                if (ready.summary.containerKind.isSplitBundle && !ready.summary.splitPlan?.obbEntryNames.isNullOrEmpty()) {
                    val obbNames = ready.summary.splitPlan!!.obbEntryNames
                    runCatching {
                        ZipFile(ready.localFile).use { zip ->
                            ObbExpansionStager.stageObbsFromZip(
                                zip = zip,
                                obbEntryNames = obbNames,
                                packageNameHint = ready.summary.packageName,
                                externalStorageRoot = runCatching { android.os.Environment.getExternalStorageDirectory() }.getOrNull(),
                                shizukuProvider = { if (isShizukuInitialized()) shizukuProvider() else null },
                                rootProvider = { if (isRootInitialized()) rootProvider() else null }
                            )
                        }
                    }
                }
                val apkFiles = extractInstallableApkFiles(ready.localFile, ready.summary, tempDir)
                // Self-update: this process is replaced mid-command, so persist the relaunch marker first.
                persistSelfUpdateMarkerIfRequested(request)
                val result = when (backend) {
                    SilentInstallBackend.SHIZUKU ->
                        shizukuProvider()?.silentInstallApks(apkFiles, allowDowngrade = allowDowngrade)
                            ?: Result.failure(IllegalStateException("Shizuku unavailable."))
                    SilentInstallBackend.ROOT -> silentInstallViaRoot(apkFiles, allowDowngrade = allowDowngrade)
                }
                result.onSuccess {
                    _sheetState.value = ready.copy(installPhase = ApkInstallPhase.IDLE, installError = null)
                    ApkInstallStatusBus.emit(ApkInstallEvent.Success(ready.summary.packageName))
                }.onFailure { err ->
                    SelfUpdateRestartMarkerStore.delete(appContext.filesDir)
                    reportInstallError(UserFriendlyErrorMapper.map(err))
                }
            } finally {
                runCatching { tempDir.deleteRecursively() }
            }
        }
    }

    /**
     * Secondary "Use System File Installer" path (`ACTION_VIEW` + `ClipData` + `FLAG_GRANT_READ_URI_PERMISSION`)
     * for single `.apk` files when the `PackageInstaller.Session` flow is blocked or misbehaves on an OEM build.
     */
    fun launchSystemFileInstaller() {
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        if (ready.summary.containerKind.isSplitBundle) {
            reportInstallError(UiText.StringResource(R.string.apk_install_err_system_installer_bundle))
            return
        }
        val request = PendingApkInstallRequest(ready.localFile, ready.summary, ready.node, ready.restartAfterUpdate)
        scope.launch {
            try {
                val contentUri = fileProviderUriOrStagedCopy(request.localFile)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, APK_MIME)
                    clipData = ClipData.newRawUri(request.localFile.name, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                persistSelfUpdateMarkerIfRequested(request)
                val host = ForegroundActivityTracker.current()
                if (host != null) host.startActivity(intent) else appContext.startActivity(intent)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                SelfUpdateRestartMarkerStore.delete(appContext.filesDir)
                reportInstallError(UserFriendlyErrorMapper.map(t))
            }
        }
    }

    /** `FileProvider` URI for [file]; copies into `apk_install_staging/` when the path is outside every provider root. */
    private fun fileProviderUriOrStagedCopy(file: File): Uri {
        val authority = "${appContext.packageName}.fileprovider"
        return try {
            FileProvider.getUriForFile(appContext, authority, file)
        } catch (_: IllegalArgumentException) {
            val copy = File(stagingDir, ApkStagingCachePolicy.keyedStagingFileName(file.name, file.length(), file.lastModified()))
            if (!copy.isFile || copy.length() != file.length()) file.copyTo(copy, overwrite = true)
            FileProvider.getUriForFile(appContext, authority, copy)
        }
    }

    /**
     * Streams every verified APK byte into a `PackageInstaller.Session` (single `.apk`, self-update, or split
     * bundle) and commits it, showing "Staging... X%" -> "Verifying & launching Android installer...".
     * The sheet stays open until `STATUS_PENDING_USER_ACTION` or a terminal status arrives.
     */
    private fun performSystemInstall(request: PendingApkInstallRequest) {
        installJob?.cancel()
        updateReady { it.copy(installPhase = ApkInstallPhase.WRITING_SESSION, stagingPercent = 0, installError = null) }
        installJob = scope.launch {
            try {
                sessionInstaller.install(
                    request = request,
                    onWriteProgress = { pct ->
                        updateReady { it.copy(installPhase = ApkInstallPhase.WRITING_SESSION, stagingPercent = pct) }
                    },
                    beforeCommit = {
                        persistSelfUpdateMarkerIfRequested(request)
                        updateReady { it.copy(installPhase = ApkInstallPhase.VERIFYING_AND_LAUNCHING, stagingPercent = 100) }
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SelfUpdateRestartMarkerStore.delete(appContext.filesDir)
                reportInstallError(UserFriendlyErrorMapper.map(t))
            }
        }
    }

    /** Persists `self_update_restart_marker.json` right before `commit(...)` / the `ACTION_VIEW` launch. */
    private fun persistSelfUpdateMarkerIfRequested(request: PendingApkInstallRequest) {
        if (!request.restartAfterUpdate || request.summary.packageName != appContext.packageName) return
        val installed = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0) }.getOrNull()
        SelfUpdateRestartMarkerStore.write(
            appContext.filesDir,
            SelfUpdateRestartMarker(
                requestedAtMs = System.currentTimeMillis(),
                previousVersionCode = installed?.longVersionCode ?: 0L,
                previousUpdateTimeMs = installed?.lastUpdateTime ?: 0L,
                stagedApkPath = request.localFile.absolutePath,
                activeExplorerUri = activeExplorerUri
            )
        )
    }

    private fun onInstallEvent(event: ApkInstallEvent) {
        when (event) {
            ApkInstallEvent.PendingUserAction ->
                updateReady { it.copy(installPhase = ApkInstallPhase.AWAITING_USER_CONFIRMATION, installError = null) }
            is ApkInstallEvent.Failure ->
                updateReady { it.copy(installPhase = ApkInstallPhase.IDLE, stagingPercent = 0, installError = event.message) }
            is ApkInstallEvent.Success -> dismissSheet()
        }
    }

    private inline fun updateReady(transform: (ApkSheetSessionState.Ready) -> ApkSheetSessionState.Ready) {
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        _sheetState.value = transform(ready)
    }

    private suspend fun stageNodeToCache(node: ExplorerNode, sourceId: String, stagedName: String, autoInstall: Boolean): File {
        val fs = mountRegistry.getFileSystem(node.mountId) ?: throw IOException("Storage mount unavailable: ${node.mountId}")
        val sanitized = ApkStagingCachePolicy.sanitizeStagingFileName(stagedName)
        val totalHint = node.sizeBytes.coerceAtLeast(0L)
        val transferId = "apk_stage_${UUID.randomUUID().toString().take(8)}"
        activeTransferId = transferId
        val startedAtMs = System.currentTimeMillis()
        var lastEmitMs = 0L

        fun emitStaging(copied: Long, total: Long, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastEmitMs < 150L) return
            lastEmitMs = now
            val elapsedSec = ((now - startedAtMs).coerceAtLeast(1L)) / 1000.0
            val effTotal = maxOf(total, totalHint)
            val pct = if (effTotal > 0L) ((copied.toDouble() / effTotal.toDouble()) * 100.0).toInt().coerceIn(0, 100) else 0
            val keepAuto = (_sheetState.value as? ApkSheetSessionState.Staging)?.autoInstallWhenReady ?: autoInstall
            _sheetState.value = ApkSheetSessionState.Staging(node, node.name, copied, effTotal, pct, (copied / elapsedSec).toLong().coerceAtLeast(0L), keepAuto)
        }

        emitStaging(0L, totalHint, force = true)
        val registry = unifiedTransferRegistryProvider()
        val notif = notificationControllerProvider()
        val trackedEntity = registry?.ledger?.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = transferId,
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = fs.providerType.name,
            serverId = node.mountId,
            title = node.name,
            sourceUri = node.uriString,
            destParentUri = stagingDir.absolutePath,
            destDisplayName = sanitized,
            totalBytes = totalHint,
            isMoveDeleteSource = false
        )
        notif?.startSession(
            sessionId = transferId,
            kind = TransferOperationKind.DOWNLOAD,
            initialFileName = node.name,
            totalItems = 1,
            totalBytes = totalHint,
            batchId = transferId,
            sourceUri = node.uriString,
            destTarget = stagingDir.absolutePath,
            onCancel = { cancelActiveStaging() }
        )
        trackedEntity?.let { registry.ledger.markActive(it.transferId) }

        val partFile = File(stagingDir, ResumableTransferLedger.hiddenPartFileName(sanitized))
        val cleanupKey = partFile.absolutePath
        notif?.registerTempCleanup(transferId, cleanupKey) { runCatching { partFile.delete() } }
        try {
            val localTargetFs = LocalDirectFileSystem("apk_staging", "APK Staging", stagingDir)
            val bridgedNode = if (trackedEntity != null && registry != null) {
                ExplorerResumableTransferBridge.tryResumableSingleFileTransfer(
                    sourceFs = fs, sourceNode = node, targetFs = localTargetFs,
                    targetDirPath = stagingDir.absolutePath, targetName = sanitized,
                    isMove = false, overwrite = true, registry = registry,
                    trackedEntity = trackedEntity, isCancelled = { activeJob?.isCancelled == true },
                    notificationController = notif,
                    notificationSessionId = transferId,
                    onProgress = { copied, total ->
                        notif?.updateProgress(transferId, copied, maxOf(total, totalHint), node.name, 1, 1, false)
                        emitStaging(copied, total)
                    }
                )
            } else null

            val finalFile = if (bridgedNode != null) File(stagingDir, sanitized) else {
                val sink = FileChannelPartSink(partFile, stagingDir)
                var copied = 0L
                try {
                    fs.openInputStream(node.path).use { input ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            if (activeJob?.isCancelled == true) throw CancellationException("Cancelled")
                            val r = input.read(buf)
                            if (r < 0) break
                            if (r > 0) {
                                sink.write(buf, 0, r); copied += r
                                notif?.updateProgress(transferId, copied, totalHint, node.name, 1, 1, false)
                                emitStaging(copied, totalHint)
                            }
                        }
                    }
                    File(sink.commitAtomic(sanitized, node.sizeBytes.coerceAtLeast(0L)))
                } catch (t: Throwable) { sink.close(); throw t }
            }
            if (!finalFile.isFile || finalFile.length() <= 0L) throw IOException("Downloaded package file is empty.")
            // Byte-length + ZIP Central Directory (+ PackageManager parse for .apk) before exposing the file.
            TransferIntegrity.verifyOrDelete(finalFile, sanitized, node.sizeBytes.coerceAtLeast(0L), ::isReadableApkArchive)
            ApkStagingCachePolicy.recordStagedFile(stagingDir, finalFile, finalFile.length(), node.lastModifiedMs, sourceId)
            runCatching { ApkStagingCachePolicy.pruneSupersededCopies(stagingDir, finalFile) }
            trackedEntity?.let { registry?.ledger?.markCompleted(it.transferId, finalFile.length(), finalFile.absolutePath) }
            notif?.completeSession(transferId, finalFile.length(), succeededCount = 1, postSummary = false)
            return finalFile
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            trackedEntity?.let { registry?.ledger?.cancelAndDeletePartial(it.transferId) }
            notif?.cancelTransferSession(transferId)
            throw ce
        } catch (t: Throwable) {
            notif?.failSession(transferId, error = t); throw t
        } finally {
            notif?.unregisterTempCleanup(transferId, cleanupKey)
        }
    }

    private fun isReadableApkArchive(file: File): Boolean =
        appContext.packageManager.getPackageArchiveInfo(file.absolutePath, 0) != null

    private fun extractInstallableApkFiles(sourceFile: File, summary: ApkInspectionSummary, outDir: File): List<File> {
        if (!summary.containerKind.isSplitBundle) return listOf(sourceFile)
        val plan = summary.splitPlan ?: return emptyList()
        return buildList {
            ZipFile(sourceFile).use { zip ->
                plan.selectedApkEntries.forEachIndexed { idx, entryName ->
                    val e = zip.getEntry(entryName) ?: return@forEachIndexed
                    val safeName = entryName.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "split_$idx.apk" }
                    val dst = File(outDir, safeName)
                    zip.getInputStream(e).use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out, 128 * 1024) } }
                    add(dst)
                }
            }
        }
    }

    private suspend fun silentInstallViaRoot(
        apkFiles: List<File>,
        allowDowngrade: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        val root = rootProvider() ?: return@withContext Result.failure(IllegalStateException("Root unavailable."))
        if (apkFiles.isEmpty()) return@withContext Result.failure(IOException("No APK files to install."))
        runCatching {
            val totalSize = apkFiles.sumOf { it.length().coerceAtLeast(0L) }
            val downgradeFlag = if (allowDowngrade) "-d " else ""
            val createRes = root.daemon.execute("pm install-create -r $downgradeFlag-S $totalSize")
            val sessionId = Regex("\\[(\\d+)]").find(createRes.stdoutText)?.groupValues?.get(1)
                ?: throw IOException(createRes.stdoutText.ifBlank { createRes.stderr.ifBlank { "pm install-create failed" } })
            try {
                apkFiles.forEachIndexed { idx, file ->
                    val safeName = file.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val quotedPath = "'${file.absolutePath.replace("'", "'\\''")}'"
                    val writeRes = root.daemon.execute("pm install-write -S ${file.length()} $sessionId $safeName $quotedPath")
                    if (!writeRes.isSuccess) throw IOException(writeRes.stderr.ifBlank { writeRes.stdoutText.ifBlank { "pm install-write failed (#$idx)" } })
                }
                val commitRes = root.daemon.execute("pm install-commit $sessionId")
                if (!commitRes.isSuccess || !commitRes.stdoutText.contains("Success", ignoreCase = true)) {
                    throw IOException(commitRes.stdoutText.ifBlank { commitRes.stderr.ifBlank { "pm install-commit failed" } })
                }
                commitRes.stdoutText.trim()
            } catch (t: Throwable) {
                runCatching { root.daemon.execute("pm install-abandon $sessionId") }
                throw t
            }
        }
    }

    /** Shows [uiText] in the sheet banner and (optionally) as a notification; never swallows an install error. */
    private fun updateReadyError(uiText: UiText, notify: Boolean = true) {
        if (notify) ApkInstallAlerts.postFailure(appContext, uiText.asString(appContext))
        val ready = _sheetState.value as? ApkSheetSessionState.Ready ?: return
        _sheetState.value = ready.copy(installPhase = ApkInstallPhase.IDLE, stagingPercent = 0, installError = uiText)
    }

    private fun reportInstallError(uiText: UiText) = updateReadyError(uiText)

    private fun reportStagingError(node: ExplorerNode?, fileName: String, t: Throwable) {
        val message = UserFriendlyErrorMapper.map(t)
        ApkInstallAlerts.postFailure(appContext, message.asString(appContext))
        _sheetState.value = ApkSheetSessionState.Error(node, fileName, message)
    }

    private companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
