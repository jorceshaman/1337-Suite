package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode

enum class ExplorerSortField(val label: String) {
    NAME("Name (A–Z)"),
    NATURAL_NUMERIC("Natural Numeric"),
    DATE("Date Modified"),
    SIZE("Size"),
    EXTENSION("Extension / Type")
}

enum class ExplorerViewMode(val label: String) {
    DETAILED_LIST("Detailed List"),
    COMPACT_LIST("Compact List"),
    GRID("Grid")
}

data class ExplorerSortConfig(
    val field: ExplorerSortField = ExplorerSortField.NATURAL_NUMERIC,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true
)

/**
 * Zero-allocation case-insensitive natural digit-run comparator for filenames.
 * Fast-paths ASCII chars (`'A'..'Z' -> 'a'..'z'`) and falls back to `Char.lowercaseChar()` for
 * non-ASCII code units without allocating lowercase `String` copies.
 */
object AsciiCaseInsensitiveNaturalComparator : Comparator<String> {

    private fun foldLower(ch: Char): Char {
        val code = ch.code
        return when {
            code in 65..90 -> (code + 32).toChar()
            code < 128 -> ch
            else -> ch.lowercaseChar()
        }
    }

    override fun compare(a: String, b: String): Int {
        if (a === b) return 0
        var ia = 0
        var ib = 0
        val lenA = a.length
        val lenB = b.length

        while (ia < lenA && ib < lenB) {
            val caRaw = a[ia]
            val cbRaw = b[ib]
            val isDigitA = caRaw in '0'..'9'
            val isDigitB = cbRaw in '0'..'9'

            if (isDigitA && isDigitB) {
                val endA = findDigitRunEnd(a, ia, lenA)
                val endB = findDigitRunEnd(b, ib, lenB)

                val sigA = skipLeadingZeros(a, ia, endA)
                val sigB = skipLeadingZeros(b, ib, endB)
                val sigLenA = endA - sigA
                val sigLenB = endB - sigB

                if (sigLenA != sigLenB) {
                    return sigLenA.compareTo(sigLenB)
                }
                for (k in 0 until sigLenA) {
                    val dCmp = a[sigA + k].compareTo(b[sigB + k])
                    if (dCmp != 0) return dCmp
                }
                val rawLenCmp = (endA - ia).compareTo(endB - ib)
                if (rawLenCmp != 0) return rawLenCmp

                ia = endA
                ib = endB
            } else if (isDigitA != isDigitB) {
                return foldLower(caRaw).compareTo(foldLower(cbRaw))
            } else {
                val lowerCmp = foldLower(caRaw).compareTo(foldLower(cbRaw))
                if (lowerCmp != 0) return lowerCmp
                ia++
                ib++
            }
        }

        val lengthCmp = (lenA - ia).compareTo(lenB - ib)
        if (lengthCmp != 0) return lengthCmp
        return a.compareTo(b)
    }

    fun compareCaseInsensitive(a: String, b: String): Int {
        if (a === b) return 0
        val lenA = a.length
        val lenB = b.length
        val minLen = minOf(lenA, lenB)
        for (i in 0 until minLen) {
            val cmp = foldLower(a[i]).compareTo(foldLower(b[i]))
            if (cmp != 0) return cmp
        }
        val lengthCmp = lenA.compareTo(lenB)
        if (lengthCmp != 0) return lengthCmp
        return a.compareTo(b)
    }

    fun compareExtensionCaseInsensitive(a: String, b: String, isDirA: Boolean, isDirB: Boolean): Int {
        val startA = extensionStart(a, isDirA)
        val startB = extensionStart(b, isDirB)
        val extLenA = if (startA < 0) 0 else a.length - startA
        val extLenB = if (startB < 0) 0 else b.length - startB
        val minLen = minOf(extLenA, extLenB)
        for (k in 0 until minLen) {
            val cmp = foldLower(a[startA + k]).compareTo(foldLower(b[startB + k]))
            if (cmp != 0) return cmp
        }
        return extLenA.compareTo(extLenB)
    }

