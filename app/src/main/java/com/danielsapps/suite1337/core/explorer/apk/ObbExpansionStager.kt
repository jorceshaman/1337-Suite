package com.danielsapps.suite1337.core.explorer.apk

import android.os.ParcelFileDescriptor
import com.danielsapps.suite1337.core.explorer.privileged.PosixShellEscape
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ObbStageReport(
    val stagedCount: Int,
    val failedCount: Int,
    val stagedPaths: List<String>,
    val usedMethod: String,
    val errorMessage: String? = null
)

/**
 * Stages OBB expansion files extracted from `.xapk` / `.apkm` bundles into `/Android/obb/<pkg>/`
 * using a safe 3-tier fallback:
 * 1. Direct local atomic write (`.1337part` -> final) when the directory is writable.
 * 2. Active Shizuku `UserService` pipe write (no root required on Android 11–17).
 * 3. Active Root (`su`) mkdir + stream write + `chmod 644` + best-effort `restorecon`.
 */
object ObbExpansionStager {

    private val SAFE_OBB_PATH_REGEX =
        Regex("^Android/obb/([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/([^/]+\\.obb)$", RegexOption.IGNORE_CASE)

    fun normalizeAndValidateObbEntry(entryName: String, packageNameHint: String? = null): String? {
        val norm = entryName.replace('\\', '/').trimStart('/')
        if (!ApkSplitBundlePlanner.isSafeZipEntryPath(norm)) return null
        val match = SAFE_OBB_PATH_REGEX.matchEntire(norm) ?: return null
        val entryPkg = match.groupValues[1]
        val fileName = match.groupValues[2]
        if (fileName.contains("..") || fileName.contains('\u0000')) return null
        val targetPkg = packageNameHint?.trim()?.takeIf { it.isNotEmpty() && it != "unknown.package" }
        if (targetPkg != null && !entryPkg.equals(targetPkg, ignoreCase = true)) {
            return null
        }
        return "Android/obb/$entryPkg/$fileName"
    }

    suspend fun stageObbsFromZip(
        zip: ZipFile,
        obbEntryNames: List<String>,
        packageNameHint: String?,
        externalStorageRoot: File?,
        shizukuProvider: () -> ShizukuPrivilegeManager?,
        rootProvider: () -> RootPrivilegeManager?
    ): ObbStageReport = withContext(Dispatchers.IO) {
        if (obbEntryNames.isEmpty()) {
            return@withContext ObbStageReport(0, 0, emptyList(), "none")
        }
        val rootPath = externalStorageRoot?.absolutePath?.trimEnd('/') ?: "/storage/emulated/0"
        val stagedPaths = mutableListOf<String>()
        var failedCount = 0
        var lastError: String? = null
        val methods = LinkedHashSet<String>()

        for (rawEntryName in obbEntryNames) {
            val safeRel = normalizeAndValidateObbEntry(rawEntryName, packageNameHint)
            if (safeRel == null) {
                failedCount++
                lastError = "Skipped unsafe OBB path: $rawEntryName"
                continue
            }
            val zipEntry = zip.getEntry(rawEntryName)
            if (zipEntry == null || zipEntry.isDirectory) {
                failedCount++
                lastError = "Missing OBB entry: $rawEntryName"
                continue
            }
            val destAbsPath = "$rootPath/$safeRel"
            val directAttempt = runCatching {
                writeDirectAtomic(zip, rawEntryName, File(destAbsPath), zipEntry.size)
            }
            if (directAttempt.isSuccess) {
                stagedPaths += destAbsPath
                methods += "direct"
                continue
            }
            val shizuku = shizukuProvider()?.takeIf { it.isActivelyAuthorized }
            if (shizuku != null) {
                val shizukuAttempt = runCatching {
                    writeViaShizuku(zip, rawEntryName, destAbsPath, shizuku)
                }
                if (shizukuAttempt.isSuccess) {
                    stagedPaths += destAbsPath
                    methods += "shizuku"
                    continue
                }
                lastError = shizukuAttempt.exceptionOrNull()?.message
            }
            val root = rootProvider()?.takeIf { it.status.value == RootStatus.GRANTED }
            if (root != null) {
                val rootAttempt = runCatching {
                    writeViaRoot(zip, rawEntryName, destAbsPath, root)
                }
                if (rootAttempt.isSuccess) {
                    stagedPaths += destAbsPath
                    methods += "root"
                    continue
                }
                lastError = rootAttempt.exceptionOrNull()?.message
            } else if (lastError == null) {
                lastError = directAttempt.exceptionOrNull()?.message ?: "OBB directory is not writable."
            }
            failedCount++
        }

        ObbStageReport(
            stagedCount = stagedPaths.size,
            failedCount = failedCount,
            stagedPaths = stagedPaths,
            usedMethod = methods.joinToString("+").ifBlank { "none" },
            errorMessage = lastError
        )
    }

