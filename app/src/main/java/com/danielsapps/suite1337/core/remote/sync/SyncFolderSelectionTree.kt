package com.danielsapps.suite1337.core.remote.sync

import androidx.compose.ui.state.ToggleableState
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import java.io.File
import java.util.Locale

/** Layout policy when a single Auto-Sync job includes 2 or more source folders. */
enum class MultiFolderLayoutMode {
    /** Maps each source root to `<DestinationRoot>/<SourceFolderName>/...` (default, collision-safe). */
    SUBFOLDER_PER_SOURCE,

    /** Merges all selected source roots directly into `<DestinationRoot>/...`. */
    MERGE_INTO_DESTINATION_ROOT;

    companion object {
        fun fromName(raw: String?): MultiFolderLayoutMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: SUBFOLDER_PER_SOURCE
    }
}

/** Tri-state evaluation for a folder node inside [SyncFolderTreePickerSheet]. */
data class SyncTreeNodeSelectionState(
    val checkboxState: ToggleableState,
    val isInsideCheckedRoot: Boolean,
    val isExcludedInsideCheckedRoot: Boolean,
    val excludedDescendantCount: Int
)

/**
 * Immutable multi-root folder selection with dynamic future-subfolder exclusion semantics:
 * - Only checked root folder paths live in [sourceRoots].
 * - Only explicitly unchecked descendant subfolder paths live in [excludedSubfolders].
 * - Any new subfolder created inside a checked root (not covered by an exclusion) syncs automatically.
 */
data class SyncFolderSelectionState(
    val sourceRoots: List<String> = emptyList(),
    val excludedSubfolders: List<String> = emptyList()
) {
    val normalizedRoots: List<String>
        get() = SyncFolderSelectionAlgebra.coalesceRoots(sourceRoots)

    val normalizedExclusions: List<String>
        get() = SyncFolderSelectionAlgebra.coalesceExclusions(normalizedRoots, excludedSubfolders)
}

/** Pure-Kotlin JSON serialization and tri-state algebra for multi-folder sync jobs. */
object SyncFolderSelectionAlgebra {

