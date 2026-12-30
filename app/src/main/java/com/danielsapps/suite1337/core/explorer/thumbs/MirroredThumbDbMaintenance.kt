package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.canonicalPathSafe
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureNomediaFile
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureWritableDir
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.pruneEmptyParentDirs
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.readSlicePositional
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.relativeFromRoot
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.writeFileAtomic
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.writeManifest
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Automatic missing-file/deleted-subfolder reconciliation, immediate delete pruning, atomic
 * compaction, and move/rename slice migration extracted from [MirroredThumbDbStore].
 */
internal object MirroredThumbDbMaintenance {

    private const val TIMESTAMP_TOLERANCE_MS = 2_000L

    suspend fun reconcileFolderListing(
        store: MirroredThumbDbStore,
        spec: MirroredThumbFolderSpec,
        liveEntries: List<ExplorerNode>,
        showHiddenFiles: Boolean,
        isFilteredOrPartial: Boolean,
        listingSucceeded: Boolean,
        explicitDbFile: File?
    ): ThumbReconcileResult = withContext(Dispatchers.IO) {
        if (spec.isCryptomator || isFilteredOrPartial || !listingSucceeded) {
            return@withContext ThumbReconcileResult(skipped = true)
        }
        val root = store.resolveEffectiveRootDir()
        val dbFile = explicitDbFile ?: store.resolveDbFile(spec) ?: return@withContext ThumbReconcileResult(skipped = true)
        val mirroredFolderDir = dbFile.parentFile ?: return@withContext ThumbReconcileResult(skipped = true)
        val parentNorm = ExplorerPathUtils.normalizePath(spec.folderPath).trimEnd('/').ifEmpty { "/" }

        var deletedSubtrees = 0
        var reclaimed = 0L

        val childMirroredDirs = if (mirroredFolderDir.isDirectory) {
            mirroredFolderDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        } else emptyList()
        if (childMirroredDirs.isNotEmpty()) {
            val liveSanitizedDirs = HashSet<String>(liveEntries.size.coerceAtLeast(4))
            for (i in liveEntries.indices) {
                val n = liveEntries[i]
                if (n.isDirectory && n.name != "." && n.name != "..") {
                    liveSanitizedDirs.add(MirroredThumbDbHelpers.sanitizeSegment(n.name))
                }
            }
            for (childDir in childMirroredDirs) {
                if (childDir.name in liveSanitizedDirs) continue
                val childRelPrefix = relativeFromRoot(root, childDir)?.replace('\\', '/')?.trimEnd('/') ?: continue
                val mappedUnderChild = store.reverseMap.entries.filter { (k, _) ->
                    val nk = k.replace('\\', '/')
                    nk.startsWith("$childRelPrefix/") || nk == childRelPrefix
                }
                if (mappedUnderChild.any { (_, m) -> m.mountId != spec.mountId }) continue
                if (!showHiddenFiles) {
                    val hasHiddenMapped = mappedUnderChild.any { (_, m) ->
                        val mp = ExplorerPathUtils.normalizePath(m.folderPath)
                        val rel = if (parentNorm == "/") mp.trimStart('/') else mp.removePrefix("$parentNorm/")
                        rel.split('/').any { seg -> seg.startsWith(".") }
                    }
                    val hasHiddenLocalDot = spec.providerType == ExplorerProviderType.LOCAL_DIRECT &&
                        (File(parentNorm, ".${childDir.name}").exists() || File(parentNorm, childDir.name).let { it.exists() && it.isHidden })
                    if (hasHiddenMapped || hasHiddenLocalDot) continue
                }
                childDir.walkTopDown().forEach { f ->
                    if (f.isFile) reclaimed += f.length().coerceAtLeast(0L)
                }
                val dbsRemoved = store.deleteSubtree(childDir)
                if (dbsRemoved > 0 || !childDir.exists()) deletedSubtrees++
            }
        }

        val hashFile = File(mirroredFolderDir, MirroredHashListStore.HASH_FILE_NAME)
        if (!dbFile.isFile && !hashFile.isFile) {
            pruneEmptyParentDirs(mirroredFolderDir, root)
            return@withContext ThumbReconcileResult(deletedChildSubtrees = deletedSubtrees, bytesReclaimed = reclaimed)
        }
        val mutex = store.lockForMirroredDir(mirroredFolderDir)
        mutex.withLock {
            val hashReconcile = if (hashFile.isFile) {
                store.hashListStore.reconcileListingLocked(spec, hashFile, liveEntries, showHiddenFiles)
            } else {
                HashReconcileResult()
            }
            reclaimed += hashReconcile.bytesReclaimed
            if (!dbFile.isFile) {
                if (!hashReconcile.fileStillExists) {
                    store.evictAndRemoveManifestEntryLocked(root, spec.folderKey, dbFile)
                    pruneEmptyParentDirs(mirroredFolderDir, root)
                }
                return@withLock ThumbReconcileResult(
                    deletedChildSubtrees = deletedSubtrees,
                    bytesReclaimed = reclaimed,
                    prunedHashEntries = hashReconcile.prunedEntries,
                    deletedEmptyHashFile = hashReconcile.deletedEmptyHashFile,
                )
            }
            val current = store.loadIndexIfFresh(spec.folderKey, dbFile) ?: return@withLock ThumbReconcileResult(
                deletedChildSubtrees = deletedSubtrees,
                bytesReclaimed = reclaimed,
                prunedHashEntries = hashReconcile.prunedEntries,
                deletedEmptyHashFile = hashReconcile.deletedEmptyHashFile,
            )
            val liveFilesByName = HashMap<String, ExplorerNode>((liveEntries.size * 4 / 3) + 1)
            for (i in liveEntries.indices) {
                val n = liveEntries[i]
                if (!n.isDirectory) liveFilesByName[ThumbCanonicalKeys.entryName(n.name)] = n
            }
            val surviving = LinkedHashMap<String, PackV2IndexEntry>(current.entries.size)
            val prunedNames = ArrayList<String>()
            var newlyDead = 0L
            for ((entryName, rec) in current.entries) {
                if (!showHiddenFiles && entryName.startsWith(".")) {
                    surviving[entryName] = rec
                    continue
                }
                val liveNode = liveFilesByName[entryName]
                if (liveNode != null && isEntryFresh(rec, liveNode.sizeBytes, liveNode.modifiedMs)) {
                    surviving[entryName] = rec
                } else {
                    prunedNames.add(entryName)
                    newlyDead += rec.blobLength.toLong()
                }
            }
            if (prunedNames.isNotEmpty()) store.webpMemory.removeBatch(spec.folderKey, prunedNames)

            if (surviving.isEmpty()) {
                val oldLen = dbFile.length().coerceAtLeast(0L)
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                runCatching { dbFile.delete() }
                runCatching { File(mirroredFolderDir, MirroredThumbDbStore.DB_TMP_FILE_NAME).delete() }
                store.indexCache.remove(spec.folderKey)
                store.webpMemory.invalidateFolder(spec.folderKey)
                if (!hashReconcile.fileStillExists) {
                    store.evictAndRemoveManifestEntryLocked(root, spec.folderKey, dbFile)
                    pruneEmptyParentDirs(mirroredFolderDir, root)
                }
                return@withLock ThumbReconcileResult(
                    prunedEntries = prunedNames.size,
                    deletedEmptyDb = true,
                    deletedChildSubtrees = deletedSubtrees,
                    bytesReclaimed = reclaimed + oldLen,
                    prunedHashEntries = hashReconcile.prunedEntries,
                    deletedEmptyHashFile = hashReconcile.deletedEmptyHashFile,
                )
            }

            val totalDead = current.footer.deadBytes.toLong() + newlyDead
            val beforeLen = dbFile.length().coerceAtLeast(0L)
            var didCompact = false
            val tmpFile = File(mirroredFolderDir, MirroredThumbDbStore.DB_TMP_FILE_NAME)
            if (prunedNames.isNotEmpty()) {
                val deadInt = totalDead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val newTail = FolderThumbPackCodec.encodeIndexAndFooter(surviving.values, current.footer.indexOffset, deadInt)
                val projectedBytes = current.footer.indexOffset + newTail.size.toLong()
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                if (MirroredThumbDbHelpers.shouldAutoCompact(totalDead, projectedBytes)) {
                    ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                    compactEntriesOnlyLocked(dbFile, tmpFile, surviving.values)
                    didCompact = true
                } else {
                    RandomAccessFile(dbFile, "rw").use { raf ->
                        raf.seek(current.footer.indexOffset)
                        raf.write(newTail)
                        raf.setLength(projectedBytes)
                    }
                }
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                store.indexCache.remove(spec.folderKey)
                store.loadIndexIfFresh(spec.folderKey, dbFile)
                val afterLen = dbFile.length().coerceAtLeast(0L)
                if (afterLen < beforeLen) reclaimed += (beforeLen - afterLen)
            } else if (MirroredThumbDbHelpers.shouldAutoCompact(totalDead, beforeLen)) {
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                compactEntriesOnlyLocked(dbFile, tmpFile, surviving.values)
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                store.indexCache.remove(spec.folderKey)
                store.loadIndexIfFresh(spec.folderKey, dbFile)
                didCompact = true
                val afterLen = dbFile.length().coerceAtLeast(0L)
                if (afterLen < beforeLen) reclaimed += (beforeLen - afterLen)
            }
            ThumbReconcileResult(
                prunedEntries = prunedNames.size,
                compactedDb = didCompact,
                deletedChildSubtrees = deletedSubtrees,
                bytesReclaimed = reclaimed,
                prunedHashEntries = hashReconcile.prunedEntries,
                deletedEmptyHashFile = hashReconcile.deletedEmptyHashFile,
            )
        }
    }

