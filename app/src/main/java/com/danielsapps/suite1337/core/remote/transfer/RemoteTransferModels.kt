package com.danielsapps.suite1337.core.remote.transfer

import android.content.Context
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import java.io.File
import java.util.UUID

data class RemoteTransferRequest(
    val serviceId: RemoteServiceId,
    val direction: RemoteTransferDirection,
    val title: String,
    val localUriOrPath: String,
    val remotePath: String,
    val mimeType: String = "application/octet-stream",
    val totalBytes: Long = 0L,
    val allowCellularOverride: Boolean = false,
    val isAutoUpload: Boolean = false,
    val sha1Hex: String? = null,
    val bucketId: String? = null
)

sealed interface TransferEnqueueOutcome {
    data class Enqueued(
        val task: RemoteTransferEntity,
        val waitingForWifi: Boolean,
        val deferredForTier1: Boolean
    ) : TransferEnqueueOutcome

    data class Rejected(val reason: String) : TransferEnqueueOutcome
}

sealed interface RemoteTransferExecutionResult {
    data class Succeeded(
        val bytesTransferred: Long,
        val outputUriString: String? = null,
        val tierLabel: String? = null
    ) : RemoteTransferExecutionResult

    data class Checkpointed(
        val bytesTransferred: Long,
        val resumableSessionUri: String? = null,
        val resumableSessionCreatedAtMs: Long = 0L,
        val detail: String
    ) : RemoteTransferExecutionResult

    data class Failed(
        val errorMessage: String,
        val isRetryable: Boolean = false,
        val httpStatusCode: Int? = null,
        val retryAfterSeconds: Long? = null
    ) : RemoteTransferExecutionResult
}

fun interface RemoteTransferExecutor {
    suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult
}

/**
 * Pure-Kotlin codec for persisting & re-running [RemoteTransferRequest] inside Room `activity_history`.
 */
object RemoteTransferRequestCodec {
    private const val RECORD_SEP = "\u001E"
    private const val KV_SEP = "\u001F"

