package com.danielsapps.suite1337.core.radio.dvr

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class LiveDvrRequest(
    val jobId: String = "dvr:${UUID.randomUUID()}",
    val stationId: String,
    val stationName: String,
    val streamUrl: String,
    val containerExt: String = "mp3",
    val durationMinutes: Int = 0,
    val autoSplitOnIcyChange: Boolean = true,
    val isHlsOrVideoStream: Boolean = false,
    val customUserAgent: String = "",
    val startedAtMs: Long = System.currentTimeMillis(),
    val targetStopAtMs: Long = if (durationMinutes > 0) startedAtMs + durationMinutes * 60_000L else 0L
)

data class ActiveDvrSessionSnapshot(
    val jobId: String,
    val stationId: String,
    val stationName: String,
    val containerExt: String,
    val currentTrackTitle: String = "",
    val capturedBytes: Long = 0L,
    val trackSplits: Int = 0,
    val stagingFilePath: String? = null,
    val isRunning: Boolean = true
)

/**
 * Process-wide independent background Live Stream DVR recorder manager completely decoupled from
 * `HybridMediaPlayer` / `FolderAudioSessionController`. Users can record one or more live
 * radio / HLS / Live TV streams silently in the background while playing any other media, and
 * **chase-play** the active staging file at any moment.
 */