    suspend fun pruneDeletedEntries(
        store: MirroredThumbDbStore,
        spec: MirroredThumbFolderSpec,
        deletedFileNames: Collection<String>,
        deletedSubfolderNames: Collection<String>
    ): ThumbReconcileResult = withContext(Dispatchers.IO) {
        if (spec.isCryptomator) return@withContext ThumbReconcileResult(skipped = true)
        val root = store.resolveEffectiveRootDir()
        val dbFile = store.resolveDbFile(spec) ?: return@withContext ThumbReconcileResult(skipped = true)
        val mirroredDir = dbFile.parentFile ?: return@withContext ThumbReconcileResult(skipped = true)

        var deletedSubtrees = 0
        var reclaimed = 0L
        for (subName in deletedSubfolderNames) {
            if (subName.isBlank() || subName == "." || subName == "..") continue
            val childDir = File(mirroredDir, MirroredThumbDbHelpers.sanitizeSegment(subName))
            if (childDir.isDirectory) {
                childDir.walkTopDown().forEach { f -> if (f.isFile) reclaimed += f.length().coerceAtLeast(0L) }
                store.deleteSubtree(childDir)
                deletedSubtrees++
            }
        }
        val hashFile = File(mirroredDir, MirroredHashListStore.HASH_FILE_NAME)
        if (deletedFileNames.isEmpty() || (!dbFile.isFile && !hashFile.isFile)) {
            pruneEmptyParentDirs(mirroredDir, root)
            return@withContext ThumbReconcileResult(deletedChildSubtrees = deletedSubtrees, bytesReclaimed = reclaimed)
        }
        val toDrop = deletedFileNames.mapTo(HashSet()) { ThumbCanonicalKeys.entryName(it) }
        store.webpMemory.removeBatch(spec.folderKey, toDrop)
        val mutex = store.lockForMirroredDir(mirroredDir)
        mutex.withLock {
            val hashRes = if (hashFile.isFile) {
                store.hashListStore.pruneEntriesLocked(spec, hashFile, deletedFileNames)
            } else HashReconcileResult()
            reclaimed += hashRes.bytesReclaimed
            if (!dbFile.isFile) {
                if (!hashRes.fileStillExists) {
                    store.evictAndRemoveManifestEntryLocked(root, spec.folderKey, dbFile)
                    pruneEmptyParentDirs(mirroredDir, root)
                }
                return@withLock ThumbReconcileResult(
                    deletedChildSubtrees = deletedSubtrees,
                    bytesReclaimed = reclaimed,
                    prunedHashEntries = hashRes.prunedEntries,
                    deletedEmptyHashFile = hashRes.deletedEmptyHashFile,
                )
            }
            val current = store.loadIndexIfFresh(spec.folderKey, dbFile) ?: return@withLock ThumbReconcileResult(
                deletedChildSubtrees = deletedSubtrees,
                bytesReclaimed = reclaimed,
                prunedHashEntries = hashRes.prunedEntries,
                deletedEmptyHashFile = hashRes.deletedEmptyHashFile,
            )
            val surviving = LinkedHashMap<String, PackV2IndexEntry>(current.entries.size)
            var newlyDead = 0L
            var pruned = 0
            for ((name, rec) in current.entries) {
                if (name in toDrop) {
                    pruned++
                    newlyDead += rec.blobLength.toLong()
                } else {
                    surviving[name] = rec
                }
            }
            if (pruned == 0) return@withLock ThumbReconcileResult(
                deletedChildSubtrees = deletedSubtrees,
                bytesReclaimed = reclaimed,
                prunedHashEntries = hashRes.prunedEntries,
                deletedEmptyHashFile = hashRes.deletedEmptyHashFile,
            )
            if (surviving.isEmpty()) {
                val oldLen = dbFile.length().coerceAtLeast(0L)
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                runCatching { dbFile.delete() }
                runCatching { File(mirroredDir, MirroredThumbDbStore.DB_TMP_FILE_NAME).delete() }
                store.indexCache.remove(spec.folderKey)
                store.webpMemory.invalidateFolder(spec.folderKey)
                if (!hashRes.fileStillExists) {
                    store.evictAndRemoveManifestEntryLocked(root, spec.folderKey, dbFile)
                    pruneEmptyParentDirs(mirroredDir, root)
                }
                return@withLock ThumbReconcileResult(
                    prunedEntries = pruned, deletedEmptyDb = true,
                    deletedChildSubtrees = deletedSubtrees, bytesReclaimed = reclaimed + oldLen,
                    prunedHashEntries = hashRes.prunedEntries,
                    deletedEmptyHashFile = hashRes.deletedEmptyHashFile,
                )
            }
            val beforeLen = dbFile.length().coerceAtLeast(0L)
            val totalDead = current.footer.deadBytes.toLong() + newlyDead
            val deadInt = totalDead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val newTail = FolderThumbPackCodec.encodeIndexAndFooter(surviving.values, current.footer.indexOffset, deadInt)
            val projected = current.footer.indexOffset + newTail.size.toLong()
            var didCompact = false
            val tmpFile = File(mirroredDir, MirroredThumbDbStore.DB_TMP_FILE_NAME)
            ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
            if (MirroredThumbDbHelpers.shouldAutoCompact(totalDead, projected)) {
                ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                compactEntriesOnlyLocked(dbFile, tmpFile, surviving.values)
                didCompact = true
            } else {
                RandomAccessFile(dbFile, "rw").use { raf ->
                    raf.seek(current.footer.indexOffset)
                    raf.write(newTail)
                    raf.setLength(projected)
                }
            }
            ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
            store.indexCache.remove(spec.folderKey)
            store.loadIndexIfFresh(spec.folderKey, dbFile)
            val afterLen = dbFile.length().coerceAtLeast(0L)
            if (afterLen < beforeLen) reclaimed += (beforeLen - afterLen)
            ThumbReconcileResult(
                prunedEntries = pruned, compactedDb = didCompact,
                deletedChildSubtrees = deletedSubtrees, bytesReclaimed = reclaimed,
                prunedHashEntries = hashRes.prunedEntries,
                deletedEmptyHashFile = hashRes.deletedEmptyHashFile,
            )
        }
    }

