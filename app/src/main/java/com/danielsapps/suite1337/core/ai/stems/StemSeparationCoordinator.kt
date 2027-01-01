package com.danielsapps.suite1337.core.ai.stems

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.PreparedMultipartPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Coordinates `44.1 kHz` stereo PCM extraction via `FFmpegKit`, chunked ONNX stem separation
 * (or optional 2-tier Local Wi-Fi GPU offload), **Karaoke / Instrumental Export**, **4-Stem Export**,
 * and **Dialogue Clarity Video Remix** (`-c:v copy` remux).
 */
class StemSeparationCoordinator(
    private val context: Context,
    private val onnxSeparator: OnnxAudioStemSeparator,
    private val exportDestinationManager: ExportDestinationManager,
    private val remoteAiClient: RemoteAiClient? = null
) {
    private val workRootDir: File
        get() = File(context.cacheDir, "stems_work").apply { mkdirs() }

    fun process(request: StemSeparationRequest): Flow<StemSeparationProgress> = channelFlow {
        val runDir = File(workRootDir, "run_${UUID.randomUUID()}").apply { mkdirs() }
        val startedMs = System.currentTimeMillis()
        try {
            val sourceUri = Uri.parse(request.sourceUriString)
            val baseStem = request.displayName.substringBeforeLast('.').ifBlank { "audio" }
            send(StemSeparationProgress.DecodingAudio)

            val pcmFile = File(runDir, "input_stereo_44k.pcm")
            extractStereo44kPcm(sourceUri, pcmFile)

            val fourStems = request.preset == StemWorkflowPreset.FOUR_STEM_SPLIT
            val bundle = if (request.preferRemoteGpu &&
                remoteAiClient != null &&
                request.preset == StemWorkflowPreset.KARAOKE_INSTRUMENTAL
            ) {
                try {
                    tryRemoteStemOffload(sourceUri, runDir, request)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    onnxSeparator.separatePcmFile(
                        pcmStereoFile = pcmFile,
                        outputDir = File(runDir, "stems"),
                        preferredModelId = request.preferredModelId,
                        fourStemRequested = fourStems,
                        onChunkProgress = { idx, total ->
                            send(StemSeparationProgress.SeparatingChunk(idx, total))
                        }
                    )
                }
            } else {
                onnxSeparator.separatePcmFile(
                    pcmStereoFile = pcmFile,
                    outputDir = File(runDir, "stems"),
                    preferredModelId = request.preferredModelId,
                    fourStemRequested = fourStems,
                    onChunkProgress = { idx, total ->
                        send(StemSeparationProgress.SeparatingChunk(idx, total))
                    }
                )
            }
            runCatching { pcmFile.delete() }

            val exportedUris = ArrayList<String>()
            val labels = ArrayList<String>()

            if (request.preset == StemWorkflowPreset.DIALOGUE_CLARITY_VIDEO_REMIX) {
                send(StemSeparationProgress.RemixingVideo)
                val vocalsWav = bundle.stemWavFiles[AudioStemKind.VOCALS]
                    ?: throw IllegalStateException("Vocals stem missing for dialogue remix.")
                val bgWav = bundle.stemWavFiles[AudioStemKind.INSTRUMENTAL]
                    ?: bundle.stemWavFiles[AudioStemKind.OTHER]
                    ?: throw IllegalStateException("Background stem missing for dialogue remix.")

                val remixedMp4 = File(runDir, "${baseStem}_dialogue_remix.mp4")
                remixVideoDialogue(
                    originalUri = sourceUri,
                    vocalsWav = vocalsWav,
                    backgroundWav = bgWav,
                    vocalGainDb = request.vocalGainDb,
                    backgroundGainDb = request.backgroundGainDb,
                    outputMp4 = remixedMp4
                )
                send(StemSeparationProgress.WritingExports)
                val savedUri = exportDestinationManager.exportFile(
                    sourceFile = remixedMp4,
                    extension = "mp4",
                    mimeType = "video/mp4",
                    filenameContext = ExportFilenameContext(
                        originalName = request.displayName,
                        tool = "dialogue_remix"
                    ),
                    useDirectDisplayName = "${baseStem}_dialogue_remix.mp4"
                )
                exportedUris += savedUri.toString()
                labels += "Dialogue Remix"
            } else {
                send(StemSeparationProgress.WritingExports)
                bundle.stemWavFiles.forEach { (kind, wavFile) ->
                    if (!wavFile.isFile || wavFile.length() == 0L) return@forEach
                    val m4aFile = File(runDir, "${baseStem}_${kind.id}.m4a")
                    val encoded = try {
                        transcodeWavToM4a(wavFile, m4aFile)
                        m4aFile
                    } catch (ce: CancellationException) {
                        runCatching { m4aFile.delete() }
                        throw ce
                    } catch (_: Throwable) {
                        runCatching { m4aFile.delete() }
                        wavFile
                    }
                    val ext = encoded.extension.lowercase(Locale.US)
                    val mime = if (ext == "m4a") "audio/mp4" else "audio/wav"
                    val outName = "${baseStem}_${kind.id}.$ext"
                    val uri = exportDestinationManager.exportFile(
                        sourceFile = encoded,
                        extension = ext,
                        mimeType = mime,
                        filenameContext = ExportFilenameContext(
                            originalName = request.displayName,
                            tool = "stems_${kind.id}"
                        ),
                        useDirectDisplayName = outName
                    )
                    exportedUris += uri.toString()
                    labels += kind.id.replaceFirstChar { it.uppercase() }
                }
            }

            val previewPaths = LinkedHashMap<AudioStemKind, String>()
            if (bundle.stemWavFiles.size >= 2) {
                val previewDir = File(context.cacheDir, "stems_mixer_preview")
                runCatching { previewDir.deleteRecursively() }
                previewDir.mkdirs()
                bundle.stemWavFiles.forEach { (kind, srcWav) ->
                    if (srcWav.isFile && srcWav.length() > 44L) {
                        val dst = File(previewDir, "${kind.id}.wav")
                        if (runCatching { srcWav.copyTo(dst, overwrite = true) }.isSuccess) {
                            previewPaths[kind] = dst.absolutePath
                        }
                    }
                }
            }

            send(
                StemSeparationProgress.Completed(
                    StemSeparationResult(
                        exportedUriStrings = exportedUris,
                        stemLabels = labels,
                        engineLabel = bundle.engineLabel,
                        durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                        previewStemWavPaths = previewPaths
                    )
                )
            )
        } finally {
            runCatching { runDir.deleteRecursively() }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun tryRemoteStemOffload(
        sourceUri: Uri,
        runDir: File,
        request: StemSeparationRequest
    ): OnnxAudioStemSeparator.StemFileBundle {
        val client = remoteAiClient ?: throw IllegalStateException("Remote client unavailable")
        val tmpBytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to read audio input")
        val resp = client.executeMultipart(
            serviceId = RemoteServiceId.SNAPOTTER,
            sourcePathOrUri = sourceUri.toString(),
            payloadBuilder = {
                PreparedMultipartPayload(
                    path = "/api/v1/pipelines/separate_stems/run",
                    parts = listOf(
                        MultipartPart.BinaryFile("file", request.displayName, "audio/mpeg", tmpBytes),
                        MultipartPart.TextField("preset", request.preset.id)
                    )
                )
            }
        )
        val outWav = File(runDir, "stems/instrumental.wav").apply {
            parentFile?.mkdirs()
            writeBytes(resp.bodyBytes)
        }
        return OnnxAudioStemSeparator.StemFileBundle(
            stemWavFiles = mapOf(AudioStemKind.INSTRUMENTAL to outWav),
            engineLabel = "SnapOtter GPU"
        )
    }

    private suspend fun extractStereo44kPcm(sourceUri: Uri, outPcm: File) {
        val inputPath = resolveFfmpegInput(sourceUri)
        val args = arrayOf(
            "-y",
            "-i", inputPath,
            "-vn",
            "-ac", "2",
            "-ar", StemOverlapWindowMath.DEFAULT_SAMPLE_RATE.toString(),
            "-f", "s16le",
            "-acodec", "pcm_s16le",
            outPcm.absolutePath
        )
        val session = FfmpegCancelableRunner.executeArguments(args)
        val rc = session.returnCode
        if (!ReturnCode.isSuccess(rc)) {
            runCatching { outPcm.delete() }
            if (ReturnCode.isCancel(rc)) throw CancellationException("Audio decode cancelled")
            throw IllegalStateException("Could not decode stereo audio for stem separation.")
        }
    }

    private suspend fun transcodeWavToM4a(wavFile: File, m4aFile: File) {
        val args = arrayOf(
            "-y",
            "-i", wavFile.absolutePath,
            "-c:a", "aac",
            "-b:a", "256k",
            "-movflags", "+faststart",
            m4aFile.absolutePath
        )
        val session = FfmpegCancelableRunner.executeArguments(args)
        val rc = session.returnCode
        if (!ReturnCode.isSuccess(rc)) {
            runCatching { m4aFile.delete() }
            if (ReturnCode.isCancel(rc)) throw CancellationException("AAC export cancelled")
            throw IllegalStateException("AAC export failed.")
        }
    }

    private suspend fun remixVideoDialogue(
        originalUri: Uri,
        vocalsWav: File,
        backgroundWav: File,
        vocalGainDb: Float,
        backgroundGainDb: Float,
        outputMp4: File
    ) {
        val vDb = String.format(Locale.US, "%.1fdB", vocalGainDb.coerceIn(-24f, 18f))
        val bDb = String.format(Locale.US, "%.1fdB", backgroundGainDb.coerceIn(-36f, 12f))
        val filter = "[1:a]volume=$vDb[v];[2:a]volume=$bDb[bg];[v][bg]amix=inputs=2:normalize=0:dropout_transition=0[aout]"
        val inputPath = resolveFfmpegInput(originalUri)
        val args = arrayOf(
            "-y",
            "-i", inputPath,
            "-i", vocalsWav.absolutePath,
            "-i", backgroundWav.absolutePath,
            "-filter_complex", filter,
            "-map", "0:v:0",
            "-map", "[aout]",
            "-c:v", "copy",
            "-c:a", "aac",
            "-b:a", "192k",
            "-shortest",
            "-movflags", "+faststart",
            outputMp4.absolutePath
        )
        val session = FfmpegCancelableRunner.executeArguments(args)
        val rc = session.returnCode
        if (!ReturnCode.isSuccess(rc)) {
            runCatching { outputMp4.delete() }
            if (ReturnCode.isCancel(rc)) throw CancellationException("Video remix cancelled")
            throw IllegalStateException("Could not remix dialogue track into video.")
        }
    }

    private fun resolveFfmpegInput(uri: Uri): String = when (uri.scheme) {
        "file" -> uri.path ?: uri.toString()
        "content" -> FFmpegKitConfig.getSafParameterForRead(context, uri)
            ?: throw IllegalStateException("Could not open source file for FFmpeg.")
        else -> uri.toString()
    }
}
