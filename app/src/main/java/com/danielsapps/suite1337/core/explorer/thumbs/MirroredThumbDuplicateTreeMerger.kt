package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.canonicalPathSafe
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureWritableDir
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.readIndexFromDisk
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.writeFileAtomic
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class DuplicateTreeMergeSummary(
    val duplicateDirsMerged: Int = 0,
    val thumbEntriesMerged: Int = 0,
    val hashEntriesMerged: Int = 0,
    val duplicateDirsDeleted: Int = 0
)

/**
 * Self-healing startup & maintenance merger that folds duplicate `<ThumbRoot>/<Protocol>/`
 * directory trees created by legacy UI protocol badges (`"SMB • KESTREL04"`), IP-literal aliases
 * (`"192.168.47.182"`), or stray nested mount IDs (`"smb_primary"`) into the canonical
 * `<ThumbRoot>/<Protocol>/<CleanServerName>/<Share>/<RelativePath>/` tree without overwriting
 * valid newer/equal canonical entries, then deletes the duplicate directory trees completely.
 */
object MirroredThumbDuplicateTreeMerger {

    private val PROTOCOL_BRANCHES: List<Pair<String, ExplorerProviderType>> = listOf(
        "SMB" to ExplorerProviderType.SMB,
        "SFTP" to ExplorerProviderType.SFTP,
        "FTPS" to ExplorerProviderType.FTPS,
        "WebDAV" to ExplorerProviderType.WEBDAV,
        "Nextcloud" to ExplorerProviderType.NEXTCLOUD,
        "S3" to ExplorerProviderType.S3
    )

    suspend fun mergeDuplicateServerTrees(
        store: MirroredThumbDbStore,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>
    ): DuplicateTreeMergeSummary = withContext(Dispatchers.IO) {
        val root = store.resolveEffectiveRootDir()
        if (!root.isDirectory) return@withContext DuplicateTreeMergeSummary()

        var dupDirsMerged = 0
        var thumbMergedTotal = 0
        var hashMergedTotal = 0
        var dupDirsDeleted = 0

        for ((branchName, providerType) in PROTOCOL_BRANCHES) {
            val branchDir = File(root, branchName)
            if (!branchDir.isDirectory) continue
            val serverDirs = branchDir.listFiles()?.filter { it.isDirectory }.orEmpty()

            // Phase A: Merge duplicate server-root dirs ("SMB • KESTREL04", IP aliases, mountIds)
            for (srcServerDir in serverDirs) {
                if (!srcServerDir.isDirectory) continue
                val strippedName = RemoteCanonicalIdentity.stripProtocolBadgePrefix(srcServerDir.name)
                val hasBadge = RemoteCanonicalIdentity.hasProtocolBadgePrefix(srcServerDir.name)
                val resolvedCanonical = RemoteCanonicalIdentity.resolveCanonicalMirroredServerSegment(
                    mountId = strippedName,
                    providerType = providerType,
                    rawServerLabelOrHost = srcServerDir.name,
                    primaryConfigs = primaryConfigs,
                    extraProfiles = extraProfiles
                )
                val targetName = resolvedCanonical.takeIf { it.isNotBlank() } ?: continue
                val isDuplicateDir = srcServerDir.name != targetName &&
                    (hasBadge || !srcServerDir.name.equals(targetName, ignoreCase = false))
                if (!isDuplicateDir) continue

                val dstServerDir = File(branchDir, targetName)
                if (srcServerDir.canonicalPathSafe().equals(dstServerDir.canonicalPathSafe(), ignoreCase = true)) continue

                val (tMerged, hMerged) = mergeDirectoryRecursive(
                    store = store,
                    srcDir = srcServerDir,
                    dstDir = dstServerDir,
                    stripLeadingMountId = providerType == ExplorerProviderType.SMB,
                    isTopOfServerDir = true
                )
                thumbMergedTotal += tMerged
                hashMergedTotal += hMerged
                dupDirsMerged++
                if (deleteTreeSafely(srcServerDir)) {
                    dupDirsDeleted++
                }
                store.invalidateDeletedLocalPath(srcServerDir.absolutePath)
            }

            // Phase B: Merge stray nested mountId dirs inside canonical SMB server dirs
            if (providerType == ExplorerProviderType.SMB) {
                val remainingServers = branchDir.listFiles()?.filter { it.isDirectory }.orEmpty()
                for (serverDir in remainingServers) {
                    val children = serverDir.listFiles()?.filter { it.isDirectory }.orEmpty()
                    for (child in children) {
                        if (!RemoteCanonicalIdentity.isLikelyMountIdNotShare(child.name)) continue
                        val (tMerged, hMerged) = mergeDirectoryRecursive(
                            store = store,
                            srcDir = child,
                            dstDir = serverDir,
                            stripLeadingMountId = false,
                            isTopOfServerDir = false
                        )
                        thumbMergedTotal += tMerged
                        hashMergedTotal += hMerged
                        dupDirsMerged++
                        if (deleteTreeSafely(child)) {
                            dupDirsDeleted++
                        }
                        store.invalidateDeletedLocalPath(child.absolutePath)
                    }
                }
            }
        }

        DuplicateTreeMergeSummary(
            duplicateDirsMerged = dupDirsMerged,
            thumbEntriesMerged = thumbMergedTotal,
            hashEntriesMerged = hashMergedTotal,
            duplicateDirsDeleted = dupDirsDeleted
        )
    }

