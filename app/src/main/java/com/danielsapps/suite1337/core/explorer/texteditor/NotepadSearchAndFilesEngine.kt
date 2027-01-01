package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.tools.MyersDiffResult
import com.danielsapps.suite1337.core.explorer.tools.MyersLineDiffEngine
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

enum class NotepadSearchMode {
    NORMAL,
    EXTENDED,
    REGEX
}

data class NotepadSearchOptions(
    val query: String,
    val replace: String = "",
    val mode: NotepadSearchMode = NotepadSearchMode.NORMAL,
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
    val wrapAround: Boolean = true,
    val dotMatchesNewline: Boolean = false,
    val inSelectionOnly: Boolean = false,
    val selectionRange: IntRange? = null
)

data class NotepadSearchHit(
    val tabId: String,
    val fileLabel: String,
    val mountId: String?,
    val path: String?,
    val startOffset: Int,
    val endOffset: Int,
    val lineIndex: Int,
    val column: Int,
    val matchText: String,
    val lineSnippet: String
)

data class StyleMark(
    val slot: Int, // 1..5
    val startOffset: Int,
    val endOffset: Int
)

class NotepadStyleMarkStore {
    private val marks = ArrayList<StyleMark>()

    fun all(): List<StyleMark> = synchronized(marks) { marks.toList() }

    fun marksForRange(start: Int, end: Int): List<StyleMark> = synchronized(marks) {
        marks.filter { it.endOffset > start && it.startOffset < end }
    }

    fun markAll(
        buffer: PieceTableTextBuffer,
        options: NotepadSearchOptions,
        slot: Int,
        bookmarkMatchedLines: Boolean = false
    ): Pair<Int, Set<Int>> {
        val safeSlot = slot.coerceIn(1, 5)
        val hits = NotepadSearchAndFilesEngine.findAllMatches(buffer, options, tabId = "", fileLabel = "")
        val markedLines = LinkedHashSet<Int>()
        synchronized(marks) {
            for (h in hits) {
                marks.add(StyleMark(safeSlot, h.startOffset, h.endOffset))
                if (bookmarkMatchedLines) markedLines.add(h.lineIndex)
            }
        }
        return hits.size to markedLines
    }

    fun clearSlot(slot: Int) = synchronized(marks) {
        marks.removeAll { it.slot == slot }
    }

    fun clearAll() = synchronized(marks) { marks.clear() }

    fun extractMarkedText(buffer: PieceTableTextBuffer, slotFilter: Int? = null): String {
        val selected = synchronized(marks) {
            marks.filter { slotFilter == null || it.slot == slotFilter }
                .sortedBy { it.startOffset }
        }
        if (selected.isEmpty()) return ""
        return selected.map { buffer.readRange(it.startOffset, it.endOffset) }.joinToString("\n")
    }
}

object NotepadBookmarkOps {
    fun toggle(bookmarks: Set<Int>, line: Int): Set<Int> {
        val next = LinkedHashSet(bookmarks)
        if (!next.add(line)) next.remove(line)
        return next
    }

    fun next(bookmarks: Set<Int>, currentLine: Int, lineCount: Int): Int? {
        if (bookmarks.isEmpty() || lineCount <= 0) return null
        val sorted = bookmarks.filter { it in 0 until lineCount }.sorted()
        if (sorted.isEmpty()) return null
        return sorted.firstOrNull { it > currentLine } ?: sorted.first()
    }

    fun prev(bookmarks: Set<Int>, currentLine: Int, lineCount: Int): Int? {
        if (bookmarks.isEmpty() || lineCount <= 0) return null
        val sorted = bookmarks.filter { it in 0 until lineCount }.sorted()
        if (sorted.isEmpty()) return null
        return sorted.lastOrNull { it < currentLine } ?: sorted.last()
    }

