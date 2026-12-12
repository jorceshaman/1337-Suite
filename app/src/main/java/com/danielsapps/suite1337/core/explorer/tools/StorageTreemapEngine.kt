package com.danielsapps.suite1337.core.explorer.tools

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale

enum class TreemapCategory {
    FOLDER,
    VIDEO,
    IMAGE,
    AUDIO,
    ARCHIVE,
    DOCUMENT,
    APP,
    OTHER
}

data class TreemapItem(
    val id: String,
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val category: TreemapCategory,
    val childCount: Int = 0,
    val isSyntheticOther: Boolean = false,
    val children: List<TreemapItem> = emptyList(),
    val rawNode: ExplorerNode? = null
)

data class TreemapRect(
    val item: TreemapItem,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
}

data class TreemapScanProgress(
    val scannedFolders: Int,
    val scannedFiles: Int,
    val totalBytes: Long
)

data class TreemapScanResult(
    val root: TreemapItem,
    val usedNextcloudOcSize: Boolean
)

/**
 * Pure-Kotlin Bruls-Huizinga-van Wijk **Squarified Treemap** layout engine with sub-threshold
 * `"Other"` rollup so small files stay legible and tappable on mobile displays.
 */
object SquarifiedTreemapLayout {

    const val OTHER_SYNTHETIC_ID = "__other__"

    fun layout(
        items: List<TreemapItem>,
        boundsWidth: Float,
        boundsHeight: Float,
        maxVisibleTiles: Int = 36,
        minAreaFraction: Double = 0.008
    ): List<TreemapRect> {
        if (boundsWidth <= 0f || boundsHeight <= 0f) return emptyList()
        val positive = items.filter { it.sizeBytes > 0L }.sortedByDescending { it.sizeBytes }
        if (positive.isEmpty()) return emptyList()

        val totalSize = positive.sumOf { it.sizeBytes.toDouble() }
        if (totalSize <= 0.0) return emptyList()

        val kept = ArrayList<TreemapItem>()
        val rollup = ArrayList<TreemapItem>()
        for (item in positive) {
            val frac = item.sizeBytes.toDouble() / totalSize
            if (kept.size < maxVisibleTiles && frac >= minAreaFraction) {
                kept += item
            } else {
                rollup += item
            }
        }
        val effectiveItems = if (rollup.size == 1 && kept.size < maxVisibleTiles) {
            kept + rollup.first()
        } else if (rollup.isNotEmpty()) {
            val rollupBytes = rollup.sumOf { it.sizeBytes }
            kept + TreemapItem(
                id = OTHER_SYNTHETIC_ID,
                path = OTHER_SYNTHETIC_ID,
                name = "Other",
                sizeBytes = rollupBytes,
                isDirectory = false,
                category = TreemapCategory.OTHER,
                childCount = rollup.size,
                isSyntheticOther = true,
                children = rollup
            )
        } else {
            kept
        }

        val totalArea = boundsWidth.toDouble() * boundsHeight.toDouble()
        val scaledValues = effectiveItems.map { it to (it.sizeBytes.toDouble() / totalSize) * totalArea }
        val output = ArrayList<TreemapRect>(effectiveItems.size)
        squarify(
            remaining = scaledValues,
            row = ArrayList(),
            x = 0.0,
            y = 0.0,
            w = boundsWidth.toDouble(),
            h = boundsHeight.toDouble(),
            out = output
        )
        return output
    }

    private fun squarify(
        remaining: List<Pair<TreemapItem, Double>>,
        row: MutableList<Pair<TreemapItem, Double>>,
        x: Double,
        y: Double,
        w: Double,
        h: Double,
        out: MutableList<TreemapRect>
    ) {
        if (w <= 0.0 || h <= 0.0) return
        if (remaining.isEmpty()) {
            if (row.isNotEmpty()) layoutRow(row, x, y, w, h, out)
            return
        }
        val shortest = minOf(w, h)
        val candidate = remaining.first()
        if (row.isEmpty() || worstAspect(row + candidate, shortest) <= worstAspect(row, shortest)) {
            row.add(candidate)
            squarify(remaining.drop(1), row, x, y, w, h, out)
        } else {
            val (nx, ny, nw, nh) = layoutRow(row, x, y, w, h, out)
            row.clear()
            squarify(remaining, row, nx, ny, nw, nh, out)
        }
    }

