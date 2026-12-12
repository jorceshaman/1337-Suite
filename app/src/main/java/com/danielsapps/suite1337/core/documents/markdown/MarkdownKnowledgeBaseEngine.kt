package com.danielsapps.suite1337.core.documents.markdown

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNote
import java.nio.charset.StandardCharsets
import java.util.Locale

data class MarkdownFrontmatter(
    val title: String? = null,
    val tags: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val properties: Map<String, String> = emptyMap(),
    val bodyStartLine: Int = 0
)

data class MarkdownDocumentMeta(
    val frontmatter: MarkdownFrontmatter,
    val inlineTags: List<String>,
    val allTags: List<String>
)

data class WikiLinkRef(
    val raw: String,
    val targetNote: String,
    val headingAnchor: String? = null,
    val displayAlias: String = targetNote,
    val lineNumber: Int = 1
)

data class MarkdownNoteInput(
    val id: String,
    val path: String,
    val fileName: String,
    val content: String,
    val noteId: Long? = null
)

data class MarkdownNoteNode(
    val id: String,
    val path: String,
    val fileName: String,
    val stem: String,
    val title: String,
    val aliases: List<String>,
    val tags: List<String>,
    val outgoingLinks: List<WikiLinkRef>,
    val noteId: Long? = null
)

data class MarkdownBacklinkHit(
    val sourceId: String,
    val sourceTitle: String,
    val sourcePath: String,
    val sourceNoteId: Long?,
    val lineNumber: Int,
    val contextSnippet: String
)

/**
 * Pure-Kotlin Obsidian-style Markdown knowledge-base engine providing:
 * - YAML frontmatter (`title`, `tags`, `aliases`) and inline `#tag` extraction
 * - Code-fence / inline-code aware `[[WikiLink]]` parsing (`Target`, `Target|Alias`, `Target#Heading`)
 * - Folder-scoped & Nextcloud-Notes `[[WikiLink]]` resolution and incoming Backlinks graph indexing
 * - Interactive `[ ]` / `[x]` task-checkbox line toggling preserving indentation and CRLF/LF endings.
 */
object MarkdownKnowledgeBaseEngine {

    private val INLINE_TAG_REGEX = Regex("""(?<![\w/#&:])#([A-Za-z][A-Za-z0-9_/-]*)""")
    private val WIKILINK_REGEX = Regex("""\[\[([^\[\]\r\n]+)]]""")
    private val TASK_LINE_REGEX = Regex("""^(\s*(?:[-*+]|\d+[.)])\s+\[)([ xX])(].*)$""")
    private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
    private const val MAX_SCAN_FILE_BYTES = 512L * 1024L

    fun parseFrontmatterAndTags(markdown: String): MarkdownDocumentMeta {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var title: String? = null
        val fmTags = LinkedHashSet<String>()
        val aliases = LinkedHashSet<String>()
        val props = LinkedHashMap<String, String>()
        var bodyStartLine = 0

        if (lines.isNotEmpty() && lines[0].trim() == "---") {
            val closingRel = lines.drop(1).indexOfFirst { it.trim() == "---" || it.trim() == "..." }
            if (closingRel >= 0) {
                val endIdx = closingRel + 1
                var activeListKey: String? = null
                for (i in 1 until endIdx) {
                    val raw = lines[i]
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
                    if (trimmed.startsWith("- ") && activeListKey != null) {
                        val itemVal = trimmed.removePrefix("- ").trim().trim('"', '\'')
                        if (itemVal.isNotEmpty()) {
                            when (activeListKey) {
                                "tags", "tag" -> fmTags += normalizeTag(itemVal)
                                "aliases", "alias" -> aliases += itemVal
                            }
                        }
                        continue
                    }
                    activeListKey = null
                    val colon = raw.indexOf(':')
                    if (colon > 0) {
                        val key = raw.substring(0, colon).trim().lowercase(Locale.US)
                        val value = raw.substring(colon + 1).trim()
                        props[key] = value.trim('"', '\'')
                        when (key) {
                            "title" -> if (value.isNotBlank()) title = value.trim('"', '\'')
                            "tags", "tag" -> {
                                if (value.isEmpty()) {
                                    activeListKey = key
                                } else {
                                    parseYamlListOrCsv(value).forEach { tag ->
                                        val clean = normalizeTag(tag)
                                        if (clean.isNotEmpty()) fmTags += clean
                                    }
                                }
                            }
                            "aliases", "alias" -> {
                                if (value.isEmpty()) {
                                    activeListKey = key
                                } else {
                                    parseYamlListOrCsv(value).forEach { al ->
                                        if (al.isNotEmpty()) aliases += al
                                    }
                                }
                            }
                        }
                    }
                }
                bodyStartLine = endIdx + 1
            }
        }

        val inlineTags = LinkedHashSet<String>()
        var activeFence: String? = null
        for (i in bodyStartLine until lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            val fence = detectFenceMarker(trimmed)
            if (fence != null) {
                activeFence = if (activeFence == null) fence else if (trimmed.startsWith(activeFence)) null else activeFence
                continue
            }
            if (activeFence != null) continue
            val stripped = stripInlineCodeAndUrls(line)
            INLINE_TAG_REGEX.findAll(stripped).forEach { m ->
                val tag = normalizeTag(m.groupValues[1])
                if (tag.isNotEmpty()) inlineTags += tag
            }
        }

        val all = (fmTags + inlineTags).toList()
        return MarkdownDocumentMeta(
            frontmatter = MarkdownFrontmatter(
                title = title,
                tags = fmTags.toList(),
                aliases = aliases.toList(),
                properties = props,
                bodyStartLine = bodyStartLine
            ),
            inlineTags = inlineTags.toList(),
            allTags = all
        )
    }

