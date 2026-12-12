package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.LocalFolderThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.LocalPremadeSidecarReader
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.PremadeSidecarReader
import com.danielsapps.suite1337.core.explorer.thumbs.PremadeThumbDbSeeder
import com.danielsapps.suite1337.core.explorer.thumbs.SmbFolderThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackStorageBackend
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * Helper used by [SmbThumbnailFolderScheduler] and local Explorer directory warmers to:
 * 1. Seed `.1337thumbs.pack` v2 from pre-made folder DBs (`Thumbs.db`, `ehthumbs.db`,
 *    Synology `@eaDir`, QNAP `.@__thumb`, `.thumbnails`) before decoding source media; and
 * 2. Flush generated thumbnail batches of `50` items (`V2_APPEND_BATCH_SIZE`) directly via
 *    [UniversalFolderThumbPackStore] EOF append (never accumulating in app `cacheDir`).
 */
object SmbFolderThumbPackCoordinator {
    suspend fun seedFolderIfHinted(
        seeder: PremadeThumbDbSeeder?,
        packStore: UniversalFolderThumbPackStore?,
        mountId: String,
        normFolder: String,
        nodes: List<ExplorerNode>,
        alreadyIndexedNames: Set<String>,
        packBackend: ThumbPackStorageBackend,
        sidecarReader: PremadeSidecarReader
    ): Int {
        if (seeder == null || packStore == null) return 0
        val hints = FolderAuxSidecarHintsRegistry.get(mountId, normFolder) ?: return 0
        if (!hints.hasAnyThumbSource) return 0
        val folderKey = "$mountId::$normFolder"
        return try {
            seeder.seedFolder(
                folderKey = folderKey,
                folderNodes = nodes,
                hints = hints,
                sidecarReader = sidecarReader,
                packBackend = packBackend,
                alreadyIndexedNames = alreadyIndexedNames
            ).seededCount
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            0
        }
    }

    suspend fun flushV2Batch(
        packStore: UniversalFolderThumbPackStore,
        mountId: String,
        normFolder: String,
        backend: ThumbPackStorageBackend,
        entries: List<ThumbEntry>
    ): Boolean {
        if (entries.isEmpty()) return true
        val folderKey = "$mountId::$normFolder"
        val items = entries.map { e ->
            PackWriteItem(
                fileName = e.fileName,
                sourceSizeBytes = e.sourceSizeBytes,
                sourceModifiedMs = e.sourceLastModifiedMs,
                width = e.width,
                height = e.height,
                format = ThumbPackFormatCode.fromCode(e.format.code),
                encodedBytes = e.encodedBytes
            )
        }
        val outcome = packStore.appendBatch(folderKey, backend, items)
        return outcome != UniversalFolderThumbPackStore.WriteOutcome.FAILED
    }

    fun localBackendsFor(folderPath: String): Pair<ThumbPackStorageBackend, PremadeSidecarReader> {
        val dir = File(folderPath)
        return LocalFolderThumbPackBackend(dir) to LocalPremadeSidecarReader(dir)
    }

    fun smbSidecarReader(smbClient: SmbStorageClient, normFolder: String): PremadeSidecarReader =
        object : PremadeSidecarReader {
            override suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray? {
                val fullPath = if (normFolder == "/") "/$relativePath" else "$normFolder/$relativePath"
                return runCatching {
                    smbClient.readSmallShareFile(fullPath, maxBytes = maxBytes)
                }.getOrNull()
            }

            override suspend fun listSubdirNames(relativeDirPath: String): List<String> {
                val fullPath = if (normFolder == "/") "/$relativeDirPath" else "$normFolder/$relativeDirPath"
                return runCatching {
                    smbClient.listDirectory(fullPath, includeHidden = true).map { it.name }
                }.getOrDefault(emptyList())
            }
        }

    fun smbBackendFor(smbClient: SmbStorageClient, normFolder: String): ThumbPackStorageBackend =
        SmbFolderThumbPackBackend(smbClient, normFolder)
}