    private fun worstAspect(row: List<Pair<TreemapItem, Double>>, shortestSide: Double): Double {
        if (row.isEmpty() || shortestSide <= 0.0) return Double.POSITIVE_INFINITY
        val sum = row.sumOf { it.second }
        if (sum <= 0.0) return Double.POSITIVE_INFINITY
        var maxA = 0.0
        var minA = Double.POSITIVE_INFINITY
        for ((_, a) in row) {
            if (a > maxA) maxA = a
            if (a < minA) minA = a
        }
        val s2 = shortestSide * shortestSide
        val sum2 = sum * sum
        return maxOf((s2 * maxA) / sum2, sum2 / (s2 * maxOf(minA, 1e-9)))
    }

    private data class RectD(val x: Double, val y: Double, val w: Double, val h: Double)

    private fun layoutRow(
        row: List<Pair<TreemapItem, Double>>,
        x: Double,
        y: Double,
        w: Double,
        h: Double,
        out: MutableList<TreemapRect>
    ): RectD {
        val rowSum = row.sumOf { it.second }
        if (rowSum <= 0.0) return RectD(x, y, w, h)
        return if (w >= h) {
            val stripW = (rowSum / h).coerceIn(0.0, w)
            var cy = y
            for ((item, area) in row) {
                val itemH = (area / stripW.coerceAtLeast(1e-9)).coerceAtMost((y + h) - cy)
                out += TreemapRect(
                    item = item,
                    left = x.toFloat(),
                    top = cy.toFloat(),
                    right = (x + stripW).toFloat(),
                    bottom = (cy + itemH).toFloat()
                )
                cy += itemH
            }
            RectD(x + stripW, y, (w - stripW).coerceAtLeast(0.0), h)
        } else {
            val stripH = (rowSum / w).coerceIn(0.0, h)
            var cx = x
            for ((item, area) in row) {
                val itemW = (area / stripH.coerceAtLeast(1e-9)).coerceAtMost((x + w) - cx)
                out += TreemapRect(
                    item = item,
                    left = cx.toFloat(),
                    top = y.toFloat(),
                    right = (cx + itemW).toFloat(),
                    bottom = (y + stripH).toFloat()
                )
                cx += itemW
            }
            RectD(x, y + stripH, w, (h - stripH).coerceAtLeast(0.0))
        }
    }
}

/**
 * Recursive storage scanner across Internal, SD/OTG, Shizuku `/Android/data`, Cryptomator, and
 * Nextcloud `oc:size` directory trees (`Depth: 1` instant folder totals!).
 */
object StorageTreemapScanner {
    private const val MAX_SCAN_FOLDERS = 6_000
    private const val MAX_SCAN_FILES = 35_000
    private const val MAX_DEPTH = 10

    fun categorize(node: ExplorerNode): TreemapCategory = when {
        node.isDirectory -> TreemapCategory.FOLDER
        node.isVideo -> TreemapCategory.VIDEO
        node.isImage -> TreemapCategory.IMAGE
        node.isAudioLike -> TreemapCategory.AUDIO
        node.isArchive -> TreemapCategory.ARCHIVE
        node.isAndroidInstallablePackage -> TreemapCategory.APP
        node.isPdf || node.isEpub || node.isTextOrCode ||
            node.extension.lowercase(Locale.US) in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt") ->
            TreemapCategory.DOCUMENT
        else -> TreemapCategory.OTHER
    }

