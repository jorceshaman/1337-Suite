package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import java.io.IOException
import java.util.UUID

/**
 * Iterative (non-recursive stack, 45k-safe) SMB directory merge-move, rollback-safe two-step
 * `.1337ovw_*` file overwrite swap, target-child path hygiene, and exact-case self-move guard.
 *
 * Extracted from [SmbServerCopyMoveOps] to keep every SMB source file well under 800 lines.
 */
internal object SmbServerMergeAndOverwriteOps {

    const val WHOLE_DIR_COUNT_BUDGET_MS = 400L
    const val PROGRESS_THROTTLE_MS = 300L

    internal fun defaultElapsedMs(): Long = System.nanoTime() / 1_000_000L

    data class BoundedDirWalkStats(
        val filesCount: Int,
        val logicalBytes: Long,
        val truncated: Boolean
    )

    enum class MergeConflictPolicy {
        OVERWRITE,
        SKIP,
        RENAME_KEEP_BOTH
    }

    data class SmbDirChildEntry(
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long = 0L,
        val lastModifiedMs: Long = 0L
    )

    data class ThumbMigrationRecord(
        val srcParentVirtual: String,
        val dstParentVirtual: String,
        val srcName: String,
        val dstName: String,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val isDirectory: Boolean
    )

    data class MoveExecutionOutcome(
        val movedIsDirectory: Boolean,
        val exactSelfNoOp: Boolean = false,
        val skippedEntriesCount: Int = 0,
        val mergedDirectory: Boolean = false,
        val finalDstBackslashPath: String,
        val thumbMigrations: List<ThumbMigrationRecord> = emptyList(),
        val filesProcessed: Int = 0,
        val foldersProcessed: Int = 0,
        val logicalBytesProcessed: Long = 0L,
        val countTruncatedByBudget: Boolean = false
    )

    private data class MergeOutcomeStats(
        val skippedCount: Int,
        val migrations: List<ThumbMigrationRecord>,
        val filesProcessed: Int,
        val logicalBytesProcessed: Long,
        val countTruncatedByBudget: Boolean
    )

    private data class MergeFrame(
        val srcDirRel: String,
        val dstDirRel: String,
        val srcDirVirtual: String,
        val dstDirVirtual: String,
        val isPostOrderCleanup: Boolean,
        var hasSkippedEntries: Boolean = false
    )

    /**
     * Resolves `<destDirRelPath>\<sourceEntryName>` when a file move is given an existing
     * destination parent folder without the filename appended, preserving genuine
     * file-vs-same-named-child-directory collisions.
     */
    fun resolveTargetChildBackslashPath(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcRelPath: String,
        candidateDstRelPath: String,
        targetUriIsFullCandidate: Boolean,
        srcIsDirectory: Boolean
    ): String {
        val cleanSrc = SmbServerCopyMoveOps.formatDiskShareBackslashPath(srcRelPath)
        val cleanDst = SmbServerCopyMoveOps.formatDiskShareBackslashPath(candidateDstRelPath)
        if (!targetUriIsFullCandidate || srcIsDirectory || cleanSrc.isEmpty()) return cleanDst
        val srcName = cleanSrc.substringAfterLast('\\')
        if (srcName.isEmpty()) return cleanDst
        if (cleanDst.isEmpty()) return srcName
        val dstLeaf = cleanDst.substringAfterLast('\\')
        if (!dstLeaf.equals(srcName, ignoreCase = true) && adapter.folderExists(cleanDst)) {
            return "$cleanDst\\$srcName"
        }
        return cleanDst
    }

    /** True only when `src` and `dst` are on the same share and match case-sensitively. */
    fun isExactCaseSelfMove(
        sameServer: Boolean,
        srcShareName: String,
        dstShareName: String,
        srcBackslashPath: String,
        dstBackslashPath: String
    ): Boolean = sameServer &&
        srcShareName.equals(dstShareName, ignoreCase = true) &&
        SmbServerCopyMoveOps.formatDiskShareBackslashPath(srcBackslashPath) ==
        SmbServerCopyMoveOps.formatDiskShareBackslashPath(dstBackslashPath)

    /**
     * True when [dstBackslashPath] is strictly inside directory [srcBackslashPath] (case-insensitive).
     * Never blocks case-only renames such as `img.jpg -> IMG.jpg` or `Clips -> CLIPS`.
     */
    fun isStrictDescendantBackslashPath(srcBackslashPath: String, dstBackslashPath: String): Boolean {
        val cleanSrc = SmbServerCopyMoveOps.formatDiskShareBackslashPath(srcBackslashPath)
        val cleanDst = SmbServerCopyMoveOps.formatDiskShareBackslashPath(dstBackslashPath)
        if (cleanSrc.isEmpty() || cleanDst.isEmpty()) return false
        return cleanDst.startsWith("$cleanSrc\\", ignoreCase = true)
    }

    fun isOverwriteFallbackTriggerStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_DIRECTORY_NOT_EMPTY ||
            e.status == NtStatus.STATUS_ACCESS_DENIED ||
            e.status == NtStatus.STATUS_SHARING_VIOLATION ||
            e.status == NtStatus.STATUS_OBJECT_NAME_COLLISION ||
            e.statusCode == 0xC0000101L || /* STATUS_DIRECTORY_NOT_EMPTY */
            e.statusCode == 0xC0000022L || /* STATUS_ACCESS_DENIED */
            e.statusCode == 0xC0000043L || /* STATUS_SHARING_VIOLATION */
            e.statusCode == 0xC0000035L    /* STATUS_OBJECT_NAME_COLLISION */

    fun isObjectNameCollisionStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_OBJECT_NAME_COLLISION ||
            e.statusCode == 0xC0000035L

    internal fun countDirectoryTreeWithinBudget(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        rootRelPath: String,
        deadlineMs: Long,
        clockMs: () -> Long = ::defaultElapsedMs
    ): BoundedDirWalkStats {
        var filesCount = 0
        var totalBytes = 0L
        var truncated = false
        val stack = ArrayDeque<String>()
        stack.addLast(rootRelPath)
        while (stack.isNotEmpty()) {
            if (clockMs() >= deadlineMs) {
                truncated = true
                break
            }
            val dirRel = stack.removeLast()
            val children = runCatching { adapter.listDirectoryChildren(dirRel) }.getOrNull() ?: run {
                truncated = true
                break
            }
            var seenInDir = 0
            for (child in children) {
                val childName = child.name
                if (childName.isEmpty() || childName == "." || childName == "..") continue
                if (child.isDirectory) {
                    stack.addLast("$dirRel\\$childName")
                } else {
                    filesCount++
                    totalBytes += child.sizeBytes.coerceAtLeast(0L)
                }
                seenInDir++
                if ((seenInDir and 63) == 0 && clockMs() >= deadlineMs) {
                    truncated = true
                    break
                }
            }
            if (truncated) break
        }
        return BoundedDirWalkStats(filesCount, totalBytes, truncated)
    }

