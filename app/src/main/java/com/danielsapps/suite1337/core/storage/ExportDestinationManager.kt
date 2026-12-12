package com.danielsapps.suite1337.core.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichSha1Hasher
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class ExportFilenameContext(
    val originalName: String,
    val resolution: String? = null,
    val codec: String? = null,
    val tool: String? = null,
    val nowMs: Long = System.currentTimeMillis()
)

data class ExportCompletedEvent(
    val exportedUri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val tool: String? = null,
    val relativePath: String? = null,
    val nowMs: Long = System.currentTimeMillis(),
    val sha1Hex: String? = null
)

fun interface ExportCompletionHook {
    suspend fun onExportCompleted(event: ExportCompletedEvent)
}

/**
 * Single authority for all permanent user-facing exports:
 * - Default destinations via MediaStore (`IS_PENDING = 1 -> 0`):
 *     - Photos, videos & animated GIF/WebP -> `DCIM/1337 Suite`
 *     - Standalone audio (`audio/` MIME types) -> `Music/1337 Suite`
 * - Optional custom folder override via persisted `OpenDocumentTree` URI (`DocumentFile`).
 * - Configurable filename templates (`{original}`, `{date}`, `{time}`, `{resolution}`, `{codec}`, `{tool}`)
 *   and collision rules (`AUTO_INCREMENT` `_1` vs. `APPEND_TIMESTAMP`).
 * - Extensible [ExportCompletionHook] registry for optional auto-upload of finished exports.
 */