    private suspend fun mergeDirectoryRecursive(
        store: MirroredThumbDbStore,
        srcDir: File,
        dstDir: File,
        stripLeadingMountId: Boolean,
        isTopOfServerDir: Boolean
    ): Pair<Int, Int> {
        var thumbsMerged = 0
        var hashesMerged = 0
        val children = srcDir.listFiles().orEmpty()
        for (child in children) {
            if (child.isDirectory) {
                val nextDst = if (isTopOfServerDir && stripLeadingMountId &&
                    RemoteCanonicalIdentity.isLikelyMountIdNotShare(child.name)
                ) {
                    dstDir
                } else {
                    File(dstDir, child.name)
                }
                val (t, h) = mergeDirectoryRecursive(
                    store = store,
                    srcDir = child,
                    dstDir = nextDst,
                    stripLeadingMountId = false,
                    isTopOfServerDir = false
                )
                thumbsMerged += t
                hashesMerged += h
            } else if (child.isFile) {
                when {
                    MirroredThumbDbStore.isThumbsDbFileName(child.name) -> {
                        thumbsMerged += mergeThumbsDbFiles(store, child, File(dstDir, MirroredThumbDbStore.DB_FILE_NAME))
                    }
                    MirroredHashListStore.isHashListFileName(child.name) -> {
                        hashesMerged += mergeHashListFiles(store, child, File(dstDir, MirroredHashListStore.HASH_FILE_NAME))
                    }
                }
            }
        }
        return thumbsMerged to hashesMerged
    }

