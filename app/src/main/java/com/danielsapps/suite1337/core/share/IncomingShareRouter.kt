package com.danielsapps.suite1337.core.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.core.content.IntentCompat
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

enum class IncomingPayloadKind(@param:StringRes @get:StringRes val labelRes: Int) {
    IMAGE(R.string.incoming_kind_image),
    SVG_OR_ANIMATED_IMAGE(R.string.incoming_kind_vector_anim),
    VIDEO(R.string.incoming_kind_video),
    AUDIO_OR_TRACKER_MIDI(R.string.incoming_kind_audio),
    ARCHIVE(R.string.incoming_kind_archive),
    PDF_DOCUMENT(R.string.incoming_kind_pdf),
    COMIC_BOOK(R.string.incoming_kind_comic),
    EPUB_BOOK(R.string.incoming_kind_epub),
    TEXT_OR_CODE(R.string.incoming_kind_text_code),
    SQLITE_DB(R.string.incoming_kind_sqlite),
    ANDROID_APK(R.string.incoming_kind_apk),
    ONNX_MODEL(R.string.incoming_kind_onnx),
    CUSTOM_AI_WEIGHTS(R.string.incoming_kind_weights),
    BINARY_HEX(R.string.incoming_kind_binary)
}

data class StagedIncomingItem(
    val sourceUri: Uri,
    val stagedUri: Uri,
    val stagedFile: File?,
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val sizeBytes: Long,
    val family: MediaFamily,
    val payloadKind: IncomingPayloadKind = when (family) {
        MediaFamily.VIDEO -> IncomingPayloadKind.VIDEO
        MediaFamily.AUDIO,
        MediaFamily.TRACKER,
        MediaFamily.MIDI -> IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI
        MediaFamily.IMAGE -> IncomingPayloadKind.IMAGE
    }
) {
    val isVideo: Boolean get() = payloadKind == IncomingPayloadKind.VIDEO
    val isImage: Boolean
        get() = payloadKind == IncomingPayloadKind.IMAGE ||
            payloadKind == IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE
    val isAudioLike: Boolean get() = payloadKind == IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI
    val isMedia: Boolean get() = isImage || isVideo || isAudioLike
}

data class IncomingShareBatch(
    val action: String,
    val items: List<StagedIncomingItem> = emptyList(),
    val isStaging: Boolean = false,
    val errorText: UiText? = null
) {
    val primaryItem: StagedIncomingItem? get() = items.firstOrNull()
    val primaryPayloadKind: IncomingPayloadKind? get() = primaryItem?.payloadKind
    val uris: List<Uri> get() = items.map { it.stagedUri }
}

/**
 * Parses incoming Android `ACTION_SEND`, `ACTION_SEND_MULTIPLE`, and `ACTION_VIEW` intents
 * across image, video, audio, and `application/octet-stream` MIME types, classifies every URI
 * via [MediaFormatRegistry] + magic-byte sniffing, stages transient `content://` streams into
 * `cacheDir/incoming_share/` on [Dispatchers.IO], and publishes the batch for the modal
 * "What would you like to do?" chooser sheet.
 */
