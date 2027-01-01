package com.danielsapps.suite1337.core.explorer.apk

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Environment
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Streams 100% of a verified `.apk` / split bundle (`.apks`/`.xapk`/`.apkm`) into a
 * `PackageInstaller.Session` (`MODE_FULL_INSTALL`, `setAppPackageName`, `setSize`) and `fsync`s every
 * split BEFORE `commit(...)`, so Android's system server owns the complete package in `/data/app/`
 * independently of this process' lifecycle (required for self-updates where the process is killed).
 */
class ApkSessionInstaller(
    context: Context,
    private val shizukuProvider: () -> ShizukuPrivilegeManager? = { null },
    private val rootProvider: () -> RootPrivilegeManager? = { null }
) {
    private val appContext = context.applicationContext

    private class Payload(val name: String, val sizeBytes: Long, val open: () -> InputStream)

    /**
     * @param onWriteProgress `0..100` while bytes are streamed into the session (throttled to 150 ms).
     * @param beforeCommit invoked after every byte is written + fsynced and right before `commit(...)`
     *   (persists the self-update restart marker and flips the UI to "Verifying & launching...").
     */
    suspend fun install(
        request: PendingApkInstallRequest,
        onWriteProgress: (percent: Int) -> Unit,
        beforeCommit: () -> Unit
    ) {
        val installer = appContext.packageManager.packageInstaller
        var session: PackageInstaller.Session? = null
        var committed = false
        var zip: ZipFile? = null
        try {
            val payloads: List<Payload>
            if (!request.summary.containerKind.isSplitBundle) {
                payloads = listOf(Payload("base.apk", request.localFile.length()) { request.localFile.inputStream() })
            } else {
                val zipFile = ZipFile(request.localFile).also { zip = it }
                val plan = request.summary.splitPlan ?: throw IOException("No split APK plan available.")
                if (plan.selectedApkEntries.isEmpty()) throw IOException("Bundle contains no installable APK entries.")
                val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
                if (plan.obbEntryNames.isNotEmpty()) {
                    ObbExpansionStager.stageObbsFromZip(
                        zip = zipFile,
                        obbEntryNames = plan.obbEntryNames,
                        packageNameHint = request.summary.packageName,
                        externalStorageRoot = extRoot,
                        shizukuProvider = shizukuProvider,
                        rootProvider = rootProvider
                    )
                }
                payloads = plan.selectedApkEntries.mapIndexedNotNull { idx, entryName ->
                    val entry = zipFile.getEntry(entryName) ?: return@mapIndexedNotNull null
                    val splitName = entryName.substringAfterLast('/')
                        .replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "split_$idx.apk" }
                    Payload(splitName, entry.size) { zipFile.getInputStream(entry) }
                }
                if (payloads.isEmpty()) throw IOException("Bundle contains no readable APK entries.")
            }
            val knownTotal = payloads.sumOf { it.sizeBytes.coerceAtLeast(0L) }

            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val archivePackageName = request.summary.packageName
            if (archivePackageName.isNotBlank() && archivePackageName != "unknown.package") {
                params.setAppPackageName(archivePackageName)
            }
            if (knownTotal > 0L) params.setSize(knownTotal)
            params.setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Lets an installer-of-record update proceed without an extra prompt; otherwise Android
            // still delivers STATUS_PENDING_USER_ACTION which the receiver launches.
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)

            val sessionId = installer.createSession(params)
            val opened = installer.openSession(sessionId).also { session = it }

            var written = 0L
            var lastEmitMs = 0L
            onWriteProgress(0)
            for (payload in payloads) {
                opened.openWrite(payload.name, 0L, payload.sizeBytes.takeIf { it > 0L } ?: -1L).use { out ->
                    payload.open().use { input ->
                        written = copyWithProgress(input, out, written, knownTotal) { pct ->
                            val now = System.currentTimeMillis()
                            if (pct >= 100 || now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                                lastEmitMs = now
                                onWriteProgress(pct)
                            }
                        }
                    }
                    out.flush()
                    opened.fsync(out)
                }
            }
            onWriteProgress(100)
            currentCoroutineContext().ensureActive()

            beforeCommit()
            val statusIntent = Intent(appContext, ApkInstallStatusReceiver::class.java)
                .setPackage(appContext.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val sender = PendingIntent.getBroadcast(appContext, sessionId, statusIntent, flags).intentSender
            opened.commit(sender)
            committed = true
        } finally {
            if (!committed) runCatching { session?.abandon() }
            runCatching { session?.close() }
            runCatching { zip?.close() }
        }
    }

    private suspend fun copyWithProgress(
        input: InputStream,
        out: OutputStream,
        alreadyWritten: Long,
        totalBytes: Long,
        onPercent: (Int) -> Unit
    ): Long {
        val buf = ByteArray(COPY_BUFFER_BYTES)
        var written = alreadyWritten
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            out.write(buf, 0, n)
            written += n
            if (totalBytes > 0L) onPercent(((written * 100L) / totalBytes).toInt().coerceIn(0, 100))
        }
        return written
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 256 * 1024
        const val PROGRESS_THROTTLE_MS = 150L
    }
}