    suspend fun scanDirectoryTree(
        fs: ExplorerFileSystem,
        rootPath: String,
        onProgress: (TreemapScanProgress) -> Unit = {}
    ): TreemapScanResult = withContext(Dispatchers.IO) {
        val normRoot = ExplorerPathUtils.normalizePath(rootPath.ifBlank { fs.rootPath })
        val isNextcloud = fs.providerType == ExplorerProviderType.NEXTCLOUD
        var foldersScanned = 0
        var filesScanned = 0
        var bytesScanned = 0L

        if (isNextcloud) {
            // Nextcloud returns recursive server-side oc:size totals directly on Depth: 1 PROPFIND!
            val children = runCatching { fs.listDirectory(normRoot, includeHidden = true) }.getOrDefault(emptyList())
            val items = children.map { child ->
                if (child.isDirectory) foldersScanned++ else filesScanned++
                bytesScanned += child.sizeBytes.coerceAtLeast(0L)
                TreemapItem(
                    id = "${fs.mountId}::${child.path}",
                    path = child.path,
                    name = child.name,
                    sizeBytes = child.sizeBytes.coerceAtLeast(0L),
                    isDirectory = child.isDirectory,
                    category = categorize(child),
                    childCount = child.childCountHint ?: 0,
                    rawNode = child
                )
            }
            onProgress(TreemapScanProgress(foldersScanned, filesScanned, bytesScanned))
            val rootNode = TreemapItem(
                id = "${fs.mountId}::$normRoot",
                path = normRoot,
                name = normRoot.trimEnd('/').substringAfterLast('/').ifBlank { fs.displayName },
                sizeBytes = bytesScanned,
                isDirectory = true,
                category = TreemapCategory.FOLDER,
                childCount = items.size,
                children = items.sortedByDescending { it.sizeBytes }
            )
            return@withContext TreemapScanResult(root = rootNode, usedNextcloudOcSize = true)
        }

        suspend fun walk(dirPath: String, dirName: String, depth: Int): TreemapItem {
            currentCoroutineContext().ensureActive()
            foldersScanned++
            if (foldersScanned % 16 == 0) {
                onProgress(TreemapScanProgress(foldersScanned, filesScanned, bytesScanned))
            }
            val listed = runCatching { fs.listDirectory(dirPath, includeHidden = true) }.getOrDefault(emptyList())
            val childItems = ArrayList<TreemapItem>(listed.size)
            var dirTotal = 0L
            for (node in listed) {
                currentCoroutineContext().ensureActive()
                if (node.kind == com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind.SYMLINK) continue
                if (node.isDirectory) {
                    if (depth < MAX_DEPTH && foldersScanned < MAX_SCAN_FOLDERS && filesScanned < MAX_SCAN_FILES) {
                        val sub = walk(node.path, node.name, depth + 1)
                        dirTotal += sub.sizeBytes
                        childItems += sub.copy(rawNode = node)
                    }
                } else {
                    filesScanned++
                    val sz = node.sizeBytes.coerceAtLeast(0L)
                    bytesScanned += sz
                    dirTotal += sz
                    childItems += TreemapItem(
                        id = "${fs.mountId}::${node.path}",
                        path = node.path,
                        name = node.name,
                        sizeBytes = sz,
                        isDirectory = false,
                        category = categorize(node),
                        rawNode = node
                    )
                }
            }
            return TreemapItem(
                id = "${fs.mountId}::$dirPath",
                path = dirPath,
                name = dirName,
                sizeBytes = dirTotal,
                isDirectory = true,
                category = TreemapCategory.FOLDER,
                childCount = childItems.size,
                children = childItems.sortedByDescending { it.sizeBytes }
            )
        }

        val rootLabel = normRoot.trimEnd('/').substringAfterLast('/').ifBlank { fs.displayName }
        val root = walk(normRoot, rootLabel, depth = 0)
        onProgress(TreemapScanProgress(foldersScanned, filesScanned, bytesScanned))
        TreemapScanResult(root = root, usedNextcloudOcSize = false)
    }
}
