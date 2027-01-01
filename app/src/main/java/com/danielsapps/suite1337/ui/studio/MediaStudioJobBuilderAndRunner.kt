package com.danielsapps.suite1337.ui.studio

import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.EmbeddedMediaTags
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaSizeEstimateRequest
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.NormalizedCrop
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlin.math.abs

internal object MediaStudioJobBuilder {

    fun buildPrimaryJobs(
        cur: MediaStudioUiState,
        storage: ScopedMediaStorage,
        settingsPreferences: AppSettingsPreferences,
        onError: (UiText) -> Unit
    ): List<MediaJob>? {
        val primary = cur.inputUri ?: return null
        val uris = if (cur.isBatch) cur.batchUris else listOf(primary)
        if (cur.isImageSource) {
            return uris.map { buildPhotoJob(it, cur, storage, onError) ?: return null }
        }
        if (cur.compatibilityReport.isExportBlocked) {
            onError(UiText.StringResource(R.string.studio_vm_err_fix_conflict))
            return null
        }
        return uris.map { uri -> buildStudioJob(uri, cur, storage, settingsPreferences, batchItem = cur.isBatch) }
    }

    private fun buildPhotoJob(
        uri: Uri,
        cur: MediaStudioUiState,
        storage: ScopedMediaStorage,
        onError: (UiText) -> Unit
    ): MediaJob? {
        val meta = cur.metadata
        if (!cur.imageHasChanges) {
            onError(UiText.StringResource(R.string.studio_vm_err_nothing_changed))
            return null
        }
        val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta?.containerExtension)
        val formatChanged = cur.imageFormat != null && cur.imageFormat != sourceFormat
        val hasLut = !cur.lutFilePath.isNullOrBlank() && cur.lutIntensity > 0.005f
        val onlyStripExif = cur.imageStripExif && !formatChanged &&
            cur.imageMaxDimensionPx == null && cur.imageQuality == null &&
            cur.rotationDegrees % 360 == 0 && !cur.flipHorizontal && !cur.flipVertical &&
            cur.photoCropState.isIdentity && !cur.hasPhotoLightColorChanges &&
            !cur.imageDropGainmap && !hasLut
        val base = if (cur.isBatch) storage.resolveDisplayName(uri)
        else cur.displayName.ifBlank { storage.getString(R.string.studio_vm_fallback_photo) }
        if (onlyStripExif) {
            return MediaJob.StripExif(
                inputUri = uri,
                summaryTitle = storage.getString(R.string.studio_vm_summary_strip_exif, base)
            )
        }
        val format = cur.imageFormat ?: sourceFormat ?: ImageOutputFormat.JPEG
        val cropState = cur.photoCropState
        val effRot = (cur.rotationDegrees + cropState.rotationDegrees) % 360
        val effFlipH = cur.flipHorizontal xor cropState.flipHorizontal
        val effFlipV = cur.flipVertical xor cropState.flipVertical
        val normCrop = cropState.toNormalizedCrop().takeIf { !it.isIdentity }
        return MediaJob.CompressImage(
            inputUri = uri,
            outputFormat = format,
            maxDimensionPx = cur.imageMaxDimensionPx,
            quality = cur.imageQuality ?: MediaStudioViewModel.ORIGINAL_IMAGE_QUALITY,
            stripExif = cur.imageStripExif,
            rotationDegrees = effRot,
            flipHorizontal = effFlipH,
            flipVertical = effFlipV,
            dropGainmap = cur.imageDropGainmap,
            crop = normCrop,
            straightenDegrees = cropState.straightenDegrees,
            brightness = cur.photoBrightness,
            contrast = cur.photoContrast,
            saturation = cur.photoSaturation,
            warmth = cur.photoWarmth,
            lutFilePath = cur.lutFilePath,
            lutIntensity = cur.lutIntensity,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_photo_export,
                storage.getString(format.labelRes),
                base
            )
        )
    }

    fun buildSlideshowJob(
        cur: MediaStudioUiState,
        storage: ScopedMediaStorage,
        onError: (UiText) -> Unit
    ): MediaJob.PhotoSlideshow? {
        if (cur.slideshowPhotoUris.size < 2) {
            onError(UiText.StringResource(R.string.studio_vm_err_slideshow_count))
            return null
        }
        return MediaJob.PhotoSlideshow(
            imageUris = cur.slideshowPhotoUris,
            slideDurationMs = cur.slideshowSlideDurationMs,
            aspectRatioPreset = cur.slideshowAspectPreset,
            targetHeightPx = cur.slideshowTargetHeightPx,
            audioTrackUri = cur.slideshowAudioUri,
            loopAudio = true,
            transition = cur.slideshowTransition,
            transitionDurationMs = cur.slideshowTransitionDurationMs,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_slideshow,
                cur.slideshowPhotoUris.size,
                storage.getString(cur.slideshowTransition.labelRes)
            )
        )
    }

    private fun buildStudioJob(
        uri: Uri,
        cur: MediaStudioUiState,
        storage: ScopedMediaStorage,
        settingsPreferences: AppSettingsPreferences,
        batchItem: Boolean
    ): MediaJob.StudioExport {
        val explicitBps = cur.explicitVideoBitrateMbpsInput.toDoubleOrNull()
            ?.takeIf { it > 0.1 }?.let { (it * 1_000_000.0).toInt() }
        val targetBytes = if (cur.useTargetSizeMode) {
            cur.targetSizeMbInput.toDoubleOrNull()?.takeIf { it > 0.1 }?.let { (it * 1024.0 * 1024.0).toLong() }
        } else null
        val crop = if (cur.cropInsetPercent > 0) {
            val inset = cur.cropInsetPercent / 100f
            NormalizedCrop(inset, inset, 1f - inset, 1f - inset)
        } else null
        val tags = if (cur.tagsModified) {
            EmbeddedMediaTags(
                title = cur.tagTitle.trim(),
                artist = cur.tagArtist.trim(),
                album = cur.tagAlbum.trim(),
                year = cur.tagYear.trim(),
                genre = cur.tagGenre.trim(),
                comment = cur.tagComment.trim()
            )
        } else null

        return MediaJob.StudioExport(
            inputUri = uri,
            keptSegments = if (batchItem) emptyList() else cur.keptSegments,
            extractAudioOnly = cur.extractAudioOnly,
            coverImageToVideoUri = cur.coverImageToVideoUri,
            container = cur.container,
            videoCodec = cur.videoCodec,
            audioCodec = cur.audioCodec,
            videoCrf = cur.videoCrf,
            explicitVideoQuality = !cur.videoQualityOriginal,
            videoBitrateBps = explicitBps,
            targetFps = cur.targetFps,
            targetHeightPx = cur.targetHeightPx,
            targetAudioBitrateKbps = effectiveAudioBitrateKbps(cur),
            explicitAudioBitrate = !cur.audioBitrateOriginal,
            targetAudioSampleRateHz = cur.targetSampleRateHz,
            targetAudioChannels = cur.targetChannels,
            targetSizeBytes = targetBytes,
            lockResolution = cur.lockResolution,
            strictSizeCap = cur.strictSizeCap,
            hdrToSdrToneMap = cur.hdrToSdrToneMap,
            stabilizeVideo = cur.stabilizeVideo,
            stabilizeShakiness = cur.stabilizeShakiness,
            stabilizeSmoothing = cur.stabilizeSmoothing,
            crop = crop,
            rotationDegrees = cur.rotationDegrees,
            flipHorizontal = cur.flipHorizontal,
            flipVertical = cur.flipVertical,
            aspectRatioPreset = cur.aspectRatioPreset,
            aspectFitMode = cur.aspectFitMode,
            blurPadRadius = cur.blurPadRadius,
            speedFactor = cur.speedFactor,
            smoothMotionInterpolate = cur.smoothMotionInterpolate,
            reverseMode = cur.reverseMode,
            watermarkText = cur.watermarkText.trim(),
            watermarkImageUri = cur.watermarkImageUri,
            watermarkPosition = cur.watermarkPosition,
            watermarkOpacity = cur.watermarkOpacity,
            selectedAudioTrackIndex = cur.selectedAudioTrackIndex,
            originalAudioVolumePercent = cur.originalAudioVolumePercent,
            secondaryAudioUri = cur.secondaryAudioUri,
            secondaryAudioVolumePercent = cur.secondaryAudioVolumePercent,
            secondaryAudioOffsetMs = cur.secondaryAudioOffsetMs,
            loopSecondaryAudio = cur.loopSecondaryAudio,
            levelingModeName = cur.levelingMode.name,
            voiceFocusModeName = cur.voiceFocusMode.name,
            normalizeLufs = cur.normalizeLufs,
            denoiseAudio = cur.denoiseAudio,
            removeSilence = cur.removeSilence,
            fadeInSec = cur.fadeInMs / 1000.0,
            fadeOutSec = cur.fadeOutMs / 1000.0,
            pitchSemitones = cur.pitchSemitones,
            audioTempo = cur.audioTempo,
            eqPreset = cur.eqPreset,
            soundFontPath = settingsPreferences.settingsState.value.midiSoundFontPath,
            voiceoverAudioUri = cur.voiceoverAudioUri,
            voiceoverOffsetMs = cur.voiceoverOffsetMs,
            voiceoverAutoDuckBackground = cur.voiceoverAutoDuckBackground,
            voiceoverUseGtcrnDenoise = cur.voiceoverUseGtcrnDenoise,
            voiceoverNormalizeLufs = cur.voiceoverNormalizeLufs,
            chromaKeyEnabled = cur.chromaKeyEnabled,
            chromaKeyHexColor = cur.chromaKeyHexColor,
            chromaKeySimilarity = cur.chromaKeySimilarity,
            chromaKeyBlend = cur.chromaKeyBlend,
            chromaKeyDespillType = cur.chromaKeyDespillType,
            timelapseDeflicker = cur.timelapseDeflicker,
            deflickerWindowSize = cur.deflickerWindowSize,
            subtitleAction = cur.subtitleAction,
            selectedSubtitleTrackIndex = cur.selectedSubtitleTrackIndex,
            externalSubtitleUri = cur.externalSubtitleUri,
            editedTags = tags,
            coverArtImageUri = cur.coverArtUri,
            lutFilePath = cur.lutFilePath,
            lutIntensity = cur.lutIntensity,
            summaryTitle = buildSummaryTitle(cur, storage, if (batchItem) storage.resolveDisplayName(uri) else null)
        )
    }

    private fun effectiveAudioBitrateKbps(cur: MediaStudioUiState): Int {
        if (!cur.audioBitrateOriginal) return cur.audioBitrateKbps
        val sourceKbps = (cur.metadata?.audioStreams?.getOrNull(cur.selectedAudioTrackIndex) ?: cur.metadata?.audioStream)
            ?.bitrateBps?.takeIf { it > 0L }?.let { ((it + 500L) / 1000L).toInt() }
        return sourceKbps?.coerceIn(32, 512) ?: cur.audioBitrateKbps
    }

    private fun buildSummaryTitle(cur: MediaStudioUiState, storage: ScopedMediaStorage, nameOverride: String?): String {
        val base = nameOverride ?: cur.displayName.ifBlank { storage.getString(R.string.studio_vm_fallback_media) }
        return when {
            cur.extractAudioOnly -> storage.getString(R.string.studio_vm_summary_extract_audio, cur.container.extension, base)
            cur.levelingMode != AudioLevelingMode.OFF -> "${storage.getString(cur.levelingMode.labelRes)} · $base"
            cur.stabilizeVideo -> storage.getString(R.string.studio_vm_summary_stabilize, base)
            cur.reverseMode != ReverseMode.NONE -> "${storage.getString(cur.reverseMode.labelRes)} · $base"
            else -> storage.getString(R.string.studio_vm_summary_default, cur.container.extension, base)
        }
    }

    fun recomputeDerived(s: MediaStudioUiState): MediaStudioUiState {
        if (s.metadata?.isImage == true && s.activePanel != StudioPanel.SLIDESHOW) return s
        val hasVisualFilters = s.targetHeightPx != null || s.targetFps != null || s.hdrToSdrToneMap ||
            s.stabilizeVideo || s.cropInsetPercent > 0 || (s.rotationDegrees % 360 != 0) ||
            s.flipHorizontal || s.flipVertical || s.aspectRatioPreset != AspectRatioPreset.ORIGINAL ||
            abs(s.speedFactor - 1.0f) > 0.001f || s.smoothMotionInterpolate ||
            s.reverseMode != ReverseMode.NONE || s.watermarkText.isNotBlank() ||
            s.watermarkImageUri != null || s.subtitleAction == StudioSubtitleAction.BURN_IN ||
            s.coverImageToVideoUri != null || (!s.lutFilePath.isNullOrBlank() && s.lutIntensity > 0.005f)
        val compat = ContainerCodecCompatibilityGuard.evaluate(input = s.toCompatibilityInput(), source = s.metadata)
        val estimate = if (s.activePanel == StudioPanel.SLIDESHOW && s.slideshowPhotoUris.isNotEmpty()) {
            MediaSizeEstimator.estimateSlideshowBytes(
                s.slideshowPhotoUris.size, s.slideshowSlideDurationMs, s.slideshowTargetHeightPx, s.slideshowAudioUri != null
            )
        } else if (s.metadata != null) {
            val explicitBps = s.explicitVideoBitrateMbpsInput.toDoubleOrNull()?.takeIf { it > 0.1 }?.let { (it * 1_000_000.0).toInt() }
            val targetBytes = if (s.useTargetSizeMode) {
                s.targetSizeMbInput.toDoubleOrNull()?.takeIf { it > 0.1 }?.let { (it * 1024.0 * 1024.0).toLong() }
            } else null
            MediaSizeEstimator.estimate(
                MediaSizeEstimateRequest(
                    source = s.metadata,
                    keptSegments = s.keptSegments,
                    extractAudioOnly = s.extractAudioOnly,
                    hasCoverImageToVideo = s.coverImageToVideoUri != null,
                    container = if (s.activePanel == StudioPanel.GIF_FRAME) {
                        if (s.animatedFormat == AnimatedFormat.GIF) ContainerFormat.GIF else ContainerFormat.WEBP
                    } else s.container,
                    videoCodec = s.videoCodec,
                    audioCodec = s.audioCodec,
                    videoCrf = s.videoCrf,
                    explicitVideoBitrateBps = explicitBps,
                    targetHeightPx = s.targetHeightPx,
                    targetFps = s.targetFps,
                    audioBitrateKbps = s.audioBitrateKbps,
                    speedFactor = s.speedFactor,
                    audioTempo = s.audioTempo,
                    reverseMode = s.reverseMode,
                    targetSizeBytes = targetBytes,
                    lockResolution = s.lockResolution,
                    hasVisualFilters = hasVisualFilters,
                    hasAudioFilters = s.hasAudioFiltersActive(),
                    animatedFps = s.animatedFps,
                    animatedWidthPx = s.animatedWidthPx
                )
            )
        } else s.sizeEstimate
        return s.copy(compatibilityReport = compat, sizeEstimate = estimate)
    }
}