class ExportDestinationManager(
    private val context: Context,
    private val settingsPreferences: AppSettingsPreferences? = null,
    initialHooks: List<ExportCompletionHook> = emptyList(),
    private val serverConfigRepository: ServerConfigRepository? = null,
    private val serverConfigRepositoryProvider: (() -> ServerConfigRepository?)? = null
) {

    private val completionHooks = CopyOnWriteArrayList<ExportCompletionHook>(initialHooks)

    @Volatile
    var unifiedTransferRegistry: com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry? = null

    fun registerExportCompletionHook(hook: ExportCompletionHook) {
        if (hook !in completionHooks) {
            completionHooks += hook
        }
    }

    fun unregisterExportCompletionHook(hook: ExportCompletionHook) {
        completionHooks.remove(hook)
    }

    suspend fun isAutoUploadToImmichEnabled(): Boolean =
        getAutoUploadTargetService() == RemoteServiceId.IMMICH

    suspend fun setAutoUploadToImmich(enabled: Boolean, remoteAlbumName: String? = null) {
        val prefs = settingsPreferences ?: return
        prefs.setAutoUploadExportsEnabled(enabled)
        if (enabled) {
            prefs.setAutoUploadTargetServiceId(RemoteServiceId.IMMICH.id)
        }
        if (remoteAlbumName != null) {
            prefs.setAutoUploadRemotePath(remoteAlbumName)
        }
    }

    fun supportedAutoUploadTargets(): List<RemoteServiceId> =
        Companion.supportedAutoUploadTargets()

    fun configuredAutoUploadTargets(
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        settings: AppSettings? = null
    ): List<RemoteServiceId> = Companion.filterConfiguredAutoUploadTargets(configs, settings)

    suspend fun getAutoUploadTargetService(): RemoteServiceId? {
        val settings = settingsPreferences?.awaitLoadedSettings() ?: return null
        if (!settings.autoUploadExportsEnabled) return null
        val target = RemoteServiceId.fromId(settings.autoUploadTargetServiceId) ?: RemoteServiceId.IMMICH
        if (!target.supportsTransferUploads) return null
        if (!target.featureIds.all { settings.isFeatureIdVisible(it) }) return null
        val configs = (serverConfigRepository ?: serverConfigRepositoryProvider?.invoke())?.configsFlow?.value
        if (configs != null) {
            val cfg = configs[target] ?: return null
            if (!cfg.isActivelyConfigured(settings)) return null
        }
        return target
    }

    suspend fun setAutoUploadTarget(
        enabled: Boolean,
        targetService: RemoteServiceId? = null,
        remoteFolderPath: String? = null
    ) {
        val prefs = settingsPreferences ?: return
        prefs.setAutoUploadExportsEnabled(enabled)
        if (enabled && targetService != null && targetService.supportsTransferUploads) {
            prefs.setAutoUploadTargetServiceId(targetService.id)
        }
        if (remoteFolderPath != null) {
            prefs.setAutoUploadRemotePath(remoteFolderPath)
        }
    }

    suspend fun dispatchExportCompleted(event: ExportCompletedEvent) {
        for (hook in completionHooks) {
            runCatching { hook.onExportCompleted(event) }
        }
    }

    suspend fun exportFile(
        sourceFile: File,
        extension: String,
        mimeType: String,
        filenameContext: ExportFilenameContext,
        explicitTargetUri: Uri? = null,
        explicitRelativePath: String? = null,
        dateTakenMs: Long? = null,
        useDirectDisplayName: String? = null,
        notifyCompletionHooks: Boolean = true,
        recordInTransferRegistry: Boolean = true
    ): Uri = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw IOException("Export output file was empty or missing.")
        }
        val sourceSizeBytes = sourceFile.length()
        val settings = settingsPreferences?.awaitLoadedSettings() ?: AppSettings()
        val exportRegistry = if (recordInTransferRegistry) unifiedTransferRegistry else null
        val exportTransferId = if (exportRegistry != null) "export:${java.util.UUID.randomUUID()}" else null
        val displayTitle = useDirectDisplayName ?: filenameContext.originalName
        exportTransferId?.let { id ->
            runCatching {
                exportRegistry?.ledger?.getOrCreateTransfer(
                    explicitTransferId = id,
                    batchId = "exports",
                    direction = com.danielsapps.suite1337.data.local.TransferRecordDirection.DOWNLOAD,
                    mechanism = com.danielsapps.suite1337.data.local.TransferMechanism.GALLERY_EXPORT,
                    protocolLabel = "Export",
                    title = displayTitle,
                    sourceUri = sourceFile.absolutePath,
                    destParentUri = explicitRelativePath ?: "DCIM/1337 Suite",
                    destDisplayName = displayTitle,
                    totalBytes = sourceSizeBytes
                )
                exportRegistry?.ledger?.markActive(id)
            }
        }
        try {
            // 1. Explicit Save-As target URI always wins
            if (explicitTargetUri != null) {
                val out = writeToExplicitUri(sourceFile, explicitTargetUri)
                val isCacheScratch = explicitTargetUri.scheme == "file" &&
                    !explicitTargetUri.path.isNullOrBlank() &&
                    runCatching {
                        val targetCanon = File(explicitTargetUri.path!!).canonicalPath
                        val cacheCanon = context.cacheDir.canonicalPath
                        targetCanon.startsWith(cacheCanon + File.separator)
                    }.getOrDefault(false)
                if (notifyCompletionHooks && !isCacheScratch) {
                    val sha1 = maybeComputeAutoUploadSha1(sourceFile, settings, explicitRelativePath, out)
                    dispatchExportCompleted(
                        ExportCompletedEvent(
                            exportedUri = out,
                            displayName = displayTitle,
                            mimeType = mimeType,
                            sizeBytes = sourceSizeBytes,
                            tool = filenameContext.tool,
                            relativePath = explicitRelativePath,
                            nowMs = filenameContext.nowMs,
                            sha1Hex = sha1
                        )
                    )
                }
                exportTransferId?.let { id -> runCatching { exportRegistry?.ledger?.markCompleted(id, sourceSizeBytes, out.toString()) } }
                return@withContext out
            }

            val cleanExt = extension.trimStart('.').lowercase(Locale.US).ifBlank {
                mimeType.substringAfter('/', "mp4").substringBefore(';').lowercase(Locale.US)
            }

            val baseStem = if (!useDirectDisplayName.isNullOrBlank()) {
                sanitizeFileNameComponent(useDirectDisplayName.substringBeforeLast('.'))
            } else {
                renderFilenameStem(
                    template = settings.exportFilenameTemplate,
                    context = filenameContext
                )
            }

            // 2. Persisted custom OpenDocumentTree override (when not overridden by explicitRelativePath)
            val treeUriString = if (explicitRelativePath.isNullOrBlank()) settings.customExportTreeUri else null
            if (!treeUriString.isNullOrBlank()) {
                val customUri = runCatching { Uri.parse(treeUriString) }.getOrNull()
                if (customUri != null) {
                    val exported = tryWriteToDocumentTree(
                        sourceFile = sourceFile,
                        treeUri = customUri,
                        baseStem = baseStem,
                        extension = cleanExt,
                        mimeType = mimeType,
                        collisionRule = settings.exportCollisionRule,
                        nowMs = filenameContext.nowMs
                    )
                    if (exported != null) {
                        if (notifyCompletionHooks) {
                            val sha1 = maybeComputeAutoUploadSha1(sourceFile, settings, explicitRelativePath, exported.first)
                            dispatchExportCompleted(
                                ExportCompletedEvent(
                                    exportedUri = exported.first,
                                    displayName = exported.second,
                                    mimeType = mimeType,
                                    sizeBytes = sourceSizeBytes,
                                    tool = filenameContext.tool,
                                    relativePath = explicitRelativePath,
                                    nowMs = filenameContext.nowMs,
                                    sha1Hex = sha1
                                )
                            )
                        }
                        exportTransferId?.let { id -> runCatching { exportRegistry?.ledger?.markCompleted(id, sourceSizeBytes, exported.first.toString()) } }
                        return@withContext exported.first
                    }
                }
            }

            // 3. Default scoped MediaStore destination
            val (collectionUri, relativeDir) = resolveMediaStoreTarget(
                mimeType = mimeType,
                explicitRelativePath = explicitRelativePath
            )

            val existingNames = queryExistingMediaStoreNames(collectionUri, relativeDir)
            val finalDisplayName = resolveCollision(
                baseStem = baseStem,
                extension = cleanExt,
                collisionRule = settings.exportCollisionRule,
                existingNames = existingNames,
                nowMs = filenameContext.nowMs
            )

            val outUri = insertIntoMediaStore(
                sourceFile = sourceFile,
                collectionUri = collectionUri,
                relativeDir = relativeDir,
                displayName = finalDisplayName,
                mimeType = mimeType,
                dateTakenMs = dateTakenMs
            )
            if (notifyCompletionHooks) {
                val sha1 = maybeComputeAutoUploadSha1(sourceFile, settings, relativeDir, outUri)
                dispatchExportCompleted(
                    ExportCompletedEvent(
                        exportedUri = outUri,
                        displayName = finalDisplayName,
                        mimeType = mimeType,
                        sizeBytes = sourceSizeBytes,
                        tool = filenameContext.tool,
                        relativePath = relativeDir,
                        nowMs = filenameContext.nowMs,
                        sha1Hex = sha1
                    )
                )
            }
            exportTransferId?.let { id -> runCatching { exportRegistry?.ledger?.markCompleted(id, sourceSizeBytes, outUri.toString()) } }
            outUri
        } catch (t: Throwable) {
            exportTransferId?.let { id -> runCatching { exportRegistry?.ledger?.markFailed(id, t.message ?: t.javaClass.simpleName) } }
            throw t
        }
    }

    private suspend fun maybeComputeAutoUploadSha1(
        sourceFile: File,
        settings: AppSettings,
        relativePath: String?,
        outUri: Uri
    ): String? {
        if (!settings.autoUploadExportsEnabled || completionHooks.isEmpty()) return null
        getAutoUploadTargetService() ?: return null
        val pathText = "${relativePath.orEmpty()} $outUri".lowercase(Locale.US)
        if (".nomedia" in pathText) return null
        return runCatching { ImmichSha1Hasher.computeSha1Hex(sourceFile).first }.getOrNull()
    }

    fun resolveTreeDisplayName(treeUri: Uri): String {
        val doc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
        val name = doc?.name?.takeIf { it.isNotBlank() }
        if (name != null) return name
        val segment = treeUri.lastPathSegment.orEmpty()
        return segment.substringAfter(':').ifBlank { segment }.ifBlank { "Custom Folder" }
    }

    private suspend fun copyCooperatively(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) output.write(buffer, 0, read)
        }
    }

    private suspend fun writeToExplicitUri(sourceFile: File, targetUri: Uri): Uri {
        if (targetUri.scheme == "file" && !targetUri.path.isNullOrBlank()) {
            val targetFile = File(targetUri.path!!)
            targetFile.parentFile?.mkdirs()
            try {
                sourceFile.inputStream().use { input ->
                    targetFile.outputStream().use { output ->
                        copyCooperatively(input, output)
                    }
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            return targetUri
        }
        val out = context.contentResolver.openOutputStream(targetUri, "wt")
            ?: context.contentResolver.openOutputStream(targetUri)
            ?: throw IOException("Unable to open destination URI for writing: $targetUri")
        try {
            out.use { outputStream ->
                sourceFile.inputStream().use { inputStream ->
                    copyCooperatively(inputStream, outputStream)
                }
            }
        } catch (t: Throwable) {
            runCatching {
                val deletedDoc = android.provider.DocumentsContract.deleteDocument(context.contentResolver, targetUri)
                if (!deletedDoc) context.contentResolver.delete(targetUri, null, null)
            }
            throw t
        }
        return targetUri
    }

    private suspend fun tryWriteToDocumentTree(
        sourceFile: File,
        treeUri: Uri,
        baseStem: String,
        extension: String,
        mimeType: String,
        collisionRule: ExportCollisionRule,
        nowMs: Long
    ): Pair<Uri, String>? {
        val rootDoc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
        if (rootDoc == null || !rootDoc.exists() || !rootDoc.canWrite()) {
            return null
        }

        val existingNames = runCatching {
            rootDoc.listFiles().mapNotNull { it.name }.toSet()
        }.getOrDefault(emptySet())

        val finalName = resolveCollision(
            baseStem = baseStem,
            extension = extension,
            collisionRule = collisionRule,
            existingNames = existingNames,
            nowMs = nowMs
        )

        val created = rootDoc.createFile(mimeType, finalName) ?: return null
        return try {
            val out = context.contentResolver.openOutputStream(created.uri)
                ?: throw IOException("Failed to open SAF output stream for ${created.uri}")
            out.use { output ->
                sourceFile.inputStream().use { input ->
                    copyCooperatively(input, output)
                }
            }
            created.uri to finalName
        } catch (t: Throwable) {
            runCatching { created.delete() }
            throw t
        }
    }

    private fun queryExistingMediaStoreNames(collectionUri: Uri, relativeDir: String): Set<String> {
        val normalizedDir = relativeDir.trimEnd('/') + "/"
        val names = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                collectionUri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(normalizedDir, relativeDir.trimEnd('/')),
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (nameCol >= 0) {
                    while (cursor.moveToNext()) {
                        cursor.getString(nameCol)?.let { names += it }
                    }
                }
            }
        }
        return names
    }

    private suspend fun insertIntoMediaStore(
        sourceFile: File,
        collectionUri: Uri,
        relativeDir: String,
        displayName: String,
        mimeType: String,
        dateTakenMs: Long?
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            if (dateTakenMs != null && dateTakenMs > 0L) {
                put(MediaStore.MediaColumns.DATE_TAKEN, dateTakenMs)
            }
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val insertedUri = resolver.insert(collectionUri, values)
            ?: throw IOException("Failed to create MediaStore entry for $displayName")

        return try {
            val outStream = resolver.openOutputStream(insertedUri)
                ?: throw IOException("Failed to open MediaStore output stream for $insertedUri")
            outStream.use { output ->
                sourceFile.inputStream().use { input ->
                    copyCooperatively(input, output)
                }
            }
            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            insertedUri
        } catch (t: Throwable) {
            runCatching { resolver.delete(insertedUri, null, null) }
            throw t
        }
    }

    companion object {
        const val DEFAULT_APP_EXPORT_FOLDER = "1337 Suite"
        const val DEFAULT_MEDIA_RELATIVE_PATH = "DCIM/$DEFAULT_APP_EXPORT_FOLDER"
        const val DEFAULT_AUDIO_RELATIVE_PATH = "Music/$DEFAULT_APP_EXPORT_FOLDER"

        fun supportedAutoUploadTargets(): List<RemoteServiceId> =
            RemoteServiceId.entries.filter { it.supportsTransferUploads }

        fun filterConfiguredAutoUploadTargets(
            configs: Map<RemoteServiceId, RemoteServiceConfig>,
            settings: AppSettings? = null
        ): List<RemoteServiceId> = supportedAutoUploadTargets().filter { serviceId ->
            val cfg = configs[serviceId]
            if (settings != null) {
                cfg != null && cfg.isActivelyConfigured(settings)
            } else {
                cfg != null && cfg.isEnabled && cfg.hasSavedCredentials && cfg.hasAnyEndpoint
            }
        }

        val TEMPLATE_TOKENS: List<String> = listOf(
            "{original}",
            "{date}",
            "{time}",
            "{resolution}",
            "{codec}",
            "{tool}"
        )

        private val IMAGE_ALLOWED_ROOTS = setOf("dcim", "pictures")
        private val VIDEO_ALLOWED_ROOTS = setOf("dcim", "movies", "pictures")
        private val AUDIO_ALLOWED_ROOTS = setOf(
            "alarms",
            "audiobooks",
            "music",
            "notifications",
            "podcasts",
            "recordings",
            "ringtones"
        )

        /**
         * Resolves a legal `(collectionUri, relativePath)` pair for MediaStore insertion.
         *
         * On Android 10+, inserting into `MediaStore.Images`/`Video`/`Audio` with a disallowed
         * primary root (such as `Download/`, `Documents/`, or a hidden `.nomedia` directory)
         * throws `IllegalArgumentException`. This helper routes `Download/...` to
         * `MediaStore.Downloads` and falls back to the MIME-appropriate default folder for
         * any invalid or dot-hidden path.
         */
        fun resolveMediaStoreTarget(
            mimeType: String,
            explicitRelativePath: String?
        ): Pair<Uri, String> {
            val (defaultCollection, defaultRelDir) = defaultMediaStoreTarget(mimeType)
            val cleaned = normalizeRelativePath(explicitRelativePath)
                ?: return defaultCollection to defaultRelDir

            val segments = cleaned.split('/').filter { it.isNotBlank() }
            if (segments.isEmpty() || segments.any { it == ".." || it.startsWith(".") }) {
                return defaultCollection to defaultRelDir
            }
            val topDir = segments.first().lowercase(Locale.US)
            if (topDir == "download") {
                return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to cleaned
            }

            val lowerMime = mimeType.lowercase(Locale.US)
            val isAllowedForCollection = when {
                lowerMime.startsWith("image/") -> topDir in IMAGE_ALLOWED_ROOTS
                lowerMime.startsWith("video/") -> topDir in VIDEO_ALLOWED_ROOTS
                lowerMime.startsWith("audio/") -> topDir in AUDIO_ALLOWED_ROOTS
                else -> false
            }
            return if (isAllowedForCollection) {
                defaultCollection to cleaned
            } else {
                defaultCollection to defaultRelDir
            }
        }

        internal fun normalizeRelativePath(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim().replace('\\', '/').trim('/')
            return trimmed.takeIf { it.isNotBlank() }
        }

        fun defaultMediaStoreTarget(mimeType: String): Pair<Uri, String> {
            val lower = mimeType.lowercase(Locale.US)
            return when {
                lower.startsWith("video/") -> {
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                        DEFAULT_MEDIA_RELATIVE_PATH
                }
                lower.startsWith("audio/") -> {
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                        DEFAULT_AUDIO_RELATIVE_PATH
                }
                lower.startsWith("image/") -> {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                        DEFAULT_MEDIA_RELATIVE_PATH
                }
                else -> {
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                        "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_APP_EXPORT_FOLDER"
                }
            }
        }

        fun defaultRelativePathForMime(mimeType: String): String {
            val lower = mimeType.lowercase(Locale.US)
            return when {
                lower.startsWith("audio/") -> DEFAULT_AUDIO_RELATIVE_PATH
                lower.startsWith("video/") || lower.startsWith("image/") -> DEFAULT_MEDIA_RELATIVE_PATH
                else -> "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_APP_EXPORT_FOLDER"
            }
        }

        /**
         * Renders a filename stem (without extension) from [template] and [context],
         * cleanly collapsing empty optional tokens like `{resolution}`, `{codec}`, or `{tool}`.
         */
        fun renderFilenameStem(
            template: String,
            context: ExportFilenameContext
        ): String {
            val date = Date(context.nowMs)
            val dateStr = SimpleDateFormat("yyyyMMdd", Locale.US).format(date)
            val timeStr = SimpleDateFormat("HHmmss", Locale.US).format(date)
            val originalStem = sanitizeFileNameComponent(
                context.originalName.substringBeforeLast('.').ifBlank { "export" }
            )
            val resolution = sanitizeFileNameComponent(context.resolution.orEmpty())
            val codec = sanitizeFileNameComponent(context.codec.orEmpty())
            val tool = sanitizeFileNameComponent(context.tool.orEmpty())

            val effectiveTemplate = template.trim().ifBlank { AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE }
            val replaced = effectiveTemplate
                .replace("{original}", originalStem, ignoreCase = true)
                .replace("{date}", dateStr, ignoreCase = true)
                .replace("{time}", timeStr, ignoreCase = true)
                .replace("{resolution}", resolution, ignoreCase = true)
                .replace("{codec}", codec, ignoreCase = true)
                .replace("{tool}", tool, ignoreCase = true)

            return sanitizeFileNameComponent(replaced)
                .replace(Regex("_{2,}"), "_")
                .replace(Regex("-{2,}"), "-")
                .replace(Regex("(?i)(_edited){2,}"), "_edited")
                .replace(Regex("^[._-]+|[._-]+$"), "")
                .ifBlank { "${originalStem}_edited" }
        }

        /**
         * Resolves filename collisions against [existingNames] (case-insensitive) according to [collisionRule].
         */
        fun resolveCollision(
            baseStem: String,
            extension: String,
            collisionRule: ExportCollisionRule,
            existingNames: Set<String>,
            nowMs: Long = System.currentTimeMillis()
        ): String {
            val cleanStem = sanitizeFileNameComponent(baseStem).ifBlank { "export" }
            val cleanExt = extension.trimStart('.').lowercase(Locale.US)
            val existingLower = existingNames.mapTo(HashSet()) { it.lowercase(Locale.US) }

            val candidate = if (cleanExt.isBlank()) cleanStem else "$cleanStem.$cleanExt"
            if (candidate.lowercase(Locale.US) !in existingLower) {
                return candidate
            }

            when (collisionRule) {
                ExportCollisionRule.AUTO_INCREMENT -> {
                    var counter = 1
                    while (true) {
                        val next = if (cleanExt.isBlank()) {
                            "${cleanStem}_$counter"
                        } else {
                            "${cleanStem}_$counter.$cleanExt"
                        }
                        if (next.lowercase(Locale.US) !in existingLower) {
                            return next
                        }
                        counter++
                    }
                }
                ExportCollisionRule.APPEND_TIMESTAMP -> {
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
                    val tsCandidate = if (cleanExt.isBlank()) {
                        "${cleanStem}_$ts"
                    } else {
                        "${cleanStem}_$ts.$cleanExt"
                    }
                    if (tsCandidate.lowercase(Locale.US) !in existingLower) {
                        return tsCandidate
                    }
                    var counter = 1
                    while (true) {
                        val next = if (cleanExt.isBlank()) {
                            "${cleanStem}_${ts}_$counter"
                        } else {
                            "${cleanStem}_${ts}_$counter.$cleanExt"
                        }
                        if (next.lowercase(Locale.US) !in existingLower) {
                            return next
                        }
                        counter++
                    }
                }
            }
        }

        fun previewExampleFilename(
            template: String,
            collisionRule: ExportCollisionRule,
            extension: String = "mp4"
        ): String {
            val stem = renderFilenameStem(
                template = template,
                context = ExportFilenameContext(
                    originalName = "VID_2026_clip.mp4",
                    resolution = "1080p",
                    codec = "h264",
                    tool = "trim"
                )
            )
            val sample = "$stem.$extension"
            return when (collisionRule) {
                ExportCollisionRule.AUTO_INCREMENT -> "$sample  (if exists -> ${stem}_1.$extension)"
                ExportCollisionRule.APPEND_TIMESTAMP -> "$sample  (if exists -> ${stem}_yyyyMMdd_HHmmss.$extension)"
            }
        }

        fun sanitizeFileNameComponent(raw: String): String {
            return raw
                .replace(Regex("[/\\\\:*?\"<>|\\r\\n\\t]"), "_")
                .trim()
                .take(120)
        }
    }
}
