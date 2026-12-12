package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import android.net.Uri
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import com.danielsapps.suite1337.core.studio.merge.MergeClipSpec
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class MediaJobRouterHardwareFastPathTest {

    private fun dummyUri(): Uri = TestUriSupport.create()

    private fun unusedEngine(): MediaEngine = object : MediaEngine {
        override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
            error("Unexpected invocation")
        }
    }

    private fun buildRouter(
        ext: String = "mp4",
        isHdr: Boolean = false,
        hwEncoders: Set<String> = setOf("video/avc", "video/hevc", "audio/mp4a-latm", "audio/opus")
    ): MediaJobRouter {
        val fakeFfmpeg = FfmpegEngine(
            delegate = object : FfmpegJobDelegate {
                override val isAvailable: Boolean = true
                override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
                    emit(MediaProgress.Success(outputUri = dummyUri(), engineUsed = EngineType.FFMPEG))
                }
            }
        )
        val caps = EncoderCapabilitySnapshot(
            supportedEncoderMimes = hwEncoders,
            hardwareEncoderMimes = hwEncoders,
            tenBitEncoderMimes = if (isHdr) setOf("video/hevc") else emptySet()
        )
        val meta = MediaMetadataInfo(
            uri = dummyUri(),
            fileName = "clip.$ext",
            fileSizeBytes = 8_000_000L,
            containerMimeType = "video/mp4",
            containerExtension = ext,
            durationMs = 30_000L,
            overallBitrateBps = 2_000_000L,
            videoStream = VideoStreamInfo(
                codecMime = if (isHdr) "video/hevc" else "video/avc",
                codecLabel = if (isHdr) "HEVC" else "H.264",
                width = 1920,
                height = 1080,
                rotationDegrees = 0,
                frameRate = 30f,
                bitrateBps = 1_800_000L,
                profile = null,
                isHdr = isHdr,
                bitDepth = if (isHdr) 10 else 8
            ),
            audioStream = AudioStreamInfo(
                codecMime = "audio/mp4a-latm",
                codecLabel = "AAC",
                sampleRateHz = 48_000,
                channelCount = 2,
                bitrateBps = 128_000L
            )
        )
        return MediaJobRouter(
            media3Engine = unusedEngine(),
            nativeImageEngine = unusedEngine(),
            ffmpegEngine = fakeFfmpeg,
            containerExtensionResolver = { ext },
            encoderCapabilitiesProvider = { caps },
            metadataResolver = { meta }
        )
    }

    @Test
    fun `untouched original trim merge and studio export route to STREAM_COPY_REMUX`() = runBlocking {
        val u = dummyUri()
        val router = buildRouter()

        assertEquals(
            VideoExecutionTier.STREAM_COPY_REMUX,
            router.classifyVideoRouting(MediaJob.TrimConvert(inputUri = u))
        )
        assertEquals(
            VideoExecutionTier.STREAM_COPY_REMUX,
            router.classifyVideoRouting(MediaJob.StudioExport(inputUri = u))
        )
        assertEquals(
            VideoExecutionTier.STREAM_COPY_REMUX,
            router.classifyVideoRouting(MediaJob.Merge(inputUris = listOf(u, u)))
        )
        assertEquals(
            VideoExecutionTier.STREAM_COPY_REMUX,
            router.classifyVideoRouting(MediaJob.Split(inputUri = u, segments = listOf(TimeRangeMs(0, 5000))))
        )
    }

    @Test
    fun `resize crop rotate merge-trim hdr-to-sdr and sdr cube lut route to MEDIA3_TRANSFORMER_HW`() = runBlocking {
        val u = dummyUri()
        val sdrRouter = buildRouter(isHdr = false)
        val hdrRouter = buildRouter(isHdr = true)

        assertEquals(
            VideoExecutionTier.MEDIA3_TRANSFORMER_HW,
            sdrRouter.classifyVideoRouting(
                MediaJob.StudioExport(
                    inputUri = u,
                    targetHeightPx = 720,
                    rotationDegrees = 90,
                    crop = NormalizedCrop(leftFraction = 0.1f, rightFraction = 0.9f)
                )
            )
        )
        assertEquals(
            VideoExecutionTier.MEDIA3_TRANSFORMER_HW,
            sdrRouter.classifyVideoRouting(
                MediaJob.StudioExport(inputUri = u, lutFilePath = "/files/luts/film.cube", lutIntensity = 0.8f)
            )
        )
        assertEquals(
            VideoExecutionTier.MEDIA3_TRANSFORMER_HW,
            hdrRouter.classifyVideoRouting(
                MediaJob.StudioExport(inputUri = u, hdrToSdrToneMap = true)
            )
        )
        assertEquals(
            VideoExecutionTier.MEDIA3_TRANSFORMER_HW,
            hdrRouter.classifyVideoRouting(
                MediaJob.StudioExport(
                    inputUri = u,
                    hdrToSdrToneMap = true,
                    lutFilePath = "/files/luts/teal.cube",
                    lutIntensity = 1.0f
                )
            )
        )
        assertEquals(
            VideoExecutionTier.MEDIA3_TRANSFORMER_HW,
            sdrRouter.classifyVideoRouting(
                MediaJob.Merge(
                    inputUris = listOf(u, u),
                    clipSpecs = listOf(MergeClipSpec(uri = u, trimStartMs = 500L, trimEndMs = 15_000L, gainDb = -3.0f))
                )
            )
        )
    }

    @Test
    fun `vidstab minterpolate showspectrumpic transitions and keep-hdr lut route to FFMPEG_SOFTWARE`() = runBlocking {
        val u = dummyUri()
        val sdrRouter = buildRouter(isHdr = false)
        val hdrRouter = buildRouter(isHdr = true)

        assertEquals(
            VideoExecutionTier.FFMPEG_SOFTWARE,
            sdrRouter.classifyVideoRouting(MediaJob.StudioExport(inputUri = u, stabilizeVideo = true))
        )
        assertEquals(
            VideoExecutionTier.FFMPEG_SOFTWARE,
            sdrRouter.classifyVideoRouting(MediaJob.StudioExport(inputUri = u, smoothMotionInterpolate = true))
        )
        assertEquals(
            VideoExecutionTier.FFMPEG_SOFTWARE,
            sdrRouter.classifyVideoRouting(
                MediaJob.CustomFfmpegCommand(
                    inputUris = listOf(u),
                    argumentsTemplate = "-i {input} -lavfi showspectrumpic=s=1024x512 {output}"
                )
            )
        )
        assertEquals(
            VideoExecutionTier.FFMPEG_SOFTWARE,
            sdrRouter.classifyVideoRouting(
                MediaJob.Merge(inputUris = listOf(u, u), transitionType = MergeTransitionType.CROSSFADE)
            )
        )
        // 10-bit HDR + LUT WITHOUT hdrToSdrToneMap must fall back to FFmpeg because SingleColorLut is SDR-only
        assertEquals(
            VideoExecutionTier.FFMPEG_SOFTWARE,
            hdrRouter.classifyVideoRouting(
                MediaJob.StudioExport(
                    inputUri = u,
                    hdrToSdrToneMap = false,
                    lutFilePath = "/files/luts/film.cube",
                    lutIntensity = 0.7f
                )
            )
        )
        assertFalse(sdrRouter.requiresFfmpegDirectly(MediaJob.StudioExport(inputUri = u, hdrToSdrToneMap = true)))
    }

    @Test
    fun `built native suite1337 libraries have 16KB ELF PT_LOAD alignment`() {
        val candidates = listOf(
            File("build/intermediates/cxx/Debug"),
            File("app/build/intermediates/cxx/Debug")
        )
        val root = candidates.firstOrNull { it.isDirectory } ?: return
        val soFiles = root.walkTopDown().filter { it.isFile && it.name.startsWith("libsuite1337_") && it.extension == "so" }.toList()
        assertTrue("Expected built libsuite1337_*.so binaries under ${root.absolutePath}", soFiles.isNotEmpty())
        for (so in soFiles) {
            val bytes = so.readBytes()
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val phoff = bb.getLong(32).toInt()
            val phentsize = bb.getShort(54).toInt() and 0xFFFF
            val phnum = bb.getShort(56).toInt() and 0xFFFF
            var loadCount = 0
            for (i in 0 until phnum) {
                val off = phoff + i * phentsize
                if (bb.getInt(off) == 1) { // PT_LOAD
                    loadCount++
                    val align = bb.getLong(off + 48)
                    assertTrue("${so.name} PT_LOAD align $align < 16384", align >= 16_384L)
                }
            }
            assertTrue("${so.name} had no PT_LOAD segments", loadCount > 0)
        }
    }
}