    private fun escape(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace(RECORD_SEP, "\\u001E")
            .replace(KV_SEP, "\\u001F")
            .replace("\n", "\\n")

    private fun unescape(encoded: String): String = buildString(encoded.length) {
        var i = 0
        while (i < encoded.length) {
            if (encoded[i] == '\\' && i + 1 < encoded.length) {
                when {
                    encoded[i + 1] == '\\' -> {
                        append('\\'); i += 2; continue
                    }
                    encoded[i + 1] == 'n' -> {
                        append('\n'); i += 2; continue
                    }
                    encoded.startsWith("\\u001E", startIndex = i) -> {
                        append(RECORD_SEP); i += 6; continue
                    }
                    encoded.startsWith("\\u001F", startIndex = i) -> {
                        append(KV_SEP); i += 6; continue
                    }
                }
            }
            append(encoded[i])
            i++
        }
    }

    fun serialize(request: RemoteTransferRequest): String = listOf(
        "svc" to request.serviceId.id,
        "dir" to request.direction.name,
        "title" to request.title,
        "local" to request.localUriOrPath,
        "remote" to request.remotePath,
        "mime" to request.mimeType,
        "bytes" to request.totalBytes.toString(),
        "cell" to request.allowCellularOverride.toString(),
        "auto" to request.isAutoUpload.toString(),
        "sha1" to request.sha1Hex.orEmpty(),
        "bucket" to request.bucketId.orEmpty()
    ).joinToString(RECORD_SEP) { (k, v) -> "$k$KV_SEP${escape(v)}" }

    fun deserialize(raw: String): RemoteTransferRequest? {
        if (raw.isBlank()) return null
        val map = LinkedHashMap<String, String>()
        raw.split(RECORD_SEP).forEach { entry ->
            val sep = entry.indexOf(KV_SEP)
            if (sep > 0) {
                map[entry.substring(0, sep)] = unescape(entry.substring(sep + 1))
            }
        }
        val serviceId = RemoteServiceId.fromId(map["svc"]) ?: return null
        return RemoteTransferRequest(
            serviceId = serviceId,
            direction = RemoteTransferDirection.fromName(map["dir"]),
            title = map["title"].orEmpty().ifBlank { "Remote Transfer" },
            localUriOrPath = map["local"].orEmpty(),
            remotePath = map["remote"].orEmpty(),
            mimeType = map["mime"].orEmpty().ifBlank { "application/octet-stream" },
            totalBytes = map["bytes"]?.toLongOrNull() ?: 0L,
            allowCellularOverride = map["cell"]?.toBooleanStrictOrNull() ?: false,
            isAutoUpload = map["auto"]?.toBooleanStrictOrNull() ?: false,
            sha1Hex = map["sha1"]?.takeIf { it.isNotBlank() },
            bucketId = map["bucket"]?.takeIf { it.isNotBlank() }
        )
    }
}

interface LocalDiskSpaceProbe {
    fun availableBytes(targetLocalPath: String?): Long?
}

class AndroidStatFsSpaceProbe(
    private val context: Context
) : LocalDiskSpaceProbe {

    override fun availableBytes(targetLocalPath: String?): Long? {
        val candidateDir = resolveProbeDirectory(targetLocalPath) ?: context.filesDir
        val statFsAvailable = runCatching {
            val stat = StatFs(candidateDir.absolutePath)
            if (stat.totalBytes > 0L) stat.availableBytes.coerceAtLeast(0L) else null
        }.getOrNull()
        if (statFsAvailable != null) return statFsAvailable

        return runCatching {
            if (candidateDir.totalSpace > 0L) candidateDir.usableSpace.coerceAtLeast(0L) else null
        }.getOrNull()
    }

    private fun resolveProbeDirectory(raw: String?): File? {
        if (raw.isNullOrBlank()) return context.getExternalFilesDir(null) ?: context.filesDir
        val path = raw.removePrefix("file://").trim()
        if (!path.startsWith("/")) return context.getExternalFilesDir(null) ?: context.filesDir
        var cursor: File? = File(path)
        while (cursor != null && !cursor.exists()) {
            cursor = cursor.parentFile
        }
        return cursor ?: context.filesDir
    }
}

data class ScheduledTransferWorkRecord(
    val taskId: String,
    val workRequestId: String,
    val networkType: NetworkType
)

interface TransferWorkScheduler {
    fun enqueue(taskId: String, allowMobileData: Boolean): String
    fun cancel(taskId: String, workRequestId: String?)
}

/**
 * Schedules background remote transfers purely as standard constrained `WorkManager` workers
 * (no `dataSync` ForegroundService promotion), preserving Android 15/16's 6-hour rolling 24h FGS budget.
 */
class WorkManagerTransferScheduler(
    private val context: Context
) : TransferWorkScheduler {

    override fun enqueue(taskId: String, allowMobileData: Boolean): String {
        val networkType = if (allowMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<RemoteTransferWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_TRANSFER_TASK_ID to taskId))
            .addTag(TAG_REMOTE_TRANSFER)
            .addTag("remote_transfer:$taskId")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(taskId),
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id.toString()
    }

    override fun cancel(taskId: String, workRequestId: String?) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(uniqueWorkName(taskId))
        workRequestId?.let { rawUuid ->
            runCatching { UUID.fromString(rawUuid) }.getOrNull()?.let { wm.cancelWorkById(it) }
        }
    }

    companion object {
        const val KEY_TRANSFER_TASK_ID = "KEY_TRANSFER_TASK_ID"
        const val TAG_REMOTE_TRANSFER = "suite1337_remote_transfer"

        fun uniqueWorkName(taskId: String): String = "remote_transfer_$taskId"
    }
}

class RecordingTransferWorkScheduler : TransferWorkScheduler {
    val scheduled = mutableListOf<ScheduledTransferWorkRecord>()
    val cancelledTaskIds = mutableListOf<String>()

    override fun enqueue(taskId: String, allowMobileData: Boolean): String {
        val reqId = UUID.randomUUID().toString()
        scheduled += ScheduledTransferWorkRecord(
            taskId = taskId,
            workRequestId = reqId,
            networkType = if (allowMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED
        )
        return reqId
    }

    override fun cancel(taskId: String, workRequestId: String?) {
        cancelledTaskIds += taskId
    }
}