    private fun extensionStart(name: String, isDir: Boolean): Int {
        if (isDir) return -1
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) -1 else dot + 1
    }

    private fun findDigitRunEnd(s: String, start: Int, len: Int): Int {
        var i = start
        while (i < len && s[i] in '0'..'9') i++
        return i
    }

    private fun skipLeadingZeros(s: String, start: Int, end: Int): Int {
        var i = start
        while (i < end && s[i] == '0') i++
        return i
    }
}

/**
 * Pure-Kotlin zero-wrapper in-place sorting engine for [ExplorerNode] lists with directory-first
 * ordering, natural numeric comparison, extension grouping, and deterministic tie-breakers.
 */
object ExplorerSortEngine {

    fun comparatorFor(config: ExplorerSortConfig): Comparator<ExplorerNode> {
        val ascending = config.ascending
        val foldersFirst = config.foldersFirst
        return when (config.field) {
            ExplorerSortField.NATURAL_NUMERIC -> Comparator { a, b ->
                if (foldersFirst) {
                    val dirA = a.isDirectory
                    val dirB = b.isDirectory
                    if (dirA != dirB) return@Comparator if (dirA) -1 else 1
                }
                val raw = AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
                if (ascending) raw else -raw
            }
            ExplorerSortField.NAME -> Comparator { a, b ->
                if (foldersFirst) {
                    val dirA = a.isDirectory
                    val dirB = b.isDirectory
                    if (dirA != dirB) return@Comparator if (dirA) -1 else 1
                }
                val raw = AsciiCaseInsensitiveNaturalComparator.compareCaseInsensitive(a.name, b.name)
                val directed = if (ascending) raw else -raw
                if (directed != 0) directed else AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
            }
            ExplorerSortField.DATE -> Comparator { a, b ->
                if (foldersFirst) {
                    val dirA = a.isDirectory
                    val dirB = b.isDirectory
                    if (dirA != dirB) return@Comparator if (dirA) -1 else 1
                }
                val raw = a.modifiedMs.compareTo(b.modifiedMs)
                val directed = if (ascending) raw else -raw
                if (directed != 0) directed else AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
            }
            ExplorerSortField.SIZE -> Comparator { a, b ->
                if (foldersFirst) {
                    val dirA = a.isDirectory
                    val dirB = b.isDirectory
                    if (dirA != dirB) return@Comparator if (dirA) -1 else 1
                }
                val raw = a.sizeBytes.compareTo(b.sizeBytes)
                val directed = if (ascending) raw else -raw
                if (directed != 0) directed else AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
            }
            ExplorerSortField.EXTENSION -> Comparator { a, b ->
                if (foldersFirst) {
                    val dirA = a.isDirectory
                    val dirB = b.isDirectory
                    if (dirA != dirB) return@Comparator if (dirA) -1 else 1
                }
                val extCmp = AsciiCaseInsensitiveNaturalComparator.compareExtensionCaseInsensitive(
                    a.name, b.name, a.isDirectory, b.isDirectory
                )
                val raw = if (extCmp != 0) extCmp else AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
                val directed = if (ascending) raw else -raw
                if (directed != 0) directed else AsciiCaseInsensitiveNaturalComparator.compare(a.name, b.name)
            }
        }
    }

    /** Sorts [entries] strictly once in-place with zero wrapper or `lowercase()` allocations. */
    fun sortInPlace(entries: MutableList<ExplorerNode>, config: ExplorerSortConfig): MutableList<ExplorerNode> {
        if (entries.size > 1) {
            entries.sortWith(comparatorFor(config))
        }
        return entries
    }

    fun sort(nodes: List<ExplorerNode>, config: ExplorerSortConfig): List<ExplorerNode> {
        if (nodes.size <= 1) return nodes
        val copy = ArrayList<ExplorerNode>(nodes)
        copy.sortWith(comparatorFor(config))
        return copy
    }

    fun compareNatural(a: String, b: String): Int =
        AsciiCaseInsensitiveNaturalComparator.compare(a, b)
}
