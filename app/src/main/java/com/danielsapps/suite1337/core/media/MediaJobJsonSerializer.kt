package com.danielsapps.suite1337.core.media

import org.json.JSONArray
import org.json.JSONObject

internal object MediaJobJsonSerializer {

    fun serialize(job: MediaJob): String {
        val root = JSONObject()
        root.put("summaryTitle", job.summaryTitle)
        job.explicitOutputUri?.let { root.put("explicitOutputUri", it.toString()) }
        when (job) {
            is MediaJob.StudioExport -> {
                root.put("type", "StudioExport")
                root.put("inputUri", job.inputUri.toString())
                val segArr = JSONArray()
                job.keptSegments.forEach { seg ->
                    segArr.put(JSONObject().put("s", seg.startMs).put("e", seg.endMs))
                }
                root.put("keptSegments", segArr)
                root.put("extractAudioOnly", job.extractAudioOnly)
                job.coverImageToVideoUri?.let { root.put("coverImageToVideoUri", it.toString()) }
                root.put("container", job.container.name)
                root.put("videoCodec", job.videoCodec.name)
                root.put("audioCodec", job.audioCodec.name)
                root.put("videoCrf", job.videoCrf)
                job.videoBitrateBps?.let { root.put("videoBitrateBps", it) }
                job.targetFps?.let { root.put("targetFps", it) }
                job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                root.put("targetAudioBitrateKbps", job.targetAudioBitrateKbps)
                job.targetAudioSampleRateHz?.let { root.put("targetAudioSampleRateHz", it) }
                job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                root.put("lockResolution", job.lockResolution)
                root.put("strictSizeCap", job.strictSizeCap)
                root.put("hdrToSdrToneMap", job.hdrToSdrToneMap)
                root.put("stabilizeVideo", job.stabilizeVideo)
                root.put("stabilizeShakiness", job.stabilizeShakiness)
                root.put("stabilizeSmoothing", job.stabilizeSmoothing)
                root.put("stabilizeZoomPercent", job.stabilizeZoomPercent)
                job.crop?.let { root.put("crop", encodeCrop(it)) }
                root.put("rotationDegrees", job.rotationDegrees)
                root.put("flipHorizontal", job.flipHorizontal)
                root.put("flipVertical", job.flipVertical)
                root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                root.put("aspectFitMode", job.aspectFitMode.name)
                root.put("blurPadRadius", job.blurPadRadius)
                root.put("speedFactor", job.speedFactor.toDouble())
                root.put("smoothMotionInterpolate", job.smoothMotionInterpolate)
                root.put("reverseMode", job.reverseMode.name)
                root.put("watermarkText", job.watermarkText)
                job.watermarkImageUri?.let { root.put("watermarkImageUri", it.toString()) }
                root.put("watermarkPosition", job.watermarkPosition.name)
                root.put("watermarkOpacity", job.watermarkOpacity.toDouble())
                root.put("watermarkScaleFraction", job.watermarkScaleFraction.toDouble())
                root.put("selectedAudioTrackIndex", job.selectedAudioTrackIndex)
                root.put("originalAudioVolumePercent", job.originalAudioVolumePercent)
                job.secondaryAudioUri?.let { root.put("secondaryAudioUri", it.toString()) }
                root.put("secondaryAudioVolumePercent", job.secondaryAudioVolumePercent)
                root.put("secondaryAudioOffsetMs", job.secondaryAudioOffsetMs)
                root.put("loopSecondaryAudio", job.loopSecondaryAudio)
                root.put("secondaryAudioFadeInSec", job.secondaryAudioFadeInSec)
                root.put("secondaryAudioFadeOutSec", job.secondaryAudioFadeOutSec)
                root.put("levelingModeName", job.levelingModeName)
                root.put("voiceFocusModeName", job.voiceFocusModeName)
                root.put("normalizeLufs", job.normalizeLufs)
                root.put("targetLufs", job.targetLufs)
                root.put("denoiseAudio", job.denoiseAudio)
                root.put("removeSilence", job.removeSilence)
                root.put("silenceThresholdDb", job.silenceThresholdDb)
                root.put("minSilenceDurationSec", job.minSilenceDurationSec)
                root.put("fadeInSec", job.fadeInSec)
                root.put("fadeOutSec", job.fadeOutSec)
                root.put("pitchSemitones", job.pitchSemitones.toDouble())
                root.put("audioTempo", job.audioTempo.toDouble())
                root.put("eqPreset", job.eqPreset.name)
                job.soundFontPath?.let { root.put("soundFontPath", it) }
                root.put("subtitleAction", job.subtitleAction.name)
                root.put("selectedSubtitleTrackIndex", job.selectedSubtitleTrackIndex)
                job.externalSubtitleUri?.let { root.put("externalSubtitleUri", it.toString()) }
                job.editedTags?.let { root.put("editedTags", encodeTags(it)) }
                job.coverArtImageUri?.let { root.put("coverArtImageUri", it.toString()) }
                job.lutFilePath?.let { root.put("lutFilePath", it) }
                root.put("lutIntensity", job.lutIntensity.toDouble())
            }
            is MediaJob.CustomFfmpegCommand -> {
                root.put("type", "CustomFfmpegCommand")
                root.put("inputUris", JSONArray().apply { job.inputUris.forEach { put(it.toString()) } })
                root.put("argumentsTemplate", job.argumentsTemplate)
                root.put("outputExtension", job.outputExtension)
                root.put("outputMimeType", job.outputMimeType)
            }
            is MediaJob.TrimConvert -> {
                root.put("type", "TrimConvert")
                root.put("inputUri", job.inputUri.toString())
                root.put("startMs", job.startMs)
                job.endMs?.let { root.put("endMs", it) }
                root.put("videoCodec", job.videoCodec.name)
                root.put("audioCodec", job.audioCodec.name)
                root.put("container", job.container.name)
                job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                root.put("lockResolution", job.lockResolution)
                root.put("strictSizeCap", job.strictSizeCap)
                job.targetAudioBitrateKbps?.let { root.put("targetAudioBitrateKbps", it) }
                job.crop?.let { root.put("crop", encodeCrop(it)) }
                root.put("rotationDegrees", job.rotationDegrees)
                root.put("flipHorizontal", job.flipHorizontal)
                root.put("flipVertical", job.flipVertical)
                root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                root.put("aspectFitMode", job.aspectFitMode.name)
                root.put("speedFactor", job.speedFactor.toDouble())
                job.replacementAudioUri?.let { root.put("replacementAudioUri", it.toString()) }
                root.put("loopReplacementAudio", job.loopReplacementAudio)
            }
            is MediaJob.Split -> {
                root.put("type", "Split")
                root.put("inputUri", job.inputUri.toString())
                root.put("segments", JSONArray().apply {
                    job.segments.forEach { seg -> put(JSONObject().put("s", seg.startMs).put("e", seg.endMs)) }
                })
            }
            is MediaJob.Merge -> {
                root.put("type", "Merge")
                root.put("inputUris", JSONArray().apply { job.inputUris.forEach { put(it.toString()) } })
                if (job.clipSpecs.isNotEmpty()) {
                    root.put("clipSpecs", JSONArray().apply { job.clipSpecs.forEach { put(it.toJson()) } })
                }
                root.put("container", job.container.name)
                root.put("videoCodec", job.videoCodec.name)
                root.put("audioCodec", job.audioCodec.name)
                job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                job.targetFps?.let { root.put("targetFps", it) }
                root.put("transitionType", job.transitionType.name)
                root.put("transitionDurationSec", job.transitionDurationSec.toDouble())
                root.put("aspectNormalization", job.aspectNormalization.name)
                root.put("normalizeLoudness", job.normalizeLoudness)
                root.put("videoCrf", job.videoCrf)
                root.put("audioBitrateKbps", job.audioBitrateKbps)
            }
            is MediaJob.ExtractAudio -> {
                root.put("type", "ExtractAudio")
                root.put("inputUri", job.inputUri.toString())
                root.put("startMs", job.startMs)
                job.endMs?.let { root.put("endMs", it) }
                root.put("audioCodec", job.audioCodec.name)
                root.put("bitrateKbps", job.bitrateKbps)
                job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                job.targetSampleRateHz?.let { root.put("targetSampleRateHz", it) }
            }
            is MediaJob.FrameGrab -> {
                root.put("type", "FrameGrab")
                root.put("inputUri", job.inputUri.toString())
                root.put("timestampMs", job.timestampMs)
                root.put("format", job.format.name)
                root.put("jpegQuality", job.jpegQuality)
            }
            is MediaJob.AnimatedImageExport -> {
                root.put("type", "AnimatedImageExport")
                root.put("inputUri", job.inputUri.toString())
                root.put("startMs", job.startMs)
                job.endMs?.let { root.put("endMs", it) }
                root.put("format", job.format.name)
                root.put("fps", job.fps)
                root.put("widthPx", job.widthPx)
                root.put("loop", job.loop)
            }
            is MediaJob.ExportGif -> {
                root.put("type", "ExportGif")
                root.put("inputUri", job.inputUri.toString())
                root.put("startMs", job.startMs)
                job.endMs?.let { root.put("endMs", it) }
                root.put("fps", job.fps)
                root.put("widthPx", job.widthPx)
                root.put("loop", job.loop)
            }
            is MediaJob.AudioEnhance -> {
                root.put("type", "AudioEnhance")
                root.put("inputUri", job.inputUri.toString())
                root.put("startMs", job.startMs)
                job.endMs?.let { root.put("endMs", it) }
                root.put("outputCodec", job.outputCodec.name)
                root.put("bitrateKbps", job.bitrateKbps)
                job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                job.targetSampleRateHz?.let { root.put("targetSampleRateHz", it) }
                root.put("normalizeLufs", job.normalizeLufs)
                root.put("targetLufs", job.targetLufs)
                root.put("removeSilence", job.removeSilence)
                root.put("silenceThresholdDb", job.silenceThresholdDb)
                root.put("minSilenceDurationSec", job.minSilenceDurationSec)
                root.put("fadeInSec", job.fadeInSec)
                root.put("fadeOutSec", job.fadeOutSec)
                root.put("levelingModeName", job.levelingModeName)
                root.put("voiceFocusModeName", job.voiceFocusModeName)
                job.soundFontPath?.let { root.put("soundFontPath", it) }
            }
            is MediaJob.NormalizeAudio -> {
                root.put("type", "NormalizeAudio")
                root.put("inputUri", job.inputUri.toString())
                root.put("outputCodec", job.outputCodec.name)
                root.put("bitrateKbps", job.bitrateKbps)
                root.put("targetLufs", job.targetLufs)
            }
            is MediaJob.RemoveSilence -> {
                root.put("type", "RemoveSilence")
                root.put("inputUri", job.inputUri.toString())
                root.put("outputCodec", job.outputCodec.name)
                root.put("bitrateKbps", job.bitrateKbps)
                root.put("silenceThresholdDb", job.silenceThresholdDb)
                root.put("minSilenceDurationSec", job.minSilenceDurationSec)
            }
            is MediaJob.StabilizeVideo -> {
                root.put("type", "StabilizeVideo")
                root.put("inputUri", job.inputUri.toString())
                root.put("shakiness", job.shakiness)
                root.put("smoothing", job.smoothing)
                root.put("zoomPercent", job.zoomPercent)
            }
            is MediaJob.ReverseMedia -> {
                root.put("type", "ReverseMedia")
                root.put("inputUri", job.inputUri.toString())
                root.put("reverseVideo", job.reverseVideo)
                root.put("reverseAudio", job.reverseAudio)
            }
            is MediaJob.SubtitleOperation -> {
                root.put("type", "SubtitleOperation")
                root.put("inputUri", job.inputUri.toString())
                job.subtitleUri?.let { root.put("subtitleUri", it.toString()) }
                root.put("mode", job.mode.name)
                root.put("subtitleTrackIndex", job.subtitleTrackIndex)
            }
            is MediaJob.BurnSubtitles -> {
                root.put("type", "BurnSubtitles")
                root.put("inputUri", job.inputUri.toString())
                root.put("subtitleUri", job.subtitleUri.toString())
            }
            is MediaJob.EditMetadataTags -> {
                root.put("type", "EditMetadataTags")
                root.put("inputUri", job.inputUri.toString())
                root.put("tags", encodeTags(job.tags))
            }
            is MediaJob.ConvertImage -> {
                root.put("type", "ConvertImage")
                root.put("inputUri", job.inputUri.toString())
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
                root.put("stripExif", job.stripExif)
                job.lutFilePath?.let { root.put("lutFilePath", it) }
                root.put("lutIntensity", job.lutIntensity.toDouble())
            }
            is MediaJob.CompressImage -> {
                root.put("type", "CompressImage")
                root.put("inputUri", job.inputUri.toString())
                root.put("outputFormat", job.outputFormat.name)
                job.maxDimensionPx?.let { root.put("maxDimensionPx", it) }
                job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                root.put("quality", job.quality)
                root.put("stripExif", job.stripExif)
                root.put("rotationDegrees", job.rotationDegrees)
                root.put("flipHorizontal", job.flipHorizontal)
                root.put("flipVertical", job.flipVertical)
                root.put("dropGainmap", job.dropGainmap)
                job.crop?.let { root.put("crop", encodeCrop(it)) }
                root.put("straightenDegrees", job.straightenDegrees.toDouble())
                root.put("brightness", job.brightness.toDouble())
                root.put("contrast", job.contrast.toDouble())
                root.put("saturation", job.saturation.toDouble())
                root.put("warmth", job.warmth.toDouble())
                job.lutFilePath?.let { root.put("lutFilePath", it) }
                root.put("lutIntensity", job.lutIntensity.toDouble())
            }
            is MediaJob.DevelopRaw -> {
                root.put("type", "DevelopRaw")
                root.put("inputUri", job.inputUri.toString())
                root.put("paramsJson", job.paramsJson)
                root.put("exportFormatName", job.exportFormatName)
                root.put("quality", job.quality)
                job.maxDimensionPx?.let { root.put("maxDimensionPx", it) }
            }
            is MediaJob.FrameImage -> {
                root.put("type", "FrameImage")
                root.put("inputUri", job.inputUri.toString())
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
                job.crop?.let { root.put("crop", encodeCrop(it)) }
                root.put("rotationDegrees", job.rotationDegrees)
                root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                root.put("blurBackgroundRadius", job.blurBackgroundRadius)
                root.put("stripExif", job.stripExif)
            }
            is MediaJob.StripExif -> {
                root.put("type", "StripExif")
                root.put("inputUri", job.inputUri.toString())
            }
            is MediaJob.PhotoSlideshow -> {
                root.put("type", "PhotoSlideshow")
                root.put("imageUris", JSONArray().apply { job.imageUris.forEach { put(it.toString()) } })
                root.put("slideDurationMs", job.slideDurationMs)
                root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                root.put("targetHeightPx", job.targetHeightPx)
                job.audioTrackUri?.let { root.put("audioTrackUri", it.toString()) }
                root.put("loopAudio", job.loopAudio)
                root.put("transition", job.transition.name)
                root.put("transitionDurationMs", job.transitionDurationMs)
            }
            is MediaJob.RepairMedia -> {
                root.put("type", "RepairMedia")
                root.put("inputUri", job.inputUri.toString())
                root.put("mode", job.mode.name)
                job.referenceVideoUri?.let { root.put("referenceVideoUri", it.toString()) }
            }
            is MediaJob.StripTracks -> {
                root.put("type", "StripTracks")
                root.put("inputUri", job.inputUri.toString())
                root.put("keepVideo", job.keepVideo)
                root.put("keepAudioTrackIndices", JSONArray(job.keepAudioTrackIndices))
                root.put("keepSubtitleTrackIndices", JSONArray(job.keepSubtitleTrackIndices))
            }
            is MediaJob.ShiftAudioSync -> {
                root.put("type", "ShiftAudioSync")
                root.put("inputUri", job.inputUri.toString())
                root.put("audioOffsetMs", job.audioOffsetMs)
            }
            is MediaJob.StitchImages -> {
                root.put("type", "StitchImages")
                root.put("inputUris", JSONArray().apply { job.inputUris.forEach { put(it.toString()) } })
                root.put("orientation", job.orientation.name)
                root.put("gapPx", job.gapPx)
                root.put("backgroundColorArgb", job.backgroundColorArgb)
                root.put("normalizeDimensionPx", job.normalizeDimensionPx)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
            }
            is MediaJob.SplitImageGrid -> {
                root.put("type", "SplitImageGrid")
                root.put("inputUri", job.inputUri.toString())
                root.put("rows", job.rows)
                root.put("columns", job.columns)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
            }
            is MediaJob.WatermarkBorderImage -> {
                root.put("type", "WatermarkBorderImage")
                root.put("inputUri", job.inputUri.toString())
                root.put("watermarkMode", job.watermarkMode.name)
                root.put("watermarkText", job.watermarkText)
                job.watermarkLogoUri?.let { root.put("watermarkLogoUri", it.toString()) }
                root.put("watermarkPosition", job.watermarkPosition.name)
                root.put("watermarkOpacity", job.watermarkOpacity.toDouble())
                root.put("watermarkScaleFraction", job.watermarkScaleFraction.toDouble())
                root.put("watermarkColorArgb", job.watermarkColorArgb)
                root.put("borderStyle", job.borderStyle.name)
                root.put("borderWidthPercent", job.borderWidthPercent)
                root.put("borderColorArgb", job.borderColorArgb)
                root.put("polaroidCaption", job.polaroidCaption)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
                root.put("stripExif", job.stripExif)
            }
            is MediaJob.RasterizeSvg -> {
                root.put("type", "RasterizeSvg")
                root.put("inputUri", job.inputUri.toString())
                root.put("targetWidthPx", job.targetWidthPx)
                root.put("targetHeightPx", job.targetHeightPx)
                root.put("backgroundColorArgb", job.backgroundColorArgb)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
            }
            is MediaJob.ExtractAnimatedFrames -> {
                root.put("type", "ExtractAnimatedFrames")
                root.put("inputUri", job.inputUri.toString())
                root.put("frameIndices", JSONArray(job.frameIndices))
                root.put("maxFrames", job.maxFrames)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
            }
            is MediaJob.LayerPhotoComposite -> {
                root.put("type", "LayerPhotoComposite")
                root.put("basePhotoUri", job.basePhotoUri.toString())
                root.put("projectJson", job.projectJson)
                root.put("maxOutputDimensionPx", job.maxOutputDimensionPx)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
                root.put("preserveGainmap", job.preserveGainmap)
            }
            is MediaJob.CollageExport -> {
                root.put("type", "CollageExport")
                root.put("collageJson", job.collageJson)
                root.put("outputFormat", job.outputFormat.name)
                root.put("quality", job.quality)
            }
        }
        return root.toString()
    }

    private fun encodeCrop(c: NormalizedCrop): JSONObject = JSONObject().apply {
        put("l", c.leftFraction.toDouble())
        put("t", c.topFraction.toDouble())
        put("r", c.rightFraction.toDouble())
        put("b", c.bottomFraction.toDouble())
    }

    private fun encodeTags(t: EmbeddedMediaTags): JSONObject = JSONObject().apply {
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("year", t.year)
        put("genre", t.genre)
        put("trackNumber", t.trackNumber)
        put("comment", t.comment)
        put("hasEmbeddedCoverArt", t.hasEmbeddedCoverArt)
    }
}
