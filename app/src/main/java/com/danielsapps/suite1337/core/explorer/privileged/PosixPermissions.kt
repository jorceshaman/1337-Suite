package com.danielsapps.suite1337.core.explorer.privileged

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.ui.UiText
import java.io.IOException
import java.util.Locale

data class PosixMode(
    val ownerRead: Boolean,
    val ownerWrite: Boolean,
    val ownerExecute: Boolean,
    val groupRead: Boolean,
    val groupWrite: Boolean,
    val groupExecute: Boolean,
    val otherRead: Boolean,
    val otherWrite: Boolean,
    val otherExecute: Boolean,
    val setUid: Boolean = false,
    val setGid: Boolean = false,
    val sticky: Boolean = false
) {
    fun toOctalInt(): Int {
        var mode = 0
        if (setUid) mode = mode or 0b100_000_000_000
        if (setGid) mode = mode or 0b010_000_000_000
        if (sticky) mode = mode or 0b001_000_000_000
        if (ownerRead) mode = mode or 0b000_100_000_000
        if (ownerWrite) mode = mode or 0b000_010_000_000
        if (ownerExecute) mode = mode or 0b000_001_000_000
        if (groupRead) mode = mode or 0b000_000_100_000
        if (groupWrite) mode = mode or 0b000_000_010_000
        if (groupExecute) mode = mode or 0b000_000_001_000
        if (otherRead) mode = mode or 0b000_000_000_100
        if (otherWrite) mode = mode or 0b000_000_000_010
        if (otherExecute) mode = mode or 0b000_000_000_001
        return mode
    }

    fun toOctalString(): String {
        val permBits = toOctalInt() and 0xFFF
        return String.format(Locale.US, "%04o", permBits)
    }

    fun toSymbolicString(kind: ExplorerNodeKind = ExplorerNodeKind.FILE): String {
        val typeChar = when (kind) {
            ExplorerNodeKind.DIRECTORY -> 'd'
            ExplorerNodeKind.SYMLINK -> 'l'
            ExplorerNodeKind.FILE -> '-'
        }
        val uExec = when {
            setUid && ownerExecute -> 's'
            setUid && !ownerExecute -> 'S'
            ownerExecute -> 'x'
            else -> '-'
        }
        val gExec = when {
            setGid && groupExecute -> 's'
            setGid && !groupExecute -> 'S'
            groupExecute -> 'x'
            else -> '-'
        }
        val oExec = when {
            sticky && otherExecute -> 't'
            sticky && !otherExecute -> 'T'
            otherExecute -> 'x'
            else -> '-'
        }
        return buildString(10) {
            append(typeChar)
            append(if (ownerRead) 'r' else '-')
            append(if (ownerWrite) 'w' else '-')
            append(uExec)
            append(if (groupRead) 'r' else '-')
            append(if (groupWrite) 'w' else '-')
            append(gExec)
            append(if (otherRead) 'r' else '-')
            append(if (otherWrite) 'w' else '-')
            append(oExec)
        }
    }

    companion object {
        fun fromOctalInt(rawMode: Int): PosixMode {
            val bits = rawMode and 0xFFF
            return PosixMode(
                ownerRead = (bits and 0b000_100_000_000) != 0,
                ownerWrite = (bits and 0b000_010_000_000) != 0,
                ownerExecute = (bits and 0b000_001_000_000) != 0,
                groupRead = (bits and 0b000_000_100_000) != 0,
                groupWrite = (bits and 0b000_000_010_000) != 0,
                groupExecute = (bits and 0b000_000_001_000) != 0,
                otherRead = (bits and 0b000_000_000_100) != 0,
                otherWrite = (bits and 0b000_000_000_010) != 0,
                otherExecute = (bits and 0b000_000_000_001) != 0,
                setUid = (bits and 0b100_000_000_000) != 0,
                setGid = (bits and 0b010_000_000_000) != 0,
                sticky = (bits and 0b001_000_000_000) != 0
            )
        }

        fun fromOctalString(octal: String): Result<PosixMode> {
            val clean = octal.trim()
            if (!clean.matches(Regex("^[0-7]{3,4}$"))) {
                return Result.failure(
                    IllegalArgumentException("Enter a 3- or 4-digit octal mode (e.g. 755 or 0644).")
                )
            }
            val parsed = clean.toInt(8)
            return Result.success(fromOctalInt(parsed))
        }

        fun fromSymbolic(rwx: String): Result<PosixMode> {
            val trimmed = rwx.trim()
            val perms = when (trimmed.length) {
                9 -> trimmed
                10 -> trimmed.substring(1)
                else -> return Result.failure(
                    IllegalArgumentException("Symbolic permissions must be 9 or 10 characters (e.g. rwxr-xr-x).")
                )
            }
            if (perms.any { it !in charArrayOf('r', 'w', 'x', 's', 'S', 't', 'T', '-') }) {
                return Result.failure(IllegalArgumentException("Invalid character in symbolic permissions: $trimmed"))
            }
            val uExec = perms[2]
            val gExec = perms[5]
            val oExec = perms[8]
            return Result.success(
                PosixMode(
                    ownerRead = perms[0] == 'r',
                    ownerWrite = perms[1] == 'w',
                    ownerExecute = uExec == 'x' || uExec == 's',
                    groupRead = perms[3] == 'r',
                    groupWrite = perms[4] == 'w',
                    groupExecute = gExec == 'x' || gExec == 's',
                    otherRead = perms[6] == 'r',
                    otherWrite = perms[7] == 'w',
                    otherExecute = oExec == 'x' || oExec == 't',
                    setUid = uExec == 's' || uExec == 'S',
                    setGid = gExec == 's' || gExec == 'S',
                    sticky = oExec == 't' || oExec == 'T'
                )
            )
        }
    }
}

