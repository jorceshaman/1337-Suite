package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import java.util.Collections
import java.util.Locale

/**
 * OS/NAS auxiliary thumbnail sidecar metadata captured during directory scans without extra RPCs.
 */
data class FolderAuxSidecarHints(
    val hasWindowsThumbsDb: Boolean = false,
    val hasWindowsEhThumbsDb: Boolean = false,
    val hasWindowsEhThumbsVistaDb: Boolean = false,
    val hasSynologyEaDir: Boolean = false,
    val hasQnapThumbDir: Boolean = false,
    val hasThumbnailsDir: Boolean = false,
    val hasThumbsDir: Boolean = false,
    val exactSidecarNames: Set<String> = emptySet(),
    val smbFileIdsByLowerName: Map<String, Long> = emptyMap(),
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    val hasAnyThumbSource: Boolean
        get() = hasWindowsThumbsDb || hasWindowsEhThumbsDb || hasWindowsEhThumbsVistaDb ||
            hasSynologyEaDir || hasQnapThumbDir || hasThumbnailsDir || hasThumbsDir
}

/**
 * Shared filter rules for `.1337thumbs.pack` internal files and OS/NAS sidecars across local,
 * SAF, SMB, SFTP, FTPS, WebDAV, and Cryptomator listings. Zero-allocation on the hot scan path.
 */
object ExplorerSidecarFilter {
    const val PACK_FILE_NAME = ".1337thumbs.pack"
    const val PACK_TMP_FILE_NAME = ".1337thumbs.pack.tmp"
    private const val MAX_TRACKED_FILE_IDS = 4_096

    private val DB_TMP_NAME = MirroredThumbDbStore.DB_TMP_FILE_NAME
    private val MANIFEST_NAME = MirroredThumbDbStore.MANIFEST_FILE_NAME
    private val MANIFEST_TMP_NAME = "${MirroredThumbDbStore.MANIFEST_FILE_NAME}.tmp"

    fun isAlwaysExcludedPackFile(name: String): Boolean {
        val len = name.length
        if (len == 1 && name[0] == '.') return true
        if (len == 2 && name[0] == '.' && name[1] == '.') return true
        if (len == 0 || name[0] != '.' && name[0] != 't' && name[0] != 'T') return false
        return name.equals(PACK_FILE_NAME, ignoreCase = true) ||
            name.equals(PACK_TMP_FILE_NAME, ignoreCase = true) ||
            name.equals(DB_TMP_NAME, ignoreCase = true) ||
            name.equals(MANIFEST_NAME, ignoreCase = true) ||
            name.equals(MANIFEST_TMP_NAME, ignoreCase = true)
    }

    fun isAuxHiddenSidecar(name: String): Boolean {
        if (name.isEmpty()) return false
        return when (name[0]) {
            't', 'T' -> name.equals("thumbs.db", ignoreCase = true)
            'e', 'E' -> name.equals("ehthumbs.db", ignoreCase = true) ||
                name.equals("ehthumbs_vista.db", ignoreCase = true)
            'd', 'D' -> name.equals("desktop.ini", ignoreCase = true)
            '.' -> name.equals(".ds_store", ignoreCase = true) ||
                name.equals(".@__thumb", ignoreCase = true)
            '@' -> name.equals("@eadir", ignoreCase = true)
            else -> false
        }
    }

    fun isKnownPremadeHint(name: String): Boolean {
        if (name.isEmpty()) return false
        return when (name[0]) {
            't', 'T' -> name.equals("thumbs.db", ignoreCase = true)
            'e', 'E' -> name.equals("ehthumbs.db", ignoreCase = true) ||
                name.equals("ehthumbs_vista.db", ignoreCase = true)
            '@' -> name.equals("@eadir", ignoreCase = true)
            '.' -> name.equals(".@__thumb", ignoreCase = true) ||
                name.equals(".thumbnails", ignoreCase = true) ||
                name.equals(".thumbs", ignoreCase = true)
            else -> false
        }
    }

    fun shouldHideFromListing(name: String, includeHidden: Boolean, isHiddenAttrOrDot: Boolean): Boolean {
        if (isAlwaysExcludedPackFile(name)) return true
        if (!includeHidden && (isHiddenAttrOrDot || isAuxHiddenSidecar(name))) return true
        return false
    }

