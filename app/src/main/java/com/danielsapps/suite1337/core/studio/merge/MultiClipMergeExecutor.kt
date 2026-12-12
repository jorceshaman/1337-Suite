package com.danielsapps.suite1337.core.studio.merge

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import java.io.File

/**
 * Executes [MediaJob.Merge] via [MultiClipMergeCommandBuilder] inside [FullGplFfmpegDelegate]:
 * runs instant `-f concat -safe 0 -c copy` when streams match, or single-pass `xfade`/`acrossfade`
 * normalized join otherwise, exporting through [ScopedMediaStorage.commitScratchFile]
 * (`ExportDestinationManager`) and cleaning up every scratch file in `finally`.
 */
class MultiClipMergeExecutor(
    private val inspector: MediaInspector,
    private val streamInspector: MediaStreamInspector?,
    private val storage: ScopedMediaStorage,
    private val executeFfmpeg: suspend (
        args: List<String>,
        totalDurationMs: Long,
        statusMessage: String,
        isRemuxing: Boolean,
        emitProgress: suspend (MediaProgress) -> Unit
    ) -> Unit
) {
    suspend fun execute(
        job: MediaJob.Merge,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val effectiveUris = if (job.clipSpecs.isNotEmpty()) {
            job.clipSpecs.map { it.uri }
        } else {
            job.inputUris
        }
        require(effectiveUris.size >= 2) { "Merge requires at least 2 clips." }

        val metas = effectiveUris.map { uri ->
            runCatching { streamInspector?.inspectStreams(uri) ?: inspector.inspect(uri) }
                .getOrElse { inspector.inspect(uri) }
        }
        val allAudioOnly = metas.none { it.hasVideo } || job.container.isAudioOnly
        val outExt = if (allAudioOnly) {
            if (job.container.isAudioOnly) job.container.extension else "m4a"
        } else {
            if (job.container.isAudioOnly) "mp4" else job.container.extension
        }
        val outMime = if (allAudioOnly) {
            if (job.container.isAudioOnly) job.container.mimeType else "audio/mp4"
        } else {
            if (job.container.isAudioOnly) "video/mp4" else job.container.mimeType
        }

        val inputFiles = mutableListOf<File>()
        val listFile = storage.createScratchFile("concat_list", "txt")
        val outputScratch = storage.createScratchFile("merge_out", outExt)

        try {
            metas.forEachIndexed { idx, info ->
                inputFiles += storage.copyUriToScratchFile(info.uri, "mrg_$idx", info.containerExtension)
            }
            val plan = MultiClipMergeCommandBuilder.build(
                MergePlanInput(
                    metas = metas,
                    clipSpecs = job.clipSpecs,
                    inputPaths = inputFiles.map { it.absolutePath },
                    concatListFilePath = listFile.absolutePath,
                    outputPath = outputScratch.absolutePath,
                    container = job.container,
                    videoCodec = job.videoCodec,
                    audioCodec = job.audioCodec,
                    targetHeightPx = job.targetHeightPx,
                    targetFps = job.targetFps,
                    transitionType = job.transitionType,
                    transitionDurationSec = job.transitionDurationSec,
                    aspectNormalization = job.aspectNormalization,
                    normalizeLoudness = job.normalizeLoudness,
                    videoCrf = job.videoCrf,
                    audioBitrateKbps = job.audioBitrateKbps
                )
            )
            if (plan.isLosslessConcat && plan.concatScriptContent != null) {
                listFile.writeText(plan.concatScriptContent, Charsets.UTF_8)
            }

            val statusMsg = if (plan.isLosslessConcat) {
                storage.getString(R.string.merge_status_lossless_concat)
            } else {
                storage.getString(R.string.merge_status_normalized_join, metas.size)
            }

            executeFfmpeg(
                plan.ffmpegArgs,
                plan.estimatedDurationMs,
                statusMsg,
                plan.isLosslessConcat,
                emitProgress
            )

            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${metas.first().fileName.substringBeforeLast('.')}_merged",
                extension = outExt,
                mimeType = outMime
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = plan.isLosslessConcat
                )
            )
        } finally {
            inputFiles.forEach { runCatching { it.delete() } }
            runCatching { listFile.delete() }
            runCatching { outputScratch.delete() }
        }
    }
}