    fun inverse(bookmarks: Set<Int>, lineCount: Int): Set<Int> {
        val out = LinkedHashSet<Int>()
        for (i in 0 until lineCount.coerceAtLeast(0)) {
            if (i !in bookmarks) out.add(i)
        }
        return out
    }

    fun copyBookmarkedLines(buffer: PieceTableTextBuffer, bookmarks: Set<Int>): String =
        bookmarks.filter { it in 0 until buffer.lineCount }.sorted()
            .joinToString("\n") { buffer.getLine(it) }

    fun cutBookmarkedLines(buffer: PieceTableTextBuffer, bookmarks: Set<Int>): Pair<String, Set<Int>> {
        val copied = copyBookmarkedLines(buffer, bookmarks)
        removeLinesMatching(buffer) { it in bookmarks }
        return copied to emptySet()
    }

    fun removeBookmarkedLines(buffer: PieceTableTextBuffer, bookmarks: Set<Int>) {
        removeLinesMatching(buffer) { it in bookmarks }
    }

    fun removeUnmarkedLines(buffer: PieceTableTextBuffer, bookmarks: Set<Int>) {
        removeLinesMatching(buffer) { it !in bookmarks }
    }

    private fun removeLinesMatching(buffer: PieceTableTextBuffer, predicate: (Int) -> Boolean) {
        if (buffer.isLargeFileReadOnly) return
        val kept = ArrayList<String>()
        for (i in 0 until buffer.lineCount) {
            if (!predicate(i)) kept.add(buffer.getLine(i))
        }
        buffer.replaceEntireText(kept.joinToString("\n"))
    }
}

data class GlobMaskFilter(
    val includeRegexes: List<Regex>,
    val excludeRegexes: List<Regex>
) {
    fun matches(fileName: String): Boolean {
        if (excludeRegexes.any { it.matches(fileName) }) return false
        return includeRegexes.isEmpty() || includeRegexes.any { it.matches(fileName) }
    }
}

data class BatchReplaceFilePreview(
    val mountId: String,
    val path: String,
    val fileName: String,
    val matchCount: Int,
    val encoding: NotepadEncoding,
    val lineEnding: NotepadLineEnding,
    val replacedText: String,
    val diffResult: MyersDiffResult
)

data class BatchReplaceOutcome(
    val filesUpdated: Int,
    val totalReplacements: Int,
    val failures: List<String>
)

/**
 * Pure-Kotlin 3-mode (*Normal*, *Extended*, *Regular Expression*) search & replace engine with
 * Notepad++ `\U`/`\L`/`\E`/`\u`/`\l` replacement case modifiers and async *Find in Files*.
 */
object NotepadSearchAndFilesEngine {

