package com.danielsapps.suite1337.core.explorer.archive

import android.content.Context
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.PasswordRequiredException
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Enumeration
import java.util.Locale
import java.util.NoSuchElementException
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Process-scoped in-memory store for archive passwords so passwords are NEVER persisted
 * in plaintext inside DataStore, Room, or WorkManager input data.
 */
class ArchiveSessionPasswordStore {
    private val store = HashMap<String, CharArray>()
    // Guards every read/write: wiping a password while another thread is copying it would otherwise hand
    // that thread a half-zeroed array and surface as a bogus "wrong password" error.
    private val lock = Any()

    fun putPassword(key: String, password: CharArray) {
        val copy = password.copyOf()
        synchronized(lock) { store.put(key, copy) }?.fill('\u0000')
    }

    fun getPassword(key: String?): CharArray? {
        if (key.isNullOrBlank()) return null
        return synchronized(lock) { store[key]?.copyOf() }
    }

    fun hasPassword(key: String?): Boolean = !key.isNullOrBlank() && synchronized(lock) { store.containsKey(key) }

    fun removePassword(key: String) {
        synchronized(lock) { store.remove(key)?.fill('\u0000') }
    }

    fun clear() {
        synchronized(lock) {
            store.values.forEach { it.fill('\u0000') }
            store.clear()
        }
    }

    companion object {
        fun archiveKey(mountId: String, archivePath: String): String =
            "$mountId::${ExplorerPathUtils.normalizePath(archivePath)}"

        fun ephemeralJobKey(): String = "job_pwd_${UUID.randomUUID()}"
    }
}

/**
 * Streaming, Zip-Slip-safe archive listing, inline reading, extraction, and creation engine
 * across ZIP, 7z (AES-256 + split volumes), TAR (+GZ/BZ2/XZ/ZST), GZ/BZ2/XZ/ZSTD,
 * ISO/CAB, and RAR4/RAR5/CBR (routed exclusively through BSD `libarchive`).
 */
