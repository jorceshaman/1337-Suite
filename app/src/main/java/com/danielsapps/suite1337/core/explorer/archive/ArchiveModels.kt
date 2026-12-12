package com.danielsapps.suite1337.core.explorer.archive

import android.content.Context
import com.danielsapps.suite1337.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

enum class ArchiveFormat(
    val id: String,
    val label: String,
    val primaryExtension: String,
    val extensions: List<String>,
    val mimeType: String,
    val canCreate: Boolean,
    val supportsEncryption: Boolean,
    val supportsSplitVolumes: Boolean,
    val isContainer: Boolean
) {
    ZIP(
        id = "zip",
        label = "ZIP",
        primaryExtension = "zip",
        extensions = listOf("zip", "cbz"),
        mimeType = "application/zip",
        canCreate = true,
        supportsEncryption = true,
        supportsSplitVolumes = true,
        isContainer = true
    ),
    SEVEN_Z(
        id = "7z",
        label = "7-Zip (7z)",
        primaryExtension = "7z",
        extensions = listOf("7z", "cb7"),
        mimeType = "application/x-7z-compressed",
        canCreate = true,
        supportsEncryption = true,
        supportsSplitVolumes = true,
        isContainer = true
    ),
    RAR(
        id = "rar",
        label = "RAR (Browse / Extract)",
        primaryExtension = "rar",
        extensions = listOf("rar", "rar5", "cbr"),
        mimeType = "application/vnd.rar",
        canCreate = false,
        supportsEncryption = true,
        supportsSplitVolumes = true,
        isContainer = true
    ),
    TAR(
        id = "tar",
        label = "TAR",
        primaryExtension = "tar",
        extensions = listOf("tar", "cbt"),
        mimeType = "application/x-tar",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    TAR_GZ(
        id = "tar_gz",
        label = "TAR.GZ (.tar.gz)",
        primaryExtension = "tar.gz",
        extensions = listOf("tar.gz", "tgz"),
        mimeType = "application/gzip",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    TAR_BZ2(
        id = "tar_bz2",
        label = "TAR.BZ2 (.tar.bz2)",
        primaryExtension = "tar.bz2",
        extensions = listOf("tar.bz2", "tbz2", "tbz"),
        mimeType = "application/x-bzip2",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    TAR_XZ(
        id = "tar_xz",
        label = "TAR.XZ (.tar.xz)",
        primaryExtension = "tar.xz",
        extensions = listOf("tar.xz", "txz"),
        mimeType = "application/x-xz",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    TAR_ZST(
        id = "tar_zst",
        label = "TAR.ZST (.tar.zst)",
        primaryExtension = "tar.zst",
        extensions = listOf("tar.zst", "tzst"),
        mimeType = "application/zstd",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    GZ(
        id = "gz",
        label = "GZIP (.gz)",
        primaryExtension = "gz",
        extensions = listOf("gz"),
        mimeType = "application/gzip",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = false
    ),
    BZ2(
        id = "bz2",
        label = "BZIP2 (.bz2)",
        primaryExtension = "bz2",
        extensions = listOf("bz2"),
        mimeType = "application/x-bzip2",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = false
    ),
    XZ(
        id = "xz",
        label = "XZ (.xz)",
        primaryExtension = "xz",
        extensions = listOf("xz"),
        mimeType = "application/x-xz",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = false
    ),
    ZSTD(
        id = "zst",
        label = "Zstandard (.zst)",
        primaryExtension = "zst",
        extensions = listOf("zst", "zstd"),
        mimeType = "application/zstd",
        canCreate = true,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = false
    ),
    ISO(
        id = "iso",
        label = "ISO / UDF Image",
        primaryExtension = "iso",
        extensions = listOf("iso", "udf"),
        mimeType = "application/x-iso9660-image",
        canCreate = false,
        supportsEncryption = false,
        supportsSplitVolumes = false,
        isContainer = true
    ),
    CAB(
        id = "cab",
        label = "CAB Archive",
        primaryExtension = "cab",
        extensions = listOf("cab"),
        mimeType = "application/vnd.ms-cab-compressed",
        canCreate = false,
        supportsEncryption = false,
        supportsSplitVolumes = true,
        isContainer = true
    );

    companion object {
        val creatableFormats: List<ArchiveFormat>
            get() = entries.filter { it.canCreate }

        fun fromId(id: String?): ArchiveFormat? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

enum class ArchiveCompressionLevel(
    val label: String,
    val zipLevel: Int,
    val zstdLevel: Int,
    val xzPreset: Int
) {
    STORE("Store (Fastest)", 0, 1, 0),
    FAST("Fast", 1, 3, 2),
    NORMAL("Normal", 5, 6, 6),
    MAXIMUM("Maximum", 9, 15, 9)
}

enum class ArchiveConflictPolicy(val label: String) {
    OVERWRITE("Overwrite Existing"),
    SKIP("Skip Existing"),
    KEEP_BOTH("Keep Both (Rename)")
}

data class ArchiveSourceRef(
    val mountId: String,
    val path: String,
    val name: String,
    val isDirectory: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mountId", mountId)
        put("path", path)
        put("name", name)
        put("isDirectory", isDirectory)
    }

    companion object {
        fun fromJson(obj: JSONObject): ArchiveSourceRef = ArchiveSourceRef(
            mountId = obj.getString("mountId"),
            path = obj.getString("path"),
            name = obj.optString("name", obj.getString("path").substringAfterLast('/')),
            isDirectory = obj.optBoolean("isDirectory", false)
        )
    }
}

data class ArchiveEntryInfo(
    val entryPath: String,
    val name: String,
    val isDirectory: Boolean,
    val uncompressedSizeBytes: Long,
    val compressedSizeBytes: Long,
    val lastModifiedMs: Long,
    val isEncrypted: Boolean = false,
    val crc32: Long? = null,
    val permissionsLabel: String? = null
)

data class ArchiveCreateRequest(
    val sources: List<ArchiveSourceRef>,
    val targetMountId: String,
    val targetParentPath: String,
    val archiveFileName: String,
    val format: ArchiveFormat,
    val compressionLevel: ArchiveCompressionLevel = ArchiveCompressionLevel.NORMAL,
    val passwordSessionKey: String? = null,
    val splitVolumeSizeBytes: Long? = null
)

data class ArchiveExtractRequest(
    val archiveMountId: String,
    val archivePath: String,
    val archiveName: String,
    val targetMountId: String,
    val targetParentPath: String,
    val entryPaths: List<String>? = null,
    val extractIntoSubfolder: Boolean = true,
    val conflictPolicy: ArchiveConflictPolicy = ArchiveConflictPolicy.KEEP_BOTH,
    val passwordSessionKey: String? = null
)

data class ArchiveProgress(
    val operationTitle: String,
    val currentEntryName: String,
    val processedEntries: Int,
    val totalEntries: Int,
    val bytesProcessed: Long,
    val totalBytesEstimated: Long
) {
    val percent: Int
        get() = when {
            totalBytesEstimated > 0L ->
                ((bytesProcessed.toDouble() / totalBytesEstimated.toDouble()) * 100.0)
                    .toInt()
                    .coerceIn(0, 99)
            totalEntries > 0 ->
                ((processedEntries.toDouble() / totalEntries.toDouble()) * 100.0)
                    .toInt()
                    .coerceIn(0, 99)
            else -> 0
        }
}

data class ArchiveOperationResult(
    val primaryOutputMountId: String,
    val primaryOutputPath: String,
    val outputUriString: String,
    val createdPaths: List<String>,
    val processedEntryCount: Int,
    val totalBytesProcessed: Long
)

data class ArchiveCompletionEvent(
    val batchId: String?,
    val affectedMountPaths: Set<Pair<String, String>>,
    val result: ArchiveOperationResult?,
    val errorMessage: String?,
    val cancelled: Boolean
)

/**
 * Typed specification serialized into `JobQueueRepository` (without plaintext passwords!).
 */
sealed interface ArchiveJobSpec {
    val summaryTitle: String
    val passwordSessionKey: String?

    data class Create(
        val request: ArchiveCreateRequest
    ) : ArchiveJobSpec {
        override val summaryTitle: String
            get() = "Compress ${request.archiveFileName}"
        override val passwordSessionKey: String?
            get() = request.passwordSessionKey
    }

    data class Extract(
        val request: ArchiveExtractRequest
    ) : ArchiveJobSpec {
        override val summaryTitle: String
            get() = "Extract ${request.archiveName}"
        override val passwordSessionKey: String?
            get() = request.passwordSessionKey
    }

    fun localizedSummaryTitle(context: Context): String = when (this) {
        is Create -> context.getString(R.string.archive_job_compress_title, request.archiveFileName)
        is Extract -> context.getString(R.string.archive_job_extract_title, request.archiveName)
    }

    fun toJsonString(): String {
        val root = JSONObject()
        when (this) {
            is Create -> {
                root.put("kind", "CREATE")
                val arr = JSONArray()
                request.sources.forEach { arr.put(it.toJson()) }
                root.put("sources", arr)
                root.put("targetMountId", request.targetMountId)
                root.put("targetParentPath", request.targetParentPath)
                root.put("archiveFileName", request.archiveFileName)
                root.put("format", request.format.id)
                root.put("compressionLevel", request.compressionLevel.name)
                request.passwordSessionKey?.let { root.put("passwordSessionKey", it) }
                request.splitVolumeSizeBytes?.let { root.put("splitVolumeSizeBytes", it) }
            }
            is Extract -> {
                root.put("kind", "EXTRACT")
                root.put("archiveMountId", request.archiveMountId)
                root.put("archivePath", request.archivePath)
                root.put("archiveName", request.archiveName)
                root.put("targetMountId", request.targetMountId)
                root.put("targetParentPath", request.targetParentPath)
                request.entryPaths?.let { entries ->
                    val arr = JSONArray()
                    entries.forEach { arr.put(it) }
                    root.put("entryPaths", arr)
                }
                root.put("extractIntoSubfolder", request.extractIntoSubfolder)
                root.put("conflictPolicy", request.conflictPolicy.name)
                request.passwordSessionKey?.let { root.put("passwordSessionKey", it) }
            }
        }
        return root.toString()
    }

    companion object {
        fun fromJsonString(raw: String): ArchiveJobSpec {
            val root = JSONObject(raw)
            return when (root.getString("kind")) {
                "CREATE" -> {
                    val srcArr = root.getJSONArray("sources")
                    val sources = buildList<ArchiveSourceRef> {
                        for (i in 0 until srcArr.length()) {
                            add(ArchiveSourceRef.fromJson(srcArr.getJSONObject(i)))
                        }
                    }
                    val format = ArchiveFormat.fromId(root.getString("format"))
                        ?: ArchiveFormat.ZIP
                    val level = runCatching {
                        ArchiveCompressionLevel.valueOf(root.optString("compressionLevel", "NORMAL"))
                    }.getOrDefault(ArchiveCompressionLevel.NORMAL)
                    val splitSize = if (root.has("splitVolumeSizeBytes")) {
                        root.getLong("splitVolumeSizeBytes").takeIf { it > 0L }
                    } else {
                        null
                    }
                    Create(
                        ArchiveCreateRequest(
                            sources = sources,
                            targetMountId = root.getString("targetMountId"),
                            targetParentPath = root.getString("targetParentPath"),
                            archiveFileName = root.getString("archiveFileName"),
                            format = format,
                            compressionLevel = level,
                            passwordSessionKey = root.optString("passwordSessionKey", "").takeIf { it.isNotBlank() },
                            splitVolumeSizeBytes = splitSize
                        )
                    )
                }
                "EXTRACT" -> {
                    val entries = if (root.has("entryPaths")) {
                        val arr = root.getJSONArray("entryPaths")
                        buildList<String> {
                            for (i in 0 until arr.length()) {
                                add(arr.getString(i))
                            }
                        }
                    } else {
                        null
                    }
                    val conflict = runCatching {
                        ArchiveConflictPolicy.valueOf(root.optString("conflictPolicy", "KEEP_BOTH"))
                    }.getOrDefault(ArchiveConflictPolicy.KEEP_BOTH)
                    Extract(
                        ArchiveExtractRequest(
                            archiveMountId = root.getString("archiveMountId"),
                            archivePath = root.getString("archivePath"),
                            archiveName = root.getString("archiveName"),
                            targetMountId = root.getString("targetMountId"),
                            targetParentPath = root.getString("targetParentPath"),
                            entryPaths = entries,
                            extractIntoSubfolder = root.optBoolean("extractIntoSubfolder", true),
                            conflictPolicy = conflict,
                            passwordSessionKey = root.optString("passwordSessionKey", "").takeIf { it.isNotBlank() }
                        )
                    )
                }
                else -> throw IllegalArgumentException("Unknown archive job kind")
            }
        }
    }
}

class ArchivePasswordRequiredException(
    message: String,
    val wrongPassword: Boolean = false
) : IOException(message)

class ZipSlipSecurityException(message: String) : SecurityException(message)

class ArchiveInsufficientSpaceException(
    val requiredBytes: Long,
    val availableBytes: Long,
    message: String
) : IOException(message)

class ArchiveCorruptException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Pure-Kotlin format detector covering compound `.tar.*` extensions, single-stream
 * compressors, and numbered/parted multi-volume archives.
 */
object ArchiveFormatDetector {

    private val COMPOUND_SUFFIXES: List<Pair<String, ArchiveFormat>> = listOf(
        ".tar.gz" to ArchiveFormat.TAR_GZ,
        ".tar.bz2" to ArchiveFormat.TAR_BZ2,
        ".tar.xz" to ArchiveFormat.TAR_XZ,
        ".tar.zst" to ArchiveFormat.TAR_ZST,
        ".tar.zstd" to ArchiveFormat.TAR_ZST,
        ".tgz" to ArchiveFormat.TAR_GZ,
        ".tbz2" to ArchiveFormat.TAR_BZ2,
        ".tbz" to ArchiveFormat.TAR_BZ2,
        ".txz" to ArchiveFormat.TAR_XZ,
        ".tzst" to ArchiveFormat.TAR_ZST
    )

    private val SPLIT_ZIP_NUMBERED = Regex("^(.+\\.zip)\\.(\\d{3,})$", RegexOption.IGNORE_CASE)
    private val SPLIT_7Z_NUMBERED = Regex("^(.+\\.7z)\\.(\\d{3,})$", RegexOption.IGNORE_CASE)
    private val SPLIT_TAR_NUMBERED = Regex("^(.+\\.tar(?:\\.(?:gz|bz2|xz|zst))?)\\.(\\d{3,})$", RegexOption.IGNORE_CASE)
    private val SPLIT_RAR_PART = Regex("^(.+)\\.part(\\d+)\\.rar$", RegexOption.IGNORE_CASE)
    private val SPLIT_RAR_R_EXT = Regex("^(.+)\\.r(\\d{2,3})$", RegexOption.IGNORE_CASE)
    private val SPLIT_ZIP_Z_EXT = Regex("^(.+)\\.z(\\d{2,3})$", RegexOption.IGNORE_CASE)

    fun detectFormat(fileName: String): ArchiveFormat? {
        val lower = fileName.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return null

        // Multi-part split patterns
        SPLIT_ZIP_NUMBERED.matchEntire(lower)?.let {
            return ArchiveFormat.ZIP
        }
        SPLIT_7Z_NUMBERED.matchEntire(lower)?.let {
            return ArchiveFormat.SEVEN_Z
        }
        SPLIT_TAR_NUMBERED.matchEntire(lower)?.let { match ->
            return detectFormat(match.groupValues[1])
        }
        if (SPLIT_RAR_PART.matches(lower) || SPLIT_RAR_R_EXT.matches(lower)) {
            return ArchiveFormat.RAR
        }
        if (SPLIT_ZIP_Z_EXT.matches(lower)) {
            return ArchiveFormat.ZIP
        }

        // Compound tar suffixes must precede .gz/.bz2/.xz/.zst
        COMPOUND_SUFFIXES.forEach { (suffix, format) ->
            if (lower.endsWith(suffix) && lower.length > suffix.length) {
                return format
            }
        }

        val ext = lower.substringAfterLast('.', "")
        if (ext in APK_CONTAINER_EXTENSIONS) return ArchiveFormat.ZIP
        return ArchiveFormat.entries.firstOrNull { fmt -> ext in fmt.extensions }
    }

    private val APK_CONTAINER_EXTENSIONS = setOf("apk", "apks", "xapk", "apkm")

    fun isBrowsableArchiveName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase(Locale.US)
        if (lower.endsWith(".apk") ||
            lower.endsWith(".apks") ||
            lower.endsWith(".xapk") ||
            lower.endsWith(".apkm")
        ) {
            return false
        }
        return detectFormat(lower) != null
    }

    fun stripArchiveExtension(fileName: String): String {
        val trimmed = fileName.trim()
        val lower = trimmed.lowercase(Locale.US)

        SPLIT_ZIP_NUMBERED.matchEntire(trimmed)?.let {
            return stripArchiveExtension(it.groupValues[1])
        }
        SPLIT_7Z_NUMBERED.matchEntire(trimmed)?.let {
            return stripArchiveExtension(it.groupValues[1])
        }
        SPLIT_TAR_NUMBERED.matchEntire(trimmed)?.let {
            return stripArchiveExtension(it.groupValues[1])
        }
        SPLIT_RAR_PART.matchEntire(trimmed)?.let {
            return it.groupValues[1].ifBlank { "archive" }
        }

        for ((suffix, _) in COMPOUND_SUFFIXES) {
            if (lower.endsWith(suffix) && trimmed.length > suffix.length) {
                return trimmed.dropLast(suffix.length)
            }
        }

        val dot = trimmed.lastIndexOf('.')
        return if (dot > 0) trimmed.substring(0, dot) else trimmed
    }

    fun singleStreamInnerFileName(archiveName: String): String {
        val stripped = stripArchiveExtension(archiveName)
        return if (stripped != archiveName && stripped.isNotBlank()) {
            stripped
        } else {
            "${archiveName}_unpacked.bin"
        }
    }

    /**
     * Resolves ordered split-volume filenames in the same parent folder when opening or extracting
     * a multi-part archive (e.g., `.zip` + `.z01/.z02`, `.zip.001/.zip.002`, `.7z.001/.7z.002`,
     * `.part1.rar/.part2.rar`, `.rar/.r00/.r01`).
     */
    fun discoverSplitVolumeNames(
        siblingNames: List<String>,
        selectedName: String,
        format: ArchiveFormat
    ): List<String> {
        val byLower = siblingNames.associateBy { it.lowercase(Locale.US) }
        val lowerSel = selectedName.lowercase(Locale.US)

        when (format) {
            ArchiveFormat.SEVEN_Z -> {
                val numbered = SPLIT_7Z_NUMBERED.matchEntire(lowerSel)
                if (numbered != null) {
                    val baseLower = numbered.groupValues[1]
                    return siblingNames.mapNotNull { candidate ->
                        val m = SPLIT_7Z_NUMBERED.matchEntire(candidate.lowercase(Locale.US))
                        if (m != null && m.groupValues[1] == baseLower) {
                            (m.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) to candidate
                        } else {
                            null
                        }
                    }.sortedBy { it.first }.map { it.second }
                }
            }
            ArchiveFormat.ZIP -> {
                val numbered = SPLIT_ZIP_NUMBERED.matchEntire(lowerSel)
                if (numbered != null) {
                    val baseLower = numbered.groupValues[1]
                    return siblingNames.mapNotNull { candidate ->
                        val m = SPLIT_ZIP_NUMBERED.matchEntire(candidate.lowercase(Locale.US))
                        if (m != null && m.groupValues[1] == baseLower) {
                            (m.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) to candidate
                        } else {
                            null
                        }
                    }.sortedBy { it.first }.map { it.second }
                }
                val zPart = SPLIT_ZIP_Z_EXT.matchEntire(lowerSel)
                val stemLower = zPart?.groupValues?.get(1)
                    ?: if (lowerSel.endsWith(".zip")) lowerSel.dropLast(4) else null
                if (stemLower != null) {
                    val parts = siblingNames.mapNotNull { candidate ->
                        val m = SPLIT_ZIP_Z_EXT.matchEntire(candidate.lowercase(Locale.US))
                        if (m != null && m.groupValues[1] == stemLower) {
                            (m.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) to candidate
                        } else {
                            null
                        }
                    }.sortedBy { it.first }.map { it.second }
                    val mainZip = byLower["$stemLower.zip"]
                    if (parts.isNotEmpty() && mainZip != null) {
                        return parts + mainZip
                    }
                }
            }
            ArchiveFormat.RAR -> {
                val partMatch = SPLIT_RAR_PART.matchEntire(lowerSel)
                if (partMatch != null) {
                    val stemLower = partMatch.groupValues[1]
                    return siblingNames.mapNotNull { candidate ->
                        val m = SPLIT_RAR_PART.matchEntire(candidate.lowercase(Locale.US))
                        if (m != null && m.groupValues[1] == stemLower) {
                            (m.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) to candidate
                        } else {
                            null
                        }
                    }.sortedBy { it.first }.map { it.second }
                }
                val rExt = SPLIT_RAR_R_EXT.matchEntire(lowerSel)
                val stemLower = rExt?.groupValues?.get(1)
                    ?: if (lowerSel.endsWith(".rar")) lowerSel.dropLast(4) else null
                if (stemLower != null) {
                    val mainRar = byLower["$stemLower.rar"]
                    val rParts = siblingNames.mapNotNull { candidate ->
                        val m = SPLIT_RAR_R_EXT.matchEntire(candidate.lowercase(Locale.US))
                        if (m != null && m.groupValues[1] == stemLower) {
                            (m.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) to candidate
                        } else {
                            null
                        }
                    }.sortedBy { it.first }.map { it.second }
                    if (mainRar != null && rParts.isNotEmpty()) {
                        return listOf(mainRar) + rParts
                    }
                }
            }
            else -> Unit
        }
        return listOf(selectedName)
    }

    /**
     * Resolves the canonical entry-point volume filename to pass to Zip4j/libarchive/7-Zip for split sets
     * (e.g., if user taps `backup.z01` -> returns `backup.zip`; `archive.part2.rar` -> `archive.part1.rar`).
     */
    fun resolvePrimaryVolumeName(
        siblingNames: List<String>,
        selectedName: String,
        format: ArchiveFormat
    ): String {
        val volumes = discoverSplitVolumePaths(siblingNames, selectedName, format)
        if (volumes.isEmpty()) return selectedName
        return when (format) {
            ArchiveFormat.ZIP -> {
                val lowerSel = selectedName.lowercase(Locale.US)
                if (SPLIT_ZIP_NUMBERED.matches(lowerSel)) volumes.first() else volumes.last()
            }
            ArchiveFormat.SEVEN_Z, ArchiveFormat.RAR -> volumes.first()
            else -> selectedName
        }
    }

    private fun discoverSplitVolumePaths(
        siblingNames: List<String>,
        selectedName: String,
        format: ArchiveFormat
    ): List<String> = discoverSplitVolumeNames(siblingNames, selectedName, format)
}
