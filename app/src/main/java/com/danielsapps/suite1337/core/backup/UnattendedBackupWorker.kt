package com.danielsapps.suite1337.core.backup

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.VideoEditorApplication
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Scheduled `WorkManager` worker producing unattended `.1337backup` v2 archives encrypted strictly
 * to the on-device hybrid `X25519 + ML-KEM-768` public key (zero private keys or passphrases
 * stored on device).
 */
class UnattendedBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.failure()
        val container = app.container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val publicKey = HybridPqPublicKey.decodeFromBase64(settings.unattendedPqPublicKeyBase64)
            ?: return Result.success()

        return runCatching {
            val archiveBytes = container.suiteBackupManager.exportUnattendedBackupBytes(
                publicKey = publicKey,
                includeServerCredentials = settings.unattendedAutoBackupIncludeCredentials
            )
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "${BACKUP_PREFIX}${stamp}.1337backup"
            val treeUriStr = settings.unattendedAutoBackupTreeUri.trim()

            val written = if (treeUriStr.isNotEmpty()) {
                writeToSafTree(applicationContext, Uri.parse(treeUriStr), fileName, archiveBytes)
            } else {
                false
            }
            if (!written) {
                writeToAppFallbackDir(applicationContext, fileName, archiveBytes)
            }
            container.appSettingsPreferences.setUnattendedAutoBackupLastRunAtMs(System.currentTimeMillis())
            Result.success()
        }.getOrElse {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    private fun writeToSafTree(
        context: Context,
        treeUri: Uri,
        fileName: String,
        bytes: ByteArray
    ): Boolean {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        if (!tree.canWrite()) return false
        val target = tree.createFile("application/octet-stream", fileName) ?: return false
        context.contentResolver.openOutputStream(target.uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: return false
        val backups = tree.listFiles()
            .filter { it.isFile && (it.name?.startsWith(BACKUP_PREFIX) == true) }
            .sortedByDescending { it.lastModified() }
        backups.drop(MAX_RETAINED_AUTO_BACKUPS).forEach { old ->
            runCatching { old.delete() }
        }
        return true
    }

    private fun writeToAppFallbackDir(
        context: Context,
        fileName: String,
        bytes: ByteArray
    ) {
        val root = context.getExternalFilesDir("backups") ?: File(context.filesDir, "backups")
        if (!root.exists()) root.mkdirs()
        val dest = File(root, fileName)
        dest.writeBytes(bytes)
        val existing = root.listFiles { f -> f.isFile && f.name.startsWith(BACKUP_PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        existing.drop(MAX_RETAINED_AUTO_BACKUPS).forEach { old ->
            runCatching { old.delete() }
        }
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK = "suite1337_unattended_pq_backup"
        const val UNIQUE_ONETIME_WORK = "suite1337_unattended_pq_backup_now"
        private const val BACKUP_PREFIX = "1337_suite_autobackup_"
        private const val MAX_RETAINED_AUTO_BACKUPS = 7

        fun scheduleOrCancel(context: Context, intervalHours: Int) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (intervalHours <= 0) {
                wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
                return
            }
            val safeHours = intervalHours.coerceAtLeast(12).toLong()
            val req = PeriodicWorkRequestBuilder<UnattendedBackupWorker>(safeHours, TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                req
            )
        }

        fun enqueueOneTimeNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<UnattendedBackupWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_ONETIME_WORK,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }
}
