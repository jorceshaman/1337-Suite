package com.danielsapps.suite1337.core.share

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import java.util.Locale

data class SmartShareItemDescriptor(
    val uriString: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long
)

data class CandidateShareApp(
    val packageName: String,
    val activityName: String,
    val label: String
)

data class ResolvedShareTarget(
    val app: CandidateShareApp,
    val resolveInfo: ResolveInfo?
)

private const val SMART_SHARE_MB: Long = 1024L * 1024L

enum class SmartShareSizePreset(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val maxBytes: Long?,
    val targetPackage: String?
) {
    FULL_SIZE_ORIGINAL(
        id = "full_size_original",
        labelRes = R.string.share_preset_full_size_label,
        maxBytes = null,
        targetPackage = null
    ),
    DISCORD_10MB(
        id = "discord_10mb",
        labelRes = R.string.share_preset_discord_10mb_label,
        maxBytes = 10L * SMART_SHARE_MB,
        targetPackage = "com.discord"
    ),
    GMAIL_25MB(
        id = "gmail_25mb",
        labelRes = R.string.share_preset_gmail_25mb_label,
        maxBytes = 25L * SMART_SHARE_MB,
        targetPackage = "com.google.android.gm"
    ),
    WHATSAPP_16MB(
        id = "whatsapp_16mb",
        labelRes = R.string.share_preset_whatsapp_16mb_label,
        maxBytes = 16L * SMART_SHARE_MB,
        targetPackage = "com.whatsapp"
    ),
    TELEGRAM_50MB(
        id = "telegram_50mb",
        labelRes = R.string.share_preset_telegram_50mb_label,
        maxBytes = 50L * SMART_SHARE_MB,
        targetPackage = "org.telegram.messenger"
    ),
    MMS_COMPACT_1_5MB(
        id = "mms_compact_1_5mb",
        labelRes = R.string.share_preset_mms_compact_label,
        maxBytes = 1_572_864L,
        targetPackage = null
    ),
    CUSTOM(
        id = "custom",
        labelRes = R.string.share_preset_custom_target_label,
        maxBytes = null,
        targetPackage = null
    );

    fun effectiveCapBytes(customTargetBytes: Long?): Long? = when (this) {
        FULL_SIZE_ORIGINAL -> null
        CUSTOM -> customTargetBytes?.takeIf { it > 0L }
        else -> maxBytes
    }

    fun toSharePlatformPreset(customTargetBytes: Long?): SharePlatformPreset {
        val cap = effectiveCapBytes(customTargetBytes)
        return when (this) {
            FULL_SIZE_ORIGINAL -> SharePlatformPreset.NONE_CUSTOM
            else -> SharePlatformPreset(
                id = id,
                labelRes = labelRes,
                shortLabelRes = labelRes,
                targetPackage = targetPackage,
                maxVideoBytes = cap,
                maxImageBytes = cap,
                maxAudioBytes = cap,
                maxGifBytes = cap,
                maxDurationMs = null,
                preferredAspectRatio = AspectRatioPreset.ORIGINAL,
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                containerFormat = ContainerFormat.MP4,
                imageFormat = ImageOutputFormat.JPEG,
                maxVideoHeightPx = 1080,
                maxImageDimensionPx = 2048,
                notesRes = R.string.share_preset_custom_notes
            )
        }
    }

    companion object {
        const val MB: Long = 1024L * 1024L
        val defaultPreset: SmartShareSizePreset = FULL_SIZE_ORIGINAL
    }
}

/**
 * Pure-Kotlin filtering, media-eligibility gating, MIME-union discovery, and direct `ACTION_SEND`
 * intent construction for `SmartShareBottomSheet` (ensuring Google Drive and all cloud/chat/mail
 * receivers appear for `.apk` and non-media files without installer or resize menus).
 */
object SmartShareTargetResolver {

    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    const val OCTET_STREAM_MIME_TYPE = "application/octet-stream"
    const val ANY_MIME_TYPE = "*/*"

    private val APK_EXTENSIONS = setOf("apk", "apks", "xapk", "apkm")

