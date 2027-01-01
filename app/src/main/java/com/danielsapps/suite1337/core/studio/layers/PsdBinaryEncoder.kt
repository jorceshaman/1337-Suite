package com.danielsapps.suite1337.core.studio.layers

import kotlin.math.min
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

data class PsdLayerInput(
    val name: String,
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val opacityByte: Int = 255,
    val visible: Boolean = true,
    val clipToBelow: Boolean = false,
    val blendModePsdKey: String = "norm"
)

/**
 * Pure-JVM Adobe Photoshop `.psd` (v1, 8-bit RGB+Alpha, PackBits RLE) binary encoder.
 * Writes valid Layer Records (all 14 blend keys, opacity, visibility, clipping mask flag,
 * Pascal name + Unicode `luni` tagged block) and merged composite preview data.
 */
object PsdBinaryEncoder {

    fun encodePsd(
        width: Int,
        height: Int,
        layers: List<PsdLayerInput>,
        mergedArgb: IntArray,
        output: OutputStream
    ) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = output.buffered()

        // 1. File Header (26 bytes)
        out.write("8BPS".toByteArray(StandardCharsets.US_ASCII))
        writeU16(out, 1) // Version 1 (PSD)
        repeat(6) { out.write(0) } // Reserved
        writeU16(out, 4) // Channels: R, G, B, A
        writeU32(out, h)
        writeU32(out, w)
        writeU16(out, 8) // Depth: 8 bits/channel
        writeU16(out, 3) // Color Mode: RGB

        // 2. Color Mode Data (empty)
        writeU32(out, 0)

        // 3. Image Resources (empty)
        writeU32(out, 0)

        // 4. Layer & Mask Information Section
        val layerInfoBytes = buildLayerInfoSection(layers)
        if (layers.isEmpty()) {
            writeU32(out, 0)
        } else {
            val paddedLayerInfo = if (layerInfoBytes.size % 2 != 0) layerInfoBytes + byteArrayOf(0) else layerInfoBytes
            val sectionLen = 4 + paddedLayerInfo.size + 4 // layerInfoLen + layerInfo + globalLayerMaskLen(0)
            writeU32(out, sectionLen)
            writeU32(out, paddedLayerInfo.size)
            out.write(paddedLayerInfo)
            writeU32(out, 0) // Global layer mask info length
        }