data class PosixFileDetails(
    val path: String,
    val kind: ExplorerNodeKind,
    val mode: PosixMode,
    val uid: Int,
    val gid: Int,
    val ownerName: String,
    val groupName: String,
    val selinuxContext: String? = null,
    val mountPoint: String? = null,
    val fsType: String? = null,
    val isReadOnlyPartition: Boolean = false,
    val readOnlyReason: String? = null,
    val readOnlyReasonUiText: UiText? = null,
    val symlinkTarget: String? = null
)

interface PrivilegedFileOperations {
    suspend fun inspectPosixDetails(path: String): PosixFileDetails
    suspend fun setPermissions(path: String, mode: PosixMode, recursive: Boolean = false)
}

class ReadOnlyPartitionException(message: String) : IOException(message)

data class ProcMountEntry(
    val device: String,
    val mountPoint: String,
    val fsType: String,
    val options: Set<String>
) {
    val isReadOnlyOption: Boolean
        get() = "ro" in options
}

data class PartitionSafetyReport(
    val mountPoint: String?,
    val fsType: String?,
    val isReadOnly: Boolean,
    val reason: String?,
    val reasonUiText: UiText? = null
)

/**
 * Prevents writes, deletes, renames, or `chmod` on read-only system partitions, virtual kernel
 * filesystems, and immutable images (never attempting `mount -o rw,remount`).
 */
object SystemPartitionSafeguard {

    private val KERNEL_PSEUDO_PREFIXES = listOf("/proc", "/sys", "/dev")
    private val IMMUTABLE_SYSTEM_PREFIXES = listOf(
        "/system", "/vendor", "/product", "/system_ext", "/odm", "/apex",
        "/vendor_dlkm", "/system_dlkm", "/odm_dlkm"
    )
    private val IMMUTABLE_FS_TYPES = setOf("erofs", "squashfs", "romfs", "cramfs", "iso9660")
    private val CRITICAL_RECURSIVE_CHMOD_ROOTS = setOf(
        "/", "/data", "/system", "/vendor", "/product", "/storage", "/sdcard"
    )

