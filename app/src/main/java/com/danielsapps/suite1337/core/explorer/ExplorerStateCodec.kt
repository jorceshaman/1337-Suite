package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.util.UUID

data class PersistedExplorerTab(
    val tabId: String,
    val mountId: String,
    val path: String,
    val title: String,
    val customTitle: String = "",
    val viewMode: String = "",
    val history: List<Pair<String, String>> = emptyList()
)

data class PersistedSafMount(
    val mountId: String,
    val treeUriString: String,
    val label: String,
    val addedAtMs: Long
)

/**
 * Pure-Kotlin delimiter-based serialization for File Explorer tabs, bookmarks, and SAF mounts.
 * Avoids `org.json` and Android framework APIs so unit tests run directly on the JVM.
 */
object ExplorerStateCodec {

    private const val RECORD_SEP = "\u001E"
    private const val FIELD_SEP = "\u001F"
    private const val HIST_ENTRY_SEP = "\u001D"
    private const val HIST_PAIR_SEP = "\u001C"

    private fun clean(raw: String): String =
        raw.replace(RECORD_SEP, "")
            .replace(FIELD_SEP, "")
            .replace(HIST_ENTRY_SEP, "")
            .replace(HIST_PAIR_SEP, "")

    fun serializeTabs(tabs: List<PersistedExplorerTab>): String {
        return tabs.asSequence()
            .filter { it.tabId.isNotBlank() && it.mountId.isNotBlank() && it.path.isNotBlank() }
            .joinToString(RECORD_SEP) { tab ->
                val base = listOf(
                    clean(tab.tabId),
                    clean(tab.mountId),
                    clean(tab.path),
                    clean(tab.title)
                )
                if (tab.customTitle.isEmpty() && tab.viewMode.isEmpty() && tab.history.isEmpty()) {
                    base.joinToString(FIELD_SEP)
                } else {
                    val encodedHistory = tab.history.joinToString(HIST_ENTRY_SEP) { (mId, p) ->
                        "${clean(mId)}$HIST_PAIR_SEP${clean(p)}"
                    }
                    (base + listOf(clean(tab.customTitle), clean(tab.viewMode), encodedHistory))
                        .joinToString(FIELD_SEP)
                }
            }
    }

    private val PERCENT_NULL_REGEX = Regex("(?i)%00")

    private fun stripNulls(raw: String): String =
        raw.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "").trim()

    private fun sanitizePersistedPathField(raw: String): String {
        val stripped = raw.replace(PERCENT_NULL_REGEX, "").replace("\u0000", "").trim()
        if (stripped.isEmpty()) return ""
        return stripped.split('/')
            .joinToString("/") { it.trim() }
            .let { if (stripped.startsWith("/") && !it.startsWith("/")) "/$it" else it }
    }

    fun parseTabs(raw: String?): List<PersistedExplorerTab> {
        if (raw.isNullOrBlank()) return emptyList()
        val seenIds = HashSet<String>()
        return raw.split(RECORD_SEP).mapNotNull { record ->
            val parts = record.split(FIELD_SEP)
            if (parts.size < 4) return@mapNotNull null
            val rawTabId = stripNulls(parts[0])
            val mountId = stripNulls(parts[1])
            val path = sanitizePersistedPathField(parts[2])
            val rawTitle = stripNulls(parts[3]).ifBlank { "Folder" }
            val title = if (rawTitle.contains("%20", ignoreCase = true) || rawTitle.contains("://")) {
                SmbUriAndHostResolver.decodeSingleUriSegment(rawTitle).ifBlank { "Folder" }
            } else {
                rawTitle
            }
            val customTitle = stripNulls(parts.getOrNull(4).orEmpty())
            val viewMode = stripNulls(parts.getOrNull(5).orEmpty())
            val historyRaw = parts.getOrNull(6).orEmpty()
            val history = if (historyRaw.isBlank()) {
                emptyList()
            } else {
                historyRaw.split(HIST_ENTRY_SEP).mapNotNull { pairRaw ->
                    val sep = pairRaw.indexOf(HIST_PAIR_SEP)
                    if (sep <= 0 || sep + 1 >= pairRaw.length) null
                    else {
                        val hMount = stripNulls(pairRaw.substring(0, sep))
                        val hPath = sanitizePersistedPathField(pairRaw.substring(sep + 1))
                        if (hMount.isEmpty() || hPath.isEmpty()) null else hMount to hPath
                    }
                }
            }
            if (mountId.isEmpty() || path.isEmpty()) {
                null
            } else {
                val uniqueTabId = if (rawTabId.isNotEmpty() && seenIds.add(rawTabId)) {
                    rawTabId
                } else {
                    UUID.randomUUID().toString().also { seenIds.add(it) }
                }
                PersistedExplorerTab(
                    tabId = uniqueTabId,
                    mountId = mountId,
                    path = path,
                    title = title,
                    customTitle = customTitle,
                    viewMode = viewMode,
                    history = history
                )
            }
        }
    }

    fun serializeBookmarks(bookmarks: List<ExplorerBookmark>): String {
        return bookmarks.asSequence()
            .filter { it.id.isNotBlank() && it.mountId.isNotBlank() && it.path.isNotBlank() }
            .joinToString(RECORD_SEP) { bm ->
                listOf(
                    clean(bm.id),
                    clean(bm.label),
                    clean(bm.mountId),
                    clean(bm.path),
                    bm.addedAtMs.toString()
                ).joinToString(FIELD_SEP)
            }
    }

    fun parseBookmarks(raw: String?): List<ExplorerBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(RECORD_SEP).mapNotNull { record ->
            val parts = record.split(FIELD_SEP)
            if (parts.size < 5) return@mapNotNull null
            val id = stripNulls(parts[0])
            val label = stripNulls(parts[1])
            val mountId = stripNulls(parts[2])
            val path = sanitizePersistedPathField(parts[3])
            val addedAtMs = parts[4].trim().toLongOrNull() ?: 0L
            if (id.isEmpty() || mountId.isEmpty() || path.isEmpty()) {
                null
            } else {
                ExplorerBookmark(
                    id = id,
                    label = label.ifBlank { path.substringAfterLast('/').ifBlank { "Root" } },
                    mountId = mountId,
                    path = path,
                    addedAtMs = addedAtMs
                )
            }
        }
    }

    fun serializeSafMounts(mounts: List<PersistedSafMount>): String {
        return mounts.asSequence()
            .filter { it.mountId.isNotBlank() && it.treeUriString.isNotBlank() }
            .joinToString(RECORD_SEP) { m ->
                listOf(
                    clean(m.mountId),
                    clean(m.treeUriString),
                    clean(m.label),
                    m.addedAtMs.toString()
                ).joinToString(FIELD_SEP)
            }
    }

    fun parseSafMounts(raw: String?): List<PersistedSafMount> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(RECORD_SEP).mapNotNull { record ->
            val parts = record.split(FIELD_SEP)
            if (parts.size < 4) return@mapNotNull null
            val mountId = parts[0].trim()
            val uriStr = parts[1].trim()
            val label = parts[2].trim()
            val addedAt = parts[3].trim().toLongOrNull() ?: 0L
            if (mountId.isEmpty() || uriStr.isEmpty()) {
                null
            } else {
                PersistedSafMount(
                    mountId = mountId,
                    treeUriString = uriStr,
                    label = label.ifBlank { "External Storage" },
                    addedAtMs = addedAt
                )
            }
        }
    }
}