    suspend fun migrateThumbnailOnMoveOrRename(
        store: MirroredThumbDbStore,
        srcSpec: MirroredThumbFolderSpec,
        dstSpec: MirroredThumbFolderSpec,
        srcName: String,
        dstName: String,
        newSizeBytes: Long,
        newModifiedMs: Long,
        isDirectory: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (srcSpec.isCryptomator || dstSpec.isCryptomator) return@withContext false
        val root = store.resolveEffectiveRootDir()
        if (isDirectory) {
            val srcParentDir = store.resolveDbFile(srcSpec)?.parentFile ?: return@withContext false
            val dstParentDir = store.resolveDbFile(dstSpec)?.parentFile ?: return@withContext false
            val srcDir = File(srcParentDir, MirroredThumbDbHelpers.sanitizeSegment(srcName))
            val dstDir = File(dstParentDir, MirroredThumbDbHelpers.sanitizeSegment(dstName))
            if (!srcDir.isDirectory) return@withContext false
            if (srcDir.canonicalPathSafe().equals(dstDir.canonicalPathSafe(), ignoreCase = true)) return@withContext false
            ensureWritableDir(dstParentDir)
            val moved = if (dstDir.exists()) {
                // Non-destructive directory merge: preserve untouched destination thumb/hash slices
                // while overwriting colliding names from srcDir, then delete srcDir cleanly.
                mergeMirroredSubtree(store, srcDir, dstDir, srcSpec, dstSpec, srcName, dstName, root)
            } else {
                runCatching {
                    Files.move(srcDir.toPath(), dstDir.toPath(), StandardCopyOption.REPLACE_EXISTING); true
                }.getOrElse {
                    runCatching {
                        srcDir.copyRecursively(dstDir, overwrite = true)
                        srcDir.deleteRecursively()
                        true
                    }.getOrDefault(false)
                }
            }
            if (moved) {
                val srcRelPrefix = relativeFromRoot(root, srcDir)?.replace('\\', '/')
                val dstRelPrefix = relativeFromRoot(root, dstDir)?.replace('\\', '/')
                val srcFolderFull = ExplorerPathUtils.joinPath(srcSpec.folderPath, srcName)
                val dstFolderFull = ExplorerPathUtils.joinPath(dstSpec.folderPath, dstName)
                if (srcRelPrefix != null && dstRelPrefix != null) {
                    val toMove = store.reverseMap.entries.filter { (k, _) ->
                        val nk = k.replace('\\', '/')
                        nk == srcRelPrefix || nk.startsWith("$srcRelPrefix/")
                    }.toList()
                    toMove.forEach { (oldKey, oldMap) ->
                        store.reverseMap.remove(oldKey)
                        val suffix = oldKey.replace('\\', '/').removePrefix(srcRelPrefix)
                        val newKey = "$dstRelPrefix$suffix"
                        val newPath = ExplorerPathUtils.normalizePath(oldMap.folderPath.replaceFirst(srcFolderFull, dstFolderFull))
                        val newDisplay = if (dstSpec.providerType == ExplorerProviderType.SMB && dstSpec.serverLabelOrHost.isNotBlank()) {
                            "smb://${dstSpec.serverLabelOrHost}$newPath"
                        } else newPath
                        store.reverseMap[newKey] = MappedThumbSourceFolder(dstSpec.mountId, dstSpec.providerType.name, newPath, newDisplay)
                    }
                    synchronized(store.manifestLock) { writeManifest(root, store.reverseMap) }
                }
                store.invalidateDeletedLocalPath(srcDir.absolutePath)
                pruneEmptyParentDirs(srcParentDir, root)
            }
            return@withContext moved
        }

        val cSrc = ThumbCanonicalKeys.entryName(srcName)
        val cDst = ThumbCanonicalKeys.entryName(dstName)
        if (srcSpec.folderKey == dstSpec.folderKey && cSrc == cDst) return@withContext false

        if (srcSpec.folderKey == dstSpec.folderKey) {
            val dbFile = store.resolveDbFile(srcSpec) ?: return@withContext false
            val mirroredDir = dbFile.parentFile ?: return@withContext false
            val hashFile = File(mirroredDir, MirroredHashListStore.HASH_FILE_NAME)
            val mutex = store.lockForMirroredDir(mirroredDir)
            return@withContext mutex.withLock {
                val hashMoved = if (hashFile.isFile) {
                    store.hashListStore.migrateSameFolderLocked(srcSpec, hashFile, cSrc, cDst, newSizeBytes, newModifiedMs)
                } else false
                if (!dbFile.isFile) {
                    val cached = store.webpMemory.get(srcSpec.folderKey, cSrc, -1L, 0L)
                    if (cached != null) {
                        store.webpMemory.remove(srcSpec.folderKey, cSrc)
                        store.webpMemory.put(dstSpec.folderKey, cDst, newSizeBytes, newModifiedMs.coerceAtLeast(0L), cached)
                        return@withLock true
                    }
                    return@withLock hashMoved
                }
                val current = store.loadIndexIfFresh(srcSpec.folderKey, dbFile) ?: return@withLock hashMoved
                val rec = current.entries[cSrc] ?: return@withLock hashMoved
                val updatedMap = LinkedHashMap<String, PackV2IndexEntry>(current.entries)
                updatedMap.remove(cSrc)
                var deadBytes = current.footer.deadBytes.toLong()
                updatedMap.remove(cDst)?.let { overwritten -> deadBytes += overwritten.blobLength.toLong() }
                val effSize = if (newSizeBytes >= 0L) newSizeBytes else rec.sourceSizeBytes
                val effMtime = if (newModifiedMs > 0L) newModifiedMs else rec.sourceModifiedMs
                updatedMap[cDst] = rec.copy(fileName = cDst, sourceSizeBytes = effSize, sourceModifiedMs = effMtime)
                val deadInt = deadBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val newTail = FolderThumbPackCodec.encodeIndexAndFooter(updatedMap.values, current.footer.indexOffset, deadInt)
                val projected = current.footer.indexOffset + newTail.size.toLong()
                val tmpFile = File(mirroredDir, MirroredThumbDbStore.DB_TMP_FILE_NAME)
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                if (MirroredThumbDbHelpers.shouldAutoCompact(deadBytes, projected)) {
                    ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                    compactEntriesOnlyLocked(dbFile, tmpFile, updatedMap.values)
                } else {
                    RandomAccessFile(dbFile, "rw").use { raf ->
                        raf.seek(current.footer.indexOffset)
                        raf.write(newTail)
                        raf.setLength(projected)
                    }
                }
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                store.indexCache.remove(srcSpec.folderKey)
                store.loadIndexIfFresh(srcSpec.folderKey, dbFile)
                store.webpMemory.get(srcSpec.folderKey, cSrc, -1L, 0L)?.let { bytes ->
                    store.webpMemory.remove(srcSpec.folderKey, cSrc)
                    store.webpMemory.put(dstSpec.folderKey, cDst, effSize, effMtime, bytes)
                }
                true
            }
        }

        val hashMoved = store.hashListStore.migrateCrossFolderMove(
            srcSpec = srcSpec,
            dstSpec = dstSpec,
            srcName = cSrc,
            dstName = cDst,
            newSizeBytes = newSizeBytes,
            newModifiedMs = newModifiedMs,
        )
        val srcDb = store.resolveDbFile(srcSpec)
        var sliceBytes: ByteArray? = store.webpMemory.get(srcSpec.folderKey, cSrc, -1L, 0L)
        var width = 0
        var height = 0
        var format = ThumbPackFormatCode.WEBP
        var recSize = newSizeBytes
        var recMtime = newModifiedMs
        if (srcDb != null && srcDb.isFile) {
            val mutex = store.lockForDbFile(srcDb)
            mutex.withLock {
                val idx = store.loadIndexIfFresh(srcSpec.folderKey, srcDb)
                val rec = idx?.entries?.get(cSrc)
                if (rec != null) {
                    if (sliceBytes == null) sliceBytes = readSlicePositional(srcDb, rec.blobOffset, rec.blobLength)
                    width = rec.width
                    height = rec.height
                    format = rec.format
                    if (recSize < 0L) recSize = rec.sourceSizeBytes
                    if (recMtime <= 0L) recMtime = rec.sourceModifiedMs
                }
            }
        }
        val bytes = sliceBytes ?: return@withContext hashMoved
        if (width <= 0 || height <= 0) {
            val dims = FolderThumbPackCodec.parseImageDimensions(bytes) ?: (256 to 256)
            width = dims.first; height = dims.second
        }
        store.upsertEntries(
            dstSpec,
            listOf(PackWriteItem(cDst, recSize, recMtime.coerceAtLeast(0L), width, height, format, bytes))
        )
        store.pruneDeletedEntries(srcSpec, listOf(cSrc))
        true
    }

