package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import android.net.Uri
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioMediaJobRoutingTest {

    private fun uri(name: String): Uri = TestUriSupport.create("content://media/video/$name")

    private fun unusedImageEngine(): MediaEngine = object : MediaEngine {
        override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
            error("NativeImageEngine should not be called")
        }
    }

    @Test
    fun studioExportRoutesComplexJobsAndMkvToFfmpegAndSimpleMp4ToMedia3() = runBlocking {
        var media3Calls = 0
        var ffmpegCalls = 0
        val outUri = uri("out.mp4")

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Calls++
                emit(MediaProgress.Success(outputUri = outUri, engineUsed = EngineType.MEDIA3))
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegCalls++
                    emit(MediaProgress.Success(outputUri = outUri, engineUsed = EngineType.FFMPEG))
                }
            }
        )

        val hwCaps = EncoderCapabilitySnapshot(
            supportedEncoderMimes = setOf("video/avc", "video/hevc", "audio/mp4a-latm"),
            hardwareEncoderMimes = setOf("video/avc", "video/hevc", "audio/mp4a-latm"),
            tenBitEncoderMimes = setOf("video/hevc"),
            sdkInt = 35
        )
        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "mp4" },
            encoderCapabilitiesProvider = { hwCaps }
        )

        // 1. Simple single-range MP4 trim/encode -> Media3
        val simpleMp4 = MediaJob.StudioExport(
            inputUri = uri("clip.mp4"),
            keptSegments = listOf(TimeRangeMs(1_000L, 10_000L)),
            container = ContainerFormat.MP4,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC
        )
        val simpleResult = router.execute(simpleMp4).toList().last() as MediaProgress.Success
        assertEquals(EngineType.MEDIA3, simpleResult.engineUsed)
        assertEquals(1, media3Calls)
        assertEquals(0, ffmpegCalls)

        // 2. MKV output -> FFmpeg
        val mkvExport = simpleMp4.copy(container = ContainerFormat.MKV)
        val mkvResult = router.execute(mkvExport).toList().last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, mkvResult.engineUsed)
        assertEquals(1, ffmpegCalls)

        // 3. Movie Audio Leveler -> FFmpeg
        val leveledExport = simpleMp4.copy(levelingModeName = "NIGHT_MODE")
        val leveledResult = router.execute(leveledExport).toList().last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, leveledResult.engineUsed)
        assertEquals(2, ffmpegCalls)

        // 4. Plain MP4 multi-cut ripple -> Media3 hardware EditedMediaItemSequence
        val plainMultiCut = simpleMp4.copy(
            keptSegments = listOf(TimeRangeMs(0L, 4_000L), TimeRangeMs(8_000L, 12_000L))
        )
        val plainMultiCutResult = router.execute(plainMultiCut).toList().last() as MediaProgress.Success
        assertEquals(EngineType.MEDIA3, plainMultiCutResult.engineUsed)
        assertEquals(2, media3Calls)

        // 5. Multi-cut with logarithmic audio fade / blur-pad -> FFmpeg
        val filteredMultiCut = plainMultiCut.copy(fadeInSec = 1.0, fadeOutSec = 1.0)
        val filteredMultiCutResult = router.execute(filteredMultiCut).toList().last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, filteredMultiCutResult.engineUsed)
        assertEquals(3, ffmpegCalls)

        // 6. Custom FFmpeg command -> FFmpeg
        val customCmd = MediaJob.CustomFfmpegCommand(
            inputUris = listOf(uri("clip.mp4")),
            argumentsTemplate = "-i {in} -c copy {out}",
            outputExtension = "mkv",
            outputMimeType = "video/x-matroska"
        )
        val customResult = router.execute(customCmd).toList().last() as MediaProgress.Success
        assertEquals(EngineType.FFMPEG, customResult.engineUsed)
        assertEquals(4, ffmpegCalls)
    }

    @Test
    fun slideshowWithXfadeRoutesToFfmpegWhileCutRoutesToMedia3() = runBlocking {
        var media3Calls = 0
        var ffmpegCalls = 0
        val outUri = uri("slideshow.mp4")

        val fakeMedia3 = object : MediaEngine {
            override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                media3Calls++
                emit(MediaProgress.Success(outputUri = outUri, engineUsed = EngineType.MEDIA3))
            }
        }
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    ffmpegCalls++
                    emit(MediaProgress.Success(outputUri = outUri, engineUsed = EngineType.FFMPEG))
                }
            }
        )

        val router = MediaJobRouter(
            media3Engine = fakeMedia3,
            nativeImageEngine = unusedImageEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { "jpg" }
        )

        val cutSlideshow = MediaJob.PhotoSlideshow(
            imageUris = listOf(uri("p1.jpg"), uri("p2.jpg")),
            transition = SlideshowTransition.NONE
        )
        val fadeSlideshow = cutSlideshow.copy(transition = SlideshowTransition.FADE)

        assertEquals(EngineType.MEDIA3, (router.execute(cutSlideshow).toList().last() as MediaProgress.Success).engineUsed)
        assertEquals(EngineType.FFMPEG, (router.execute(fadeSlideshow).toList().last() as MediaProgress.Success).engineUsed)
        assertEquals(1, media3Calls)
        assertEquals(1, ffmpegCalls)
    }
}