    private fun writeDirectAtomic(
        zip: ZipFile,
        entryName: String,
        destFile: File,
        expectedSize: Long
    ) {
        val parent = destFile.parentFile ?: throw IOException("Missing OBB parent directory.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Cannot create ${parent.absolutePath}")
        }
        val partFile = File(parent, ".${destFile.name}.1337part")
        var copied = 0L
        try {
            val entry = zip.getEntry(entryName) ?: throw IOException("Missing zip entry: $entryName")
            zip.getInputStream(entry).use { inp ->
                FileOutputStream(partFile).use { out ->
                    val buf = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val r = inp.read(buf)
                        if (r < 0) break
                        if (r > 0) {
                            out.write(buf, 0, r)
                            copied += r
                        }
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            if (expectedSize > 0L && copied != expectedSize) {
                throw IOException("OBB byte count mismatch: expected $expectedSize, wrote $copied")
            }
            if (destFile.exists() && !destFile.delete()) {
                throw IOException("Cannot replace existing OBB: ${destFile.name}")
            }
            if (!partFile.renameTo(destFile)) {
                throw IOException("Failed to finalize OBB: ${destFile.name}")
            }
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            throw t
        }
    }

    private suspend fun writeViaShizuku(
        zip: ZipFile,
        entryName: String,
        destAbsPath: String,
        shizuku: ShizukuPrivilegeManager
    ) {
        val parentPath = destAbsPath.substringBeforeLast('/')
        val pkgDirName = parentPath.substringAfterLast('/')
        val obbParent = parentPath.substringBeforeLast('/')
        runCatching { shizuku.createDirectory(obbParent, pkgDirName) }
        val entry = zip.getEntry(entryName) ?: throw IOException("Missing zip entry: $entryName")
        val pfd = shizuku.openWriteFd(destAbsPath, append = false)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            zip.getInputStream(entry).use { inp ->
                inp.copyTo(out, COPY_BUFFER_BYTES)
            }
            out.flush()
        }
    }

    private suspend fun writeViaRoot(
        zip: ZipFile,
        entryName: String,
        destAbsPath: String,
        root: RootPrivilegeManager
    ) {
        val parentPath = destAbsPath.substringBeforeLast('/')
        val qParent = PosixShellEscape.quote(parentPath)
        val qDest = PosixShellEscape.quote(destAbsPath)
        val mkRes = root.daemon.execute("mkdir -p -- $qParent")
        if (!mkRes.isSuccess) {
            throw IOException(mkRes.stderr.ifBlank { "Root mkdir failed for $parentPath" })
        }
        val entry = zip.getEntry(entryName) ?: throw IOException("Missing zip entry: $entryName")
        root.daemon.openWriteStream(destAbsPath, append = false).use { out ->
            zip.getInputStream(entry).use { inp ->
                inp.copyTo(out, COPY_BUFFER_BYTES)
            }
            out.flush()
        }
        root.daemon.execute("chmod 644 -- $qDest")
        runCatching { root.daemon.execute("restorecon -- $qDest 2>/dev/null || true") }
    }

    private const val COPY_BUFFER_BYTES = 256 * 1024
}