    private suspend fun mergeMirroredSubtree(
        store: MirroredThumbDbStore,
        srcDir: File,
        dstDir: File,
        srcSpec: MirroredThumbFolderSpec,
        dstSpec: MirroredThumbFolderSpec,
        srcName: String,
        dstName: String,
        root: File
    ): Boolean {
        val srcBaseFolder = ExplorerPathUtils.joinPath(srcSpec.folderPath, srcName)
        val dstBaseFolder = ExplorerPathUtils.joinPath(dstSpec.folderPath, dstName)
        val dirs = ArrayList<File>()
        srcDir.walkTopDown().forEach { f -> if (f.isDirectory) dirs += f }
        for (childSrcDir in dirs) {
            val relFromSrc = childSrcDir.relativeTo(srcDir).path.replace('\\', '/').trim('/')
            val childDstDir = if (relFromSrc.isEmpty()) dstDir else File(dstDir, relFromSrc)
            val childSrcFolderPath = if (relFromSrc.isEmpty()) srcBaseFolder else ExplorerPathUtils.normalizePath("$srcBaseFolder/$relFromSrc")
            val childDstFolderPath = if (relFromSrc.isEmpty()) dstBaseFolder else ExplorerPathUtils.normalizePath("$dstBaseFolder/$relFromSrc")
            val childSrcSpec = srcSpec.copy(folderPath = childSrcFolderPath)
            val childDstSpec = dstSpec.copy(folderPath = childDstFolderPath)

            val srcDbFile = File(childSrcDir, MirroredThumbDbStore.DB_FILE_NAME)
            if (srcDbFile.isFile) {
                val items = store.lockForDbFile(srcDbFile).withLock {
                    val idx = store.loadIndexIfFresh(childSrcSpec.folderKey, srcDbFile)
                    idx?.entries?.values?.mapNotNull { rec ->
                        val slice = readSlicePositional(srcDbFile, rec.blobOffset, rec.blobLength) ?: return@mapNotNull null
                        PackWriteItem(
                            fileName = rec.fileName,
                            sourceSizeBytes = rec.sourceSizeBytes,
                            sourceModifiedMs = rec.sourceModifiedMs,
                            width = rec.width,
                            height = rec.height,
                            format = rec.format,
                            encodedBytes = slice
                        )
                    }.orEmpty()
                }
                if (items.isNotEmpty()) {
                    ensureWritableDir(childDstDir)
                    store.upsertEntries(childDstSpec, items)
                }
            }

            val srcHashFile = File(childSrcDir, MirroredHashListStore.HASH_FILE_NAME)
            if (srcHashFile.isFile) {
                val hashEntries = store.hashListStore.loadFolderEntries(childSrcSpec)
                if (hashEntries.isNotEmpty()) {
                    ensureWritableDir(childDstDir)
                    store.hashListStore.upsertEntries(childDstSpec, hashEntries.values)
                }
            }
            val dstDbFile = File(childDstDir, MirroredThumbDbStore.DB_FILE_NAME)
            if (dstDbFile.isFile || File(childDstDir, MirroredHashListStore.HASH_FILE_NAME).isFile) {
                store.recordSourceMapping(root, dstDbFile, childDstSpec)
            }
        }
        store.deleteSubtree(srcDir)
        return true
    }