    fun normalizeFolderPath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty()) return ""
        val isWinDrive = trimmed.length >= 2 && trimmed[0].isLetter() && trimmed[1] == ':'
        return if (trimmed.startsWith("/") || isWinDrive) {
            ExplorerPathUtils.normalizePath(trimmed)
        } else {
            trimmed.trimEnd('/')
        }
    }

    private fun isAbsoluteLocalPath(path: String): Boolean =
        path.startsWith("/") || (path.length >= 2 && path[0].isLetter() && path[1] == ':')

    fun isSameOrDescendant(ancestor: String, candidate: String): Boolean {
        val a = normalizeFolderPath(ancestor)
        val c = normalizeFolderPath(candidate)
        if (a.isEmpty() || c.isEmpty()) return false
        if (a == "/") return c.startsWith("/")
        val prefix = if (a.endsWith("/")) a else "$a/"
        return c.equals(a, ignoreCase = false) || c.startsWith(prefix, ignoreCase = false)
    }

    fun isStrictDescendant(ancestor: String, candidate: String): Boolean {
        val a = normalizeFolderPath(ancestor)
        val c = normalizeFolderPath(candidate)
        if (a.isEmpty() || c.isEmpty() || a == c) return false
        if (a == "/") return c.startsWith("/")
        val prefix = if (a.endsWith("/")) a else "$a/"
        return c.startsWith(prefix, ignoreCase = false)
    }

    fun encodePathListJson(paths: List<String>): String =
        ImmichJson.stringify(
            ImmichJson.toElement(
                paths.map(::normalizeFolderPath).filter { it.isNotEmpty() }.distinct()
            )
        )

    fun decodePathListJson(rawJson: String?): List<String> {
        val clean = rawJson?.trim().orEmpty()
        if (clean.isEmpty() || clean == "[]") return emptyList()
        return runCatching {
            (ImmichJson.parse(clean) as? ImmichJsonArray)
                ?.strings()
                ?.map(::normalizeFolderPath)
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        }.getOrElse { emptyList() }
    }

    fun resolveRoots(sourceFolderUris: List<String>, fallbackLocalPath: String): List<String> {
        val candidates = sourceFolderUris.ifEmpty {
            if (fallbackLocalPath.isBlank()) emptyList() else listOf(fallbackLocalPath)
        }
        return coalesceRoots(candidates)
    }

    fun coalesceRoots(rawRoots: List<String>): List<String> {
        val sorted = rawRoots
            .map(::normalizeFolderPath)
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedBy { it.length }
        val kept = ArrayList<String>()
        for (root in sorted) {
            if (kept.none { isSameOrDescendant(it, root) }) {
                kept += root
            }
        }
        return kept
    }

    fun coalesceExclusions(roots: List<String>, rawExclusions: List<String>): List<String> {
        val cleanRoots = coalesceRoots(roots)
        if (cleanRoots.isEmpty()) return emptyList()
        val eligible = rawExclusions
            .map(::normalizeFolderPath)
            .filter { ex ->
                ex.isNotEmpty() && cleanRoots.any { root -> isStrictDescendant(root, ex) }
            }
            .distinct()
            .sortedBy { it.length }
        val kept = ArrayList<String>()
        for (ex in eligible) {
            if (kept.none { isSameOrDescendant(it, ex) }) {
                kept += ex
            }
        }
        return kept
    }

    fun evaluateNode(
        selection: SyncFolderSelectionState,
        folderPath: String
    ): SyncTreeNodeSelectionState {
        val target = normalizeFolderPath(folderPath)
        val roots = selection.normalizedRoots
        val exclusions = selection.normalizedExclusions

        val coveringRoot = roots.firstOrNull { isSameOrDescendant(it, target) }
        if (coveringRoot == null) {
            val hasCheckedDescendant = roots.any { isStrictDescendant(target, it) }
            return SyncTreeNodeSelectionState(
                checkboxState = if (hasCheckedDescendant) ToggleableState.Indeterminate else ToggleableState.Off,
                isInsideCheckedRoot = false,
                isExcludedInsideCheckedRoot = false,
                excludedDescendantCount = 0
            )
        }

        val coveringExclusion = exclusions.firstOrNull { isSameOrDescendant(it, target) }
        if (coveringExclusion != null) {
            return SyncTreeNodeSelectionState(
                checkboxState = ToggleableState.Off,
                isInsideCheckedRoot = true,
                isExcludedInsideCheckedRoot = true,
                excludedDescendantCount = 0
            )
        }

        val childExclusions = exclusions.count { isStrictDescendant(target, it) }
        return if (childExclusions > 0) {
            SyncTreeNodeSelectionState(
                checkboxState = ToggleableState.Indeterminate,
                isInsideCheckedRoot = true,
                isExcludedInsideCheckedRoot = false,
                excludedDescendantCount = childExclusions
            )
        } else {
            SyncTreeNodeSelectionState(
                checkboxState = ToggleableState.On,
                isInsideCheckedRoot = true,
                isExcludedInsideCheckedRoot = false,
                excludedDescendantCount = 0
            )
        }
    }

    /**
     * Toggles a folder's tri-state checkbox:
     * - Outside any checked root: adds it as a sync root (coalescing descendant roots/exclusions).
     * - Exact checked root: removes that root and all exclusions inside it.
     * - Active (`On`) descendant of a checked root: adds it to exclusions (coalescing nested ones).
     * - `Indeterminate` folder inside a checked root: clears all exclusions strictly beneath it (`On`).
     * - Excluded (`Off`) subfolder inside a checked root: removes the covering exclusion so it re-syncs.
     */
    fun toggleFolderCheckbox(
        selection: SyncFolderSelectionState,
        folderPath: String
    ): SyncFolderSelectionState {
        val target = normalizeFolderPath(folderPath)
        if (target.isEmpty()) return selection
        val roots = selection.normalizedRoots
        val exclusions = selection.normalizedExclusions

        val exactRoot = roots.firstOrNull { it == target }
        if (exactRoot != null) {
            val newRoots = roots.filterNot { it == exactRoot }
            val newEx = exclusions.filterNot { isStrictDescendant(exactRoot, it) }
            return SyncFolderSelectionState(newRoots, coalesceExclusions(newRoots, newEx))
        }

        val coveringRoot = roots.firstOrNull { isStrictDescendant(it, target) }
        if (coveringRoot == null) {
            val newRoots = coalesceRoots(roots + target)
            val newEx = exclusions.filterNot { isSameOrDescendant(target, it) }
            return SyncFolderSelectionState(newRoots, coalesceExclusions(newRoots, newEx))
        }

        val state = evaluateNode(selection, target)
        return when (state.checkboxState) {
            ToggleableState.On -> {
                val newEx = coalesceExclusions(roots, exclusions + target)
                SyncFolderSelectionState(roots, newEx)
            }
            ToggleableState.Indeterminate -> {
                val newEx = exclusions.filterNot { isStrictDescendant(target, it) }
                SyncFolderSelectionState(roots, coalesceExclusions(roots, newEx))
            }
            ToggleableState.Off -> {
                // Re-checking an excluded subfolder removes the exact exclusion (if nested inside a higher exclusion,
                // keep the higher exclusion excluded as specified).
                val newEx = exclusions.filterNot { it == target }
                SyncFolderSelectionState(roots, coalesceExclusions(roots, newEx))
            }
        }
    }

    fun removeRoot(selection: SyncFolderSelectionState, rootPath: String): SyncFolderSelectionState {
        val target = normalizeFolderPath(rootPath)
        val newRoots = selection.normalizedRoots.filterNot { it == target }
        val newEx = selection.normalizedExclusions.filterNot { isSameOrDescendant(target, it) }
        return SyncFolderSelectionState(newRoots, coalesceExclusions(newRoots, newEx))
    }

    fun removeExclusion(selection: SyncFolderSelectionState, excludedPath: String): SyncFolderSelectionState {
        val target = normalizeFolderPath(excludedPath)
        val newEx = selection.normalizedExclusions.filterNot { it == target }
        return SyncFolderSelectionState(selection.normalizedRoots, coalesceExclusions(selection.normalizedRoots, newEx))
    }

    /** Returns normalized relative directory prefixes (e.g. `"TempISOs"`, `"Projects/build"`) excluded under [rootPath]. */
    fun excludedRelativePrefixesForRoot(
        rootPath: String,
        excludedSubfolders: List<String>
    ): Set<String> {
        val normRoot = normalizeFolderPath(rootPath)
        if (normRoot.isEmpty() || excludedSubfolders.isEmpty()) return emptySet()
        val prefix = if (normRoot == "/") "/" else "$normRoot/"
        val result = LinkedHashSet<String>()
        for (rawEx in excludedSubfolders) {
            val cleanEx = normalizeFolderPath(rawEx)
            if (cleanEx.isEmpty()) continue
            if (isAbsoluteLocalPath(cleanEx)) {
                if (cleanEx.startsWith(prefix)) {
                    val rel = cleanEx.removePrefix(prefix).trim('/')
                    if (rel.isNotEmpty()) result += rel
                }
            } else {
                // Relative exclusion prefix already scoped to root
                val rel = cleanEx.trim('/')
                if (rel.isNotEmpty()) result += rel
            }
        }
        return result
    }

    fun isRelativePathExcluded(
        relativePath: String,
        excludedRelativePrefixes: Set<String>
    ): Boolean {
        if (excludedRelativePrefixes.isEmpty()) return false
        val normRel = relativePath.trim().replace('\\', '/').trim('/')
        if (normRel.isEmpty()) return false
        return excludedRelativePrefixes.any { rawPrefix ->
            val p = rawPrefix.trim().replace('\\', '/').trim('/')
            p.isNotEmpty() && (normRel.equals(p, ignoreCase = true) || normRel.startsWith("$p/", ignoreCase = true))
        }
    }

    /** Formats a short human-readable excluded label like `"Download/TempISOs"` relative to its covering root's parent. */
    fun formatExcludedChipLabel(roots: List<String>, excludedPath: String): String {
        val normEx = normalizeFolderPath(excludedPath)
        val root = roots.map(::normalizeFolderPath)
            .firstOrNull { isStrictDescendant(it, normEx) }
            ?: return normEx.substringAfterLast('/').ifBlank { normEx }
        val rootName = root.substringAfterLast('/').ifBlank { root }
        val rel = normEx.removePrefix(if (root == "/") "/" else "$root/").trim('/')
        return if (rel.isEmpty()) rootName else "$rootName/$rel"
    }

    /**
     * Disambiguates destination subfolder names when syncing 2+ roots in [MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE].
     * Example: `["/storage/emulated/0/DCIM/Camera", "/storage/1234-5678/DCIM/Camera"]` -> `["Camera", "Camera (1234-5678)"]`.
     */
    fun resolveMultiRootSubfolderNames(roots: List<String>): List<String> {
        val normRoots = roots.map(::normalizeFolderPath)
        val baseNames = normRoots.map { path ->
            File(path).name.ifBlank { path.trim('/').substringAfterLast('/').ifBlank { "Folder" } }
        }
        val counts = baseNames.groupingBy { it.lowercase(Locale.US) }.eachCount()
        val used = HashSet<String>()
        return normRoots.mapIndexed { idx, path ->
            val base = baseNames[idx]
            val candidate = if ((counts[base.lowercase(Locale.US)] ?: 0) <= 1) {
                base
            } else {
                val qualifier = extractVolumeOrParentLabel(path)
                if (qualifier.isNotBlank()) "$base ($qualifier)" else "$base (${idx + 1})"
            }
            var unique = candidate
            var suffix = 2
            while (!used.add(unique.lowercase(Locale.US))) {
                unique = "$candidate $suffix"
                suffix++
            }
            unique
        }
    }

    private fun extractVolumeOrParentLabel(path: String): String {
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.size >= 2 && parts[0].equals("storage", ignoreCase = true) && parts[1] != "emulated") {
            return parts[1]
        }
        return if (parts.size >= 2) parts[parts.size - 2] else ""
    }
}
