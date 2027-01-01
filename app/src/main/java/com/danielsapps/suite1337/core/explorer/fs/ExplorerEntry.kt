package com.danielsapps.suite1337.core.explorer.fs

import androidx.compose.runtime.Immutable
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaFormatSpec
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.util.Locale

/**
 * Rare per-entry metadata allocated ONLY when non-default (e.g., Nextcloud properties, SAF document
 * URIs, archive child counts, privileged owner/group strings, or single-item `stat()` details).
 * Normal directory-scan entries keep `extras = null`.
 */
@Immutable
internal class ExplorerEntryExtras(
    val explicitPath: String? = null,
    val explicitUriString: String? = null,
    val explicitMimeType: String? = null,
    val explicitExtension: String? = null,
    val permissionsLabel: String? = null,
    val ownerGroupLabel: String? = null,
    val childCountHint: Int? = null,
    val remoteFileId: String? = null,
    val etag: String? = null,
    val tags: List<String> = emptyList(),
    val nextcloudPermissions: String? = null,
    val createdAtMs: Long = 0L,
    val lastAccessedMs: Long = 0L,
    val allocatedBytes: Long = -1L,
    val smbAttributesMask: Long = 0L,
    val ownerName: String? = null,
    val groupName: String? = null
)

/**
 * 32-bit bit-packed flags layout for [ExplorerEntry.packedFlags].
 *
 * - Bit 0: `isDirectory`
 * - Bit 1: `isHidden`
 * - Bit 2: `isSymlink`
 * - Bit 3: `isVisualMedia`
 * - Bit 4: `isVideo` (`isImage == isVisualMedia && !isVideo`)
 * - Bit 5: `hasNomediaSentinel`
 * - Bit 6: `isReadable`
 * - Bit 7: `isWritable`
 * - Bit 8: `hasRwxMode`
 * - Bits 9..12 (4 bits): `baseIconOrdinal` ([ExplorerBaseIconType.ordinal])
 * - Bits 13..24 (12 bits): `rwxModeBits` (`0..0xFFF`, including setuid/setgid/sticky)
 * - Bits 25..28 (4 bits): `providerOrdinal` ([ExplorerProviderType.ordinal])
 * - Bit 29: `isFavorite`
 * - Bit 30: `isEncrypted`
 * - Bit 31: `hasRemotePreview`
 */
object ExplorerEntryFlags {
    const val FLAG_DIRECTORY: Int = 1 shl 0
    const val FLAG_HIDDEN: Int = 1 shl 1
    const val FLAG_SYMLINK: Int = 1 shl 2
    const val FLAG_VISUAL_MEDIA: Int = 1 shl 3
    const val FLAG_VIDEO: Int = 1 shl 4
    const val FLAG_NOMEDIA_SENTINEL: Int = 1 shl 5
    const val FLAG_READABLE: Int = 1 shl 6
    const val FLAG_WRITABLE: Int = 1 shl 7
    const val FLAG_HAS_RWX_MODE: Int = 1 shl 8
    const val BASE_ICON_SHIFT: Int = 9
    const val BASE_ICON_MASK: Int = 0xF shl BASE_ICON_SHIFT
    const val RWX_SHIFT: Int = 13
    const val RWX_MASK: Int = 0xFFF shl RWX_SHIFT
    const val PROVIDER_SHIFT: Int = 25
    const val PROVIDER_MASK: Int = 0xF shl PROVIDER_SHIFT
    const val FLAG_FAVORITE: Int = 1 shl 29
    const val FLAG_ENCRYPTED: Int = 1 shl 30
    const val FLAG_REMOTE_PREVIEW: Int = 1 shl 31

    internal val PROVIDER_ENTRIES: Array<ExplorerProviderType> = ExplorerProviderType.entries.toTypedArray()
    internal val ICON_ENTRIES: Array<ExplorerBaseIconType> = ExplorerBaseIconType.entries.toTypedArray()

    fun pack(
        providerType: ExplorerProviderType,
        isDirectory: Boolean,
        isHidden: Boolean,
        isSymlink: Boolean,
        isVisualMedia: Boolean,
        isVideo: Boolean,
        baseIconOrdinal: Int,
        rwxModeBits: Int?,
        hasNomediaSentinel: Boolean = false,
        isReadable: Boolean = true,
        isWritable: Boolean = true,
        isFavorite: Boolean = false,
        isEncrypted: Boolean = false,
        hasRemotePreview: Boolean = false
    ): Int {
        var f = 0
        if (isDirectory) f = f or FLAG_DIRECTORY
        if (isHidden) f = f or FLAG_HIDDEN
        if (isSymlink) f = f or FLAG_SYMLINK
        if (isVisualMedia) f = f or FLAG_VISUAL_MEDIA
        if (isVideo) f = f or FLAG_VIDEO
        if (hasNomediaSentinel) f = f or FLAG_NOMEDIA_SENTINEL
        if (isReadable) f = f or FLAG_READABLE
        if (isWritable) f = f or FLAG_WRITABLE
        if (rwxModeBits != null) {
            f = f or FLAG_HAS_RWX_MODE or ((rwxModeBits and 0xFFF) shl RWX_SHIFT)
        }
        f = f or ((baseIconOrdinal and 0xF) shl BASE_ICON_SHIFT)
        f = f or ((providerType.ordinal and 0xF) shl PROVIDER_SHIFT)
        if (isFavorite) f = f or FLAG_FAVORITE
        if (isEncrypted) f = f or FLAG_ENCRYPTED
        if (hasRemotePreview) f = f or FLAG_REMOTE_PREVIEW
        return f
    }

