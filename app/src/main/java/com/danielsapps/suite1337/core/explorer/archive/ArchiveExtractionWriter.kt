package com.danielsapps.suite1337.core.explorer.archive

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Stateful, Zip-Slip-guarded single-entry writer used during archive extraction across local
 * and virtual/remote storage mounts.
 */
internal class ArchiveEntryWriter(
    private val archiveName: String,
    private val targetFs: ExplorerFileSystem,
    private val destinationRootPath: String,
    private val conflictPolicy: ArchiveConflictPolicy,
    private val filterNormalized: Set<String>?,
    private val spaceChecker: ArchiveSpaceChecker,
    private val onProgress: (ArchiveProgress) -> Unit
) {
    val createdFilesOnCancel = mutableListOf<String>()
    var cumulativeBytes = 0L
        private set
    var processedEntries = 0
        private set
    private var nextSpaceCheckAtBytes = 1024L * 1024L

    suspend fun writeEntry(
        rawEntryName: String,
        isDirectory: Boolean,
        lastModifiedMs: Long,
        sourceStream: InputStream?,
        totalEntriesHint: Int,
        totalBytesHint: Long
    ) {
        coroutineContext.ensureActive()
        if (processedEntries >= ArchiveManager.MAX_ARCHIVE_ENTRIES) {
            throw IOException("Archive exceeds maximum safe entry count (${ArchiveManager.MAX_ARCHIVE_ENTRIES}).")
        }
        val segments = ArchiveSecurityValidator.sanitizeEntryPath(rawEntryName)
        val normalizedRel = segments.joinToString("/")
        if (!matchesSelectionFilter(normalizedRel, isDirectory, filterNormalized)) return

        if (isDirectory) {
            ensureTargetDirectoryTree(targetFs, destinationRootPath, segments)
            return
        }

        val parentSegments = segments.dropLast(1)
        val targetDirPath = ensureTargetDirectoryTree(targetFs, destinationRootPath, parentSegments)
        val baseFileName = ExplorerPathUtils.validateSingleName(segments.last())

        val finalTargetName = resolveDestinationFileName(
            targetFs = targetFs,
            targetDirPath = targetDirPath,
            desiredName = baseFileName,
            conflictPolicy = conflictPolicy
        ) ?: run {
            processedEntries++
            return
        }

        val destPath = if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val safeFile = ArchiveSecurityValidator.resolveSafeLocalTarget(
                File(ExplorerPathUtils.normalizePath(destinationRootPath)),
                (parentSegments + finalTargetName).joinToString("/")
            )
            ExplorerPathUtils.normalizePath(safeFile.absolutePath)
        } else {
            ArchiveSecurityValidator.resolveSafeTargetPath(
                destinationRootPath,
                (parentSegments + finalTargetName).joinToString("/")
            ).second
        }

        val stream = sourceStream ?: return
        if (targetFs.stat(destPath) == null) createdFilesOnCancel += destPath

        val mime = ExplorerPathUtils.guessMimeType(finalTargetName, isDirectory = false)
        val buffer = ByteArray(ArchiveManager.BUFFER_SIZE)

        if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val dstFile = File(destPath)
            dstFile.parentFile?.mkdirs()
            val tempSibling = File(dstFile.parentFile, ".ext_${UUID.randomUUID().toString().take(8)}_$finalTargetName")
            try {
                FileOutputStream(tempSibling).use { output ->
                    copyWithGuards(stream, output, buffer, normalizedRel, totalEntriesHint, totalBytesHint)
                    output.flush()
                    runCatching { output.fd.sync() }
                }
                if (lastModifiedMs > 0L) tempSibling.setLastModified(lastModifiedMs)
                Files.move(tempSibling.toPath(), dstFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (t: Throwable) {
                runCatching { tempSibling.delete() }
                throw t
            }
        } else {
            targetFs.openOutputStream(destPath, mimeType = mime, append = false).use { output ->
                copyWithGuards(stream, output, buffer, normalizedRel, totalEntriesHint, totalBytesHint)
                output.flush()
            }
        }
        processedEntries++
    }

    private suspend fun copyWithGuards(
        stream: InputStream,
        output: java.io.OutputStream,
        buffer: ByteArray,
        normalizedRel: String,
        totalEntriesHint: Int,
        totalBytesHint: Long
    ) {
        while (true) {
            coroutineContext.ensureActive()
            val read = stream.read(buffer)
            if (read < 0) break
            if (read <= 0) continue
            cumulativeBytes += read
            if (cumulativeBytes > ArchiveManager.MAX_EXTRACTION_TOTAL_BYTES) {
                throw IOException("Extraction aborted: total size exceeds safe limit.")
            }
            output.write(buffer, 0, read)
            if (cumulativeBytes >= nextSpaceCheckAtBytes) {
                spaceChecker.ensureSufficientSpace(targetFs, destinationRootPath, ArchiveManager.BUFFER_SIZE.toLong() * 8)
                nextSpaceCheckAtBytes = cumulativeBytes + 1024L * 1024L
            }
            onProgress(
                ArchiveProgress(
                    operationTitle = "Extracting $archiveName",
                    currentEntryName = normalizedRel,
                    processedEntries = processedEntries,
                    totalEntries = totalEntriesHint,
                    bytesProcessed = cumulativeBytes,
                    totalBytesEstimated = totalBytesHint
                )
            )
        }
    }
}
