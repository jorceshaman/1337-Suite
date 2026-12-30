package com.danielsapps.suite1337.core.explorer.fs

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

/**
 * Throttles live directory-scan item-count callbacks to emit every [itemInterval] entries or every
 * [timeIntervalMs] milliseconds (`SystemClock.elapsedRealtime()` on Android, `System.nanoTime()`
 * fallback on pure JVM unit tests) so 20k+ folders emit ~15–25 lightweight integer updates.
 */
class ExplorerScanProgressThrottler(
    private val onScanProgress: ((foundCount: Int) -> Unit)?,
    private val itemInterval: Int = DEFAULT_ITEM_INTERVAL,
    private val timeIntervalMs: Long = DEFAULT_TIME_INTERVAL_MS,
    private val clockMs: () -> Long = ::defaultElapsedRealtimeMs
) {
    private var lastEmitCount: Int = 0
    private var lastEmitTimeMs: Long = if (onScanProgress != null) clockMs() else 0L

    fun onItemDiscovered(totalFoundCount: Int) {
        val cb = onScanProgress ?: return
        if (totalFoundCount <= 0 || totalFoundCount <= lastEmitCount) return
        val nowMs = clockMs()
        val itemsDelta = totalFoundCount - lastEmitCount
        val elapsedMs = nowMs - lastEmitTimeMs
        if (itemsDelta >= itemInterval || elapsedMs >= timeIntervalMs) {
            lastEmitCount = totalFoundCount
            lastEmitTimeMs = nowMs
            cb(totalFoundCount)
        }
    }

    fun flushFinal(totalFoundCount: Int) {
        val cb = onScanProgress ?: return
        if (totalFoundCount > lastEmitCount || (totalFoundCount == 0 && lastEmitCount == 0)) {
            lastEmitCount = totalFoundCount
            lastEmitTimeMs = clockMs()
            cb(totalFoundCount)
        }
    }

    companion object {
        const val DEFAULT_ITEM_INTERVAL = 200
        const val DEFAULT_TIME_INTERVAL_MS = 120L

        fun defaultElapsedRealtimeMs(): Long {
            val androidClock = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
            return if (androidClock > 0L) androidClock else (System.nanoTime() / 1_000_000L)
        }
    }
}

/**
 * File, folder, and logical byte telemetry returned by server-side or same-volume
 * `moveOnServerWithStats` / `copyOnServerWithStats` operations.
 */
data class ServerTransferStats(
    val supported: Boolean,
    val filesProcessed: Int = 0,
    val foldersProcessed: Int = 0,
    val logicalBytesProcessed: Long = 0L,
    val countTruncatedByBudget: Boolean = false
) {
    val hasWork: Boolean get() = filesProcessed > 0 || foldersProcessed > 0

    companion object {
        val UNSUPPORTED = ServerTransferStats(supported = false)
    }
}

data class ServerTransferResult(
    val node: ExplorerNode?,
    val stats: ServerTransferStats
) {
    val supported: Boolean get() = stats.supported && node != null

    companion object {
        val UNSUPPORTED = ServerTransferResult(null, ServerTransferStats.UNSUPPORTED)
    }
}

typealias ServerTransferProgressCallback =
    (filesDone: Int, foldersDone: Int, bytesDone: Long, currentItemName: String) -> Unit

/**
 * Suspending, stream-safe filesystem abstraction implemented uniformly across local storage,
 * Storage Access Framework (`DocumentFile`) trees, and future Explorer providers.
 */
interface ExplorerFileSystem {
    val mountId: String
    val displayName: String
    val providerType: ExplorerProviderType
    val rootPath: String

    suspend fun listDirectory(path: String, includeHidden: Boolean = true): List<ExplorerNode>

    suspend fun listDirectory(
        path: String,
        includeHidden: Boolean = true,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> = listDirectory(path, includeHidden).also { nodes ->
        onScanProgress?.invoke(nodes.size)
    }

    suspend fun list(
        path: String,
        includeHidden: Boolean = true,
        onScanProgress: ((foundCount: Int) -> Unit)? = null
    ): List<ExplorerNode> = listDirectory(path, includeHidden, onScanProgress)

    suspend fun stat(path: String): ExplorerNode?

    suspend fun openInputStream(path: String): InputStream

    suspend fun openOutputStream(
        path: String,
        mimeType: String = "application/octet-stream",
        append: Boolean = false
    ): OutputStream

    suspend fun openRandomAccess(path: String): ExplorerRandomAccess

    suspend fun createDirectory(parentPath: String, name: String): ExplorerNode

    suspend fun rename(path: String, newName: String): ExplorerNode

    suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        move: Boolean = false,
        overwrite: Boolean = false,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExplorerNode

    suspend fun delete(path: String, recursive: Boolean = true): Boolean

    suspend fun deleteBatch(
        paths: List<String>,
        recursive: Boolean = true
    ): Int {
        var deleted = 0
        for (p in paths) {
            if (delete(p, recursive)) deleted++
        }
        return deleted
    }

    /** True when the remote mount supports 1-packet server-side `.1337trash` moves. */
    val supportsServerTrash: Boolean
        get() = false

    /**
     * Zero-download server-side move fast-path. Returns the resulting [ExplorerNode] when the
     * move succeeded entirely on the server, or `null` to fall back to client stream copy+delete.
     */
    suspend fun moveOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false
    ): ExplorerNode? = null

