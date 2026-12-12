package com.danielsapps.suite1337.core.explorer.tools

import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.music.tags.AudioTagCodec
import com.danielsapps.suite1337.data.local.ExplorerRenameBatchEntity
import com.danielsapps.suite1337.data.local.ExplorerRenameHistoryDao
import com.danielsapps.suite1337.data.local.ExplorerRenameItemEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.PatternSyntaxException

enum class RenameCaseTransform {
    UNCHANGED,
    LOWERCASE,
    UPPERCASE,
    TITLE_CASE
}

data class BatchRenameSpec(
    val template: String = "{original}",
    val findPattern: String = "",
    val replacePattern: String = "",
    val useRegex: Boolean = false,
    val caseSensitive: Boolean = false,
    val nameCaseTransform: RenameCaseTransform = RenameCaseTransform.UNCHANGED,
    val extCaseTransform: RenameCaseTransform = RenameCaseTransform.UNCHANGED,
    val counterStart: Int = 1,
    val counterStep: Int = 1
) {
    val referencedMetadataTokens: Set<String>
        get() = buildSet {
            if (template.contains("{exif_date}", ignoreCase = true) ||
                template.contains("{camera}", ignoreCase = true) ||
                template.contains("{width}", ignoreCase = true) ||
                template.contains("{height}", ignoreCase = true)
            ) {
                add("exif")
            }
            if (template.contains("{id3_", ignoreCase = true)) {
                add("id3")
            }
            if (template.contains("{sha256_8}", ignoreCase = true)) {
                add("sha256")
            }
        }
}

data class BatchRenamePreset(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val spec: BatchRenameSpec
)

object BatchRenamePresetCodec {
    private const val FIELD_SEP = "\u001F"

    fun parse(raw: String?): List<BatchRenamePreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence()
            .mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val p = line.split(FIELD_SEP)
                if (p.size < 11) return@mapNotNull null
                val id = p[0].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = p[1].trim().ifBlank { id }
                val spec = BatchRenameSpec(
                    template = p[2].ifEmpty { "{original}" },
                    findPattern = p[3],
                    replacePattern = p[4],
                    useRegex = p[5].toBooleanStrictOrNull() ?: false,
                    caseSensitive = p[6].toBooleanStrictOrNull() ?: false,
                    nameCaseTransform = runCatching { RenameCaseTransform.valueOf(p[7]) }.getOrDefault(RenameCaseTransform.UNCHANGED),
                    extCaseTransform = runCatching { RenameCaseTransform.valueOf(p[8]) }.getOrDefault(RenameCaseTransform.UNCHANGED),
                    counterStart = p[9].toIntOrNull() ?: 1,
                    counterStep = (p[10].toIntOrNull() ?: 1).coerceAtLeast(1)
                )
                BatchRenamePreset(id = id, name = name, spec = spec)
            }
            .distinctBy { it.id }
            .toList()
    }

    fun serialize(presets: List<BatchRenamePreset>): String =
        presets
            .distinctBy { it.id }
            .joinToString("\n") { preset ->
                listOf(
                    clean(preset.id),
                    clean(preset.name),
                    clean(preset.spec.template),
                    clean(preset.spec.findPattern),
                    clean(preset.spec.replacePattern),
                    preset.spec.useRegex.toString(),
                    preset.spec.caseSensitive.toString(),
                    preset.spec.nameCaseTransform.name,
                    preset.spec.extCaseTransform.name,
                    preset.spec.counterStart.toString(),
                    preset.spec.counterStep.toString()
                ).joinToString(FIELD_SEP)
            }

    private fun clean(s: String): String =
        s.replace(FIELD_SEP, " ").replace("\n", " ").replace("\r", " ")
}

data class ProbedFileMetadata(
    val exifDate: String = "",
    val camera: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val id3Artist: String = "",
    val id3Album: String = "",
    val id3Title: String = "",
    val id3Track: String = "",
    val sha256Prefix8: String = ""
)

