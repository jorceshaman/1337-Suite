package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * One directory visited by [NomediaCrawler].
 *
 * @property ancestorHasNomedia `true` when any ancestor directory carries a `.nomedia` marker or is
 *   itself a dot-directory. The flag is propagated recursively to **every** nested descendant.
 * @property relativePath directory path relative to [volumeRoot] with a trailing `/` (never blank).
 */
data class CrawledDirectory(
    val directory: File,
    val volumeRoot: File,
    val relativePath: String,
    val hasDirectNomedia: Boolean,
    val ancestorHasNomedia: Boolean,
    val isDotDirectory: Boolean,
    val supportedFiles: List<File>
) {
    /** Hidden from MediaStore consumers: own `.nomedia`, inherited `.nomedia`, or dot-directory lineage. */
    val isNomediaHidden: Boolean
        get() = NomediaCrawler.inheritedHidden(ancestorHasNomedia, hasDirectNomedia, isDotDirectory)
}

/**
 * Pure `java.io.File` storage crawler (no Android dependencies) used on `Dispatchers.IO` by
 * [MediaStoreRepository] to discover `.nomedia`-hidden and unindexed folders on every mounted
 * shared volume.
 */
object NomediaCrawler {
    const val NOMEDIA_FILE = ".nomedia"
    const val DEFAULT_MAX_DEPTH = 24

    private val crawlCalls = AtomicLong(0L)
    private val walkedDirectories = AtomicLong(0L)

    val crawlCallCount: Long get() = crawlCalls.get()
    val walkedDirectoryCount: Long get() = walkedDirectories.get()

    internal fun resetDiagnosticCountersForTest() {
        crawlCalls.set(0L)
        walkedDirectories.set(0L)
    }

    /**
     * A directory is hidden when it carries its own `.nomedia`, is a dot-directory, or inherits the
     * flag from any ancestor (recursively to all nested children).
     */
    fun inheritedHidden(
        ancestorHasNomedia: Boolean,
        hasDirectNomedia: Boolean,
        isDotDirectory: Boolean
    ): Boolean = ancestorHasNomedia || hasDirectNomedia || isDotDirectory

    /**
     * Directories whose contents must never be crawled (`Android/data`, `Android/obb`, `Android/media`,
     * mirrored `Thumbnails/`, `.1337trash`, `@eaDir`, `.@__thumb`, `.thumbnails`, `$RECYCLE.BIN`, trash).
     */
    fun isSkippedDirectory(
        relativeFromVolumeRoot: String,
        absolutePath: String? = null,
        excludedAbsoluteRoots: Set<String> = emptySet()
    ): Boolean {
        if (!absolutePath.isNullOrBlank() && excludedAbsoluteRoots.isNotEmpty()) {
            val normAbs = absolutePath.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
            if (excludedAbsoluteRoots.any { root ->
                    val normRoot = root.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
                    normRoot.isNotEmpty() && (normAbs == normRoot || normAbs.startsWith("$normRoot/"))
                }
            ) {
                return true
            }
        }
        val segs = relativeFromVolumeRoot.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() }
            .map { it.lowercase(Locale.US) }
        if (segs.isEmpty()) return false
        if (segs[0] == "android" && segs.size >= 2 && segs[1] in setOf("data", "obb", "media")) return true
        if (segs.any { seg ->
                seg == ".thumbnails" ||
                    seg == ".1337trash" ||
                    seg == "@eadir" ||
                    seg == ".@__thumb" ||
                    seg == "\$recycle.bin" ||
                    seg.startsWith(".trash") ||
                    seg == "lost.dir"
            }
        ) {
            return true
        }
        return false
    }

    fun crawl(
        volumeRoots: List<File>,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        excludedAbsoluteRoots: Set<String> = emptySet(),
        visit: (CrawledDirectory) -> Unit
    ) {
        crawlCalls.incrementAndGet()
        val normalizedExclusions = excludedAbsoluteRoots
            .map { it.replace('\\', '/').trimEnd('/').lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        val visitedCanonical = HashSet<String>()
        volumeRoots.forEach { root ->
            if (!root.exists() || !root.isDirectory || !root.canRead()) return@forEach
            val rootCanonical = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
            if (!visitedCanonical.add(rootCanonical)) return@forEach
            walk(
                dir = root,
                volumeRoot = root,
                ancestorHasNomedia = false,
                depth = 0,
                maxDepth = maxDepth,
                excludedAbsoluteRoots = normalizedExclusions,
                visitedCanonical = visitedCanonical,
                visit = visit
            )
        }
    }

    private fun walk(
        dir: File,
        volumeRoot: File,
        ancestorHasNomedia: Boolean,
        depth: Int,
        maxDepth: Int,
        excludedAbsoluteRoots: Set<String>,
        visitedCanonical: MutableSet<String>,
        visit: (CrawledDirectory) -> Unit
    ) {
        if (depth > maxDepth) return
        val rootPath = volumeRoot.absolutePath.trimEnd(File.separatorChar)
        val relFromRoot = dir.absolutePath.removePrefix(rootPath).trim(File.separatorChar)
        if (isSkippedDirectory(relFromRoot, dir.absolutePath, excludedAbsoluteRoots)) return
        walkedDirectories.incrementAndGet()

        val children = runCatching { dir.listFiles() }.getOrNull() ?: return

        val hasDirectNomedia = children.any { it.isFile && it.name.equals(NOMEDIA_FILE, ignoreCase = true) }
        val isDotDir = dir.absolutePath != volumeRoot.absolutePath && dir.name.startsWith(".")
        val supportedFiles = children.filter { child ->
            child.isFile &&
                !child.name.startsWith(".") &&
                child.length() > 0L &&
                MediaFormatRegistry.isSupportedExtension(child.extension)
        }

        val relDisplay = if (relFromRoot.isBlank()) "${dir.name}/" else "${relFromRoot.replace('\\', '/')}/"
        val crawled = CrawledDirectory(
            directory = dir,
            volumeRoot = volumeRoot,
            relativePath = relDisplay,
            hasDirectNomedia = hasDirectNomedia,
            ancestorHasNomedia = ancestorHasNomedia,
            isDotDirectory = isDotDir,
            supportedFiles = supportedFiles
        )
        visit(crawled)

        val inheritedByChildren = crawled.isNomediaHidden
        children.forEach { child ->
            if (!child.isDirectory || !child.canRead()) return@forEach
            val childRel = child.absolutePath.removePrefix(rootPath).trim(File.separatorChar)
            if (isSkippedDirectory(childRel, child.absolutePath, excludedAbsoluteRoots)) return@forEach
            val canonical = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
            if (!visitedCanonical.add(canonical)) return@forEach
            walk(
                dir = child,
                volumeRoot = volumeRoot,
                ancestorHasNomedia = inheritedByChildren,
                depth = depth + 1,
                maxDepth = maxDepth,
                excludedAbsoluteRoots = excludedAbsoluteRoots,
                visitedCanonical = visitedCanonical,
                visit = visit
            )
        }
    }
}
