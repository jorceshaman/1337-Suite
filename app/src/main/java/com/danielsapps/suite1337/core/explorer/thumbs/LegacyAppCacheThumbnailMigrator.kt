package com.danielsapps.suite1337.core.explorer.thumbs

import android.content.Context
import android.provider.MediaStore
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.security.Hashing
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class LegacyMediaTargetRef(
    val mountId: String,
    val absoluteOrVirtualPath: String,
    val fileName: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val contentUriString: String? = null,
    val isRemote: Boolean = false
)

data class LegacyThumbMigrationReport(
    val salvagedLocalCount: Int,
    val salvagedRemoteCount: Int,
    val deletedFilesCount: Int,
    val deletedBytes: Long,
    val skippedAlreadyCompleted: Boolean
)

/**
 * One-time first-boot migrator & unconditional app-cache thumbnail cleaner.
 *
 * Scans legacy thumbnail caches (`smb_thumb_cache`, `smb_thumb_packs`, `gallery_thumb_cache`,
 * `remote_thumb_cache`, `image_cache`, `remote_image_cache`, `coil_cache`, `ffmpeg_thumbs`,
 * `explorer_thumb_cache`, `video_thumbs`) under `cacheDir` and `externalCacheDir` while strictly
 * excluding functional staging folders (`apk_install_staging`, `smart_share`, `incoming_share`,
 * `external_handoff`, `auto_art`, `thumb_pack_fallback`, `apk_icon_cache`, `waveforms`,
 * `media_scratch`, `immich_working_cache`). Salvages valid (`>= 64px`) entries into their target
 * folders' `.1337thumbs.pack` v2 files (deleting source files per flushed batch), clears Coil disk
 * caches, recursively removes all legacy thumbnail caches, and flips the persisted purge flag.
 */
