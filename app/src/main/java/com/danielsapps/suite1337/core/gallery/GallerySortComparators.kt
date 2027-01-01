package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.explorer.AsciiCaseInsensitiveNaturalComparator
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class GallerySortField {
    DATE_TAKEN,
    DATE_MODIFIED,
    NAME,
    FILE_SIZE,
    RESOLUTION,
    MIME_TYPE,
    FOLDER_TYPE
}

data class GallerySortSpec(
    val field: GallerySortField,
    val ascending: Boolean
)

fun GallerySortOption.toSortSpec(): GallerySortSpec = when (this) {
    GallerySortOption.DATE_TAKEN_DESC -> GallerySortSpec(GallerySortField.DATE_TAKEN, ascending = false)
    GallerySortOption.DATE_TAKEN_ASC -> GallerySortSpec(GallerySortField.DATE_TAKEN, ascending = true)
    GallerySortOption.DATE_DESC -> GallerySortSpec(GallerySortField.DATE_MODIFIED, ascending = false)
    GallerySortOption.DATE_ASC -> GallerySortSpec(GallerySortField.DATE_MODIFIED, ascending = true)
    GallerySortOption.NAME_ASC -> GallerySortSpec(GallerySortField.NAME, ascending = true)
    GallerySortOption.NAME_DESC -> GallerySortSpec(GallerySortField.NAME, ascending = false)
    GallerySortOption.SIZE_DESC -> GallerySortSpec(GallerySortField.FILE_SIZE, ascending = false)
    GallerySortOption.SIZE_ASC -> GallerySortSpec(GallerySortField.FILE_SIZE, ascending = true)
    GallerySortOption.RESOLUTION_DESC -> GallerySortSpec(GallerySortField.RESOLUTION, ascending = false)
    GallerySortOption.RESOLUTION_ASC -> GallerySortSpec(GallerySortField.RESOLUTION, ascending = true)
    GallerySortOption.MIME_TYPE -> GallerySortSpec(GallerySortField.MIME_TYPE, ascending = true)
    GallerySortOption.FOLDER_TYPE -> GallerySortSpec(GallerySortField.FOLDER_TYPE, ascending = true)
}

fun GallerySortSpec.toSortOption(): GallerySortOption = when (field) {
    GallerySortField.DATE_TAKEN ->
        if (ascending) GallerySortOption.DATE_TAKEN_ASC else GallerySortOption.DATE_TAKEN_DESC
    GallerySortField.DATE_MODIFIED ->
        if (ascending) GallerySortOption.DATE_ASC else GallerySortOption.DATE_DESC
    GallerySortField.NAME ->
        if (ascending) GallerySortOption.NAME_ASC else GallerySortOption.NAME_DESC
    GallerySortField.FILE_SIZE ->
        if (ascending) GallerySortOption.SIZE_ASC else GallerySortOption.SIZE_DESC
    GallerySortField.RESOLUTION ->
        if (ascending) GallerySortOption.RESOLUTION_ASC else GallerySortOption.RESOLUTION_DESC
    GallerySortField.MIME_TYPE -> GallerySortOption.MIME_TYPE
    GallerySortField.FOLDER_TYPE -> GallerySortOption.FOLDER_TYPE
}

/**
 * Pure-Kotlin deterministic comparator suite shared by `Main`, `Hidden` (`.nomedia`), `LAN`,
 * `All Media`, `Favorites`, `Search`, `Places`, and `MediaViewerScreen` so grids and pagers
 * never diverge or fall back to raw inode/HashMap/Semaphore completion order.
 */
object GallerySortComparators {
    private const val MAX_EPOCH_SECONDS = 9_999_999_999L

    fun isDateSort(option: GallerySortOption): Boolean = when (option) {
        GallerySortOption.DATE_TAKEN_DESC,
        GallerySortOption.DATE_TAKEN_ASC,
        GallerySortOption.DATE_DESC,
        GallerySortOption.DATE_ASC -> true
        else -> false
    }

    /** Normalizes 10-digit epoch-seconds rows to milliseconds; passes 13-digit ms values through. */
    fun normalizeEpochMs(raw: Long): Long = when {
        raw <= 0L -> 0L
        raw in 1L..MAX_EPOCH_SECONDS -> raw * 1_000L
        else -> raw
    }

    fun normalizeEpochSec(raw: Long): Long = normalizeEpochMs(raw) / 1_000L

    fun effectiveDateModifiedMs(item: GalleryMediaItem): Long {
        if (item.dateModifiedMs > 0L) return item.dateModifiedMs
        val modMs = normalizeEpochMs(item.dateModifiedSec)
        return if (modMs > 0L) modMs else normalizeEpochMs(item.dateTakenMs)
    }

