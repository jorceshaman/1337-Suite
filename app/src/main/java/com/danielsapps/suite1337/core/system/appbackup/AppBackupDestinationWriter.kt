package com.danielsapps.suite1337.core.system.appbackup

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class BackupWriteResult(
    val remotePath: String,
    val folderPath: String,
    val fileName: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val prunedCount: Int
)

/**
 * Writes verified APK/APKS/XAPK backup archives and optional data sidecars to **any**
 * [ExplorerFileSystem] mount (Local, SD/OTG SAF, SMB `KESTREL04`, Nextcloud, WebDAV, SFTP, Cloud,
 * or Cryptomator), updates co-located `hashes.1337hash` via [MirroredHashListStore], maintains
 * `.1337apk_catalog.json`, and enforces per-app version retention pruning strictly after the
 * new archive passes verification.
 */
class AppBackupDestinationWriter(
    private val mountRegistry: MountRegistry,
    private val hashListStoreProvider: () -> MirroredHashListStore?
) {
    private val catalogMutex = Mutex()

    fun resolveTargetFileSystem(mountId: String, folderPath: String): ExplorerFileSystem {
        mountRegistry.getFileSystem(mountId)?.let { return it }
        if (mountId == AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID || mountId.isBlank()) {
            val dir = File(folderPath.ifBlank { AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH })
            if (!dir.exists()) dir.mkdirs()
            return LocalDirectFileSystem(
                mountId = AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID,
                displayName = "Internal Storage",
                rootDir = dir.parentFile ?: dir
            )
        }
        throw IOException("Backup destination mount unavailable: $mountId")
    }

    suspend fun ensureDirectoryPath(fs: ExplorerFileSystem, targetPath: String): String = withContext(Dispatchers.IO) {
        val norm = ExplorerPathUtils.normalizePath(targetPath)
        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val dir = File(norm)
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("Cannot create backup folder: $norm")
            }
            return@withContext norm
        }
        if (fs.stat(norm)?.isDirectory == true) return@withContext norm
        val rootNorm = ExplorerPathUtils.normalizePath(fs.rootPath).trimEnd('/')
        val relative = norm.removePrefix(rootNorm).trim('/')
        if (relative.isEmpty()) return@withContext norm
        var cursor = rootNorm.ifEmpty { "/" }
        for (seg in relative.split('/').filter { it.isNotBlank() }) {
            val next = ExplorerPathUtils.joinPath(cursor, seg)
            if (fs.stat(next)?.isDirectory != true) {
                fs.createDirectory(cursor, seg)
            }
            cursor = next
        }
        cursor
    }

    suspend fun commitPackagedBackup(
        options: AppBackupOptions,
        meta: ApkBackupSidecarMetadata,
        stagedArchiveFile: File,
        hashResult: TwoTierSha256Result,
        extDataSidecarFile: File? = null,
        rootDataSidecarFile: File? = null
    ): BackupWriteResult = withContext(Dispatchers.IO) {
        val fs = resolveTargetFileSystem(options.targetMountId, options.targetFolderPath)
        val rootFolder = ensureDirectoryPath(fs, options.targetFolderPath)
        val targetFolder = when (options.folderLayout) {
            ApkBackupFolderLayout.PER_APP_SUBFOLDERS ->
                ensureDirectoryPath(fs, ExplorerPathUtils.joinPath(rootFolder, ApkBackupNaming.sanitizePackageSubfolder(meta.packageName)))
            ApkBackupFolderLayout.FLAT_FOLDER -> rootFolder
        }
        val finalName = stagedArchiveFile.name
        val destPath = writeFileAtomicToFs(
            fs = fs,
            folderPath = targetFolder,
            targetName = finalName,
            localSource = stagedArchiveFile,
            mimeType = "application/vnd.android.package-archive"
        )
        val committedStat = fs.stat(destPath)
        val finalSize = committedStat?.sizeBytes?.takeIf { it > 0L } ?: stagedArchiveFile.length()
        val finalModifiedMs = committedStat?.lastModifiedMs?.takeIf { it > 0L } ?: System.currentTimeMillis()

        // Optional sidecars (.extdata.tar.zst, .rootdata.tar.zst/.1337enc)
        var extSidecarName: String? = null
        if (extDataSidecarFile != null && extDataSidecarFile.isFile) {
            extSidecarName = extDataSidecarFile.name
            writeFileAtomicToFs(fs, targetFolder, extSidecarName, extDataSidecarFile, "application/zstd")
        }
        var rootSidecarName: String? = null
        if (rootDataSidecarFile != null && rootDataSidecarFile.isFile) {
            rootSidecarName = rootDataSidecarFile.name
            writeFileAtomicToFs(fs, targetFolder, rootSidecarName, rootDataSidecarFile, "application/octet-stream")
        }

        // Update co-located hashes.1337hash via MirroredHashListStore
        val spec = buildHashFolderSpec(fs, targetFolder)
        runCatching {
            hashListStoreProvider()?.upsertEntry(
                spec = spec,
                entry = HashListEntry(
                    fileName = finalName,
                    sampleSha256 = hashResult.sampleSha256,
                    fullSha256 = hashResult.fullSha256,
                    sizeBytes = finalSize,
                    modifiedMs = finalModifiedMs
                )
            )
        }

        // Update root .1337apk_catalog.json and prune excess older builds strictly AFTER verification
        val enrichedMeta = meta.copy(
            archiveFileName = finalName,
            archiveSizeBytes = finalSize,
            sampleSha256 = hashResult.sampleSha256,
            fullSha256 = hashResult.fullSha256,
            extDataSidecarName = extSidecarName,
            rootDataSidecarName = rootSidecarName
        )
        val prunedCount = catalogMutex.withLock {
            val catalog = readCatalogMap(fs, rootFolder).toMutableMap()
            val relPath = if (options.folderLayout == ApkBackupFolderLayout.PER_APP_SUBFOLDERS) {
                "${ApkBackupNaming.sanitizePackageSubfolder(meta.packageName)}/$finalName"
            } else {
                finalName
            }
            catalog[relPath] = enrichedMeta

            val pruned = pruneExcessVersionsForPackage(
                fs = fs,
                rootFolder = rootFolder,
                packageName = meta.packageName,
                versionsToKeep = options.versionsToKeep,
                catalog = catalog,
                spec = spec
            )
            writeCatalogMap(fs, rootFolder, catalog)
            pruned
        }

        BackupWriteResult(
            remotePath = destPath,
            folderPath = targetFolder,
            fileName = finalName,
            sizeBytes = finalSize,
            modifiedMs = finalModifiedMs,
            prunedCount = prunedCount
        )
    }

    suspend fun deleteBackupEntry(
        mountId: String,
        rootFolderPath: String,
        version: BackedUpApkVersion
    ): Boolean = withContext(Dispatchers.IO) {
        val fs = resolveTargetFileSystem(mountId, rootFolderPath)
        val deleted = runCatching { fs.delete(version.archivePath, recursive = false) }.getOrDefault(false)
        version.extDataSidecarPath?.let { runCatching { fs.delete(it, recursive = false) } }
        version.rootDataSidecarPath?.let { runCatching { fs.delete(it, recursive = false) } }
        if (deleted) {
            val parentFolder = version.archivePath.substringBeforeLast('/').ifBlank { rootFolderPath }
            runCatching {
                hashListStoreProvider()?.pruneDeletedEntries(
                    buildHashFolderSpec(fs, parentFolder),
                    listOf(version.fileName)
                )
            }
            catalogMutex.withLock {
                val catalog = readCatalogMap(fs, rootFolderPath).toMutableMap()
                val relKey = catalog.keys.firstOrNull { key ->
                    key.endsWith("/${version.fileName}") || key == version.fileName
                }
                if (relKey != null) {
                    catalog.remove(relKey)
                    writeCatalogMap(fs, rootFolderPath, catalog)
                }
            }
        }
        deleted
    }

    suspend fun readCatalogMap(
        fs: ExplorerFileSystem,
        rootFolderPath: String
    ): Map<String, ApkBackupSidecarMetadata> = withContext(Dispatchers.IO) {
        val path = ExplorerPathUtils.joinPath(rootFolderPath, CATALOG_FILE_NAME)
        val raw = runCatching {
            fs.openInputStream(path).use { it.readBytes().toString(StandardCharsets.UTF_8) }
        }.getOrNull() ?: return@withContext emptyMap()
        parseCatalogJson(raw)
    }

    private suspend fun writeCatalogMap(
        fs: ExplorerFileSystem,
        rootFolderPath: String,
        catalog: Map<String, ApkBackupSidecarMetadata>
    ) {
        val json = encodeCatalogJson(catalog)
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        val partName = ".${CATALOG_FILE_NAME}.1337part"
        val partPath = ExplorerPathUtils.joinPath(rootFolderPath, partName)
        val finalPath = ExplorerPathUtils.joinPath(rootFolderPath, CATALOG_FILE_NAME)
        try {
            fs.openOutputStream(partPath, mimeType = "application/json", append = false).use { out ->
                ByteArrayInputStream(bytes).copyTo(out)
                out.flush()
            }
            runCatching { fs.delete(finalPath, recursive = false) }
            fs.rename(partPath, CATALOG_FILE_NAME)
        } catch (_: Throwable) {
            runCatching { fs.delete(partPath, recursive = false) }
        }
    }

    private suspend fun pruneExcessVersionsForPackage(
        fs: ExplorerFileSystem,
        rootFolder: String,
        packageName: String,
        versionsToKeep: ApkBackupVersionsToKeep,
        catalog: MutableMap<String, ApkBackupSidecarMetadata>,
        spec: MirroredThumbFolderSpec
    ): Int {
        val maxKeep = versionsToKeep.maxVersions ?: return 0
        val matching = catalog.entries.filter { (_, m) ->
            m.packageName.equals(packageName, ignoreCase = true)
        }
        val entries = matching.map { (relKey, m) ->
            RetentionVersionEntry(
                payload = relKey to m,
                versionCode = m.versionCode,
                modifiedMs = m.createdAtMs,
                fileName = m.archiveFileName.ifBlank { relKey.substringAfterLast('/') }
            )
        }
        val toPrune = AppBackupRetentionPolicy.selectVersionsToPrune(entries, maxKeep)
        if (toPrune.isEmpty()) return 0
        val prunedNames = mutableListOf<String>()
        var deletedCount = 0
        for ((relKey, meta) in toPrune) {
            val absPath = ExplorerPathUtils.joinPath(rootFolder, relKey)
            val parentDir = absPath.substringBeforeLast('/').ifBlank { rootFolder }
            val ok = runCatching { fs.delete(absPath, recursive = false) }.getOrDefault(false)
            if (ok) {
                deletedCount++
                prunedNames += relKey.substringAfterLast('/')
                meta.extDataSidecarName?.let { runCatching { fs.delete(ExplorerPathUtils.joinPath(parentDir, it), false) } }
                meta.rootDataSidecarName?.let { runCatching { fs.delete(ExplorerPathUtils.joinPath(parentDir, it), false) } }
            }
            catalog.remove(relKey)
        }
        if (prunedNames.isNotEmpty()) {
            runCatching { hashListStoreProvider()?.pruneDeletedEntries(spec, prunedNames) }
        }
        return deletedCount
    }

    private suspend fun writeFileAtomicToFs(
        fs: ExplorerFileSystem,
        folderPath: String,
        targetName: String,
        localSource: File,
        mimeType: String
    ): String {
        val destPath = ExplorerPathUtils.joinPath(folderPath, targetName)
        if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val destFile = File(destPath)
            if (localSource.canonicalPath == destFile.canonicalPath) return destPath
            val partFile = File(folderPath, ".$targetName.1337part")
            try {
                localSource.copyTo(partFile, overwrite = true)
                ApkBackupPackager.commitPartAtomic(partFile, destFile)
                return destPath
            } catch (t: Throwable) {
                runCatching { partFile.delete() }
                throw t
            }
        }
        val partName = ".$targetName.1337part"
        val partPath = ExplorerPathUtils.joinPath(folderPath, partName)
        try {
            FileInputStream(localSource).use { inp ->
                fs.openOutputStream(partPath, mimeType = mimeType, append = false).use { out ->
                    inp.copyTo(out, ApkBackupPackager.CHUNK_BYTES)
                    out.flush()
                }
            }
            val writtenNode = fs.stat(partPath)
            if (writtenNode != null && writtenNode.sizeBytes > 0L && writtenNode.sizeBytes != localSource.length()) {
                throw IOException("Uploaded size mismatch for $targetName")
            }
            if (fs.stat(destPath) != null) {
                fs.delete(destPath, recursive = false)
            }
            fs.rename(partPath, targetName)
            return destPath
        } catch (t: Throwable) {
            runCatching { fs.delete(partPath, recursive = false) }
            throw t
        }
    }

    private fun buildHashFolderSpec(fs: ExplorerFileSystem, folderPath: String): MirroredThumbFolderSpec {
        val cleanMount = fs.mountId.ifBlank { "local_primary" }
        val shareHint = if (fs.providerType == ExplorerProviderType.SMB) {
            folderPath.trim('/').substringBefore('/', "")
        } else {
            ""
        }
        return MirroredThumbFolderSpec(
            mountId = cleanMount,
            providerType = fs.providerType,
            folderPath = ExplorerPathUtils.normalizePath(folderPath),
            serverLabelOrHost = fs.displayName,
            shareOrVolumeLabel = shareHint
        )
    }

    companion object {
        const val CATALOG_FILE_NAME = ".1337apk_catalog.json"

        fun encodeCatalogJson(catalog: Map<String, ApkBackupSidecarMetadata>): String {
            val entries = catalog.mapNotNull { (relPath, meta) ->
                val base = ImmichJson.parseObjectOrNull(meta.toMetaJson()) ?: return@mapNotNull null
                val merged = LinkedHashMap(base.fields)
                merged["relativePath"] = ImmichJsonPrimitive(relPath, isString = true)
                ImmichJsonObject(merged)
            }
            return ImmichJson.stringify(
                ImmichJson.obj(
                    "version" to 1,
                    "entries" to ImmichJson.arr(entries)
                )
            )
        }

        fun parseCatalogJson(rawJson: String): Map<String, ApkBackupSidecarMetadata> {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyMap()
            val arr = root.array("entries") ?: return emptyMap()
            return buildMap {
                for (obj in arr.objects()) {
                    val rel = obj.string("relativePath")?.trim().orEmpty()
                    val meta = ApkBackupSidecarMetadata.fromMetaJsonObject(obj) ?: continue
                    if (rel.isNotEmpty()) put(rel, meta)
                }
            }
        }
    }
}