    fun extractWikiLinks(markdown: String): List<WikiLinkRef> {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<WikiLinkRef>()
        var activeFence: String? = null
        for ((idx, line) in lines.withIndex()) {
            val trimmed = line.trimStart()
            val fence = detectFenceMarker(trimmed)
            if (fence != null) {
                activeFence = if (activeFence == null) fence else if (trimmed.startsWith(activeFence)) null else activeFence
                continue
            }
            if (activeFence != null) continue
            val noInlineCode = stripInlineCode(line)
            WIKILINK_REGEX.findAll(noInlineCode).forEach { m ->
                // Skip embedded image wikilinks like ![[img.png]]
                if (m.range.first > 0 && noInlineCode[m.range.first - 1] == '!') return@forEach
                val rawInner = m.groupValues[1].trim()
                if (rawInner.isEmpty()) return@forEach
                val beforePipe = rawInner.substringBefore('|').trim()
                val explicitAlias = if (rawInner.contains('|')) rawInner.substringAfter('|').trim() else null
                val targetNote = beforePipe.substringBefore('#').trim()
                val anchor = if (beforePipe.contains('#')) beforePipe.substringAfter('#').trim().ifBlank { null } else null
                if (targetNote.isEmpty() && anchor == null) return@forEach
                out += WikiLinkRef(
                    raw = m.value,
                    targetNote = targetNote,
                    headingAnchor = anchor,
                    displayAlias = explicitAlias?.ifBlank { null } ?: targetNote.ifBlank { anchor.orEmpty() },
                    lineNumber = idx + 1
                )
            }
        }
        return out
    }

    /**
     * Toggles a Markdown task checkbox (`[ ]` <-> `[x]`) at [zeroBasedLineIndex], preserving
     * indentation, list marker (`-`, `*`, `+`, `1.`), and original `\r\n` vs `\n` line endings.
     */
    fun toggleTaskCheckboxAtLine(markdown: String, zeroBasedLineIndex: Int): String {
        if (zeroBasedLineIndex < 0 || markdown.isEmpty()) return markdown
        val lineBreakRegex = Regex("\r\n|\n|\r")
        var lineIdx = 0
        var start = 0
        while (start <= markdown.length) {
            val match = lineBreakRegex.find(markdown, start)
            val end = match?.range?.first ?: markdown.length
            if (lineIdx == zeroBasedLineIndex) {
                val line = markdown.substring(start, end)
                val tm = TASK_LINE_REGEX.matchEntire(line) ?: return markdown
                val toggled = if (tm.groupValues[2].equals("x", ignoreCase = true)) " " else "x"
                val replacement = tm.groupValues[1] + toggled + tm.groupValues[3]
                return markdown.substring(0, start) + replacement + markdown.substring(end)
            }
            if (match == null) break
            start = match.range.last + 1
            lineIdx++
        }
        return markdown
    }