    fun effectiveDateTakenMs(item: GalleryMediaItem): Long {
        val takenMs = normalizeEpochMs(item.dateTakenMs)
        return if (takenMs > 0L) takenMs else effectiveDateModifiedMs(item)
    }

    fun effectiveFolderModifiedMs(folder: GalleryFolder): Long =
        if (folder.latestModifiedMs > 0L) folder.latestModifiedMs
        else normalizeEpochMs(folder.latestModifiedSec)

    fun effectiveDateMsForSort(item: GalleryMediaItem, option: GallerySortOption): Long = when (option) {
        GallerySortOption.DATE_DESC,
        GallerySortOption.DATE_ASC -> effectiveDateModifiedMs(item)
        else -> effectiveDateTakenMs(item)
    }

    fun compareNaturalCaseInsensitive(a: String, b: String): Int =
        AsciiCaseInsensitiveNaturalComparator.compare(a, b)

    fun compareAsciiCaseInsensitive(a: String, b: String): Int =
        AsciiCaseInsensitiveNaturalComparator.compareCaseInsensitive(a, b)

    private fun safeUri(item: GalleryMediaItem): String =
        runCatching { item.uri.toString() }.getOrNull().orEmpty()

    fun mediaComparator(option: GallerySortOption): Comparator<GalleryMediaItem> {
        val spec = option.toSortSpec()
        return mediaComparator(spec.field, spec.ascending)
    }

    fun mediaComparator(
        field: GallerySortField,
        ascending: Boolean
    ): Comparator<GalleryMediaItem> = Comparator { a, b ->
        if (a === b) return@Comparator 0
        val primaryRaw = when (field) {
            GallerySortField.DATE_TAKEN ->
                effectiveDateTakenMs(a).compareTo(effectiveDateTakenMs(b))
            GallerySortField.DATE_MODIFIED ->
                effectiveDateModifiedMs(a).compareTo(effectiveDateModifiedMs(b))
            GallerySortField.NAME ->
                compareNaturalCaseInsensitive(a.displayName, b.displayName)
            GallerySortField.FILE_SIZE ->
                a.sizeBytes.compareTo(b.sizeBytes)
            GallerySortField.RESOLUTION ->
                a.pixelCount.compareTo(b.pixelCount)
            GallerySortField.MIME_TYPE ->
                compareAsciiCaseInsensitive(a.mimeType, b.mimeType)
            GallerySortField.FOLDER_TYPE -> {
                val bucketCmp = compareNaturalCaseInsensitive(a.bucketName, b.bucketName)
                if (bucketCmp != 0) bucketCmp else a.mediaFamily.ordinal.compareTo(b.mediaFamily.ordinal)
            }
        }
        val directed = if (ascending) primaryRaw else -primaryRaw
        if (directed != 0) return@Comparator directed

        if (field != GallerySortField.NAME) {
            val nameRaw = compareNaturalCaseInsensitive(a.displayName, b.displayName)
            val nameCmp = if (ascending) nameRaw else -nameRaw
            if (nameCmp != 0) return@Comparator nameCmp
        }
        val uriCmp = safeUri(a).compareTo(safeUri(b))
        if (uriCmp != 0) return@Comparator uriCmp
        a.id.compareTo(b.id)
    }

    fun sortMediaItems(
        items: List<GalleryMediaItem>,
        option: GallerySortOption
    ): List<GalleryMediaItem> =
        if (items.size <= 1) items else items.sortedWith(mediaComparator(option))

    fun sortMediaItems(
        items: List<GalleryMediaItem>,
        field: GallerySortField,
        ascending: Boolean
    ): List<GalleryMediaItem> =
        if (items.size <= 1) items else items.sortedWith(mediaComparator(field, ascending))

    fun folderComparator(
        option: GallerySortOption,
        keepPinnedFirst: Boolean = true
    ): Comparator<GalleryFolder> {
        val spec = option.toSortSpec()
        val effectiveAscending = if (spec.field == GallerySortField.MIME_TYPE) false else spec.ascending
        return folderComparator(spec.field, effectiveAscending, keepPinnedFirst)
    }

