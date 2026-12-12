package com.danielsapps.suite1337.data.queue

import android.net.Uri
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.ResourceLane
import org.json.JSONArray
import org.json.JSONObject

enum class BatchJobStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    PAUSED("Paused"),
    SUCCEEDED("Completed"),
    PARTIAL_SUCCESS("Completed with errors"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isActive: Boolean
        get() = this == QUEUED || this == RUNNING || this == PAUSED
}

sealed interface BatchItemStatus {
    data object Queued : BatchItemStatus
    data class Running(val percent: Int = 0) : BatchItemStatus
    data object Paused : BatchItemStatus
    data object Cancelled : BatchItemStatus
    data class Succeeded(
        val outputUri: Uri,
        val allOutputs: List<Uri> = listOf(outputUri),
        val wasRemuxed: Boolean = false,
        val warningMessage: String? = null
    ) : BatchItemStatus

    data class Failed(
        val reason: String,
        val technicalDetails: String? = null
    ) : BatchItemStatus

    val isTerminal: Boolean
        get() = this is Succeeded || this is Failed || this is Cancelled

    fun toJson(): JSONObject = JSONObject().apply {
        when (this@BatchItemStatus) {
            Queued -> put("type", "QUEUED")
            is Running -> {
                put("type", "RUNNING")
                put("percent", percent)
            }
            Paused -> put("type", "PAUSED")
            Cancelled -> put("type", "CANCELLED")
            is Succeeded -> {
                put("type", "SUCCEEDED")
                put("outputUri", outputUri.toString())
                val arr = JSONArray()
                allOutputs.forEach { arr.put(it.toString()) }
                put("allOutputs", arr)
                put("wasRemuxed", wasRemuxed)
                warningMessage?.let { put("warningMessage", it) }
            }
            is Failed -> {
                put("type", "FAILED")
                put("reason", reason)
                technicalDetails?.let { put("technicalDetails", it) }
            }
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): BatchItemStatus {
            return when (obj.optString("type", "QUEUED")) {
                "RUNNING" -> Running(percent = obj.optInt("percent", 0))
                "PAUSED" -> Paused
                "CANCELLED" -> Cancelled
                "SUCCEEDED" -> {
                    val outUri = Uri.parse(obj.getString("outputUri"))
                    val outArr = obj.optJSONArray("allOutputs")
                    val outputs = buildList {
                        if (outArr != null) {
                            for (i in 0 until outArr.length()) {
                                add(Uri.parse(outArr.getString(i)))
                            }
                        }
                    }.ifEmpty { listOf(outUri) }
                    Succeeded(
                        outputUri = outUri,
                        allOutputs = outputs,
                        wasRemuxed = obj.optBoolean("wasRemuxed", false),
                        warningMessage = obj.optString("warningMessage", "").takeIf { it.isNotBlank() }
                    )
                }
                "FAILED" -> Failed(
                    reason = obj.optString("reason", "Processing failed"),
                    technicalDetails = obj.optString("technicalDetails", "").takeIf { it.isNotBlank() }
                )
                else -> Queued
            }
        }
    }
}

data class BatchFileItem(
    val id: String,
    val displayName: String,
    val serializedJob: String,
    val status: BatchItemStatus = BatchItemStatus.Queued,
    val engineName: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("displayName", displayName)
        put("serializedJob", serializedJob)
        put("status", status.toJson())
        engineName?.let { put("engineName", it) }
    }

    companion object {
        fun fromJson(obj: JSONObject): BatchFileItem = BatchFileItem(
            id = obj.getString("id"),
            displayName = obj.optString("displayName", "Media file"),
            serializedJob = obj.getString("serializedJob"),
            status = obj.optJSONObject("status")?.let(BatchItemStatus::fromJson) ?: BatchItemStatus.Queued,
            engineName = obj.optString("engineName", "").takeIf { it.isNotBlank() }
        )
    }
}

