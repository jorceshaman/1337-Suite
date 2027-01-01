package com.danielsapps.suite1337.core.studio.photo.stack

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Lightweight cross-module descriptor passed into Batch Apply Look and `.1337stack` export. */
data class BatchLookTarget(
    val uriString: String,
    val displayName: String,
    val extension: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L
)

enum class PhotoStackSaveMode { SAVE_COPY, REPLACE_ORIGINAL }

data class PhotoStackExportRequest(
    val sourceUriString: String,
    val displayName: String,
    val extensionHint: String = "",
    val mimeTypeHint: String = "",
    val sizeBytesHint: Long = 0L,
    val stack: PhotoEditStack,
    val saveMode: PhotoStackSaveMode = PhotoStackSaveMode.SAVE_COPY,
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 95,
    val preserveExif: Boolean = true,
    val preserveGainmap: Boolean = true,
    val saveToRemoteSourceFolder: Boolean = true,
    val saveSidecar: Boolean = true
)

sealed interface PhotoStackExportResult {
    data class Success(
        val savedName: String,
        val outputUri: Uri? = null,
        val outputWidth: Int,
        val outputHeight: Int,
        val sidecarSaved: Boolean = false
    ) : PhotoStackExportResult

    data class Failure(val message: String) : PhotoStackExportResult
}

data class PhotoStackBatchResult(
    val totalCount: Int,
    val succeededCount: Int,
    val failedCount: Int,
    val cancelled: Boolean = false
)

/**
 * Atomic JSON repository for user-saved portable [PhotoLookRecipe] presets (merged with
 * [PhotoLookRecipeCodec.builtInLooks] for immediate offline availability).
 */