    fun collectHintsBuilder(): HintsBuilder = HintsBuilder()

    class HintsBuilder {
        private var hasThumbsDb = false
        private var hasEhThumbsDb = false
        private var hasEhThumbsVistaDb = false
        private var hasEaDir = false
        private var hasQnap = false
        private var hasThumbnails = false
        private var hasThumbs = false
        private var exactNames: LinkedHashSet<String>? = null
        private var fileIds: HashMap<String, Long>? = null

        private fun addExact(name: String) {
            val set = exactNames ?: LinkedHashSet<String>(4).also { exactNames = it }
            set.add(name)
        }

        fun observe(name: String, fileId: Long = 0L) {
            if (name.isEmpty()) return
            when (name[0]) {
                't', 'T' -> if (name.equals("thumbs.db", ignoreCase = true)) { hasThumbsDb = true; addExact(name) }
                'e', 'E' -> when {
                    name.equals("ehthumbs.db", ignoreCase = true) -> { hasEhThumbsDb = true; addExact(name) }
                    name.equals("ehthumbs_vista.db", ignoreCase = true) -> { hasEhThumbsVistaDb = true; addExact(name) }
                }
                '@' -> if (name.equals("@eadir", ignoreCase = true)) { hasEaDir = true; addExact(name) }
                '.' -> when {
                    name.equals(".@__thumb", ignoreCase = true) -> { hasQnap = true; addExact(name) }
                    name.equals(".thumbnails", ignoreCase = true) -> { hasThumbnails = true; addExact(name) }
                    name.equals(".thumbs", ignoreCase = true) -> { hasThumbs = true; addExact(name) }
                }
            }
            if (fileId != 0L && (fileIds?.size ?: 0) < MAX_TRACKED_FILE_IDS &&
                !isAlwaysExcludedPackFile(name) && !isAuxHiddenSidecar(name)
            ) {
                val map = fileIds ?: HashMap<String, Long>().also { fileIds = it }
                map[name.lowercase(Locale.ROOT)] = fileId
            }
        }

        fun build(): FolderAuxSidecarHints {
            val keepIds = (hasEhThumbsDb || hasEhThumbsVistaDb) && fileIds != null && fileIds!!.isNotEmpty()
            return FolderAuxSidecarHints(
                hasWindowsThumbsDb = hasThumbsDb,
                hasWindowsEhThumbsDb = hasEhThumbsDb,
                hasWindowsEhThumbsVistaDb = hasEhThumbsVistaDb,
                hasSynologyEaDir = hasEaDir,
                hasQnapThumbDir = hasQnap,
                hasThumbnailsDir = hasThumbnails,
                hasThumbsDir = hasThumbs,
                exactSidecarNames = exactNames?.toSet() ?: emptySet(),
                smbFileIdsByLowerName = if (keepIds) fileIds!! else emptyMap()
            )
        }
    }
}

/**
 * Bounded LRU cache storing [FolderAuxSidecarHints] observed during directory listings so the
 * thumbnail seeder runs without extra `stat()` or directory probes when no sidecars exist.
 */
object FolderAuxSidecarHintsRegistry {
    private const val MAX_FOLDERS = 128

    private val cache: MutableMap<String, FolderAuxSidecarHints> = Collections.synchronizedMap(
        object : LinkedHashMap<String, FolderAuxSidecarHints>(MAX_FOLDERS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FolderAuxSidecarHints>?): Boolean =
                size > MAX_FOLDERS
        }
    )

    private fun key(mountId: String, folderPath: String): String =
        "$mountId::${ExplorerPathUtils.normalizePath(folderPath)}"

    fun record(mountId: String, folderPath: String, hints: FolderAuxSidecarHints) {
        cache[key(mountId, folderPath)] = hints
    }

    fun get(mountId: String, folderPath: String): FolderAuxSidecarHints? =
        cache[key(mountId, folderPath)]

    fun invalidate(mountId: String, folderPath: String? = null) {
        if (folderPath == null) {
            synchronized(cache) { cache.keys.removeAll { it.startsWith("$mountId::") } }
        } else {
            cache.remove(key(mountId, folderPath))
        }
    }

    fun clear() = cache.clear()
}