    private fun compactEntriesOnlyLocked(
        dbFile: File,
        tmpFile: File,
        survivingEntries: Collection<PackV2IndexEntry>
    ) {
        val rebuilt = ArrayList<PackWriteItem>(survivingEntries.size)
        for (entry in survivingEntries) {
            val slice = readSlicePositional(dbFile, entry.blobOffset, entry.blobLength) ?: continue
            rebuilt.add(
                PackWriteItem(
                    fileName = entry.fileName,
                    sourceSizeBytes = entry.sourceSizeBytes,
                    sourceModifiedMs = entry.sourceModifiedMs,
                    width = entry.width,
                    height = entry.height,
                    format = entry.format,
                    encodedBytes = slice
                )
            )
        }
        writeFileAtomic(dbFile, tmpFile, FolderThumbPackCodec.encodeFullV2(rebuilt))
    }

    private fun isEntryFresh(rec: PackV2IndexEntry, liveSize: Long, liveMtime: Long): Boolean {
        if (liveSize >= 0L && rec.sourceSizeBytes >= 0L && rec.sourceSizeBytes != liveSize) return false
        if (liveMtime > 0L && rec.sourceModifiedMs > 0L && abs(rec.sourceModifiedMs - liveMtime) > TIMESTAMP_TOLERANCE_MS) {
            return false
        }
        return true
    }