data class BatchJobRecord(
    val id: String,
    val workRequestId: String?,
    val title: String,
    val serializedJob: String,
    val status: BatchJobStatus,
    val progressPercent: Int = 0,
    val statusDetail: String? = null,
    val engineName: String? = null,
    val wasRemuxed: Boolean = false,
    val outputUris: List<Uri> = emptyList(),
    val errorMessage: String? = null,
    val technicalDetails: String? = null,
    val items: List<BatchFileItem> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val lane: ResourceLane = ResourceLane.HEAVY_LOCAL_COMPUTE,
    val priority: JobPriority = JobPriority.NORMAL,
    val updatedAtMs: Long = createdAtMs
) {
    val totalCount: Int
        get() = items.size.coerceAtLeast(1)

    val succeededCount: Int
        get() = if (items.isNotEmpty()) {
            items.count { it.status is BatchItemStatus.Succeeded }
        } else if (status == BatchJobStatus.SUCCEEDED) 1 else 0

    val failedCount: Int
        get() = if (items.isNotEmpty()) {
            items.count { it.status is BatchItemStatus.Failed }
        } else if (status == BatchJobStatus.FAILED) 1 else 0

    val cancelledCount: Int
        get() = items.count { it.status is BatchItemStatus.Cancelled }

    val processedCount: Int
        get() = succeededCount + failedCount + cancelledCount

    val hasFailedItems: Boolean
        get() = failedCount > 0 || status == BatchJobStatus.FAILED

    val isMultiFileBatch: Boolean
        get() = items.size > 1

    val batchSummaryLabel: String
        get() = when {
            isMultiFileBatch && status.isActive ->
                "$processedCount / $totalCount processed"
            isMultiFileBatch && failedCount > 0 ->
                "$succeededCount succeeded, $failedCount failed"
            isMultiFileBatch && status == BatchJobStatus.SUCCEEDED ->
                "$succeededCount / $totalCount succeeded"
            else -> statusDetail ?: status.label
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        workRequestId?.let { put("workRequestId", it) }
        put("title", title)
        put("serializedJob", serializedJob)
        put("status", status.name)
        put("progressPercent", progressPercent)
        statusDetail?.let { put("statusDetail", it) }
        engineName?.let { put("engineName", it) }
        put("wasRemuxed", wasRemuxed)
        val arr = JSONArray()
        outputUris.forEach { arr.put(it.toString()) }
        put("outputUris", arr)
        errorMessage?.let { put("errorMessage", it) }
        technicalDetails?.let { put("technicalDetails", it) }
        val itemsArr = JSONArray()
        items.forEach { itemsArr.put(it.toJson()) }
        put("items", itemsArr)
        put("createdAtMs", createdAtMs)
        put("lane", lane.name)
        put("priority", priority.name)
        put("updatedAtMs", updatedAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): BatchJobRecord {
            val outArr = obj.optJSONArray("outputUris")
            val uris = buildList {
                if (outArr != null) {
                    for (i in 0 until outArr.length()) {
                        add(Uri.parse(outArr.getString(i)))
                    }
                }
            }
            val itemsArr = obj.optJSONArray("items")
            val items = buildList {
                if (itemsArr != null) {
                    for (i in 0 until itemsArr.length()) {
                        add(BatchFileItem.fromJson(itemsArr.getJSONObject(i)))
                    }
                }
            }
            val statusName = obj.optString("status", BatchJobStatus.QUEUED.name)
            val parsedStatus = runCatching { BatchJobStatus.valueOf(statusName) }
                .getOrDefault(BatchJobStatus.QUEUED)
            val createdMs = obj.optLong("createdAtMs", System.currentTimeMillis())

            return BatchJobRecord(
                id = obj.getString("id"),
                workRequestId = obj.optString("workRequestId", "").takeIf { it.isNotBlank() },
                title = obj.optString("title", "Media Job"),
                serializedJob = obj.optString("serializedJob", ""),
                status = parsedStatus,
                progressPercent = obj.optInt("progressPercent", 0),
                statusDetail = obj.optString("statusDetail", "").takeIf { it.isNotBlank() },
                engineName = obj.optString("engineName", "").takeIf { it.isNotBlank() },
                wasRemuxed = obj.optBoolean("wasRemuxed", false),
                outputUris = uris,
                errorMessage = obj.optString("errorMessage", "").takeIf { it.isNotBlank() },
                technicalDetails = obj.optString("technicalDetails", "").takeIf { it.isNotBlank() },
                items = items,
                createdAtMs = createdMs,
                lane = ResourceLane.fromName(obj.optString("lane", "")),
                priority = ResourceLanePriorityHelper.parsePriority(obj.optString("priority", "")),
                updatedAtMs = obj.optLong("updatedAtMs", createdMs)
            )
        }
    }
}

private object ResourceLanePriorityHelper {
    fun parsePriority(raw: String): JobPriority = JobPriority.fromName(raw)
}