    /**
     * Optional directory-kind hint variant of [moveOnServer] so SMB implementations can skip an
     * extra `getFileInformation` round-trip when `ExplorerEntry.isDirectory` is already known.
     */
    suspend fun moveOnServerWithHint(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null
    ): ExplorerNode? = moveOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite)

    /**
     * Zero-download server-side copy fast-path. Returns the resulting [ExplorerNode] when the
     * copy succeeded entirely on the server, or `null` to fall back to client stream copy.
     */
    suspend fun copyOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExplorerNode? = null

    /**
     * Telemetry-rich server-side move fast-path returning exact/bounded file, folder, and logical
     * byte counts without forcing recursive directory listings when [sourceIsDirectory] is true.
     */
    suspend fun moveOnServerWithStats(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null,
        sourceSizeBytesHint: Long = 0L,
        onProgress: ServerTransferProgressCallback? = null
    ): ServerTransferResult {
        val preSize = if (sourceIsDirectory != true && sourceSizeBytesHint <= 0L) {
            runCatching { sourceFs.stat(sourcePath)?.sizeBytes ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        val node = moveOnServerWithHint(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite,
            sourceIsDirectory = sourceIsDirectory
        ) ?: return ServerTransferResult.UNSUPPORTED
        return if (node.isDirectory) {
            val bytes = maxOf(node.sizeBytes, sourceSizeBytesHint).coerceAtLeast(0L)
            onProgress?.invoke(0, 1, bytes, node.name)
            ServerTransferResult(
                node = node,
                stats = ServerTransferStats(
                    supported = true,
                    filesProcessed = 0,
                    foldersProcessed = 1,
                    logicalBytesProcessed = bytes
                )
            )
        } else {
            val bytes = maxOf(node.sizeBytes, sourceSizeBytesHint, preSize).coerceAtLeast(0L)
            onProgress?.invoke(1, 0, bytes, node.name)
            ServerTransferResult(
                node = node,
                stats = ServerTransferStats(
                    supported = true,
                    filesProcessed = 1,
                    foldersProcessed = 0,
                    logicalBytesProcessed = bytes
                )
            )
        }
    }

    /**
     * Telemetry-rich server-side copy fast-path returning file, folder, and logical byte counts.
     */
    suspend fun copyOnServerWithStats(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null,
        sourceSizeBytesHint: Long = 0L,
        onProgress: ServerTransferProgressCallback? = null
    ): ServerTransferResult {
        val preSize = if (sourceIsDirectory != true && sourceSizeBytesHint <= 0L) {
            runCatching { sourceFs.stat(sourcePath)?.sizeBytes ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        var lastCopied = 0L
        val node = copyOnServer(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite
        ) { copied, _ ->
            if (copied > lastCopied) lastCopied = copied
            onProgress?.invoke(
                if (sourceIsDirectory == true) 0 else 1,
                if (sourceIsDirectory == true) 1 else 0,
                lastCopied,
                targetName ?: sourcePath.substringAfterLast('/')
            )
        } ?: return ServerTransferResult.UNSUPPORTED
        val bytes = maxOf(lastCopied, node.sizeBytes, sourceSizeBytesHint, preSize).coerceAtLeast(0L)
        val isDir = node.isDirectory
        return ServerTransferResult(
            node = node,
            stats = ServerTransferStats(
                supported = true,
                filesProcessed = if (isDir) 0 else 1,
                foldersProcessed = if (isDir) 1 else 0,
                logicalBytesProcessed = bytes
            )
        )
    }

    /**
     * Moves [path] to the server-side trash folder (`.1337trash/${epochMs}_${name}`) in one
     * metadata rename operation. Returns `null` if unsupported.
     */
    suspend fun moveToServerTrash(
        path: String,
        epochMs: Long = System.currentTimeMillis()
    ): ExplorerNode? = null

    suspend fun getStorageQuota(): ExplorerStorageQuota?

    suspend fun searchIndexed(
        scopePath: String,
        query: String,
        includeHidden: Boolean = false,
        limit: Int = 300
    ): List<ExplorerNode>? = null

    suspend fun acquireWriteLock(path: String, timeoutSeconds: Int = 1800): String? = null

    suspend fun releaseWriteLock(path: String, lockToken: String) = Unit

    suspend fun saveWithLockAndEtag(
        path: String,
        mimeType: String,
        totalBytes: Long,
        input: InputStream,
        lockToken: String? = null,
        ifMatchEtag: String? = null
    ) {
        openOutputStream(path, mimeType = mimeType, append = false).use { out ->
            input.copyTo(out)
            out.flush()
        }
    }
}

/**
 * Shared stream-safe recursive copy/move implementation across any pair of [ExplorerFileSystem]s.
 */
object ExplorerStreamTransfer {

    private const val DOUBLE_BUFFER_CHUNK_BYTES = 512 * 1024
    private const val DOUBLE_BUFFER_CAPACITY = 4

    private data class StreamChunk(
        val buffer: ByteArray,
        val length: Int
    )

    /**
     * Double-buffered reader/writer pipeline overlapping read I/O (`N+1`) and write I/O (`N`) across
     * heterogeneous mounts (Local ↔ SAF / SMB / SFTP / FTPS / Cloud) while recycling up to 4
     * fixed 128 KiB buffers without unbounded heap churn.
     */
    suspend fun copyStreamDoubleBuffered(
        input: InputStream,
        output: OutputStream,
        chunkSize: Int = DOUBLE_BUFFER_CHUNK_BYTES,
        onDelta: (Long) -> Unit = {}
    ): Long {
        var totalCopied = 0L
        coroutineScope {
            val recyclePool = Channel<ByteArray>(DOUBLE_BUFFER_CAPACITY)
            val filledChannel = Channel<StreamChunk>(
                capacity = DOUBLE_BUFFER_CAPACITY,
                onUndeliveredElement = { chunk -> recyclePool.trySend(chunk.buffer) }
            )

            val readerJob = async(Dispatchers.IO) {
                try {
                    while (true) {
                        ensureActive()
                        val buf = recyclePool.tryReceive().getOrNull() ?: ByteArray(chunkSize)
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read > 0) {
                            filledChannel.send(StreamChunk(buf, read))
                        } else {
                            recyclePool.trySend(buf)
                        }
                    }
                } finally {
                    filledChannel.close()
                }
            }

            try {
                for (chunk in filledChannel) {
                    ensureActive()
                    output.write(chunk.buffer, 0, chunk.length)
                    totalCopied += chunk.length
                    onDelta(chunk.length.toLong())
                    recyclePool.trySend(chunk.buffer)
                }
                output.flush()
                readerJob.await()
            } catch (ce: CancellationException) {
                readerJob.cancel(ce)
                throw ce
            } catch (t: Throwable) {
                readerJob.cancel()
                throw t
            }
        }
        return totalCopied
    }

    suspend fun copyMoveBetweenFileSystems(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetFs: ExplorerFileSystem,
        targetParentPath: String,
        targetName: String? = null,
        move: Boolean = false,
        overwrite: Boolean = false,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExplorerNode {
        coroutineContext.ensureActive()

        val sourceNode = sourceFs.stat(sourcePath)
            ?: throw IOException("Source path does not exist: $sourcePath")

        val cleanName = ExplorerPathUtils.validateSingleName(targetName ?: sourceNode.name)
        val destinationPath = ExplorerPathUtils.joinPath(targetParentPath, cleanName)

        if (sourceFs.mountId == targetFs.mountId) {
            val normSource = ExplorerPathUtils.normalizePath(sourceNode.path)
            val normDest = ExplorerPathUtils.normalizePath(destinationPath)
            if (normSource == normDest) {
                return sourceNode
            }
            if (sourceNode.isDirectory && ExplorerPathUtils.isSameOrDescendantPath(normSource, normDest)) {
                throw IOException("Cannot copy or move a folder into itself or a subfolder.")
            }
        }

        if (sourceNode.isDirectory) {
            val totalBytes = computeRecursiveBytes(sourceFs, sourceNode)
            var copiedSoFar = 0L

            suspend fun copyDirRecursive(srcDir: ExplorerNode, dstParent: String, dstName: String): ExplorerNode {
                coroutineContext.ensureActive()
                val existingDest = targetFs.stat(ExplorerPathUtils.joinPath(dstParent, dstName))
                val targetDir = when {
                    existingDest == null -> targetFs.createDirectory(dstParent, dstName)
                    existingDest.isDirectory -> existingDest
                    overwrite -> {
                        if (!targetFs.delete(existingDest.path, recursive = false)) {
                            throw IOException("Could not replace existing file ${existingDest.name}")
                        }
                        targetFs.createDirectory(dstParent, dstName)
                    }
                    else -> throw IOException("A file named '$dstName' already exists at destination.")
                }

                val children = sourceFs.listDirectory(srcDir.path, includeHidden = true)
                for (child in children) {
                    coroutineContext.ensureActive()
                    if (child.isDirectory) {
                        copyDirRecursive(child, targetDir.path, child.name)
                    } else {
                        copySingleFile(
                            sourceFs = sourceFs,
                            sourceNode = child,
                            targetFs = targetFs,
                            targetParentPath = targetDir.path,
                            targetFileName = child.name,
                            overwrite = overwrite,
                            onDelta = { delta ->
                                copiedSoFar += delta
                                onProgress(copiedSoFar, totalBytes)
                            }
                        )
                    }
                }
                return targetFs.stat(targetDir.path) ?: targetDir
            }

            val createdRoot = copyDirRecursive(sourceNode, targetParentPath, cleanName)
            if (move) {
                if (!sourceFs.delete(sourceNode.path, recursive = true)) {
                    throw IOException("Copied folder to destination, but failed to delete source ${sourceNode.name}.")
                }
            }
            return createdRoot
        }

        val totalBytes = sourceNode.sizeBytes.coerceAtLeast(0L)
        var copiedSoFar = 0L
        val copiedNode = copySingleFile(
            sourceFs = sourceFs,
            sourceNode = sourceNode,
            targetFs = targetFs,
            targetParentPath = targetParentPath,
            targetFileName = cleanName,
            overwrite = overwrite,
            onDelta = { delta ->
                copiedSoFar += delta
                onProgress(copiedSoFar, totalBytes)
            }
        )
        if (move) {
            if (!sourceFs.delete(sourceNode.path, recursive = false)) {
                throw IOException("Copied ${sourceNode.name}, but failed to remove original file.")
            }
        }
        return copiedNode
    }

    private suspend fun copySingleFile(
        sourceFs: ExplorerFileSystem,
        sourceNode: ExplorerNode,
        targetFs: ExplorerFileSystem,
        targetParentPath: String,
        targetFileName: String,
        overwrite: Boolean,
        onDelta: (Long) -> Unit
    ): ExplorerNode {
        coroutineContext.ensureActive()
        val destPath = ExplorerPathUtils.joinPath(targetParentPath, targetFileName)
        val existing = targetFs.stat(destPath)
        if (existing != null) {
            if (!overwrite) {
                throw IOException("Target already exists: $targetFileName")
            }
            if (existing.isDirectory) {
                throw IOException("Cannot overwrite folder '$targetFileName' with a file.")
            }
            if (!targetFs.delete(existing.path, recursive = false)) {
                throw IOException("Failed to overwrite existing file: $targetFileName")
            }
        }

        var bytesCopied = 0L
        try {
            sourceFs.openInputStream(sourceNode.path).use { input ->
                targetFs.openOutputStream(
                    path = destPath,
                    mimeType = sourceNode.mimeType.ifBlank { "application/octet-stream" },
                    append = false
                ).use { output ->
                    bytesCopied = copyStreamDoubleBuffered(
                        input = input,
                        output = output,
                        onDelta = onDelta
                    )
                }
            }
        } catch (t: Throwable) {
            runCatching { targetFs.delete(destPath, recursive = false) }
            throw t
        }

        if (sourceNode.sizeBytes > 0L && bytesCopied != sourceNode.sizeBytes) {
            runCatching { targetFs.delete(destPath, recursive = false) }
            throw IOException(
                "Verified copy byte-count mismatch for ${sourceNode.name}: expected ${sourceNode.sizeBytes}, wrote $bytesCopied."
            )
        }

        return targetFs.stat(destPath)
            ?: throw IOException("Destination file missing after copy: $destPath")
    }

    suspend fun computeRecursiveBytes(fs: ExplorerFileSystem, root: ExplorerNode): Long {
        if (!root.isDirectory) return root.sizeBytes.coerceAtLeast(0L)
        var total = 0L
        val stack = ArrayDeque<String>()
        stack.addLast(root.path)
        var visited = 0
        while (stack.isNotEmpty() && visited < 4096) {
            coroutineContext.ensureActive()
            val dir = stack.removeLast()
            visited++
            val children = runCatching { fs.listDirectory(dir, includeHidden = true) }.getOrDefault(emptyList())
            for (child in children) {
                if (child.isDirectory) {
                    stack.addLast(child.path)
                } else {
                    total += child.sizeBytes.coerceAtLeast(0L)
                }
            }
        }
        return total
    }
}