    fun computeOverviewStats(store: MirroredThumbDbStore): ThumbsDbOverviewStats {
        val root = store.resolveEffectiveRootDir()
        var totalDbs = 0
        var totalBytes = 0L
        var totalHashFiles = 0
        var totalHashBytes = 0L
        var totalFullHashes = 0
        var totalSampleOnlyHashes = 0
        val branchMap = LinkedHashMap<String, LongArray>()
        if (root.isDirectory) {
            root.walkTopDown().forEach { f ->
                if (!f.isFile) return@forEach
                val isDb = f.name.equals(MirroredThumbDbStore.DB_FILE_NAME, ignoreCase = true)
                val isHash = MirroredHashListStore.isHashListFileName(f.name)
                if (!isDb && !isHash) return@forEach
                val sz = f.length().coerceAtLeast(0L)
                val rel = relativeFromRoot(root, f).orEmpty()
                val branch = rel.substringBefore(File.separatorChar).substringBefore('/').ifBlank { "Other" }
                val acc = branchMap.getOrPut(branch) { LongArray(4) }
                if (isDb) {
                    totalDbs++
                    totalBytes += sz
                    acc[0]++
                    acc[1] += sz
                } else {
                    totalHashFiles++
                    totalHashBytes += sz
                    acc[2]++
                    acc[3] += sz
                    val hs = store.hashListStore.inspectHashFile(f)
                    totalFullHashes += hs.fullHashCount
                    totalSampleOnlyHashes += hs.sampleOnlyHashCount
                }
            }
        }
        val branches = branchMap.entries
            .sortedByDescending { it.value[1] + it.value[3] }
            .map { (name, acc) ->
                ThumbsDbBranchSummary(name, File(root, name).absolutePath, acc[0].toInt(), acc[1], acc[2].toInt(), acc[3])
            }
        return ThumbsDbOverviewStats(
            rootPath = root.absolutePath,
            totalDatabases = totalDbs,
            totalBytes = totalBytes,
            branches = branches,
            totalHashFiles = totalHashFiles,
            totalHashBytes = totalHashBytes,
            totalFullHashes = totalFullHashes,
            totalSampleOnlyHashes = totalSampleOnlyHashes,
        )
    }