    fun parseProcMounts(rawMounts: String): List<ProcMountEntry> {
        if (rawMounts.isBlank()) return emptyList()
        return rawMounts.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@mapNotNull null
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size < 4) return@mapNotNull null
            val device = unescapeMountField(parts[0])
            val mountPoint = ExplorerPathUtils.normalizePath(unescapeMountField(parts[1]))
            val fsType = parts[2].lowercase(Locale.US)
            val opts = parts[3].split(',').map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
            ProcMountEntry(device = device, mountPoint = mountPoint, fsType = fsType, options = opts)
        }.toList()
    }

    fun evaluatePath(rawPath: String, mountsSnapshot: List<ProcMountEntry>): PartitionSafetyReport {
        val normPath = ExplorerPathUtils.normalizePath(rawPath)

        for (pseudo in KERNEL_PSEUDO_PREFIXES) {
            if (ExplorerPathUtils.isSameOrDescendantPath(pseudo, normPath)) {
                return PartitionSafetyReport(
                    mountPoint = pseudo,
                    fsType = "kernel",
                    isReadOnly = true,
                    reason = "Protected kernel virtual filesystem ($pseudo) cannot be modified.",
                    reasonUiText = UiText.StringResource(R.string.posix_ro_kernel_vfs, pseudo)
                )
            }
        }

        val matchingMount = mountsSnapshot
            .filter { ExplorerPathUtils.isSameOrDescendantPath(it.mountPoint, normPath) }
            .maxByOrNull { it.mountPoint.length }

        if (matchingMount != null) {
            if (matchingMount.isReadOnlyOption || matchingMount.fsType in IMMUTABLE_FS_TYPES) {
                return PartitionSafetyReport(
                    mountPoint = matchingMount.mountPoint,
                    fsType = matchingMount.fsType,
                    isReadOnly = true,
                    reason = "Partition ${matchingMount.mountPoint} (${matchingMount.fsType}) is mounted read-only.",
                    reasonUiText = UiText.StringResource(R.string.posix_ro_mount_fs, matchingMount.mountPoint, matchingMount.fsType)
                )
            }
            if (matchingMount.mountPoint == "/" && isInsideImmutableSystemPrefix(normPath)) {
                return PartitionSafetyReport(
                    mountPoint = "/",
                    fsType = matchingMount.fsType,
                    isReadOnly = true,
                    reason = "System partition path ($normPath) is protected read-only.",
                    reasonUiText = UiText.StringResource(R.string.posix_ro_system_prefix, normPath)
                )
            }
            return PartitionSafetyReport(
                mountPoint = matchingMount.mountPoint,
                fsType = matchingMount.fsType,
                isReadOnly = false,
                reason = null
            )
        }

        if (normPath == "/" || isInsideImmutableSystemPrefix(normPath)) {
            return PartitionSafetyReport(
                mountPoint = normPath,
                fsType = null,
                isReadOnly = true,
                reason = "System partition path ($normPath) is protected read-only.",
                reasonUiText = UiText.StringResource(R.string.posix_ro_system_prefix, normPath)
            )
        }

        return PartitionSafetyReport(
            mountPoint = null,
            fsType = null,
            isReadOnly = false,
            reason = null
        )
    }

    fun ensureWritable(rawPath: String, mountsSnapshot: List<ProcMountEntry>) {
        val report = evaluatePath(rawPath, mountsSnapshot)
        if (report.isReadOnly) {
            throw ReadOnlyPartitionException(
                report.reason ?: "Refused modification on read-only partition: $rawPath"
            )
        }
    }

    fun ensureRecursiveChmodAllowed(rawPath: String, recursive: Boolean) {
        if (!recursive) return
        val norm = ExplorerPathUtils.normalizePath(rawPath)
        if (norm in CRITICAL_RECURSIVE_CHMOD_ROOTS) {
            throw ReadOnlyPartitionException(
                "Recursive chmod is blocked on top-level directory '$norm' to prevent system/storage breakage."
            )
        }
    }

    private fun isInsideImmutableSystemPrefix(normPath: String): Boolean {
        return IMMUTABLE_SYSTEM_PREFIXES.any { prefix ->
            ExplorerPathUtils.isSameOrDescendantPath(prefix, normPath)
        }
    }

    private fun unescapeMountField(field: String): String {
        return field
            .replace("\\040", " ")
            .replace("\\011", "\t")
            .replace("\\012", "\n")
            .replace("\\134", "\\")
    }
}

object PosixShellEscape {
    fun quote(raw: String): String {
        require('\u0000' !in raw) { "Null byte is forbidden in POSIX path." }
        return "'" + raw.replace("'", "'\\''") + "'"
    }
}

data class StatEntryRecord(
    val path: String,
    val name: String,
    val kind: ExplorerNodeKind,
    val modeRaw: Int,
    val uid: Int,
    val gid: Int,
    val ownerName: String,
    val groupName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val selinuxContext: String? = null,
    val symlinkTarget: String? = null
)