    /**
     * Executes an SMB move with:
     * - exact-case self-move no-op,
     * - case-only rename support (`img.jpg -> IMG.jpg`, `clips -> CLIPS`),
     * - target parent-folder hygiene for file moves,
     * - iterative server-side directory merge-move when overwriting an existing directory, and
     * - rollback-safe `.1337ovw_*` two-step swap (+ server-copy/stream fallback) for file overwrites.
     */
    fun executeMoveOrMerge(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcBackslashPath: String,
        dstBackslashPath: String,
        overwrite: Boolean,
        knownIsDirectory: Boolean? = null,
        targetUriIsFullCandidate: Boolean = false,
        conflictPolicy: MergeConflictPolicy = if (overwrite) MergeConflictPolicy.OVERWRITE else MergeConflictPolicy.SKIP,
        srcVirtualPath: String = "/${srcBackslashPath.replace('\\', '/')}",
        dstVirtualPath: String = "/${dstBackslashPath.replace('\\', '/')}",
        sharingRetryBackoffMs: Long = 120L,
        sourceSizeBytesHint: Long = 0L,
        countBudgetMs: Long = WHOLE_DIR_COUNT_BUDGET_MS,
        clockMs: () -> Long = ::defaultElapsedMs,
        onProgress: ServerTransferProgressCallback? = null
    ): MoveExecutionOutcome {
        val cleanSrc = SmbServerCopyMoveOps.formatDiskShareBackslashPath(srcBackslashPath)
        val rawDst = SmbServerCopyMoveOps.formatDiskShareBackslashPath(dstBackslashPath)
        if (cleanSrc.isEmpty()) {
            return MoveExecutionOutcome(false, exactSelfNoOp = true, finalDstBackslashPath = rawDst)
        }
        val initialIsDir = knownIsDirectory ?: run {
            adapter.queryIsDirectoryOrNull(cleanSrc)
                ?: runCatching { adapter.folderExists(cleanSrc) }.getOrDefault(false)
        }
        val cleanDst = resolveTargetChildBackslashPath(
            adapter = adapter,
            srcRelPath = cleanSrc,
            candidateDstRelPath = rawDst,
            targetUriIsFullCandidate = targetUriIsFullCandidate,
            srcIsDirectory = initialIsDir
        )
        if (cleanDst.isEmpty()) {
            return MoveExecutionOutcome(initialIsDir, exactSelfNoOp = true, finalDstBackslashPath = cleanDst)
        }
        if (cleanSrc == cleanDst) {
            return MoveExecutionOutcome(initialIsDir, exactSelfNoOp = true, finalDstBackslashPath = cleanDst)
        }
        val effectiveDstVirtual = if (cleanDst != rawDst) {
            ExplorerPathUtils.joinPath(dstVirtualPath, cleanSrc.substringAfterLast('\\'))
        } else {
            dstVirtualPath
        }
        if (initialIsDir && isStrictDescendantBackslashPath(cleanSrc, cleanDst)) {
            throw IOException("Cannot move a folder into itself or a subfolder.")
        }

        val resolvedFileSizePre = if (initialIsDir) 0L else {
            if (sourceSizeBytesHint > 0L) sourceSizeBytesHint else adapter.queryFileSizeOrZero(cleanSrc).coerceAtLeast(0L)
        }
        val dstLeafName = cleanDst.substringAfterLast('\\')

        val isCaseOnlyRename = cleanSrc.equals(cleanDst, ignoreCase = true) && cleanSrc != cleanDst
        if (isCaseOnlyRename) {
            performCaseOnlyRename(adapter, cleanSrc, cleanDst, initialIsDir)
            if (initialIsDir) {
                val walk = countDirectoryTreeWithinBudget(adapter, cleanDst, clockMs() + countBudgetMs, clockMs)
                onProgress?.invoke(walk.filesCount, 1, walk.logicalBytes, dstLeafName)
                return MoveExecutionOutcome(
                    movedIsDirectory = true,
                    finalDstBackslashPath = cleanDst,
                    thumbMigrations = listOf(
                        ThumbMigrationRecord(
                            srcParentVirtual = ExplorerPathUtils.parentPath(srcVirtualPath, "/") ?: "/",
                            dstParentVirtual = ExplorerPathUtils.parentPath(effectiveDstVirtual, "/") ?: "/",
                            srcName = cleanSrc.substringAfterLast('\\'),
                            dstName = dstLeafName,
                            sizeBytes = 0L,
                            modifiedMs = 0L,
                            isDirectory = true
                        )
                    ),
                    filesProcessed = walk.filesCount,
                    foldersProcessed = 1,
                    logicalBytesProcessed = walk.logicalBytes,
                    countTruncatedByBudget = walk.truncated
                )
            }
            val finalSize = if (resolvedFileSizePre > 0L) resolvedFileSizePre else adapter.queryFileSizeOrZero(cleanDst).coerceAtLeast(0L)
            onProgress?.invoke(1, 0, finalSize, dstLeafName)
            return MoveExecutionOutcome(
                movedIsDirectory = false,
                finalDstBackslashPath = cleanDst,
                thumbMigrations = listOf(
                    ThumbMigrationRecord(
                        srcParentVirtual = ExplorerPathUtils.parentPath(srcVirtualPath, "/") ?: "/",
                        dstParentVirtual = ExplorerPathUtils.parentPath(effectiveDstVirtual, "/") ?: "/",
                        srcName = cleanSrc.substringAfterLast('\\'),
                        dstName = dstLeafName,
                        sizeBytes = finalSize,
                        modifiedMs = 0L,
                        isDirectory = false
                    )
                ),
                filesProcessed = 1,
                foldersProcessed = 0,
                logicalBytesProcessed = finalSize
            )
        }

        ensureParentDirectoriesExist(adapter, cleanDst)
        var isDir = initialIsDir
        val dstIsFolder = adapter.folderExists(cleanDst)
        val dstIsFile = !dstIsFolder && adapter.fileExists(cleanDst)

        if (!overwrite && (dstIsFolder || dstIsFile)) {
            throw IOException("Target already exists: $dstLeafName")
        }

        if (isDir) {
            if (!dstIsFolder && !dstIsFile) {
                try {
                    adapter.openDirectoryForRename(cleanSrc).use { it.rename(cleanDst, false) }
                    val walk = countDirectoryTreeWithinBudget(adapter, cleanDst, clockMs() + countBudgetMs, clockMs)
                    onProgress?.invoke(walk.filesCount, 1, walk.logicalBytes, dstLeafName)
                    return MoveExecutionOutcome(
                        movedIsDirectory = true,
                        finalDstBackslashPath = cleanDst,
                        filesProcessed = walk.filesCount,
                        foldersProcessed = 1,
                        logicalBytesProcessed = walk.logicalBytes,
                        countTruncatedByBudget = walk.truncated
                    )
                } catch (e: SMBApiException) {
                    if (!overwrite || (!isOverwriteFallbackTriggerStatus(e) && !adapter.folderExists(cleanDst))) {
                        throw e
                    }
                }
            }
            if (adapter.folderExists(cleanDst)) {
                val mergeStats = mergeMoveDirectoryIterativeWithStats(
                    adapter = adapter,
                    srcRootRel = cleanSrc,
                    dstRootRel = cleanDst,
                    srcRootVirtual = srcVirtualPath,
                    dstRootVirtual = effectiveDstVirtual,
                    conflictPolicy = conflictPolicy,
                    sharingRetryBackoffMs = sharingRetryBackoffMs,
                    countBudgetMs = countBudgetMs,
                    clockMs = clockMs,
                    onProgress = onProgress
                )
                return MoveExecutionOutcome(
                    movedIsDirectory = true,
                    skippedEntriesCount = mergeStats.skippedCount,
                    mergedDirectory = true,
                    finalDstBackslashPath = cleanDst,
                    thumbMigrations = mergeStats.migrations,
                    filesProcessed = mergeStats.filesProcessed,
                    foldersProcessed = 1,
                    logicalBytesProcessed = mergeStats.logicalBytesProcessed,
                    countTruncatedByBudget = mergeStats.countTruncatedByBudget
                )
            }
            // Destination is a colliding file while source is a directory and overwrite == true
            replaceCollidingFileWithDirectoryRollbackSafe(adapter, cleanSrc, cleanDst)
            val walk = countDirectoryTreeWithinBudget(adapter, cleanDst, clockMs() + countBudgetMs, clockMs)
            onProgress?.invoke(walk.filesCount, 1, walk.logicalBytes, dstLeafName)
            return MoveExecutionOutcome(
                movedIsDirectory = true,
                finalDstBackslashPath = cleanDst,
                filesProcessed = walk.filesCount,
                foldersProcessed = 1,
                logicalBytesProcessed = walk.logicalBytes,
                countTruncatedByBudget = walk.truncated
            )
        }

        // Source is a file
        if (dstIsFolder) {
            // Genuine file-vs-same-named-directory collision
            throw IOException("Cannot overwrite folder with file: $dstLeafName")
        }
        var measuredFileSize = resolvedFileSizePre
        if (!dstIsFile) {
            try {
                adapter.openFileForRename(cleanSrc).use { handle ->
                    if (measuredFileSize <= 0L) {
                        measuredFileSize = handle.queryOpenFileSizeOrZero().coerceAtLeast(0L)
                    }
                    handle.rename(cleanDst, false)
                }
                onProgress?.invoke(1, 0, measuredFileSize, dstLeafName)
                return MoveExecutionOutcome(
                    movedIsDirectory = false,
                    finalDstBackslashPath = cleanDst,
                    filesProcessed = 1,
                    foldersProcessed = 0,
                    logicalBytesProcessed = measuredFileSize
                )
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isFileIsADirectoryStatus(e)) {
                    isDir = true
                    if (overwrite && adapter.folderExists(cleanDst)) {
                        val mergeStats = mergeMoveDirectoryIterativeWithStats(
                            adapter, cleanSrc, cleanDst, srcVirtualPath, effectiveDstVirtual,
                            conflictPolicy, sharingRetryBackoffMs, countBudgetMs, clockMs, onProgress
                        )
                        return MoveExecutionOutcome(
                            true, skippedEntriesCount = mergeStats.skippedCount, mergedDirectory = true,
                            finalDstBackslashPath = cleanDst, thumbMigrations = mergeStats.migrations,
                            filesProcessed = mergeStats.filesProcessed, foldersProcessed = 1,
                            logicalBytesProcessed = mergeStats.logicalBytesProcessed,
                            countTruncatedByBudget = mergeStats.countTruncatedByBudget
                        )
                    }
                    adapter.openDirectoryForRename(cleanSrc).use { it.rename(cleanDst, false) }
                    val walk = countDirectoryTreeWithinBudget(adapter, cleanDst, clockMs() + countBudgetMs, clockMs)
                    onProgress?.invoke(walk.filesCount, 1, walk.logicalBytes, dstLeafName)
                    return MoveExecutionOutcome(
                        movedIsDirectory = isDir,
                        finalDstBackslashPath = cleanDst,
                        filesProcessed = walk.filesCount,
                        foldersProcessed = 1,
                        logicalBytesProcessed = walk.logicalBytes,
                        countTruncatedByBudget = walk.truncated
                    )
                }
                if (!overwrite || !isOverwriteFallbackTriggerStatus(e)) throw e
            }
        }

