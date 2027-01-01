package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM XMP builder and JPEG+MP4 muxer creating Android / Google / Samsung compliant
 * Motion Photos carrying both legacy `GCamera:MicroVideoOffset` and MotionPhoto v2
 * `Container:Directory` metadata.
 */
object MotionPhotoMuxer {
    private const val XMP_NAMESPACE_PREFIX = "http://ns.adobe.com/xap/1.0/\u0000"

    fun buildMotionPhotoXmpApp1Segment(
        videoLengthBytes: Long,
        presentationTimestampUs: Long = 0L
    ): ByteArray {
        val xml = buildString {
            append("""<x:xmpmeta xmlns:x="adobe:ns:meta/">""")
            append("""<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""")
            append("""<rdf:Description rdf:about="" """)
            append("""xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" """)
            append("""xmlns:Container="http://ns.google.com/photos/1.0/container/" """)
            append("""xmlns:Item="http://ns.google.com/photos/1.0/container/item/" """)
            append("""GCamera:MicroVideo="1" """)
            append("""GCamera:MicroVideoVersion="1" """)
            append("""GCamera:MicroVideoOffset="$videoLengthBytes" """)
            append("""GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs" """)
            append("""GCamera:MotionPhoto="1" """)
            append("""GCamera:MotionPhotoVersion="1" """)
            append("""GCamera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs">""")
            append("""<Container:Directory><rdf:Seq>""")
            append("""<rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li>""")
            append("""<rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="MotionPhoto" Item:Mime="video/mp4" Item:Length="$videoLengthBytes"/></rdf:li>""")
            append("""</rdf:Seq></Container:Directory>""")
            append("""</rdf:Description></rdf:RDF></x:xmpmeta>""")
        }
        val payload = XMP_NAMESPACE_PREFIX.toByteArray(StandardCharsets.UTF_8) +
            xml.toByteArray(StandardCharsets.UTF_8)
        val segLen = payload.size + 2
        val out = ByteArray(2 + 2 + payload.size)
        out[0] = 0xFF.toByte()
        out[1] = 0xE1.toByte()
        out[2] = ((segLen ushr 8) and 0xFF).toByte()
        out[3] = (segLen and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 4, payload.size)
        return out
    }

    fun injectXmpAndMux(
        jpegBytes: ByteArray,
        mp4Bytes: ByteArray,
        presentationTimestampUs: Long = 0L
    ): ByteArray {
        require(jpegBytes.size >= 4 && (jpegBytes[0].toInt() and 0xFF) == 0xFF && (jpegBytes[1].toInt() and 0xFF) == 0xD8) {
            "Input still image must be a valid JPEG."
        }
        require(mp4Bytes.size >= 16) { "Input video clip is too short to mux." }

        val app1 = buildMotionPhotoXmpApp1Segment(mp4Bytes.size.toLong(), presentationTimestampUs)
        var insertPos = 2
        // Skip APP0 (FF E0) if present immediately after SOI
        if (jpegBytes.size > 6 && (jpegBytes[2].toInt() and 0xFF) == 0xFF && (jpegBytes[3].toInt() and 0xFF) == 0xE0) {
            val app0Len = ((jpegBytes[4].toInt() and 0xFF) shl 8) or (jpegBytes[5].toInt() and 0xFF)
            if (2 + 2 + app0Len < jpegBytes.size) insertPos = 4 + app0Len
        }

        val out = ByteArrayOutputStream(jpegBytes.size + app1.size + mp4Bytes.size)
        out.write(jpegBytes, 0, insertPos)
        out.write(app1)
        out.write(jpegBytes, insertPos, jpegBytes.size - insertPos)
        out.write(mp4Bytes)
        return out.toByteArray()
    }
}