    fun folderComparator(
        field: GallerySortField,
        ascending: Boolean,
        keepPinnedFirst: Boolean = true
    ): Comparator<GalleryFolder> = Comparator { a, b ->
        if (a === b) return@Comparator 0
        if (keepPinnedFirst) {
            val favCmp = b.isVirtualFavorites.compareTo(a.isVirtualFavorites)
            if (favCmp != 0) return@Comparator favCmp
            val pinCmp = b.isPinned.compareTo(a.isPinned)
            if (pinCmp != 0) return@Comparator pinCmp
        }
        val primaryRaw = when (field) {
            GallerySortField.DATE_TAKEN,
            GallerySortField.DATE_MODIFIED,
            GallerySortField.MIME_TYPE ->
                effectiveFolderModifiedMs(a).compareTo(effectiveFolderModifiedMs(b))
            GallerySortField.NAME ->
                compareNaturalCaseInsensitive(a.displayName, b.displayName)
            GallerySortField.FILE_SIZE -> {
                val sizeCmp = a.totalSizeBytes.compareTo(b.totalSizeBytes)
                if (sizeCmp != 0) sizeCmp else a.itemCount.compareTo(b.itemCount)
            }
            GallerySortField.RESOLUTION ->
                a.itemCount.compareTo(b.itemCount)
            GallerySortField.FOLDER_TYPE ->
                a.categoryType.ordinal.compareTo(b.categoryType.ordinal)
        }
        val directed = if (ascending) primaryRaw else -primaryRaw
        if (directed != 0) return@Comparator directed

        if (field != GallerySortField.NAME) {
            val nameRaw = compareNaturalCaseInsensitive(a.displayName, b.displayName)
            val nameCmp = if (ascending) nameRaw else -nameRaw
            if (nameCmp != 0) return@Comparator nameCmp
        }
        val relCmp = compareAsciiCaseInsensitive(a.relativePath, b.relativePath)
        if (relCmp != 0) return@Comparator relCmp
        a.bucketId.compareTo(b.bucketId)
    }

    fun sortFolders(
        folders: List<GalleryFolder>,
        option: GallerySortOption,
        keepPinnedFirst: Boolean = true
    ): List<GalleryFolder> =
        if (folders.size <= 1) folders else folders.sortedWith(folderComparator(option, keepPinnedFirst))

    fun nodeComparator(option: GallerySortOption): Comparator<ExplorerNode> {
        val spec = option.toSortSpec()
        val ascending = spec.ascending
        return Comparator { a, b ->
            if (a === b) return@Comparator 0
            val primaryRaw = when (spec.field) {
                GallerySortField.DATE_TAKEN,
                GallerySortField.DATE_MODIFIED ->
                    normalizeEpochMs(a.modifiedMs).compareTo(normalizeEpochMs(b.modifiedMs))
                GallerySortField.NAME ->
                    compareNaturalCaseInsensitive(a.name, b.name)
                GallerySortField.FILE_SIZE ->
                    a.sizeBytes.compareTo(b.sizeBytes)
                GallerySortField.RESOLUTION -> 0
                GallerySortField.MIME_TYPE ->
                    compareAsciiCaseInsensitive(a.mimeType, b.mimeType)
                GallerySortField.FOLDER_TYPE ->
                    compareNaturalCaseInsensitive(a.parentPath, b.parentPath)
            }
            val directed = if (ascending) primaryRaw else -primaryRaw
            if (directed != 0) return@Comparator directed

            if (spec.field != GallerySortField.NAME) {
                val nameRaw = compareNaturalCaseInsensitive(a.name, b.name)
                val nameCmp = if (ascending) nameRaw else -nameRaw
                if (nameCmp != 0) return@Comparator nameCmp
            }
            val uriCmp = a.uriString.compareTo(b.uriString)
            if (uriCmp != 0) return@Comparator uriCmp
            a.path.compareTo(b.path)
        }
    }

    fun sortExplorerNodes(
        nodes: List<ExplorerNode>,
        option: GallerySortOption
    ): List<ExplorerNode> =
        if (nodes.size <= 1) nodes else nodes.sortedWith(nodeComparator(option))
}

/**
 * Pure-JVM fast-scroll pill label formatting and non-jumping thumb fraction math shared by
 * `MediaThumbnailGrid` and `FoldersGridContent`.
 */
object GalleryFastScrollFormatter {