object AndroidUidResolver {
    private val KNOWN_IDS = mapOf(
        0 to "root",
        1000 to "system",
        1001 to "radio",
        1002 to "bluetooth",
        1010 to "wifi",
        1013 to "media",
        1014 to "dhcp",
        1015 to "sdcard_rw",
        1021 to "gps",
        1023 to "media_rw",
        1028 to "sdcard_r",
        1077 to "ext_data_rw",
        1078 to "ext_obb_rw",
        2000 to "shell",
        2001 to "cache",
        9997 to "everybody",
        9999 to "nobody"
    )

    fun resolveName(id: Int): String {
        KNOWN_IDS[id]?.let { return it }
        if (id >= 10000) {
            val userId = id / 100000
            val appId = id % 100000
            if (appId >= 10000) {
                return "u${userId}_a${appId - 10000}"
            }
        }
        return id.toString()
    }
}

/**
 * Parses `stat -c` records emitted with `\x1f` unit separators so filenames with spaces,
 * tabs, pipes, or quotes parse deterministically without shell glob/column ambiguity.
 */
object ToyboxStatParser {

    // Format used in shell commands:
    // stat -c '%f\x1f%u\x1f%g\x1f%U\x1f%G\x1f%s\x1f%Y\x1f%C\x1f%N'
    // %N outputs `'path'` or `'path' -> 'target'`
    const val FIELD_DELIM = "\u001F"
    const val STAT_FORMAT = "%f\\x1f%u\\x1f%g\\x1f%U\\x1f%G\\x1f%s\\x1f%Y\\x1f%C\\x1f%N"

    fun parseRecord(line: String, fallbackPath: String? = null): StatEntryRecord? {
        val trimmed = line.trimEnd('\r', '\n')
        if (trimmed.isBlank()) return null
        val parts = trimmed.split(FIELD_DELIM, limit = 9)
        if (parts.size < 8) return null

        val hexMode = parts[0].trim().removePrefix("0x").toIntOrNull(16) ?: return null
        val uid = parts[1].trim().toIntOrNull() ?: 0
        val gid = parts[2].trim().toIntOrNull() ?: 0
        val owner = parts[3].trim().takeIf { it.isNotEmpty() && it != "?" && it != "UNKNOWN" }
            ?: AndroidUidResolver.resolveName(uid)
        val group = parts[4].trim().takeIf { it.isNotEmpty() && it != "?" && it != "UNKNOWN" }
            ?: AndroidUidResolver.resolveName(gid)
        val sizeBytes = parts[5].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val mtimeSec = parts[6].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val seLinux = parts[7].trim().takeIf { it.isNotEmpty() && it != "?" }

        val rawNameSpec = if (parts.size >= 9) parts[8].trim() else ""
        val (parsedPath, symlinkTarget) = parseQuotedNameAndTarget(rawNameSpec, fallbackPath)
        if (parsedPath.isBlank()) return null

        val normalizedPath = ExplorerPathUtils.normalizePath(parsedPath)
        val kind = when (hexMode and 0xF000) {
            0x4000 -> ExplorerNodeKind.DIRECTORY
            0xA000 -> ExplorerNodeKind.SYMLINK
            else -> ExplorerNodeKind.FILE
        }
        val name = if (normalizedPath == "/") "/" else normalizedPath.substringAfterLast('/')
        return StatEntryRecord(
            path = normalizedPath,
            name = name,
            kind = kind,
            modeRaw = hexMode,
            uid = uid,
            gid = gid,
            ownerName = owner,
            groupName = group,
            sizeBytes = if (kind == ExplorerNodeKind.DIRECTORY) 0L else sizeBytes,
            lastModifiedMs = mtimeSec * 1000L,
            selinuxContext = seLinux,
            symlinkTarget = symlinkTarget
        )
    }

    internal fun parseQuotedNameAndTarget(raw: String, fallbackPath: String?): Pair<String, String?> {
        if (raw.isBlank()) {
            return (fallbackPath ?: "") to null
        }
        val arrowIdx = raw.indexOf("' -> '")
        return if (arrowIdx >= 0) {
            val left = unquoteStatToken(raw.substring(0, arrowIdx + 1))
            val right = unquoteStatToken(raw.substring(arrowIdx + 4))
            left to right
        } else {
            unquoteStatToken(raw) to null
        }
    }

    private fun unquoteStatToken(token: String): String {
        val t = token.trim()
        return if (t.length >= 2 && ((t.startsWith("'") && t.endsWith("'")) || (t.startsWith("`") && t.endsWith("'")))) {
            t.substring(1, t.length - 1)
        } else {
            t
        }
    }
}