    fun parseExtendedEscapes(raw: String): String {
        if (raw.indexOf('\\') < 0) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '0' -> { sb.append('\u0000'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'x' -> {
                        val hex = if (i + 3 < raw.length) raw.substring(i + 2, i + 4) else null
                        val code = hex?.toIntOrNull(16)
                        if (code != null) { sb.append(code.toChar()); i += 4 } else { sb.append(ch); i++ }
                    }
                    'u' -> {
                        val hex = if (i + 5 < raw.length) raw.substring(i + 2, i + 6) else null
                        val code = hex?.toIntOrNull(16)
                        if (code != null) { sb.append(code.toChar()); i += 6 } else { sb.append(ch); i++ }
                    }
                    else -> { sb.append(ch).append(next); i += 2 }
                }
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }

    fun expandRegexReplacement(template: String, match: MatchResult): String {
        val sb = StringBuilder(template.length + match.value.length)
        var persistentUpper = false
        var persistentLower = false
        var nextCharUpper = false
        var nextCharLower = false

        fun emitStyled(segment: String) {
            for (c in segment) {
                val outChar = when {
                    nextCharUpper -> { nextCharUpper = false; c.uppercaseChar() }
                    nextCharLower -> { nextCharLower = false; c.lowercaseChar() }
                    persistentUpper -> c.uppercaseChar()
                    persistentLower -> c.lowercaseChar()
                    else -> c
                }
                sb.append(outChar)
            }
        }

        var i = 0
        while (i < template.length) {
            val ch = template[i]
            if (ch == '\\' && i + 1 < template.length) {
                when (val next = template[i + 1]) {
                    'U' -> { persistentUpper = true; persistentLower = false; i += 2 }
                    'L' -> { persistentLower = true; persistentUpper = false; i += 2 }
                    'E' -> { persistentUpper = false; persistentLower = false; nextCharUpper = false; nextCharLower = false; i += 2 }
                    'u' -> {
                        val hex = if (i + 5 < template.length) template.substring(i + 2, i + 6) else null
                        val code = hex?.toIntOrNull(16)
                        if (code != null && hex.all { it.digitToIntOrNull(16) != null }) {
                            emitStyled(code.toChar().toString()); i += 6
                        } else {
                            nextCharUpper = true; nextCharLower = false; i += 2
                        }
                    }
                    'l' -> { nextCharLower = true; nextCharUpper = false; i += 2 }
                    'n' -> { emitStyled("\n"); i += 2 }
                    'r' -> { emitStyled("\r"); i += 2 }
                    't' -> { emitStyled("\t"); i += 2 }
                    '0' -> { emitStyled("\u0000"); i += 2 }
                    '\\' -> { emitStyled("\\"); i += 2 }
                    'x' -> {
                        val hex = if (i + 3 < template.length) template.substring(i + 2, i + 4) else null
                        val code = hex?.toIntOrNull(16)
                        if (code != null) { emitStyled(code.toChar().toString()); i += 4 } else { emitStyled("\\x"); i += 2 }
                    }
                    else -> { emitStyled(next.toString()); i += 2 }
                }
            } else if (ch == '$' && i + 1 < template.length) {
                val next = template[i + 1]
                when {
                    next == '$' -> { emitStyled("$"); i += 2 }
                    next.isDigit() -> {
                        val gIdx = next.digitToInt()
                        emitStyled(match.groupValues.getOrElse(gIdx) { "" })
                        i += 2
                    }
                    next == '{' -> {
                        val close = template.indexOf('}', i + 2)
                        if (close > i + 2) {
                            val name = template.substring(i + 2, close)
                            val named = runCatching { match.groups[name]?.value }.getOrNull().orEmpty()
                            emitStyled(named)
                            i = close + 1
                        } else {
                            emitStyled("$"); i++
                        }
                    }
                    else -> { emitStyled("$"); i++ }
                }
            } else {
                emitStyled(ch.toString()); i++
            }
        }
        return sb.toString()
    }

    private fun compilePattern(options: NotepadSearchOptions): Regex? {
        if (options.query.isEmpty()) return null
        val regexOpts = LinkedHashSet<RegexOption>()
        if (!options.caseSensitive) regexOpts.add(RegexOption.IGNORE_CASE)
        if (options.mode == NotepadSearchMode.REGEX && options.dotMatchesNewline) regexOpts.add(RegexOption.DOT_MATCHES_ALL)

        val core = when (options.mode) {
            NotepadSearchMode.NORMAL -> Regex.escape(options.query)
            NotepadSearchMode.EXTENDED -> Regex.escape(NotepadEncodingEngine.normalizeToLf(parseExtendedEscapes(options.query)))
            NotepadSearchMode.REGEX -> options.query
        }
        val wrapped = if (options.wholeWord && options.mode != NotepadSearchMode.REGEX) "\\b$core\\b" else core
        return runCatching { Regex(wrapped, regexOpts) }.getOrNull()
    }

    fun findAllMatches(
        buffer: PieceTableTextBuffer,
        options: NotepadSearchOptions,
        tabId: String,
        fileLabel: String,
        mountId: String? = null,
        path: String? = null,
        maxHits: Int = 20_000
    ): List<NotepadSearchHit> {
        val regex = compilePattern(options) ?: return emptyList()
        val fullText = buffer.exportAllText()
        val startBound = if (options.inSelectionOnly && options.selectionRange != null) {
            options.selectionRange.first.coerceIn(0, fullText.length)
        } else 0
        val endBound = if (options.inSelectionOnly && options.selectionRange != null) {
            (options.selectionRange.last + 1).coerceIn(startBound, fullText.length)
        } else fullText.length
        val scopedText = fullText.substring(startBound, endBound)
        val out = ArrayList<NotepadSearchHit>()
        for (m in regex.findAll(scopedText)) {
            if (out.size >= maxHits) break
            val absStart = startBound + m.range.first
            val absEnd = startBound + m.range.last + 1
            val lc = buffer.offsetToLineCol(absStart)
            val lineText = buffer.getLine(lc.line)
            out.add(
                NotepadSearchHit(
                    tabId = tabId,
                    fileLabel = fileLabel,
                    mountId = mountId,
                    path = path,
                    startOffset = absStart,
                    endOffset = absEnd,
                    lineIndex = lc.line,
                    column = lc.col,
                    matchText = m.value,
                    lineSnippet = if (lineText.length > 220) lineText.substring(0, 220) else lineText
                )
            )
            if (m.range.isEmpty()) continue
        }
        return out
    }

    fun countMatches(buffer: PieceTableTextBuffer, options: NotepadSearchOptions): Int =
        findAllMatches(buffer, options, tabId = "", fileLabel = "", maxHits = 200_000).size

    fun replaceSingleMatch(
        buffer: PieceTableTextBuffer,
        hit: NotepadSearchHit,
        options: NotepadSearchOptions
    ): Boolean {
        if (buffer.isLargeFileReadOnly) return false
        val replacement = computeReplacementForRange(buffer.readRange(hit.startOffset, hit.endOffset), options)
        buffer.replaceRange(hit.startOffset, hit.endOffset - hit.startOffset, replacement)
        return true
    }

    fun replaceAllMatches(buffer: PieceTableTextBuffer, options: NotepadSearchOptions): Int {
        if (buffer.isLargeFileReadOnly) return 0
        val regex = compilePattern(options) ?: return 0
        val fullText = buffer.exportAllText()
        val startBound = if (options.inSelectionOnly && options.selectionRange != null) options.selectionRange.first.coerceIn(0, fullText.length) else 0
        val endBound = if (options.inSelectionOnly && options.selectionRange != null) (options.selectionRange.last + 1).coerceIn(startBound, fullText.length) else fullText.length
        val target = fullText.substring(startBound, endBound)
        var count = 0
        val replaced = regex.replace(target) { m ->
            count++
            when (options.mode) {
                NotepadSearchMode.NORMAL -> options.replace
                NotepadSearchMode.EXTENDED -> NotepadEncodingEngine.normalizeToLf(parseExtendedEscapes(options.replace))
                NotepadSearchMode.REGEX -> expandRegexReplacement(options.replace, m)
            }
        }
        if (count > 0) {
            buffer.replaceRange(startBound, endBound - startBound, replaced)
        }
        return count
    }

    private fun computeReplacementForRange(matchedText: String, options: NotepadSearchOptions): String =
        when (options.mode) {
            NotepadSearchMode.NORMAL -> options.replace
            NotepadSearchMode.EXTENDED -> NotepadEncodingEngine.normalizeToLf(parseExtendedEscapes(options.replace))
            NotepadSearchMode.REGEX -> {
                val regex = compilePattern(options) ?: return options.replace
                val m = regex.find(matchedText) ?: return options.replace
                expandRegexReplacement(options.replace, m)
            }
        }

    fun parseGlobMasks(rawMasks: String): GlobMaskFilter {
        val includes = ArrayList<Regex>()
        val excludes = ArrayList<Regex>()
        rawMasks.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
            if (token.startsWith("!")) {
                excludes.add(globToRegex(token.substring(1).trim()))
            } else {
                includes.add(globToRegex(token))
            }
        }
        return GlobMaskFilter(includes, excludes)
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '+', '|', '^', '$', '[', ']', '{', '}', '\\' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    suspend fun searchFolder(
        fs: ExplorerFileSystem,
        rootPath: String,
        mountId: String,
        options: NotepadSearchOptions,
        includeSubfolders: Boolean,
        maskFilter: GlobMaskFilter,
        registry: UnifiedEditConversionRegistry? = null,
        maxFileBytes: Long = 8L * 1024L * 1024L,
        onHitBatch: ((List<NotepadSearchHit>) -> Unit)? = null
    ): List<NotepadSearchHit> = withContext(Dispatchers.IO) {
        val regex = compilePattern(options) ?: return@withContext emptyList()
        val jobId = "find_in_files_${UUID.randomUUID().toString().take(8)}"
        val paused = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        var lastPublishMs = 0L

        fun publish(state: EditConversionJobState, done: Int, total: Int, hitsCount: Int, active: String, force: Boolean = false) {
            val reg = registry ?: return
            val now = System.currentTimeMillis()
            if (!force && now - lastPublishMs < 500L) return
            lastPublishMs = now
            val pct = if (total > 0) ((done * 100) / total).coerceIn(0, 100) else 0
            reg.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FIND_IN_FILES,
                    rootLabel = rootPath.substringAfterLast('/').ifBlank { rootPath },
                    activePath = active,
                    state = state,
                    delayReason = if (state == EditConversionJobState.PAUSED) EditConversionDelayReason.USER_PAUSED else EditConversionDelayReason.NONE,
                    percent = pct,
                    unitsDone = done,
                    unitsTotal = total,
                    itemsDone = hitsCount,
                    itemsTotal = hitsCount
                )
            )
        }