class ArchiveManager(
    context: Context?,
    internal val mountRegistry: MountRegistry,
    internal val spaceChecker: ArchiveSpaceChecker = ArchiveSpaceChecker(),
    val passwordStore: ArchiveSessionPasswordStore = ArchiveSessionPasswordStore(),
    explicitStagingRoot: File? = null
) {

    internal val stagingRootDir: File by lazy {
        val base = explicitStagingRoot
            ?: context?.let { File(it.cacheDir, "explorer_staging") }
            ?: File(System.getProperty("java.io.tmpdir") ?: ".", "suite1337_explorer_staging")
        base.apply { mkdirs() }
    }

    private val _archiveEvents = MutableSharedFlow<ArchiveCompletionEvent>(extraBufferCapacity = 16)
    val archiveEvents: SharedFlow<ArchiveCompletionEvent> = _archiveEvents.asSharedFlow()

    fun notifyJobCompleted(event: ArchiveCompletionEvent) {
        _archiveEvents.tryEmit(event)
    }

    suspend fun listEntries(
        mountId: String,
        archivePath: String,
        archiveName: String,
        passwordSessionKey: String? = null
    ): List<ArchiveEntryInfo> = withContext(Dispatchers.IO) {
        val format = resolveFormatOrThrow(archiveName)
        val pwd = passwordStore.getPassword(passwordSessionKey)
            ?: passwordStore.getPassword(ArchiveSessionPasswordStore.archiveKey(mountId, archivePath))
        try {
            val resolved = resolveArchiveVolumes(mountId, archivePath, archiveName, format)
            when (format) {
                ArchiveFormat.ZIP -> listZipEntries(resolved, pwd)
                ArchiveFormat.SEVEN_Z -> listSevenZEntries(resolved, pwd)
                ArchiveFormat.RAR -> listRarEntries(resolved, pwd)
                ArchiveFormat.ISO,
                ArchiveFormat.CAB -> listNativeContainerEntries(resolved, format, pwd)
                ArchiveFormat.TAR,
                ArchiveFormat.TAR_GZ,
                ArchiveFormat.TAR_BZ2,
                ArchiveFormat.TAR_XZ,
                ArchiveFormat.TAR_ZST -> listTarEntries(resolved, format)
                ArchiveFormat.GZ,
                ArchiveFormat.BZ2,
                ArchiveFormat.XZ,
                ArchiveFormat.ZSTD -> listOf(
                    ArchiveEntryInfo(
                        entryPath = ArchiveFormatDetector.singleStreamInnerFileName(archiveName),
                        name = ArchiveFormatDetector.singleStreamInnerFileName(archiveName),
                        isDirectory = false,
                        uncompressedSizeBytes = -1L,
                        compressedSizeBytes = resolved.primarySizeBytes,
                        lastModifiedMs = resolved.primaryLastModifiedMs,
                        isEncrypted = false
                    )
                )
            }
        } finally {
            pwd?.fill('\u0000')
            if (passwordSessionKey?.startsWith("job_pwd_") == true) {
                passwordStore.removePassword(passwordSessionKey)
            }
        }
    }

    suspend fun openEntryInputStream(
        mountId: String,
        archivePath: String,
        archiveName: String,
        entryPath: String,
        passwordSessionKey: String? = null
    ): InputStream = withContext(Dispatchers.IO) {
        val cleanEntry = ArchiveSecurityValidator.sanitizeEntryPath(entryPath).joinToString("/")
        val format = resolveFormatOrThrow(archiveName)
        val pwd = passwordStore.getPassword(passwordSessionKey)
            ?: passwordStore.getPassword(ArchiveSessionPasswordStore.archiveKey(mountId, archivePath))
        val resolved = resolveArchiveVolumes(mountId, archivePath, archiveName, format)

        try {
            val stream = when (format) {
                ArchiveFormat.ZIP -> openZipEntryStream(resolved, cleanEntry, pwd)
                ArchiveFormat.SEVEN_Z -> openSevenZEntryStream(resolved, cleanEntry, pwd)
                ArchiveFormat.RAR -> openRarEntryStream(resolved, cleanEntry, pwd)
                ArchiveFormat.ISO,
                ArchiveFormat.CAB -> openNativeContainerEntryStream(resolved, format, cleanEntry, pwd)
                ArchiveFormat.TAR,
                ArchiveFormat.TAR_GZ,
                ArchiveFormat.TAR_BZ2,
                ArchiveFormat.TAR_XZ,
                ArchiveFormat.TAR_ZST -> openTarEntryStream(resolved, format, cleanEntry)
                ArchiveFormat.GZ,
                ArchiveFormat.BZ2,
                ArchiveFormat.XZ,
                ArchiveFormat.ZSTD -> {
                    val expectedInner = ArchiveFormatDetector.singleStreamInnerFileName(archiveName)
                    if (cleanEntry != expectedInner) {
                        throw IOException("Entry not found in compressed stream: $cleanEntry")
                    }
                    openDecompressorStream(openVolumeSequenceStream(resolved), format)
                }
            }
            if (pwd == null) {
                stream
            } else {
                object : FilterInputStream(stream) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            pwd.fill('\u0000')
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            pwd?.fill('\u0000')
            throw t
        }
    }

    suspend fun extractArchive(
        request: ArchiveExtractRequest,
        onProgress: (ArchiveProgress) -> Unit = {}
    ): ArchiveOperationResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val format = resolveFormatOrThrow(request.archiveName)
        val targetFs = mountRegistry.getFileSystem(request.targetMountId)
            ?: throw IOException("Target storage mount is unavailable: ${request.targetMountId}")
        val pwd = passwordStore.getPassword(request.passwordSessionKey)
            ?: passwordStore.getPassword(
                ArchiveSessionPasswordStore.archiveKey(request.archiveMountId, request.archivePath)
            )

        val resolvedVolumes = resolveArchiveVolumes(
            mountId = request.archiveMountId,
            archivePath = request.archivePath,
            archiveName = request.archiveName,
            format = format
        )

        val filterNormalized = request.entryPaths
            ?.mapNotNull { ArchiveSecurityValidator.sanitizeEntryPathOrNull(it) }
            ?.toSet()

        val rootFolderName = if (request.extractIntoSubfolder) {
            ExplorerPathUtils.validateSingleName(
                ArchiveFormatDetector.stripArchiveExtension(request.archiveName).ifBlank { "Extracted" }
            )
        } else {
            null
        }

        val destinationRootPath = if (rootFolderName != null) {
            val candidate = ExplorerPathUtils.joinPath(request.targetParentPath, rootFolderName)
            val existing = targetFs.stat(candidate)
            when {
                existing == null -> targetFs.createDirectory(request.targetParentPath, rootFolderName).path
                existing.isDirectory -> existing.path
                request.conflictPolicy == ArchiveConflictPolicy.KEEP_BOTH -> {
                    val unique = ExplorerTransferQueueManager.resolveUniqueSiblingName(
                        fs = targetFs,
                        parentPath = request.targetParentPath,
                        originalName = rootFolderName,
                        isDirectory = true
                    )
                    targetFs.createDirectory(request.targetParentPath, unique).path
                }
                else -> throw IOException("Destination file '$rootFolderName' blocks extraction folder.")
            }
        } else {
            ExplorerPathUtils.normalizePath(request.targetParentPath)
        }

        val writer = ArchiveEntryWriter(
            archiveName = request.archiveName,
            targetFs = targetFs,
            destinationRootPath = destinationRootPath,
            conflictPolicy = request.conflictPolicy,
            filterNormalized = filterNormalized,
            spaceChecker = spaceChecker,
            onProgress = onProgress
        )

        try {
            val estimatedRequired = estimateExtractionBytes(
                resolved = resolvedVolumes,
                format = format,
                filterPaths = filterNormalized,
                password = pwd
            )
            spaceChecker.ensureSufficientSpace(targetFs, destinationRootPath, estimatedRequired)

            val totalEstimatedEntries = when {
                !filterNormalized.isNullOrEmpty() -> filterNormalized.size
                else -> 1
            }

            when (format) {
                ArchiveFormat.ZIP -> {
                    openZip4jFile(resolvedVolumes, pwd).use { zipHandle ->
                        val zipFile = zipHandle.zipFile
                        val headers = try {
                            zipFile.fileHeaders
                        } catch (ze: ZipException) {
                            throw mapZipException(ze)
                        }
                        if (headers.size > MAX_ARCHIVE_ENTRIES) {
                            throw IOException("ZIP archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
                        }
                        headers.forEach { header ->
                            ArchiveSecurityValidator.sanitizeEntryPath(header.fileName)
                        }
                        val totalBytes = headers.sumOf { it.uncompressedSize.coerceAtLeast(0L) }
                        if (totalBytes > MAX_EXTRACTION_TOTAL_BYTES) {
                            throw IOException("ZIP archive uncompressed size exceeds safe limit.")
                        }
                        val totalEntries = headers.size.coerceAtLeast(1)
                        for (header in headers) {
                            coroutineContext.ensureActive()
                            if (isZipSymbolicLink(header.externalFileAttributes)) {
                                throw ZipSlipSecurityException("Refusing symbolic link entry in ZIP: ${header.fileName}")
                            }
                            if (header.isDirectory) {
                                writer.writeEntry(header.fileName, true, header.lastModifiedTimeEpoch, null, totalEntries, totalBytes)
                            } else {
                                if (header.isEncrypted && (pwd == null || pwd.isEmpty())) {
                                    throw ArchivePasswordRequiredException("Password required to extract ${header.fileName}")
                                }
                                try {
                                    zipFile.getInputStream(header).use { entryStream ->
                                        writer.writeEntry(header.fileName, false, header.lastModifiedTimeEpoch, entryStream, totalEntries, totalBytes)
                                    }
                                } catch (ze: ZipException) {
                                    throw mapZipException(ze)
                                }
                            }
                        }
                    }
                }

                ArchiveFormat.SEVEN_Z -> {
                    var extractedByNative = false
                    if (SevenZipNativeBridge.isAvailable()) {
                        val localHandle = ensureLocalFilesForNative(resolvedVolumes)
                        try {
                            SevenZipNativeEngine.extractAll(
                                orderedFiles = localHandle.files,
                                format = ArchiveFormat.SEVEN_Z,
                                password = pwd
                            ) { rawName, isDir, modMs, stream, totalEntries, totalBytes ->
                                runBlocking {
                                    writer.writeEntry(rawName, isDir, modMs, stream, totalEntries, totalBytes)
                                }
                            }
                            extractedByNative = true
                        } catch (auth: ArchivePasswordRequiredException) {
                            throw auth
                        } catch (sec: ZipSlipSecurityException) {
                            throw sec
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Fall back to Commons Compress below
                        } finally {
                            runCatching { localHandle.stagedDirToDelete?.deleteRecursively() }
                        }
                    }
                    if (!extractedByNative) {
                        openSevenZFile(resolvedVolumes, pwd).use { sevenZ ->
                            val allHeaders = sevenZ.entries.toList()
                            if (allHeaders.size > MAX_ARCHIVE_ENTRIES) {
                                throw IOException("7z archive exceeds maximum safe entry count ($MAX_ARCHIVE_ENTRIES).")
                            }
                            allHeaders.forEach { entry ->
                                ArchiveSecurityValidator.sanitizeEntryPath(entry.name)
                            }
                            val totalBytes = allHeaders.sumOf { it.size.coerceAtLeast(0L) }
                            if (totalBytes > MAX_EXTRACTION_TOTAL_BYTES) {
                                throw IOException("7z archive uncompressed size exceeds safe limit.")
                            }
                            val totalEntries = allHeaders.size.coerceAtLeast(1)
                            while (true) {
                                coroutineContext.ensureActive()
                                val entry = try {
                                    sevenZ.nextEntry
                                } catch (e: PasswordRequiredException) {
                                    throw ArchivePasswordRequiredException(
                                        e.message ?: "Password required for encrypted 7z archive.",
                                        wrongPassword = pwd != null && pwd.isNotEmpty()
                                    )
                                } catch (io: IOException) {
                                    throw mapSevenZException(io, pwd)
                                } ?: break

                                val modMs = runCatching { entry.lastModifiedDate?.time ?: 0L }.getOrDefault(0L)
                                if (entry.isDirectory) {
                                    writer.writeEntry(entry.name, true, modMs, null, totalEntries, totalBytes)
                                } else {
                                    if (isSevenZEntryEncrypted(entry) && (pwd == null || pwd.isEmpty())) {
                                        throw ArchivePasswordRequiredException("Password required to extract ${entry.name}")
                                    }
                                    try {
                                        val entryWrapper = SevenZCurrentEntryInputStream(sevenZ, hasNonEmptyPassword = pwd != null && pwd.isNotEmpty())
                                        writer.writeEntry(entry.name, false, modMs, entryWrapper, totalEntries, totalBytes)
                                    } catch (e: PasswordRequiredException) {
                                        throw ArchivePasswordRequiredException(
                                            e.message ?: "Incorrect 7z password.",
                                            wrongPassword = pwd != null && pwd.isNotEmpty()
                                        )
                                    } catch (io: IOException) {
                                        throw mapSevenZException(io, pwd)
                                    }
                                }
                            }
                        }
                    }
                }

                ArchiveFormat.RAR -> {
                    extractRarViaLibarchive(
                        resolvedVolumes = resolvedVolumes,
                        pwd = pwd,
                        onEntry = { rawName, isDir, modMs, stream, totalEntries, totalBytes ->
                            writer.writeEntry(rawName, isDir, modMs, stream, totalEntries, totalBytes)
                        }
                    )
                }

                ArchiveFormat.ISO,
                ArchiveFormat.CAB -> {
                    extractNativeContainer(
                        resolvedVolumes = resolvedVolumes,
                        format = format,
                        pwd = pwd,
                        onEntry = { rawName, isDir, modMs, stream, totalEntries, totalBytes ->
                            writer.writeEntry(rawName, isDir, modMs, stream, totalEntries, totalBytes)
                        }
                    )
                }

                ArchiveFormat.TAR,
                ArchiveFormat.TAR_GZ,
                ArchiveFormat.TAR_BZ2,
                ArchiveFormat.TAR_XZ,
                ArchiveFormat.TAR_ZST -> {
                    openTarInputStream(resolvedVolumes, format).use { tarIn ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val entry = tarIn.nextEntry ?: break
                            if (entry.isSymbolicLink || entry.isLink) {
                                ArchiveSecurityValidator.sanitizeEntryPath(entry.name)
                                continue
                            }
                            writer.writeEntry(
                                rawEntryName = entry.name,
                                isDirectory = entry.isDirectory,
                                lastModifiedMs = entry.lastModifiedDate?.time ?: 0L,
                                sourceStream = if (entry.isDirectory) null else tarIn,
                                totalEntriesHint = totalEstimatedEntries,
                                totalBytesHint = estimatedRequired
                            )
                        }
                    }
                }

                ArchiveFormat.GZ,
                ArchiveFormat.BZ2,
                ArchiveFormat.XZ,
                ArchiveFormat.ZSTD -> {
                    val innerName = ArchiveFormatDetector.singleStreamInnerFileName(request.archiveName)
                    openDecompressorStream(openVolumeSequenceStream(resolvedVolumes), format).use { stream ->
                        writer.writeEntry(
                            rawEntryName = innerName,
                            isDirectory = false,
                            lastModifiedMs = resolvedVolumes.primaryLastModifiedMs,
                            sourceStream = stream,
                            totalEntriesHint = 1,
                            totalBytesHint = estimatedRequired
                        )
                    }
                }
            }

            val destNode = targetFs.stat(destinationRootPath)
            ArchiveOperationResult(
                primaryOutputMountId = request.targetMountId,
                primaryOutputPath = destinationRootPath,
                outputUriString = destNode?.uriString ?: destinationRootPath,
                createdPaths = writer.createdFilesOnCancel.toList(),
                processedEntryCount = writer.processedEntries,
                totalBytesProcessed = writer.cumulativeBytes
            )
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                writer.createdFilesOnCancel.asReversed().forEach { path ->
                    runCatching { targetFs.delete(path, recursive = false) }
                }
                if (rootFolderName != null && writer.createdFilesOnCancel.isNotEmpty()) {
                    runCatching {
                        val children = targetFs.listDirectory(destinationRootPath, includeHidden = true)
                        if (children.isEmpty()) {
                            targetFs.delete(destinationRootPath, recursive = false)
                        }
                    }
                }
            }
            throw t
        } finally {
            pwd?.fill('\u0000')
            if (request.passwordSessionKey?.startsWith("job_pwd_") == true) {
                passwordStore.removePassword(request.passwordSessionKey)
            }
        }
    }

    suspend fun extractArchiveWithPassword(
        request: ArchiveExtractRequest,
        password: CharArray,
        onProgress: (ArchiveProgress) -> Unit = {}
    ): ArchiveOperationResult {
        val ephemeralKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        return try {
            passwordStore.putPassword(ephemeralKey, password)
            extractArchive(request.copy(passwordSessionKey = ephemeralKey), onProgress)
        } finally {
            password.fill('\u0000')
            passwordStore.removePassword(ephemeralKey)
        }
    }

    suspend fun createArchive(
        request: ArchiveCreateRequest,
        onProgress: (ArchiveProgress) -> Unit = {}
    ): ArchiveOperationResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        require(request.sources.isNotEmpty()) { "Select at least one file or folder to compress." }
        require(request.format.canCreate) { "${request.format.label} creation is not supported (read/extract only)." }
        val cleanArchiveName = ExplorerPathUtils.validateSingleName(request.archiveFileName)
        val targetFs = mountRegistry.getFileSystem(request.targetMountId)
            ?: throw IOException("Target storage mount is unavailable: ${request.targetMountId}")
        val pwd = passwordStore.getPassword(request.passwordSessionKey)

        val flattenedItems = collectSourceItems(request.sources)
        if (flattenedItems.isEmpty()) {
            throw IOException("Selected sources contain no readable items.")
        }

        if (!request.format.isContainer) {
            val fileItems = flattenedItems.filter { !it.isDirectory }
            if (flattenedItems.size != 1 || fileItems.size != 1) {
                throw IllegalArgumentException(
                    "${request.format.label} compresses a single file only. Choose ZIP, 7z, or TAR.* for folders or multiple files."
                )
            }
        }

        val totalSourceBytes = flattenedItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        spaceChecker.ensureSufficientSpace(targetFs, request.targetParentPath, totalSourceBytes)

        val workTempDir = File(stagingRootDir, "create_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        val splitSize = request.splitVolumeSizeBytes?.takeIf { it > 0L }

        try {
            val producedStageFiles: List<File> = when (request.format) {
                ArchiveFormat.ZIP -> createZipArchive(
                    workTempDir, cleanArchiveName, flattenedItems, request.compressionLevel, pwd, splitSize, totalSourceBytes, onProgress
                )
                ArchiveFormat.SEVEN_Z -> createSevenZArchive(
                    workTempDir, cleanArchiveName, flattenedItems, request.compressionLevel, pwd, splitSize, totalSourceBytes, onProgress
                )
                ArchiveFormat.TAR,
                ArchiveFormat.TAR_GZ,
                ArchiveFormat.TAR_BZ2,
                ArchiveFormat.TAR_XZ,
                ArchiveFormat.TAR_ZST -> createTarArchive(
                    workTempDir, cleanArchiveName, request.format, flattenedItems, request.compressionLevel, totalSourceBytes, onProgress
                )
                ArchiveFormat.GZ,
                ArchiveFormat.BZ2,
                ArchiveFormat.XZ,
                ArchiveFormat.ZSTD -> createSingleCompressorArchive(
                    workTempDir, cleanArchiveName, request.format, flattenedItems.first(), request.compressionLevel, onProgress
                )
                ArchiveFormat.RAR,
                ArchiveFormat.ISO,
                ArchiveFormat.CAB -> throw UnsupportedOperationException("${request.format.label} creation is not supported.")
            }

            val committedPaths = mutableListOf<String>()
            val committedUris = mutableListOf<String>()
            try {
                for (stagedFile in producedStageFiles) {
                    coroutineContext.ensureActive()
                    val destName = ExplorerPathUtils.validateSingleName(stagedFile.name)
                    val destPath = ExplorerPathUtils.joinPath(request.targetParentPath, destName)

                    if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        val destFile = File(ExplorerPathUtils.normalizePath(destPath))
                        destFile.parentFile?.mkdirs()
                        val tempSibling = File(destFile.parentFile, ".arc_${UUID.randomUUID().toString().take(8)}_$destName")
                        try {
                            stagedFile.inputStream().use { input ->
                                FileOutputStream(tempSibling).use { output ->
                                    input.copyTo(output, BUFFER_SIZE)
                                    output.flush()
                                    runCatching { output.fd.sync() }
                                }
                            }
                            Files.move(
                                tempSibling.toPath(),
                                destFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )
                        } catch (t: Throwable) {
                            runCatching { tempSibling.delete() }
                            throw t
                        }
                        val node = targetFs.stat(ExplorerPathUtils.normalizePath(destFile.absolutePath))
                        committedPaths += (node?.path ?: ExplorerPathUtils.normalizePath(destFile.absolutePath))
                        committedUris += (node?.uriString ?: destFile.toURI().toString())
                    } else {
                        val tempName = ".arc_${UUID.randomUUID().toString().take(8)}_$destName"
                        val tempPath = ExplorerPathUtils.joinPath(request.targetParentPath, tempName)
                        var tempCommitted = false
                        try {
                            targetFs.openOutputStream(
                                path = tempPath,
                                mimeType = request.format.mimeType,
                                append = false
                            ).use { output ->
                                stagedFile.inputStream().use { input ->
                                    input.copyTo(output, BUFFER_SIZE)
                                }
                                output.flush()
                            }
                            commitNonLocalTempArchive(targetFs, tempPath, destPath, destName, request.targetParentPath)
                            tempCommitted = true
                        } finally {
                            if (!tempCommitted) {
                                withContext(NonCancellable) {
                                    runCatching { targetFs.delete(tempPath, recursive = false) }
                                }
                            }
                        }
                        val node = targetFs.stat(destPath)
                        committedPaths += (node?.path ?: destPath)
                        committedUris += (node?.uriString ?: destPath)
                    }
                }
            } catch (t: Throwable) {
                withContext(NonCancellable) {
                    committedPaths.forEach { runCatching { targetFs.delete(it, recursive = false) } }
                }
                throw t
            }

            val primaryIdx = if (request.format == ArchiveFormat.ZIP && committedPaths.size > 1) {
                committedPaths.indexOfFirst { it.lowercase(Locale.US).endsWith(".zip") }.takeIf { it >= 0 } ?: 0
            } else {
                0
            }

            ArchiveOperationResult(
                primaryOutputMountId = request.targetMountId,
                primaryOutputPath = committedPaths[primaryIdx],
                outputUriString = committedUris[primaryIdx],
                createdPaths = committedPaths,
                processedEntryCount = flattenedItems.size,
                totalBytesProcessed = totalSourceBytes
            )
        } finally {
            pwd?.fill('\u0000')
            if (request.passwordSessionKey?.startsWith("job_pwd_") == true) {
                passwordStore.removePassword(request.passwordSessionKey)
            }
            runCatching { workTempDir.deleteRecursively() }
        }
    }

    suspend fun createArchiveWithPassword(
        request: ArchiveCreateRequest,
        password: CharArray,
        onProgress: (ArchiveProgress) -> Unit = {}
    ): ArchiveOperationResult {
        val ephemeralKey = ArchiveSessionPasswordStore.ephemeralJobKey()
        return try {
            passwordStore.putPassword(ephemeralKey, password)
            createArchive(request.copy(passwordSessionKey = ephemeralKey), onProgress)
        } finally {
            password.fill('\u0000')
            passwordStore.removePassword(ephemeralKey)
        }
    }

    internal class LazyVolumeStreamEnumeration(
        private val count: Int,
        private val openVolume: (Int) -> InputStream
    ) : Enumeration<InputStream> {
        private var index = 0

        override fun hasMoreElements(): Boolean = index < count

        override fun nextElement(): InputStream {
            if (!hasMoreElements()) throw NoSuchElementException("No more archive volumes.")
            val raw = openVolume(index++)
            return try {
                BufferedInputStream(raw, BUFFER_SIZE)
            } catch (t: Throwable) {
                runCatching { raw.close() }
                throw t
            }
        }
    }

    companion object {
        internal const val BUFFER_SIZE = 64 * 1024
        internal const val MAX_ARCHIVE_ENTRIES = 100_000
        internal const val MAX_EXTRACTION_TOTAL_BYTES = 16L * 1024L * 1024L * 1024L
        internal const val MAX_REMOTE_ZIP_STAGE_BYTES = 512L * 1024L * 1024L

        internal fun isZipSymbolicLink(externalAttributes: ByteArray?): Boolean {
            if (externalAttributes == null || externalAttributes.size < 4) return false
            val unixMode = ((externalAttributes[3].toInt() and 0xFF) shl 8) or (externalAttributes[2].toInt() and 0xFF)
            return (unixMode and 0xF000) == 0xA000
        }
    }
}
