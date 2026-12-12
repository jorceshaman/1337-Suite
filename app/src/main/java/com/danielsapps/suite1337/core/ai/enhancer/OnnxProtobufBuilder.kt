package com.danielsapps.suite1337.core.ai.enhancer

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Zero-dependency pure-Kotlin ONNX IR v8 / Opset 17 `ModelProto` binary Protobuf writer.
 * Enables synthesis of valid `.onnx` models directly on-device from `.safetensors`,
 * PyTorch `.pt`/`.pth`/`.ckpt` tensor storages, and `.mnn` FlatBuffer graphs without external libraries.
 */
class OnnxProtobufBuilder(
    private val graphName: String = "suite1337_enhancer_graph",
    private val opsetVersion: Long = 17L
) {
    private val initializers = mutableListOf<ByteArray>()
    private val nodes = mutableListOf<ByteArray>()
    private val inputs = mutableListOf<ByteArray>()
    private val outputs = mutableListOf<ByteArray>()
    private var nodeCounter = 0

    fun addImageInput(
        name: String,
        channels: Int = 3,
        isFp16: Boolean = false
    ) {
        inputs += encodeValueInfoNchw(
            name = name,
            channels = channels.toLong(),
            elemType = if (isFp16) ELEM_FLOAT16 else ELEM_FLOAT
        )
    }

    fun addImageOutput(
        name: String,
        channels: Int = 3,
        isFp16: Boolean = false
    ) {
        outputs += encodeValueInfoNchw(
            name = name,
            channels = channels.toLong(),
            elemType = if (isFp16) ELEM_FLOAT16 else ELEM_FLOAT
        )
    }

    fun addFloatInitializer(name: String, dims: LongArray, data: FloatArray) {
        val raw = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in data) raw.putFloat(v)
        initializers += encodeTensorProto(name, dims, ELEM_FLOAT, raw.array())
    }

    fun addFloat16Initializer(name: String, dims: LongArray, halfShorts: ShortArray) {
        val raw = ByteBuffer.allocate(halfShorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in halfShorts) raw.putShort(v)
        initializers += encodeTensorProto(name, dims, ELEM_FLOAT16, raw.array())
    }

    fun addInt64Initializer(name: String, dims: LongArray, data: LongArray) {
        val raw = ByteBuffer.allocate(data.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (v in data) raw.putLong(v)
        initializers += encodeTensorProto(name, dims, ELEM_INT64, raw.array())
    }

    fun addConvNode(
        inputName: String,
        weightName: String,
        biasName: String?,
        outputName: String,
        kernelH: Int,
        kernelW: Int,
        padTop: Int = kernelH / 2,
        padLeft: Int = kernelW / 2,
        padBottom: Int = kernelH / 2,
        padRight: Int = kernelW / 2,
        strideH: Int = 1,
        strideW: Int = 1,
        dilationH: Int = 1,
        dilationW: Int = 1,
        groups: Int = 1
    ) {
        val attrs = buildList {
            add(encodeAttrInts("kernel_shape", longArrayOf(kernelH.toLong(), kernelW.toLong())))
            add(encodeAttrInts("pads", longArrayOf(padTop.toLong(), padLeft.toLong(), padBottom.toLong(), padRight.toLong())))
            add(encodeAttrInts("strides", longArrayOf(strideH.toLong(), strideW.toLong())))
            add(encodeAttrInts("dilations", longArrayOf(dilationH.toLong(), dilationW.toLong())))
            if (groups != 1) {
                add(encodeAttrInt("group", groups.toLong()))
            }
        }
        val ins = if (biasName != null) listOf(inputName, weightName, biasName) else listOf(inputName, weightName)
        addNode("Conv", ins, listOf(outputName), attrs)
    }

    fun addPReluNode(inputName: String, slopeName: String, outputName: String) {
        addNode("PRelu", listOf(inputName, slopeName), listOf(outputName), emptyList())
    }

    fun addLeakyReluNode(inputName: String, outputName: String, alpha: Float = 0.2f) {
        addNode("LeakyRelu", listOf(inputName), listOf(outputName), listOf(encodeAttrFloat("alpha", alpha)))
    }

    fun addReluNode(inputName: String, outputName: String) {
        addNode("Relu", listOf(inputName), listOf(outputName), emptyList())
    }

    fun addClipNode(inputName: String, minName: String, maxName: String, outputName: String) {
        addNode("Clip", listOf(inputName, minName, maxName), listOf(outputName), emptyList())
    }

    fun addSigmoidNode(inputName: String, outputName: String) {
        addNode("Sigmoid", listOf(inputName), listOf(outputName), emptyList())
    }

    fun addTanhNode(inputName: String, outputName: String) {
        addNode("Tanh", listOf(inputName), listOf(outputName), emptyList())
    }

    fun addBinaryNode(opType: String, inputA: String, inputB: String, outputName: String) {
        addNode(opType, listOf(inputA, inputB), listOf(outputName), emptyList())
    }

    fun addConcatNode(inputs: List<String>, outputName: String, axis: Int = 1) {
        addNode("Concat", inputs, listOf(outputName), listOf(encodeAttrInt("axis", axis.toLong())))
    }

    fun addDepthToSpaceNode(inputName: String, outputName: String, blockSize: Int, mode: String = "CRD") {
        addNode(
            "DepthToSpace",
            listOf(inputName),
            listOf(outputName),
            listOf(encodeAttrInt("blocksize", blockSize.toLong()), encodeAttrString("mode", mode))
        )
    }

    fun addSpaceToDepthNode(inputName: String, outputName: String, blockSize: Int) {
        addNode(
            "SpaceToDepth",
            listOf(inputName),
            listOf(outputName),
            listOf(encodeAttrInt("blocksize", blockSize.toLong()))
        )
    }

    fun addResizeScalesNode(
        inputName: String,
        scalesTensorName: String,
        outputName: String,
        mode: String = "nearest"
    ) {
        addNode(
            "Resize",
            listOf(inputName, "", scalesTensorName),
            listOf(outputName),
            listOf(encodeAttrString("mode", mode))
        )
    }

    fun addPadNode(
        inputName: String,
        padsTensorName: String,
        outputName: String,
        mode: String = "reflect"
    ) {
        addNode(
            "Pad",
            listOf(inputName, padsTensorName),
            listOf(outputName),
            listOf(encodeAttrString("mode", mode))
        )
    }

    fun addIdentityNode(inputName: String, outputName: String) {
        addNode("Identity", listOf(inputName), listOf(outputName), emptyList())
    }

    fun addNode(
        opType: String,
        inputNames: List<String>,
        outputNames: List<String>,
        attributes: List<ByteArray>
    ) {
        val buf = ProtoWriter()
        for (inName in inputNames) buf.writeString(1, inName)
        for (outName in outputNames) buf.writeString(2, outName)
        buf.writeString(3, "${opType}_${nodeCounter++}")
        buf.writeString(4, opType)
        for (attr in attributes) buf.writeBytes(5, attr)
        nodes += buf.toByteArray()
    }

    fun buildBytes(): ByteArray {
        val graph = ProtoWriter()
        for (n in nodes) graph.writeBytes(1, n)
        graph.writeString(2, graphName)
        for (init in initializers) graph.writeBytes(5, init)
        for (inp in inputs) graph.writeBytes(11, inp)
        for (out in outputs) graph.writeBytes(12, out)

        val opset = ProtoWriter().apply {
            writeString(1, "") // default ai.onnx domain
            writeInt64(2, opsetVersion)
        }.toByteArray()

        val model = ProtoWriter().apply {
            writeInt64(1, 8L) // ir_version 8
            writeString(2, "1337Suite-CustomModelConverter")
            writeInt64(4, 1L) // model_version
            writeBytes(7, graph.toByteArray())
            writeBytes(8, opset)
        }
        return model.toByteArray()
    }

    fun writeToFile(outFile: File) {
        outFile.parentFile?.mkdirs()
        outFile.writeBytes(buildBytes())
    }

    private fun encodeValueInfoNchw(name: String, channels: Long, elemType: Int): ByteArray {
        val dimBatch = ProtoWriter().apply { writeInt64(1, 1L) }.toByteArray()
        val dimCh = ProtoWriter().apply { writeInt64(1, channels) }.toByteArray()
        val dimH = ProtoWriter().apply { writeString(2, "height") }.toByteArray()
        val dimW = ProtoWriter().apply { writeString(2, "width") }.toByteArray()

        val shape = ProtoWriter().apply {
            writeBytes(1, dimBatch)
            writeBytes(1, dimCh)
            writeBytes(1, dimH)
            writeBytes(1, dimW)
        }.toByteArray()

        val tensorType = ProtoWriter().apply {
            writeInt32(1, elemType)
            writeBytes(2, shape)
        }.toByteArray()

        val typeProto = ProtoWriter().apply {
            writeBytes(1, tensorType)
        }.toByteArray()

        return ProtoWriter().apply {
            writeString(1, name)
            writeBytes(2, typeProto)
        }.toByteArray()
    }

    private fun encodeTensorProto(
        name: String,
        dims: LongArray,
        dataType: Int,
        rawData: ByteArray
    ): ByteArray {
        return ProtoWriter().apply {
            writePackedInt64(1, dims)
            writeInt32(2, dataType)
            writeString(8, name)
            writeBytes(9, rawData)
        }.toByteArray()
    }

    private fun encodeAttrFloat(name: String, value: Float): ByteArray = ProtoWriter().apply {
        writeString(1, name)
        writeFixed32Float(2, value)
        writeInt32(20, 1) // FLOAT
    }.toByteArray()

    private fun encodeAttrInt(name: String, value: Long): ByteArray = ProtoWriter().apply {
        writeString(1, name)
        writeInt64(3, value)
        writeInt32(20, 2) // INT
    }.toByteArray()

    private fun encodeAttrString(name: String, value: String): ByteArray = ProtoWriter().apply {
        writeString(1, name)
        writeBytes(4, value.toByteArray(Charsets.UTF_8))
        writeInt32(20, 3) // STRING
    }.toByteArray()

    private fun encodeAttrInts(name: String, values: LongArray): ByteArray = ProtoWriter().apply {
        writeString(1, name)
        writePackedInt64(8, values)
        writeInt32(20, 7) // INTS
    }.toByteArray()

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(value: Long) {
            var v = value
            while (true) {
                if ((v and 0x7FL.inv()) == 0L) {
                    out.write(v.toInt())
                    return
                }
                out.write(((v.toInt() and 0x7F) or 0x80))
                v = v ushr 7
            }
        }

        fun writeInt64(fieldNum: Int, value: Long) {
            writeVarint(((fieldNum shl 3) or 0).toLong())
            writeVarint(value)
        }

        fun writeInt32(fieldNum: Int, value: Int) {
            writeInt64(fieldNum, value.toLong())
        }

        fun writeFixed32Float(fieldNum: Int, value: Float) {
            writeVarint(((fieldNum shl 3) or 5).toLong())
            val bits = java.lang.Float.floatToRawIntBits(value)
            out.write(bits and 0xFF)
            out.write((bits ushr 8) and 0xFF)
            out.write((bits ushr 16) and 0xFF)
            out.write((bits ushr 24) and 0xFF)
        }

        fun writeBytes(fieldNum: Int, bytes: ByteArray) {
            writeVarint(((fieldNum shl 3) or 2).toLong())
            writeVarint(bytes.size.toLong())
            out.write(bytes)
        }

        fun writeString(fieldNum: Int, str: String) {
            writeBytes(fieldNum, str.toByteArray(Charsets.UTF_8))
        }

        fun writePackedInt64(fieldNum: Int, values: LongArray) {
            val inner = ProtoWriter()
            for (v in values) inner.writeVarint(v)
            writeBytes(fieldNum, inner.toByteArray())
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    companion object {
        const val ELEM_FLOAT = 1
        const val ELEM_INT64 = 7
        const val ELEM_FLOAT16 = 10
    }
}
