package com.danielsapps.suite1337.core.studio.merge

import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.VideoCodecOption
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MergePlanInput(
    val metas: List<MediaMetadataInfo>,
    val clipSpecs: List<MergeClipSpec>,
    val inputPaths: List<String>,
    val concatListFilePath: String,
    val outputPath: String,
    val container: ContainerFormat = ContainerFormat.MP4,
    val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
    val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
    val targetHeightPx: Int? = null,
    val targetFps: Int? = null,
    val transitionType: MergeTransitionType = MergeTransitionType.CUT,
    val transitionDurationSec: Float = 1.0f,
    val aspectNormalization: MergeAspectNormalization = MergeAspectNormalization.LETTERBOX,
    val normalizeLoudness: Boolean = false,
    val videoCrf: Int = 21,
    val audioBitrateKbps: Int = 192
)

data class MergeCommandPlan(
    val isLosslessConcat: Boolean,
    val concatScriptContent: String?,
    val ffmpegArgs: List<String>,
    val estimatedDurationMs: Long,
    val concatReport: LosslessConcatReport
)

/**
 * Pure-Kotlin command builder for Multi-Clip Video & Audio Merger:
 * - **Lossless Concat (`-f concat -safe 0 -c copy`)** when [ContainerCodecCompatibilityGuard.evaluateLosslessConcat]
 *   confirms identical codec, profile, resolution, pixel format, and audio layout.
 * - **Single-Pass Normalized Crossfade Join** (`xfade` / `acrossfade` with *Cut*, *Crossfade*,
 *   *Dip to Black*, *Wipe*, *Letterbox* or *Blurred Pad*, FPS alignment, per-clip trim & gain,
 *   and optional `loudnorm`).
 */
object MultiClipMergeCommandBuilder {

    fun build(plan: MergePlanInput): MergeCommandPlan {
        require(plan.metas.size >= 2) { "Merge requires at least 2 clips" }
        require(plan.metas.size == plan.inputPaths.size) { "Input paths must match clip metadata count" }

        val effectiveSpecs = plan.metas.mapIndexed { idx, meta ->
            plan.clipSpecs.getOrNull(idx) ?: MergeClipSpec(uri = meta.uri)
        }
        val hasGainOrLoudnorm = plan.normalizeLoudness || effectiveSpecs.any { it.hasGainChange }
        val hasTransition = plan.transitionType.usesXfade && plan.metas.any { it.hasVideo }

        val concatReport = ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
            sources = plan.metas,
            hasTransition = hasTransition,
            hasGainOrLoudnorm = hasGainOrLoudnorm,
            videoCodec = plan.videoCodec,
            audioCodec = plan.audioCodec,
            targetHeightPx = plan.targetHeightPx,
            targetFps = plan.targetFps
        )

        val clipDurationsMs = plan.metas.mapIndexed { idx, meta ->
            val (s, e) = effectiveSpecs[idx].effectiveRangeMs(meta.durationMs)
            (e - s).coerceAtLeast(100L)
        }

        if (concatReport.canLosslessConcat) {
            val script = buildConcatScript(plan.inputPaths, plan.metas, effectiveSpecs)
            val totalMs = clipDurationsMs.sum().coerceAtLeast(200L)
            val args = mutableListOf(
                "-y",
                "-f", "concat",
                "-safe", "0",
                "-i", plan.concatListFilePath,
                "-c", "copy"
            )
            if (plan.container in setOf(ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.MOV, ContainerFormat.M4A)) {
                args += listOf("-movflags", "+faststart")
            }
            args += plan.outputPath
            return MergeCommandPlan(
                isLosslessConcat = true,
                concatScriptContent = script,
                ffmpegArgs = args,
                estimatedDurationMs = totalMs,
                concatReport = concatReport
            )
        }

        // Single-pass Normalized Join (xfade / acrossfade / concat filtergraph)
        val hasAnyVideo = plan.metas.any { it.hasVideo } && !plan.container.isAudioOnly
        val hasAnyAudio = plan.metas.any { it.hasAudio } && plan.audioCodec != AudioCodecOption.MUTE
        val useXfade = plan.transitionType.usesXfade