        registry?.register(
            EditConversionJobItem(jobId = jobId, kind = EditConversionKind.FIND_IN_FILES, rootLabel = rootPath, state = EditConversionJobState.RUNNING),
            object : EditConversionJobActions {
                override fun pause() { paused.set(true); publish(EditConversionJobState.PAUSED, 0, 0, 0, rootPath, force = true) }
                override fun resume() { paused.set(false) }
                override fun cancel() { cancelled.set(true) }
                override fun retry() {}
            }
        )

        val candidateFiles = ArrayList<Pair<String, String>>() // path to name
        val stack = ArrayDeque<String>()
        stack.addLast(rootPath)
        while (stack.isNotEmpty() && !cancelled.get()) {
            coroutineContext.ensureActive()
            val dir = stack.removeLast()
            val nodes = runCatching { fs.listDirectory(dir, includeHidden = false) }.getOrDefault(emptyList())
            for (node in nodes) {
                if (node.isDirectory) {
                    if (includeSubfolders) stack.addLast(node.path)
                } else if (node.sizeBytes <= maxFileBytes && maskFilter.matches(node.name)) {
                    candidateFiles.add(node.path to node.name)
                }
            }
        }

        val allHits = ArrayList<NotepadSearchHit>()
        for ((idx, pair) in candidateFiles.withIndex()) {
            while (paused.get() && !cancelled.get()) delay(150L)
            if (cancelled.get()) break
            coroutineContext.ensureActive()
            val (filePath, fileName) = pair
            publish(EditConversionJobState.RUNNING, idx, candidateFiles.size, allHits.size, filePath)
            val bytes = runCatching { fs.openInputStream(filePath).use { it.readBytes() } }.getOrNull() ?: continue
            val det = NotepadEncodingEngine.detect(bytes, bytes.size)
            if (det.isLikelyBinary) continue
            val buf = PieceTableTextBuffer.fromBytes(bytes, det.encoding)
            val hits = findAllMatches(buf, options, tabId = "file:$mountId:$filePath", fileLabel = fileName, mountId = mountId, path = filePath, maxHits = 2_000)
            buf.close()
            if (hits.isNotEmpty()) {
                allHits.addAll(hits)
                onHitBatch?.invoke(hits)
            }
            if (allHits.size >= 25_000) break
        }
        val finalState = if (cancelled.get()) EditConversionJobState.CANCELLED else EditConversionJobState.COMPLETED
        publish(finalState, candidateFiles.size, candidateFiles.size, allHits.size, "", force = true)
        allHits
    }

    suspend fun buildBatchReplacePreviews(
        fs: ExplorerFileSystem,
        mountId: String,
        targetPaths: List<String>,
        options: NotepadSearchOptions
    ): List<BatchReplaceFilePreview> = withContext(Dispatchers.IO) {
        val previews = ArrayList<BatchReplaceFilePreview>()
        for (path in targetPaths.distinct()) {
            coroutineContext.ensureActive()
            val bytes = runCatching { fs.openInputStream(path).use { it.readBytes() } }.getOrNull() ?: continue
            val det = NotepadEncodingEngine.detect(bytes, bytes.size)
            if (det.isLikelyBinary) continue
            val buf = PieceTableTextBuffer.fromBytes(bytes, det.encoding)
            val original = buf.exportAllText()
            val replacedCount = replaceAllMatches(buf, options)
            if (replacedCount > 0) {
                val updated = buf.exportAllText()
                val diff = MyersLineDiffEngine.diffTexts(original, updated)
                previews.add(
                    BatchReplaceFilePreview(
                        mountId = mountId,
                        path = path,
                        fileName = path.substringAfterLast('/'),
                        matchCount = replacedCount,
                        encoding = det.encoding,
                        lineEnding = det.lineEnding,
                        replacedText = updated,
                        diffResult = diff
                    )
                )
            }
            buf.close()
        }
        previews
    }

    suspend fun applyConfirmedBatchReplace(
        fs: ExplorerFileSystem,
        previews: List<BatchReplaceFilePreview>,
        registry: UnifiedEditConversionRegistry? = null
    ): BatchReplaceOutcome = withContext(Dispatchers.IO) {
        val jobId = "replace_in_files_${UUID.randomUUID().toString().take(8)}"
        var filesUpdated = 0
        var totalReplacements = 0
        val failures = ArrayList<String>()
        for ((idx, item) in previews.withIndex()) {
            coroutineContext.ensureActive()
            registry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FIND_IN_FILES,
                    rootLabel = item.fileName,
                    activePath = item.path,
                    state = EditConversionJobState.RUNNING,
                    percent = ((idx * 100) / previews.size.coerceAtLeast(1)).coerceIn(0, 100),
                    unitsDone = idx,
                    unitsTotal = previews.size,
                    itemsDone = totalReplacements,
                    itemsTotal = previews.sumOf { it.matchCount }
                )
            )
            val buf = PieceTableTextBuffer.fromText(item.replacedText, item.encoding, item.lineEnding)
            runCatching { buf.saveAtomically(fs, item.path) }
                .onSuccess {
                    filesUpdated++
                    totalReplacements += item.matchCount
                }
                .onFailure { failures.add("${item.fileName}: ${it.message ?: "Write failed"}") }
            buf.close()
        }
        registry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FIND_IN_FILES,
                rootLabel = "${filesUpdated}/${previews.size}",
                state = if (failures.isEmpty()) EditConversionJobState.COMPLETED else EditConversionJobState.FAILED,
                percent = 100,
                unitsDone = filesUpdated,
                unitsTotal = previews.size,
                itemsDone = totalReplacements,
                itemsTotal = previews.sumOf { it.matchCount },
                failedItems = failures.size,
                errorDetail = failures.firstOrNull()
            )
        )
        BatchReplaceOutcome(filesUpdated, totalReplacements, failures)
    }
}