class LiveStreamDvrManager(
    context: Context,
    private val editConversionRegistry: UnifiedEditConversionRegistry
) {
    private val appContext = context.applicationContext
    private val checkpointFile = File(appContext.filesDir, CHECKPOINT_FILE_NAME)
    private val stagingRootDir = File(appContext.cacheDir, STAGING_DIR_NAME).apply { mkdirs() }

    private val _activeSessions = MutableStateFlow<Map<String, ActiveDvrSessionSnapshot>>(emptyMap())
    val activeSessions: StateFlow<Map<String, ActiveDvrSessionSnapshot>> = _activeSessions.asStateFlow()

    private val cancelledJobIds = ConcurrentHashMap.newKeySet<String>()
    private val activeFfmpegSessionIds = ConcurrentHashMap<String, Long>()

    fun startRecording(request: LiveDvrRequest): String {
        val safeExt = DvrSegmentNamer.normalizeContainerExt(request.containerExt)
        val normalized = request.copy(containerExt = safeExt)
        cancelledJobIds.remove(normalized.jobId)

        editConversionRegistry.register(
            item = EditConversionJobItem(
                jobId = normalized.jobId,
                kind = EditConversionKind.LIVE_STREAM_DVR,
                rootLabel = normalized.stationName.ifBlank { normalized.streamUrl },
                state = EditConversionJobState.QUEUED,
                createdAtMs = normalized.startedAtMs
            ),
            jobActions = object : EditConversionJobActions {
                override fun pause() { stopRecording(normalized.jobId) }
                override fun resume() { startRecording(normalized) }
                override fun cancel() { stopRecording(normalized.jobId) }
                override fun retry() { startRecording(normalized) }
            }
        )

        _activeSessions.update {
            it + (normalized.jobId to ActiveDvrSessionSnapshot(
                jobId = normalized.jobId,
                stationId = normalized.stationId,
                stationName = normalized.stationName,
                containerExt = safeExt,
                isRunning = true
            ))
        }

        val input = Data.Builder()
            .putString(KEY_JOB_ID, normalized.jobId)
            .putString(KEY_STATION_ID, normalized.stationId)
            .putString(KEY_STATION_NAME, normalized.stationName)
            .putString(KEY_STREAM_URL, normalized.streamUrl)
            .putString(KEY_CONTAINER_EXT, safeExt)
            .putInt(KEY_DURATION_MIN, normalized.durationMinutes)
            .putBoolean(KEY_AUTO_SPLIT, normalized.autoSplitOnIcyChange)
            .putBoolean(KEY_IS_HLS, normalized.isHlsOrVideoStream)
            .putString(KEY_USER_AGENT, normalized.customUserAgent)
            .putLong(KEY_TARGET_STOP_AT_MS, normalized.targetStopAtMs)
            .build()

        val work = OneTimeWorkRequestBuilder<LiveStreamDvrWorker>()
            .setInputData(input)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(TAG_LIVE_STREAM_DVR)
            .addTag("$TAG_JOB_PREFIX${normalized.jobId}")
            .build()

        WorkManager.getInstance(appContext).enqueueUniqueWork(
            "$UNIQUE_WORK_PREFIX${normalized.jobId}",
            ExistingWorkPolicy.REPLACE,
            work
        )
        return normalized.jobId
    }

    fun stopRecording(jobId: String) {
        cancelledJobIds += jobId
        activeFfmpegSessionIds.remove(jobId)?.let { sid ->
            runCatching { com.arthenica.ffmpegkit.FFmpegKit.cancel(sid) }
        }
        removeCheckpoint(jobId)
        WorkManager.getInstance(appContext).cancelUniqueWork("$UNIQUE_WORK_PREFIX$jobId")
        editConversionRegistry.get(jobId)?.let { existing ->
            if (existing.state.isIncomplete) {
                editConversionRegistry.publish(
                    existing.copy(state = EditConversionJobState.CANCELLED, delayReason = EditConversionDelayReason.NONE)
                )
            }
        }
        _activeSessions.update { it - jobId }
    }

    fun stopAllRecordings() {
        val ids = _activeSessions.value.keys.toList()
        ids.forEach(::stopRecording)
    }

    fun isUserCancelled(jobId: String): Boolean = jobId in cancelledJobIds

    fun bindFfmpegSession(jobId: String, sessionId: Long) {
        activeFfmpegSessionIds[jobId] = sessionId
    }

    fun clearFfmpegSession(jobId: String) {
        activeFfmpegSessionIds.remove(jobId)
    }

    fun jobStagingDir(jobId: String): File {
        val safe = jobId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(stagingRootDir, safe).apply { mkdirs() }
    }

    fun getActiveStagingFile(jobId: String): File? {
        val path = _activeSessions.value[jobId]?.stagingFilePath ?: return null
        return File(path).takeIf { it.exists() && it.length() > 0L }
    }

    internal fun updateSessionSnapshot(
        jobId: String,
        stationId: String,
        stationName: String,
        containerExt: String,
        currentTrackTitle: String,
        capturedBytes: Long,
        trackSplits: Int,
        stagingFilePath: String?,
        running: Boolean
    ) {
        if (running) {
            _activeSessions.update {
                it + (jobId to ActiveDvrSessionSnapshot(
                    jobId = jobId,
                    stationId = stationId,
                    stationName = stationName,
                    containerExt = containerExt,
                    currentTrackTitle = currentTrackTitle,
                    capturedBytes = capturedBytes,
                    trackSplits = trackSplits,
                    stagingFilePath = stagingFilePath,
                    isRunning = true
                ))
            }
        } else {
            _activeSessions.update { it - jobId }
        }
    }

    @Synchronized
    fun writeCheckpoint(request: LiveDvrRequest, remainingDurationMs: Long, capturedBytes: Long, splits: Int) {
        val map = loadCheckpointsLocked().toMutableMap()
        map[request.jobId] = ImmichJson.obj(
            "jobId" to request.jobId,
            "stationId" to request.stationId,
            "stationName" to request.stationName,
            "streamUrl" to request.streamUrl,
            "containerExt" to request.containerExt,
            "remainingMs" to remainingDurationMs,
            "autoSplit" to request.autoSplitOnIcyChange,
            "isHls" to request.isHlsOrVideoStream,
            "capturedBytes" to capturedBytes,
            "splits" to splits,
            "updatedAtMs" to System.currentTimeMillis()
        )
        persistCheckpointsLocked(map)
    }

    @Synchronized
    fun readCheckpointRemainingMs(jobId: String): Long? =
        loadCheckpointsLocked()[jobId]?.long("remainingMs")

    @Synchronized
    fun removeCheckpoint(jobId: String) {
        val map = loadCheckpointsLocked().toMutableMap()
        if (map.remove(jobId) != null) persistCheckpointsLocked(map)
    }

    private fun loadCheckpointsLocked(): Map<String, ImmichJsonObject> {
        if (!checkpointFile.exists()) return emptyMap()
        val parsed = runCatching { ImmichJson.parseArrayOrNull(checkpointFile.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return emptyMap()
        val out = LinkedHashMap<String, ImmichJsonObject>()
        for (obj in parsed.objects()) {
            val id = obj.string("jobId") ?: continue
            out[id] = obj
        }
        return out
    }

    private fun persistCheckpointsLocked(map: Map<String, ImmichJsonObject>) {
        val arr = ImmichJson.arr(map.values.toList())
        val encoded = ImmichJson.stringify(arr)
        val tmp = File(checkpointFile.parentFile ?: appContext.filesDir, "$CHECKPOINT_FILE_NAME.tmp")
        runCatching {
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(checkpointFile)) {
                checkpointFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        const val TAG_LIVE_STREAM_DVR = "live_stream_dvr"
        const val TAG_JOB_PREFIX = "dvr_job:"
        const val UNIQUE_WORK_PREFIX = "live_dvr_work_"
        const val CHECKPOINT_FILE_NAME = "radio_dvr_checkpoints.json"
        const val STAGING_DIR_NAME = "radio_dvr_staging"

        const val KEY_JOB_ID = "job_id"
        const val KEY_STATION_ID = "station_id"
        const val KEY_STATION_NAME = "station_name"
        const val KEY_STREAM_URL = "stream_url"
        const val KEY_CONTAINER_EXT = "container_ext"
        const val KEY_DURATION_MIN = "duration_min"
        const val KEY_AUTO_SPLIT = "auto_split"
        const val KEY_IS_HLS = "is_hls"
        const val KEY_USER_AGENT = "user_agent"
        const val KEY_TARGET_STOP_AT_MS = "target_stop_at_ms"
    }
}