    fun isDirectory(flags: Int): Boolean = (flags and FLAG_DIRECTORY) != 0
    fun isHidden(flags: Int): Boolean = (flags and FLAG_HIDDEN) != 0
    fun isSymlink(flags: Int): Boolean = (flags and FLAG_SYMLINK) != 0
    fun isVisualMedia(flags: Int): Boolean = (flags and FLAG_VISUAL_MEDIA) != 0
    fun isVideo(flags: Int): Boolean = (flags and FLAG_VIDEO) != 0
    fun hasNomediaSentinel(flags: Int): Boolean = (flags and FLAG_NOMEDIA_SENTINEL) != 0
    fun isReadable(flags: Int): Boolean = (flags and FLAG_READABLE) != 0
    fun isWritable(flags: Int): Boolean = (flags and FLAG_WRITABLE) != 0
    fun hasRwxMode(flags: Int): Boolean = (flags and FLAG_HAS_RWX_MODE) != 0
    fun rwxModeBits(flags: Int): Int = (flags ushr RWX_SHIFT) and 0xFFF
    fun baseIconOrdinal(flags: Int): Int = (flags ushr BASE_ICON_SHIFT) and 0xF
    fun providerOrdinal(flags: Int): Int = (flags ushr PROVIDER_SHIFT) and 0xF
    fun isFavorite(flags: Int): Boolean = (flags and FLAG_FAVORITE) != 0
    fun isEncrypted(flags: Int): Boolean = (flags and FLAG_ENCRYPTED) != 0
    fun hasRemotePreview(flags: Int): Boolean = (flags and FLAG_REMOTE_PREVIEW) != 0

    fun providerType(flags: Int): ExplorerProviderType {
        val ord = providerOrdinal(flags)
        return if (ord in PROVIDER_ENTRIES.indices) PROVIDER_ENTRIES[ord] else ExplorerProviderType.LOCAL_DIRECT
    }

    fun baseIconType(flags: Int): ExplorerBaseIconType {
        val ord = baseIconOrdinal(flags)
        return if (ord in ICON_ENTRIES.indices) ICON_ENTRIES[ord] else ExplorerBaseIconType.GENERIC_FILE
    }
}

/**
 * Zero-allocation extension classifier backed by a static open-addressed primitive `Long` table
 * packing up to 8 ASCII lowercase chars into a single 64-bit key.
 */
object ExplorerEntryClassifier {
    private const val TABLE_SIZE = 512 // power of two; load factor < 0.45
    private const val TABLE_MASK = TABLE_SIZE - 1
    private const val META_VISUAL = 1 shl 8
    private const val META_VIDEO = 1 shl 9