        // 5. Merged Image Data (compression = 1: PackBits RLE across R, G, B, A planes)
        writeU16(out, 1)
        val planeR = ByteArray(w * h)
        val planeG = ByteArray(w * h)
        val planeB = ByteArray(w * h)
        val planeA = ByteArray(w * h)
        val count = min(w * h, mergedArgb.size)
        for (i in 0 until count) {
            val px = mergedArgb[i]
            planeA[i] = ((px ushr 24) and 0xFF).toByte()
            planeR[i] = ((px ushr 16) and 0xFF).toByte()
            planeG[i] = ((px ushr 8) and 0xFF).toByte()
            planeB[i] = (px and 0xFF).toByte()
        }
        val planes = listOf(planeR, planeG, planeB, planeA)
        val encodedRows = ArrayList<ByteArray>(h * 4)
        for (plane in planes) {
            for (y in 0 until h) {
                encodedRows += packBitsEncode(plane, y * w, w)
            }
        }
        for (row in encodedRows) writeU16(out, row.size)
        for (row in encodedRows) out.write(row)
        out.flush()
    }

    private fun buildLayerInfoSection(layers: List<PsdLayerInput>): ByteArray {
        val baos = ByteArrayOutputStream()
        writeU16(baos, layers.size)
        val channelPayloads = ArrayList<ByteArray>(layers.size)

        for (layer in layers) {
            val lw = layer.width.coerceAtLeast(1)
            val lh = layer.height.coerceAtLeast(1)
            val chOrder = intArrayOf(-1, 0, 1, 2) // A, R, G, B
            val chDataBuf = ByteArrayOutputStream()
            val chLengths = IntArray(4)
            for (cIdx in 0 until 4) {
                val shift = when (chOrder[cIdx]) { -1 -> 24; 0 -> 16; 1 -> 8; else -> 0 }
                val plane = ByteArray(lw * lh) { i ->
                    if (i < layer.argbPixels.size) ((layer.argbPixels[i] ushr shift) and 0xFF).toByte() else 0
                }
                val encoded = encodeChannelWithRle(plane, lw, lh)
                chLengths[cIdx] = encoded.size
                chDataBuf.write(encoded)
            }
            channelPayloads += chDataBuf.toByteArray()

            // Bounding rectangle: top, left, bottom, right
            writeU32(baos, 0); writeU32(baos, 0); writeU32(baos, lh); writeU32(baos, lw)
            writeU16(baos, 4) // Channel count
            for (cIdx in 0 until 4) {
                writeU16(baos, chOrder[cIdx])
                writeU32(baos, chLengths[cIdx])
            }
            baos.write("8BIM".toByteArray(StandardCharsets.US_ASCII))
            val key = layer.blendModePsdKey.padEnd(4, ' ').take(4)
            baos.write(key.toByteArray(StandardCharsets.US_ASCII))
            baos.write(layer.opacityByte.coerceIn(0, 255))
            baos.write(if (layer.clipToBelow) 1 else 0) // Clipping: 0 = base, 1 = non-base
            baos.write(if (layer.visible) 0x00 else 0x02) // Flags: bit 1 = hidden
            baos.write(0) // Filler

            val extra = buildExtraLayerData(layer.name)
            writeU32(baos, extra.size)
            baos.write(extra)
        }
        channelPayloads.forEach { baos.write(it) }
        return baos.toByteArray()
    }

    private fun buildExtraLayerData(layerName: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeU32(out, 0) // Layer mask data length
        writeU32(out, 0) // Blending ranges length
        val asciiBytes = layerName.take(255).toByteArray(StandardCharsets.ISO_8859_1)
        out.write(asciiBytes.size)
        out.write(asciiBytes)
        val totalNameBytes = 1 + asciiBytes.size
        val pad = (4 - (totalNameBytes % 4)) % 4
        repeat(pad) { out.write(0) }

        // Unicode name block (`luni`)
        val utf16Chars = layerName.take(255)
        val luniLen = 4 + utf16Chars.length * 2
        val luniPad = if (luniLen % 2 != 0) 1 else 0
        out.write("8BIMluni".toByteArray(StandardCharsets.US_ASCII))
        writeU32(out, luniLen + luniPad)
        writeU32(out, utf16Chars.length)
        for (ch in utf16Chars) writeU16(out, ch.code)
        repeat(luniPad) { out.write(0) }
        return out.toByteArray()
    }

    private fun encodeChannelWithRle(plane: ByteArray, w: Int, h: Int): ByteArray {
        val rows = ArrayList<ByteArray>(h)
        for (y in 0 until h) rows += packBitsEncode(plane, y * w, w)
        val out = ByteArrayOutputStream(2 + h * 2 + rows.sumOf { it.size })
        writeU16(out, 1) // RLE compression
        for (r in rows) writeU16(out, r.size)
        for (r in rows) out.write(r)
        return out.toByteArray()
    }

    internal fun packBitsEncode(src: ByteArray, offset: Int, length: Int): ByteArray {
        val out = ByteArrayOutputStream(length + 4)
        var i = 0
        while (i < length) {
            val b = src[offset + i]
            var runLen = 1
            while (i + runLen < length && runLen < 128 && src[offset + i + runLen] == b) runLen++
            if (runLen >= 3) {
                out.write((257 - runLen) and 0xFF)
                out.write(b.toInt() and 0xFF)
                i += runLen
            } else {
                val litStart = i
                i += runLen
                while (i < length && (i - litStart) < 128) {
                    val cur = src[offset + i]
                    if (i + 2 < length && src[offset + i + 1] == cur && src[offset + i + 2] == cur) break
                    i++
                }
                val litLen = i - litStart
                out.write(litLen - 1)
                out.write(src, offset + litStart, litLen)
            }
        }
        return out.toByteArray()
    }

    private fun writeU16(out: OutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeU32(out: OutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}
