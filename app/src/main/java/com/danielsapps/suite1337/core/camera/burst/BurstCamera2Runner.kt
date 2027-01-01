package com.danielsapps.suite1337.core.camera.burst

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import com.danielsapps.suite1337.core.camera.pro.ProLensInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Executes chunked `CameraCaptureSession.captureBurst(...)` sequences (`4`–`24` frames) over a
 * dedicated `YUV_420_888` (and optional `RAW_SENSOR`) [ImageReader], ensuring every incoming
 * [Image] is passed sequentially to the streaming consumer and closed immediately in `finally`.
 *
 * Keeps `ProCameraCaptureController` well under the `800`-line file cap while guaranteeing clean
 * cancellation/abort on `ON_STOP` or `closeAll()`.
 */
class BurstCamera2Runner {
    private val active = AtomicBoolean(false)
    private val aborted = AtomicBoolean(false)
    private val nextDeliveredIndex = AtomicInteger(0)
    private val pendingResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    private val stepByTag = ConcurrentHashMap<String, ExposureBracketStep>()

    @Volatile
    private var activeSchedule: List<ExposureBracketStep> = emptyList()
    @Volatile
    private var onFrameCallback: ((index: Int, total: Int, image: Image, result: TotalCaptureResult?, step: ExposureBracketStep) -> Unit)? = null
    @Volatile
    private var onCompleteCallback: (() -> Unit)? = null
    @Volatile
    private var onAbortCallback: ((String) -> Unit)? = null

    val isBurstActive: Boolean get() = active.get()

    fun beginBurst(
        session: CameraCaptureSession,
        device: CameraDevice,
        lens: ProLensInfo,
        yuvReader: ImageReader,
        rawReader: ImageReader?,
        preferRaw: Boolean,
        schedule: List<ExposureBracketStep>,
        applyBaseControls: (CaptureRequest.Builder) -> Unit,
        handler: Handler,
        onFrame: (index: Int, total: Int, image: Image, result: TotalCaptureResult?, step: ExposureBracketStep) -> Unit,
        onComplete: () -> Unit,
        onAbort: (String) -> Unit
    ) {
        if (!active.compareAndSet(false, true)) {
            onAbort("Another burst capture is already running.")
            return
        }
        aborted.set(false)
        nextDeliveredIndex.set(0)
        pendingResults.clear()
        stepByTag.clear()
        activeSchedule = schedule
        onFrameCallback = onFrame
        onCompleteCallback = onComplete
        onAbortCallback = onAbort

        val useRaw = preferRaw && rawReader != null && lens.supportsRawSensor
        val targetSurface = if (useRaw) rawReader.surface else yuvReader.surface

        val chunks = schedule.chunked(MAX_REQUESTS_PER_CHUNK)
        submitChunk(
            chunks = chunks,
            chunkIndex = 0,
            session = session,
            device = device,
            lens = lens,
            targetSurface = targetSurface,
            applyBaseControls = applyBaseControls,
            handler = handler
        )
    }

    private fun submitChunk(
        chunks: List<List<ExposureBracketStep>>,
        chunkIndex: Int,
        session: CameraCaptureSession,
        device: CameraDevice,
        lens: ProLensInfo,
        targetSurface: android.view.Surface,
        applyBaseControls: (CaptureRequest.Builder) -> Unit,
        handler: Handler
    ) {
        if (aborted.get()) {
            finishAbort("Burst capture aborted.")
            return
        }
        if (chunkIndex >= chunks.size) {
            return
        }
        val chunk = chunks[chunkIndex]
        val requests = ArrayList<CaptureRequest>(chunk.size)
        for (step in chunk) {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(targetSurface)
            applyBaseControls(builder)
            if (lens.supportsManualSensor) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, step.iso.coerceIn(lens.isoRange))
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, step.exposureTimeNs.coerceIn(lens.exposureTimeNsRange))
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, step.evCompensationIndex.coerceIn(lens.evCompensationRange))
            }
            if (step.disableEdgeAndNr) {
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
            } else {
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            }
            val tag = "burst_${step.frameIndex}"
            stepByTag[tag] = step
            builder.setTag(tag)
            requests.add(builder.build())
        }

        val remainingInChunk = AtomicInteger(chunk.size)
        runCatching {
            session.captureBurst(
                requests,
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val ts = result.get(CaptureResult.SENSOR_TIMESTAMP)
                        if (ts != null) pendingResults[ts] = result
                        if (remainingInChunk.decrementAndGet() == 0 && !aborted.get()) {
                            submitChunk(chunks, chunkIndex + 1, session, device, lens, targetSurface, applyBaseControls, handler)
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        if (remainingInChunk.decrementAndGet() == 0 && !aborted.get()) {
                            if (chunkIndex + 1 < chunks.size) {
                                submitChunk(chunks, chunkIndex + 1, session, device, lens, targetSurface, applyBaseControls, handler)
                            } else if (nextDeliveredIndex.get() == 0) {
                                finishAbort("Burst capture failed (${failure.reason})")
                            } else {
                                finishComplete()
                            }
                        }
                    }
                },
                handler
            )
        }.onFailure { err ->
            finishAbort(err.message ?: err.javaClass.simpleName)
        }
    }

    /**
     * Called from the `burstYuvReader` or `rawReader` listener whenever a burst frame arrives.
     * Guarantees [image] is closed in `finally` immediately after synchronous spill consumption.
     */
    fun handleBurstImage(image: Image) {
        try {
            if (!active.get() || aborted.get()) return
            val schedule = activeSchedule
            val idx = nextDeliveredIndex.getAndIncrement()
            if (idx >= schedule.size) return
            val step = schedule[idx]
            val result = pendingResults.remove(image.timestamp)
            onFrameCallback?.invoke(idx, schedule.size, image, result, step)
            if (idx + 1 >= schedule.size) {
                finishComplete()
            }
        } finally {
            runCatching { image.close() }
        }
    }

    fun abort(reason: String = "Burst cancelled.") {
        if (!active.get()) return
        aborted.set(true)
        finishAbort(reason)
    }

    private fun finishComplete() {
        val cb = onCompleteCallback
        clearState()
        cb?.invoke()
    }

    private fun finishAbort(reason: String) {
        val cb = onAbortCallback
        clearState()
        cb?.invoke(reason)
    }

    private fun clearState() {
        active.set(false)
        pendingResults.clear()
        stepByTag.clear()
        activeSchedule = emptyList()
        onFrameCallback = null
        onCompleteCallback = null
        onAbortCallback = null
    }

    companion object {
        private const val MAX_REQUESTS_PER_CHUNK = 8
    }
}