class LegacyAppCacheThumbnailMigrator(
    private val cacheDirs: List<File>,
    private val packStore: UniversalFolderThumbPackStore,
    private val hasCompleted: suspend () -> Boolean,
    private val markCompleted: suspend () -> Unit,
    private val clearCoilDiskCaches: () -> Unit = {},
    private val localMediaIndexProvider: () -> List<LegacyMediaTargetRef> = { emptyList() },
    private val canAccessRemoteLan: () -> Boolean = { true },
    private val allowMobileDataTransfers: suspend () -> Boolean = { true },
    private val isOnMeteredCellular: () -> Boolean = { false },
    private val remoteHostReachable: suspend (String) -> Boolean = { uri -> defaultProbeHost2s(uri) },
    private val remoteBackendProvider: suspend (parentFolderUri: String) -> Pair<String, ThumbPackStorageBackend>? = { null },
    private val normalizer: PremadeThumbNormalizer = PremadeThumbDbSeeder.defaultNormalizer(),
    private val hasActiveTransfers: () -> Boolean = { activeTransferProbe?.invoke() == true },
    private val remoteProbeStartDelayMs: Long = REMOTE_PROBE_START_DELAY_MS,
    private val elapsedSinceColdStartMs: () -> Long = { (System.nanoTime() - COLD_START_NANOS) / 1_000_000L },
    private val delayMs: suspend (Long) -> Unit = { delay(it) }
) {
    private data class PendingSalvage(
        val folderKey: String,
        val parentFolder: String,
        val isRemote: Boolean,
        val localFolderFile: File?,
        val item: PackWriteItem,
        val sourceFiles: List<File>
    )

    suspend fun runIfNeeded(): LegacyThumbMigrationReport = withContext(Dispatchers.IO) {
        if (runCatching { hasCompleted() }.getOrDefault(false)) {
            return@withContext LegacyThumbMigrationReport(0, 0, 0, 0L, skippedAlreadyCompleted = true)
        }

        val mediaTargets = runCatching { localMediaIndexProvider() }.getOrDefault(emptyList())
        val byPathLower = HashMap<String, LegacyMediaTargetRef>(mediaTargets.size * 2)
        val byContentUri = HashMap<String, LegacyMediaTargetRef>(mediaTargets.size)
        val bySha256Key = HashMap<String, LegacyMediaTargetRef>(mediaTargets.size * 2)
        mediaTargets.forEach { ref ->
            val norm = ExplorerPathUtils.normalizePath(ref.absoluteOrVirtualPath)
            byPathLower[ref.absoluteOrVirtualPath.lowercase(Locale.US)] = ref
            byPathLower["file://$norm".lowercase(Locale.US)] = ref
            byPathLower[norm.lowercase(Locale.US)] = ref
            ref.contentUriString?.let { byContentUri[it] = ref }
            val shaFull = sha256Hex("${ref.mountId}|$norm|${ref.sizeBytes}|${ref.modifiedMs}")
            bySha256Key[shaFull] = ref
            bySha256Key[Hashing.sha256Hex(ref.absoluteOrVirtualPath)] = ref
            ref.contentUriString?.let { bySha256Key[Hashing.sha256Hex(it)] = ref }
            // Also index short 16-hex prefixes used by ffmpeg_thumbs
            bySha256Key[Hashing.sha256Hex(ref.absoluteOrVirtualPath, 16)] = ref
        }

        val pendingByFolder = LinkedHashMap<String, MutableList<PendingSalvage>>()
        var salvagedLocal = 0
        var salvagedRemote = 0
        var deletedFiles = 0
        var deletedBytes = 0L

        fun enqueueSalvage(targetUriOrPath: String, rawBytes: ByteArray, sourceFiles: List<File>, explicitRef: LegacyMediaTargetRef? = null) {
            if (rawBytes.size < 32) return
            val dims = FolderThumbPackCodec.parseImageDimensions(rawBytes) ?: return
            if (dims.first < MIN_SALVAGE_PX || dims.second < MIN_SALVAGE_PX) return
            val normalized = normalizer.normalize(rawBytes, 256) ?: return
            val (encoded, normDims) = normalized
            val format = when {
                FolderThumbPackCodec.isWebpBytes(encoded) -> ThumbPackFormatCode.WEBP
                encoded.size >= 4 && (encoded[0].toInt() and 0xFF) == 0x89 -> ThumbPackFormatCode.PNG
                else -> ThumbPackFormatCode.JPEG
            }

            val ref = explicitRef
                ?: byContentUri[targetUriOrPath]
                ?: byPathLower[targetUriOrPath.lowercase(Locale.US)]
                ?: byPathLower[stripFileScheme(targetUriOrPath).lowercase(Locale.US)]
                ?: synthRefFromUri(targetUriOrPath)
                ?: return

            val isRemote = ref.isRemote || isRemoteScheme(ref.absoluteOrVirtualPath)
            val normPath = if (isRemote) ref.absoluteOrVirtualPath else stripFileScheme(ref.absoluteOrVirtualPath)
            val parent = if (isRemote) {
                val idx = normPath.lastIndexOf('/')
                if (idx <= 0) return else normPath.substring(0, idx)
            } else {
                File(normPath).parent ?: return
            }
            val localDir = if (!isRemote) File(parent) else null
            val folderKey = if (isRemote) "${ref.mountId}::$parent" else "local::$parent"
            val item = PackWriteItem(
                fileName = ref.fileName,
                sourceSizeBytes = ref.sizeBytes,
                sourceModifiedMs = ref.modifiedMs,
                width = normDims.first.coerceIn(1, 4096),
                height = normDims.second.coerceIn(1, 4096),
                format = format,
                encodedBytes = encoded
            )
            pendingByFolder.getOrPut(folderKey) { ArrayList() }
                .add(PendingSalvage(folderKey, parent, isRemote, localDir, item, sourceFiles))
        }

        val scanRoots = cacheDirs.distinctBy { it.absolutePath }.filter { it.exists() && it.isDirectory }
        for (root in scanRoots) {
            for (dirName in LEGACY_THUMB_DIR_NAMES) {
                if (dirName in EXCLUDED_NON_THUMB_DIRS) continue
                val legacyDir = File(root, dirName)
                if (!legacyDir.exists() || !legacyDir.isDirectory) continue
                when (dirName) {
                    "smb_thumb_cache", "explorer_thumb_cache", "video_thumbs", "ffmpeg_thumbs" ->
                        scanStructuredThumbDir(legacyDir, bySha256Key, ::enqueueSalvage)
                    "smb_thumb_packs" ->
                        scanLegacyPackDir(legacyDir, ::enqueueSalvage)
                    else ->
                        scanCoilDiskLruCacheDir(legacyDir, byPathLower, byContentUri, bySha256Key, ::enqueueSalvage)
                }
            }
        }

        // Flush salvaged entries per folder; delete source files immediately after each batch flushes
        val allowMobile = runCatching { allowMobileDataTransfers() }.getOrDefault(false)
        val onMetered = runCatching { isOnMeteredCellular() }.getOrDefault(false)
        val lanGranted = runCatching { canAccessRemoteLan() }.getOrDefault(false)
        val hostReachabilityCache = HashMap<String, Boolean>()

        for ((folderKey, batch) in pendingByFolder) {
            if (batch.isEmpty()) continue
            val sample = batch.first()
            val flushed = if (!sample.isRemote) {
                val dir = sample.localFolderFile
                if (dir != null && dir.isDirectory && dir.canWrite()) {
                    val outcome = packStore.appendBatch(
                        folderKey = folderKey,
                        backend = LocalFolderThumbPackBackend(dir),
                        items = batch.map { it.item }
                    )
                    if (outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_APPENDED ||
                        outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_WRITTEN ||
                        outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_COMPACTED
                    ) {
                        salvagedLocal += batch.size
                        true
                    } else false
                } else false
            } else {
                val canTryNetwork = (!onMetered || allowMobile)
                val isLan = isLikelyLanUri(sample.parentFolder)
                val allowed = canTryNetwork && (!isLan || lanGranted)
                if (allowed) {
                    awaitRemoteProbeWindow()
                    val hostKey = extractHostPortKey(sample.parentFolder)
                    val reachable = hostReachabilityCache.getOrPut(hostKey) {
                        try { remoteHostReachable(sample.parentFolder) } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { false }
                    }
                    if (reachable) {
                        val resolved = runCatching { remoteBackendProvider(sample.parentFolder) }.getOrNull()
                        if (resolved != null && !resolved.second.isReadOnlyMount) {
                            val outcome = packStore.appendBatch(resolved.first, resolved.second, batch.map { it.item })
                            if (outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_APPENDED ||
                                outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_WRITTEN ||
                                outcome == UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_COMPACTED
                            ) {
                                salvagedRemote += batch.size
                                true
                            } else false
                        } else false
                    } else false
                } else false
            }
            if (flushed) {
                batch.forEach { p ->
                    p.sourceFiles.forEach { src ->
                        if (src.isFile) {
                            val len = src.length().coerceAtLeast(0L)
                            if (runCatching { src.delete() }.getOrDefault(false)) {
                                deletedFiles++
                                deletedBytes += len
                            }
                        }
                    }
                }
            }
        }

        // Unconditional Coil disk-cache clear + recursive deletion of all legacy thumbnail dirs
        runCatching { clearCoilDiskCaches() }
        for (root in scanRoots) {
            for (dirName in LEGACY_THUMB_DIR_NAMES) {
                if (dirName in EXCLUDED_NON_THUMB_DIRS) continue
                val legacyDir = File(root, dirName)
                if (!legacyDir.exists()) continue
                val (files, bytes) = countAndDeleteRecursive(legacyDir)
                deletedFiles += files
                deletedBytes += bytes
            }
        }

        runCatching { markCompleted() }
        LegacyThumbMigrationReport(
            salvagedLocalCount = salvagedLocal,
            salvagedRemoteCount = salvagedRemote,
            deletedFilesCount = deletedFiles,
            deletedBytes = deletedBytes,
            skippedAlreadyCompleted = false
        )
    }

    /**
     * Keeps startup salvage out of the way of user transfers: remote SMB/SFTP/WebDAV probes wait
     * until [REMOTE_PROBE_START_DELAY_MS] after cold start and are suspended while
     * `UnifiedTransferRegistry` reports any active transfer (SMB credit / socket headroom).
     */
    private suspend fun awaitRemoteProbeWindow() {
        RemoteProbeGate(
            startDelayMs = remoteProbeStartDelayMs,
            elapsedSinceColdStartMs = elapsedSinceColdStartMs,
            hasActiveTransfers = hasActiveTransfers,
            delayMs = delayMs
        ).await()
    }

    private fun scanStructuredThumbDir(
        dir: File,
        bySha256: Map<String, LegacyMediaTargetRef>,
        enqueue: (String, ByteArray, List<File>, LegacyMediaTargetRef?) -> Unit
    ) {
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (!file.isFile) continue
            val lower = file.name.lowercase(Locale.US)
            if (lower.endsWith(".meta") || lower.endsWith(".tmp")) continue
            val stem = file.name.substringBeforeLast('.')
            val metaFile = File(dir, "$stem.meta")
            if (metaFile.isFile) {
                val metaText = runCatching { metaFile.readText(StandardCharsets.UTF_8).trim() }.getOrNull().orEmpty()
                val parts = metaText.split('\t')
                if (parts.isNotEmpty() && parts[0].isNotBlank()) {
                    val uriOrPath = parts[0]
                    val size = parts.getOrNull(1)?.toLongOrNull() ?: -1L
                    val mtime = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
                    val ref = synthRefFromUri(uriOrPath, size, mtime)
                    enqueue(uriOrPath, bytes, listOf(file, metaFile), ref)
                    continue
                }
            }
            val matched = bySha256[stem.lowercase(Locale.US)]
                ?: bySha256[stem.substringBefore('_').lowercase(Locale.US)]
            if (matched != null) {
                val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
                enqueue(matched.absoluteOrVirtualPath, bytes, listOf(file), matched)
            }
        }
    }

    private fun scanLegacyPackDir(
        dir: File,
        enqueue: (String, ByteArray, List<File>, LegacyMediaTargetRef?) -> Unit
    ) {
        val sub = File(dir, "packs").takeIf { it.isDirectory } ?: dir
        sub.listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            val meta = File(f.parentFile, "${f.name}.meta")
            if (!meta.isFile) return@forEach
            val folderUri = runCatching { meta.readText(StandardCharsets.UTF_8).trim() }.getOrNull().orEmpty()
            if (folderUri.isBlank()) return@forEach
            val raw = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
            val parsed = runCatching { SmbThumbnailPackCache.decodePack(raw) }.getOrNull() ?: return@forEach
            parsed.entries.values.forEach { e ->
                val full = if (folderUri.endsWith("/")) "$folderUri${e.fileName}" else "$folderUri/${e.fileName}"
                val ref = synthRefFromUri(full, e.sourceSizeBytes, e.sourceLastModifiedMs)
                enqueue(full, e.encodedBytes, listOf(f, meta), ref)
            }
        }
    }

    private fun scanCoilDiskLruCacheDir(
        dir: File,
        byPathLower: Map<String, LegacyMediaTargetRef>,
        byContentUri: Map<String, LegacyMediaTargetRef>,
        bySha256: Map<String, LegacyMediaTargetRef>,
        enqueue: (String, ByteArray, List<File>, LegacyMediaTargetRef?) -> Unit
    ) {
        val journal = File(dir, "journal")
        if (!journal.isFile) return
        val lines = runCatching { journal.readLines(StandardCharsets.UTF_8) }.getOrDefault(emptyList())
        for (line in lines) {
            if (!line.startsWith("CLEAN ")) continue
            val tokens = line.split(' ')
            if (tokens.size < 2) continue
            val diskKey = tokens[1].trim()
            if (diskKey.isBlank()) continue
            val bodyFile = File(dir, "$diskKey.1").takeIf { it.isFile }
                ?: File(dir, "$diskKey.0").takeIf { it.isFile }
                ?: continue
            val metaFile = File(dir, "$diskKey.0").takeIf { it.isFile && it != bodyFile }
            val keyCandidate = metaFile?.let { extractUriFromMetadataFile(it) }
                ?: extractUriFromString(diskKey)
            val matchedRef = keyCandidate?.let { byContentUri[it] ?: byPathLower[it.lowercase(Locale.US)] ?: byPathLower[stripFileScheme(it).lowercase(Locale.US)] }
                ?: bySha256[diskKey.lowercase(Locale.US)]
            val finalUri = matchedRef?.absoluteOrVirtualPath ?: keyCandidate ?: continue
            val bytes = runCatching { bodyFile.readBytes() }.getOrNull() ?: continue
            val srcList = listOfNotNull(bodyFile, metaFile)
            enqueue(finalUri, bytes, srcList, matchedRef)
        }
    }

    private fun extractUriFromMetadataFile(file: File): String? = runCatching {
        val raw = file.readBytes()
        val text = String(raw, 0, minOf(raw.size, 4096), StandardCharsets.UTF_8)
        extractUriFromString(text)
    }.getOrNull()

    private fun extractUriFromString(text: String): String? {
        URI_PATTERN.find(text)?.value?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun synthRefFromUri(raw: String, sizeBytes: Long = -1L, mtimeMs: Long = 0L): LegacyMediaTargetRef? {
        val clean = raw.trim()
        if (clean.isBlank()) return null
        val isRemote = isRemoteScheme(clean)
        val leaf = clean.substringBefore('?').substringBefore('#').replace('\\', '/').substringAfterLast('/')
        if (leaf.isBlank() || ThumbPackSelfWriteGuard.isPackFileName(leaf)) return null
        val mountId = if (isRemote) clean.substringBefore("://").lowercase(Locale.US) else "local"
        return LegacyMediaTargetRef(mountId, clean, leaf, sizeBytes, mtimeMs, isRemote = isRemote)
    }

    private fun countAndDeleteRecursive(root: File): Pair<Int, Long> {
        var files = 0
        var bytes = 0L
        if (root.isDirectory) {
            root.listFiles()?.forEach { child ->
                val (f, b) = countAndDeleteRecursive(child)
                files += f; bytes += b
            }
        } else if (root.isFile) {
            files = 1
            bytes = root.length().coerceAtLeast(0L)
        }
        runCatching { root.delete() }
        return files to bytes
    }

    companion object {
        const val MIN_SALVAGE_PX = 64
        const val REMOTE_PROBE_START_DELAY_MS = 6_000L
        const val ACTIVE_TRANSFER_RECHECK_MS = 2_000L
        private val COLD_START_NANOS = System.nanoTime()

        /** Installed by `UnifiedTransferRegistry.start()`; true while any transfer is active. */
        @Volatile
        var activeTransferProbe: (() -> Boolean)? = null

        private const val HOST_PROBE_TIMEOUT_MS = 2_000

        val LEGACY_THUMB_DIR_NAMES = listOf(
            "smb_thumb_cache",
            "smb_thumb_packs",
            "gallery_thumb_cache",
            "remote_thumb_cache",
            "image_cache",
            "remote_image_cache",
            "coil_cache",
            "ffmpeg_thumbs",
            "explorer_thumb_cache",
            "video_thumbs"
        )

        val EXCLUDED_NON_THUMB_DIRS = setOf(
            "apk_install_staging",
            "smart_share",
            "incoming_share",
            "external_handoff",
            "auto_art",
            "thumb_pack_fallback",
            "apk_icon_cache",
            "waveforms",
            "media_scratch",
            "immich_working_cache"
        )

        private val URI_PATTERN = Regex(
            "(?:file:///[^\\s\\u0000\"']+|content://media/[^\\s\\u0000\"']+|smb://[^\\s\\u0000\"']+|sftp://[^\\s\\u0000\"']+|webdav://[^\\s\\u0000\"']+|/storage/[^\\s\\u0000\"']+)"
        )

        private fun isRemoteScheme(uri: String): Boolean =
            uri.startsWith("smb://", true) || uri.startsWith("sftp://", true) ||
                uri.startsWith("ftps://", true) || uri.startsWith("webdav://", true)

        private fun stripFileScheme(uri: String): String =
            if (uri.startsWith("file://", true)) uri.removePrefix("file://").substringBefore('?') else uri

        private fun isLikelyLanUri(raw: String): Boolean {
            val host = runCatching { URI(raw).host }.getOrNull().orEmpty()
            return host.endsWith(".local", true) || host.startsWith("192.168.") ||
                host.startsWith("10.") || host.startsWith("172.") || !host.contains('.')
        }

        private fun extractHostPortKey(raw: String): String {
            val u = runCatching { URI(raw) }.getOrNull() ?: return raw
            val port = if (u.port > 0) u.port else when (u.scheme?.lowercase(Locale.US)) {
                "smb" -> 445; "sftp" -> 22; "ftps" -> 21; "https" -> 443; else -> 80
            }
            return "${u.host.orEmpty()}:$port"
        }

        private fun defaultProbeHost2s(raw: String): Boolean = runCatching {
            val u = URI(raw)
            val host = u.host?.takeIf { it.isNotBlank() } ?: return@runCatching false
            val port = if (u.port > 0) u.port else when (u.scheme?.lowercase(Locale.US)) {
                "smb" -> 445; "sftp" -> 22; "ftps" -> 21; "https" -> 443; else -> 80
            }
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), HOST_PROBE_TIMEOUT_MS)
                true
            }
        }.getOrDefault(false)

        private fun sha256Hex(raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(StandardCharsets.UTF_8))
            return buildString(digest.size * 2) {
                digest.forEach { b ->
                    append(((b.toInt() shr 4) and 0xF).toString(16))
                    append((b.toInt() and 0xF).toString(16))
                }
            }
        }

        fun buildAndroidMediaStoreRefs(context: Context): List<LegacyMediaTargetRef> {
            val refs = ArrayList<LegacyMediaTargetRef>()
            val uris = listOf(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            )
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            uris.forEach { base ->
                runCatching {
                    context.contentResolver.query(base, proj, null, null, null)?.use { c ->
                        val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
                        val dataCol = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                        val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val modCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        while (c.moveToNext()) {
                            val data = if (dataCol >= 0) c.getString(dataCol) else null
                            if (data.isNullOrBlank()) continue
                            val id = if (idCol >= 0) c.getLong(idCol) else -1L
                            val name = (if (nameCol >= 0) c.getString(nameCol) else null) ?: File(data).name
                            val size = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                            val modMs = if (modCol >= 0) c.getLong(modCol) * 1000L else 0L
                            val contentUri = if (id >= 0L) "$base/$id" else null
                            refs.add(LegacyMediaTargetRef("local", data, name, size, modMs, contentUri, isRemote = false))
                        }
                    }
                }
            }
            return refs
        }

        fun hasLanPermission(context: Context): Boolean =
            LocalNetworkPermissionCoordinator.isGranted(context)

        suspend fun runAndroidStartupMigration(
            appContext: Context,
            packStore: UniversalFolderThumbPackStore,
            hasCompleted: suspend () -> Boolean,
            markCompleted: suspend () -> Unit,
            clearCoilDiskCaches: () -> Unit,
            allowMobileDataTransfers: suspend () -> Boolean,
            isOnMeteredCellular: () -> Boolean,
            remoteBackendProvider: suspend (String) -> Pair<String, ThumbPackStorageBackend>?
        ): LegacyThumbMigrationReport = LegacyAppCacheThumbnailMigrator(
            cacheDirs = listOfNotNull(appContext.cacheDir, appContext.externalCacheDir),
            packStore = packStore,
            hasCompleted = hasCompleted,
            markCompleted = markCompleted,
            clearCoilDiskCaches = clearCoilDiskCaches,
            localMediaIndexProvider = { buildAndroidMediaStoreRefs(appContext) },
            canAccessRemoteLan = { hasLanPermission(appContext) },
            allowMobileDataTransfers = allowMobileDataTransfers,
            isOnMeteredCellular = isOnMeteredCellular,
            remoteBackendProvider = remoteBackendProvider
        ).runIfNeeded()
    }
}