enum class RenamePreviewStatus {
    OK,
    UNCHANGED,
    DUPLICATE_TARGET,
    EXISTS_IN_FOLDER,
    INVALID_NAME
}

data class BatchRenamePreviewItem(
    val node: ExplorerNode,
    val proposedName: String,
    val status: RenamePreviewStatus
)

data class BatchRenamePlan(
    val items: List<BatchRenamePreviewItem>,
    val regexError: String? = null
) {
    val conflictCount: Int
        get() = items.count {
            it.status == RenamePreviewStatus.DUPLICATE_TARGET ||
                it.status == RenamePreviewStatus.EXISTS_IN_FOLDER ||
                it.status == RenamePreviewStatus.INVALID_NAME
        }

    val actionableCount: Int
        get() = items.count { it.status == RenamePreviewStatus.OK }

    val canApply: Boolean
        get() = regexError == null && conflictCount == 0 && actionableCount > 0
}

data class BatchRenameApplyResult(
    val batchId: String?,
    val renamedCount: Int,
    val failures: List<Pair<String, String>> = emptyList()
)

/**
 * Pure-Kotlin metadata probe + regex/template batch rename planner + cycle-safe 2-phase executor
 * with Room-backed 1-tap Undo across **any** [ExplorerFileSystem].
 */
object BatchRenameStudioEngine {

    val SUPPORTED_TOKENS: List<String> = listOf(
        "{original}", "{name}", "{ext}", "{001}", "{date}", "{time}",
        "{exif_date}", "{camera}", "{width}x{height}",
        "{id3_artist}", "{id3_album}", "{id3_title}", "{id3_track}", "{sha256_8}"
    )

    private val COUNTER_TOKEN_REGEX = Regex("""\{(0+)(\d*)\}""")
    private val INVALID_FILENAME_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|', '\u0000')
    private const val MAX_METADATA_HEADER_BYTES = 128 * 1024

