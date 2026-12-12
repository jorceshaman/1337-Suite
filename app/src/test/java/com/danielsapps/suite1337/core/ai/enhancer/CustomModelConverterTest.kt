package com.danielsapps.suite1337.core.ai.enhancer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CustomModelConverterTest {

    @Test
    fun `synthesizes valid ONNX graph from SRVGGNetCompact safetensors without native libs`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("custom_conv_test_").toFile()
        try {
            val safeFile = File(tmpDir, "compact_2x.safetensors")
            val outOnnx = File(tmpDir, "compact_2x.onnx")

            // Minimal 3-conv SRVGGNetCompact 2x weights:
            // body.0: Conv(in=3, out=8, 3x3), body.1: PReLU(8),
            // body.2: Conv(in=8, out=8, 3x3), body.3: PReLU(8),
            // body.4: Conv(in=8, out=12 (=3*2^2), 3x3)
            val w0 = FloatArray(8 * 3 * 3 * 3) { 0.01f }
            val b0 = FloatArray(8) { 0f }
            val w1 = FloatArray(8) { 0.2f }
            val w2 = FloatArray(8 * 8 * 3 * 3) { 0.01f }
            val b2 = FloatArray(8) { 0f }
            val w3 = FloatArray(8) { 0.2f }
            val w4 = FloatArray(12 * 8 * 3 * 3) { 0.01f }
            val b4 = FloatArray(12) { 0f }

            writeMinimalSafetensors(
                safeFile,
                linkedMapOf(
                    "body.0.weight" to (longArrayOf(8, 3, 3, 3) to w0),
                    "body.0.bias" to (longArrayOf(8) to b0),
                    "body.1.weight" to (longArrayOf(8) to w1),
                    "body.2.weight" to (longArrayOf(8, 8, 3, 3) to w2),
                    "body.2.bias" to (longArrayOf(8) to b2),
                    "body.3.weight" to (longArrayOf(8) to w3),
                    "body.4.weight" to (longArrayOf(12, 8, 3, 3) to w4),
                    "body.4.bias" to (longArrayOf(12) to b4)
                )
            )

            val weights = SafeWeightAndMnnReaders.readSafetensors(safeFile)
            assertEquals(8, weights.size)

            val report = CustomModelConverter().synthesizeOpenModelDbOnnx(
                rawWeights = weights,
                sourceFormat = "safetensors",
                outputOnnxFile = outOnnx
            )
            assertEquals("SRVGGNetCompact", report.detectedArchitecture)
            assertEquals(2, report.detectedScaleFactor)
            assertTrue(outOnnx.exists() && outOnnx.length() > 64L)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `blocks malicious pickle GLOBAL opcodes in PyTorch ZIP with SecurityException`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("pickle_sec_test_").toFile()
        try {
            val maliciousPth = File(tmpDir, "evil.pth")
            // Pickle v2 payload executing os.system('echo pwn') via GLOBAL + SHORT_BINUNICODE + TUPLE1 + REDUCE + STOP
            val pkl = ByteArrayOutputStream().apply {
                write(0x80); write(2) // PROTO 2
                write('c'.code) // GLOBAL
                write("os\nsystem\n".toByteArray(Charsets.US_ASCII))
                write(0x8C); write(3); write("pwd".toByteArray(Charsets.US_ASCII)) // SHORT_BINUNICODE
                write(0x85) // TUPLE1
                write('R'.code) // REDUCE
                write('.'.code) // STOP
            }.toByteArray()

            ZipOutputStream(maliciousPth.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("archive/data.pkl"))
                zos.write(pkl)
                zos.closeEntry()
            }

            var rejected = false
            try {
                SafeWeightAndMnnReaders.readPyTorchZipArchive(maliciousPth)
            } catch (_: UnsafeModelFormatException) {
                rejected = true
            }
            assertTrue("Arbitrary pickle GLOBAL must throw UnsafeModelFormatException", rejected)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `blocks legacy non-ZIP raw pickle files for safety`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("raw_pkl_test_").toFile()
        try {
            val rawFile = File(tmpDir, "legacy.ckpt")
            rawFile.writeBytes(byteArrayOf(0x80.toByte(), 2, 'c'.code.toByte()))
            var rejected = false
            try {
                SafeWeightAndMnnReaders.readPyTorchZipArchive(rawFile)
            } catch (_: UnsafeModelFormatException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun writeMinimalSafetensors(
        target: File,
        tensors: Map<String, Pair<LongArray, FloatArray>>
    ) {
        val sb = StringBuilder("{")
        val dataOut = ByteArrayOutputStream()
        var curOffset = 0L
        var first = true
        for ((name, pair) in tensors) {
            val (shape, floats) = pair
            val byteLen = floats.size * 4L
            if (!first) sb.append(',')
            first = false
            val shapeStr = shape.joinToString(prefix = "[", postfix = "]")
            sb.append('"').append(name).append('"')
                .append(":{\"dtype\":\"F32\",\"shape\":")
                .append(shapeStr)
                .append(",\"data_offsets\":[")
                .append(curOffset).append(',').append(curOffset + byteLen)
                .append("]}")

            val bb = ByteBuffer.allocate(floats.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            floats.forEach { bb.putFloat(it) }
            dataOut.write(bb.array())
            curOffset += byteLen
        }
        sb.append('}')
        val headerBytes = sb.toString().toByteArray(Charsets.UTF_8)
        val lenBb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(headerBytes.size.toLong())
        target.outputStream().use { out ->
            out.write(lenBb.array())
            out.write(headerBytes)
            out.write(dataOut.toByteArray())
        }
    }

    @Test
    fun `PyTorch reader decodes DoubleStorage accurately and skips LongStorage num_batches_tracked`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("pt_dtype_test_").toFile()
        try {
            val ptFile = File(tmpDir, "double_and_tracker.pth")
            // Build minimal pickle dict:
            // {
            //   "conv.weight": torch._utils._rebuild_tensor_v2(DoubleStorage('0', 2), 0, (2,), (1,), False, OrderedDict()),
            //   "bn.num_batches_tracked": torch._utils._rebuild_tensor_v2(LongStorage('1', 1), 0, (1,), (1,), False, OrderedDict())
            // }
            fun ByteArrayOutputStream.writeShortAscii(s: String) {
                val b = s.toByteArray(Charsets.US_ASCII)
                write(0x8C); write(b.size); write(b)
            }
            fun ByteArrayOutputStream.writeStorageTuple(globalName: String, key: String, numel: Int) {
                write(0x28) // MARK
                writeShortAscii("storage")
                write('c'.code); write("torch\n$globalName\n".toByteArray(Charsets.US_ASCII))
                writeShortAscii(key)
                writeShortAscii("cpu")
                write(0x4B); write(numel) // BININT1
                write(0x74) // TUPLE
                write(0x51) // BINPERSID
            }
            val pkl = ByteArrayOutputStream().apply {
                write(0x80); write(2) // PROTO 2
                write('}'.code) // EMPTY_DICT
                write(0x28) // MARK for SETITEMS
                // Entry 1: conv.weight
                writeShortAscii("conv.weight")
                write('c'.code); write("torch._utils\n_rebuild_tensor_v2\n".toByteArray(Charsets.US_ASCII))
                write(0x28) // MARK
                writeStorageTuple("DoubleStorage", "0", 2)
                write(0x4B); write(0) // offset 0
                write(0x4B); write(2); write(0x85) // (2,)
                write(0x4B); write(1); write(0x85) // (1,)
                write(0x89) // NEWFALSE
                write('}'.code)
                write(0x74); write('R'.code) // TUPLE + REDUCE
                // Entry 2: bn.num_batches_tracked
                writeShortAscii("bn.num_batches_tracked")
                write('c'.code); write("torch._utils\n_rebuild_tensor_v2\n".toByteArray(Charsets.US_ASCII))
                write(0x28) // MARK
                writeStorageTuple("LongStorage", "1", 1)
                write(0x4B); write(0)
                write(0x4B); write(1); write(0x85)
                write(0x4B); write(1); write(0x85)
                write(0x89)
                write('}'.code)
                write(0x74); write('R'.code)
                write(0x75) // SETITEMS
                write('.'.code) // STOP
            }.toByteArray()

            val dblBytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(1.25).putDouble(-2.5).array()
            val longBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(42L).array()
            ZipOutputStream(ptFile.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("archive/data.pkl")); zos.write(pkl); zos.closeEntry()
                zos.putNextEntry(ZipEntry("archive/data/0")); zos.write(dblBytes); zos.closeEntry()
                zos.putNextEntry(ZipEntry("archive/data/1")); zos.write(longBytes); zos.closeEntry()
            }

            val parsed = SafeWeightAndMnnReaders.readPyTorchZipArchive(ptFile)
            assertEquals(1, parsed.size)
            val w = parsed["conv.weight"]!!
            assertEquals(1.25f, w.data[0], 1e-4f)
            assertEquals(-2.5f, w.data[1], 1e-4f)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