        val overwrittenSize = overwriteMoveFileRollbackSafeWithSize(
            adapter, cleanSrc, cleanDst, sharingRetryBackoffMs, measuredFileSize
        )
        onProgress?.invoke(1, 0, overwrittenSize, dstLeafName)
        return MoveExecutionOutcome(
            movedIsDirectory = false,
            finalDstBackslashPath = cleanDst,
            filesProcessed = 1,
            foldersProcessed = 0,
            logicalBytesProcessed = overwrittenSize
        )
    }

    /**
     * Iterative (non-recursive stack) server-side directory merge-move. Never calls
     * `openDirectory.rename(dst, true)` so Samba/TrueNAS never returns `STATUS_DIRECTORY_NOT_EMPTY`.
     */
    internal fun mergeMoveDirectoryIterative(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcRootRel: String,
        dstRootRel: String,
        srcRootVirtual: String,
        dstRootVirtual: String,
        conflictPolicy: MergeConflictPolicy,
        sharingRetryBackoffMs: Long = 120L
    ): Pair<Int, List<ThumbMigrationRecord>> {
        val stats = mergeMoveDirectoryIterativeWithStats(
            adapter, srcRootRel, dstRootRel, srcRootVirtual, dstRootVirtual, conflictPolicy, sharingRetryBackoffMs
        )
        return stats.skippedCount to stats.migrations
    }

    private fun mergeMoveDirectoryIterativeWithStats(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcRootRel: String,
        dstRootRel: String,
        srcRootVirtual: String,
        dstRootVirtual: String,
        conflictPolicy: MergeConflictPolicy,
        sharingRetryBackoffMs: Long = 120L,
        countBudgetMs: Long = WHOLE_DIR_COUNT_BUDGET_MS,
        clockMs: () -> Long = ::defaultElapsedMs,
        onProgress: ServerTransferProgressCallback? = null
    ): MergeOutcomeStats {
        val stack = ArrayDeque<MergeFrame>()
        val migrations = ArrayList<ThumbMigrationRecord>()
        var skippedCount = 0
        var filesProcessed = 0
        var logicalBytesProcessed = 0L
        var countTruncatedByBudget = false
        val walkDeadlineMs = clockMs() + countBudgetMs
        var lastEmitMs = clockMs()
        val parentSkippedFlag = HashMap<String, Boolean>()

        fun emitChildProgress(itemName: String) {
            val cb = onProgress ?: return
            val now = clockMs()
            if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                lastEmitMs = now
                cb(filesProcessed, 1, logicalBytesProcessed, itemName)
            }
        }

        fun accumulateRenamedSubdir(targetSubRel: String, itemName: String) {
            if (countTruncatedByBudget || clockMs() >= walkDeadlineMs) {
                countTruncatedByBudget = true
                return
            }
            val walk = countDirectoryTreeWithinBudget(adapter, targetSubRel, walkDeadlineMs, clockMs)
            filesProcessed += walk.filesCount
            logicalBytesProcessed += walk.logicalBytes
            if (walk.truncated) countTruncatedByBudget = true
            emitChildProgress(itemName)
        }

        stack.addLast(
            MergeFrame(
                srcDirRel = srcRootRel,
                dstDirRel = dstRootRel,
                srcDirVirtual = srcRootVirtual,
                dstDirVirtual = dstRootVirtual,
                isPostOrderCleanup = false
            )
        )

        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            if (frame.isPostOrderCleanup) {
                val hadSkipped = frame.hasSkippedEntries || (parentSkippedFlag.remove(frame.srcDirRel) == true)
                if (hadSkipped) {
                    val parentRel = frame.srcDirRel.substringBeforeLast('\\', "")
                    if (parentRel.isNotEmpty()) parentSkippedFlag[parentRel] = true
                } else {
                    adapter.rmdir(frame.srcDirRel, false)
                }
                continue
            }

            if (!adapter.folderExists(frame.dstDirRel)) {
                adapter.mkdir(frame.dstDirRel)
            }
            val children = adapter.listDirectoryChildren(frame.srcDirRel)
            val cleanupFrame = MergeFrame(
                srcDirRel = frame.srcDirRel,
                dstDirRel = frame.dstDirRel,
                srcDirVirtual = frame.srcDirVirtual,
                dstDirVirtual = frame.dstDirVirtual,
                isPostOrderCleanup = true
            )
            stack.addLast(cleanupFrame)

            for (child in children) {
                val childName = child.name
                if (childName.isEmpty() || childName == "." || childName == "..") continue
                val childSrcRel = "${frame.srcDirRel}\\$childName"
                val childDstRel = "${frame.dstDirRel}\\$childName"

                if (child.isDirectory) {
                    val dstSubIsDir = adapter.folderExists(childDstRel)
                    val dstSubIsFile = !dstSubIsDir && adapter.fileExists(childDstRel)
                    when {
                        !dstSubIsDir && !dstSubIsFile -> {
                            try {
                                adapter.openDirectoryForRename(childSrcRel).use { it.rename(childDstRel, false) }
                                migrations += ThumbMigrationRecord(
                                    frame.srcDirVirtual, frame.dstDirVirtual,
                                    childName, childName, 0L, 0L, isDirectory = true
                                )
                                accumulateRenamedSubdir(childDstRel, childName)
                            } catch (e: SMBApiException) {
                                if (adapter.folderExists(childDstRel)) {
                                    stack.addLast(
                                        MergeFrame(
                                            srcDirRel = childSrcRel,
                                            dstDirRel = childDstRel,
                                            srcDirVirtual = ExplorerPathUtils.joinPath(frame.srcDirVirtual, childName),
                                            dstDirVirtual = ExplorerPathUtils.joinPath(frame.dstDirVirtual, childName),
                                            isPostOrderCleanup = false
                                        )
                                    )
                                } else {
                                    throw e
                                }
                            }
                        }
                        dstSubIsDir -> {
                            stack.addLast(
                                MergeFrame(
                                    srcDirRel = childSrcRel,
                                    dstDirRel = childDstRel,
                                    srcDirVirtual = ExplorerPathUtils.joinPath(frame.srcDirVirtual, childName),
                                    dstDirVirtual = ExplorerPathUtils.joinPath(frame.dstDirVirtual, childName),
                                    isPostOrderCleanup = false
                                )
                            )
                        }
                        else -> when (conflictPolicy) {
                            MergeConflictPolicy.SKIP -> {
                                cleanupFrame.hasSkippedEntries = true
                                skippedCount++
                            }
                            MergeConflictPolicy.RENAME_KEEP_BOTH -> {
                                val uniqueName = resolveUniqueChildName(adapter, frame.dstDirRel, childName, isDirectory = true)
                                val uniqueDstRel = "${frame.dstDirRel}\\$uniqueName"
                                adapter.openDirectoryForRename(childSrcRel).use { it.rename(uniqueDstRel, false) }
                                migrations += ThumbMigrationRecord(
                                    frame.srcDirVirtual, frame.dstDirVirtual,
                                    childName, uniqueName, 0L, 0L, isDirectory = true
                                )
                                accumulateRenamedSubdir(uniqueDstRel, uniqueName)
                            }
                            MergeConflictPolicy.OVERWRITE -> {
                                replaceCollidingFileWithDirectoryRollbackSafe(adapter, childSrcRel, childDstRel)
                                migrations += ThumbMigrationRecord(
                                    frame.srcDirVirtual, frame.dstDirVirtual,
                                    childName, childName, 0L, 0L, isDirectory = true
                                )
                                accumulateRenamedSubdir(childDstRel, childName)
                            }
                        }
                    }
                } else {
                    val childSize = child.sizeBytes.coerceAtLeast(0L)
                    val dstExists = adapter.fileExists(childDstRel) || adapter.folderExists(childDstRel)
                    if (!dstExists) {
                        try {
                            adapter.openFileForRename(childSrcRel).use { it.rename(childDstRel, false) }
                            migrations += ThumbMigrationRecord(
                                frame.srcDirVirtual, frame.dstDirVirtual,
                                childName, childName, childSize, child.lastModifiedMs, isDirectory = false
                            )
                            filesProcessed++
                            logicalBytesProcessed += childSize
                            emitChildProgress(childName)
                            continue
                        } catch (e: SMBApiException) {
                            if (!isOverwriteFallbackTriggerStatus(e) && !adapter.fileExists(childDstRel)) throw e
                        }
                    }
                    when (conflictPolicy) {
                        MergeConflictPolicy.SKIP -> {
                            cleanupFrame.hasSkippedEntries = true
                            skippedCount++
                        }
                        MergeConflictPolicy.RENAME_KEEP_BOTH -> {
                            val uniqueName = resolveUniqueChildName(adapter, frame.dstDirRel, childName, isDirectory = false)
                            val uniqueDstRel = "${frame.dstDirRel}\\$uniqueName"
                            adapter.openFileForRename(childSrcRel).use { it.rename(uniqueDstRel, false) }
                            migrations += ThumbMigrationRecord(
                                frame.srcDirVirtual, frame.dstDirVirtual,
                                childName, uniqueName, childSize, child.lastModifiedMs, isDirectory = false
                            )
                            filesProcessed++
                            logicalBytesProcessed += childSize
                            emitChildProgress(uniqueName)
                        }
                        MergeConflictPolicy.OVERWRITE -> {
                            if (adapter.folderExists(childDstRel)) {
                                throw IOException("Cannot overwrite folder with file: $childName")
                            }
                            val finalSize = overwriteMoveFileRollbackSafeWithSize(
                                adapter, childSrcRel, childDstRel, sharingRetryBackoffMs, childSize
                            )
                            migrations += ThumbMigrationRecord(
                                frame.srcDirVirtual, frame.dstDirVirtual,
                                childName, childName, finalSize, child.lastModifiedMs, isDirectory = false
                            )
                            filesProcessed++
                            logicalBytesProcessed += finalSize
                            emitChildProgress(childName)
                        }
                    }
                }
            }
        }
        onProgress?.invoke(filesProcessed, 1, logicalBytesProcessed, dstRootRel.substringAfterLast('\\'))
        return MergeOutcomeStats(
            skippedCount = skippedCount,
            migrations = migrations,
            filesProcessed = filesProcessed,
            logicalBytesProcessed = logicalBytesProcessed,
            countTruncatedByBudget = countTruncatedByBudget
        )
    }

    /**
     * Rollback-safe server-side file overwrite:
     * 1. Direct `openFile(src).rename(dst, true)` (with brief retry on `STATUS_SHARING_VIOLATION`).
     * 2. On `STATUS_DIRECTORY_NOT_EMPTY` / `STATUS_ACCESS_DENIED` / `STATUS_SHARING_VIOLATION` /
     *    `STATUS_OBJECT_NAME_COLLISION`: clear read-only on `dst`, stage-rename `dst -> dst.1337ovw_<uuid8>`,
     *    rename `src -> dst (false)`, and delete `backup` (restoring `backup -> dst` on failure!).
     * 3. If stage-rename is rejected (or fails cleanly after rollback), fall back to
     *    `copyOrStreamOverwriteFile(src, dst)` + verified `rm(src)`.
     */
    internal fun overwriteMoveFileRollbackSafe(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcRelPath: String,
        dstRelPath: String,
        sharingRetryBackoffMs: Long = 120L
    ) {
        overwriteMoveFileRollbackSafeWithSize(adapter, srcRelPath, dstRelPath, sharingRetryBackoffMs, 0L)
    }

    private fun overwriteMoveFileRollbackSafeWithSize(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcRelPath: String,
        dstRelPath: String,
        sharingRetryBackoffMs: Long = 120L,
        knownSourceSizeBytes: Long = 0L
    ): Long {
        var resolvedSize = knownSourceSizeBytes.coerceAtLeast(0L)
        var sharingAttempts = 0
        while (true) {
            try {
                adapter.openFileForRename(srcRelPath).use { handle ->
                    if (resolvedSize <= 0L) {
                        resolvedSize = handle.queryOpenFileSizeOrZero().coerceAtLeast(0L)
                    }
                    handle.rename(dstRelPath, true)
                }
                return resolvedSize
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isSharingViolationStatus(e) && sharingAttempts < 1) {
                    sharingAttempts++
                    sleepQuietly(sharingRetryBackoffMs, e)
                    continue
                }
                if (!isOverwriteFallbackTriggerStatus(e)) throw e

                // Step 2: clear READONLY, stage-rename existing destination to .1337ovw_<uuid8>
                runCatching { adapter.clearReadOnlyAttributeIfSet(dstRelPath) }
                val backupRelPath = "$dstRelPath.1337ovw_${UUID.randomUUID().toString().replace("-", "").take(8)}"
                val backupCreated = try {
                    adapter.openFileForRename(dstRelPath).use { it.rename(backupRelPath, false) }
                    true
                } catch (_: Throwable) {
                    false
                }

                if (backupCreated) {
                    val swapError: Throwable? = try {
                        adapter.openFileForRename(srcRelPath).use { handle ->
                            if (resolvedSize <= 0L) {
                                resolvedSize = handle.queryOpenFileSizeOrZero().coerceAtLeast(0L)
                            }
                            handle.rename(dstRelPath, false)
                        }
                        null
                    } catch (moveErr: Throwable) {
                        // Restore original destination immediately so target bytes are never lost!
                        runCatching {
                            adapter.openFileForRename(backupRelPath).use { it.rename(dstRelPath, false) }
                        }
                        moveErr
                    }
                    if (swapError == null) {
                        runCatching { adapter.clearReadOnlyAttributeIfSet(backupRelPath) }
                        runCatching { adapter.rm(backupRelPath) }
                        return resolvedSize
                    }
                    // Step 3 fallback after clean rollback
                    val copiedBytes = runCatching {
                        val sz = adapter.copyOrStreamOverwriteFile(srcRelPath, dstRelPath)
                        runCatching { adapter.clearReadOnlyAttributeIfSet(srcRelPath) }
                        adapter.rm(srcRelPath)
                        sz
                    }.getOrNull()
                    if (copiedBytes != null) return maxOf(resolvedSize, copiedBytes)
                    throw swapError
                }

                // Step 3 fallback when VFS rejected stage-rename on dst
                val copiedBytes = try {
                    val sz = adapter.copyOrStreamOverwriteFile(srcRelPath, dstRelPath)
                    runCatching { adapter.clearReadOnlyAttributeIfSet(srcRelPath) }
                    adapter.rm(srcRelPath)
                    sz
                } catch (_: Throwable) {
                    null
                }
                if (copiedBytes != null) return maxOf(resolvedSize, copiedBytes)
                throw e
            }
        }
    }

    private fun replaceCollidingFileWithDirectoryRollbackSafe(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        srcDirRel: String,
        dstFileRel: String
    ) {
        runCatching { adapter.clearReadOnlyAttributeIfSet(dstFileRel) }
        val backupRel = "$dstFileRel.1337ovw_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        adapter.openFileForRename(dstFileRel).use { it.rename(backupRel, false) }
        try {
            adapter.openDirectoryForRename(srcDirRel).use { it.rename(dstFileRel, false) }
        } catch (t: Throwable) {
            runCatching { adapter.openFileForRename(backupRel).use { it.rename(dstFileRel, false) } }
            throw t
        }
        runCatching { adapter.clearReadOnlyAttributeIfSet(backupRel) }
        runCatching { adapter.rm(backupRel) }
    }

    private fun performCaseOnlyRename(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        cleanSrc: String,
        cleanDst: String,
        isDir: Boolean
    ) {
        val openHandle: (String) -> SmbServerCopyMoveOps.SmbRenameHandle =
            if (isDir) adapter::openDirectoryForRename else adapter::openFileForRename
        try {
            openHandle(cleanSrc).use { it.rename(cleanDst, false) }
            return
        } catch (e: SMBApiException) {
            if (!isObjectNameCollisionStatus(e) && !isOverwriteFallbackTriggerStatus(e)) throw e
        }
        val tmpRel = "$cleanSrc.1337case_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        openHandle(cleanSrc).use { it.rename(tmpRel, false) }
        try {
            openHandle(tmpRel).use { it.rename(cleanDst, false) }
        } catch (t: Throwable) {
            runCatching { openHandle(tmpRel).use { it.rename(cleanSrc, false) } }
            throw t
        }
    }

    private fun resolveUniqueChildName(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        parentRel: String,
        originalName: String,
        isDirectory: Boolean
    ): String {
        val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(originalName, isDirectory)
        var idx = 1
        while (idx < 10_000) {
            val candidate = if (ext.isBlank()) "$stem ($idx)" else "$stem ($idx).$ext"
            val rel = "$parentRel\\$candidate"
            if (!adapter.fileExists(rel) && !adapter.folderExists(rel)) return candidate
            idx++
        }
        return "${stem}_${UUID.randomUUID().toString().take(6)}" + if (ext.isBlank()) "" else ".$ext"
    }

    internal fun ensureParentDirectoriesExist(
        adapter: SmbServerCopyMoveOps.SmbDiskShareRenameAdapter,
        smbRelPath: String
    ) {
        val parts = smbRelPath.replace('/', '\\').split('\\').filter { it.isNotBlank() }
        if (parts.size <= 1) return
        var running = ""
        for (i in 0 until parts.size - 1) {
            running = if (running.isEmpty()) parts[i] else "$running\\${parts[i]}"
            if (!adapter.folderExists(running)) {
                runCatching { adapter.mkdir(running) }
            }
        }
    }

    private fun sleepQuietly(backoffMs: Long, rethrowOnInterrupt: SMBApiException) {
        try {
            Thread.sleep(backoffMs.coerceAtLeast(1L))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw rethrowOnInterrupt
        }
    }
}
