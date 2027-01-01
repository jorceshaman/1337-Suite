package com.danielsapps.suite1337.core.explorer.diff

/**
 * Represents one side (Left or Right) of a 2-folder or archive visual comparison.
 * When [isArchive] is true, [path] points to the archive file on [mountId] and is mounted
 * read-only via `ArchiveVirtualFileSystem`.
 */
data class DiffEndpointSpec(
    val mountId: String,
    val path: String,
    val displayLabel: String = "",
    val isArchive: Boolean = false
)

enum class VisualDiffStatus {
    ONLY_LEFT,
    ONLY_RIGHT,
    MODIFIED,
    IDENTICAL
}

enum class VisualDiffFilter {
    ALL,
    ONLY_LEFT,
    ONLY_RIGHT,
    MODIFIED,
    IDENTICAL
}

enum class VisualDiffActionDirection {
    COPY_LEFT_TO_RIGHT,
    COPY_RIGHT_TO_LEFT,
    SYNC_MISSING_AND_MODIFIED
}

enum class VisualDiffVerification {
    NONE,
    SIZE_MISMATCH,
    METADATA_MATCH,
    CACHED_HASH_FILE,
    LIVE_TWO_TIER_SHA256
}

data class FolderDiffEntry(
    val relativePath: String,
    val status: VisualDiffStatus,
    val leftSizeBytes: Long? = null,
    val rightSizeBytes: Long? = null,
    val leftModifiedMs: Long? = null,
    val rightModifiedMs: Long? = null,
    val leftSampleSha256: String? = null,
    val rightSampleSha256: String? = null,
    val leftFullSha256: String? = null,
    val rightFullSha256: String? = null,
    val verification: VisualDiffVerification = VisualDiffVerification.NONE,
    val leftMountPath: String? = null,
    val rightMountPath: String? = null
)

data class FolderDiffSummary(
    val entries: List<FolderDiffEntry> = emptyList(),
    val onlyLeftCount: Int = 0,
    val onlyRightCount: Int = 0,
    val modifiedCount: Int = 0,
    val identicalCount: Int = 0,
    val truncated: Boolean = false,
    val leftIsArchive: Boolean = false,
    val rightIsArchive: Boolean = false
)

data class FolderDiffCopyResult(
    val copiedCount: Int,
    val skippedCount: Int,
    val failedCount: Int
)
