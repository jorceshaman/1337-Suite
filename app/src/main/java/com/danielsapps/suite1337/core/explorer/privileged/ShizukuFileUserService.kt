package com.danielsapps.suite1337.core.explorer.privileged

import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.annotation.Keep
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Binder UserService executing inside Shizuku's ADB/shell process (`UID 2000` or `0`),
 * granting scoped access to `/Android/data` and `/Android/obb` on Android 11–16 without root.
 */
@Keep
class ShizukuFileUserService : IShizukuFileService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Os.getuid()

    override fun listDirectoryPipe(path: String?, includeHidden: Boolean): ParcelFileDescriptor {
        val targetPath = ExplorerPathUtils.normalizePath(path ?: "/")
        val dir = File(targetPath)
        if (!dir.exists() || !dir.isDirectory) {
            throw IllegalStateException("Directory not found: $targetPath")
        }
        val children = dir.listFiles()
            ?: throw IllegalStateException("Permission denied listing $targetPath")

        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        thread(name = "ShizukuPipeList", isDaemon = true) {
            try {
                BufferedWriter(
                    OutputStreamWriter(ParcelFileDescriptor.AutoCloseOutputStream(writeEnd), StandardCharsets.UTF_8)
                ).use { writer ->
                    for (child in children) {
                        if (!includeHidden && child.name.startsWith(".")) continue
                        val json = buildEntryJson(child) ?: continue
                        writer.write(json.toString())
                        writer.newLine()
                    }
                    writer.flush()
                }
            } catch (_: Throwable) {
                runCatching { writeEnd.close() }
            }
        }
        return readEnd
    }

    override fun statJson(path: String?): String? {
        val targetPath = ExplorerPathUtils.normalizePath(path ?: return null)
        val file = File(targetPath)
        return buildEntryJson(file)?.toString()
    }

    override fun inspectPosixJson(path: String?): String? {
        val targetPath = ExplorerPathUtils.normalizePath(path ?: return null)
        val file = File(targetPath)
        val st = runCatching { Os.lstat(file.absolutePath) }.getOrNull() ?: return null
        val kind = kindFromStat(st)
        val symlinkTarget = if (kind == ExplorerNodeKind.SYMLINK) {
            runCatching { Os.readlink(file.absolutePath) }.getOrNull()
        } else {
            null
        }
        return JSONObject().apply {
            put("path", ExplorerPathUtils.normalizePath(file.absolutePath))
            put("kind", kind.name)
            put("mode", st.st_mode)
            put("uid", st.st_uid)
            put("gid", st.st_gid)
            put("owner", AndroidUidResolver.resolveName(st.st_uid))
            put("group", AndroidUidResolver.resolveName(st.st_gid))
            symlinkTarget?.let { put("symlinkTarget", it) }
        }.toString()
    }

    override fun openReadFd(path: String?): ParcelFileDescriptor {
        val targetPath = ExplorerPathUtils.normalizePath(path ?: throw IllegalArgumentException("Missing path"))
        val file = File(targetPath)
        if (!file.exists() || file.isDirectory) {
            throw IllegalStateException("File not found for reading: $targetPath")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openWriteFd(path: String?, append: Boolean): ParcelFileDescriptor {
        val targetPath = ExplorerPathUtils.normalizePath(path ?: throw IllegalArgumentException("Missing path"))
        val file = File(targetPath)
        file.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val mode = ParcelFileDescriptor.MODE_CREATE or
            ParcelFileDescriptor.MODE_WRITE_ONLY or
            if (append) ParcelFileDescriptor.MODE_APPEND else ParcelFileDescriptor.MODE_TRUNCATE
        return ParcelFileDescriptor.open(file, mode)
    }

    override fun createDirectoryJson(parentPath: String?, name: String?): String {
        val cleanParent = ExplorerPathUtils.normalizePath(parentPath ?: throw IllegalArgumentException("Missing parent"))
        val cleanName = ExplorerPathUtils.validateSingleName(name ?: throw IllegalArgumentException("Missing name"))
        val target = File(cleanParent, cleanName)
        if (!target.exists() && !target.mkdir()) {
            throw IllegalStateException("Failed to create folder $cleanName under $cleanParent")
        }
        return buildEntryJson(target)?.toString()
            ?: throw IllegalStateException("Failed to stat created folder ${target.absolutePath}")
    }

    override fun renameJson(path: String?, newName: String?): String {
        val cleanPath = ExplorerPathUtils.normalizePath(path ?: throw IllegalArgumentException("Missing path"))
        val cleanName = ExplorerPathUtils.validateSingleName(newName ?: throw IllegalArgumentException("Missing newName"))
        val src = File(cleanPath)
        if (!src.exists()) {
            throw IllegalStateException("Source does not exist: $cleanPath")
        }
        val parent = src.parentFile ?: throw IllegalStateException("Cannot rename root directory")
        val dst = File(parent, cleanName)
        if (src.name == cleanName) {
            return buildEntryJson(src)?.toString() ?: throw IllegalStateException("Stat failed")
        }
        val caseOnly = src.name.equals(cleanName, ignoreCase = true)
        if (!caseOnly && dst.exists()) {
            throw IllegalStateException("Target already exists: $cleanName")
        }
        val ok = if (caseOnly) {
            val tmp = File(parent, ".ren_shiz_${UUID.randomUUID().toString().take(8)}_$cleanName")
            src.renameTo(tmp) && tmp.renameTo(dst)
        } else {
            src.renameTo(dst)
        }
        if (!ok) {
            throw IllegalStateException("Failed to rename ${src.name} to $cleanName")
        }
        return buildEntryJson(dst)?.toString()
            ?: throw IllegalStateException("Renamed target missing: ${dst.absolutePath}")
    }

    override fun deletePath(path: String?, recursive: Boolean): Boolean {
        val cleanPath = ExplorerPathUtils.normalizePath(path ?: return false)
        val target = File(cleanPath)
        val st = runCatching { Os.lstat(target.absolutePath) }.getOrNull() ?: return false
        val kind = kindFromStat(st)
        if (kind == ExplorerNodeKind.DIRECTORY) {
            val children = target.listFiles().orEmpty()
            if (!recursive && children.isNotEmpty()) return false
            for (child in children) {
                deleteTree(child)
            }
        }
        return target.delete()
    }

    override fun chmodPath(path: String?, octalMode: Int, recursive: Boolean): Boolean {
        val cleanPath = ExplorerPathUtils.normalizePath(path ?: return false)
        val target = File(cleanPath)
        val modeBits = octalMode and 0xFFF
        if (!recursive) {
            Os.chmod(target.absolutePath, modeBits)
            return true
        }
        chmodRecursive(target, modeBits)
        return true
    }

    override fun getStatFs(path: String?): LongArray? {
        val target = ExplorerPathUtils.normalizePath(path ?: return null)
        return runCatching {
            val statFs = StatFs(target)
            val total = statFs.totalBytes
            val avail = statFs.availableBytes
            if (total > 0L) longArrayOf(total, avail) else null
        }.getOrNull()
    }

    override fun installPackageSessionFromFds(
        apkFds: Array<ParcelFileDescriptor>?,
        apkSizes: LongArray?,
        splitNames: Array<String>?
    ): String = installPackageSessionFromFdsWithFlags(apkFds, apkSizes, splitNames, allowDowngrade = false)

    override fun installPackageSessionFromFdsWithFlags(
        apkFds: Array<ParcelFileDescriptor>?,
        apkSizes: LongArray?,
        splitNames: Array<String>?,
        allowDowngrade: Boolean
    ): String {
        val fds = apkFds ?: return JSONObject().put("ok", false).put("error", "No APK descriptors provided.").toString()
        val sizes = apkSizes ?: return JSONObject().put("ok", false).put("error", "Missing APK sizes.").toString()
        val names = splitNames ?: return JSONObject().put("ok", false).put("error", "Missing split names.").toString()
        var sessionId: String? = null
        try {
            if (fds.isEmpty() || fds.size != sizes.size || fds.size != names.size) {
                return JSONObject().put("ok", false).put("error", "Mismatched APK descriptor counts.").toString()
            }
            val totalBytes = sizes.sum().coerceAtLeast(1L)
            val createArgs = if (allowDowngrade) {
                arrayOf("pm", "install-create", "-r", "-d", "-S", totalBytes.toString())
            } else {
                arrayOf("pm", "install-create", "-r", "-S", totalBytes.toString())
            }
            val createProc = ProcessBuilder(*createArgs)
                .redirectErrorStream(true)
                .start()
            val createOut = createProc.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val createExit = createProc.waitFor()
            val match = Regex("\\[(\\d+)]").find(createOut)
            sessionId = match?.groupValues?.get(1)
            if (createExit != 0 || sessionId == null) {
                return JSONObject().put("ok", false).put("error", createOut.trim().ifBlank { "pm install-create failed ($createExit)" }).toString()
            }
            for (i in fds.indices) {
                val safeSplit = names[i].replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "split_$i.apk" }
                val writeProc = ProcessBuilder("pm", "install-write", "-S", sizes[i].toString(), sessionId, safeSplit, "-")
                    .redirectErrorStream(true)
                    .start()
                ParcelFileDescriptor.AutoCloseInputStream(fds[i]).use { input ->
                    writeProc.outputStream.use { out ->
                        input.copyTo(out, 64 * 1024)
                        out.flush()
                    }
                }
                val writeOut = writeProc.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                val writeExit = writeProc.waitFor()
                if (writeExit != 0) {
                    runCatching { ProcessBuilder("pm", "install-abandon", sessionId).start().waitFor() }
                    return JSONObject().put("ok", false).put("error", writeOut.trim().ifBlank { "pm install-write failed ($writeExit)" }).toString()
                }
            }
            val commitProc = ProcessBuilder("pm", "install-commit", sessionId)
                .redirectErrorStream(true)
                .start()
            val commitOut = commitProc.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val commitExit = commitProc.waitFor()
            return if (commitExit == 0 && commitOut.contains("Success", ignoreCase = true)) {
                JSONObject().put("ok", true).put("output", commitOut.trim()).toString()
            } else {
                JSONObject().put("ok", false).put("error", commitOut.trim().ifBlank { "pm install-commit failed ($commitExit)" }).toString()
            }
        } catch (t: Throwable) {
            if (sessionId != null) {
                runCatching { ProcessBuilder("pm", "install-abandon", sessionId).start().waitFor() }
            }
            return JSONObject().put("ok", false).put("error", t.message ?: t.javaClass.simpleName).toString()
        } finally {
            fds.forEach { fd -> runCatching { fd.close() } }
        }
    }

    override fun runPackageCommand(action: String?, packageName: String?): String {
        val pkg = packageName?.trim().orEmpty()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) {
            return JSONObject().put("ok", false).put("error", "Invalid package name.").toString()
        }
        val argv = when (action?.trim()?.lowercase()) {
            "uninstall" -> listOf("pm", "uninstall", "--user", "0", pkg)
            "disable-user" -> listOf("pm", "disable-user", "--user", "0", pkg)
            "enable" -> listOf("pm", "enable", pkg)
            "force-stop" -> listOf("am", "force-stop", pkg)
            else -> return JSONObject().put("ok", false).put("error", "Unsupported package action.").toString()
        }
        return executeValidatedProcess(argv)
    }

    override fun runPermissionCommand(
        action: String?,
        packageName: String?,
        target: String?,
        mode: String?,
        userId: Int
    ): String {
        val pkg = packageName?.trim().orEmpty()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) {
            return JSONObject().put("ok", false).put("error", "Invalid package name.").toString()
        }
        if (userId < 0 || userId > 999) {
            return JSONObject().put("ok", false).put("error", "Invalid user profile ID.").toString()
        }
        val cleanTarget = target?.trim().orEmpty()
        val cleanMode = mode?.trim()?.lowercase().orEmpty()
        val argv = when (action?.trim()?.lowercase()) {
            "grant" -> {
                if (!PERMISSION_NAME_REGEX.matches(cleanTarget)) {
                    return JSONObject().put("ok", false).put("error", "Invalid permission name.").toString()
                }
                listOf("pm", "grant", "--user", userId.toString(), pkg, cleanTarget)
            }
            "revoke" -> {
                if (!PERMISSION_NAME_REGEX.matches(cleanTarget)) {
                    return JSONObject().put("ok", false).put("error", "Invalid permission name.").toString()
                }
                listOf("pm", "revoke", "--user", userId.toString(), pkg, cleanTarget)
            }
            "appops-set" -> {
                if (cleanTarget !in APPOPS_OP_ALLOWLIST) {
                    return JSONObject().put("ok", false).put("error", "Unsupported AppOps operation.").toString()
                }
                if (cleanMode !in APPOPS_MODE_ALLOWLIST) {
                    return JSONObject().put("ok", false).put("error", "Unsupported AppOps mode.").toString()
                }
                listOf("appops", "set", "--user", userId.toString(), pkg, cleanTarget, cleanMode)
            }
            "appops-get" -> {
                if (cleanTarget.isNotEmpty() && cleanTarget !in APPOPS_OP_ALLOWLIST) {
                    return JSONObject().put("ok", false).put("error", "Unsupported AppOps operation.").toString()
                }
                if (cleanTarget.isEmpty()) {
                    listOf("appops", "get", "--user", userId.toString(), pkg)
                } else {
                    listOf("appops", "get", "--user", userId.toString(), pkg, cleanTarget)
                }
            }
            "set-app-links-allowed" -> {
                if (cleanMode != "true" && cleanMode != "false") {
                    return JSONObject().put("ok", false).put("error", "Invalid app-links allowed value.").toString()
                }
                listOf("pm", "set-app-links-allowed", "--user", "current", "--package", pkg, cleanMode)
            }
            else -> return JSONObject().put("ok", false).put("error", "Unsupported permission action.").toString()
        }
        return executeValidatedProcess(argv)
    }

    override fun trimCaches(desiredFreeBytes: Long): String {
        val clamped = desiredFreeBytes.coerceIn(1L, 999_999_999_999L)
        return executeValidatedProcess(listOf("pm", "trim-caches", clamped.toString()))
    }

    private fun executeValidatedProcess(argv: List<String>): String {
        return try {
            val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }.trim()
            val exitCode = proc.waitFor()
            if (exitCode == 0) {
                JSONObject().put("ok", true).put("output", output.ifBlank { "Success" }).toString()
            } else {
                JSONObject().put("ok", false).put("error", output.ifBlank { "Command exited with $exitCode" }).toString()
            }
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", t.message ?: t.javaClass.simpleName).toString()
        }
    }

    override fun openLogcatPipe(minPriority: String?, tagFilter: String?, pidFilter: Int): ParcelFileDescriptor {
        val priority = when (minPriority?.trim()?.uppercase()) {
            "D", "I", "W", "E", "F" -> minPriority.trim().uppercase()
            else -> "V"
        }
        val args = mutableListOf("logcat", "-v", "threadtime")
        if (pidFilter > 0) {
            args += "--pid=$pidFilter"
        }
        val cleanTag = tagFilter?.trim().orEmpty().replace(Regex("[^A-Za-z0-9_.:/-]"), "")
        if (cleanTag.isNotEmpty()) {
            args += "$cleanTag:$priority"
            args += "*:S"
        } else {
            args += "*:$priority"
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        thread(name = "ShizukuLogcatPipe", isDaemon = true) {
            var proc: Process? = null
            try {
                proc = ProcessBuilder(args).redirectErrorStream(true).start()
                ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                    proc.inputStream.use { inp ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = inp.read(buf)
                            if (r < 0) break
                            if (r > 0) {
                                out.write(buf, 0, r)
                                out.flush()
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                runCatching { writeEnd.close() }
            } finally {
                proc?.let { p ->
                    runCatching { p.destroy() }
                    if (runCatching { p.isAlive }.getOrDefault(false)) {
                        runCatching { p.destroyForcibly() }
                    }
                }
            }
        }
        return readEnd
    }

    private companion object {
        val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        val PERMISSION_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        val APPOPS_OP_ALLOWLIST = setOf(
            "MANAGE_EXTERNAL_STORAGE",
            "SYSTEM_ALERT_WINDOW",
            "REQUEST_INSTALL_PACKAGES",
            "GET_USAGE_STATS",
            "WRITE_SETTINGS",
            "PICTURE_IN_PICTURE",
            "SCHEDULE_EXACT_ALARM"
        )
        val APPOPS_MODE_ALLOWLIST = setOf("allow", "ignore", "default")
    }

    private fun chmodRecursive(target: File, modeBits: Int) {
        val st = runCatching { Os.lstat(target.absolutePath) }.getOrNull() ?: return
        if (OsConstants.S_ISLNK(st.st_mode)) return
        Os.chmod(target.absolutePath, modeBits)
        if (OsConstants.S_ISDIR(st.st_mode)) {
            target.listFiles()?.forEach { child ->
                chmodRecursive(child, modeBits)
            }
        }
    }

    private fun deleteTree(file: File): Boolean {
        val st = runCatching { Os.lstat(file.absolutePath) }.getOrNull() ?: return file.delete()
        if (OsConstants.S_ISDIR(st.st_mode) && !OsConstants.S_ISLNK(st.st_mode)) {
            file.listFiles()?.forEach { child ->
                deleteTree(child)
            }
        }
        return file.delete()
    }

    private fun buildEntryJson(file: File): JSONObject? {
        val st = runCatching { Os.lstat(file.absolutePath) }.getOrNull() ?: return null
        val kind = kindFromStat(st)
        val isDir = kind == ExplorerNodeKind.DIRECTORY
        val hasNomedia = isDir && runCatching { File(file, ".nomedia").exists() }.getOrDefault(false)
        val childCount = if (isDir) runCatching { file.list()?.size }.getOrNull() else null
        val symlinkTarget = if (kind == ExplorerNodeKind.SYMLINK) {
            runCatching { Os.readlink(file.absolutePath) }.getOrNull()
        } else {
            null
        }
        val mode = PosixMode.fromOctalInt(st.st_mode)
        return JSONObject().apply {
            put("path", ExplorerPathUtils.normalizePath(file.absolutePath))
            put("name", file.name.ifBlank { "/" })
            put("kind", kind.name)
            put("sizeBytes", if (isDir) 0L else st.st_size.coerceAtLeast(0L))
            put("lastModifiedMs", st.st_mtime * 1000L)
            put("hasNomedia", hasNomedia)
            put("isReadable", file.canRead())
            put("isWritable", file.canWrite())
            childCount?.let { put("childCount", it) }
            put("mode", st.st_mode)
            put("permLabel", "${mode.toOctalString()} (${mode.toSymbolicString(kind)})")
            put("ownerGroup", "${AndroidUidResolver.resolveName(st.st_uid)}:${AndroidUidResolver.resolveName(st.st_gid)}")
            symlinkTarget?.let { put("symlinkTarget", it) }
        }
    }

    private fun kindFromStat(st: StructStat): ExplorerNodeKind = when {
        OsConstants.S_ISLNK(st.st_mode) -> ExplorerNodeKind.SYMLINK
        OsConstants.S_ISDIR(st.st_mode) -> ExplorerNodeKind.DIRECTORY
        else -> ExplorerNodeKind.FILE
    }
}
