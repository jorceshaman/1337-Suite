package com.danielsapps.suite1337.core.explorer.fs

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ExplorerBaseIconType {
    FOLDER,
    ARCHIVE,
    ANDROID_APK,
    IMAGE,
    VIDEO,
    AUDIO,
    PDF,
    EPUB,
    SQLITE,
    ONNX,
    CODE_TEXT,
    GENERIC_FILE
}

/**
 * Thread-safe zero-regex display metadata formatter invoked only for the `~25–40` visible rows on
 * screen (plus fast-scroll pill & Properties UI), never eagerly materialized across 50,000+ entries.
 */
object ExplorerRowDisplayPrecomputer {

    private val POSIX_CAPABLE_PROVIDERS = setOf(
        ExplorerProviderType.LOCAL_DIRECT,
        ExplorerProviderType.SAF_TREE,
        ExplorerProviderType.SFTP,
        ExplorerProviderType.SHIZUKU,
        ExplorerProviderType.ROOT
    )

    // java.time.DateTimeFormatter is immutable & thread-safe across Compose / IO threads.
    private val ROW_TIMESTAMP_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd MMM yy HH:mm:ss", Locale.US)
    private val FAST_SCROLL_DATE_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM yy", Locale.US)

    fun formatTimestamp(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return ""
        return ROW_TIMESTAMP_FMT.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))
    }

    fun formatFastScrollDate(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return ""
        return FAST_SCROLL_DATE_FMT.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))
    }

    fun formatFastScrollLetter(name: String): String {
        var i = 0
        while (i < name.length && name[i] == '.') i++
        if (i >= name.length) return "#"
        val ch = name[i].uppercaseChar()
        return if (ch in '0'..'9') "#" else ch.toString()
    }

    fun formatCompactSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe < 1024L) return "${safe}B"
        val kb = safe / 1024.0
        if (kb < 1024.0) return formatTwoDecimals(kb, "KB")
        val mb = kb / 1024.0
        if (mb < 1024.0) return formatTwoDecimals(mb, "MB")
        val gb = mb / 1024.0
        if (gb < 1024.0) return formatTwoDecimals(gb, "GB")
        return formatTwoDecimals(gb / 1024.0, "TB")
    }

    private fun formatTwoDecimals(value: Double, suffix: String): String {
        val scaled = kotlin.math.round(value * 100.0).toLong()
        val whole = scaled / 100L
        val frac = kotlin.math.abs(scaled % 100L)
        return buildString(12) {
            append(whole)
            append('.')
            if (frac < 10L) append('0')
            append(frac)
            append(suffix)
        }
    }

    /** Zero-regex 9-char POSIX symbolic formatter preserving setuid (`s`/`S`), setgid (`s`/`S`), and sticky (`t`/`T`). */
    fun formatNineCharPosixFromBits(modeBits: Int): String {
        val bits = modeBits and 0xFFF
        val chars = CharArray(9)
        chars[0] = if ((bits and 0x100) != 0) 'r' else '-'
        chars[1] = if ((bits and 0x080) != 0) 'w' else '-'
        val ownerX = (bits and 0x040) != 0
        val setuid = (bits and 0x800) != 0
        chars[2] = when {
            setuid && ownerX -> 's'
            setuid -> 'S'
            ownerX -> 'x'
            else -> '-'
        }
        chars[3] = if ((bits and 0x020) != 0) 'r' else '-'
        chars[4] = if ((bits and 0x010) != 0) 'w' else '-'
        val groupX = (bits and 0x008) != 0
        val setgid = (bits and 0x400) != 0
        chars[5] = when {
            setgid && groupX -> 's'
            setgid -> 'S'
            groupX -> 'x'
            else -> '-'
        }
        chars[6] = if ((bits and 0x004) != 0) 'r' else '-'
        chars[7] = if ((bits and 0x002) != 0) 'w' else '-'
        val otherX = (bits and 0x001) != 0
        val sticky = (bits and 0x200) != 0
        chars[8] = when {
            sticky && otherX -> 't'
            sticky -> 'T'
            otherX -> 'x'
            else -> '-'
        }
        return String(chars)
    }

    fun formatNineCharPosix(
        modeOctal: Int?,
        permissionsLabel: String?,
        providerType: ExplorerProviderType
    ): String? {
        if (providerType !in POSIX_CAPABLE_PROVIDERS) return null
        if (modeOctal != null) {
            return formatNineCharPosixFromBits(modeOctal)
        }
        val raw = permissionsLabel?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val paren = extractParenPosix(raw)
        val candidate = when {
            paren != null -> if (paren.length == 10) paren.substring(1) else paren
            raw.length == 10 && (raw[0] == '-' || raw[0] == 'd' || raw[0] == 'l') -> raw.substring(1)
            else -> raw
        }
        return candidate.takeIf(::isValidNineCharPosix)
    }

    /** Formats `"dd MMM yy HH:mm:ss  <size>  <rwx>"` directly from compact [ExplorerEntry] primitives with zero regex. */
    fun formatPackedSubtitle(
        modifiedMs: Long,
        sizeBytes: Long,
        packedFlags: Int,
        permissionsLabelFallback: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val isDir = ExplorerEntryFlags.isDirectory(packedFlags)
        val provider = ExplorerEntryFlags.providerType(packedFlags)
        val ts = formatTimestamp(modifiedMs, zoneId)
        val rwx = if (provider in POSIX_CAPABLE_PROVIDERS) {
            if (ExplorerEntryFlags.hasRwxMode(packedFlags)) {
                formatNineCharPosixFromBits(ExplorerEntryFlags.rwxModeBits(packedFlags))
            } else {
                formatNineCharPosix(null, permissionsLabelFallback, provider)
            }
        } else {
            null
        }
        return assembleMetadataLine(isDir, ts, sizeBytes, rwx)
    }

    fun formatMetadataLine(
        isDirectory: Boolean,
        lastModifiedMs: Long,
        sizeBytes: Long,
        modeOctal: Int?,
        permissionsLabel: String?,
        providerType: ExplorerProviderType,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val ts = formatTimestamp(lastModifiedMs, zoneId)
        val rwx = formatNineCharPosix(modeOctal, permissionsLabel, providerType)
        return assembleMetadataLine(isDirectory, ts, sizeBytes, rwx)
    }

    private fun assembleMetadataLine(
        isDirectory: Boolean,
        ts: String,
        sizeBytes: Long,
        rwx: String?
    ): String = if (isDirectory) {
        when {
            ts.isNotEmpty() && rwx != null -> "$ts   $rwx"
            ts.isNotEmpty() -> ts
            rwx != null -> rwx
            else -> ""
        }
    } else {
        val size = formatCompactSize(sizeBytes)
        when {
            ts.isNotEmpty() && rwx != null -> "$ts  $size  $rwx"
            ts.isNotEmpty() -> "$ts  $size"
            rwx != null -> "$size  $rwx"
            else -> size
        }
    }

    private fun extractParenPosix(raw: String): String? {
        val open = raw.indexOf('(')
        if (open < 0) return null
        val close = raw.indexOf(')', open + 1)
        if (close < 0) return null
        val len = close - open - 1
        if (len != 9 && len != 10) return null
        val start = if (len == 10) {
            val lead = raw[open + 1]
            if (lead != 'd' && lead != 'l' && lead != '-') return null
            open + 2
        } else {
            open + 1
        }
        return if (isValidNineCharPosixRange(raw, start)) raw.substring(start, start + 9) else null
    }

    private fun isValidNineCharPosix(s: String): Boolean =
        s.length == 9 && isValidNineCharPosixRange(s, 0)

    private fun isValidNineCharPosixRange(s: String, off: Int): Boolean {
        if (off + 9 > s.length) return false
        return isPermChar(s[off], 'r') &&
            isPermChar(s[off + 1], 'w') &&
            isExecSpecial(s[off + 2], 's', 'S') &&
            isPermChar(s[off + 3], 'r') &&
            isPermChar(s[off + 4], 'w') &&
            isExecSpecial(s[off + 5], 's', 'S') &&
            isPermChar(s[off + 6], 'r') &&
            isPermChar(s[off + 7], 'w') &&
            isExecSpecial(s[off + 8], 't', 'T')
    }

    private fun isPermChar(ch: Char, expected: Char): Boolean = ch == expected || ch == '-'

    private fun isExecSpecial(ch: Char, lower: Char, upper: Char): Boolean =
        ch == 'x' || ch == lower || ch == upper || ch == '-'
}