    private val RESIZABLE_MEDIA_EXTENSIONS = setOf(
        // Photos & RAW
        "jpg", "jpeg", "jpe", "png", "webp", "gif", "heic", "heif", "avif", "jxl",
        "bmp", "tif", "tiff", "dng", "raw", "cr2", "cr3", "nef", "arw", "orf",
        "rw2", "pef", "srw", "raf",
        // Video
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "ts", "m2ts",
        "3gp", "3g2", "mpg", "mpeg", "ogv",
        // Audio
        "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "wma", "aiff", "aif",
        "ape", "wv", "alac"
    )

    private val NON_MEDIA_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "apkm", "aab", "dex", "so", "jar",
        "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "cab", "iso",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf",
        "epub", "mobi", "azw", "azw3", "fb2", "cbz", "cbr", "cb7", "cbt",
        "db", "sqlite", "sqlite3", "db3",
        "txt", "md", "log", "json", "xml", "yaml", "yml", "toml", "ini", "csv", "tsv",
        "html", "htm", "css", "js", "kt", "java", "py", "c", "cpp", "h", "sh", "sql",
        "bin", "onnx", "gguf", "safetensors", "pt", "pth", "kdbx", "gcode", "stl", "3mf", "obj",
        "torrent", "chd", "rvz", "gcz", "wbfs", "wux", "wud", "cso", "zso", "z3ds"
    )

    fun extensionOf(item: SmartShareItemDescriptor): String {
        val nameExt = item.displayName.substringAfterLast('.', "").lowercase(Locale.US)
        if (nameExt.isNotBlank() && nameExt != item.displayName.lowercase(Locale.US)) {
            return nameExt
        }
        val uriTail = item.uriString.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return uriTail.substringAfterLast('.', "").lowercase(Locale.US)
    }

    fun isApkLikeItem(item: SmartShareItemDescriptor): Boolean {
        val mime = item.mimeType?.lowercase(Locale.US).orEmpty()
        if (mime == APK_MIME_TYPE) return true
        return extensionOf(item) in APK_EXTENSIONS
    }

    fun isResizableMediaItem(item: SmartShareItemDescriptor): Boolean {
        val ext = extensionOf(item)
        if (ext in NON_MEDIA_EXTENSIONS) return false
        val mime = item.mimeType?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        if (mime == "image/svg+xml") return false
        if (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")) {
            return true
        }
        return ext in RESIZABLE_MEDIA_EXTENSIONS
    }

    /**
     * Auto-resize UI is enabled strictly when the selection is non-empty AND every item is
     * eligible media (image, RAW, video, or audio MIME types). `.apk`, archives, documents, DBs,
     * and mixed selections return `false`.
     */
    fun areAllItemsResizableMedia(items: List<SmartShareItemDescriptor>): Boolean =
        items.isNotEmpty() && items.all(::isResizableMediaItem)

    /**
     * Returns `true` only when media transcoding is actually required.
     * Skips transcoding for non-media, `FULL_SIZE_ORIGINAL`, or files already within the cap.
     */
    fun shouldTranscodeMedia(
        allResizableMedia: Boolean,
        preset: SmartShareSizePreset,
        customTargetBytes: Long?,
        totalSourceBytes: Long
    ): Boolean {
        if (!allResizableMedia) return false
        if (preset == SmartShareSizePreset.FULL_SIZE_ORIGINAL) return false
        val cap = preset.effectiveCapBytes(customTargetBytes) ?: return false
        if (totalSourceBytes in 1L..cap) return false
        return true
    }

    fun resolveEffectiveShareMimeType(items: List<SmartShareItemDescriptor>): String {
        if (items.isEmpty()) return ANY_MIME_TYPE
        if (items.all(::isApkLikeItem)) return APK_MIME_TYPE
        val mimes = items.mapNotNull { item ->
            item.mimeType?.lowercase(Locale.US)?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() && it != ANY_MIME_TYPE }
        }.distinct()
        if (mimes.size == 1) return mimes.first()
        if (mimes.isNotEmpty()) {
            val tops = mimes.map { it.substringBefore('/') }.distinct()
            if (tops.size == 1 && tops.first() in setOf("image", "video", "audio", "text")) {
                return "${tops.first()}/*"
            }
        }
        return ANY_MIME_TYPE
    }

    /**
     * MIME types queried via `PackageManager.queryIntentActivities` and unioned so cloud storage
     * apps like Google Drive (`com.google.android.apps.docs`) appear for `.apk` and binary files.
     */
    fun queryMimeTypesForShare(items: List<SmartShareItemDescriptor>): List<String> {
        if (items.any(::isApkLikeItem)) {
            return listOf(APK_MIME_TYPE, OCTET_STREAM_MIME_TYPE, ANY_MIME_TYPE)
        }
        val effective = resolveEffectiveShareMimeType(items)
        return listOf(effective, ANY_MIME_TYPE).distinct()
    }

    fun isExcludedShareTarget(packageName: String, activityName: String, selfPackageName: String): Boolean {
        if (packageName.equals(selfPackageName, ignoreCase = true)) return true
        if (packageName.contains("packageinstaller", ignoreCase = true)) return true
        if (activityName.contains("packageinstaller", ignoreCase = true)) return true
        return false
    }

    /**
     * Pure-JVM target union, deduplication, exclusion, and deterministic sorting.
     */
    fun resolveQualifyingShareTargets(
        items: List<SmartShareItemDescriptor>,
        isMultiple: Boolean,
        selfPackageName: String,
        queryActivities: (action: String, mimeType: String) -> List<CandidateShareApp>
    ): List<CandidateShareApp> {
        if (items.isEmpty()) return emptyList()
        val action = if (isMultiple) ACTION_SEND_MULTIPLE else ACTION_SEND
        val seen = LinkedHashMap<Pair<String, String>, CandidateShareApp>()
        queryMimeTypesForShare(items).forEach { mime ->
            queryActivities(action, mime).forEach { candidate ->
                if (!isExcludedShareTarget(candidate.packageName, candidate.activityName, selfPackageName)) {
                    val key = candidate.packageName.lowercase(Locale.US) to candidate.activityName.lowercase(Locale.US)
                    seen.putIfAbsent(key, candidate)
                }
            }
        }
        return seen.values.sortedWith(
            compareBy<CandidateShareApp> { it.label.lowercase(Locale.US) }
                .thenBy { it.packageName.lowercase(Locale.US) }
                .thenBy { it.activityName.lowercase(Locale.US) }
        )
    }

    fun resolveAndroidShareTargets(
        context: Context,
        items: List<SmartShareItemDescriptor>,
        isMultiple: Boolean
    ): List<ResolvedShareTarget> {
        val pm = context.packageManager
        val infoByKey = HashMap<Pair<String, String>, ResolveInfo>()
        val candidates = resolveQualifyingShareTargets(
            items = items,
            isMultiple = isMultiple,
            selfPackageName = context.packageName,
            queryActivities = { action, mime ->
                val queryIntent = Intent(action).apply { type = mime }
                val infos = queryIntentActivitiesCompat(pm, queryIntent)
                infos.mapNotNull { info ->
                    val actInfo = info.activityInfo ?: return@mapNotNull null
                    val pkg = actInfo.packageName ?: return@mapNotNull null
                    val name = actInfo.name ?: return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: pkg
                    val key = pkg.lowercase(Locale.US) to name.lowercase(Locale.US)
                    infoByKey.putIfAbsent(key, info)
                    CandidateShareApp(packageName = pkg, activityName = name, label = label)
                }
            }
        )
        return candidates.map { candidate ->
            val key = candidate.packageName.lowercase(Locale.US) to candidate.activityName.lowercase(Locale.US)
            ResolvedShareTarget(app = candidate, resolveInfo = infoByKey[key])
        }
    }

    @Suppress("DEPRECATION")
    private fun queryIntentActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Always builds an explicit `ACTION_SEND` / `ACTION_SEND_MULTIPLE` intent with
     * `FLAG_GRANT_READ_URI_PERMISSION` and `ClipData` — never `ACTION_VIEW` (so installers
     * cannot hijack `.apk` share flows).
     */
    fun buildDirectShareIntent(
        uris: List<Uri>,
        mimeType: String,
        target: CandidateShareApp?,
        chooserTitle: String? = null
    ): Intent {
        val baseIntent = if (uris.size <= 1) {
            Intent(ACTION_SEND).apply {
                type = mimeType
                uris.firstOrNull()?.let { uri ->
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri("shared_item", uri)
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val list = ArrayList(uris)
            Intent(ACTION_SEND_MULTIPLE).apply {
                type = mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, list)
                val clip = ClipData.newRawUri("shared_item", uris.first())
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return if (target != null) {
            baseIntent.apply {
                component = ComponentName(target.packageName, target.activityName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent.createChooser(baseIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}