    private suspend fun mergeThumbsDbFiles(
        store: MirroredThumbDbStore,
        srcDbFile: File,
        dstDbFile: File
    ): Int {
        val srcDir = srcDbFile.parentFile ?: return 0
        val dstDir = dstDbFile.parentFile ?: return 0
        val srcCanon = srcDir.canonicalPathSafe()
        val dstCanon = dstDir.canonicalPathSafe()
        if (srcCanon.equals(dstCanon, ignoreCase = true)) return 0
        val firstDir = if (srcCanon <= dstCanon) srcDir else dstDir
        val secondDir = if (srcCanon <= dstCanon) dstDir else srcDir

        val firstLock = store.lockForMirroredDir(firstDir)
        val secondLock = store.lockForMirroredDir(secondDir)
        if (firstLock === secondLock) return 0
        return firstLock.withLock {
            secondLock.withLock {
                if (!srcDbFile.isFile) return@withLock 0
                val srcDecoded = runCatching {
                    FolderThumbPackCodec.decodeV2All(srcDbFile.readBytes())
                }.getOrNull().orEmpty()
                if (srcDecoded.isEmpty()) return@withLock 0
                if (!ensureWritableDir(dstDir)) return@withLock 0

                val tmpFile = File(dstDir, MirroredThumbDbStore.DB_TMP_FILE_NAME)
                val dstIndex = if (dstDbFile.isFile) readIndexFromDisk(dstDbFile) else null
                if (dstIndex == null) {
                    val items = srcDecoded.map { d ->
                        PackWriteItem(
                            fileName = d.entry.fileName,
                            sourceSizeBytes = d.entry.sourceSizeBytes,
                            sourceModifiedMs = d.entry.sourceModifiedMs,
                            width = d.entry.width,
                            height = d.entry.height,
                            format = d.entry.format,
                            encodedBytes = d.encodedBytes
                        )
                    }
                    ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                    ThumbPackSelfWriteGuard.recordWrite(dstDbFile.absolutePath)
                    writeFileAtomic(dstDbFile, tmpFile, FolderThumbPackCodec.encodeFullV2(items))
                    ThumbPackSelfWriteGuard.recordWrite(dstDbFile.absolutePath)
                    store.invalidateDeletedLocalPath(dstDbFile.absolutePath)
                    return@withLock items.size
                }

                // Never overwrite valid canonical entries unless source is strictly newer.
                val overrides = LinkedHashMap<String, PackWriteItem>()
                for (d in srcDecoded) {
                    val existing = dstIndex.entries[d.entry.fileName]
                    val shouldTake = existing == null ||
                        (d.entry.sourceModifiedMs > existing.sourceModifiedMs && existing.sourceModifiedMs > 0L)
                    if (shouldTake) {
                        overrides[d.entry.fileName] = PackWriteItem(
                            fileName = d.entry.fileName,
                            sourceSizeBytes = d.entry.sourceSizeBytes,
                            sourceModifiedMs = d.entry.sourceModifiedMs,
                            width = d.entry.width,
                            height = d.entry.height,
                            format = d.entry.format,
                            encodedBytes = d.encodedBytes
                        )
                    }
                }
                if (overrides.isEmpty()) return@withLock 0

                ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                ThumbPackSelfWriteGuard.recordWrite(dstDbFile.absolutePath)
                MirroredThumbDbHelpers.compactWithOverridesLocked(dstDbFile, tmpFile, dstIndex, overrides)
                ThumbPackSelfWriteGuard.recordWrite(dstDbFile.absolutePath)
                store.invalidateDeletedLocalPath(dstDbFile.absolutePath)
                overrides.size
            }
        }
    }

