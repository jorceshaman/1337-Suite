package com.danielsapps.suite1337.core.camera.pro

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Atomic export bridge for Pro RAW Camera captures and System Pro Camera auto-ingested shots.
 * Delegates default `DCIM/1337 Suite` writes to [ExportDestinationManager] (`IS_PENDING = 1 -> 0`)
 * and uses atomic `.1337part` -> rename commits for custom SAF trees, unlocked `.nomedia` folders,
 * and `FolderSyncEngine`-paired local directories.
 */
class ProCameraExportHelper(
    private val context: Context,
    private val exportDestinationManager: ExportDestinationManager
) {
    suspend fun saveAtomically(
        sourceFile: File,
        stem: String,
        extension: String,
        mimeType: String,
        target: ProSaveTarget,
        dateTakenMs: Long = System.currentTimeMillis()
    ): Pair<Uri, String> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            throw IOException("Capture scratch file missing or empty.")
        }
        val cleanExt = extension.trimStart('.').lowercase()
        when (target.kind) {
            ProSaveDestinationKind.DEFAULT_DCIM_SUITE -> {
                val uri = exportDestinationManager.exportFile(
                    sourceFile = sourceFile,
                    extension = cleanExt,
                    mimeType = mimeType,
                    filenameContext = ExportFilenameContext(
                        originalName = "$stem.$cleanExt",
                        tool = "procam",
                        nowMs = dateTakenMs
                    ),
                    explicitRelativePath = ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH,
                    dateTakenMs = dateTakenMs,
                    useDirectDisplayName = "$stem.$cleanExt",
                    notifyCompletionHooks = true
                )
                uri to "$stem.$cleanExt"
            }

            ProSaveDestinationKind.CUSTOM_SAF_TREE -> {
                val treeUriStr = target.explicitTreeUri
                    ?: return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                val treeUri = runCatching { Uri.parse(treeUriStr) }.getOrNull()
                    ?: return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                val rootDoc = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
                if (rootDoc == null || !rootDoc.exists() || !rootDoc.canWrite()) {
                    return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                }
                val existingNames = runCatching { rootDoc.listFiles().mapNotNull { it.name }.toSet() }
                    .getOrDefault(emptySet())
                val finalName = ExportDestinationManager.resolveCollision(
                    baseStem = stem,
                    extension = cleanExt,
                    collisionRule = ExportCollisionRule.AUTO_INCREMENT,
                    existingNames = existingNames,
                    nowMs = dateTakenMs
                )
                val created = rootDoc.createFile(mimeType, finalName)
                    ?: throw IOException("Failed to create SAF document for $finalName")
                try {
                    exportDestinationManager.exportFile(
                        sourceFile = sourceFile,
                        extension = cleanExt,
                        mimeType = mimeType,
                        filenameContext = ExportFilenameContext(originalName = finalName, tool = "procam", nowMs = dateTakenMs),
                        explicitTargetUri = created.uri,
                        notifyCompletionHooks = true
                    )
                    created.uri to finalName
                } catch (t: Throwable) {
                    runCatching { created.delete() }
                    throw t
                }
            }

            ProSaveDestinationKind.UNLOCKED_NOMEDIA_DIR,
            ProSaveDestinationKind.FOLDER_SYNC_PAIRED_DIR -> {
                val dirPath = target.absoluteDirPath
                if (dirPath.isNullOrBlank()) {
                    return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                }
                val dir = File(dirPath)
                if (!dir.exists() && !dir.mkdirs()) {
                    return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                }
                if (!dir.canWrite()) {
                    return@withContext saveToDefault(sourceFile, stem, cleanExt, mimeType, dateTakenMs)
                }
                val existing = dir.list()?.toSet().orEmpty()
                val finalName = ExportDestinationManager.resolveCollision(
                    baseStem = stem,
                    extension = cleanExt,
                    collisionRule = ExportCollisionRule.AUTO_INCREMENT,
                    existingNames = existing,
                    nowMs = dateTakenMs
                )
                val partFile = File(dir, ".$finalName.1337part")
                val destFile = File(dir, finalName)
                val isHiddenOrNomedia = target.kind == ProSaveDestinationKind.UNLOCKED_NOMEDIA_DIR ||
                    dirPath.contains(".nomedia", ignoreCase = true) ||
                    File(dir, ".nomedia").exists()
                try {
                    exportDestinationManager.exportFile(
                        sourceFile = sourceFile,
                        extension = cleanExt,
                        mimeType = mimeType,
                        filenameContext = ExportFilenameContext(originalName = finalName, tool = "procam", nowMs = dateTakenMs),
                        explicitTargetUri = Uri.fromFile(partFile),
                        notifyCompletionHooks = false
                    )
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                        partFile.delete()
                    }
                    if (!isHiddenOrNomedia) {
                        runCatching {
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(destFile.absolutePath),
                                arrayOf(mimeType),
                                null
                            )
                        }
                    }
                    Uri.fromFile(destFile) to finalName
                } catch (t: Throwable) {
                    runCatching { partFile.delete() }
                    throw t
                }
            }
        }
    }

    private suspend fun saveToDefault(
        sourceFile: File,
        stem: String,
        cleanExt: String,
        mimeType: String,
        dateTakenMs: Long
    ): Pair<Uri, String> {
        val uri = exportDestinationManager.exportFile(
            sourceFile = sourceFile,
            extension = cleanExt,
            mimeType = mimeType,
            filenameContext = ExportFilenameContext(
                originalName = "$stem.$cleanExt",
                tool = "procam",
                nowMs = dateTakenMs
            ),
            explicitRelativePath = ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH,
            dateTakenMs = dateTakenMs,
            useDirectDisplayName = "$stem.$cleanExt",
            notifyCompletionHooks = true
        )
        return uri to "$stem.$cleanExt"
    }
}