        val outDims = if (hasAnyVideo) resolveOutputDimensions(plan.metas, plan.targetHeightPx) else null
        val outFps = if (hasAnyVideo) resolveOutputFps(plan.metas, plan.targetFps) else null
        val requestedTransSec = plan.transitionDurationSec.coerceIn(0.3f, 3.0f).toDouble()

        val args = mutableListOf("-y")
        for (path in plan.inputPaths) {
            args += listOf("-i", path)
        }

        val filterParts = mutableListOf<String>()

        if (hasAnyVideo && outDims != null && outFps != null) {
            val (outW, outH) = outDims
            for (i in plan.metas.indices) {
                val meta = plan.metas[i]
                val spec = effectiveSpecs[i]
                val (sMs, eMs) = spec.effectiveRangeMs(meta.durationMs)
                val durSec = fmtSec((eMs - sMs).coerceAtLeast(100L))
                if (meta.hasVideo) {
                    val base = "[$i:v:0]trim=start=${fmtSec(sMs)}:end=${fmtSec(eMs)},setpts=PTS-STARTPTS,fps=$outFps"
                    when (plan.aspectNormalization) {
                        MergeAspectNormalization.LETTERBOX -> {
                            filterParts += "$base,scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:black,format=yuv420p,setsar=1,settb=AVTB[v$i]"
                        }
                        MergeAspectNormalization.BLURRED_PAD -> {
                            filterParts += "$base,split=2[vbg$i][vfg$i]"
                            filterParts += "[vbg$i]scale=$outW:$outH:force_original_aspect_ratio=increase,crop=$outW:$outH,boxblur=24:2[vbgb$i]"
                            filterParts += "[vfg$i]scale=$outW:$outH:force_original_aspect_ratio=decrease[vfgs$i]"
                            filterParts += "[vbgb$i][vfgs$i]overlay=(W-w)/2:(H-h)/2,format=yuv420p,setsar=1,settb=AVTB[v$i]"
                        }
                    }
                } else {
                    // Audio-only clip mixed into a video merge gets a clean black frame bed.
                    filterParts += "color=c=black:s=${outW}x${outH}:r=$outFps:d=$durSec,format=yuv420p,setsar=1,settb=AVTB[v$i]"
                }
            }
        }

        if (hasAnyAudio) {
            for (i in plan.metas.indices) {
                val meta = plan.metas[i]
                val spec = effectiveSpecs[i]
                val (sMs, eMs) = spec.effectiveRangeMs(meta.durationMs)
                val durSec = fmtSec((eMs - sMs).coerceAtLeast(100L))
                if (meta.hasAudio) {
                    val gainExpr = if (spec.hasGainChange) {
                        String.format(Locale.US, ",volume=%.2fdB", spec.gainDb.coerceIn(-12f, 12f))
                    } else ""
                    filterParts += "[$i:a:0]atrim=start=${fmtSec(sMs)}:end=${fmtSec(eMs)},asetpts=PTS-STARTPTS$gainExpr,aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a$i]"
                } else {
                    filterParts += "anullsrc=channel_layout=stereo:sample_rate=48000,atrim=0:$durSec,asetpts=PTS-STARTPTS[a$i]"
                }
            }
        }

        // Track cumulative timeline length for exact xfade offset calculation
        var cumulativeMs = clipDurationsMs[0].toDouble()
        val videoOutLabel: String?
        val audioOutLabel: String?