    private val RAW_EXTRA_IMAGES = arrayOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "pef", "srw", "rwl", "nrw")
    private val MODERN_EXTRA_IMAGES = arrayOf("gif", "webp", "apng", "avif", "heic", "heif", "jpg", "jpeg", "png", "bmp", "jxl", "tif", "tiff", "psd", "qoi", "ico", "svg")
    private val EXTRA_VIDEOS = arrayOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "3g2", "ts", "m2ts", "mts", "flv", "wmv", "mpg", "mpeg", "ogv", "asf", "vob")
    private val ARCHIVE_EXTS = arrayOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "tbz", "xz", "txz", "zst", "zstd", "tzst", "iso", "udf", "cab")
    private val COMIC_EXTS = arrayOf("cbz", "cbr", "cb7", "cbt")
    private val EBOOK_EXTS = arrayOf("epub", "mobi", "azw", "azw3", "kf8", "fb2", "docx", "odt", "smil")
    private val SQLITE_EXTS = arrayOf("db", "sqlite", "sqlite3", "db3", "s3db")
    private val APK_BUNDLE_EXTS = arrayOf("apks", "xapk", "apkm")
    private val TEXT_EXTS = arrayOf(
        "txt", "md", "markdown", "log", "csv", "tsv", "json", "xml", "yaml", "yml",
        "html", "htm", "css", "js", "ts", "kt", "kts", "java", "py", "sh", "bash", "zsh",
        "bat", "ini", "conf", "cfg", "toml", "sql", "gradle", "env",
        "diff", "patch", "srt", "ass", "vtt", "sub", "lrc", "nfo"
    )

    private val tableKeys = LongArray(TABLE_SIZE)
    private val tableMeta = IntArray(TABLE_SIZE)

    init {
        fun register(ext: String, icon: ExplorerBaseIconType, visual: Boolean = false, video: Boolean = false) {
            val key = packAsciiExt(ext, 0, ext.length)
            if (key == 0L) return
            var meta = icon.ordinal
            if (visual) meta = meta or META_VISUAL
            if (video) meta = meta or META_VIDEO
            var idx = mixIndex(key)
            while (tableKeys[idx] != 0L && tableKeys[idx] != key) {
                idx = (idx + 1) and TABLE_MASK
            }
            tableKeys[idx] = key
            tableMeta[idx] = meta
        }

        // Register general text/archive first, then higher-priority media/package icons
        TEXT_EXTS.forEach { register(it, ExplorerBaseIconType.CODE_TEXT) }
        SQLITE_EXTS.forEach { register(it, ExplorerBaseIconType.SQLITE) }
        register("onnx", ExplorerBaseIconType.ONNX)
        register("pdf", ExplorerBaseIconType.PDF)
        EBOOK_EXTS.forEach { register(it, ExplorerBaseIconType.EPUB) }
        ARCHIVE_EXTS.forEach { register(it, ExplorerBaseIconType.ARCHIVE) }
        COMIC_EXTS.forEach { register(it, ExplorerBaseIconType.ARCHIVE) }
        register("apk", ExplorerBaseIconType.ANDROID_APK)
        APK_BUNDLE_EXTS.forEach { register(it, ExplorerBaseIconType.ANDROID_APK) }
        MediaFormatRegistry.ALL_AUDIO_LIKE_EXTENSIONS.forEach { register(it, ExplorerBaseIconType.AUDIO) }
        MediaFormatRegistry.IMAGE_EXTENSIONS.forEach { register(it, ExplorerBaseIconType.IMAGE, visual = true) }
        RAW_EXTRA_IMAGES.forEach { register(it, ExplorerBaseIconType.IMAGE, visual = true) }
        MODERN_EXTRA_IMAGES.forEach { register(it, ExplorerBaseIconType.IMAGE, visual = true) }
        MediaFormatRegistry.VIDEO_EXTENSIONS.forEach { register(it, ExplorerBaseIconType.VIDEO, visual = true, video = true) }
        EXTRA_VIDEOS.forEach { register(it, ExplorerBaseIconType.VIDEO, visual = true, video = true) }
    }

    /** Returns packed metadata: low 8 bits = `baseIconOrdinal`, bit 8 = `isVisualMedia`, bit 9 = `isVideo`. */
    fun classifyMeta(name: String, isDirectory: Boolean, mimeHint: String? = null): Int {
        if (isDirectory) return ExplorerBaseIconType.FOLDER.ordinal
        if (endsWithIgnoreCase(name, ".1337layers")) {
            return ExplorerBaseIconType.IMAGE.ordinal or META_VISUAL
        }
        val lastDot = name.lastIndexOf('.')
        if (lastDot > 0 && lastDot < name.length - 1) {
            val extLen = name.length - lastDot - 1
            if (extLen <= 8) {
                val key = packAsciiExt(name, lastDot + 1, name.length)
                if (key != 0L) {
                    var idx = mixIndex(key)
                    while (true) {
                        val slot = tableKeys[idx]
                        if (slot == 0L) break
                        if (slot == key) {
                            val meta = tableMeta[idx]
                            // .fb2.zip upgrades icon to EPUB while remaining browsable archive checkable via extension
                            if ((meta and 0xFF) == ExplorerBaseIconType.ARCHIVE.ordinal && endsWithIgnoreCase(name, ".fb2.zip")) {
                                return ExplorerBaseIconType.EPUB.ordinal
                            }
                            return meta
                        }
                        idx = (idx + 1) and TABLE_MASK
                    }
                }
            } else if (endsWithIgnoreCase(name, ".properties")) {
                return ExplorerBaseIconType.CODE_TEXT.ordinal
            }
        }
        if (!mimeHint.isNullOrEmpty()) {
            return when {
                mimeHint.startsWith("image/", ignoreCase = true) -> ExplorerBaseIconType.IMAGE.ordinal or META_VISUAL
                mimeHint.startsWith("video/", ignoreCase = true) -> ExplorerBaseIconType.VIDEO.ordinal or META_VISUAL or META_VIDEO
                mimeHint.startsWith("audio/", ignoreCase = true) -> ExplorerBaseIconType.AUDIO.ordinal
                mimeHint.equals("application/pdf", ignoreCase = true) -> ExplorerBaseIconType.PDF.ordinal
                mimeHint.startsWith("text/", ignoreCase = true) -> ExplorerBaseIconType.CODE_TEXT.ordinal
                else -> ExplorerBaseIconType.GENERIC_FILE.ordinal
            }
        }
        return ExplorerBaseIconType.GENERIC_FILE.ordinal
    }

    fun isVisualMeta(meta: Int): Boolean = (meta and META_VISUAL) != 0
    fun isVideoMeta(meta: Int): Boolean = (meta and META_VIDEO) != 0
    fun iconOrdinalMeta(meta: Int): Int = meta and 0xFF

    private fun packAsciiExt(s: String, start: Int, end: Int): Long {
        val len = end - start
        if (len <= 0 || len > 8) return 0L
        var key = 0L
        for (i in start until end) {
            val ch = s[i]
            val code = ch.code
            if (code <= 0 || code >= 128) return 0L
            val lower = if (code in 65..90) code + 32 else code
            key = (key shl 8) or lower.toLong()
        }
        return key
    }

    private fun mixIndex(key: Long): Int {
        val h = key xor (key ushr 33)
        return (h * -0xae502812aa7333L).ushr(55).toInt() and TABLE_MASK
    }

    internal fun endsWithIgnoreCase(s: String, suffix: String): Boolean =
        s.length >= suffix.length && s.regionMatches(s.length - suffix.length, suffix, 0, suffix.length, ignoreCase = true)
}