    fun formatMediaPillLabel(
        item: GalleryMediaItem,
        option: GallerySortOption,
        unknownLabel: String = "—",
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = formatMediaPillLabel(item, option.toSortSpec().field, unknownLabel, locale, zoneId)

    fun formatMediaPillLabel(
        item: GalleryMediaItem,
        field: GallerySortField,
        unknownLabel: String = "—",
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = when (field) {
        GallerySortField.DATE_TAKEN ->
            formatMonthYear(GallerySortComparators.effectiveDateTakenMs(item), unknownLabel, locale, zoneId)
        GallerySortField.DATE_MODIFIED ->
            formatMonthYear(GallerySortComparators.effectiveDateModifiedMs(item), unknownLabel, locale, zoneId)
        GallerySortField.NAME ->
            formatLeadingLetter(item.displayName)
        GallerySortField.FILE_SIZE ->
            formatCompactByteSize(item.sizeBytes)
        GallerySortField.RESOLUTION ->
            if (item.width > 0 && item.height > 0) "${item.width}×${item.height}" else unknownLabel
        GallerySortField.MIME_TYPE ->
            item.extension.uppercase(Locale.US)
                .ifBlank { item.mimeType.substringAfter('/').uppercase(Locale.US) }
                .ifBlank { unknownLabel }
        GallerySortField.FOLDER_TYPE ->
            formatLeadingLetter(item.bucketName)
    }

    fun formatFolderPillLabel(
        folder: GalleryFolder,
        option: GallerySortOption,
        unknownLabel: String = "—",
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = formatFolderPillLabel(folder, option.toSortSpec().field, unknownLabel, locale, zoneId)

    fun formatFolderPillLabel(
        folder: GalleryFolder,
        field: GallerySortField,
        unknownLabel: String = "—",
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = when (field) {
        GallerySortField.DATE_TAKEN,
        GallerySortField.DATE_MODIFIED ->
            formatMonthYear(GallerySortComparators.effectiveFolderModifiedMs(folder), unknownLabel, locale, zoneId)
        GallerySortField.NAME,
        GallerySortField.FOLDER_TYPE,
        GallerySortField.MIME_TYPE ->
            formatLeadingLetter(folder.displayName)
        GallerySortField.FILE_SIZE ->
            if (folder.totalSizeBytes > 0L) formatCompactByteSize(folder.totalSizeBytes) else "${folder.itemCount}"
        GallerySortField.RESOLUTION ->
            "${folder.itemCount}"
    }

    private fun formatMonthYear(
        epochMs: Long,
        unknownLabel: String,
        locale: Locale,
        zoneId: ZoneId
    ): String {
        if (epochMs <= 0L) return unknownLabel
        val fmt = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        return Instant.ofEpochMilli(epochMs).atZone(zoneId).format(fmt)
    }

    private fun formatLeadingLetter(raw: String): String {
        val ch = raw.trim().firstOrNull()
        return if (ch != null && ch.isLetter()) ch.uppercaseChar().toString() else "#"
    }

    fun formatCompactByteSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${kb.roundToInt().coerceAtLeast(1)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) {
            return if (mb >= 100.0) String.format(Locale.US, "%.0f MB", mb)
            else String.format(Locale.US, "%.1f MB", mb)
        }
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.1f GB", gb)
    }

    fun scrollFractionForViewport(
        firstVisibleIndex: Int,
        visibleItemCount: Int,
        totalSlots: Int
    ): Float {
        val maxFirst = (totalSlots - visibleItemCount.coerceAtLeast(1)).coerceAtLeast(0)
        return if (maxFirst <= 0) 0f
        else (firstVisibleIndex.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
    }

    fun targetScrollIndexForDrag(
        fraction: Float,
        visibleItemCount: Int,
        totalSlots: Int
    ): Int {
        val clamped = fraction.coerceIn(0f, 1f)
        if (totalSlots <= 1) return 0
        if (clamped >= 0.995f) return totalSlots - 1
        val maxFirst = (totalSlots - visibleItemCount.coerceAtLeast(1)).coerceAtLeast(1)
        return (clamped * maxFirst).roundToInt().coerceIn(0, totalSlots - 1)
    }

    fun anchorSlotForDrag(fraction: Float, totalSlots: Int): Int {
        if (totalSlots <= 1) return 0
        return (fraction.coerceIn(0f, 1f) * (totalSlots - 1)).roundToInt().coerceIn(0, totalSlots - 1)
    }
}

/**
 * Tracks Gallery sort-option transitions so grids immediately reset to `(0, 0)` and defeat
 * Compose's key-anchor jump when the newly sorted list arrives asynchronously.
 */
class GallerySortScrollResetTracker(initialSortOption: GallerySortOption) {
    private var activeSortOption: GallerySortOption = initialSortOption
    private var awaitingSortedOrderUntilMs: Long = 0L

    fun onSortOptionObserved(
        newOption: GallerySortOption,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (newOption == activeSortOption) return false
        activeSortOption = newOption
        awaitingSortedOrderUntilMs = nowMs + SORT_RESET_WINDOW_MS
        return true
    }

    fun onListOrderChanged(nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = awaitingSortedOrderUntilMs
        if (deadline <= 0L) return false
        awaitingSortedOrderUntilMs = 0L
        return nowMs <= deadline
    }

    fun onUserScrollStarted() {
        awaitingSortedOrderUntilMs = 0L
    }

    companion object {
        const val SORT_RESET_WINDOW_MS = 2_000L
    }
}