    fun isMarkdownFileName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in MARKDOWN_EXTENSIONS
    }

    private fun normalizeTag(raw: String): String =
        raw.trim().removePrefix("#").trimEnd('.', ',', ';', ':').lowercase(Locale.US)

    private fun parseYamlListOrCsv(raw: String): List<String> {
        val stripped = raw.trim().removePrefix("[").removeSuffix("]")
        return stripped.split(',')
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotEmpty() }
    }

    private fun detectFenceMarker(trimmedLine: String): String? = when {
        trimmedLine.startsWith("```") -> "```"
        trimmedLine.startsWith("~~~") -> "~~~"
        else -> null
    }

    private fun stripInlineCode(line: String): String =
        line.replace(Regex("`[^`]*`")) { " ".repeat(it.value.length) }

    private fun stripInlineCodeAndUrls(line: String): String = stripInlineCode(line)
        .replace(Regex("""https?://\S+"""), " ")
        .replace(Regex("""\[[^\]]*]\([^)]*\)"""), " ")
}

/**
 * Pure-Kotlin bidirectional `[[WikiLink]]` resolution and backlink graph index across
 * a folder vault on [ExplorerFileSystem] or a Nextcloud Notes collection.
 */
class MarkdownWikiGraphIndex private constructor(
    private val nodes: List<MarkdownNoteNode>,
    private val rawLinesById: Map<String, List<String>>
) {
    private val byId = nodes.associateBy { it.id }
    private val byNormalizedPath = nodes.associateBy { normalizeKey(it.path) }
    private val byStemLower = LinkedHashMap<String, MutableList<MarkdownNoteNode>>()
    private val byTitleOrAliasLower = LinkedHashMap<String, MutableList<MarkdownNoteNode>>()

    init {
        for (node in nodes) {
            byStemLower.getOrPut(normalizeStem(node.stem)) { mutableListOf() }.add(node)
            val titleKey = normalizeKey(node.title)
            if (titleKey.isNotEmpty()) {
                byTitleOrAliasLower.getOrPut(titleKey) { mutableListOf() }.add(node)
            }
            for (alias in node.aliases) {
                val ak = normalizeKey(alias)
                if (ak.isNotEmpty()) {
                    byTitleOrAliasLower.getOrPut(ak) { mutableListOf() }.add(node)
                }
            }
        }
    }

    val allNodes: List<MarkdownNoteNode> get() = nodes

    fun resolveWikiLink(target: String, fromPath: String? = null): MarkdownNoteNode? {
        val clean = target.substringBefore('|').substringBefore('#').trim()
            .replace('\\', '/')
            .trimStart('/')
        if (clean.isEmpty()) return null
        val cleanLower = normalizeKey(clean)
        val cleanNoExt = normalizeStem(clean)

        // 1. Exact path match (with or without .md)
        byNormalizedPath[cleanLower]?.let { return it }
        byNormalizedPath["$cleanLower.md"]?.let { return it }
        byNormalizedPath["$cleanLower.markdown"]?.let { return it }

        // 2. Relative to active folder
        if (!fromPath.isNullOrBlank()) {
            val baseDir = fromPath.replace('\\', '/').substringBeforeLast('/', "")
            if (baseDir.isNotEmpty()) {
                val joined = normalizeKey("$baseDir/$clean")
                byNormalizedPath[joined]?.let { return it }
                byNormalizedPath["$joined.md"]?.let { return it }
                byNormalizedPath["$joined.markdown"]?.let { return it }
            }
        }

        // 3. Suffix path match (e.g. folder/note)
        if (cleanLower.contains('/')) {
            nodes.firstOrNull { n ->
                val np = normalizeKey(n.path)
                np.endsWith("/$cleanLower") || np.endsWith("/$cleanLower.md") || np.endsWith("/$cleanLower.markdown")
            }?.let { return it }
        }

        // 4. Case-insensitive stem match (preferring same directory)
        val stemMatches = byStemLower[cleanNoExt].orEmpty()
        if (stemMatches.size == 1) return stemMatches[0]
        if (stemMatches.size > 1 && !fromPath.isNullOrBlank()) {
            val dir = fromPath.replace('\\', '/').substringBeforeLast('/', "")
            stemMatches.firstOrNull {
                it.path.replace('\\', '/').substringBeforeLast('/', "") == dir
            }?.let { return it }
        }
        if (stemMatches.isNotEmpty()) return stemMatches.first()

        // 5. Frontmatter title or alias match
        return byTitleOrAliasLower[cleanLower]?.firstOrNull()
    }

    fun backlinksFor(idOrPath: String): List<MarkdownBacklinkHit> {
        val targetNode = byId[idOrPath]
            ?: byNormalizedPath[normalizeKey(idOrPath)]
            ?: resolveWikiLink(idOrPath)
            ?: return emptyList()
        val hits = mutableListOf<MarkdownBacklinkHit>()
        for (source in nodes) {
            if (source.id == targetNode.id) continue
            val lines = rawLinesById[source.id].orEmpty()
            for (link in source.outgoingLinks) {
                val resolved = resolveWikiLink(link.targetNote, fromPath = source.path)
                if (resolved?.id == targetNode.id) {
                    val snippet = lines.getOrNull((link.lineNumber - 1).coerceAtLeast(0))?.trim().orEmpty().take(140)
                    hits += MarkdownBacklinkHit(
                        sourceId = source.id,
                        sourceTitle = source.title,
                        sourcePath = source.path,
                        sourceNoteId = source.noteId,
                        lineNumber = link.lineNumber,
                        contextSnippet = snippet
                    )
                }
            }
        }
        return hits.sortedWith(compareBy<MarkdownBacklinkHit> { it.sourceTitle.lowercase(Locale.US) }.thenBy { it.lineNumber })
    }

    companion object {
        val EMPTY = MarkdownWikiGraphIndex(emptyList(), emptyMap())

        fun buildFromNotes(notes: List<MarkdownNoteInput>): MarkdownWikiGraphIndex {
            val builtNodes = ArrayList<MarkdownNoteNode>(notes.size)
            val linesMap = LinkedHashMap<String, List<String>>(notes.size)
            for (n in notes) {
                val meta = MarkdownKnowledgeBaseEngine.parseFrontmatterAndTags(n.content)
                val stem = n.fileName.substringBeforeLast('.')
                val title = meta.frontmatter.title?.takeIf { it.isNotBlank() } ?: stem
                val links = MarkdownKnowledgeBaseEngine.extractWikiLinks(n.content)
                builtNodes += MarkdownNoteNode(
                    id = n.id,
                    path = n.path,
                    fileName = n.fileName,
                    stem = stem,
                    title = title,
                    aliases = meta.frontmatter.aliases,
                    tags = meta.allTags,
                    outgoingLinks = links,
                    noteId = n.noteId
                )
                linesMap[n.id] = n.content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            }
            return MarkdownWikiGraphIndex(builtNodes, linesMap)
        }

        fun buildFromNextcloudNotes(notes: List<NextcloudNote>): MarkdownWikiGraphIndex =
            buildFromNotes(
                notes.map { note ->
                    val safeName = note.title.ifBlank { "Note_${note.id}" } + ".md"
                    MarkdownNoteInput(
                        id = "nc:${note.id}",
                        path = "${note.category.ifBlank { "Notes" }}/$safeName",
                        fileName = safeName,
                        content = note.content,
                        noteId = note.id
                    )
                }
            )

        suspend fun buildFromExplorerFolder(
            fs: ExplorerFileSystem,
            folderPath: String,
            maxFiles: Int = 400
        ): MarkdownWikiGraphIndex {
            val inputs = mutableListOf<MarkdownNoteInput>()
            val queue = ArrayDeque<Pair<String, Int>>()
            queue.addLast(folderPath to 0)
            val visited = mutableSetOf<String>()
            while (queue.isNotEmpty() && inputs.size < maxFiles) {
                val (dir, depth) = queue.removeFirst()
                if (!visited.add(dir)) continue
                val children = runCatching { fs.listDirectory(dir, includeHidden = false) }.getOrDefault(emptyList())
                for (child in children) {
                    if (inputs.size >= maxFiles) break
                    if (child.isDirectory && depth < 1 && !child.name.startsWith('.')) {
                        queue.addLast(child.path to (depth + 1))
                    } else if (child.isFile &&
                        MarkdownKnowledgeBaseEngine.isMarkdownFileName(child.name) &&
                        child.sizeBytes <= 512L * 1024L
                    ) {
                        val content = runCatching {
                            fs.openInputStream(child.path).use { it.readBytes().toString(StandardCharsets.UTF_8) }
                        }.getOrNull() ?: continue
                        inputs += MarkdownNoteInput(
                            id = child.path,
                            path = child.path,
                            fileName = child.name,
                            content = content
                        )
                    }
                }
            }
            return buildFromNotes(inputs)
        }

        private fun normalizeKey(raw: String): String =
            raw.replace('\\', '/').trim().trimStart('/').lowercase(Locale.US)

        private fun normalizeStem(raw: String): String =
            raw.replace('\\', '/').substringAfterLast('/').removeSuffix(".md").removeSuffix(".MD")
                .removeSuffix(".markdown").removeSuffix(".MARKDOWN").trim().lowercase(Locale.US)
    }
}
