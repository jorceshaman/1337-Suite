package com.danielsapps.suite1337.core.system.appbackup

import android.content.Context
import android.os.Environment
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppInventoryRepository
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BackupBatchSummary(
    val succeededCount: Int,
    val failedCount: Int,
    val prunedCount: Int,
    val errors: List<String> = emptyList()
)

/**
 * Orchestrates single, batch, incremental-delta, and auto-update backups of installed apps
 * (`.apk` byte-identical copy, `.apks` `STORED` split bundle, optional `.xapk` OBB expansion,
 * optional `/Android/media`+`/Android/data` sidecar, and optional Root `/data/data/<pkg>`
 * `.tar.zst`/`.1337enc` sidecar), publishing live progress to [UnifiedEditConversionRegistry]
 * (**Tab 2**) and [EditConversionNotificationController] (`500 ms` throttled).
 */
class AppBackupCoordinator(
    context: Context,
    private val inventoryRepository: InstalledAppInventoryRepository,
    private val destinationWriter: AppBackupDestinationWriter,
    private val catalogScanner: ApkBackupCatalogScanner,
    private val settingsPreferences: AppSettingsPreferences,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val notificationController: EditConversionNotificationController,
    private val shizukuProvider: () -> ShizukuPrivilegeManager?,
    private val isShizukuInitialized: () -> Boolean,
    private val rootProvider: () -> RootPrivilegeManager?,
    private val isRootInitialized: () -> Boolean
) {
    private val appContext = context.applicationContext

    private val stagingRootDir: File
        get() = File(appContext.externalCacheDir ?: appContext.cacheDir, "apk_backup_staging")
            .apply { if (!exists()) mkdirs() }

    suspend fun backUpPackages(
        packageNames: List<String>,
        optionsOverride: AppBackupOptions? = null,
        jobLabel: String = "App Backup"
    ): BackupBatchSummary = withContext(Dispatchers.IO) {
        if (packageNames.isEmpty()) return@withContext BackupBatchSummary(0, 0, 0)
        val settings = settingsPreferences.awaitLoadedSettings()
        val options = optionsOverride ?: AppBackupOptions(
            includeObb = settings.apkBackupIncludeObb,
            includeExternalData = settings.apkBackupIncludeExternalData,
            includeRootData = settings.apkBackupIncludeRootData && settings.explorerEnableRoot,
            folderLayout = settings.apkBackupFolderLayout,
            versionsToKeep = settings.apkBackupVersionsToKeep,
            targetMountId = settings.apkBackupMountId,
            targetFolderPath = settings.apkBackupFolderPath
        )

        val jobId = "apk_backup_${UUID.randomUUID().toString().take(8)}"
        val cancelled = AtomicBoolean(false)
        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.APP_BACKUP_RESTORE,
                rootLabel = jobLabel,
                activePath = packageNames.first(),
                state = EditConversionJobState.RUNNING,
                percent = 0,
                unitsDone = 0,
                unitsTotal = packageNames.size
            ),
            object : EditConversionJobActions {
                override fun pause() = Unit
                override fun resume() = Unit
                override fun cancel() { cancelled.set(true) }
                override fun retry() = Unit
            }
        )
        notificationController.startOrAdoptSession(jobId, jobLabel, onCancel = { cancelled.set(true) })

        var succeeded = 0
        var failed = 0
        var pruned = 0
        val errors = mutableListOf<String>()

        try {
            packageNames.forEachIndexed { idx, pkg ->
                if (cancelled.get()) return@forEachIndexed
                val pct = ((idx * 100) / packageNames.size).coerceIn(0, 99)
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.APP_BACKUP_RESTORE,
                        rootLabel = jobLabel,
                        activePath = pkg,
                        state = EditConversionJobState.RUNNING,
                        percent = pct,
                        unitsDone = idx,
                        unitsTotal = packageNames.size
                    )
                )
                notificationController.recordAndNotify(jobId, pct, pkg, isForeground = false)
                runCatching {
                    val record = inventoryRepository.getInstalledApp(pkg, settings.apkBackupStarredPackages)
                        ?: throw IOException("Package not installed: $pkg")
                    val res = backUpSingleRecord(record, options, settings.explorerEnableRoot)
                    pruned += res.prunedCount
                    succeeded++
                }.onFailure { err ->
                    failed++
                    errors += "$pkg: ${err.message ?: err.javaClass.simpleName}"
                }
            }
            val finalState = when {
                cancelled.get() -> EditConversionJobState.CANCELLED
                failed > 0 && succeeded == 0 -> EditConversionJobState.FAILED
                else -> EditConversionJobState.COMPLETED
            }
            editConversionRegistry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.APP_BACKUP_RESTORE,
                    rootLabel = jobLabel,
                    activePath = errors.firstOrNull().orEmpty(),
                    state = finalState,
                    percent = if (finalState == EditConversionJobState.COMPLETED) 100 else (succeeded * 100 / packageNames.size),
                    unitsDone = succeeded,
                    unitsTotal = packageNames.size,
                    failedItems = failed,
                    errorDetail = errors.firstOrNull()
                )
            )
            BackupBatchSummary(succeeded, failed, pruned, errors)
        } finally {
            notificationController.endSession(jobId)
        }
    }

    suspend fun backUpIncrementalChangedOrMissing(
        includeSystemApps: Boolean = false
    ): BackupBatchSummary = withContext(Dispatchers.IO) {
        val settings = settingsPreferences.awaitLoadedSettings()
        val installed = inventoryRepository.loadInstalledApps(settings.apkBackupStarredPackages)
        val catalog = catalogScanner.scanCatalog(
            mountId = settings.apkBackupMountId,
            rootFolderPath = settings.apkBackupFolderPath,
            installedApps = installed
        ).associateBy { it.packageName.lowercase() }
        val delta = ApkIncrementalDeltaPlanner.selectPackagesNeedingBackup(installed, catalog, includeSystemApps)
        if (delta.isEmpty()) return@withContext BackupBatchSummary(0, 0, 0)
        backUpPackages(delta.map { it.packageName }, jobLabel = "Incremental Backup (${delta.size})")
    }

    private suspend fun backUpSingleRecord(
        record: InstalledAppRecord,
        options: AppBackupOptions,
        rootExplorerEnabled: Boolean
    ): BackupWriteResult {
        val workDir = File(stagingRootDir, "job_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val baseFile = File(record.baseApkPath)
            if (!baseFile.isFile) throw IOException("Base APK unreadable for ${record.packageName}")
            val splitFiles = record.splitApkPaths.map { File(it) }.filter { it.isFile }
            val obbEntries = if (options.includeObb) collectObbEntries(record.packageName) else emptyList()
            val audit = inventoryRepository.auditPackageNativeLibs(record)

            val ext = when {
                obbEntries.isNotEmpty() -> "xapk"
                splitFiles.isNotEmpty() -> "apks"
                else -> "apk"
            }
            val fileName = ApkBackupNaming.buildArchiveFileName(
                appLabel = record.appLabel,
                versionName = record.versionName,
                versionCode = record.versionCode,
                extension = ext
            )
            val stagedArchive = File(workDir, fileName)
            val meta = ApkBackupSidecarMetadata(
                packageName = record.packageName,
                appLabel = record.appLabel,
                versionName = record.versionName,
                versionCode = record.versionCode,
                minSdkVersion = record.minSdkVersion,
                targetSdkVersion = record.targetSdkVersion,
                splitEntries = splitFiles.map { it.name },
                obbEntries = obbEntries.map { it.relativeZipPath },
                certSha256s = record.certSha256s.toList(),
                abis = audit.detectedAbis,
                pageAlignment16KbStatus = (audit.pageAlignmentStatus ?: NativePageAlignmentStatus.PURE_KOTLIN_JAVA).name,
                installerPackageName = record.installerPackageName,
                isSystemApp = record.isSystemApp,
                createdAtMs = System.currentTimeMillis(),
                containerExtension = ext,
                archiveFileName = fileName,
                rootDataUid = record.uid
            )

            val packaged = if (ext == "apk") {
                ApkBackupPackager.packageStandaloneApk(baseFile, stagedArchive)
            } else {
                ApkBackupPackager.packageSplitBundle(
                    baseApkFile = baseFile,
                    splitApkFiles = splitFiles,
                    obbEntries = obbEntries,
                    iconPngBytes = inventoryRepository.encodeAppIconPng(record.packageName),
                    meta = meta,
                    outputFile = stagedArchive
                )
            }

            val extDataFile = if (options.includeExternalData) {
                stageExternalDataSidecar(record.packageName, fileName, workDir)
            } else null

            val rootDataFile = if (options.includeRootData && rootExplorerEnabled &&
                isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED
            ) {
                stageRootDataSidecar(record.packageName, fileName, workDir, options.encryptRootDataPassphrase)
            } else null

            return destinationWriter.commitPackagedBackup(
                options = options,
                meta = meta.copy(
                    rootDataEncrypted = rootDataFile?.name?.endsWith(".1337enc") == true
                ),
                stagedArchiveFile = packaged.outputFile,
                hashResult = packaged.hashResult,
                extDataSidecarFile = extDataFile,
                rootDataSidecarFile = rootDataFile
            )
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun collectObbEntries(packageName: String): List<ObbSourceEntry> {
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return emptyList()
        val obbDir = File(extRoot, "Android/obb/$packageName")
        val directFiles = runCatching {
            obbDir.listFiles { f -> f.isFile && f.name.endsWith(".obb", ignoreCase = true) }
        }.getOrNull().orEmpty()
        return directFiles.map { f ->
            ObbSourceEntry(
                relativeZipPath = "Android/obb/$packageName/${f.name}",
                sizeBytes = f.length(),
                openStream = { f.inputStream() }
            )
        }
    }

    private suspend fun stageExternalDataSidecar(
        packageName: String,
        archiveFileName: String,
        workDir: File
    ): File? = runCatching {
        val extRoot = Environment.getExternalStorageDirectory()
        val stageDir = File(workDir, "extdata").apply { mkdirs() }
        var copiedAny = false
        for (sub in listOf("Android/media/$packageName", "Android/data/$packageName")) {
            val src = File(extRoot, sub)
            val dest = File(stageDir, sub)
            if (src.isDirectory && src.canRead()) {
                src.copyRecursively(dest, overwrite = true)
                copiedAny = true
            } else if (isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED) {
                val root = rootProvider() ?: continue
                val qSrc = PosixShellEscape.quote(src.absolutePath)
                val qDstParent = PosixShellEscape.quote(dest.parentFile?.absolutePath ?: stageDir.absolutePath)
                val exists = root.daemon.execute("[ -d $qSrc ]").isSuccess
                if (exists) {
                    root.daemon.execute("mkdir -p -- $qDstParent && cp -a -- $qSrc $qDstParent/")
                    copiedAny = true
                }
            }
        }
        if (!copiedAny) return@runCatching null
        val outFile = File(workDir, "${archiveFileName.substringBeforeLast('.')}.extdata.tar.zst")
        ApkBackupPackager.packageDirectoryToTarZst(stageDir, outFile)
        outFile
    }.getOrNull()

    private suspend fun stageRootDataSidecar(
        packageName: String,
        archiveFileName: String,
        workDir: File,
        encryptPassphrase: CharArray?
    ): File? = runCatching {
        val root = rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED } ?: return@runCatching null
        val srcPath = "/data/data/$packageName"
        val tarPath = File(workDir, "root_raw.tar")
        val qSrc = PosixShellEscape.quote(srcPath)
        val qTar = PosixShellEscape.quote(tarPath.absolutePath)
        val res = root.daemon.execute("tar -cf $qTar -C /data/data -- ${PosixShellEscape.quote(packageName)}")
        if (!res.isSuccess || !tarPath.isFile) return@runCatching null
        val tempDir = File(workDir, "root_wrap").apply { mkdirs() }
        tarPath.copyTo(File(tempDir, "data.tar"), overwrite = true)
        val baseStem = archiveFileName.substringBeforeLast('.')
        val zstFile = File(workDir, "$baseStem.rootdata.tar.zst")
        ApkBackupPackager.packageDirectoryToTarZst(tempDir, zstFile)
        runCatching { tarPath.delete() }
        if (encryptPassphrase != null && encryptPassphrase.isNotEmpty()) {
            val encFile = File(workDir, "$baseStem.rootdata.tar.zst.1337enc")
            ApkBackupPackager.encryptFile1337Enc(zstFile, encFile, encryptPassphrase)
            runCatching { zstFile.delete() }
            encFile
        } else {
            zstFile
        }
    }.getOrNull()
}
