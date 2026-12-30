package com.danielsapps.suite1337.core.media

import android.net.Uri
import com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization
import com.danielsapps.suite1337.core.studio.merge.MergeClipSpec
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import org.json.JSONObject

internal object MediaJobJsonDeserializer {

    fun deserialize(json: String): MediaJob {
        val root = JSONObject(json)
        val title = root.optString("summaryTitle", "Media Job")
        val explicitOut = root.optString("explicitOutputUri", "")
            .takeIf { it.isNotBlank() }
            ?.let(Uri::parse)

        return when (val type = root.getString("type")) {
            "StudioExport" -> {
                val segs = buildList {
                    val arr = root.optJSONArray("keptSegments")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            add(TimeRangeMs(o.getLong("s"), o.getLong("e")))
                        }
                    }
                }
                MediaJob.StudioExport(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    keptSegments = segs,
                    extractAudioOnly = root.optBoolean("extractAudioOnly", false),
                    coverImageToVideoUri = root.optString("coverImageToVideoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                    videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                    audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                    videoCrf = root.optInt("videoCrf", 23),
                    videoBitrateBps = if (root.has("videoBitrateBps")) root.getInt("videoBitrateBps") else null,
                    targetFps = if (root.has("targetFps")) root.getInt("targetFps") else null,
                    targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                    targetAudioBitrateKbps = root.optInt("targetAudioBitrateKbps", 192),
                    targetAudioSampleRateHz = if (root.has("targetAudioSampleRateHz")) root.getInt("targetAudioSampleRateHz") else null,
                    targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                    lockResolution = root.optBoolean("lockResolution", false),
                    strictSizeCap = root.optBoolean("strictSizeCap", false),
                    hdrToSdrToneMap = root.optBoolean("hdrToSdrToneMap", false),
                    stabilizeVideo = root.optBoolean("stabilizeVideo", false),
                    stabilizeShakiness = root.optInt("stabilizeShakiness", 6),
                    stabilizeSmoothing = root.optInt("stabilizeSmoothing", 15),
                    stabilizeZoomPercent = root.optInt("stabilizeZoomPercent", 4),
                    crop = root.optJSONObject("crop")?.let(::decodeCrop),
                    rotationDegrees = root.optInt("rotationDegrees", 0),
                    flipHorizontal = root.optBoolean("flipHorizontal", false),
                    flipVertical = root.optBoolean("flipVertical", false),
                    aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.ORIGINAL),
                    aspectFitMode = enumOrDefault(root.optString("aspectFitMode"), AspectFitMode.BLUR_PAD),
                    blurPadRadius = root.optInt("blurPadRadius", 24),
                    speedFactor = root.optDouble("speedFactor", 1.0).toFloat(),
                    smoothMotionInterpolate = root.optBoolean("smoothMotionInterpolate", false),
                    reverseMode = enumOrDefault(root.optString("reverseMode"), ReverseMode.NONE),
                    watermarkText = root.optString("watermarkText", ""),
                    watermarkImageUri = root.optString("watermarkImageUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    watermarkPosition = enumOrDefault(root.optString("watermarkPosition"), WatermarkPosition.BOTTOM_RIGHT),
                    watermarkOpacity = root.optDouble("watermarkOpacity", 0.85).toFloat(),
                    watermarkScaleFraction = root.optDouble("watermarkScaleFraction", 0.22).toFloat(),
                    selectedAudioTrackIndex = root.optInt("selectedAudioTrackIndex", 0),
                    originalAudioVolumePercent = root.optInt("originalAudioVolumePercent", 100),
                    secondaryAudioUri = root.optString("secondaryAudioUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    secondaryAudioVolumePercent = root.optInt("secondaryAudioVolumePercent", 100),
                    secondaryAudioOffsetMs = root.optLong("secondaryAudioOffsetMs", 0L),
                    loopSecondaryAudio = root.optBoolean("loopSecondaryAudio", true),
                    secondaryAudioFadeInSec = root.optDouble("secondaryAudioFadeInSec", 0.0),
                    secondaryAudioFadeOutSec = root.optDouble("secondaryAudioFadeOutSec", 0.0),
                    levelingModeName = root.optString("levelingModeName", "OFF"),
                    voiceFocusModeName = root.optString("voiceFocusModeName", "OFF"),
                    normalizeLufs = root.optBoolean("normalizeLufs", false),
                    targetLufs = root.optDouble("targetLufs", -16.0),
                    denoiseAudio = root.optBoolean("denoiseAudio", false),
                    removeSilence = root.optBoolean("removeSilence", false),
                    silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                    minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                    fadeInSec = root.optDouble("fadeInSec", 0.0),
                    fadeOutSec = root.optDouble("fadeOutSec", 0.0),
                    pitchSemitones = root.optDouble("pitchSemitones", 0.0).toFloat(),
                    audioTempo = root.optDouble("audioTempo", 1.0).toFloat(),
                    eqPreset = enumOrDefault(root.optString("eqPreset"), AudioEqPreset.FLAT),
                    soundFontPath = root.optString("soundFontPath", "").takeIf { it.isNotBlank() },
                    subtitleAction = enumOrDefault(root.optString("subtitleAction"), StudioSubtitleAction.COPY_SOFT),
                    selectedSubtitleTrackIndex = root.optInt("selectedSubtitleTrackIndex", 0),
                    externalSubtitleUri = root.optString("externalSubtitleUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    editedTags = root.optJSONObject("editedTags")?.let(::decodeTags),
                    coverArtImageUri = root.optString("coverArtImageUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                    lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
            }
            "CustomFfmpegCommand" -> {
                val arr = root.optJSONArray("inputUris")
                val uris = buildList { if (arr != null) for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i))) }
                MediaJob.CustomFfmpegCommand(
                    inputUris = uris,
                    argumentsTemplate = root.getString("argumentsTemplate"),
                    outputExtension = root.optString("outputExtension", "mp4"),
                    outputMimeType = root.optString("outputMimeType", "video/mp4"),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
            }
            "TrimConvert" -> MediaJob.TrimConvert(
                inputUri = Uri.parse(root.getString("inputUri")),
                startMs = root.optLong("startMs", 0L),
                endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                lockResolution = root.optBoolean("lockResolution", false),
                strictSizeCap = root.optBoolean("strictSizeCap", false),
                targetAudioBitrateKbps = if (root.has("targetAudioBitrateKbps")) root.getInt("targetAudioBitrateKbps") else null,
                crop = root.optJSONObject("crop")?.let(::decodeCrop),
                rotationDegrees = root.optInt("rotationDegrees", 0),
                flipHorizontal = root.optBoolean("flipHorizontal", false),
                flipVertical = root.optBoolean("flipVertical", false),
                aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.ORIGINAL),
                aspectFitMode = enumOrDefault(root.optString("aspectFitMode"), AspectFitMode.LETTERBOX_PAD),
                speedFactor = root.optDouble("speedFactor", 1.0).toFloat(),
                replacementAudioUri = root.optString("replacementAudioUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                loopReplacementAudio = root.optBoolean("loopReplacementAudio", true),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "Split" -> {
                val arr = root.getJSONArray("segments")
                val segs = buildList { for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); add(TimeRangeMs(o.getLong("s"), o.getLong("e"))) } }
                MediaJob.Split(Uri.parse(root.getString("inputUri")), segs, explicitOut, title)
            }
            "Merge" -> {
                val arr = root.getJSONArray("inputUris")
                val uris = buildList { for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i))) }
                val specArr = root.optJSONArray("clipSpecs")
                val specs = buildList { if (specArr != null) for (i in 0 until specArr.length()) add(MergeClipSpec.fromJson(specArr.getJSONObject(i))) }
                MediaJob.Merge(
                    inputUris = uris,
                    clipSpecs = specs,
                    container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                    videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                    audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                    targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                    targetFps = if (root.has("targetFps")) root.getInt("targetFps") else null,
                    transitionType = enumOrDefault(root.optString("transitionType"), MergeTransitionType.CUT),
                    transitionDurationSec = root.optDouble("transitionDurationSec", 1.0).toFloat(),
                    aspectNormalization = enumOrDefault(root.optString("aspectNormalization"), MergeAspectNormalization.LETTERBOX),
                    normalizeLoudness = root.optBoolean("normalizeLoudness", false),
                    videoCrf = root.optInt("videoCrf", 21),
                    audioBitrateKbps = root.optInt("audioBitrateKbps", 192),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
            }
            "ExtractAudio" -> MediaJob.ExtractAudio(
                inputUri = Uri.parse(root.getString("inputUri")),
                startMs = root.optLong("startMs", 0L),
                endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                bitrateKbps = root.optInt("bitrateKbps", 192),
                targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                targetSampleRateHz = if (root.has("targetSampleRateHz")) root.getInt("targetSampleRateHz") else null,
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "FrameGrab" -> MediaJob.FrameGrab(
                inputUri = Uri.parse(root.getString("inputUri")),
                timestampMs = root.getLong("timestampMs"),
                format = enumOrDefault(root.optString("format"), FrameImageFormat.PNG),
                jpegQuality = root.optInt("jpegQuality", 95),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "AnimatedImageExport" -> MediaJob.AnimatedImageExport(
                inputUri = Uri.parse(root.getString("inputUri")),
                startMs = root.optLong("startMs", 0L),
                endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                format = enumOrDefault(root.optString("format"), AnimatedFormat.GIF),
                fps = root.optInt("fps", 15),
                widthPx = root.optInt("widthPx", 480),
                loop = root.optBoolean("loop", true),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "ExportGif" -> MediaJob.ExportGif(
                inputUri = Uri.parse(root.getString("inputUri")),
                startMs = root.optLong("startMs", 0L),
                endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                fps = root.optInt("fps", 15),
                widthPx = root.optInt("widthPx", 480),
                loop = root.optBoolean("loop", true),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "AudioEnhance" -> MediaJob.AudioEnhance(
                inputUri = Uri.parse(root.getString("inputUri")),
                startMs = root.optLong("startMs", 0L),
                endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                bitrateKbps = root.optInt("bitrateKbps", 192),
                targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                targetSampleRateHz = if (root.has("targetSampleRateHz")) root.getInt("targetSampleRateHz") else null,
                normalizeLufs = root.optBoolean("normalizeLufs", false),
                targetLufs = root.optDouble("targetLufs", -16.0),
                removeSilence = root.optBoolean("removeSilence", false),
                silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                fadeInSec = root.optDouble("fadeInSec", 0.0),
                fadeOutSec = root.optDouble("fadeOutSec", 0.0),
                levelingModeName = root.optString("levelingModeName", "OFF"),
                voiceFocusModeName = root.optString("voiceFocusModeName", "OFF"),
                soundFontPath = root.optString("soundFontPath", "").takeIf { it.isNotBlank() },
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "NormalizeAudio" -> MediaJob.NormalizeAudio(
                inputUri = Uri.parse(root.getString("inputUri")),
                outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                bitrateKbps = root.optInt("bitrateKbps", 192),
                targetLufs = root.optDouble("targetLufs", -16.0),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "RemoveSilence" -> MediaJob.RemoveSilence(
                inputUri = Uri.parse(root.getString("inputUri")),
                outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                bitrateKbps = root.optInt("bitrateKbps", 192),
                silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "StabilizeVideo" -> MediaJob.StabilizeVideo(
                inputUri = Uri.parse(root.getString("inputUri")),
                shakiness = root.optInt("shakiness", 6),
                smoothing = root.optInt("smoothing", 15),
                zoomPercent = root.optInt("zoomPercent", 4),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "ReverseMedia" -> MediaJob.ReverseMedia(
                inputUri = Uri.parse(root.getString("inputUri")),
                reverseVideo = root.optBoolean("reverseVideo", true),
                reverseAudio = root.optBoolean("reverseAudio", true),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "SubtitleOperation" -> MediaJob.SubtitleOperation(
                inputUri = Uri.parse(root.getString("inputUri")),
                subtitleUri = root.optString("subtitleUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                mode = enumOrDefault(root.optString("mode"), SubtitleMode.BURN_IN),
                subtitleTrackIndex = root.optInt("subtitleTrackIndex", 0),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "BurnSubtitles" -> MediaJob.BurnSubtitles(
                inputUri = Uri.parse(root.getString("inputUri")),
                subtitleUri = Uri.parse(root.getString("subtitleUri")),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "EditMetadataTags" -> MediaJob.EditMetadataTags(
                inputUri = Uri.parse(root.getString("inputUri")),
                tags = decodeTags(root.getJSONObject("tags")),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "ConvertImage" -> MediaJob.ConvertImage(
                inputUri = Uri.parse(root.getString("inputUri")),
                outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                quality = root.optInt("quality", 92),
                stripExif = root.optBoolean("stripExif", false),
                lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "CompressImage" -> MediaJob.CompressImage(
                inputUri = Uri.parse(root.getString("inputUri")),
                outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                maxDimensionPx = if (root.has("maxDimensionPx")) root.getInt("maxDimensionPx") else null,
                targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                quality = root.optInt("quality", 82),
                stripExif = root.optBoolean("stripExif", false),
                rotationDegrees = root.optInt("rotationDegrees", 0),
                flipHorizontal = root.optBoolean("flipHorizontal", false),
                flipVertical = root.optBoolean("flipVertical", false),
                dropGainmap = root.optBoolean("dropGainmap", false),
                crop = root.optJSONObject("crop")?.let(::decodeCrop),
                straightenDegrees = root.optDouble("straightenDegrees", 0.0).toFloat(),
                brightness = root.optDouble("brightness", 0.0).toFloat(),
                contrast = root.optDouble("contrast", 0.0).toFloat(),
                saturation = root.optDouble("saturation", 0.0).toFloat(),
                warmth = root.optDouble("warmth", 0.0).toFloat(),
                lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "DevelopRaw" -> MediaJob.DevelopRaw(
                inputUri = Uri.parse(root.getString("inputUri")),
                paramsJson = root.getString("paramsJson"),
                exportFormatName = root.optString("exportFormatName", "PNG_16BIT"),
                quality = root.optInt("quality", 95),
                maxDimensionPx = if (root.has("maxDimensionPx")) root.getInt("maxDimensionPx") else null,
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "FrameImage" -> MediaJob.FrameImage(
                inputUri = Uri.parse(root.getString("inputUri")),
                outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                quality = root.optInt("quality", 92),
                crop = root.optJSONObject("crop")?.let(::decodeCrop),
                rotationDegrees = root.optInt("rotationDegrees", 0),
                aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.RATIO_1_1),
                blurBackgroundRadius = root.optInt("blurBackgroundRadius", 25),
                stripExif = root.optBoolean("stripExif", false),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "StripExif" -> MediaJob.StripExif(Uri.parse(root.getString("inputUri")), explicitOut, title)
            "PhotoSlideshow" -> {
                val arr = root.getJSONArray("imageUris")
                val uris = buildList { for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i))) }
                MediaJob.PhotoSlideshow(
                    imageUris = uris,
                    slideDurationMs = root.optLong("slideDurationMs", 3_000L),
                    aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.RATIO_16_9),
                    targetHeightPx = root.optInt("targetHeightPx", 1080),
                    audioTrackUri = root.optString("audioTrackUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    loopAudio = root.optBoolean("loopAudio", true),
                    transition = enumOrDefault(root.optString("transition"), SlideshowTransition.FADE),
                    transitionDurationMs = root.optLong("transitionDurationMs", 500L),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
            }
            "RepairMedia" -> MediaJob.RepairMedia(
                inputUri = Uri.parse(root.getString("inputUri")),
                mode = enumOrDefault(root.optString("mode"), RepairMediaMode.AUTO_DETECT),
                referenceVideoUri = root.optString("referenceVideoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "StripTracks" -> {
                val aArr = root.optJSONArray("keepAudioTrackIndices")
                val audioIds = buildList { if (aArr != null) for (i in 0 until aArr.length()) add(aArr.getInt(i)) }
                val sArr = root.optJSONArray("keepSubtitleTrackIndices")
                val subIds = buildList { if (sArr != null) for (i in 0 until sArr.length()) add(sArr.getInt(i)) }
                MediaJob.StripTracks(
                    Uri.parse(root.getString("inputUri")),
                    root.optBoolean("keepVideo", true),
                    audioIds,
                    subIds,
                    explicitOut,
                    title
                )
            }
            "ShiftAudioSync" -> MediaJob.ShiftAudioSync(Uri.parse(root.getString("inputUri")), root.optLong("audioOffsetMs", 0L), explicitOut, title)
            "StitchImages" -> {
                val arr = root.getJSONArray("inputUris")
                val uris = buildList { for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i))) }
                MediaJob.StitchImages(
                    uris,
                    enumOrDefault(root.optString("orientation"), StitchOrientation.VERTICAL),
                    root.optInt("gapPx", 0),
                    root.optInt("backgroundColorArgb", 0xFFFFFFFF.toInt()),
                    root.optInt("normalizeDimensionPx", 2048),
                    enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    root.optInt("quality", 92),
                    explicitOut,
                    title
                )
            }
            "SplitImageGrid" -> MediaJob.SplitImageGrid(
                Uri.parse(root.getString("inputUri")),
                root.optInt("rows", 3),
                root.optInt("columns", 3),
                enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                root.optInt("quality", 92),
                explicitOut,
                title
            )
            "WatermarkBorderImage" -> MediaJob.WatermarkBorderImage(
                inputUri = Uri.parse(root.getString("inputUri")),
                watermarkMode = enumOrDefault(root.optString("watermarkMode"), PhotoWatermarkMode.TEXT),
                watermarkText = root.optString("watermarkText", ""),
                watermarkLogoUri = root.optString("watermarkLogoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                watermarkPosition = enumOrDefault(root.optString("watermarkPosition"), WatermarkPosition.BOTTOM_RIGHT),
                watermarkOpacity = root.optDouble("watermarkOpacity", 0.85).toFloat(),
                watermarkScaleFraction = root.optDouble("watermarkScaleFraction", 0.20).toFloat(),
                watermarkColorArgb = root.optInt("watermarkColorArgb", 0xFFFFFFFF.toInt()),
                borderStyle = enumOrDefault(root.optString("borderStyle"), PhotoBorderStyle.NONE),
                borderWidthPercent = root.optInt("borderWidthPercent", 8),
                borderColorArgb = root.optInt("borderColorArgb", 0xFFFFFFFF.toInt()),
                polaroidCaption = root.optString("polaroidCaption", ""),
                outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                quality = root.optInt("quality", 92),
                stripExif = root.optBoolean("stripExif", false),
                explicitOutputUri = explicitOut,
                summaryTitle = title
            )
            "RasterizeSvg" -> MediaJob.RasterizeSvg(
                Uri.parse(root.getString("inputUri")),
                root.optInt("targetWidthPx", 2048),
                root.optInt("targetHeightPx", 2048),
                root.optInt("backgroundColorArgb", 0x00000000),
                enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.PNG),
                root.optInt("quality", 95),
                explicitOut,
                title
            )
            "ExtractAnimatedFrames" -> {
                val arr = root.optJSONArray("frameIndices")
                val indices = buildList { if (arr != null) for (i in 0 until arr.length()) add(arr.getInt(i)) }
                MediaJob.ExtractAnimatedFrames(
                    Uri.parse(root.getString("inputUri")),
                    indices,
                    root.optInt("maxFrames", 60),
                    enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.PNG),
                    root.optInt("quality", 95),
                    explicitOut,
                    title
                )
            }
            "LayerPhotoComposite" -> MediaJob.LayerPhotoComposite(
                Uri.parse(root.getString("basePhotoUri")),
                root.getString("projectJson"),
                root.optInt("maxOutputDimensionPx", 4096),
                enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                root.optInt("quality", 95),
                root.optBoolean("preserveGainmap", true),
                explicitOut,
                title
            )
            "CollageExport" -> MediaJob.CollageExport(
                root.getString("collageJson"),
                enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                root.optInt("quality", 95),
                explicitOut,
                title
            )
            else -> throw IllegalArgumentException("Unknown MediaJob type: $type")
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    private fun decodeCrop(obj: JSONObject): NormalizedCrop = NormalizedCrop(
        leftFraction = obj.optDouble("l", 0.0).toFloat(),
        topFraction = obj.optDouble("t", 0.0).toFloat(),
        rightFraction = obj.optDouble("r", 1.0).toFloat(),
        bottomFraction = obj.optDouble("b", 1.0).toFloat()
    )

    private fun decodeTags(t: JSONObject): EmbeddedMediaTags = EmbeddedMediaTags(
        title = t.optString("title"),
        artist = t.optString("artist"),
        album = t.optString("album"),
        year = t.optString("year"),
        genre = t.optString("genre"),
        trackNumber = t.optString("trackNumber"),
        comment = t.optString("comment"),
        hasEmbeddedCoverArt = t.optBoolean("hasEmbeddedCoverArt", false)
    )
}