class MotionPhotoOperations(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val extractor: MotionPhotoExtractor = MotionPhotoExtractor(storage)
) {
    suspend fun probe(uri: Uri): MotionPhotoProbe = extractor.probe(uri)
    suspend fun extractVideo(uri: Uri): Uri = extractor.extractEmbeddedVideo(uri)
    suspend fun saveCleanStill(uri: Uri): Uri = extractor.saveCleanStillPhoto(uri)

    suspend fun promoteFrameToPrimaryStill(
        motionPhotoUri: Uri,
        timestampUs: Long,
        keepMotionClip: Boolean
    ): Uri = withContext(Dispatchers.IO) {
        val name = storage.resolveDisplayName(motionPhotoUri).substringBeforeLast('.')
        val scratchIn = storage.copyUriToScratchFile(motionPhotoUri, "mp_prom_in", "jpg")
        val tempVid = File(context.cacheDir, "mp_prom_vid_${System.nanoTime()}.mp4")
        val tempOut = storage.createScratchFile("mp_prom_out", "jpg")
        val retriever = MediaMetadataRetriever()
        try {
            val info = MotionPhotoExtractor.probeFile(scratchIn)
            if (!info.isMotionPhoto || info.videoOffsetBytes <= 0L) {
                throw IOException("Not a Motion Photo.")
            }
            scratchIn.inputStream().use { inp ->
                var skipped = 0L
                while (skipped < info.videoOffsetBytes) {
                    val s = inp.skip(info.videoOffsetBytes - skipped)
                    if (s <= 0L) break
                    skipped += s
                }
                tempVid.outputStream().use { out -> inp.copyTo(out) }
            }
            retriever.setDataSource(tempVid.absolutePath)
            val frame = retriever.getFrameAtTime(timestampUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw IOException("Could not decode frame at requested timestamp.")
            val jpegBaos = ByteArrayOutputStream()
            try {
                frame.compress(Bitmap.CompressFormat.JPEG, 94, jpegBaos)
            } finally {
                if (!frame.isRecycled) frame.recycle()
            }
            val jpegBytes = jpegBaos.toByteArray()
            if (keepMotionClip) {
                val mp4Bytes = tempVid.readBytes()
                tempOut.writeBytes(MotionPhotoMuxer.injectXmpAndMux(jpegBytes, mp4Bytes, timestampUs))
            } else {
                tempOut.writeBytes(jpegBytes)
            }
            storage.commitScratchFile(
                scratchFile = tempOut,
                explicitTargetUri = null,
                suggestedBaseName = if (keepMotionClip) "${name}_cover_motion" else "${name}_frame",
                extension = "jpg",
                mimeType = "image/jpeg"
            )
        } finally {
            runCatching { retriever.release() }
            runCatching { scratchIn.delete() }
            runCatching { tempVid.delete() }
            runCatching { tempOut.delete() }
        }
    }

    suspend fun muxStillAndVideoToMotionPhoto(photoUri: Uri, videoUri: Uri): Uri = withContext(Dispatchers.IO) {
        val name = storage.resolveDisplayName(photoUri).substringBeforeLast('.')
        val photoFile = storage.copyUriToScratchFile(photoUri, "mux_img", storage.resolveExtension(photoUri, "jpg"))
        val videoFile = storage.copyUriToScratchFile(videoUri, "mux_vid", "mp4")
        val outFile = storage.createScratchFile("mux_mp", "jpg")
        try {
            val jpegBytes = if (photoFile.extension.equals("jpg", true) || photoFile.extension.equals("jpeg", true)) {
                photoFile.readBytes()
            } else {
                val bmp = android.graphics.BitmapFactory.decodeFile(photoFile.absolutePath)
                    ?: throw IOException("Could not decode still image.")
                try {
                    ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }.toByteArray()
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            val mp4Bytes = videoFile.readBytes()
            outFile.writeBytes(MotionPhotoMuxer.injectXmpAndMux(jpegBytes, mp4Bytes))
            storage.commitScratchFile(
                scratchFile = outFile,
                explicitTargetUri = null,
                suggestedBaseName = "${name}_motion_photo",
                extension = "jpg",
                mimeType = "image/jpeg"
            )
        } finally {
            runCatching { photoFile.delete() }
            runCatching { videoFile.delete() }
            runCatching { outFile.delete() }
        }
    }
}