        if (useXfade) {
            val transitionName = plan.transitionType.xfadeName ?: "fade"
            var prevV = "[v0]"
            var prevA = "[a0]"
            val boundaryDursSec = DoubleArray(plan.metas.size - 1)
            for (i in 1 until plan.metas.size) {
                val nextDurMs = clipDurationsMs[i].toDouble()
                val maxSafeTransSec = min(cumulativeMs, nextDurMs) * 0.45 / 1000.0
                val effTransSec = min(requestedTransSec, max(0.05, maxSafeTransSec))
                boundaryDursSec[i - 1] = effTransSec
                val offsetSec = max(0.0, (cumulativeMs / 1000.0) - effTransSec)
                val isLast = i == plan.metas.lastIndex

                if (hasAnyVideo) {
                    val outV = if (isLast) "[vout]" else "[vx$i]"
                    filterParts += "$prevV[v$i]xfade=transition=$transitionName:duration=${fmtDouble(effTransSec)}:offset=${fmtDouble(offsetSec)}$outV"
                    prevV = outV
                }
                if (hasAnyAudio) {
                    val outA = if (isLast && !plan.normalizeLoudness) "[aout]" else "[ax$i]"
                    filterParts += "$prevA[a$i]acrossfade=d=${fmtDouble(effTransSec)}:c1=tri:c2=tri$outA"
                    prevA = outA
                }
                cumulativeMs = cumulativeMs + nextDurMs - (effTransSec * 1000.0)
            }
            if (hasAnyAudio && plan.normalizeLoudness) {
                filterParts += "${prevA}loudnorm=I=-16:TP=-1.5:LRA=11[aout]"
                audioOutLabel = "[aout]"
            } else {
                audioOutLabel = if (hasAnyAudio) prevA else null
            }
            videoOutLabel = if (hasAnyVideo) prevV else null
        } else {
            val count = plan.metas.size
            if (hasAnyVideo) {
                val vInputs = (0 until count).joinToString("") { "[v$it]" }
                filterParts += "${vInputs}concat=n=$count:v=1:a=0[vout]"
                videoOutLabel = "[vout]"
            } else {
                videoOutLabel = null
            }
            if (hasAnyAudio) {
                val aInputs = (0 until count).joinToString("") { "[a$it]" }
                val concatAOut = if (plan.normalizeLoudness) "[aconcat]" else "[aout]"
                filterParts += "${aInputs}concat=n=$count:v=0:a=1$concatAOut"
                if (plan.normalizeLoudness) {
                    filterParts += "${concatAOut}loudnorm=I=-16:TP=-1.5:LRA=11[aout]"
                }
                audioOutLabel = "[aout]"
            } else {
                audioOutLabel = null
            }
            cumulativeMs = clipDurationsMs.sum().toDouble()
        }

        if (filterParts.isNotEmpty()) {
            args += listOf("-filter_complex", filterParts.joinToString(";"))
        }
        if (videoOutLabel != null) {
            args += listOf("-map", videoOutLabel)
            args += videoEncoderArgs(plan.videoCodec, plan.videoCrf)
        } else {
            args += "-vn"
        }
        if (audioOutLabel != null) {
            args += listOf("-map", audioOutLabel)
            args += audioEncoderArgs(plan.audioCodec, plan.container, plan.audioBitrateKbps)
        } else {
            args += "-an"
        }

        if (plan.container in setOf(ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.MOV, ContainerFormat.M4A)) {
            args += listOf("-movflags", "+faststart")
        }
        args += plan.outputPath