class IncomingShareRouter(
    context: Context,
    private val storage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _incomingBatch = MutableStateFlow<IncomingShareBatch?>(null)
    val incomingBatch: StateFlow<IncomingShareBatch?> = _incomingBatch.asStateFlow()

    fun handleIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val action = intent.action ?: return false
        if (action != Intent.ACTION_SEND &&
            action != Intent.ACTION_SEND_MULTIPLE &&
            action != Intent.ACTION_VIEW &&
            action != Intent.ACTION_EDIT
        ) {
            return false
        }

        val rawUris = extractIncomingUris(intent)
        val sharedText = if (rawUris.isEmpty() && action == Intent.ACTION_SEND) {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        if (rawUris.isEmpty() && sharedText == null) return false

        val intentMime = intent.type
        _incomingBatch.value = IncomingShareBatch(
            action = action,
            items = emptyList(),
            isStaging = true
        )

        scope.launch {
            storage.cleanupStaleIncomingShareFiles()
            val staged = mutableListOf<StagedIncomingItem>()
            var lastError: UiText? = null

            if (sharedText != null) {
                runCatching {
                    stagePlainTextToFile(sharedText, sharedSubject)
                }.onSuccess { item ->
                    staged.add(item)
                }.onFailure { err ->
                    lastError = UserFriendlyErrorMapper.map(err)
                }
            } else {
                for (rawUri in rawUris) {
                    runCatching {
                        stageSingleUri(rawUri, intentMime)
                    }.onSuccess { item ->
                        staged.add(item)
                    }.onFailure { err ->
                        lastError = UserFriendlyErrorMapper.map(err)
                    }
                }
            }

            if (staged.isEmpty()) {
                _incomingBatch.value = IncomingShareBatch(
                    action = action,
                    items = emptyList(),
                    isStaging = false,
                    errorText = lastError ?: UiText.StringResource(R.string.incoming_error_no_supported_media)
                )
            } else {
                _incomingBatch.value = IncomingShareBatch(
                    action = action,
                    items = staged,
                    isStaging = false,
                    errorText = null
                )
            }
        }
        return true
    }

    fun dismiss() {
        _incomingBatch.value = null
    }

    /**
     * Copies all staged items in [batch] to the user's configured export folder
     * (`DCIM/1337 Suite`, `Music/1337 Suite`, or custom SAF tree) via [ExportDestinationManager].
     */
    suspend fun saveBatchToGallery(batch: IncomingShareBatch): Result<List<Uri>> = withContext(Dispatchers.IO) {
        runCatching {
            val saved = mutableListOf<Uri>()
            for (item in batch.items) {
                val sourceFile = item.stagedFile?.takeIf { it.exists() && it.length() > 0L }
                    ?: copyUriToTempFile(item.stagedUri, item.extension, item.displayName)
                val uri = exportDestinationManager.exportFile(
                    sourceFile = sourceFile,
                    extension = item.extension,
                    mimeType = item.mimeType,
                    filenameContext = ExportFilenameContext(
                        originalName = item.displayName,
                        tool = "import"
                    )
                )
                saved.add(uri)
            }
            saved
        }
    }

    private fun extractIncomingUris(intent: Intent): List<Uri> {
        val seen = LinkedHashSet<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> {
                intent.data?.let { seen.add(it) }
            }
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { seen.add(it) }
                intent.data?.let { seen.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.filterNotNull()
                    ?.forEach { seen.add(it) }
            }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { seen.add(it) }
            }
        }
        return seen.toList()
    }

    internal fun stagePlainTextToFile(
        text: String,
        subject: String? = null
    ): StagedIncomingItem {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_INCOMING_TEXT_BYTES) {
            throw IOException(appContext.getString(R.string.incoming_error_text_too_large))
        }
        val cleanSubject = sanitizeIncomingDisplayName(subject?.ifBlank { null } ?: "shared_text")
        val stem = cleanSubject.substringBeforeLast('.').ifBlank { "shared_text" }
        val file = storage.createIncomingShareFile(extension = "txt", baseName = stem)
        try {
            file.writeBytes(bytes)
        } catch (t: Throwable) {
            if (file.exists()) file.delete()
            throw t
        }
        val stagedUri = storage.fileProviderUriFor(file)
        val displayName = if (cleanSubject.endsWith(".txt", ignoreCase = true)) {
            cleanSubject
        } else {
            "$stem.txt"
        }
        return StagedIncomingItem(
            sourceUri = stagedUri,
            stagedUri = stagedUri,
            stagedFile = file,
            displayName = displayName,
            extension = "txt",
            mimeType = "text/plain",
            sizeBytes = file.length(),
            family = MediaFamily.IMAGE,
            payloadKind = IncomingPayloadKind.TEXT_OR_CODE
        )
    }

    private fun validatedExternalFile(uri: Uri): File {
        val rawPath = uri.path?.takeIf { it.isNotBlank() }
            ?: throw SecurityException("Invalid incoming file URI path.")
        val target = File(rawPath)
        val blockedRoots = defaultBlockedRoots(appContext)
        if (isPrivateAppFilePath(target, storage.incomingShareCacheDir, blockedRoots)) {
            throw SecurityException(appContext.getString(R.string.incoming_error_private_storage_blocked))
        }
        return target
    }

    private fun stageSingleUri(uri: Uri, intentMime: String?): StagedIncomingItem {
        val externalFile = if (uri.scheme == "file") validatedExternalFile(uri) else null
        val (displayName, queriedSize) = queryDisplayNameAndSize(uri)
        val resolverMime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
        val effectiveMimeHint = resolverMime
            ?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: intentMime?.takeIf { it.isNotBlank() && it != "*/*" && it != "application/octet-stream" }

        val headerBytes = readHeaderBytes(uri)
        val (payloadKind, extension, mimeType) = classifyPayload(
            fileName = displayName,
            mimeType = effectiveMimeHint,
            headerBytes = headerBytes
        )
        val spec = MediaFormatRegistry.resolve(
            fileName = displayName,
            extension = extension.takeIf { it.isNotBlank() },
            mimeType = mimeType,
            magicHeader = headerBytes
        )

        val family = spec?.family ?: when (payloadKind) {
            IncomingPayloadKind.VIDEO -> MediaFamily.VIDEO
            IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI -> guessFamilyFromMime(mimeType)
            else -> MediaFamily.IMAGE
        }

        val cleanDisplayName = sanitizeIncomingDisplayName(displayName)
        val stem = sanitizeIncomingDisplayName(cleanDisplayName.substringBeforeLast('.').ifBlank { "shared_file" })
        val safeExtension = sanitizeExtension(extension).ifBlank { "bin" }
        val finalDisplayName = if (cleanDisplayName.contains('.')) cleanDisplayName else "$stem.$safeExtension"

        val stagedFile = if (externalFile != null &&
            runCatching {
                externalFile.canonicalFile.toPath().startsWith(storage.incomingShareCacheDir.canonicalFile.toPath())
            }.getOrDefault(false) &&
            externalFile.exists() &&
            externalFile.canRead() &&
            externalFile.length() > 0L
        ) {
            externalFile
        } else {
            copyUriToTempFile(uri, safeExtension, stem)
        }

        val refinedKind = refineZipApkKindIfNeeded(payloadKind, stagedFile)

        val stagedUri = storage.fileProviderUriFor(stagedFile)

        return StagedIncomingItem(
            sourceUri = uri,
            stagedUri = stagedUri,
            stagedFile = stagedFile,
            displayName = finalDisplayName,
            extension = if (refinedKind == IncomingPayloadKind.ANDROID_APK && safeExtension == "zip") "apk" else safeExtension,
            mimeType = if (refinedKind == IncomingPayloadKind.ANDROID_APK) {
                "application/vnd.android.package-archive"
            } else mimeType,
            sizeBytes = stagedFile.length().coerceAtLeast(queriedSize),
            family = family,
            payloadKind = refinedKind
        )
    }

    private fun refineZipApkKindIfNeeded(kind: IncomingPayloadKind, stagedFile: File): IncomingPayloadKind {
        if (kind != IncomingPayloadKind.ARCHIVE) return kind
        if (!stagedFile.extension.equals("zip", ignoreCase = true) &&
            !stagedFile.extension.equals("apk", ignoreCase = true)
        ) {
            return kind
        }
        val hasManifest = runCatching {
            stagedFile.inputStream().use { fis ->
                ZipInputStream(fis).use { zis ->
                    var count = 0
                    while (count < 64) {
                        val entry = zis.nextEntry ?: break
                        if (entry.name == "AndroidManifest.xml") return@use true
                        count++
                    }
                    false
                }
            }
        }.getOrDefault(false)
        return if (hasManifest) IncomingPayloadKind.ANDROID_APK else kind
    }

    private fun copyUriToTempFile(uri: Uri, extension: String, stem: String): File {
        val dest = storage.createIncomingShareFile(extension = extension, baseName = stem)
        try {
            val inputStream = if (uri.scheme == "file") {
                validatedExternalFile(uri).inputStream()
            } else {
                appContext.contentResolver.openInputStream(uri)
            } ?: throw IOException("Unable to open incoming stream: $uri")

            inputStream.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!dest.exists() || dest.length() == 0L) {
                throw IOException("Shared file was empty.")
            }
            return dest
        } catch (e: Exception) {
            if (dest.exists()) dest.delete()
            throw e
        }
    }

    private fun readHeaderBytes(uri: Uri): ByteArray? {
        if (uri.scheme == "file") {
            val f = validatedExternalFile(uri)
            return runCatching {
                f.inputStream().use { input ->
                    val buf = ByteArray(256)
                    val read = input.read(buf)
                    if (read > 0) buf.copyOf(read) else null
                }
            }.getOrNull()
        }
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(256)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else null
            }
        }.getOrNull()
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        if (uri.scheme == "file") {
            val f = validatedExternalFile(uri)
            return sanitizeIncomingDisplayName(f.name) to f.length()
        }
        var name: String? = null
        var size = 0L
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        val fallbackName = sanitizeIncomingDisplayName(uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "shared_media")
        val resolvedName = name?.takeIf { it.isNotBlank() }?.let { sanitizeIncomingDisplayName(it) } ?: fallbackName
        return resolvedName to size
    }

    private fun guessFamilyFromMime(mime: String?): MediaFamily {
        val lower = mime?.lowercase(Locale.US).orEmpty()
        return when {
            lower.startsWith("video/") -> MediaFamily.VIDEO
            lower.startsWith("audio/midi") || lower.contains("x-midi") -> MediaFamily.MIDI
            lower.startsWith("audio/") -> MediaFamily.AUDIO
            else -> MediaFamily.IMAGE
        }
    }

    companion object {
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf",
            "log", "csv", "tsv", "srt", "ass", "ssa", "vtt", "lrc", "kt", "kts", "java", "py",
            "js", "mjs", "cjs", "ts", "tsx", "jsx", "html", "htm", "css", "scss", "sh", "bash",
            "zsh", "sql", "c", "cc", "cpp", "h", "hpp", "rs", "go", "rb", "php", "properties",
            "gradle", "env", "nfo"
        )
        private val SQLITE_EXTENSIONS = setOf("db", "sqlite", "sqlite3", "db3")
        private val APK_PACKAGE_EXTENSIONS = setOf("apk", "apks", "xapk", "apkm")
        private val CUSTOM_WEIGHT_EXTENSIONS = setOf("pth", "pt", "safetensors", "mnn")
        private val ANIMATED_OR_VECTOR_IMAGE_EXTENSIONS = setOf("svg", "svgz", "gif", "webp", "avif", "jxl")
        private val ARCHIVE_EXTENSIONS = setOf(
            "zip", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "rar", "cbz", "cbr", "iso", "udf", "cab"
        )
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)

        private const val MAX_INCOMING_TEXT_BYTES = 4 * 1024 * 1024
        private val CONTROL_CHARS_REGEX = Regex("[\\u0000-\\u001F\\u007F]")
        private val SAFE_EXTENSION_REGEX = Regex("[a-z0-9]{1,12}")

        fun sanitizeIncomingDisplayName(raw: String?): String {
            val cleaned = raw
                ?.replace(CONTROL_CHARS_REGEX, "")
                ?.replace('/', '_')
                ?.replace('\\', '_')
                ?.trim()
                .orEmpty()
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") {
                return "shared_file"
            }
            val noTraversal = cleaned.replace("..", "_").trim()
            if (noTraversal.isEmpty() || noTraversal.all { it == '.' || it == '_' }) {
                return "shared_file"
            }
            return noTraversal.take(120)
        }

        fun sanitizeExtension(raw: String?): String {
            val clean = raw
                ?.trim()
                ?.trimStart('.')
                ?.lowercase(Locale.US)
                .orEmpty()
            return if (SAFE_EXTENSION_REGEX.matches(clean)) clean else ""
        }

        internal fun defaultBlockedRoots(context: Context): List<File> = listOfNotNull(
            runCatching { context.dataDir }.getOrNull(),
            runCatching { context.createDeviceProtectedStorageContext().dataDir }.getOrNull(),
            context.filesDir,
            context.noBackupFilesDir,
            context.codeCacheDir,
            context.getDatabasePath("sentinel").parentFile,
            context.cacheDir
        )

        internal fun isPrivateAppFilePath(
            target: File,
            incomingShareStagingDir: File,
            blockedRoots: Iterable<File>
        ): Boolean {
            val canonicalTarget = runCatching { target.canonicalFile.toPath() }.getOrNull() ?: return true
            val canonicalStaging = runCatching { incomingShareStagingDir.canonicalFile.toPath() }.getOrNull()
            if (canonicalStaging != null && canonicalTarget.startsWith(canonicalStaging)) {
                return false
            }
            return blockedRoots.any { root ->
                val canonicalRoot = runCatching { root.canonicalFile.toPath() }.getOrNull()
                canonicalRoot != null && canonicalTarget.startsWith(canonicalRoot)
            }
        }

        fun isActionableShareOrViewIntent(intent: Intent?, packageName: String? = null): Boolean {
            val action = intent?.action ?: return false
            if (action != Intent.ACTION_SEND &&
                action != Intent.ACTION_SEND_MULTIPLE &&
                action != Intent.ACTION_VIEW &&
                action != Intent.ACTION_EDIT
            ) {
                return false
            }
            val dataStr = intent.dataString
            if (!dataStr.isNullOrBlank() &&
                !packageName.isNullOrBlank() &&
                OAuthProviderSpec.isOAuthRedirectUri(dataStr, packageName)
            ) {
                return false
            }
            return when (action) {
                Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data != null || (intent.clipData?.itemCount ?: 0) > 0
                Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) != null ||
                    intent.data != null || (intent.clipData?.itemCount ?: 0) > 0 ||
                    !intent.getCharSequenceExtra(Intent.EXTRA_TEXT).isNullOrBlank()
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(
                    intent,
                    Intent.EXTRA_STREAM,
                    Uri::class.java
                )?.isNotEmpty() == true || (intent.clipData?.itemCount ?: 0) > 0
                else -> false
            }
        }

        fun classifyPayload(
            fileName: String?,
            mimeType: String?,
            headerBytes: ByteArray?
        ): Triple<IncomingPayloadKind, String, String> {
            val cleanName = sanitizeIncomingDisplayName(fileName)
            val extLower = sanitizeExtension(
                cleanName.substringAfterLast('.', "").takeIf { cleanName.contains('.') }
            )
            val mimeLower = mimeType?.trim()?.substringBefore(';')?.lowercase(Locale.US).orEmpty()

            if (extLower == "onnx") {
                return Triple(IncomingPayloadKind.ONNX_MODEL, "onnx", "application/octet-stream")
            }
            if (extLower in CUSTOM_WEIGHT_EXTENSIONS) {
                return Triple(IncomingPayloadKind.CUSTOM_AI_WEIGHTS, extLower, "application/octet-stream")
            }

            val hasSqliteMagic = headerBytes != null &&
                headerBytes.size >= SQLITE_MAGIC.size &&
                SQLITE_MAGIC.indices.all { i -> headerBytes[i] == SQLITE_MAGIC[i] }
            if (hasSqliteMagic ||
                extLower in SQLITE_EXTENSIONS ||
                mimeLower == "application/vnd.sqlite3" ||
                mimeLower == "application/x-sqlite3"
            ) {
                return Triple(
                    IncomingPayloadKind.SQLITE_DB,
                    extLower.ifBlank { "sqlite" },
                    mimeLower.ifBlank { "application/vnd.sqlite3" }
                )
            }

            if (extLower in APK_PACKAGE_EXTENSIONS || mimeLower == "application/vnd.android.package-archive") {
                return Triple(
                    IncomingPayloadKind.ANDROID_APK,
                    extLower.ifBlank { "apk" },
                    "application/vnd.android.package-archive"
                )
            }

            // Document & Reader formats MUST classify ahead of generic ZIP / RAR archives.
            val hasPdfMagic = headerBytes != null && headerBytes.size >= 5 &&
                headerBytes[0] == 0x25.toByte() && headerBytes[1] == 0x50.toByte() &&
                headerBytes[2] == 0x44.toByte() && headerBytes[3] == 0x46.toByte() && headerBytes[4] == 0x2D.toByte()
            if (extLower == "pdf" || mimeLower == "application/pdf" || hasPdfMagic) return Triple(IncomingPayloadKind.PDF_DOCUMENT, "pdf", "application/pdf")
            if (extLower == "epub" || mimeLower == "application/epub+zip") return Triple(IncomingPayloadKind.EPUB_BOOK, "epub", "application/epub+zip")
            if (extLower in setOf("mobi", "azw", "azw3", "kf8") || mimeLower in setOf("application/x-mobipocket-ebook", "application/vnd.amazon.ebook", "application/vnd.amazon.mobi8-ebook")) {
                val kindleExt = extLower.ifBlank { "mobi" }
                return Triple(IncomingPayloadKind.EPUB_BOOK, kindleExt, if (kindleExt == "azw3" || kindleExt == "azw") "application/vnd.amazon.ebook" else "application/x-mobipocket-ebook")
            }
            if (extLower == "fb2" || cleanName.lowercase(Locale.US).endsWith(".fb2.zip") || mimeLower == "application/x-fictionbook+xml") {
                return Triple(IncomingPayloadKind.EPUB_BOOK, extLower.ifBlank { "fb2" }, "application/x-fictionbook+xml")
            }
            if (extLower == "docx" || mimeLower == "application/vnd.openxmlformats-officedocument.wordprocessingml.document") {
                return Triple(IncomingPayloadKind.EPUB_BOOK, "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            }
            if (extLower == "odt" || mimeLower == "application/vnd.oasis.opendocument.text") {
                return Triple(IncomingPayloadKind.EPUB_BOOK, "odt", "application/vnd.oasis.opendocument.text")
            }
            if (extLower in setOf("cbz", "cbr", "cb7", "cbt") || mimeLower in setOf("application/vnd.comicbook+zip", "application/vnd.comicbook-rar", "application/x-cbz", "application/x-cbr", "application/x-cb7", "application/x-cbt")) {
                val comicExt = extLower.ifBlank { when { mimeLower.contains("rar") || mimeLower.contains("cbr") -> "cbr"; mimeLower.contains("cb7") -> "cb7"; mimeLower.contains("cbt") -> "cbt"; else -> "cbz" } }
                val comicMime = when (comicExt) { "cbr" -> "application/vnd.comicbook-rar"; "cb7" -> "application/x-cb7"; "cbt" -> "application/x-cbt"; else -> "application/vnd.comicbook+zip" }
                return Triple(IncomingPayloadKind.COMIC_BOOK, comicExt, comicMime)
            }

            val hasZipMagic = headerBytes != null && headerBytes.size >= 4 &&
                headerBytes[0] == 0x50.toByte() && headerBytes[1] == 0x4B.toByte() &&
                (headerBytes[2] == 0x03.toByte() || headerBytes[2] == 0x05.toByte())
            val has7zMagic = headerBytes != null && headerBytes.size >= 6 &&
                headerBytes[0] == 0x37.toByte() && headerBytes[1] == 0x7A.toByte() &&
                headerBytes[2] == 0xBC.toByte() && headerBytes[3] == 0xAF.toByte()
            val hasGzipMagic = headerBytes != null && headerBytes.size >= 2 &&
                headerBytes[0] == 0x1F.toByte() && headerBytes[1] == 0x8B.toByte()
            val hasXzMagic = headerBytes != null && headerBytes.size >= 6 &&
                headerBytes[0] == 0xFD.toByte() && headerBytes[1] == 0x37.toByte() &&
                headerBytes[2] == 0x7A.toByte() && headerBytes[3] == 0x58.toByte()
            val hasRarMagic = headerBytes != null && headerBytes.size >= 4 &&
                headerBytes[0] == 0x52.toByte() && headerBytes[1] == 0x61.toByte() &&
                headerBytes[2] == 0x72.toByte() && headerBytes[3] == 0x21.toByte()
            if (extLower in ARCHIVE_EXTENSIONS ||
                ArchiveFormatDetector.isBrowsableArchiveName(cleanName) ||
                hasZipMagic || has7zMagic || hasGzipMagic || hasXzMagic || hasRarMagic ||
                mimeLower in setOf(
                    "application/zip", "application/x-7z-compressed", "application/x-tar",
                    "application/gzip", "application/x-bzip2", "application/x-xz", "application/x-rar-compressed"
                )
            ) {
                val ext = extLower.ifBlank {
                    when {
                        has7zMagic -> "7z"
                        hasGzipMagic -> "gz"
                        hasXzMagic -> "xz"
                        hasRarMagic -> "rar"
                        else -> "zip"
                    }
                }
                return Triple(
                    IncomingPayloadKind.ARCHIVE,
                    ext,
                    mimeLower.ifBlank { "application/zip" }
                )
            }

            val mediaSpec = MediaFormatRegistry.resolve(
                fileName = cleanName,
                extension = extLower.ifBlank { null },
                mimeType = mimeLower.takeIf { it.isNotBlank() && it != "application/octet-stream" && it != "*/*" },
                magicHeader = headerBytes
            )
            if (mediaSpec != null) {
                val resolvedExt = mediaSpec.extension
                val kind = when (mediaSpec.family) {
                    MediaFamily.VIDEO -> IncomingPayloadKind.VIDEO
                    MediaFamily.AUDIO, MediaFamily.TRACKER, MediaFamily.MIDI -> IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI
                    MediaFamily.IMAGE -> if (resolvedExt in ANIMATED_OR_VECTOR_IMAGE_EXTENSIONS) {
                        IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE
                    } else {
                        IncomingPayloadKind.IMAGE
                    }
                }
                return Triple(kind, resolvedExt, mediaSpec.canonicalMime)
            }
            if (mimeLower.startsWith("image/")) {
                val ext = extLower.ifBlank { if (mimeLower.contains("svg")) "svg" else "jpg" }
                val kind = if (ext in ANIMATED_OR_VECTOR_IMAGE_EXTENSIONS || mimeLower.contains("svg")) {
                    IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE
                } else {
                    IncomingPayloadKind.IMAGE
                }
                return Triple(kind, ext, mimeLower)
            }
            if (mimeLower.startsWith("video/")) {
                return Triple(IncomingPayloadKind.VIDEO, extLower.ifBlank { "mp4" }, mimeLower)
            }
            if (mimeLower.startsWith("audio/")) {
                return Triple(IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI, extLower.ifBlank { "mp3" }, mimeLower)
            }

            if (extLower in TEXT_EXTENSIONS ||
                mimeLower.startsWith("text/") ||
                mimeLower in setOf("application/json", "application/xml", "application/javascript", "application/x-subrip") ||
                (extLower.isEmpty() && looksLikePrintableText(headerBytes))
            ) {
                return Triple(
                    IncomingPayloadKind.TEXT_OR_CODE,
                    extLower.ifBlank { "txt" },
                    mimeLower.ifBlank { "text/plain" }
                )
            }

            return Triple(
                IncomingPayloadKind.BINARY_HEX,
                extLower.ifBlank { "bin" },
                mimeLower.ifBlank { "application/octet-stream" }
            )
        }

        fun classifyUri(context: Context, uri: Uri): Triple<IncomingPayloadKind, String, String> {
            val file = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val candidate = File(uri.path!!)
                if (isPrivateAppFilePath(
                        candidate,
                        File(context.cacheDir, "incoming_share"),
                        defaultBlockedRoots(context)
                    )
                ) {
                    throw SecurityException("Access to app-private storage is blocked.")
                }
                candidate
            } else {
                null
            }
            var displayName = file?.name
            if (displayName.isNullOrBlank()) {
                runCatching {
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            displayName = c.getString(0)
                        }
                    }
                }
            }
            if (displayName.isNullOrBlank()) {
                displayName = uri.lastPathSegment?.substringAfterLast('/')
            }
            val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val header = runCatching {
                val stream = if (file != null && file.exists()) file.inputStream()
                else context.contentResolver.openInputStream(uri)
                stream?.use { input ->
                    val buf = ByteArray(256)
                    val read = input.read(buf)
                    if (read > 0) buf.copyOf(read) else null
                }
            }.getOrNull()
            return classifyPayload(displayName, mimeType, header)
        }

        private fun looksLikePrintableText(headerBytes: ByteArray?): Boolean {
            if (headerBytes == null || headerBytes.isEmpty()) return false
            var suspicious = 0
            for (b in headerBytes) {
                val v = b.toInt() and 0xFF
                if (v == 0) return false
                if (v < 0x09 || (v in 0x0E..0x1F && v != 0x1B)) {
                    suspicious++
                }
            }
            return suspicious <= (headerBytes.size / 16)
        }
    }
}