    suspend fun migrateToNewRoot(store: MirroredThumbDbStore, newRootDir: File): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val oldRoot = store.resolveEffectiveRootDir()
            require(ensureWritableDir(newRootDir)) { "Selected Thumbnails folder is not writable: ${newRootDir.absolutePath}" }
            ensureNomediaFile(newRootDir)
            if (oldRoot.canonicalPathSafe().equals(newRootDir.canonicalPathSafe(), ignoreCase = true)) {
                return@runCatching 0
            }
            var movedCount = 0
            oldRoot.walkTopDown().forEach { src ->
                if (src == oldRoot) return@forEach
                val rel = relativeFromRoot(oldRoot, src) ?: return@forEach
                if (src.isFile && (src.name.equals(MirroredThumbDbStore.DB_FILE_NAME, ignoreCase = true) ||
                        MirroredHashListStore.isHashListFileName(src.name) ||
                        src.name == MirroredThumbDbStore.MANIFEST_FILE_NAME)
                ) {
                    val dst = File(newRootDir, rel)
                    dst.parentFile?.mkdirs()
                    java.nio.file.Files.copy(src.toPath(), dst.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    if (src.name.equals(MirroredThumbDbStore.DB_FILE_NAME, ignoreCase = true)) movedCount++
                }
            }
            oldRoot.walkBottomUp().forEach { f ->
                if (f != oldRoot) runCatching { f.delete() }
            }
            store.resetAfterRootMigration(newRootDir)
            movedCount
        }
    }
}