        return MergeCommandPlan(
            isLosslessConcat = false,
            concatScriptContent = null,
            ffmpegArgs = args,
            estimatedDurationMs = cumulativeMs.toLong().coerceAtLeast(200L),
            concatReport = concatReport
        )
    }

    internal fun buildConcatScript(
        inputPaths: List<String>,
        metas: List<MediaMetadataInfo>,
        specs: List<MergeClipSpec>
    ): String = buildString {
        for (i in inputPaths.indices) {
            val escaped = inputPaths[i].replace("'", "'\\''")
            append("file '").append(escaped).append("'\n")
            val meta = metas[i]
            val spec = specs[i]
            if (spec.isTrimmed(meta.durationMs)) {
                val (s, e) = spec.effectiveRangeMs(meta.durationMs)
                append("inpoint ").append(fmtSec(s)).append('\n')
                append("outpoint ").append(fmtSec(e)).append('\n')
            }
        }
    }

    fun resolveOutputDimensions(metas: List<MediaMetadataInfo>, targetHeightPx: Int?): Pair<Int, Int> {
        val firstV = metas.firstOrNull { it.hasVideo }?.videoStream
        val baseH = (targetHeightPx ?: firstV?.displayHeight ?: 1080).coerceIn(240, 2160)
        val evenH = (baseH / 2) * 2
        val aspect = if (firstV != null && firstV.displayHeight > 0 && firstV.displayWidth > 0) {
            firstV.displayWidth.toFloat() / firstV.displayHeight.toFloat()
        } else {
            16f / 9f
        }
        val rawW = (evenH * aspect).roundToInt().coerceIn(240, 3840)
        val evenW = max(16, (rawW / 2) * 2)
        return evenW to evenH
    }

    fun resolveOutputFps(metas: List<MediaMetadataInfo>, targetFps: Int?): Int {
        if (targetFps != null) return targetFps.coerceIn(15, 120)
        val maxSrc = metas.mapNotNull { it.videoStream?.frameRate }.maxOrNull() ?: 30f
        return when {
            maxSrc >= 55f -> 60
            maxSrc >= 45f -> 50
            maxSrc >= 28f -> 30
            maxSrc >= 23f -> 24
            else -> 30
        }
    }

    private fun videoEncoderArgs(codec: VideoCodecOption, crf: Int): List<String> {
        val safeCrf = crf.coerceIn(16, 36)
        return when (codec) {
            VideoCodecOption.HEVC -> listOf("-c:v", "libx265", "-preset", "medium", "-crf", safeCrf.toString(), "-tag:v", "hvc1", "-pix_fmt", "yuv420p")
            VideoCodecOption.VP9 -> listOf("-c:v", "libvpx-vp9", "-crf", (safeCrf + 4).toString(), "-b:v", "0", "-pix_fmt", "yuv420p")
            VideoCodecOption.AV1 -> listOf("-c:v", "libsvtav1", "-crf", (safeCrf + 4).toString(), "-preset", "8", "-pix_fmt", "yuv420p")
            else -> listOf("-c:v", "libx264", "-preset", "medium", "-crf", safeCrf.toString(), "-pix_fmt", "yuv420p")
        }
    }

    private fun audioEncoderArgs(codec: AudioCodecOption, container: ContainerFormat, bitrateKbps: Int): List<String> {
        val kbps = bitrateKbps.coerceIn(64, 512)
        val effective = if (codec == AudioCodecOption.MATCH_SOURCE) {
            when (container) {
                ContainerFormat.WEBM, ContainerFormat.OPUS, ContainerFormat.OPUS_OGG -> AudioCodecOption.OPUS
                ContainerFormat.FLAC -> AudioCodecOption.FLAC
                ContainerFormat.MP3 -> AudioCodecOption.MP3
                ContainerFormat.WAV -> AudioCodecOption.PCM_16
                else -> AudioCodecOption.AAC
            }
        } else {
            codec
        }
        return when (effective) {
            AudioCodecOption.OPUS -> listOf("-c:a", "libopus", "-b:a", "${kbps}k")
            AudioCodecOption.VORBIS -> listOf("-c:a", "libvorbis", "-b:a", "${kbps}k")
            AudioCodecOption.MP3 -> listOf("-c:a", "libmp3lame", "-b:a", "${kbps}k")
            AudioCodecOption.FLAC -> listOf("-c:a", "flac")
            AudioCodecOption.ALAC -> listOf("-c:a", "alac")
            AudioCodecOption.PCM_16 -> listOf("-c:a", "pcm_s16le")
            AudioCodecOption.PCM_24 -> listOf("-c:a", "pcm_s24le")
            AudioCodecOption.AC3 -> listOf("-c:a", "ac3", "-b:a", "${kbps}k")
            AudioCodecOption.EAC3 -> listOf("-c:a", "eac3", "-b:a", "${kbps}k")
            else -> listOf("-c:a", "aac", "-b:a", "${kbps}k")
        }
    }

    fun formatSignedDb(db: Float): String {
        return when {
            abs(db) < 0.05f -> "0.0"
            db > 0f -> String.format(Locale.US, "+%.1f", db)
            else -> String.format(Locale.US, "%.1f", db)
        }
    }

    private fun fmtSec(ms: Long): String = String.format(Locale.US, "%.3f", ms.coerceAtLeast(0L) / 1000.0)
    private fun fmtDouble(sec: Double): String = String.format(Locale.US, "%.3f", sec.coerceAtLeast(0.0))
}
