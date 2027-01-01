package com.danielsapps.suite1337.core.camera.pro

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodecInfo
import android.media.MediaRecorder
import android.net.Uri
import android.view.Surface
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.VideoCodecOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages Pro Video `MediaRecorder`, live stereo dBFS audio metering (`AudioRecord` during idle
 * preview, `MediaRecorder.maxAmplitude` during active recording), external USB-C mic routing,
 * and optional post-record GPU `.cube` LUT baking through `Media3Engine`.
 *
 * Strictly never acquires `AudioRecord` or mic tracks unless [recordAudioTrack] is `true` and
 * `RECORD_AUDIO` permission has already been granted.
 */
class ProCameraVideoAudioController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val exportHelper: ProCameraExportHelper,
    private val mediaEngine: MediaEngine,
    private val onStereoLevelDbfs: (left: Float, right: Float) -> Unit,
    private val onRecordingSaved: (ProCameraCaptureOutcome) -> Unit,
    private val onLutBakeProgress: (percent: Int?) -> Unit,
    private val onLutBakeSaved: (String) -> Unit,
    private val onLutBakeError: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordingStem: String = ""
    private var recordingSaveTarget: ProSaveTarget? = null
    private var recordingLutFilePath: String? = null
    private var recordingBakeLut: Boolean = false
    private var recordingColorProfile: ProVideoColorProfile = ProVideoColorProfile.STANDARD_SDR

    private var previewAudioRecord: AudioRecord? = null
    private var meterJob: Job? = null
    @Volatile
    var isRecording: Boolean = false
        private set

    fun getRecordingSurface(): Surface? = mediaRecorder?.surface

    @SuppressLint("MissingPermission")
    fun startPreviewAudioMeter(micSource: ProVideoMicSource, enabled: Boolean) {
        stopPreviewAudioMeter()
        if (!enabled || isRecording) return
        val audioSource = resolveAudioSource(micSource)
        val sampleRate = 48_000
        val channelConfig = AudioFormat.CHANNEL_IN_STEREO
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
        val effectiveChannels = if (minBuf > 0) 2 else 1
        val finalChannelCfg = if (effectiveChannels == 2) channelConfig else AudioFormat.CHANNEL_IN_MONO
        val bufSize = (if (minBuf > 0) minBuf else AudioRecord.getMinBufferSize(sampleRate, finalChannelCfg, AudioFormat.ENCODING_PCM_16BIT))
            .coerceAtLeast(4096)

        val record = runCatching {
            AudioRecord(audioSource, sampleRate, finalChannelCfg, AudioFormat.ENCODING_PCM_16BIT, bufSize)
        }.getOrNull() ?: return

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            return
        }
        if (micSource == ProVideoMicSource.EXTERNAL_USB_C) {
            findExternalMicDevice()?.let { runCatching { record.preferredDevice = it } }
        }
        runCatching { record.startRecording() }.onFailure {
            runCatching { record.release() }
            return
        }
        previewAudioRecord = record
        meterJob = scope.launch(Dispatchers.IO) {
            val pcm = ShortArray(2048)
            try {
                while (isActive && previewAudioRecord === record) {
                    val read = record.read(pcm, 0, pcm.size)
                    if (read > 0) {
                        val (lDb, rDb) = ProCameraMathAndPolicies.computeStereoDbfs(pcm, read, effectiveChannels)
                        onStereoLevelDbfs(lDb, rDb)
                    }
                    delay(65L)
                }
            } finally {
                onStereoLevelDbfs(ProCameraMathAndPolicies.MIN_DBFS, ProCameraMathAndPolicies.MIN_DBFS)
            }
        }
    }

    fun stopPreviewAudioMeter() {
        meterJob?.cancel()
        meterJob = null
        val rec = previewAudioRecord
        previewAudioRecord = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }

    fun prepareRecorder(
        fps: ProVideoFps,
        colorProfile: ProVideoColorProfile,
        recordAudioTrack: Boolean,
        micSource: ProVideoMicSource,
        saveTarget: ProSaveTarget,
        lutFilePath: String?,
        lutOutputMode: ProVideoLutOutputMode,
        orientationHintDeg: Int
    ): Surface? {
        stopPreviewAudioMeter()
        releaseRecorderOnly()

        val stem = "VID_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        val outFile = File(context.cacheDir, "$stem.mp4")
        val useHevc = colorProfile == ProVideoColorProfile.HLG_10BIT || colorProfile == ProVideoColorProfile.FLAT_LOG_CURVE
        val bitrateBps = when {
            fps == ProVideoFps.FPS_60 -> 80_000_000
            colorProfile == ProVideoColorProfile.HLG_10BIT -> 65_000_000
            else -> 50_000_000
        }

        val recorder = MediaRecorder(context)
        return try {
            if (recordAudioTrack) {
                recorder.setAudioSource(resolveAudioSource(micSource))
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.setVideoEncodingBitRate(bitrateBps)
            recorder.setVideoFrameRate(fps.fps)
            recorder.setVideoSize(1920, 1080)
            recorder.setVideoEncoder(if (useHevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            if (colorProfile == ProVideoColorProfile.HLG_10BIT) {
                runCatching {
                    recorder.setVideoEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
                        MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5
                    )
                }
            }
            if (recordAudioTrack) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(192_000)
                recorder.setAudioSamplingRate(48_000)
                recorder.setAudioChannels(2)
            }
            recorder.setOrientationHint((orientationHintDeg % 360 + 360) % 360)
            recorder.prepare()

            mediaRecorder = recorder
            recordingFile = outFile
            recordingStem = stem
            recordingSaveTarget = saveTarget
            recordingLutFilePath = lutFilePath
            recordingBakeLut = lutOutputMode == ProVideoLutOutputMode.BAKE_LUT_MEDIA3_GPU && !lutFilePath.isNullOrBlank()
            recordingColorProfile = colorProfile
            recorder.surface
        } catch (t: Throwable) {
            runCatching { recorder.release() }
            runCatching { outFile.delete() }
            onError(t.message ?: t.javaClass.simpleName)
            null
        }
    }

    fun startPreparedRecording(recordAudioTrack: Boolean): Boolean {
        val rec = mediaRecorder ?: return false
        return runCatching {
            rec.start()
            isRecording = true
            if (recordAudioTrack) {
                meterJob?.cancel()
                meterJob = scope.launch(Dispatchers.IO) {
                    while (isActive && isRecording && mediaRecorder === rec) {
                        val amp = runCatching { rec.maxAmplitude }.getOrDefault(0)
                        val db = ProCameraMathAndPolicies.amplitudeToDbfs(amp)
                        onStereoLevelDbfs(db, db)
                        delay(80L)
                    }
                }
            }
            true
        }.getOrElse { err ->
            releaseAll()
            onError(err.message ?: err.javaClass.simpleName)
            false
        }
    }

    fun stopAndFinalizeRecording() {
        val rec = mediaRecorder
        val file = recordingFile
        val stem = recordingStem
        val target = recordingSaveTarget
        val lutPath = recordingLutFilePath
        val bakeLut = recordingBakeLut
        val profile = recordingColorProfile

        meterJob?.cancel()
        meterJob = null
        isRecording = false
        mediaRecorder = null
        recordingFile = null
        onStereoLevelDbfs(ProCameraMathAndPolicies.MIN_DBFS, ProCameraMathAndPolicies.MIN_DBFS)

        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.reset() }
            runCatching { rec.release() }
        }

        if (file == null || !file.exists() || file.length() <= 0L || target == null) {
            file?.delete()
            return
        }

        scope.launch(Dispatchers.IO) {
            try {
                val (savedUri, savedName) = exportHelper.saveAtomically(
                    sourceFile = file,
                    stem = stem,
                    extension = "mp4",
                    mimeType = "video/mp4",
                    target = target
                )
                onRecordingSaved(
                    ProCameraCaptureOutcome(
                        primaryUri = savedUri,
                        primaryDisplayName = savedName,
                        isDng = false,
                        mimeType = "video/mp4"
                    )
                )

                if (bakeLut && !lutPath.isNullOrBlank()) {
                    bakeCubeLutWithMedia3(
                        sourceUri = savedUri,
                        stem = "${stem}_lut",
                        target = target,
                        lutPath = lutPath,
                        isHlg10 = profile == ProVideoColorProfile.HLG_10BIT
                    )
                }
            } catch (t: Throwable) {
                onError(t.message ?: t.javaClass.simpleName)
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun bakeCubeLutWithMedia3(
        sourceUri: Uri,
        stem: String,
        target: ProSaveTarget,
        lutPath: String,
        isHlg10: Boolean
    ) {
        onLutBakeProgress(0)
        val scratchOut = File(context.cacheDir, "${stem}_bake.mp4")
        try {
            val job = MediaJob.StudioExport(
                inputUri = sourceUri,
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.H264,
                hdrToSdrToneMap = isHlg10,
                lutFilePath = lutPath,
                lutIntensity = 1.0f,
                explicitOutputUri = Uri.fromFile(scratchOut),
                summaryTitle = "Pro Camera .cube LUT Bake"
            )
            mediaEngine.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Running -> onLutBakeProgress(progress.percent)
                    is MediaProgress.Success -> {
                        val (_, bakedName) = exportHelper.saveAtomically(
                            sourceFile = scratchOut,
                            stem = stem,
                            extension = "mp4",
                            mimeType = "video/mp4",
                            target = target
                        )
                        onLutBakeSaved(bakedName)
                    }
                    is MediaProgress.Error -> onLutBakeError(progress.throwable.message ?: "LUT bake error")
                    MediaProgress.Queued -> Unit
                }
            }
        } catch (t: Throwable) {
            onLutBakeError(t.message ?: t.javaClass.simpleName)
        } finally {
            onLutBakeProgress(null)
            scratchOut.delete()
        }
    }

    fun releaseAll() {
        stopPreviewAudioMeter()
        releaseRecorderOnly()
    }

    private fun releaseRecorderOnly() {
        isRecording = false
        val rec = mediaRecorder
        mediaRecorder = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.reset() }
            runCatching { rec.release() }
        }
        recordingFile?.delete()
        recordingFile = null
    }

    private fun resolveAudioSource(micSource: ProVideoMicSource): Int = when (micSource) {
        ProVideoMicSource.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
        ProVideoMicSource.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
        ProVideoMicSource.EXTERNAL_USB_C -> MediaRecorder.AudioSource.DEFAULT
    }

    private fun findExternalMicDevice(): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
        }
    }
}
