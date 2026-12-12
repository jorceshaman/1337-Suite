package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.transformer.ExportException
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.ui.XmlResourcesTestContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class MediaJobRouterTest {

    private fun allocateDummyUri(): Uri = TestUriSupport.create()

    private fun unusedImageEngine(): MediaEngine = object : MediaEngine {
        override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
            error("NativeImageEngine should not be invoked in this test")
        }
    }

    @Test
    fun standardMp4TrimRoutesToMedia3Engine() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var media3Invocations = 0
        var ffmpegInvocations = 0

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Invocations++
                emit(MediaProgress.Queued)
                emit(
                    MediaProgress.Success(
                        outputUri = outputUri,
                        engineUsed = EngineType.MEDIA3,
                        wasRemuxed = true
                    )
                )
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegInvocations++
                    emit(
                        MediaProgress.Success(
                            outputUri = outputUri,
                            engineUsed = EngineType.FFMPEG
                        )
                    )
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" }
        )

        val job = MediaJob.TrimConvert(
            inputUri = dummyUri,
            startMs = 1_000L,
            endMs = 5_000L,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            container = ContainerFormat.MP4
        )

        assertFalse(job.hasVisualTransforms)
        val emissions = router.execute(job).toList()

        assertEquals(1, media3Invocations)
        assertEquals(0, ffmpegInvocations)
        val terminal = emissions.last() as MediaProgress.Success
        assertEquals(EngineType.MEDIA3, terminal.engineUsed)
        assertTrue(terminal.wasRemuxed)
    }

    @Test
    fun mp3AndLegacyContainerAndGifAndStabilizeRouteDirectlyToFfmpeg() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var media3Invocations = 0
        var ffmpegInvocations = 0

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Invocations++
                emit(
                    MediaProgress.Success(
                        outputUri = outputUri,
                        engineUsed = EngineType.MEDIA3
                    )
                )
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegInvocations++
                    emit(
                        MediaProgress.Success(
                            outputUri = outputUri,
                            engineUsed = EngineType.FFMPEG
                        )
                    )
                }
            }
        )

        var currentInputExt = "mp4"
        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { currentInputExt }
        )

        router.execute(MediaJob.ExtractAudio(inputUri = dummyUri, audioCodec = AudioCodecOption.MP3)).toList()
        router.execute(MediaJob.AnimatedImageExport(inputUri = dummyUri, format = AnimatedFormat.GIF)).toList()
        router.execute(MediaJob.StabilizeVideo(inputUri = dummyUri)).toList()
        router.execute(MediaJob.NormalizeAudio(inputUri = dummyUri)).toList()
        router.execute(MediaJob.RemoveSilence(inputUri = dummyUri)).toList()
        router.execute(MediaJob.BurnSubtitles(inputUri = dummyUri, subtitleUri = dummyUri)).toList()

        currentInputExt = "avi"
        router.execute(MediaJob.TrimConvert(inputUri = dummyUri, container = ContainerFormat.MP4)).toList()

        assertEquals(0, media3Invocations)
        assertEquals(7, ffmpegInvocations)
    }

    @Test
    fun imageJobsRouteToNativeImageEngineAndSpecializedFormatsToFfmpeg() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var imageInvocations = 0
        var ffmpegInvocations = 0
        var media3Invocations = 0

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Invocations++
                emit(MediaProgress.Success(outputUri = outputUri, engineUsed = EngineType.MEDIA3))
            }
        }
        val fakeImage = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                imageInvocations++
                emit(MediaProgress.Success(outputUri = outputUri, engineUsed = EngineType.NATIVE_IMAGE))
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegInvocations++
                    emit(
                        MediaProgress.Success(
                            outputUri = outputUri,
                            engineUsed = EngineType.FFMPEG
                        )
                    )
                }
            }
        )

        var currentExt = "jpg"
        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = fakeImage,
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { currentExt }
        )

        // Standard JPEG -> WebP goes to NativeImageEngine
        router.execute(
            MediaJob.ConvertImage(inputUri = dummyUri, outputFormat = ImageOutputFormat.WEBP)
        ).toList()

        // Strip EXIF on JPEG goes to NativeImageEngine
        router.execute(MediaJob.StripExif(inputUri = dummyUri)).toList()

        // AVIF encoding routes directly to FFmpeg
        router.execute(
            MediaJob.ConvertImage(inputUri = dummyUri, outputFormat = ImageOutputFormat.AVIF)
        ).toList()

        // TIFF input now decodes via full-codec NativeImageEngine (ImageFormatTranscoder)
        currentExt = "tiff"
        router.execute(
            MediaJob.CompressImage(inputUri = dummyUri, outputFormat = ImageOutputFormat.JPEG)
        ).toList()

        // PhotoSlideshow routes to Media3Engine
        currentExt = "jpg"
        router.execute(
            MediaJob.PhotoSlideshow(imageUris = listOf(dummyUri, dummyUri))
        ).toList()

        // All 7 new photo/canvas utilities route to NativeImageEngine
        router.execute(MediaJob.StitchImages(inputUris = listOf(dummyUri, dummyUri))).toList()
        router.execute(MediaJob.SplitImageGrid(inputUri = dummyUri, rows = 2, columns = 2)).toList()
        router.execute(MediaJob.WatermarkBorderImage(inputUri = dummyUri)).toList()
        router.execute(MediaJob.RasterizeSvg(inputUri = dummyUri)).toList()
        router.execute(MediaJob.ExtractAnimatedFrames(inputUri = dummyUri)).toList()
        router.execute(MediaJob.LayerPhotoComposite(basePhotoUri = dummyUri, projectJson = "{}")).toList()
        router.execute(MediaJob.CollageExport(collageJson = "{}")).toList()

        assertEquals(10, imageInvocations)
        assertEquals(1, ffmpegInvocations)
        assertEquals(1, media3Invocations)
    }

    @Suppress("UnsafeOptInUsageError")
    @Test
    fun media3ExportExceptionAutomaticallyFallsBackToFfmpeg() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var media3Invocations = 0
        var ffmpegInvocations = 0

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Invocations++
                emit(MediaProgress.Queued)
                emit(
                    MediaProgress.Error(
                        ExportException.createForUnexpected(IllegalStateException("Hardware muxer failure")),
                        EngineType.MEDIA3
                    )
                )
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegInvocations++
                    emit(
                        MediaProgress.Success(
                            outputUri = outputUri,
                            engineUsed = EngineType.FFMPEG
                        )
                    )
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" }
        )

        val emissions = router.execute(
            MediaJob.TrimConvert(
                inputUri = dummyUri,
                videoCodec = VideoCodecOption.HEVC,
                container = ContainerFormat.MP4
            )
        ).toList()

        assertEquals(1, media3Invocations)
        assertEquals(1, ffmpegInvocations)
        val terminal = emissions.last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, terminal.engineUsed)
    }

    @Suppress("UnsafeOptInUsageError")
    @Test
    fun mediaErrorMapperProducesPlainEnglishReasons() {
        assertTrue(
            MediaErrorMapper.map(OutOfMemoryError("bitmap alloc")).reason.contains("memory", ignoreCase = true)
        )
        assertTrue(
            MediaErrorMapper.map(SecurityException("revoked")).reason.contains("permission", ignoreCase = true)
        )
        assertTrue(
            MediaErrorMapper.map(FileNotFoundException("gone")).reason.contains("moved", ignoreCase = true)
        )
        assertTrue(
            MediaErrorMapper.map(IOException("write failed: ENOSPC (No space left on device)")).reason
                .contains("storage space", ignoreCase = true)
        )
        val ffmpegErr = MediaErrorMapper.map(
            FfmpegExecutionException(
                1,
                "moov atom not found",
                "Invalid data found when processing input"
            )
        )
        assertTrue(ffmpegErr.reason.contains("Corrupted", ignoreCase = true))
        assertTrue(ffmpegErr.technicalDetails!!.contains("FFmpeg exit code: 1"))

        val playbackErr = MediaErrorMapper.map(
            PlaybackException(
                "unsupported container",
                null,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
            )
        )
        assertTrue(playbackErr.reason.contains("default player", ignoreCase = true))
        assertTrue(
            playbackErr.reasonUiText
                .asString(XmlResourcesTestContext.create())
                .contains("default player", ignoreCase = true)
        )
    }

    @Test
    fun hybridPlayerFormatRoutingPrefersVlcForLegacyFormats() {
        val dummyUri = allocateDummyUri()
        assertFalse(HybridMediaPlayer.shouldPreferVlcForFormat(dummyUri, extensionHint = "mp4"))
        assertTrue(HybridMediaPlayer.shouldPreferVlcForFormat(dummyUri, extensionHint = "avi"))
        assertTrue(HybridMediaPlayer.shouldPreferVlcForFormat(dummyUri, extensionHint = "wmv"))
        assertTrue(
            HybridMediaPlayer.shouldPreferVlcForFormat(
                dummyUri,
                extensionHint = "mkv",
                audioMimeTypes = listOf("audio/vnd.dts")
            )
        )
        assertTrue(
            HybridMediaPlayer.shouldPreferVlcForFormat(
                dummyUri,
                extensionHint = "mkv",
                subtitleMimeTypes = listOf("text/x-ssa")
            )
        )
    }

    @Test
    fun cropAndTimeRangeDomainInvariantsHold() {
        assertTrue(NormalizedCrop().isIdentity)
        assertFalse(NormalizedCrop(leftFraction = 0.15f).isIdentity)
        assertEquals(4_500L, TimeRangeMs(startMs = 500L, endMs = 5_000L).durationMs)
        assertEquals(0L, TimeRangeMs(startMs = 6_000L, endMs = 2_000L).durationMs)
    }

    @Test
    fun repairStripTracksAndShiftAudioSyncRouteDirectlyToFfmpeg() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var media3Invocations = 0
        var ffmpegInvocations = 0

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Invocations++
                emit(MediaProgress.Success(outputUri = outputUri, engineUsed = EngineType.MEDIA3))
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegInvocations++
                    emit(
                        MediaProgress.Success(
                            outputUri = outputUri,
                            engineUsed = EngineType.FFMPEG
                        )
                    )
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" }
        )

        router.execute(MediaJob.RepairMedia(inputUri = dummyUri)).toList()
        router.execute(MediaJob.StripTracks(inputUri = dummyUri, keepAudioTrackIndices = listOf(0))).toList()
        router.execute(MediaJob.ShiftAudioSync(inputUri = dummyUri, audioOffsetMs = 250L)).toList()

        assertEquals(0, media3Invocations)
        assertEquals(3, ffmpegInvocations)
    }

    @Test
    fun zeroByteFileShortCircuitsImmediatelyWithZeroByteException() = runBlocking {
        val dummyUri = allocateDummyUri()
        var engineInvocations = 0

        val unusedEngine = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                engineInvocations++
                emit(MediaProgress.Queued)
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    engineInvocations++
                    emit(MediaProgress.Queued)
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = unusedEngine,
            nativeImageEngine = unusedEngine,
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" },
            fileSizeResolver = { 0L }
        )

        val emissions = router.execute(MediaJob.TrimConvert(inputUri = dummyUri)).toList()
        assertEquals(0, engineInvocations)
        val err = emissions.last() as MediaProgress.Error
        assertTrue(err.throwable is ZeroByteMediaException)
    }

    @Test
    fun damagedStreamTriggersTier3AutoSalvageWithWarningMessage() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var ffmpegAttempts = 0

        val failingMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                emit(MediaProgress.Error(IllegalStateException("Corrupt moov atom"), EngineType.MEDIA3))
            }
        }
        val salvageFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegAttempts++
                    if (job is MediaJob.RepairMedia) {
                        emit(
                            MediaProgress.Success(
                                outputUri = outputUri,
                                engineUsed = EngineType.FFMPEG
                            )
                        )
                    } else {
                        emit(
                            MediaProgress.Error(
                                FfmpegExecutionException(
                                    1,
                                    "Invalid data found when processing input",
                                    "damaged stream"
                                ),
                                EngineType.FFMPEG
                            )
                        )
                    }
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = failingMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = salvageFfmpeg,
            containerExtensionResolver = { "mp4" },
            fileSizeResolver = { 1024L * 1024L }
        )

        val emissions = router.execute(MediaJob.TrimConvert(inputUri = dummyUri)).toList()
        assertEquals(2, ffmpegAttempts)
        val terminal = emissions.last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, terminal.engineUsed)
        assertTrue(terminal.warningMessage?.contains("Recovered", ignoreCase = true) == true)
    }

    @Test
    fun autoSalvageIsBlockedForTrimmedCroppedMutedAndExtractionJobs() = runBlocking {
        val dummyUri = allocateDummyUri()
        val outputUri = allocateDummyUri()
        var repairCalls = 0

        val failingMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                emit(MediaProgress.Error(IllegalStateException("muxer failure"), EngineType.MEDIA3))
            }
        }
        val failingFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    if (job is MediaJob.RepairMedia) repairCalls++
                    emit(MediaProgress.Error(RuntimeException("failed"), EngineType.FFMPEG))
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = failingMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = failingFfmpeg,
            containerExtensionResolver = { "mp4" },
            fileSizeResolver = { 2048L }
        )

        assertTrue(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri, startMs = 2_000L)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri, endMs = 10_000L)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri, audioCodec = AudioCodecOption.MUTE)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri, crop = NormalizedCrop(leftFraction = 0.1f))))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.TrimConvert(inputUri = dummyUri, explicitOutputUri = outputUri)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.ExtractAudio(inputUri = dummyUri)))
        assertFalse(router.isEligibleForAutoSalvage(MediaJob.ExportGif(inputUri = dummyUri)))
        assertFalse(
            router.isEligibleForAutoSalvage(
                MediaJob.StudioExport(
                    inputUri = dummyUri,
                    keptSegments = listOf(TimeRangeMs(1_000L, 5_000L))
                )
            )
        )

        val emissions = router.execute(
            MediaJob.TrimConvert(inputUri = dummyUri, startMs = 1_000L, endMs = 5_000L)
        ).toList()
        assertEquals(0, repairCalls)
        assertTrue(emissions.last() is MediaProgress.Error)
    }

    @Test
    fun studioExportWithEmbeddedSubtitlesRoutesToFfmpegWhenMetadataPresent() = runBlocking {
        val dummyUri = allocateDummyUri()
        val metaWithSubs = MediaMetadataInfo(
            uri = dummyUri,
            fileName = "movie.mp4",
            fileSizeBytes = 10_000_000L,
            containerMimeType = "video/mp4",
            containerExtension = "mp4",
            durationMs = 60_000L,
            overallBitrateBps = 2_000_000L,
            videoStream = VideoStreamInfo(
                codecMime = "video/avc",
                codecLabel = "H.264",
                width = 1920,
                height = 1080,
                rotationDegrees = 0,
                frameRate = 30f,
                bitrateBps = 1_800_000L,
                profile = null,
                isHdr = false
            ),
            audioStream = AudioStreamInfo(
                codecMime = "audio/mp4a-latm",
                codecLabel = "AAC",
                sampleRateHz = 48_000,
                channelCount = 2,
                bitrateBps = 128_000L
            ),
            subtitleTracks = listOf(
                SubtitleTrackInfo(
                    trackIndex = 0,
                    mimeType = "application/x-subrip",
                    language = "eng",
                    codecNameRaw = "mov_text",
                    title = "English"
                )
            )
        )
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    emit(MediaProgress.Success(outputUri = dummyUri, engineUsed = EngineType.FFMPEG))
                }
            }
        )
        val router = MediaJobRouter(
            media3Engine = unusedImageEngine(),
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" },
            metadataResolver = { metaWithSubs }
        )

        assertTrue(
            router.requiresFfmpegDirectly(
                MediaJob.StudioExport(
                    inputUri = dummyUri,
                    container = ContainerFormat.MP4,
                    subtitleAction = StudioSubtitleAction.COPY_SOFT
                )
            )
        )
    }
}