class PhotoLookRepository(
    private val storageFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val mutex = Mutex()
    private val _customLooks = MutableStateFlow<List<PhotoLookRecipe>>(emptyList())
    val customLooks: StateFlow<List<PhotoLookRecipe>> = _customLooks.asStateFlow()
    private val _allLooks = MutableStateFlow(PhotoLookRecipeCodec.builtInLooks())
    val allLooks: StateFlow<List<PhotoLookRecipe>> = _allLooks.asStateFlow()
    @Volatile private var loaded = false

    suspend fun ensureLoaded(): List<PhotoLookRecipe> = withContext(ioDispatcher) {
        mutex.withLock {
            if (!loaded) {
                val parsed = if (storageFile.isFile) {
                    runCatching { PhotoLookRecipeCodec.decodeLookListJson(storageFile.readText(Charsets.UTF_8)) }
                        .getOrDefault(emptyList())
                } else emptyList()
                _customLooks.value = parsed
                _allLooks.value = PhotoLookRecipeCodec.builtInLooks() + parsed
                loaded = true
            }
            _allLooks.value
        }
    }

    suspend fun saveLook(recipe: PhotoLookRecipe): PhotoLookRecipe = withContext(ioDispatcher) {
        mutex.withLock {
            ensureLoadedLocked()
            val clean = recipe.copy(
                id = recipe.id.ifBlank { UUID.randomUUID().toString().take(12) },
                createdAtMs = recipe.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                isBuiltIn = false,
                stack = recipe.stack.stripImageSpecificMasks()
            )
            val next = _customLooks.value.filterNot { it.id == clean.id } + clean
            persistLocked(next)
            clean
        }
    }

    suspend fun deleteLook(lookId: String) = withContext(ioDispatcher) {
        mutex.withLock {
            ensureLoadedLocked()
            val next = _customLooks.value.filterNot { it.id == lookId }
            persistLocked(next)
        }
    }

    suspend fun importLookJson(rawJson: String): PhotoLookRecipe? {
        val parsed = PhotoLookRecipeCodec.decodeLookJson(rawJson) ?: return null
        return saveLook(parsed.copy(id = UUID.randomUUID().toString().take(12), isBuiltIn = false))
    }

    suspend fun exportBackupJson(): String = withContext(ioDispatcher) {
        mutex.withLock {
            ensureLoadedLocked()
            if (_customLooks.value.isEmpty()) "" else PhotoLookRecipeCodec.encodeLookListJson(_customLooks.value)
        }
    }

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int = withContext(ioDispatcher) {
        mutex.withLock {
            ensureLoadedLocked()
            val incoming = if (rawJson.isBlank()) emptyList() else PhotoLookRecipeCodec.decodeLookListJson(rawJson)
            val next = if (merge) {
                val map = LinkedHashMap<String, PhotoLookRecipe>()
                _customLooks.value.forEach { map[it.id] = it }
                incoming.forEach { map[it.id] = it.copy(isBuiltIn = false) }
                map.values.toList()
            } else {
                incoming.map { it.copy(isBuiltIn = false) }
            }
            persistLocked(next)
            incoming.size
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val parsed = if (storageFile.isFile) {
            runCatching { PhotoLookRecipeCodec.decodeLookListJson(storageFile.readText(Charsets.UTF_8)) }
                .getOrDefault(emptyList())
        } else emptyList()
        _customLooks.value = parsed
        _allLooks.value = PhotoLookRecipeCodec.builtInLooks() + parsed
        loaded = true
    }

    private fun persistLocked(next: List<PhotoLookRecipe>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(parent ?: storageFile.absoluteFile.parentFile, "${storageFile.name}.tmp")
        val encoded = PhotoLookRecipeCodec.encodeLookListJson(next)
        FileOutputStream(tmp).use { out ->
            out.write(encoded.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (storageFile.exists()) storageFile.delete()
        if (!tmp.renameTo(storageFile)) {
            tmp.copyTo(storageFile, overwrite = true)
            tmp.delete()
        }
        _customLooks.value = next
        _allLooks.value = PhotoLookRecipeCodec.builtInLooks() + next
    }
}

/**
 * Reads and writes `.1337stack` non-destructive sidecars alongside local (`file://`/`.nomedia`)
 * or remote (`ExplorerFileSystem` `smb://`, etc.) images, falling back to app-private storage
 * (`filesDir/photo_stacks/<sha256>.1337stack`) for scoped `content://` URIs.
 */
class PhotoStackSidecarStore(private val context: Context) {

    suspend fun loadSidecar(
        sourceUriString: String,
        displayName: String,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ): PhotoStackSidecarDocument? = withContext(Dispatchers.IO) {
        val resolved = UniversalPhotoStreamResolver.resolveSource(
            uriString = sourceUriString,
            displayNameHint = displayName,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
        val raw = runCatching {
            val remote = resolved.remoteLocation
            val localFile = resolved.localFile
            when {
                remote != null -> {
                    val sidecarPath = ExplorerPathUtils.joinPath(remote.parentPath, sidecarNameFor(remote.fileName))
                    if (remote.fileSystem.stat(sidecarPath) != null) {
                        remote.fileSystem.openInputStream(sidecarPath).use { it.readBytes().toString(Charsets.UTF_8) }
                    } else null
                }
                localFile != null && localFile.parentFile != null -> {
                    val sidecar = File(localFile.parentFile, sidecarNameFor(localFile.name))
                    if (sidecar.isFile) sidecar.readText(Charsets.UTF_8) else null
                }
                else -> {
                    val f = privateFallbackFile(sourceUriString)
                    if (f.isFile) f.readText(Charsets.UTF_8) else null
                }
            }
        }.getOrNull()
        raw?.let(PhotoEditStackCodec::decodeSidecarJson)
    }

    suspend fun saveSidecar(
        sourceUriString: String,
        displayName: String,
        stack: PhotoEditStack,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ): Boolean = withContext(Dispatchers.IO) {
        val doc = PhotoStackSidecarDocument(
            schemaVersion = 1,
            sourceFileName = displayName,
            updatedAtMs = System.currentTimeMillis(),
            stack = stack
        )
        val bytes = PhotoEditStackCodec.encodeSidecarJson(doc).toByteArray(Charsets.UTF_8)
        val resolved = UniversalPhotoStreamResolver.resolveSource(
            uriString = sourceUriString,
            displayNameHint = displayName,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
        runCatching {
            val remote = resolved.remoteLocation
            val localFile = resolved.localFile
            when {
                remote != null -> {
                    val targetName = sidecarNameFor(remote.fileName)
                    val tmpName = ".${targetName}.1337part_${UUID.randomUUID().toString().take(8)}"
                    val tmpPath = ExplorerPathUtils.joinPath(remote.parentPath, tmpName)
                    try {
                        remote.fileSystem.openOutputStream(tmpPath, "application/json", append = false).use {
                            it.write(bytes)
                            it.flush()
                        }
                        remote.fileSystem.moveOnServerWithStats(
                            sourceFs = remote.fileSystem,
                            sourcePath = tmpPath,
                            targetParentPath = remote.parentPath,
                            targetName = targetName,
                            overwrite = true,
                            sourceIsDirectory = false,
                            sourceSizeBytesHint = bytes.size.toLong()
                        )
                    } catch (t: Throwable) {
                        runCatching { remote.fileSystem.delete(tmpPath, recursive = false) }
                        throw t
                    }
                    true
                }
                localFile != null && localFile.parentFile != null && localFile.parentFile!!.canWrite() -> {
                    val target = File(localFile.parentFile, sidecarNameFor(localFile.name))
                    val tmp = File(localFile.parentFile, ".${target.name}.1337part_${UUID.randomUUID().toString().take(8)}")
                    FileOutputStream(tmp).use { it.write(bytes); it.flush() }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
                    true
                }
                else -> {
                    val f = privateFallbackFile(sourceUriString)
                    f.parentFile?.mkdirs()
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    FileOutputStream(tmp).use { it.write(bytes); it.flush() }
                    if (f.exists()) f.delete()
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                    true
                }
            }
        }.getOrDefault(false)
    }

    private fun sidecarNameFor(fileName: String): String =
        "${fileName.substringBeforeLast('.', fileName)}.1337stack"

    private fun privateFallbackFile(uriString: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(uriString.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return File(File(context.filesDir, "photo_stacks"), "$hex.1337stack")
    }
}

/**
 * Full-resolution non-destructive [PhotoEditStack] exporter preserving EXIF & Android 14+
 * Ultra HDR `Bitmap.gainmap`, routing across `ExportDestinationManager` and `ExplorerFileSystem`,
 * and reporting progress to `UnifiedEditConversionRegistry` Tab 2.
 */
class PhotoStackExportManager(
    private val context: Context,
    private val exportDestinationManager: ExportDestinationManager,
    private val sidecarStore: PhotoStackSidecarStore,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val transcoder: ImageFormatTranscoder? = null,
    private val mountRegistryProvider: () -> MountRegistry? = { null },
    private val remoteStorageCoordinatorProvider: () -> RemoteStorageCoordinator? = { null },
    private val mirroredThumbDbStoreProvider: () -> MirroredThumbDbStore? = { null },
    private val localAiImageEngineProvider: () -> LocalAiImageEngine? = { null },
    private val localAiModelRepositoryProvider: () -> LocalAiModelRepository? = { null },
    private val onMediaSaved: () -> Unit = {}
) {
    suspend fun exportFullResolution(
        request: PhotoStackExportRequest,
        fileSuffix: String = "edited",
        registerInTab2: Boolean = true
    ): PhotoStackExportResult = withContext(Dispatchers.IO) {
        val jobId = "photo_stack:${UUID.randomUUID().toString().take(8)}"
        if (registerInTab2) {
            editConversionRegistry.register(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = request.displayName,
                    state = EditConversionJobState.RUNNING,
                    percent = 10
                ),
                object : EditConversionJobActions {
                    override fun pause() {}
                    override fun resume() {}
                    override fun cancel() {}
                    override fun retry() {}
                }
            )
        }
        val mountRegistry = mountRegistryProvider()
        val remoteCoordinator = remoteStorageCoordinatorProvider()
        val resolved = UniversalPhotoStreamResolver.resolveSource(
            uriString = request.sourceUriString,
            displayNameHint = request.displayName,
            extensionHint = request.extensionHint,
            mimeTypeHint = request.mimeTypeHint,
            sizeBytesHint = request.sizeBytesHint,
            contentUri = runCatching { Uri.parse(request.sourceUriString) }.getOrNull(),
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteCoordinator
        )
        val extLower = resolved.extension.ifBlank { "jpg" }.lowercase(Locale.US)
        val outFmt = request.outputFormat
        val enhancerFmt = when (outFmt) {
            ImageOutputFormat.PNG -> EnhancerOutputFormat.PNG
            ImageOutputFormat.WEBP -> EnhancerOutputFormat.WEBP
            else -> EnhancerOutputFormat.JPEG
        }
        val srcTemp = File.createTempFile("pstack_src_", ".$extLower", context.cacheDir)
        val outTemp = File.createTempFile("pstack_out_", ".${outFmt.extension}", context.cacheDir)
        var decoded: Bitmap? = null
        var rendered: Bitmap? = null
        try {
            val inp = UniversalPhotoStreamResolver.openInputStream(resolved, context, mountRegistry)
                ?: return@withContext failJob(jobId, registerInTab2, "Could not open source image.")
            val bytesCopied = inp.use { FileOutputStream(srcTemp).use { out -> it.copyTo(out, 64 * 1024) } }
            if (bytesCopied <= 0L) return@withContext failJob(jobId, registerInTab2, "Source image stream was empty.")

            val localSrc = UniversalPhotoStreamResolver.resolveSource(
                uriString = Uri.fromFile(srcTemp).toString(),
                displayNameHint = request.displayName,
                extensionHint = extLower,
                mimeTypeHint = resolved.mimeType,
                sizeBytesHint = srcTemp.length(),
                contentUri = Uri.fromFile(srcTemp)
            )
            decoded = UniversalPhotoStreamResolver.decodePhoto(
                context = context,
                source = localSrc,
                maxSidePx = 6144,
                fullRes = true,
                transcoder = transcoder
            )?.bitmap ?: return@withContext failJob(jobId, registerInTab2, "Unable to decode source image.")

            if (registerInTab2) {
                editConversionRegistry.publish(
                    editConversionRegistry.get(jobId)?.copy(percent = 45)
                        ?: EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, request.displayName, state = EditConversionJobState.RUNNING, percent = 45)
                )
            }

            val baseForRender = if (!request.preserveGainmap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && decoded.hasGainmap()) {
                decoded.copy(Bitmap.Config.ARGB_8888, false)
            } else decoded

            rendered = PhotoEditStackBitmapRenderer.renderBitmap(
                context = context,
                baseBitmap = baseForRender,
                stack = request.stack,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteCoordinator,
                transcoder = transcoder,
                localAiImageEngine = localAiImageEngineProvider(),
                localAiModelRepository = localAiModelRepositoryProvider()
            )
            if (baseForRender !== decoded && baseForRender !== rendered && !baseForRender.isRecycled) {
                baseForRender.recycle()
            }

            if (transcoder != null) {
                transcoder.encodeBitmapToFile(rendered, outFmt, request.quality.coerceIn(40, 100), outTemp)
            } else {
                val cFmt = when (outFmt) {
                    ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageOutputFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    else -> Bitmap.CompressFormat.JPEG
                }
                FileOutputStream(outTemp).use { out ->
                    if (!rendered.compress(cFmt, request.quality.coerceIn(40, 100), out)) error("Compression failed.")
                }
            }

            if (request.preserveExif) {
                runCatching {
                    ExtendedExifMetadataCodec.applyExtendedMetadata(
                        sourceStreamProvider = { FileInputStream(srcTemp) },
                        targetFile = outTemp,
                        format = enhancerFmt,
                        outputWidth = rendered.width,
                        outputHeight = rendered.height,
                        preserveExif = true,
                        preserveGps = true
                    )
                }
            }

            val stem = request.displayName.substringBeforeLast('.', request.displayName)
            val safeSuffix = fileSuffix.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "edited" }
            val copyName = "${stem}_${safeSuffix}.${outFmt.extension}"
            val thumbPair = encodeThumbWebp(rendered)

            val savedUri: Uri?
            val savedName: String
            val remote = resolved.remoteLocation
            val localFile = resolved.localFile
            when {
                remote != null && (request.saveToRemoteSourceFolder || request.saveMode == PhotoStackSaveMode.REPLACE_ORIGINAL) -> {
                    val targetName = if (request.saveMode == PhotoStackSaveMode.REPLACE_ORIGINAL) request.displayName else copyName
                    val res = UniversalPhotoStreamResolver.saveCroppedBytesToExplorerFs(
                        fs = remote.fileSystem,
                        parentPath = remote.parentPath,
                        targetFileName = targetName,
                        mimeType = outFmt.mimeType,
                        overwrite = request.saveMode == PhotoStackSaveMode.REPLACE_ORIGINAL,
                        outputFile = outTemp,
                        mirroredThumbDbStore = mirroredThumbDbStoreProvider(),
                        serverLabel = remote.serverLabel,
                        encodedThumbWebp = thumbPair?.first,
                        thumbWidth = thumbPair?.second?.first ?: 0,
                        thumbHeight = thumbPair?.second?.second ?: 0
                    )
                    savedName = res.savedName
                    savedUri = null
                }
                localFile != null && request.saveMode == PhotoStackSaveMode.REPLACE_ORIGINAL && localFile.parentFile?.canWrite() == true -> {
                    val part = File(localFile.parentFile, ".${localFile.name}.1337part_${UUID.randomUUID().toString().take(8)}")
                    FileInputStream(outTemp).use { inp -> FileOutputStream(part).use { inp.copyTo(it) } }
                    if (!part.renameTo(localFile)) {
                        FileInputStream(part).use { inp -> FileOutputStream(localFile).use { inp.copyTo(it) } }
                        part.delete()
                    }
                    UniversalPhotoStreamResolver.updateMirroredStoresAfterCrop(
                        mirroredThumbDbStore = mirroredThumbDbStoreProvider(),
                        mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        providerType = ExplorerProviderType.LOCAL_DIRECT,
                        parentPath = localFile.parentFile!!.absolutePath,
                        serverLabel = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        fileName = localFile.name,
                        outputFile = localFile,
                        modifiedMs = localFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                        encodedThumbWebp = thumbPair?.first,
                        thumbWidth = thumbPair?.second?.first ?: 0,
                        thumbHeight = thumbPair?.second?.second ?: 0
                    )
                    savedName = localFile.name
                    savedUri = Uri.fromFile(localFile)
                }
                else -> {
                    val exported = exportDestinationManager.exportFile(
                        sourceFile = outTemp,
                        extension = outFmt.extension,
                        mimeType = outFmt.mimeType,
                        filenameContext = ExportFilenameContext(originalName = stem, tool = safeSuffix),
                        useDirectDisplayName = copyName
                    )
                    savedName = copyName
                    savedUri = exported
                }
            }

            val sidecarSaved = if (request.saveSidecar && request.stack.steps.isNotEmpty()) {
                sidecarStore.saveSidecar(request.sourceUriString, request.displayName, request.stack, mountRegistry, remoteCoordinator)
            } else false

            if (registerInTab2) {
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                        rootLabel = savedName,
                        state = EditConversionJobState.COMPLETED,
                        percent = 100
                    )
                )
            }
            onMediaSaved()
            PhotoStackExportResult.Success(savedName, savedUri, rendered.width, rendered.height, sidecarSaved)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failJob(jobId, registerInTab2, t.message ?: t.javaClass.simpleName)
        } finally {
            if (rendered != null && rendered !== decoded && !rendered.isRecycled) rendered.recycle()
            if (decoded != null && !decoded.isRecycled) decoded.recycle()
            runCatching { srcTemp.delete() }
            runCatching { outTemp.delete() }
        }
    }

    private fun failJob(jobId: String, registered: Boolean, msg: String): PhotoStackExportResult.Failure {
        if (registered) {
            editConversionRegistry.publish(
                editConversionRegistry.get(jobId)?.copy(state = EditConversionJobState.FAILED, errorDetail = msg)
                    ?: EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, "Photo Edit", state = EditConversionJobState.FAILED, errorDetail = msg)
            )
        }
        return PhotoStackExportResult.Failure(msg)
    }

    private fun encodeThumbWebp(bmp: Bitmap): Pair<ByteArray, Pair<Int, Int>>? = runCatching {
        val longest = maxOf(bmp.width, bmp.height).coerceAtLeast(1)
        val scale = if (longest > 256) 256f / longest else 1f
        val tw = (bmp.width * scale).toInt().coerceAtLeast(1)
        val th = (bmp.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (tw == bmp.width && th == bmp.height) bmp else Bitmap.createScaledBitmap(bmp, tw, th, true)
        val baos = ByteArrayOutputStream(8192)
        val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
        else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        scaled.compress(fmt, 82, baos)
        if (scaled !== bmp) scaled.recycle()
        baos.toByteArray() to (tw to th)
    }.getOrNull()
}

/** Batch-applies a portable [PhotoLookRecipe] across multi-selected Gallery or Explorer photos via Tab 2. */
class PhotoStackBatchApplier(
    private val exportManager: PhotoStackExportManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry
) {
    suspend fun applyLookToBatch(
        targets: List<BatchLookTarget>,
        recipe: PhotoLookRecipe,
        saveToRemoteSourceFolder: Boolean = true,
        outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        quality: Int = 95
    ): PhotoStackBatchResult = withContext(Dispatchers.IO) {
        if (targets.isEmpty()) return@withContext PhotoStackBatchResult(0, 0, 0)
        val jobId = "batch_look:${UUID.randomUUID().toString().take(8)}"
        val cancelled = AtomicBoolean(false)
        val paused = AtomicBoolean(false)
        val cleanStack = recipe.stack.stripImageSpecificMasks()
        val lookSlug = recipe.name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "look" }

        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = recipe.name,
                state = EditConversionJobState.RUNNING,
                percent = 0,
                itemsDone = 0,
                itemsTotal = targets.size
            ),
            object : EditConversionJobActions {
                override fun pause() {
                    paused.set(true)
                    editConversionRegistry.get(jobId)?.let {
                        editConversionRegistry.publish(it.copy(state = EditConversionJobState.PAUSED))
                    }
                }
                override fun resume() {
                    paused.set(false)
                    editConversionRegistry.get(jobId)?.let {
                        editConversionRegistry.publish(it.copy(state = EditConversionJobState.RUNNING))
                    }
                }
                override fun cancel() { cancelled.set(true) }
                override fun retry() {}
            }
        )

        var ok = 0; var fail = 0
        for ((idx, target) in targets.withIndex()) {
            while (paused.get() && !cancelled.get()) kotlinx.coroutines.delay(250L)
            if (cancelled.get()) break
            editConversionRegistry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = recipe.name,
                    activePath = target.displayName,
                    state = EditConversionJobState.RUNNING,
                    percent = ((idx * 100) / targets.size).coerceIn(0, 99),
                    itemsDone = idx,
                    itemsTotal = targets.size,
                    failedItems = fail
                )
            )
            val res = exportManager.exportFullResolution(
                request = PhotoStackExportRequest(
                    sourceUriString = target.uriString,
                    displayName = target.displayName,
                    extensionHint = target.extension,
                    mimeTypeHint = target.mimeType,
                    sizeBytesHint = target.sizeBytes,
                    stack = cleanStack,
                    saveMode = PhotoStackSaveMode.SAVE_COPY,
                    outputFormat = outputFormat,
                    quality = quality,
                    saveToRemoteSourceFolder = saveToRemoteSourceFolder,
                    saveSidecar = true
                ),
                fileSuffix = lookSlug,
                registerInTab2 = false
            )
            if (res is PhotoStackExportResult.Success) ok++ else fail++
        }

        val finalState = when {
            cancelled.get() -> EditConversionJobState.CANCELLED
            ok == 0 && fail > 0 -> EditConversionJobState.FAILED
            else -> EditConversionJobState.COMPLETED
        }
        editConversionRegistry.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = recipe.name,
                state = finalState,
                percent = if (finalState == EditConversionJobState.COMPLETED) 100 else ((ok + fail) * 100 / targets.size),
                itemsDone = ok + fail,
                itemsTotal = targets.size,
                failedItems = fail
            )
        )
        PhotoStackBatchResult(targets.size, ok, fail, cancelled.get())
    }
}
