package com.danielsapps.suite1337.core.radio.dvr

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.radio.ParsedIcyTrack
import com.danielsapps.suite1337.core.radio.RadioPlaylistCodec
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import com.danielsapps.suite1337.core.worker.WorkerFgsSessionManager
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Decoupled background WorkManager worker performing lossless live stream DVR recording:
 * - Direct HTTP Icecast/SHOUTcast audio streams use [IcyInterleavedStreamDemuxer] (`icy-metaint`)
 *   with optional auto-splitting on track title changes and ID3v2.4/Vorbis tagging per split.
 * - HLS `.m3u8`, Jellyfin Live TV, `.mkv`, `.ts`, and `.m4a` targets use `FFmpegKit -c copy`.
 * - Exports every finalized segment via `ExportDestinationManager` into
 *   `Music/1337 Suite/Radio Recordings/<SanitizedStation>`.
 * - Handles Android 15–17 FGS `onTimeout()` / preemption by checkpointing remaining duration to
 *   `radio_dvr_checkpoints.json` under `NonCancellable` and returning `Result.retry()`.
 */
class LiveStreamDvrWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val container = (applicationContext as? VideoEditorApplication)?.container
            ?: return@withContext Result.failure()

        val jobId = inputData.getString(LiveStreamDvrManager.KEY_JOB_ID)
            ?.takeIf { it.isNotBlank() } ?: "dvr:$id"
        val stationId = inputData.getString(LiveStreamDvrManager.KEY_STATION_ID).orEmpty()
        val stationName = inputData.getString(LiveStreamDvrManager.KEY_STATION_NAME)
            ?.ifBlank { "Radio" } ?: "Radio"
        val rawUrl = inputData.getString(LiveStreamDvrManager.KEY_STREAM_URL)
            ?.takeIf { it.isNotBlank() } ?: return@withContext Result.failure()
        val containerExt = DvrSegmentNamer.normalizeContainerExt(
            inputData.getString(LiveStreamDvrManager.KEY_CONTAINER_EXT)
        )
        val durationMin = inputData.getInt(LiveStreamDvrManager.KEY_DURATION_MIN, 0)
        val autoSplit = inputData.getBoolean(LiveStreamDvrManager.KEY_AUTO_SPLIT, true)
        val isHlsFlag = inputData.getBoolean(LiveStreamDvrManager.KEY_IS_HLS, false)
        val userAgent = inputData.getString(LiveStreamDvrManager.KEY_USER_AGENT)
            ?.takeIf { it.isNotBlank() } ?: container.radioUserAgent
        val targetStopAtMs = inputData.getLong(LiveStreamDvrManager.KEY_TARGET_STOP_AT_MS, 0L)

        val dvrManager = container.liveStreamDvrManager
        val registry = container.unifiedEditConversionRegistry
        val dataTracker = container.radioDataUsageTracker
        val exportManager = container.exportDestinationManager
        val nowMs = System.currentTimeMillis()
        val checkpointRemainingMs = dvrManager.readCheckpointRemainingMs(jobId)
        val maxDurationMs = when {
            checkpointRemainingMs != null && checkpointRemainingMs > 0L -> checkpointRemainingMs
            targetStopAtMs > nowMs -> targetStopAtMs - nowMs
            durationMin > 0 -> durationMin * 60_000L
            else -> 0L
        }

        val request = LiveDvrRequest(
            jobId = jobId,
            stationId = stationId,
            stationName = stationName,
            streamUrl = rawUrl,
            containerExt = containerExt,
            durationMinutes = durationMin,
            autoSplitOnIcyChange = autoSplit,
            isHlsOrVideoStream = isHlsFlag,
            customUserAgent = userAgent,
            startedAtMs = nowMs,
            targetStopAtMs = if (maxDurationMs > 0L) nowMs + maxDurationMs else 0L
        )

        val helper = MediaNotificationHelper(applicationContext, container.editConversionNotificationController)
        val fgsManager = WorkerFgsSessionManager(
            worker = this@LiveStreamDvrWorker,
            helper = helper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = FgsQuotaType.MEDIA_PROCESSING,
            notificationId = NOTIF_ID_BASE + (jobId.hashCode() and 0x7FFF),
            title = applicationContext.getString(R.string.edit_conv_title_live_stream_dvr, stationName),
            sourceTag = "LiveStreamDvrWorker",
            sessionId = jobId
        )

        val stagingDir = dvrManager.jobStagingDir(jobId)
        val totalCapturedBytes = AtomicLong(0L)
        val totalSplits = AtomicInteger(0)
        val activeTrackRef = AtomicReference<ParsedIcyTrack?>(null)
        val activeStagingRef = AtomicReference<File?>(null)
        var lastUiEmitMs = 0L

        fun publishState(
            state: EditConversionJobState,
            delayReason: EditConversionDelayReason = EditConversionDelayReason.NONE,
            error: String? = null,
            force: Boolean = false
        ) {
            val t = System.currentTimeMillis()
            if (!force && t - lastUiEmitMs < 500L) return
            lastUiEmitMs = t
            val existing = registry.get(jobId)
            val kbDone = (totalCapturedBytes.get() / 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val percent = if (maxDurationMs > 0L) {
                (((t - nowMs).toFloat() / maxDurationMs.toFloat()) * 100f).toInt().coerceIn(0, 99)
            } else {
                0
            }
            val trackLabel = activeTrackRef.get()?.displayLabel.orEmpty()
            registry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.LIVE_STREAM_DVR,
                    rootLabel = stationName,
                    activePath = trackLabel,
                    state = state,
                    delayReason = delayReason,
                    percent = if (state == EditConversionJobState.COMPLETED) 100 else percent,
                    unitsDone = totalSplits.get(),
                    unitsTotal = maxOf(1, totalSplits.get()),
                    itemsDone = kbDone,
                    itemsTotal = kbDone,
                    errorDetail = error,
                    createdAtMs = existing?.createdAtMs ?: nowMs
                )
            )
            dvrManager.updateSessionSnapshot(
                jobId = jobId,
                stationId = stationId,
                stationName = stationName,
                containerExt = containerExt,
                currentTrackTitle = trackLabel,
                capturedBytes = totalCapturedBytes.get(),
                trackSplits = totalSplits.get(),
                stagingFilePath = activeStagingRef.get()?.absolutePath,
                running = state.isIncomplete
            )
        }

        suspend fun exportSegment(segFile: File, track: ParsedIcyTrack?, segIndex: Int) {
            if (!segFile.exists() || segFile.length() < 128L) {
                runCatching { segFile.delete() }
                return
            }
            val tagged = DvrSegmentAudioTagger.tagSegmentLosslessly(segFile, containerExt, stationName, track)
            val fileName = DvrSegmentNamer.buildSegmentFileName(
                stationName = stationName,
                track = track,
                segmentIndex = segIndex,
                containerExt = containerExt
            )
            val relDir = DvrSegmentNamer.buildExportRelativeFolder(stationName)
            runCatching {
                exportManager.exportFile(
                    sourceFile = tagged,
                    extension = containerExt,
                    mimeType = DvrSegmentNamer.mimeTypeForContainer(containerExt),
                    filenameContext = ExportFilenameContext(originalName = fileName, tool = "LiveStreamDvr"),
                    explicitRelativePath = relDir,
                    useDirectDisplayName = fileName,
                    recordInTransferRegistry = false
                )
            }
            if (track != null && stationId.isNotBlank()) {
                runCatching {
                    container.appDatabase.internetRadioDao().insertSongHistory(
                        RadioSongHistoryEntity(
                            stationId = stationId,
                            stationName = stationName,
                            rawStreamTitle = track.rawStreamTitle,
                            artist = track.artist,
                            title = track.title,
                            sourceKind = RadioSongHistoryEntity.SOURCE_DVR_SPLIT,
                            loggedAtMs = System.currentTimeMillis()
                        )
                    )
                }
            }
            runCatching {
                if (tagged != segFile) tagged.delete()
                segFile.delete()
            }
        }

        try {
            publishState(EditConversionJobState.RUNNING, force = true)
            fgsManager.updateProgress(0, stationName)

            val unwrapped = runCatching { container.radioBrowserClient.unwrapPlayableStreamUrl(rawUrl, maxDepth = 2) }
                .getOrNull()
            val playableUrl = unwrapped?.playableUrl ?: rawUrl
            val useFfmpeg = isHlsFlag || unwrapped?.isHls == true ||
                RadioPlaylistCodec.looksLikeHlsUrl(playableUrl) ||
                containerExt in setOf("mkv", "ts", "m4a")

            if (useFfmpeg) {
                val segFile = File(stagingDir, "dvr_stream_${System.currentTimeMillis()}.$containerExt")
                activeStagingRef.set(segFile)
                val cmd = buildString {
                    append("-y -user_agent ").append(quoteArg(userAgent))
                    if (maxDurationMs > 0L) {
                        append(" -t ").append((maxDurationMs / 1000L).coerceAtLeast(1L))
                    }
                    append(" -i ").append(quoteArg(playableUrl))
                    append(" -c copy ").append(quoteArg(segFile.absolutePath))
                }
                val session = FFmpegKit.executeAsync(cmd) {}
                dvrManager.bindFfmpegSession(jobId, session.sessionId)
                try {
                    while (!isStopped && !dvrManager.isUserCancelled(jobId) &&
                        session.returnCode == null
                    ) {
                        totalCapturedBytes.set(segFile.length())
                        publishState(EditConversionJobState.RUNNING)
                        fgsManager.updateProgress(0, stationName)
                        kotlinx.coroutines.delay(500L)
                    }
                    if (isStopped || dvrManager.isUserCancelled(jobId)) {
                        runCatching { FFmpegKit.cancel(session.sessionId) }
                    }
                } finally {
                    dvrManager.clearFfmpegSession(jobId)
                }
                val rc = session.returnCode
                withContext(NonCancellable) {
                    totalCapturedBytes.set(segFile.length())
                    exportSegment(segFile, activeTrackRef.get(), 0)
                }
                if (isStopped && !dvrManager.isUserCancelled(jobId)) {
                    val elapsed = System.currentTimeMillis() - nowMs
                    val rem = if (maxDurationMs > 0L) (maxDurationMs - elapsed).coerceAtLeast(5_000L) else 0L
                    dvrManager.writeCheckpoint(request, rem, totalCapturedBytes.get(), totalSplits.get())
                    publishState(
                        EditConversionJobState.DELAYED,
                        delayReason = EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT,
                        force = true
                    )
                    return@withContext Result.retry()
                }
                if (dvrManager.isUserCancelled(jobId)) {
                    dvrManager.removeCheckpoint(jobId)
                    publishState(EditConversionJobState.CANCELLED, force = true)
                    return@withContext Result.success()
                }
                dvrManager.removeCheckpoint(jobId)
                val ok = rc != null && (ReturnCode.isSuccess(rc) || totalCapturedBytes.get() >= 1024L)
                publishState(
                    if (ok) EditConversionJobState.COMPLETED else EditConversionJobState.FAILED,
                    error = if (ok) null else session.failStackTrace?.take(200),
                    force = true
                )
                return@withContext if (ok) Result.success() else Result.failure()
            }

            // Direct HTTP Icecast/SHOUTcast lossless copy via IcyInterleavedStreamDemuxer.
            val conn = (URL(playableUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Icy-MetaData", "1")
                setRequestProperty("Accept", "*/*")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    publishState(EditConversionJobState.FAILED, error = "HTTP $code", force = true)
                    return@withContext Result.failure()
                }
                val icyMetaInt = conn.getHeaderField("icy-metaint")?.trim()?.toIntOrNull()
                val demuxer = IcyInterleavedStreamDemuxer(
                    icyMetaInt = icyMetaInt,
                    autoSplitOnIcyChange = autoSplit,
                    maxDurationMs = maxDurationMs
                )
                var currentSegFile: File? = null
                val pendingExports = mutableListOf<Triple<File, ParsedIcyTrack?, Int>>()

                conn.inputStream.use { stream ->
                    demuxer.demux(
                        input = stream,
                        sink = object : IcyInterleavedStreamDemuxer.SegmentSink {
                            override fun openNextSegment(track: ParsedIcyTrack?, segmentIndex: Int): OutputStream {
                                val f = File(stagingDir, "seg_${segmentIndex}_${System.currentTimeMillis()}.$containerExt")
                                currentSegFile = f
                                activeStagingRef.set(f)
                                return BufferedOutputStream(FileOutputStream(f), 16 * 1024)
                            }

                            override fun closeCurrentSegment(track: ParsedIcyTrack?, bytesWritten: Long, segmentIndex: Int) {
                                val f = currentSegFile ?: return
                                currentSegFile = null
                                if (bytesWritten >= 128L && f.exists()) {
                                    pendingExports += Triple(f, track, segmentIndex)
                                } else {
                                    runCatching { f.delete() }
                                }
                            }
                        },
                        isCancelled = { isStopped || dvrManager.isUserCancelled(jobId) },
                        onTrackChanged = { track ->
                            activeTrackRef.set(track)
                            publishState(EditConversionJobState.RUNNING, force = true)
                        },
                        onBytesRead = { delta -> dataTracker.onBytesRead(delta) },
                        onProgress = { audioBytes, splits, track ->
                            totalCapturedBytes.set(audioBytes)
                            totalSplits.set(splits)
                            if (track != null) activeTrackRef.set(track)
                            publishState(EditConversionJobState.RUNNING)
                            fgsManager.updateProgressAsync(0, track?.displayLabel ?: stationName)
                        }
                    )
                }

                withContext(NonCancellable) {
                    dataTracker.flushPendingNow()
                    for ((segFile, segTrack, segIdx) in pendingExports) {
                        exportSegment(segFile, segTrack, segIdx)
                    }
                }
            } finally {
                runCatching { conn.disconnect() }
            }

            if (isStopped && !dvrManager.isUserCancelled(jobId)) {
                val elapsed = System.currentTimeMillis() - nowMs
                val rem = if (maxDurationMs > 0L) (maxDurationMs - elapsed).coerceAtLeast(5_000L) else 0L
                dvrManager.writeCheckpoint(request, rem, totalCapturedBytes.get(), totalSplits.get())
                publishState(
                    EditConversionJobState.DELAYED,
                    delayReason = EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT,
                    force = true
                )
                Result.retry()
            } else if (dvrManager.isUserCancelled(jobId)) {
                dvrManager.removeCheckpoint(jobId)
                publishState(EditConversionJobState.CANCELLED, force = true)
                Result.success()
            } else {
                dvrManager.removeCheckpoint(jobId)
                publishState(EditConversionJobState.COMPLETED, force = true)
                Result.success()
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                dataTracker.flushPendingNow()
                if (!dvrManager.isUserCancelled(jobId)) {
                    val elapsed = System.currentTimeMillis() - nowMs
                    val rem = if (maxDurationMs > 0L) (maxDurationMs - elapsed).coerceAtLeast(5_000L) else 0L
                    dvrManager.writeCheckpoint(request, rem, totalCapturedBytes.get(), totalSplits.get())
                    publishState(
                        EditConversionJobState.DELAYED,
                        delayReason = EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT,
                        force = true
                    )
                } else {
                    publishState(EditConversionJobState.CANCELLED, force = true)
                }
            }
            throw ce
        } catch (t: Throwable) {
            publishState(EditConversionJobState.FAILED, error = t.message?.take(200), force = true)
            Result.failure()
        } finally {
            withContext(NonCancellable) {
                fgsManager.endSession()
                if (dvrManager.isUserCancelled(jobId)) {
                    runCatching { stagingDir.deleteRecursively() }
                }
                dvrManager.updateSessionSnapshot(
                    jobId = jobId,
                    stationId = stationId,
                    stationName = stationName,
                    containerExt = containerExt,
                    currentTrackTitle = "",
                    capturedBytes = totalCapturedBytes.get(),
                    trackSplits = totalSplits.get(),
                    stagingFilePath = null,
                    running = false
                )
            }
        }
    }

    private fun quoteArg(raw: String): String =
        "'" + raw.replace("'", "'\\''") + "'"

    companion object {
        private const val NOTIF_ID_BASE = 49_200
    }
}