    fun computePlan(
        nodes: List<ExplorerNode>,
        spec: BatchRenameSpec,
        existingSiblingNames: Set<String> = emptySet(),
        metadataByPath: Map<String, ProbedFileMetadata> = emptyMap()
    ): BatchRenamePlan {
        val compiledRegex = if (spec.useRegex && spec.findPattern.isNotEmpty()) {
            try {
                val options = if (spec.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
                Regex(spec.findPattern, options)
            } catch (e: PatternSyntaxException) {
                return BatchRenamePlan(
                    items = nodes.map { BatchRenamePreviewItem(it, it.name, RenamePreviewStatus.UNCHANGED) },
                    regexError = e.description ?: e.message ?: "Invalid regex"
                )
            }
        } else {
            null
        }

        val sourceNamesLower = nodes.mapTo(HashSet()) { it.name.lowercase(Locale.US) }
        val nonSelectedSiblingsLower = existingSiblingNames
            .asSequence()
            .map { it.lowercase(Locale.US) }
            .filterNot { it in sourceNamesLower }
            .toHashSet()

        val rawProposed = nodes.mapIndexed { index, node ->
            val counterValue = spec.counterStart + index * spec.counterStep.coerceAtLeast(1)
            val meta = metadataByPath[node.path] ?: ProbedFileMetadata()
            val candidate = buildProposedName(
                node = node,
                spec = spec,
                compiledRegex = compiledRegex,
                counterValue = counterValue,
                meta = meta
            )
            node to candidate
        }

        val targetCountsLower = HashMap<String, Int>()
        rawProposed.forEach { (_, proposed) ->
            val key = proposed.lowercase(Locale.US)
            targetCountsLower[key] = (targetCountsLower[key] ?: 0) + 1
        }

        val previewItems = rawProposed.map { (node, proposed) ->
            val status = when {
                !isSafeFilename(proposed) -> RenamePreviewStatus.INVALID_NAME
                proposed == node.name -> RenamePreviewStatus.UNCHANGED
                (targetCountsLower[proposed.lowercase(Locale.US)] ?: 0) > 1 -> RenamePreviewStatus.DUPLICATE_TARGET
                proposed.lowercase(Locale.US) in nonSelectedSiblingsLower -> RenamePreviewStatus.EXISTS_IN_FOLDER
                else -> RenamePreviewStatus.OK
            }
            BatchRenamePreviewItem(node = node, proposedName = proposed, status = status)
        }
        return BatchRenamePlan(items = previewItems)
    }

    internal fun buildProposedName(
        node: ExplorerNode,
        spec: BatchRenameSpec,
        compiledRegex: Regex?,
        counterValue: Int,
        meta: ProbedFileMetadata
    ): String {
        val originalName = node.name
        val (origStem, origExt) = splitStemAndExt(originalName, node.isDirectory)

        val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val timeFmt = SimpleDateFormat("HHmmss", Locale.US)
        val tsDate = Date(if (node.lastModifiedMs > 0L) node.lastModifiedMs else System.currentTimeMillis())

        val dimensions = if (meta.width > 0 && meta.height > 0) "${meta.width}x${meta.height}" else ""
        val effectiveTemplate = spec.template.ifBlank { "{original}" }

        var expanded = effectiveTemplate
            .replace("{original}", origStem, ignoreCase = true)
            .replace("{name}", origStem, ignoreCase = true)
            .replace("{ext}", origExt, ignoreCase = true)
            .replace("{date}", dateFmt.format(tsDate), ignoreCase = true)
            .replace("{time}", timeFmt.format(tsDate), ignoreCase = true)
            .replace("{exif_date}", sanitizeTokenValue(meta.exifDate), ignoreCase = true)
            .replace("{camera}", sanitizeTokenValue(meta.camera), ignoreCase = true)
            .replace("{width}x{height}", dimensions, ignoreCase = true)
            .replace("{width}", if (meta.width > 0) meta.width.toString() else "", ignoreCase = true)
            .replace("{height}", if (meta.height > 0) meta.height.toString() else "", ignoreCase = true)
            .replace("{id3_artist}", sanitizeTokenValue(meta.id3Artist), ignoreCase = true)
            .replace("{id3_album}", sanitizeTokenValue(meta.id3Album), ignoreCase = true)
            .replace("{id3_title}", sanitizeTokenValue(meta.id3Title), ignoreCase = true)
            .replace("{id3_track}", sanitizeTokenValue(meta.id3Track), ignoreCase = true)
            .replace("{sha256_8}", meta.sha256Prefix8, ignoreCase = true)

        expanded = COUNTER_TOKEN_REGEX.replace(expanded) { match ->
            val width = match.groupValues[1].length + match.groupValues[2].length
            counterValue.toString().padStart(width.coerceAtLeast(1), '0')
        }

        if (spec.findPattern.isNotEmpty()) {
            expanded = if (compiledRegex != null) {
                runCatching { compiledRegex.replace(expanded, spec.replacePattern) }.getOrDefault(expanded)
            } else {
                expanded.replace(spec.findPattern, spec.replacePattern, ignoreCase = !spec.caseSensitive)
            }
        }

        val casedStem = applyCase(expanded.trim(), spec.nameCaseTransform)
        val casedExt = applyCase(origExt, spec.extCaseTransform)
        val templateIncludesExt = effectiveTemplate.contains("{ext}", ignoreCase = true)
        return when {
            node.isDirectory || origExt.isEmpty() || templateIncludesExt -> casedStem
            else -> if (casedExt.isEmpty()) casedStem else "$casedStem.$casedExt"
        }
    }

    private fun splitStemAndExt(name: String, isDirectory: Boolean): Pair<String, String> {
        if (isDirectory) return name to ""
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return name to ""
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    private fun applyCase(text: String, transform: RenameCaseTransform): String = when (transform) {
        RenameCaseTransform.UNCHANGED -> text
        RenameCaseTransform.LOWERCASE -> text.lowercase(Locale.US)
        RenameCaseTransform.UPPERCASE -> text.uppercase(Locale.US)
        RenameCaseTransform.TITLE_CASE -> text.split(Regex("([\\s_\\-]+)"))
            .joinToString("") { token ->
                if (token.isEmpty()) "" else token.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }
            }
    }

    private fun sanitizeTokenValue(value: String): String {
        if (value.isBlank()) return ""
        val sb = StringBuilder(value.length)
        for (ch in value.trim()) {
            if (ch !in INVALID_FILENAME_CHARS && ch.code >= 32) {
                sb.append(ch)
            } else {
                sb.append('_')
            }
        }
        return sb.toString().trim()
    }

    fun isSafeFilename(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return false
        if (trimmed.length > 255) return false
        return trimmed.none { it in INVALID_FILENAME_CHARS }
    }

    /**
     * Cycle-safe 2-phase rename executor supporting swaps (`a -> b`, `b -> a`) and chains
     * (`1 -> 2`, `2 -> 3`) across any [ExplorerFileSystem], recording the batch in Room for
     * 1-tap Undo.
     */
    suspend fun executeBatchRename(
        fs: ExplorerFileSystem,
        parentPath: String,
        plan: BatchRenamePlan,
        historyDao: ExplorerRenameHistoryDao?,
        summaryLabel: String = "Batch Rename"
    ): BatchRenameApplyResult = withContext(Dispatchers.IO) {
        val actionable = plan.items.filter { it.status == RenamePreviewStatus.OK }
        if (actionable.isEmpty()) {
            return@withContext BatchRenameApplyResult(batchId = null, renamedCount = 0)
        }
        val normParent = ExplorerPathUtils.normalizePath(parentPath)
        val batchToken = UUID.randomUUID().toString().replace("-", "").take(8)
        val batchId = "ren_${System.currentTimeMillis()}_$batchToken"

        val sourceNamesLower = actionable.mapTo(HashSet()) { it.node.name.lowercase(Locale.US) }
        val tempAssignments = LinkedHashMap<String, Pair<BatchRenamePreviewItem, String>>()
        val directAssignments = ArrayList<BatchRenamePreviewItem>()

        actionable.forEachIndexed { idx, item ->
            val targetLower = item.proposedName.lowercase(Locale.US)
            if (targetLower in sourceNamesLower) {
                val tmpName = ".__suite1337_ren_${batchToken}_$idx"
                tempAssignments[item.node.path] = item to tmpName
            } else {
                directAssignments += item
            }
        }

        val completedItems = ArrayList<ExplorerRenameItemEntity>()
        val failures = ArrayList<Pair<String, String>>()
        val stagedMoves = ArrayList<Triple<BatchRenamePreviewItem, String, String>>() // item, tmpPath, tmpName

        // Phase 1a: stage colliding targets to temporary sibling names
        for ((_, pair) in tempAssignments) {
            val (item, tmpName) = pair
            runCatching {
                fs.rename(item.node.path, tmpName)
            }.onSuccess { stagedNode ->
                stagedMoves += Triple(item, stagedNode.path, tmpName)
            }.onFailure { err ->
                failures += item.node.name to (err.message ?: "Rename failed")
            }
        }

        // Phase 1b: execute non-colliding direct renames
        for (item in directAssignments) {
            runCatching {
                fs.rename(item.node.path, item.proposedName)
            }.onSuccess { moved ->
                completedItems += ExplorerRenameItemEntity(
                    batchId = batchId,
                    orderIndex = completedItems.size,
                    oldPath = item.node.path,
                    oldName = item.node.name,
                    newPath = moved.path,
                    newName = moved.name
                )
            }.onFailure { err ->
                failures += item.node.name to (err.message ?: "Rename failed")
            }
        }

        // Phase 2: finalize staged temp names -> proposed target names
        for ((item, tmpPath, _) in stagedMoves) {
            runCatching {
                fs.rename(tmpPath, item.proposedName)
            }.onSuccess { moved ->
                completedItems += ExplorerRenameItemEntity(
                    batchId = batchId,
                    orderIndex = completedItems.size,
                    oldPath = item.node.path,
                    oldName = item.node.name,
                    newPath = moved.path,
                    newName = moved.name
                )
            }.onFailure { err ->
                // Best-effort rollback back to original name so file isn't left at tmpName
                runCatching { fs.rename(tmpPath, item.node.name) }
                failures += item.node.name to (err.message ?: "Rename failed")
            }
        }

        if (completedItems.isNotEmpty() && historyDao != null) {
            runCatching {
                historyDao.insertBatchWithItems(
                    batch = ExplorerRenameBatchEntity(
                        batchId = batchId,
                        mountId = fs.mountId,
                        parentPath = normParent,
                        summaryLabel = summaryLabel.take(80),
                        itemCount = completedItems.size,
                        isUndone = false,
                        createdAtMs = System.currentTimeMillis()
                    ),
                    items = completedItems
                )
                historyDao.pruneOldBatches(keepCount = 100)
            }
        }

        BatchRenameApplyResult(
            batchId = if (completedItems.isNotEmpty()) batchId else null,
            renamedCount = completedItems.size,
            failures = failures
        )
    }

    suspend fun undoBatch(
        fs: ExplorerFileSystem,
        batchId: String,
        historyDao: ExplorerRenameHistoryDao
    ): BatchRenameApplyResult = withContext(Dispatchers.IO) {
        val batch = historyDao.getBatchById(batchId)
            ?: return@withContext BatchRenameApplyResult(batchId = null, renamedCount = 0)
        if (batch.isUndone) {
            return@withContext BatchRenameApplyResult(batchId = batchId, renamedCount = 0)
        }
        val items = historyDao.getItemsForBatch(batchId)
        if (items.isEmpty()) {
            historyDao.markBatchUndone(batchId)
            return@withContext BatchRenameApplyResult(batchId = batchId, renamedCount = 0)
        }

        val currentNamesLower = items.mapTo(HashSet()) { it.newName.lowercase(Locale.US) }
        val undoToken = UUID.randomUUID().toString().replace("-", "").take(8)
        val staged = ArrayList<Pair<ExplorerRenameItemEntity, String>>()
        val direct = ArrayList<ExplorerRenameItemEntity>()

        items.forEachIndexed { idx, item ->
            if (item.oldName.lowercase(Locale.US) in currentNamesLower) {
                runCatching { fs.rename(item.newPath, ".__suite1337_undo_${undoToken}_$idx") }
                    .onSuccess { staged += item to it.path }
            } else {
                direct += item
            }
        }

        var reverted = 0
        val failures = ArrayList<Pair<String, String>>()
        for (item in direct) {
            runCatching { fs.rename(item.newPath, item.oldName) }
                .onSuccess { reverted++ }
                .onFailure { err -> failures += item.newName to (err.message ?: "Undo failed") }
        }
        for ((item, tmpPath) in staged) {
            runCatching { fs.rename(tmpPath, item.oldName) }
                .onSuccess { reverted++ }
                .onFailure { err -> failures += item.newName to (err.message ?: "Undo failed") }
        }

        if (reverted > 0) {
            historyDao.markBatchUndone(batchId)
        }
        BatchRenameApplyResult(batchId = batchId, renamedCount = reverted, failures = failures)
    }

    /**
     * Parses PNG / GIF / JPEG SOF dimensions purely from raw header bytes so JVM tests & non-local
     * mounts work without `BitmapFactory`.
     */
    fun sniffImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24) return null
        // PNG signature + IHDR
        if (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        ) {
            val w = readBeInt32(bytes, 16)
            val h = readBeInt32(bytes, 20)
            return if (w > 0 && h > 0) w to h else null
        }
        // GIF
        if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
            val w = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
            val h = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            return if (w > 0 && h > 0) w to h else null
        }
        // JPEG SOF0/SOF2
        if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8) {
            var pos = 2
            while (pos + 9 < bytes.size) {
                if ((bytes[pos].toInt() and 0xFF) != 0xFF) {
                    pos++
                    continue
                }
                val marker = bytes[pos + 1].toInt() and 0xFF
                if (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) {
                    val h = ((bytes[pos + 5].toInt() and 0xFF) shl 8) or (bytes[pos + 6].toInt() and 0xFF)
                    val w = ((bytes[pos + 7].toInt() and 0xFF) shl 8) or (bytes[pos + 8].toInt() and 0xFF)
                    return if (w > 0 && h > 0) w to h else null
                }
                if (marker == 0xD8 || marker == 0xD9 || marker in 0xD0..0xD7) {
                    pos += 2
                    continue
                }
                if (pos + 4 > bytes.size) break
                val segLen = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
                if (segLen < 2) break
                pos += 2 + segLen
            }
        }
        return null
    }

    private fun readBeInt32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    /**
     * Lazy bounded metadata prober reading EXIF, image dimensions, ID3/FLAC audio tags, and/or
     * streaming SHA-256 strictly for tokens actually referenced in [BatchRenameSpec].
     */
    class MetadataProber {
        private val cache = ConcurrentHashMap<String, ProbedFileMetadata>()

        suspend fun probeIfNeeded(
            fs: ExplorerFileSystem,
            node: ExplorerNode,
            neededGroups: Set<String>
        ): ProbedFileMetadata = withContext(Dispatchers.IO) {
            if (node.isDirectory || neededGroups.isEmpty()) return@withContext ProbedFileMetadata()
            val cacheKey = "${node.mountId}|${node.path}|${node.sizeBytes}|${node.lastModifiedMs}|${neededGroups.sorted()}"
            cache[cacheKey]?.let { return@withContext it }

            var exifDate = ""
            var camera = ""
            var width = 0
            var height = 0
            var artist = ""
            var album = ""
            var title = ""
            var track = ""
            var sha8 = ""

            val needHeader = "exif" in neededGroups || "id3" in neededGroups
            if (needHeader) {
                val headerBytes = runCatching {
                    fs.openInputStream(node.path).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (total < MAX_METADATA_HEADER_BYTES) {
                            val r = input.read(buf, 0, minOf(buf.size, MAX_METADATA_HEADER_BYTES - total))
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            total += r
                        }
                        out.toByteArray()
                    }
                }.getOrDefault(ByteArray(0))

                if (headerBytes.isNotEmpty() && "exif" in neededGroups) {
                    sniffImageDimensions(headerBytes)?.let { (w, h) ->
                        width = w
                        height = h
                    }
                    runCatching {
                        val exif = ExifInterface(ByteArrayInputStream(headerBytes))
                        val dtRaw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                            ?: ""
                        if (dtRaw.length >= 10) {
                            exifDate = dtRaw.take(10).replace(':', '-')
                        }
                        camera = listOfNotNull(
                            exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()?.takeIf { it.isNotEmpty() },
                            exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotEmpty() }
                        ).joinToString(" ")
                        if (width <= 0) width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                        if (height <= 0) height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                    }
                }
                if (headerBytes.isNotEmpty() && "id3" in neededGroups) {
                    runCatching {
                        val tags = AudioTagCodec.readTags(headerBytes, node.extension)
                        artist = tags.artist
                        album = tags.album
                        title = tags.title
                        track = tags.trackNumber
                    }
                }
            }

            if ("sha256" in neededGroups) {
                sha8 = runCatching {
                    val md = MessageDigest.getInstance("SHA-256")
                    fs.openInputStream(node.path).use { input ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            if (r > 0) md.update(buf, 0, r)
                        }
                    }
                    md.digest().take(4).joinToString("") { "%02x".format(it) }
                }.getOrDefault("")
            }

            ProbedFileMetadata(
                exifDate = exifDate,
                camera = camera,
                width = width,
                height = height,
                id3Artist = artist,
                id3Album = album,
                id3Title = title,
                id3Track = track,
                sha256Prefix8 = sha8
            ).also { cache[cacheKey] = it }
        }
    }
}
