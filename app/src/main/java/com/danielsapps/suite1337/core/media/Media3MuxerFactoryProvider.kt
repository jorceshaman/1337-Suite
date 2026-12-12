package com.danielsapps.suite1337.core.media

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.AacMuxer
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.OggMuxer
import androidx.media3.muxer.SeekableMuxerOutput
import androidx.media3.muxer.WavMuxer
import androidx.media3.muxer.WebmMuxer
import androidx.media3.transformer.InAppMp4Muxer
import com.google.common.collect.ImmutableList
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Provides Media3 `1.11.1` [Muxer.Factory] instances for all containers natively supported by
 * `media3-muxer` and `media3-transformer`:
 * - `.mp4` / `.m4v` / `.m4a` -> [InAppMp4Muxer.Factory] (or [AacMuxer] for raw ADTS)
 * - `.webm` -> [WebmMuxer] (VP8/VP9 + Opus/Vorbis)
 * - `.opus` / `.ogg` -> [OggMuxer] (Opus)
 * - `.wav` -> [WavMuxer] (16-bit PCM)
 */
@OptIn(UnstableApi::class)
object Media3MuxerFactoryProvider {

    fun factoryFor(
        container: ContainerFormat,
        audioCodec: AudioCodecOption
    ): Muxer.Factory? = when (container) {
        ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.M4A -> InAppMp4Muxer.Factory()
        ContainerFormat.WEBM -> WebmMuxerFactory()
        ContainerFormat.OPUS, ContainerFormat.OPUS_OGG ->
            if (audioCodec == AudioCodecOption.OPUS || audioCodec == AudioCodecOption.MATCH_SOURCE) {
                OggOpusMuxerFactory()
            } else null
        ContainerFormat.WAV ->
            if (audioCodec == AudioCodecOption.PCM_16 || audioCodec == AudioCodecOption.MATCH_SOURCE) {
                WavMuxerFactory()
            } else null
        else -> null
    }

    /** Optional raw ADTS AAC factory for single-track AAC streams. */
    fun aacAdtsFactory(): Muxer.Factory = AacAdtsMuxerFactory()

    private class WebmMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            WebmMuxer.Builder(SeekableMuxerOutput.of(path)).build()

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            when (trackType) {
                C.TRACK_TYPE_VIDEO -> ImmutableList.of(MimeTypes.VIDEO_VP8, MimeTypes.VIDEO_VP9)
                C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)
                else -> ImmutableList.of()
            }
    }

    private class OggOpusMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            ClosingStreamMuxer(
                stream = FileOutputStream(path),
                delegateFactory = { fos -> OggMuxer.Builder(fos.channel).build() }
            )

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            when (trackType) {
                C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_OPUS)
                else -> ImmutableList.of()
            }
    }

    private class AacAdtsMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            ClosingStreamMuxer(
                stream = FileOutputStream(path),
                delegateFactory = { fos -> AacMuxer(fos) }
            )

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            when (trackType) {
                C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_AAC)
                else -> ImmutableList.of()
            }
    }

    private class WavMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            WavMuxer(SeekableMuxerOutput.of(path))

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            when (trackType) {
                C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_RAW)
                else -> ImmutableList.of()
            }
    }

    private class ClosingStreamMuxer(
        private val stream: FileOutputStream,
        delegateFactory: (FileOutputStream) -> Muxer
    ) : Muxer {
        private val delegate: Muxer = delegateFactory(stream)

        override fun addTrack(format: Format): Int = delegate.addTrack(format)

        override fun writeSampleData(
            trackId: Int,
            byteBuffer: ByteBuffer,
            bufferInfo: BufferInfo
        ) = delegate.writeSampleData(trackId, byteBuffer, bufferInfo)

        override fun addMetadataEntry(metadataEntry: Metadata.Entry) =
            delegate.addMetadataEntry(metadataEntry)

        override fun close() {
            try {
                delegate.close()
            } finally {
                runCatching { stream.close() }
            }
        }
    }
}