    private suspend fun mergeHashListFiles(
        store: MirroredThumbDbStore,
        srcHashFile: File,
        dstHashFile: File
    ): Int {
        val srcDir = srcHashFile.parentFile ?: return 0
        val dstDir = dstHashFile.parentFile ?: return 0
        val srcCanon = srcDir.canonicalPathSafe()
        val dstCanon = dstDir.canonicalPathSafe()
        if (srcCanon.equals(dstCanon, ignoreCase = true)) return 0
        val firstDir = if (srcCanon <= dstCanon) srcDir else dstDir
        val secondDir = if (srcCanon <= dstCanon) dstDir else srcDir

        val firstLock = store.lockForMirroredDir(firstDir)
        val secondLock = store.lockForMirroredDir(secondDir)
        if (firstLock === secondLock) return 0
        return firstLock.withLock {
            secondLock.withLock {
                if (!srcHashFile.isFile) return@withLock 0
                val (srcHeader, srcEntries) = readHashFileRaw(srcHashFile)
                if (srcEntries.isEmpty()) return@withLock 0
                if (!ensureWritableDir(dstDir)) return@withLock 0

                val (dstHeader, dstEntries) = if (dstHashFile.isFile) {
                    readHashFileRaw(dstHashFile)
                } else {
                    (srcHeader.ifBlank { "${MirroredHashListStore.HEADER_PREFIX}merged" }) to LinkedHashMap()
                }
                val merged = LinkedHashMap<String, HashListEntry>(dstEntries)
                var mergedCount = 0
                for ((name, srcEntry) in srcEntries) {
                    val existing = merged[name]
                    val shouldTake = when {
                        existing == null -> true
                        srcEntry.modifiedMs > existing.modifiedMs && existing.modifiedMs > 0L -> true
                        existing.fullSha256 == null && srcEntry.fullSha256 != null &&
                            existing.sizeBytes == srcEntry.sizeBytes &&
                            existing.sampleSha256 == srcEntry.sampleSha256 -> true
                        else -> false
                    }
                    if (shouldTake) {
                        merged[name] = srcEntry
                        mergedCount++
                    }
                }
                if (mergedCount == 0 && dstHashFile.isFile) return@withLock 0

                val tmpFile = File(dstDir, MirroredHashListStore.HASH_TMP_FILE_NAME)
                val headerLine = dstHeader.ifBlank { srcHeader }
                    .ifBlank { "${MirroredHashListStore.HEADER_PREFIX}merged" }
                runCatching {
                    ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                    ThumbPackSelfWriteGuard.recordWrite(dstHashFile.absolutePath)
                    BufferedWriter(OutputStreamWriter(tmpFile.outputStream(), StandardCharsets.UTF_8), 16 * 1024).use { w ->
                        w.write(headerLine)
                        w.append('\n')
                        for (entry in merged.values.sortedBy { it.fileName }) {
                            w.write(entry.fullSha256 ?: "-")
                            w.append('\t')
                            w.write(entry.sampleSha256)
                            w.append('\t')
                            w.write(entry.sizeBytes.toString())
                            w.append('\t')
                            w.write(entry.modifiedMs.toString())
                            w.append('\t')
                            w.write(MirroredHashListStore.escapeTsv(entry.fileName))
                            w.append('\n')
                        }
                    }
                    runCatching {
                        Files.move(tmpFile.toPath(), dstHashFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    }.onFailure {
                        Files.move(tmpFile.toPath(), dstHashFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    ThumbPackSelfWriteGuard.recordWrite(dstHashFile.absolutePath)
                    store.hashListStore.invalidateDeletedLocalPath(dstHashFile.absolutePath)
                }.onFailure {
                    runCatching { if (tmpFile.exists()) tmpFile.delete() }
                    return@withLock 0
                }
                mergedCount
            }
        }
    }

    private fun readHashFileRaw(file: File): Pair<String, LinkedHashMap<String, HashListEntry>> {
        val out = LinkedHashMap<String, HashListEntry>()
        var header = ""
        runCatching {
            BufferedReader(InputStreamReader(file.inputStream(), StandardCharsets.UTF_8), 16 * 1024).use { reader ->
                var first = true
                while (true) {
                    val line = reader.readLine() ?: break
                    if (first) {
                        first = false
                        if (line.startsWith(MirroredHashListStore.HEADER_PREFIX)) {
                            header = line
                            continue
                        }
                    }
                    if (line.isBlank() || line.startsWith("#")) continue
                    val entry = MirroredHashListStore.parseTsvLine(line) ?: continue
                    out[entry.fileName] = entry
                }
            }
        }
        return header to out
    }

    private fun deleteTreeSafely(dir: File): Boolean = runCatching {
        if (!dir.exists()) return@runCatching true
        dir.walkBottomUp().forEach { f -> runCatching { f.delete() } }
        !dir.exists()
    }.getOrDefault(false)
}