/**
 * Compact shared-parent Explorer directory entry eliminating per-item URI, lowercase, extension,
 * MIME, and subtitle String multiplication across 45,000–100,000+ file directories.
 */
@Immutable
class ExplorerEntry private constructor(
    val parentUri: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val packedFlags: Int,
    val symlinkTarget: String?,
    val mountId: String,
    val parentPath: String,
    internal val extras: ExplorerEntryExtras?
) {
    /** Backward-compatible secondary constructor matching legacy `ExplorerNode(...)` call sites. */
    constructor(
        mountId: String,
        providerType: ExplorerProviderType,
        path: String,
        name: String,
        kind: ExplorerNodeKind,
        sizeBytes: Long,
        lastModifiedMs: Long,
        mimeType: String = "",
        extension: String = "",
        uriString: String,
        isHidden: Boolean,
        hasNomediaSentinel: Boolean = false,
        isReadable: Boolean = true,
        isWritable: Boolean = true,
        childCountHint: Int? = null,
        permissionsLabel: String? = null,
        ownerGroupLabel: String? = null,
        modeOctal: Int? = null,
        symlinkTarget: String? = null,
        remoteFileId: String? = null,
        etag: String? = null,
        isFavorite: Boolean = false,
        tags: List<String> = emptyList(),
        hasRemotePreview: Boolean = false,
        isEncrypted: Boolean = false,
        nextcloudPermissions: String? = null,
        createdAtMs: Long = 0L,
        lastAccessedMs: Long = 0L,
        allocatedBytes: Long = -1L,
        smbAttributesMask: Long = 0L,
        ownerName: String? = null,
        groupName: String? = null
    ) : this(
        parentUri = deriveParentUriForPath(providerType, mountId, path, uriString),
        name = name,
        sizeBytes = sizeBytes,
        modifiedMs = lastModifiedMs,
        packedFlags = packFromLegacy(
            providerType = providerType,
            name = name,
            kind = kind,
            mimeType = mimeType,
            extension = extension,
            isHidden = isHidden,
            hasNomediaSentinel = hasNomediaSentinel,
            isReadable = isReadable,
            isWritable = isWritable,
            modeOctal = modeOctal,
            isFavorite = isFavorite,
            isEncrypted = isEncrypted,
            hasRemotePreview = hasRemotePreview
        ),
        symlinkTarget = symlinkTarget,
        mountId = mountId,
        parentPath = deriveParentPath(path),
        extras = buildExtrasIfNeeded(
            explicitPath = path.takeIf { it != joinParentAndName(deriveParentPath(path), name) },
            explicitUriString = uriString.takeIf {
                val builtParent = deriveParentUriForPath(providerType, mountId, path, uriString)
                val expected = buildChildUri(builtParent, name, providerType)
                it != expected
            },
            explicitMimeType = mimeType.takeIf { it.isNotEmpty() && it != ExplorerPathUtils.guessMimeType(name, kind == ExplorerNodeKind.DIRECTORY) },
            explicitExtension = extension.takeIf {
                val defaultExt = ExplorerPathUtils.splitStemAndExtension(name, kind == ExplorerNodeKind.DIRECTORY).second
                it.isNotEmpty() && !it.equals(defaultExt, ignoreCase = true)
            },
            permissionsLabel = permissionsLabel,
            ownerGroupLabel = ownerGroupLabel,
            childCountHint = childCountHint,
            remoteFileId = remoteFileId,
            etag = etag,
            tags = tags,
            nextcloudPermissions = nextcloudPermissions,
            createdAtMs = createdAtMs,
            lastAccessedMs = lastAccessedMs,
            allocatedBytes = allocatedBytes,
            smbAttributesMask = smbAttributesMask,
            ownerName = ownerName,
            groupName = groupName
        )
    )

    val providerType: ExplorerProviderType get() = ExplorerEntryFlags.providerType(packedFlags)
    val isDirectory: Boolean get() = ExplorerEntryFlags.isDirectory(packedFlags)
    val isHidden: Boolean get() = ExplorerEntryFlags.isHidden(packedFlags)
    val isSymlink: Boolean get() = ExplorerEntryFlags.isSymlink(packedFlags)
    val isVisualMedia: Boolean get() = ExplorerEntryFlags.isVisualMedia(packedFlags)
    val isVideo: Boolean get() = ExplorerEntryFlags.isVideo(packedFlags)
    val isImage: Boolean get() = isVisualMedia && !isVideo
    val isFile: Boolean get() = !isDirectory && !isSymlink
    val hasNomediaSentinel: Boolean get() = ExplorerEntryFlags.hasNomediaSentinel(packedFlags)
    val isReadable: Boolean get() = ExplorerEntryFlags.isReadable(packedFlags)
    val isWritable: Boolean get() = ExplorerEntryFlags.isWritable(packedFlags)
    val baseIconOrdinal: Int get() = ExplorerEntryFlags.baseIconOrdinal(packedFlags)
    val baseIconType: ExplorerBaseIconType get() = ExplorerEntryFlags.baseIconType(packedFlags)
    val rwxModeBits: Int get() = ExplorerEntryFlags.rwxModeBits(packedFlags)
    val modeOctal: Int? get() = if (ExplorerEntryFlags.hasRwxMode(packedFlags)) rwxModeBits else null
    val isFavorite: Boolean get() = ExplorerEntryFlags.isFavorite(packedFlags)
    val isEncrypted: Boolean get() = ExplorerEntryFlags.isEncrypted(packedFlags)
    val hasRemotePreview: Boolean get() = ExplorerEntryFlags.hasRemotePreview(packedFlags)
    val lastModifiedMs: Long get() = modifiedMs
    val kind: ExplorerNodeKind
        get() = when {
            isSymlink -> ExplorerNodeKind.SYMLINK
            isDirectory -> ExplorerNodeKind.DIRECTORY
            else -> ExplorerNodeKind.FILE
        }

    val hasResolvableUri: Boolean
        get() = parentUri.isNotEmpty() || !extras?.explicitUriString.isNullOrBlank()

    /** Computed on demand from `(parentUri, name)` so off-screen entries retain 0 URI strings. */
    val uri: String
        get() = extras?.explicitUriString ?: buildChildUri(parentUri, name, providerType)

    val uriString: String get() = uri

    /** Computed on demand from `(parentPath, name)` so off-screen entries retain 0 path strings. */
    val path: String
        get() = extras?.explicitPath ?: joinParentAndName(parentPath, name)

    val extension: String
        get() = extras?.explicitExtension ?: ExplorerPathUtils.splitStemAndExtension(name, isDirectory).second

    val mimeType: String
        get() = extras?.explicitMimeType ?: ExplorerPathUtils.guessMimeType(name, isDirectory)

    val permissionsLabel: String? get() = extras?.permissionsLabel
    val ownerGroupLabel: String? get() = extras?.ownerGroupLabel
    val childCountHint: Int? get() = extras?.childCountHint
    val remoteFileId: String? get() = extras?.remoteFileId
    val etag: String? get() = extras?.etag
    val tags: List<String> get() = extras?.tags ?: emptyList()
    val nextcloudPermissions: String? get() = extras?.nextcloudPermissions
    val createdAtMs: Long get() = extras?.createdAtMs ?: 0L
    val lastAccessedMs: Long get() = extras?.lastAccessedMs ?: 0L
    val allocatedBytes: Long get() = extras?.allocatedBytes ?: -1L
    val smbAttributesMask: Long get() = extras?.smbAttributesMask ?: 0L
    val ownerName: String? get() = extras?.ownerName
    val groupName: String? get() = extras?.groupName

    val useNextcloudPreview: Boolean
        get() = providerType == ExplorerProviderType.NEXTCLOUD &&
            !remoteFileId.isNullOrBlank() &&
            (hasRemotePreview || isVisualMedia || isPdf)

    val mediaSpec: MediaFormatSpec?
        get() {
            if (isDirectory) return null
            val ext = extension
            if (ext.isBlank()) return null
            return MediaFormatRegistry.fromExtension(ext)
                ?: extras?.explicitMimeType?.takeIf { it.isNotBlank() }?.let { MediaFormatRegistry.fromMimeType(it) }
        }

    val mediaFamily: MediaFamily? get() = mediaSpec?.family

    val isAudioLike: Boolean
        get() = !isDirectory && (baseIconType == ExplorerBaseIconType.AUDIO || mediaSpec?.isAudioLike == true || extras?.explicitMimeType?.startsWith("audio/", true) == true)

    val isTrackerOrMidi: Boolean
        get() = !isDirectory && mediaSpec?.isTrackerOrMidi == true

    val isPdf: Boolean
        get() = !isDirectory && (baseIconType == ExplorerBaseIconType.PDF || extension.equals("pdf", true) || extras?.explicitMimeType.equals("application/pdf", true))

    val isArchive: Boolean
        get() = !isDirectory && (baseIconType == ExplorerBaseIconType.ARCHIVE || com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector.isBrowsableArchiveName(name))

    val isComicArchive: Boolean
        get() = !isDirectory && (extension.lowercase(Locale.US) in COMIC_ARCHIVE_EXTENSIONS || extras?.explicitMimeType?.lowercase(Locale.US) in COMIC_MIMES)

    val isEpub: Boolean
        get() = !isDirectory && (baseIconType == ExplorerBaseIconType.EPUB || extension.lowercase(Locale.US) in RICH_EBOOK_EXTENSIONS || ExplorerEntryClassifier.endsWithIgnoreCase(name, ".fb2.zip"))

    val isSqliteDatabase: Boolean
        get() = !isDirectory && baseIconType == ExplorerBaseIconType.SQLITE

    val isTextOrCode: Boolean
        get() = !isDirectory && (baseIconType == ExplorerBaseIconType.CODE_TEXT || extras?.explicitMimeType?.startsWith("text/", true) == true)

    val isAndroidPackage: Boolean
        get() = !isDirectory && ExplorerEntryClassifier.endsWithIgnoreCase(name, ".apk")

    val isAndroidPackageBundle: Boolean
        get() = !isDirectory && (ExplorerEntryClassifier.endsWithIgnoreCase(name, ".apks") || ExplorerEntryClassifier.endsWithIgnoreCase(name, ".xapk") || ExplorerEntryClassifier.endsWithIgnoreCase(name, ".apkm"))

    val isAndroidInstallablePackage: Boolean
        get() = !isDirectory && baseIconType == ExplorerBaseIconType.ANDROID_APK

    val isOnnxModel: Boolean
        get() = !isDirectory && baseIconType == ExplorerBaseIconType.ONNX

    fun withNomediaSentinel(value: Boolean): ExplorerEntry {
        val nextFlags = if (value) packedFlags or ExplorerEntryFlags.FLAG_NOMEDIA_SENTINEL else packedFlags and ExplorerEntryFlags.FLAG_NOMEDIA_SENTINEL.inv()
        if (nextFlags == packedFlags) return this
        return ExplorerEntry(parentUri, name, sizeBytes, modifiedMs, nextFlags, symlinkTarget, mountId, parentPath, extras)
    }

    fun copy(
        mountId: String = this.mountId,
        providerType: ExplorerProviderType = this.providerType,
        path: String = this.path,
        name: String = this.name,
        kind: ExplorerNodeKind = this.kind,
        sizeBytes: Long = this.sizeBytes,
        lastModifiedMs: Long = this.modifiedMs,
        mimeType: String = extras?.explicitMimeType.orEmpty(),
        extension: String = extras?.explicitExtension.orEmpty(),
        uriString: String = extras?.explicitUriString ?: buildChildUri(parentUri, this.name, this.providerType),
        isHidden: Boolean = this.isHidden,
        hasNomediaSentinel: Boolean = this.hasNomediaSentinel,
        isReadable: Boolean = this.isReadable,
        isWritable: Boolean = this.isWritable,
        childCountHint: Int? = this.childCountHint,
        permissionsLabel: String? = this.permissionsLabel,
        ownerGroupLabel: String? = this.ownerGroupLabel,
        modeOctal: Int? = this.modeOctal,
        symlinkTarget: String? = this.symlinkTarget,
        remoteFileId: String? = this.remoteFileId,
        etag: String? = this.etag,
        isFavorite: Boolean = this.isFavorite,
        tags: List<String> = this.tags,
        hasRemotePreview: Boolean = this.hasRemotePreview,
        isEncrypted: Boolean = this.isEncrypted,
        nextcloudPermissions: String? = this.nextcloudPermissions,
        createdAtMs: Long = this.createdAtMs,
        lastAccessedMs: Long = this.lastAccessedMs,
        allocatedBytes: Long = this.allocatedBytes,
        smbAttributesMask: Long = this.smbAttributesMask,
        ownerName: String? = this.ownerName,
        groupName: String? = this.groupName
    ): ExplorerEntry = ExplorerEntry(
        mountId = mountId,
        providerType = providerType,
        path = path,
        name = name,
        kind = kind,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        mimeType = mimeType,
        extension = extension,
        uriString = uriString,
        isHidden = isHidden,
        hasNomediaSentinel = hasNomediaSentinel,
        isReadable = isReadable,
        isWritable = isWritable,
        childCountHint = childCountHint,
        permissionsLabel = permissionsLabel,
        ownerGroupLabel = ownerGroupLabel,
        modeOctal = modeOctal,
        symlinkTarget = symlinkTarget,
        remoteFileId = remoteFileId,
        etag = etag,
        isFavorite = isFavorite,
        tags = tags,
        hasRemotePreview = hasRemotePreview,
        isEncrypted = isEncrypted,
        nextcloudPermissions = nextcloudPermissions,
        createdAtMs = createdAtMs,
        lastAccessedMs = lastAccessedMs,
        allocatedBytes = allocatedBytes,
        smbAttributesMask = smbAttributesMask,
        ownerName = ownerName,
        groupName = groupName
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExplorerEntry) return false
        return packedFlags == other.packedFlags &&
            sizeBytes == other.sizeBytes &&
            modifiedMs == other.modifiedMs &&
            name == other.name &&
            parentUri == other.parentUri &&
            mountId == other.mountId &&
            parentPath == other.parentPath &&
            symlinkTarget == other.symlinkTarget
    }

    override fun hashCode(): Int {
        var result = parentUri.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + modifiedMs.hashCode()
        result = 31 * result + packedFlags
        return result
    }

    override fun toString(): String = "ExplorerEntry(name=$name, size=$sizeBytes, modified=$modifiedMs, dir=$isDirectory)"

    companion object {
        private val COMIC_ARCHIVE_EXTENSIONS = setOf("cbz", "cbr", "cb7", "cbt")
        private val RICH_EBOOK_EXTENSIONS = setOf("epub", "mobi", "azw", "azw3", "kf8", "fb2", "docx", "odt", "smil")
        private val COMIC_MIMES = setOf(
            "application/vnd.comicbook+zip",
            "application/vnd.comicbook-rar",
            "application/x-cbz",
            "application/x-cbr",
            "application/x-cb7",
            "application/x-cbt"
        )

        /**
         * Fast allocation-minimal factory for directory scans (`extras == null`, `symlinkTarget == null`
         * on normal files, reusing the exact shared [parentUri], [mountId], and [parentPath] instances).
         */
        fun createListed(
            parentUri: String,
            parentPath: String,
            mountId: String,
            providerType: ExplorerProviderType,
            name: String,
            sizeBytes: Long,
            modifiedMs: Long,
            isDirectory: Boolean,
            isHidden: Boolean,
            isSymlink: Boolean = false,
            rwxModeBits: Int? = null,
            hasNomediaSentinel: Boolean = false,
            isReadable: Boolean = true,
            isWritable: Boolean = true,
            symlinkTarget: String? = null
        ): ExplorerEntry {
            val meta = ExplorerEntryClassifier.classifyMeta(name, isDirectory)
            val flags = ExplorerEntryFlags.pack(
                providerType = providerType,
                isDirectory = isDirectory,
                isHidden = isHidden,
                isSymlink = isSymlink,
                isVisualMedia = ExplorerEntryClassifier.isVisualMeta(meta),
                isVideo = ExplorerEntryClassifier.isVideoMeta(meta),
                baseIconOrdinal = ExplorerEntryClassifier.iconOrdinalMeta(meta),
                rwxModeBits = rwxModeBits,
                hasNomediaSentinel = hasNomediaSentinel,
                isReadable = isReadable,
                isWritable = isWritable
            )
            return ExplorerEntry(
                parentUri = parentUri,
                name = name,
                sizeBytes = sizeBytes,
                modifiedMs = modifiedMs,
                packedFlags = flags,
                symlinkTarget = symlinkTarget,
                mountId = mountId,
                parentPath = parentPath,
                extras = null
            )
        }

        fun buildParentUri(
            providerType: ExplorerProviderType,
            mountId: String,
            normParentPath: String
        ): String {
            val scheme = RemoteStreamUri.schemeFor(providerType)
            if (scheme != null) {
                return RemoteStreamUri.build(providerType, mountId, normParentPath).trimEnd('/')
            }
            val clean = if (normParentPath.length > 1) normParentPath.trimEnd('/') else normParentPath
            return when (providerType) {
                ExplorerProviderType.ARCHIVE -> if (clean == "/") "archive://$mountId" else "archive://$mountId$clean"
                ExplorerProviderType.CRYPTOMATOR -> if (clean == "/") "cryptomator://$mountId" else "cryptomator://$mountId$clean"
                ExplorerProviderType.SAF_TREE -> if (clean == "/") "content://$mountId" else "content://$mountId$clean"
                else -> when {
                    clean == "/" -> "file://"
                    clean.startsWith("/") -> "file://$clean"
                    else -> "file:///$clean"
                }
            }
        }

        private val REMOTE_URI_PREFIXES = arrayOf("smb://", "cifs://", "sftp://", "ftps://", "ftp://", "webdav://", "webdavs://", "nextcloud://", "cloud://", "gdrive://", "dropbox://", "onedrive://", "box://", "s3://")
        fun isRemoteUriPrefix(uri: String): Boolean = REMOTE_URI_PREFIXES.any { uri.startsWith(it, ignoreCase = true) }
        fun buildChildUri(parentUri: String, name: String): String =
            if (parentUri.isEmpty()) "" else (if (parentUri.endsWith("/")) parentUri else "$parentUri/") +
                if (isRemoteUriPrefix(parentUri)) SmbUriAndHostResolver.encodeSingleUriSegment(name) else name
        fun buildChildUri(parentUri: String, name: String, providerType: ExplorerProviderType): String =
            if (parentUri.isEmpty()) "" else (if (parentUri.endsWith("/")) parentUri else "$parentUri/") +
                if (RemoteStreamUri.schemeFor(providerType) != null || isRemoteUriPrefix(parentUri)) SmbUriAndHostResolver.encodeSingleUriSegment(name) else name

        fun joinParentAndName(parentPath: String, name: String): String = when {
            parentPath.isEmpty() || parentPath == "/" -> if (name == "/") "/" else "/$name"
            parentPath.endsWith("/") -> parentPath + name
            else -> "$parentPath/$name"
        }

        private fun deriveParentPath(path: String): String {
            val idx = path.lastIndexOf('/')
            return when {
                idx < 0 -> "/"
                idx == 0 -> "/"
                path.length >= 3 && path[1] == ':' && idx == 2 -> path.substring(0, 3)
                else -> path.substring(0, idx)
            }
        }

        private fun deriveParentUriForPath(
            providerType: ExplorerProviderType,
            mountId: String,
            path: String,
            explicitUri: String
        ): String {
            if (explicitUri.isEmpty()) return ""
            return buildParentUri(providerType, mountId, deriveParentPath(path))
        }

        private fun packFromLegacy(
            providerType: ExplorerProviderType,
            name: String,
            kind: ExplorerNodeKind,
            mimeType: String,
            extension: String,
            isHidden: Boolean,
            hasNomediaSentinel: Boolean,
            isReadable: Boolean,
            isWritable: Boolean,
            modeOctal: Int?,
            isFavorite: Boolean,
            isEncrypted: Boolean,
            hasRemotePreview: Boolean
        ): Int {
            val isDir = kind == ExplorerNodeKind.DIRECTORY
            val isSymlink = kind == ExplorerNodeKind.SYMLINK
            val classifyName = if (extension.isNotEmpty() && !name.contains('.')) "$name.$extension" else name
            val meta = ExplorerEntryClassifier.classifyMeta(classifyName, isDir, mimeType)
            return ExplorerEntryFlags.pack(
                providerType = providerType,
                isDirectory = isDir,
                isHidden = isHidden,
                isSymlink = isSymlink,
                isVisualMedia = ExplorerEntryClassifier.isVisualMeta(meta),
                isVideo = ExplorerEntryClassifier.isVideoMeta(meta),
                baseIconOrdinal = ExplorerEntryClassifier.iconOrdinalMeta(meta),
                rwxModeBits = modeOctal,
                hasNomediaSentinel = hasNomediaSentinel,
                isReadable = isReadable,
                isWritable = isWritable,
                isFavorite = isFavorite,
                isEncrypted = isEncrypted,
                hasRemotePreview = hasRemotePreview
            )
        }

        private fun buildExtrasIfNeeded(
            explicitPath: String?,
            explicitUriString: String?,
            explicitMimeType: String?,
            explicitExtension: String?,
            permissionsLabel: String?,
            ownerGroupLabel: String?,
            childCountHint: Int?,
            remoteFileId: String?,
            etag: String?,
            tags: List<String>,
            nextcloudPermissions: String?,
            createdAtMs: Long,
            lastAccessedMs: Long,
            allocatedBytes: Long,
            smbAttributesMask: Long,
            ownerName: String?,
            groupName: String?
        ): ExplorerEntryExtras? {
            if (explicitPath == null && explicitUriString == null && explicitMimeType == null &&
                explicitExtension == null && permissionsLabel == null && ownerGroupLabel == null &&
                childCountHint == null && remoteFileId == null && etag == null && tags.isEmpty() &&
                nextcloudPermissions == null && createdAtMs == 0L && lastAccessedMs == 0L &&
                allocatedBytes == -1L && smbAttributesMask == 0L && ownerName == null && groupName == null
            ) {
                return null
            }
            return ExplorerEntryExtras(
                explicitPath = explicitPath,
                explicitUriString = explicitUriString,
                explicitMimeType = explicitMimeType,
                explicitExtension = explicitExtension,
                permissionsLabel = permissionsLabel,
                ownerGroupLabel = ownerGroupLabel,
                childCountHint = childCountHint,
                remoteFileId = remoteFileId,
                etag = etag,
                tags = tags,
                nextcloudPermissions = nextcloudPermissions,
                createdAtMs = createdAtMs,
                lastAccessedMs = lastAccessedMs,
                allocatedBytes = allocatedBytes,
                smbAttributesMask = smbAttributesMask,
                ownerName = ownerName,
                groupName = groupName
            )
        }
    }
}
