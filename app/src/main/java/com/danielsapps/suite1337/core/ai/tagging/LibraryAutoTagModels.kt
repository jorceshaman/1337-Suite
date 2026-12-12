package com.danielsapps.suite1337.core.ai.tagging

import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import org.json.JSONArray
import org.json.JSONObject

enum class AutoTagScopeMode(val id: String) {
    UNTAGGED_ONLY("untagged_only"),
    RETAG_ALL("retag_all");

    companion object {
        fun fromId(raw: String?): AutoTagScopeMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: UNTAGGED_ONLY
    }
}

data class LibraryAutoTagSpec(
    val batchId: String,
    val scopeMode: AutoTagScopeMode = AutoTagScopeMode.UNTAGGED_ONLY,
    val executionTargetId: String = AiExecutionTarget.ON_DEVICE.id,
    val modelOverrideId: String? = null,
    val includeHiddenFolders: Boolean = false,
    val targetBucketIds: List<String> = emptyList(),
    val onlyWhileCharging: Boolean = false,
    val displayLabel: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val executionTarget: AiExecutionTarget
        get() = AiExecutionTarget.fromId(executionTargetId) ?: AiExecutionTarget.ON_DEVICE

    val isWholeLibrary: Boolean
        get() = targetBucketIds.isEmpty()

    fun toJsonString(): String = JSONObject().apply {
        put("batchId", batchId)
        put("scopeMode", scopeMode.id)
        put("executionTargetId", executionTargetId)
        if (!modelOverrideId.isNullOrBlank()) {
            put("modelOverrideId", modelOverrideId)
        }
        put("includeHiddenFolders", includeHiddenFolders)
        val buckets = JSONArray()
        targetBucketIds.forEach { buckets.put(it) }
        put("targetBucketIds", buckets)
        put("onlyWhileCharging", onlyWhileCharging)
        put("displayLabel", displayLabel)
        put("createdAtMs", createdAtMs)
    }.toString()

    companion object {
        fun fromJsonString(raw: String): LibraryAutoTagSpec? = runCatching {
            val obj = JSONObject(raw)
            val buckets = buildList {
                val arr = obj.optJSONArray("targetBucketIds")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val value = arr.optString(i).trim()
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }
            val batchId = obj.optString("batchId").trim()
            if (batchId.isEmpty()) return@runCatching null
            LibraryAutoTagSpec(
                batchId = batchId,
                scopeMode = AutoTagScopeMode.fromId(obj.optString("scopeMode")),
                executionTargetId = obj.optString("executionTargetId", AiExecutionTarget.ON_DEVICE.id),
                modelOverrideId = obj.optString("modelOverrideId", "").takeIf { it.isNotBlank() },
                includeHiddenFolders = obj.optBoolean("includeHiddenFolders", false),
                targetBucketIds = buckets,
                onlyWhileCharging = obj.optBoolean("onlyWhileCharging", false),
                displayLabel = obj.optString("displayLabel", ""),
                createdAtMs = obj.optLong("createdAtMs", 0L)
            )
        }.getOrNull()
    }
}

data class LibraryAutoTagCandidate(
    val uriString: String,
    val displayName: String,
    val bucketId: String,
    val relativePath: String = "",
    val isHiddenFile: Boolean = false
)

data class PrivacyBatchFilterResult(
    val allowed: List<LibraryAutoTagCandidate>,
    val skippedPrivate: List<LibraryAutoTagCandidate>
)

data class LibraryPhotoTagCounts(
    val totalPhotos: Int = 0,
    val taggedPhotos: Int = 0,
    val untaggedPhotos: Int = 0,
    val hiddenPhotosCount: Int = 0
)

data class LibraryAutoTagLiveProgress(
    val batchId: String? = null,
    val isActive: Boolean = false,
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val isWaitingForCharging: Boolean = false,
    val isCompleted: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val tagged: Int = 0,
    val skippedPrivate: Int = 0,
    val failed: Int = 0,
    val detail: String = "",
    val engineLabel: String = "",
    val errorMessage: String? = null
)

/**
 * Pure-JVM helper enforcing `<900` SQLite bind-parameter chunking, untagged URI diffing,
 * and batch privacy filtering for `.nomedia` / hidden / protected vault folders.
 */
object UntaggedPhotoDiffCalculator {
    const val SQLITE_BIND_CHUNK_LIMIT = 450
    const val TAG_UPSERT_BATCH_SIZE = 32

    suspend fun computeExistingTaggedUris(
        uris: Collection<String>,
        chunkSize: Int = SQLITE_BIND_CHUNK_LIMIT,
        queryChunk: suspend (List<String>) -> Collection<String>
    ): Set<String> {
        if (uris.isEmpty()) return emptySet()
        val safeChunk = chunkSize.coerceIn(1, 899)
        val distinctList = uris.distinct()
        val tagged = HashSet<String>()
        var index = 0
        while (index < distinctList.size) {
            val end = (index + safeChunk).coerceAtMost(distinctList.size)
            val slice = distinctList.subList(index, end)
            tagged.addAll(queryChunk(slice))
            index = end
        }
        return tagged
    }

    fun filterToProcess(
        candidates: List<LibraryAutoTagCandidate>,
        alreadyTaggedUris: Set<String>,
        scopeMode: AutoTagScopeMode
    ): List<LibraryAutoTagCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val seen = HashSet<String>(candidates.size)
        val result = ArrayList<LibraryAutoTagCandidate>(candidates.size)
        for (item in candidates) {
            if (!seen.add(item.uriString)) continue
            if (scopeMode == AutoTagScopeMode.UNTAGGED_ONLY && item.uriString in alreadyTaggedUris) {
                continue
            }
            result.add(item)
        }
        return result
    }

    fun filterBatchForPrivacyGuard(
        candidates: List<LibraryAutoTagCandidate>,
        executionTarget: AiExecutionTarget,
        includeHiddenFolders: Boolean,
        hiddenPermittedByLock: Boolean,
        protectedBucketIds: Set<String>,
        isProtectedLocation: (LibraryAutoTagCandidate) -> Boolean = { false }
    ): PrivacyBatchFilterResult {
        if (candidates.isEmpty()) {
            return PrivacyBatchFilterResult(emptyList(), emptyList())
        }
        val allowHiddenLocal = includeHiddenFolders && hiddenPermittedByLock
        val allowed = ArrayList<LibraryAutoTagCandidate>(candidates.size)
        val skipped = ArrayList<LibraryAutoTagCandidate>()

        for (candidate in candidates) {
            val isHiddenBucket = candidate.bucketId.startsWith("hidden:", ignoreCase = true)
            val isVaultBucket = candidate.bucketId.isNotBlank() && candidate.bucketId in protectedBucketIds
            val isProtected = candidate.isHiddenFile ||
                isHiddenBucket ||
                isVaultBucket ||
                isProtectedLocation(candidate)

            val shouldSkip = when {
                // External Cloud BYOK batch runs must NEVER upload .nomedia, hidden, or vault photos.
                executionTarget.isExternalCloud && isProtected -> true
                // Local or Self-Hosted LAN still respects the explicit toggle + PrivacyLockManager gate.
                !executionTarget.isExternalCloud && (candidate.isHiddenFile || isHiddenBucket) && !allowHiddenLocal -> true
                else -> false
            }

            if (shouldSkip) {
                skipped.add(candidate)
            } else {
                allowed.add(candidate)
            }
        }
        return PrivacyBatchFilterResult(allowed = allowed, skippedPrivate = skipped)
    }
}
